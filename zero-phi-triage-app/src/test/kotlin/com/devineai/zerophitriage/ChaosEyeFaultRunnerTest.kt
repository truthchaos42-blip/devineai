package com.devineai.zerophitriage

import com.devineai.zerophitriage.wear.ChaosEyeFaultRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChaosEyeFaultRunnerTest {

  @Test
  fun `inject_phi fuzzing rotates across 4 clinical vectors and produces distinct SHA256 audit hashes`() {
    val hashes = (1L..4L).map { seq ->
      val event = ChaosEyeFaultRunner.execute(
        path = ChaosEyeFaultRunner.PATH_INJECT_PHI,
        nowEpochMs = 1_700_000_000_000L + seq,
        wirePayload = "seq=$seq|ts=1000".encodeToByteArray()
      )
      assertNotNull(event)
      event!!
      assertEquals("PHI_SHIELDED", event.ackCode)
      assertTrue(event.ackVerdict == "BLOCKED" || event.ackVerdict == "SCRUBBED")
      assertNotNull(event.auditEntity)
      event.auditEntity!!.postScrubSha256
    }
    assertEquals(4, hashes.toSet().size)
  }

  @Test
  fun `spoof_r8 fuzzing catches all 4 ProGuard attack variants via LabVerifier`() {
    val failureDetails = (0L..3L).map { seq ->
      val event = ChaosEyeFaultRunner.execute(
        path = ChaosEyeFaultRunner.PATH_SPOOF_R8,
        nowEpochMs = 1_700_000_000_000L,
        wirePayload = "seq=${seq + 4}|ts=2000".encodeToByteArray()
      )
      assertNotNull(event)
      event!!
      assertEquals("R8_CAUGHT", event.ackCode)
      assertEquals("REJECTED", event.ackVerdict)
      event.ackDetail to event.auditEntity!!.postScrubSha256
    }
    assertEquals(4, failureDetails.map { it.second }.toSet().size)
    assertTrue(failureDetails.any { it.first.contains("TOO_BROAD_KEEP_RULE") })
    assertTrue(failureDetails.any { it.first.contains("SHRINKING_UNSAFE_KEEPNAMES") })
    assertTrue(failureDetails.any { it.first.contains("DISALLOWED_CONDITIONAL_ANNOTATION") })
    assertTrue(failureDetails.any { it.first.contains("MISSING_MEMBER_KEEP") })
  }

  @Test
  fun `crash_burst fuzzing scrubs resident PHI before retracing across trace variants`() {
    val e1 = ChaosEyeFaultRunner.execute(
      path = ChaosEyeFaultRunner.PATH_CRASH_BURST,
      wirePayload = "seq=1|ts=100".encodeToByteArray()
    )!!
    val e2 = ChaosEyeFaultRunner.execute(
      path = ChaosEyeFaultRunner.PATH_CRASH_BURST,
      wirePayload = "seq=2|ts=200".encodeToByteArray()
    )!!
    assertEquals("TRACE_SAFE", e1.ackCode)
    assertEquals("RETRACED", e1.ackVerdict)
    assertNotEquals(e1.auditEntity!!.postScrubSha256, e2.auditEntity!!.postScrubSha256)
  }

  @Test
  fun `ping returns ready handshake and ack path is ignored to prevent echo loop`() {
    val ping = ChaosEyeFaultRunner.execute(
      path = ChaosEyeFaultRunner.PATH_PING,
      wirePayload = "seq=7|ts=777".encodeToByteArray()
    )
    assertNotNull(ping)
    assertEquals("PONG", ping!!.ackCode)

    val wire = ChaosEyeFaultRunner.encodeWireAck(ping).decodeToString()
    assertTrue(wire.startsWith("PONG|READY|TraceShield BLE #7 Online|"))

    assertNull(ChaosEyeFaultRunner.execute(ChaosEyeFaultRunner.PATH_ACK))
  }
}
