package com.devineai.zerophitriage.ui

import com.devineai.zerophitriage.metrics.latencyPreferencesDataStore

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.devineai.core.firewall.FirewallEngine
import com.devineai.core.firewall.FirewallResult
import com.devineai.core.firewall.FirewallSession
import com.devineai.core.firewall.RuleId
import com.devineai.core.firewall.TrustBoundary
import com.devineai.core.retrace.R8MappingParser
import com.devineai.core.retrace.RetraceResult
import com.devineai.core.retrace.RetracedFrame
import com.devineai.core.retrace.StackTraceRetracer
import com.devineai.core.verifier.ClinicalTriageVerifier
import com.devineai.zerophitriage.data.AuditChainVerifier
import com.devineai.zerophitriage.data.ChainVerificationResult
import com.devineai.zerophitriage.data.TriageAuditDao
import com.devineai.zerophitriage.data.TriageAuditEntity
import com.devineai.zerophitriage.data.TriageDatabase
import com.devineai.zerophitriage.domain.AiReadinessState
import com.devineai.zerophitriage.domain.ExecutionSource
import com.devineai.zerophitriage.domain.FirewallVerdict
import com.devineai.zerophitriage.domain.MlKitOnDeviceTriageAdapter
import com.devineai.zerophitriage.domain.OnDeviceClinicalAiClient
import com.devineai.zerophitriage.domain.TriageOutcome
import com.devineai.zerophitriage.domain.ZeroPhiTriageOrchestrator
import com.devineai.zerophitriage.security.AuditHmacSigner
import com.devineai.zerophitriage.security.KeystoreSecurityManager
import com.devineai.zerophitriage.wear.ChaosEyeLiveEvent
import com.devineai.zerophitriage.wear.ChaosEyePhoneBus
import com.google.mlkit.genai.common.DownloadStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ClinicalTriageUiState(
  val inputText: String = "",
  val readinessState: AiReadinessState = AiReadinessState.CHECKING,
  val isRunning: Boolean = false,
  val downloadStatusText: String? = null,
  val lastOutcome: TriageOutcome? = null,
  val averagePassedLatencyMs: Double? = null
)

data class FirewallUiState(
  val inputText: String = "",
  val boundary: TrustBoundary = TrustBoundary.EGRESS_EXTERNAL,
  val result: FirewallResult? = null,
  val notes: List<PlainEnglishNote> = emptyList()
)

data class IndexedRetracedFrame(
  val id: String,
  val frame: RetracedFrame
)

data class RetraceUiState(
  val mappingText: String = DemoFixtures.DEMO_R8_MAPPING,
  val traceInput: String = DemoFixtures.DEMO_LOGCAT_TRACE,
  val scrubBeforeRetrace: Boolean = true,
  val scrubbedTracePreview: String? = null,
  val scrubRulesApplied: Set<RuleId> = emptySet(),
  val retraceResult: RetraceResult? = null,
  val indexedFrames: List<IndexedRetracedFrame> = emptyList(),
  val summaryNote: PlainEnglishNote? = null
)

