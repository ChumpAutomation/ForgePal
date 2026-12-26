package com.example.core.hardware

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import java.io.File
import kotlin.math.max

enum class ModelCompatibility {
    OPTIMAL,
    TIGHT_FIT,
    INCOMPATIBLE,
}

data class VulkanCapability(
    val supported: Boolean,
    val hardwareLevel: Int,
) {
    val label: String
        get() = when {
            !supported -> "None"
            hardwareLevel >= 1 -> "Full (L$hardwareLevel)"
            else -> "Basic (L0)"
        }
}

data class StorageTelemetry(
    val totalDiskGb: Float,
    val freeDiskGb: Float,
    val modelsUsedGb: Float,
)

data class DeviceHardwareProfile(
    val totalMemBytes: Long,
    val availMemBytes: Long,
    val isLowMemory: Boolean,
    val socModel: String,
    val socManufacturer: String,
    val abi: String,
    val cpuCores: Int,
    val hasI8mm: Boolean,
    val hasDotProd: Boolean,
    val vulkan: VulkanCapability,
    val storage: StorageTelemetry,
    val capturedAtMillis: Long = System.currentTimeMillis(),
) {
    val totalMemGb: Float get() = totalMemBytes / BYTES_PER_GIB
    val availMemGb: Float get() = availMemBytes / BYTES_PER_GIB
    val usedMemGb: Float get() = max(0f, totalMemGb - availMemGb)
    val usedMemFraction: Float
        get() = if (totalMemBytes > 0L) (usedMemGb / totalMemGb).coerceIn(0f, 1f) else 0f

    val ramTierLabel: String
        get() = when {
            totalMemGb >= 14.5f -> "16GB+ Tier"
            totalMemGb >= 10.5f -> "12GB Tier"
            totalMemGb >= 7.0f -> "8GB Tier"
            totalMemGb >= 5.0f -> "6GB Tier"
            else -> "4GB Tier"
        }

    fun evaluateModelCompatibility(fileSizeGb: Float): ModelCompatibility =
        DeviceHardwareProfiler.evaluateCompatibility(
            fileSizeGb = fileSizeGb,
            totalRamGb = totalMemGb,
            availRamGb = availMemGb,
            isLowMemory = isLowMemory,
        )

    companion object {
        const val BYTES_PER_GIB = 1024f * 1024f * 1024f
    }
}

