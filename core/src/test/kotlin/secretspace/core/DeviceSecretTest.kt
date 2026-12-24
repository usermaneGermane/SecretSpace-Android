package secretspace.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import secretspace.core.Disk.text
import secretspace.core.Disk.with
import secretspace.core.Disk.without
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import secretspace.core.AccountCrypto as ac

private const val WRONG = "Wrong master password or Secret Key."

/** Device keys in memory, which can be lost, swapped, or not answer. */
private class FakeKeys : DeviceKeys {
    val held = mutableMapOf<String, ByteArray>()
    var busy = false
    var asked = 0

    override fun existing(username: String): ByteArray {
        asked++
        if (busy) throw DeviceKeyBusy(IOException("busy"))
        return held[username] ?: throw DeviceKeyLost("none")
    }

    override fun obtain(username: String): ByteArray {
        if (busy) throw DeviceKeyBusy(IOException("busy"))
        return held.getOrPut(username) { ac.randomBytes(32) }
    }

    override fun delete(username: String) { held.remove(username) }
}

/** The scheme "device" (5.1.7): the stored Secret Key opens with the password AND this phone's key. */
class DeviceSecretTest {
    private val cheap = PasswordSecretStore(1, 64, 1)
    private val keys = FakeKeys()
    private val store = DeviceSecretStore(keys, cheap)
    private val secret = ac.newSecretKey()

    private fun scheme(record: JsonElement?) = (record as JsonObject).text("scheme")

    // ------------------------------------------------------------------ the record
    @Test fun aRecordOpensWithThePasswordAndTheDeviceKey() {
        val record = store.protect(secret, "Mária", "ﬁancé Ω")
        assertEquals("device", scheme(record))
        assertEquals(cheap.protect(secret, "Mária", "x").keys + "device_key_id", record.keys)
        assertContentEquals(secret, store.unprotect(record, "Mária", "fiancé Ω"))        // NFKC, as before
        assertEquals(WRONG, assertFailsWith<CryptoError> { store.unprotect(record, "Mária", "fiance") }.message)
    }

    /** What someone with a copy of the files can try: the right password is not enough. */
    @Test fun thePasswordAloneOpensNothing() {
        val record = store.protect(secret, "alex", "pw")
        assertFailsWith<CryptoError> { cheap.open(record, "alex", "pw") { it } }
        assertFailsWith<CryptoError> { cheap.unprotect(record.with("scheme" to JsonPrimitive("password")), "alex", "pw") }
        // ... nor the key derivation with a guessed (zero, empty) device key
        val label = "SecretSpace device-locked Secret Key 1".toByteArray()
        for (guess in listOf(ByteArray(32), ByteArray(0))) assertFailsWith<CryptoError> {
            cheap.open(record, "alex", "pw") { ac.hkdf(it + guess, ByteArray(0), label) }
        }
        // the design, spelled out: HKDF-SHA256(argon2id(password) || device key, info = label), AAD = the account
        assertContentEquals(secret, cheap.open(record, "alex", "pw") {
            ac.hkdf(it + keys.held["alex"]!!, ByteArray(0), label)
        })
    }

    /** ... and the device key alone neither. */
    @Test fun theDeviceKeyAloneOpensNothing() {
        val record = store.protect(secret, "alex", "pw")
        for (pw in listOf("", "Pw", "pw ")) assertFailsWith<CryptoError> { store.unprotect(record, "alex", pw) }
    }

    @Test fun aRecordIsBoundToItsAccount() {
        val record = store.protect(secret, "alex", "pw")
        keys.held["bob"] = keys.held["alex"]!!
        assertFailsWith<CryptoError> { store.unprotect(record, "bob", "pw") }
    }

    @Test fun aLostKeyAsksForTheKitAndABusyKeyStoreSaysSo() {
        val record = store.protect(secret, "alex", "pw")
        keys.busy = true
        assertTrue(assertFailsWith<SecretKeyUnavailable> { store.unprotect(record, "alex", "pw") }.mayPass)
        keys.busy = false
        assertContentEquals(secret, store.unprotect(record, "alex", "pw"))              // it passed
        keys.held.clear()
        assertFalse(assertFailsWith<SecretKeyUnavailable> { store.unprotect(record, "alex", "pw") }.mayPass)
    }

