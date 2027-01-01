package secretspace.core

import secretspace.core.Disk.int
import secretspace.core.Disk.long
import secretspace.core.Py.asObj
import java.net.URI
import secretspace.core.AccountCrypto as ac

/** What makes two addresses the same server (the PC's sync_client). */
object Servers {
    /** Host, port and path -- not the scheme: one port is one listening program. */
    fun identity(url: String?): Triple<String, Int?, String> {
        val text = (url ?: "").trim()
        val uri = try { URI(text) } catch (e: Exception) { return Triple("", null, "") }
        val scheme = (uri.scheme ?: "").lowercase()
        // URI knows no host with "_" or other than plain letters in it, and then no port either; the connection does.
        val there = if (uri.host == null) try { uri.toURL() } catch (e: Exception) { null } else null
        val host = (uri.host ?: there?.host ?: "").lowercase().removePrefix("[").removeSuffix("]")
        val given = there?.port ?: uri.port
        val port = if (given in 0..65535) given else mapOf("http" to 80, "https" to 443)[scheme]
        return Triple(host, port, (uri.rawPath ?: "").trimEnd('/'))
    }

    /** A server by [identity], as "logins_known" lists it: ``[host]:port/path`` (the PC's accounts._server_name). */
    fun name(url: String): String = identity(url).let { (host, port, path) -> "[$host]:$port$path" }

    fun same(a: String?, b: String?): Boolean =
        !a.isNullOrEmpty() && !b.isNullOrEmpty() && identity(a) == identity(b)

    /**
     * Whether ``base`` describes the copy now on the server at ``url``: agreed
     * with this same address, and the server not gone back to an earlier
     * revision. A base with no origin (from before origins) is trusted.
     */
    fun baseMatches(base: Map<String, Any?>?, url: String, revision: Int): Boolean {
        val origin = asObj(base?.get(Disk.BASE_ORIGIN_KEY))
        if (origin.isNullOrEmpty()) return true
        val there = origin["url"]
        if (Py.truthy(there) && !same(Py.str(there), url)) return false
        val agreed = when (val r = origin["revision"] ?: 0L) {
            is Long -> r
            is String -> r.trim().toLongOrNull() ?: return true
            is Boolean -> if (r) 1L else 0L
            is Double -> r.toLong()
            else -> return true
        }
        return revision >= agreed
    }
}

/**
 * One sync of one vault of an account, in two halves either side of the
 * user (the PC's account_sync.AccountSync): [prepare] pulls and merges,
 * [commit] folds in the user's choices, saves, pushes and records the base.
 */
class VaultSync(val account: Account, var server: AccountServer? = null, vaultId: String? = null) {
    val file: VaultFile = account.vaultFile(vaultId)
    var revision = 0
        private set
    var result: Merge.Result? = null
        private set
    var firstPush = false
        private set
    var baseIgnored = false
        private set
    /** Set by [prepare] when the vault was in step and not downloaded. */
    var skipped = false
        private set
    private var fingerprint: String? = null
    /** The server's copy and this phone's base, as [prepare] had them. */
    private var remoteCopy: Obj? = null
    private var baseHere: Obj? = null
    private var remoteLog: List<Obj> = emptyList()
    private var logIn = false
    private var logOut = false
    private var reformat = false
    // Post-quantum seals on the log (DESIGN-PQC.md §13, step 2b).
    private var remoteSeals: List<Obj> = emptyList()
    private var sealsIn = false
    private var sealsOut = false
    private var sealDue = false

    companion object {
        /** A cheap hash of a vault's entries, to notice edits made while a sync was open. */
        fun fingerprint(data: Map<String, Any?>?): String =
            Entries.sha256Hex(Py.dumps(data?.get("accounts") ?: mutableListOf<Any?>(), sortKeys = true))
    }

    fun prepare(local: Obj): Merge.Result {
        // A server handed in is the sync's logged-in session: used as it is
        // (it logs in again by itself if the session expired). Logging in once
        // per vault cost a health check, a login (the server's Argon2) and a
        // session left open on the server for each.
        val session = server ?: AccountSync.loggedIn(account).also { server = it }
        skipped = false
        val inStep = unchanged(local, session)
        if (inStep != null) {
            // Nothing moved on either side since the last sync: the server
            // holds the base, so the merge runs against the base instead of a
            // download of the same thing. Only when that leaves nothing to do
            // is the download skipped; otherwise it runs as always.
            val (agreedRevision, agreed) = inStep
            reformat = false
            val merged = merge(local, agreedRevision, Py.deepCopyObj(agreed), agreed, session)
            if (!hasWork()) {
                skipped = true
                return merged
            }
        }
        val stored = session.getVault(file.hex)
        val blob = stored.blob
        var remote: Obj? = null
        reformat = false
        if (blob != null) {
            remote = try {
                file.decrypt(blob)
            } catch (e: Exception) {
                if (e !is CryptoError && e !is IllegalArgumentException) throw e
                throw SyncError("The vault on the server cannot be read: ${e.message}")
            }
            reformat = ac.vaultHeader(blob).format < file.fmt.number
        }
        return merge(local, stored.revision, remote, if (blob != null) file.loadBase() else null, session)
    }

