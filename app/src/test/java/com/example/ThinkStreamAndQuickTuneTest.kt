package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.example.core.hardware.DeviceHardwareProfile
import com.example.core.hardware.StorageTelemetry
import com.example.core.hardware.VulkanCapability
import com.example.core.inference.LlamaNativeBridge
import com.example.core.inference.LlamaStreamCallback
import com.example.core.inference.LocalLlamaEngine
import com.example.core.inference.PersonaToneDebouncer
import com.example.core.inference.PersonaToneTuning
import com.example.core.inference.PersonaToneValues
import com.example.data.local.entity.ChatMessageEntity
import com.example.data.local.entity.MessageRole
import com.example.data.local.entity.PersonaEntity
import com.example.ui.chat.AssistantMessageMetadata
import com.example.ui.chat.ChatScreen
import com.example.ui.chat.ChatUiState
import com.example.ui.chat.PersonaQuickTuneBar
import com.example.ui.chat.ThinkStreamPhase
import com.example.ui.chat.ThinkStreamReducer
import com.example.ui.chat.ThinkingDrawerTags
import com.example.ui.theme.ForgePalTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThinkStreamAndQuickTuneTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun thinkStreamReducer_handlesSplitTagsMultipleBlocksAndComparisons() {
        val chunks = listOf(
            "Pre ",
            "<", "thi", "nk>",
            "Checking if 2 < 3 and x < y.",
            "</th", "ink>",
            "\n\nAnswer 1.",
            " <THINK>Second pass</THINK>",
            " Final.",
        )
        var state = ThinkStreamReducer.initialState()
        for (chunk in chunks) {
            state = ThinkStreamReducer.reduce(state, chunk)
        }
        val done = ThinkStreamReducer.finalize(state)
        assertTrue(done.hasReasoning)
        assertFalse(done.isUnclosedAtEnd)
        assertEquals(ThinkStreamPhase.NORMAL, done.phase)
        assertEquals("Checking if 2 < 3 and x < y.\n\nSecond pass", done.reasoningText)
        assertEquals("Pre \n\nAnswer 1.  Final.", done.visibleAnswer)
        assertFalse(done.visibleAnswer.contains("think", ignoreCase = true))
        assertFalse(done.reasoningText.contains("<think", ignoreCase = true))

        // Leading <think> trims leading blank lines before the answer begins
        val leading = ThinkStreamReducer.parseComplete("<think>step 1</think>\n\nAnswer")
        assertEquals("step 1", leading.reasoningText)
        assertEquals("Answer", leading.visibleAnswer)

        // Nested <think> tracks depth so tail reasoning after inner </think> does not leak
        val nested = ThinkStreamReducer.parseComplete("<think>outer<think>inner</think>still thinking</think>\nAnswer")
        assertTrue(nested.hasReasoning)
        assertFalse(nested.isUnclosedAtEnd)
        assertEquals("outerinnerstill thinking", nested.reasoningText)
        assertEquals("Answer", nested.visibleAnswer)
    }

    @Test
    fun thinkStreamReducer_handlesUnclosedStrayAndNestedTagsAndMetadataRoundTrip() {
        val unclosed = ThinkStreamReducer.finalize(
            ThinkStreamReducer.reduce(
                ThinkStreamReducer.initialState(),
                "<think>drafting steps without closing<think>nested note",
            ),
        )
        assertTrue(unclosed.hasReasoning)
        assertTrue(unclosed.isUnclosedAtEnd)
        assertEquals("drafting steps without closingnested note", unclosed.reasoningText)
        assertEquals("", unclosed.visibleAnswer)

        // Trusted governance/tool notes bypass <think> parsing so untrusted tool text cannot hijack phase
        val withNote = ThinkStreamReducer.appendRawVisible(
            ThinkStreamReducer.reduce(ThinkStreamReducer.initialState(), "Start <thi"),
            " [ForgeGate ALLOWED <think>foo</think>]",
        )
        assertEquals(ThinkStreamPhase.NORMAL, withNote.phase)
        assertEquals("Start <thi [ForgeGate ALLOWED foo]", withNote.visibleAnswer)

        val stray = ThinkStreamReducer.parseComplete("Hello</think> world")
        assertFalse(stray.hasReasoning)
        assertEquals("Hello world", stray.visibleAnswer)

        val partialAtEof = ThinkStreamReducer.finalize(
            ThinkStreamReducer.reduce(ThinkStreamReducer.initialState(), "Result <thi"),
        )
        assertEquals("Result <thi", partialAtEof.visibleAnswer)

        val encoded = AssistantMessageMetadata.encodeReasoning("Plan A", isUnclosed = true)
        val decoded = AssistantMessageMetadata.decodeReasoning(encoded)
        assertNotNull(decoded)
        assertEquals("Plan A", decoded!!.reasoning)
        assertTrue(decoded.isUnclosed)
        assertNull(AssistantMessageMetadata.decodeReasoning("not-json"))
        assertNull(AssistantMessageMetadata.encodeReasoning("   "))
    }

    @Test
    fun chatScreen_qwen3ThinkStreamStartsCollapsedAndTogglesWithoutDroppingOrDuplicating() {
        val qwenRaw = "<think>Verify Qwen3-4B math: 17 * 3 = 51.</think>\n\nThe result is 51."
        val initialReduced = ThinkStreamReducer.reduce(ThinkStreamReducer.initialState(), qwenRaw)
        var chatState by mutableStateOf(
            ChatUiState(
                sessionId = "s_qwen",
                streamingBuffer = initialReduced.visibleAnswer,
                streamingReasoning = initialReduced.reasoningText,
                isThinkingActive = false,
                isStreaming = true,
            ),
        )
        val toggleTag = ThinkingDrawerTags.toggle("streaming")
        val contentTag = ThinkingDrawerTags.content("streaming")

        composeRule.setContent {
            ForgePalTheme {
                Box(modifier = Modifier.width(380.dp).height(640.dp)) {
                    ChatScreen(
                        chatState = chatState,
                        hardwareProfile = null,
                        personas = emptyList(),
                        models = emptyList(),
                        apiProfiles = emptyList(),
                        activeApiProfileId = null,
                        onSelectPersona = {},
                        onSelectLocalModel = {},
                        onSelectCloudProfile = {},
                        onSetGovernanceMode = {},
                        onToggleCloudEscalate = {},
                        onSendMessage = {},
                        onAbortStreaming = {},
                        onRetryLast = {},
                        onNewChat = {},
                        onOpenProviders = {},
                        onNotify = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Collapsed by default: answer visible, reasoning hidden
        composeRule.onNodeWithTag(toggleTag).assertIsDisplayed()
        composeRule.onNodeWithText("▸ Thoughts").assertIsDisplayed()
        composeRule.onNodeWithText("The result is 51.").assertIsDisplayed()
        composeRule.onNodeWithTag(contentTag).assertDoesNotExist()

        // Expand drawer
        composeRule.onNodeWithTag(toggleTag).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("▾ Thoughts").assertIsDisplayed()
        composeRule.onNodeWithTag(contentTag).assertIsDisplayed()
        composeRule.onNodeWithText("Verify Qwen3-4B math: 17 * 3 = 51.").assertIsDisplayed()

        // Finalize to persisted message with raw tags kept out of body
        val finalized = ThinkStreamReducer.finalize(initialReduced)
        chatState = chatState.copy(
            isStreaming = false,
            streamingBuffer = "",
            streamingReasoning = "",
            messages = listOf(
                ChatMessageEntity(
                    id = 42L,
                    sessionId = "s_qwen",
                    role = MessageRole.ASSISTANT,
                    content = finalized.visibleAnswer.trim(),
                    toolCallJson = AssistantMessageMetadata.encodeReasoning(
                        finalized.reasoningText,
                        finalized.isUnclosedAtEnd,
                    ),
                ),
            ),
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ThinkingDrawerTags.toggle("msg_42")).assertIsDisplayed()
        composeRule.onNodeWithTag(ThinkingDrawerTags.content("msg_42")).assertDoesNotExist()
        composeRule.onNodeWithText("The result is 51.").assertIsDisplayed()
        composeRule.onNodeWithText("<think>", substring = true).assertDoesNotExist()
    }

    @Test
    fun chatScreen_rawThinkingInStreamingBubbleShowsLiveThinkingCaret() {
        composeRule.setContent {
            ForgePalTheme {
                Box(modifier = Modifier.width(380.dp).height(640.dp)) {
                    ChatScreen(
                        chatState = ChatUiState(
                            sessionId = "s_live",
                            streamingBuffer = "<think>working through constraints",
                            isStreaming = true,
                        ),
                        hardwareProfile = null,
                        personas = emptyList(),
                        models = emptyList(),
                        apiProfiles = emptyList(),
                        activeApiProfileId = null,
                        onSelectPersona = {},
                        onSelectLocalModel = {},
                        onSelectCloudProfile = {},
                        onSetGovernanceMode = {},
                        onToggleCloudEscalate = {},
                        onSendMessage = {},
                        onAbortStreaming = {},
                        onRetryLast = {},
                        onNewChat = {},
                        onOpenProviders = {},
                        onNotify = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("▸ Thinking").assertIsDisplayed()
        composeRule.onNodeWithTag(ThinkingDrawerTags.content("streaming")).assertDoesNotExist()
        composeRule.onNodeWithTag(ThinkingDrawerTags.toggle("streaming")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("working through constraints").assertIsDisplayed()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun personaToneDebouncer_coalescesRapidEditsCommitsPerPersonaAndNeverReloadsModel() = runTest {
        val commits = mutableListOf<Pair<String, PersonaToneValues>>()
        val debouncer = PersonaToneDebouncer(
            scope = this,
            debounceMs = 250L,
            onCommit = { id, values -> commits += id to values },
        )

        // Rapid slider drags on p1 coalesce into a single commit
        debouncer.schedule("p1", 0.2f, 0.4f, 0.1f)
        advanceTimeBy(100L)
        debouncer.schedule("p1", 0.8f, 0.2f, 0.6f)
        advanceTimeBy(200L)
        runCurrent()
        assertTrue("Debounce must not have fired yet", commits.isEmpty())

        // Switch persona mid-debounce -> flushing p1 keeps original target ID
        debouncer.schedule("p2", 0.1f, 0.9f, 0.0f)
        debouncer.flushAndAwait("p1")
        assertEquals(1, commits.size)
        assertEquals("p1", commits[0].first)
        assertEquals(0.8f, commits[0].second.sarcasm, 0.001f)

        advanceTimeBy(260L)
        runCurrent()
        assertEquals(2, commits.size)
        assertEquals("p2", commits[1].first)
        assertEquals(0.9f, commits[1].second.verbosity, 0.001f)

        // Verify tone mapping & zero GGUF reload
        val basePersona = PersonaEntity(
            id = "p1",
            name = "Builder",
            systemPrompt = "Help cleanly.",
            temperature = 0.6f,
            contextLength = 4096,
            toneSarcasm = 0.8f,
            toneVerbosity = 0.2f,
            toneChaos = 0.6f,
        )
        assertTrue(PersonaToneTuning.effectiveTemperature(basePersona) > basePersona.temperature)
        assertTrue(PersonaToneTuning.effectiveMaxTokens(basePersona) < 1024)
        assertTrue(PersonaToneTuning.buildToneDirective(basePersona).contains("Sarcasm 80%"))
        assertEquals("", PersonaToneTuning.buildToneDirective(PersonaEntity(id = "n", name = "Neutral", systemPrompt = "hi")))

        val loadCalls = AtomicInteger(0)
        val fakeBridge = object : LlamaNativeBridge {
            override val isNativeAvailable: Boolean = true
            override val unavailableReason: String? = null
            override fun loadModel(path: String, nCtx: Int, nGpuLayers: Int): Boolean {
                loadCalls.incrementAndGet()
                return true
            }
            override fun unloadModel() {}
            override fun abortGeneration() {}
            override fun generateStream(
                prompt: String,
                systemPrompt: String,
                grammarGbnf: String?,
                callback: LlamaStreamCallback,
            ): Int = 0
            override fun generateStream(
                prompt: String,
                systemPrompt: String,
                history: List<com.example.core.inference.ChatTurn>,
                grammarGbnf: String?,
                temperature: Float,
                maxTokens: Int,
                callback: LlamaStreamCallback,
            ): Int = 0
        }
        val hw = DeviceHardwareProfile(
            totalMemBytes = 8L * 1024 * 1024 * 1024,
            availMemBytes = 5L * 1024 * 1024 * 1024,
            isLowMemory = false,
            socModel = "SoC",
            socManufacturer = "Mfg",
            abi = "arm64-v8a",
            cpuCores = 8,
            hasI8mm = true,
            hasDotProd = true,
            vulkan = VulkanCapability(true, 1),
            storage = StorageTelemetry(64f, 20f, 0f),
        )
        val engine = LocalLlamaEngine(hardwareProfiler = { hw }, bridge = fakeBridge)
        val fakeModel = File.createTempFile("fake_model", ".gguf").apply { writeBytes(ByteArray(32)) }
        try {
            assertTrue(engine.loadModel(fakeModel).success)
            assertEquals(1, loadCalls.get())
            debouncer.schedule("p1", 1.0f, 0.9f, 0.8f)
            debouncer.flushAndAwait("p1")
            assertEquals("Tone tuning must not reload GGUF model", 1, loadCalls.get())
        } finally {
            fakeModel.delete()
        }
    }

    @Test
    fun personaQuickTuneBar_expandsResetsAndUpdatesActivePersona() {
        var persona by mutableStateOf(
            PersonaEntity(
                id = "p1",
                name = "Everyday Fixer",
                systemPrompt = "Fix stuff",
                toneSarcasm = 0.7f,
                toneVerbosity = 0.3f,
                toneChaos = 0.4f,
            ),
        )
        var committedId: String? = null

        composeRule.setContent {
            ForgePalTheme {
                PersonaQuickTuneBar(
                    persona = persona,
                    isStreaming = true,
                    onToneChange = { p, s, v, c ->
                        persona = p.copy(toneSarcasm = s, toneVerbosity = v, toneChaos = c)
                    },
                    onToneCommit = { committedId = it },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_quick_tune_bar").assertIsDisplayed()
        composeRule.onNodeWithText("Sarcasm 70% · Length 30% · Chaos 40%").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_quick_tune_panel").assertDoesNotExist()

        composeRule.onNodeWithTag("chat_quick_tune_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_quick_tune_panel").assertIsDisplayed()
        composeRule.onNodeWithText("Applies next turn · model stays loaded").assertIsDisplayed()

        composeRule.onNodeWithTag("chat_quick_tune_reset").performClick()
        composeRule.waitForIdle()
        assertEquals(0f, persona.toneSarcasm, 0.001f)
        assertEquals(0.5f, persona.toneVerbosity, 0.001f)
        assertEquals(0f, persona.toneChaos, 0.001f)
        assertEquals("p1", committedId)
    }
}
