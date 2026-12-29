package com.example.core.knowledge

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File

data class ExtractedPdfPage(
    val pageNumber: Int,
    val text: String,
)

data class ExtractedPdfChunk(
    val chunkIndex: Int,
    val pageNumber: Int,
    val sectionHeading: String,
    val content: String,
)

data class PdfExtractionResult(
    val pageCount: Int,
    val totalExtractedChars: Int,
    val isScannedNoText: Boolean,
    val extractorUsed: String,
    val chunks: List<ExtractedPdfChunk>,
)

/**
 * Hybrid page-by-page PDF text extractor:
 * - Android 15+ (and Android 12-14 with S SDK Extension >= 13): attempts native
 *   `PdfRenderer` / `PdfRendererPreV` `getTextContents()` via reflection.
 * - Older API levels or fallback: streams pages one at a time via `pdfbox-android`.
 * Every file descriptor, renderer, page, and PDDocument is closed in `.use {}` / `finally`.
 */
class PdfTextExtractor(
    private val context: Context,
) {
    fun extractAndChunk(
        pdfFile: File,
        chunkSizeChars: Int = DEFAULT_CHUNK_SIZE_CHARS,
        overlapChars: Int = DEFAULT_CHUNK_OVERLAP_CHARS,
        onPageProgress: ((donePages: Int, totalPages: Int) -> Unit)? = null,
    ): PdfExtractionResult {
        require(pdfFile.isFile) { "PDF file not found: ${pdfFile.absolutePath}" }

        if (supportsNativePdfTextExtraction()) {
            val nativeRes = runCatching {
                extractWithNativePdfRenderer(pdfFile, chunkSizeChars, overlapChars, onPageProgress)
            }.getOrNull()
            if (nativeRes != null && !nativeRes.isScannedNoText) {
                return nativeRes
            }
        }

        return extractWithPdfBox(pdfFile, chunkSizeChars, overlapChars, onPageProgress)
    }

    private fun supportsNativePdfTextExtraction(): Boolean {
        if (Build.VERSION.SDK_INT >= 35) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return runCatching {
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13
            }.getOrDefault(false)
        }
        return false
    }

    private fun extractWithNativePdfRenderer(
        pdfFile: File,
        chunkSizeChars: Int,
        overlapChars: Int,
        onPageProgress: ((Int, Int) -> Unit)?,
    ): PdfExtractionResult? {
        val pages = mutableListOf<ExtractedPdfPage>()
        var pageCount = 0
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            if (Build.VERSION.SDK_INT >= 35) {
                val renderer = PdfRenderer(pfd)
                try {
                    pageCount = renderer.pageCount
                    for (idx in 0 until pageCount) {
                        val page = renderer.openPage(idx)
                        try {
                            val pageText = readPageTextViaReflection(page).orEmpty()
                            pages += ExtractedPdfPage(pageNumber = idx + 1, text = pageText)
                        } finally {
                            page.close()
                        }
                        onPageProgress?.invoke(idx + 1, pageCount)
                    }
                } finally {
                    renderer.close()
                }
            } else {
                val preVClass = runCatching { Class.forName("android.graphics.pdf.PdfRendererPreV") }.getOrNull()
                    ?: return null
                val ctor = preVClass.getConstructor(ParcelFileDescriptor::class.java)
                val renderer = ctor.newInstance(pfd)
                try {
                    pageCount = preVClass.getMethod("getPageCount").invoke(renderer) as? Int ?: 0
                    val openPage = preVClass.getMethod("openPage", Int::class.javaPrimitiveType)
                    for (idx in 0 until pageCount) {
                        val page = openPage.invoke(renderer, idx) ?: continue
                        try {
                            val pageText = readPageTextViaReflection(page).orEmpty()
                            pages += ExtractedPdfPage(pageNumber = idx + 1, text = pageText)
                        } finally {
                            runCatching { page.javaClass.getMethod("close").invoke(page) }
                        }
                        onPageProgress?.invoke(idx + 1, pageCount)
                    }
                } finally {
                    runCatching { preVClass.getMethod("close").invoke(renderer) }
                }
            }
        }
        return finalizeExtraction(
            pageCount = pageCount,
            pages = pages,
            extractorUsed = "android_pdf_renderer",
            chunkSizeChars = chunkSizeChars,
            overlapChars = overlapChars,
        )
    }

    private fun readPageTextViaReflection(page: Any): String? {
        val getTextMethod = page.javaClass.methods.firstOrNull {
            it.name == "getTextContents" && it.parameterCount == 0
        } ?: return null
        val contents = getTextMethod.invoke(page) as? List<*> ?: return null
        val sb = StringBuilder()
        for (item in contents) {
            if (item == null) continue
            val text = runCatching {
                item.javaClass.getMethod("getText").invoke(item) as? String
            }.getOrNull()
            if (!text.isNullOrBlank()) {
                sb.appendLine(text)
            }
        }
        return sb.toString()
    }

    private fun extractWithPdfBox(
        pdfFile: File,
        chunkSizeChars: Int,
        overlapChars: Int,
        onPageProgress: ((Int, Int) -> Unit)?,
    ): PdfExtractionResult {
        runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
        val pages = mutableListOf<ExtractedPdfPage>()
        var pageCount = 0

        PDDocument.load(pdfFile).use { document ->
            pageCount = document.numberOfPages
            val stripper = PDFTextStripper()
            for (pageNum in 1..pageCount) {
                stripper.startPage = pageNum
                stripper.endPage = pageNum
                val pageText = stripper.getText(document).orEmpty()
                pages += ExtractedPdfPage(pageNumber = pageNum, text = pageText)
                onPageProgress?.invoke(pageNum, pageCount)
            }
        }

        return finalizeExtraction(
            pageCount = pageCount,
            pages = pages,
            extractorUsed = "pdfbox_android",
            chunkSizeChars = chunkSizeChars,
            overlapChars = overlapChars,
        )
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE_CHARS = 700
        const val DEFAULT_CHUNK_OVERLAP_CHARS = 100
        const val SCANNED_NO_TEXT_THRESHOLD_CHARS = 30

        fun finalizeExtraction(
            pageCount: Int,
            pages: List<ExtractedPdfPage>,
            extractorUsed: String,
            chunkSizeChars: Int = DEFAULT_CHUNK_SIZE_CHARS,
            overlapChars: Int = DEFAULT_CHUNK_OVERLAP_CHARS,
        ): PdfExtractionResult {
            val totalChars = pages.sumOf { it.text.trim().length }
            val isScanned = totalChars < SCANNED_NO_TEXT_THRESHOLD_CHARS
            val chunks = if (isScanned) {
                emptyList()
            } else {
                chunkPages(pages, chunkSizeChars, overlapChars)
            }
            return PdfExtractionResult(
                pageCount = pageCount.coerceAtLeast(pages.size),
                totalExtractedChars = totalChars,
                isScannedNoText = isScanned,
                extractorUsed = extractorUsed,
                chunks = chunks,
            )
        }

        fun chunkPages(
            pages: List<ExtractedPdfPage>,
            chunkSizeChars: Int = DEFAULT_CHUNK_SIZE_CHARS,
            overlapChars: Int = DEFAULT_CHUNK_OVERLAP_CHARS,
        ): List<ExtractedPdfChunk> {
            val safeSize = chunkSizeChars.coerceAtLeast(100)
            val safeOverlap = overlapChars.coerceIn(0, safeSize / 2)
            val step = (safeSize - safeOverlap).coerceAtLeast(1)
            val out = mutableListOf<ExtractedPdfChunk>()
            var chunkIndex = 0
            var currentHeading = ""

            for (page in pages) {
                val normalized = page.text
                    .replace("\r\n", "\n")
                    .replace(Regex("[ \t]+"), " ")
                    .replace(Regex("\n{3,}"), "\n\n")
                    .trim()
                if (normalized.isEmpty()) continue

                val headingCandidate = normalized.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { line ->
                        line.length in 3..80 &&
                            !line.endsWith(".") &&
                            line.any { it.isLetter() }
                    }
                if (!headingCandidate.isNullOrBlank()) {
                    currentHeading = headingCandidate
                }

                var start = 0
                while (start < normalized.length) {
                    val rawEnd = (start + safeSize).coerceAtMost(normalized.length)
                    var end = rawEnd
                    if (rawEnd < normalized.length) {
                        val lastSpace = normalized.lastIndexOf(' ', rawEnd)
                        if (lastSpace > start + (safeSize / 2)) {
                            end = lastSpace
                        }
                    }
                    val slice = normalized.substring(start, end).trim()
                    if (slice.isNotEmpty()) {
                        out += ExtractedPdfChunk(
                            chunkIndex = chunkIndex++,
                            pageNumber = page.pageNumber,
                            sectionHeading = currentHeading,
                            content = slice,
                        )
                    }
                    if (end >= normalized.length) break
                    start = (end - safeOverlap).coerceAtLeast(start + step.coerceAtMost(end - start))
                }
            }
            return out
        }
    }
}
