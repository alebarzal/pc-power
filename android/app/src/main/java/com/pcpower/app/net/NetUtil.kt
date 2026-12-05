package com.pcpower.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

object NetUtil {

    /**
     * ¿Se puede hablar HTTP en claro con este host? Solo direcciones privadas,
     * de Tailscale (100.64.0.0/10), locales o de enlace. Así nunca mandamos el
     * token sin cifrar a Internet aunque alguien escriba mal una dirección.
     */
    fun isPrivateAddress(addr: InetAddress): Boolean {
        if (addr.isSiteLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress) return true
        val b = addr.address
        return when (addr) {
            is Inet4Address -> (b[0].toInt() and 0xFF) == 100 && (b[1].toInt() and 0xC0) == 64 // 100.64/10
            is Inet6Address -> (b[0].toInt() and 0xFE) == 0xFC // fc00::/7 (ULA, Tailscale IPv6)
            else -> false
        }
    }

    /** ¿Estamos en una red local (Wi-Fi o cable), donde el WoL tiene sentido? */
    fun isOnLocalNetwork(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /**
     * ¿Está el móvil en la misma subred que el PC? Distingue el Wi-Fi de casa de
     * otro Wi-Fi cualquiera (cafetería, trabajo…), donde el WoL no llega.
     * Si no se puede saber (sin IPv4 en la red activa), se supone que sí.
     */
    fun isOnPcSubnet(context: Context, pcIp: String): Boolean {
        val ip = ipv4ToInt(pcIp) ?: return true
        return runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
            val lp = cm.getLinkProperties(cm.activeNetwork) ?: return true
            val v4 = lp.linkAddresses.filter { it.address is Inet4Address }
            if (v4.isEmpty()) return true
            v4.any { la ->
                val own = ipv4ToInt(la.address.hostAddress ?: "") ?: return@any false
                val mask = if (la.prefixLength == 0) 0 else (-1 shl (32 - la.prefixLength))
                (own and mask) == (ip and mask)
            }
        }.getOrDefault(true)
    }

    private fun ipv4ToInt(ip: String): Int? {
        val parts = ip.trim().split(".")
        if (parts.size != 4) return null
        var n = 0
        for (p in parts) {
            val v = p.toIntOrNull() ?: return null
            if (v !in 0..255) return null
            n = (n shl 8) or v
        }
        return n
    }

    private fun intToIpv4(n: Int) = listOf(24, 16, 8, 0).joinToString(".") { ((n ushr it) and 0xFF).toString() }

    fun isValidIpv4(ip: String) = ipv4ToInt(ip) != null

    /**
     * Dirección de broadcast para la IP del PC. Si el móvil está en la misma red
     * usa su máscara real; si no, supone /24 (lo normal en casa).
     */
    fun broadcastFor(context: Context, pcIp: String): String {
        val ip = ipv4ToInt(pcIp) ?: return ""
        var prefix = 24
        runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val lp = cm?.getLinkProperties(cm.activeNetwork)
            lp?.linkAddresses?.forEach { la ->
                val a = la.address
                if (a is Inet4Address) {
                    val own = ipv4ToInt(a.hostAddress ?: "") ?: return@forEach
                    val mask = if (la.prefixLength == 0) 0 else (-1 shl (32 - la.prefixLength))
                    if ((own and mask) == (ip and mask)) prefix = la.prefixLength
                }
            }
        }
        val mask = if (prefix == 0) 0 else (-1 shl (32 - prefix))
        return intToIpv4(ip or mask.inv())
    }

    /** "host", "host:puerto" o "[ipv6]:puerto" → par (host, puerto). */
    fun splitHostPort(value: String, defaultPort: Int): Pair<String, Int> {
        val v = value.trim().removePrefix("http://").trimEnd('/')
        if (v.startsWith("[")) {
            val end = v.indexOf(']')
            val host = v.substring(1, end)
            val port = v.substring(end + 1).removePrefix(":").toIntOrNull() ?: defaultPort
            return host to port
        }
        val i = v.lastIndexOf(':')
        return if (i > 0 && v.count { it == ':' } == 1) {
            v.substring(0, i) to (v.substring(i + 1).toIntOrNull() ?: defaultPort)
        } else v to defaultPort
    }
}
