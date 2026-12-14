package com.devineai.zerophitriage.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.devineai.core.verifier.ClinicalTriageVerifier
import com.devineai.zerophitriage.domain.AiReadinessState
import com.devineai.zerophitriage.domain.TriageOutcome
import java.util.Locale

@Composable
fun ClinicalTriageScreen(
  modifier: Modifier = Modifier,
  state: ClinicalTriageUiState,
  onInputChange: (String) -> Unit,
  onLoadPreset: (String) -> Unit,
  onRunTriage: () -> Unit,
  onRefreshReadiness: () -> Unit,
  onDownloadModel: () -> Unit
) {
  Column(
    modifier = modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    Text(
      "On-Device Clinical Triage (ML Kit Decisions + Nano)",
      style = MaterialTheme.typography.titleMedium,
      fontWeight = FontWeight.Bold
    )
    Text(
      "Direct AICore Binder IPC (0 INTERNET permission) • Pre/Post-AI Zero-PHI Firewall • Negation & Vital Verifier",
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    Card(
      modifier = Modifier.fillMaxWidth(),
      colors = CardDefaults.cardColors(
        containerColor = when (state.readinessState) {
          AiReadinessState.AVAILABLE -> MaterialTheme.colorScheme.secondaryContainer
          AiReadinessState.DOWNLOADABLE,
          AiReadinessState.DOWNLOADING -> MaterialTheme.colorScheme.tertiaryContainer
          else -> MaterialTheme.colorScheme.surfaceVariant
        }
      )
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            "AICore Status: ${state.readinessState.name}",
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.bodyMedium
          )
          val avgLabel = state.averagePassedLatencyMs?.let {
            String.format(Locale.US, "Avg Verified Latency: %.0f ms", it)
          } ?: "Avg Verified Latency: —"
          Text(
            state.downloadStatusText ?: avgLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
        if (state.readinessState == AiReadinessState.DOWNLOADABLE) {
          OutlinedButton(onClick = onDownloadModel) {
            Text("Provision")
          }
        } else {
          OutlinedButton(onClick = onRefreshReadiness) {
            Text("Recheck")
          }
        }
      }
    }

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      DemoFixtures.CLINICAL_AI_PRESETS.forEach { (label, text) ->
        AssistChip(
          onClick = { onLoadPreset(text) },
          label = { Text(label) }
        )
      }
    }

    OutlinedTextField(
      value = state.inputText,
      onValueChange = onInputChange,
      modifier = Modifier.fillMaxWidth(),
      minLines = 4,
      maxLines = 7,
      label = {
        Text(
          "Anonymized shift note (${state.inputText.length}/${ClinicalTriageVerifier.DEFAULT_MAX_INPUT_CHARS} chars)"
        )
      },
      keyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
    )

    Button(
      onClick = onRunTriage,
      enabled = !state.isRunning && state.inputText.isNotBlank(),
      modifier = Modifier.fillMaxWidth()
    ) {
      Text(if (state.isRunning) "Running Zero-PHI Pipeline..." else "Run On-Device Triage")
    }

    state.lastOutcome?.let { outcome ->
      OutcomeCard(outcome = outcome)
    }
  }
}

@Composable
private fun OutcomeCard(outcome: TriageOutcome) {
  when (outcome) {
    is TriageOutcome.Success -> {
      val r = outcome.result
      Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
      ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            "VERIFIED • ${r.category.name} (${String.format(Locale.US, "%.0f%%", r.decisionConfidence * 100f)} confidence)",
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleSmall
          )
          Text(r.summary, style = MaterialTheme.typography.bodyMedium)
          r.suggestedAction?.let { action ->
            Spacer(modifier = Modifier.height(2.dp))
            Text(
              "Action: $action",
              fontWeight = FontWeight.SemiBold,
              style = MaterialTheme.typography.bodySmall
            )
          }
          Text(
            "Source: ${r.executionSource.name} • ${outcome.latencyMs}ms • Audit #${outcome.auditId}",
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
      }
    }

    is TriageOutcome.RequiresHumanReview -> {
      Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
      ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            "REQUIRES HUMAN REVIEW • Sub-Threshold Confidence (${String.format(Locale.US, "%.0f%%", outcome.confidence * 100f)})",
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleSmall
          )
          Text(
            "ML Kit Decisions routed tentative ${outcome.tentativeCategory.name} below the 75% safety threshold; generative guessing was suppressed.",
            style = MaterialTheme.typography.bodySmall
          )
          Text(
            outcome.sanitizedNote,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall
          )
        }
      }
    }

    is TriageOutcome.BlockedByPreAiFirewall -> {
      Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
      ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            "BLOCKED PRE-AI • HIPAA Safe Harbor PHI Detected",
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onErrorContainer
          )
          Text(
            "Inference aborted before AICore execution. Triggered rules: ${outcome.ruleIds.joinToString { it.name }} (${outcome.latencyMs}ms • Audit #${outcome.auditId})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer
          )
        }
      }
    }

    is TriageOutcome.BlockedByPostAiFirewall -> {
      Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
      ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            "BLOCKED POST-AI • Reconstructed Identifier Caught",
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onErrorContainer
          )
          Text(
            "Bidirectional firewall intercepted sensitive output tokens: ${outcome.ruleIds.joinToString { it.name }} (Audit #${outcome.auditId})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer
          )
        }
      }
    }

    is TriageOutcome.BlockedByVerifier -> {
      Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
      ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            "BLOCKED BY CLINICAL VERIFIER • ${outcome.code.name}",
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onErrorContainer
          )
          Text(
            "Token guard rejected unsafe model output (${outcome.safeToken ?: "RULE_VIOLATION"}) in ${outcome.latencyMs}ms (Audit #${outcome.auditId}).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer
          )
        }
      }
    }

    is TriageOutcome.EngineUnavailable -> {
      Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
      ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            "LOCAL ENGINE UNAVAILABLE • ${outcome.errorCode.name}",
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleSmall
          )
          Text(
            "AICore state: ${outcome.readinessState.name}. Zero cloud fallback permitted (Audit #${outcome.auditId}).",
            style = MaterialTheme.typography.bodySmall
          )
        }
      }
    }
  }
}
