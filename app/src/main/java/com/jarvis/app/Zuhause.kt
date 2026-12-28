package com.jarvis.app

import android.content.Context
import kotlin.concurrent.thread
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v0.62: "Nur zu Hause lauschen" (Wunsch vom 20.12.2026).
 *
 * Ist der Schalter an und ein Zuhause gespeichert, lauscht der Dienst nur
 * innerhalb von RADIUS_M um diesen Punkt. Draussen ist das Weckwort aus (die
 * Taste "Sprechen" geht weiter), das Postfach wird trotzdem abgeholt.
 *
 * Der Ort wird NUR auf dem Handy verglichen - die Koordinaten gehen nirgends
 * hin. Gemessen wird im Hintergrund-Thread (ein Fix kann bis zu 20 s dauern,
 * der Lausch-Thread darf dabei nicht stehen), im Abstand von 5 Minuten zu
 * Hause und 2 Minuten, wenn Jarvis pausiert. Weg heisst erst "weg", wenn zwei
 * Messungen in Folge ausserhalb liegen (kein Aussetzer durch einen
 * springenden Netz-Fix). Im Zweifel (kein Fix, ungenau, Ortung aus, Zuhause
 * nicht gesetzt) bleibt es, wie es war - ein neu gestarteter Dienst lauscht.
 *
 * BEWUSST OHNE "Standort immer zulassen": Der Vordergrunddienst hat den Typ
 * Ortung und darf deshalb messen, solange er laeuft. Nach einem Neustart des
 * Handys, bevor die App einmal offen war, gibt es keinen Fix - dann lauscht
 * Jarvis einfach, bis die App geoeffnet wird.
 */
object Zuhause {
    const val PREF_NUR = "zuhause_nur"
    private const val PREF_LAT = "zuhause_lat"
    private const val PREF_LON = "zuhause_lon"
    private const val PREF_GENAU = "zuhause_genau"

    const val RADIUS_M = 250.0
    /** Ein Fix mit schlechterer Genauigkeit zaehlt nicht (Netz-Fix im Funkloch). */
    const val UNGENAU_AB_M = 1000f
    /** Beim Merken muss der Fix genauer sein, sonst sitzt der Punkt falsch. */
    const val MERKEN_MAX_UNGENAU_M = 150f
    private const val WEG_IN_FOLGE = 2

    private const val INTERVALL_ZUHAUSE_MS = 5 * 60 * 1000L
    private const val INTERVALL_PAUSIERT_MS = 2 * 60 * 1000L
    private const val INTERVALL_BESTAETIGEN_MS = 30 * 1000L

    enum class Lage { ZUHAUSE, WEG, UNBEKANNT }

    // ---- reine Rechnung (ohne Android, mit Tests) --------------------------

    fun entfernungMeter(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1)
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    fun bewerte(
        fixLat: Double, fixLon: Double, genauigkeitM: Float,
        heimLat: Double, heimLon: Double,
    ): Lage {
        if (genauigkeitM > UNGENAU_AB_M) return Lage.UNBEKANNT
        return if (entfernungMeter(fixLat, fixLon, heimLat, heimLon) <= RADIUS_M) Lage.ZUHAUSE
        else Lage.WEG
    }

    /** Neuer Zustand (pausiert, Zaehler "weg in Folge") nach einer Messung. */
    fun entscheide(pausiert: Boolean, wegInFolge: Int, lage: Lage): Pair<Boolean, Int> = when (lage) {
        Lage.ZUHAUSE -> false to 0
        Lage.UNBEKANNT -> pausiert to wegInFolge
        Lage.WEG -> {
            val n = wegInFolge + 1
            (pausiert || n >= WEG_IN_FOLGE) to n
        }
    }

    fun entfernungText(meter: Double): String =
        if (meter < 1000) "${(Math.round(meter / 10.0) * 10)} m" else String.format("%.1f km", meter / 1000.0)

    // ---- Zustand und Messung (Android) -------------------------------------

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    fun eingeschaltet(ctx: Context): Boolean = prefs(ctx).getBoolean(PREF_NUR, false)

    fun gesetzt(ctx: Context): Boolean = prefs(ctx).contains(PREF_LAT) && prefs(ctx).contains(PREF_LON)

    private fun heim(ctx: Context): Pair<Double, Double>? {
        val p = prefs(ctx)
        if (!p.contains(PREF_LAT) || !p.contains(PREF_LON)) return null
        return java.lang.Double.longBitsToDouble(p.getLong(PREF_LAT, 0L)) to
            java.lang.Double.longBitsToDouble(p.getLong(PREF_LON, 0L))
    }