    @Test fun anotherDeviceKeyIsNotAWrongPassword() {
        val record = store.protect(secret, "alex", "pw")
        keys.held["alex"] = ac.randomBytes(32)
        assertFalse(assertFailsWith<SecretKeyUnavailable> { store.unprotect(record, "alex", "pw") }.mayPass)
        assertFailsWith<SecretKeyUnavailable> { store.unprotect(record, "alex", "wrong") }
    }

    @Test fun aDamagedRecordAsksForTheKit() {
        val record = store.protect(secret, "alex", "pw")
        for (field in listOf("device_key_id", "salt", "nonce", "sealed", "passes", "v")) {
            assertFailsWith<SecretKeyUnavailable>(field) { store.unprotect(record.without(field), "alex", "pw") }
        }
        assertFailsWith<SecretKeyUnavailable> { store.unprotect(null, "alex", "pw") }
        assertFailsWith<SecretKeyUnavailable> { store.unprotect(JsonNull, "alex", "pw") }
    }

    @Test fun theKeyIdSaysNothingOfTheKey() {
        val record = store.protect(secret, "alex", "pw")
        val id = record.text("device_key_id")!!
        assertEquals(16, id.length)
        assertFalse(keys.held["alex"]!!.toHex().contains(id))
        assertEquals(id, store.protect(secret, "alex", "other").text("device_key_id"))   // the same key, reused
        assertNotEquals(id, store.protect(secret, "bob", "pw").text("device_key_id"))
    }

    @Test fun aKeyStoreThatDoesNotWorkKeepsTheOldWay() {
        keys.busy = true
        val record = store.protect(secret, "alex", "pw")
        assertEquals("password", scheme(record))
        assertContentEquals(secret, store.unprotect(record, "alex", "pw"))
        assertContentEquals(secret, cheap.unprotect(record, "alex", "pw"))
        assertNull(store.upgrade(record, secret, "alex", "pw"))
    }

    @Test fun onlyAnOldRecordIsUpgraded() {
        val old = cheap.protect(secret, "alex", "pw")
        assertContentEquals(secret, store.unprotect(old, "alex", "pw"))
        assertEquals(0, keys.asked)
        val better = store.upgrade(old, secret, "alex", "pw")!!
        assertEquals("device", scheme(better))
        assertContentEquals(secret, store.unprotect(better, "alex", "pw"))
        assertNull(store.upgrade(better, secret, "alex", "pw"))
        assertNull(store.upgrade(null, secret, "alex", "pw"))
        assertNull(store.upgrade(JsonObject(mapOf("scheme" to JsonPrimitive("dpapi"))), secret, "alex", "pw"))
    }

    /** An app that knows only the password scheme (an older one, and the PC in the same words) asks for the kit. */
    @Test fun anAppWithoutTheSchemeAsksForTheKit() {
        val e = assertFailsWith<SecretKeyUnavailable> { cheap.unprotect(store.protect(secret, "alex", "pw"), "alex", "pw") }
        assertEquals("The stored Secret Key is in a form this SecretSpace does not know.", e.message)
    }

    // ------------------------------------------------------------------ accounts
    private fun home() = Files.createTempDirectory("phone").toFile()
    private fun File.json(name: String = "alex") = File(this, "accounts/$name/account.json")
    private fun File.record(name: String = "alex") =
        kotlinx.serialization.json.Json.parseToJsonElement(json(name).readText()).jsonObject["secret_key"]!!.jsonObject

    /** An account as 5.1.6 left it, and its Secret Key as the kit has it. */
    private fun oldAccount(home: File): String {
        val made = NewAccount.prepare(AccountStore(home, cheap), "alex", "pw", 1, 64, 1)
        made.createHere(AccountStore(home, cheap))
        assertEquals("password", scheme(home.record()))
        return made.secretKeyText
    }

