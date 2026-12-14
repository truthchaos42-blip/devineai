package com.devineai.core.firewall

/**
 * 3-Tier Deterministic Name Slot Classifier (Passes 7 & 8):
 * - Tier 1 (Pass 7, PHI_NAME_ANCHOR): Context-anchored human/clinical name slots, including EHR
 *   `LAST, FIRST` (`PATIENT: SMITH, JOHN` / `Patient: Smith, John`) and `ALL-CAPS` anchored names.
 * - Tier 2 (DomainAllowlists): Protected Clinical/QMAP & Android/Kotlin lexicons + CamelCase/package check.
 * - Tier 3 (Pass 8, PHI_NAME_HEUR): Residual Title-Case and ALL-CAPS bigrams -> AMBIGUOUS_NAME.
 */
object NameSlotClassifier {

  private const val NAME_WORD = """(?:[A-Z][a-z]{1,20}|[A-Z]{2,20})(?:-(?:[A-Z][a-z]{1,20}|[A-Z]{2,20}))?"""
  private const val NAME_OR_INITIAL = """(?:[A-Z]\.|$NAME_WORD)"""

  // Tier 1a: EHR `LAST, FIRST [MIDDLE]` after clinical anchor (e.g. "PATIENT: SMITH, JOHN" or "Resident: Harper, Evelyn")
  private val ANCHORED_LAST_FIRST_REGEX = Regex(
    """(?:\b(?:[Pp][Aa][Tt][Ii][Ee][Nn][Tt]|[Rr][Ee][Ss][Ii][Dd][Ee][Nn][Tt]|NOK|[Gg][Uu][Aa][Rr][Dd][Ii][Aa][Nn]|POA|[Ss][Pp][Oo][Uu][Ss][Ee])\s*:?\s+|\b(?:Pt\.?|PT\.?)\s+|\b[Rr][Oo][Oo][Mm]\s+\d{1,4}[A-Za-z]?\s*:\s*)($NAME_WORD,\s*$NAME_OR_INITIAL(?:\s+$NAME_OR_INITIAL)?)(?=$|[^A-Za-z0-9_])"""
  )

  // Tier 1b: Standard `First [Middle] Last` or initialed `J. Doe` after clinical/human anchor
  private val ANCHORED_NAME_REGEX = Regex(
    """(?:\b(?:[Pp][Aa][Tt][Ii][Ee][Nn][Tt]|[Rr][Ee][Ss][Ii][Dd][Ee][Nn][Tt]|NOK|[Gg][Uu][Aa][Rr][Dd][Ii][Aa][Nn]|POA|[Ss][Pp][Oo][Uu][Ss][Ee])\s*(?::\s*|\s+)|\b(?:Pt\.?|PT\.?|Mr\.?|MR\.?|Mrs\.?|MRS\.?|Ms\.?|MS\.?|Dr\.?|DR\.?)\s+|\b[Cc][Aa][Ll][Ll][Ee][Dd]\s+(?:wife|husband|son|daughter|mother|father|sister|brother|family|niece|nephew|guardian|poa|nok|WIFE|HUSBAND|SON|DAUGHTER|FAMILY)\s*:?\s*|\b[Rr][Oo][Oo][Mm]\s+\d{1,4}[A-Za-z]?\s*:\s*)($NAME_OR_INITIAL(?:\s+$NAME_OR_INITIAL){0,2})(?=$|[^A-Za-z0-9_])"""
  )

  // Tier 3a: Unanchored initialed names (e.g. "J. Doe", "J. R. Doe")
  private val INITIALED_NAME_REGEX = Regex(
    """\b([A-Z]\.(?:\s+[A-Z]\.)?)\s+([A-Z][a-z]{1,20}|[A-Z]{2,20})\b"""
  )

  // Tier 3: Unanchored residual Title-Case bigrams OR ALL-CAPS bigrams (3+ letters per word to skip 2-letter acronyms like "IO OK" / "UI VM")
  private val RESIDUAL_BIGRAM_REGEX = Regex(
    """\b(?:([A-Z][a-z]{1,20})\s+([A-Z][a-z]{1,20})|([A-Z]{3,20})\s+([A-Z]{3,20}))\b"""
  )

  private val CODE_ADJACENT_CHARS = setOf('.', '$', '/', '_', '(', ')', '<', '>', '@', '[', ']')

