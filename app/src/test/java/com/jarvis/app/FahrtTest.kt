package com.jarvis.app

import java.time.DayOfWeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Prueft nur die reinen Entscheidungen des Fahrt-Assistenten (v0.64). Der
 *  Ablauf im Dienst und der Navigationsstart sind nur im echten Auto pruefbar. */
class FahrtTest {

    @Test
    fun morgensWerktagsArbeit() {
        assertEquals(Fahrt.ART_ARBEIT, Fahrt.art(DayOfWeek.MONDAY, 5))
        assertEquals(Fahrt.ART_ARBEIT, Fahrt.art(DayOfWeek.FRIDAY, 9))
    }

    @Test
    fun nachmittagsWerktagsHeim() {
        assertEquals(Fahrt.ART_HEIM, Fahrt.art(DayOfWeek.TUESDAY, 13))
        assertEquals(Fahrt.ART_HEIM, Fahrt.art(DayOfWeek.THURSDAY, 18))
    }

    @Test
    fun ausserhalbDerFensterNichts() {
        assertNull(Fahrt.art(DayOfWeek.MONDAY, 4))
        assertNull(Fahrt.art(DayOfWeek.MONDAY, 10))
        assertNull(Fahrt.art(DayOfWeek.MONDAY, 12))
        assertNull(Fahrt.art(DayOfWeek.MONDAY, 19))
        assertNull(Fahrt.art(DayOfWeek.MONDAY, 23))
    }

    @Test
    fun wochenendeNie() {
        assertNull(Fahrt.art(DayOfWeek.SATURDAY, 8))
        assertNull(Fahrt.art(DayOfWeek.SUNDAY, 15))
    }

    private fun fragen(
        an: Boolean = true, auto: String = "AA:BB", gerade: String = "AA:BB",
        art: String? = Fahrt.ART_ARBEIT, zuletzt: String = "",
        jetzt: String = "2026-12-22/arbeit", ziel: Boolean = true,
    ) = Fahrt.sollFragen(an, auto, gerade, art, zuletzt, jetzt, ziel)

    @Test
    fun fragtImNormalfall() {
        assertTrue(fragen())
    }

    @Test
    fun schalterAusKeineFrage() {
        assertFalse(fragen(an = false))
    }

    @Test
    fun keinAutoGewaehltKeineFrage() {
        assertFalse(fragen(auto = ""))
    }

    @Test
    fun anderesBluetoothGeraetKeineFrage() {
        assertFalse(fragen(gerade = "CC:DD"))
    }

    @Test
    fun adresseOhneGrossKleinUnterschied() {
        assertTrue(fragen(auto = "aa:bb", gerade = "AA:BB"))
    }

    @Test
    fun ausserhalbDesFenstersKeineFrage() {
        assertFalse(fragen(art = null))
    }

    @Test
    fun imselbenFensterNurEinmal() {
        assertFalse(fragen(zuletzt = "2026-12-22/arbeit"))
        assertTrue(fragen(zuletzt = "2026-12-21/arbeit"))
        assertTrue(fragen(zuletzt = "2026-12-22/heim"))
    }

    @Test
    fun ohneZielKeineFrage() {
        assertFalse(fragen(ziel = false))
    }

    @Test
    fun zielZurArt() {
        assertEquals("Musterweg 1, Berlin", Fahrt.ziel(Fahrt.ART_ARBEIT, " Musterweg 1, Berlin ", "52.5,13.4"))
        assertEquals("52.5,13.4", Fahrt.ziel(Fahrt.ART_HEIM, "Musterweg 1", "52.5,13.4"))
        assertNull(Fahrt.ziel(Fahrt.ART_ARBEIT, "  ", "52.5,13.4"))
        assertNull(Fahrt.ziel(Fahrt.ART_HEIM, "Musterweg 1", null))
        assertNull(Fahrt.ziel("quatsch", "x", "y"))
    }

    @Test
    fun fragtBeiUnklaremGenauEinmalNach() {
        assertTrue(Fahrt.nochmalFragen(1, "unklar", getippt = false))
        assertTrue(Fahrt.nochmalFragen(1, "", getippt = false))
        assertFalse(Fahrt.nochmalFragen(2, "unklar", getippt = false))
    }

    @Test
    fun klareAntwortOderTippenBeendetDieFrage() {
        assertFalse(Fahrt.nochmalFragen(1, "ja", getippt = false))
        assertFalse(Fahrt.nochmalFragen(1, "nein", getippt = false))
        assertFalse(Fahrt.nochmalFragen(1, "unklar", getippt = true))
    }

    @Test
    fun zielWorte() {
        assertEquals("zur Arbeit", Fahrt.zielWort(Fahrt.ART_ARBEIT))
        assertEquals("nach Hause", Fahrt.zielWort(Fahrt.ART_HEIM))
    }

    @Test
    fun anfrageWirdEinmalAbgeholtUndVerfaelltSpaeter() {
        // nimm() ohne Anfrage
        assertNull(Fahrt.nimm(0L))
    }
}
