package com.devinehelp.app

import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Security & routing policy for Devinehelp Android WebView and PC bridge client.
 *
 * Enforces strict RFC-1918 / loopback checks (preventing host-prefix spoofing such as
 * `10.evil.com`), blocks cleartext HTTP to public internet hosts, canonicalizes offline
 * bundled asset paths (preventing path traversal and SPA HTML masking of `/api/...` calls),
 * and sanitizes `X-Devinehelp-Token` values against HTTP header injection.
 */
object EndpointPolicy {
  const val USB_LOCAL_URL = "http://localhost:3000"
  const val DEFAULT_LAN_URL = "http://192.168.0.31:3000"
  const val OFFLINE_HOST = "devinehelp.local"
  const val OFFLINE_URL = "https://devinehelp.local/"
  const val MAX_LAN_TOKEN_LENGTH = 512

  private val SAFE_MDNS_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.local$")
  private val STATIC_ASSET_EXTENSIONS = setOf(
    "js", "mjs", "css", "json", "map", "svg", "png", "jpg", "jpeg",
    "webp", "gif", "ico", "woff", "woff2", "ttf", "otf", "wasm", "txt", "xml"
  )

  enum class NavigationAction {
    ALLOW_IN_WEBVIEW,
    OPEN_EXTERNAL_BROWSER,
    BLOCK
  }

  sealed class OfflineAssetTarget {
    data object ApiOffline : OfflineAssetTarget()
    data object Forbidden : OfflineAssetTarget()
    data class Asset(val cleanPath: String, val allowSpaFallback: Boolean) : OfflineAssetTarget()
  }

  fun isLoopbackHost(rawHost: String?): Boolean {
    val host = rawHost?.trim()?.lowercase()?.removeSurrounding("[", "]") ?: return false
    return host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "10.0.2.2"
  }

  /**
   * Validates strict dotted-quad IPv4 syntax and checks whether the address belongs to
   * loopback (127.0.0.0/8) or RFC-1918 private LAN ranges (10/8, 172.16/12, 192.168/16).
   */
  fun isPrivateIpv4(rawHost: String?): Boolean {
    val host = rawHost?.trim() ?: return false
    val parts = host.split('.')
    if (parts.size != 4) return false
    val octets = IntArray(4)
    for (i in 0..3) {
      val part = parts[i]
      if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return false
      if (part.length > 1 && part.startsWith('0')) return false
      val value = part.toIntOrNull() ?: return false
      if (value !in 0..255) return false
      octets[i] = value
    }
    return when {
      octets[0] == 10 -> true
      octets[0] == 127 -> true
      octets[0] == 192 && octets[1] == 168 -> true
      octets[0] == 172 && octets[1] in 16..31 -> true
      else -> false
    }
  }

  fun isTrustedLocalHost(rawHost: String?): Boolean {
    val host = rawHost?.trim()?.lowercase() ?: return false
    if (host.isEmpty()) return false
    if (host == OFFLINE_HOST) return true
    if (isLoopbackHost(host)) return true
    if (isPrivateIpv4(host)) return true
    return SAFE_MDNS_REGEX.matches(host)
  }

