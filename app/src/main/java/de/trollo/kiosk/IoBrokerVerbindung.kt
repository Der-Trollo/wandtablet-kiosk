package de.trollo.kiosk

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.random.Random

/**
 * Verbindung zu ioBroker über den Adapter „REST-API“.
 *
 *  - Legt beim ersten Verbinden die Datenpunkte unter 0_userdata.0.Tablet an (falls noch nicht vorhanden).
 *  - Beobachtet Datenpunkte per Long-Polling: ioBroker meldet Änderungen sofort, ohne ständiges Nachfragen.
 *    Klappt das nicht, Rückfall auf Abfrage jede Sekunde.
 *  - Schreibt Meldungen des Tablets (Akku, Anzeige …) mit ack=true.
 *  - Bei Verbindungsabbruch: neuer Versuch alle 5 Sekunden.
 */
class IoBrokerVerbindung(
    basisUrl: String,
    ordnerName: String,
    beobachten: List<String>,
    private val beiAenderung: (id: String, wert: Any?, ack: Boolean, anfangswert: Boolean) -> Unit,
    private val beiStatus: (String) -> Unit
) {

    companion object {
        private const val POLLING_TIMEOUT_MS = 30_000
        private const val WIEDERHOLEN_MS = 5_000L

        /** Nur Buchstaben, Ziffern, _ und - erlaubt (Punkte würden Unterordner erzeugen). */
        fun ordnerSaeubern(name: String): String =
            name.trim().replace(Regex("[^A-Za-z0-9_-]"), "_").ifEmpty { "Tablet" }

        fun ordnerPfad(name: String) = "0_userdata.0.${ordnerSaeubern(name)}"
    }

    val ORDNER = ordnerPfad(ordnerName)
    val BEFEHL_NEU_LADEN = "$ORDNER.befehl.neu_laden"
    val BEFEHL_SPRECHEN = "$ORDNER.befehl.sprechen"
    /** Schalter mit Rückmeldung: true = VIS sichtbar, false = dunkel. Schreiben mit ack=false steuert. */
    val DISPLAY = "$ORDNER.display"
    val EINSTELLUNGEN = "$ORDNER.einstellungen"
    private val befehle = listOf(BEFEHL_NEU_LADEN, BEFEHL_SPRECHEN, DISPLAY) +
        FernEinstellungen.ALLE.map { "$EINSTELLUNGEN.${it.name}" }
    private val beobachtenFremd = beobachten
    private val alleBeobachten = befehle + beobachten

    private val basis = basisUrl.trim().trimEnd('/')
    private val haupt = Handler(Looper.getMainLooper())
    private val schreiber: ExecutorService = Executors.newSingleThreadExecutor()

    @Volatile
    private var laufen = false
    private var thread: Thread? = null

    @Volatile
    private var angelegt = false

    @Volatile
    private var verbunden = false

    fun start() {
        if (laufen) return
        laufen = true
        thread = Thread({ schleife() }, "iobroker-verbindung").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        laufen = false
        thread?.interrupt()
        thread = null
        schreiber.shutdownNow()
    }

    /** Meldungen des Tablets schreiben (Name ohne Ordner, z. B. "akku"). Nur wenn verbunden. */
    fun melden(werte: Map<String, Any?>) {
        if (!verbunden) return
        try {
            schreiber.execute {
                for ((name, wert) in werte) {
                    try {
                        schreibe("$ORDNER.$name", wert, ack = true)
                    } catch (_: Exception) {
                        // Einzelne Meldung verloren – kommt beim nächsten Mal wieder
                    }
                }
            }
        } catch (_: Exception) {
            // Verbindung wird gerade beendet
        }
    }

    /** Befehl als ausgeführt bestätigen (gleicher Wert, ack=true). */
    fun quittieren(id: String, wert: Any?) {
        try {
            schreiber.execute {
                try {
                    schreibe(id, wert, ack = true)
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
    }

    // ---------- Hauptschleife ----------

    private fun schleife() {
        while (laufen) {
            try {
                if (!angelegt) {
                    datenpunkteAnlegen()
                    angelegt = true
                }
                val sid = "wandtablet_${System.currentTimeMillis()}_${Random.nextInt(10_000)}"
                val start = anfrage("/v1/polling?sid=$sid&connect&timeout=$POLLING_TIMEOUT_MS", 10_000)
                if (start.code == 200 && start.text.trim() == "_") {
                    langesWarten(sid)
                } else {
                    rueckfall()
                }
            } catch (_: InterruptedException) {
                return
            } catch (e: Exception) {
                verbunden = false
                status("getrennt – neuer Versuch in 5 s (${e.javaClass.simpleName}: ${e.message})")
                try {
                    Thread.sleep(WIEDERHOLEN_MS)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
    }

    /** Long-Polling: Anfrage bleibt offen, bis ioBroker eine Änderung meldet (oder 30 s vergehen). */
    private fun langesWarten(sid: String) {
        val fehlgeschlagen = ArrayList<String>()
        for (id in alleBeobachten) {
            val a = anfrage("/v1/state/$id/subscribe?sid=$sid&method=polling", 10_000)
            if (a.code != 200) fehlgeschlagen.add(id)
        }
        // Aktuellen Wert der beobachteten Fremd-Datenpunkte (z. B. Bewegungsmelder) einmal einlesen
        for (id in beobachtenFremd) {
            try {
                val a = anfrage("/v1/state/$id", 5_000)
                if (a.code == 200) melde(id, JSONObject(a.text), anfangswert = true)
            } catch (_: Exception) {
            }
        }
        verbunden = true
        status(
            if (fehlgeschlagen.isEmpty()) "verbunden (Long-Polling)"
            else "verbunden (Long-Polling), aber nicht beobachtbar: ${fehlgeschlagen.joinToString()}"
        )
        while (laufen) {
            val a = anfrage("/v1/polling?sid=$sid", POLLING_TIMEOUT_MS + 15_000)
            if (a.code != 200) throw IOException("Polling antwortet mit ${a.code}")
            val text = a.text.trim()
            if (text.isEmpty() || text == "_") continue
            val json = JSONObject(text)
            if (json.optBoolean("disconnect")) throw IOException("ioBroker hat die Verbindung beendet")
            if (json.has("error")) throw IOException(json.optString("error"))
            val id = json.optString("id")
            val zustand = json.optJSONObject("state")
            if (id.isNotEmpty() && zustand != null) melde(id, zustand)
        }
    }

    /** Rückfall, falls Long-Polling nicht klappt: jede Sekunde nachfragen. */
    private fun rueckfall() {
        val zuletzt = HashMap<String, Long>()
        verbunden = true
        status("verbunden (Rückfall: Abfrage jede Sekunde)")
        while (laufen) {
            for (id in alleBeobachten) {
                val a = anfrage("/v1/state/$id", 5_000)
                if (a.code == 404) continue // Datenpunkt gibt es (noch) nicht
                if (a.code != 200) throw IOException("Abfrage von $id antwortet mit ${a.code}")
                val zustand = JSONObject(a.text)
                val ts = zustand.optLong("ts")
                val vorher = zuletzt[id]
                zuletzt[id] = ts
                // Beim ersten Lesen nichts auslösen, nur Änderungen danach
                if (vorher != null && ts != vorher) melde(id, zustand)
            }
            Thread.sleep(1_000)
        }
    }

    private fun melde(id: String, zustand: JSONObject, anfangswert: Boolean = false) {
        val roh = zustand.opt("val")
        val wert = if (roh == JSONObject.NULL) null else roh
        val ack = zustand.optBoolean("ack")
        haupt.post { beiAenderung(id, wert, ack, anfangswert) }
    }

    private fun status(text: String) {
        haupt.post { beiStatus(text) }
    }

    // ---------- Datenpunkte anlegen ----------

    private fun datenpunkteAnlegen() {
        anlegen(ORDNER, "folder", JSONObject().put("name", "Wandtablet Kiosk (${ORDNER.substringAfterLast('.')})"))
        anlegen("$ORDNER.befehl", "channel", JSONObject().put("name", "Befehle an das Tablet"))

        zustand("akku", "Akkustand", "number", "value.battery", unit = "%")
        zustand("laedt", "Ladekabel angeschlossen", "boolean", "indicator")
        zustand("temperatur", "Akkutemperatur", "number", "value.temperature", unit = "°C")
        zustand("ladestrom", "Ladestrom (positiv = lädt, negativ = entlädt)", "number", "value.current", unit = "mA")
        zustand("akkuspannung", "Akkuspannung", "number", "value.voltage", unit = "V")
        zustand("anzeige", "Anzeige (VIS / Uhr / Schwarz / Aus)", "string", "text")
        zustand("helligkeit", "Aktuelle Helligkeit", "number", "value", unit = "%")
        zustand("bildschirm", "Bildschirmgröße", "string", "text")
        zustand("version", "App-Version", "string", "text")
        zustand("ip", "IP-Adresse", "string", "info.ip")
        zustand("zuletzt_gemeldet", "Letzte Meldung", "number", "value.time")
        zustand("display", "Display: true = VIS sichtbar, false = dunkel (setzen steuert)", "boolean", "switch", schreiben = true)

        zustand("befehl.neu_laden", "Seite neu laden", "boolean", "button", lesen = false, schreiben = true)

        anlegen("$ORDNER.einstellungen", "channel", JSONObject().put("name", "Einstellungen der App (setzen mit ack=false ändert sie)"))
        for (f in FernEinstellungen.ALLE) {
            zustand("einstellungen.${f.name}", f.titel, f.typ, f.rolle, unit = f.unit, schreiben = true, min = f.min, max = f.max)
        }
        zustand("befehl.sprechen", "Text vorlesen", "string", "text", schreiben = true)
    }

    private fun zustand(
        name: String, titel: String, typ: String, rolle: String,
        unit: String? = null, lesen: Boolean = true, schreiben: Boolean = false,
        min: Int? = null, max: Int? = null
    ) {
        val common = JSONObject()
            .put("name", titel)
            .put("type", typ)
            .put("role", rolle)
            .put("read", lesen)
            .put("write", schreiben)
        if (unit != null) common.put("unit", unit)
        if (min != null) common.put("min", min)
        if (max != null) common.put("max", max)
        anlegen("$ORDNER.$name", "state", common)
    }

    /** Objekt anlegen. Gibt es das schon, meldet ioBroker einen Fehler – das ist in Ordnung. */
    private fun anlegen(id: String, typ: String, common: JSONObject) {
        val obj = JSONObject()
            .put("type", typ)
            .put("common", common)
            .put("native", JSONObject())
        anfrage("/v1/object/$id", 10_000, "POST", obj.toString())
    }

    // ---------- HTTP ----------

    private fun schreibe(id: String, wert: Any?, ack: Boolean) {
        val text = URLEncoder.encode(wert?.toString() ?: "", "UTF-8")
        anfrage("/v1/state/$id?value=$text&ack=$ack", 10_000)
    }

    private data class Antwort(val code: Int, val text: String)

    private fun anfrage(pfad: String, leseTimeoutMs: Int, methode: String = "GET", inhalt: String? = null): Antwort {
        val c = URL(basis + pfad).openConnection() as HttpURLConnection
        c.connectTimeout = 8_000
        c.readTimeout = leseTimeoutMs
        c.requestMethod = methode
        c.useCaches = false
        try {
            if (inhalt != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(inhalt.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val strom = if (code < 400) c.inputStream else c.errorStream
            val text = strom?.bufferedReader()?.use { it.readText() } ?: ""
            return Antwort(code, text)
        } finally {
            c.disconnect()
        }
    }
}
