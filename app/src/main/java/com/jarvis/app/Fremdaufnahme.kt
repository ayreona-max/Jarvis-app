package com.jarvis.app

import android.content.Context

/**
 * v0.65: Mikrofon abgeben, wenn eine andere App aufnimmt (Franks Meldung
 * 22.12.2026: seit einiger Zeit gehen keine WhatsApp-Sprachnachrichten mehr,
 * solange Jarvis lauscht).
 *
 * Android meldet dem Dienst, wann irgendeine App eine Aufnahme startet oder
 * beendet (AudioManager.AudioRecordingCallback). Nimmt eine FREMDE Aufnahme
 * auf - erkennbar daran, dass ihre Sitzung nicht die des eigenen AudioRecord
 * ist -, gibt der Lausch-Thread das Mikrofon frei und wartet; ist die Aufnahme
 * zu Ende, lauscht er wieder.
 *
 * Grenzen, ehrlich:
 *  - Hilft nur, wenn die andere App ihre Aufnahme ueberhaupt anmelden kann.
 *    Scheitert ihr Start schon, weil Jarvis das Mikrofon haelt, sieht Jarvis sie
 *    nicht. Dann hilft eher, die "Echo- und Stoergeraeusch-Unterdrueckung"
 *    (Kommunikations-Modus) auszuschalten.
 *  - Haelt eine andere App dauerhaft eine Aufnahme offen (manche Assistenten),
 *    wuerde Jarvis nie lauschen. Darum: Hoechstens MAX_PAUSE_MS am Stueck, danach
 *    SPERRE_NACH_MAX_MS lang wird die Meldung ignoriert. Per Schalter abstellbar.
 */
object Fremdaufnahme {
    const val PREF = "mic_abgeben"
    const val MAX_PAUSE_MS = 5 * 60_000L
    const val SPERRE_NACH_MAX_MS = 10 * 60_000L

    fun an(ctx: Context): Boolean =
        ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).getBoolean(PREF, true)

    /** Nimmt eine andere Sitzung als die eigene auf? */
    fun fremd(sitzungen: List<Int>, eigene: Int): Boolean = sitzungen.any { it != eigene }

    /** Reine Entscheidung (testbar): seit = Beginn der fremden Aufnahme, 0 = keine. */
    fun sollPausieren(seit: Long, jetzt: Long, ignorierBis: Long): Boolean =
        seit != 0L && jetzt >= ignorierBis && jetzt - seit < MAX_PAUSE_MS

    @Volatile private var seit = 0L
    @Volatile private var ignorierBis = 0L
    @Volatile private var eingeschaltet = true

    fun einschalten(ctx: Context) {
        eingeschaltet = an(ctx)
        if (!eingeschaltet) seit = 0L
    }

    @Synchronized
    fun melde(fremdeAufnahme: Boolean, jetzt: Long = System.currentTimeMillis()) {
        if (fremdeAufnahme) { if (seit == 0L) seit = jetzt } else seit = 0L
    }

    /** true = jetzt das Mikrofon freigeben/frei lassen. */
    @Synchronized
    fun pausieren(jetzt: Long = System.currentTimeMillis()): Boolean {
        if (!eingeschaltet) return false
        if (seit != 0L && jetzt >= ignorierBis && jetzt - seit >= MAX_PAUSE_MS) {
            ignorierBis = jetzt + SPERRE_NACH_MAX_MS
            seit = 0L
            return false
        }
        return sollPausieren(seit, jetzt, ignorierBis)
    }
}
