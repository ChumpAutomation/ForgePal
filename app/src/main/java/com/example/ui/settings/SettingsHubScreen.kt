package com.example.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.theme.ForgePalTheme

@Composable
fun SettingsHubScreen(
    activeProviderSummary: String,
    voiceApiSummary: String,
    governanceSummary: String,
    crashReportCount: Int,
    isDarkTheme: Boolean,
    isTheForgeEnabled: Boolean = false,
    theForgeSummary: String = "Dormant · Air-gapped",
    onToggleTheme: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenVoiceApi: () -> Unit,
    onOpenAudit: () -> Unit,
    onOpenTheForge: () -> Unit = {},
    onToggleTheForge: (Boolean) -> Unit = {},
    onOpenDiagnostics: () -> Unit,
    onOpenForgeFaq: () -> Unit = {},
    byoSandboxSummary: String = "Not configured · On-device only",
    onOpenByoSandbox: () -> Unit = {},
    isEverydayMode: Boolean = true,
    onToggleEverydayMode: (Boolean) -> Unit = {},
    onOpenToolBindings: () -> Unit = {},
) {
    val semantic = ForgePalTheme.semanticColors

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .testTag("settings_hub_list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    text = "RUNTIME & INTEGRATIONS",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }

            item {
                SettingsNavCard(
                    title = "Cloud Providers & BYOK",
                    subtitle = activeProviderSummary,
                    icon = Icons.Filled.Cloud,
                    accent = semantic.info,
                    accentContainer = semantic.infoContainer,
                    testTag = "settings_open_providers",
                    onClick = onOpenProviders,
                )
            }

            item {
                SettingsNavCard(
                    title = "Voice & Local API Server",
                    subtitle = voiceApiSummary,
                    icon = Icons.Filled.RecordVoiceOver,
                    accent = semantic.optimal,
                    accentContainer = semantic.optimalContainer,
                    testTag = "settings_open_voice_api",
                    onClick = onOpenVoiceApi,
                )
            }

            item {
                SettingsNavCard(
                    title = "Governance & Audit Chain",
                    subtitle = governanceSummary,
                    icon = Icons.Filled.VerifiedUser,
                    accent = MaterialTheme.colorScheme.tertiary,
                    accentContainer = MaterialTheme.colorScheme.tertiaryContainer,
                    testTag = "settings_open_audit",
                    onClick = onOpenAudit,
                )
            }

            item {
                Surface(
                    onClick = onOpenTheForge,
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(
                        1.dp,
                        if (isTheForgeEnabled) semantic.tightFit else MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_open_the_forge"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isTheForgeEnabled) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Filled.Build,
                                    contentDescription = "The Forge",
                                    tint = if (isTheForgeEnabled) {
                                        MaterialTheme.colorScheme.onTertiaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "The Forge (Hybrid Builder)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = theForgeSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = isTheForgeEnabled,
                            onCheckedChange = onToggleTheForge,
                            modifier = Modifier.testTag("settings_toggle_the_forge"),
                        )
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.size(4.dp))
                Text(
                    text = "APPEARANCE & DIAGNOSTICS",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }

            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onToggleTheme,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (isDarkTheme) Icons.Filled.DarkMode else Icons.Filled.LightMode,
                                    contentDescription = "Theme mode",
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Dark Theme",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (isDarkTheme) "Obsidian Forge dark surface" else "Anodized Titanium light surface",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = isDarkTheme,
                            onCheckedChange = { onToggleTheme() },
                            modifier = Modifier.testTag("settings_toggle_theme"),
                        )
                    }
                }
            }

            item {
                SettingsNavCard(
                    title = "Crash & Diagnostic Reports",
                    subtitle = if (crashReportCount > 0) {
                        "$crashReportCount saved report(s) · Live hardware & runtime logs"
                    } else {
                        "No crashes recorded · View live runtime diagnostics"
                    },
                    icon = Icons.Filled.BugReport,
                    accent = if (crashReportCount > 0) semantic.incompatible else MaterialTheme.colorScheme.onSurfaceVariant,
                    accentContainer = if (crashReportCount > 0) semantic.incompatibleContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    testTag = "settings_open_diagnostics",
                    onClick = onOpenDiagnostics,
                )
            }

            item {
                SettingsNavCard(
                    title = "BYO Remote Cloud Sandbox",
                    subtitle = byoSandboxSummary,
                    icon = Icons.Filled.Cloud,
                    accent = semantic.info,
                    accentContainer = semantic.infoContainer,
                    testTag = "settings_open_byo_sandbox",
                    onClick = onOpenByoSandbox,
                )
            }

            item {
                SettingsNavCard(
                    title = "Build-to-Deploy FAQ",
                    subtitle = "Toolchain setup, error loop, signing, sideload, Play & BYO guide",
                    icon = Icons.AutoMirrored.Filled.HelpOutline,
                    accent = MaterialTheme.colorScheme.primary,
                    accentContainer = MaterialTheme.colorScheme.primaryContainer,
                    testTag = "settings_open_forge_faq",
                    onClick = onOpenForgeFaq,
                )
            }

            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onToggleEverydayMode(!isEverydayMode) },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Everyday Mode",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (isEverydayMode) {
                                    "Zero-jargon starter layout · The Forge still one tap away"
                                } else {
                                    "Builder Pro layout active"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = isEverydayMode,
                            onCheckedChange = onToggleEverydayMode,
                            modifier = Modifier.testTag("settings_toggle_everyday_mode"),
                        )
                    }
                }
            }

            item {
                SettingsNavCard(
                    title = "External App & Tool Bindings",
                    subtitle = "Alarms, Calendar, SMS/Email drafts, Maps, Contacts, URI links & webhooks",
                    icon = Icons.Filled.Build,
                    accent = semantic.optimal,
                    accentContainer = semantic.optimalContainer,
                    testTag = "settings_open_tool_bindings",
                    onClick = onOpenToolBindings,
                )
            }
        }
    }
}

@Composable
private fun SettingsNavCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    accentContainer: Color,
    testTag: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = accentContainer,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "Open $title",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}