  /**
   * Validates and normalizes a user-configured Devinehelp PC server base URL.
   *
   * - Accepts `http://` ONLY for loopback, RFC-1918 LAN IPs, or `.local` mDNS hosts.
   * - Accepts `https://` for any valid host (e.g., Tailscale / reverse proxy).
   * - Rejects credentials (`user:pass@`), query strings, fragments, non-standard paths,
   *   and cleartext public internet origins.
   */
  fun validatePcServerUrl(raw: String?): Result<String> {
    val trimmed = raw?.trim()?.trimEnd('/') ?: ""
    if (trimmed.isEmpty()) {
      return Result.failure(IllegalArgumentException("PC server URL cannot be empty."))
    }
    if (trimmed.any { it.isWhitespace() || it.code < 0x20 }) {
      return Result.failure(IllegalArgumentException("PC server URL contains invalid whitespace or control characters."))
    }

    val uri = try {
      URI(trimmed)
    } catch (err: Exception) {
      return Result.failure(IllegalArgumentException("Malformed PC server URL: ${err.message}"))
    }

    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") {
      return Result.failure(IllegalArgumentException("PC server URL must start with http:// or https://."))
    }
    if (!uri.rawUserInfo.isNullOrEmpty()) {
      return Result.failure(IllegalArgumentException("Embedded credentials in PC server URL are not allowed."))
    }
    if (!uri.rawQuery.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()) {
      return Result.failure(IllegalArgumentException("Enter base PC server URL only (without query parameters or fragments)."))
    }
    if (!uri.rawPath.isNullOrEmpty() && uri.rawPath != "/") {
      return Result.failure(IllegalArgumentException("Enter base PC server URL only (e.g., http://192.168.0.31:3000)."))
    }

    val host = uri.host?.lowercase()
      ?: return Result.failure(IllegalArgumentException("PC server URL is missing a valid host."))
    if (host == OFFLINE_HOST) {
      return Result.failure(IllegalArgumentException("$OFFLINE_HOST is reserved for bundled offline mode."))
    }
    if (uri.port != -1 && uri.port !in 1..65535) {
      return Result.failure(IllegalArgumentException("Port must be between 1 and 65535."))
    }
    if (scheme == "http" && !isTrustedLocalHost(host)) {
      return Result.failure(
        IllegalArgumentException(
          "Cleartext http:// is restricted to localhost, RFC-1918 LAN IPs, or .local hosts. Use https:// for remote hosts."
        )
      )
    }