    @Test fun anOldAccountIsUpgradedAtItsUnlockOnce() {
        val home = home()
        val kit = oldAccount(home)
        val phone = AccountStore(home, store)
        assertFailsWith<CryptoError> { phone.unlock("alex", "wrong") }
        assertEquals("password", scheme(home.record()))
        assertTrue(keys.held.isEmpty())                                  // a wrong password makes nothing
        val before = AccountStore(home, cheap).unlock("alex", "pw").info
        val first = phone.unlock("alex", "pw")
        assertTrue(first.secretKeyUpgraded)
        assertEquals(kit, first.secretKeyText)
        assertEquals("device", scheme(home.record()))
        assertEquals(home.record(), first.info["secret_key"])
        // nothing else that account.json says changed
        fun rest(info: JsonObject) = info.without("secret_key").without("format")
        assertEquals(rest(before), rest(phone.unlock("alex", "pw").info))
        val after = home.json().readText()
        val again = phone.unlock("alex", "pw")
        assertFalse(again.secretKeyUpgraded)
        assertEquals(kit, again.secretKeyText)
        assertEquals(after, home.json().readText())
        assertEquals(WRONG, assertFailsWith<CryptoError> { phone.unlock("alex", "wrong") }.message)
        assertEquals(kit, ac.formatSecretKey(phone.storedSecret("alex", "pw")))
    }

    @Test fun anUpgradeThatFailsLeavesTheOldRecordAndUnlocks() {
        class Failing(val how: () -> JsonObject?) : SecretStore by store {
            override fun upgrade(record: JsonElement?, secret: ByteArray, username: String, password: String) = how()
        }
        val home = home()
        val kit = oldAccount(home)
        val before = home.json().readText()
        val ways = listOf<() -> JsonObject?>({ null }, { throw IOException("full") }, { throw CryptoError("odd") },
            { throw OutOfMemoryError("argon2") })
        for (how in ways) {
            val account = AccountStore(home, Failing(how)).unlock("alex", "pw")
            assertEquals(kit, account.secretKeyText)
            assertFalse(account.secretKeyUpgraded)
            assertEquals(before, home.json().readText())
        }
        keys.busy = true
        assertFalse(AccountStore(home, store).unlock("alex", "pw").secretKeyUpgraded)
        assertEquals(before, home.json().readText())
    }

    /** The new record must give the same secret back before it replaces the old one. */
    @Test fun anUpgradeThatDoesNotReadBackIsDropped() {
        class Fickle : DeviceKeys by keys {                              // hands out another key each time
            override fun obtain(username: String) = ac.randomBytes(32)
            override fun existing(username: String) = keys.obtain(username)
        }
        val home = home()
        oldAccount(home)
        val before = home.json().readText()
        assertFalse(AccountStore(home, DeviceSecretStore(Fickle(), cheap)).unlock("alex", "pw").secretKeyUpgraded)
        assertEquals(before, home.json().readText())
    }

    /** The password was changed while the upgrade was being made: the newer record stays. */
    @Test fun anUpgradeNeverReplacesANewerRecord() {
        val home = home()
        val kit = oldAccount(home)
        val plain = AccountStore(home, cheap)
        val slow = object : SecretStore by store {
            override fun upgrade(record: JsonElement?, secret: ByteArray, username: String, password: String): JsonObject? {
                val made = store.upgrade(record, secret, username, password)
                plain.unlock("alex", "pw").changePassword("new pw")      // meanwhile, elsewhere in the app
                return made
            }
        }
        assertFalse(AccountStore(home, slow).unlock("alex", "pw").secretKeyUpgraded)
        assertEquals("password", scheme(home.record()))
        assertEquals(kit, ac.formatSecretKey(cheap.unprotect(home.record(), "alex", "new pw")))
    }

