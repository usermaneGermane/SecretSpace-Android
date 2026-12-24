package secretspace.core

/**
 * The Public Suffix List (https://publicsuffix.org/, MPL-2.0): the names
 * under which anyone can have a site of their own, like co.uk, github.io or
 * herokuapp.com. A snapshot in the app, made by
 * tools/make_public_suffix_list.py; nothing is ever fetched.
 *
 * The file is sorted, so a rule is found by halving in its bytes: about
 * 150 KB in memory once, no table, and some 14 comparisons per question.
 */
object PublicSuffixes {
    const val FILE = "public_suffix_list.txt"

    /** The file, and where its rules begin (after the notice); null when the app was packed without it. */
    private val rules: Pair<ByteArray, Int>? by lazy {
        PublicSuffixes::class.java.getResourceAsStream(FILE)?.use { it.readBytes() }?.let { bytes ->
            var at = 0
            while (at < bytes.size && bytes[at] == '/'.code.toByte()) at = lineEnd(bytes, at) + 1
            if (at < bytes.size) bytes to at else null
        }
    }

    /** Is the list in this app? (Without it every name counts as a suffix: only the exact host matches.) */
    val available: Boolean get() = rules != null

    private fun lineEnd(bytes: ByteArray, from: Int): Int {
        var i = from
        while (i < bytes.size && bytes[i] != '\n'.code.toByte()) i++
        return i
    }

    internal fun hasRule(rule: String): Boolean {
        val (bytes, start) = rules ?: return false
        var low = start
        var high = bytes.size
        while (low < high) {
            var line = (low + high) / 2
            while (line > low && bytes[line - 1] != '\n'.code.toByte()) line--
            val end = lineEnd(bytes, line)
            var order = 0
            var i = 0
            while (order == 0 && i < rule.length && line + i < end) {
                order = rule[i].code - bytes[line + i]
                i++
            }
            if (order == 0) order = rule.length - (end - line)
            if (order == 0) return true
            if (order < 0) high = line else low = end + 1
        }
        return false
    }

    fun count(host: String) = host.count { it == '.' } + 1

    /**
     * How many of the last labels of ``host`` (as [Matching.siteOf] gives it,
     * no IP address) are its public suffix: 1 for example.com, 2 for
     * example.co.uk and example.github.io. By the list's algorithm: an
     * exception rule (!) goes first, then the longest rule of that very name
     * or a wildcard one (*.) over it; without one the last label (com,
     * localhost, router). All of them when the list is missing.
     */
    fun labelsOf(host: String): Int {
        val labels = host.split('.')
        if (rules == null) return labels.size
        var most = 1
        for (i in 0 until labels.size - 1) {
            val name = labels.subList(i, labels.size).joinToString(".")
            if (hasRule("!$name")) return labels.size - i - 1
            if (hasRule(name) || hasRule("*." + name.substringAfter('.'))) most = maxOf(most, labels.size - i)
        }
        return most
    }

    /** Is ``host`` itself a public suffix? */
    fun isSuffix(host: String): Boolean = labelsOf(host) >= count(host)
}