class TriageViewModel(
  application: Application
) : AndroidViewModel(application) {

  private val firewallEngine = FirewallEngine()
  private var firewallSession = FirewallSession()
  private val database: TriageDatabase by lazy {
    TriageDatabase.getInstance(application)
  }
  private val auditDao: TriageAuditDao by lazy {
    database.auditDao()
  }
  val promptLatencyDao: com.devineai.zerophitriage.metrics.PromptLatencyDao by lazy {
    database.promptLatencyDao()
  }
  val latencyPrefsRepo: com.devineai.zerophitriage.metrics.LatencyPreferencesRepository by lazy {
    com.devineai.zerophitriage.metrics.LatencyPreferencesRepository(application.latencyPreferencesDataStore)
  }
  val latencyTracer: com.devineai.zerophitriage.metrics.LatencyTracer by lazy {
    com.devineai.zerophitriage.metrics.LatencyTracer(promptLatencyDao, latencyPrefsRepo)
  }
  private val hmacSigner: AuditHmacSigner by lazy {
    KeystoreSecurityManager.createKeystoreHmacSigner(application)
  }
  private val aiClient: OnDeviceClinicalAiClient by lazy {
    MlKitOnDeviceTriageAdapter(latencyTracer = latencyTracer)
  }
  private val triageOrchestrator: ZeroPhiTriageOrchestrator by lazy {
    ZeroPhiTriageOrchestrator(
      firewallEngine = firewallEngine,
      aiClient = aiClient,
      auditDao = auditDao,
      hmacSigner = hmacSigner
    )
  }

  private var activeTriageJob: Job? = null
  private var activeDownloadJob: Job? = null

  private val _clinicalTriageState = MutableStateFlow(ClinicalTriageUiState())
  val clinicalTriageState: StateFlow<ClinicalTriageUiState> = _clinicalTriageState.asStateFlow()

  private val _firewallState = MutableStateFlow(FirewallUiState())
  val firewallState: StateFlow<FirewallUiState> = _firewallState.asStateFlow()

  private val _retraceState = MutableStateFlow(RetraceUiState())
  val retraceState: StateFlow<RetraceUiState> = _retraceState.asStateFlow()

  private val _latestWristEvent = MutableStateFlow<ChaosEyeLiveEvent?>(null)
  val latestWristEvent: StateFlow<ChaosEyeLiveEvent?> = _latestWristEvent.asStateFlow()

  private val _chainVerification = MutableStateFlow<ChainVerificationResult?>(null)
  val chainVerification: StateFlow<ChainVerificationResult?> = _chainVerification.asStateFlow()

  val auditEntries: StateFlow<List<TriageAuditEntity>> = auditDao.observeRecent()
    .map { list -> list.distinctBy { it.id } }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

  val blockedAuditCount: StateFlow<Int> = auditDao.observeBlockedCount()
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

  init {
    refreshAiReadiness()
    refreshLatencyMetrics()

    viewModelScope.launch {
      ChaosEyePhoneBus.events.collect { event ->
        _latestWristEvent.value = event
        event.firewallPayloadToDisplay?.let { payload ->
          _firewallState.update {
            it.copy(
              inputText = payload,
              boundary = TrustBoundary.EGRESS_EXTERNAL
            )
          }
          runFirewallScan()
        }
        if (event.triggerRetraceDemo) {
          loadDemoRetraceFixture()
        }
      }
    }
  }

  fun refreshAiReadiness() {
    viewModelScope.launch {
      val readiness = withContext(Dispatchers.IO) {
        runCatching { aiClient.checkReadiness() }.getOrDefault(AiReadinessState.UNAVAILABLE)
      }
      _clinicalTriageState.update { it.copy(readinessState = readiness) }
    }
  }

  fun downloadOnDeviceModel() {
    if (activeDownloadJob?.isActive == true) return
    activeDownloadJob = viewModelScope.launch {
      _clinicalTriageState.update {
        it.copy(
          readinessState = AiReadinessState.DOWNLOADING,
          downloadStatusText = "Requesting local AICore model provisioning..."
        )
      }
      aiClient.downloadModel()
        .catch {
          _clinicalTriageState.update { state ->
            state.copy(
              readinessState = AiReadinessState.UNAVAILABLE,
              downloadStatusText = "AICore provisioning unavailable on this device."
            )
          }
        }
        .collect { status ->
          when (status) {
            is DownloadStatus.DownloadStarted -> {
              _clinicalTriageState.update {
                it.copy(
                  readinessState = AiReadinessState.DOWNLOADING,
                  downloadStatusText = "AICore download started (${status.bytesToDownload} bytes)..."
                )
              }
            }
            is DownloadStatus.DownloadProgress -> {
              _clinicalTriageState.update {
                it.copy(
                  readinessState = AiReadinessState.DOWNLOADING,
                  downloadStatusText = "Downloading Gemini Nano weights (${status.totalBytesDownloaded} bytes)..."
                )
              }
            }
            is DownloadStatus.DownloadCompleted -> {
              _clinicalTriageState.update {
                it.copy(
                  readinessState = AiReadinessState.AVAILABLE,
                  downloadStatusText = "Gemini Nano ready in local AICore."
                )
              }
            }
            is DownloadStatus.DownloadFailed -> {
              _clinicalTriageState.update {
                it.copy(
                  readinessState = AiReadinessState.UNAVAILABLE,
                  downloadStatusText = "AICore model provisioning failed."
                )
              }
            }
          }
        }
    }
  }

  fun updateClinicalTriageInput(text: String) {
    val capped = if (text.length > ClinicalTriageVerifier.DEFAULT_MAX_INPUT_CHARS + 256) {
      text.take(ClinicalTriageVerifier.DEFAULT_MAX_INPUT_CHARS + 256)
    } else {
      text
    }
    _clinicalTriageState.update { it.copy(inputText = capped) }
  }

  fun loadClinicalTriagePreset(presetText: String) {
    _clinicalTriageState.update { it.copy(inputText = presetText) }
    runClinicalAiTriage()
  }

  fun runClinicalAiTriage() {
    val input = _clinicalTriageState.value.inputText
    activeTriageJob?.cancel()
    activeTriageJob = viewModelScope.launch {
      _clinicalTriageState.update { it.copy(isRunning = true) }
      try {
        val outcome = triageOrchestrator.execute(input)
        _clinicalTriageState.update {
          it.copy(
            isRunning = false,
            lastOutcome = outcome
          )
        }
        refreshLatencyMetrics()
      } finally {
        _clinicalTriageState.update { it.copy(isRunning = false) }
      }
    }
  }

  private fun refreshLatencyMetrics() {
    viewModelScope.launch(Dispatchers.IO) {
      val avg = runCatching { auditDao.getAveragePassedTriageLatencyMs() }.getOrNull()
      val chain = runCatching {
        val allRows = auditDao.getAllOrderedAsc()
        AuditChainVerifier.verifyChain(allRows, hmacSigner)
      }.getOrNull()
      _clinicalTriageState.update { it.copy(averagePassedLatencyMs = avg) }
      _chainVerification.value = chain
    }
  }

  fun verifyAuditChainNow() {
    refreshLatencyMetrics()
  }

  /**
   * OS-level data hygiene: clears transient text buffers when the activity transitions to background
   * (excluding configuration rotations) so clinical notes never linger in process memory.
   */
  fun clearSensitiveInputsOnBackground() {
    activeTriageJob?.cancel()
    firewallSession = FirewallSession()
    _clinicalTriageState.update {
      it.copy(inputText = "", isRunning = false)
    }
    _firewallState.update {
      it.copy(inputText = "", result = null, notes = emptyList())
    }
  }

  fun dismissWristEvent() {
    _latestWristEvent.value = null
  }

  fun updateFirewallInput(text: String) {
    _firewallState.update { it.copy(inputText = text) }
  }

  fun updateBoundary(boundary: TrustBoundary) {
    _firewallState.update { it.copy(boundary = boundary) }
  }

  fun loadFirewallPreset(presetText: String) {
    _firewallState.update { it.copy(inputText = presetText) }
    runFirewallScan()
  }

  fun resetFirewallSession() {
    firewallSession = FirewallSession()
    _firewallState.update { it.copy(result = null, notes = emptyList()) }
  }

  fun runFirewallScan() {
    val snapshot = _firewallState.value
    viewModelScope.launch {
      val startMs = SystemClock.elapsedRealtime()
      val result = withContext(Dispatchers.Default) {
        firewallEngine.scan(snapshot.inputText, snapshot.boundary, firewallSession)
      }
      val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
      val ruleIds: Set<RuleId> = when (result) {
        is FirewallResult.CleanResult -> result.appliedTransforms
        is FirewallResult.ScrubbedResult -> result.ruleIds
        is FirewallResult.BlockedResult -> result.ruleIds
      }
      val notes = ruleIds.map { PlainEnglishExplainer.explainRule(it) }
      _firewallState.update { it.copy(result = result, notes = notes) }

      val (verdictLabel, fwVerdict, safeTextForHmac) = when (result) {
        is FirewallResult.CleanResult -> Triple("CLEAN", FirewallVerdict.PASSED, result.normalizedText)
        is FirewallResult.ScrubbedResult -> Triple("SCRUBBED", FirewallVerdict.SCRUBBED, result.scrubbedText)
        is FirewallResult.BlockedResult -> Triple(
          "BLOCKED",
          FirewallVerdict.BLOCKED_PRE_AI,
          "BLOCKED:${result.ruleIds.map { it.name }.sorted().joinToString(",")}|SPANS:${result.spanOffsets.size}"
        )
      }
      val spanCount = when (result) {
        is FirewallResult.CleanResult -> 0
        is FirewallResult.ScrubbedResult -> result.spans.size
        is FirewallResult.BlockedResult -> result.spanOffsets.size
      }
      withContext(Dispatchers.IO) {
        val inputHmac = AuditChainVerifier.computeInputHmac("FIREWALL_TAB", safeTextForHmac, hmacSigner)
        auditDao.appendChained(
          TriageAuditEntity(
            timestampEpochMs = System.currentTimeMillis(),
            actionType = "FIREWALL",
            boundaryName = snapshot.boundary.name,
            verdictType = verdictLabel,
            ruleIdsCsv = ruleIds.joinToString(",") { it.name },
            spanCount = spanCount,
            postScrubSha256 = inputHmac,
            firewallVerdict = fwVerdict.name,
            executionSource = ExecutionSource.DETERMINISTIC_LOCAL.name,
            latencyMs = elapsedMs
          ),
          hmacSigner
        )
      }
      refreshLatencyMetrics()
    }
  }

  fun updateMappingText(text: String) {
    _retraceState.update { it.copy(mappingText = text) }
  }

  fun updateTraceInput(text: String) {
    _retraceState.update { it.copy(traceInput = text) }
  }

  fun toggleScrubBeforeRetrace(enabled: Boolean) {
    _retraceState.update { it.copy(scrubBeforeRetrace = enabled) }
  }

  fun loadDemoRetraceFixture() {
    _retraceState.update {
      it.copy(
        mappingText = DemoFixtures.DEMO_R8_MAPPING,
        traceInput = DemoFixtures.DEMO_LOGCAT_TRACE
      )
    }
    runRetrace()
  }

  fun runRetrace() {
    val snapshot = _retraceState.value
    viewModelScope.launch {
      val startMs = SystemClock.elapsedRealtime()
      val computed = withContext(Dispatchers.Default) {
        var traceToParse = snapshot.traceInput
        var scrubRules: Set<RuleId> = emptySet()
        var scrubbedPreview: String? = null
        var fwVerdict = FirewallVerdict.PASSED

        if (snapshot.scrubBeforeRetrace) {
          when (val scrub = firewallEngine.scan(snapshot.traceInput, TrustBoundary.LOCAL_TRIAGE)) {
            is FirewallResult.ScrubbedResult -> {
              traceToParse = scrub.scrubbedText
              scrubRules = scrub.ruleIds
              scrubbedPreview = scrub.scrubbedText
              fwVerdict = FirewallVerdict.SCRUBBED
            }
            is FirewallResult.CleanResult -> {
              traceToParse = scrub.normalizedText
              scrubRules = scrub.appliedTransforms
              fwVerdict = FirewallVerdict.PASSED
            }
            is FirewallResult.BlockedResult -> {
              traceToParse = ""
              scrubRules = scrub.ruleIds
              scrubbedPreview = "[BLOCKED_BY_FIREWALL]"
              fwVerdict = FirewallVerdict.BLOCKED_PRE_AI
            }
          }
        }

        val index = R8MappingParser.parse(snapshot.mappingText)
        val retracer = StackTraceRetracer(index)
        val result = retracer.retraceTrace(traceToParse)
        val indexed = result.frames.mapIndexed { idx, frame ->
          IndexedRetracedFrame(
            id = "${idx}_${frame.className}_${frame.methodName}_${frame.lineNumber ?: -1}",
            frame = frame
          )
        }.distinctBy { it.id }

        Pair(
          Triple(scrubbedPreview, scrubRules, fwVerdict),
          Triple(result, indexed, PlainEnglishExplainer.summarizeRetrace(result))
        )
      }
      val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
      val (scrubMeta, retraceMeta) = computed
      val (scrubbedPreview, scrubRules, fwVerdict) = scrubMeta
      val (result, indexed, summary) = retraceMeta

      _retraceState.update {
        it.copy(
          scrubbedTracePreview = scrubbedPreview,
          scrubRulesApplied = scrubRules,
          retraceResult = result,
          indexedFrames = indexed,
          summaryNote = summary
        )
      }

      withContext(Dispatchers.IO) {
        val frameHmac = AuditChainVerifier.computeInputHmac(
          "RETRACE_TAB",
          indexed.joinToString("\n") { it.frame.formatStackLine() },
          hmacSigner
        )
        auditDao.appendChained(
          TriageAuditEntity(
            timestampEpochMs = System.currentTimeMillis(),
            actionType = "RETRACE",
            boundaryName = if (snapshot.scrubBeforeRetrace) "LOCAL_TRIAGE" else "RAW",
            verdictType = if (result.warnings.isEmpty()) "RETRACED" else result.warnings.joinToString(","),
            ruleIdsCsv = scrubRules.joinToString(",") { it.name },
            spanCount = result.frames.size,
            postScrubSha256 = frameHmac,
            firewallVerdict = fwVerdict.name,
            executionSource = ExecutionSource.DETERMINISTIC_LOCAL.name,
            latencyMs = elapsedMs
          ),
          hmacSigner
        )
      }
      refreshLatencyMetrics()
    }
  }

  fun clearAuditLog() {
    viewModelScope.launch(Dispatchers.IO) {
      auditDao.clearAll()
      refreshLatencyMetrics()
    }
  }

  override fun onCleared() {
    activeTriageJob?.cancel()
    activeDownloadJob?.cancel()
    aiClient.close()
    super.onCleared()
  }
}

