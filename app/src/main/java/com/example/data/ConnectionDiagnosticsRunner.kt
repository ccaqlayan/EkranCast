package com.example.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.example.server.LanSignalingServer
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

enum class DiagnosticStepStatus {
  PENDING,
  RUNNING,
  PASS,
  WARN,
  FAIL,
}

data class DiagnosticStepResult(
  val number: Int,
  val title: String,
  val status: DiagnosticStepStatus = DiagnosticStepStatus.PENDING,
  val durationMs: Long? = null,
  val detail: String = "Bekliyor...",
)

data class ConnectionDiagnosticsState(
  val isRunning: Boolean = false,
  val steps: List<DiagnosticStepResult> = ConnectionDiagnosticsRunner.initialSteps(),
  val summary: String = "",
)

class ConnectionDiagnosticsRunner(
  context: Context,
  private val lanServer: LanSignalingServer,
  private val okHttpClient: OkHttpClient,
) {
  private val appContext = context.applicationContext
  private val networkDetector = NetworkAddressDetector(appContext)
  private val connectivityManager =
    appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

  suspend fun runAll(
    onProgress: (ConnectionDiagnosticsState) -> Unit,
  ) = withContext(Dispatchers.IO) {
    val steps = initialSteps().toMutableList()

    fun emit(isRunning: Boolean, summary: String = "") {
      onProgress(
        ConnectionDiagnosticsState(
          isRunning = isRunning,
          steps = steps.toList(),
          summary = summary,
        )
      )
    }

    emit(isRunning = true)

    var dnsSucceeded = false
    var tcpSucceeded = false
    var certIssuerLabel: String? = null
    var isLetsEncryptCert = false
    var userCertCount = 0
    var step6Succeeded = false
    var step6Error: ClassifiedNetworkError? = null
    var step8Succeeded = false
    var step9Succeeded = false

    suspend fun runStep(
      index: Int,
      block: suspend () -> Triple<DiagnosticStepStatus, String, Unit>,
    ) {
      val item = steps[index]
      steps[index] = item.copy(status = DiagnosticStepStatus.RUNNING, detail = "Çalışıyor...", durationMs = null)
      emit(isRunning = true)
      val startedAt = System.currentTimeMillis()
      val outcome = try {
        withTimeoutOrNull(STEP_TIMEOUT_MS) {
          block()
        } ?: Triple(
          DiagnosticStepStatus.FAIL,
          "${NetworkErrorType.ZAMAN_ASIMI.name}: 10 sn zaman aşımı",
          Unit,
        )
      } catch (t: Throwable) {
        val classified = CloudBridgeErrorClassifier.classify(t)
        Triple(
          DiagnosticStepStatus.FAIL,
          "${classified.type.name}: ${classified.technicalDetail}",
          Unit,
        )
      }
      val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
      steps[index] = item.copy(
        status = outcome.first,
        durationMs = elapsed,
        detail = outcome.second,
      )
      emit(isRunning = true)
    }

    // Step 1: Network & Interface info
    runStep(0) {
      val result = inspectActiveNetwork()
      Triple(result.first, result.second, Unit)
    }

    // Step 2: DNS lookup
    runStep(1) {
      val addresses = InetAddress.getAllByName(TARGET_HOST)
      val ipList = addresses.mapNotNull { it.hostAddress }.distinct().joinToString(", ")
      dnsSucceeded = addresses.isNotEmpty()
      if (dnsSucceeded) {
        Triple(DiagnosticStepStatus.PASS, ipList, Unit)
      } else {
        Triple(DiagnosticStepStatus.FAIL, "Adres listesi boş", Unit)
      }
    }

    // Step 3: TCP 443 socket connect
    runStep(2) {
      Socket().use { socket ->
        socket.connect(InetSocketAddress(TARGET_HOST, 443), STEP_TIMEOUT_MS.toInt())
        val remoteIp = socket.inetAddress?.hostAddress ?: TARGET_HOST
        tcpSucceeded = true
        Triple(DiagnosticStepStatus.PASS, "Bağlandı ($remoteIp:443)", Unit)
      }
    }

    // Step 4: Presented TLS certificate (isolated trust-all ONLY for handshake inspection; NO HTTP data sent)
    runStep(3) {
      val certInfo = inspectPresentedCertificate()
      certIssuerLabel = certInfo.topOrLeafIssuerName
      isLetsEncryptCert = certInfo.isLetsEncrypt
      Triple(DiagnosticStepStatus.PASS, certInfo.formattedText, Unit)
    }

    // Step 5: Device User CA store
    runStep(4) {
      val userCerts = readDeviceUserCertificates()
      userCertCount = userCerts.size
      if (userCerts.isEmpty()) {
        Triple(DiagnosticStepStatus.WARN, "0 adet kullanıcı sertifikası kurulu", Unit)
      } else {
        Triple(
          DiagnosticStepStatus.PASS,
          "${userCerts.size} adet: ${userCerts.joinToString("; ")}",
          Unit,
        )
      }
    }

    // Step 6: App trust HttpURLConnection GET /api/baglan/durum
    runStep(5) {
      val res = executeHttpsGet(
        url = DURUM_HTTPS_URL,
        userAgent = CloudBridgeClient.userAgentString(),
      )
      step6Succeeded = res.succeeded
      step6Error = res.classifiedError
      Triple(res.status, res.detail, Unit)
    }

    // Step 7: App OkHttp GET /api/baglan/durum
    runStep(6) {
      val res = executeOkHttpGet(DURUM_HTTPS_URL)
      Triple(res.status, res.detail, Unit)
    }

    // Step 8: Browser User-Agent HttpURLConnection GET /api/baglan/durum
    runStep(7) {
      val res = executeHttpsGet(
        url = DURUM_HTTPS_URL,
        userAgent = CHROME_USER_AGENT,
      )
      step8Succeeded = res.succeeded
      Triple(res.status, res.detail, Unit)
    }

    // Step 9: Outbound Bridge WebSocket test (close immediately onOpen, send nothing)
    runStep(8) {
      val res = testBridgeWebSocket()
      step9Succeeded = res.first == DiagnosticStepStatus.PASS
      Triple(res.first, res.second, Unit)
    }

    // Step 10: Plain HTTP -> HTTPS redirect comparison
    runStep(9) {
      val res = testPlainHttpRedirect()
      Triple(res.first, res.second, Unit)
    }

    val summary = buildSummaryVerdict(
      dnsSucceeded = dnsSucceeded,
      tcpSucceeded = tcpSucceeded,
      step6Succeeded = step6Succeeded,
      step6Error = step6Error,
      step8Succeeded = step8Succeeded,
      step9Succeeded = step9Succeeded,
      certIssuerLabel = certIssuerLabel,
      isLetsEncryptCert = isLetsEncryptCert,
      userCertCount = userCertCount,
    )
    emit(isRunning = false, summary = summary)
  }

  private fun inspectActiveNetwork(): Pair<DiagnosticStepStatus, String> {
    val active = connectivityManager.activeNetwork
    val caps = active?.let { connectivityManager.getNetworkCapabilities(it) }
    val linkProps = active?.let { connectivityManager.getLinkProperties(it) }

    val transport = when {
      caps == null -> "Ağ yok"
      caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
      caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
      caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Hücresel"
      else -> "Diğer"
    }
    val localIp = networkDetector.detectLocalIpv4()
    val serverPort = if (lanServer.isRunning) "${lanServer.boundPort} (açık)" else "${BroadcastSessionHub.broadcastState.value.port} (kapalı)"
    val proxyText = linkProps?.httpProxy?.let { "${it.host}:${it.port}" } ?: "yok"
    val privateDnsText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && linkProps != null) {
      if (linkProps.isPrivateDnsActive) {
        linkProps.privateDnsServerName ?: "açık (otomatik)"
      } else {
        "kapalı"
      }
    } else {
      "kapalı/bilinmiyor"
    }

    val status = if (caps != null && localIp != null) {
      DiagnosticStepStatus.PASS
    } else {
      DiagnosticStepStatus.WARN
    }
    val text = "Tür: $transport | IP: ${localIp ?: "yok"} | Port: $serverPort | Vekil: $proxyText | Özel DNS: $privateDnsText"
    return status to text
  }

  private data class CertInspectionOutcome(
    val formattedText: String,
    val topOrLeafIssuerName: String,
    val isLetsEncrypt: Boolean,
  )

  private fun inspectPresentedCertificate(): CertInspectionOutcome {
    // Ephemeral trust-all TrustManager isolated strictly inside this diagnostic function;
    // performs ONLY TLS handshake to read peer certificate chain, then closes immediately.
    val ephemeralTrustAll = arrayOf<TrustManager>(
      object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
      }
    )
    val sslContext = SSLContext.getInstance("TLS").apply {
      init(null, ephemeralTrustAll, null)
    }

    val rawSocket = Socket()
    val sslSocket = try {
      rawSocket.connect(InetSocketAddress(TARGET_HOST, 443), STEP_TIMEOUT_MS.toInt())
      sslContext.socketFactory.createSocket(rawSocket, TARGET_HOST, 443, true) as SSLSocket
    } catch (t: Throwable) {
      runCatching { rawSocket.close() }
      throw t
    }
    return sslSocket.use { s ->
      s.soTimeout = STEP_TIMEOUT_MS.toInt()
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        val params = s.sslParameters
        params.serverNames = listOf(SNIHostName(TARGET_HOST))
        s.sslParameters = params
      }
      s.startHandshake()

      val certs = s.session.peerCertificates.filterIsInstance<X509Certificate>()
      if (certs.isEmpty()) {
        return@use CertInspectionOutcome(
          formattedText = "Sunucu sertifika zinciri boş",
          topOrLeafIssuerName = "Bilinmeyen",
          isLetsEncrypt = false,
        )
      }

      val leaf = certs.first()
      val top = certs.last()
      val leafIssuer = extractCertDisplayName(leaf.issuerX500Principal.name)
      val leafSubject = extractCertDisplayName(leaf.subjectX500Principal.name)
      val topName = extractCertDisplayName(top.issuerX500Principal.name)
      val expiry = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(leaf.notAfter)

      val letsEncrypt = certs.any { cert ->
        val issuerDn = cert.issuerX500Principal.name.lowercase(Locale.US)
        issuerDn.contains("let's encrypt") || issuerDn.contains("isrg")
      }
      val displayIssuer = leafIssuer.ifEmpty { topName }.ifEmpty { "Bilinmeyen" }

      CertInspectionOutcome(
        formattedText = "Veren: $leafIssuer | Konu: $leafSubject | Kök: $topName | Bitiş: $expiry",
        topOrLeafIssuerName = displayIssuer,
        isLetsEncrypt = letsEncrypt,
      )
    }
  }

  private fun readDeviceUserCertificates(): List<String> {
    val keyStore = KeyStore.getInstance("AndroidCAStore")
    keyStore.load(null)
    val names = mutableListOf<String>()
    val aliases = keyStore.aliases()
    while (aliases.hasMoreElements()) {
      val alias = aliases.nextElement()
      if (alias.startsWith("user:")) {
        val cert = keyStore.getCertificate(alias) as? X509Certificate
        val subject = cert?.subjectX500Principal?.name
        val label = if (!subject.isNullOrBlank()) extractCertDisplayName(subject) else alias
        names.add(label)
      }
    }
    return names
  }

  private data class HttpCallOutcome(
    val succeeded: Boolean,
    val status: DiagnosticStepStatus,
    val detail: String,
    val classifiedError: ClassifiedNetworkError? = null,
  )

  private fun executeHttpsGet(url: String, userAgent: String): HttpCallOutcome {
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
      requestMethod = "GET"
      connectTimeout = STEP_TIMEOUT_MS.toInt()
      readTimeout = STEP_TIMEOUT_MS.toInt()
      setRequestProperty("Accept", "application/json")
      setRequestProperty("User-Agent", userAgent)
    }
    return try {
      val code = conn.responseCode
      val stream = if (code in 200..299) conn.inputStream else conn.errorStream
      val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }?.trim().orEmpty().take(120)
      val ok = code in 200..299
      HttpCallOutcome(
        succeeded = ok,
        status = if (ok) DiagnosticStepStatus.PASS else DiagnosticStepStatus.FAIL,
        detail = if (body.isNotEmpty()) "HTTP $code: $body" else "HTTP $code",
      )
    } catch (t: Throwable) {
      val classified = CloudBridgeErrorClassifier.classify(t)
      HttpCallOutcome(
        succeeded = false,
        status = DiagnosticStepStatus.FAIL,
        detail = "${classified.type.name}: ${classified.technicalDetail}",
        classifiedError = classified,
      )
    } finally {
      conn.disconnect()
    }
  }

  private fun executeOkHttpGet(url: String): HttpCallOutcome {
    val client = okHttpClient.newBuilder()
      .connectTimeout(STEP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
      .readTimeout(STEP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
      .build()
    val request = Request.Builder()
      .url(url)
      .header("Accept", "application/json")
      .header("User-Agent", CloudBridgeClient.userAgentString())
      .get()
      .build()
    return try {
      client.newCall(request).execute().use { resp ->
        val body = resp.body?.string()?.trim().orEmpty().take(120)
        val ok = resp.isSuccessful
        HttpCallOutcome(
          succeeded = ok,
          status = if (ok) DiagnosticStepStatus.PASS else DiagnosticStepStatus.FAIL,
          detail = if (body.isNotEmpty()) "HTTP ${resp.code}: $body" else "HTTP ${resp.code}",
        )
      }
    } catch (t: Throwable) {
      val classified = CloudBridgeErrorClassifier.classify(t)
      HttpCallOutcome(
        succeeded = false,
        status = DiagnosticStepStatus.FAIL,
        detail = "${classified.type.name}: ${classified.technicalDetail}",
        classifiedError = classified,
      )
    }
  }

  private suspend fun testBridgeWebSocket(): Pair<DiagnosticStepStatus, String> {
    val client = okHttpClient.newBuilder()
      .connectTimeout(STEP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
      .readTimeout(STEP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
      .build()
    val request = Request.Builder()
      .url(CloudBridgeClient.BRIDGE_WS_URL)
      .header("User-Agent", CloudBridgeClient.userAgentString())
      .build()

    val deferred = CompletableDeferred<Pair<DiagnosticStepStatus, String>>()
    val ws = client.newWebSocket(
      request,
      object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
          // Close cleanly without sending anything (per spec)
          webSocket.close(1000, "Diagnostic check")
          deferred.complete(DiagnosticStepStatus.PASS to "Açıldı (HTTP ${response.code})")
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
          val classified = CloudBridgeErrorClassifier.classify(t)
          val codePart = response?.let { " (HTTP ${it.code})" }.orEmpty()
          deferred.complete(
            DiagnosticStepStatus.FAIL to "${classified.type.name}$codePart: ${classified.technicalDetail}"
          )
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
          if (!deferred.isCompleted) {
            deferred.complete(DiagnosticStepStatus.WARN to "Kapandı ($code)")
          }
        }
      },
    )

    val result = withTimeoutOrNull(STEP_TIMEOUT_MS) {
      deferred.await()
    }
    if (result == null) {
      ws.cancel()
      return DiagnosticStepStatus.FAIL to "${NetworkErrorType.ZAMAN_ASIMI.name}: 10 sn zaman aşımı"
    }
    return result
  }

  private fun testPlainHttpRedirect(): Pair<DiagnosticStepStatus, String> {
    val conn = (URL(DURUM_HTTP_URL).openConnection() as HttpURLConnection).apply {
      requestMethod = "GET"
      instanceFollowRedirects = false
      connectTimeout = STEP_TIMEOUT_MS.toInt()
      readTimeout = STEP_TIMEOUT_MS.toInt()
      setRequestProperty("User-Agent", CloudBridgeClient.userAgentString())
    }
    return try {
      val code = conn.responseCode
      val location = conn.getHeaderField("Location")?.trim()
      val isExpectedRedirect = code in listOf(301, 302, 307, 308) &&
        location?.startsWith("https://$TARGET_HOST", ignoreCase = true) == true
      val text = buildString {
        append("HTTP $code")
        if (!location.isNullOrEmpty()) {
          append(" → $location")
        } else {
          val stream = if (code in 200..299) conn.inputStream else conn.errorStream
          val snippet = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?.replace('\n', ' ')
            ?.trim()
            ?.take(90)
            .orEmpty()
          if (snippet.isNotEmpty()) append(" ($snippet)")
        }
      }
      val status = if (isExpectedRedirect) DiagnosticStepStatus.PASS else DiagnosticStepStatus.WARN
      status to text
    } finally {
      conn.disconnect()
    }
  }

  companion object {
    private const val TARGET_HOST = "caqlayan.com.tr"
    private const val DURUM_HTTPS_URL = "https://caqlayan.com.tr/api/baglan/durum"
    private const val DURUM_HTTP_URL = "http://caqlayan.com.tr/api/baglan/durum"
    private const val STEP_TIMEOUT_MS = 10_000L
    private const val CHROME_USER_AGENT =
      "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36"

    fun initialSteps(): List<DiagnosticStepResult> = listOf(
      DiagnosticStepResult(1, "Ağ"),
      DiagnosticStepResult(2, "DNS"),
      DiagnosticStepResult(3, "TCP (443)"),
      DiagnosticStepResult(4, "Sunulan sertifika"),
      DiagnosticStepResult(5, "Kullanıcı sertifikaları"),
      DiagnosticStepResult(6, "Uygulama güveniyle HTTPS"),
      DiagnosticStepResult(7, "OkHttp ile HTTPS"),
      DiagnosticStepResult(8, "Tarayıcı kimliğiyle HTTPS"),
      DiagnosticStepResult(9, "Köprü (WebSocket)"),
      DiagnosticStepResult(10, "HTTP → HTTPS yönlendirme"),
    )

    fun extractCertDisplayName(dn: String): String {
      val parts = dn.split(',')
        .map { it.trim() }
      val cn = parts.firstOrNull { it.startsWith("CN=", ignoreCase = true) }?.substringAfter('=')?.trim()
      val org = parts.firstOrNull { it.startsWith("O=", ignoreCase = true) }?.substringAfter('=')?.trim()
      return when {
        !cn.isNullOrEmpty() && !org.isNullOrEmpty() && !cn.equals(org, ignoreCase = true) -> "$cn ($org)"
        !cn.isNullOrEmpty() -> cn
        !org.isNullOrEmpty() -> org
        else -> dn
      }
    }

    fun buildSummaryVerdict(
      dnsSucceeded: Boolean,
      tcpSucceeded: Boolean,
      step6Succeeded: Boolean,
      step6Error: ClassifiedNetworkError?,
      step8Succeeded: Boolean,
      step9Succeeded: Boolean,
      certIssuerLabel: String?,
      isLetsEncryptCert: Boolean,
      userCertCount: Int,
    ): String {
      return when {
        !dnsSucceeded ->
          "DNS adresi çözülemedi (caqlayan.com.tr bulunamadı; internet bağlantısı veya DNS engeli olabilir)."
        !tcpSucceeded ->
          "Sunucuya 443 portundan TCP bağlantısı kurulamadı (güvenlik duvarı engeli veya internet bağlantısı yok)."
        !step6Succeeded && step6Error?.type == NetworkErrorType.SERTIFIKA && !isLetsEncryptCert -> {
          val issuer = certIssuerLabel?.ifBlank { "bilinmeyen kurum" } ?: "bilinmeyen kurum"
          val certPart = if (userCertCount > 0) {
            "Sertifika cihazda kurulu ama uygulama yine de reddetti."
          } else {
            "Bu sertifika cihazda kurulu değil; Ayarlar → Güvenlik → Sertifika yükle ile kurulmalı."
          }
          "Bu ağ trafiği $issuer sertifikasıyla açıyor. $certPart"
        }
        !step6Succeeded && step8Succeeded ->
          "Ağ, uygulama kimliğine göre engelliyor."
        step6Succeeded && !step9Succeeded ->
          "Site erişilebilir ama WebSocket engelli; tahta IP adresine yönlendirilerek bağlanır."
        step6Succeeded ->
          "Uygulama siteye ulaşabiliyor."
        else ->
          "Siteye erişilemedi (${step6Error?.type?.userMessage ?: "bilinmeyen ağ hatası"})."
      }
    }

    fun formatPlainTextReport(state: ConnectionDiagnosticsState): String {
      return buildString {
        appendLine("EkranCast Bağlantı Testi")
        appendLine("-----------------------")
        for (step in state.steps) {
          val icon = when (step.status) {
            DiagnosticStepStatus.PASS -> "✅"
            DiagnosticStepStatus.WARN -> "⚠️"
            DiagnosticStepStatus.FAIL -> "❌"
            DiagnosticStepStatus.RUNNING -> "⏳"
            DiagnosticStepStatus.PENDING -> "…"
          }
          val time = step.durationMs?.let { " (${it} ms)" }.orEmpty()
          appendLine("${step.number}. $icon ${step.title}$time: ${step.detail}")
        }
        if (state.summary.isNotBlank()) {
          appendLine("-----------------------")
          appendLine("Özet: ${state.summary}")
        }
      }.trimEnd()
    }
  }
}
