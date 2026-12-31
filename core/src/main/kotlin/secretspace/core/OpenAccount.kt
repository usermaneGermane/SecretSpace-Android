package secretspace.core

import secretspace.core.Disk.flag
import secretspace.core.Disk.int
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap

/** A change refused because the vault is someone else's to change, or a newer app's. */
class ReadOnlyVault(message: String) : Exception(message)

/**
 * An unlocked account as the app shows it: every vault's data in memory,
 * and the operations of the PC app's main window -- each change noted in
 * the vault's signed change log and written at once, a reader's vault and a
 * newer app's left alone, and Sync with its questions.
 *
 * A sync runs beside the user (6.0.1): whatever they save meanwhile stays, in
 * memory and on disk. Each vault's data is never changed in place but
 * replaced by a new one, in one step with its file ([Account.onDisk]); a sync
 * puts its merge there only if the vault is still the one it merged, and
 * else does that vault again. What is saved after that is newer than the base
 * and goes with the next sync.
 */
class OpenAccount(val account: Account) {
    companion object {
        /** As many lines of a vault's change log as the PC's Activity shows. */
        const val ACTIVITY_SHOWN = 200
        /** How often a sync does one vault again because the user goes on changing it. */
        private const val TRIES = 5

        /**
         * The post-quantum state of an Activity line (SecretSpace 5.0,
         * DESIGN-PQC.md §14 item 4): sealed by a valid seal of its author; its
         * author has known PQ keys but no valid seal covers it yet (a muted
         * note, never BAD); its author has no PQ keys known here.
         */
        const val PQ_SEALED = "sealed"
        const val PQ_NOT_SEALED = "not sealed yet"
        const val PQ_CLASSIC = "classic"
    }

    val data: MutableMap<String, Obj> = ConcurrentHashMap()

    class VaultInfo(val id: String, val name: String, val role: String, val canWrite: Boolean,
                    val shared: Boolean, val personal: Boolean, val goneFromServer: Boolean,
                    val newerAppText: String,
                    /** A new key waits until the user has checked the members ([AccountSync.upgradeState]). */
                    val checkMembers: Boolean = false)

    /** Read every vault from disk; returns the names of those that could not be read. */
    fun load(): List<String> = account.onDisk {
        val unreadable = mutableListOf<String>()
        val ids = account.vaultIds()
        data.keys.retainAll(ids.toSet())
        for (id in ids) {
            val file = account.vaultFile(id)
            try {
                data[id] = if (file.hasFile) file.load() else Entries.emptyVault()
            } catch (e: Exception) {
                data.remove(id)
                unreadable += file.name
            }
        }
        unreadable
    }

    fun vaults(): List<VaultInfo> = account.reading { account.vaultIds().filter { it in data }.map { id ->
        val file = account.vaultFile(id)
        val needs = Entries.neededVersion(data.getValue(id))
        VaultInfo(id, file.name, account.vaultRole(id), account.canWrite(id),
            id != account.personalId && account.isShared(id), file.personal,
            account.vaultRecord(id)["gone_from_server"]?.toString() == "true",
            if (account.needsNewerApp(id)) (if (needs.isNotEmpty()) "SecretSpace $needs or newer" else "a newer SecretSpace") else "",
            account.vaultRecord(id).flag("check_members"))
    } }

    /** A vault's name for a screen; "" once a sync took it away. */
    fun vaultName(vaultId: String): String =
        account.reading { if (vaultId in account.vaultIds()) account.vaultFile(vaultId).name else "" }

    // ------------------------------------------------------------------ reading
    /** vault.sort_accounts: by date (undated last) or by name, A-Z on ties. */
    fun sorted(entries: List<Obj>, order: String = "modified_desc"): List<Obj> {
        val nameKey = compareBy<Obj>({ Py.textNoOr(it, "site").lowercase() }, { Py.textNoOr(it, "username").lowercase() })
        val byName = entries.sortedWith(if (order == "name_desc") nameKey.reversed() else nameKey)
        if (order != "modified_desc" && order != "modified_asc") return byName
        val dated = byName.filter { Py.truthy(it["updated_at"]) }
            .sortedBy { Py.str(it["updated_at"]) }.let { if (order == "modified_desc") it.reversedStable() else it }
        return dated + byName.filter { !Py.truthy(it["updated_at"]) }
    }

