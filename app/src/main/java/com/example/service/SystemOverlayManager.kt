package com.example.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.example.R
import com.example.data.AnnotationSyncEngine
import com.example.data.BroadcastSessionHub
import com.example.model.AnnotationStroke
import com.example.model.BroadcastStatus
import com.example.model.DrawingTool
import com.example.model.NormalizedPoint
import com.example.model.SharedBrushSettings
import com.example.model.StrokeAuthor
import com.example.ui.theme.StudioInkPalette
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private data class OverlayObservationState(
  val status: BroadcastStatus,
  val inForeground: Boolean,
  val a11yEnabled: Boolean,
  val isFloatingButtonHidden: Boolean,
  val isFloatingClearHidden: Boolean,
)

class SystemOverlayManager(
  private val baseContext: Context,
) {
  private val appOverlayContext: Context = createOverlayUiContext(baseContext)
  private val mainHandler = Handler(Looper.getMainLooper())
  private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  private var activeHostContext: Context = appOverlayContext
  private var activeWindowManager: WindowManager =
    appOverlayContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
  private var activeOverlayType: Int = defaultApplicationOverlayType()
  private var attachedWithAccessibilityType: Boolean = false

  /**
   * Single authoritative gate:
   * - Set to false as the very first step in shutdownBroadcast() and whenever status != LIVE.
   * - Only set to true when a broadcast session actually starts in ScreenBroadcastService.
   * - attachOverlayWindowsIfNeeded() and attachBubbleWindowIfNeeded() never add windows when false.
   */
  @Volatile
  private var overlayAllowed: Boolean = false

  /**
   * Every added overlay View is recorded together with the exact WindowManager it was added to,
   * preventing orphaned views when switching between Accessibility and Application overlay managers.
   */
  private val attachedWindows = mutableListOf<Pair<WindowManager, View>>()

  private var inkCanvasView: FullScreenInkOverlayView? = null
  private var inkLayoutParams: WindowManager.LayoutParams? = null

  private var bubbleContainer: FloatingPaletteView? = null
  private var bubbleLayoutParams: WindowManager.LayoutParams? = null

  /** Tabletteki yuzen sil dugmesi (tek dokunusta tahtada gorunen sayfayi temizler). */
  private var clearButtonView: FloatingClearButtonView? = null
  private var clearButtonParams: WindowManager.LayoutParams? = null

  /** Son konumlar: uygulamaya girip cikinca dugmeler yerinde kalir; yeni yayinda sol uste doner. */
  private var lastBubblePos: Pair<Int, Int>? = null
  private var lastClearPos: Pair<Int, Int>? = null

  private var dismissTargetView: DismissTargetOverlayView? = null
  private var dismissTargetLayoutParams: WindowManager.LayoutParams? = null

  /**
   * Dedicated 1x1 pixel, always-VISIBLE, non-touchable window holding FLAG_KEEP_SCREEN_ON
   * throughout the entire LIVE broadcast session (both foreground and background).
   * Tracked in [attachedWindows] and deterministically removed as soon as the broadcast ends.
   */
  private var keepScreenOnView: View? = null
  private var keepScreenOnLayoutParams: WindowManager.LayoutParams? = null

  /**
   * Optional overlay prompt card shown when the tablet is unlocked while broadcast is PAUSED
   * (e.g. Android 15+ stopped MediaProjection on lock screen) and the user is outside the app.
   */
  private var resumePromptView: View? = null
  private var resumePromptLayoutParams: WindowManager.LayoutParams? = null

  private var dragUnmagnetizedX: Int = 0
  private var dragUnmagnetizedY: Int = 0
  private var isMagnetizedToDismiss: Boolean = false

  private var isAttached = false
  val isOverlayAttached: Boolean
    get() = isAttached

  val isKeepScreenOnWindowAttached: Boolean
    get() = keepScreenOnView != null

  fun setAllowed(allowed: Boolean) {
    overlayAllowed = allowed
    if (!allowed) {
      detachOverlayWindows()
    } else {
      runOnMainThreadBlocking {
        evaluateAndSyncOverlayOnMainThread()
      }
    }
  }

  fun startObserving() {
    mainScope.launch {
      var lastObservedStatus: BroadcastStatus? = null
      combine(
        BroadcastSessionHub.broadcastState.map { it.status }.distinctUntilChanged(),
        BroadcastSessionHub.isAppInForeground,
        BroadcastSessionHub.isAccessibilityEnabled,
        BroadcastSessionHub.isFloatingButtonHidden,
        BroadcastSessionHub.isFloatingClearHidden,
      ) { status, inForeground, a11yEnabled, buttonHidden, clearHidden ->
        OverlayObservationState(
          status = status,
          inForeground = inForeground,
          a11yEnabled = a11yEnabled,
          isFloatingButtonHidden = buttonHidden,
          isFloatingClearHidden = clearHidden,
        )
      }
        .distinctUntilChanged()
        .collect { state ->
          val transitionedToLive = (state.status == BroadcastStatus.LIVE && lastObservedStatus != BroadcastStatus.LIVE)
          lastObservedStatus = state.status

          if (state.status == BroadcastStatus.LIVE || state.inForeground) {
            hideResumePromptOverlayOnMainThread()
          }
          // Safety net: whenever broadcast status is not LIVE (READY, ERROR, STARTING, PAUSED),
          // disallow live overlays and immediately remove any attached live windows.
          if (state.status != BroadcastStatus.LIVE) {
            overlayAllowed = false
            detachOverlayWindowsOnMainThread()
            return@collect
          }

          if (transitionedToLive) {
            overlayAllowed = true
            // Her yeni yayinda kalem ve sil dugmeleri sol ustten baslar.
            lastBubblePos = null
            lastClearPos = null
          }

          if (state.inForeground) {
            if (BroadcastSessionHub.brushSettings.value.isOverlayInteractiveDraw) {
              BroadcastSessionHub.setOverlayInteractiveDraw(false)
            }
          }

          evaluateAndSyncOverlayOnMainThread()
        }
    }

    mainScope.launch {
      BroadcastSessionHub.syncEngine.strokes.collect { strokes ->
        // Ekran ustu katmandaki butun cizgiler (tablet + tahta) tablette gorunur; tahta sayfalari gorunmez.
        val tabletStrokes = strokes.filter { it.layer.isEmpty() }
        inkCanvasView?.setStrokes(tabletStrokes)
        syncInkWindowGeometryAndFlags(
          interactiveDraw = BroadcastSessionHub.brushSettings.value.isOverlayInteractiveDraw,
          hasStrokes = tabletStrokes.isNotEmpty(),
        )
      }
    }

    mainScope.launch {
      BroadcastSessionHub.brushSettings.collect { settings ->
        inkCanvasView?.updateBrushSettings(settings)
        bubbleContainer?.bindSettings(settings)
        syncInkWindowGeometryAndFlags(
          interactiveDraw = settings.isOverlayInteractiveDraw,
          hasStrokes = BroadcastSessionHub.syncEngine.strokes.value.any { it.layer.isEmpty() },
        )
      }
    }

    mainScope.launch {
      BroadcastSessionHub.isAudioStreamEnabled.collect { audioEnabled ->
        bubbleContainer?.bindAudioEnabled(audioEnabled)
      }
    }

    mainScope.launch {
      BroadcastSessionHub.isFloatingClearHidden.collect { hidden ->
        bubbleContainer?.bindFloatingClearHidden(hidden)
      }
    }
  }

  private fun evaluateAndSyncOverlayOnMainThread() {
    val isLive = BroadcastSessionHub.broadcastState.value.status == BroadcastStatus.LIVE
    if (!overlayAllowed || !isLive) {
      detachOverlayWindowsOnMainThread()
      return
    }

    val inForeground = BroadcastSessionHub.isAppInForeground.value
    val canDrawAppOverlay = Settings.canDrawOverlays(appOverlayContext)
    BroadcastSessionHub.setHasOverlayPermission(canDrawAppOverlay)
    val hasTrustedA11yOverlay = RemoteTouchAccessibilityService.activeInstance != null
    val canAttachAnyOverlay = canDrawAppOverlay || hasTrustedA11yOverlay

    if (!canAttachAnyOverlay) {
      detachOverlayWindowsOnMainThread()
      return
    }

    // Upgrade from application overlay to accessibility overlay if accessibility service became active
    if ((isAttached || keepScreenOnView != null) && !attachedWithAccessibilityType && hasTrustedA11yOverlay) {
      detachOverlayWindowsOnMainThread()
    }

    // 1. Always keep the 1x1 VISIBLE FLAG_KEEP_SCREEN_ON window attached throughout the LIVE session,
    // not subject to the foreground removal rule.
    ensureKeepScreenOnWindowAttachedOnMainThread()

    // 2. Interactive drawing canvas + floating palette are only shown when app is in background.
    val shouldShowInteractiveOverlay = overlayAllowed && isLive && !inForeground
    if (shouldShowInteractiveOverlay) {
      attachOverlayWindowsIfNeeded()
      val shouldShowButton = !BroadcastSessionHub.isFloatingButtonHidden.value
      syncBubbleWindowVisibilityOnMainThread(shouldShowBubble = shouldShowButton)
      syncClearButtonWindowOnMainThread(shouldShow = !BroadcastSessionHub.isFloatingClearHidden.value)
    } else {
      detachInteractiveOverlayWindowsOnMainThread()
    }
  }

  private fun ensureKeepScreenOnWindowAttachedOnMainThread() {
    if (!overlayAllowed || BroadcastSessionHub.broadcastState.value.status != BroadcastStatus.LIVE) {
      return
    }
    if (keepScreenOnView != null) return

    val (hostContext, overlayType) = resolveOverlayHost() ?: return
    val wm = hostContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    activeHostContext = hostContext
    activeWindowManager = wm
    activeOverlayType = overlayType
    attachedWithAccessibilityType = (overlayType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)

    val params = buildKeepScreenOnLayoutParams(overlayType)
    val view = View(hostContext).apply {
      visibility = View.VISIBLE
      setBackgroundColor(Color.TRANSPARENT)
    }

    if (addTrackedWindow(wm, view, params)) {
      keepScreenOnView = view
      keepScreenOnLayoutParams = params
      return
    }

    if (attachedWithAccessibilityType && Settings.canDrawOverlays(appOverlayContext)) {
      attachedWithAccessibilityType = false
      val fallbackType = defaultApplicationOverlayType()
      val fallbackWm = appOverlayContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
      activeHostContext = appOverlayContext
      activeWindowManager = fallbackWm
      activeOverlayType = fallbackType

      val fallbackParams = buildKeepScreenOnLayoutParams(fallbackType)
      val fallbackView = View(appOverlayContext).apply {
        visibility = View.VISIBLE
        setBackgroundColor(Color.TRANSPARENT)
      }
      if (addTrackedWindow(fallbackWm, fallbackView, fallbackParams)) {
        keepScreenOnView = fallbackView
        keepScreenOnLayoutParams = fallbackParams
      }
    }
  }

  private fun buildKeepScreenOnLayoutParams(overlayType: Int): WindowManager.LayoutParams {
    return WindowManager.LayoutParams(
      1,
      1,
      overlayType,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
      PixelFormat.TRANSLUCENT,
    ).apply {
      gravity = Gravity.TOP or Gravity.START
      x = 0
      y = 0
      alpha = 0.01f
    }
  }

  fun onConfigurationChanged() {
    runOnMainThreadBlocking {
      if (!isAttached || !overlayAllowed) return@runOnMainThreadBlocking
      val (screenW, screenH) = queryFullDisplayBounds()
      val interactive = BroadcastSessionHub.brushSettings.value.isOverlayInteractiveDraw
      val hasStrokes = BroadcastSessionHub.syncEngine.strokes.value.any { it.layer.isEmpty() }
      val shouldExpandCanvas = interactive || hasStrokes

      inkLayoutParams?.let { params ->
        params.width = if (shouldExpandCanvas) screenW else 1
        params.height = if (shouldExpandCanvas) screenH else 1
        inkCanvasView?.let { view ->
          updateViewLayoutSafely(activeWindowManager, view, params)
          view.postInvalidateOnAnimation()
        }
      }
      bubbleLayoutParams?.let { params ->
        val view = bubbleContainer ?: return@let
        val (curW, curH) = measurePaletteView(view, screenW, screenH)
        val centerX = (params.x + curW / 2).toFloat()
        val centerY = (params.y + curH / 2).toFloat()
        val isVert = computeShouldBeVerticalByPoint(centerX, centerY, screenW, screenH)
        view.setDockVertical(isVert)
        val (newW, newH) = measurePaletteView(view, screenW, screenH)
        params.x = params.x.coerceIn(dp(6), (screenW - newW - dp(6)).coerceAtLeast(dp(6)))
        params.y = params.y.coerceIn(dp(20), (screenH - newH - dp(12)).coerceAtLeast(dp(20)))
        updateViewLayoutSafely(activeWindowManager, view, params)
      }
      dismissTargetLayoutParams?.let { params ->
        val targetView = dismissTargetView ?: return@let
        val targetW = dp(DISMISS_TARGET_WINDOW_WIDTH_DP)
        val targetH = dp(DISMISS_TARGET_WINDOW_HEIGHT_DP)
        params.x = (screenW - targetW) / 2
        params.y = (screenH - targetH - dp(DISMISS_TARGET_BOTTOM_MARGIN_DP)).coerceAtLeast(dp(48))
        updateViewLayoutSafely(activeWindowManager, targetView, params)
      }
    }
  }

  private fun resolveOverlayHost(): Pair<Context, Int>? {
    val a11yService = RemoteTouchAccessibilityService.activeInstance
    if (a11yService != null) {
      val a11yCtx = createAccessibilityOverlayContext(a11yService)
      return a11yCtx to WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
    }
    if (!Settings.canDrawOverlays(appOverlayContext)) {
      return null
    }
    return appOverlayContext to defaultApplicationOverlayType()
  }

  private fun attachOverlayWindowsIfNeeded() {
    if (!overlayAllowed || BroadcastSessionHub.broadcastState.value.status != BroadcastStatus.LIVE) {
      return
    }
    if (isAttached) return

    val (hostContext, overlayType) = resolveOverlayHost() ?: return
    val wm = hostContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    activeHostContext = hostContext
    activeWindowManager = wm
    activeOverlayType = overlayType
    attachedWithAccessibilityType = (overlayType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)

    val (screenW, screenH) = queryFullDisplayBounds()
    val currentSettings = BroadcastSessionHub.brushSettings.value
    val currentTabletStrokes =
      BroadcastSessionHub.syncEngine.strokes.value.filter { it.layer.isEmpty() }
    val isButtonHidden = BroadcastSessionHub.isFloatingButtonHidden.value

    if (isButtonHidden && currentSettings.isOverlayInteractiveDraw) {
      BroadcastSessionHub.setOverlayInteractiveDraw(false)
    }

    val effectiveInteractiveDraw =
      if (isButtonHidden) false else BroadcastSessionHub.brushSettings.value.isOverlayInteractiveDraw
    val shouldExpandCanvas = effectiveInteractiveDraw || currentTabletStrokes.isNotEmpty()

    val canvasFlags = buildInkWindowFlags(effectiveInteractiveDraw)
    val canvasParams = WindowManager.LayoutParams(
      if (shouldExpandCanvas) screenW else 1,
      if (shouldExpandCanvas) screenH else 1,
      overlayType,
      canvasFlags,
      PixelFormat.TRANSLUCENT,
    ).apply {
      gravity = Gravity.TOP or Gravity.START
      x = 0
      y = 0
      alpha = computeWindowAlpha(
        interactiveDraw = effectiveInteractiveDraw,
        isTrustedAccessibilityOverlay = attachedWithAccessibilityType,
      )
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        layoutInDisplayCutoutMode =
          WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
      }
    }

    val canvasView = FullScreenInkOverlayView(hostContext).apply {
      updateBrushSettings(BroadcastSessionHub.brushSettings.value)
      setStrokes(currentTabletStrokes)
      visibility = if (shouldExpandCanvas) View.VISIBLE else View.GONE
    }

    val bubbleParams = createBubbleLayoutParams(overlayType, screenH)
    val paletteView = if (!isButtonHidden) {
      createFloatingPaletteView(hostContext, bubbleParams)
    } else {
      null
    }

    val primaryAdded = tryAddOverlayViews(
      wm = wm,
      canvasView = canvasView,
      canvasParams = canvasParams,
      paletteView = paletteView,
      bubbleParams = bubbleParams,
    )

    if (primaryAdded) {
      inkCanvasView = canvasView
      inkLayoutParams = canvasParams
      bubbleContainer = paletteView
      bubbleLayoutParams = if (paletteView != null) bubbleParams else null
      isAttached = true
      BroadcastSessionHub.setInkMirrorActive(true)
      return
    }

    // Cleanup any interactive view partially added during the primary attempt before trying fallback
    removeSingleTrackedViewOnMainThread(canvasView)
    if (paletteView != null) {
      removeSingleTrackedViewOnMainThread(paletteView)
    }

    if (attachedWithAccessibilityType && Settings.canDrawOverlays(appOverlayContext)) {
      attachedWithAccessibilityType = false
      val fallbackType = defaultApplicationOverlayType()
      val fallbackWm = appOverlayContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
      activeHostContext = appOverlayContext
      activeWindowManager = fallbackWm
      activeOverlayType = fallbackType

      canvasParams.type = fallbackType
      canvasParams.alpha = computeWindowAlpha(
        interactiveDraw = effectiveInteractiveDraw,
        isTrustedAccessibilityOverlay = false,
      )
      bubbleParams.type = fallbackType

      val fallbackCanvasView = FullScreenInkOverlayView(appOverlayContext).apply {
        updateBrushSettings(BroadcastSessionHub.brushSettings.value)
        setStrokes(currentTabletStrokes)
        visibility = if (shouldExpandCanvas) View.VISIBLE else View.GONE
      }
      val fallbackPaletteView = if (!isButtonHidden) {
        createFloatingPaletteView(appOverlayContext, bubbleParams)
      } else {
        null
      }

      val fallbackAdded = tryAddOverlayViews(
        wm = fallbackWm,
        canvasView = fallbackCanvasView,
        canvasParams = canvasParams,
        paletteView = fallbackPaletteView,
        bubbleParams = bubbleParams,
      )
      if (fallbackAdded) {
        inkCanvasView = fallbackCanvasView
        inkLayoutParams = canvasParams
        bubbleContainer = fallbackPaletteView
        bubbleLayoutParams = if (fallbackPaletteView != null) bubbleParams else null
        isAttached = true
        BroadcastSessionHub.setInkMirrorActive(true)
      } else {
        removeSingleTrackedViewOnMainThread(fallbackCanvasView)
        if (fallbackPaletteView != null) {
          removeSingleTrackedViewOnMainThread(fallbackPaletteView)
        }
      }
    }
  }

  private fun tryAddOverlayViews(
    wm: WindowManager,
    canvasView: FullScreenInkOverlayView,
    canvasParams: WindowManager.LayoutParams,
    paletteView: FloatingPaletteView?,
    bubbleParams: WindowManager.LayoutParams,
  ): Boolean {
    if (!addTrackedWindow(wm, canvasView, canvasParams)) {
      return false
    }
    if (paletteView != null) {
      if (!addTrackedWindow(wm, paletteView, bubbleParams)) {
        return false
      }
    }
    return true
  }

  private fun syncBubbleWindowVisibilityOnMainThread(shouldShowBubble: Boolean) {
    if (!isAttached || !overlayAllowed || BroadcastSessionHub.broadcastState.value.status != BroadcastStatus.LIVE) {
      return
    }
    if (shouldShowBubble) {
      if (bubbleContainer != null) return
      val (_, screenH) = queryFullDisplayBounds()
      val params = createBubbleLayoutParams(activeOverlayType, screenH)
      val paletteView = createFloatingPaletteView(activeHostContext, params)
      if (addTrackedWindow(activeWindowManager, paletteView, params)) {
        bubbleContainer = paletteView
        bubbleLayoutParams = params
      }
    } else {
      hideDismissTargetWindowOnMainThread(animate = false)
      detachBubbleWindowOnMainThread()
      if (BroadcastSessionHub.brushSettings.value.isOverlayInteractiveDraw) {
        BroadcastSessionHub.setOverlayInteractiveDraw(false)
      }
    }
  }

  private fun createBubbleLayoutParams(overlayType: Int, screenH: Int): WindowManager.LayoutParams {
    return WindowManager.LayoutParams(
      WindowManager.LayoutParams.WRAP_CONTENT,
      WindowManager.LayoutParams.WRAP_CONTENT,
      overlayType,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
      PixelFormat.TRANSLUCENT,
    ).apply {
      gravity = Gravity.TOP or Gravity.START
      val saved = lastBubblePos
      x = saved?.first ?: dp(DEFAULT_BUTTON_MARGIN_DP)
      y = saved?.second ?: dp(DEFAULT_BUTTON_TOP_DP)
      alpha = 1.0f
    }
  }

  private fun createFloatingPaletteView(
    hostContext: Context,
    bubbleParams: WindowManager.LayoutParams,
  ): FloatingPaletteView {
    val currentSettings = BroadcastSessionHub.brushSettings.value
    return FloatingPaletteView(
      context = hostContext,
      onDragStarted = {
        if (isAttached && overlayAllowed) {
          dragUnmagnetizedX = bubbleParams.x
          dragUnmagnetizedY = bubbleParams.y
          isMagnetizedToDismiss = false
          showDismissTargetWindowOnMainThread()
        }
      },
      onDragDelta = { dx, dy ->
        val view = bubbleContainer
        if (isAttached && overlayAllowed && view != null) {
          applyMagneticDrag(view, bubbleParams, dx, dy)
        }
      },
      onDragFinished = { dropRawX, dropRawY ->
        val view = bubbleContainer
        if (isAttached && overlayAllowed && view != null) {
          val droppedInTarget = isMagnetizedToDismiss
          isMagnetizedToDismiss = false
          hideDismissTargetWindowOnMainThread(animate = true)

          if (droppedInTarget) {
            dismissFloatingButtonByDragOnMainThread(view)
          } else {
            val (maxW, maxH) = queryFullDisplayBounds()
            val shouldBeVert = computeShouldBeVerticalByPoint(dropRawX, dropRawY, maxW, maxH)
            view.setDockVertical(shouldBeVert)
            val (newW, newH) = measurePaletteView(view, maxW, maxH)
            val normX = (dropRawX / maxW.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
            if (shouldBeVert) {
              bubbleParams.x = if (normX >= 0.5f) {
                (maxW - newW - dp(8)).coerceAtLeast(dp(6))
              } else {
                dp(8)
              }
            } else {
              bubbleParams.x = dragUnmagnetizedX.coerceIn(dp(8), (maxW - newW - dp(8)).coerceAtLeast(dp(8)))
            }
            bubbleParams.y = dragUnmagnetizedY.coerceIn(dp(16), (maxH - newH - dp(12)).coerceAtLeast(dp(16)))
            updateViewLayoutSafely(activeWindowManager, view, bubbleParams)
            lastBubblePos = bubbleParams.x to bubbleParams.y
          }
        } else {
          isMagnetizedToDismiss = false
          hideDismissTargetWindowOnMainThread(animate = false)
        }
      },
      onExpandedChanged = {
        val view = bubbleContainer
        if (isAttached && overlayAllowed && view != null) {
          val (maxW, maxH) = queryFullDisplayBounds()
          val (curW, curH) = measurePaletteView(view, maxW, maxH)
          val cx = (bubbleParams.x + curW / 2).toFloat()
          val cy = (bubbleParams.y + curH / 2).toFloat()
          val shouldBeVert = computeShouldBeVerticalByPoint(cx, cy, maxW, maxH)
          view.setDockVertical(shouldBeVert)
          val (newW, newH) = measurePaletteView(view, maxW, maxH)
          bubbleParams.x = bubbleParams.x.coerceIn(dp(6), (maxW - newW - dp(6)).coerceAtLeast(dp(6)))
          bubbleParams.y = bubbleParams.y.coerceIn(dp(16), (maxH - newH - dp(12)).coerceAtLeast(dp(16)))
          updateViewLayoutSafely(activeWindowManager, view, bubbleParams)
        }
      },
    ).apply {
      setDockVertical(true)
      bindSettings(currentSettings)
      bindAudioEnabled(BroadcastSessionHub.isAudioStreamEnabled.value)
      bindFloatingClearHidden(BroadcastSessionHub.isFloatingClearHidden.value)
    }
  }

  /**
   * Surukleme sirasinda dugmeyi tasir; alt ortadaki cop hedefine yaklasinca miknatisla oraya ceker.
   * Kalem dugmesi ve sil dugmesi ortak kullanir (dragUnmagnetizedX/Y surukleme basinda ayarlanir).
   */
  private fun applyMagneticDrag(view: View, params: WindowManager.LayoutParams, dx: Int, dy: Int) {
    val (maxW, maxH) = queryFullDisplayBounds()
    val vw = view.width.coerceAtLeast(dp(48)).coerceAtMost(maxW - dp(12))
    val vh = view.height.coerceAtLeast(dp(48)).coerceAtMost(maxH - dp(24))

    dragUnmagnetizedX = (dragUnmagnetizedX + dx).coerceIn(
      dp(4),
      (maxW - vw - dp(4)).coerceAtLeast(dp(4)),
    )
    dragUnmagnetizedY = (dragUnmagnetizedY + dy).coerceIn(
      dp(12),
      (maxH - vh - dp(8)).coerceAtLeast(dp(12)),
    )

    val btnCenterX = dragUnmagnetizedX + vw / 2f
    val btnCenterY = dragUnmagnetizedY + vh / 2f
    val (targetCenterX, targetCenterY) = computeDismissTargetCircleCenter(maxW, maxH)
    val distPx = hypot(
      (btnCenterX - targetCenterX).toDouble(),
      (btnCenterY - targetCenterY).toDouble(),
    ).toFloat()
    val magnetRadiusPx = dp(DISMISS_MAGNET_THRESHOLD_DP).toFloat()

    if (distPx < magnetRadiusPx) {
      if (!isMagnetizedToDismiss) {
        isMagnetizedToDismiss = true
        dismissTargetView?.setHighlighted(true)
        triggerMagnetHapticFeedback(view)
      }
      val magnetTargetX = (targetCenterX - vw / 2f).roundToInt()
      val magnetTargetY = (targetCenterY - vh / 2f).roundToInt()
      params.x = (dragUnmagnetizedX + (magnetTargetX - dragUnmagnetizedX) * 0.80f).roundToInt()
      params.y = (dragUnmagnetizedY + (magnetTargetY - dragUnmagnetizedY) * 0.80f).roundToInt()
    } else {
      if (isMagnetizedToDismiss) {
        isMagnetizedToDismiss = false
        dismissTargetView?.setHighlighted(false)
      }
      params.x = dragUnmagnetizedX
      params.y = dragUnmagnetizedY
    }

    updateViewLayoutSafely(activeWindowManager, view, params)
  }

  /** Yuzen sil dugmesini gosterir ya da kaldirir (kalem dugmesiyle ayni kosulda: yayinda ve uygulama arkadayken). */
  private fun syncClearButtonWindowOnMainThread(shouldShow: Boolean) {
    if (!isAttached || !overlayAllowed || BroadcastSessionHub.broadcastState.value.status != BroadcastStatus.LIVE) {
      return
    }
    if (!shouldShow) {
      detachClearButtonWindowOnMainThread()
      return
    }
    if (clearButtonView != null) return
    val params = WindowManager.LayoutParams(
      WindowManager.LayoutParams.WRAP_CONTENT,
      WindowManager.LayoutParams.WRAP_CONTENT,
      activeOverlayType,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
      PixelFormat.TRANSLUCENT,
    ).apply {
      gravity = Gravity.TOP or Gravity.START
      val saved = lastClearPos
      // Varsayilan: sol ust kose; kalem dugmesi aciksa onun hemen sagi, ayni satir.
      val penVisible = !BroadcastSessionHub.isFloatingButtonHidden.value
      x = saved?.first ?: if (penVisible) {
        dp(DEFAULT_BUTTON_MARGIN_DP) + dp(FLOATING_BUTTON_SIZE_DP) + dp(12)
      } else {
        dp(DEFAULT_BUTTON_MARGIN_DP)
      }
      y = saved?.second ?: dp(DEFAULT_BUTTON_TOP_DP)
      alpha = 1.0f
    }
    val view = FloatingClearButtonView(
      context = activeHostContext,
      sizePx = dp(FLOATING_BUTTON_SIZE_DP),
      onTap = { button ->
        BroadcastSessionHub.requestBoardClear()
        triggerMagnetHapticFeedback(button)
        button.pulse()
      },
      onDragStarted = {
        if (isAttached && overlayAllowed) {
          dragUnmagnetizedX = params.x
          dragUnmagnetizedY = params.y
          isMagnetizedToDismiss = false
          showDismissTargetWindowOnMainThread()
        }
      },
      onDragDelta = { dx, dy ->
        val v = clearButtonView
        if (isAttached && overlayAllowed && v != null) {
          applyMagneticDrag(v, params, dx, dy)
        }
      },
      onDragFinished = {
        val v = clearButtonView
        val droppedInTarget = isMagnetizedToDismiss
        isMagnetizedToDismiss = false
        hideDismissTargetWindowOnMainThread(animate = true)
        if (v != null && droppedInTarget) {
          dismissClearButtonByDragOnMainThread(v)
        } else if (v != null) {
          lastClearPos = params.x to params.y
        }
      },
    )
    if (addTrackedWindow(activeWindowManager, view, params)) {
      clearButtonView = view
      clearButtonParams = params
    }
  }

  /** Sil dugmesi cop hedefine birakildi: yalnizca gizlenir, hicbir sey silinmez. */
  private fun dismissClearButtonByDragOnMainThread(view: FloatingClearButtonView) {
    runCatching { view.animate().cancel() }
    view.animate()
      .scaleX(0.2f)
      .scaleY(0.2f)
      .alpha(0f)
      .setDuration(140L)
      .withEndAction {
        detachClearButtonWindowOnMainThread()
        lastClearPos = null
        BroadcastSessionHub.setFloatingClearHidden(true)
        Toast.makeText(
          baseContext.applicationContext,
          baseContext.getString(R.string.toast_floating_clear_hidden),
          Toast.LENGTH_SHORT,
        ).show()
      }
      .start()
  }

  private fun detachClearButtonWindowOnMainThread() {
    val view = clearButtonView ?: return
    clearButtonView = null
    clearButtonParams = null
    runCatching { view.animate().cancel() }
    removeSingleTrackedViewOnMainThread(view)
  }

  private fun computeDismissTargetCircleCenter(screenW: Int, screenH: Int): Pair<Float, Float> {
    val targetH = dp(DISMISS_TARGET_WINDOW_HEIGHT_DP)
    val targetTopY = (screenH - targetH - dp(DISMISS_TARGET_BOTTOM_MARGIN_DP)).coerceAtLeast(dp(48))
    val circleCenterX = screenW / 2f
    val circleCenterY = targetTopY + dp(DISMISS_TARGET_CIRCLE_SIZE_DP) / 2f + dp(DISMISS_CIRCLE_TOP_INSET_DP)
    return circleCenterX to circleCenterY
  }

  private fun triggerMagnetHapticFeedback(view: View) {
    val feedbackConstant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      HapticFeedbackConstants.CONFIRM
    } else {
      HapticFeedbackConstants.LONG_PRESS
    }
    runCatching {
      view.performHapticFeedback(
        feedbackConstant,
        HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING,
      )
    }
  }

  private fun showDismissTargetWindowOnMainThread() {
    if (!isAttached || !overlayAllowed) return
    if (dismissTargetView != null) {
      dismissTargetView?.setHighlighted(false)
      return
    }
    val (screenW, screenH) = queryFullDisplayBounds()
    val targetW = dp(DISMISS_TARGET_WINDOW_WIDTH_DP)
    val targetH = dp(DISMISS_TARGET_WINDOW_HEIGHT_DP)
    val params = WindowManager.LayoutParams(
      targetW,
      targetH,
      activeOverlayType,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
      PixelFormat.TRANSLUCENT,
    ).apply {
      gravity = Gravity.TOP or Gravity.START
      x = (screenW - targetW) / 2
      y = (screenH - targetH - dp(DISMISS_TARGET_BOTTOM_MARGIN_DP)).coerceAtLeast(dp(48))
      alpha = 1.0f
    }

    val targetView = DismissTargetOverlayView(activeHostContext).apply {
      alpha = 0f
      scaleX = 0.72f
      scaleY = 0.72f
    }

    if (addTrackedWindow(activeWindowManager, targetView, params)) {
      dismissTargetView = targetView
      dismissTargetLayoutParams = params
      targetView.animate()
        .alpha(1f)
        .scaleX(1f)
        .scaleY(1f)
        .setDuration(150L)
        .start()
    }
  }

  private fun hideDismissTargetWindowOnMainThread(animate: Boolean) {
    val targetView = dismissTargetView ?: return
    dismissTargetView = null
    dismissTargetLayoutParams = null
    runCatching { targetView.animate().cancel() }

    if (animate && overlayAllowed && isAttached) {
      targetView.animate()
        .alpha(0f)
        .scaleX(0.72f)
        .scaleY(0.72f)
        .setDuration(140L)
        .withEndAction {
          removeSingleTrackedViewOnMainThread(targetView)
        }
        .start()
    } else {
      removeSingleTrackedViewOnMainThread(targetView)
    }
  }

  private fun dismissFloatingButtonByDragOnMainThread(view: FloatingPaletteView) {
    // Immediately disable interactive tablet draw mode so touches pass through to underlying apps
    BroadcastSessionHub.setOverlayInteractiveDraw(false)
    runCatching { view.animate().cancel() }
    view.animate()
      .scaleX(0.2f)
      .scaleY(0.2f)
      .alpha(0f)
      .setDuration(140L)
      .withEndAction {
        detachBubbleWindowOnMainThread()
        // Palet cop kutusuna atilinca ekran ustundeki butun cizgiler de silinir (tablet ve tahtalar).
        // Beyaz/kara tahta sayfalarina dokunulmaz.
        BroadcastSessionHub.syncEngine.clearAll()
        BroadcastSessionHub.setFloatingButtonHidden(true)
        Toast.makeText(
          baseContext.applicationContext,
          baseContext.getString(R.string.toast_floating_button_hidden),
          Toast.LENGTH_SHORT,
        ).show()
      }
      .start()
  }

  private fun detachBubbleWindowOnMainThread() {
    val view = bubbleContainer ?: return
    bubbleContainer = null
    bubbleLayoutParams = null
    runCatching { view.animate().cancel() }
    removeSingleTrackedViewOnMainThread(view)
  }

  private fun addTrackedWindow(
    wm: WindowManager,
    view: View,
    params: WindowManager.LayoutParams,
  ): Boolean {
    return try {
      wm.addView(view, params)
      attachedWindows.add(wm to view)
      true
    } catch (t: Throwable) {
      Log.w(TAG, "Üst katman penceresi eklenemedi (${view.javaClass.simpleName}): ${t.message}", t)
      false
    }
  }

  private fun removeSingleTrackedViewOnMainThread(target: View) {
    val iterator = attachedWindows.iterator()
    while (iterator.hasNext()) {
      val (wm, view) = iterator.next()
      if (view === target) {
        iterator.remove()
        try {
          wm.removeViewImmediate(view)
        } catch (t: Throwable) {
          Log.w(
            TAG,
            "Üst katman penceresi kaldırılamadı (${view.javaClass.simpleName}): ${t.message}",
            t,
          )
        }
      }
    }
  }

  private fun removeAllTrackedViewsOnMainThread() {
    val snapshot = attachedWindows.toList()
    attachedWindows.clear()
    for ((wm, view) in snapshot) {
      runCatching { view.animate().cancel() }
      try {
        wm.removeViewImmediate(view)
      } catch (t: Throwable) {
        Log.w(
          TAG,
          "Üst katman penceresi kaldırılırken hata (${view.javaClass.simpleName}): ${t.message}",
          t,
        )
      }
    }
  }

  private fun updateViewLayoutSafely(
    wm: WindowManager,
    view: View,
    params: WindowManager.LayoutParams,
  ) {
    try {
      wm.updateViewLayout(view, params)
    } catch (t: Throwable) {
      Log.w(
        TAG,
        "Üst katman penceresi güncellenemedi (${view.javaClass.simpleName}): ${t.message}",
        t,
      )
    }
  }

  private fun measurePaletteView(view: View, screenW: Int, screenH: Int): Pair<Int, Int> {
    return runCatching {
      val wSpec = View.MeasureSpec.makeMeasureSpec(screenW.coerceAtLeast(320), View.MeasureSpec.AT_MOST)
      val hSpec = View.MeasureSpec.makeMeasureSpec(screenH.coerceAtLeast(320), View.MeasureSpec.AT_MOST)
      view.measure(wSpec, hSpec)
      view.measuredWidth.coerceAtLeast(dp(48)) to view.measuredHeight.coerceAtLeast(dp(48))
    }.getOrElse {
      view.width.coerceAtLeast(dp(48)) to view.height.coerceAtLeast(dp(48))
    }
  }

  /**
   * Determines whether the floating palette should be in VERTICAL format (when closer to left or right edge)
   * or HORIZONTAL format (when closer to top or bottom edge) based on drop coordinate (pointX, pointY).
   */
  private fun computeShouldBeVerticalByPoint(
    pointX: Float,
    pointY: Float,
    screenW: Int,
    screenH: Int,
  ): Boolean {
    val safeW = screenW.coerceAtLeast(1).toFloat()
    val safeH = screenH.coerceAtLeast(1).toFloat()
    val normX = (pointX / safeW).coerceIn(0f, 1f)
    val normY = (pointY / safeH).coerceIn(0f, 1f)

    // If explicitly near top or bottom band (top 20% or bottom 20%) and not at extreme left/right edge
    if ((normY < 0.20f || normY > 0.80f) && normX in 0.18f..0.82f) {
      return false
    }
    // If near left or right side (left 30% or right 30%)
    if (normX < 0.30f || normX > 0.70f) {
      return true
    }
    val distToSide = minOf(normX, 1f - normX)
    val distToTopBottom = minOf(normY, 1f - normY)
    return distToSide <= distToTopBottom
  }

  private fun syncInkWindowGeometryAndFlags(
    interactiveDraw: Boolean,
    hasStrokes: Boolean,
  ) {
    if (!isAttached || !overlayAllowed) return
    val view = inkCanvasView ?: return
    val params = inkLayoutParams ?: return

    val effectiveInteractiveDraw =
      if (BroadcastSessionHub.isFloatingButtonHidden.value) false else interactiveDraw
    val shouldExpandCanvas = effectiveInteractiveDraw || hasStrokes
    val desiredVisibility = if (shouldExpandCanvas) View.VISIBLE else View.GONE
    if (view.visibility != desiredVisibility) {
      view.visibility = desiredVisibility
    }

    val (screenW, screenH) = queryFullDisplayBounds()
    val desiredW = if (shouldExpandCanvas) screenW else 1
    val desiredH = if (shouldExpandCanvas) screenH else 1
    val updatedFlags = buildInkWindowFlags(effectiveInteractiveDraw)
    val updatedAlpha = computeWindowAlpha(
      interactiveDraw = effectiveInteractiveDraw,
      isTrustedAccessibilityOverlay = attachedWithAccessibilityType,
    )

    if (
      params.width != desiredW ||
      params.height != desiredH ||
      params.flags != updatedFlags ||
      abs(params.alpha - updatedAlpha) > 0.005f
    ) {
      params.width = desiredW
      params.height = desiredH
      params.flags = updatedFlags
      params.alpha = updatedAlpha
      updateViewLayoutSafely(activeWindowManager, view, params)
    }
  }

  private fun buildInkWindowFlags(interactiveDraw: Boolean): Int {
    var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
      WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
      WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
    if (!interactiveDraw) {
      flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
    }
    return flags
  }

  private fun computeWindowAlpha(
    interactiveDraw: Boolean,
    isTrustedAccessibilityOverlay: Boolean,
  ): Float {
    if (interactiveDraw || isTrustedAccessibilityOverlay) {
      return 1.0f
    }
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val im = appOverlayContext.getSystemService(Context.INPUT_SERVICE) as? InputManager
      val maxAllowed = runCatching { im?.maximumObscuringOpacityForTouch }.getOrNull() ?: 0.8f
      // Android 12+ bu sinirin ustundeki opakliktaki baska uygulama pencerelerinden dokunmayi gecirmez.
      // Sinira olabildigince yakin tutulur: cizgiler tablette ve videoda soluk gorunmesin.
      (maxAllowed - 0.02f).coerceIn(0.40f, 0.78f)
    } else {
      1.0f
    }
  }

  private fun queryFullDisplayBounds(): Pair<Int, Int> {
    val (w, h) = WebRtcBroadcastEngine.queryRotatedPhysicalDisplaySize(baseContext)
    return w.coerceAtLeast(320) to h.coerceAtLeast(320)
  }

  /**
   * Detaches all overlay windows immediately on the main thread.
   * If called from a background thread, posts to the main thread and blocks until removal finishes.
   */
  fun detachOverlayWindows() {
    runOnMainThreadBlocking {
      detachOverlayWindowsOnMainThread()
    }
  }

  /**
   * Detaches only the interactive background overlays (ink canvas, floating palette, dismiss target)
   * when the app comes to the foreground, while leaving [keepScreenOnView] attached.
   */
  private fun detachInteractiveOverlayWindowsOnMainThread() {
    isAttached = false
    BroadcastSessionHub.setInkMirrorActive(false)
    isMagnetizedToDismiss = false
    inkCanvasView?.let { removeSingleTrackedViewOnMainThread(it) }
    bubbleContainer?.let { removeSingleTrackedViewOnMainThread(it) }
    clearButtonView?.let { removeSingleTrackedViewOnMainThread(it) }
    dismissTargetView?.let { removeSingleTrackedViewOnMainThread(it) }
    inkCanvasView = null
    inkLayoutParams = null
    bubbleContainer = null
    bubbleLayoutParams = null
    clearButtonView = null
    clearButtonParams = null
    dismissTargetView = null
    dismissTargetLayoutParams = null
  }

  private fun detachOverlayWindowsOnMainThread() {
    isAttached = false
    BroadcastSessionHub.setInkMirrorActive(false)
    isMagnetizedToDismiss = false
    removeAllTrackedViewsOnMainThread()
    inkCanvasView = null
    inkLayoutParams = null
    bubbleContainer = null
    bubbleLayoutParams = null
    clearButtonView = null
    clearButtonParams = null
    dismissTargetView = null
    dismissTargetLayoutParams = null
    keepScreenOnView = null
    keepScreenOnLayoutParams = null
    resumePromptView = null
    resumePromptLayoutParams = null
  }

  fun showResumePromptOverlay(
    onResume: () -> Unit,
    onStop: () -> Unit,
  ) {
    runOnMainThreadBlocking {
      showResumePromptOverlayOnMainThread(onResume, onStop)
    }
  }

  fun hideResumePromptOverlay() {
    runOnMainThreadBlocking {
      hideResumePromptOverlayOnMainThread()
    }
  }

  private fun hideResumePromptOverlayOnMainThread() {
    val view = resumePromptView ?: return
    resumePromptView = null
    resumePromptLayoutParams = null
    removeSingleTrackedViewOnMainThread(view)
  }

  private fun showResumePromptOverlayOnMainThread(
    onResume: () -> Unit,
    onStop: () -> Unit,
  ) {
    if (BroadcastSessionHub.broadcastState.value.status != BroadcastStatus.PAUSED) {
      hideResumePromptOverlayOnMainThread()
      return
    }
    if (BroadcastSessionHub.isAppInForeground.value) {
      hideResumePromptOverlayOnMainThread()
      return
    }
    if (resumePromptView != null) return

    val (hostContext, overlayType) = resolveOverlayHost() ?: return
    val wm = hostContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    val (screenW, _) = queryFullDisplayBounds()
    val cardW = (screenW - dp(32)).coerceIn(dp(280), dp(420))

    val params = WindowManager.LayoutParams(
      cardW,
      WindowManager.LayoutParams.WRAP_CONTENT,
      overlayType,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
      PixelFormat.TRANSLUCENT,
    ).apply {
      gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
      x = 0
      y = dp(48)
      alpha = 1.0f
    }

    val cardView = buildResumePromptCardView(
      context = hostContext,
      onResumeClick = {
        hideResumePromptOverlayOnMainThread()
        onResume()
      },
      onStopClick = {
        hideResumePromptOverlayOnMainThread()
        onStop()
      },
    )

    if (addTrackedWindow(wm, cardView, params)) {
      resumePromptView = cardView
      resumePromptLayoutParams = params
    }
  }

  @SuppressLint("SetTextI18n")
  private fun buildResumePromptCardView(
    context: Context,
    onResumeClick: () -> Unit,
    onStopClick: () -> Unit,
  ): View {
    val cardBg = GradientDrawable().apply {
      shape = GradientDrawable.RECTANGLE
      cornerRadius = dp(18).toFloat()
      setColor(Color.argb(246, 15, 23, 42))
      setStroke(dp(2), Color.argb(220, 0, 229, 255))
    }

    return LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = cardBg
      setPadding(dp(18), dp(16), dp(18), dp(16))

      val titleView = TextView(context).apply {
        text = context.getString(R.string.dialog_resume_broadcast_title)
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
      }
      addView(titleView)

      val bodyView = TextView(context).apply {
        text = context.getString(R.string.dialog_resume_broadcast_body)
        textSize = 13f
        setTextColor(Color.rgb(203, 213, 225))
        setPadding(0, dp(6), 0, dp(12))
      }
      addView(bodyView)

      val btnRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
      }

      val stopBtnBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(12).toFloat()
        setColor(Color.argb(45, 255, 59, 92))
        setStroke(dp(1), Color.argb(190, 255, 59, 92))
      }
      val stopBtn = TextView(context).apply {
        text = context.getString(R.string.action_stop_broadcast)
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(255, 148, 166))
        gravity = Gravity.CENTER
        background = stopBtnBg
        setPadding(dp(14), dp(10), dp(14), dp(10))
        setOnClickListener { onStopClick() }
      }
      btnRow.addView(
        stopBtn,
        LinearLayout.LayoutParams(
          LinearLayout.LayoutParams.WRAP_CONTENT,
          LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
          marginEnd = dp(10)
        },
      )

      val resumeBtnBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(12).toFloat()
        setColor(Color.rgb(0, 229, 255))
      }
      val resumeBtn = TextView(context).apply {
        text = "▶ " + context.getString(R.string.action_resume_broadcast)
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(11, 15, 23))
        gravity = Gravity.CENTER
        background = resumeBtnBg
        setPadding(dp(16), dp(10), dp(16), dp(10))
        setOnClickListener { onResumeClick() }
      }
      btnRow.addView(
        resumeBtn,
        LinearLayout.LayoutParams(
          LinearLayout.LayoutParams.WRAP_CONTENT,
          LinearLayout.LayoutParams.WRAP_CONTENT,
        ),
      )

      addView(btnRow)
    }
  }

  private fun runOnMainThreadBlocking(block: () -> Unit) {
    if (Looper.myLooper() == Looper.getMainLooper()) {
      block()
    } else {
      val latch = CountDownLatch(1)
      val posted = mainHandler.post {
        try {
          block()
        } finally {
          latch.countDown()
        }
      }
      if (posted) {
        runCatching { latch.await(1500L, TimeUnit.MILLISECONDS) }
      }
    }
  }

  fun release() {
    overlayAllowed = false
    detachOverlayWindows()
    mainScope.cancel()
  }

  private fun dp(value: Int): Int =
    TypedValue.applyDimension(
      TypedValue.COMPLEX_UNIT_DIP,
      value.toFloat(),
      appOverlayContext.resources.displayMetrics,
    ).roundToInt()

  companion object {
    private const val TAG = "SystemOverlayManager"
    private const val DISMISS_MAGNET_THRESHOLD_DP = 96
    /** Kalem ve sil dugmeleri sol ustte baslar (durum cubugunun altinda). */
    private const val DEFAULT_BUTTON_MARGIN_DP = 12
    private const val DEFAULT_BUTTON_TOP_DP = 40
    private const val FLOATING_BUTTON_SIZE_DP = 52
    private const val DISMISS_TARGET_CIRCLE_SIZE_DP = 58
    private const val DISMISS_TARGET_WINDOW_WIDTH_DP = 104
    private const val DISMISS_TARGET_WINDOW_HEIGHT_DP = 104
    private const val DISMISS_TARGET_BOTTOM_MARGIN_DP = 36

    private fun defaultApplicationOverlayType(): Int {
      return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
      } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
      }
    }

    private fun createOverlayUiContext(base: Context): Context {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val created = runCatching {
          val dm = base.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
          val defaultDisplay = dm?.getDisplay(Display.DEFAULT_DISPLAY)
          if (defaultDisplay != null) {
            base.createDisplayContext(defaultDisplay)
              .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
          } else {
            null
          }
        }.getOrNull()
        if (created != null) return created
      }
      return base
    }

    private fun createAccessibilityOverlayContext(service: Context): Context {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val created = runCatching {
          val dm = service.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
          val defaultDisplay = dm?.getDisplay(Display.DEFAULT_DISPLAY)
          if (defaultDisplay != null) {
            service.createDisplayContext(defaultDisplay)
              .createWindowContext(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)
          } else {
            null
          }
        }.getOrNull()
        if (created != null) return created
      }
      return service
    }
  }
}

