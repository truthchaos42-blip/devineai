package com.devineai.zerophitriage.metrics

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun PromptLatencyRoute(
    viewModel: PromptLatencyViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/x-ndjson")
    ) { uri -> if (uri != null) viewModel.exportLogsToUri(context, uri) }

    PromptLatencyScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onExportClick = {
            val slug = state.selectedModelFilter ?: "all"
            exportLauncher.launch("prompt_latency_${slug}_${System.currentTimeMillis()}.jsonl")
        },
        onPreviewExportClick = { viewModel.loadExportPreview() },
        modifier = modifier
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PromptLatencyScreen(
    state: PromptLatencyUiState,
    onEvent: (PromptLatencyEvent) -> Unit,
    onExportClick: () -> Unit,
    onPreviewExportClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var showClearDialog by remember { mutableStateOf(false) }

    LaunchedEffect(state.userMessage, state.errorMessage) {
        state.userMessage?.let { snackbarHostState.showSnackbar(it); onEvent(PromptLatencyEvent.DismissMessages) }
        state.errorMessage?.let { snackbarHostState.showSnackbar(it); onEvent(PromptLatencyEvent.DismissMessages) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Speed, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("On-Device Telemetry", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                actions = {
                    IconButton(onClick = onPreviewExportClick, modifier = Modifier.testTag("previewExportButton")) {
                        Icon(Icons.Default.Preview, "Preview Export")
                    }
                    IconButton(onClick = onExportClick, enabled = !state.isExporting, modifier = Modifier.testTag("exportJsonlButton")) {
                        Icon(Icons.Default.FileDownload, "Export JSONL")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        modifier = modifier.fillMaxSize()
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding).imePadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.selectedModelFilter == null,
                        onClick = { onEvent(PromptLatencyEvent.ModelFilterSelected(null)) },
                        label = { Text("All") }
                    )
                    state.availableModels.forEach { model ->
                        FilterChip(
                            selected = model == state.selectedModelFilter,
                            onClick = { onEvent(PromptLatencyEvent.ModelFilterSelected(model)) },
                            label = { Text(model, fontFamily = FontFamily.Monospace) }
                        )
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Performance KPIs", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text("SLA > ${state.alertThresholdMs}ms: ${state.breachCount}", style = MaterialTheme.typography.labelSmall,
                                color = if (state.breachCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Row(Modifier.fillMaxWidth()) {
                            KpiCell("Runs", "${state.totalRuns}", Modifier.weight(1f))
                            KpiCell("Avg", String.format(Locale.US, "%.1f ms", state.averageLatencyMs), Modifier.weight(1f))
                            KpiCell("p95", state.p95LatencyMs?.let { "$it ms" } ?: "--", Modifier.weight(1f))
                            KpiCell("TPS", state.weightedTokensPerSecond?.let { String.format(Locale.US, "%.1f", it) } ?: "--", Modifier.weight(1f))
                        }
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Telemetry Guardrails", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(
                            value = state.defaultModelInput,
                            onValueChange = { onEvent(PromptLatencyEvent.DefaultModelChanged(it)) },
                            label = { Text("Default Model Slug") },
                            singleLine = true,
                            isError = state.defaultModelError != null,
                            supportingText = state.defaultModelError?.let { { Text(it) } },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = state.alertThresholdInput,
                            onValueChange = { onEvent(PromptLatencyEvent.AlertThresholdChanged(it)) },
                            label = { Text("Alert Threshold (ms)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            isError = state.alertThresholdError != null,
                            supportingText = state.alertThresholdError?.let { { Text(it) } },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(onClick = { onEvent(PromptLatencyEvent.SavePreferences) }, modifier = Modifier.align(Alignment.End)) {
                            Icon(Icons.Default.Save, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Save Defaults")
                        }
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Manual Metric Entry", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = state.runModelInput,
                                onValueChange = { onEvent(PromptLatencyEvent.RunModelChanged(it)) },
                                label = { Text("Model") },
                                singleLine = true,
                                isError = state.runModelError != null,
                                supportingText = state.runModelError?.let { { Text(it) } },
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = state.tagInput,
                                onValueChange = { onEvent(PromptLatencyEvent.TagChanged(it)) },
                                label = { Text("Tag") },
                                singleLine = true,
                                isError = state.tagError != null,
                                supportingText = state.tagError?.let { { Text(it) } },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = state.latencyInput,
                                onValueChange = { onEvent(PromptLatencyEvent.LatencyChanged(it)) },
                                label = { Text("Latency (ms)") },
                                singleLine = true,
                                isError = state.latencyError != null,
                                supportingText = state.latencyError?.let { { Text(it) } },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = state.tokensInput,
                                onValueChange = { onEvent(PromptLatencyEvent.TokensChanged(it)) },
                                label = { Text("Tokens") },
                                singleLine = true,
                                isError = state.tokensError != null,
                                supportingText = state.tokensError?.let { { Text(it) } },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Switch(checked = state.isSuccessInput, onCheckedChange = { onEvent(PromptLatencyEvent.SuccessToggled(it)) })
                                Spacer(Modifier.width(8.dp))
                                Text(if (state.isSuccessInput) "Success" else "Failed", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Button(onClick = { onEvent(PromptLatencyEvent.RecordManualLog) }) {
                                Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Add")
                            }
                        }
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Recent Runs (${state.selectedModelFilter ?: "All"})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    if (state.totalRuns > 0) {
                        TextButton(onClick = { showClearDialog = true }, enabled = !state.isClearing,
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                            Icon(Icons.Default.Delete, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Clear All")
                        }
                    }
                }
            }
            if (state.recentLogs.isEmpty()) {
                item { Text("No telemetry entries recorded yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                items(state.recentLogs, key = { it.id }) { log ->
                    LogEntryRow(log = log, alertThresholdMs = state.alertThresholdMs, onDelete = { onEvent(PromptLatencyEvent.DeleteLog(log.id)) })
                }
            }
            item { Spacer(Modifier.height(20.dp)) }
        }
    }

    state.exportPreview?.let { preview ->
        AlertDialog(
            onDismissRequest = { onEvent(PromptLatencyEvent.DismissExportPreview) },
            title = { Text("JSONL Export Preview") },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    Box(Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.08f)).padding(8.dp)) {
                        Text(preview.ifEmpty { "(No rows)" }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.horizontalScroll(rememberScrollState()))
                    }
                }
            },
            confirmButton = {
                Button(onClick = { onEvent(PromptLatencyEvent.DismissExportPreview); onExportClick() }) { Text("Export .jsonl") }
            },
            dismissButton = { TextButton(onClick = { onEvent(PromptLatencyEvent.DismissExportPreview) }) { Text("Close") } }
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clear All Telemetry Logs?") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text("This permanently deletes all local telemetry records.") } },
            confirmButton = {
                Button(onClick = { showClearDialog = false; onEvent(PromptLatencyEvent.ClearAllLogs) },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("Clear All") }
            },
            dismissButton = { TextButton(onClick = { showClearDialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun KpiCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LogEntryRow(log: PromptLatencyEntity, alertThresholdMs: Long, onDelete: () -> Unit) {
    val timeStr = remember(log.createdAtEpochMs) { SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(log.createdAtEpochMs)) }
    val tps = remember(log.tokenCount, log.latencyMs) {
        if (log.tokenCount > 0 && log.latencyMs > 0L) (log.tokenCount * 1000.0) / log.latencyMs else null
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = if (log.isSuccess) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f))
    ) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${log.promptTag} · ${log.modelName}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Text(timeStr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${log.latencyMs} ms", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                        color = if (log.latencyMs > alertThresholdMs) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    if (log.tokenCount > 0) {
                        Text("${log.tokenCount} tok", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        if (tps != null) Text(String.format(Locale.US, "(%.1f tps)", tps), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    if (!log.isSuccess) Text("FAILED", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                }
            }
            IconButton(onClick = onDelete) { Icon(Icons.Default.Close, "Delete", modifier = Modifier.size(16.dp)) }
        }
    }
}
