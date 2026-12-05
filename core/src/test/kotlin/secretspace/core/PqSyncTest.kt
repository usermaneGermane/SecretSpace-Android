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
 * parts D to F): the switch and publishing, contacts' PQ keys, which wraps
 * are written, the Members marks and "Upgrade to post-quantum" -- against
 * the real server (tools/lab_server.py), with PCs running the PC's own code
 * opening what the phone wrapped. Every test makes its own accounts: PQ
 * keys, once on a server, stay there.
 *
 * An older server is stood in for by an [AccountServer] that hides "pq1"
 * from /health, or the "wrap" field from /members (the PC's tests
 * monkeypatch the same two answers).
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

    /** An account on a PC only. */
    private fun pcAccount(who: String, pq: Boolean = false): Obj {
        pc("new_account", mapOf("who" to who))
        return if (pq) pc("pq_on", mapOf("who" to who)) else emptyMap<String, Any?>().toMutableMap()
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

    /** An older server, or one that lies: [hidePq] drops "pq1", [members] / [keys] rewrite those answers. */
    private inner class Stand(
        val hidePq: Boolean = false,
        val members: ((JsonObject) -> JsonObject)? = null,
        val keys: ((JsonObject) -> JsonObject)? = null,
    ) : AccountServer(url, ca) {
        override fun health(): JsonObject {
            val found = super.health()
            if (!hidePq) return found
            return JsonObject(found + ("features" to JsonArray((found["features"] as JsonArray)
                .filter { it.jsonPrimitive.content != FEATURE_PQ })))
        }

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
    private val CLASSIC = 2 to 93

    private fun marks(open: OpenAccount, vaultId: String, server: AccountServer? = null) =
        session(open, server) { AccountSync.listMembers(open.account, it, vaultId) }.associate { it.username to it.wrap }

    private fun offered(open: OpenAccount, vaultId: String, server: AccountServer? = null) =
        session(open, server) { AccountSync.pqUpgradeOffered(open.account, it, vaultId) }

    private fun me(open: OpenAccount) = session(open) { it.me() }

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

    // ===================================================================== D. the switch, publishing, contacts
    @Test fun theSwitchIsOffByDefaultAndNothingIsPublished() {
        needLab()
        val a = phone("pqa1")
        assertFalse(a.account.pqEnabled)
        assertFalse(a.account.pqReady)
        assertTrue(a.pqHint().startsWith("Off."))
        sync(a)
        assertEquals("", me(a).text("mlkem_public"))
        assertFalse(a.account.pqPublished)
    }

    @Test fun turningItOnPublishesOnce() {
        needLab()
        val a = phone("pqa2")
        assertEquals("published", a.setPqProtection(true))
        assertTrue(a.account.pqEnabled && a.account.pqPublished && a.account.pqReady)
        assertEquals(ac.b64(ac.mlkemPublicOf(a.account.keyset)), me(a).text("mlkem_public"))
        assertEquals(ac.b64(ac.mldsaPublicOf(a.account.keyset)), me(a).text("mldsa_public"))
        assertEquals("On. New vault keys are protected against quantum computers.", a.pqHint())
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
        // Turning it off only stops new hybrid wraps to oneself; the keys stay.
        assertEquals("off", a.setPqProtection(false))
        assertFalse(a.account.pqReady)
        assertTrue(a.account.pqPublished)
        assertTrue(a.pqHint().startsWith("Off."))
    }

    @Test fun aServerWithoutPq1KeepsTheSwitchOff() {
        needLab()
        val a = phone("pqa3")
        val e = assertFailsWith<SyncError> { AccountSync.setPqProtection(a.account, true, Stand(hidePq = true)) }
        assertContains(e.message!!, "post-quantum")
        assertEquals(AccountServer.PQ_TOO_OLD, e.message)
        assertFalse(a.account.pqEnabled)
        assertEquals("", me(a).text("mlkem_public"))
        // and a sync with such a server publishes nothing either
        a.account.setPqEnabled(true)
        session(a, Stand(hidePq = true)) { AccountSync.reconcileVaults(a.account, it) }
        assertEquals("", me(a).text("mlkem_public"))
        assertFalse(a.account.pqReady)
    }

    @Test fun theSwitchOnPublishesAtTheNextSyncWhenSetOffline() {
        needLab()
        val a = phone("pqa4")
        a.account.setPqEnabled(true)                    // e.g. turned on, then a sync
        assertFalse(a.account.pqPublished)
        assertEquals("On. Your keys are published at the next sync.", a.pqHint())
        sync(a)
        assertTrue(a.account.pqPublished)
        assertEquals(ac.b64(ac.mlkemPublicOf(a.account.keyset)), me(a).text("mlkem_public"))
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
        a.trust(keys)
        assertEquals(bob["mlkem_public"], a.account.contact("pqb5")!!.mlkemPublic?.let { ac.b64(it) })
        val plain = a.lookUp("pqc5")
        assertNull(plain.mlkemPublic)
        assertEquals("", plain.pqWarning)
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
        for (liar in listOf(swapped, broken)) {
            val keys = session(a, liar) { AccountSync.lookupContact(a.account, it, "pqb6") }
            assertNull(keys.mlkemPublic)
            assertNull(keys.mldsaPublic)
            assertContains(keys.pqWarning, "do not check out")
            AccountSync.trustContact(a.account, keys, true)
            assertNull(a.account.contact("pqb6")!!.mlkemPublic)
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

    /** A contact first seen without PQ keys who turns them on later: a Change key remembers them, still checked. */
    @Test fun aKnownContactsNewPqKeysAreNotedNotAChange() {
        needLab()
        val a = phone("pqa8n")
        pcAccount("pqb8n")
        val vault = team(a, "pqb8n")
        assertNull(a.account.contact("pqb8n")!!.mlkemPublic)
        assertTrue(a.account.contact("pqb8n")!!.verified)
        pc("pq_on", mapOf("who" to "pqb8n"))
        assertEquals("known", a.lookUp("pqb8n").status, "some where there were none is not a change")
        a.changeKey(vault)
        val seen = a.account.contact("pqb8n")!!
        assertNotNull(seen.mlkemPublic)
        assertTrue(seen.verified, "noting the PQ keys keeps the compared fingerprint")
    }

    // ===================================================================== E. which wraps are written
    @Test fun ownVaultsAreHybridOnlyWhenTheSwitchIsOn() {
        needLab()
        val a = phone("pqa8")
        val classic = a.createVault("Before")
        sync(a)
        assertEquals(CLASSIC, wraps(classic)["pqa8"])
        a.setPqProtection(true)
        val made = a.createVault("After")
        assertEquals("pq", ac.wrapKind(a.account.vaultRecord(made).text("wrapped_key")!!))
        sync(a)
        assertEquals(PQ, wraps(made)["pqa8"])
        assertEquals("classic", ac.wrapKind(a.account.vaultRecord(classic).text("wrapped_key")!!))
        // both still open and sync -- and the account's PC opens the vault the phone wrapped post-quantum
        a.add(classic, "Site 1", "me", "s1")
        a.add(made, "Site 2", "me", "s2")
        sync(a)
        assertEquals(listOf("Site 1"), pcSites("pqa8", "Before"))
        assertEquals(listOf("Site 2"), pcSites("pqa8", "After"))
        assertEquals("pq", pc("wrap_kind_held", mapOf("who" to "pqa8", "name" to "After"))["kind"])
    }

    @Test fun aVaultMadeHereGoesClassicToAServerWithoutPq1() {
        needLab()
        val a = phone("pqa9")
        a.setPqProtection(true)
        val made = a.createVault("Box")
        assertEquals("pq", ac.wrapKind(a.account.vaultRecord(made).text("wrapped_key")!!))
        session(a, Stand(hidePq = true)) { AccountSync.reconcileVaults(a.account, it) }
        assertEquals(CLASSIC, wraps(made)["pqa9"])
        assertEquals("classic", ac.wrapKind(a.account.vaultRecord(made).text("wrapped_key")!!))
        assertEquals(emptyList(), Entries.accountsOf(a.account.vaultFile(made).load()))
    }

    @Test fun shareWritesHybridToAPqContactAndClassicToOthers() {
        needLab()
        val a = phone("pqa10")
        pcAccount("pqb10", pq = true)
        pcAccount("pqc10")
        val vault = team(a, "pqb10", "pqc10")
        val w = wraps(vault)
        assertEquals(PQ, w["pqb10"])
        assertEquals(CLASSIC, w["pqc10"])
        assertEquals(CLASSIC, w["pqa10"])                   // the phone's own switch is off
        assertEquals(listOf("Router"), pcSites("pqb10", "Team"))
        assertEquals(listOf("Router"), pcSites("pqc10", "Team"))
        assertEquals("pq", pc("wrap_kind_held", mapOf("who" to "pqb10", "name" to "Team"))["kind"])
        assertEquals(mapOf("pqa10" to "classic", "pqb10" to "pq", "pqc10" to "classic"), marks(a, vault))
    }

    @Test fun aServerWithoutPq1GetsClassicWraps() {
        needLab()
        val a = phone("pqa11")
        pcAccount("pqb11", pq = true)
        val vault = a.createVault("Team")
        sync(a)
        val keys = a.lookUp("pqb11")
        assertNotNull(keys.mlkemPublic)
        session(a, Stand(hidePq = true)) { AccountSync.shareVault(a.account, it, vault, keys, AccountStore.ROLE_EDITOR) }
        assertEquals(CLASSIC, wraps(vault)["pqb11"])
    }

    @Test fun upgradeIsOfferedOnlyWhenEveryoneIsReadyAndRotatesHybrid() {
        needLab()
        val a = phone("pqa12")
        pcAccount("pqb12")
        val vault = team(a, "pqb12")
        assertFalse(a.membersAndUpgrade(vault).second, "nobody has PQ keys")
        a.setPqProtection(true)
        assertFalse(offered(a, vault), "bob has none")
        // bob's own vault, shared with the phone's account as an editor while its wraps are still classic
        pc("make_vault", mapOf("who" to "pqb12", "name" to "Bob's", "site" to "Locker", "password" to "l0ck"))
        pc("share", mapOf("who" to "pqb12", "name" to "Bob's", "to" to "pqa12", "role" to AccountStore.ROLE_EDITOR))
        sync(a)
        pc("pq_on", mapOf("who" to "pqb12"))
        assertTrue(offered(a, vault))
        assertTrue(a.membersAndUpgrade(vault).second)
        assertFalse(offered(a, a.account.personalId), "never the personal vault")
        a.account.setPqEnabled(false)
        assertFalse(offered(a, vault), "not once the phone's switch is off")
        a.account.setPqEnabled(true)
        assertFalse(offered(a, vault, Stand(hidePq = true)), "not with a server without pq1")
        // Not for an editor: in bob's vault everyone has PQ keys and bob's own copy is still classic (the phone's
        // is hybrid: its switch was on when bob shared) -- only bob may upgrade it
        val bobs = a.vaults().single { it.name == "Bob's" }.id
        assertEquals(mapOf("pqa12" to "pq", "pqb12" to "classic"), marks(a, bobs))
        assertFalse(offered(a, bobs))
        // Old classic wraps still open meanwhile.
        assertEquals("classic", ac.wrapKind(a.account.vaultRecord(vault).text("wrapped_key")!!))
        a.add(vault, "Printer", "me", "pr1nt")
        sync(a)
        // Pressing it is Change key, which now writes hybrid wraps for everyone.
        a.changeKey(vault)
        assertEquals(mapOf("pqa12" to PQ, "pqb12" to PQ), wraps(vault))
        assertFalse(offered(a, vault))
        assertEquals(listOf("Printer", "Router"), pcSites("pqb12", "Team").map { it as String }.sorted())
        assertEquals("pq", pc("wrap_kind_held", mapOf("who" to "pqb12", "name" to "Team"))["kind"])
        // after the upgrade every member shows pq, by the server's word alone
        a.account.markVault(vault, "wrap_kinds" to JsonObject(emptyMap()))
        assertEquals(mapOf("pqa12" to "pq", "pqb12" to "pq"), marks(a, vault))
        // and the phone's own copy opens with the new key
        assertEquals(setOf("Printer", "Router"), Entries.accountsOf(a.account.vaultFile(vault).load()).map { it["site"] }.toSet())
    }

    @Test fun rotateStaysClassicForAMemberWithoutPqKeys() {
        needLab()
        val a = phone("pqa13")
        pcAccount("pqb13")
        pcAccount("pqc13")
        a.setPqProtection(true)
        val vault = team(a, "pqb13", "pqc13")
        pc("pq_on", mapOf("who" to "pqb13"))
        assertFalse(offered(a, vault), "carol has no PQ keys")
        a.changeKey(vault)
        val w = wraps(vault)
        assertEquals(listOf(PQ, PQ, CLASSIC), listOf(w["pqa13"], w["pqb13"], w["pqc13"]))
        assertEquals(listOf("Router"), pcSites("pqc13", "Team"))
        assertEquals(listOf("Router"), pcSites("pqb13", "Team"))
    }

    // ===================================================================== F. the server's "wrap" per member, and without it
    @Test fun theServersWrapFieldMarksEveryMember() {
        needLab()
        val a = phone("pqa14")
        pcAccount("pqb14", pq = true)
        pcAccount("pqc14")
        a.setPqProtection(true)
        val vault = team(a, "pqb14", "pqc14")
        a.changeKey(vault)                                   // the phone + bob hybrid, carol classic
        a.account.markVault(vault, "wrap_kinds" to JsonObject(emptyMap()))   // forget what this phone wrote
        assertEquals(mapOf("pqa14" to "pq", "pqb14" to "pq", "pqc14" to "classic"), marks(a, vault))
    }

    @Test fun theServerFieldWinsOverWhatThisPhoneRemembers() {
        needLab()
        val a = phone("pqa15")
        pcAccount("pqb15")
        a.setPqProtection(true)
        val vault = team(a, "pqb15")
        pc("pq_on", mapOf("who" to "pqb15"))
        // A stale local note says bob is pq; the server says classic.
        a.account.markVault(vault, "wrap_kinds" to JsonObject(mapOf("pqb15" to JsonPrimitive("pq"))))
        assertEquals("classic", marks(a, vault)["pqb15"])
        assertTrue(offered(a, vault))
    }

    @Test fun withoutTheFieldOnlyThisPhonesKnowledgeCounts() {
        needLab()
        val a = phone("pqa16")
        pcAccount("pqb16", pq = true)
        a.setPqProtection(true)
        val vault = team(a, "pqb16")
        a.changeKey(vault)
        val old = Stand(members = { listing -> eachMember(listing) { JsonObject(it - "wrap") } })
        assertEquals(mapOf("pqa16" to "pq", "pqb16" to "pq"), marks(a, vault, old))   // wrote them
        assertFalse(offered(a, vault, old))
        a.account.markVault(vault, "wrap_kinds" to JsonObject(emptyMap()))
        assertEquals(mapOf("pqa16" to "pq", "pqb16" to ""), marks(a, vault, old))     // unknown
        assertTrue(offered(a, vault, old), "unknown counts as not pq")
    }

    @Test fun anEmptyServerWrapIsUnknownNotThisPhonesGuess() {
        needLab()
        val a = phone("pqa17")
        pcAccount("pqb17", pq = true)
        a.setPqProtection(true)
        val vault = team(a, "pqb17")
        a.changeKey(vault)
        assertEquals("pq", a.account.vaultRecord(vault)["wrap_kinds"]!!.jsonObject.text("pqb17"))
        val blank = Stand(members = { listing ->
            eachMember(listing) { if (it.text("username") == "pqb17") JsonObject(it + ("wrap" to JsonPrimitive(""))) else it }
        })
        assertEquals("", marks(a, vault, blank)["pqb17"])
        assertTrue(offered(a, vault, blank))
    }

    /** Another server (not the same one at a new address) forgets what the old one had (accounts.set_server). */
    @Test fun anotherServerForgetsThatItHadTheKeys() {
        needLab()
        val a = phone("pqa18")
        a.setPqProtection(true)
        val vault = team(a)
        assertTrue(a.account.pqPublished)
        assertNotNull(a.account.vaultRecord(vault)["wrap_kinds"])
        a.account.setServer("https://127.0.0.1:1", ca)
        assertFalse(a.account.pqPublished)
        assertFalse(a.account.pqReady)
        assertNull(a.account.vaultRecord(vault)["wrap_kinds"])
        assertTrue(a.account.pqEnabled, "the switch is the user's: it stays")
    }
}
