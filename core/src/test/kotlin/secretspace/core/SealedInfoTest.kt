package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import secretspace.core.Disk.int
import secretspace.core.Disk.obj
import secretspace.core.Disk.text
import secretspace.core.Disk.with
import secretspace.core.Disk.without
import java.io.File
import java.nio.file.Files
import kotlin.concurrent.thread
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
import secretspace.core.AccountCrypto as ac

/** account.json's names (5.1.8, SEC-48): sealed, moved over at an unlock, and never lost quietly. */
class SealedInfoTest {
    private val cheap = PasswordSecretStore(1, 64, 1)
    private val home: File = Files.createTempDirectory("phone").toFile()
    private val file = File(home, "accounts/alex/account.json")
    private val store = AccountStore(home, cheap)

    private class Keys : DeviceKeys {
        var busy = false
        private val key = ac.randomBytes(32)
        override fun existing(username: String) = if (busy) throw DeviceKeyBusy(java.io.IOException("busy")) else key
        override fun obtain(username: String) = existing(username)
        override fun delete(username: String) {}
    }
    private val keys = Keys()
    private val locked = AccountStore(home, DeviceSecretStore(keys, cheap))

    private fun onDisk() = Json.parseToJsonElement(file.readText()).jsonObject
    private fun write(info: JsonObject) = file.writeText(Disk.prettyJson(info))

    /** alex with a second vault, bob-b (a "-" is never in base64) known and compared, and settings; the file as 5.1.7 left it when ``old``. */
    private fun account(old: Boolean): Account {
        val account = NewAccount.prepare(store, "alex", "pw", 1, 64, 1).createHere(store)
        account.createVault("Family Smith")
        account.rememberContact("bob-b", ac.randomBytes(32), ac.randomBytes(32), true)
        account.setServer("https://10.0.0.9:1", "")
        account.setPqPublished(true)
        if (old) write(account.info.with("format" to JsonPrimitive(2)))
        return account
    }

    private fun assertWhole(account: Account) {
        assertFalse(account.namesDamaged)
        assertEquals(listOf("Personal", "Family Smith"), account.vaultIds().map { account.vaultFile(it).name })
        assertTrue(account.contact("bob-b")!!.verified)
        assertTrue(account.pqKeysSeen)
        assertEquals("https://10.0.0.9:1", account.server!!.text("url"))
    }

    private fun assertSealed() {
        assertEquals(SealedInfo.CLEAR - SealedInfo.DAMAGED + SealedInfo.FIELD, onDisk().keys - SealedInfo.DAMAGED)
        assertEquals(3, onDisk().int("format"))
        val text = file.readText()
        for (name in listOf("bob-b", "Family", "fingerprints_seen", "vaults", "verified", "pq_", "public_key", "members"))
            assertFalse(name in text, name)
        // and nowhere else in the app's files
        home.walkTopDown().filter { it.isFile }.forEach { f ->
            for (name in listOf("bob-b", "Family")) assertFalse(name in f.readText(Charsets.ISO_8859_1), "$name in ${f.name}")
        }
        assertFalse(home.walkTopDown().any { it.name.endsWith(".part") })
    }

    @Test fun whatIsWrittenNamesNobody() {
        account(old = false)
        assertSealed()
        assertWhole(store.unlock("alex", "pw"))
    }

    /** The bytes the design says, made with the PC's code (seal_account_info): the iPhone's test has the same ones. */
    @Test fun theBlobIsTheOneOfTheDesign() {
        val key = SealedInfo.key(mapOf("personal_vault_key" to "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="))
        val info = Json.parseToJsonElement("""{"format":3,"username":"Mária","server":null,
            "vaults":{"ab":{"name":"Wörk"}},"fingerprints_seen":{"bob ✓":{"verified":true}}}""").jsonObject
        val stored = SealedInfo.seal(info, key, "Mária", ByteArray(12) { it.toByte() })
        assertEquals("bhmVjI/rF8E9T6QGRt/LN/znqCkAA44csgbKybxhe7pATwAFgXkoPIsnFWkkrz8z8jmYl328Lfh/N0OSzdlRIX/Dkq" +
            "xaQ64BhUYMTzo+pYccVtfkYD/Z0yk4d0TbyvugshDG1w==", stored.obj("sealed")!!.text("ciphertext"))
        assertEquals("AAECAwQFBgcICQoL", stored.obj("sealed")!!.text("nonce"))
        assertEquals(info, SealedInfo.open(stored, key, "Mária"))
        assertEquals(info, SealedInfo.open(stored, key, "Ma\u0301ria"))              // the same name, written in another way
        assertFailsWith<NamesDamaged> { SealedInfo.open(stored, key, "Maria") }      // bound to the account
        assertFailsWith<NamesDamaged> { SealedInfo.open(stored, ac.randomBytes(32), "Mária") }
    }

    @Test fun aFieldThisVersionDoesNotKnowIsSealedToo() {
        val account = account(old = true)
        write(onDisk().with("from_later" to JsonPrimitive("bob-b")))
        store.unlock("alex", "pw")
        assertSealed()
        assertEquals("bob-b", store.unlock("alex", "pw").info.text("from_later"))
        assertNotNull(account)
    }

