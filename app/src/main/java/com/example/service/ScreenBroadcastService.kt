package com.example.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.example.MainActivity
import com.example.R
import com.example.data.BroadcastSessionHub
import com.example.data.NetworkAddressDetector
import com.example.model.BroadcastStatus
import com.example.model.WsProtocolMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class ScreenBroadcastService : Service() {

  private var webRtcEngine: WebRtcBroadcastEngine? = null
  private var audioStreamEngine: InternalAudioStreamEngine? = null
  private var networkDetector: NetworkAddressDetector? = null
  private var overlayManager: SystemOverlayManager? = null
  private var displayManager: DisplayManager? = null
  private var powerManager: PowerManager? = null
  private var keyguardManager: KeyguardManager? = null
  private var wifiManager: WifiManager? = null

  private var partialWakeLock: PowerManager.WakeLock? = null
  private var screenBrightWakeLock: PowerManager.WakeLock? = null
  private var wifiLock: WifiManager.WifiLock? = null

  private var isDisplayListenerRegistered = false
  private var isScreenStateReceiverRegistered = false
  private val mainHandler = Handler(Looper.getMainLooper())
  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  @Volatile
  private var isShuttingDown = false

  @Volatile
  private var currentStreamAddress: String = "LAN"

  @Volatile
  private var lastScreenOffElapsedMs: Long = 0L

  private val delayedOrientationRecheckRunnable = Runnable {
    if (!isShuttingDown) {
      webRtcEngine?.updateCaptureResolutionForOrientation()
      overlayManager?.onConfigurationChanged()
    }
  }

  private val displayListener = object : DisplayManager.DisplayListener {
    override fun onDisplayAdded(displayId: Int) = Unit
    override fun onDisplayRemoved(displayId: Int) = Unit
    override fun onDisplayChanged(displayId: Int) {
      if (displayId == Display.DEFAULT_DISPLAY) {
        handleOrientationOrDisplayChange()
      }
    }
  }

  private val screenStateReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
      when (intent?.action) {
        Intent.ACTION_SCREEN_OFF -> {
          lastScreenOffElapsedMs = SystemClock.elapsedRealtime()
          BroadcastSessionHub.setTabletScreenOn(false)
          overlayManager?.hideResumePromptOverlay()
        }
        Intent.ACTION_SCREEN_ON -> {
          BroadcastSessionHub.setTabletScreenOn(true)
          val currentStatus = BroadcastSessionHub.broadcastState.value.status
          if (currentStatus == BroadcastStatus.LIVE) {
            webRtcEngine?.updateCaptureResolutionForOrientation()
            webRtcEngine?.requestImmediateFrame()
          } else if (currentStatus == BroadcastStatus.PAUSED) {
            val isLocked = keyguardManager?.isKeyguardLocked == true
            if (!isLocked) {
              promptUserToResumeAfterUnlock()
            }
          }
        }
        Intent.ACTION_USER_PRESENT -> {
          BroadcastSessionHub.setTabletScreenOn(true)
          val currentStatus = BroadcastSessionHub.broadcastState.value.status
          if (currentStatus == BroadcastStatus.LIVE) {
            webRtcEngine?.updateCaptureResolutionForOrientation()
            webRtcEngine?.requestImmediateFrame()
          } else if (currentStatus == BroadcastStatus.PAUSED) {
            promptUserToResumeAfterUnlock()
          }
        }
      }
    }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  @OptIn(FlowPreview::class)
  override fun onCreate() {
    super.onCreate()
    com.example.data.AppLog.init(applicationContext)
    com.example.data.AppLog.i("yayin", "yayin servisi acildi")
    activeInstance = this
    BroadcastSessionHub.initCloudBridge(applicationContext)
    BroadcastSessionHub.loadStudioPreferences(applicationContext)
    BroadcastSessionHub.setHasAudioRecordPermission(
      ContextCompat.checkSelfPermission(
        applicationContext,
        Manifest.permission.RECORD_AUDIO,
      ) == PackageManager.PERMISSION_GRANTED
    )
    createNotificationChannel()
    displayManager = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
    keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
    wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    networkDetector = NetworkAddressDetector(this)
    InternalAudioStreamEngine.recoverVolumeIfNeeded(applicationContext)
    audioStreamEngine = InternalAudioStreamEngine(applicationContext)
    overlayManager = SystemOverlayManager(this).also { it.startObserving() }

    val initialInteractive = powerManager?.isInteractive ?: true
    BroadcastSessionHub.setTabletScreenOn(initialInteractive)
    registerScreenStateReceiver()

    serviceScope.launch {
      // Tahtada yazilirken kare hizi dusurulur, kalem kalkinca kullanicinin ayarina doner.
      combine(BroadcastSessionHub.streamQuality, BroadcastSessionHub.isBoardInking) { config, inking ->
        BroadcastSessionHub.effectiveStreamQuality(config, inking)
      }
        .distinctUntilChanged()
        .debounce(40L)
        .collect { config ->
          webRtcEngine?.applyStreamQualityConfig(config)
        }
    }
    serviceScope.launch {
      BroadcastSessionHub.isAudioStreamEnabled.collect { enabled ->
        syncAudioStreamEngineState(enabled)
      }
    }
    serviceScope.launch {
      BroadcastSessionHub.isFloatingButtonHidden.collect { hidden ->
        refreshLiveNotificationIfActive(isFloatingButtonHidden = hidden)
      }
    }
    // Safety net: whenever broadcast status transitions away from LIVE, ensure live overlays are removed
    serviceScope.launch {
      BroadcastSessionHub.broadcastState
        .map { it.status }
        .distinctUntilChanged()
        .collect { status ->
          if (status != BroadcastStatus.LIVE) {
            overlayManager?.setAllowed(false)
            releaseScreenBrightWakeLockSafely()
          } else {
            cancelResumeNotification()
            overlayManager?.hideResumePromptOverlay()
            syncFallbackScreenBrightWakeLock()
          }
        }
    }
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    activeInstance = this
    when (intent?.action) {
      ACTION_STOP -> {
        shutdownBroadcast()
        return START_NOT_STICKY
      }
      ACTION_SHOW_FLOATING_BUTTON -> {
        BroadcastSessionHub.setFloatingButtonHidden(false)
        refreshLiveNotificationIfActive(isFloatingButtonHidden = false)
        return START_NOT_STICKY
      }
      ACTION_START -> {
        val resultData = IntentCompat.getParcelableExtra(
          intent,
          EXTRA_RESULT_DATA,
          Intent::class.java,
        )
        if (resultData == null) {
          overlayManager?.setAllowed(false)
          overlayManager?.detachOverlayWindows()
          BroadcastSessionHub.setStatus(
            BroadcastStatus.ERROR,
            getString(R.string.error_projection_denied),
          )
          stopSelf()
          return START_NOT_STICKY
        }
        startBroadcastSession(resultData)
        return START_NOT_STICKY
      }
    }
    return START_NOT_STICKY
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    handleOrientationOrDisplayChange()
  }

  private fun handleOrientationOrDisplayChange() {
    if (isShuttingDown) return
    webRtcEngine?.updateCaptureResolutionForOrientation()
    overlayManager?.onConfigurationChanged()
    mainHandler.removeCallbacks(delayedOrientationRecheckRunnable)
    mainHandler.postDelayed(delayedOrientationRecheckRunnable, 150L)
  }

  private fun registerDisplayOrientationListener() {
    if (isDisplayListenerRegistered) return
    val dm = displayManager ?: (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager).also {
      displayManager = it
    }
    if (dm != null) {
      runCatching {
        dm.registerDisplayListener(displayListener, mainHandler)
        isDisplayListenerRegistered = true
      }
    }
  }

  private fun unregisterDisplayOrientationListener() {
    mainHandler.removeCallbacks(delayedOrientationRecheckRunnable)
    if (!isDisplayListenerRegistered) return
    isDisplayListenerRegistered = false
    runCatching {
      displayManager?.unregisterDisplayListener(displayListener)
    }
  }

  private fun registerScreenStateReceiver() {
    if (isScreenStateReceiverRegistered) return
    val filter = IntentFilter().apply {
      addAction(Intent.ACTION_SCREEN_OFF)
      addAction(Intent.ACTION_SCREEN_ON)
      addAction(Intent.ACTION_USER_PRESENT)
    }
    runCatching {
      ContextCompat.registerReceiver(
        this,
        screenStateReceiver,
        filter,
        ContextCompat.RECEIVER_NOT_EXPORTED,
      )
      isScreenStateReceiverRegistered = true
    }
  }

  private fun unregisterScreenStateReceiver() {
    if (!isScreenStateReceiverRegistered) return
    isScreenStateReceiverRegistered = false
    runCatching {
      unregisterReceiver(screenStateReceiver)
    }
  }

  @SuppressLint("WakelockTimeout")
  private fun acquireConnectionLocks() {
    runCatching {
      val pm = powerManager ?: (getSystemService(Context.POWER_SERVICE) as? PowerManager).also {
        powerManager = it
      }
      if (pm != null) {
        val wl = partialWakeLock ?: pm.newWakeLock(
          PowerManager.PARTIAL_WAKE_LOCK,
          WAKE_LOCK_TAG,
        ).apply {
          setReferenceCounted(false)
          partialWakeLock = this
        }
        if (!wl.isHeld) {
          wl.acquire()
        }
      }
    }

    runCatching {
      val wm = wifiManager ?: (applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager).also {
        wifiManager = it
      }
      if (wm != null) {
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
          @Suppress("DEPRECATION")
          WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        val lock = wifiLock ?: wm.createWifiLock(mode, WAKE_LOCK_TAG).apply {
          setReferenceCounted(false)
          wifiLock = this
        }
        if (!lock.isHeld) {
          lock.acquire()
        }
      }
    }
  }

  /**
   * Fallback keep-screen-on WakeLock used ONLY when neither overlay permission nor accessibility
   * overlay is available to attach the 1x1 FLAG_KEEP_SCREEN_ON window.
   */
  @Suppress("DEPRECATION")
  @SuppressLint("WakelockTimeout")
  private fun syncFallbackScreenBrightWakeLock() {
    val isLive = BroadcastSessionHub.broadcastState.value.status == BroadcastStatus.LIVE
    val hasOverlayKeepScreenOn = overlayManager?.isKeepScreenOnWindowAttached == true
    if (!isLive || hasOverlayKeepScreenOn) {
      releaseScreenBrightWakeLockSafely()
      return
    }
    runCatching {
      val pm = powerManager ?: (getSystemService(Context.POWER_SERVICE) as? PowerManager).also {
        powerManager = it
      }
      if (pm != null) {
        val lock = screenBrightWakeLock ?: pm.newWakeLock(
          PowerManager.SCREEN_BRIGHT_WAKE_LOCK,
          SCREEN_BRIGHT_WAKE_LOCK_TAG,
        ).apply {
          setReferenceCounted(false)
          screenBrightWakeLock = this
        }
        if (!lock.isHeld) {
          lock.acquire()
        }
      }
    }
  }

  private fun releaseScreenBrightWakeLockSafely() {
    try {
      val lock = screenBrightWakeLock
      if (lock != null && lock.isHeld) {
        lock.release()
      }
    } catch (_: Throwable) {
    } finally {
      screenBrightWakeLock = null
    }
  }

  private fun releaseAllLocksSafely() {
    releaseScreenBrightWakeLockSafely()
    try {
      val pLock = partialWakeLock
      if (pLock != null && pLock.isHeld) {
        pLock.release()
      }
    } catch (_: Throwable) {
    } finally {
      partialWakeLock = null
    }

    try {
      val wLock = wifiLock
      if (wLock != null && wLock.isHeld) {
        wLock.release()
      }
    } catch (_: Throwable) {
    } finally {
      wifiLock = null
    }
  }

  private fun startBroadcastSession(permissionData: Intent) {
    isShuttingDown = false
    cancelResumeNotification()
    overlayManager?.hideResumePromptOverlay()
    overlayManager?.setAllowed(false)
    // Yuzen kalem dugmesi ayara gore gelir (varsayilan kapali); sil dugmesi acik gelir.
    BroadcastSessionHub.resetFloatingButtonsForNewBroadcast()
    BroadcastSessionHub.setTabletScreenOn(powerManager?.isInteractive ?: true)

    acquireConnectionLocks()

    val ip = networkDetector?.detectLocalIpv4()
    BroadcastSessionHub.updateLocalIp(ip)

    val initialUrl = ip?.let { "http://$it:${BroadcastSessionHub.broadcastState.value.port}" } ?: "LAN"
    currentStreamAddress = initialUrl

    // Must promote to Foreground Service with MEDIA_PROJECTION type BEFORE starting MediaProjection
    val notification = buildLiveNotification(
      streamAddress = initialUrl,
      isFloatingButtonHidden = false,
    )
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ServiceCompat.startForeground(
          this,
          NOTIFICATION_ID,
          notification,
          ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
        )
      } else {
        startForeground(NOTIFICATION_ID, notification)
      }
    } catch (t: Throwable) {
      overlayManager?.setAllowed(false)
      overlayManager?.detachOverlayWindows()
      BroadcastSessionHub.setStatus(
        BroadcastStatus.ERROR,
        t.localizedMessage ?: "Ön plan yayın servisi başlatılamadı",
      )
      releaseAllLocksSafely()
      stopSelf()
      return
    }

    try {
      webRtcEngine?.stopAndRelease()

      val rtc = WebRtcBroadcastEngine(
        context = applicationContext,
        onProjectionStopped = {
          handleMediaProjectionStoppedBySystem()
        },
      )
      rtc.startCapture(permissionData)
      webRtcEngine = rtc

      registerDisplayOrientationListener()

      val boundPort = BroadcastSessionHub.lanServer.ensureStarted(preferredPort = 8080)
      BroadcastSessionHub.lanServer.attachSignalingBridge(rtc)

      val finalUrl = ip?.let { "http://$it:$boundPort" } ?: "Port :$boundPort"
      currentStreamAddress = finalUrl
      val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      manager.notify(
        NOTIFICATION_ID,
        buildLiveNotification(
          streamAddress = finalUrl,
          isFloatingButtonHidden = BroadcastSessionHub.isFloatingButtonHidden.value,
        ),
      )

      BroadcastSessionHub.setStatus(BroadcastStatus.LIVE)
      overlayManager?.setAllowed(true)
      syncFallbackScreenBrightWakeLock()
      syncAudioStreamEngineState(BroadcastSessionHub.isAudioStreamEnabled.value)
    } catch (t: Throwable) {
      overlayManager?.setAllowed(false)
      overlayManager?.detachOverlayWindows()
      BroadcastSessionHub.setStatus(
        BroadcastStatus.ERROR,
        t.localizedMessage ?: "Yayın başlatılırken hata oluştu",
      )
      shutdownBroadcast(resetToReady = false)
    }
  }

  /**
   * Distinguishes between:
   * 1. Android 15+ system-stopping MediaProjection because the screen turned off or device locked ->
   *    Keep signaling (`LanSignalingServer`, `CloudBridgeClient`) and `ScreenBroadcastService` alive,
   *    transition to `BroadcastStatus.PAUSED`, and prompt to resume upon unlock.
   * 2. User-initiated stop from the system status bar chip while the screen is interactive and unlocked ->
   *    Full shutdown (`shutdownBroadcast()`).
   */
  private fun handleMediaProjectionStoppedBySystem() {
    if (isShuttingDown) return
    if (isDeviceLockedOrScreenOff()) {
      pauseBroadcastOnSystemLock()
      return
    }
    // On some devices MediaProjection.Callback.onStop fires a few milliseconds before
    // PowerManager.isInteractive flips to false or ACTION_SCREEN_OFF is delivered.
    mainHandler.postDelayed({
      if (isShuttingDown) return@postDelayed
      if (isDeviceLockedOrScreenOff()) {
        pauseBroadcastOnSystemLock()
      } else {
        shutdownBroadcast(resetToReady = true)
      }
    }, 140L)
  }

  private fun isDeviceLockedOrScreenOff(): Boolean {
    val isScreenOffInHub = !BroadcastSessionHub.isTabletScreenOn.value
    val isInteractive = powerManager?.isInteractive ?: true
    val isKeyguardLocked = keyguardManager?.isKeyguardLocked == true
    val recentScreenOff = (SystemClock.elapsedRealtime() - lastScreenOffElapsedMs) in 0..2000L
    return isScreenOffInHub || !isInteractive || isKeyguardLocked || recentScreenOff
  }

  private fun pauseBroadcastOnSystemLock() {
    if (isShuttingDown) return
    val currentStatus = BroadcastSessionHub.broadcastState.value.status
    if (currentStatus != BroadcastStatus.LIVE && currentStatus != BroadcastStatus.STARTING) {
      return
    }

    // Keep PARTIAL_WAKE_LOCK, WifiLock, LanSignalingServer, and CloudBridgeClient ALIVE!
    acquireConnectionLocks()

    // Stop live overlays & fallback screen bright lock while paused
    overlayManager?.setAllowed(false)
    releaseScreenBrightWakeLockSafely()
    unregisterDisplayOrientationListener()

    // Stop capture engines only (viewers stay connected on LanSignalingServer & CloudBridgeClient)
    audioStreamEngine?.stop()
    BroadcastSessionHub.lanServer.attachSignalingBridge(null)
    webRtcEngine?.stopAndRelease()
    webRtcEngine = null

    BroadcastSessionHub.setStatus(BroadcastStatus.PAUSED)

    runCatching {
      val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      manager.notify(NOTIFICATION_ID, buildPausedNotification())
    }
  }

  private fun promptUserToResumeAfterUnlock() {
    if (isShuttingDown || BroadcastSessionHub.broadcastState.value.status != BroadcastStatus.PAUSED) {
      return
    }

    // 1. Update foreground service notification and post high-priority full-screen resume notification
    runCatching {
      val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      manager.notify(NOTIFICATION_ID, buildPausedNotification())
      manager.notify(RESUME_NOTIFICATION_ID, buildResumeUnlockNotification())
    }

    // 2. If user is outside the app and overlay/accessibility is available, show prominent overlay card
    // 2. Uygulama arkadaysa dogrudan one getir; ekran paylasma onayi kendiliginden acilir (tek dokunus).
    //    Sistem arka plandan acmayi engellerse 2 sn sonra yedek olarak "Yayini Surdur" karti gosterilir.
    if (!BroadcastSessionHub.isAppInForeground.value) {
      launchResumeBroadcastActivity()
      mainHandler.postDelayed({
        val stillPaused = BroadcastSessionHub.broadcastState.value.status == BroadcastStatus.PAUSED
        if (!isShuttingDown && stillPaused && !BroadcastSessionHub.isAppInForeground.value) {
          overlayManager?.showResumePromptOverlay(
            onResume = {
              launchResumeBroadcastActivity()
            },
            onStop = {
              shutdownBroadcast(resetToReady = true)
            },
          )
        }
      }, 2000L)
    }
  }

  private fun launchResumeBroadcastActivity() {
    runCatching {
      val resumeIntent = MainActivity.createResumeBroadcastIntent(this).apply {
        addFlags(
          Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_SINGLE_TOP or
            Intent.FLAG_ACTIVITY_CLEAR_TOP
        )
      }
      startActivity(resumeIntent)
    }
  }

  private fun cancelResumeNotification() {
    runCatching {
      val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      manager.cancel(RESUME_NOTIFICATION_ID)
    }
  }

  private fun refreshLiveNotificationIfActive(isFloatingButtonHidden: Boolean) {
    if (isShuttingDown || BroadcastSessionHub.broadcastState.value.status != BroadcastStatus.LIVE) {
      return
    }
    runCatching {
      val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      manager.notify(
        NOTIFICATION_ID,
        buildLiveNotification(
          streamAddress = currentStreamAddress,
          isFloatingButtonHidden = isFloatingButtonHidden,
        ),
      )
    }
  }

  private fun syncAudioStreamEngineState(enabled: Boolean) {
    if (isShuttingDown || !enabled || webRtcEngine == null) {
      audioStreamEngine?.stop()
      return
    }
    val hasPerm = ContextCompat.checkSelfPermission(
      applicationContext,
      Manifest.permission.RECORD_AUDIO,
    ) == PackageManager.PERMISSION_GRANTED
    BroadcastSessionHub.setHasAudioRecordPermission(hasPerm)
    if (!hasPerm) {
      audioStreamEngine?.stop()
      BroadcastSessionHub.setAudioStreamEnabled(false)
      BroadcastSessionHub.lanServer.broadcastAudioStatus(
        WsProtocolMessage.AudioStreamStatus(enabled = false, reason = "permission_required")
      )
      return
    }

    audioStreamEngine?.start(
      mediaProjectionProvider = { webRtcEngine?.getActiveMediaProjection() },
      onAudioFrame = { frame ->
        BroadcastSessionHub.lanServer.broadcastAudioFrame(frame)
      },
      onFailure = { reason ->
        serviceScope.launch {
          BroadcastSessionHub.setAudioStreamEnabled(false)
          BroadcastSessionHub.lanServer.broadcastAudioStatus(
            WsProtocolMessage.AudioStreamStatus(enabled = false, reason = reason)
          )
        }
      },
    )
  }

  private fun shutdownBroadcast(resetToReady: Boolean = true) {
    try {
      // 1. Authoritative gate & immediate overlay teardown on main thread (even if called again)
      overlayManager?.hideResumePromptOverlay()
      overlayManager?.setAllowed(false)
      overlayManager?.detachOverlayWindows()
      cancelResumeNotification()

      if (isShuttingDown) return
      isShuttingDown = true
      if (activeInstance === this) {
        activeInstance = null
      }

      unregisterDisplayOrientationListener()

      // 2. Update status immediately so no observer sees LIVE or PAUSED during WebRTC teardown
      BroadcastSessionHub.setAudioStreamEnabled(false)
      if (resetToReady) {
        BroadcastSessionHub.setStatus(BroadcastStatus.READY)
      }

      audioStreamEngine?.stop()

      BroadcastSessionHub.lanServer.attachSignalingBridge(null)

      webRtcEngine?.stopAndRelease()
      webRtcEngine = null

      // 3. Final safety check after WebRTC teardown
      overlayManager?.setAllowed(false)
      overlayManager?.detachOverlayWindows()

      runCatching {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
      }
      stopSelf()
    } finally {
      releaseAllLocksSafely()
    }
  }

  override fun onDestroy() {
    try {
      if (activeInstance === this) {
        activeInstance = null
      }
      unregisterScreenStateReceiver()
      overlayManager?.hideResumePromptOverlay()
      overlayManager?.setAllowed(false)
      overlayManager?.detachOverlayWindows()
      unregisterDisplayOrientationListener()
      audioStreamEngine?.stop()
      shutdownBroadcast()
      audioStreamEngine = null
      overlayManager?.release()
      overlayManager = null
      serviceScope.cancel()
    } finally {
      releaseAllLocksSafely()
      super.onDestroy()
    }
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

      val liveChannel = NotificationChannel(
        CHANNEL_ID,
        getString(R.string.notif_channel_name),
        NotificationManager.IMPORTANCE_LOW,
      ).apply {
        description = getString(R.string.notif_channel_desc)
        setShowBadge(false)
      }
      manager.createNotificationChannel(liveChannel)

      val resumeChannel = NotificationChannel(
        CHANNEL_RESUME_ID,
        getString(R.string.notif_resume_channel_name),
        NotificationManager.IMPORTANCE_HIGH,
      ).apply {
        description = getString(R.string.notif_resume_channel_desc)
        setShowBadge(true)
      }
      manager.createNotificationChannel(resumeChannel)
    }
  }

  private fun buildLiveNotification(
    streamAddress: String,
    isFloatingButtonHidden: Boolean,
  ): Notification {
    val openIntent = Intent(this, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val openPendingIntent = PendingIntent.getActivity(
      this,
      100,
      openIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    val stopIntent = Intent(this, ScreenBroadcastService::class.java).apply {
      action = ACTION_STOP
    }
    val stopPendingIntent = PendingIntent.getService(
      this,
      101,
      stopIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    val builder = NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(android.R.drawable.ic_menu_share)
      .setContentTitle(getString(R.string.notif_title_live))
      .setContentText(getString(R.string.notif_body_live, streamAddress))
      .setContentIntent(openPendingIntent)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .addAction(
        android.R.drawable.ic_media_pause,
        getString(R.string.notif_action_stop),
        stopPendingIntent,
      )

    if (isFloatingButtonHidden) {
      val showButtonIntent = Intent(this, ScreenBroadcastService::class.java).apply {
        action = ACTION_SHOW_FLOATING_BUTTON
      }
      val showButtonPendingIntent = PendingIntent.getService(
        this,
        102,
        showButtonIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
      builder.addAction(
        android.R.drawable.ic_menu_edit,
        getString(R.string.notif_action_show_floating_button),
        showButtonPendingIntent,
      )
    }

    return builder.build()
  }

  private fun buildPausedNotification(): Notification {
    val resumeIntent = MainActivity.createResumeBroadcastIntent(this)
    val resumePendingIntent = PendingIntent.getActivity(
      this,
      103,
      resumeIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    val stopIntent = Intent(this, ScreenBroadcastService::class.java).apply {
      action = ACTION_STOP
    }
    val stopPendingIntent = PendingIntent.getService(
      this,
      101,
      stopIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(android.R.drawable.ic_media_play)
      .setContentTitle(getString(R.string.notif_title_paused))
      .setContentText(getString(R.string.notif_body_paused))
      .setContentIntent(resumePendingIntent)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .addAction(
        android.R.drawable.ic_media_play,
        getString(R.string.notif_action_resume),
        resumePendingIntent,
      )
      .addAction(
        android.R.drawable.ic_media_pause,
        getString(R.string.notif_action_stop),
        stopPendingIntent,
      )
      .build()
  }

  private fun buildResumeUnlockNotification(): Notification {
    val resumeIntent = MainActivity.createResumeBroadcastIntent(this)
    val resumePendingIntent = PendingIntent.getActivity(
      this,
      104,
      resumeIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    val stopIntent = Intent(this, ScreenBroadcastService::class.java).apply {
      action = ACTION_STOP
    }
    val stopPendingIntent = PendingIntent.getService(
      this,
      101,
      stopIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    return NotificationCompat.Builder(this, CHANNEL_RESUME_ID)
      .setSmallIcon(android.R.drawable.ic_media_play)
      .setContentTitle(getString(R.string.notif_title_paused))
      .setContentText(getString(R.string.notif_body_paused))
      .setPriority(NotificationCompat.PRIORITY_HIGH)
      .setCategory(NotificationCompat.CATEGORY_CALL)
      .setAutoCancel(true)
      .setContentIntent(resumePendingIntent)
      .setFullScreenIntent(resumePendingIntent, true)
      .addAction(
        android.R.drawable.ic_media_play,
        getString(R.string.notif_action_resume),
        resumePendingIntent,
      )
      .addAction(
        android.R.drawable.ic_media_pause,
        getString(R.string.notif_action_stop),
        stopPendingIntent,
      )
      .build()
  }

  companion object {
    const val ACTION_START = "com.example.service.action.START_BROADCAST"
    const val ACTION_STOP = "com.example.service.action.STOP_BROADCAST"
    const val ACTION_SHOW_FLOATING_BUTTON = "com.example.service.action.SHOW_FLOATING_BUTTON"
    const val EXTRA_RESULT_DATA = "extra_projection_result_data"

    private const val CHANNEL_ID = "ekrancast_live_channel"
    private const val CHANNEL_RESUME_ID = "ekrancast_resume_channel"
    private const val NOTIFICATION_ID = 4080
    private const val RESUME_NOTIFICATION_ID = 4081

    private const val WAKE_LOCK_TAG = "EkranCast:yayin"
    private const val SCREEN_BRIGHT_WAKE_LOCK_TAG = "EkranCast:screen_bright"

    @Volatile
    private var activeInstance: ScreenBroadcastService? = null

    fun stopActiveBroadcast() {
      val instance = activeInstance
      if (instance != null) {
        instance.serviceScope.launch {
          instance.shutdownBroadcast(resetToReady = true)
        }
      } else {
        BroadcastSessionHub.setStatus(BroadcastStatus.READY)
      }
    }

    fun createStartIntent(context: Context, resultData: Intent): Intent {
      return Intent(context, ScreenBroadcastService::class.java).apply {
        action = ACTION_START
        putExtra(EXTRA_RESULT_DATA, resultData)
      }
    }

    fun createStopIntent(context: Context): Intent {
      return Intent(context, ScreenBroadcastService::class.java).apply {
        action = ACTION_STOP
      }
    }
  }
}
