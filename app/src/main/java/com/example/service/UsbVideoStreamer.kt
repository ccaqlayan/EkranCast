package com.example.service

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.opengl.GLES20
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.example.data.AppLog
import com.example.model.StreamQualityConfig
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.webrtc.CapturerObserver
import org.webrtc.EglBase
import org.webrtc.GlRectDrawer
import org.webrtc.VideoFrame
import org.webrtc.VideoFrameDrawer

/**
 * USB kabloyla (adb forward) bagli tahtaya giden goruntu alicisi. Sunucudaki "/usbvideo" baglantisi bunu uygular.
 * [offerPacket] kuyruk dolup kare atildiysa false doner (yeni anahtar kare gerekir).
 */
interface UsbVideoClient {
  fun offerPacket(packet: ByteArray, key: Boolean): Boolean
  fun offerConfig(configJson: String)

  /** Kablo yerine Wi-Fi'den bagli (EkranCast Tahta hizli goruntuleyicisi): bit hizina Wi-Fi tavani uygulanir. */
  val wifi: Boolean
    get() = false
}

/** USB goruntu istemcileri ile (yayin surerken var olan) kodlayici arasindaki baglanti noktasi. */
object UsbVideoHub {
  private val clients = CopyOnWriteArrayList<UsbVideoClient>()
  private val _clientCount = MutableStateFlow(0)

  /** USB kablodan goruntu alan tahta sayisi (tablet arayuzunde "USB ile bagli" gostermek icin). */
  val clientCount: StateFlow<Int> = _clientCount.asStateFlow()

  @Volatile
  private var streamer: UsbVideoStreamer? = null

  fun attach(s: UsbVideoStreamer) {
    streamer = s
    if (clients.isNotEmpty()) s.onClientsChanged()
  }

  fun detach(s: UsbVideoStreamer) {
    if (streamer === s) streamer = null
  }

  fun register(c: UsbVideoClient) {
    clients.add(c)
    _clientCount.value = clients.size
    streamer?.onClientAdded(c)
  }

  fun unregister(c: UsbVideoClient) {
    clients.remove(c)
    _clientCount.value = clients.size
    streamer?.onClientsChanged()
  }

  fun requestKeyframe() {
    streamer?.requestKeyframe()
  }

  internal fun hasClients(): Boolean = clients.isNotEmpty()

  internal fun hasWifiClients(): Boolean = clients.any { it.wifi }

  internal fun snapshot(): List<UsbVideoClient> = clients
}

/** Yakalanan kareyi hem WebRTC'ye hem USB kodlayicisina veren ara gozlemci. */
internal class TeeCapturerObserver(
  private val inner: CapturerObserver,
  private val tap: (VideoFrame) -> Unit,
) : CapturerObserver {
  override fun onCapturerStarted(success: Boolean) = inner.onCapturerStarted(success)
  override fun onCapturerStopped() = inner.onCapturerStopped()
  override fun onFrameCaptured(frame: VideoFrame) {
    runCatching { tap(frame) }
    inner.onFrameCaptured(frame)
  }
}

/** USB goruntu paketi: [bayrak:1][zaman (mikro sn):8, buyuk uclu][Annex-B H.264]. Bayrak bit0 = anahtar kare. */
internal fun buildUsbVideoPacket(payload: ByteArray, key: Boolean, ptsUs: Long): ByteArray {
  val out = ByteArray(9 + payload.size)
  out[0] = if (key) 1 else 0
  for (i in 0 until 8) out[1 + i] = (ptsUs ushr (56 - 8 * i)).toByte()
  System.arraycopy(payload, 0, out, 9, payload.size)
  return out
}

/** Annex-B SPS'ten WebCodecs codec dizgesi ("avc1.PPCCLL"); bulunamazsa Constrained Baseline 4.0. */
internal fun avcCodecStringFromAnnexB(data: ByteArray): String {
  var i = 0
  while (i + 4 < data.size) {
    val sc3 = data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte()
    if (sc3) {
      val nal = i + 3
      if (nal + 3 < data.size && (data[nal].toInt() and 0x1F) == 7) {
        return "avc1.%02X%02X%02X".format(
          data[nal + 1].toInt() and 0xFF,
          data[nal + 2].toInt() and 0xFF,
          data[nal + 3].toInt() and 0xFF,
        )
      }
      i = nal
    } else {
      i++
    }
  }
  return "avc1.42C028"
}

