package com.example.server

import com.example.data.CloudBridgeClient
import com.example.data.ForgetQueue
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Tahtadaki EkranCast programiyla (Windows / Pardus) siteye gerek olmadan kablosuz eslesme.
 *
 * Akis: tahta ekraninda `ekrancast:tahta?k=<8 hane>&m=<tahtanin adresleri>` karekodu ve 8 haneli kod gorunur.
 * Tablet okutunca (ya da kodu elle yazinca) bir "teklif" acilir (3 dk, en cok 5 deneme). Tahtadaki program
 * tableti agda bulur (UDP 38091 ya da 8080 taramasi) ve `GET /masaustu/eslestir?kod=&t=` ile kimlik + erisim
 * anahtarini alir. Istek karekoddaki tahta adreslerinden birinden gelmelidir (aradan aktarma onlemi); kod elle
 * yazildiysa adres bilinmez, tablette "su adresteki tahta baglanmak istiyor" onayi sorulur.
 *
 * Sonraki baglantilarda program `GET /masaustu/kim?n=&t=&k=` ile tableti dogrular: yanit tabletin erisim
 * anahtariyla imzalidir ve imzada tabletin kendi adresi vardir; program imzadaki adres baglandigi adrese esit
 * degilse yaniti reddeder (aktarilan yanitla anahtar baskasina gitmez). Yanittaki `unut`, tabletten silinmesi
 * istenen kayitlardir; `eski` ise tabletin "hatirlanan tahtalari sifirla" ile birakdigi eski kimliktir.
 */
object DesktopPairing {
  const val CODE_TTL_MS = 3 * 60 * 1000L
  const val MAX_ATTEMPTS = 5
  const val APPROVAL_TIMEOUT_MS = 60_000L
  const val QR_PREFIX = "ekrancast:tahta?"

  private val CODE = Regex("^[0-9]{8}$")
  private val BOARD_ID = Regex("^[0-9a-f]{32}$")
  private val SHORT = Regex("^[0-9a-f]{12}$")
  private val NONCE = Regex("^[0-9a-f]{16,64}$")
  private val IPV4 = Regex("^(25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])(\\.(25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])){3}$")

  sealed interface State {
    data object Idle : State
    data class Waiting(val manual: Boolean, val sinceMs: Long) : State
    data class AwaitingApproval(val ip: String) : State
    data class Paired(val boardId: String, val ip: String) : State
    data class Failed(val reason: String) : State
  }

  /** Tabletin kimligi: gizli ve ad. Testlerde degistirilir. */
  data class Identity(val gizli: String, val name: String)

  @Volatile
  var identityProvider: () -> Identity? = { null }

  /** "Hatirlanan tahtalari sifirla" ile birakilan eski gizliler (en yeni once). */
  @Volatile
  var previousSecretsProvider: () -> List<String> = { emptyList() }

  private data class Offer(
    val code: String,
    val ips: Set<String>,
    val manual: Boolean,
    val createdMs: Long,
    var attempts: Int = 0,
  )

  private val lock = Any()
  private var offer: Offer? = null
  private var approval: CompletableDeferred<Boolean>? = null

  private val _state = MutableStateFlow<State>(State.Idle)
  val state: StateFlow<State> = _state.asStateFlow()

  // ---------------------------------------------------------------- girdi

  /** Karekod metni ya da elle yazilan 8 haneli kod mu? */
  fun isDesktopInput(raw: String?): Boolean {
    if (raw.isNullOrBlank()) return false
    return parseQr(raw) != null || CODE.matches(raw.replace(" ", "").trim())
  }

  /** `ekrancast:tahta?k=12345678&m=192.168.1.50,10.0.0.5` -> (kod, adresler). */
  fun parseQr(raw: String?): Pair<String, List<String>>? {
    val s = raw?.trim() ?: return null
    if (!s.startsWith(QR_PREFIX, ignoreCase = true) || s.length > 300) return null
    var code: String? = null
    val ips = ArrayList<String>()
    for (part in s.substring(QR_PREFIX.length).split('&')) {
      val eq = part.indexOf('=')
      if (eq <= 0) continue
      val key = part.substring(0, eq)
      val value = part.substring(eq + 1)
      when (key) {
        "k" -> if (CODE.matches(value)) code = value
        "m" -> value.split(',').map { it.trim() }.filter { IPV4.matches(it) }.take(4).forEach { ips += it }
      }
    }
    return code?.let { it to ips }
  }

