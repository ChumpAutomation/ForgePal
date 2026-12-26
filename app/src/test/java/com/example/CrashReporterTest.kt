package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.core.diagnostics.CrashReportKind
import com.example.core.diagnostics.CrashReporter
import com.example.core.diagnostics.DiagnosticModelInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CrashReporterTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        CrashReporter.install(ctx)
        CrashReporter.clearAllReports()
    }

    @Test
    fun crashReporter_capturesPendingNativeMarkerOnNextInstall() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val marker = File(File(ctx.filesDir, "crash_reports"), "pending_native_marker.txt")
        marker.parentFile?.mkdirs()
        marker.writeText("2026-12-20T10:00:00.000Z | LlamaContext.init file=test.gguf mmap=false")

        CrashReporter.install(ctx)

        val banner = CrashReporter.unseenCrashBanner.value
        assertNotNull(banner)
        assertEquals(CrashReportKind.UNCLEAN_NATIVE_OP, banner!!.kind)
        assertTrue(banner.fullText.contains("LlamaContext.init file=test.gguf"))
        assertFalse("Marker file should be deleted after conversion", marker.exists())
        CrashReporter.dismissCrashBanner()
    }

    @Test
    fun crashReporter_sanitizesSecretsAndBuildsDiagnosticReport() {
        CrashReporter.breadcrumb("cloud.req Bearer secret-token-12345 key=sk-abcdef1234567890")
        val report = CrashReporter.buildDiagnosticReport(
            hardwareProfile = null,
            activePersonaSummary = "Forge Core (LOCAL)",
            models = listOf(
                DiagnosticModelInfo(
                    id = "m1",
                    name = "Demo",
                    fileName = "demo.gguf",
                    status = "READY",
                    filePath = null,
                ),
            ),
        )
        assertFalse(report.contains("secret-token-12345"))
        assertFalse(report.contains("sk-abcdef1234567890"))
        assertTrue(report.contains("Predicted llamacpp-kotlin .so:"))
        assertTrue(report.contains("Demo (m1) [READY]"))
    }

    @Test
    fun crashReporter_predictsLlamaLibraryVariant() {
        assertEquals(
            "librnllama_v8_2_dotprod_i8mm.so",
            CrashReporter.predictLlamaLibraryVariant(
                supportedAbis = arrayOf("arm64-v8a"),
                cpuFeaturesLine = "Features : asimd aes crc32 asimddp i8mm",
            ),
        )
        assertEquals(
            "librnllama_v8_2_dotprod.so",
            CrashReporter.predictLlamaLibraryVariant(
                supportedAbis = arrayOf("arm64-v8a"),
                cpuFeaturesLine = "Features : asimd aes crc32 asimddp",
            ),
        )
        assertEquals(
            "librnllama_v8.so",
            CrashReporter.predictLlamaLibraryVariant(
                supportedAbis = arrayOf("arm64-v8a"),
                cpuFeaturesLine = "Features : fp asimd",
            ),
        )
        assertEquals(
            "librnllama_x86_64.so",
            CrashReporter.predictLlamaLibraryVariant(
                supportedAbis = arrayOf("x86_64"),
                cpuFeaturesLine = "",
            ),
        )
    }

    @Test
    fun mainActivity_opensCrashReportsDialogAndSwitchesTabs() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_crash_reports_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("crash_reports_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("crash_tab_live").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("crash_copy_button").assertIsDisplayed()
        composeRule.onNodeWithTag("crash_save_button").assertIsDisplayed()
        composeRule.onNodeWithTag("crash_share_button").assertIsDisplayed()
        composeRule.onNodeWithTag("crash_dialog_close_button").performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun crashReporter_formatsBinaryAndPlainTextTraces() {
        val plain = "----- pid 1234 at 2026-12-20 -----\n\"main\" prio=5 tid=1 Runnable\n"
        val plainBytes = plain.toByteArray(Charsets.UTF_8)
        assertEquals(plain.trim(), CrashReporter.formatTraceSnippet(plainBytes, plainBytes.size))

        val binary = byteArrayOf(0x0A, 0x10, 0x00, 0xFF.toByte(), 0x82.toByte()) +
            "SIGABRT".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(0x00, 0x01, 0xFE.toByte(), 0x99.toByte()) +
            "fdsan: attempted to close file descriptor 159".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(0x00, 0x12, 0xE2.toByte(), 0xFF.toByte()) +
            "ab".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(0x00, 0xFF.toByte())
        val formatted = CrashReporter.formatTraceSnippet(binary, binary.size)
        assertTrue(formatted.contains("SIGABRT"))
        assertTrue(formatted.contains("fdsan: attempted to close file descriptor 159"))
        assertFalse(formatted.contains('\uFFFD'))
        assertFalse(formatted.lines().contains("ab"))
    }

    @Test
    fun crashReporter_filtersNativeLogsAndExtractsRootCause() {
        val raw = listOf(
            "12-20 14:11:22.840 I/Choreographer(17051): Skipped 3 frames",
            "12-20 14:11:22.900 I/llama(17051): llama_model_load_from_file_impl: arch = qwen35",
            "12-20 14:11:23.700 E/llama(17051): llama_model_load: error loading model: missing tensor 'blk.0.ssm_a.weight'",
            "12-20 14:11:23.710 E/RNLlama(17051): failed to load model from file pointer Bearer secret-token-99999",
            "12-20 14:11:23.715 E/RNLlama(17051): llama_model_load_from_file failed: see preceding llama.cpp native log lines",
        )
        val filtered = CrashReporter.filterNativeLogLines(raw, maxLines = 10)
        assertFalse(filtered.contains("Choreographer"))
        assertFalse(filtered.contains("secret-token-99999"))
        assertTrue(filtered.contains("missing tensor 'blk.0.ssm_a.weight'"))
        val topError = CrashReporter.extractTopNativeError(filtered)
        assertNotNull(topError)
        assertTrue(topError!!.contains("missing tensor 'blk.0.ssm_a.weight'"))
        assertFalse(topError.contains("see preceding llama.cpp native log lines"))
    }
}
