package com.devinehelp.app

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Hardened HTTP client for the Devinehelp PC bridge (`server.ts`).
 *
 * Features:
 * - Strict connect & read timeouts and `instanceFollowRedirects = false` (blocks redirect SSRF).
 * - Guaranteed `HttpURLConnection.disconnect()` + stream closure in `finally`.
 * - Bounded response reads (`MAX_RESPONSE_BYTES = 512 KB`, matching `server.ts` Express limit).
 * - Optional `X-Devinehelp-Token` header auth for LAN access (`DEVINEHELP_LAN_TOKEN`).
 * - Single-endpoint `PUT /api/library-sync` with `X-Requested-With: DevinehelpClient` and
 *   `syncPlaybook: true` to atomically update `.triage/triage-library.json` and `.agents/AGENTS.md`.
 */
class PcBridgeClient(
  private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
  private val healthReadTimeoutMs: Int = DEFAULT_HEALTH_READ_TIMEOUT_MS,
  private val syncReadTimeoutMs: Int = DEFAULT_SYNC_READ_TIMEOUT_MS,
  private val maxResponseBytes: Int = MAX_RESPONSE_BYTES
) {

  companion object {
    const val HEADER_LAN_TOKEN = "X-Devinehelp-Token"
    const val HEADER_CLIENT = "X-Requested-With"
    const val HEADER_CLIENT_VALUE = "DevinehelpClient"
    const val DEFAULT_CONNECT_TIMEOUT_MS = 1_500
    const val DEFAULT_HEALTH_READ_TIMEOUT_MS = 2_000
    const val DEFAULT_SYNC_READ_TIMEOUT_MS = 10_000
    const val MAX_RESPONSE_BYTES = 512 * 1024
  }

  data class HealthProbeResult(
    val reachable: Boolean,
    val ok: Boolean,
    val lanTokenRequired: Boolean,
    val geminiConfigured: Boolean,
    val statusCode: Int,
    val errorMessage: String? = null
  )

  data class AuthCheckResult(
    val authorized: Boolean,
    val statusCode: Int,
    val errorMessage: String? = null
  )

  data class LibraryPullResult(
    val exists: Boolean,
    val updatedAtMs: Long?,
    val bundleJson: String?,
    val ruleCount: Int
  )

  data class LibraryPushResult(
    val ok: Boolean,
    val updatedAtMs: Long,
    val ruleCount: Int,
    val playbookSynced: Boolean,
    val playbookRelativePath: String?,
    val playbookError: String?
  )

  class BridgeHttpException(
    val statusCode: Int,
    override val message: String
  ) : Exception(message)

  fun probeHealth(baseUrl: String): HealthProbeResult {
    val validated = EndpointPolicy.validatePcServerUrl(baseUrl).getOrElse { err ->
      return HealthProbeResult(
        reachable = false,
        ok = false,
        lanTokenRequired = false,
        geminiConfigured = false,
        statusCode = -1,
        errorMessage = err.message
      )
    }

    var conn: HttpURLConnection? = null
    return try {
      conn = openConnection("$validated/api/health", "GET", healthReadTimeoutMs)
      val code = conn.responseCode
      val body = readBoundedBody(conn)
      if (code !in 200..299) {
        return HealthProbeResult(
          reachable = false,
          ok = false,
          lanTokenRequired = false,
          geminiConfigured = false,
          statusCode = code,
          errorMessage = MiniJson.extractString(body, "error") ?: "Health check failed (HTTP $code)."
        )
      }
      val ok = MiniJson.extractBoolean(body, "ok") ?: true
      val lanTokenRequired = MiniJson.extractBoolean(body, "lanTokenRequired") ?: false
      val geminiConfigured = MiniJson.extractBoolean(body, "geminiConfigured") ?: false
      HealthProbeResult(
        reachable = ok,
        ok = ok,
        lanTokenRequired = lanTokenRequired,
        geminiConfigured = geminiConfigured,
        statusCode = code
      )
    } catch (err: Exception) {
      HealthProbeResult(
        reachable = false,
        ok = false,
        lanTokenRequired = false,
        geminiConfigured = false,
        statusCode = -1,
        errorMessage = err.message ?: "Unable to reach $validated."
      )
    } finally {
      conn?.disconnect()
    }
  }

  /**
   * Verifies LAN token access against `/api/library-sync` (`requireLanAccess` in `server.ts`).
   */
  fun verifyLanAuth(baseUrl: String, lanToken: String?): AuthCheckResult {
    val validated = EndpointPolicy.validatePcServerUrl(baseUrl).getOrElse { err ->
      return AuthCheckResult(authorized = false, statusCode = -1, errorMessage = err.message)
    }

    var conn: HttpURLConnection? = null
    return try {
      conn = openConnection("$validated/api/library-sync", "GET", healthReadTimeoutMs)
      applyLanTokenHeader(conn, lanToken)
      val code = conn.responseCode
      val body = readBoundedBody(conn)
      when {
        code in 200..299 -> AuthCheckResult(authorized = true, statusCode = code)
        code == 401 -> AuthCheckResult(
          authorized = false,
          statusCode = 401,
          errorMessage = MiniJson.extractString(body, "error")
            ?: "LAN access token required or invalid (HTTP 401)."
        )
        else -> AuthCheckResult(
          authorized = false,
          statusCode = code,
          errorMessage = MiniJson.extractString(body, "error")
            ?: "Server returned HTTP $code."
        )
      }
    } catch (err: Exception) {
      AuthCheckResult(
        authorized = false,
        statusCode = -1,
        errorMessage = err.message ?: "Auth verification failed."
      )
    } finally {
      conn?.disconnect()
    }
  }

  fun pullLibrary(baseUrl: String, lanToken: String? = null): Result<LibraryPullResult> {
    val validated = EndpointPolicy.validatePcServerUrl(baseUrl).getOrElse { return Result.failure(it) }
    var conn: HttpURLConnection? = null
    return try {
      conn = openConnection("$validated/api/library-sync", "GET", syncReadTimeoutMs)
      applyLanTokenHeader(conn, lanToken)
      val code = conn.responseCode
      val body = readBoundedBody(conn)
      if (code !in 200..299) {
        val errMsg = MiniJson.extractString(body, "error")
          ?: if (code == 401) "LAN access token required or invalid (HTTP 401)."
          else "Workspace sync read failed (HTTP $code)."
        return Result.failure(BridgeHttpException(code, errMsg))
      }

      val exists = MiniJson.extractBoolean(body, "exists") ?: false
      val updatedAtMs = MiniJson.extractLong(body, "updatedAtMs")
      val bundleJson = MiniJson.extractString(body, "bundleJson")
      val ruleCount = MiniJson.extractLong(body, "ruleCount")?.toInt() ?: 0

      Result.success(
        LibraryPullResult(
          exists = exists,
          updatedAtMs = updatedAtMs,
          bundleJson = bundleJson,
          ruleCount = ruleCount
        )
      )
    } catch (err: Exception) {
      Result.failure(err)
    } finally {
      conn?.disconnect()
    }
  }

  /**
   * Pushes the triage library bundle to `PUT /api/library-sync` in a single request,
   * optionally syncing `.agents/AGENTS.md` atomically when [syncPlaybook] is `true`.
   */
  fun pushLibrary(
    baseUrl: String,
    bundleJson: String,
    lanToken: String? = null,
    syncPlaybook: Boolean = true
  ): Result<LibraryPushResult> {
    val validated = EndpointPolicy.validatePcServerUrl(baseUrl).getOrElse { return Result.failure(it) }
    val payload = buildPushPayloadJson(bundleJson, syncPlaybook)
    val payloadBytes = payload.toByteArray(StandardCharsets.UTF_8)
    if (payloadBytes.size > maxResponseBytes) {
      return Result.failure(
        IllegalArgumentException("Sync payload exceeds ${maxResponseBytes / 1024} KB limit.")
      )
    }

    var conn: HttpURLConnection? = null
    return try {
      conn = openConnection("$validated/api/library-sync", "PUT", syncReadTimeoutMs).apply {
        doOutput = true
        setRequestProperty("Content-Type", "application/json; charset=utf-8")
        setRequestProperty(HEADER_CLIENT, HEADER_CLIENT_VALUE)
        setFixedLengthStreamingMode(payloadBytes.size)
      }
      applyLanTokenHeader(conn, lanToken)
      conn.outputStream.use { out ->
        out.write(payloadBytes)
      }

      val code = conn.responseCode
      val body = readBoundedBody(conn)
      if (code !in 200..299) {
        val errMsg = MiniJson.extractString(body, "error")
          ?: if (code == 401) "LAN access token required or invalid (HTTP 401)."
          else "Workspace sync write failed (HTTP $code)."
        return Result.failure(BridgeHttpException(code, errMsg))
      }

      val ok = MiniJson.extractBoolean(body, "ok") ?: false
      if (!ok) {
        val errMsg = MiniJson.extractString(body, "error") ?: "Server rejected workspace sync."
        return Result.failure(BridgeHttpException(code, errMsg))
      }

      Result.success(
        LibraryPushResult(
          ok = true,
          updatedAtMs = MiniJson.extractLong(body, "updatedAtMs") ?: System.currentTimeMillis(),
          ruleCount = MiniJson.extractLong(body, "ruleCount")?.toInt() ?: 0,
          playbookSynced = MiniJson.extractBoolean(body, "playbookSynced") ?: false,
          playbookRelativePath = MiniJson.extractString(body, "playbookRelativePath"),
          playbookError = MiniJson.extractString(body, "playbookError")
        )
      )
    } catch (err: Exception) {
      Result.failure(err)
    } finally {
      conn?.disconnect()
    }
  }

  private fun openConnection(url: String, method: String, readTimeoutMs: Int): HttpURLConnection {
    return (URL(url).openConnection() as HttpURLConnection).apply {
      this.connectTimeout = connectTimeoutMs
      this.readTimeout = readTimeoutMs
      this.requestMethod = method
      this.instanceFollowRedirects = false
      this.useCaches = false
      setRequestProperty("Accept", "application/json")
    }
  }

  private fun applyLanTokenHeader(conn: HttpURLConnection, lanToken: String?) {
    val sanitized = EndpointPolicy.sanitizeLanToken(lanToken)
    if (sanitized.isNotEmpty()) {
      conn.setRequestProperty(HEADER_LAN_TOKEN, sanitized)
    }
  }

  private fun readBoundedBody(conn: HttpURLConnection): String {
    val stream: InputStream = try {
      if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
    } catch (_: Exception) {
      conn.errorStream
    } ?: return ""

    stream.use { input ->
      val out = ByteArrayOutputStream()
      val buf = ByteArray(4096)
      var total = 0
      while (true) {
        val remaining = maxResponseBytes - total
        if (remaining <= 0) break
        val read = input.read(buf, 0, minOf(buf.size, remaining))
        if (read == -1) break
        out.write(buf, 0, read)
        total += read
      }
      return out.toString(StandardCharsets.UTF_8.name())
    }
  }

  internal fun buildPushPayloadJson(bundleJson: String, syncPlaybook: Boolean): String {
    return "{\"bundleJson\":${MiniJson.quote(bundleJson)},\"syncPlaybook\":$syncPlaybook}"
  }
}