  /** Okutulan karekod ya da yazilan kodla teklifi acar. */
  fun begin(raw: String, nowMs: Long = System.currentTimeMillis()): Boolean {
    val qr = parseQr(raw)
    val next = if (qr != null) {
      Offer(qr.first, qr.second.toSet(), manual = qr.second.isEmpty(), createdMs = nowMs)
    } else {
      val digits = raw.replace(" ", "").trim()
      if (!CODE.matches(digits)) return false
      Offer(digits, emptySet(), manual = true, createdMs = nowMs)
    }
    synchronized(lock) {
      approval?.complete(false)
      approval = null
      offer = next
    }
    _state.value = State.Waiting(next.manual, nowMs)
    return true
  }

  fun cancel() {
    synchronized(lock) {
      approval?.complete(false)
      approval = null
      offer = null
    }
    _state.value = State.Idle
  }

  /** Bekleyen gecerli teklif var mi (tahta /health ve UDP ile sorar). */
  fun hasOffer(nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
    val o = offer ?: return@synchronized false
    if (nowMs - o.createdMs > CODE_TTL_MS || o.attempts >= MAX_ATTEMPTS) {
      offer = null
      false
    } else {
      true
    }
  }

  /** Elle yazilan kodda tabletteki onay sorusunun yaniti. */
  fun answerApproval(allow: Boolean) {
    val d = synchronized(lock) { approval }
    d?.complete(allow)
  }

  // ---------------------------------------------------------------- /masaustu/eslestir

  /**
   * @return HTTP durum kodu ve JSON govde.
   */
  suspend fun handleEslestir(
    kod: String?,
    boardId: String?,
    remoteIp: String?,
    port: Int,
    nowMs: Long = System.currentTimeMillis(),
  ): Pair<Int, String> {
    val ip = normalizeIp(remoteIp)
    if (kod == null || !CODE.matches(kod) || boardId == null || !BOARD_ID.matches(boardId) || ip == null) {
      return 400 to error("gecersiz")
    }
    var needsApproval = false
    synchronized(lock) {
      val o = offer
      if (o == null || nowMs - o.createdMs > CODE_TTL_MS || o.attempts >= MAX_ATTEMPTS) {
        offer = null
        return 410 to error("eslesme_yok")
      }
      if (approval != null) return 409 to error("onay_bekleniyor")
      if (!constantTimeEquals(o.code, kod)) {
        o.attempts++
        if (o.attempts >= MAX_ATTEMPTS) {
          offer = null
          _state.value = State.Failed("deneme")
        }
        return 403 to error("kod")
      }
      if (!o.manual && ip !in o.ips) {
        // Kod dogru ama istek karekoddaki tahtadan gelmiyor: aradan aktarilmis olabilir.
        o.attempts++
        return 403 to error("kaynak")
      }
      if (o.manual) {
        needsApproval = true
        approval = CompletableDeferred()
      }
    }
    if (needsApproval) {
      _state.value = State.AwaitingApproval(ip)
      val d = synchronized(lock) { approval }
      val allowed = d?.let { withTimeoutOrNull(APPROVAL_TIMEOUT_MS) { it.await() } } == true
      synchronized(lock) {
        approval = null
        if (!allowed) {
          offer = null
        }
      }
      if (!allowed) {
        _state.value = State.Failed("red")
        return 403 to error("onaylanmadi")
      }
    }
    val id = identityProvider() ?: return 503 to error("hazir_degil")
    synchronized(lock) { offer = null }
    _state.value = State.Paired(boardId, ip)
    val body = JSONObject()
      .put("tamam", true)
      .put("kimlik", CloudBridgeClient.deriveKimlik(id.gizli))
      .put("anahtar", CloudBridgeClient.deriveLanAccessKey(id.gizli))
      .put("ad", id.name)
      .put("port", port)
    return 200 to body.toString()
  }

  // ---------------------------------------------------------------- /masaustu/kim