object DemoFixtures {
  val CLINICAL_AI_PRESETS = listOf(
    "Critical Fall + BP 82/50" to "A-Wing Rm 104 unwitnessed fall beside bed, BP 82/50, HR 118, SpO2 88%, alert and oriented.",
    "Negated Routine Check" to "B-Wing Rm 208 routine evening check; denies fall, no dizziness, without chest pain, BP 122/76.",
    "Blocked Obfuscated PHI" to "Resident J. Doe SSN one-two-three-45-6789 fell in Rm 204."
  )

  val FIREWALL_PRESETS = listOf(
    "Messy Shift Note" to "Resident: Evelyn Harper (MRN: 8842109), DOB 04/12/1948, 91 yo female in A-Wing Rm 104, ZIP 03608. Administered Lisinopril Tablet.",
    "Tricky SSN + Homoglyph" to "\u0420atient: John Smith SSN 123\u200B-45-\u200C6789 callback +13035550199",
    "Clean Crash Log" to "at com.devineai.medpass.MainActivity.onCreate(MainActivity.kt:42) timed out in 15000 ms"
  )

  val DEMO_R8_MAPPING = """
    # compiler: R8
    # compiler_version: 8.7.18
    # pg_map_id: demo2026
    com.devineai.medpass.AuditLog -> a.b.a:
        # {"id":"sourceFile","fileName":"AuditLog.kt"}
        1:1:void record(java.lang.String):42:42 -> a
    com.devineai.medpass.DoseValidator -> a.b.c:
        # {"id":"sourceFile","fileName":"DoseValidator.kt"}
        1:1:void com.devineai.medpass.AuditLog.record(java.lang.String):42:42 -> a
        1:1:boolean validate(double):18:18 -> a
        2:5:boolean validate(double):19:22 -> a
        9:9:void lambda${'$'}check${'$'}0():55:55 -> b
          # {"id":"com.android.tools.r8.synthesized"}
  """.trimIndent()

  val DEMO_LOGCAT_TRACE = """
    12-08 11:15:02.411 18422 18422 E AndroidRuntime: FATAL EXCEPTION: main
    12-08 11:15:02.411 18422 18422 E AndroidRuntime: java.lang.IllegalArgumentException: Failed for Patient: Harper, Evelyn (MRN: 8842109)
    12-08 11:15:02.411 18422 18422 E AndroidRuntime: 	at a.b.c.a(r8-map-id-demo2026:1)
    12-08 11:15:02.412 18422 18422 E AndroidRuntime: 	at a.b.c.b(r8-map-id-demo2026:9)
  """.trimIndent()
}
