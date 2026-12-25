package com.jarvis.app

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.DayOfWeek
import java.time.LocalDateTime

/**
 * v0.64: Fahrt-Assistent im Auto (Franks Wunsch 22.12.2026).
 *
 * Verbindet sich das Handy mit dem Auto (Bluetooth), fragt Jarvis werktags
 * morgens "Faehrst du zur Arbeit?" und nachmittags "Faehrst du nach Hause?".
 * Bei "Ja" wird die Navigation gestartet (Google Maps).
 *
 * Aufgeteilt:
 *  - HIER: der Ausloeser (Bluetooth-Verbindung), die Zeitfenster, die
 *    Entscheidung "jetzt fragen?" und der Merker "schon gefragt".
 *  - Server (/fahrt/frage, /fahrt/antwort): Urlaub, "heute nicht", die Frage
 *    als Ton, die Auswertung von Ja/Nein.
 *  - WakeWordService.fahrtAblauf(): Frage sprechen, zuhoeren, Ergebnis senden,
 *    Navigation starten.
 *
 * Nichts davon ist am echten Auto getestet. Besonders offen: Ob Android die
 * Navigation ohne Antippen starten laesst (siehe Navigation.starten).
 */
object Fahrt {
    const val PREF_AN = "fahrt_an"
    const val PREF_ARBEIT = "fahrt_arbeit"
    const val PREF_AUTO_ADRESSE = "fahrt_auto_adresse"
    const val PREF_AUTO_NAME = "fahrt_auto_name"
    private const val PREF_GEFRAGT = "fahrt_gefragt"

    const val ART_ARBEIT = "arbeit"
    const val ART_HEIM = "heim"

    /** Morgens (zur Arbeit) von 5 bis vor 10 Uhr, nachmittags (nach Hause) von
     *  13 bis vor 19 Uhr. Werktags Montag bis Freitag. */
    const val ARBEIT_AB = 5
    const val ARBEIT_BIS = 10
    const val HEIM_AB = 13
    const val HEIM_BIS = 19

    /** So lange nach der Bluetooth-Verbindung warten, bis der Ton im Auto
     *  ankommt - sonst ist die Frage schon halb vorbei, wenn man sie hoert. */
    const val VERZOEGERUNG_MS = 6_000L
    /** So lange darf eine Anfrage auf einen freien Dienst warten. */
    const val ANFRAGE_GUELTIG_MS = 90_000L
    /** So lange wird auf die Antwort gewartet. */
    const val ANTWORT_FENSTER_MS = 8_000
    /** v0.66: So oft wird gefragt, wenn nichts Klares zu hoeren war. */
    const val MAX_FRAGEN = 2
    /** v0.66: So lange bleibt die Frage zum Antippen auf dem Handy stehen. */
    const val ANZEIGE_MS = 5 * 60_000L

    // ---- reine Entscheidungen (ohne Android, mit Tests) -------------------

    /** Welche Frage passt jetzt? null = ausserhalb der Zeitfenster/Werktage. */
    fun art(tag: DayOfWeek, stunde: Int): String? {
        if (tag == DayOfWeek.SATURDAY || tag == DayOfWeek.SUNDAY) return null
        return when {
            stunde in ARBEIT_AB until ARBEIT_BIS -> ART_ARBEIT
            stunde in HEIM_AB until HEIM_BIS -> ART_HEIM
            else -> null
        }
    }

    /** Kennung fuer "diese Frage an diesem Tag", fuer den Merker. */
    fun kennung(datum: String, art: String): String = "$datum/$art"

    /**
     * Soll bei dieser Bluetooth-Verbindung gefragt werden?
     *  - Schalter an, Auto gewaehlt, es ist genau dieses Auto,
     *  - Zeitfenster passt,
     *  - in diesem Fenster noch nicht gefragt (Bluetooth haengt sich gern
     *    kurz aus und wieder ein),
     *  - das Ziel ist bekannt (Arbeitsadresse bzw. "Hier ist zuhause").
     */
    fun sollFragen(
        an: Boolean, gewaehltesAuto: String, verbundenesGeraet: String,
        art: String?, zuletztGefragt: String, kennungJetzt: String,
        zielBekannt: Boolean,
    ): Boolean =
        an && gewaehltesAuto.isNotEmpty() &&
            gewaehltesAuto.equals(verbundenesGeraet, ignoreCase = true) &&
            art != null && zuletztGefragt != kennungJetzt && zielBekannt

    /** Das Navigationsziel zur Art der Fahrt, oder null. */
    fun ziel(art: String, arbeitsadresse: String, heimZiel: String?): String? = when (art) {
        ART_ARBEIT -> arbeitsadresse.trim().ifEmpty { null }
        ART_HEIM -> heimZiel?.trim()?.ifEmpty { null }
        else -> null
    }

