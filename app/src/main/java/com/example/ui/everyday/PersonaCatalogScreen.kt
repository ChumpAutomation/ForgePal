package com.example.ui.everyday

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.tools.ToolBindingRegistry
import com.example.data.local.entity.PersonaEntity
import com.example.data.repository.PersonaCatalogRepository
import kotlin.math.roundToInt

val PERSONA_CATALOG_CATEGORIES = listOf(
    "All",
    "Everyday Helpers",
    "Work & Tech",
    "Creative & Wellness",
    "Unhinged & Comedy",
    "Roleplay & Chaos",
)

fun filterPersonasForCatalog(
    personas: List<PersonaEntity>,
    query: String,
    selectedCategory: String,
    showSpicy18Plus: Boolean,
): List<PersonaEntity> {
    val cleanQuery = query.trim().lowercase()
    return personas.filter { persona ->
        if (persona.isSpicy18Plus && !showSpicy18Plus) return@filter false
        if (selectedCategory != "All" && !persona.category.equals(selectedCategory, ignoreCase = true)) {
            return@filter false
        }
        if (cleanQuery.isNotEmpty()) {
            val hay = "${persona.name} ${persona.category} ${persona.systemPrompt}".lowercase()
            if (!hay.contains(cleanQuery)) return@filter false
        }
        true
    }
}

@Composable
fun PersonaCatalogControlsBar(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    selectedCategory: String,
    onSelectCategory: (String) -> Unit,
    showSpicy18Plus: Boolean,
    onToggleSpicy18Plus: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text("Search personas...", style = MaterialTheme.typography.bodySmall) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear search", modifier = Modifier.size(18.dp))
                        }
                    }
                } else {
                    null
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("persona_catalog_search"),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PERSONA_CATALOG_CATEGORIES.forEach { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { onSelectCategory(cat) },
                        label = { Text(cat, style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.testTag("persona_cat_${cat.lowercase().replace(Regex("[^a-z0-9]+"), "_")}"),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Spicy / Roast Humor (18+)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Switch(
                    checked = showSpicy18Plus,
                    onCheckedChange = onToggleSpicy18Plus,
                    modifier = Modifier.testTag("persona_spicy_18plus_toggle"),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersonaCatalogInlineExtras(
    persona: PersonaEntity,
    onClonePersona: (PersonaEntity) -> Unit,
    onOpenKnowledge: (PersonaEntity) -> Unit,
    onUpdateTone: (PersonaEntity, Float, Float, Float) -> Unit,
    onToggleBoundTool: (PersonaEntity, String, Boolean) -> Unit,
) {
    val boundSet = PersonaCatalogRepository.parseBoundToolIds(persona.boundToolsJson)
    val sarcasmPct = (persona.toneSarcasm.coerceIn(0f, 1f) * 100f).roundToInt()
    val lengthPct = (persona.toneVerbosity.coerceIn(0f, 1f) * 100f).roundToInt()
    val chaosPct = (persona.toneChaos.coerceIn(0f, 1f) * 100f).roundToInt()

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            OutlinedButton(
                onClick = { onOpenKnowledge(persona) },
                modifier = Modifier.testTag("persona_guides_button_${persona.id}"),
            ) {
                Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Guides & Lookups", style = MaterialTheme.typography.labelSmall)
            }
            OutlinedButton(
                onClick = { onClonePersona(persona) },
                modifier = Modifier.testTag("persona_clone_button_${persona.id}"),
            ) {
                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Clone", style = MaterialTheme.typography.labelSmall)
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Quick Tools",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ToolBindingRegistry.BUILT_IN_TOOLS.take(5).forEach { tool ->
                    val enabled = tool.toolId in boundSet
                    FilterChip(
                        selected = enabled,
                        onClick = { onToggleBoundTool(persona, tool.toolId, !enabled) },
                        label = { Text(tool.displayName, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "Default Tone",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ToneSliderRow(
                label = "Sarcasm",
                percent = sarcasmPct,
                value = persona.toneSarcasm.coerceIn(0f, 1f),
                onValueChange = { onUpdateTone(persona, it, persona.toneVerbosity, persona.toneChaos) },
            )
            ToneSliderRow(
                label = "Length",
                percent = lengthPct,
                value = persona.toneVerbosity.coerceIn(0f, 1f),
                onValueChange = { onUpdateTone(persona, persona.toneSarcasm, it, persona.toneChaos) },
            )
            ToneSliderRow(
                label = "Chaos",
                percent = chaosPct,
                value = persona.toneChaos.coerceIn(0f, 1f),
                onValueChange = { onUpdateTone(persona, persona.toneSarcasm, persona.toneVerbosity, it) },
            )
        }
    }
}

@Composable
private fun ToneSliderRow(
    label: String,
    percent: Int,
    value: Float,
    onValueChange: (Float) -> Unit,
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
            modifier = Modifier.widthIn(min = 56.dp),
        )
        Slider(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
        )
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Text(
                text = "$percent%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}
