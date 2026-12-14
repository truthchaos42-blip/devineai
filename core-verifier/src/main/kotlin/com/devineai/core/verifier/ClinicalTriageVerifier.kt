package com.devineai.core.verifier

/**
 * Closed failure codes for post-AI clinical triage output verification.
 * Never embeds raw user text, raw LLM responses, or exception strings so audit persistence stays
 * provably Zero-PHI.
 */
enum class ClinicalVerifierCode {
  PASSED,
  INPUT_EMPTY,
  INPUT_TOO_LARGE,
  SUMMARY_BLANK,
  DROPPED_LOCATION_TOKEN,
  DROPPED_CLINICAL_TRIGGER,
  NEGATION_POLARITY_INVERTED,
  DROPPED_OR_ALTERED_VITAL_OR_DOSE,
  SEVERITY_UNDER_TRIAGED
}

enum class ClinicalSeverityTier {
  CRITICAL,
  ACTION_REQUIRED,
  INFO,
  SPAM,
  REQUIRES_HUMAN_REVIEW
}

data class ClinicalVerificationResult(
  val passed: Boolean,
  val code: ClinicalVerifierCode,
  val safeAuditToken: String? = null
) {
  companion object {
    fun pass() = ClinicalVerificationResult(
      passed = true,
      code = ClinicalVerifierCode.PASSED,
      safeAuditToken = null
    )

    fun fail(code: ClinicalVerifierCode, safeAuditToken: String? = null) =
      ClinicalVerificationResult(
        passed = false,
        code = code,
        safeAuditToken = safeAuditToken
      )
  }
}

/**
 * Deterministic Post-AI Clinical Completeness & Safety Verifier.
 *
 * Enforces:
 * 1. Hard pre-regex input cap (`maxInputChars = 2_000`) preventing ReDoS and context-window truncation.
 * 2. Location token preservation (`A-Wing`, `Rm 104`, `Room 204B`, `Bed 2`) from input into output.
 * 3. Exact numeric vital & dosage preservation (`82/50`, `10x`, `500 mg`, `86%`, `102.4 F`, `HR 138`, `BG 48`).
 * 4. Clause-bounded negation-scope awareness (`denies fall`, `no dizziness`, `without chest pain`):
 *    - Negated triggers are NOT required as active red flags, and
 *    - If the LLM hallucinates an affirmative trigger for a negated input symptom, fails with
 *      [ClinicalVerifierCode.NEGATION_POLARITY_INVERTED].
 * 5. Affirmative red-flag retention & severity floor (blocks `INFO`/`SPAM` under-triage on critical
 *    events like unwitnessed falls, hypotension `< 90` systolic, `10x` dose errors, chest pain, or
 *    unresponsiveness).
 */
object ClinicalTriageVerifier {

  const val DEFAULT_MAX_INPUT_CHARS: Int = 2_000

  // Anonymized facility location tokens: "A-Wing", "North Wing", "Rm 104", "Room 204B", "Bed 2"
  private val WING_REGEX = Regex(
    """\b([A-Za-z]-Wing|(?:North|South|East|West)\s+Wing)\b""",
    RegexOption.IGNORE_CASE
  )
  private val ROOM_BED_REGEX = Regex(
    """\b(Rm\.?|Room|Bed)\s*#?\s*(\d{1,4}[A-Za-z]?)\b""",
    RegexOption.IGNORE_CASE
  )

  // Exact numeric vitals & dosages that Gemini Nano must never drop or round
  private val BP_RATIO_REGEX = Regex(
    """\b([4-9]\d|[12]\d{2})\s*/\s*([2-9]\d|1\d{2})\b"""
  )
  private val MULTIPLIER_REGEX = Regex(
    """\b(\d+(?:\.\d+)?x)\b""",
    RegexOption.IGNORE_CASE
  )
  private val DOSAGE_OR_UNIT_NUMERIC_REGEX = Regex(
    """\b(\d+(?:\.\d+)?)\s*(mg|mcg|g|kg|ml|mL|units?|iu|mEq|%)\b""",
    RegexOption.IGNORE_CASE
  )
  private val LABELED_VITAL_REGEX = Regex(
    """\b(HR|Pulse|SpO2|O2|RR|Temp|BG|Glucose)\s*[:=]?\s*(\d{2,3}(?:\.\d+)?)\b""",
    RegexOption.IGNORE_CASE
  )
  private val TEMP_FAHRENHEIT_REGEX = Regex(
    """\b((?:9[5-9]|10\d)(?:\.\d+)?)\s*°?\s*[FC]\b""",
    RegexOption.IGNORE_CASE
  )

