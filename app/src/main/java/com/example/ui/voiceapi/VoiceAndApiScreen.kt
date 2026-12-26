package com.example.ui.voiceapi

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.core.server.LocalServerConfig
import com.example.core.server.LocalServerState
import com.example.core.voice.VoiceSessionUiState
import com.example.core.voice.VoiceState
import com.example.ui.theme.ForgePalTheme
import kotlin.math.roundToInt

private enum class VoiceApiSection(val label: String) {
    VOICE("Hands-Free Voice"),
    LOCAL_API("Local API Server"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceAndApiScreen(
    voiceState: VoiceSessionUiState,
    serverConfig: LocalServerConfig,
    serverState: LocalServerState,
    onStartVoice: () -> Unit,
    onStopVoice: () -> Unit,
    onBargeIn: () -> Unit,
    onToggleBindLan: (Boolean) -> Unit,
    onUpdatePort: (Int) -> Unit,
    onToggleAuth: (Boolean) -> Unit,
    onRegenerateToken: () -> Unit,
    onToggleRouteToolsForgeGate: (Boolean) -> Unit,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onNotify: (String) -> Unit,
    onOpenModels: () -> Unit = {},
) {
    var section by rememberSaveable { mutableStateOf(VoiceApiSection.VOICE) }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VoiceApiSection.entries.forEach { target ->
                        FilterChip(
                            selected = section == target,
                            onClick = { section = target },
                            label = { Text(target.label) },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (target == VoiceApiSection.VOICE) {
                                        Icons.Filled.Mic
                                    } else {
                                        Icons.Filled.Lan
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            modifier = Modifier.testTag("voice_api_section_${target.name.lowercase()}"),
                        )
                    }
                }
            }

            if (section == VoiceApiSection.VOICE) {
                item {
                    VoicePipelineCard(
                        voiceState = voiceState,
                        onStartVoice = onStartVoice,
                        onStopVoice = onStopVoice,
                        onBargeIn = onBargeIn,
                    )
                }
                if (voiceState.voicePackMissing) {
                    item {
                        VoicePackMissingCard(
                            message = voiceState.missingVoicePackMessage
                                ?: "Offline whisper.cpp voice pack (.bin) is not installed yet. Add or download a voice pack to enable hands-free speech recognition.",
                            onOpenModels = onOpenModels,
                        )
                    }
                }
                item {
                    VoiceEnginesCard(voiceState = voiceState)
                }
                item {
                    VoiceTranscriptCard(voiceState = voiceState)
                }
            } else {
                item {
                    LocalApiStatusCard(
                        serverConfig = serverConfig,
                        serverState = serverState,
                        onStartServer = onStartServer,
                        onStopServer = onStopServer,
                    )
                }
                item {
                    LocalApiSettingsCard(
                        serverConfig = serverConfig,
                        serverState = serverState,
                        onToggleBindLan = onToggleBindLan,
                        onUpdatePort = onUpdatePort,
                        onToggleAuth = onToggleAuth,
                        onRegenerateToken = onRegenerateToken,
                        onToggleRouteToolsForgeGate = onToggleRouteToolsForgeGate,
                        onNotify = onNotify,
                    )
                }
                item {
                    CurlQuickStartCard(
                        serverConfig = serverConfig,
                        serverState = serverState,
                        onNotify = onNotify,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoicePipelineCard(
    voiceState: VoiceSessionUiState,
    onStartVoice: () -> Unit,
    onStopVoice: () -> Unit,
    onBargeIn: () -> Unit,
) {
    val semantic = ForgePalTheme.semanticColors
    val (badgeBg, badgeFg) = when (voiceState.state) {
        VoiceState.IDLE -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
        VoiceState.LISTENING -> semantic.optimalContainer to semantic.optimal
        VoiceState.TRANSCRIBING, VoiceState.THINKING -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        VoiceState.SPEAKING -> semantic.optimalContainer to semantic.optimal
        VoiceState.AWAITING_APPROVAL -> semantic.tightFitContainer to semantic.tightFit
    }

    val normalizedLevel = ((voiceState.liveRmsDb + 80.0) / 70.0).coerceIn(0.0, 1.0).toFloat()
    val floorNormalized = ((voiceState.noiseFloorDb + 80.0) / 70.0).coerceIn(0.0, 1.0).toFloat()

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "Full-Duplex Voice",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                Surface(shape = RoundedCornerShape(8.dp), color = badgeBg) {
                    Text(
                        text = voiceState.state.name.replace('_', ' '),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = badgeFg,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            Text(
                text = voiceState.statusNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (voiceState.state == VoiceState.AWAITING_APPROVAL) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = semantic.tightFitContainer,
                    border = BorderStroke(1.dp, semantic.tightFit.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.WarningAmber,
                            contentDescription = null,
                            tint = semantic.tightFit,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "ForgeGate announced this action aloud. Explicit UI or biometric sign-off is required.",
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.tightFit,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Energy VAD Level: ${voiceState.liveRmsDb.roundToInt()} dBFS",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Noise Floor: ${voiceState.noiseFloorDb.roundToInt()} dBFS",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LinearProgressIndicator(
                    progress = { normalizedLevel },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = if (voiceState.isActive) semantic.optimal else MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
                Text(
                    text = "Barge-in threshold tracks ~${(floorNormalized * 100).roundToInt()}% baseline · Interruptions: ${voiceState.bargeInCount}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (voiceState.isActive) {
                    Button(
                        onClick = onStopVoice,
                        colors = ButtonDefaults.buttonColors(containerColor = semantic.incompatible),
                        modifier = Modifier.testTag("voice_stop_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MicOff,
                            contentDescription = "Stop hands-free voice session",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Stop Hands-Free")
                    }
                    OutlinedButton(
                        onClick = onBargeIn,
                        modifier = Modifier.testTag("voice_barge_in_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Stop,
                            contentDescription = "Interrupt response and listen",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Interrupt / Barge-In")
                    }
                } else {
                    Button(
                        onClick = onStartVoice,
                        modifier = Modifier.testTag("voice_start_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Mic,
                            contentDescription = "Start hands-free voice session",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Start Hands-Free")
                    }
                }
            }
        }
    }
}

@Composable
private fun VoicePackMissingCard(
    message: String,
    onOpenModels: () -> Unit,
) {
    val semantic = ForgePalTheme.semanticColors
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = semantic.tightFitContainer),
        border = BorderStroke(1.dp, semantic.tightFit.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("voice_pack_missing_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.WarningAmber,
                    contentDescription = "Voice pack required",
                    tint = semantic.tightFit,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Offline Voice Pack Required",
                    style = MaterialTheme.typography.titleSmall,
                    color = semantic.tightFit,
                )
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            OutlinedButton(
                onClick = onOpenModels,
                modifier = Modifier.testTag("voice_open_models_button"),
            ) {
                Text("Open Model Manager")
            }
        }
    }
}

@Composable
private fun VoiceEnginesCard(voiceState: VoiceSessionUiState) {
    val semantic = ForgePalTheme.semanticColors
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("On-Device Speech Stack", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Mic,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Column {
                        Text("STT Engine", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(voiceState.sttEngineName.ifBlank { "whisper.cpp (JNI)" }, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Surface(
                    shape = RoundedCornerShape(7.dp),
                    color = if (voiceState.sttReady) semantic.optimalContainer else semantic.tightFitContainer,
                ) {
                    Text(
                        text = if (voiceState.sttReady) "MODEL READY" else "NEEDS .BIN",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (voiceState.sttReady) semantic.optimal else semantic.tightFit,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Filled.RecordVoiceOver,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Column {
                        Text("TTS Engine", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(voiceState.ttsEngineName.ifBlank { "Android On-Device TTS" }, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Surface(
                    shape = RoundedCornerShape(7.dp),
                    color = if (voiceState.ttsReady) semantic.optimalContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Text(
                        text = if (voiceState.ttsReady) "OFFLINE READY" else "INITIALIZING",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (voiceState.ttsReady) semantic.optimal else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun VoiceTranscriptCard(voiceState: VoiceSessionUiState) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Latest Turn", style = MaterialTheme.typography.titleSmall)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Transcript", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    text = voiceState.lastTranscript.ifBlank { "No speech transcribed yet." },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Assistant Reply", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    text = voiceState.lastResponse.ifBlank { "No spoken reply yet." },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalApiStatusCard(
    serverConfig: LocalServerConfig,
    serverState: LocalServerState,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
) {
    val semantic = ForgePalTheme.semanticColors
    val statusBg = if (serverState.isRunning) semantic.optimalContainer else MaterialTheme.colorScheme.surfaceContainerHighest
    val statusFg = if (serverState.isRunning) semantic.optimal else MaterialTheme.colorScheme.onSurfaceVariant

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (serverState.isRunning) semantic.optimal else MaterialTheme.colorScheme.outline),
                    )
                    Text("OpenAI-Compatible Server", style = MaterialTheme.typography.titleMedium)
                }
                Surface(shape = RoundedCornerShape(8.dp), color = statusBg) {
                    Text(
                        text = if (serverState.isRunning) "RUNNING" else "STOPPED",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = statusFg,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = serverState.boundUrl,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        text = "${serverState.lastRequestSummary} · Requests served: ${serverState.requestCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            serverState.errorMessage?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.incompatible,
                )
            }

            if (serverConfig.bindLan && !serverConfig.authEnabled) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = semantic.incompatibleContainer,
                    border = BorderStroke(1.dp, semantic.incompatible.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.WarningAmber,
                            contentDescription = null,
                            tint = semantic.incompatible,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "LAN exposure is enabled without bearer token auth. Anyone on your network can call the server.",
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.incompatible,
                        )
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (serverState.isRunning) {
                    Button(
                        onClick = onStopServer,
                        colors = ButtonDefaults.buttonColors(containerColor = semantic.incompatible),
                        modifier = Modifier.testTag("local_api_stop_button"),
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = "Stop local API server", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Stop Server")
                    }
                } else {
                    Button(
                        onClick = onStartServer,
                        modifier = Modifier.testTag("local_api_start_button"),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = "Start local API server", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Start Server")
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalApiSettingsCard(
    serverConfig: LocalServerConfig,
    serverState: LocalServerState,
    onToggleBindLan: (Boolean) -> Unit,
    onUpdatePort: (Int) -> Unit,
    onToggleAuth: (Boolean) -> Unit,
    onRegenerateToken: () -> Unit,
    onToggleRouteToolsForgeGate: (Boolean) -> Unit,
    onNotify: (String) -> Unit,
) {
    val context = LocalContext.current
    var portText by remember(serverConfig.port) { mutableStateOf(serverConfig.port.toString()) }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Binding & Security", style = MaterialTheme.typography.titleSmall)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Expose on LAN (0.0.0.0)", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = if (serverConfig.bindLan) {
                            "LAN IP: ${serverState.lanIp ?: "unavailable"} (restart server to apply)"
                        } else {
                            "Restricted to loopback 127.0.0.1 only"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = serverConfig.bindLan,
                    onCheckedChange = onToggleBindLan,
                    enabled = !serverState.isRunning,
                    modifier = Modifier.testTag("local_api_lan_switch"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = portText,
                    onValueChange = { raw -> portText = raw.filter { it.isDigit() }.take(5) },
                    label = { Text("Port (1024–65535)") },
                    singleLine = true,
                    enabled = !serverState.isRunning,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f).testTag("local_api_port_input"),
                )
                OutlinedButton(
                    onClick = {
                        val parsed = portText.toIntOrNull()
                        if (parsed != null && parsed in LocalServerConfig.MIN_PORT..LocalServerConfig.MAX_PORT) {
                            onUpdatePort(parsed)
                        } else {
                            onNotify("Port must be between 1024 and 65535.")
                        }
                    },
                    enabled = !serverState.isRunning,
                    modifier = Modifier.testTag("local_api_apply_port_button"),
                ) {
                    Text("Apply")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Column {
                        Text("Require Bearer Token", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = serverConfig.maskedToken,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Switch(
                    checked = serverConfig.authEnabled,
                    onCheckedChange = onToggleAuth,
                    modifier = Modifier.testTag("local_api_auth_switch"),
                )
            }

            if (serverConfig.authEnabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("ForgePal API Token", serverConfig.bearerToken))
                            onNotify("Copied local API bearer token.")
                        },
                        modifier = Modifier.testTag("local_api_copy_token_button"),
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = "Copy bearer token", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy Token")
                    }
                    OutlinedButton(
                        onClick = onRegenerateToken,
                        modifier = Modifier.testTag("local_api_regen_token_button"),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Regenerate bearer token", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Regenerate")
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Column {
                        Text("Route Tool Calls via ForgeGate", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "Applies policy rules, rate limits & audit logging to external API calls",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Switch(
                    checked = serverConfig.routeToolsThroughForgeGate,
                    onCheckedChange = onToggleRouteToolsForgeGate,
                    modifier = Modifier.testTag("local_api_forgegate_switch"),
                )
            }
        }
    }
}

@Composable
private fun CurlQuickStartCard(
    serverConfig: LocalServerConfig,
    serverState: LocalServerState,
    onNotify: (String) -> Unit,
) {
    val context = LocalContext.current
    val authHeader = if (serverConfig.authEnabled) " -H \"Authorization: Bearer <TOKEN>\"" else ""
    val snippet = "curl ${serverState.boundUrl}/v1/chat/completions" +
        " -H \"Content-Type: application/json\"" +
        authHeader +
        " -d '{\"model\":\"forgepal-local\",\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"Hello\"}]}'"

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Endpoints: /v1/models · /v1/chat/completions", style = MaterialTheme.typography.titleSmall)
                IconButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("curl snippet", snippet))
                        onNotify("Copied curl example.")
                    },
                    modifier = Modifier.testTag("local_api_copy_curl_button"),
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = "Copy curl example")
                }
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = snippet,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}
