package com.chumpautomation.forgepal.theforge

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import com.chumpautomation.forgepal.theforge.engine.ForgeEngine
import com.chumpautomation.forgepal.theforge.network.ForgeCloudClient
import com.chumpautomation.forgepal.theforge.orchestrator.ForgeExecutionUiState
import com.chumpautomation.forgepal.theforge.orchestrator.OrchestratorStage
import com.chumpautomation.forgepal.theforge.ui.ForgeExecutionSheet
import com.chumpautomation.forgepal.theforge.ui.TheForgeScreen
import com.chumpautomation.forgepal.theforge.verify.ForgeVerifyRunner
import com.example.MainActivity
import com.example.data.local.entity.ForgePatchEntity
import com.example.ui.theme.ForgePalTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForgeExecutionSheetUiTest {

    @get:Rule(order = 0)
    val composeRule = createComposeRule()

    @Test
    fun executionSheet_rendersStepperControlsDiagnosticsSelectionAndDiffActions() {
        val d1 = CompilerDiagnostic(
            filePath = "app/src/main/java/Main.kt",
            line = 12,
            severity = "ERROR",
            message = "Unresolved reference 'Foo'",
            rawLine = "e: app/src/main/java/Main.kt:12 Unresolved reference 'Foo'",
        )
        val d2 = CompilerDiagnostic(
            filePath = "app/src/main/java/Other.kt",
            line = 4,
            severity = "ERROR",
            message = "Type mismatch",
            rawLine = "e: app/src/main/java/Other.kt:4 Type mismatch",
        )
        val patch = ForgePatchEntity(
            patchId = "patch_1",
            runId = "run_1",
            attemptNumber = 1,
            targetFilePath = "app/src/main/java/Main.kt",
            unifiedDiff = "--- a/app/src/main/java/Main.kt\n+++ b/app/src/main/java/Main.kt\n@@ -1,1 +1,1 @@\n-val x = Foo\n+val x = 1",
            rationale = "Fix unresolved reference",
            diagnosticsJson = "[]",
            status = "PENDING_REVIEW",
            createdAtEpochMs = 1L,
        )

        var toggledAutoFix: Boolean? = null
        var selectedRetryCap: Int? = null
        var sentDiagnostics: Set<String>? = null
        var acceptedPatchId: String? = null

        val uiState = ForgeExecutionUiState(
            runId = "run_1",
            workspaceId = "ws_1",
            projectName = "DemoApp",
            currentStage = OrchestratorStage.COMPILE,
            status = "FAILED",
            enableAutoFixLoop = true,
            maxAutoFixRetries = 3,
            compileProgressPercent = 42,
            compileProgressMessage = "Compiling Kotlin...",
            diagnostics = listOf(d1, d2),
            patches = listOf(patch),
        )

        composeRule.setContent {
            ForgePalTheme(darkTheme = true) {
                ForgeExecutionSheet(
                    state = uiState,
                    onToggleAutoFix = { toggledAutoFix = it },
                    onSelectMaxRetries = { selectedRetryCap = it },
                    onSelectRoleBackend = { _, _ -> },
                    onSelectTransport = {},
                    onSelectSigningMode = {},
                    onPause = {},
                    onResume = {},
                    onCancel = {},
                    onSendSelectedDiagnostics = { sentDiagnostics = it },
                    onAcceptPatch = { acceptedPatchId = it },
                    onRejectPatch = {},
                    onInstallApk = {},
                    onExportZip = {},
                    onShareApk = {},
                    onOpenByoSandboxSetup = {},
                    onOpenFaq = {},
                    onDismiss = {},
                )
            }
        }

        // 5 stepper labels visible
        listOf("Architect", "Builder", "Audit", "Compile", "Fix").forEach { label ->
            composeRule.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed()
        }

        composeRule.onNodeWithTag("forge_autofix_toggle").performScrollTo().performClick()
        assertEquals(false, toggledAutoFix)

        composeRule.onNodeWithTag("forge_retry_cap_4").performScrollTo().performClick()
        assertEquals(4, selectedRetryCap)

        // Select diagnostic 1 and send to patcher
        composeRule.onNodeWithTag("forge_diag_checkbox_${d1.stableId()}").performScrollTo().performClick()
        composeRule.onNodeWithTag("forge_send_selected_errors_button").performScrollTo().performClick()
        assertEquals(setOf(d1.stableId()), sentDiagnostics)

        // Accept pending diff
        composeRule.onNodeWithTag("forge_diff_accept_patch_1").performScrollTo().performClick()
        assertEquals("patch_1", acceptedPatchId)
    }

    @Test
    fun theForgeScreen_allowsLocalOnlyEnableWithoutCloudKey() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences(ForgeIsolatedStore.GATE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        val store = ForgeIsolatedStore(context)
        val tmp = File(context.cacheDir, "local_only_ui_${System.nanoTime()}").apply { mkdirs() }
        val storage = ForgeWorkspaceStorage(tmp)
        val cloud = ForgeCloudClient(store)
        val verify = ForgeVerifyRunner(context, storage, store)
        val engine = ForgeEngine(store, storage, cloud, verify) { _, _, _ -> Result.success("{}") }

        try {
            composeRule.setContent {
                ForgePalTheme(darkTheme = true) {
                    TheForgeScreen(
                        store = store,
                        storage = storage,
                        engine = engine,
                        onNavigateBack = {},
                    )
                }
            }

            composeRule.onNodeWithTag("theforge_gate_provider_local_only").performScrollTo().performClick()
            composeRule.onNodeWithTag("theforge_enable_button").performScrollTo().performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithText("LOCAL-ONLY MODE • AIR-GAPPED (LOCAL_ONLY)").assertIsDisplayed()
            assertTrue(store.gateState.value.isEnabled)
        } finally {
            cloud.teardown()
            tmp.deleteRecursively()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForgeFaqMainActivityNavigationTest {

    @get:Rule
    val activityRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun mainActivity_navigatesFromSettingsAndTheForgeToFaqScreen() {
        // Path 1: Settings -> Build-to-Deploy FAQ -> Back
        activityRule.onNodeWithTag("nav_tab_settings").performClick()
        activityRule.waitForIdle()
        activityRule.onNodeWithTag("settings_hub_list").performScrollToNode(hasTestTag("settings_open_forge_faq"))
        activityRule.onNodeWithTag("settings_open_forge_faq").performClick()
        activityRule.waitForIdle()
        activityRule.onNodeWithTag("forge_faq_search_input").assertIsDisplayed()
        assertTrue(
            "Bottom navigation must be hidden on FAQ sub-route",
            activityRule.onAllNodesWithTag("nav_tab_settings").fetchSemanticsNodes().isEmpty(),
        )
        activityRule.onNodeWithTag("forge_faq_back_button").performClick()
        activityRule.waitForIdle()
        activityRule.onNodeWithTag("settings_hub_list").assertIsDisplayed()

        // Path 2: Settings -> The Forge -> ? FAQ icon -> Back
        activityRule.onNodeWithTag("settings_hub_list").performScrollToNode(hasTestTag("settings_open_the_forge"))
        activityRule.onNodeWithTag("settings_open_the_forge").performClick()
        activityRule.waitForIdle()
        activityRule.onNodeWithTag("theforge_open_faq_button").performClick()
        activityRule.waitForIdle()
        activityRule.onNodeWithTag("forge_faq_search_input").assertIsDisplayed()
        assertTrue(
            "Bottom navigation must be hidden on FAQ sub-route",
            activityRule.onAllNodesWithTag("nav_tab_settings").fetchSemanticsNodes().isEmpty(),
        )
        activityRule.onNodeWithTag("forge_faq_back_button").performClick()
        activityRule.waitForIdle()
        assertFalse(activityRule.onAllNodesWithTag("theforge_open_faq_button").fetchSemanticsNodes().isEmpty())
    }
}
