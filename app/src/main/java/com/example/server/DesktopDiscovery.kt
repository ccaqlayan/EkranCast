package com.example.server

import android.content.Context
import android.net.wifi.WifiManager
import com.example.data.AppLog
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * Tahtadaki EkranCast programi tableti agda UDP yayini ile arar (38091). Yalnizca hizlandiricidir: program
 * ayrica 8080'i tarar. Soruya yalnizca kimligi sorulan tablet ya da eslesme bekleyen tablet yanit verir
 * ([DesktopPairing.udpAnswer]); yanitta gizli bilgi yoktur.
 */
object DesktopDiscovery {
  const val UDP_PORT = 38091

  @Volatile
  private var appContext: Context? = null

  @Volatile
  private var thread: Thread? = null

  @Volatile
  private var socket: DatagramSocket? = null

  @Volatile
  private var portProvider: () -> Int = { 8080 }

  fun init(context: Context) {
    appContext = context.applicationContext
  }

  @Synchronized
  fun start(port: () -> Int) {
    portProvider = port
    if (thread?.isAlive == true) return
    val t = Thread({ runLoop() }, "ekrancast-udp")
    t.isDaemon = true
    thread = t
    t.start()
  }

  @Synchronized
  fun stop() {
    val t = thread ?: return
    thread = null
    runCatching { socket?.close() }
    t.interrupt()
  }

  private fun runLoop() {
    val me = Thread.currentThread()
    var lock: WifiManager.MulticastLock? = null
    try {
      val wifi = appContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
      lock = wifi?.createMulticastLock("ekrancast-tahta")?.apply {
        setReferenceCounted(false)
        runCatching { acquire() }
      }
      val s = DatagramSocket(null).apply {
        reuseAddress = true
        broadcast = true
        soTimeout = 1000
        bind(InetSocketAddress(UDP_PORT))
      }
      socket = s
      AppLog.i("masaustu", "UDP $UDP_PORT dinleniyor")
      val buf = ByteArray(2048)
      while (thread === me && !s.isClosed) {
        val packet = DatagramPacket(buf, buf.size)
        try {
          s.receive(packet)
        } catch (_: SocketTimeoutException) {
          continue
        }
        val raw = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
        val answer = DesktopPairing.udpAnswer(raw, portProvider()) ?: continue
        val bytes = answer.toByteArray(Charsets.UTF_8)
        runCatching { s.send(DatagramPacket(bytes, bytes.size, packet.socketAddress)) }
      }
    } catch (t: Throwable) {
      if (thread === me) AppLog.i("masaustu", "UDP dinleyici kapandi: ${t.javaClass.simpleName}")
    } finally {
      runCatching { socket?.close() }
      socket = null
      runCatching { lock?.release() }
    }
  }
}
