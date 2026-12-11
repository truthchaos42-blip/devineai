package com.devineai.core.verifier

/**
 * Stage 2 — Deterministic Structural & Semantic Lab Verifier.
 *
 * Operates exclusively on [CodeSanitizer]-stripped code so comments, character escapes, and string
 * literals can never spoof keep-rule assertions, try/catch blocks, or null-safety checks.
 */
object LabVerifier {

  private val SHRINK_SAFE_KEEP_DIRECTIVES = setOf(
    "-keep",
    "-keepclassmembers",
    "-keepclasseswithmembers"
  )

  private val OBFUSCATION_ONLY_KEEP_DIRECTIVES = setOf(
    "-keepclassmembernames",
    "-keepclasseswithmembernames",
    "-keepnames"
  )

  private val ALL_KEEP_DIRECTIVES = SHRINK_SAFE_KEEP_DIRECTIVES + OBFUSCATION_ONLY_KEEP_DIRECTIVES

  private val BROAD_ROOT_PREFIXES = setOf(
    "*",
    "**",
    "java.*",
    "java.**",
    "kotlin.*",
    "kotlin.**",
    "kotlinx.*",
    "kotlinx.**",
    "android.*",
    "android.**",
    "androidx.*",
    "androidx.**",
    "com.*",
    "com.**",
    "org.*",
    "org.**"
  )

  private val CATCH_KEYWORD_REGEX = Regex("""\bcatch\b""")
  private val TRY_KEYWORD_REGEX = Regex("""\btry\b""")
  private val NULL_SAFETY_TOKEN_REGEX = Regex(
    """(?:\?\.|\?:|\brequireNotNull\s*\(|\bcheckNotNull\s*\(|!=\s*null\b|==\s*null\b)"""
  )
  private val IF_ANNOTATION_REGEX = Regex("""@([A-Za-z_][A-Za-z0-9_.$]*)""")

  /**
   * Validates ProGuard / R8 keep rules for Crash Triage Academy labs.
   */
  fun verifyProguardKeepRule(
    rawRules: String,
    spec: ProguardRuleSpec
  ): VerificationVerdict {
    val sanitized = CodeSanitizer.sanitizeProguard(rawRules)
    if (sanitized.isEmpty()) {
      return VerificationVerdict.fail(
        code = VerificationFailureCode.EMPTY_OR_SPOOFED_INPUT,
        message = "No active ProGuard/R8 rules remained after comment stripping.",
        sanitizedPreview = sanitized
      )
    }

    val clauses = splitProguardDirectives(sanitized)
    val keepClauses = clauses.filter { it.directive in ALL_KEEP_DIRECTIVES }
    if (keepClauses.isEmpty()) {
      return VerificationVerdict.fail(
        code = VerificationFailureCode.MISSING_KEEP_DIRECTIVE,
        message = "Expected a -keep / -keepclassmembers directive targeting ${spec.targetClassName}.",
        sanitizedPreview = sanitized
      )
    }

    // 1. Validate conditional `-if @Annotation` backreferences against allowed whitelist
    for (clause in keepClauses) {
      if (clause.isConditionalBackref) {
        val ann = clause.conditionalAnnotation
        if (ann == null || ann !in spec.allowedConditionalAnnotations) {
          return VerificationVerdict.fail(
            code = VerificationFailureCode.DISALLOWED_CONDITIONAL_ANNOTATION,
            message = "Conditional -if annotation '@${ann ?: "unknown"}' is not permitted for ${spec.targetClassName} (allowed: ${spec.allowedConditionalAnnotations}).",
            sanitizedPreview = sanitized
          )
        }
      }
    }

    // 2. Reject overly broad wildcard rules across ANY non-whitelisted -keep clause
    for (clause in keepClauses) {
      if (!clause.isConditionalBackref && isOverlyBroadClassSpec(clause.classTarget, spec.targetClassName)) {
        return VerificationVerdict.fail(
          code = VerificationFailureCode.TOO_BROAD_KEEP_RULE,
          message = "Overly broad wildcard keep rule '${clause.classTarget}' disables R8 shrinking across unrelated classes.",
          sanitizedPreview = sanitized
        )
      }
    }

    // 3. Locate keep directive matching the exact target class (or whitelisted conditional <1> rule)
    val matchingClauses = keepClauses.filter { clause ->
      matchesTargetClass(clause, spec)
    }
    if (matchingClauses.isEmpty()) {
      return VerificationVerdict.fail(
        code = VerificationFailureCode.TARGET_CLASS_MISMATCH,
        message = "Keep rule does not target required class '${spec.targetClassName}'.",
        sanitizedPreview = sanitized
      )
    }

    // 4. Reject `-keep*names` directives that fail to prevent R8 full-mode shrinking
    if (matchingClauses.none { it.directive in SHRINK_SAFE_KEEP_DIRECTIVES }) {
      return VerificationVerdict.fail(
        code = VerificationFailureCode.SHRINKING_UNSAFE_KEEPNAMES,
        message = "Obfuscation-only '${matchingClauses.first().directive}' still allows R8 full mode to delete unused classes/members; use -keep or -keepclassmembers.",
        sanitizedPreview = sanitized
      )
    }

    // 5. Verify member preservation block ({ *; }, <fields>, <init>, Companion, serializer()) when required
    if (spec.requireMemberPreservation) {
      val hasValidMembers = matchingClauses.any { clause ->
        clause.directive in SHRINK_SAFE_KEEP_DIRECTIVES && hasEffectiveMemberSpec(clause.memberBlock)
      }
      if (!hasValidMembers) {
        return VerificationVerdict.fail(
          code = VerificationFailureCode.MISSING_MEMBER_KEEP,
          message = "Class-only keep rule omits member preservation (e.g., '{ *; }', '<fields>;', '<init>', or Companion serializer).",
          sanitizedPreview = sanitized
        )
      }
    }

    return VerificationVerdict.pass(
      message = "Verified structural R8 keep rule for ${spec.targetClassName}.",
      sanitizedPreview = sanitized
    )
  }

