package com.example.core.tools

import com.example.core.security.AndroidKeystoreCipher
import com.example.core.security.SecretCipher
import com.example.data.local.entity.PersonaToolBindingEntity
import com.example.data.local.entity.ToolBindingKind
import org.json.JSONObject
import java.net.URLEncoder

data class BuiltInToolSpec(
    val toolId: String,
    val displayName: String,
    val description: String,
    val defaultFields: List<String>,
    val requiresNetwork: Boolean = false,
    val runtimePermission: String? = null,
)

/**
 * Registry of built-in offline Android Intent tool bridges plus helpers for encrypting/decrypting
 * custom HTTP/webhook headers via [AndroidKeystoreCipher] and substituting URI template params.
 */
class ToolBindingRegistry(
    private val cipher: SecretCipher = AndroidKeystoreCipher(),
) {
    fun encryptHeadersMap(headers: Map<String, String>): String {
        if (headers.isEmpty()) return ""
        val obj = JSONObject()
        headers.forEach { (k, v) ->
            if (k.isNotBlank()) obj.put(k.trim(), v)
        }
        return cipher.encrypt(obj.toString())
    }

    fun decryptHeadersMap(encrypted: String): Map<String, String> {
        if (encrypted.isBlank()) return emptyMap()
        val raw = cipher.decrypt(encrypted) ?: return emptyMap()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val map = linkedMapOf<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = obj.optString(k)
        }
        return map
    }

    companion object {
        const val TOOL_ALARM_TIMER = "alarm_timer"
        const val TOOL_CALENDAR_EVENT = "calendar_event"
        const val TOOL_SMS_EMAIL_DRAFT = "sms_email_draft"
        const val TOOL_MAPS_SEARCH = "maps_search"
        const val TOOL_CONTACTS_LOOKUP = "contacts_lookup"
        const val TOOL_APP_LAUNCHER_URI = "app_launcher_uri"
        const val TOOL_QUICK_NOTES = "quick_notes"

        val BUILT_IN_TOOLS: List<BuiltInToolSpec> = listOf(
            BuiltInToolSpec(
                toolId = TOOL_ALARM_TIMER,
                displayName = "Alarms & Timers",
                description = "Create an alarm or countdown timer in your Clock app.",
                defaultFields = listOf("label", "hour", "minute", "seconds"),
            ),
            BuiltInToolSpec(
                toolId = TOOL_CALENDAR_EVENT,
                displayName = "Calendar Event",
                description = "Draft a calendar invite in your Calendar app.",
                defaultFields = listOf("title", "location", "description"),
            ),
            BuiltInToolSpec(
                toolId = TOOL_SMS_EMAIL_DRAFT,
                displayName = "SMS / Email Draft",
                description = "Prepare a text message or email draft without sending automatically.",
                defaultFields = listOf("channel", "recipient", "subject", "body"),
            ),
            BuiltInToolSpec(
                toolId = TOOL_MAPS_SEARCH,
                displayName = "Maps Search",
                description = "Open a place or directions search in your Maps app.",
                defaultFields = listOf("query"),
            ),
            BuiltInToolSpec(
                toolId = TOOL_CONTACTS_LOOKUP,
                displayName = "Contacts Lookup",
                description = "Look up a contact number or email (requests permission only when enabled).",
                defaultFields = listOf("name"),
                runtimePermission = android.Manifest.permission.READ_CONTACTS,
            ),
            BuiltInToolSpec(
                toolId = TOOL_APP_LAUNCHER_URI,
                displayName = "App Link / URI",
                description = "Open a deep-link or custom URI scheme with confirmation.",
                defaultFields = listOf("uri"),
            ),
            BuiltInToolSpec(
                toolId = TOOL_QUICK_NOTES,
                displayName = "Offline Quick Notes",
                description = "Save snippets locally on-device for instant offline recall.",
                defaultFields = listOf("title", "content"),
            ),
        )

        fun findBuiltIn(toolId: String): BuiltInToolSpec? =
            BUILT_IN_TOOLS.firstOrNull { it.toolId.equals(toolId.trim(), ignoreCase = true) }

        fun applyUriTemplate(template: String, args: Map<String, String>): String {
            var resolved = template.trim()
            args.forEach { (key, value) ->
                val encoded = URLEncoder.encode(value, "UTF-8")
                resolved = resolved.replace("{$key}", encoded, ignoreCase = true)
            }
            return resolved
        }

        fun buildToolsPromptHint(
            enabledToolIds: Set<String>,
            customBindings: List<PersonaToolBindingEntity>,
        ): String {
            val activeBuiltIns = BUILT_IN_TOOLS.filter { it.toolId in enabledToolIds }
            val activeCustom = customBindings.filter { it.enabled }
            if (activeBuiltIns.isEmpty() && activeCustom.isEmpty()) return ""
            return buildString {
                appendLine("Optional device tools you may propose (user will always confirm before anything runs):")
                activeBuiltIns.forEach { spec ->
                    appendLine("- ${spec.toolId}: ${spec.description} Fields: ${spec.defaultFields.joinToString(", ")}")
                }
                activeCustom.forEach { b ->
                    val kindLabel = if (b.kind == ToolBindingKind.HTTP_WEBHOOK) "webhook" else "link"
                    appendLine("- ${b.toolId} ($kindLabel): ${b.displayName}")
                }
                append("To propose one, emit <tool_call>{\"tool\":\"<id>\",\"args\":{...}}</tool_call>.")
            }.trim()
        }
    }
}
