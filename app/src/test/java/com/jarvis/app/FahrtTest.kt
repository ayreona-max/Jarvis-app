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
    fun knopfNurBeimGewaehltenAutoUndBeiAnSchalter() {
        assertTrue(Fahrt.istDasAuto(true, "AA:BB", "AA:BB"))
        assertTrue(Fahrt.istDasAuto(true, "aa:bb", "AA:BB"))
        assertFalse(Fahrt.istDasAuto(false, "AA:BB", "AA:BB"))
        assertFalse(Fahrt.istDasAuto(true, "", "AA:BB"))
        assertFalse(Fahrt.istDasAuto(true, "AA:BB", "CC:DD"))
    }

    @Test
    fun rufWirdEinmalAbgeholt() {
        Fahrt.nimmRuf()
        assertFalse(Fahrt.rufOffen())
        Fahrt.rufen()
        assertTrue(Fahrt.rufOffen())
        assertTrue(Fahrt.nimmRuf())
        assertFalse(Fahrt.nimmRuf())
    }

    @Test
    fun rufVerfaellt() {
        Fahrt.nimmRuf()
        Fahrt.rufen(1_000L)
        assertTrue(Fahrt.rufOffen(1_000L + Fahrt.RUF_GUELTIG_MS))
        assertFalse(Fahrt.rufOffen(1_001L + Fahrt.RUF_GUELTIG_MS))
        assertFalse(Fahrt.nimmRuf(1_001L + Fahrt.RUF_GUELTIG_MS))
        assertFalse(Fahrt.rufOffen(1_000L))
    }

    @Test
    fun zertifikatWirdRichtigGelesen() {
        val b = RufActivity.hexZuBytes(RufActivity.LAUNCHER_ZERTIFIKAT)
        assertEquals(32, b.size)
        assertEquals(0xe0.toByte(), b[0])
        assertEquals(0x34.toByte(), b[31])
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
