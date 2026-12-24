package secretspace.core

import kotlinx.serialization.json.Json

/**
 * An entry's address (the PC's weblink.py). The field takes web addresses
 * (http, https) and, since 5.1.5, the addresses of an SSH, SFTP or
 * remote-desktop login (ssh, sftp, rdp). Only http and https are ever
 * opened; an ssh://, sftp:// or rdp:// address is shown and copied, never
 * handed to a browser or another app, and autofill never offers its entry
 * (Matching). The address comes from the vault, and a shared vault can be
 * written by other people.
 */
object Weblink {
    const val MAX_CHARS = 2048
    private val SCHEME = Regex("[A-Za-z][A-Za-z0-9+.-]*")

    /** The schemes a link may use: the only ones ever opened. */
    val SCHEMES = listOf("http", "https")

    /** Schemes the field also takes, for copying only: never opened, never offered by autofill. */
    val COPY_ONLY_SCHEMES = listOf("ssh", "sftp", "rdp")

    /** Every scheme the field takes. */
    val ALLOWED_SCHEMES = SCHEMES + COPY_ONLY_SCHEMES

    /** What the form says about any other scheme. */
    const val SCHEME_PROBLEM = "only http://, https://, ssh://, sftp:// and rdp:// addresses can be saved."

    /**
     * (address to store, problem for the form or ""): weblink.clean. A bare
     * github.com/login gets https:// in front; an ssh://, sftp:// or rdp://
     * address is kept as typed, its scheme in lower case.
     */
    fun clean(text: String?): Pair<String, String> {
        var value = (text ?: "").trim()
        if (value.isEmpty()) return "" to ""
        if (value.length > MAX_CHARS) return value to "the address is too long."
        if (value.any { Character.isWhitespace(it) || Character.isSpaceChar(it) }) return value to "an address has no spaces."
        if ("://" !in value) {
            val scheme = if (":" in value) value.substringBefore(":").lowercase() else ""
            // "localhost:8080" and "10.0.0.1:443" are a host and a port, not a scheme.
            if (scheme.isNotEmpty() && !value.substringAfter(":").take(1).let { it.isNotEmpty() && it[0].isDigit() }) {
                return value to SCHEME_PROBLEM
            }
            value = "https://$value"
        }
        // urlsplit: the scheme, and the host and port of what follows "//".
        val scheme = value.substringBefore(":").takeIf { ":" in value && SCHEME.matches(it) }?.lowercase() ?: ""
        val host = try {
            if (scheme.isEmpty()) null else hostAndPort(value.substring(scheme.length + 1))
        } catch (e: IllegalArgumentException) {
            // A port that is not a number ("ssh:10.0.0.5" read as host "ssh"), or out of range.
            return value to "the address cannot be read."
        }
        if (scheme !in ALLOWED_SCHEMES) return value to SCHEME_PROBLEM
        if (host.isNullOrEmpty()) return value to "the address has no site or host name in it."
        if (scheme in COPY_ONLY_SCHEMES) value = scheme + value.substring(scheme.length)
        return value to ""
    }

    /** The scheme of a stored address, lower case ("" when it has none). */
    fun scheme(address: String?): String {
        val value = (address ?: "").trim()
        if ("://" !in value) return ""
        return value.substringBefore("://").lowercase()
    }

    /** Is this an ssh://, sftp:// or rdp:// address: shown and copied, never opened? */
    fun copyOnly(address: String?): Boolean = scheme(address) in COPY_ONLY_SCHEMES

    /** The address if it is safe to hand to a browser, else null: only ever an http or https address. */
    fun openable(address: String?): String? {
        val (value, problem) = clean(address)
        if (value.isEmpty() || problem.isNotEmpty()) return null
        if (value.substringBefore(":").lowercase() !in SCHEMES) return null
        return value
    }

    /** The address as the field would store it, or "" when the field would refuse it (for imports). */
    fun storable(address: String?): String = clean(address).let { (value, problem) -> if (problem.isEmpty()) value else "" }

