package com.pcpower.app.net

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.SecureRandom
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Cliente MQTT 3.1.1 mínimo sobre TLS, sin dependencias: solo lo que necesita
 * la app (leer un mensaje retenido y publicar uno). Cada operación abre y
 * cierra su propia conexión.
 */
object MqttLite {

    /** Resultado de leer un tema con mensaje retenido. */
    sealed interface Read {
        data class Message(val payload: String) : Read
        /** El broker respondió pero el tema no tiene mensaje retenido. */
        data object Empty : Read
        /** No se pudo hablar con el broker (sin internet, caído…). */
        data object Unreachable : Read
    }

    private const val CONNECT = 0x10
    private const val CONNACK = 0x20
    private const val PUBLISH = 0x30
    private const val PUBACK = 0x40
    private const val SUBSCRIBE = 0x82 // tipo 8 con los flags obligatorios 0010
    private const val SUBACK = 0x90
    private const val DISCONNECT = 0xE0

    private val random = SecureRandom()

    /** Lee el mensaje retenido de [topic]. Tras la suscripción espera [retainWaitMs]. */
    fun readRetained(host: String, port: Int, topic: String, timeoutMs: Int = 5000, retainWaitMs: Int = 1500): Read =
        try {
            open(host, port, timeoutMs).use { s -> readRetainedOn(s, topic, retainWaitMs) }
        } catch (e: Exception) {
            Read.Unreachable
        }

    private fun readRetainedOn(s: SSLSocket, topic: String, retainWaitMs: Int): Read {
        val out = s.outputStream
        val input = DataInputStream(s.inputStream.buffered())
        connect(out, input)
        send(out, SUBSCRIBE, u16(1) + str(topic) + byteArrayOf(0))
        var subscribed = false
        while (true) {
            val (header, body) = try {
                readPacket(input)
            } catch (e: SocketTimeoutException) {
                // Suscritos y sin nada que leer: el tema no tiene mensaje retenido.
                if (subscribed) return Read.Empty else throw e
            }
            when (header and 0xF0) {
                SUBACK -> { subscribed = true; s.soTimeout = retainWaitMs }
                PUBLISH -> {
                    val (t, payload) = parsePublish(header, body)
                    if (t == topic) {
                        runCatching { send(out, DISCONNECT, ByteArray(0)) }
                        return Read.Message(payload)
                    }
                }
            }
        }
    }

    /** Publica [payload] en [topic] con QoS 1 (espera la confirmación del broker). */
    fun publish(
        host: String,
        port: Int,
        topic: String,
        payload: String,
        timeoutMs: Int = 5000,
        retain: Boolean = false,
    ): Boolean =
        try {
            open(host, port, timeoutMs).use { s ->
                val out = s.outputStream
                val input = DataInputStream(s.inputStream.buffered())
                connect(out, input)
                val id = 1 + random.nextInt(0xFFFE)
                send(out, PUBLISH or 0x02 or (if (retain) 0x01 else 0), str(topic) + u16(id) + payload.toByteArray(Charsets.UTF_8))
                while (true) {
                    val (header, body) = readPacket(input)
                    if (header and 0xF0 == PUBACK && body.size >= 2 &&
                        ((body[0].toInt() and 0xFF) shl 8 or (body[1].toInt() and 0xFF)) == id
                    ) break
                }
                runCatching { send(out, DISCONNECT, ByteArray(0)) }
                true
            }
        } catch (e: Exception) {
            false
        }

    // --- Detalles del protocolo ---------------------------------------------

    private fun open(host: String, port: Int, timeoutMs: Int): SSLSocket {
        val s = SSLSocketFactory.getDefault().createSocket() as SSLSocket
        try {
            s.connect(InetSocketAddress(host, port), timeoutMs)
            s.soTimeout = timeoutMs
            // SSLSocket no comprueba el nombre del certificado por sí solo: hay que pedirlo.
            s.sslParameters = s.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            s.startHandshake()
            return s
        } catch (e: Exception) {
            runCatching { s.close() }
            throw e
        }
    }

    private fun connect(out: OutputStream, input: DataInputStream) {
        val clientId = "pcpower-app-" + (1..12).map { "0123456789abcdef"[random.nextInt(16)] }.joinToString("")
        // "MQTT", nivel 4 (3.1.1), sesión limpia, keepalive 30 s.
        send(out, CONNECT, str("MQTT") + byteArrayOf(4, 0x02) + u16(30) + str(clientId))
        val (header, body) = readPacket(input)
        if (header and 0xF0 != CONNACK || body.size < 2 || body[1].toInt() != 0) {
            error("El broker rechazó la conexión")
        }
    }

    private fun send(out: OutputStream, header: Int, body: ByteArray) {
        val packet = ByteArrayOutputStream(body.size + 5)
        packet.write(header)
        var len = body.size
        do {
            var b = len % 128
            len /= 128
            if (len > 0) b = b or 0x80
            packet.write(b)
        } while (len > 0)
        packet.write(body)
        out.write(packet.toByteArray())
        out.flush()
    }

    private fun readPacket(input: DataInputStream): Pair<Int, ByteArray> {
        val header = input.read()
        if (header < 0) throw EOFException()
        var len = 0
        var mult = 1
        while (true) {
            val b = input.readUnsignedByte()
            len += (b and 0x7F) * mult
            if (b and 0x80 == 0) break
            mult *= 128
            if (mult > 128 * 128 * 128) error("Longitud MQTT no válida")
        }
        if (len > 64 * 1024) error("Mensaje MQTT demasiado grande")
        val body = ByteArray(len)
        input.readFully(body)
        return header to body
    }

    /** (tema, contenido) de un PUBLISH. */
    private fun parsePublish(header: Int, body: ByteArray): Pair<String, String> {
        val topicLen = (body[0].toInt() and 0xFF) shl 8 or (body[1].toInt() and 0xFF)
        val topic = String(body, 2, topicLen, Charsets.UTF_8)
        val qos = (header shr 1) and 0x03
        val start = 2 + topicLen + if (qos > 0) 2 else 0
        return topic to String(body, start, body.size - start, Charsets.UTF_8)
    }

    private fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())

    private fun str(s: String): ByteArray {
        val b = s.toByteArray(Charsets.UTF_8)
        return u16(b.size) + b
    }
}
