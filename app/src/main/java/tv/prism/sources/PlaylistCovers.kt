package tv.prism.sources

import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/** Imported URLs survive restarts and backup restores. Validate both the URL and the actual DNS answers. */
internal object PlaylistCovers {
    fun validUrl(value: String?): String {
        val text = value?.trim() ?: return ""
        if (text.length !in 1..2048 || text.any { it.isISOControl() || it == '\\' }) return ""
        val url = text.toHttpUrlOrNull() ?: return ""
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.queryParameterNames.any(::isCredentialKey)) return ""
        // OkHttp can connect to IP literals without consulting Dns. Only accept domain names.
        val host = url.host.trimEnd('.')
        if ('.' !in host || ':' in host || host.substringAfterLast('.').none { it.isLetter() } ||
            host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".lan")
        ) return ""
        return url.newBuilder().fragment(null).build().toString().takeIf { it.length <= 2048 }.orEmpty()
    }

    private fun publicAddress(ip: InetAddress): Boolean {
        if (ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress ||
            ip.isSiteLocalAddress || ip.isMulticastAddress
        ) return false
        val bytes = ip.address
        val first = bytes[0].toInt() and 255
        val second = bytes[1].toInt() and 255
        // IPv6 global unicast only. Exclude IPv4 carrier-grade NAT and reserved space.
        if (bytes.size == 16) return first in 0x20..0x3f && !(first == 0x20 && second == 0x02)
        return first in 1..223 && !(first == 100 && second in 64..127) &&
            !(first == 198 && second in 18..19)
    }

    fun client(): OkHttpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                Dns.SYSTEM.lookup(hostname).filter(::publicAddress)
                    .ifEmpty { throw UnknownHostException("无可用的公网封面地址") }
        })
        .build()
}
