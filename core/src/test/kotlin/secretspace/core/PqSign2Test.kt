package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue
import secretspace.core.Disk.long
import secretspace.core.Disk.text
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import secretspace.core.AccountCrypto as ac

/**
 * Post-quantum protection, step 2a (DESIGN-PQC.md §11): an ML-DSA-65
 * signature (``key_sig_pq``) next to the Ed25519 ``key_sig`` on every wrapped
 * vault key, over the same AccountSync.keyMessage -- the PC's
 * tests/test_pq2.py, against the real server (tools/lab_server.py).
 *
 * - written at create, share, Change key and set-key-sig when this account's
 *   PQ is ready (switch on, keys published) AND the server has "pq2";
 * - checked whenever a vault key is taken: present -> it must verify with
 *   the signer's checked ML-DSA key, or the key is refused; missing ->
 *   Ed25519 alone, as before (the transition);
 * - back-filled during sync onto the copies this account signed before its
 *   PQ was ready.
 *
 * Both ways: what the phone signs is checked by the PC's code (the PCs take
 * those keys, and "pq_signed_by" runs the PC's verify_pq), and the phone
 * takes or refuses what PCs signed. A dishonest server is played by editing
 * its files (members_put, record_put), as the PC's tests do; an older server
 * by a [Stand] that hides "pq2" from /health or rewrites /members.
 */
class PqSign2Test {
    private val labFile = System.getenv("SECRETSPACE_LAB")?.takeIf { it.isNotEmpty() }
    private val lab by lazy { Json.parseToJsonElement(File(labFile!!).readText(Charsets.UTF_8)).jsonObject }
    private val url get() = lab["url"]!!.jsonPrimitive.content
    private val ca get() = lab["ca_file"]!!.jsonPrimitive.content
    private val kits = mutableMapOf<String, Obj>()

    private fun needLab() {
        if (System.getenv("SECRETSPACE_LAB_REQUIRED") == "1") assertNotNull(labFile, "the lab server did not start")
        assumeTrue(labFile != null, "no lab server (tools/lab_server.py)")
    }

    private fun pc(action: String, body: Map<String, Any?> = emptyMap()): Obj {
        val c = URI(lab["control"]!!.jsonPrimitive.content + "/" + action).toURL().openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.readTimeout = 120_000
        c.outputStream.use { it.write(Py.dumps(body).toByteArray(Charsets.UTF_8)) }
        val status = c.responseCode
        val text = (if (status < 400) c.inputStream else c.errorStream).use { it.readBytes().toString(Charsets.UTF_8) }
        val reply = Py.asObj(Py.native(Json.parseToJsonElement(text)))!!
        if (status != 200) fail("the PC could not $action: ${reply["error"]}\n${reply["trace"]}")
        return reply
    }

    /** An account made on a PC, signed in on a fresh phone. */
    private fun phone(who: String): OpenAccount {
        val made = pc("new_account", mapOf("who" to who))
        kits[who] = made
        val store = AccountStore(Files.createTempDirectory("pq2-$who").toFile(), PasswordSecretStore(1, 64, 1))
        val signed = AccountSync.signIn(store, url, ca, who, made["password"] as String, made["secret_key_text"] as String)
        return OpenAccount(signed.account).also { it.load() }
    }

    /** The same account signed in on another, new phone (its switch: off there). */
    private fun anotherPhone(who: String): AccountSync.SignedIn {
        val made = kits.getValue(who)
        val store = AccountStore(Files.createTempDirectory("pq2-$who-b").toFile(), PasswordSecretStore(1, 64, 1))
        return AccountSync.signIn(store, url, ca, who, made["password"] as String, made["secret_key_text"] as String)
    }

    private fun pcAccount(who: String) {
        pc("new_account", mapOf("who" to who))
    }

    private fun sync(open: OpenAccount) = open.sync { _, result -> fail("no conflicts expected: ${result.conflicts}") }

    private fun <T> session(open: OpenAccount, server: AccountServer? = null, work: (AccountServer) -> T): T {
        val s = AccountSync.loggedIn(open.account, server)
        try {
            return work(s)
        } finally {
            s.logout()
        }
    }

