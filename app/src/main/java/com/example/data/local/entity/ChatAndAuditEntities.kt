package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "chat_sessions",
    indices = [Index(value = ["personaId"]), Index(value = ["updatedAt"])],
)
data class ChatSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val personaId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "chat_messages",
    foreignKeys = [
        ForeignKey(
            entity = ChatSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["sessionId"]), Index(value = ["createdAt"])],
)
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val sessionId: String,
    val role: MessageRole,
    val content: String,
    val tokenCount: Int = 0,
    val costUsd: Double = 0.0,
    val toolCallJson: String? = null,
    val governanceStatus: GovernanceStatus = GovernanceStatus.BYPASSED,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "audit_logs",
    indices = [Index(value = ["sessionId"]), Index(value = ["timestamp"])],
)
data class AuditLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestamp: Long = System.currentTimeMillis(),
    val previousHash: String,
    val entryHash: String,
    val sessionId: String,
    val toolName: String,
    val argumentsJson: String,
    val policyDecision: PolicyDecision,
    val userApproved: Boolean? = null,
)