    /** A descending stable sort: equal keys keep their A-Z order, as Python's sort(reverse=True) does. */
    private fun List<Obj>.reversedStable(): List<Obj> =
        withIndex().sortedWith(compareByDescending<IndexedValue<Obj>> { Py.str(it.value["updated_at"]) }
            .thenBy { it.index }).map { it.value }

    /** The entries of a vault the list shows: live (or archived), matching ``query``. */
    fun entries(vaultId: String, query: String = "", archived: Boolean = false,
                order: String = "modified_desc"): List<Obj> {
        val vault = data[vaultId] ?: return emptyList()             // removed by a sync a moment ago
        val all = Entries.accountsOf(vault).filter { Entries.isArchived(it) == archived }
        val q = query.trim().lowercase()
        val found = if (q.isEmpty()) all else all.filter { e ->
            listOf("site", "username", "url").any { Py.text(e, it).lowercase().contains(q) }
        }
        return if (archived) found.sortedByDescending { Py.text(it, "archived_at") } else sorted(found, order)
    }

    /**
     * "All vaults" (the PC's list with every vault at once): the entries of
     * every vault, searched and ordered together, each with its vault.
     */
    fun allEntries(query: String = "", order: String = "modified_desc"): List<Pair<String, Obj>> {
        val home = java.util.IdentityHashMap<Obj, String>()
        for (id in account.vaultIds()) {
            if (id !in data) continue
            for (e in entries(id, query, order = order)) home[e] = id
        }
        return sorted(home.keys.toList(), order).map { home.getValue(it) to it }
    }

    fun find(vaultId: String, entryId: String): Obj? = data[vaultId]?.let { Entries.findEntry(it, entryId) }

    // ------------------------------------------------------------------ changing
    /**
     * Change a vault: ``change`` edits its data, then what changed goes into
     * the signed change log and the vault is written. Nothing is written,
     * and [ReadOnlyVault] raised, for a vault this account may only read.
     */
    fun <T> change(vaultId: String, change: (Obj) -> T): T = account.onDisk {
        if (vaultId !in data) throw NoSuchElementException("That vault is not on this phone any more. Nothing was saved.")
        val file = account.vaultFile(vaultId)
        if (!account.canWrite(vaultId)) throw ReadOnlyVault(
            if (account.needsNewerApp(vaultId)) "“${file.name}” was changed by a newer SecretSpace: update this one to change it."
            else "“${file.name}” is shared with you for reading only.",
        )
        val current = data.getValue(vaultId)
        val before = Py.deepCopyObj(current)
        val working = Py.deepCopyObj(current)
        val result = change(working)
        Changelog.record(working, before, account.username, account.keyset, file.hex, file.fmt)
        file.save(working)
        data[vaultId] = working
        result
    }

    /** What a sync writes: ``merged`` in place of ``taken``, unless the user changed the vault since it was taken. */
    private fun replace(vaultId: String, taken: Obj, merged: Obj) = account.onDisk {
        val file = account.vaultFile(vaultId)
        if (data[vaultId] !== taken) throw ChangedMeanwhile(file.name)
        file.save(merged)
        data[vaultId] = merged
    }

    /** ``work`` on a vault as it is now; from the start when the user changed it meanwhile, a few times. */
    private fun <T> untilUnchanged(work: () -> T): T {
        repeat(TRIES - 1) {
            try {
                return work()
            } catch (e: ChangedMeanwhile) {
                // the newer one, then
            }
        }
        return work()
    }

    fun add(vaultId: String, site: String, username: String, password: String, notes: String = "",
            totp: String = "", url: String = ""): Obj =
        change(vaultId) { Entries.addAccount(it, site, username, password, notes, totp, url) }

