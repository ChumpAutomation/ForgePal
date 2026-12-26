package com.example.ui.audit

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.GppMaybe
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.governance.ApprovalRequest
import com.example.core.governance.RiskLevel
import com.example.data.local.entity.InferenceProvider
import com.example.ui.theme.ForgePalTheme
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ForgeGateApprovalDialog(
    request: ApprovalRequest,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    onBiometricApprove: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val semantic = ForgePalTheme.semanticColors
    val risk = request.riskAssessment
    val isHighRisk = risk?.riskLevel == RiskLevel.HIGH ||
        risk?.riskLevel == RiskLevel.CRITICAL ||
        risk?.injectionDetected == true
    val isCloud = request.requestingProvider == InferenceProvider.CLOUD

    val (riskBg, riskFg) = when (risk?.riskLevel) {
        RiskLevel.LOW -> semantic.optimalContainer to semantic.optimal
        RiskLevel.MEDIUM -> semantic.tightFitContainer to semantic.tightFit
        RiskLevel.HIGH, RiskLevel.CRITICAL -> semantic.incompatibleContainer to semantic.incompatible
        null -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.secondary
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDeny,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.testTag("forgegate_approval_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
                .heightIn(max = 540.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = if (isHighRisk) Icons.Filled.WarningAmber else Icons.Filled.Shield,
                    contentDescription = null,
                    tint = riskFg,
                    modifier = Modifier.size(28.dp),
                )
                Column {
                    Text(
                        text = "ForgeGate Sign-Off Required",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = request.ruleSummary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Requesting model + Tool name + Risk level badges
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(7.dp),
                    color = if (isCloud) semantic.infoContainer else semantic.optimalContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = if (isCloud) Icons.Filled.Cloud else Icons.Filled.PhoneAndroid,
                            contentDescription = null,
                            tint = if (isCloud) semantic.info else semantic.optimal,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "${request.requestingProvider.name}: ${request.requestingModelLabel.ifBlank { "default" }}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (isCloud) semantic.info else semantic.optimal,
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(7.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        text = request.toolName,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                if (risk != null) {
                    Surface(shape = RoundedCornerShape(7.dp), color = riskBg) {
                        Text(
                            text = "RISK: ${risk.riskLevel.name}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = riskFg,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            if (risk != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = riskBg,
                    border = BorderStroke(1.dp, riskFg.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.GppMaybe,
                            contentDescription = null,
                            tint = riskFg,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (risk.injectionDetected) {
                                    "Prompt-injection warning (${risk.evaluatedBy})"
                                } else {
                                    "Semantic Risk Judge · ${risk.evaluatedBy}"
                                },
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = riskFg,
                            )
                            Text(
                                text = risk.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = riskFg,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Formatted JSON Arguments",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Tool arguments", request.argumentsJson))
                    },
                    modifier = Modifier.testTag("copy_approval_args_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = "Copy JSON arguments",
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = request.argumentsJson,
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(12.dp),
                )
            }

            if (isHighRisk && onBiometricApprove != null) {
                Text(
                    text = "High-risk call detected — biometric authentication is recommended.",
                    style = MaterialTheme.typography.labelSmall,
                    color = semantic.incompatible,
                )
            }

            // Action row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onDeny,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.incompatible),
                    border = BorderStroke(1.dp, semantic.incompatible.copy(alpha = 0.6f)),
                    modifier = Modifier.weight(1f).testTag("deny_tool_call_button"),
                ) {
                    Text("Deny")
                }

                if (onBiometricApprove != null) {
                    Button(
                        onClick = onBiometricApprove,
                        modifier = Modifier.weight(1.3f).testTag("biometric_approve_tool_call_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Fingerprint,
                            contentDescription = "Approve with biometrics",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (isHighRisk) "Verify & Run" else "Biometric")
                    }
                }

                if (!isHighRisk || onBiometricApprove == null) {
                    Button(
                        onClick = onApprove,
                        modifier = Modifier.weight(1.2f).testTag("approve_tool_call_button"),
                    ) {
                        Text("Approve & Run")
                    }
                }
            }
        }
    }
}
