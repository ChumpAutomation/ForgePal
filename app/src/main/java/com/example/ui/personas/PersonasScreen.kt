package com.example.ui.personas

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.entity.GovernanceMode
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.PersonaEntity
import com.example.data.local.entity.PolicyActionMode
import com.example.data.local.entity.PolicyRuleEntity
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
) {
    val modelsById = remember(models) { models.associateBy { it.id } }
    val semantic = ForgePalTheme.semanticColors
    var showPasteImportDialog by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("All") }
    var showSpicy18Plus by remember { mutableStateOf(false) }
    val visiblePersonas = remember(personas, searchQuery, selectedCategory, showSpicy18Plus) {
        com.example.ui.everyday.filterPersonasForCatalog(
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Personas & Tool Editor",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Portable Room-persisted routing profiles, PDF guides, and tool permissions (zero cloud accounts).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    com.example.ui.everyday.PersonaCatalogControlsBar(
                        searchQuery = searchQuery,
                        onSearchQueryChange = { searchQuery = it },
                        selectedCategory = selectedCategory,
                        onSelectCategory = { selectedCategory = it },
                        showSpicy18Plus = showSpicy18Plus,
                        onToggleSpicy18Plus = { showSpicy18Plus = it },
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onExportJson,
                            modifier = Modifier.testTag("export_personas_json_button"),
                        ) {
                            Icon(Icons.Filled.Upload, contentDescription = "Export personas JSON", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Export JSON")
                        }
                        OutlinedButton(
                            onClick = onImportJsonFile,
                            modifier = Modifier.testTag("import_personas_file_button"),
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = "Import personas JSON file", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Import File")
                        }
                        TextButton(
                            onClick = { showPasteImportDialog = true },
                            modifier = Modifier.testTag("import_personas_paste_button"),
                        ) {
                            Text("Paste JSON")
                        }
                    }
                }
            }

            items(visiblePersonas, key = { it.id }) { persona ->
                val linkedModel = persona.modelId?.let { modelsById[it] }
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("persona_card_${persona.id}"),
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
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = persona.name,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = linkedModel?.name ?: "No model bound",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Row {
                                IconButton(
                                    onClick = { onEditPersona(persona) },
                                    modifier = Modifier.testTag("edit_persona_${persona.id}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Edit,
                                        contentDescription = "Edit persona",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp),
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
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val isLocal = persona.preferredProvider == InferenceProvider.LOCAL
                            Surface(
                                shape = RoundedCornerShape(7.dp),
                                color = if (isLocal) semantic.optimalContainer else semantic.infoContainer,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = if (isLocal) Icons.Filled.PhoneAndroid else Icons.Filled.Cloud,
                                        contentDescription = null,
                                        tint = if (isLocal) semantic.optimal else semantic.info,
                                        modifier = Modifier.size(12.dp),
                                    )
                                    Text(
                                        text = persona.preferredProvider.name,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (isLocal) semantic.optimal else semantic.info,
                                    )
                                }
                            }

                            val govColor = when (persona.governanceMode) {
                                GovernanceMode.OFF -> MaterialTheme.colorScheme.onSurfaceVariant
                                GovernanceMode.STRICT -> MaterialTheme.colorScheme.tertiary
                                GovernanceMode.CUSTOM -> MaterialTheme.colorScheme.primary
                            }
                            val govBg = when (persona.governanceMode) {
                                GovernanceMode.OFF -> MaterialTheme.colorScheme.surfaceContainerHigh
                                GovernanceMode.STRICT -> MaterialTheme.colorScheme.tertiaryContainer
                                GovernanceMode.CUSTOM -> MaterialTheme.colorScheme.primaryContainer
                            }
                            Surface(shape = RoundedCornerShape(7.dp), color = govBg) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Shield,
                                        contentDescription = null,
                                        tint = govColor,
                                        modifier = Modifier.size(12.dp),
                                    )
                                    Text(
                                        text = "GOV: ${persona.governanceMode.name}",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = govColor,
                                    )
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(7.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ) {
                                Text(
                                    text = "temp ${String.format(Locale.US, "%.1f", persona.temperature)} · ctx ${persona.contextLength}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }

                            if (persona.isAirGapped) {
                                Surface(
                                    shape = RoundedCornerShape(7.dp),
                                    color = semantic.tightFitContainer,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Lock,
                                            contentDescription = null,
                                            tint = semantic.tightFit,
                                            modifier = Modifier.size(12.dp),
                                        )
                                        Text(
                                            text = "AIR-GAPPED",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = semantic.tightFit,
                                        )
                                    }
                                }
                            }
                        }

                        Text(
                            text = persona.systemPrompt,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        com.example.ui.everyday.PersonaCatalogInlineExtras(
                            persona = persona,
                            onClonePersona = onClonePersona,
                            onOpenKnowledge = onOpenPersonaKnowledge,
                            onUpdateTone = onUpdatePersonaTone,
                            onToggleBoundTool = onTogglePersonaTool,
                        )
                    }
                }
            }

            if (policyRules.isNotEmpty()) {
                item(key = "tools_header") {
                    Text(
                        text = "Tool Permissions (ForgeGate)",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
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
    models: List<ModelEntity>,
    initialPersona: PersonaEntity? = null,
    onDismiss: () -> Unit,
    onSave: (String?, String, String, InferenceProvider, String?, Float, Int, GovernanceMode, Boolean) -> Unit,
) {
    var name by remember(initialPersona) { mutableStateOf(initialPersona?.name.orEmpty()) }
    var prompt by remember(initialPersona) { mutableStateOf(initialPersona?.systemPrompt.orEmpty()) }
    var provider by remember(initialPersona) { mutableStateOf(initialPersona?.preferredProvider ?: InferenceProvider.LOCAL) }
    var governance by remember(initialPersona) { mutableStateOf(initialPersona?.governanceMode ?: GovernanceMode.STRICT) }
    var temperature by remember(initialPersona) { mutableFloatStateOf(initialPersona?.temperature ?: 0.4f) }
    var contextIndex by remember(initialPersona) {
        val currentCtx = initialPersona?.contextLength ?: 4096
        val idx = CONTEXT_PRESETS.indexOfFirst { it >= currentCtx }.takeIf { it >= 0 } ?: 3
        mutableIntStateOf(idx)
    }
    var isAirGapped by remember(initialPersona) { mutableStateOf(initialPersona?.isAirGapped ?: false) }
    var selectedModelId by remember(initialPersona, models) {
        mutableStateOf(initialPersona?.modelId ?: models.firstOrNull()?.id)
    }
    var modelDropdownOpen by remember { mutableStateOf(false) }

    val selectedModelName = models.firstOrNull { it.id == selectedModelId }?.name ?: "None selected"
    val selectedContext = CONTEXT_PRESETS.getOrElse(contextIndex) { 4096 }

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
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth().testTag("persona_prompt_input"),
                )
                Text("Default Local Model", style = MaterialTheme.typography.labelSmall)
                Box {
                    OutlinedButton(
                        onClick = { modelDropdownOpen = true },
                        modifier = Modifier.fillMaxWidth().testTag("persona_model_picker"),
                    ) {
                        Text(selectedModelName, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                    }
                    DropdownMenu(
                        expanded = modelDropdownOpen,
                        onDismissRequest = { modelDropdownOpen = false },
                    ) {
                        models.forEach { m ->
                            DropdownMenuItem(
                                text = { Text("${m.name} (${m.quant})") },
                                onClick = {
                                    selectedModelId = m.id
                                    modelDropdownOpen = false
                                },
                            )
                        }
                    }
                }
                Text("Provider", style = MaterialTheme.typography.labelSmall)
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
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        initialPersona?.id,
                        name,
                        prompt,
                        provider,
                        selectedModelId,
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