/**
 * USB icin bit hizi: kablo genis oldugundan WebRTC'dekinden yuksek; tahta islemcisini zorlamasin diye sinirli.
 * Ayni kanal Wi-Fi'den (hizli goruntuleyici) kullanildiginda [WIFI_MAX_BITRATE_BPS] tavani uygulanir: Wi-Fi'de
 * yeniden gonderimler gecikme biriktirmesin.
 */
/**
 * Kodlama gecikmesi ozeti: ilk [count] degerin orta degeri ve en buyugu (ms); deger yoksa null.
 * Dizi siralanir.
 */
internal fun medianAndMaxMs(values: IntArray, count: Int): Pair<Int, Int>? {
  if (count <= 0) return null
  values.sort(0, count)
  val median = if (count % 2 == 1) values[count / 2] else (values[count / 2 - 1] + values[count / 2]) / 2
  return median to values[count - 1]
}

internal fun usbBitrateBps(config: StreamQualityConfig, wifi: Boolean = false): Int {
  val c = config.sanitized()
  val q = c.qualityPercent / 100.0
  val scale = c.resolutionScalePercent / 100.0
  val fpsFactor = (c.fps / 30.0).coerceIn(0.45, 1.6)
  val bps = (16_000_000.0 * q * q * (0.45 + 0.55 * scale) * fpsFactor).toInt().coerceIn(2_000_000, 24_000_000)
  return if (wifi) bps.coerceAtMost(WIFI_MAX_BITRATE_BPS) else bps
}

internal const val WIFI_MAX_BITRATE_BPS = 8_000_000

/**
 * Ekran karelerini donanim H.264 kodlayicisiyla sikistirip USB istemcilerine dagitir. Kareler mevcut yakalama
 * hattindan gelir (ikinci bir sanal ekran acilmaz; Android 14 buna izin vermez). Kodlayici yalnizca en az bir USB
 * istemcisi bagliyken calisir. Gecikme birikmesin diye kodlayiciya her zaman yalnizca en son kare verilir.
 */
