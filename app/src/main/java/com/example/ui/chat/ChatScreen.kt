package com.example.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.hardware.DeviceHardwareProfile
import com.example.core.security.ApiProfile
import com.example.data.local.entity.ChatMessageEntity
import com.example.data.local.entity.GovernanceMode
import com.example.data.local.entity.GovernanceStatus
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.MessageRole
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.ModelStatus
import com.example.data.local.entity.PersonaEntity
import com.example.ui.theme.ForgePalTheme
import java.util.Locale
import kotlinx.coroutines.launch

data class ChatUiState(
    val sessionId: String = DEFAULT_SESSION_ID,
    val messages: List<ChatMessageEntity> = emptyList(),
    val streamingBuffer: String = "",
    val streamingReasoning: String = "",
    val isThinkingActive: Boolean = false,
    val isStreaming: Boolean = false,
    val cloudEscalate: Boolean = false,
    val toolsEnabled: Boolean = false,
    val activePersonaId: String? = null,
    val activeLocalModelId: String? = null,
    val lastTokensPerSecond: Float = 0f,
    val lastPromptTokens: Int = 0,
    val lastGeneratedTokens: Int = 0,
    val lastError: String? = null,
    val lastFailedPrompt: String? = null,
    val isLowMemoryWarning: Boolean = false,
    val lastCitations: List<com.example.core.knowledge.CitationSource> = emptyList(),
    val isCheckingOutsideSources: Boolean = false,
    val pendingToolPreview: com.example.core.tools.ToolActionPreview? = null,
) {
    companion object {
        const val DEFAULT_SESSION_ID = "default-chat-session"
    }
}

