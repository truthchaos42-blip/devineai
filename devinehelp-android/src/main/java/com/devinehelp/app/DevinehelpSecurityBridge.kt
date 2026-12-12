package com.devinehelp.app

import android.webkit.JavascriptInterface
import com.devineai.core.firewall.FirewallEngine
import com.devineai.core.firewall.FirewallResult
import com.devineai.core.firewall.TrustBoundary
import com.devineai.core.retrace.R8MappingParser
import com.devineai.core.retrace.StackTraceRetracer

/**
 * Native Android bridge exposing the pure-Kotlin `:core-firewall` and `:core-retrace` engines
 * to Devinehelp's WebView UI (`window.DevinehelpNative`).
 *
 * Uses zero Android-framework JSON classes so all logic is 100% JVM unit-testable.
 */
class DevinehelpSecurityBridge(
  private val firewallEngine: FirewallEngine = FirewallEngine()
) {

  companion object {
    const val MAX_LOG_CHARS = 250_000
    const val MAX_MAPPING_CHARS = 8_000_000
  }

  @JavascriptInterface
  fun scrubPhiJson(rawText: String, boundaryName: String): String {
    if (rawText.length > MAX_LOG_CHARS) {
      return "{\"status\":\"BLOCKED\",\"text\":\"\",\"spanCount\":0,\"ruleIds\":[],\"reason\":\"Payload exceeds 250,000-character native bridge safety limit.\"}"
    }
    val boundary = if (boundaryName.equals("EGRESS_EXTERNAL", ignoreCase = true)) {
      TrustBoundary.EGRESS_EXTERNAL
    } else {
      TrustBoundary.LOCAL_TRIAGE
    }

    return when (val result = firewallEngine.scan(rawText, boundary)) {
      is FirewallResult.CleanResult -> {
        buildString {
          append("{\"status\":\"CLEAN\"")
          append(",\"text\":").append(jsonString(result.normalizedText))
          append(",\"spanCount\":0")
          append(",\"ruleIds\":").append(jsonStringArray(result.appliedTransforms.map { it.name }))
          append(",\"reason\":\"\"}")
        }
      }
      is FirewallResult.ScrubbedResult -> {
        buildString {
          append("{\"status\":\"SCRUBBED\"")
          append(",\"text\":").append(jsonString(result.scrubbedText))
          append(",\"spanCount\":").append(result.spans.size)
          append(",\"ruleIds\":").append(jsonStringArray(result.ruleIds.map { it.name }))
          append(",\"reason\":\"\"}")
        }
      }
      is FirewallResult.BlockedResult -> {
        buildString {
          append("{\"status\":\"BLOCKED\"")
          append(",\"text\":\"\"")
          append(",\"spanCount\":").append(result.spanOffsets.size)
          append(",\"ruleIds\":").append(jsonStringArray(result.ruleIds.map { it.name }))
          append(",\"reason\":").append(jsonString(result.reason)).append("}")
        }
      }
    }
  }

  @JavascriptInterface
  fun retraceLogcatJson(mappingText: String, logcatText: String, scrubFirst: Boolean): String {
    if (mappingText.length > MAX_MAPPING_CHARS || logcatText.length > MAX_LOG_CHARS) {
      return "{\"scrubBlocked\":true,\"scrubbedCount\":0,\"scrubbedLog\":\"\",\"warnings\":[\"PAYLOAD_TOO_LARGE\"],\"frames\":[]}"
    }
    var traceInput = logcatText
    var scrubbedCount = 0
    var scrubBlocked = false

    if (scrubFirst) {
      when (val scrub = firewallEngine.scan(logcatText, TrustBoundary.LOCAL_TRIAGE)) {
        is FirewallResult.ScrubbedResult -> {
          traceInput = scrub.scrubbedText
          scrubbedCount = scrub.spans.size
        }
        is FirewallResult.CleanResult -> {
          traceInput = scrub.normalizedText
        }
        is FirewallResult.BlockedResult -> {
          traceInput = ""
          scrubBlocked = true
        }
      }
    }

    val index = R8MappingParser.parse(mappingText)
    val retraced = StackTraceRetracer(index).retraceTrace(traceInput)

    val framesJson = retraced.frames.joinToString(prefix = "[", postfix = "]") { frame ->
      buildString {
        append("{\"compact\":").append(jsonString(frame.formatCompact()))
        append(",\"stackLine\":").append(jsonString(frame.formatStackLine()))
        append(",\"isSynthesized\":").append(frame.isSynthesized)
        append(",\"isInlined\":").append(frame.isInlined)
        append(",\"isAmbiguous\":").append(frame.isAmbiguous)
        append("}")
      }
    }

    return buildString {
      append("{\"scrubBlocked\":").append(scrubBlocked)
      append(",\"scrubbedCount\":").append(scrubbedCount)
      append(",\"scrubbedLog\":").append(jsonString(traceInput))
      append(",\"warnings\":").append(jsonStringArray(retraced.warnings.map { it.name }))
      append(",\"frames\":").append(framesJson)
      append("}")
    }
  }

  private fun jsonStringArray(items: List<String>): String =
    items.joinToString(prefix = "[", postfix = "]") { jsonString(it) }

  private fun jsonString(value: String): String {
    val sb = StringBuilder(value.length + 2)
    sb.append('"')
    for (ch in value) {
      when (ch) {
        '"' -> sb.append("\\\"")
        '\\' -> sb.append("\\\\")
        '\n' -> sb.append("\\n")
        '\r' -> sb.append("\\r")
        '\t' -> sb.append("\\t")
        else -> {
          if (ch.code < 0x20) {
            sb.append(String.format("\\u%04x", ch.code))
          } else {
            sb.append(ch)
          }
        }
      }
    }
    sb.append('"')
    return sb.toString()
  }
}
