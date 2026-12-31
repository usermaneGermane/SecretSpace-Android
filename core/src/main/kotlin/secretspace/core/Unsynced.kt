package secretspace.core

import secretspace.core.Disk.flag
import secretspace.core.Disk.text

/**
 * A vault with something in it that is only on this device (6.0.1).
 * ``entries``: how many of its entries that concerns, null when nobody can
 * say, 0 for a new name or a line of its log. ``byItself``: a sync can send it without asking.
 */
class Unsynced(val id: String, val name: String, val entries: Int?, val why: String, val byItself: Boolean) {
    override fun toString() = "$name: $why ($entries)"

    companion object {
        /** [why]: changes of this phone's own; a vault that never was on the server; one that is not there any more; no telling. */
        const val CHANGED = "changed"
        const val NOT_THERE = "not there"
        const val GONE = "gone"
        const val UNKNOWN = "unknown"

        /**
         * What the server does not have yet, for an account on a server: each
         * vault set against its base, what this device and the server last
         * agreed on. Decided from the files, so it holds after the app was
         * closed or the phone switched off. One that cannot be told counts.
         * (The keep-for days of the archive are this device's own, 1.2.)
         */
        fun of(open: OpenAccount): List<Unsynced> {
            val account = open.account
            val url = account.server?.text("url") ?: return emptyList()
            return account.reading { account.vaultIds() }.mapNotNull { id ->
                // taken in one step, compared at leisure: the user may go on typing
                account.reading { if (id == account.personalId || id in account.vaultIds()) Look(open, id) else null }?.compare(url)
            }
        }
    }

    private class Look(open: OpenAccount, val id: String) {
        val account = open.account
        val name: String
        val local = open.data[id]
        val base: Obj?
        val hasFile: Boolean
        /** The file itself opens. (What is open may be its .bak, and then nobody knows what the damaged one held.) */
        val sound: Boolean
        init {
            val file = try { account.vaultFile(id) } catch (e: Exception) { null }
            name = file?.name ?: account.vaultRecord(id).text("name") ?: ""
            base = file?.loadBase()
            hasFile = file?.hasFile == true
            sound = !hasFile || try { file!!.decrypt(Disk.readText(file.path)); true } catch (e: Exception) { false }
        }

        fun compare(url: String): Unsynced? {
            val record = account.vaultRecord(id)
            val writable = account.canWrite(id)
            fun only(entries: Int?, why: String, byItself: Boolean) = Unsynced(id, name, entries, why, byItself)
            if (local == null || !sound) return only(null, UNKNOWN, false)
            val there = id != account.personalId && record.flag("on_server") && !record.flag("gone_from_server")
            if (there && !hasFile && base == null) return null      // listed, and not fetched yet
            val all = Entries.accountsOf(local).size
            if (id != account.personalId) {
                if (record.flag("gone_from_server")) return only(all, GONE, false)
                if (!record.flag("on_server")) return only(all, NOT_THERE, true)
            }
            if (base == null || !Servers.baseMatches(base, url, Int.MAX_VALUE)) {
                if (id == account.personalId && base == null && all == 0 && Changelog.linesOf(local).isEmpty()) return null
                return only(all, CHANGED, writable)
            }
            val before = Entries.accountsOf(base).associateBy { it["id"] }
            val now = Entries.accountsOf(local).associateBy { it["id"] }
            val changed = (before.keys + now.keys).count { key ->
                val b = before[key]
                val l = now[key]
                b == null || l == null || !Merge.same(b, l) || Entries.historySignature(b) != Entries.historySignature(l)
            }
            val lines = Changelog.linesOf(local).map { it["id"] }.toSet() - Changelog.linesOf(base).map { it["id"] }.toSet()
            if (changed > 0 || lines.isNotEmpty() || Merge.mergeVaults(base, local, base).needsPush) return only(changed, CHANGED, writable)
            if (record.flag("rename_pending")) return only(0, CHANGED, true)
            return null
        }
    }
}

/**
 * "Log out of this device" (6.0.1): what stands in the way ([why]) and what
 * would be lost ([lost]). Null from [of] means that a sync just went through
 * and the server has all there is. Anything else, and anything unknown, counts
 * as "something may be only here". The words are the PC's (logout_ui.py).
 */
class OnlyHere(val why: String, val lost: List<String>) {
    /** The second dialog's text. */
    val text: String get() = why.trimEnd('.') + ".\n\n" + (if (lost.isEmpty())
        "This phone knows of nothing that is only here, but it could not check that with your server."
    else "If you log out now, this is lost:\n" + lost.take(NAMED).joinToString("\n") { "•  $it" } +
        (if (lost.size > NAMED) "\n•  and ${lost.size - NAMED} more vaults" else ""))

    companion object {
        /** How many vaults are named one by one. */
        const val NAMED = 8
        const val NOT_ALL = "Not everything on this phone is on your server."

        fun line(one: Unsynced): String {
            val count = one.entries
            val entries = if (count == null) "" else if (count == 1) "1 entry" else "$count entries"
            return "“${one.name}”: " + when (one.why) {
                Unsynced.UNKNOWN -> "could not be compared, so there may be changes in it"
                Unsynced.CHANGED -> if (count == null || count == 0) "changed here" else "$entries changed here"
                else -> (if (one.why == Unsynced.GONE) "not on the server any more" else "not on the server") +
                    if (entries.isEmpty()) "" else ", $entries"
            }
        }

        /** ``report``: the sync that just ran, null when it did not end; ``error``: what stopped it. */
        fun of(open: OpenAccount, report: OpenAccount.SyncReport?, error: String? = null): OnlyHere? {
            val found = try { Unsynced.of(open) } catch (e: Exception) { return OnlyHere(error ?: NOT_ALL, emptyList()) }
            val lines = found.map { line(it) }.toMutableList()
            if (report == null) return OnlyHere(error ?: NOT_ALL, lines)
            val told = found.map { it.name }.toMutableSet()
            fun add(names: Collection<String>, what: String) =
                names.filter { it !in told }.forEach { told += it; lines += "“$it”: $what" }
            for (f in report.failed) add(listOf(f.name.ifEmpty { "A vault" }), "was not synced. ${f.message}")
            add(report.leftForLater, "a question about it was not answered")
            add(report.tooNew, "changed by a newer SecretSpace, and not synced")
            add(report.readOnly, "read only, and your changes in it were not sent")
            if (report.vaultList?.serverTooOld == true) lines += "Your other vaults: the server is too old for them"
            if (open.account.namesDamaged) lines += "Your other vaults: their list on this phone is damaged"
            if (lines.isEmpty() && error == null) return null
            return OnlyHere(error ?: NOT_ALL, lines)
        }
    }
}