    fun zielWort(art: String): String = if (art == ART_ARBEIT) "zur Arbeit" else "nach Hause"

    /** v0.66: Nochmal fragen? Nur wenn weder gesprochen noch getippt klar
     *  geantwortet wurde und noch ein Versuch uebrig ist. */
    fun nochmalFragen(versuch: Int, antwort: String, getippt: Boolean): Boolean =
        !getippt && antwort != "ja" && antwort != "nein" && versuch < MAX_FRAGEN

    // ---- Zustand ----------------------------------------------------------

    /** v0.66: Frank hat die Frage auf dem Handy angetippt (Starten oder Nein).
     *  Dann zaehlt nichts mehr, was das Mikrofon danach noch hoert. */
    @Volatile var getippt = false

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    fun an(ctx: Context): Boolean = prefs(ctx).getBoolean(PREF_AN, false)

    @Volatile private var offeneArt: String? = null
    @Volatile private var offenSeit = 0L

    /** Es liegt eine Anfrage vor, die der Dienst noch abarbeiten muss. */
    fun offen(): Boolean = offeneArt != null

    /** Holt die Anfrage ab (und loescht sie). null, wenn keine oder zu alt. */
    @Synchronized
    fun nimm(jetztMs: Long = System.currentTimeMillis()): Pair<String, Long>? {
        val art = offeneArt ?: return null
        val seit = offenSeit
        offeneArt = null
        return if (jetztMs - seit <= ANFRAGE_GUELTIG_MS) art to seit else null
    }

    @Synchronized
    private fun ausloesen(art: String, jetztMs: Long) {
        offeneArt = art
        offenSeit = jetztMs
    }

    /** Wird vom Bluetooth-Empfaenger aufgerufen. Wirft nie. */
    fun beiVerbindung(ctx: Context, adresse: String, jetzt: LocalDateTime = LocalDateTime.now()) {
        try {
            val p = prefs(ctx)
            val art = art(jetzt.dayOfWeek, jetzt.hour)
            val kennungJetzt = if (art != null) kennung(jetzt.toLocalDate().toString(), art) else ""
            val ok = sollFragen(
                an = an(ctx),
                gewaehltesAuto = p.getString(PREF_AUTO_ADRESSE, "") ?: "",
                verbundenesGeraet = adresse,
                art = art,
                zuletztGefragt = p.getString(PREF_GEFRAGT, "") ?: "",
                kennungJetzt = kennungJetzt,
                zielBekannt = art != null && ziel(
                    art, p.getString(PREF_ARBEIT, "") ?: "", Zuhause.zielText(ctx)
                ) != null,
            )
            if (!ok || art == null) return
            // Erst beim tatsaechlichen Fragen als "gefragt" vermerken
            // (merkeGefragt), damit ein Fehlschlag (z. B. kein Netz) nicht den
            // ganzen Morgen sperrt.
            ausloesen(art, System.currentTimeMillis())
        } catch (_: Exception) {
        }
    }

    fun merkeGefragt(ctx: Context, art: String, jetzt: LocalDateTime = LocalDateTime.now()) {
        prefs(ctx).edit()
            .putString(PREF_GEFRAGT, kennung(jetzt.toLocalDate().toString(), art))
            .apply()
    }

    fun arbeitsadresse(ctx: Context): String = prefs(ctx).getString(PREF_ARBEIT, "") ?: ""

    /** Empfaenger fuer die Bluetooth-Verbindung (im Dienst angemeldet). */
    class Empfaenger : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
            val geraet = Fahrt.geraetAus(intent)
            val adresse = geraet?.address ?: return
            Fahrt.beiVerbindung(ctx, adresse)
        }
    }

    @Suppress("DEPRECATION")
    internal fun geraetAus(intent: Intent): BluetoothDevice? = try {
        if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        else
            intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
    } catch (_: Exception) {
        null
    }

    fun infoText(ctx: Context): String {
        val p = prefs(ctx)
        val auto = p.getString(PREF_AUTO_NAME, "") ?: ""
        val teile = mutableListOf<String>()
        teile += if (auto.isEmpty()) "Auto: noch keins gewählt" else "Auto: $auto"
        teile += if (arbeitsadresse(ctx).isBlank()) "Arbeitsadresse fehlt" else "Arbeitsadresse gesetzt"
        teile += if (Zuhause.gesetzt(ctx)) "Zuhause gesetzt" else "Zuhause fehlt (Hier ist zuhause)"
        teile += if (Navigation.darfDirektStarten(ctx)) "Direktstart erlaubt" else "Direktstart nicht erlaubt (nur Antippen)"
        return teile.joinToString(" · ")
    }
}
