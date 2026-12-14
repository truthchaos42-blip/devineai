package com.devineai.zerophitriage.domain

import com.devineai.core.firewall.RuleId
import com.devineai.core.verifier.ClinicalVerifierCode
import com.google.mlkit.genai.schema.annotations.Generable
import com.google.mlkit.genai.schema.annotations.Guide

/**
 * KSP-compiled constrained decoding schema for ML Kit GenAI Prompt API (`genai-prompt:1.0.0`).
 *
 * Security invariant: `executionSource` is intentionally omitted from the LLM schema — provenance
 * is stamped exclusively by the runtime adapter (`ExecutionSource`).
 */
@Generable(
  description = "Anonymized clinical shift triage summary and follow-up action preserving exact locations, vitals, dosages, and negation polarity"
)
data class GeneratedClinicalSummary(
  @Guide(
    description = "Concise clinical summary retaining exact wing/room/bed tokens, exact numeric vitals/dosages, and negated vs affirmative symptom polarity"
  )
  val summary: String,
  @Guide(
    description = "Concrete nursing or QMAP follow-up action, or empty string if routine informational status"
  )
  val suggestedAction: String
)

enum class TriageCategory {
  CRITICAL,
  ACTION_REQUIRED,
  INFO,
  SPAM,
  REQUIRES_HUMAN_REVIEW
}

enum class ExecutionSource {
  ON_DEVICE_MLKIT_DECISION,
  ON_DEVICE_MLKIT_PROMPT,
  DETERMINISTIC_LOCAL,
  BLOCKED_PRE_AI,
  BLOCKED_POST_AI,
  LOCAL_MODEL_UNAVAILABLE
}

enum class FirewallVerdict {
  PASSED,
  SCRUBBED,
  BLOCKED_PRE_AI,
  BLOCKED_POST_AI
}

enum class VerifierVerdict {
  PASSED,
  FAILED,
  SKIPPED,
  NOT_APPLICABLE
}

enum class EngineStatus {
  SUCCESS,
  LOW_CONFIDENCE_REVIEW,
  UNAVAILABLE,
  CANCELLED,
  ERROR,
  NOT_INVOKED
}

/**
 * Closed error taxonomy replacing raw `Exception.message` persistence so prompt/model substrings
 * inside SDK exceptions can never leak into SQLite audit logs.
 */
enum class EngineErrorCode {
  NONE,
  INPUT_BLANK,
  INPUT_TOO_LARGE,
  FEATURE_UNAVAILABLE,
  FEATURE_DOWNLOADABLE,
  FEATURE_DOWNLOADING,
  EMPTY_MODEL_CANDIDATE,
  SCHEMA_DECODE_FAILURE,
  AICORE_INFERENCE_EXCEPTION,
  COROUTINE_CANCELLED
}

enum class AiReadinessState {
  CHECKING,
  AVAILABLE,
  DOWNLOADABLE,
  DOWNLOADING,
  UNAVAILABLE
}

data class DecisionRouteResult(
  val category: TriageCategory,
  val confidence: Float,
  val probabilities: Map<String, Float>
)

data class TriageResult(
  val category: TriageCategory,
  val summary: String,
  val suggestedAction: String?,
  val decisionConfidence: Float,
  val executionSource: ExecutionSource
)

sealed interface TriageOutcome {
  data class Success(
    val result: TriageResult,
    val latencyMs: Long,
    val auditId: Long
  ) : TriageOutcome

  data class RequiresHumanReview(
    val tentativeCategory: TriageCategory,
    val confidence: Float,
    val sanitizedNote: String,
    val latencyMs: Long,
    val auditId: Long
  ) : TriageOutcome

  data class BlockedByPreAiFirewall(
    val ruleIds: Set<RuleId>,
    val latencyMs: Long,
    val auditId: Long
  ) : TriageOutcome

  data class BlockedByPostAiFirewall(
    val ruleIds: Set<RuleId>,
    val latencyMs: Long,
    val auditId: Long
  ) : TriageOutcome

  data class BlockedByVerifier(
    val code: ClinicalVerifierCode,
    val safeToken: String?,
    val latencyMs: Long,
    val auditId: Long
  ) : TriageOutcome

  data class EngineUnavailable(
    val errorCode: EngineErrorCode,
    val readinessState: AiReadinessState,
    val latencyMs: Long,
    val auditId: Long
  ) : TriageOutcome
}