/**
 * Messenger-style bottom-center dismiss target ("✕" inside a circle + "Gizle" label underneath).
 * Only attached while the floating button is actively being dragged; non-touchable & non-focusable.
 */
@SuppressLint("SetTextI18n")
/** Cop kutusu dairesinin pencerenin ust kenarindan uzakligi (buyume payi dahil). */
private const val DISMISS_CIRCLE_TOP_INSET_DP = 12

private class DismissTargetOverlayView(context: Context) : LinearLayout(context) {

  private val circleView: TextView
  private val labelView: TextView
  private var highlighted = false

  init {
    orientation = VERTICAL
    gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
    // Ustte bosluk: uzerine gelince daire %22 buyur; pencere sinirinda kesilmesin.
    setPadding(0, dp(DISMISS_CIRCLE_TOP_INSET_DP), 0, dp(4))
    clipChildren = false
    clipToPadding = false

    circleView = TextView(context).apply {
      text = "✕"
      textSize = 20f
      typeface = Typeface.DEFAULT_BOLD
      setTextColor(Color.WHITE)
      gravity = Gravity.CENTER
      background = createCircleDrawable(isHighlighted = false)
    }
    val circleSize = dp(58)
    addView(circleView, LayoutParams(circleSize, circleSize))

    labelView = TextView(context).apply {
      text = context.getString(R.string.overlay_hide_target_label)
      textSize = 12f
      typeface = Typeface.DEFAULT_BOLD
      setTextColor(Color.WHITE)
      gravity = Gravity.CENTER
      setPadding(dp(8), dp(2), dp(8), dp(2))
      setShadowLayer(4f, 0f, 1f, Color.BLACK)
    }
    addView(
      labelView,
      LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(4)
      },
    )
  }

  fun setHighlighted(active: Boolean) {
    if (highlighted == active) return
    highlighted = active
    circleView.background = createCircleDrawable(isHighlighted = active)
    labelView.setTextColor(if (active) Color.rgb(254, 202, 202) else Color.WHITE)
    val targetScale = if (active) 1.22f else 1.0f
    circleView.animate()
      .scaleX(targetScale)
      .scaleY(targetScale)
      .setDuration(120L)
      .start()
  }

  private fun createCircleDrawable(isHighlighted: Boolean): GradientDrawable {
    return GradientDrawable().apply {
      shape = GradientDrawable.OVAL
      if (isHighlighted) {
        setColor(Color.argb(238, 220, 38, 38))
        setStroke(dp(2), Color.argb(255, 254, 202, 202))
      } else {
        setColor(Color.argb(210, 15, 23, 42))
        setStroke(dp(2), Color.argb(190, 148, 163, 184))
      }
    }
  }

  private fun dp(value: Int): Int =
    TypedValue.applyDimension(
      TypedValue.COMPLEX_UNIT_DIP,
      value.toFloat(),
      context.resources.displayMetrics,
    ).roundToInt()
}

