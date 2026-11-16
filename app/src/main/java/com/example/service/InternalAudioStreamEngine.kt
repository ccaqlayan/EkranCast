package com.example.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Process
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.model.WsProtocolMessage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Captures internal device media/video playback audio on-demand using Android 10+
 * [AudioPlaybackCaptureConfiguration] on the active [MediaProjection] session, while
 * muting the local tablet speaker so sound plays exclusively from the smartboard.
 *
 * Restores the tablet's original [AudioManager.STREAM_MUSIC] volume and mute state
 * as soon as audio streaming is toggled off or the broadcast stops.
 */
class InternalAudioStreamEngine(
  private val context: Context,
) {
  private val volumeLock = Any()
  private val isRunning = AtomicBoolean(false)

  @Volatile
  private var captureThread: Thread? = null

  @Volatile
  private var savedMusicVolume: Int? = null

  @Volatile
  private var wasMusicStreamMuted: Boolean = false

  @Volatile
  private var volumeSuppressedByUs: Boolean = false

  @Volatile
  private var usingMinVolumeStepFallback: Boolean = false

  fun start(
    mediaProjectionProvider: () -> MediaProjection?,
    onAudioFrame: (WsProtocolMessage.AudioPcmFrame) -> Unit,
    onFailure: (reason: String) -> Unit,
  ) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
      onFailure("unsupported")
      return
    }
    val hasRecordPerm = ContextCompat.checkSelfPermission(
      context,
      Manifest.permission.RECORD_AUDIO,
    ) == PackageManager.PERMISSION_GRANTED
    if (!hasRecordPerm) {
      onFailure("permission_required")
      return
    }

    if (!isRunning.compareAndSet(false, true)) {
      return
    }

    val thread = Thread(
      {
        runCaptureLoop(
          mediaProjectionProvider = mediaProjectionProvider,
          onAudioFrame = onAudioFrame,
          onFailure = onFailure,
        )
      },
      "EkranCast-InternalAudio",
    ).apply {
      isDaemon = true
    }
    captureThread = thread
    thread.start()
  }

  fun stop() {
    isRunning.set(false)
    val thread = captureThread
    captureThread = null
    if (thread != null && thread !== Thread.currentThread()) {
      runCatching { thread.interrupt() }
      runCatching { thread.join(350L) }
    }
    restoreLocalSpeakerVolume()
  }

  @SuppressLint("MissingPermission")
  private fun runCaptureLoop(
    mediaProjectionProvider: () -> MediaProjection?,
    onAudioFrame: (WsProtocolMessage.AudioPcmFrame) -> Unit,
    onFailure: (reason: String) -> Unit,
  ) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
      isRunning.set(false)
      onFailure("unsupported")
      return
    }

    Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)

    var projection: MediaProjection? = null
    var attempts = 0
    while (isRunning.get() && projection == null && attempts < 25) {
      projection = mediaProjectionProvider()
      if (projection == null) {
        attempts++
        try {
          Thread.sleep(40L)
        } catch (_: InterruptedException) {
          break
        }
      }
    }

    if (!isRunning.get()) {
      restoreLocalSpeakerVolume()
      return
    }

    if (projection == null) {
      isRunning.set(false)
      restoreLocalSpeakerVolume()
      onFailure("projection_unavailable")
      return
    }

    var audioRecord: AudioRecord? = null
    try {
      val playbackConfig = AudioPlaybackCaptureConfiguration.Builder(projection)
        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
        .addMatchingUsage(AudioAttributes.USAGE_GAME)
        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
        .build()

      val audioFormat = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setSampleRate(SAMPLE_RATE)
        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
        .build()

      val minBufSize = AudioRecord.getMinBufferSize(
        SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
      ).coerceAtLeast(FRAME_BYTE_COUNT * 2)

      val record = AudioRecord.Builder()
        .setAudioPlaybackCaptureConfig(playbackConfig)
        .setAudioFormat(audioFormat)
        .setBufferSizeInBytes(minBufSize * 2)
        .build()

      if (record.state != AudioRecord.STATE_INITIALIZED) {
        runCatching { record.release() }
        isRunning.set(false)
        restoreLocalSpeakerVolume()
        onFailure("init_failed")
        return
      }

      audioRecord = record
      muteLocalSpeakerForSmartboardOutput()
      record.startRecording()

      val pcmShorts = ShortArray(SAMPLES_PER_FRAME)
      val byteBytes = ByteArray(FRAME_BYTE_COUNT)
      val byteBuffer = ByteBuffer.wrap(byteBytes).order(ByteOrder.LITTLE_ENDIAN)
      val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

      var trailingSilentFramesSent = SILENCE_TAIL_FRAMES
      var consecutiveZeroFramesDuringMusic = 0

      while (isRunning.get() && !Thread.currentThread().isInterrupted) {
        var totalRead = 0
        while (totalRead < SAMPLES_PER_FRAME && isRunning.get()) {
          val read = record.read(pcmShorts, totalRead, SAMPLES_PER_FRAME - totalRead)
          if (read <= 0) {
            break
          }
          totalRead += read
        }

        if (totalRead <= 0 || !isRunning.get()) {
          continue
        }

        var peak = 0
        for (i in 0 until totalRead) {
          val absVal = abs(pcmShorts[i].toInt())
          if (absVal > peak) peak = absVal
        }

        // Detect OEM ROMs where ADJUST_MUTE zeroes AudioPlaybackCapture output while media is playing
        if (peak == 0 && !usingMinVolumeStepFallback && audioManager?.isMusicActive == true) {
          consecutiveZeroFramesDuringMusic++
          if (consecutiveZeroFramesDuringMusic >= 12) {
            switchToMinimumVolumeStepFallback()
          }
        } else if (peak > 0) {
          consecutiveZeroFramesDuringMusic = 0
        }

        if (peak < SILENCE_THRESHOLD) {
          if (trailingSilentFramesSent >= SILENCE_TAIL_FRAMES) {
            continue
          }
          trailingSilentFramesSent++
        } else {
          trailingSilentFramesSent = 0
        }

        val gainMultiplier = if (usingMinVolumeStepFallback && peak in 1..4000) {
          // Boost attenuated stream when OEM ROM scales playback capture by volume step 1
          (14000f / peak.coerceAtLeast(600)).coerceIn(2.5f, 18f)
        } else {
          1.0f
        }

        byteBuffer.clear()
        val byteLen = totalRead * 2
        if (gainMultiplier > 1.05f) {
          for (i in 0 until totalRead) {
            val boosted = (pcmShorts[i] * gainMultiplier).toInt().coerceIn(-32767, 32767).toShort()
            byteBuffer.putShort(boosted)
          }
        } else {
          for (i in 0 until totalRead) {
            byteBuffer.putShort(pcmShorts[i])
          }
        }

        val encoded = Base64.encodeToString(byteBytes, 0, byteLen, Base64.NO_WRAP)
        onAudioFrame(
          WsProtocolMessage.AudioPcmFrame(
            sampleRate = SAMPLE_RATE,
            base64Pcm = encoded,
          )
        )
      }
    } catch (t: Throwable) {
      Log.w(TAG, "Cihaz içi ses yakalama döngüsü sonlandı: ${t.message}")
    } finally {
      isRunning.set(false)
      runCatching { audioRecord?.stop() }
      runCatching { audioRecord?.release() }
      restoreLocalSpeakerVolume()
    }
  }

  private fun muteLocalSpeakerForSmartboardOutput() {
    synchronized(volumeLock) {
      val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
      runCatching {
        if (!volumeSuppressedByUs) {
          wasMusicStreamMuted = audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
          val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
          if (curVol > 0 || savedMusicVolume == null) {
            savedMusicVolume = curVol
          }
          volumeSuppressedByUs = true
          usingMinVolumeStepFallback = false
          suppressionActiveInProcess = true
          // Uygulama aktarim sirasinda kapanirsa ses seviyesi bir sonraki acilista geri yuklensin.
          persistSavedVolume(context, savedMusicVolume, wasMusicStreamMuted)
        }
        audioManager.adjustStreamVolume(
          AudioManager.STREAM_MUSIC,
          AudioManager.ADJUST_MUTE,
          0,
        )
      }
    }
  }

  private fun switchToMinimumVolumeStepFallback() {
    synchronized(volumeLock) {
      if (!volumeSuppressedByUs || usingMinVolumeStepFallback) return
      val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
      runCatching {
        usingMinVolumeStepFallback = true
        audioManager.adjustStreamVolume(
          AudioManager.STREAM_MUSIC,
          AudioManager.ADJUST_UNMUTE,
          0,
        )
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 1, 0)
      }
    }
  }

  fun restoreLocalSpeakerVolume() {
    synchronized(volumeLock) {
      if (!volumeSuppressedByUs) return
      val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
      val targetVolume = savedMusicVolume
      val wasMuted = wasMusicStreamMuted
      volumeSuppressedByUs = false
      usingMinVolumeStepFallback = false
      savedMusicVolume = null
      suppressionActiveInProcess = false
      clearPersistedVolume(context)

      if (audioManager != null) {
        runCatching {
          if (!wasMuted) {
            audioManager.adjustStreamVolume(
              AudioManager.STREAM_MUSIC,
              AudioManager.ADJUST_UNMUTE,
              0,
            )
          }
          if (targetVolume != null && targetVolume > 0 && !wasMuted) {
            audioManager.setStreamVolume(
              AudioManager.STREAM_MUSIC,
              targetVolume,
              0,
            )
          }
        }
      }
    }
  }

  companion object {
    private const val PREFS_NAME = "ekrancast_audio_prefs"
    private const val KEY_SAVED_VOLUME = "saved_music_volume"
    private const val KEY_WAS_MUTED = "was_music_muted"

    /** Bu surecte ses su an bizim tarafimizdan kisik mi? (Kisikken geri yukleme yapilmaz.) */
    @Volatile
    private var suppressionActiveInProcess = false

    private fun persistSavedVolume(context: Context, volume: Int?, wasMuted: Boolean) {
      runCatching {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
          .putInt(KEY_SAVED_VOLUME, volume ?: -1)
          .putBoolean(KEY_WAS_MUTED, wasMuted)
          .commit()
      }
    }

    private fun clearPersistedVolume(context: Context) {
      runCatching {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
      }
    }

    /**
     * Onceki surec ses aktarimi sirasinda kapandiysa (zorla durdurma, cokme) tabletin muzik sesini
     * aktarim oncesindeki duzeyine geri getirir. Aktarim bu surecte calisiyorsa hicbir sey yapmaz.
     */
    fun recoverVolumeIfNeeded(context: Context) {
      if (suppressionActiveInProcess) return
      runCatching {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_SAVED_VOLUME)) return
        val volume = prefs.getInt(KEY_SAVED_VOLUME, -1)
        val wasMuted = prefs.getBoolean(KEY_WAS_MUTED, false)
        prefs.edit().clear().apply()
        if (wasMuted) return
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        if (volume > 0) {
          audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0)
        }
      }
    }

    private const val TAG = "InternalAudioStream"
    const val SAMPLE_RATE = 24000
    private const val FRAME_DURATION_MS = 40
    private const val SAMPLES_PER_FRAME = (SAMPLE_RATE * FRAME_DURATION_MS) / 1000 // 960 samples
    private const val FRAME_BYTE_COUNT = SAMPLES_PER_FRAME * 2 // 1920 bytes
    private const val SILENCE_THRESHOLD = 16
    private const val SILENCE_TAIL_FRAMES = 2
  }
}
