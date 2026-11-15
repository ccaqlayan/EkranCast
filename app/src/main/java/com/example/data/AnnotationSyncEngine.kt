package com.example.data

import com.example.model.AnnotationStroke
import com.example.model.DrawingTool
import com.example.model.NormalizedPoint
import com.example.model.StrokeAuthor
import com.example.model.WsProtocolMessage
import kotlin.math.hypot
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class OutboundWsEnvelope(
  val excludeClientId: String? = null,
  val message: WsProtocolMessage,
)

class AnnotationSyncEngine {
  private val lock = Any()

  private val _strokes = MutableStateFlow<List<AnnotationStroke>>(emptyList())
  val strokes: StateFlow<List<AnnotationStroke>> = _strokes.asStateFlow()

  private val _outboundMessages = MutableSharedFlow<OutboundWsEnvelope>(extraBufferCapacity = 512)
  val outboundMessages: SharedFlow<OutboundWsEnvelope> = _outboundMessages.asSharedFlow()

  fun startStroke(
    id: String,
    author: StrokeAuthor,
    tool: DrawingTool,
    colorHex: String,
    normalizedWidth: Float,
    startPoint: NormalizedPoint,
    ephemeral: Boolean = false,
    originClientId: String? = null,
    layer: String = "",
    kind: String = "",
  ) {
    val clamped = startPoint.clamped()
    val stroke = AnnotationStroke(
      id = id,
      author = author,
      tool = tool,
      colorHex = colorHex,
      normalizedWidth = normalizedWidth,
      points = listOf(clamped),
      ephemeral = ephemeral,
      completedAtMillis = null,
      layer = layer,
      kind = kind,
    )
    synchronized(lock) {
      _strokes.update { current ->
        val filtered = current.filterNot { it.id == id }
        filtered + stroke
      }
    }
    _outboundMessages.tryEmit(
      OutboundWsEnvelope(
        excludeClientId = originClientId,
        message = WsProtocolMessage.StrokeStart(
          id = id,
          author = author,
          tool = tool,
          colorHex = colorHex,
          normalizedWidth = normalizedWidth,
          point = clamped,
          ephemeral = ephemeral,
          layer = layer,
          kind = kind,
        ),
      )
    )
  }

  fun appendPoint(
    id: String,
    point: NormalizedPoint,
    originClientId: String? = null,
  ) {
    val clamped = point.clamped()
    var accepted = false
    synchronized(lock) {
      _strokes.update { current ->
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return@update current
        val target = current[idx]
        val last = target.points.lastOrNull()
        if (last != null && hypot(clamped.x - last.x, clamped.y - last.y) < 0.0006f) {
          return@update current
        }
        accepted = true
        val updated = target.copy(points = target.points + clamped)
        current.toMutableList().apply { set(idx, updated) }
      }
    }
    if (accepted) {
      _outboundMessages.tryEmit(
        OutboundWsEnvelope(
          excludeClientId = originClientId,
          message = WsProtocolMessage.StrokePoint(id = id, point = clamped),
        )
      )
    }
  }

  /** Toplu nokta ekler (tahtadan gelen stroke_points). Kabul edilen noktalar diger izleyicilere tek iletide aktarilir. */
  fun appendPoints(
    id: String,
    points: List<NormalizedPoint>,
    originClientId: String? = null,
  ) {
    if (points.isEmpty()) return
    var accepted: List<NormalizedPoint> = emptyList()
    synchronized(lock) {
      _strokes.update { current ->
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return@update current
        val target = current[idx]
        if (target.points.size >= MAX_POINTS_PER_STROKE) return@update current
        val room = MAX_POINTS_PER_STROKE - target.points.size
        val add = points.take(room).map { it.clamped() }
        accepted = add
        current.toMutableList().apply { set(idx, target.copy(points = target.points + add)) }
      }
    }
    if (accepted.isNotEmpty()) {
      _outboundMessages.tryEmit(
        OutboundWsEnvelope(
          excludeClientId = originClientId,
          message = WsProtocolMessage.StrokePoints(id = id, points = accepted),
        )
      )
    }
  }

