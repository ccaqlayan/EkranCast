package com.example.server

import com.example.data.AnnotationSyncEngine
import com.example.data.BroadcastSessionHub
import com.example.data.PendingViewerRequest
import com.example.model.SignalingProtocol
import com.example.model.WsProtocolMessage
import com.example.service.UsbVideoClient
import com.example.service.UsbVideoHub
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
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
  private class Outgoing(val raw: String, val isAudio: Boolean, val activateDirect: Boolean = false)

  private val channel = Channel<Outgoing>(OUTBOX_CAPACITY)
  private val queuedAudio = AtomicInteger(0)

  /** WebRTC veri kanali (yerel ag) acikken iletileri koprü yerine oradan gonderen islev. */
  @Volatile
  private var direct: ((String) -> Boolean)? = null

  /** Gecis isareti koprüden gittikten sonra true olur; o ana kadar iletiler koprüden gider (sira bozulmasin). */
  @Volatile
  private var directActive = false

  private val job: Job = scope.launch {
    for (item in channel) {
      if (item.isAudio) queuedAudio.decrementAndGet()
      if (item.activateDirect) {
        if (direct != null) {
          runCatching { session.sendText(item.raw) }
          directActive = direct != null
        }
        continue
      }
      if (directActive && trySendDirect(item.raw)) continue
      runCatching { session.sendText(item.raw) }
    }
  }

  private fun trySendDirect(raw: String): Boolean {
    val sender = direct ?: return false
    // Buyuk iletiler ve WebRTC kurulum iletileri hep koprüden gider (yeni baglanti kurulurken kanal kapanabilir).
    if (raw.length > MAX_DIRECT_CHARS || raw.startsWith(WEBRTC_TYPE_PREFIX)) return false
    return runCatching { sender(raw) }.getOrDefault(false)
  }

  /** Veri kanali acildi: once koprüden gecis isareti gider, sonraki iletiler kanaldan. */
  fun enableDirect(sender: (String) -> Boolean) {
    directActive = false
    direct = sender
    if (!channel.trySend(Outgoing(DIRECT_SWITCH_MARKER, isAudio = false, activateDirect = true)).isSuccess) {
      direct = null
    }
  }

  fun disableDirect() {
    directActive = false
    direct = null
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
    const val MAX_DIRECT_CHARS = 120_000
    const val DIRECT_SWITCH_MARKER = """{"type":"dc_switch"}"""
    const val WEBRTC_TYPE_PREFIX = """{"type":"webrtc_"""
  }
}

/** Tahtanin veri kanalindan gelen iletiler, gecis isareti koprüden gelene kadar bekletilir (sira bozulmasin). */
private class InboundDirectState {
  var switched = false
  val pending = ArrayList<String>()
  var flushJob: Job? = null
}

