package de.trollo.kiosk

import android.content.Context
import org.json.JSONObject

/**
 * Alle Einstellungen der App an einer Stelle.
 * Werden dauerhaft auf dem Tablet gespeichert und lassen sich als Datei exportieren/importieren.
 */
class Einstellungen(context: Context) {

    private val p = context.applicationContext.getSharedPreferences("einstellungen", Context.MODE_PRIVATE)

    // Adressen
    var visUrl: String
        get() = p.getString(VIS_URL, STANDARD_VIS) ?: STANDARD_VIS
        set(v) = p.edit().putString(VIS_URL, v).apply()
    var iobrokerUrl: String
        get() = p.getString(IOBROKER_URL, STANDARD_IOBROKER) ?: STANDARD_IOBROKER
        set(v) = p.edit().putString(IOBROKER_URL, v).apply()

    // ioBroker-Verbindung
    var iobrokerAktiv: Boolean
        get() = p.getBoolean(IOBROKER_AKTIV, true)
        set(v) = p.edit().putBoolean(IOBROKER_AKTIV, v).apply()
    var bwmAktiv: Boolean
        get() = p.getBoolean(BWM_AKTIV, true)
        set(v) = p.edit().putBoolean(BWM_AKTIV, v).apply()
    var bwmId: String
        get() = p.getString(BWM_ID, STANDARD_BWM) ?: STANDARD_BWM
        set(v) = p.edit().putString(BWM_ID, v).apply()
    /** Alle eingetragenen Melder (mit Komma, Semikolon oder Leerzeichen getrennt) */
    val bwmIds: List<String>
        get() = bwmId.split(Regex("[,;\\s]+")).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /** Ordnername in ioBroker unter 0_userdata.0 (pro Tablet verschieden, z. B. Tablet_Kueche) */
    var iobrokerOrdner: String
        get() = p.getString(IOBROKER_ORDNER, "Tablet") ?: "Tablet"
        set(v) = p.edit().putString(IOBROKER_ORDNER, v).apply()

    // An Bildschirm anpassen („auf Seite“ wie beim Drucken)
    var anpassen: Boolean
        get() = p.getBoolean(ANPASSEN, true)
        set(v) = p.edit().putBoolean(ANPASSEN, v).apply()
    var seiteBreite: Int
        get() = p.getInt(SEITE_BREITE, 1280)
        set(v) = p.edit().putInt(SEITE_BREITE, v).apply()
    var seiteHoehe: Int
        get() = p.getInt(SEITE_HOEHE, 800)
        set(v) = p.edit().putInt(SEITE_HOEHE, v).apply()

    // Zugang
    var pin: String
        get() = p.getString(PIN, STANDARD_PIN) ?: STANDARD_PIN
        set(v) = p.edit().putString(PIN, v).apply()

    // Bedienung
    var pullRefresh: Boolean
        get() = p.getBoolean(PULL_REFRESH, true)
        set(v) = p.edit().putBoolean(PULL_REFRESH, v).apply()

    // Helligkeit (0 = Systemeinstellung, sonst 1–100 %)
    var helligkeit: Int
        get() = p.getInt(HELLIGKEIT, 0)
        set(v) = p.edit().putInt(HELLIGKEIT, v).apply()

    // Bildschirmschoner mit Uhr
    var schonerAktiv: Boolean
        get() = p.getBoolean(SCHONER_AKTIV, true)
        set(v) = p.edit().putBoolean(SCHONER_AKTIV, v).apply()
    var schonerMinuten: Int
        get() = p.getInt(SCHONER_MINUTEN, 5)
        set(v) = p.edit().putInt(SCHONER_MINUTEN, v).apply()
    var schonerHelligkeit: Int
        get() = p.getInt(SCHONER_HELLIGKEIT, 20)
        set(v) = p.edit().putInt(SCHONER_HELLIGKEIT, v).apply()

