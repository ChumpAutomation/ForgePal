package com.example.ui.everyday

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Http
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Message
import androidx.compose.material.icons.filled.NoteAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.tools.ToolActionPreview
import com.example.core.tools.ToolBindingRegistry
import com.example.data.local.entity.ToolBindingKind

/**
 * Single-tap confirmation card with editable preview fields.
 * External app intents and outbound HTTP webhooks never run silently.
 */
@Composable
fun ToolActionConfirmationCard(
    preview: ToolActionPreview,
    onConfirm: (editedFields: Map<String, String>) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val editable = remember(preview) {
        mutableStateMapOf<String, String>().apply {
            putAll(preview.editableFields)
        }
    }
    val icon = when {
        preview.kind == ToolBindingKind.HTTP_WEBHOOK -> Icons.Filled.Http
        preview.toolId == ToolBindingRegistry.TOOL_ALARM_TIMER -> Icons.Filled.Alarm
        preview.toolId == ToolBindingRegistry.TOOL_CALENDAR_EVENT -> Icons.Filled.CalendarMonth
        preview.toolId == ToolBindingRegistry.TOOL_SMS_EMAIL_DRAFT -> Icons.Filled.Message
        preview.toolId == ToolBindingRegistry.TOOL_MAPS_SEARCH -> Icons.Filled.LocationOn
        preview.toolId == ToolBindingRegistry.TOOL_CONTACTS_LOOKUP -> Icons.Filled.Contacts
        preview.toolId == ToolBindingRegistry.TOOL_QUICK_NOTES -> Icons.Filled.NoteAlt
        else -> Icons.Filled.Link
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("tool_action_confirmation_card"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = preview.targetAppLabel,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${preview.title} · ${preview.targetAppLabel}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = preview.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            editable.keys.toList().forEach { key ->
                OutlinedTextField(
                    value = editable[key].orEmpty(),
                    onValueChange = { editable[key] = it },
                    label = { Text(key.replaceFirstChar { it.uppercase() }) },
                    singleLine = key != "content" && key != "body" && key != "description",
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tool_confirm_field_$key"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag("tool_confirm_cancel"),
                ) {
                    Text("Cancel")
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { onConfirm(LinkedHashMap(editable)) },
                    modifier = Modifier.testTag("tool_confirm_open"),
                ) {
                    Text("Confirm & Open")
                }
            }
        }
    }
}
