package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.security.cert.CertificateFactory
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import secretspace.core.AccountCrypto as ac

/**
 * 6.0 against the real server (tools/lab_server.py): a login is good for one
 * server only, a server that says it forgot a login is put to the user, and
 * an account of 5.x moves by itself -- on a store a real 5.4 server wrote.
 * The PC's tests/test_login_signature.py, on the phone.
 */
class LoginServerTest {
    private val labFile = System.getenv("SECRETSPACE_LAB")?.takeIf { it.isNotEmpty() }
    private val lab by lazy { Json.parseToJsonElement(File(labFile!!).readText(Charsets.UTF_8)).jsonObject }
    private fun s(key: String) = lab[key]!!.jsonPrimitive.content
    private val url get() = s("url")
    private val ca get() = s("ca_file")

    private fun needLab() {
        if (System.getenv("SECRETSPACE_LAB_REQUIRED") == "1") assertNotNull(labFile, "the lab server did not start")
        assumeTrue(labFile != null, "no lab server (tools/lab_server.py)")
    }

    private fun pc(action: String, vararg body: Pair<String, Any?>): Obj {
        val c = URI(s("control") + "/" + action).toURL().openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.readTimeout = 120_000
        c.outputStream.use { it.write(Py.dumps(body.toMap()).toByteArray(Charsets.UTF_8)) }
        val status = c.responseCode
        val text = (if (status < 400) c.inputStream else c.errorStream).use { it.readBytes().toString(Charsets.UTF_8) }
        val reply = Py.asObj(Py.native(Json.parseToJsonElement(text)))!!
        if (status != 200) fail("the PC could not $action: ${reply["error"]}\n${reply["trace"]}")
        return reply
    }

    private fun record(who: String, five: Boolean = false) = Py.asObj(pc("login_record", "who" to who, "five" to five)["record"])!!
    private fun forget(who: String, five: Boolean = false, field: String? = null) =
        pc("forget_login", "who" to who, "five" to five, "field" to field)
    private fun sessions() = (pc("sessions")["sessions"] as List<*>).size
    private fun shownBy(file: String) = ac.sha256(File(file).inputStream().use {
        CertificateFactory.getInstance("X.509").generateCertificate(it).encoded }).toHex()

    private fun freshStore() = AccountStore(Files.createTempDirectory("phone").toFile(), PasswordSecretStore(1, 64, 1))
    private fun sync(open: OpenAccount, server: AccountServer? = null, again: Boolean = false) =
        open.sync(server, again) { _, r -> fail("no conflicts expected: ${r.conflicts}") }
            .also { assertTrue(it.failed.isEmpty(), "${it.failed.map { f -> f.message }}") }
    private fun sites(open: OpenAccount) = Entries.accountsOf(open.data.getValue(open.account.personalId)).map { it["site"] }.toSet()

    /** The server as it is; what goes out is kept as "METHOD path", with the signed bodies as they were made. */
    private inner class Spy(url: String = this@LoginServerTest.url, ca: String = this@LoginServerTest.ca) : AccountServer(url, ca) {
        val sent = mutableListOf<String>()
        val bodies = mutableMapOf<String, JsonObject>()
        var nonce: (String) -> String = { it }
        var beforePut: () -> Unit = {}
        override fun challenge() = nonce(super.challenge())
        override fun putLoginKey(username: String, keyset: Map<String, String>, loginSeed: ByteArray) {
            beforePut()
            super.putLoginKey(username, keyset, loginSeed)
        }
        override fun request(method: String, path: String, body: JsonElement?, headers: Map<String, String>,
                             signed: SignedBody?): JsonObject {
            sent += "$method $path"
            return super.request(method, path, body, headers, signed?.let { make ->
                { certificate -> make(certificate).also { bodies[path] = it as JsonObject } } })
        }
        fun count(call: String) = sent.count { it == call }
    }

    private class Phone(val store: AccountStore, val password: String, val kit: String, val open: OpenAccount) {
        val account get() = open.account
        val name get() = open.account.username
    }

