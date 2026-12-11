package com.devineai.core.verifier

enum class SanitizerMode {
  KOTLIN,
  PROGUARD
}

enum class VerificationFailureCode {
  EMPTY_OR_SPOOFED_INPUT,
  MISSING_KEEP_DIRECTIVE,
  SHRINKING_UNSAFE_KEEPNAMES,
  DISALLOWED_CONDITIONAL_ANNOTATION,
  TARGET_CLASS_MISMATCH,
  MISSING_MEMBER_KEEP,
  TOO_BROAD_KEEP_RULE,
  EMPTY_TRY_BLOCK,
  EMPTY_CATCH_BLOCK,
  UNSAFE_NON_NULL_ASSERTION,
  MISSING_TRY_CATCH,
  MISSING_NULL_SAFETY
}

data class VerificationVerdict(
  val passed: Boolean,
  val failureCode: VerificationFailureCode? = null,
  val message: String,
  val sanitizedPreview: String
) {
  companion object {
    fun pass(message: String, sanitizedPreview: String) = VerificationVerdict(
      passed = true,
      failureCode = null,
      message = message,
      sanitizedPreview = sanitizedPreview
    )

    fun fail(code: VerificationFailureCode, message: String, sanitizedPreview: String) = VerificationVerdict(
      passed = false,
      failureCode = code,
      message = message,
      sanitizedPreview = sanitizedPreview
    )
  }
}

data class ProguardRuleSpec(
  val targetClassName: String,
  val requireMemberPreservation: Boolean = true,
  val allowTargetPackageWildcard: Boolean = false,
  val allowedConditionalAnnotations: Set<String> = setOf(
    "kotlinx.serialization.Serializable",
    "androidx.annotation.Keep"
  )
)

data class KotlinCrashFixSpec(
  val requireTryCatch: Boolean = false,
  val requireNullSafety: Boolean = false,
  val forbidNonNullAssertion: Boolean = true,
  val protectedVariables: Set<String> = emptySet()
)
