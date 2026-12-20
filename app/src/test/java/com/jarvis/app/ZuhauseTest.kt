package com.jarvis.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Nur zu Hause lauschen" (v0.62): Entfernung und Entscheidung. */
class ZuhauseTest {
    // Berlin Alexanderplatz ca. 52.5219 N, 13.4132 E
    private val lat = 52.5219
    private val lon = 13.4132

    @Test fun entfernungGleicherPunktIstNull() {
        assertEquals(0.0, Zuhause.entfernungMeter(lat, lon, lat, lon), 0.01)
    }

    @Test fun einGradBreiteSindEtwa111Kilometer() {
        assertEquals(111_195.0, Zuhause.entfernungMeter(52.0, 13.0, 53.0, 13.0), 300.0)
    }

    @Test fun hundertMeterNordenSindZuhause() {
        // 0,0009 Grad Breite ~ 100 m
        assertEquals(Zuhause.Lage.ZUHAUSE, Zuhause.bewerte(lat + 0.0009, lon, 20f, lat, lon))
    }

    @Test fun fuenfhundertMeterSindWeg() {
        assertEquals(Zuhause.Lage.WEG, Zuhause.bewerte(lat + 0.0045, lon, 20f, lat, lon))
    }

    @Test fun ungenauerFixIstUnbekannt() {
        assertEquals(Zuhause.Lage.UNBEKANNT, Zuhause.bewerte(lat + 0.0045, lon, 1500f, lat, lon))
    }

    @Test fun eineMessungWegPausiertNochNicht() {
        val (p, n) = Zuhause.entscheide(false, 0, Zuhause.Lage.WEG)
        assertFalse(p)
        assertEquals(1, n)
    }

    @Test fun zweiMessungenWegPausieren() {
        val (p1, n1) = Zuhause.entscheide(false, 0, Zuhause.Lage.WEG)
        val (p2, n2) = Zuhause.entscheide(p1, n1, Zuhause.Lage.WEG)
        assertTrue(p2)
        assertEquals(2, n2)
    }

    @Test fun zuhauseHebtDiePauseAufUndZaehltNeu() {
        val (p, n) = Zuhause.entscheide(true, 5, Zuhause.Lage.ZUHAUSE)
        assertFalse(p)
        assertEquals(0, n)
    }

    @Test fun zwischendurchZuhauseSetztDenZaehlerZurueck() {
        val (_, n1) = Zuhause.entscheide(false, 0, Zuhause.Lage.WEG)
        val (_, n2) = Zuhause.entscheide(false, n1, Zuhause.Lage.ZUHAUSE)
        val (p3, n3) = Zuhause.entscheide(false, n2, Zuhause.Lage.WEG)
        assertFalse(p3)
        assertEquals(1, n3)
    }

    @Test fun unbekanntAendertNichts() {
        assertEquals(true to 3, Zuhause.entscheide(true, 3, Zuhause.Lage.UNBEKANNT))
        assertEquals(false to 0, Zuhause.entscheide(false, 0, Zuhause.Lage.UNBEKANNT))
    }

    @Test fun entfernungstext() {
        assertEquals("480 m", Zuhause.entfernungText(483.0))
        assertEquals("1,2 km".replace(',', '.'), Zuhause.entfernungText(1234.0).replace(',', '.'))
    }
}
