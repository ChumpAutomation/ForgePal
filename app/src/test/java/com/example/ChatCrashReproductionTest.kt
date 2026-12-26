package com.example

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.hardware.DeviceHardwareProfile
import com.example.core.hardware.StorageTelemetry
import com.example.core.hardware.VulkanCapability
import com.example.core.inference.AgentEvent
import com.example.core.inference.ChatTurn
import com.example.core.inference.GgufInspectionResult
import com.example.core.inference.GgufInspector
import com.example.core.inference.InferenceRequest
import com.example.core.inference.LlamaJniBridge
import com.example.core.inference.LlamaNativeBridge
import com.example.core.inference.LlamaStreamCallback
import com.example.core.inference.LocalLlamaEngine
import com.example.core.inference.ModelProviderRouter
import com.example.core.inference.OpenRouterCloudEngine
import com.example.core.security.ApiCredentialStore
import com.example.data.local.ForgePalDatabase
import com.example.data.local.entity.ChatMessageEntity
import com.example.data.local.entity.ChatSessionEntity
import com.example.data.local.entity.GovernanceMode
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.MessageRole
import com.example.data.local.entity.PersonaEntity
import com.example.data.repository.ChatRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChatCrashReproductionTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun mainActivity_sendMessage_doesNotCrashJvmOrCompose() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_prompt_input").performTextInput("Hello model")
        composeRule.onNodeWithTag("chat_send_button").performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun chatRepository_multiTurn_preservesPreviousMessages() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = Room.inMemoryDatabaseBuilder(context, ForgePalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = ChatRepository(db.chatDao())
            repo.createOrUpdateSession(
                ChatSessionEntity(id = "s1", title = "First", personaId = "p1"),
            )
            repo.appendMessage(
                ChatMessageEntity(
                    sessionId = "s1",
                    role = MessageRole.USER,
                    content = "turn 1",
                ),
            )
            repo.createOrUpdateSession(
                ChatSessionEntity(id = "s1", title = "Second", personaId = "p1"),
            )
            val msgs = repo.observeMessages("s1").first()
            assertEquals("Existing messages must survive session metadata updates", 1, msgs.size)
            assertEquals("turn 1", msgs[0].content)
        } finally {
            db.close()
        }
    }

    @Test
    fun ggufInspector_rejectsHtmlAndUnsupportedArchAndAcceptsValidHeader() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()

        val htmlFile = File(ctx.cacheDir, "fake_404.gguf").apply {
            writeText("<html><body>404 Not Found</body></html>")
        }
        assertTrue(GgufInspector.inspect(htmlFile) is GgufInspectionResult.Invalid)

        val lfm3File = File(ctx.cacheDir, "lfm3.gguf").apply {
            writeBytes(buildMinimalGgufHeader(version = 3, tensorCount = 10L, architecture = "lfm3"))
        }
        val lfm3Res = GgufInspector.inspect(lfm3File)
        assertTrue(lfm3Res is GgufInspectionResult.Invalid)
        assertTrue((lfm3Res as GgufInspectionResult.Invalid).reason.contains("lfm3"))

        val validFile = File(ctx.cacheDir, "qwen.gguf").apply {
            writeBytes(buildMinimalGgufHeader(version = 3, tensorCount = 128L, architecture = "qwen35"))
        }
        val validRes = GgufInspector.inspect(validFile)
        assertTrue(validRes is GgufInspectionResult.Valid)
        assertEquals("qwen35", (validRes as GgufInspectionResult.Valid).architecture)
    }

    @Test
    fun llamaBridge_formatsPromptsPerModelFamilyWithoutNativeCall() {
        val history = listOf(ChatTurn("user", "Hi"), ChatTurn("assistant", "Hello!"))

        val gemma = LlamaJniBridge.formatPromptForModel("gemma4-e4b.gguf", "Be concise.", history, "Next")
        assertFalse(gemma.contains("<start_of_turn>system"))
        assertTrue(gemma.contains("<start_of_turn>user\nBe concise.\n\nHi<end_of_turn>"))
        assertTrue(gemma.endsWith("<start_of_turn>model\n"))

        val phi = LlamaJniBridge.formatPromptForModel("phi-4-mini.gguf", "Sys", history, "Next")
        assertTrue(phi.contains("<|system|>\nSys<|end|>"))
        assertTrue(phi.endsWith("<|assistant|>\n"))

        val llama3 = LlamaJniBridge.formatPromptForModel("llama-3.2-3b.gguf", "Sys", history, "Next")
        assertTrue(llama3.startsWith("<|begin_of_text|>"))
        assertTrue(llama3.contains("<|start_header_id|>system<|end_header_id|>\n\nSys<|eot_id|>"))

        val qwen = LlamaJniBridge.formatPromptForModel("qwen35-4b.gguf", "Sys", history, "Next")
        assertTrue(qwen.contains("<|im_start|>system\nSys<|im_end|>"))
        assertTrue(qwen.endsWith("<|im_start|>assistant\n"))
    }

    @Test
    fun localEngine_clampsContextSizeByDeviceRam() {
        assertEquals(2048, LocalLlamaEngine.clampContextSizeForDevice(8192, 4.0f))
        assertEquals(4096, LocalLlamaEngine.clampContextSizeForDevice(8192, 8.0f))
        assertEquals(8192, LocalLlamaEngine.clampContextSizeForDevice(16384, 12.0f))
        assertEquals(512, LocalLlamaEngine.clampContextSizeForDevice(128, 8.0f))
    }

    @Test
    fun localEngine_missingOrInvalidFile_reportsErrorWithoutCrashing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeBridge = object : LlamaNativeBridge {
            override val isNativeAvailable: Boolean = true
            override val unavailableReason: String? = null
            override fun loadModel(path: String, nCtx: Int, nGpuLayers: Int): Boolean = true
            override fun unloadModel() = Unit
            override fun generateStream(
                prompt: String,
                systemPrompt: String,
                grammarGbnf: String?,
                callback: LlamaStreamCallback,
            ): Int = 0
            override fun abortGeneration() = Unit
        }
        val profile = DeviceHardwareProfile(
            totalMemBytes = 8L * 1024 * 1024 * 1024,
            availMemBytes = 4L * 1024 * 1024 * 1024,
            isLowMemory = false,
            socModel = "test",
            socManufacturer = "test",
            abi = "arm64-v8a",
            cpuCores = 8,
            hasI8mm = false,
            hasDotProd = false,
            vulkan = VulkanCapability(false, -1),
            storage = StorageTelemetry(64f, 32f, 0f),
        )
        val engine = LocalLlamaEngine(
            hardwareProfiler = { profile },
            bridge = fakeBridge,
            dispatcher = dispatcher,
        )
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val creds = ApiCredentialStore(ctx)
        val cloud = OpenRouterCloudEngine(profileProvider = { creds.getActiveProfile() }, dispatcher = dispatcher)
        val router = ModelProviderRouter(
            localEngine = engine,
            cloudEngine = cloud,
            credentialStore = creds,
            localModelResolver = { null },
        )
        val persona = PersonaEntity(
            id = "p1",
            name = "Test",
            systemPrompt = "sys",
            preferredProvider = InferenceProvider.LOCAL,
            modelId = "missing",
            temperature = 0.5f,
            governanceMode = GovernanceMode.OFF,
        )
        val events = router.routeGenerate(
            sessionId = "s1",
            persona = persona,
            request = InferenceRequest(
                prompt = "hi",
                history = listOf(ChatTurn("user", "prev")),
            ),
        ).toList()
        assertTrue(events.any { it is AgentEvent.Completed && !it.errorMessage.isNullOrBlank() })
        val dummy = File(ctx.cacheDir, "empty.gguf").apply { writeBytes(ByteArray(0)) }
        assertTrue(!engine.loadModel(dummy).success)
    }

    @Test
    fun ggufInspector_rejectsMtpQwen35AndReadsBlockCount() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()

        val mtpQwen35 = File(ctx.cacheDir, "qwen35_mtp.gguf").apply {
            writeBytes(
                buildMinimalGgufHeader(
                    version = 3,
                    tensorCount = 335L,
                    architecture = "qwen35",
                    extraUInt32Kvs = mapOf(
                        "qwen35.block_count" to 25,
                        "qwen35.nextn_predict_layers" to 1,
                    ),
                ),
            )
        }
        val mtpRes = GgufInspector.inspect(mtpQwen35)
        assertTrue(mtpRes is GgufInspectionResult.Invalid)
        val reason = (mtpRes as GgufInspectionResult.Invalid).reason
        assertTrue(reason.contains("MTP"))
        assertTrue(reason.contains("ssm_conv1d.weight"))

        val nonMtpQwen35 = File(ctx.cacheDir, "qwen35_nomtp.gguf").apply {
            writeBytes(
                buildMinimalGgufHeader(
                    version = 3,
                    tensorCount = 320L,
                    architecture = "qwen35",
                    extraUInt32Kvs = mapOf(
                        "qwen35.block_count" to 24,
                        "qwen35.nextn_predict_layers" to 0,
                    ),
                ),
            )
        }
        val okRes = GgufInspector.inspect(nonMtpQwen35)
        assertTrue(okRes is GgufInspectionResult.Valid)
        val valid = okRes as GgufInspectionResult.Valid
        assertEquals(24L, valid.blockCount)
        assertEquals(0L, valid.nextnPredictLayers)
    }

    private fun buildMinimalGgufHeader(
        version: Int,
        tensorCount: Long,
        architecture: String,
        extraUInt32Kvs: Map<String, Int> = emptyMap(),
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GGUF".toByteArray(Charsets.US_ASCII))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(version).array())
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(tensorCount).array())
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(1L + extraUInt32Kvs.size).array())
        val key = "general.architecture".toByteArray(Charsets.UTF_8)
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(key.size.toLong()).array())
        out.write(key)
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(8).array()) // GGUF_TYPE_STRING
        val value = architecture.toByteArray(Charsets.UTF_8)
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value.size.toLong()).array())
        out.write(value)
        extraUInt32Kvs.forEach { (k, v) ->
            val kb = k.toByteArray(Charsets.UTF_8)
            out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(kb.size.toLong()).array())
            out.write(kb)
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(4).array()) // GGUF_TYPE_UINT32
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        }
        return out.toByteArray()
    }
}