    /** An account opened before the upgrade (work still running after a lock) must not put the old record back. */
    @Test fun aSettingWrittenByAnOlderSessionKeepsTheNewRecord() {
        val home = home()
        oldAccount(home)
        val stale = AccountStore(home, cheap).unlock("alex", "pw")
        val phone = AccountStore(home, store)
        phone.unlock("alex", "pw")
        val renewed = home.record()
        stale.setInfo("sync_on_unlock", JsonPrimitive(true))
        assertEquals(renewed, home.record())
        assertEquals(renewed, stale.info["secret_key"])
        assertEquals(JsonPrimitive(true), phone.unlock("alex", "pw").info["sync_on_unlock"])
    }

    @Test fun twoUnlocksAtOnceLeaveOneGoodRecord() {
        val home = home()
        val kit = oldAccount(home)
        val phone = AccountStore(home, DeviceSecretStore(DeviceKeyFiles(File(home, "keys"), FakeKeystore(), 0), cheap))
        repeat(5) {
            val go = CountDownLatch(1)
            val got = java.util.Collections.synchronizedList(mutableListOf<Any>())
            val all = (1..4).map {
                thread {
                    go.await(5, TimeUnit.SECONDS)
                    got += runCatching { phone.unlock("alex", "pw").secretKeyText }.getOrElse { e -> e }
                }
            }
            go.countDown()
            all.forEach { it.join() }
            assertEquals(List<Any>(4) { kit }, got.toList())
        }
        assertEquals("device", scheme(home.record()))
        assertEquals(kit, phone.unlock("alex", "pw").secretKeyText)
    }

    @Test fun aLostDeviceKeyIsMendedWithTheKit() {
        val home = home()
        val kit = oldAccount(home)
        val phone = AccountStore(home, store)
        phone.unlock("alex", "pw")
        keys.held.clear()
        assertFalse(assertFailsWith<SecretKeyNeeded> { phone.unlock("alex", "pw") }.mayPass)
        assertFailsWith<SecretKeyNeeded> { phone.storedSecret("alex", "pw") }
        assertFalse(phone.unlock("alex", "pw", kit).secretKeyUpgraded)   // no notice: the kit was just used
        assertEquals("device", scheme(home.record()))
        assertEquals(kit, phone.unlock("alex", "pw").secretKeyText)
    }

    @Test fun aBusyKeyStoreNeverLocksAnyoneOut() {
        val home = home()
        val kit = oldAccount(home)
        val phone = AccountStore(home, store)
        phone.unlock("alex", "pw")
        val key = keys.held["alex"]!!
        keys.busy = true
        val e = assertFailsWith<SecretKeyNeeded> { phone.unlock("alex", "pw") }
        assertTrue(e.mayPass)
        assertTrue(e.message!!.contains("Try again"), e.message)
        assertTrue(assertFailsWith<SecretKeyNeeded> { phone.storedSecret("alex", "pw") }.mayPass)
        assertEquals(kit, phone.unlock("alex", "pw", kit).secretKeyText)                 // the kit opens it now
        assertEquals("password", scheme(home.record()))
        assertEquals(kit, phone.unlock("alex", "pw").secretKeyText)
        keys.busy = false
        assertTrue(phone.unlock("alex", "pw").secretKeyUpgraded)                         // and back again later
        assertContentEquals(key, keys.held["alex"]!!)
    }

    @Test fun aNewPasswordKeepsTheDeviceKey() {
        val home = home()
        val phone = AccountStore(home, store)
        val made = NewAccount.prepare(phone, "alex", "pw", 1, 64, 1)
        val account = made.createHere(phone)
        assertEquals("device", scheme(home.record()))                    // a new account has it from the start
        assertFalse(phone.unlock("alex", "pw").secretKeyUpgraded)
        val key = keys.held["alex"]!!
        account.changePassword("new pw")
        assertEquals("device", scheme(home.record()))
        assertContentEquals(key, keys.held["alex"]!!)
        assertEquals(made.secretKeyText, phone.unlock("alex", "new pw").secretKeyText)
        assertFailsWith<CryptoError> { phone.unlock("alex", "pw") }
        keys.busy = true                                                 // a broken key store does not fail the change
        account.changePassword("third")
        assertEquals("password", scheme(home.record()))
        assertEquals(made.secretKeyText, phone.unlock("alex", "third").secretKeyText)
    }

