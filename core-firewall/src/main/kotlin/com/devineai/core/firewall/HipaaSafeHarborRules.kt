package com.devineai.core.firewall

/**
 * Deterministic HIPAA Safe Harbor 18-Identifier detectors (Passes 1 through 6).
 * Executed in strict order against an occupied character mask to prevent partial-match collisions.
 */
object HipaaSafeHarborRules {

  /**
   * All 17 restricted 3-digit ZIP prefixes with <= 20,000 population under 45 CFR 164.514(b)(2)(i)(B).
   * Must be zeroed out to 000 ([ZIP_000]).
   */
  val RESTRICTED_ZIP_PREFIXES: Set<String> = setOf(
    "036", "059", "063", "102", "203", "556", "692", "790",
    "821", "823", "830", "831", "878", "879", "884", "890", "893"
  )

  // Pass 1: Social Security numbers (hyphen, space, dot, or unseparated 9-digit valid area/group/serial)
  private val SSN_REGEX = Regex(
    """\b(?!000|666|9\d{2})\d{3}[-\s.]?(?!00)\d{2}[-\s.]?(?!0000)\d{4}\b"""
  )

  private val DIGIT_WORD_MAP: Map<String, Char> = mapOf(
    "zero" to '0',
    "oh" to '0',
    "one" to '1',
    "two" to '2',
    "three" to '3',
    "four" to '4',
    "five" to '5',
    "six" to '6',
    "seven" to '7',
    "eight" to '8',
    "nine" to '9'
  )

  private const val DIGIT_OR_WORD = """(?:\d|zero|oh|one|two|three|four|five|six|seven|eight|nine)"""

  // Pass 1b: Obfuscated / spelled-out SSNs (e.g. "one-two-three-45-6789", "123-four-five-6789")
  private val OBFUSCATED_SSN_REGEX = Regex(
    """\b(?:\d{3}|$DIGIT_OR_WORD[-\s.]+$DIGIT_OR_WORD[-\s.]+$DIGIT_OR_WORD)[-\s.]+(?:\d{2}|$DIGIT_OR_WORD[-\s.]+$DIGIT_OR_WORD)[-\s.]+(?:\d{4}|$DIGIT_OR_WORD[-\s.]+$DIGIT_OR_WORD[-\s.]+$DIGIT_OR_WORD[-\s.]+$DIGIT_OR_WORD)\b""",
    RegexOption.IGNORE_CASE
  )
  private val DIGIT_TOKEN_EXTRACTOR = Regex(
    """zero|oh|one|two|three|four|five|six|seven|eight|nine|\d""",
    RegexOption.IGNORE_CASE
  )

  // Pass 2: MRNs, health plan beneficiary IDs, account numbers, cert/license IDs, unique chart/resident codes
  private val MRN_ACCT_REGEX = Regex(
    """\b(MRN|Medical\s+Record(?:\s+Number)?|Acct|Account(?:\s+No\.?)?|Policy(?:\s+No\.?)?|Member\s*ID|Health\s*Plan(?:\s*ID)?|Beneficiary\s*ID|Chart\s*#?|Cert(?:ificate)?(?:\s*No\.?)?|License(?:\s*No\.?)?|Resident\s*ID|Badge\s*#?|Claim\s*#?|Rx\s*#?|Biometric\s*ID)\s*[:#=-]?\s*([A-Za-z0-9-]{5,14})\b""",
    RegexOption.IGNORE_CASE
  )

  // Pass 3: Contact / Network identifiers (URLs, Emails, IPv4, full & compressed IPv6, E.164/US Phone/Fax)
  private val URL_REGEX = Regex(
    """(?:https?://[^\s)\]>]+|\bwww\.[A-Za-z0-9.-]+\.[A-Za-z]{2,}[^\s)\]>]*)""",
    RegexOption.IGNORE_CASE
  )
  private val EMAIL_REGEX = Regex(
    """\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b"""
  )
  private val IPV4_REGEX = Regex(
    """\b(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|1?\d?\d)\b"""
  )
  // Matches full 8-group IPv6, compressed `::` IPv6 (e.g. fe80::1a2b, 2001:db8::8a2e:370:7334), and IPv4-mapped `::ffff:192.0.2.1`
  private val IPV6_REGEX = Regex(
    """(?:(?<![:\w])(?:[0-9A-Fa-f]{1,4}:){7}[0-9A-Fa-f]{1,4}\b|(?<![:\w])(?:[0-9A-Fa-f]{1,4}:){1,7}:(?=[0-9A-Fa-f]{1,4}\b)(?:[0-9A-Fa-f]{1,4}(?::[0-9A-Fa-f]{1,4}){0,5})\b|::(?:[Ff]{4}:)?(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|1?\d?\d)\b)"""
  )
  private val PHONE_FAX_REGEX = Regex(
    """(?:\+[1-9]\d{9,14}\b|(?:\+?1[-.\s]?)?\([2-9]\d{2}\)[-.\s]?\d{3}[-.\s]?\d{4}\b|\b(?:\+?1[-.\s]?)?[2-9]\d{2}[-.\s]\d{3}[-.\s]\d{4}\b|\b(?:Tel|Phone|Ph|Fax|Cell|Mobile)\s*[:#]?\s*\+?\d[\d\s().-]{8,16}\d\b)""",
    RegexOption.IGNORE_CASE
  )

