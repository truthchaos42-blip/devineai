package com.devineai.zerophitriage.domain

import android.os.SystemClock
import com.devineai.core.firewall.FirewallEngine
import com.devineai.core.firewall.FirewallResult
import com.devineai.core.firewall.TrustBoundary
import com.devineai.core.verifier.ClinicalSeverityTier
import com.devineai.core.verifier.ClinicalTriageVerifier
import com.devineai.core.verifier.ClinicalVerifierCode
import com.devineai.zerophitriage.data.AuditChainVerifier
import com.devineai.zerophitriage.data.TriageAuditDao
import com.devineai.zerophitriage.data.TriageAuditEntity
import com.devineai.zerophitriage.security.AuditHmacSigner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

/**
 * Hardened Zero-PHI On-Device Clinical Triage Orchestrator.
 *
 * Defense-in-depth pipeline:
 * - Gate 0: Hard pre-regex 2,000-character length cap (`MAX_INPUT_CHARS`) preventing ReDoS and
 *   silent Gemini Nano context truncation, with deterministic off-main-thread execution.
 * - Gate 1: Pre-AI Deterministic Zero-PHI Firewall (`:core-firewall` on `EGRESS_EXTERNAL` fail-closed
 *   mode) running on `computeDispatcher` (`Dispatchers.Default`).
 * - Gate 2a: Direct ML Kit GenAI Decisions API (`genai-decision`) single-pass routing with calibrated
 *   confidence gate (`decisionConfidenceThreshold = 0.75f`). Sub-threshold predictions route directly
 *   to [TriageOutcome.RequiresHumanReview] without generative guessing.
 * - Gate 2b: Direct ML Kit GenAI Prompt API (`genai-prompt` + KSP `@Generable` schema + Prefix Caching)
 *   invoked only for `CRITICAL` and `ACTION_REQUIRED` notes.
 * - Gate 3a: Post-AI Bidirectional `:core-firewall` scan on `summary` and `suggestedAction` to block
 *   any reconstructed or hallucinated PHI before UI/export.
 * - Gate 3b: Post-AI `:core-verifier` (`ClinicalTriageVerifier`) enforcing room/wing retention, exact
 *   numeric vitals/dosages, negation-scope polarity fidelity, and clinical severity floor.
 * - Gate 4: Non-cancellable tamper-evident Room v2 audit persistence using Keystore `HMAC-SHA256`
 *   row chaining and closed enum codes (zero raw text, zero `Exception.message` substrings, and full
 *   `CancellationException` audit tracking).
 */