    /**
     * ``was``: the fields as the form showed them when it was opened. Only what
     * the user changed is written, so a form that was open over a sync does not
     * put back what another device changed in the other fields.
     */
    fun edit(vaultId: String, entryId: String, fields: Map<String, String?>, was: Map<String, String?>? = null): Boolean {
        val typed = if (was == null) fields else fields.filter { (field, value) -> value.orEmpty() != was[field].orEmpty() }
        return change(vaultId) {
            Entries.updateEntry(Entries.findEntry(it, entryId) ?: throw NoSuchElementException("That entry is gone."), typed)
        }
    }

    fun archive(vaultId: String, entryId: String) = change(vaultId) { Entries.archiveAccount(it, entryId) }
    fun restore(vaultId: String, entryId: String) = change(vaultId) { Entries.restoreAccount(it, entryId) }
    fun purge(vaultId: String, entryId: String) = change(vaultId) { Entries.purgeAccount(it, entryId) }
    fun revert(vaultId: String, entryId: String, rid: String) = change(vaultId) {
        Entries.revertEntry(Entries.findEntry(it, entryId) ?: return@change false, rid)
    }
    fun clearHistory(vaultId: String, entryId: String) = change(vaultId) {
        Entries.findEntry(it, entryId)?.let { e -> Entries.clearHistory(e) }
    }

    /** Move a live entry to another vault; the original goes once the copy has arrived. */
    fun move(fromId: String, entryId: String, toId: String): Obj? = account.onDisk {
        if (!account.canWrite(toId)) throw ReadOnlyVault("“${account.vaultFile(toId).name}” is shared with you for reading only.")
        var moved: Obj? = null
        change(fromId) { source ->
            val target = Py.deepCopyObj(data.getValue(toId))
            moved = Entries.move(source, target, entryId, toId) ?: return@change
            change(toId) { t -> t.clear(); t.putAll(target) }
        }
        finishMoves()
        moved
    }

    // ------------------------------------------------------------------ the vaults (the PC's Vaults window)
    /** A new, empty vault on this phone; the next Sync puts it on the server. */
    fun createVault(name: String): String = account.onDisk {
        val made = account.createVault(name)
        data[made.hex] = made.load()
        made.hex
    }

    /** The owner's new name for a vault; told to the server at the next Sync. */
    fun renameVault(vaultId: String, name: String) {
        if (account.vaultRole(vaultId) != AccountStore.ROLE_OWNER) {
            throw ReadOnlyVault("Only an owner of “${account.vaultFile(vaultId).name}” can rename it.")
        }
        account.renameVault(vaultId, name)
    }

    /** Delete it (or leave someone else's), on the server first. */
    fun deleteVault(vaultId: String) {
        AccountSync.deleteVault(account, vaultId)
        data.remove(vaultId)
    }

    /**
     * Right after the unlock (AccountSync.checkMembership): the vaults this
     * account was removed from go now, not at the next Sync. Their names.
     */
    fun checkMembership(): List<String> {
        val removed = AccountSync.checkMembership(account)
        if (removed.isNotEmpty()) data.keys.retainAll(account.vaultIds().toSet())
        return removed
    }

    /**
     * A vault not on the server and kept here goes (back) on it at the next
     * Sync. Returns its id: a new one when the server has another vault under
     * the old one.
     */
    fun putVaultBack(vaultId: String): String {
        val id = AccountSync.putVaultBack(account, vaultId)
        if (id != vaultId) account.onDisk {
            data.remove(vaultId)
            data[id] = account.vaultFile(id).load()
        }
        return id
    }

    // ------------------------------------------------------------------ sharing (the PC's Members window)
    /** Why the vault cannot be shared now, or "". */
    fun whyNotShare(vaultId: String) = AccountSync.whyNotShare(account, vaultId)

