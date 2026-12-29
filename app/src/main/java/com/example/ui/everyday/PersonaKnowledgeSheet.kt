package com.example.ui.everyday

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.local.entity.OutsideFetchMode
import com.example.data.local.entity.PersonaDocumentEntity
import com.example.data.local.entity.PersonaDocumentStatus
import com.example.data.local.entity.PersonaEntity
import com.example.ui.theme.ForgePalTheme

/**
 * Integrated "Guides & Lookups" panel for attaching PDFs, tracking indexing status,
 * deleting PDFs + FTS rows, and controlling opt-in outside web lookup with Air-Gap lock.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersonaKnowledgeSheet(
    persona: PersonaEntity,
    documents: List<PersonaDocumentEntity>,
    isGlobalAirGapActive: Boolean,
    onAddPdfs: () -> Unit,
    onDeleteDocument: (PersonaDocumentEntity) -> Unit,
    onUpdateOutsideFetch: (allow: Boolean, mode: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val semantic = ForgePalTheme.semanticColors
    val airGapLocked = isGlobalAirGapActive || persona.isAirGapped

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("persona_knowledge_sheet"),
        title = {
            Text("Guides & Lookups · ${persona.name}")
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Local PDF Guides (${documents.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Button(
                        onClick = onAddPdfs,
                        modifier = Modifier.testTag("knowledge_add_pdf_button"),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add PDF")
                    }
                }

                if (documents.isEmpty()) {
                    Text(
                        text = "No PDFs attached yet. Add manuals, notes, or study guides for offline cited answers.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    documents.forEach { doc ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("knowledge_doc_${doc.docId}"),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Description,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = doc.displayName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        val statusText = when (doc.status) {
                                            PersonaDocumentStatus.READY -> "${doc.pageCount} page(s) · ${doc.chunkCount} searchable chunks"
                                            PersonaDocumentStatus.INDEXING -> "Indexing on-device..."
                                            PersonaDocumentStatus.SCANNED_NO_TEXT -> "Scanned PDF — no selectable text found"
                                            else -> doc.errorMessage ?: "Indexing failed"
                                        }
                                        Text(
                                            text = statusText,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = when (doc.status) {
                                                PersonaDocumentStatus.READY -> semantic.optimal
                                                PersonaDocumentStatus.SCANNED_NO_TEXT, PersonaDocumentStatus.FAILED -> semantic.incompatible
                                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    }
                                    IconButton(
                                        onClick = { onDeleteDocument(doc) },
                                        modifier = Modifier.testTag("knowledge_delete_doc_${doc.docId}"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Delete,
                                            contentDescription = "Delete PDF",
                                            tint = semantic.incompatible,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                if (doc.status == PersonaDocumentStatus.INDEXING) {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                }

                // Opt-in outside web lookup
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Allow outside web lookup when answer isn't in PDFs",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Uses zero-API-key reference summaries only when enabled.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = !airGapLocked && persona.allowOutsideFetch,
                                enabled = !airGapLocked,
                                onCheckedChange = { allow ->
                                    onUpdateOutsideFetch(
                                        allow,
                                        if (allow) OutsideFetchMode.FALLBACK_WHEN_NOT_IN_PDF else OutsideFetchMode.OFF,
                                    )
                                },
                                modifier = Modifier.testTag("knowledge_outside_fetch_toggle"),
                            )
                        }

                        if (airGapLocked) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = semantic.tightFitContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("knowledge_airgap_lock_banner"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Lock,
                                        contentDescription = null,
                                        tint = semantic.tightFit,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "Locked by Air-Gap Mode — outside web lookup is blocked.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = semantic.tightFit,
                                    )
                                }
                            }
                        } else if (persona.allowOutsideFetch) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                FilterChip(
                                    selected = persona.outsideFetchMode == OutsideFetchMode.FALLBACK_WHEN_NOT_IN_PDF,
                                    onClick = { onUpdateOutsideFetch(true, OutsideFetchMode.FALLBACK_WHEN_NOT_IN_PDF) },
                                    label = { Text("PDF Fallback", style = MaterialTheme.typography.labelSmall) },
                                )
                                FilterChip(
                                    selected = persona.outsideFetchMode == OutsideFetchMode.ALWAYS_ALLOWED,
                                    onClick = { onUpdateOutsideFetch(true, OutsideFetchMode.ALWAYS_ALLOWED) },
                                    label = { Text("Always Allowed", style = MaterialTheme.typography.labelSmall) },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        },
    )
}
