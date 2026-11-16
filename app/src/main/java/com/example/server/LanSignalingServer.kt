package com.example.server

import com.example.data.AnnotationSyncEngine
import com.example.data.BroadcastSessionHub
import com.example.model.SignalingProtocol
import com.example.model.WsProtocolMessage
import io.ktor.http.ContentType
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject

interface WebRtcSignalingBridge {
  fun onClientReady(clientId: String, sendToClient: (WsProtocolMessage) -> Unit)
  fun onClientAnswer(clientId: String, sdp: String)
  fun onClientIceCandidate(clientId: String, sdpMid: String?, sdpMLineIndex: Int, candidate: String)
  fun onClientDisconnected(clientId: String)
}

interface ViewerSession {
  val clientId: String
  suspend fun sendText(raw: String)

  /** Izleyici iletileri yetistiremeyince baglantiyi kapatir; izleyici yeniden baglanip anlik goruntuyu alir. */
  suspend fun close() = Unit
}

/**
 * Bir izleyiciye giden iletilerin kuyrugu. Tek bir coroutine sirayla gonderir; boylece teklif/ICE ve
 * cizgi noktalari hep yollandiklari sirada ulasir, yavas bir izleyici de bellegi sisiremez.
 */
private class ViewerOutbox(
  val session: ViewerSession,
  scope: CoroutineScope,
  private val onOverflow: (ViewerOutbox) -> Unit,
) {
  private class Outgoing(val raw: String, val isAudio: Boolean)

  private val channel = Channel<Outgoing>(OUTBOX_CAPACITY)
  private val queuedAudio = AtomicInteger(0)

  private val job: Job = scope.launch {
    for (item in channel) {
      if (item.isAudio) queuedAudio.decrementAndGet()
      runCatching { session.sendText(item.raw) }
    }
  }

  fun offer(raw: String) {
    if (!channel.trySend(Outgoing(raw, isAudio = false)).isSuccess && !channel.isClosedForSend) {
      onOverflow(this)
    }
  }

  /** Ses parcalari beklemeye alinmaz: kuyrukta zaten birkac parca varsa yenisi atilir. */
  fun offerAudio(raw: String) {
    if (queuedAudio.get() >= MAX_QUEUED_AUDIO_FRAMES) return
    queuedAudio.incrementAndGet()
    if (!channel.trySend(Outgoing(raw, isAudio = true)).isSuccess) {
      queuedAudio.decrementAndGet()
    }
  }

  fun shutdown() {
    channel.close()
  }

  fun cancelNow() {
    channel.close()
    job.cancel()
  }

  companion object {
    const val OUTBOX_CAPACITY = 2048
    const val MAX_QUEUED_AUDIO_FRAMES = 3
  }
}

