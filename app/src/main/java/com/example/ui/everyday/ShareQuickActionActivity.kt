package com.example.ui.everyday

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ForgePalApp
import com.example.MainActivity
import com.example.data.local.entity.QuickNoteEntity
import com.example.ui.theme.ForgePalTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Handles `ACTION_SEND` `text/plain` shares with one-tap offline actions:
 * Summarize, Plain-English Explain, Reply Draft, Roast This, and Save to Offline Notes.
 */
class ShareQuickActionActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sharedText = intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty().trim()
        val app = application as? ForgePalApp

        setContent {
            val scope = rememberCoroutineScope()
            ForgePalTheme(darkTheme = true) {
                ShareQuickActionContent(
                    sharedText = sharedText,
                    onPickPrompt = { prompt, preferredPersonaId ->
                        val launch = Intent(this, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                            putExtra(EXTRA_PREFILL_PROMPT, prompt)
                            if (!preferredPersonaId.isNullOrBlank()) {
                                putExtra(EXTRA_PREFERRED_PERSONA_ID, preferredPersonaId)
                            }
                        }
                        startActivity(launch)
                        finish()
                    },
                    onSaveOfflineNote = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                app?.container?.database?.personaKnowledgeDao()?.upsertQuickNote(
                                    QuickNoteEntity(
                                        noteId = "note_${UUID.randomUUID().toString().take(8)}",
                                        title = sharedText.lineSequence().firstOrNull().orEmpty().take(48).ifBlank { "Shared Snippet" },
                                        content = sharedText,
                                        sourceLabel = "Share Sheet",
                                    ),
                                )
                            }
                            finish()
                        }
                    },
                    onDismiss = { finish() },
                )
            }
        }
    }

    companion object {
        const val EXTRA_PREFILL_PROMPT = "forgepal_prefill_prompt"
        const val EXTRA_PREFERRED_PERSONA_ID = "forgepal_preferred_persona_id"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShareQuickActionContent(
    sharedText: String,
    onPickPrompt: (prompt: String, preferredPersonaId: String?) -> Unit,
    onSaveOfflineNote: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp)
            .testTag("share_quick_action_sheet"),
    ) {
        Column(
            modifier = Modifier
                .padding(18.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "ForgePal Quick Action",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = sharedText.ifBlank { "(Empty text snippet)" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AssistChip(
                    onClick = { onPickPrompt("Summarize this briefly in bullet points:\n\n$sharedText", null) },
                    label = { Text("Summarize") },
                    modifier = Modifier.testTag("share_chip_summarize"),
                )
                AssistChip(
                    onClick = { onPickPrompt("Explain this in plain English:\n\n$sharedText", "catalog-plain-english-translator") },
                    label = { Text("Plain-English Explain") },
                    modifier = Modifier.testTag("share_chip_explain"),
                )
                AssistChip(
                    onClick = { onPickPrompt("Draft two crisp reply options (Direct & Warm) to:\n\n$sharedText", "catalog-email-text-polisher") },
                    label = { Text("Reply Draft") },
                    modifier = Modifier.testTag("share_chip_reply"),
                )
                AssistChip(
                    onClick = { onPickPrompt("Roast this playfully and give one real takeaway:\n\n$sharedText", "catalog-brutally-honest-roast-coach") },
                    label = { Text("Roast This") },
                    modifier = Modifier.testTag("share_chip_roast"),
                )
                AssistChip(
                    onClick = onSaveOfflineNote,
                    label = { Text("Save to Offline Notes") },
                    modifier = Modifier.testTag("share_chip_save_note"),
                )
            }
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    }
}
