package com.jarvis.app

/**
 * Reine Auswahl-Logik fuer das sprechende Gesicht (v0.53) - ohne
 * Android-Abhaengigkeit, damit sie per JVM-Unit-Test pruefbar ist
 * (siehe GesichtLogikTest.kt).
 */
object GesichtLogik {

    enum class Bild { ZU, SPALT, HALB, WEIT, DENKT, HOERT, AUGEN_ZU }

    const val SCHWELLE_ZU = 0.12f
    const val SCHWELLE_SPALT = 0.40f
    const val SCHWELLE_HALB = 0.70f

    /** Frueheste Zeit zwischen zwei Mundwechseln - sonst flackert der Mund. */
    const val MIN_WECHSEL_MS = 60L
    const val BLINZEL_DAUER_MS = 150L

    /** Mundbild fuer einen Sprechpegel 0..1. */
    fun mundBild(pegel: Float): Bild = when {
        pegel < SCHWELLE_ZU -> Bild.ZU
        pegel < SCHWELLE_SPALT -> Bild.SPALT
        pegel < SCHWELLE_HALB -> Bild.HALB
        else -> Bild.WEIT
    }

    /** Welches der 7 Bilder zu Zustand, Pegel und Blinzeln gehoert. */
    fun bildFuer(z: HudZustand, pegel: Float, blinzelt: Boolean): Bild = when (z) {
        HudZustand.RUHT -> if (blinzelt) Bild.AUGEN_ZU else Bild.ZU
        HudZustand.HOERT_ZU -> Bild.HOERT
        HudZustand.DENKT_NACH -> Bild.DENKT
        HudZustand.ANTWORTET ->
            if (pegel < SCHWELLE_ZU && blinzelt) Bild.AUGEN_ZU else mundBild(pegel)
    }

    fun darfWechseln(letzterWechselMs: Long, jetztMs: Long): Boolean =
        jetztMs - letzterWechselMs >= MIN_WECHSEL_MS

    /** Pause bis zum naechsten Blinzeln: 2,8 .. 6 s (zufall 0..1). */
    fun blinzelPauseMs(zufall: Float): Long =
        (2800f + zufall.coerceIn(0f, 1f) * 3200f).toLong()

    /** Schnell auf, langsam zu - wirkt natuerlicher als ein roher Pegel. */
    fun glaette(alt: Float, neu: Float): Float =
        if (neu >= alt) neu else alt * 0.75f + neu * 0.25f

    /** Ersatz-Pegel, wenn kein echter Pegel vorliegt (z. B. Visualizer
     *  nicht erlaubt): Silbenartiges Auf und Ab zwischen 0 und 1. */
    fun simulierterPegel(tMs: Long): Float {
        val s = tMs / 1000f
        val v = 0.5f + 0.5f * kotlin.math.sin(s * 9.3f) * kotlin.math.sin(s * 2.1f + 1f)
        return v.coerceIn(0f, 1f)
    }

    /** Rechnet Visualizer-Wellenform (unsigned Bytes, Mitte 128) in 0..1. */
    fun pegelAusWelle(welle: ByteArray): Float {
        if (welle.isEmpty()) return 0f
        var summe = 0.0
        for (b in welle) {
            val v = ((b.toInt() and 0xFF) - 128) / 128.0
            summe += v * v
        }
        val rms = kotlin.math.sqrt(summe / welle.size).toFloat()
        return (rms * 3.5f).coerceIn(0f, 1f)
    }
}