/**
 * Minimal, dependency-free JSON serializer/reader for flat PC bridge response objects.
 * Avoids Android `org.json` stub pitfalls in pure JVM unit tests while accurately handling
 * JSON string escapes (including nested JSON strings like `bundleJson`).
 */
internal object MiniJson {
  fun quote(value: String): String {
    val sb = StringBuilder(value.length + 16)
    sb.append('"')
    for (ch in value) {
      when (ch) {
        '"' -> sb.append("\\\"")
        '\\' -> sb.append("\\\\")
        '\b' -> sb.append("\\b")
        '\u000C' -> sb.append("\\f")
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

  fun extractString(json: String, key: String): String? {
    val idx = findTopLevelValueStart(json, key) ?: return null
    if (idx >= json.length || json[idx] != '"') return null
    return parseString(json, idx)?.first
  }

  fun extractBoolean(json: String, key: String): Boolean? {
    val idx = findTopLevelValueStart(json, key) ?: return null
    return when {
      json.startsWith("true", idx) -> true
      json.startsWith("false", idx) -> false
      else -> null
    }
  }

  fun extractLong(json: String, key: String): Long? {
    val idx = findTopLevelValueStart(json, key) ?: return null
    var end = idx
    if (end < json.length && json[end] == '-') end++
    while (end < json.length && (json[end].isDigit() || json[end] == '.')) end++
    if (end == idx) return null
    val token = json.substring(idx, end)
    return token.toLongOrNull() ?: token.toDoubleOrNull()?.toLong()
  }

  private fun findTopLevelValueStart(json: String, targetKey: String): Int? {
    var i = skipWs(json, 0)
    if (i >= json.length || json[i] != '{') return null
    i++
    while (i < json.length) {
      i = skipWs(json, i)
      if (i >= json.length || json[i] == '}') return null
      if (json[i] == ',') {
        i++
        continue
      }
      if (json[i] != '"') return null
      val parsedKey = parseString(json, i) ?: return null
      val key = parsedKey.first
      i = skipWs(json, parsedKey.second)
      if (i >= json.length || json[i] != ':') return null
      i = skipWs(json, i + 1)
      if (key == targetKey) return i
      i = skipValue(json, i) ?: return null
    }
    return null
  }

  private fun parseString(json: String, startQuote: Int): Pair<String, Int>? {
    if (startQuote >= json.length || json[startQuote] != '"') return null
    val sb = StringBuilder()
    var i = startQuote + 1
    while (i < json.length) {
      val ch = json[i]
      if (ch == '"') return sb.toString() to (i + 1)
      if (ch == '\\') {
        i++
        if (i >= json.length) return null
        when (val esc = json[i]) {
          '"' -> sb.append('"')
          '\\' -> sb.append('\\')
          '/' -> sb.append('/')
          'b' -> sb.append('\b')
          'f' -> sb.append('\u000C')
          'n' -> sb.append('\n')
          'r' -> sb.append('\r')
          't' -> sb.append('\t')
          'u' -> {
            if (i + 4 >= json.length) return null
            val hex = json.substring(i + 1, i + 5)
            val codePoint = hex.toIntOrNull(16) ?: return null
            sb.append(codePoint.toChar())
            i += 4
          }
          else -> sb.append(esc)
        }
      } else {
        sb.append(ch)
      }
      i++
    }
    return null
  }

  private fun skipValue(json: String, start: Int): Int? {
    val i = skipWs(json, start)
    if (i >= json.length) return null
    return when (json[i]) {
      '"' -> parseString(json, i)?.second
      '{' -> skipContainer(json, i, '{', '}')
      '[' -> skipContainer(json, i, '[', ']')
      else -> {
        var j = i
        while (j < json.length && json[j] != ',' && json[j] != '}' && json[j] != ']' && !json[j].isWhitespace()) {
          j++
        }
        j
      }
    }
  }

  private fun skipContainer(json: String, start: Int, open: Char, close: Char): Int? {
    var depth = 0
    var i = start
    while (i < json.length) {
      when (json[i]) {
        '"' -> i = parseString(json, i)?.second ?: return null
        open -> {
          depth++
          i++
        }
        close -> {
          depth--
          i++
          if (depth == 0) return i
        }
        else -> i++
      }
    }
    return null
  }

  private fun skipWs(json: String, start: Int): Int {
    var i = start
    while (i < json.length && json[i].isWhitespace()) i++
    return i
  }
}