/**
 * Full-screen hardware-accelerated transparent canvas view rendered over other apps.
 */
private const val BOARD_STROKE_WIDTH_FACTOR = 0.82f

/** Video sikistirmasinin ince cizgiyi yaydigi pay, tablet pikseliyle (yakalama ~%51 olcekli: 1 video px ~ 2 tablet px). */
private const val BOARD_STROKE_BLUR_MARGIN_PX = 2f

private class FullScreenInkOverlayView(context: Context) : View(context) {

  private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
  }
  private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
  }
  private val reusablePath = Path()

  private var strokes: List<AnnotationStroke> = emptyList()
  private var settings: SharedBrushSettings = SharedBrushSettings()
  private var activeOverlayStrokeId: String? = null

  fun setStrokes(updated: List<AnnotationStroke>) {
    strokes = updated.filter { it.layer.isEmpty() }
    postInvalidateOnAnimation()
  }

  fun updateBrushSettings(updated: SharedBrushSettings) {
    settings = updated
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val w = width.toFloat()
    val h = height.toFloat()
    if (w <= 1f || h <= 1f) return
    val minDim = minOf(w, h)
    val now = System.currentTimeMillis()
    var hasActiveEphemeral = false
    var needsPrune = false

    for (stroke in strokes) {
      val pts = stroke.points
      if (pts.isEmpty()) continue
      val isBoardStroke = stroke.author == StrokeAuthor.BROWSER
      // Tahtanin fosforlu cizgisi bitmeden cizilmez: tahta kendi kopyasini gosterirken ustune binip koyulasmasin.
      if (isBoardStroke && stroke.tool == DrawingTool.HIGHLIGHTER && stroke.completedAtMillis == null) continue

      val fadeFactor = AnnotationSyncEngine.computeEphemeralOpacity(stroke, now)
      if (stroke.ephemeral) {
        if (fadeFactor <= 0f) {
          needsPrune = true
          continue
        } else {
          hasActiveEphemeral = true
        }
      }

      val baseColor = parseAndroidColor(stroke.colorHex)
      val baseAlpha = if (stroke.tool == DrawingTool.HIGHLIGHTER) 92 else 255
      val effectiveAlpha = (baseAlpha * fadeFactor).roundToInt().coerceIn(0, 255)
      if (effectiveAlpha <= 1) continue

      val rawWidthPx = stroke.normalizedWidth * minDim
      val baseWidthPx = rawWidthPx.coerceAtLeast(3f)
      // Tahtanin kalem cizgisi tablette ince cizilir: tahtadaki net kopya, videodaki kopyayi tamamen ortsun.
      // Video sikistirmasi ince cizgiyi her yana ~1 video pikseli yayar; bu pay (tablet pikseliyle) dusulur ve
      // en az 3 px siniri uygulanmaz. Yoksa ince kalemde videodaki kopya net cizgi kadar kalin kaliyor, cift gorunuyordu.
      val renderWidth = when {
        stroke.tool == DrawingTool.HIGHLIGHTER -> baseWidthPx * 2.4f
        isBoardStroke -> (rawWidthPx * BOARD_STROKE_WIDTH_FACTOR - BOARD_STROKE_BLUR_MARGIN_PX).coerceAtLeast(1.5f)
        else -> baseWidthPx
      }

      if (pts.size == 1) {
        val pScale = if (stroke.tool == DrawingTool.HIGHLIGHTER) 1f else pts[0].pressure
        dotPaint.color = baseColor
        dotPaint.alpha = effectiveAlpha
        canvas.drawCircle(
          pts[0].x * w,
          pts[0].y * h,
          (renderWidth * pScale).coerceAtLeast(2f) / 2f,
          dotPaint,
        )
      } else {
        val isHighlighter = stroke.tool == DrawingTool.HIGHLIGHTER
        val hasPressureVariation = !isHighlighter && pts.any { abs(it.pressure - 1.0f) > 0.03f }

        strokePaint.color = baseColor
        strokePaint.alpha = effectiveAlpha

        if (hasPressureVariation) {
          var prevX = pts[0].x * w
          var prevY = pts[0].y * h
          var prevP = pts[0].pressure
          for (i in 1 until pts.size) {
            val curX = pts[i].x * w
            val curY = pts[i].y * h
            val curP = pts[i].pressure
            val midX = if (i < pts.size - 1) ((pts[i].x + pts[i + 1].x) * 0.5f) * w else curX
            val midY = if (i < pts.size - 1) ((pts[i].y + pts[i + 1].y) * 0.5f) * h else curY
            val segPressure = ((prevP + curP) * 0.5f).coerceIn(0.22f, 1.8f)
            strokePaint.strokeWidth = (renderWidth * segPressure).coerceAtLeast(1.6f)
            reusablePath.reset()
            reusablePath.moveTo(prevX, prevY)
            reusablePath.quadTo(curX, curY, midX, midY)
            canvas.drawPath(reusablePath, strokePaint)
            prevX = midX
            prevY = midY
            prevP = curP
          }
        } else if (stroke.kind == "poly") {
          reusablePath.reset()
          reusablePath.moveTo(pts[0].x * w, pts[0].y * h)
          for (i in 1 until pts.size) {
            reusablePath.lineTo(pts[i].x * w, pts[i].y * h)
          }
          strokePaint.strokeWidth = renderWidth
          canvas.drawPath(reusablePath, strokePaint)
        } else {
          reusablePath.reset()
          reusablePath.moveTo(pts[0].x * w, pts[0].y * h)
          for (i in 1 until pts.size - 1) {
            val midX = ((pts[i].x + pts[i + 1].x) * 0.5f) * w
            val midY = ((pts[i].y + pts[i + 1].y) * 0.5f) * h
            reusablePath.quadTo(pts[i].x * w, pts[i].y * h, midX, midY)
          }
          val last = pts.last()
          reusablePath.lineTo(last.x * w, last.y * h)

          strokePaint.strokeWidth = renderWidth
          canvas.drawPath(reusablePath, strokePaint)
        }
      }
    }

    if (needsPrune) {
      BroadcastSessionHub.syncEngine.pruneExpiredEphemeralStrokes(now)
    }
    if (hasActiveEphemeral) {
      postInvalidateOnAnimation()
    }
  }

  @SuppressLint("ClickableViewAccessibility")
  override fun onTouchEvent(event: MotionEvent): Boolean {
    if (!settings.isOverlayInteractiveDraw) return false
    val w = width.coerceAtLeast(1).toFloat()
    val h = height.coerceAtLeast(1).toFloat()
    val forceEraser = isStylusEraserActive(event)

    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        val pressure = extractStylusPressure(event, event.pressure)
        val pt = NormalizedPoint(event.x / w, event.y / h, pressure).clamped()
        if (forceEraser || settings.selectedTool == DrawingTool.ERASER) {
          finishActiveStrokeIfNeeded()
          BroadcastSessionHub.syncEngine.eraseAt(pt)
        } else {
          startOverlayStroke(pt)
        }
        return true
      }

      MotionEvent.ACTION_MOVE -> {
        val historySize = event.historySize
        for (i in 0 until historySize) {
          val hPressure = extractStylusPressure(event, event.getHistoricalPressure(i))
          val hPt = NormalizedPoint(
            event.getHistoricalX(i) / w,
            event.getHistoricalY(i) / h,
            hPressure,
          ).clamped()
          if (forceEraser || settings.selectedTool == DrawingTool.ERASER) {
            finishActiveStrokeIfNeeded()
            BroadcastSessionHub.syncEngine.eraseAt(hPt)
          } else {
            val currentId = activeOverlayStrokeId
            if (currentId == null) {
              startOverlayStroke(hPt)
            } else {
              BroadcastSessionHub.syncEngine.appendPoint(currentId, hPt)
            }
          }
        }
        val pressure = extractStylusPressure(event, event.pressure)
        val pt = NormalizedPoint(event.x / w, event.y / h, pressure).clamped()
        if (forceEraser || settings.selectedTool == DrawingTool.ERASER) {
          finishActiveStrokeIfNeeded()
          BroadcastSessionHub.syncEngine.eraseAt(pt)
        } else {
          val currentId = activeOverlayStrokeId
          if (currentId == null) {
            startOverlayStroke(pt)
          } else {
            BroadcastSessionHub.syncEngine.appendPoint(currentId, pt)
          }
        }
        return true
      }

      MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
        finishActiveStrokeIfNeeded()
        return true
      }
    }
    return false
  }

  private fun startOverlayStroke(pt: NormalizedPoint) {
    val id = "ov_${UUID.randomUUID().toString().take(8)}"
    activeOverlayStrokeId = id
    val normWidth = (settings.strokeScale / 900f).coerceIn(0.002f, 0.04f)
    BroadcastSessionHub.syncEngine.startStroke(
      id = id,
      author = StrokeAuthor.TABLET,
      tool = settings.selectedTool,
      colorHex = settings.selectedColorHex,
      normalizedWidth = normWidth,
      startPoint = pt,
      ephemeral = settings.isEphemeralMode,
    )
  }

  private fun finishActiveStrokeIfNeeded() {
    activeOverlayStrokeId?.let { id ->
      BroadcastSessionHub.syncEngine.finishStroke(id)
    }
    activeOverlayStrokeId = null
  }

  private fun isStylusEraserActive(event: MotionEvent): Boolean {
    val toolType = event.getToolType(0)
    if (toolType == MotionEvent.TOOL_TYPE_ERASER) return true
    val buttonMask = MotionEvent.BUTTON_STYLUS_PRIMARY or
      MotionEvent.BUTTON_STYLUS_SECONDARY or
      MotionEvent.BUTTON_SECONDARY
    return (event.buttonState and buttonMask) != 0
  }

  private fun extractStylusPressure(event: MotionEvent, rawPressure: Float): Float {
    val toolType = event.getToolType(0)
    val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
    if (!isStylus && abs(rawPressure - 1.0f) < 0.02f) {
      return 1.0f
    }
    val p = rawPressure.coerceIn(0.02f, 1.4f)
    return (0.28f + p * 1.22f).coerceIn(0.25f, 1.72f)
  }

  private fun parseAndroidColor(hex: String): Int {
    return runCatching { Color.parseColor(hex) }.getOrDefault(Color.rgb(255, 59, 92))
  }
}

