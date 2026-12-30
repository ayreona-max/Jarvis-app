package com.jarvis.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Bundle
import android.util.Base64
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Etappe 2, Schicht 1: Sprechen mit Jarvis.
 * - Text senden bleibt erhalten (Schicht 0).
 * - NEU: Aufnahme-Knopf -> Mikrofon aufnehmen (MediaRecorder, .m4a) ->
 *   multipart-Upload an /assistant -> Antwort als Text anzeigen UND
 *   Jarvis' Stimmantwort (audio_base64 vom Server) abspielen.
 * Beide Wege laufen jetzt ueber OkHttp (ein HTTP-Client, multipart).
 */
class MainActivity : AppCompatActivity() {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)   // Whisper + Antwort kann dauern
        .build()

    private var recorder: MediaRecorder? = null
    private var audioFile: File? = null
    private var isRecording = false
    private var player: MediaPlayer? = null

    // Live-Diagnose des "Hey Jarvis"-Dienstes: Der Dienst schreibt seinen
    // Zustand (laeuft / Erkennungswert / Fehler im Klartext) in die
    // SharedPreferences, wir zeigen ihn jede Sekunde an. Ohne das waren
    // Dienst-Fehler auf dem Handy komplett unsichtbar (v0.6-Lektion).
    private val statusHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var statusView: TextView? = null
    private val statusRunnable = object : Runnable {
        override fun run() {
            val prefs = getSharedPreferences("jarvis", Context.MODE_PRIVATE)
            if (prefs.getBoolean("wake_aktiv", false)) {
                val status = prefs.getString("wake_status", "") ?: ""
                // Lebenszeichen pruefen: Der Dienst meldet sich beim Lauschen
                // etwa alle 2,5 s. Bleibt das laenger aus, LÄUFT ER NICHT –
                // dann darf hier nicht die alte Meldung stehen bleiben und
                // Betrieb vortäuschen (genau dieser Trugschluss kostete am
                // 25.07.2026 Zeit: Knopf auf "aktiv", aber nichts lauschte).
                val letztes = prefs.getLong("wake_heartbeat", 0L)
                val alter = System.currentTimeMillis() - letztes
                // 60 s Toleranz: Der Dienst meldet sich alle 5 s. Grosszuegig
                // gewaehlt, damit eine kurz angehaltene Hintergrund-Aktivitaet
                // (Handy im Tiefschlaf, gerade aufgeweckt) keinen Fehlalarm
                // ausloest – ein wirklich beendeter Dienst faellt trotzdem
                // binnen einer Minute auf.
                // Version mit anzeigen: Nach einem Sideload-Update war bisher
                // nicht erkennbar, ob die neue Fassung wirklich laeuft - man
                // musste in die Android-Einstellungen (Rueckmeldung vom
                // 26.07.2026).
                val version = "v" + BuildConfig.VERSION_NAME
                zeigeLauschZeile(true, letztes > 0L && alter > 60_000)
                statusView?.text = when {
                    letztes > 0L && alter > 60_000 ->
                        "$version: LÄUFT NICHT (${alter / 1000}s) – neu aktivieren."
                    status.isEmpty() -> "$version: noch keine Meldung"
                    else -> "$version: $status"
                }
                statusHandler.postDelayed(this, 1000)
            } else {
                statusView?.text = ""
                zeigeLauschZeile(false)
            }
        }
    }

    private var lauschZeile: TextView? = null

    /** Kurze Zeile unter dem Gesicht: lauscht "Hey Jarvis" gerade? */
    private fun zeigeLauschZeile(aktiv: Boolean, laeuftNicht: Boolean = false) {
        lauschZeile?.text = when {
            laeuftNicht -> "\u25CB Hey Jarvis l\u00E4uft nicht"
            aktiv -> "\u25CF Hey Jarvis lauscht"
            else -> "\u25CB Hey Jarvis aus"
        }
    }

    /** Klappbares Thema in den Einstellungen: Tipp auf die Kopfzeile oeffnet
     *  oder schliesst den Inhalt, der Pfeil am Rand zeigt den Zustand. */
    private fun abschnitt(kopfId: Int, koerperId: Int, offen: Boolean) {
        val kopf = findViewById<TextView>(kopfId)
        val koerper = findViewById<android.view.View>(koerperId)
        fun zeige(auf: Boolean) {
            koerper.visibility = if (auf) android.view.View.VISIBLE else android.view.View.GONE
            kopf.setCompoundDrawablesRelativeWithIntrinsicBounds(
                0, 0, if (auf) R.drawable.ic_chevron_oben else R.drawable.ic_chevron_unten, 0
            )
        }
        zeige(offen)
        kopf.setOnClickListener { zeige(koerper.visibility != android.view.View.VISIBLE) }
    }

    private lateinit var urlField: EditText
    private lateinit var keyField: EditText
    private lateinit var e2eField: EditText
    private lateinit var textField: EditText
    private lateinit var answerView: TextView
    private lateinit var talkButton: Button
    private lateinit var hudView: GesichtView

    // --- App-Sperre: Fingerabdruck oder Geraete-PIN, unabhaengig von der
    // Handy-Entsperrung. Schuetzt vor kurzem Zugriff aufs entsperrte Handy
    // (04.08.2026, Franks Wunsch) - schuetzt NICHT gegen einen abgefangenen
    // Zugangsschluessel, das war bewusst nicht das Ziel. ---
    private lateinit var sperrschirm: android.view.View

    /** Bis zu diesem Zeitpunkt (System.currentTimeMillis()) gilt die App als
     *  entsperrt. Long.MAX_VALUE bedeutet "Sperre wird nicht durchgesetzt"
     *  (siehe zeigeSperrschirmFallsNoetig). */
    private var entsperrtBis = 0L

    /** Kurze Gnadenfrist nach erfolgreicher Entsperrung: Wer kurz zu einem
     *  Messenger wechselt, um einen Schluessel zu kopieren, und dann
     *  zurueckkommt, soll nicht sofort erneut den Finger auflegen muessen.
     *  Laenger sollte es nicht sein - das Schutzziel ist genau dieses kurze
     *  Zeitfenster. */
    private val SPERR_GNADENFRIST_MS = 60_000L

    /**
     * Zeigt den Sperrschirm und stoesst die Pruefung an - oder blendet ihn
     * aus, wenn die Gnadenfrist noch laeuft. Wird bei JEDEM onResume
     * aufgerufen, auch beim allerersten Start.
     */
    private fun zeigeSperrschirmFallsNoetig() {
        if (System.currentTimeMillis() < entsperrtBis) {
            sperrschirm.visibility = android.view.View.GONE
            return
        }
        sperrschirm.visibility = android.view.View.VISIBLE

        val manager = androidx.biometric.BiometricManager.from(this)
        val verfuegbar = manager.canAuthenticate(
            androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
        )
        if (verfuegbar != androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS) {
            // Weder Fingerabdruck noch Geraete-PIN eingerichtet: Die Sperre
            // laesst sich dann technisch nicht durchsetzen. Lieber offen
            // lassen, als Frank aus seiner eigenen App auszusperren - er
            // bekommt stattdessen einen Hinweis.
            sperrschirm.visibility = android.view.View.GONE
            entsperrtBis = Long.MAX_VALUE
            answerView.text = "Hinweis: Für die App-Sperre braucht dein Handy einen " +
                "Fingerabdruck oder eine Geräte-PIN. Ohne das bleibt Jarvis ungesperrt."
            return
        }

        val executor = ContextCompat.getMainExecutor(this)
        val prompt = androidx.biometric.BiometricPrompt(
            this, executor,
            object : androidx.biometric.BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: androidx.biometric.BiometricPrompt.AuthenticationResult
                ) {
                    entsperrtBis = System.currentTimeMillis() + SPERR_GNADENFRIST_MS
                    sperrschirm.visibility = android.view.View.GONE
                }
                // onAuthenticationError (z. B. abgebrochen) und
                // onAuthenticationFailed (falscher Finger) werden bewusst
                // NICHT behandelt: Der Sperrschirm bleibt einfach stehen,
                // der Button erlaubt jederzeit einen neuen Versuch.
            }
        )
        // setNegativeButtonText darf NICHT gesetzt werden, wenn
        // DEVICE_CREDENTIAL erlaubt ist - Android wirft sonst eine
        // Ausnahme. Der Rueckweg ist hier die System-eigene Abbrechen-Geste.
        val info = androidx.biometric.BiometricPrompt.PromptInfo.Builder()
            .setTitle("Jarvis entsperren")
            .setAllowedAuthenticators(
                androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
        prompt.authenticate(info)
    }

    // --- Kamera ("Zeigen/Scannen"): System-Kamera macht das Foto in voller
    // Aufloesung in eine FileProvider-Datei, danach wird es verkleinert und
    // an Jarvis geschickt. Eine Frage im Nachrichten-Feld geht mit. ---
    private var fotoRoh: File? = null

    // v0.64 Fahrt-Assistent: Bluetooth-Erlaubnis (Android 12+), danach die
    // Auswahl des Autos.
    private val bluetoothErlaubnis =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { erteilt ->
            if (erteilt) zeigeAutoAuswahl()
            else findViewById<android.widget.TextView>(R.id.fahrtInfo).text =
                "Ohne Bluetooth-Erlaubnis kann Jarvis das Auto nicht erkennen."
        }

    /** Zeigt die gekoppelten Bluetooth-Geraete; das gewaehlte gilt als "das Auto". */
    @android.annotation.SuppressLint("MissingPermission")
    private fun zeigeAutoAuswahl() {
        val info = findViewById<android.widget.TextView>(R.id.fahrtInfo)
        val geraete = try {
            val bm = getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager
            bm.adapter?.bondedDevices?.toList().orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        if (geraete.isEmpty()) {
            info.text = "Keine gekoppelten Bluetooth-Geräte gefunden - Handy zuerst mit dem Auto koppeln."
            return
        }
        val namen = geraete.map { it.name ?: it.address }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("Welches ist dein Auto?")
            .setItems(namen) { _, i ->
                getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
                    .putString(Fahrt.PREF_AUTO_ADRESSE, geraete[i].address)
                    .putString(Fahrt.PREF_AUTO_NAME, namen[i])
                    .apply()
                info.text = Fahrt.infoText(this)
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private val takePicture =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
            val roh = fotoRoh
            if (!ok || roh == null || !roh.exists() || roh.length() == 0L) {
                answerView.text = "Kein Foto aufgenommen."
                return@registerForActivityResult
            }
            answerView.text = "Foto wird vorbereitet …"
            val frage = textField.text.toString().trim()
            thread {
                val klein = skaliereFoto(roh)
                if (klein == null) {
                    runOnUiThread { answerView.text = "Foto konnte nicht verarbeitet werden." }
                } else {
                    runOnUiThread { answerView.text = "Sende …" }
                    requestJarvis(
                        text = if (frage.isEmpty()) null else frage,
                        audio = null,
                        image = klein,
                    )
                }
            }
        }

    // Wird die Berechtigung gerade erst erteilt, muss nicht bis zum naechsten
    // taeglichen WorkManager-Lauf gewartet werden - ein sofortiger
    // OneTimeWorkRequest holt den ersten Sync gleich nach. Sind nicht alle
    // sieben noetigen Rechte dabei (z.B. nur ein Teil erlaubt), passiert
    // nichts - der naechste periodische Lauf prueft erneut, siehe
    // Fitness.hatAlleBerechtigungen.
    private val fitnessBerechtigungsLauncher =
        registerForActivityResult(Fitness.berechtigungsVertrag()) { erteilte ->
            if (erteilte.containsAll(Fitness.benoetigteBerechtigungen())) {
                WorkManager.getInstance(this).enqueue(
                    OneTimeWorkRequestBuilder<FitnessSyncWorker>().build()
                )
            }
        }

    /**
     * Haelt die Ursache eines Absturzes fest, damit sie beim naechsten Start
     * ANGEZEIGT werden kann.
     *
     * Anlass (04.08.2026): Beim Senden verschwand die App wortlos. Ein
     * Absturz in einem Hintergrund-Thread beendet den Prozess sofort - ohne
     * Meldung, ohne Spur, und ohne Java-Werkzeugkette am Rechner ist er von
     * aussen nicht zu sehen. Statt weiter zu raten, schreibt die App jetzt
     * selbst auf, woran sie gestorben ist.
     */
    private fun merkeAbstuerze() {
        val vorheriger = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, fehler ->
            try {
                val spur = StringBuilder("${fehler::class.java.simpleName}: ${fehler.message}\n")
                spur.append("Thread: ${thread.name}\n")
                fehler.stackTrace.take(8).forEach { spur.append("  bei $it\n") }
                var ursache = fehler.cause
                var tiefe = 0
                while (ursache != null && tiefe < 3) {
                    spur.append("Ursache: ${ursache::class.java.simpleName}: ${ursache.message}\n")
                    ursache = ursache.cause
                    tiefe++
                }
                getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                    .edit().putString("letzter_absturz", spur.toString()).commit()
            } catch (_: Throwable) {
            }
            vorheriger?.uncaughtException(thread, fehler)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        merkeAbstuerze()
        // Hintergrundabruf des Postfachs anmelden - unabhaengig vom
        // Weckwort-Dienst, siehe PostfachSyncWorker. KEEP-Policy macht das
        // hier bei jedem App-Start sicher wiederholbar.
        PostfachSyncWorker.registriere(this)
        FitnessSyncWorker.registriere(this)
        lifecycleScope.launch {
            try {
                if (Fitness.verfuegbar(this@MainActivity) && !Fitness.hatAlleBerechtigungen(this@MainActivity)) {
                    fitnessBerechtigungsLauncher.launch(Fitness.erbetenBerechtigungen())
                }
            } catch (_: Exception) {
                // Optionales Feature - darf den App-Start nie zum Absturz bringen
                // (z.B. RemoteException waehrend eines Health-Connect-Modul-Updates),
                // gleiches Muster wie Standort.kt bei einem anderen optionalen Recht.
            }
        }
        setContentView(R.layout.activity_main)

        urlField = findViewById(R.id.serverUrl)
        keyField = findViewById(R.id.accessKey)
        e2eField = findViewById(R.id.e2eKey)
        textField = findViewById(R.id.messageText)
        answerView = findViewById(R.id.answerView)
        talkButton = findViewById(R.id.talkButton)
        hudView = findViewById(R.id.hudView)
        statusView = findViewById(R.id.wakeStatusView)
        lauschZeile = findViewById(R.id.lauschZeile)
        zeigeLauschZeile(getSharedPreferences("jarvis", Context.MODE_PRIVATE).getBoolean("wake_aktiv", false))
        val sendButton = findViewById<Button>(R.id.sendButton)

        sperrschirm = findViewById(R.id.sperrschirm)
        findViewById<Button>(R.id.entsperrenButton).setOnClickListener {
            zeigeSperrschirmFallsNoetig()
        }

        // URL und Schluessel merken - nur einmal eintippen.
        val prefs = getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        urlField.setText(prefs.getString("url", ""))
        keyField.setText(prefs.getString("key", ""))
        e2eField.setText(prefs.getString(Krypto.FELD, ""))

        // Benachrichtigungs-Berechtigung fuer den Hintergrundabruf (Postfach-
        // SyncWorker, ab Android 13 noetig): Bisher wurde POST_NOTIFICATIONS
        // nur beim Aktivieren von "Hey Jarvis" abgefragt - wer das nie
        // einschaltet, wurde nie gefragt, und Postfach.benachrichtigen()
        // lief seither wortlos ins Leere, obwohl der Hintergrundabruf selbst
        // funktionierte (Fund aus dem Abschluss-Review von
        // PLAN-POSTFACH-HINTERGRUNDABRUF-UMSETZUNG.md, 14.08.2026). Deshalb
        // hier einmalig UND unabhaengig vom Weckwort-Knopf fragen - das Flag
        // sorgt dafuer, dass es wirklich nur einmal im App-Leben passiert,
        // egal ob erlaubt oder abgelehnt.
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("postfach_benachrichtigung_gefragt", false)
        ) {
            prefs.edit().putBoolean("postfach_benachrichtigung_gefragt", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4)
        }

        // Ist die App beim letzten Mal abgestuerzt, steht die Ursache hier -
        // einmal anzeigen, dann vergessen.
        prefs.getString("letzter_absturz", "")?.takeIf { it.isNotEmpty() }?.let { spur ->
            answerView.text = "Beim letzten Versuch ist die App abgestürzt:\n\n$spur"
            prefs.edit().remove("letzter_absturz").apply()
        }

        // Zugangsdaten standardmaessig ZU. Sie werden nur einmal je
        // Installation gebraucht, stehen aber ganz oben und landen sonst auf
        // jedem Screenshot - und Screenshots sind das wichtigste
        // Diagnosewerkzeug im Alltag.
        // Beim ERSTEN Start (nichts gespeichert) klappt der Bereich von selbst
        // auf, sonst stuende man vor einer App ohne sichtbare Eingabefelder.
        val nochNichtEingerichtet = (prefs.getString("url", "") ?: "").isEmpty()

        // v0.82: Einstellungen nach Themen sortiert, jedes Thema klappt einzeln
        // auf. Die Zugangsdaten sind beim ersten Start von selbst offen.
        abschnitt(R.id.kopfHey, R.id.koerperHey, false)
        abschnitt(R.id.kopfMikro, R.id.koerperMikro, false)
        abschnitt(R.id.kopfAuto, R.id.koerperAuto, false)
        abschnitt(R.id.kopfWa, R.id.koerperWa, false)
        abschnitt(R.id.kopfStandort, R.id.koerperStandort, false)
        abschnitt(R.id.kopfZugang, R.id.zugangBereich, nochNichtEingerichtet)

        // v0.81: Zugangsdaten, Hey-Jarvis-/Sync-Knopf und die Kacheln stehen
        // alle hinter dem Zahnrad oben rechts, standardmaessig zu. Beim
        // ersten Start (noch nichts eingerichtet) ist der Block offen, sonst
        // waeren die Eingabefelder nicht zu sehen.
        val einstellungenBlock = findViewById<android.widget.LinearLayout>(R.id.einstellungenBlock)
        val einstellungenToggle = findViewById<android.view.View>(R.id.einstellungenToggle)
        if (nochNichtEingerichtet) einstellungenBlock.visibility = android.view.View.VISIBLE
        einstellungenToggle.setOnClickListener {
            val auf = einstellungenBlock.visibility != android.view.View.VISIBLE
            einstellungenBlock.visibility =
                if (auf) android.view.View.VISIBLE else android.view.View.GONE
        }

        sendButton.setOnClickListener {
            val msg = textField.text.toString().trim()
            if (msg.isEmpty()) { answerView.text = "Bitte eine Nachricht eingeben."; return@setOnClickListener }
            if (!checkFields()) return@setOnClickListener
            answerView.text = "Sende …"
            thread { requestJarvis(text = msg, audio = null) }
        }

        talkButton.setOnClickListener {
            if (isRecording) {
                stopAndSend()
            } else {
                startRecording()
            }
        }

        findViewById<Button>(R.id.cameraButton).setOnClickListener {
            if (!checkFields()) return@setOnClickListener
            try {
                val f = File(cacheDir, "foto_roh.jpg")
                if (f.exists()) f.delete()
                fotoRoh = f
                val uri = FileProvider.getUriForFile(this, "com.jarvis.app.fileprovider", f)
                takePicture.launch(uri)
            } catch (e: Exception) {
                answerView.text = "Kamera konnte nicht gestartet werden: ${e.message}"
            }
        }

        // --- v0.42: Nachfass-Fenster ein/aus ---------------------------------
        // Aus = nach einer Antwort geht das Mikrofon nicht mehr auf, jede Frage
        // braucht "Hey Jarvis". Der Dienst liest den Wert vor jedem Fenster neu.
        val nachfassSchalter = findViewById<android.widget.CheckBox>(R.id.nachfassSchalter)
        nachfassSchalter.isChecked = WakeWordService.nachfassAn(this)
        nachfassSchalter.setOnCheckedChangeListener { _, an ->
            getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
                .putBoolean(WakeWordService.PREF_NACHFASS_AN, an).apply()
        }

        // --- v0.52: Morgen-Wetter automatisch vorlesen ------------------------
        val vorlesenSchalter = findViewById<android.widget.CheckBox>(R.id.vorlesenSchalter)
        vorlesenSchalter.isChecked = Vorlesen.an(this)
        vorlesenSchalter.setOnCheckedChangeListener { _, an ->
            getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
                .putBoolean(Vorlesen.PREF_AN, an).apply()
        }

        // --- v0.51: Mikrofon-Verstaerkung + Spracherkennungs-Eingang ----------
        // Der Dienst liest die Verstaerkung bei jedem Block neu, der Regler
        // wirkt also sofort. Der Eingang wird beim Start des AudioRecord
        // gewaehlt - dafuer startet der Lausch-Dienst bei Aenderung neu.
        val micPrefs = getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        val micLabel = findViewById<TextView>(R.id.micLabel)
        val micRegler = findViewById<android.widget.SeekBar>(R.id.micRegler)
        val micEingang = findViewById<android.widget.CheckBox>(R.id.micSpracheingang)
        micRegler.max = Mikrofon.maxStellung()
        micRegler.progress = Mikrofon.faktorZuStellung(Mikrofon.verstaerkung(this))
        micLabel.text = "Mikrofon-Verstärkung: " + Mikrofon.faktorText(Mikrofon.verstaerkung(this))
        micRegler.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar?, stellung: Int, vonNutzer: Boolean) {
                val faktor = Mikrofon.stellungZuFaktor(stellung)
                micLabel.text = "Mikrofon-Verstärkung: " + Mikrofon.faktorText(faktor)
                if (vonNutzer) {
                    micPrefs.edit().putFloat(Mikrofon.PREF_VERSTAERKUNG, faktor).apply()
                }
            }
            override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
        })
        micEingang.isChecked = Mikrofon.spracheingang(this)
        micEingang.setOnCheckedChangeListener { _, an ->
            micPrefs.edit().putBoolean(Mikrofon.PREF_SPRACHEINGANG, an).apply()
            if (micPrefs.getBoolean("wake_aktiv", false)) {
                try {
                    stopService(Intent(this, WakeWordService::class.java))
                    ContextCompat.startForegroundService(
                        this, Intent(this, WakeWordService::class.java)
                    )
                } catch (_: Exception) {
                }
            }
        }

        val micEntstoerung = findViewById<android.widget.CheckBox>(R.id.micEntstoerung)
        micEntstoerung.isChecked = Mikrofon.entstoerung(this)
        micEntstoerung.setOnCheckedChangeListener { _, an ->
            micPrefs.edit().putBoolean(Mikrofon.PREF_ENTSTOERUNG, an).apply()
            if (micPrefs.getBoolean("wake_aktiv", false)) {
                try {
                    stopService(Intent(this, WakeWordService::class.java))
                    ContextCompat.startForegroundService(
                        this, Intent(this, WakeWordService::class.java)
                    )
                } catch (_: Exception) {
                }
            }
        }

        // --- v0.65: Mikrofon abgeben, wenn eine andere App aufnimmt -------------
        val micAbgeben = findViewById<android.widget.CheckBox>(R.id.micAbgeben)
        micAbgeben.isChecked = Fremdaufnahme.an(this)
        micAbgeben.setOnCheckedChangeListener { _, an ->
            micPrefs.edit().putBoolean(Fremdaufnahme.PREF, an).apply()
            Fremdaufnahme.einschalten(this)
        }

        // --- v0.63: "Ja, Master." nach dem Weckwort ----------------------------
        val bestaetigungAn = findViewById<android.widget.CheckBox>(R.id.bestaetigungAn)
        bestaetigungAn.isChecked = Bestaetigung.an(this)
        bestaetigungAn.setOnCheckedChangeListener { _, an ->
            micPrefs.edit().putBoolean(Bestaetigung.PREF, an).apply()
        }

        // --- v0.62: Nur zu Hause lauschen --------------------------------------
        val zuhauseNur = findViewById<android.widget.CheckBox>(R.id.zuhauseNur)
        val zuhauseSetzen = findViewById<android.widget.Button>(R.id.zuhauseSetzen)
        val zuhauseInfo = findViewById<android.widget.TextView>(R.id.zuhauseInfo)
        zuhauseInfo.text = Zuhause.infoText(this)
        zuhauseNur.isChecked = Zuhause.eingeschaltet(this)
        zuhauseNur.setOnCheckedChangeListener { _, an ->
            micPrefs.edit().putBoolean(Zuhause.PREF_NUR, an).apply()
            Zuhause.zuruecksetzen()
            if (an && !Zuhause.gesetzt(this)) {
                zuhauseInfo.text = "Bitte zu Hause auf \"Hier ist zuhause\" tippen, sonst lauscht Jarvis überall."
            } else {
                zuhauseInfo.text = Zuhause.infoText(this)
            }
        }
        zuhauseSetzen.setOnClickListener {
            zuhauseInfo.text = "Ort wird bestimmt … (bis zu 20 Sekunden)"
            Standort.anstossen(this)
            kotlin.concurrent.thread {
                val text = try {
                    Zuhause.hierMerken(applicationContext)
                } catch (t: Throwable) {
                    "Fehler beim Bestimmen des Ortes: $t"
                }
                runOnUiThread { zuhauseInfo.text = text }
            }
        }

        // --- v0.64: Fahrt-Assistent im Auto --------------------------------------
        val fahrtAn = findViewById<android.widget.CheckBox>(R.id.fahrtAn)
        val fahrtArbeit = findViewById<android.widget.EditText>(R.id.fahrtArbeit)
        val fahrtInfo = findViewById<android.widget.TextView>(R.id.fahrtInfo)
        fahrtAn.isChecked = Fahrt.an(this)
        fahrtArbeit.setText(Fahrt.arbeitsadresse(this))
        fahrtInfo.text = Fahrt.infoText(this)
        fahrtAn.setOnCheckedChangeListener { _, an ->
            micPrefs.edit().putBoolean(Fahrt.PREF_AN, an).apply()
            fahrtInfo.text = Fahrt.infoText(this)
        }
        fahrtArbeit.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                micPrefs.edit().putString(Fahrt.PREF_ARBEIT, s?.toString() ?: "").apply()
                fahrtInfo.text = Fahrt.infoText(this@MainActivity)
            }
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
        })
        findViewById<android.widget.Button>(R.id.fahrtAutoWahl).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 31 &&
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) {
                bluetoothErlaubnis.launch(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                zeigeAutoAuswahl()
            }
        }
        findViewById<android.widget.Button>(R.id.fahrtEinblenden).setOnClickListener {
            try {
                startActivity(
                    Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Exception) {
                fahrtInfo.text = "Die Einstellung liess sich nicht öffnen - bitte in den Android-Einstellungen " +
                    "unter Apps → Jarvis → \"Über anderen Apps einblenden\" erlauben."
            }
        }

        // --- v0.45: WhatsApp-Antwortvorschlaege --------------------------------
        val waSchalter = findViewById<android.widget.CheckBox>(R.id.waSchalter)
        val waKontakte = findViewById<android.widget.EditText>(R.id.waKontakte)
        val waZugriff = findViewById<android.widget.Button>(R.id.waZugriff)
        val waPrefs = getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        waSchalter.isChecked = WhatsAppAssistent.an(this)
        waKontakte.setText(waPrefs.getString(WhatsAppAssistent.PREF_KONTAKTE, ""))
        waSchalter.setOnCheckedChangeListener { _, an ->
            waPrefs.edit().putBoolean(WhatsAppAssistent.PREF_AN, an).apply()
            if (an && !WhatsAppAssistent.zugriffErteilt(this)) {
                startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
            }
        }
        waKontakte.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                waPrefs.edit().putString(WhatsAppAssistent.PREF_KONTAKTE, s?.toString() ?: "").apply()
            }
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
        })
        findViewById<android.widget.Button>(R.id.waProtokollKnopf).setOnClickListener {
            val t = findViewById<android.widget.TextView>(R.id.waStatus)
            t.visibility = if (t.visibility == android.view.View.VISIBLE)
                android.view.View.GONE else android.view.View.VISIBLE
            zeigeWaStatus()
        }
        zeigeWaStatus()
        waZugriff.setOnClickListener {
            startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
        }

        // --- v0.31: Standort mitschicken -----------------------------------
        // Zwei Schalter muessen an sein: die Android-Berechtigung UND dieser
        // hier. Wird er angetippt, ohne dass die Berechtigung vorliegt, fragt
        // Android danach; wird abgelehnt, bleibt der Haken einfach aus.
        val standortSchalter = findViewById<android.widget.CheckBox>(R.id.standortSchalter)
        standortSchalter.isChecked = Standort.eingeschaltet(this) && Standort.erlaubt(this)
        standortSchalter.setOnClickListener {
            if (standortSchalter.isChecked && !Standort.erlaubt(this)) {
                standortSchalter.isChecked = false
                requestPermissions(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    ), 3
                )
                answerView.text = "Bitte den Standortzugriff erlauben – danach den Haken erneut setzen."
                return@setOnClickListener
            }
            Standort.schalte(this, standortSchalter.isChecked)
            if (standortSchalter.isChecked) {
                Standort.anstossen(this)
                // Der Lausch-Dienst muss neu starten: Er darf nur dann orten,
                // wenn er beim Start als ortender Vordergrunddienst angemeldet
                // wurde (siehe WakeWordService.starteVordergrund).
                if (prefs.getBoolean("wake_aktiv", false)) {
                    try {
                        stopService(Intent(this, WakeWordService::class.java))
                        ContextCompat.startForegroundService(
                            this, Intent(this, WakeWordService::class.java)
                        )
                    } catch (_: Exception) {
                    }
                }
            }
            zeigeStandort()
        }

        // --- "Hey Jarvis" im Hintergrund: startet/stoppt den Lausch-Dienst.
        // Seit v0.6 ueber openWakeWord - KEIN Picovoice-AccessKey mehr noetig
        // (Picovoice hat sein kostenloses Konto zum 30.06.2026 abgeschafft).
        val wakeButton = findViewById<Button>(R.id.wakeButton)

        fun setzeWakeText() {
            val aktiv = prefs.getBoolean("wake_aktiv", false)
            // Kurzes Label statt ganzer Saetze - passt jetzt unter ein
            // Icon in der Icon-Leiste (23.08.2026, siehe
            // PLAN-JARVIS-APP-REDESIGN.md). Der ausfuehrliche Status steht
            // weiterhin in wakeStatusView (siehe statusRunnable oben).
            wakeButton.text = if (aktiv) "Stopp" else "Hey Jarvis"
            wakeButton.isActivated = aktiv
            zeigeLauschZeile(aktiv)
        }
        setzeWakeText()

        wakeButton.setOnClickListener {
            if (prefs.getBoolean("wake_aktiv", false)) {
                prefs.edit().putBoolean("wake_aktiv", false).apply()
                stopService(Intent(this, WakeWordService::class.java))
                setzeWakeText()
                answerView.text = "Hintergrund-Lauschen gestoppt."
                return@setOnClickListener
            }
            if (!checkFields()) return@setOnClickListener

            // Noetige Berechtigungen: Mikrofon + (ab Android 13) Benachrichtigung
            val fehlend = mutableListOf<String>()
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) fehlend += Manifest.permission.RECORD_AUDIO
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) fehlend += Manifest.permission.POST_NOTIFICATIONS
            if (fehlend.isNotEmpty()) {
                requestPermissions(fehlend.toTypedArray(), 2)
                answerView.text = "Bitte die Berechtigungen erlauben und dann erneut aktivieren."
                return@setOnClickListener
            }

            prefs.edit().putString("wake_status", "").apply()
            // v0.80: Schalter ZUERST - der Dienst beendet sich, wenn er aus ist.
            prefs.edit().putBoolean("wake_aktiv", true).apply()
            ContextCompat.startForegroundService(this, Intent(this, WakeWordService::class.java))
            setzeWakeText()
            answerView.text = "Jarvis lauscht jetzt im Hintergrund. Sagen Sie „Hey Jarvis”, " +
                "warten Sie auf den Piep, und sprechen Sie dann Ihre Frage. " +
                "Der Dienst-Zustand erscheint unter den Knöpfen."
            statusHandler.removeCallbacks(statusRunnable)
            statusHandler.post(statusRunnable)
        }

        // --- Fitness-Sync manuell anstossen: normalerweise laeuft das nur
        // einmal taeglich im Hintergrund (FitnessSyncWorker) - dieser Knopf
        // erlaubt ein sofortiges Nachsynchronisieren, z. B. wenn Werte im
        // Dashboard fehlen. Kein Sperren waehrend des Laufs (wie bei den
        // anderen Knoepfen auch nicht) - ein doppelter Sync ist unschaedlich,
        // der Server macht ein Upsert auf kw_start.
        findViewById<Button>(R.id.syncButton).setOnClickListener {
            answerView.text = "Synchronisiere …"
            lifecycleScope.launch {
                answerView.text = try {
                    Fitness.textFuerSyncErgebnis(
                        Fitness.synchronisiere(this@MainActivity, client)
                    )
                } catch (_: Throwable) {
                    // Die Health-Connect-Lesevorgaenge in synchronisiere()
                    // sind ungeschuetzt (z.B. RemoteException waehrend eines
                    // Health-Connect-Modul-Updates) - ohne dieses catch
                    // wuerde eine solche Ausnahme hier die App abstuerzen
                    // lassen (gleiches Muster wie FitnessSyncWorker.doWork
                    // und onCreate() oben). Eigener Text statt eines
                    // SyncErgebnis-Falls: hier ist der Server gar nicht
                    // beteiligt, "Server nicht erreichbar" waere schlicht
                    // falsch (siehe Fitness.TEXT_LESEFEHLER).
                    Fitness.TEXT_LESEFEHLER
                }
            }
        }
    }

    /**
     * Zeigt an, welchen Ort die App gerade kennt - damit im Alltag ohne
     * Rateraten pruefbar ist, ob die Ortung liefert. Angezeigt wird genau
     * der Text, der an Jarvis geht.
     */
    private fun zeigeStandort() {
        val feld = findViewById<TextView>(R.id.standortInfo) ?: return
        val schalter = findViewById<android.widget.CheckBox>(R.id.standortSchalter)
        schalter?.isChecked = Standort.eingeschaltet(this) && Standort.erlaubt(this)
        feld.text = when {
            !Standort.erlaubt(this) -> "Standort: nicht erlaubt – Jarvis fragt unterwegs nach dem Ort."
            !Standort.eingeschaltet(this) -> "Standort: abgeschaltet."
            else -> {
                val ort = Standort.text(this)
                val alter = Standort.alterMinuten(this)
                when {
                    ort.isNotEmpty() && alter <= 0 -> "Standort: $ort (gerade eben)"
                    ort.isNotEmpty() -> "Standort: $ort (vor $alter Min.)"
                    else -> "Standort: wird ermittelt …"
                }
            }
        }
    }

    /**
     * Skaliert das Kamerafoto auf maximal ~2000 Pixel Kante (haelt es unter
     * dem Server-Limit, reicht fuer Kleingedrucktes auf Etiketten) und
     * wendet die EXIF-Drehung an - sonst kaeme ein hochkant aufgenommenes
     * Dokument um 90 Grad gedreht bei der Auswertung an.
     */
    private fun skaliereFoto(roh: File): File? {
        return try {
            val grenzen = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(roh.absolutePath, grenzen)
            val maxKante = maxOf(grenzen.outWidth, grenzen.outHeight)
            var sample = 1
            while (maxKante / sample > 2000) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            var bmp = BitmapFactory.decodeFile(roh.absolutePath, opts) ?: return null

            val drehung = when (
                ExifInterface(roh.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )
            ) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (drehung != 0f) {
                val m = Matrix().apply { postRotate(drehung) }
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            }

            val ziel = File(cacheDir, "foto_klein.jpg")
            ziel.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            bmp.recycle()
            ziel
        } catch (e: Exception) {
            null
        }
    }

    /** Prueft URL+Key, speichert sie und gibt true zurueck, wenn beides da ist. */
    private fun checkFields(): Boolean {
        val base = urlField.text.toString().trim().trimEnd('/')
        val key = keyField.text.toString().trim()
        if (base.isEmpty() || key.isEmpty()) {
            answerView.text = "Bitte Server-URL und Schluessel ausfuellen."
            return false
        }
        // Die Adresse wird hier geprueft, solange wir noch auf dem
        // Haupt-Thread sind und etwas anzeigen koennen. Frueher fiel ein
        // fehlendes "https://" erst im Hintergrund-Thread auf - dort beendete
        // die Ausnahme wortlos die ganze App.
        if (base.toHttpUrlOrNull() == null) {
            answerView.text =
                "Die Server-URL ist unvollständig. Sie muss mit https:// beginnen, " +
                "zum Beispiel:\nhttps://beispiel-1234.ngrok-free.dev"
            return false
        }
        // Der E2E-Schluessel ist FREIWILLIG: leer bedeutet unverschluesselt
        // wie bisher. Ein offensichtlich falscher Wert wird aber sofort
        // gemeldet statt erst beim naechsten Zuruf - eine verschluckte
        // Antwort waere schwer zuzuordnen.
        val e2e = e2eField.text.toString().trim()
        if (e2e.isNotEmpty()) {
            val laenge = try {
                android.util.Base64.decode(e2e, android.util.Base64.NO_WRAP).size
            } catch (ex: Exception) {
                -1
            }
            if (laenge != 32) {
                answerView.text =
                    "Der E2E-Schlüssel sieht nicht richtig aus (erwartet: 32 Byte als " +
                    "base64, wie von crypto_utils.py erzeugt). Feld leeren = unverschlüsselt."
                return false
            }
        }
        getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
            .putString("url", base).putString("key", key)
            .putString(Krypto.FELD, e2e).apply()
        return true
    }

    // --- Aufnahme -----------------------------------------------------------

    private fun startRecording() {
        if (!checkFields()) return
        // Mikrofon-Berechtigung sicherstellen.
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            answerView.text = "Bitte die Mikrofon-Berechtigung erlauben und dann erneut auf Sprechen tippen."
            return
        }
        try {
            val file = File(cacheDir, "aufnahme.m4a")
            @Suppress("DEPRECATION")
            val rec = MediaRecorder()
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioEncodingBitRate(128000)
            rec.setAudioSamplingRate(44100)
            rec.setOutputFile(file.absolutePath)
            rec.prepare()
            rec.start()
            recorder = rec
            audioFile = file
            isRecording = true
            // Kurzes Label statt ganzem Satz - answerView zeigt die
            // ausfuehrliche Meldung direkt darunter (23.08.2026, siehe
            // PLAN-JARVIS-APP-REDESIGN.md).
            talkButton.text = "Stopp"
            talkButton.isActivated = true
            answerView.text = "Ich höre zu …"
            hudView.setZustand(HudZustand.HOERT_ZU)
        } catch (e: Exception) {
            answerView.text = "Aufnahme konnte nicht starten: ${e.message}"
            releaseRecorder()
        }
    }

    private fun stopAndSend() {
        val file = try {
            recorder?.stop()
            audioFile
        } catch (e: Exception) {
            null
        } finally {
            releaseRecorder()
        }
        talkButton.text = "Sprechen"
        talkButton.isActivated = false
        if (file == null || !file.exists() || file.length() == 0L) {
            hudView.setZustand(HudZustand.RUHT)
            answerView.text = "Die Aufnahme war leer – bitte nochmal versuchen."
            return
        }
        answerView.text = "Sende …"
        thread { requestJarvis(text = null, audio = file) }
    }

    private fun releaseRecorder() {
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        isRecording = false
    }

    // --- Anfrage an den Server ---------------------------------------------

    /** Wertet ein aktion-Feld aus der Assistant-Antwort aus (Navigation oder
     *  Browser) - siehe docs/superpowers/specs/2026-08-24-auto-navigation-design.md.
     *  Unbekannte/fehlende typ-Werte werden stillschweigend ignoriert, damit
     *  ein spaeter hinzukommender Aktions-Typ alte App-Versionen nicht stoert. */
    private fun verarbeiteAktion(aktion: JSONObject) {
        when (aktion.optString("typ")) {
            "navigation" -> Navigation.starten(this, aktion.optString("ziel"))
            "browser" -> Browser.starten(this, aktion.optString("url"))
        }
    }

    private fun requestJarvis(text: String?, audio: File?, image: File? = null) {
        // Ein einziger Aufruf hier deckt alle drei Aufrufer ab (Senden-
        // Knopf, Sprechen-Knopf, Foto) - requestJarvis() ist die
        // gemeinsame Stelle, durch die jede Anfrage laeuft.
        runOnUiThread { hudView.setZustand(HudZustand.DENKT_NACH) }
        val base = urlField.text.toString().trim().trimEnd('/')
        val key = keyField.text.toString().trim()

        // Satzweise Antwort: Jarvis faengt an zu sprechen, sobald der erste
        // Satz steht, statt die komplette Antwort abzuwarten (server-seitig
        // ~4,9 s statt ~9,2 s bis zum ersten Ton). Auch Fotos laufen hier
        // durch: deren Auswertung selbst streamt zwar nicht (Vision braucht
        // die komplette Antwort inkl. Werkzeugen), aber die Vertonung erfolgt
        // blockweise – bei langen Bildbeschreibungen mehrere Sekunden frueher.
        // Kommt kein einziger Block an, faellt es unten auf /assistant
        // zurueck – die Antwort kann also nie ganz ausbleiben.
        // v0.31: Was die App an Ort kennt, geht mit - leer, wenn die Ortung
        // aus oder nicht erlaubt ist (dann fragt Jarvis wie bisher nach).
        val ort = Standort.text(this)

        run {
            // Abgesichert, weil dieser Aufruf in einem Hintergrund-Thread
            // laeuft: Eine Ausnahme, die hier entkommt, beendet die GANZE App
            // ohne Meldung. Schlaegt der Strom fehl, geht es unten auf dem
            // klassischen Weg weiter - der zeigt Fehler sichtbar an.
            val gestreamt = try {
                StreamClient.ask(
                    ctx = this, client = client, base = base, key = key,
                    text = text, audio = audio, cacheDir = cacheDir,
                    blockiereBisGesprochen = false, image = image,
                    standort = ort,
                    onText = { laufend ->
                        runOnUiThread {
                            hudView.setZustand(HudZustand.ANTWORTET)
                            answerView.text = laufend
                        }
                    },
                    onAktion = { aktion -> verarbeiteAktion(aktion) },
                )
            } catch (e: Throwable) {
                false
            }
            if (gestreamt) {
                // Bekannte Ungenauigkeit (bewusst akzeptiert, siehe
                // PLAN-JARVIS-HUD-GESICHT.md): springt zurueck auf RUHT,
                // sobald der Netzwerk-Strom zu Ende ist - nicht erst,
                // wenn die AudioQueue fertig abgespielt hat. Fuer eine
                // exakte Loesung braeuchte StreamClient.AudioQueue einen
                // eigenen "fertig abgespielt"-Meldeweg.
                runOnUiThread { hudView.setZustand(HudZustand.RUHT) }
                return
            }
            runOnUiThread { answerView.text = "Sende … (klassisch)" }
        }
        // Eine Kennung fuer diese Sende-Aktion - bleibt ueber alle Wiederhol-
        // Versuche GLEICH, damit der Server bei einem Retry die schon fertige
        // Antwort zurueckgibt statt neu zu verarbeiten (Idempotenz).
        val requestId = UUID.randomUUID().toString()
        val maxVersuche = 3
        var letzterFehler = ""

        for (versuch in 1..maxVersuche) {
            try {
                val e2e = Krypto.aktiv(this)
                val bodyBuilder = MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart("key", key)
                    .addFormDataPart("request_id", requestId)
                if (e2e) bodyBuilder.addFormDataPart("e2e", "1")
                if (!text.isNullOrEmpty()) bodyBuilder.addFormDataPart(
                    "text", if (e2e) Krypto.verschluesselnText(this, text) else text
                )
                if (ort.isNotEmpty()) bodyBuilder.addFormDataPart(
                    "standort", if (e2e) Krypto.verschluesselnText(this, ort) else ort
                )
                if (audio != null) bodyBuilder.addFormDataPart(
                    "audio", "aufnahme.m4a",
                    if (e2e) Krypto.verschluesselnRoh(this, audio.readBytes())
                        .toRequestBody("audio/mp4".toMediaType())
                    else audio.asRequestBody("audio/mp4".toMediaType())
                )
                if (image != null) bodyBuilder.addFormDataPart(
                    "image", "foto.jpg",
                    if (e2e) Krypto.verschluesselnRoh(this, image.readBytes())
                        .toRequestBody("image/jpeg".toMediaType())
                    else image.asRequestBody("image/jpeg".toMediaType())
                )

                val request = Request.Builder()
                    .url("$base/assistant")
                    .addHeader("ngrok-skip-browser-warning", "true")
                    .post(bodyBuilder.build())
                    .build()

                client.newCall(request).execute().use { resp ->
                    val respBody = resp.body?.string() ?: ""
                    if (!resp.isSuccessful) {
                        runOnUiThread {
                            hudView.setZustand(HudZustand.RUHT)
                            answerView.text = "Fehler ${resp.code}: $respBody"
                        }
                        return
                    }
                    val json = Krypto.auspacken(this, JSONObject(respBody))
                    val answer = json.optString("text", respBody)
                    json.optJSONObject("aktion")?.let { verarbeiteAktion(it) }
                    val audioB64 = if (json.isNull("audio_base64")) null
                                   else json.optString("audio_base64", null)
                    runOnUiThread {
                        hudView.setZustand(HudZustand.ANTWORTET)
                        answerView.text = answer
                    }
                    if (audioB64 != null) {
                        playAudio(audioB64)
                    } else {
                        // Keine Sprachausgabe zu dieser Antwort - kein
                        // Grund, auf ANTWORTET stehen zu bleiben.
                        runOnUiThread { hudView.setZustand(HudZustand.RUHT) }
                    }
                }
                return  // Erfolg
            } catch (e: IOException) {
                // Verbindungsabbruch (z. B. kurzer VPN-Aussetzer). Kurz warten
                // und mit DERSELBEN request_id erneut versuchen.
                letzterFehler = e.message ?: "Verbindung unterbrochen"
                if (versuch < maxVersuche) {
                    runOnUiThread {
                        answerView.text = "Verbindung kurz gestört – ich versuche es erneut … ($versuch)"
                    }
                    try { Thread.sleep(2500) } catch (_: InterruptedException) {}
                }
            } catch (e: Throwable) {
                // Throwable statt Exception: Auch ein Fehler ausserhalb der
                // Exception-Familie darf die App nicht wortlos beenden.
                runOnUiThread {
                    hudView.setZustand(HudZustand.RUHT)
                    answerView.text = "Fehler: ${e::class.java.simpleName}: ${e.message}"
                }
                return
            }
        }
        runOnUiThread {
            hudView.setZustand(HudZustand.RUHT)
            answerView.text = "Verbindung ließ sich nicht stabil aufbauen: $letzterFehler"
        }
    }

    // --- Sprachantwort abspielen -------------------------------------------

    private fun playAudio(b64: String) {
        try {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            val tmp = File(cacheDir, "antwort.mp3")
            tmp.writeBytes(bytes)
            player?.release()
            val mp = MediaPlayer()
            mp.setAudioAttributes(AudioAus.attribute())
            mp.setDataSource(tmp.absolutePath)
            var pegelAbgriff: android.media.audiofx.Visualizer? = null
            mp.setOnCompletionListener {
                Sprechpegel.freigeben(pegelAbgriff)
                Sprechpegel.setzeSpielt(false)
                it.release()
                if (player === it) player = null
                // runOnUiThread ist hier IMMER noetig, unabhaengig davon,
                // von welchem Thread aus dieser Callback tatsaechlich
                // feuert (MediaPlayer-Callbacks laufen nur dann sicher
                // auf dem Haupt-Thread, wenn der aufrufende Thread einen
                // Looper hat - der thread{}-Hintergrund-Thread hier hat
                // keinen).
                runOnUiThread { hudView.setZustand(HudZustand.RUHT) }
            }
            mp.prepare()
            pegelAbgriff = Sprechpegel.anhaengen(mp)
            Sprechpegel.setzeSpielt(true)
            mp.start()
            player = mp
        } catch (e: Exception) {
            // Antworttext steht ja schon da - Tonausfall ist nicht schlimm.
            Sprechpegel.setzeSpielt(false)
            runOnUiThread { hudView.setZustand(HudZustand.RUHT) }
        }
    }

    private fun zeigeWaStatus() {
        val t = findViewById<android.widget.TextView>(R.id.waStatus) ?: return
        val knopf = findViewById<android.widget.Button>(R.id.waProtokollKnopf)
        val zugriff = if (WhatsAppAssistent.zugriffErteilt(this)) "Zugriff: an" else "Zugriff: AUS"
        t.text = zugriff + "\n" + WhatsAppAssistent.statusText(this)
        val offen = t.visibility == android.view.View.VISIBLE
        knopf?.text = (if (offen) "WhatsApp-Protokoll ausblenden" else "WhatsApp-Protokoll anzeigen") +
            " ($zugriff)"
    }

    override fun onResume() {
        super.onResume()
        zeigeWaStatus()
        // Als ALLERERSTES: die App-Sperre. Alles danach (Postfach-Inhalte,
        // Statuszeile, Standort) darf erst sichtbar werden, wenn die Pruefung
        // bestanden ist - sonst blitzen sensible Inhalte kurz auf, bevor der
        // Sperrschirm draufgelegt wird.
        zeigeSperrschirmFallsNoetig()
        // SELBSTHEILUNG: Ein App-Update oder ein Neustart des Handys beendet
        // laufende Hintergrunddienste – der Schalter stand danach weiter auf
        // "aktiv", aber es lauschte nichts mehr (genau so am 25.07.2026
        // passiert: "Hey Jarvis" blieb stumm, beim Server kam gar keine
        // Anfrage an). Ist das Lauschen eingeschaltet, wird der Dienst beim
        // Öffnen der App daher vorsorglich neu gestartet. Läuft er bereits,
        // ist das ein No-Op (WakeWordService.starteLauschen steigt bei
        // aktivem Dienst sofort wieder aus).
        val prefs = getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        if (prefs.getBoolean("wake_aktiv", false)) {
            try {
                ContextCompat.startForegroundService(
                    this, Intent(this, WakeWordService::class.java)
                )
            } catch (_: Exception) {
            }
        }
        statusHandler.removeCallbacks(statusRunnable)
        statusHandler.post(statusRunnable)
        // Beim Oeffnen der App gleich einen frischen Ort anstossen (v0.31) -
        // dann steht er schon bereit, wenn direkt danach etwas gefragt wird.
        Standort.anstossen(this)
        // v0.72: "Ja, Master." in Jarvis' eigener Stimme bereitlegen.
        Bestaetigung.aktualisieren(this, client)
        zeigeStandort()
        zeigePostfach()
    }

    /**
     * Zeigt die Nachrichten, die Jarvis von sich aus geschickt hat
     * (Briefings, Manus-Ergebnisse) - seit v0.22 an Telegrams Stelle.
     * Bewusst programmatisch statt mit einer Listen-Mechanik: Es sind
     * hoechstens ein paar Dutzend Eintraege in einer ohnehin scrollenden
     * Seite.
     */
    private fun zeigePostfach() {
        val liste = findViewById<android.widget.LinearLayout>(R.id.postfachListe) ?: return
        liste.removeAllViews()
        val nachrichten = Postfach.alle(this)
        if (nachrichten.isEmpty()) {
            liste.addView(TextView(this).apply {
                text = "Noch nichts. Briefings und fertige Manus-Aufträge landen hier."
                textSize = 13f
                setTypeface(null, android.graphics.Typeface.ITALIC)
            })
            return
        }
        // "Alle löschen" nur zeigen, wenn es etwas zu löschen gibt. Anders als
        // beim Löschen einer einzelnen Nachricht wird hier nachgefragt - ein
        // Fehlgriff würde sonst ein noch ungelesenes Manus-Ergebnis mitnehmen.
        liste.addView(Button(this).apply {
            text = "Alle löschen"
            setOnClickListener {
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("Alle Nachrichten löschen?")
                    .setMessage(
                        "Entfernt ${nachrichten.size} Nachricht(en) aus dieser " +
                        "Anzeige. Jarvis' Gedächtnis bleibt davon unberührt."
                    )
                    .setPositiveButton("Löschen") { _, _ ->
                        Postfach.alleLoeschen(this@MainActivity)
                        zeigePostfach()
                    }
                    .setNegativeButton("Abbrechen", null)
                    .show()
            }
        })
        val format = java.text.SimpleDateFormat("dd.MM., HH:mm", java.util.Locale.GERMANY)
        val dichte = resources.displayMetrics.density
        nachrichten.forEach { n ->
            // Jede Nachricht bekommt jetzt einen eigenen Panel-Wrapper statt
            // drei einzelne Kinder direkt in `liste` zu haengen (23.08.2026,
            // siehe PLAN-JARVIS-APP-REDESIGN.md) - reine Optik, dieselben
            // drei Bestandteile (Titel, Text, Knopfreihe) wie vorher.
            val eintrag = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.postfach_eintrag_background)
                val innenabstand = (10 * dichte).toInt()
                setPadding(innenabstand, innenabstand, innenabstand, innenabstand)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (8 * dichte).toInt() }
            }
            eintrag.addView(TextView(this).apply {
                text = "${n.titel} · ${format.format(java.util.Date(n.zeit))}"
                textSize = 15f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.jarvis_text_primary))
            })
            eintrag.addView(TextView(this).apply {
                text = n.text
                textSize = 15f
                setPadding(0, (4 * dichte).toInt(), 0, 0)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.jarvis_text_primary))
                setTextIsSelectable(true)   // zum Kopieren, z. B. Einkaufsliste
                // Internetadressen antippbar machen (Entscheidung vom
                // 30.07.2026). Bis v0.27 standen Links hier nur als Text -
                // sie mussten abgetippt werden.
                //
                // WICHTIG: Linkify NACH dem Setzen von `text` aufrufen. Die
                // XML-/Property-Variante `autoLink` wirkt nur auf Text, der
                // DANACH gesetzt wird - hier waere sie wirkungslos geblieben.
                // addLinks setzt die LinkMovementMethod gleich mit.
                //
                // Serverseitig entstehen solche Nachrichten NICHT, wenn die
                // Antwort aus dem Postfach gebaut wurde (main._aus_dem_postfach) -
                // ein Link aus einer fremden Mail wird hier also gar nicht
                // erst antippbar.
                android.text.util.Linkify.addLinks(
                    this, android.text.util.Linkify.WEB_URLS
                )
            })
            // Anhören und Löschen nebeneinander, damit eine Nachricht nicht
            // über zwei Knopfreihen auseinanderläuft.
            eintrag.addView(android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                setPadding(0, (6 * dichte).toInt(), 0, 0)
                val audio = n.audioDatei
                if (audio != null && File(audio).exists()) {
                    addView(Button(this@MainActivity).apply {
                        text = "▶ Anhören"
                        setOnClickListener { spieleDatei(audio) }
                    })
                }
                addView(Button(this@MainActivity).apply {
                    text = "Löschen"
                    // Bewusst ohne Rückfrage: Es geht um EINE Zeile in einer
                    // Anzeige, nichts Unwiederbringliches - eine Nachfrage bei
                    // jedem Antippen wäre genau die Zumutung, die am
                    // 27.07. gerügt wurde.
                    setOnClickListener {
                        Postfach.loeschen(this@MainActivity, n.id)
                        zeigePostfach()
                    }
                })
            })
            liste.addView(eintrag)
        }
    }

    /** Spielt eine lokal abgelegte Nachricht (z. B. das Briefing) ab. */
    private fun spieleDatei(pfad: String) {
        try {
            player?.release()
            player = MediaPlayer().apply {
                setAudioAttributes(AudioAus.attribute())
                setDataSource(pfad)
                prepare()
                start()
            }
        } catch (e: Exception) {
            answerView.text = "Konnte die Aufnahme nicht abspielen: $e"
        }
    }

    override fun onPause() {
        super.onPause()
        statusHandler.removeCallbacks(statusRunnable)
        merkeZugangsdaten()
    }

    /**
     * Adresse und Schluessel sofort merken, sobald die App verlassen wird.
     * Bisher wurden sie nur beim Tippen auf Senden/Sprechen/Foto gespeichert:
     * Wer die Adresse nur im Feld aenderte und die App wegwischte, bekam
     * beim naechsten Start wieder die alte. Leere Felder ueberschreiben
     * nichts.
     */
    private fun merkeZugangsdaten() {
        if (!::urlField.isInitialized || !::keyField.isInitialized) return
        val url = urlField.text.toString().trim().trimEnd('/')
        val key = keyField.text.toString().trim()
        val edit = getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
        if (url.isNotEmpty() && url.toHttpUrlOrNull() != null) edit.putString("url", url)
        if (key.isNotEmpty()) edit.putString("key", key)
        edit.apply()
    }

    override fun onDestroy() {
        super.onDestroy()
        statusHandler.removeCallbacks(statusRunnable)
        releaseRecorder()
        try { player?.release() } catch (_: Exception) {}
        player = null
    }
}
