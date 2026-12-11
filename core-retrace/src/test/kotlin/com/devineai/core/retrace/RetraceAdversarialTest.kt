package com.devineai.core.retrace

import java.io.ByteArrayInputStream
import java.util.stream.Stream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class RetraceAdversarialTest {

  data class RetraceMatrixCase(
    val id: String,
    val description: String,
    val mappingText: String,
    val traceInput: String,
    val assertion: (MappingIndex, RetraceResult) -> Unit
  ) {
    override fun toString(): String = "$id: $description"
  }

  companion object {
    private val BASE_MAPPING = """
      # compiler: R8
      # compiler_version: 8.7.18
      # min_api: 26
      # common_typos_disable
      # {"id":"com.android.tools.r8.mapping","version":"2.2"}
      # pg_map_id: abc
      com.devineai.medpass.AuditLog -> a.b.a:
          # {"id":"sourceFile","fileName":"AuditLog.kt"}
          1:2:void record(java.lang.String):42:43 -> a
      com.devineai.medpass.DoseValidator -> a.b.c:
          # {"id":"sourceFile","fileName":"DoseValidator.kt"}
          1:1:void com.devineai.medpass.AuditLog.record(java.lang.String):42:42 -> a
          1:1:boolean validate(double):18 -> a
          2:5:boolean validate(double):19:22 -> a
          6:8:boolean validate(java.lang.String):30:32 -> a
          10:10:void lambda${'$'}check${'$'}0():55:55 -> b
            # {"id":"com.android.tools.r8.synthesized"}
    """.trimIndent()

    private val THREE_DEEP_INLINE_MAPPING = """
      # compiler: R8
      # pg_map_id: inline3
      com.devineai.medpass.DoseValidator -> a.b.c:
          # {"id":"sourceFile","fileName":"DoseValidator.kt"}
          1:1:void com.devineai.medpass.CryptoHash.sha256(java.lang.String):12:12 -> a
          1:1:void com.devineai.medpass.AuditLog.record(java.lang.String):42:42 -> a
          1:1:boolean validate(double):18:18 -> a
    """.trimIndent()

    @JvmStatic
    fun adversarialRetraceCases(): Stream<Arguments> = Stream.of(
      // R-01: Standard class + line mapping -> a.b.c.a(r8-map-id-abc:2) -> DoseValidator.validate(DoseValidator.kt:19)
      Arguments.of(
        RetraceMatrixCase(
          id = "R-01",
          description = "Standard class + interpolated line range mapping",
          mappingText = BASE_MAPPING,
          traceInput = "a.b.c.a(r8-map-id-abc:2)"
        ) { _, result ->
          assertTrue(result.warnings.isEmpty(), "Expected no warnings, got ${result.warnings}")
          assertEquals(1, result.frames.size)
          assertEquals("DoseValidator.validate(DoseValidator.kt:19)", result.frames[0].formatCompact())
          assertFalse(result.frames[0].isSynthesized)
        }
      ),

      // R-02: 3-deep inlined frame chain -> Expands into all 3 ordered original frames (innermost -> outermost)
      Arguments.of(
        RetraceMatrixCase(
          id = "R-02",
          description = "3-deep inlined frame chain expansion",
          mappingText = THREE_DEEP_INLINE_MAPPING,
          traceInput = "at a.b.c.a(r8-map-id-inline3:1)"
        ) { _, result ->
          assertEquals(3, result.frames.size)
          assertEquals("CryptoHash.sha256(CryptoHash.kt:12)", result.frames[0].formatCompact())
          assertTrue(result.frames[0].isInlined)
          assertEquals("AuditLog.record(AuditLog.kt:42)", result.frames[1].formatCompact())
          assertTrue(result.frames[1].isInlined)
          assertEquals("DoseValidator.validate(DoseValidator.kt:18)", result.frames[2].formatCompact())
          assertFalse(result.frames[2].isInlined)
          assertTrue(result.frames.all { it.status == FrameResolutionStatus.INLINED_CHAIN })
        }
      ),

      // R-03: Mismatched r8-map-id -> Trace r8-map-id-999 vs. map pg_map_id: 111 -> Emits MAP_ID_MISMATCH warning
      Arguments.of(
        RetraceMatrixCase(
          id = "R-03",
          description = "Mismatched r8-map-id emits MAP_ID_MISMATCH warning",
          mappingText = BASE_MAPPING.replace("pg_map_id: abc", "pg_map_id: 111"),
          traceInput = "at a.b.c.a(r8-map-id-999:2)"
        ) { _, result ->
          assertTrue(RetraceWarning.MAP_ID_MISMATCH in result.warnings)
          assertEquals("111", result.mappingPgMapId)
          assertTrue("999" in result.traceMapIds)
        }
      ),

      // R-04: Missing line numbers -> a.b.c.a(Unknown Source) -> Lists all overloaded candidates + AMBIGUOUS flag
      Arguments.of(
        RetraceMatrixCase(
          id = "R-04",
          description = "Missing line numbers (Unknown Source) emits overloaded candidates + AMBIGUOUS",
          mappingText = BASE_MAPPING,
          traceInput = "a.b.c.a(Unknown Source)"
        ) { _, result ->
          assertEquals(2, result.frames.size)
          assertTrue(result.frames.all { it.isAmbiguous })
          assertTrue(result.frames.all { it.status == FrameResolutionStatus.AMBIGUOUS })
          val candidates = result.frames[0].candidates
          assertTrue(candidates.any { it.contains("boolean com.devineai.medpass.DoseValidator.validate(double)") })
          assertTrue(candidates.any { it.contains("boolean com.devineai.medpass.DoseValidator.validate(java.lang.String)") })
        }
      ),

      // R-05: Synthesized lambda metadata -> Frame tagged isSynthesized = true
      Arguments.of(
        RetraceMatrixCase(
          id = "R-05",
          description = "Synthesized R8 lambda comment tags frame isSynthesized = true",
          mappingText = BASE_MAPPING,
          traceInput = "at a.b.c.b(r8-map-id-abc:10)"
        ) { _, result ->
          assertEquals(1, result.frames.size)
          assertTrue(result.frames[0].isSynthesized)
          assertEquals("lambda\$check\$0", result.frames[0].methodName)
        }
      ),

      // R-06: Truncated/corrupt mapping.txt -> Skips malformed lines gracefully; no crash
      Arguments.of(
        RetraceMatrixCase(
          id = "R-06",
          description = "Corrupt/truncated mapping lines skipped gracefully without crashing",
          mappingText = """
            # pg_map_id: safe1
            corrupt_header_missing_arrow:
            com.devineai.medpass.DoseValidator -> a.b.c:
                # {"id":"sourceFile","fileName":"DoseValidator.kt"}
                1:3:boolean validate(double):10:12 -> a
                9:bad_line_missing_arrow(
                12:14:void truncated_eof_mid_line ->
          """.trimIndent(),
          traceInput = "at a.b.c.a(r8-map-id-safe1:2)"
        ) { index, result ->
          assertTrue(index.malformedLinesSkipped >= 3)
          assertTrue(RetraceWarning.MALFORMED_MAPPING_LINES_SKIPPED in result.warnings)
          assertEquals(1, result.frames.size)
          assertEquals("DoseValidator.validate(DoseValidator.kt:11)", result.frames[0].formatCompact())
        }
      )
    )
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("adversarialRetraceCases")
  fun verifyRetraceAdversarialMatrix(testCase: RetraceMatrixCase) {
    val index = R8MappingParser.parse(testCase.mappingText)
    val retracer = StackTraceRetracer(index)
    val result = retracer.retraceTrace(testCase.traceInput)
    testCase.assertion(index, result)
  }

  // R-07: Large file streaming benchmark -> 15 MB synthetic mapping.txt parses in < 500 ms; peak heap delta < 64 MB
  @Test
  fun `R-07 streaming parser processes 15 MB mapping file under 500 ms and 64 MB heap`() {
    val targetBytes = 15 * 1024 * 1024
    val sb = StringBuilder(targetBytes + 4096)
    sb.append("# compiler: R8\n# pg_map_id: bench15mb\n")

    var classCounter = 0
    while (sb.length < targetBytes) {
      val c = classCounter++
      sb.append("com.devineai.bench.pkg").append(c / 100)
        .append(".ServiceController").append(c)
        .append(" -> a.b.c").append(c).append(":\n")
      sb.append("    # {\"id\":\"sourceFile\",\"fileName\":\"ServiceController").append(c).append(".kt\"}\n")
      // Include field lines (which streaming mode discards) + method mappings
      for (f in 0 until 6) {
        sb.append("    java.lang.String internalField").append(f).append(" -> f").append(f).append('\n')
      }
      sb.append("    1:4:boolean executeStep(int,java.lang.String):20:23 -> a\n")
      sb.append("    5:8:void recordAudit(long):40:43 -> b\n")
    }

    val payloadBytes = sb.toString().toByteArray(Charsets.UTF_8)
    sb.setLength(0) // Release builder capacity before measuring parser heap
    assertTrue(payloadBytes.size >= targetBytes, "Generated mapping must be >= 15 MB")

    // Warm up JIT once on a tiny slice so cold classloading doesn't skew wall-clock timer
    R8MappingParser.parse(ByteArrayInputStream(payloadBytes, 0, 2048))

    val runtime = Runtime.getRuntime()
    System.gc()
    val heapBefore = runtime.totalMemory() - runtime.freeMemory()

    val startNanos = System.nanoTime()
    val index = R8MappingParser.parse(ByteArrayInputStream(payloadBytes), includeFields = false)
    val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

    System.gc()
    val heapAfter = runtime.totalMemory() - runtime.freeMemory()
    val retainedMb = ((heapAfter - heapBefore).coerceAtLeast(0L)) / (1024.0 * 1024.0)

    assertTrue(index.classesByObfuscated.size >= classCounter - 1)
    assertTrue(elapsedMs < 500L, "Expected < 500 ms for 15 MB streaming parse, took ${elapsedMs}ms")
    assertTrue(retainedMb < 64.0, "Expected < 64 MB retained heap for MappingIndex, used ${"%.2f".format(retainedMb)} MB")

    val retracer = StackTraceRetracer(index)
    val check = retracer.retraceSingleFrame("at a.b.c0.a(r8-map-id-bench15mb:3)")
    assertEquals("ServiceController0.executeStep(ServiceController0.kt:22)", check.frames.single().formatCompact())
  }

  @Test
  fun `R-08 raw adb logcat timestamp prefixes and Java module prefixes retrace cleanly`() {
    val index = R8MappingParser.parse(BASE_MAPPING)
    val retracer = StackTraceRetracer(index)
    val rawLogcat = """
      12-08 11:15:02.411 18422 18422 E AndroidRuntime: FATAL EXCEPTION: main
      12-08 11:15:02.411 18422 18422 E AndroidRuntime: java.lang.IllegalArgumentException: Invalid dose
      12-08 11:15:02.411 18422 18422 E AndroidRuntime: 	at a.b.c.a(r8-map-id-abc:2)
      12-08 11:15:02.412 18422 18422 E AndroidRuntime: 	at app//a.b.a.a(r8-map-id-abc:2)
    """.trimIndent()

    val result = retracer.retraceTrace(rawLogcat)
    assertEquals(2, result.frames.size)
    assertEquals("DoseValidator.validate(DoseValidator.kt:19)", result.frames[0].formatCompact())
    assertEquals("AuditLog.record(AuditLog.kt:43)", result.frames[1].formatCompact())
  }

  @Test
  fun `R-09 coalesced inline line range clamps safely within origEnd bounds`() {
    val coalescedMapping = """
      # pg_map_id: clamp1
      com.devineai.medpass.DoseValidator -> a.b.c:
          # {"id":"sourceFile","fileName":"DoseValidator.kt"}
          10:15:void com.devineai.medpass.AuditLog.record(java.lang.String):42:43 -> a
          10:15:boolean validate(double):18:23 -> a
    """.trimIndent()
    val retracer = StackTraceRetracer(R8MappingParser.parse(coalescedMapping))
    val result = retracer.retraceSingleFrame("at a.b.c.a(r8-map-id-clamp1:15)")
    assertEquals(2, result.frames.size)
    assertEquals(43, result.frames[0].lineNumber)
    assertEquals(23, result.frames[1].lineNumber)
  }
}