  fun handleKim(nonce: String?, boardId: String?, shortId: String?, localIp: String?, port: Int): Pair<Int, String> {
    val ip = normalizeIp(localIp)
    if (nonce == null || !NONCE.matches(nonce) || boardId == null || !BOARD_ID.matches(boardId) ||
      shortId == null || !SHORT.matches(shortId) || ip == null
    ) {
      return 400 to error("gecersiz")
    }
    val id = identityProvider() ?: return 503 to error("hazir_degil")
    val gizli: String
    val eski: Boolean
    if (CloudBridgeClient.deriveKimlik(id.gizli).startsWith(shortId)) {
      gizli = id.gizli
      eski = false
    } else {
      val old = previousSecretsProvider().firstOrNull { CloudBridgeClient.deriveKimlik(it).startsWith(shortId) }
        ?: return 404 to error("tanimsiz")
      gizli = old
      eski = true
    }
    val kimlik = CloudBridgeClient.deriveKimlik(gizli)
    val anahtar = CloudBridgeClient.deriveLanAccessKey(gizli)
    val unut = if (eski) emptyList() else ForgetQueue.shortIdsFor(boardId).take(20)
    val name = if (eski) "" else id.name
    val imza = hmacHex(anahtar, kimMessage(nonce, boardId, kimlik, ip, port, eski, unut, name))
    val body = JSONObject()
      .put("tamam", true)
      .put("kimlik", kimlik)
      .put("ad", name)
      .put("ip", ip)
      .put("port", port)
      .put("eski", eski)
      .put("unut", JSONArray(unut))
      .put("imza", imza)
    return 200 to body.toString()
  }

  /** Imzalanan metin; tahtadaki program da ayni sekilde kurar. */
  fun kimMessage(
    nonce: String,
    boardId: String,
    kimlik: String,
    ip: String,
    port: Int,
    eski: Boolean,
    unut: List<String>,
    name: String,
  ): String = listOf(
    "ekrancast-kim", nonce, boardId, kimlik, ip, port.toString(), if (eski) "1" else "0", unut.joinToString(","), name,
  ).joinToString("|")

  fun hmacHex(key: String, message: String): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
    val out = mac.doFinal(message.toByteArray(Charsets.UTF_8))
    val sb = StringBuilder(out.size * 2)
    for (b in out) {
      val v = b.toInt() and 0xFF
      sb.append("0123456789abcdef"[v ushr 4]).append("0123456789abcdef"[v and 0x0F])
    }
    return sb.toString()
  }

  /** UDP sorusuna (tahta tableti ariyor) verilecek yanit; yanit verilmeyecekse null. */
  fun udpAnswer(raw: String, port: Int, nowMs: Long = System.currentTimeMillis()): String? {
    if (raw.length > 2000) return null
    val q = runCatching { JSONObject(raw) }.getOrNull() ?: return null
    if (q.optString("t") != "ekrancast_ara") return null
    val id = identityProvider() ?: return null
    val asked = HashSet<String>()
    q.optJSONArray("k")?.let { arr -> for (i in 0 until minOf(arr.length(), 40)) asked += arr.optString(i) }
    val mine = (listOf(id.gizli) + previousSecretsProvider()).map { CloudBridgeClient.deriveKimlik(it).take(12) }
    val matched = mine.filter { it in asked }
    val pairing = q.optBoolean("e", false) && hasOffer(nowMs)
    if (matched.isEmpty() && !pairing) return null
    return JSONObject()
      .put("t", "ekrancast_burada")
      .put("k", JSONArray(matched))
      .put("e", pairing)
      .put("port", port)
      .toString()
  }

  fun normalizeIp(raw: String?): String? {
    val s = raw?.trim()?.removePrefix("/")?.removePrefix("::ffff:") ?: return null
    return if (IPV4.matches(s)) s else null
  }

  private fun error(code: String): String = JSONObject().put("tamam", false).put("hata", code).toString()

  private fun constantTimeEquals(a: String, b: String): Boolean {
    if (a.length != b.length) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
    return diff == 0
  }

  internal fun resetForTest() {
    synchronized(lock) {
      approval?.complete(false)
      approval = null
      offer = null
    }
    _state.value = State.Idle
    identityProvider = { null }
    previousSecretsProvider = { emptyList() }
  }
}
