package com.devineai.core.firewall

import java.util.concurrent.TimeoutException

/**
 * Deterministic Zero-PHI Firewall Engine.
 *
 * Enforces:
 * - Payload size guard (`maxInputChars`)
 * - Pass 0 Unicode/homoglyph normalization (`NORM_UNICODE`)
 * - Interruptible `DeadlineCharSequence` enforcing `maxScanDurationMs` mid-regex (not only between passes)
 * - Passes 1-6 HIPAA Safe Harbor 18-identifier detection
 * - Passes 7-8 3-Tier Name Slot detection (including EHR `LAST, FIRST` and `ALL-CAPS`)
 * - Trust-boundary routing (`EGRESS_EXTERNAL` Fail-Closed Block vs. `LOCAL_TRIAGE` Scrub-and-Forward)
 * - Post-scan verification invariant (re-runs Passes 1-3 on scrubbed output)
 * - Fail-closed exception/timeout guard (never leaks raw text on fault)
 */
class FirewallEngine(
  private val maxScanDurationMs: Long = 2_000L,
  private val maxInputChars: Int = 64_000,
  private val clockNanos: () -> Long = System::nanoTime,
  private val faultInjector: (() -> Unit)? = null
) {

  fun scan(
    rawInput: String?,
    boundary: TrustBoundary,
    session: FirewallSession = FirewallSession()
  ): FirewallResult {
    if (rawInput == null) {
      return FirewallResult.BlockedResult(
        ruleIds = setOf(RuleId.SCANNER_FAILURE),
        spanOffsets = emptyList(),
        reason = "FAIL_CLOSED: Null input payload rejected."
      )
    }

    if (rawInput.length > maxInputChars) {
      return FirewallResult.BlockedResult(
        ruleIds = setOf(RuleId.PAYLOAD_TOO_LARGE),
        spanOffsets = emptyList(),
        reason = "FAIL_CLOSED: Input length (${rawInput.length}) exceeds maxInputChars ($maxInputChars)."
      )
    }

    val startNanos = clockNanos()
    val deadlineNanos = startNanos + maxScanDurationMs.coerceAtLeast(1L) * 1_000_000L
    val checkDeadline: () -> Unit = {
      faultInjector?.invoke()
      if (clockNanos() > deadlineNanos) {
        throw TimeoutException("Firewall scan exceeded ${maxScanDurationMs}ms budget.")
      }
    }

    return try {
      checkDeadline()

      // Pass 0: Unicode normalization, zero-width stripping, Cyrillic/Greek homoglyph mapping
      val normalized = UnicodeNormalizer.normalize(rawInput)
      val transforms = if (normalized.wasModified) setOf(RuleId.NORM_UNICODE) else emptySet()
      val text = normalized.text
      val interruptibleText = DeadlineCharSequence(text, checkDeadline)
      val occupied = BooleanArray(text.length)

      // Passes 1-6: HIPAA Safe Harbor structured identifiers
      val safeHarborSpans = HipaaSafeHarborRules.runPasses1To6(
        input = interruptibleText,
        occupied = occupied,
        session = session,
        checkDeadline = checkDeadline
      )

      // Passes 7-8: 3-Tier Name Slot Classifier
      val nameSpans = NameSlotClassifier.runPasses7And8(
        input = interruptibleText,
        occupied = occupied,
        session = session,
        checkDeadline = checkDeadline
      )

      val sortedPending = (safeHarborSpans + nameSpans).sortedBy { it.startOffset }
      if (sortedPending.isEmpty()) {
        return FirewallResult.CleanResult(
          normalizedText = text,
          appliedTransforms = transforms
        )
      }

      // Materialize session tokens strictly in left-to-right reading order (and skip token allocation on EGRESS_EXTERNAL block!)
      val allSpans = sortedPending.map { pending ->
        val token = if (boundary == TrustBoundary.LOCAL_TRIAGE) {
          pending.tokenProvider()
        } else {
          "[BLOCKED_${pending.ruleId.name}]"
        }
        DetectedSpan(
          ruleId = pending.ruleId,
          startOffset = pending.startOffset,
          endOffset = pending.endOffset,
          replacementToken = token,
          isAmbiguousName = pending.isAmbiguousName
        )
      }

      val matchedRules = LinkedHashSet<RuleId>(transforms.size + allSpans.size).apply {
        addAll(transforms)
        allSpans.forEach { add(it.ruleId) }
      }

      when (boundary) {
        TrustBoundary.EGRESS_EXTERNAL -> {
          val hasAmbiguous = allSpans.any { it.isAmbiguousName }
          val reason = if (hasAmbiguous && allSpans.all { it.isAmbiguousName }) {
            "FAIL_CLOSED_BLOCK: AMBIGUOUS_NAME detected on EGRESS_EXTERNAL boundary."
          } else {
            "FAIL_CLOSED_BLOCK: HIPAA Safe Harbor PHI detected on EGRESS_EXTERNAL boundary."
          }
          FirewallResult.BlockedResult(
            ruleIds = matchedRules,
            spanOffsets = allSpans.map { it.range },
            reason = reason,
            spans = allSpans
          )
        }

        TrustBoundary.LOCAL_TRIAGE -> {
          val scrubbed = applyReplacements(text, allSpans)
          checkDeadline()

          // Post-Scan Verification Invariant: re-run Passes 1-3 on scrubbed output
          val residualRules = HipaaSafeHarborRules.findResidualHighSeverityRules(
            DeadlineCharSequence(scrubbed, checkDeadline)
          )
          if (residualRules.isNotEmpty()) {
            return FirewallResult.BlockedResult(
              ruleIds = matchedRules + residualRules + RuleId.POST_SCAN_INVARIANT_BREACH,
              spanOffsets = allSpans.map { it.range },
              reason = "FAIL_CLOSED_BLOCK: Post-scan verification invariant detected residual PHI ($residualRules).",
              spans = allSpans
            )
          }

          val ambiguousTokens = allSpans
            .filter { it.isAmbiguousName }
            .map { it.replacementToken }
            .distinct()

          FirewallResult.ScrubbedResult(
            scrubbedText = scrubbed,
            ruleIds = matchedRules,
            spans = allSpans,
            ambiguousTokens = ambiguousTokens,
            appliedTransforms = transforms
          )
        }
      }
    } catch (t: Throwable) {
      FirewallResult.BlockedResult(
        ruleIds = setOf(RuleId.SCANNER_FAILURE),
        spanOffsets = emptyList(),
        reason = "FAIL_CLOSED_BLOCK: Scanner exception or timeout (${t::class.java.simpleName})."
      )
    }
  }

  private fun applyReplacements(text: String, sortedSpans: List<DetectedSpan>): String {
    val sb = StringBuilder(text.length + 32)
    var cursor = 0
    for (span in sortedSpans) {
      if (span.startOffset > cursor) {
        sb.append(text, cursor, span.startOffset)
      }
      sb.append(span.replacementToken)
      cursor = span.endOffset
    }
    if (cursor < text.length) {
      sb.append(text, cursor, text.length)
    }
    return sb.toString()
  }

  /**
   * Interruptible [CharSequence] wrapper so Java/Kotlin `Regex.findAll` enforces deadline checks
   * every 1,024 character reads even inside pathological backtracking.
   */
  private class DeadlineCharSequence(
    private val delegate: String,
    private val checkDeadline: () -> Unit
  ) : CharSequence {
    private var ops = 0

    override val length: Int
      get() = delegate.length

    override fun get(index: Int): Char {
      if ((++ops and 0x3FF) == 0) {
        checkDeadline()
      }
      return delegate[index]
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence {
      checkDeadline()
      return DeadlineCharSequence(delegate.substring(startIndex, endIndex), checkDeadline)
    }

    override fun toString(): String = delegate
  }
}
