package ch.fczcreations.driftx5

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ch.fczcreations.driftx5.api.AmbaSession
import ch.fczcreations.driftx5.api.ApiResult
import ch.fczcreations.driftx5.api.CameraStatus
import ch.fczcreations.driftx5.api.Discovery
import ch.fczcreations.driftx5.api.DriftApi
import ch.fczcreations.driftx5.api.FoundCamera
import ch.fczcreations.driftx5.api.MediaItem
import ch.fczcreations.driftx5.api.Parsers
import ch.fczcreations.driftx5.api.X5
import ch.fczcreations.driftx5.util.PhoneStorage
import ch.fczcreations.driftx5.util.WifiBinder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Tab(val label: String) {
    LIVE("Live"),
    SETTINGS("Réglages"),
    GALLERY("Galerie"),
    BROADCAST("Diffusion"),
    CONSOLE("Console"),
}

enum class StreamMode(val label: String) {
    /** Comme l'app officielle : viseur démarré sur le port 7878, image H.264 sur le port 8001. */
    DIRECT("Direct (comme l'app Drift)"),
    RTSP_TCP("RTSP (TCP)"),
}

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("drift_x5", Context.MODE_PRIVATE)
    val wifi = WifiBinder(app).also { it.start() }

    // ---- Connexion -------------------------------------------------------------------------
    var api by mutableStateOf<DriftApi?>(null)
        private set
    var status by mutableStateOf<CameraStatus?>(null)
        private set
    var online by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    var tab by mutableStateOf(Tab.LIVE)

    val log = mutableStateListOf<ApiResult>()
    val found = mutableStateListOf<FoundCamera>()
    var searching by mutableStateOf(false)
        private set

    val lastIp: String? get() = prefs.getString("last_ip", null)

    var streamMode by mutableStateOf(
        runCatching { StreamMode.valueOf(prefs.getString("stream_mode_v2", null) ?: "") }.getOrDefault(StreamMode.DIRECT)
    )
        private set

    // ---- État local (miroir de la caméra) -------------------------------------------------
    var recording by mutableStateOf(false)
        private set
    var photoMode by mutableStateOf(false)
        private set
    var rtmpLive by mutableStateOf(false)
        private set
    var zoom by mutableStateOf(prefs.getInt("zoom", 0))
        private set

    /** Derniers réglages connus (lus sur la caméra ou envoyés depuis l'app). */
    val settings = mutableStateMapOf<String, String>()

    /** Réglages tels que renvoyés par get_camera_setting (noms bruts de la caméra). */
    val cameraSettings = mutableStateMapOf<String, String>()
    var cameraSettingsRaw by mutableStateOf("")
        private set

    var laserOn by mutableStateOf(false)
        private set

    /**
     * Incrémenté pour relancer l'aperçu. La caméra redémarre son flux quand on lance ou
     * arrête un enregistrement, ou qu'on change de mode : l'aperçu se fige sans relance.
     */
    var liveEpoch by mutableStateOf(0)
        private set

    fun restartPreview(delayMs: Long = 0) {
        viewModelScope.launch {
            if (delayMs > 0) delay(delayMs)
            liveEpoch++
        }
    }

    // ---- Galerie ---------------------------------------------------------------------------
    val media = mutableStateListOf<MediaItem>()
    val thumbs = mutableStateMapOf<String, MediaItem>() // nom de base -> .THM
    var mediaLoading by mutableStateOf(false)
        private set
    var mediaRaw by mutableStateOf("")
        private set
    var transfer by mutableStateOf<String?>(null)
        private set

    private var pollJob: Job? = null

    init {
        prefs.all.forEach { (k, v) ->
            if (k.startsWith("set_") && v is String) settings[k.removePrefix("set_")] = v
        }
    }

    fun pref(key: String, default: String = ""): String = prefs.getString("p_$key", default) ?: default
    fun savePref(key: String, value: String) = prefs.edit().putString("p_$key", value).apply()

    // ---- Connexion -------------------------------------------------------------------------

    fun search() {
        if (searching) return
        viewModelScope.launch {
            searching = true
            found.clear()
            Discovery.search(
                context = getApplication(),
                gateway = wifi.gateway(),
                onError = { err -> viewModelScope.launch { message = err } },
            ) { cam ->
                viewModelScope.launch {
                    val i = found.indexOfFirst { it.ip == cam.ip }
                    if (i < 0) found.add(cam) else if (cam.via == "Réseau local") found[i] = cam
                }
            }
            searching = false
            if (found.isEmpty()) message = "Aucune caméra trouvée. Vérifie le Wi-Fi, ou saisis l'adresse IP."
        }
    }

    fun connect(ip: String) {
        val host = ip.trim()
        if (host.isEmpty()) return
        api = DriftApi(host) { r ->
            viewModelScope.launch {
                log.add(0, r)
                if (log.size > 300) log.removeAt(log.lastIndex)
            }
        }
        prefs.edit().putString("last_ip", host).apply()
        online = false
        status = null
        clockChecked = false
        media.clear()
        tab = Tab.LIVE
        startPolling()
    }

    fun disconnect() {
        pollJob?.cancel()
        api = null
        status = null
        online = false
        media.clear()
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive) {
                val a = api ?: break
                val r = a.send("get_camera_status", timeoutMs = 3000, log = false)
                if (a != api) break
                online = r.ok
                if (r.ok) {
                    val s = CameraStatus.parse(r.body)
                    status = s
                    s.recording?.let { recording = it }
                    s.mode?.let { photoMode = it == 1 }
                    syncFromStatus(s)
                }
                delay(if (r.ok) 3000 else 5000)
            }
        }
    }

    /**
     * Démarre le viseur de la caméra (port 7878, protocole Ambarella), comme l'app officielle.
     * Appelé depuis le fil du lecteur vidéo : bloquant.
     */
    fun startViewfinderBlocking(host: String) {
        AmbaSession.startViewfinder(host) { command, body, ok ->
            val r = ApiResult(command, if (ok) 200 else -1, body, if (ok) null else "refusé ou sans réponse")
            viewModelScope.launch {
                log.add(0, r)
                if (log.size > 300) log.removeAt(log.lastIndex)
            }
        }
    }

    private var clockChecked = false

    /** Réglages réels lus dans get_camera_status (plus fiable que les valeurs mémorisées). */
    private fun syncFromStatus(s: CameraStatus) {
        val v = s.values
        v["res"]?.let { settings["video_res"] = it }
        v["framerate"]?.let { settings["video_framerate"] = it }
        v["bitrate"]?.let { settings["video_bitrate"] = it }
        v["mic"]?.let { settings["mic_sensitivity"] = it }
        listOf(
            "stream_res", "stream_framerate", "stream_bitrate", "dzoom", "filter", "exposure", "led", "fov",
            "thm", "stamp", "eis", "speaker_volume", "iso", "voice", "language", "cardv", "cardv_interval",
            "video_timelapse", "video_timelapse_interval",
        ).forEach { k -> v[k]?.let { settings[k] = it } }

        // Heure de la caméra : corrigée automatiquement une fois par connexion si elle dérive.
        if (!clockChecked) {
            clockChecked = true
            val camTime = s.cameraTime?.let {
                runCatching { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(it)?.time }.getOrNull()
            }
            if (camTime != null && kotlin.math.abs(camTime - System.currentTimeMillis()) > 120_000) {
                syncClock()
            }
        }
    }

    fun changeStreamMode(mode: StreamMode) {
        streamMode = mode
        prefs.edit().putString("stream_mode_v2", mode.name).apply()
    }

    // ---- Commandes génériques ---------------------------------------------------------------

    suspend fun call(command: String): ApiResult? = api?.send(command)

    fun exec(command: String, success: String? = null, after: (ApiResult) -> Unit = {}) {
        viewModelScope.launch {
            val r = call(command) ?: return@launch
            if (r.ok) {
                if (success != null) message = success
            } else {
                message = "Échec « ${command.substringBefore('=')} » : ${r.shortError}"
            }
            after(r)
        }
    }

    fun setSetting(key: String, value: String) {
        exec("$key=$value") {
            if (it.ok) {
                settings[key] = value
                prefs.edit().putString("set_$key", value).apply()
            }
        }
    }

    fun readSettings() {
        exec("get_camera_setting") { r ->
            if (!r.ok) return@exec
            cameraSettingsRaw = r.body
            cameraSettings.clear()
            Parsers.keyValues(r.body).filterKeys { it != "status" && it != "errmsg" }.forEach { (k, v) ->
                cameraSettings[k] = v
                val key = if (k == "mic") "mic_sensitivity" else k
                settings[key] = v
            }
            laserKey?.let { k -> cameraSettings[k]?.let { laserOn = it == "1" } }
        }
    }

    // ---- Laser de visée et volume du haut-parleur ------------------------------------------
    // Ces deux réglages existent sur la X5 (commandes vocales « Light up » et « Volume up »)
    // mais Drift ne documente pas leur nom dans l'API HTTP. On prend le nom renvoyé par
    // get_camera_setting s'il y figure, sinon un nom modifiable dans les réglages.

    private fun detect(vararg hints: String): String? =
        cameraSettings.keys.firstOrNull { k -> hints.any { k.contains(it, ignoreCase = true) } }

    val laserKey: String?
        get() = pref("laser_key").ifBlank { null } ?: detect("laser", "light", "pointer")

    /** Le laser n'est affiché que si on connaît une commande que la caméra accepte. */
    var laserKnown by mutableStateOf(pref("laser_key").isNotBlank())
        private set
    var laserProbe by mutableStateOf<String?>(null)
        private set

    /**
     * Essaie une liste de noms pour la commande du laser. Chaque nom refusé est ignoré ;
     * les noms acceptés sont gardés, et le premier devient la commande du laser.
     */
    fun probeLaser() {
        if (laserProbe != null) return
        viewModelScope.launch {
            val accepted = mutableListOf<String>()
            for ((i, name) in X5.laserCandidates.withIndex()) {
                laserProbe = "Essai ${i + 1}/${X5.laserCandidates.size} : $name=1"
                val r = call("$name=1") ?: break
                if (r.ok) accepted += name
                delay(250)
            }
            laserProbe = null
            if (accepted.isEmpty()) {
                message = "Aucun nom accepté par la caméra : le laser n'est pas commandable par le Wi-Fi avec ces noms."
            } else {
                savePref("laser_key", accepted.first())
                laserKnown = true
                laserOn = true
                message = "Acceptée(s) : ${accepted.joinToString()}. Le point rouge s'est-il allumé ?"
            }
        }
    }

    fun forgetLaser() {
        savePref("laser_key", "")
        laserKnown = false
    }

    val speakerKey: String?
        get() = pref("speaker_key").ifBlank { null } ?: detect("speaker", "volume", "vol")

    fun setLaser(on: Boolean) {
        val key = laserKey ?: "laser"
        exec("$key=${if (on) 1 else 0}") { if (it.ok) laserOn = on }
    }

    fun setSpeakerVolume(level: Int) {
        val key = speakerKey ?: "speaker_volume"
        setSetting(key, level.toString())
    }

    // ---- Prise de vue ----------------------------------------------------------------------

    fun changePhotoMode(photo: Boolean) {
        exec(if (photo) "switch_photo_mode" else "switch_video_mode") {
            if (it.ok) {
                photoMode = photo
                restartPreview(1500)
            }
        }
    }

    fun toggleRecord() {
        viewModelScope.launch {
            if (recording) {
                val r = call("stop_record") ?: return@launch
                if (r.ok) recording = false else message = "Arrêt impossible : ${r.shortError}"
                restartPreview(1500)
            } else {
                if (photoMode) {
                    call("switch_video_mode")
                    photoMode = false
                    delay(400)
                }
                val r = call("start_record") ?: return@launch
                if (r.ok) recording = true else message = "Enregistrement impossible : ${r.shortError}"
                restartPreview(1500)
            }
        }
    }

    fun recordNamed(name: String, id: String) {
        viewModelScope.launch {
            if (photoMode) {
                call("switch_video_mode")
                photoMode = false
                delay(400)
            }
            val r = call("record_with_param=$name&sec_id=$id") ?: return@launch
            restartPreview(1500)
            if (r.ok) {
                recording = true
                message = "Enregistrement « ${name}_$id » lancé"
            } else {
                message = "Échec : ${r.shortError}"
            }
        }
    }

    fun takePhoto() {
        viewModelScope.launch {
            if (!photoMode) {
                call("switch_photo_mode")
                photoMode = true
                delay(500)
            }
            val r = call("take_photo") ?: return@launch
            message = if (r.ok) "Photo prise" else "Photo impossible : ${r.shortError}"
            restartPreview(1500)
        }
    }

    fun changeZoom(level: Int) {
        zoom = level
        prefs.edit().putInt("zoom", level).apply()
        exec("dzoom=$level")
    }

    fun syncClock() {
        val now = SimpleDateFormat("yyyy-MM-dd_HH:mm:ss", Locale.US).format(Date())
        exec("set_time=$now", success = "Heure réglée : ${now.replace('_', ' ')}")
    }

    // ---- Galerie ---------------------------------------------------------------------------

    fun loadMedia() {
        val a = api ?: return
        if (mediaLoading) return
        viewModelScope.launch {
            mediaLoading = true
            val raw = StringBuilder()
            val items = LinkedHashSet<MediaItem>()

            val rf = a.send("list_folders=/tmp/SD0/DCIM")
            raw.append("list_folders → ").append(rf.body.ifBlank { rf.shortError }).append("\n\n")
            val folders = Parsers.folders(rf.body).toMutableList()

            val rr = a.send("list_files=/tmp/SD0/DCIM")
            raw.append("list_files → ").append(rr.body.ifBlank { rr.shortError }).append("\n\n")
            items += Parsers.files(rr.body, folders.singleOrNull())
            folders += items.map { it.folder }
            val folderList = folders.distinct()

            if (items.isEmpty() && folderList.isNotEmpty()) {
                for (f in folderList) {
                    val r = a.send("list_files=/tmp/SD0/DCIM/$f")
                    raw.append("list_files $f → ").append(r.body.ifBlank { r.shortError }).append("\n\n")
                    items += Parsers.files(r.body, f)
                }
            }

            // Dernier recours : index HTML éventuel servi par la caméra.
            if (items.isEmpty()) {
                val index = a.get("/DCIM/")
                val dirs = if (index.ok) Parsers.hrefs(index.body).filter { Parsers.folders(it).isNotEmpty() } else emptyList()
                for (d in (dirs + folderList).distinct()) {
                    val page = a.get("/DCIM/$d/")
                    if (page.ok) items += Parsers.files(Parsers.hrefs(page.body).joinToString("\n"), d)
                }
            }

            val all = items.toList()
            thumbs.clear()
            all.filter { it.extension == "thm" }.forEach { thumbs[it.baseName.uppercase()] = it }
            media.clear()
            media.addAll(
                all.filter { it.extension != "thm" }
                    .sortedWith(compareByDescending<MediaItem> { it.folder }.thenByDescending { it.name })
            )
            mediaRaw = raw.toString()
            mediaLoading = false
            if (media.isEmpty()) message = "Aucun fichier trouvé (voir le détail en bas de la galerie)"
        }
    }

    fun thumbUrl(item: MediaItem): String? {
        val a = api ?: return null
        if (item.isPhoto) return a.fileUrl(item)
        val thm = thumbs[item.baseName.uppercase()] ?: return null
        return a.fileUrl(thm)
    }

    fun deleteMedia(items: List<MediaItem>, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            var failed = 0
            for (item in items) {
                val r = call("delete_media_file=${item.path}") ?: break
                if (r.ok) {
                    media.remove(item)
                    thumbs.remove(item.baseName.uppercase())?.let { call("delete_media_file=${it.path}") }
                } else {
                    failed++
                }
            }
            message = if (failed == 0) "${items.size} fichier(s) supprimé(s)" else "$failed suppression(s) en échec"
            onDone()
        }
    }

    fun downloadMedia(items: List<MediaItem>) {
        val a = api ?: return
        if (transfer != null) return
        viewModelScope.launch {
            var ok = 0
            items.forEachIndexed { index, item ->
                val label = "${index + 1}/${items.size} · ${item.name}"
                transfer = "$label · 0 %"
                val uri = runCatching {
                    PhoneStorage.download(getApplication(), a.fileUrl(item), item.name, item.mimeType) { p ->
                        viewModelScope.launch { transfer = "$label · ${(p * 100).toInt()} %" }
                    }
                }.onFailure { message = "Échec ${item.name} : ${it.message}" }.getOrNull()
                if (uri != null) ok++
            }
            transfer = null
            message = "$ok fichier(s) enregistré(s) dans la galerie du téléphone (dossier DriftX5)"
        }
    }

    // ---- Diffusion RTMP --------------------------------------------------------------------

    fun startRtmp(url: String, res: String, bitrate: String) {
        val address = url.trim().removePrefix("rtmp://").removePrefix("RTMP://").replace("&", "***")
        if (address.isBlank()) {
            message = "Indique l'adresse du serveur RTMP"
            return
        }
        savePref("rtmp_url", url.trim())
        exec("start_rtmp_with_param=$address&stream_res=$res&stream_bitrate=$bitrate") {
            if (it.ok) {
                rtmpLive = true
                message = "Diffusion RTMP lancée"
            }
        }
    }

    fun stopRtmp() {
        exec("stop_rtmp", success = "Diffusion arrêtée") { if (it.ok) rtmpLive = false }
    }

    // ---- Audio (X5 / X5 Mini) --------------------------------------------------------------

    fun playSdAudio(fileName: String) {
        val name = fileName.trim().removePrefix("/tmp/SD0/").removePrefix("/")
        if (name.isEmpty()) return
        savePref("audio_sd", name)
        exec("play_audio_file=/tmp/SD0/$name", success = "Lecture lancée sur la caméra")
    }

    fun stopSdAudio() = exec("stop_play_audio_file", success = "Lecture arrêtée")

    fun playRemoteAudio(url: String, sizeText: String) {
        val u = url.trim()
        if (u.isEmpty()) return
        savePref("audio_url", u)
        viewModelScope.launch {
            var size = sizeText.trim().toLongOrNull()
            if (size == null) {
                size = headSize(u)
                if (size == null) {
                    message = "Taille du fichier inconnue : saisis-la en octets"
                    return@launch
                }
            }
            val encoded = URLEncoder.encode(u, "UTF-8")
            val r = call("play_audio_url=$encoded&file_size=$size") ?: return@launch
            message = if (r.ok) "Lecture lancée ($size octets)" else "Échec : ${r.shortError}"
        }
    }

    private suspend fun headSize(url: String): Long? = withContext(Dispatchers.IO) {
        runCatching {
            val c = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 5000
                readTimeout = 5000
            }
            try {
                c.contentLengthLong.takeIf { it > 0 }
            } finally {
                c.disconnect()
            }
        }.getOrNull()
    }

    fun startRtspAudio(url: String) {
        val u = url.trim()
        if (u.isEmpty()) return
        savePref("audio_rtsp", u)
        viewModelScope.launch {
            val r1 = call("rtsp_url=$u") ?: return@launch
            if (!r1.ok) {
                message = "Échec rtsp_url : ${r1.shortError}"
                return@launch
            }
            val r2 = call("start_rtsp=$u") ?: return@launch
            message = if (r2.ok) "Lecture du flux audio lancée" else "Échec start_rtsp : ${r2.shortError}"
        }
    }

    fun stopRtspAudio() = exec("stop_rtsp", success = "Flux audio arrêté")

    override fun onCleared() {
        wifi.stop()
        super.onCleared()
    }
}
