package com.jarvis.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FremdaufnahmeTest {
    @Test
    fun nurEigeneSitzungIstKeineFremdeAufnahme() {
        assertFalse(Fremdaufnahme.fremd(listOf(42), 42))
        assertFalse(Fremdaufnahme.fremd(emptyList(), 42))
    }

    @Test
    fun andereSitzungIstFremd() {
        assertTrue(Fremdaufnahme.fremd(listOf(42, 77), 42))
        assertTrue(Fremdaufnahme.fremd(listOf(77), -1))
    }

    @Test
    fun pausiertSolangeFremdeAufnahmeLaeuft() {
        assertTrue(Fremdaufnahme.sollPausieren(seit = 1_000, jetzt = 5_000, ignorierBis = 0))
    }

    @Test
    fun ohneFremdeAufnahmeKeinePause() {
        assertFalse(Fremdaufnahme.sollPausieren(seit = 0, jetzt = 5_000, ignorierBis = 0))
    }

    @Test
    fun nachHoechstdauerKeinePauseMehr() {
        val seit = 1_000L
        assertFalse(Fremdaufnahme.sollPausieren(seit, seit + Fremdaufnahme.MAX_PAUSE_MS, 0))
    }

    @Test
    fun waehrendDerSperreKeinePause() {
        assertFalse(Fremdaufnahme.sollPausieren(seit = 1_000, jetzt = 5_000, ignorierBis = 9_000))
    }
}
