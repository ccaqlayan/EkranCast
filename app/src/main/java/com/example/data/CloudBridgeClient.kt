package com.example.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.example.BuildConfig
import com.example.model.BroadcastStatus
import com.example.server.LanSignalingServer
import com.example.server.ViewerSession
import com.example.server.WebViewerHtml
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject

enum class CloudBridgeConnectionStatus {
  IDLE,
  CONNECTED,
  UNREACHABLE,
}

data class CloudBridgeUiState(
  val tabletName: String = CloudBridgeClient.defaultDeviceTabletName(),
  val rememberBoardsEnabled: Boolean = true,
  val connectionStatus: CloudBridgeConnectionStatus = CloudBridgeConnectionStatus.IDLE,
  val unreachableReasonLabel: String? = null,
)

sealed interface BoardPairingResult {
  data class Success(
    val farkliAg: Boolean,
    val sonrakiSn: Int,
  ) : BoardPairingResult

  data class InvalidQrCode(val message: String) : BoardPairingResult
  data class NoWifi(val message: String) : BoardPairingResult
  data class ServerError(val hata: String?, val message: String) : BoardPairingResult
  data class Unreachable(
    val error: ClassifiedNetworkError,
    val message: String,
    val technicalDetail: String,
  ) : BoardPairingResult
}

internal data class HttpPostOutcome(
  val statusCode: Int,
  val body: JSONObject,
  val retryAfterSeconds: Int?,
)

