package de.trollo.kiosk

import android.app.Activity
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.DisplayMetrics
import android.view.ViewGroup
import android.webkit.WebSettings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Einstellungsseite. Wird über die versteckte Geste + PIN geöffnet.
 * Der Aufbau erfolgt komplett im Code (keine Layout-Dateien nötig).
 */
class EinstellungenActivity : Activity() {

    companion object {
        private const val EXPORT = 1
        private const val IMPORT = 2
    }

    private lateinit var einst: Einstellungen
    private lateinit var status: Status
    private lateinit var liste: LinearLayout

    // Eingabefelder
    private lateinit var visUrl: EditText
    private lateinit var iobrokerUrl: EditText
    private lateinit var iobrokerAktiv: Switch
    private lateinit var bwmAktiv: Switch
    private lateinit var bwmId: EditText
    private lateinit var iobrokerOrdner: EditText
    private lateinit var anpassen: Switch
    private lateinit var seiteBreite: EditText
    private lateinit var seiteHoehe: EditText
    private lateinit var pin: EditText
    private lateinit var pullRefresh: Switch
    private lateinit var helligkeit: SeekBar
    private lateinit var schonerAktiv: Switch
    private lateinit var schonerMinuten: SeekBar
    private lateinit var schonerHelligkeit: SeekBar
    private lateinit var nachtAktiv: Switch
    private lateinit var nachSchonerNeustart: Switch
    private lateinit var visAnhalten: Switch
    private lateinit var nachtVon: Button
    private lateinit var nachtBis: Button
    private lateinit var updatePruefung: Switch
    private lateinit var updateText: TextView
    private lateinit var updateKnopf: Button
    private lateinit var downloadKnopf: Button

    private val abstand get() = (resources.displayMetrics.density * 12).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Einstellungen – Wandtablet Kiosk"
        einst = Einstellungen(this)
        status = Status(this)

