package com.example.model

import org.json.JSONArray
import org.json.JSONObject

enum class SystemNavKey {
  BACK,
  HOME,
  RECENTS,
}

enum class TouchStreamPhase {
  START,
  MOVE,
  END,
}

sealed interface WsProtocolMessage {
  data object WebRtcReady : WsProtocolMessage
  data class WebRtcOffer(val sdp: String) : WsProtocolMessage
  data class WebRtcAnswer(val sdp: String) : WsProtocolMessage
  data class WebRtcIce(
    val sdpMid: String?,
    val sdpMLineIndex: Int,
    val candidate: String,
  ) : WsProtocolMessage

  data class Ping(val timestampMs: Long, val reportedRttMs: Int? = null) : WsProtocolMessage
  data class Pong(val timestampMs: Long, val reportedRttMs: Int? = null) : WsProtocolMessage

  data class StrokeStart(
    val id: String,
    val author: StrokeAuthor,
    val tool: DrawingTool,
    val colorHex: String,
    val normalizedWidth: Float,
    val point: NormalizedPoint,
    val ephemeral: Boolean = false,
    val layer: String = "",
    val kind: String = "",
  ) : WsProtocolMessage

  /** Birden fazla nokta tek iletide (tahta 30-50 ms'de bir toplu gonderir). */
  data class StrokePoints(
    val id: String,
    val points: List<NormalizedPoint>,
  ) : WsProtocolMessage

  /** Bitmis bir cizgiyi butun olarak ekler ya da ayni kimliktekinin yerine koyar (sekil, bolunmus cizgi, yinele). */
  data class StrokeSet(val stroke: AnnotationStroke) : WsProtocolMessage

  /** Yalnizca verilen katmandaki cizgileri siler ("" = ekran ustu). */
  data class LayerClear(val layer: String) : WsProtocolMessage

  data class StrokePoint(
    val id: String,
    val point: NormalizedPoint,
  ) : WsProtocolMessage

  data class StrokeEnd(val id: String) : WsProtocolMessage
  data class StrokeErase(val id: String) : WsProtocolMessage
  data object StrokeUndo : WsProtocolMessage
  data object CanvasClear : WsProtocolMessage

  /** Tabletteki yuzen sil dugmesi: tahta o an gosterdigi sayfayi temizler (Geri Al ile geri gelir). */
  data object BoardClearRequest : WsProtocolMessage
  /** Tahta: kalem tahtaya degiyor (on=true) / kalkti (on=false). Tablet yazarken goruntu kare hizini dusurur. */
  data class InkBusy(val on: Boolean) : WsProtocolMessage
  /** Tahtanin teshis satiri; tablet kayit dosyasina yazar. */
  data class ViewerDiag(val text: String) : WsProtocolMessage
  data class CanvasSnapshot(val strokes: List<AnnotationStroke>) : WsProtocolMessage

  // Remote Touch, Continuous Drag, Multi-Touch Pinch & System Navigation Messages
  data class RemoteTap(val point: NormalizedPoint) : WsProtocolMessage
  data class RemoteLongPress(val point: NormalizedPoint) : WsProtocolMessage
  data class RemoteSwipe(
    val points: List<NormalizedPoint>,
    val durationMs: Long,
  ) : WsProtocolMessage

  data class RemoteTouchStream(
    val phase: TouchStreamPhase,
    val point: NormalizedPoint,
    val startPoint: NormalizedPoint? = null,
  ) : WsProtocolMessage

  data class RemotePinch(
    val finger1Start: NormalizedPoint,
    val finger1End: NormalizedPoint,
    val finger2Start: NormalizedPoint,
    val finger2End: NormalizedPoint,
    val durationMs: Long = 110L,
  ) : WsProtocolMessage

  data class RemoteNavAction(val action: SystemNavKey) : WsProtocolMessage
  data class RemoteControlStatus(val enabled: Boolean) : WsProtocolMessage

  // Stream Quality & Speed Configuration Synchronization
  data class StreamQualityUpdate(val config: StreamQualityConfig) : WsProtocolMessage

  // Tablet Broadcast Lifecycle Status (READY, STARTING, LIVE, ERROR)
  data class BroadcastStatusUpdate(val status: BroadcastStatus) : WsProtocolMessage

  // Remote Request from Browser to Stop Tablet Broadcast
  data object StopBroadcastRequest : WsProtocolMessage