  internal fun runPasses7And8(
    input: CharSequence,
    occupied: BooleanArray,
    session: FirewallSession,
    checkDeadline: () -> Unit
  ): List<PendingSpan> {
    val spans = mutableListOf<PendingSpan>()

    // Pass 7a: EHR Last, First anchored slots
    checkDeadline()
    for (match in ANCHORED_LAST_FIRST_REGEX.findAll(input)) {
      val nameGroup = match.groups[1] ?: continue
      val rawSlot = nameGroup.value
      val tokens = rawSlot.split(Regex("""[,\s]+""")).filter { it.isNotEmpty() }
      if (tokens.any { it.lowercase() in DomainAllowlists.NON_NAME_DISQUALIFIERS }) continue

      // Canonicalize "SMITH, JOHN" -> "john smith" so it correlates identically with "John Smith" in session!
      val canonical = if (tokens.size >= 2) {
        (tokens.drop(1) + tokens.first()).joinToString(" ").lowercase()
      } else {
        rawSlot.lowercase()
      }

      HipaaSafeHarborRules.claimIfFree(
        occupied = occupied,
        start = nameGroup.range.first,
        endExclusive = nameGroup.range.last + 1,
        ruleId = RuleId.PHI_NAME_ANCHOR,
        tokenProvider = { session.tokenFor("NAME", canonical) },
        out = spans,
        isAmbiguousName = false
      )
    }

    // Pass 7b: Standard First [Middle] Last anchored slots
    checkDeadline()
    for (match in ANCHORED_NAME_REGEX.findAll(input)) {
      val nameGroup = match.groups[1] ?: continue
      val words = nameGroup.value.split(Regex("""\s+"""))
      val validNameWords = words.takeWhile { word ->
        word.lowercase() !in DomainAllowlists.NON_NAME_DISQUALIFIERS &&
          !DomainAllowlists.hasCamelCaseHump(word)
      }
      if (validNameWords.isEmpty()) continue
      val hasExplicitColonOrTitle = match.value.contains(':') ||
        match.value.startsWith("Pt", ignoreCase = true) ||
        match.value.startsWith("Mr", ignoreCase = true) ||
        match.value.startsWith("Ms", ignoreCase = true) ||
        match.value.startsWith("Dr", ignoreCase = true)
      if (!hasExplicitColonOrTitle &&
        validNameWords.size == 1 &&
        (validNameWords[0].endsWith(".") || DomainAllowlists.isProtectedTerm(validNameWords[0]))
      ) {
        continue
      }

      val trimmedName = validNameWords.joinToString(" ")
      val start = nameGroup.range.first
      val endExclusive = start + trimmedName.length
      HipaaSafeHarborRules.claimIfFree(
        occupied = occupied,
        start = start,
        endExclusive = endExclusive,
        ruleId = RuleId.PHI_NAME_ANCHOR,
        tokenProvider = { session.tokenFor("NAME", trimmedName) },
        out = spans,
        isAmbiguousName = false
      )
    }

    // Pass 8a: Unanchored initialed names (e.g. "J. Doe", "E. R. Harper")
    checkDeadline()
    for (match in INITIALED_NAME_REGEX.findAll(input)) {
      val start = match.range.first
      val endExclusive = match.range.last + 1
      if (isCodeOrPackageContext(input, start, endExclusive)) continue
      val initials = match.groupValues[1]
      val surname = match.groupValues[2]
      val lowerSurname = surname.lowercase()
      if (lowerSurname in DomainAllowlists.NON_NAME_DISQUALIFIERS ||
        DomainAllowlists.isProtectedTerm(surname) ||
        DomainAllowlists.hasCamelCaseHump(surname) ||
        lowerSurname in COMMON_ALL_CAPS_NON_NAMES
      ) {
        continue
      }
      HipaaSafeHarborRules.claimIfFree(
        occupied = occupied,
        start = start,
        endExclusive = endExclusive,
        ruleId = RuleId.PHI_NAME_HEUR,
        tokenProvider = { session.tokenFor("NAME_CANDIDATE", "$initials $surname") },
        out = spans,
        isAmbiguousName = true
      )
    }

    // Pass 8: PHI_NAME_HEUR (Tier 2 exemption + Tier 3 residual AMBIGUOUS_NAME)
    checkDeadline()
    for (match in RESIDUAL_BIGRAM_REGEX.findAll(input)) {
      val start = match.range.first
      val endExclusive = match.range.last + 1

      if (isCodeOrPackageContext(input, start, endExclusive)) continue

      val word1 = match.groupValues[1].ifEmpty { match.groupValues[3] }
      val word2 = match.groupValues[2].ifEmpty { match.groupValues[4] }
      if (DomainAllowlists.isExemptBigram(word1, word2)) continue

      // Exempt ALL-CAPS Android/Logcat constant pairs containing digits/underscores or standard log headers
      if (word1.all { it.isUpperCase() } && word2.all { it.isUpperCase() }) {
        if (DomainAllowlists.isProtectedTerm(word1) || DomainAllowlists.isProtectedTerm(word2)) {
          // e.g. "SPOKE WITH" -> "WITH" is common English preposition
          continue
        }
        if (word1.lowercase() in COMMON_ALL_CAPS_NON_NAMES || word2.lowercase() in COMMON_ALL_CAPS_NON_NAMES) {
          continue
        }
      }

      HipaaSafeHarborRules.claimIfFree(
        occupied = occupied,
        start = start,
        endExclusive = endExclusive,
        ruleId = RuleId.PHI_NAME_HEUR,
        tokenProvider = { session.tokenFor("NAME_CANDIDATE", "$word1 $word2") },
        out = spans,
        isAmbiguousName = true
      )
    }

    return spans
  }

  private val COMMON_ALL_CAPS_NON_NAMES = setOf(
    "with", "from", "into", "over", "under", "after", "before", "about", "spoke", "called",
    "note", "alert", "valid", "check", "test", "http", "json", "utf", "ascii", "null", "void"
  )

  private fun isCodeOrPackageContext(text: CharSequence, start: Int, endExclusive: Int): Boolean {
    if (start > 0 && text[start - 1] in CODE_ADJACENT_CHARS) return true
    if (endExclusive < text.length && text[endExclusive] in CODE_ADJACENT_CHARS) return true
    return false
  }
}