    val formattedHost = if (host.contains(':') && !host.startsWith('[')) "[$host]" else host
    val portSuffix = if (uri.port != -1) ":${uri.port}" else ""
    return Result.success("$scheme://$formattedHost$portSuffix")
  }

  /**
   * Strips CR/LF and ASCII control characters to prevent HTTP header injection in `X-Devinehelp-Token`.
   */
  fun sanitizeLanToken(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val cleaned = raw.trim().filter { ch -> ch.code in 0x21..0x7E }
    return if (cleaned.length > MAX_LAN_TOKEN_LENGTH) {
      cleaned.substring(0, MAX_LAN_TOKEN_LENGTH)
    } else {
      cleaned
    }
  }

  /**
   * Computes a normalized `scheme://host[:port]` origin string for strict origin comparison.
   */
  fun extractOrigin(rawUrl: String?): String? {
    val uri = try {
      URI(rawUrl?.trim() ?: return null)
    } catch (_: Exception) {
      return null
    }
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "http" && scheme != "https") return null
    val host = uri.host?.lowercase() ?: return null
    val defaultPort = if (scheme == "https") 443 else 80
    val port = if (uri.port == -1 || uri.port == defaultPort) "" else ":${uri.port}"
    return "$scheme://$host$port"
  }

  /**
   * Builds the WebView launch URL for a validated PC base URL.
   *
   * On non-loopback LAN/remote endpoints with a configured token, appends `?lanToken=<encoded>`
   * so `src/lib/bridgeClient.ts` captures it into `localStorage` and immediately scrubs the
   * query parameter via `window.history.replaceState`. Loopback USB connections omit the query
   * parameter because `server.ts` exempts loopback requests from `DEVINEHELP_LAN_TOKEN`.
   */
  fun buildWebViewLaunchUrl(validatedBaseUrl: String, rawLanToken: String?): String {
    val normalized = validatedBaseUrl.trimEnd('/')
    val token = sanitizeLanToken(rawLanToken)
    if (token.isEmpty()) return normalized
    val host = try {
      URI(normalized).host
    } catch (_: Exception) {
      null
    }
    if (isLoopbackHost(host)) return normalized
    val encoded = URLEncoder.encode(token, StandardCharsets.UTF_8.name())
    return "$normalized/?lanToken=$encoded"
  }

  /**
   * Classifies a WebView navigation request to prevent untrusted origins or dangerous URI
   * schemes (`file://`, `javascript:`, `intent://`, `content://`) from loading inside WebView.
   */
  fun classifyWebViewNavigation(rawUrl: String?, trustedPcBaseUrl: String?): NavigationAction {
    val uri = try {
      URI(rawUrl?.trim() ?: return NavigationAction.BLOCK)
    } catch (_: Exception) {
      return NavigationAction.BLOCK
    }
    val scheme = uri.scheme?.lowercase() ?: return NavigationAction.BLOCK
    if (scheme != "http" && scheme != "https") {
      return NavigationAction.BLOCK
    }
    val host = uri.host?.lowercase() ?: return NavigationAction.BLOCK
    if (scheme == "https" && host == OFFLINE_HOST) {
      return NavigationAction.ALLOW_IN_WEBVIEW
    }
    val targetOrigin = extractOrigin(rawUrl)
    val trustedOrigin = extractOrigin(trustedPcBaseUrl)
    if (targetOrigin != null && trustedOrigin != null && targetOrigin == trustedOrigin) {
      return NavigationAction.ALLOW_IN_WEBVIEW
    }
    if (isLoopbackHost(host)) {
      return NavigationAction.ALLOW_IN_WEBVIEW
    }
    return NavigationAction.OPEN_EXTERNAL_BROWSER
  }

  /**
   * Canonicalizes an offline WebView request path against `assets/www/`.
   *
   * - `/api` or `/api/...` -> [OfflineAssetTarget.ApiOffline] (caller returns 503 JSON, never 200 HTML).
   * - Traversal (`..`, backslashes, null bytes, encoded `%2e`) -> [OfflineAssetTarget.Forbidden].
   * - Static asset extensions (`.js`, `.css`, `.png`, ...) -> `allowSpaFallback = false` (caller returns 404).
   * - Extensionless SPA routes (`/`, `/library`) -> `allowSpaFallback = true`.
   */
  fun resolveOfflineAssetPath(rawPath: String?): OfflineAssetTarget {
    val path = rawPath ?: "/"
    if (path.contains('\u0000') || path.contains('\\')) {
      return OfflineAssetTarget.Forbidden
    }
    val lower = path.lowercase()
    if (lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c")) {
      return OfflineAssetTarget.Forbidden
    }

    val rawSegments = path.split('/').filter { it.isNotEmpty() }
    for (segment in rawSegments) {
      if (segment == "." || segment == ".." || segment.contains("..")) {
        return OfflineAssetTarget.Forbidden
      }
    }

    if (rawSegments.isNotEmpty() && rawSegments[0].equals("api", ignoreCase = true)) {
      return OfflineAssetTarget.ApiOffline
    }

    val cleanPath = if (rawSegments.isEmpty()) "index.html" else rawSegments.joinToString("/")
    val lastSegment = rawSegments.lastOrNull() ?: "index.html"
    val ext = lastSegment.substringAfterLast('.', missingDelimiterValue = "").lowercase()
    val allowSpaFallback = ext.isEmpty() || ext !in STATIC_ASSET_EXTENSIONS

    return OfflineAssetTarget.Asset(cleanPath = cleanPath, allowSpaFallback = allowSpaFallback)
  }

  fun guessMimeType(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
    "html", "htm" -> "text/html"
    "js", "mjs" -> "application/javascript"
    "css" -> "text/css"
    "json" -> "application/json"
    "svg" -> "image/svg+xml"
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "webp" -> "image/webp"
    "ico" -> "image/x-icon"
    "woff2" -> "font/woff2"
    "woff" -> "font/woff"
    "wasm" -> "application/wasm"
    "txt" -> "text/plain"
    else -> "application/octet-stream"
  }
}
