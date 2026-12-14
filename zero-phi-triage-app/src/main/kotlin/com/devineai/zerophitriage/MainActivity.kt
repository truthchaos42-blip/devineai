package com.devineai.zerophitriage

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.devineai.core.firewall.FirewallResult
import com.devineai.core.firewall.TrustBoundary
import com.devineai.zerophitriage.data.ChainVerificationResult
import com.devineai.zerophitriage.data.TriageAuditEntity
import com.devineai.zerophitriage.metrics.PromptLatencyRoute
import com.devineai.zerophitriage.metrics.PromptLatencyViewModel
import com.devineai.zerophitriage.ui.ClinicalTriageScreen
import com.devineai.zerophitriage.ui.DemoFixtures
import com.devineai.zerophitriage.ui.FirewallUiState
import com.devineai.zerophitriage.ui.RetraceUiState
import com.devineai.zerophitriage.ui.TriageViewModel
import com.devineai.zerophitriage.wear.ChaosEyeFaultRunner
import com.devineai.zerophitriage.wear.ChaosEyeLiveEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
  private val viewModel: TriageViewModel by viewModels()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // OS-level data hygiene: block Recents thumbnails, screenshots, and screen capture on clinical screens
    window.setFlags(
      WindowManager.LayoutParams.FLAG_SECURE,
      WindowManager.LayoutParams.FLAG_SECURE
    )
    enableEdgeToEdge()
    setContent {
      MaterialTheme(colorScheme = lightColorScheme()) {
        ZeroPhiTriageRoot(viewModel = viewModel)
      }
    }
  }

  override fun onStop() {
    super.onStop()
    if (!isChangingConfigurations) {
      viewModel.clearSensitiveInputsOnBackground()
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZeroPhiTriageRoot(viewModel: TriageViewModel) {
  var selectedTab by rememberSaveable { mutableIntStateOf(0) }
  val clinicalTriageState by viewModel.clinicalTriageState.collectAsStateWithLifecycle()
  val firewallState by viewModel.firewallState.collectAsStateWithLifecycle()
  val retraceState by viewModel.retraceState.collectAsStateWithLifecycle()
  val auditEntries by viewModel.auditEntries.collectAsStateWithLifecycle()
  val blockedAuditCount by viewModel.blockedAuditCount.collectAsStateWithLifecycle()
  val chainVerification by viewModel.chainVerification.collectAsStateWithLifecycle()
  val latestWristEvent by viewModel.latestWristEvent.collectAsStateWithLifecycle()

  LaunchedEffect(latestWristEvent) {
    when (latestWristEvent?.path) {
      ChaosEyeFaultRunner.PATH_INJECT_PHI -> selectedTab = 1
      ChaosEyeFaultRunner.PATH_CRASH_BURST -> selectedTab = 2
      ChaosEyeFaultRunner.PATH_SPOOF_R8 -> selectedTab = 3
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text("TraceShield", fontWeight = FontWeight.Bold)
            Text(
              "by DevineAI · 100% Air-Gapped • ML Kit GenAI + Keystore HMAC",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      )
    },
    bottomBar = {
      NavigationBar {
        NavigationBarItem(
          selected = selectedTab == 0,
          onClick = { selectedTab = 0 },
          icon = { Icon(Icons.Default.MedicalServices, contentDescription = "AI Triage") },
          label = { Text("AI Triage") }
        )
        NavigationBarItem(
          selected = selectedTab == 1,
          onClick = { selectedTab = 1 },
          icon = { Icon(Icons.Default.Security, contentDescription = "Scrubber") },
          label = { Text("Scrubber") }
        )
        NavigationBarItem(
          selected = selectedTab == 2,
          onClick = { selectedTab = 2 },
          icon = { Icon(Icons.Default.BugReport, contentDescription = "Crash Translator") },
          label = { Text("Retrace") }
        )
        NavigationBarItem(
          selected = selectedTab == 3,
          onClick = { selectedTab = 3 },
          icon = { Icon(Icons.Default.History, contentDescription = "Audit Log") },
          label = { Text("Audit (${auditEntries.size})") }
        )
        NavigationBarItem(
          selected = selectedTab == 4,
          onClick = { selectedTab = 4 },
          icon = { Icon(Icons.Default.Speed, contentDescription = "Telemetry") },
          label = { Text("Telemetry") }
        )
      }
    }
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
    ) {
      latestWristEvent?.let { wristEvent ->
        ChaosEyeWristShieldBanner(
          event = wristEvent,
          onDismiss = viewModel::dismissWristEvent
        )
      }
      when (selectedTab) {
        0 -> ClinicalTriageScreen(
          modifier = Modifier.weight(1f),
          state = clinicalTriageState,
          onInputChange = viewModel::updateClinicalTriageInput,
          onLoadPreset = viewModel::loadClinicalTriagePreset,
          onRunTriage = viewModel::runClinicalAiTriage,
          onRefreshReadiness = viewModel::refreshAiReadiness,
          onDownloadModel = viewModel::downloadOnDeviceModel
        )
        1 -> FirewallScreen(
          modifier = Modifier.weight(1f),
          state = firewallState,
          onInputChange = viewModel::updateFirewallInput,
          onBoundaryChange = viewModel::updateBoundary,
          onPresetSelect = viewModel::loadFirewallPreset,
          onScanClick = viewModel::runFirewallScan,
          onResetSession = viewModel::resetFirewallSession
        )
        2 -> RetraceScreen(
          modifier = Modifier.weight(1f),
          state = retraceState,
          onMappingChange = viewModel::updateMappingText,
          onTraceChange = viewModel::updateTraceInput,
          onToggleScrub = viewModel::toggleScrubBeforeRetrace,
          onLoadDemo = viewModel::loadDemoRetraceFixture,
          onRetraceClick = viewModel::runRetrace
        )
        3 -> AuditScreen(
          modifier = Modifier.weight(1f),
          entries = auditEntries,
          blockedCount = blockedAuditCount,
          chainVerification = chainVerification,
          onVerifyChain = viewModel::verifyAuditChainNow,
          onClearAll = viewModel::clearAuditLog
        )
        else -> {
          val latencyViewModel: PromptLatencyViewModel = androidx.lifecycle.viewmodel.compose.viewModel(
            factory = PromptLatencyViewModel.provideFactory(
              dao = viewModel.promptLatencyDao,
              prefs = viewModel.latencyPrefsRepo
            )
          )
          PromptLatencyRoute(
            viewModel = latencyViewModel,
            modifier = Modifier.weight(1f)
          )
        }
      }
    }
  }
}

@Composable
private fun ChaosEyeWristShieldBanner(
  event: ChaosEyeLiveEvent,
  onDismiss: () -> Unit
) {
  Card(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp, vertical = 8.dp),
    colors = CardDefaults.cardColors(
      containerColor = MaterialTheme.colorScheme.secondaryContainer
    )
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(12.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(2.dp)
      ) {
        Text(
          text = "CHAOS EYE WRIST LINK · ${event.ackVerdict}",
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.ExtraBold,
          color = MaterialTheme.colorScheme.primary
        )
        Text(
          text = event.headline,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold
        )
        Text(
          text = event.summary,
          style = MaterialTheme.typography.bodySmall
        )
      }
      AssistChip(
        onClick = onDismiss,
        label = { Text("Hide") }
      )
    }
  }
}

