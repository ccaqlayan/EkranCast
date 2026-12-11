package com.example.service

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.MainActivity
import com.example.R
import com.example.data.BroadcastSessionHub
import com.example.data.PendingViewerRequest
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Anahtarsiz baglanmak isteyen tarayicilari tablette onaya sunar (uygulama arkadayken).
 * Uygulama ondeyken onay penceresini MainActivity gosterir.
 *  - Ust katman izni ya da erisilebilirlik servisi varsa ekranin ustunde bir kart cikar.
 *  - Yoksa Izin ver / Reddet dugmeli yuksek oncelikli bir bildirim gonderilir.
 */
object ViewerApprovalPrompter {
  private const val TAG = "ViewerApprovalPrompter"
  private const val CHANNEL_ID = "ekrancast_approval_channel"
  private const val NOTIFICATION_ID = 4082

  const val ACTION_APPROVE = "com.example.service.action.APPROVE_VIEWER"
  const val ACTION_REJECT = "com.example.service.action.REJECT_VIEWER"
  const val EXTRA_REQUEST_ID = "extra_viewer_request_id"

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  @Volatile
  private var started = false

  private var appContext: Context? = null
  private var cardView: View? = null
  private var cardWindowManager: WindowManager? = null
  private var shownRequest: PendingViewerRequest? = null

  fun start(context: Context) {
    if (started) return
    started = true
    appContext = context.applicationContext
    scope.launch {
      combine(
        BroadcastSessionHub.pendingViewerRequests,
        BroadcastSessionHub.isAppInForeground,
      ) { requests, foreground -> if (foreground) null else requests.firstOrNull() }
        .distinctUntilChanged()
        .collect { request -> render(request) }
    }
  }

  private fun render(request: PendingViewerRequest?) {
    val context = appContext ?: return
    if (request == null) {
      hideCard()
      cancelNotification(context)
      return
    }
    // Ayni istegin tahta adi sonradan gelirse (site koprusu) kart yeniden cizilir.
    if (shownRequest == request) return
    hideCard()
    cancelNotification(context)
    shownRequest = request
    if (!showCard(context, request)) {
      postNotification(context, request)
    }
  }

