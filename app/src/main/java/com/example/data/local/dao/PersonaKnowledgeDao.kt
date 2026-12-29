package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import com.example.data.local.entity.PersonaChunkEntity
import com.example.data.local.entity.PersonaChunkFtsEntity
import com.example.data.local.entity.PersonaDocumentEntity
import com.example.data.local.entity.PersonaToolBindingEntity
import com.example.data.local.entity.QuickNoteEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PersonaKnowledgeDao {

    // --- Persona Documents ---
    @Query("SELECT * FROM persona_documents WHERE personaId = :personaId ORDER BY addedAtEpochMs DESC")
    fun observeDocumentsForPersona(personaId: String): Flow<List<PersonaDocumentEntity>>

    @Query("SELECT * FROM persona_documents WHERE personaId = :personaId ORDER BY addedAtEpochMs DESC")
    suspend fun getDocumentsForPersona(personaId: String): List<PersonaDocumentEntity>

    @Query("SELECT * FROM persona_documents WHERE docId = :docId LIMIT 1")
    suspend fun getDocumentById(docId: String): PersonaDocumentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDocument(document: PersonaDocumentEntity)

    @Query(
        """
        UPDATE persona_documents
        SET status = :status, pageCount = :pageCount, chunkCount = :chunkCount, errorMessage = :errorMessage
        WHERE docId = :docId
        """,
    )
    suspend fun updateDocumentStatus(
        docId: String,
        status: String,
        pageCount: Int,
        chunkCount: Int,
        errorMessage: String?,
    )

    @Query("DELETE FROM persona_documents WHERE docId = :docId")
    suspend fun deleteDocumentById(docId: String)

    @Query("DELETE FROM persona_documents WHERE personaId = :personaId")
    suspend fun deleteDocumentsForPersona(personaId: String)

    // --- Persona Document Chunks + FTS5 ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChunks(chunks: List<PersonaChunkEntity>)

    @Query("DELETE FROM persona_doc_chunks WHERE docId = :docId")
    suspend fun deleteChunksForDoc(docId: String)

    @Query("SELECT * FROM persona_doc_chunks WHERE docId = :docId ORDER BY pageNumber ASC, chunkId ASC")
    suspend fun getChunksForDoc(docId: String): List<PersonaChunkEntity>

    @Query("SELECT COUNT(*) FROM persona_doc_chunks WHERE personaId = :personaId")
    suspend fun countChunksForPersona(personaId: String): Int

    @RawQuery(observedEntities = [PersonaChunkEntity::class])
    suspend fun searchChunksFtsRaw(query: SupportSQLiteQuery): List<PersonaChunkFtsEntity>

    // --- Tool Bindings ---
    @Query("SELECT * FROM persona_tool_bindings ORDER BY createdAtEpochMs DESC")
    fun observeAllBindings(): Flow<List<PersonaToolBindingEntity>>

    @Query("SELECT * FROM persona_tool_bindings WHERE personaId = :personaId ORDER BY createdAtEpochMs DESC")
    fun observeBindingsForPersona(personaId: String): Flow<List<PersonaToolBindingEntity>>

    @Query("SELECT * FROM persona_tool_bindings WHERE personaId = :personaId ORDER BY createdAtEpochMs DESC")
    suspend fun getBindingsForPersona(personaId: String): List<PersonaToolBindingEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBinding(binding: PersonaToolBindingEntity)

    @Query("DELETE FROM persona_tool_bindings WHERE bindingId = :bindingId")
    suspend fun deleteBindingById(bindingId: String)

    @Query("DELETE FROM persona_tool_bindings WHERE personaId = :personaId")
    suspend fun deleteBindingsForPersona(personaId: String)

    // --- Quick Notes ---
    @Query("SELECT * FROM everyday_quick_notes ORDER BY updatedAtEpochMs DESC")
    fun observeQuickNotes(): Flow<List<QuickNoteEntity>>

    @Query(
        """
        SELECT * FROM everyday_quick_notes
        WHERE title LIKE '%' || :query || '%' OR content LIKE '%' || :query || '%'
        ORDER BY updatedAtEpochMs DESC
        """,
    )
    suspend fun searchQuickNotes(query: String): List<QuickNoteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertQuickNote(note: QuickNoteEntity)

    @Query("DELETE FROM everyday_quick_notes WHERE noteId = :noteId")
    suspend fun deleteQuickNote(noteId: String)

    companion object {
        fun buildFts5Query(
            sanitizedMatch: String,
            personaId: String,
            limit: Int,
            useFts5Bm25: Boolean = com.example.data.local.ForgePalDatabase.isFts5Supported,
        ): SimpleSQLiteQuery = if (useFts5Bm25) {
            SimpleSQLiteQuery(
                """
                SELECT chunkId, documentId AS docId, personaId, CAST(pageNumber AS INTEGER) AS pageNumber,
                       sectionHeading, content, bm25(persona_doc_chunks_fts) AS bm25Rank
                FROM persona_doc_chunks_fts
                WHERE persona_doc_chunks_fts MATCH ? AND personaId = ?
                ORDER BY bm25Rank ASC
                LIMIT ?
                """.trimIndent(),
                arrayOf<Any>(sanitizedMatch, personaId, limit.coerceIn(1, 20)),
            )
        } else {
            SimpleSQLiteQuery(
                """
                SELECT chunkId, documentId AS docId, personaId, CAST(pageNumber AS INTEGER) AS pageNumber,
                       sectionHeading, content, 0.0 AS bm25Rank
                FROM persona_doc_chunks_fts
                WHERE persona_doc_chunks_fts MATCH ? AND personaId = ?
                LIMIT ?
                """.trimIndent(),
                arrayOf<Any>(sanitizedMatch, personaId, limit.coerceIn(1, 20)),
            )
        }
    }
}
