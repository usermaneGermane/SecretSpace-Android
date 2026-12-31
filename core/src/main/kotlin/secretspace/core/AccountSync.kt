package secretspace.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import secretspace.core.Disk.flag
import secretspace.core.Disk.int
import secretspace.core.Disk.long
import secretspace.core.Disk.obj
import secretspace.core.Disk.text
import secretspace.core.AccountCrypto as ac

/**
 * An account and its server: signing in, whose vault keys to trust, and
 * the account's list of vaults made the same here and there (the PC's
 * account_sync.py). Merging a vault's entries is stage 3.
 */
object AccountSync {
    /** What sharing with an account that has no post-quantum keys says (5.0, DESIGN-PQC.md §14 item 7). */
    const val NO_PQ_KEYS = "“{name}” has no post-quantum keys yet, and SecretSpace 5.0 shares vaults only " +
        "post-quantum. Ask {name} to update SecretSpace to 5.0 and sync once, then try again."

    fun noPqKeys(name: String): String = NO_PQ_KEYS.replace("{name}", name)

    // ------------------------------------------------------------------ whose key is this?
    /** json.dumps(..., ensure_ascii=True) of one string, as the PC writes it. */
    internal fun pyString(text: String): String = buildString {
        append('"')
        for (c in text) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c == '\b' -> append("\\b")
            c == '\u000c' -> append("\\f")
            c.code < 0x20 || c.code > 0x7e -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }

    /**
     * What the signature on a wrapped key covers: which vault, which key
     * generation, for whom, the wrapped key itself, and who vouches.
     */
    fun keyMessage(vaultHex: String, generation: Long, member: String, wrappedKey: String, signer: String): ByteArray {
        val label = String(ac.wrapFormat(wrappedKey).label("vault key"), Charsets.US_ASCII)
        val digest = ac.sha256(wrappedKey.toByteArray(Charsets.US_ASCII)).toHex()
        return ("[" + listOf(pyString(label), pyString(vaultHex), generation.toString(), pyString(member),
            pyString(digest), pyString(signer)).joinToString(",") + "]").toByteArray(Charsets.US_ASCII)
    }

    fun signKey(account: Account, vaultHex: String, generation: Long, member: String, wrappedKey: String): String =
        ac.sign(account.keyset, keyMessage(vaultHex, generation, member, wrappedKey, account.username))

    /**
     * Does this device add ``key_sig_pq`` to the keys it signs? Always from
     * 5.0 (DESIGN-PQC.md §14 item 2): the server (pq-only) refuses a wrapped
     * key without one.
     */
    @Suppress("UNUSED_PARAMETER")
    fun signsPq(account: Account, server: AccountServer): Boolean = account.pqReady

    /**
     * The ML-DSA-65 signature over the SAME key message as [signKey], or ""
     * when this device does not write one ([signsPq]).
     */
    fun signKeyPq(account: Account, server: AccountServer, vaultHex: String, generation: Long, member: String,
                  wrappedKey: String): String {
        if (!signsPq(account, server)) return ""
        return ac.signPq(account.keyset, keyMessage(vaultHex, generation, member, wrappedKey, account.username))
    }

    /**
     * The signer's checked ML-DSA key for a ``key_sig_pq``, or null; and the
     * contact keys to remember once the vault key is taken, or null.
     */
    private fun signerMldsa(account: Account, server: AccountServer, signer: String, seen: Account.Contact?,
                            looked: ContactKeys?): Pair<ByteArray?, ContactKeys?> {
        if (signer == account.username) return ac.mldsaPublicOf(account.keyset) to null
        if (looked != null) return looked.mldsaPublic to null          // first sight: just looked up
        if (seen?.mldsaPublic != null) return seen.mldsaPublic to null
        // Known before they turned post-quantum on: their PQ keys now, checked against the signing key this
        // device already has (as in step 1).
        val keys = lookupContact(account, server, signer)
        if (keys.status != "known" || keys.mldsaPublic == null) return null to null
        return keys.mldsaPublic to keys
    }

    /**
     * Take the vault key the server lists (``there``, one vault of /v2/me)
     * or raise [KeyNotTrusted]. Returns who signed it. For a vault this
     * device does not have yet (``heldFrom`` null) the signer may be anyone,
     * remembered on first sight; for one it has, the signer must be whoever
     * signed the key held now, or someone whose fingerprint was compared.
     *
     * Post-quantum (DESIGN-PQC.md §14 item 3, 5.0): when the signer's PQ keys
     * are known here, ``key_sig_pq`` is REQUIRED and must verify with the
     * signer's checked ML-DSA key, or the key is refused. Known means:
     *
     * - this account's own, once this device has seen them on the server
     *   (``ownPqKnown``; default [Account.pqKeysSeen], as it was before this
     *   sync published anything; it never goes back, so a server that hides
     *   the keys later cannot reopen the window): the device that published
     *   them back-filled every copy this account signed in that same sync;
     * - a contact's stored (pinned) PQ keys, or the checked ones just looked
     *   up for a signer seen for the first time.
     *
     * A key without ``key_sig_pq`` from a signer whose PQ keys are not known
     * here is taken on Ed25519 alone: the back-fill window, closed by the
     * signer's next sync (back-fill runs at every sync). A ``key_sig_pq`` that
     * is there is always checked, as in step 2a.
     */
    fun checkKey(account: Account, server: AccountServer, there: JsonObject, name: String,
                 heldFrom: String? = null, ownPqKnown: Boolean? = null): String {
        val signer = there.text("key_signer") ?: ""
        val sig = there.text("key_sig") ?: ""
        val wrapped = there.text("wrapped_key") ?: ""
        if (sig.isEmpty() || signer.isEmpty()) throw KeyNotTrusted(
            "The server's key for the vault “$name” has no signature (it was put there by an older " +
                "SecretSpace). Sync once from a device that already has this vault, or ask its owner to " +
                "change the vault's key (Members → Change key). Nothing was changed.",
        )
        val pqSig = there.text("key_sig_pq") ?: ""
        var seen: Account.Contact? = null
        var looked: ContactKeys? = null
        val key: ByteArray = if (signer == account.username) {
            ac.signingKeyOf(account.keyset)
        } else {
            seen = account.contact(signer)
            val newVault = heldFrom == null
            if (seen != null && (newVault || seen.verified || signer == heldFrom)) {
                seen.signingKey
            } else if (seen == null && newVault) {
                // Remembered only once the key checks out (below).
                looked = lookupContact(account, server, signer)
                looked.signingKey
            } else {
                throw KeyNotTrusted(
                    "The server offers a new key for the vault “$name”, signed by “$signer”, whose " +
                        "fingerprint was never checked on this phone. Nothing was changed. If $signer is an " +
                        "owner of this vault, compare fingerprints with them (Vaults → Members → Check), " +
                        "then sync again.",
                )
            }
        }
        val message = keyMessage(there.text("id") ?: "", there.long("key_generation") ?: 0L, account.username,
            wrapped, signer)
        if (!ac.verify(key, message, sig)) throw KeyNotTrusted(
            "The key the server offers for the vault “$name” is not signed by “$signer” as it claims. " +
                "Nothing was changed, and nothing of this vault was sent. If this keeps happening, do not " +
                "trust this server with that vault.",
        )
        var noted: ContactKeys? = null
        if (pqSig.isEmpty()) {
            val known = if (signer == account.username) ownPqKnown ?: account.pqKeysSeen
            else (looked?.mldsaPublic ?: seen?.mldsaPublic) != null
            if (known) throw KeyNotTrusted(
                "The key the server offers for the vault “$name” has no post-quantum signature, though " +
                    "“$signer” has post-quantum keys and SecretSpace 5.0 requires it. Nothing was changed, and " +
                    "nothing of this vault was sent. $signer adds it with their next sync; sync again after that.",
            )
        } else {
            val (mldsa, toNote) = signerMldsa(account, server, signer, seen, looked)
            noted = toNote
            if (mldsa == null) throw KeyNotTrusted(
                "The key the server offers for the vault “$name” carries a post-quantum signature by " +
                    "“$signer”, but this phone cannot check $signer's post-quantum keys. Nothing was changed, " +
                    "and nothing of this vault was sent.",
            )
            if (!ac.verifyPq(mldsa, message, pqSig)) throw KeyNotTrusted(
                "The post-quantum signature on the key the server offers for the vault “$name” is not by " +
                    "“$signer” as it claims. Nothing was changed, and nothing of this vault was sent. If this " +
                    "keeps happening, do not trust this server with that vault.",
            )
        }
        looked?.let { trustContact(account, it, false) }
        noted?.let { notePqKeys(account, it) }
        return signer
    }

