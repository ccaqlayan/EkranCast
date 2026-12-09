package com.example.data

import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/** Tahtanin tablete hangi yoldan bagli oldugu. */
enum class BoardRoute { WIFI, USB, SITE }

/** Bir tahtanin hatirladigi tablet (tahtanin bildirdigi ozet): kimligin ilk 12 hanesi ve adi. */
data class BoardTablet(val shortId: String, val name: String)

/**
 * Daha once baglanmis (ya da adi verilmis) bir tahta. [name] bos ise adsizdir.
 * [tablets]: tahtanin (caqlayan.com.tr/baglan ya da kablosuz tahta programi) hatirladigi tabletler.
 */
data class KnownBoard(
  val id: String,
  val name: String,
  val firstSeenMs: Long,
  val lastSeenMs: Long,
  val lastRoute: BoardRoute,
  val tablets: List<BoardTablet> = emptyList(),
  val tabletsUpdatedMs: Long = 0L,
)

/** Su an bagli bir izleyici baglantisi. [boardId] eski sayfalarda / site koprusunde (site guncellenmeden) yoktur. */
data class ConnectedBoard(
  val clientId: String,
  val boardId: String?,
  val reportedName: String?,
  val route: BoardRoute,
  val address: String?,
  val browser: String?,
  val connectedAtMs: Long,
)

/**
 * Tahta kimlikleri ve sinif adlari (9B, 11C ...).
 *
 * Kimligi tahta uretir ve kendi tarayicisinda saklar (sitede ya da izleme sayfasinda); her baglantida tablete
 * bildirir. Ad tablette tutulur (asil kaynak) ve tahtaya da gonderilir; tahta bir sonraki baglantida adi geri
 * bildirir, boylece uygulama verisi silinse ya da baska tablete baglansa da ad bilinir. Tablette verilen ad,
 * tahtanin bildirdiginden onceliklidir. Kimlik yalnizca etiket icindir: baglanti onayini hicbir sekilde etkilemez.
 */
object BoardDirectory {
  const val MAX_NAME_LENGTH = 16
  private const val MAX_RECORDS = 60
  private const val PREFS = "ekrancast_tahtalar"
  private const val KEY_LIST = "liste"

  private val ID_PATTERN = Regex("^[0-9a-f]{32}$")
  private val SHORT_PATTERN = Regex("^[0-9a-f]{12}$")
  private val SPACES = Regex("\\s+")

  private val _known = MutableStateFlow<Map<String, KnownBoard>>(emptyMap())
  val known: StateFlow<Map<String, KnownBoard>> = _known.asStateFlow()

  private val _connected = MutableStateFlow<List<ConnectedBoard>>(emptyList())
  val connected: StateFlow<List<ConnectedBoard>> = _connected.asStateFlow()

  /** Baglanti kaydindan once (onay beklerken) bilinen bilgiler; kayit aninda [connected]'a tasinir. */
  private val meta = ConcurrentHashMap<String, ConnectedBoard>()

  @Volatile
  private var appContext: Context? = null

  @Volatile
  private var loaded = false

