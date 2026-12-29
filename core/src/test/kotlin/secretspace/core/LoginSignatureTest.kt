package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import secretspace.core.Disk.text
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import secretspace.core.AccountCrypto as ac

/**
 * 6.0, a login that is worth nothing anywhere else (DESIGN-SEC-6.0.md): what
 * is derived and signed, against the vectors every app and the server share
 * (login-vectors.json, from the server's repository), and what is kept.
 */
class LoginSignatureTest {
    private val v = Json.parseToJsonElement(javaClass.getResource("/login-vectors.json")!!.readText(Charsets.UTF_8)).jsonObject
    private val cases = v["cases"]!!.jsonArray.map { it.jsonObject }
    private fun JsonObject.s(key: String) = this[key]!!.jsonPrimitive.content
    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // ------------------------------------------------------------------ the vectors
    @Test fun theLoginSeedIsTheOneOfTheVectors() {
        assertEquals(3, cases.size)
        for (c in cases) {
            val seed = ac.loginSeed(hex(v.s("stretched")), hex(v.s("secret_key")), c.s("username"))
            assertEquals(c.s("login_seed"), seed.toHex())
            assertEquals(c.s("login_public"), ac.loginPublicOf(seed))
        }
    }

    @Test fun theMessagesAndSignaturesAreThoseOfTheVectors() {
        val keyset = mapOf("ed25519_seed" to ac.b64(hex(v.s("signing_seed"))), "recovery_proof" to "x")
        assertEquals(v.s("signing_key"), ac.b64(ac.signingKeyOf(keyset)))
        for (c in cases) {
            val extras = mapOf(ac.LOGIN to "-", ac.LOGIN_KEY to c.s("login_public"),
                ac.RECOVER to ac.recoverExtra(c.s("login_public"), v.s("keyset"), v.s("recovery")))
            for ((what, extra) in extras) {
                val want = c[what]!!.jsonObject
                val message = ac.loginMessage(what, c.s("username"), c.s("nonce"), c.s("certificate"), c.s("origin"), extra)
                assertEquals(want.s("extra"), extra)
                assertContentEquals(want.s("message").toByteArray(Charsets.UTF_8), message)
                assertEquals(want.s("signature"), if (what == ac.LOGIN) ac.signLogin(hex(c.s("login_seed")), message)
                    else ac.sign(keyset, message))
            }
            assertEquals(c.s("origin"), AccountServer.originOf(c.s("origin")))
        }
    }

    @Test fun theSeedIsTheSameInTheOldFormatAndIsNoneOfTheOtherKeys() {
        val secret = ac.newSecretKey()
        val salt = ac.randomBytes(16)
        val (auk, login, seed) = ac.deriveAccountKeys("pw", secret, "dana", salt, 1, 64, 1)
        val (_, oldLogin, oldSeed) = ac.deriveAccountKeys("pw", secret, "dana", salt, 1, 64, 1, ac.OLD)
        assertContentEquals(seed, oldSeed)
        assertEquals(4, listOf(auk, login, seed, oldLogin).map { it.toHex() }.toSet().size)
        assertNotEquals(seed.toHex(), ac.deriveAccountKeys("pw", secret, "dana", ac.randomBytes(16), 1, 64, 1).third.toHex())
    }

    @Test fun aLineEndCannotMakeOneFieldIntoTwo() {
        for (end in listOf("\n", "\r")) for (field in 0..4) {
            val f = mutableListOf("alice", "N", "-", "http://a:1", "-").also { it[field] += end + "x" }
            val e = assertFailsWith<CryptoError> { ac.loginMessage("login", f[0], f[1], f[2], f[3], f[4]) }
            assertContains(e.message!!, "cannot be signed")
        }
    }

    // ------------------------------------------------------------------ the address
    @Test fun theAddressAsItIsSigned() {
        for ((url, origin) in listOf(
            "https://pass.example.com" to "https://pass.example.com:443",
            "http://pass.example.com" to "http://pass.example.com:80",
            "https://Pass.Example.COM:59872/some/path/" to "https://pass.example.com:59872",
            "HTTPS://10.0.0.5:443" to "https://10.0.0.5:443",
            "https://[2001:DB8::7]:59872" to "https://[2001:db8::7]:59872",
            "https://[2001:db8::7]" to "https://[2001:db8::7]:443",
            "https://m\u00fcller.example" to "https://xn--mller-kva.example:443",
            "https://my_nas:59872" to "https://my_nas:59872",
            " http://127.0.0.1:8787 " to "http://127.0.0.1:8787")) assertEquals(origin, AccountServer.originOf(url))
    }

    @Test fun anAddressThatIsNone() {
        for (url in listOf("", "ftp://a", "https://", "https://a:99999", "https://" + "\u00fc".repeat(80) + ".example", "a")) {
            assertContains(assertFailsWith<SyncError>(url) { AccountServer.originOf(url) }.message!!, "not valid")
        }
    }

    /** As the PC writes them into "logins_known" (accounts._server_name). */
    @Test fun aServerHasOneNameHoweverItsAddressIsWritten() {
        for ((url, name) in listOf(
            "https://Pass.Example.com/" to "[pass.example.com]:443",
            "https://10.0.0.5:59872/a/b/" to "[10.0.0.5]:59872/a/b",
            "http://10.0.0.5:59872" to "[10.0.0.5]:59872",
            "https://[2001:DB8::7]:59872" to "[2001:db8::7]:59872",
            "https://my_nas:59872/x" to "[my_nas]:59872/x",
            "https://m\u00fcller.example" to "[m\u00fcller.example]:443")) assertEquals(name, Servers.name(url))
        assertFalse(Servers.same("https://my_nas:1", "https://your_nas:1"))
        assertFalse(Servers.same("https://my_nas:1", "https://my_nas:2"))
    }

