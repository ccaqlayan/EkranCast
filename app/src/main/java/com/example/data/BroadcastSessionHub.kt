package com.example.data

import android.content.Context
import com.example.model.BroadcastState
import com.example.model.BroadcastStatus
import com.example.model.DrawingTool
import com.example.model.SharedBrushSettings
import com.example.model.StreamQualityConfig
import com.example.model.WsProtocolMessage
import com.example.server.LanSignalingServer
import com.example.service.RemoteTouchAccessibilityService
import com.example.service.ScreenBroadcastService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Anahtarsiz baglanmak isteyen, tablette onay bekleyen bir tarayici. */
data class PendingViewerRequest(
  val id: String,
  val address: String,
  val browser: String,
  /** Tahtanin sinif adi (9B ...) biliniyorsa. */
  val boardName: String? = null,
)

object BroadcastSessionHub {
  val syncEngine = AnnotationSyncEngine()
  val lanServer = LanSignalingServer(syncEngine)

  private val hubScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  /** Uygulama arkadayken ve yayin yokken yerel sunucu bu sure (15 dk) sonunda kapanir. */
  private const val IDLE_SERVER_STOP_DELAY_MS = 15 * 60_000L

  @Volatile
  private var lanServerStoppedForIdle = false

  /** Tahta "yaziyorum" bildirimi bu sure (ms) yenilenmezse yazma bitti sayilir (baglanti kopmasina karsi). */
  private const val BOARD_INKING_TIMEOUT_MS = 5_000L

  /** Yazan tahtalar: istemci kimligi -> bildirimin gecerlilik bitisi (monoton saat, ms). */
  private val inkingClients = java.util.concurrent.ConcurrentHashMap<String, Long>()

  private val _isBoardInking = MutableStateFlow(false)

  /** Bir tahtada kalem tahtaya degiyorken true: tablet goruntu kare hizini dusurur, tahta yazmaya oncelik verir. */
  val isBoardInking: StateFlow<Boolean> = _isBoardInking.asStateFlow()

  private fun nowMs(): Long = System.nanoTime() / 1_000_000L

  /** Kalem kalktiktan sonra goruntunun dusuk kare hizinda kalma suresi (ms); varsayilan ve Ayarlar'daki secenekler. */
  const val DEFAULT_INKING_HOLD_MS = 2_000L
  val INKING_HOLD_CHOICES_MS = listOf(500L, 1_000L, 2_000L, 3_000L, 5_000L)
  const val KEY_INKING_HOLD_MS = "inking_hold_ms"

  private val _inkingHoldMs = MutableStateFlow(DEFAULT_INKING_HOLD_MS)

  /** Ayarlar > Yazarken dusuk kare hizi suresi. */
  val inkingHoldMs: StateFlow<Long> = _inkingHoldMs.asStateFlow()

  fun setInkingHoldMs(ms: Long) {
    _inkingHoldMs.value = ms.coerceIn(0L, 10_000L)
  }

  /**
   * Tahta "yaziyorum" (on) / "kalem kalkti" (off) bildirir. Kalem kalkinca goruntu hemen eski hizina donmez;
   * [inkingHoldMs] kadar daha dusuk kalir. Boylece kelime aralarinda kare hizi surekli degismez.
   */
  fun setBoardInking(clientId: String, on: Boolean) {
    var hold = 0L
    synchronized(inkingClients) {
      if (on) {
        inkingClients[clientId] = nowMs() + BOARD_INKING_TIMEOUT_MS
      } else if (inkingClients.containsKey(clientId)) {
        hold = _inkingHoldMs.value
        if (hold > 0) inkingClients[clientId] = nowMs() + hold else inkingClients.remove(clientId)
      }
      _isBoardInking.value = inkingClients.isNotEmpty()
    }
    if (hold > 0) {
      hubScope.launch {
        delay(hold + 20L)
        pruneExpiredInking()
      }
    }
  }

  /** Kopan tahta: yazma durumu beklemeden silinir. */
  fun clearBoardInking(clientId: String) {
    synchronized(inkingClients) {
      inkingClients.remove(clientId)
      _isBoardInking.value = inkingClients.isNotEmpty()
    }
  }

  private fun pruneExpiredInking() {
    synchronized(inkingClients) {
      if (inkingClients.isEmpty()) return
      val now = nowMs()
      inkingClients.entries.removeIf { it.value <= now }
      _isBoardInking.value = inkingClients.isNotEmpty()
    }
  }