        liste = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(abstand * 2, abstand, abstand * 2, abstand * 3)
        }
        val scroll = ScrollView(this)
        scroll.addView(liste)
        setContentView(scroll)

        // --- Adressen ---
        ueberschrift("Adressen")
        visUrl = textFeld("Adresse der Visualisierung (VIS)", einst.visUrl, InputType.TYPE_TEXT_VARIATION_URI)

        // --- ioBroker ---
        ueberschrift("ioBroker")
        iobrokerAktiv = schalter("Mit ioBroker verbinden (Meldungen + Befehle)", einst.iobrokerAktiv)
        iobrokerUrl = textFeld("Adresse ioBroker REST-API", einst.iobrokerUrl, InputType.TYPE_TEXT_VARIATION_URI)
        hinweis("Status: ${status.iobroker}")
        iobrokerOrdner = textFeld("Ordnername unter 0_userdata.0 (pro Tablet verschieden, z. B. Tablet_Kueche)", einst.iobrokerOrdner, InputType.TYPE_TEXT_VARIATION_NORMAL)
        hinweis("Datenpunkte: ${IoBrokerVerbindung.ordnerPfad(einst.iobrokerOrdner)}.* (werden automatisch angelegt)")
        bwmAktiv = schalter("Bewegungsmelder weckt das Display", einst.bwmAktiv)
        bwmId = textFeld("Datenpunkte der Bewegungsmelder (true = Bewegung), mehrere mit Komma trennen", einst.bwmId, InputType.TYPE_TEXT_VARIATION_URI)
        hinweis("Wechselt ein Melder auf Bewegung, wirkt das wie eine Berührung: VIS an, danach läuft die Schoner-Zeit. Am besten Bewegungsmelder (PIR) statt Präsenzmelder verwenden.")

        // --- Zugang ---
        ueberschrift("Zugang")
        pin = textFeld("PIN für die Einstellungen (mind. 4 Ziffern)", einst.pin, InputType.TYPE_NUMBER_VARIATION_PASSWORD, nurZahlen = true)
        hinweis("Öffnen: Finger an den linken Bildschirmrand legen und weit nach rechts ziehen.")

        // --- Anzeige ---
        ueberschrift("An Bildschirm anpassen")
        anpassen = schalter("Seite automatisch einpassen (wie „auf Seite“ beim Drucken)", einst.anpassen)
        seiteBreite = textFeld("Seite gebaut für Breite (Browser-Pixel)", einst.seiteBreite.toString(), 0, nurZahlen = true)
        seiteHoehe = textFeld("Seite gebaut für Höhe (Browser-Pixel)", einst.seiteHoehe.toString(), 0, nurZahlen = true)
        hinweis("Passt der Bildschirm genau zu dieser Größe, bleibt alles bei 100 %. Sonst wird die Seite verkleinert oder vergrößert, bis sie komplett sichtbar ist.")

        // --- Bedienung ---
        ueberschrift("Bedienung")
        pullRefresh = schalter("Pull-to-Refresh (vom oberen Rand nach unten wischen = neu laden)", einst.pullRefresh)

        // --- Helligkeit ---
        ueberschrift("Helligkeit")
        helligkeit = regler("Helligkeit normal", 0, 100, einst.helligkeit, "%", nullText = "Systemeinstellung")

        // --- Bildschirmschoner ---
        ueberschrift("Bildschirmschoner (Uhr)")
        schonerAktiv = schalter("Uhr anzeigen, wenn niemand das Tablet bedient", einst.schonerAktiv)
        schonerMinuten = regler("Nach wie vielen Minuten ohne Berührung", 1, 60, einst.schonerMinuten, " min")
        schonerHelligkeit = regler("Helligkeit während der Uhr", 1, 100, einst.schonerHelligkeit, "%")
        hinweis("Die Uhr wandert langsam und ständig über den Bildschirm, damit sich nichts ins Display einbrennt. Antippen = zurück zur VIS.")

        visAnhalten = schalter("VIS anhalten, solange sie nicht zu sehen ist", einst.visAnhalten)
        hinweis("Bei Uhr, Schwarzbild und ausgeschaltetem Display pausiert die VIS (auch Panorama/Grafik). Spart viel Strom und Wärme. Beim Aufwecken läuft sie sofort weiter.")
        nachSchonerNeustart = schalter("App im Dunkeln vorab neu starten", einst.nachSchonerNeustart)
        hinweis("Eine Minute nach Beginn von Uhr/Schwarzbild startet die App unsichtbar neu. Nur einschalten, falls nach dem Aufwecken Grafiken fehlen (z. B. WebGL-Panorama).")

        // --- Zeitplan ---
        ueberschrift("Zeitplan (nachts dunkel)")
        nachtAktiv = schalter("Nachts Display schwarz statt Uhr", einst.nachtAktiv)
        nachtVon = zeitKnopf("Dunkel ab", einst.nachtVon)
        nachtBis = zeitKnopf("Dunkel bis", einst.nachtBis)
        hinweis("Wird nachts angetippt, bleibt das Display an und wird nach der Schoner-Zeit wieder schwarz.")

        // --- Updates ---
        ueberschrift("Updates")
        updatePruefung = schalter("Täglich auf neue Version prüfen", einst.updatePruefung)
        updateText = hinweis("Letzte Prüfung: ${status.updateMeldung}")
        hinweis("Installiert: Version ${UpdatePruefer.aktuelleVersion(this)}")
        updateKnopf = knopf("Jetzt auf Update prüfen") { jetztPruefen() }
        downloadKnopf = knopf("") { }
        downloadKnopf.visibility = android.view.View.GONE
        if (status.updateOffen(UpdatePruefer.aktuelleVersion(this))) zeigeDownload(status.neueVersion, status.neueVersionUrl)

        // --- Info ---
        ueberschrift("Info")
        infoZeilen()

        // --- Sichern ---
        ueberschrift("Einstellungen sichern")
        knopf("Exportieren (als Datei speichern)") { exportieren() }
        knopf("Importieren (aus Datei laden)") { importieren() }

        // --- Aktionen ---
        ueberschrift("Fertig")
        knopf("Speichern und zurück zur VIS") { if (speichern()) finish() }
        knopf("Abbrechen (nichts ändern)") { finish() }
        knopf("Android-Einstellungen öffnen") {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
        knopf("App beenden") { finishAffinity() }
    }

    // ---------- Speichern ----------

    /** Prüft die Eingaben und speichert sie. Gibt false zurück, wenn etwas ungültig ist. */
    private fun speichern(): Boolean {
        val url = visUrl.text.toString().trim()
        val iob = iobrokerUrl.text.toString().trim()
        val neuePin = pin.text.toString().trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            meldung("Die VIS-Adresse muss mit http:// oder https:// beginnen.")
            return false
        }
        if (!iob.startsWith("http://") && !iob.startsWith("https://")) {
            meldung("Die ioBroker-Adresse muss mit http:// oder https:// beginnen.")
            return false
        }
        if (neuePin.length < 4 || !neuePin.all { it.isDigit() }) {
            meldung("Die PIN muss aus mindestens 4 Ziffern bestehen.")
            return false
        }
        einst.visUrl = url
        einst.iobrokerUrl = iob
        einst.iobrokerAktiv = iobrokerAktiv.isChecked
        einst.bwmAktiv = bwmAktiv.isChecked
        einst.bwmId = bwmId.text.toString().trim()
        einst.iobrokerOrdner = IoBrokerVerbindung.ordnerSaeubern(iobrokerOrdner.text.toString())
        val b = seiteBreite.text.toString().toIntOrNull()
        val h = seiteHoehe.text.toString().toIntOrNull()
        if (b == null || h == null || b < 100 || h < 100) {
            meldung("Bitte Breite und Höhe der Seite als Zahl ab 100 eintragen.")
            return false
        }
        einst.anpassen = anpassen.isChecked
        einst.seiteBreite = b
        einst.seiteHoehe = h
        einst.pin = neuePin
        einst.pullRefresh = pullRefresh.isChecked
        einst.helligkeit = helligkeit.progress
        einst.schonerAktiv = schonerAktiv.isChecked
        einst.schonerMinuten = schonerMinuten.progress + 1
        einst.schonerHelligkeit = schonerHelligkeit.progress + 1
        einst.nachtAktiv = nachtAktiv.isChecked
        einst.nachSchonerNeustart = nachSchonerNeustart.isChecked
        einst.visAnhalten = visAnhalten.isChecked
        einst.nachtVon = nachtVon.tag as String
        einst.nachtBis = nachtBis.tag as String
        einst.updatePruefung = updatePruefung.isChecked
        meldung("Gespeichert")
        return true
    }

    // ---------- Export / Import ----------

    private fun exportieren() {
        if (!speichern()) return
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "kiosk-einstellungen.json")
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, EXPORT)
        } catch (_: Exception) {
            meldung("Auf diesem Gerät gibt es keine Dateiauswahl.")
        }
    }

    private fun importieren() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, IMPORT)
        } catch (_: Exception) {
            meldung("Auf diesem Gerät gibt es keine Dateiauswahl.")
        }
    }

    @Deprecated("Für Android 6 weiterhin nötig")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri: Uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        try {
            when (requestCode) {
                EXPORT -> {
                    contentResolver.openOutputStream(uri)?.use {
                        it.write(einst.alsJson().toString(2).toByteArray())
                    }
                    meldung("Einstellungen exportiert")
                }
                IMPORT -> {
                    val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                    val anzahl = einst.ausJson(JSONObject(text))
                    meldung("$anzahl Einstellungen importiert")
                    recreate() // Seite mit den neuen Werten neu aufbauen
                }
            }
        } catch (e: Exception) {
            meldung("Fehler: ${e.message}")
        }
    }

    // ---------- Updates ----------

    private fun jetztPruefen() {
        updateText.text = "Prüfe …"
        UpdatePruefer.pruefen(this) { ergebnis ->
            updateText.text = "Letzte Prüfung: ${status.updateMeldung}"
            if (ergebnis.neueVersion != null && ergebnis.downloadUrl != null) {
                zeigeDownload(ergebnis.neueVersion, ergebnis.downloadUrl)
            } else {
                downloadKnopf.visibility = android.view.View.GONE
            }
        }
    }

    private fun zeigeDownload(version: String, url: String) {
        downloadKnopf.text = "Version $version herunterladen (installiert: ${UpdatePruefer.aktuelleVersion(this)})"
        downloadKnopf.visibility = android.view.View.VISIBLE
        downloadKnopf.setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UpdatePruefer.NEUESTE_APK)))
            } catch (_: Exception) {
                meldung("Kein Browser gefunden.")
            }
        }
    }

    // ---------- Info ----------

    @Suppress("DEPRECATION")
    private fun infoZeilen() {
        val dm = DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(dm)
        val breiteDp = (dm.widthPixels / dm.density).toInt()
        val hoeheDp = (dm.heightPixels / dm.density).toInt()

        val webview = try {
            Regex("Chrome/([\\d.]+)").find(WebSettings.getDefaultUserAgent(this))?.groupValues?.get(1) ?: "?"
        } catch (_: Exception) {
            "?"
        }

        val ip = try {
            NetworkInterface.getNetworkInterfaces()?.toList()
                ?.flatMap { it.inetAddresses.toList() }
                ?.firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
                ?.hostAddress ?: "unbekannt"
        } catch (_: Exception) {
            "unbekannt"
        }

        hinweis(
            "App-Version: ${UpdatePruefer.aktuelleVersion(this)}\n" +
                "Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})\n" +
                "Gerät: ${android.os.Build.MODEL}\n" +
                "WebView: $webview\n" +
                "WebGL: ${status.webgl}\n" +
                "Sprachausgabe: ${status.tts}\n" +
                "Letztes Display-Einschalten: ${status.aufwecken}\n" +
                "IP-Adresse: $ip\n" +
                "Bildschirm: ${dm.widthPixels} × ${dm.heightPixels} Pixel " +
                "(${breiteDp} × ${hoeheDp} Browser-Pixel, Faktor ${dm.density})"
        )
    }

    // ---------- Bausteine für die Seite ----------

    private fun ueberschrift(text: String) {
        liste.addView(TextView(this).apply {
            this.text = text
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, abstand * 2, 0, abstand / 2)
        })
    }

    private fun hinweis(text: String): TextView {
        val tv = TextView(this).apply {
            this.text = text
            textSize = 14f
            setPadding(0, abstand / 2, 0, abstand / 2)
        }
        liste.addView(tv)
        return tv
    }

    private fun textFeld(beschriftung: String, wert: String, art: Int, nurZahlen: Boolean = false): EditText {
        hinweis(beschriftung)
        val feld = EditText(this).apply {
            setText(wert)
            inputType = if (nurZahlen) InputType.TYPE_CLASS_NUMBER or art else InputType.TYPE_CLASS_TEXT or art
            setSingleLine(true)
        }
        liste.addView(feld, volleBreite())
        return feld
    }

    private fun schalter(beschriftung: String, wert: Boolean): Switch {
        val s = Switch(this).apply {
            text = beschriftung
            textSize = 16f
            isChecked = wert
            setPadding(0, abstand / 2, 0, abstand / 2)
        }
        liste.addView(s, volleBreite())
        return s
    }

    /** Schieberegler von min bis max. Der gespeicherte Wert ist progress + min. */
    private fun regler(beschriftung: String, min: Int, max: Int, wert: Int, einheit: String, nullText: String? = null): SeekBar {
        val anzeige = hinweis("")
        fun aktualisieren(w: Int) {
            anzeige.text = if (w == 0 && nullText != null) "$beschriftung: $nullText" else "$beschriftung: $w$einheit"
        }
        val sb = SeekBar(this).apply {
            this.max = max - min
            progress = (wert - min).coerceIn(0, max - min)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, p: Int, vomNutzer: Boolean) = aktualisieren(p + min)
                override fun onStartTrackingTouch(seekBar: SeekBar) {}
                override fun onStopTrackingTouch(seekBar: SeekBar) {}
            })
        }
        aktualisieren(sb.progress + min)
        liste.addView(sb, volleBreite())
        return sb
    }

    /** Knopf, der die Uhrzeit zeigt und beim Antippen eine Uhrzeit-Auswahl öffnet. Wert steht in tag. */
    private fun zeitKnopf(beschriftung: String, wert: String): Button {
        val b = Button(this)
        fun setzen(zeit: String) {
            b.tag = zeit
            b.text = "$beschriftung: $zeit Uhr"
        }
        setzen(wert)
        b.setOnClickListener {
            val m = Einstellungen.minuten(b.tag as String) ?: 0
            TimePickerDialog(this, { _, h, min ->
                setzen(String.format("%02d:%02d", h, min))
            }, m / 60, m % 60, true).show()
        }
        liste.addView(b, volleBreite())
        return b
    }

    private fun knopf(text: String, aktion: () -> Unit): Button {
        val b = Button(this).apply {
            this.text = text
            setOnClickListener { aktion() }
        }
        liste.addView(b, volleBreite())
        return b
    }

    private fun volleBreite() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = abstand / 3 }

    private fun meldung(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
}