/**
 * Sleek, modern, adaptive floating S-Pen dock rendered over other apps.
 * - Automatically transforms into a slim VERTICAL dock when placed near the left or right screen edges.
 * - Automatically transforms into a slim HORIZONTAL dock when placed near the top or bottom screen edges.
 * - Includes Koyu Mavi (#1D4ED8) along with the full studio ink palette and a quick thickness cycler.
 */
@SuppressLint("ClickableViewAccessibility", "SetTextI18n")
/**
 * Tabletteki yuzen kalem paleti. Simgeler emoji yerine tek renk cizgi simgelerdir (tahtadaki arac cubuguyla ayni
 * cizimler, 24 birimlik alanda SVG yol verisi); secili arac dolgu renkli kutuyla gosterilir.
 */
private object PaletteIcons {
  const val PEN = "M4 20l1-4L16.5 4.5a2.1 2.1 0 0 1 3 3L8 19l-4 1z M14.5 6.5l3 3"
  const val HIGHLIGHTER =
    "M9 14l-3 3v3h5l2-2 M9 14l7.5-9.5a1.8 1.8 0 0 1 2.6-.2l.6.6a1.8 1.8 0 0 1-.2 2.6L13 18z"
  const val ERASER = "M7 20h10 M5.5 16.5l9-10a2 2 0 0 1 2.8-.1l2.3 2.2a2 2 0 0 1 .1 2.8L12 20H9z M10 11l5 5"
  const val HAND =
    "M9 11V5a1.5 1.5 0 0 1 3 0v5 M12 10V8.5a1.5 1.5 0 0 1 3 0V11 M15 10.5a1.5 1.5 0 0 1 3 0V15a6 6 0 0 1-6 6h-1.2a5 5 0 0 1-4-2L4 15.2a1.6 1.6 0 0 1 2.5-2L9 15"
  const val SOUND = "M4 10v4h4l5 4V6L8 10z M16.5 9a4 4 0 0 1 0 6 M19 6.5a7.5 7.5 0 0 1 0 11"
  const val MUTE = "M4 10v4h4l5 4V6L8 10z M16 9.5l5 5 M21 9.5l-5 5"
  const val LASER =
    "M14.5 12a2.5 2.5 0 1 1-5 0a2.5 2.5 0 1 1 5 0 M12 3v3 M12 18v3 M3 12h3 M18 12h3 M5.6 5.6l2.1 2.1 M16.3 16.3l2.1 2.1 M18.4 5.6l-2.1 2.1 M7.7 16.3l-2.1 2.1"
  const val UNDO = "M8 6L4 10l4 4 M4 10h10a5.5 5.5 0 0 1 0 11h-3"
  const val TRASH = "M4 7h16 M10 7V4h4v3 M6 7l1 13h10l1-13 M10 11v5 M14 11v5"

