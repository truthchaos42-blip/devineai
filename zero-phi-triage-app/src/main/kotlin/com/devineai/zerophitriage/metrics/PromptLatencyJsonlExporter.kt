package com.devineai.zerophitriage.metrics

import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Deterministic RFC 8259 JSONL telemetry exporter matching `scripts/parse_logs.py` (`LogEntry`).
 *
 * Security & testability guarantees:
 * - Zero `org.json.JSONObject` Android-stub dependency so pure JVM and Robolectric tests execute
 *   identically.
 * - Re-validates `modelName` and `promptTag` via [TelemetrySlugValidator] before formatting so no
 *   PHI or malformed slug can ever be emitted into SAF `.jsonl` exports.
 */
object PromptLatencyJsonlExporter {
  private val isoUtcFormatter: DateTimeFormatter =
    DateTimeFormatter.ISO_OFFSET_DATE_TIME.withZone(ZoneOffset.UTC)

  fun formatEntryToJsonLine(entry: PromptLatencyEntity): String {
    val isoTimestamp = isoUtcFormatter.format(Instant.ofEpochMilli(entry.createdAtEpochMs))
    val cleanModel = TelemetrySlugValidator.requireSafeSlug(entry.modelName, "modelName")
    val cleanTag = TelemetrySlugValidator.requireSafeSlug(entry.promptTag, "promptTag")
    val eventName = "$cleanModel:$cleanTag"
    val statusValue = if (entry.isSuccess) "ok" else "error"
    val latencyDouble = String.format(Locale.US, "%.1f", entry.latencyMs.coerceAtLeast(0L).toDouble())
    val safeTokens = entry.tokenCount.coerceAtLeast(0)

    return buildString(140) {
      append("{\"timestamp\":\"")
      append(escapeJsonString(isoTimestamp))
      append("\",\"event\":\"")
      append(escapeJsonString(eventName))
      append("\",\"latency_ms\":")
      append(latencyDouble)
      append(",\"token_count\":")
      append(safeTokens)
      append(",\"status\":\"")
      append(statusValue)
      append("\"}")
    }
  }

  fun formatAllToJsonl(entries: List<PromptLatencyEntity>): String {
    if (entries.isEmpty()) return ""
    return entries.joinToString(separator = "\n", postfix = "\n") { entry ->
      formatEntryToJsonLine(entry)
    }
  }

  fun formatTailPreviewToJsonl(entries: List<PromptLatencyEntity>, maxLines: Int = 20): String {
    if (entries.isEmpty() || maxLines <= 0) return ""
    return entries.takeLast(maxLines).joinToString(separator = "\n", postfix = "\n") { entry ->
      formatEntryToJsonLine(entry)
    }
  }

  fun writeToOutputStream(entries: List<PromptLatencyEntity>, outputStream: OutputStream): Int {
    outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
      for (entry in entries) {
        writer.write(formatEntryToJsonLine(entry))
        writer.newLine()
      }
      writer.flush()
    }
    return entries.size
  }

  fun writeToFile(entries: List<PromptLatencyEntity>, destinationFile: File): Int {
    destinationFile.parentFile?.mkdirs()
    destinationFile.outputStream().use { stream ->
      return writeToOutputStream(entries, stream)
    }
  }

  private fun escapeJsonString(raw: String): String {
    val sb = StringBuilder(raw.length + 8)
    for (ch in raw) {
      when (ch) {
        '\\' -> sb.append("\\\\")
        '"' -> sb.append("\\\"")
        '\n' -> sb.append("\\n")
        '\r' -> sb.append("\\r")
        '\t' -> sb.append("\\t")
        else -> sb.append(ch)
      }
    }
    return sb.toString()
  }
}
