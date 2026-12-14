package com.devineai.zerophitriage.metrics

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PromptLatencyUiState(
    val selectedModelFilter: String? = null,
    val activeDefaultModel: String = LatencyPreferences.DEFAULT_MODEL_NAME,
    val alertThresholdMs: Long = LatencyPreferences.DEFAULT_ALERT_THRESHOLD_MS,
    val defaultModelInput: String = "",
    val alertThresholdInput: String = "",
    val availableModels: List<String> = listOf(LatencyPreferences.DEFAULT_MODEL_NAME),
    val runModelInput: String = "",
    val tagInput: String = "",
    val latencyInput: String = "",
    val tokensInput: String = "",
    val isSuccessInput: Boolean = true,
    val defaultModelError: String? = null,
    val runModelError: String? = null,
    val tagError: String? = null,
    val latencyError: String? = null,
    val tokensError: String? = null,
    val alertThresholdError: String? = null,
    val recentLogs: List<PromptLatencyEntity> = emptyList(),
    val totalRuns: Int = 0,
    val successCount: Int = 0,
    val breachCount: Int = 0,
    val averageLatencyMs: Double = 0.0,
    val p95LatencyMs: Long? = null,
    val weightedTokensPerSecond: Double? = null,
    val totalTokens: Long = 0L,
    val isExporting: Boolean = false,
    val isClearing: Boolean = false,
    val exportPreview: String? = null,
    val userMessage: String? = null,
    val errorMessage: String? = null
)