    /** urlsplit(url).hostname as it is typed, or null when there is none or the address cannot be read. */
    internal fun hostname(url: String): String? = try {
        hostAndPort(url.substringAfter(":", ""))
    } catch (e: IllegalArgumentException) {
        null
    }

    /**
     * urlsplit(...).hostname (the case kept) of what follows the scheme's colon, reading
     * .port as well: IllegalArgumentException where Python raises
     * ValueError (a bad port, or brackets that are not an IPv6 address).
     * null when there is no "//" (no host).
     */
    private fun hostAndPort(rest: String): String? {
        if (!rest.startsWith("//")) return null
        val netloc = rest.substring(2).takeWhile { it != '/' && it != '?' && it != '#' }
        if (('[' in netloc) != (']' in netloc)) throw IllegalArgumentException("Invalid IPv6 URL")
        val hostinfo = netloc.substringAfterLast('@')
        val name: String
        val port: String
        if ('[' in hostinfo) {
            if (!hostinfo.startsWith("[")) throw IllegalArgumentException("Invalid IPv6 URL")
            name = hostinfo.substring(1).substringBefore("]")
            val after = hostinfo.substringAfter("]", "")
            if (after.isNotEmpty() && !after.startsWith(":")) throw IllegalArgumentException("Invalid IPv6 URL")
            if (!Ip.isV6(name.substringBefore('%'))) throw IllegalArgumentException("Invalid IPv6 URL")
            port = after.removePrefix(":")
        } else {
            name = hostinfo.substringBefore(":")
            port = hostinfo.substringAfter(":", "")
        }
        if (port.isNotEmpty()) {
            if (!port.all { it in '0'..'9' }) throw IllegalArgumentException("Port could not be cast to integer value")
            if (port.trimStart('0').length > 5 || (port.toIntOrNull() ?: Int.MAX_VALUE) > 65535) {
                throw IllegalArgumentException("Port out of range 0-65535")
            }
        }
        return name.ifEmpty { null }
    }
}

/** IP addresses as Python's ipaddress.ip_address reads them, without asking DNS. */
object Ip {
    /** A dotted IPv4 address: four numbers 0-255, no leading zeros. */
    fun isV4(text: String): Boolean {
        val parts = text.split('.')
        return parts.size == 4 && parts.all { p ->
            p.isNotEmpty() && p.length <= 3 && p.all { it in '0'..'9' } && (p.length == 1 || p[0] != '0') && p.toInt() <= 255
        }
    }

    /** An IPv6 address: up to eight hex groups, one "::" at most, an IPv4 address as the last two allowed. */
    fun isV6(text: String): Boolean {
        if (text.isEmpty() || text.count { it == ':' } < 2) return false
        val halves = text.split("::")
        if (halves.size > 2) return false
        fun groups(part: String): List<String> = if (part.isEmpty()) emptyList() else part.split(':')
        val head = groups(halves[0])
        val tail = if (halves.size == 2) groups(halves[1]) else emptyList()
        val all = head + tail
        var count = 0
        all.forEachIndexed { i, g ->
            if (i == all.lastIndex && '.' in g) {
                if (!isV4(g)) return false
                count += 2
            } else {
                if (g.isEmpty() || g.length > 4 || !g.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) return false
                count += 1
            }
        }
        return if (halves.size == 2) count < 8 else count == 8
    }

    /** An IP address in its one spelling, to compare two of them (IPv6: all eight groups); null for anything else. */
    fun canonical(text: String): String? {
        if (isV4(text)) return text
        if (!isV6(text)) return null
        fun groups(part: String): List<Int> = if (part.isEmpty()) emptyList() else part.split(':').flatMap { g ->
            if ('.' !in g) listOf(g.toInt(16))
            else g.split('.').map { it.toInt() }.let { (a, b, c, d) -> listOf(a * 256 + b, c * 256 + d) }
        }
        val head = groups(text.substringBefore("::"))
        val tail = if ("::" in text) groups(text.substringAfter("::")) else emptyList()
        return (head + List(8 - head.size - tail.size) { 0 } + tail).joinToString(":") { it.toString(16) }
    }

