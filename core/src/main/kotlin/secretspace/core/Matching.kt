package secretspace.core

import java.net.URI
import java.util.Locale

/**
 * Which entries belong to the web site or app a login form is on, for
 * autofill. An entry's address decides for a site: the same host, or
 * one a subdomain of the other (www.bank.example and bank.example). An IP
 * address matches only itself, never as a "subdomain" of another one. For
 * an app (no web site known) its package's own words are compared with the
 * entry's name. These are suggestions; the user picks the entry.
 *
 * Only a web address counts (the PC's site_match.py): an entry whose
 * address is ssh://, sftp://, rdp:// or any other scheme but http(s) is
 * never offered, on any site or app, not even one on the same host or IP
 * address.
 */
object Matching {
    private val COMMON = setOf("com", "org", "net", "android", "app", "apps", "mobile", "client", "www", "io", "co",
        "de", "uk", "us", "eu", "google", "gms", "main", "release", "prod", "lite")
    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")

    /** The host of an entry's web address, lower case, without "www."; null when there is none. */
    fun hostOf(url: String?): String? {
        val text = url?.trim().orEmpty()
        if (text.isEmpty()) return null
        val withScheme = if (SCHEME.containsMatchIn(text)) text else "https://$text"
        val host = try {
            URI(withScheme).host
        } catch (e: Exception) {
            null
        } ?: return null
        return host.lowercase(Locale.ROOT).trimEnd('.').removePrefix("www.").takeIf { it.isNotEmpty() }
    }

    /**
     * Does an entry's address name a web page: http://, https:// or no
     * scheme at all? An ssh://, sftp:// or rdp:// address does not.
     */
    fun isWebAddress(url: String?): Boolean {
        val found = SCHEME.find(url?.trim().orEmpty()) ?: return true
        return found.value.dropLast(3).lowercase(Locale.ROOT) in Weblink.SCHEMES
    }

    fun sameSite(entryHost: String, domain: String): Boolean {
        val d = domain.lowercase(Locale.ROOT).trimEnd('.').removePrefix("www.")
        if (Ip.isIp(entryHost) || Ip.isIp(d)) return entryHost.trim('[', ']') == d.trim('[', ']')
        return entryHost == d || d.endsWith(".$entryHost") || entryHost.endsWith(".$d")
    }

    private fun appWords(packageName: String) =
        packageName.lowercase(Locale.ROOT).split('.', '_', '-').filter { it.length >= 3 && it !in COMMON }

    fun matches(entry: Obj, webDomain: String?, packageName: String): Boolean {
        if (!isWebAddress(Py.text(entry, "url"))) return false
        if (!webDomain.isNullOrEmpty()) {
            val host = hostOf(Py.text(entry, "url")) ?: return false
            return sameSite(host, webDomain)
        }
        val name = (Py.text(entry, "site") + " " + Py.text(entry, "url")).lowercase(Locale.ROOT)
        return appWords(packageName).any { name.contains(it) }
    }
}
