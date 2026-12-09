package com.example.model

enum class DrawingTool {
  PEN,
  HIGHLIGHTER,
  ERASER,
}

enum class StrokeAuthor {
  TABLET,
  BROWSER,
}

data class NormalizedPoint(
  val x: Float,
  val y: Float,
  val pressure: Float = 1.0f,
) {
  fun clamped(): NormalizedPoint = NormalizedPoint(
    x = x.coerceIn(0f, 1f),
    y = y.coerceIn(0f, 1f),
    pressure = pressure.coerceIn(0.15f, 1.8f),
  )
}

data class AnnotationStroke(
  val id: String,
  val author: StrokeAuthor,
  val tool: DrawingTool,
  val colorHex: String,
  val normalizedWidth: Float,
  val points: List<NormalizedPoint>,
  val ephemeral: Boolean = false,
  val completedAtMillis: Long? = null,
  /** "" = tablet ekraninin ustu (iki tarafta da gorunur). Dolu ise yalnizca tahtadaki sayfaya aittir; tablette cizilmez. */
  val layer: String = "",
  /** "" = serbest cizgi (yumusatilir). "poly" = duz kirik cizgi (sekiller); kose yuvarlatilmaz. */
  val kind: String = "",
)

data class SharedBrushSettings(
  val selectedTool: DrawingTool = DrawingTool.PEN,
  val selectedColorHex: String = "#DC2626",
  val strokeScale: Float = 5f,
  val isEphemeralMode: Boolean = false,
  val isOverlayInteractiveDraw: Boolean = false,
)

data class StreamQualityConfig(
  val resolutionScalePercent: Int = 75,
  val fps: Int = 30,
  val qualityPercent: Int = 75,
) {
  fun sanitized(): StreamQualityConfig = StreamQualityConfig(
    resolutionScalePercent = resolutionScalePercent.coerceIn(35, 100),
    fps = fps.coerceIn(10, 60),
    qualityPercent = qualityPercent.coerceIn(25, 100),
  )

  /**
   * Computes target maximum bitrate in bps based on image/JPEG compression quality (25..100%),
   * resolution scale, and frame rate so lower settings use drastically less bandwidth and minimize latency.
   */
  val maxBitrateBps: Int
    get() {
      val qNorm = (qualityPercent.coerceIn(25, 100) / 100.0)
      val scaleFactor = (resolutionScalePercent.coerceIn(35, 100) / 100.0)
      val fpsFactor = (fps.coerceIn(10, 60) / 30.0).coerceIn(0.45, 1.5)
      // Ranges roughly from ~380 kbps (low data / ultra fast) up to ~6.2 Mbps (100% scale & quality)
      val rawBps = (5_200_000.0 * (qNorm * qNorm) * (0.45 + 0.55 * scaleFactor) * fpsFactor).toInt()
      return rawBps.coerceIn(350_000, 6_500_000)
    }

  val minBitrateBps: Int
    get() = (maxBitrateBps * 0.25).toInt().coerceIn(180_000, 1_200_000)
}

enum class BroadcastStatus {
  READY,
  STARTING,
  LIVE,
  PAUSED,
  ERROR,
}

data class BroadcastState(
  val status: BroadcastStatus = BroadcastStatus.READY,
  val localIp: String? = null,
  val port: Int = 8080,
  val connectedViewers: Int = 0,
  val latencyMs: Int? = null,
  val errorMessage: String? = null,
  val isAudioStreamEnabled: Boolean = false,
  /** Yayinin canliya gectigi an (System.nanoTime tabanli ms); ana ekrandaki sure icin. Yayin yokken null. */
  val liveSinceMs: Long? = null,
) {
  val streamUrl: String?
    get() = localIp?.let { "http://$it:$port" }
}
