package de.trollo.kiosk

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager

/**
 * Kleines, unsichtbares Fenster nur zum Einschalten des Displays (wie bei Wecker-Apps).
 * Manche Samsung-Geräte (z. B. SM-T719, Android 7) schalten das Display nur ein,
 * wenn ein NEUES Fenster mit „Display einschalten“ erscheint. Schließt sich nach 2 Sekunden selbst.
 */
class WeckActivity : Activity() {

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )
        Handler(Looper.getMainLooper()).postDelayed({ finish() }, 2_000L)
    }
}