  /**
   * USB kablo: bilgisayardaki EkranCast USB programi (Windows / Pardus) bagliyken /health'i adb
   * yonlendirmesi uzerinden (yerel adresten) saniyede bir yoklar. Son yoklamadan bu sure gecince kablo cikmis sayilir.
   */
  const val USB_HOST_TIMEOUT_MS = 5_000L

  @Volatile private var usbHostSeenUntilMs = 0L

  private val _isUsbHostAttached = MutableStateFlow(false)

  /** Tablet USB kabloyla EkranCast USB programi calisan bir bilgisayara takiliyken true. */
  val isUsbHostAttached: StateFlow<Boolean> = _isUsbHostAttached.asStateFlow()

  /** Yerel adresten (adb yonlendirmesi) bir istek geldi. */
  fun noteUsbHostSeen() {
    usbHostSeenUntilMs = nowMs() + USB_HOST_TIMEOUT_MS
    if (!_isUsbHostAttached.value) AppLog.i("usb", "USB bilgisayar takildi (EkranCast USB programi yokluyor)")
    _isUsbHostAttached.value = true
  }

  private fun pruneUsbHost() {
    if (_isUsbHostAttached.value && nowMs() > usbHostSeenUntilMs) {
      _isUsbHostAttached.value = false
      AppLog.i("usb", "USB bilgisayar yoklamasi kesildi (kablo cikti ya da program kapandi)")
    }
  }

  init {
    hubScope.launch {
      while (isActive) {
        delay(500L)
        syncEngine.pruneExpiredEphemeralStrokes()
        pruneExpiredInking()
        pruneUsbHost()
      }
    }
  }

  private val _pendingViewerRequests = MutableStateFlow<List<PendingViewerRequest>>(emptyList())
  val pendingViewerRequests: StateFlow<List<PendingViewerRequest>> = _pendingViewerRequests.asStateFlow()

  fun addPendingViewerRequest(request: PendingViewerRequest) {
    _pendingViewerRequests.update { it + request }
    noteShownApproval()
  }

  fun removePendingViewerRequest(id: String) {
    _pendingViewerRequests.update { list -> list.filterNot { it.id == id } }
    noteShownApproval()
  }

  /** Ekranda gosterilen (ilk) onay sorusu ve gorundugu an: yeni acilan soruya kaza ile "Izin ver" denmesin. */
  @Volatile private var shownApprovalId: String? = null
  @Volatile private var shownApprovalAtMs: Long = 0L

  private fun noteShownApproval(nowMs: Long = System.currentTimeMillis()) {
    synchronized(this) {
      val first = _pendingViewerRequests.value.firstOrNull()?.id
      if (first != shownApprovalId) {
        shownApprovalId = first
        shownApprovalAtMs = nowMs
      }
    }
  }

  /** Soru gorundukten sonraki [APPROVAL_TAP_GUARD_MS] icinde gelen "Izin ver" dokunusu yok sayilir. */
  internal fun approvalTapAllowed(id: String, nowMs: Long = System.currentTimeMillis()): Boolean =
    id != shownApprovalId || nowMs - shownApprovalAtMs >= APPROVAL_TAP_GUARD_MS

  internal const val APPROVAL_TAP_GUARD_MS = 800L

  /** Onay bekleyen baglantinin tahta adi (tablette verilen ya da tahtanin bildirdigi). */
  fun pendingBoardName(clientId: String): String? = BoardDirectory.pendingName(clientId)

  /** Site koprusundeki tahta kimligini ilk iletisinde bildirir; onay bekliyorsa sorudaki ad da guncellenir. */
  fun identifyBoard(clientId: String, boardId: String?, reportedName: String?) {
    BoardDirectory.identify(clientId, boardId, reportedName)
    val name = BoardDirectory.pendingName(clientId)
      ?: BoardDirectory.connected.value.firstOrNull { it.clientId == clientId }?.let { BoardDirectory.displayName(it) }
    _pendingViewerRequests.update { list -> list.map { if (it.id == clientId) it.copy(boardName = name) else it } }
  }