    @Test fun aRecoveryStoresTheNewSecretUnderTheDeviceKey() {
        val home = home()
        val phone = AccountStore(home, store)
        val made = NewAccount.prepare(phone, "alex", "pw", 1, 64, 1)
        made.createHere(phone)
        val pending = Recovery.prepare(Recovery.openWithPhrase(phone, "alex", made.recoveryPhrase), "new pw", 1, 64, 1)
        val account = pending.save(phone)
        assertEquals("device", scheme(home.record()))
        assertNotEquals(made.secretKeyText, account.secretKeyText)
        assertEquals(pending.secretKeyText, phone.unlock("alex", "new pw").secretKeyText)
    }

    @Test fun removingTheAccountDeletesItsDeviceKeyOnly() {
        val home = home()
        val phone = AccountStore(home, store)
        for (name in listOf("alex", "bob")) NewAccount.prepare(phone, name, "pw", 1, 64, 1).createHere(phone)
        phone.deleteAccount("alex")
        assertEquals(setOf("bob"), keys.held.keys)
        assertFalse(phone.accountExists("alex"))
        phone.unlock("bob", "pw")
    }
}

/** The Android Keystore as the tests need it: keys by alias, and ways to fail. */
private class FakeKeystore : KeyWrapper {
    val keys = mutableMapOf<String, ByteArray>()
    /** What the next calls of unwrap throw, in order; null: that call works. */
    val failures = ArrayDeque<Exception?>()
    var made = 0
    var unwraps = 0
    var refuse: Exception? = null
    var garble = false

    override fun makeKey(alias: String) { refuse?.let { throw it }; made++; keys[alias] = ac.randomBytes(32) }

    override fun wrap(alias: String, plain: ByteArray, aad: ByteArray): ByteArray {
        val nonce = ac.randomBytes(12)
        return nonce + ac.gcmSeal(keys[alias]!!, nonce, if (garble) ac.randomBytes(32) else plain, aad)
    }

    override fun unwrap(alias: String, wrapped: ByteArray, aad: ByteArray): ByteArray {
        unwraps++
        failures.removeFirstOrNull()?.let { throw it }
        val key = keys[alias] ?: throw DeviceKeyLost("no key")
        return ac.gcmOpen(key, wrapped.copyOf(12), wrapped.copyOfRange(12, wrapped.size), aad) ?: throw DeviceKeyLost("tag")
    }

    override fun deleteKey(alias: String) { keys.remove(alias) }
}

/** The device key's file and the key store's key: made once, kept while they may still be good. */
class DeviceKeyFilesTest {
    private val dir = File(Files.createTempDirectory("phone").toFile(), "device-keys")
    private val keystore = FakeKeystore()
    private val keys = DeviceKeyFiles(dir, keystore, 0)
    private fun gone() = DeviceKeyLost("gone")
    private fun busy() = IOException("binder")

    /** The files and the key store's keys, to see that nothing touched them. */
    private fun state() = dir.listFiles().orEmpty().associate { it.name to it.readText() } to
        keystore.keys.mapValues { it.value.toHex() }

    @Test fun aKeyIsMadeOnceAndReused() {
        assertFailsWith<DeviceKeyLost> { keys.existing("alex") }
        assertTrue(keystore.keys.isEmpty())                              // reading never makes one
        val key = keys.obtain("alex")
        assertEquals(32, key.size)
        assertContentEquals(key, keys.obtain("alex"))
        assertContentEquals(key, DeviceKeyFiles(dir, keystore, 0).existing("alex"))      // the app started again
        assertEquals(1, keystore.made)
        assertFalse(keys.obtain("bob").contentEquals(key))
        assertFalse(dir.listFiles()!!.any { it.readText().contains(ac.b64(key)) }, "never written in the clear")
    }