    /** VIS anhalten, solange sie nicht zu sehen ist (Uhr, Schwarzbild, Display aus) – spart Strom */
    var visAnhalten: Boolean
        get() = p.getBoolean(VIS_ANHALTEN, true)
        set(v) = p.edit().putBoolean(VIS_ANHALTEN, v).apply()

    /** Nach Uhr/Schwarzbild die App neu starten (falls WebGL/Grafiken danach fehlen) */
    var nachSchonerNeustart: Boolean
        get() = p.getBoolean(NACH_SCHONER_NEUSTART, false)
        set(v) = p.edit().putBoolean(NACH_SCHONER_NEUSTART, v).apply()

    // Zeitplan (nachts dunkel)
    var nachtAktiv: Boolean
        get() = p.getBoolean(NACHT_AKTIV, false)
        set(v) = p.edit().putBoolean(NACHT_AKTIV, v).apply()
    var nachtVon: String
        get() = p.getString(NACHT_VON, "22:00") ?: "22:00"
        set(v) = p.edit().putString(NACHT_VON, v).apply()
    var nachtBis: String
        get() = p.getString(NACHT_BIS, "06:00") ?: "06:00"
        set(v) = p.edit().putString(NACHT_BIS, v).apply()

    // Updates
    var updatePruefung: Boolean
        get() = p.getBoolean(UPDATE_PRUEFUNG, true)
        set(v) = p.edit().putBoolean(UPDATE_PRUEFUNG, v).apply()

    /** Liegt die Uhrzeit (Minuten seit Mitternacht) im Nacht-Zeitraum? */
    fun istNacht(minutenJetzt: Int): Boolean {
        if (!nachtAktiv) return false
        val von = minuten(nachtVon) ?: return false
        val bis = minuten(nachtBis) ?: return false
        return if (von <= bis) minutenJetzt in von until bis else minutenJetzt >= von || minutenJetzt < bis
    }

    /** Alle Einstellungen als JSON (für den Export). */
    fun alsJson(): JSONObject {
        val json = JSONObject()
        json.put("app", "wandtablet-kiosk")
        for ((schluessel, wert) in p.all) {
            if (schluessel in ALLE_SCHLUESSEL) json.put(schluessel, wert)
        }
        return json
    }

    /** Einstellungen aus JSON übernehmen (Import). Gibt die Anzahl übernommener Werte zurück. */
    fun ausJson(json: JSONObject): Int {
        val e = p.edit()
        var anzahl = 0
        for (schluessel in ALLE_SCHLUESSEL) {
            if (!json.has(schluessel)) continue
            when (val wert = json.get(schluessel)) {
                is Boolean -> e.putBoolean(schluessel, wert)
                is Int -> e.putInt(schluessel, wert)
                is Long -> e.putInt(schluessel, wert.toInt())
                is Double -> e.putInt(schluessel, wert.toInt())
                is String -> e.putString(schluessel, wert)
                else -> continue
            }
            anzahl++
        }
        e.apply()
        return anzahl
    }

