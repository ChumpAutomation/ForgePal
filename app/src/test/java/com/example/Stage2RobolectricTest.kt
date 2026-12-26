package com.example

import com.example.core.hardware.DeviceHardwareProfile
import com.example.core.hardware.StorageTelemetry
import com.example.core.hardware.VulkanCapability
import com.example.core.inference.AgentEvent
import com.example.core.inference.LlamaJniBridge
import com.example.core.inference.LlamaNativeBridge
import com.example.core.inference.LlamaStreamCallback
import com.example.core.inference.LocalLlamaEngine
import com.example.core.inference.ToolCallGrammar
import com.example.data.worker.ModelDownloadWorker
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage2RobolectricTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `resolveResumeDecision handles 206, 200, 416 complete, and 5xx retry`() {
        val partial = ModelDownloadWorker.resolveResumeDecision(
            httpCode = 206,
            existingBytes = 1024L,
            contentLength = 1024L,
            contentRangeHeader = "bytes 1024-2047/2048",
        )
        assertTrue(partial is ModelDownloadWorker.ResumeDecision.StreamToPart)
        partial as ModelDownloadWorker.ResumeDecision.StreamToPart
        assertTrue(partial.append)
        assertEquals(2048L, partial.totalBytes)

        val restart = ModelDownloadWorker.resolveResumeDecision(
            httpCode = 200,
            existingBytes = 512L,
            contentLength = 4096L,
            contentRangeHeader = null,
        )
        assertTrue(restart is ModelDownloadWorker.ResumeDecision.StreamToPart)
        assertFalse((restart as ModelDownloadWorker.ResumeDecision.StreamToPart).append)

        val complete = ModelDownloadWorker.resolveResumeDecision(
            httpCode = 416,
            existingBytes = 2048L,
            contentLength = 0L,
            contentRangeHeader = "bytes */2048",
        )
        assertTrue(complete is ModelDownloadWorker.ResumeDecision.AlreadyComplete)

        val retry = ModelDownloadWorker.resolveResumeDecision(
            httpCode = 503,
            existingBytes = 512L,
            contentLength = 0L,
            contentRangeHeader = null,
        )
        assertTrue(retry is ModelDownloadWorker.ResumeDecision.RetryableFailure)
    }

    @Test
    fun `parseToolCallProposal extracts structured JSON tool call`() {
        val raw = """{"tool":"file.search","arguments":{"query":"forgepal","limit":5}}"""
        val proposal = ToolCallGrammar.parseToolCallProposal(raw)
        assertNotNull(proposal)
        assertEquals("file.search", proposal?.toolName)
        assertTrue(proposal?.argumentsJson?.contains("\"forgepal\"") == true)
    }

    @Test
    fun `LocalLlamaEngine streams tokens, tool proposal, usage metrics, and completed`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeBridge = object : LlamaNativeBridge {
            override val isNativeAvailable: Boolean = true
            override val unavailableReason: String? = null
            override fun loadModel(path: String, nCtx: Int, nGpuLayers: Int): Boolean = true
            override fun unloadModel() = Unit
            override fun abortGeneration() = Unit
            override fun generateStream(
                prompt: String,
                systemPrompt: String,
                grammarGbnf: String?,
                callback: LlamaStreamCallback,
            ): Int {
                callback.onToken("""{"tool":"notes.save",""")
                callback.onToken(""""arguments":{"title":"Spec"}}""")
                callback.onMetrics(promptTokens = 24, generatedTokens = 12, elapsedMs = 200L)
                return LlamaJniBridge.STATUS_OK
            }
        }

        val engine = LocalLlamaEngine(
            hardwareProfiler = { sampleProfile(totalGb = 12f, availGb = 8f, lowMem = false) },
            bridge = fakeBridge,
            dispatcher = dispatcher,
        )

        val dummyModel: File = tempFolder.newFile("model.gguf").apply { writeBytes(ByteArray(1024)) }
        val load = engine.loadModel(dummyModel, nCtx = 2048, nGpuLayers = 8)
        assertTrue(load.success)

        val events = engine.generate(
            prompt = "Save a note",
            systemPrompt = "Emit JSON tool calls.",
            grammarGbnf = ToolCallGrammar.STRICT_TOOL_ENVELOPE_GBNF,
        ).toList()

        assertEquals(2, events.count { it is AgentEvent.TokenChunk })
        val proposal = events.filterIsInstance<AgentEvent.ToolCallProposal>().single()
        assertEquals("notes.save", proposal.toolName)
        val metrics = events.filterIsInstance<AgentEvent.UsageMetrics>().single()
        assertEquals(24, metrics.promptTokens)
        assertEquals(12, metrics.generatedTokens)
        val done = events.filterIsInstance<AgentEvent.Completed>().single()
        assertFalse(done.aborted)
        assertEquals(null, done.errorMessage)
    }

    @Test
    fun `LocalLlamaEngine blocks loading under low memory pressure`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var loadInvoked = false
        val fakeBridge = object : LlamaNativeBridge {
            override val isNativeAvailable: Boolean = true
            override val unavailableReason: String? = null
            override fun loadModel(path: String, nCtx: Int, nGpuLayers: Int): Boolean {
                loadInvoked = true
                return true
            }
            override fun unloadModel() = Unit
            override fun generateStream(
                prompt: String,
                systemPrompt: String,
                grammarGbnf: String?,
                callback: LlamaStreamCallback,
            ): Int = 0
            override fun abortGeneration() = Unit
        }

        val engine = LocalLlamaEngine(
            hardwareProfiler = { sampleProfile(totalGb = 4f, availGb = 0.6f, lowMem = true) },
            bridge = fakeBridge,
            dispatcher = dispatcher,
        )

        val dummyModel = tempFolder.newFile("large.gguf").apply { writeBytes(ByteArray(4096)) }
        val result = engine.loadModel(dummyModel)
        assertFalse(result.success)
        assertFalse(loadInvoked)
    }

    private fun sampleProfile(totalGb: Float, availGb: Float, lowMem: Boolean): DeviceHardwareProfile {
        val gib = DeviceHardwareProfile.BYTES_PER_GIB
        return DeviceHardwareProfile(
            totalMemBytes = (totalGb * gib).toLong(),
            availMemBytes = (availGb * gib).toLong(),
            isLowMemory = lowMem,
            socModel = "Snapdragon 8 Gen 3",
            socManufacturer = "Qualcomm",
            abi = "arm64-v8a",
            cpuCores = 8,
            hasI8mm = true,
            hasDotProd = true,
            vulkan = VulkanCapability(supported = true, hardwareLevel = 1),
            storage = StorageTelemetry(totalDiskGb = 128f, freeDiskGb = 64f, modelsUsedGb = 1f),
        )
    }

    @Test
    fun `isValidHttpsUrl and resolveRepoPageUrl handle Hugging Face URLs safely`() {
        assertTrue(
            ModelDownloadWorker.isValidHttpsUrl(
                "https://huggingface.co/Qwen/Qwen3.5-0.8B-GGUF/resolve/main/qwen3.5-0.8b-q4_k_m.gguf",
            ),
        )
        assertFalse(ModelDownloadWorker.isValidHttpsUrl("http://huggingface.co/a/b.gguf"))
        assertFalse(ModelDownloadWorker.isValidHttpsUrl("not a url"))
        assertFalse(ModelDownloadWorker.isValidHttpsUrl(""))
        assertFalse(ModelDownloadWorker.isValidHttpsUrl(null))

        assertEquals(
            "https://huggingface.co/Qwen/Qwen3.5-0.8B-GGUF",
            ModelDownloadWorker.resolveRepoPageUrl(
                "https://huggingface.co/Qwen/Qwen3.5-0.8B-GGUF/resolve/main/qwen3.5-0.8b-q4_k_m.gguf",
            ),
        )
        assertEquals(
            "https://example.com/weights.gguf",
            ModelDownloadWorker.resolveRepoPageUrl("https://example.com/weights.gguf"),
        )
    }
}
