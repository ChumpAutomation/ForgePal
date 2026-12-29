package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.example.core.hardware.DeviceHardwareProfile
import com.example.core.knowledge.CitationSource
import com.example.core.tools.ToolActionPreview
import com.example.core.tools.ToolBindingRegistry
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.PersonaDocumentEntity
import com.example.data.local.entity.PersonaDocumentStatus
import com.example.data.local.entity.PersonaEntity
import com.example.ui.everyday.AppExperienceMode
import com.example.ui.everyday.ChatCitationChips
import com.example.ui.everyday.DeviceStarterProfiler
import com.example.ui.everyday.EverydayModeStrip
import com.example.ui.everyday.PersonaKnowledgeSheet
import com.example.ui.everyday.ToolActionConfirmationCard
import com.example.ui.everyday.filterPersonasForCatalog
import com.example.ui.theme.ForgePalTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EverydayUiAndNavigationTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun deviceStarterProfiler_enforces2xStorageAndPlainLanguageBadge() {
        val models = listOf(
            ModelEntity(
                id = "small",
                name = "Tiny Helper 1.5B",
                repoUrl = "https://huggingface.co/a/b",
                fileName = "tiny.gguf",
                fileSizeGb = 1.0f,
                quant = "Q4_K_M",
                bestUseTag = "Everyday",
                description = "Fast",
                sha256 = "",
            ),
            ModelEntity(
                id = "huge",
                name = "Giant 8B",
                repoUrl = "https://huggingface.co/a/c",
                fileName = "giant.gguf",
                fileSizeGb = 5.0f,
                quant = "Q4_K_M",
                bestUseTag = "Heavy",
                description = "Slow",
                sha256 = "",
            ),
        )
        val roomyProfile = DeviceHardwareProfile(
            totalMemBytes = 8L * 1024 * 1024 * 1024,
            availMemBytes = 4L * 1024 * 1024 * 1024,
            isLowMemory = false,
            socModel = "Snapdragon",
            socManufacturer = "Qualcomm",
            abi = "arm64-v8a",
            cpuCores = 8,
            hasI8mm = true,
            hasDotProd = true,
            vulkan = com.example.core.hardware.VulkanCapability(supported = true, hardwareLevel = 1),
            storage = com.example.core.hardware.StorageTelemetry(totalDiskGb = 64f, freeDiskGb = 4f, modelsUsedGb = 0f),
        )
        val okRec = DeviceStarterProfiler.recommendStarterModel(roomyProfile, models)
        assertNotNull(okRec)
        assertEquals("small", okRec!!.model.id)
        assertTrue(okRec.hasEnoughStorage)
        assertTrue(okRec.badge.contains("Works Offline"))

        val crampedProfile = roomyProfile.copy(
            storage = roomyProfile.storage.copy(freeDiskGb = 1f),
        )
        val lowRec = DeviceStarterProfiler.recommendStarterModel(crampedProfile, models)!!
        assertFalse("1 GB free must fail 2x storage check for 1 GB model", lowRec.hasEnoughStorage)
    }

    @Test
    fun personaCatalogFilter_hidesSpicy18PlusByDefaultAndRevealsWhenToggled() {
        val list = listOf(
            PersonaEntity(id = "e1", name = "Fixer", systemPrompt = "fix", category = "Everyday Helpers", isSpicy18Plus = false),
            PersonaEntity(id = "s1", name = "Roast Coach", systemPrompt = "roast", category = "Unhinged & Comedy", isSpicy18Plus = true),
        )
        assertEquals(listOf("e1"), filterPersonasForCatalog(list, "", "All", showSpicy18Plus = false).map { it.id })
        assertEquals(listOf("e1", "s1"), filterPersonasForCatalog(list, "", "All", showSpicy18Plus = true).map { it.id })
        assertEquals(listOf("s1"), filterPersonasForCatalog(list, "roast", "Unhinged & Comedy", showSpicy18Plus = true).map { it.id })
    }

    @Test
    fun knowledgeSheet_showsAirGapLockBannerAndDisablesOutsideToggle() {
        val persona = PersonaEntity(id = "p1", name = "Helper", systemPrompt = "hi", allowOutsideFetch = true)
        val doc = PersonaDocumentEntity(
            docId = "d1",
            personaId = "p1",
            displayName = "Manual.pdf",
            localFilePath = "/tmp/m.pdf",
            sha256 = "abc",
            pageCount = 12,
            chunkCount = 18,
            status = PersonaDocumentStatus.READY,
        )
        composeRule.setContent {
            ForgePalTheme {
                PersonaKnowledgeSheet(
                    persona = persona,
                    documents = listOf(doc),
                    isGlobalAirGapActive = true,
                    onAddPdfs = {},
                    onDeleteDocument = {},
                    onUpdateOutsideFetch = { _, _ -> },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("knowledge_doc_d1").assertIsDisplayed()
        composeRule.onNodeWithTag("knowledge_airgap_lock_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("knowledge_outside_fetch_toggle").assertIsNotEnabled()
    }

    @Test
    fun toolActionConfirmationCard_allowsEditingPreviewAndConfirmCancel() {
        var confirmedFields: Map<String, String>? = null
        var cancelled = false
        val preview = ToolActionPreview(
            toolId = ToolBindingRegistry.TOOL_MAPS_SEARCH,
            title = "Maps Search",
            summary = "Open location search",
            targetAppLabel = "Maps",
            editableFields = linkedMapOf("query" to "coffee"),
        )
        composeRule.setContent {
            ForgePalTheme {
                ToolActionConfirmationCard(
                    preview = preview,
                    onConfirm = { confirmedFields = it },
                    onCancel = { cancelled = true },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tool_confirm_field_query").performTextReplacement("espresso bar")
        composeRule.onNodeWithTag("tool_confirm_open").performClick()
        assertEquals("espresso bar", confirmedFields?.get("query"))

        composeRule.onNodeWithTag("tool_confirm_cancel").performClick()
        assertTrue(cancelled)
    }

    @Test
    fun chatCitationChips_opensPassagePreviewAndCancelsOutsideIndicator() {
        var cancelledFetch = false
        val citations = listOf(
            CitationSource(docName = "Manual.pdf", pageNumber = 18, excerpt = "Reset valve slowly."),
            CitationSource(docName = "Wikipedia", pageNumber = 0, excerpt = "Heat pumps move heat.", url = "https://example.org", isOutsideSource = true),
        )
        composeRule.setContent {
            ForgePalTheme {
                ChatCitationChips(
                    citations = citations,
                    isCheckingOutsideSources = true,
                    onCancelOutsideFetch = { cancelledFetch = true },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("checking_outside_sources_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("cancel_outside_sources_button").performClick()
        assertTrue(cancelledFetch)

        composeRule.onNodeWithTag("citation_chip_0").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("citation_preview_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Reset valve slowly.").assertIsDisplayed()
    }

    @Test
    fun everydayModeStrip_switchesModesAndOpensTheForge() {
        var selectedMode = AppExperienceMode.EVERYDAY
        var openedForge = false
        composeRule.setContent {
            ForgePalTheme {
                EverydayModeStrip(
                    mode = selectedMode,
                    quickNotesCount = 2,
                    onSwitchMode = { selectedMode = it },
                    onOpenTheForge = { openedForge = true },
                    onPickStarterPrompt = {},
                    showStarterChips = true,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mode_chip_builder_pro").performClick()
        assertEquals(AppExperienceMode.BUILDER_PRO, selectedMode)
        composeRule.onNodeWithTag("everyday_open_the_forge").performClick()
        assertTrue(openedForge)
    }
}
