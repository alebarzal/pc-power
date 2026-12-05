package com.pcpower.app.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

@Serializable
data class AgentStatus(
    val online: Boolean = true,
    val hostname: String = "",
    val uptime: String = "",
    val version: String = "",
)

/** Resultado de una petición al agente. */
sealed interface AgentResult {
    data object Ok : AgentResult
    data object Unauthorized : AgentResult
    data object Unreachable : AgentResult
    data class Refused(val reason: String) : AgentResult
}

/** Cliente HTTP mínimo (HttpURLConnection, sin dependencias) para el agente de Windows. */
object AgentClient {
    private val json = Json { ignoreUnknownKeys = true }

    private fun url(host: String, port: Int, path: String): URL {
        val addr = InetAddress.getByName(host) // puede tardar si es un nombre (Tailscale MagicDNS)
        require(NetUtil.isPrivateAddress(addr)) { "Solo se permiten direcciones de tu red o de Tailscale" }
        val h = addr.hostAddress ?: host
        val literal = if (h.contains(':')) "[${h.substringBefore('%')}]" else h
        return URL("http://$literal:$port$path")
    }

    /** GET /status. null si no responde en [timeoutMs]. */
    suspend fun status(host: String, port: Int, timeoutMs: Int = 2000): AgentStatus? =
        withContext(Dispatchers.IO) {
            if (host.isBlank()) return@withContext null
            runCatching {
                val conn = url(host, port, "/status").openConnection() as HttpURLConnection
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.useCaches = false
                try {
                    if (conn.responseCode != 200) return@runCatching null
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    json.decodeFromString(AgentStatus.serializer(), body)
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        }

    /** POST autenticado con "Authorization: Bearer <token>". */
    suspend fun post(
        host: String,
        port: Int,
        path: String,
        token: String,
        body: String? = null,
        timeoutMs: Int = 4000,
    ): AgentResult = withContext(Dispatchers.IO) {
        try {
            val conn = url(host, port, path).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.doOutput = true
            val bytes = (body ?: "{}").toByteArray()
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setFixedLengthStreamingMode(bytes.size)
            try {
                conn.outputStream.use { it.write(bytes) }
                when (conn.responseCode) {
                    in 200..299 -> AgentResult.Ok
                    401, 403 -> AgentResult.Unauthorized
                    else -> AgentResult.Refused("Código ${conn.responseCode}")
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: IllegalArgumentException) {
            AgentResult.Refused(e.message ?: "Dirección no permitida")
        } catch (e: Exception) {
            AgentResult.Unreachable
        }
    }
}
