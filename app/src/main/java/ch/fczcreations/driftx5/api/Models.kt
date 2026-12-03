package ch.fczcreations.driftx5.api

/** Un fichier photo/vidéo sur la carte SD de la caméra (sous /DCIM). */
data class MediaItem(val folder: String, val name: String) {
    val path: String get() = "$folder/$name"
    val extension: String get() = name.substringAfterLast('.', "").lowercase()
    val isVideo: Boolean get() = extension == "mp4" || extension == "mov"
    val isPhoto: Boolean get() = extension == "jpg" || extension == "jpeg"
    val baseName: String get() = name.substringBeforeLast('.')
    val mimeType: String get() = if (isVideo) "video/mp4" else "image/jpeg"
}

/** État renvoyé par get_camera_status. Le format exact n'est pas documenté : on garde aussi le texte brut. */
data class CameraStatus(val raw: String, val values: Map<String, String>) {
    val battery: String? get() = values["battary"] ?: values["battery"] ?: values["bat"]
    /** Espace libre, ex. « 27,9 Go libres sur 29,1 Go » (la X5 donne sd_free / sd_total en Ko). */
    val sd: String?
        get() {
            val free = values["sd_free"]?.toDoubleOrNull()
            val total = values["sd_total"]?.toDoubleOrNull()
            if (free != null && total != null && total > 0) {
                val gb = 1024.0 * 1024.0
                return String.format(java.util.Locale.FRANCE, "%.1f Go libres sur %.1f Go", free / gb, total / gb)
            }
            return values["sd"]?.let { "$it % libre" }
        }
    val recTime: Int? get() = values["rec_time"]?.toIntOrNull()
    val mode: Int? get() = (values["capture_mode"] ?: values["mode"])?.toIntOrNull()
    val version: String? get() = values["fw_ver"] ?: values["ver"] ?: values["version"]
    val cameraTime: String? get() = values["time"]
    val recording: Boolean? get() = recTime?.let { it > 0 }

    val modeLabel: String?
        get() = when (mode) {
            0 -> "Vidéo"
            1 -> "Photo"
            2 -> "Timelapse"
            3 -> "Rafale"
            else -> null
        }

    companion object {
        fun parse(body: String) = CameraStatus(body, Parsers.keyValues(body))
    }
}

/** Caméra trouvée sur le réseau. */
data class FoundCamera(
    val ip: String,
    val model: String,
    val serial: String,
    val rtmpLive: Boolean,
    val via: String,
)

/** Valeurs documentées par Drift pour la X5 / X5 Mini. */
object X5 {
    /**
     * Noms possibles pour la commande du laser de visée, absente de la doc Drift.
     * La caméra répond « command not support! » aux noms qu'elle ne connaît pas : sans risque.
     */
    val laserCandidates = listOf(
        "laser", "laser_light", "laserlight", "laser_led", "led_laser", "laser_on", "laser_switch",
        "laser_enable", "laser_status", "laser_mode", "laser_pointer", "set_laser", "light", "light_up",
        "lightup", "light_on", "light_switch", "light_mode", "red_light", "redlight", "red_led", "led_red",
        "pointer", "aim", "aim_light", "positioning", "position_light", "locate", "locate_light",
        "center_light", "cross_light", "flashlight", "flash_light", "torch", "lamp", "fill_light", "led2",
    )

    val resolutions = listOf(
        "0" to "4K",
        "1" to "4K UHD",
        "2" to "2.7K",
        "3" to "1080p",
        "4" to "720p",
        "5" to "WVGA",
    )

    /** Cadences autorisées en enregistrement, par résolution (doc Drift). */
    val videoFrameRates = mapOf(
        "0" to listOf(24, 25),
        "1" to listOf(24, 25, 30),
        "2" to listOf(24, 25, 30, 50),
        "3" to listOf(24, 25, 30, 50, 60, 100, 120),
        "4" to listOf(25, 30, 50, 60, 100, 120, 240),
        "5" to listOf(25, 30),
    )

    val bitratePresets = listOf(2_000_000, 4_000_000, 6_000_000, 8_000_000, 12_000_000, 20_000_000)

    val exposures = listOf("4" to "−2", "3" to "−1", "0" to "0", "1" to "+1", "2" to "+2")
    val filters = listOf("0" to "Normal", "1" to "Vif", "2" to "Basse lumière", "3" to "Aquatique")
    val fovs = listOf("140" to "140°", "115" to "115°", "90" to "90°")

    /** Réglages non documentés mais renvoyés par la X5 (get_camera_setting). */
    val speakerVolumes = (0..6).map { "$it" to if (it == 0) "0" else "$it" }
    val isos = listOf("0" to "Auto", "1" to "100", "2" to "200", "3" to "400", "4" to "800")
    val loopIntervals = listOf("60" to "1 min", "180" to "3 min", "300" to "5 min", "600" to "10 min")
    val timelapseIntervals = listOf("1" to "1 s", "2" to "2 s", "5" to "5 s", "10" to "10 s", "30" to "30 s", "60" to "60 s")
}