  /** Dokunus yok sayildiysa false (soru acik kalir). */
  fun approveViewer(id: String): Boolean {
    if (!approvalTapAllowed(id)) {
      AppLog.i("baglanti", "onay dokunusu yok sayildi: soru yeni acildi (0,8 sn)")
      return false
    }
    lanServer.resolvePendingViewer(id, approved = true)
    return true
  }

  fun rejectViewer(id: String) {
    lanServer.resolvePendingViewer(id, approved = false)
  }

  /** Bagli tahtalar penceresinden "Yayindan at": tahta cikarilir, yeniden gelirse tablette izin sorulur. */
  fun kickBoard(clientIds: Collection<String>): Int = lanServer.kickViewers(clientIds)

  /** Yerel sunucuya onaysiz giris anahtari; bulut koprusu henuz kurulmadiysa null (yalnizca onayla girilir). */
  fun currentLanAccessKey(): String? = cloudBridgeClientInstance?.let { client ->
    runCatching { client.lanAccessKey() }.getOrNull()
  }

  private fun isBroadcastActive(status: BroadcastStatus): Boolean =
    status == BroadcastStatus.LIVE || status == BroadcastStatus.STARTING || status == BroadcastStatus.PAUSED

  /**
   * Uygulama arkadayken ve yayin yokken yerel sunucu 15 dakika sonra kapatilir (okul agindan kimse
   * tablete ulasamasin); uygulama one gelince ya da yayin baslayinca yeniden acilir.
   */
  private fun startIdleServerWatcher() {
    hubScope.launch {
      combine(isAppInForeground, broadcastState) { foreground, state ->
        foreground || isBroadcastActive(state.status)
      }
        .distinctUntilChanged()
        .collectLatest { needed ->
          if (needed) {
            if (lanServerStoppedForIdle) {
              lanServerStoppedForIdle = false
              runCatching { lanServer.ensureStarted(broadcastState.value.port) }
            }
          } else {
            delay(IDLE_SERVER_STOP_DELAY_MS)
            if (lanServer.isRunning) {
              lanServerStoppedForIdle = true
              lanServer.stop()
            }
          }
        }
    }
  }

  @Volatile
  private var cloudBridgeClientInstance: CloudBridgeClient? = null

  private val _broadcastState = MutableStateFlow(BroadcastState())
  val broadcastState: StateFlow<BroadcastState> = _broadcastState.asStateFlow()

  private val _brushSettings = MutableStateFlow(SharedBrushSettings())
  val brushSettings: StateFlow<SharedBrushSettings> = _brushSettings.asStateFlow()

  private val _streamQuality = MutableStateFlow(StreamQualityConfig())
  val streamQuality: StateFlow<StreamQualityConfig> = _streamQuality.asStateFlow()

  /** Tahtada yazilirken goruntu bu kare hizina (fps) dusurulur; tahta islemcisi kaleme ayrilir. */
  const val BOARD_INKING_FPS = 12

  /** Kodlayiciya uygulanacak ayar: tahtada yazilirken kare hizi [BOARD_INKING_FPS] ile sinirlanir. */
  fun effectiveStreamQuality(
    config: StreamQualityConfig = _streamQuality.value,
    inking: Boolean = _isBoardInking.value,
  ): StreamQualityConfig {
    val base = config.sanitized()
    return if (inking && base.fps > BOARD_INKING_FPS) base.copy(fps = BOARD_INKING_FPS) else base
  }

  private val _isAppInForeground = MutableStateFlow(true)
  val isAppInForeground: StateFlow<Boolean> = _isAppInForeground.asStateFlow()

  private val _hasOverlayPermission = MutableStateFlow(false)
  val hasOverlayPermission: StateFlow<Boolean> = _hasOverlayPermission.asStateFlow()

  private val _isAccessibilityEnabled = MutableStateFlow(false)
  val isAccessibilityEnabled: StateFlow<Boolean> = _isAccessibilityEnabled.asStateFlow()

  private val _hasAudioRecordPermission = MutableStateFlow(false)
  val hasAudioRecordPermission: StateFlow<Boolean> = _hasAudioRecordPermission.asStateFlow()

  private val _isAudioStreamEnabled = MutableStateFlow(false)
  val isAudioStreamEnabled: StateFlow<Boolean> = _isAudioStreamEnabled.asStateFlow()