    /**
     * The server as it is, but [hidePq2] drops "pq2" from /health (an older
     * server) and [members] rewrites /members (a lying one). Every call is
     * kept in [sent]: (method, path, body).
     */
    private inner class Stand(
        val hidePq2: Boolean = false,
        val members: ((JsonObject) -> JsonObject)? = null,
    ) : AccountServer(url, ca) {
        val sent = mutableListOf<Triple<String, String, JsonElement?>>()

        override fun health(): JsonObject {
            val found = super.health()
            if (!hidePq2) return found
            return JsonObject(found + ("features" to JsonArray((found["features"] as JsonArray)
                .filter { it.jsonPrimitive.content != FEATURE_PQ2 })))
        }

        override fun members(vaultId: String): JsonObject = super.members(vaultId).let { members?.invoke(it) ?: it }

        override fun request(method: String, path: String, body: JsonElement?, headers: Map<String, String>): JsonObject {
            sent += Triple(method, path, body)
            return super.request(method, path, body, headers)
        }

        /** Every call that carries or adds a post-quantum key signature. */
        fun pqSigCalls() = sent.filter { (_, path, body) ->
            "key-sig-pq" in path || (body as? JsonObject)?.let { "key_sig_pq" in it || "key_sigs_pq" in it } == true
        }

        /** Whose copies got a back-filled signature, sorted. */
        fun posted() = sent.filter { it.second.endsWith("/key-sig-pq") }
            .map { (it.third as JsonObject).text("member")!! }.sorted()
    }

    private fun eachMember(listing: JsonObject, change: (JsonObject) -> JsonObject) = JsonObject(listing +
        ("members" to JsonArray((listing["members"] as JsonArray).map { change(it as JsonObject) })))

    // -- the server's files, as a liar edits them --------------------------------
    private fun membersFile(vaultId: String): Obj = Py.asObj(pc("members_get", mapOf("vault" to vaultId))["members"])!!

    private fun entry(vaultId: String, member: String): Obj = Py.asObj(Py.asObj(membersFile(vaultId)["members"])!![member])!!

    private fun editEntry(vaultId: String, member: String, change: (Obj) -> Unit) {
        val members = membersFile(vaultId)
        change(Py.asObj(Py.asObj(members["members"])!![member])!!)
        pc("members_put", mapOf("vault" to vaultId, "members" to members))
    }

    private fun setPqSig(vaultId: String, member: String, value: String) = editEntry(vaultId, member) {
        it["key_sig_pq"] = value
    }

    /** What the signature on ``member``'s entry covers, from the server's file. */
    private fun messageFor(vaultId: String, member: String): ByteArray {
        val members = membersFile(vaultId)
        val e = Py.asObj(Py.asObj(members["members"])!![member])!!
        return AccountSync.keyMessage(vaultId, (members["key_generation"] as? Number)?.toLong() ?: 0L, member,
            e["wrapped_key"] as String, e["key_signer"] as String)
    }

    /** Does ``member``'s entry carry a key_sig_pq by ``keyset`` over the entry's own key message? (this port's check) */
    private fun pqSignedBy(vaultId: String, member: String, keyset: Map<String, String>): Boolean {
        val sig = entry(vaultId, member)["key_sig_pq"] as? String ?: ""
        return sig.isNotEmpty() && ac.verifyPq(ac.mldsaPublicOf(keyset), messageFor(vaultId, member), sig)
    }

    /** The same, checked by the PC's own code (account_sync.key_message, account_crypto.verify_pq). */
    private fun pcSays(vaultId: String, member: String, signer: String): Obj =
        pc("pq_signed_by", mapOf("vault" to vaultId, "member" to member, "who" to signer))

    private fun pqSigOf(vaultId: String, member: String) = entry(vaultId, member)["key_sig_pq"] as? String ?: ""

    @Suppress("UNCHECKED_CAST")
    private fun pcSites(who: String, vault: String): List<Any?> {
        val vaults = Py.asObj(pc("sync", mapOf("who" to who))["vaults"])!! as Map<String, Obj>
        return Entries.accountsOf(Py.asObj(vaults.getValue(vault)["data"])!!).map { it["site"] }
    }

    private fun sites(account: Account, vaultId: String) =
        Entries.accountsOf(account.vaultFile(vaultId).load()).map { it["site"] }

    private fun idOf(open: OpenAccount, name: String) = open.vaults().single { it.name == name }.id

    /** A vault of [open]'s with one entry, on the server, shared with [with] as editors. */
    private fun team(open: OpenAccount, vararg with: String): String {
        val team = open.createVault("Team")
        open.add(team, "Router", "me", "r0uter")
        sync(open)
        for (who in with) open.share(team, open.lookUp(who), AccountStore.ROLE_EDITOR)
        return team
    }

    /** [signer]'s vault "Team" (made on a PC, one entry), shared with [member] as an editor. */
    private fun pcTeam(signer: String, member: String) {
        pc("make_vault", mapOf("who" to signer, "name" to "Team", "site" to "Router", "password" to "r0uter"))
        pc("share", mapOf("who" to signer, "name" to "Team", "to" to member, "role" to AccountStore.ROLE_EDITOR))
    }

