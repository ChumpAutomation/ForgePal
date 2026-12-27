package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "forge_runs",
    indices = [
        Index(value = ["workspaceId"]),
    ],
)
data class ForgeRunEntity(
    @PrimaryKey
    val runId: String,
    val workspaceId: String,
    val projectName: String,
    val userPrompt: String,
    val currentStage: String,
    val status: String,
    val enableAutoFixLoop: Boolean = true,
    val maxAutoFixRetries: Int = 3,
    val retryCount: Int = 0,
    val roleConfigJson: String,
    val verifyTransport: String,
    val signingMode: String,
    val totalPromptTokens: Long = 0L,
    val totalCompletionTokens: Long = 0L,
    val estimatedCostUsd: Double = 0.0,
    val outputApkPath: String? = null,
    val lastErrorSummary: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

@Entity(
    tableName = "forge_stage_checkpoints",
    foreignKeys = [
        ForeignKey(
            entity = ForgeRunEntity::class,
            parentColumns = ["runId"],
            childColumns = ["runId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["runId"]),
        Index(value = ["runId", "stage", "stepKey"], unique = true),
    ],
)
data class ForgeCheckpointEntity(
    @PrimaryKey
    val checkpointId: String,
    val runId: String,
    val stage: String,
    val stepKey: String,
    val status: String,
    val backendLabel: String,
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val estimatedCostUsd: Double = 0.0,
    val payloadJson: String,
    val updatedAtEpochMs: Long,
)

@Entity(
    tableName = "forge_patches",
    foreignKeys = [
        ForeignKey(
            entity = ForgeRunEntity::class,
            parentColumns = ["runId"],
            childColumns = ["runId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["runId"]),
    ],
)
data class ForgePatchEntity(
    @PrimaryKey
    val patchId: String,
    val runId: String,
    val attemptNumber: Int,
    val targetFilePath: String,
    val unifiedDiff: String,
    val rationale: String,
    val diagnosticsJson: String,
    val status: String,
    val createdAtEpochMs: Long,
    val resolvedAtEpochMs: Long? = null,
)
