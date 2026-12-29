package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.core.knowledge.ExtractedPdfPage
import com.example.core.knowledge.PdfIngestionWorker
import com.example.core.knowledge.PdfTextExtractor
import com.example.data.local.ForgePalDatabase
import com.example.data.local.dao.PersonaKnowledgeDao
import com.example.data.local.entity.PersonaChunkEntity
import com.example.data.local.entity.PersonaDocumentEntity
import com.example.data.local.entity.PersonaDocumentStatus
import com.example.data.local.entity.PersonaToolBindingEntity
import com.example.data.local.entity.QuickNoteEntity
import com.example.data.repository.PersonaCatalogRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EverydayDataAndPdfIngestionTest {

    @Test
    fun migration5To6_preservesPersonasCreatesKnowledgeTablesAndSupportsFts5Bm25AndCascadeDelete() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_5_6_test_${System.nanoTime()}.db"
        val callback = object : SupportSQLiteOpenHelper.Callback(5) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS personas (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        systemPrompt TEXT NOT NULL,
                        preferredProvider TEXT NOT NULL,
                        modelId TEXT,
                        temperature REAL NOT NULL,
                        contextLength INTEGER NOT NULL DEFAULT 4096,
                        governanceMode TEXT NOT NULL,
                        isAirGapped INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO personas (
                        id, name, systemPrompt, preferredProvider, modelId, temperature, contextLength, governanceMode, isAirGapped
                    ) VALUES (
                        'p_legacy', 'Legacy Helper', 'Be helpful', 'LOCAL', NULL, 0.5, 4096, 'OFF', 0
                    )
                    """.trimIndent(),
                )
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(callback)
                .build(),
        )
        val rawDb = helper.writableDatabase
        rawDb.execSQL("PRAGMA foreign_keys=ON")
        ForgePalDatabase.MIGRATION_5_6.migrate(rawDb)

        rawDb.query("SELECT id, category, isSpicy18Plus, allowOutsideFetch, outsideFetchMode, boundToolsJson, toneVerbosity FROM personas WHERE id = 'p_legacy'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("Everyday Helpers", c.getString(1))
            assertEquals(0, c.getInt(2))
            assertEquals(0, c.getInt(3))
            assertEquals("OFF", c.getString(4))
            assertEquals("[]", c.getString(5))
            assertEquals(0.5f, c.getFloat(6), 0.001f)
        }
        helper.close()
        context.deleteDatabase(dbName)

        // Now test full Room v6 + FTS5 BM25 triggers + disk cleanup
        val db = Room.inMemoryDatabaseBuilder(context, ForgePalDatabase::class.java)
            .addCallback(ForgePalDatabase.FTS5_CALLBACK)
            .allowMainThreadQueries()
            .build()
        try {
            val kDao = db.personaKnowledgeDao()
            val fakePdf = File(context.cacheDir, "manual_test_${System.nanoTime()}.pdf").apply { writeText("%PDF-1.4 stub") }
            kDao.upsertDocument(
                PersonaDocumentEntity(
                    docId = "d1",
                    personaId = "personaA",
                    displayName = "Boiler Manual.pdf",
                    localFilePath = fakePdf.absolutePath,
                    sha256 = "abc123",
                    pageCount = 20,
                    chunkCount = 2,
                    status = PersonaDocumentStatus.READY,
                ),
            )
            kDao.insertChunks(
                listOf(
                    PersonaChunkEntity(
                        chunkId = "c1",
                        docId = "d1",
                        personaId = "personaA",
                        pageNumber = 18,
                        sectionHeading = "Error E4",
                        content = "Reset pressure valve slowly when boiler error E4 appears on screen.",
                    ),
                    PersonaChunkEntity(
                        chunkId = "c2",
                        docId = "d1",
                        personaId = "personaA",
                        pageNumber = 3,
                        sectionHeading = "Introduction",
                        content = "Welcome to your home appliance quick start pamphlet.",
                    ),
                    PersonaChunkEntity(
                        chunkId = "c3",
                        docId = "d1",
                        personaId = "personaB",
                        pageNumber = 1,
                        sectionHeading = "Other Persona",
                        content = "Boiler error E4 should NOT leak into personaA results.",
                    ),
                ),
            )

            val hits = kDao.searchChunksFtsRaw(
                PersonaKnowledgeDao.buildFts5Query("\"boiler\" OR \"E4\"", "personaA", 4),
            )
            assertEquals("Expected only personaA match, got $hits", 1, hits.size)
            assertEquals("c1", hits.single().chunkId)
            assertEquals(18, hits.single().pageNumber)

            // Tool binding + quick note CRUD
            kDao.upsertBinding(
                PersonaToolBindingEntity(
                    bindingId = "b1",
                    personaId = "personaA",
                    toolId = "quick_notes",
                    displayName = "Quick Notes",
                ),
            )
            assertEquals(1, kDao.getBindingsForPersona("personaA").size)

            kDao.upsertQuickNote(
                QuickNoteEntity(
                    noteId = "n1",
                    title = "Valve reminder",
                    content = "Check boiler pressure monthly",
                ),
            )
            assertEquals(1, kDao.searchQuickNotes("pressure").size)

            // Disk + DB + FTS5 cleanup
            PdfIngestionWorker.deleteDocumentAndFiles(kDao, "d1")
            assertFalse("PDF file must be deleted from disk", fakePdf.exists())
            assertEquals(0, kDao.countChunksForPersona("personaA"))
            val hitsAfterDelete = kDao.searchChunksFtsRaw(
                PersonaKnowledgeDao.buildFts5Query("\"boiler\"", "personaA", 4),
            )
            assertEquals("FTS5 rows must be deleted by trigger", 0, hitsAfterDelete.size)
        } finally {
            db.close()
        }
    }

    @Test
    fun personaCatalog_seeds23DecoupledPresetsWith18PlusGatingCloneAndCardPortability() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, ForgePalDatabase::class.java)
            .addCallback(ForgePalDatabase.FTS5_CALLBACK)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = PersonaCatalogRepository(context, db.personaDao())
            val catalog = repo.loadCatalogFromAssets()
            assertEquals("Expected 23 seeded personas in catalog", 23, catalog.size)
            assertTrue("All catalog personas must be decoupled from models", catalog.all { it.modelId == null })

            val everyday = catalog.filter { it.category == "Everyday Helpers" }
            val nonSpicy = catalog.filter { !it.isSpicy18Plus }
            val spicy = catalog.filter { it.isSpicy18Plus }
            assertEquals(8, everyday.size)
            assertEquals(12, nonSpicy.size)
            assertEquals(11, spicy.size)
            assertTrue(everyday.none { it.isSpicy18Plus })
            assertTrue(catalog.all { it.systemPrompt.contains("self-harm", ignoreCase = true) })

            repo.ensureCatalogSeeded()
            // Idempotent re-seed
            repo.ensureCatalogSeeded()
            assertEquals(23, db.personaDao().countPersonas())

            val roast = spicy.first { it.name.contains("Roast Coach") }
            val cloned = repo.clonePersona(roast, "My Custom Roast")
            assertNotEquals(roast.id, cloned.id)
            assertEquals("My Custom Roast", cloned.name)

            val tuned = repo.updateToneSliders(cloned.id, sarcasm = 0.8f, verbosity = 0.3f, chaos = 0.6f)!!
            assertEquals(0.8f, tuned.toneSarcasm, 0.001f)
            assertEquals(0.3f, tuned.toneVerbosity, 0.001f)
            assertEquals(0.6f, tuned.toneChaos, 0.001f)

            val json = repo.exportPersonaCardJson(tuned)
            val reimported = repo.importPersonaCardJson(json).getOrThrow()
            assertEquals("My Custom Roast", reimported.name)
            assertEquals(0.8f, reimported.toneSarcasm, 0.001f)
            assertTrue(reimported.isSpicy18Plus)
        } finally {
            db.close()
        }
    }

    @Test
    fun pdfTextExtractor_chunksWithOverlapPreservesPageNumberAndFlagsScannedPdfs() {
        val longBody = (1..220).joinToString(" ") { "word$it" }
        val pages = listOf(
            ExtractedPdfPage(pageNumber = 1, text = "Safety Overview\n$longBody"),
            ExtractedPdfPage(pageNumber = 2, text = "Maintenance Schedule\nInspect filter every 30 days."),
        )
        val res = PdfTextExtractor.finalizeExtraction(pageCount = 2, pages = pages, extractorUsed = "test")
        assertFalse(res.isScannedNoText)
        assertTrue("Expected multiple overlapping chunks, got ${res.chunks.size}", res.chunks.size >= 3)
        val page1Chunks = res.chunks.filter { it.pageNumber == 1 }
        assertTrue(page1Chunks.size >= 2)
        // Verify overlap exists between chunk 0 tail and chunk 1 head
        val tailToken = page1Chunks[0].content.split(' ').last()
        assertTrue(
            "Expected overlap token '$tailToken' in next chunk",
            page1Chunks[1].content.contains(tailToken),
        )
        assertEquals("Safety Overview", page1Chunks[0].sectionHeading)
        assertEquals("Maintenance Schedule", res.chunks.last().sectionHeading)
        assertEquals(2, res.chunks.last().pageNumber)

        val scannedRes = PdfTextExtractor.finalizeExtraction(
            pageCount = 4,
            pages = listOf(ExtractedPdfPage(pageNumber = 1, text = "   \n ")),
            extractorUsed = "test",
        )
        assertTrue("Image-only PDF (< 30 chars) must be flagged SCANNED_NO_TEXT", scannedRes.isScannedNoText)
        assertTrue(scannedRes.chunks.isEmpty())
    }
}
