package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import com.example.data.local.entity.ChatMessageEntity
import com.example.data.local.entity.MessageRole
import com.example.ui.chat.ChatScreen
import com.example.ui.chat.ChatUiState
import com.example.ui.theme.ForgePalTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NavigationAndStreamingScrollTest {

    @get:Rule
    val activityRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun navigation_switchesTopLevelTabsAndSettingsSubRoutesCleanly() {
        activityRule.waitForIdle()

        // 4 clean top-level tabs exist
        activityRule.onNodeWithTag("nav_tab_chat").assertIsDisplayed()
        activityRule.onNodeWithTag("nav_tab_models").assertIsDisplayed()
        activityRule.onNodeWithTag("nav_tab_personas").assertIsDisplayed()
        activityRule.onNodeWithTag("nav_tab_settings").assertIsDisplayed()

        // Navigate to Settings -> Providers -> Back
        activityRule.onNodeWithTag("nav_tab_settings").performClick()
        activityRule.waitForIdle()
        activityRule.onNodeWithTag("settings_open_providers").assertIsDisplayed().performClick()
        activityRule.waitForIdle()

        // Bottom bar hides on sub-route, back arrow is shown
        activityRule.onNodeWithTag("nav_tab_chat").assertDoesNotExist()
        activityRule.onNodeWithTag("nav_back_button").assertIsDisplayed().performClick()
        activityRule.waitForIdle()

        // Back in Settings hub -> open Voice & Local API -> Back
        activityRule.onNodeWithTag("nav_tab_settings").assertIsDisplayed()
        activityRule.onNodeWithTag("settings_open_voice_api").performClick()
        activityRule.waitForIdle()
        activityRule.onNodeWithTag("nav_back_button").performClick()
        activityRule.waitForIdle()

        // Open Governance & Audit -> Back
        activityRule.onNodeWithTag("settings_open_audit").performClick()
        activityRule.waitForIdle()
        activityRule.onNodeWithTag("nav_back_button").performClick()
        activityRule.waitForIdle()

        // Return to Chat tab
        activityRule.onNodeWithTag("nav_tab_chat").performClick()
        activityRule.waitForIdle()
        activityRule.onNodeWithTag("chat_prompt_input").assertIsDisplayed()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChatStreamingScrollTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun chatScreen_allowsScrollingUpWhileStreamingAndReengagesOnJumpButton() {
        val history = (1..18).map { idx ->
            ChatMessageEntity(
                id = idx.toLong(),
                sessionId = "s1",
                role = if (idx % 2 == 1) MessageRole.USER else MessageRole.ASSISTANT,
                content = "Message #$idx with enough text to occupy vertical space in the chat list.",
            )
        }
        var uiState by mutableStateOf(
            ChatUiState(
                sessionId = "s1",
                messages = history,
                streamingBuffer = "Initial streamed tokens",
                isStreaming = true,
            ),
        )

        composeRule.setContent {
            ForgePalTheme {
                Box(modifier = Modifier.width(380.dp).height(640.dp)) {
                    ChatScreen(
                        chatState = uiState,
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

        // User scrolls up to the first message while model is still streaming
        composeRule.onNodeWithTag("chat_messages_list").performScrollToIndex(0)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Message #1 with enough text to occupy vertical space in the chat list.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("chat_scroll_to_bottom_button").assertIsDisplayed()

        // More streamed tokens arrive -> must NOT snap user back to bottom
        uiState = uiState.copy(
            streamingBuffer = uiState.streamingBuffer + "\nMore streaming output line 1\nMore streaming output line 2",
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Message #1 with enough text to occupy vertical space in the chat list.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("chat_scroll_to_bottom_button").assertIsDisplayed()

        // Tapping jump-to-bottom scrolls back down and hides the jump button
        composeRule.onNodeWithTag("chat_scroll_to_bottom_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_scroll_to_bottom_button").assertDoesNotExist()
    }
}