@Composable
private fun FirewallScreen(
  modifier: Modifier = Modifier,
  state: FirewallUiState,
  onInputChange: (String) -> Unit,
  onBoundaryChange: (TrustBoundary) -> Unit,
  onPresetSelect: (String) -> Unit,
  onScanClick: () -> Unit,
  onResetSession: () -> Unit
) {
  val context = LocalContext.current

  Column(
    modifier = modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    Text(
      "Step 1: Choose where this text is going",
      style = MaterialTheme.typography.titleSmall,
      fontWeight = FontWeight.SemiBold
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      FilterChip(
        selected = state.boundary == TrustBoundary.EGRESS_EXTERNAL,
        onClick = { onBoundaryChange(TrustBoundary.EGRESS_EXTERNAL) },
        label = { Text("Share / Cloud AI (Strict Block)") }
      )
      FilterChip(
        selected = state.boundary == TrustBoundary.LOCAL_TRIAGE,
        onClick = { onBoundaryChange(TrustBoundary.LOCAL_TRIAGE) },
        label = { Text("Keep Local (Scrub Tags)") }
      )
    }
    Text(
      if (state.boundary == TrustBoundary.EGRESS_EXTERNAL) {
        "Strict Mode: If ANY patient/resident info or uncertain name is found, nothing is allowed out."
      } else {
        "Local Mode: Replaces private details with safe tags like [NAME_1] and [MRN_1] for on-device notes."
      },
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    Row(
      modifier = Modifier.horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      DemoFixtures.FIREWALL_PRESETS.forEach { (label, text) ->
        AssistChip(
          onClick = { onPresetSelect(text) },
          label = { Text(label) }
        )
      }
    }

    OutlinedTextField(
      value = state.inputText,
      onValueChange = onInputChange,
      modifier = Modifier.fillMaxWidth(),
      minLines = 4,
      maxLines = 8,
      label = { Text("Paste shift note, log, or prompt (IME learning off)") },
      keyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
    )

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(
        onClick = onScanClick,
        modifier = Modifier.weight(1f)
      ) {
        Icon(Icons.Default.Lock, contentDescription = null)
        Spacer(Modifier.padding(4.dp))
        Text("Scan Text")
      }
      OutlinedButton(onClick = onResetSession) {
        Text("Reset [IDs]")
      }
    }

    state.result?.let { res ->
      when (res) {
        is FirewallResult.CleanResult -> {
          ResultBannerCard(
            title = "Clean — Safe to Use",
            body = "No HIPAA identifiers or unlabeled names were found.",
            containerColor = MaterialTheme.colorScheme.primaryContainer
          ) {
            Text(res.normalizedText, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
          }
        }
        is FirewallResult.ScrubbedResult -> {
          ResultBannerCard(
            title = "Scrubbed (${res.spans.size} items replaced)",
            body = if (res.ambiguousTokens.isNotEmpty()) {
              "Heads up: ${res.ambiguousTokens.joinToString()} looked like an unlabeled name, so it was tagged safely."
            } else {
              "Safe for local triage. Double-check confirmed zero high-risk leaks remain."
            },
            containerColor = MaterialTheme.colorScheme.secondaryContainer
          ) {
            Text(res.scrubbedText, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { copySensitive(context, res.scrubbedText) }) {
              Icon(Icons.Default.ContentCopy, contentDescription = null)
              Spacer(Modifier.padding(4.dp))
              Text("Copy Scrubbed Text")
            }
          }
        }
        is FirewallResult.BlockedResult -> {
          ResultBannerCard(
            title = "Blocked — Do Not Send Externally",
            body = "Stopped ${res.spanOffsets.size} risky span(s) from leaving your phone (${res.reason}). Switch to 'Keep Local' if you only need [TAG] redaction.",
            containerColor = MaterialTheme.colorScheme.errorContainer
          )
        }
      }
    }

    if (state.notes.isNotEmpty()) {
      Text(
        "What We Found (Plain English)",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold
      )
      state.notes.forEach { note ->
        Card(modifier = Modifier.fillMaxWidth()) {
          Column(modifier = Modifier.padding(12.dp)) {
            Text(note.title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
            Text(note.explanation, style = MaterialTheme.typography.bodySmall)
          }
        }
      }
    }
  }
}

@Composable
private fun RetraceScreen(
  modifier: Modifier = Modifier,
  state: RetraceUiState,
  onMappingChange: (String) -> Unit,
  onTraceChange: (String) -> Unit,
  onToggleScrub: (Boolean) -> Unit,
  onLoadDemo: () -> Unit,
  onRetraceClick: () -> Unit
) {
  Column(
    modifier = modifier
      .fillMaxSize()
      .padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text("Scrub PHI before translating", fontWeight = FontWeight.SemiBold)
        Text(
          "Auto-wipes resident names/MRNs from logcat messages before retracing.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
      Switch(checked = state.scrubBeforeRetrace, onCheckedChange = onToggleScrub)
    }

    OutlinedTextField(
      value = state.traceInput,
      onValueChange = onTraceChange,
      modifier = Modifier.fillMaxWidth(),
      minLines = 3,
      maxLines = 5,
      label = { Text("Paste Pixel adb logcat or obfuscated stack trace") },
      keyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
    )

    OutlinedTextField(
      value = state.mappingText,
      onValueChange = onMappingChange,
      modifier = Modifier.fillMaxWidth(),
      minLines = 3,
      maxLines = 5,
      label = { Text("Paste R8 mapping.txt") },
      keyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
    )

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(onClick = onRetraceClick, modifier = Modifier.weight(1f)) {
        Text("Translate Crash")
      }
      OutlinedButton(onClick = onLoadDemo) {
        Text("Load Demo")
      }
    }

    state.summaryNote?.let { summary ->
      ResultBannerCard(
        title = summary.title,
        body = summary.explanation,
        containerColor = MaterialTheme.colorScheme.primaryContainer
      )
    }

    LazyColumn(
      modifier = Modifier.weight(1f),
      contentPadding = PaddingValues(vertical = 4.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      items(items = state.indexedFrames, key = { it.id }) { item ->
        val f = item.frame
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .alpha(if (f.isSynthesized) 0.55f else 1f)
        ) {
          Column(modifier = Modifier.padding(10.dp)) {
            val badge = buildString {
              if (f.isInlined) append("[INLINED] ")
              if (f.isSynthesized) append("[COMPILER GENERATED] ")
              if (f.isAmbiguous) append("[AMBIGUOUS] ")
            }
            if (badge.isNotEmpty()) {
              Text(badge.trim(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text(
              f.formatCompact(),
              fontFamily = FontFamily.Monospace,
              fontWeight = if (f.isSynthesized) FontWeight.Normal else FontWeight.Bold,
              style = MaterialTheme.typography.bodySmall
            )
            if (f.candidates.size > 1) {
              Text(
                "Candidates: ${f.candidates.joinToString(" | ")}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun AuditScreen(
  modifier: Modifier = Modifier,
  entries: List<TriageAuditEntity>,
  blockedCount: Int,
  chainVerification: ChainVerificationResult?,
  onVerifyChain: () -> Unit,
  onClearAll: () -> Unit
) {
  val fmt = SimpleDateFormat("MMM dd HH:mm:ss", Locale.US)

  Column(
    modifier = modifier
      .fillMaxSize()
      .padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text("Zero-PHI Tamper-Evident Audit", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        val chainText = when {
          chainVerification == null -> "HMAC Chain: Checking..."
          chainVerification.valid -> "HMAC Chain: VALID (${chainVerification.verifiedRowCount} rows)"
          else -> "HMAC Chain: TAMPER DETECTED @ #${chainVerification.brokenAtRowId}"
        }
        Text(
          "SQLCipher + Keystore HMAC-SHA256 • Blocked: $blockedCount • $chainText",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
      Row {
        OutlinedButton(onClick = onVerifyChain) {
          Text("Verify")
        }
        IconButton(onClick = onClearAll) {
          Icon(Icons.Default.DeleteOutline, contentDescription = "Clear audit log")
        }
      }
    }

    LazyColumn(
      modifier = Modifier.weight(1f),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      items(items = entries, key = { it.id }) { entry ->
        Card(modifier = Modifier.fillMaxWidth()) {
          Column(modifier = Modifier.padding(12.dp)) {
            Text(
              "${entry.actionType} • ${entry.verdictType} (${entry.executionSource})",
              fontWeight = FontWeight.SemiBold,
              style = MaterialTheme.typography.bodyMedium
            )
            Text(
              "${fmt.format(Date(entry.timestampEpochMs))} • FW:${entry.firewallVerdict} • VF:${entry.verifierVerdict} • ${entry.latencyMs}ms",
              style = MaterialTheme.typography.bodySmall
            )
            Text(
              "HMAC: ${entry.entryHmac.take(20)}... ← ${entry.prevEntryHmac.take(12)}",
              fontFamily = FontFamily.Monospace,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ResultBannerCard(
  title: String,
  body: String,
  containerColor: androidx.compose.ui.graphics.Color,
  extraContent: (@Composable () -> Unit)? = null
) {
  Card(
    modifier = Modifier.fillMaxWidth(),
    colors = CardDefaults.cardColors(containerColor = containerColor)
  ) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
      Text(body, style = MaterialTheme.typography.bodySmall)
      extraContent?.invoke()
    }
  }
}

private fun copySensitive(context: Context, safeText: String) {
  val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
  val clip = ClipData.newPlainText("Scrubbed Triage Text", safeText)
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    clip.description.extras = PersistableBundle().apply {
      putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
  }
  clipboard.setPrimaryClip(clip)
  Toast.makeText(context, "Copied scrubbed text (marked sensitive)", Toast.LENGTH_SHORT).show()
}
