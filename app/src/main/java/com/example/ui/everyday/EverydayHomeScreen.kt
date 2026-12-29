package com.example.ui.everyday

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.NoteAlt
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.entity.QuickNoteEntity

enum class AppExperienceMode(val label: String) {
    EVERYDAY("Everyday"),
    BUILDER_PRO("Builder Pro"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EverydayModeStrip(
    mode: AppExperienceMode,
    quickNotesCount: Int,
    onSwitchMode: (AppExperienceMode) -> Unit,
    onOpenTheForge: () -> Unit,
    onPickStarterPrompt: (String) -> Unit,
    showStarterChips: Boolean,
    recentNotes: List<QuickNoteEntity> = emptyList(),
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("everyday_mode_strip"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = mode == AppExperienceMode.EVERYDAY,
                        onClick = { onSwitchMode(AppExperienceMode.EVERYDAY) },
                        label = { Text("Everyday", style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.testTag("mode_chip_everyday"),
                    )
                    FilterChip(
                        selected = mode == AppExperienceMode.BUILDER_PRO,
                        onClick = { onSwitchMode(AppExperienceMode.BUILDER_PRO) },
                        label = { Text("Builder Pro", style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.testTag("mode_chip_builder_pro"),
                    )
                }
                TextButton(
                    onClick = onOpenTheForge,
                    modifier = Modifier.testTag("everyday_open_the_forge"),
                ) {
                    Icon(Icons.Filled.Build, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("The Forge", style = MaterialTheme.typography.labelSmall)
                }
            }

            if (mode == AppExperienceMode.EVERYDAY && showStarterChips) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    listOf(
                        "Explain this bill simply" to "Explain this medical bill in plain English and flag anything to question: ",
                        "Draft a polite reply" to "Give me two short reply options (Direct & Warm) for this message: ",
                        "Quick checklist" to "Make a short practical checklist for: ",
                        "Quiz me" to "Quiz me with 5 quick questions from my attached guide.",
                    ).forEach { (label, prompt) ->
                        AssistChip(
                            onClick = { onPickStarterPrompt(prompt) },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }
            }

            if (mode == AppExperienceMode.EVERYDAY && quickNotesCount > 0 && showStarterChips) {
                val latest = recentNotes.firstOrNull()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.NoteAlt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = if (latest != null) {
                            "$quickNotesCount offline note(s) · Latest: ${latest.title}"
                        } else {
                            "$quickNotesCount offline quick note(s) saved"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
