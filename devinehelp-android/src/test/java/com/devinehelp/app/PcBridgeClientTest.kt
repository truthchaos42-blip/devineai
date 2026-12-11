package com.devinehelp.app

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets

class PcBridgeClientTest {

  private lateinit var server: HttpServer
  private lateinit var baseUrl: String
  private var requiredToken: String = "pixel-lan-secret-42"
  private var lastReceivedToken: String? = null
  private var lastReceivedClientHeader: String? = null
  private var lastPutBody: String? = null

  @Before
  fun setUp() {
    server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    baseUrl = "http://127.0.0.1:${server.address.port}"

    server.createContext("/api/health") { ex ->
      val response =
        """{"ok":true,"geminiConfigured":true,"lanTokenRequired":${requiredToken.isNotEmpty()}}"""
      val bytes = response.toByteArray(StandardCharsets.UTF_8)
      ex.responseHeaders.add("Content-Type", "application/json")
      ex.sendResponseHeaders(200, bytes.size.toLong())
      ex.responseBody.use { it.write(bytes) }
    }

    server.createContext("/api/library-sync") { ex ->
      lastReceivedToken = ex.requestHeaders.getFirst(PcBridgeClient.HEADER_LAN_TOKEN)
      lastReceivedClientHeader = ex.requestHeaders.getFirst(PcBridgeClient.HEADER_CLIENT)

      if (requiredToken.isNotEmpty() && lastReceivedToken != requiredToken) {
        val err = """{"error":"LAN access token required."}""".toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(401, err.size.toLong())
        ex.responseBody.use { it.write(err) }
        return@createContext
      }

      if (ex.requestMethod == "GET") {
        val innerBundle = """{"schemaVersion":1,"rules":[{"id":"r1","title":"Keep \"R8\" rule"}]}"""
        val resp =
          """{"exists":true,"updatedAtMs":1765123456789,"ruleCount":1,"bundleJson":${MiniJson.quote(innerBundle)}}"""
        val bytes = resp.toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(200, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
        return@createContext
      }

      if (ex.requestMethod == "PUT") {
        if (lastReceivedClientHeader != PcBridgeClient.HEADER_CLIENT_VALUE) {
          val err = """{"error":"Missing X-Requested-With"}""".toByteArray(StandardCharsets.UTF_8)
          ex.sendResponseHeaders(403, err.size.toLong())
          ex.responseBody.use { it.write(err) }
          return@createContext
        }
        lastPutBody = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        val syncPlaybook = MiniJson.extractBoolean(lastPutBody ?: "", "syncPlaybook") ?: false
        val resp =
          """{"ok":true,"updatedAtMs":1765123459999,"ruleCount":6,"playbookSynced":$syncPlaybook,"playbookRelativePath":".agents/AGENTS.md"}"""
        val bytes = resp.toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(200, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
        return@createContext
      }

      ex.sendResponseHeaders(405, -1)
    }

    server.start()
  }

  @After
  fun tearDown() {
    server.stop(0)
  }

  @Test
  fun probeHealthParsesLanTokenRequiredAndGeminiFlags() {
    val client = PcBridgeClient()
    val res = client.probeHealth(baseUrl)
    assertTrue(res.reachable)
    assertTrue(res.ok)
    assertTrue(res.lanTokenRequired)
    assertTrue(res.geminiConfigured)
    assertEquals(200, res.statusCode)
  }

  @Test
  fun verifyLanAuthHandlesMissingWrongAndValidToken() {
    val client = PcBridgeClient()

    val missing = client.verifyLanAuth(baseUrl, null)
    assertFalse(missing.authorized)
    assertEquals(401, missing.statusCode)

    val wrong = client.verifyLanAuth(baseUrl, "wrong-token")
    assertFalse(wrong.authorized)
    assertEquals(401, wrong.statusCode)

    val valid = client.verifyLanAuth(baseUrl, requiredToken)
    assertTrue(valid.authorized)
    assertEquals(200, valid.statusCode)
    assertEquals(requiredToken, lastReceivedToken)
  }

  @Test
  fun pullAndPushLibrarySendLanTokenClientHeaderAndSyncPlaybookTrue() {
    val client = PcBridgeClient()

    val pull = client.pullLibrary(baseUrl, requiredToken).getOrThrow()
    assertTrue(pull.exists)
    assertEquals(1765123456789L, pull.updatedAtMs)
    assertEquals(1, pull.ruleCount)
    val bundleJson = requireNotNull(pull.bundleJson)
    assertTrue(bundleJson.contains("""Keep \"R8\" rule"""))

    val push = client.pushLibrary(
      baseUrl = baseUrl,
      bundleJson = bundleJson,
      lanToken = requiredToken,
      syncPlaybook = true
    ).getOrThrow()

    assertTrue(push.ok)
    assertEquals(6, push.ruleCount)
    assertTrue(push.playbookSynced)
    assertEquals(".agents/AGENTS.md", push.playbookRelativePath)
    assertNull(push.playbookError)
    assertEquals(requiredToken, lastReceivedToken)
    assertEquals(PcBridgeClient.HEADER_CLIENT_VALUE, lastReceivedClientHeader)
    assertEquals(true, MiniJson.extractBoolean(lastPutBody!!, "syncPlaybook"))
    assertEquals(pull.bundleJson, MiniJson.extractString(lastPutBody!!, "bundleJson"))
  }

  @Test
  fun pushLibraryRejectsOversizedPayloadAndCleartextPublicHost() {
    val client = PcBridgeClient(maxResponseBytes = 1024)
    val hugeBundle = "x".repeat(2048)

    val oversize = client.pushLibrary(baseUrl, hugeBundle, requiredToken, syncPlaybook = true)
    assertTrue(oversize.isFailure)

    val publicHttp = client.pushLibrary("http://evil.com:3000", "{}", requiredToken, syncPlaybook = true)
    assertTrue(publicHttp.isFailure)
  }

  @Test
  fun probeHealthDoesNotFollowRedirectsAndEnforcesReadTimeout() {
    val redirectServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    try {
      redirectServer.createContext("/api/health") { ex ->
        ex.responseHeaders.add("Location", "http://127.0.0.1:${server.address.port}/api/health")
        ex.sendResponseHeaders(302, -1)
        ex.close()
      }
      redirectServer.start()

      val client = PcBridgeClient(connectTimeoutMs = 500, healthReadTimeoutMs = 300)
      val redirectRes = client.probeHealth("http://127.0.0.1:${redirectServer.address.port}")
      assertFalse(redirectRes.reachable)
      assertEquals(302, redirectRes.statusCode)
    } finally {
      redirectServer.stop(0)
    }

    val slowServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    try {
      slowServer.createContext("/api/health") { ex ->
        try {
          Thread.sleep(1_200)
        } catch (_: InterruptedException) {
        }
        ex.sendResponseHeaders(200, -1)
        ex.close()
      }
      slowServer.start()

      val client = PcBridgeClient(connectTimeoutMs = 500, healthReadTimeoutMs = 250)
      val slowRes = client.probeHealth("http://127.0.0.1:${slowServer.address.port}")
      assertFalse(slowRes.reachable)
      assertEquals(-1, slowRes.statusCode)
    } finally {
      slowServer.stop(0)
    }
  }
}
