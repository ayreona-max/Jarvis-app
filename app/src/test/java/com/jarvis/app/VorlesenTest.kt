package com.jarvis.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Entscheidung, ob eine Meldung automatisch vorgelesen wird (v0.52). */
class VorlesenTest {
    @Test fun wetterMorgensImFensterWirdVorgelesen() {
        assertTrue(Vorlesen.sollVorlesen("wetter_morgen", 5, true))
        assertTrue(Vorlesen.sollVorlesen("wetter_morgen", 10, true))
    }

    @Test fun ausserhalbDesFenstersNicht() {
        assertFalse(Vorlesen.sollVorlesen("wetter_morgen", 4, true))
        assertFalse(Vorlesen.sollVorlesen("wetter_morgen", 11, true))
        assertFalse(Vorlesen.sollVorlesen("wetter_morgen", 22, true))
    }

    @Test fun schalterAusNichts() {
        assertFalse(Vorlesen.sollVorlesen("wetter_morgen", 6, false))
    }

    @Test fun andereArtenNie() {
        assertFalse(Vorlesen.sollVorlesen("wetter", 6, true))
        assertFalse(Vorlesen.sollVorlesen("mail", 6, true))
        assertFalse(Vorlesen.sollVorlesen("termin", 6, true))
    }

    @Test fun begruendungNenntDenGrund() {
        assertEquals("08:30 wird gespielt", Vorlesen.begruendung("wetter_morgen", 8, true, true, "08:30"))
        assertEquals("08:30 kein Ton vom Server", Vorlesen.begruendung("wetter_morgen", 8, true, false, "08:30"))
        assertEquals("12:00 ausserhalb 5-11 Uhr", Vorlesen.begruendung("wetter_morgen", 12, true, true, "12:00"))
        assertEquals("08:30 Schalter aus", Vorlesen.begruendung("wetter_morgen", 8, false, true, "08:30"))
    }
}
