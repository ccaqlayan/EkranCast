package com.example.data

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Tablette kalici kayit dosyasi (sorun incelemesi icin). Dosyalar uygulamaya ozel ic depolamada:
 * `files/logs/ekrancast-yyyyMMdd.log`. Son [KEEP_DAYS] gun tutulur, dosya basina en cok [MAX_FILE_BYTES].
 *
 * Bilgisayardan okuma (debug kurulum, root gerekmez):
 *   adb shell run-as com.aistudio.ekrancast.v8k2mp ls files/logs
 *   adb exec-out run-as com.aistudio.ekrancast.v8k2mp cat files/logs/ekrancast-20261210.log > k.log
 */
object AppLog {
  const val KEEP_DAYS = 7
  const val MAX_FILE_BYTES = 3L * 1024L * 1024L
  private const val EARLY_BUFFER_LIMIT = 200
  private const val TAG = "EkranCast"

  private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "EkranCast-Kayit").apply { isDaemon = true } }
  private val early = ArrayList<String>()

  @Volatile private var dir: File? = null
  @Volatile private var limitNotedFor: String? = null

  fun init(context: Context) {
    if (dir != null) return
    synchronized(this) {
      if (dir != null) return
      val d = File(context.applicationContext.filesDir, "logs")
      runCatching { d.mkdirs() }
      dir = d
      val version = runCatching { com.example.BuildConfig.VERSION_NAME }.getOrDefault("?")
      i("uygulama", "basladi v$version · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}")
      val buffered = synchronized(early) { ArrayList(early).also { early.clear() } }
      executor.execute {
        buffered.forEach { append(it) }
        pruneOldFiles(d)
      }
      val previous = Thread.getDefaultUncaughtExceptionHandler()
      Thread.setDefaultUncaughtExceptionHandler { t, e ->
        runCatching { appendNow(formatLine(System.currentTimeMillis(), "COKME", "${t.name}: ${Log.getStackTraceString(e).take(4000)}")) }
        previous?.uncaughtException(t, e)
      }
    }
  }

  fun i(tag: String, msg: String) = write(tag, msg, null)

  fun w(tag: String, msg: String, t: Throwable? = null) = write(tag, msg, t)

  private fun write(tag: String, msg: String, t: Throwable?) {
    val text = if (t != null) "$msg · ${t.javaClass.simpleName}: ${t.message}" else msg
    runCatching { if (t != null) Log.w(TAG, "[$tag] $text") else Log.i(TAG, "[$tag] $text") }
    val line = formatLine(System.currentTimeMillis(), tag, text)
    if (dir == null) {
      synchronized(early) { if (early.size < EARLY_BUFFER_LIMIT) early.add(line) }
      return
    }
    runCatching { executor.execute { append(line) } }
  }

  private fun append(line: String) {
    runCatching { appendNow(line) }
  }

  private fun appendNow(line: String) {
    val d = dir ?: return
    val name = fileNameFor(System.currentTimeMillis())
    val f = File(d, name)
    if (f.length() >= MAX_FILE_BYTES) {
      if (limitNotedFor != name) {
        limitNotedFor = name
        f.appendText(formatLine(System.currentTimeMillis(), "kayit", "kayit siniri doldu; bugun daha fazla yazilmayacak") + "\n")
      }
      return
    }
    f.appendText(line + "\n")
  }

  private fun pruneOldFiles(d: File) {
    val names = d.list()?.toList() ?: return
    filesToDelete(names, KEEP_DAYS).forEach { runCatching { File(d, it).delete() } }
  }

  internal fun formatLine(timeMs: Long, tag: String, msg: String): String {
    val clean = msg.replace('\n', ' ').replace('\r', ' ')
    return SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(timeMs)) + " [" + tag + "] " + clean
  }

  internal fun fileNameFor(timeMs: Long): String =
    "ekrancast-" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(timeMs)) + ".log"

  /** En yeni [keep] kayit dosyasi kalir; digerleri silinir. Baska dosyalara dokunulmaz. */
  internal fun filesToDelete(names: List<String>, keep: Int): List<String> {
    val logs = names.filter { Regex("""^ekrancast-\d{8}\.log$""").matches(it) }.sortedDescending()
    return logs.drop(keep)
  }
}
