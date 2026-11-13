package com.example.data

import java.io.EOFException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

enum class NetworkErrorType(
  val shortLabel: String,
  val userMessage: String,
) {
  SERTIFIKA(
    shortLabel = "sertifika",
    userMessage = "Bu ağ güvenli bağlantıyı kendi sertifikasıyla açıyor ve uygulama o sertifikayı tanımadı.",
  ),
  AD_COZULEMEDI(
    shortLabel = "DNS",
    userMessage = "caqlayan.com.tr adresi bulunamadı (DNS).",
  ),
  ZAMAN_ASIMI(
    shortLabel = "zaman aşımı",
    userMessage = "Bağlantı zaman aşımına uğradı.",
  ),
  REDDEDILDI(
    shortLabel = "ağ kesintisi",
    userMessage = "Bağlantı ağ tarafından kesildi.",
  ),
  TLS_DIGER(
    shortLabel = "TLS",
    userMessage = "Güvenli bağlantı kurulamadı.",
  ),
  DIGER(
    shortLabel = "hata",
    userMessage = "Beklenmeyen bağlantı hatası.",
  ),
}

data class ClassifiedNetworkError(
  val type: NetworkErrorType,
  val technicalDetail: String,
)

object CloudBridgeErrorClassifier {
  fun classify(error: Throwable, secretToRedact: String? = null): ClassifiedNetworkError {
    val chain = collectCauseChain(error, maxDepth = 3)
    val errorType = determineType(chain)
    val detail = formatTechnicalDetail(chain, secretToRedact)
    return ClassifiedNetworkError(
      type = errorType,
      technicalDetail = detail,
    )
  }

  private fun collectCauseChain(error: Throwable, maxDepth: Int): List<Throwable> {
    val result = mutableListOf<Throwable>()
    var current: Throwable? = error
    val seen = HashSet<Throwable>()
    var depth = 0
    while (current != null && depth <= maxDepth && seen.add(current)) {
      result.add(current)
      current = current.cause
      depth++
    }
    return result
  }

  private fun determineType(chain: List<Throwable>): NetworkErrorType {
    for (t in chain) {
      if (
        t is SSLHandshakeException ||
        t is SSLPeerUnverifiedException ||
        t is CertPathValidatorException ||
        t is CertificateException
      ) {
        return NetworkErrorType.SERTIFIKA
      }
    }
    for (t in chain) {
      if (t is UnknownHostException) {
        return NetworkErrorType.AD_COZULEMEDI
      }
    }
    for (t in chain) {
      if (t is SocketTimeoutException) {
        return NetworkErrorType.ZAMAN_ASIMI
      }
    }
    for (t in chain) {
      if (t is ConnectException || t is SocketException || t is EOFException) {
        return NetworkErrorType.REDDEDILDI
      }
    }
    for (t in chain) {
      if (t is SSLException) {
        return NetworkErrorType.TLS_DIGER
      }
    }
    return NetworkErrorType.DIGER
  }

  private fun formatTechnicalDetail(chain: List<Throwable>, secretToRedact: String?): String {
    if (chain.isEmpty()) return "Unknown error"
    val primary = chain.first()
    val leaf = chain.last()
    val chosen = if (leaf !== primary && !leaf.message.isNullOrBlank()) leaf else primary
    val className = chosen.javaClass.simpleName.ifEmpty { chosen.javaClass.name }
    val rawMessage = chosen.message?.replace('\n', ' ')?.replace('\r', ' ')?.trim().orEmpty()
    val combined = if (rawMessage.isNotEmpty()) "$className: $rawMessage" else className
    val redacted = if (!secretToRedact.isNullOrEmpty()) {
      combined.replace(secretToRedact, "[gizli]")
    } else {
      combined
    }
    return redacted.take(220)
  }
}
