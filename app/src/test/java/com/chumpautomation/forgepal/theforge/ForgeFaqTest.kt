package com.chumpautomation.forgepal.theforge

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.chumpautomation.forgepal.theforge.faq.ForgeFaqParser
import com.chumpautomation.forgepal.theforge.faq.ForgeFaqScreen
import com.example.ui.theme.ForgePalTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForgeFaqTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun faqAsset_parsesAll6SectionsAndContainsZeroPersonalSandboxReferences() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val markdown = context.assets.open("faq_build_deploy.md").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val sections = ForgeFaqParser.parse(markdown)

        val expectedIds = listOf(
            "toolchain-setup",
            "forge-error-loop",
            "compile-signing",
            "sideload-install",
            "play-distribution",
            "byo-cloud-sandbox",
        )
        assertEquals(expectedIds, sections.map { it.id })
        sections.forEach { sec ->
            assertTrue("Section '${sec.id}' must have >= 2 entries, had ${sec.entries.size}", sec.entries.size >= 2)
        }
        assertTrue(markdown.contains("https://your-sandbox.example.com"))

        // Split literal strings so this test never embeds private tokens/hostnames
        val forbidden = listOf(
            "sandbox-" + "server",
            "mobile-sandbox-" + "compiler",
            ".run" + ".app",
        )
        val lower = markdown.lowercase()
        forbidden.forEach { token ->
            assertFalse("FAQ must not reference private host/project literal: $token", lower.contains(token))
        }
    }

    @Test
    fun faqScreen_filtersBySearchQueryAndExpandsInitialSection() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val markdown = context.assets.open("faq_build_deploy.md").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val sections = ForgeFaqParser.parse(markdown)
        val byoFirstEntry = sections.first { it.id == "byo-cloud-sandbox" }.entries.first()

        composeTestRule.setContent {
            ForgePalTheme(darkTheme = true) {
                ForgeFaqScreen(
                    sections = sections,
                    initialSectionId = "byo-cloud-sandbox",
                    onNavigateBack = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        // Auto-expanded section 6 body text / placeholder visible immediately
        composeTestRule.onNodeWithText(byoFirstEntry.question, substring = true).assertIsDisplayed()
        composeTestRule.onAllNodesWithText("your-sandbox.example.com", substring = true)
            .fetchSemanticsNodes().let { assertTrue("Expected auto-expanded BYO content", it.isNotEmpty()) }

        // Filter by "zipalign"
        composeTestRule.onNodeWithTag("forge_faq_search_input").performTextInput("zipalign")
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithText("zipalign", substring = true, ignoreCase = true)
            .fetchSemanticsNodes().let { assertTrue("Expected zipalign FAQ match", it.isNotEmpty()) }
        assertTrue(
            "Unrelated BYO entry should be filtered out",
            composeTestRule.onAllNodesWithText(byoFirstEntry.question, substring = true)
                .fetchSemanticsNodes().isEmpty(),
        )
    }
}
