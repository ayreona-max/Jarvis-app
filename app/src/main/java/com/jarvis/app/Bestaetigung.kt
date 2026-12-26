package com.jarvis.app

import android.content.Context
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Kurze gesprochene Rueckmeldung nach dem Weckwort: "Ja, Master." (v0.63,
 * Franks Wunsch 21.12.2026, vor allem fuers Auto: ein sofortiges "ich hoere
 * dich", noch bevor Jarvis ueberhaupt etwas verstanden hat).
 *
 * v0.72: in Jarvis' EIGENER Stimme. Der Server liefert den Satz einmal als Ton
 * (/bestaetigung/ton), die App legt ihn ab und spielt ihn von dort - sofort
 * und ohne Netz. Nach einem Stimmenwechsel holt [aktualisieren] den neuen Ton.
 * Die System-Sprachausgabe des Handys (bis v0.71 der einzige Weg, mit
 * hoerbar anderer Stimme) springt nur ein, solange kein Ton da ist. Klappt
 * beides nicht, bleibt es still.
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

    private const val PREF_STAND = "bestaetigung_stand"
    private const val PRUEF_ABSTAND_MS = 60_000L
    @Volatile private var tonDatei: File? = null
    @Volatile private var letztePruefung = 0L
    private var player: MediaPlayer? = null

    private fun datei(ctx: Context) = File(ctx.filesDir, "ja_master.mp3")

    /** Reine Entscheidung (testbar): hoechstens einmal pro Minute nachfragen. */
    fun sollPruefen(letzte: Long, jetzt: Long): Boolean =
        letzte == 0L || jetzt - letzte >= PRUEF_ABSTAND_MS

    /** Holt "Ja, Master." in Jarvis' aktueller Stimme, falls das Handy sie noch
     *  nicht hat. Laeuft im Hintergrund, wirft nie; ohne Netz oder mit einem
     *  aelteren Server bleibt alles, wie es ist. */
    fun aktualisieren(ctx: Context, client: OkHttpClient) {
        val app = ctx.applicationContext
        val jetzt = System.currentTimeMillis()
        if (!an(app) || !sollPruefen(letztePruefung, jetzt)) return
        letztePruefung = jetzt
        thread {
            try {
                val prefs = app.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                val key = prefs.getString("key", "") ?: ""
                val basis = (prefs.getString("url", "") ?: "").trim().trimEnd('/')
                val ziel = datei(app)
                val stand = if (ziel.length() > 0) prefs.getString(PREF_STAND, "") ?: "" else ""
                val url = "$basis/bestaetigung/ton".toHttpUrlOrNull()?.newBuilder()
                    ?.addQueryParameter("stand", stand)?.build()
                if (url == null || key.isEmpty()) return@thread
                client.newCall(
                    Request.Builder().url(url)
                        .addHeader("X-Key", key)
                        .addHeader("ngrok-skip-browser-warning", "true")
                        .get().build()
                ).execute().use { r ->
                    if (!r.isSuccessful) return@thread
                    val json = JSONObject(r.body?.string() ?: "{}")
                    if (!json.optBoolean("neu", false)) return@thread
                    val ton = Base64.decode(json.optString("audio_base64", ""), Base64.DEFAULT)
                    if (ton.isEmpty()) return@thread
                    val neu = File(app.filesDir, "ja_master.neu")
                    neu.writeBytes(ton)
                    if (!neu.renameTo(ziel)) return@thread
                    prefs.edit().putString(PREF_STAND, json.optString("stand", "")).apply()
                    tonDatei = ziel
                }
            } catch (_: Exception) {
            }
        }
    }

    /** Spielt den abgelegten Ton. false = keiner da oder nicht abspielbar. */
    @Synchronized
    private fun spieleTon(): Boolean {
        val f = tonDatei ?: return false
        try { player?.release() } catch (_: Exception) {}
        player = null
        val mp = MediaPlayer()
        return try {
            mp.setAudioAttributes(AudioAus.attribute())
            mp.setDataSource(f.absolutePath)
            mp.setOnCompletionListener { fertig.set(true) }
            mp.setOnErrorListener { _, _, _ -> fertig.set(true); true }
            mp.prepare()
            fertig.set(false)
            mp.start()
            player = mp
            true
        } catch (_: Exception) {
            fertig.set(true)
            try { mp.release() } catch (_: Exception) {}
            false
        }
    }

    /** Legt die Sprachausgabe an (einmalig, beim Dienststart). Wirft nie. */
    @Synchronized
    fun vorbereiten(ctx: Context) {
        tonDatei = datei(ctx.applicationContext).takeIf { it.length() > 0 }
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
        if (text == TEXT && spieleTon()) return true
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
        try { player?.release() } catch (_: Exception) {}
        player = null
        fertig.set(true)
    }
}
