package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

object PersonaDocumentStatus {
    const val INDEXING = "INDEXING"
    const val READY = "READY"
    const val FAILED = "FAILED"
    const val SCANNED_NO_TEXT = "SCANNED_NO_TEXT"
}

object OutsideFetchMode {
    const val OFF = "OFF"
    const val FALLBACK_WHEN_NOT_IN_PDF = "FALLBACK_WHEN_NOT_IN_PDF"
    const val ALWAYS_ALLOWED = "ALWAYS_ALLOWED"
}

object ToolBindingKind {
    const val BUILTIN_INTENT = "BUILTIN_INTENT"
    const val CUSTOM_URI = "CUSTOM_URI"
    const val HTTP_WEBHOOK = "HTTP_WEBHOOK"
}

object ToolPermissionMode {
    const val OFF = "OFF"
    const val ASK_FIRST = "ASK_FIRST"
    const val AUTO_RUN_SAFE_READ_ONLY = "AUTO_RUN_SAFE_READ_ONLY"
}

@Entity(
    tableName = "persona_documents",
    indices = [Index(value = ["personaId"])],
)
data class PersonaDocumentEntity(
    @PrimaryKey val docId: String,
    val personaId: String,
    val displayName: String,
    val localFilePath: String,
    val sha256: String,
    val pageCount: Int = 0,
    val chunkCount: Int = 0,
    val status: String = PersonaDocumentStatus.INDEXING,
    val errorMessage: String? = null,
    val addedAtEpochMs: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "persona_doc_chunks",
    indices = [
        Index(value = ["docId"]),
        Index(value = ["personaId"]),
    ],
    foreignKeys = [
        ForeignKey(
            entity = PersonaDocumentEntity::class,
            parentColumns = ["docId"],
            childColumns = ["docId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class PersonaChunkEntity(
    @PrimaryKey val chunkId: String,
    val docId: String,
    val personaId: String,
    val pageNumber: Int,
    val sectionHeading: String = "",
    val content: String,
)

/**
 * Projection row returned from SQLite FTS5 virtual table `persona_doc_chunks_fts`
 * using BM25 ranking scoped to a personaId.
 */
data class PersonaChunkFtsEntity(
    val chunkId: String,
    val docId: String,
    val personaId: String,
    val pageNumber: Int,
    val sectionHeading: String,
    val content: String,
    val bm25Rank: Double = 0.0,
)

@Entity(
    tableName = "persona_tool_bindings",
    indices = [Index(value = ["personaId"])],
)
data class PersonaToolBindingEntity(
    @PrimaryKey val bindingId: String,
    val personaId: String,
    val toolId: String,
    val displayName: String,
    val kind: String = ToolBindingKind.BUILTIN_INTENT,
    val uriOrUrlTemplate: String = "",
    val encryptedHeadersJson: String = "",
    val permissionMode: String = ToolPermissionMode.ASK_FIRST,
    val enabled: Boolean = true,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "everyday_quick_notes",
    indices = [Index(value = ["createdAtEpochMs"])],
)
data class QuickNoteEntity(
    @PrimaryKey val noteId: String,
    val title: String,
    val content: String,
    val sourceLabel: String = "Manual",
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
)
