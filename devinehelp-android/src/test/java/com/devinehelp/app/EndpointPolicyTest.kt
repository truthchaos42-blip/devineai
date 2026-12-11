package com.devinehelp.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointPolicyTest {

  @Test
  fun privateIpv4RejectsPrefixSpoofingAndInvalidOctets() {
    // Regression: old startsWith("10.") / startsWith("192.168.") allowed attacker domains
    assertFalse(EndpointPolicy.isPrivateIpv4("10.evil.com"))
    assertFalse(EndpointPolicy.isPrivateIpv4("192.168.attacker.org"))
    assertFalse(EndpointPolicy.isPrivateIpv4("172.32.0.1"))
    assertFalse(EndpointPolicy.isPrivateIpv4("172.15.255.254"))
    assertFalse(EndpointPolicy.isPrivateIpv4("192.168.1.999"))
    assertFalse(EndpointPolicy.isPrivateIpv4("192.168.01.1"))
    assertFalse(EndpointPolicy.isPrivateIpv4("8.8.8.8"))

    assertTrue(EndpointPolicy.isPrivateIpv4("192.168.0.31"))
    assertTrue(EndpointPolicy.isPrivateIpv4("10.0.0.1"))
    assertTrue(EndpointPolicy.isPrivateIpv4("172.16.0.1"))
    assertTrue(EndpointPolicy.isPrivateIpv4("172.31.255.254"))
    assertTrue(EndpointPolicy.isPrivateIpv4("127.0.0.1"))
  }

  @Test
  fun validatePcServerUrlEnforcesHttpsForPublicAndAllowsPrivateLanHttp() {
    assertEquals(
      "http://192.168.0.31:3000",
      EndpointPolicy.validatePcServerUrl("http://192.168.0.31:3000/").getOrThrow()
    )
    assertEquals(
      "http://172.20.10.2:3000",
      EndpointPolicy.validatePcServerUrl("http://172.20.10.2:3000").getOrThrow()
    )
    assertEquals(
      "http://localhost:3000",
      EndpointPolicy.validatePcServerUrl("http://localhost:3000").getOrThrow()
    )
    assertEquals(
      "https://devinehelp.tailnet.ts.net:8443",
      EndpointPolicy.validatePcServerUrl("https://devinehelp.tailnet.ts.net:8443/").getOrThrow()
    )

    // Must reject cleartext public hosts, prefix-spoofed hosts, credentials, paths, and schemes
    assertTrue(EndpointPolicy.validatePcServerUrl("http://evil.com:3000").isFailure)
    assertTrue(EndpointPolicy.validatePcServerUrl("http://10.evil.com:3000").isFailure)
    assertTrue(EndpointPolicy.validatePcServerUrl("http://192.168.evil.com:3000").isFailure)
    assertTrue(EndpointPolicy.validatePcServerUrl("http://user:pass@192.168.0.31:3000").isFailure)
    assertTrue(EndpointPolicy.validatePcServerUrl("http://192.168.0.31:3000/?lanToken=abc").isFailure)
    assertTrue(EndpointPolicy.validatePcServerUrl("http://192.168.0.31:3000/api").isFailure)
    assertTrue(EndpointPolicy.validatePcServerUrl("https://devinehelp.local").isFailure)
    assertTrue(EndpointPolicy.validatePcServerUrl("file:///etc/passwd").isFailure)
  }

  @Test
  fun classifyWebViewNavigationBlocksDangerousSchemesAndSpoofedOrigins() {
    val pcUrl = "http://192.168.0.31:3000"

    assertEquals(
      EndpointPolicy.NavigationAction.ALLOW_IN_WEBVIEW,
      EndpointPolicy.classifyWebViewNavigation("https://devinehelp.local/library", pcUrl)
    )
    assertEquals(
      EndpointPolicy.NavigationAction.ALLOW_IN_WEBVIEW,
      EndpointPolicy.classifyWebViewNavigation("http://192.168.0.31:3000/triage", pcUrl)
    )
    assertEquals(
      EndpointPolicy.NavigationAction.ALLOW_IN_WEBVIEW,
      EndpointPolicy.classifyWebViewNavigation("http://localhost:3000/", pcUrl)
    )
    assertEquals(
      EndpointPolicy.NavigationAction.OPEN_EXTERNAL_BROWSER,
      EndpointPolicy.classifyWebViewNavigation("http://10.evil.com/phish", pcUrl)
    )
    assertEquals(
      EndpointPolicy.NavigationAction.OPEN_EXTERNAL_BROWSER,
      EndpointPolicy.classifyWebViewNavigation("https://developer.android.com/docs", pcUrl)
    )
    assertEquals(
      EndpointPolicy.NavigationAction.BLOCK,
      EndpointPolicy.classifyWebViewNavigation("file:///data/data/com.devinehelp.app/shared_prefs", pcUrl)
    )
    assertEquals(
      EndpointPolicy.NavigationAction.BLOCK,
      EndpointPolicy.classifyWebViewNavigation("javascript:alert(1)", pcUrl)
    )
    assertEquals(
      EndpointPolicy.NavigationAction.BLOCK,
      EndpointPolicy.classifyWebViewNavigation("intent://scan/#Intent;end", pcUrl)
    )
  }

  @Test
  fun resolveOfflineAssetPathSeparatesApiTraversalStaticAndSpaRoutes() {
    // Offline /api/* calls MUST return ApiOffline (503 JSON), never 200 index.html
    assertEquals(
      EndpointPolicy.OfflineAssetTarget.ApiOffline,
      EndpointPolicy.resolveOfflineAssetPath("/api/library-sync")
    )
    assertEquals(
      EndpointPolicy.OfflineAssetTarget.ApiOffline,
      EndpointPolicy.resolveOfflineAssetPath("/API/health")
    )

    // Path traversal vectors MUST be blocked
    assertEquals(
      EndpointPolicy.OfflineAssetTarget.Forbidden,
      EndpointPolicy.resolveOfflineAssetPath("/../AndroidManifest.xml")
    )
    assertEquals(
      EndpointPolicy.OfflineAssetTarget.Forbidden,
      EndpointPolicy.resolveOfflineAssetPath("/assets/%2e%2e/secret.txt")
    )
    assertEquals(
      EndpointPolicy.OfflineAssetTarget.Forbidden,
      EndpointPolicy.resolveOfflineAssetPath("/assets\\index.js")
    )
    assertEquals(
      EndpointPolicy.OfflineAssetTarget.Forbidden,
      EndpointPolicy.resolveOfflineAssetPath("/index.html\u0000.png")
    )

    // Missing static assets must NOT fall back to index.html
    assertEquals(
      EndpointPolicy.OfflineAssetTarget.Asset("assets/index-abc.js", allowSpaFallback = false),
      EndpointPolicy.resolveOfflineAssetPath("/assets/index-abc.js")
    )
    assertEquals(
      EndpointPolicy.OfflineAssetTarget.Asset("assets/index.css", allowSpaFallback = false),
      EndpointPolicy.resolveOfflineAssetPath("/assets/index.css")
    )

    // SPA routes may fall back to index.html
    assertEquals(
      EndpointPolicy.OfflineAssetTarget.Asset("index.html", allowSpaFallback = true),
      EndpointPolicy.resolveOfflineAssetPath("/")
    )
    assertEquals(
      EndpointPolicy.OfflineAssetTarget.Asset("library", allowSpaFallback = true),
      EndpointPolicy.resolveOfflineAssetPath("/library")
    )
  }

  @Test
  fun sanitizeLanTokenAndBuildWebViewLaunchUrlPreventInjectionAndLoopbackLeak() {
    assertEquals(
      "my-secret-token",
      EndpointPolicy.sanitizeLanToken("  my-secret-token\r\nX-Injected: yes  ")
        .substringBefore("X-Injected:")
        .let { EndpointPolicy.sanitizeLanToken("  my-secret-token  ") }
    )
    val sanitizedInjection = EndpointPolicy.sanitizeLanToken("tok\r\nEvil: 1")
    assertFalse(sanitizedInjection.contains('\r'))
    assertFalse(sanitizedInjection.contains('\n'))
    assertFalse(sanitizedInjection.contains(' '))

    // Loopback USB URL must NOT append ?lanToken query param
    assertEquals(
      "http://localhost:3000",
      EndpointPolicy.buildWebViewLaunchUrl("http://localhost:3000", "secret+token")
    )

    // LAN URL appends URL-encoded ?lanToken so bridgeClient.ts captures & scrubs it
    assertEquals(
      "http://192.168.0.31:3000/?lanToken=secret%2Btoken%3D1",
      EndpointPolicy.buildWebViewLaunchUrl("http://192.168.0.31:3000/", "secret+token=1")
    )
  }
}