class DeviceHardwareProfiler(
    private val context: Context,
    private val modelsDirectoryProvider: () -> File,
) {
    fun captureProfile(): DeviceHardwareProfile {
        val memInfo = readMemoryInfo()
        val cpuFeatures = parseCpuFeatures()
        val vulkan = readVulkanCapability()
        val storage = readStorageTelemetry()

        val socModel = readSocModel()
        val socManufacturer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MANUFACTURER.takeIf { it.isNotBlank() && it != Build.UNKNOWN } ?: "Unknown"
        } else {
            Build.MANUFACTURER.ifBlank { "Unknown" }
        }

        val primaryAbi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty().ifBlank { "unknown" }

        return DeviceHardwareProfile(
            totalMemBytes = memInfo.totalMem.coerceAtLeast(0L),
            availMemBytes = memInfo.availMem.coerceAtLeast(0L),
            isLowMemory = memInfo.lowMemory,
            socModel = socModel,
            socManufacturer = socManufacturer,
            abi = primaryAbi,
            cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
            hasI8mm = cpuFeatures.hasI8mm,
            hasDotProd = cpuFeatures.hasDotProd,
            vulkan = vulkan,
            storage = storage,
        )
    }

    /**
     * Evaluates compatibility against the live device memory telemetry using
     * ~(1.35 * fileSizeGb + 2.5 GB) OS/KV overhead.
     */
    fun evaluateModelCompatibility(fileSizeGb: Float): ModelCompatibility {
        val memInfo = readMemoryInfo()
        val totalRamGb = memInfo.totalMem / DeviceHardwareProfile.BYTES_PER_GIB
        val availRamGb = memInfo.availMem / DeviceHardwareProfile.BYTES_PER_GIB
        return evaluateCompatibility(
            fileSizeGb = fileSizeGb,
            totalRamGb = totalRamGb,
            availRamGb = availRamGb,
            isLowMemory = memInfo.lowMemory,
        )
    }

    private fun readMemoryInfo(): ActivityManager.MemoryInfo {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        return ActivityManager.MemoryInfo().also { info ->
            activityManager?.getMemoryInfo(info)
        }
    }

    private fun readSocModel(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val soc = Build.SOC_MODEL
            if (!soc.isNullOrBlank() && soc != Build.UNKNOWN) {
                return soc
            }
        }
        return sequenceOf(Build.HARDWARE, Build.BOARD, Build.MODEL)
            .firstOrNull { !it.isNullOrBlank() && it != Build.UNKNOWN }
            ?: "Unknown SoC"
    }

    private fun parseCpuFeatures(): CpuFeatureFlags {
        val raw = runCatching { File(PROC_CPUINFO_PATH).readText() }.getOrDefault("")
        return parseCpuInfoText(raw)
    }

    private fun readVulkanCapability(): VulkanCapability {
        val pm = context.packageManager
        val featureInfo = runCatching {
            pm.systemAvailableFeatures.firstOrNull {
                it.name == PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL
            }
        }.getOrNull()

        return if (featureInfo != null) {
            VulkanCapability(
                supported = true,
                hardwareLevel = featureInfo.version.coerceAtLeast(0),
            )
        } else {
            val hasVulkan = pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL)
            VulkanCapability(
                supported = hasVulkan,
                hardwareLevel = if (hasVulkan) 0 else -1,
            )
        }
    }

    private fun readStorageTelemetry(): StorageTelemetry {
        val dir = modelsDirectoryProvider()
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val statFs = runCatching { StatFs(dir.absolutePath) }.getOrNull()
        val totalBytes = statFs?.totalBytes?.coerceAtLeast(0L) ?: 0L
        val availBytes = statFs?.availableBytes?.coerceAtLeast(0L) ?: 0L
        val usedByModelsBytes = runCatching {
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)

        return StorageTelemetry(
            totalDiskGb = totalBytes / DeviceHardwareProfile.BYTES_PER_GIB,
            freeDiskGb = availBytes / DeviceHardwareProfile.BYTES_PER_GIB,
            modelsUsedGb = usedByModelsBytes / DeviceHardwareProfile.BYTES_PER_GIB,
        )
    }

    data class CpuFeatureFlags(
        val hasI8mm: Boolean,
        val hasDotProd: Boolean,
    )

    companion object {
        private const val PROC_CPUINFO_PATH = "/proc/cpuinfo"
        const val RAM_OVERHEAD_MULTIPLIER = 1.35f
        const val OS_KV_OVERHEAD_GB = 2.5f
        const val OPTIMAL_TOTAL_HEADROOM_GB = 1.0f
        const val OPTIMAL_AVAIL_OS_RESERVE_GB = 0.5f

        /**
         * Estimated runtime RAM footprint = 1.35 * modelFileSizeGb + 2.5 GB (OS + KV cache).
         */
        fun estimateRequiredRamGb(fileSizeGb: Float): Float {
            if (fileSizeGb <= 0f || !fileSizeGb.isFinite()) return Float.POSITIVE_INFINITY
            return (fileSizeGb * RAM_OVERHEAD_MULTIPLIER) + OS_KV_OVERHEAD_GB
        }

        fun evaluateCompatibility(
            fileSizeGb: Float,
            totalRamGb: Float,
            availRamGb: Float = totalRamGb,
            isLowMemory: Boolean = false,
        ): ModelCompatibility {
            if (fileSizeGb <= 0f || !fileSizeGb.isFinite() || totalRamGb <= 0f) {
                return ModelCompatibility.INCOMPATIBLE
            }
            val requiredRamGb = estimateRequiredRamGb(fileSizeGb)
            if (totalRamGb < requiredRamGb) {
                return ModelCompatibility.INCOMPATIBLE
            }
            return if (!isLowMemory && totalRamGb >= requiredRamGb + OPTIMAL_TOTAL_HEADROOM_GB) {
                ModelCompatibility.OPTIMAL
            } else {
                ModelCompatibility.TIGHT_FIT
            }
        }

        internal fun parseCpuInfoText(cpuInfoText: String): CpuFeatureFlags {
            if (cpuInfoText.isBlank()) return CpuFeatureFlags(hasI8mm = false, hasDotProd = false)
            val tokens = cpuInfoText.lineSequence()
                .filter { it.startsWith("Features", ignoreCase = true) || it.startsWith("flags", ignoreCase = true) }
                .flatMap { line ->
                    line.substringAfter(':', "")
                        .lowercase()
                        .split(Regex("\\s+"))
                        .asSequence()
                }
                .filter { it.isNotBlank() }
                .toSet()

            val hasI8mm = "i8mm" in tokens
            val hasDotProd = "asimddp" in tokens || "dotprod" in tokens
            return CpuFeatureFlags(hasI8mm = hasI8mm, hasDotProd = hasDotProd)
        }
    }
}
