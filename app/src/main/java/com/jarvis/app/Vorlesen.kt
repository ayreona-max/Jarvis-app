package com.jarvis.app

import android.content.Context
import android.media.MediaPlayer

/**
 * Automatisches Vorlesen von Postfach-Meldungen (v0.52).
 *
 * Bisher gab es die Sprachdatei einer Meldung nur auf Tipp ("Anhoeren").
 * Jetzt liest die App den morgendlichen Wetterbericht (Art "wetter_morgen",
 * Server-Cron 05:30) selbst vor. Bewusst NUR diese Art: Mail-Meldungen oder
 * Termine haben nichts im Lautsprecher zu suchen.
 *
 * Zeitfenster: nur morgens (Standard 5 bis 11 Uhr), damit eine Meldung, die
 * nachts oder abends ankommt, nicht ploetzlich spricht - sie bleibt im
 * Postfach und ist wie bisher antippbar.
 */
object Vorlesen {
    const val PREF_AN = "meldungen_vorlesen"
    const val ART_WETTER_MORGEN = "wetter_morgen"
    const val VON_STUNDE = 5
    const val BIS_STUNDE = 11   // exklusiv: 10:59 gilt noch

    fun an(ctx: Context): Boolean =
        ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).getBoolean(PREF_AN, true)

    /** Reine Entscheidung (testbar): Schalter an, richtige Art, im Zeitfenster. */
    fun sollVorlesen(art: String, stunde: Int, schalterAn: Boolean): Boolean =
        schalterAn && art == ART_WETTER_MORGEN && stunde in VON_STUNDE until BIS_STUNDE

    /** Kurzer Klartext fuer die Statuszeile: was passierte mit dem Bericht? */
    fun begruendung(art: String, stunde: Int, schalterAn: Boolean, hatTon: Boolean, uhr: String): String {
        val wert = when {
            !schalterAn -> "Schalter aus"
            art != ART_WETTER_MORGEN -> "andere Art"
            stunde !in VON_STUNDE until BIS_STUNDE -> "ausserhalb 5-11 Uhr"
            !hatTon -> "kein Ton vom Server"
            else -> "wird gespielt"
        }
        return "$uhr $wert"
    }

    /**
     * Spielt die Datei und kehrt zurueck, wenn sie zu Ende ist (oder nach
     * hoechstens [maxMs]). Blockiert den aufrufenden Thread - gedacht fuer den
     * Nachsehen-Thread des Dienstes, nie fuer die Oberflaeche.
     */
    fun spieleBlockierend(pfad: String, maxMs: Long = 90_000) {
        val fertig = java.util.concurrent.CountDownLatch(1)
        var mp: MediaPlayer? = null
        try {
            mp = MediaPlayer().apply {
                setAudioAttributes(AudioAus.attribute())
                setDataSource(pfad)
                setOnCompletionListener { fertig.countDown() }
                setOnErrorListener { _, _, _ -> fertig.countDown(); true }
                prepare()
                start()
            }
            fertig.await(maxMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
        } finally {
            try { mp?.release() } catch (_: Exception) {}
        }
    }
}
