package com.jarvis.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Prueft die reine Rechenlogik der Mikrofon-Verstaerkung (v0.51). */
class MikrofonVerstaerkungTest {

    @Test
    fun faktorEinsLaesstBlockUnveraendert() {
        val block = shortArrayOf(0, 100, -100, 32767, -32768)
        val kopie = block.copyOf()
        Mikrofon.verstaerke(block, 1.0f)
        assertArrayEquals(kopie, block)
    }

    @Test
    fun verstaerktUndRundet() {
        val block = shortArrayOf(100, -100, 3)
        Mikrofon.verstaerke(block, 2.5f)
        assertArrayEquals(shortArrayOf(250, -250, 8), block)
    }

    @Test
    fun begrenztStattUeberzulaufen() {
        val block = shortArrayOf(20000, -20000)
        Mikrofon.verstaerke(block, 8.0f)
        assertArrayEquals(shortArrayOf(Short.MAX_VALUE, Short.MIN_VALUE), block)
    }

    @Test
    fun nurAngegebeneAnzahlWirdBearbeitet() {
        val block = shortArrayOf(10, 10, 10)
        Mikrofon.verstaerke(block, 2.0f, 2)
        assertArrayEquals(shortArrayOf(20, 20, 10), block)
    }

    @Test
    fun faktorWirdBegrenzt() {
        assertEquals(1.0f, Mikrofon.begrenze(0.2f), 0f)
        assertEquals(1.0f, Mikrofon.begrenze(-3f), 0f)
        assertEquals(1.0f, Mikrofon.begrenze(Float.NaN), 0f)
        assertEquals(8.0f, Mikrofon.begrenze(50f), 0f)
    }

    @Test
    fun reglerStellungUndFaktorSindUmkehrbar() {
        assertEquals(14, Mikrofon.maxStellung())
        assertEquals(1.0f, Mikrofon.stellungZuFaktor(0), 0f)
        assertEquals(8.0f, Mikrofon.stellungZuFaktor(14), 0f)
        assertEquals(8.0f, Mikrofon.stellungZuFaktor(99), 0f)
        for (st in 0..14) {
            assertEquals(st, Mikrofon.faktorZuStellung(Mikrofon.stellungZuFaktor(st)))
        }
    }

    @Test
    fun faktorTextMitDeutschemKomma() {
        assertEquals("×2,5", Mikrofon.faktorText(2.5f))
        assertEquals("×1,0", Mikrofon.faktorText(1.0f))
    }
}