  // On-Demand Internal Audio Streaming Synchronization & PCM Frames
  data class AudioStreamStatus(
    val enabled: Boolean,
    val reason: String? = null,
  ) : WsProtocolMessage

  data class SetAudioStreamRequest(val enabled: Boolean) : WsProtocolMessage

  data class AudioPcmFrame(
    val sampleRate: Int,
    val base64Pcm: String,
  ) : WsProtocolMessage

  // Tablet Physical Screen State (on: true/false)
  data class TabletScreenState(val on: Boolean) : WsProtocolMessage

  /** Tabletteki kalem katmani gorunur mu (tahta cizgileri videoya giriyor mu)? */
  data class InkMirrorState(val on: Boolean) : WsProtocolMessage
}

object SignalingProtocol {

  fun encode(message: WsProtocolMessage): String {
    val obj = JSONObject()
    when (message) {
      WsProtocolMessage.WebRtcReady -> {
        obj.put("type", "webrtc_ready")
      }
      is WsProtocolMessage.WebRtcOffer -> {
        obj.put("type", "webrtc_offer")
        obj.put("sdp", message.sdp)
      }
      is WsProtocolMessage.WebRtcAnswer -> {
        obj.put("type", "webrtc_answer")
        obj.put("sdp", message.sdp)
      }
      is WsProtocolMessage.WebRtcIce -> {
        obj.put("type", "webrtc_ice")
        obj.put("sdpMid", message.sdpMid ?: "")
        obj.put("sdpMLineIndex", message.sdpMLineIndex)
        obj.put("candidate", message.candidate)
      }
      is WsProtocolMessage.Ping -> {
        obj.put("type", "ping")
        obj.put("ts", message.timestampMs)
        if (message.reportedRttMs != null) {
          obj.put("rtt", message.reportedRttMs)
        }
      }
      is WsProtocolMessage.Pong -> {
        obj.put("type", "pong")
        obj.put("ts", message.timestampMs)
        if (message.reportedRttMs != null) {
          obj.put("rtt", message.reportedRttMs)
        }
      }
      is WsProtocolMessage.StrokeStart -> {
        obj.put("type", "stroke_start")
        obj.put("id", message.id)
        obj.put("author", message.author.name)
        obj.put("tool", message.tool.name)
        obj.put("colorHex", message.colorHex)
        obj.put("normalizedWidth", message.normalizedWidth.toDouble())
        obj.put("x", message.point.x.toDouble())
        obj.put("y", message.point.y.toDouble())
        obj.put("p", message.point.pressure.toDouble())
        obj.put("ephemeral", message.ephemeral)
        if (message.layer.isNotEmpty()) obj.put("layer", message.layer)
        if (message.kind.isNotEmpty()) obj.put("kind", message.kind)
      }
      is WsProtocolMessage.StrokePoints -> {
        obj.put("type", "stroke_points")
        obj.put("id", message.id)
        obj.put("pts", encodeFlatPoints(message.points))
      }
      is WsProtocolMessage.StrokeSet -> {
        obj.put("type", "stroke_set")
        putStrokeFields(obj, message.stroke)
      }
      is WsProtocolMessage.LayerClear -> {
        obj.put("type", "layer_clear")
        obj.put("layer", message.layer)
      }
      is WsProtocolMessage.StrokePoint -> {
        obj.put("type", "stroke_point")
        obj.put("id", message.id)
        obj.put("x", message.point.x.toDouble())
        obj.put("y", message.point.y.toDouble())
        obj.put("p", message.point.pressure.toDouble())
      }
      is WsProtocolMessage.StrokeEnd -> {
        obj.put("type", "stroke_end")
        obj.put("id", message.id)
      }
      is WsProtocolMessage.StrokeErase -> {
        obj.put("type", "stroke_erase")
        obj.put("id", message.id)
      }
      WsProtocolMessage.StrokeUndo -> {
        obj.put("type", "stroke_undo")
      }
      WsProtocolMessage.CanvasClear -> {
        obj.put("type", "canvas_clear")
      }
      WsProtocolMessage.BoardClearRequest -> {
        obj.put("type", "board_clear")
      }
      is WsProtocolMessage.ViewerDiag -> {
        obj.put("type", "diag")
        obj.put("m", message.text)
      }
      is WsProtocolMessage.InkBusy -> {
        obj.put("type", "ink_busy")
        obj.put("on", message.on)
      }
      is WsProtocolMessage.CanvasSnapshot -> {
        obj.put("type", "canvas_snapshot")
        val arr = JSONArray()
        for (stroke in message.strokes) {
          val sObj = JSONObject()
          sObj.put("id", stroke.id)
          sObj.put("author", stroke.author.name)
          sObj.put("tool", stroke.tool.name)
          sObj.put("colorHex", stroke.colorHex)
          sObj.put("normalizedWidth", stroke.normalizedWidth.toDouble())
          sObj.put("ephemeral", stroke.ephemeral)
          if (stroke.layer.isNotEmpty()) sObj.put("layer", stroke.layer)
          if (stroke.kind.isNotEmpty()) sObj.put("kind", stroke.kind)
          sObj.put("done", stroke.completedAtMillis != null)
          val pts = JSONArray()
          for (pt in stroke.points) {
            val ptObj = JSONObject()
            ptObj.put("x", pt.x.toDouble())
            ptObj.put("y", pt.y.toDouble())
            ptObj.put("p", pt.pressure.toDouble())
            pts.put(ptObj)
          }
          sObj.put("points", pts)
          arr.put(sObj)
        }
        obj.put("strokes", arr)
      }
      is WsProtocolMessage.RemoteTap -> {
        obj.put("type", "remote_tap")
        obj.put("x", message.point.x.toDouble())
        obj.put("y", message.point.y.toDouble())
      }
      is WsProtocolMessage.RemoteLongPress -> {
        obj.put("type", "remote_long_press")
        obj.put("x", message.point.x.toDouble())
        obj.put("y", message.point.y.toDouble())
      }
      is WsProtocolMessage.RemoteSwipe -> {
        obj.put("type", "remote_swipe")
        obj.put("durationMs", message.durationMs)
        val pts = JSONArray()
        for (pt in message.points) {
          val ptObj = JSONObject()
          ptObj.put("x", pt.x.toDouble())
          ptObj.put("y", pt.y.toDouble())
          pts.put(ptObj)
        }
        obj.put("points", pts)
      }
      is WsProtocolMessage.RemoteTouchStream -> {
        obj.put("type", "remote_touch_stream")
        obj.put("phase", message.phase.name)
        obj.put("x", message.point.x.toDouble())
        obj.put("y", message.point.y.toDouble())
        if (message.startPoint != null) {
          obj.put("startX", message.startPoint.x.toDouble())
          obj.put("startY", message.startPoint.y.toDouble())
        }
      }
      is WsProtocolMessage.RemotePinch -> {
        obj.put("type", "remote_pinch")
        obj.put("f1sx", message.finger1Start.x.toDouble())
        obj.put("f1sy", message.finger1Start.y.toDouble())
        obj.put("f1ex", message.finger1End.x.toDouble())
        obj.put("f1ey", message.finger1End.y.toDouble())
        obj.put("f2sx", message.finger2Start.x.toDouble())
        obj.put("f2sy", message.finger2Start.y.toDouble())
        obj.put("f2ex", message.finger2End.x.toDouble())
        obj.put("f2ey", message.finger2End.y.toDouble())
        obj.put("durationMs", message.durationMs)
      }
      is WsProtocolMessage.RemoteNavAction -> {
        obj.put("type", "remote_nav")
        obj.put("action", message.action.name)
      }
      is WsProtocolMessage.RemoteControlStatus -> {
        obj.put("type", "remote_status")
        obj.put("enabled", message.enabled)
      }
      is WsProtocolMessage.StreamQualityUpdate -> {
        val cfg = message.config.sanitized()
        obj.put("type", "stream_config")
        obj.put("resolutionScale", cfg.resolutionScalePercent)
        obj.put("fps", cfg.fps)
        obj.put("quality", cfg.qualityPercent)
      }
      is WsProtocolMessage.BroadcastStatusUpdate -> {
        obj.put("type", "broadcast_status")
        obj.put("status", message.status.name)
      }
      WsProtocolMessage.StopBroadcastRequest -> {
        obj.put("type", "stop_broadcast")
      }
      is WsProtocolMessage.AudioStreamStatus -> {
        obj.put("type", "audio_state")
        obj.put("enabled", message.enabled)
        if (!message.reason.isNullOrBlank()) {
          obj.put("reason", message.reason)
        }
      }
      is WsProtocolMessage.SetAudioStreamRequest -> {
        obj.put("type", "set_audio_stream")
        obj.put("enabled", message.enabled)
      }
      is WsProtocolMessage.AudioPcmFrame -> {
        obj.put("type", "audio_frame")
        obj.put("sr", message.sampleRate)
        obj.put("pcm", message.base64Pcm)
      }
      is WsProtocolMessage.InkMirrorState -> {
        obj.put("type", "ink_mirror")
        obj.put("on", message.on)
      }
      is WsProtocolMessage.TabletScreenState -> {
        obj.put("type", "tablet_screen")
        obj.put("on", message.on)
      }
    }
    return obj.toString()
  }