    /** Gespeicherte Heimat als "lat,lon" fuer die Navigation (Fahrt-Assistent,
     *  v0.64), oder null, wenn "Hier ist zuhause" nie benutzt wurde. */
    fun zielText(ctx: Context): String? =
        heim(ctx)?.let { (lat, lon) -> "$lat,$lon" }

    @Volatile private var pausiert = false
    @Volatile private var wegInFolge = 0
    @Volatile private var naechsteMessung = 0L
    @Volatile private var misst = false
    @Volatile private var letzteEntfernungM = -1.0

    /** Fuer die Statuszeile: "480 m" - oder "" , wenn noch nichts gemessen. */
    fun entfernungAnzeige(): String =
        if (letzteEntfernungM < 0) "" else entfernungText(letzteEntfernungM)

    /** Nach jeder Aenderung der Einstellung neu anfangen. */
    fun zuruecksetzen() {
        pausiert = false
        wegInFolge = 0
        naechsteMessung = 0L
        letzteEntfernungM = -1.0
    }

    /** v0.79: Pausiert gerade? Nur Auskunft (Launcher), stoesst keine Messung an. */
    fun pausiertGerade(ctx: Context): Boolean = pausiert && eingeschaltet(ctx) && heim(ctx) != null

    /**
     * Soll das Weckwort gerade pausieren? Billig und nie blockierend - stoesst
     * bei Bedarf im Hintergrund eine Messung an und antwortet mit dem Stand
     * der letzten.
     */
    fun sollPausieren(ctx: Context): Boolean {
        if (!eingeschaltet(ctx) || heim(ctx) == null) {
            if (pausiert) zuruecksetzen()
            return false
        }
        val jetzt = System.currentTimeMillis()
        if (!misst && jetzt >= naechsteMessung) {
            misst = true
            val app = ctx.applicationContext
            thread {
                try {
                    messen(app)
                } catch (_: Throwable) {
                    // Eine misslungene Messung aendert nichts am Zustand.
                } finally {
                    misst = false
                }
            }
        }
        return pausiert
    }

    private fun messen(ctx: Context) {
        val heim = heim(ctx) ?: return
        val fix = Standort.fixFuerZuhause(ctx)
        val lage = if (fix == null) Lage.UNBEKANNT
        else bewerte(fix.latitude, fix.longitude, fix.accuracy, heim.first, heim.second)
        if (fix != null && lage != Lage.UNBEKANNT) {
            letzteEntfernungM = entfernungMeter(fix.latitude, fix.longitude, heim.first, heim.second)
        }
        val (p, n) = entscheide(pausiert, wegInFolge, lage)
        pausiert = p
        wegInFolge = n
        val warte = when {
            p -> INTERVALL_PAUSIERT_MS
            n > 0 -> INTERVALL_BESTAETIGEN_MS   // erste "weg"-Messung schnell bestaetigen
            else -> INTERVALL_ZUHAUSE_MS
        }
        naechsteMessung = System.currentTimeMillis() + warte
    }

    /**
     * Merkt den aktuellen Ort als Zuhause. Blockiert (bis ~20 s) - aus einem
     * Hintergrund-Thread aufrufen. Gibt den Text fuer die Anzeige zurueck.
     */
    fun hierMerken(ctx: Context): String {
        if (!Standort.erlaubt(ctx)) return "Keine Ortungs-Erlaubnis. Bitte in den Android-Einstellungen für Jarvis den Standort erlauben."
        val fix = Standort.fixFuerZuhause(ctx, 2 * 60 * 1000L)
            ?: return "Kein Ort verfügbar. Ist die Ortung am Handy eingeschaltet? Am besten kurz ans Fenster gehen."
        if (fix.accuracy > MERKEN_MAX_UNGENAU_M) {
            return "Ort zu ungenau (±${fix.accuracy.toInt()} m). Bitte kurz ans Fenster oder nach draußen und noch einmal."
        }
        prefs(ctx).edit()
            .putLong(PREF_LAT, java.lang.Double.doubleToRawLongBits(fix.latitude))
            .putLong(PREF_LON, java.lang.Double.doubleToRawLongBits(fix.longitude))
            .putFloat(PREF_GENAU, fix.accuracy)
            .apply()
        zuruecksetzen()
        return "Zuhause gespeichert (Genauigkeit ±${fix.accuracy.toInt()} m, Umkreis ${RADIUS_M.toInt()} m)."
    }

    fun infoText(ctx: Context): String {
        val p = prefs(ctx)
        return if (!gesetzt(ctx)) "Zuhause ist noch nicht gesetzt."
        else "Zuhause gespeichert (±${p.getFloat(PREF_GENAU, 0f).toInt()} m, Umkreis ${RADIUS_M.toInt()} m)."
    }
}
