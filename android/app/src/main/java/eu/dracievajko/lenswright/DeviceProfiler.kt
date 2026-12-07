package eu.dracievajko.lenswright

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Android device profile. Best effort, never loads a model, and reports
 * unknown capabilities as unknown rather than inferring them from branding.
 */
object DeviceProfiler {
    fun profile(ctx: Context): Map<String, Any?> {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val pkg = ctx.packageManager
        val mi = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val stat = runCatching { StatFs(ctx.filesDir.absolutePath) }.getOrNull()
        val features = pkg.systemAvailableFeatures.mapNotNull { it.name }
        val vulkanVersion = pkg.systemAvailableFeatures
            .firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }
            ?.version
        val vulkanLevel = pkg.systemAvailableFeatures
            .firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL }
            ?.version
        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            pm?.currentThermalStatus
        } else null
        val thermalHeadroom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pm?.getThermalHeadroom(10)?.takeIf { it.isFinite() }
        } else null
        val socManufacturer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MANUFACTURER
        } else null
        val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL
        } else null
        val socFamily = SocProfile.classify(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            hardware = Build.HARDWARE.orEmpty(),
            board = Build.BOARD.orEmpty(),
            brand = Build.BRAND.orEmpty(),
            model = Build.MODEL.orEmpty(),
            socManufacturer = socManufacturer.orEmpty(),
            socModel = socModel.orEmpty(),
        )
        val npuEvidence = features.filter {
            val n = it.lowercase()
            n.contains("npu") || n.contains("neural") || n.contains("ai.")
        }
        val warnings = mutableListOf<String>()
        if (!pkg.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION)) {
            warnings.add("Vulkan hardware version is not advertised; GPU path is unverified.")
        }
        if (npuEvidence.isEmpty()) {
            warnings.add("No NPU feature is advertised; NPU support is unknown, not proven absent.")
        }
        val totalGb = mi.totalMem / 1e9
        return linkedMapOf(
            "schema_version" to "1.0",
            "captured_at" to isoTimestamp(),
            "platform" to "android",
            "os" to linkedMapOf(
                "system" to "Android",
                "release" to Build.VERSION.RELEASE,
                "sdk_int" to Build.VERSION.SDK_INT,
                "security_patch" to (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
                    Build.VERSION.SECURITY_PATCH else null),
            ),
            "soc" to linkedMapOf(
                "manufacturer" to (socManufacturer ?: Build.MANUFACTURER),
                "model" to (socModel ?: Build.MODEL),
                "hardware" to Build.HARDWARE,
                "board" to Build.BOARD,
                "device" to Build.DEVICE,
                "abis" to Build.SUPPORTED_ABIS.toList(),
                "family" to socFamily.name.lowercase(),
            ),
            "cpu" to linkedMapOf(
                "logical_cores" to Runtime.getRuntime().availableProcessors(),
                "architecture" to Build.SUPPORTED_ABIS.firstOrNull(),
            ),
            "memory" to linkedMapOf(
                "total_gb" to round1(totalGb),
                "available_gb" to round1(mi.availMem / 1e9),
                "threshold_gb" to round1(mi.threshold / 1e9),
                "low_memory" to mi.lowMemory,
                "memory_class_mb" to (am?.memoryClass ?: 0),
                "large_memory_class_mb" to (am?.largeMemoryClass ?: 0),
            ),
            "gpus" to listOf(linkedMapOf(
                "vendor" to null,
                "name" to null,
                "dedicated_vram_gb" to null,
                "free_vram_gb" to null,
                "gl_es" to (am?.deviceConfigurationInfo?.glEsVersion),
                "vulkan_version" to vulkanVersion,
                "vulkan_level" to vulkanLevel,
                "source" to "Android PackageManager/ActivityManager",
            )),
            "accelerators" to linkedMapOf(
                "vulkan" to pkg.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION),
                "npu" to "unknown",
                "npu_evidence" to npuEvidence,
                "preferred_providers" to SocProfile.providerPreference(socFamily, gpuRequested = true),
            ),
            "storage" to linkedMapOf(
                "total_gb" to (stat?.let { round1(it.totalBytes / 1e9) }),
                "free_gb" to (stat?.let { round1(it.availableBytes / 1e9) }),
            ),
            "thermal" to linkedMapOf(
                "status" to thermalStatus,
                "headroom" to thermalHeadroom,
            ),
            "runtimes" to runtimeRows(),
            "warnings" to warnings,
            "evidence" to linkedMapOf(
                "source" to "Android Build/ActivityManager/PackageManager/StatFs",
                "model_loaded" to false,
                "validated" to false,
            ),
        )
    }

    private fun runtimeRows(): List<Map<String, Any?>> {
        fun row(id: String, label: String, installed: Boolean) = linkedMapOf(
            "runtime_id" to id,
            "label" to label,
            "installed" to installed,
            "support_level" to if (installed) "RUNTIME_INSTALLED" else "DETECTED",
            "validated" to false,
        )
        return listOf(
            row("onnxruntime", "ONNX Runtime", classPresent("ai.onnxruntime.OrtEnvironment")),
            row("whisper.cpp", "whisper.cpp JNI", libraryPresent("whisper_jni")),
            row("llama.cpp", "llama.cpp JNI", SmolVlmEngine.nativeAvailable),
            row("ncnn", "ncnn JNI", libraryPresent("realesrgan_jni")),
            row("litert", "LiteRT-LM", classPresent("com.google.ai.edge.litertlm.Engine")),
            row("mlkit", "ML Kit GenAI", classPresent("com.google.mlkit.genai.prompt.Generation")),
            row("media-codec", "Android MediaCodec", true),
        )
    }

    private fun classPresent(name: String): Boolean = try {
        Class.forName(name)
        true
    } catch (_: Throwable) {
        false
    }

    private fun libraryPresent(name: String): Boolean = try {
        System.loadLibrary(name)
        true
    } catch (_: Throwable) {
        false
    }

    private fun round1(value: Double): Double = Math.round(value * 10.0) / 10.0

    private fun isoTimestamp(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }
}
