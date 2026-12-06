package secretspace.core

import secretspace.core.Entries.isArchived
import secretspace.core.Py.asList
import secretspace.core.Py.asObj
import secretspace.core.Py.text
import secretspace.core.Py.truthy
import secretspace.core.AccountCrypto as ac

/**
 * The change log inside a vault: who changed what and when, each line
 * signed by its author (the PC's changelog.py, line for line). Never a
 * value: no password, no username, no note.
 */
object Changelog {
    const val CHANGES_KEY = "changes"
    const val CHANGES_LIMIT = 1000
    const val BULK = 20
    const val ADDED = "added"
    const val EDITED = "edited"
    const val ARCHIVED = "archived"
    const val RESTORED = "restored"
    const val DELETED = "deleted"
    const val REVERTED = "reverted"
    const val IMPORTED = "imported"
    const val DELETED_MANY = "deleted_many"
    const val HISTORY_CLEARED = "history_cleared"
    const val MOVED = "moved"
    const val OK = "ok"
    const val BAD = "bad"
    const val UNKNOWN = "unknown"
    private const val TITLE_CHARS = 120
    private val NAME = Regex("[a-z][a-z0-9_]{0,31}")
    private const val MAX_FIELDS = 64

    /** Python's int() of what a stored line may hold, or null when it would raise. */
    private fun pyInt(value: Any?): Long? = when (value) {
        null -> null
        is Boolean -> if (value) 1 else 0
        is Long -> value
        is Int -> value.toLong()
        is Double -> if (value.isFinite()) value.toLong() else null
        is String -> value.trim().replace("_", "").toLongOrNull()
        else -> null
    }

    /** The account_crypto.format_of of a stored number. */
    fun formatOf(number: Any?): Format {
        val n = pyInt(if (truthy(number)) number else ac.OLD.number.toLong())
        return if (n == ac.NOW.number.toLong()) ac.NOW else ac.OLD
    }

    /** A stored line in its one form, or null for junk. */
    fun clean(raw: Any?): Obj? {
        val line = asObj(raw) ?: return null
        val action = line["action"] as? String ?: return null
        if (!NAME.matches(action)) return null
        val fields = asList(line["fields"])
        val count = try {
            maxOf(0L, pyInt(if (truthy(line["count"])) line["count"] else 0L) ?: 0L)
        } catch (e: Exception) {
            0L
        }
        val out: Obj = linkedMapOf(
            "id" to Py.take(text(line, "id"), 32),
            "at" to Py.take(text(line, "at"), 40),
            "by" to Py.take(text(line, "by"), 64),
            "action" to action,
            "entry" to Py.take(text(line, "entry"), 64),
            "title" to Py.take(text(line, "title"), TITLE_CHARS),
            "fields" to (fields?.filter { it is String && NAME.matches(it) }?.take(MAX_FIELDS)?.toMutableList()
                ?: mutableListOf<Any?>()),
            "count" to count,
            "sig" to Py.take(text(line, "sig"), 200),
        )
        if (formatOf(line["v"]) === ac.NOW) out["v"] = ac.NOW.number.toLong()
        if ((out["id"] as String).isEmpty() || (out["at"] as String).isEmpty() || (out["by"] as String).isEmpty()) {
            return null
        }
        return out
    }

    /** A vault's log, cleaned, oldest first. */
    fun linesOf(data: Map<String, Any?>?): List<Obj> = merge(asList(data?.get(CHANGES_KEY)) ?: emptyList())

    /** The union of several copies of a log: each line once, oldest first, the newest kept. */
    fun merge(vararg logs: List<Any?>?): List<Obj> {
        val found = linkedMapOf<String, Obj>()
        for (log in logs) for (raw in log ?: emptyList()) {
            val line = clean(raw) ?: continue
            found.putIfAbsent(line["id"] as String, line)
        }
        return found.values.sortedWith(compareBy({ it["at"] as String }, { it["id"] as String })).takeLast(CHANGES_LIMIT)
    }