  /**
   * Yuzen kalem dugmesi ayari (Ayarlar > Yuzen kalem dugmesi). Varsayilan kapali: tablette sol ustte yalnizca
   * yuzen sil dugmesi gelir. Her yayin basinda gorunurluk bu ayara doner.
   */
  @Volatile
  private var floatingPenPreferredHidden = true

  private val _isFloatingButtonHidden = MutableStateFlow(true)
  val isFloatingButtonHidden: StateFlow<Boolean> = _isFloatingButtonHidden.asStateFlow()

  /** Ayardan gelen tercih: yalnizca varsayilani degistirir (yayinda o anki gorunurluk ayrica ayarlanir). */
  fun setFloatingPenPreference(hidden: Boolean) {
    floatingPenPreferredHidden = hidden
  }

  /**
   * Kayitli ayarlari okur (BroadcastStudioViewModel ile ayni kayit): yuzen kalem dugmesi ve yazarken dusuk kare
   * hizi suresi. Servis uygulama ekranindan once baslasa da dogru olsun.
   */
  fun loadStudioPreferences(context: Context) {
    runCatching {
      val prefs = context.getSharedPreferences(STUDIO_PREFS_NAME, Context.MODE_PRIVATE)
      floatingPenPreferredHidden = prefs.getBoolean(KEY_FLOATING_PEN_HIDDEN, true)
      setInkingHoldMs(prefs.getLong(KEY_INKING_HOLD_MS, DEFAULT_INKING_HOLD_MS))
    }
    BoardDirectory.load(context)
  }

  /**
   * Yeni yayin basliyor: yuzen kalem dugmesi ayara gore (varsayilan kapali), yuzen sil dugmesi acik gelir.
   * Eskiden yayin servisi kalem dugmesini burada kosulsuz aciyordu ve ayar kapali olsa da dugme beliriyordu.
   */
  fun resetFloatingButtonsForNewBroadcast() {
    _isFloatingButtonHidden.value = floatingPenPreferredHidden
    _isFloatingClearHidden.value = false
    if (floatingPenPreferredHidden && _brushSettings.value.isOverlayInteractiveDraw) {
      _brushSettings.update { it.copy(isOverlayInteractiveDraw = false) }
    }
  }

  const val STUDIO_PREFS_NAME = "ekrancast_studio_prefs"
  const val KEY_FLOATING_PEN_HIDDEN = "floating_pen_hidden"

  /** Tablette yuzen sil dugmesi gizli mi? Her yayin basinda acik gelir. */
  private val _isFloatingClearHidden = MutableStateFlow(false)
  val isFloatingClearHidden: StateFlow<Boolean> = _isFloatingClearHidden.asStateFlow()

  private val _isTabletScreenOn = MutableStateFlow(true)
  val isTabletScreenOn: StateFlow<Boolean> = _isTabletScreenOn.asStateFlow()

  private val _isIgnoringBatteryOptimizations = MutableStateFlow(true)
  val isIgnoringBatteryOptimizations: StateFlow<Boolean> = _isIgnoringBatteryOptimizations.asStateFlow()

  private val _cloudBridgeState = MutableStateFlow(CloudBridgeUiState())
  val cloudBridgeState: StateFlow<CloudBridgeUiState> = _cloudBridgeState.asStateFlow()

  fun initCloudBridge(context: Context): CloudBridgeClient {
    val existing = cloudBridgeClientInstance
    if (existing != null) return existing
    return synchronized(this) {
      val again = cloudBridgeClientInstance
      if (again != null) {
        again
      } else {
        val created = CloudBridgeClient(context.applicationContext)
        cloudBridgeClientInstance = created
        startIdleServerWatcher()
        com.example.service.ViewerApprovalPrompter.start(context.applicationContext)
        hubScope.launch {
          created.uiState.collect { state ->
            _cloudBridgeState.value = state
          }
        }
        created
      }
    }
  }

  fun getCloudBridgeClient(): CloudBridgeClient? = cloudBridgeClientInstance

  fun onLanServerStateChanged() {
    cloudBridgeClientInstance?.notifyServerStateChanged()
  }

  fun ensureLanServerStartedAsync(preferredPort: Int = 8080) {
    hubScope.launch {
      runCatching {
        lanServer.ensureStarted(preferredPort)
      }
    }
  }

  fun updateLocalIp(ip: String?) {
    _broadcastState.update { it.copy(localIp = ip) }
  }

