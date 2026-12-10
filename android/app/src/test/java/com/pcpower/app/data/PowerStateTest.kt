package com.pcpower.app.data

import com.pcpower.app.data.PowerState.Timer
import com.pcpower.app.power.PowerController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PowerStateTest {
    private val t0 = 1_000_000L
    private val starting = PowerState(transition = Transition.STARTING, timerStart = t0, timerKey = Timer.ON)

    @Test
    fun sinMedicionesSeUsaLaEstimacion() {
        assertNull(starting.measuredMs())
        assertEquals(50_000L, starting.typicalMs())
        assertEquals(0.2f, starting.timerProgress(t0 + 10_000)!!, 0.001f)
        assertEquals(40L, starting.timerRemainingS(t0 + 10_000))
        // En cuanto hay una medición real, manda ella.
        assertEquals(42_000L, starting.withDuration(Timer.ON, 42_000).typicalMs())
        // Una clave desconocida no tiene temporizador.
        assertNull(starting.copy(timerKey = "otra").timerProgress(t0 + 10_000))
    }

    @Test
    fun medianaDeLasCincoUltimas() {
        // La primera (90 s) ya no entra; de 20, 20, 30, 40, 200 la mediana es 30.
        val s = starting.copy(durations = mapOf(Timer.ON to listOf(90_000, 20_000, 20_000, 30_000, 40_000, 200_000)))
        assertEquals(30_000L, s.typicalMs())
        val par = starting.copy(durations = mapOf(Timer.ON to listOf(20_000, 40_000)))
        assertEquals(30_000L, par.typicalMs())
    }

    @Test
    fun progresoYSegundosRestantes() {
        val s = starting.copy(durations = mapOf(Timer.ON to listOf(40_000)))
        assertEquals(0.25f, s.timerProgress(t0 + 10_000)!!, 0.001f)
        assertEquals(30L, s.timerRemainingS(t0 + 10_000))
        assertEquals(1.5f, s.timerProgress(t0 + 60_000)!!, 0.001f)
        assertEquals(0L, s.timerRemainingS(t0 + 60_000))
    }

    @Test
    fun cadaViaTieneSuPropioTiempo() {
        val durs = mapOf(Timer.ON to listOf(40_000L), Timer.ON_ALEXA to listOf(80_000L), Timer.OFF_CLOUD to listOf(20_000L))
        val alexa = starting.copy(timerKey = Timer.ON_ALEXA, durations = durs)
        assertEquals(70L, alexa.timerRemainingS(t0 + 10_000))
        val off = PowerState(transition = Transition.STOPPING, timerStart = t0, timerKey = Timer.OFF_CLOUD, durations = durs)
        assertEquals(0.5f, off.timerProgress(t0 + 10_000)!!, 0.001f)
    }

    @Test
    fun sinCronometroNoHayTemporizador() {
        val durs = mapOf(Timer.ON to listOf(40_000L))
        assertNull(starting.copy(timerStart = 0, durations = durs).timerProgress(t0 + 10_000))
        assertNull(starting.copy(timerKey = "", durations = durs).timerProgress(t0 + 10_000))
        assertNull(PowerState(durations = durs).timerRemainingS())
    }

    @Test
    fun seAnotaAlLlegar() {
        val done = starting.copy(transition = Transition.NONE)
        val n = PowerController.stopwatch(starting, done, online = true, now = t0 + 45_000)
        assertEquals(listOf(45_000L), n.durations[Timer.ON])
        assertEquals(0L, n.timerStart)
    }

    @Test
    fun seAnotaAunqueSeHayaDadoPorFallido() {
        // Pasó el plazo de 90 s y se mostró el error, pero el PC acabó arrancando a los 110 s.
        val failed = starting.copy(transition = Transition.NONE, error = "No se ha podido encender")
        val n = PowerController.stopwatch(failed, failed, online = true, now = t0 + 110_000)
        assertEquals(listOf(110_000L), n.durations[Timer.ON])
        assertNull(n.error)
    }

    @Test
    fun apagadoSeCronometra() {
        val stopping = PowerState(transition = Transition.STOPPING, timerStart = t0, timerKey = Timer.OFF, online = true)
        val still = PowerController.stopwatch(stopping, stopping, online = true, now = t0 + 5_000)
        assertEquals(t0, still.timerStart)
        val n = PowerController.stopwatch(stopping, stopping.copy(transition = Transition.NONE), online = false, now = t0 + 12_000)
        assertEquals(listOf(12_000L), n.durations[Timer.OFF])
    }

    @Test
    fun yaEncendidoNoCuenta() {
        // Respondió enseguida: el PC ya estaba encendido, no es un arranque.
        val n = PowerController.stopwatch(starting, starting.copy(transition = Transition.NONE), online = true, now = t0 + 3_000)
        assertNull(n.durations[Timer.ON])
        assertEquals(0L, n.timerStart)
    }

    @Test
    fun seAbandonaPasadoElMaximo() {
        val n = PowerController.stopwatch(starting, starting, online = false, now = t0 + PowerController.MAX_MEASURE_MS + 1)
        assertEquals(0L, n.timerStart)
        assertNull(n.durations[Timer.ON])
    }

    @Test
    fun respaldoDeAlexaSeRetrasaSiSueleTardar() {
        assertEquals(30_000L, PowerController.alexaFallbackDelay(PowerState()))
        val lento = PowerState(durations = mapOf(Timer.ON to listOf(50_000L)))
        assertEquals(65_000L, PowerController.alexaFallbackDelay(lento))
        val muyLento = PowerState(durations = mapOf(Timer.ON to listOf(120_000L)))
        assertEquals(75_000L, PowerController.alexaFallbackDelay(muyLento))
    }

    @Test
    fun formato() {
        assertEquals("25 s", formatSeconds(25))
        assertEquals("1 min", formatSeconds(60))
        assertEquals("1 min 10 s", formatSeconds(70))
        assertEquals("Encendiendo…", withCountdown("Encendiendo…", null))
        assertEquals("Apagando… quedan ~12 s", withCountdown("Apagando…", 12))
        assertEquals("Encendiendo… tarda más de lo normal", withCountdown("Encendiendo…", 0))
    }
}