    /** Do both copies' logs end with this entry's move to another vault? */
    fun movedAway(entryId: String, here: Map<String, Any?>?, there: Map<String, Any?>?): Boolean {
        fun last(lines: List<Obj>) = lines.lastOrNull { it["entry"] == entryId }?.get("action")
        val remote = linesOf(there)
        return last(remote) == MOVED && last(merge(linesOf(here), remote)) == MOVED
    }

    private fun byId(data: Map<String, Any?>?): LinkedHashMap<Any?, Obj> {
        val out = linkedMapOf<Any?, Obj>()
        for (a in asList(data?.get("accounts")) ?: emptyList()) {
            val entry = asObj(a) ?: continue
            if (truthy(entry["id"])) out[entry["id"]] = entry
        }
        return out
    }

    private fun wasAVersion(before: Map<String, Any?>, after: Map<String, Any?>): Boolean {
        val now = Entries.contentKey(Entries.snapshot(after))
        return (asList(before["history"]) ?: emptyList()).any { rev ->
            asObj(rev)?.let { Entries.contentKey(it) } == now
        }
    }

    private fun item(action: String, entry: Any?, title: String, fields: List<String>, count: Long = 0): Obj =
        linkedMapOf("action" to action, "entry" to entry, "title" to title, "fields" to fields.toMutableList<Any?>(),
            "count" to count)

    /** The changes from ``before`` to ``after`` as unsigned records. */
    fun diff(before: Map<String, Any?>?, after: Map<String, Any?>?): List<Obj> {
        val old = byId(before)
        val new = byId(after)
        var added = mutableListOf<Obj>()
        var deleted = mutableListOf<Obj>()
        val rest = mutableListOf<Obj>()
        for ((id, entry) in new) {
            val was = old[id]
            val title = Py.take(text(entry, "site"), TITLE_CHARS)
            if (was == null) {
                added += item(ADDED, id, title, emptyList())
                continue
            }
            val fields = Entries.changedFields(was, entry)
            val action = when {
                isArchived(was) != isArchived(entry) ->
                    if (!isArchived(entry)) RESTORED else if (Entries.moveMarker(entry) != null) MOVED else ARCHIVED
                fields.isNotEmpty() || Entries.extraKey(was) != Entries.extraKey(entry) ->
                    if (wasAVersion(was, entry)) REVERTED else EDITED
                text(was, "history_cleared_at") != text(entry, "history_cleared_at") -> HISTORY_CLEARED
                else -> continue
            }
            rest += item(action, id, title, fields)
        }
        for ((id, was) in old) {
            if (id !in new && Entries.moveMarker(was) == null) {
                deleted += item(DELETED, id, Py.take(text(was, "site"), TITLE_CHARS), emptyList())
            }
        }
        if (added.size > BULK) added = mutableListOf(item(IMPORTED, "", "", emptyList(), added.size.toLong()))
        if (deleted.size > BULK) deleted = mutableListOf(item(DELETED_MANY, "", "", emptyList(), deleted.size.toLong()))
        return added + rest + deleted
    }

    /** What a line's signature covers: everything in it, and the vault it is in. */
    fun message(vaultHex: String, line: Map<String, Any?>): ByteArray {
        val label = String(formatOf(line["v"]).label("change"), Charsets.US_ASCII)
        return Py.dumps(listOf(label, vaultHex, line["id"], line["at"], line["by"], line["action"], line["entry"],
            line["title"], (line["fields"] as List<*>).toList(), pyInt(line["count"])), compact = true)
            .toByteArray(Charsets.US_ASCII)
    }

    /** OK when ``signingKey`` signed this line, BAD when it did not, UNKNOWN without a key. */
    fun check(line: Any?, vaultHex: String, signingKey: ByteArray?): String {
        if (signingKey == null || signingKey.isEmpty()) return UNKNOWN
        val clean = clean(line) ?: return BAD
        return if (ac.verify(signingKey, message(vaultHex, clean), clean["sig"] as String)) OK else BAD
    }

    var lineId: () -> String = { ac.randomBytes(8).toHex() }

    // ------------------------------------------------------------------ post-quantum seals (DESIGN-PQC.md §13, step 2b)
    // One ML-DSA-65 signature per line would add up to 4.4 MB to a vault of
    // 1000 lines. Instead an author SEALS a batch of their own lines: a seal
    // lists each line's id with the hash of what its Ed25519 signature covers,
    // and carries one ML-DSA-65 signature over that list. Per-line Ed25519
    // stays exactly as it is, and still alone decides OK / BAD in step 2b.