    /** An account made on a PC, signed in on a phone of its own. */
    private fun phone(who: String): Phone {
        needLab()
        val made = pc("new_account", "who" to who)
        val store = freshStore()
        val (password, kit) = listOf("password", "secret_key_text").map { made[it] as String }
        val account = AccountSync.signIn(store, url, ca, who, password, kit).account
        return Phone(store, password, kit, OpenAccount(account).also { it.load() })
    }

    // ================================================================== the honest way
    @Test fun aLoginOverHttpsNamesTheServersCertificateAndTheSeedStaysHere() {
        val p = phone("ls1")
        val spy = Spy()
        sync(p.open, spy)
        val body = spy.bodies.getValue("/v2/login")
        assertEquals(shownBy(ca), body["certificate"]!!.jsonPrimitive.content)
        assertEquals(url, body["origin"]!!.jsonPrimitive.content)
        assertEquals(setOf("username", "login_key", "nonce", "certificate", "origin", "signature"), body.keys)
        val account = p.account
        assertEquals(ac.loginPublicOf(account.loginSeed!!), record("ls1")["login_public"])
        assertTrue(account.loginKnown(url) && p.store.unlock("ls1", p.password).loginKnown(url))
        for (secret in listOf(ac.b64(account.loginSeed!!), account.keyset.getValue("ed25519_seed"))) {
            assertFalse(spy.bodies.values.any { secret in it.toString() })
            for (f in p.store.home.walk().filter { it.isFile }) assertFalse(secret in f.readText(Charsets.ISO_8859_1), f.name)
        }
        assertEquals(0, spy.count("PUT /v2/me/login-key"))
    }

    @Test fun halfOfALoginIsNotEnough() {
        val a = phone("ls2").account
        for ((key, seed) in listOf(a.loginKey!! to ac.randomBytes(32), ac.randomBytes(32) to a.loginSeed!!)) {
            assertFailsWith<LoginFailed> { AccountServer(url, ca).login("ls2", key, seed) }
        }
    }

    @Test fun aNumberThatWasRefusedIsReplacedOnceAndASecondRefusalIsTheAnswer() {
        val p = phone("ls3")
        val made = ac.b64(ByteArray(56))
        var n = 0
        val once = Spy().apply { nonce = { if (n++ == 0) made else it } }
        AccountSync.loggedIn(p.account, once).logout()
        assertEquals(2, once.count("POST /v2/login"))
        val always = Spy().apply { nonce = { made } }
        assertContains(assertFailsWith<SignAgain> { AccountSync.loggedIn(p.account, always) }.message!!, "one-time number")
        assertEquals(2, always.count("POST /v2/login"))
        // a number is good once
        var first = ""
        AccountSync.loggedIn(p.account, Spy().apply { nonce = { first = it; it } }).logout()
        val used = Spy().apply { nonce = { if (count("POST /v2/login") == 0) first else it } }
        AccountSync.loggedIn(p.account, used).logout()
        assertEquals(2, used.count("POST /v2/login"))
    }

    @Test fun aNewPasswordIsSignedAndTheOldLoginIsOver() {
        val p = phone("ls4")
        val (key, seed) = p.account.loginKey!! to p.account.loginSeed!!
        val before = record("ls4")["login_public"]
        AccountSync.changePassword(p.account, "another")
        assertEquals(ac.loginPublicOf(p.account.loginSeed!!), record("ls4")["login_public"])
        assertNotEquals(before, record("ls4")["login_public"])
        sync(p.open)
        sync(OpenAccount(p.store.unlock("ls4", "another")).also { it.load() })
        assertFailsWith<LoginFailed> { AccountServer(url, ca).login("ls4", key, seed) }
        // the PC of this account signs in with the new one
        assertEquals(true, pc("pc_sign_in", "who" to "ls4", "password" to "another", "secret_key_text" to p.kit,
            "phrase" to newPhrase(p, "another"))["phrase_opens_it"])
    }

    private fun newPhrase(p: Phone, password: String) =
        Recovery.NewPhrase(p.account.prove(password)).also { it.save() }.recoveryPhrase

