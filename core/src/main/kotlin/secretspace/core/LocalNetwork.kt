package secretspace.core

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI

/**
 * Is a server on the user's own network? From Android 17 an app must be
 * allowed to reach devices there (ACCESS_LOCAL_NETWORK); a server on the
 * internet, or on the device itself, needs no permission. Decided from the
 * addresses the name resolves to, so call it off the main thread.
 */
object LocalNetwork {
    enum class Place {
        /** A private address, or a name only a local network knows (.local). */
        LOCAL,
        /** On the internet, or this device itself: no permission needed. */
        ELSEWHERE,
        /** The name does not resolve now: no network, or a mistyped name. */
        UNKNOWN,
    }

    /** The host in a server address, without brackets; null when there is none. */
    fun hostOf(url: String): String? {
        val text = url.trim()
        val host = try { URI(text).host } catch (e: Exception) { null }
            // URI knows no host with "_" in it, which a home network's names may have
            ?: Regex("""^[A-Za-z][A-Za-z0-9+.-]*://(?:[^/?#@]*@)?([^/?#@:\[\]]+)(?::\d*)?(?:[/?#].*)?$""")
                .find(text)?.groupValues?.get(1)
        return host?.removePrefix("[")?.removeSuffix("]")?.trimEnd('.')?.ifEmpty { null }
    }

    /**
     * Private (RFC 1918), link-local, CGNAT 100.64.0.0/10 (also what some
     * VPNs use), IPv6 unique local fc00::/7 and the old site-local fec0::/10.
     */
    fun isLocal(address: InetAddress): Boolean {
        if (address.isLoopbackAddress) return false
        if (address.isLinkLocalAddress || address.isSiteLocalAddress) return true
        val b = address.address
        return if (address is Inet4Address) (b[0].toInt() and 0xff) == 100 && (b[1].toInt() and 0xc0) == 64
        else (b[0].toInt() and 0xfe) == 0xfc
    }

    /** Where ``url``'s server is. One local address among several counts as local. */
    fun placeOf(url: String, resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }): Place {
        val host = hostOf(url) ?: return Place.ELSEWHERE          // no server address at all: the call itself says so
        if (host.lowercase().endsWith(".local")) return Place.LOCAL    // resolving it needs the permission too
        val found = try { resolve(host) } catch (e: Exception) { emptyList() }
        return when {
            found.isEmpty() -> Place.UNKNOWN
            found.any(::isLocal) -> Place.LOCAL
            else -> Place.ELSEWHERE
        }
    }
}
