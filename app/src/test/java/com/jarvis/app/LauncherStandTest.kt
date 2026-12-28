package com.jarvis.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class LauncherStandTest {
    @After fun zurueck() = LauncherStand.setze(LauncherStand.RUHE)

    @Test
    fun lauschenAnzeigeFolgtDemDienst() {
        assertEquals(true, LauncherStand.lauscht(true, nurFuerRuf = false, pausiert = false))
        assertEquals(false, LauncherStand.lauscht(false, nurFuerRuf = false, pausiert = false))
        assertEquals(false, LauncherStand.lauscht(true, nurFuerRuf = true, pausiert = false))
        assertEquals(false, LauncherStand.lauscht(true, nurFuerRuf = false, pausiert = true))
    }

    @Test
    fun kamerabildVerkleinern() {
        assertEquals(1, LauncherStand.teiler(640))
        assertEquals(1, LauncherStand.teiler(1280))
        assertEquals(2, LauncherStand.teiler(1920))
        assertEquals(4, LauncherStand.teiler(3840))
    }

    @Test
    fun mobilfunkBekommtKleinereBilder() {
        for (gross in listOf(true, false)) {
            val funk = LauncherStand.stromWahl(gross, getaktet = true)
            val wlan = LauncherStand.stromWahl(gross, getaktet = false)
            assertEquals(true, funk.breite < wlan.breite && funk.bilder < wlan.bilder)
        }
    }

    @Test
    fun ausHeisstAus() {
        assertEquals(false, WakeWordService.sollEnden(schalterAn = true, nurRuf = false, rufOffen = false))
        assertEquals(true, WakeWordService.sollEnden(schalterAn = false, nurRuf = false, rufOffen = false))
        assertEquals(true, WakeWordService.sollEnden(schalterAn = false, nurRuf = true, rufOffen = false))
        assertEquals(false, WakeWordService.sollEnden(schalterAn = false, nurRuf = true, rufOffen = true))
    }

    @Test
    fun gespraechImDienst() {
        LauncherStand.setze(LauncherStand.HOERT)
        LauncherStand.setze(LauncherStand.DENKT)
        LauncherStand.ton(true)
        assertEquals(LauncherStand.SPRICHT, LauncherStand.zustand)
        LauncherStand.ton(false)   // Luecke zwischen zwei Saetzen
        assertEquals(LauncherStand.DENKT, LauncherStand.zustand)
        LauncherStand.setze(LauncherStand.RUHE)
        assertEquals(LauncherStand.RUHE, LauncherStand.zustand)
    }

    @Test
    fun antwortAusDerAppEndetInRuhe() {
        LauncherStand.ton(true)
        LauncherStand.ton(false)
        assertEquals(LauncherStand.RUHE, LauncherStand.zustand)
        LauncherStand.setze(LauncherStand.HOERT)
        LauncherStand.ton(false)   // ohne laufenden Ton: nichts aendern
        assertEquals(LauncherStand.HOERT, LauncherStand.zustand)
    }
}
