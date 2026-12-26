package com.jarvis.app

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * v0.69: Pop-up und Jarvis-Knopf im Auto (Franks Wunsch 26.12.2026).
 *
 * Beides wird ueber anderen Apps eingeblendet und braucht dafuer die
 * Berechtigung "Ueber anderen Apps einblenden". Fehlt sie, passiert hier
 * nichts - die antippbare Benachrichtigung (Navigation.zeigeFrage) bleibt der
 * Rueckfall. Jeder Fehler bleibt still: Im Auto soll Jarvis nie stoeren.
 *
 *  - Pop-up: Frage mit "Navigation starten" und "Nein".
 *  - Jarvis-Knopf: kleiner runder Knopf, verschiebbar. Ein Tipp ruft Jarvis wie
 *    "Hey Jarvis" (Fahrt.rufen). Er verschwindet, wenn das Auto getrennt wird,
 *    spaetestens nach MAX_ANZEIGE_MS.
 *
 * Nicht am echten Auto getestet.
 */
object FahrtKnopf {
    /** Sicherheitsnetz: Der Knopf verschwindet nach so langer Zeit von selbst. */
    const val MAX_ANZEIGE_MS = 3 * 60 * 60_000L
    /** So lange leuchtet der Knopf nach einem Tipp. */
    private const val LEUCHTEN_MS = 6_000L

    private val haupt = Handler(Looper.getMainLooper())
    private var popup: View? = null
    private var knopf: ImageView? = null
    private val ablaufKnopf = Runnable { knopfEntfernen() }
    private val ablaufPopup = Runnable { popupEntfernen() }

    fun darf(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx)

    private fun fenster(ctx: Context) = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    @Suppress("DEPRECATION")
    private fun typ(): Int =
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE

    private fun dp(ctx: Context, wert: Int): Int =
        (wert * ctx.resources.displayMetrics.density).toInt()

    private fun rund(farbe: Int, radiusPx: Float) = GradientDrawable().apply {
        setColor(farbe)
        cornerRadius = radiusPx
    }

    /** Zeigt die Frage gross in der Mitte. Wirft nie. */
    fun zeigePopup(ctx: Context, frage: String, ziel: String) {
        val app = ctx.applicationContext
        haupt.post {
            try {
                if (!darf(app)) return@post
                popupEntfernen()
                val box = LinearLayout(app).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(app, 20), dp(app, 20), dp(app, 20), dp(app, 20))
                    background = rund(0xFF1F1F1F.toInt(), dp(app, 20).toFloat())
                }
                box.addView(TextView(app).apply {
                    text = frage
                    setTextColor(Color.WHITE)
                    textSize = 22f
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(app, 16) })
                box.addView(TextView(app).apply {
                    text = "Navigation starten"
                    setTextColor(Color.BLACK)
                    textSize = 20f
                    gravity = Gravity.CENTER
                    isClickable = true
                    background = rund(Color.WHITE, dp(app, 14).toFloat())
                    setOnClickListener {
                        popupEntfernen()
                        Navigation.frageWeg(app)
                        if (ziel.isNotBlank()) Navigation.oeffne(app, ziel)
                    }
                }, LinearLayout.LayoutParams(-1, dp(app, 68)).apply { bottomMargin = dp(app, 10) })
                box.addView(TextView(app).apply {
                    text = "Nein"
                    setTextColor(0xFFCCCCCC.toInt())
                    textSize = 17f
                    gravity = Gravity.CENTER
                    isClickable = true
                    background = rund(0xFF3A3A3A.toInt(), dp(app, 14).toFloat())
                    setOnClickListener {
                        popupEntfernen()
                        Navigation.frageWeg(app)
                    }
                }, LinearLayout.LayoutParams(-1, dp(app, 52)))

                val breite = (app.resources.displayMetrics.widthPixels * 0.9f).toInt()
                val lp = WindowManager.LayoutParams(
                    breite, WindowManager.LayoutParams.WRAP_CONTENT, typ(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT
                ).apply { gravity = Gravity.CENTER }
                fenster(app).addView(box, lp)
                popup = box
                haupt.removeCallbacks(ablaufPopup)
                haupt.postDelayed(ablaufPopup, Fahrt.ANZEIGE_MS)
            } catch (_: Exception) {
                popup = null
            }
        }
    }

    /** Zeigt den kleinen Jarvis-Knopf (falls noch nicht da). Wirft nie. */
    fun zeigeKnopf(ctx: Context) {
        val app = ctx.applicationContext
        haupt.post {
            try {
                if (!darf(app) || knopf != null) return@post
                val groesse = dp(app, 56)
                val ansicht = ImageView(app).apply {
                    setImageResource(android.R.drawable.ic_btn_speak_now)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    setPadding(dp(app, 12), dp(app, 12), dp(app, 12), dp(app, 12))
                    background = knopfHintergrund(false)
                    contentDescription = "Jarvis rufen"
                    isClickable = true
                }
                val m = app.resources.displayMetrics
                val lp = WindowManager.LayoutParams(
                    groesse, groesse, typ(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = m.widthPixels - groesse - dp(app, 8)
                    y = (m.heightPixels * 0.4f).toInt()
                }
                ansicht.setOnTouchListener(Zieher(app, ansicht, lp))
                fenster(app).addView(ansicht, lp)
                knopf = ansicht
                haupt.removeCallbacks(ablaufKnopf)
                haupt.postDelayed(ablaufKnopf, MAX_ANZEIGE_MS)
            } catch (_: Exception) {
                knopf = null
            }
        }
    }

    private fun knopfHintergrund(leuchtet: Boolean) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(if (leuchtet) 0xFF1A73E8.toInt() else 0xFF191919.toInt())
        setStroke(3, if (leuchtet) 0xFFFFFFFF.toInt() else 0xFF5A5A5A.toInt())
    }

    /** Antippen = Jarvis rufen, Ziehen = Knopf verschieben. */
    private class Zieher(
        val app: Context, val ansicht: ImageView, val lp: WindowManager.LayoutParams,
    ) : View.OnTouchListener {
        private var startX = 0f
        private var startY = 0f
        private var ursprungX = 0
        private var ursprungY = 0
        private var gezogen = false

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = e.rawX; startY = e.rawY
                    ursprungX = lp.x; ursprungY = lp.y
                    gezogen = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - startX
                    val dy = e.rawY - startY
                    if (gezogen || dx * dx + dy * dy > dp(app, 8) * dp(app, 8)) {
                        gezogen = true
                        lp.x = ursprungX + dx.toInt()
                        lp.y = ursprungY + dy.toInt()
                        try { fenster(app).updateViewLayout(ansicht, lp) } catch (_: Exception) {}
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!gezogen) tipp()
                }
            }
            return true
        }

        private fun tipp() {
            Fahrt.rufen()
            ansicht.background = knopfHintergrund(true)
            haupt.postDelayed({ ansicht.background = knopfHintergrund(false) }, LEUCHTEN_MS)
        }
    }

    fun popupWeg(ctx: Context) { haupt.post { popupEntfernen() } }

    /** Pop-up und Knopf weg (Auto getrennt). */
    fun alleWeg(ctx: Context) {
        haupt.post {
            popupEntfernen()
            knopfEntfernen()
        }
    }

    private fun popupEntfernen() {
        haupt.removeCallbacks(ablaufPopup)
        val v = popup ?: return
        popup = null
        try { (v.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) } catch (_: Exception) {}
    }

    private fun knopfEntfernen() {
        haupt.removeCallbacks(ablaufKnopf)
        val v = knopf ?: return
        knopf = null
        try { (v.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) } catch (_: Exception) {}
    }
}