    companion object {
        const val STANDARD_VIS = "http://192.168.1.80:8082/vis-2/index.html?Trollos%20Home#Home"
        const val STANDARD_IOBROKER = "http://192.168.1.80:8093"
        const val STANDARD_PIN = "1234"
        const val STANDARD_BWM = "zigbee2mqtt.0.0xf4b3b1fffe3c3efd.occupancy"

        private const val VIS_URL = "vis_url"
        private const val IOBROKER_URL = "iobroker_url"
        private const val PIN = "pin"
        private const val IOBROKER_AKTIV = "iobroker_aktiv"
        private const val BWM_AKTIV = "bwm_aktiv"
        private const val BWM_ID = "bwm_id"
        private const val IOBROKER_ORDNER = "iobroker_ordner"
        private const val ANPASSEN = "anpassen"
        private const val SEITE_BREITE = "seite_breite"
        private const val SEITE_HOEHE = "seite_hoehe"
        private const val PULL_REFRESH = "pull_refresh"
        private const val HELLIGKEIT = "helligkeit"
        private const val SCHONER_AKTIV = "schoner_aktiv"
        private const val SCHONER_MINUTEN = "schoner_minuten"
        private const val SCHONER_HELLIGKEIT = "schoner_helligkeit"
        private const val NACHT_AKTIV = "nacht_aktiv"
        private const val NACH_SCHONER_NEUSTART = "nach_schoner_neustart"
        private const val VIS_ANHALTEN = "vis_anhalten"
        private const val NACHT_VON = "nacht_von"
        private const val NACHT_BIS = "nacht_bis"
        private const val UPDATE_PRUEFUNG = "update_pruefung"

        private val ALLE_SCHLUESSEL = setOf(
            VIS_URL, IOBROKER_URL, IOBROKER_AKTIV, BWM_AKTIV, BWM_ID, IOBROKER_ORDNER, ANPASSEN, SEITE_BREITE, SEITE_HOEHE, PIN, PULL_REFRESH, HELLIGKEIT,
            SCHONER_AKTIV, SCHONER_MINUTEN, SCHONER_HELLIGKEIT,
            NACHT_AKTIV, NACH_SCHONER_NEUSTART, VIS_ANHALTEN, NACHT_VON, NACHT_BIS, UPDATE_PRUEFUNG
        )

        /** "22:30" → 1350 Minuten seit Mitternacht, ungültig → null */
        fun minuten(zeit: String): Int? {
            val teile = zeit.split(":")
            if (teile.size != 2) return null
            val h = teile[0].toIntOrNull() ?: return null
            val m = teile[1].toIntOrNull() ?: return null
            if (h !in 0..23 || m !in 0..59) return null
            return h * 60 + m
        }
    }
}

/**
 * Zustände, die die App selbst ermittelt (nicht exportiert): WebGL-Ergebnis, Update-Status.
 */
class Status(context: Context) {

    private val p = context.applicationContext.getSharedPreferences("status", Context.MODE_PRIVATE)

    var webgl: String
        get() = p.getString("webgl", "noch nicht geprüft") ?: ""
        set(v) = p.edit().putString("webgl", v).apply()
    var updateMeldung: String
        get() = p.getString("update_meldung", "noch nicht geprüft") ?: ""
        set(v) = p.edit().putString("update_meldung", v).apply()
    var updateZuletzt: Long
        get() = p.getLong("update_zuletzt", 0L)
        set(v) = p.edit().putLong("update_zuletzt", v).apply()
    var neueVersion: String
        get() = p.getString("neue_version", "") ?: ""
        set(v) = p.edit().putString("neue_version", v).apply()
    var iobroker: String
        get() = p.getString("iobroker", "noch nicht verbunden") ?: ""
        set(v) = p.edit().putString("iobroker", v).apply()
    var aufwecken: String
        get() = p.getString("aufwecken", "noch nicht versucht") ?: ""
        set(v) = p.edit().putString("aufwecken", v).apply()
    var tts: String
        get() = p.getString("tts", "noch nicht benutzt") ?: ""
        set(v) = p.edit().putString("tts", v).apply()
    /** Gibt es laut letzter Prüfung eine Version, die neuer ist als die installierte? Sonst Hinweis löschen. */
    fun updateOffen(installiert: String): Boolean {
        if (neueVersion.isNotEmpty() && neueVersionUrl.isNotEmpty() && UpdatePruefer.istNeuer(neueVersion, installiert)) return true
        if (neueVersion.isNotEmpty() || neueVersionUrl.isNotEmpty()) {
            neueVersion = ""
            neueVersionUrl = ""
        }
        return false
    }

    var neueVersionUrl: String
        get() = p.getString("neue_version_url", "") ?: ""
        set(v) = p.edit().putString("neue_version_url", v).apply()
}