  fun updatePort(port: Int) {
    _broadcastState.update { it.copy(port = port) }
    onLanServerStateChanged()
  }

  /**
   * Ana ekrandaki yayin suresinin baslangici: yayin canliya gecince yazilir, duraklatip surdurunce korunur,
   * yayin bitince (READY/ERROR) silinir.
   */
  internal fun liveSinceFor(previous: BroadcastStatus, next: BroadcastStatus, since: Long?, now: Long): Long? = when (next) {
    BroadcastStatus.LIVE -> if (previous == BroadcastStatus.LIVE || previous == BroadcastStatus.PAUSED) since ?: now else now
    BroadcastStatus.PAUSED -> since
    else -> null
  }

  fun setStatus(status: BroadcastStatus, errorMessage: String? = null) {
    val previous = _broadcastState.value.status
    if (previous != status || errorMessage != null) {
      AppLog.i("yayin", "durum $previous -> $status" + (errorMessage?.let { " · $it" } ?: ""))
    }
    if (status == BroadcastStatus.READY) {
      _isAudioStreamEnabled.value = false
      _isTabletScreenOn.value = true
    }
    if (status == BroadcastStatus.READY || status == BroadcastStatus.STARTING) {
      _isFloatingButtonHidden.value = floatingPenPreferredHidden
      _isFloatingClearHidden.value = false
    }
    _broadcastState.update { current ->
      current.copy(
        status = status,
        errorMessage = errorMessage,
        isAudioStreamEnabled = if (status == BroadcastStatus.READY) false else current.isAudioStreamEnabled,
        liveSinceMs = liveSinceFor(current.status, status, current.liveSinceMs, nowMs()),
      )
    }
    if (status != BroadcastStatus.LIVE) {
      _brushSettings.update { it.copy(isOverlayInteractiveDraw = false) }
    }
  }

  /** Tabletteki kalem katmani ekranda mi? Aciksa tahtanin cizgileri tablette cizilir ve videoya girer. */
  private val _isInkMirrorActive = MutableStateFlow(false)
  val isInkMirrorActive: StateFlow<Boolean> = _isInkMirrorActive.asStateFlow()

  fun setInkMirrorActive(active: Boolean) {
    _isInkMirrorActive.value = active
  }

  fun setTabletScreenOn(on: Boolean) {
    _isTabletScreenOn.value = on
  }

  fun setIgnoringBatteryOptimizations(ignoring: Boolean) {
    _isIgnoringBatteryOptimizations.value = ignoring
  }

  fun setFloatingButtonHidden(hidden: Boolean) {
    _isFloatingButtonHidden.value = hidden
    if (hidden && _brushSettings.value.isOverlayInteractiveDraw) {
      _brushSettings.update { it.copy(isOverlayInteractiveDraw = false) }
    }
  }

  fun setFloatingClearHidden(hidden: Boolean) {
    _isFloatingClearHidden.value = hidden
  }

  /**
   * Yuzen sil dugmesi: bagli tahta varsa tahta o an gosterdigi sayfayi kendisi temizler (tahtadaki Geri Al geri
   * getirir, temizlik tablete de doner); bagli tahta yoksa tabletteki ekran ustu cizgiler silinir.
   */
  fun requestBoardClear() {
    if (_broadcastState.value.connectedViewers > 0) {
      lanServer.broadcastMessage(WsProtocolMessage.BoardClearRequest)
    } else {
      syncEngine.clearAll()
    }
  }

  fun setHasAudioRecordPermission(granted: Boolean) {
    _hasAudioRecordPermission.value = granted
  }

  fun setAudioStreamEnabled(enabled: Boolean) {
    _isAudioStreamEnabled.value = enabled
    _broadcastState.update { it.copy(isAudioStreamEnabled = enabled) }
  }

  fun handleRemoteAudioStreamRequest(desiredEnabled: Boolean): WsProtocolMessage.AudioStreamStatus {
    if (!desiredEnabled) {
      setAudioStreamEnabled(false)
      return WsProtocolMessage.AudioStreamStatus(enabled = false)
    }
    if (android.os.Build.VERSION.SDK_INT in 1 until android.os.Build.VERSION_CODES.Q) {
      setAudioStreamEnabled(false)
      return WsProtocolMessage.AudioStreamStatus(enabled = false, reason = "unsupported")
    }
    if (!_hasAudioRecordPermission.value) {
      setAudioStreamEnabled(false)
      return WsProtocolMessage.AudioStreamStatus(enabled = false, reason = "permission_required")
    }
    setAudioStreamEnabled(true)
    return WsProtocolMessage.AudioStreamStatus(enabled = true)
  }