  // Pass 4: Dates (retain year only) and Ages > 89 (generalize to 90+)
  private val NUMERIC_MDY_DATE_REGEX = Regex(
    """\b(0?[1-9]|1[0-2])[/-](0?[1-9]|[12]\d|3[01])[/-]((?:19|20)\d{2})\b"""
  )
  private val NUMERIC_YMD_DATE_REGEX = Regex(
    """\b((?:19|20)\d{2})[/-](0?[1-9]|1[0-2])[/-](0?[1-9]|[12]\d|3[01])\b"""
  )
  private val NAMED_MONTH_DATE_REGEX = Regex(
    """\b(?:Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|Aug(?:ust)?|Sep(?:t(?:ember)?)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)\.?\s+(?:0?[1-9]|[12]\d|3[01])(?:st|nd|rd|th)?(?:,?\s+((?:19|20)\d{2}))?\b""",
    RegexOption.IGNORE_CASE
  )
  private val DAY_FIRST_MONTH_DATE_REGEX = Regex(
    """\b(?:0?[1-9]|[12]\d|3[01])(?:st|nd|rd|th)?\s+(?:Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|Aug(?:ust)?|Sep(?:t(?:ember)?)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)\.?(?:,?\s+((?:19|20)\d{2}))?\b""",
    RegexOption.IGNORE_CASE
  )
  private val ANCHORED_SHORT_DOB_REGEX = Regex(
    """\b(?:DOB|Birthdate|Admitted|Discharged)\s*[:#]?\s*((?:0?[1-9]|1[0-2])[/-](?:0?[1-9]|[12]\d|3[01]))\b""",
    RegexOption.IGNORE_CASE
  )
  private val AGE_90_PLUS_UNIT_REGEX = Regex(
    """\b(9\d|1[0-2]\d)(?=\s*(?:yo|y/o|yrs\.?|years?\s+old|-year-old)\b)""",
    RegexOption.IGNORE_CASE
  )
  private val AGE_90_PLUS_PREFIX_REGEX = Regex(
    """\b(?:Age|Aged)\s*:?\s*(9\d|1[0-2]\d)\b""",
    RegexOption.IGNORE_CASE
  )

  // Pass 5: Sub-state geography (Street addresses + strict ZIP / US State postal abbreviation + ZIP+4)
  private val STREET_ADDRESS_REGEX = Regex(
    """\b\d{1,6}\s+(?:[A-Z][a-zA-Z0-9.]*\s+){1,4}(?:St(?:reet)?|Ave(?:nue)?|Blvd|Boulevard|Rd|Road|Dr(?:ive)?|Ln|Lane|Ct|Court|Way|Pl(?:ace)?|Pkwy|Parkway|Cir(?:cle)?)\b(?:\s*,?\s*(?:Apt|Unit|Suite|Ste|#)\s*[A-Za-z0-9-]+)?"""
  )
  // Case-insensitive ONLY on explicit "ZIP" / "ZIP code"; US state/territory codes must be exact uppercase!
  private val EXPLICIT_ZIP_KEYWORD_REGEX = Regex(
    """\bZIP(?:\s+code)?\s*[:#]?\s*(\d{5}(?:-\d{4})?)\b""",
    RegexOption.IGNORE_CASE
  )
  private val US_STATE_POSTAL_ZIP_REGEX = Regex(
    """\b(?:AL|AK|AZ|AR|CA|CO|CT|DE|DC|FL|GA|HI|ID|IL|IN|IA|KS|KY|LA|ME|MD|MA|MI|MN|MS|MO|MT|NE|NV|NH|NJ|NM|NY|NC|ND|OH|OK|OR|PA|PR|RI|SC|SD|TN|TX|UT|VT|VA|VI|WA|WV|WI|WY)\s+(\d{5}(?:-\d{4})?)\b"""
  )
  private val ZIP_PLUS_4_REGEX = Regex(
    """\b(\d{5}-\d{4})\b"""
  )