    // ===================================================================== A. the crypto
    @Test fun signAndVerifyRoundTripAndEveryTamperingIsNo() {
        val ks = ac.newKeyset()
        val other = ac.newKeyset()
        val message = "the message".toByteArray()
        val sig = ac.signPq(ks, message)
        assertEquals(3309, Base64.getDecoder().decode(sig).size)
        val public = ac.mldsaPublicOf(ks)
        assertTrue(ac.verifyPq(public, message, sig))
        assertTrue(ac.verifyPq(public, message, ac.signPq(ks, message)))
        val raw = Base64.getDecoder().decode(sig).also { it[100] = (it[100].toInt() xor 1).toByte() }
        for ((key, msg, signature) in listOf(
            Triple(public, "the messagE".toByteArray(), sig),
            Triple(public, message, ac.b64(raw)),
            Triple(ac.mldsaPublicOf(other), message, sig),
            Triple(public, message, ac.b64(Base64.getDecoder().decode(sig).copyOf(3308))),
            Triple(public, message, ""),
            Triple(public, message, "not base64 !"),
            Triple(public.copyOf(public.size - 1), message, sig),
            Triple(ByteArray(0), message, sig),
        )) assertFalse(ac.verifyPq(key, msg, signature))           // never throws
    }

    @Test fun thePqSignatureIsOverTheSameKeyMessageAsEd25519() {
        needLab()
        val a = phone("k2a2")
        assertEquals("", session(a) { AccountSync.signKeyPq(a.account, it, "ab".repeat(16), 2, "bob", "WRAP") },
            "none while the switch is off")
        a.setPqProtection(true)
        val sig = session(a) { AccountSync.signKeyPq(a.account, it, "ab".repeat(16), 2, "bob", "WRAP") }
        val message = AccountSync.keyMessage("ab".repeat(16), 2, "bob", "WRAP", "k2a2")
        assertTrue(ac.verifyPq(ac.mldsaPublicOf(a.account.keyset), message, sig))
        assertTrue(ac.verify(ac.signingKeyOf(a.account.keyset), message,
            AccountSync.signKey(a.account, "ab".repeat(16), 2, "bob", "WRAP")))
    }

    // ===================================================================== B. what is written
    @Test fun createIsDualSignedWhenPqIsReady() {
        needLab()
        val a = phone("k2a3")
        a.setPqProtection(true)
        val box = a.createVault("Box")
        a.add(box, "Bank", "me", "b4nk")
        sync(a)
        assertTrue(ac.verify(ac.signingKeyOf(a.account.keyset), messageFor(box, "k2a3"),
            entry(box, "k2a3")["key_sig"] as String))
        assertTrue(pqSignedBy(box, "k2a3", a.account.keyset))
        val pcCheck = pcSays(box, "k2a3", "k2a3")
        assertEquals(true, pcCheck["ed25519"])
        assertEquals(true, pcCheck["pq"], "the PC's verify_pq takes the phone's signature")
        // and the account's PC takes the vault (its check_key verifies the phone's key_sig_pq)
        assertEquals(listOf("Bank"), pcSites("k2a3", "Box"))
    }

    @Test fun nothingPostQuantumIsSignedWhileTheSwitchIsOff() {
        needLab()
        val a = phone("k2a4")
        val spy = Stand()
        val box = a.createVault("Box")
        session(a, spy) { AccountSync.reconcileVaults(a.account, it) }
        session(a, spy) { AccountSync.reconcileVaults(a.account, it) }
        assertEquals("", pqSigOf(box, "k2a4"))
        assertEquals(emptyList(), spy.pqSigCalls())
    }

    /** The phone signs Change key; the member's PC, which trusted the phone's account before PQ, takes it. */
    @Test fun shareAndChangeKeyAreDualSignedAndTheMemberTakesThem() {
        needLab()
        val a = phone("k2a5")
        pcAccount("k2b5")
        val vault = team(a, "k2b5")
        assertEquals(listOf("Router"), pcSites("k2b5", "Team"))         // bob trusts the phone's account, no PQ
        a.setPqProtection(true)
        a.changeKey(vault)
        for (member in listOf("k2a5", "k2b5")) {
            assertTrue(pqSignedBy(vault, member, a.account.keyset), member)
            assertEquals(true, pcSays(vault, member, "k2a5")["pq"], member)
        }
        // bob's PC looks the phone account's PQ keys up (checked by its pinned signing key) and takes the new key
        assertEquals(listOf("Router"), pcSites("k2b5", "Team"))
        assertEquals(1L, (membersFile(vault)["key_generation"] as Number).toLong())
    }

    /** The other way: a PC signs Change key; the phone, which knew that account before PQ, notes its PQ keys. */
    @Test fun aKnownContactsDualSignedNewKeyIsTakenAndItsPqKeysNoted() {
        needLab()
        val b = phone("k2b6")
        pcAccount("k2a6")
        pcTeam("k2a6", "k2b6")
        sync(b)
        val vault = idOf(b, "Team")
        assertNull(b.account.contact("k2a6")!!.mldsaPublic)
        val alice = pc("pq_on", mapOf("who" to "k2a6"))
        pc("change_key", mapOf("who" to "k2a6", "name" to "Team"))
        assertEquals(true, pcSays(vault, "k2b6", "k2a6")["pq"])
        assertEquals(listOf("Team"), sync(b).vaultList!!.rekeyed)
        assertEquals(listOf("Router"), sites(b.account, vault))
        assertEquals(alice["mldsa_public"], b.account.contact("k2a6")!!.mldsaPublic?.let { ac.b64(it) })
    }

