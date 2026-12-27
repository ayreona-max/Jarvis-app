package com.jarvis.app

import org.junit.Assert.assertEquals
import org.junit.Test

class MeldungsZaehlerTest {
    private fun e(app: String, zaehlt: Boolean = true, kopf: Boolean = false) = MeldungsZaehler.Eintrag(app, zaehlt, kopf)

    @Test
    fun kopfzeileZaehltNurAllein() = assertEquals(
        mapOf("a" to 2, "b" to 1),
        MeldungsZaehler.zaehle(listOf(e("a", kopf = true), e("a"), e("a"), e("b", kopf = true), e("c", zaehlt = false)))
    )
}
