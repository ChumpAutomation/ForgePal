package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "models",
    indices = [Index(value = ["repoUrl", "fileName"], unique = true)],
)
data class ModelEntity(
    @PrimaryKey val id: String,
    val name: String,
    val repoUrl: String,
    val fileName: String,
    val fileSizeGb: Float,
    val quant: String,
    val bestUseTag: String,
    val description: String,
    val sha256: String,
    val localPath: String? = null,
    val status: ModelStatus = ModelStatus.NOT_DOWNLOADED,
    val progress: Float = 0f,
    val ramTier: String = "",
    val isCustom: Boolean = false,
)

@Entity(
    tableName = "personas",
    indices = [Index(value = ["modelId"])],
)
data class PersonaEntity(
    @PrimaryKey val id: String,
    val name: String,
    val systemPrompt: String,
    val preferredProvider: InferenceProvider = InferenceProvider.LOCAL,
    val modelId: String? = null,
    val temperature: Float = 0.7f,
    val contextLength: Int = 4096,
    val governanceMode: GovernanceMode = GovernanceMode.OFF,
    val isAirGapped: Boolean = false,
    val category: String = "Everyday Helpers",
    val isSpicy18Plus: Boolean = false,
    val allowOutsideFetch: Boolean = false,
    val outsideFetchMode: String = "OFF",
    val boundToolsJson: String = "[]",
    val toneSarcasm: Float = 0f,
    val toneVerbosity: Float = 0.5f,
    val toneChaos: Float = 0f,
)