  /** Bitmis bir cizgiyi ekler ya da ayni kimliktekinin yerine koyar (sirasini koruyarak). */
  fun setStroke(
    stroke: AnnotationStroke,
    originClientId: String? = null,
  ) {
    if (stroke.points.isEmpty()) return
    val finished = stroke.copy(
      points = stroke.points.take(MAX_POINTS_PER_STROKE),
      completedAtMillis = stroke.completedAtMillis ?: System.currentTimeMillis(),
    )
    synchronized(lock) {
      _strokes.update { current ->
        val idx = current.indexOfFirst { it.id == finished.id }
        if (idx >= 0) {
          current.toMutableList().apply { set(idx, finished) }
        } else {
          if (current.size >= MAX_STROKES) return@update current
          current + finished
        }
      }
    }
    _outboundMessages.tryEmit(
      OutboundWsEnvelope(
        excludeClientId = originClientId,
        message = WsProtocolMessage.StrokeSet(finished),
      )
    )
  }

  /** Yalnizca verilen katmandaki cizgileri siler ("" = ekran ustu). */
  fun clearLayer(layer: String, originClientId: String? = null) {
    synchronized(lock) {
      _strokes.update { current -> current.filterNot { it.layer == layer } }
    }
    _outboundMessages.tryEmit(
      OutboundWsEnvelope(
        excludeClientId = originClientId,
        message = WsProtocolMessage.LayerClear(layer),
      )
    )
  }

  fun finishStroke(
    id: String,
    completedAtMillis: Long = System.currentTimeMillis(),
    originClientId: String? = null,
  ) {
    synchronized(lock) {
      _strokes.update { current ->
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return@update current
        val target = current[idx]
        val updated = target.copy(completedAtMillis = completedAtMillis)
        current.toMutableList().apply { set(idx, updated) }
      }
    }
    _outboundMessages.tryEmit(
      OutboundWsEnvelope(
        excludeClientId = originClientId,
        message = WsProtocolMessage.StrokeEnd(id = id),
      )
    )
  }

  fun pruneExpiredEphemeralStrokes(nowMillis: Long = System.currentTimeMillis()): List<String> {
    val expiredIds = mutableListOf<String>()
    synchronized(lock) {
      _strokes.update { current ->
        if (current.none { it.ephemeral && it.completedAtMillis != null }) {
          return@update current
        }
        current.filterNot { stroke ->
          val completedAt = stroke.completedAtMillis
          val isExpired = stroke.ephemeral &&
            completedAt != null &&
            (nowMillis - completedAt) >= EPHEMERAL_TOTAL_MS
          if (isExpired) expiredIds.add(stroke.id)
          isExpired
        }
      }
    }
    return expiredIds
  }

  fun eraseAt(
    point: NormalizedPoint,
    hitRadiusNormalized: Float = 0.024f,
    originClientId: String? = null,
    onlyAuthor: StrokeAuthor? = null,
  ): List<String> {
    val clamped = point.clamped()
    val removedIds = mutableListOf<String>()
    synchronized(lock) {
      _strokes.update { current ->
        current.filterNot { stroke ->
          if (onlyAuthor != null && stroke.author != onlyAuthor) {
            return@filterNot false
          }
          // Tablet silgisi yalnizca ekran ustu katmani etkiler; tahtadaki sayfalara dokunmaz.
          if (stroke.layer.isNotEmpty()) {
            return@filterNot false
          }
          val hitRadius = maxOf(hitRadiusNormalized, stroke.normalizedWidth * 0.75f)
          val hit = isStrokeHit(stroke.points, clamped, hitRadius)
          if (hit) removedIds.add(stroke.id)
          hit
        }
      }
    }
    for (id in removedIds) {
      _outboundMessages.tryEmit(
        OutboundWsEnvelope(
          excludeClientId = originClientId,
          message = WsProtocolMessage.StrokeErase(id = id),
        )
      )
    }
    return removedIds
  }

  fun removeStrokeById(
    id: String,
    originClientId: String? = null,
  ) {
    var removed = false
    synchronized(lock) {
      _strokes.update { current ->
        val next = current.filterNot { it.id == id }
        removed = next.size != current.size
        next
      }
    }
    if (removed) {
      _outboundMessages.tryEmit(
        OutboundWsEnvelope(
          excludeClientId = originClientId,
          message = WsProtocolMessage.StrokeErase(id = id),
        )
      )
    }
  }

  fun undoLastStroke(
    originClientId: String? = null,
    onlyAuthor: StrokeAuthor? = StrokeAuthor.TABLET,
  ): String? {
    var removedId: String? = null
    synchronized(lock) {
      _strokes.update { current ->
        if (current.isEmpty()) return@update current
        val targetIndex = if (onlyAuthor == null) {
          current.lastIndex
        } else {
          current.indexOfLast { it.author == onlyAuthor && it.layer.isEmpty() }
        }
        if (targetIndex < 0) return@update current
        removedId = current[targetIndex].id
        current.toMutableList().apply { removeAt(targetIndex) }
      }
    }
    val id = removedId
    if (id != null) {
      _outboundMessages.tryEmit(
        OutboundWsEnvelope(
          excludeClientId = null,
          message = WsProtocolMessage.StrokeErase(id = id),
        )
      )
    }
    return id
  }

