package com.jarvis.app

import android.content.Context
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor

/**
 * Mikrofon-Einstellungen (v0.51): Verstaerkung und Audio-Eingang.
 *
 * Hintergrund (07.12.2026): Auf dem alten Tablet im Dock reichte das Mikrofon
 * nicht einmal einen Meter weit - das Signal kam zu leise an, sodass das
 * Weckwort nicht ueber die Schwelle kam und der Sprachpegel (SPRACH_PEGEL) nicht
 * erreicht wurde. Android hat keinen Regler fuer die Mikrofon-Empfindlichkeit,
 * also wird hier digital verstaerkt, direkt nach dem Lesen aus dem AudioRecord
 * und VOR allem anderen: Weckwort-Erkennung, Pegelpruefung, Vorlauf-Ringpuffer
 * und die Aufnahme, die an den Server geht, sehen alle dasselbe, lautere Signal.
 *
 * Ehrlich zur Grenze: Verstaerken macht auch Rauschen lauter, und ein Signal,
 * das schon an der Aussteuerungsgrenze liegt, wird abgeschnitten (Verzerrung).
 * Deshalb ist der Regler auf 8x begrenzt und Standard ist 1x (unveraendert).
 */
object Mikrofon {
    const val PREF_VERSTAERKUNG = "mic_verstaerkung"
    const val PREF_SPRACHEINGANG = "mic_spracheingang"
    const val PREF_ENTSTOERUNG = "mic_entstoerung"

    const val MIN_FAKTOR = 1.0f
    const val MAX_FAKTOR = 8.0f
    const val SCHRITT = 0.5f

    /** Faktor in die erlaubte Spanne zwingen; Muell (NaN, 0, negativ) wird 1x. */
    fun begrenze(faktor: Float): Float {
        if (faktor.isNaN()) return MIN_FAKTOR
        return faktor.coerceIn(MIN_FAKTOR, MAX_FAKTOR)
    }

    /**
     * Verstaerkt den Block direkt im Puffer. Faktor 1 laesst ihn unangetastet.
     * Zu laute Werte werden auf den 16-Bit-Bereich begrenzt (kein Ueberlauf,
     * der als lautes Knacken enden wuerde).
     */
    fun verstaerke(block: ShortArray, faktor: Float, anzahl: Int = block.size) {
        val f = begrenze(faktor)
        if (f == 1.0f) return
        val n = minOf(anzahl, block.size)
        for (i in 0 until n) {
            val v = Math.round(block[i] * f)
            block[i] = when {
                v > Short.MAX_VALUE -> Short.MAX_VALUE
                v < Short.MIN_VALUE -> Short.MIN_VALUE
                else -> v.toShort()
            }
        }
    }

    /** Anzeige fuer Regler und Status, z. B. "×2,5" (deutsches Komma). */
    fun faktorText(faktor: Float): String =
        "×" + String.format(java.util.Locale.GERMANY, "%.1f", begrenze(faktor))

    /** Regler-Stellung (0..14) <-> Faktor (1,0..8,0 in Halbschritten). */
    fun stellungZuFaktor(stellung: Int): Float =
        begrenze(MIN_FAKTOR + stellung.coerceIn(0, maxStellung()) * SCHRITT)

    fun faktorZuStellung(faktor: Float): Int =
        Math.round((begrenze(faktor) - MIN_FAKTOR) / SCHRITT)

    fun maxStellung(): Int = Math.round((MAX_FAKTOR - MIN_FAKTOR) / SCHRITT)

    fun verstaerkung(ctx: Context): Float =
        begrenze(
            ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                .getFloat(PREF_VERSTAERKUNG, MIN_FAKTOR)
        )

    fun spracheingang(ctx: Context): Boolean =
        ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
            .getBoolean(PREF_SPRACHEINGANG, false)

    /**
     * Audio-Eingang fuer den AudioRecord. Standard bleibt MIC. VOICE_RECOGNITION
     * ist fuer Spracherkennung gedacht; manche Geraete pegeln dort anders aus
     * (oft lauter, mit eigener Automatik) - ob das beim Tablet hilft, zeigt nur
     * der Versuch.
     */
    fun entstoerung(ctx: Context): Boolean =
        ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
            .getBoolean(PREF_ENTSTOERUNG, false)

    /**
     * Mit Entstoerung (v0.58) nimmt das Mikrofon im Kommunikations-Modus auf
     * (VOICE_COMMUNICATION): Android schaltet dort auf vielen Geraeten von selbst
     * Echo- und Rauschunterdrueckung zu. Sonst gilt die alte Wahl (MIC bzw.
     * VOICE_RECOGNITION).
     */
    fun audioQuelle(ctx: Context): Int =
        if (entstoerung(ctx)) MediaRecorder.AudioSource.VOICE_COMMUNICATION
        else if (spracheingang(ctx)) MediaRecorder.AudioSource.VOICE_RECOGNITION
        else MediaRecorder.AudioSource.MIC

    /**
     * Haengt - falls das Geraet sie kennt - Echo- und Rauschunterdrueckung an den
     * AudioRecord. Gibt die angehaengten Effekte zurueck (zum spaeteren Freigeben);
     * fehlt ein Effekt oder schlaegt etwas fehl, wird er einfach uebersprungen.
     * Ehrlich zur Grenze: Die Echo-Unterdrueckung kennt nur Ton, den DIESES Geraet
     * selbst abspielt; Musik aus einem anderen Raum/Geraet bleibt Stoerschall.
     */
    fun effekteAnhaengen(rec: AudioRecord): List<AudioEffect> {
        val liste = ArrayList<AudioEffect>()
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler.create(rec.audioSessionId)?.let {
                    it.enabled = true; liste.add(it)
                }
            }
        } catch (_: Exception) {}
        try {
            if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor.create(rec.audioSessionId)?.let {
                    it.enabled = true; liste.add(it)
                }
            }
        } catch (_: Exception) {}
        return liste
    }

    fun effekteFreigeben(liste: List<AudioEffect>) {
        for (e in liste) { try { e.release() } catch (_: Exception) {} }
    }
}