    /** ipaddress.ip_address(host.strip("[]")) succeeds. */
    fun isIp(host: String): Boolean {
        val h = host.trim('[', ']')
        return isV4(h) || isV6(h)
    }
}

/**
 * Logins from another password manager or a browser (the PC's importers.py):
 * Chrome, Bitwarden, LastPass, KeePass and other CSV or JSON exports. What a
 * file holds that SecretSpace cannot store is named, not dropped quietly.
 */
object Importers {
    class Row(val site: String, val username: String, val password: String, val notes: String = "",
              val totp: String = "", val url: String = "") {
        val any get() = listOf(site, username, password, notes, totp, url).any { it.isNotEmpty() }
    }

    class Result(val rows: List<Row>, val dropped: List<String>)

    private val NAME_KEYS = listOf("name", "title", "site", "web/app", "webapp", "account", "grouping")
    private val URL_KEYS = listOf("url", "login_uri", "uri", "website", "hostname")
    private val SITE_KEYS = NAME_KEYS + URL_KEYS
    private val USER_KEYS = listOf("username", "user", "login_username", "login", "email", "e-mail", "user/email",
        "useremail", "user name")
    private val PASS_KEYS = listOf("password", "login_password", "pass", "pwd", "passwd", "passphrase")
    private val NOTE_KEYS = listOf("notes", "note", "comments", "comment", "extra", "description")
    private val TOTP_KEYS = listOf("totp", "login_totp", "otp", "otpauth", "authenticator", "two_factor", "2fa")
    private val LOSSY_KEYS = listOf("custom" to "custom fields", "fields" to "custom fields", "card" to "card details",
        "identity" to "identity details", "attachment" to "attachments", "history" to "password history")
    private val KNOWN = (SITE_KEYS + USER_KEYS + PASS_KEYS + NOTE_KEYS + TOTP_KEYS).toSet()

    /** Python's str() of a JSON value, as the PC applies it to a cell. */
    private fun cell(v: Any?): String = if (v is String) v else Py.str(v)

    private fun pick(row: Map<String, Any?>, keys: List<String>, exclude: List<String> = emptyList()): String {
        for (k in keys) if (k in row && cell(row[k]).trim().isNotEmpty()) return cell(row[k]).trim()
        for ((header, value) in row) {
            if (exclude.any { it in header }) continue
            if (keys.any { it in header } && cell(value).trim().isNotEmpty()) return cell(value).trim()
        }
        return ""
    }

    private val TLD = Regex("\\.[a-z]{2,}")

    /** A URL-looking value as a tidy site name; plain names as they are. */
    fun cleanSite(value: String?): String {
        var v = (value ?: "").trim()
        val looksUrl = "://" in v || v.lowercase().startsWith("www.") || (" " !in v && TLD.containsMatchIn(v.lowercase()))
        if (looksUrl) {
            if ("://" in v) v = v.substringAfter("://")
            if (v.lowercase().startsWith("www.")) v = v.substring(4)
            v = v.substringBefore("/")
        }
        return v.ifEmpty { (value ?: "").trim() }
    }

    private fun toRow(row: Map<String, Any?>): Row {
        val url = pick(row, URL_KEYS, listOf("pass", "user", "email"))
        val name = pick(row, NAME_KEYS, listOf("pass", "user", "email", "url", "uri", "host"))
        return Row(cleanSite(name.ifEmpty { url }), pick(row, USER_KEYS, listOf("pass", "url", "uri", "totp", "note")),
            pick(row, PASS_KEYS, listOf("hint", "note", "totp", "reused", "weak")),
            pick(row, NOTE_KEYS, listOf("pass", "user", "totp")), pick(row, TOTP_KEYS, listOf("pass", "user", "note")), url)
    }

    private fun dropped(rows: List<Map<String, Any?>>): List<String> {
        val found = sortedSetOf<String>()
        for (row in rows) for ((header, value) in row) {
            if (value == null || cell(value).trim().isEmpty()) continue
            for ((fragment, label) in LOSSY_KEYS) if (fragment in header) found += label
        }
        return found.toList()
    }

