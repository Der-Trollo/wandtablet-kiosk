package de.trollo.kiosk

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * Pull-to-Refresh: Nach unten wischen lädt die Seite neu.
 * Damit Schieberegler in der VIS nicht stören, zählt das Wischen nur,
 * wenn es im oberen Achtel des Bildschirms beginnt und weit genug nach unten geht.
 */
class PullRefreshRahmen(
    context: Context,
    private val beimNeuladen: () -> Unit
) : FrameLayout(context) {

    /** Kann in den Einstellungen abgeschaltet werden. */
    var eingeschaltet = true

    private var startX = 0f
    private var startY = 0f
    private var verfolgen = false
    private var aktiv = false

    private val anzeige = TextView(context).apply {
        setBackgroundColor(Color.argb(200, 0, 0, 0))
        setTextColor(Color.WHITE)
        textSize = 22f
        gravity = Gravity.CENTER
        setPadding(40, 30, 40, 30)
        visibility = View.GONE
    }

    init {
        addView(anzeige, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
    }

    private val startZone get() = height / 8f     // Wischen muss hier oben beginnen
    private val erkennen get() = height / 6f      // ab hier wird es als Pull-to-Refresh erkannt
    private val ausloesen get() = height / 4f     // ab hier wird beim Loslassen neu geladen

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!eingeschaltet && !aktiv) return super.dispatchTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = ev.x
                startY = ev.y
                verfolgen = ev.y < startZone
                aktiv = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Zwei Finger (z. B. Zoomen) = kein Pull-to-Refresh
                if (!aktiv) verfolgen = false
            }
            MotionEvent.ACTION_MOVE -> if (verfolgen && !aktiv) {
                val dy = ev.y - startY
                val dx = abs(ev.x - startX)
                if (dy < -30f || (dx > 60f && dx > dy)) {
                    verfolgen = false // seitlich oder nach oben gewischt
                } else if (dy > erkennen && dx < dy / 2) {
                    aktiv = true
                    // Der Webseite mitteilen, dass die Berührung abgebrochen ist
                    val abbruch = MotionEvent.obtain(ev)
                    abbruch.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(abbruch)
                    abbruch.recycle()
                    anzeige.bringToFront()
                    anzeige.visibility = View.VISIBLE
                }
            }
        }

        if (aktiv) {
            val dy = ev.y - startY
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    anzeige.text = if (dy > ausloesen) "↻  Loslassen zum Neuladen" else "↓  Weiter nach unten ziehen"
                }
                MotionEvent.ACTION_UP -> {
                    anzeige.visibility = View.GONE
                    aktiv = false
                    verfolgen = false
                    if (dy > ausloesen) beimNeuladen()
                }
                MotionEvent.ACTION_CANCEL -> {
                    anzeige.visibility = View.GONE
                    aktiv = false
                    verfolgen = false
                }
            }
            return true
        }
        return super.dispatchTouchEvent(ev)
    }
}
