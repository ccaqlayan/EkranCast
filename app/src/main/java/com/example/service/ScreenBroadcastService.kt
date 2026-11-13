package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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
  private var isDisplayListenerRegistered = false
  private val mainHandler = Handler(Looper.getMainLooper())
  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  @Volatile
  private var isShuttingDown = false

  @Volatile
  private var currentStreamAddress: String = "LAN"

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

  override fun onBind(intent: Intent?): IBinder? = null

  @OptIn(FlowPreview::class)
  override fun onCreate() {
    super.onCreate()
    activeInstance = this
    BroadcastSessionHub.initCloudBridge(applicationContext)
    BroadcastSessionHub.setHasAudioRecordPermission(
      ContextCompat.checkSelfPermission(
        applicationContext,
        Manifest.permission.RECORD_AUDIO,
      ) == PackageManager.PERMISSION_GRANTED
    )
    createNotificationChannel()
    displayManager = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    networkDetector = NetworkAddressDetector(this)
    audioStreamEngine = InternalAudioStreamEngine(applicationContext)
    overlayManager = SystemOverlayManager(this).also { it.startObserving() }
    serviceScope.launch {
      BroadcastSessionHub.streamQuality
        .debounce(80L)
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
    // Safety net: whenever broadcast status transitions away from LIVE, ensure overlays are removed
    serviceScope.launch {
      BroadcastSessionHub.broadcastState
        .map { it.status }
        .distinctUntilChanged()
        .collect { status ->
          if (status != BroadcastStatus.LIVE) {
            overlayManager?.setAllowed(false)
            overlayManager?.detachOverlayWindows()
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

  private fun startBroadcastSession(permissionData: Intent) {
    isShuttingDown = false
    overlayManager?.setAllowed(false)
    BroadcastSessionHub.setFloatingButtonHidden(false)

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
      stopSelf()
      return
    }

    try {
      webRtcEngine?.stopAndRelease()

      val rtc = WebRtcBroadcastEngine(
        context = applicationContext,
        onProjectionStopped = {
          shutdownBroadcast()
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
    // 1. Authoritative gate & immediate overlay teardown on main thread (even if called again)
    overlayManager?.setAllowed(false)
    overlayManager?.detachOverlayWindows()

    if (isShuttingDown) return
    isShuttingDown = true
    if (activeInstance === this) {
      activeInstance = null
    }

    unregisterDisplayOrientationListener()

    // 2. Update status immediately so no observer sees LIVE during WebRTC teardown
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
  }

  override fun onDestroy() {
    if (activeInstance === this) {
      activeInstance = null
    }
    overlayManager?.setAllowed(false)
    overlayManager?.detachOverlayWindows()
    unregisterDisplayOrientationListener()
    audioStreamEngine?.stop()
    shutdownBroadcast()
    audioStreamEngine = null
    overlayManager?.release()
    overlayManager = null
    serviceScope.cancel()
    super.onDestroy()
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel = NotificationChannel(
        CHANNEL_ID,
        getString(R.string.notif_channel_name),
        NotificationManager.IMPORTANCE_LOW,
      ).apply {
        description = getString(R.string.notif_channel_desc)
        setShowBadge(false)
      }
      val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      manager.createNotificationChannel(channel)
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

  companion object {
    const val ACTION_START = "com.example.service.action.START_BROADCAST"
    const val ACTION_STOP = "com.example.service.action.STOP_BROADCAST"
    const val ACTION_SHOW_FLOATING_BUTTON = "com.example.service.action.SHOW_FLOATING_BUTTON"
    const val EXTRA_RESULT_DATA = "extra_projection_result_data"

    private const val CHANNEL_ID = "ekrancast_live_channel"
    private const val NOTIFICATION_ID = 4080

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
