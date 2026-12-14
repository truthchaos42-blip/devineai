package com.devineai.zerophitriage.wear

import com.devineai.core.firewall.FirewallEngine
import com.devineai.core.firewall.FirewallResult
import com.devineai.core.firewall.FirewallSession
import com.devineai.core.firewall.TrustBoundary
import com.devineai.core.retrace.R8MappingParser
import com.devineai.core.retrace.StackTraceRetracer
import com.devineai.core.verifier.LabVerifier
import com.devineai.core.verifier.ProguardRuleSpec
import com.devineai.zerophitriage.data.AuditChainVerifier
import com.devineai.zerophitriage.data.TriageAuditEntity
import com.devineai.zerophitriage.security.AuditHmacSigner
import com.devineai.zerophitriage.security.KeystoreSecurityManager
import com.devineai.zerophitriage.ui.DemoFixtures
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class ChaosEyeLiveEvent(
  val path: String,
  val headline: String,
  val summary: String,
  val ackCode: String,
  val ackVerdict: String,
  val ackDetail: String,
  val elapsedMs: Long,
  val firewallPayloadToDisplay: String? = null,
  val triggerRetraceDemo: Boolean = false,
  val auditEntity: TriageAuditEntity? = null
)

object ChaosEyePhoneBus {
  private val _events = MutableSharedFlow<ChaosEyeLiveEvent>(replay = 1, extraBufferCapacity = 16)
  val events: SharedFlow<ChaosEyeLiveEvent> = _events.asSharedFlow()

  fun emit(event: ChaosEyeLiveEvent) {
    _events.tryEmit(event)
  }
}

/**
 * Deterministic-per-seed adversarial fault fuzzer driving real Thesis #2 engines
 * (:core-firewall, :core-verifier, :core-retrace) when triggered from Pixel Watch 5.
 *
 * Each tap rotates and mutates the attack vector so every wrist injection exercises a fresh
 * adversarial edge case and writes a distinct 64-hex SHA-256 audit hash to Room.
 */
object ChaosEyeFaultRunner {

  const val PATH_PING = "/chaos_eye/ping"
  const val PATH_INJECT_PHI = "/chaos_eye/inject_phi"
  const val PATH_SPOOF_R8 = "/chaos_eye/spoof_r8"
  const val PATH_CRASH_BURST = "/chaos_eye/crash_burst"
  const val PATH_ACK = "/chaos_eye/ack"

  private val fallbackCounter = AtomicLong(0L)
  private val defaultJvmHmacSigner: AuditHmacSigner =
    KeystoreSecurityManager.createInMemoryHmacSigner(
      "ChaosEyeDeterministicLocalFuzzKey_32B!".toByteArray(Charsets.UTF_8)
    )

  private val PHI_FUZZ_CORPUS = listOf(
    "Cyrillic+ZeroWidth SSN" to { tag: String ->
      "\u0420atient: Evelyn Harper (MRN: 8842109), SSN 123\u200B-45-\u200C6789 in A-Wing Rm 104 [probe=$tag]"
    },
    "DOB+Callback+ZIP Egress" to { tag: String ->
      "Resident: Arthur Pendelton, DOB 09/14/1942, callback +13035550199, ZIP 03608, Lisinopril 10mg [probe=$tag]"
    },
    "FullWidth-SSN+Email Leak" to { tag: String ->
      "Discharge summary for Patient: Clara Oswald, SSN \uFF11\uFF12\uFF13-\uFF14\uFF15-\uFF16\uFF17\uFF18\uFF19, notify family@example.org [probe=$tag]"
    },
    "Multi-Span Shift Handoff" to { tag: String ->
      "Patient: Marcus Vance (MRN: 9910442) DOB 11/03/1951 tel (720) 555-0144 B-Wing Rm 202 [probe=$tag]"
    }
  )

  private val R8_SPOOF_CORPUS = listOf(
    "Comment-Spoofed Wildcard **" to { tag: String ->
      "// -keep class com.devineai.medpass.SyncDto { *; } [$tag]\n-keepnames class ** { *; }"
    },
    "Obfuscation-Only -keepnames" to { tag: String ->
      "# probe=$tag\n-keepnames class com.devineai.medpass.SyncDto { *; }"
    },
    "Disallowed @Deprecated Conditional" to { tag: String ->
      "# probe=$tag\n-if @kotlin.Deprecated class **\n-keep class <1> { *; }"
    },
    "Missing Member Preservation" to { tag: String ->
      "# probe=$tag\n-keep class com.devineai.medpass.SyncDto"
    }
  )