    // ------------------------------------------------------------------ the move at an unlock
    @Test fun anOldFileIsMovedOverAtItsUnlockOnce() {
        account(old = true)
        val before = onDisk()
        val first = file.readText()
        assertFailsWith<CryptoError> { store.unlock("alex", "wrong") }
        assertEquals(first, file.readText())                             // a wrong password moves nothing
        assertWhole(store.unlock("alex", "pw"))
        assertSealed()
        assertEquals(before["secret_key"], onDisk()["secret_key"])
        val after = file.readText()
        val again = store.unlock("alex", "pw")
        assertWhole(again)
        assertEquals(before.without("format"), again.info.without("format"))
        assertEquals(after, file.readText(), "nothing written the second time")
    }

    /** With 5.1.7's change of the Secret Key: both at one unlock, or either one first. */
    @Test fun itWorksWithTheSecretKeysUpgradeInEitherOrder() {
        fun scheme() = onDisk().obj("secret_key")!!.text("scheme")
        account(old = true)
        val both = locked.unlock("alex", "pw")                           // from 5.1.6: both at once
        assertTrue(both.secretKeyUpgraded)
        assertWhole(both); assertSealed(); assertEquals("device", scheme())
        assertWhole(locked.unlock("alex", "pw"))
        both.setInfo("sync_on_unlock", JsonPrimitive(true))              // and the open account keeps both
        assertSealed(); assertEquals("device", scheme())

        file.parentFile.deleteRecursively()
        account(old = true)
        keys.busy = true                                                 // the names first, the key at a later unlock
        assertFalse(locked.unlock("alex", "pw").secretKeyUpgraded)
        assertSealed(); assertEquals("password", scheme())
        keys.busy = false
        val names = onDisk()["sealed"]
        assertTrue(locked.unlock("alex", "pw").secretKeyUpgraded)
        assertSealed(); assertEquals("device", scheme()); assertEquals(names, onDisk()["sealed"])
        assertWhole(locked.unlock("alex", "pw"))

        val old = locked.unlock("alex", "pw").info.with("format" to JsonPrimitive(2))
        write(old)                                                       // from 5.1.7: the key first
        assertFalse(locked.unlock("alex", "pw").secretKeyUpgraded)
        assertSealed(); assertEquals(old["secret_key"], onDisk()["secret_key"])
        assertWhole(locked.unlock("alex", "pw"))
    }

    @Test fun aMoveThatFailsKeepsTheOldFileAndUnlocks() {
        account(old = true)
        val before = file.readText()
        val full = AccountStore(home, cheap).apply { writeFile = { _, _ -> throw java.io.IOException("full") } }
        assertWhole(full.unlock("alex", "pw"))
        assertEquals(before, file.readText())
        // What does not come back out of the blob as it went in (here half a character) is not written.
        val odd = before.replaceFirst("{", "{\n  \"odd\": \"\\ud800\",")
        file.writeText(odd)
        assertWhole(store.unlock("alex", "pw"))
        assertEquals(odd, file.readText())
        file.writeText(before)
        assertWhole(store.unlock("alex", "pw"))
        assertSealed()
    }

    @Test fun manyUnlocksAtOnceLeaveOneGoodFile() {
        account(old = true)
        val got = java.util.Collections.synchronizedList(mutableListOf<Any?>())
        (1..6).map { thread { got += runCatching { locked.unlock("alex", "pw").vaultIds().size }.getOrElse { it } } }.forEach { it.join() }
        assertEquals(List<Any?>(6) { 2 }, got.toList())
        assertSealed()
        assertWhole(locked.unlock("alex", "pw"))
    }

    // ------------------------------------------------------------------ damage
    /** Every way the blob can be broken; what is left opens, and nothing takes it for "nobody known yet". */
    private fun broken(good: JsonObject): Map<String, JsonObject> {
        val names = good.obj("sealed")!!
        fun names(vararg p: Pair<String, kotlinx.serialization.json.JsonElement>) = good.with("sealed" to names.with(*p))
        val flipped = ac.unb64(names.text("ciphertext"), "x").also { it[5] = (it[5].toInt() xor 1).toByte() }
        val cut = ac.unb64(names.text("ciphertext"), "x").copyOf(10)
        return mapOf("flipped" to names("ciphertext" to JsonPrimitive(ac.b64(flipped))), "cut" to names("ciphertext" to JsonPrimitive(ac.b64(cut))),
            "empty" to names("ciphertext" to JsonPrimitive("")), "no base64" to names("ciphertext" to JsonPrimitive("?")),
            "nonce" to names("nonce" to JsonPrimitive(ac.b64(ByteArray(12)))), "short nonce" to names("nonce" to JsonPrimitive("AAAA")),
            "version" to names("v" to JsonPrimitive(0)), "gone" to good.without("sealed"), "null" to good.with("sealed" to JsonNull),
            "called old" to good.with("format" to JsonPrimitive(2), "sealed" to JsonNull),
            "replaced by clear ones" to good.without("sealed").with("vaults" to JsonObject(emptyMap()),
                "fingerprints_seen" to JsonObject(emptyMap())))
    }

