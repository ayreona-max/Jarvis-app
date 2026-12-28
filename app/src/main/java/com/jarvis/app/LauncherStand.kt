package com.jarvis.app

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.FileNotFoundException
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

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

    /** Reine Entscheidung (testbar): Hoert Jarvis gerade auf "Hey Jarvis"?
     *  Nein, wenn der Dienst aus ist, nur fuer einen Ruf laeuft oder draussen
     *  pausiert ("Nur zu Hause lauschen"). */
    fun lauscht(dienstLaeuft: Boolean, nurFuerRuf: Boolean, pausiert: Boolean): Boolean =
        dienstLaeuft && !nurFuerRuf && !pausiert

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

    /** v0.75: groesste Kantenlaenge des Kamerabilds. Android begrenzt die
     *  Uebergabe an den Launcher auf rund 1 MB. */
    const val BILD_BREITE = 960
    private const val BILD_MAX_BYTES = 500_000

    /** Reine Rechnung (testbar): Verkleinerung in Zweierschritten, die noch
     *  mindestens [ziel] Bildpunkte Breite laesst. */
    fun teiler(breite: Int, ziel: Int = BILD_BREITE): Int {
        var t = 1
        while (breite / (t * 2) >= ziel) t *= 2
        return t
    }

    /** Kamerabild des 3D-Druckers als JPEG. [nach] = Nummer des zuletzt
     *  gezeigten Bildes, der Server wartet dann kurz auf ein neueres. */
    fun kamerabild(ctx: Context, nach: String?): Bundle? = try {
        val p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        val key = p.getString("key", "") ?: ""
        val bauer = ((p.getString("url", "") ?: "").trim().trimEnd('/') + "/drucker/bild").toHttpUrlOrNull()?.newBuilder()
        nach?.toIntOrNull()?.let { bauer?.addQueryParameter("nach", it.toString()) }
        if (bauer == null || key.isEmpty()) null
        else client.newCall(
            Request.Builder().url(bauer.build()).addHeader("X-Key", key)
                .addHeader("ngrok-skip-browser-warning", "true").get().build()
        ).execute().use { r ->
            val roh = if (r.isSuccessful) r.body?.bytes() else null
            val jpeg = roh?.let { verkleinere(it) }
            if (jpeg == null) null
            else Bundle().apply {
                putByteArray("jpeg", jpeg)
                putString("nr", r.header("X-Bild-Nr"))
                putBoolean("getaktet", getaktet(ctx))
            }
        }
    } catch (_: Exception) {
        null
    }

    /** v0.76: Bildgroesse, Bilder je Sekunde und Guete des Kamerastroms. Im
     *  Mobilfunk kleiner, damit es fluessig bleibt und Daten spart. */
    class Strom(val breite: Int, val bilder: Int, val guete: Int)

    fun stromWahl(gross: Boolean, getaktet: Boolean): Strom = when {
        gross && getaktet -> Strom(640, 10, 50)
        gross -> Strom(960, 15, 65)
        getaktet -> Strom(480, 8, 45)
        else -> Strom(640, 12, 60)
    }

    /**
     * Leitet den Kamerastrom vom Server in [ziel] um: je Bild erst die Laenge
     * (4 Bytes), dann das JPEG. Endet, wenn der Launcher die Leitung schliesst,
     * der Server aufhoert oder das Netz abbricht. Laeuft im eigenen Thread.
     */
    fun leiteStrom(ctx: Context, gross: Boolean, ziel: OutputStream) {
        try {
            DataOutputStream(BufferedOutputStream(ziel, 65_536)).use { aus ->
                val p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                val key = p.getString("key", "") ?: ""
                val w = stromWahl(gross, getaktet(ctx))
                val url = ((p.getString("url", "") ?: "").trim().trimEnd('/') + "/drucker/strom").toHttpUrlOrNull()
                    ?.newBuilder()?.addQueryParameter("breite", w.breite.toString())
                    ?.addQueryParameter("bilder", w.bilder.toString())
                    ?.addQueryParameter("guete", w.guete.toString())?.build()
                if (url == null || key.isEmpty()) return
                client.newCall(
                    Request.Builder().url(url).addHeader("X-Key", key)
                        .addHeader("ngrok-skip-browser-warning", "true").get().build()
                ).execute().use { r ->
                    if (!r.isSuccessful) return
                    val quelle = r.body?.source() ?: return
                    while (true) {
                        val zeile = quelle.readUtf8Line() ?: break
                        if (zeile.isBlank()) continue
                        val jpeg = Base64.decode(JSONObject(zeile).optString("jpeg", ""), Base64.DEFAULT)
                        if (jpeg.isEmpty() || jpeg.size > BILD_MAX_BYTES) continue
                        aus.writeInt(jpeg.size)
                        aus.write(jpeg)
                        aus.flush()
                    }
                }
            }
        } catch (_: Exception) {
            // Launcher hat geschlossen oder Netz weg: einfach enden.
        }
    }

    private fun verkleinere(roh: ByteArray): ByteArray? {
        val mass = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(roh, 0, roh.size, mass)
        if (mass.outWidth <= 0) return null
        val t = teiler(mass.outWidth)
        if (t == 1 && roh.size <= BILD_MAX_BYTES) return roh
        val bild = BitmapFactory.decodeByteArray(roh, 0, roh.size, BitmapFactory.Options().apply { inSampleSize = t }) ?: return null
        val aus = ByteArrayOutputStream()
        bild.compress(Bitmap.CompressFormat.JPEG, 75, aus)
        bild.recycle()
        return aus.toByteArray().takeIf { it.size <= BILD_MAX_BYTES }
    }

    /** Mobilfunk oder begrenztes WLAN? Dann holt der Launcher seltener Bilder. */
    private fun getaktet(ctx: Context): Boolean = try {
        (ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
    } catch (_: Exception) {
        true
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
                    // v0.78: "Hey Jarvis" an oder aus - der Launcher zeigt es am Punkt.
                    putBoolean("lauscht", LauncherStand.lauscht(
                        WakeWordService.laeuft, WakeWordService.nurFuerRuf, Zuhause.pausiertGerade(ctx)))
                    putBoolean("auto", LauncherStand.imAuto(ctx))
                    putBoolean("zahlenAn", MeldungsZaehler.verbunden(ctx))
                    putString("zahlen", JSONObject(MeldungsZaehler.zahlen).toString())
                }
                "uebersicht" -> Bundle().apply { putString("json", LauncherStand.uebersicht(ctx)) }
                "bild" -> LauncherStand.kamerabild(ctx, arg)
                // v0.77: Arbeitsadresse aus den Einstellungen des Fahrt-Assistenten
                "arbeit" -> Bundle().apply {
                    putString("uri", Fahrt.ziel(Fahrt.ART_ARBEIT, Fahrt.arbeitsadresse(ctx), null)?.let { Navigation.mapsUri(it) })
                }
                "heim" -> Bundle().apply { putString("uri", Zuhause.zielText(ctx)?.let { Navigation.mapsUri(it) }) }
                else -> null
            }
        } finally {
            android.os.Binder.restoreCallingIdentity(marke)
        }
    }

    /** v0.76: Kamerastrom als Leitung (content://com.jarvis.app.launcher/kamera). */
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException()
        if (!LauncherPruefung.echt(ctx, callingPackage)) throw SecurityException("nur fuer den Jarvis Launcher")
        if (uri.lastPathSegment != "kamera" || mode != "r") throw FileNotFoundException()
        val gross = uri.getQueryParameter("gross") == "1"
        val (lesen, schreiben) = ParcelFileDescriptor.createPipe()
        thread(name = "launcher-kamera") {
            LauncherStand.leiteStrom(ctx.applicationContext, gross, ParcelFileDescriptor.AutoCloseOutputStream(schreiben))
        }
        return lesen
    }

    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(u: Uri): String? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<out String>?): Int = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int = 0
}
