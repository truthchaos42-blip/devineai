package com.devineai.core.retrace

/**
 * Stack-frame and full stack-trace de-obfuscator backed by [MappingIndex].
 *
 * Capabilities:
 * - Validates `r8-map-id-<id>` in stack frames against `# pg_map_id:` in `mapping.txt`.
 * - Expands inlined method chains in innermost -> outermost call order.
 * - Interpolates line ranges (`2:5:...validate(double):19:22 -> a`).
 * - Emits `AMBIGUOUS` candidate lists when incoming stack frames omit line numbers (`Unknown Source`).
 * - Preserves `isSynthesized` metadata for compiler-generated bridges/lambdas.
 */
class StackTraceRetracer(
  private val index: MappingIndex
) {

  companion object {
    private const val R8_MAP_ID_PREFIX = "r8-map-id-"

    // Matches raw adb logcat lines ("12-08 ... E AndroidRuntime: \tat a.b.c.a(r8-map-id-abc:2)"),
    // Java module prefixes ("at app//a.b.c.a(...)"), and bare frames ("a.b.c.a(Unknown Source)").
    private val LOGCAT_AT_PREFIX_REGEX = Regex("""^.*?\bat\s+""")
    private val STACK_FRAME_REGEX = Regex(
      """^(?:[A-Za-z0-9_.-]+//)?([A-Za-z0-9_$]+(?:\.[A-Za-z0-9_$]+)*)\.([A-Za-z0-9_$<>]+)\(([^)]*)\)\s*$"""
    )
  }

  fun retraceTrace(stackTrace: String): RetraceResult {
    val allFrames = mutableListOf<RetracedFrame>()
    val warnings = LinkedHashSet<RetraceWarning>()
    val traceMapIds = LinkedHashSet<String>()

    if (index.malformedLinesSkipped > 0) {
      warnings += RetraceWarning.MALFORMED_MAPPING_LINES_SKIPPED
    }

    for (rawLine in stackTrace.lineSequence()) {
      val trimmed = rawLine.trim()
      if (trimmed.isEmpty()) continue
      val candidateFrame = if (trimmed.startsWith("at ") || trimmed.contains("\tat ") || trimmed.contains(" at ")) {
        LOGCAT_AT_PREFIX_REGEX.replaceFirst(trimmed, "")
      } else {
        trimmed
      }
      val match = STACK_FRAME_REGEX.matchEntire(candidateFrame) ?: continue

      val obfClass = match.groupValues[1]
      val obfMethod = match.groupValues[2]
      val locationPart = match.groupValues[3].trim()

      val parsedLoc = parseLocation(locationPart)
      if (parsedLoc.mapId != null) {
        traceMapIds += parsedLoc.mapId
        if (index.pgMapId != null && parsedLoc.mapId != index.pgMapId) {
          warnings += RetraceWarning.MAP_ID_MISMATCH
        }
      }

      allFrames += resolveFrame(
        obfClass = obfClass,
        obfMethod = obfMethod,
        fileHint = parsedLoc.fileName,
        obfLine = parsedLoc.lineNumber
      )
    }

    return RetraceResult(
      frames = allFrames,
      warnings = warnings,
      traceMapIds = traceMapIds,
      mappingPgMapId = index.pgMapId
    )
  }

  fun retraceSingleFrame(frameText: String): RetraceResult = retraceTrace(frameText)

  private fun resolveFrame(
    obfClass: String,
    obfMethod: String,
    fileHint: String?,
    obfLine: Int?
  ): List<RetracedFrame> {
    val classEntry = index.classesByObfuscated[obfClass]
    if (classEntry == null) {
      val simple = obfClass.substringAfterLast('.')
      return listOf(
        RetracedFrame(
          className = obfClass,
          simpleClassName = simple,
          methodName = obfMethod,
          sourceFile = fileHint,
          lineNumber = obfLine,
          signature = "$obfClass.$obfMethod",
          isSynthesized = false,
          isAmbiguous = false,
          isInlined = false,
          status = FrameResolutionStatus.UNMAPPED
        )
      )
    }

    val rangeGroups = classEntry.methods[obfMethod]
    if (rangeGroups.isNullOrEmpty()) {
      val origClass = classEntry.originalName
      val simple = origClass.substringAfterLast('.')
      val src = index.resolveSourceFile(origClass, classEntry.sourceFile)
      return listOf(
        RetracedFrame(
          className = origClass,
          simpleClassName = simple,
          methodName = obfMethod,
          sourceFile = src,
          lineNumber = obfLine,
          signature = "$origClass.$obfMethod",
          isSynthesized = classEntry.isSynthesized,
          isAmbiguous = false,
          isInlined = false,
          status = FrameResolutionStatus.UNMAPPED
        )
      )
    }

    // Case 1: Line number is missing (e.g. "Unknown Source" or "SourceFile")
    if (obfLine == null) {
      return buildAmbiguousResult(classEntry, rangeGroups)
    }

    // Case 2: Find matching line range groups
    val matchingGroups = rangeGroups.filter { it.matchesLine(obfLine) }
    if (matchingGroups.isEmpty()) {
      // Fallback: check line-numberless mappings if present, otherwise ambiguous overloads
      val unnumbered = rangeGroups.filter { it.obfStart < 0 }
      return if (unnumbered.size == 1 && unnumbered[0].chain.size == 1) {
        val m = unnumbered[0].chain[0]
        listOf(toRetracedFrame(classEntry, unnumbered[0], m, null, isInlined = false, isAmbiguous = false))
      } else {
        buildAmbiguousResult(classEntry, rangeGroups)
      }
    }

    // If multiple distinct non-chained overload groups matched the same line, mark ambiguous
    if (matchingGroups.size > 1) {
      return buildAmbiguousResult(classEntry, matchingGroups)
    }

    val group = matchingGroups[0]
    val isChain = group.chain.size > 1
    return group.chain.mapIndexed { idx, frameMapping ->
      val mappedLine = if (idx == group.chain.lastIndex) {
        // Outermost frame interpolates against the obfuscated range; inlined callees frequently
        // carry fixed 1-line call-site ranges (42:42) or interpolated ranges.
        group.mapOriginalLine(frameMapping, obfLine)
      } else {
        group.mapOriginalLine(frameMapping, obfLine)
      }
      toRetracedFrame(
        classEntry = classEntry,
        group = group,
        mapping = frameMapping,
        mappedLine = mappedLine,
        isInlined = isChain && idx < group.chain.lastIndex,
        isAmbiguous = false,
        statusOverride = if (isChain) FrameResolutionStatus.INLINED_CHAIN else FrameResolutionStatus.RESOLVED
      )
    }
  }

  private fun buildAmbiguousResult(
    classEntry: ClassEntry,
    groups: List<MethodRangeGroup>
  ): List<RetracedFrame> {
    // Collect distinct candidate method definitions (considering outermost method definitions per group)
    val distinctFrames = LinkedHashMap<String, MethodFrameMapping>()
    for (g in groups) {
      for (m in g.chain) {
        // Only direct members of the target class (or all candidates if none) participate in overload ambiguity
        if (m.inlinedClassName == null || groups.all { grp -> grp.chain.all { it.inlinedClassName != null } }) {
          val sig = m.signature(classEntry.originalName)
          distinctFrames.putIfAbsent(sig, m)
        }
      }
    }

    val candidateSignatures = distinctFrames.keys.toList()
    val isAmbiguous = candidateSignatures.size > 1 || groups.any { it.obfStart >= 0 }

    return distinctFrames.entries.map { (sig, m) ->
      val owner = m.inlinedClassName ?: classEntry.originalName
      val simple = owner.substringAfterLast('.')
      val src = index.resolveSourceFile(
        owner,
        if (owner == classEntry.originalName) classEntry.sourceFile else null
      )
      RetracedFrame(
        className = owner,
        simpleClassName = simple,
        methodName = m.methodName,
        sourceFile = src,
        lineNumber = null,
        signature = sig,
        isSynthesized = classEntry.isSynthesized || m.isSynthesized,
        isAmbiguous = isAmbiguous,
        isInlined = false,
        status = FrameResolutionStatus.AMBIGUOUS,
        candidates = candidateSignatures
      )
    }
  }

  private fun toRetracedFrame(
    classEntry: ClassEntry,
    group: MethodRangeGroup,
    mapping: MethodFrameMapping,
    mappedLine: Int?,
    isInlined: Boolean,
    isAmbiguous: Boolean,
    statusOverride: FrameResolutionStatus = FrameResolutionStatus.RESOLVED
  ): RetracedFrame {
    val owner = mapping.inlinedClassName ?: classEntry.originalName
    val simple = owner.substringAfterLast('.')
    val src = index.resolveSourceFile(
      owner,
      if (owner == classEntry.originalName) classEntry.sourceFile else null
    )
    return RetracedFrame(
      className = owner,
      simpleClassName = simple,
      methodName = mapping.methodName,
      sourceFile = src,
      lineNumber = mappedLine ?: group.mapOriginalLine(mapping, group.obfStart),
      signature = mapping.signature(classEntry.originalName),
      isSynthesized = classEntry.isSynthesized || mapping.isSynthesized,
      isAmbiguous = isAmbiguous,
      isInlined = isInlined,
      status = statusOverride
    )
  }

  private data class ParsedLocation(
    val fileName: String?,
    val mapId: String?,
    val lineNumber: Int?
  )

  private fun parseLocation(location: String): ParsedLocation {
    if (location.equals("Unknown Source", ignoreCase = true) ||
      location.equals("Native Method", ignoreCase = true) ||
      location.isEmpty()
    ) {
      return ParsedLocation(fileName = null, mapId = null, lineNumber = null)
    }

    val colonIdx = location.lastIndexOf(':')
    val filePart: String
    val lineNum: Int?
    if (colonIdx > 0) {
      filePart = location.substring(0, colonIdx).trim()
      lineNum = location.substring(colonIdx + 1).trim().toIntOrNull()
    } else {
      filePart = location
      lineNum = null
    }

    val mapId = if (filePart.startsWith(R8_MAP_ID_PREFIX)) {
      filePart.substring(R8_MAP_ID_PREFIX.length).ifEmpty { null }
    } else {
      null
    }

    val normalizedFile = if (mapId != null || filePart == "SourceFile") null else filePart
    return ParsedLocation(fileName = normalizedFile, mapId = mapId, lineNumber = lineNum)
  }
}