sealed interface PromptLatencyEvent {
    data class DefaultModelChanged(val value: String) : PromptLatencyEvent
    data class AlertThresholdChanged(val value: String) : PromptLatencyEvent
    data class ModelFilterSelected(val modelName: String?) : PromptLatencyEvent
    data class RunModelChanged(val value: String) : PromptLatencyEvent
    data class TagChanged(val value: String) : PromptLatencyEvent
    data class LatencyChanged(val value: String) : PromptLatencyEvent
    data class TokensChanged(val value: String) : PromptLatencyEvent
    data class SuccessToggled(val value: Boolean) : PromptLatencyEvent
    data object SavePreferences : PromptLatencyEvent
    data object RecordManualLog : PromptLatencyEvent
    data class DeleteLog(val id: Long) : PromptLatencyEvent
    data object ClearAllLogs : PromptLatencyEvent
    data object DismissExportPreview : PromptLatencyEvent
    data object DismissMessages : PromptLatencyEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
class PromptLatencyViewModel(
    private val latencyDao: PromptLatencyDao,
    private val preferencesRepository: LatencyPreferencesRepository
) : ViewModel() {

    private val _manualInputState = MutableStateFlow(ManualInputFormState())
    private val _uiTransientState = MutableStateFlow(TransientUiState())
    private val _selectedModelFilter = MutableStateFlow<String?>(null)

    private val upstreamTelemetryFlow: StateFlow<UpstreamTelemetrySnapshot> =
        combine(
            preferencesRepository.preferencesFlow,
            _selectedModelFilter
        ) { prefs, filterModel ->
            prefs to filterModel
        }
            .distinctUntilChanged()
            .flatMapLatest { (prefs, filterModel) ->
                combine(
                    latencyDao.observeRecentLogs(limit = 100),
                    latencyDao.observeAggregateStats(thresholdMs = prefs.alertThresholdMs),
                    latencyDao.observeP95LatencyMs()
                ) { recentLogs, stats, p95 ->
                    val distinctModels = (
                        listOf(prefs.selectedModelName) + recentLogs.map { it.modelName }
                    ).distinct()

                    val filteredLogs = if (filterModel.isNullOrBlank()) {
                        recentLogs
                    } else {
                        recentLogs.filter { it.modelName == filterModel }
                    }

                    val avgMs = if (filteredLogs.isEmpty()) {
                        0.0
                    } else {
                        filteredLogs.map { it.latencyMs }.average()
                    }

                    val weightedTps = if (stats.validLatencyMs > 0L && stats.validTokens > 0L) {
                        (stats.validTokens.toDouble() * 1_000.0) / stats.validLatencyMs.toDouble()
                    } else {
                        null
                    }

                    UpstreamTelemetrySnapshot(
                        prefs = prefs,
                        selectedModelFilter = filterModel,
                        availableModels = distinctModels,
                        filteredLogs = filteredLogs,
                        stats = stats,
                        averageLatencyMs = avgMs,
                        p95LatencyMs = p95,
                        weightedTokensPerSecond = weightedTps
                    )
                }
            }
            .catch { throwable ->
                _uiTransientState.update {
                    it.copy(errorMessage = "Telemetry stream error: ${throwable.message ?: "Unknown"}")
                }
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = UpstreamTelemetrySnapshot()
            )

    val uiState: StateFlow<PromptLatencyUiState> =
        combine(
            upstreamTelemetryFlow,
            _manualInputState,
            _uiTransientState
        ) { upstream, manual, transient ->
            val defaultRunModel = upstream.selectedModelFilter ?: upstream.prefs.selectedModelName
            PromptLatencyUiState(
                selectedModelFilter = upstream.selectedModelFilter,
                activeDefaultModel = upstream.prefs.selectedModelName,
                alertThresholdMs = upstream.prefs.alertThresholdMs,
                defaultModelInput = manual.defaultModelInput ?: upstream.prefs.selectedModelName,
                alertThresholdInput = manual.alertThresholdInput ?: upstream.prefs.alertThresholdMs.toString(),
                availableModels = upstream.availableModels,
                runModelInput = manual.runModelInput ?: defaultRunModel,
                tagInput = manual.tagInput,
                latencyInput = manual.latencyInput,
                tokensInput = manual.tokensInput,
                isSuccessInput = manual.isSuccess,
                defaultModelError = manual.defaultModelError,
                runModelError = manual.runModelError,
                tagError = manual.tagError,
                latencyError = manual.latencyError,
                tokensError = manual.tokensError,
                alertThresholdError = manual.alertThresholdError,
                recentLogs = upstream.filteredLogs,
                totalRuns = upstream.stats.totalCount,
                successCount = upstream.stats.successCount,
                breachCount = upstream.stats.breachCount,
                averageLatencyMs = upstream.averageLatencyMs,
                p95LatencyMs = upstream.p95LatencyMs,
                weightedTokensPerSecond = upstream.weightedTokensPerSecond,
                totalTokens = upstream.stats.validTokens,
                isExporting = transient.isExporting,
                isClearing = transient.isClearing,
                exportPreview = transient.exportPreview,
                userMessage = transient.userMessage,
                errorMessage = transient.errorMessage
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = PromptLatencyUiState()
        )

    fun onEvent(event: PromptLatencyEvent) {
        when (event) {
            is PromptLatencyEvent.DefaultModelChanged -> {
                val error = validateSlugMessage(event.value)
                _manualInputState.update { current ->
                    current.copy(
                        defaultModelInput = event.value,
                        defaultModelError = error
                    )
                }
            }
            is PromptLatencyEvent.AlertThresholdChanged -> {
                val error = validateAlertThreshold(event.value)
                _manualInputState.update { current ->
                    current.copy(
                        alertThresholdInput = event.value,
                        alertThresholdError = error
                    )
                }
            }
            is PromptLatencyEvent.ModelFilterSelected -> {
                val model = event.modelName
                if (model == null) {
                    _selectedModelFilter.value = null
                } else {
                    val error = validateSlugMessage(model)
                    if (error != null) {
                        _uiTransientState.update { it.copy(errorMessage = "Invalid model slug: $error") }
                    } else {
                        _selectedModelFilter.value = model
                        _manualInputState.update { current ->
                            current.copy(runModelInput = model, runModelError = null)
                        }
                    }
                }
            }
            is PromptLatencyEvent.RunModelChanged -> {
                val error = validateSlugMessage(event.value)
                _manualInputState.update { current ->
                    current.copy(
                        runModelInput = event.value,
                        runModelError = error
                    )
                }
            }
            is PromptLatencyEvent.TagChanged -> {
                val error = validateSlugMessage(event.value)
                _manualInputState.update { current ->
                    current.copy(
                        tagInput = event.value,
                        tagError = error
                    )
                }
            }
            is PromptLatencyEvent.LatencyChanged -> {
                val error = validateLatency(event.value)
                _manualInputState.update { current ->
                    current.copy(latencyInput = event.value, latencyError = error)
                }
            }
            is PromptLatencyEvent.TokensChanged -> {
                val error = validateTokens(event.value)
                _manualInputState.update { current ->
                    current.copy(tokensInput = event.value, tokensError = error)
                }
            }
            is PromptLatencyEvent.SuccessToggled -> {
                _manualInputState.update { current ->
                    current.copy(isSuccess = event.value)
                }
            }
            PromptLatencyEvent.SavePreferences -> savePreferences()
            PromptLatencyEvent.RecordManualLog -> recordManualLog()
            is PromptLatencyEvent.DeleteLog -> deleteLog(event.id)
            PromptLatencyEvent.ClearAllLogs -> clearAllLogs()
            PromptLatencyEvent.DismissExportPreview -> {
                _uiTransientState.update { it.copy(exportPreview = null) }
            }
            PromptLatencyEvent.DismissMessages -> {
                _uiTransientState.update { it.copy(userMessage = null, errorMessage = null) }
            }
        }
    }

    private fun savePreferences() {
        val currentState = uiState.value
        val candidateModel = currentState.defaultModelInput.trim()
        val thresholdText = currentState.alertThresholdInput.trim()

        val modelError = validateSlugMessage(candidateModel)
        if (modelError != null) {
            _uiTransientState.update { it.copy(errorMessage = "Cannot save: $modelError") }
            return
        }

        val thresholdError = validateAlertThreshold(thresholdText)
        val threshold = thresholdText.toLongOrNull()
        if (thresholdError != null || threshold == null || threshold <= 0L) {
            _uiTransientState.update {
                it.copy(errorMessage = "Cannot save: ${thresholdError ?: "Invalid threshold"}")
            }
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                preferencesRepository.savePreferences(
                    modelName = candidateModel,
                    thresholdMs = threshold
                )
            }.onSuccess {
                _manualInputState.update {
                    it.copy(
                        defaultModelInput = null,
                        alertThresholdInput = null,
                        defaultModelError = null,
                        alertThresholdError = null
                    )
                }
                _uiTransientState.update {
                    it.copy(userMessage = "Saved defaults ($candidateModel @ ${threshold} ms).")
                }
            }.onFailure { err ->
                _uiTransientState.update {
                    it.copy(errorMessage = "Failed to persist preferences: ${err.message ?: "IO error"}")
                }
            }
        }
    }

    private fun recordManualLog() {
        val currentState = uiState.value
        val form = _manualInputState.value
        val model = currentState.runModelInput.trim()
        val tag = form.tagInput.trim()
        val latencyMs = form.latencyInput.trim().toLongOrNull()
        val tokens = if (form.tokensInput.isBlank()) 0 else form.tokensInput.trim().toIntOrNull()

        if (form.runModelError != null || form.tagError != null || form.latencyError != null || form.tokensError != null) {
            _uiTransientState.update { it.copy(errorMessage = "Please fix validation errors before saving.") }
            return
        }

        if (model.isEmpty() || tag.isEmpty() || latencyMs == null || latencyMs < 0L || tokens == null || tokens < 0) {
            _uiTransientState.update { it.copy(errorMessage = "Valid model slug, prompt tag, and whole-ms latency are required.") }
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val entity = PromptLatencyEntity(
                    modelName = model,
                    promptTag = tag,
                    latencyMs = latencyMs,
                    tokenCount = tokens,
                    isSuccess = form.isSuccess
                )
                latencyDao.insertLog(entity)
                _manualInputState.update {
                    it.copy(
                        tagInput = "",
                        latencyInput = "",
                        tokensInput = "",
                        tagError = null,
                        latencyError = null,
                        tokensError = null
                    )
                }
                _uiTransientState.update { it.copy(userMessage = "Metric logged: $tag ($latencyMs ms)") }
            } catch (e: SlugValidationException) {
                _uiTransientState.update { it.copy(errorMessage = "Zero-PHI guard blocked slug: ${e.code.name}") }
            } catch (t: Throwable) {
                _uiTransientState.update { it.copy(errorMessage = "Database insertion failed: ${t.message ?: "Error"}") }
            }
        }
    }

