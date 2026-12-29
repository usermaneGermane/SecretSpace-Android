package secretspace.core

import java.text.Normalizer
import java.util.Locale

/**
 * Which entries belong to the web site or app a login form is on, for
 * autofill. An entry's address decides for a site ([sameSite]): the same
 * host, or a page on a subdomain of the saved host. Never the other way
 * round: an entry saved for login.bank.example is not offered on
 * bank.example. For an app (no web site known) its package's own words are
 * compared with the entry's name. These are suggestions; the user picks the
 * entry.
 *
 * Only a web address counts (the PC's site_match.py): an entry whose
 * address is ssh://, sftp://, rdp:// or any other scheme but http(s) is
 * never offered, on any site or app, not even one on the same host or IP
 * address.
 *
 * The page's scheme counts as on the PC ([schemeAllows]): on an http:// page
 * only an entry whose own address is http:// is offered. Android does not
 * always say the scheme; [pageScheme] then says null, never "https".
 */
object Matching {
    private val COMMON = setOf("com", "org", "net", "android", "app", "apps", "mobile", "client", "www", "io", "co",
        "de", "uk", "us", "eu", "google", "gms", "main", "release", "prod", "lite")
    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")
    private const val MAX_HOST = 253
    private const val MAX_LABEL = 63

    /**
     * The host of a web address or of the page Android names, as a browser
     * writes it: lower case, other alphabets in punycode, without port and
     * without the dot at the end; an IPv6 address in full. Null when there is
     * none, or none that a browser could open.
     */
    fun siteOf(address: String?): String? {
        val text = address?.trim().orEmpty()
        if (text.isEmpty() || '\\' in text) return null
        Ip.canonical(text.removeSurrounding("[", "]"))?.let { return it }
        return Weblink.hostname(if (SCHEME.containsMatchIn(text)) text else "https://$text")?.let { canonical(it) }
    }

    private fun canonical(host: String): String? {
        Ip.canonical(host)?.let { return it }
        var name = host
        if (name.any { it.code > 127 }) {
            fun nfkc(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC)
            // One character at a time: what a letter becomes must not depend on its neighbours.
            name = nfkc(nfkc(name).codePoints().toArray()
                .joinToString("") { String(Character.toChars(it)).lowercase(Locale.ROOT) }).replace('\u3002', '.')
        } else name = name.lowercase(Locale.ROOT)
        name = name.removeSuffix(".")
        val labels = name.split('.').map { label ->
            if (label.any { it.code < 128 && it !in 'a'..'z' && it !in '0'..'9' && it != '-' && it != '_' }) return null
            val ascii = if (label.all { it.code < 128 }) label else "xn--" + Punycode.encode(label)
            if (ascii.isEmpty() || ascii.length > MAX_LABEL) return null
            ascii
        }
        val whole = labels.joinToString(".")
        return if (whole.length > MAX_HOST) null else Ip.canonical(whole) ?: whole
    }

    /**
     * Does an entry's address name a web page: http://, https:// or no
     * scheme at all? An ssh://, sftp:// or rdp:// address does not.
     */
    fun isWebAddress(url: String?): Boolean {
        val found = SCHEME.find(url?.trim().orEmpty()) ?: return true
        return found.value.dropLast(3).lowercase(Locale.ROOT) in Weblink.SCHEMES
    }

    /**
     * The one rule for sites: is an entry saved for ``address`` offered on
     * ``page``? Yes when the hosts are equal, or when the page's host is a
     * subdomain of the saved one. "www." in front of the saved host does not
     * count (www.bank.example is saved for all of bank.example), unless what
     * is left is a public suffix: www.github.io is somebody's own site.
     *
     * A saved host that is a public suffix itself (github.io, co.uk: anyone
     * can have a site under it) matches only that exact host, and so does an
     * IP address or a single-label name (localhost, router). Nor is an entry
     * for amazonaws.com offered on bucket.s3.amazonaws.com: s3.amazonaws.com is
     * a public suffix, so that page is somebody else's.
     */
    fun sameSite(address: String?, page: String?): Boolean {
        val saved = siteOf(address) ?: return false
        val here = siteOf(page) ?: return false
        if (saved == here) return true
        if (Ip.isIp(saved) || Ip.isIp(here)) return false
        val short = saved.removePrefix("www.")
        if (here != short && !here.endsWith(".$short")) return false      // (the list is asked only for a likely match)
        val site = if (PublicSuffixes.isSuffix(short)) saved else short
        return here == site ||
            here.endsWith(".$site") && PublicSuffixes.labelsOf(here) < PublicSuffixes.count(site)
    }