  /**
   * Validates Kotlin crash-fix submissions against comment/string/char-escape spoofing, empty try
   * or catch blocks, unsafe `!!` operators (including chained/parenthesized expressions), and
   * missing null-safety / exception handling constructs.
   */
  fun verifyKotlinCrashFix(
    rawKotlinCode: String,
    spec: KotlinCrashFixSpec = KotlinCrashFixSpec(requireNullSafety = true)
  ): VerificationVerdict {
    val sanitized = CodeSanitizer.sanitizeKotlin(rawKotlinCode)
    val trimmed = sanitized.trim()
    if (trimmed.isEmpty()) {
      return VerificationVerdict.fail(
        code = VerificationFailureCode.EMPTY_OR_SPOOFED_INPUT,
        message = "No executable Kotlin tokens remained after stripping comments and string literals.",
        sanitizedPreview = trimmed
      )
    }

    // 1. Reject ANY bare `!!` non-null assertion in sanitized code (catches `(payload)!!` and `payload.user!!`)
    if (spec.forbidNonNullAssertion && sanitized.contains("!!")) {
      return VerificationVerdict.fail(
        code = VerificationFailureCode.UNSAFE_NON_NULL_ASSERTION,
        message = "Unsafe non-null assertion (!!) detected; use safe calls (?.), Elvis (?:), or requireNotNull.",
        sanitizedPreview = trimmed
      )
    }

    // 2. Inspect every `try { ... }` and `catch (...) { ... }` block
    val tryInspections = inspectTryBlocks(sanitized)
    val catchInspections = inspectCatchBlocks(sanitized)

    if (tryInspections.any { it.isEmptyBody }) {
      return VerificationVerdict.fail(
        code = VerificationFailureCode.EMPTY_TRY_BLOCK,
        message = "Empty try {} block leaves crashing code unguarded outside the try scope.",
        sanitizedPreview = trimmed
      )
    }

    if (catchInspections.any { it.isEmptyBody }) {
      return VerificationVerdict.fail(
        code = VerificationFailureCode.EMPTY_CATCH_BLOCK,
        message = "Empty catch block swallows exceptions silently; log, recover, or surface structured state.",
        sanitizedPreview = trimmed
      )
    }

    // 3. Enforce try/catch requirement when specified
    if (spec.requireTryCatch) {
      if (tryInspections.isEmpty() ||
        tryInspections.any { !it.isWellFormed } ||
        catchInspections.isEmpty() ||
        catchInspections.any { !it.isWellFormed }
      ) {
        return VerificationVerdict.fail(
          code = VerificationFailureCode.MISSING_TRY_CATCH,
          message = "Expected a structured try/catch block with non-empty try and catch bodies.",
          sanitizedPreview = trimmed
        )
      }
    }

    // 4. Enforce genuine null-safety constructs when specified
    if (spec.requireNullSafety && !NULL_SAFETY_TOKEN_REGEX.containsMatchIn(sanitized)) {
      return VerificationVerdict.fail(
        code = VerificationFailureCode.MISSING_NULL_SAFETY,
        message = "Expected genuine null-safety operator (?., ?:, requireNotNull, or explicit null check).",
        sanitizedPreview = trimmed
      )
    }

    return VerificationVerdict.pass(
      message = "Verified structural Kotlin crash fix.",
      sanitizedPreview = trimmed
    )
  }

