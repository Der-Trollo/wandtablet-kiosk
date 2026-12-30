package de.trollo.kiosk

/**
 * Einstellungen, die zusätzlich über ioBroker gelesen und geändert werden können
 * (Datenpunkte unter 0_userdata.0.<Ordner>.einstellungen.*).
 *
 * Bewusst NICHT dabei: PIN, ioBroker-Adresse, Ordnername, „Mit ioBroker verbinden“ –
 * ein Fehler dort würde die Verbindung kappen bzw. gehört nicht im Klartext nach ioBroker.
 */
data class FernEinstellung(
    val name: String,
    val titel: String,
    val typ: String,            // "boolean", "number", "string"
    val rolle: String,
    val unit: String? = null,
    val min: Int? = null,
    val max: Int? = null,
    val lesen: (Einstellungen) -> Any,
    /** Gibt false zurück, wenn der Wert ungültig ist (dann wird nichts geändert). */
    val setzen: (Einstellungen, Any?) -> Boolean
)

object FernEinstellungen {

    private fun alsBool(v: Any?): Boolean? = when (v) {
        is Boolean -> v
        is Number -> v.toInt() != 0
        else -> when (v?.toString()?.trim()?.lowercase()) {
            "true", "1", "an", "ein", "on" -> true
            "false", "0", "aus", "off" -> false
            else -> null
        }
    }

    private fun alsZahl(v: Any?, min: Int, max: Int): Int? {
        val z = (v as? Number)?.toInt() ?: v?.toString()?.trim()?.replace(',', '.')?.toDoubleOrNull()?.toInt() ?: return null
        return if (z in min..max) z else null
    }

    private fun bool(name: String, titel: String, lesen: (Einstellungen) -> Boolean, setzen: (Einstellungen, Boolean) -> Unit) =
        FernEinstellung(name, titel, "boolean", "switch", lesen = lesen, setzen = { e, v ->
            val b = alsBool(v)
            if (b == null) false else { setzen(e, b); true }
        })

    private fun zahl(name: String, titel: String, unit: String?, min: Int, max: Int,
                     lesen: (Einstellungen) -> Int, setzen: (Einstellungen, Int) -> Unit) =
        FernEinstellung(name, titel, "number", "level", unit, min, max, lesen = lesen, setzen = { e, v ->
            val z = alsZahl(v, min, max)
            if (z == null) false else { setzen(e, z); true }
        })

    private fun zeit(name: String, titel: String, lesen: (Einstellungen) -> String, setzen: (Einstellungen, String) -> Unit) =
        FernEinstellung(name, titel, "string", "text", lesen = lesen, setzen = { e, v ->
            val t = v?.toString()?.trim() ?: ""
            val m = Einstellungen.minuten(t)
            if (m == null) false else { setzen(e, String.format("%02d:%02d", m / 60, m % 60)); true }
        })

    val ALLE: List<FernEinstellung> = listOf(
        FernEinstellung("vis_url", "Adresse der Visualisierung", "string", "url",
            lesen = { it.visUrl },
            setzen = { e, v ->
                val u = v?.toString()?.trim() ?: ""
                if (u.startsWith("http://") || u.startsWith("https://")) { e.visUrl = u; true } else false
            }),
        bool("anpassen", "Seite an Bildschirm anpassen", { it.anpassen }, { e, b -> e.anpassen = b }),
        zahl("seite_breite", "Seite gebaut für Breite", "px", 100, 10000, { it.seiteBreite }, { e, z -> e.seiteBreite = z }),
        zahl("seite_hoehe", "Seite gebaut für Höhe", "px", 100, 10000, { it.seiteHoehe }, { e, z -> e.seiteHoehe = z }),
        bool("pull_refresh", "Pull-to-Refresh", { it.pullRefresh }, { e, b -> e.pullRefresh = b }),
        zahl("helligkeit", "Helligkeit normal (0 = Systemeinstellung)", "%", 0, 100, { it.helligkeit }, { e, z -> e.helligkeit = z }),
        bool("schoner_aktiv", "Uhr anzeigen, wenn niemand bedient", { it.schonerAktiv }, { e, b -> e.schonerAktiv = b }),
        zahl("schoner_minuten", "Schoner nach Minuten ohne Berührung", "min", 1, 60, { it.schonerMinuten }, { e, z -> e.schonerMinuten = z }),
        zahl("schoner_helligkeit", "Helligkeit während der Uhr", "%", 1, 100, { it.schonerHelligkeit }, { e, z -> e.schonerHelligkeit = z }),
        bool("nacht_aktiv", "Nachts Schwarzbild statt Uhr", { it.nachtAktiv }, { e, b -> e.nachtAktiv = b }),
        zeit("nacht_von", "Dunkel ab (HH:MM)", { it.nachtVon }, { e, t -> e.nachtVon = t }),
        zeit("nacht_bis", "Dunkel bis (HH:MM)", { it.nachtBis }, { e, t -> e.nachtBis = t }),
        bool("vis_anhalten", "VIS anhalten, solange sie nicht zu sehen ist (spart Strom)", { it.visAnhalten }, { e, b -> e.visAnhalten = b }),
        bool("neustart_im_dunkeln", "App im Dunkeln vorab neu starten", { it.nachSchonerNeustart }, { e, b -> e.nachSchonerNeustart = b }),
        bool("update_pruefung", "Täglich auf neue Version prüfen", { it.updatePruefung }, { e, b -> e.updatePruefung = b }),
        bool("bewegung_weckt", "Bewegungsmelder weckt das Display", { it.bwmAktiv }, { e, b -> e.bwmAktiv = b }),
        FernEinstellung("bewegungsmelder", "Datenpunkte der Bewegungsmelder (Komma-getrennt)", "string", "text",
            lesen = { it.bwmId },
            setzen = { e, v -> e.bwmId = v?.toString()?.trim() ?: ""; true })
    )

    fun finde(name: String) = ALLE.firstOrNull { it.name == name }
}