  fun decode(rawJson: String): WsProtocolMessage? {
    return runCatching {
      val obj = JSONObject(rawJson)
      when (obj.optString("type")) {
        "webrtc_ready" -> WsProtocolMessage.WebRtcReady
        "webrtc_offer" -> WsProtocolMessage.WebRtcOffer(obj.getString("sdp"))
        "webrtc_answer" -> WsProtocolMessage.WebRtcAnswer(obj.getString("sdp"))
        "webrtc_ice" -> WsProtocolMessage.WebRtcIce(
          sdpMid = obj.optString("sdpMid").takeIf { it.isNotEmpty() },
          sdpMLineIndex = obj.optInt("sdpMLineIndex", 0),
          candidate = obj.getString("candidate"),
        )
        "ping" -> WsProtocolMessage.Ping(
          timestampMs = obj.optLong("ts", 0L),
          reportedRttMs = if (obj.has("rtt") && !obj.isNull("rtt")) obj.optInt("rtt") else null,
        )
        "pong" -> WsProtocolMessage.Pong(
          timestampMs = obj.optLong("ts", 0L),
          reportedRttMs = if (obj.has("rtt") && !obj.isNull("rtt")) obj.optInt("rtt") else null,
        )
        "stroke_start" -> WsProtocolMessage.StrokeStart(
          id = obj.getString("id"),
          author = parseAuthor(obj.optString("author")),
          tool = parseTool(obj.optString("tool")),
          colorHex = obj.optString("colorHex", "#FF3B5C"),
          normalizedWidth = obj.optDouble("normalizedWidth", 0.005).toFloat().coerceIn(0.001f, 0.08f),
          point = NormalizedPoint(
            x = obj.optDouble("x", 0.0).toFloat(),
            y = obj.optDouble("y", 0.0).toFloat(),
            pressure = obj.optDouble("p", 1.0).toFloat(),
          ).clamped(),
          ephemeral = obj.optBoolean("ephemeral", false),
          layer = obj.optString("layer", "").take(24),
          kind = obj.optString("kind", "").take(12),
        )
        "stroke_points" -> WsProtocolMessage.StrokePoints(
          id = obj.getString("id"),
          points = decodeFlatPoints(obj.optJSONArray("pts")),
        )
        "stroke_set" -> WsProtocolMessage.StrokeSet(
          AnnotationStroke(
            id = obj.getString("id"),
            author = parseAuthor(obj.optString("author")),
            tool = parseTool(obj.optString("tool")),
            colorHex = obj.optString("colorHex", "#FF3B5C"),
            normalizedWidth = obj.optDouble("normalizedWidth", 0.005).toFloat().coerceIn(0.001f, 0.08f),
            points = decodeFlatPoints(obj.optJSONArray("pts")),
            ephemeral = obj.optBoolean("ephemeral", false),
            completedAtMillis = System.currentTimeMillis(),
            layer = obj.optString("layer", "").take(24),
            kind = obj.optString("kind", "").take(12),
          )
        )
        "layer_clear" -> WsProtocolMessage.LayerClear(layer = obj.optString("layer", "").take(24))
        "stroke_point" -> WsProtocolMessage.StrokePoint(
          id = obj.getString("id"),
          point = NormalizedPoint(
            x = obj.optDouble("x", 0.0).toFloat(),
            y = obj.optDouble("y", 0.0).toFloat(),
            pressure = obj.optDouble("p", 1.0).toFloat(),
          ).clamped(),
        )
        "stroke_end" -> WsProtocolMessage.StrokeEnd(id = obj.getString("id"))
        "stroke_erase" -> WsProtocolMessage.StrokeErase(id = obj.getString("id"))
        "stroke_undo" -> WsProtocolMessage.StrokeUndo
        "canvas_clear" -> WsProtocolMessage.CanvasClear
        "board_clear" -> WsProtocolMessage.BoardClearRequest
        "ink_busy" -> WsProtocolMessage.InkBusy(obj.optBoolean("on", false))
        "diag" -> WsProtocolMessage.ViewerDiag(obj.optString("m", "").take(MAX_DIAG_LENGTH))
        "canvas_snapshot" -> {
          val arr = obj.optJSONArray("strokes") ?: JSONArray()
          val list = ArrayList<AnnotationStroke>(arr.length())
          val now = System.currentTimeMillis()
          for (i in 0 until arr.length()) {
            val sObj = arr.getJSONObject(i)
            val ptsArr = sObj.optJSONArray("points") ?: JSONArray()
            val pts = ArrayList<NormalizedPoint>(ptsArr.length())
            for (j in 0 until ptsArr.length()) {
              val p = ptsArr.getJSONObject(j)
              pts.add(
                NormalizedPoint(
                  x = p.optDouble("x", 0.0).toFloat(),
                  y = p.optDouble("y", 0.0).toFloat(),
                  pressure = p.optDouble("p", 1.0).toFloat(),
                ).clamped()
              )
            }
            val isEph = sObj.optBoolean("ephemeral", false)
            list.add(
              AnnotationStroke(
                id = sObj.getString("id"),
                author = parseAuthor(sObj.optString("author")),
                tool = parseTool(sObj.optString("tool")),
                colorHex = sObj.optString("colorHex", "#FF3B5C"),
                normalizedWidth = sObj.optDouble("normalizedWidth", 0.005).toFloat(),
                points = pts,
                ephemeral = isEph,
                completedAtMillis = if (isEph || sObj.optBoolean("done", false)) now else null,
                layer = sObj.optString("layer", "").take(24),
                kind = sObj.optString("kind", "").take(12),
              )
            )
          }
          WsProtocolMessage.CanvasSnapshot(list)
        }
        "remote_tap" -> WsProtocolMessage.RemoteTap(
          point = NormalizedPoint(
            x = obj.optDouble("x", 0.0).toFloat(),
            y = obj.optDouble("y", 0.0).toFloat(),
          ).clamped()
        )
        "remote_long_press" -> WsProtocolMessage.RemoteLongPress(
          point = NormalizedPoint(
            x = obj.optDouble("x", 0.0).toFloat(),
            y = obj.optDouble("y", 0.0).toFloat(),
          ).clamped()
        )
        "remote_swipe" -> {
          val ptsArr = obj.optJSONArray("points") ?: JSONArray()
          val pts = ArrayList<NormalizedPoint>(ptsArr.length())
          for (i in 0 until ptsArr.length()) {
            val p = ptsArr.getJSONObject(i)
            pts.add(
              NormalizedPoint(
                x = p.optDouble("x", 0.0).toFloat(),
                y = p.optDouble("y", 0.0).toFloat(),
              ).clamped()
            )
          }
          val duration = obj.optLong("durationMs", 180L).coerceIn(40L, 1500L)
          if (pts.size >= 2) WsProtocolMessage.RemoteSwipe(pts, duration) else null
        }
        "remote_touch_stream" -> {
          val rawPhase = obj.optString("phase", "MOVE")
          val phase = TouchStreamPhase.entries.firstOrNull {
            it.name.equals(rawPhase, ignoreCase = true)
          } ?: TouchStreamPhase.MOVE
          val pt = NormalizedPoint(
            x = obj.optDouble("x", 0.0).toFloat(),
            y = obj.optDouble("y", 0.0).toFloat(),
          ).clamped()
          val startPt = if (obj.has("startX") && obj.has("startY")) {
            NormalizedPoint(
              x = obj.optDouble("startX", pt.x.toDouble()).toFloat(),
              y = obj.optDouble("startY", pt.y.toDouble()).toFloat(),
            ).clamped()
          } else {
            null
          }
          WsProtocolMessage.RemoteTouchStream(phase = phase, point = pt, startPoint = startPt)
        }
        "remote_pinch" -> {
          WsProtocolMessage.RemotePinch(
            finger1Start = NormalizedPoint(
              x = obj.optDouble("f1sx", 0.4).toFloat(),
              y = obj.optDouble("f1sy", 0.5).toFloat(),
            ).clamped(),
            finger1End = NormalizedPoint(
              x = obj.optDouble("f1ex", 0.3).toFloat(),
              y = obj.optDouble("f1ey", 0.5).toFloat(),
            ).clamped(),
            finger2Start = NormalizedPoint(
              x = obj.optDouble("f2sx", 0.6).toFloat(),
              y = obj.optDouble("f2sy", 0.5).toFloat(),
            ).clamped(),
            finger2End = NormalizedPoint(
              x = obj.optDouble("f2ex", 0.7).toFloat(),
              y = obj.optDouble("f2ey", 0.5).toFloat(),
            ).clamped(),
            durationMs = obj.optLong("durationMs", 110L).coerceIn(45L, 600L),
          )
        }
        "remote_nav" -> {
          val rawAct = obj.optString("action")
          val navKey = SystemNavKey.entries.firstOrNull { it.name.equals(rawAct, ignoreCase = true) }
          navKey?.let { WsProtocolMessage.RemoteNavAction(it) }
        }
        "remote_status" -> WsProtocolMessage.RemoteControlStatus(
          enabled = obj.optBoolean("enabled", false),
        )
        "stream_config" -> WsProtocolMessage.StreamQualityUpdate(
          config = StreamQualityConfig(
            resolutionScalePercent = obj.optInt("resolutionScale", 75),
            fps = obj.optInt("fps", 30),
            qualityPercent = obj.optInt("quality", 75),
          ).sanitized()
        )
        "broadcast_status" -> {
          val rawStatus = obj.optString("status")
          val status = BroadcastStatus.entries.firstOrNull {
            it.name.equals(rawStatus, ignoreCase = true)
          } ?: BroadcastStatus.READY
          WsProtocolMessage.BroadcastStatusUpdate(status)
        }
        "stop_broadcast" -> WsProtocolMessage.StopBroadcastRequest
        "audio_state" -> WsProtocolMessage.AudioStreamStatus(
          enabled = obj.optBoolean("enabled", false),
          reason = obj.optString("reason").takeIf { it.isNotEmpty() },
        )
        "set_audio_stream" -> WsProtocolMessage.SetAudioStreamRequest(
          enabled = obj.optBoolean("enabled", false),
        )
        "audio_frame" -> {
          val sr = obj.optInt("sr", 24000)
          val pcm = obj.optString("pcm")
          if (pcm.isNotEmpty()) WsProtocolMessage.AudioPcmFrame(sr, pcm) else null
        }
        "tablet_screen" -> WsProtocolMessage.TabletScreenState(
          on = obj.optBoolean("on", true),
        )
        else -> null
      }
    }.getOrNull()
  }

