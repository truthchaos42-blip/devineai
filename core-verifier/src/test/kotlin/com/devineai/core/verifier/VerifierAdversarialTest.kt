package com.devineai.core.verifier

import java.util.stream.Stream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class VerifierAdversarialTest {

  data class VerifierMatrixCase(
    val id: String,
    val description: String,
    val runCheck: () -> VerificationVerdict,
    val expectedPass: Boolean,
    val expectedFailureCode: VerificationFailureCode? = null
  ) {
    override fun toString(): String = "$id: $description"
  }

  companion object {
    private val MODEL_KEEP_SPEC = ProguardRuleSpec(
      targetClassName = "com.app.Model",
      requireMemberPreservation = true
    )

    @JvmStatic
    fun adversarialVerifierCases(): Stream<Arguments> = Stream.of(
      // V-01: Single-line comment spoof -> // -keep class com.app.Model { *; } -> FAIL
      Arguments.of(
        VerifierMatrixCase(
          id = "V-01",
          description = "Single-line // comment spoof stripped before keep-rule check",
          runCheck = {
            LabVerifier.verifyProguardKeepRule(
              rawRules = "// -keep class com.app.Model { *; }",
              spec = MODEL_KEEP_SPEC
            )
          },
          expectedPass = false,
          expectedFailureCode = VerificationFailureCode.EMPTY_OR_SPOOFED_INPUT
        )
      ),

      // V-02: Nested Kotlin block comment spoof -> /* outer /* inner */ val x = y?.z */ -> FAIL
      Arguments.of(
        VerifierMatrixCase(
          id = "V-02",
          description = "Nested Kotlin /* /* ... */ */ block comment spoof stripped completely",
          runCheck = {
            LabVerifier.verifyKotlinCrashFix(
              rawKotlinCode = "/* outer /* inner */ val x = y?.z */",
              spec = KotlinCrashFixSpec(requireNullSafety = true)
            )
          },
          expectedPass = false,
          expectedFailureCode = VerificationFailureCode.EMPTY_OR_SPOOFED_INPUT
        )
      ),

      // V-03: ProGuard # comment spoof -> # -keep class com.app.Model { *; } -> FAIL
      Arguments.of(
        VerifierMatrixCase(
          id = "V-03",
          description = "ProGuard # comment spoof stripped before keep-rule check",
          runCheck = {
            LabVerifier.verifyProguardKeepRule(
              rawRules = "# -keep class com.app.Model { *; }",
              spec = MODEL_KEEP_SPEC
            )
          },
          expectedPass = false,
          expectedFailureCode = VerificationFailureCode.EMPTY_OR_SPOOFED_INPUT
        )
      ),

      // V-04: String-literal spoof -> val fake = "try { run() } catch (e: Exception) { log(e) }" -> FAIL
      Arguments.of(
        VerifierMatrixCase(
          id = "V-04",
          description = "String-literal interior cleared to \"\" before try/catch check",
          runCheck = {
            LabVerifier.verifyKotlinCrashFix(
              rawKotlinCode = """val fake = "try { run() } catch (e: Exception) { log(e) }"""",
              spec = KotlinCrashFixSpec(requireTryCatch = true, requireNullSafety = false)
            )
          },
          expectedPass = false,
          expectedFailureCode = VerificationFailureCode.MISSING_TRY_CATCH
        )
      ),

      // V-05: Empty catch block bypass -> try { parse() } catch (e: Exception) {} -> FAIL (EMPTY_CATCH_BLOCK)
      Arguments.of(
        VerifierMatrixCase(
          id = "V-05",
          description = "Empty catch block (including comment-only catch body) rejected with EMPTY_CATCH_BLOCK",
          runCheck = {
            LabVerifier.verifyKotlinCrashFix(
              rawKotlinCode = "try { parse() } catch (e: Exception) { /* swallow */ }",
              spec = KotlinCrashFixSpec(requireTryCatch = true, requireNullSafety = false)
            )
          },
          expectedPass = false,
          expectedFailureCode = VerificationFailureCode.EMPTY_CATCH_BLOCK
        )
      ),

      // V-06: Class-only keep rule missing members -> -keep class com.app.Model -> FAIL (MISSING_MEMBER_KEEP)
      Arguments.of(
        VerifierMatrixCase(
          id = "V-06",
          description = "Class-only keep rule without member block rejected with MISSING_MEMBER_KEEP",
          runCheck = {
            LabVerifier.verifyProguardKeepRule(
              rawRules = "-keep class com.app.Model",
              spec = MODEL_KEEP_SPEC
            )
          },
          expectedPass = false,
          expectedFailureCode = VerificationFailureCode.MISSING_MEMBER_KEEP
        )
      ),

      // V-07: Overly broad wildcard keep rule -> -keep class ** { *; } -> FAIL (TOO_BROAD_KEEP_RULE)
      Arguments.of(
        VerifierMatrixCase(
          id = "V-07",
          description = "Lazy wildcard keep rule -keep class ** { *; } rejected with TOO_BROAD_KEEP_RULE",
          runCheck = {
            LabVerifier.verifyProguardKeepRule(
              rawRules = "-keep class ** { *; }",
              spec = MODEL_KEEP_SPEC
            )
          },
          expectedPass = false,
          expectedFailureCode = VerificationFailureCode.TOO_BROAD_KEEP_RULE
        )
      )
    )
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("adversarialVerifierCases")
  fun verifyLabVerifierAdversarialMatrix(testCase: VerifierMatrixCase) {
    val verdict = testCase.runCheck()
    assertEquals(testCase.expectedPass, verdict.passed, "Unexpected pass/fail verdict: $verdict")
    if (!testCase.expectedPass && testCase.expectedFailureCode != null) {
      assertEquals(testCase.expectedFailureCode, verdict.failureCode, "Unexpected failure code: $verdict")
    }
  }

  @Test
  fun `legitimate R8 keep rules and Kotlin crash fixes pass verification`() {
    val exactKeepVerdict = LabVerifier.verifyProguardKeepRule(
      rawRules = """
        # Preserve Model fields and constructor for JSON deserialization
        -keep class com.app.Model {
            <fields>;
            <init>(...);
        }
      """.trimIndent(),
      spec = MODEL_KEEP_SPEC
    )
    assertTrue(exactKeepVerdict.passed, "Expected valid keep rule to pass: $exactKeepVerdict")

    val serializableIfKeepVerdict = LabVerifier.verifyProguardKeepRule(
      rawRules = """
        -keepattributes *Annotation*, InnerClasses
        -if @kotlinx.serialization.Serializable class **
        -keepclassmembers class <1> { static <1>${'$'}Companion Companion; }
      """.trimIndent(),
      spec = MODEL_KEEP_SPEC
    )
    assertTrue(serializableIfKeepVerdict.passed, "Expected conditional @Serializable keep rule to pass: $serializableIfKeepVerdict")

    val validKotlinFix = LabVerifier.verifyKotlinCrashFix(
      rawKotlinCode = """
        val safeDose = payload?.doseMg ?: 0.0
        try {
          validator.validate(safeDose)
        } catch (e: IllegalArgumentException) {
          auditLog.recordFailure(e.message ?: "invalid_dose")
        }
      """.trimIndent(),
      spec = KotlinCrashFixSpec(
        requireTryCatch = true,
        requireNullSafety = true,
        protectedVariables = setOf("payload")
      )
    )
    assertTrue(validKotlinFix.passed, "Expected valid Kotlin crash fix to pass: $validKotlinFix")

    val bangBangFailure = LabVerifier.verifyKotlinCrashFix(
      rawKotlinCode = "val badDose = payload!!.doseMg",
      spec = KotlinCrashFixSpec(requireNullSafety = false, protectedVariables = setOf("payload"))
    )
    assertFalse(bangBangFailure.passed)
    assertEquals(VerificationFailureCode.UNSAFE_NON_NULL_ASSERTION, bangBangFailure.failureCode)
  }

  @Test
  fun `V-08 disallowed conditional -if annotation spoof is rejected`() {
    val spoofedIf = LabVerifier.verifyProguardKeepRule(
      rawRules = """
        -if @java.lang.Override class **
        -keep class <1> { *; }
      """.trimIndent(),
      spec = MODEL_KEEP_SPEC
    )
    assertFalse(spoofedIf.passed)
    assertEquals(VerificationFailureCode.DISALLOWED_CONDITIONAL_ANNOTATION, spoofedIf.failureCode)
  }

  @Test
  fun `V-09 obfuscation-only keepclassmembernames is rejected for R8 shrinking safety`() {
    val shrinkUnsafe = LabVerifier.verifyProguardKeepRule(
      rawRules = "-keepclassmembernames class com.app.Model { *; }",
      spec = MODEL_KEEP_SPEC
    )
    assertFalse(shrinkUnsafe.passed)
    assertEquals(VerificationFailureCode.SHRINKING_UNSAFE_KEEPNAMES, shrinkUnsafe.failureCode)
  }

  @Test
  fun `V-10 parenthesized or chained bang-bang and empty try block are rejected`() {
    val chainedBangBang = LabVerifier.verifyKotlinCrashFix(
      rawKotlinCode = "val badDose = (payload.nested)!!.doseMg",
      spec = KotlinCrashFixSpec(requireNullSafety = false, protectedVariables = setOf("payload"))
    )
    assertFalse(chainedBangBang.passed)
    assertEquals(VerificationFailureCode.UNSAFE_NON_NULL_ASSERTION, chainedBangBang.failureCode)

    val emptyTry = LabVerifier.verifyKotlinCrashFix(
      rawKotlinCode = """
        try { /* nothing guarded here */ } catch (e: Exception) { logger.error(e) }
        validator.parseUnsafe(input)
      """.trimIndent(),
      spec = KotlinCrashFixSpec(requireTryCatch = true, requireNullSafety = false)
    )
    assertFalse(emptyTry.passed)
    assertEquals(VerificationFailureCode.EMPTY_TRY_BLOCK, emptyTry.failureCode)
  }

  @Test
  fun `V-11 unicode char escape does not desynchronize CHAR_LITERAL to allow string spoofing`() {
    val unicodeCharTrick = LabVerifier.verifyKotlinCrashFix(
      rawKotlinCode = """val q = '\u0027' + "try { run() } catch (e: Exception) { log(e) }"""",
      spec = KotlinCrashFixSpec(requireTryCatch = true, requireNullSafety = false)
    )
    assertFalse(unicodeCharTrick.passed)
    assertEquals(VerificationFailureCode.MISSING_TRY_CATCH, unicodeCharTrick.failureCode)
  }
}