    @Test fun aShareIsDualSignedAndANewContactTakesIt() {
        needLab()
        // a PC's share, taken by the phone on first sight of its owner
        val b = phone("k2b7")
        pcAccount("k2a7")
        val alice = pc("pq_on", mapOf("who" to "k2a7"))
        pcTeam("k2a7", "k2b7")
        assertNull(b.account.contact("k2a7"))
        assertEquals(listOf("Team"), sync(b).vaultList!!.added)
        val vault = idOf(b, "Team")
        assertTrue(pqSigOf(vault, "k2b7").isNotEmpty())
        assertEquals(listOf("Router"), sites(b.account, vault))
        assertEquals(alice["mldsa_public"], b.account.contact("k2a7")!!.mldsaPublic?.let { ac.b64(it) })
        // the phone's share, taken by a PC on first sight of the phone's account
        b.setPqProtection(true)
        pcAccount("k2c7")
        val mine = b.createVault("Mine")
        b.add(mine, "Printer", "me", "pr1nt")
        sync(b)
        b.share(mine, b.lookUp("k2c7"), AccountStore.ROLE_EDITOR)
        assertTrue(pqSignedBy(mine, "k2c7", b.account.keyset))
        assertEquals(true, pcSays(mine, "k2c7", "k2b7")["pq"])
        assertEquals(listOf("Printer"), pcSites("k2c7", "Mine"))
    }

    @Test fun aSecondDeviceOfTheAccountTakesItsDualSignedVault() {
        needLab()
        val a = phone("k2a8")
        a.setPqProtection(true)
        val box = a.createVault("Box")
        a.add(box, "Bank", "me", "b4nk")
        sync(a)
        assertTrue(pqSignedBy(box, "k2a8", a.account.keyset))
        val other = anotherPhone("k2a8").account
        assertFalse(other.pqEnabled)
        assertEquals(listOf("Bank"), sites(other, box))
    }

    @Test fun aServerWithoutPq2GetsNoPqSignatures() {
        needLab()
        val a = phone("k2a9")
        pcAccount("k2b9")
        a.setPqProtection(true)
        val old = Stand(hidePq2 = true)
        val vault = a.createVault("Team")
        a.add(vault, "Router", "me", "r0uter")
        session(a, old) { AccountSync.reconcileVaults(a.account, it) }
        val keys = a.lookUp("k2b9")
        session(a, old) { AccountSync.shareVault(a.account, it, vault, keys, AccountStore.ROLE_EDITOR) }
        session(a, old) { AccountSync.changeKey(a.account, it, vault, a.data.getValue(vault)) }
        assertEquals(emptyList(), old.pqSigCalls())
        for (member in listOf("k2a9", "k2b9")) assertEquals("", pqSigOf(vault, member), member)
        // the hybrid wraps of step 1 still happen (pq1)
        assertEquals("pq", ac.wrapKind(entry(vault, "k2a9")["wrapped_key"] as String))
    }

    @Test fun anOldVaultSignedNowGetsBothSignatures() {
        needLab()
        val a = phone("k2a10")
        val old = a.createVault("Old")
        sync(a)
        editEntry(old, "k2a10") { e -> listOf("key_sig", "key_signer", "key_sig_pq").forEach { e.remove(it) } }
        a.setPqProtection(true)
        sync(a)                                              // set-key-sig with key_sig_pq
        assertEquals("k2a10", entry(old, "k2a10")["key_signer"])
        assertTrue(pqSignedBy(old, "k2a10", a.account.keyset))
    }

    // ===================================================================== C. what is refused, and what is taken in the transition
    /** The phone's vault Box with a secret, dual-signed on the server. */
    private fun dual(who: String): Pair<OpenAccount, String> {
        val a = phone(who)
        a.setPqProtection(true)
        val box = a.createVault("Box")
        a.add(box, "Bank", "me", "b4nk")
        sync(a)
        assertTrue(pqSignedBy(box, who, a.account.keyset))
        return a to box
    }