    /**
     * (revision, base) when this vault need not be downloaded: /v2/me (this
     * session's) lists it at the revision this phone last agreed with this
     * same server, under the key generation held here and the member count
     * known here, and the vault here is exactly that agreed state (the base).
     * Else null -- and the vault is downloaded as before. A base whose origin
     * carries anything but its address and revision (the PC marks a base its
     * account conversion rewrote) is never trusted for this.
     */
    internal fun unchanged(local: Obj, session: AccountServer): Pair<Int, Obj>? {
        val there = session.listed(file.hex) ?: return null
        val revision = there.int("revision") ?: return null
        val generation = there.long("key_generation") ?: 0L
        val held: Long
        if (file.personal) {
            held = generation
        } else {
            val record = account.vaultRecord(file.hex)
            held = record.long("key_generation") ?: 0L
            fun orOne(n: Int?) = if (n == null || n == 0) 1 else n
            if (orOne(there.int("members")) != orOne(record.int("members"))) return null
        }
        if (revision <= 0 || generation != held || generation != file.generation) return null
        val base = file.loadBase() ?: return null
        val origin = asObj(base[Disk.BASE_ORIGIN_KEY]) ?: return null
        val url = origin["url"] as? String
        if (origin.keys != setOf("url", "revision") || url.isNullOrEmpty() || !Servers.same(url, session.url) ||
            (origin["revision"] as? Long) != revision.toLong()
        ) return null
        val agreed = base.toMutableMap()
        agreed.remove(Disk.BASE_ORIGIN_KEY)
        if (Py.dumps(agreed, sortKeys = true) != Py.dumps(local, sortKeys = true)) return null
        return revision to agreed
    }

    /** prepare() from the server's copy (``remote``, null when the server has none) and the base loaded for it. */
    private fun merge(local: Obj, revision: Int, remoteGiven: Obj?, loaded: Obj?, session: AccountServer): Merge.Result {
        val blobThere = remoteGiven != null
        this.revision = revision
        remoteCopy = remoteGiven
        baseHere = loaded
        fingerprint = fingerprint(local)
        firstPush = !blobThere
        val remote = remoteGiven ?: Entries.emptyVault()
        // The rules for the base: none when the server is empty, and none if it was agreed elsewhere.
        baseIgnored = false
        var base: Obj? = if (blobThere) loaded else null
        if (base != null && !Servers.baseMatches(base, session.url, revision)) {
            base = null
            baseIgnored = true
        }
        val merged = Merge.mergeVaults(base, local, remote)
        result = merged
        remoteLog = Changelog.linesOf(remote)
        val here = Changelog.linesOf(local).map { it["id"] }.toSet()
        val there = remoteLog.map { it["id"] }.toSet()
        val union = Changelog.merge(Changelog.linesOf(local), remoteLog).map { it["id"] }.toSet()
        logIn = union != here
        logOut = union != there && blobThere
        prepareSeals(local, remote, blobThere)
        if (Entries.tooNew(remote) || Entries.tooNew(local)) {
            // Only taken, as it is. With changes of this phone's own it is left alone.
            sealDue = false
            if (merged.needsPush || firstPush || logOut || sealsOut) throw NeedsNewerApp(
                "“${file.name}” was changed by a newer SecretSpace, and this phone has changes of its own in " +
                    "it. They stay on this phone: update SecretSpace, then sync again.",
            )
            reformat = false
        }
        return merged
    }

