// Minimal JNI bridge for a resident GGUF chat model.
//
// This is a new wrapper, not a copy of the fork's CLI or server: it uses the
// llama.cpp C API for load/decode/sample and common_chat_templates for the
// embedded Jinja chat template. One process keeps one model and one context
// alive; each turn rebuilds the prompt, clears the KV cache and streams pieces.

#include <jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <climits>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

#if defined(__linux__)
#include <sys/mman.h>
#include <unistd.h>
#endif

#include "llama.h"
#include "chat.h"

#include "nlohmann/json.hpp"

using json = nlohmann::ordered_json;

namespace {

std::mutex g_mutex;
llama_model * g_model = nullptr;
llama_context * g_ctx = nullptr;
common_chat_templates_ptr g_templates;
std::atomic<bool> g_cancel{false};
std::string g_error;
bool g_backend_ready = false;
// Tokens currently resident in the KV cache (sequence 0), in order.
std::vector<llama_token> g_cache_tokens;

// Per-layer file spans (offset, length) and the model's mmap window. Used to
// prefetch the next layer and optionally release old ones while decoding.
std::vector<std::pair<uint64_t, uint64_t>> g_layer_spans;
std::atomic<int> g_last_layer{-1};
uintptr_t g_map_base = 0;
size_t g_map_len = 0;
int g_residency_mode = 0; // 0 = off, 1 = prefetch next, 2 = also release older

const llama_vocab * vocab() {
    return llama_model_get_vocab(g_model);
}

jstring make_jstring(JNIEnv * env, const std::string & value) {
    std::u16string out;
    size_t i = 0;
    while (i < value.size()) {
        unsigned char c = (unsigned char) value[i];
        uint32_t cp = 0;
        size_t extra = 0;
        if (c < 0x80) {
            cp = c;
        } else if ((c & 0xE0) == 0xC0) {
            cp = c & 0x1F;
            extra = 1;
        } else if ((c & 0xF0) == 0xE0) {
            cp = c & 0x0F;
            extra = 2;
        } else if ((c & 0xF8) == 0xF0) {
            cp = c & 0x07;
            extra = 3;
        } else {
            i++;
            continue;
        }
        if (i + extra >= value.size()) break;
        bool ok = true;
        for (size_t k = 1; k <= extra; k++) {
            unsigned char cc = (unsigned char) value[i + k];
            if ((cc & 0xC0) != 0x80) { ok = false; break; }
            cp = (cp << 6) | (cc & 0x3F);
        }
        i += extra + 1;
        if (!ok) continue;
        if (cp <= 0xFFFF) {
            out.push_back((char16_t) cp);
        } else {
            cp -= 0x10000;
            out.push_back((char16_t) (0xD800 + (cp >> 10)));
            out.push_back((char16_t) (0xDC00 + (cp & 0x3FF)));
        }
    }
    return env->NewString(reinterpret_cast<const jchar *>(out.data()), (jsize) out.size());
}

void release_model() {
    g_cache_tokens.clear();
    g_layer_spans.clear();
    g_last_layer.store(-1);
    g_map_base = 0;
    g_map_len = 0;
    g_residency_mode = 0;
    if (g_ctx) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    g_templates.reset();
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
}

std::string error_json(const std::string & message) {
    return json{{"ok", false}, {"error", message}}.dump();
}

bool decode_tokens(const std::vector<llama_token> & tokens, int32_t start, int32_t count, bool logits_last) {
    llama_batch batch = llama_batch_init(count, 0, 1);
    if (!batch.token) {
        return false;
    }
    for (int32_t i = 0; i < count; i++) {
        batch.token[i] = tokens[start + i];
        batch.pos[i] = start + i;
        batch.n_seq_id[i] = 1;
        batch.seq_id[i][0] = 0;
        batch.logits[i] = (logits_last && i == count - 1) ? 1 : 0;
    }
    batch.n_tokens = count;
    int rc = llama_decode(g_ctx, batch);
    llama_batch_free(batch);
    return rc == 0;
}

bool decode_one(llama_token token, int32_t position) {
    llama_batch batch = llama_batch_init(1, 0, 1);
    if (!batch.token) {
        return false;
    }
    batch.token[0] = token;
    batch.pos[0] = position;
    batch.n_seq_id[0] = 1;
    batch.seq_id[0][0] = 0;
    batch.logits[0] = 1;
    batch.n_tokens = 1;
    int rc = llama_decode(g_ctx, batch);
    llama_batch_free(batch);
    return rc == 0;
}

// ---------------------------------------------------------------- residency

// Find the mmap window of the model file in /proc/self/maps. llama.cpp may
// map the file in fragments, but all fragments share base = start - offset.
void discover_mapping(const char * model_path) {
#if defined(__linux__)
    g_map_base = 0;
    g_map_len = 0;
    FILE * maps = fopen("/proc/self/maps", "r");
    if (!maps) {
        return;
    }
    const std::string wanted(model_path);
    char line[4096];
    while (fgets(line, sizeof(line), maps)) {
        unsigned long long start = 0, end = 0, offset = 0, inode = 0;
        char perms[8] = {0};
        char dev[16] = {0};
        int path_at = 0;
        int fields = sscanf(line, "%llx-%llx %7s %llx %15s %llu %n",
                            &start, &end, perms, &offset, dev, &inode, &path_at);
        if (fields < 6 || path_at <= 0) {
            continue;
        }
        std::string mapped(line + path_at);
        while (!mapped.empty() && (mapped.back() == '\n' || mapped.back() == '\r')) {
            mapped.pop_back();
        }
        if (mapped != wanted) {
            continue;
        }
        const uintptr_t base = (uintptr_t) start - (uintptr_t) offset;
        if (g_map_base == 0 || base < g_map_base) {
            g_map_base = base;
        }
        const uintptr_t region_end = (uintptr_t) end;
        if (region_end > g_map_base && region_end - g_map_base > g_map_len) {
            g_map_len = region_end - g_map_base;
        }
    }
    fclose(maps);
#endif
}

void madvise_span(uint64_t offset, uint64_t len, int advice) {
#if defined(__linux__)
    if (g_map_base == 0 || len == 0 || g_map_len == 0) {
        return;
    }
    long page = sysconf(_SC_PAGESIZE);
    if (page <= 0) {
        page = 4096;
    }
    const uint64_t mask = (uint64_t) page - 1;
    uint64_t start = offset & ~mask;
    uint64_t end = (offset + len + mask) & ~mask;
    if (start >= g_map_len) {
        return;
    }
    end = std::min<uint64_t>(end, g_map_len);
    if (end <= start) {
        return;
    }
    posix_madvise(reinterpret_cast<void *>(g_map_base + start),
                  (size_t) (end - start), advice);
#else
    (void) offset;
    (void) len;
    (void) advice;
#endif
}

// Called after each graph node is evaluated. The layer number is taken from
// the tensor name ("blk.<n>.<...>"), so one call per layer is enough.
bool layer_eval_cb(ggml_tensor * tensor, bool ask, void * /*user_data*/) {
    if (ask || tensor == nullptr || tensor->name[0] == '\0') {
        return false;
    }
    int layer = -1;
    if (sscanf(tensor->name, "blk.%d.", &layer) != 1 || layer < 0) {
        return false;
    }
    const int previous = g_last_layer.exchange(layer);
    if (previous == layer) {
        return false;
    }
    const size_t index = (size_t) layer;
    if (index + 1 < g_layer_spans.size()) {
        madvise_span(g_layer_spans[index + 1].first, g_layer_spans[index + 1].second,
                     POSIX_MADV_WILLNEED);
    }
    if (g_residency_mode >= 2 && index >= 2) {
        madvise_span(g_layer_spans[index - 2].first, g_layer_spans[index - 2].second,
                     POSIX_MADV_DONTNEED);
    }
    return false;
}

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_eu_dracievajko_lenswright_LocalLlmJni_nativeLoad(
    JNIEnv * env, jobject, jstring model_path, jint n_ctx, jint n_threads,
    jint n_batch, jint n_ubatch, jlongArray layer_spans, jint residency_mode) {
    std::lock_guard<std::mutex> lock(g_mutex);
    release_model();
    g_error.clear();
    g_residency_mode = residency_mode;
    g_layer_spans.clear();
    if (layer_spans != nullptr) {
        const jsize count = env->GetArrayLength(layer_spans);
        std::vector<jlong> values((size_t) count);
        if (count > 0) {
            env->GetLongArrayRegion(layer_spans, 0, count, values.data());
        }
        for (jsize i = 0; i + 1 < count; i += 2) {
            if (values[i] >= 0 && values[i + 1] > 0) {
                g_layer_spans.emplace_back(
                    (uint64_t) values[i], (uint64_t) values[i + 1]);
            }
        }
    }
    const char * path = env->GetStringUTFChars(model_path, nullptr);
    if (!path) return make_jstring(env, error_json("model path is not readable"));
    const std::string model_path_str(path);

    if (!g_backend_ready) {
        llama_backend_init();
        g_backend_ready = true;
    }

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.use_mmap = true;
    mp.use_mlock = false;
    mp.check_tensors = false;
    mp.vocab_only = false;

    g_model = llama_model_load_from_file(path, mp);
    env->ReleaseStringUTFChars(model_path, path);
    if (!g_model) {
        g_error = "llama_model_load_from_file returned null";
        return make_jstring(env, error_json(g_error));
    }
    discover_mapping(model_path_str.c_str());

    try {
        g_templates = common_chat_templates_init(g_model, "");
    } catch (const std::exception & e) {
        g_error = std::string("chat template failed: ") + e.what();
        release_model();
        return make_jstring(env, error_json(g_error));
    }

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) n_ctx;
    cp.n_batch = (uint32_t) n_batch;
    cp.n_ubatch = (uint32_t) n_ubatch;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
    cp.no_perf = false;
    if (g_residency_mode > 0 && !g_layer_spans.empty()) {
        cp.cb_eval = layer_eval_cb;
        cp.cb_eval_user_data = nullptr;
    }
    g_ctx = llama_init_from_model(g_model, cp);
    if (!g_ctx) {
        g_error = "llama_init_from_model returned null";
        release_model();
        return make_jstring(env, error_json(g_error));
    }

