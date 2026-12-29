package com.example.ui.personas

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.entity.GovernanceMode
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.PersonaEntity
import com.example.data.local.entity.PolicyActionMode
import com.example.data.local.entity.PolicyRuleEntity
import com.example.ui.everyday.PERSONA_CATALOG_CATEGORIES
import com.example.ui.everyday.PersonaCatalogControlsBar
import com.example.ui.everyday.PersonaCatalogInlineExtras
import com.example.ui.everyday.filterPersonasForCatalog
import com.example.ui.theme.ForgePalTheme
import com.example.ui.theme.JetBrainsMonoFontFamily
import java.util.Locale
import kotlin.math.roundToInt

private val CONTEXT_PRESETS = listOf(512, 1024, 2048, 4096, 8192, 16384, 32768)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersonasScreen(
    personas: List<PersonaEntity>,
    models: List<ModelEntity>,
    onDeletePersona: (PersonaEntity) -> Unit,
    modifier: Modifier = Modifier,
    policyRules: List<PolicyRuleEntity> = emptyList(),
    onEditPersona: (PersonaEntity) -> Unit = {},
    onUpdatePolicyRule: (PolicyRuleEntity) -> Unit = {},
    onExportJson: () -> Unit = {},
    onImportJsonFile: () -> Unit = {},
    onImportJsonText: (String) -> Unit = {},
    exportPreviewJson: String? = null,
    onClearExportPreview: () -> Unit = {},
    onClonePersona: (PersonaEntity) -> Unit = {},
    onOpenPersonaKnowledge: (PersonaEntity) -> Unit = {},
    onUpdatePersonaTone: (PersonaEntity, Float, Float, Float) -> Unit = { _, _, _, _ -> },
    onTogglePersonaTool: (PersonaEntity, String, Boolean) -> Unit = { _, _, _ -> },
    activePersonaId: String? = null,
    onUsePersona: (PersonaEntity) -> Unit = {},
) {
    val semantic = ForgePalTheme.semanticColors
    var showPasteImportDialog by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showForgeGateRules by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf("All") }
    var showSpicy18Plus by rememberSaveable { mutableStateOf(false) }
    val visiblePersonas = remember(personas, searchQuery, selectedCategory, showSpicy18Plus) {
        filterPersonasForCatalog(
            personas = personas,
            query = searchQuery,
            selectedCategory = selectedCategory,
            showSpicy18Plus = showSpicy18Plus,
        )
    }

    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .testTag("personas_list"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Personas",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ) {
                                Text(
                                    text = "${visiblePersonas.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Box {
                            IconButton(
                                onClick = { showOverflowMenu = true },
                                modifier = Modifier.testTag("personas_backup_menu_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.MoreVert,
                                    contentDescription = "Import or export personas",
                                )
                            }
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Export JSON") },
                                    leadingIcon = { Icon(Icons.Filled.Upload, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onExportJson()
                                    },
                                    modifier = Modifier.testTag("export_personas_json_button"),
                                )
                                DropdownMenuItem(
                                    text = { Text("Import File") },
                                    leadingIcon = { Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onImportJsonFile()
                                    },
                                    modifier = Modifier.testTag("import_personas_file_button"),
                                )
                                DropdownMenuItem(
                                    text = { Text("Paste JSON") },
                                    leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    onClick = {
                                        showOverflowMenu = false
                                        showPasteImportDialog = true
                                    },
                                    modifier = Modifier.testTag("import_personas_paste_button"),
                                )
                            }
                        }
                    }

                    PersonaCatalogControlsBar(
                        searchQuery = searchQuery,
                        onSearchQueryChange = { searchQuery = it },
                        selectedCategory = selectedCategory,
                        onSelectCategory = { selectedCategory = it },
                        showSpicy18Plus = showSpicy18Plus,
                        onToggleSpicy18Plus = { showSpicy18Plus = it },
                    )
                }
            }

            if (visiblePersonas.isEmpty()) {
                item(key = "empty_personas") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "No personas match your current search or filter.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }

            items(visiblePersonas, key = { it.id }) { persona ->
                val isActive = activePersonaId == persona.id
                var settingsExpanded by rememberSaveable(persona.id) { mutableStateOf(false) }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(
                        width = if (isActive) 1.5.dp else 1.dp,
                        color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("persona_card_${persona.id}"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        // Compact primary row: Name + subtle category/lock badge + Use/Active + Settings toggle
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = persona.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = persona.category,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (persona.isSpicy18Plus) {
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = semantic.tightFitContainer,
                                        ) {
                                            Text(
                                                text = "18+",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = semantic.tightFit,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                            )
                                        }
                                    }
                                    if (persona.isAirGapped) {
                                        Icon(
                                            imageVector = Icons.Filled.Lock,
                                            contentDescription = "Local-Only / Air-Gapped",
                                            tint = semantic.tightFit,
                                            modifier = Modifier.size(12.dp),
                                        )
                                    }
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                if (isActive) {
                                    FilledTonalButton(
                                        onClick = { onUsePersona(persona) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.testTag("use_persona_${persona.id}"),
                                    ) {
                                        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Active", style = MaterialTheme.typography.labelSmall)
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { onUsePersona(persona) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.testTag("use_persona_${persona.id}"),
                                    ) {
                                        Text("Use", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                IconButton(
                                    onClick = { settingsExpanded = !settingsExpanded },
                                    modifier = Modifier.testTag("persona_settings_toggle_${persona.id}"),
                                ) {
                                    Icon(
                                        imageVector = if (settingsExpanded) Icons.Filled.ExpandLess else Icons.Filled.Tune,
                                        contentDescription = if (settingsExpanded) "Hide persona settings" else "Show persona settings",
                                        tint = if (settingsExpanded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }

                        // Compact 2-line preview when collapsed; full settings tucked cleanly behind toggle
                        Text(
                            text = persona.systemPrompt,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = if (settingsExpanded) 6 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )

                        AnimatedVisibility(visible = settingsExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp)
                                    .testTag("persona_settings_panel_${persona.id}"),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val airGapTag = if (persona.isAirGapped) " · Air-Gapped" else ""
                                    Text(
                                        text = "${persona.preferredProvider.name} · Gov ${persona.governanceMode.name} · temp ${String.format(Locale.US, "%.1f", persona.temperature)} · ctx ${persona.contextLength}$airGapTag",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Row {
                                        IconButton(
                                            onClick = { onEditPersona(persona) },
                                            modifier = Modifier.testTag("edit_persona_${persona.id}"),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Edit,
                                                contentDescription = "Edit persona",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        IconButton(
                                            onClick = { onDeletePersona(persona) },
                                            modifier = Modifier.testTag("delete_persona_${persona.id}"),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.DeleteOutline,
                                                contentDescription = "Delete persona",
                                                tint = semantic.incompatible,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                                PersonaCatalogInlineExtras(
                                    persona = persona,
                                    onClonePersona = onClonePersona,
                                    onOpenKnowledge = onOpenPersonaKnowledge,
                                    onUpdateTone = onUpdatePersonaTone,
                                    onToggleBoundTool = onTogglePersonaTool,
                                )
                            }
                        }
                    }
                }
            }

            if (policyRules.isNotEmpty()) {
                item(key = "tools_header") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(role = Role.Button) { showForgeGateRules = !showForgeGateRules }
                            .testTag("personas_forgegate_toggle"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Shield,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "ForgeGate Tool Permissions (${policyRules.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            Icon(
                                imageVector = if (showForgeGateRules) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = if (showForgeGateRules) "Collapse tool permissions" else "Expand tool permissions",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (showForgeGateRules) {
                    items(policyRules, key = { "tool_${it.toolName}" }) { rule ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(rule.displayName, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = rule.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    PolicyActionMode.entries.forEach { mode ->
                                        FilterChip(
                                            selected = rule.actionMode == mode,
                                            onClick = { onUpdatePolicyRule(rule.copy(actionMode = mode)) },
                                            label = { Text(mode.name.replace('_', ' '), style = MaterialTheme.typography.labelSmall) },
                                            modifier = Modifier.testTag("persona_tool_${rule.toolName}_${mode.name.lowercase()}"),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showPasteImportDialog) {
        var jsonInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showPasteImportDialog = false },
            title = { Text("Import Personas JSON") },
            text = {
                OutlinedTextField(
                    value = jsonInput,
                    onValueChange = { jsonInput = it },
                    label = { Text("Paste exported JSON bundle") },
                    minLines = 5,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth().testTag("import_json_text_input"),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onImportJsonText(jsonInput)
                        showPasteImportDialog = false
                    },
                    enabled = jsonInput.isNotBlank(),
                    modifier = Modifier.testTag("confirm_import_json_button"),
                ) { Text("Import") }
            },
            dismissButton = {
                TextButton(onClick = { showPasteImportDialog = false }) { Text("Cancel") }
            },
        )
    }

    exportPreviewJson?.let { exported ->
        val context = LocalContext.current
        AlertDialog(
            onDismissRequest = onClearExportPreview,
            title = { Text("Portable Persona Bundle") },
            text = {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
                ) {
                    Text(
                        text = exported,
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("ForgePal Personas", exported))
                        onClearExportPreview()
                    },
                    modifier = Modifier.testTag("copy_exported_json_button"),
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy JSON")
                }
            },
            dismissButton = {
                TextButton(onClick = onClearExportPreview) { Text("Close") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddPersonaDialog(
    models: List<ModelEntity> = emptyList(),
    initialPersona: PersonaEntity? = null,
    onDismiss: () -> Unit,
    onSave: (String?, String, String, InferenceProvider, String?, Float, Int, GovernanceMode, Boolean) -> Unit,
) {
    var name by rememberSaveable(initialPersona?.id) { mutableStateOf(initialPersona?.name.orEmpty()) }
    var prompt by rememberSaveable(initialPersona?.id) { mutableStateOf(initialPersona?.systemPrompt.orEmpty()) }
    var provider by rememberSaveable(initialPersona?.id) { mutableStateOf(initialPersona?.preferredProvider ?: InferenceProvider.LOCAL) }
    var governance by rememberSaveable(initialPersona?.id) { mutableStateOf(initialPersona?.governanceMode ?: GovernanceMode.OFF) }
    var temperature by rememberSaveable(initialPersona?.id) { mutableFloatStateOf(initialPersona?.temperature ?: 0.5f) }
    var contextIndex by rememberSaveable(initialPersona?.id) {
        val currentCtx = initialPersona?.contextLength ?: 4096
        val idx = CONTEXT_PRESETS.indexOfFirst { it >= currentCtx }.takeIf { it >= 0 } ?: 3
        mutableIntStateOf(idx)
    }
    var isAirGapped by rememberSaveable(initialPersona?.id) { mutableStateOf(initialPersona?.isAirGapped ?: false) }
    var showAdvanced by rememberSaveable(initialPersona?.id) { mutableStateOf(false) }

    val selectedContext = CONTEXT_PRESETS.getOrElse(contextIndex) { 4096 }
    // Keep unused parameter reference explicit for API compatibility; personas are model-agnostic.
    val _unusedModels = models.size

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialPersona == null) "New Persona" else "Edit Persona") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Persona Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("persona_name_input"),
                )
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    label = { Text("System Prompt") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth().testTag("persona_prompt_input"),
                )
                Text(
                    text = "Works with whichever model you select in Chat — no model lock-in.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button) { showAdvanced = !showAdvanced }
                        .testTag("persona_dialog_advanced_toggle"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (showAdvanced) "Advanced Settings ▾" else "Advanced Settings ▸",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "temp ${String.format(Locale.US, "%.1f", temperature)} · ctx $selectedContext",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                AnimatedVisibility(visible = showAdvanced) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Preferred Provider", style = MaterialTheme.typography.labelSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            InferenceProvider.entries.forEach { item ->
                                FilterChip(
                                    selected = provider == item,
                                    onClick = { provider = item },
                                    enabled = !isAirGapped || item == InferenceProvider.LOCAL,
                                    label = { Text(item.name) },
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Local-Only / Air-Gapped", style = MaterialTheme.typography.labelLarge)
                                Text(
                                    "Blocks all cloud escalation",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = isAirGapped,
                                onCheckedChange = {
                                    isAirGapped = it
                                    if (it) provider = InferenceProvider.LOCAL
                                },
                                modifier = Modifier.testTag("persona_airgap_switch"),
                            )
                        }
                        Text("Governance Mode", style = MaterialTheme.typography.labelSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GovernanceMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = governance == mode,
                                    onClick = { governance = mode },
                                    label = { Text(mode.name) },
                                )
                            }
                        }
                        Column {
                            Text(
                                text = "Temperature: ${String.format(Locale.US, "%.1f", temperature)}",
                                style = MaterialTheme.typography.labelSmall,
                            )
                            Slider(
                                value = temperature,
                                onValueChange = { temperature = it },
                                valueRange = 0f..1.5f,
                            )
                        }
                        Column {
                            Text(
                                text = "Context Window: $selectedContext tokens",
                                style = MaterialTheme.typography.labelSmall,
                            )
                            Slider(
                                value = contextIndex.toFloat(),
                                onValueChange = { contextIndex = it.roundToInt().coerceIn(0, CONTEXT_PRESETS.lastIndex) },
                                valueRange = 0f..CONTEXT_PRESETS.lastIndex.toFloat(),
                                steps = CONTEXT_PRESETS.size - 2,
                                modifier = Modifier.testTag("persona_context_slider"),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        initialPersona?.id,
                        name,
                        prompt,
                        provider,
                        null,
                        temperature,
                        selectedContext,
                        governance,
                        isAirGapped,
                    )
                    onDismiss()
                },
                enabled = name.isNotBlank(),
                modifier = Modifier.testTag("save_persona_button"),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
