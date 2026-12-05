package com.pcpower.app.data

import kotlinx.serialization.Serializable

/** Qué hace el botón al apagar. */
@Serializable
enum class OffAction(val path: String, val label: String, val progress: String) {
    SHUTDOWN("/shutdown", "Apagar", "Apagando…"),
    SLEEP("/sleep", "Suspender", "Suspendiendo…"),
    HIBERNATE("/hibernate", "Hibernar", "Hibernando…"),
}

/** Configuración del PC. Se guarda cifrada (ver ConfigRepository). */
@Serializable
data class PcConfig(
    val name: String = "",
    val mac: String = "",
    val ip: String = "",
    val broadcast: String = "",
    val port: Int = 8765,
    val token: String = "",
    val offAction: OffAction = OffAction.SHUTDOWN,
    /** Dirección del PC fuera de casa (IP 100.x o nombre de Tailscale). Opcional. */
    val remoteHost: String = "",
    /** host:puerto de otro equipo siempre encendido con el agente, que hace de relé WoL. Opcional. */
    val relayHost: String = "",
    val relayToken: String = "",
    /**
     * Enlace secreto (HTTPS) de un disparador de rutina de Alexa (URL Routine Trigger).
     * Fuera de casa, abrirlo lanza una rutina que enciende el PC desde el Echo. Opcional.
     */
    val alexaUrl: String = "",
    /** Igual que [alexaUrl], pero para una rutina que apaga el PC. Opcional. */
    val alexaOffUrl: String = "",
    /**
     * Canal secreto del agente en el broker MQTT (llega con el QR, agente 1.1.0+).
     * Con él la app sabe el estado del PC y lo apaga desde fuera de casa, sin VPN.
     */
    val cloudChannel: String = "",
    val cloudBroker: String = DEFAULT_BROKER,
    val cloudPort: Int = DEFAULT_BROKER_PORT,
) {
    val isConfigured: Boolean get() = ip.isNotBlank() && token.isNotBlank()
    val hasCloud: Boolean get() = cloudChannel.isNotBlank() && cloudBroker.isNotBlank()
    val displayName: String get() = name.ifBlank { "Mi PC" }

    companion object {
        const val DEFAULT_BROKER = "broker.hivemq.com"
        const val DEFAULT_BROKER_PORT = 8883

        private val MAC_RE = Regex("^([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$")

        fun isValidMac(mac: String) = MAC_RE.matches(mac.trim())

        /** "aa-bb-cc-dd-ee-ff" → "AA:BB:CC:DD:EE:FF" */
        fun normalizeMac(mac: String) = mac.trim().replace('-', ':').uppercase()
    }
}
