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
import secretspace.core.Disk.text
import java.io.File
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import secretspace.core.AccountCrypto as ac

/**
 * SecretSpace 5.0: post-quantum only (DESIGN-PQC.md §14, "Clients 5.0.0"
 * items 1-9; owner decisions V and U) -- the PC's tests/test_v5.py, against
 * the real 5.0 server (tools/lab_server.py), with PCs running the PC's own
 * 5.0 code on the other side.
 *
 * - 1: no switch: post-quantum is always on; keys are published at sign-up
 *   and at the first sync of an account that has none on the server;
 * - 2: only hybrid wraps, always with key_sig_pq; every batch sealed;
 * - 3: key_sig_pq required when the signer's PQ keys are known here;
 * - 4: Activity marks: post-quantum / not sealed yet / classic;
 * - 5: an owner's sync upgrades its vaults by itself (U);
 * - 6: fingerprint v2;
 * - 7: sharing refuses accounts without PQ keys;
 * - 8: a direct jump from 4.14-style data (no PQ at all) works.
 *
 * Where a world from before post-quantum is needed, it is built with 5.0 and
 * then the server's files, the PCs' account files (the lab's to_4_14) and
 * this phone's account file are taken back to what SecretSpace 4.14 / the
 * Android app 1.0 left.
 */
class V5Test {
    private val labFile = System.getenv("SECRETSPACE_LAB")?.takeIf { it.isNotEmpty() }
    private val lab by lazy { Json.parseToJsonElement(File(labFile!!).readText(Charsets.UTF_8)).jsonObject }
    private val url get() = lab["url"]!!.jsonPrimitive.content
    private val ca get() = lab["ca_file"]!!.jsonPrimitive.content
    private val code get() = lab["sign_up_code"]!!.jsonPrimitive.content
    private val PQ_FIELDS = listOf("mlkem_public", "mldsa_public", "pq_sig", "pq_sig_mldsa")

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

    /** A phone with one account on it: its folder, the master password, and the open account. */
    private class Phone(val store: AccountStore, val password: String, var open: OpenAccount) {
        val account get() = open.account
        val name get() = open.account.username
    }

    /** An account made on a PC (that PC stays in the lab), signed in on a fresh phone. */
    private fun phone(who: String): Phone = signIn(who, pc("new_account", mapOf("who" to who)))

    private fun signIn(who: String, made: Obj): Phone {
        val store = AccountStore(Files.createTempDirectory("v5-$who").toFile(), PasswordSecretStore(1, 64, 1))
        val password = made["password"] as String
        val signed = AccountSync.signIn(store, url, ca, who, password, made["secret_key_text"] as String)
        return Phone(store, password, OpenAccount(signed.account).also { it.load() })
    }