  // Pass 6: Device serials, MAC, 17-char VIN, 15-digit Luhn IMEI, vehicle plates, full-face photo refs
  private val MAC_REGEX = Regex(
    """\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b"""
  )
  private val VIN_REGEX = Regex(
    """\b(?:VIN\s*[:#]?\s*)?([A-HJ-NPR-Z0-9]{17})\b"""
  )
  private val IMEI_CANDIDATE_REGEX = Regex(
    """\b(IMEI\s*[:#]?\s*)?(\d{15})\b""",
    RegexOption.IGNORE_CASE
  )
  private val ANCHORED_DEVICE_VEH_REGEX = Regex(
    """\b(?:Serial(?:\s*No\.?)?|SN|License\s+Plate|Plate\s*#?|Device\s*ID|Voiceprint|FingerprintHash|PhotoURI|FaceImg)\s*[:#=-]\s*[A-Za-z0-9._/-]{4,32}\b""",
    RegexOption.IGNORE_CASE
  )

  internal fun runPasses1To6(
    input: CharSequence,
    occupied: BooleanArray,
    session: FirewallSession,
    checkDeadline: () -> Unit
  ): List<PendingSpan> {
    val spans = mutableListOf<PendingSpan>()

    // Pass 1: PHI_SSN (numeric + obfuscated digit-word forms)
    checkDeadline()
    for (match in SSN_REGEX.findAll(input)) {
      val digits = match.value.filter { it.isDigit() }
      if (digits.length == 9) {
        claimIfFree(
          occupied = occupied,
          start = match.range.first,
          endExclusive = match.range.last + 1,
          ruleId = RuleId.PHI_SSN,
          tokenProvider = { session.tokenFor("SSN", digits) },
          out = spans
        )
      }
    }
    for (match in OBFUSCATED_SSN_REGEX.findAll(input)) {
      val decoded = decodeObfuscatedSsn(match.value)
      if (decoded != null) {
        claimIfFree(
          occupied = occupied,
          start = match.range.first,
          endExclusive = match.range.last + 1,
          ruleId = RuleId.PHI_SSN,
          tokenProvider = { session.tokenFor("SSN", decoded) },
          out = spans
        )
      }
    }

    // Pass 2: PHI_MRN_ACCT
    checkDeadline()
    for (match in MRN_ACCT_REGEX.findAll(input)) {
      val prefix = match.groupValues[1]
      val idToken = match.groupValues[2]
      if (idToken.any { it.isDigit() }) {
        val category = if (prefix.startsWith("MRN", ignoreCase = true) ||
          prefix.startsWith("Medical", ignoreCase = true)
        ) "MRN" else "ID"
        claimIfFree(
          occupied = occupied,
          start = match.range.first,
          endExclusive = match.range.last + 1,
          ruleId = RuleId.PHI_MRN_ACCT,
          tokenProvider = { session.tokenFor(category, idToken) },
          out = spans
        )
      }
    }

    // Pass 3: PHI_CONTACT
    checkDeadline()
    for (regex in listOf(URL_REGEX, EMAIL_REGEX, IPV6_REGEX, IPV4_REGEX, PHONE_FAX_REGEX)) {
      for (match in regex.findAll(input)) {
        val matchedVal = match.value
        claimIfFree(
          occupied = occupied,
          start = match.range.first,
          endExclusive = match.range.last + 1,
          ruleId = RuleId.PHI_CONTACT,
          tokenProvider = { session.tokenFor("CONTACT", matchedVal) },
          out = spans
        )
      }
    }

    // Pass 4: PHI_DATE_AGE
    checkDeadline()
    for (match in NUMERIC_MDY_DATE_REGEX.findAll(input)) {
      val year = match.groupValues[3]
      claimIfFree(
        occupied = occupied,
        start = match.range.first,
        endExclusive = match.range.last + 1,
        ruleId = RuleId.PHI_DATE_AGE,
        tokenProvider = { "[YEAR:$year]" },
        out = spans
      )
    }
    for (match in NUMERIC_YMD_DATE_REGEX.findAll(input)) {
      val year = match.groupValues[1]
      claimIfFree(
        occupied = occupied,
        start = match.range.first,
        endExclusive = match.range.last + 1,
        ruleId = RuleId.PHI_DATE_AGE,
        tokenProvider = { "[YEAR:$year]" },
        out = spans
      )
    }
    for (dateRegex in listOf(NAMED_MONTH_DATE_REGEX, DAY_FIRST_MONTH_DATE_REGEX)) {
      for (match in dateRegex.findAll(input)) {
        val year = match.groupValues[1]
        val matchedVal = match.value
        claimIfFree(
          occupied = occupied,
          start = match.range.first,
          endExclusive = match.range.last + 1,
          ruleId = RuleId.PHI_DATE_AGE,
          tokenProvider = { if (year.isNotEmpty()) "[YEAR:$year]" else session.tokenFor("DATE", matchedVal) },
          out = spans
        )
      }
    }
    for (match in ANCHORED_SHORT_DOB_REGEX.findAll(input)) {
      val dateGroup = match.groups[1] ?: continue
      val dateVal = dateGroup.value
      claimIfFree(
        occupied = occupied,
        start = dateGroup.range.first,
        endExclusive = dateGroup.range.last + 1,
        ruleId = RuleId.PHI_DATE_AGE,
        tokenProvider = { session.tokenFor("DATE", dateVal) },
        out = spans
      )
    }
    for (match in AGE_90_PLUS_UNIT_REGEX.findAll(input)) {
      claimIfFree(
        occupied = occupied,
        start = match.range.first,
        endExclusive = match.range.last + 1,
        ruleId = RuleId.PHI_DATE_AGE,
        tokenProvider = { "90+" },
        out = spans
      )
    }
    for (match in AGE_90_PLUS_PREFIX_REGEX.findAll(input)) {
      val ageGroup = match.groups[1] ?: continue
      claimIfFree(
        occupied = occupied,
        start = ageGroup.range.first,
        endExclusive = ageGroup.range.last + 1,
        ruleId = RuleId.PHI_DATE_AGE,
        tokenProvider = { "90+" },
        out = spans
      )
    }

    // Pass 5: PHI_GEO
    checkDeadline()
    for (match in STREET_ADDRESS_REGEX.findAll(input)) {
      val matchedVal = match.value
      claimIfFree(
        occupied = occupied,
        start = match.range.first,
        endExclusive = match.range.last + 1,
        ruleId = RuleId.PHI_GEO,
        tokenProvider = { session.tokenFor("GEO", matchedVal) },
        out = spans
      )
    }
    for (zipRegex in listOf(EXPLICIT_ZIP_KEYWORD_REGEX, US_STATE_POSTAL_ZIP_REGEX)) {
      for (match in zipRegex.findAll(input)) {
        val zipGroup = match.groups[1] ?: continue
        val prefix3 = zipGroup.value.take(3)
        val safePrefix = if (prefix3 in RESTRICTED_ZIP_PREFIXES) "000" else prefix3
        claimIfFree(
          occupied = occupied,
          start = zipGroup.range.first,
          endExclusive = zipGroup.range.last + 1,
          ruleId = RuleId.PHI_GEO,
          tokenProvider = { "[ZIP_$safePrefix]" },
          out = spans
        )
      }
    }
    for (match in ZIP_PLUS_4_REGEX.findAll(input)) {
      val prefix3 = match.value.take(3)
      val safePrefix = if (prefix3 in RESTRICTED_ZIP_PREFIXES) "000" else prefix3
      claimIfFree(
        occupied = occupied,
        start = match.range.first,
        endExclusive = match.range.last + 1,
        ruleId = RuleId.PHI_GEO,
        tokenProvider = { "[ZIP_$safePrefix]" },
        out = spans
      )
    }

    // Pass 6: PHI_DEVICE_VEH
    checkDeadline()
    for (match in MAC_REGEX.findAll(input)) {
      val matchedVal = match.value
      claimIfFree(
        occupied = occupied,
        start = match.range.first,
        endExclusive = match.range.last + 1,
        ruleId = RuleId.PHI_DEVICE_VEH,
        tokenProvider = { session.tokenFor("DEVICE", matchedVal) },
        out = spans
      )
    }
    for (match in VIN_REGEX.findAll(input)) {
      val vin = match.groupValues[1]
      val anchored = match.value.startsWith("VIN", ignoreCase = true)
      val letterCount = vin.count { it.isLetter() }
      val digitCount = vin.count { it.isDigit() }
      if (anchored || (letterCount >= 3 && digitCount >= 4)) {
        claimIfFree(
          occupied = occupied,
          start = match.range.first,
          endExclusive = match.range.last + 1,
          ruleId = RuleId.PHI_DEVICE_VEH,
          tokenProvider = { session.tokenFor("DEVICE", vin) },
          out = spans
        )
      }
    }
    for (match in IMEI_CANDIDATE_REGEX.findAll(input)) {
      val hasAnchor = match.groupValues[1].isNotEmpty()
      val digits = match.groupValues[2]
      if (hasAnchor || isValidLuhn(digits)) {
        claimIfFree(
          occupied = occupied,
          start = match.range.first,
          endExclusive = match.range.last + 1,
          ruleId = RuleId.PHI_DEVICE_VEH,
          tokenProvider = { session.tokenFor("DEVICE", digits) },
          out = spans
        )
      }
    }
    for (match in ANCHORED_DEVICE_VEH_REGEX.findAll(input)) {
      val matchedVal = match.value
      claimIfFree(
        occupied = occupied,
        start = match.range.first,
        endExclusive = match.range.last + 1,
        ruleId = RuleId.PHI_DEVICE_VEH,
        tokenProvider = { session.tokenFor("DEVICE", matchedVal) },
        out = spans
      )
    }

    return spans
  }