@Composable
fun ChatScreen(
    chatState: ChatUiState,
    hardwareProfile: DeviceHardwareProfile?,
    personas: List<PersonaEntity>,
    models: List<ModelEntity>,
    apiProfiles: List<ApiProfile>,
    activeApiProfileId: String?,
    onSelectPersona: (PersonaEntity) -> Unit,
    onSelectLocalModel: (ModelEntity) -> Unit,
    onSelectCloudProfile: (ApiProfile) -> Unit,
    onSetGovernanceMode: (GovernanceMode) -> Unit,
    onToggleCloudEscalate: (Boolean) -> Unit,
    onToggleTools: (Boolean) -> Unit = {},
    onSendMessage: (String) -> Unit,
    onAbortStreaming: () -> Unit,
    onRetryLast: () -> Unit,
    onNewChat: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenModels: () -> Unit = {},
    onSwitchCloudEscalate: () -> Unit = {},
    isLocalNativeAvailable: Boolean = true,
    onNotify: (String) -> Unit,
    experienceMode: com.example.ui.everyday.AppExperienceMode? = null,
    recentQuickNotes: List<com.example.data.local.entity.QuickNoteEntity> = emptyList(),
    onSwitchExperienceMode: (com.example.ui.everyday.AppExperienceMode) -> Unit = {},
    onOpenTheForge: () -> Unit = {},
    onCancelOutsideFetch: () -> Unit = {},
    onConfirmToolAction: (com.example.core.tools.ToolActionPreview, Map<String, String>) -> Unit = { _, _ -> },
    onCancelToolAction: () -> Unit = {},
    onQuickTuneChange: (PersonaEntity, Float, Float, Float) -> Unit = { _, _, _, _ -> },
    onQuickTuneCommit: (String) -> Unit = {},
    prefillPrompt: String? = null,
    onPrefillConsumed: () -> Unit = {},
) {
    val activePersona = remember(personas, chatState.activePersonaId) {
        personas.firstOrNull { it.id == chatState.activePersonaId } ?: personas.firstOrNull()
    }
    val activeModel = remember(models, chatState.activeLocalModelId) {
        chatState.activeLocalModelId?.let { id -> models.firstOrNull { it.id == id } }
            ?: models.firstOrNull { it.status == ModelStatus.READY }
            ?: models.firstOrNull()
    }
    val activeCloudProfile = remember(apiProfiles, activeApiProfileId) {
        apiProfiles.firstOrNull { it.id == activeApiProfileId } ?: apiProfiles.firstOrNull()
    }

    var draft by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(prefillPrompt) {
        if (!prefillPrompt.isNullOrBlank()) {
            draft = prefillPrompt
            onPrefillConsumed()
        }
    }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val isImeVisible by remember(imeInsets, density) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }

    var autoFollow by remember(chatState.sessionId) { mutableStateOf(true) }
    var isProgrammaticScroll by remember { mutableStateOf(false) }

    val hasMessagesOrStream = chatState.messages.isNotEmpty() ||
        chatState.isStreaming ||
        chatState.streamingBuffer.isNotEmpty() ||
        chatState.streamingReasoning.isNotEmpty()

    val isAtBottom by remember {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            if (totalItems == 0) {
                true
            } else {
                val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()
                lastVisible != null &&
                    lastVisible.index >= totalItems - 1 &&
                    (lastVisible.offset + lastVisible.size) <= (layoutInfo.viewportEndOffset + 24)
            }
        }
    }

    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                autoFollow = false
            }
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                listState.isScrollInProgress,
            )
        }.collect { (_, _, scrolling) ->
            if (!isProgrammaticScroll) {
                if (!isAtBottom) {
                    autoFollow = false
                } else if (!scrolling) {
                    autoFollow = true
                }
            }
        }
    }

    val lastMessageId = chatState.messages.lastOrNull()?.id
    val lastMessageRole = chatState.messages.lastOrNull()?.role
    LaunchedEffect(lastMessageId) {
        if (lastMessageRole == MessageRole.USER) {
            autoFollow = true
        }
    }

    LaunchedEffect(
        chatState.messages.size,
        chatState.streamingBuffer.length,
        chatState.streamingReasoning.length,
        isImeVisible,
        autoFollow,
    ) {
        if (!hasMessagesOrStream || !autoFollow || listState.isScrollInProgress) {
            return@LaunchedEffect
        }
        val hasStreamingItem = chatState.isStreaming ||
            chatState.streamingBuffer.isNotEmpty() ||
            chatState.streamingReasoning.isNotEmpty()
        val lastAnchorIndex = chatState.messages.size + if (hasStreamingItem) 1 else 0
        isProgrammaticScroll = true
        try {
            if (chatState.isStreaming) {
                listState.scrollToItem(lastAnchorIndex)
            } else {
                listState.animateScrollToItem(lastAnchorIndex)
            }
        } finally {
            isProgrammaticScroll = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Quick-switch header bar (Persona, Model/Provider, Governance)
        ChatQuickSwitchHeader(
            activePersona = activePersona,
            personas = personas,
            activeModel = activeModel,
            models = models,
            activeCloudProfile = activeCloudProfile,
            apiProfiles = apiProfiles,
            onSelectPersona = onSelectPersona,
            onSelectLocalModel = onSelectLocalModel,
            onSelectCloudProfile = onSelectCloudProfile,
            onSetGovernanceMode = onSetGovernanceMode,
            onNewChat = onNewChat,
            onOpenProviders = onOpenProviders,
        )

        // Front-and-center compact quick-tune tone bar (Sarcasm / Length / Chaos)
        activePersona?.let { persona ->
            PersonaQuickTuneBar(
                persona = persona,
                isStreaming = chatState.isStreaming,
                onToneChange = onQuickTuneChange,
                onToneCommit = onQuickTuneCommit,
            )
        }

        // Optional Everyday / Builder Pro mode strip
        if (experienceMode != null) {
            com.example.ui.everyday.EverydayModeStrip(
                mode = experienceMode,
                quickNotesCount = recentQuickNotes.size,
                onSwitchMode = onSwitchExperienceMode,
                onOpenTheForge = onOpenTheForge,
                onPickStarterPrompt = { prompt -> draft = prompt },
                showStarterChips = !hasMessagesOrStream,
                recentNotes = recentQuickNotes,
            )
        }

        // Low-memory pressure warning banner
        if (chatState.isLowMemoryWarning || hardwareProfile?.isLowMemory == true) {
            LowMemoryBanner(hardwareProfile = hardwareProfile)
        }

        // Message list or empty state
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .widthIn(max = 760.dp),
        ) {
            if (!hasMessagesOrStream) {
                ChatEmptyState(
                    activePersona = activePersona,
                    activeModel = activeModel,
                    onPickPrompt = { prompt -> draft = prompt },
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().testTag("chat_messages_list"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(chatState.messages, key = { it.id }) { msg ->
                        ChatMessageBubble(
                            message = msg,
                            onNotify = onNotify,
                        )
                    }
                    val showStreamingBubble = chatState.isStreaming ||
                        chatState.streamingBuffer.isNotEmpty() ||
                        chatState.streamingReasoning.isNotEmpty()
                    if (showStreamingBubble) {
                        item(key = "streaming_bubble") {
                            StreamingAssistantBubble(
                                content = chatState.streamingBuffer,
                                reasoning = chatState.streamingReasoning,
                                isThinkingActive = chatState.isThinkingActive,
                                isStreaming = chatState.isStreaming,
                                tokensPerSec = chatState.lastTokensPerSecond,
                            )
                        }
                    }
                    item(key = "chat_bottom_anchor") {
                        Spacer(modifier = Modifier.height(1.dp))
                    }
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = hasMessagesOrStream && !isAtBottom,
                    enter = fadeIn() + scaleIn(initialScale = 0.85f),
                    exit = fadeOut() + scaleOut(targetScale = 0.85f),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp),
                ) {
                    SmallFloatingActionButton(
                        onClick = {
                            autoFollow = true
                            val hasStreamingItem = chatState.isStreaming ||
                                chatState.streamingBuffer.isNotEmpty() ||
                                chatState.streamingReasoning.isNotEmpty()
                            val lastAnchorIndex = chatState.messages.size + if (hasStreamingItem) 1 else 0
                            coroutineScope.launch {
                                isProgrammaticScroll = true
                                try {
                                    listState.animateScrollToItem(lastAnchorIndex)
                                } finally {
                                    isProgrammaticScroll = false
                                }
                            }
                        },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("chat_scroll_to_bottom_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.KeyboardArrowDown,
                            contentDescription = "Jump to latest message",
                        )
                    }
                }
            }
        }

        // Citation chips & cancellable outside lookup indicator
        com.example.ui.everyday.ChatCitationChips(
            citations = chatState.lastCitations,
            isCheckingOutsideSources = chatState.isCheckingOutsideSources,
            onCancelOutsideFetch = onCancelOutsideFetch,
            modifier = Modifier.widthIn(max = 760.dp),
        )

        // Single-tap editable confirmation card for external intents / webhooks
        chatState.pendingToolPreview?.let { preview ->
            com.example.ui.everyday.ToolActionConfirmationCard(
                preview = preview,
                onConfirm = { edited -> onConfirmToolAction(preview, edited) },
                onCancel = onCancelToolAction,
                modifier = Modifier.widthIn(max = 760.dp),
            )
        }

        // Error banner with contextual recovery actions
        chatState.lastError?.let { err ->
            ChatErrorBanner(
                error = err,
                canRetry = !chatState.lastFailedPrompt.isNullOrBlank(),
                isAirGapped = activePersona?.isAirGapped == true,
                onRetry = onRetryLast,
                onOpenProviders = onOpenProviders,
                onOpenModels = onOpenModels,
            )
        }

        // Composer bar
        ChatComposerBar(
            draft = draft,
            onDraftChange = { draft = it },
            isStreaming = chatState.isStreaming,
            cloudEscalate = chatState.cloudEscalate,
            toolsEnabled = chatState.toolsEnabled,
            isAirGapped = activePersona?.isAirGapped == true,
            hasCloudProfile = activeCloudProfile != null,
            onToggleCloudEscalate = onToggleCloudEscalate,
            onToggleTools = onToggleTools,
            onSend = {
                val text = draft.trim()
                if (text.isNotEmpty()) {
                    onSendMessage(text)
                    draft = ""
                }
            },
            onAbort = onAbortStreaming,
        )
    }
}

