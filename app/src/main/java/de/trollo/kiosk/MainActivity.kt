package de.trollo.kiosk

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast

/**
 * Wandtablet Kiosk – Version 0.1
 *
 * Kann bisher:
 *  - VIS-Seite im Vollbild anzeigen (ohne Status- und Navigationsleiste)
 *  - Bildschirm bleibt dauerhaft an
 *  - Hardware-Beschleunigung für WebGL (z. B. Panorama-Ansichten)
 *  - Diagnose beim Start: zeigt kurz an, ob WebGL verfügbar ist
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
    private var diagnoseGezeigt = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Bildschirm nie automatisch ausschalten
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Fenster ausdrücklich hardwarebeschleunigt (Voraussetzung für WebGL)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        )

        web = WebView(this)
        // WebView auf der Grafikkarte zeichnen lassen (wie Fully)
        web.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        // Alle Links in der App öffnen, nicht im externen Browser
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                webglDiagnose()
            }
        }
        // Wird von vielen Web-Funktionen benötigt (Vollbild-Video, Konsole, Fortschritt …)
        web.webChromeClient = WebChromeClient()

        setContentView(web)
        vollbild()

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState)
        } else {
            web.loadUrl(START_URL)
        }
    }

    /** Prüft einmal nach dem ersten Laden, ob WebGL verfügbar ist, und zeigt das kurz an. */
    private fun webglDiagnose() {
        if (diagnoseGezeigt) return
        diagnoseGezeigt = true
        val js = """
            (function() {
              try {
                var c = document.createElement('canvas');
                var gl = c.getContext('webgl') || c.getContext('experimental-webgl');
                if (!gl) return 'WebGL: NEIN';
                var info = gl.getExtension('WEBGL_debug_renderer_info');
                var gpu = info ? gl.getParameter(info.UNMASKED_RENDERER_WEBGL) : gl.getParameter(gl.RENDERER);
                return 'WebGL: JA (' + gpu + ')';
              } catch (e) { return 'WebGL: Fehler ' + e; }
            })();
        """.trimIndent()
        web.evaluateJavascript(js) { ergebnis ->
            val text = ergebnis?.trim('"') ?: "WebGL: unbekannt"
            Toast.makeText(this, text, Toast.LENGTH_LONG).show()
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
