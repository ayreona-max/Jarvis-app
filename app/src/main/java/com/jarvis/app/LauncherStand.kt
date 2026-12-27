package com.jarvis.app

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * v0.73: Was der Jarvis Launcher (Franks Startbildschirm) von Jarvis wissen
 * darf: was Jarvis gerade tut, ob das Auto verbunden ist und die Uebersicht vom
 * Server (Wetter, Termine, Fristen, Druck).
 *
 * Der Launcher bekommt NIE Server-Adresse oder Zugangsschluessel - die App holt
 * die Daten und reicht nur das Ergebnis weiter.
 */
object LauncherStand {
    val URI: Uri by lazy { Uri.parse("content://com.jarvis.app.launcher/stand") }
    const val RUHE = "ruhe"
    const val HOERT = "hoert"
    const val DENKT = "denkt"
    const val SPRICHT = "spricht"

    @Volatile var zustand = RUHE
        private set
    /** Laeuft gerade ein Weckwort-/Knopf-Gespraech im Dienst? */
    @Volatile private var imGespraech = false
    @Volatile internal var app: Context? = null

    /** Reine Entscheidung (testbar): Zustand nach dem letzten Ton-Block. */
    fun nachTon(imGespraech: Boolean): String = if (imGespraech) DENKT else RUHE

    fun setze(neu: String) {
        imGespraech = neu != RUHE
        wechsle(neu)
    }

    /** Vom Sprechpegel: Antwort-Ton laeuft bzw. ist zu Ende. */
    fun ton(an: Boolean) {
        if (an) wechsle(SPRICHT) else if (zustand == SPRICHT) wechsle(nachTon(imGespraech))
    }

    private fun wechsle(neu: String) {
        if (zustand == neu) return
        zustand = neu
        melde()
    }

    /** Sagt dem Launcher Bescheid, dass es etwas Neues gibt. Wirft nie. */
    fun melde() {
        try { app?.contentResolver?.notifyChange(URI, null) } catch (_: Exception) {}
    }

    /** Ist das im Fahrt-Assistenten gewaehlte Auto gerade verbunden? */
    fun imAuto(ctx: Context): Boolean {
        try {
            val p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
            val adresse = p.getString(Fahrt.PREF_AUTO_ADRESSE, "") ?: ""
            if (!Fahrt.an(ctx) || adresse.isEmpty()) return false
            if (Build.VERSION.SDK_INT >= 31 && ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) return false
            val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: return false
            if (!adapter.isEnabled) return false
            val geraet = adapter.getRemoteDevice(adresse)
            // Kein offizieller Weg ohne Umweg ueber Profile; die Methode gibt es
            // seit Jahren unveraendert. Fehlt sie doch, gilt "nicht verbunden".
            return geraet.javaClass.getMethod("isConnected").invoke(geraet) as? Boolean ?: false
        } catch (_: Throwable) {
            return false
        }
    }

    private const val HALTBAR_MS = 20_000L
    private var zuletzt: String? = null
    private var geholt = 0L
    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    }

    /** Uebersicht vom Server als JSON-Text, null wenn nicht erreichbar. */
    @Synchronized
    fun uebersicht(ctx: Context): String? {
        val jetzt = SystemClock.elapsedRealtime()
        if (zuletzt != null && jetzt - geholt < HALTBAR_MS) return zuletzt
        return try {
            val p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
            val key = p.getString("key", "") ?: ""
            val url = ((p.getString("url", "") ?: "").trim().trimEnd('/') + "/launcher/stand").toHttpUrlOrNull()
                ?.newBuilder()?.addQueryParameter("e2e", if (Krypto.aktiv(ctx)) "1" else "0")?.build()
            if (url == null || key.isEmpty()) return null
            client.newCall(
                Request.Builder().url(url).addHeader("X-Key", key)
                    .addHeader("ngrok-skip-browser-warning", "true").get().build()
            ).execute().use { r ->
                if (!r.isSuccessful) return null
                val text = Krypto.auspacken(ctx, JSONObject(r.body?.string() ?: "{}")).toString()
                zuletzt = text
                geholt = jetzt
                text
            }
        } catch (_: Exception) {
            null
        }
    }
}

/** Prueft Paketname UND Signatur: Nur Franks eigener Launcher gilt. */
object LauncherPruefung {
    fun echt(ctx: Context, paket: String?): Boolean {
        if (paket != RufActivity.LAUNCHER || Build.VERSION.SDK_INT < 28) return false
        return try {
            ctx.packageManager.hasSigningCertificate(
                paket, RufActivity.hexZuBytes(RufActivity.LAUNCHER_ZERTIFIKAT), PackageManager.CERT_INPUT_SHA256
            )
        } catch (_: Exception) {
            false
        }
    }
}

/** Auskunft fuer den Launcher. Android nennt den Aufrufer verlaesslich. */
class LauncherProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        LauncherStand.app = context?.applicationContext
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        if (!LauncherPruefung.echt(ctx, callingPackage)) throw SecurityException("nur fuer den Jarvis Launcher")
        // Ab hier mit den Rechten der App weiterarbeiten (Bluetooth-Abfrage).
        val marke = android.os.Binder.clearCallingIdentity()
        try {
            return when (method) {
                "zustand" -> Bundle().apply {
                    putString("zustand", LauncherStand.zustand)
                    putBoolean("auto", LauncherStand.imAuto(ctx))
                    putString("zahlen", JSONObject(MeldungsZaehler.zahlen).toString())
                }
                "uebersicht" -> Bundle().apply { putString("json", LauncherStand.uebersicht(ctx)) }
                "heim" -> Bundle().apply { putString("uri", Zuhause.zielText(ctx)?.let { Navigation.mapsUri(it) }) }
                else -> null
            }
        } finally {
            android.os.Binder.restoreCallingIdentity(marke)
        }
    }

    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(u: Uri): String? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<out String>?): Int = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int = 0
}
