package com.example.ui.modelmanager

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.hardware.DeviceHardwareProfile
import com.example.ui.theme.ForgePalTheme
import com.example.ui.theme.MonoMetricLarge
import com.example.ui.theme.MonoMetricMedium
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceTelemetryCard(
    profile: DeviceHardwareProfile?,
    optimalCount: Int,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = ForgePalTheme.semanticColors
    val containerBase = MaterialTheme.colorScheme.surfaceContainerLow
    val amberGlow = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    val cyanGlow = MaterialTheme.colorScheme.secondary.copy(alpha = 0.11f)

    val animatedUsedFraction by animateFloatAsState(
        targetValue = profile?.usedMemFraction ?: 0f,
        animationSpec = spring(stiffness = 220f),
        label = "ram_used_fraction",
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("device_telemetry_card"),
        shape = MaterialTheme.shapes.large,
        color = containerBase,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(amberGlow, Color.Transparent),
                            center = Offset(size.width * 0.92f, size.height * 0.08f),
                            radius = size.width * 0.62f,
                        ),
                    )
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(cyanGlow, Color.Transparent),
                            center = Offset(size.width * 0.08f, size.height * 0.95f),
                            radius = size.width * 0.55f,
                        ),
                    )
                }
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.secondaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Memory,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = profile?.socModel ?: "Profiling SoC…",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (profile != null) {
                                "${profile.socManufacturer} · ${profile.cpuCores} cores · ${profile.abi}"
                            } else {
                                "Reading /proc/cpuinfo & ActivityManager"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (profile != null) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                text = profile.ramTierLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.testTag("refresh_telemetry_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = stringResource(R.string.cd_refresh_telemetry),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            // RAM telemetry numeric readout + segmented bar
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = profile?.let { formatGb(it.availMemGb) } ?: "--",
                            style = MonoMetricLarge,
                            color = semantic.optimal,
                        )
                        Text(
                            text = "GB free",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 3.dp),
                        )
                    }
                    Text(
                        text = profile?.let {
                            "${formatGb(it.usedMemGb)} / ${formatGb(it.totalMemGb)} GB total"
                        } ?: "-- / -- GB",
                        style = MonoMetricMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(animatedUsedFraction.coerceIn(0.02f, 1f))
                            .height(10.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                Brush.horizontalGradient(
                                    colors = if (profile?.isLowMemory == true) {
                                        listOf(semantic.tightFit, semantic.incompatible)
                                    } else {
                                        listOf(MaterialTheme.colorScheme.secondary, MaterialTheme.colorScheme.primary)
                                    },
                                ),
                            ),
                    )
                }
            }

            // Hardware SIMD / Vulkan chips
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CapabilityPill(
                    icon = Icons.Filled.Speed,
                    label = "i8mm",
                    active = profile?.hasI8mm == true,
                )
                CapabilityPill(
                    icon = Icons.Filled.Bolt,
                    label = "dotprod",
                    active = profile?.hasDotProd == true,
                )
                CapabilityPill(
                    icon = Icons.Filled.Memory,
                    label = "Vulkan ${profile?.vulkan?.label ?: "--"}",
                    active = profile?.vulkan?.supported == true,
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = semantic.optimalContainer,
                ) {
                    Text(
                        text = "$optimalCount OPTIMAL",
                        style = MaterialTheme.typography.labelSmall,
                        color = semantic.optimal,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "Compatibility formula: ~(1.35 × fileSizeGb + 2.5 GB) OS/KV overhead",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CapabilityPill(
    icon: ImageVector,
    label: String,
    active: Boolean,
) {
    val semantic = ForgePalTheme.semanticColors
    val bgColor = if (active) semantic.infoContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    val contentColor = if (active) semantic.info else MaterialTheme.colorScheme.onSurfaceVariant

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bgColor,
        border = BorderStroke(
            width = 1.dp,
            color = if (active) semantic.info.copy(alpha = 0.35f) else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (active) semantic.optimal else MaterialTheme.colorScheme.outline),
            )
            Icon(
                imageVector = icon,
                contentDescription = stringResource(R.string.cd_hardware_badge),
                tint = contentColor,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = contentColor,
            )
        }
    }
}

@Composable
fun StorageManagementBar(
    profile: DeviceHardwareProfile?,
    readyCount: Int,
    downloadingCount: Int,
    onClearAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val usedGb = profile?.storage?.modelsUsedGb ?: 0f
    val freeGb = profile?.storage?.freeDiskGb ?: 0f
    val totalGb = profile?.storage?.totalDiskGb ?: 0f
    val usedFraction = if (totalGb > 0f) (usedGb / totalGb).coerceIn(0f, 1f) else 0f

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("storage_summary_card"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Storage,
                        contentDescription = stringResource(R.string.cd_storage_usage),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.section_storage_summary),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "${formatGb(usedGb)} GB models · ${formatGb(freeGb)} GB free",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                TextButton(
                    onClick = onClearAll,
                    enabled = readyCount > 0 || usedGb > 0.001f,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = ForgePalTheme.semanticColors.incompatible,
                    ),
                    modifier = Modifier.testTag("clear_storage_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteSweep,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(text = stringResource(R.string.action_clear_storage))
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            ) {
                if (usedFraction > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(usedFraction.coerceAtLeast(0.015f))
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "$readyCount ready offline" + if (downloadingCount > 0) " · $downloadingCount downloading" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "${formatGb(totalGb)} GB partition",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

fun formatGb(value: Float): String = String.format(Locale.US, "%.2f", value.coerceAtLeast(0f))
