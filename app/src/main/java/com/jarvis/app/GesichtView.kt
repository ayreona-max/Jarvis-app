package com.jarvis.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import kotlin.math.min
import kotlin.random.Random

/**
 * Das sprechende Gesicht (v0.53): ersetzt den Ring. Rundes Gesicht mit
 * goldenem Rand, sieben feste Bilder (ruht/blinzelt, hoert zu, denkt nach,
 * Mund zu/Spalt/halb/weit). Beim Antworten folgt der Mund der echten Stimme
 * (Sprechpegel), ersatzweise einem simulierten Pegel. Gleiche
 * setZustand()-Schnittstelle wie HudView.
 */
class GesichtView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val bilder: Map<GesichtLogik.Bild, Bitmap?> by lazy {
        fun lade(id: Int): Bitmap? = try {
            BitmapFactory.decodeResource(resources, id)
        } catch (_: Throwable) { null }
        mapOf(
            GesichtLogik.Bild.ZU to lade(R.drawable.gesicht_zu),
            GesichtLogik.Bild.SPALT to lade(R.drawable.gesicht_spalt),
            GesichtLogik.Bild.HALB to lade(R.drawable.gesicht_halb),
            GesichtLogik.Bild.WEIT to lade(R.drawable.gesicht_weit),
            GesichtLogik.Bild.DENKT to lade(R.drawable.gesicht_denkt),
            GesichtLogik.Bild.HOERT to lade(R.drawable.gesicht_hoert),
            GesichtLogik.Bild.AUGEN_ZU to lade(R.drawable.gesicht_augen_zu),
        )
    }

    private val bildPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val randPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFC9A227.toInt()
    }
    private val klipp = Path()
    private val ziel = RectF()

    private var zustand = HudZustand.RUHT
    private var pegel = 0f
    private var aktuellesBild = GesichtLogik.Bild.ZU
    private var letzterWechsel = 0L
    private var naechstesBlinzeln = 0L
    private var blinzelEnde = 0L

    private var laeuft = false
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            invalidate()
            if (laeuft) Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) {
            if (!laeuft) {
                laeuft = true
                Choreographer.getInstance().postFrameCallback(frameCallback)
            }
        } else {
            laeuft = false
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        laeuft = false
    }

    /** Muss vom UI-Thread aus aufgerufen werden. */
    fun setZustand(neu: HudZustand) {
        if (neu == zustand) return
        zustand = neu
        if (neu != HudZustand.ANTWORTET) pegel = 0f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val kante = min(width, height).toFloat()
        if (kante <= 0f) return
        val jetzt = SystemClock.uptimeMillis()

        // Laeuft noch Antwort-Audio, obwohl der Netzwerk-Strom laengst zu Ende
        // ist (Zustand schon RUHT), bleibt das Gesicht im Sprechmodus.
        val z = if (zustand == HudZustand.RUHT && Sprechpegel.spielt(jetzt))
            HudZustand.ANTWORTET else zustand

        // Pegel: echt, sonst simuliert (nur beim Antworten).
        if (z == HudZustand.ANTWORTET) {
            val roh = Sprechpegel.aktuell(jetzt) ?: GesichtLogik.simulierterPegel(jetzt)
            pegel = GesichtLogik.glaette(pegel, roh)
        }

        // Blinzeln: im Ruhezustand und in Sprechpausen.
        if (naechstesBlinzeln == 0L) {
            naechstesBlinzeln = jetzt + GesichtLogik.blinzelPauseMs(Random.nextFloat())
        }
        if (jetzt >= naechstesBlinzeln) {
            blinzelEnde = jetzt + GesichtLogik.BLINZEL_DAUER_MS
            naechstesBlinzeln = blinzelEnde + GesichtLogik.blinzelPauseMs(Random.nextFloat())
        }
        val blinzelt = jetzt < blinzelEnde

        val wunsch = GesichtLogik.bildFuer(z, pegel, blinzelt)
        val zustandWechsel = wunsch == GesichtLogik.Bild.DENKT || wunsch == GesichtLogik.Bild.HOERT ||
            aktuellesBild == GesichtLogik.Bild.DENKT || aktuellesBild == GesichtLogik.Bild.HOERT
        if (wunsch != aktuellesBild &&
            (zustandWechsel || GesichtLogik.darfWechseln(letzterWechsel, jetzt))
        ) {
            aktuellesBild = wunsch
            letzterWechsel = jetzt
        }

        val rand = kante * 0.025f
        val mx = width / 2f
        val my = height / 2f
        val r = kante / 2f - rand / 2f
        klipp.reset()
        klipp.addCircle(mx, my, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(klipp)
        val bmp = bilder[aktuellesBild]
        if (bmp != null) {
            ziel.set(mx - r, my - r, mx + r, my + r)
            canvas.drawBitmap(bmp, null, ziel, bildPaint)
        }
        canvas.restore()
        randPaint.strokeWidth = rand
        canvas.drawCircle(mx, my, r, randPaint)
    }
}
