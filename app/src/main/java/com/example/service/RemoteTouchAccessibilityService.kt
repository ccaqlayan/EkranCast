package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.annotation.RequiresApi
import com.example.data.BroadcastSessionHub
import com.example.model.NormalizedPoint
import com.example.model.SystemNavKey
import com.example.model.TouchStreamPhase
import kotlin.math.roundToInt

class RemoteTouchAccessibilityService : AccessibilityService() {

  private val mainHandler = Handler(Looper.getMainLooper())

  // Real-time continuous touch streaming state (accessed on Main Thread)
  private var activeContinuedStroke: GestureDescription.StrokeDescription? = null
  private var isStreamSegmentInFlight = false
  private var streamLastX = 0f
  private var streamLastY = 0f
  private val streamPointQueue = ArrayDeque<Pair<Float, Float>>()
  private var streamEndRequested = false
  private var pendingNewStrokeStart: Pair<Pair<Float, Float>, Pair<Float, Float>>? = null

  // Android 7 (API 24-25): kesintisiz hareket yok; noktalar biriktirilir, parmak kalkinca tek kaydirma gonderilir.
  private val legacyStreamPoints = ArrayList<NormalizedPoint>()
  private var legacyStreamStartedAtMs = 0L

  override fun onCreate() {
    super.onCreate()
    activeInstance = this
    BroadcastSessionHub.setAccessibilityEnabled(true)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    activeInstance = this
    BroadcastSessionHub.setAccessibilityEnabled(true)
    return START_STICKY
  }

  override fun onServiceConnected() {
    super.onServiceConnected()
    activeInstance = this
    runCatching {
      val info = serviceInfo ?: AccessibilityServiceInfo()
      info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
        AccessibilityEvent.TYPE_VIEW_CLICKED
      info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
      info.flags = info.flags or AccessibilityServiceInfo.DEFAULT
      info.notificationTimeout = 50L
      serviceInfo = info
    }
    BroadcastSessionHub.setAccessibilityEnabled(true)
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    if (activeInstance == null) {
      activeInstance = this
      BroadcastSessionHub.setAccessibilityEnabled(true)
    }
  }

  override fun onInterrupt() = Unit

  override fun onTaskRemoved(rootIntent: Intent?) {
    activeInstance = this
    BroadcastSessionHub.setAccessibilityEnabled(true)
    super.onTaskRemoved(rootIntent)
  }

  override fun onUnbind(intent: Intent?): Boolean {
    if (activeInstance === this) {
      activeInstance = null
    }
    BroadcastSessionHub.setAccessibilityEnabled(isServiceEnabled(applicationContext))
    return super.onUnbind(intent)
  }

  override fun onDestroy() {
    if (activeInstance === this) {
      activeInstance = null
    }
    BroadcastSessionHub.setAccessibilityEnabled(isServiceEnabled(applicationContext))
    super.onDestroy()
  }

  fun performTap(point: NormalizedPoint): Boolean {
    val (screenW, screenH) = queryPhysicalScreenSize()
    val x = (point.x.coerceIn(0.001f, 0.999f) * screenW).roundToInt().toFloat()
    val y = (point.y.coerceIn(0.001f, 0.999f) * screenH).roundToInt().toFloat()

    val path = Path().apply { moveTo(x, y) }
    val stroke = GestureDescription.StrokeDescription(path, 0L, TAP_DURATION_MS)
    val gesture = GestureDescription.Builder().addStroke(stroke).build()
    return dispatchOnMainThread(gesture)
  }

  fun performLongPress(point: NormalizedPoint): Boolean {
    val (screenW, screenH) = queryPhysicalScreenSize()
    val x = (point.x.coerceIn(0.001f, 0.999f) * screenW).roundToInt().toFloat()
    val y = (point.y.coerceIn(0.001f, 0.999f) * screenH).roundToInt().toFloat()

    val path = Path().apply { moveTo(x, y) }
    val stroke = GestureDescription.StrokeDescription(path, 0L, LONG_PRESS_DURATION_MS)
    val gesture = GestureDescription.Builder().addStroke(stroke).build()
    return dispatchOnMainThread(gesture)
  }

