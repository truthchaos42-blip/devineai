package com.devinehelp.app

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

class MainActivity : ComponentActivity() {

  companion object {
    private const val PREFS_NAME = "devinehelp_prefs"
    private const val KEY_CUSTOM_URL = "custom_pc_url"
    private const val KEY_LAN_TOKEN = "pc_lan_token"
    private const val BG_DARK_HEX = "#020617"
    private const val BAR_DARK_HEX = "#0F172A"
    private const val TEXT_MUTED_HEX = "#94A3B8"
    private const val TEXT_WARN_HEX = "#FBBF24"
    private const val TEXT_OK_HEX = "#34D399"
  }

  private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
  private val bridgeClient = PcBridgeClient()
  private var connectJob: Job? = null
  private var activePcBaseUrl: String? = null

  private lateinit var webView: WebView
  private lateinit var bridgeBanner: LinearLayout
  private lateinit var bannerText: TextView
  private lateinit var hideBannerBtn: Button
  private var filePathCallback: ValueCallback<Array<Uri>>? = null

  private val fileChooserLauncher =
    registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val callback = filePathCallback
      filePathCallback = null
      if (callback == null) return@registerForActivityResult

      val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
      callback.onReceiveValue(uris)
    }

  @SuppressLint("SetJavaScriptEnabled")
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    val darkColor = Color.parseColor(BG_DARK_HEX)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(darkColor),
      navigationBarStyle = SystemBarStyle.dark(darkColor)
    )

    val root = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setBackgroundColor(darkColor)
      layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
      )
    }

    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
      val bars = insets.getInsets(
        WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
      )
      val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
      view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
      insets
    }

    bridgeBanner = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setBackgroundColor(Color.parseColor(BAR_DARK_HEX))
      setPadding(24, 12, 16, 12)
      visibility = View.VISIBLE
    }

    bannerText = TextView(this).apply {
      text = "Probing Devinehelp PC bridge..."
      setTextColor(Color.parseColor(TEXT_MUTED_HEX))
      textSize = 12f
      layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }

    val reconnectBtn = Button(this).apply {
      text = "Retry"
      textSize = 11f
      isAllCaps = false
      minWidth = 0
      minimumWidth = 0
      setPadding(18, 8, 18, 8)
      setOnClickListener { connectBestEndpoint() }
    }

    val pcSettingsBtn = Button(this).apply {
      text = "PC & Token"
      textSize = 11f
      isAllCaps = false
      minWidth = 0
      minimumWidth = 0
      setPadding(18, 8, 18, 8)
      setOnClickListener { promptPcConnectionSettings() }
    }

    hideBannerBtn = Button(this).apply {
      text = "Hide"
      textSize = 11f
      isAllCaps = false
      minWidth = 0
      minimumWidth = 0
      setPadding(16, 8, 16, 8)
      visibility = View.GONE
      setOnClickListener { bridgeBanner.visibility = View.GONE }
    }

    bridgeBanner.addView(bannerText)
    bridgeBanner.addView(reconnectBtn)
    bridgeBanner.addView(pcSettingsBtn)
    bridgeBanner.addView(hideBannerBtn)
    root.addView(bridgeBanner)

    webView = WebView(this).apply {
      setBackgroundColor(darkColor)
      layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        0,
        1f
      )
      settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        javaScriptCanOpenWindowsAutomatically = false
        setSupportMultipleWindows(false)
        setGeolocationEnabled(false)
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        safeBrowsingEnabled = true
        cacheMode = WebSettings.LOAD_DEFAULT
        useWideViewPort = true
        loadWithOverviewMode = true
      }

      addJavascriptInterface(DevinehelpSecurityBridge(), "DevinehelpNative")

      webChromeClient = object : WebChromeClient() {
        override fun onShowFileChooser(
          webView: WebView?,
          filePathCallback: ValueCallback<Array<Uri>>?,
          fileChooserParams: FileChooserParams?
        ): Boolean {
          this@MainActivity.filePathCallback?.onReceiveValue(null)
          this@MainActivity.filePathCallback = filePathCallback
          val intent = try {
            fileChooserParams?.createIntent() ?: fallbackFilePickerIntent()
          } catch (_: Exception) {
            fallbackFilePickerIntent()
          }
          return try {
            fileChooserLauncher.launch(intent)
            true
          } catch (_: ActivityNotFoundException) {
            this@MainActivity.filePathCallback?.onReceiveValue(null)
            this@MainActivity.filePathCallback = null
            Toast.makeText(
              this@MainActivity,
              "No file chooser app available on this device.",
              Toast.LENGTH_SHORT
            ).show()
            false
          }
        }
      }

      webViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(
          view: WebView?,
          request: WebResourceRequest?
        ): WebResourceResponse? {
          val uri = request?.url ?: return null
          if (!uri.scheme.equals("https", ignoreCase = true) ||
            !uri.host.equals(EndpointPolicy.OFFLINE_HOST, ignoreCase = true)
          ) {
            return null
          }
          return serveBundledAsset(uri.path ?: "/")
        }

        override fun shouldOverrideUrlLoading(
          view: WebView?,
          request: WebResourceRequest?
        ): Boolean {
          val uri = request?.url ?: return true
          return when (EndpointPolicy.classifyWebViewNavigation(uri.toString(), activePcBaseUrl)) {
            EndpointPolicy.NavigationAction.ALLOW_IN_WEBVIEW -> false
            EndpointPolicy.NavigationAction.OPEN_EXTERNAL_BROWSER -> {
              try {
                startActivity(Intent(Intent.ACTION_VIEW, uri))
              } catch (_: ActivityNotFoundException) {
                Toast.makeText(
                  this@MainActivity,
                  "No browser app available to open link.",
                  Toast.LENGTH_SHORT
                ).show()
              }
              true
            }
            EndpointPolicy.NavigationAction.BLOCK -> true
          }
        }

        override fun onReceivedError(
          view: WebView?,
          request: WebResourceRequest?,
          error: WebResourceError?
        ) {
          super.onReceivedError(view, request, error)
          if (request?.isForMainFrame == true) {
            val desc = error?.description?.toString()?.ifBlank { "Connection lost" } ?: "Connection lost"
            showBanner(
              message = "PC connection failed ($desc) · Tap Retry or PC & Token",
              colorHex = TEXT_WARN_HEX,
              allowHide = false
            )
          }
        }

        override fun onReceivedHttpError(
          view: WebView?,
          request: WebResourceRequest?,
          errorResponse: WebResourceResponse?
        ) {
          super.onReceivedHttpError(view, request, errorResponse)
          val statusCode = errorResponse?.statusCode ?: return
          val reqOrigin = EndpointPolicy.extractOrigin(request?.url?.toString())
          val pcOrigin = EndpointPolicy.extractOrigin(activePcBaseUrl)
          if (statusCode == 401 && reqOrigin != null && reqOrigin == pcOrigin) {
            showBanner(
              message = "LAN token required or invalid (HTTP 401) · Tap PC & Token",
              colorHex = TEXT_WARN_HEX,
              allowHide = false
            )
          }
        }

        override fun onPageFinished(view: WebView?, url: String?) {
          super.onPageFinished(view, url)
          val pageOrigin = EndpointPolicy.extractOrigin(url)
          val pcOrigin = EndpointPolicy.extractOrigin(activePcBaseUrl)
          if (pageOrigin != null && pageOrigin == pcOrigin && loadSavedLanToken().isEmpty()) {
            // Ensure clearing the LAN token in Android settings also revokes stale localStorage tokens.
            view?.evaluateJavascript(
              "try{localStorage.removeItem('devinehelp_lan_token_v1');}catch(e){}",
              null
            )
          }
        }
      }
    }

    root.addView(webView)
    setContentView(root)

    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        if (webView.canGoBack()) {
          webView.goBack()
        } else {
          finish()
        }
      }
    })

    connectBestEndpoint()
  }

  private fun fallbackFilePickerIntent(): Intent =
    Intent(Intent.ACTION_GET_CONTENT).apply {
      addCategory(Intent.CATEGORY_OPENABLE)
      type = "*/*"
    }

  private fun loadSavedPcUrl(): String {
    val raw = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .getString(KEY_CUSTOM_URL, EndpointPolicy.DEFAULT_LAN_URL)
    return EndpointPolicy.validatePcServerUrl(raw).getOrDefault(EndpointPolicy.DEFAULT_LAN_URL)
  }

  private fun loadSavedLanToken(): String {
    val raw = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .getString(KEY_LAN_TOKEN, "")
    return EndpointPolicy.sanitizeLanToken(raw)
  }

  private fun showBanner(message: String, colorHex: String, allowHide: Boolean) {
    bannerText.text = message
    bannerText.setTextColor(Color.parseColor(colorHex))
    hideBannerBtn.visibility = if (allowHide) View.VISIBLE else View.GONE
    bridgeBanner.visibility = View.VISIBLE
  }

  private fun connectBestEndpoint() {
    connectJob?.cancel()
    connectJob = uiScope.launch {
      showBanner(
        message = "Probing USB & LAN Devinehelp PC bridge...",
        colorHex = TEXT_MUTED_HEX,
        allowHide = false
      )

      val usbHealth = withContext(Dispatchers.IO) {
        bridgeClient.probeHealth(EndpointPolicy.USB_LOCAL_URL)
      }
      if (usbHealth.reachable) {
        activePcBaseUrl = EndpointPolicy.USB_LOCAL_URL
        showBanner(
          message = "USB bridge connected · localhost:3000",
          colorHex = TEXT_OK_HEX,
          allowHide = true
        )
        webView.loadUrl(EndpointPolicy.USB_LOCAL_URL)
        return@launch
      }

      val customUrl = loadSavedPcUrl()
      val lanToken = loadSavedLanToken()
      val lanHealth = withContext(Dispatchers.IO) {
        bridgeClient.probeHealth(customUrl)
      }
      if (lanHealth.reachable) {
        activePcBaseUrl = customUrl
        val launchUrl = EndpointPolicy.buildWebViewLaunchUrl(customUrl, lanToken)
        val extraHeaders = if (lanToken.isNotEmpty()) {
          mapOf(PcBridgeClient.HEADER_LAN_TOKEN to lanToken)
        } else {
          emptyMap()
        }

        if (lanHealth.lanTokenRequired) {
          val authCheck = withContext(Dispatchers.IO) {
            bridgeClient.verifyLanAuth(customUrl, lanToken)
          }
          if (!authCheck.authorized) {
            val detail = if (lanToken.isEmpty()) {
              "PC requires LAN Token · Tap PC & Token to authenticate"
            } else {
              "LAN Token rejected (HTTP ${authCheck.statusCode}) · Tap PC & Token"
            }
            showBanner(message = detail, colorHex = TEXT_WARN_HEX, allowHide = false)
            webView.loadUrl(launchUrl, extraHeaders)
            return@launch
          }
          showBanner(
            message = "LAN connected (token verified) · $customUrl",
            colorHex = TEXT_OK_HEX,
            allowHide = true
          )
        } else {
          showBanner(
            message = "LAN connected · $customUrl",
            colorHex = TEXT_OK_HEX,
            allowHide = true
          )
        }

        webView.loadUrl(launchUrl, extraHeaders)
        return@launch
      }

      activePcBaseUrl = null
      showBanner(
        message = "Offline bundled mode · Tap Retry or PC & Token",
        colorHex = TEXT_MUTED_HEX,
        allowHide = false
      )
      webView.loadUrl(EndpointPolicy.OFFLINE_URL)
    }
  }

  private fun serveBundledAsset(rawPath: String): WebResourceResponse {
    return when (val target = EndpointPolicy.resolveOfflineAssetPath(rawPath)) {
      EndpointPolicy.OfflineAssetTarget.ApiOffline -> {
        val body = """{"error":"Offline bundled mode: PC Devinehelp server is not connected."}"""
        WebResourceResponse(
          "application/json",
          "utf-8",
          503,
          "Service Unavailable",
          mapOf("Cache-Control" to "no-store"),
          ByteArrayInputStream(body.toByteArray(StandardCharsets.UTF_8))
        )
      }

      EndpointPolicy.OfflineAssetTarget.Forbidden -> {
        WebResourceResponse(
          "text/plain",
          "utf-8",
          400,
          "Bad Request",
          mapOf("Cache-Control" to "no-store"),
          ByteArrayInputStream("Invalid asset path".toByteArray(StandardCharsets.UTF_8))
        )
      }

      is EndpointPolicy.OfflineAssetTarget.Asset -> {
        val assetPath = "www/${target.cleanPath}"
        try {
          val stream = assets.open(assetPath)
          WebResourceResponse(EndpointPolicy.guessMimeType(target.cleanPath), "utf-8", stream)
        } catch (_: Exception) {
          if (!target.allowSpaFallback) {
            return WebResourceResponse(
              "text/plain",
              "utf-8",
              404,
              "Not Found",
              mapOf("Cache-Control" to "no-store"),
              ByteArrayInputStream("Asset not found".toByteArray(StandardCharsets.UTF_8))
            )
          }
          try {
            val fallback = assets.open("www/index.html")
            WebResourceResponse("text/html", "utf-8", fallback)
          } catch (_: Exception) {
            WebResourceResponse(
              "text/plain",
              "utf-8",
              500,
              "Internal Server Error",
              mapOf("Cache-Control" to "no-store"),
              ByteArrayInputStream("Devinehelp assets missing".toByteArray(StandardCharsets.UTF_8))
            )
          }
        }
      }
    }
  }

  private fun promptPcConnectionSettings() {
    val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val currentUrl = loadSavedPcUrl()
    val currentToken = loadSavedLanToken()

    val container = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(48, 24, 48, 8)
    }

    val urlLabel = TextView(this).apply {
      text = "PC Server URL (LAN IP or HTTPS host)"
      textSize = 12f
    }
    val urlInput = EditText(this).apply {
      setText(currentUrl)
      hint = EndpointPolicy.DEFAULT_LAN_URL
      inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
      isSingleLine = true
    }

    val tokenLabel = TextView(this).apply {
      text = "Optional LAN Token (X-Devinehelp-Token · leave blank to clear)"
      textSize = 12f
      setPadding(0, 24, 0, 0)
    }
    val tokenInput = EditText(this).apply {
      setText(currentToken)
      hint = "Matches DEVINEHELP_LAN_TOKEN on PC"
      inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
      isSingleLine = true
    }

    container.addView(urlLabel)
    container.addView(urlInput)
    container.addView(tokenLabel)
    container.addView(tokenInput)

    AlertDialog.Builder(this)
      .setTitle("Devinehelp PC Bridge & LAN Token")
      .setView(container)
      .setPositiveButton("Save & Connect") { _, _ ->
        val urlResult = EndpointPolicy.validatePcServerUrl(urlInput.text.toString())
        val validatedUrl = urlResult.getOrElse { err ->
          Toast.makeText(this, err.message ?: "Invalid PC URL.", Toast.LENGTH_LONG).show()
          return@setPositiveButton
        }
        val cleanedToken = EndpointPolicy.sanitizeLanToken(tokenInput.text.toString())
        prefs.edit()
          .putString(KEY_CUSTOM_URL, validatedUrl)
          .apply {
            if (cleanedToken.isEmpty()) remove(KEY_LAN_TOKEN) else putString(KEY_LAN_TOKEN, cleanedToken)
          }
          .apply()

        if (cleanedToken.isEmpty()) {
          webView.evaluateJavascript(
            "try{localStorage.removeItem('devinehelp_lan_token_v1');}catch(e){}",
            null
          )
        }
        connectBestEndpoint()
      }
      .setNeutralButton("Test & Sync Playbook") { _, _ ->
        val urlResult = EndpointPolicy.validatePcServerUrl(urlInput.text.toString())
        val validatedUrl = urlResult.getOrElse { err ->
          Toast.makeText(this, err.message ?: "Invalid PC URL.", Toast.LENGTH_LONG).show()
          return@setNeutralButton
        }
        val cleanedToken = EndpointPolicy.sanitizeLanToken(tokenInput.text.toString())
        runNativePlaybookSyncCheck(validatedUrl, cleanedToken)
      }
      .setNegativeButton("Cancel", null)
      .show()
  }

  /**
   * Tests PC reachability + `X-Devinehelp-Token` authentication and performs a single-endpoint
   * `PUT /api/library-sync` (`syncPlaybook = true`) round-trip to keep `.agents/AGENTS.md` in sync.
   */
  private fun runNativePlaybookSyncCheck(validatedUrl: String, lanToken: String) {
    uiScope.launch {
      showBanner(
        message = "Testing PC auth & syncing .agents/AGENTS.md...",
        colorHex = TEXT_MUTED_HEX,
        allowHide = false
      )
      val summary = withContext(Dispatchers.IO) {
        val health = bridgeClient.probeHealth(validatedUrl)
        if (!health.reachable) {
          return@withContext Pair(false, health.errorMessage ?: "PC unreachable at $validatedUrl")
        }
        val pull = bridgeClient.pullLibrary(validatedUrl, lanToken)
        val pulled = pull.getOrElse { err ->
          return@withContext Pair(false, err.message ?: "Sync auth failed.")
        }
        if (!pulled.exists || pulled.bundleJson.isNullOrBlank()) {
          return@withContext Pair(
            true,
            "PC auth OK (no workspace triage-library.json yet)"
          )
        }
        val push = bridgeClient.pushLibrary(
          baseUrl = validatedUrl,
          bundleJson = pulled.bundleJson,
          lanToken = lanToken,
          syncPlaybook = true
        )
        push.fold(
          onSuccess = { res ->
            val pbText = if (res.playbookSynced) " + .agents/AGENTS.md synced" else ""
            Pair(true, "Synced ${res.ruleCount} rules$pbText")
          },
          onFailure = { err ->
            Pair(false, err.message ?: "Playbook sync failed.")
          }
        )
      }

      showBanner(
        message = summary.second,
        colorHex = if (summary.first) TEXT_OK_HEX else TEXT_WARN_HEX,
        allowHide = summary.first
      )
      Toast.makeText(this@MainActivity, summary.second, Toast.LENGTH_LONG).show()
    }
  }

  override fun onDestroy() {
    connectJob?.cancel()
    uiScope.cancel()
    filePathCallback?.onReceiveValue(null)
    filePathCallback = null
    (webView.parent as? ViewGroup)?.removeView(webView)
    webView.stopLoading()
    webView.webChromeClient = null
    webView.destroy()
    super.onDestroy()
  }
}