    @Test fun aServerWithoutTheFeatureIsTooOldAndGetsNothing() {
        val p = phone("ls5")
        val old = object : AccountServer(url, ca) {
            val sent = mutableListOf<String>()
            override fun request(method: String, path: String, body: JsonElement?, headers: Map<String, String>,
                                 signed: SignedBody?): JsonObject {
                sent += path
                val reply = super.request(method, path, body, headers, signed)
                return if (path == "/health") Json.parseToJsonElement(reply.toString().replace("login-sig", "x")).jsonObject else reply
            }
        }
        assertContains(assertFailsWith<SyncError> { AccountSync.loggedIn(p.account, old) }.message!!,
            "needs SecretSpace Server 6.0.0 or newer")
        assertEquals(listOf("/health"), old.sent)
    }

    // ================================================================== a dishonest server that passes on what it gets
    private fun passed(path: String) = (pc("relay_passed")["passed"] as List<*>).map { it as List<*> }.filter { it[1] == path }

    /** The relay got what it was sent, and the real server let it in nowhere and changed nothing. */
    private fun gotNothing(who: String, before: Obj, path: String) {
        assertEquals(before, record(who))
        val tries = passed(path)
        assertTrue(tries.isNotEmpty(), "nothing reached the relay")
        assertTrue(tries.all { (it[3] as Number).toInt() in listOf(401, 421) }, "$path: ${tries.map { it[3] }}")
        for (t in tries) assertNotEquals(shownBy(s("relay_ca_file")), shownBy(ca), "$t")
        assertEquals(0, passed("/v2/me").count { it[3] == 200L })
    }

    @Test fun whatADishonestServerIsSentOpensNothingAtTheRealOne() {
        val p = phone("ls6")
        val phrase = newPhrase(p, p.password)
        val relay = s("relay_url")
        val relayCa = s("relay_ca_file")
        for (putRight in listOf(false, true)) {
            pc("relay_start", "put_right" to putRight)
            val before = record("ls6")
            pc("end_sessions")
            // connecting to it, a sync and a new password with it as the server
            assertFailsWith<SyncError> { AccountSync.connect(p.account, relay, relayCa, "") }
            assertEquals(url, p.account.server!!["url"]!!.jsonPrimitive.content)
            p.account.setServer(relay, relayCa)
            assertFailsWith<SyncError> { sync(p.open) }
            assertFailsWith<SyncError> { AccountSync.changePassword(p.account, "another") }
            assertTrue(p.account.checkPassword(p.password), "the password here stays")
            // a new phone
            val other = freshStore()
            assertFailsWith<SyncError> { AccountSync.signIn(other, relay, relayCa, "ls6", p.password, p.kit) }
            gotNothing("ls6", before, "/v2/login")
            // it did get the Login Key: alone that is worth nothing
            val body = passed("/v2/login").map { Py.asObj(it[2])!! }.first { it["login_key"] == ac.b64(p.account.loginKey!!) }
            assertEquals(if (putRight) shownBy(ca) else shownBy(relayCa), body["certificate"])
            // a recovery
            val opened = Recovery.openWithPhrase(other, "ls6", phrase, relay, relayCa)
            assertFailsWith<SyncError> { Recovery.prepare(opened, "another", 1, 64, 1).save(other) }
            gotNothing("ls6", before, "/v2/recovery")
            assertEquals(0, sessions())
            assertFalse(other.accountExists("ls6"))
            p.account.setServer(url, ca)
        }
        sync(p.open)
    }

