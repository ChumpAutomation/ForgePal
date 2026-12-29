package com.example.ui.everyday

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.core.tools.ToolBindingRegistry
import com.example.data.local.entity.PersonaToolBindingEntity
import com.example.data.local.entity.ToolBindingKind
import com.example.ui.theme.ForgePalTheme
import java.util.UUID

@Composable
fun ToolBindingsScreen(
    customBindings: List<PersonaToolBindingEntity>,
    activePersonaId: String,
    isGlobalAirGapActive: Boolean,
    onAddCustomBinding: (PersonaToolBindingEntity, rawHeaderName: String, rawHeaderValue: String) -> Unit,
    onDeleteBinding: (PersonaToolBindingEntity) -> Unit,
    onNotify: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val semantic = ForgePalTheme.semanticColors
    var contactsGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var contactsEnabled by remember { mutableStateOf(contactsGranted) }
    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        contactsGranted = granted
        contactsEnabled = granted
        onNotify(if (granted) "Contacts tool enabled." else "Contacts permission denied — tool remains off.")
    }

    var displayName by remember { mutableStateOf("") }
    var toolId by remember { mutableStateOf("") }
    var uriOrUrl by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(ToolBindingKind.CUSTOM_URI) }
    var headerName by remember { mutableStateOf("") }
    var headerValue by remember { mutableStateOf("") }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 760.dp)
            .testTag("tool_bindings_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                text = "External App & Tool Bindings",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "All external intents and HTTP tools require single-tap confirmation before running.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        items(ToolBindingRegistry.BUILT_IN_TOOLS, key = { it.toolId }) { spec ->
            val isContacts = spec.toolId == ToolBindingRegistry.TOOL_CONTACTS_LOOKUP
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(spec.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(spec.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (isContacts) {
                        Switch(
                            checked = contactsEnabled && contactsGranted,
                            onCheckedChange = { wantsOn ->
                                if (wantsOn && !contactsGranted) {
                                    contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                                } else {
                                    contactsEnabled = wantsOn
                                }
                            },
                            modifier = Modifier.testTag("tool_binding_contacts_switch"),
                        )
                    } else {
                        Text(
                            text = "Offline Ready",
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.optimal,
                        )
                    }
                }
            }
        }

        item {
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
                    Text(
                        text = "Add Custom Deep-Link or Webhook",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = kind == ToolBindingKind.CUSTOM_URI,
                            onClick = { kind = ToolBindingKind.CUSTOM_URI },
                            label = { Text("URI Deep-Link") },
                        )
                        FilterChip(
                            selected = kind == ToolBindingKind.HTTP_WEBHOOK,
                            onClick = { kind = ToolBindingKind.HTTP_WEBHOOK },
                            label = { Text("HTTP Webhook") },
                        )
                    }
                    if (kind == ToolBindingKind.HTTP_WEBHOOK && isGlobalAirGapActive) {
                        Text(
                            text = "Air-Gap mode is active: saved webhooks remain blocked until Air-Gap is disabled.",
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.tightFit,
                        )
                    }
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { displayName = it },
                        label = { Text("Display Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = toolId,
                        onValueChange = { toolId = it },
                        label = { Text("Tool ID (e.g. add_task)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = uriOrUrl,
                        onValueChange = { uriOrUrl = it },
                        label = {
                            Text(
                                if (kind == ToolBindingKind.HTTP_WEBHOOK) "HTTPS URL" else "URI Template (myapp://task?title={title})",
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (kind == ToolBindingKind.HTTP_WEBHOOK) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = headerName,
                                onValueChange = { headerName = it },
                                label = { Text("Header (optional)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = headerValue,
                                onValueChange = { headerValue = it },
                                label = { Text("Encrypted Value") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Button(
                        onClick = {
                            val cleanName = displayName.trim()
                            val cleanId = toolId.trim().lowercase().replace(Regex("[^a-z0-9_]+"), "_")
                            val cleanTarget = uriOrUrl.trim()
                            if (cleanName.isEmpty() || cleanId.isEmpty() || cleanTarget.isEmpty()) {
                                onNotify("Fill in name, tool ID, and URI/URL.")
                                return@Button
                            }
                            onAddCustomBinding(
                                PersonaToolBindingEntity(
                                    bindingId = "bind_${UUID.randomUUID().toString().take(8)}",
                                    personaId = activePersonaId,
                                    toolId = cleanId,
                                    displayName = cleanName,
                                    kind = kind,
                                    uriOrUrlTemplate = cleanTarget,
                                    enabled = true,
                                ),
                                headerName.trim(),
                                headerValue.trim(),
                            )
                            displayName = ""
                            toolId = ""
                            uriOrUrl = ""
                            headerName = ""
                            headerValue = ""
                        },
                        modifier = Modifier.testTag("tool_binding_add_button"),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Text("Save Binding")
                    }
                }
            }
        }

        if (customBindings.isNotEmpty()) {
            items(customBindings, key = { it.bindingId }) { binding ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(binding.displayName, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${binding.toolId} · ${binding.kind} · ${binding.uriOrUrlTemplate}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { onDeleteBinding(binding) }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete binding", tint = semantic.incompatible)
                        }
                    }
                }
            }
        }
    }
}
