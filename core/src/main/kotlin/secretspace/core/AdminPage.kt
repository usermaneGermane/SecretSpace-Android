package secretspace.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The server's admin web page (DESIGN-ADMIN-WEB.md, 5.1; the PC's
 * account_sync.admin_page_url, the iPhone's AdminPage): served by the server
 * itself on its own HTTPS port, 443 unless its admin changed it. The app only
 * links to it (Settings -> Sync server); it never calls the server's admin API.
 *
 * What the app shows comes from the server's `GET /health` (asked without a
 * login): the link only when its features list "admin-web"; its port from
 * "admin_port" (SecretSpace Server 5.1.6), 443 when the field is missing, and
 * 0 meaning the page is turned off.
 */
sealed class AdminPage {
    /** No link: the server has no admin page (no "admin-web"), or its address names no host. */
    data object Hidden : AdminPage()
    /** The server says its admin page is off (`admin_port` 0). */
    data object Off : AdminPage()
    /** The page's address: always https, on the sync address's host. */
    data class Link(val url: String) : AdminPage()

    companion object {
        const val FEATURE = "admin-web"
        const val DEFAULT_PORT = 443
        const val PATH = "/admin"
        const val OFF_TEXT = "The server's admin page is off"

        /**
         * The admin page for a sync address: `https://<host>[:port]/admin`, the
         * port left out when it is 443 (as browsers do). Null when the address
         * names no host or the port is not 1 - 65535. The sync address's own
         * scheme, port, login, path and query are not carried over.
         */
        fun url(serverUrl: String?, port: Int = DEFAULT_PORT): String? {
            if (port !in 1..65535) return null
            val host = host(serverUrl) ?: return null
            val at = if (':' in host) "[$host]" else host        // an IPv6 address
            return "https://" + (if (port == DEFAULT_PORT) at else "$at:$port") + PATH
        }

        /**
         * The host of a sync address, lower-cased, without brackets; null when
         * there is none or it has characters no host name or address has.
         */
        fun host(address: String?): String? {
            val text = (address ?: "").trim()
            val sep = text.indexOf("://")
            if (sep < 0) return null
            var rest = text.substring(sep + 3)
            val end = rest.indexOfFirst { it in "/?#" }
            if (end >= 0) rest = rest.substring(0, end)
            val login = rest.lastIndexOf('@')
            if (login >= 0) rest = rest.substring(login + 1)              // no login
            val host: String
            if (rest.startsWith("[")) {
                val close = rest.indexOf(']')
                if (close < 0) return null
                host = rest.substring(1, close)
                if (':' !in host || !host.all { it.isAsciiHex() || it == ':' || it == '.' }) return null
            } else {
                host = rest.substringBefore(':')
                if (!host.all { it.isAsciiLetterOrDigit() || it == '-' || it == '.' }) return null
            }
            return host.ifEmpty { null }?.lowercase()
        }

        /**
         * The admin page port the server's /health names: 443 when it names
         * none; null when "admin_port" is there but not a port number (nor 0).
         */
        fun port(health: JsonObject): Int? {
            val value = health["admin_port"] ?: return DEFAULT_PORT
            if (value is JsonNull || value !is JsonPrimitive || value.isString) return null
            val n = value.content.toIntOrNull() ?: return null      // "true", 443.5, ... are no port
            return n.takeIf { it in 0..65535 }
        }

        /** Whether the server's /health lists the admin page among its features. */
        fun offered(health: JsonObject): Boolean =
            (health["features"] as? JsonArray)?.any { it is JsonPrimitive && it.isString && it.content == FEATURE } == true

        /** What Settings shows for a server: from its sync address and its /health reply. */
        fun from(serverUrl: String?, health: JsonObject): AdminPage {
            if (!offered(health)) return Hidden
            val port = port(health) ?: return Hidden
            if (port == 0) return Off
            return url(serverUrl, port)?.let { Link(it) } ?: Hidden
        }

        /**
         * The link as it may be opened: only an https address with a host.
         * Anything else (http, another scheme, a broken address) is refused: null.
         */
        fun openable(link: String?): String? {
            if (link == null || !link.lowercase().startsWith("https://") || host(link) == null) return null
            if (link.any { it.code <= 0x20 || it.code == 0x7F }) return null
            return link
        }

        private fun Char.isAsciiHex() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
        private fun Char.isAsciiLetterOrDigit() = this in '0'..'9' || this in 'a'..'z' || this in 'A'..'Z'
    }
}
