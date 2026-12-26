package com.jarvis.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import java.net.URLEncoder

/**
 * Startet Google-Maps-Navigation zu einem gesprochenen Ziel, ausgeloest vom
 * Server ueber das aktion-Feld der Assistant-Antwort (siehe
 * docs/superpowers/specs/2026-08-24-auto-navigation-design.md).
 *
 * BEWUSST eine normale Benachrichtigung, KEIN Vollbild-Intent: Der erste
 * Versuch (25.08.2026) wollte per setFullScreenIntent() komplett freihaendig
 * aus dem Hintergrund starten, wurde aber auf Franks Xiaomi 14 Ultra nie
 * automatisch geoeffnet (nur Antippen der Benachrichtigung funktionierte,
 * mit UND ohne Bildschirmsperre) - deshalb damals ganz zurueckgebaut. Da das
 * "komplett freihaendig"-Ziel auf diesem Geraet nachweislich nicht erreichbar
 * ist, verzichtet diese Fassung von vornherein auf setFullScreenIntent() und
 * die dafuer noetige USE_FULL_SCREEN_INTENT-Berechtigung samt Einrichtungs-
 * Hinweis - eine normale, dringende Benachrichtigung zum Antippen reicht fuer
 * denselben tatsaechlich funktionierenden Weg, ohne unnoetigen
 * Berechtigungsaufwand.
 */
object Navigation {

    private const val KANAL_ID = "jarvis_navigation"
    private const val BENACHRICHTIGUNG_ID = 2

    /** URL-Kodierung wie android.net.Uri.encode() sie fuer einen
     *  Query-Teil liefern wuerde (Leerzeichen als %20, nicht als "+") -
     *  java.net.URLEncoder kodiert Leerzeichen sonst als "+", das ist die
     *  Formular-Konvention, nicht die URI-Konvention. */
    private fun kodiere(text: String): String =
        URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    /** Reine URI-Zeichenkette fuer den Google-Maps-Navigations-Intent -
     *  ohne jede Android-Abhaengigkeit, deshalb im JVM-Unit-Test pruefbar. */
    fun mapsUri(ziel: String): String = "google.navigation:q=" + kodiere(ziel)

    /** Reine URI-Zeichenkette fuer den generischen Karten-Rueckfall, falls
     *  Google Maps nicht installiert ist. */
    fun geoUri(ziel: String): String = "geo:0,0?q=" + kodiere(ziel)

    /** v0.64 (Fahrt-Assistent): Mit direkt=true wird die Navigation zusaetzlich
     *  SOFORT gestartet - das klappt nur, wenn Android es erlaubt (Berechtigung
     *  "Ueber anderen Apps einblenden", bei Xiaomi zusaetzlich der Schalter fuer
     *  Pop-ups im Hintergrund). Ob es auf Franks Handy geht, zeigt erst der
     *  Test im Auto; der fruehere Versuch mit Vollbild-Intent ging dort nie.
     *  Die antippbare Benachrichtigung kommt IMMER dazu, als Rueckfall. */
    fun starten(ctx: Context, ziel: String, direkt: Boolean = false) {
        if (ziel.isBlank()) return
        val mapsIntent = Intent(Intent.ACTION_VIEW, Uri.parse(mapsUri(ziel)))
            .setPackage("com.google.android.apps.maps")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val kannMaps = try {
            mapsIntent.resolveActivity(ctx.packageManager) != null
        } catch (_: Exception) {
            false
        }
        val zielIntent = if (kannMaps) mapsIntent else
            Intent(Intent.ACTION_VIEW, Uri.parse(geoUri(ziel)))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (direkt && darfDirektStarten(ctx)) {
            try { ctx.startActivity(zielIntent) } catch (_: Exception) {}
        }
        zeigeBenachrichtigung(ctx, zielIntent, ziel)
    }

    // ---- v0.66: Frage des Fahrt-Assistenten zum Antippen ------------------