  private const val MAX_POINTS_PER_MESSAGE = 6000
  const val MAX_DIAG_LENGTH = 400

  private fun encodeFlatPoints(points: List<NormalizedPoint>): JSONArray {
    val arr = JSONArray()
    for (pt in points) {
      arr.put(Math.round(pt.x * 100000.0) / 100000.0)
      arr.put(Math.round(pt.y * 100000.0) / 100000.0)
      arr.put(Math.round(pt.pressure * 100.0) / 100.0)
    }
    return arr
  }

  private fun decodeFlatPoints(arr: JSONArray?): List<NormalizedPoint> {
    if (arr == null) return emptyList()
    val count = (arr.length() / 3).coerceAtMost(MAX_POINTS_PER_MESSAGE)
    val out = ArrayList<NormalizedPoint>(count)
    for (i in 0 until count) {
      val x = arr.optDouble(i * 3, Double.NaN)
      val y = arr.optDouble(i * 3 + 1, Double.NaN)
      if (x.isNaN() || y.isNaN()) continue
      out.add(
        NormalizedPoint(
          x = x.toFloat(),
          y = y.toFloat(),
          pressure = arr.optDouble(i * 3 + 2, 1.0).toFloat(),
        ).clamped()
      )
    }
    return out
  }

  private fun putStrokeFields(obj: JSONObject, stroke: AnnotationStroke) {
    obj.put("id", stroke.id)
    obj.put("author", stroke.author.name)
    obj.put("tool", stroke.tool.name)
    obj.put("colorHex", stroke.colorHex)
    obj.put("normalizedWidth", stroke.normalizedWidth.toDouble())
    obj.put("ephemeral", stroke.ephemeral)
    if (stroke.layer.isNotEmpty()) obj.put("layer", stroke.layer)
    if (stroke.kind.isNotEmpty()) obj.put("kind", stroke.kind)
    obj.put("pts", encodeFlatPoints(stroke.points))
  }

  private fun parseAuthor(raw: String): StrokeAuthor =
    StrokeAuthor.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
      ?: StrokeAuthor.BROWSER

  private fun parseTool(raw: String): DrawingTool =
    DrawingTool.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
      ?: DrawingTool.PEN
}
