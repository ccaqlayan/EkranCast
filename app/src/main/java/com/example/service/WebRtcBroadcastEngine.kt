package com.example.service

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.os.Build
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.WindowManager
import com.example.data.BroadcastSessionHub
import com.example.model.StreamQualityConfig
import com.example.model.WsProtocolMessage
import com.example.server.LanSignalingServer
import com.example.server.WebRtcSignalingBridge
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import org.webrtc.CapturerObserver
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

internal data class CropRect(
  val cropX: Int,
  val cropY: Int,
  val cropW: Int,
  val cropH: Int,
)

internal fun isAspectRatioMismatched(
  srcW: Int,
  srcH: Int,
  dstW: Int,
  dstH: Int,
  tolerance: Float = 0.02f,
): Boolean {
  if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) return false
  val srcRatio = srcW.toFloat() / srcH.toFloat()
  val dstRatio = dstW.toFloat() / dstH.toFloat()
  return abs(srcRatio - dstRatio) / dstRatio.coerceAtLeast(0.0001f) > tolerance
}

/** Ekranla ayni oranda, uzun kenari en cok 1440 olan, cift sayili yakalama boyutu. */
internal fun computeAspectExactCaptureSize(rawW: Int, rawH: Int, maxLongEdge: Int = 1440): Pair<Int, Int> {
  val safeW = rawW.coerceAtLeast(2)
  val safeH = rawH.coerceAtLeast(2)
  val scale = minOf(1.0f, maxLongEdge.toFloat() / maxOf(safeW, safeH))
  val w = (((safeW * scale) / 2f).roundToInt() * 2).coerceAtLeast(2)
  val h = (((safeH * scale) / 2f).roundToInt() * 2).coerceAtLeast(2)
  return w to h
}

internal fun computeAspectPreservingCrop(
  srcW: Int,
  srcH: Int,
  screenW: Int,
  screenH: Int,
): CropRect {
  val safeSrcW = srcW.coerceAtLeast(2)
  val safeSrcH = srcH.coerceAtLeast(2)
  val ekranOrani = screenW.coerceAtLeast(1).toFloat() / screenH.coerceAtLeast(1).toFloat()
  val yuzeyOrani = safeSrcW.toFloat() / safeSrcH.toFloat()

  val rawCropW: Int
  val rawCropH: Int
  val rawCropX: Int
  val rawCropY: Int

  if (ekranOrani > yuzeyOrani) {
    // İçerik yatay şerit: üstte/altta boşluk
    rawCropW = safeSrcW
    rawCropH = (safeSrcW / ekranOrani).roundToInt()
    rawCropX = 0
    rawCropY = (safeSrcH - rawCropH) / 2
  } else {
    // İçerik dikey şerit: solda/sağda boşluk
    rawCropH = safeSrcH
    rawCropW = (safeSrcH * ekranOrani).roundToInt()
    rawCropX = (safeSrcW - rawCropW) / 2
    rawCropY = 0
  }

  val maxEvenW = ((safeSrcW / 2) * 2).coerceAtLeast(2)
  val maxEvenH = ((safeSrcH / 2) * 2).coerceAtLeast(2)
  val cropW = ((rawCropW / 2) * 2).coerceIn(2, maxEvenW)
  val cropH = ((rawCropH / 2) * 2).coerceIn(2, maxEvenH)
  val cropX = ((rawCropX / 2) * 2).coerceIn(0, (safeSrcW - cropW).coerceAtLeast(0))
  val cropY = ((rawCropY / 2) * 2).coerceIn(0, (safeSrcH - cropH).coerceAtLeast(0))

  return CropRect(
    cropX = cropX,
    cropY = cropY,
    cropW = cropW,
    cropH = cropH,
  )
}

