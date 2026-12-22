package com.jarvis.app

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Kurze gesprochene Rueckmeldung nach dem Weckwort: "Ja, Master." (v0.63,
 * Franks Wunsch 21.12.2026, vor allem fuers Auto: ein sofortiges "ich hoere
 * dich", noch bevor Jarvis ueberhaupt etwas verstanden hat).
 *
 * Bewusst die System-Sprachausgabe des Handys: sofort da, ohne Netz, ohne
 * Server. Die Stimme ist dadurch NICHT Jarvis' Fish-Audio-Stimme - das ist der
 * Preis. Fehlt die deutsche Sprachausgabe oder startet sie nicht, bleibt es
 * still wie bisher.
 *
 * WANN sie spricht (WakeWordService.aufnehmenAusStrom): nur, wenn nach dem
 * Weckwort einen Moment lang NICHT weitergesprochen wird. Wer "Hey Jarvis, wie
 * spaet ist es" in einem Zug sagt, wird nicht unterbrochen und nichts davon
 * geht verloren. Waehrend die Bestaetigung laeuft, wird das Mikrofon zwar
 * gelesen, aber verworfen - sonst waere "Ja, Master." selbst Teil der Frage.
 */
object Bestaetigung {
    const val PREF = "bestaetigung_an"
    const val TEXT = "Ja, Master."

    /** Die ersten Bloecke (je 80 ms) nach dem Treffer enthalten noch den
     *  Ausklang von "Jarvis" - sie zaehlen nicht als Weitersprechen. */
    const val IGNORIERE_BLOECKE = 3
    /** So viele Bloecke danach wird beobachtet, ob weitergesprochen wird. */
    const val BEOBACHTE_BLOECKE = 4
    /** Nach dem Ende der Bestaetigung noch verwerfen (Nachhall/Raum). */
    const val NACHKLANG_MS = 150
    /** Sicherheitsgrenze, falls die Sprachausgabe nie "fertig" meldet. */
    const val MAX_SPIELDAUER_MS = 3_000
    /** Nach der Bestaetigung: so lange auf den Beginn der Frage warten. */
    const val OHNE_SPRACHE_NACH_MS = 8_000

    fun an(ctx: Context): Boolean =
        ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).getBoolean(PREF, true)

    /** Reine Entscheidung (testbar): bestaetigen, wenn der Schalter an ist und
     *  im Beobachtungsfenster keine Sprache kam. */
    fun sollBestaetigen(schalterAn: Boolean, spracheImFenster: Boolean): Boolean =
        schalterAn && !spracheImFenster

    /** Reine Zaehl-Regel (testbar): Zaehlt dieser Block (1, 2, ...) zum
     *  Beobachtungsfenster? */
    fun imFenster(blockNr: Int): Boolean =
        blockNr > IGNORIERE_BLOECKE && blockNr <= IGNORIERE_BLOECKE + BEOBACHTE_BLOECKE

    private var tts: TextToSpeech? = null
    @Volatile private var bereit = false
    private val fertig = AtomicBoolean(true)

    /** Legt die Sprachausgabe an (einmalig, beim Dienststart). Wirft nie. */
    @Synchronized
    fun vorbereiten(ctx: Context) {
        if (tts != null) return
        try {
            tts = TextToSpeech(ctx.applicationContext) { status ->
                if (status != TextToSpeech.SUCCESS) return@TextToSpeech
                val t = tts ?: return@TextToSpeech
                val r = t.setLanguage(Locale.GERMANY)
                bereit = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
                t.setAudioAttributes(AudioAus.attribute())
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { fertig.set(true) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { fertig.set(true) }
                })
            }
        } catch (_: Exception) {
            tts = null
        }
    }

    /** Startet die Bestaetigung (oder, v0.64, einen anderen kurzen Satz des
     *  Fahrt-Assistenten). true = sie spricht jetzt. Wirft nie. */
    fun spiele(text: String = TEXT): Boolean {
        val t = tts ?: return false
        if (!bereit) return false
        return try {
            fertig.set(false)
            val r = t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ja_master")
            if (r != TextToSpeech.SUCCESS) { fertig.set(true); false } else true
        } catch (_: Exception) {
            fertig.set(true)
            false
        }
    }

    fun laeuft(): Boolean = !fertig.get()

    @Synchronized
    fun beenden() {
        try { tts?.stop() } catch (_: Exception) {}
        try { tts?.shutdown() } catch (_: Exception) {}
        tts = null
        bereit = false
        fertig.set(true)
    }
}