  /** Yuzen sil dugmesini ac/kapat: daire icinde cop kutusu. */
  const val FLOATING_TRASH =
    "M21.5 12a9.5 9.5 0 1 1-19 0a9.5 9.5 0 1 1 19 0 M8 9h8 M10.6 9V7.6h2.8V9 M9.2 9l.6 7.6h4.4l.6-7.6"
  const val COLLAPSE = "M7 7l10 10 M17 7L7 17"
  const val GRIP =
    "M10 6a1.3 1.3 0 1 1-2.6 0a1.3 1.3 0 1 1 2.6 0 M16.6 6a1.3 1.3 0 1 1-2.6 0a1.3 1.3 0 1 1 2.6 0 M10 12a1.3 1.3 0 1 1-2.6 0a1.3 1.3 0 1 1 2.6 0 M16.6 12a1.3 1.3 0 1 1-2.6 0a1.3 1.3 0 1 1 2.6 0 M10 18a1.3 1.3 0 1 1-2.6 0a1.3 1.3 0 1 1 2.6 0 M16.6 18a1.3 1.3 0 1 1-2.6 0a1.3 1.3 0 1 1 2.6 0"

  /** Dikey palette ustte yatay tutamac (3x2 nokta). */
  const val GRIP_WIDE =
    "M6 9.5a1.3 1.3 0 1 1-2.6 0a1.3 1.3 0 1 1 2.6 0 M13.3 9.5a1.3 1.3 0 1 1-2.6 0a1.3 1.3 0 1 1 2.6 0 M20.6 9.5a1.3 1.3 0 1 1-2.6 0a1.3 1.3 0 1 1 2.6 0 M6 15.5a1.3 1.3 0 1 1-2.6 0a1.3 1.3 0 1 1 2.6 0 M13.3 15.5a1.3 1.3 0 1 1-2.6 0a1.3 1.3 0 1 1 2.6 0 M20.6 15.5a1.3 1.3 0 1 1-2.6 0a1.3 1.3 0 1 1 2.6 0"

