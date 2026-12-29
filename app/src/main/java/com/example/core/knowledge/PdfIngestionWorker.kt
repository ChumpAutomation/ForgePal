package com.example.core.knowledge

import android.content.Context
import android.net.Uri
import android.os.StatFs
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.data.local.ForgePalDatabase
import com.example.data.local.dao.PersonaKnowledgeDao
import com.example.data.local.entity.PersonaChunkEntity
import com.example.data.local.entity.PersonaDocumentEntity
import com.example.data.local.entity.PersonaDocumentStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * Streams a SAF-selected PDF into `filesDir/persona_docs/<personaId>/<docId>.pdf`,
 * verifies storage headroom, extracts text page-by-page without loading whole PDFs
 * into RAM, and stores chunks in Room (auto-indexed into FTS5 via SQLite triggers).
 */
class PdfIngestionWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val personaId = inputData.getString(KEY_PERSONA_ID)?.trim().orEmpty()
        val uriString = inputData.getString(KEY_PDF_URI)?.trim().orEmpty()
        val displayName = inputData.getString(KEY_DISPLAY_NAME)?.trim().orEmpty().ifEmpty { "Document.pdf" }
        val docId = inputData.getString(KEY_DOC_ID)?.trim().orEmpty().ifEmpty { "doc_${UUID.randomUUID().toString().take(8)}" }

        if (personaId.isEmpty() || uriString.isEmpty()) {
            return@withContext Result.failure(workDataOf("error" to "Missing personaId or PDF URI."))
        }

        val db = ForgePalDatabase.getInstance(applicationContext)
        val dao = db.personaKnowledgeDao()
        val docDir = personaDocsDir(applicationContext, personaId)
        val destFile = File(docDir, "${sanitizeSegment(docId)}.pdf")

        try {
            val uri = Uri.parse(uriString)
            val estSize = queryUriSizeBytes(applicationContext, uri)
            val freeBytes = runCatching { StatFs(docDir.absolutePath).availableBytes }.getOrDefault(docDir.usableSpace)
            val requiredBytes = (estSize * 2L) + MIN_FREE_HEADROOM_BYTES
            if (freeBytes < requiredBytes) {
                return@withContext Result.failure(
                    workDataOf(
                        "error" to "Not enough free storage to import '$displayName' (need ~${requiredBytes / (1024L * 1024L)} MB free).",
                    ),
                )
            }

            dao.upsertDocument(
                PersonaDocumentEntity(
                    docId = docId,
                    personaId = personaId,
                    displayName = displayName,
                    localFilePath = destFile.absolutePath,
                    sha256 = "",
                    status = PersonaDocumentStatus.INDEXING,
                ),
            )

            setProgress(workDataOf("docId" to docId, "percent" to 5))

            val md = MessageDigest.getInstance("SHA-256")
            val input = applicationContext.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Cannot open selected PDF stream.")
            input.use { zin ->
                FileOutputStream(destFile).use { fout ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = zin.read(buf)
                        if (read <= 0) break
                        md.update(buf, 0, read)
                        fout.write(buf, 0, read)
                    }
                }
            }
            val sha256 = md.digest().joinToString("") { "%02x".format(it) }

            dao.upsertDocument(
                PersonaDocumentEntity(
                    docId = docId,
                    personaId = personaId,
                    displayName = displayName,
                    localFilePath = destFile.absolutePath,
                    sha256 = sha256,
                    status = PersonaDocumentStatus.INDEXING,
                ),
            )

            val extractor = PdfTextExtractor(applicationContext)
            val extracted = extractor.extractAndChunk(destFile) { done, total ->
                val pct = 15 + ((done * 75) / total.coerceAtLeast(1))
                setProgressAsync(workDataOf("docId" to docId, "percent" to pct.coerceIn(15, 90)))
            }

            currentCoroutineContext().ensureActive()
            dao.deleteChunksForDoc(docId)

            if (extracted.isScannedNoText) {
                dao.updateDocumentStatus(
                    docId = docId,
                    status = PersonaDocumentStatus.SCANNED_NO_TEXT,
                    pageCount = extracted.pageCount,
                    chunkCount = 0,
                    errorMessage = "No selectable text found (appears to be a scanned image PDF).",
                )
            } else {
                val entities = extracted.chunks.map { ch ->
                    PersonaChunkEntity(
                        chunkId = "${docId}_p${ch.pageNumber}_c${ch.chunkIndex}",
                        docId = docId,
                        personaId = personaId,
                        pageNumber = ch.pageNumber,
                        sectionHeading = ch.sectionHeading,
                        content = ch.content,
                    )
                }
                entities.chunked(100).forEach { batch ->
                    currentCoroutineContext().ensureActive()
                    dao.insertChunks(batch)
                }
                dao.updateDocumentStatus(
                    docId = docId,
                    status = PersonaDocumentStatus.READY,
                    pageCount = extracted.pageCount,
                    chunkCount = entities.size,
                    errorMessage = null,
                )
            }

            setProgress(workDataOf("docId" to docId, "percent" to 100))
            Result.success(workDataOf("docId" to docId, "chunkCount" to extracted.chunks.size))
        } catch (ce: CancellationException) {
            dao.updateDocumentStatus(docId, PersonaDocumentStatus.FAILED, 0, 0, "Indexing cancelled.")
            destFile.delete()
            throw ce
        } catch (t: Throwable) {
            val msg = t.message ?: "PDF indexing failed."
            dao.updateDocumentStatus(docId, PersonaDocumentStatus.FAILED, 0, 0, msg)
            destFile.delete()
            Result.failure(workDataOf("error" to msg, "docId" to docId))
        }
    }

    companion object {
        const val KEY_PERSONA_ID = "persona_id"
        const val KEY_PDF_URI = "pdf_uri"
        const val KEY_DISPLAY_NAME = "display_name"
        const val KEY_DOC_ID = "doc_id"
        const val PERSONA_DOCS_ROOT = "persona_docs"
        const val MIN_FREE_HEADROOM_BYTES = 50L * 1024L * 1024L

        fun personaDocsDir(context: Context, personaId: String): File =
            File(File(context.filesDir, PERSONA_DOCS_ROOT), sanitizeSegment(personaId)).apply {
                if (!exists()) mkdirs()
            }

        fun enqueuePdfImport(
            context: Context,
            personaId: String,
            pdfUri: Uri,
            displayName: String,
        ): String {
            val docId = "doc_${UUID.randomUUID().toString().take(8)}"
            val request = OneTimeWorkRequestBuilder<PdfIngestionWorker>()
                .setInputData(
                    workDataOf(
                        KEY_PERSONA_ID to personaId,
                        KEY_PDF_URI to pdfUri.toString(),
                        KEY_DISPLAY_NAME to displayName,
                        KEY_DOC_ID to docId,
                    ),
                )
                .build()
            WorkManager.getInstance(context).enqueue(request)
            return docId
        }

        /**
         * Deletes both the on-disk PDF file and its Room + FTS5 rows (cascade + triggers).
         */
        suspend fun deleteDocumentAndFiles(
            dao: PersonaKnowledgeDao,
            docId: String,
        ) {
            val doc = dao.getDocumentById(docId)
            if (doc != null) {
                runCatching {
                    val f = File(doc.localFilePath)
                    if (f.exists()) f.delete()
                }
            }
            dao.deleteChunksForDoc(docId)
            dao.deleteDocumentById(docId)
        }

        /**
         * Deletes all PDFs, chunks, FTS5 entries, and tool bindings owned by [personaId].
         */
        suspend fun deletePersonaKnowledge(
            context: Context,
            dao: PersonaKnowledgeDao,
            personaId: String,
        ) {
            val docs = dao.getDocumentsForPersona(personaId)
            docs.forEach { doc ->
                runCatching {
                    val f = File(doc.localFilePath)
                    if (f.exists()) f.delete()
                }
            }
            runCatching {
                val dir = File(File(context.filesDir, PERSONA_DOCS_ROOT), sanitizeSegment(personaId))
                if (dir.exists()) dir.deleteRecursively()
            }
            dao.deleteDocumentsForPersona(personaId)
            dao.deleteBindingsForPersona(personaId)
        }

        private fun sanitizeSegment(raw: String): String =
            raw.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "item" }

        private fun queryUriSizeBytes(context: Context, uri: Uri): Long {
            return runCatching {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getLong(0).coerceAtLeast(0L) else 0L
                } ?: 0L
            }.getOrDefault(0L)
        }
    }
}
