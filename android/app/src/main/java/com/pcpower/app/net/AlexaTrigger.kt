package com.pcpower.app.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Lanza una rutina de Alexa abriendo el enlace de un disparador (por ejemplo, la
 * skill «URL Routine Trigger» de Virtual Smart Home). La rutina enciende el PC
 * desde el Echo de casa, que manda el Wake-on-LAN dentro de la red.
 *
 * El enlace lleva un token secreto, así que solo se acepta por HTTPS.
 */
object AlexaTrigger {

    /** ¿Es un enlace aceptable? Solo https:// con host. */
    fun isValidUrl(url: String): Boolean = runCatching {
        val u = URL(url.trim())
        u.protocol == "https" && !u.host.isNullOrBlank()
    }.getOrDefault(false)

    /** Abre el enlace. true si el servicio respondió con un código 2xx. */
    suspend fun fire(url: String, timeoutMs: Int = 10_000): Boolean = withContext(Dispatchers.IO) {
        if (!isValidUrl(url)) return@withContext false
        runCatching {
            val conn = URL(url.trim()).openConnection() as HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.useCaches = false
            conn.instanceFollowRedirects = true
            try {
                val code = conn.responseCode
                // Leer (y descartar) la respuesta para cerrar bien la conexión.
                runCatching { conn.inputStream.use { it.readBytes() } }
                code in 200..299
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)
    }
}
