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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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

val PERSONA_CATALOG_CATEGORIES = listOf(
    "All",
    "Everyday Helpers",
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

@OptIn(ExperimentalLayoutApi::class)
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
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text("Search helpers & comedy personas...") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("persona_catalog_search"),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Spicy / Roast Humor (18+)",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Show edgy comedy & roast personas (Play-safe boundaries enforced).",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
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
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            OutlinedButton(
                onClick = { onOpenKnowledge(persona) },
                modifier = Modifier.testTag("persona_guides_button_${persona.id}"),
            ) {
                Icon(Icons.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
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
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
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
        Text(
            text = "Tone: Sarcasm ${(persona.toneSarcasm * 100).toInt()}% · Length ${(persona.toneVerbosity * 100).toInt()}% · Chaos ${(persona.toneChaos * 100).toInt()}%",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Slider(
                value = persona.toneSarcasm,
                onValueChange = { onUpdateTone(persona, it, persona.toneVerbosity, persona.toneChaos) },
                modifier = Modifier.weight(1f),
            )
            Slider(
                value = persona.toneVerbosity,
                onValueChange = { onUpdateTone(persona, persona.toneSarcasm, it, persona.toneChaos) },
                modifier = Modifier.weight(1f),
            )
            Slider(
                value = persona.toneChaos,
                onValueChange = { onUpdateTone(persona, persona.toneSarcasm, persona.toneVerbosity, it) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}