class WebRtcBroadcastEngine(
  private val context: Context,
  private val onProjectionStopped: () -> Unit,
) : WebRtcSignalingBridge {

  private val peers = ConcurrentHashMap<String, PeerConnection>()
  private val videoSenders = ConcurrentHashMap<String, RtpSender>()
  private val lastOfferCreatedAtMs = ConcurrentHashMap<String, Long>()

  /** Koprüden (site) gelen izleyiciler icin yerel agdan giden veri kanallari. */
  private val dataChannels = ConcurrentHashMap<String, DataChannel>()

  private val engineExecutor = Executors.newSingleThreadExecutor { r ->
    Thread(r, "EkranCast-WebRtcEngine").apply { isDaemon = true }
  }

  /**
   * Isi motorun tek is parcacigina verir. Yayin durdurulurken WebRTC geri cagrilari kapanmis kuyruga
   * is gondermeye calisirsa hata firlatilmaz, is sessizce birakilir (yoksa WebRTC is parcaciginda cokme olur).
   */
  private fun runOnEngine(block: () -> Unit) {
    try {
      engineExecutor.execute(block)
    } catch (_: RejectedExecutionException) {
    }
  }

  /** Bir izleyicinin baglantisini kapatir ve yerel WebRTC nesnesini serbest birakir. */
  private fun disposePeer(clientId: String, expected: PeerConnection? = null) {
    val current = peers[clientId] ?: return
    if (expected != null && current !== expected) return
    peers.remove(clientId)
    videoSenders.remove(clientId)
    closeDirectChannel(clientId)
    runCatching { current.dispose() }
  }

  /**
   * Site uzerinden (koprü) bagli tahta icin goruntuyle ayni dogrudan yoldan giden bir veri kanali acar.
   * Kanal acilinca kalem, dokunma, ses ve ping site sunucusu yerine yerel agdan gider (~10 ms).
   */
  private fun openDirectChannel(clientId: String, peer: PeerConnection) {
    val init = DataChannel.Init().apply { ordered = true }
    val channel = runCatching { peer.createDataChannel("ekrancast", init) }.getOrNull() ?: return
    dataChannels[clientId] = channel
    channel.registerObserver(
      object : DataChannel.Observer {
        override fun onBufferedAmountChange(previousAmount: Long) = Unit

        override fun onStateChange() {
          val state = runCatching { channel.state() }.getOrNull()
          if (dataChannels[clientId] !== channel) return
          when (state) {
            DataChannel.State.OPEN -> BroadcastSessionHub.lanServer.setDirectTransport(clientId) { text ->
              sendOverChannel(channel, text)
            }
            DataChannel.State.CLOSING, DataChannel.State.CLOSED ->
              BroadcastSessionHub.lanServer.setDirectTransport(clientId, null)
            else -> Unit
          }
        }

        override fun onMessage(buffer: DataChannel.Buffer) {
          if (buffer.binary) return
          val bytes = ByteArray(buffer.data.remaining())
          buffer.data.get(bytes)
          BroadcastSessionHub.lanServer.handleDirectFrame(clientId, String(bytes, Charsets.UTF_8))
        }
      }
    )
  }

  private fun sendOverChannel(channel: DataChannel, text: String): Boolean {
    return runCatching {
      if (channel.state() != DataChannel.State.OPEN) return false
      // Kanalda cok veri birikmisse (yavas ag) koprüye dus; tahtanin tamponu sismesin.
      if (channel.bufferedAmount() > MAX_CHANNEL_BUFFERED_BYTES) return false
      channel.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray(Charsets.UTF_8)), false))
    }.getOrDefault(false)
  }

  private fun closeDirectChannel(clientId: String) {
    val channel = dataChannels.remove(clientId) ?: return
    BroadcastSessionHub.lanServer.setDirectTransport(clientId, null)
    runCatching { channel.unregisterObserver() }
    runCatching { channel.close() }
    runCatching { channel.dispose() }
  }

  private var eglBase: EglBase? = null
  private var factory: PeerConnectionFactory? = null
  private var surfaceTextureHelper: SurfaceTextureHelper? = null
  private var screenCapturer: EkranScreenCapturer? = null
  private var adaptiveObserver: AdaptiveCapturerObserver? = null
  private var videoSource: VideoSource? = null
  private var localVideoTrack: VideoTrack? = null
  private var usbStreamer: UsbVideoStreamer? = null

  @Volatile
  private var isStarted = false

  @Volatile
  private var isStaticDetailBoostActive = false

  @Volatile
  private var cachedRawWidth: Int = 1280

  @Volatile
  private var cachedRawHeight: Int = 800

  @Volatile
  private var lastBaseCaptureWidth: Int = 0

  @Volatile
  private var lastBaseCaptureHeight: Int = 0

  @Volatile
  private var surfaceResizeFailedLogged: Boolean = false

  fun startCapture(permissionResultData: Intent) {
    if (isStarted) return
    com.example.data.AppLog.i("webrtc", "ekran yakalama basliyor")

    refreshPhysicalDisplayMetrics()

    PeerConnectionFactory.initialize(
      PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
        .setEnableInternalTracer(false)
        .createInitializationOptions()
    )

    val rootEgl = EglBase.create()
    eglBase = rootEgl

    val encoderFactory = DefaultVideoEncoderFactory(
      rootEgl.eglBaseContext,
      /* enableIntelVp8Encoder = */ true,
      /* enableH264HighProfile = */ false,
    )
    val decoderFactory = DefaultVideoDecoderFactory(rootEgl.eglBaseContext)

    val pcFactory = PeerConnectionFactory.builder()
      .setVideoEncoderFactory(encoderFactory)
      .setVideoDecoderFactory(decoderFactory)
      .createPeerConnectionFactory()
    factory = pcFactory

    val projectionCallback = object : MediaProjection.Callback() {
      override fun onStop() {
        onProjectionStopped()
      }
    }

    val capturer = EkranScreenCapturer(permissionResultData, projectionCallback)
    screenCapturer = capturer

    val textureHelper = SurfaceTextureHelper.create("EkranCastCapture", rootEgl.eglBaseContext)
    surfaceTextureHelper = textureHelper

    val source = pcFactory.createVideoSource(true)
    videoSource = source

    val (baseW, baseH) = computeBaseCaptureDimensions()
    lastBaseCaptureWidth = baseW
    lastBaseCaptureHeight = baseH
    surfaceResizeFailedLogged = false

    val initialQuality = BroadcastSessionHub.effectiveStreamQuality()
    val (initW, initH) = computeAlignedDimensions(initialQuality.resolutionScalePercent)

    // USB kabloyla bagli tahta icin ayni kareler H.264 kodlayicisina da gider (ikinci yakalama acilmaz).
    val usb = UsbVideoStreamer(rootEgl.eglBaseContext) { adaptiveObserver?.requestImmediateFrame() }
    usb.updateQuality(initialQuality)
    usbStreamer = usb
    UsbVideoHub.attach(usb)

    val observer = AdaptiveCapturerObserver(
      delegate = TeeCapturerObserver(source.capturerObserver) { frame -> usb.onFrame(frame) },
      surfaceTextureHelper = textureHelper,
      rawScreenWidth = cachedRawWidth,
      rawScreenHeight = cachedRawHeight,
      initialWidth = initW,
      initialHeight = initH,
      initialFps = initialQuality.fps,
      onStaticDetailBoostChanged = { boostActive ->
        if (isStaticDetailBoostActive != boostActive) {
          isStaticDetailBoostActive = boostActive
          runCatching {
            runOnEngine {
              if (!isStarted) return@runOnEngine
              val cfg = BroadcastSessionHub.effectiveStreamQuality()
              for ((_, sender) in videoSenders) {
                applyEncodingParametersToSender(sender, cfg, boostActive)
              }
            }
          }
        }
      },
    )
    adaptiveObserver = observer

    capturer.initialize(textureHelper, context.applicationContext, observer)
    capturer.startCapture(baseW, baseH, initialQuality.fps)

    val track = pcFactory.createVideoTrack("ekrancast_video_0", source)
    track.setEnabled(true)
    localVideoTrack = track
    isStarted = true
  }

  fun getActiveMediaProjection(): MediaProjection? {
    return screenCapturer?.mediaProjection
  }

  fun requestImmediateFrame() {
    if (!isStarted) return
    adaptiveObserver?.requestImmediateFrame()
  }

  fun updateCaptureResolutionForOrientation() {
    if (!isStarted) return
    runCatching {
      runOnEngine {
        if (!isStarted) return@runOnEngine
        refreshPhysicalDisplayMetrics()
        val (baseW, baseH) = computeBaseCaptureDimensions()
        if (baseW == lastBaseCaptureWidth && baseH == lastBaseCaptureHeight) {
          return@runOnEngine
        }
        lastBaseCaptureWidth = baseW
        lastBaseCaptureHeight = baseH

        val sanitized = BroadcastSessionHub.effectiveStreamQuality()
        val (targetW, targetH) = computeAlignedDimensions(sanitized.resolutionScalePercent)

        val resizeSucceeded = resizeCaptureSurfaceSafely(baseW, baseH, sanitized.fps)

        adaptiveObserver?.updateBaseDimensions(
          rawScreenW = cachedRawWidth,
          rawScreenH = cachedRawHeight,
          surfaceResized = resizeSucceeded,
        )
        adaptiveObserver?.updateTargetFormat(targetW, targetH, sanitized.fps)

        for ((_, sender) in videoSenders) {
          applyEncodingParametersToSender(sender, sanitized, isStaticDetailBoostActive)
        }
      }
    }
  }

  /**
   * Resizes the screen capture surface to (baseW x baseH) without dropping the MediaProjection session:
   * - First attempts in-place VirtualDisplay.resize(...) + SurfaceTextureHelper.setTextureSize(...)
   *   so Android 14+ single-use MediaProjection tokens never throw SecurityException or release the display.
   * - On pre-Android 14 devices where in-place resize is unavailable, calls screenCapturer.changeCaptureFormat(...).
   * - Wraps all calls in runCatching; if resizing fails, logs a warning once and returns false so
   *   AdaptiveCapturerObserver crops the active screen region without stretching.
   */
  private fun resizeCaptureSurfaceSafely(baseW: Int, baseH: Int, fps: Int): Boolean {
    val capturer = screenCapturer ?: return false
    val helper = surfaceTextureHelper ?: return false

    val inPlaceResized = runCatching {
      if (capturer.virtualDisplay != null) {
        val latch = CountDownLatch(1)
        var resized = false
        var resizeError: Throwable? = null
        helper.handler.post {
          try {
            resized = capturer.resizeInPlace(baseW, baseH, VIRTUAL_DISPLAY_DPI)
          } catch (t: Throwable) {
            resizeError = t
          } finally {
            latch.countDown()
          }
        }
        if (!latch.await(800L, TimeUnit.MILLISECONDS)) {
          throw IllegalStateException("Yakalama yuzeyi 800 ms icinde yeniden boyutlandirilamadi")
        }
        resizeError?.let { throw it }
        resized
      } else {
        false
      }
    }.getOrDefault(false)

    if (inPlaceResized) {
      return true
    }

    return runCatching {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        throw SecurityException(
          "Android 14+ MediaProjection ikinci kez createVirtualDisplay çağrısına izin vermez"
        )
      }
      capturer.changeCaptureFormat(baseW, baseH, fps)
      true
    }.onFailure { err ->
      if (!surfaceResizeFailedLogged) {
        surfaceResizeFailedLogged = true
        Log.w(
          TAG,
          "Yakalama yüzeyi yeniden boyutlandırılamadı (${baseW}x${baseH}); " +
            "görüntü kırpma yoluyla doğru oranda gönderilmeye devam edecek: ${err.message}",
        )
      }
    }.getOrDefault(false)
  }

  fun applyStreamQualityConfig(config: StreamQualityConfig) {
    if (!isStarted) return
    val sanitized = config.sanitized()
    usbStreamer?.updateQuality(sanitized)
    runCatching {
      runOnEngine {
        if (!isStarted) return@runOnEngine
        val (targetW, targetH) = computeAlignedDimensions(sanitized.resolutionScalePercent)
        adaptiveObserver?.updateTargetFormat(targetW, targetH, sanitized.fps)
        for ((_, sender) in videoSenders) {
          applyEncodingParametersToSender(sender, sanitized, isStaticDetailBoostActive)
        }
      }
    }
  }

  private fun applyEncodingParametersToSender(
    sender: RtpSender,
    config: StreamQualityConfig,
    staticDetailBoost: Boolean,
  ) {
    runCatching {
      val params = sender.parameters
      if (staticDetailBoost) {
        // When screen is static, prioritize resolution stability and boost bitrate so fine text/details sharpen
        params.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
        val boostedMaxBps = maxOf(config.maxBitrateBps, 4_500_000)
        val boostedMinBps = maxOf(config.minBitrateBps, 1_400_000).coerceAtMost(boostedMaxBps / 2)
        params.encodings?.forEach { encoding ->
          encoding.maxBitrateBps = boostedMaxBps
          encoding.minBitrateBps = boostedMinBps
          encoding.maxFramerate = config.fps.coerceAtLeast(24)
        }
      } else {
        params.degradationPreference = if (config.qualityPercent < 65) {
          RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
        } else {
          RtpParameters.DegradationPreference.BALANCED
        }
        val safeMaxBps = config.maxBitrateBps.coerceAtLeast(300_000)
        val safeMinBps = config.minBitrateBps.coerceAtMost(safeMaxBps / 2)
        params.encodings?.forEach { encoding ->
          encoding.maxBitrateBps = safeMaxBps
          encoding.minBitrateBps = safeMinBps
          encoding.maxFramerate = config.fps
        }
      }
      sender.parameters = params
    }
  }

  override fun onClientReady(clientId: String, sendToClient: (WsProtocolMessage) -> Unit) {
    if (!isStarted) return
    runCatching {
      runOnEngine {
        if (!isStarted) return@runOnEngine
        val pcFactory = factory ?: return@runOnEngine
        val track = localVideoTrack ?: return@runOnEngine

        val now = SystemClock.elapsedRealtime()
        val existingPeer = peers[clientId]
        val lastCreated = lastOfferCreatedAtMs[clientId] ?: 0L
        if (existingPeer != null && (now - lastCreated) < 1600L) {
          val iceState = existingPeer.iceConnectionState()
          if (
            iceState != PeerConnection.IceConnectionState.FAILED &&
            iceState != PeerConnection.IceConnectionState.CLOSED &&
            iceState != PeerConnection.IceConnectionState.DISCONNECTED
          ) {
            return@runOnEngine
          }
        }
        lastOfferCreatedAtMs[clientId] = now

        disposePeer(clientId)

        val rtcConfig = PeerConnection.RTCConfiguration(emptyList()).apply {
          sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
          continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
          tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
        }

        val pendingLocalIce = mutableListOf<WsProtocolMessage.WebRtcIce>()
        var offerDispatched = false

        val peer = pcFactory.createPeerConnection(
          rtcConfig,
          object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
              com.example.data.AppLog.i("webrtc", "tahta ${clientId.removePrefix("kopru:").take(8)} ICE $state")
              if (state == PeerConnection.IceConnectionState.CONNECTED) {
                adaptiveObserver?.requestImmediateFrame()
              }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit

            override fun onIceCandidate(candidate: IceCandidate?) {
              if (candidate != null) {
                val iceMsg = WsProtocolMessage.WebRtcIce(
                  sdpMid = candidate.sdpMid,
                  sdpMLineIndex = candidate.sdpMLineIndex,
                  candidate = candidate.sdp,
                )
                runOnEngine {
                  if (offerDispatched) {
                    sendToClient(iceMsg)
                  } else {
                    pendingLocalIce.add(iceMsg)
                  }
                }
              }
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
            override fun onAddStream(stream: MediaStream?) = Unit
            override fun onRemoveStream(stream: MediaStream?) = Unit
            override fun onDataChannel(channel: DataChannel?) = Unit
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: org.webrtc.RtpReceiver?, streams: Array<out MediaStream>?) = Unit
            override fun onTrack(transceiver: RtpTransceiver?) = Unit
          },
        ) ?: return@runOnEngine

        peers[clientId] = peer

        val sender = peer.addTrack(track, listOf("ekrancast_stream"))
        videoSenders[clientId] = sender
        if (clientId.startsWith(LanSignalingServer.REMOTE_CLIENT_PREFIX)) {
          openDirectChannel(clientId, peer)
        }
        applyEncodingParametersToSender(
          sender = sender,
          config = BroadcastSessionHub.effectiveStreamQuality(),
          staticDetailBoost = isStaticDetailBoostActive,
        )

        val offerConstraints = MediaConstraints().apply {
          mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
          mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
        }

        // Teklif kurulamazsa bu izleyicinin baglantisi birakilir; izleme sayfasi kisa sure sonra yeniden ister.
        val dropPeerOnFailure = {
          runOnEngine {
            lastOfferCreatedAtMs.remove(clientId)
            disposePeer(clientId, expected = peer)
          }
        }

        peer.createOffer(
          object : SimpleSdpObserver("Teklif olusturma", onFailure = dropPeerOnFailure) {
            override fun onCreateSuccess(desc: SessionDescription?) {
              if (desc == null) return
              peer.setLocalDescription(
                object : SimpleSdpObserver("Yerel teklifi kurma", onFailure = dropPeerOnFailure) {
                  override fun onSetSuccess() {
                    runOnEngine {
                      if (peers[clientId] !== peer) return@runOnEngine
                      val latestSdp = peer.localDescription?.description ?: desc.description
                      sendToClient(WsProtocolMessage.WebRtcOffer(sdp = latestSdp))
                      offerDispatched = true
                      for (iceMsg in pendingLocalIce) {
                        sendToClient(iceMsg)
                      }
                      pendingLocalIce.clear()
                      adaptiveObserver?.requestImmediateFrame()
                    }
                  }
                },
                desc,
              )
            }
          },
          offerConstraints,
        )
      }
    }
  }

  override fun onClientAnswer(clientId: String, sdp: String) {
    if (!isStarted) return
    runCatching {
      runOnEngine {
        val peer = peers[clientId] ?: return@runOnEngine
        val answer = SessionDescription(SessionDescription.Type.ANSWER, sdp)
        peer.setRemoteDescription(
          object : SimpleSdpObserver("Tahtanin yanitini kurma") {
            override fun onSetSuccess() {
              adaptiveObserver?.requestImmediateFrame()
            }
          },
          answer,
        )
      }
    }
  }

  override fun onClientIceCandidate(
    clientId: String,
    sdpMid: String?,
    sdpMLineIndex: Int,
    candidate: String,
  ) {
    if (!isStarted) return
    runCatching {
      runOnEngine {
        val peer = peers[clientId] ?: return@runOnEngine
        runCatching {
          peer.addIceCandidate(IceCandidate(sdpMid ?: "0", sdpMLineIndex, candidate))
        }
      }
    }
  }

  override fun onClientDisconnected(clientId: String) {
    runOnEngine {
      lastOfferCreatedAtMs.remove(clientId)
      disposePeer(clientId)
    }
  }

  fun stopAndRelease() {
    isStarted = false
    runCatching { engineExecutor.shutdownNow() }
    // Kuyruktaki son is bitsin; ardindan baglantilar bu is parcaciginda guvenle birakilir.
    runCatching { engineExecutor.awaitTermination(500L, TimeUnit.MILLISECONDS) }
    adaptiveObserver?.release()
    adaptiveObserver = null
    usbStreamer?.let { s ->
      UsbVideoHub.detach(s)
      s.release()
    }
    usbStreamer = null

    lastOfferCreatedAtMs.clear()
    videoSenders.clear()
    for (clientId in dataChannels.keys.toList()) {
      closeDirectChannel(clientId)
    }
    val activePeers = peers.values.toList()
    peers.clear()
    for (peer in activePeers) {
      runCatching { peer.dispose() }
    }
    runCatching { screenCapturer?.stopCapture() }
    runCatching { screenCapturer?.dispose() }
    screenCapturer = null

    runCatching { localVideoTrack?.dispose() }
    localVideoTrack = null

    runCatching { videoSource?.dispose() }
    videoSource = null

    runCatching { surfaceTextureHelper?.dispose() }
    surfaceTextureHelper = null

    runCatching { factory?.dispose() }
    factory = null

    runCatching { eglBase?.release() }
    eglBase = null
  }

  private fun refreshPhysicalDisplayMetrics() {
    val (rawW, rawH) = queryRotatedPhysicalDisplaySize(context)
    cachedRawWidth = rawW.coerceAtLeast(320)
    cachedRawHeight = rawH.coerceAtLeast(320)
  }

  /**
   * Yakalama yuzeyi (sanal ekran) boyutu: ekranla AYNI oranda, cift sayi. Eskiden her kenar ayri ayri 16'nin
   * katina yuvarlaniyordu (2800x1752 -> 1440x896, oran 1.607 / ekran 1.598); Android ekrani orani koruyarak
   * sigdirdigi icin goruntunun sag ve solunda ~4 px siyah serit kaliyor, tahtadaki cizgilerin videodaki kopyasi
   * kenarlara dogru birkac piksel kayiyor ve ince kalemde cift cizgi gibi gorunuyordu. Kodlayicinin istedigi
   * 16'ya hizali boyuta olcekleme AdaptiveCapturerObserver'da yapilir; o olcekleme dogrusal oldugu icin kayma yaratmaz.
   */
  private fun computeBaseCaptureDimensions(): Pair<Int, Int> =
    computeAspectExactCaptureSize(cachedRawWidth, cachedRawHeight)

  private fun computeAlignedDimensions(resolutionScalePercent: Int): Pair<Int, Int> {
    val (baseW, baseH) = computeBaseCaptureDimensions()
    val userScale = (resolutionScalePercent.coerceIn(35, 100) / 100f)
    val alignedW = (((baseW * userScale).roundToInt() / 16) * 16).coerceAtLeast(320)
    val alignedH = (((baseH * userScale).roundToInt() / 16) * 16).coerceAtLeast(320)
    return alignedW to alignedH
  }

  private open class SimpleSdpObserver(
    private val label: String,
    private val onFailure: (() -> Unit)? = null,
  ) : SdpObserver {
    override fun onCreateSuccess(desc: SessionDescription?) = Unit
    override fun onSetSuccess() = Unit
    override fun onCreateFailure(error: String?) {
      com.example.data.AppLog.w("webrtc", "$label basarisiz: $error")
      onFailure?.invoke()
    }
    override fun onSetFailure(error: String?) {
      com.example.data.AppLog.w("webrtc", "$label basarisiz: $error")
      onFailure?.invoke()
    }
  }

  companion object {
    private const val TAG = "WebRtcBroadcastEngine"
    private const val VIRTUAL_DISPLAY_DPI = 400
    private const val MAX_CHANNEL_BUFFERED_BYTES = 1_000_000L

    @Suppress("DEPRECATION")
    internal fun queryRotatedPhysicalDisplaySize(context: Context): Pair<Int, Int> {
      return runCatching {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        if (display != null) {
          val realMetrics = DisplayMetrics()
          display.getRealMetrics(realMetrics)
          val realW = realMetrics.widthPixels
          val realH = realMetrics.heightPixels

          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val winBounds = runCatching {
              val winCtx = context.createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
              (winCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                .maximumWindowMetrics
                .bounds
            }.getOrNull()

            if (winBounds != null && winBounds.width() > 0 && winBounds.height() > 0) {
              val boundsW = winBounds.width()
              val boundsH = winBounds.height()
              // Ensure window context bounds match the immediate DisplayInfo orientation
              if (realW > 0 && realH > 0 && (boundsW > boundsH) != (realW > realH)) {
                return@runCatching realW to realH
              }
              return@runCatching boundsW to boundsH
            }
          }

          if (realW > 0 && realH > 0) {
            return@runCatching realW to realH
          }
        }
        val fallback = context.resources.displayMetrics
        fallback.widthPixels to fallback.heightPixels
      }.getOrElse {
        val fallback = context.resources.displayMetrics
        fallback.widthPixels to fallback.heightPixels
      }
    }
  }
}

