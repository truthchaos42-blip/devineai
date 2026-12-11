package com.devineai.core.retrace

enum class RetraceWarning {
  MAP_ID_MISMATCH,
  MALFORMED_MAPPING_LINES_SKIPPED
}

enum class FrameResolutionStatus {
  RESOLVED,
  INLINED_CHAIN,
  AMBIGUOUS,
  UNMAPPED
}

data class MethodFrameMapping(
  /** Null when declaring class is identical to enclosing [ClassEntry.originalName] (saves heap). */
  val inlinedClassName: String?,
  val methodName: String,
  val returnType: String,
  val parameters: String,
  val origStart: Int,
  val origEnd: Int,
  val isSynthesized: Boolean = false
) {
  fun signature(defaultClassName: String): String {
    val owner = inlinedClassName ?: defaultClassName
    return "$returnType $owner.$methodName($parameters)"
  }
}

data class MethodRangeGroup(
  val obfStart: Int,
  val obfEnd: Int,
  /** Ordered from innermost inlined callee to outermost caller as emitted by R8. */
  val chain: List<MethodFrameMapping>
) {
  fun matchesLine(obfLine: Int): Boolean {
    if (obfStart < 0 || obfEnd < 0) return false
    return obfLine in obfStart..obfEnd
  }

  fun mapOriginalLine(frame: MethodFrameMapping, obfLine: Int): Int? {
    if (frame.origStart < 0) return null
    if (frame.origEnd <= frame.origStart || obfStart < 0) return frame.origStart
    return (frame.origStart + (obfLine - obfStart)).coerceIn(frame.origStart, frame.origEnd)
  }
}

data class FieldMapping(
  val originalName: String,
  val type: String,
  val isSynthesized: Boolean = false
)

data class ClassEntry(
  val originalName: String,
  val obfuscatedName: String,
  val sourceFile: String?,
  val isSynthesized: Boolean,
  val methods: Map<String, List<MethodRangeGroup>>,
  val fields: Map<String, FieldMapping> = emptyMap()
)

class MappingIndex(
  val pgMapId: String?,
  val compilerVersion: String?,
  val classesByObfuscated: Map<String, ClassEntry>,
  val sourceFilesByOriginalClass: Map<String, String>,
  val malformedLinesSkipped: Int
) {
  fun resolveSourceFile(originalClassName: String, fallbackSourceFile: String?): String {
    sourceFilesByOriginalClass[originalClassName]?.let { return it }
    if (fallbackSourceFile != null) return fallbackSourceFile
    val simpleName = originalClassName.substringAfterLast('.')
      .substringBefore('$')
    return "$simpleName.kt"
  }
}

data class RetracedFrame(
  val className: String,
  val simpleClassName: String,
  val methodName: String,
  val sourceFile: String?,
  val lineNumber: Int?,
  val signature: String,
  val isSynthesized: Boolean,
  val isAmbiguous: Boolean,
  val isInlined: Boolean,
  val status: FrameResolutionStatus,
  val candidates: List<String> = emptyList()
) {
  fun formatCompact(): String {
    val loc = when {
      sourceFile != null && lineNumber != null -> "$sourceFile:$lineNumber"
      sourceFile != null -> sourceFile
      else -> "Unknown Source"
    }
    return "$simpleClassName.$methodName($loc)"
  }

  fun formatStackLine(): String {
    val loc = when {
      sourceFile != null && lineNumber != null -> "$sourceFile:$lineNumber"
      sourceFile != null -> sourceFile
      else -> "Unknown Source"
    }
    return "at $className.$methodName($loc)"
  }
}

data class RetraceResult(
  val frames: List<RetracedFrame>,
  val warnings: Set<RetraceWarning>,
  val traceMapIds: Set<String>,
  val mappingPgMapId: String?
)
