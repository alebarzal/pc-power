package com.pcpower.app.net

import com.pcpower.app.data.PcConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

class CloudClientTest {

    @Test
    fun firmaIgualQueElAgente() {
        // Mismo vector que test_firma_compatible_con_la_app en agent/test_agent.py
        // (calculado con: printf 'shutdown|1700000000|0123456789abcdef' | openssl dgst -sha256 -hmac token-de-prueba).
        assertEquals(
            "1115907808566a3ee07a8959c9b860e6e59025166d11c97585dd80ab914b7d2b",
            CloudClient.sign("token-de-prueba", "shutdown", 1700000000, "0123456789abcdef"),
        )
    }

    @Test
    fun tiempoEncendidoComoElAgente() {
        assertEquals("0 min", CloudClient.formatUptime(30))
        assertEquals("7 min", CloudClient.formatUptime(7 * 60 + 5))
        assertEquals("4 h 12 min", CloudClient.formatUptime(4 * 3600 + 12 * 60))
        assertEquals("2 d 3 h", CloudClient.formatUptime(2 * 86400 + 3 * 3600 + 59))
    }

    /**
     * Prueba real contra el broker público (necesita internet; si no hay, se omite):
     * TLS con comprobación del nombre, mensaje retenido y confirmación QoS 1.
     */
    @Test
    fun brokerReal() = runBlocking {
        val broker = PcConfig.DEFAULT_BROKER
        val port = PcConfig.DEFAULT_BROKER_PORT
        val channel = "test-" + UUID.randomUUID().toString().replace("-", "")
        val topic = CloudClient.stateTopic(channel)

        val empty = MqttLite.readRetained(broker, port, topic)
        assumeTrue("Sin conexión con el broker: se omite", empty != MqttLite.Read.Unreachable)
        assertEquals(MqttLite.Read.Empty, empty)
        assertEquals(CloudClient.State.Unknown, CloudClient.state(broker, port, channel))

        val boot = System.currentTimeMillis() / 1000 - 3 * 3600 - 5 * 60
        val online = """{"online":true,"hostname":"PC-PRUEBA","version":"1.1.0","boot":$boot}"""
        assertTrue(MqttLite.publish(broker, port, topic, online, retain = true))
        val st = CloudClient.state(broker, port, channel)
        assertTrue("Estado: $st", st is CloudClient.State.Online)
        st as CloudClient.State.Online
        assertEquals("PC-PRUEBA", st.status.hostname)
        assertEquals("1.1.0", st.status.version)
        assertEquals("3 h 5 min", st.status.uptime)

        assertTrue(MqttLite.publish(broker, port, topic, """{"online":false}""", retain = true))
        assertEquals(CloudClient.State.Offline, CloudClient.state(broker, port, channel))

        assertTrue(CloudClient.sendOrder(broker, port, channel, "token", "shutdown"))

        // Limpiar: un retenido vacío borra el mensaje del broker.
        MqttLite.publish(broker, port, topic, "", retain = true)
        Unit
    }
}
