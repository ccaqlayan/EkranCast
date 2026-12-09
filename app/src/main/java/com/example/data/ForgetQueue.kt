package com.example.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/**
 * Bir tahtada hatirlanan bir tablet kaydinin silinmesi istegi.
 * [shortId]: silinecek tabletin kimliginin ilk 12 hanesi. [gizli]: istegi imzalayan gizli; null ise tabletin
 * su anki gizlisi. ("Hatirlanan tahtalari sifirla" eski kimlik icin eski gizliyle istek birakir.)
 */
data class ForgetRequest(
  val boardId: String,
  val shortId: String,
  val gizli: String?,
  val createdMs: Long,
)

/**
 * Tahtalardaki (caqlayan.com.tr/baglan ve kablosuz tahta programi) hatirlanan tablet kayitlarini silme istekleri.
 *
 * Tahtadaki sil dugmesi kaldirildi; silme tabletten istenir. Istek, tahtanin bir sonraki listesinde kaydin artik
 * olmadigi goruluncaya kadar (en cok [MAX_AGE_MS]) kalir ve her duyuruda siteye yeniden gonderilir; site istegi
 * kalici tutar, tahta /baglan'i acinca uygular. Kablosuz tahta programi istekleri dogrudan tabletten alir.
 */
object ForgetQueue {
  const val MAX_AGE_MS = 60L * 24 * 60 * 60 * 1000
  private const val MAX_ITEMS = 200
  private const val PREFS = "ekrancast_unut"
  private const val KEY = "istekler"
  private val ID = Regex("^[0-9a-f]{32}$")
  private val SHORT = Regex("^[0-9a-f]{12}$")
  private val GIZLI = Regex("^[0-9a-f]{64}$")

  private val _items = MutableStateFlow<List<ForgetRequest>>(emptyList())
  val items: StateFlow<List<ForgetRequest>> = _items.asStateFlow()

  @Volatile
  private var appContext: Context? = null

  @Volatile
  private var loaded = false

  /** Istek eklenince cagrilir (siteye hemen gonderilsin diye). */
  @Volatile
  var onChanged: (() -> Unit)? = null

  fun load(context: Context) {
    appContext = context.applicationContext
    if (loaded) return
    synchronized(this) {
      if (loaded) return
      loaded = true
      val raw = runCatching {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
      }.getOrNull()
      val parsed = parse(raw)
      _items.update { current -> (parsed + current).distinctBy { Triple(it.boardId, it.shortId, it.gizli) } }
    }
  }

  fun add(boardId: String, shortId: String, gizli: String? = null, nowMs: Long = System.currentTimeMillis()): Boolean {
    if (!ID.matches(boardId) || !SHORT.matches(shortId)) return false
    if (gizli != null && !GIZLI.matches(gizli)) return false
    _items.update { list ->
      if (list.any { it.boardId == boardId && it.shortId == shortId && it.gizli == gizli }) {
        list
      } else {
        (list + ForgetRequest(boardId, shortId, gizli, nowMs)).takeLast(MAX_ITEMS)
      }
    }
    persist()
    onChanged?.invoke()
    return true
  }

  fun isPending(boardId: String, shortId: String): Boolean =
    _items.value.any { it.boardId == boardId && it.shortId == shortId }

  /** Tahta guncel listesini bildirdi: listede artik olmayan kayitlarin istekleri tamamlanmistir. */
  fun confirm(boardId: String, presentShortIds: Set<String>) {
    var changed = false
    _items.update { list ->
      val kept = list.filterNot { it.boardId == boardId && it.shortId !in presentShortIds }
      changed = kept.size != list.size
      kept
    }
    if (changed) persist()
  }

  /** Gonderilecek gecerli istekler (suresi gecenler atilir). */
  fun active(nowMs: Long = System.currentTimeMillis()): List<ForgetRequest> {
    val list = _items.value
    val fresh = list.filter { nowMs - it.createdMs < MAX_AGE_MS }
    if (fresh.size != list.size) {
      _items.value = fresh
      persist()
    }
    return fresh
  }

  /** Bu tahtadan silinmesi istenen kimlik baslari (kablosuz tahta programina /masaustu/kim yanitinda gider). */
  fun shortIdsFor(boardId: String): List<String> =
    active().filter { it.boardId == boardId }.map { it.shortId }.distinct()

  private fun persist() {
    val context = appContext ?: return
    runCatching {
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, encode(_items.value)).apply()
    }
  }

  internal fun encode(list: List<ForgetRequest>): String {
    val arr = JSONArray()
    for (r in list) {
      val o = JSONObject().put("t", r.boardId).put("k", r.shortId).put("ms", r.createdMs)
      if (r.gizli != null) o.put("g", r.gizli)
      arr.put(o)
    }
    return arr.toString()
  }

  internal fun parse(raw: String?): List<ForgetRequest> {
    if (raw.isNullOrBlank()) return emptyList()
    val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
    val out = ArrayList<ForgetRequest>()
    for (i in 0 until arr.length()) {
      val o = arr.optJSONObject(i) ?: continue
      val t = o.optString("t")
      val k = o.optString("k")
      val g = if (o.has("g")) o.optString("g") else null
      if (!ID.matches(t) || !SHORT.matches(k)) continue
      if (g != null && !GIZLI.matches(g)) continue
      out += ForgetRequest(t, k, g, o.optLong("ms"))
    }
    return out
  }

  internal fun resetForTest() {
    _items.value = emptyList()
    onChanged = null
  }
}
