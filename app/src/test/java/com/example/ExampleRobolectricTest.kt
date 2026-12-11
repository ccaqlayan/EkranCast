package com.example

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.AnnotationSyncEngine
import com.example.data.BroadcastSessionHub
import com.example.model.BroadcastStatus
import com.example.model.DrawingTool
import com.example.model.NormalizedPoint
import com.example.model.SignalingProtocol
import com.example.model.StreamQualityConfig
import com.example.model.StrokeAuthor
import com.example.model.SystemNavKey
import com.example.model.WsProtocolMessage
import com.example.server.LanSignalingServer
import com.example.server.WebRtcSignalingBridge
import com.example.service.SystemOverlayManager
import com.example.ui.theme.EkranCastTheme
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Before
  fun setUp() {
    BroadcastSessionHub.syncEngine.clearAll()
    BroadcastSessionHub.setStatus(BroadcastStatus.READY)
    BroadcastSessionHub.setAppInForeground(true)
    BroadcastSessionHub.setEphemeralMode(false)
    BroadcastSessionHub.updateLocalIp("192.168.1.42")
    ShadowSettings.setCanDrawOverlays(false)
  }

  @Test
  fun `app name matches EkranCast`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("EkranCast", appName)
  }

  @Test
  fun `signaling protocol encodes and decodes ephemeral strokes and webrtc messages`() {
    val startMsg = WsProtocolMessage.StrokeStart(
      id = "s1",
      author = StrokeAuthor.BROWSER,
      tool = DrawingTool.HIGHLIGHTER,
      colorHex = "#00E5FF",
      normalizedWidth = 0.008f,
      point = NormalizedPoint(0.25f, 0.75f),
      ephemeral = true,
    )
    val raw = SignalingProtocol.encode(startMsg)
    val decoded = SignalingProtocol.decode(raw) as WsProtocolMessage.StrokeStart
    assertEquals("s1", decoded.id)
    assertEquals(StrokeAuthor.BROWSER, decoded.author)
    assertEquals(DrawingTool.HIGHLIGHTER, decoded.tool)
    assertEquals("#00E5FF", decoded.colorHex)
    assertTrue(decoded.ephemeral)
    assertEquals(0.25f, decoded.point.x, 0.0001f)
    assertEquals(0.75f, decoded.point.y, 0.0001f)

    // Verify remote tap, swipe, and global navigation protocol messages
    val tap = WsProtocolMessage.RemoteTap(NormalizedPoint(0.4f, 0.6f))
    val decodedTap = SignalingProtocol.decode(SignalingProtocol.encode(tap)) as WsProtocolMessage.RemoteTap
    assertEquals(0.4f, decodedTap.point.x, 0.0001f)
    assertEquals(0.6f, decodedTap.point.y, 0.0001f)

    val swipe = WsProtocolMessage.RemoteSwipe(
      points = listOf(NormalizedPoint(0.5f, 0.8f), NormalizedPoint(0.5f, 0.2f)),
      durationMs = 240L,
    )
    val decodedSwipe = SignalingProtocol.decode(SignalingProtocol.encode(swipe)) as WsProtocolMessage.RemoteSwipe
    assertEquals(2, decodedSwipe.points.size)
    assertEquals(240L, decodedSwipe.durationMs)

    val nav = WsProtocolMessage.RemoteNavAction(SystemNavKey.HOME)
    val decodedNav = SignalingProtocol.decode(SignalingProtocol.encode(nav)) as WsProtocolMessage.RemoteNavAction
    assertEquals(SystemNavKey.HOME, decodedNav.action)

    val qualityUpdate = WsProtocolMessage.StreamQualityUpdate(
      StreamQualityConfig(resolutionScalePercent = 50, fps = 24, qualityPercent = 55)
    )
    val decodedQuality = SignalingProtocol.decode(SignalingProtocol.encode(qualityUpdate)) as WsProtocolMessage.StreamQualityUpdate
    assertEquals(50, decodedQuality.config.resolutionScalePercent)
    assertEquals(24, decodedQuality.config.fps)
    assertEquals(55, decodedQuality.config.qualityPercent)
    assertTrue(decodedQuality.config.maxBitrateBps < StreamQualityConfig(100, 60, 100).maxBitrateBps)
  }

  @Test
  fun `ephemeral strokes hold fade smoothly and prune while permanent strokes remain`() {
    val engine = AnnotationSyncEngine()
    val t0 = 10_000L

    engine.startStroke(
      id = "perm_1",
      author = StrokeAuthor.TABLET,
      tool = DrawingTool.PEN,
      colorHex = "#FF3B5C",
      normalizedWidth = 0.006f,
      startPoint = NormalizedPoint(0.1f, 0.1f),
      ephemeral = false,
    )
    engine.finishStroke("perm_1", completedAtMillis = t0)

    engine.startStroke(
      id = "eph_1",
      author = StrokeAuthor.BROWSER,
      tool = DrawingTool.PEN,
      colorHex = "#00E5FF",
      normalizedWidth = 0.006f,
      startPoint = NormalizedPoint(0.5f, 0.5f),
      ephemeral = true,
    )
    engine.finishStroke("eph_1", completedAtMillis = t0)

    val ephStroke = engine.strokes.value.first { it.id == "eph_1" }
    // During hold period (1500ms) opacity is 1.0
    assertEquals(1.0f, AnnotationSyncEngine.computeEphemeralOpacity(ephStroke, t0 + 1500L), 0.01f)
    // Mid-fade (2200ms + 500ms = 2700ms) opacity is ~0.5
    assertEquals(0.5f, AnnotationSyncEngine.computeEphemeralOpacity(ephStroke, t0 + 2700L), 0.02f)
    // Expired (3300ms) opacity is 0.0 and stroke is pruned
    assertEquals(0.0f, AnnotationSyncEngine.computeEphemeralOpacity(ephStroke, t0 + 3300L), 0.001f)

    val pruned = engine.pruneExpiredEphemeralStrokes(t0 + 3300L)
    assertEquals(listOf("eph_1"), pruned)
    assertEquals(1, engine.strokes.value.size)
    assertEquals("perm_1", engine.strokes.value.first().id)
  }

  @Test
  fun `system overlay attaches when broadcast is live and app enters background`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    ShadowSettings.setCanDrawOverlays(true)

    val overlayManager = SystemOverlayManager(context)
    try {
      overlayManager.startObserving()
      BroadcastSessionHub.setStatus(BroadcastStatus.LIVE)
      BroadcastSessionHub.setAppInForeground(true)
      shadowOf(android.os.Looper.getMainLooper()).idle()
      assertFalse(overlayManager.isOverlayAttached)

      // Simulate user switching to another app on the tablet
      BroadcastSessionHub.setAppInForeground(false)
      shadowOf(android.os.Looper.getMainLooper()).idle()
      // Both full-screen ink window and floating control bubble window attach
      assertTrue(overlayManager.isOverlayAttached)

      // Toggle interactive draw mode over other apps
      BroadcastSessionHub.setOverlayInteractiveDraw(true)
      shadowOf(android.os.Looper.getMainLooper()).idle()
      assertTrue(BroadcastSessionHub.brushSettings.value.isOverlayInteractiveDraw)

      // Simulate user returning to EkranCast studio screen:
      // interactive overlay detaches, while 1x1 keep-screen-on window remains attached during LIVE
      BroadcastSessionHub.setAppInForeground(true)
      shadowOf(android.os.Looper.getMainLooper()).idle()
      assertFalse(overlayManager.isOverlayAttached)
      assertTrue(overlayManager.isKeepScreenOnWindowAttached)

      // Stopping broadcast removes all overlay windows including keep-screen-on window
      BroadcastSessionHub.setStatus(BroadcastStatus.READY)
      shadowOf(android.os.Looper.getMainLooper()).idle()
      assertFalse(overlayManager.isKeepScreenOnWindowAttached)
    } finally {
      overlayManager.release()
    }
  }

  @Test
  fun `embedded LAN server serves WebRTC HTML viewer with ephemeral toggle`() {
    val engine = AnnotationSyncEngine()
    val noOpBridge = object : WebRtcSignalingBridge {
      override fun onClientReady(clientId: String, sendToClient: (WsProtocolMessage) -> Unit) = Unit
      override fun onClientAnswer(clientId: String, sdp: String) = Unit
      override fun onClientIceCandidate(
        clientId: String,
        sdpMid: String?,
        sdpMLineIndex: Int,
        candidate: String,
      ) = Unit
      override fun onClientDisconnected(clientId: String) = Unit
    }

    val server = LanSignalingServer(engine, noOpBridge)
    try {
      val port = server.start(preferredPort = 18082)
      val htmlConn = URL("http://127.0.0.1:$port/").openConnection() as HttpURLConnection
      assertEquals(200, htmlConn.responseCode)
      val html = htmlConn.inputStream.bufferedReader().readText()
      assertTrue(html.contains("btnEphemeral"))
      assertTrue(html.contains("btnTouch"))
      assertTrue(html.contains("remote_swipe"))
      assertTrue(html.contains("inkCanvas"))
    } finally {
      server.release()
    }
  }

  @Test
  fun `studio home screen shows broadcast card, quality presets and permission prompts without drawing stage`() {
    composeTestRule.setContent {
      EkranCastTheme {
        BroadcastStudioRoute()
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("broadcast_control_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("home_hero_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("toggle_broadcast_button").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("connect_board_button").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("main_audio_toggle_button").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("grant_overlay_button").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("grant_accessibility_button").performScrollTo().assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("cloud_bridge_status_text").assertCountEquals(1)

    // Cizim sahnesi ve kalem cubugu ana ekranda yok
    composeTestRule.onAllNodesWithTag("tool_ephemeral_button").assertCountEquals(0)
    composeTestRule.onAllNodesWithTag("stage_canvas").assertCountEquals(0)

    // Tek satir kalite secimi
    composeTestRule.onNodeWithTag("home_preset_balanced").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertEquals(75, BroadcastSessionHub.streamQuality.value.resolutionScalePercent)
    composeTestRule.onNodeWithTag("home_preset_fast").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertEquals(50, BroadcastSessionHub.streamQuality.value.resolutionScalePercent)
    assertEquals(50, BroadcastSessionHub.streamQuality.value.qualityPercent)

    // "Ayrıntılı" ayarlari acar; ayrintili on ayarlar orada
    composeTestRule.onNodeWithTag("home_quality_more").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("preset_ultra_fast_button").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("close_settings_button").performClick()
    composeTestRule.waitForIdle()
  }

  @Test
  fun boardDirectory_namesSummaryAndDedup() {
    val dir = com.example.data.BoardDirectory
    dir.resetForTest()
    assertEquals(null, dir.summary(emptyList()))
    assertEquals("9B tahtası bağlı", dir.summary(listOf("9B")))
    assertEquals("9B ve 11C tahtaları bağlı", dir.summary(listOf("9B", "11C")))
    assertEquals("9B, 11C ve 12E tahtaları bağlı", dir.summary(listOf("9B", "11C", "12E")))
    assertEquals("9B tahtası ve 1 tahta daha bağlı", dir.summary(listOf("9B", null)))
    assertEquals("2 tahta bağlı", dir.summary(listOf(null, null)))
    assertEquals("9B, 10A, 11C tahtaları ve 1 tahta daha bağlı", dir.summary(listOf("9B", "10A", "11C", "12E")))

    assertEquals("9 B", dir.sanitizeName("  9  B\n "))
    assertEquals(null, dir.sanitizeName("   "))
    assertEquals(dir.MAX_NAME_LENGTH, dir.sanitizeName("x".repeat(40))!!.length)

    val id = "0123456789abcdef0123456789abcdef"
    // Gecersiz kimlik etiket olarak alinmaz
    dir.noteClient("c0", "NOT-AN-ID", null, com.example.data.BoardRoute.WIFI, "192.168.1.5", "Chrome")
    dir.onRegistered("c0")
    assertEquals(null, dir.connected.value.single().boardId)
    dir.onUnregistered("c0")

    // Tahtanin bildirdigi ad, onaydan once de bilinir; kayitta tablete alinir
    dir.noteClient("c1", id, "9B", com.example.data.BoardRoute.WIFI, "192.168.1.5", "Chrome")
    assertEquals("9B", dir.pendingName("c1"))
    dir.onRegistered("c1")
    assertEquals("9B", dir.nameFor(id))

    // Tablette verilen ad onceliklidir
    dir.rename(id, " 10a ")
    assertEquals("10a", dir.nameFor(id))
    assertEquals("10a", dir.displayName(dir.connected.value.single()))

    // Ayni tahtanin ikinci baglantisi (USB<->Wi-Fi) tek tahta sayilir
    dir.noteClient("c2", id, "9B", com.example.data.BoardRoute.USB, null, "Chrome")
    dir.onRegistered("c2")
    assertEquals(2, dir.connected.value.size)
    assertEquals(1, dir.distinctBoards(dir.connected.value).size)

    dir.onUnregistered("c1")
    dir.onUnregistered("c2")
    assertTrue(dir.connected.value.isEmpty())
    assertEquals("10a", dir.nameFor(id))

    // Kayit bicimi geri okunur
    val parsed = dir.parseRecords(dir.encodeRecords(dir.known.value.values))
    assertEquals("10a", parsed[id]?.name)

    dir.forget(id)
    assertEquals(null, dir.nameFor(id))
    dir.resetForTest()
  }

  @Test
  fun boardTablets_listForgetQueueAndKimlik() {
    // Site ile ayni kimlik turetimi (baglan.test.ts test vektoru)
    val zero = "00".repeat(32)
    assertEquals("72f5f1616572461b06ed97184b8db5c4", com.example.data.CloudBridgeClient.deriveKimlik(zero))
    assertEquals("17c2ddae9a40a0367de545e359313861", com.example.data.CloudBridgeClient.deriveLanAccessKey(zero))

    val dir = com.example.data.BoardDirectory
    val q = com.example.data.ForgetQueue
    dir.resetForTest()
    q.resetForTest()
    val id = "00112233445566778899aabbccddeeff"
    dir.noteClient("s1", id, "12E", com.example.data.BoardRoute.SITE, null, null)
    dir.onRegistered("s1")
    dir.rename(id, "12E")

    val liste = org.json.JSONArray()
      .put(org.json.JSONObject().put("k", "aaaaaaaaaaaa").put("a", "Öğretmen Tableti"))
      .put(org.json.JSONObject().put("k", "bbbbbbbbbbbb").put("a", "Öğrenci"))
      .put(org.json.JSONObject().put("k", "NOT-HEX").put("a", "x"))
      .put(org.json.JSONObject().put("k", "aaaaaaaaaaaa").put("a", "kopya"))
    dir.setBoardTablets("s1", liste)
    val rec = dir.known.value[id]!!
    assertEquals(listOf("aaaaaaaaaaaa", "bbbbbbbbbbbb"), rec.tablets.map { it.shortId })
    assertEquals("12E", rec.name)
    // Ad degisince liste kaybolmaz
    dir.rename(id, "12F")
    assertEquals(2, dir.known.value[id]!!.tablets.size)

    // Kayit bicimi listeyi de tasir
    val parsed = dir.parseRecords(dir.encodeRecords(dir.known.value.values))
    assertEquals("Öğrenci", parsed[id]!!.tablets[1].name)

    // Silme istegi: tahta listesinde kayit oldukca bekler, liste dogrulayinca kalkar
    assertTrue(q.add(id, "bbbbbbbbbbbb"))
    assertTrue(q.add(id, "bbbbbbbbbbbb")) // ayni istek tekrar eklenmez
    assertEquals(1, q.items.value.size)
    assertEquals(false, q.add("kotu", "bbbbbbbbbbbb"))
    dir.setBoardTablets("s1", liste)
    assertTrue(q.isPending(id, "bbbbbbbbbbbb"))
    dir.setBoardTablets("s1", org.json.JSONArray().put(org.json.JSONObject().put("k", "aaaaaaaaaaaa").put("a", "Öğretmen Tableti")))
    assertEquals(false, q.isPending(id, "bbbbbbbbbbbb"))
    assertEquals(1, dir.known.value[id]!!.tablets.size)

    // 25 tahtalik istek hic atlanmadan 20'lik govdelere bolunur, en yeni once
    val many = (0 until 25).map { i ->
      com.example.data.ForgetRequest("%032x".format(i + 1), "dddddddddddd", null, 1_000L + i)
    } + com.example.data.ForgetRequest(id, "eeeeeeeeeeee", zero, 5_000L)
    val bodies = com.example.data.CloudBridgeClient.buildForgetBodies(many, "11".repeat(32))
    assertEquals(3, bodies.size)
    val first = org.json.JSONObject(bodies[0])
    assertEquals(zero, first.getString("gizli"))
    val b1 = org.json.JSONObject(bodies[1])
    assertEquals("%032x".format(25), b1.getJSONArray("istekler").getJSONObject(0).getString("tahta"))
    assertEquals(20, b1.getJSONArray("istekler").length())
    assertEquals(5, org.json.JSONObject(bodies[2]).getJSONArray("istekler").length())

    // Suresi gecen istek atilir; kayit bicimi geri okunur
    q.add(id, "cccccccccccc", gizli = zero, nowMs = 1_000L)
    assertEquals(zero, q.parse(q.encode(q.items.value)).single().gizli)
    assertTrue(q.active(nowMs = 1_000L + q.MAX_AGE_MS + 1).isEmpty())

    dir.onUnregistered("s1")
    dir.resetForTest()
    q.resetForTest()
  }

  @Test
  fun boardsChip_showsClassNamesAndOpensSheet() {
    val dir = com.example.data.BoardDirectory
    dir.resetForTest()
    val id = "fedcba9876543210fedcba9876543210"
    dir.noteClient("w1", id, null, com.example.data.BoardRoute.WIFI, "192.168.1.9", "Chrome · Windows")
    dir.onRegistered("w1")
    dir.rename(id, "9B")
    try {
      composeTestRule.setContent {
        EkranCastTheme {
          BroadcastStudioRoute()
        }
      }
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("9B tahtası bağlı").assertIsDisplayed()
      composeTestRule.onNodeWithTag("boards_chip").performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("boards_sheet").assertIsDisplayed()
      composeTestRule.onNodeWithTag("board_name_field_connected_0").assertIsDisplayed()
      composeTestRule.onNodeWithTag("boards_close_button").performClick()
    } finally {
      dir.onUnregistered("w1")
      dir.resetForTest()
    }
  }

  @Test
  fun liveSinceAndDurationFormatting() {
    val r = BroadcastStatus.READY
    val l = BroadcastStatus.LIVE
    val p = BroadcastStatus.PAUSED
    assertEquals(1000L, BroadcastSessionHub.liveSinceFor(r, l, null, 1000L))
    assertEquals(1000L, BroadcastSessionHub.liveSinceFor(l, l, 1000L, 5000L))
    assertEquals(1000L, BroadcastSessionHub.liveSinceFor(l, p, 1000L, 5000L))
    assertEquals(1000L, BroadcastSessionHub.liveSinceFor(p, l, 1000L, 9000L))
    assertEquals(null, BroadcastSessionHub.liveSinceFor(l, r, 1000L, 9000L))
    assertEquals(9000L, BroadcastSessionHub.liveSinceFor(BroadcastStatus.STARTING, l, 1000L, 9000L))
    assertEquals("00:00", com.example.ui.components.formatLiveDuration((0).toLong()))
    assertEquals("12:41", com.example.ui.components.formatLiveDuration((12 * 60 + 41).toLong()))
    assertEquals("1:02:03", com.example.ui.components.formatLiveDuration((3723).toLong()))
  }

  @Test
  fun boardPenProtocol_batchedPointsStrokeSetAndLayers() {
    val engine = com.example.data.AnnotationSyncEngine()

    // Tahtadan gelen cizgi: baslangic + toplu noktalar + bitis
    val start = com.example.model.SignalingProtocol.decode(
      """{"type":"stroke_start","id":"b_1","author":"BROWSER","tool":"PEN","colorHex":"#E11D48","normalizedWidth":0.005,"x":0.1,"y":0.1,"p":1}"""
    )!!
    engine.applyIncomingClientMessage("c1", start)
    val batch = com.example.model.SignalingProtocol.decode(
      """{"type":"stroke_points","id":"b_1","pts":[0.2,0.2,1,0.3,0.25,0.9,0.4,0.3,1.1]}"""
    )!!
    org.junit.Assert.assertTrue(batch is com.example.model.WsProtocolMessage.StrokePoints)
    engine.applyIncomingClientMessage("c1", batch)
    engine.applyIncomingClientMessage("c1", com.example.model.WsProtocolMessage.StrokeEnd("b_1"))
    val b1 = engine.strokes.value.single()
    org.junit.Assert.assertEquals(4, b1.points.size)
    org.junit.Assert.assertEquals("", b1.layer)
    org.junit.Assert.assertTrue(b1.completedAtMillis != null)

    // Sekil: butun olarak gelir, duz kirik cizgidir
    val shape = com.example.model.SignalingProtocol.decode(
      """{"type":"stroke_set","id":"b_2","author":"BROWSER","tool":"PEN","colorHex":"#1D4ED8","normalizedWidth":0.005,"kind":"poly","pts":[0.1,0.1,1,0.5,0.1,1,0.5,0.5,1]}"""
    )!!
    engine.applyIncomingClientMessage("c1", shape)
    org.junit.Assert.assertEquals("poly", engine.strokes.value.first { it.id == "b_2" }.kind)

    // Ayni kimlikle yeniden gelirse yerine konur, sayi artmaz
    engine.applyIncomingClientMessage("c1", shape)
    org.junit.Assert.assertEquals(2, engine.strokes.value.size)

    // Beyaz tahta sayfasi cizgisi: tablet silgisi ve tabletin "temizle"si ona dokunmaz
    val page = com.example.model.SignalingProtocol.decode(
      """{"type":"stroke_set","id":"b_3","author":"BROWSER","tool":"PEN","colorHex":"#111827","normalizedWidth":0.005,"layer":"p1","pts":[0.5,0.5,1,0.6,0.6,1]}"""
    )!!
    engine.applyIncomingClientMessage("c1", page)
    org.junit.Assert.assertEquals("p1", engine.strokes.value.first { it.id == "b_3" }.layer)
    engine.eraseAt(com.example.model.NormalizedPoint(0.55f, 0.55f))
    org.junit.Assert.assertTrue(engine.strokes.value.any { it.id == "b_3" })

    // Tablet silgisi ekran ustu katmandaki tahta cizgisini silebilir (artik tablette de gorunuyor)
    engine.eraseAt(com.example.model.NormalizedPoint(0.3f, 0.25f))
    org.junit.Assert.assertTrue(engine.strokes.value.none { it.id == "b_1" })

    engine.clearAll()
    org.junit.Assert.assertEquals(listOf("b_3"), engine.strokes.value.map { it.id })
    engine.applyIncomingClientMessage("c1", com.example.model.WsProtocolMessage.LayerClear("p1"))
    org.junit.Assert.assertTrue(engine.strokes.value.isEmpty())

    // Anlik goruntu katman, tur ve "bitti" bilgisini tasir
    engine.applyIncomingClientMessage("c1", page)
    val encoded = com.example.model.SignalingProtocol.encode(com.example.model.WsProtocolMessage.CanvasSnapshot(engine.strokes.value))
    org.junit.Assert.assertTrue(encoded.contains("\"layer\":\"p1\""))
    org.junit.Assert.assertTrue(encoded.contains("\"done\":true"))
  }

  @Test
  fun lanServerOutbox_keepsMessageOrderAndCapsQueuedAudio() {
    val server = LanSignalingServer(AnnotationSyncEngine())
    val received = java.util.Collections.synchronizedList(mutableListOf<String>())
    val gate = java.util.concurrent.CountDownLatch(1)
    val session = object : com.example.server.ViewerSession {
      override val clientId: String = "sira-testi"
      override suspend fun sendText(raw: String) {
        // Gonderim yavas olsun ki sirasiz gonderim varsa ortaya ciksin.
        kotlinx.coroutines.yield()
        received.add(raw)
        if (raw.contains("\"ts\":499")) gate.countDown()
      }
    }
    try {
      server.registerViewer(session)
      repeat(500) { i -> server.sendToSession("sira-testi", WsProtocolMessage.Pong(timestampMs = i.toLong())) }
      assertTrue(gate.await(10, java.util.concurrent.TimeUnit.SECONDS))
      val order = received.toList()
        .map { org.json.JSONObject(it) }
        .filter { it.optString("type") == "pong" }
        .map { it.getLong("ts") }
      assertEquals((0L until 500L).toList(), order)

      // Ses: bekleyen parca sinirini asanlar atilir, kuyruk sismez.
      val blocked = java.util.concurrent.CountDownLatch(1)
      val audioSent = java.util.concurrent.atomic.AtomicInteger(0)
      val slow = object : com.example.server.ViewerSession {
        override val clientId: String = "ses-testi"
        override suspend fun sendText(raw: String) {
          if (raw.contains("audio_frame")) {
            audioSent.incrementAndGet()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
              blocked.await(2, java.util.concurrent.TimeUnit.SECONDS)
            }
          }
        }
      }
      server.registerViewer(slow)
      Thread.sleep(200)
      repeat(50) { server.broadcastAudioFrame(WsProtocolMessage.AudioPcmFrame(24000, "AAAA")) }
      blocked.countDown()
      Thread.sleep(500)
      assertTrue("gonderilen ses parcasi: ${audioSent.get()}", audioSent.get() in 1..4)
    } finally {
      server.release()
    }
  }

  @Test
  fun lanAccessKey_matchesSiteDerivation() {
    // caqlayan-web server/baglan/baglanManager.ts turet(): sha256("ekrancast-anahtar:" + gizli) ilk 32 karakter
    val gizli = "0123456789abcdef".repeat(4)
    assertEquals(
      "e2020083f616dd50c04ce5715acd1e21",
      com.example.data.CloudBridgeClient.deriveLanAccessKey(gizli),
    )
    assertEquals("Chrome · Windows", LanSignalingServer.describeBrowser(
      "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/147.0 Safari/537.36"
    ))
    assertEquals("EkranCast Tahta · Windows", LanSignalingServer.describeBrowser("EkranCastTahta/1.0.44 (Windows NT 10.0)"))
    assertEquals("EkranCast Tahta · Linux", LanSignalingServer.describeBrowser("EkranCastTahta/1.0.44 (Linux)"))
  }

  @Test
  fun lanServer_requiresKeyOrTabletApprovalBeforeViewing() {
    val key = "e2020083f616dd50c04ce5715acd1e21"
    val server = LanSignalingServer(AnnotationSyncEngine(), accessKeyProvider = { key })
    val client = okhttp3.OkHttpClient()
    fun open(query: String): Pair<okhttp3.WebSocket, java.util.concurrent.LinkedBlockingQueue<String>> {
      val inbox = java.util.concurrent.LinkedBlockingQueue<String>()
      val ws = client.newWebSocket(
        okhttp3.Request.Builder().url("ws://127.0.0.1:${server.boundPort}/ws$query").build(),
        object : okhttp3.WebSocketListener() {
          override fun onMessage(webSocket: okhttp3.WebSocket, text: String) {
            inbox.add(text)
          }
          override fun onClosing(webSocket: okhttp3.WebSocket, code: Int, reason: String) {
            inbox.add("CLOSED")
          }
          override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) {
            inbox.add("CLOSED")
          }
        },
      )
      return ws to inbox
    }
    fun next(inbox: java.util.concurrent.LinkedBlockingQueue<String>): String =
      inbox.poll(5, java.util.concurrent.TimeUnit.SECONDS) ?: "TIMEOUT"
    fun type(raw: String): String = runCatching { org.json.JSONObject(raw).optString("type") }.getOrDefault(raw)

    try {
      server.start(preferredPort = 18093)

      // 1) Tablete bagli tahta yokken dogru anahtarla onaysiz girilir: koltuk jetonu ("onay" yok), sonra yayin durumu.
      val (wsKey, inKey) = open("?a=$key")
      val first = org.json.JSONObject(next(inKey))
      assertEquals("auth_ok", first.getString("type"))
      assertFalse(first.has("onay"))
      val keyToken = first.getString("j")
      assertEquals("broadcast_status", type(next(inKey)))
      assertTrue(BroadcastSessionHub.pendingViewerRequests.value.isEmpty())

      // 1b) Bu tahta bagliyken ayni anahtarla gelen ikinci tarayici tablette onaya duser (habersiz baglanamaz).
      val (_, inSecond) = open("?a=$key")
      assertEquals("auth_pending", type(next(inSecond)))
      assertTrue(BroadcastSessionHub.pendingViewerRequests.value.single().browser.contains("şu an 1 tahta bağlı"))
      server.resolvePendingViewer(BroadcastSessionHub.pendingViewerRequests.value.single().id, approved = false)
      assertEquals("auth_denied", type(next(inSecond)))
      assertEquals("CLOSED", next(inSecond))

      // 1c) Ayni tahtanin jetonuyla (sayfa yenileme / kablo gecisi) bagliyken bile onaysiz girer.
      val (wsSame, inSame) = open("?a=$key&j=$keyToken")
      assertEquals("auth_ok", type(next(inSame)))
      assertEquals("broadcast_status", type(next(inSame)))
      wsSame.close(1000, null)
      wsKey.close(1000, null)
      val end = System.currentTimeMillis() + 5000
      while (BroadcastSessionHub.broadcastState.value.connectedViewers > 0 && System.currentTimeMillis() < end) Thread.sleep(20)

      // 2) Yanlis anahtar: onay bekler; reddedilince auth_denied ve baglanti kapanir.
      val (_, inWrong) = open("?a=00000000000000000000000000000000")
      assertEquals("auth_pending", type(next(inWrong)))
      val pending = BroadcastSessionHub.pendingViewerRequests.value.single()
      assertEquals("127.0.0.1", pending.address)
      server.resolvePendingViewer(pending.id, approved = false)
      assertEquals("auth_denied", type(next(inWrong)))
      assertEquals("CLOSED", next(inWrong))

      // 3) Anahtarsiz: onaylaninca jeton gelir, ardindan normal iletiler akar.
      val (wsNone, inNone) = open("")
      assertEquals("auth_pending", type(next(inNone)))
      server.resolvePendingViewer(BroadcastSessionHub.pendingViewerRequests.value.single().id, approved = true)
      val ok = org.json.JSONObject(next(inNone))
      assertEquals("auth_ok", ok.getString("type"))
      assertTrue(ok.getBoolean("onay"))
      val token = ok.getString("j")
      assertEquals("broadcast_status", type(next(inNone)))
      wsNone.close(1000, null)

      // 4) Jetonla yeniden baglanan sekme tekrar onay beklemez.
      val (wsToken, inToken) = open("?j=$token")
      assertEquals("auth_ok", type(next(inToken)))
      assertEquals("broadcast_status", type(next(inToken)))
      wsToken.close(1000, null)
      assertTrue(BroadcastSessionHub.pendingViewerRequests.value.isEmpty())
    } finally {
      server.release()
      client.dispatcher.executorService.shutdown()
    }
  }

  @Test
  fun lanServer_directDataChannelCarriesMessagesInOrderAndFallsBackToBridge() {
    val server = LanSignalingServer(AnnotationSyncEngine(), accessKeyProvider = { null })
    val viaBridge = java.util.Collections.synchronizedList(mutableListOf<String>())
    val viaDirect = java.util.Collections.synchronizedList(mutableListOf<String>())
    val id = LanSignalingServer.REMOTE_CLIENT_PREFIX + "kanal-testi"
    val session = object : com.example.server.ViewerSession {
      override val clientId: String = id
      override suspend fun sendText(raw: String) {
        viaBridge.add(raw)
      }
    }
    fun type(raw: String) = org.json.JSONObject(raw).optString("type")
    fun waitUntil(cond: () -> Boolean) {
      val end = System.currentTimeMillis() + 5000
      while (!cond() && System.currentTimeMillis() < end) Thread.sleep(20)
      assertTrue(cond())
    }
    val directWorks = java.util.concurrent.atomic.AtomicBoolean(true)
    try {
      server.registerViewer(session)
      waitUntil { viaBridge.any { type(it) == "ink_mirror" } }

      // Kanal acildi: once koprüden gecis isareti, sonra iletiler sirayla kanaldan.
      server.setDirectTransport(id) { text -> if (directWorks.get()) viaDirect.add(text) else false }
      repeat(20) { i -> server.sendToSession(id, WsProtocolMessage.Pong(timestampMs = i.toLong())) }
      waitUntil { viaDirect.size == 20 }
      assertEquals("dc_switch", type(viaBridge.last()))
      assertEquals((0L until 20L).toList(), viaDirect.map { org.json.JSONObject(it).getLong("ts") })

      // WebRTC kurulum iletileri hep koprüden.
      server.sendToSession(id, WsProtocolMessage.WebRtcOffer(sdp = "v=0"))
      waitUntil { viaBridge.any { type(it) == "webrtc_offer" } }
      assertEquals(20, viaDirect.size)

      // Kanal gonderemezse ileti kaybolmaz, koprüden gider.
      directWorks.set(false)
      server.sendToSession(id, WsProtocolMessage.Pong(timestampMs = 100))
      waitUntil { viaBridge.any { it.contains("\"ts\":100") } }

      // Kanaldan gelen ileti, tahtanin gecis isareti koprüden gelene kadar bekletilir.
      server.setDirectTransport(id, null)
      val before = viaBridge.count { type(it) == "pong" }
      server.handleDirectFrame(id, """{"type":"ping","ts":555}""")
      Thread.sleep(300)
      assertEquals(before, viaBridge.count { type(it) == "pong" })
      server.handleRawClientFrame(id, """{"type":"dc_switch"}""")
      waitUntil { viaBridge.any { it.contains("\"ts\":555") } }

      // Isaret hic gelmezse 1 sn sonra yine islenir.
      server.setDirectTransport(id, null)
      server.handleDirectFrame(id, """{"type":"ping","ts":777}""")
      waitUntil { viaBridge.any { it.contains("\"ts\":777") } }
    } finally {
      server.release()
    }
  }

  @Test
  fun cloudBridge_opensOnlyWhenRequestedAndClosesWhenIdle() {
    val keep = com.example.data.CloudBridgeClient.Companion::shouldKeepBridge
    val t = 1_000_000L
    // Istek yok, izleyici yok, hic kullanilmadi: kopru acilmaz.
    assertFalse(keep(t, 0L, 0, 0L))
    // Tahta "Site uzerinden ac" dedi: istek suresince acik.
    assertTrue(keep(t, t + 90_000L, 0, t))
    // Kopruden bagli tahta varken acik.
    assertTrue(keep(t, 0L, 1, t))
    // Tahta ayrildi: 60 sn daha acik, sonra kapanir.
    assertTrue(keep(t + 59_000L, 0L, 0, t))
    assertFalse(keep(t + 60_000L, 0L, 0, t))

    val server = LanSignalingServer(AnnotationSyncEngine(), accessKeyProvider = { null })
    try {
      assertEquals(0, server.remoteViewerCount())
      server.registerViewer(object : com.example.server.ViewerSession {
        override val clientId: String = "yerel-tahta"
        override suspend fun sendText(raw: String) = Unit
      })
      server.registerViewer(object : com.example.server.ViewerSession {
        override val clientId: String = LanSignalingServer.REMOTE_CLIENT_PREFIX + "abc"
        override suspend fun sendText(raw: String) = Unit
      })
      assertEquals(1, server.remoteViewerCount())
      server.unregisterViewer(LanSignalingServer.REMOTE_CLIENT_PREFIX + "abc")
      assertEquals(0, server.remoteViewerCount())
    } finally {
      server.release()
    }
  }

  @Test
  fun floatingClear_requestsBoardClearOrClearsTabletAndResetsOnNewBroadcast() {
    // Protokol
    assertEquals("""{"type":"board_clear"}""", SignalingProtocol.encode(WsProtocolMessage.BoardClearRequest))
    assertEquals(WsProtocolMessage.BoardClearRequest, SignalingProtocol.decode("""{"type":"board_clear"}"""))

    // Bagli tahta yokken: tabletteki ekran ustu cizgiler silinir, tahta sayfalari kalir.
    val engine = BroadcastSessionHub.syncEngine
    engine.clearAll()
    val p = listOf(NormalizedPoint(0.1f, 0.1f), NormalizedPoint(0.2f, 0.2f))
    engine.setStroke(com.example.model.AnnotationStroke(id = "ekran-1", author = StrokeAuthor.TABLET, tool = DrawingTool.PEN, colorHex = "#DC2626", normalizedWidth = 0.004f, points = p))
    engine.setStroke(com.example.model.AnnotationStroke(id = "sayfa-1", author = StrokeAuthor.BROWSER, tool = DrawingTool.PEN, colorHex = "#DC2626", normalizedWidth = 0.004f, points = p, layer = "p1"))
    BroadcastSessionHub.updateConnectedViewers(0)
    BroadcastSessionHub.requestBoardClear()
    assertEquals(listOf("sayfa-1"), engine.strokes.value.map { it.id })

    // Gizli durumu yeni yayinda sifirlanir.
    BroadcastSessionHub.setFloatingClearHidden(true)
    assertTrue(BroadcastSessionHub.isFloatingClearHidden.value)
    BroadcastSessionHub.setStatus(BroadcastStatus.READY)
    assertFalse(BroadcastSessionHub.isFloatingClearHidden.value)
    engine.clearAll()
  }

  @Test
  fun floatingClear_sendsBoardClearToConnectedBoards() {
    val server = LanSignalingServer(AnnotationSyncEngine(), accessKeyProvider = { null })
    val received = java.util.Collections.synchronizedList(mutableListOf<String>())
    try {
      server.registerViewer(object : com.example.server.ViewerSession {
        override val clientId: String = "tahta-1"
        override suspend fun sendText(raw: String) { received.add(raw) }
      })
      server.broadcastMessage(WsProtocolMessage.BoardClearRequest)
      val end = System.currentTimeMillis() + 5000
      while (received.toList().none { it.contains("board_clear") } && System.currentTimeMillis() < end) Thread.sleep(20)
      assertTrue(received.toList().any { it.contains("\"board_clear\"") })
    } finally {
      server.release()
    }
  }

  @Test
  fun usbVideo_packetCodecBitrateAndQueue() {
    // Paket: [bayrak][zaman 8 bayt buyuk uclu][veri]
    val pkt = com.example.service.buildUsbVideoPacket(byteArrayOf(7, 8), key = true, ptsUs = 0x0102030405060708L)
    assertEquals(11, pkt.size)
    assertEquals(1, pkt[0].toInt())
    assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8), (1..8).map { pkt[it].toInt() })
    assertEquals(listOf(7, 8), listOf(pkt[9].toInt(), pkt[10].toInt()))
    assertEquals(0, com.example.service.buildUsbVideoPacket(byteArrayOf(1), key = false, ptsUs = 5L)[0].toInt())

    // SPS'ten codec dizgesi (High 4.0) ve SPS yoksa varsayilan.
    val sps = byteArrayOf(0, 0, 0, 1, 0x67, 0x64, 0x00, 0x28, 0x11, 0, 0, 0, 1, 0x68, 0x22)
    assertEquals("avc1.640028", com.example.service.avcCodecStringFromAnnexB(sps))
    assertEquals("avc1.42C028", com.example.service.avcCodecStringFromAnnexB(byteArrayOf(1, 2, 3)))

    // Kodlama gecikmesi ozeti: orta deger ve en cok; yalniz ilk count deger sayilir.
    assertEquals(null, com.example.service.medianAndMaxMs(IntArray(4), 0))
    assertEquals(7 to 900, com.example.service.medianAndMaxMs(intArrayOf(5, 900, 7, 99999), 3))
    assertEquals(5 to 8, com.example.service.medianAndMaxMs(intArrayOf(4, 8, 2, 6), 4))

    // Bit hizi sinirlar icinde; kalite artinca artar.
    val low = com.example.service.usbBitrateBps(com.example.model.StreamQualityConfig(35, 10, 25))
    val high = com.example.service.usbBitrateBps(com.example.model.StreamQualityConfig(100, 60, 100))
    assertEquals(2_000_000, low)
    assertEquals(24_000_000, high)
    // Wi-Fi'den (hizli goruntuleyici) ayni kanal: tavan uygulanir, dusuk ayar degismez.
    assertEquals(com.example.service.WIFI_MAX_BITRATE_BPS, com.example.service.usbBitrateBps(
      com.example.model.StreamQualityConfig(100, 60, 100), wifi = true))
    assertEquals(2_000_000, com.example.service.usbBitrateBps(com.example.model.StreamQualityConfig(35, 10, 25), wifi = true))
    assertFalse(com.example.server.UsbWebSocketClient(kotlinx.coroutines.channels.Channel(1)).wifi)
    assertTrue(com.example.server.UsbWebSocketClient(kotlinx.coroutines.channels.Channel(1), wifi = true).wifi)

    // Kuyruk: anahtar kare gelmeden ara kare gonderilmez; dolunca kare atilir ve yeniden anahtar beklenir.
    val ch = kotlinx.coroutines.channels.Channel<io.ktor.websocket.Frame>(capacity = 2)
    val client = com.example.server.UsbWebSocketClient(ch)
    assertTrue(client.offerPacket(byteArrayOf(1), key = false))
    assertTrue(ch.tryReceive().isFailure)
    assertTrue(client.offerPacket(byteArrayOf(2), key = true))
    assertTrue(client.offerPacket(byteArrayOf(3), key = false))
    assertFalse(client.offerPacket(byteArrayOf(4), key = false))
    assertTrue(client.offerPacket(byteArrayOf(5), key = false)) // atlandi (anahtar bekleniyor), istek tekrar edilmez
    // Kuyruk doluyken gelen anahtar kare atilmaz: eski kareler bosaltilir, anahtar kare kuyruga girer.
    assertTrue(client.offerPacket(byteArrayOf(6), key = true))
    val queued = ch.tryReceive().getOrNull() as io.ktor.websocket.Frame.Binary
    assertEquals(6, queued.data[0].toInt())
    assertTrue(ch.tryReceive().isFailure)
    assertEquals(3, client.droppedDeltas) // 4 (kuyruk dolu) + bosaltilan 2 ve 3
    assertTrue(client.offerPacket(byteArrayOf(7), key = false)) // anahtardan sonra ara kare yine akar
    client.offerConfig("{}")
    assertEquals("{}", client.takeConfig())
    assertEquals(null, client.takeConfig())

    assertTrue(LanSignalingServer.isLoopbackAddress("127.0.0.1"))
    assertFalse(LanSignalingServer.isLoopbackAddress("192.168.1.20"))
  }

  @Test
  fun admission_firstBoardDirectOthersNeedTabletApproval() {
    val key = "e2020083f616dd50c04ce5715acd1e21"
    val server = LanSignalingServer(AnnotationSyncEngine(), accessKeyProvider = { key })
    try {
      val t = 10_000_000L
      // Hic tahta yok: anahtarla ilk baglanan dogrudan.
      assertEquals(LanSignalingServer.Admission.DIRECT_FIRST, server.admissionDecision(keyValid = true, token = null, otherViewers = 0, nowMs = t))
      // Anahtar da jeton da yok: onay.
      assertEquals(LanSignalingServer.Admission.NEEDS_APPROVAL, server.admissionDecision(keyValid = false, token = null, otherViewers = 0, nowMs = t))
      // Bilinmeyen jeton tek basina yetmez.
      assertEquals(LanSignalingServer.Admission.NEEDS_APPROVAL, server.admissionDecision(false, "ffffffffffffffffffffffffffffffff", 0, t))
      // Bir tahta bagliyken anahtar yetmez: onay.
      assertEquals(LanSignalingServer.Admission.NEEDS_APPROVAL, server.admissionDecision(keyValid = true, token = null, otherViewers = 1, nowMs = t))

      val tok = server.issueToken()
      // Bilinen jeton, koltugu hic kullanilmamis, baska tahta yok: ilk baglanan.
      assertEquals(LanSignalingServer.Admission.DIRECT_FIRST, server.admissionDecision(false, tok, 0, t))
      // Koltugu bagli: baska tahta varken de dogrudan (yenileme / kablo gecisi).
      server.seatEnter(tok, t)
      assertEquals(LanSignalingServer.Admission.DIRECT_RECONNECT, server.admissionDecision(false, tok, 1, t))
      // Ayrildi: 90 sn icinde doner dogrudan; sonra baska tahta bagliysa onay.
      server.seatLeave(tok, t)
      assertEquals(LanSignalingServer.Admission.DIRECT_RECONNECT, server.admissionDecision(false, tok, 1, t + 30_000L))
      assertEquals(LanSignalingServer.Admission.NEEDS_APPROVAL, server.admissionDecision(true, tok, 1, t + LanSignalingServer.SEAT_GRACE_MS + 1_000L))

      // /usbvideo: bagli koltugun jetonu ya da kablodaki bilgisayardan, USB /ws bagliyken anahtar.
      val live = server.issueToken()
      assertFalse(server.isUsbVideoAuthorized(null, live, loopback = false))
      server.seatEnter(live)
      assertTrue(server.isUsbVideoAuthorized(null, live, loopback = false))
      server.seatLeave(live)
      assertFalse(server.isUsbVideoAuthorized(null, live, loopback = false))
      assertFalse(server.isUsbVideoAuthorized(key, null, loopback = true))
      server.setUsbViewerCountForTest(1)
      assertTrue(server.isUsbVideoAuthorized(key, null, loopback = true))
      assertFalse(server.isUsbVideoAuthorized(key, null, loopback = false))
      assertFalse(server.isUsbVideoAuthorized("00000000000000000000000000000000", null, loopback = true))

      // Tahtadan teshis satirlari: dakikada en cok 60.
      repeat(60) { assertTrue(server.allowDiag("c1", t)) }
      assertFalse(server.allowDiag("c1", t + 1_000L))
      assertTrue(server.allowDiag("c1", t + 61_000L))
      assertTrue(server.allowDiag("c2", t))
    } finally {
      server.release()
    }
  }

  @Test
  fun approvalPrompt_ignoresAllowTapRightAfterItAppears() {
    val a = com.example.data.PendingViewerRequest("onay-a", "10.0.0.7", "Chrome · Linux")
    val b = com.example.data.PendingViewerRequest("onay-b", "10.0.0.8", "Chrome · Linux")
    try {
      BroadcastSessionHub.addPendingViewerRequest(a)
      val t = System.currentTimeMillis()
      assertFalse(BroadcastSessionHub.approvalTapAllowed("onay-a", t))
      assertTrue(BroadcastSessionHub.approvalTapAllowed("onay-a", t + BroadcastSessionHub.APPROVAL_TAP_GUARD_MS + 100))
      // Arkadaki soru one gecince sure onun icin yeniden baslar.
      BroadcastSessionHub.addPendingViewerRequest(b)
      BroadcastSessionHub.removePendingViewerRequest("onay-a")
      val t2 = System.currentTimeMillis()
      assertFalse(BroadcastSessionHub.approvalTapAllowed("onay-b", t2))
      assertTrue(BroadcastSessionHub.approvalTapAllowed("onay-b", t2 + BroadcastSessionHub.APPROVAL_TAP_GUARD_MS + 100))
    } finally {
      BroadcastSessionHub.removePendingViewerRequest("onay-a")
      BroadcastSessionHub.removePendingViewerRequest("onay-b")
    }
  }

  @Test
  fun kick_revokesTokenAndForcesTabletApprovalAgain() {
    val key = "e2020083f616dd50c04ce5715acd1e21"
    val board = "0123456789abcdef0123456789abcdef"
    val server = LanSignalingServer(AnnotationSyncEngine(), accessKeyProvider = { key })
    try {
      val t = 10_000_000L
      assertEquals(listOf("t:$board", "ip:10.16.73.254"), server.viewerMarks(board, "10.16.73.254"))
      assertEquals(listOf("usb"), server.viewerMarks(null, "127.0.0.1"))

      // Yanlislikla onaylanmis tahta: jetonu ve koltugu var.
      val tok = server.issueToken()
      server.seatEnter(tok, t)
      server.noteViewerForTest("c1", tok, server.viewerMarks(board, "10.16.73.254"))
      assertEquals(LanSignalingServer.Admission.DIRECT_RECONNECT, server.admissionDecision(false, tok, 1, t))
      assertTrue(server.isUsbVideoAuthorized(null, tok, loopback = false))

      server.kickViewers(listOf("c1"))

      // Jeton gecersiz: ne yeniden baglanma ne ilk baglanan sayilir; USB goruntu kanali da kapali.
      assertEquals(LanSignalingServer.Admission.NEEDS_APPROVAL, server.admissionDecision(false, tok, 1, t))
      assertEquals(LanSignalingServer.Admission.NEEDS_APPROVAL, server.admissionDecision(false, tok, 0, t))
      assertFalse(server.isUsbVideoAuthorized(null, tok, loopback = false))
      // Ayni tahta (kimligi ya da adresi) anahtarla ve tek basina gelse de tablette onaya duser.
      assertTrue(server.mustAskFor(server.viewerMarks(board, "10.16.73.99")))
      assertTrue(server.mustAskFor(server.viewerMarks(null, "10.16.73.254")))
      assertEquals(
        LanSignalingServer.Admission.NEEDS_APPROVAL,
        server.admissionDecision(keyValid = true, token = null, otherViewers = 0, nowMs = t, forceApproval = true),
      )
      // Baska tahtalar etkilenmez.
      assertFalse(server.mustAskFor(server.viewerMarks("ffffffffffffffffffffffffffffffff", "10.16.73.10")))
      assertFalse(server.mustAskFor(server.viewerMarks(null, "127.0.0.1")))
    } finally {
      server.release()
    }
  }

  @Test
  fun kick_bridgeViewerGetsKickedMessageAndNextBridgeBoardNeedsApproval() {
    val server = LanSignalingServer(AnnotationSyncEngine(), accessKeyProvider = { null })
    fun session(id: String, inbox: MutableList<String>) = object : com.example.server.ViewerSession {
      override val clientId: String = LanSignalingServer.REMOTE_CLIENT_PREFIX + id
      override suspend fun sendText(raw: String) { inbox.add(raw) }
    }
    fun waitUntil(cond: () -> Boolean) {
      val end = System.currentTimeMillis() + 6000
      while (!cond() && System.currentTimeMillis() < end) Thread.sleep(20)
      assertTrue(cond())
    }
    fun pendingFor(id: String) = BroadcastSessionHub.pendingViewerRequests.value.firstOrNull { it.id.endsWith(id) }
    val in1 = java.util.Collections.synchronizedList(mutableListOf<String>())
    val in2 = java.util.Collections.synchronizedList(mutableListOf<String>())
    val in3 = java.util.Collections.synchronizedList(mutableListOf<String>())
    try {
      server.admitBridgeViewer(session("k1", in1))
      assertEquals(1, server.remoteViewerCount())
      assertEquals(1, server.kickViewers(listOf(LanSignalingServer.REMOTE_CLIENT_PREFIX + "k1")))
      assertEquals(0, server.remoteViewerCount())
      waitUntil { in1.any { it == LanSignalingServer.KICKED_MESSAGE } }

      // Hic tahta bagli degil ama atilan oldugu icin sonraki koprü tahtasi dogrudan girmez: tablette sorulur.
      server.admitBridgeViewer(session("k2", in2))
      assertEquals(0, server.remoteViewerCount())
      waitUntil { pendingFor("k2") != null }
      server.resolvePendingViewer(pendingFor("k2")!!.id, approved = true)
      waitUntil { server.remoteViewerCount() == 1 }

      // Onaydan sonra iz silinir: tahta yokken gelen koprü tahtasi yine dogrudan girer.
      server.unregisterViewer(LanSignalingServer.REMOTE_CLIENT_PREFIX + "k2")
      server.admitBridgeViewer(session("k3", in3))
      assertEquals(1, server.remoteViewerCount())
    } finally {
      server.release()
    }
  }

  @Test
  fun bridgeViewer_secondBoardWaitsForTabletApproval() {
    val server = LanSignalingServer(AnnotationSyncEngine(), accessKeyProvider = { null })
    fun session(id: String, inbox: MutableList<String>) = object : com.example.server.ViewerSession {
      override val clientId: String = LanSignalingServer.REMOTE_CLIENT_PREFIX + id
      override suspend fun sendText(raw: String) { inbox.add(raw) }
    }
    fun waitUntil(cond: () -> Boolean) {
      val end = System.currentTimeMillis() + 5000
      while (!cond() && System.currentTimeMillis() < end) Thread.sleep(20)
      assertTrue(cond())
    }
    fun pendingFor(id: String) = BroadcastSessionHub.pendingViewerRequests.value.firstOrNull { it.id.endsWith(id) }
    val in1 = java.util.Collections.synchronizedList(mutableListOf<String>())
    val in2 = java.util.Collections.synchronizedList(mutableListOf<String>())
    val in3 = java.util.Collections.synchronizedList(mutableListOf<String>())
    val in4 = java.util.Collections.synchronizedList(mutableListOf<String>())
    try {
      // Ilk tahta dogrudan kaydedilir.
      server.admitBridgeViewer(session("b1", in1))
      assertEquals(1, server.remoteViewerCount())

      // Ikincisi tablette onay bekler; onaylaninca kaydedilir.
      server.admitBridgeViewer(session("b2", in2))
      waitUntil { pendingFor("b2") != null && in2.any { it.contains("auth_pending") } }
      assertEquals(1, server.remoteViewerCount())
      server.resolvePendingViewer(pendingFor("b2")!!.id, approved = true)
      waitUntil { server.remoteViewerCount() == 2 }
      assertTrue(in2.any { it.contains("\"auth_ok\"") && it.contains("\"onay\":true") })

      // Ucuncusu reddedilir: kaydedilmez.
      server.admitBridgeViewer(session("b3", in3))
      waitUntil { pendingFor("b3") != null }
      server.resolvePendingViewer(pendingFor("b3")!!.id, approved = false)
      waitUntil { in3.any { it.contains("auth_denied") } }
      assertEquals(2, server.remoteViewerCount())

      // Site sayfasi yenilendi: yeni baglanti kisa bekleme icindeyken eski koprü baglantilari ayrilir -> soru acilmadan girer.
      server.admitBridgeViewer(session("b4", in4))
      Thread.sleep(300)
      server.unregisterViewer(LanSignalingServer.REMOTE_CLIENT_PREFIX + "b1")
      server.unregisterViewer(LanSignalingServer.REMOTE_CLIENT_PREFIX + "b2")
      waitUntil { server.remoteViewerCount() == 1 }
      assertTrue(in4.none { it.contains("auth_pending") })
      assertEquals(null, pendingFor("b4"))

      // Tablette soru acildiktan sonra yerel ag/USB tahtasinin ayrilmasi bekleyeni ICERI ALMAZ.
      val lan = object : com.example.server.ViewerSession {
        override val clientId: String = "yerel-tahta"
        override suspend fun sendText(raw: String) = Unit
      }
      server.registerViewer(lan)
      server.unregisterViewer(LanSignalingServer.REMOTE_CLIENT_PREFIX + "b4")
      val in5 = java.util.Collections.synchronizedList(mutableListOf<String>())
      server.admitBridgeViewer(session("b5", in5))
      waitUntil { pendingFor("b5") != null }
      server.unregisterViewer("yerel-tahta")
      Thread.sleep(400)
      assertTrue(pendingFor("b5") != null)
      assertEquals(0, server.remoteViewerCount())

      // Koprü istekleri dakikada en cok 5 (b2, b3, b5 + iki tane daha); altincisi cok_fazla_istek ile reddedilir.
      server.registerViewer(lan)
      val inboxes = (6..8).map { java.util.Collections.synchronizedList(mutableListOf<String>()) }
      (6..8).forEachIndexed { i, n -> server.admitBridgeViewer(session("b$n", inboxes[i])) }
      waitUntil { inboxes.count { box -> box.any { it.contains("cok_fazla_istek") } } == 1 }
    } finally {
      server.release()
    }
  }

  @Test
  fun viewerDiag_protocolRoundTrip() {
    assertEquals("""{"type":"diag","m":"usb hata"}""", SignalingProtocol.encode(WsProtocolMessage.ViewerDiag("usb hata")))
    assertEquals(WsProtocolMessage.ViewerDiag("x"), SignalingProtocol.decode("""{"type":"diag","m":"x"}"""))
    val long = "a".repeat(1000)
    assertEquals(SignalingProtocol.MAX_DIAG_LENGTH, (SignalingProtocol.decode("""{"type":"diag","m":"$long"}""") as WsProtocolMessage.ViewerDiag).text.length)
  }

  @Test
  fun boardInking_lowersFpsWhileWritingAndRestoresAfter() {
    assertEquals("""{"type":"ink_busy","on":true}""", SignalingProtocol.encode(WsProtocolMessage.InkBusy(true)))
    assertEquals(WsProtocolMessage.InkBusy(false), SignalingProtocol.decode("""{"type":"ink_busy","on":false}"""))

    val cfg = com.example.model.StreamQualityConfig(resolutionScalePercent = 75, fps = 30, qualityPercent = 75)
    assertEquals(BroadcastSessionHub.BOARD_INKING_FPS, BroadcastSessionHub.effectiveStreamQuality(cfg, inking = true).fps)
    assertEquals(30, BroadcastSessionHub.effectiveStreamQuality(cfg, inking = false).fps)
    // Kullanici zaten dusuk secmisse yukseltilmez.
    assertEquals(10, BroadcastSessionHub.effectiveStreamQuality(cfg.copy(fps = 10), inking = true).fps)

    try {
      // Bekleme kapaliyken (eski davranis): iki tahta, biri birakinca digeri yazdigi surece dusuk kalir;
      // kopan tahta durumu temizler.
      BroadcastSessionHub.setInkingHoldMs(0)
      BroadcastSessionHub.setBoardInking("t1", true)
      BroadcastSessionHub.setBoardInking("t2", true)
      BroadcastSessionHub.setBoardInking("t1", false)
      assertTrue(BroadcastSessionHub.isBoardInking.value)
      BroadcastSessionHub.lanServer.unregisterViewer("t2")
      assertFalse(BroadcastSessionHub.isBoardInking.value)

      // Varsayilan 2 sn: kalem kalkinca goruntu bir sure daha dusuk kare hizinda kalir.
      assertEquals(2_000L, BroadcastSessionHub.DEFAULT_INKING_HOLD_MS)
      BroadcastSessionHub.setInkingHoldMs(BroadcastSessionHub.DEFAULT_INKING_HOLD_MS)
      BroadcastSessionHub.setBoardInking("t3", true)
      BroadcastSessionHub.setBoardInking("t3", false)
      assertTrue(BroadcastSessionHub.isBoardInking.value)
      // Kopan tahta beklemeden temizlenir.
      BroadcastSessionHub.lanServer.unregisterViewer("t3")
      assertFalse(BroadcastSessionHub.isBoardInking.value)
      // Sure dolunca kendiliginden biter.
      BroadcastSessionHub.setInkingHoldMs(100L)
      BroadcastSessionHub.setBoardInking("t5", true)
      BroadcastSessionHub.setBoardInking("t5", false)
      assertTrue(BroadcastSessionHub.isBoardInking.value)
      Thread.sleep(450L)
      assertFalse(BroadcastSessionHub.isBoardInking.value)
      // Yazmayan tahtanin "kalktı" bildirimi bekleme baslatmaz.
      BroadcastSessionHub.setBoardInking("t4", false)
      assertFalse(BroadcastSessionHub.isBoardInking.value)
      // Ayar sinirlanir.
      BroadcastSessionHub.setInkingHoldMs(60_000L)
      assertEquals(10_000L, BroadcastSessionHub.inkingHoldMs.value)
    } finally {
      BroadcastSessionHub.setInkingHoldMs(BroadcastSessionHub.DEFAULT_INKING_HOLD_MS)
      BroadcastSessionHub.clearBoardInking("t1")
      BroadcastSessionHub.clearBoardInking("t3")
    }
  }
}
