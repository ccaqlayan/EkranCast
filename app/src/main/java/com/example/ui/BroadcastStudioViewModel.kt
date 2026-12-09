package com.example.ui

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.BoardPairingResult
import com.example.data.BroadcastSessionHub
import com.example.data.CloudBridgeUiState
import com.example.data.ConnectionDiagnosticsRunner
import com.example.data.ConnectionDiagnosticsState
import com.example.data.NetworkAddressDetector
import com.example.model.AnnotationStroke
import com.example.model.BroadcastState
import com.example.model.BroadcastStatus
import com.example.model.DrawingTool
import com.example.model.NormalizedPoint
import com.example.model.SharedBrushSettings
import com.example.model.StageBackdropMode
import com.example.model.StreamQualityConfig
import com.example.model.StrokeAuthor
import com.example.service.RemoteTouchAccessibilityService
import com.example.service.ScreenBroadcastService
import com.example.ui.components.ConnectBoardModalState
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class StudioStageUiState(
  val backdropMode: StageBackdropMode = StageBackdropMode.STUDIO_GRID,
  val importedImageUri: Uri? = null,
  val isControlPanelExpanded: Boolean = true,
  val isColorPickerDialogOpen: Boolean = false,
)

class BroadcastStudioViewModel(application: Application) : AndroidViewModel(application) {

  private val networkDetector = NetworkAddressDetector(application)
  private val mainHandler = Handler(Looper.getMainLooper())
  private val cloudBridgeClient = BroadcastSessionHub.initCloudBridge(application)

  val broadcastState: StateFlow<BroadcastState> = BroadcastSessionHub.broadcastState
  val strokes: StateFlow<List<AnnotationStroke>> = BroadcastSessionHub.syncEngine.strokes
  val brushSettings: StateFlow<SharedBrushSettings> = BroadcastSessionHub.brushSettings
  val streamQuality: StateFlow<StreamQualityConfig> = BroadcastSessionHub.streamQuality
  val hasOverlayPermission: StateFlow<Boolean> = BroadcastSessionHub.hasOverlayPermission
  val isAccessibilityEnabled: StateFlow<Boolean> = BroadcastSessionHub.isAccessibilityEnabled
  val isIgnoringBatteryOptimizations: StateFlow<Boolean> = BroadcastSessionHub.isIgnoringBatteryOptimizations
  val isFloatingButtonHidden: StateFlow<Boolean> = BroadcastSessionHub.isFloatingButtonHidden
  val inkingHoldMs: StateFlow<Long> = BroadcastSessionHub.inkingHoldMs
  val cloudBridgeState: StateFlow<CloudBridgeUiState> = BroadcastSessionHub.cloudBridgeState