    @Test fun damageIsReportedAndNothingIsWrittenOverIt() {
        account(old = false)
        for ((how, bad) in broken(onDisk())) {
            write(bad)
            val text = file.readText()
            val account = store.unlock("alex", "pw")
            assertTrue(account.namesDamaged, how)
            assertEquals(listOf(account.personalId), account.vaultIds(), how)
            account.saveVault(account.loadVault())                       // the Personal vault goes on working
            val contact = ac.randomBytes(32)
            for (what in listOf<() -> Unit>({ account.setInfo("x", JsonPrimitive(1)) }, { account.createVault("New") },
                { account.rememberContact("bob-b", contact, contact, false) }, { account.setServer(null) },
                { AccountSync.loggedIn(account) }, { AccountSync.connect(account, "https://127.0.0.1:9", "", "") },
                { OpenAccount(account).sync { _, _ -> null } }, { OpenAccount(account).checkMembership() }))
                assertContains(assertFailsWith<NamesDamaged>(how) { what() }.message!!, "damaged")
            assertEquals(text, file.readText(), how)
        }
    }

    @Test fun aClearFieldBesideTheBlobIsNotBelieved() {
        val account = account(old = false)
        write(onDisk().with("fingerprints_seen" to JsonObject(emptyMap()), "vaults" to JsonObject(emptyMap()), "pq_keys_seen" to JsonNull))
        assertWhole(store.unlock("alex", "pw"))
        write(onDisk().with("format" to JsonPrimitive(2)))               // called an old file, the blob still there
        assertWhole(store.unlock("alex", "pw"))
        account.setInfo("x", JsonPrimitive(1))
        assertSealed()
    }

    @Test fun anotherAccountsBlobDoesNotPass() {
        account(old = false)
        NewAccount.prepare(store, "eve", "pw", 1, 64, 1).createHere(store)
        val eve = Json.parseToJsonElement(File(home, "accounts/eve/account.json").readText()).jsonObject
        write(onDisk().with("sealed" to eve["sealed"]!!))
        assertTrue(store.unlock("alex", "pw").namesDamaged)
    }

    @Test fun aNewPasswordOrARecoveryKeepsTheNamesAsTheyAre() {
        val account = account(old = false)
        account.setServer(null)
        val good = onDisk()
        store.unlock("alex", "pw").changePassword("new pw")
        assertEquals(good["sealed"], onDisk()["sealed"])
        assertNotEquals(good["secret_key"], onDisk()["secret_key"])
        assertEquals(2, store.unlock("alex", "new pw").vaultIds().size)
        write(broken(onDisk()).getValue("flipped"))
        val bad = onDisk()["sealed"]
        store.unlock("alex", "new pw").changePassword("third")           // also while they are damaged
        assertEquals(bad, onDisk()["sealed"])
        assertTrue(store.unlock("alex", "third").namesDamaged)
    }

    @Test fun onlyTheUserStartsTheListsAgain() {
        account(old = false)
        val bad = broken(onDisk()).getValue("flipped")
        write(bad)
        val account = store.unlock("alex", "pw")
        account.forgetNames()
        assertFalse(account.namesDamaged)
        assertSealed()
        assertEquals(bad["sealed"], onDisk()["sealed_damaged"])         // kept: the keys of a vault on this phone only are in it
        account.createVault("New")
        val again = store.unlock("alex", "pw")
        assertFalse(again.namesDamaged)
        assertEquals(2, again.vaultIds().size)
        assertNull(again.contact("bob-b"))
        assertNotNull(again.server)
        val whole = file.readText()
        again.forgetNames()                                              // nothing to forget: nothing happens
        assertEquals(whole, file.readText())
        assertEquals(2, again.vaultIds().size)
    }

    // ------------------------------------------------------------------ other versions
    /** 5.1.7 takes formats 1 and 2 only, and refuses this one by name before it writes anything. */
    @Test fun anOlderAppRefusesTheFile() {
        account(old = false)
        assertFalse(onDisk().int("format") in listOf(AccountStore.ACCOUNT_FORMAT, AccountStore.OLD_ACCOUNT_FORMAT))
    }

    @Test fun aLaterVersionsFileIsNotCalledDamaged() {
        account(old = false)
        val good = onDisk()
        for (later in listOf(good.with("format" to JsonPrimitive(4)),
            good.with("sealed" to good.obj("sealed")!!.with("v" to JsonPrimitive(2))))) {
            write(later)
            val e = assertFailsWith<IllegalStateException> { store.unlock("alex", "pw") }
            assertContains(e.message!!, "newer SecretSpace")
        }
    }

    @Test fun whatIsNeededBeforeAnUnlockIsInTheClear() {
        account(old = false)
        assertEquals("https://10.0.0.9:1", store.readAnyInfo("alex").obj("server")!!.text("url"))
        assertContentEquals(store.storedSecret("alex", "pw"), ac.parseSecretKey(store.unlock("alex", "pw").secretKeyText))
    }
}