  /**
   * Post-Scan Verification Invariant: re-runs Passes 1-3 on scrubbed output to verify no high-severity
   * identifier survived or emerged from overlapping edits.
   */
  fun findResidualHighSeverityRules(scrubbedOutput: CharSequence): Set<RuleId> {
    val residual = mutableSetOf<RuleId>()
    if (SSN_REGEX.findAll(scrubbedOutput).any { it.value.count(Char::isDigit) == 9 } ||
      OBFUSCATED_SSN_REGEX.findAll(scrubbedOutput).any { decodeObfuscatedSsn(it.value) != null }
    ) {
      residual += RuleId.PHI_SSN
    }
    if (MRN_ACCT_REGEX.findAll(scrubbedOutput).any { m -> m.groupValues[2].any(Char::isDigit) }) {
      residual += RuleId.PHI_MRN_ACCT
    }
    val hasContact = URL_REGEX.containsMatchIn(scrubbedOutput) ||
      EMAIL_REGEX.containsMatchIn(scrubbedOutput) ||
      IPV6_REGEX.containsMatchIn(scrubbedOutput) ||
      IPV4_REGEX.containsMatchIn(scrubbedOutput) ||
      PHONE_FAX_REGEX.containsMatchIn(scrubbedOutput)
    if (hasContact) {
      residual += RuleId.PHI_CONTACT
    }
    return residual
  }