class LanSignalingServer(
  private val syncEngine: AnnotationSyncEngine,
  initialSignalingBridge: WebRtcSignalingBridge? = null,
) {
  private val lock = Any()
  private val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val sessions = ConcurrentHashMap<String, ViewerOutbox>()

  @Volatile
  private var signalingBridge: WebRtcSignalingBridge? = initialSignalingBridge

  @Volatile
  private var lastQualityOriginClientId: String? = null

  private var engine: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
  private var broadcastCollectorJob: Job? = null
  private var a11yStatusJob: Job? = null
  private var streamQualityJob: Job? = null
  private var broadcastStatusJob: Job? = null
  private var audioStatusJob: Job? = null
  private var tabletScreenJob: Job? = null
  private var inkMirrorJob: Job? = null

  var boundPort: Int = 8080
    private set

  val isRunning: Boolean
    get() = synchronized(lock) { engine != null }

  fun attachSignalingBridge(bridge: WebRtcSignalingBridge?) {
    signalingBridge = bridge
    if (bridge != null) {
      // Immediately initiate WebRTC offer negotiation for any smartboard/browser already connected
      for (clientId in sessions.keys) {
        bridge.onClientReady(clientId) { msg ->
          sendToSession(clientId, msg)
        }
      }
    }
  }

  fun registerViewer(session: ViewerSession) {
    val outbox = ViewerOutbox(session, serverScope) { overflowed ->
      // Izleyici iletileri yetistiremiyor: baglantiyi kapat, yeniden baglaninca her seyi bastan alir.
      unregisterViewer(overflowed.session.clientId)
      serverScope.launch { runCatching { overflowed.session.close() } }
    }
    sessions.put(session.clientId, outbox)?.cancelNow()
    BroadcastSessionHub.updateConnectedViewers(sessions.size)

    val effectiveStatus = if (signalingBridge != null) {
      com.example.model.BroadcastStatus.LIVE
    } else {
      BroadcastSessionHub.broadcastState.value.status
    }

    // Ilk durum iletileri kuyruga hemen, sirasiyla konur; WebRTC teklifi hep bunlardan sonra gider.
    val initial = listOf(
      WsProtocolMessage.BroadcastStatusUpdate(status = effectiveStatus),
      WsProtocolMessage.CanvasSnapshot(syncEngine.strokes.value),
      WsProtocolMessage.RemoteControlStatus(enabled = BroadcastSessionHub.isAccessibilityEnabled.value),
      WsProtocolMessage.StreamQualityUpdate(config = BroadcastSessionHub.streamQuality.value),
      WsProtocolMessage.AudioStreamStatus(enabled = BroadcastSessionHub.isAudioStreamEnabled.value),
      WsProtocolMessage.TabletScreenState(on = BroadcastSessionHub.isTabletScreenOn.value),
      WsProtocolMessage.InkMirrorState(BroadcastSessionHub.isInkMirrorActive.value),
    )
    for (msg in initial) {
      outbox.offer(SignalingProtocol.encode(msg))
    }

    // If signalingBridge is active, also trigger onClientReady so WebRTC negotiation begins
    signalingBridge?.let { bridge ->
      bridge.onClientReady(session.clientId) { msg ->
        sendToSession(session.clientId, msg)
      }
    }
  }

  fun unregisterViewer(clientId: String) {
    val removed = sessions.remove(clientId)
    if (removed != null) {
      removed.shutdown()
      BroadcastSessionHub.updateConnectedViewers(sessions.size)
      signalingBridge?.onClientDisconnected(clientId)
    }
  }

  private fun broadcastEncoded(encoded: String, excludeClientId: String? = null) {
    for ((id, outbox) in sessions) {
      if (id == excludeClientId) continue
      outbox.offer(encoded)
    }
  }

  fun unregisterAllRemoteViewers() {
    val remoteIds = sessions.keys.filter { it.startsWith(REMOTE_CLIENT_PREFIX) }
    for (id in remoteIds) {
      unregisterViewer(id)
    }
  }

  fun ensureStarted(preferredPort: Int = 8080): Int {
    synchronized(lock) {
      if (engine != null) {
        return boundPort
      }
      return startInternal(preferredPort)
    }
  }

  fun start(preferredPort: Int = 8080): Int {
    synchronized(lock) {
      stopInternal()
      return startInternal(preferredPort)
    }
  }

  private fun startInternal(preferredPort: Int): Int {
    val portsToTry = listOf(preferredPort, 8081, 8082, 8888, 9090)
    var lastError: Throwable? = null

    for (candidatePort in portsToTry) {
      try {
        val created = buildServer(candidatePort)
        created.start(wait = false)
        engine = created
        boundPort = candidatePort
        BroadcastSessionHub.updatePort(candidatePort)
        startOutboundFanout()
        return candidatePort
      } catch (t: Throwable) {
        lastError = t
      }
    }
    throw IllegalStateException(
      "Yerel HTTP/WebSocket sunucusu başlatılamadı: ${lastError?.localizedMessage ?: "Port meşgul"}",
      lastError,
    )
  }

  private fun buildServer(
    port: Int,
  ): EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration> {
    return embeddedServer(CIO, host = "0.0.0.0", port = port) {
      install(WebSockets) {
        pingPeriod = 15.seconds
        timeout = 30.seconds
        maxFrameSize = 2L * 1024L * 1024L
        masking = false
      }

      routing {
        get("/") {
          call.response.headers.append("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0")
          call.response.headers.append("Pragma", "no-cache")
          call.response.headers.append("Expires", "0")
          call.respondText(
            text = WebViewerHtml.buildHtml(),
            contentType = ContentType.Text.Html,
          )
        }

        get("/health") {
          call.response.headers.append("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0")
          val statusName = BroadcastSessionHub.broadcastState.value.status.name
          call.respondText(
            text = """{"status":"ok","broadcastStatus":"$statusName","viewers":${sessions.size}}""",
            contentType = ContentType.Application.Json,
          )
        }

        webSocket("/ws") {
          val clientId = UUID.randomUUID().toString()
          val ktorSession = object : ViewerSession {
            override val clientId: String = clientId
            override suspend fun sendText(raw: String) {
              send(raw)
            }
            override suspend fun close() {
              this@webSocket.close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "Izleyici yetisemedi"))
            }
          }
          registerViewer(ktorSession)

          try {
            for (frame in incoming) {
              if (frame is Frame.Text) {
                val raw = frame.readText()
                handleRawClientFrame(clientId, raw)
              }
            }
          } finally {
            unregisterViewer(clientId)
          }
        }
      }
    }
  }

  fun handleRawClientFrame(
    clientId: String,
    raw: String,
  ) {
    val outbox = sessions[clientId] ?: return

    runCatching {
      val json = JSONObject(raw)
      if (json.optString("type") == "ping" && json.has("rtt") && !json.isNull("rtt")) {
        BroadcastSessionHub.updateLatencyMs(json.optInt("rtt"))
      }
    }

    val decoded = SignalingProtocol.decode(raw) ?: return
    when (decoded) {
      WsProtocolMessage.WebRtcReady -> {
        val bridge = signalingBridge
        if (bridge != null) {
          bridge.onClientReady(clientId) { msg ->
            sendToSession(clientId, msg)
          }
        } else {
          // Broadcast hasn't started yet; confirm current status so smartboard shows Connected Standby screen
          val statusMsg = WsProtocolMessage.BroadcastStatusUpdate(
            status = BroadcastSessionHub.broadcastState.value.status,
          )
          outbox.offer(SignalingProtocol.encode(statusMsg))
        }
      }
      is WsProtocolMessage.WebRtcAnswer -> {
        signalingBridge?.onClientAnswer(clientId, decoded.sdp)
      }
      is WsProtocolMessage.WebRtcIce -> {
        signalingBridge?.onClientIceCandidate(
          clientId = clientId,
          sdpMid = decoded.sdpMid,
          sdpMLineIndex = decoded.sdpMLineIndex,
          candidate = decoded.candidate,
        )
      }
      is WsProtocolMessage.Ping -> {
        decoded.reportedRttMs?.let { BroadcastSessionHub.updateLatencyMs(it) }
        val pong = WsProtocolMessage.Pong(timestampMs = decoded.timestampMs)
        outbox.offer(SignalingProtocol.encode(pong))
      }
      is WsProtocolMessage.RemoteTap,
      is WsProtocolMessage.RemoteLongPress,
      is WsProtocolMessage.RemoteSwipe,
      is WsProtocolMessage.RemoteTouchStream,
      is WsProtocolMessage.RemotePinch,
      is WsProtocolMessage.RemoteNavAction -> {
        val dispatched = BroadcastSessionHub.handleRemoteControlMessage(decoded)
        if (!dispatched) {
          val disabledNotice = WsProtocolMessage.RemoteControlStatus(enabled = false)
          outbox.offer(SignalingProtocol.encode(disabledNotice))
        }
      }
      is WsProtocolMessage.StreamQualityUpdate -> {
        lastQualityOriginClientId = clientId
        BroadcastSessionHub.updateStreamQuality(decoded.config)
      }
      is WsProtocolMessage.SetAudioStreamRequest -> {
        val resultMsg = BroadcastSessionHub.handleRemoteAudioStreamRequest(decoded.enabled)
        if (!resultMsg.enabled && resultMsg.reason != null) {
          outbox.offer(SignalingProtocol.encode(resultMsg))
        }
      }
      WsProtocolMessage.StopBroadcastRequest -> {
        BroadcastSessionHub.requestStopBroadcastFromRemote()
      }
      else -> {
        syncEngine.applyIncomingClientMessage(clientId, decoded)
      }
    }
  }

  fun broadcastAudioFrame(frame: WsProtocolMessage.AudioPcmFrame) {
    if (sessions.isEmpty()) return
    val encoded = SignalingProtocol.encode(frame)
    for ((_, outbox) in sessions) {
      outbox.offerAudio(encoded)
    }
  }

  fun broadcastAudioStatus(status: WsProtocolMessage.AudioStreamStatus) {
    if (sessions.isEmpty()) return
    broadcastEncoded(SignalingProtocol.encode(status))
  }

  private fun startOutboundFanout() {
    broadcastCollectorJob?.cancel()
    broadcastCollectorJob = serverScope.launch {
      syncEngine.outboundMessages.collect { envelope ->
        broadcastEncoded(SignalingProtocol.encode(envelope.message), envelope.excludeClientId)
      }
    }

    a11yStatusJob?.cancel()
    a11yStatusJob = serverScope.launch {
      BroadcastSessionHub.isAccessibilityEnabled.collect { enabled ->
        broadcastEncoded(SignalingProtocol.encode(WsProtocolMessage.RemoteControlStatus(enabled)))
      }
    }

    streamQualityJob?.cancel()
    streamQualityJob = serverScope.launch {
      BroadcastSessionHub.streamQuality.collect { config ->
        val originId = lastQualityOriginClientId
        lastQualityOriginClientId = null
        broadcastEncoded(SignalingProtocol.encode(WsProtocolMessage.StreamQualityUpdate(config)), originId)
      }
    }

    broadcastStatusJob?.cancel()
    broadcastStatusJob = serverScope.launch {
      BroadcastSessionHub.broadcastState
        .map { it.status }
        .distinctUntilChanged()
        .collect { status ->
          broadcastEncoded(SignalingProtocol.encode(WsProtocolMessage.BroadcastStatusUpdate(status)))
        }
    }

    audioStatusJob?.cancel()
    audioStatusJob = serverScope.launch {
      BroadcastSessionHub.isAudioStreamEnabled.collect { enabled ->
        broadcastEncoded(SignalingProtocol.encode(WsProtocolMessage.AudioStreamStatus(enabled)))
      }
    }

    inkMirrorJob?.cancel()
    inkMirrorJob = serverScope.launch {
      BroadcastSessionHub.isInkMirrorActive.collect { active ->
        broadcastEncoded(SignalingProtocol.encode(WsProtocolMessage.InkMirrorState(on = active)))
      }
    }

    tabletScreenJob?.cancel()
    tabletScreenJob = serverScope.launch {
      BroadcastSessionHub.isTabletScreenOn.collect { screenOn ->
        broadcastEncoded(SignalingProtocol.encode(WsProtocolMessage.TabletScreenState(on = screenOn)))
      }
    }
  }

  fun sendToSession(clientId: String, message: WsProtocolMessage) {
    val outbox = sessions[clientId] ?: return
    outbox.offer(SignalingProtocol.encode(message))
  }

  fun stop() {
    synchronized(lock) {
      stopInternal()
    }
  }

  private fun stopInternal() {
    broadcastCollectorJob?.cancel()
    broadcastCollectorJob = null
    a11yStatusJob?.cancel()
    a11yStatusJob = null
    streamQualityJob?.cancel()
    streamQualityJob = null
    broadcastStatusJob?.cancel()
    broadcastStatusJob = null
    audioStatusJob?.cancel()
    audioStatusJob = null
    tabletScreenJob?.cancel()
    tabletScreenJob = null
    inkMirrorJob?.cancel()
    inkMirrorJob = null
    for ((_, outbox) in sessions) {
      outbox.cancelNow()
    }
    sessions.clear()
    BroadcastSessionHub.updateConnectedViewers(0)
    runCatching { engine?.stop(gracePeriodMillis = 150, timeoutMillis = 400) }
    engine = null
    BroadcastSessionHub.onLanServerStateChanged()
  }

  fun release() {
    stop()
    serverScope.cancel()
  }

  companion object {
    const val REMOTE_CLIENT_PREFIX = "kopru:"
  }
}
