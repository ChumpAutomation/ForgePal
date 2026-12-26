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
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.WarningAmber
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
import com.example.core.hardware.ModelCompatibility
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.ModelStatus
import com.example.ui.theme.ForgePalTheme
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelCatalogCard(
    item: ModelListItem,
    isVerifying: Boolean,
    onDownloadClick: (ModelEntity, ModelCompatibility) -> Unit,
    onPauseClick: (ModelEntity) -> Unit,
    onCancelClick: (ModelEntity) -> Unit,
    onVerifyClick: (ModelEntity) -> Unit,
    onDeleteFileClick: (ModelEntity) -> Unit,
    onRemoveCustomClick: (ModelEntity) -> Unit,
    modifier: Modifier = Modifier,
    onOpenLinkClick: (String) -> Unit = {},
) {
    val model = item.entity
    val semantic = ForgePalTheme.semanticColors

    val borderColor = when {
        model.status == ModelStatus.READY -> semantic.optimal.copy(alpha = 0.45f)
        model.status == ModelStatus.CORRUPT -> semantic.incompatible.copy(alpha = 0.55f)
        model.status == ModelStatus.DOWNLOADING -> MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
        model.status == ModelStatus.PAUSED -> semantic.tightFit.copy(alpha = 0.45f)
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("model_card_${model.id}"),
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
            // Header: Model name + Compatibility badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = model.name,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = model.fileName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onOpenLinkClick(model.repoUrl) },
                        modifier = Modifier.testTag("open_link_${model.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = "Open model source URL in browser",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    CompatibilityBadge(compatibility = item.compatibility)
                }
            }

            // Metadata tags: Best Use, Quant, Size, Estimated RAM, Tier, Custom
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(7.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        text = model.bestUseTag,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                MetaChip(label = model.quant)
                MetaChip(label = "${formatGb(model.fileSizeGb)} GB")
                MetaChip(label = "≈${formatGb(item.estimatedRamGb)} GB RAM")
                if (model.ramTier.isNotBlank()) {
                    MetaChip(label = "${model.ramTier} tier")
                }
                if (model.isCustom) {
                    Surface(
                        shape = RoundedCornerShape(7.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                    ) {
                        Text(
                            text = "CUSTOM",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            // Description
            Text(
                text = model.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )

            // Download Progress bar when active or paused
            AnimatedVisibility(visible = model.status == ModelStatus.DOWNLOADING || model.status == ModelStatus.PAUSED) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val pct = (model.progress * 100f).roundToInt().coerceIn(0, 100)
                    val isPaused = model.status == ModelStatus.PAUSED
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
                        progress = { model.progress.coerceIn(0f, 1f) },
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

            // Action row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                StatusIndicator(status = model.status, isVerifying = isVerifying)

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (model.isCustom && model.status == ModelStatus.NOT_DOWNLOADED) {
                        TextButton(
                            onClick = { onRemoveCustomClick(model) },
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                            modifier = Modifier.testTag("remove_custom_${model.id}"),
                        ) {
                            Text(text = stringResource(R.string.action_remove))
                        }
                    }

                    when (model.status) {
                        ModelStatus.NOT_DOWNLOADED -> {
                            if (item.compatibility == ModelCompatibility.INCOMPATIBLE) {
                                OutlinedButton(
                                    onClick = { onDownloadClick(model, item.compatibility) },
                                    border = BorderStroke(1.dp, semantic.incompatible.copy(alpha = 0.6f)),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = semantic.incompatible,
                                    ),
                                    modifier = Modifier.testTag("download_model_${model.id}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.WarningAmber,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(text = stringResource(R.string.action_download))
                                }
                            } else {
                                Button(
                                    onClick = { onDownloadClick(model, item.compatibility) },
                                    modifier = Modifier.testTag("download_model_${model.id}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(text = stringResource(R.string.action_download))
                                }
                            }
                        }

                        ModelStatus.DOWNLOADING -> {
                            IconButton(
                                onClick = { onPauseClick(model) },
                                modifier = Modifier.testTag("pause_model_${model.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Pause,
                                    contentDescription = stringResource(R.string.cd_pause_download),
                                    tint = semantic.tightFit,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            OutlinedButton(
                                onClick = { onCancelClick(model) },
                                modifier = Modifier.testTag("cancel_model_${model.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.cd_cancel_download),
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(text = stringResource(R.string.action_cancel))
                            }
                        }

                        ModelStatus.PAUSED -> {
                            IconButton(
                                onClick = { onCancelClick(model) },
                                modifier = Modifier.testTag("cancel_model_${model.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.cd_cancel_download),
                                    tint = semantic.incompatible,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Button(
                                onClick = { onDownloadClick(model, item.compatibility) },
                                modifier = Modifier.testTag("resume_model_${model.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = stringResource(R.string.cd_resume_download),
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(text = stringResource(R.string.action_resume))
                            }
                        }

                        ModelStatus.READY -> {
                            IconButton(
                                onClick = { onVerifyClick(model) },
                                enabled = !isVerifying,
                                modifier = Modifier.testTag("verify_model_${model.id}"),
                            ) {
                                if (isVerifying) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Filled.VerifiedUser,
                                        contentDescription = stringResource(R.string.action_verify),
                                        tint = semantic.optimal,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onDeleteFileClick(model) },
                                modifier = Modifier.testTag("delete_model_${model.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = stringResource(R.string.cd_delete_model),
                                    tint = semantic.incompatible,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }

                        ModelStatus.CORRUPT -> {
                            IconButton(
                                onClick = { onDeleteFileClick(model) },
                                modifier = Modifier.testTag("delete_model_${model.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = stringResource(R.string.cd_delete_model),
                                    tint = semantic.incompatible,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Button(
                                onClick = { onDownloadClick(model, item.compatibility) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = semantic.incompatible,
                                ),
                                modifier = Modifier.testTag("retry_model_${model.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = stringResource(R.string.cd_retry_download),
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(text = stringResource(R.string.action_retry))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CompatibilityBadge(compatibility: ModelCompatibility) {
    val semantic = ForgePalTheme.semanticColors
    val (bg, fg, label, icon) = when (compatibility) {
        ModelCompatibility.OPTIMAL -> BadgeStyle(
            bg = semantic.optimalContainer,
            fg = semantic.optimal,
            label = stringResource(R.string.badge_optimal),
            icon = Icons.Filled.CheckCircle,
        )

        ModelCompatibility.TIGHT_FIT -> BadgeStyle(
            bg = semantic.tightFitContainer,
            fg = semantic.tightFit,
            label = stringResource(R.string.badge_tight_fit),
            icon = Icons.Filled.WarningAmber,
        )

        ModelCompatibility.INCOMPATIBLE -> BadgeStyle(
            bg = semantic.incompatibleContainer,
            fg = semantic.incompatible,
            label = stringResource(R.string.badge_incompatible),
            icon = Icons.Filled.ErrorOutline,
        )
    }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bg,
        border = BorderStroke(1.dp, fg.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = fg,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = fg,
            )
        }
    }
}

private data class BadgeStyle(
    val bg: androidx.compose.ui.graphics.Color,
    val fg: androidx.compose.ui.graphics.Color,
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
)

@Composable
private fun MetaChip(label: String) {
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

@Composable
private fun StatusIndicator(
    status: ModelStatus,
    isVerifying: Boolean,
) {
    val semantic = ForgePalTheme.semanticColors
    val (dotColor, label) = when {
        isVerifying -> MaterialTheme.colorScheme.secondary to "Verifying SHA-256…"
        status == ModelStatus.READY -> semantic.optimal to stringResource(R.string.status_ready)
        status == ModelStatus.DOWNLOADING -> MaterialTheme.colorScheme.primary to stringResource(R.string.status_downloading)
        status == ModelStatus.PAUSED -> semantic.tightFit to stringResource(R.string.status_paused)
        status == ModelStatus.CORRUPT -> semantic.incompatible to stringResource(R.string.status_corrupt)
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
}
