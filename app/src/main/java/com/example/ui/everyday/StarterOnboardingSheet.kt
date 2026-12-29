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
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.local.entity.ModelEntity
import com.example.ui.theme.ForgePalTheme

@Composable
fun StarterOnboardingSheet(
    recommendation: StarterModelRecommendation,
    onDownloadStarter: (ModelEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    val semantic = ForgePalTheme.semanticColors
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("starter_onboarding_dialog"),
        icon = {
            Icon(
                imageVector = Icons.Filled.PhoneAndroid,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = {
            Text("Welcome to ForgePal Everyday")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Pick one offline helper brain so ForgePal works anywhere — even with zero signal.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (recommendation.hasEnoughStorage) {
                        semantic.optimalContainer
                    } else {
                        semantic.tightFitContainer
                    },
                    border = BorderStroke(
                        1.dp,
                        if (recommendation.hasEnoughStorage) semantic.optimal.copy(alpha = 0.4f) else semantic.tightFit.copy(alpha = 0.4f),
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = recommendation.model.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = recommendation.badge,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (recommendation.hasEnoughStorage) semantic.optimal else semantic.tightFit,
                        )
                        Text(
                            text = recommendation.explanation,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                recommendation.thermalGuardrailNote?.let { note ->
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onDownloadStarter(recommendation.model) },
                enabled = recommendation.hasEnoughStorage,
                modifier = Modifier.testTag("starter_onboarding_download_button"),
            ) {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Download Starter")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("starter_onboarding_skip_button"),
            ) {
                Text("Later")
            }
        },
    )
}
