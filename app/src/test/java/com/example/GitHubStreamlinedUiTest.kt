package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.example.core.github.GitHubPushClient
import com.example.core.github.GitHubPushConfig
import com.example.core.github.GitHubPushSource
import com.example.ui.providers.GitHubPushCard
import com.example.ui.theme.ForgePalTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GitHubStreamlinedUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun gitHubPushCard_clearPatDoesNotWrapVerticallyOnNarrowPhone() {
        composeRule.setContent {
            ForgePalTheme {
                Box(modifier = Modifier.width(360.dp).height(760.dp)) {
                    GitHubPushCard(
                        config = GitHubPushConfig(
                            ownerRepo = "ChumpAutomation/ForgePal",
                            branch = "main",
                            remoteSubdir = "",
                            hasToken = true,
                            maskedToken = "ghp_••••iE0x",
                        ),
                        workspaceFileCount = 0,
                        lastResult = null,
                        isBusy = false,
                        onSaveConfig = { _, _, _, _ -> },
                        onTestAccess = { _, _, _, _ -> },
                        onPushWorkspace = { _, _, _, _, _, _, _ -> },
                        onClearToken = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val clearButtonBounds = composeRule.onNodeWithTag("github_clear_pat_button")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Clear PAT button should be wider than tall on single line, got $clearButtonBounds",
            clearButtonBounds.width > clearButtonBounds.height,
        )
        composeRule.onNodeWithText("Subfolder").assertIsDisplayed()
        composeRule.onAllNodesWithText("Subfolder (optional)").assertCountEquals(0)
    }

    @Test
    fun gitHubPushCard_enablesTestAndPushWithoutSeparateSaveAndSelectsForgeSource() {
        var testedRepo: String? = null
        var testedToken: String? = null
        var pushedRepo: String? = null
        var pushedSourceId: String? = null

        val tempRoot = File.createTempFile("gh_card_", "").apply { delete(); mkdirs() }
        val sources = listOf(
            GitHubPushSource(
                id = GitHubPushClient.DEFAULT_SOURCE_ID,
                label = "ForgePal Workspace",
                directory = tempRoot,
                fileCount = 0,
            ),
            GitHubPushSource(
                id = "forge:ws_1",
                label = "Forge: DemoApp",
                directory = tempRoot,
                fileCount = 5,
            ),
        )

        try {
            composeRule.setContent {
                ForgePalTheme {
                    Column(
                        modifier = Modifier
                            .width(390.dp)
                            .height(900.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        GitHubPushCard(
                            config = GitHubPushConfig(),
                            workspaceFileCount = 0,
                            pushSources = sources,
                            lastResult = null,
                            isBusy = false,
                            onSaveConfig = { _, _, _, _ -> },
                            onTestAccess = { repo, _, _, tok ->
                                testedRepo = repo
                                testedToken = tok
                            },
                            onPushWorkspace = { repo, _, _, _, _, _, sourceId ->
                                pushedRepo = repo
                                pushedSourceId = sourceId
                            },
                            onClearToken = {},
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("github_test_button").performScrollTo().assertIsNotEnabled()
            composeRule.onNodeWithTag("github_push_button").performScrollTo().assertIsNotEnabled()

            composeRule.onNodeWithTag("github_repo_input")
                .performScrollTo()
                .performTextInput("https://github.com/ChumpAutomation/ForgePal")
            composeRule.onNodeWithTag("github_token_input")
                .performScrollTo()
                .performTextInput("ghp_1234567890abcdef")
            composeRule.waitForIdle()

            // Test and Push immediately enabled without tapping Save first
            composeRule.onNodeWithTag("github_test_button").performScrollTo().assertIsEnabled().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("github_source_forge:ws_1").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("github_push_button").performScrollTo().assertIsEnabled().performClick()
            composeRule.waitForIdle()

            assertEquals("https://github.com/ChumpAutomation/ForgePal", testedRepo)
            assertEquals("ghp_1234567890abcdef", testedToken)
            assertEquals("https://github.com/ChumpAutomation/ForgePal", pushedRepo)
            assertEquals("forge:ws_1", pushedSourceId)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun gitHubPushClient_normalizesUrlsSshAndDiscoversForgeWorkspaces() {
        assertEquals(
            "ChumpAutomation/ForgePal",
            GitHubPushClient.validateOwnerRepo("https://github.com/ChumpAutomation/ForgePal/tree/main"),
        )
        assertEquals(
            "ChumpAutomation/ForgePal",
            GitHubPushClient.validateOwnerRepo("git@github.com:ChumpAutomation/ForgePal.git"),
        )
        assertEquals(
            "ChumpAutomation/ForgePal",
            GitHubPushClient.validateOwnerRepo("github.com/ChumpAutomation/ForgePal"),
        )
        assertNull(GitHubPushClient.validateOwnerRepo("only-owner"))

        val filesRoot = File.createTempFile("fp_sources_", "").apply { delete(); mkdirs() }
        try {
            val defaultWs = File(filesRoot, "forgepal_workspace").apply { mkdirs() }
            val wsDir = File(filesRoot, "theforge_workspaces/demo_1")
            val treeDir = File(wsDir, "tree").apply { mkdirs() }
            File(wsDir, "workspace_meta.json").writeText("""{"projectName":"Demo Notes"}""")
            File(treeDir, "Main.kt").writeText("fun main() {}")

            val discovered = GitHubPushClient.discoverPushSources(filesRoot, defaultWs)
            assertEquals(2, discovered.size)
            assertEquals(GitHubPushClient.DEFAULT_SOURCE_ID, discovered[0].id)
            assertEquals("forge:demo_1", discovered[1].id)
            assertEquals("Forge: Demo Notes", discovered[1].label)
            assertEquals(1, discovered[1].fileCount)
        } finally {
            filesRoot.deleteRecursively()
        }
    }
}