    @Test fun oneFailureIsTriedAgain() {
        val key = keys.obtain("alex")
        for (first in listOf(busy(), gone())) {
            keystore.failures.addAll(listOf(first, null))
            assertContentEquals(key, keys.existing("alex"))
            keystore.failures.addAll(listOf(first, null))
            assertContentEquals(key, keys.obtain("alex"))
        }
        assertEquals(1, keystore.made)
    }

    @Test fun aPassingErrorDeletesAndReplacesNothing() {
        val key = keys.obtain("alex")
        val before = state()
        for (two in listOf(listOf(busy(), busy()), listOf(gone(), busy()), listOf(busy(), gone()))) {
            keystore.failures.addAll(two)
            assertFailsWith<DeviceKeyBusy> { keys.existing("alex") }
            keystore.failures.addAll(two)
            assertFailsWith<DeviceKeyBusy> { keys.obtain("alex") }
            assertTrue(keystore.failures.isEmpty())                      // exactly two tries
            assertEquals(before, state())
        }
        assertContentEquals(key, keys.obtain("alex"))
    }

    @Test fun aLostKeyIsReportedAndOnlyObtainMakesANewOne() {
        val key = keys.obtain("alex")
        keystore.keys.clear()
        val before = state()
        assertFailsWith<DeviceKeyLost> { keys.existing("alex") }
        assertEquals(before, state())
        val fresh = keys.obtain("alex")
        assertFalse(fresh.contentEquals(key))
        assertContentEquals(fresh, keys.existing("alex"))
    }

    @Test fun aDamagedOrSwappedFileIsALostKey() {
        keys.obtain("alex")
        val bob = keys.obtain("bob")
        val file = { name: String -> File(dir, name.toByteArray().toHex() + ".key") }
        val good = file("alex").readText()
        for (bad in listOf("", "x", "secretspace-device-key 2\n" + good.substringAfter('\n'),
            "secretspace-device-key 1\n???\n", file("bob").readText())) {
            file("alex").writeText(bad)
            assertFailsWith<DeviceKeyLost>(bad) { keys.existing("alex") }
        }
        file("alex").writeText(good)
        keys.existing("alex")
        assertContentEquals(bob, keys.existing("bob"))
    }

    /** Bound to its account: another account's file under the same key store key does not pass for this one's. */
    @Test fun theWrappedKeyIsBoundToItsAccount() {
        keys.obtain("alex"); keys.obtain("bob")
        val hex = { name: String -> name.toByteArray().toHex() }
        File(dir, hex("bob") + ".key").copyTo(File(dir, hex("alex") + ".key"), overwrite = true)
        keystore.keys["secretspace-device-" + hex("alex")] = keystore.keys["secretspace-device-" + hex("bob")]!!
        assertFailsWith<DeviceKeyLost> { keys.existing("alex") }
    }

    @Test fun aNewKeyThatDoesNotReadBackIsNotUsed() {
        keystore.garble = true
        assertFailsWith<DeviceKeyBusy> { keys.obtain("alex") }
        assertEquals(emptyMap<String, String>() to emptyMap(), state())
        keystore.garble = false
        keystore.refuse = IllegalStateException("no key store on this phone")
        assertFailsWith<DeviceKeyBusy> { keys.obtain("alex") }
        keystore.refuse = null
        keys.obtain("alex")
    }

    @Test fun deletingTakesTheFileAndTheKeyAndIsQuiet() {
        keys.obtain("alex")
        val bob = keys.obtain("bob")
        keys.delete("alex")
        keys.delete("alex")
        assertEquals(1, keystore.keys.size)
        assertEquals(1, dir.listFiles()!!.size)
        assertFailsWith<DeviceKeyLost> { keys.existing("alex") }
        assertContentEquals(bob, keys.existing("bob"))
    }

    /** Four threads, one new account: one key for all of them. */
    @Test fun oneKeyForAllWhoAskAtOnce() {
        val got = java.util.Collections.synchronizedList(mutableListOf<String>())
        (1..4).map { thread { got += keys.obtain("alex").toHex() } }.forEach { it.join() }
        assertEquals(1, got.toSet().size)
        assertEquals(4, got.size)
        assertEquals(1, keystore.made)
    }
}