  private val cache = HashMap<String, Path>()

  fun path(data: String): Path =
    cache.getOrPut(data) {
      runCatching { androidx.core.graphics.PathParser.createPathFromPathData(data) }.getOrNull() ?: Path()
    }
}

private object PaletteColors {
  val SURFACE = Color.argb(246, 17, 24, 39)
  val SURFACE_STROKE = Color.argb(46, 255, 255, 255)
  val ICON = Color.rgb(203, 213, 225)
  val ICON_MUTED = Color.rgb(100, 116, 139)
  val PRESSED = Color.argb(36, 255, 255, 255)
  val ACCENT = Color.rgb(37, 99, 235)
  val ACCENT_SOFT = Color.argb(60, 59, 130, 246)
  val EMERALD = Color.rgb(5, 150, 105)
  val AMBER = Color.rgb(245, 158, 11)
  val DANGER = Color.rgb(248, 113, 113)
  val DANGER_SOFT = Color.rgb(190, 50, 60)
  val DIVIDER = Color.argb(38, 255, 255, 255)
}

/** Tek bir palet dugmesi: arka plan kutusu + 24 birimlik cizgi simgesi (ya da renk noktasi). */
private class PaletteIconButton(context: Context) : View(context) {
  var iconData: String = ""
    set(value) { if (field != value) { field = value; invalidate() } }
  var iconColor: Int = PaletteColors.ICON
    set(value) { if (field != value) { field = value; invalidate() } }
  var fillColor: Int = Color.TRANSPARENT
    set(value) { if (field != value) { field = value; invalidate() } }
  var ringColor: Int = Color.TRANSPARENT
    set(value) { if (field != value) { field = value; invalidate() } }
  var filledIcon: Boolean = false
    set(value) { if (field != value) { field = value; invalidate() } }
  var circle: Boolean = false
    set(value) { if (field != value) { field = value; invalidate() } }
  /** 0 ise nokta cizilmez; aksi halde simge yerine bu yaricapta (24 birim) renkli nokta. */
  var dotRadius: Float = 0f
    set(value) { if (field != value) { field = value; invalidate() } }
  var dotColor: Int = Color.WHITE
    set(value) { if (field != value) { field = value; invalidate() } }
  var iconSizeDp: Float = 22f