  fun requestStopBroadcastFromRemote() {
    ScreenBroadcastService.stopActiveBroadcast()
    setStatus(BroadcastStatus.READY)
  }

  fun updateConnectedViewers(count: Int) {
    if (_broadcastState.value.connectedViewers != count.coerceAtLeast(0)) AppLog.i("yayin", "bagli tahta sayisi $count")
    _broadcastState.update { current ->
      current.copy(
        connectedViewers = count.coerceAtLeast(0),
        latencyMs = if (count <= 0) null else current.latencyMs,
      )
    }
  }

  fun updateLatencyMs(rttMs: Int?) {
    if (rttMs != null && rttMs in 0..5000) {
      _broadcastState.update { it.copy(latencyMs = rttMs) }
    }
  }

  fun setAppInForeground(inForeground: Boolean) {
    _isAppInForeground.value = inForeground
  }

  fun setHasOverlayPermission(granted: Boolean) {
    _hasOverlayPermission.value = granted
  }

  fun setAccessibilityEnabled(enabled: Boolean) {
    _isAccessibilityEnabled.value = enabled
  }

  fun selectTool(tool: DrawingTool) {
    _brushSettings.update { it.copy(selectedTool = tool) }
  }

  fun selectColorHex(hex: String) {
    val formatted = if (hex.startsWith("#")) hex.uppercase() else "#${hex.uppercase()}"
    _brushSettings.update { current ->
      current.copy(
        selectedColorHex = formatted,
        selectedTool = if (current.selectedTool == DrawingTool.ERASER) {
          DrawingTool.PEN
        } else {
          current.selectedTool
        },
      )
    }
  }

  fun setStrokeScale(scale: Float) {
    _brushSettings.update { it.copy(strokeScale = scale.coerceIn(2f, 18f)) }
  }

  fun setEphemeralMode(ephemeral: Boolean) {
    _brushSettings.update { it.copy(isEphemeralMode = ephemeral) }
  }

  fun setOverlayInteractiveDraw(interactive: Boolean) {
    _brushSettings.update { it.copy(isOverlayInteractiveDraw = interactive) }
  }

  fun updateStreamQuality(config: StreamQualityConfig) {
    _streamQuality.value = config.sanitized()
  }

  fun setResolutionScalePercent(scalePercent: Int) {
    _streamQuality.update { it.copy(resolutionScalePercent = scalePercent).sanitized() }
  }

  fun setStreamFps(fps: Int) {
    _streamQuality.update { it.copy(fps = fps).sanitized() }
  }

  fun setQualityPercent(qualityPercent: Int) {
    _streamQuality.update { it.copy(qualityPercent = qualityPercent).sanitized() }
  }

  fun handleRemoteControlMessage(msg: WsProtocolMessage): Boolean {
    // Uzaktan dokunma yalnizca yayin sirasinda; yayin yokken tablete disaridan dokunulamaz.
    if (_broadcastState.value.status != BroadcastStatus.LIVE) return false
    val service = RemoteTouchAccessibilityService.activeInstance ?: return false
    if (_brushSettings.value.isOverlayInteractiveDraw) {
      setOverlayInteractiveDraw(false)
    }
    return when (msg) {
      is WsProtocolMessage.RemoteTap -> service.performTap(msg.point)
      is WsProtocolMessage.RemoteLongPress -> service.performLongPress(msg.point)
      is WsProtocolMessage.RemoteSwipe -> service.performSwipe(msg.points, msg.durationMs)
      is WsProtocolMessage.RemoteTouchStream -> service.performTouchStream(
        phase = msg.phase,
        point = msg.point,
        startPoint = msg.startPoint,
      )
      is WsProtocolMessage.RemotePinch -> service.performPinch(
        finger1Start = msg.finger1Start,
        finger1End = msg.finger1End,
        finger2Start = msg.finger2Start,
        finger2End = msg.finger2End,
        durationMs = msg.durationMs,
      )
      is WsProtocolMessage.RemoteNavAction -> service.performSystemNav(msg.action)
      else -> false
    }
  }
}
