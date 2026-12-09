package tv.prism.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import java.util.Locale
import tv.prism.sources.Plugin

private val EXCLUDED_LAN_IFACE_PREFIXES = listOf(
    "tun", "tap", "ppp", "rmnet", "ccmni", "wwan", "clat", "v4-",
    "dummy", "p2p", "lo", "sit", "ip6tnl", "ip_vti", "xfrm", "r_submix",
)

private fun lanInterfacePriority(name: String): Int = when {
    name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan") ||
        name.startsWith("softap") || name.startsWith("wifi") || name.startsWith("wl") ||
        name.startsWith("mlan") -> 0
    name.startsWith("eth") || name.startsWith("en") || name.startsWith("usb") ||
        name.startsWith("rndis") -> 1
    else -> 2
}

private fun privateIpv4Priority(hostAddress: String): Int = when {
    hostAddress.startsWith("192.168.") -> 0
    hostAddress.startsWith("172.") -> 1
    else -> 2
}

internal fun resolveLanIpv4Address(context: Context? = null): String? {
    if (context != null) {
        val fromActive = runCatching {
            val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
                ?: return@runCatching null
            val active = cm.activeNetwork ?: return@runCatching null
            val caps = cm.getNetworkCapabilities(active) ?: return@runCatching null
            val lanTransport = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            val blockedTransport = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            if (!lanTransport || blockedTransport) return@runCatching null
            cm.getLinkProperties(active)?.linkAddresses
                ?.mapNotNull { it.address as? Inet4Address }
                ?.filter { it.isSiteLocalAddress && !it.isLoopbackAddress }
                ?.mapNotNull { it.hostAddress }
                ?.minByOrNull(::privateIpv4Priority)
        }.getOrNull()
        if (!fromActive.isNullOrBlank()) return fromActive
    }
    val interfaces = runCatching {
        NetworkInterface.getNetworkInterfaces()?.let { Collections.list(it) }.orEmpty()
    }.getOrDefault(emptyList())
    return interfaces.asSequence()
        .filter { iface ->
            val name = iface.name?.lowercase(Locale.ROOT).orEmpty()
            runCatching { iface.isUp && !iface.isLoopback && !iface.isPointToPoint }.getOrDefault(false) &&
                EXCLUDED_LAN_IFACE_PREFIXES.none { prefix -> name.startsWith(prefix) }
        }
        .flatMap { iface ->
            val ifaceRank = lanInterfacePriority(iface.name?.lowercase(Locale.ROOT).orEmpty())
            Collections.list(iface.inetAddresses).asSequence()
                .filterIsInstance<Inet4Address>()
                .filter { it.isSiteLocalAddress && !it.isLoopbackAddress }
                .mapNotNull { addr ->
                    val host = addr.hostAddress ?: return@mapNotNull null
                    Triple(ifaceRank, privateIpv4Priority(host), host)
                }
        }
        .minWithOrNull(compareBy<Triple<Int, Int, String>>({ it.first }, { it.second }))
        ?.third
}

internal fun isCellularOnlyNetwork(context: Context): Boolean = runCatching {
    val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        ?: return@runCatching false
    val active = cm.activeNetwork ?: return@runCatching false
    val caps = cm.getNetworkCapabilities(active) ?: return@runCatching false
    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
}.getOrDefault(false)

/** HTTP status + JSON body returned by direct remote API endpoints such as MusicFree backup import. */
data class PhoneHttpResponse(val status: Int, val body: String)

internal fun Plugin.phoneCanRemove(subscriptions: List<String>): Boolean =
    origin.isBlank() && url !in subscriptions

internal data class ContentTask(val revision: Long, val message: String, val running: Boolean = true, val failed: Boolean = false)
