package com.devinehelp.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DevinehelpSecurityBridgeTest {

  private val bridge = DevinehelpSecurityBridge()

  @Test
  fun `scrubPhiJson blocks external egress on SSN and scrubs local triage`() {
    val blocked = bridge.scrubPhiJson("Patient: John Smith SSN 123-45-6789", "EGRESS_EXTERNAL")
    assertTrue(blocked.contains("\"status\":\"BLOCKED\""))
    assertFalse(blocked.contains("123-45-6789"))

    val scrubbed = bridge.scrubPhiJson("Patient: John Smith SSN 123-45-6789", "LOCAL_TRIAGE")
    assertTrue(scrubbed.contains("\"status\":\"SCRUBBED\""))
    assertTrue(scrubbed.contains("[NAME_1]"))
    assertTrue(scrubbed.contains("[SSN_1]"))
    assertFalse(scrubbed.contains("John Smith"))
  }

  @Test
  fun `retraceLogcatJson scrubs PHI and expands R8 inline frames`() {
    val mapping = """
      # pg_map_id: dev1
      com.devinehelp.DoseCheck -> a.b.c:
          # {"id":"sourceFile","fileName":"DoseCheck.kt"}
          1:1:void com.devinehelp.Audit.log(java.lang.String):42:42 -> a
          1:1:boolean run(double):18:18 -> a
    """.trimIndent()
    val trace = """
      12-08 11:15:02.411 18422 18422 E AndroidRuntime: IllegalArgumentException: Patient: Harper, Evelyn (MRN: 8842109)
      12-08 11:15:02.411 18422 18422 E AndroidRuntime: 	at a.b.c.a(r8-map-id-dev1:1)
    """.trimIndent()

    val json = bridge.retraceLogcatJson(mapping, trace, scrubFirst = true)
    assertTrue(json.contains("Audit.log(Audit.kt:42)"))
    assertTrue(json.contains("DoseCheck.run(DoseCheck.kt:18)"))
    assertFalse(json.contains("Harper"))
    assertFalse(json.contains("8842109"))
  }

  @Test
  fun `bridge rejects oversized logcat payloads cleanly without OOM`() {
    val oversized = "x".repeat(DevinehelpSecurityBridge.MAX_LOG_CHARS + 1)
    val scrubRes = bridge.scrubPhiJson(oversized, "LOCAL_TRIAGE")
    assertTrue(scrubRes.contains("\"status\":\"BLOCKED\""))
    assertTrue(scrubRes.contains("250,000-character"))

    val retraceRes = bridge.retraceLogcatJson("", oversized, scrubFirst = true)
    assertTrue(retraceRes.contains("\"scrubBlocked\":true"))
    assertTrue(retraceRes.contains("PAYLOAD_TOO_LARGE"))
  }
}
