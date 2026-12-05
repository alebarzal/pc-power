package com.pcpower.app.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Estado y órdenes por internet sin VPN, a través del broker MQTT público al que
 * se conecta el agente (ver pcpower_agent.py):
 *  - pcpower/<canal>/estado: mensaje retenido que publica el agente; el broker lo
 *    cambia a {"online": false} si el PC se desconecta.
 *  - pcpower/<canal>/orden: órdenes firmadas con HMAC-SHA256 del token.
 */
object CloudClient {
    private val json = Json { ignoreUnknownKeys = true }
    private val random = SecureRandom()

    @Serializable
    private data class CloudState(
        val online: Boolean = false,
        val hostname: String = "",
        val version: String = "",
        /** Instante de arranque de Windows (segundos Unix). */
        val boot: Long = 0,
    )

    /** Qué dice la nube del PC. */
    sealed interface State {
        data class Online(val status: AgentStatus) : State
        data object Offline : State
        /** Sin respuesta del broker o sin mensaje (agente sin nube): no se sabe. */
        data object Unknown : State
    }

    fun stateTopic(channel: String) = "pcpower/$channel/estado"
    fun orderTopic(channel: String) = "pcpower/$channel/orden"

    suspend fun state(broker: String, port: Int, channel: String): State = withContext(Dispatchers.IO) {
        when (val r = MqttLite.readRetained(broker, port, stateTopic(channel))) {
            is MqttLite.Read.Message -> {
                val st = runCatching { json.decodeFromString(CloudState.serializer(), r.payload) }.getOrNull()
                when {
                    st == null -> State.Unknown
                    !st.online -> State.Offline
                    else -> State.Online(
                        AgentStatus(
                            online = true,
                            hostname = st.hostname,
                            uptime = if (st.boot > 0) formatUptime(System.currentTimeMillis() / 1000 - st.boot) else "",
                            version = st.version,
                        )
                    )
                }
            }
            else -> State.Unknown
        }
    }

    /** Manda una orden firmada (shutdown, sleep, hibernate, cancel). true si el broker la aceptó. */
    suspend fun sendOrder(broker: String, port: Int, channel: String, token: String, action: String): Boolean =
        withContext(Dispatchers.IO) {
            val ts = System.currentTimeMillis() / 1000
            val nonce = (1..16).map { "0123456789abcdef"[random.nextInt(16)] }.joinToString("")
            val sig = sign(token, action, ts, nonce)
            val body = """{"action":"$action","ts":$ts,"nonce":"$nonce","sig":"$sig"}"""
            MqttLite.publish(broker, port, orderTopic(channel), body)
        }

    /** HMAC-SHA256 en hexadecimal de "accion|ts|nonce" (igual que firmar_orden del agente). */
    fun sign(token: String, action: String, ts: Long, nonce: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal("$action|$ts|$nonce".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /** Igual que tiempo_encendido() del agente: "2 d 3 h", "4 h 12 min", "7 min". */
    fun formatUptime(seconds: Long): String {
        val s = seconds.coerceAtLeast(0)
        val days = s / 86400
        val hours = (s % 86400) / 3600
        val minutes = (s % 3600) / 60
        return when {
            days > 0 -> "$days d $hours h"
            hours > 0 -> "$hours h $minutes min"
            else -> "$minutes min"
        }
    }
}
