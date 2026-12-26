package com.jarvis.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * v0.71: Jarvis direkt aus dem Jarvis Launcher rufen (Franks Wunsch
 * 26.12.2026): Ein Tipp auf die Mitte des Startbildschirms, und Jarvis hoert
 * sofort zu - ohne "Hey Jarvis" und ohne dass die App aufgeht.
 *
 * Unsichtbare Activity statt Broadcast, aus zwei Gruenden:
 *  - Android erlaubt den Start eines Mikrofon-Dienstes nur, waehrend etwas von
 *    der App im Vordergrund ist.
 *  - Nur bei startActivityForResult nennt Android verlaesslich, WER ruft
 *    (callingPackage). Das Mikrofon darf nur Franks eigener Launcher
 *    einschalten: Paketname UND Signatur muessen stimmen. Jeder andere
 *    Aufrufer bekommt nur die normale App mit ihrer Sperre.
 *
 * Laeuft das Weckwort nicht (Schalter "Hey Jarvis" aus), startet der Dienst
 * nur fuer diese eine Frage und beendet sich danach wieder.
 */
class RufActivity : Activity() {
    companion object {
        const val LAUNCHER = "de.frank.jarvislauncher"
        /** SHA-256 des Launcher-Zertifikats. */
        const val LAUNCHER_ZERTIFIKAT =
            "e06893b46e5aaa1974aeaa78f0746998651b8dde0bd0f6c7ebf431e136fe2234"
        /** So lange bleibt die Activity offen, bis der Dienst im Vordergrund ist. */
        private const val START_MS = 700L

        fun hexZuBytes(hex: String): ByteArray =
            ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Nach einer Neuerstellung (z. B. Drehen) nicht ein zweites Mal rufen.
        if (savedInstanceState != null) { finish(); return }
        if (!vomLauncher() || !bereit()) { oeffneApp(); return }
        val lief = WakeWordService.laeuft
        val an = getSharedPreferences("jarvis", Context.MODE_PRIVATE).getBoolean("wake_aktiv", false)
        try {
            ContextCompat.startForegroundService(
                this,
                Intent(this, WakeWordService::class.java)
                    .putExtra(WakeWordService.EXTRA_NUR_RUF, !an)
            )
        } catch (_: Exception) {
            oeffneApp()
            return
        }
        Fahrt.rufen()
        setResult(RESULT_OK)
        if (lief) finish()
        else Handler(Looper.getMainLooper()).postDelayed({ finish() }, START_MS)
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun vomLauncher(): Boolean {
        if (callingPackage != LAUNCHER || Build.VERSION.SDK_INT < 28) return false
        return try {
            packageManager.hasSigningCertificate(
                LAUNCHER, hexZuBytes(LAUNCHER_ZERTIFIKAT), PackageManager.CERT_INPUT_SHA256
            )
        } catch (_: Exception) {
            false
        }
    }

    /** Mikrofon erlaubt und Zugangsdaten da? Sonst hilft nur die App selbst. */
    private fun bereit(): Boolean {
        val p = getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            !p.getString("url", "").isNullOrBlank() && !p.getString("key", "").isNullOrBlank()
    }

    private fun oeffneApp() {
        setResult(RESULT_CANCELED)
        try {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        } catch (_: Exception) {
        }
        finish()
    }
}