    private const val FRAGE_KANAL_ID = "jarvis_fahrt_frage"
    private const val FRAGE_ID = 3
    const val EXTRA_ZIEL = "ziel"

    /** Zeigt die Frage gross auf dem Handy. Grund (25.12.2026): Im Auto war die
     *  Stimme nicht zu hoeren, und ein mitgehoertes Gespraech galt als "Nein" -
     *  beide Male sah es so aus, als passiere gar nichts. Wirft nie. */
    fun zeigeFrage(ctx: Context, frage: String, ziel: String) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    NotificationChannel(FRAGE_KANAL_ID, "Frage im Auto", NotificationManager.IMPORTANCE_HIGH)
                )
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val start = PendingIntent.getActivity(
                ctx, 1,
                Intent(ctx, FahrtStartActivity::class.java)
                    .putExtra(EXTRA_ZIEL, ziel)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                flags
            )
            val nein = PendingIntent.getBroadcast(
                ctx, 2, Intent(ctx, FahrtNeinEmpfaenger::class.java), flags
            )
            val n = NotificationCompat.Builder(ctx, FRAGE_KANAL_ID)
                .setContentTitle(frage)
                .setContentText("Antippen startet die Navigation.")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(start)
                .addAction(0, "Navigation starten", start)
                .addAction(0, "Nein", nein)
                .setAutoCancel(true)
                .setTimeoutAfter(Fahrt.ANZEIGE_MS)
                .build()
            nm.notify(FRAGE_ID, n)
        } catch (_: Exception) {
        }
    }

    fun frageWeg(ctx: Context) {
        try {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(FRAGE_ID)
        } catch (_: Exception) {
        }
    }

    /** Oeffnet die Karten-App aus einer sichtbaren Activity heraus. */
    fun oeffne(ctx: Context, ziel: String) {
        val maps = Intent(Intent.ACTION_VIEW, Uri.parse(mapsUri(ziel)))
            .setPackage("com.google.android.apps.maps")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(maps)
        } catch (_: Exception) {
            try {
                ctx.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(geoUri(ziel)))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
            }
        }
    }

    /** Ab Android 10 darf eine App im Hintergrund nur mit der Berechtigung
     *  "Ueber anderen Apps einblenden" eine andere App oeffnen. */
    fun darfDirektStarten(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 29 || android.provider.Settings.canDrawOverlays(ctx)

    private fun zeigeBenachrichtigung(ctx: Context, zielIntent: Intent, ziel: String) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(KANAL_ID, "Navigation", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val pending = PendingIntent.getActivity(
            ctx, 0, zielIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(ctx, KANAL_ID)
            .setContentTitle("Navigation bereit")
            .setContentText("$ziel – antippen zum Starten")
            // Wiederverwendet aus WakeWordService.kt - dort bereits im
            // echten Cloud-Build bestaetigt vorhanden, kein Risiko eines
            // unbekannten Ressourcennamens (kein lokales SDK zum
            // Nachschlagen verfuegbar).
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setContentIntent(pending)
            .setAutoCancel(true)
            // v0.64: Eine liegengebliebene "Navigation bereit" soll nicht
            // stundenlang stehen.
            .setTimeoutAfter(120_000L)
            .build()
        nm.notify(BENACHRICHTIGUNG_ID, n)
    }
}

/** v0.66: Knopf "Navigation starten". Unsichtbar, macht sofort wieder zu. */
class FahrtStartActivity : android.app.Activity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        Navigation.frageWeg(this)
        FahrtKnopf.popupWeg(this)
        val ziel = intent?.getStringExtra(Navigation.EXTRA_ZIEL) ?: ""
        if (ziel.isNotBlank()) Navigation.oeffne(this, ziel)
        finish()
    }
}

/** v0.66: Knopf "Nein". */
class FahrtNeinEmpfaenger : android.content.BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Navigation.frageWeg(ctx)
        FahrtKnopf.popupWeg(ctx)
    }
}
