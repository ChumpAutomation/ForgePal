package com.example.core.tools

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.example.data.local.dao.PersonaKnowledgeDao
import com.example.data.local.entity.PersonaEntity
import com.example.data.local.entity.PersonaToolBindingEntity
import com.example.data.local.entity.QuickNoteEntity
import com.example.data.local.entity.ToolBindingKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

data class ToolActionPreview(
    val toolId: String,
    val title: String,
    val summary: String,
    val targetAppLabel: String,
    val editableFields: Map<String, String>,
    val requiresConfirmation: Boolean = true,
    val kind: String = ToolBindingKind.BUILTIN_INTENT,
    val bindingId: String? = null,
    val uriTemplate: String? = null,
)

sealed interface ToolBridgeExecutionResult {
    data class Success(val message: String, val launchedIntent: Intent? = null) : ToolBridgeExecutionResult
    data class Blocked(val reason: String) : ToolBridgeExecutionResult
    data class Error(val message: String) : ToolBridgeExecutionResult
}

/**
 * Builds single-tap confirmation previews and executes confirmed Android Intent bridges,
 * offline Quick Notes, runtime-gated Contacts lookups, and Air-Gap-checked HTTP webhooks.
 * Never executes external intents or outbound HTTP requests silently.
 */
class AndroidAppBridge(
    private val context: Context,
    private val knowledgeDao: PersonaKnowledgeDao? = null,
    private val registry: ToolBindingRegistry = ToolBindingRegistry(),
    private val httpClient: OkHttpClient = defaultHttpClient,
    private val allowInsecureHttpForTests: Boolean = false,
) {
    fun buildPreview(
        call: ParsedToolCall,
        customBindings: List<PersonaToolBindingEntity> = emptyList(),
    ): ToolActionPreview? {
        val builtIn = ToolBindingRegistry.findBuiltIn(call.toolId)
        if (builtIn != null) {
            val fields = linkedMapOf<String, String>()
            builtIn.defaultFields.forEach { key ->
                fields[key] = call.arguments[key].orEmpty()
            }
            call.arguments.forEach { (k, v) -> if (!fields.containsKey(k)) fields[k] = v }
            return ToolActionPreview(
                toolId = builtIn.toolId,
                title = builtIn.displayName,
                summary = builtIn.description,
                targetAppLabel = targetLabelForBuiltIn(builtIn.toolId, fields),
                editableFields = fields,
                requiresConfirmation = true,
                kind = ToolBindingKind.BUILTIN_INTENT,
            )
        }

        val custom = customBindings.firstOrNull {
            it.enabled && it.toolId.equals(call.toolId, ignoreCase = true)
        } ?: return null
        return ToolActionPreview(
            toolId = custom.toolId,
            title = custom.displayName,
            summary = if (custom.kind == ToolBindingKind.HTTP_WEBHOOK) {
                "Send request to ${custom.uriOrUrlTemplate}"
            } else {
                "Open link ${custom.uriOrUrlTemplate}"
            },
            targetAppLabel = if (custom.kind == ToolBindingKind.HTTP_WEBHOOK) "Webhook / HTTP" else "External App",
            editableFields = LinkedHashMap(call.arguments),
            requiresConfirmation = true,
            kind = custom.kind,
            bindingId = custom.bindingId,
            uriTemplate = custom.uriOrUrlTemplate,
        )
    }

    fun buildIntentForPreview(
        toolId: String,
        fields: Map<String, String>,
        uriTemplate: String? = null,
    ): Intent? {
        return when (toolId.lowercase()) {
            ToolBindingRegistry.TOOL_ALARM_TIMER -> {
                val seconds = fields["seconds"]?.toIntOrNull()
                if (seconds != null && seconds > 0) {
                    Intent(AlarmClock.ACTION_SET_TIMER).apply {
                        putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                        putExtra(AlarmClock.EXTRA_MESSAGE, fields["label"].orEmpty().ifBlank { "ForgePal Timer" })
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    }
                } else {
                    val hour = (fields["hour"]?.toIntOrNull() ?: 8).coerceIn(0, 23)
                    val minute = (fields["minute"]?.toIntOrNull() ?: 0).coerceIn(0, 59)
                    Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        putExtra(AlarmClock.EXTRA_HOUR, hour)
                        putExtra(AlarmClock.EXTRA_MINUTES, minute)
                        putExtra(AlarmClock.EXTRA_MESSAGE, fields["label"].orEmpty().ifBlank { "ForgePal Alarm" })
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    }
                }
            }
            ToolBindingRegistry.TOOL_CALENDAR_EVENT -> {
                Intent(Intent.ACTION_INSERT).apply {
                    data = CalendarContract.Events.CONTENT_URI
                    putExtra(CalendarContract.Events.TITLE, fields["title"].orEmpty().ifBlank { "New Event" })
                    fields["location"]?.takeIf { it.isNotBlank() }?.let {
                        putExtra(CalendarContract.Events.EVENT_LOCATION, it)
                    }
                    fields["description"]?.takeIf { it.isNotBlank() }?.let {
                        putExtra(CalendarContract.Events.DESCRIPTION, it)
                    }
                }
            }
            ToolBindingRegistry.TOOL_SMS_EMAIL_DRAFT -> {
                val channel = fields["channel"].orEmpty().lowercase()
                val recipient = fields["recipient"].orEmpty().trim()
                val body = fields["body"].orEmpty()
                val subject = fields["subject"].orEmpty()
                if (channel == "email" || recipient.contains("@") || subject.isNotBlank()) {
                    Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(recipient)}")).apply {
                        if (subject.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
                        if (body.isNotBlank()) putExtra(Intent.EXTRA_TEXT, body)
                    }
                } else {
                    Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(recipient)}")).apply {
                        if (body.isNotBlank()) putExtra("sms_body", body)
                    }
                }
            }
            ToolBindingRegistry.TOOL_MAPS_SEARCH -> {
                val query = fields["query"].orEmpty().trim()
                Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(query)}"))
            }
            ToolBindingRegistry.TOOL_APP_LAUNCHER_URI -> {
                val rawUri = fields["uri"].orEmpty().trim()
                if (rawUri.isEmpty()) return null
                Intent(Intent.ACTION_VIEW, Uri.parse(rawUri))
            }
            else -> {
                if (!uriTemplate.isNullOrBlank()) {
                    val resolved = ToolBindingRegistry.applyUriTemplate(uriTemplate, fields)
                    Intent(Intent.ACTION_VIEW, Uri.parse(resolved))
                } else {
                    null
                }
            }
        }
    }

    suspend fun executeConfirmedAction(
        preview: ToolActionPreview,
        editedFields: Map<String, String>,
        persona: PersonaEntity,
        isGlobalAirGapActive: Boolean,
        customBinding: PersonaToolBindingEntity? = null,
        launchIntent: Boolean = true,
    ): ToolBridgeExecutionResult = withContext(Dispatchers.IO) {
        if (preview.kind == ToolBindingKind.HTTP_WEBHOOK) {
            if (isGlobalAirGapActive || persona.isAirGapped) {
                return@withContext ToolBridgeExecutionResult.Blocked(
                    "Outbound HTTP tool blocked while Air-Gap mode is active.",
                )
            }
            val url = customBinding?.uriOrUrlTemplate ?: preview.uriTemplate.orEmpty()
            return@withContext executeWebhook(url, editedFields, customBinding?.encryptedHeadersJson.orEmpty())
        }

        if (preview.toolId == ToolBindingRegistry.TOOL_QUICK_NOTES) {
            val dao = knowledgeDao
                ?: return@withContext ToolBridgeExecutionResult.Error("Quick Notes storage unavailable.")
            val title = editedFields["title"].orEmpty().trim().ifEmpty { "Quick Note" }
            val content = editedFields["content"].orEmpty().trim()
            if (content.isEmpty()) {
                return@withContext ToolBridgeExecutionResult.Error("Note content cannot be empty.")
            }
            dao.upsertQuickNote(
                QuickNoteEntity(
                    noteId = "note_${UUID.randomUUID().toString().take(8)}",
                    title = title,
                    content = content,
                    sourceLabel = persona.name,
                ),
            )
            return@withContext ToolBridgeExecutionResult.Success("Saved '$title' to Offline Quick Notes.")
        }

        if (preview.toolId == ToolBindingRegistry.TOOL_CONTACTS_LOOKUP) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                return@withContext ToolBridgeExecutionResult.Blocked(
                    "Contacts permission is not granted. Enable it in Tool Bindings to look up contacts.",
                )
            }
            return@withContext lookupContact(editedFields["name"].orEmpty())
        }

        val intent = buildIntentForPreview(preview.toolId, editedFields, preview.uriTemplate)
            ?: return@withContext ToolBridgeExecutionResult.Error("Could not build action for '${preview.title}'.")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        if (!launchIntent) {
            return@withContext ToolBridgeExecutionResult.Success("Prepared ${preview.title}.", launchedIntent = intent)
        }

        val launched = runCatching {
            context.startActivity(intent)
        }
        launched.fold(
            onSuccess = {
                ToolBridgeExecutionResult.Success("Opened ${preview.targetAppLabel}.", launchedIntent = intent)
            },
            onFailure = { err ->
                ToolBridgeExecutionResult.Error(err.message ?: "No installed app can handle ${preview.targetAppLabel}.")
            },
        )
    }

    private fun executeWebhook(
        url: String,
        fields: Map<String, String>,
        encryptedHeadersJson: String,
    ): ToolBridgeExecutionResult {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("https://", ignoreCase = true) &&
            !(allowInsecureHttpForTests && cleanUrl.startsWith("http://127.0.0.1"))
        ) {
            return ToolBridgeExecutionResult.Blocked("HTTP webhook URL must use HTTPS.")
        }
        val headers = registry.decryptHeadersMap(encryptedHeadersJson)
        val payload = JSONObject().apply {
            fields.forEach { (k, v) -> put(k, v) }
        }.toString()
        val req = Request.Builder()
            .url(cleanUrl)
            .apply {
                headers.forEach { (k, v) -> header(k, v) }
            }
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { res ->
                if (res.isSuccessful) {
                    ToolBridgeExecutionResult.Success("Webhook succeeded (HTTP ${res.code}).")
                } else {
                    ToolBridgeExecutionResult.Error("Webhook returned HTTP ${res.code}.")
                }
            }
        }.getOrElse { err ->
            ToolBridgeExecutionResult.Error(err.message ?: "Webhook request failed.")
        }
    }

    private fun lookupContact(nameQuery: String): ToolBridgeExecutionResult {
        val clean = nameQuery.trim()
        if (clean.isEmpty()) {
            return ToolBridgeExecutionResult.Error("Enter a contact name to search.")
        }
        return runCatching {
            val matches = mutableListOf<String>()
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
            )
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$clean%"),
                null,
            )?.use { cursor ->
                while (cursor.moveToNext() && matches.size < 5) {
                    val name = cursor.getString(0).orEmpty()
                    val phone = cursor.getString(1).orEmpty()
                    if (name.isNotBlank()) matches += "$name: $phone"
                }
            }
            if (matches.isEmpty()) {
                ToolBridgeExecutionResult.Success("No contacts found matching '$clean'.")
            } else {
                ToolBridgeExecutionResult.Success(matches.joinToString("\n"))
            }
        }.getOrElse { err ->
            ToolBridgeExecutionResult.Error(err.message ?: "Contact lookup failed.")
        }
    }

    private fun targetLabelForBuiltIn(toolId: String, fields: Map<String, String>): String = when (toolId) {
        ToolBindingRegistry.TOOL_ALARM_TIMER -> "Clock"
        ToolBindingRegistry.TOOL_CALENDAR_EVENT -> "Calendar"
        ToolBindingRegistry.TOOL_SMS_EMAIL_DRAFT -> if (fields["channel"] == "email") "Email App" else "Messages"
        ToolBindingRegistry.TOOL_MAPS_SEARCH -> "Maps"
        ToolBindingRegistry.TOOL_CONTACTS_LOOKUP -> "Contacts"
        ToolBindingRegistry.TOOL_APP_LAUNCHER_URI -> "App Link"
        ToolBindingRegistry.TOOL_QUICK_NOTES -> "Offline Quick Notes"
        else -> "Device App"
    }

    companion object {
        private val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10L, TimeUnit.SECONDS)
                .readTimeout(15L, TimeUnit.SECONDS)
                .build()
        }
    }
}
