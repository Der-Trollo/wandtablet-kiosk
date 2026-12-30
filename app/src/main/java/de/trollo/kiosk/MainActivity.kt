package de.trollo.kiosk

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.random.Random

/**
 * Wandtablet Kiosk – Version 0.1
 *
 * Kann bisher:
 *  - VIS-Seite im Vollbild anzeigen (ohne Status- und Navigationsleiste)
 *  - Bildschirm bleibt dauerhaft an, Hardware-Beschleunigung für WebGL
 *  - Autostart nach dem Hochfahren (BootReceiver), Watchdog nach Absturz
 *  - Auto-Reload: bei Ladefehler alle 10 Sekunden neuer Versuch, nach WLAN-Rückkehr neu laden
 *  - Pull-to-Refresh: vom oberen Rand weit nach unten wischen = neu laden (abschaltbar)
 *  - Einstellungen: vom linken Rand nach rechts wischen + PIN
 *  - Helligkeit, Bildschirmschoner mit wandernder Uhr, Zeitplan (nachts schwarz)
 *  - Tägliche Update-Prüfung mit Hinweis
 *  - ioBroker: Meldungen (Akku, Anzeige …), Befehle (neu laden, Helligkeit, vorlesen), Schalter display,
 *    Bewegungsmelder weckt das Display (über REST-API mit Long-Polling).
 *    Meldungen laufen auch weiter, wenn das Display aus ist; Bewegung/Befehl schaltet es wieder ein.
 */
class MainActivity : Activity() {

    companion object {
        private const val NEUER_VERSUCH_MS = 10_000L
        private const val NETZ_WARTEZEIT_MS = 2_000L
        private const val TAKT_MS = 10_000L
        private const val UHR_WANDERN_MS = 60_000L
        private const val UPDATE_ABSTAND_MS = 24L * 60 * 60 * 1000
        private const val MELDEN_MS = 60_000L
        private const val SCHONER_EINBLENDEN_MS = 1_500L
        private const val VORAB_NEUSTART_NACH_MS = 60_000L
        private const val EXTRA_START_MODUS = "start_modus"
        private const val EXTRA_ERZWUNGEN = "erzwungen_dunkel"
    }

    private enum class Modus { AUS, UHR, SCHWARZ }

    private lateinit var einst: Einstellungen
    private lateinit var status: Status

    private lateinit var web: WebView
    private lateinit var rahmen: PullRefreshRahmen
    private lateinit var hinweis: TextView
    private lateinit var schoner: FrameLayout
    private lateinit var uhrBox: LinearLayout
    private lateinit var updateLeiste: TextView
    private var diagnoseGemacht = false
    private var geladeneUrl = ""

    private val handler = Handler(Looper.getMainLooper())
    private var fehlerAktiv = false
    private var netzWarWeg = false
    private var netzCallback: ConnectivityManager.NetworkCallback? = null
    private val neuerVersuch = Runnable { neuLaden() }

    // Bildschirmschoner / Zeitplan
    private var modus = Modus.AUS
    private var letzteBeruehrung = SystemClock.elapsedRealtime()
    private var uhrZuletztBewegt = 0L
    private var beruehrungSchlucken = false

    // Vorab-Neustart im Dunkeln (gegen gesperrtes WebGL nach Uhr/Schwarzbild)
    private var dunkelSeit = 0L
    private var vorabErledigt = false
    private var startModus: Modus? = null

    /** Per ioBroker (display = false) schlafen gelegt: bleibt schwarz bis Berührung/Bewegung/display = true */
    private var erzwungenDunkel = false
    private val takt = object : Runnable {
        override fun run() {
            pruefeSchoner()
            pruefeUpdate()
            handler.postDelayed(this, TAKT_MS)
        }
    }

    /** Eigener Zeitgeber für die Meldungen – läuft auch weiter, wenn das Display aus ist. */
    private val meldeTakt = object : Runnable {
        override fun run() {
            melden()
            handler.postDelayed(this, MELDEN_MS)
        }
    }

    // ioBroker
    private var iob: IoBrokerVerbindung? = null
    private var iobSchluessel = ""
    private val bewegung = HashMap<String, Boolean>() // letzter Zustand je Melder

    // Hält CPU und WLAN wach, auch wenn das Display aus ist (für Meldungen und Bewegungsmelder)
    private var cpuWach: PowerManager.WakeLock? = null
    private var wlanWach: WifiManager.WifiLock? = null
    private var weckSperre: PowerManager.WakeLock? = null
    private var weckSperre2: PowerManager.WakeLock? = null

    // Sprachausgabe
    private var tts: TextToSpeech? = null
    private var ttsBereit = false
    private val ttsWarteschlange = ArrayList<String>()

    // Versteckte Geste für die Einstellungen: vom linken Rand nach rechts wischen
    private var randStartX = 0f
    private var randStartY = 0f
    private var randVerfolgen = false
    private var randAktiv = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Nach einem Absturz automatisch neu starten
        Watchdog.einrichten(this)

        einst = Einstellungen(this)
        status = Status(this)