class LanSignalingServer(
  private val syncEngine: AnnotationSyncEngine,
  initialSignalingBridge: WebRtcSignalingBridge? = null,
  private val accessKeyProvider: () -> String? = { BroadcastSessionHub.currentLanAccessKey() },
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

  /** USB kablodan (adb forward, 127.0.0.1) bagli izleme sayfasi sayisi; tahtadaki program /health'ten okur. */
  private val usbViewerCount = AtomicInteger(0)
  private var audioStatusJob: Job? = null
  private var tabletScreenJob: Job? = null
  private var inkMirrorJob: Job? = null
  private var usbHostJob: Job? = null

  /** Tablette onaylanan tarayicilara verilen jetonlar; uygulama sureci boyunca gecerli. */
  private val approvedTokens: MutableSet<String> = ConcurrentHashMap.newKeySet()
  private val pendingDecisions = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
  private val requestTimesByAddress = HashMap<String, ArrayDeque<Long>>()
  private val secureRandom = SecureRandom()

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
    inboundDirect.remove(clientId)?.let { st -> synchronized(st) { st.flushJob?.cancel() } }
    val removed = sessions.remove(clientId)
    BroadcastSessionHub.setBoardInking(clientId, false)
    if (removed != null) {
      removed.shutdown()
      BroadcastSessionHub.updateConnectedViewers(sessions.size)
      signalingBridge?.onClientDisconnected(clientId)
    }
  }

  /** Butun izleyicilere (tahtalara) sirali kuyruktan bir ileti yollar. */
  fun broadcastMessage(message: WsProtocolMessage) {
    broadcastEncoded(SignalingProtocol.encode(message))
  }

  private fun broadcastEncoded(encoded: String, excludeClientId: String? = null) {
    for ((id, outbox) in sessions) {
      if (id == excludeClientId) continue
      outbox.offer(encoded)
    }
  }

  /** Site koprusu uzerinden bagli izleyici (tahta) sayisi. */
  fun remoteViewerCount(): Int = sessions.keys.count { it.startsWith(REMOTE_CLIENT_PREFIX) }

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
          // Yerel adresten yoklama = bilgisayardaki EkranCast USB programi (adb yonlendirmesi): kablo takili.
          if (isLoopbackAddress(call.request.local.remoteAddress)) BroadcastSessionHub.noteUsbHostSeen()
          val statusName = BroadcastSessionHub.broadcastState.value.status.name
          call.respondText(
            text = """{"status":"ok","app":"ekrancast","broadcastStatus":"$statusName","viewers":${sessions.size},""" +
              """"usbVideo":true,"usbViewers":${usbViewerCount.get()},"usbClients":${UsbVideoHub.clientCount.value}}""",
            contentType = ContentType.Application.Json,
          )
        }

        webSocket("/ws") {
          val clientId = UUID.randomUUID().toString()
          val accessKey = call.request.queryParameters["a"]
          val approvalToken = call.request.queryParameters["j"]
          if (!isAuthorized(accessKey, approvalToken)) {
            val address = call.request.local.remoteAddress
            val browser = describeBrowser(call.request.headers["User-Agent"]) +
              if (isLoopbackAddress(address)) " · USB kablo" else ""
            val newToken = awaitViewerApproval(this, clientId, address, browser) ?: return@webSocket
            send(authOkMessage(newToken))
          }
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
          val viaUsb = isLoopbackAddress(call.request.local.remoteAddress)
          if (viaUsb) usbViewerCount.incrementAndGet()
          sessions[clientId]?.let { outbox ->
            outbox.offer(usbHostMessage(BroadcastSessionHub.isUsbHostAttached.value))
            if (viaUsb) lanAddressMessage()?.let { outbox.offer(it) }
          }

          try {
            for (frame in incoming) {
              if (frame is Frame.Text) {
                val raw = frame.readText()
                handleRawClientFrame(clientId, raw)
              }
            }
          } finally {
            if (viaUsb) usbViewerCount.decrementAndGet()
            unregisterViewer(clientId)
          }
        }

        // USB kablo (adb forward) ile bagli tahtaya H.264 goruntu. Kalem iletileri beklemesin diye /ws'ten ayri.
        // Onay /ws uzerinden alinir; burada yalnizca anahtar ya da onay jetonu kabul edilir.
        webSocket("/usbvideo") {
          if (!isAuthorized(call.request.queryParameters["a"], call.request.queryParameters["j"])) {
            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "yetkisiz"))
            return@webSocket
          }
          val out = Channel<Frame>(capacity = USB_VIDEO_QUEUE)
          val client = UsbWebSocketClient(out)
          val sender = launch {
            for (f in out) {
              client.takeConfig()?.let { send(Frame.Text(it)) }
              send(f)
            }
          }
          UsbVideoHub.register(client)
          try {
            for (frame in incoming) {
              if (frame is Frame.Text && frame.readText().contains("\"usb_keyframe\"")) {
                UsbVideoHub.requestKeyframe()
              }
            }
          } finally {
            UsbVideoHub.unregister(client)
            out.close()
            sender.cancel()
          }
        }
      }
    }
  }

  /** Anahtar (karekodla/hatirlanan tabletle gelen) ya da daha once onaylanmis jeton varsa onaysiz girilir. */
  internal fun isAuthorized(accessKey: String?, approvalToken: String?): Boolean {
    val expected = accessKeyProvider()
    if (!accessKey.isNullOrEmpty() && expected != null &&
      MessageDigest.isEqual(accessKey.toByteArray(), expected.toByteArray())
    ) {
      return true
    }
    return !approvalToken.isNullOrEmpty() && approvalToken in approvedTokens
  }

  /** Ayni adresten dakikada en cok [MAX_REQUESTS_PER_MINUTE] onay istegi. */
  internal fun allowApprovalRequestFrom(address: String, nowMs: Long = System.currentTimeMillis()): Boolean {
    synchronized(requestTimesByAddress) {
      val times = requestTimesByAddress.getOrPut(address) { ArrayDeque() }
      while (times.isNotEmpty() && nowMs - times.first() > 60_000L) times.removeFirst()
      if (times.size >= MAX_REQUESTS_PER_MINUTE) return false
      times.addLast(nowMs)
      return true
    }
  }

  /**
   * Anahtarsiz baglanan tarayiciyi tablette onaya sunar. Onaylanirsa yeni jetonu, reddedilir,
   * zaman asimina ugrar ya da tarayici ayrilirsa null doner (bu durumda baglanti kapatilmistir).
   */
  private suspend fun awaitViewerApproval(
    ws: DefaultWebSocketServerSession,
    clientId: String,
    address: String,
    browser: String,
  ): String? {
    if (!allowApprovalRequestFrom(address)) {
      denyAndClose(ws, "cok_fazla_istek")
      return null
    }
    val decision = CompletableDeferred<Boolean>()
    val accepted = synchronized(pendingDecisions) {
      if (pendingDecisions.size >= MAX_PENDING_APPROVALS) {
        false
      } else {
        pendingDecisions[clientId] = decision
        true
      }
    }
    if (!accepted) {
      denyAndClose(ws, "mesgul")
      return null
    }
    BroadcastSessionHub.addPendingViewerRequest(PendingViewerRequest(clientId, address, browser))
    try {
      runCatching { ws.send("""{"type":"auth_pending"}""") }
      // Bekleme sirasinda tarayicinin iletileri islenmez; yalnizca baglantinin kopup kopmadigi izlenir.
      val drain = ws.launch {
        try {
          for (ignored in ws.incoming) Unit
        } finally {
          decision.complete(false)
        }
      }
      val approved = withTimeoutOrNull(APPROVAL_TIMEOUT_MS) { decision.await() }
      drain.cancel()
      if (approved != true) {
        denyAndClose(ws, if (approved == null) "zaman_asimi" else "reddedildi")
        return null
      }
      val token = newApprovalToken()
      approvedTokens.add(token)
      return token
    } finally {
      pendingDecisions.remove(clientId)
      BroadcastSessionHub.removePendingViewerRequest(clientId)
    }
  }

  private suspend fun denyAndClose(ws: DefaultWebSocketServerSession, reason: String) {
    runCatching { ws.send("""{"type":"auth_denied","reason":"$reason"}""") }
    runCatching { ws.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, reason)) }
  }

  fun resolvePendingViewer(id: String, approved: Boolean) {
    pendingDecisions[id]?.complete(approved)
  }

  private fun newApprovalToken(): String {
    val bytes = ByteArray(16)
    secureRandom.nextBytes(bytes)
    return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
  }

  private fun authOkMessage(token: String): String = """{"type":"auth_ok","j":"$token"}"""

  private val inboundDirect = ConcurrentHashMap<String, InboundDirectState>()

  /**
   * Koprüden gelen izleyici icin WebRTC veri kanali (yerel ag) acildi ya da kapandi. Aciksa iletiler
   * koprü (site sunucusu) yerine dogrudan gider; gecikme yerel ag duzeyine iner. Kapaninca koprüye donulur.
   */
  fun setDirectTransport(clientId: String, sender: ((String) -> Boolean)?) {
    val outbox = sessions[clientId] ?: return
    if (sender == null) {
      outbox.disableDirect()
      inboundDirect.remove(clientId)?.let { st -> synchronized(st) { st.flushJob?.cancel() } }
    } else {
      // Gelen yonun durumu kapanista sifirlanir; burada dokunulmaz (tahtanin isareti kanal acilmadan gelmis olabilir).
      outbox.enableDirect(sender)
    }
  }

  /** Tahtanin veri kanalindan gelen ileti. Gecis isareti koprüden gelene kadar (en cok 1 sn) bekletilir. */
  fun handleDirectFrame(clientId: String, raw: String) {
    if (!sessions.containsKey(clientId)) return
    val st = inboundDirect.getOrPut(clientId) { InboundDirectState() }
    synchronized(st) {
      if (st.switched) {
        handleRawClientFrame(clientId, raw)
        return
      }
      if (st.pending.size < MAX_PENDING_DIRECT_FRAMES) st.pending.add(raw)
      if (st.flushJob == null) {
        st.flushJob = serverScope.launch {
          delay(DIRECT_SWITCH_WAIT_MS)
          flushInboundDirect(clientId)
        }
      }
    }
  }

  private fun flushInboundDirect(clientId: String) {
    val st = inboundDirect.getOrPut(clientId) { InboundDirectState() }
    synchronized(st) {
      if (st.switched) return
      st.switched = true
      st.flushJob?.cancel()
      st.flushJob = null
      val queued = st.pending.toList()
      st.pending.clear()
      for (frame in queued) handleRawClientFrame(clientId, frame)
    }
  }

  fun handleRawClientFrame(
    clientId: String,
    raw: String,
  ) {
    val outbox = sessions[clientId] ?: return

    // Tahta veri kanalina gecti: koprüden gelen son ileti bu; kanaldan bekletilenler simdi islenir.
    if (raw.length < 64 && raw.contains("\"dc_switch\"")) {
      flushInboundDirect(clientId)
      return
    }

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
      is WsProtocolMessage.InkBusy -> {
        BroadcastSessionHub.setBoardInking(clientId, decoded.on)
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

    usbHostJob?.cancel()
    usbHostJob = serverScope.launch {
      BroadcastSessionHub.isUsbHostAttached.collect { on -> broadcastEncoded(usbHostMessage(on)) }
    }
  }

  /**
   * Kablo durumu: Wi-Fi'ye gecmis (USB'den gelen) sayfa, kablo yeniden takilinca localhost'a doner.
   */
  private fun usbHostMessage(on: Boolean): String = """{"type":"usb_host","on":$on}"""

  /**
   * USB sayfasina tabletin Wi-Fi adresi ve erisim anahtari: kablo cikinca sayfa onay sormadan Wi-Fi'ye gecer.
   * Yalnizca zaten yetkili (anahtarla ya da tablette onaylanmis) yerel izleyiciye gider.
   */
  private fun lanAddressMessage(): String? {
    val ip = BroadcastSessionHub.broadcastState.value.localIp?.trim()
    val key = accessKeyProvider()
    if (ip.isNullOrEmpty() || key.isNullOrEmpty() || !LAN_IPV4.matches(ip) || !HEX_KEY.matches(key)) return null
    return """{"type":"lan_address","ip":"$ip","port":$boundPort,"key":"$key"}"""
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
    usbHostJob?.cancel()
    usbHostJob = null
    inkMirrorJob?.cancel()
    inkMirrorJob = null
    for ((_, outbox) in sessions) {
      outbox.cancelNow()
    }
    sessions.clear()
    for ((_, decision) in pendingDecisions) {
      decision.complete(false)
    }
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
    private const val MAX_PENDING_APPROVALS = 3
    private const val MAX_REQUESTS_PER_MINUTE = 5
    private const val APPROVAL_TIMEOUT_MS = 60_000L
    private const val DIRECT_SWITCH_WAIT_MS = 1_000L
    private const val MAX_PENDING_DIRECT_FRAMES = 500

    /** Onay ekraninda gosterilecek kisa tarayici adi, or. "Chrome · Windows". */
    internal fun describeBrowser(userAgent: String?): String {
      val ua = userAgent.orEmpty()
      val browser = when {
        ua.contains("Edg/") -> "Edge"
        ua.contains("OPR/") -> "Opera"
        ua.contains("Firefox/") -> "Firefox"
        ua.contains("Chrome/") -> "Chrome"
        ua.contains("Safari/") -> "Safari"
        else -> "Tarayıcı"
      }
      val os = when {
        ua.contains("Windows") -> "Windows"
        ua.contains("Android") -> "Android"
        ua.contains("iPhone") || ua.contains("iPad") -> "iOS"
        ua.contains("CrOS") -> "ChromeOS"
        ua.contains("Mac OS") -> "macOS"
        ua.contains("Linux") -> "Linux"
        else -> null
      }
      return if (os != null) "$browser · $os" else browser
    }

    /** USB goruntu kuyrugu (kare). Tahta yetisemezse kareler atilir, gecikme birikmez. */
    internal const val USB_VIDEO_QUEUE = 3

    /** Tabletin kendisinden (adb forward ile USB kablodan) gelen baglanti mi? */
    internal fun isLoopbackAddress(address: String): Boolean =
      address == "127.0.0.1" || address == "::1" || address == "0:0:0:0:0:0:0:1" || address.startsWith("127.")

    private val LAN_IPV4 = Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$""")
    private val HEX_KEY = Regex("""^[0-9a-f]{32}$""")
  }
}

/**
 * Bir USB goruntu baglantisinin kuyrugu. Kuyruk dolunca kare atilir ve bir sonraki anahtar kareye kadar ara kareler
 * gonderilmez (tahtanin cozucusu eksik kareyle bozulmasin). Yapilandirma iletisi bir sonraki kareden once gider.
 */
internal class UsbWebSocketClient(private val out: Channel<Frame>) : UsbVideoClient {
  @Volatile
  private var needKey = true

  @Volatile
  private var pendingConfig: String? = null

  override fun offerPacket(packet: ByteArray, key: Boolean): Boolean {
    if (needKey && !key) return true
    if (!out.trySend(Frame.Binary(true, packet)).isSuccess) {
      needKey = true
      return false
    }
    if (key) needKey = false
    return true
  }

  override fun offerConfig(configJson: String) {
    pendingConfig = configJson
    needKey = true
  }

  fun takeConfig(): String? {
    val c = pendingConfig ?: return null
    pendingConfig = null
    return c
  }
}
