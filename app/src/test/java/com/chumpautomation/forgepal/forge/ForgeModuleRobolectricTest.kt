package com.chumpautomation.forgepal.forge

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.chumpautomation.forgepal.forge.data.ForgeSettingsRepository
import com.chumpautomation.forgepal.forge.model.ForgeFileTask
import com.chumpautomation.forgepal.forge.model.ForgeGateState
import com.chumpautomation.forgepal.forge.model.ForgeProvider
import com.chumpautomation.forgepal.forge.network.AirGapBoundaryInterceptor
import com.chumpautomation.forgepal.forge.router.ForgeInferenceClient
import com.chumpautomation.forgepal.forge.router.HybridForgeRouter
import com.chumpautomation.forgepal.forge.ui.ForgeDisclaimerDialog
import com.chumpautomation.forgepal.forge.ui.ForgeStatusBanner
import com.example.ui.theme.ForgePalTheme
import java.io.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForgeModuleRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun forgeModels_serializeAndDeserializeRoundTrip() {
        val state = ForgeGateState(
            isEnabled = true,
            disclaimerAcceptedVersion = 2,
            activeProvider = ForgeProvider.OPENROUTER
        )
        val stateJson = Json.encodeToString(state)
        assertEquals(state, Json.decodeFromString<ForgeGateState>(stateJson))

        val task = ForgeFileTask(
            path = "src/Main.kt",
            purpose = "Entry point",
            status = "pending"
        )
        val taskJson = Json.encodeToString(task)
        assertEquals(task, Json.decodeFromString<ForgeFileTask>(taskJson))
    }

    @Test
    fun airGapInterceptor_blocksDisabledOrUnacceptedOrLocalOnlyAndAllowsAuthorizedCloud() {
        var currentState = ForgeGateState(
            isEnabled = false,
            disclaimerAcceptedVersion = 1,
            activeProvider = ForgeProvider.AI_STUDIO
        )
        val client = OkHttpClient.Builder()
            .addInterceptor(AirGapBoundaryInterceptor(stateProvider = { currentState }, requiredDisclaimerVersion = 1))
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("ok".toResponseBody())
                    .build()
            }
            .build()

        val request = Request.Builder().url("https://example.invalid/v1/test").build()

        // 1. Disabled
        try {
            client.newCall(request).execute().close()
            fail("Expected IOException when disabled")
        } catch (e: IOException) {
            assertTrue(e.message?.contains("AIR_GAP_BLOCKED") == true)
        }

        // 2. Disclaimer version too low
        currentState = ForgeGateState(
            isEnabled = true,
            disclaimerAcceptedVersion = 0,
            activeProvider = ForgeProvider.AI_STUDIO
        )
        try {
            client.newCall(request).execute().close()
            fail("Expected IOException when disclaimer version insufficient")
        } catch (e: IOException) {
            assertTrue(e.message?.contains("AIR_GAP_BLOCKED") == true)
        }

        // 3. LOCAL_ONLY active provider
        currentState = ForgeGateState(
            isEnabled = true,
            disclaimerAcceptedVersion = 1,
            activeProvider = ForgeProvider.LOCAL_ONLY
        )
        try {
            client.newCall(request).execute().close()
            fail("Expected IOException when provider is LOCAL_ONLY")
        } catch (e: IOException) {
            assertTrue(e.message?.contains("AIR_GAP_BLOCKED") == true)
        }

        // 4. Enabled + accepted + cloud provider -> proceeds
        currentState = ForgeGateState(
            isEnabled = true,
            disclaimerAcceptedVersion = 1,
            activeProvider = ForgeProvider.OPENROUTER
        )
        client.newCall(request).execute().use { response ->
            assertEquals(200, response.code)
        }
    }

    @Test
    fun forgeSettingsRepository_persistsEnableSaveAndPurgesKeysOnDisable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("forge_test_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val repo = ForgeSettingsRepository(prefs)
        assertEquals(ForgeGateState(), repo.gateState.value)

        repo.saveApiKey(ForgeProvider.AI_STUDIO, "  ai-secret-123  ")
        repo.saveApiKey(ForgeProvider.OPENROUTER, "or-secret-456")
        repo.saveApiKey(ForgeProvider.LOCAL_ONLY, "ignored")
        assertEquals("ai-secret-123", repo.getApiKey(ForgeProvider.AI_STUDIO))
        assertEquals("or-secret-456", repo.getApiKey(ForgeProvider.OPENROUTER))
        assertNull(repo.getApiKey(ForgeProvider.LOCAL_ONLY))

        repo.enableForge(acceptedVersion = 1, provider = ForgeProvider.AI_STUDIO)
        assertEquals(
            ForgeGateState(isEnabled = true, disclaimerAcceptedVersion = 1, activeProvider = ForgeProvider.AI_STUDIO),
            repo.gateState.value
        )

        // Reloading from SharedPreferences restores persisted state
        val reloaded = ForgeSettingsRepository(prefs)
        assertEquals(repo.gateState.value, reloaded.gateState.value)

        reloaded.saveApiKey(ForgeProvider.AI_STUDIO, "   ")
        assertNull(reloaded.getApiKey(ForgeProvider.AI_STUDIO))

        reloaded.disableAndPurgeKeys()
        assertEquals(ForgeGateState(), reloaded.gateState.value)
        assertNull(reloaded.getApiKey(ForgeProvider.AI_STUDIO))
        assertNull(reloaded.getApiKey(ForgeProvider.OPENROUTER))
        assertFalse(prefs.contains("ai_studio_key"))
        assertFalse(prefs.contains("openrouter_key"))
    }

    @Test
    fun hybridForgeRouter_routesLocalWhenDisabledAndFallsThroughCloudClients() = runTest {
        var gateState = ForgeGateState(isEnabled = false)
        var cloud1Calls = 0
        var cloud2Calls = 0
        var localCalls = 0

        val cloud1 = object : ForgeInferenceClient {
            override suspend fun generate(systemPrompt: String, userPrompt: String, maxTokens: Int): Result<String> {
                cloud1Calls++
                return Result.failure(IOException("cloud1 down"))
            }
        }
        val cloud2 = object : ForgeInferenceClient {
            override suspend fun generate(systemPrompt: String, userPrompt: String, maxTokens: Int): Result<String> {
                cloud2Calls++
                return Result.success("cloud2-ok")
            }
        }
        val local = object : ForgeInferenceClient {
            override suspend fun generate(systemPrompt: String, userPrompt: String, maxTokens: Int): Result<String> {
                localCalls++
                return Result.success("local-ok")
            }
        }

        val router = HybridForgeRouter(
            localClient = local,
            cloudClients = listOf(cloud1, cloud2),
            stateProvider = { gateState }
        )

        // Gate disabled -> local only
        val r1 = router.routeTask(useCloud = true, systemPrompt = "s", userPrompt = "u", maxTokens = 64)
        assertEquals("local-ok", r1.getOrNull())
        assertEquals(0, cloud1Calls)
        assertEquals(1, localCalls)

        // Gate enabled + useCloud = false -> local only
        gateState = ForgeGateState(isEnabled = true, disclaimerAcceptedVersion = 1, activeProvider = ForgeProvider.AI_STUDIO)
        val r2 = router.routeTask(useCloud = false, systemPrompt = "s", userPrompt = "u", maxTokens = 64)
        assertEquals("local-ok", r2.getOrNull())
        assertEquals(0, cloud1Calls)
        assertEquals(2, localCalls)

        // Gate enabled + useCloud = true -> cloud1 fails, falls through to cloud2
        val r3 = router.routeTask(useCloud = true, systemPrompt = "s", userPrompt = "u", maxTokens = 64)
        assertEquals("cloud2-ok", r3.getOrNull())
        assertEquals(1, cloud1Calls)
        assertEquals(1, cloud2Calls)
        assertEquals(2, localCalls)

        // All cloud clients fail/throw -> fallback to local
        val failingRouter = HybridForgeRouter(
            localClient = local,
            cloudClients = listOf(
                object : ForgeInferenceClient {
                    override suspend fun generate(systemPrompt: String, userPrompt: String, maxTokens: Int): Result<String> {
                        throw IllegalStateException("boom")
                    }
                }
            ),
            stateProvider = { gateState }
        )
        val r4 = failingRouter.routeTask(useCloud = true, systemPrompt = "s", userPrompt = "u", maxTokens = 64)
        assertEquals("local-ok", r4.getOrNull())
        assertEquals(3, localCalls)

        // Empty cloudClients -> direct local fallback
        val emptyCloudRouter = HybridForgeRouter(
            localClient = local,
            cloudClients = emptyList(),
            stateProvider = { gateState }
        )
        val r5 = emptyCloudRouter.routeTask(useCloud = true, systemPrompt = "s", userPrompt = "u", maxTokens = 64)
        assertEquals("local-ok", r5.getOrNull())
        assertEquals(4, localCalls)
    }

    @Test
    fun forgeDisclaimerDialog_gatesConfirmUntilCheckboxChecked() {
        var confirmed = false
        var dismissed = false

        composeRule.setContent {
            ForgePalTheme {
                ForgeDisclaimerDialog(
                    onConfirm = { confirmed = true },
                    onDismiss = { dismissed = true }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Enable The Forge (Not Air-Gapped)").assertIsDisplayed()
        composeRule.onNodeWithTag("enable_forge_confirm_button").assertIsNotEnabled()

        composeRule.onNodeWithTag("forge_disclaimer_checkbox").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("enable_forge_confirm_button").assertIsEnabled()
        composeRule.onNodeWithTag("enable_forge_confirm_button").performClick()
        composeRule.waitForIdle()
        assertTrue(confirmed)

        composeRule.onNodeWithTag("enable_forge_dismiss_button").performClick()
        composeRule.waitForIdle()
        assertTrue(dismissed)
    }

    @Test
    fun forgeStatusBanner_hidesWhenDisabledAndShowsBannerWithDisableActionWhenEnabled() {
        var disableClicks = 0
        val gateState = androidx.compose.runtime.mutableStateOf(ForgeGateState(isEnabled = false))

        composeRule.setContent {
            ForgePalTheme {
                ForgeStatusBanner(
                    state = gateState.value,
                    onDisableClick = { disableClicks++ }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("forge_status_banner").assertDoesNotExist()

        composeRule.runOnIdle {
            gateState.value = ForgeGateState(
                isEnabled = true,
                disclaimerAcceptedVersion = 1,
                activeProvider = ForgeProvider.AI_STUDIO
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("forge_status_banner").assertIsDisplayed()
        composeRule.onNodeWithText("HYBRID MODE • NOT AIR-GAPPED (AI_STUDIO)").assertIsDisplayed()
        composeRule.onNodeWithTag("forge_status_disable_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, disableClicks)
    }
}