        // Wurde die App im Dunkeln vorab neu gestartet? Dann gleich wieder dunkel starten.
        intent?.getStringExtra(EXTRA_START_MODUS)?.let { name ->
            startModus = try { Modus.valueOf(name) } catch (_: Exception) { null }
            if (startModus != null) vorabErledigt = true
        }
        erzwungenDunkel = intent?.getBooleanExtra(EXTRA_ERZWUNGEN, false) == true

        // Bildschirm nie automatisch ausschalten
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Beim Aufwecken Display einschalten und über einer (einfachen) Displaysperre anzeigen
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
        )
        // Fenster ausdrücklich hardwarebeschleunigt (Voraussetzung für WebGL)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        )

        web = WebView(this)
        // Schwarz statt Weiß, solange noch nichts geladen ist
        web.setBackgroundColor(Color.BLACK)
        // Kein eigener Grafikpuffer (LAYER_TYPE_HARDWARE) für die WebView: Der ging beim Verdecken durch
        // Uhr/Schwarzbild verloren – danach fehlten WebGL-Panorama und Diagramme. Die Hardware-
        // Beschleunigung des Fensters (oben) reicht für WebGL.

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
                    seiteAnpassen()
                    webglDiagnose()
                }
            }

            // Seite konnte nicht geladen werden (z. B. ioBroker nicht erreichbar)
            // So früh wie möglich anpassen, damit die Seite nicht erst groß erscheint
            override fun onPageCommitVisible(view: WebView, url: String?) {
                super.onPageCommitVisible(view, url)
                seiteAnpassen()
            }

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

        // Hinweis-Leiste unten, wenn es eine neue Version gibt
        updateLeiste = TextView(this).apply {
            setBackgroundColor(Color.argb(230, 25, 90, 160))
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(30, 20, 30, 20)
            visibility = View.GONE
            setOnClickListener { updateHerunterladen() }
        }

        // Bildschirmschoner: schwarzer Hintergrund mit Uhr und Datum
        schoner = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        uhrBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        uhrBox.addView(TextClock(this).apply {
            format24Hour = "HH:mm"
            format12Hour = "HH:mm"
            textSize = 110f
            setTextColor(Color.rgb(200, 200, 200))
        })
        uhrBox.addView(TextClock(this).apply {
            format24Hour = "EEEE, d. MMMM yyyy"
            format12Hour = "EEEE, d. MMMM yyyy"
            textSize = 28f
            setTextColor(Color.rgb(150, 150, 150))
        })
        schoner.addView(uhrBox, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))

        rahmen = PullRefreshRahmen(this) { neuLaden() }
        val voll = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        rahmen.addView(web, voll)
        rahmen.addView(hinweis, voll)
        rahmen.addView(updateLeiste, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
        ))
        rahmen.addView(schoner, voll)
        setContentView(rahmen)
        vollbild()

        netzUeberwachen()
        wachHalten()
        handler.postDelayed(meldeTakt, 5_000L)

        geladeneUrl = einst.visUrl
        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState)
        } else {
            web.loadUrl(geladeneUrl)
        }
    }

    override fun onResume() {
        super.onResume()
        einstellungenAnwenden()
        handler.removeCallbacks(takt)
        handler.postDelayed(takt, TAKT_MS)
    }

    override fun onPause() {
        handler.removeCallbacks(takt)
        // Display aus / App im Hintergrund: VIS anhalten (spart Strom, schont den Grafikchip)
        visPausieren()
        super.onPause()
        // Display ausgeschaltet? Dann „Aus“ melden
        handler.postDelayed({ if (!displayAn()) anzeigeMelden() }, 1_000L)
    }

    /**
     * Ohne diese Sperren schläft Android bei ausgeschaltetem Display ein: Meldungen kämen nur
     * unregelmäßig und der Bewegungsmelder könnte das Display nicht wecken.
     * Für ein Wand-Tablet am Ladekabel ist der Mehrverbrauch unproblematisch.
     */
    @Suppress("DEPRECATION")
    private fun wachHalten() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            cpuWach = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wandtablet:wach").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wlanWach = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "wandtablet:wlan").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun displayAn(): Boolean =
        (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive

    /** Display einschalten, falls es aus ist (z. B. nach Druck auf die Power-Taste). Mit Diagnose. */
    @Suppress("DEPRECATION")
    private fun displayEinschalten() {
        val zeit = java.text.SimpleDateFormat("dd.MM. HH:mm:ss", java.util.Locale.GERMANY).format(java.util.Date())
        if (displayAn()) {
            status.aufwecken = "$zeit – Display war schon an"
            return
        }
        val protokoll = StringBuilder("$zeit – Display war aus")
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager

        // Methode 1: FULL_WAKE_LOCK mit ACQUIRE_CAUSES_WAKEUP (in einem Feld gehalten, damit sie nicht verfällt)
        try {
            weckSperre = pm.newWakeLock(
                PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "wandtablet:aufwecken"
            ).apply { acquire(10_000L) }
            protokoll.append("; M1 ok")
        } catch (e: Exception) {
            protokoll.append("; M1 Fehler: ${e.javaClass.simpleName} ${e.message}")
        }
        // Methode 2: neues, unsichtbares Fenster „Display einschalten“ (wie Wecker-Apps)
        try {
            startActivity(Intent(this, WeckActivity::class.java))
            protokoll.append("; M2 (Weckfenster) ok")
        } catch (e: Exception) {
            protokoll.append("; M2 Fehler: ${e.javaClass.simpleName}")
        }
        status.aufwecken = protokoll.toString()

        // Nach 1,5 s prüfen; wenn noch aus: Methode 3 (SCREEN_DIM_WAKE_LOCK)
        handler.postDelayed({
            if (displayAn()) {
                status.aufwecken = "$protokoll → Display an ✓"
                anzeigeMelden()
            } else {
                try {
                    weckSperre2 = pm.newWakeLock(
                        PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                        "wandtablet:aufwecken2"
                    ).apply { acquire(10_000L) }
                    protokoll.append(" → nach 1,5 s noch aus; M3 ok")
                } catch (e: Exception) {
                    protokoll.append(" → nach 1,5 s noch aus; M3 Fehler: ${e.javaClass.simpleName}")
                }
                status.aufwecken = protokoll.toString()
                handler.postDelayed({
                    status.aufwecken = "$protokoll → nach 3 s: ${if (displayAn()) "an ✓" else "immer noch aus ✗"}"
                    anzeigeMelden()
                }, 1_500L)
            }
        }, 1_500L)
    }

    /** Einstellungen übernehmen (beim Start und nach dem Zurückkommen aus den Einstellungen). */
    private fun einstellungenAnwenden() {
        rahmen.eingeschaltet = einst.pullRefresh
        seiteAnpassen()
        if (einst.visUrl != geladeneUrl) {
            geladeneUrl = einst.visUrl
            fehlerAktiv = false
            web.loadUrl(geladeneUrl)
        }
        val dunkelStart = startModus
        if (dunkelStart != null && dunkelStart != Modus.AUS) {
            // Nach Vorab-Neustart: direkt wieder Uhr/Schwarzbild, ohne Übergang
            startModus = null
            letzteBeruehrung = SystemClock.elapsedRealtime() - einst.schonerMinuten * 60_000L - 1_000L
            dunkelSeit = SystemClock.elapsedRealtime()
            setzeModus(dunkelStart, erzwingen = true)
            schoner.animate().cancel()
            schoner.alpha = 1f
        } else {
            letzteBeruehrung = SystemClock.elapsedRealtime()
            setzeModus(Modus.AUS, erzwingen = true)
        }
        verbindungAnpassen()
        einstellungenMelden()
        // Hinweis nur zeigen, wenn die gemeldete Version wirklich neuer ist als die installierte
        if (einst.updatePruefung && status.updateOffen(UpdatePruefer.aktuelleVersion(this))) zeigeUpdateLeiste(status.neueVersion)
        else updateLeiste.visibility = View.GONE
        vollbild()
    }

    // ---------- Berührungen: Schoner wecken, versteckte Geste ----------

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val dichte = resources.displayMetrics.density
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            letzteBeruehrung = SystemClock.elapsedRealtime()
            if (modus != Modus.AUS) {
                // Erste Berührung weckt nur auf und wird nicht an die VIS weitergegeben
                setzeModus(Modus.AUS)
                beruehrungSchlucken = true
                return true
            }
            // Beginnt die Berührung ganz am linken Rand? Dann könnte es die Geste sein.
            randStartX = ev.x
            randStartY = ev.y
            randVerfolgen = ev.x < dichte * 30
            randAktiv = false
        }
        if (beruehrungSchlucken) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                beruehrungSchlucken = false
            }
            return true
        }

        // Geste: vom linken Rand weit nach rechts wischen → PIN-Abfrage
        if (randVerfolgen && !randAktiv && ev.actionMasked == MotionEvent.ACTION_MOVE) {
            val dx = ev.x - randStartX
            val dy = abs(ev.y - randStartY)
            if (dx < -dichte * 10 || (dy > dichte * 40 && dy > dx)) {
                randVerfolgen = false // nach links oder nach oben/unten gewischt
            } else if (dx > dichte * 40 && dy < dx / 2) {
                randAktiv = true
                // Der Webseite mitteilen, dass die Berührung abgebrochen ist
                val abbruch = MotionEvent.obtain(ev)
                abbruch.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(abbruch)
                abbruch.recycle()
            }
        }
        if (randAktiv) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_UP -> {
                    randAktiv = false
                    randVerfolgen = false
                    if (ev.x - randStartX > rahmen.width / 5f) pinAbfragen()
                }
                MotionEvent.ACTION_CANCEL -> {
                    randAktiv = false
                    randVerfolgen = false
                }
            }
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun pinAbfragen() {
        val feld = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "PIN"
            gravity = Gravity.CENTER
            textSize = 24f
        }
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Einstellungen")
            .setMessage("Bitte PIN eingeben")
            .setView(feld)
            .setPositiveButton("OK") { _, _ ->
                if (feld.text.toString() == einst.pin) {
                    startActivity(Intent(this, EinstellungenActivity::class.java))
                } else {
                    Toast.makeText(this, "Falsche PIN", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Abbrechen", null)
            .setOnDismissListener { vollbild() }
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
    }

    // ---------- Bildschirmschoner und Zeitplan ----------

    private fun pruefeSchoner() {
        val inaktivMs = SystemClock.elapsedRealtime() - letzteBeruehrung
        val grenzeMs = einst.schonerMinuten * 60_000L
        val jetzt = Calendar.getInstance()
        val nacht = einst.istNacht(jetzt.get(Calendar.HOUR_OF_DAY) * 60 + jetzt.get(Calendar.MINUTE))

        val soll = when {
            erzwungenDunkel -> Modus.SCHWARZ
            inaktivMs < grenzeMs -> Modus.AUS
            nacht -> Modus.SCHWARZ
            einst.schonerAktiv -> Modus.UHR
            else -> Modus.AUS
        }
        setzeModus(soll)

        // Vorab-Neustart: eine Minute nach Beginn von Uhr/Schwarzbild unsichtbar neu starten,
        // damit WebGL beim Aufwecken sofort wieder funktioniert
        if (einst.nachSchonerNeustart && modus != Modus.AUS && !vorabErledigt &&
            SystemClock.elapsedRealtime() - dunkelSeit >= VORAB_NEUSTART_NACH_MS
        ) {
            vorabErledigt = true
            appNeuStarten(modus)
            return
        }

        // Uhr ständig weiterwandern lassen (gegen Einbrennen beim AMOLED-Display)
        if (modus == Modus.UHR && SystemClock.elapsedRealtime() - uhrZuletztBewegt >= UHR_WANDERN_MS - 1_000L) {
            uhrWandern()
        }
    }

    private fun setzeModus(neu: Modus, erzwingen: Boolean = false) {
        if (neu == modus && !erzwingen) return
        val warAus = modus == Modus.AUS
        if (warAus && neu != Modus.AUS) dunkelSeit = SystemClock.elapsedRealtime()
        if (neu == Modus.AUS) {
            vorabErledigt = false
            erzwungenDunkel = false
        }
        modus = neu
        when (neu) {
            Modus.AUS -> {
                schoner.animate().cancel()
                schoner.alpha = 1f
                schoner.visibility = View.GONE
                visFortsetzen()
                if (!warAus) nachSchonerAuffrischen()
                helligkeitSetzen(if (einst.helligkeit == 0) -1f else einst.helligkeit / 100f)
            }
            Modus.UHR -> {
                uhrBox.animate().cancel()
                uhrBox.alpha = 1f
                uhrBox.visibility = View.VISIBLE
                schonerEinblenden(warAus)
                // erst nach dem Einblenden anhalten, damit der Übergang sauber aussieht
                handler.postDelayed({ if (modus != Modus.AUS) visPausieren() }, SCHONER_EINBLENDEN_MS + 200L)
                // Nach dem Einblenden zufällig platzieren und sofort losschweben
                uhrBox.post {
                    if (modus == Modus.UHR) {
                        uhrWandern(sofort = true)
                        uhrWandern()
                    }
                }
                helligkeitSetzen((einst.schonerHelligkeit / 100f).coerceAtLeast(0.01f))
            }
            Modus.SCHWARZ -> {
                if (!warAus && uhrBox.visibility == View.VISIBLE) {
                    // Von der Uhr kommend: Uhr sanft ausblenden
                    uhrBox.animate().cancel()
                    uhrBox.animate().alpha(0f).setDuration(SCHONER_EINBLENDEN_MS).withEndAction {
                        if (modus == Modus.SCHWARZ) uhrBox.visibility = View.GONE
                        uhrBox.alpha = 1f
                    }.start()
                } else {
                    uhrBox.visibility = View.GONE
                }
                schonerEinblenden(warAus)
                handler.postDelayed({ if (modus != Modus.AUS) visPausieren() }, SCHONER_EINBLENDEN_MS + 200L)
                helligkeitSetzen(0.01f)
            }
        }
        anzeigeMelden()
    }

    /** Schoner sanft einblenden (nur wenn vorher die VIS zu sehen war). */
    private fun schonerEinblenden(sanft: Boolean) {
        schoner.bringToFront()
        if (sanft) {
            schoner.alpha = 0f
            schoner.visibility = View.VISIBLE
            schoner.animate().alpha(1f).setDuration(SCHONER_EINBLENDEN_MS).start()
        } else {
            schoner.visibility = View.VISIBLE
        }
    }

    /**
     * Nach Uhr/Schwarzbild: Seite neu zeichnen lassen. Diagramme reagieren auf ein „resize“-Ereignis.
     * Falls in den Einstellungen gewünscht, wird die Seite komplett neu geladen.
     */
    private fun nachSchonerAuffrischen() {
        web.invalidate()
        web.evaluateJavascript("window.dispatchEvent(new Event('resize'));", null)
    }

    /**
     * App-Prozess komplett neu starten (wie von Hand beenden und öffnen).
     * Nötig, wenn der Browser-Kern nach einem Grafikfehler WebGL gesperrt hat – Neuladen hilft dann nicht.
     */
    private fun appNeuStarten(dunkelModus: Modus? = null) {
        try {
            val start = Intent(applicationContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            if (dunkelModus != null) start.putExtra(EXTRA_START_MODUS, dunkelModus.name)
            if (erzwungenDunkel) start.putExtra(EXTRA_ERZWUNGEN, true)
            val pi = android.app.PendingIntent.getActivity(
                applicationContext, 1, start,
                android.app.PendingIntent.FLAG_ONE_SHOT or android.app.PendingIntent.FLAG_IMMUTABLE or
                    android.app.PendingIntent.FLAG_CANCEL_CURRENT
            )
            val alarm = getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
            alarm.set(android.app.AlarmManager.RTC, System.currentTimeMillis() + 800L, pi)
        } catch (_: Exception) {
            neuLaden()
            return
        }
        finishAffinity()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    // ---------- VIS anhalten, solange sie nicht zu sehen ist ----------

    private var visPausiert = false

    /**
     * Hält die VIS an: keine JavaScript-Zeitgeber, kein Zeichnen, kein WebGL.
     * Die Seite gilt für den Browser als „nicht sichtbar“ (wie ein Tab im Hintergrund).
     */
    private fun visPausieren() {
        if (visPausiert || !einst.visAnhalten) return
        visPausiert = true
        try {
            web.onPause()
            web.pauseTimers()
            web.visibility = View.INVISIBLE
        } catch (_: Exception) {
        }
    }

    /** Lässt die VIS weiterlaufen (sie holt die aktuellen Werte dann selbst nach). */
    private fun visFortsetzen() {
        if (!visPausiert) return
        visPausiert = false
        try {
            web.visibility = View.VISIBLE
            web.resumeTimers()
            web.onResume()
        } catch (_: Exception) {
        }
    }

    /** Per ioBroker schlafen legen: sofort Schwarzbild, bis Berührung, Bewegung oder display = true. */
    private fun schlafenLegen() {
        erzwungenDunkel = true
        letzteBeruehrung = SystemClock.elapsedRealtime() - einst.schonerMinuten * 60_000L - 1_000L
        setzeModus(Modus.SCHWARZ)
    }

    /** VIS wieder zeigen (Bewegung, Befehl aus ioBroker). */
    private fun aufwecken() {
        letzteBeruehrung = SystemClock.elapsedRealtime()
        displayEinschalten()
        setzeModus(Modus.AUS)
    }

    // ---------- ioBroker ----------

    /** Verbindung starten, beenden oder neu aufbauen, je nach Einstellungen. */
    private fun verbindungAnpassen() {
        val schluessel = "${einst.iobrokerAktiv}|${einst.iobrokerUrl}|${einst.iobrokerOrdner}|${einst.bwmAktiv}|${einst.bwmId}"
        if (schluessel == iobSchluessel && (iob != null || !einst.iobrokerAktiv)) return
        iobSchluessel = schluessel
        iob?.stop()
        iob = null
        bewegung.clear()
        if (!einst.iobrokerAktiv) {
            status.iobroker = "ausgeschaltet"
            return
        }
        val beobachten = ArrayList<String>()
        if (einst.bwmAktiv) beobachten.addAll(einst.bwmIds)
        status.iobroker = "verbinde …"
        iob = IoBrokerVerbindung(
            einst.iobrokerUrl,
            einst.iobrokerOrdner,
            beobachten,
            beiAenderung = { id, wert, ack, anfang -> ioBrokerAenderung(id, wert, ack, anfang) },
            beiStatus = { text ->
                val vorher = status.iobroker
                status.iobroker = text
                // Gleich nach dem (Wieder-)Verbinden alles melden
                if (text.startsWith("verbunden") && !vorher.startsWith("verbunden")) {
                    gemeldeteEinstellungen.clear()
                    melden()
                    einstellungenMelden()
                }
            }
        ).also { it.start() }
    }

    private fun ioBrokerAenderung(id: String, wert: Any?, ack: Boolean, anfangswert: Boolean) {
        val verbindung = iob ?: return
        if (einst.bwmAktiv && id in einst.bwmIds) {
            val neu = wert == true || wert?.toString() == "true" || wert?.toString() == "1"
            // Nur der Wechsel auf „Bewegung“ weckt – wie eine Berührung. Danach läuft die Schoner-Zeit normal.
            // Der Anfangswert beim Verbinden wird nur gemerkt und weckt nicht.
            if (neu && bewegung[id] != true && !anfangswert) aufwecken()
            bewegung[id] = neu
            return
        }
        if (ack || anfangswert) return
        if (id.startsWith(verbindung.EINSTELLUNGEN + ".")) {
            fernEinstellen(id.substringAfterLast('.'), wert)
            return
        } // nur Befehle (ack=false) ausführen
        when (id) {
            // Taster: nur true löst aus; danach auf false zurücksetzen (bestätigt) = „erledigt“
            verbindung.BEFEHL_NEU_LADEN -> {
                if (!istWahr(wert)) return
                neuLaden()
                verbindung.quittieren(id, false)
            }
            verbindung.DISPLAY -> {
                val an = wert == true || wert?.toString() == "true" || wert?.toString() == "1"
                if (an) aufwecken() else schlafenLegen()
                anzeigeMelden() // meldet den tatsächlichen Zustand mit ack=true zurück
            }
            verbindung.BEFEHL_SPRECHEN -> {
                val text = wert?.toString() ?: ""
                if (text.isNotBlank()) sprechen(text)
                verbindung.quittieren(id, wert)
            }
        }
    }

    private fun istWahr(wert: Any?) = wert == true || wert?.toString() == "true" || wert?.toString() == "1"

    // ---------- Einstellungen über ioBroker ----------

    /** Zuletzt an ioBroker gemeldete Werte – damit nur Änderungen geschickt werden */
    private val gemeldeteEinstellungen = HashMap<String, String>()

    /** Aktuelle Einstellungen an ioBroker melden (nur geänderte Werte). */
    private fun einstellungenMelden(alle: Boolean = false) {
        val verbindung = iob ?: return
        val werte = LinkedHashMap<String, Any?>()
        for (f in FernEinstellungen.ALLE) {
            val w = f.lesen(einst)
            if (alle || gemeldeteEinstellungen[f.name] != w.toString()) {
                werte["einstellungen.${f.name}"] = w
                gemeldeteEinstellungen[f.name] = w.toString()
            }
        }
        if (werte.isNotEmpty()) verbindung.melden(werte)
    }

    /** Einstellung aus ioBroker übernehmen (ack=false), prüfen, anwenden und bestätigt zurückmelden. */
    private fun fernEinstellen(name: String, wert: Any?) {
        val f = FernEinstellungen.finde(name) ?: return
        val vorherUrl = einst.visUrl
        val vorherVerbindung = "${einst.bwmAktiv}|${einst.bwmId}"
        val ok = f.setzen(einst, wert)
        // Immer den tatsächlichen Wert bestätigt zurückmelden (bei ungültigem Wert also den alten)
        gemeldeteEinstellungen.remove(f.name)
        einstellungenMelden()
        if (!ok) return
        // Änderung anwenden, ohne das Display zu wecken
        rahmen.eingeschaltet = einst.pullRefresh
        seiteAnpassen()
        if (einst.visUrl != vorherUrl && einst.visUrl != geladeneUrl) {
            geladeneUrl = einst.visUrl
            fehlerAktiv = false
            web.loadUrl(geladeneUrl)
        }
        if (modus == Modus.AUS) setzeModus(Modus.AUS, erzwingen = true) // Helligkeit übernehmen
        if (!einst.updatePruefung) updateLeiste.visibility = View.GONE
        // Melder geändert? Verbindung neu aufbauen – erst nachdem die Rückmeldung verschickt ist
        if ("${einst.bwmAktiv}|${einst.bwmId}" != vorherVerbindung) handler.postDelayed({ verbindungAnpassen() }, 1_500L)
    }

    /** Alle Meldungen an ioBroker schicken. */
    @Suppress("DEPRECATION")
    private fun melden() {
        val verbindung = iob ?: return
        val werte = LinkedHashMap<String, Any?>()
        try {
            val akku = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (akku != null) {
                val stand = akku.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val skala = akku.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                if (stand >= 0 && skala > 0) werte["akku"] = stand * 100 / skala
                werte["laedt"] = akku.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                val temp = akku.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                if (temp != Int.MIN_VALUE) werte["temperatur"] = temp / 10.0
                val mv = akku.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
                if (mv > 0) werte["akkuspannung"] = mv / 1000.0
            }
        } catch (_: Exception) {
        }
        ladestrom()?.let { werte["ladestrom"] = it }
        werte["anzeige"] = anzeigeText()
        werte["display"] = displaySichtbar()
        werte["helligkeit"] = aktuelleHelligkeit()
        val dm = android.util.DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(dm)
        werte["bildschirm"] = "${dm.widthPixels} × ${dm.heightPixels} " +
            "(${(dm.widthPixels / dm.density).toInt()} × ${(dm.heightPixels / dm.density).toInt()} Browser-Pixel)"
        werte["version"] = UpdatePruefer.aktuelleVersion(this)
        werte["ip"] = ipAdresse()
        werte["zuletzt_gemeldet"] = System.currentTimeMillis()
        verbindung.melden(werte)
    }

    /**
     * Aktueller Lade-/Entladestrom in mA (positiv = Akku wird geladen, negativ = Akku wird leerer).
     * Android liefert je nach Gerät µA oder mA und unterschiedliche Vorzeichen – das wird hier vereinheitlicht.
     * Rückfall für Samsung: Wert direkt aus dem System lesen.
     */
    private fun ladestrom(): Int? {
        var roh: Long? = null
        try {
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val v = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            if (v != Int.MIN_VALUE && v != 0) roh = v.toLong()
        } catch (_: Exception) {
        }
        if (roh == null) {
            for (pfad in listOf("/sys/class/power_supply/battery/current_now", "/sys/class/power_supply/battery/current_avg")) {
                try {
                    val t = java.io.File(pfad).readText().trim().toLongOrNull()
                    if (t != null && t != 0L) { roh = t; break }
                } catch (_: Exception) {
                }
            }
        }
        val r = roh ?: return null
        // Große Werte sind µA → in mA umrechnen
        val ma = if (kotlin.math.abs(r) > 20_000) (r / 1000).toInt() else r.toInt()
        // Kein Umdrehen des Vorzeichens mehr: Android meldet bei gestecktem Kabel immer „lädt“,
        // auch wenn mehr verbraucht als geladen wird. Laut Android gilt: positiv = lädt, negativ = entlädt.
        return ma
    }

    /** Nur Anzeige und Helligkeit melden (bei jedem Wechsel). */
    private fun anzeigeMelden() {
        iob?.melden(mapOf("anzeige" to anzeigeText(), "helligkeit" to aktuelleHelligkeit(), "display" to displaySichtbar()))
    }

    /** true = VIS ist zu sehen (Display an, kein Schoner) */
    private fun displaySichtbar() = modus == Modus.AUS && displayAn()

    private fun anzeigeText() = if (!displayAn()) "Aus" else when (modus) {
        Modus.AUS -> "VIS"
        Modus.UHR -> "Uhr"
        Modus.SCHWARZ -> "Schwarz"
    }

    /** Tatsächliche Helligkeit in % (bei Systemeinstellung den Wert von Android). */
    private fun aktuelleHelligkeit(): Int {
        val fenster = window.attributes.screenBrightness
        if (fenster >= 0) return (fenster * 100).toInt().coerceIn(0, 100)
        return try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) * 100 / 255
        } catch (_: Exception) {
            -1
        }
    }

    private fun ipAdresse(): String = try {
        NetworkInterface.getNetworkInterfaces()?.toList()
            ?.flatMap { it.inetAddresses.toList() }
            ?.firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
            ?.hostAddress ?: ""
    } catch (_: Exception) {
        ""
    }

    // ---------- Sprachausgabe ----------

    private fun sprechen(text: String) {
        val t = tts
        if (t != null && ttsBereit) {
            t.speak(text, TextToSpeech.QUEUE_ADD, null, "kiosk_${System.currentTimeMillis()}")
            return
        }
        ttsWarteschlange.add(text)
        if (t != null) return // wird gerade gestartet
        tts = TextToSpeech(this) { ergebnis ->
            runOnUiThread {
                val sprache = tts
                if (ergebnis == TextToSpeech.SUCCESS && sprache != null) {
                    val r = sprache.setLanguage(Locale.GERMAN)
                    ttsBereit = true
                    status.tts = if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED)
                        "bereit, aber keine deutsche Stimme installiert" else "bereit (Deutsch)"
                    for (x in ttsWarteschlange) sprache.speak(x, TextToSpeech.QUEUE_ADD, null, "kiosk_${System.nanoTime()}")
                } else {
                    status.tts = "nicht verfügbar (keine Sprachausgabe auf dem Tablet?)"
                    tts = null
                }
                ttsWarteschlange.clear()
            }
        }
    }

    /**
     * Uhr zu einem neuen Zufallsziel bewegen. Die Bewegung dauert eine Minute,
     * danach kommt das nächste Ziel – die Uhr ist also ständig langsam unterwegs.
     */
    private fun uhrWandern(sofort: Boolean = false) {
        if (schoner.width == 0 || uhrBox.width == 0) return
        uhrZuletztBewegt = SystemClock.elapsedRealtime()
        val freiX = ((schoner.width - uhrBox.width) / 2f * 0.9f).coerceAtLeast(0f)
        val freiY = ((schoner.height - uhrBox.height) / 2f * 0.9f).coerceAtLeast(0f)
        val zielX = if (freiX > 0) Random.nextFloat() * 2 * freiX - freiX else 0f
        val zielY = if (freiY > 0) Random.nextFloat() * 2 * freiY - freiY else 0f
        uhrBox.animate().cancel()
        if (sofort) {
            uhrBox.translationX = zielX
            uhrBox.translationY = zielY
        } else {
            uhrBox.animate()
                .translationX(zielX)
                .translationY(zielY)
                .setDuration(UHR_WANDERN_MS)
                .setInterpolator(LinearInterpolator())
                .start()
        }
    }

    /** Helligkeit nur für dieses Fenster setzen. -1 = Systemeinstellung. */
    private fun helligkeitSetzen(wert: Float) {
        val lp = window.attributes
        lp.screenBrightness = if (wert < 0) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else wert.coerceIn(0.01f, 1f)
        window.attributes = lp
    }

    // ---------- Updates ----------

    private fun pruefeUpdate() {
        if (!einst.updatePruefung) return
        if (System.currentTimeMillis() - status.updateZuletzt < UPDATE_ABSTAND_MS) return
        UpdatePruefer.pruefen(this) { ergebnis ->
            if (ergebnis.neueVersion != null) zeigeUpdateLeiste(ergebnis.neueVersion)
        }
    }

    private fun zeigeUpdateLeiste(version: String) {
        updateLeiste.text = "Neue Version $version verfügbar (installiert: ${UpdatePruefer.aktuelleVersion(this)}) – hier antippen zum Herunterladen"
        updateLeiste.visibility = View.VISIBLE
    }

    private fun updateHerunterladen() {
        updateLeiste.visibility = View.GONE
        val url = UpdatePruefer.NEUESTE_APK // immer die neueste Version, nie eine gespeicherte ältere
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(this, "Kein Browser gefunden", Toast.LENGTH_LONG).show()
        }
    }

    // ---------- An Bildschirm anpassen ----------

    /**
     * „Auf Seite anpassen“ wie beim Drucken: Die Seite ist für eine feste Größe gebaut (z. B. 1280 × 800).
     * Passt der Bildschirm nicht dazu, wird sie so skaliert, dass sie komplett sichtbar ist.
     * Technik: Die viewport-Angabe der Seite wird ersetzt – das skaliert sauber, auch Regler und Berührungen.
     */
    private fun seiteAnpassen() {
        if (web.width == 0 || web.height == 0) {
            web.post { if (web.width > 0) seiteAnpassen() }
            return
        }
        val dichte = resources.displayMetrics.density
        val bildBreite = web.width / dichte
        val bildHoehe = web.height / dichte
        val sw = einst.seiteBreite.coerceAtLeast(100)
        val sh = einst.seiteHoehe.coerceAtLeast(100)
        val faktor = minOf(bildBreite / sw, bildHoehe / sh)
        val js: String
        if (!einst.anpassen || kotlin.math.abs(faktor - 1f) < 0.02f) {
            // Passt schon (z. B. SM-T700) oder ausgeschaltet: nichts verändern
            web.settings.useWideViewPort = false
            js = "(function(){var m=document.querySelector('meta[name=viewport][data-kiosk]');" +
                "if(m){m.setAttribute('content',m.getAttribute('data-kiosk'));m.removeAttribute('data-kiosk');}" +
                "var r=document.getElementById('kiosk-rand');if(r)r.remove();})();"
        } else {
            web.settings.useWideViewPort = true
            // Breite des Seitenausschnitts so wählen, dass Breite UND Höhe passen
            val breite = maxOf(sw.toFloat(), sh * bildBreite / bildHoehe)
            val f = bildBreite / breite
            val inhalt = String.format(
                java.util.Locale.US,
                "width=%d, initial-scale=%.4f, minimum-scale=%.4f, maximum-scale=%.4f, user-scalable=no",
                breite.toInt(), f, f, f
            )
            js = "(function(){var m=document.querySelector('meta[name=viewport]');" +
                "if(!m){m=document.createElement('meta');m.name='viewport';document.head.appendChild(m);}" +
                "if(!m.hasAttribute('data-kiosk'))m.setAttribute('data-kiosk',m.getAttribute('content')||'');" +
                "m.setAttribute('content','$inhalt');" +
                // Fläche außerhalb der VIS-Ansicht (sonst weiß) schwarz färben
                "if(!document.getElementById('kiosk-rand')){var st=document.createElement('style');st.id='kiosk-rand';" +
                "st.textContent='html,body{background:#000 !important;}';document.head.appendChild(st);}})();"
        }
        web.evaluateJavascript(js, null)
    }

    // ---------- Laden und Neuladen ----------

    /** Ladefehler: Hinweis zeigen und in 10 Sekunden neu versuchen. */
    private fun ladefehler(grund: String) {
        fehlerAktiv = true
        hinweis.text = "Keine Verbindung zur Visualisierung\n\n$grund\n\n" +
            "Neuer Versuch in ${NEUER_VERSUCH_MS / 1000} Sekunden …\n(Antippen = sofort versuchen)"
        hinweis.visibility = View.VISIBLE
        handler.removeCallbacks(neuerVersuch)
        handler.postDelayed(neuerVersuch, NEUER_VERSUCH_MS)
    }

    /** Seite neu laden (nach Fehler, per Wischen oder wenn das WLAN wieder da ist). */
    private fun neuLaden() {
        handler.removeCallbacks(neuerVersuch)
        fehlerAktiv = false
        val aktuell = web.url
        if (aktuell.isNullOrEmpty() || !aktuell.startsWith("http")) web.loadUrl(geladeneUrl) else web.reload()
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

    /** Prüft einmal nach dem ersten Laden, ob WebGL verfügbar ist (Ergebnis steht auf der Info-Seite). */
    private fun webglDiagnose() {
        if (diagnoseGemacht) return
        diagnoseGemacht = true
        val js = """
            (function() {
              try {
                var c = document.createElement('canvas');
                var gl = c.getContext('webgl') || c.getContext('experimental-webgl');
                if (!gl) return 'NEIN';
                var info = gl.getExtension('WEBGL_debug_renderer_info');
                var gpu = info ? gl.getParameter(info.UNMASKED_RENDERER_WEBGL) : gl.getParameter(gl.RENDERER);
                return 'JA (' + gpu + ')';
              } catch (e) { return 'Fehler ' + e; }
            })();
        """.trimIndent()
        web.evaluateJavascript(js) { ergebnis ->
            status.webgl = ergebnis?.trim('"') ?: "unbekannt"
        }
    }

    // ---------- Vollbild und Lebenszyklus ----------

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
        // Zurück-Taste: Schoner beenden oder innerhalb der VIS zurück, aber die App nie verlassen
        if (modus != Modus.AUS) {
            letzteBeruehrung = SystemClock.elapsedRealtime()
            setzeModus(Modus.AUS)
            return
        }
        if (web.canGoBack()) web.goBack()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        iob?.stop()
        iob = null
        try { cpuWach?.release() } catch (_: Exception) { }
        try { wlanWach?.release() } catch (_: Exception) { }
        tts?.shutdown()
        tts = null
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
