package com.example.ui.everyday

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.knowledge.CitationSource

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatCitationChips(
    citations: List<CitationSource>,
    isCheckingOutsideSources: Boolean = false,
    onCancelOutsideFetch: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var selectedCitation by remember { mutableStateOf<CitationSource?>(null) }

    if (citations.isEmpty() && !isCheckingOutsideSources) return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (isCheckingOutsideSources) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.testTag("checking_outside_sources_chip"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Checking outside sources...",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onCancelOutsideFetch,
                        modifier = Modifier.testTag("cancel_outside_sources_button"),
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Cancel lookup", modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(2.dp))
                        Text("Cancel", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        if (citations.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.testTag("chat_citation_chips_row"),
            ) {
                citations.forEachIndexed { idx, src ->
                    val label = if (src.isOutsideSource) {
                        "🌐 ${src.docName}"
                    } else if (src.pageNumber > 0) {
                        "📄 ${src.docName} · p. ${src.pageNumber}"
                    } else {
                        "📄 ${src.docName}"
                    }
                    AssistChip(
                        onClick = { selectedCitation = src },
                        label = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        modifier = Modifier.testTag("citation_chip_$idx"),
                    )
                }
            }
        }
    }

    selectedCitation?.let { src ->
        AlertDialog(
            onDismissRequest = { selectedCitation = null },
            modifier = Modifier.testTag("citation_preview_dialog"),
            icon = {
                Icon(
                    imageVector = if (src.isOutsideSource) Icons.Filled.Public else Icons.Filled.Description,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            title = {
                Text(
                    text = if (src.pageNumber > 0) "${src.docName} · Page ${src.pageNumber}" else src.docName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!src.url.isNullOrBlank()) {
                        Text(
                            text = src.url,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        text = src.excerpt,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedCitation = null }) {
                    Text("Close")
                }
            },
        )
    }
}