    /**
     * Before its first login with 6.0 the real server has no signature to ask
     * for: a relay gets a session that may do next to nothing, and the phone's
     * signature for the relay's own certificate does not move the account.
     */
    @Test fun anAccountOf5xGivesARelayASessionThatCanDoNothing() {
        val p = phone("ls7")
        forget("ls7")
        val before = record("ls7")
        pc("end_sessions")
        for (putRight in listOf(false, true)) {
            pc("relay_start", "put_right" to putRight)
            p.account.setServer(s("relay_url"), s("relay_ca_file"))
            assertFalse(p.account.loginKnown(s("relay_url")))
            assertFailsWith<SyncError> { sync(p.open) }
            assertEquals(before, record("ls7"))
            val done = (pc("relay_passed")["passed"] as List<*>).map { it as List<*> }.filter { it[3] == 200L }.map { "${it[0]} ${it[1]}" }
            assertTrue(done.toSet() - setOf("GET /health", "GET /v2/challenge", "POST /v2/login", "POST /v2/logout") == emptySet<String>(),
                "$done")
            assertTrue(passed("/v2/me/login-key").isNotEmpty())
            assertEquals(0, sessions(), "and it is ended")
        }
    }

    // ================================================================== a server that says it never saw this login
    @Test fun aServerThatWantsTheLoginAgainIsRefusedUntilTheUserSaysSo() {
        val p = phone("ls8")
        forget("ls8")
        pc("end_sessions")
        val spy = Spy()
        assertFailsWith<LoginForgotten> { sync(p.open, spy) }
        assertEquals(listOf("GET /health", "GET /v2/challenge", "POST /v2/login", "POST /v2/logout"), spy.sent)
        assertEquals(0, sessions())
        // the same after a new start, and at the check after an unlock
        val again = OpenAccount(p.store.unlock("ls8", p.password)).also { it.load() }
        assertFailsWith<LoginForgotten> { sync(again) }
        assertFailsWith<LoginForgotten> { again.checkMembership() }
        assertFailsWith<LoginForgotten> { AccountSync.changePassword(again.account, "another") }
        assertFalse("login_public" in record("ls8"))
        // the user: a backup was put back
        sync(again, again = true)
        assertEquals(ac.loginPublicOf(p.account.loginSeed!!), record("ls8")["login_public"])
        sync(p.open)
    }

    @Test fun aYesCountsForOneLogin() {
        val p = phone("ls9")
        forget("ls9")
        val session = AccountSync.loggedIn(p.account, registerAgain = true)
        assertTrue("login_public" in record("ls9"))
        forget("ls9")
        pc("end_sessions")
        assertFailsWith<LoginForgotten> { session.me() }            // half-way through that sync: logged in again by itself
        assertFalse("login_public" in record("ls9"))
    }

    @Test fun connectingOrSigningInAgainIsNoWayRound() {
        val p = phone("ls10")
        p.account.setServer(null)                                   // Settings -> this phone only
        forget("ls10")
        for (address in listOf(url, "$url/")) {
            assertFailsWith<LoginForgotten> { AccountSync.connect(p.account, address, ca, s("sign_up_code")) }
        }
        assertEquals(null, p.account.server)
        assertFailsWith<LoginForgotten> { AccountSync.signIn(p.store, url, ca, "ls10", p.password, null) }
        assertFalse("login_public" in record("ls10"))
        assertEquals("joined", AccountSync.connect(p.account, url, ca, "", registerAgain = true))
        assertTrue("login_public" in record("ls10"))
        forget("ls10")
        val signed = AccountSync.signIn(p.store, url, ca, "ls10", p.password, null, registerAgain = true)
        assertTrue("login_public" in record("ls10") && signed.account.loginKnown(url))
    }

    /** A server that says "enrol" to every login: not believed right after it was given the account. */
    private class Liar(url: String, ca: String) : AccountServer(url, ca) {
        override fun request(method: String, path: String, body: JsonElement?, headers: Map<String, String>,
                             signed: SignedBody?): JsonObject =
            super.request(method, path, body, headers, signed).let {
                if (path == "/v2/login") JsonObject(it + ("enrol" to JsonPrimitive(true))) else it }
    }

    @Test fun anAutomaticLoginAfterThatIsNotBelievedEither() {
        val p = phone("ls11")
        val liar = Liar(url, ca)
        assertFailsWith<LoginForgotten> { AccountSync.loggedIn(p.account, liar) }
        assertEquals("", liar.token)
    }

    // ================================================================== from 5.x
    private class Five(val url: String, val password: String, val kit: String, val phrase: String, val homes: Map<String, String>)