class ZeroPhiTriageOrchestrator(
  private val firewallEngine: FirewallEngine,
  private val aiClient: OnDeviceClinicalAiClient,
  private val auditDao: TriageAuditDao,
  private val hmacSigner: AuditHmacSigner,
  private val decisionConfidenceThreshold: Float = DEFAULT_CONFIDENCE_THRESHOLD,
  private val maxInputChars: Int = ClinicalTriageVerifier.DEFAULT_MAX_INPUT_CHARS,
  private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockEpochMs: () -> Long = System::currentTimeMillis,
  private val elapsedRealtimeMs: () -> Long = SystemClock::elapsedRealtime
) {

  suspend fun execute(rawInput: String): TriageOutcome {
    val startMs = elapsedRealtimeMs()
    val trimmedInput = rawInput.trim()

    if (trimmedInput.isEmpty()) {
      val elapsed = (elapsedRealtimeMs() - startMs).coerceAtLeast(0L)
      val emptyHmac = AuditChainVerifier.computeInputHmac("AI_TRIAGE_EMPTY", "EMPTY", hmacSigner)
      val auditId = persistChainedAudit(
        TriageAuditEntity(
          timestampEpochMs = clockEpochMs(),
          actionType = ACTION_AI_TRIAGE,
          boundaryName = TrustBoundary.EGRESS_EXTERNAL.name,
          verdictType = EngineErrorCode.INPUT_BLANK.name,
          ruleIdsCsv = "",
          spanCount = 0,
          postScrubSha256 = emptyHmac,
          firewallVerdict = FirewallVerdict.BLOCKED_PRE_AI.name,
          verifierVerdict = VerifierVerdict.SKIPPED.name,
          engineStatus = EngineStatus.NOT_INVOKED.name,
          executionSource = ExecutionSource.BLOCKED_PRE_AI.name,
          failureCode = EngineErrorCode.INPUT_BLANK.name,
          latencyMs = elapsed
        )
      )
      return TriageOutcome.EngineUnavailable(
        errorCode = EngineErrorCode.INPUT_BLANK,
        readinessState = AiReadinessState.UNAVAILABLE,
        latencyMs = elapsed,
        auditId = auditId
      )
    }

    // Gate 0: Enforce 2,000-character pre-regex input cap before running any regex pass
    if (trimmedInput.length > maxInputChars) {
      val elapsed = (elapsedRealtimeMs() - startMs).coerceAtLeast(0L)
      val boundedTagHmac = AuditChainVerifier.computeInputHmac(
        "AI_TRIAGE_OVERSIZED",
        "LEN:${trimmedInput.length}",
        hmacSigner
      )
      val auditId = persistChainedAudit(
        TriageAuditEntity(
          timestampEpochMs = clockEpochMs(),
          actionType = ACTION_AI_TRIAGE,
          boundaryName = TrustBoundary.EGRESS_EXTERNAL.name,
          verdictType = ClinicalVerifierCode.INPUT_TOO_LARGE.name,
          ruleIdsCsv = "PAYLOAD_TOO_LARGE",
          spanCount = 0,
          postScrubSha256 = boundedTagHmac,
          firewallVerdict = FirewallVerdict.BLOCKED_PRE_AI.name,
          verifierVerdict = VerifierVerdict.SKIPPED.name,
          engineStatus = EngineStatus.NOT_INVOKED.name,
          executionSource = ExecutionSource.BLOCKED_PRE_AI.name,
          failureCode = EngineErrorCode.INPUT_TOO_LARGE.name,
          latencyMs = elapsed
        )
      )
      return TriageOutcome.BlockedByVerifier(
        code = ClinicalVerifierCode.INPUT_TOO_LARGE,
        safeToken = "MAX_${maxInputChars}_CHARS",
        latencyMs = elapsed,
        auditId = auditId
      )
    }

    // Gate 1: Deterministic Pre-AI Zero-PHI Firewall on Dispatchers.Default (never Main thread)
    val preAiScan = withContext(computeDispatcher) {
      firewallEngine.scan(trimmedInput, TrustBoundary.EGRESS_EXTERNAL)
    }

    when (preAiScan) {
      is FirewallResult.BlockedResult -> {
        val elapsed = (elapsedRealtimeMs() - startMs).coerceAtLeast(0L)
        val sortedRules = preAiScan.ruleIds.map { it.name }.sorted()
        // Never hash raw PHI text directly: HMAC only the deterministic rule+offset fingerprint on blocked PHI
        val blockedFingerprintHmac = AuditChainVerifier.computeInputHmac(
          "PRE_AI_BLOCKED",
          "${sortedRules.joinToString(",")}|SPANS:${preAiScan.spanOffsets.size}",
          hmacSigner
        )
        val auditId = persistChainedAudit(
          TriageAuditEntity(
            timestampEpochMs = clockEpochMs(),
            actionType = ACTION_AI_TRIAGE,
            boundaryName = TrustBoundary.EGRESS_EXTERNAL.name,
            verdictType = FirewallVerdict.BLOCKED_PRE_AI.name,
            ruleIdsCsv = sortedRules.joinToString(","),
            spanCount = preAiScan.spanOffsets.size,
            postScrubSha256 = blockedFingerprintHmac,
            firewallVerdict = FirewallVerdict.BLOCKED_PRE_AI.name,
            verifierVerdict = VerifierVerdict.SKIPPED.name,
            engineStatus = EngineStatus.NOT_INVOKED.name,
            executionSource = ExecutionSource.BLOCKED_PRE_AI.name,
            failureCode = sortedRules.firstOrNull() ?: "PHI_BLOCKED",
            latencyMs = elapsed
          )
        )
        return TriageOutcome.BlockedByPreAiFirewall(
          ruleIds = preAiScan.ruleIds,
          latencyMs = elapsed,
          auditId = auditId
        )
      }

      is FirewallResult.ScrubbedResult,
      is FirewallResult.CleanResult -> {
        val sanitizedText = when (preAiScan) {
          is FirewallResult.CleanResult -> preAiScan.normalizedText
          is FirewallResult.ScrubbedResult -> preAiScan.scrubbedText
          is FirewallResult.BlockedResult -> error("Unreachable")
        }
        val appliedRules = when (preAiScan) {
          is FirewallResult.CleanResult -> preAiScan.appliedTransforms
          is FirewallResult.ScrubbedResult -> preAiScan.ruleIds
          is FirewallResult.BlockedResult -> emptySet()
        }
        val fwVerdict = if (preAiScan is FirewallResult.ScrubbedResult) {
          FirewallVerdict.SCRUBBED
        } else {
          FirewallVerdict.PASSED
        }
        val sanitizedHmac = withContext(computeDispatcher) {
          AuditChainVerifier.computeInputHmac("SANITIZED_NOTE", sanitizedText, hmacSigner)
        }

        try {
          // Gate 2: Check AICore readiness state before Binder IPC execution
          val readiness = aiClient.checkReadiness()
          if (readiness != AiReadinessState.AVAILABLE) {
            val elapsed = (elapsedRealtimeMs() - startMs).coerceAtLeast(0L)
            val errCode = when (readiness) {
              AiReadinessState.DOWNLOADABLE -> EngineErrorCode.FEATURE_DOWNLOADABLE
              AiReadinessState.DOWNLOADING -> EngineErrorCode.FEATURE_DOWNLOADING
              else -> EngineErrorCode.FEATURE_UNAVAILABLE
            }
            val auditId = persistChainedAudit(
              TriageAuditEntity(
                timestampEpochMs = clockEpochMs(),
                actionType = ACTION_AI_TRIAGE,
                boundaryName = TrustBoundary.EGRESS_EXTERNAL.name,
                verdictType = EngineStatus.UNAVAILABLE.name,
                ruleIdsCsv = appliedRules.joinToString(",") { it.name },
                spanCount = 0,
                postScrubSha256 = sanitizedHmac,
                firewallVerdict = fwVerdict.name,
                verifierVerdict = VerifierVerdict.SKIPPED.name,
                engineStatus = EngineStatus.UNAVAILABLE.name,
                executionSource = ExecutionSource.LOCAL_MODEL_UNAVAILABLE.name,
                failureCode = errCode.name,
                latencyMs = elapsed
              )
            )
            return TriageOutcome.EngineUnavailable(
              errorCode = errCode,
              readinessState = readiness,
              latencyMs = elapsed,
              auditId = auditId
            )
          }

          // Gate 2a: ML Kit Decisions API single-pass routing + confidence threshold
          val decision = aiClient.routeDecision(sanitizedText)
          if (decision.category == TriageCategory.REQUIRES_HUMAN_REVIEW ||
            decision.confidence < decisionConfidenceThreshold
          ) {
            val elapsed = (elapsedRealtimeMs() - startMs).coerceAtLeast(0L)
            val auditId = persistChainedAudit(
              TriageAuditEntity(
                timestampEpochMs = clockEpochMs(),
                actionType = ACTION_AI_TRIAGE,
                boundaryName = TrustBoundary.EGRESS_EXTERNAL.name,
                verdictType = EngineStatus.LOW_CONFIDENCE_REVIEW.name,
                ruleIdsCsv = appliedRules.joinToString(",") { it.name },
                spanCount = 0,
                postScrubSha256 = sanitizedHmac,
                firewallVerdict = fwVerdict.name,
                verifierVerdict = VerifierVerdict.SKIPPED.name,
                engineStatus = EngineStatus.LOW_CONFIDENCE_REVIEW.name,
                executionSource = ExecutionSource.ON_DEVICE_MLKIT_DECISION.name,
                triageCategory = TriageCategory.REQUIRES_HUMAN_REVIEW.name,
                decisionConfidence = decision.confidence,
                latencyMs = elapsed
              )
            )
            return TriageOutcome.RequiresHumanReview(
              tentativeCategory = decision.category,
              confidence = decision.confidence,
              sanitizedNote = sanitizedText,
              latencyMs = elapsed,
              auditId = auditId
            )
          }

          // Gate 2b: Only invoke generative token decoding for CRITICAL / ACTION_REQUIRED;
          // high-confidence INFO / SPAM skips generative decode overhead.
          val triageResult: TriageResult = if (
            decision.category == TriageCategory.CRITICAL ||
              decision.category == TriageCategory.ACTION_REQUIRED
          ) {
            val generated = aiClient.extractClinicalSummary(sanitizedText, decision.category)
            TriageResult(
              category = decision.category,
              summary = generated.summary.trim(),
              suggestedAction = generated.suggestedAction.trim().ifEmpty { null },
              decisionConfidence = decision.confidence,
              executionSource = ExecutionSource.ON_DEVICE_MLKIT_PROMPT
            )
          } else {
            TriageResult(
              category = decision.category,
              summary = sanitizedText,
              suggestedAction = null,
              decisionConfidence = decision.confidence,
              executionSource = ExecutionSource.ON_DEVICE_MLKIT_DECISION
            )
          }

          val elapsed = (elapsedRealtimeMs() - startMs).coerceAtLeast(0L)

          // Gate 3a: Bidirectional Post-AI Firewall Check (blocks hallucinated/reconstructed PHI!)
          val combinedOutput = buildString {
            append(triageResult.summary)
            if (!triageResult.suggestedAction.isNullOrBlank()) {
              append('\n')
              append(triageResult.suggestedAction)
            }
          }
          val postAiFirewall = withContext(computeDispatcher) {
            firewallEngine.scan(combinedOutput, TrustBoundary.EGRESS_EXTERNAL)
          }
          if (postAiFirewall is FirewallResult.BlockedResult) {
            val blockedRules = postAiFirewall.ruleIds.map { it.name }.sorted()
            val auditId = persistChainedAudit(
              TriageAuditEntity(
                timestampEpochMs = clockEpochMs(),
                actionType = ACTION_AI_TRIAGE,
                boundaryName = TrustBoundary.EGRESS_EXTERNAL.name,
                verdictType = FirewallVerdict.BLOCKED_POST_AI.name,
                ruleIdsCsv = blockedRules.joinToString(","),
                spanCount = postAiFirewall.spanOffsets.size,
                postScrubSha256 = sanitizedHmac,
                firewallVerdict = FirewallVerdict.BLOCKED_POST_AI.name,
                verifierVerdict = VerifierVerdict.SKIPPED.name,
                engineStatus = EngineStatus.SUCCESS.name,
                executionSource = ExecutionSource.BLOCKED_POST_AI.name,
                triageCategory = triageResult.category.name,
                decisionConfidence = triageResult.decisionConfidence,
                failureCode = blockedRules.firstOrNull() ?: "POST_AI_PHI_LEAK",
                latencyMs = elapsed
              )
            )
            return TriageOutcome.BlockedByPostAiFirewall(
              ruleIds = postAiFirewall.ruleIds,
              latencyMs = elapsed,
              auditId = auditId
            )
          }

          // Gate 3b: Deterministic Post-AI Clinical Completeness & Negation Verifier (:core-verifier)
          val clinicalVerification = withContext(computeDispatcher) {
            ClinicalTriageVerifier.verify(
              sanitizedInput = sanitizedText,
              severity = mapToClinicalSeverity(triageResult.category),
              summary = triageResult.summary,
              suggestedAction = triageResult.suggestedAction,
              maxInputChars = maxInputChars
            )
          }

          if (!clinicalVerification.passed) {
            val auditId = persistChainedAudit(
              TriageAuditEntity(
                timestampEpochMs = clockEpochMs(),
                actionType = ACTION_AI_TRIAGE,
                boundaryName = TrustBoundary.EGRESS_EXTERNAL.name,
                verdictType = VerifierVerdict.FAILED.name,
                ruleIdsCsv = appliedRules.joinToString(",") { it.name },
                spanCount = 0,
                postScrubSha256 = sanitizedHmac,
                firewallVerdict = fwVerdict.name,
                verifierVerdict = VerifierVerdict.FAILED.name,
                engineStatus = EngineStatus.SUCCESS.name,
                executionSource = triageResult.executionSource.name,
                triageCategory = triageResult.category.name,
                decisionConfidence = triageResult.decisionConfidence,
                failureCode = clinicalVerification.code.name,
                latencyMs = elapsed
              )
            )
            return TriageOutcome.BlockedByVerifier(
              code = clinicalVerification.code,
              safeToken = clinicalVerification.safeAuditToken,
              latencyMs = elapsed,
              auditId = auditId
            )
          }

          val auditId = persistChainedAudit(
            TriageAuditEntity(
              timestampEpochMs = clockEpochMs(),
              actionType = ACTION_AI_TRIAGE,
              boundaryName = TrustBoundary.EGRESS_EXTERNAL.name,
              verdictType = VerifierVerdict.PASSED.name,
              ruleIdsCsv = appliedRules.joinToString(",") { it.name },
              spanCount = 0,
              postScrubSha256 = sanitizedHmac,
              firewallVerdict = fwVerdict.name,
              verifierVerdict = VerifierVerdict.PASSED.name,
              engineStatus = EngineStatus.SUCCESS.name,
              executionSource = triageResult.executionSource.name,
              triageCategory = triageResult.category.name,
              decisionConfidence = triageResult.decisionConfidence,
              failureCode = null,
              latencyMs = elapsed
            )
          )
          return TriageOutcome.Success(
            result = triageResult,
            latencyMs = elapsed,
            auditId = auditId
          )
        } catch (ce: CancellationException) {
          // Track aborted/cancelled runs in compliance logs before propagating CancellationException
          val elapsed = (elapsedRealtimeMs() - startMs).coerceAtLeast(0L)
          persistChainedAudit(
            TriageAuditEntity(
              timestampEpochMs = clockEpochMs(),
              actionType = ACTION_AI_TRIAGE,
              boundaryName = TrustBoundary.EGRESS_EXTERNAL.name,
              verdictType = EngineStatus.CANCELLED.name,
              ruleIdsCsv = appliedRules.joinToString(",") { it.name },
              spanCount = 0,
              postScrubSha256 = sanitizedHmac,
              firewallVerdict = fwVerdict.name,
              verifierVerdict = VerifierVerdict.SKIPPED.name,
              engineStatus = EngineStatus.CANCELLED.name,
              executionSource = ExecutionSource.LOCAL_MODEL_UNAVAILABLE.name,
              failureCode = EngineErrorCode.COROUTINE_CANCELLED.name,
              latencyMs = elapsed
            )
          )
          throw ce
        } catch (t: Exception) {
          // NEVER write raw t.message to SQLite — map strictly to closed EngineErrorCode enum!
          val elapsed = (elapsedRealtimeMs() - startMs).coerceAtLeast(0L)
          val errorCode = classifyExceptionSafely(t)
          val auditId = persistChainedAudit(
            TriageAuditEntity(
              timestampEpochMs = clockEpochMs(),
              actionType = ACTION_AI_TRIAGE,
              boundaryName = TrustBoundary.EGRESS_EXTERNAL.name,
              verdictType = EngineStatus.ERROR.name,
              ruleIdsCsv = appliedRules.joinToString(",") { it.name },
              spanCount = 0,
              postScrubSha256 = sanitizedHmac,
              firewallVerdict = fwVerdict.name,
              verifierVerdict = VerifierVerdict.SKIPPED.name,
              engineStatus = EngineStatus.ERROR.name,
              executionSource = ExecutionSource.LOCAL_MODEL_UNAVAILABLE.name,
              failureCode = errorCode.name,
              latencyMs = elapsed
            )
          )
          return TriageOutcome.EngineUnavailable(
            errorCode = errorCode,
            readinessState = AiReadinessState.UNAVAILABLE,
            latencyMs = elapsed,
            auditId = auditId
          )
        }
      }
    }
  }

  private suspend fun persistChainedAudit(draft: TriageAuditEntity): Long =
    withContext(NonCancellable + ioDispatcher) {
      auditDao.appendChained(draft, hmacSigner)
    }

  private fun classifyExceptionSafely(t: Exception): EngineErrorCode = when {
    t is MlKitOnDeviceTriageAdapter.EmptyCandidateException -> EngineErrorCode.EMPTY_MODEL_CANDIDATE
    t is SerializationException || t::class.java.simpleName.contains("Json", ignoreCase = true) ||
      t::class.java.simpleName.contains("Schema", ignoreCase = true) ->
      EngineErrorCode.SCHEMA_DECODE_FAILURE
    else -> EngineErrorCode.AICORE_INFERENCE_EXCEPTION
  }

  private fun mapToClinicalSeverity(category: TriageCategory): ClinicalSeverityTier = when (category) {
    TriageCategory.CRITICAL -> ClinicalSeverityTier.CRITICAL
    TriageCategory.ACTION_REQUIRED -> ClinicalSeverityTier.ACTION_REQUIRED
    TriageCategory.INFO -> ClinicalSeverityTier.INFO
    TriageCategory.SPAM -> ClinicalSeverityTier.SPAM
    TriageCategory.REQUIRES_HUMAN_REVIEW -> ClinicalSeverityTier.REQUIRES_HUMAN_REVIEW
  }

  companion object {
    const val ACTION_AI_TRIAGE = "AI_TRIAGE"
    const val DEFAULT_CONFIDENCE_THRESHOLD = 0.75f
  }
}
