package de.trollo.kiosk

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

/**
 * Fragt bei GitHub nach, ob es eine neuere Version gibt.
 * Läuft im Hintergrund, das Ergebnis kommt im Haupt-Thread zurück.
 */
object UpdatePruefer {

    private const val API = "https://api.github.com/repos/Der-Trollo/wandtablet-kiosk/releases/latest"

    /** Feste Adresse: zeigt immer auf die APK im neuesten Release (unabhängig von der Versionsnummer) */
    const val NEUESTE_APK = "https://github.com/Der-Trollo/wandtablet-kiosk/releases/latest/download/wandtablet-kiosk.apk"

    data class Ergebnis(
        val ok: Boolean,
        val neueVersion: String?,
        val downloadUrl: String?,
        val meldung: String
    )

    @Volatile
    private var laeuft = false

    fun pruefen(context: Context, fertig: (Ergebnis) -> Unit) {
        if (laeuft) return
        laeuft = true
        val app = context.applicationContext
        val haupt = Handler(Looper.getMainLooper())
        Thread {
            val ergebnis = try {
                abfragen(app)
            } catch (t: Throwable) {
                Ergebnis(false, null, null, "Fehler: ${t.javaClass.simpleName} – ${t.message}")
            }
            val zeit = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date())
            val status = Status(app)
            status.updateMeldung = "${ergebnis.meldung} (geprüft $zeit)"
            status.updateZuletzt = System.currentTimeMillis()
            status.neueVersion = ergebnis.neueVersion ?: ""
            status.neueVersionUrl = ergebnis.downloadUrl ?: ""
            laeuft = false
            haupt.post { fertig(ergebnis) }
        }.start()
    }

    private fun abfragen(app: Context): Ergebnis {
        val verbindung = URL(API).openConnection() as HttpsURLConnection
        // Android 6 kennt das Stammzertifikat von GitHub nicht → zusätzliche Stammzertifikate
        verbindung.sslSocketFactory = ZusatzZertifikate.fabrik(app)
        verbindung.connectTimeout = 15_000
        verbindung.readTimeout = 15_000
        verbindung.setRequestProperty("User-Agent", "wandtablet-kiosk")
        verbindung.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            val code = verbindung.responseCode
            if (code != 200) return Ergebnis(false, null, null, "Fehler: GitHub antwortet mit $code")
            val text = verbindung.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(text)
            val neueste = json.getString("tag_name").removePrefix("v")

            var apkUrl: String? = null
            val dateien = json.optJSONArray("assets")
            if (dateien != null) {
                for (i in 0 until dateien.length()) {
                    val d = dateien.getJSONObject(i)
                    if (d.optString("name").endsWith(".apk")) {
                        apkUrl = d.optString("browser_download_url")
                        break
                    }
                }
            }

            val installiert = aktuelleVersion(app)
            return if (istNeuer(neueste, installiert) && apkUrl != null) {
                Ergebnis(true, neueste, NEUESTE_APK, "Neue Version $neueste verfügbar (installiert: $installiert)")
            } else {
                Ergebnis(true, null, null, "Aktuell (installiert: $installiert, neueste: $neueste)")
            }
        } finally {
            verbindung.disconnect()
        }
    }

    @Suppress("DEPRECATION")
    fun aktuelleVersion(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    } catch (_: Exception) {
        "?"
    }

    /** "0.1.10" ist neuer als "0.1.9" */
    fun istNeuer(neu: String, alt: String): Boolean {
        val a = neu.split(".").map { it.toIntOrNull() ?: 0 }
        val b = alt.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