    /**
     * Back-fill (step 2a; every sync from 5.0): the copies of a vault key
     * that this account signed with Ed25519 before it had post-quantum keys
     * get their ``key_sig_pq`` now, so existing vaults gain it without a new
     * key.
     *
     * - Its own copy (``there``, from /v2/me).
     * - Other members' copies it signed (an owner who shared or changed the
     *   key): a server with pq2 hands each such copy back to its signer in
     *   /members (``signed``), and to nobody else.
     *
     * Only what was just recomputed is signed: the key generation must be the
     * one this device holds, its own copy must be the key it holds, and the
     * Ed25519 signature on the server must be this account's over exactly the
     * recomputed key message -- a copy the server changed is never signed.
     * Returns whether any signature was sent.
     */
    fun backfillKeySigPq(account: Account, server: AccountServer, vaultId: String, there: JsonObject): Boolean {
        if (!signsPq(account, server)) return false
        val record = account.vaultRecord(vaultId)
        val held = record.long("key_generation") ?: 0L
        var sent = backfillOne(account, server, vaultId, held, account.username, there,
            there.text("key_signer") == account.username &&
                (there.text("wrapped_key") ?: "") == record.text("wrapped_key") &&
                (there.long("key_generation") ?: 0L) == held)
        if ((there.int("members") ?: 1) < 2) return sent         // nobody else holds a copy
        val listing = server.membersOnce(vaultId)
        if ((listing.long("key_generation") ?: 0L) != held) return sent    // changed meantime: next sync
        for (member in (listing["members"] as? JsonArray).orEmpty()) {
            val m = member as? JsonObject ?: continue
            val name = m.text("username") ?: ""
            val signed = m["signed"] as? JsonObject
            if (name.isEmpty() || name == account.username || signed == null) continue
            sent = backfillOne(account, server, vaultId, held, name, signed, true) || sent
        }
        return sent
    }

    /**
     * Sign ``member``'s copy (wrapped_key, key_sig, key_sig_pq) when it has no
     * PQ signature yet and its Ed25519 one is this account's over the key
     * message recomputed here.
     */
    private fun backfillOne(account: Account, server: AccountServer, vaultId: String, generation: Long,
                            member: String, copy: JsonObject, ours: Boolean): Boolean {
        val wrapped = copy.text("wrapped_key") ?: ""
        val keySig = copy.text("key_sig") ?: ""
        if (!ours || wrapped.isEmpty() || keySig.isEmpty() || !copy.text("key_sig_pq").isNullOrEmpty()) return false
        val message = try {
            keyMessage(vaultId, generation, member, wrapped, account.username)
        } catch (e: CryptoError) {
            return false                                    // not a wrapped key this version knows
        }
        if (!ac.verify(ac.signingKeyOf(account.keyset), message, keySig)) return false
        try {
            server.putKeySigPq(vaultId, member, ac.signPq(account.keyset, message))
        } catch (e: SyncError) {
            return false                                    // another device was first: it is there
        }
        return true
    }

    class ContactKeys(
        val username: String, val publicKey: ByteArray, val signingKey: ByteArray,
        val fingerprint: String, val status: String, val verified: Boolean,
        /** Post-quantum keys, only when both their signatures checked out; else null. */
        val mlkemPublic: ByteArray? = null, val mldsaPublic: ByteArray? = null,
        /** Said when the server's PQ keys did not check out (they were ignored), else "". */
        val pqWarning: String = "",
    ) {
        /** Is [fingerprint] version 2 (5.0: the PQ keys checked out and are in it)? */
        val fingerprintV2: Boolean get() = mlkemPublic != null && mldsaPublic != null
    }

    /** The name in a reply, as the server spells it: it must be the one asked for, in any letter case. */
    internal fun sameName(asked: String, reply: JsonObject): String {
        val name = reply.text("username")?.takeIf { it.isNotEmpty() } ?: asked
        if (name.lowercase() != asked.lowercase()) throw SyncError(
            "The server was asked for “$asked” and answered about “${name.take(64)}”. Nothing was changed. Do not " +
                "trust this server with shared vaults.",
        )
        return name
    }

    /**
     * Another account's keys from the server, set against what this device saw
     * before. The reply must be about the name asked for: a server that answers
     * "bob" with "bob2" and her keys would otherwise get past the keys
     * remembered for bob.
     */
    fun lookupContact(account: Account, server: AccountServer, username: String): ContactKeys {
        val reply = server.publicKeys(username)
        val name = sameName(username, reply)
        val public = try { ac.unb64(reply.text("public_key"), "key") } catch (e: CryptoError) { null }
        val signing = try { ac.unb64(reply.text("signing_key") ?: "", "key") } catch (e: CryptoError) { null }
        if (public == null || signing == null || public.size != 32) {
            throw SyncError("The server sent keys this version cannot use.")
        }
        if (signing.size != 32) throw SyncError(
            "“$name” has not used a SecretSpace version that can share vaults yet. Ask them to update and sync once.",
        )
        if (name.lowercase() == account.username.lowercase()) throw SyncError("That is your own account.")
        // Post-quantum keys (DESIGN-PQC.md §3): taken only when both signatures hold -- Ed25519 by the signing
        // key above, ML-DSA by the new key itself. A bad signature means no PQ keys, never trusted ones.
        var mlkem: ByteArray? = null
        var mldsa: ByteArray? = null
        var pqWarning = ""
        val pqFields = PQ_FIELDS.associateWith { reply.text(it) }
        if (pqFields.values.any { !it.isNullOrEmpty() }) {
            try {
                val (k, d) = ac.verifyPqKeys(signing, name, pqFields)
                mlkem = k
                mldsa = d
            } catch (e: CryptoError) {
                pqWarning = "The server's post-quantum keys for “$name” do not check out; they were ignored."
            }
        }
        val seen = account.contact(username)
        var status = "new"
        var verified = false
        if (seen != null) {
            var same = seen.publicKey.contentEquals(public) && seen.signingKey.contentEquals(signing)
            // PQ keys are set once: different ones, or none where there were some, is a change like the other
            // keys. (Some where there were none is the account turning post-quantum on.)
            if (seen.mlkemPublic != null &&
                (!seen.mlkemPublic.contentEquals(mlkem) || !seen.mldsaPublic.contentEquals(mldsa))
            ) same = false
            status = if (same) "known" else "changed"
            verified = same && seen.verified
        }
        // Version 2 (5.0) over the PQ keys too when they checked out; an account without them still has the first one.
        return ContactKeys(name, public, signing, ac.accountFingerprint(public, signing, mlkem, mldsa), status,
            verified, mlkem, mldsa, pqWarning)
    }

    private val PQ_FIELDS = listOf("mlkem_public", "mldsa_public", "pq_sig", "pq_sig_mldsa")

    fun trustContact(account: Account, keys: ContactKeys, verified: Boolean) =
        account.rememberContact(keys.username, keys.publicKey, keys.signingKey, verified, keys.mlkemPublic,
            keys.mldsaPublic)

    /** A known contact who has since published checked PQ keys: remember them, keeping whether the fingerprint was compared. */
    fun notePqKeys(account: Account, keys: ContactKeys) {
        val seen = account.contact(keys.username) ?: return
        if (keys.status == "known" && keys.mlkemPublic != null && seen.mlkemPublic == null) {
            trustContact(account, keys, seen.verified)
        }
    }

