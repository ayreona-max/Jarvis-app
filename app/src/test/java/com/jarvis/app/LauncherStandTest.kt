package com.jarvis.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class LauncherStandTest {
    @After fun zurueck() = LauncherStand.setze(LauncherStand.RUHE)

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