  private data class ProguardClause(
    val directive: String,
    val classTarget: String,
    val memberBlock: String?,
    val isConditionalBackref: Boolean,
    val conditionalAnnotation: String?
  )

  private fun splitProguardDirectives(sanitized: String): List<ProguardClause> {
    val rawDirectives = mutableListOf<String>()
    var braceDepth = 0
    var currentStart = -1

    var i = 0
    while (i < sanitized.length) {
      val ch = sanitized[i]
      val atDirectiveBoundary = ch == '-' &&
        braceDepth == 0 &&
        (i == 0 || sanitized[i - 1].isWhitespace()) &&
        i + 1 < sanitized.length &&
        sanitized[i + 1].isLetter()

      if (atDirectiveBoundary) {
        if (currentStart >= 0) {
          rawDirectives += sanitized.substring(currentStart, i).trim()
        }
        currentStart = i
      } else if (ch == '{') {
        braceDepth += 1
      } else if (ch == '}') {
        braceDepth = (braceDepth - 1).coerceAtLeast(0)
      }
      i += 1
    }
    if (currentStart >= 0) {
      rawDirectives += sanitized.substring(currentStart).trim()
    }

    val clauses = mutableListOf<ProguardClause>()
    var pendingIfAnnotation: String? = null
    var sawPendingIf = false

    for (raw in rawDirectives) {
      val firstSpace = raw.indexOf(' ')
      val directive = (if (firstSpace > 0) raw.substring(0, firstSpace) else raw).substringBefore(',')
      val rest = if (firstSpace > 0) raw.substring(firstSpace + 1).trim() else ""

      if (directive == "-if") {
        sawPendingIf = true
        pendingIfAnnotation = IF_ANNOTATION_REGEX.find(rest)?.groupValues?.get(1)
        continue
      }

      val openBrace = rest.indexOf('{')
      val closeBrace = if (openBrace >= 0) rest.lastIndexOf('}') else -1
      val headerPart = if (openBrace >= 0) rest.substring(0, openBrace).trim() else rest
      val memberPart = if (openBrace >= 0 && closeBrace > openBrace) {
        rest.substring(openBrace + 1, closeBrace).trim()
      } else {
        null
      }

      val classTarget = extractClassTarget(headerPart)
      val usesBackref = sawPendingIf && classTarget.startsWith("<")
      clauses += ProguardClause(
        directive = directive,
        classTarget = classTarget,
        memberBlock = memberPart,
        isConditionalBackref = usesBackref,
        conditionalAnnotation = if (usesBackref) pendingIfAnnotation else null
      )
      sawPendingIf = false
      pendingIfAnnotation = null
    }

    return clauses
  }

  private fun extractClassTarget(headerPart: String): String {
    if (headerPart.isEmpty()) return ""
    val tokens = headerPart.split(' ').filter { it.isNotBlank() }
    val classKeywordIdx = tokens.indexOfLast {
      it == "class" || it == "interface" || it == "enum" || it == "@interface"
    }
    if (classKeywordIdx < 0 || classKeywordIdx + 1 >= tokens.size) return tokens.lastOrNull() ?: ""
    return tokens[classKeywordIdx + 1]
  }

  private fun isOverlyBroadClassSpec(classTarget: String, expectedTarget: String): Boolean {
    if (classTarget.isEmpty()) return false
    val normalized = classTarget.lowercase()
    if (normalized in BROAD_ROOT_PREFIXES) return true

    if (classTarget.contains("**") || classTarget.contains('*')) {
      val literalPrefix = classTarget.substringBefore('*').trimEnd('.')
      val segmentCount = if (literalPrefix.isEmpty()) 0 else literalPrefix.split('.').size
      val expectedPkg = expectedTarget.substringBeforeLast('.', missingDelimiterValue = "")
      if (segmentCount < 2) return true
      if (expectedPkg.isNotEmpty() && !expectedPkg.startsWith(literalPrefix) && !literalPrefix.startsWith(expectedPkg)) {
        return true
      }
      if (classTarget.endsWith(".**") && literalPrefix != expectedPkg) {
        return true
      }
    }
    return false
  }