class UsbVideoStreamer(
  private val sharedContext: EglBase.Context,
  private val requestCaptureFrame: () -> Unit,
) {
  private val thread = HandlerThread("EkranCast-UsbVideo").apply { start() }
  private val handler = Handler(thread.looper)
  private val pending = AtomicReference<VideoFrame?>(null)
  private val frameDrawer = VideoFrameDrawer()

  private var egl: EglBase? = null
  private var drawer: GlRectDrawer? = null
  private var codec: MediaCodec? = null
  private var inputSurface: Surface? = null
  private var encW = 0
  private var encH = 0
  private var csd: ByteArray? = null
  private var configJson: String? = null
  private var keyRequested = true
  private var lastKeyRequestMs = 0L

  @Volatile
  private var bitrateBps = 8_000_000

  @Volatile
  private var quality: StreamQualityConfig? = null

  @Volatile
  private var fps = 30

  @Volatile
  private var released = false

  private val drainRunnable = Runnable { drainPending() }

  /** Yakalama is parcaciginda cagrilir. */
  fun onFrame(frame: VideoFrame) {
    if (released || !UsbVideoHub.hasClients()) return
    frame.retain()
    pending.getAndSet(frame)?.release()
    handler.post(drainRunnable)
  }

  fun updateQuality(config: StreamQualityConfig) {
    val c = config.sanitized()
    quality = c
    fps = c.fps
    applyBitrate()
  }

  /** Bit hizini ayara ve istemcilerin baglanti yoluna (kablo / Wi-Fi) gore yeniden hesaplar. */
  private fun applyBitrate() {
    val c = quality ?: return
    val next = usbBitrateBps(c, UsbVideoHub.hasWifiClients())
    if (next == bitrateBps && codec != null) return
    bitrateBps = next
    handler.post {
      val mc = codec ?: return@post
      runCatching {
        mc.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitrateBps) })
      }
    }
  }

  // Kayit ozeti icin sayaclar (kodlayici is parcaciginda degisir).
  private var statFrames = 0
  private var statKeys = 0
  private var statBytes = 0L
  private var statDropped = 0
  private var statKeyRequests = 0
  private var statSinceMs = 0L
  // Kodlama gecikmesi: yakalama ani (kare zaman damgasi, System.nanoTime tabani) -> kodlayici ciktisi.
  private val statLatencyMs = IntArray(1024)
  private var statLatencyCount = 0

  private fun maybeLogSummary(now: Long) {
    if (statSinceMs == 0L) statSinceMs = now
    if (now - statSinceMs < 10_000L) return
    AppLog.i(
      "usbgoruntu",
      "ozet ${(now - statSinceMs) / 1000}sn: kare $statFrames, anahtar $statKeys, ${statBytes / 1024} KB, " +
        "kuyruk dolu $statDropped, anahtar istegi $statKeyRequests, istemci ${UsbVideoHub.snapshot().size}, ${encW}x$encH" +
        (medianAndMaxMs(statLatencyMs, statLatencyCount)?.let { (orta, enCok) -> ", kodlama gecikmesi orta $orta ms en cok $enCok ms" } ?: ""),
    )
    statLatencyCount = 0
    statFrames = 0
    statKeys = 0
    statBytes = 0L
    statDropped = 0
    statKeyRequests = 0
    statSinceMs = now
  }

  fun requestKeyframe() {
    handler.post {
      statKeyRequests++
      val now = System.currentTimeMillis()
      if (now - lastKeyRequestMs < 250L && keyRequested) return@post
      lastKeyRequestMs = now
      keyRequested = true
    }
    // Ekran duruyorsa yeni kare gelmez; anahtar kare uretilsin diye bir kare istenir.
    requestCaptureFrame()
  }

  fun onClientAdded(c: UsbVideoClient) {
    applyBitrate()
    handler.post { configJson?.let { c.offerConfig(it) } }
    requestKeyframe()
  }

  fun onClientsChanged() {
    applyBitrate()
    handler.post { if (!UsbVideoHub.hasClients()) releaseCodec() }
    if (UsbVideoHub.hasClients()) requestKeyframe()
  }

  fun release() {
    released = true
    pending.getAndSet(null)?.release()
    handler.post {
      releaseCodec()
      runCatching { drawer?.release() }
      drawer = null
      runCatching { frameDrawer.release() }
      runCatching { egl?.release() }
      egl = null
      thread.quitSafely()
    }
  }

  private fun drainPending() {
    val f = pending.getAndSet(null) ?: return
    try {
      if (!released && UsbVideoHub.hasClients()) encodeFrame(f)
    } catch (t: Throwable) {
      AppLog.w("usbgoruntu", "kare kodlanamadi", t)
      releaseCodec()
    } finally {
      f.release()
    }
  }

  private fun encodeFrame(f: VideoFrame) {
    val w = f.rotatedWidth and 1.inv()
    val h = f.rotatedHeight and 1.inv()
    if (w < 16 || h < 16) return
    if (codec == null || w != encW || h != encH) {
      if (!configureCodec(w, h)) return
    }
    val mc = codec ?: return
    val eglBase = egl ?: return
    if (keyRequested) {
      keyRequested = false
      runCatching { mc.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }
    eglBase.makeCurrent()
    GLES20.glClearColor(0f, 0f, 0f, 1f)
    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
    val upright = if (f.rotation == 0) f else VideoFrame(f.buffer, 0, f.timestampNs)
    frameDrawer.drawFrame(upright, drawer ?: GlRectDrawer().also { drawer = it }, null, 0, 0, w, h)
    eglBase.swapBuffers(f.timestampNs)
  }

  private fun configureCodec(w: Int, h: Int): Boolean {
    releaseCodec()
    return try {
      val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        // Anahtar kare yalnizca istenince (yeni tahta, kare atlama); duzenli araliga gerek yok.
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
        setInteger(MediaFormat.KEY_PRIORITY, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setInteger(MediaFormat.KEY_LATENCY, 1)
      }
      val mc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
      mc.setCallback(codecCallback, handler)
      mc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
      val surface = mc.createInputSurface()
      val eglBase = egl ?: EglBase.create(sharedContext, EglBase.CONFIG_RECORDABLE).also { egl = it }
      eglBase.createSurface(surface)
      eglBase.makeCurrent()
      mc.start()
      codec = mc
      inputSurface = surface
      encW = w
      encH = h
      csd = null
      keyRequested = true
      AppLog.i("usbgoruntu", "kodlayici kuruldu ${w}x$h, $fps fps, ${bitrateBps / 1000} kbps (${mc.name})")
      true
    } catch (t: Throwable) {
      AppLog.w("usbgoruntu", "kodlayici kurulamadi (${w}x$h)", t)
      releaseCodec()
      false
    }
  }

  private fun releaseCodec() {
    val mc = codec
    codec = null
    runCatching { egl?.releaseSurface() }
    runCatching { mc?.stop() }
    runCatching { mc?.release() }
    runCatching { inputSurface?.release() }
    inputSurface = null
    encW = 0
    encH = 0
  }

  private fun publishConfig(spsPps: ByteArray) {
    val json = """{"type":"usb_video_config","codec":"${avcCodecStringFromAnnexB(spsPps)}","width":$encW,"height":$encH}"""
    // Bicim degisikligi ve yapilandirma tamponu ayni SPS/PPS'i iki kez getirebilir; tahtaya bir kez gider.
    if (csd?.contentEquals(spsPps) == true && configJson == json) return
    csd = spsPps
    configJson = json
    AppLog.i("usbgoruntu", "ayar tahtaya: $json")
    for (c in UsbVideoHub.snapshot()) c.offerConfig(json)
  }

  private val codecCallback = object : MediaCodec.Callback() {
    override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit

    override fun onOutputBufferAvailable(mc: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
      if (mc !== codec) {
        runCatching { mc.releaseOutputBuffer(index, false) }
        return
      }
      try {
        val buf = mc.getOutputBuffer(index)
        if (buf != null && info.size > 0) {
          buf.position(info.offset)
          buf.limit(info.offset + info.size)
          val data = ByteArray(info.size)
          buf.get(data)
          if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
            publishConfig(data)
          } else {
            val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
            val spsPps = csd
            val payload = if (key && spsPps != null) spsPps + data else data
            val packet = buildUsbVideoPacket(payload, key, info.presentationTimeUs)
            var dropped = false
            for (c in UsbVideoHub.snapshot()) if (!c.offerPacket(packet, key)) dropped = true
            statFrames++
            if (key) statKeys++
            val latencyMs = (System.nanoTime() / 1000 - info.presentationTimeUs) / 1000
            if (latencyMs in 0..5000 && statLatencyCount < statLatencyMs.size) statLatencyMs[statLatencyCount++] = latencyMs.toInt()
            statBytes += packet.size
            if (dropped) statDropped++
            maybeLogSummary(System.currentTimeMillis())
            if (dropped) requestKeyframe()
          }
        }
      } catch (t: Throwable) {
        Log.w(TAG, "USB cikti islenemedi", t)
      } finally {
        runCatching { mc.releaseOutputBuffer(index, false) }
      }
    }

    override fun onError(mc: MediaCodec, e: MediaCodec.CodecException) {
      AppLog.w("usbgoruntu", "kodlayici hatasi", e)
      if (mc === codec) releaseCodec()
    }

    override fun onOutputFormatChanged(mc: MediaCodec, format: MediaFormat) {
      if (mc !== codec || csd != null) return
      val sps = format.getByteBuffer("csd-0") ?: return
      val pps = format.getByteBuffer("csd-1")
      val a = ByteArray(sps.remaining()).also { sps.get(it) }
      val b = pps?.let { p -> ByteArray(p.remaining()).also { p.get(it) } } ?: ByteArray(0)
      publishConfig(a + b)
    }
  }

  private companion object {
    const val TAG = "UsbVideoStreamer"
  }
}
