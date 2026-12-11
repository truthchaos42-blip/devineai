package com.devineai.zerophitriage.ui

import android.app.Application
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
import com.devineai.zerophitriage.data.AuditHashUtil
import com.devineai.zerophitriage.data.TriageAuditDao
import com.devineai.zerophitriage.data.TriageAuditEntity
import com.devineai.zerophitriage.data.TriageDatabase
import com.devineai.zerophitriage.wear.ChaosEyeLiveEvent
import com.devineai.zerophitriage.wear.ChaosEyePhoneBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
  private val auditDao: TriageAuditDao = TriageDatabase.getInstance(application).auditDao()

  private val _firewallState = MutableStateFlow(FirewallUiState())
  val firewallState: StateFlow<FirewallUiState> = _firewallState.asStateFlow()

  private val _retraceState = MutableStateFlow(RetraceUiState())
  val retraceState: StateFlow<RetraceUiState> = _retraceState.asStateFlow()

  private val _latestWristEvent = MutableStateFlow<ChaosEyeLiveEvent?>(null)
  val latestWristEvent: StateFlow<ChaosEyeLiveEvent?> = _latestWristEvent.asStateFlow()

  val auditEntries: StateFlow<List<TriageAuditEntity>> = auditDao.observeRecent()
    .map { list -> list.distinctBy { it.id } }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

  init {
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
      val result = withContext(Dispatchers.Default) {
        firewallEngine.scan(snapshot.inputText, snapshot.boundary, firewallSession)
      }
      val ruleIds: Set<RuleId> = when (result) {
        is FirewallResult.CleanResult -> result.appliedTransforms
        is FirewallResult.ScrubbedResult -> result.ruleIds
        is FirewallResult.BlockedResult -> result.ruleIds
      }
      val notes = ruleIds.map { PlainEnglishExplainer.explainRule(it) }
      _firewallState.update { it.copy(result = result, notes = notes) }

      val (verdictLabel, spanCount, safeTextForHash) = when (result) {
        is FirewallResult.CleanResult -> Triple("CLEAN", 0, result.normalizedText)
        is FirewallResult.ScrubbedResult -> Triple("SCRUBBED", result.spans.size, result.scrubbedText)
        is FirewallResult.BlockedResult -> Triple("BLOCKED", result.spanOffsets.size, "BLOCKED:${result.ruleIds.joinToString()}")
      }
      withContext(Dispatchers.IO) {
        auditDao.insert(
          TriageAuditEntity(
            timestampEpochMs = System.currentTimeMillis(),
            actionType = "FIREWALL",
            boundaryName = snapshot.boundary.name,
            verdictType = verdictLabel,
            ruleIdsCsv = ruleIds.joinToString(",") { it.name },
            spanCount = spanCount,
            postScrubSha256 = AuditHashUtil.sha256Hex(safeTextForHash)
          )
        )
      }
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
      val computed = withContext(Dispatchers.Default) {
        var traceToParse = snapshot.traceInput
        var scrubRules: Set<RuleId> = emptySet()
        var scrubbedPreview: String? = null

        if (snapshot.scrubBeforeRetrace) {
          when (val scrub = firewallEngine.scan(snapshot.traceInput, TrustBoundary.LOCAL_TRIAGE)) {
            is FirewallResult.ScrubbedResult -> {
              traceToParse = scrub.scrubbedText
              scrubRules = scrub.ruleIds
              scrubbedPreview = scrub.scrubbedText
            }
            is FirewallResult.CleanResult -> {
              traceToParse = scrub.normalizedText
              scrubRules = scrub.appliedTransforms
            }
            is FirewallResult.BlockedResult -> {
              // Fail-closed: do not pass unscrubbed text to retracer if firewall panicked
              traceToParse = ""
              scrubRules = scrub.ruleIds
              scrubbedPreview = "[BLOCKED_BY_FIREWALL]"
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

        Triple(
          Triple(scrubbedPreview, scrubRules, result),
          indexed,
          PlainEnglishExplainer.summarizeRetrace(result)
        )
      }

      val (meta, indexed, summary) = computed
      val (scrubbedPreview, scrubRules, result) = meta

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
        auditDao.insert(
          TriageAuditEntity(
            timestampEpochMs = System.currentTimeMillis(),
            actionType = "RETRACE",
            boundaryName = if (snapshot.scrubBeforeRetrace) "LOCAL_TRIAGE" else "RAW",
            verdictType = if (result.warnings.isEmpty()) "RETRACED" else result.warnings.joinToString(","),
            ruleIdsCsv = scrubRules.joinToString(",") { it.name },
            spanCount = result.frames.size,
            postScrubSha256 = AuditHashUtil.sha256Hex(
              indexed.joinToString("\n") { it.frame.formatStackLine() }
            )
          )
        )
      }
    }
  }

  fun clearAuditLog() {
    viewModelScope.launch(Dispatchers.IO) {
      auditDao.clearAll()
    }
  }
}

object DemoFixtures {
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