    fun members(vaultId: String): List<AccountSync.Member> =
        AccountSync.sharing(account) { AccountSync.listMembers(account, it, vaultId) }

    /** Someone's keys from the server, to compare their fingerprint before sharing or trusting them. */
    fun lookUp(username: String): AccountSync.ContactKeys =
        AccountSync.sharing(account) { AccountSync.lookupContact(account, it, username.trim()) }

    /** After the fingerprint was compared and matched. */
    fun share(vaultId: String, keys: AccountSync.ContactKeys, role: String) =
        AccountSync.sharing(account) { AccountSync.shareVault(account, it, vaultId, keys, role) }

    /** Members -> Check: the fingerprint matched, so this phone trusts these keys from now on. */
    fun trust(keys: AccountSync.ContactKeys) = AccountSync.trustContact(account, keys, true)

    /** The fingerprint matched and this person belongs in this vault: they may get its next key. */
    fun confirmMember(vaultId: String, keys: AccountSync.ContactKeys) = AccountSync.confirmMember(account, vaultId, keys)

    /** Every member was confirmed: the vault no longer asks; the next Sync gives it the key that waited, if one did. */
    fun membersChecked(vaultId: String) =
        account.markVault(vaultId, "check_members" to kotlinx.serialization.json.JsonPrimitive(false))

    /** The other members with their fingerprints, for "Check the members of this vault". */
    fun membersToCheck(vaultId: String): List<AccountSync.MemberToCheck> =
        AccountSync.sharing(account) { AccountSync.membersToCheck(account, it, vaultId) }

    fun setRole(vaultId: String, username: String, role: String) {
        AccountSync.sharing(account) { it.putMember(vaultId, username, role) }
    }

    /** A new key for the vault, taking ``remove`` out in the same step; the vault is synced first. */
    fun changeKey(vaultId: String, remove: Collection<String> = emptyList()) {
        AccountSync.sharing(account) { server ->
            // Changed meanwhile: that is noticed before anything goes to the server.
            untilUnchanged {
                val taken = data.getValue(vaultId)
                AccountSync.changeKey(account, server, vaultId, taken, remove) { merged -> replace(vaultId, taken, merged) }
            }
        }
    }

    // ------------------------------------------------------------------ post-quantum (DESIGN-PQC.md §14: always on)
    /**
     * The status line under Settings -> Post-quantum protection (the PC's
     * dialogs.pq_hint). Always on from SecretSpace 5.0 (§14 item 1): no switch
     * any more.
     */
    fun pqHint(): String = when {
        account.server == null -> "Always on. Your post-quantum keys are published when this account goes on a server."
        account.pqPublished -> "Always on. Your post-quantum keys are on the server; vault keys are wrapped with " +
            "X25519 + ML-KEM-768 and signed with Ed25519 + ML-DSA-65."
        else -> "Always on. Your post-quantum keys are published at the next sync."
    }

    /** The fingerprint dialog's word on SecretSpace 5.0's fingerprint v2 (sharing_ui.fingerprint_note). */
    fun fingerprintNote(keys: AccountSync.ContactKeys): String {
        val who = keys.username
        return if (keys.fingerprintV2) "The fingerprint changed in SecretSpace 5.0: it now covers $who's post-quantum " +
            "keys too. If you compared an earlier one, compare once more."
        else "$who has no post-quantum keys yet, so this is the fingerprint of SecretSpace 4. It changes once they " +
            "update to 5.0."
    }

    // ------------------------------------------------------------------ import and export (the PC's dialogs)
    class ImportPlan(val rows: List<Importers.Row>, val duplicates: Int, val dropped: List<String>) {
        val carried get() = Importers.importedFields(rows)
    }