  private val prefs = application.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)

  private val _stageState = MutableStateFlow(StudioStageUiState())
  val stageState: StateFlow<StudioStageUiState> = _stageState.asStateFlow()

  private val _connectBoardModalState = MutableStateFlow(ConnectBoardModalState())
  val connectBoardModalState: StateFlow<ConnectBoardModalState> = _connectBoardModalState.asStateFlow()

  private val _diagnosticsState = MutableStateFlow<ConnectionDiagnosticsState?>(null)
  val diagnosticsState: StateFlow<ConnectionDiagnosticsState?> = _diagnosticsState.asStateFlow()

  private var activeTabletStrokeId: String? = null
  private var pairingJob: Job? = null
  private var diagnosticsJob: Job? = null

  private val accessibilitySettingsObserver = object : ContentObserver(mainHandler) {
    override fun onChange(selfChange: Boolean) {
      refreshOverlayPermission()
    }
  }

  init {
    // Yuzen kalem dugmesi ayari kalicidir; varsayilan kapali (tablette yalnizca yuzen sil dugmesi gelir).
    val penHidden = prefs.getBoolean(KEY_FLOATING_PEN_HIDDEN, true)
    BroadcastSessionHub.setFloatingPenPreference(penHidden)
    if (BroadcastSessionHub.broadcastState.value.status != com.example.model.BroadcastStatus.LIVE) {
      BroadcastSessionHub.setFloatingButtonHidden(penHidden)
    }
    BroadcastSessionHub.setInkingHoldMs(
      prefs.getLong(BroadcastSessionHub.KEY_INKING_HOLD_MS, BroadcastSessionHub.DEFAULT_INKING_HOLD_MS)
    )
    refreshOverlayPermission()
    BroadcastSessionHub.ensureLanServerStartedAsync()
    runCatching {
      val resolver = application.contentResolver
      resolver.registerContentObserver(
        Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
        false,
        accessibilitySettingsObserver,
      )
      resolver.registerContentObserver(
        Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED),
        false,
        accessibilitySettingsObserver,
      )
    }
    networkDetector.startMonitoring { detectedIp ->
      BroadcastSessionHub.updateLocalIp(detectedIp)
      BroadcastSessionHub.ensureLanServerStartedAsync()
    }
  }

  fun refreshOverlayPermission() {
    val app = getApplication<Application>()
    BroadcastSessionHub.setHasOverlayPermission(Settings.canDrawOverlays(app))
    BroadcastSessionHub.setAccessibilityEnabled(
      RemoteTouchAccessibilityService.isServiceEnabled(app)
    )
    BroadcastSessionHub.setHasAudioRecordPermission(
      ContextCompat.checkSelfPermission(
        app,
        android.Manifest.permission.RECORD_AUDIO,
      ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    )
    val pm = app.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
    val ignoringBatteryOpt = runCatching {
      pm?.isIgnoringBatteryOptimizations(app.packageName) ?: true
    }.getOrDefault(true)
    BroadcastSessionHub.setIgnoringBatteryOptimizations(ignoringBatteryOpt)
  }

  fun shouldPromptBatteryOptimizationOnce(): Boolean {
    refreshOverlayPermission()
    if (BroadcastSessionHub.isIgnoringBatteryOptimizations.value) {
      return false
    }
    return !prefs.getBoolean(KEY_BATTERY_OPT_PROMPT_SHOWN, false)
  }

  fun markBatteryOptimizationPromptShown() {
    prefs.edit().putBoolean(KEY_BATTERY_OPT_PROMPT_SHOWN, true).apply()
  }

  fun setAudioStreamEnabled(enabled: Boolean) {
    BroadcastSessionHub.setAudioStreamEnabled(enabled)
  }

  /** Ayarlar > Yuzen kalem dugmesi: secim kaydedilir ve her yayinda gecerli olur. */
  fun setFloatingButtonHidden(hidden: Boolean) {
    prefs.edit().putBoolean(KEY_FLOATING_PEN_HIDDEN, hidden).apply()
    BroadcastSessionHub.setFloatingPenPreference(hidden)
    BroadcastSessionHub.setFloatingButtonHidden(hidden)
  }

  /** Ayarlar > Yazarken dusuk kare hizi suresi: kalem kalktiktan sonra goruntu bu kadar daha 12 karede kalir. */
  fun setInkingHoldMs(ms: Long) {
    prefs.edit().putLong(BroadcastSessionHub.KEY_INKING_HOLD_MS, ms).apply()
    BroadcastSessionHub.setInkingHoldMs(ms)
  }

  fun refreshNetworkIp() {
    val ip = networkDetector.detectLocalIpv4()
    BroadcastSessionHub.updateLocalIp(ip)
    BroadcastSessionHub.ensureLanServerStartedAsync()
  }

  fun openConnectionDiagnostics() {
    diagnosticsJob?.cancel()
    val app = getApplication<Application>()
    val runner = ConnectionDiagnosticsRunner(
      context = app,
      lanServer = BroadcastSessionHub.lanServer,
      okHttpClient = cloudBridgeClient.sharedOkHttpClient(),
    )
    _diagnosticsState.value = ConnectionDiagnosticsState(isRunning = true)
    diagnosticsJob = viewModelScope.launch {
      runner.runAll { updated ->
        _diagnosticsState.value = updated
      }
    }
  }

  fun closeConnectionDiagnostics() {
    diagnosticsJob?.cancel()
    diagnosticsJob = null
    _diagnosticsState.value = null
  }

  fun currentDiagnosticsReportText(): String {
    val state = _diagnosticsState.value ?: return ""
    return ConnectionDiagnosticsRunner.formatPlainTextReport(state)
  }

  fun openConnectBoardModal() {
    pairingJob?.cancel()
    BroadcastSessionHub.ensureLanServerStartedAsync()
    val ip = networkDetector.detectLocalIpv4()
    if (ip != null) {
      BroadcastSessionHub.updateLocalIp(ip)
    }
    _connectBoardModalState.value = ConnectBoardModalState(isOpen = true)
  }

  fun closeConnectBoardModal() {
    pairingJob?.cancel()
    _connectBoardModalState.value = ConnectBoardModalState(isOpen = false)
  }

  fun onInvalidQrScanned(message: String) {
    _connectBoardModalState.update { current ->
      if (current.isConnecting || current.isSuccess) {
        current
      } else {
        current.copy(
          statusOrErrorMessage = message,
          technicalDetailLine = null,
          infoMessage = null,
        )
      }
    }
  }

  fun submitBoardPairingCode(rawCode: String) {
    if (_connectBoardModalState.value.isConnecting) return
    pairingJob?.cancel()
    pairingJob = viewModelScope.launch {
      _connectBoardModalState.update {
        it.copy(
          isConnecting = true,
          isSuccess = false,
          farkliAgWarning = false,
          statusOrErrorMessage = null,
          technicalDetailLine = null,
          infoMessage = null,
          lastPairingInput = rawCode,
          browserFallbackLaunched = false,
          returnedFromBrowserFallback = false,
        )
      }

      when (val result = cloudBridgeClient.pairWithBoard(rawCode)) {
        is BoardPairingResult.Success -> {
          _connectBoardModalState.update {
            it.copy(
              isConnecting = false,
              isSuccess = true,
              farkliAgWarning = result.farkliAg,
              statusOrErrorMessage = null,
              technicalDetailLine = null,
              infoMessage = null,
            )
          }
          delay(1500L)
          _connectBoardModalState.update { it.copy(isOpen = false) }
        }
        is BoardPairingResult.InvalidQrCode -> {
          _connectBoardModalState.update {
            it.copy(
              isConnecting = false,
              isSuccess = false,
              statusOrErrorMessage = result.message,
              technicalDetailLine = null,
            )
          }
        }
        is BoardPairingResult.NoWifi -> {
          _connectBoardModalState.update {
            it.copy(
              isConnecting = false,
              isSuccess = false,
              statusOrErrorMessage = result.message,
              technicalDetailLine = null,
            )
          }
        }
        is BoardPairingResult.ServerError -> {
          _connectBoardModalState.update {
            it.copy(
              isConnecting = false,
              isSuccess = false,
              statusOrErrorMessage = result.message,
              technicalDetailLine = null,
            )
          }
        }
        is BoardPairingResult.Unreachable -> {
          // Automatic fallback to browser pairing when no HTTP response could be obtained
          val notice = "Uygulama siteye doğrudan ulaşamadı (${result.error.type.name} - ${result.error.type.shortLabel}). Tarayıcı üzerinden bağlanılıyor…"
          launchBrowserFallbackInternal(
            rawCode = rawCode,
            infoNotice = notice,
            technicalDetail = result.technicalDetail,
          )
        }
      }
    }
  }

  fun launchManualBrowserFallback(rawCode: String) {
    pairingJob?.cancel()
    pairingJob = viewModelScope.launch {
      _connectBoardModalState.update {
        it.copy(
          lastPairingInput = rawCode,
          isConnecting = false,
          isSuccess = false,
          statusOrErrorMessage = null,
        )
      }
      launchBrowserFallbackInternal(
        rawCode = rawCode,
        infoNotice = "Tarayıcı üzerinden bağlanılıyor…",
        technicalDetail = null,
      )
    }
  }

  fun onReturnedToForeground() {
    _connectBoardModalState.update { current ->
      if (current.isOpen && current.browserFallbackLaunched) {
        current.copy(returnedFromBrowserFallback = true)
      } else {
        current
      }
    }
  }

  private suspend fun launchBrowserFallbackInternal(
    rawCode: String,
    infoNotice: String,
    technicalDetail: String?,
  ) {
    val urlResult = cloudBridgeClient.buildFallbackLaunchUrlForCurrentTablet(rawCode)
    val fallbackUrl = urlResult.getOrElse { err ->
      _connectBoardModalState.update {
        it.copy(
          isConnecting = false,
          isSuccess = false,
          statusOrErrorMessage = err.message ?: "Tablet bir Wi-Fi ağına bağlı değil.",
          technicalDetailLine = technicalDetail,
          infoMessage = null,
          browserFallbackLaunched = false,
        )
      }
      return
    }

    _connectBoardModalState.update {
      it.copy(
        isConnecting = false,
        isSuccess = false,
        statusOrErrorMessage = null,
        technicalDetailLine = technicalDetail,
        infoMessage = infoNotice,
        lastPairingInput = rawCode,
        browserFallbackLaunched = true,
        returnedFromBrowserFallback = false,
      )
    }

    val app = getApplication<Application>()
    try {
      val intent = Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      app.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
      val state = BroadcastSessionHub.broadcastState.value
      val fallbackIp = state.localIp ?: "?"
      val fallbackPort = if (BroadcastSessionHub.lanServer.isRunning) {
        BroadcastSessionHub.lanServer.boundPort
      } else {
        state.port
      }
      _connectBoardModalState.update {
        it.copy(
          statusOrErrorMessage = "Tarayıcı açılamadı. Tahtaya IP adresini yazarak bağlanabilirsiniz: http://$fallbackIp:$fallbackPort",
          technicalDetailLine = technicalDetail,
          infoMessage = null,
          browserFallbackLaunched = false,
        )
      }
    } catch (_: Throwable) {
      val state = BroadcastSessionHub.broadcastState.value
      val fallbackIp = state.localIp ?: "?"
      val fallbackPort = if (BroadcastSessionHub.lanServer.isRunning) {
        BroadcastSessionHub.lanServer.boundPort
      } else {
        state.port
      }
      _connectBoardModalState.update {
        it.copy(
          statusOrErrorMessage = "Tarayıcı açılamadı. Tahtaya IP adresini yazarak bağlanabilirsiniz: http://$fallbackIp:$fallbackPort",
          technicalDetailLine = technicalDetail,
          infoMessage = null,
          browserFallbackLaunched = false,
        )
      }
    }
  }

  fun updateTabletName(newName: String) {
    cloudBridgeClient.updateTabletName(newName)
  }

  fun setRememberBoardsEnabled(enabled: Boolean) {
    cloudBridgeClient.setRememberBoardsEnabled(enabled)
  }

  fun resetRememberedBoards(onComplete: (() -> Unit)? = null) {
    cloudBridgeClient.resetRememberedBoards(onComplete)
  }

  fun selectTool(tool: DrawingTool) {
    BroadcastSessionHub.selectTool(tool)
  }

  fun selectColorHex(hex: String) {
    BroadcastSessionHub.selectColorHex(hex)
  }

  fun setStrokeScale(scale: Float) {
    BroadcastSessionHub.setStrokeScale(scale)
  }

  fun toggleEphemeralMode() {
    BroadcastSessionHub.setEphemeralMode(!brushSettings.value.isEphemeralMode)
  }

  fun setResolutionScalePercent(scalePercent: Int) {
    BroadcastSessionHub.setResolutionScalePercent(scalePercent)
  }

  fun setStreamFps(fps: Int) {
    BroadcastSessionHub.setStreamFps(fps)
  }

  fun setQualityPercent(qualityPercent: Int) {
    BroadcastSessionHub.setQualityPercent(qualityPercent)
  }

  fun applyStreamPreset(scalePercent: Int, fps: Int, qualityPercent: Int) {
    BroadcastSessionHub.updateStreamQuality(
      StreamQualityConfig(
        resolutionScalePercent = scalePercent,
        fps = fps,
        qualityPercent = qualityPercent,
      )
    )
  }

  fun cycleBackdropMode() {
    _stageState.update { current ->
      val next = when (current.backdropMode) {
        StageBackdropMode.STUDIO_GRID -> StageBackdropMode.DARK_SLATE
        StageBackdropMode.DARK_SLATE -> StageBackdropMode.WHITEBOARD
        StageBackdropMode.WHITEBOARD -> StageBackdropMode.STUDIO_GRID
      }
      current.copy(backdropMode = next)
    }
  }

  fun setImportedImageUri(uri: Uri?) {
    _stageState.update { it.copy(importedImageUri = uri) }
  }

  fun setControlPanelExpanded(expanded: Boolean) {
    _stageState.update { it.copy(isControlPanelExpanded = expanded) }
  }

  fun setColorPickerDialogOpen(open: Boolean) {
    _stageState.update { it.copy(isColorPickerDialogOpen = open) }
  }

  fun onStagePointerDown(normalizedPoint: NormalizedPoint, forceEraser: Boolean = false) {
    val brush = brushSettings.value
    if (forceEraser || brush.selectedTool == DrawingTool.ERASER) {
      activeTabletStrokeId?.let { id ->
        BroadcastSessionHub.syncEngine.finishStroke(id)
        activeTabletStrokeId = null
      }
      BroadcastSessionHub.syncEngine.eraseAt(normalizedPoint, onlyAuthor = StrokeAuthor.TABLET)
      return
    }
    startNewTabletStroke(normalizedPoint, brush)
  }

  fun onStagePointerMove(normalizedPoint: NormalizedPoint, forceEraser: Boolean = false) {
    val brush = brushSettings.value
    if (forceEraser || brush.selectedTool == DrawingTool.ERASER) {
      activeTabletStrokeId?.let { id ->
        BroadcastSessionHub.syncEngine.finishStroke(id)
        activeTabletStrokeId = null
      }
      BroadcastSessionHub.syncEngine.eraseAt(normalizedPoint, onlyAuthor = StrokeAuthor.TABLET)
      return
    }
    val strokeId = activeTabletStrokeId
    if (strokeId == null) {
      startNewTabletStroke(normalizedPoint, brush)
      return
    }
    BroadcastSessionHub.syncEngine.appendPoint(
      id = strokeId,
      point = normalizedPoint,
    )
  }

  fun onStagePointerUp() {
    val strokeId = activeTabletStrokeId ?: return
    BroadcastSessionHub.syncEngine.finishStroke(strokeId)
    activeTabletStrokeId = null
  }

  private fun startNewTabletStroke(normalizedPoint: NormalizedPoint, brush: SharedBrushSettings) {
    val strokeId = "t_${UUID.randomUUID().toString().take(8)}"
    activeTabletStrokeId = strokeId
    val normalizedWidth = (brush.strokeScale / 900f).coerceIn(0.002f, 0.04f)
    BroadcastSessionHub.syncEngine.startStroke(
      id = strokeId,
      author = StrokeAuthor.TABLET,
      tool = brush.selectedTool,
      colorHex = brush.selectedColorHex,
      normalizedWidth = normalizedWidth,
      startPoint = normalizedPoint,
      ephemeral = brush.isEphemeralMode,
    )
  }

  fun undoLastStroke() {
    BroadcastSessionHub.syncEngine.undoLastStroke(onlyAuthor = StrokeAuthor.TABLET)
  }

  fun clearAllStrokes() {
    BroadcastSessionHub.syncEngine.clearAll()
  }

  fun startBroadcastWithPermission(resultData: Intent) {
    val app = getApplication<Application>()
    BroadcastSessionHub.setStatus(BroadcastStatus.STARTING)
    val startIntent = ScreenBroadcastService.createStartIntent(app, resultData)
    ContextCompat.startForegroundService(app, startIntent)
    _stageState.update { it.copy(isControlPanelExpanded = false) }
  }

  fun onProjectionPermissionDenied(message: String) {
    if (BroadcastSessionHub.broadcastState.value.status == BroadcastStatus.PAUSED) {
      BroadcastSessionHub.setStatus(BroadcastStatus.PAUSED, message)
    } else {
      BroadcastSessionHub.setStatus(BroadcastStatus.READY, message)
    }
  }

  fun stopBroadcast() {
    val app = getApplication<Application>()
    ScreenBroadcastService.stopActiveBroadcast()
    runCatching { app.startService(ScreenBroadcastService.createStopIntent(app)) }
    BroadcastSessionHub.setStatus(BroadcastStatus.READY)
    _stageState.update { it.copy(isControlPanelExpanded = true) }
  }

  override fun onCleared() {
    runCatching {
      getApplication<Application>().contentResolver.unregisterContentObserver(
        accessibilitySettingsObserver
      )
    }
    networkDetector.stopMonitoring()
    super.onCleared()
  }

  companion object {
    private const val PREFS_NAME = "ekrancast_studio_prefs"
    private const val KEY_BATTERY_OPT_PROMPT_SHOWN = "battery_opt_prompt_shown"
    private const val KEY_FLOATING_PEN_HIDDEN = "floating_pen_hidden"
  }
}
