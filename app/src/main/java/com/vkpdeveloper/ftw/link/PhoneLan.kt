package com.vkpdeveloper.ftw.link

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address

/**
 * Which network the phone is on, for a computer whose session runs over
 * Tailscale: it can then tell a phone on its own Wi-Fi (and dial it there,
 * which is faster) from one on another network or on mobile data.
 *
 * [wifiAddresses] go in `hello` as `lan`, always (empty when the phone has no
 * Wi-Fi), so the computer can tell this from an older phone that does not
 * say, and in a `lan` message the moment they change ([watch]), so a computer
 * on the same Wi-Fi moves there at once. The computer only dials those that
 * are on one of its own subnets, and the handshake checks the phone's key, so
 * a stale or look-alike address just fails. [network] goes in `screen.stats`
 * for the delay panel.
 */
internal object PhoneLan {
    /** The `hello` field with [wifiAddresses]. */
    const val HELLO_FIELD = "lan"
    /** The message that says [wifiAddresses] anew, in [HELLO_FIELD]. */
    const val MESSAGE = "lan"
    const val MAX = 4

    const val WIFI = "wifi"
    const val MOBILE = "mobile"
    const val OTHER = "other"

    /** The private IPv4 addresses of the phone's Wi-Fi, not of its VPN (Tailscale) or mobile data, nor of [except], a network going away. */
    @Suppress("DEPRECATION")
    fun wifiAddresses(context: Context, except: Network? = null): List<String> {
        val cm = runCatching { context.applicationContext.getSystemService(ConnectivityManager::class.java) }.getOrNull() ?: return emptyList()
        val networks = runCatching { cm.allNetworks.toList() }.getOrDefault(emptyList()).filter { it != except }
        val addresses = networks.flatMap { network ->
            val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull() ?: return@flatMap emptyList<String>()
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@flatMap emptyList<String>()
            val link = runCatching { cm.getLinkProperties(network) }.getOrNull() ?: return@flatMap emptyList<String>()
            link.linkAddresses.mapNotNull { (it.address as? Inet4Address)?.hostAddress }
        }
        return pick(addresses)
    }

    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    private var lastSaid: List<String>? = null

    /** While a computer is connected: every one hears `lan` the moment the Wi-Fi addresses change. */
    @Synchronized
    fun watch(context: Context) {
        if (wifiCallback != null) return
        val app = context.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        lastSaid = wifiAddresses(app)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = changed(app, this)
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = changed(app, this)
            override fun onLost(network: Network) = changed(app, this, network)
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching { cm.registerNetworkCallback(request, callback) }.onSuccess { wifiCallback = callback }
    }

    @Synchronized
    fun stopWatching(context: Context) {
        val callback = wifiCallback ?: return
        wifiCallback = null
        runCatching { context.applicationContext.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) }
    }

    @Synchronized
    private fun changed(app: Context, callback: ConnectivityManager.NetworkCallback, lost: Network? = null) {
        if (wifiCallback !== callback) return
        val now = wifiAddresses(app, lost)
        if (now == lastSaid) return
        lastSaid = now
        Link.broadcast(JSONObject().put("t", MESSAGE).put(HELLO_FIELD, JSONArray(now)))
    }

    /**
     * The network the phone is on, and its Wi-Fi signal in dBm when known.
     * Asked every 2 s while the delay panel is open.
     */
    @Suppress("DEPRECATION")
    fun network(context: Context): Pair<String, Int?> {
        val cm = runCatching { context.applicationContext.getSystemService(ConnectivityManager::class.java) }.getOrNull() ?: return OTHER to null
        val all = runCatching { cm.allNetworks.toList() }.getOrDefault(emptyList())
            .mapNotNull { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
            .filterNot { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
        val wifi = all.firstOrNull { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
        val mobile = all.any { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
        var rssi: Int? = null
        if (wifi != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            rssi = wifi.signalStrength.takeIf { it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED && it in -127..0 }
        }
        return networkOf(wifi != null, mobile) to rssi
    }

    /** Wi-Fi wins: Tailscale and the link go over it while it is there. */
    fun networkOf(wifi: Boolean, mobile: Boolean): String = when {
        wifi -> WIFI
        mobile -> MOBILE
        else -> OTHER
    }

    /** [addresses] kept to private IPv4 (10/8, 172.16/12, 192.168/16), each once, at most [MAX]. */
    fun pick(addresses: List<String>): List<String> = addresses.filter { isPrivateV4(it) }.distinct().take(MAX)

    fun isPrivateV4(address: String): Boolean {
        val parts = address.split('.')
        if (parts.size != 4) return false
        val bytes = parts.map { it.toIntOrNull() ?: return false }
        if (bytes.any { it !in 0..255 }) return false
        val (a, b) = bytes
        return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
    }
}