    @Test fun aForgedPqSignatureIsRefusedAndNothingIsTaken() {
        needLab()
        val (a, box) = dual("k2a11")
        val message = messageFor(box, "k2a11")
        // signed by a key that is not the account's (the server's own) ...
        setPqSig(box, "k2a11", ac.signPq(ac.newKeyset(), message))
        assertContains(assertFailsWith<KeyNotTrusted> { anotherPhone("k2a11") }.message!!, "post-quantum signature")
        // ... or the account's, but over another message (another generation)
        val other = AccountSync.keyMessage(box, 7, "k2a11", entry(box, "k2a11")["wrapped_key"] as String, "k2a11")
        setPqSig(box, "k2a11", ac.signPq(a.account.keyset, other))
        assertContains(assertFailsWith<KeyNotTrusted> { anotherPhone("k2a11") }.message!!, "post-quantum signature")
        // Ed25519 alone still holds, so only the PQ check stopped it; and the real one is taken.
        assertTrue(ac.verify(ac.signingKeyOf(a.account.keyset), message, entry(box, "k2a11")["key_sig"] as String))
        setPqSig(box, "k2a11", ac.signPq(a.account.keyset, message))
        assertEquals(listOf("Bank"), sites(anotherPhone("k2a11").account, box))
    }

    @Test fun aMissingPqSignatureIsTakenOnEd25519Alone() {
        needLab()
        val (_, box) = dual("k2a12")
        setPqSig(box, "k2a12", "")
        assertEquals(listOf("Bank"), sites(anotherPhone("k2a12").account, box))
    }

    @Test fun aForgedPqSignatureOnAShareIsRefusedAndTheContactNotKept() {
        needLab()
        val b = phone("k2b13")
        pcAccount("k2a13")
        pc("pq_on", mapOf("who" to "k2a13"))
        pcTeam("k2a13", "k2b13")
        val vault = session(b) { s -> (s.me()["vaults"] as JsonArray).map { it.jsonObject }
            .single { it.text("kind") != "personal" }.text("id")!! }
        setPqSig(vault, "k2b13", ac.signPq(ac.newKeyset(), messageFor(vault, "k2b13")))
        assertContains(assertFailsWith<KeyNotTrusted> { sync(b) }.message!!, "post-quantum signature")
        assertFalse(vault in b.account.vaultIds())
        assertNull(b.account.contact("k2a13"), "nothing changed")
    }

    @Test fun aPqSignatureByASignerWhosePqKeysDoNotCheckIsRefused() {
        needLab()
        val b = phone("k2b14")
        pcAccount("k2a14")
        pc("pq_on", mapOf("who" to "k2a14"))
        pcTeam("k2a14", "k2b14")
        // The server withholds the signer's PQ keys: the phone cannot check its ML-DSA one.
        pc("record_put", mapOf("who" to "k2a14", "fields" to
            listOf("mlkem_public", "mldsa_public", "pq_sig", "pq_sig_mldsa").associateWith { "" }))
        assertContains(assertFailsWith<KeyNotTrusted> { sync(b) }.message!!, "cannot check")
        assertEquals(listOf(b.account.personalId), b.account.vaultIds())
        assertNull(b.account.contact("k2a14"), "a first-seen contact is kept only once the key checks out")
    }

    @Test fun aKnownContactsPqKeysThatChangedAreRefused() {
        needLab()
        val b = phone("k2b15")
        pcAccount("k2a15")
        pcTeam("k2a15", "k2b15")
        sync(b)
        val vault = idOf(b, "Team")
        pc("pq_on", mapOf("who" to "k2a15"))
        pc("change_key", mapOf("who" to "k2a15", "name" to "Team"))
        // The server swaps in a whole new set of keys under the signer's name -- a signing key and PQ keys that
        // check out against EACH OTHER -- and signs the phone's new key with them. The phone pinned the real
        // signing key, so the account is "changed" and its PQ key is not taken.
        val fake = ac.newKeyset()
        pc("record_put", mapOf("who" to "k2a15", "fields" to
            ac.signPqKeys(fake, "k2a15") + ("signing_key" to ac.b64(ac.signingKeyOf(fake)))))
        setPqSig(vault, "k2b15", ac.signPq(fake, messageFor(vault, "k2b15")))
        val held = b.account.vaultRecord(vault).long("key_generation")
        assertFailsWith<KeyNotTrusted> { sync(b) }
        assertEquals(held, b.account.vaultRecord(vault).long("key_generation"))
        assertNull(b.account.contact("k2a15")!!.mldsaPublic)
    }

    @Test fun anOldStyleRotateLeavesNoStalePqSignature() {
        needLab()
        val a = phone("k2a16")
        pcAccount("k2b16")
        val vault = team(a, "k2b16")
        assertEquals(listOf("Router"), pcSites("k2b16", "Team"))
        a.setPqProtection(true)
        a.changeKey(vault)
        assertTrue(pqSignedBy(vault, "k2b16", a.account.keyset))
        // A rotate without key_sigs_pq (an app without step 2a, here: one that does not see pq2).
        session(a, Stand(hidePq2 = true)) { AccountSync.changeKey(a.account, it, vault, a.data.getValue(vault)) }
        for (member in listOf("k2a16", "k2b16")) assertEquals("", pqSigOf(vault, member), member)
        assertEquals(listOf("Router"), pcSites("k2b16", "Team"))     // Ed25519 alone: taken
        assertEquals(2L, (membersFile(vault)["key_generation"] as Number).toLong())
    }

