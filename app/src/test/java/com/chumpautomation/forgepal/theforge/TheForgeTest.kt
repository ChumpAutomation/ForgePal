package com.chumpautomation.forgepal.theforge

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore
import com.chumpautomation.forgepal.theforge.data.ForgeProvider
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import com.chumpautomation.forgepal.theforge.engine.ForgeEngine
import com.chumpautomation.forgepal.theforge.network.AirGapBoundaryInterceptor
import com.chumpautomation.forgepal.theforge.network.ForgeCloudClient
import com.chumpautomation.forgepal.theforge.network.ForgeTier
import com.chumpautomation.forgepal.theforge.ui.TheForgeScreen
import com.chumpautomation.forgepal.theforge.verify.ForgeVerifyRunner
import com.chumpautomation.forgepal.theforge.verify.VerifyTransport
import com.example.MainActivity
import com.example.ui.theme.ForgePalTheme
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TheForgeUnitAndStoreTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(ForgeIsolatedStore.GATE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        context.getSharedPreferences(ForgeIsolatedStore.SECRETS_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun contractValidation_rejectsTraversalAndMissingEntryPoint() {
        val valid = ForgeContract(
            schemaVersion = 1,
            projectName = "DemoApp",
            projectType = ForgeProjectType.WEB,
            packageOrModuleRoot = "demo-app",
            buildSystem = ForgeBuildSystem.NPM,
            buildCommand = "npm run build",
            entryPointFile = "src/index.js",
            dependencies = listOf(ForgeDependencySpec("vite", "6.0.0", "devDependencies")),
            files = listOf(
                ForgeFileSpec(
                    path = "package.json",
                    purpose = "Manifest",
                    generationTier = GenerationTier.ARCHITECT_CRITICAL,
                ),
                ForgeFileSpec(
                    path = "src/index.js",
                    purpose = "Entry",
                    dependsOn = listOf("package.json"),
                    exports = listOf("export function main()"),
                    generationTier = GenerationTier.FREE_BULK,
                ),
            ),
        )
        assertTrue(valid.validate().isEmpty())

        val parsedFromFenced = ForgeJsonCodec.parseContract(
            "```json\n${ForgeJsonCodec.encodeContract(valid)}\n```",
        )
        assertTrue(parsedFromFenced.isSuccess)

        val unsafe = valid.copy(
            files = valid.files + ForgeFileSpec(path = "../escape.txt", purpose = "Bad"),
        )
        assertTrue(unsafe.validate().any { it.contains("Unsafe") })
    }

    @Test
    fun isolatedStore_enforcesDefaultsAndPurgesKeysOnDisable() {
        var teardownCalls = 0
        val store = ForgeIsolatedStore(context) { teardownCalls++ }

        val initial = store.gateState.value
        assertFalse(initial.isEnabled)
        assertEquals(0, initial.disclaimerAcceptedVersion)
        assertEquals(ForgeProvider.LOCAL_ONLY, initial.activeProvider)
        assertFalse(store.hasApiKey(ForgeProvider.AI_STUDIO))

        store.saveApiKey(ForgeProvider.AI_STUDIO, "AIza-test-key-123")
        store.enableForge(acceptedVersion = 1, provider = ForgeProvider.AI_STUDIO)

        val enabled = store.gateState.value
        assertTrue(enabled.isEnabled)
        assertEquals(1, enabled.disclaimerAcceptedVersion)
        assertEquals(ForgeProvider.AI_STUDIO, enabled.activeProvider)
        assertTrue(store.hasApiKey(ForgeProvider.AI_STUDIO))
        assertEquals("AIza-test-key-123", store.getApiKey(ForgeProvider.AI_STUDIO))

        // Verify persistence across new instance
        val reloaded = ForgeIsolatedStore(context)
        assertTrue(reloaded.gateState.value.isEnabled)
        assertEquals("AIza-test-key-123", reloaded.getApiKey(ForgeProvider.AI_STUDIO))

        store.disableAndPurgeKeys()
        val disabled = store.gateState.value
        assertFalse(disabled.isEnabled)
        assertEquals(0, disabled.disclaimerAcceptedVersion)
        assertEquals(ForgeProvider.LOCAL_ONLY, disabled.activeProvider)
        assertNull(store.getApiKey(ForgeProvider.AI_STUDIO))
        assertFalse(store.hasApiKey(ForgeProvider.AI_STUDIO))
        assertEquals(1, teardownCalls)
    }

    @Test
    fun workspaceStorage_persistsTreeAndBlocksPathTraversal() {
        val tempRoot = File(context.cacheDir, "forge_storage_test_${System.currentTimeMillis()}")
        val storage = ForgeWorkspaceStorage(tempRoot)

        val meta1 = WorkspaceMeta(
            workspaceId = "ws_old",
            projectName = "OldProject",
            createdAtEpochMs = 100L,
            updatedAtEpochMs = 100L,
        )
        val meta2 = WorkspaceMeta(
            workspaceId = "ws_new",
            projectName = "NewProject",
            createdAtEpochMs = 200L,
            updatedAtEpochMs = 200L,
        )
        storage.createWorkspace("ws_old", meta1)
        storage.createWorkspace("ws_new", meta2)

        val listed = storage.listWorkspaces()
        assertEquals(listOf("ws_new", "ws_old"), listed.map { it.workspaceId })

        storage.writeProjectFile("ws_new", "src/Main.kt", "fun main() {}")
        assertEquals("fun main() {}", storage.readProjectFile("ws_new", "src/Main.kt"))
        assertNull(storage.readProjectFile("ws_new", "../../secret.txt"))

        var threwTraversal = false
        try {
            storage.writeProjectFile("ws_new", "../../secret.txt", "evil")
        } catch (_: IllegalArgumentException) {
            threwTraversal = true
        }
        assertTrue(threwTraversal)
        assertTrue(storage.deleteWorkspace("ws_old"))
        assertEquals(1, storage.listWorkspaces().size)

        tempRoot.deleteRecursively()
    }

    @Test
    fun cloudClient_airGapInterceptorBlocksWhenDisabledAndTeardownClearsClient() = runTest {
        val store = ForgeIsolatedStore(context)
        val client = ForgeCloudClient(store)
        val interceptor = AirGapBoundaryInterceptor(store)

        val request = Request.Builder().url("https://example.com").build()
        var blockedMessage: String? = null
        try {
            interceptor.intercept(FakeInterceptorChain(request))
        } catch (ioe: IOException) {
            blockedMessage = ioe.message
        }
        assertEquals(AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE, blockedMessage)

        val generateResult = client.generate(
            tier = ForgeTier.ARCHITECT,
            systemPrompt = "sys",
            userPrompt = "usr",
        )
        assertTrue(generateResult.isFailure)
        assertEquals(AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE, generateResult.exceptionOrNull()?.message)

        val okClient = client.getOrCreateClient()
        assertNotNull(okClient)
        client.teardown()
    }

    @Test
    fun verifyRunner_handlesPastedLogAndBlocksGitHubWhenAirGapped() = runTest {
        val tempRoot = File(context.cacheDir, "forge_verify_test_${System.currentTimeMillis()}")
        val storage = ForgeWorkspaceStorage(tempRoot)
        val store = ForgeIsolatedStore(context)
        val runner = ForgeVerifyRunner(context, storage, store)

        val contract = ForgeContract(
            schemaVersion = 1,
            projectName = "Demo",
            projectType = ForgeProjectType.BACKEND,
            packageOrModuleRoot = "demo",
            buildSystem = ForgeBuildSystem.NPM,
            buildCommand = "node --check src/server.js",
            entryPointFile = "src/server.js",
            files = listOf(
                ForgeFileSpec(path = "src/server.js", purpose = "Server"),
            ),
        )
        storage.createWorkspace(
            "ws_verify",
            WorkspaceMeta(
                workspaceId = "ws_verify",
                projectName = "Demo",
                createdAtEpochMs = 1L,
                updatedAtEpochMs = 1L,
            ),
        )

        val passOutcome = runner.verifyWorkspace("ws_verify", contract, VerifyTransport.PASTED_LOG, pastedLog = "")
        assertTrue(passOutcome.success)
        assertEquals(0, passOutcome.exitCode)

        val failOutcome = runner.verifyWorkspace(
            "ws_verify",
            contract,
            VerifyTransport.PASTED_LOG,
            pastedLog = "src/server.js:4: SyntaxError: Unexpected token",
        )
        assertFalse(failOutcome.success)
        assertEquals(1, failOutcome.exitCode)
        assertTrue(storage.loadBuildErrors("ws_verify").orEmpty().contains("SyntaxError"))

        val ghBlocked = runner.verifyWorkspace("ws_verify", contract, VerifyTransport.GITHUB_ACTIONS)
        assertFalse(ghBlocked.success)
        assertTrue(ghBlocked.rawLog.contains("AIR_GAP_BLOCKED"))

        tempRoot.deleteRecursively()
    }

    @Test
    fun engine_executesFullPipelineAndResumesExistingFiles() = runTest {
        val tempRoot = File(context.cacheDir, "forge_engine_test_${System.currentTimeMillis()}")
        val storage = ForgeWorkspaceStorage(tempRoot)
        val store = ForgeIsolatedStore(context)
        val cloudClient = ForgeCloudClient(store)
        val verifyRunner = ForgeVerifyRunner(context, storage, store)

        val contractJson = """
            {
              "schemaVersion": 1,
              "projectName": "ResumeDemo",
              "projectType": "WEB",
              "packageOrModuleRoot": "resume-demo",
              "buildSystem": "NPM",
              "buildCommand": "npm run build",
              "entryPointFile": "src/main.js",
              "dependencies": [],
              "files": [
                {
                  "path": "package.json",
                  "purpose": "Package manifest",
                  "dependsOn": [],
                  "exports": [],
                  "generationTier": "ARCHITECT_CRITICAL"
                },
                {
                  "path": "src/main.js",
                  "purpose": "App entry",
                  "dependsOn": ["package.json"],
                  "exports": ["export function boot()"],
                  "generationTier": "FREE_BULK"
                }
              ]
            }
        """.trimIndent()

        val ggufCalls = AtomicInteger(0)
        val engine = ForgeEngine(
            store = store,
            storage = storage,
            cloudClient = cloudClient,
            verifyRunner = verifyRunner,
            localGgufGenerate = { systemPrompt, userPrompt, _ ->
                ggufCalls.incrementAndGet()
                when {
                    systemPrompt.contains("contracts.json") -> Result.success(contractJson)
                    userPrompt.contains("package.json") && !userPrompt.contains("src/main.js") ->
                        Result.success("""{"name":"resume-demo"}""")
                    else -> Result.success("export function boot() { return true; }")
                }
            },
        )

        // Pre-populate package.json to verify crash/quota resume skips already-written files
        storage.createWorkspace(
            "ws_engine",
            WorkspaceMeta(
                workspaceId = "ws_engine",
                projectName = "ResumeDemo",
                createdAtEpochMs = 1L,
                updatedAtEpochMs = 1L,
            ),
        )
        storage.saveContract("ws_engine", ForgeJsonCodec.parseContract(contractJson).getOrThrow())
        storage.writeProjectFile("ws_engine", "package.json", """{"name":"existing"}""")

        val result = engine.runFullBuild(
            workspaceId = "ws_engine",
            userPrompt = "Build a tiny JS app",
            projectType = ForgeProjectType.WEB,
            transport = VerifyTransport.PASTED_LOG,
            pastedLog = null,
        )

        assertTrue(result.isSuccess)
        val finalMeta = result.getOrThrow()
        assertEquals(WorkspaceStatus.COMPLETED, finalMeta.status)
        assertEquals("""{"name":"existing"}""", storage.readProjectFile("ws_engine", "package.json"))
        assertEquals("export function boot() { return true; }", storage.readProjectFile("ws_engine", "src/main.js"))
        assertEquals(1, ggufCalls.get())
        assertNull(engine.progress.value)

        tempRoot.deleteRecursively()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TheForgeScreenUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences(ForgeIsolatedStore.GATE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        ctx.getSharedPreferences(ForgeIsolatedStore.SECRETS_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun airGapGate_requiresDisclaimerAndPurgesKeysOnDisable() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tempRoot = File(ctx.cacheDir, "forge_ui_test_${System.currentTimeMillis()}")
        lateinit var cloudClient: ForgeCloudClient
        val store = ForgeIsolatedStore(ctx) { cloudClient.teardown() }
        cloudClient = ForgeCloudClient(store)
        val storage = ForgeWorkspaceStorage(tempRoot)
        val verifyRunner = ForgeVerifyRunner(ctx, storage, store)
        val engine = ForgeEngine(store, storage, cloudClient, verifyRunner) { _, _, _ ->
            Result.success("ok")
        }

        composeRule.setContent {
            ForgePalTheme {
                Box(modifier = Modifier.width(412.dp).height(840.dp)) {
                    TheForgeScreen(
                        store = store,
                        storage = storage,
                        engine = engine,
                        onNavigateBack = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Locked state: Enable button disabled until checkbox accepted
        composeRule.onNodeWithTag("theforge_enable_button").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("theforge_gate_apikey_input").performScrollTo().performTextInput("AIza-secret-test")
        composeRule.onNodeWithTag("theforge_disclaimer_checkbox_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("theforge_enable_button").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()

        // Active state: persistent warning banner + key stored
        composeRule.onNodeWithText("HYBRID MODE • NOT AIR-GAPPED (AI_STUDIO)").assertIsDisplayed()
        assertTrue(store.gateState.value.isEnabled)
        assertEquals("AIza-secret-test", store.getApiKey(ForgeProvider.AI_STUDIO))

        // Kill switch purges keys and returns to locked Air-Gap Gate
        composeRule.onNodeWithTag("theforge_disable_purge_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("theforge_enable_button").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        assertFalse(store.gateState.value.isEnabled)
        assertNull(store.getApiKey(ForgeProvider.AI_STUDIO))

        tempRoot.deleteRecursively()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TheForgeMainActivityNavigationTest {

    @get:Rule
    val activityRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun settingsHub_opensTheForgeAndNavigatesBack() {
        activityRule.waitForIdle()
        activityRule.onNodeWithTag("nav_tab_settings").performClick()
        activityRule.waitForIdle()

        activityRule.onNodeWithTag("settings_hub_list")
            .performScrollToNode(hasTestTag("settings_open_the_forge"))
        activityRule.onNodeWithTag("settings_open_the_forge").assertIsDisplayed().performClick()
        activityRule.waitForIdle()

        activityRule.onNodeWithTag("theforge_enable_button").performScrollTo().assertIsDisplayed()
        activityRule.onNodeWithTag("theforge_back_button").performClick()
        activityRule.waitForIdle()

        activityRule.onNodeWithTag("settings_hub_list")
            .performScrollToNode(hasTestTag("settings_open_the_forge"))
        activityRule.onNodeWithTag("settings_open_the_forge").assertIsDisplayed()
    }
}

private class FakeInterceptorChain(
    private val req: Request,
) : Interceptor.Chain {
    override fun request(): Request = req
    override fun proceed(request: Request): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .build()
    }
    override fun connection(): Connection? = null
    override fun call(): Call = throw UnsupportedOperationException()
    override fun connectTimeoutMillis(): Int = 30_000
    override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
    override fun readTimeoutMillis(): Int = 30_000
    override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
    override fun writeTimeoutMillis(): Int = 30_000
    override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
}