  /** Kayitli tahta adlarini okur (bir kez). */
  fun load(context: Context) {
    appContext = context.applicationContext
    if (loaded) return
    synchronized(this) {
      if (loaded) return
      loaded = true
      val raw = runCatching {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LIST, null)
      }.getOrNull()
      val parsed = parseRecords(raw)
      _known.update { current -> parsed + current }
    }
  }

  fun isValidId(id: String?): Boolean = id != null && ID_PATTERN.matches(id)

  /** Ad temizligi: kontrol karakterleri atilir, bosluklar tek bosluga iner, en cok [MAX_NAME_LENGTH] karakter. */
  fun sanitizeName(raw: String?): String? {
    if (raw == null) return null
    val cleaned = raw.filter { !it.isISOControl() }.replace(SPACES, " ").trim().take(MAX_NAME_LENGTH).trim()
    return cleaned.ifEmpty { null }
  }

  /** Bu kimligin tablette ya da tahtanin bildirdigi adi; yoksa null. */
  fun nameFor(boardId: String?): String? {
    if (boardId == null) return null
    return _known.value[boardId]?.name?.ifEmpty { null }
  }

  /** Onay bekleyen (henuz kaydolmamis) baglantinin adi. */
  fun pendingName(clientId: String): String? = meta[clientId]?.let { displayName(it) }

  /** Bagli bir baglantinin gorunen adi: tablette verilen ad, yoksa tahtanin bildirdigi. */
  fun displayName(board: ConnectedBoard, known: Map<String, KnownBoard> = _known.value): String? =
    board.boardId?.let { known[it]?.name?.ifEmpty { null } } ?: board.reportedName

  /** Onay oncesi bilinenler (/ws acilisinda ya da koprü "geldi"sinde). */
  fun noteClient(
    clientId: String,
    boardId: String?,
    reportedName: String?,
    route: BoardRoute,
    address: String?,
    browser: String?,
    nowMs: Long = System.currentTimeMillis(),
  ) {
    val id = boardId?.takeIf { isValidId(it) }
    meta[clientId] = ConnectedBoard(clientId, id, sanitizeName(reportedName), route, address, browser, nowMs)
  }

  /** Koprü sayfasi kimligini sonradan (ilk iletisinde) bildirir; bagliysa ya da onay bekliyorsa guncellenir. */
  fun identify(clientId: String, boardId: String?, reportedName: String?, nowMs: Long = System.currentTimeMillis()) {
    val id = boardId?.takeIf { isValidId(it) } ?: return
    val name = sanitizeName(reportedName)
    meta.computeIfPresent(clientId) { _, m -> m.copy(boardId = id, reportedName = name ?: m.reportedName) }
    var updated: ConnectedBoard? = null
    _connected.update { list ->
      list.map { b ->
        if (b.clientId == clientId) b.copy(boardId = id, reportedName = name ?: b.reportedName).also { updated = it } else b
      }
    }
    updated?.let { touch(it, nowMs) }
  }

  /** LanSignalingServer.registerViewer'dan: baglanti artik bagli sayilir. */
  fun onRegistered(clientId: String, nowMs: Long = System.currentTimeMillis()) {
    val m = meta.remove(clientId) ?: ConnectedBoard(
      clientId = clientId,
      boardId = null,
      reportedName = null,
      route = if (clientId.startsWith(SITE_PREFIX)) BoardRoute.SITE else BoardRoute.WIFI,
      address = null,
      browser = null,
      connectedAtMs = nowMs,
    )
    val entry = m.copy(connectedAtMs = nowMs)
    _connected.update { list -> list.filterNot { it.clientId == clientId } + entry }
    touch(entry, nowMs)
  }

  /** LanSignalingServer.unregisterViewer'dan (ve onay beklerken ayrilanlar icin). */
  fun onUnregistered(clientId: String) {
    meta.remove(clientId)
    _connected.update { list -> list.filterNot { it.clientId == clientId } }
  }

  fun onAllUnregistered() {
    meta.clear()
    _connected.value = emptyList()
  }

  /** Tahtaya ad verir (bos ad = adi siler). Kayit kalici; bagliysa tahtaya da bildirilir. */
  fun rename(boardId: String, rawName: String?, nowMs: Long = System.currentTimeMillis()): String? {
    if (!isValidId(boardId)) return null
    val name = sanitizeName(rawName).orEmpty()
    _known.update { map ->
      val old = map[boardId]
      val route = old?.lastRoute ?: _connected.value.firstOrNull { it.boardId == boardId }?.route ?: BoardRoute.WIFI
      map + (boardId to (old ?: KnownBoard(boardId, "", nowMs, nowMs, route)).copy(name = name))
    }
    persist()
    AppLog.i("tahta", "tahta ${boardId.take(6)} adi " + if (name.isEmpty()) "silindi" else "verildi")
    for (b in _connected.value) {
      if (b.boardId == boardId) BroadcastSessionHub.lanServer.sendRawTo(b.clientId, nameMessage(name))
    }
    return name.ifEmpty { null }
  }

  /**
   * Tahta hatirladigi tabletlerin listesini bildirdi (izleme sayfasi `tahta_tabletler`). Kayda yazilir; listede
   * artik olmayan kayitlarin silme istekleri tamamlanmis sayilir.
   */
  fun setBoardTablets(clientId: String, raw: org.json.JSONArray?, nowMs: Long = System.currentTimeMillis()) {
    val boardId = _connected.value.firstOrNull { it.clientId == clientId }?.boardId ?: return
    if (raw == null) return
    val list = ArrayList<BoardTablet>()
    for (i in 0 until minOf(raw.length(), 20)) {
      val o = raw.optJSONObject(i) ?: continue
      val k = o.optString("k")
      if (!SHORT_PATTERN.matches(k) || list.any { it.shortId == k }) continue
      val name = o.optString("a").filter { !it.isISOControl() }.replace(SPACES, " ").trim().take(40)
      list += BoardTablet(k, name.ifEmpty { "EkranCast Tableti" })
    }
    _known.update { map ->
      val old = map[boardId] ?: KnownBoard(boardId, "", nowMs, nowMs, BoardRoute.WIFI)
      map + (boardId to old.copy(tablets = list, tabletsUpdatedMs = nowMs))
    }
    persist()
    ForgetQueue.confirm(boardId, list.map { it.shortId }.toSet())
  }

  /** Hatirlanan tahtayi unutur (adi ve kaydi silinir). Bagliysa baglantisi surer, adsiz gorunur. */
  fun forget(boardId: String) {
    _known.update { it - boardId }
    persist()
    for (b in _connected.value) {
      if (b.boardId == boardId) BroadcastSessionHub.lanServer.sendRawTo(b.clientId, nameMessage(""))
    }
  }

  fun nameMessage(name: String): String = JSONObject().put("type", "tahta_ad").put("ad", name).toString()

  /**
   * Ayni tahtanin birden cok baglantisi (sayfa yenileme, USB<->Wi-Fi gecisi) tek satir sayilir.
   * En son baglanan bilgisi, ilk baglanma ani ile gosterilir.
   */
  fun distinctBoards(list: List<ConnectedBoard>): List<ConnectedBoard> =
    list.groupBy { it.boardId ?: it.clientId }
      .values
      .map { group ->
        val latest = group.maxBy { it.connectedAtMs }
        latest.copy(connectedAtMs = group.minOf { it.connectedAtMs })
      }
      .sortedBy { it.connectedAtMs }

  /** Ana ekranda tek satir: "9B tahtası bağlı", "9B ve 11C tahtaları bağlı", "9B tahtası ve 1 tahta daha bağlı". */
  fun summary(names: List<String?>): String? {
    if (names.isEmpty()) return null
    val named = names.filterNotNull()
    val unnamed = names.size - named.size
    if (named.isEmpty()) return "${names.size} tahta bağlı"
    val shown = named.take(3)
    val extra = unnamed + (named.size - shown.size)
    val list = when (shown.size) {
      1 -> shown[0]
      else -> shown.dropLast(1).joinToString(", ") + " ve " + shown.last()
    }
    return if (extra > 0) {
      shown.joinToString(", ") + (if (shown.size == 1) " tahtası" else " tahtaları") + " ve $extra tahta daha bağlı"
    } else {
      list + (if (shown.size == 1) " tahtası bağlı" else " tahtaları bağlı")
    }
  }

  // --- ic isler ---

  private fun touch(entry: ConnectedBoard, nowMs: Long) {
    val id = entry.boardId ?: return
    _known.update { map ->
      val old = map[id]
      // Tablette ad yoksa tahtanin bildirdigi ad alinir.
      val name = old?.name?.ifEmpty { null } ?: entry.reportedName.orEmpty()
      map + (id to (old ?: KnownBoard(id, "", nowMs, nowMs, entry.route)).copy(name = name, lastSeenMs = nowMs, lastRoute = entry.route))
    }
    pruneIfNeeded()
    persist()
    // Tahtanin kaydinda ad yoksa (ya da eskiyse) tabletteki adi ona da yaz.
    val name = nameFor(id)
    if (name != null && name != entry.reportedName) {
      BroadcastSessionHub.lanServer.sendRawTo(entry.clientId, nameMessage(name))
    }
  }

  private fun pruneIfNeeded() {
    _known.update { map ->
      if (map.size <= MAX_RECORDS) return@update map
      val connectedIds = _connected.value.mapNotNull { it.boardId }.toSet()
      val removable = map.values
        .filter { it.id !in connectedIds }
        .sortedWith(compareBy<KnownBoard> { it.name.isNotEmpty() }.thenBy { it.lastSeenMs })
      val drop = removable.take(map.size - MAX_RECORDS).map { it.id }.toSet()
      map - drop
    }
  }

  private fun persist() {
    val context = appContext ?: return
    val json = encodeRecords(_known.value.values)
    runCatching {
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LIST, json).apply()
    }
  }

  internal fun encodeRecords(records: Collection<KnownBoard>): String {
    val arr = JSONArray()
    for (r in records) {
      arr.put(
        JSONObject()
          .put("t", r.id)
          .put("ad", r.name)
          .put("ilk", r.firstSeenMs)
          .put("son", r.lastSeenMs)
          .put("yol", r.lastRoute.name)
          .put("tb", JSONArray().apply { r.tablets.forEach { put(JSONObject().put("k", it.shortId).put("a", it.name)) } })
          .put("tbms", r.tabletsUpdatedMs)
      )
    }
    return arr.toString()
  }

  internal fun parseRecords(raw: String?): Map<String, KnownBoard> {
    if (raw.isNullOrBlank()) return emptyMap()
    val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyMap()
    val out = LinkedHashMap<String, KnownBoard>()
    for (i in 0 until arr.length()) {
      val o = arr.optJSONObject(i) ?: continue
      val id = o.optString("t")
      if (!isValidId(id)) continue
      val route = runCatching { BoardRoute.valueOf(o.optString("yol")) }.getOrDefault(BoardRoute.WIFI)
      val tablets = ArrayList<BoardTablet>()
      val tb = o.optJSONArray("tb")
      if (tb != null) {
        for (j in 0 until minOf(tb.length(), 20)) {
          val t = tb.optJSONObject(j) ?: continue
          val k = t.optString("k")
          if (SHORT_PATTERN.matches(k)) tablets += BoardTablet(k, t.optString("a").take(40))
        }
      }
      out[id] = KnownBoard(
        id = id,
        name = sanitizeName(o.optString("ad")).orEmpty(),
        firstSeenMs = o.optLong("ilk"),
        lastSeenMs = o.optLong("son"),
        lastRoute = route,
        tablets = tablets,
        tabletsUpdatedMs = o.optLong("tbms"),
      )
    }
    return out
  }

  /** Testler icin. */
  internal fun resetForTest() {
    meta.clear()
    _connected.value = emptyList()
    _known.value = emptyMap()
  }

  private const val SITE_PREFIX = "kopru:"
}
