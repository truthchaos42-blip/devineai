package com.devineai.core.firewall

import java.security.MessageDigest
import java.security.SecureRandom

enum class TrustBoundary {
  /** Cloud prompts, clipboard export, bug reports: Fail-Closed BLOCK on PHI or ambiguous names. */
  EGRESS_EXTERNAL,

  /** On-device logs, local Ollama/LM Studio, Room history: deterministic Scrub-and-Forward. */
  LOCAL_TRIAGE
}

enum class RuleId {
  NORM_UNICODE,
  PHI_SSN,
  PHI_MRN_ACCT,
  PHI_CONTACT,
  PHI_DATE_AGE,
  PHI_GEO,
  PHI_DEVICE_VEH,
  PHI_NAME_ANCHOR,
  PHI_NAME_HEUR,
  PAYLOAD_TOO_LARGE,
  POST_SCAN_INVARIANT_BREACH,
  SCANNER_FAILURE
}

internal class PendingSpan(
  val ruleId: RuleId,
  val startOffset: Int,
  val endOffset: Int,
  val tokenProvider: () -> String,
  val isAmbiguousName: Boolean = false
)
/**
 * Redacted span metadata. Raw matched PHI is intentionally excluded so logging or persisting
 * [DetectedSpan], [ScrubbedResult], or [BlockedResult] never leaks PHI.
 */
data class DetectedSpan(
  val ruleId: RuleId,
  val startOffset: Int,
  val endOffset: Int,
  val replacementToken: String,
  val isAmbiguousName: Boolean = false
) {
  val range: IntRange
    get() = startOffset until endOffset
}

sealed interface FirewallResult {
  data class CleanResult(
    val normalizedText: String,
    val appliedTransforms: Set<RuleId> = emptySet()
  ) : FirewallResult

  data class ScrubbedResult(
    val scrubbedText: String,
    val ruleIds: Set<RuleId>,
    val spans: List<DetectedSpan>,
    val ambiguousTokens: List<String> = emptyList(),
    val appliedTransforms: Set<RuleId> = emptySet()
  ) : FirewallResult

  data class BlockedResult(
    val ruleIds: Set<RuleId>,
    val spanOffsets: List<IntRange>,
    val reason: String,
    val spans: List<DetectedSpan> = emptyList()
  ) : FirewallResult
}

/**
 * Thread-safe, Zero-PHI session token allocator.
 *
 * Security invariants:
 * 1. Keys correlation maps using a per-session random 32-byte salt + SHA-256 digest so raw PHI is
 *    never retained in heap maps after `scan()` completes.
 * 2. `@Synchronized` protects concurrent Compose/coroutine callers sharing a session.
 */
class FirewallSession {
  private val sessionSalt = ByteArray(32).also { SecureRandom().nextBytes(it) }
  private val digestToToken = HashMap<String, String>()
  private val categoryCounters = HashMap<String, Int>()

  @Synchronized
  fun tokenFor(category: String, canonicalValue: String): String {
    val digestKey = saltedSha256Hex(category, canonicalValue.lowercase().trim())
    return digestToToken.getOrPut(digestKey) {
      val nextIndex = (categoryCounters[category] ?: 0) + 1
      categoryCounters[category] = nextIndex
      "[${category}_$nextIndex]"
    }
  }

  @Synchronized
  internal fun debugDigestKeys(): Set<String> = digestToToken.keys.toSet()

  private fun saltedSha256Hex(category: String, normalizedEntity: String): String {
    val md = MessageDigest.getInstance("SHA-256")
    md.update(sessionSalt)
    md.update(category.toByteArray(Charsets.UTF_8))
    md.update(0.toByte())
    md.update(normalizedEntity.toByteArray(Charsets.UTF_8))
    val bytes = md.digest()
    val hex = CharArray(bytes.size * 2)
    val alphabet = "0123456789abcdef"
    for (i in bytes.indices) {
      val v = bytes[i].toInt() and 0xFF
      hex[i * 2] = alphabet[v ushr 4]
      hex[i * 2 + 1] = alphabet[v and 0x0F]
    }
    return String(hex)
  }
}