    const std::string result = json{
        {"ok", true},
        {"n_ctx", llama_n_ctx(g_ctx)},
        {"n_params", (uint64_t) llama_model_n_params(g_model)},
        {"n_ctx_train", llama_model_n_ctx_train(g_model)},
    }.dump();
    return make_jstring(env, result);
}

JNIEXPORT jstring JNICALL
Java_eu_dracievajko_lenswright_LocalLlmJni_nativeGenerate(
    JNIEnv * env, jobject, jstring messages_json, jint max_tokens, jfloat temperature,
    jfloat top_p, jint top_k, jfloat repeat_penalty, jint repeat_last_n,
    jboolean enable_thinking, jobject callback) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_ctx || !g_templates) {
        return make_jstring(env, error_json("no model is loaded"));
    }
    g_cancel.store(false);
    g_error.clear();
    g_last_layer.store(-1);
    const char * raw = env->GetStringUTFChars(messages_json, nullptr);
    if (!raw) return make_jstring(env, error_json("messages are not readable"));
    std::string input(raw);
    env->ReleaseStringUTFChars(messages_json, raw);

    std::vector<common_chat_msg> messages;
    try {
        json parsed = json::parse(input);
        for (const auto & item : parsed) {
            common_chat_msg message;
            message.role = item.value("role", "user");
            message.content = item.value("content", "");
            if (!message.content.empty()) messages.push_back(message);
        }
    } catch (const std::exception & e) {
        return make_jstring(env, error_json(std::string("bad messages JSON: ") + e.what()));
    }
    if (messages.empty()) return make_jstring(env, error_json("empty conversation"));

    std::string prompt;
    try {
        common_chat_templates_inputs inputs;
        inputs.messages = messages;
        inputs.add_generation_prompt = true;
        inputs.use_jinja = true;
        inputs.enable_thinking = enable_thinking;
        prompt = common_chat_templates_apply(g_templates.get(), inputs).prompt;
    } catch (const std::exception & e) {
        return make_jstring(env, error_json(std::string("chat template apply failed: ") + e.what()));
    }

    const llama_vocab * v = vocab();
    int32_t needed = llama_tokenize(v, prompt.data(), (int32_t) prompt.size(), nullptr, 0, true, true);
    if (needed == INT32_MIN) return make_jstring(env, error_json("prompt is too large"));
    std::vector<llama_token> tokens(needed < 0 ? -needed : needed);
    if (tokens.empty()) return make_jstring(env, error_json("prompt tokenized to zero tokens"));
    int32_t n_tokens = llama_tokenize(
        v, prompt.data(), (int32_t) prompt.size(), tokens.data(), (int32_t) tokens.size(), true, true);
    if (n_tokens < 0) return make_jstring(env, error_json("prompt tokenization failed"));
    tokens.resize(n_tokens);

    // Never submit more than the context can hold. Keep the most recent part
    // of the conversation and reserve room for the answer.
    const int32_t ctx_limit = (int32_t) llama_n_ctx(g_ctx);
    if ((int32_t) tokens.size() >= ctx_limit) {
        const int32_t keep = std::max(64, ctx_limit - std::max(16, (int32_t) max_tokens) - 8);
        tokens.erase(tokens.begin(), tokens.end() - keep);
    }
    n_tokens = (int32_t) tokens.size();
    if (tokens.empty()) return make_jstring(env, error_json("prompt does not fit the context"));

    // Reuse the KV prefix of the previous turn: template output is stable, so
    // only the new suffix has to be decoded. Any mismatch (or a memory type
    // that cannot evict partially) falls back to a full clear.
    llama_memory_t mem = llama_get_memory(g_ctx);
    int32_t reuse = 0;
    while (reuse < (int32_t) g_cache_tokens.size() && reuse < n_tokens &&
           g_cache_tokens[reuse] == tokens[reuse]) {
        reuse++;
    }
    if (reuse >= n_tokens) reuse = n_tokens - 1;
    bool kept = reuse > 0 && llama_memory_seq_rm(mem, 0, (llama_pos) reuse, -1);
    if (!kept) {
        llama_memory_clear(mem, true);
        reuse = 0;
    }
    g_cache_tokens.clear();

    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler * sampler = llama_sampler_chain_init(sparams);
    if (repeat_last_n > 0 && repeat_penalty != 1.0f) {
        llama_sampler_chain_add(sampler, llama_sampler_init_penalties(repeat_last_n, repeat_penalty, 0.0f, 0.0f));
    }
    if (top_k > 0) llama_sampler_chain_add(sampler, llama_sampler_init_top_k(top_k));
    if (top_p < 1.0f) llama_sampler_chain_add(sampler, llama_sampler_init_top_p(top_p, 1));
    if (temperature > 0.0f) llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    const int32_t batch_size = (int32_t) llama_n_batch(g_ctx);
    bool ok = true;
    for (int32_t offset = reuse; offset < n_tokens; offset += batch_size) {
        const int32_t count = std::min(batch_size, n_tokens - offset);
        if (!decode_tokens(tokens, offset, count, offset + count >= n_tokens)) {
            ok = false;
            break;
        }
    }
    if (ok) {
        g_cache_tokens.assign(tokens.begin(), tokens.end());
    } else {
        g_cache_tokens.clear();
        llama_memory_clear(llama_get_memory(g_ctx), true);
    }

    int32_t generated = 0;
    int32_t n_past = n_tokens;
    std::string output;
    const auto started = std::chrono::steady_clock::now();

    if (ok) {
        jclass cb_class = env->GetObjectClass(callback);
        jmethodID on_token = env->GetMethodID(cb_class, "onToken", "(Ljava/lang/String;)V");
        if (!on_token) {
            ok = false;
            g_error = "callback is missing onToken(String)";
        }
        while (ok && generated < max_tokens) {
            if (g_cancel.load()) break;
            llama_token id = llama_sampler_sample(sampler, g_ctx, -1);
            if (llama_vocab_is_eog(v, id)) break;
            char stack_buf[256];
            int32_t len = llama_token_to_piece(v, id, stack_buf, sizeof(stack_buf), 0, false);
            std::string piece;
            if (len >= 0) {
                piece.assign(stack_buf, len);
            } else {
                std::vector<char> big(-len);
                len = llama_token_to_piece(v, id, big.data(), (int32_t) big.size(), 0, false);
                if (len > 0) piece.assign(big.data(), len);
            }
            if (!piece.empty()) {
                output += piece;
                jstring js = make_jstring(env, piece);
                env->CallVoidMethod(callback, on_token, js);
                env->DeleteLocalRef(js);
                if (env->ExceptionCheck()) {
                    env->ExceptionClear();
                    ok = false;
                    g_error = "token callback raised";
                    break;
                }
            }
            llama_sampler_accept(sampler, id);
            generated++;
            if (!decode_one(id, n_past)) {
                ok = false;
                g_error = "decode of generated token failed";
                g_cache_tokens.clear();
                llama_memory_clear(llama_get_memory(g_ctx), true);
                break;
            }
            g_cache_tokens.push_back(id);
            n_past++;
        }
    }

    llama_sampler_free(sampler);
    const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - started).count();
    const double tps = elapsed > 0 ? (generated * 1000.0 / elapsed) : 0.0;
    if (!ok && g_error.empty()) g_error = "generation failed";
    const std::string result = json{
        {"ok", ok},
        {"error", g_error},
        {"prompt_tokens", n_tokens},
        {"completion_tokens", generated},
        {"elapsed_ms", elapsed},
        {"tokens_per_second", tps},
        {"text", output},
    }.dump();
    return make_jstring(env, result);
}

JNIEXPORT void JNICALL
Java_eu_dracievajko_lenswright_LocalLlmJni_nativeCancel(JNIEnv *, jobject) {
    g_cancel.store(true);
}

JNIEXPORT void JNICALL
Java_eu_dracievajko_lenswright_LocalLlmJni_nativeUnload(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_cancel.store(true);
    release_model();
}

JNIEXPORT jboolean JNICALL
Java_eu_dracievajko_lenswright_LocalLlmJni_nativeIsLoaded(JNIEnv *, jobject) {
    return (g_model && g_ctx) ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