    // ------------------------------------------------------------------ one-time numbers of a server's own making
    private inner class Answers(val nonce: JsonElement) : AccountServer("http://test.invalid") {
        var logins = 0
        override fun exchange(method: String, path: String, body: JsonElement?, headers: Map<String, String>,
                              signed: SignedBody?): JsonObject {
            if (path == "/v2/challenge") return JsonObject(mapOf("nonce" to nonce))
            logins++
            return JsonObject(mapOf("session" to JsonPrimitive("s")))
        }
    }

    @Test fun aNumberThatIsNoneIsNotSigned() {
        val key = ByteArray(32)
        val good = "A".repeat(40)
        for (bad in listOf(JsonNull, JsonPrimitive(7), JsonPrimitive(""), JsonPrimitive("short"), JsonPrimitive("A".repeat(300)),
            JsonArray(listOf(JsonPrimitive(good))), JsonPrimitive(good + "\n"), JsonPrimitive(good + " x"),
            JsonPrimitive(good + "\n" + "ab".repeat(32) + "\nhttps://real.example:443\n-"))) {
            val server = Answers(bad)
            assertContains(assertFailsWith<SyncError>("$bad") { server.login("alice", key, key) }.message!!, "cannot be used")
            assertEquals(0, server.logins, "$bad")
        }
        assertFalse(Answers(JsonPrimitive("$good==")).also { it.login("alice", key, key) }.logins != 1)
    }

    // ------------------------------------------------------------------ the memory of known logins
    private val home = Files.createTempDirectory("known").toFile()
    private val store = AccountStore(home, PasswordSecretStore(1, 64, 1))
    private val file = File(home, "accounts/dana/account.json")
    private val url = "https://10.0.0.5:59872"

    private fun dana(): Account {
        NewAccount.prepare(store, "dana", "pw", 1, 64, 1).createHere(store)
        return store.unlock("dana", "pw")
    }

    @Test fun whatIsRememberedIsSealedAndNeverCleared() {
        val account = dana()
        assertFalse(account.loginKnown(url))
        account.setServer(url)
        account.noteLoginKnown("$url/")
        assertFalse("logins_known" in file.readText() || "10.0.0.5]" in file.readText())
        account.setServer("https://10.0.0.6")                   // another server
        account.noteLoginKnown("https://10.0.0.6")
        account.setServer(null)                                 // none
        AccountSync.changePassword(account, "pw-2")
        for (a in listOf(account, store.unlock("dana", "pw-2"))) {
            assertTrue(a.loginKnown(url) && a.loginKnown("https://10.0.0.6"))
            assertTrue(a.loginKnown("http://10.0.0.5:59872"), "HTTPS turned off or on: the same server")
            assertFalse(a.loginKnown("https://10.0.0.5"))
        }
        assertTrue(store.loginKnownHere("dana", account.keyset, url))
        assertFalse(store.loginKnownHere("dana", account.keyset, "https://10.0.0.7"))
        assertFalse(store.loginKnownHere("nobody", account.keyset, url))
        assertEquals(listOf("[10.0.0.5]:59872", "[10.0.0.6]:443"),
            (store.unlock("dana", "pw-2").info["logins_known"] as JsonArray).map { it.jsonPrimitive.content })
    }

    /** The same account opened twice (the app, and work still running for it): the one that knows less writes last. */
    @Test fun anAccountOpenedEarlierDoesNotWipeIt() {
        dana()
        val early = store.unlock("dana", "pw")
        store.unlock("dana", "pw").noteLoginKnown(url)
        early.setInfo("x", JsonPrimitive(1))
        assertTrue(store.unlock("dana", "pw").loginKnown(url) && early.loginKnown(url))
    }

    /** What the phone kept is damaged: nobody can tell any more, so the server it is on counts as known (the user is asked). */
    @Test fun damageDoesNotOpenAWayBackToTheOldLogin() {
        dana().also { it.setServer(url); it.noteLoginKnown(url) }
        val stored = Json.parseToJsonElement(file.readText()).jsonObject
        val sealed = stored["sealed"]!!.jsonObject
        file.writeText(JsonObject(stored + ("sealed" to JsonObject(sealed + ("ciphertext" to
            JsonPrimitive(ac.b64(ac.unb64(sealed.text("ciphertext"), "x").also { it[0] = (it[0] + 1).toByte() })))))).toString())
        val account = store.unlock("dana", "pw")
        assertTrue(account.namesDamaged)
        account.noteLoginKnown(url)                             // nothing is written over the damage
        assertTrue(store.loginKnownHere("dana", account.keyset, url))
        account.forgetNames()
        assertTrue(account.loginKnown(url) && store.unlock("dana", "pw").loginKnown(url))
    }

    @Test fun anAccountOpenWithoutItsSeedCountsAsEnded() {
        val account = dana().also { it.setServer("http://127.0.0.1:9"); it.loginSeed = null }
        assertContains(assertFailsWith<SyncError> { AccountSync.loggedIn(account) }.message!!, "Lock and unlock")
        assertContains(assertFailsWith<SyncError> { AccountSync.connect(account, "http://127.0.0.1:9", "", "") }.message!!, "Lock and unlock")
    }

    @Test fun theErrorsSayWhatTheyMeanForTheRestOfTheSync() {
        assertTrue(LoginForgotten().endsSync)
        assertContains(LoginForgotten().message!!, "Press Sync in the app")
        assertContains(LoginForgotten().message!!, "Nothing was changed")
    }
}
