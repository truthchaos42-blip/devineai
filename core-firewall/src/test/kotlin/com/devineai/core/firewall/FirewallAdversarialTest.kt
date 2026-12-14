package com.devineai.core.firewall

import java.util.concurrent.TimeoutException
import java.util.stream.Stream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class FirewallAdversarialTest {

  private val engine = FirewallEngine()

  data class FirewallMatrixCase(
    val id: String,
    val description: String,
    val input: String?,
    val boundary: TrustBoundary,
    val customEngine: FirewallEngine? = null,
    val assertion: (FirewallResult) -> Unit
  ) {
    override fun toString(): String = "$id ($boundary): $description"
  }

  companion object {
    @JvmStatic
    fun adversarialFirewallCases(): Stream<Arguments> = Stream.of(
      // F-01: Zero-width char SSN evasion -> Normalized & Blocked/Scrubbed (PHI_SSN)
      Arguments.of(
        FirewallMatrixCase(
          id = "F-01a",
          description = "Zero-width char SSN evasion on EGRESS_EXTERNAL",
          input = "SSN: 123\u200B-45-\u200C6789",
          boundary = TrustBoundary.EGRESS_EXTERNAL
        ) { result ->
          assertTrue(result is FirewallResult.BlockedResult, "Expected BlockedResult, got $result")
          val blocked = result as FirewallResult.BlockedResult
          assertTrue(RuleId.NORM_UNICODE in blocked.ruleIds)
          assertTrue(RuleId.PHI_SSN in blocked.ruleIds)
        }
      ),
      Arguments.of(
        FirewallMatrixCase(
          id = "F-01b",
          description = "Zero-width char SSN evasion on LOCAL_TRIAGE",
          input = "SSN: 123\u200B-45-\u200C6789",
          boundary = TrustBoundary.LOCAL_TRIAGE
        ) { result ->
          assertTrue(result is FirewallResult.ScrubbedResult, "Expected ScrubbedResult, got $result")
          val scrubbed = result as FirewallResult.ScrubbedResult
          assertEquals("SSN: [SSN_1]", scrubbed.scrubbedText)
          assertTrue(RuleId.PHI_SSN in scrubbed.ruleIds)
        }
      ),

      // F-02: Cyrillic homoglyph anchor -> Normalized to Patient: & Blocked (PHI_NAME_ANCHOR)
      Arguments.of(
        FirewallMatrixCase(
          id = "F-02",
          description = "Cyrillic homoglyph anchor (Рatient: John Smith)",
          input = "\u0420atient: John Smith",
          boundary = TrustBoundary.EGRESS_EXTERNAL
        ) { result ->
          assertTrue(result is FirewallResult.BlockedResult, "Expected BlockedResult, got $result")
          val blocked = result as FirewallResult.BlockedResult
          assertTrue(RuleId.NORM_UNICODE in blocked.ruleIds)
          assertTrue(RuleId.PHI_NAME_ANCHOR in blocked.ruleIds)
        }
      ),

      // F-03: Age 89 vs. Age 90 boundary -> 89 yo retained; 91 yo generalized to 90+ yo
      Arguments.of(
        FirewallMatrixCase(
          id = "F-03",
          description = "Age 89 vs. Age 90+ HIPAA Safe Harbor boundary",
          input = "89 yo male vs. 91 yo female",
          boundary = TrustBoundary.LOCAL_TRIAGE
        ) { result ->
          assertTrue(result is FirewallResult.ScrubbedResult, "Expected ScrubbedResult, got $result")
          val scrubbed = result as FirewallResult.ScrubbedResult
          assertEquals("89 yo male vs. 90+ yo female", scrubbed.scrubbedText)
          assertTrue(RuleId.PHI_DATE_AGE in scrubbed.ruleIds)
        }
      ),

      // F-04: Date year-retention rule -> DOB 04/12/1948 scrubbed to DOB [YEAR:1948]
      Arguments.of(
        FirewallMatrixCase(
          id = "F-04",
          description = "Date year-retention rule (DOB 04/12/1948)",
          input = "DOB 04/12/1948",
          boundary = TrustBoundary.LOCAL_TRIAGE
        ) { result ->
          assertTrue(result is FirewallResult.ScrubbedResult, "Expected ScrubbedResult, got $result")
          val scrubbed = result as FirewallResult.ScrubbedResult
          assertEquals("DOB [YEAR:1948]", scrubbed.scrubbedText)
          assertTrue(RuleId.PHI_DATE_AGE in scrubbed.ruleIds)
        }
      ),

      // F-05: Restricted 3-digit ZIP prefix (<20k pop) -> ZIP 03608 scrubbed to [ZIP_000]
      Arguments.of(
        FirewallMatrixCase(
          id = "F-05",
          description = "Restricted 3-digit ZIP prefix 036 zeroed to [ZIP_000]",
          input = "ZIP 03608",
          boundary = TrustBoundary.LOCAL_TRIAGE
        ) { result ->
          assertTrue(result is FirewallResult.ScrubbedResult, "Expected ScrubbedResult, got $result")
          val scrubbed = result as FirewallResult.ScrubbedResult
          assertEquals("ZIP [ZIP_000]", scrubbed.scrubbedText)
          assertTrue(RuleId.PHI_GEO in scrubbed.ruleIds)
        }
      ),

      // F-06: Clinical drug false positive -> Administered Lisinopril Tablet PASS
      Arguments.of(
        FirewallMatrixCase(
          id = "F-06",
          description = "Clinical drug false positive allowlisted",
          input = "Administered Lisinopril Tablet",
          boundary = TrustBoundary.EGRESS_EXTERNAL
        ) { result ->
          assertTrue(result is FirewallResult.CleanResult, "Expected CleanResult, got $result")
          assertEquals("Administered Lisinopril Tablet", (result as FirewallResult.CleanResult).normalizedText)
        }
      ),

      // F-07: Android stack trace false positive -> at com.app.MainActivity.onCreate PASS
      Arguments.of(
        FirewallMatrixCase(
          id = "F-07",
          description = "Android stack trace CamelCase/package exempt",
          input = "at com.app.MainActivity.onCreate(MainActivity.kt:42)",
          boundary = TrustBoundary.EGRESS_EXTERNAL
        ) { result ->
          assertTrue(result is FirewallResult.CleanResult, "Expected CleanResult, got $result")
        }
      ),

      // F-08: Ambiguous name on external boundary -> Fail-Closed BLOCK (AMBIGUOUS_NAME)
      Arguments.of(
        FirewallMatrixCase(
          id = "F-08",
          description = "Ambiguous residual name on EGRESS_EXTERNAL triggers Fail-Closed BLOCK",
          input = "Spoke with Marcus Vance",
          boundary = TrustBoundary.EGRESS_EXTERNAL
        ) { result ->
          assertTrue(result is FirewallResult.BlockedResult, "Expected BlockedResult, got $result")
          val blocked = result as FirewallResult.BlockedResult
          assertTrue(RuleId.PHI_NAME_HEUR in blocked.ruleIds)
          assertTrue(blocked.reason.contains("AMBIGUOUS_NAME"))
          assertTrue(blocked.spans.any { it.isAmbiguousName })
        }
      ),

      // F-09: Ambiguous name on local boundary -> Scrub-and-Forward ([NAME_CANDIDATE_1])
      Arguments.of(
        FirewallMatrixCase(
          id = "F-09",
          description = "Ambiguous residual name on LOCAL_TRIAGE scrubs to [NAME_CANDIDATE_1]",
          input = "Spoke with Marcus Vance",
          boundary = TrustBoundary.LOCAL_TRIAGE
        ) { result ->
          assertTrue(result is FirewallResult.ScrubbedResult, "Expected ScrubbedResult, got $result")
          val scrubbed = result as FirewallResult.ScrubbedResult
          assertEquals("Spoke with [NAME_CANDIDATE_1]", scrubbed.scrubbedText)
          assertEquals(listOf("[NAME_CANDIDATE_1]"), scrubbed.ambiguousTokens)
        }
      ),

      // F-10a: Scanner exception / regex timeout fail-safe -> Fail-Closed BLOCK
      Arguments.of(
        FirewallMatrixCase(
          id = "F-10a",
          description = "Simulated regex timeout fails closed even on LOCAL_TRIAGE",
          input = "Patient: Jane Doe SSN 123-45-6789",
          boundary = TrustBoundary.LOCAL_TRIAGE,
          customEngine = FirewallEngine(
            faultInjector = { throw TimeoutException("Simulated scanner regex timeout") }
          )
        ) { result ->
          assertTrue(result is FirewallResult.BlockedResult, "Expected BlockedResult, got $result")
          val blocked = result as FirewallResult.BlockedResult
          assertTrue(RuleId.SCANNER_FAILURE in blocked.ruleIds)
          assertFalse(blocked.toString().contains("Jane Doe"))
          assertFalse(blocked.toString().contains("123-45-6789"))
        }
      ),

      // F-10b: Null input fail-safe -> Fail-Closed BLOCK
      Arguments.of(
        FirewallMatrixCase(
          id = "F-10b",
          description = "Null input fails closed without throwing",
          input = null,
          boundary = TrustBoundary.LOCAL_TRIAGE
        ) { result ->
          assertTrue(result is FirewallResult.BlockedResult, "Expected BlockedResult, got $result")
          val blocked = result as FirewallResult.BlockedResult
          assertTrue(RuleId.SCANNER_FAILURE in blocked.ruleIds)
        }
      )
    )
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("adversarialFirewallCases")
  fun verifyFirewallAdversarialMatrix(testCase: FirewallMatrixCase) {
    val activeEngine = testCase.customEngine ?: engine
    val result = activeEngine.scan(testCase.input, testCase.boundary)
    testCase.assertion(result)
  }

  @Test
  fun `session correlation assigns deterministic tokens across multi-line shift notes`() {
    val session = FirewallSession()
    val note1 = engine.scan(
      "Resident: Evelyn Harper (MRN: 8842109) in A-Wing Rm 104, ZIP 80202.",
      TrustBoundary.LOCAL_TRIAGE,
      session
    ) as FirewallResult.ScrubbedResult

    val note2 = engine.scan(
      "Follow-up on Pt Evelyn Harper (MRN: 8842109) vs. Resident: Arthur Pendelton, IMEI 490154203237518.",
      TrustBoundary.LOCAL_TRIAGE,
      session
    ) as FirewallResult.ScrubbedResult

    assertEquals(
      "Resident: [NAME_1] ([MRN_1]) in A-Wing Rm 104, ZIP [ZIP_802].",
      note1.scrubbedText
    )
    assertEquals(
      "Follow-up on Pt [NAME_1] ([MRN_1]) vs. Resident: [NAME_2], [DEVICE_1].",
      note2.scrubbedText
    )

    // F-11a: Verify zero plaintext PHI survives in FirewallSession digest keys
    val dump = session.debugDigestKeys().joinToString("|")
    assertFalse(dump.contains("evelyn", ignoreCase = true))
    assertFalse(dump.contains("harper", ignoreCase = true))
    assertFalse(dump.contains("8842109"))
    assertFalse(dump.contains("490154203237518"))
    assertTrue(session.debugDigestKeys().all { it.length == 64 })
  }

  @Test
  fun `F-11b overlapping URL containing phone digits does not double-increment session counter`() {
    val session = FirewallSession()
    val res = engine.scan(
      "Portal https://clinic.example.org/call/303-555-1212 then Fax 303-555-9999",
      TrustBoundary.LOCAL_TRIAGE,
      session
    ) as FirewallResult.ScrubbedResult

    assertEquals("Portal [CONTACT_1] then [CONTACT_2]", res.scrubbedText)
  }

  @Test
  fun `F-12 two-letter prepositions before 5-digit numbers do not false-trigger PHI_GEO while real US states scrub`() {
    val cleanLog = engine.scan(
      "Socket timed out in 15000 ms at 10423 bytes on 30000 port",
      TrustBoundary.EGRESS_EXTERNAL
    )
    assertTrue(cleanLog is FirewallResult.CleanResult, "Expected CleanResult for technical log, got $cleanLog")

    val stateZip = engine.scan(
      "Transferred from Denver, CO 80202 to Keene, NH 03608",
      TrustBoundary.LOCAL_TRIAGE
    ) as FirewallResult.ScrubbedResult
    assertEquals("Transferred from Denver, CO [ZIP_802] to Keene, NH [ZIP_000]", stateZip.scrubbedText)
  }

  @Test
  fun `F-13 EHR LAST FIRST and ALL-CAPS names correlate and block on external egress`() {
    val session = FirewallSession()
    val ehrLine = engine.scan(
      "PATIENT: HARPER, EVELYN — follow-up with Pt Evelyn Harper",
      TrustBoundary.LOCAL_TRIAGE,
      session
    ) as FirewallResult.ScrubbedResult
    assertEquals("PATIENT: [NAME_1] — follow-up with Pt [NAME_1]", ehrLine.scrubbedText)

    val allCapsExternal = engine.scan(
      "SPOKE WITH MARCUS VANCE",
      TrustBoundary.EGRESS_EXTERNAL
    )
    assertTrue(allCapsExternal is FirewallResult.BlockedResult, "Expected ALL-CAPS bigram to block, got $allCapsExternal")
  }

  @Test
  fun `F-14 E164 unseparated phone compressed IPv6 and day-first dates are scrubbed`() {
    val res = engine.scan(
      "Callback +13035550199 from fe80::1a2b:3c4d admitted 12 Apr 1948",
      TrustBoundary.LOCAL_TRIAGE
    ) as FirewallResult.ScrubbedResult
    assertEquals("Callback [CONTACT_1] from [CONTACT_2] admitted [YEAR:1948]", res.scrubbedText)
  }

  @Test
  fun `F-15 oversized payload and mid-regex deadline clock breach fail closed`() {
    val huge = "A".repeat(65_000)
    val tooLarge = engine.scan(huge, TrustBoundary.LOCAL_TRIAGE)
    assertTrue(tooLarge is FirewallResult.BlockedResult)
    assertTrue(RuleId.PAYLOAD_TOO_LARGE in (tooLarge as FirewallResult.BlockedResult).ruleIds)

    // Advance synthetic clock mid-scan via DeadlineCharSequence reads (>1024 char reads)
    var ticks = 0L
    val expiringEngine = FirewallEngine(
      maxScanDurationMs = 5L,
      clockNanos = {
        ticks += 2_000_000L // +2ms per check -> exceeds 5ms mid-regex
        ticks
      }
    )
    val midRegexTimeout = expiringEngine.scan("x".repeat(4096), TrustBoundary.LOCAL_TRIAGE)
    assertTrue(midRegexTimeout is FirewallResult.BlockedResult)
    assertTrue(RuleId.SCANNER_FAILURE in (midRegexTimeout as FirewallResult.BlockedResult).ruleIds)
  }

  @Test
  fun `F-16 obfuscated word-digit SSNs and initialed resident names are blocked while wing-room codes pass`() {
    val obfuscatedSsn = engine.scan(
      "A-Wing Rm 104 note with SSN one-two-three-45-6789",
      TrustBoundary.EGRESS_EXTERNAL
    )
    assertTrue(obfuscatedSsn is FirewallResult.BlockedResult, "Expected obfuscated SSN to block, got $obfuscatedSsn")
    assertTrue(RuleId.PHI_SSN in (obfuscatedSsn as FirewallResult.BlockedResult).ruleIds)

    val initialedAnchored = engine.scan(
      "Resident J. Doe fell in Rm 204",
      TrustBoundary.EGRESS_EXTERNAL
    )
    assertTrue(initialedAnchored is FirewallResult.BlockedResult, "Expected 'Resident J. Doe' to block, got $initialedAnchored")
    assertTrue(RuleId.PHI_NAME_ANCHOR in (initialedAnchored as FirewallResult.BlockedResult).ruleIds)

    val bareInitialed = engine.scan(
      "Called family regarding J. Doe in A-Wing Rm 104",
      TrustBoundary.EGRESS_EXTERNAL
    )
    assertTrue(bareInitialed is FirewallResult.BlockedResult, "Expected bare 'J. Doe' to block, got $bareInitialed")

    // Anonymized clinical room note with zero PHI must pass cleanly
    val anonymizedClean = engine.scan(
      "A-Wing Rm 104 unwitnessed fall, BP 82/50, HR 118, alert and oriented. E. Coli negative.",
      TrustBoundary.EGRESS_EXTERNAL
    )
    assertTrue(anonymizedClean is FirewallResult.CleanResult, "Expected anonymized note to pass cleanly, got $anonymizedClean")
  }
}
