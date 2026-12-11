package com.devineai.core.retrace

import java.io.BufferedReader
import java.io.InputStream
import java.io.Reader
import java.io.StringReader

/**
 * Streaming, single-pass R8 / ProGuard `mapping.txt` parser.
 *
 * Uses zero-regex index scanning inside `BufferedReader.useLines` so 15-20+ MB mapping files
 * parse in well under 500 ms with minimal heap footprint on both Android and desktop JVM.
 */
object R8MappingParser {

  private const val PG_MAP_ID_PREFIX = "# pg_map_id:"
  private const val COMPILER_VERSION_PREFIX = "# compiler_version:"
  private const val ARROW = " -> "

  fun parse(mappingText: String, includeFields: Boolean = false): MappingIndex =
    parse(StringReader(mappingText), includeFields)

  fun parse(inputStream: InputStream, includeFields: Boolean = false): MappingIndex =
    parse(inputStream.bufferedReader(Charsets.UTF_8), includeFields)

  fun parse(reader: Reader, includeFields: Boolean = false): MappingIndex {
    val buffered = if (reader is BufferedReader) reader else BufferedReader(reader, 32 * 1024)

    var pgMapId: String? = null
    var compilerVersion: String? = null
    var malformedCount = 0

    val classesByObf = HashMap<String, ClassEntry>(1024)
    val sourceByOrigClass = HashMap<String, String>(1024)

    var currentOrigClass: String? = null
    var currentObfClass: String? = null
    var currentSourceFile: String? = null
    var currentClassSynthesized = false
    var currentMethods = HashMap<String, MutableList<MutableRangeGroup>>()
    var currentFields = if (includeFields) HashMap<String, FieldMapping>() else null

    var lastAddedFrame: MutableFrame? = null
    var lastAddedFieldObf: String? = null
    var sawAnyMemberInCurrentClass = false

    fun flushCurrentClass() {
      val orig = currentOrigClass ?: return
      val obf = currentObfClass ?: return
      val cs = currentSourceFile
      if (cs != null) {
        sourceByOrigClass[orig] = cs
      }
      val frozenMethods = HashMap<String, List<MethodRangeGroup>>(currentMethods.size)
      for ((mName, groups) in currentMethods) {
        frozenMethods[mName] = groups.map { g ->
          MethodRangeGroup(
            obfStart = g.obfStart,
            obfEnd = g.obfEnd,
            chain = g.frames.map { it.toImmutable() }
          )
        }
      }
      classesByObf[obf] = ClassEntry(
        originalName = orig,
        obfuscatedName = obf,
        sourceFile = currentSourceFile,
        isSynthesized = currentClassSynthesized,
        methods = frozenMethods,
        fields = currentFields?.toMap() ?: emptyMap()
      )
    }

    buffered.useLines { lines ->
      for (rawLine in lines) {
        if (rawLine.isEmpty()) continue
        val firstNonWs = indexOfFirstNonWhitespace(rawLine)
        if (firstNonWs < 0) continue

        if (rawLine[firstNonWs] == '#') {
          // Header or R8 JSON metadata comment
          val comment = rawLine.substring(firstNonWs)
          when {
            comment.startsWith(PG_MAP_ID_PREFIX) -> {
              pgMapId = comment.substring(PG_MAP_ID_PREFIX.length).trim().ifEmpty { null }
            }
            comment.startsWith(COMPILER_VERSION_PREFIX) -> {
              compilerVersion = comment.substring(COMPILER_VERSION_PREFIX.length).trim().ifEmpty { null }
            }
            comment.contains("\"sourceFile\"") -> {
              extractJsonStringField(comment, "fileName")?.let { fileName ->
                currentSourceFile = fileName
              }
            }
            comment.contains("com.android.tools.r8.synthesized") -> {
              val frameRef = lastAddedFrame
              val fieldKey = lastAddedFieldObf
              val fieldsMap = currentFields
              when {
                frameRef != null -> frameRef.isSynthesized = true
                fieldKey != null && fieldsMap != null -> {
                  fieldsMap[fieldKey]?.let { prev ->
                    fieldsMap[fieldKey] = prev.copy(isSynthesized = true)
                  }
                }
                !sawAnyMemberInCurrentClass && currentOrigClass != null -> {
                  currentClassSynthesized = true
                }
              }
            }
          }
          continue
        }

        val isIndented = firstNonWs > 0
        if (!isIndented) {
          // Class header: "com.example.Foo -> a.b.c:"
          flushCurrentClass()
          currentOrigClass = null
          currentObfClass = null
          currentSourceFile = null
          currentClassSynthesized = false
          lastAddedFrame = null
          lastAddedFieldObf = null
          sawAnyMemberInCurrentClass = false

          val trimmed = rawLine.trimEnd()
          val arrowIdx = trimmed.indexOf(ARROW)
          if (arrowIdx <= 0 || !trimmed.endsWith(':')) {
            malformedCount++
            continue
          }
          val origClass = trimmed.substring(0, arrowIdx).trim()
          val obfClass = trimmed.substring(arrowIdx + ARROW.length, trimmed.length - 1).trim()
          if (origClass.isEmpty() || obfClass.isEmpty()) {
            malformedCount++
            continue
          }

          currentOrigClass = origClass
          currentObfClass = obfClass
          currentMethods = HashMap()
          currentFields = if (includeFields) HashMap() else null
        } else {
          // Indented class member line
          val enclosingOrig = currentOrigClass
          if (enclosingOrig == null) {
            malformedCount++
            continue
          }

          val arrowIdx = rawLine.indexOf(ARROW, firstNonWs)
          if (arrowIdx <= firstNonWs) {
            malformedCount++
            lastAddedFrame = null
            lastAddedFieldObf = null
            continue
          }

          val obfMember = rawLine.substring(arrowIdx + ARROW.length).trim()
          if (obfMember.isEmpty()) {
            malformedCount++
            lastAddedFrame = null
            lastAddedFieldObf = null
            continue
          }

          val leftSide = rawLine.substring(firstNonWs, arrowIdx).trim()
          val openParen = leftSide.indexOf('(')
          val closeParen = if (openParen >= 0) leftSide.indexOf(')', openParen + 1) else -1

          if (openParen < 0 && closeParen < 0) {
            // Field mapping: "type fieldName -> a" (no parentheses)
            sawAnyMemberInCurrentClass = true
            lastAddedFrame = null
            val fieldsMap = currentFields
            if (includeFields && fieldsMap != null) {
              val spaceIdx = leftSide.indexOf(' ')
              if (spaceIdx > 0 && spaceIdx < leftSide.length - 1) {
                val fieldType = leftSide.substring(0, spaceIdx).trim()
                val fieldOrig = leftSide.substring(spaceIdx + 1).trim()
                fieldsMap[obfMember] = FieldMapping(fieldOrig, fieldType)
                lastAddedFieldObf = obfMember
              } else {
                malformedCount++
                lastAddedFieldObf = null
              }
            } else {
              // Fast-skip field line to preserve heap unless validate syntax minimally
              val spaceIdx = leftSide.indexOf(' ')
              if (spaceIdx <= 0 || spaceIdx >= leftSide.length - 1) {
                malformedCount++
              }
              lastAddedFieldObf = null
            }
            continue
          }

          if (openParen <= 0 || closeParen < openParen) {
            malformedCount++
            lastAddedFrame = null
            lastAddedFieldObf = null
            continue
          }

          val parsedMember = parseMethodLeftSide(
            leftSide = leftSide,
            openParen = openParen,
            closeParen = closeParen,
            enclosingOrigClass = enclosingOrig
          )
          if (parsedMember == null) {
            malformedCount++
            lastAddedFrame = null
            lastAddedFieldObf = null
            continue
          }

          sawAnyMemberInCurrentClass = true
          lastAddedFieldObf = null

          val groupList = currentMethods.getOrPut(obfMember) { ArrayList(2) }
          val tailGroup = groupList.lastOrNull()
          val frame = parsedMember.frame
          // Consecutive lines sharing exact non-negative obfStart:obfEnd and -> obfMethod form an R8 inline chain
          if (tailGroup != null &&
            parsedMember.obfStart >= 0 &&
            tailGroup.obfStart == parsedMember.obfStart &&
            tailGroup.obfEnd == parsedMember.obfEnd
          ) {
            tailGroup.frames.add(frame)
          } else {
            groupList.add(
              MutableRangeGroup(
                obfStart = parsedMember.obfStart,
                obfEnd = parsedMember.obfEnd,
                frames = ArrayList<MutableFrame>(2).apply { add(frame) }
              )
            )
          }
          lastAddedFrame = frame
        }
      }
    }

    flushCurrentClass()

    return MappingIndex(
      pgMapId = pgMapId,
      compilerVersion = compilerVersion,
      classesByObfuscated = classesByObf,
      sourceFilesByOriginalClass = sourceByOrigClass,
      malformedLinesSkipped = malformedCount
    )
  }

