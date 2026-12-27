package com.jarvis.app

import android.media.MediaPlayer
import android.media.audiofx.Visualizer
import android.os.SystemClock

/**
 * Misst die Lautstaerke der gerade gesprochenen Antwort, damit der Mund des
 * Gesichts der echten Stimme folgt. Haengt einen Visualizer an den
 * MediaPlayer. Klappt das nicht (Berechtigung, Geraet), liefert aktuell()
 * null und GesichtView nimmt einen simulierten Pegel.
 */
object Sprechpegel {
    @Volatile private var pegel = 0f
    @Volatile private var stand = 0L
    @Volatile private var spieltBis = 0L

    /** Meldet, ob gerade Antwort-Audio laeuft. Beim Ende bleibt der Mund
     *  noch 500 ms im Sprechmodus (Luecken zwischen zwei Saetzen). */
    fun setzeSpielt(an: Boolean) {
        spieltBis = if (an) Long.MAX_VALUE else SystemClock.uptimeMillis() + 500L
        LauncherStand.ton(an)
    }

    fun spielt(jetztMs: Long = SystemClock.uptimeMillis()): Boolean = jetztMs < spieltBis

    /** Pegel 0..1, solange in der letzten Sekunde etwas HOERBARES gemessen
     *  wurde. Liefert der Visualizer nur Stille (z. B. nach dem ersten
     *  Satz bei manchen Geraeten), gilt das als "keine Messung" und das
     *  Gesicht nimmt den simulierten Pegel. */
    fun aktuell(jetztMs: Long = SystemClock.uptimeMillis()): Float? =
        if (jetztMs - stand <= 1000L) pegel else null

    internal fun melde(p: Float) {
        pegel = p
        if (p > 0.04f) stand = SystemClock.uptimeMillis()
    }

    /** Haengt die Messung an den Spieler (vor start() aufrufen). Gibt den
     *  Visualizer zurueck, den der Aufrufer mit freigeben() beendet - oder
     *  null, wenn es nicht ging. */
    fun anhaengen(mp: MediaPlayer): Visualizer? = try {
        val v = Visualizer(mp.audioSessionId)
        v.enabled = false
        v.captureSize = Visualizer.getCaptureSizeRange()[0].coerceAtLeast(256)
        v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
            override fun onWaveFormDataCapture(vis: Visualizer?, w: ByteArray?, rate: Int) {
                if (w != null) melde(GesichtLogik.pegelAusWelle(w))
            }
            override fun onFftDataCapture(vis: Visualizer?, f: ByteArray?, rate: Int) {}
        }, Visualizer.getMaxCaptureRate() / 2, true, false)
        v.enabled = true
        v
    } catch (_: Throwable) {
        null
    }

    fun freigeben(v: Visualizer?) {
        try { v?.enabled = false } catch (_: Throwable) {}
        try { v?.release() } catch (_: Throwable) {}
    }
}