  private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
  private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
  }
  private val rect = android.graphics.RectF()

  override fun drawableStateChanged() {
    super.drawableStateChanged()
    invalidate()
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val w = width.toFloat()
    val h = height.toFloat()
    val density = resources.displayMetrics.density
    val radius = if (circle) minOf(w, h) / 2f else 10f * density
    rect.set(0f, 0f, w, h)

    if (fillColor != Color.TRANSPARENT) {
      bgPaint.color = fillColor
      canvas.drawRoundRect(rect, radius, radius, bgPaint)
    }
    if (isPressed) {
      bgPaint.color = PaletteColors.PRESSED
      canvas.drawRoundRect(rect, radius, radius, bgPaint)
    }
    if (ringColor != Color.TRANSPARENT) {
      val sw = 2f * density
      ringPaint.strokeWidth = sw
      ringPaint.color = ringColor
      rect.inset(sw / 2f, sw / 2f)
      canvas.drawRoundRect(rect, radius - sw / 2f, radius - sw / 2f, ringPaint)
      rect.set(0f, 0f, w, h)
    }

    val size = iconSizeDp * density
    val scale = size / 24f
    canvas.save()
    canvas.translate((w - size) / 2f, (h - size) / 2f)
    canvas.scale(scale, scale)
    if (dotRadius > 0f) {
      iconPaint.style = Paint.Style.FILL
      iconPaint.color = dotColor
      canvas.drawCircle(12f, 12f, dotRadius, iconPaint)
      iconPaint.style = Paint.Style.STROKE
      iconPaint.strokeWidth = 1.2f
      iconPaint.color = Color.argb(150, 255, 255, 255)
      canvas.drawCircle(12f, 12f, dotRadius, iconPaint)
    } else if (iconData.isNotEmpty()) {
      iconPaint.color = iconColor
      if (filledIcon) {
        iconPaint.style = Paint.Style.FILL
      } else {
        iconPaint.style = Paint.Style.STROKE
        iconPaint.strokeWidth = 1.9f
      }
      canvas.drawPath(PaletteIcons.path(iconData), iconPaint)
    }
    canvas.restore()
  }
}

/**
 * Tabletteki yuzen sil dugmesi: kirmizi cop kutusu simgeli yuvarlak dugme. Kisa dokunus temizler (onTap),
 * surukleme serbest konum verir; alt ortadaki cop hedefine birakilinca yonetici dugmeyi gizler.
 */
private class FloatingClearButtonView(
  context: Context,
  private val sizePx: Int,
  private val onTap: (FloatingClearButtonView) -> Unit,
  private val onDragStarted: () -> Unit,
  private val onDragDelta: (dx: Int, dy: Int) -> Unit,
  private val onDragFinished: () -> Unit,
) : FrameLayout(context) {
  private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
  private val button = PaletteIconButton(context).apply {
    circle = true
    iconSizeDp = 24f
    iconData = PaletteIcons.TRASH
    iconColor = PaletteColors.DANGER
    fillColor = PaletteColors.SURFACE
    ringColor = Color.argb(150, 248, 113, 113)
    contentDescription = "Tahtayı temizle"
  }

  init {
    addView(button, LayoutParams(sizePx, sizePx))
    var downRawX = 0f
    var downRawY = 0f
    var lastRawX = 0f
    var lastRawY = 0f
    var dragging = false
    button.setOnTouchListener { _, ev ->
      when (ev.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          downRawX = ev.rawX; downRawY = ev.rawY
          lastRawX = ev.rawX; lastRawY = ev.rawY
          dragging = false
          button.isPressed = true
          true
        }
        MotionEvent.ACTION_MOVE -> {
          if (!dragging && (abs(ev.rawX - downRawX) > touchSlop || abs(ev.rawY - downRawY) > touchSlop)) {
            dragging = true
            button.isPressed = false
            onDragStarted()
          }
          if (dragging) {
            val dx = (ev.rawX - lastRawX).roundToInt()
            val dy = (ev.rawY - lastRawY).roundToInt()
            if (dx != 0 || dy != 0) {
              lastRawX = ev.rawX; lastRawY = ev.rawY
              onDragDelta(dx, dy)
            }
          }
          true
        }
        MotionEvent.ACTION_UP -> {
          button.isPressed = false
          if (dragging) {
            dragging = false
            onDragFinished()
          } else {
            onTap(this)
          }
          true
        }
        MotionEvent.ACTION_CANCEL -> {
          button.isPressed = false
          if (dragging) {
            dragging = false
            onDragFinished()
          }
          true
        }
        else -> false
      }
    }
  }

  /** Temizlendigini belli eden kisa buyume-kuculme. */
  fun pulse() {
    button.animate().cancel()
    button.scaleX = 1f
    button.scaleY = 1f
    button.animate()
      .scaleX(1.22f)
      .scaleY(1.22f)
      .setDuration(90L)
      .withEndAction {
        button.animate().scaleX(1f).scaleY(1f).setDuration(130L).start()
      }
      .start()
  }
}