  private fun matchesTargetClass(clause: ProguardClause, spec: ProguardRuleSpec): Boolean {
    if (clause.isConditionalBackref) {
      return clause.conditionalAnnotation != null &&
        clause.conditionalAnnotation in spec.allowedConditionalAnnotations
    }
    val actual = clause.classTarget
    val expected = spec.targetClassName
    if (actual == expected) return true
    if (actual == "$expected\$\$serializer" || actual == "$expected\$Companion") return true

    if (spec.allowTargetPackageWildcard && actual.endsWith(".*")) {
      val pkg = actual.removeSuffix(".*")
      val expectedPkg = expected.substringBeforeLast('.', "")
      if (pkg.isNotEmpty() && pkg == expectedPkg) return true
    }
    return false
  }

  private fun hasEffectiveMemberSpec(memberBlock: String?): Boolean {
    if (memberBlock == null) return false
    val cleaned = memberBlock.replace(";", " ").trim()
    if (cleaned.isEmpty()) return false
    return cleaned == "*" ||
      cleaned.contains("<fields>") ||
      cleaned.contains("<methods>") ||
      cleaned.contains("<init>") ||
      cleaned.contains("Companion") ||
      cleaned.contains("serializer") ||
      cleaned.contains("(") ||
      cleaned.split(' ').count { it.isNotBlank() } >= 2
  }

  private data class BlockInspection(
    val isWellFormed: Boolean,
    val isEmptyBody: Boolean
  )

  private fun inspectTryBlocks(sanitized: String): List<BlockInspection> {
    val results = mutableListOf<BlockInspection>()
    for (match in TRY_KEYWORD_REGEX.findAll(sanitized)) {
      var cursor = match.range.last + 1
      while (cursor < sanitized.length && sanitized[cursor].isWhitespace()) cursor++
      if (cursor >= sanitized.length || sanitized[cursor] != '{') {
        results += BlockInspection(isWellFormed = false, isEmptyBody = true)
        continue
      }
      val closeBrace = findMatchingDelimiter(sanitized, cursor, '{', '}')
      if (closeBrace < 0) {
        results += BlockInspection(isWellFormed = false, isEmptyBody = true)
        continue
      }
      val bodyContent = sanitized.substring(cursor + 1, closeBrace)
        .replace(";", "")
        .trim()
      results += BlockInspection(
        isWellFormed = true,
        isEmptyBody = bodyContent.isEmpty()
      )
    }
    return results
  }

  private fun inspectCatchBlocks(sanitized: String): List<BlockInspection> {
    val results = mutableListOf<BlockInspection>()
    for (match in CATCH_KEYWORD_REGEX.findAll(sanitized)) {
      var cursor = match.range.last + 1
      while (cursor < sanitized.length && sanitized[cursor].isWhitespace()) cursor++
      if (cursor >= sanitized.length || sanitized[cursor] != '(') {
        results += BlockInspection(isWellFormed = false, isEmptyBody = true)
        continue
      }

      val closeParen = findMatchingDelimiter(sanitized, cursor, '(', ')')
      if (closeParen < 0) {
        results += BlockInspection(isWellFormed = false, isEmptyBody = true)
        continue
      }

      cursor = closeParen + 1
      while (cursor < sanitized.length && sanitized[cursor].isWhitespace()) cursor++
      if (cursor >= sanitized.length || sanitized[cursor] != '{') {
        results += BlockInspection(isWellFormed = false, isEmptyBody = true)
        continue
      }

      val closeBrace = findMatchingDelimiter(sanitized, cursor, '{', '}')
      if (closeBrace < 0) {
        results += BlockInspection(isWellFormed = false, isEmptyBody = true)
        continue
      }

      val bodyContent = sanitized.substring(cursor + 1, closeBrace)
        .replace(";", "")
        .trim()
      results += BlockInspection(
        isWellFormed = true,
        isEmptyBody = bodyContent.isEmpty()
      )
    }
    return results
  }

  private fun findMatchingDelimiter(text: String, openIdx: Int, openChar: Char, closeChar: Char): Int {
    var depth = 0
    for (i in openIdx until text.length) {
      val c = text[i]
      if (c == openChar) {
        depth++
      } else if (c == closeChar) {
        depth--
        if (depth == 0) return i
      }
    }
    return -1
  }
}
