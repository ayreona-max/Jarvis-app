package com.jarvis.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BestaetigungTest {

    @Test
    fun bestaetigtNurOhneWeiterSprechen() {
        assertTrue(Bestaetigung.sollBestaetigen(schalterAn = true, spracheImFenster = false))
        assertFalse(Bestaetigung.sollBestaetigen(schalterAn = true, spracheImFenster = true))
    }

    @Test
    fun schalterAusVerhindertImmer() {
        assertFalse(Bestaetigung.sollBestaetigen(schalterAn = false, spracheImFenster = false))
        assertFalse(Bestaetigung.sollBestaetigen(schalterAn = false, spracheImFenster = true))
    }

    @Test
    fun ausklangVonJarvisZaehltNichtAlsWeitersprechen() {
        // Bloecke 1..3 sind der Ausklang des Weckworts
        for (nr in 1..Bestaetigung.IGNORIERE_BLOECKE) assertFalse("Block $nr", Bestaetigung.imFenster(nr))
    }

    @Test
    fun beobachtungsfensterHatGenauDieVorgeseheneLaenge() {
        val imFenster = (1..20).filter { Bestaetigung.imFenster(it) }
        assertEquals(Bestaetigung.BEOBACHTE_BLOECKE, imFenster.size)
        assertEquals(Bestaetigung.IGNORIERE_BLOECKE + 1, imFenster.first())
        assertEquals(Bestaetigung.IGNORIERE_BLOECKE + Bestaetigung.BEOBACHTE_BLOECKE, imFenster.last())
    }

    @Test
    fun entscheidungFaelltVorDemReinenGrussNachZwoelfHundertMillisekunden() {
        // WECKWORT_ALLEIN_MS = 1200: die Bestaetigung muss davor entschieden sein
        val entscheidungMs = (Bestaetigung.IGNORIERE_BLOECKE + Bestaetigung.BEOBACHTE_BLOECKE) * 80
        assertTrue(entscheidungMs < 1_200)
    }

    @Test
    fun fragtHoechstensEinmalProMinuteNach() {
        assertTrue(Bestaetigung.sollPruefen(0L, 5L))
        assertFalse(Bestaetigung.sollPruefen(1_000L, 60_999L))
        assertTrue(Bestaetigung.sollPruefen(1_000L, 61_000L))
    }
}
