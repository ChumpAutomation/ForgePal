package com.example.ui.modelmanager

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.voice.VoicePackItem
import com.example.core.voice.VoicePackSpec
import com.example.core.voice.VoicePackDownloadStatus
import com.example.ui.theme.ForgePalTheme
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoicePackCatalogCard(
    item: VoicePackItem,
    isVerifying: Boolean,
    onDownloadClick: (VoicePackSpec) -> Unit,
    onPauseClick: (VoicePackSpec) -> Unit,
    onCancelClick: (VoicePackSpec) -> Unit,
    onVerifyClick: (VoicePackSpec) -> Unit,
    onDeleteClick: (VoicePackSpec) -> Unit,
    onSelectActiveClick: (VoicePackSpec) -> Unit,
    onOpenLinkClick: (VoicePackSpec) -> Unit,
    modifier: Modifier = Modifier,
) {
    val spec = item.spec
    val semantic = ForgePalTheme.semanticColors

    val borderColor = when {
        item.status == VoicePackDownloadStatus.READY && item.isActive -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
        item.status == VoicePackDownloadStatus.READY -> semantic.optimal.copy(alpha = 0.45f)
        item.status == VoicePackDownloadStatus.CORRUPT -> semantic.incompatible.copy(alpha = 0.55f)
        item.status == VoicePackDownloadStatus.DOWNLOADING -> MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
        item.status == VoicePackDownloadStatus.PAUSED -> semantic.tightFit.copy(alpha = 0.45f)
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("voice_pack_card_${spec.id}"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.Mic,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = spec.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = spec.fileName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onOpenLinkClick(spec) },
                        modifier = Modifier.testTag("open_voice_link_${spec.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = "Open voice pack download options",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (item.isActive) semantic.optimalContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(
                            1.dp,
                            if (item.isActive) semantic.optimal.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant,
                        ),
                    ) {
                        Text(
                            text = if (item.isActive) "ACTIVE" else "VOICE STT",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (item.isActive) semantic.optimal else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(7.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = spec.bestUseTag,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                VoiceMetaChip(label = spec.language)
                VoiceMetaChip(label = "${spec.fileSizeMb.roundToInt()} MB")
                VoiceMetaChip(label = "whisper.cpp .bin")
            }

            Text(
                text = spec.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )

            AnimatedVisibility(visible = item.status == VoicePackDownloadStatus.DOWNLOADING || item.status == VoicePackDownloadStatus.PAUSED) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val pct = (item.progress * 100f).roundToInt().coerceIn(0, 100)
                    val isPaused = item.status == VoicePackDownloadStatus.PAUSED
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(if (isPaused) R.string.status_paused else R.string.status_downloading),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isPaused) semantic.tightFit else MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "$pct%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { item.progress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = if (isPaused) semantic.tightFit else MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        strokeCap = StrokeCap.Round,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val (dotColor, label) = when {
                    isVerifying -> MaterialTheme.colorScheme.secondary to "Verifying SHA-256…"
                    item.status == VoicePackDownloadStatus.READY -> semantic.optimal to stringResource(R.string.status_ready)
                    item.status == VoicePackDownloadStatus.DOWNLOADING -> MaterialTheme.colorScheme.primary to stringResource(R.string.status_downloading)
                    item.status == VoicePackDownloadStatus.PAUSED -> semantic.tightFit to stringResource(R.string.status_paused)
                    item.status == VoicePackDownloadStatus.CORRUPT -> semantic.incompatible to stringResource(R.string.status_corrupt)
                    else -> MaterialTheme.colorScheme.outline to stringResource(R.string.status_not_downloaded)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    when (item.status) {
                        VoicePackDownloadStatus.NOT_DOWNLOADED -> {
                            Button(
                                onClick = { onDownloadClick(spec) },
                                modifier = Modifier.testTag("download_voice_pack_${spec.id}"),
                            ) {
                                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.action_download))
                            }
                        }

                        VoicePackDownloadStatus.DOWNLOADING -> {
                            IconButton(
                                onClick = { onPauseClick(spec) },
                                modifier = Modifier.testTag("pause_voice_pack_${spec.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Pause,
                                    contentDescription = "Pause voice pack download",
                                    tint = semantic.tightFit,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            OutlinedButton(
                                onClick = { onCancelClick(spec) },
                                modifier = Modifier.testTag("cancel_voice_pack_${spec.id}"),
                            ) {
                                Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.action_cancel))
                            }
                        }

                        VoicePackDownloadStatus.PAUSED -> {
                            IconButton(
                                onClick = { onCancelClick(spec) },
                                modifier = Modifier.testTag("cancel_voice_pack_${spec.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Cancel voice pack download",
                                    tint = semantic.incompatible,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Button(
                                onClick = { onDownloadClick(spec) },
                                modifier = Modifier.testTag("resume_voice_pack_${spec.id}"),
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.action_resume))
                            }
                        }

                        VoicePackDownloadStatus.READY -> {
                            if (!item.isActive) {
                                TextButton(
                                    onClick = { onSelectActiveClick(spec) },
                                    modifier = Modifier.testTag("activate_voice_pack_${spec.id}"),
                                ) {
                                    Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Use")
                                }
                            }
                            IconButton(
                                onClick = { onVerifyClick(spec) },
                                enabled = !isVerifying,
                                modifier = Modifier.testTag("verify_voice_pack_${spec.id}"),
                            ) {
                                if (isVerifying) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(
                                        imageVector = Icons.Filled.VerifiedUser,
                                        contentDescription = "Verify voice pack SHA-256",
                                        tint = semantic.optimal,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onDeleteClick(spec) },
                                modifier = Modifier.testTag("delete_voice_pack_${spec.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = "Delete voice pack file",
                                    tint = semantic.incompatible,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }

                        VoicePackDownloadStatus.CORRUPT -> {
                            IconButton(
                                onClick = { onDeleteClick(spec) },
                                modifier = Modifier.testTag("delete_voice_pack_${spec.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = "Delete corrupt voice pack",
                                    tint = semantic.incompatible,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Button(
                                onClick = { onDownloadClick(spec) },
                                colors = ButtonDefaults.buttonColors(containerColor = semantic.incompatible),
                                modifier = Modifier.testTag("retry_voice_pack_${spec.id}"),
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.action_retry))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceMetaChip(label: String) {
    Surface(
        shape = RoundedCornerShape(7.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
        )
    }
}