    /**
     * The scheme an entry's web address asks for: https unless it says
     * http:// (a bare bank.example is https).
     */
    fun schemeOf(url: String?): String =
        if (url?.trim().orEmpty().startsWith("http://", ignoreCase = true)) "http" else "https"

    /**
     * May an entry saved for ``address`` be filled on a page of this scheme?
     * On https any web entry; on http only one saved for http:// (also for
     * localhost, a router or an IP address: the PC makes no exception); on
     * any other scheme none. ``scheme`` null: Android did not say. The host
     * alone then decides, as nothing would be offered on Android 8 otherwise,
     * and the screen says that it is not known.
     */
    fun schemeAllows(address: String?, scheme: String?): Boolean = when (scheme?.lowercase(Locale.ROOT)) {
        null, "https" -> true
        "http" -> schemeOf(address) == "http"
        else -> false
    }

    /**
     * May the user pick this entry for a page of this scheme, found by search
     * (5.4.0)? Not a login saved for https on a page that is not encrypted
     * ([schemeAllows]). An entry without an address says nothing about a
     * scheme: that stays the user's choice, as does one with ssh:// and the like.
     */
    fun mayPick(entry: Obj, webScheme: String?): Boolean {
        val url = Py.text(entry, "url")
        return url.isBlank() || !isWebAddress(url) || schemeAllows(url, webScheme)
    }

    /**
     * One scheme for a login form, from what Android says about the page and
     * about each login field (a field can be in a frame of its own): http or
     * any other scheme if one of them says so, null if one is not known, and
     * https only when all of them are.
     */
    fun pageScheme(schemes: List<String?>): String? {
        val all = schemes.map { it?.lowercase(Locale.ROOT)?.ifEmpty { null } }
        return all.firstOrNull { it != null && it != "https" } ?: if (null in all) null else all.firstOrNull()
    }

    private fun appWords(packageName: String) =
        packageName.lowercase(Locale.ROOT).split('.', '_', '-').filter { it.length >= 3 && it !in COMMON }

    /** ``webDomain`` and ``webScheme``: the page the form is on, if it is on one; else the app decides. */
    fun matches(entry: Obj, webDomain: String?, webScheme: String?, packageName: String): Boolean {
        val url = Py.text(entry, "url")
        if (!isWebAddress(url)) return false
        if (!webDomain.isNullOrEmpty()) return schemeAllows(url, webScheme) && sameSite(url, webDomain)
        val name = (Py.text(entry, "site") + " " + Py.text(entry, "url")).lowercase(Locale.ROOT)
        return appWords(packageName).any { name.contains(it) }
    }
}

/** RFC 3492, the encoding half: a label in any alphabet as a browser sends it (after "xn--"). */
internal object Punycode {
    private const val BASE = 36
    private const val T_MIN = 1
    private const val T_MAX = 26

    private fun digit(d: Int): Char = if (d < 26) 'a' + d else '0' + (d - 26)

    private fun adapt(delta: Int, points: Int, first: Boolean): Int {
        var d = if (first) delta / 700 else delta / 2
        d += d / points
        var k = 0
        while (d > (BASE - T_MIN) * T_MAX / 2) {
            d /= BASE - T_MIN
            k += BASE
        }
        return k + (BASE - T_MIN + 1) * d / (d + 38)
    }

    /** "" for a label too long to be one (the numbers stay small). */
    fun encode(label: String): String {
        val points = label.codePoints().toArray()
        if (points.size > 63) return "-".repeat(64)
        val out = StringBuilder()
        points.filter { it < 128 }.forEach { out.append(it.toChar()) }
        val basic = out.length
        if (basic > 0) out.append('-')
        var n = 128
        var delta = 0
        var bias = 72
        var handled = basic
        while (handled < points.size) {
            val next = points.filter { it >= n }.min()
            delta += (next - n) * (handled + 1)
            n = next
            for (c in points) {
                if (c < n) delta++
                if (c != n) continue
                var q = delta
                var k = BASE
                while (true) {
                    val t = if (k <= bias) T_MIN else if (k >= bias + T_MAX) T_MAX else k - bias
                    if (q < t) break
                    out.append(digit(t + (q - t) % (BASE - t)))
                    q = (q - t) / (BASE - t)
                    k += BASE
                }
                out.append(digit(q))
                bias = adapt(delta, handled + 1, handled == basic)
                delta = 0
                handled++
            }
            delta++
            n++
        }
        return out.toString()
    }
}
