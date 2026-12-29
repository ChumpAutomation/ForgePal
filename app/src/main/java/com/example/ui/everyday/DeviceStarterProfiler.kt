package com.example.ui.everyday

import com.example.core.hardware.DeviceHardwareProfile
import com.example.core.hardware.ModelCompatibility
import com.example.data.local.entity.ModelEntity

data class StarterModelRecommendation(
    val model: ModelEntity,
    val badge: String,
    val explanation: String,
    val hasEnoughStorage: Boolean,
    val thermalGuardrailNote: String?,
)

/**
 * Recommends one safe starter GGUF model based on device RAM and available storage
 * (`freeStorageBytes >= 2 * modelSizeBytes`) with plain-language badges.
 */
object DeviceStarterProfiler {

    fun recommendStarterModel(
        profile: DeviceHardwareProfile?,
        models: List<ModelEntity>,
    ): StarterModelRecommendation? {
        if (models.isEmpty()) return null
        val availableBytes = profile?.storage?.freeDiskGb?.let { (it * 1_073_741_824.0).toLong() } ?: Long.MAX_VALUE
        val totalRamGb = profile?.totalMemGb ?: 6.0f
        val lowMem = profile?.isLowMemory == true

        val sortedBySafety = models.sortedWith(
            compareByDescending<ModelEntity> { model ->
                val bytes = (model.fileSizeGb * 1_073_741_824.0).toLong()
                availableBytes >= bytes * 2L
            }.thenByDescending { model ->
                val compat = profile?.evaluateModelCompatibility(model.fileSizeGb)
                    ?: ModelCompatibility.OPTIMAL
                when (compat) {
                    ModelCompatibility.OPTIMAL -> 2
                    ModelCompatibility.TIGHT_FIT -> 1
                    ModelCompatibility.INCOMPATIBLE -> 0
                }
            }.thenBy { it.fileSizeGb },
        )

        val chosen = sortedBySafety.firstOrNull { model ->
            val bytes = (model.fileSizeGb * 1_073_741_824.0).toLong()
            val fitsStorage = availableBytes >= bytes * 2L
            val fitsRam = totalRamGb >= 6f || model.fileSizeGb <= 2.4f
            fitsStorage && fitsRam
        } ?: sortedBySafety.first()

        val modelBytes = (chosen.fileSizeGb * 1_073_741_824.0).toLong()
        val hasSpace = availableBytes >= modelBytes * 2L

        val badge = when {
            !hasSpace -> "Low storage • Free space before downloading"
            lowMem || totalRamGb < 5f -> "Works Offline • Lightweight for your phone"
            else -> "Works Offline • Fast on your phone"
        }

        val thermalNote = when {
            !hasSpace -> "We recommend at least ${String.format("%.1f", chosen.fileSizeGb * 2f)} GB free storage (2x model size) so downloads and updates stay safe."
            lowMem || totalRamGb < 6f -> "Keeping answers short and closing heavy apps helps keep your phone cool and snappy."
            else -> "Runs completely on-device with no account or internet required once downloaded."
        }

        return StarterModelRecommendation(
            model = chosen,
            badge = badge,
            explanation = "Best starter pick for your phone: ${chosen.name} (${String.format("%.1f", chosen.fileSizeGb)} GB).",
            hasEnoughStorage = hasSpace,
            thermalGuardrailNote = thermalNote,
        )
    }
}