    private fun fromDicts(rows: List<Map<String, Any?>>) = Result(rows.map { toRow(it) }.filter { it.any }, dropped(rows))

    /** What else the rows carry, for the question before importing. */
    fun importedFields(rows: List<Row>): List<String> = listOfNotNull(
        "TOTP / 2FA secrets".takeIf { rows.any { it.totp.isNotEmpty() } },
        "notes".takeIf { rows.any { it.notes.isNotEmpty() } },
    )

    /** A CSV or JSON export; ``name`` decides which (".json"). */
    fun parse(name: String, text: String): Result =
        if (name.lowercase().endsWith(".json")) parseJson(text) else parseCsv(text)

    fun parseCsv(raw: String): Result {
        val text = raw.removePrefix("﻿")
        val rows = Csv.read(text, Csv.sniff(text.take(8192))).filter { r -> r.any { it.trim().isNotEmpty() } }
        if (rows.isEmpty()) return Result(emptyList(), emptyList())
        val headers = rows[0].map { it.trim().lowercase() }
        if (headers.count { it in KNOWN } >= 2) {
            return fromDicts(rows.drop(1).map { r ->
                linkedMapOf<String, Any?>().apply { for (i in 0 until minOf(headers.size, r.size)) put(headers[i], r[i]) }
            })
        }
        // no header: site, username, password
        return Result(rows.map { r ->
            Row(if (r.isNotEmpty()) cleanSite(r[0]) else "", r.getOrNull(1)?.trim() ?: "", r.getOrNull(2)?.trim() ?: "")
        }, emptyList())
    }

    fun parseJson(text: String): Result {
        val data = Py.native(Json.parseToJsonElement(text.removePrefix("﻿")))
        @Suppress("UNCHECKED_CAST")
        val items: List<Any?> = when {
            data is Map<*, *> && "accounts" in data -> (data["accounts"] as? List<Any?>) ?: return Result(emptyList(), emptyList())
            data is List<*> -> data
            data is Map<*, *> -> listOf(data)
            else -> return Result(emptyList(), emptyList())
        }
        return fromDicts(items.filterIsInstance<Map<*, *>>().map { m ->
            linkedMapOf<String, Any?>().apply { for ((k, v) in m) put(cell(k).trim().lowercase(), v) }
        })
    }

    // ------------------------------------------------------------------ export
    /**
     * The vault in plain text as the PC's vault.export_csv writes it: no
     * archived entries, a header row, Python's csv dialect (CRLF lines).
     */
    fun exportCsv(data: Obj): Pair<String, Int> {
        val active = Entries.accountsOf(Entries.validateVault(Py.deepCopyObj(data))).filter { !Entries.isArchived(it) }
        val out = StringBuilder()
        Csv.writeRow(listOf("name", "url", "username", "password", "notes", "totp"), out)
        for (a in active) Csv.writeRow(listOf("site", "url", "username", "password", "notes", "totp")
            .map { Py.textNoOr(a, it) }, out)
        return out.toString() to active.size
    }

    /** vault.export_json: every entry, the archive included, json.dumps(indent=2) as Python writes it. */
    fun exportJson(data: Obj): Pair<String, Int> {
        val accounts = Entries.accountsOf(Entries.validateVault(Py.deepCopyObj(data)))
        return PyJson.indent(linkedMapOf<String, Any?>("accounts" to accounts)) to accounts.size
    }
}

/** Python's csv module, excel dialect, as far as importing and exporting need it. */
object Csv {
    class Dialect(val delimiter: Char)

