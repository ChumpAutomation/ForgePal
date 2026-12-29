package com.example.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.inference.PersonaToneTuning
import com.example.data.local.entity.PersonaEntity
import kotlin.math.roundToInt

@Composable
fun PersonaQuickTuneBar(
    persona: PersonaEntity,
    isStreaming: Boolean,
    onToneChange: (PersonaEntity, Float, Float, Float) -> Unit,
    onToneCommit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }

    val sarcasmPct = (persona.toneSarcasm.coerceIn(0f, 1f) * 100f).roundToInt()
    val lengthPct = (persona.toneVerbosity.coerceIn(0f, 1f) * 100f).roundToInt()
    val chaosPct = (persona.toneChaos.coerceIn(0f, 1f) * 100f).roundToInt()

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat_quick_tune_bar"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("chat_quick_tune_toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = "Quick-tune persona tone",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Sarcasm $sarcasmPct% · Length $lengthPct% · Chaos $chaosPct%",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = if (expanded) "▾" else "▸",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 760.dp)
                        .padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
                        .testTag("chat_quick_tune_panel"),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = persona.name,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (isStreaming) {
                                    "Applies next turn · model stays loaded"
                                } else {
                                    "Live tone override · no model reload"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = {
                                onToneChange(
                                    persona,
                                    PersonaToneTuning.DEFAULT_SARCASM,
                                    PersonaToneTuning.DEFAULT_VERBOSITY,
                                    PersonaToneTuning.DEFAULT_CHAOS,
                                )
                                onToneCommit(persona.id)
                            },
                            modifier = Modifier.testTag("chat_quick_tune_reset"),
                        ) {
                            Text("Reset", style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    QuickTuneSliderRow(
                        label = "Sarcasm",
                        percent = sarcasmPct,
                        value = persona.toneSarcasm.coerceIn(0f, 1f),
                        sliderTag = "quick_tune_sarcasm_slider",
                        valueTag = "quick_tune_sarcasm_value",
                        onValueChange = { next ->
                            onToneChange(persona, next, persona.toneVerbosity, persona.toneChaos)
                        },
                        onValueChangeFinished = { onToneCommit(persona.id) },
                    )
                    QuickTuneSliderRow(
                        label = "Length",
                        percent = lengthPct,
                        value = persona.toneVerbosity.coerceIn(0f, 1f),
                        sliderTag = "quick_tune_length_slider",
                        valueTag = "quick_tune_length_value",
                        onValueChange = { next ->
                            onToneChange(persona, persona.toneSarcasm, next, persona.toneChaos)
                        },
                        onValueChangeFinished = { onToneCommit(persona.id) },
                    )
                    QuickTuneSliderRow(
                        label = "Chaos",
                        percent = chaosPct,
                        value = persona.toneChaos.coerceIn(0f, 1f),
                        sliderTag = "quick_tune_chaos_slider",
                        valueTag = "quick_tune_chaos_value",
                        onValueChange = { next ->
                            onToneChange(persona, persona.toneSarcasm, persona.toneVerbosity, next)
                        },
                        onValueChangeFinished = { onToneCommit(persona.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickTuneSliderRow(
    label: String,
    percent: Int,
    value: Float,
    sliderTag: String,
    valueTag: String,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.widthIn(min = 58.dp),
        )
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            modifier = Modifier
                .weight(1f)
                .testTag(sliderTag),
        )
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Text(
                text = "$percent%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = 6.dp, vertical = 2.dp)
                    .testTag(valueTag),
            )
        }
    }
}