    /** The same account unlocked again from its files on this phone. */
    private fun reopen(p: Phone): Phone {
        p.open = OpenAccount(p.store.unlock(p.name, p.password)).also { it.load() }
        return p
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

    /** The server as it is, every call kept in [sent]; [hidePqOnly] drops "pq-only" from /health (a 4.x server). */
    private inner class Spy(val hidePqOnly: Boolean = false) : AccountServer(url, ca) {
        val sent = mutableListOf<Triple<String, String, JsonElement?>>()

        override fun health(): JsonObject {
            val found = super.health()
            if (!hidePqOnly) return found
            return JsonObject(found + ("features" to JsonArray((found["features"] as JsonArray)
                .filter { it.jsonPrimitive.content != FEATURE_PQ_ONLY })))
        }

        override fun request(method: String, path: String, body: JsonElement?, headers: Map<String, String>,
                             signed: SignedBody?): JsonObject {
            sent += Triple(method, path, body)
            return super.request(method, path, body, headers, signed)
        }

        /** Every wrapped key sent, from any request. */
        fun wrappedKeys(): List<String> = sent.mapNotNull { it.third as? JsonObject }.flatMap { body ->
            listOfNotNull(body.text("wrapped_key")?.takeIf { it.isNotEmpty() }) +
                (body["wrapped_keys"] as? JsonObject)?.values?.map { it.jsonPrimitive.content }.orEmpty()
        }
    }

    // -- the server's files ----------------------------------------------------
    private fun membersFile(vaultId: String): Obj = Py.asObj(pc("members_get", mapOf("vault" to vaultId))["members"])!!

    private fun entry(vaultId: String, member: String): Obj = Py.asObj(Py.asObj(membersFile(vaultId)["members"])!![member])!!

    private fun serverWraps(vaultId: String): Map<String, String> =
        Py.asObj(membersFile(vaultId)["members"])!!.mapValues { (_, e) -> ac.wrapKind(Py.asObj(e)!!["wrapped_key"] as String) }

    private fun generation(vaultId: String): Long = (membersFile(vaultId)["key_generation"] as? Number)?.toLong() ?: 0L

    /** Is ``member``'s copy dual-signed by ``signer``? Checked by the PC's own code (account_crypto.verify_pq). */
    private fun pqSigned(vaultId: String, member: String, signer: String): Boolean =
        pc("pq_signed_by", mapOf("vault" to vaultId, "member" to member, "who" to signer))["pq"] == true

    private fun stripPqSigs(vaultId: String, vararg names: String) =
        pc("strip_pq_sigs", if (names.isEmpty()) mapOf("vault" to vaultId) else mapOf("vault" to vaultId, "names" to names.toList()))

    private fun dropPqKeys(who: String) = pc("drop_pq_keys", mapOf("who" to who))

    /** This phone forgets [who]'s PQ keys (as one that met them before they had any), keeping the rest. */
    private fun forgetPqKeys(open: OpenAccount, who: String) {
        val seen = open.account.contact(who)!!
        open.account.rememberContact(who, seen.publicKey, seen.signingKey, seen.verified)
    }

    private fun listed(open: OpenAccount, vaultId: String): JsonObject =
        (session(open) { it.me() }["vaults"] as JsonArray).map { it.jsonObject }.single { it.text("id") == vaultId }

    private fun check(open: OpenAccount, there: JsonObject, heldFrom: String? = null, ownPqKnown: Boolean? = null) =
        session(open) { AccountSync.checkKey(open.account, it, there, "Box", heldFrom, ownPqKnown) }

    private fun sites(account: Account, vaultId: String) =
        Entries.accountsOf(account.vaultFile(vaultId).load()).map { it["site"] as String }.toSet()

    @Suppress("UNCHECKED_CAST")
    private fun pcSites(who: String, vault: String): Set<String> {
        val vaults = Py.asObj(pc("sync", mapOf("who" to who))["vaults"])!! as Map<String, Obj>
        return Entries.accountsOf(Py.asObj(vaults.getValue(vault)["data"])!!).map { it["site"] as String }.toSet()
    }

    /** A vault of [open]'s with one entry, on the server, shared with [with] as editors. */
    private fun team(open: OpenAccount, vararg with: String): String {
        val team = open.createVault("Team")
        open.add(team, "Router", "me", "r0uter")
        sync(open)
        for (who in with) open.share(team, open.lookUp(who), AccountStore.ROLE_EDITOR)
        return team
    }

    private fun idOf(open: OpenAccount, name: String) = open.vaults().single { it.name == name }.id

    // -- a world from before post-quantum (SecretSpace 4.14 / Android 1.0) ---------------------
    /**
     * The server and the lab's PCs taken back to 4.14 (the lab's to_4_14: no PQ keys on the server,
     * classic wraps signed with Ed25519 only), then [phones] too: nothing post-quantum remembered,
     * their own copies classic. [pcs]: the members that are PCs. Returns the phones unlocked anew.
     */
    private fun to414(vaults: List<String>, pcs: List<String>, vararg phones: Phone): List<Phone> {
        val keysets = pcs.associateWith { null as Map<String, String>? } + phones.associate { it.name to it.account.keyset }
        @Suppress("UNCHECKED_CAST")
        val classic = pc("to_4_14", mapOf("keysets" to keysets, "vaults" to vaults.associateWith { null }))["classic"]
            as Map<String, Map<String, String>>
        return phones.map { p ->
            val acct = p.account
            acct.setInfo("pq_published", JsonPrimitive(false))
            acct.setInfo("pq_keys_seen", JsonPrimitive(false))
            acct.setInfo("vaults", JsonObject((acct.info["vaults"] as? JsonObject).orEmpty().mapValues { (id, r) ->
                val record = (r as JsonObject) - "wrap_kinds"
                val mine = classic[id]?.get(acct.username)
                JsonObject(if (mine != null) record + ("wrapped_key" to JsonPrimitive(mine)) else record)
            }))
            acct.setInfo("fingerprints_seen", JsonObject((acct.info["fingerprints_seen"] as? JsonObject).orEmpty()
                .mapValues { (_, seen) -> JsonObject((seen as JsonObject) - "mlkem_public" - "mldsa_public") }))
            reopen(p)
        }
    }

    // ===================================================================== 1. no switch
    @Test fun postQuantumIsAlwaysOnEvenForAnOldSwitchedOffFile() {
        val store = AccountStore(Files.createTempDirectory("v5-solo").toFile(), PasswordSecretStore(1, 64, 1))
        val account = NewAccount.prepare(store, "solo", "pw", 1, 64, 1).createHere(store)
        account.setInfo("pq_on", JsonPrimitive(false))             // what 1.1 - 1.3 wrote
        val again = store.unlock("solo", "pw")
        assertTrue(again.pqEnabled && again.pqReady)
        assertEquals(JsonPrimitive(false), again.info["pq_on"])     // read, left as it is
        assertTrue(AccountSync::class.java.methods.none { it.name == "setPqProtection" })
        assertTrue(Account::class.java.methods.none { it.name == "setPqEnabled" })
        assertTrue(OpenAccount::class.java.methods.none { it.name == "setPqProtection" })
    }

    @Test fun settingsShowsAStatusLine() {
        needLab()
        val a = phone("v5a1").open
        assertTrue(a.pqHint().startsWith("Always on."))
        assertContains(a.pqHint(), "on the server")
        a.account.setPqPublished(false)
        assertEquals("Always on. Your post-quantum keys are published at the next sync.", a.pqHint())
    }

    @Test fun signUpCarriesThePqKeys() {
        needLab()
        // made on the phone, straight on the server
        val store = AccountStore(Files.createTempDirectory("v5-new").toFile(), PasswordSecretStore(1, 64, 1))
        val made = NewAccount.prepare(store, "v5n2", "pw", 1, 64, 1).createOn(store, url, ca, code)
        assertTrue(made.pqPublished && made.pqKeysSeen)
        val open = OpenAccount(made)
        val me = session(open) { it.me() }
        assertEquals(ac.b64(ac.mlkemPublicOf(made.keyset)), me.text("mlkem_public"))
        assertEquals(ac.b64(ac.mldsaPublicOf(made.keyset)), me.text("mldsa_public"))
        // ... and checked as another account sees them (both signatures)
        val other = phone("v5o2").open
        val reply = session(other) { it.publicKeys("v5n2") }
        val (kem, dsa) = ac.verifyPqKeys(ac.signingKeyOf(made.keyset), "v5n2", PQ_FIELDS.associateWith { reply.text(it)!! })
        assertContentEquals(ac.mlkemPublicOf(made.keyset), kem)
        assertContentEquals(ac.mldsaPublicOf(made.keyset), dsa)
        // made on the phone only, then put on the server (Settings -> Sync server)
        val solo = NewAccount.prepare(store, "v5s2", "pw", 1, 64, 1).createHere(store)
        assertFalse(solo.pqPublished)
        assertEquals("created", AccountSync.connect(solo, url, ca, code))
        assertTrue(solo.pqPublished && solo.pqKeysSeen)
        assertEquals(ac.b64(ac.mldsaPublicOf(solo.keyset)), session(OpenAccount(solo)) { it.me() }.text("mldsa_public"))
    }

    /** 5.4.0 (SEC-91): the server's copy of the recovery copy comes back signed; a server before 5.4 has no signature to give. */
    @Test fun theRecoveryCopyComesBackSigned() {
        needLab()
        val a = phone("v5a24").open
        sync(a)
        val me = session(a) { it.me() }
        val signature = me.text("recovery_sig") ?: ""
        if (signature.isNotEmpty()) {
            assertTrue(ac.recoverySigned(a.account.keyset, "v5a24", me.text("recovery")!!, signature))
        }
        assertEquals(a.account.sealedFiles()["recovery"], me.text("recovery"))
    }

    @Test fun theServerRefusesASignUpWithoutPqKeys() {
        needLab()
        val store = AccountStore(Files.createTempDirectory("v5-bare").toFile(), PasswordSecretStore(1, 64, 1))
        val bare = NewAccount.prepare(store, "v5b3", "pw", 1, 64, 1).createHere(store)
        val files = bare.sealedFiles()
        val body = JsonObject(mapOf(
            "username" to JsonPrimitive("v5b3"), "login_key" to JsonPrimitive(ac.b64(bare.loginKey!!)),
            "login_public" to JsonPrimitive(ac.loginPublicOf(bare.loginSeed!!)),
            "keyset" to JsonPrimitive(files.getValue("keyset")), "recovery" to JsonPrimitive(files.getValue("recovery")),
            "public_key" to JsonPrimitive(ac.b64(ac.publicKeyOf(bare.keyset))),
            "signing_key" to JsonPrimitive(bare.signingKey),
            "recovery_proof" to JsonPrimitive(ac.b64(ac.recoveryProof(bare.keyset))),
            "personal_vault" to JsonPrimitive(bare.personalId),
        ))
        val server = AccountServer(url, ca).also { it.checkApi() }
        assertFailsWith<SyncError> { AccountSync.signUp(server, code, "v5b3", body) }
        assertFailsWith<LoginFailed> { server.login("v5b3", bare.loginKey!!, bare.loginSeed!!) }      // nothing was made
    }

    @Test fun keysMissingOnTheServerArePublishedAtTheNextSync() {
        needLab()
        val a = phone("v5a4").open
        dropPqKeys("v5a4")
        a.account.setPqPublished(false)
        assertEquals("", session(a) { it.me() }.text("mlkem_public") ?: "")
        sync(a)
        assertEquals(ac.b64(ac.mlkemPublicOf(a.account.keyset)), session(a) { it.me() }.text("mlkem_public"))
        assertTrue(a.account.pqPublished)
    }

    @Test fun joiningAServerPublishesMissingKeys() {
        needLab()
        val a = phone("v5a5").open
        dropPqKeys("v5a5")
        a.account.setServer(null)                                  // as an account on this phone only
        assertEquals("joined", AccountSync.connect(a.account, url, ca, ""))
        assertEquals(ac.b64(ac.mldsaPublicOf(a.account.keyset)), session(a) { it.me() }.text("mldsa_public"))
        assertTrue(a.account.pqPublished)
    }

    @Test fun aServerOlderThan50IsRefused() {
        needLab()
        val a = phone("v5a6").open
        val e = assertFailsWith<SyncError> { session(a, Spy(hidePqOnly = true)) { } }
        assertContains(e.message!!, "6.0.0 or newer")
        assertEquals("6.0.0", AccountServer.MIN_SERVER)
    }

    @Test fun theServerSaysPqOnlyAnd60AndRefusesAnOlderAndroidApp() {
        needLab()
        val server = AccountServer(url, ca)
        val health = server.health()
        assertTrue("pq-only" in (health["features"] as JsonArray).map { it.jsonPrimitive.content })
        assertTrue("login-sig" in (health["features"] as JsonArray).map { it.jsonPrimitive.content })
        assertEquals("6.0.0", health["min_client"]!!.jsonObject.text("android"))
        assertTrue(AppVersion.VERSION.startsWith("6."))     // every 6.x app is served by server 6.0.0
        // this app says android/6.x and is served; android/5.4.0 is refused
        server.prelogin("v5nobody")
        val e = assertFailsWith<SyncError> {
            server.request("GET", "/v2/prelogin/v5nobody", headers = mapOf(AccountServer.CLIENT_HEADER to "android/5.4.0"))
        }
        assertContains(e.message!!, "6.0.0 or newer")
    }

    // ===================================================================== 2. writes: only hybrid, always key_sig_pq; every batch sealed
    @Test fun createShareAndRotateWriteOnlyHybridDualSigned() {
        needLab()
        val a = phone("v5a7").open
        pc("new_account", mapOf("who" to "v5b7"))
        val spy = Spy()
        val box = a.createVault("Box")
        a.add(box, "Bank", "me", "b4nk")
        session(a, spy) { AccountSync.reconcileVaults(a.account, it) }
        sync(a)
        val keys = a.lookUp("v5b7")
        session(a, spy) { AccountSync.shareVault(a.account, it, box, keys, AccountStore.ROLE_EDITOR) }
        session(a, spy) { AccountSync.changeKey(a.account, it, box, a.data.getValue(box)) }
        val sent = spy.wrappedKeys()
        assertTrue(sent.size >= 4, "$sent")
        assertTrue(sent.all { Base64.getDecoder().decode(it).size == 1181 })
        val rotate = spy.sent.single { it.second.endsWith("/rotate") }.third as JsonObject
        assertEquals(listOf("v5a7", "v5b7"), rotate["key_sigs_pq"]!!.jsonObject.keys.sorted())
        assertEquals(mapOf("v5a7" to "pq", "v5b7" to "pq"), serverWraps(box))
        assertTrue(pqSigned(box, "v5a7", "v5a7"))
        assertTrue(pqSigned(box, "v5b7", "v5a7"))
        assertEquals(setOf("Bank"), pcSites("v5b7", "Box"))
    }

    @Test fun theServerRefusesAClassicWrapAndAMissingPqSignature() {
        needLab()
        val a = phone("v5a8").open
        val acct = a.account
        val vaultId = ac.newVaultId()
        val key = ac.newVaultKey()
        val classic = ac.wrapKey(ac.publicKeyOf(acct.keyset), key, vaultId, "v5a8")
        val hybrid = ac.wrapKeyPq(ac.publicKeyOf(acct.keyset), ac.mlkemPublicOf(acct.keyset), key, vaultId, "v5a8")
        val name = ac.sealVaultName(key, vaultId, "X")
        fun create(wrapped: String, withPq: Boolean) = session(a) {
            val message = AccountSync.keyMessage(vaultId.toHex(), 0, "v5a8", wrapped, "v5a8")
            it.createVault(vaultId.toHex(), name, wrapped, ac.sign(acct.keyset, message),
                if (withPq) ac.signPq(acct.keyset, message) else "")
        }
        assertContains(assertFailsWith<SyncError> { create(classic, true) }.message!!, "not post-quantum")
        assertContains(assertFailsWith<SyncError> { create(hybrid, false) }.message!!, "post-quantum signature is missing")
        create(hybrid, true)
    }

    @Test fun everyBatchIsSealedWithNoSwitch() {
        needLab()
        val a = phone("v5a9").open
        val box = a.createVault("Box")
        a.add(box, "One", "me", "1")
        a.add(box, "Two", "me", "2")
        sync(a)
        val data = a.account.vaultFile(box).load()
        val seals = Changelog.sealsOf(data)
        assertEquals(1, seals.size)
        val mine = ac.mldsaPublicOf(a.account.keyset)
        assertTrue(Changelog.linesOf(data).all { Changelog.pqChecked(it, seals, box, mine) })
    }

    // ===================================================================== 3. the key check
    @Test fun ownKeyWithoutPqSignatureIsRefusedOnceOwnKeysAreKnown() {
        needLab()
        val a = phone("v5a10").open
        val box = a.createVault("Box")
        sync(a)
        stripPqSigs(box, "v5a10")
        val there = listed(a, box)
        assertTrue(a.account.pqPublished && a.account.pqKeysSeen)
        assertContains(assertFailsWith<KeyNotTrusted> { check(a, there) }.message!!, "requires it")
        // Before this device knew its keys to be published (the first 5.0 sync of an older account): the
        // back-fill window, Ed25519 alone.
        assertEquals("v5a10", check(a, there, ownPqKnown = false))
    }

    @Test fun aServerHidingTheOwnKeysLaterDoesNotReopenTheWindow() {
        needLab()
        val a = phone("v5a11").open
        val box = a.createVault("Box")
        sync(a)
        stripPqSigs(box, "v5a11")
        dropPqKeys("v5a11")
        // (another device of the account would now take the key on Ed25519 alone; this one has seen its keys there
        // and does not)
        sync(a)                                                    // publishes them again, and back-fills
        assertTrue(pqSigned(box, "v5a11", "v5a11"))
        stripPqSigs(box, "v5a11")
        a.account.setPqPublished(false)                            // as if the server said otherwise
        assertTrue(a.account.pqKeysSeen)
        assertContains(assertFailsWith<KeyNotTrusted> { check(a, listed(a, box)) }.message!!, "requires it")
    }

    /** The PC's alice shares Team with the phone's bob, who takes it. */
    private fun pcTeam(owner: String, member: String): Pair<Phone, String> {
        pc("new_account", mapOf("who" to owner))
        val b = phone(member)
        pc("make_vault", mapOf("who" to owner, "name" to "Team", "site" to "Router", "password" to "r0uter"))
        pc("share", mapOf("who" to owner, "name" to "Team", "to" to member, "role" to AccountStore.ROLE_EDITOR))
        sync(b.open)
        return b to idOf(b.open, "Team")
    }

    @Test fun aPinnedContactsKeyWithoutPqSignatureIsRefused() {
        needLab()
        val (b, team) = pcTeam("v5a12", "v5b12")
        assertNotNull(b.account.contact("v5a12")!!.mldsaPublic)              // pinned with PQ keys
        stripPqSigs(team, "v5b12")
        val there = listed(b.open, team)
        assertContains(assertFailsWith<KeyNotTrusted> { check(b.open, there, heldFrom = "v5a12") }.message!!,
            "requires it")
        // A new vault from alice whom the phone has never met: her keys are looked up and checked, so known too.
        b.account.setInfo("fingerprints_seen", JsonObject(emptyMap()))
        val fresh = reopen(b).open
        assertContains(assertFailsWith<KeyNotTrusted> { check(fresh, there) }.message!!, "requires it")
        assertNull(fresh.account.contact("v5a12"), "nothing kept")
    }

    @Test fun aContactWithoutKnownPqKeysIsTakenOnEd25519() {
        needLab()
        val (b, team) = pcTeam("v5a13", "v5b13")
        stripPqSigs(team, "v5b13")
        forgetPqKeys(b.open, "v5a13")
        val fresh = reopen(b).open
        assertEquals("v5a13", check(fresh, listed(fresh, team), heldFrom = "v5a13"))
    }

    @Test fun aPresentPqSignatureMustStillVerify() {
        needLab()
        val (b, team) = pcTeam("v5a14", "v5b14")
        val members = membersFile(team)
        Py.asObj(Py.asObj(members["members"])!!["v5b14"])!!["key_sig_pq"] =
            ac.signPq(b.account.keyset, "something else".toByteArray())
        pc("members_put", mapOf("vault" to team, "members" to members))
        assertFailsWith<KeyNotTrusted> { check(b.open, listed(b.open, team), heldFrom = "v5a14") }
    }

    // ===================================================================== 4. Activity
    @Test fun activityMarksSealedNotSealedYetAndClassic() {
        needLab()
        val p = phone("v5a15")
        pc("new_account", mapOf("who" to "v5b15"))
        val a = p.open
        val team = team(a, "v5b15")
        sync(a)                                                    // the phone's lines sealed
        a.add(team, "Fresh", "me", "fr3sh")                        // not synced yet: no seal
        var marks = a.activity(team).associate { it.what to (it.state to it.pq) }
        assertEquals(Changelog.OK to OpenAccount.PQ_SEALED, marks["added “Router”"])
        assertEquals(Changelog.OK to OpenAccount.PQ_NOT_SEALED, marks["added “Fresh”"])
        // An author whose PQ keys this phone does not know: classic.
        forgetPqKeys(a, "v5b15")
        pc("sync", mapOf("who" to "v5b15"))                     // takes the vault
        pc("add", mapOf("who" to "v5b15", "name" to "Team", "site" to "ByBob", "password" to "b0b"))
        val fresh = reopen(p).open
        sync(fresh)
        marks = fresh.activity(team).associate { it.what to (it.state to it.pq) }
        assertEquals(Changelog.OK to OpenAccount.PQ_CLASSIC, marks["added “ByBob”"])
        assertEquals(Changelog.OK to OpenAccount.PQ_SEALED, marks["added “Fresh”"])
        // "Not sealed yet" is never BAD: Ed25519 alone decides that.
        assertTrue(fresh.activity(team).all { it.state == Changelog.OK })
    }

    // ===================================================================== 5. automatic upgrade (owner decision U)
    private fun due(open: OpenAccount, vaultId: String) =
        session(open) { AccountSync.pqUpgradeDue(open.account, it, vaultId) }

    private fun upgrade(open: OpenAccount): Map<String, Obj> = session(open) { s ->
        AccountSync.upgradeVaults(open.account, s, open.data.filterKeys { it != open.account.personalId })
    }

    /** The phone's vault Team shared with a PC, an entry by each, both synced -- then everything taken back to 4.14. */
    private fun oldTeam(owner: String, member: String): Pair<Phone, String> {
        val p = phone(owner)
        pc("new_account", mapOf("who" to member))
        val team = team(p.open, member)
        pc("sync", mapOf("who" to member))                     // takes the vault
        pc("add", mapOf("who" to member, "name" to "Team", "site" to "Printer", "password" to "pr1nt"))
        sync(p.open)
        val (again) = to414(listOf(team), listOf(member), p)
        assertEquals("", session(again.open) { it.me() }.text("mlkem_public") ?: "")
        assertEquals(setOf("classic"), serverWraps(team).values.toSet())
        assertEquals("classic", ac.wrapKind(again.account.vaultRecord(team).text("wrapped_key")!!))
        assertFalse(again.account.pqKeysSeen)
        assertNull(again.account.contact(member)!!.mldsaPublic)
        return again to team
    }

    @Test fun aClassicVaultIsUpgradedOnceEveryMemberHasPqKeys() {
        needLab()
        val (p, team) = oldTeam("v5a16", "v5b16")
        val a = p.open
        assertEquals(setOf("Router", "Printer"), sites(a.account, team))       // classic wraps still open
        assertEquals(emptyList(), sync(a).upgraded)                // publishes the phone's keys; bob has none yet
        assertFalse(due(a, team))
        assertEquals(emptyMap(), upgrade(a))
        assertEquals(setOf("classic"), serverWraps(team).values.toSet())
        pc("sync", mapOf("who" to "v5b16"))                        // bob's first 5.0 sync
        // 5.4.0 (SEC-67): his keys now are not the ones confirmed for this vault, so the user checks him once
        assertFalse(due(a, team))
        assertEquals(emptyMap(), upgrade(a))
        assertTrue(a.vaults().single { it.id == team }.checkMembers)
        a.confirmMember(team, a.lookUp("v5b16"))
        assertTrue(due(a, team))
        assertEquals(listOf(team), upgrade(a).keys.toList())
        assertFalse(due(a, team))
        assertEquals(mapOf("v5a16" to "pq", "v5b16" to "pq"), serverWraps(team))
        assertEquals(1L, generation(team))
        assertEquals(emptyMap(), upgrade(a))                       // once: nothing left to do
        assertEquals(setOf("Router", "Printer"), pcSites("v5b16", "Team"))
        assertEquals("pq", pc("wrap_kind_held", mapOf("who" to "v5b16", "name" to "Team"))["kind"])
        assertTrue(pqSigned(team, "v5b16", "v5a16"))
    }

    @Test fun onlyAnOwnerUpgrades() {
        needLab()
        // the PC owns Team; the phone is an editor
        val owner = "v5o17"
        pc("new_account", mapOf("who" to owner))
        val p = phone("v5e17")
        pc("make_vault", mapOf("who" to owner, "name" to "Team", "site" to "Router", "password" to "r0uter"))
        pc("share", mapOf("who" to owner, "name" to "Team", "to" to "v5e17", "role" to AccountStore.ROLE_EDITOR))
        sync(p.open)
        val team = idOf(p.open, "Team")
        val (b) = to414(listOf(team), listOf(owner), p)
        pc("sync", mapOf("who" to owner))
        assertEquals(emptyList(), sync(b.open).upgraded)
        assertFalse(due(b.open, team))                             // an editor
        assertEquals(emptyMap(), upgrade(b.open))
        assertEquals(setOf("classic"), serverWraps(team).values.toSet())
    }

    @Test fun theMembersUpgradeCardIsGone() {
        assertTrue(AccountSync::class.java.methods.none { it.name == "pqUpgradeOffered" })
        assertTrue(OpenAccount::class.java.methods.none { it.name == "membersAndUpgrade" })
    }

    // ===================================================================== 6. fingerprint v2
    private fun digits(digest: ByteArray): String =
        BigInteger(1, digest.copyOf(12)).mod(BigInteger.TEN.pow(24)).toString().padStart(24, '0').chunked(4).joinToString(" ")

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    /** Fingerprint v2 as DESIGN-PQC.md §14 item 6 has it, written out here on its own. */
    private fun v2(x: ByteArray, ed: ByteArray, kem: ByteArray, dsa: ByteArray) =
        digits(sha256("SecretSpace4 fingerprint v2".toByteArray() + x + ed + kem + dsa))

    private fun v2(ks: Map<String, String>) =
        v2(ac.publicKeyOf(ks), ac.signingKeyOf(ks), ac.mlkemPublicOf(ks), ac.mldsaPublicOf(ks))

    @Test fun theOwnFingerprintIsV2AsDesigned() {
        val store = AccountStore(Files.createTempDirectory("v5-fp").toFile(), PasswordSecretStore(1, 64, 1))
        val new = NewAccount.prepare(store, "fp", "pw", 1, 64, 1)
        val account = new.createHere(store)
        assertEquals(v2(account.keyset), account.fingerprint)
        assertEquals(account.fingerprint, new.fingerprint)
        val v1 = ac.fingerprint(ac.publicKeyOf(account.keyset) + ac.signingKeyOf(account.keyset))
        assertNotEquals(v1, account.fingerprint)
    }

    @Test fun aContactsFingerprintIsV2WithPqKeysAndV1Without() {
        needLab()
        val a = phone("v5a18").open
        val bob = pc("new_account", mapOf("who" to "v5b18"))
        val keys = a.lookUp("v5b18")
        assertTrue(keys.fingerprintV2)
        assertEquals(v2(keys.publicKey, keys.signingKey, keys.mlkemPublic!!, keys.mldsaPublic!!), keys.fingerprint)
        assertEquals(bob["fingerprint"], keys.fingerprint, "what bob's PC (5.0) reads out")
        a.trust(keys)
        dropPqKeys("v5b18")
        forgetPqKeys(a, "v5b18")
        val plain = a.lookUp("v5b18")
        assertFalse(plain.fingerprintV2)
        assertEquals(ac.fingerprint(keys.publicKey + keys.signingKey), plain.fingerprint)
    }

    @Test fun aContactVerifiedBefore50StaysVerified() {
        needLab()
        val (p, _) = oldTeam("v5a19", "v5b19")
        val a = p.open
        a.trust(a.lookUp("v5b19"))                                 // compared in 4.x
        assertFalse(a.lookUp("v5b19").fingerprintV2)
        val bob = pc("pq_on", mapOf("who" to "v5b19"))             // publishes
        val keys = a.lookUp("v5b19")
        assertEquals("known", keys.status)
        assertTrue(keys.verified && keys.fingerprintV2)
        AccountSync.notePqKeys(a.account, keys)
        assertTrue(a.account.contact("v5b19")!!.verified)
        assertEquals(bob["mldsa_public"], a.account.contact("v5b19")!!.mldsaPublic?.let { ac.b64(it) })
    }

    @Test fun theFingerprintDialogSaysTheNumberChanged() {
        val store = AccountStore(Files.createTempDirectory("v5-note").toFile(), PasswordSecretStore(1, 64, 1))
        val open = OpenAccount(NewAccount.prepare(store, "note", "pw", 1, 64, 1).createHere(store))
        val ks = ac.newKeyset()
        val withPq = AccountSync.ContactKeys("bob", ac.publicKeyOf(ks), ac.signingKeyOf(ks), "", "new", false,
            ac.mlkemPublicOf(ks), ac.mldsaPublicOf(ks))
        val text = open.fingerprintNote(withPq)
        assertContains(text, "changed in SecretSpace 5.0")
        assertContains(text, "compare once more")
        val without = AccountSync.ContactKeys("bob", ac.publicKeyOf(ks), ac.signingKeyOf(ks), "", "new", false)
        assertContains(open.fingerprintNote(without), "no post-quantum keys")
    }

    @Test fun theFingerprintV2Vectors() {
        val v = Json.parseToJsonElement(javaClass.getResource("/vectors.json")!!.readText(Charsets.UTF_8)).jsonObject
        val cases = v["fingerprint_v2"]!!.jsonArray.map { it.jsonObject }
        assertEquals(3, cases.size)
        fun JsonObject.s(key: String) = this[key]!!.jsonPrimitive.content
        fun JsonObject.b(key: String) = Base64.getDecoder().decode(s(key))
        for (c in cases) {
            val ks = c["keyset"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
            assertEquals(c.s("fingerprint_v2"), v2(ks))
            assertEquals(c.s("fingerprint_v2"), ac.ownFingerprint(ks))
            assertEquals(c.s("fingerprint_v2"), ac.fingerprintV2(c.b("public_key"), c.b("signing_key"),
                c.b("mlkem_public"), c.b("mldsa_public")))
            assertEquals(c.s("fingerprint_v2"), ac.accountFingerprint(c.b("public_key"), c.b("signing_key"),
                c.b("mlkem_public"), c.b("mldsa_public")))
            assertEquals("SecretSpace4 fingerprint v2", c.s("label"))
            assertContentEquals(c.b("hashed"), c.s("label").toByteArray() + c.b("public_key") + c.b("signing_key") +
                c.b("mlkem_public") + c.b("mldsa_public"))
            assertEquals(c.s("sha256"), sha256(c.b("hashed")).toHex())
            assertEquals(c.s("fingerprint_v1"), ac.fingerprint(c.b("public_key") + c.b("signing_key")))
            assertEquals(c.s("fingerprint_v1"), ac.accountFingerprint(c.b("public_key"), c.b("signing_key")))
            assertContentEquals(c.b("public_key"), ac.publicKeyOf(ks))
            assertContentEquals(c.b("mldsa_public"), ac.mldsaPublicOf(ks))
        }
    }

    // ===================================================================== 7. sharing needs PQ keys
    @Test fun sharingWithAnAccountWithoutPqKeysIsRefused() {
        needLab()
        val a = phone("v5a20").open
        pc("new_account", mapOf("who" to "v5b20"))
        dropPqKeys("v5b20")
        val box = a.createVault("Box")
        sync(a)
        val keys = a.lookUp("v5b20")
        val e = assertFailsWith<SyncError> { a.share(box, keys, AccountStore.ROLE_EDITOR) }
        assertContains(e.message!!, "has no post-quantum keys yet")
        assertEquals(listOf("v5a20"), Py.asObj(membersFile(box)["members"])!!.keys.toList())
    }

    @Test fun theServerAlsoRefusesAMemberWithoutPqKeys() {
        needLab()
        val a = phone("v5a21").open
        pc("new_account", mapOf("who" to "v5b21"))
        val bob = a.lookUp("v5b21")                                // his PQ keys, while the server has them
        dropPqKeys("v5b21")
        val box = a.createVault("Box")
        sync(a)
        val file = a.account.vaultFile(box)
        val wrapped = ac.wrapKeyPq(bob.publicKey, bob.mlkemPublic!!, file.vaultKey, file.id, "v5b21")
        val message = AccountSync.keyMessage(box, 0, "v5b21", wrapped, "v5a21")
        val e = assertFailsWith<SyncError> {
            session(a) { it.putMember(box, "v5b21", AccountStore.ROLE_EDITOR, wrapped, ac.sign(a.account.keyset, message),
                ac.signPq(a.account.keyset, message)) }
        }
        assertContains(e.message!!, "update SecretSpace to 5.0")
    }

    // ===================================================================== 8. a direct jump from 4.14
    /** alice's vault Team (her PC), shared with bob's PC, an entry by each -- made with no seals, as 4.14 did. */
    private fun pcOldTeam(alice: String, bob: String): Obj {
        val made = pc("new_account", mapOf("who" to alice))
        pc("new_account", mapOf("who" to bob))
        pc("sealing", mapOf("on" to false))
        try {
            pc("make_vault", mapOf("who" to alice, "name" to "Team", "site" to "Router", "password" to "r0uter"))
            pc("share", mapOf("who" to alice, "name" to "Team", "to" to bob, "role" to AccountStore.ROLE_EDITOR))
            pc("sync", mapOf("who" to bob))
            pc("add", mapOf("who" to bob, "name" to "Team", "site" to "Printer", "password" to "pr1nt"))
            pc("sync", mapOf("who" to alice))
        } finally {
            pc("sealing", mapOf("on" to true))
        }
        return made
    }

    /** The phone is alice's 4.14 device (the vault's owner); bob's PC is on 4.14 too. Both go straight to 5.0. */
    @Test fun aDirectJumpFrom414WorksEndToEnd() {
        needLab()
        val made = pcOldTeam("v5a22", "v5b22")
        val signed = signIn("v5a22", made)                         // (signing in fetches; it seals nothing)
        val team = idOf(signed.open, "Team")
        val (p) = to414(listOf(team), listOf("v5a22", "v5b22"), signed)
        val a = p.open
        // Classic wraps still open: the phone reads the vault before anything else.
        assertEquals(setOf("Router", "Printer"), sites(a.account, team))
        assertEquals("classic", ac.wrapKind(a.account.vaultRecord(team).text("wrapped_key")!!))
        assertEquals(emptyList(), Changelog.sealsOf(a.account.vaultFile(team).load()))

        // The phone's first 5.0 sync: publishes, back-fills what alice signed (her copy and bob's), seals her lines.
        assertEquals(emptyList(), sync(a).upgraded)                // bob has no PQ keys yet
        assertEquals(ac.b64(ac.mlkemPublicOf(a.account.keyset)), session(a) { it.me() }.text("mlkem_public"))
        assertTrue(a.account.pqPublished)
        assertTrue(pqSigned(team, "v5a22", "v5a22"))
        assertTrue(pqSigned(team, "v5b22", "v5a22"))
        assertEquals(listOf("v5a22"), Changelog.sealsOf(a.account.vaultFile(team).load()).map { it["by"] })

        // bob's first 5.0 sync (his PC): publishes and seals his own lines too.
        @Suppress("UNCHECKED_CAST")
        val bobsSeals = pc("seals", mapOf("who" to "v5b22", "name" to "Team"))["seals"] as List<Obj>
        assertEquals(listOf("v5a22", "v5b22"), bobsSeals.map { it["by"] as String }.sorted())

        // 5.4.0 (SEC-67): the PC shared this vault, nobody was confirmed for it on this phone: the upgrade waits ...
        val waits = sync(a)
        assertEquals(emptyList(), waits.upgraded)
        assertEquals(listOf("Team"), waits.toCheck)
        assertEquals(setOf("classic"), serverWraps(team).values.toSet())
        a.confirmMember(team, a.lookUp("v5b22"))
        // ... then the phone's next sync upgrades the vault by itself (U), and says so ...
        assertEquals(listOf("Team"), sync(a).upgraded)
        assertEquals(mapOf("v5a22" to "pq", "v5b22" to "pq"), serverWraps(team))
        assertEquals("pq", ac.wrapKind(a.account.vaultRecord(team).text("wrapped_key")!!))
        assertEquals(emptyList(), sync(a).upgraded)                // once
        // ... and bob's PC takes the new key, which is dual-signed and required so.
        assertTrue(pqSigned(team, "v5b22", "v5a22"))
        assertEquals(setOf("Router", "Printer"), pcSites("v5b22", "Team"))
        assertEquals("pq", pc("wrap_kind_held", mapOf("who" to "v5b22", "name" to "Team"))["kind"])

        // Every line of both is post-quantum sealed and checked on both sides.
        a.fetchKeys(listOf("v5b22"))                               // Activity -> Check signatures (bob's lines)
        sync(a)
        val rows = a.activity(team)
        assertTrue(rows.isNotEmpty() && rows.all { it.state == Changelog.OK && it.pq == OpenAccount.PQ_SEALED },
            rows.joinToString { "${it.by} ${it.what} ${it.state} ${it.pq}" })
        @Suppress("UNCHECKED_CAST")
        val onPc = (pc("seals", mapOf("who" to "v5b22", "name" to "Team"))["rows"] as List<List<Any?>>)
        assertTrue(onPc.isNotEmpty() && onPc.all { it[1] == Changelog.OK && it[2] == true }, "$onPc")
    }

    @Test fun aNewPhoneOfA414AccountSignsInStraightInto50() {
        needLab()
        val made = pcOldTeam("v5a23", "v5b23")
        val team = pc("vault_id", mapOf("who" to "v5a23", "name" to "Team"))["id"] as String
        pc("to_4_14", mapOf("keysets" to mapOf("v5a23" to null, "v5b23" to null), "vaults" to mapOf(team to null)))
        assertEquals(setOf("classic"), serverWraps(team).values.toSet())
        assertEquals(false, pqSigned(team, "v5a23", "v5a23"))
        // Its own keys were never published: Ed25519 alone takes the old key, then this phone publishes and
        // back-fills it.
        val p = signIn("v5a23", made)
        assertTrue(team in p.account.vaultIds())
        assertTrue(p.account.pqPublished)
        assertTrue(pqSigned(team, "v5a23", "v5a23"))
        assertTrue("Router" in sites(p.account, team))
    }
}