    /**
     * What an import would add to the vault (dialogs._finish_import): rows
     * that carry something, a nameless one called "(unknown)", and none that
     * is already there or twice in the file (same name, username, password).
     */
    fun planImport(vaultId: String, parsed: Importers.Result): ImportPlan {
        val seen = Entries.accountsOf(data.getValue(vaultId))
            .map { Triple(Py.text(it, "site"), Py.text(it, "username"), Py.text(it, "password")) }.toMutableSet()
        val fresh = mutableListOf<Importers.Row>()
        var duplicates = 0
        for (row in parsed.rows) {
            if (row.site.isEmpty() && row.username.isEmpty() && row.password.isEmpty()) continue
            val named = if (row.site.isEmpty()) Importers.Row("(unknown)", row.username, row.password, row.notes,
                row.totp, row.url) else row
            if (!seen.add(Triple(named.site, named.username, named.password))) duplicates++ else fresh += named
        }
        return ImportPlan(fresh, duplicates, parsed.dropped)
    }

    /** Add the planned rows in one change (one line in the log for many); an address the field would refuse is not kept (ssh://, sftp:// and rdp:// are). */
    fun importRows(vaultId: String, rows: List<Importers.Row>): Int = change(vaultId) { d ->
        for (r in rows) Entries.addAccount(d, r.site, r.username, r.password, r.notes, r.totp, Weblink.storable(r.url))
        rows.size
    }

    /**
     * A whole vault in plain text (JSON with the archive, or CSV without), and
     * how many entries: only with the master password typed again.
     */
    fun exportText(vaultId: String, json: Boolean, proof: MasterProof): Pair<String, Int> {
        require(proof.account === account) { "That is another account." }
        val vault = data[vaultId] ?: throw NoSuchElementException("That vault is not open.")
        return if (json) Importers.exportJson(vault) else Importers.exportCsv(vault)
    }

    // ------------------------------------------------------------------ activity (the PC's Activity window)
    /**
     * One line of Activity. ``state``: Changelog.OK / BAD / UNKNOWN (Ed25519,
     * which alone decides OK / BAD); ``pq``: [PQ_SEALED] (a post-quantum seal
     * by the line's author checks it, Changelog.pqChecked), [PQ_NOT_SEALED]
     * (the author has known PQ keys, and no valid seal of theirs covers the
     * line yet: their next sync seals it) or [PQ_CLASSIC] (no PQ keys known
     * for the author).
     */
    class ActivityRow(val at: String, val by: String, val what: String, val state: String,
                      val pq: String = PQ_CLASSIC)

    /** The vault's change log, newest first (the last 200), each line's signature checked (sharing_ui.activity_rows). */
    fun activity(vaultId: String): List<ActivityRow> {
        val hex = account.vaultFile(vaultId).hex
        val seals = Changelog.sealsOf(data[vaultId])
        val keys = mutableMapOf<String, ByteArray?>()
        return Changelog.linesOf(data[vaultId]).takeLast(ACTIVITY_SHOWN).reversed().map { line ->
            val by = Py.text(line, "by")
            val mldsa = keys.getOrPut(by) { account.mldsaKeyFor(by) }
            val pq = when {
                mldsa == null -> PQ_CLASSIC
                seals.isNotEmpty() && Changelog.pqChecked(line, seals, hex, mldsa) -> PQ_SEALED
                else -> PQ_NOT_SEALED
            }
            ActivityRow(Py.text(line, "at"), by, Changelog.describe(line),
                Changelog.check(line, hex, account.signingKeyFor(by)), pq)
        }
    }

    /** The post-quantum seals that did not check out, for a note (sharing_ui.ignored_seals). They are ignored; a line is never bad for it. */
    fun ignoredSeals(vaultId: String): List<Changelog.SealProblem> {
        val vault = data[vaultId]
        return Changelog.sealProblems(Changelog.linesOf(vault), Changelog.sealsOf(vault),
            account.vaultFile(vaultId).hex) { account.mldsaKeyFor(it) }
    }

    /** Authors with seals in this vault whose post-quantum keys this phone does not hold yet: Check signatures fetches them. */
    fun sealedWithoutKeys(vaultId: String): Set<String> =
        Changelog.sealsOf(data[vaultId]).map { it["by"] as String }.filterTo(linkedSetOf()) {
            it != account.username && account.contact(it) != null && account.mldsaKeyFor(it) == null
        }