class CloudBridgeClient(
  context: Context,
) {
  private val appContext = context.applicationContext
  private val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val secureRandom = SecureRandom()
  private val secretLock = Any()
  private val bridgeLock = Any()

  // Uses platform default TrustManager & SSLSocketFactory so network_security_config.xml applies automatically
  private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
    .pingInterval(20, TimeUnit.SECONDS)
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(0, TimeUnit.MILLISECONDS)
    .retryOnConnectionFailure(true)
    .addInterceptor { chain ->
      val req = chain.request().newBuilder()
        .header("User-Agent", userAgentString())
        .build()
      chain.proceed(req)
    }
    .build()

  private val _uiState = MutableStateFlow(
    CloudBridgeUiState(
      tabletName = loadSavedTabletName(),
      rememberBoardsEnabled = prefs.getBoolean(KEY_REMEMBER_BOARDS, true),
      connectionStatus = CloudBridgeConnectionStatus.IDLE,
      unreachableReasonLabel = null,
    )
  )
  val uiState: StateFlow<CloudBridgeUiState> = _uiState.asStateFlow()

  private val wakeChannel = Channel<Unit>(Channel.CONFLATED)
  private val bridgeWakeChannel = Channel<Unit>(Channel.CONFLATED)

  @Volatile
  private var nextDelaySeconds: Int = DEFAULT_ANNOUNCE_INTERVAL_SEC

  @Volatile
  private var skipImmediateAnnounceUntilMs: Long = 0L

  @Volatile
  var isBridgeReady: Boolean = false
    private set

  @Volatile
  private var activeBridgeWs: WebSocket? = null

  /** Tahta kopru istediyse bu ana kadar kopru acik tutulur (sunucu her duyuruda yeniler). */
  @Volatile
  private var bridgeRequestedUntilMs: Long = 0L

  @Volatile
  private var isDuyurOk: Boolean = false

  @Volatile
  private var hasDuyurFailed: Boolean = false

  @Volatile
  private var hasBridgeFailed: Boolean = false

  @Volatile
  private var lastDuyurError: ClassifiedNetworkError? = null

  @Volatile
  private var lastBridgeError: ClassifiedNetworkError? = null

  init {
    // Ensure the 64-char hex secret is created once on first launch
    getOrCreateGizli()
    ForgetQueue.load(appContext)
    BoardDirectory.load(appContext)
    ForgetQueue.onChanged = { flushForgetRequests() }
    com.example.server.DesktopDiscovery.init(appContext)
    com.example.server.DesktopPairing.identityProvider = {
      com.example.server.DesktopPairing.Identity(getOrCreateGizli(), effectiveTabletName())
    }
    com.example.server.DesktopPairing.previousSecretsProvider = { previousSecrets() }
    startLifecycleAndAnnouncementMonitor()
    startBridgeWebSocketMonitor()
  }

  internal fun sharedOkHttpClient(): OkHttpClient = okHttpClient

  /**
   * Returns the persistent 64-character lowercase hexadecimal secret (`gizli`).
   * Never exposed to UI or logs.
   */
  fun getOrCreateGizli(): String {
    synchronized(secretLock) {
      val existing = prefs.getString(KEY_GIZLI, null)
      if (existing != null && isValidGizliHex(existing)) {
        return existing
      }
      val fresh = generateGizliHex(secureRandom)
      prefs.edit().putString(KEY_GIZLI, fresh).apply()
      return fresh
    }
  }

  /**
   * Yerel sunucuya onaysiz girmeyi saglayan anahtar. Site tahtaya ayni degeri `anahtar` olarak verir
   * (caqlayan-web server/baglan/baglanManager.ts `turet`), tahta da yonlendirirken adrese `#a=` ile ekler.
   */
  fun lanAccessKey(): String = deriveLanAccessKey(getOrCreateGizli())

  /**
   * Sifirlamadan once kullanilan gizliler (en cok 5, en yeni once). Tahtadaki kablosuz program eski kaydi
   * sorunca tablet bunlarla imzali "eski" yaniti verir, program da kaydi siler.
   */
  fun previousSecrets(): List<String> {
    val raw = prefs.getString(KEY_PREVIOUS_GIZLI, null) ?: return emptyList()
    return raw.split(',').filter { isValidGizliHex(it) }
  }

  private fun rememberPreviousSecret(gizli: String) {
    if (!isValidGizliHex(gizli)) return
    val list = (listOf(gizli) + previousSecrets()).distinct().take(5)
    prefs.edit().putString(KEY_PREVIOUS_GIZLI, list.joinToString(",")).apply()
  }

  /** Sitenin ve kablosuz tahta programinin bu tableti tanidigi kimlik (site `turet` ile ayni). */
  fun tabletKimlik(): String = deriveKimlik(getOrCreateGizli())

  /**
   * Tahtalardaki kayit silme isteklerini siteye gonderir (POST /api/baglan/unut). Istek, tahtanin listesinde kayit
   * artik gorunmeyene kadar her duyuruda yeniden gider; site ayni istegi tekrar saymaz.
   */
  fun flushForgetRequests() {
    scope.launch {
      runCatching { sendForgetRequestsBlocking() }
    }
  }

  @Volatile
  private var lastForgetSendMs = 0L

  private fun sendForgetRequestsBlocking() {
    val pending = ForgetQueue.active()
    if (pending.isEmpty()) return
    lastForgetSendMs = System.currentTimeMillis()
    for (body in buildForgetBodies(pending, getOrCreateGizli())) {
      val outcome = postJson("unut", body)
      AppLog.i("kopru", "tahta kayit silme istegi gonderildi · HTTP ${outcome.statusCode}")
      if (outcome.statusCode == 429) break
    }
  }

  /** Duyuru sonrasi yeniden gonderim seyrek yapilir; yeni Sil istegi (onChanged) hemen gider. */
  private fun maybeResendForgetRequests() {
    if (ForgetQueue.items.value.isEmpty()) return
    if (System.currentTimeMillis() - lastForgetSendMs < FORGET_RESEND_MS) return
    runCatching { sendForgetRequestsBlocking() }
  }

  private fun loadSavedTabletName(): String {
    val saved = prefs.getString(KEY_TABLET_NAME, null)?.trim().orEmpty()
    return if (saved.isNotEmpty()) saved.take(MAX_TABLET_NAME_LENGTH) else defaultDeviceTabletName()
  }

  fun effectiveTabletName(): String {
    val current = _uiState.value.tabletName.trim()
    return if (current.isNotEmpty()) current.take(MAX_TABLET_NAME_LENGTH) else defaultDeviceTabletName()
  }

  fun updateTabletName(newName: String) {
    val sanitized = newName.take(MAX_TABLET_NAME_LENGTH)
    val persisted = sanitized.trim().ifEmpty { defaultDeviceTabletName() }
    prefs.edit().putString(KEY_TABLET_NAME, persisted).apply()
    _uiState.update { it.copy(tabletName = sanitized) }
    wakeChannel.trySend(Unit)
  }

  fun setRememberBoardsEnabled(enabled: Boolean) {
    val previous = _uiState.value.rememberBoardsEnabled
    if (previous == enabled) return
    prefs.edit().putBoolean(KEY_REMEMBER_BOARDS, enabled).apply()
    _uiState.update {
      it.copy(
        rememberBoardsEnabled = enabled,
      )
    }
    if (!enabled) {
      isDuyurOk = false
      hasDuyurFailed = false
      lastDuyurError = null
      val currentSecret = getOrCreateGizli()
      scope.launch {
        sendAyrilFireAndForget(currentSecret)
      }
    }
    updateEffectiveConnectionStatus()
    wakeChannel.trySend(Unit)
  }

  /**
   * Sends `POST /ayril` with the old `gizli`, then generates and stores a new 64-hex `gizli`.
   * Also reconnects the outbound bridge WebSocket with the fresh secret.
   */
  fun resetRememberedBoards(onComplete: (() -> Unit)? = null) {
    scope.launch {
      val oldSecret = getOrCreateGizli()
      rememberPreviousSecret(oldSecret)
      runCatching { sendAyrilBlocking(oldSecret) }
      // Tahtalardaki eski kayit, silme dugmesi olmadigi icin kendiliginden gitmez: eski gizliyle silme istegi birakilir.
      val oldShort = deriveKimlik(oldSecret).take(12)
      for (board in BoardDirectory.known.value.values) {
        if (board.tablets.any { it.shortId == oldShort } || (board.tablets.isEmpty() && board.lastRoute == BoardRoute.SITE)) {
          ForgetQueue.add(board.id, oldShort, gizli = oldSecret)
        }
      }
      synchronized(secretLock) {
        val newSecret = generateGizliHex(secureRandom)
        prefs.edit().putString(KEY_GIZLI, newSecret).apply()
      }
      skipImmediateAnnounceUntilMs = 0L
      isDuyurOk = false
      hasDuyurFailed = false
      lastDuyurError = null
      disconnectBridgeWebSocket(code = 1000, reason = "Gizli sıfırlandı")
      runCatching { sendForgetRequestsBlocking() }
      bridgeWakeChannel.trySend(Unit)
      wakeChannel.trySend(Unit)
      updateEffectiveConnectionStatus()
      if (onComplete != null) {
        withContext(Dispatchers.Main) {
          onComplete()
        }
      }
    }
  }

  /**
   * Ensures LAN server & IP/Port are valid and builds the browser fallback URI:
   * `https://caqlayan.com.tr/baglan?k=<KOD>#e=<VERI>`
   */
  suspend fun buildFallbackLaunchUrlForCurrentTablet(rawInput: String): Result<String> = withContext(Dispatchers.IO) {
    val boundPort = runCatching {
      BroadcastSessionHub.lanServer.ensureStarted(
        preferredPort = BroadcastSessionHub.broadcastState.value.port
      )
    }.getOrElse {
      BroadcastSessionHub.broadcastState.value.port
    }

    val state = BroadcastSessionHub.broadcastState.value
    val ip = state.localIp?.trim()
    val port = if (boundPort in 1024..65535) boundPort else state.port

    if (ip.isNullOrEmpty() || !isValidLanIpv4(ip) || port !in 1024..65535) {
      return@withContext Result.failure(
        IllegalStateException("Tablet bir Wi-Fi ağına bağlı değil.")
      )
    }

    val url = buildBrowserFallbackUrl(
      rawInput = rawInput,
      gizli = getOrCreateGizli(),
      tabletName = effectiveTabletName(),
      ip = ip,
      port = port,
    )
    Result.success(url)
  }

  /**
   * Pairs the tablet with the smartboard using either a scanned QR code or a 6-digit code (`POST /eslestir`).
   */
  suspend fun pairWithBoard(rawInput: String): BoardPairingResult = withContext(Dispatchers.IO) {
    val trimmed = rawInput.trim()
    if (!isValidPairingInput(trimmed)) {
      return@withContext BoardPairingResult.InvalidQrCode(
        "Bu karekod EkranCast bağlantı kodu değil."
      )
    }

    // Ensure local HTTP/WS server is running before reporting our IP and bound port
    val boundPort = runCatching {
      BroadcastSessionHub.lanServer.ensureStarted(
        preferredPort = BroadcastSessionHub.broadcastState.value.port
      )
    }.getOrElse {
      BroadcastSessionHub.broadcastState.value.port
    }

    val state = BroadcastSessionHub.broadcastState.value
    val ip = state.localIp?.trim()
    val port = if (boundPort in 1024..65535) boundPort else state.port

    if (ip.isNullOrEmpty() || !isValidLanIpv4(ip) || port !in 1024..65535) {
      return@withContext BoardPairingResult.NoWifi(
        "Tablet bir Wi-Fi ağına bağlı değil."
      )
    }

    val secret = getOrCreateGizli()
    val normalizedCode = normalizeCodePayload(trimmed)
    val payload = buildEslestirPayload(
      kod = normalizedCode,
      gizli = secret,
      ad = effectiveTabletName(),
      ip = ip,
      port = port,
      usb = BroadcastSessionHub.isUsbHostAttached.value,
    )

    val outcome = try {
      postJson("eslestir", payload)
    } catch (t: Throwable) {
      val classified = CloudBridgeErrorClassifier.classify(t, secret)
      hasDuyurFailed = true
      lastDuyurError = classified
      updateEffectiveConnectionStatus()
      return@withContext BoardPairingResult.Unreachable(
        error = classified,
        message = classified.type.userMessage,
        technicalDetail = classified.technicalDetail,
      )
    }

    val status = outcome.statusCode
    val json = outcome.body

    if (status in 200..299 && json.optBoolean("tamam", false)) {
      val farkliAg = json.optBoolean("farkliAg", false)
      val sonrakiSn = json.optInt("sonrakiSn", DEFAULT_ANNOUNCE_INTERVAL_SEC).coerceIn(5, 180)
      nextDelaySeconds = sonrakiSn
      skipImmediateAnnounceUntilMs = System.currentTimeMillis() + (sonrakiSn * 1000L)
      noteBridgeRequest(json)
      isDuyurOk = true
      hasDuyurFailed = false
      lastDuyurError = null
      updateEffectiveConnectionStatus()
      wakeChannel.trySend(Unit)
      bridgeWakeChannel.trySend(Unit)
      return@withContext BoardPairingResult.Success(
        farkliAg = farkliAg,
        sonrakiSn = sonrakiSn,
      )
    }

    val hata = json.optString("hata").takeIf { it.isNotEmpty() }
    val sunucuMesaj = json.optString("mesaj").trim()

    if (status == 429) {
      val retrySec = (outcome.retryAfterSeconds ?: DEFAULT_ANNOUNCE_INTERVAL_SEC).coerceIn(5, 300)
      nextDelaySeconds = retrySec
    }

    val displayMessage = when {
      status == 422 || hata == "adres_gecersiz" -> "Tablet Wi-Fi ağına bağlı değil."
      sunucuMesaj.isNotEmpty() -> sunucuMesaj
      status == 404 || hata == "kod_bulunamadi" -> "Kod bulunamadı ya da süresi doldu. Tahtadaki güncel kodu okutun."
      status == 429 || hata == "cok_fazla_istek" -> "Çok sık istek gönderildi. Lütfen birkaç saniye bekleyip tekrar deneyin."
      status == 503 || hata == "sunucu_dolu" -> "Sunucu şu anda yoğun. Lütfen biraz sonra yeniden deneyin."
      else -> "Bağlantı isteği tamamlanamadı (HTTP $status)."
    }

    return@withContext BoardPairingResult.ServerError(
      hata = hata,
      message = displayMessage,
    )
  }

  /**
   * Site, bir tahta "Site uzerinden ac" dediginde duyuru/eslesme yanitinda `kopru: true` doner.
   * Kopru yalnizca o zaman acilir; acik kalan bir WebSocket Cloud Run'da surekli faturalandigi icin
   * tablet kopruyu kendiliginden acik tutmaz.
   */
  private fun noteBridgeRequest(json: JSONObject) {
    if (json.optBoolean("kopru", false)) {
      bridgeRequestedUntilMs = System.currentTimeMillis() + BRIDGE_REQUEST_TTL_MS
      bridgeWakeChannel.trySend(Unit)
    }
  }

  private fun isBridgeRequested(): Boolean = System.currentTimeMillis() < bridgeRequestedUntilMs

  private fun updateEffectiveConnectionStatus() {
    val remember = _uiState.value.rememberBoardsEnabled
    val reasonLabel: String?
    // Kopru yalnizca istenince acildigi icin "bagli" durumu duyurunun basarisina bakar.
    val bridgeProblem = hasBridgeFailed && (isBridgeRequested() || activeBridgeWs != null)
    val newStatus = if (remember) {
      if (isDuyurOk && !bridgeProblem) {
        reasonLabel = null
        CloudBridgeConnectionStatus.CONNECTED
      } else if (hasDuyurFailed || bridgeProblem) {
        reasonLabel = (lastDuyurError ?: lastBridgeError)?.type?.shortLabel
        CloudBridgeConnectionStatus.UNREACHABLE
      } else {
        reasonLabel = null
        CloudBridgeConnectionStatus.IDLE
      }
    } else {
      if (isBridgeReady) {
        reasonLabel = null
        CloudBridgeConnectionStatus.CONNECTED
      } else if (hasBridgeFailed) {
        reasonLabel = lastBridgeError?.type?.shortLabel
        CloudBridgeConnectionStatus.UNREACHABLE
      } else {
        reasonLabel = null
        CloudBridgeConnectionStatus.IDLE
      }
    }
    _uiState.update {
      it.copy(
        connectionStatus = newStatus,
        unreachableReasonLabel = reasonLabel,
      )
    }
  }

  // --- STAGE 2: OUTBOUND BRIDGE WEBSOCKET ENGINE ---

  private fun startBridgeWebSocketMonitor() {
    scope.launch {
      val backoffDelays = intArrayOf(1, 2, 5, 10, 30)
      var backoffIndex = 0
      var lastTargetIp: String? = null
      var lastTargetPort: Int = 0
      var lastBridgeUseMs = 0L

      while (true) {
        val bState = BroadcastSessionHub.broadcastState.value
        val inForeground = BroadcastSessionHub.isAppInForeground.value
        val isBroadcastActive = bState.status == BroadcastStatus.LIVE ||
          bState.status == BroadcastStatus.STARTING ||
          bState.status == BroadcastStatus.PAUSED
        val isServerUp = BroadcastSessionHub.lanServer.isRunning
        val ip = bState.localIp?.trim()
        val port = bState.port
        val now = System.currentTimeMillis()
        val remoteViewers = BroadcastSessionHub.lanServer.remoteViewerCount()
        if (remoteViewers > 0 || now < bridgeRequestedUntilMs) lastBridgeUseMs = now

        val shouldConnect = isServerUp &&
          isValidLanIpv4(ip) &&
          port in 1024..65535 &&
          (inForeground || isBroadcastActive) &&
          shouldKeepBridge(now, bridgeRequestedUntilMs, remoteViewers, lastBridgeUseMs)

        if (!shouldConnect) {
          if (activeBridgeWs != null) {
            disconnectBridgeWebSocket(code = 1000, reason = "Kullanilmiyor")
            hasBridgeFailed = false
            lastBridgeError = null
            updateEffectiveConnectionStatus()
          }
          backoffIndex = 0
          lastTargetIp = null
          lastTargetPort = 0
          withTimeoutOrNull(BRIDGE_RECHECK_MS) { bridgeWakeChannel.receive() }
          continue
        }

        // If local IP or port changed while connected, reconnect immediately
        if (activeBridgeWs != null && (ip != lastTargetIp || port != lastTargetPort)) {
          disconnectBridgeWebSocket(code = 1000, reason = "Ağ değişti")
          backoffIndex = 0
        }

        lastTargetIp = ip
        lastTargetPort = port

        if (activeBridgeWs != null) {
          withTimeoutOrNull(BRIDGE_RECHECK_MS) { bridgeWakeChannel.receive() }
          continue
        }

        connectBridgeWebSocket(
          onReady = {
            backoffIndex = 0
            hasBridgeFailed = false
            lastBridgeError = null
            updateEffectiveConnectionStatus()
          },
          onClosedOrFailed = { closeCode, failureError ->
            val delaySec = when (closeCode) {
              4400, 4409, 4429 -> 30
              else -> {
                val s = backoffDelays[backoffIndex.coerceIn(0, backoffDelays.lastIndex)]
                if (backoffIndex < backoffDelays.lastIndex) backoffIndex++
                s
              }
            }
            hasBridgeFailed = true
            if (failureError != null) {
              lastBridgeError = failureError
            }
            updateEffectiveConnectionStatus()
            scope.launch {
              delay(delaySec * 1000L)
              bridgeWakeChannel.trySend(Unit)
            }
          }
        )

        withTimeoutOrNull(BRIDGE_RECHECK_MS) { bridgeWakeChannel.receive() }
      }
    }
  }

  private fun connectBridgeWebSocket(
    onReady: () -> Unit,
    onClosedOrFailed: (closeCode: Int?, failureError: ClassifiedNetworkError?) -> Unit,
  ) {
    synchronized(bridgeLock) {
      if (activeBridgeWs != null) return
      val request = Request.Builder()
        .url(BRIDGE_WS_URL)
        .header("User-Agent", userAgentString())
        .build()

      val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
          synchronized(bridgeLock) {
            if (activeBridgeWs !== webSocket) {
              webSocket.close(1000, "Stale")
              return
            }
          }
          // Initial greeting (merhaba) sending gizli, version, and WebViewer HTML string
          val greeting = buildBridgeMerhabaPayload(getOrCreateGizli(), WebViewerHtml.buildHtml())
          webSocket.send(greeting)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
          synchronized(bridgeLock) {
            if (activeBridgeWs !== webSocket) return
          }
          handleBridgeServerMessage(text, onReady)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
          webSocket.close(code, reason)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
          handleBridgeDisconnected(webSocket, code, null, onClosedOrFailed)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
          val code = response?.code
          val classified = CloudBridgeErrorClassifier.classify(t, getOrCreateGizli())
          handleBridgeDisconnected(webSocket, code, classified, onClosedOrFailed)
        }
      }

      val ws = okHttpClient.newWebSocket(request, listener)
      activeBridgeWs = ws
    }
  }

  private fun handleBridgeDisconnected(
    webSocket: WebSocket,
    code: Int?,
    failureError: ClassifiedNetworkError?,
    onClosedOrFailed: (closeCode: Int?, failureError: ClassifiedNetworkError?) -> Unit,
  ) {
    synchronized(bridgeLock) {
      if (activeBridgeWs === webSocket) {
        AppLog.i("kopru", "site koprusu koptu (kod ${code ?: "-"}${failureError?.let { " · $it" } ?: ""})")
        activeBridgeWs = null
        isBridgeReady = false
        BroadcastSessionHub.lanServer.unregisterAllRemoteViewers()
        onClosedOrFailed(code, failureError)
      }
    }
  }

  private fun disconnectBridgeWebSocket(code: Int = 1000, reason: String = "Normal") {
    synchronized(bridgeLock) {
      val ws = activeBridgeWs
      activeBridgeWs = null
      isBridgeReady = false
      BroadcastSessionHub.lanServer.unregisterAllRemoteViewers()
      ws?.close(code, reason)
    }
  }

  private fun handleBridgeServerMessage(text: String, onReady: () -> Unit) {
    val json = runCatching { JSONObject(text) }.getOrNull() ?: return
    when (json.optString("t")) {
      "hazir" -> {
        AppLog.i("kopru", "site koprusu hazir")
        isBridgeReady = true
        onReady()
      }
      "geldi" -> {
        val viewerId = json.optString("i").trim()
        if (viewerId.isNotEmpty()) {
          val clientId = "${LanSignalingServer.REMOTE_CLIENT_PREFIX}$viewerId"
          val session = object : ViewerSession {
            override val clientId: String = clientId
            override suspend fun sendText(raw: String) {
              sendBridgeViewerMessage(viewerId, raw)
            }
          }
          // Tablete bagli tahta varsa ikinci tahta tablette onaya duser.
          BroadcastSessionHub.lanServer.admitBridgeViewer(session)
        }
      }
      "ileti" -> {
        val viewerId = json.optString("i").trim()
        val msgText = json.optString("m")
        if (viewerId.isNotEmpty() && msgText.isNotEmpty()) {
          val clientId = "${LanSignalingServer.REMOTE_CLIENT_PREFIX}$viewerId"
          // Koprü sayfasinin kimlik iletisi (onaydan once de gelir): yalnizca etiket, iletinin geri kalani islenmez.
          if (msgText.length < 400 && msgText.contains("\"tahta\"")) {
            val o = runCatching { JSONObject(msgText) }.getOrNull()
            if (o != null && o.optString("type") == "tahta") {
              BroadcastSessionHub.identifyBoard(clientId, o.optString("t"), o.optString("ad"))
              return
            }
          }
          BroadcastSessionHub.lanServer.handleRawClientFrame(clientId, msgText)
        }
      }
      "gitti" -> {
        val viewerId = json.optString("i").trim()
        if (viewerId.isNotEmpty()) {
          val clientId = "${LanSignalingServer.REMOTE_CLIENT_PREFIX}$viewerId"
          AppLog.i("kopru", "tahta ayrildi ${viewerId.take(8)}")
          BroadcastSessionHub.lanServer.unregisterViewer(clientId)
        }
      }
    }
  }

  fun sendBridgeViewerMessage(viewerId: String, rawMessage: String): Boolean {
    val ws = activeBridgeWs ?: return false
    val payload = buildBridgeIletiPayload(viewerId, rawMessage)
    return ws.send(payload)
  }

  // --- STAGE 1: PERIODIC ANNOUNCEMENT ENGINE (duyur) ---

  private fun startLifecycleAndAnnouncementMonitor() {
    data class AnnounceTarget(
      val shouldRun: Boolean,
      val ip: String?,
      val port: Int,
      val ad: String,
      val usb: Boolean,
    )

    // Observe changes to IP, Port, App foreground/broadcast state, USB cable and user settings
    scope.launch {
      combine(
        BroadcastSessionHub.broadcastState,
        BroadcastSessionHub.isAppInForeground,
        _uiState,
        BroadcastSessionHub.isUsbHostAttached,
      ) { bState, inForeground, bridgeUi, usb ->
        val isBroadcastActive = bState.status == BroadcastStatus.LIVE ||
          bState.status == BroadcastStatus.STARTING ||
          bState.status == BroadcastStatus.PAUSED
        val isServerUp = BroadcastSessionHub.lanServer.isRunning
        val validEndpoint = isValidLanIpv4(bState.localIp) && bState.port in 1024..65535
        val shouldRun = bridgeUi.rememberBoardsEnabled &&
          isServerUp &&
          validEndpoint &&
          (inForeground || isBroadcastActive)

        AnnounceTarget(
          shouldRun = shouldRun,
          ip = bState.localIp,
          port = bState.port,
          ad = bridgeUi.tabletName.trim().ifEmpty { defaultDeviceTabletName() }.take(MAX_TABLET_NAME_LENGTH),
          usb = usb,
        )
      }
        .distinctUntilChanged()
        .collect {
          skipImmediateAnnounceUntilMs = 0L
          wakeChannel.trySend(Unit)
          bridgeWakeChannel.trySend(Unit)
        }
    }

    // Main periodic announcement state machine
    scope.launch {
      var wasActive = false
      var lastAnnouncedKey: String? = null

      while (true) {
        val bState = BroadcastSessionHub.broadcastState.value
        val inForeground = BroadcastSessionHub.isAppInForeground.value
        val bridgeUi = _uiState.value
        val isBroadcastActive = bState.status == BroadcastStatus.LIVE ||
          bState.status == BroadcastStatus.STARTING ||
          bState.status == BroadcastStatus.PAUSED
        val isServerUp = BroadcastSessionHub.lanServer.isRunning
        val ip = bState.localIp?.trim()
        val port = bState.port
        val ad = effectiveTabletName()
        val usb = BroadcastSessionHub.isUsbHostAttached.value

        val shouldAnnounce = bridgeUi.rememberBoardsEnabled &&
          isServerUp &&
          isValidLanIpv4(ip) &&
          port in 1024..65535 &&
          (inForeground || isBroadcastActive)

        if (!shouldAnnounce) {
          if (wasActive) {
            wasActive = false
            lastAnnouncedKey = null
            sendAyrilFireAndForget(getOrCreateGizli())
          }
          // Wait until state changes
          wakeChannel.receive()
          continue
        }

        wasActive = true
        val currentKey = "$ip:$port:$ad:$usb"
        val now = System.currentTimeMillis()
        val recentlyPairedSameTarget = (currentKey == lastAnnouncedKey || lastAnnouncedKey == null) &&
          now < skipImmediateAnnounceUntilMs

        if (!recentlyPairedSameTarget) {
          val delaySec = executeSingleDuyur(
            gizli = getOrCreateGizli(),
            ad = ad,
            ip = ip!!,
            port = port,
            usb = usb,
          )
          lastAnnouncedKey = currentKey
          nextDelaySeconds = delaySec
        } else {
          lastAnnouncedKey = currentKey
        }

        val waitMs = if (now < skipImmediateAnnounceUntilMs) {
          (skipImmediateAnnounceUntilMs - now).coerceIn(1_000L, 180_000L)
        } else {
          (nextDelaySeconds.coerceIn(5, 180) * 1000L)
        }
        skipImmediateAnnounceUntilMs = 0L

        withTimeoutOrNull(waitMs) {
          wakeChannel.receive()
        }
      }
    }
  }

  private fun executeSingleDuyur(
    gizli: String,
    ad: String,
    ip: String,
    port: Int,
    usb: Boolean,
  ): Int {
    return try {
      val body = buildDuyurPayload(
        gizli = gizli,
        ad = ad,
        ip = ip,
        port = port,
        usb = usb,
      )
      val outcome = postJson("duyur", body)
      if (outcome.statusCode in 200..299 && outcome.body.optBoolean("tamam", false)) {
        noteBridgeRequest(outcome.body)
        maybeResendForgetRequests()
        isDuyurOk = true
        hasDuyurFailed = false
        lastDuyurError = null
        updateEffectiveConnectionStatus()
        outcome.body.optInt("sonrakiSn", DEFAULT_ANNOUNCE_INTERVAL_SEC).coerceIn(5, 180)
      } else if (outcome.statusCode == 429) {
        isDuyurOk = false
        hasDuyurFailed = true
        lastDuyurError = null
        updateEffectiveConnectionStatus()
        (outcome.retryAfterSeconds ?: DEFAULT_ANNOUNCE_INTERVAL_SEC).coerceIn(5, 300)
      } else {
        isDuyurOk = false
        hasDuyurFailed = true
        lastDuyurError = null
        updateEffectiveConnectionStatus()
        DEFAULT_ANNOUNCE_INTERVAL_SEC
      }
    } catch (t: Throwable) {
      // Silently swallow announcement failures as required, storing classification
      isDuyurOk = false
      hasDuyurFailed = true
      lastDuyurError = CloudBridgeErrorClassifier.classify(t, gizli)
      updateEffectiveConnectionStatus()
      DEFAULT_ANNOUNCE_INTERVAL_SEC
    }
  }

  private fun sendAyrilFireAndForget(gizli: String) {
    scope.launch {
      runCatching {
        sendAyrilBlocking(gizli)
      }
    }
  }

  private fun sendAyrilBlocking(gizli: String) {
    if (!isValidGizliHex(gizli)) return
    val body = buildAyrilPayload(gizli)
    postJson("ayril", body)
  }

  fun notifyServerStateChanged() {
    wakeChannel.trySend(Unit)
    bridgeWakeChannel.trySend(Unit)
  }

  private fun postJson(yol: String, govdeJson: String): HttpPostOutcome {
    val baglanti = (URL("$BASE_API_URL/$yol").openConnection() as HttpURLConnection).apply {
      requestMethod = "POST"
      connectTimeout = TIMEOUT_MS
      readTimeout = TIMEOUT_MS
      doOutput = true
      setRequestProperty("Content-Type", "application/json; charset=utf-8")
      setRequestProperty("Accept", "application/json")
      setRequestProperty("User-Agent", userAgentString())
    }
    try {
      baglanti.outputStream.use {
        it.write(govdeJson.toByteArray(Charsets.UTF_8))
      }
      val durum = baglanti.responseCode
      val retryAfterHeader = baglanti.getHeaderField("Retry-After")?.trim()?.toIntOrNull()
      val akis = if (durum in 200..299) baglanti.inputStream else baglanti.errorStream
      val metin = akis?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
      val parsed = runCatching { JSONObject(metin) }.getOrNull() ?: JSONObject()
      return HttpPostOutcome(
        statusCode = durum,
        body = parsed,
        retryAfterSeconds = retryAfterHeader,
      )
    } finally {
      baglanti.disconnect()
    }
  }

  companion object {
    const val BASE_API_URL = "https://caqlayan.com.tr/api/baglan"
    const val PAGE_BAGLAN_URL = "https://caqlayan.com.tr/baglan"
    const val BRIDGE_WS_URL = "wss://caqlayan.com.tr/api/baglan/kopru/tablet"
    const val MAX_TABLET_NAME_LENGTH = 40
    private const val PREFS_NAME = "ekrancast_cloud_bridge_prefs"
    private const val KEY_GIZLI = "tablet_secret_gizli"
    private const val KEY_TABLET_NAME = "tablet_display_name"
    private const val KEY_REMEMBER_BOARDS = "remember_boards_enabled"
    private const val TIMEOUT_MS = 15000
    private const val DEFAULT_ANNOUNCE_INTERVAL_SEC = 30
    const val BRIDGE_REQUEST_TTL_MS = 90_000L
    const val BRIDGE_IDLE_CLOSE_MS = 60_000L
    private const val BRIDGE_RECHECK_MS = 10_000L

    /**
     * Kopru acik kalmali mi? Tahtadan kopru istegi suruyorsa, kopruden bagli izleyici varsa ya da son
     * kullanimdan beri 60 sn gecmediyse evet; aksi halde kapanir (Cloud Run bos baglantiyi faturalamasin).
     */
    fun shouldKeepBridge(nowMs: Long, requestedUntilMs: Long, remoteViewers: Int, lastUseMs: Long): Boolean {
      if (remoteViewers > 0) return true
      if (nowMs < requestedUntilMs) return true
      return lastUseMs > 0L && nowMs - lastUseMs < BRIDGE_IDLE_CLOSE_MS
    }

    private val GIZLI_HEX_REGEX = Regex("^[0-9a-f]{64}$")
    private val SIX_DIGIT_CODE_REGEX = Regex("^\\d{6}$")
    private val SHORT_TOKEN_REGEX = Regex("^[A-Za-z0-9_-]{22}$")

    fun userAgentString(): String {
      val ver = runCatching { BuildConfig.VERSION_NAME }.getOrDefault("1.0")
      return "EkranCast/$ver (Android)"
    }

    fun defaultDeviceTabletName(): String {
      val model = runCatching { Build.MODEL?.trim() }.getOrNull()
      return if (!model.isNullOrEmpty()) {
        model.take(MAX_TABLET_NAME_LENGTH)
      } else {
        "EkranCast Tablet"
      }
    }

    fun generateGizliHex(random: SecureRandom = SecureRandom()): String {
      val bytes = ByteArray(32)
      random.nextBytes(bytes)
      val sb = StringBuilder(64)
      for (b in bytes) {
        val v = b.toInt() and 0xFF
        sb.append(HEX_CHARS[v ushr 4])
        sb.append(HEX_CHARS[v and 0x0F])
      }
      return sb.toString()
    }

    /** sha256("ekrancast-anahtar:" + gizli) onaltilik yazimin ilk 32 karakteri (sitedeki `turet` ile ayni). */
    fun deriveLanAccessKey(gizli: String): String {
      val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest("ekrancast-anahtar:$gizli".toByteArray(Charsets.UTF_8))
      val sb = StringBuilder(64)
      for (b in digest) {
        val v = b.toInt() and 0xFF
        sb.append(HEX_CHARS[v ushr 4])
        sb.append(HEX_CHARS[v and 0x0F])
      }
      return sb.substring(0, 32)
    }

    /** sha256("ekrancast-kimlik:" + gizli) onaltilik yazimin ilk 32 karakteri (sitedeki `turet` ile ayni). */
    fun deriveKimlik(gizli: String): String {
      val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest("ekrancast-kimlik:${gizli.lowercase()}".toByteArray(Charsets.UTF_8))
      val sb = StringBuilder(64)
      for (b in digest) {
        val v = b.toInt() and 0xFF
        sb.append(HEX_CHARS[v ushr 4])
        sb.append(HEX_CHARS[v and 0x0F])
      }
      return sb.substring(0, 32)
    }

    private const val FORGET_RESEND_MS = 10 * 60 * 1000L
    private const val KEY_PREVIOUS_GIZLI = "onceki_gizliler"

    /**
     * Silme isteklerinin govdeleri: gizli basina, en yeni istek once, govde basina en cok 20 tahta (site siniri);
     * fazlasi ayri govdelere bolunur, hicbiri atlanmaz.
     */
    internal fun buildForgetBodies(pending: List<ForgetRequest>, currentGizli: String): List<String> {
      val out = ArrayList<String>()
      val byGizli = LinkedHashMap<String, MutableList<ForgetRequest>>()
      for (r in pending.sortedByDescending { it.createdMs }) {
        byGizli.getOrPut(r.gizli ?: currentGizli) { ArrayList() }.add(r)
      }
      for ((gizli, group) in byGizli) {
        if (!isValidGizliHex(gizli)) continue
        val boards = LinkedHashMap<String, MutableList<String>>()
        for (r in group) {
          val ks = boards.getOrPut(r.boardId) { ArrayList() }
          if (r.shortId !in ks && ks.size < 20) ks.add(r.shortId)
        }
        for (chunk in boards.entries.chunked(20)) {
          val istekler = JSONArray()
          for ((board, ks) in chunk) istekler.put(JSONObject().put("tahta", board).put("k", JSONArray(ks)))
          out += JSONObject().put("gizli", gizli).put("istekler", istekler).toString()
        }
      }
      return out
    }

    fun isValidGizliHex(value: String?): Boolean {
      return value != null && GIZLI_HEX_REGEX.matches(value)
    }

    /**
     * Validates that the IPv4 address belongs to one of the server-accepted local/private ranges:
     * - 10.x.x.x
     * - 172.16-31.x.x
     * - 192.168.x.x
     * - 100.64-127.x.x
     */
    fun isValidLanIpv4(ip: String?): Boolean {
      if (ip.isNullOrBlank()) return false
      val parts = ip.trim().split('.')
      if (parts.size != 4) return false
      val octets = IntArray(4)
      for (i in 0..3) {
        val part = parts[i]
        if (part.isEmpty() || part.length > 3) return false
        val num = part.toIntOrNull() ?: return false
        if (num !in 0..255) return false
        octets[i] = num
      }
      val a = octets[0]
      val b = octets[1]
      return when {
        a == 10 -> true
        a == 172 && b in 16..31 -> true
        a == 192 && b == 168 -> true
        a == 100 && b in 64..127 -> true
        else -> false
      }
    }

    /**
     * Checks whether a scanned QR string or manual input is a valid EkranCast pairing payload:
     * - Contains `caqlayan.com.tr/baglan`
     * - Or is a 6-digit numeric code (with optional whitespace like `482 913`)
     * - Or is a 22-character `k` parameter value
     */
    fun isValidPairingInput(raw: String?): Boolean {
      if (raw.isNullOrBlank()) return false
      val trimmed = raw.trim()
      // Tahtadaki EkranCast programinin karekodu ya da 8 haneli kodu (siteye gerek yok)
      if (com.example.server.DesktopPairing.isDesktopInput(trimmed)) return true
      if (trimmed.contains("caqlayan.com.tr/baglan", ignoreCase = true)) {
        return true
      }
      val compactDigits = trimmed.replace(" ", "")
      if (SIX_DIGIT_CODE_REGEX.matches(compactDigits)) {
        return true
      }
      if (SHORT_TOKEN_REGEX.matches(trimmed)) {
        return true
      }
      return false
    }

    fun normalizeCodePayload(raw: String): String {
      val trimmed = raw.trim()
      val compactDigits = trimmed.replace(" ", "")
      return if (SIX_DIGIT_CODE_REGEX.matches(compactDigits)) {
        compactDigits
      } else {
        trimmed
      }
    }

    /**
     * Extracts `k` query parameter if [rawInput] is a `caqlayan.com.tr/baglan?...` URL,
     * normalizes spaced 6-digit codes, or returns [rawInput] trimmed as fallback.
     */
    fun extractPairingKodParam(rawInput: String): String {
      val trimmed = rawInput.trim()
      val compactDigits = trimmed.replace(" ", "")
      if (SIX_DIGIT_CODE_REGEX.matches(compactDigits)) {
        return compactDigits
      }
      val beforeFragment = trimmed.substringBefore('#')
      val queryIndex = beforeFragment.indexOf('?')
      if (queryIndex >= 0 && queryIndex + 1 < beforeFragment.length) {
        val query = beforeFragment.substring(queryIndex + 1)
        for (pair in query.split('&')) {
          val eqIdx = pair.indexOf('=')
          if (eqIdx > 0) {
            val key = pair.substring(0, eqIdx)
            if (key == "k") {
              val rawVal = pair.substring(eqIdx + 1)
              val decoded = runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal)
              if (decoded.isNotBlank()) return decoded
            }
          }
        }
      }
      return trimmed
    }

    fun buildFallbackFragmentJson(
      gizli: String,
      tabletName: String,
      ip: String,
      port: Int,
    ): String {
      val safeAd = tabletName.trim().ifEmpty { defaultDeviceTabletName() }.take(MAX_TABLET_NAME_LENGTH)
      return buildString {
        append('{')
        append("\"g\":\"").append(escapeJsonString(gizli)).append("\",")
        append("\"a\":\"").append(escapeJsonString(safeAd)).append("\",")
        append("\"i\":\"").append(escapeJsonString(ip.trim())).append("\",")
        append("\"p\":").append(port)
        append('}')
      }
    }

    /**
     * Pure Kotlin RFC 4648 base64url encoder without wrapping or padding (`URL_SAFE | NO_WRAP | NO_PADDING`).
     */
    fun encodeBase64UrlNoPadding(bytes: ByteArray): String {
      val out = StringBuilder(((bytes.size + 2) / 3) * 4)
      var i = 0
      while (i < bytes.size) {
        val b0 = bytes[i].toInt() and 0xFF
        val hasB1 = i + 1 < bytes.size
        val hasB2 = i + 2 < bytes.size
        val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
        val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0

        out.append(BASE64_URL_ALPHABET[b0 ushr 2])
        out.append(BASE64_URL_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
        if (hasB1) {
          out.append(BASE64_URL_ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
        }
        if (hasB2) {
          out.append(BASE64_URL_ALPHABET[b2 and 0x3F])
        }
        i += 3
      }
      return out.toString()
    }

    fun buildBrowserFallbackUrl(
      rawInput: String,
      gizli: String,
      tabletName: String,
      ip: String,
      port: Int,
    ): String {
      val kod = extractPairingKodParam(rawInput)
      val encodedKod = URLEncoder.encode(kod, "UTF-8").replace("+", "%20")
      val fragmentJson = buildFallbackFragmentJson(
        gizli = gizli,
        tabletName = tabletName,
        ip = ip,
        port = port,
      )
      val veri = encodeBase64UrlNoPadding(fragmentJson.toByteArray(Charsets.UTF_8))
      return "$PAGE_BAGLAN_URL?k=$encodedKod#e=$veri"
    }

    private fun escapeJsonString(value: String): String {
      val sb = StringBuilder(value.length + 8)
      for (ch in value) {
        when (ch) {
          '\\' -> sb.append("\\\\")
          '"' -> sb.append("\\\"")
          '\n' -> sb.append("\\n")
          '\r' -> sb.append("\\r")
          '\t' -> sb.append("\\t")
          '\b' -> sb.append("\\b")
          '\u000C' -> sb.append("\\f")
          else -> {
            if (ch.code < 0x20) {
              sb.append(String.format("\\u%04x", ch.code))
            } else {
              sb.append(ch)
            }
          }
        }
      }
      return sb.toString()
    }

    fun buildEslestirPayload(
      kod: String,
      gizli: String,
      ad: String,
      ip: String,
      port: Int,
      usb: Boolean = false,
    ): String {
      val safeAd = ad.trim().ifEmpty { defaultDeviceTabletName() }.take(MAX_TABLET_NAME_LENGTH)
      return buildString {
        append('{')
        append("\"kod\":\"").append(escapeJsonString(kod)).append("\",")
        append("\"gizli\":\"").append(escapeJsonString(gizli)).append("\",")
        append("\"ad\":\"").append(escapeJsonString(safeAd)).append("\",")
        append("\"ip\":\"").append(escapeJsonString(ip.trim())).append("\",")
        append("\"port\":").append(port).append(',')
        if (usb) append("\"usb\":true,")
        append("\"surum\":1")
        append('}')
      }
    }

    fun buildDuyurPayload(
      gizli: String,
      ad: String,
      ip: String,
      port: Int,
      usb: Boolean = false,
    ): String {
      val safeAd = ad.trim().ifEmpty { defaultDeviceTabletName() }.take(MAX_TABLET_NAME_LENGTH)
      return buildString {
        append('{')
        append("\"gizli\":\"").append(escapeJsonString(gizli)).append("\",")
        append("\"ad\":\"").append(escapeJsonString(safeAd)).append("\",")
        append("\"ip\":\"").append(escapeJsonString(ip.trim())).append("\",")
        append("\"port\":").append(port).append(',')
        // Tablet USB kabloyla EkranCast USB programi calisan bir bilgisayara takili: tahta localhost'a yonlenir.
        if (usb) append("\"usb\":true,")
        append("\"surum\":1")
        append('}')
      }
    }

    fun buildAyrilPayload(gizli: String): String {
      return "{\"gizli\":\"${escapeJsonString(gizli)}\"}"
    }

    fun buildBridgeIletiPayload(viewerId: String, rawMessage: String): String {
      return buildString {
        append('{')
        append("\"t\":\"ileti\",")
        append("\"i\":\"").append(escapeJsonString(viewerId)).append("\",")
        append("\"m\":\"").append(escapeJsonString(rawMessage)).append('\"')
        append('}')
      }
    }

    fun buildBridgeMerhabaPayload(gizli: String, html: String): String {
      return buildString {
        append('{')
        append("\"t\":\"merhaba\",")
        append("\"gizli\":\"").append(escapeJsonString(gizli)).append("\",")
        append("\"surum\":1,")
        append("\"sayfa\":\"").append(escapeJsonString(html)).append('\"')
        append('}')
      }
    }

    private val HEX_CHARS = charArrayOf(
      '0', '1', '2', '3', '4', '5', '6', '7',
      '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
    )

    private val BASE64_URL_ALPHABET =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray()
  }
}
