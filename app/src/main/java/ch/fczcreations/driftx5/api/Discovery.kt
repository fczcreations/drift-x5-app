package ch.fczcreations.driftx5.api

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.net.SocketTimeoutException

/**
 * Recherche de la caméra, deux méthodes en parallèle :
 *  1. Écoute de l'annonce UDP (port 5555) que la caméra diffuse en mode « réseau local »
 *     Format documenté : 5|numéro_de_série|modèle|...|statut (L = live RTMP en cours)
 *  2. Test direct des adresses probables en mode « Wi-Fi de la caméra »
 *     (192.168.42.1 d'après la doc Drift, et la passerelle du Wi-Fi actuel).
 */
object Discovery {

    const val UDP_PORT = 5555
    const val AP_DEFAULT_IP = "192.168.42.1"

    suspend fun search(
        context: Context,
        gateway: String?,
        durationMs: Long = 6000,
        onError: (String) -> Unit = {},
        onFound: (FoundCamera) -> Unit,
    ) = coroutineScope {
        launch(Dispatchers.IO) { listenUdp(context, durationMs, onError, onFound) }
        val candidates = listOfNotNull(AP_DEFAULT_IP, gateway).distinct()
        for (ip in candidates) {
            launch(Dispatchers.IO) {
                if (DriftApi(ip).ping()) {
                    onFound(FoundCamera(ip, "Drift", "", false, "Wi-Fi de la caméra"))
                }
            }
        }
    }

    private suspend fun listenUdp(
        context: Context,
        durationMs: Long,
        onError: (String) -> Unit,
        onFound: (FoundCamera) -> Unit,
    ) {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("drift-x5-discovery")?.apply {
            setReferenceCounted(false)
            acquire()
        }
        try {
            DatagramSocket(null as SocketAddress?).use { socket ->
                socket.reuseAddress = true
                socket.broadcast = true
                socket.soTimeout = 500
                socket.bind(InetSocketAddress(UDP_PORT))
                val buffer = ByteArray(2048)
                val end = System.currentTimeMillis() + durationMs
                while (System.currentTimeMillis() < end && currentCoroutineContext().isActive) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val ip = packet.address?.hostAddress ?: continue
                    val text = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                    val parts = text.split('|')
                    if (parts.firstOrNull()?.trim() != "5") continue
                    onFound(
                        FoundCamera(
                            ip = ip,
                            model = parts.getOrNull(2)?.takeIf { it.isNotBlank() } ?: "Drift",
                            serial = parts.getOrNull(1).orEmpty(),
                            rtmpLive = parts.lastOrNull()?.trim().equals("L", ignoreCase = true),
                            via = "Réseau local",
                        )
                    )
                }
            }
        } catch (e: Exception) {
            onError("Écoute UDP impossible : ${e.message ?: e.javaClass.simpleName}")
        } finally {
            runCatching { lock?.release() }
        }
    }
}
