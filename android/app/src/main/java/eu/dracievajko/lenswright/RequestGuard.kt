package eu.dracievajko.lenswright

import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import java.io.IOException

/** The upload went over the limit; answered with 413. */
class RequestTooLarge(val maxBytes: Long) : IOException("request body is larger than $maxBytes bytes")

/**
 * DNS-rebinding guard.
 *
 * A web page can point its own domain at 127.0.0.1 or at the phone's LAN
 * address. The browser then treats the phone as same-origin, so neither CORS
 * nor [OriginGuard] helps; only the Host header still carries the attacker's
 * domain. The phone is therefore reachable by IP address or localhost only,
 * plus the hosts of origins the user allowed explicitly.
 */
object HostGuard {
    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    fun allowed(hostHeader: String?, extraOrigins: Set<String> = emptySet()): Boolean {
        val raw = hostHeader?.trim()?.lowercase().orEmpty()
        // HTTP/1.0 and raw socket clients send no Host; browsers always do.
        if (raw.isEmpty()) return true
        val host = hostOf(raw) ?: return false
        if (host == "localhost" || host.endsWith(".localhost")) return true
        if (IPV4.matches(host)) return host.split('.').all { it.toInt() <= 255 }
        if (host.startsWith("[")) return true
        // Tailscale MagicDNS and mDNS names cannot be registered by a web page's owner.
        if (host.endsWith(".ts.net") || host.endsWith(".local")) return true
        return extraOrigins.any { hostOf(it.substringAfter("://").lowercase()) == host }
    }

    private fun hostOf(authority: String): String? {
        if (authority.startsWith("[")) {
            val end = authority.indexOf(']')
            return if (end > 0) authority.substring(0, end + 1) else null
        }
        return authority.substringBefore(':').trimEnd('.').ifEmpty { null }
    }
}

/** Copies [from] to [to] and fails once more than [maxBytes] arrived. */
suspend fun copyLimited(from: ByteReadChannel, to: ByteWriteChannel, maxBytes: Long) {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = from.readAvailable(buffer)
        if (n < 0) break
        if (n == 0) continue
        total += n
        if (total > maxBytes) throw RequestTooLarge(maxBytes)
        to.writeFully(buffer, 0, n)
    }
}

/**
 * Policy for `POST /v1/ffmpeg/run`. The caller picks codecs and filters, never
 * files: ffmpeg runs with the app's own permissions, so a free path or URL
 * would read the app's private data (tokens, chats) or fetch from the network.
 */
object FfmpegArgs {
    private const val MAX_ARGS = 128
    private const val MAX_LENGTH = 4096

    /** Options whose value (or effect) is a file, a socket or a device. */
    private val FILE_OPTIONS = setOf(
        "-filter_script", "-filter_complex_script", "-attach", "-dump_attachment",
        "-passlogfile", "-vstats", "-vstats_file", "-report", "-progress", "-sdp_file",
        "-protocol_whitelist", "-init_hw_device", "-print_graphs_file", "-fpre", "-vpre", "-apre", "-spre",
        "-hls_segment_filename", "-hls_key_info_file", "-segment_list", "-cookies", "-headers",
    )

    /** Filters that open files or sockets themselves. */
    private val FILE_FILTERS = Regex(
        "(?i)(^|[\\s,;\\[\\]=:'])(a?movie|subtitles|ass|lut3d|lut1d|a?zmq|sendcmd|asendcmd|ametadata|metadata|" +
            "frei0r|ladspa|lv2|arnndn|dnn_\\w+|sr|derain|libvmaf|vmafmotion|signature|psnr|ssim|haldclut\\w*)\\s*(=|@)")
    private val FILE_KEYS = Regex("(?i)(textfile|fontfile|stats_file|filename|file|model|kernel_file|psfile|commands?_?file)\\s*=")
    private val PROTOCOL = Regex(
        "(?i)(^|[=|,'\"])(file|https?|tcp|udp|tls|rtp|rtmps?|rtsp|ftp|sftp|smb|hls|concatf?|subfile|pipe|fd|data|" +
            "crypto|cache|async|tee|unix|ipfs|ipns|gopher|android_content|content):")

    /** Reason to refuse [args], or null when they are fine. */
    fun problem(args: List<String>): String? {
        if (args.isEmpty()) return "no arguments"
        if (args.size > MAX_ARGS) return "too many arguments"
        var expectInput = false
        for (arg in args) {
            if (arg.length > MAX_LENGTH || arg.any { it == '\u0000' }) return "argument is too long or invalid"
            if (expectInput) {
                if (arg != "{input}") return "-i accepts only {input}"
                expectInput = false
                continue
            }
            if (arg == "{output}") continue
            val option = arg.substringBefore(':').lowercase()
            when {
                arg == "-i" -> expectInput = true
                arg.startsWith("-/") || option in FILE_OPTIONS -> return "option $option is not allowed"
                arg.contains("{input}") || arg.contains("{output}") -> return "placeholders must stand alone"
                arg.contains("://") || PROTOCOL.containsMatchIn(arg) -> return "URLs and protocols are not allowed"
                arg.startsWith("/") || arg.startsWith("~") || arg.contains("..") || arg.contains("=/") ->
                    return "file paths are not allowed"
                FILE_FILTERS.containsMatchIn(arg) || FILE_KEYS.containsMatchIn(arg) ->
                    return "filters that open files are not allowed"
            }
        }
        if (expectInput) return "-i needs {input}"
        if (args.count { it == "{output}" } > 1) return "only one {output} is allowed"
        // A bare word in last position is an output file name.
        val last = args.last()
        if (last != "{output}" && !last.startsWith("-") && args.getOrNull(args.size - 2)?.startsWith("-") != true) {
            return "the output must be {output}"
        }
        return null
    }

    /** ffmpeg never waits on stdin and may open local files only, even from a playlist. */
    fun command(args: List<String>, input: String, output: String): List<String> {
        val out = mutableListOf("-nostdin", "-y")
        for (arg in args) {
            if (arg == "-i") out += listOf("-protocol_whitelist", "file")
            out += when (arg) { "{input}" -> input; "{output}" -> output; else -> arg }
        }
        return out
    }
}

/** Ids become folder names. One plain path segment, nothing else. */
object SafeId {
    private val PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._+@ -]{0,127}$")
    fun isValid(id: String): Boolean = PATTERN.matches(id) && !id.contains("..")
    fun require(id: String): String {
        require(isValid(id)) { "invalid id" }
        return id
    }
}