@Composable
fun TelemetryPillsRow(
    tokensPerSecond: Float,
    hardwareProfile: DeviceHardwareProfile?,
    modifier: Modifier = Modifier,
) {
    val semantic = ForgePalTheme.semanticColors
    val lowMem = hardwareProfile?.isLowMemory == true
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Speed,
                    contentDescription = "Tokens per second",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = "${String.format(Locale.US, "%.1f", tokensPerSecond)} t/s",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        hardwareProfile?.let { hw ->
            val ramBg = if (lowMem) semantic.incompatibleContainer else MaterialTheme.colorScheme.surfaceContainerHigh
            val ramFg = if (lowMem) semantic.incompatible else MaterialTheme.colorScheme.onSurface
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = ramBg,
                border = BorderStroke(1.dp, if (lowMem) semantic.incompatible.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Memory,
                        contentDescription = "Available RAM",
                        tint = if (lowMem) semantic.incompatible else semantic.optimal,
                        modifier = Modifier.size(12.dp),
                    )
                    Text(
                        text = "${String.format(Locale.US, "%.1f", hw.availMemGb)}/${String.format(Locale.US, "%.0f", hw.totalMemGb)}G",
                        style = MaterialTheme.typography.labelSmall,
                        color = ramFg,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatQuickSwitchHeader(
    activePersona: PersonaEntity?,
    personas: List<PersonaEntity>,
    activeModel: ModelEntity?,
    models: List<ModelEntity>,
    activeCloudProfile: ApiProfile?,
    apiProfiles: List<ApiProfile>,
    onSelectPersona: (PersonaEntity) -> Unit,
    onSelectLocalModel: (ModelEntity) -> Unit,
    onSelectCloudProfile: (ApiProfile) -> Unit,
    onSetGovernanceMode: (GovernanceMode) -> Unit,
    onNewChat: () -> Unit,
    onOpenProviders: () -> Unit,
) {
    var personaMenuOpen by remember { mutableStateOf(false) }
    var modelMenuOpen by remember { mutableStateOf(false) }
    var govMenuOpen by remember { mutableStateOf(false) }
    val semantic = ForgePalTheme.semanticColors

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 10.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Persona selector
            Box {
                AssistChip(
                    onClick = { personaMenuOpen = true },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Psychology,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Filled.ArrowDropDown,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = {
                        Text(
                            text = activePersona?.name ?: "Persona",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.widthIn(max = 96.dp),
                        )
                    },
                    modifier = Modifier.testTag("chat_persona_dropdown_chip"),
                )
                DropdownMenu(
                    expanded = personaMenuOpen,
                    onDismissRequest = { personaMenuOpen = false },
                ) {
                    personas.forEach { persona ->
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(persona.name, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        text = "${persona.preferredProvider.name} · GOV ${persona.governanceMode.name}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (persona.isAirGapped) Icons.Filled.Lock else Icons.Filled.Psychology,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                personaMenuOpen = false
                                onSelectPersona(persona)
                            },
                        )
                    }
                }
            }

            // Local GGUF / Paid Cloud switcher
            Box {
                val isCloud = activePersona?.preferredProvider == InferenceProvider.CLOUD && activePersona.isAirGapped.not()
                val label = if (isCloud) {
                    activeCloudProfile?.providerName ?: "Cloud BYOK"
                } else {
                    activeModel?.name ?: "Local GGUF"
                }
                AssistChip(
                    onClick = { modelMenuOpen = true },
                    leadingIcon = {
                        Icon(
                            imageVector = if (isCloud) Icons.Filled.Cloud else Icons.Filled.PhoneAndroid,
                            contentDescription = null,
                            tint = if (isCloud) semantic.info else semantic.optimal,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    trailingIcon = {
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    label = {
                        Text(
                            text = label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.widthIn(max = 88.dp),
                        )
                    },
                    modifier = Modifier.testTag("chat_model_dropdown_chip"),
                )
                DropdownMenu(
                    expanded = modelMenuOpen,
                    onDismissRequest = { modelMenuOpen = false },
                ) {
                    models.forEach { model ->
                        val ready = model.status == ModelStatus.READY
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(model.name, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        text = if (ready) "LOCAL · READY · ${model.quant}" else "LOCAL · ${model.status.name}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (ready) semantic.optimal else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            leadingIcon = { Icon(Icons.Filled.PhoneAndroid, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                modelMenuOpen = false
                                onSelectLocalModel(model)
                            },
                        )
                    }
                    if (activePersona?.isAirGapped != true) {
                        apiProfiles.forEach { profile ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text("${profile.providerName} (${profile.defaultModelId})", style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            text = "CLOUD BYOK · ${profile.hostLabel}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = semantic.info,
                                        )
                                    }
                                },
                                leadingIcon = { Icon(Icons.Filled.Cloud, contentDescription = null, tint = semantic.info, modifier = Modifier.size(18.dp)) },
                                onClick = {
                                    modelMenuOpen = false
                                    onSelectCloudProfile(profile)
                                },
                            )
                        }
                        if (apiProfiles.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text("Configure Cloud API Keys…") },
                                leadingIcon = { Icon(Icons.Filled.Cloud, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                onClick = {
                                    modelMenuOpen = false
                                    onOpenProviders()
                                },
                            )
                        }
                    }
                }
            }

            // Governance toggle
            Box {
                val mode = activePersona?.governanceMode ?: GovernanceMode.OFF
                val govColor = when (mode) {
                    GovernanceMode.OFF -> MaterialTheme.colorScheme.onSurfaceVariant
                    GovernanceMode.STRICT -> MaterialTheme.colorScheme.tertiary
                    GovernanceMode.CUSTOM -> MaterialTheme.colorScheme.primary
                }
                AssistChip(
                    onClick = { govMenuOpen = true },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Shield,
                            contentDescription = null,
                            tint = govColor,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    trailingIcon = {
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    label = {
                        Text(
                            text = mode.name.lowercase(Locale.US).replaceFirstChar { it.uppercase(Locale.US) },
                            maxLines = 1,
                            style = MaterialTheme.typography.labelSmall,
                            color = govColor,
                        )
                    },
                    modifier = Modifier.testTag("chat_governance_dropdown_chip"),
                )
                DropdownMenu(
                    expanded = govMenuOpen,
                    onDismissRequest = { govMenuOpen = false },
                ) {
                    GovernanceMode.entries.forEach { target ->
                        DropdownMenuItem(
                            text = { Text("ForgeGate ${target.name}") },
                            leadingIcon = { Icon(Icons.Filled.Shield, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                govMenuOpen = false
                                onSetGovernanceMode(target)
                            },
                        )
                    }
                }
            }

            IconButton(
                onClick = onNewChat,
                modifier = Modifier.testTag("chat_new_session_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.AddComment,
                    contentDescription = "Start new chat session",
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun LowMemoryBanner(hardwareProfile: DeviceHardwareProfile?) {
    val semantic = ForgePalTheme.semanticColors
    Surface(
        color = semantic.incompatibleContainer,
        border = BorderStroke(1.dp, semantic.incompatible.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.WarningAmber,
                contentDescription = "Low memory warning",
                tint = semantic.incompatible,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = "Low memory pressure (${String.format(Locale.US, "%.1f", hardwareProfile?.availMemGb ?: 0f)} GB free). Local inference paused or switch to a smaller quant.",
                style = MaterialTheme.typography.bodySmall,
                color = semantic.incompatible,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatErrorBanner(
    error: String,
    canRetry: Boolean,
    isAirGapped: Boolean,
    onRetry: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenModels: () -> Unit,
) {
    val semantic = ForgePalTheme.semanticColors
    val lower = error.lowercase(Locale.US)
    val isMissingKey = lower.contains("api key") || lower.contains("byok")
    val isModelMissing = lower.contains("no local model") || lower.contains("missing or empty")

    Surface(
        color = semantic.tightFitContainer,
        border = BorderStroke(1.dp, semantic.tightFit.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp)
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("chat_error_banner"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.WarningAmber,
                    contentDescription = "Chat error",
                    tint = semantic.tightFit,
                    modifier = Modifier.padding(top = 2.dp).size(18.dp),
                )
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.tightFit,
                    modifier = Modifier.weight(1f),
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (isMissingKey && !isAirGapped) {
                    OutlinedButton(
                        onClick = onOpenProviders,
                        modifier = Modifier.testTag("chat_error_open_providers_button"),
                    ) {
                        Icon(Icons.Filled.Cloud, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Cloud Keys", style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (isModelMissing) {
                    OutlinedButton(
                        onClick = onOpenModels,
                        modifier = Modifier.testTag("chat_error_open_models_button"),
                    ) {
                        Text("Models", style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (canRetry) {
                    TextButton(
                        onClick = onRetry,
                        modifier = Modifier.testTag("chat_retry_button"),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Retry", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatEmptyState(
    activePersona: PersonaEntity?,
    activeModel: ModelEntity?,
    onPickPrompt: (String) -> Unit,
) {
    val suggestions = listOf(
        "Show a Kotlin coroutine Flow example",
        "Compare Q4_K_M vs Q8_0 in a markdown table",
        "Write the quadratic formula in LaTeX",
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(56.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Filled.Psychology,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Spacer(Modifier.size(14.dp))
        Text(
            text = activePersona?.name ?: "ForgePal Ready",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.size(6.dp))
        Text(
            text = "Active model: ${activeModel?.name ?: "Select in Models tab"} · Offline-first with opt-in ForgeGate governance.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.size(20.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            suggestions.forEach { sample ->
                OutlinedButton(
                    onClick = { onPickPrompt(sample) },
                    modifier = Modifier.testTag("chat_suggestion_chip"),
                ) {
                    Text(sample, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun ChatMessageBubble(
    message: ChatMessageEntity,
    onNotify: (String) -> Unit,
) {
    val context = LocalContext.current
    val isUser = message.role == MessageRole.USER
    val semantic = ForgePalTheme.semanticColors

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isUser) 16.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 16.dp,
            ),
            color = if (isUser) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
            border = if (isUser) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.widthIn(max = 620.dp),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (isUser) {
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                } else {
                    val decodedMeta = remember(message.toolCallJson) {
                        AssistantMessageMetadata.decodeReasoning(message.toolCallJson)
                    }
                    val fallbackParsed = remember(message.content, decodedMeta) {
                        if (decodedMeta == null &&
                            (message.content.contains("<think", ignoreCase = true) ||
                                message.content.contains("</think", ignoreCase = true))
                        ) {
                            ThinkStreamReducer.parseComplete(message.content)
                        } else {
                            null
                        }
                    }
                    val reasoningText = decodedMeta?.reasoning
                        ?: fallbackParsed?.reasoningText.orEmpty().trim()
                    val isUnclosed = decodedMeta?.isUnclosed ?: (fallbackParsed?.isUnclosedAtEnd == true)
                    val cleanVisible = remember(message.content, fallbackParsed) {
                        ThinkStreamReducer.stripRawThinkTags(
                            fallbackParsed?.visibleAnswer ?: message.content,
                        ).trim()
                    }
                    if (reasoningText.isNotEmpty()) {
                        ThinkingDrawer(
                            reasoningText = reasoningText,
                            isStreaming = false,
                            isThinkingActive = false,
                            isUnclosed = isUnclosed,
                            drawerKey = "msg_${message.id}",
                        )
                    }
                    if (cleanVisible.isNotEmpty()) {
                        Box(modifier = Modifier.testTag("message_answer_body_${message.id}")) {
                            StreamingMarkdownText(markdown = cleanVisible)
                        }
                    } else if (reasoningText.isNotEmpty()) {
                        Text(
                            text = "Reasoning ended before final answer — tap Thoughts to view.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (message.tokenCount > 0) {
                                Text(
                                    text = "${message.tokenCount} tok",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (message.costUsd > 0.0) {
                                Text(
                                    text = "$${String.format(Locale.US, "%.4f", message.costUsd)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = semantic.info,
                                )
                            }
                            if (message.governanceStatus != GovernanceStatus.BYPASSED) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = when (message.governanceStatus) {
                                        GovernanceStatus.DENIED -> semantic.incompatibleContainer
                                        GovernanceStatus.PENDING_APPROVAL -> semantic.tightFitContainer
                                        else -> semantic.optimalContainer
                                    },
                                ) {
                                    Text(
                                        text = message.governanceStatus.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = when (message.governanceStatus) {
                                            GovernanceStatus.DENIED -> semantic.incompatible
                                            GovernanceStatus.PENDING_APPROVAL -> semantic.tightFit
                                            else -> semantic.optimal
                                        },
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                        IconButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("Message", cleanVisible.ifBlank { reasoningText }))
                                onNotify("Copied message to clipboard.")
                            },
                            modifier = Modifier.testTag("copy_message_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = "Copy message",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamingAssistantBubble(
    content: String,
    reasoning: String = "",
    isThinkingActive: Boolean = false,
    isStreaming: Boolean,
    tokensPerSec: Float,
    drawerKey: String = "streaming",
) {
    val defensiveParsed = remember(content, reasoning, isStreaming) {
        if (reasoning.isEmpty() &&
            (content.contains("<think", ignoreCase = true) || content.contains("</think", ignoreCase = true))
        ) {
            val reduced = ThinkStreamReducer.reduce(ThinkStreamReducer.initialState(), content)
            if (isStreaming) reduced else ThinkStreamReducer.finalize(reduced)
        } else {
            null
        }
    }
    val effectiveReasoning = reasoning.ifEmpty { defensiveParsed?.reasoningText.orEmpty() }
    val effectiveThinkingActive = isThinkingActive ||
        (defensiveParsed?.phase == ThinkStreamPhase.THINKING && isStreaming)
    val effectiveVisible = ThinkStreamReducer.stripRawThinkTags(
        defensiveParsed?.visibleAnswer ?: content,
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 4.dp, bottomEnd = 16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
            modifier = Modifier.widthIn(max = 620.dp),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (effectiveReasoning.isNotEmpty() || effectiveThinkingActive) {
                    ThinkingDrawer(
                        reasoningText = effectiveReasoning,
                        isStreaming = isStreaming,
                        isThinkingActive = effectiveThinkingActive,
                        isUnclosed = defensiveParsed?.isUnclosedAtEnd == true,
                        drawerKey = drawerKey,
                    )
                }
                if (effectiveVisible.isNotEmpty()) {
                    Box(modifier = Modifier.testTag("streaming_answer_body")) {
                        StreamingMarkdownText(
                            markdown = effectiveVisible,
                            isStreaming = isStreaming,
                        )
                    }
                } else if (effectiveReasoning.isEmpty() && !effectiveThinkingActive) {
                    StreamingMarkdownText(
                        markdown = "Thinking…",
                        isStreaming = isStreaming,
                    )
                }
                if (tokensPerSec > 0f) {
                    Text(
                        text = "${String.format(Locale.US, "%.1f", tokensPerSec)} tok/s",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatComposerBar(
    draft: String,
    onDraftChange: (String) -> Unit,
    isStreaming: Boolean,
    cloudEscalate: Boolean,
    toolsEnabled: Boolean,
    isAirGapped: Boolean,
    hasCloudProfile: Boolean,
    onToggleCloudEscalate: (Boolean) -> Unit,
    onToggleTools: (Boolean) -> Unit,
    onSend: () -> Unit,
    onAbort: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 760.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = toolsEnabled,
                    onClick = { onToggleTools(!toolsEnabled) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Build,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = {
                        Text(
                            text = if (toolsEnabled) "Tools ON" else "Tools OFF",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                    modifier = Modifier.testTag("chat_tools_toggle_chip"),
                )
                FilterChip(
                    selected = cloudEscalate && !isAirGapped,
                    enabled = !isAirGapped,
                    onClick = { onToggleCloudEscalate(!cloudEscalate) },
                    leadingIcon = {
                        Icon(
                            imageVector = if (isAirGapped) Icons.Filled.Lock else Icons.Filled.Cloud,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = {
                        Text(
                            text = when {
                                isAirGapped -> "Air-Gapped"
                                cloudEscalate && !hasCloudProfile -> "Cloud Escalate (no key)"
                                cloudEscalate -> "Cloud Escalate ON"
                                else -> "Cloud Escalate"
                            },
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                    modifier = Modifier.testTag("chat_cloud_escalate_chip"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    placeholder = { Text("Ask ForgePal (supports code, tables, LaTeX)…") },
                    maxLines = 4,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f).testTag("chat_prompt_input"),
                )
                if (isStreaming) {
                    FilledIconButton(
                        onClick = onAbort,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = ForgePalTheme.semanticColors.incompatible,
                        ),
                        modifier = Modifier.testTag("chat_abort_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Stop,
                            contentDescription = "Stop generation",
                        )
                    }
                } else {
                    FilledIconButton(
                        onClick = onSend,
                        enabled = draft.isNotBlank(),
                        modifier = Modifier.testTag("chat_send_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send message",
                        )
                    }
                }
            }
        }
    }
}
