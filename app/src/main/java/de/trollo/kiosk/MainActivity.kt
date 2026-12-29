package de.trollo.kiosk

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Wandtablet Kiosk – Version 0.1
 *
 * Kann bisher:
 *  - VIS-Seite im Vollbild anzeigen (ohne Status- und Navigationsleiste)
 *  - Bildschirm bleibt dauerhaft an
 *  - Hardware-Beschleunigung für WebGL (z. B. Panorama-Ansichten)
 *  - Diagnose beim Start: zeigt kurz an, ob WebGL verfügbar ist
 *  - Autostart nach dem Hochfahren (BootReceiver)
 *  - Auto-Reload: bei Ladefehler alle 10 Sekunden neuer Versuch, nach WLAN-Rückkehr neu laden
 *  - Watchdog: nach einem Absturz startet die App von selbst neu
 *  - Pull-to-Refresh: vom oberen Rand weit nach unten wischen = neu laden
 */
class MainActivity : Activity() {

    companion object {
        // Vorläufig fest eingetragen. Ab Phase 3 in den Einstellungen änderbar.
        const val START_URL = "http://192.168.1.80:8082/vis-2/index.html?Trollos%20Home#Home"
        private const val NEUER_VERSUCH_MS = 10_000L
        private const val NETZ_WARTEZEIT_MS = 2_000L
    }

    private lateinit var web: WebView
    private lateinit var hinweis: TextView
    private var diagnoseGezeigt = false

    private val handler = Handler(Looper.getMainLooper())
    private var fehlerAktiv = false
    private var netzWarWeg = false
    private var netzCallback: ConnectivityManager.NetworkCallback? = null
    private val neuerVersuch = Runnable { neuLaden() }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Nach einem Absturz automatisch neu starten
        Watchdog.einrichten(this)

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

        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                if (!fehlerAktiv) {
                    hinweis.visibility = View.GONE
                    webglDiagnose()
                }
            }

            // Seite konnte nicht geladen werden (z. B. ioBroker nicht erreichbar)
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) ladefehler(error.description?.toString() ?: "unbekannter Fehler")
            }

            // Server antwortet, aber mit Fehler (z. B. Web-Adapter startet gerade neu)
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame && response.statusCode >= 500) {
                    ladefehler("Server meldet Fehler ${response.statusCode}")
                }
            }
        }
        // Wird von vielen Web-Funktionen benötigt (Vollbild-Video, Konsole, Fortschritt …)
        web.webChromeClient = WebChromeClient()

        // Hinweis-Fenster über der Webseite (nur bei Verbindungsproblemen sichtbar)
        hinweis = TextView(this).apply {
            setBackgroundColor(Color.BLACK)
            setTextColor(Color.WHITE)
            textSize = 22f
            gravity = Gravity.CENTER
            setPadding(40, 40, 40, 40)
            visibility = View.GONE
            setOnClickListener { neuLaden() } // Antippen = sofort neu versuchen
        }

        val rahmen = PullRefreshRahmen(this) { neuLaden() }
        val voll = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        rahmen.addView(web, voll)
        rahmen.addView(hinweis, voll)
        setContentView(rahmen)
        vollbild()

        netzUeberwachen()

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState)
        } else {
            web.loadUrl(START_URL)
        }
    }

    /** Ladefehler: Hinweis zeigen und in 10 Sekunden neu versuchen. */
    private fun ladefehler(grund: String) {
        fehlerAktiv = true
        hinweis.text = "Keine Verbindung zur Visualisierung\n\n$grund\n\n" +
            "Neuer Versuch in ${NEUER_VERSUCH_MS / 1000} Sekunden …\n(Antippen = sofort versuchen)"
        hinweis.visibility = View.VISIBLE
        handler.removeCallbacks(neuerVersuch)
        handler.postDelayed(neuerVersuch, NEUER_VERSUCH_MS)
    }

    /** Seite neu laden (nach Fehler oder wenn das WLAN wieder da ist). */
    private fun neuLaden() {
        handler.removeCallbacks(neuerVersuch)
        fehlerAktiv = false
        val aktuell = web.url
        if (aktuell.isNullOrEmpty() || !aktuell.startsWith("http")) web.loadUrl(START_URL) else web.reload()
    }

    /** Merkt, wenn das WLAN weg war, und lädt neu, sobald es wieder da ist. */
    private fun netzUeberwachen() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val anfrage = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                netzWarWeg = true
            }

            override fun onAvailable(network: Network) {
                runOnUiThread {
                    if (netzWarWeg || fehlerAktiv) {
                        netzWarWeg = false
                        // Kurz warten, bis das WLAN wirklich bereit ist
                        handler.removeCallbacks(neuerVersuch)
                        handler.postDelayed(neuerVersuch, NETZ_WARTEZEIT_MS)
                    }
                }
            }
        }
        try {
            cm.registerNetworkCallback(anfrage, callback)
            netzCallback = callback
        } catch (_: Exception) {
            // Ohne Netzüberwachung läuft die App trotzdem weiter (Fehler-Wiederholung greift)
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
        handler.removeCallbacksAndMessages(null)
        netzCallback?.let {
            try {
                (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        web.destroy()
        super.onDestroy()
    }
}
