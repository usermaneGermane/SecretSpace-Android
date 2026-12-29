package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue
import secretspace.core.Disk.text
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import secretspace.core.AccountCrypto as ac

/**
 * Post-quantum protection, step 1, end to end (the PC's tests/test_pq.py,
 * parts D to F, as SecretSpace 5.0 has them: always on, no switch):
 * publishing, contacts' PQ keys, only hybrid wraps written, the Members
 * marks -- against the real server (tools/lab_server.py), with PCs running
 * the PC's own code opening what the phone wrapped. Every test makes its
 * own accounts: PQ keys, once on a server, stay there.
 *
 * A server that lies or leaves the "wrap" field out of /members is stood in
 * for by an [AccountServer] that rewrites those answers (the PC's tests
 * monkeypatch the same); an account without PQ keys by the lab dropping
 * them from the server's record (drop_pq_keys).
 */
class PqSyncTest {
    private val labFile = System.getenv("SECRETSPACE_LAB")?.takeIf { it.isNotEmpty() }
    private val lab by lazy { Json.parseToJsonElement(File(labFile!!).readText(Charsets.UTF_8)).jsonObject }
    private val url get() = lab["url"]!!.jsonPrimitive.content
    private val ca get() = lab["ca_file"]!!.jsonPrimitive.content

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
        val store = AccountStore(Files.createTempDirectory("pq-$who").toFile(), PasswordSecretStore(1, 64, 1))
        val signed = AccountSync.signIn(store, url, ca, who, made["password"] as String, made["secret_key_text"] as String)
        return OpenAccount(signed.account).also { it.load() }
    }

    /** An account on a PC only; without [pq] the server holds no PQ keys for it (an app before 5.0 never published them). */
    private fun pcAccount(who: String, pq: Boolean = false): Obj {
        pc("new_account", mapOf("who" to who))
        if (pq) return pc("pq_on", mapOf("who" to who))
        pc("drop_pq_keys", mapOf("who" to who))
        return emptyMap<String, Any?>().toMutableMap()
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
    /** A server that lies: [members] / [keys] rewrite those answers (the PC's tests monkeypatch the same). */
    private inner class Stand(
        val members: ((JsonObject) -> JsonObject)? = null,
        val keys: ((JsonObject) -> JsonObject)? = null,
    ) : AccountServer(url, ca) {
        override fun members(vaultId: String): JsonObject = super.members(vaultId).let { members?.invoke(it) ?: it }
        override fun publicKeys(username: String): JsonObject = super.publicKeys(username).let { keys?.invoke(it) ?: it }
    }

    private fun eachMember(listing: JsonObject, change: (JsonObject) -> JsonObject) = JsonObject(listing +
        ("members" to JsonArray((listing["members"] as JsonArray).map { change(it as JsonObject) })))

    /** Each member's stored wrapped key on the server: (first byte, length). */
    private fun wraps(vaultId: String): Map<String, Pair<Int, Int>> =
        Py.asObj(pc("wraps", mapOf("vault" to vaultId))["wraps"])!!.mapValues { (_, v) ->
            (v as List<*>).let { (it[0] as Number).toInt() to (it[1] as Number).toInt() }
        }

    private val PQ = 3 to 1181

    private fun marks(open: OpenAccount, vaultId: String, server: AccountServer? = null) =
        session(open, server) { AccountSync.listMembers(open.account, it, vaultId) }.associate { it.username to it.wrap }

    private fun due(open: OpenAccount, vaultId: String, server: AccountServer? = null) =
        session(open, server) { AccountSync.pqUpgradeDue(open.account, it, vaultId) }

    private fun me(open: OpenAccount) = session(open) { it.me() }

    private fun generation(vaultId: String): Long =
        (Py.asObj(pc("members_get", mapOf("vault" to vaultId))["members"])!!["key_generation"] as? Number)?.toLong() ?: 0L

    /** This phone forgets [who]'s PQ keys (as one that met them before they had any), keeping the rest. */
    private fun forgetPqKeys(open: OpenAccount, who: String) {
        val seen = open.account.contact(who)!!
        open.account.rememberContact(who, seen.publicKey, seen.signingKey, seen.verified)
    }

    @Suppress("UNCHECKED_CAST")
    private fun pcSites(who: String, vault: String): List<Any?> {
        val vaults = Py.asObj(pc("sync", mapOf("who" to who))["vaults"])!! as Map<String, Obj>
        return Entries.accountsOf(Py.asObj(vaults.getValue(vault)["data"])!!).map { it["site"] }
    }

    /** A vault of [open]'s with one entry, on the server, shared with [with] as editors. */
    private fun team(open: OpenAccount, vararg with: String): String {
        val team = open.createVault("Team")
        open.add(team, "Router", "me", "r0uter")
        sync(open)
        for (who in with) open.share(team, open.lookUp(who), AccountStore.ROLE_EDITOR)
        return team
    }

    // ===================================================================== D. publishing, contacts (5.0: always on)
    @Test fun theKeysArePublishedWithTheSignUpAndNeverAgain() {
        needLab()
        val a = phone("pqa2")
        assertTrue(a.account.pqEnabled && a.account.pqPublished && a.account.pqReady && a.account.pqKeysSeen)
        assertEquals(ac.b64(ac.mlkemPublicOf(a.account.keyset)), me(a).text("mlkem_public"))
        assertEquals(ac.b64(ac.mldsaPublicOf(a.account.keyset)), me(a).text("mldsa_public"))
        assertEquals("Always on. Your post-quantum keys are on the server; vault keys are wrapped with X25519 + " +
            "ML-KEM-768 and signed with Ed25519 + ML-DSA-65.", a.pqHint())
        var puts = 0
        repeat(2) {
            val counting = object : AccountServer(url, ca) {
                override fun putPqKeys(fields: Map<String, String>) {
                    puts++
                    super.putPqKeys(fields)
                }
            }
            session(a, counting) { AccountSync.reconcileVaults(a.account, it) }
        }
        assertEquals(0, puts, "the server has them: not again")
        // ... and the server refuses other keys for the account
        assertFailsWith<SyncError> { session(a) { it.putPqKeys(ac.signPqKeys(ac.newKeyset(), "pqa2")) } }
    }

    @Test fun aContactsPqKeysAreCheckedAndRemembered() {
        needLab()
        val a = phone("pqa5")
        val bob = pcAccount("pqb5", pq = true)
        pcAccount("pqc5")
        val keys = a.lookUp("pqb5")
        assertEquals(bob["mlkem_public"], keys.mlkemPublic?.let { ac.b64(it) })
        assertEquals(bob["mldsa_public"], keys.mldsaPublic?.let { ac.b64(it) })
        assertEquals("", keys.pqWarning)
        assertTrue(keys.fingerprintV2)
        a.trust(keys)
        assertEquals(bob["mlkem_public"], a.account.contact("pqb5")!!.mlkemPublic?.let { ac.b64(it) })
        val plain = a.lookUp("pqc5")
        assertNull(plain.mlkemPublic)
        assertEquals("", plain.pqWarning)
        assertFalse(plain.fingerprintV2)
    }

    @Test fun aForgedPqSignatureMeansNoPqKeys() {
        needLab()
        val a = phone("pqa6")
        pcAccount("pqb6", pq = true)
        // A server that swaps in its own ML-KEM key (and signs with its own ML-DSA key) cannot make bob's
        // Ed25519 key vouch for it; one that only breaks the ML-DSA proof is caught as well.
        val forged = ac.signPqKeys(ac.newKeyset(), "pqb6")
        val swapped = Stand(keys = { reply ->
            JsonObject(reply + listOf("mlkem_public", "mldsa_public", "pq_sig_mldsa")
                .associateWith { JsonPrimitive(forged.getValue(it)) })
        })
        val broken = Stand(keys = { reply ->
            val sig = ac.unb64(reply.text("pq_sig_mldsa"), "x").also { it[100] = (it[100].toInt() xor 1).toByte() }
            JsonObject(reply + ("pq_sig_mldsa" to JsonPrimitive(ac.b64(sig))))
        })
        val vault = a.createVault("Team")
        sync(a)
        for (liar in listOf(swapped, broken)) {
            val keys = session(a, liar) { AccountSync.lookupContact(a.account, it, "pqb6") }
            assertNull(keys.mlkemPublic)
            assertNull(keys.mldsaPublic)
            assertContains(keys.pqWarning, "do not check out")
            AccountSync.trustContact(a.account, keys, true)
            assertNull(a.account.contact("pqb6")!!.mlkemPublic)
            // ... and 5.0 does not share with keys like that
            val e = assertFailsWith<SyncError> {
                session(a, liar) { AccountSync.shareVault(a.account, it, vault, keys, AccountStore.ROLE_EDITOR) }
            }
            assertContains(e.message!!, "no post-quantum keys")
        }
        // the honest answer is taken
        assertNotNull(a.lookUp("pqb6").mlkemPublic)
    }

    @Test fun changedPqKeysOfAKnownContactAreAChange() {
        needLab()
        val a = phone("pqa7")
        pcAccount("pqb7", pq = true)
        a.trust(a.lookUp("pqb7"))
        assertEquals("known", a.lookUp("pqb7").status)
        val gone = Stand(keys = { reply ->               // PQ keys gone: a downgrade
            JsonObject(reply + listOf("mlkem_public", "mldsa_public", "pq_sig", "pq_sig_mldsa")
                .associateWith { JsonPrimitive("") })
        })
        val again = session(a, gone) { AccountSync.lookupContact(a.account, it, "pqb7") }
        assertEquals("changed", again.status)
        assertFalse(again.verified)
    }

    /**
     * A contact first seen without PQ keys who has them later is no change of
     * keys; but the fingerprint covers them, so from 5.4.0 (SEC-67) a new vault
     * key waits until it is compared once more.
     */
    @Test fun aKnownContactsNewPqKeysAreNotAChangeButAreChecked() {
        needLab()
        val a = phone("pqa8n")
        pcAccount("pqb8n", pq = true)
        val vault = team(a, "pqb8n")
        forgetPqKeys(a, "pqb8n")                         // as a phone that met bob before he had PQ keys
        assertNull(a.account.contact("pqb8n")!!.mlkemPublic)
        assertTrue(a.account.contact("pqb8n")!!.verified)
        assertEquals("known", a.lookUp("pqb8n").status, "some where there were none is not a change")
        assertFailsWith<MembersNotConfirmed> { a.changeKey(vault) }
        a.confirmMember(vault, a.lookUp("pqb8n"))
        a.changeKey(vault)
        val seen = a.account.contact("pqb8n")!!
        assertNotNull(seen.mlkemPublic)
        assertTrue(seen.verified)
    }

    // ===================================================================== E. only hybrid wraps are written (5.0)
    @Test fun ownVaultsAreHybrid() {
        needLab()
        val a = phone("pqa8")
        val made = a.createVault("Box")
        assertEquals("pq", ac.wrapKind(a.account.vaultRecord(made).text("wrapped_key")!!))
        sync(a)
        assertEquals(PQ, wraps(made)["pqa8"])
        // it syncs -- and the account's PC opens the vault the phone wrapped post-quantum
        a.add(made, "Site", "me", "s1")
        sync(a)
        assertEquals(listOf("Site"), pcSites("pqa8", "Box"))
        assertEquals("pq", pc("wrap_kind_held", mapOf("who" to "pqa8", "name" to "Box"))["kind"])
    }

    /** A vault made by an older SecretSpace on this phone and never synced: its key never left, so it goes up hybrid. */
    @Test fun aVaultMadeHereWithAClassicKeyGoesUpHybrid() {
        needLab()
        val a = phone("pqa9")
        val made = a.createVault("Box")
        val file = a.account.vaultFile(made)
        a.account.markVault(made, "wrapped_key" to JsonPrimitive(a.account.wrapForSelf(file.vaultKey, file.id, false)))
        assertEquals("classic", ac.wrapKind(a.account.vaultRecord(made).text("wrapped_key")!!))
        sync(a)
        assertEquals(PQ, wraps(made)["pqa9"])
        assertEquals("pq", ac.wrapKind(a.account.vaultRecord(made).text("wrapped_key")!!))
        assertEquals(emptyList(), Entries.accountsOf(a.account.vaultFile(made).load()))
    }

    @Test fun shareWritesHybridAndRefusesAnAccountWithoutPqKeys() {
        needLab()
        val a = phone("pqa10")
        pcAccount("pqb10", pq = true)
        pcAccount("pqc10")
        val vault = team(a, "pqb10")
        val e = assertFailsWith<SyncError> { a.share(vault, a.lookUp("pqc10"), AccountStore.ROLE_EDITOR) }
        assertContains(e.message!!, "has no post-quantum keys yet")
        assertEquals(AccountSync.noPqKeys("pqc10"), e.message)
        val w = wraps(vault)
        assertEquals(setOf("pqa10", "pqb10"), w.keys)
        assertEquals(PQ, w["pqb10"])
        assertEquals(PQ, w["pqa10"])
        assertEquals(listOf("Router"), pcSites("pqb10", "Team"))
        assertEquals("pq", pc("wrap_kind_held", mapOf("who" to "pqb10", "name" to "Team"))["kind"])
        assertEquals(mapOf("pqa10" to "pq", "pqb10" to "pq"), marks(a, vault))
    }

    @Test fun changeKeyWritesHybridForEveryone() {
        needLab()
        val a = phone("pqa12")
        pcAccount("pqb12", pq = true)
        val vault = team(a, "pqb12")
        a.add(vault, "Printer", "me", "pr1nt")
        sync(a)
        a.changeKey(vault)
        assertEquals(mapOf("pqa12" to PQ, "pqb12" to PQ), wraps(vault))
        assertFalse(due(a, vault))
        assertEquals(listOf("Printer", "Router"), pcSites("pqb12", "Team").map { it as String }.sorted())
        assertEquals("pq", pc("wrap_kind_held", mapOf("who" to "pqb12", "name" to "Team"))["kind"])
        a.account.markVault(vault, "wrap_kinds" to JsonObject(emptyMap()))
        assertEquals(mapOf("pqa12" to "pq", "pqb12" to "pq"), marks(a, vault))
        assertEquals(setOf("Printer", "Router"), Entries.accountsOf(a.account.vaultFile(vault).load()).map { it["site"] }.toSet())
    }

    @Test fun changeKeyStopsForAMemberWithoutPqKeys() {
        needLab()
        val a = phone("pqa13")
        pcAccount("pqb13", pq = true)
        val vault = team(a, "pqb13")
        pc("drop_pq_keys", mapOf("who" to "pqb13"))
        forgetPqKeys(a, "pqb13")
        val before = generation(vault)
        val e = assertFailsWith<SyncError> { a.changeKey(vault) }
        assertContains(e.message!!, "has no post-quantum keys yet")
        assertEquals(before, generation(vault))
    }

    // ===================================================================== F. the server's "wrap" per member, and without it
    @Test fun theServersWrapFieldMarksEveryMember() {
        needLab()
        val a = phone("pqa14")
        pcAccount("pqb14", pq = true)
        val vault = team(a, "pqb14")
        a.account.markVault(vault, "wrap_kinds" to JsonObject(emptyMap()))   // forget what this phone wrote
        assertEquals(mapOf("pqa14" to "pq", "pqb14" to "pq"), marks(a, vault))
        assertFalse(due(a, vault))
    }

    @Test fun theServerFieldWinsOverWhatThisPhoneRemembers() {
        needLab()
        val a = phone("pqa15")
        pcAccount("pqb15", pq = true)
        val vault = team(a, "pqb15")
        // A stale local note says bob is classic; the server says pq.
        a.account.markVault(vault, "wrap_kinds" to JsonObject(mapOf("pqb15" to JsonPrimitive("classic"))))
        assertEquals("pq", marks(a, vault)["pqb15"])
        assertFalse(due(a, vault))
    }

    @Test fun withoutTheFieldOnlyThisPhonesKnowledgeCounts() {
        needLab()
        val a = phone("pqa16")
        pcAccount("pqb16", pq = true)
        val vault = team(a, "pqb16")
        val old = Stand(members = { listing -> eachMember(listing) { JsonObject(it - "wrap") } })
        assertEquals(mapOf("pqa16" to "pq", "pqb16" to "pq"), marks(a, vault, old))   // wrote them
        assertFalse(due(a, vault, old))
        a.account.markVault(vault, "wrap_kinds" to JsonObject(emptyMap()))
        assertEquals(mapOf("pqa16" to "pq", "pqb16" to ""), marks(a, vault, old))     // unknown
        assertTrue(due(a, vault, old), "unknown counts as not pq")
    }

    @Test fun anEmptyServerWrapIsUnknownNotThisPhonesGuess() {
        needLab()
        val a = phone("pqa17")
        pcAccount("pqb17", pq = true)
        val vault = team(a, "pqb17")
        assertEquals("pq", a.account.vaultRecord(vault)["wrap_kinds"]!!.jsonObject.text("pqb17"))
        val blank = Stand(members = { listing ->
            eachMember(listing) { if (it.text("username") == "pqb17") JsonObject(it + ("wrap" to JsonPrimitive(""))) else it }
        })
        assertEquals("", marks(a, vault, blank)["pqb17"])
        assertTrue(due(a, vault, blank))
    }

    /** Another server (not the same one at a new address) forgets what the old one had (accounts.set_server). */
    @Test fun anotherServerForgetsThatItHadTheKeys() {
        needLab()
        val a = phone("pqa18")
        val vault = team(a)
        assertTrue(a.account.pqPublished && a.account.pqKeysSeen)
        assertNotNull(a.account.vaultRecord(vault)["wrap_kinds"])
        a.account.setServer("https://127.0.0.1:1", ca)
        assertFalse(a.account.pqPublished)
        assertFalse(a.account.pqKeysSeen)
        assertNull(a.account.vaultRecord(vault)["wrap_kinds"])
        assertTrue(a.account.pqEnabled && a.account.pqReady, "5.0: always on")
    }
}