/**
 * Custom CapturerObserver implementing Progressive Static-Screen Detail Refinement and
 * aspect-ratio-safe orientation handling:
 * 1. All frames (both natural and forced refinement frames) are ALWAYS delivered at
 *    (targetWidth x targetHeight). Resolution never fluctuates during static/motion transitions,
 *    preventing encoder reconfiguration and viewer resize flicker.
 * 2. When the screen stops moving (idle >= 260ms): boosts encoder bitrate and sets
 *    MAINTAIN_RESOLUTION for 3 progressive refinement passes at the same targetWidth x targetHeight.
 * 3. Never stretches a frame across mismatched orientations:
 *    - If the capture surface was resized (2.a), drops any in-flight transition frames that still
 *      have the old aspect ratio and requests a fresh frame in the new size.
 *    - If the capture surface could not be resized (2.b), crops the letterboxed/pillarboxed active
 *      content region from the center of the surface and scales only that region to dstW x dstH.
 */
private class AdaptiveCapturerObserver(
  private val delegate: CapturerObserver,
  private val surfaceTextureHelper: SurfaceTextureHelper,
  rawScreenWidth: Int,
  rawScreenHeight: Int,
  initialWidth: Int,
  initialHeight: Int,
  initialFps: Int,
  private val onStaticDetailBoostChanged: (Boolean) -> Unit,
) : CapturerObserver {

  private val captureHandler = surfaceTextureHelper.handler

  @Volatile
  private var currentScreenWidth: Int = rawScreenWidth.coerceAtLeast(320)

  @Volatile
  private var currentScreenHeight: Int = rawScreenHeight.coerceAtLeast(320)

  @Volatile
  private var surfaceResizedOnLastRotation: Boolean = true

  @Volatile
  private var lastOrientationChangeNs: Long = 0L

  @Volatile
  private var targetWidth: Int = ((initialWidth / 16) * 16).coerceAtLeast(320)

  @Volatile
  private var targetHeight: Int = ((initialHeight / 16) * 16).coerceAtLeast(320)

  @Volatile
  private var minFrameIntervalNs: Long = computeMinIntervalNs(initialFps)

  private var lastDeliveredWallClockNs: Long = 0L
  private var lastNaturalMotionWallClockNs: Long = 0L
  private var lastMonotonicTimestampNs: Long = 0L
  private var lastRawSourceTimestampNs: Long = 0L

  // Tracks whether a forceFrame() call is currently in-flight on captureHandler
  private var expectingSyntheticForceFrame = false
  private var expectingRefinementPass = false
  private var staticRefinementPassesSent = 0
  private var droppedTransitionFrames = 0
  private var isCapturing = false
  private var isReleased = false

  private val progressiveRefinementRunnable = object : Runnable {
    override fun run() {
      if (isReleased || !isCapturing) return
      val nowNs = System.nanoTime()
      val idleNs = nowNs - lastNaturalMotionWallClockNs

      // Trigger up to 3 progressive high-bitrate refinement passes when screen is static (>= 260ms idle)
      if (
        idleNs >= TimeUnit.MILLISECONDS.toNanos(260) &&
        staticRefinementPassesSent < MAX_STATIC_REFINEMENT_PASSES &&
        !surfaceTextureHelper.isTextureInUse
      ) {
        onStaticDetailBoostChanged(true)
        triggerForceFrame(isRefinementPass = true)
      }

      captureHandler.postDelayed(this, 240L)
    }
  }

  private fun triggerForceFrame(isRefinementPass: Boolean) {
    if (isReleased || !isCapturing || surfaceTextureHelper.isTextureInUse) return
    // SurfaceTextureHelper.forceFrame() posts its delivery runnable to captureHandler.
    // Posting the flag set right before forceFrame() and the flag reset right after forceFrame()
    // ensures expectingSyntheticForceFrame is true ONLY during the exact forceFrame() callback.
    captureHandler.post {
      if (!isReleased && isCapturing) {
        expectingSyntheticForceFrame = true
        expectingRefinementPass = isRefinementPass
      }
    }
    runCatching { surfaceTextureHelper.forceFrame() }
    captureHandler.post {
      expectingSyntheticForceFrame = false
      expectingRefinementPass = false
    }
  }

  fun updateBaseDimensions(
    rawScreenW: Int,
    rawScreenH: Int,
    surfaceResized: Boolean = true,
  ) {
    currentScreenWidth = rawScreenW.coerceAtLeast(320)
    currentScreenHeight = rawScreenH.coerceAtLeast(320)
    surfaceResizedOnLastRotation = surfaceResized
    lastOrientationChangeNs = System.nanoTime()
  }

  fun updateTargetFormat(width: Int, height: Int, fps: Int) {
    targetWidth = ((width / 16) * 16).coerceAtLeast(320)
    targetHeight = ((height / 16) * 16).coerceAtLeast(320)
    minFrameIntervalNs = computeMinIntervalNs(fps)
    requestImmediateFrame()
  }

  fun requestImmediateFrame() {
    captureHandler.post {
      if (isReleased || !isCapturing) return@post
      staticRefinementPassesSent = 0
      if (!surfaceTextureHelper.isTextureInUse) {
        triggerForceFrame(isRefinementPass = false)
      }
    }
  }

  override fun onCapturerStarted(success: Boolean) {
    delegate.onCapturerStarted(success)
    captureHandler.post {
      isCapturing = success && !isReleased
      lastNaturalMotionWallClockNs = System.nanoTime()
      if (isCapturing) {
        captureHandler.removeCallbacks(progressiveRefinementRunnable)
        captureHandler.postDelayed(progressiveRefinementRunnable, 240L)
      }
    }
  }

  override fun onCapturerStopped() {
    captureHandler.post {
      isCapturing = false
      expectingSyntheticForceFrame = false
      expectingRefinementPass = false
      captureHandler.removeCallbacks(progressiveRefinementRunnable)
    }
    delegate.onCapturerStopped()
  }

  override fun onFrameCaptured(frame: VideoFrame?) {
    if (frame == null || isReleased) return
    val sourceBuffer = frame.buffer ?: return

    val srcW = sourceBuffer.width
    val srcH = sourceBuffer.height
    val rawTs = frame.timestampNs

    val nowNs = System.nanoTime()
    // A frame is forced ONLY when triggered by forceFrame() (which re-delivers the existing
    // texture with the identical raw timestampNs without calling updateTexImage).
    val isForcedFrame =
      expectingSyntheticForceFrame &&
        (lastRawSourceTimestampNs == 0L || rawTs == lastRawSourceTimestampNs)
    val isSyntheticRefinement = isForcedFrame && expectingRefinementPass
    expectingSyntheticForceFrame = false
    expectingRefinementPass = false
    lastRawSourceTimestampNs = rawTs

    // Output dimensions are ALWAYS targetWidth x targetHeight, regardless of synthetic/natural frame.
    val dstW = targetWidth
    val dstH = targetHeight

    // Check if source frame aspect ratio differs from target by more than 2%
    if (isAspectRatioMismatched(srcW, srcH, dstW, dstH)) {
      val sinceRotationNs = nowNs - lastOrientationChangeNs
      val inTransitionWindow =
        surfaceResizedOnLastRotation &&
          sinceRotationNs < TimeUnit.MILLISECONDS.toNanos(600) &&
          droppedTransitionFrames < MAX_TRANSITION_FRAME_DROPS

      if (inTransitionWindow) {
        // 2.a: Surface was resized; drop in-flight transition frame from the previous orientation
        droppedTransitionFrames++
        captureHandler.postDelayed(
          {
            if (!isReleased && isCapturing && !surfaceTextureHelper.isTextureInUse) {
              triggerForceFrame(isRefinementPass = false)
            }
          },
          35L,
        )
        return
      }

      // 2.b: Surface remained at the old size; crop the active letterboxed/pillarboxed content region
      if (!isForcedFrame) {
        lastNaturalMotionWallClockNs = nowNs
        if (staticRefinementPassesSent > 0) {
          staticRefinementPassesSent = 0
          onStaticDetailBoostChanged(false)
        }
        if ((nowNs - lastDeliveredWallClockNs) < minFrameIntervalNs) {
          return
        }
      } else if (isSyntheticRefinement) {
        staticRefinementPassesSent++
      }

      lastDeliveredWallClockNs = nowNs
      val monotonicTs = nextMonotonicTimestamp(rawTs, nowNs)

      val crop = computeAspectPreservingCrop(
        srcW = srcW,
        srcH = srcH,
        screenW = currentScreenWidth,
        screenH = currentScreenHeight,
      )
      val croppedScaled = runCatching {
        sourceBuffer.cropAndScale(crop.cropX, crop.cropY, crop.cropW, crop.cropH, dstW, dstH)
      }.getOrNull() ?: return

      val outFrame = VideoFrame(croppedScaled, frame.rotation, monotonicTs)
      delegate.onFrameCaptured(outFrame)
      croppedScaled.release()
      return
    }

    droppedTransitionFrames = 0

    if (!isForcedFrame) {
      // Natural motion frame from VirtualDisplay: reset progressive static refinement state
      lastNaturalMotionWallClockNs = nowNs
      if (staticRefinementPassesSent > 0) {
        staticRefinementPassesSent = 0
        onStaticDetailBoostChanged(false)
      }
      if ((nowNs - lastDeliveredWallClockNs) < minFrameIntervalNs) {
        return
      }
    } else if (isSyntheticRefinement) {
      staticRefinementPassesSent++
    }

    lastDeliveredWallClockNs = nowNs
    val monotonicTs = nextMonotonicTimestamp(rawTs, nowNs)

    if (srcW == dstW && srcH == dstH) {
      val outFrame = VideoFrame(sourceBuffer, frame.rotation, monotonicTs)
      delegate.onFrameCaptured(outFrame)
      return
    }

    val scaledBuffer = runCatching {
      sourceBuffer.cropAndScale(0, 0, srcW, srcH, dstW, dstH)
    }.getOrNull()

    if (scaledBuffer != null) {
      val outFrame = VideoFrame(scaledBuffer, frame.rotation, monotonicTs)
      delegate.onFrameCaptured(outFrame)
      scaledBuffer.release()
    } else {
      val outFrame = VideoFrame(sourceBuffer, frame.rotation, monotonicTs)
      delegate.onFrameCaptured(outFrame)
    }
  }

  private fun nextMonotonicTimestamp(rawTimestampNs: Long, fallbackNowNs: Long): Long {
    val rawTs = rawTimestampNs.takeIf { it > 0L } ?: fallbackNowNs
    val monotonicTs = if (rawTs <= lastMonotonicTimestampNs) {
      lastMonotonicTimestampNs + TimeUnit.MILLISECONDS.toNanos(16)
    } else {
      rawTs
    }
    lastMonotonicTimestampNs = monotonicTs
    return monotonicTs
  }

  fun release() {
    isReleased = true
    captureHandler.post {
      isCapturing = false
      expectingSyntheticForceFrame = false
      captureHandler.removeCallbacks(progressiveRefinementRunnable)
    }
  }

  companion object {
    private const val MAX_STATIC_REFINEMENT_PASSES = 3
    private const val MAX_TRANSITION_FRAME_DROPS = 10

    private fun computeMinIntervalNs(fps: Int): Long {
      val clamped = fps.coerceIn(10, 60)
      if (clamped >= 58) return 0L
      return ((1_000_000_000L / clamped) * 85L) / 100L
    }
  }
}