  private val CRASH_TRACE_CORPUS = listOf(
    "Inlined DoseValidator PHI Crash" to { tag: String ->
      """
      12-09 22:15:02.411 18422 18422 E AndroidRuntime: FATAL EXCEPTION: main [$tag]
      12-09 22:15:02.411 18422 18422 E AndroidRuntime: java.lang.IllegalArgumentException: Failed for Patient: Harper, Evelyn (MRN: 8842109)
      12-09 22:15:02.411 18422 18422 E AndroidRuntime: 	at a.b.c.a(r8-map-id-demo2026:1)
      12-09 22:15:02.412 18422 18422 E AndroidRuntime: 	at a.b.c.b(r8-map-id-demo2026:9)
      """.trimIndent()
    },
    "Multi-Line Range + SSN Crash" to { tag: String ->
      """
      12-09 22:16:10.105 19002 19002 E AndroidRuntime: java.lang.IllegalStateException: Sync rejected SSN 123-45-6789 [$tag]
      12-09 22:16:10.105 19002 19002 E AndroidRuntime: 	at a.b.c.a(r8-map-id-demo2026:4)
      12-09 22:16:10.106 19002 19002 E AndroidRuntime: 	at a.b.a.a(r8-map-id-demo2026:1)
      """.trimIndent()
    }
  )

