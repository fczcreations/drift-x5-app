package ch.fczcreations.driftx5.api

import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Démarrage de l'aperçu « comme l'app officielle ».
 *
 * La X5 utilise une puce Ambarella. L'app Drift Life ouvre une session JSON sur le port 7878,
 * demande le démarrage du viseur, puis lit l'image en H.264 brut sur le port 8001.
 * Sans ce démarrage, le port 8001 ne diffuse rien tant qu'on n'enregistre pas.
 *
 *   → {"msg_id":257,"token":0}                       ouvrir la session (réponse : param = jeton)
 *   → {"msg_id":259,"token":J,"param":"none_force"}  démarrer le viseur
 */
object AmbaSession {

    const val PORT = 7878
    private val tokenRe = Regex("\"msg_id\"\\s*:\\s*257[^}]*?\"param\"\\s*:\\s*(\\d+)|\"param\"\\s*:\\s*(\\d+)[^}]*?\"msg_id\"\\s*:\\s*257")
    private val rvalRe = Regex("\"rval\"\\s*:\\s*(-?\\d+)[^}]*?\"msg_id\"\\s*:\\s*(\\d+)|\"msg_id\"\\s*:\\s*(\\d+)[^}]*?\"rval\"\\s*:\\s*(-?\\d+)")

    /** Démarre le viseur. Renvoie un résumé lisible ; [log] reçoit chaque échange (onglet Console). */
    fun startViewfinder(host: String, log: (String, String, Boolean) -> Unit): Boolean {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, PORT), 4000)
                s.soTimeout = 1500
                val out = s.getOutputStream()
                val input = s.getInputStream()

                val open = "{\"msg_id\":257,\"token\":0}"
                out.write(open.toByteArray()); out.flush()
                val r1 = readFor(input, 1500) { tokenRe.containsMatchIn(it) }
                log("7878 · $open", r1, true)
                val m = tokenRe.find(r1)
                val token = m?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() } ?: "0"

                var ok = false
                for (param in listOf("\"none_force\"", null)) {
                    val cmd = if (param != null) {
                        "{\"msg_id\":259,\"token\":$token,\"param\":$param}"
                    } else {
                        "{\"msg_id\":259,\"token\":$token}"
                    }
                    out.write(cmd.toByteArray()); out.flush()
                    val r = readFor(input, 1500) { body -> rvalOf(body, 259) != null }
                    val rval = rvalOf(r, 259)
                    ok = rval == 0
                    log("7878 · $cmd", r.ifBlank { "(pas de réponse)" }, ok || rval == null)
                    if (ok || rval == null) break
                }
                ok
            }
        } catch (e: Exception) {
            log("7878 · connexion", "${e.javaClass.simpleName}: ${e.message}", false)
            false
        }
    }

    private fun rvalOf(body: String, msgId: Int): Int? {
        for (m in rvalRe.findAll(body)) {
            val g = m.groupValues
            val (rval, id) = if (g[1].isNotEmpty()) g[1] to g[2] else g[4] to g[3]
            if (id.toIntOrNull() == msgId) return rval.toIntOrNull()
        }
        return null
    }

    private fun readFor(input: InputStream, maxMs: Long, done: (String) -> Boolean): String {
        val sb = StringBuilder()
        val buf = ByteArray(4096)
        val end = System.currentTimeMillis() + maxMs
        while (System.currentTimeMillis() < end) {
            val n = try {
                input.read(buf)
            } catch (_: SocketTimeoutException) {
                break
            }
            if (n < 0) break
            sb.append(String(buf, 0, n, Charsets.UTF_8))
            if (done(sb.toString())) break
        }
        return sb.toString()
    }
}