    private fun deleteLog(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { latencyDao.deleteById(id) }
                .onSuccess {
                    _uiTransientState.update { it.copy(userMessage = "Log entry #$id removed.") }
                }
                .onFailure {
                    _uiTransientState.update { it.copy(errorMessage = "Failed to delete log entry.") }
                }
        }
    }

    private fun clearAllLogs() {
        if (_uiTransientState.value.isClearing) return
        viewModelScope.launch(Dispatchers.IO) {
            _uiTransientState.update { it.copy(isClearing = true) }
            runCatching { latencyDao.clearAll() }
                .onSuccess { deleted ->
                    _uiTransientState.update {
                        it.copy(
                            isClearing = false,
                            userMessage = "Cleared $deleted telemetry entries."
                        )
                    }
                }
                .onFailure {
                    _uiTransientState.update {
                        it.copy(
                            isClearing = false,
                            errorMessage = "Failed to clear telemetry logs."
                        )
                    }
                }
        }
    }

    fun loadExportPreview(limit: Int = 15) {
        val activeFilter = _selectedModelFilter.value
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val entries = getFilteredChronologicalLogs(activeFilter)
                PromptLatencyJsonlExporter.formatTailPreviewToJsonl(entries, maxLines = limit)
            }.onSuccess { preview ->
                _uiTransientState.update { it.copy(exportPreview = preview) }
            }.onFailure { err ->
                _uiTransientState.update {
                    it.copy(errorMessage = "Failed to generate JSONL preview: ${err.message ?: "Error"}")
                }
            }
        }
    }

    fun exportLogsToUri(context: Context, uri: Uri) {
        if (_uiTransientState.value.isExporting) return
        val activeFilter = _selectedModelFilter.value
        val resolver = context.contentResolver

        viewModelScope.launch(Dispatchers.IO) {
            _uiTransientState.update { it.copy(isExporting = true) }
            runCatching {
                val entries = getFilteredChronologicalLogs(activeFilter)
                val outputStream = resolver.openOutputStream(uri, "wt")
                    ?: throw IllegalStateException("Could not open output stream for selected URI.")
                outputStream.use { out ->
                    PromptLatencyJsonlExporter.writeToOutputStream(entries, out)
                }
            }.onSuccess { count ->
                _uiTransientState.update {
                    it.copy(
                        isExporting = false,
                        userMessage = "Exported $count Zero-PHI telemetry lines to SAF destination."
                    )
                }
            }.onFailure { err ->
                _uiTransientState.update {
                    it.copy(
                        isExporting = false,
                        errorMessage = "Export failed: ${err.message ?: "Destination could not be written."}"
                    )
                }
            }
        }
    }

    suspend fun exportLogsToStream(outputStream: OutputStream, modelName: String? = null): Int =
        withContext(Dispatchers.IO) {
            val entries = getFilteredChronologicalLogs(modelName)
            PromptLatencyJsonlExporter.writeToOutputStream(entries, outputStream)
        }

    suspend fun exportLogsToFile(targetFile: File, modelName: String? = null): Int =
        withContext(Dispatchers.IO) {
            val entries = getFilteredChronologicalLogs(modelName)
            PromptLatencyJsonlExporter.writeToFile(entries, targetFile)
        }

    private suspend fun getFilteredChronologicalLogs(modelFilter: String?): List<PromptLatencyEntity> {
        val all = latencyDao.getAllLogsChronological()
        return if (modelFilter.isNullOrBlank()) {
            all
        } else {
            all.filter { it.modelName == modelFilter }
        }
    }

    private fun validateSlugMessage(raw: String): String? {
        val result = TelemetrySlugValidator.validate(raw)
        if (result.isSuccess) return null
        val code = (result.exceptionOrNull() as? SlugValidationException)?.code
        return when (code) {
            SlugValidationError.EMPTY -> "Slug cannot be empty"
            SlugValidationError.INVALID_CHARACTERS_OR_LENGTH -> "Use 1-48 chars [A-Za-z0-9_.:-] with no spaces"
            SlugValidationError.MISSING_ALPHA_CHAR -> "Must contain at least one letter"
            SlugValidationError.NUMERIC_IDENTIFIER_PATTERN -> "Blocked: looks like SSN or MRN digits"
            SlugValidationError.PHI_DETECTED -> "Blocked by Zero-PHI firewall"
            null -> "Invalid telemetry slug"
        }
    }

    private fun validateLatency(text: String): String? {
        if (text.isBlank()) return "Latency is required"
        val ms = text.toLongOrNull() ?: return "Must be a whole millisecond integer"
        if (ms < 0L) return "Latency cannot be negative"
        if (ms > 300_000L) return "Latency exceeds 300,000 ms cap"
        return null
    }

    private fun validateTokens(text: String): String? {
        if (text.isBlank()) return null
        val count = text.toIntOrNull() ?: return "Must be a non-negative integer"
        if (count < 0) return "Tokens cannot be negative"
        if (count > 1_000_000) return "Token count exceeds safety bound"
        return null
    }

    private fun validateAlertThreshold(text: String): String? {
        if (text.isBlank()) return "Threshold is required"
        val ms = text.toLongOrNull() ?: return "Must be a whole millisecond integer"
        if (ms <= 0L) return "Threshold must be greater than zero"
        if (ms > 60_000L) return "Threshold cannot exceed 60,000 ms"
        return null
    }

    private data class UpstreamTelemetrySnapshot(
        val prefs: LatencyPreferences = LatencyPreferences(),
        val selectedModelFilter: String? = null,
        val availableModels: List<String> = listOf(LatencyPreferences.DEFAULT_MODEL_NAME),
        val filteredLogs: List<PromptLatencyEntity> = emptyList(),
        val stats: LatencyAggregateRow = LatencyAggregateRow(
            totalCount = 0,
            successCount = 0,
            breachCount = 0,
            validTokens = 0L,
            validLatencyMs = 0L
        ),
        val averageLatencyMs: Double = 0.0,
        val p95LatencyMs: Long? = null,
        val weightedTokensPerSecond: Double? = null
    )

    private data class ManualInputFormState(
        val defaultModelInput: String? = null,
        val alertThresholdInput: String? = null,
        val runModelInput: String? = null,
        val tagInput: String = "",
        val latencyInput: String = "",
        val tokensInput: String = "",
        val isSuccess: Boolean = true,
        val defaultModelError: String? = null,
        val alertThresholdError: String? = null,
        val runModelError: String? = null,
        val tagError: String? = null,
        val latencyError: String? = null,
        val tokensError: String? = null
    )

    private data class TransientUiState(
        val isExporting: Boolean = false,
        val isClearing: Boolean = false,
        val exportPreview: String? = null,
        val userMessage: String? = null,
        val errorMessage: String? = null
    )

    companion object {
        fun provideFactory(
            dao: PromptLatencyDao,
            prefs: LatencyPreferencesRepository
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(PromptLatencyViewModel::class.java)) {
                    return PromptLatencyViewModel(dao, prefs) as T
                }
                throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
    }
}
