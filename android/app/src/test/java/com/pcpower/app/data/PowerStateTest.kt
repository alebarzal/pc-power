package com.pcpower.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PowerStateTest {
    private val starting = PowerState(transition = Transition.STARTING, bootStart = 1_000_000)

    @Test
    fun sinMedicionesNoHayTemporizador() {
        assertNull(starting.bootAvgMs)
        assertNull(starting.bootProgress(1_010_000))
        assertNull(starting.bootRemainingS(1_010_000))
    }

    @Test
    fun mediaDeLasCincoUltimas() {
        val s = starting.copy(bootTimes = listOf(90_000, 20_000, 20_000, 30_000, 40_000, 40_000))
        assertEquals(30_000L, s.bootAvgMs)
    }

    @Test
    fun progresoYSegundosRestantes() {
        val s = starting.copy(bootTimes = listOf(40_000))
        assertEquals(0.25f, s.bootProgress(1_010_000)!!, 0.001f)
        assertEquals(30L, s.bootRemainingS(1_010_000))
        assertEquals(1.5f, s.bootProgress(1_060_000)!!, 0.001f)
        assertEquals(0L, s.bootRemainingS(1_060_000))
    }

    @Test
    fun sinBootStartNoSeMide() {
        val s = starting.copy(bootStart = 0, bootTimes = listOf(40_000))
        assertNull(s.bootProgress(1_010_000))
        assertNull(PowerState(bootTimes = listOf(40_000)).bootRemainingS())
    }

    @Test
    fun formato() {
        assertEquals("25 s", formatSeconds(25))
        assertEquals("1 min", formatSeconds(60))
        assertEquals("1 min 10 s", formatSeconds(70))
    }
}