    /** The vault's top-level key holding the seals. An app from before 1.3 keeps it as a key it does not know. */
    const val SEALS_KEY = "change_seals"

    /** Seals kept per vault, oldest dropped first. */
    const val SEALS_LIMIT = 200

    private val SEAL_ID = Regex("[0-9a-f]{16}")
    private val HASH = Regex("[0-9a-f]{64}")
    private val B64 = Regex("[A-Za-z0-9+/]*={0,2}")

    /** base64 of a 3309-byte ML-DSA-65 signature is 4412 characters. */
    private const val SIG_PQ_CHARS = 4500

    /**
     * Results of ML-DSA checks already made, by what was checked. A check
     * always gives the same answer, and there may be 200 seals to look at
     * every time Activity or a sync looks.
     */
    private val CHECKED = HashMap<String, Boolean>()
    private const val CHECKED_LIMIT = 4096

    private fun pyLen(s: String) = s.codePointCount(0, s.length)

    /** Python's ``<`` on str: by code point, not by UTF-16 unit. */
    private fun pyCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val x = a.codePointAt(i)
            val y = b.codePointAt(j)
            if (x != y) return x.compareTo(y)
            i += Character.charCount(x)
            j += Character.charCount(y)
        }
        return (a.length - i).compareTo(b.length - j)
    }

    private val SEAL_ORDER = Comparator<Obj> { a, b ->
        pyCompare(a["at"] as String, b["at"] as String).takeIf { it != 0 }
            ?: pyCompare(a["id"] as String, b["id"] as String)
    }

    /** A stored seal in its one form, or null for junk. A seal is signed as a whole, so one bad part makes all of it junk. */
    fun cleanSeal(raw: Any?): Obj? {
        val seal = raw as? Map<*, *> ?: return null
        val sealId = seal["id"]
        val by = seal["by"]
        val at = seal["at"]
        val covers = seal["covers"]
        val sig = seal["sig_pq"]
        if (!(sealId is String && SEAL_ID.matches(sealId) &&
                by is String && pyLen(by) in 1..64 &&
                at is String && pyLen(at) in 1..40 &&
                sig is String && pyLen(sig) in 1..SIG_PQ_CHARS &&
                covers is List<*> && covers.size in 1..CHANGES_LIMIT)
        ) return null
        val pairs = mutableListOf<Any?>()
        for (pair in covers) {
            if (!(pair is List<*> && pair.size == 2 &&
                    pair[0] is String && pyLen(pair[0] as String) in 1..32 &&
                    pair[1] is String && HASH.matches(pair[1] as String))
            ) return null
            pairs.add(mutableListOf<Any?>(pair[0], pair[1]))
        }
        // Content-addressed: the id is the hash of the seal's own signature, so
        // a seal cannot take another's id with a signature of its own.
        if (sealId != sealIdOf(sig)) return null
        return linkedMapOf("id" to sealId, "by" to by, "at" to at, "covers" to pairs, "sig_pq" to sig)
    }

    /**
     * A seal's id: the first 16 hex of SHA-256 over the raw bytes of its
     * ``sig_pq``, or null when that is not base64 as Python's
     * ``b64decode(validate=True)`` reads it (alphabet, padding, length).
     */
    fun sealIdOf(sigPq: String): String? {
        if (!B64.matches(sigPq) || sigPq.length % 4 != 0) return null
        val raw = try {
            java.util.Base64.getDecoder().decode(sigPq)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return ac.sha256(raw).toHex().substring(0, 16)
    }

    /** A cleaned seal as one string: two copies are the same seal when these are equal. */
    fun sealKey(seal: Map<String, Any?>): String = Py.dumps(seal, sortKeys = true, compact = true)

    /** A vault's seals as stored, cleaned (junk dropped), oldest first. Not trimmed against the log: [mergeSeals] does that. */
    fun sealsOf(data: Map<String, Any?>?): List<Obj> =
        (data?.get(SEALS_KEY) as? List<*> ?: emptyList<Any?>()).mapNotNull { cleanSeal(it) }.sortedWith(SEAL_ORDER)

    /** What a seal lists for a line: SHA-256 of the line's signed message. */
    fun lineHash(vaultHex: String, line: Map<String, Any?>): String = ac.sha256(message(vaultHex, line)).toHex()

    /**
     * What a seal's ML-DSA-65 signature covers: the vault, the seal's author
     * and time, and every (line id, line hash) it lists. Not its id, which is
     * made from the signature ([sealIdOf]).
     */
    fun sealMessage(vaultHex: String, seal: Map<String, Any?>): ByteArray {
        val label = String(ac.NOW.label("change seal"), Charsets.US_ASCII)
        val covers = (seal["covers"] as List<*>).map { (it as List<*>).toList() }
        return Py.dumps(listOf(label, vaultHex, seal["by"], seal["at"], covers), compact = true)
            .toByteArray(Charsets.US_ASCII)
    }

    /** Does ``seal`` carry a good ML-DSA-65 signature by ``mldsaKey`` (the author's checked key) for this vault? Never throws. */
    fun sealValid(seal: Any?, vaultHex: String, mldsaKey: ByteArray?): Boolean {
        val clean = cleanSeal(seal) ?: return false
        if (mldsaKey == null || mldsaKey.isEmpty()) return false
        val text = sealMessage(vaultHex, clean)
        val sig = clean["sig_pq"] as String
        val what = ac.sha256(mldsaKey + "|".toByteArray() + text + "|".toByteArray() +
            sig.toByteArray(Charsets.US_ASCII)).toHex()
        synchronized(CHECKED) { CHECKED[what] }?.let { return it }
        val found = ac.verifyPq(mldsaKey, text, sig)
        synchronized(CHECKED) {
            if (CHECKED.size >= CHECKED_LIMIT) CHECKED.clear()
            CHECKED[what] = found
        }
        return found
    }

    /**
     * The seals of several copies of a vault, each once, oldest first. Ids are
     * content-addressed (a seal whose id is not the hash of its own signature
     * is junk, dropped by [cleanSeal]); copies are united on the WHOLE seal, so
     * a doctored copy that reuses a genuine seal's signature, and so its id,
     * is kept beside it and can never displace it. A seal is kept while it
     * lists at least one line still in ``log`` (the merged log); of those the
     * newest [SEALS_LIMIT] stay. Deterministic, like [merge].
     */
    fun mergeSeals(vararg lists: List<Any?>?, log: List<Any?>?): List<Obj> {
        val live = (log ?: emptyList()).mapNotNull { clean(it)?.get("id") }.toSet()
        val found = linkedMapOf<String, Obj>()
        for (seals in lists) for (raw in seals ?: emptyList()) {
            val seal = cleanSeal(raw) ?: continue
            found.putIfAbsent(sealKey(seal), seal)              // exact duplicates: once
        }
        val kept = found.entries.filter { (_, s) -> (s["covers"] as List<*>).any { (it as List<*>)[0] in live } }
            .sortedWith { a, b ->
                SEAL_ORDER.compare(a.value, b.value).takeIf { it != 0 } ?: pyCompare(a.key, b.key)
            }.map { it.value }
        return kept.takeLast(SEALS_LIMIT)
    }

    /**
     * ``username``'s lines (cleaned) that no seal of theirs covers yet: what
     * their next seal lists. Only lines whose Ed25519 signature is this
     * keyset's own count -- a line someone else wrote under this name is
     * never vouched for -- and only seals whose ML-DSA signature is this
     * keyset's own count as covering (one forged under this name would
     * otherwise keep lines from ever being sealed).
     */
    fun unsealed(keyset: Map<String, String>, vaultHex: String, username: String, lines: List<Any?>?,
                 seals: List<Any?>? = null): List<Obj> {
        val signing = ac.signingKeyOf(keyset)
        val mldsa = ac.mldsaPublicOf(keyset)
        val covered = mutableSetOf<Any?>()
        for (raw in seals ?: emptyList()) {
            val seal = cleanSeal(raw) ?: continue
            if (seal["by"] == username && sealValid(seal, vaultHex, mldsa)) {
                (seal["covers"] as List<*>).forEach { covered += (it as List<*>)[0] }
            }
        }
        val pending = mutableListOf<Obj>()
        for (raw in lines ?: emptyList()) {
            val line = clean(raw) ?: continue
            if (line["by"] != username || line["id"] in covered) continue
            if (check(line, vaultHex, signing) == OK) pending += line
        }
        return pending.takeLast(CHANGES_LIMIT)
    }

    /**
     * One new seal by ``username`` over their lines in ``lines`` that none of
     * their ``seals`` covers yet ([unsealed]), or null when there are none.
     * The caller decides whether the account seals at all (its post-quantum
     * protection is ready).
     */
    fun makeSeal(keyset: Map<String, String>, vaultHex: String, username: String, lines: List<Any?>?,
                 seals: List<Any?>? = null): Obj? {
        val pending = unsealed(keyset, vaultHex, username, lines, seals)
        if (pending.isEmpty()) return null
        val seal: Obj = linkedMapOf("by" to username, "at" to Entries.historyNow(),
            "covers" to pending.map { mutableListOf<Any?>(it["id"], lineHash(vaultHex, it)) }.toMutableList<Any?>())
        val sig = ac.signPq(keyset, sealMessage(vaultHex, seal))
        return linkedMapOf("id" to sealIdOf(sig), "by" to seal["by"], "at" to seal["at"], "covers" to seal["covers"],
            "sig_pq" to sig)
    }

    /**
     * Is ``line`` post-quantum checked: does a seal by the SAME author list its
     * id with the hash of its current message, and does that seal's signature
     * verify with ``mldsaKey`` (the author's checked ML-DSA-65 key)? A seal
     * that does not verify, or lists another hash, is simply not counted (see
     * [sealProblems]); it never makes a line bad.
     */
    fun pqChecked(line: Any?, seals: List<Any?>?, vaultHex: String, mldsaKey: ByteArray?): Boolean {
        if (mldsaKey == null || mldsaKey.isEmpty()) return false
        val clean = clean(line) ?: return false
        val want = listOf(clean["id"], lineHash(vaultHex, clean))
        for (raw in seals ?: emptyList()) {
            val seal = cleanSeal(raw) ?: continue
            if (seal["by"] == clean["by"] && (seal["covers"] as List<*>).any { it == want } &&
                sealValid(seal, vaultHex, mldsaKey)
            ) return true
        }
        return false
    }

    /** A seal that was ignored: its id, its author, and why ("signature" or "line changed"). */
    data class SealProblem(val id: String, val by: String, val why: String)

    /**
     * The seals that were ignored, for a note on the screen: each seal whose
     * author's ML-DSA key is known here (``keyFor`` gives it, or null) but
     * whose signature does not verify, or which lists a line of this log with
     * a hash that is not the line's.
     */
    fun sealProblems(lines: List<Any?>?, seals: List<Any?>?, vaultHex: String,
                     keyFor: (String) -> ByteArray?): List<SealProblem> {
        val byId = linkedMapOf<Any?, Obj>()
        for (raw in lines ?: emptyList()) clean(raw)?.let { byId[it["id"]] = it }
        val problems = mutableListOf<SealProblem>()
        for (raw in seals ?: emptyList()) {
            val seal = cleanSeal(raw) ?: continue
            val by = seal["by"] as String
            val key = keyFor(by)
            if (key == null || key.isEmpty()) continue
            if (!sealValid(seal, vaultHex, key)) {
                problems += SealProblem(seal["id"] as String, by, "signature")
                continue
            }
            for (pair in seal["covers"] as List<*>) {
                val (lineId, digest) = pair as List<*>
                val line = byId[lineId] ?: continue
                if (line["by"] != by || lineHash(vaultHex, line) != digest) {
                    problems += SealProblem(seal["id"] as String, by, "line changed")
                    break
                }
            }
        }
        return problems
    }

    // ------------------------------------------------------------------ for the screen
    private val FIELD_LABELS = mapOf("site" to "name", "username" to "username", "password" to "password",
        "notes" to "notes", "totp" to "2FA", "url" to "web address")

    /** A line as a sentence without its author: “changed the password of “Mail”” (changelog.describe). */
    fun describe(line: Map<String, Any?>): String {
        val title = "“" + (Py.text(line, "title").ifEmpty { "an entry" }) + "”"
        val fields = (asList(line["fields"]) ?: emptyList()).mapNotNull { FIELD_LABELS[it as? String] }
        val what = if (fields.size > 1) fields.dropLast(1).joinToString(", ") + " and " + fields.last()
            else fields.joinToString("")
        val count = pyInt(line["count"] ?: 0L) ?: 0L
        return when (line["action"]) {
            ADDED -> "added $title"
            EDITED -> "changed the ${what.ifEmpty { "details" }} of $title"
            REVERTED -> "put back an earlier version of $title" + (if (what.isNotEmpty()) " ($what)" else "")
            ARCHIVED -> "archived $title"
            MOVED -> "moved $title to another vault"
            RESTORED -> "restored $title from the archive"
            DELETED -> "deleted $title for good"
            IMPORTED -> "added $count entries at once (an import)"
            DELETED_MANY -> "deleted $count entries for good"
            HISTORY_CLEARED -> "cleared the earlier versions of $title"
            else -> "changed something"
        }
    }

    private fun role(line: Map<String, Any?>) = Py.text(line, "role").ifEmpty { "member" }.lowercase()
    private fun member(line: Map<String, Any?>) = if ("member" in line) Py.str(line["member"]) else "?"

    private fun a(word: String) = (if (word.take(1) in setOf("a", "e", "i", "o", "u")) "an " else "a ") + word

    /** One line of the server's own log as a sentence without its author (sharing_ui.describe_server_line). */
    fun describeServerLine(line: Map<String, Any?>): String {
        val event = Py.text(line, "event")
        return when (event) {
            "upload" -> "uploaded changes (revision ${if ("revision" in line) Py.str(line["revision"]) else "?"})"
            "member_added" -> "added ${member(line)} as ${role(line)}"
            "member_role" -> "made ${member(line)} ${a(role(line))}"
            "key_changed" -> {
                val gone = (asList(line["removed"]) ?: emptyList()).map { Py.str(it) }
                "changed the vault's key" + if (gone.isNotEmpty()) " and removed " + gone.joinToString(", ") else ""
            }
            "vault_created" -> "made the vault"
            "vault_renamed" -> "renamed the vault"
            "vault_deleted" -> "deleted the vault"
            "member_left" -> "left the vault"
            else -> event.ifEmpty { "did something" }
        }
    }

    /**
     * Note in ``data`` what ``username`` changed since ``before``: signed
     * lines, ``updated_by`` on each entry, ``by`` on each new revision.
     */
    fun record(data: Obj, before: Map<String, Any?>?, username: String, keyset: Map<String, String>,
               vaultHex: String, fmt: Format = ac.NOW): Int {
        val found = diff(before, data)
        if (found.isEmpty()) return 0
        val old = byId(before)
        val new = byId(data)
        val lines = mutableListOf<Obj>()
        for (item in found) {
            val line: Obj = LinkedHashMap(item)
            line["id"] = lineId()
            line["at"] = Entries.historyNow()
            line["by"] = username
            line["sig"] = ""
            if (fmt === ac.NOW) line["v"] = fmt.number.toLong()
            line["sig"] = ac.sign(keyset, message(vaultHex, line))
            lines += line
            val entry = new[item["entry"]] ?: continue
            entry["updated_by"] = username
            val seen = (asList(old[item["entry"]]?.get("history")) ?: emptyList()).map { asObj(it)?.get("rid") }.toSet()
            for (rev in asList(entry["history"]) ?: emptyList()) {
                val r = asObj(rev) ?: continue
                if (r["rid"] !in seen && !truthy(r["by"])) r["by"] = username
            }
        }
        if (found.any { it["action"] == IMPORTED }) {
            for ((id, entry) in new) if (id !in old) entry["updated_by"] = username
        }
        data[CHANGES_KEY] = merge(linesOf(data), lines).toMutableList<Any?>()
        return lines.size
    }
}