  private class MutableFrame(
    val inlinedClassName: String?,
    val methodName: String,
    val returnType: String,
    val parameters: String,
    val origStart: Int,
    val origEnd: Int,
    var isSynthesized: Boolean = false
  ) {
    fun toImmutable(): MethodFrameMapping = MethodFrameMapping(
      inlinedClassName = inlinedClassName,
      methodName = methodName,
      returnType = returnType,
      parameters = parameters,
      origStart = origStart,
      origEnd = origEnd,
      isSynthesized = isSynthesized
    )
  }

  private class MutableRangeGroup(
    val obfStart: Int,
    val obfEnd: Int,
    val frames: MutableList<MutableFrame>
  )

  private class ParsedMethodLine(
    val obfStart: Int,
    val obfEnd: Int,
    val frame: MutableFrame
  )

  private fun parseMethodLeftSide(
    leftSide: String,
    openParen: Int,
    closeParen: Int,
    enclosingOrigClass: String
  ): ParsedMethodLine? {
    // Prefix before '(': "[obfStart:obfEnd:]returnType [inlinedClass.]methodName"
    var prefixStart = 0
    var obfStart = -1
    var obfEnd = -1

    if (leftSide[0].isDigit()) {
      val c1 = leftSide.indexOf(':')
      val c2 = if (c1 > 0) leftSide.indexOf(':', c1 + 1) else -1
      if (c1 <= 0 || c2 <= c1 + 1 || c2 >= openParen) return null
      obfStart = parsePositiveInt(leftSide, 0, c1)
      obfEnd = parsePositiveInt(leftSide, c1 + 1, c2)
      if (obfStart < 0 || obfEnd < 0) return null
      prefixStart = c2 + 1
    }

    val typeAndMethod = leftSide.substring(prefixStart, openParen).trim()
    val spaceIdx = typeAndMethod.lastIndexOf(' ')
    if (spaceIdx <= 0 || spaceIdx >= typeAndMethod.length - 1) return null

    val returnType = typeAndMethod.substring(0, spaceIdx).trim()
    val qualifiedMethod = typeAndMethod.substring(spaceIdx + 1).trim()
    if (returnType.isEmpty() || qualifiedMethod.isEmpty()) return null

    val dotIdx = qualifiedMethod.lastIndexOf('.')
    val inlinedClass: String?
    val methodName: String
    if (dotIdx > 0) {
      val owner = qualifiedMethod.substring(0, dotIdx)
      inlinedClass = if (owner == enclosingOrigClass) null else owner
      methodName = qualifiedMethod.substring(dotIdx + 1)
    } else {
      inlinedClass = null
      methodName = qualifiedMethod
    }
    if (methodName.isEmpty()) return null

    val parameters = leftSide.substring(openParen + 1, closeParen).trim()

    // Suffix after ')': "" or ":origStart" or ":origStart:origEnd"
    var origStart = -1
    var origEnd = -1
    if (closeParen + 1 < leftSide.length) {
      if (leftSide[closeParen + 1] != ':') return null
      val nextColon = leftSide.indexOf(':', closeParen + 2)
      if (nextColon < 0) {
        origStart = parsePositiveInt(leftSide, closeParen + 2, leftSide.length)
        if (origStart < 0) return null
        origEnd = origStart
      } else {
        origStart = parsePositiveInt(leftSide, closeParen + 2, nextColon)
        origEnd = parsePositiveInt(leftSide, nextColon + 1, leftSide.length)
        if (origStart < 0 || origEnd < 0) return null
      }
    }

    return ParsedMethodLine(
      obfStart = obfStart,
      obfEnd = obfEnd,
      frame = MutableFrame(
        inlinedClassName = inlinedClass,
        methodName = methodName,
        returnType = returnType,
        parameters = parameters,
        origStart = origStart,
        origEnd = origEnd
      )
    )
  }

  private fun parsePositiveInt(s: String, start: Int, end: Int): Int {
    if (start >= end) return -1
    var acc = 0
    for (i in start until end) {
      val ch = s[i]
      if (ch !in '0'..'9') return -1
      acc = acc * 10 + (ch - '0')
    }
    return acc
  }

  private fun indexOfFirstNonWhitespace(s: String): Int {
    for (i in s.indices) {
      if (!s[i].isWhitespace()) return i
    }
    return -1
  }

  private fun extractJsonStringField(comment: String, key: String): String? {
    val needle = "\"$key\""
    val keyIdx = comment.indexOf(needle)
    if (keyIdx < 0) return null
    val colonIdx = comment.indexOf(':', keyIdx + needle.length)
    if (colonIdx < 0) return null
    val firstQuote = comment.indexOf('"', colonIdx + 1)
    if (firstQuote < 0) return null
    val secondQuote = comment.indexOf('"', firstQuote + 1)
    if (secondQuote <= firstQuote) return null
    return comment.substring(firstQuote + 1, secondQuote)
  }
}