    /** fay on a store a real 5.4 server wrote, on two devices; the server is 6.0 now. */
    private fun five(): Five {
        needLab()
        val made = pc("five_start")
        pc("five_update")
        assertFalse("login_public" in record("fay", five = true))
        @Suppress("UNCHECKED_CAST")
        return Five(made["url"] as String, made["password"] as String, made["secret_key_text"] as String,
            made["phrase"] as String, made["homes"] as Map<String, String>)
    }

    /** One of the two devices 5.4 left (a PC's folder, which a phone reads as its own with the kit). */
    private fun Five.device(name: String): OpenAccount =
        OpenAccount(AccountStore(File(homes.getValue(name)), PasswordSecretStore(1, 64, 1)).unlock("fay", password, kit))
            .also { it.load() }

    private fun OpenAccount.moved() = assertEquals(ac.loginPublicOf(account.loginSeed!!), record("fay", five = true)["login_public"])

    @Test fun anAccountMovesByItselfAtItsFirstSyncAndTheSecondDeviceGoesOn() {
        val five = five()
        val a = five.device("a")
        a.add(a.account.personalId, "New", "me", "n3w")
        val spy = Spy(five.url, "")
        sync(a, spy)
        a.moved()
        assertEquals(1, spy.count("PUT /v2/me/login-key"))
        val body = spy.bodies.getValue("/v2/me/login-key")
        assertEquals("-", body["certificate"]!!.jsonPrimitive.content)
        assertEquals(a.account.signingKey, body["signing_key"]!!.jsonPrimitive.content)
        assertTrue(a.account.loginKnown(five.url))
        val b = five.device("b")
        val second = Spy(five.url, "")
        sync(b, second)
        assertEquals(0, second.count("PUT /v2/me/login-key"))
        assertEquals(setOf("Mail", "New"), sites(b))
        assertTrue(b.account.loginKnown(five.url))
    }

    @Test fun itMovesAtTheCheckAfterAnUnlockToo() {
        val a = five().device("a")
        assertEquals(emptyList(), a.checkMembership())
        a.moved()
    }

    @Test fun anAccountWhoseSigningKeyTheServerNeverGot() {
        val a = five().device("a")
        forget("fay", five = true, field = "signing_key")
        sync(a)
        assertEquals(a.account.signingKey, record("fay", five = true)["signing_key"])
        a.moved()
    }

    @Test fun twoDevicesAtTheSameMoment() {
        val five = five()
        val a = five.device("a")
        val b = five.device("b")
        val spy = Spy(five.url, "").apply { beforePut = { beforePut = {}; sync(b) } }
        sync(a, spy)                                                // the same password: the same key, both go on
        a.moved()
        b.moved()
    }

    @Test fun thePasswordWasChangedBetweenTheTwo() {
        val five = five()
        val a = five.device("a")
        val b = five.device("b")
        val spy = Spy(five.url, "").apply { beforePut = { beforePut = {}; AccountSync.changePassword(b.account, "another") } }
        val e = assertFailsWith<LoginFailed> { sync(a, spy) }       // a must not put the old one back
        assertContains(e.message!!, "changed on another device")
        b.moved()
    }

    @Test fun a409LeadsToOneMoreLoginAndNoFurther() {
        val five = five()
        val a = five.device("a")
        val spy = Spy(five.url, "").apply { beforePut = { throw Conflict409("Log in again.") } }
        assertFailsWith<Conflict409> { AccountSync.loggedIn(a.account, spy) }
        assertEquals(2, spy.count("POST /v2/login"))
    }

    @Test fun aPasswordChangedOnOneDeviceAsItsFirstLogin() {
        for (syncedFirst in listOf(true, false)) {
            val five = five()
            if (syncedFirst) sync(five.device("b"))
            val a = five.device("a")
            AccountSync.changePassword(a.account, "another")
            a.moved()
            sync(a)
            val b = five.device("b")
            assertContains(assertFailsWith<LoginFailed> { sync(b) }.message!!, "changed on another device")
            val again = OpenAccount(AccountSync.signIn(b.account.store, five.url, "", "fay", "another", five.kit).account).also { it.load() }
            sync(again)
            assertEquals(setOf("Mail"), sites(again))
        }
    }