  private fun decodeObfuscatedSsn(candidate: String): String? {
    if (!candidate.any { it.isLetter() }) return null
    val sb = StringBuilder(9)
    for (tokenMatch in DIGIT_TOKEN_EXTRACTOR.findAll(candidate)) {
      val tok = tokenMatch.value.lowercase()
      val digit = if (tok.length == 1 && tok[0].isDigit()) {
        tok[0]
      } else {
        DIGIT_WORD_MAP[tok] ?: return null
      }
      sb.append(digit)
    }
    if (sb.length != 9) return null
    val digits = sb.toString()
    val area = digits.substring(0, 3)
    val group = digits.substring(3, 5)
    val serial = digits.substring(5, 9)
    if (area == "000" || area == "666" || area.startsWith("9")) return null
    if (group == "00" || serial == "0000") return null
    return digits
  }

  fun isValidLuhn(digits: String): Boolean {
    if (digits.isEmpty() || !digits.all { it.isDigit() }) return false
    var sum = 0
    var doubleDigit = false
    for (i in digits.length - 1 downTo 0) {
      var n = digits[i] - '0'
      if (doubleDigit) {
        n *= 2
        if (n > 9) n -= 9
      }
      sum += n
      doubleDigit = !doubleDigit
    }
    return sum % 10 == 0
  }

  internal fun claimIfFree(
    occupied: BooleanArray,
    start: Int,
    endExclusive: Int,
    ruleId: RuleId,
    tokenProvider: () -> String,
    out: MutableList<PendingSpan>,
    isAmbiguousName: Boolean = false
  ): Boolean {
    if (start < 0 || endExclusive > occupied.size || start >= endExclusive) return false
    for (i in start until endExclusive) {
      if (occupied[i]) return false
    }
    for (i in start until endExclusive) {
      occupied[i] = true
    }
    out += PendingSpan(
      ruleId = ruleId,
      startOffset = start,
      endOffset = endExclusive,
      tokenProvider = tokenProvider,
      isAmbiguousName = isAmbiguousName
    )
    return true
  }
}
