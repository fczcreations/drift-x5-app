package ch.fczcreations.driftx5.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/** Résultat brut d'une commande envoyée à la caméra. */
data class ApiResult(
    val command: String,
    val code: Int,
    val body: String,
    val error: String? = null,
    val millis: Long = 0,
    val at: Long = System.currentTimeMillis(),
) {
    /**
     * La caméra répond HTTP 200 même quand elle refuse une commande :
     * <Status>0</Status><ErrMsg>command not support!</ErrMsg>
     */
    val cameraError: String?
        get() {
            if (!Regex("<Status>\\s*0\\s*</Status>", RegexOption.IGNORE_CASE).containsMatchIn(body)) return null
            return Regex("<ErrMsg>([^<]*)</ErrMsg>", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1)?.trim()
                ?.ifEmpty { null } ?: "commande refusée par la caméra"
        }

    val ok: Boolean get() = error == null && code in 200..299 && cameraError == null
    val shortError: String
        get() = when {
            error == null && cameraError != null -> "caméra : $cameraError"
            error == null -> "HTTP $code"
            error.contains("unexpected end of stream", ignoreCase = true) ->
                "la caméra a coupé la connexion sans répondre"
            error.contains("Timeout", ignoreCase = true) -> "pas de réponse de la caméra"
            else -> error
        }
}

/**
 * Client de l'API HTTP publique des caméras Drift.
 * Toutes les commandes passent par : http://<ip>/cgi-bin/foream_remote_control?<commande>
 * Rien ne sort du réseau local : l'app ne parle qu'à l'adresse de la caméra.
 */
class DriftApi(val host: String, private val onLog: ((ApiResult) -> Unit)? = null) {

    val baseUrl: String get() = "http://$host"
    val rtspUrl: String get() = "rtsp://$host/live"

    fun fileUrl(item: MediaItem): String = "$baseUrl/DCIM/${item.folder}/${item.name}"

    suspend fun send(command: String, timeoutMs: Int = 6000, log: Boolean = true): ApiResult {
        val cleaned = command.trim().removePrefix("?")
            .replace(" ", "%20")
            .replace("|", "%7C")
        val result = get("/cgi-bin/foream_remote_control?$cleaned", timeoutMs).copy(command = command.trim())
        if (log) onLog?.invoke(result)
        return result
    }

    /** GET simple sur un chemin de la caméra (utilisé aussi pour lire un éventuel index /DCIM/). */
    suspend fun get(path: String, timeoutMs: Int = 6000): ApiResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val conn = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                useCaches = false
                instanceFollowRedirects = true
                setRequestProperty("Connection", "close")
            }
            try {
                val code = conn.responseCode
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
                ApiResult(path, code, String(bytes, Charsets.UTF_8), null, System.currentTimeMillis() - start)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            val msg = e.javaClass.simpleName + (e.message?.let { ": $it" } ?: "")
            ApiResult(path, -1, "", msg, System.currentTimeMillis() - start)
        }
    }

    /** Essaie de joindre la caméra rapidement (pour la détection). */
    suspend fun ping(timeoutMs: Int = 1500): Boolean =
        send("get_camera_status", timeoutMs = timeoutMs, log = false).ok
}
