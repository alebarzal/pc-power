package com.pcpower.app.power

import com.pcpower.app.data.OffAction
import com.pcpower.app.data.PcConfig
import com.pcpower.app.data.PowerState
import com.pcpower.app.data.PowerState.Timer
import com.pcpower.app.data.Transition
import com.pcpower.app.power.PowerNotifier.Event
import com.pcpower.app.widget.PowerWidget
import com.pcpower.app.widget.PowerWidget.WidgetVisual
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifyTest {
    private val t0 = 1_000_000L
    private val starting = PowerState(transition = Transition.STARTING, timerStart = t0, timerKey = Timer.ON)

    @Test
    fun avisaAlEncenderseConLoQueHaTardado() {
        val n = starting.copy(transition = Transition.NONE, timerStart = 0, timerKey = "")
        assertEquals(Event.Done(true, 48_000), PowerController.eventFor(starting, n, online = true, now = t0 + 48_000))
    }

    @Test
    fun avisaAlApagarseYAlFallar() {
        val stopping = PowerState(transition = Transition.STOPPING, timerStart = t0, timerKey = Timer.OFF_CLOUD)
        val n = stopping.copy(transition = Transition.NONE)
        assertEquals(Event.Done(false, 20_000), PowerController.eventFor(stopping, n, online = false, now = t0 + 20_000))
        assertEquals(Event.Failed(false), PowerController.eventFor(stopping, n, online = true, now = t0 + 91_000))
    }

    @Test
    fun avisaSiLlegaTardeTrasElFallo() {
        val failed = starting.copy(transition = Transition.NONE, error = "No se ha podido encender")
        val n = failed.copy(timerStart = 0, timerKey = "", error = null)
        assertEquals(Event.Done(true, 110_000), PowerController.eventFor(failed, n, online = true, now = t0 + 110_000))
    }

    @Test
    fun noAvisaSinCambios() {
        assertNull(PowerController.eventFor(starting, starting, online = false, now = t0 + 10_000))
        val idle = PowerState(online = true)
        assertNull(PowerController.eventFor(idle, idle, online = true, now = t0))
    }

    @Test
    fun sigueMirandoTrasDarloPorFallido() {
        val failed = starting.copy(transition = Transition.NONE, error = "No se ha podido encender")
        assertTrue(PowerController.keepWatching(failed))
        assertTrue(PowerController.keepWatching(starting))
        assertTrue(!PowerController.keepWatching(failed.copy(timerStart = 0, timerKey = "")))
    }

    @Test
    fun trasLanzarAlexaElPlazoEsElDeAlexa() {
        assertEquals(PowerController.TIMEOUT_ALEXA_MS, PowerController.timeoutFor(starting.copy(alexaFired = true)))
        assertEquals(PowerController.TIMEOUT_ALEXA_MS, PowerController.timeoutFor(starting.copy(timerKey = Timer.ON_ALEXA)))
    }

    @Test
    fun unPcLentoTieneMasPlazo() {
        val slow = starting.copy(durations = mapOf(Timer.ON to listOf(70_000L, 70_000L, 70_000L)))
        assertEquals(140_000L, PowerController.timeoutFor(slow))
        assertEquals(PowerController.TIMEOUT_MS, PowerController.timeoutFor(starting.copy(durations = mapOf(Timer.ON to listOf(30_000L)))))
    }

    @Test
    fun textos() {
        assertEquals("PC encendido" to "Ha tardado 48 s",
            PowerNotifier.texts(Event.Done(true, 48_000), "PC", OffAction.SHUTDOWN, false))
        assertEquals("PC suspendido" to "Listo",
            PowerNotifier.texts(Event.Done(false, null), "PC", OffAction.SLEEP, false))
        val (t, x) = PowerNotifier.texts(Event.Failed(true), "PC", OffAction.SHUTDOWN, true)
        assertEquals("No se ha podido encender PC", t)
        assertTrue(x.startsWith("Sigo atento"))
    }

    @Test
    fun etiquetasDelIconoCaben() {
        val w = PowerWidget()
        val cfg = PcConfig(ip = "192.168.1.200", mac = "AA:BB:CC:DD:EE:FF", token = "t")
        val st = PowerState(online = false, away = true, error = "x")
        for (v in WidgetVisual.entries) for (left in listOf(null, 0L, 35L)) for (off in OffAction.entries) {
            for (s in listOf(st, st.copy(error = null), st.copy(error = null, away = false), st.copy(online = true, error = null))) {
                val l = w.iconLabel(v, cfg.copy(offAction = off), s, left)
                assertTrue("'$l' es demasiado largo", l.length <= 9)
            }
        }
    }
}
