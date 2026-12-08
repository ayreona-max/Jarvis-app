package com.jarvis.app

import com.jarvis.app.GesichtLogik.Bild
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GesichtLogikTest {

    @Test fun mundFolgtDemPegel() {
        assertEquals(Bild.ZU, GesichtLogik.mundBild(0f))
        assertEquals(Bild.SPALT, GesichtLogik.mundBild(0.12f))
        assertEquals(Bild.HALB, GesichtLogik.mundBild(0.40f))
        assertEquals(Bild.WEIT, GesichtLogik.mundBild(0.70f))
        assertEquals(Bild.WEIT, GesichtLogik.mundBild(1f))
    }

    @Test fun zustandWaehltBild() {
        assertEquals(Bild.ZU, GesichtLogik.bildFuer(HudZustand.RUHT, 0f, false))
        assertEquals(Bild.AUGEN_ZU, GesichtLogik.bildFuer(HudZustand.RUHT, 0f, true))
        assertEquals(Bild.HOERT, GesichtLogik.bildFuer(HudZustand.HOERT_ZU, 0.9f, true))
        assertEquals(Bild.DENKT, GesichtLogik.bildFuer(HudZustand.DENKT_NACH, 0.9f, false))
        assertEquals(Bild.WEIT, GesichtLogik.bildFuer(HudZustand.ANTWORTET, 0.9f, true))
        assertEquals(Bild.AUGEN_ZU, GesichtLogik.bildFuer(HudZustand.ANTWORTET, 0.05f, true))
        assertEquals(Bild.ZU, GesichtLogik.bildFuer(HudZustand.ANTWORTET, 0.05f, false))
    }

    @Test fun mindestabstandZwischenWechseln() {
        assertFalse(GesichtLogik.darfWechseln(1000L, 1059L))
        assertTrue(GesichtLogik.darfWechseln(1000L, 1060L))
    }

    @Test fun blinzelPauseLiegtZwischen2_8Und6Sekunden() {
        assertEquals(2800L, GesichtLogik.blinzelPauseMs(0f))
        assertEquals(6000L, GesichtLogik.blinzelPauseMs(1f))
        assertEquals(6000L, GesichtLogik.blinzelPauseMs(5f))
    }

    @Test fun glaettungSchnellAufLangsamZu() {
        assertEquals(0.8f, GesichtLogik.glaette(0.2f, 0.8f), 0.0001f)
        assertEquals(0.75f, GesichtLogik.glaette(1f, 0f), 0.0001f)
    }

    @Test fun simulierterPegelBleibtImBereich() {
        for (t in 0L..20000L step 37L) {
            val p = GesichtLogik.simulierterPegel(t)
            assertTrue(p in 0f..1f)
        }
    }

    @Test fun pegelAusWelle() {
        assertEquals(0f, GesichtLogik.pegelAusWelle(ByteArray(0)), 0f)
        assertEquals(0f, GesichtLogik.pegelAusWelle(ByteArray(64) { 128.toByte() }), 0.0001f)
        // volle Aussteuerung -> auf 1 begrenzt
        val laut = ByteArray(64) { i -> (if (i % 2 == 0) 255 else 0).toByte() }
        assertEquals(1f, GesichtLogik.pegelAusWelle(laut), 0.0001f)
    }
}
