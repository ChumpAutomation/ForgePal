package com.example.data.repository

import com.example.data.local.dao.PolicyRuleDao
import com.example.data.local.entity.PolicyActionMode
import com.example.data.local.entity.PolicyRuleEntity
import kotlinx.coroutines.flow.Flow

class PolicyRuleRepository(
    private val policyRuleDao: PolicyRuleDao,
) {
    val rules: Flow<List<PolicyRuleEntity>> = policyRuleDao.observeAllRules()

    suspend fun ensureDefaultRulesSeeded() {
        policyRuleDao.insertAllIgnore(DEFAULT_RULES)
    }

    suspend fun getRule(toolName: String): PolicyRuleEntity? =
        policyRuleDao.getRuleByToolName(toolName)

    suspend fun upsertRule(rule: PolicyRuleEntity) {
        policyRuleDao.upsertRule(rule.copy(maxCallsPerTurn = rule.maxCallsPerTurn.coerceIn(0, 50)))
    }

    companion object {
        val DEFAULT_RULES = listOf(
            PolicyRuleEntity(
                toolName = "calculator",
                displayName = "Calculator",
                description = "Pure arithmetic evaluation with zero filesystem or network access.",
                actionMode = PolicyActionMode.AUTO_ALLOW,
                allowedPatternsJson = "[]",
                maxCallsPerTurn = 10,
                requireSemanticJudge = false,
            ),
            PolicyRuleEntity(
                toolName = "web_search",
                displayName = "Web Search",
                description = "Queries public HTTPS instant-answer endpoints; requires allowlisted domain pattern.",
                actionMode = PolicyActionMode.ASK_HUMAN,
                allowedPatternsJson = """["^https://(api\\.)?duckduckgo\\.com/.*"]""",
                maxCallsPerTurn = 3,
                requireSemanticJudge = true,
            ),
            PolicyRuleEntity(
                toolName = "local_file_rw",
                displayName = "Local File R/W",
                description = "Sandboxed read/write strictly confined to app-private forgepal_workspace.",
                actionMode = PolicyActionMode.ASK_HUMAN,
                allowedPatternsJson = """["^[a-zA-Z0-9._/-]+\\.(txt|md|json|csv|kt|kts|java|py|js|ts|html|css|xml|yaml|yml|toml|ini|log|sql|sh)$"]""",
                maxCallsPerTurn = 8,
                requireSemanticJudge = false,
            ),
            PolicyRuleEntity(
                toolName = "http_webhook",
                displayName = "HTTP Webhook",
                description = "Outbound HTTPS webhook dispatch. Blocked by default until explicitly allowlisted.",
                actionMode = PolicyActionMode.BLOCK,
                allowedPatternsJson = "[]",
                maxCallsPerTurn = 1,
                requireSemanticJudge = true,
            ),
            PolicyRuleEntity(
                toolName = "device_clipboard",
                displayName = "Device Clipboard",
                description = "Reads or copies text on the Android system clipboard.",
                actionMode = PolicyActionMode.ASK_HUMAN,
                allowedPatternsJson = "[]",
                maxCallsPerTurn = 2,
                requireSemanticJudge = false,
            ),
        )
    }
}
