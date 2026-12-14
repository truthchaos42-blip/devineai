package com.devineai.zerophitriage

import com.devineai.core.firewall.FirewallEngine
import com.devineai.core.firewall.FirewallResult
import com.devineai.core.firewall.RuleId
import com.devineai.core.firewall.TrustBoundary
import com.devineai.core.retrace.R8MappingParser
import com.devineai.core.retrace.StackTraceRetracer
import com.devineai.zerophitriage.data.AuditChainVerifier
import com.devineai.zerophitriage.security.KeystoreSecurityManager
import com.devineai.zerophitriage.ui.DemoFixtures
import com.devineai.zerophitriage.ui.PlainEnglishExplainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TriageViewModelTest {

  @Test
  fun `scrub-then-retrace pipeline removes resident PHI before retracing demo logcat`() {
    val firewall = FirewallEngine()
    val scrubResult = firewall.scan(DemoFixtures.DEMO_LOGCAT_TRACE, TrustBoundary.LOCAL_TRIAGE)
    assertTrue(scrubResult is FirewallResult.ScrubbedResult)
    val scrubbed = scrubResult as FirewallResult.ScrubbedResult

    assertFalse(scrubbed.scrubbedText.contains("Harper"))
    assertFalse(scrubbed.scrubbedText.contains("8842109"))

    val index = R8MappingParser.parse(DemoFixtures.DEMO_R8_MAPPING)
    val retraceResult = StackTraceRetracer(index).retraceTrace(scrubbed.scrubbedText)

    assertEquals(3, retraceResult.frames.size)
    assertEquals("AuditLog.record(AuditLog.kt:42)", retraceResult.frames[0].formatCompact())
    assertEquals("DoseValidator.validate(DoseValidator.kt:18)", retraceResult.frames[1].formatCompact())
    assertTrue(retraceResult.frames[2].isSynthesized)

    val summary = PlainEnglishExplainer.summarizeRetrace(retraceResult)
    assertTrue(summary.title.contains("Inlined"))
  }

  @Test
  fun `plain-english explainer covers every Firewall RuleId and keyed HMAC is key-dependent 64-hex`() {
    RuleId.entries.forEach { ruleId ->
      val note = PlainEnglishExplainer.explainRule(ruleId)
      assertTrue(note.title.isNotBlank())
      assertTrue(note.explanation.isNotBlank())
    }
    val keyA = KeystoreSecurityManager.createInMemoryHmacSigner(ByteArray(32) { 0x11 })
    val keyB = KeystoreSecurityManager.createInMemoryHmacSigner(ByteArray(32) { 0x22 })
    val hmacA1 = AuditChainVerifier.computeInputHmac("TEST", "SCRUBBED:[NAME_1]", keyA)
    val hmacA2 = AuditChainVerifier.computeInputHmac("TEST", "SCRUBBED:[NAME_1]", keyA)
    val hmacB = AuditChainVerifier.computeInputHmac("TEST", "SCRUBBED:[NAME_1]", keyB)
    assertEquals(64, hmacA1.length)
    assertEquals(hmacA1, hmacA2)
    assertNotEquals(hmacA1, hmacB)
  }
}