    /** Before any device moved the account, the new one does: it opens the keyset from the cut reply first. */
    @Test fun aNewPhone() {
        for (aFirst in listOf(true, false)) {
            val five = five()
            if (aFirst) sync(five.device("a"))
            val store = freshStore()
            val signed = AccountSync.signIn(store, five.url, "", "fay", five.password, five.kit)
            assertEquals(listOf("Mail"), Entries.accountsOf(signed.personal!!).map { it["site"] })
            assertEquals(listOf("Home"), signed.changes.added)
            val open = OpenAccount(signed.account).also { it.load() }
            open.moved()
            assertTrue(store.unlock("fay", five.password).loginKnown(five.url))
            assertTrue(signed.account.sealedFiles().getValue("recovery").isNotEmpty(), "the whole of the account came, not the cut reply")
            sync(open)
            sync(five.device("a"))
        }
    }

    @Test fun aRecovery() {
        for (aFirst in listOf(true, false)) for (here in listOf(true, false)) {
            val five = five()
            if (aFirst) sync(five.device("a"))
            val store = if (here) five.device("a").account.store else freshStore()
            val opened = Recovery.openWithPhrase(store, "fay", five.phrase, if (here) "" else five.url)
            val account = Recovery.prepare(opened, "another", 1, 64, 1).save(store)
            assertEquals(listOf("Mail"), Entries.accountsOf(account.loadVault()).map { it["site"] })
            val open = OpenAccount(store.unlock("fay", "another")).also { it.load() }
            open.moved()
            assertTrue(open.account.loginKnown(five.url))
            sync(open)
            assertFailsWith<LoginFailed> { sync(five.device("b")) }
        }
    }

    /** A server of 5.x saw the Login Key. Without the account's keys it is no way in, before the account moved or after. */
    @Test fun someoneWithTheLoginKeyAloneCannotMoveIt() {
        val five = five()
        val a = five.device("a")
        val thief = AccountServer(five.url)
        val seed = ac.randomBytes(32)
        assertTrue(thief.login("fay", a.account.loginKey!!, seed))
        assertFailsWith<SyncError> { thief.getVault(a.account.personalId) }
        assertFailsWith<SyncError> { thief.putLoginKey("fay", ac.newKeyset(), seed) }
        assertFalse("login_public" in record("fay", five = true))
        sync(a)
        assertFailsWith<LoginFailed> { thief.login("fay", a.account.loginKey!!, seed) }
    }

    @Test fun anAddressTheServerDoesNotKnowIsToldInItsWords() {
        val five = five()
        val a = five.device("a")
        pc("public_urls", "urls" to listOf("https://pass.example.com:443"))
        val e = assertFailsWith<SyncError> { sync(a) }
        assertContains(e.message!!, "does not know the address you use")
        assertFalse(e is LoginFailed)
        pc("public_urls", "urls" to listOf(five.url))
        sync(a)
    }

    /** ... and the server the app is still on when only the app was updated. */
    @Test fun aReal54ServerIsTooOldAndNothingChanges() {
        needLab()
        val made = pc("five_start")
        val url = made["url"] as String
        val said = "needs SecretSpace Server 6.0.0 or newer"
        val store = freshStore()
        assertContains(assertFailsWith<SyncError> { AccountSync.signIn(store, url, "", "fay", made["password"] as String,
            made["secret_key_text"] as String) }.message!!, said)
        assertContains(assertFailsWith<SyncError> { NewAccount.prepare(store, "gwen", "pw", 1, 64, 1)
            .createOn(store, url, "", s("sign_up_code")) }.message!!, said)
        assertContains(assertFailsWith<SyncError> { Recovery.openWithPhrase(store, "fay", made["phrase"] as String, url) }.message!!, said)
        assertIs<List<*>>(store.listAccounts().also { assertTrue(it.isEmpty()) })
    }
}