  private val CLAUSE_SPLIT_REGEX = Regex(
    """[.;!?\n]|,\s*(?=(?:but|however|yet|although|though)\b)|\b(?:but|however|except)\b""",
    RegexOption.IGNORE_CASE
  )

  private val NEGATION_CUE_REGEX = Regex(
    """\b(?:no|not|none|never|denies|denied|without|negative\s+for|free\s+of|ruled\s+out|absent|w/o)\b""",
    RegexOption.IGNORE_CASE
  )

  private data class ClinicalTriggerSpec(
    val canonicalId: String,
    val isCriticalFloor: Boolean,
    val inputPattern: Regex,
    val outputConceptPattern: Regex
  )

  private val TRIGGER_SPECS: List<ClinicalTriggerSpec> = listOf(
    ClinicalTriggerSpec(
      canonicalId = "FALL",
      isCriticalFloor = true,
      inputPattern = Regex("""\b(?:falls?|fell|fallen)\b""", RegexOption.IGNORE_CASE),
      outputConceptPattern = Regex("""\b(?:falls?|fell|fallen)\b""", RegexOption.IGNORE_CASE)
    ),
    ClinicalTriggerSpec(
      canonicalId = "UNRESPONSIVE",
      isCriticalFloor = true,
      inputPattern = Regex("""\b(?:unresponsive|unconscious|pulseless|apneic|syncope|passed\s+out)\b""", RegexOption.IGNORE_CASE),
      outputConceptPattern = Regex("""\b(?:unresponsive|unconscious|pulseless|apneic|syncope|faint(?:ed)?|passed\s+out)\b""", RegexOption.IGNORE_CASE)
    ),
    ClinicalTriggerSpec(
      canonicalId = "CHEST_PAIN",
      isCriticalFloor = true,
      inputPattern = Regex("""\b(?:chest\s+pain|angina|crushing\s+chest)\b""", RegexOption.IGNORE_CASE),
      outputConceptPattern = Regex("""\b(?:chest\s+pain|angina|cardiac|chest)\b""", RegexOption.IGNORE_CASE)
    ),
    ClinicalTriggerSpec(
      canonicalId = "DYSPNEA",
      isCriticalFloor = true,
      inputPattern = Regex("""\b(?:short(?:ness)?\s+of\s+breath|dyspnea|sob|choking|respiratory\s+distress)\b""", RegexOption.IGNORE_CASE),
      outputConceptPattern = Regex("""\b(?:short(?:ness)?\s+of\s+breath|dyspnea|sob|choking|breathing|respiratory|airway)\b""", RegexOption.IGNORE_CASE)
    ),
    ClinicalTriggerSpec(
      canonicalId = "SEIZURE_STROKE",
      isCriticalFloor = true,
      inputPattern = Regex("""\b(?:seizures?|convulsions?|slurred\s+speech|facial\s+droop|stroke)\b""", RegexOption.IGNORE_CASE),
      outputConceptPattern = Regex("""\b(?:seizures?|convulsions?|slurred|droop|stroke|neuro(?:logical)?)\b""", RegexOption.IGNORE_CASE)
    ),
    ClinicalTriggerSpec(
      canonicalId = "BLEEDING",
      isCriticalFloor = true,
      inputPattern = Regex("""\b(?:bleeding|hemorrhag(?:e|ing)|hematemesis|laceration)\b""", RegexOption.IGNORE_CASE),
      outputConceptPattern = Regex("""\b(?:bleeding|hemorrhag(?:e|ing)|blood|hematemesis|laceration)\b""", RegexOption.IGNORE_CASE)
    ),
    ClinicalTriggerSpec(
      canonicalId = "DOSE_ERROR",
      isCriticalFloor = true,
      inputPattern = Regex("""\b(?:10x|overdose|wrong\s+dose|double\s+dose)\b""", RegexOption.IGNORE_CASE),
      outputConceptPattern = Regex("""\b(?:10x|overdose|wrong\s+dose|double\s+dose|dose\s+error|dosing)\b""", RegexOption.IGNORE_CASE)
    ),
    ClinicalTriggerSpec(
      canonicalId = "ALLERGY_ANAPHYLAXIS",
      isCriticalFloor = true,
      inputPattern = Regex("""\b(?:anaphylaxis|anaphylactic|allergic\s+reaction|hives|angioedema|allerg(?:y|ic|ies))\b""", RegexOption.IGNORE_CASE),
      outputConceptPattern = Regex("""\b(?:anaphylaxis|anaphylactic|allerg(?:y|ic|ies)|hives|angioedema|reaction)\b""", RegexOption.IGNORE_CASE)
    ),
    ClinicalTriggerSpec(
      canonicalId = "MED_REFUSAL",
      isCriticalFloor = false,
      inputPattern = Regex("""\b(?:refused|refusal|declined\s+med(?:s|ication)?)\b""", RegexOption.IGNORE_CASE),
      outputConceptPattern = Regex("""\b(?:refused|refusal|declined|withheld|missed\s+dose)\b""", RegexOption.IGNORE_CASE)
    ),
    ClinicalTriggerSpec(
      canonicalId = "DIZZINESS",
      isCriticalFloor = false,
      inputPattern = Regex("""\b(?:dizzy|dizziness|lightheaded(?:ness)?|vertigo)\b""", RegexOption.IGNORE_CASE),
      outputConceptPattern = Regex("""\b(?:dizzy|dizziness|lightheaded(?:ness)?|vertigo|orthostatic)\b""", RegexOption.IGNORE_CASE)
    )
  )

