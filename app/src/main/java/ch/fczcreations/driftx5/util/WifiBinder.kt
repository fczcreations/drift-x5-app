package ch.fczcreations.driftx5.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import java.net.Inet4Address

/**
 * Force le trafic de l'app sur le Wi-Fi.
 *
 * Quand le téléphone est connecté au Wi-Fi de la caméra (qui n'a pas d'accès Internet),
 * Android a tendance à envoyer le trafic par les données mobiles : la caméra devient
 * alors injoignable. C'est un bug classique des apps de caméra ; on le règle ici.
 */
class WifiBinder(context: Context) {

    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    var wifiNetwork: Network? = null
        private set

    fun start() {
        if (callback != null) return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wifiNetwork = network
                cm.bindProcessToNetwork(network)
            }

            override fun onLost(network: Network) {
                if (network == wifiNetwork) {
                    wifiNetwork = null
                    cm.bindProcessToNetwork(null)
                }
            }
        }
        try {
            cm.registerNetworkCallback(request, cb)
            callback = cb
        } catch (_: Exception) {
            // Pas bloquant : l'app fonctionne aussi sans liaison forcée.
        }
    }

    fun stop() {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
        runCatching { cm.bindProcessToNetwork(null) }
    }

    /** Passerelle du Wi-Fi actuel : en mode « Wi-Fi de la caméra », c'est en général la caméra. */
    fun gateway(): String? {
        val network = wifiNetwork ?: return null
        val lp = cm.getLinkProperties(network) ?: return null
        val viaRoute = lp.routes.firstOrNull { r ->
            val g = r.gateway
            r.isDefaultRoute && g is Inet4Address && !g.isAnyLocalAddress
        }?.gateway?.hostAddress
        if (viaRoute != null) return viaRoute
        return if (Build.VERSION.SDK_INT >= 30) lp.dhcpServerAddress?.hostAddress else null
    }

    /** Adresse IPv4 du téléphone sur le Wi-Fi (affichée pour aider au diagnostic). */
    fun phoneIp(): String? {
        val network = wifiNetwork ?: return null
        return cm.getLinkProperties(network)?.linkAddresses
            ?.firstOrNull { it.address is Inet4Address }
            ?.address?.hostAddress
    }
}