    // ===================================================================== D. back-fill
    @Test fun backFillSignsThisAccountsOwnSignedCopyOnce() {
        needLab()
        val a = phone("k2a17")
        pcAccount("k2b17")
        val mine = a.createVault("Mine")
        sync(a)
        // bob's vault shared with the phone's account: bob signed its copy, not the phone's account.
        pc("make_vault", mapOf("who" to "k2b17", "name" to "Theirs", "site" to "Locker", "password" to "l0ck"))
        pc("share", mapOf("who" to "k2b17", "name" to "Theirs", "to" to "k2a17", "role" to AccountStore.ROLE_EDITOR))
        sync(a)
        val theirs = idOf(a, "Theirs")
        assertEquals("", pqSigOf(mine, "k2a17"))
        a.setPqProtection(true)
        val spy = Stand()
        session(a, spy) { AccountSync.reconcileVaults(a.account, it) }
        assertEquals(listOf("/v2/vaults/$mine/key-sig-pq" to "k2a17"),
            spy.sent.filter { it.second.endsWith("/key-sig-pq") }.map { it.second to (it.third as JsonObject).text("member") })
        assertTrue(pqSignedBy(mine, "k2a17", a.account.keyset))
        assertEquals(true, pcSays(mine, "k2a17", "k2a17")["pq"])
        assertEquals("", pqSigOf(theirs, "k2a17"))
        assertEquals("k2b17", entry(theirs, "k2a17")["key_signer"])
        // once: the next sync sends nothing
        val again = Stand()
        session(a, again) { AccountSync.reconcileVaults(a.account, it) }
        assertEquals(emptyList(), again.pqSigCalls())
        // and the account's other devices take the back-filled key
        assertEquals(a.account.vaultIds().toSet(), anotherPhone("k2a17").account.vaultIds().toSet())
    }

    @Test fun backFillWaitsForPqReadyAndPq2() {
        needLab()
        val a = phone("k2a18")
        val mine = a.createVault("Mine")
        sync(a)
        sync(a)                                             // switch off
        assertEquals("", pqSigOf(mine, "k2a18"))
        a.setPqProtection(true)
        session(a, Stand(hidePq2 = true)) { AccountSync.reconcileVaults(a.account, it) }
        assertEquals("", pqSigOf(mine, "k2a18"))
        sync(a)
        assertTrue(pqSignedBy(mine, "k2a18", a.account.keyset))
    }

    @Test fun backFillSignsOnlyTheKeyThisDeviceHolds() {
        needLab()
        val a = phone("k2a19")
        val mine = a.createVault("Mine")
        sync(a)
        a.setPqProtection(true)                             // publishes, no sync
        val acct = a.account
        session(a) { s ->
            val there = (s.me()["vaults"] as JsonArray).map { it.jsonObject }.single { it.text("id") == mine }
            fun changed(vararg change: Pair<String, JsonElement>) = JsonObject(there + change)
            // an Ed25519 signature that is not over this key: nothing is signed
            assertFalse(AccountSync.backfillKeySigPq(acct, s, mine,
                changed("key_sig" to JsonPrimitive(ac.sign(acct.keyset, "x".toByteArray())))))
            // a key that is not the one held here: nothing is signed
            assertFalse(AccountSync.backfillKeySigPq(acct, s, mine, changed("key_generation" to JsonPrimitive(5))))
            // a key this account really signed once, but not the one held here now (a replayed older
            // generation, or another wrapped key): nothing is signed
            fun signed(vararg change: Pair<String, JsonElement>): JsonObject {
                val e = changed(*change)
                return JsonObject(e + ("key_sig" to JsonPrimitive(AccountSync.signKey(acct, mine,
                    e.long("key_generation")!!, "k2a19", e.text("wrapped_key")!!))))
            }
            assertFalse(AccountSync.backfillKeySigPq(acct, s, mine, signed("key_generation" to JsonPrimitive(5))))
            val otherWrap = acct.wrapForSelf(ac.newVaultKey(), mine.fromHex())
            assertFalse(AccountSync.backfillKeySigPq(acct, s, mine, signed("wrapped_key" to JsonPrimitive(otherWrap))))
            // someone else's signature: not ours to add to
            assertFalse(AccountSync.backfillKeySigPq(acct, s, mine, changed("key_signer" to JsonPrimitive("bob"))))
            assertEquals("", pqSigOf(mine, "k2a19"))
            assertTrue(AccountSync.backfillKeySigPq(acct, s, mine, there))
        }
        assertTrue(pqSignedBy(mine, "k2a19", acct.keyset))
    }

