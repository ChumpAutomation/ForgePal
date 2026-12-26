package com.example.ui.audit

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.GppBad
import androidx.compose.material.icons.filled.GppGood
import androidx.compose.material.icons.filled.Policy
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.governance.ForgeGateConfig
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.PolicyActionMode
import com.example.data.local.entity.PolicyDecision
import com.example.data.local.entity.PolicyRuleEntity
import com.example.data.repository.AuditLogRepository
import com.example.ui.theme.ForgePalTheme
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class GovernanceSection {
    LEDGER,
    POLICIES,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GovernanceAuditScreen(
    logs: List<AuditLogEntity>,
    policyRules: List<PolicyRuleEntity>,
    gateConfig: ForgeGateConfig,
    report: AuditLogRepository.ChainVerificationReport?,
    isVerifying: Boolean,
    onVerifyChain: () -> Unit,
    onUpdatePolicyRule: (PolicyRuleEntity) -> Unit,
    onToggleSemanticJudge: (Boolean) -> Unit,
    onSelectJudgeProvider: (InferenceProvider) -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = ForgePalTheme.semanticColors
    val dateFormatter = remember { SimpleDateFormat("MMM d, HH:mm:ss", Locale.US) }
    var activeSection by rememberSaveable { mutableStateOf(GovernanceSection.LEDGER) }

    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .testTag("audit_log_list"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "section_toggle") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = activeSection == GovernanceSection.LEDGER,
                        onClick = { activeSection = GovernanceSection.LEDGER },
                        leadingIcon = {
                            Icon(Icons.AutoMirrored.Outlined.ReceiptLong, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        label = { Text("Audit Ledger (${logs.size})") },
                        modifier = Modifier.testTag("governance_tab_ledger"),
                    )
                    FilterChip(
                        selected = activeSection == GovernanceSection.POLICIES,
                        onClick = { activeSection = GovernanceSection.POLICIES },
                        leadingIcon = {
                            Icon(Icons.Filled.Policy, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        label = { Text("Policy Rules (${policyRules.size})") },
                        modifier = Modifier.testTag("governance_tab_policies"),
                    )
                }
            }

            if (activeSection == GovernanceSection.LEDGER) {
                item(key = "integrity_card") {
                    val isValid = report?.isValid ?: true
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            1.dp,
                            if (isValid) semantic.optimal.copy(alpha = 0.45f) else semantic.incompatible.copy(alpha = 0.6f),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("audit_integrity_card"),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = if (isValid) Icons.Filled.GppGood else Icons.Filled.GppBad,
                                    contentDescription = null,
                                    tint = if (isValid) semantic.optimal else semantic.incompatible,
                                    modifier = Modifier.size(28.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (isValid) "Hash Chain Verified" else "Integrity Alert — Tampering Detected",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "${report?.totalEntries ?: logs.size} SHA-256 linked audit record(s)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "HEAD: ${(report?.headHash ?: "genesis").take(36)}…",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            Button(
                                onClick = onVerifyChain,
                                enabled = !isVerifying,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("verify_chain_button"),
                            ) {
                                if (isVerifying) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Filled.VerifiedUser,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Text("Verify Chain Integrity")
                            }
                        }
                    }
                }

                if (logs.isEmpty()) {
                    item(key = "empty_ledger") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 36.dp, horizontal = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ReceiptLong,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(36.dp),
                            )
                            Text(
                                text = "No audit events recorded yet",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Every intercepted tool call, policy evaluation, human approval/denial, and model management action is SHA-256 linked here.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    items(logs, key = { it.id }) { entry ->
                        val (badgeBg, badgeFg) = when (entry.policyDecision) {
                            PolicyDecision.ALLOW -> semantic.optimalContainer to semantic.optimal
                            PolicyDecision.REQUIRE_APPROVAL -> semantic.tightFitContainer to semantic.tightFit
                            PolicyDecision.BLOCK -> semantic.incompatibleContainer to semantic.incompatible
                        }
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = entry.toolName,
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (entry.userApproved != null) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = if (entry.userApproved) semantic.infoContainer else semantic.incompatibleContainer,
                                            ) {
                                                Text(
                                                    text = if (entry.userApproved) "APPROVED" else "DENIED",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (entry.userApproved) semantic.info else semantic.incompatible,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                                )
                                            }
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = badgeBg,
                                        ) {
                                            Text(
                                                text = entry.policyDecision.name,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = badgeFg,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = entry.argumentsJson,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "${entry.previousHash.take(8)} → ${entry.entryHash.take(8)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.secondary,
                                    )
                                    Text(
                                        text = dateFormatter.format(Date(entry.timestamp)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                item(key = "semantic_judge_card") {
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Shield,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                    Column {
                                        Text(
                                            text = "Semantic Risk Judge",
                                            style = MaterialTheme.typography.titleSmall,
                                        )
                                        Text(
                                            text = "Flags prompt injection & policy bypass before sign-off",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Switch(
                                    checked = gateConfig.semanticJudgeEnabled,
                                    onCheckedChange = onToggleSemanticJudge,
                                    modifier = Modifier.testTag("semantic_judge_switch"),
                                )
                            }
                            if (gateConfig.semanticJudgeEnabled) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    InferenceProvider.entries.forEach { provider ->
                                        FilterChip(
                                            selected = gateConfig.judgeProvider == provider,
                                            onClick = { onSelectJudgeProvider(provider) },
                                            label = { Text("Judge: ${provider.name}") },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                items(policyRules, key = { it.toolName }) { rule ->
                    PolicyRuleCard(
                        rule = rule,
                        onUpdate = onUpdatePolicyRule,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PolicyRuleCard(
    rule: PolicyRuleEntity,
    onUpdate: (PolicyRuleEntity) -> Unit,
) {
    val semantic = ForgePalTheme.semanticColors
    var patternsText by remember(rule.toolName, rule.allowedPatternsJson) {
        val list = runCatching {
            val arr = JSONArray(rule.allowedPatternsJson)
            buildList { for (i in 0 until arr.length()) add(arr.optString(i)) }
        }.getOrDefault(emptyList())
        mutableStateOf(list.joinToString("\n"))
    }
    var rateLimitText by remember(rule.toolName, rule.maxCallsPerTurn) {
        mutableStateOf(rule.maxCallsPerTurn.toString())
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            when (rule.actionMode) {
                PolicyActionMode.AUTO_ALLOW -> semantic.optimal.copy(alpha = 0.4f)
                PolicyActionMode.ASK_HUMAN -> semantic.tightFit.copy(alpha = 0.4f)
                PolicyActionMode.BLOCK -> semantic.incompatible.copy(alpha = 0.45f)
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("policy_card_${rule.toolName}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(rule.displayName, style = MaterialTheme.typography.titleMedium)
                    Text(
                        rule.toolName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
                Text(
                    text = "max ${rule.maxCallsPerTurn}/turn",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = rule.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PolicyActionMode.entries.forEach { mode ->
                    FilterChip(
                        selected = rule.actionMode == mode,
                        onClick = { onUpdate(rule.copy(actionMode = mode)) },
                        label = { Text(mode.name, style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.testTag("policy_mode_${rule.toolName}_${mode.name.lowercase()}"),
                    )
                }
            }
            OutlinedTextField(
                value = patternsText,
                onValueChange = { patternsText = it },
                label = { Text("Allowed Domain/Path Regex (one per line)") },
                minLines = 1,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = rateLimitText,
                    onValueChange = { rateLimitText = it },
                    label = { Text("Max / turn") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = {
                        val arr = JSONArray()
                        patternsText.lineSequence()
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .forEach { arr.put(it) }
                        val parsedLimit = rateLimitText.trim().toIntOrNull() ?: rule.maxCallsPerTurn
                        onUpdate(
                            rule.copy(
                                allowedPatternsJson = arr.toString(),
                                maxCallsPerTurn = parsedLimit.coerceIn(0, 50),
                            ),
                        )
                    },
                ) {
                    Text("Save Rule")
                }
            }
        }
    }
}