private class FloatingPaletteView(
  context: Context,
  private val onDragStarted: () -> Unit = {},
  private val onDragDelta: (dx: Int, dy: Int) -> Unit,
  private val onDragFinished: (rawX: Float, rawY: Float) -> Unit,
  private val onExpandedChanged: () -> Unit,
) : LinearLayout(context) {

  private var isExpanded = false
  var isDockVertical = true
    private set

  private var currentSettings = SharedBrushSettings()
  private var isAudioEnabled = false
  private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

  private val collapsedPill: PaletteIconButton
  private val expandedDock: LinearLayout

  private val dragHandle: PaletteIconButton
  private val modeButton: PaletteIconButton
  private val audioBtn: PaletteIconButton
  private val divider1: View
  private val penBtn: PaletteIconButton
  private val highlighterBtn: PaletteIconButton
  private val eraserBtn: PaletteIconButton
  private val ephemeralButton: PaletteIconButton
  private val thicknessButton: PaletteIconButton
  private val divider2: View
  private val swatchContainer: LinearLayout
  private val divider3: View
  private val undoBtn: PaletteIconButton
  private val clearBtn: PaletteIconButton
  private val floatingClearToggleBtn: PaletteIconButton
  private val closeBtn: PaletteIconButton
  private var isFloatingClearHidden = false

  private val swatchHitBoxes = mutableListOf<View>()
  private val swatchViews = mutableListOf<Pair<String, View>>()

  init {
    orientation = VERTICAL
    gravity = Gravity.CENTER

    collapsedPill = PaletteIconButton(context).apply {
      circle = true
      iconSizeDp = 24f
      contentDescription = "Kalem araçlarını aç"
      attachDragAndClick(this) {
        isExpanded = true
        refreshVisibilityAndStyles()
        onExpandedChanged()
      }
    }
    addView(collapsedPill, LayoutParams(dp(52), dp(52)))

    expandedDock = LinearLayout(context).apply {
      orientation = VERTICAL
      gravity = Gravity.CENTER
      background = roundedBg(
        fill = PaletteColors.SURFACE,
        stroke = PaletteColors.SURFACE_STROKE,
        radiusDp = 16,
        strokeWidthDp = 1,
      )
      visibility = View.GONE
      attachDragAndClick(this) {}
    }

    dragHandle = createDockIconButton(PaletteIcons.GRIP, "Paleti taşı") {}.apply {
      filledIcon = true
      iconColor = PaletteColors.ICON_MUTED
      iconSizeDp = 18f
    }

    modeButton = createDockIconButton(PaletteIcons.PEN, "Çizim modu / dokunma modu") {
      BroadcastSessionHub.setOverlayInteractiveDraw(!currentSettings.isOverlayInteractiveDraw)
    }

    audioBtn = createDockIconButton(PaletteIcons.MUTE, "Tablet sesini tahtaya aktar") {
      BroadcastSessionHub.handleRemoteAudioStreamRequest(!isAudioEnabled)
    }

    divider1 = createDividerView()

    penBtn = createDockIconButton(PaletteIcons.PEN, "Kalem") {
      BroadcastSessionHub.selectTool(DrawingTool.PEN)
      BroadcastSessionHub.setOverlayInteractiveDraw(true)
    }
    highlighterBtn = createDockIconButton(PaletteIcons.HIGHLIGHTER, "Fosforlu kalem") {
      BroadcastSessionHub.selectTool(DrawingTool.HIGHLIGHTER)
      BroadcastSessionHub.setOverlayInteractiveDraw(true)
    }
    eraserBtn = createDockIconButton(PaletteIcons.ERASER, "Silgi") {
      BroadcastSessionHub.selectTool(DrawingTool.ERASER)
      BroadcastSessionHub.setOverlayInteractiveDraw(true)
    }
    ephemeralButton = createDockIconButton(PaletteIcons.LASER, "Lazer: çizgiler birkaç saniyede solar") {
      BroadcastSessionHub.setEphemeralMode(!currentSettings.isEphemeralMode)
    }
    thicknessButton = createDockIconButton("", "Kalınlık") {
      val nextScale = when {
        currentSettings.strokeScale < 4.5f -> 6.5f
        currentSettings.strokeScale < 9.0f -> 12.0f
        else -> 3.2f
      }
      BroadcastSessionHub.setStrokeScale(nextScale)
    }

    divider2 = createDividerView()

    swatchContainer = LinearLayout(context).apply {
      gravity = Gravity.CENTER
    }
    for (swatch in StudioInkPalette) {
      val hitBox = LinearLayout(context).apply {
        minimumWidth = dp(32)
        minimumHeight = dp(32)
        gravity = Gravity.CENTER
        contentDescription = swatch.name
        attachDragAndClick(this) {
          BroadcastSessionHub.selectColorHex(swatch.hex)
          BroadcastSessionHub.setOverlayInteractiveDraw(true)
        }
      }
      val circle = View(context)
      val size = dp(22)
      hitBox.addView(circle, LayoutParams(size, size))
      swatchViews.add(swatch.hex to circle)
      swatchHitBoxes.add(hitBox)
    }

    divider3 = createDividerView()

    undoBtn = createDockIconButton(PaletteIcons.UNDO, "Geri al") {
      BroadcastSessionHub.syncEngine.undoLastStroke(onlyAuthor = StrokeAuthor.TABLET)
    }
    clearBtn = createDockIconButton(PaletteIcons.TRASH, "Tüm çizimleri sil") {
      BroadcastSessionHub.syncEngine.clearAll()
    }
    floatingClearToggleBtn = createDockIconButton(PaletteIcons.FLOATING_TRASH, "Yüzen sil düğmesini aç/kapat") {
      BroadcastSessionHub.setFloatingClearHidden(!isFloatingClearHidden)
    }
    closeBtn = createDockIconButton(PaletteIcons.COLLAPSE, "Paleti küçült") {
      isExpanded = false
      refreshVisibilityAndStyles()
      onExpandedChanged()
    }

    expandedDock.addView(dragHandle)
    expandedDock.addView(modeButton)
    expandedDock.addView(audioBtn)
    expandedDock.addView(divider1)
    expandedDock.addView(penBtn)
    expandedDock.addView(highlighterBtn)
    expandedDock.addView(eraserBtn)
    expandedDock.addView(ephemeralButton)
    expandedDock.addView(thicknessButton)
    expandedDock.addView(divider2)
    expandedDock.addView(swatchContainer, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    expandedDock.addView(divider3)
    expandedDock.addView(undoBtn)
    expandedDock.addView(clearBtn)
    expandedDock.addView(floatingClearToggleBtn)
    expandedDock.addView(closeBtn)

    addView(expandedDock, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    applyDockOrientationLayout()
    refreshVisibilityAndStyles()
  }

  fun setDockVertical(vertical: Boolean) {
    if (isDockVertical == vertical) return
    isDockVertical = vertical
    applyDockOrientationLayout()
  }

  private fun applyDockOrientationLayout() {
    expandedDock.orientation = if (isDockVertical) VERTICAL else HORIZONTAL
    expandedDock.setPadding(dp(6), dp(6), dp(6), dp(6))

    for (hitBox in swatchHitBoxes) {
      (hitBox.parent as? ViewGroup)?.removeView(hitBox)
    }
    swatchContainer.removeAllViews()

    if (isDockVertical) {
      // Dikey: renkler iki sutunda (GridLayout kullanilmaz)
      swatchContainer.orientation = VERTICAL
      var currentRow: LinearLayout? = null
      swatchHitBoxes.forEachIndexed { index, hitBox ->
        if (index % 2 == 0) {
          currentRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
          }
          swatchContainer.addView(
            currentRow,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
          )
        }
        currentRow?.addView(hitBox, LayoutParams(dp(32), dp(32)))
      }
    } else {
      swatchContainer.orientation = HORIZONTAL
      for (hitBox in swatchHitBoxes) {
        swatchContainer.addView(hitBox, LayoutParams(dp(32), dp(32)))
      }
    }

    val divW = if (isDockVertical) dp(28) else dp(1)
    val divH = if (isDockVertical) dp(1) else dp(28)
    for (div in listOf(divider1, divider2, divider3)) {
      div.layoutParams = LayoutParams(divW, divH).apply {
        if (isDockVertical) {
          topMargin = dp(5)
          bottomMargin = dp(5)
        } else {
          marginStart = dp(5)
          marginEnd = dp(5)
        }
      }
    }

    val buttons = listOf(
      dragHandle,
      modeButton,
      audioBtn,
      penBtn,
      highlighterBtn,
      eraserBtn,
      ephemeralButton,
      thicknessButton,
      undoBtn,
      clearBtn,
      floatingClearToggleBtn,
      closeBtn,
    )
    for (btn in buttons) {
      val isHandle = btn === dragHandle
      btn.layoutParams = LayoutParams(
        if (isHandle && !isDockVertical) dp(26) else dp(42),
        if (isHandle && isDockVertical) dp(26) else dp(42),
      ).apply {
        if (isDockVertical) {
          topMargin = dp(1)
          bottomMargin = dp(1)
        } else {
          marginStart = dp(1)
          marginEnd = dp(1)
        }
      }
    }
    dragHandle.iconData = if (isDockVertical) PaletteIcons.GRIP_WIDE else PaletteIcons.GRIP
  }

  fun bindSettings(settings: SharedBrushSettings) {
    currentSettings = settings
    refreshVisibilityAndStyles()
  }

  fun bindAudioEnabled(enabled: Boolean) {
    isAudioEnabled = enabled
    refreshVisibilityAndStyles()
  }

  fun bindFloatingClearHidden(hidden: Boolean) {
    isFloatingClearHidden = hidden
    refreshVisibilityAndStyles()
  }

  private fun refreshVisibilityAndStyles() {
    collapsedPill.visibility = if (isExpanded) View.GONE else View.VISIBLE
    expandedDock.visibility = if (isExpanded) View.VISIBLE else View.GONE

    val isDraw = currentSettings.isOverlayInteractiveDraw
    val inkColor = runCatching { Color.parseColor(currentSettings.selectedColorHex) }.getOrDefault(Color.WHITE)

    // Kucuk dugme: cizim modunda kalem simgesi ve secili renkte halka; dokunma modunda el simgesi.
    collapsedPill.iconData = if (isDraw) PaletteIcons.PEN else PaletteIcons.HAND
    collapsedPill.iconColor = Color.WHITE
    collapsedPill.fillColor = PaletteColors.SURFACE
    collapsedPill.ringColor = if (isDraw) inkColor else Color.argb(120, 148, 163, 184)

    styleButton(modeButton, if (isDraw) PaletteIcons.PEN else PaletteIcons.HAND, isDraw, PaletteColors.ACCENT)
    modeButton.contentDescription = if (isDraw) "Çizim modu açık (dokunma moduna geç)" else "Dokunma modu (çizime geç)"
    styleButton(audioBtn, if (isAudioEnabled) PaletteIcons.SOUND else PaletteIcons.MUTE, isAudioEnabled, PaletteColors.EMERALD)

    styleButton(penBtn, PaletteIcons.PEN, isDraw && currentSettings.selectedTool == DrawingTool.PEN, PaletteColors.ACCENT)
    styleButton(
      highlighterBtn,
      PaletteIcons.HIGHLIGHTER,
      isDraw && currentSettings.selectedTool == DrawingTool.HIGHLIGHTER,
      PaletteColors.ACCENT,
    )
    styleButton(eraserBtn, PaletteIcons.ERASER, isDraw && currentSettings.selectedTool == DrawingTool.ERASER, PaletteColors.ACCENT)
    styleButton(ephemeralButton, PaletteIcons.LASER, currentSettings.isEphemeralMode, PaletteColors.AMBER)

    // Kalinlik: secili renkte, kalinliga gore buyuyen nokta
    thicknessButton.dotColor = inkColor
    thicknessButton.dotRadius = when {
      currentSettings.strokeScale < 4.5f -> 2.6f
      currentSettings.strokeScale < 9.0f -> 4.6f
      else -> 7f
    }

    clearBtn.iconColor = PaletteColors.DANGER
    // Yuzen sil dugmesi aciksa vurgulu.
    styleButton(floatingClearToggleBtn, PaletteIcons.FLOATING_TRASH, !isFloatingClearHidden, PaletteColors.DANGER_SOFT)
    floatingClearToggleBtn.contentDescription =
      if (isFloatingClearHidden) "Yüzen sil düğmesini aç" else "Yüzen sil düğmesini kapat"

    for ((hex, circle) in swatchViews) {
      val selected = currentSettings.selectedColorHex.equals(hex, ignoreCase = true)
      val fill = runCatching { Color.parseColor(hex) }.getOrDefault(Color.WHITE)
      circle.background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
        if (selected) {
          setStroke(dp(3), Color.WHITE)
        } else {
          setStroke(dp(1), Color.argb(70, 255, 255, 255))
        }
      }
      circle.scaleX = if (selected) 1.12f else 1.0f
      circle.scaleY = if (selected) 1.12f else 1.0f
    }
  }

  private fun createDividerView(): View =
    View(context).apply {
      setBackgroundColor(PaletteColors.DIVIDER)
    }

  private fun createDockIconButton(icon: String, description: String, onClick: () -> Unit): PaletteIconButton {
    return PaletteIconButton(context).apply {
      iconData = icon
      contentDescription = description
      attachDragAndClick(this, onClick)
    }
  }

  private fun styleButton(view: PaletteIconButton, icon: String, active: Boolean, activeColor: Int) {
    view.iconData = icon
    if (active) {
      view.fillColor = activeColor
      view.iconColor = Color.WHITE
    } else {
      view.fillColor = Color.TRANSPARENT
      view.iconColor = PaletteColors.ICON
    }
  }

  private fun attachDragAndClick(target: View, onClick: () -> Unit) {
    var downRawX = 0f
    var downRawY = 0f
    var lastRawX = 0f
    var lastRawY = 0f
    var dragging = false

    target.setOnTouchListener { _, ev ->
      when (ev.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          downRawX = ev.rawX
          downRawY = ev.rawY
          lastRawX = ev.rawX
          lastRawY = ev.rawY
          dragging = false
          target.isPressed = true
          true
        }
        MotionEvent.ACTION_MOVE -> {
          val totalDx = abs(ev.rawX - downRawX)
          val totalDy = abs(ev.rawY - downRawY)
          if (!dragging && (totalDx > touchSlop || totalDy > touchSlop)) {
            dragging = true
            target.isPressed = false
            onDragStarted()
          }
          if (dragging) {
            val dx = (ev.rawX - lastRawX).roundToInt()
            val dy = (ev.rawY - lastRawY).roundToInt()
            if (dx != 0 || dy != 0) {
              lastRawX = ev.rawX
              lastRawY = ev.rawY
              onDragDelta(dx, dy)
            }
          }
          true
        }
        MotionEvent.ACTION_UP -> {
          target.isPressed = false
          if (dragging) {
            dragging = false
            onDragFinished(ev.rawX, ev.rawY)
          } else {
            onClick()
          }
          true
        }
        MotionEvent.ACTION_CANCEL -> {
          target.isPressed = false
          if (dragging) {
            dragging = false
            onDragFinished(lastRawX, lastRawY)
          }
          true
        }
        else -> false
      }
    }
  }

  private fun roundedBg(
    fill: Int,
    stroke: Int,
    radiusDp: Int,
    strokeWidthDp: Int = 1,
  ): GradientDrawable {
    return GradientDrawable().apply {
      shape = GradientDrawable.RECTANGLE
      cornerRadius = dp(radiusDp).toFloat()
      setColor(fill)
      setStroke(dp(strokeWidthDp), stroke)
    }
  }

  private fun dp(value: Int): Int =
    TypedValue.applyDimension(
      TypedValue.COMPLEX_UNIT_DIP,
      value.toFloat(),
      context.resources.displayMetrics,
    ).roundToInt()
}