  fun clearAll(originClientId: String? = null) {
    // Yalnizca ekran ustu katman temizlenir; tahtadaki beyaz tahta sayfalari ayri katmanlardir.
    synchronized(lock) {
      _strokes.update { current -> current.filter { it.layer.isNotEmpty() } }
    }
    _outboundMessages.tryEmit(
      OutboundWsEnvelope(
        excludeClientId = originClientId,
        message = WsProtocolMessage.CanvasClear,
      )
    )
  }

  fun applyIncomingClientMessage(clientId: String, msg: WsProtocolMessage) {
    when (msg) {
      is WsProtocolMessage.StrokeStart -> {
        startStroke(
          id = msg.id,
          author = StrokeAuthor.BROWSER,
          tool = msg.tool,
          colorHex = msg.colorHex,
          normalizedWidth = msg.normalizedWidth,
          startPoint = msg.point,
          ephemeral = msg.ephemeral,
          originClientId = clientId,
          layer = msg.layer,
          kind = msg.kind,
        )
      }
      is WsProtocolMessage.StrokePoints -> {
        appendPoints(id = msg.id, points = msg.points, originClientId = clientId)
      }
      is WsProtocolMessage.StrokeSet -> {
        setStroke(stroke = msg.stroke.copy(author = StrokeAuthor.BROWSER), originClientId = clientId)
      }
      is WsProtocolMessage.LayerClear -> {
        clearLayer(layer = msg.layer, originClientId = clientId)
      }
      is WsProtocolMessage.StrokePoint -> {
        appendPoint(
          id = msg.id,
          point = msg.point,
          originClientId = clientId,
        )
      }
      is WsProtocolMessage.StrokeEnd -> {
        finishStroke(id = msg.id, originClientId = clientId)
      }
      is WsProtocolMessage.StrokeErase -> {
        removeStrokeById(id = msg.id, originClientId = clientId)
      }
      WsProtocolMessage.StrokeUndo -> {
        undoLastStroke(originClientId = clientId, onlyAuthor = StrokeAuthor.BROWSER)
      }
      WsProtocolMessage.CanvasClear -> {
        clearAll(originClientId = clientId)
      }
      else -> Unit
    }
  }

  private fun isStrokeHit(
    points: List<NormalizedPoint>,
    target: NormalizedPoint,
    radius: Float,
  ): Boolean {
    if (points.isEmpty()) return false
    if (points.size == 1) {
      return hypot(points[0].x - target.x, points[0].y - target.y) <= radius
    }
    for (i in 0 until points.size - 1) {
      val a = points[i]
      val b = points[i + 1]
      if (distancePointToSegment(target, a, b) <= radius) {
        return true
      }
    }
    return false
  }

  private fun distancePointToSegment(
    p: NormalizedPoint,
    a: NormalizedPoint,
    b: NormalizedPoint,
  ): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val lenSq = dx * dx + dy * dy
    if (lenSq <= 1e-8f) {
      return hypot(p.x - a.x, p.y - a.y)
    }
    val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq).coerceIn(0f, 1f)
    val projX = a.x + t * dx
    val projY = a.y + t * dy
    return hypot(p.x - projX, p.y - projY)
  }

  companion object {
    const val MAX_POINTS_PER_STROKE = 6000
    const val MAX_STROKES = 4000
    const val EPHEMERAL_HOLD_MS = 2200L
    const val EPHEMERAL_FADE_MS = 1000L
    const val EPHEMERAL_TOTAL_MS = EPHEMERAL_HOLD_MS + EPHEMERAL_FADE_MS

    fun computeEphemeralOpacity(stroke: AnnotationStroke, nowMillis: Long): Float {
      if (!stroke.ephemeral) return 1f
      val completedAt = stroke.completedAtMillis ?: return 1f
      val elapsed = nowMillis - completedAt
      return when {
        elapsed <= EPHEMERAL_HOLD_MS -> 1f
        elapsed >= EPHEMERAL_TOTAL_MS -> 0f
        else -> {
          val fadeElapsed = (elapsed - EPHEMERAL_HOLD_MS).toFloat()
          (1f - (fadeElapsed / EPHEMERAL_FADE_MS.toFloat())).coerceIn(0f, 1f)
        }
      }
    }
  }
}
