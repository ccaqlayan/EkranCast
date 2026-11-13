package com.example.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

class NetworkAddressDetector(context: Context) {
  private val appContext = context.applicationContext
  private val connectivityManager =
    appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

  private var registeredCallback: ConnectivityManager.NetworkCallback? = null

  fun detectLocalIpv4(): String? {
    // 1. Check active network LinkProperties first (most accurate for active Wi-Fi/Ethernet)
    runCatching {
      val activeNetwork = connectivityManager.activeNetwork
      val linkProps = activeNetwork?.let { connectivityManager.getLinkProperties(it) }
      val linkIpv4 = linkProps?.linkAddresses
        ?.mapNotNull { it.address as? Inet4Address }
        ?.firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
      if (linkIpv4 != null) {
        return linkIpv4.hostAddress
      }
    }

    // 2. Fallback: Enumerate NetworkInterfaces, prioritizing wlan/eth/ap site-local IPv4
    return runCatching {
      val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
      val candidates = mutableListOf<Pair<Int, String>>()
      for (nif in interfaces) {
        if (!nif.isUp || nif.isLoopback) continue
        val name = nif.name.lowercase()
        // Skip cellular/VPN tunnel interfaces when searching for LAN IP
        if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun")) {
          continue
        }
        val priority = when {
          name.startsWith("wlan") || name.startsWith("wifi") -> 1
          name.startsWith("eth") || name.startsWith("en") -> 2
          name.startsWith("ap") || name.startsWith("swlan") -> 3
          else -> 4
        }
        for (addr in Collections.list(nif.inetAddresses)) {
          if (addr is Inet4Address && !addr.isLoopbackAddress) {
            val host = addr.hostAddress ?: continue
            val score = if (addr.isSiteLocalAddress) priority else priority + 10
            candidates.add(score to host)
          }
        }
      }
      candidates.minByOrNull { it.first }?.second
    }.getOrNull()
  }

  fun startMonitoring(onIpChanged: (String?) -> Unit) {
    stopMonitoring()
    onIpChanged(detectLocalIpv4())
    val callback = object : ConnectivityManager.NetworkCallback() {
      override fun onAvailable(network: Network) {
        onIpChanged(detectLocalIpv4())
      }

      override fun onLost(network: Network) {
        onIpChanged(detectLocalIpv4())
      }

      override fun onLinkPropertiesChanged(
        network: Network,
        linkProperties: android.net.LinkProperties,
      ) {
        onIpChanged(detectLocalIpv4())
      }
    }
    val request = NetworkRequest.Builder()
      .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
      .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
      .build()
    runCatching {
      connectivityManager.registerNetworkCallback(request, callback)
      registeredCallback = callback
    }
  }

  fun stopMonitoring() {
    val cb = registeredCallback ?: return
    runCatching { connectivityManager.unregisterNetworkCallback(cb) }
    registeredCallback = null
  }
}