  private fun resolveOverlayHost(context: Context): Pair<Context, Int>? {
    val a11y = RemoteTouchAccessibilityService.activeInstance
    if (a11y != null) {
      return a11y to WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
    }
    if (!Settings.canDrawOverlays(context)) return null
    val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
      @Suppress("DEPRECATION")
      WindowManager.LayoutParams.TYPE_PHONE
    }
    return context to type
  }

  private fun showCard(context: Context, request: PendingViewerRequest): Boolean {
    val (host, type) = resolveOverlayHost(context) ?: return false
    val wm = host.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
    val screenW = host.resources.displayMetrics.widthPixels
    val cardW = (screenW - dp(host, 32)).coerceIn(dp(host, 280), dp(host, 440))
    val params = WindowManager.LayoutParams(
      cardW,
      WindowManager.LayoutParams.WRAP_CONTENT,
      type,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
      PixelFormat.TRANSLUCENT,
    ).apply {
      gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
      y = dp(host, 48)
    }
    val view = buildCard(
      host,
      request,
      onAllow = { BroadcastSessionHub.approveViewer(request.id) },
      onDeny = { BroadcastSessionHub.rejectViewer(request.id) },
    )
    return try {
      wm.addView(view, params)
      cardView = view
      cardWindowManager = wm
      true
    } catch (t: Throwable) {
      Log.w(TAG, "Onay karti gosterilemedi: ${t.message}")
      false
    }
  }

  private fun hideCard() {
    val view = cardView
    val wm = cardWindowManager
    cardView = null
    cardWindowManager = null
    shownRequest = null
    if (view != null && wm != null) {
      runCatching { wm.removeViewImmediate(view) }
    }
  }

  @SuppressLint("SetTextI18n")
  private fun buildCard(
    context: Context,
    request: PendingViewerRequest,
    onAllow: () -> Unit,
    onDeny: () -> Unit,
  ): View {
    fun buttonBg(fill: Int, stroke: Int?) = GradientDrawable().apply {
      shape = GradientDrawable.RECTANGLE
      cornerRadius = dp(context, 12).toFloat()
      setColor(fill)
      if (stroke != null) setStroke(dp(context, 1), stroke)
    }

    return LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(context, 18).toFloat()
        setColor(Color.argb(246, 15, 23, 42))
        setStroke(dp(context, 2), Color.argb(220, 251, 191, 36))
      }
      setPadding(dp(context, 18), dp(context, 16), dp(context, 18), dp(context, 16))

      addView(
        TextView(context).apply {
          text = approvalTitle(context, request)
          textSize = 16f
          typeface = Typeface.DEFAULT_BOLD
          setTextColor(Color.WHITE)
        }
      )
      addView(
        TextView(context).apply {
          text = context.getString(R.string.viewer_approval_body, request.address, request.browser)
          textSize = 13f
          setTextColor(Color.rgb(203, 213, 225))
          setPadding(0, dp(context, 6), 0, dp(context, 12))
        }
      )

      val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
      }
      row.addView(
        TextView(context).apply {
          text = context.getString(R.string.viewer_approval_deny)
          textSize = 13.5f
          typeface = Typeface.DEFAULT_BOLD
          setTextColor(Color.rgb(255, 148, 166))
          gravity = Gravity.CENTER
          background = buttonBg(Color.argb(45, 255, 59, 92), Color.argb(190, 255, 59, 92))
          setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10))
          setOnClickListener { onDeny() }
        },
        LinearLayout.LayoutParams(
          LinearLayout.LayoutParams.WRAP_CONTENT,
          LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginEnd = dp(context, 10) },
      )
      row.addView(
        TextView(context).apply {
          text = context.getString(R.string.viewer_approval_allow)
          textSize = 14f
          typeface = Typeface.DEFAULT_BOLD
          setTextColor(Color.rgb(11, 15, 23))
          gravity = Gravity.CENTER
          background = buttonBg(Color.rgb(0, 229, 255), null)
          setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 10))
          setOnClickListener { onAllow() }
        }
      )
      addView(row)
    }
  }

  private fun ensureChannel(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    if (manager.getNotificationChannel(CHANNEL_ID) != null) return
    manager.createNotificationChannel(
      NotificationChannel(
        CHANNEL_ID,
        context.getString(R.string.notif_approval_channel_name),
        NotificationManager.IMPORTANCE_HIGH,
      )
    )
  }

  @SuppressLint("MissingPermission")
  private fun postNotification(context: Context, request: PendingViewerRequest) {
    ensureChannel(context)
    fun actionIntent(action: String, code: Int): PendingIntent {
      val intent = Intent(context, ViewerApprovalReceiver::class.java).apply {
        this.action = action
        putExtra(EXTRA_REQUEST_ID, request.id)
      }
      return PendingIntent.getBroadcast(
        context,
        code,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    }
    val openApp = PendingIntent.getActivity(
      context,
      110,
      Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val notification = NotificationCompat.Builder(context, CHANNEL_ID)
      .setSmallIcon(android.R.drawable.ic_dialog_alert)
      .setContentTitle(approvalTitle(context, request))
      .setContentText(context.getString(R.string.viewer_approval_body, request.address, request.browser))
      .setStyle(
        NotificationCompat.BigTextStyle()
          .bigText(context.getString(R.string.viewer_approval_body, request.address, request.browser))
      )
      .setPriority(NotificationCompat.PRIORITY_HIGH)
      .setCategory(NotificationCompat.CATEGORY_MESSAGE)
      .setAutoCancel(true)
      .setTimeoutAfter(60_000L)
      .setContentIntent(openApp)
      .addAction(0, context.getString(R.string.viewer_approval_deny), actionIntent(ACTION_REJECT, 111))
      .addAction(0, context.getString(R.string.viewer_approval_allow), actionIntent(ACTION_APPROVE, 112))
      .build()
    runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification) }
  }

  private fun approvalTitle(context: Context, request: PendingViewerRequest): String =
    request.boardName?.let { context.getString(R.string.viewer_approval_title_named, it) }
      ?: context.getString(R.string.viewer_approval_title)

  fun cancelNotification(context: Context) {
    runCatching { NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID) }
  }

  private fun dp(context: Context, value: Int): Int =
    TypedValue.applyDimension(
      TypedValue.COMPLEX_UNIT_DIP,
      value.toFloat(),
      context.resources.displayMetrics,
    ).roundToInt()
}

/** Bildirimdeki Izin ver / Reddet dugmeleri. */
class ViewerApprovalReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val id = intent.getStringExtra(ViewerApprovalPrompter.EXTRA_REQUEST_ID) ?: return
    when (intent.action) {
      // Yok sayilan "Izin ver" dokunusunda bildirim kalir; yoksa istek bekler ama soru gorunmez.
      ViewerApprovalPrompter.ACTION_APPROVE -> if (!BroadcastSessionHub.approveViewer(id)) return
      ViewerApprovalPrompter.ACTION_REJECT -> BroadcastSessionHub.rejectViewer(id)
    }
    ViewerApprovalPrompter.cancelNotification(context)
  }
}
