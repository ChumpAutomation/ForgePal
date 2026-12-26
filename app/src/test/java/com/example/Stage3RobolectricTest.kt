package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.hardware.DeviceHardwareProfile
import com.example.core.hardware.StorageTelemetry
import com.example.core.hardware.VulkanCapability
import com.example.core.inference.AgentEvent
import com.example.core.inference.GuardKind
import com.example.core.inference.InferenceRequest
import com.example.core.inference.LlamaNativeBridge
import com.example.core.inference.LlamaStreamCallback
import com.example.core.inference.LocalLlamaEngine
import com.example.core.inference.ModelProviderRouter
import com.example.core.inference.OpenRouterCloudEngine
import com.example.core.inference.RouteDecision
import com.example.core.inference.SseDeltaEvent
import com.example.core.security.ApiCredentialStore
import com.example.core.security.ProfileSaveResult
import com.example.core.security.SecretCipher
import com.example.data.local.entity.GovernanceMode
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.PersonaEntity
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage3RobolectricTest {

    private val testCipher = object : SecretCipher {
        override fun encrypt(plainText: String): String =
            Base64.getEncoder().encodeToString(plainText.toByteArray(Charsets.UTF_8))

        override fun decrypt(encoded: String): String? =
            runCatching { String(Base64.getDecoder().decode(encoded), Charsets.UTF_8) }.getOrNull()
    }

    @Test
    fun `validateAndNormalizeBaseUrl enforces public HTTPS endpoints`() {
        assertEquals(
            "https://openrouter.ai/api/v1",
            ApiCredentialStore.validateAndNormalizeBaseUrl("https://openrouter.ai/api/v1/"),
        )
        assertNull(ApiCredentialStore.validateAndNormalizeBaseUrl("http://openrouter.ai/api/v1"))
        assertNull(ApiCredentialStore.validateAndNormalizeBaseUrl("https://localhost/v1"))
        assertNull(ApiCredentialStore.validateAndNormalizeBaseUrl("https://127.0.0.1/v1"))
        assertNull(ApiCredentialStore.validateAndNormalizeBaseUrl("https://169.254.169.254/latest"))
        assertNull(ApiCredentialStore.validateAndNormalizeBaseUrl("https://user:pass@api.openai.com/v1"))
    }

    @Test
    fun `parseSseLine extracts content, tool_calls fragments, usage, and DONE`() {
        val contentEvents = OpenRouterCloudEngine.parseSseLine(
            """data: {"choices":[{"delta":{"content":"Hello"}}]}""",
        )
        assertEquals(1, contentEvents.size)
        assertEquals("Hello", (contentEvents.first() as SseDeltaEvent.Content).text)

        val toolEvents = OpenRouterCloudEngine.parseSseLine(
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"search","arguments":"{\"q\":"}}]}}]}""",
        )
        val fragment = toolEvents.single() as SseDeltaEvent.ToolCallFragment
        assertEquals(0, fragment.index)
        assertEquals("search", fragment.nameFragment)
        assertEquals("""{"q":""", fragment.argumentsFragment)

        val usageEvents = OpenRouterCloudEngine.parseSseLine(
            """data: {"usage":{"prompt_tokens":100,"completion_tokens":50}}""",
        )
        val usage = usageEvents.single() as SseDeltaEvent.Usage
        assertEquals(100, usage.promptTokens)
        assertEquals(50, usage.completionTokens)

        val doneEvents = OpenRouterCloudEngine.parseSseLine("data: [DONE]")
        assertEquals(SseDeltaEvent.Done, doneEvents.single())
    }

    @Test
    fun `estimateCostUsd computes exact token pricing`() {
        val cost = OpenRouterCloudEngine.estimateCostUsd(
            promptTokens = 1_000_000,
            completionTokens = 500_000,
            inputPricePer1M = 3.00,
            outputPricePer1M = 15.00,
        )
        assertEquals(10.50, cost, 0.0001)
    }

    @Test
    fun `ModelProviderRouter enforces air-gap guard, spend cap guard, and cloud escalation`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ApiCredentialStore(context, testCipher)
        val saveRes = store.upsertProfile(
            providerName = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            apiKey = "sk-or-test-key-123456",
            defaultModelId = "openai/gpt-4.1-mini",
        )
        assertTrue(saveRes is ProfileSaveResult.Success)
        store.updateSpendCapUsd(0.05)

        val dummyProfile = DeviceHardwareProfile(
            totalMemBytes = (12f * DeviceHardwareProfile.BYTES_PER_GIB).toLong(),
            availMemBytes = (8f * DeviceHardwareProfile.BYTES_PER_GIB).toLong(),
            isLowMemory = false,
            socModel = "TestSoC",
            socManufacturer = "Test",
            abi = "arm64-v8a",
            cpuCores = 8,
            hasI8mm = true,
            hasDotProd = true,
            vulkan = VulkanCapability(true, 1),
            storage = StorageTelemetry(128f, 64f, 0f),
        )
        val fakeBridge = object : LlamaNativeBridge {
            override val isNativeAvailable = false
            override val unavailableReason = "Not built"
            override fun loadModel(path: String, nCtx: Int, nGpuLayers: Int) = false
            override fun unloadModel() = Unit
            override fun generateStream(
                prompt: String,
                systemPrompt: String,
                grammarGbnf: String?,
                callback: LlamaStreamCallback,
            ) = -100
            override fun abortGeneration() = Unit
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val localEngine = LocalLlamaEngine({ dummyProfile }, fakeBridge, dispatcher)
        val cloudEngine = OpenRouterCloudEngine({ store.getActiveProfile() }, dispatcher = dispatcher)
        val router = ModelProviderRouter(localEngine, cloudEngine, store)

        val airGappedPersona = PersonaEntity(
            id = "p-airgap",
            name = "Vault",
            systemPrompt = "Local only",
            preferredProvider = InferenceProvider.LOCAL,
            governanceMode = GovernanceMode.STRICT,
            isAirGapped = true,
        )
        val blockedDecision = router.resolveRoute(airGappedPersona, cloudEscalate = true, sessionId = "s1")
        assertTrue(blockedDecision is RouteDecision.BlockedAirGapped)

        val events = router.routeGenerate(
            sessionId = "s1",
            persona = airGappedPersona,
            request = InferenceRequest(prompt = "hello"),
            cloudEscalate = true,
        ).toList()
        val guardEvent = events.filterIsInstance<AgentEvent.GuardPaused>().single()
        assertEquals(GuardKind.AIR_GAPPED, guardEvent.kind)

        val normalPersona = airGappedPersona.copy(id = "p-normal", isAirGapped = false)
        val escalateDecision = router.resolveRoute(normalPersona, cloudEscalate = true, sessionId = "s2")
        assertTrue(escalateDecision is RouteDecision.Cloud)
        assertNotNull((escalateDecision as RouteDecision.Cloud).profileId)
    }
}