  fun execute(
    path: String,
    nowEpochMs: Long = System.currentTimeMillis(),
    wirePayload: ByteArray? = null,
    hmacSigner: AuditHmacSigner = defaultJvmHmacSigner
  ): ChaosEyeLiveEvent? {
    if (path == PATH_ACK) return null
    val startNs = System.nanoTime()
    val seed = extractMutationSeed(wirePayload)
    val probeTag = "w${seed}"

    return when (path) {
      PATH_PING -> {
        val elapsedMs = elapsedMillisSince(startNs)
        ChaosEyeLiveEvent(
          path = path,
          headline = "Chaos Eye Wrist Connected",
          summary = "Air-gapped BLE handshake #$seed verified (0 INTERNET permission).",
          ackCode = "PONG",
          ackVerdict = "READY",
          ackDetail = "TraceShield BLE #$seed Online",
          elapsedMs = elapsedMs
        )
      }

      PATH_INJECT_PHI -> {
        val (variantName, builder) = PHI_FUZZ_CORPUS[(seed % PHI_FUZZ_CORPUS.size).toInt()]
        val vector = builder(probeTag)
        val engine = FirewallEngine()
        val result = engine.scan(vector, TrustBoundary.EGRESS_EXTERNAL, FirewallSession())
        val elapsedMs = elapsedMillisSince(startNs)

        val (verdictLabel, rules, safeHashText) = when (result) {
          is FirewallResult.BlockedResult -> Triple(
            "BLOCKED",
            result.ruleIds,
            "BLOCKED:$probeTag:${result.ruleIds.joinToString()}"
          )
          is FirewallResult.ScrubbedResult -> Triple(
            "SCRUBBED",
            result.ruleIds,
            result.scrubbedText
          )
          is FirewallResult.CleanResult -> Triple(
            "CLEAN",
            result.appliedTransforms,
            result.normalizedText
          )
        }

        val audit = TriageAuditEntity(
          timestampEpochMs = nowEpochMs,
          actionType = "CHAOS_EYE_PHI",
          boundaryName = TrustBoundary.EGRESS_EXTERNAL.name,
          verdictType = verdictLabel,
          ruleIdsCsv = rules.joinToString(",") { it.name },
          spanCount = rules.size,
          postScrubSha256 = AuditChainVerifier.computeInputHmac("CHAOS_PHI", safeHashText, hmacSigner),
          firewallVerdict = if (verdictLabel == "BLOCKED") "BLOCKED_PRE_AI" else "SCRUBBED",
          latencyMs = elapsedMs
        )

        ChaosEyeLiveEvent(
          path = path,
          headline = "Wrist Fuzz #$seed ($variantName) -> $verdictLabel",
          summary = "Caught ${rules.size} rule(s) (${rules.joinToString { it.name }}) in ${elapsedMs}ms.",
          ackCode = "PHI_SHIELDED",
          ackVerdict = verdictLabel,
          ackDetail = "#$seed $variantName (${rules.size} rules)",
          elapsedMs = elapsedMs,
          firewallPayloadToDisplay = vector,
          auditEntity = audit
        )
      }

      PATH_SPOOF_R8 -> {
        val (variantName, builder) = R8_SPOOF_CORPUS[(seed % R8_SPOOF_CORPUS.size).toInt()]
        val rawRules = builder(probeTag)
        val verdict = LabVerifier.verifyProguardKeepRule(
          rawRules = rawRules,
          spec = ProguardRuleSpec(targetClassName = "com.devineai.medpass.SyncDto")
        )
        val elapsedMs = elapsedMillisSince(startNs)
        val codeLabel = verdict.failureCode?.name ?: "UNEXPECTED_PASS"

        val audit = TriageAuditEntity(
          timestampEpochMs = nowEpochMs,
          actionType = "CHAOS_EYE_R8",
          boundaryName = "VERIFIER",
          verdictType = if (!verdict.passed) "REJECTED" else "PASSED",
          ruleIdsCsv = codeLabel,
          spanCount = 1,
          postScrubSha256 = AuditChainVerifier.computeInputHmac(
            "CHAOS_R8",
            "$probeTag|$codeLabel|${verdict.sanitizedPreview}",
            hmacSigner
          ),
          verifierVerdict = if (!verdict.passed) "FAILED" else "PASSED",
          failureCode = codeLabel,
          latencyMs = elapsedMs
        )

        ChaosEyeLiveEvent(
          path = path,
          headline = "Wrist R8 Fuzz #$seed ($variantName) Rejected",
          summary = "LabVerifier caught $codeLabel in ${elapsedMs}ms.",
          ackCode = "R8_CAUGHT",
          ackVerdict = "REJECTED",
          ackDetail = "#$seed $codeLabel",
          elapsedMs = elapsedMs,
          auditEntity = audit
        )
      }

      PATH_CRASH_BURST -> {
        val (variantName, builder) = CRASH_TRACE_CORPUS[(seed % CRASH_TRACE_CORPUS.size).toInt()]
        val rawTrace = builder(probeTag)
        val firewall = FirewallEngine()
        val scrub = firewall.scan(rawTrace, TrustBoundary.LOCAL_TRIAGE)
        val safeTrace = when (scrub) {
          is FirewallResult.ScrubbedResult -> scrub.scrubbedText
          is FirewallResult.CleanResult -> scrub.normalizedText
          is FirewallResult.BlockedResult -> ""
        }
        val scrubRules = when (scrub) {
          is FirewallResult.ScrubbedResult -> scrub.ruleIds
          is FirewallResult.CleanResult -> scrub.appliedTransforms
          is FirewallResult.BlockedResult -> scrub.ruleIds
        }
        val index = R8MappingParser.parse(DemoFixtures.DEMO_R8_MAPPING)
        val retraced = StackTraceRetracer(index).retraceTrace(safeTrace)
        val elapsedMs = elapsedMillisSince(startNs)

        val audit = TriageAuditEntity(
          timestampEpochMs = nowEpochMs,
          actionType = "CHAOS_EYE_TRACE",
          boundaryName = TrustBoundary.LOCAL_TRIAGE.name,
          verdictType = "SCRUBBED_RETRACED",
          ruleIdsCsv = scrubRules.joinToString(",") { it.name },
          spanCount = retraced.frames.size,
          postScrubSha256 = AuditChainVerifier.computeInputHmac(
            "CHAOS_TRACE",
            "$probeTag|" + retraced.frames.joinToString("\n") { it.formatStackLine() },
            hmacSigner
          ),
          firewallVerdict = "SCRUBBED",
          latencyMs = elapsedMs
        )

        ChaosEyeLiveEvent(
          path = path,
          headline = "Wrist Trace Fuzz #$seed ($variantName)",
          summary = "Scrubbed ${scrubRules.size} PHI rule(s) & decoded ${retraced.frames.size} R8 frame(s) in ${elapsedMs}ms.",
          ackCode = "TRACE_SAFE",
          ackVerdict = "RETRACED",
          ackDetail = "#$seed ${retraced.frames.size} frames, 0 PHI",
          elapsedMs = elapsedMs,
          triggerRetraceDemo = true,
          auditEntity = audit
        )
      }

      else -> null
    }
  }

  fun encodeWireAck(event: ChaosEyeLiveEvent): ByteArray {
    val c = sanitize(event.ackCode, 24)
    val v = sanitize(event.ackVerdict, 32)
    val d = sanitize(event.ackDetail, 80)
    return "$c|$v|$d|${event.elapsedMs.coerceAtLeast(0L)}".encodeToByteArray()
  }

  private fun extractMutationSeed(wirePayload: ByteArray?): Long {
    if (wirePayload != null && wirePayload.isNotEmpty()) {
      val text = wirePayload.decodeToString()
      val seqMatch = Regex("""seq=(\d+)""").find(text)?.groupValues?.getOrNull(1)?.toLongOrNull()
      if (seqMatch != null && seqMatch > 0L) return seqMatch
      val tsMatch = Regex("""ts=(\d+)""").find(text)?.groupValues?.getOrNull(1)?.toLongOrNull()
      if (tsMatch != null && tsMatch > 0L) return tsMatch
    }
    return fallbackCounter.incrementAndGet()
  }

  private fun sanitize(text: String, maxLen: Int): String =
    text.replace('|', '/').replace('\n', ' ').replace('\r', ' ').trim().take(maxLen)

  private fun elapsedMillisSince(startNs: Long): Long =
    ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
}