    /**
     * csv.Sniffer().sniff(sample, delimiters=",;\t"), or the excel dialect
     * when it cannot tell: the delimiter that appears equally often on most
     * lines (counted outside quotes), preferring "," then ";" then tab.
     */
    fun sniff(sample: String): Dialect {
        val lines = sample.split("\n").map { it.trimEnd('\r') }.filter { it.isNotBlank() }
        if (lines.isEmpty()) return Dialect(',')
        var best: Char? = null
        var bestScore = 0.0
        for (d in listOf(',', ';', '\t')) {
            val counts = lines.map { line -> countOutsideQuotes(line, d) }
            val mode = counts.groupingBy { it }.eachCount().maxWithOrNull(compareBy({ it.value }, { it.key })) ?: continue
            if (mode.key == 0) continue
            val score = mode.value.toDouble() / lines.size
            if (score > bestScore) { best = d; bestScore = score }
        }
        return Dialect(best ?: ',')
    }

    private fun countOutsideQuotes(line: String, d: Char): Int {
        var inQuotes = false
        var n = 0
        for (c in line) {
            if (c == '"') inQuotes = !inQuotes
            else if (c == d && !inQuotes) n++
        }
        return n
    }

    /** csv.reader: quoted fields may hold the delimiter, doubled quotes and line breaks. */
    fun read(text: String, dialect: Dialect): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var quotedField = false
        var i = 0
        var started = false
        fun endField() { row.add(field.toString()); field.clear(); quotedField = false }
        fun endRow() { endField(); rows.add(row); row = mutableListOf(); started = false }
        while (i < text.length) {
            val c = text[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') { field.append('"'); i++ } else inQuotes = false
                } else field.append(c)
            } else when {
                c == '"' && field.isEmpty() && !quotedField -> { inQuotes = true; quotedField = true; started = true }
                c == dialect.delimiter -> { endField(); started = true }
                c == '\r' -> { if (i + 1 < text.length && text[i + 1] == '\n') i++; endRow() }
                c == '\n' -> endRow()
                else -> { field.append(c); started = true }
            }
            i++
        }
        if (started || field.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows
    }

    /** csv.writer (QUOTE_MINIMAL, CRLF): quote a field holding the delimiter, a quote or a line break. */
    fun writeRow(cells: List<String>, out: StringBuilder) {
        cells.forEachIndexed { i, cell ->
            if (i > 0) out.append(',')
            if (cell.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
                out.append('"').append(cell.replace("\"", "\"\"")).append('"')
            } else out.append(cell)
        }
        out.append("\r\n")
    }
}

/** json.dumps(value, indent=2) with Python's defaults (ensure_ascii, ", " / ": " separators). */
object PyJson {
    fun indent(value: Any?): String = StringBuilder().also { write(value, 0, it) }.toString()

    private fun write(value: Any?, level: Int, out: StringBuilder) {
        val pad = "  ".repeat(level + 1)
        when (value) {
            is Map<*, *> -> {
                if (value.isEmpty()) { out.append("{}"); return }
                out.append("{\n")
                value.entries.forEachIndexed { i, (k, v) ->
                    if (i > 0) out.append(",\n")
                    out.append(pad); ascii(k as String, out); out.append(": "); write(v, level + 1, out)
                }
                out.append("\n").append("  ".repeat(level)).append("}")
            }
            is List<*> -> {
                if (value.isEmpty()) { out.append("[]"); return }
                out.append("[\n")
                value.forEachIndexed { i, v ->
                    if (i > 0) out.append(",\n")
                    out.append(pad); write(v, level + 1, out)
                }
                out.append("\n").append("  ".repeat(level)).append("]")
            }
            is String -> ascii(value, out)
            else -> out.append(Py.dumps(value))
        }
    }

    private fun ascii(s: String, out: StringBuilder) {
        out.append('"')
        for (c in s) when {
            c == '"' -> out.append("\\\"")
            c == '\\' -> out.append("\\\\")
            c == '\n' -> out.append("\\n")
            c == '\r' -> out.append("\\r")
            c == '\t' -> out.append("\\t")
            c == '\b' -> out.append("\\b")
            c == '\u000c' -> out.append("\\f")
            c.code < 0x20 || c.code > 0x7e -> out.append("\\u%04x".format(c.code))
            else -> out.append(c)
        }
        out.append('"')
    }
}

