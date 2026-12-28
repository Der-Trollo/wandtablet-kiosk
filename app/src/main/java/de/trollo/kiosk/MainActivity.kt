package de.trollo.kiosk

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * Wandtablet Kiosk – Version 0.1
 *
 * Kann bisher:
 *  - VIS-Seite im Vollbild anzeigen (ohne Status- und Navigationsleiste)
 *  - Bildschirm bleibt dauerhaft an
 *
 * Kommt in den nächsten Schritten (siehe Roadmap):
 *  - Autostart, Auto-Reload, Einstellungen mit PIN, Dimmen, ioBroker-Anbindung …
 */
class MainActivity : Activity() {

    companion object {
        // Vorläufig fest eingetragen. Ab Phase 3 in den Einstellungen änderbar.
        const val START_URL = "http://192.168.1.80:8082/vis-2/index.html?Trollos%20Home#Home"
    }

    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Bildschirm nie automatisch ausschalten
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        // Alle Links in der App öffnen, nicht im externen Browser
        web.webViewClient = WebViewClient()

        setContentView(web)
        vollbild()

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState)
        } else {
            web.loadUrl(START_URL)
        }
    }

    /** Status- und Navigationsleiste ausblenden (Android 6 kompatibel). */
    @Suppress("DEPRECATION")
    private fun vollbild() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            )
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) vollbild()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    @Deprecated("Für Android 6 weiterhin nötig")
    override fun onBackPressed() {
        // Zurück-Taste: innerhalb der VIS zurück, aber die App nie verlassen
        if (web.canGoBack()) web.goBack()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}