    // ------------------------------------------------------------------ who may get a vault's key
    // The server keeps the list of a vault's members, so it can add anybody to
    // it. A new key therefore goes only to the members this user gave access
    // to or confirmed FOR THAT VAULT on this phone (Account.confirmedMembers),
    // with the keys seen then. Being a known contact, or a member of another
    // vault, is not enough, and nothing the server says about a member (role,
    // wrap, format) changes that.
    private fun memberRows(listing: JsonObject): List<JsonObject> =
        (listing["members"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    private fun memberNames(listing: JsonObject): List<String> =
        memberRows(listing).mapNotNull { it.text("username")?.takeIf { n -> n.isNotEmpty() } }

    /** May the account behind ``keys`` ([lookupContact]) get this vault's key: confirmed for it, and still with the keys seen then? */
    fun isConfirmed(account: Account, vaultId: String, keys: ContactKeys): Boolean =
        keys.status == "known" && account.memberConfirmed(vaultId, keys.username)

    /** The user compared the fingerprint of ``keys`` and says this person belongs in this vault. */
    fun confirmMember(account: Account, vaultId: String, keys: ContactKeys) {
        if (!keys.fingerprintV2) throw SyncError(noPqKeys(keys.username))
        trustContact(account, keys, true)
        account.confirmMember(vaultId, keys.username, keys.fingerprint)
    }

    /** Another member of a vault, for "Check the members of this vault": ``keys``, or the ``problem`` why there are none. */
    class MemberToCheck(val username: String, val role: String, val keys: ContactKeys?, val problem: String,
                        val confirmed: Boolean)

    fun membersToCheck(account: Account, server: AccountServer, vaultId: String): List<MemberToCheck> =
        memberRows(server.members(vaultId)).mapNotNull { m ->
            val name = m.text("username")?.takeIf { it.isNotEmpty() && it != account.username } ?: return@mapNotNull null
            var keys: ContactKeys? = null
            var problem = ""
            try {
                val found = lookupContact(account, server, name)
                if (found.fingerprintV2) keys = found else problem = noPqKeys(name)
            } catch (e: SyncError) {
                if (e.endsSync) throw e
                problem = e.message ?: ""
            }
            MemberToCheck(name, m.text("role") ?: "", keys, problem, keys != null && isConfirmed(account, vaultId, keys))
        }

    // ------------------------------------------------------------------ post-quantum (DESIGN-PQC.md §14: always on)
    /**
     * The account's PQ keys onto its server, once: at the first sync of an
     * account that has none there (5.0: always, no switch). Notes whether the
     * server holds THIS account's PQ keys ([Account.pqPublished]). Returns that.
     */
    fun publishPqKeys(account: Account, server: AccountServer, me: JsonObject? = null): Boolean {
        if (!server.hasPq()) return false
        val ours = ac.b64(ac.mlkemPublicOf(account.keyset))
        val there = (me ?: server.me()).text("mlkem_public") ?: ""
        if (there.isNotEmpty()) {
            // Set before (by this or another device of the account).
            account.setPqPublished(there == ours)
            return account.pqPublished
        }
        try {
            server.putPqKeys(ac.signPqKeys(account.keyset, account.username))
        } catch (e: Conflict409) {
            // Another device of the account was first: they are the same keys.
            account.setPqPublished((server.me().text("mlkem_public") ?: "") == ours)
            return account.pqPublished
        }
        account.setPqPublished(true)
        return true
    }

    /**
     * ``key`` wrapped for ``name``: from 5.0 always the hybrid wrap
     * (DESIGN-PQC.md §14 item 2), which exists only in the current format.
     * A member without checked PQ keys gets nothing (SyncError), never a
     * classic wrap.
     */
    internal fun wrap(account: Account, key: ByteArray, vaultId: ByteArray, fmt: Format, name: String,
                     keys: ContactKeys? = null): String {
        if (fmt !== ac.NOW) throw SyncError(
            "This vault is still in the format of SecretSpace 3. It moves to the current one by itself at a sync " +
                "once every member has updated; try again after that.",
        )
        if (name == account.username) return account.wrapForSelf(key, vaultId, true, fmt)
        val them = keys ?: throw IllegalArgumentException("no keys for $name")
        val mlkem = them.mlkemPublic
        if (mlkem == null || them.mldsaPublic == null) throw SyncError(noPqKeys(name))
        return ac.wrapKeyPq(them.publicKey, mlkem, key, vaultId, name)
    }

    /**
     * A vault made here, about to go onto the server for the first time: its
     * key wrapped as a 5.0 server takes it (hybrid). The key has never left
     * this device, so wrapping it again is safe.
     */
    private fun ownWrapForServer(account: Account, vaultId: String, record: JsonObject): JsonObject {
        val file = account.vaultFile(vaultId)
        val wanted = file.fmt === ac.NOW && account.pqReady
        if ((ac.wrapKind(record.text("wrapped_key") ?: "") == "pq") == wanted) return record
        account.markVault(vaultId, "wrapped_key" to JsonPrimitive(account.wrapForSelf(file.vaultKey, file.id, wanted,
            file.fmt)))
        return account.vaultRecord(vaultId)
    }

    private fun noteWrapKinds(account: Account, vaultId: String, kinds: Map<String, String>, replace: Boolean = false) {
        val known = if (replace) linkedMapOf() else LinkedHashMap(account.vaultRecord(vaultId).obj("wrap_kinds").orEmpty())
        kinds.forEach { (k, v) -> known[k] = JsonPrimitive(v) }
        account.markVault(vaultId, "wrap_kinds" to JsonObject(known))
    }

    /**
     * "pq", "classic", or "" when not known. A server with pq1 says it for
     * every member in /members ("wrap", from the stored wrapped key's length);
     * an older one does not, and then only what this account holds itself and
     * what this device wrapped are known.
     */
    fun wrapKindOf(account: Account, vaultId: String, member: String, listed: JsonObject? = null): String {
        if (listed != null && "wrap" in listed) {
            val found = (listed["wrap"] as? JsonPrimitive)?.contentOrNull ?: ""
            return if (found == "pq" || found == "classic") found else ""
        }
        val record = account.vaultRecord(vaultId)
        val held = record.text("wrapped_key")
        if (member == account.username && !held.isNullOrEmpty()) return ac.wrapKind(held)
        return record.obj("wrap_kinds")?.text(member) ?: ""
    }

    /** What [upgradeState] says of a vault: a new key by itself is not needed or not possible yet; the user has to check the members first; now. */
    enum class Upgrade { NO, CHECK, NOW }

    /**
     * Owner decision U (DESIGN-PQC.md §14 item 5): does this vault get a new,
     * post-quantum key at this sync? It is one this account owns (not the
     * personal one, whose key lives in the keyset), on the server, whose
     * copies are not all "pq" as the server lists them ("wrap"), and every
     * member -- this account included -- has checked PQ keys and an account
     * in the current format.
     *
     * Nobody is asked about a key change that happens by itself, so it needs
     * every other member to be confirmed for this vault on this phone
     * ([isConfirmed]), or it does not happen: [Upgrade.CHECK].
     */
    fun upgradeState(account: Account, server: AccountServer, vaultId: String): Upgrade {
        val record = account.vaultRecord(vaultId)
        if (vaultId == account.personalId || account.vaultRole(vaultId) != AccountStore.ROLE_OWNER ||
            !record.flag("on_server") || record.flag("gone_from_server") || !account.pqReady
        ) return Upgrade.NO
        val listing = server.membersOnce(vaultId)
        val listed = memberRows(listing)
        if (listed.isEmpty() || !membersConverted(listing)) return Upgrade.NO
        if (account.vaultFormat(vaultId) === ac.NOW &&
            listed.all { wrapKindOf(account, vaultId, it.text("username") ?: "", it) == "pq" }) return Upgrade.NO
        var state = Upgrade.NOW
        for (name in memberNames(listing)) {
            if (name == account.username) continue
            val keys = try {
                lookupContact(account, server, name)
            } catch (e: SyncError) {
                return Upgrade.NO
            }
            if (keys.mlkemPublic == null) return Upgrade.NO
            if (!isConfirmed(account, vaultId, keys)) state = Upgrade.CHECK
        }
        return state
    }

    fun pqUpgradeDue(account: Account, server: AccountServer, vaultId: String): Boolean =
        upgradeState(account, server, vaultId) == Upgrade.NOW

    /** [upgradeState], and the mark "Check the members of this vault" on the vault while that is what it waits for. */
    private fun newKeyByItself(account: Account, server: AccountServer, vaultId: String): Boolean {
        val state = upgradeState(account, server, vaultId)
        val waits = state == Upgrade.CHECK
        if (account.vaultRecord(vaultId).flag("check_members") != waits) account.markVault(vaultId, "check_members" to yes(waits))
        return state == Upgrade.NOW
    }

    /**
     * Owner decision U: at sync, every vault this account owns whose key is
     * not yet post-quantum for every member gets a new one by itself, once
     * every member has PQ keys -- the existing rotate ([changeKey], nobody
     * removed), which writes only hybrid wraps. At most once per vault per
     * sync: the caller runs this once, after the vaults are synced.
     *
     * ``local`` maps vault id to its data here. Returns {vault id: its data
     * afterwards} for the vaults upgraded. A vault that cannot be upgraded
     * yet (a member without PQ keys, a sync decision pending, a key changed
     * on another device meanwhile) is left for a later sync; nothing here is
     * an error the user must act on. One with a member who is not confirmed
     * here is marked for the user (``check_members``). ``save``: as for [changeKey].
     */
    fun upgradeVaults(account: Account, server: AccountServer, local: Map<String, Obj>,
                      save: ((String, Obj) -> Unit)? = null): Map<String, Obj> {
        val done = linkedMapOf<String, Obj>()
        for (vaultId in account.vaultIds()) {
            if (vaultId == account.personalId || vaultId !in local) continue
            try {
                if (!newKeyByItself(account, server, vaultId)) continue
                done[vaultId] = changeKey(account, server, vaultId, local.getValue(vaultId),
                    save = save?.let { write -> { merged -> write(vaultId, merged) } })
            } catch (e: SyncError) {
                continue
            } catch (e: CryptoError) {
                continue
            }
        }
        return done
    }

    // ------------------------------------------------------------------ sessions
    fun serverFor(account: Account): AccountServer {
        val found = account.server ?: throw SyncError(
            "This account is not on a sync server yet. Sign in from a server first.",
        )
        return AccountServer(found.text("url")!!, found.text("ca_file") ?: "")
    }

    /**
     * An account from before 6.0, just logged in: hand in the public key of its
     * login, after which the session is a full one.
     */
    private fun enrol(server: AccountServer, username: String, keyset: Map<String, String>, loginKey: ByteArray,
                      loginSeed: ByteArray) {
        try {
            server.putLoginKey(username, keyset, loginSeed)
        } catch (e: Conflict409) {
            // Another device was quicker, with the login of another password: then
            // this one fails now, as it should. Else the server is in step.
            server.logout()
            if (server.login(username, loginKey, loginSeed)) throw e
        }
    }

    /**
     * Log in, and hand in the login's public key where the server has none: an
     * account from before 6.0, at the first login of its first device. A server
     * that had it before is refused ([LoginForgotten]) unless the user said to
     * ``registerAgain``.
     */
    private fun logIn(server: AccountServer, account: Account, registerAgain: Boolean) {
        val login = account.loginKey
        val seed = account.loginSeed
        if (login == null || seed == null) throw SyncError("Lock and unlock the account once, then sync.")
        if (!server.login(account.username, login, seed)) return
        if (account.loginKnown(server.url) && !registerAgain) {
            server.logout()
            throw LoginForgotten()
        }
        try {
            enrol(server, account.username, account.keyset, login, seed)
        } catch (e: SyncError) {
            server.logout()                             // a session that can do next to nothing is not left behind
            throw e
        }
    }

    /** A server session for an open account. ``registerAgain``: the user confirmed what [LoginForgotten] asks about. */
    fun loggedIn(account: Account, server: AccountServer? = null, registerAgain: Boolean = false): AccountServer {
        account.requireNames()                         // no known contacts to check anyone's keys against
        val session = server ?: serverFor(account)
        if (account.loginKey == null || account.loginSeed == null) {
            throw SyncError("Lock and unlock the account once, then sync.")
        }
        session.checkApi()
        account.serverVersion = session.version
        // It logs itself in again, once, when the session ends half-way
        // (AccountServer.relogin), so one sync is one login however many
        // vaults it covers. A yes to registerAgain counts for the first one only.
        fun again(registerAgain: Boolean) {
            try {
                logIn(session, account, registerAgain)
            } catch (e: LoginFailed) {
                throw LoginFailed(
                    "The server did not accept this account's login. If the master password was changed on " +
                        "another device, lock SecretSpace, enter the new password and choose “Changed it on another device?”.",
                )
            }
            account.noteLoginKnown(session.url)
        }
        again(registerAgain)
        session.relogin = { again(false) }
        return session
    }

    // ------------------------------------------------------------------ an account made here goes on a server
    /** POST /v2/accounts with the server's token as the sign-up code; refusals in words. */
    internal fun signUp(server: AccountServer, code: String, username: String, body: JsonObject) {
        try {
            server.token = code
            server.request("POST", "/v2/accounts", body)
        } catch (e: Conflict409) {
            throw SyncError("The server already has an account called “$username” with another master " +
                "password or Secret Key — or it is someone else's. Nothing was changed.")
        } catch (e: LoginFailed) {
            throw LoginFailed("The server did not accept that sign-up code.")
        } finally {
            server.token = ""
        }
    }

    /** The logged-in account's personal vault must be this one, or it is another account of that name. */
    internal fun checkPersonalVault(server: AccountServer, username: String, vaultHex: String) {
        if (server.me().text("personal_vault") != vaultHex) throw SyncError(
            "The server's account “$username” has a different personal vault: it is another account " +
                "with the same name. Nothing was changed.",
        )
    }

    /**
     * Put ``account`` -- one on this phone only -- on the server at ``url``
     * and remember it (the PC's account_sync.connect). If the server has the
     * account already (put there from another device) the login simply
     * works; otherwise it is made there with the server's token as the
     * sign-up code. Returns "created" or "joined". Nothing is remembered
     * unless it worked; the next Sync puts the vaults there.
     * ``registerAgain``: as for [loggedIn].
     */
    fun connect(account: Account, url: String, caFile: String, signUpCode: String,
                registerAgain: Boolean = false): String = account.atServer {
        account.requireNames()
        val login = account.loginKey
        val seed = account.loginSeed
        if (login == null || seed == null) throw SyncError("Lock and unlock the account once, then connect.")
        val server = AccountServer(url.trim(), caFile)
        server.checkApi()
        var outcome = "joined"
        var published: Boolean
        try {
            try {
                logIn(server, account, registerAgain)
            } catch (e: LoginFailed) {
                if (signUpCode.isBlank()) throw LoginFailed(
                    "The server has no such account yet. Enter the server's sign-up code to create it there.")
                val files = account.sealedFiles()
                signUp(server, signUpCode.trim(), account.username, JsonObject(mapOf(
                    "username" to JsonPrimitive(account.username),
                    "login_key" to JsonPrimitive(ac.b64(login)),
                    "login_public" to JsonPrimitive(ac.loginPublicOf(seed)),
                    "keyset" to JsonPrimitive(files.getValue("keyset")),
                    "recovery" to JsonPrimitive(files.getValue("recovery")),
                    "recovery_sig" to JsonPrimitive(files.getValue("recovery_sig")),
                    "public_key" to JsonPrimitive(ac.b64(ac.publicKeyOf(account.keyset))),
                    "signing_key" to JsonPrimitive(account.signingKey),
                    "recovery_proof" to JsonPrimitive(ac.b64(ac.recoveryProof(account.keyset))),
                    "personal_vault" to JsonPrimitive(account.personalId),
                    // The four post-quantum fields: a 5.0 server requires them.
                ).filterNot { (k, v) -> k == "recovery_sig" && v.content.isEmpty() } +
                    ac.signPqKeys(account.keyset, account.username).mapValues { JsonPrimitive(it.value) }))
                if (server.login(account.username, login, seed)) throw LoginForgotten()      // it got it a moment ago
                outcome = "created"
            }
            checkPersonalVault(server, account.username, account.personalId)
            // Created with its PQ keys; joined: an older account's first 5.0 server gets them now if it has none.
            published = outcome == "created" || publishPqKeys(account, server)
        } finally {
            server.logout()
        }
        account.setServer(server.url, caFile)
        account.setPqPublished(published)              // (after: a new server forgets it)
        account.noteLoginKnown(server.url)
        outcome
    }

    // ------------------------------------------------------------------ the list of vaults
    /** A vault that could not be synced: ``name`` is empty for a new one whose key was refused (its name is sealed). */
    class FailedVault(val id: String, val name: String, val message: String)

    class VaultChanges {
        val added = mutableListOf<String>()
        val uploaded = mutableListOf<String>()
        val gone = mutableListOf<String>()
        /** Someone else's vaults, no longer this account's: deleted here. */
        val removed = mutableListOf<String>()
        val renamed = mutableListOf<Pair<String, String>>()
        val rekeyed = mutableListOf<String>()
        val roles = mutableListOf<Pair<String, String>>()
        var serverTooOld = false
        /** Left as they are, here and there, because of an error of their own (only with ``keepGoing``). */
        val failed = mutableListOf<FailedVault>()
        val any get() = added.isNotEmpty() || uploaded.isNotEmpty() || gone.isNotEmpty() || removed.isNotEmpty() ||
            renamed.isNotEmpty() || rekeyed.isNotEmpty() || roles.isNotEmpty() || serverTooOld
    }

    private fun yes(v: Boolean) = JsonPrimitive(v)

    /**
     * The further vaults in a /v2/me reply, by id, and how many were left out
     * for an id that is not written as one. An id names files on this phone,
     * so "AB..." must never pass for "ab...": with it a server could have the
     * personal vault's files deleted.
     */
    private fun vaultsListed(account: Account, me: JsonObject): Pair<Map<String, JsonObject>, Int> {
        val listed = linkedMapOf<String, JsonObject>()
        var bad = 0
        for (v in (me["vaults"] as? JsonArray).orEmpty()) {
            val o = v as? JsonObject
            val id = o?.text("id")
            if (o == null || id == null || !AccountStore.validVaultId(id)) bad++
            else if (id != account.personalId && o.text("kind") != "personal") listed[id] = o
        }
        return listed to bad
    }

    /** Is this wrapped key the very vault key this phone holds? */
    private fun isKeyHeld(account: Account, file: VaultFile, wrappedKey: String?): Boolean = try {
        ac.unwrapKey(account.keyset, wrappedKey ?: "", file.id, account.username).contentEquals(file.vaultKey)
    } catch (e: CryptoError) {
        false
    } catch (e: IllegalArgumentException) {
        false
    }

    /** An older key can only come back from a server that lies (or a restored backup): the people removed since could read again. */
    private fun oldKeyOffered(name: String) = KeyNotTrusted(
        "The server offers an older key for the vault “$name” than this phone has seen. Nothing was changed, and " +
            "nothing of this vault was sent.",
    )

    /**
     * This account's vault is not on its server: it stays on this phone, out
     * of the sync, until the user deletes it or puts it (back) on the server.
     * It is theirs now, whatever role the server gave last: ``role`` also
     * makes older versions keep it. ``idTaken``: the server has another vault
     * with its id ([putVaultBack]).
     */
    private fun keepHere(account: Account, vaultId: String, idTaken: Boolean = false) =
        account.markVault(vaultId, "on_server" to yes(true), "gone_from_server" to yes(true), "id_taken" to yes(idTaken),
            "role" to JsonPrimitive(AccountStore.ROLE_OWNER), "confirmed_members" to JsonObject(emptyMap()),
            "check_members" to yes(false))

    /**
     * Make the list of vaults the same on this device and on the server
     * (``server`` logged in); contents are synced afterwards. A vault of
     * this account's (it is or ever was an owner) gone from the server is
     * kept here, marked: deleting someone's entries is their decision, not a
     * sync's. So is one the server does not take because it has another vault
     * with that id. Someone else's vault (this account was only ever an
     * editor or reader) gone from the list is deleted here too.
     *
     * An error of one vault (a key that cannot be trusted, say) is thrown;
     * with ``keepGoing`` that vault goes into [VaultChanges.failed] and the
     * others go on. The caller must then leave it alone for the whole sync:
     * nothing of it may be sent.
     */
    fun reconcileVaults(account: Account, server: AccountServer, keepGoing: Boolean = false): VaultChanges {
        val changes = VaultChanges()
        fun failed(vaultId: String, e: SyncError) {
            if (!keepGoing || e.endsSync) throw e
            val name = if (vaultId in account.vaultIds()) account.vaultFile(vaultId).name else ""
            changes.failed += FailedVault(vaultId, name, e.message ?: "")
        }
        val extraHere = account.vaultIds().filter { it != account.personalId }
        val me = server.me()
        val (listed, badIds) = vaultsListed(account, me)
        if (!server.hasVaults() || !server.hasSignedKeys()) {
            changes.serverTooOld = extraHere.isNotEmpty()
            return changes
        }
        if (server.hasSharing() && me.text("signing_key").isNullOrEmpty()) server.putSigningKey(account.signingKey)
        // Whether this device knew its own PQ keys to be on the server BEFORE this sync (checkKey): an account whose
        // keys are published only now (the first 5.0 sync of an older account, a direct jump) has own keys without
        // key_sig_pq until the back-fill below signs them.
        val ownPqKnown = account.pqKeysSeen
        publishPqKeys(account, server, me)
        if (server.hasRecovery() && !me.flag("can_recover")) server.putRecoveryProof(ac.recoveryProof(account.keyset))
        // A new phrase may have been made on another device: this one takes the copy that goes with it.
        account.takeRecovery(me.text("recovery"), me.text("recovery_sig"))
        if (badIds > 0) { changes.failed += FailedVault("", "", "the server gives it an id that is not a vault's") }

        for (vaultId in extraHere) {
            try {
                var record = account.vaultRecord(vaultId)
                var file = account.vaultFile(vaultId)
                var onServer = listed[vaultId]
                if (onServer == null) {
                    if (record.flag("on_server") && !account.wasOwner(vaultId)) {
                        // Someone else's vault, no longer listed for this account: it was removed from it, or an owner
                        // deleted the vault. Its copy goes from this phone too (owner, 2026-11-28; the PC does the same).
                        // The copy of whoever ever owned it is kept below, whatever role the server says they have now,
                        // so that no server can take a vault from the person whose it is.
                        account.deleteVault(vaultId)
                        changes.removed += file.name
                        continue
                    }
                    if (record.flag("on_server")) {
                        if (!record.flag("gone_from_server")) {
                            keepHere(account, vaultId)
                            changes.gone += file.name
                        }
                        continue
                    }
                    record = ownWrapForServer(account, vaultId, record)
                    val wrapped = record.text("wrapped_key")!!
                    try {
                        server.createVault(vaultId, file.sealedName(), wrapped,
                            signKey(account, vaultId, file.generation, account.username, wrapped),
                            signKeyPq(account, server, vaultId, file.generation, account.username, wrapped))
                    } catch (e: Conflict409) {
                        // The server has a vault with this id. Another device of this account may have put it there a
                        // moment ago: then it is listed by now, and this goes on as with any vault on both sides.
                        onServer = vaultsListed(account, server.me()).first[vaultId]
                        if (onServer == null) {
                            // Not for this account: a member who moved to this server first put it there as theirs, or
                            // this account was removed from it. Only the server says so, so the copy here is kept and
                            // the user told; it does not stop the sync.
                            keepHere(account, vaultId, idTaken = true)
                            changes.gone += file.name
                            continue
                        }
                    }
                    if (onServer == null) {
                        account.onDisk {
                            // Renamed while it went there: the new name goes with the next sync.
                            val renamed = account.vaultFile(vaultId).name != file.name
                            account.markVault(vaultId, "on_server" to yes(true), "gone_from_server" to yes(false),
                                "key_signer" to JsonPrimitive(account.username),
                                "wrap_kinds" to JsonObject(mapOf(account.username to JsonPrimitive(ac.wrapKind(wrapped)))),
                                "rename_pending" to yes(renamed))
                        }
                        changes.uploaded += file.name
                        continue
                    }
                }
                val there: JsonObject = onServer
                if (!record.flag("on_server") || record.flag("gone_from_server")) {
                    account.markVault(vaultId, "on_server" to yes(true), "gone_from_server" to yes(false),
                        "id_taken" to yes(false))
                }
                val generation = there.int("key_generation") ?: 0
                val held = record.int("key_generation") ?: 0
                val sameKey by lazy { isKeyHeld(account, account.vaultFile(vaultId), there.text("wrapped_key")) }
                if (generation < held && !sameKey) throw oldKeyOffered(file.name)
                if (generation != held) {
                    // Changed (someone was removed). A lower generation with the key held here: the vault was deleted and
                    // put on the server again, which starts at 0.
                    val known = sameKey
                    val signer = checkKey(account, server, there, file.name, record.text("key_signer") ?: "", ownPqKnown)
                    try {
                        account.rekeyVault(vaultId, there.text("wrapped_key") ?: "", generation)
                    } catch (e: OldKey) {
                        throw oldKeyOffered(file.name)
                    } catch (e: Exception) {
                        if (e !is CryptoError && e !is IllegalArgumentException) throw e
                        throw SyncError("The new key of “${file.name}” cannot be opened by this account (${e.message}). " +
                            "Nothing was changed.")
                    }
                    account.markVault(vaultId, "key_signer" to JsonPrimitive(signer))
                    if (!known) changes.rekeyed += file.name
                    file = account.vaultFile(vaultId)
                } else if ((there.text("wrapped_key") ?: "") != (record.text("wrapped_key") ?: "") && sameKey) {
                    // The same key, wrapped again (another device put the vault on this server, or another member shared
                    // it): nothing changes with it.
                    account.markVault(vaultId, "wrapped_key" to JsonPrimitive(there.text("wrapped_key") ?: ""))
                } else if ((there.text("wrapped_key") ?: "") != (record.text("wrapped_key") ?: "")) {
                    throw KeyNotTrusted(
                        "The server's key for the vault “${file.name}” is not the one this phone holds, though the " +
                            "vault's key was not changed. Nothing was changed, and nothing of this vault was sent.",
                    )
                } else if (there.text("key_sig").isNullOrEmpty()) {
                    try {
                        server.putKeySig(vaultId, signKey(account, vaultId, held.toLong(), account.username,
                            record.text("wrapped_key")!!), signKeyPq(account, server, vaultId, held.toLong(),
                            account.username, record.text("wrapped_key")!!))
                    } catch (e: SyncError) {
                        // signed meanwhile: nothing to add
                    }
                    if (record.text("key_signer").isNullOrEmpty()) {
                        account.markVault(vaultId, "key_signer" to JsonPrimitive(account.username))
                    }
                }
                // A key this account signed before it had PQ keys gets its ML-DSA signature now (every sync; one
                // without key_sig gets none).
                backfillKeySigPq(account, server, vaultId, there)
                val role = there.text("role")?.takeIf { it in AccountStore.ROLES } ?: AccountStore.ROLE_OWNER
                if (role != account.vaultRole(vaultId)) {
                    account.markVault(vaultId, "role" to JsonPrimitive(role))
                    changes.roles += file.name to role
                }
                val count = there.int("members")?.takeIf { it > 0 } ?: 1
                if (count != (record.int("members")?.takeIf { it > 0 } ?: 1)) {
                    account.markVault(vaultId, "members" to JsonPrimitive(count))
                }
                if (account.confirmedMembers(vaultId).isNotEmpty()) {
                    // Whoever left is asked about again should they come back.
                    account.keepConfirmed(vaultId, if (count > 1) memberNames(server.membersOnce(vaultId)) else emptyList())
                }
                record = account.vaultRecord(vaultId)
                if (record.flag("rename_pending") && role != AccountStore.ROLE_OWNER) {
                    account.markVault(vaultId, "rename_pending" to yes(false))
                    record = account.vaultRecord(vaultId)
                }
                if (record.flag("rename_pending")) {
                    file = account.vaultFile(vaultId)       // as it is called now
                    server.renameVault(vaultId, file.sealedName())
                    // Renamed once more meanwhile: that name goes with the next sync.
                    account.onDisk {
                        if (account.vaultFile(vaultId).name == file.name) account.markVault(vaultId, "rename_pending" to yes(false))
                    }
                    continue
                }
                val name = try {
                    AccountStore.cleanVaultName(file.openName(there.text("name") ?: ""))
                } catch (e: Exception) {
                    continue                                // an unreadable name changes nothing
                }
                account.onDisk {
                    val here = account.vaultFile(vaultId).name
                    // (renamed here a moment ago: that name goes to the server with the next sync)
                    if (name != here && !account.vaultRecord(vaultId).flag("rename_pending")) try {
                        account.renameVault(vaultId, name, pending = false)
                        changes.renamed += here to name
                    } catch (e: IllegalArgumentException) {
                        // taken here: keep this device's name
                    }
                }
            } catch (e: SyncError) {
                failed(vaultId, e)
            }
        }

        for ((vaultId, there) in listed) {
            if (vaultId in extraHere) continue
            try {
                val signer = checkKey(account, server, there, "(new on the server)", ownPqKnown = ownPqKnown)
                val file = try {
                    account.adoptVault(vaultId, there.text("wrapped_key") ?: "", there.text("name") ?: "",
                        there.text("role") ?: AccountStore.ROLE_OWNER, there.int("key_generation") ?: 0,
                        there.int("members") ?: 1)
                } catch (e: OldKey) {
                    throw oldKeyOffered("(new on the server)")
                } catch (e: Exception) {
                    if (e !is CryptoError && e !is IllegalArgumentException) throw e
                    throw SyncError("The server lists a vault this account cannot open (${e.message}). Nothing was changed.")
                }
                account.markVault(vaultId, "key_signer" to JsonPrimitive(signer))
                backfillKeySigPq(account, server, vaultId, there)
                changes.added += file.name
            } catch (e: SyncError) {
                failed(vaultId, e)
            }
        }
        return changes
    }

    /**
     * Delete a vault for good (the PC's account_sync.delete_vault). On a
     * server it goes there first: if the server cannot be reached nothing
     * is deleted anywhere, so a vault never comes back after being deleted
     * here. Someone else's vault is left, not deleted: it stays for the others.
     */
    fun deleteVault(account: Account, vaultId: String) = account.atServer {
        val record = account.vaultRecord(vaultId)
        if (account.server != null && record.flag("on_server") && !record.flag("gone_from_server")) {
            val server = loggedIn(account)
            try {
                if (account.vaultRole(vaultId) == AccountStore.ROLE_OWNER) server.deleteVault(vaultId)
                else server.leaveVault(vaultId, account.username)
            } finally {
                server.logout()
            }
        }
        account.deleteVault(vaultId)
    }

    /**
     * A vault that is not on the server and was kept here goes onto it (again)
     * with the next sync, as this account's own with a first key generation
     * (the PC's put_vault_back). Returns its id, a new one when the server has
     * another vault under the old one.
     */
    fun putVaultBack(account: Account, vaultId: String): String = account.atServer { account.onDisk {
        if (account.vaultRecord(vaultId).flag("id_taken")) return@onDisk account.renewVault(vaultId).hex
        account.markVault(vaultId, "on_server" to yes(false), "gone_from_server" to yes(false),
            "role" to JsonPrimitive(AccountStore.ROLE_OWNER), "key_generation" to JsonPrimitive(0),
            "members" to JsonPrimitive(1), "key_signer" to JsonPrimitive(account.username),
            "confirmed_members" to JsonObject(emptyMap()), "check_members" to yes(false))
        account.vaultFile(vaultId).basePath.delete()      // agreed with a vault that is gone
        vaultId
    } }

    /**
     * A new master password. On a server, the server learns it first: if it
     * cannot be reached nothing changes anywhere (account_sync.change_password).
     */
    fun changePassword(account: Account, newPassword: String): Unit = account.atServer {
        if (newPassword.isEmpty()) throw IllegalArgumentException("Enter a new master password.")
        if (account.server == null) return@atServer account.changePassword(newPassword)
        val server = loggedIn(account)
        try {
            account.changePassword(newPassword) { sealed, login, seed ->
                server.putKeyset(account.username, account.keyset, login, seed, sealed)
            }
        } finally {
            server.logout()
        }
    }

    /** Settings -> Sync when I unlock: on this device, off until turned on (the PC's sync_on_unlock). */
    fun syncOnUnlock(account: Account): Boolean = account.server != null && account.info.flag("sync_on_unlock")

    fun setSyncOnUnlock(account: Account, on: Boolean) = account.setInfo("sync_on_unlock", JsonPrimitive(on))

    /** Settings -> Sync after every change (6.0.1): on this device, on until turned off (the PC's sync_after_change). */
    fun syncAfterChange(account: Account): Boolean =
        account.server != null && (account.info["sync_after_change"] as? JsonPrimitive)?.booleanOrNull != false

    fun setSyncAfterChange(account: Account, on: Boolean) = account.setInfo("sync_after_change", JsonPrimitive(on))

    /**
     * Right after every unlock, whatever "Sync when I unlock" says (owner,
     * 2026-11-30; the PC's check_membership): is this account still a member
     * of each shared vault? A vault of someone else's (this account was never
     * its owner) that the server no longer lists for it -- it was
     * removed, or the owner deleted the vault -- is deleted here, as the next
     * sync would. Nothing else is changed and nothing is sent: entries, names
     * and keys wait for a sync.
     *
     * Returns the names of the vaults deleted. A server that cannot be
     * reached throws (the caller says nothing: the vaults stay as they were
     * until the server answers).
     */
    fun checkMembership(account: Account, given: AccountServer? = null): List<String> = account.atServer {
        val server = loggedIn(account, given)
        val listed: Set<String>
        try {
            if (!server.hasVaults() || !server.hasSignedKeys()) return@atServer emptyList()
            listed = vaultsListed(account, server.me()).first.keys
        } finally {
            server.logout()
        }
        val removed = mutableListOf<String>()
        for (vaultId in account.vaultIds()) {
            if (vaultId == account.personalId || vaultId in listed) continue
            // made here, or an owner's: the sync decides
            if (!account.vaultRecord(vaultId).flag("on_server") || account.wasOwner(vaultId)) continue
            val name = account.vaultFile(vaultId).name
            account.deleteVault(vaultId)
            removed += name
        }
        removed
    }

    // ------------------------------------------------------------------ sharing (the PC's phase 4)
    /** Why a vault cannot be shared right now, or "" when it can (sharing_ui.can_share). */
    fun whyNotShare(account: Account, vaultId: String): String {
        if (vaultId == account.personalId) return "The Personal vault is yours alone. Make another vault to share."
        if (account.server == null) return "Put the account on a server first (Settings → Sync server)."
        val record = account.vaultRecord(vaultId)
        if (record.flag("gone_from_server")) return "This vault is no longer on the server."
        if (!record.flag("on_server")) return "Press Sync once, so the vault is on the server."
        return ""
    }

    /** A server session that can share, for ``work``; logged out after. */
    fun <T> sharing(account: Account, work: (AccountServer) -> T): T = account.atServer {
        val server = loggedIn(account)
        try {
            if (!server.hasSharing() || !server.hasSignedKeys()) throw SyncError(
                "This server cannot share vaults yet: it needs SecretSpace Server 2.0.0 or newer.",
            )
            work(server)
        } finally {
            server.logout()
        }
    }

    /**
     * Give the account behind ``keys`` (looked up, and its fingerprint
     * confirmed by the user) the vault's key, wrapped so that only it can
     * open it. The server stores the wrapped copy, never the key itself.
     */
    fun shareVault(account: Account, server: AccountServer, vaultId: String, keys: ContactKeys, role: String) {
        if (account.vaultRole(vaultId) != AccountStore.ROLE_OWNER) throw SyncError("Only an owner of this vault can share it.")
        val file = account.vaultFile(vaultId)
        if (file.personal) throw SyncError("The personal vault cannot be shared; make another vault for that.")
        // 5.0 shares only post-quantum (DESIGN-PQC.md §14 item 7).
        if (keys.mlkemPublic == null || keys.mldsaPublic == null) throw SyncError(noPqKeys(keys.username))
        val wrapped = wrap(account, file.vaultKey, file.id, file.fmt, keys.username, keys)
        server.putMember(vaultId, keys.username, role, wrapped,
            signKey(account, vaultId, file.generation, keys.username, wrapped),
            signKeyPq(account, server, vaultId, file.generation, keys.username, wrapped))
        confirmMember(account, vaultId, keys)
        noteWrapKinds(account, vaultId, mapOf(keys.username to ac.wrapKind(wrapped)))
        val count = (server.members(vaultId)["members"] as? JsonArray)?.size ?: 1
        account.markVault(vaultId, "members" to JsonPrimitive(maxOf(1, count)))
    }

    class Member(val username: String, val role: String, val addedBy: String, val addedAt: String,
                 val me: Boolean, val verified: Boolean,
                 /** How their copy of the vault key is wrapped: "pq", "classic" or "" (not known). */
                 val wrap: String = "",
                 /** May they get this vault's next key ([Account.confirmedMembers])? */
                 val confirmed: Boolean = false)

    /** The vault's members as the server lists them, with "me" and "fingerprint checked on this phone". */
    fun listMembers(account: Account, server: AccountServer, vaultId: String): List<Member> {
        val found = (server.members(vaultId)["members"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { m ->
            val name = m.text("username") ?: ""
            Member(name, m.text("role") ?: "", m.text("added_by") ?: "", m.text("added_at") ?: "",
                name == account.username, account.contact(name)?.verified == true, wrapKindOf(account, vaultId, name, m),
                account.memberConfirmed(vaultId, name))
        }
        account.markVault(vaultId, "members" to JsonPrimitive(maxOf(1, found.size)))
        account.keepConfirmed(vaultId, found.map { it.username })
        return found
    }

    /** Has every member (or every one of ``names``) an account in the current format? */
    fun membersConverted(listing: JsonObject, names: Collection<String>? = null): Boolean {
        val members = (listing["members"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .filter { names == null || (it.text("username") ?: "") in names }
        return members.isNotEmpty() && members.all { ac.formatOf(it.int("format")) == ac.NOW }
    }

    /**
     * Give a vault a new key, taking ``remove`` out in the same step (what
     * Remove does), so a removed member can open nothing written afterwards.
     * The vault is synced first, so what goes under the new key is what
     * everybody agrees on; a sync that needs the user's decision stops this
     * with nothing changed. Returns the vault's data as it now is here
     * (the PC's account_sync.change_key).
     *
     * The new key goes only to members confirmed for this vault on this phone
     * ([isConfirmed]); with anyone else staying it is not made at all:
     * [MembersNotConfirmed], or [KeyChanged] for keys other than those seen.
     *
     * ``save``: as for [VaultSync.commit]. What the user saves after it is in
     * the file, which gets the new key as it then is; the next sync sends it.
     */
    fun changeKey(account: Account, server: AccountServer, vaultId: String, local: Obj,
                  remove: Collection<String> = emptyList(), save: ((Obj) -> Unit)? = null): Obj {
        if (account.vaultRole(vaultId) != AccountStore.ROLE_OWNER) throw SyncError("Only an owner of this vault can do that.")
        val sync = VaultSync(account, server, vaultId)
        val result = sync.prepare(local)
        if (result.conflicts.isNotEmpty()) throw SyncError(
            "This vault has changes here and on the server that need your decision. Press Sync first, then try again.",
        )
        val merged = if (save == null) sync.commit(local) else sync.commit(local, save = save)
        if (Entries.tooNew(merged)) throw SyncError(
            "This vault was changed by a newer SecretSpace. Update SecretSpace, then try again.",
        )
        val file = sync.file
        val listing = server.members(vaultId)
        if ((listing.long("key_generation") ?: 0L) != file.generation) throw SyncError(
            "This vault's key was changed on another device. Press Sync first, then try again.",
        )
        val names = memberNames(listing)
        if (account.username !in names || account.username in remove) throw SyncError(
            "The server does not list this account as a member of the vault. Nothing was changed.",
        )
        val missing = remove.filter { it !in names }
        if (missing.isNotEmpty()) throw SyncError("Not a member any more: " + missing.joinToString(", ") + ".")
        val staying = names.filter { it !in remove }
        // From 5.0 a new key is written only post-quantum, which exists only in the current format: every member
        // who stays must have converted their account (an app that has not cannot be on a 5.0 server anyway).
        if (!membersConverted(listing, staying)) throw SyncError(
            "A member of this vault has not updated SecretSpace yet, so it cannot get a new key now. Nothing was " +
                "changed.",
        )
        val fmt = ac.NOW
        val found = linkedMapOf<String, ContactKeys?>(account.username to null)
        val unconfirmed = mutableListOf<String>()
        for (name in staying) {
            if (name == account.username) continue
            val keys = lookupContact(account, server, name)
            found[name] = keys
            if (keys.status == "changed") throw KeyChanged(
                "The server now gives different keys for “$name” than this phone has seen before. Nothing " +
                    "was changed. Check with $name (Members → Check), or remove them too.",
            )
            if (!keys.fingerprintV2) throw SyncError(noPqKeys(name))
            if (!isConfirmed(account, vaultId, keys)) unconfirmed += name
        }
        if (unconfirmed.isNotEmpty()) throw MembersNotConfirmed(unconfirmed)
        val newKey = ac.newVaultKey()
        val generation = file.generation + 1
        val wrapped = linkedMapOf<String, String>()
        // Only hybrid (5.0).
        for (name in staying) wrapped[name] = wrap(account, newKey, file.id, fmt, name, found[name])
        val sigs = wrapped.mapValues { e -> JsonPrimitive(signKey(account, vaultId, generation, e.key, e.value)) }
        val fields = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
            "generation" to JsonPrimitive(generation),
            "remove" to JsonArray(remove.map { JsonPrimitive(it) }),
            "wrapped_keys" to JsonObject(wrapped.mapValues { JsonPrimitive(it.value) }),
            "key_sigs" to JsonObject(sigs),
            "name" to JsonPrimitive(ac.sealVaultName(newKey, file.id, file.name, fmt)),
            "blob" to JsonPrimitive(ac.encryptVault(newKey, file.id, generation,
                Py.json(Entries.validateVault(Py.deepCopyObj(merged))), fmt)),
            "revision" to JsonPrimitive(sync.revision),
        )
        // Required by a 5.0 server for every member who stays.
        fields["key_sigs_pq"] = JsonObject(wrapped.mapValues { e ->
            JsonPrimitive(signKeyPq(account, server, vaultId, generation, e.key, e.value))
        })
        val view = server.rotate(vaultId, JsonObject(fields))
        // The server has it; now this phone. (Interrupted here, the next sync takes the key from the server.)
        account.rekeyVault(vaultId, wrapped.getValue(account.username), generation.toInt())
        account.markVault(vaultId, "key_signer" to JsonPrimitive(account.username))
        noteWrapKinds(account, vaultId, wrapped.mapValues { ac.wrapKind(it.value) }, replace = true)
        account.onDisk {
            account.vaultFile(vaultId).saveBase(merged, baseOrigin(server.url, view.int("revision") ?: (sync.revision + 1)))
        }
        account.markVault(vaultId, "members" to JsonPrimitive(staying.size), "check_members" to yes(false))
        account.keepConfirmed(vaultId, staying)
        return merged
    }

    /** The vaults a sync covers: the personal one, and every other on the server. */
    fun syncableVaults(account: Account, server: AccountServer): List<String> {
        if (!server.hasVaults() || !server.hasSignedKeys()) return listOf(account.personalId)
        return account.vaultIds().filter {
            it == account.personalId || account.vaultRecord(it).let { r -> r.flag("on_server") && !r.flag("gone_from_server") }
        }
    }

    // ------------------------------------------------------------------ signing in
    class SignedIn(val account: Account, val personal: Obj?, val changes: VaultChanges)

    /**
     * Bring an account from the server onto this device: a new phone, or
     * this one after the master password was changed on another device.
     * ``secretKeyText`` comes from the Emergency Kit; it may be left out when
     * this device already keeps the account's Secret Key. An account no
     * device has converted from SecretSpace 3 yet is refused
     * ([NeedsConversion]): the phone leaves that to a PC.
     *
     * An account from before 6.0 hands in its login's public key here, unless
     * this phone (or the caller: ``loginKnown``) knows that the server has it:
     * [LoginForgotten], until the user says ``registerAgain``.
     *
     * ``openOnly``: an account that is on this device already is only opened
     * ([passwordFromServer]); its vaults are left to the sync that follows.
     */
    fun signIn(store: AccountStore, url: String, caFile: String, username: String, password: String,
               secretKeyText: String? = null, registerAgain: Boolean = false, loginKnown: Boolean = false,
               openOnly: Boolean = false): SignedIn {
        val server = AccountServer(url, caFile)
        server.checkApi()
        val pre = server.prelogin(username)
        val name = sameName(username, pre)

        val secret = when {
            !secretKeyText.isNullOrBlank() -> ac.parseSecretKey(secretKeyText)
            store.accountExists(name) -> store.storedSecret(name, password)
            else -> throw SecretKeyNeeded(name)
        }
        val kdf = pre.obj("kdf") ?: throw SyncError("The server sent sign-in details this version cannot use.")
        val salt: ByteArray
        val cost: List<Int>
        try {
            salt = ac.unb64(kdf.text("salt"), "salt")
            cost = listOf("passes", "memory_kib", "lanes").map { kdf.int(it)!! }
        } catch (e: Exception) {
            throw SyncError("The server sent sign-in details this version cannot use.")
        }
        val (auk, login, seed) = ac.deriveAccountKeys(password, secret, name, salt, cost[0], cost[1], cost[2])
        val enrol = try {
            server.login(name, login, seed)
        } catch (e: LoginFailed) {
            val (_, oldLogin) = ac.deriveAccountKeys(password, secret, name, salt, cost[0], cost[1], cost[2], ac.OLD)
            try {
                server.login(name, oldLogin, seed)
            } catch (e2: LoginFailed) {
                throw LoginFailed("Wrong username, master password or Secret Key.")
            }
            server.logout()
            throw NeedsConversion(name)
        }
        try {
            var me = server.me()
            val keyset = try {
                ac.openKeyset(auk, me.text("keyset") ?: "")
            } catch (e: CryptoError) {
                throw SyncError("The server's copy of the account does not open with these details. Nothing was changed.")
            }
            if (enrol) {
                if (!registerAgain && (loginKnown || store.loginKnownHere(name, keyset, server.url))) throw LoginForgotten()
                enrol(server, name, keyset, login, seed)
                // The whole of it: it was cut until now. The keyset stays the one that opened, never one unseen.
                me = JsonObject(server.me() + ("keyset" to me.getValue("keyset")))
            }
            val hadIt = store.accountExists(name)
            val account = store.adoptFromServer(name, me, keyset, secret, login, password, JsonObject(mapOf(
                "url" to JsonPrimitive(url.trimEnd('/')), "ca_file" to JsonPrimitive(caFile),
            )), seed)
            account.noteLoginKnown(server.url)
            if (openOnly && hadIt && account.hasVaultFile) return SignedIn(account, null, VaultChanges())
            var data: Obj? = null
            if (!hadIt || !account.hasVaultFile) {
                val stored = server.getVault(me.text("personal_vault")!!)
                val file = account.vaultFile()
                data = stored.blob?.let { file.decrypt(it) } ?: Entries.emptyVault()
                file.save(data)
                if (stored.blob != null) file.saveBase(data, baseOrigin(server.url, stored.revision))
            }
            // Its vaults and contacts here are damaged: the user decides about that first (Account.forgetNames).
            if (account.namesDamaged) return SignedIn(account, data, VaultChanges())
            // The account's other vaults come with it, so a new phone opens with everything.
            val changes = reconcileVaults(account, server)
            for (vaultId in syncableVaults(account, server)) {
                val file = account.vaultFile(vaultId)
                if (file.personal || file.hasFile) continue
                val stored = server.getVault(vaultId)
                val fetched = stored.blob?.let { file.decrypt(it) } ?: Entries.emptyVault()
                file.save(fetched)
                if (stored.blob != null) file.saveBase(fetched, baseOrigin(server.url, stored.revision))
            }
            return SignedIn(account, data, changes)
        } finally {
            server.logout()
        }
    }

    // ------------------------------------------------------------------ a master password changed elsewhere (6.0.1)
    /** The old master password does not open what this device keeps. */
    class WrongOldPassword : Exception("The old master password is not right. Nothing on this phone was changed.")

    /**
     * "Changed it on another device?": an account that is on this device, and
     * whose master password was changed on another one, opens with the new one.
     * The sign-in of [signIn], to the server and with the certificate and the
     * name this device has for it.
     *
     * The Secret Key kept here opens with the old password only
     * ([WrongOldPassword]), or is typed (``secretKeyText``). [LoginFailed]:
     * the server does not take the new one, or the account was recovered with its
     * 12 words and has a new Secret Key, which must be typed then. Until the server took it nothing
     * here changes; the vaults stay as they are, with whatever was not synced.
     */
    fun passwordFromServer(store: AccountStore, username: String, newPassword: String, oldPassword: String,
                           secretKeyText: String? = null, registerAgain: Boolean = false): Account {
        val server = store.serverOf(username) ?: throw SyncError("This account is not on a server.")
        val typed = secretKeyText?.takeIf { it.isNotBlank() }
        val secret = typed ?: try {
            ac.formatSecretKey(store.secrets.unprotect(store.readAnyInfo(username)["secret_key"], username, oldPassword))
        } catch (e: SecretKeyUnavailable) {
            throw SecretKeyNeeded(username, e.mayPass)
        } catch (e: CryptoError) {
            throw WrongOldPassword()
        }
        try {
            return signIn(store, server.text("url")!!, server.text("ca_file") ?: "", username, newPassword, secret,
                registerAgain, openOnly = true).account
        } catch (e: LoginFailed) {
            throw LoginFailed("Your server does not accept this new master password" +
                (if (typed != null) " with this Secret Key" else "") + ". Nothing on this phone was changed.")
        }
    }
}