    /** The phone's vault Team shared with dave and erin (PCs) while its PQ was off; dave has fetched it, erin not. */
    private fun sharedBeforePq(n: Int): Triple<OpenAccount, String, List<String>> {
        val names = listOf("k2a$n", "k2d$n", "k2e$n")
        val a = phone(names[0])
        pcAccount(names[1])
        pcAccount(names[2])
        val vault = team(a, names[1], names[2])
        pc("sync", mapOf("who" to names[1]))
        for (member in names) assertEquals("", pqSigOf(vault, member), member)
        return Triple(a, vault, names)
    }

    @Test fun backFillAlsoSignsTheCopiesThisAccountSignedForOthers() {
        needLab()
        val (a, vault, names) = sharedBeforePq(20)
        val (me, dave, erin) = names
        a.setPqProtection(true)
        val spy = Stand()
        session(a, spy) { AccountSync.reconcileVaults(a.account, it) }
        assertEquals(names.sorted(), spy.posted())
        for (member in names) {
            assertTrue(pqSignedBy(vault, member, a.account.keyset), member)
            assertEquals(true, pcSays(vault, member, me)["pq"], member)
        }
        val again = Stand()
        session(a, again) { AccountSync.reconcileVaults(a.account, it) }
        assertEquals(emptyList(), again.pqSigCalls())                     // once
        // erin's first fetch and a new PC of dave take their dual-signed key
        assertEquals(listOf("Router"), pcSites(erin, "Team"))
        val newPc = pc("sign_in_again", mapOf("who" to dave, "contacts" to listOf(me)))
        @Suppress("UNCHECKED_CAST")
        val team = (newPc["vaults"] as Map<String, Obj>).getValue("Team")
        assertEquals(listOf("Router"), Entries.accountsOf(Py.asObj(team["data"])!!).map { it["site"] })
        assertEquals(ac.b64(ac.mldsaPublicOf(a.account.keyset)), Py.asObj(newPc["mldsa"])!![me])
    }

    @Test fun backFillNeverTouchesACopySomeoneElseSigned() {
        needLab()
        val a = phone("k2a21")
        pcAccount("k2d21")
        pcAccount("k2e21")
        pc("make_vault", mapOf("who" to "k2d21", "name" to "Daves", "site" to "Shed", "password" to "sh3d"))
        pc("share", mapOf("who" to "k2d21", "name" to "Daves", "to" to "k2a21", "role" to AccountStore.ROLE_OWNER))
        sync(a)
        val vault = idOf(a, "Daves")
        a.share(vault, a.lookUp("k2e21"), AccountStore.ROLE_EDITOR)       // the phone signs erin's
        a.setPqProtection(true)
        val spy = Stand()
        session(a, spy) { AccountSync.reconcileVaults(a.account, it) }
        assertEquals(listOf("k2e21"), spy.posted())
        assertTrue(pqSignedBy(vault, "k2e21", a.account.keyset))
        for (member in listOf("k2d21", "k2a21")) {                         // dave signed these
            assertEquals("k2d21", entry(vault, member)["key_signer"], member)
            assertEquals("", pqSigOf(vault, member), member)
        }
    }

    @Test fun backFillSignsNoCopyTheServerChanged() {
        needLab()
        val (a, vault, names) = sharedBeforePq(22)
        val (_, dave, erin) = names
        val otherWrap = ac.wrapKey(a.lookUp(dave).publicKey, ac.newVaultKey(), vault.fromHex(), dave)
        val liar = Stand(members = { listing ->
            eachMember(listing) { m ->
                if (m.text("username") != dave) m
                else JsonObject(m + ("signed" to JsonObject(m["signed"]!!.jsonObject + ("wrapped_key" to JsonPrimitive(otherWrap)))))
            }
        })
        a.setPqProtection(true)
        session(a, liar) { AccountSync.reconcileVaults(a.account, it) }
        assertEquals(listOf(names[0], erin).sorted(), liar.posted())
        assertEquals("", pqSigOf(vault, dave))
    }

    /** Step 2b's fix on the PC (DESIGN-PQC.md §13), held here too: a listed copy whose wrapped key is junk is skipped. */
    @Test fun backFillSkipsAListedCopyWithAJunkWrappedKey() {
        needLab()
        val (a, vault, names) = sharedBeforePq(40)
        val (me, dave, erin) = names
        val liar = Stand(members = { listing ->
            eachMember(listing) { m ->
                if (m.text("username") != dave) m
                else JsonObject(m + ("signed" to JsonObject(m["signed"]!!.jsonObject + ("wrapped_key" to JsonPrimitive("not base64 !")))))
            }
        })
        a.setPqProtection(true)
        session(a, liar) { AccountSync.reconcileVaults(a.account, it) }   // does not stop
        assertEquals(listOf(me, erin).sorted(), liar.posted())
        assertEquals("", pqSigOf(vault, dave))
    }

