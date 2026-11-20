package com.example.service

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.view.Surface
import org.webrtc.CapturerObserver
import org.webrtc.SurfaceTextureHelper
import org.webrtc.ThreadUtils
import org.webrtc.VideoCapturer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/**
 * WebRTC'nin `org.webrtc.ScreenCapturerAndroid` sinifinin esi; tek fark sanal ekranin bayraklari.
 *
 * Kutuphane sanal ekrani PUBLIC | PRESENTATION (herkese acik sunum ekrani) olarak acar. Android kilitlenirken
 * boyle her ekranin ustune bir kilit saati (KeyguardPresentation) koyar. Yayin sirasinda tablet kilitlenince sistem
 * ekran paylasimini durdurur ve sanal ekran tam o anda kapanir; Samsung Android 16'da (Tab S9+) kilit saati bu
 * yuzden tabletin kendi ekranina dusup kilidin ustunde takili kaldi (saat donuk, kilit acilamiyor).
 *
 * Burada sanal ekran, Android'in kendi ekran kaydedicisi gibi ozel bir yansitma ekrani (AUTO_MIRROR) olarak acilir:
 * goruntu ayni, ama sistem ozel ekranlara kilit saati koymaz. Ayrica yansima ile disaridan erisim (getMediaProjection,
 * yeniden boyutlandirma) dogrudan yapilir, kutuphanenin ic alanlarina erismek gerekmez.
 */
class EkranScreenCapturer(
  private val mediaProjectionPermissionResultData: Intent,
  private val mediaProjectionCallback: MediaProjection.Callback,
) : VideoCapturer, VideoSink {

  @Volatile
  var width: Int = 0
    private set

  @Volatile
  var height: Int = 0
    private set

  @Volatile
  var virtualDisplay: VirtualDisplay? = null
    private set

  @Volatile
  var mediaProjection: MediaProjection? = null
    private set

  private var surfaceTextureHelper: SurfaceTextureHelper? = null
  private var capturerObserver: CapturerObserver? = null
  private var mediaProjectionManager: MediaProjectionManager? = null
  private var numCapturedFrames = 0L
  private var isDisposed = false

  private fun checkNotDisposed() {
    if (isDisposed) throw RuntimeException("capturer is disposed.")
  }

  @Synchronized
  override fun initialize(
    surfaceTextureHelper: SurfaceTextureHelper?,
    applicationContext: Context?,
    capturerObserver: CapturerObserver?,
  ) {
    checkNotDisposed()
    this.capturerObserver = capturerObserver ?: throw RuntimeException("capturerObserver not set.")
    this.surfaceTextureHelper = surfaceTextureHelper ?: throw RuntimeException("surfaceTextureHelper not set.")
    mediaProjectionManager =
      applicationContext?.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
  }

  @Synchronized
  override fun startCapture(width: Int, height: Int, ignoredFramerate: Int) {
    checkNotDisposed()
    this.width = width
    this.height = height
    val projection = mediaProjectionManager?.getMediaProjection(
      Activity.RESULT_OK,
      mediaProjectionPermissionResultData,
    ) ?: throw RuntimeException("MediaProjection alinamadi.")
    mediaProjection = projection
    val helper = surfaceTextureHelper ?: throw RuntimeException("surfaceTextureHelper not set.")
    projection.registerCallback(mediaProjectionCallback, helper.handler)
    createVirtualDisplay()
    capturerObserver?.onCapturerStarted(true)
    helper.startListening(this)
  }

  @Synchronized
  override fun stopCapture() {
    checkNotDisposed()
    val helper = surfaceTextureHelper ?: return
    ThreadUtils.invokeAtFrontUninterruptibly(helper.handler) {
      helper.stopListening()
      capturerObserver?.onCapturerStopped()
      virtualDisplay?.release()
      virtualDisplay = null
      mediaProjection?.let { projection ->
        projection.unregisterCallback(mediaProjectionCallback)
        projection.stop()
      }
      mediaProjection = null
    }
  }

  @Synchronized
  override fun dispose() {
    isDisposed = true
  }

  @Synchronized
  override fun changeCaptureFormat(width: Int, height: Int, ignoredFramerate: Int) {
    checkNotDisposed()
    this.width = width
    this.height = height
    if (virtualDisplay == null) return
    val helper = surfaceTextureHelper ?: return
    ThreadUtils.invokeAtFrontUninterruptibly(helper.handler) {
      virtualDisplay?.release()
      createVirtualDisplay()
    }
  }

  /**
   * Sanal ekrani kapatmadan yeni boyuta getirir (Android 14+ ekran paylasimi izni tek kullanimlik oldugu icin
   * yeniden olusturmak mumkun degil). Yakalama is parcaciginda cagrilmalidir.
   */
  fun resizeInPlace(newWidth: Int, newHeight: Int, dpi: Int): Boolean {
    val display = virtualDisplay ?: return false
    val helper = surfaceTextureHelper ?: return false
    width = newWidth
    height = newHeight
    helper.surfaceTexture.setDefaultBufferSize(newWidth, newHeight)
    helper.setTextureSize(newWidth, newHeight)
    display.resize(newWidth, newHeight, dpi)
    return true
  }

  private fun createVirtualDisplay() {
    val helper = surfaceTextureHelper ?: return
    val projection = mediaProjection ?: return
    helper.setTextureSize(width, height)
    virtualDisplay = projection.createVirtualDisplay(
      "EkranCast_Yayin",
      width,
      height,
      VIRTUAL_DISPLAY_DPI,
      DISPLAY_FLAGS,
      Surface(helper.surfaceTexture),
      null,
      null,
    )
  }

  override fun onFrame(frame: VideoFrame) {
    numCapturedFrames++
    capturerObserver?.onFrameCaptured(frame)
  }

  override fun isScreencast(): Boolean = true

  fun getNumCapturedFrames(): Long = numCapturedFrames

  companion object {
    /** Ozel yansitma ekrani: herkese acik ya da sunum ekrani degil, sistem uzerine kilit saati koymaz. */
    const val DISPLAY_FLAGS = DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR
    const val VIRTUAL_DISPLAY_DPI = 400
  }
}
