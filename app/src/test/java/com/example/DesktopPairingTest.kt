package com.example

import com.example.data.CloudBridgeClient
import com.example.server.DesktopPairing
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Tahtadaki program ile kablosuz eslesme: kod, kaynak adres, onay, imza ve UDP. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DesktopPairingTest {
  private val gizli = "00".repeat(32)
  private val old = "11".repeat(32)
  private val board = "0123456789abcdef0123456789abcdef"
  private val qr = "ekrancast:tahta?k=12345678&m=192.168.1.50,10.0.0.5"

  @Before
  fun setUp() {
    DesktopPairing.resetForTest()
    com.example.data.ForgetQueue.resetForTest()
    DesktopPairing.identityProvider = { DesktopPairing.Identity(gizli, "Öğretmen Tableti") }
    DesktopPairing.previousSecretsProvider = { listOf(old) }
  }

  @After
  fun tearDown() {
    DesktopPairing.resetForTest()
    com.example.data.ForgetQueue.resetForTest()
  }

  @Test
  fun parsesQrAndCodes() {
    assertEquals("12345678" to listOf("192.168.1.50", "10.0.0.5"), DesktopPairing.parseQr(qr))
    assertNull(DesktopPairing.parseQr("ekrancast:tahta?k=1234"))
    assertNull(DesktopPairing.parseQr("https://caqlayan.com.tr/baglan?k=12345678"))
    assertEquals(listOf("10.0.0.5"), DesktopPairing.parseQr("ekrancast:tahta?k=12345678&m=999.1.1.1,10.0.0.5,evil")!!.second)
    assertTrue(DesktopPairing.isDesktopInput("1234 5678"))
    assertFalse(DesktopPairing.isDesktopInput("123456"))
    assertTrue(CloudBridgeClient.isValidPairingInput(qr))
    assertTrue(CloudBridgeClient.isValidPairingInput("12345678"))
    assertTrue(CloudBridgeClient.isValidPairingInput("123456"))
  }

  @Test
  fun eslestir_rejectsWrongSourceWrongCodeAndExpiry() = runBlocking {
    // Teklif yokken
    assertEquals(410, DesktopPairing.handleEslestir("12345678", board, "192.168.1.50", 8080).first)

    DesktopPairing.begin(qr, nowMs = 1_000L)
    assertTrue(DesktopPairing.hasOffer(nowMs = 1_000L))
    // Dogru kod ama karekodda olmayan adresten (aradan aktarma): reddedilir, anahtar verilmez
    val relay = DesktopPairing.handleEslestir("12345678", board, "192.168.1.99", 8080, nowMs = 2_000L)
    assertEquals(403, relay.first)
    assertFalse(relay.second.contains("anahtar"))
    // Yanlis kod
    assertEquals(403, DesktopPairing.handleEslestir("00000000", board, "192.168.1.50", 8080, nowMs = 2_000L).first)
    // Gecersiz tahta kimligi
    assertEquals(400, DesktopPairing.handleEslestir("12345678", "x", "192.168.1.50", 8080, nowMs = 2_000L).first)
    // Suresi gecmis
    assertEquals(410, DesktopPairing.handleEslestir("12345678", board, "192.168.1.50", 8080,
      nowMs = 1_000L + DesktopPairing.CODE_TTL_MS + 1).first)
  }

  @Test
  fun eslestir_attemptLimit() = runBlocking {
    DesktopPairing.begin(qr, nowMs = 0L)
    repeat(DesktopPairing.MAX_ATTEMPTS) {
      assertEquals(403, DesktopPairing.handleEslestir("0000000$it", board, "192.168.1.50", 8080, nowMs = 10L).first)
    }
    // Dogru kod bile artik gecmez
    assertEquals(410, DesktopPairing.handleEslestir("12345678", board, "192.168.1.50", 8080, nowMs = 10L).first)
    assertTrue(DesktopPairing.state.value is DesktopPairing.State.Failed)
  }

  @Test
  fun eslestir_successFromQrSource() = runBlocking {
    DesktopPairing.begin(qr, nowMs = 0L)
    val (status, body) = DesktopPairing.handleEslestir("12345678", board, "::ffff:10.0.0.5", 8081, nowMs = 10L)
    assertEquals(200, status)
    val json = JSONObject(body)
    assertEquals("72f5f1616572461b06ed97184b8db5c4", json.getString("kimlik"))
    assertEquals("17c2ddae9a40a0367de545e359313861", json.getString("anahtar"))
    assertEquals("Öğretmen Tableti", json.getString("ad"))
    assertEquals(8081, json.getInt("port"))
    assertEquals(DesktopPairing.State.Paired(board, "10.0.0.5"), DesktopPairing.state.value)
    // Teklif bir kez kullanilir
    assertEquals(410, DesktopPairing.handleEslestir("12345678", board, "10.0.0.5", 8081, nowMs = 20L).first)
  }

  @Test
  fun eslestir_manualCodeNeedsApproval() = runBlocking {
    DesktopPairing.begin("1234 5678", nowMs = 0L)
    val pending = async { DesktopPairing.handleEslestir("12345678", board, "192.168.1.77", 8080, nowMs = 10L) }
    var waited = 0
    while (DesktopPairing.state.value !is DesktopPairing.State.AwaitingApproval && waited < 200) {
      delay(10); waited++
    }
    assertEquals(DesktopPairing.State.AwaitingApproval("192.168.1.77"), DesktopPairing.state.value)
    DesktopPairing.answerApproval(true)
    assertEquals(200, pending.await().first)

    // Reddedilirse anahtar verilmez
    DesktopPairing.begin("12345678", nowMs = 0L)
    val denied = async { DesktopPairing.handleEslestir("12345678", board, "192.168.1.77", 8080, nowMs = 10L) }
    waited = 0
    while (DesktopPairing.state.value !is DesktopPairing.State.AwaitingApproval && waited < 200) {
      delay(10); waited++
    }
    DesktopPairing.answerApproval(false)
    val r = denied.await()
    assertEquals(403, r.first)
    assertFalse(r.second.contains("anahtar"))
  }

  @Test
  fun kim_signsOwnAddressAndForgetList() {
    val nonce = "ab".repeat(16)
    com.example.data.ForgetQueue.add(board, "aaaaaaaaaaaa")
    val (status, body) = DesktopPairing.handleKim(nonce, board, "72f5f1616572", "192.168.1.182", 8080)
    assertEquals(200, status)
    val j = JSONObject(body)
    assertEquals("192.168.1.182", j.getString("ip"))
    assertFalse(j.getBoolean("eski"))
    assertEquals("aaaaaaaaaaaa", j.getJSONArray("unut").getString(0))
    val anahtar = CloudBridgeClient.deriveLanAccessKey(gizli)
    val expected = DesktopPairing.hmacHex(anahtar, DesktopPairing.kimMessage(
      nonce, board, j.getString("kimlik"), "192.168.1.182", 8080, false, listOf("aaaaaaaaaaaa"), "Öğretmen Tableti"))
    assertEquals(expected, j.getString("imza"))
    // Aktarilan yanit: tahta 192.168.1.99'a baglandiysa imzadaki adres uyusmaz -> program reddeder.
    val relayed = DesktopPairing.hmacHex(anahtar, DesktopPairing.kimMessage(
      nonce, board, j.getString("kimlik"), "192.168.1.99", 8080, false, listOf("aaaaaaaaaaaa"), "Öğretmen Tableti"))
    assertFalse(relayed == j.getString("imza"))

    // Eski kimlik (sifirlama oncesi): eski anahtarla imzali "eski" yaniti
    val oldShort = CloudBridgeClient.deriveKimlik(old).take(12)
    val oldJ = JSONObject(DesktopPairing.handleKim(nonce, board, oldShort, "192.168.1.182", 8080).second)
    assertTrue(oldJ.getBoolean("eski"))
    assertEquals(
      DesktopPairing.hmacHex(CloudBridgeClient.deriveLanAccessKey(old), DesktopPairing.kimMessage(
        nonce, board, CloudBridgeClient.deriveKimlik(old), "192.168.1.182", 8080, true, emptyList(), "")),
      oldJ.getString("imza"),
    )
    // Tanimsiz kimlik / gecersiz parametre
    assertEquals(404, DesktopPairing.handleKim(nonce, board, "bbbbbbbbbbbb", "192.168.1.182", 8080).first)
    assertEquals(400, DesktopPairing.handleKim("kisa", board, "72f5f1616572", "192.168.1.182", 8080).first)
  }

  @Test
  fun hmacMatchesKnownVector() {
    // RFC 4231 test 2: key "Jefe", "what do ya want for nothing?"
    assertEquals(
      "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
      DesktopPairing.hmacHex("Jefe", "what do ya want for nothing?"),
    )
    // Tahtadaki programin (windows/src/Sinama.cs) ayni vektoru
    assertEquals(
      "0afddb02543c0f00ac87123a2090314d6b085d5850a1d35372acaecf68459bb7",
      DesktopPairing.hmacHex("17c2ddae9a40a0367de545e359313861", DesktopPairing.kimMessage(
        "ab".repeat(16), board, "72f5f1616572461b06ed97184b8db5c4", "192.168.1.182", 8080, false,
        listOf("aaaaaaaaaaaa"), "Öğretmen Tableti")),
    )
  }

  @Test
  fun udpAnswersOnlyKnownOrPairing() {
    val me = CloudBridgeClient.deriveKimlik(gizli).take(12)
    assertNull(DesktopPairing.udpAnswer("""{"t":"ekrancast_ara","k":["bbbbbbbbbbbb"],"e":false}""", 8080))
    assertNull(DesktopPairing.udpAnswer("garbage", 8080))
    val a = JSONObject(DesktopPairing.udpAnswer("""{"t":"ekrancast_ara","k":["$me"]}""", 8080)!!)
    assertEquals("ekrancast_burada", a.getString("t"))
    assertEquals(me, a.getJSONArray("k").getString(0))
    assertFalse(a.toString().contains(CloudBridgeClient.deriveLanAccessKey(gizli)))
    // Eslesme bekleyen tablet, kimligi sorulmasa da yanit verir
    assertNull(DesktopPairing.udpAnswer("""{"t":"ekrancast_ara","k":[],"e":true}""", 8080))
    DesktopPairing.begin(qr)
    val p = JSONObject(DesktopPairing.udpAnswer("""{"t":"ekrancast_ara","k":[],"e":true}""", 8080)!!)
    assertTrue(p.getBoolean("e"))
  }
}