    @Test fun theOwnCopyIsSignedOnlyFromWhatThisDeviceHolds() {
        needLab()
        val (a, vault, names) = sharedBeforePq(23)
        val me = names[0]
        // The listing offers the phone "its" copy: a wrap it did sign once, but not the key this phone holds.
        // Its own copy goes by /v2/me and the held key.
        val generation = a.account.vaultRecord(vault).long("key_generation") ?: 0L
        val stray = a.account.wrapForSelf(ac.newVaultKey(), vault.fromHex())
        val straySig = AccountSync.signKey(a.account, vault, generation, me, stray)
        val liar = Stand(members = { listing ->
            eachMember(listing) { m ->
                if (m.text("username") != me) m
                else JsonObject(m + ("signed" to JsonObject(mapOf("wrapped_key" to JsonPrimitive(stray),
                    "key_sig" to JsonPrimitive(straySig), "key_sig_pq" to JsonPrimitive("")))))
            }
        })
        a.setPqProtection(true)
        session(a, liar) { AccountSync.reconcileVaults(a.account, it) }
        assertEquals(names.sorted(), liar.posted())
        assertTrue(pqSignedBy(vault, me, a.account.keyset))
    }

    @Test fun backFillWaitsWhenTheListingIsOfAnotherGeneration() {
        needLab()
        val (a, _, names) = sharedBeforePq(24)
        val liar = Stand(members = { listing ->
            JsonObject(listing + ("key_generation" to JsonPrimitive((listing.long("key_generation") ?: 0L) + 1)))
        })
        a.setPqProtection(true)
        session(a, liar) { AccountSync.reconcileVaults(a.account, it) }
        assertEquals(listOf(names[0]), liar.posted())
    }

    @Test fun aServerWithoutSignedCopiesBackFillsTheOwnCopyOnly() {
        needLab()
        val (a, vault, names) = sharedBeforePq(25)
        val liar = Stand(members = { listing -> eachMember(listing) { JsonObject(it - "signed") } })
        a.setPqProtection(true)
        session(a, liar) { AccountSync.reconcileVaults(a.account, it) }
        assertEquals(listOf(names[0]), liar.posted())
        assertTrue(pqSignedBy(vault, names[0], a.account.keyset))
        for (member in names.drop(1)) assertEquals("", pqSigOf(vault, member), member)
    }

    @Test fun theBackFillEndpointRules() {
        needLab()
        val a = phone("k2a26")
        val b = phone("k2b26")
        a.setPqProtection(true)
        val vault = a.createVault("Team")
        sync(a)
        a.share(vault, a.lookUp("k2b26"), AccountStore.ROLE_EDITOR)
        val message = messageFor(vault, "k2b26")
        val sig = pqSigOf(vault, "k2b26")
        assertTrue(sig.isNotEmpty())
        // identical again: fine; another one: 409
        session(a) { it.putKeySigPq(vault, "k2b26", sig) }
        assertFailsWith<SyncError> { session(a) { it.putKeySigPq(vault, "k2b26", ac.signPq(a.account.keyset, message)) } }
        setPqSig(vault, "k2b26", "")
        // only the entry's key_signer may add it
        assertFailsWith<SyncError> { session(b) { it.putKeySigPq(vault, "k2b26", ac.signPq(b.account.keyset, message)) } }
        // not without a key_sig
        editEntry(vault, "k2b26") { it["key_sig"] = "" }
        assertFailsWith<SyncError> { session(a) { it.putKeySigPq(vault, "k2b26", sig) } }
        assertEquals("", pqSigOf(vault, "k2b26"))
    }

    @Test fun theServerSaysPq2() {
        needLab()
        val a = phone("k2a27")
        assertTrue(session(a) { it.hasPq2() })
    }

    // ===================================================================== E. the vectors every port is held to
    @Test fun thePqKeySigVectors() {
        val v = Json.parseToJsonElement(javaClass.getResource("/vectors.json")!!.readText(Charsets.UTF_8)).jsonObject
        val cases = v["pq_key_sigs"]!!.jsonArray.map { it.jsonObject }
        val good = cases.filter { it["valid"]!!.jsonPrimitive.content == "true" }
        val bad = cases.filter { it["valid"]!!.jsonPrimitive.content == "false" }
        assertEquals(cases.size, good.size + bad.size)
        assertTrue(good.size >= 3 && bad.size >= 5)
        fun JsonObject.s(key: String) = this[key]!!.jsonPrimitive.content
        fun JsonObject.b(key: String) = Base64.getDecoder().decode(s(key))
        for (c in good) {
            val message = AccountSync.keyMessage(c.s("vault_hex"), c.s("generation").toLong(), c.s("member"),
                c.s("wrapped"), c.s("signer"))
            assertContentEquals(c.b("message"), message)
            assertTrue(ac.verify(c.b("signing_key"), message, c.s("key_sig")))
        }
        for (c in cases) {
            assertEquals(c in good, ac.verifyPq(c.b("mldsa_public"), c.b("message"), c.s("key_sig_pq")), c.s("why"))
        }
    }
}