    /**
     * Fetch the keys of people this phone has not met, so their lines can be
     * checked (not marked as compared), and the post-quantum keys of known
     * people who published them since, so their seals can be.
     */
    fun fetchKeys(names: Collection<String>) = AccountSync.sharing(account) { server ->
        for (who in names) {
            val keys = try {
                AccountSync.lookupContact(account, server, who)
            } catch (e: SyncError) {
                continue                                // no such account any more
            }
            if (keys.status == "new") AccountSync.trustContact(account, keys, false)
            else AccountSync.notePqKeys(account, keys)   // a known contact's PQ keys, for their seals
        }
    }

    /** What the server noted about the vault, newest first: (when, "who did what · from where"). Owners only. */
    fun serverLog(vaultId: String): List<Pair<String, String>> =
        AccountSync.sharing(account) { it.vaultLog(vaultId) }.reversed().map { line ->
            val plain = Py.asObj(Py.native(line))!!
            val address = Py.text(plain, "address")
            Py.text(plain, "at") to ((if ("by" in plain) Py.str(plain["by"]) else "?") + " " +
                Changelog.describeServerLine(plain) + if (address.isNotEmpty()) "   ·   from $address" else "")
        }

    /** Where a vault lives, in words (the PC's vaults_ui._status); ``true`` when it is a warning. */
    fun vaultStatus(vaultId: String): Pair<String, Boolean> {
        if (vaultId == account.personalId) return "Your own vault. It comes with the account." to false
        val record = account.vaultRecord(vaultId)
        val role = account.vaultRole(vaultId)
        if (record.flag("gone_from_server")) {
            return (if (record.flag("id_taken")) "Not on the server: it has another vault with this id. Kept on this " +
                "phone only, and not synced." else "Not on the server any more. Kept on this phone only, and no " +
                "longer synced.") to true
        }
        if (account.server == null) return "On this phone." to false
        if (record.flag("on_server")) {
            if (record.flag("check_members")) return "Check the members of this vault. Its new key waits for that." to true
            val others = (record.int("members") ?: 1) - 1
            if (role != AccountStore.ROLE_OWNER) {
                return "Shared with you — you are ${if (role == AccountStore.ROLE_EDITOR) "an editor" else "a reader"}." to false
            }
            if (others > 0) return "Shared with $others other ${if (others == 1) "person" else "people"}." to false
            return "On the server — your other devices get it when they sync." to false
        }
        return "On this phone until the next sync puts it on the server." to false
    }

    // ------------------------------------------------------------------ housekeeping
    /** vault.archive_purge_days: 0 = keep archived entries until deleted by hand. */
    fun purgeDays(vaultId: String): Int {
        val raw = data[vaultId]?.get("archive_purge_days")
        val days = when (raw) {
            is Long -> raw.toInt()
            is String -> raw.trim().toIntOrNull() ?: 0
            is Double -> raw.toInt()
            is Boolean -> if (raw) 1 else 0
            else -> 0
        }
        return if (days in 1..3650) days else 0
    }

    fun setPurgeDays(vaultId: String, days: Int) = change(vaultId) {
        if (days > 0) it["archive_purge_days"] = days.toLong() else it.remove("archive_purge_days")
    }

