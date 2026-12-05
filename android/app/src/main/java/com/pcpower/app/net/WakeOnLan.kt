package com.pcpower.app.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

object WakeOnLan {
    /** Paquete mágico: 6 bytes 0xFF seguidos de la MAC repetida 16 veces. */
    fun magicPacket(mac: String): ByteArray {
        val macBytes = mac.split(':', '-').map { it.toInt(16).toByte() }.toByteArray()
        require(macBytes.size == 6) { "MAC no válida" }
        return ByteArray(6) { 0xFF.toByte() } + (1..16).flatMap { macBytes.toList() }
    }

    /**
     * Envía el paquete por UDP (puertos 9 y 7) a cada destino, tres veces para
     * cubrir pérdidas. Devuelve cuántos envíos salieron bien.
     */
    suspend fun send(mac: String, targets: List<String>): Int = withContext(Dispatchers.IO) {
        val data = magicPacket(mac)
        var ok = 0
        DatagramSocket().use { socket ->
            socket.broadcast = true
            repeat(3) {
                for (target in targets.distinct().filter { it.isNotBlank() }) {
                    val addr = runCatching { InetAddress.getByName(target) }.getOrNull() ?: continue
                    for (port in intArrayOf(9, 7)) {
                        runCatching { socket.send(DatagramPacket(data, data.size, addr, port)); ok++ }
                    }
                }
                delay(120)
            }
        }
        ok
    }
}
