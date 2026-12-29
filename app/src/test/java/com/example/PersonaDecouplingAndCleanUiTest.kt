package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.ForgePalDatabase
import com.example.data.local.entity.GovernanceMode
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.ModelStatus
import com.example.data.local.entity.PersonaEntity
import com.example.data.local.entity.PolicyActionMode
import com.example.data.local.entity.PolicyRuleEntity
import com.example.data.repository.PersonaCatalogRepository
import com.example.data.repository.PersonaRepository
import com.example.ui.chat.ChatScreen
import com.example.ui.chat.ChatUiState
import com.example.ui.personas.AddPersonaDialog
import com.example.ui.personas.PersonasScreen
import com.example.ui.theme.ForgePalTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PersonaDecouplingAndCleanUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun defaultAndCatalogPersonas_areDecoupledAndClearAllModelBindingsWorks() = runTest {
        assertTrue(PersonaRepository.DEFAULT_PERSONAS.all { it.modelId == null })

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, ForgePalDatabase::class.java)
            .addCallback(ForgePalDatabase.FTS5_CALLBACK)
            .allowMainThreadQueries()
            .build()
        try {
            val catalogRepo = PersonaCatalogRepository(context, db.personaDao())
            val catalog = catalogRepo.loadCatalogFromAssets()
            assertEquals(23, catalog.size)
            assertTrue(catalog.all { it.modelId == null })

            // Simulate legacy persisted persona bound to a specific model
            db.personaDao().upsertPersona(
                PersonaEntity(
                    id = "legacy-bound",
                    name = "Legacy Bound",
                    systemPrompt = "Test",
                    modelId = "phi4-mini-3.8b-q4km",
                ),
            )
            val coreRepo = PersonaRepository(db.personaDao())
            coreRepo.ensureDefaultPersonasSeeded()
            catalogRepo.ensureCatalogSeeded()

            val all = db.personaDao().observeAllPersonas().first()
            assertTrue("Expected all persisted personas to have modelId == null", all.all { it.modelId == null })
        } finally {
            db.close()
        }
    }

    @Test
    fun personasScreen_cardsAndForgeGateStartMinimizedAndExpandOnDemand() {
        val persona = PersonaEntity(
            id = "p_clean",
            name = "Budget Fridge Chef",
            systemPrompt = "Turn leftover ingredients into tasty meals.",
            category = "Everyday Helpers",
            governanceMode = GovernanceMode.OFF,
            modelId = null,
        )
        val rule = PolicyRuleEntity(
            toolName = "web_search",
            displayName = "Web Search",
            description = "Search the web",
            actionMode = PolicyActionMode.ASK_HUMAN,
        )
        var usedPersonaId: String? = null

        composeRule.setContent {
            ForgePalTheme {
                PersonasScreen(
                    personas = listOf(persona),
                    models = emptyList(),
                    policyRules = listOf(rule),
                    onDeletePersona = {},
                    onUsePersona = { usedPersonaId = it.id },
                )
            }
        }
        composeRule.waitForIdle()

        // Collapsed card shows name, category, Use action, and NO model binding text or expanded settings
        composeRule.onNodeWithTag("persona_card_p_clean").assertIsDisplayed()
        composeRule.onNodeWithText("No model bound", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("persona_settings_panel_p_clean").assertDoesNotExist()
        composeRule.onNodeWithTag("persona_guides_button_p_clean").assertDoesNotExist()
        composeRule.onNodeWithTag("persona_tool_web_search_ask_human").assertDoesNotExist()

        // Tapping Use selects persona cleanly
        composeRule.onNodeWithTag("use_persona_p_clean").performClick()
        assertEquals("p_clean", usedPersonaId)

        // Tapping Settings toggle expands the clean drawer with Guides, Clone, Edit, Delete, and tone sliders
        composeRule.onNodeWithTag("persona_settings_toggle_p_clean").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("persona_settings_panel_p_clean").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("edit_persona_p_clean").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("delete_persona_p_clean").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("persona_guides_button_p_clean").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("persona_clone_button_p_clean").performScrollTo().assertIsDisplayed()

        // ForgeGate permissions stay collapsed until toggled
        composeRule.onNodeWithTag("personas_list")
            .performScrollToNode(hasTestTag("personas_forgegate_toggle"))
        composeRule.onNodeWithTag("personas_forgegate_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("personas_list")
            .performScrollToNode(hasTestTag("persona_tool_web_search_ask_human"))
        composeRule.onNodeWithTag("persona_tool_web_search_ask_human").assertIsDisplayed()
    }

    @Test
    fun addPersonaDialog_hasNoModelPickerCollapsesAdvancedAndSavesNullModelId() {
        var savedModelId: String? = "sentinel"
        var savedName = ""
        val models = listOf(
            ModelEntity(
                id = "m1",
                name = "SmolLM3-3B",
                repoUrl = "https://example.com",
                fileName = "smol.gguf",
                fileSizeGb = 2.0f,
                quant = "Q4_K_M",
                bestUseTag = "General",
                description = "Desc",
                sha256 = "",
            ),
        )
        composeRule.setContent {
            ForgePalTheme {
                AddPersonaDialog(
                    models = models,
                    onDismiss = {},
                    onSave = { _, name, _, _, modelId, _, _, _, _ ->
                        savedName = name
                        savedModelId = modelId
                    },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("persona_model_picker").assertDoesNotExist()
        composeRule.onNodeWithTag("persona_airgap_switch").assertDoesNotExist()
        composeRule.onNodeWithTag("persona_context_slider").assertDoesNotExist()

        composeRule.onNodeWithTag("persona_dialog_advanced_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("persona_airgap_switch").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("persona_name_input").performScrollTo().performTextReplacement("Travel Planner")
        composeRule.onNodeWithTag("save_persona_button").performClick()
        composeRule.waitForIdle()

        assertEquals("Travel Planner", savedName)
        assertNull("Saved persona must not bind to a specific model", savedModelId)
    }

    @Test
    fun chatScreen_resolvesActiveModelIndependentlyOfPersonaModelId() {
        val personaWithStaleId = PersonaEntity(
            id = "p_stale",
            name = "Helper",
            systemPrompt = "Help",
            modelId = "stale-model-id",
            preferredProvider = InferenceProvider.LOCAL,
        )
        val models = listOf(
            ModelEntity(
                id = "stale-model-id",
                name = "Wrong Old Model",
                repoUrl = "https://example.com",
                fileName = "old.gguf",
                fileSizeGb = 2.0f,
                quant = "Q4_K_M",
                bestUseTag = "Old",
                description = "Old",
                sha256 = "",
            ),
            ModelEntity(
                id = "ready-model-id",
                name = "Qwen3-4B Ready",
                repoUrl = "https://example.com",
                fileName = "qwen.gguf",
                fileSizeGb = 2.5f,
                quant = "Q4_K_M",
                bestUseTag = "Ready",
                description = "Ready",
                sha256 = "",
                status = ModelStatus.READY,
            ),
        )
        composeRule.setContent {
            ForgePalTheme {
                ChatScreen(
                    chatState = ChatUiState(
                        activePersonaId = "p_stale",
                        activeLocalModelId = "ready-model-id",
                    ),
                    hardwareProfile = null,
                    personas = listOf(personaWithStaleId),
                    models = models,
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
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_model_dropdown_chip")
            .assertIsDisplayed()
            .assertTextContains("Qwen3-4B Ready", substring = true)
        composeRule.onNodeWithText("Wrong Old Model", substring = true).assertDoesNotExist()
    }
}