  fun performSwipe(points: List<NormalizedPoint>, durationMs: Long): Boolean {
    if (points.size < 2) return false
    val (screenW, screenH) = queryPhysicalScreenSize()

    val path = Path()
    val first = points.first()
    path.moveTo(
      (first.x.coerceIn(0.001f, 0.999f) * screenW).roundToInt().toFloat(),
      (first.y.coerceIn(0.001f, 0.999f) * screenH).roundToInt().toFloat(),
    )
    for (i in 1 until points.size) {
      val pt = points[i]
      path.lineTo(
        (pt.x.coerceIn(0.001f, 0.999f) * screenW).roundToInt().toFloat(),
        (pt.y.coerceIn(0.001f, 0.999f) * screenH).roundToInt().toFloat(),
      )
    }

    val safeDuration = durationMs.coerceIn(45L, 1200L)
    val stroke = GestureDescription.StrokeDescription(path, 0L, safeDuration)
    val gesture = GestureDescription.Builder().addStroke(stroke).build()
    return dispatchOnMainThread(gesture)
  }

  /**
   * Real-time continuous touch streaming using Android 8.0+ StrokeDescription(willContinue = true)
   * and continueStroke(...) with a lossless waypoint queue and exact PathMeasure endpoint alignment
   * so multi-direction gestures (such as checkmarks, handwriting, and curves) never trigger
   * MotionEvent.ACTION_CANCEL or lose sharp corner vertices.
   */
  fun performTouchStream(
    phase: TouchStreamPhase,
    point: NormalizedPoint,
    startPoint: NormalizedPoint?,
  ): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      performContinuousTouchStream(phase, point, startPoint)
    } else {
      performLegacyTouchStream(phase, point, startPoint)
    }
  }

  private fun performLegacyTouchStream(
    phase: TouchStreamPhase,
    point: NormalizedPoint,
    startPoint: NormalizedPoint?,
  ): Boolean {
    val action = Runnable {
      when (phase) {
        TouchStreamPhase.START -> {
          legacyStreamPoints.clear()
          legacyStreamStartedAtMs = SystemClock.uptimeMillis()
          startPoint?.let { legacyStreamPoints.add(it) }
          legacyStreamPoints.add(point)
        }
        TouchStreamPhase.MOVE -> {
          if (legacyStreamPoints.size < LEGACY_STREAM_MAX_POINTS) legacyStreamPoints.add(point)
        }
        TouchStreamPhase.END -> {
          legacyStreamPoints.add(point)
          val points = legacyStreamPoints.toList()
          legacyStreamPoints.clear()
          val elapsed = SystemClock.uptimeMillis() - legacyStreamStartedAtMs
          if (points.size >= 2) {
            performSwipe(points, elapsed)
          } else {
            performTap(points.first())
          }
        }
      }
    }
    if (Looper.myLooper() == Looper.getMainLooper()) action.run() else mainHandler.post(action)
    return true
  }

  @RequiresApi(Build.VERSION_CODES.O)
  private fun performContinuousTouchStream(
    phase: TouchStreamPhase,
    point: NormalizedPoint,
    startPoint: NormalizedPoint?,
  ): Boolean {
    val (screenW, screenH) = queryPhysicalScreenSize()
    val targetX = (point.x.coerceIn(0.002f, 0.998f) * screenW).roundToInt().toFloat()
    val targetY = (point.y.coerceIn(0.002f, 0.998f) * screenH).roundToInt().toFloat()
    val initialX = startPoint?.let { (it.x.coerceIn(0.002f, 0.998f) * screenW).roundToInt().toFloat() } ?: targetX
    val initialY = startPoint?.let { (it.y.coerceIn(0.002f, 0.998f) * screenH).roundToInt().toFloat() } ?: targetY

    val action = Runnable {
      when (phase) {
        TouchStreamPhase.START -> {
          if (isStreamSegmentInFlight || activeContinuedStroke != null) {
            // Cleanly finish the previous stroke first, then immediately start the new one
            pendingNewStrokeStart = (initialX to initialY) to (targetX to targetY)
            streamEndRequested = true
            if (!isStreamSegmentInFlight && activeContinuedStroke != null) {
              dispatchNextContinuousSegment(screenW)
            }
          } else {
            pendingNewStrokeStart = null
            beginFreshContinuousStroke(initialX, initialY, targetX, targetY, screenW)
          }
        }
        TouchStreamPhase.MOVE -> {
          if (pendingNewStrokeStart != null) {
            val startPair = pendingNewStrokeStart!!.first
            pendingNewStrokeStart = startPair to (targetX to targetY)
          } else {
            enqueueStreamWaypoint(targetX, targetY)
            streamEndRequested = false
            if (!isStreamSegmentInFlight) {
              dispatchNextContinuousSegment(screenW)
            }
          }
        }
        TouchStreamPhase.END -> {
          if (pendingNewStrokeStart != null) {
            val (sPt, mPt) = pendingNewStrokeStart!!
            pendingNewStrokeStart = null
            beginFreshContinuousStroke(sPt.first, sPt.second, mPt.first, mPt.second, screenW)
          }
          enqueueStreamWaypoint(targetX, targetY)
          streamEndRequested = true
          if (!isStreamSegmentInFlight) {
            dispatchNextContinuousSegment(screenW)
          }
        }
      }
    }

    if (Looper.myLooper() == Looper.getMainLooper()) {
      action.run()
    } else {
      mainHandler.post(action)
    }
    return true
  }

  @RequiresApi(Build.VERSION_CODES.O)
  private fun beginFreshContinuousStroke(
    initialX: Float,
    initialY: Float,
    targetX: Float,
    targetY: Float,
    screenW: Float,
  ) {
    activeContinuedStroke = null
    isStreamSegmentInFlight = false
    streamEndRequested = false
    streamPointQueue.clear()
    streamLastX = initialX
    streamLastY = initialY
    enqueueStreamWaypoint(targetX, targetY)
    dispatchNextContinuousSegment(screenW)
  }

  private fun enqueueStreamWaypoint(x: Float, y: Float) {
    val refX = if (streamPointQueue.isEmpty()) streamLastX else streamPointQueue.last().first
    val refY = if (streamPointQueue.isEmpty()) streamLastY else streamPointQueue.last().second
    val dx = x - refX
    val dy = y - refY
    if ((dx * dx + dy * dy) >= 1.0f) {
      streamPointQueue.addLast(x to y)
    }
  }

  @RequiresApi(Build.VERSION_CODES.O)
  private fun dispatchNextContinuousSegment(screenW: Float) {
    if (isStreamSegmentInFlight) return

    // If finger is still held down (no END yet) and no new movement points have arrived (e.g., pausing
    // at the sharp corner of a checkmark), do NOT dispatch a zero-length path! Android's
    // MotionEventInjector keeps the touch DOWN in mOpenGesturesInProgress until the next MOVE or END.
    if (streamPointQueue.isEmpty() && !streamEndRequested) {
      return
    }

    val startX = streamLastX
    val startY = streamLastY

    var endX = startX
    var endY = startY
    var hasValidEnd = false
    var baseDx = 0f
    var baseDy = 0f

    // Coalesce nearly-collinear points for low latency, but ALWAYS stop at any sharp turn/corner
    // (such as the bottom vertex of a checkmark ✓) so each straight segment is a pure 2-point line
    // and every corner vertex is visited accurately.
    while (streamPointQueue.isNotEmpty()) {
      val (nx, ny) = streamPointQueue.first()
      val stepDx = nx - endX
      val stepDy = ny - endY
      val stepLenSq = stepDx * stepDx + stepDy * stepDy
      if (stepLenSq < 1.0f) {
        streamPointQueue.removeFirst()
        continue
      }
      if (!hasValidEnd) {
        streamPointQueue.removeFirst()
        endX = nx
        endY = ny
        baseDx = nx - startX
        baseDy = ny - startY
        hasValidEnd = true
      } else {
        val baseLenSq = baseDx * baseDx + baseDy * baseDy
        val dot = baseDx * stepDx + baseDy * stepDy
        // cos^2(25 deg) ≈ 0.82: if direction changes by more than ~25 degrees, stop at the corner vertex!
        if (dot > 0f && (dot * dot) >= 0.82f * baseLenSq * stepLenSq) {
          streamPointQueue.removeFirst()
          endX = nx
          endY = ny
          baseDx = endX - startX
          baseDy = endY - startY
        } else {
          break
        }
      }
    }

    val willContinue = !streamEndRequested || streamPointQueue.isNotEmpty()
    if (!willContinue) {
      // CRITICAL: Consume streamEndRequested immediately so onCompleted NEVER loops after stroke completion!
      streamEndRequested = false
    }

    if (!hasValidEnd) {
      if (!willContinue) {
        // If there is no open continued stroke, the finger is already up — nothing to dispatch
        if (activeContinuedStroke == null) {
          return
        }
        // Release in place at the exact current coordinate without shifting X or Y
        endX = startX
        endY = startY
      } else {
        return
      }
    }

    val path = Path().apply {
      moveTo(startX, startY)
      lineTo(endX, endY)
    }

    // Compute exact rounded endpoint as evaluated by Android's internal PathMeasure so the next
    // segment's moveTo(streamLastX, streamLastY) is 100% identical to MotionEventInjector.mLastTouchPoints
    val pm = android.graphics.PathMeasure(path, false)
    val endPos = FloatArray(2)
    if (pm.length > 0f && pm.getPosTan(pm.length, endPos, null)) {
      streamLastX = endPos[0].roundToInt().toFloat()
      streamLastY = endPos[1].roundToInt().toFloat()
    } else {
      streamLastX = endX.roundToInt().toFloat()
      streamLastY = endY.roundToInt().toFloat()
    }

    val duration = if (willContinue) STREAM_STEP_DURATION_MS else STREAM_FINISH_DURATION_MS

    val existing = activeContinuedStroke
    val nextStroke = runCatching {
      if (existing == null) {
        GestureDescription.StrokeDescription(path, 0L, duration, willContinue)
      } else {
        existing.continueStroke(path, 0L, duration, willContinue)
      }
    }.getOrNull()

    if (nextStroke == null) {
      activeContinuedStroke = null
      isStreamSegmentInFlight = false
      streamEndRequested = false
      streamPointQueue.clear()
      return
    }

    activeContinuedStroke = if (willContinue) nextStroke else null
    isStreamSegmentInFlight = true

    val gesture = GestureDescription.Builder().addStroke(nextStroke).build()
    val accepted = runCatching {
      dispatchGesture(
        gesture,
        object : GestureResultCallback() {
          override fun onCompleted(gestureDescription: GestureDescription?) {
            isStreamSegmentInFlight = false
            val pendingStart = pendingNewStrokeStart
            if (activeContinuedStroke == null && pendingStart != null) {
              pendingNewStrokeStart = null
              beginFreshContinuousStroke(
                pendingStart.first.first,
                pendingStart.first.second,
                pendingStart.second.first,
                pendingStart.second.second,
                screenW,
              )
              return
            }
            if (activeContinuedStroke != null && (streamPointQueue.isNotEmpty() || streamEndRequested)) {
              dispatchNextContinuousSegment(screenW)
            }
          }

          override fun onCancelled(gestureDescription: GestureDescription?) {
            isStreamSegmentInFlight = false
            activeContinuedStroke = null
            streamEndRequested = false
            streamPointQueue.clear()
            val pendingStart = pendingNewStrokeStart
            if (pendingStart != null) {
              pendingNewStrokeStart = null
              beginFreshContinuousStroke(
                pendingStart.first.first,
                pendingStart.first.second,
                pendingStart.second.first,
                pendingStart.second.second,
                screenW,
              )
            }
          }
        },
        mainHandler,
      )
    }.getOrDefault(false)

    if (!accepted) {
      isStreamSegmentInFlight = false
      activeContinuedStroke = null
      streamEndRequested = false
      streamPointQueue.clear()
    }
  }

  /**
   * Dispatches a simultaneous two-finger pinch-in (zoom out) or pinch-out (zoom in) gesture on the tablet.
   */
  fun performPinch(
    finger1Start: NormalizedPoint,
    finger1End: NormalizedPoint,
    finger2Start: NormalizedPoint,
    finger2End: NormalizedPoint,
    durationMs: Long,
  ): Boolean {
    val (screenW, screenH) = queryPhysicalScreenSize()

    val f1sx = (finger1Start.x.coerceIn(0.002f, 0.998f) * screenW)
    val f1sy = (finger1Start.y.coerceIn(0.002f, 0.998f) * screenH)
    val f1ex = (finger1End.x.coerceIn(0.002f, 0.998f) * screenW)
    val f1ey = (finger1End.y.coerceIn(0.002f, 0.998f) * screenH)

    val f2sx = (finger2Start.x.coerceIn(0.002f, 0.998f) * screenW)
    val f2sy = (finger2Start.y.coerceIn(0.002f, 0.998f) * screenH)
    val f2ex = (finger2End.x.coerceIn(0.002f, 0.998f) * screenW)
    val f2ey = (finger2End.y.coerceIn(0.002f, 0.998f) * screenH)

    val path1 = Path().apply {
      moveTo(f1sx, f1sy)
      lineTo(f1ex, f1ey)
    }
    val path2 = Path().apply {
      moveTo(f2sx, f2sy)
      lineTo(f2ex, f2ey)
    }

    val safeDuration = durationMs.coerceIn(50L, 450L)
    val stroke1 = GestureDescription.StrokeDescription(path1, 0L, safeDuration)
    val stroke2 = GestureDescription.StrokeDescription(path2, 0L, safeDuration)
    val gesture = GestureDescription.Builder()
      .addStroke(stroke1)
      .addStroke(stroke2)
      .build()

    val action = Runnable {
      activeContinuedStroke = null
      isStreamSegmentInFlight = false
      streamEndRequested = false
      streamPointQueue.clear()
      dispatchGesture(gesture, null, null)
    }
    if (Looper.myLooper() == Looper.getMainLooper()) {
      action.run()
    } else {
      mainHandler.post(action)
    }
    return true
  }

  fun performSystemNav(navKey: SystemNavKey): Boolean {
    val globalAction = when (navKey) {
      SystemNavKey.BACK -> GLOBAL_ACTION_BACK
      SystemNavKey.HOME -> GLOBAL_ACTION_HOME
      SystemNavKey.RECENTS -> GLOBAL_ACTION_RECENTS
    }
    if (Looper.myLooper() == Looper.getMainLooper()) {
      return performGlobalAction(globalAction)
    }
    mainHandler.post { performGlobalAction(globalAction) }
    return true
  }

  private fun dispatchOnMainThread(gesture: GestureDescription): Boolean {
    if (Looper.myLooper() == Looper.getMainLooper()) {
      return dispatchGesture(gesture, null, null)
    }
    mainHandler.post {
      dispatchGesture(gesture, null, null)
    }
    return true
  }

  override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
    super.onConfigurationChanged(newConfig)
    mainHandler.post {
      activeContinuedStroke = null
      isStreamSegmentInFlight = false
      streamEndRequested = false
      streamPointQueue.clear()
      pendingNewStrokeStart = null
    }
  }

  private fun queryPhysicalScreenSize(): Pair<Float, Float> {
    val (w, h) = WebRtcBroadcastEngine.queryRotatedPhysicalDisplaySize(this)
    return w.coerceAtLeast(1).toFloat() to h.coerceAtLeast(1).toFloat()
  }

  companion object {
    private const val TAP_DURATION_MS = 45L
    private const val LONG_PRESS_DURATION_MS = 600L
    private const val STREAM_STEP_DURATION_MS = 34L
    private const val LEGACY_STREAM_MAX_POINTS = 400
    private const val STREAM_FINISH_DURATION_MS = 22L
    private const val STREAM_IDLE_TIMEOUT_MS = 1600L

    @Volatile
    var activeInstance: RemoteTouchAccessibilityService? = null
      private set

    fun isServiceEnabled(context: Context): Boolean {
      if (activeInstance != null) return true
      val pkgName = context.packageName
      val serviceClassName = RemoteTouchAccessibilityService::class.java.name
      val serviceSimpleName = RemoteTouchAccessibilityService::class.java.simpleName
      val expectedComponent = ComponentName(pkgName, serviceClassName)

      val enabledSetting = runCatching {
        Settings.Secure.getString(
          context.contentResolver,
          Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        )
      }.getOrNull()

      if (!enabledSetting.isNullOrBlank()) {
        val flattened = expectedComponent.flattenToString()
        val shortFlattened = expectedComponent.flattenToShortString()
        val entries = enabledSetting.split(':', ';')
        val matched = entries.any { entry ->
          val trimmed = entry.trim()
          trimmed.equals(flattened, ignoreCase = true) ||
            trimmed.equals(shortFlattened, ignoreCase = true) ||
            (trimmed.contains(pkgName, ignoreCase = true) &&
              trimmed.contains(serviceSimpleName, ignoreCase = true))
        }
        if (matched) return true
      }

      return runCatching {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val enabledList = am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        enabledList?.any { info ->
          val idMatch = info.id?.let { id ->
            id.contains(pkgName, ignoreCase = true) &&
              id.contains(serviceSimpleName, ignoreCase = true)
          } == true
          val resolveInfo = info.resolveInfo?.serviceInfo
          val serviceMatch = resolveInfo?.packageName == pkgName &&
            (resolveInfo.name == serviceClassName || resolveInfo.name?.endsWith(serviceSimpleName) == true)
          idMatch || serviceMatch
        } == true
      }.getOrDefault(false)
    }
  }
}
