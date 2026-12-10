package com.example

import com.example.data.AnnotationSyncEngine
import com.example.data.BroadcastSessionHub
import com.example.model.DrawingTool
import com.example.model.NormalizedPoint
import com.example.model.StreamQualityConfig
import com.example.model.StrokeAuthor
import com.example.model.WsProtocolMessage
import com.example.server.LanSignalingServer
import com.example.server.WebRtcSignalingBridge
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

  @Test
  fun `app log formats lines and keeps only the newest log files`() {
    val t = java.util.Calendar.getInstance().apply { set(2026, 11, 10, 9, 5, 7); set(java.util.Calendar.MILLISECOND, 42) }.timeInMillis
    assertEquals("09:05:07.042 [usb] a b", com.example.data.AppLog.formatLine(t, "usb", "a\nb"))
    assertEquals("ekrancast-20261210.log", com.example.data.AppLog.fileNameFor(t))
    val names = (1..9).map { "ekrancast-2026120$it.log" } + listOf("baska.txt", "ekrancast-x.log")
    val del = com.example.data.AppLog.filesToDelete(names, 7)
    assertEquals(listOf("ekrancast-20261202.log", "ekrancast-20261201.log"), del)
  }

  @Test
  fun `viewer html has usb decoder fallback diagnostics and token handoff`() {
    val html = com.example.server.WebViewerHtml.buildHtml()
    for (needle in listOf(
      "'prefer-software'", "function usbGiveUp", "isConfigSupported", "type: 'diag'", "resolutionScale: 100, fps: 30, quality: 100",
      "'&j=' + t", "msg.onay", "USB görüntü durumu", "12 sn icinde ekrana kare gelmedi",
    )) {
      assertTrue("eksik: $needle", html.contains(needle))
    }
  }

  @Test
  fun `stream quality config calculates lower bitrates for fast low-data settings`() {
    val ultraFast = StreamQualityConfig(resolutionScalePercent = 50, fps = 30, qualityPercent = 50).sanitized()
    val balanced = StreamQualityConfig(resolutionScalePercent = 75, fps = 30, qualityPercent = 75).sanitized()
    val crisp = StreamQualityConfig(resolutionScalePercent = 100, fps = 60, qualityPercent = 95).sanitized()

    assertTrue(ultraFast.maxBitrateBps < balanced.maxBitrateBps)
    assertTrue(balanced.maxBitrateBps < crisp.maxBitrateBps)
    assertEquals(35, StreamQualityConfig(resolutionScalePercent = 10).sanitized().resolutionScalePercent)
    assertEquals(60, StreamQualityConfig(fps = 120).sanitized().fps)
  }

  @Test
  fun `stream quality hub updates resolution scale, fps, and image compression quality`() {
    BroadcastSessionHub.updateStreamQuality(
      StreamQualityConfig(resolutionScalePercent = 50, fps = 30, qualityPercent = 50)
    )
    assertEquals(50, BroadcastSessionHub.streamQuality.value.resolutionScalePercent)
    assertEquals(30, BroadcastSessionHub.streamQuality.value.fps)
    assertEquals(50, BroadcastSessionHub.streamQuality.value.qualityPercent)

    BroadcastSessionHub.setStreamFps(15)
    BroadcastSessionHub.setResolutionScalePercent(60)
    BroadcastSessionHub.setQualityPercent(45)
    assertEquals(15, BroadcastSessionHub.streamQuality.value.fps)
    assertEquals(60, BroadcastSessionHub.streamQuality.value.resolutionScalePercent)
    assertEquals(45, BroadcastSessionHub.streamQuality.value.qualityPercent)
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
    assertEquals(1.0f, AnnotationSyncEngine.computeEphemeralOpacity(ephStroke, t0 + 1500L), 0.01f)
    assertEquals(0.5f, AnnotationSyncEngine.computeEphemeralOpacity(ephStroke, t0 + 2700L), 0.02f)
    assertEquals(0.0f, AnnotationSyncEngine.computeEphemeralOpacity(ephStroke, t0 + 3300L), 0.001f)

    val pruned = engine.pruneExpiredEphemeralStrokes(t0 + 3300L)
    assertEquals(listOf("eph_1"), pruned)
    assertEquals(1, engine.strokes.value.size)
    assertEquals("perm_1", engine.strokes.value.first().id)
  }

  @Test
  fun `embedded LAN server serves WebRTC HTML viewer with quality settings and remote touch`() {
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
      val port = server.start(preferredPort = 18083)
      val htmlConn = URL("http://127.0.0.1:$port/").openConnection() as HttpURLConnection
      assertEquals(200, htmlConn.responseCode)
      val html = htmlConn.inputStream.bufferedReader().readText()
      assertTrue(html.contains("btnEphemeral"))
      assertTrue(html.contains("btnTouch"))
      assertTrue(html.contains("btnStreamQuality"))
      assertTrue(html.contains("toolbarDragHandle"))
      assertTrue(html.contains("btnHideToolbar"))
      assertTrue(html.contains("toolbarRestoreBtn"))
      assertTrue(html.contains("toolbar.vertical"))
      assertTrue(html.contains("standbySuccessBadge"))
      assertTrue(html.contains("broadcast_status"))
      assertTrue(html.contains("Tablete Başarıyla Bağlanıldı!"))
      assertTrue(html.contains("qScaleInput"))
      assertTrue(html.contains("qFpsInput"))
      assertTrue(html.contains("qQualityInput"))
      assertTrue(html.contains("stream_config"))
      assertTrue(html.contains("remote_swipe"))
      assertTrue(html.contains("remote_touch_stream"))
      assertTrue(html.contains("remote_pinch"))
      assertTrue(html.contains("#1D4ED8"))
      assertTrue(html.contains("inkCanvas"))

      val touchStreamMsg = WsProtocolMessage.RemoteTouchStream(
        phase = com.example.model.TouchStreamPhase.MOVE,
        point = NormalizedPoint(0.42f, 0.68f),
        startPoint = NormalizedPoint(0.40f, 0.65f),
      )
      assertEquals(com.example.model.TouchStreamPhase.MOVE, touchStreamMsg.phase)
      assertEquals(0.42f, touchStreamMsg.point.x, 0.001f)

      val pinchMsg = WsProtocolMessage.RemotePinch(
        finger1Start = NormalizedPoint(0.3f, 0.3f),
        finger1End = NormalizedPoint(0.2f, 0.2f),
        finger2Start = NormalizedPoint(0.7f, 0.7f),
        finger2End = NormalizedPoint(0.8f, 0.8f),
        durationMs = 95L,
      )
      assertEquals(95L, pinchMsg.durationMs)
      assertEquals(0.2f, pinchMsg.finger1End.x, 0.001f)
      assertTrue(com.example.ui.theme.StudioInkPalette.any { it.hex == "#1D4ED8" })
      BroadcastSessionHub.selectColorHex("#1D4ED8")
      assertEquals("#1D4ED8", BroadcastSessionHub.brushSettings.value.selectedColorHex)

      val highPressurePt = NormalizedPoint(0.5f, 0.5f, pressure = 2.5f).clamped()
      val lowPressurePt = NormalizedPoint(0.5f, 0.5f, pressure = 0.01f).clamped()
      assertEquals(1.8f, highPressurePt.pressure, 0.001f)
      assertEquals(0.15f, lowPressurePt.pressure, 0.001f)
      assertTrue(html.contains("btnStopBroadcast"))
      assertTrue(html.contains("btnToolbarStopBroadcast"))
      assertTrue(html.contains("btnHideTopbar"))
      assertTrue(html.contains("topbarRestoreBtn"))
    } finally {
      server.release()
    }
  }

  @Test
  fun `cloud bridge client validates gizli hex, LAN IPv4 ranges, pairing inputs, and numeric port JSON`() {
    val gizli1 = com.example.data.CloudBridgeClient.generateGizliHex()
    val gizli2 = com.example.data.CloudBridgeClient.generateGizliHex()
    assertEquals(64, gizli1.length)
    assertTrue(com.example.data.CloudBridgeClient.isValidGizliHex(gizli1))
    assertTrue(com.example.data.CloudBridgeClient.isValidGizliHex(gizli2))
    assertTrue(gizli1 != gizli2)

    // Private/LAN IPv4 validation per contract
    assertTrue(com.example.data.CloudBridgeClient.isValidLanIpv4("192.168.1.150"))
    assertTrue(com.example.data.CloudBridgeClient.isValidLanIpv4("10.0.0.42"))
    assertTrue(com.example.data.CloudBridgeClient.isValidLanIpv4("172.16.5.10"))
    assertTrue(com.example.data.CloudBridgeClient.isValidLanIpv4("172.31.255.1"))
    assertTrue(com.example.data.CloudBridgeClient.isValidLanIpv4("100.64.10.20"))
    assertTrue(com.example.data.CloudBridgeClient.isValidLanIpv4("100.127.255.254"))
    assertTrue(!com.example.data.CloudBridgeClient.isValidLanIpv4(null))
    assertTrue(!com.example.data.CloudBridgeClient.isValidLanIpv4("127.0.0.1"))
    assertTrue(!com.example.data.CloudBridgeClient.isValidLanIpv4("169.254.10.20"))
    assertTrue(!com.example.data.CloudBridgeClient.isValidLanIpv4("8.8.8.8"))

    // Pairing input validation (QR URL or 6-digit code)
    assertTrue(com.example.data.CloudBridgeClient.isValidPairingInput("482915"))
    assertTrue(com.example.data.CloudBridgeClient.isValidPairingInput("https://caqlayan.com.tr/baglan?k=7f3a9c2e1b4d8f06a5c2e9d1"))
    assertTrue(com.example.data.CloudBridgeClient.isValidPairingInput("caqlayan.com.tr/baglan?k=7f3a9c2e1b4d8f06a5c2e9d1"))
    assertTrue(!com.example.data.CloudBridgeClient.isValidPairingInput("12345"))
    assertTrue(!com.example.data.CloudBridgeClient.isValidPairingInput("https://example.com/other"))

    // JSON payload ensures port is Int (number) and surum is 1
    val payloadJson = com.example.data.CloudBridgeClient.buildEslestirPayload(
      kod = "482915",
      gizli = gizli1,
      ad = "Ahmet Öğretmen Tableti",
      ip = "192.168.1.150",
      port = 8080,
    ).toString()
    assertTrue(payloadJson.contains("\"port\":8080"))
    assertTrue(!payloadJson.contains("\"port\":\"8080\""))
    assertTrue(payloadJson.contains("\"surum\":1"))
    assertTrue(!payloadJson.contains("\"usb\""))

    // USB kablo: duyuruda "usb":true (site tahtayi localhost'a yonlendirir); takili degilse alan hic yok.
    val usbDuyur = com.example.data.CloudBridgeClient.buildDuyurPayload(
      gizli = gizli1, ad = "Tablet", ip = "192.168.1.150", port = 8080, usb = true,
    )
    assertTrue(usbDuyur.contains("\"port\":8080,\"usb\":true,\"surum\":1}"))
    val wifiDuyur = com.example.data.CloudBridgeClient.buildDuyurPayload(
      gizli = gizli1, ad = "Tablet", ip = "192.168.1.150", port = 8080,
    )
    assertTrue(wifiDuyur.contains("\"port\":8080,\"surum\":1}") && !wifiDuyur.contains("usb"))

    // Izleme sayfasi: kablo cikinca Wi-Fi'ye gecer, kablo takilinca geri doner
    val html = com.example.server.WebViewerHtml.buildHtml()
    assertTrue(html.contains("case 'lan_address'") && html.contains("case 'usb_host'"))
    assertTrue(html.contains("usbConnectionLost()"))
  }

  @Test
  fun `performance panel has jank diagnostics and board reports pen lift quickly`() {
    val html = com.example.server.WebViewerHtml.buildHtml()
    assertTrue(html.contains("long-animation-frame"))
    assertTrue(html.contains("requestVideoFrameCallback"))
    assertTrue(html.contains("new MessageChannel()"))
    assertTrue(html.contains("perfStartBusyProbe(run)"))
    assertTrue(html.contains("perfTeardown(run)"))
    assertTrue(html.contains("Olası kaynak"))
    assertTrue(html.contains("kalem değerken"))
    // Dusuk kare hizinda kalma suresini tablet sayar; tahta kalem kalkinca kisa bekleyip bildirir.
    assertTrue(html.contains("var INK_BUSY_RELEASE_MS = 150;"))
  }

  @Test
  fun `stage 2 bridge builds valid merhaba and ileti payloads and web viewer supports EKRANCAST_WS_URL`() {
    val gizli = com.example.data.CloudBridgeClient.generateGizliHex()
    val html = com.example.server.WebViewerHtml.buildHtml()
    assertTrue(html.contains("window.EKRANCAST_WS_URL"))

    val merhabaJson = com.example.data.CloudBridgeClient.buildBridgeMerhabaPayload(gizli, html)
    assertTrue(merhabaJson.contains("\"t\":\"merhaba\""))
    assertTrue(merhabaJson.contains("\"gizli\":\"$gizli\""))
    assertTrue(merhabaJson.contains("\"surum\":1"))
    assertTrue(merhabaJson.contains("\"sayfa\":\""))
    assertTrue(merhabaJson.contains("<!DOCTYPE html>"))

    val sampleSignaling = """{"type":"webrtc_ready"}"""
    val iletiJson = com.example.data.CloudBridgeClient.buildBridgeIletiPayload("viewer_42", sampleSignaling)
    assertTrue(iletiJson.contains("\"t\":\"ileti\""))
    assertTrue(iletiJson.contains("\"i\":\"viewer_42\""))
    assertTrue(iletiJson.contains("\"m\":\"{\\\"type\\\":\\\"webrtc_ready\\\"}\""))
  }

  @Test
  fun `stage 3 browser fallback base64url matches exact verification vector with Turkish UTF-8 characters`() {
    val gizli = "9f2c4e0b7a1d5c38e6f0a4b2d8c1e7f39a0b5d2c4e6f8a1b3c5d7e9f0a2b4c6d"
    val json = com.example.data.CloudBridgeClient.buildFallbackFragmentJson(
      gizli = gizli,
      tabletName = "Çağlayan Tableti",
      ip = "192.168.63.186",
      port = 8080,
    )
    assertEquals(
      """{"g":"9f2c4e0b7a1d5c38e6f0a4b2d8c1e7f39a0b5d2c4e6f8a1b3c5d7e9f0a2b4c6d","a":"Çağlayan Tableti","i":"192.168.63.186","p":8080}""",
      json,
    )
    val base64Url = com.example.data.CloudBridgeClient.encodeBase64UrlNoPadding(
      json.toByteArray(Charsets.UTF_8)
    )
    assertEquals(
      "eyJnIjoiOWYyYzRlMGI3YTFkNWMzOGU2ZjBhNGIyZDhjMWU3ZjM5YTBiNWQyYzRlNmY4YTFiM2M1ZDdlOWYwYTJiNGM2ZCIsImEiOiLDh2HEn2xheWFuIFRhYmxldGkiLCJpIjoiMTkyLjE2OC42My4xODYiLCJwIjo4MDgwfQ",
      base64Url,
    )

    val urlFromQr = com.example.data.CloudBridgeClient.buildBrowserFallbackUrl(
      rawInput = "https://caqlayan.com.tr/baglan?k=7f3a9c2e1b4d8f06a5c2e9d1",
      gizli = gizli,
      tabletName = "Çağlayan Tableti",
      ip = "192.168.63.186",
      port = 8080,
    )
    assertTrue(urlFromQr.startsWith("https://caqlayan.com.tr/baglan?k=7f3a9c2e1b4d8f06a5c2e9d1#e="))
    assertTrue(!urlFromQr.contains("?e="))

    val urlFromDigits = com.example.data.CloudBridgeClient.buildBrowserFallbackUrl(
      rawInput = "482 913",
      gizli = gizli,
      tabletName = "Çağlayan Tableti",
      ip = "192.168.63.186",
      port = 8080,
    )
    assertTrue(urlFromDigits.startsWith("https://caqlayan.com.tr/baglan?k=482913#e="))
  }

  @Test
  fun `stage 3 error classifier classifies cause chains and redacts secret`() {
    val certCause = java.security.cert.CertificateException("Trust anchor not found")
    val wrapped = javax.net.ssl.SSLException("Handshake failure", certCause)
    val classifiedCert = com.example.data.CloudBridgeErrorClassifier.classify(wrapped)
    assertEquals(com.example.data.NetworkErrorType.SERTIFIKA, classifiedCert.type)
    assertTrue(classifiedCert.technicalDetail.contains("CertificateException"))

    val dnsErr = com.example.data.CloudBridgeErrorClassifier.classify(
      java.net.UnknownHostException("Unable to resolve host caqlayan.com.tr")
    )
    assertEquals(com.example.data.NetworkErrorType.AD_COZULEMEDI, dnsErr.type)

    val timeoutErr = com.example.data.CloudBridgeErrorClassifier.classify(
      java.net.SocketTimeoutException("connect timed out")
    )
    assertEquals(com.example.data.NetworkErrorType.ZAMAN_ASIMI, timeoutErr.type)

    val resetErr = com.example.data.CloudBridgeErrorClassifier.classify(
      java.net.SocketException("Connection reset")
    )
    assertEquals(com.example.data.NetworkErrorType.REDDEDILDI, resetErr.type)

    val secret = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    val leaked = RuntimeException("Failed for token $secret")
    val redacted = com.example.data.CloudBridgeErrorClassifier.classify(leaked, secretToRedact = secret)
    assertEquals(com.example.data.NetworkErrorType.DIGER, redacted.type)
    assertTrue(!redacted.technicalDetail.contains(secret))
  }

  @Test
  fun `stage 3 diagnostics summary covers MEB cert, missing cert, UA block, WebSocket block, and success`() {
    val certError = com.example.data.ClassifiedNetworkError(
      com.example.data.NetworkErrorType.SERTIFIKA,
      "SSLHandshakeException: Trust anchor for certification path not found.",
    )
    val missingUserCert = com.example.data.ConnectionDiagnosticsRunner.buildSummaryVerdict(
      dnsSucceeded = true,
      tcpSucceeded = true,
      step6Succeeded = false,
      step6Error = certError,
      step8Succeeded = false,
      step9Succeeded = false,
      certIssuerLabel = "MEB Root CA",
      isLetsEncryptCert = false,
      userCertCount = 0,
    )
    assertTrue(missingUserCert.contains("MEB Root CA"))
    assertTrue(missingUserCert.contains("kurulu değil"))

    val installedButRejected = com.example.data.ConnectionDiagnosticsRunner.buildSummaryVerdict(
      dnsSucceeded = true,
      tcpSucceeded = true,
      step6Succeeded = false,
      step6Error = certError,
      step8Succeeded = false,
      step9Succeeded = false,
      certIssuerLabel = "MEB Root CA",
      isLetsEncryptCert = false,
      userCertCount = 1,
    )
    assertTrue(installedButRejected.contains("kurulu ama uygulama yine de reddetti"))

    val uaBlocked = com.example.data.ConnectionDiagnosticsRunner.buildSummaryVerdict(
      dnsSucceeded = true,
      tcpSucceeded = true,
      step6Succeeded = false,
      step6Error = com.example.data.ClassifiedNetworkError(com.example.data.NetworkErrorType.REDDEDILDI, "Reset"),
      step8Succeeded = true,
      step9Succeeded = false,
      certIssuerLabel = "Let's Encrypt",
      isLetsEncryptCert = true,
      userCertCount = 0,
    )
    assertTrue(uaBlocked.contains("uygulama kimliğine göre"))

    val wsBlocked = com.example.data.ConnectionDiagnosticsRunner.buildSummaryVerdict(
      dnsSucceeded = true,
      tcpSucceeded = true,
      step6Succeeded = true,
      step6Error = null,
      step8Succeeded = true,
      step9Succeeded = false,
      certIssuerLabel = "Let's Encrypt",
      isLetsEncryptCert = true,
      userCertCount = 0,
    )
    assertTrue(wsBlocked.contains("WebSocket engelli"))

    val allGood = com.example.data.ConnectionDiagnosticsRunner.buildSummaryVerdict(
      dnsSucceeded = true,
      tcpSucceeded = true,
      step6Succeeded = true,
      step6Error = null,
      step8Succeeded = true,
      step9Succeeded = true,
      certIssuerLabel = "Let's Encrypt",
      isLetsEncryptCert = true,
      userCertCount = 0,
    )
    assertEquals("Uygulama siteye ulaşabiliyor.", allGood)
  }

  @Test
  fun captureSurfaceKeepsScreenAspectSoVideoHasNoSideBars() {
    // Tab S9+ (2800x1752) ve S23 Ultra (3088x1440): yakalama yuzeyi ekranla ayni oranda kalmali; eskiden
    // 16'ya yuvarlama 1440x896 veriyordu ve videoda ~4 px siyah serit olusup tahtadaki cizgiler kayiyordu.
    for ((w, h) in listOf(2800 to 1752, 1752 to 2800, 3088 to 1440, 1920 to 1200, 1280 to 800)) {
      val (cw, ch) = com.example.service.computeAspectExactCaptureSize(w, h)
      assertTrue("$w x $h -> $cw x $ch cift olmali", cw % 2 == 0 && ch % 2 == 0)
      assertTrue("$w x $h -> $cw x $ch uzun kenar en cok 1440", maxOf(cw, ch) <= 1440)
      val screenAspect = w.toDouble() / h
      val captureAspect = cw.toDouble() / ch
      // Oran farki yariya kadar 1 px'lik seridin altinda kalmali.
      val barPx = if (captureAspect > screenAspect) (cw - ch * screenAspect) / 2 else (ch - cw / screenAspect) / 2
      assertTrue("$w x $h -> $cw x $ch serit $barPx px", barPx < 1.0)
    }
    // 2800x1752 * (1440/2800) = 1440 x 901.03 -> en yakin cift: 902 (oran farki 1 px'in altinda).
    assertEquals(1440 to 902, com.example.service.computeAspectExactCaptureSize(2800, 1752))
  }

  @Test
  fun `orientation crop preserves aspect ratio without stretching on portrait-to-landscape and landscape-to-portrait`() {
    // Same orientation within 2% tolerance -> not mismatched
    assertTrue(!com.example.service.isAspectRatioMismatched(496, 1072, 656, 1440))
    assertTrue(!com.example.service.isAspectRatioMismatched(1072, 496, 1440, 656))

    // Portrait source (496x1072) vs Landscape target (1072x496) -> mismatched (> 2%)
    assertTrue(com.example.service.isAspectRatioMismatched(496, 1072, 1072, 496))

    // Case 1: Portrait surface (496x1072), screen rotated to Landscape (2400x1080, ratio ~2.222)
    // Content is a horizontal strip in the center of the portrait surface (top/bottom black bars)
    val portraitSurfaceLandscapeScreen = com.example.service.computeAspectPreservingCrop(
      srcW = 496,
      srcH = 1072,
      screenW = 2400,
      screenH = 1080,
    )
    assertEquals(496, portraitSurfaceLandscapeScreen.cropW)
    assertEquals(0, portraitSurfaceLandscapeScreen.cropX)
    // 496 / (2400/1080) = 223.2 -> rounded to 223 -> even-aligned to 222
    assertEquals(222, portraitSurfaceLandscapeScreen.cropH)
    // (1072 - 223) / 2 = 424 -> even-aligned to 424
    assertEquals(424, portraitSurfaceLandscapeScreen.cropY)
    assertEquals(0, portraitSurfaceLandscapeScreen.cropW % 2)
    assertEquals(0, portraitSurfaceLandscapeScreen.cropH % 2)
    assertEquals(0, portraitSurfaceLandscapeScreen.cropX % 2)
    assertEquals(0, portraitSurfaceLandscapeScreen.cropY % 2)

    // Case 2: Landscape surface (1072x496), screen rotated to Portrait (1080x2400, ratio 0.45)
    // Content is a vertical strip in the center of the landscape surface (left/right black bars)
    val landscapeSurfacePortraitScreen = com.example.service.computeAspectPreservingCrop(
      srcW = 1072,
      srcH = 496,
      screenW = 1080,
      screenH = 2400,
    )
    assertEquals(496, landscapeSurfacePortraitScreen.cropH)
    assertEquals(0, landscapeSurfacePortraitScreen.cropY)
    // 496 * 0.45 = 223.2 -> rounded to 223 -> even-aligned to 222
    assertEquals(222, landscapeSurfacePortraitScreen.cropW)
    // (1072 - 223) / 2 = 424 -> even-aligned to 424
    assertEquals(424, landscapeSurfacePortraitScreen.cropX)
    assertEquals(0, landscapeSurfacePortraitScreen.cropW % 2)
    assertEquals(0, landscapeSurfacePortraitScreen.cropH % 2)
    assertEquals(0, landscapeSurfacePortraitScreen.cropX % 2)
    assertEquals(0, landscapeSurfacePortraitScreen.cropY % 2)
  }

  @Test
  fun audioStreamProtocolAndHubState_syncAndResetOnStop() {
    // 1. WsProtocolMessage data classes for audio_state, set_audio_stream, audio_frame
    val statusMsg = com.example.model.WsProtocolMessage.AudioStreamStatus(enabled = true, reason = null)
    assertEquals(true, statusMsg.enabled)

    val reqMsg = com.example.model.WsProtocolMessage.SetAudioStreamRequest(enabled = false)
    assertEquals(false, reqMsg.enabled)

    val frameMsg = com.example.model.WsProtocolMessage.AudioPcmFrame(
      sampleRate = 24000,
      base64Pcm = "AAAA",
    )
    assertEquals("AAAA", frameMsg.base64Pcm)
    assertEquals(24000, frameMsg.sampleRate)

    // 2. BroadcastSessionHub state & automatic reset on READY
    BroadcastSessionHub.setStatus(com.example.model.BroadcastStatus.LIVE)
    BroadcastSessionHub.setHasAudioRecordPermission(true)
    BroadcastSessionHub.setAudioStreamEnabled(false)
    assertEquals(false, BroadcastSessionHub.isAudioStreamEnabled.value)

    BroadcastSessionHub.handleRemoteAudioStreamRequest(true)
    assertEquals(true, BroadcastSessionHub.isAudioStreamEnabled.value)

    // Stopping broadcast (returning to READY) must automatically reset audio streaming to OFF
    BroadcastSessionHub.setStatus(com.example.model.BroadcastStatus.READY)
    assertEquals(false, BroadcastSessionHub.isAudioStreamEnabled.value)

    // 3. WebViewerHtml contains both audio toggle buttons and Web Audio PCM playback handler
    val html = com.example.server.WebViewerHtml.buildHtml()
    assertTrue(html.contains("id=\"btnAudioToggle\""))
    assertTrue(html.contains("id=\"btnToolbarAudioToggle\""))
    assertTrue(html.contains("set_audio_stream"))
    assertTrue(html.contains("audio_frame"))
    assertTrue(html.contains("playIncomingPcmBase64"))
  }

  @Test
  fun floatingButtonHiddenState_disablesInteractiveDrawAndResetsOnNewOrStoppedBroadcast() {
    // Varsayilan: yuzen kalem dugmesi kapali (ayardan acilir).
    BroadcastSessionHub.setFloatingPenPreference(true)
    BroadcastSessionHub.setStatus(com.example.model.BroadcastStatus.READY)
    assertEquals(true, BroadcastSessionHub.isFloatingButtonHidden.value)
    // Ayardan acildiysa her yayinda acik gelir.
    BroadcastSessionHub.setFloatingPenPreference(false)
    BroadcastSessionHub.setStatus(com.example.model.BroadcastStatus.STARTING)
    BroadcastSessionHub.setStatus(com.example.model.BroadcastStatus.LIVE)
    assertEquals(false, BroadcastSessionHub.isFloatingButtonHidden.value)

    // Enable interactive draw mode while live
    BroadcastSessionHub.setOverlayInteractiveDraw(true)
    assertEquals(true, BroadcastSessionHub.brushSettings.value.isOverlayInteractiveDraw)

    // Hiding the floating button must automatically turn off interactive draw mode
    BroadcastSessionHub.setFloatingButtonHidden(true)
    assertEquals(true, BroadcastSessionHub.isFloatingButtonHidden.value)
    assertEquals(false, BroadcastSessionHub.brushSettings.value.isOverlayInteractiveDraw)

    // Restoring the floating button via notification/settings
    BroadcastSessionHub.setFloatingButtonHidden(false)
    assertEquals(false, BroadcastSessionHub.isFloatingButtonHidden.value)

    // Yayinda gizlendi, yayin bitti (READY) -> ayardaki tercihe (acik) doner
    BroadcastSessionHub.setFloatingButtonHidden(true)
    assertEquals(true, BroadcastSessionHub.isFloatingButtonHidden.value)
    BroadcastSessionHub.setStatus(com.example.model.BroadcastStatus.READY)
    assertEquals(false, BroadcastSessionHub.isFloatingButtonHidden.value)
    BroadcastSessionHub.setFloatingPenPreference(true)
    BroadcastSessionHub.setStatus(com.example.model.BroadcastStatus.READY)
  }

  @Test
  fun singlePlaceStrokeRule_scopesEraserAndUndoByAuthorAndFiltersWebViewer() {
    val engine = AnnotationSyncEngine()

    // 1. Add a TABLET stroke and a BROWSER stroke at the exact same location
    engine.startStroke(
      id = "t_1",
      author = StrokeAuthor.TABLET,
      tool = DrawingTool.PEN,
      colorHex = "#FF3B5C",
      normalizedWidth = 0.008f,
      startPoint = NormalizedPoint(0.5f, 0.5f),
    )
    engine.finishStroke("t_1")

    engine.startStroke(
      id = "b_1",
      author = StrokeAuthor.BROWSER,
      tool = DrawingTool.PEN,
      colorHex = "#00E5FF",
      normalizedWidth = 0.008f,
      startPoint = NormalizedPoint(0.5f, 0.5f),
    )
    engine.finishStroke("b_1")

    assertEquals(2, engine.strokes.value.size)

    // 2. Tablet eraser at (0.5, 0.5) with onlyAuthor = TABLET must ONLY remove "t_1", leaving "b_1"
    val erasedByTablet = engine.eraseAt(
      point = NormalizedPoint(0.5f, 0.5f),
      onlyAuthor = StrokeAuthor.TABLET,
    )
    assertEquals(listOf("t_1"), erasedByTablet)
    assertEquals(listOf("b_1"), engine.strokes.value.map { it.id })

    // 3. Re-add tablet stroke "t_2" after "b_1", then test author-scoped undo
    engine.startStroke(
      id = "t_2",
      author = StrokeAuthor.TABLET,
      tool = DrawingTool.PEN,
      colorHex = "#FF3B5C",
      normalizedWidth = 0.008f,
      startPoint = NormalizedPoint(0.2f, 0.2f),
    )
    engine.finishStroke("t_2")
    assertEquals(listOf("b_1", "t_2"), engine.strokes.value.map { it.id })

    // Browser sends StrokeUndo -> must undo "b_1" (last BROWSER stroke), NOT "t_2"
    engine.applyIncomingClientMessage("client_1", WsProtocolMessage.StrokeUndo)
    assertEquals(listOf("t_2"), engine.strokes.value.map { it.id })

    // Another browser StrokeUndo when no BROWSER strokes remain -> removes nothing, "t_2" stays
    engine.applyIncomingClientMessage("client_1", WsProtocolMessage.StrokeUndo)
    assertEquals(listOf("t_2"), engine.strokes.value.map { it.id })

    // Tablet undo -> removes "t_2"
    val undoneByTablet = engine.undoLastStroke(onlyAuthor = StrokeAuthor.TABLET)
    assertEquals("t_2", undoneByTablet)
    assertTrue(engine.strokes.value.isEmpty())

    // 4. clearAll removes both TABLET and BROWSER strokes
    engine.startStroke("t_3", StrokeAuthor.TABLET, DrawingTool.PEN, "#FF3B5C", 0.008f, NormalizedPoint(0.1f, 0.1f))
    engine.startStroke("b_3", StrokeAuthor.BROWSER, DrawingTool.PEN, "#00E5FF", 0.008f, NormalizedPoint(0.8f, 0.8f))
    assertEquals(2, engine.strokes.value.size)
    engine.clearAll()
    assertTrue(engine.strokes.value.isEmpty())

    // 5. Izleme sayfasi kalem motorunu icerir: tabletin cizgileri yalnizca videodan gorunur (ikinci kopya cizilmez).
    val html = com.example.server.WebViewerHtml.buildHtml()
    assertTrue(html.contains("window.EkranInk"))
    assertTrue(html.contains("return s.tool !== 'HIGHLIGHTER';"))
    assertTrue(!html.contains("__INK_"))
  }

  @Test
  fun tabletScreenStateAndPausedStatus_preserveConnectionAndUpdateWebViewer() {
    val screenOffMsg = WsProtocolMessage.TabletScreenState(on = false)
    val screenOnMsg = WsProtocolMessage.TabletScreenState(on = true)
    assertEquals(false, screenOffMsg.on)
    assertEquals(true, screenOnMsg.on)

    BroadcastSessionHub.setTabletScreenOn(false)
    assertEquals(false, BroadcastSessionHub.isTabletScreenOn.value)
    BroadcastSessionHub.setTabletScreenOn(true)
    assertEquals(true, BroadcastSessionHub.isTabletScreenOn.value)

    BroadcastSessionHub.setStatus(com.example.model.BroadcastStatus.PAUSED)
    assertEquals(com.example.model.BroadcastStatus.PAUSED, BroadcastSessionHub.broadcastState.value.status)

    BroadcastSessionHub.setStatus(com.example.model.BroadcastStatus.READY)
    assertEquals(com.example.model.BroadcastStatus.READY, BroadcastSessionHub.broadcastState.value.status)

    val html = com.example.server.WebViewerHtml.buildHtml()
    assertTrue(html.contains("case 'tablet_screen':"))
    assertTrue(html.contains("Tabletin ekranı kapalı. Açınca yayın kaldığı yerden devam eder."))
    assertTrue(html.contains("Tablet kilitlendi. Yayını sürdürmek için tabletin kilidini açın."))
    assertTrue(html.contains("if (isTabletScreenOff || currentBroadcastStatus === 'PAUSED')"))
  }
}