    private val ARCHIVED_AT = Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z""")

    /** Archived entries past each vault's keep-for limit go; returns how many. */
    fun autoPurge(now: Instant = Instant.now()): Int = account.onDisk {
        var total = 0
        for (id in data.keys.toList()) {
            val days = purgeDays(id)
            if (days == 0 || !account.canWrite(id)) continue
            val cutoff = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)
                .format(now.minus(days.toLong(), ChronoUnit.DAYS))
            val doomed = Entries.accountsOf(data.getValue(id)).filter {
                Entries.isArchived(it) && it["archived_at"] is String &&
                    ARCHIVED_AT.matches(it["archived_at"] as String) && (it["archived_at"] as String) < cutoff
            }.map { it["id"] as String }
            if (doomed.isEmpty()) continue
            change(id) { d -> doomed.forEach { Entries.purgeAccount(d, it) } }
            total += doomed.size
        }
        total
    }

    /** moves.arrived_in + settle: originals whose copy is on the server (or on disk) go. */
    fun finishMoves(): List<String> = account.onDisk {
        val synced = mutableMapOf<String, Set<Any?>>()
        fun arrived(vaultId: String?, entryId: String?): Boolean {
            if (vaultId == null || vaultId !in data) return false
            val ids = synced.getOrPut(vaultId) {
                val file = account.vaultFile(vaultId)
                val there = try {
                    if (account.server != null) file.loadBase() else if (file.hasFile) file.load() else null
                } catch (e: Exception) {
                    null
                }
                Entries.accountsOf(there ?: Entries.emptyVault()).map { it["id"] }.toSet()
            }
            return entryId in ids
        }
        val changed = mutableListOf<String>()
        for (id in data.keys.toList()) {
            if (!account.canWrite(id)) continue
            val probe = Py.deepCopyObj(data.getValue(id))
            if (Entries.settle(probe, ::arrived) > 0) {
                change(id) { d -> Entries.settle(d, ::arrived) }
                changed += id
            }
        }
        changed
    }

    // ------------------------------------------------------------------ logging out (6.0.1)
    /**
     * The account leaves this phone, unless something is only here (looked at
     * once more, in one step with the removal: false, and nothing happened).
     * ``anyway``: the user was told what would be lost ([OnlyHere]).
     */
    fun leave(anyway: Boolean): Boolean = account.onDisk {
        if (!anyway && (account.namesDamaged || Unsynced.of(this).isNotEmpty())) return@onDisk false
        account.remove()
        true
    }

    // ------------------------------------------------------------------ Sync
    class SyncReport {
        val changes = mutableListOf<String>()
        val readOnly = mutableListOf<String>()
        val tooNew = mutableListOf<String>()
        val leftForLater = mutableListOf<String>()
        var vaultList: AccountSync.VaultChanges? = null
        /** The vaults that got a new, post-quantum key by themselves (owner decision U). */
        val upgraded = mutableListOf<String>()
        /** The vaults whose new key waits until the user has checked their members. */
        val toCheck = mutableListOf<String>()
        /** The vaults this sync left alone because of an error of their own; the others were synced. */
        val failed = mutableListOf<AccountSync.FailedVault>()
    }

    /**
     * One press of Sync (the PC's account_sync_ui.run_sync): log in once,
     * make the list of vaults the same here and there, then sync each vault.
     * When one has conflicts, ``decide(vault name, result)`` is asked for a
     * choice per conflict id (Merge.KEEP_*), or null to leave that vault for
     * the next Sync. A vault with an error of its own goes into
     * [SyncReport.failed] and the others go on; no answer from the server or
     * a refused login ends the sync.
     * Runs on a worker thread; ``decide`` may wait for the user, who may go on
     * working meanwhile. One at a time ([Account.atServer]).
     * ``registerAgain``: as for [AccountSync.loggedIn].
     */
    fun sync(server: AccountServer? = null, registerAgain: Boolean = false,
             decide: (String, Merge.Result) -> Map<String, String>?): SyncReport = account.atServer {
        // One login and one server object (its HTTP client keeps connections
        // for the next request) carry the whole sync; ``server``, when given,
        // is that object (a test's).
        val report = SyncReport()
        val server = AccountSync.loggedIn(account, server, registerAgain)
        try {
            val changes = AccountSync.reconcileVaults(account, server, keepGoing = true)
            report.vaultList = changes
            report.failed += changes.failed
            // A vault that failed is left alone to the end of this sync: nothing is sent under a key not trusted.
            fun syncable() = AccountSync.syncableVaults(account, server).filter { id -> report.failed.none { it.id == id } }
            val queue = syncable().toMutableList()
            load()
            var movesDone = false
            while (true) {
                if (queue.isEmpty() && !movesDone) {
                    movesDone = true
                    queue += finishMoves().filter { it in syncable() }
                }
                val id = queue.removeFirstOrNull() ?: break
                syncOne(server, id, decide, report)
            }
            upgrade(server, report)
        } finally {
            server.logout()
        }
        report
    }

    /**
     * Owner decision U (SecretSpace 5.0): the vaults this account owns whose
     * key is not post-quantum for every member yet get a new one by
     * themselves, once every member has post-quantum keys
     * (AccountSync.upgradeVaults). Once per sync, after everything else; the
     * sync summary says which (the PC's account_sync_ui._upgrade_step).
     */
    private fun upgrade(server: AccountServer, report: SyncReport) {
        val waiting = account.vaultIds().filter {
            it != account.personalId && it in data && account.vaultRole(it) == AccountStore.ROLE_OWNER &&
                account.vaultRecord(it).flag("on_server") && !account.vaultRecord(it).flag("gone_from_server") &&
                report.failed.none { failed -> failed.id == it }
        }
        if (waiting.isEmpty()) return
        val taken = waiting.mapNotNull { id -> data[id]?.let { id to it } }.toMap()
        val done = try {
            // One the user changes meanwhile is left for the next sync.
            AccountSync.upgradeVaults(account, server, taken) { id, merged -> replace(id, taken.getValue(id), merged) }
        } catch (e: SyncError) {
            return                                      // never stops a sync; the next one tries again
        }
        for (id in done.keys) report.upgraded += account.vaultFile(id).name
        report.toCheck += waiting.filter { account.vaultRecord(it).flag("check_members") }.map { account.vaultFile(it).name }
    }

    /** An answer the user gave in this sync, to use again if the vault has to be done once more. */
    private class Answered(val conflict: Merge.Conflict, val choice: String) {
        private fun plain(entry: Obj?) = entry?.let { Merge.content(it) }
        fun fits(c: Merge.Conflict) = plain(c.local) == plain(conflict.local) && plain(c.remote) == plain(conflict.remote)
    }

    private fun syncOne(server: AccountServer, id: String, decide: (String, Merge.Result) -> Map<String, String>?,
                        report: SyncReport) {
        val session = VaultSync(account, server, id)
        val name = session.file.name
        var moved = false
        val answered = mutableMapOf<String, Answered>()
        fun answers(result: Merge.Result): Map<String, String>? {
            val known = result.conflicts.mapNotNull { c -> answered[c.id]?.takeIf { it.fits(c) }?.let { c.id to it.choice } }.toMap()
            if (known.size == result.conflicts.size) return known
            val choices = decide(name, result) ?: return null
            for (c in result.conflicts) answered[c.id] = Answered(c, choices[c.id] ?: Merge.DEFAULT_RESOLUTION)
            return choices
        }
        fun once() {
            val local = data[id] ?: throw SyncError("The vault on this phone cannot be read. Nothing was changed.")
            val result = session.prepare(local)
            if (!session.hasWork()) return session.agree(local)
            val choices = if (result.conflicts.isEmpty()) null else answers(result) ?: run {
                report.leftForLater += name
                return
            }
            session.commit(local, choices) { merged -> replace(id, local, merged) }
            if (result.pulled > 0 || result.conflicts.isNotEmpty()) report.changes += "$name: ${result.summary()}"
            if (!account.canWrite(id) && result.needsPush) report.readOnly += name
        }
        try {
            while (true) {
                try {
                    return untilUnchanged(::once)
                } catch (e: Conflict409) {
                    if (moved) throw e
                    moved = true                        // the server moved on: merge again
                }
            }
        } catch (e: NeedsNewerApp) {
            report.tooNew += name
        } catch (e: SyncError) {
            if (e.endsSync) throw e
            report.failed += AccountSync.FailedVault(id, name, e.message ?: "")
        }
    }
}