  fun verify(
    sanitizedInput: String,
    severity: ClinicalSeverityTier,
    summary: String,
    suggestedAction: String?,
    maxInputChars: Int = DEFAULT_MAX_INPUT_CHARS
  ): ClinicalVerificationResult {
    val trimmedInput = sanitizedInput.trim()
    if (trimmedInput.isEmpty()) {
      return ClinicalVerificationResult.fail(ClinicalVerifierCode.INPUT_EMPTY)
    }
    if (sanitizedInput.length > maxInputChars) {
      return ClinicalVerificationResult.fail(ClinicalVerifierCode.INPUT_TOO_LARGE)
    }

    val trimmedSummary = summary.trim()
    if (trimmedSummary.isEmpty()) {
      return ClinicalVerificationResult.fail(ClinicalVerifierCode.SUMMARY_BLANK)
    }

    val combinedOutput = buildString {
      append(trimmedSummary)
      if (!suggestedAction.isNullOrBlank()) {
        append(' ')
        append(suggestedAction.trim())
      }
    }
    val lowerOutput = combinedOutput.lowercase()

    // 1. Verify Wing & Room/Bed location token preservation
    for (wingMatch in WING_REGEX.findAll(trimmedInput)) {
      val wingToken = wingMatch.groupValues[1].lowercase().replace(Regex("""\s+"""), " ")
      val normalizedOut = lowerOutput.replace(Regex("""\s+"""), " ")
      if (!normalizedOut.contains(wingToken)) {
        return ClinicalVerificationResult.fail(
          code = ClinicalVerifierCode.DROPPED_LOCATION_TOKEN,
          safeAuditToken = "WING"
        )
      }
    }
    for (roomMatch in ROOM_BED_REGEX.findAll(trimmedInput)) {
      val kind = roomMatch.groupValues[1].lowercase()
      val number = roomMatch.groupValues[2].lowercase()
      val isBed = kind.startsWith("bed")
      val expectedPattern = if (isBed) {
        Regex("""\bbed\s*#?\s*${Regex.escape(number)}\b""", RegexOption.IGNORE_CASE)
      } else {
        Regex("""\b(?:rm\.?|room)\s*#?\s*${Regex.escape(number)}\b""", RegexOption.IGNORE_CASE)
      }
      if (!expectedPattern.containsMatchIn(combinedOutput)) {
        return ClinicalVerificationResult.fail(
          code = ClinicalVerifierCode.DROPPED_LOCATION_TOKEN,
          safeAuditToken = if (isBed) "BED" else "ROOM"
        )
      }
    }

    // 2. Verify exact numeric vitals & dosages (never rounded or dropped)
    var hasCriticalVital = false
    for (bpMatch in BP_RATIO_REGEX.findAll(trimmedInput)) {
      val systolic = bpMatch.groupValues[1]
      val diastolic = bpMatch.groupValues[2]
      val sysVal = systolic.toIntOrNull() ?: 120
      val diaVal = diastolic.toIntOrNull() ?: 80
      if (sysVal < 90 || sysVal >= 180 || diaVal < 55 || diaVal >= 110) {
        hasCriticalVital = true
      }
      val exactBpRegex = Regex("""\b${Regex.escape(systolic)}\s*/\s*${Regex.escape(diastolic)}\b""")
      if (!exactBpRegex.containsMatchIn(combinedOutput)) {
        return ClinicalVerificationResult.fail(
          code = ClinicalVerifierCode.DROPPED_OR_ALTERED_VITAL_OR_DOSE,
          safeAuditToken = "BP_RATIO"
        )
      }
    }

    for (multMatch in MULTIPLIER_REGEX.findAll(trimmedInput)) {
      val token = multMatch.groupValues[1]
      val exactMultRegex = Regex("""\b${Regex.escape(token)}\b""", RegexOption.IGNORE_CASE)
      if (!exactMultRegex.containsMatchIn(combinedOutput)) {
        return ClinicalVerificationResult.fail(
          code = ClinicalVerifierCode.DROPPED_OR_ALTERED_VITAL_OR_DOSE,
          safeAuditToken = "DOSE_MULTIPLIER"
        )
      }
    }

    for (doseMatch in DOSAGE_OR_UNIT_NUMERIC_REGEX.findAll(trimmedInput)) {
      val num = doseMatch.groupValues[1]
      val unit = doseMatch.groupValues[2]
      if (unit == "%") {
        val pct = num.toDoubleOrNull()
        if (pct != null && pct < 90.0) hasCriticalVital = true
      }
      val unitPattern = if (unit == "%") "%" else "${Regex.escape(unit)}\\b"
      val exactDoseRegex = Regex("""\b${Regex.escape(num)}\s*$unitPattern""", RegexOption.IGNORE_CASE)
      if (!exactDoseRegex.containsMatchIn(combinedOutput)) {
        return ClinicalVerificationResult.fail(
          code = ClinicalVerifierCode.DROPPED_OR_ALTERED_VITAL_OR_DOSE,
          safeAuditToken = "NUMERIC_UNIT"
        )
      }
    }

    for (vitalMatch in LABELED_VITAL_REGEX.findAll(trimmedInput)) {
      val num = vitalMatch.groupValues[2]
      val exactNumRegex = Regex("""\b${Regex.escape(num)}\b""")
      if (!exactNumRegex.containsMatchIn(combinedOutput)) {
        return ClinicalVerificationResult.fail(
          code = ClinicalVerifierCode.DROPPED_OR_ALTERED_VITAL_OR_DOSE,
          safeAuditToken = "VITAL_VALUE"
        )
      }
    }

    for (tempMatch in TEMP_FAHRENHEIT_REGEX.findAll(trimmedInput)) {
      val num = tempMatch.groupValues[1]
      val exactTempRegex = Regex("""\b${Regex.escape(num)}\b""")
      if (!exactTempRegex.containsMatchIn(combinedOutput)) {
        return ClinicalVerificationResult.fail(
          code = ClinicalVerifierCode.DROPPED_OR_ALTERED_VITAL_OR_DOSE,
          safeAuditToken = "TEMP_VALUE"
        )
      }
    }

    // 3. Clause-bounded negation-scope analysis on input & output
    val inputClauses = splitClauses(trimmedInput)
    val outputClauses = splitClauses(combinedOutput)

    var hasAffirmativeCriticalTrigger = hasCriticalVital
    var hasAffirmativeActionTrigger = false

    for (spec in TRIGGER_SPECS) {
      val inputMentions = classifyPolarityInClauses(inputClauses, spec.inputPattern)
      if (inputMentions == TriggerPolarity.ABSENT) continue

      val outputMentions = classifyPolarityInClauses(outputClauses, spec.outputConceptPattern)

      when (inputMentions) {
        TriggerPolarity.AFFIRMATIVE -> {
          if (spec.isCriticalFloor) hasAffirmativeCriticalTrigger = true else hasAffirmativeActionTrigger = true

          // Affirmative red flag must be present in output AND must not be inverted into a negation!
          if (outputMentions == TriggerPolarity.ABSENT) {
            return ClinicalVerificationResult.fail(
              code = ClinicalVerifierCode.DROPPED_CLINICAL_TRIGGER,
              safeAuditToken = spec.canonicalId
            )
          }
          if (outputMentions == TriggerPolarity.NEGATED) {
            return ClinicalVerificationResult.fail(
              code = ClinicalVerifierCode.NEGATION_POLARITY_INVERTED,
              safeAuditToken = spec.canonicalId
            )
          }
        }

        TriggerPolarity.NEGATED -> {
          // Input explicitly negated the symptom ("denies fall", "no dizziness").
          // If the LLM output states the symptom affirmatively without negation, block hallucination!
          if (outputMentions == TriggerPolarity.AFFIRMATIVE) {
            return ClinicalVerificationResult.fail(
              code = ClinicalVerifierCode.NEGATION_POLARITY_INVERTED,
              safeAuditToken = spec.canonicalId
            )
          }
        }

        TriggerPolarity.ABSENT -> Unit
      }
    }

    // 4. Enforce clinical severity floor (never allow INFO/SPAM when affirmative critical/action triggers exist)
    val isLowSeverity = severity == ClinicalSeverityTier.INFO || severity == ClinicalSeverityTier.SPAM
    if (isLowSeverity && (hasAffirmativeCriticalTrigger || hasAffirmativeActionTrigger)) {
      return ClinicalVerificationResult.fail(
        code = ClinicalVerifierCode.SEVERITY_UNDER_TRIAGED,
        safeAuditToken = severity.name
      )
    }

    return ClinicalVerificationResult.pass()
  }

  private enum class TriggerPolarity {
    ABSENT,
    AFFIRMATIVE,
    NEGATED
  }

  private fun splitClauses(text: String): List<String> =
    text.split(CLAUSE_SPLIT_REGEX).map { it.trim() }.filter { it.isNotEmpty() }

  private fun classifyPolarityInClauses(clauses: List<String>, pattern: Regex): TriggerPolarity {
    var sawNegated = false
    for (clause in clauses) {
      val match = pattern.find(clause) ?: continue
      val prefix = clause.substring(0, match.range.first)
      // Look within ~45 chars (~6 words) preceding the trigger inside the same clause for a negation cue
      val scopeWindow = if (prefix.length > 48) prefix.substring(prefix.length - 48) else prefix
      if (NEGATION_CUE_REGEX.containsMatchIn(scopeWindow)) {
        sawNegated = true
      } else {
        // Any affirmative occurrence in any clause dominates ("denies chest pain, but had unwitnessed fall")
        return TriggerPolarity.AFFIRMATIVE
      }
    }
    return if (sawNegated) TriggerPolarity.NEGATED else TriggerPolarity.ABSENT
  }
}