    /**
     * The log's post-quantum seals (DESIGN-PQC.md §13): which side lacks some,
     * and whether this account owes one. Seals are made HERE, at sync, not at
     * each save (Changelog.record): one sync is one batch, so an author adds
     * at most one seal (about 4.4 KB) per sync however many saves came before
     * it -- and every way lines are written is covered by this one place.
     */
    private fun prepareSeals(local: Obj, remote: Obj, onServer: Boolean) {
        val log = Changelog.merge(Changelog.linesOf(local), remoteLog)
        remoteSeals = Changelog.sealsOf(remote)
        val localSeals = Changelog.sealsOf(local)
        val found = Changelog.mergeSeals(localSeals, remoteSeals, log = log).map { Changelog.sealKey(it) }.toSet()
        sealsIn = (found - localSeals.map { Changelog.sealKey(it) }.toSet()).isNotEmpty()
        sealsOut = onServer && (found - remoteSeals.map { Changelog.sealKey(it) }.toSet()).isNotEmpty()
        sealDue = false
        if (file.canWrite && account.pqReady) {
            sealDue = try {
                Changelog.unsealed(account.keyset, file.hex, account.username, log, Changelog.mergeSeals(
                    localSeals, remoteSeals, log = log)).isNotEmpty()
            } catch (e: Exception) {
                false                                   // a seal is worth less than the sync
            }
        }
    }

    /** Put the merged seals into ``merged``, with this account's new one when it owes one. Returns whether a seal was made. */
    private fun seal(local: Obj, merged: Obj, log: List<Obj>): Boolean {
        var seals = Changelog.mergeSeals(Changelog.sealsOf(local), remoteSeals, log = log)
        var made: Obj? = null
        if (sealDue && account.pqReady) {
            made = try {
                Changelog.makeSeal(account.keyset, file.hex, account.username, log, seals)
            } catch (e: Exception) {
                null                                    // never stops a sync; the next one tries again
            }
            if (made != null) seals = Changelog.mergeSeals(seals, listOf(made), log = log)
        }
        if (seals.isNotEmpty() || Changelog.SEALS_KEY in merged) merged[Changelog.SEALS_KEY] = seals.toMutableList<Any?>()
        return made != null
    }

    fun hasWork(): Boolean {
        val r = result ?: return false
        return r.changed || baseIgnored || firstPush || logIn || sealsIn ||
            ((logOut || reformat || sealsOut || sealDue) && file.canWrite)
    }

    /**
     * Nothing to do ([hasWork]), but this phone's note of what was agreed is
     * older: a sync broke off after it had sent, or another device made the
     * same change. The note is made anew, or the vault would look unsynced
     * ([Unsynced]) for ever.
     */
    fun agree(local: Obj) {
        if (skipped || firstPush || logOut || sealsOut || reformat) return
        val base = baseHere?.let { LinkedHashMap(it).apply { remove(Disk.BASE_ORIGIN_KEY) } }
        if (base != null && Py.dumps(base, sortKeys = true) == Py.dumps(local, sortKeys = true)) return
        account.onDisk { file.saveBase(local, baseOrigin(server!!.url, revision)) }
    }

    /**
     * ``save`` writes the merge on this phone, in one step with the check that
     * the vault is still ``local``: [ChangedMeanwhile] if not, and nothing was
     * sent or written.
     */
    fun commit(local: Obj, choices: Map<String, String>? = null,
               save: (Obj) -> Unit = { merged -> account.onDisk { file.save(merged) } }): Obj {
        val r = result ?: throw SyncError("Nothing prepared to commit.")
        if (fingerprint(local) != fingerprint) throw SyncError(
            "The vault changed while the sync was open. Press Sync again to merge the newer version.",
        )
        val merged = Entries.validateVault(Merge.mergedVault(local, Merge.resolve(r, choices), r.extra))
        val log = Changelog.merge(Changelog.linesOf(local), remoteLog)
        if (log.isNotEmpty() || Changelog.CHANGES_KEY in merged) merged[Changelog.CHANGES_KEY] = log.toMutableList<Any?>()
        val sealed = seal(local, merged, log)
        // Saved here first, then pushed: if the network fails in between, this
        // phone holds the merge and the next sync pushes it.
        save(merged)
        if ((r.needsPush || firstPush || logOut || reformat || sealsOut || sealed) && file.canWrite) {
            // The user's answers are in it, so what they were asked about is settled, also if the push fails now:
            // the server's copy is the common ancestor from here on.
            if (r.conflicts.isNotEmpty()) remoteCopy?.let { there ->
                account.onDisk { file.saveBase(there, baseOrigin(server!!.url, revision)) }
            }
            revision = server!!.putVault(file.hex, file.encryptForServer(merged), revision)
        }
        // What a reader has of their own, from before they were one, never got to the server: the base must not say
        // so, or a log out would lose it without a word.
        val agreed = if (!file.canWrite && (r.needsPush || logOut)) remoteCopy ?: merged else merged
        account.onDisk { file.saveBase(agreed, baseOrigin(server!!.url, revision)) }
        return merged
    }

    fun close() {
        server?.logout()
    }
}
