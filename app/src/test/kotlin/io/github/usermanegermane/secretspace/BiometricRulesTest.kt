package io.github.usermanegermane.secretspace

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * Unlocking with fingerprint right after the app starts (5.1.3, the iPhone's
 * SettingsTests): the sealed master password is kept on this phone, not only
 * in memory. The Keystore is replaced by a fake "seal" (the password in a
 * Sealed, never written in the clear by the real one); the files are real.
 */
class BiometricRulesTest {
    @get:Rule val tmp = TemporaryFolder()

    /** What a phone keeps between starts: the switches, the files, and which keys exist. */
    private class Phone(val dir: File) {
        val on = mutableMapOf<String, Boolean>()
        val keys = mutableSetOf<String>()
        var keyGone = false
        var seals = 0

        fun start() = BiometricRules(SealedFiles(dir), object : Switches {
            override fun isOn(username: String) = on[username] == true
            override fun set(username: String, on: Boolean) {
                if (on) this@Phone.on[username] = true else this@Phone.on.remove(username)
            }
        }, { _, password ->
            if (keyGone) throw IllegalStateException("no key")
            seals++
            Sealed(byteArrayOf(seals.toByte()), ByteArray(12) { 7 }, password.toByteArray(Charsets.UTF_8))
        }, { username -> keys.remove(username) })

        /** Turned on in Settings: the key made, proven, the copy kept. */
        fun turnOn(rules: BiometricRules, username: String, password: String) {
            keys += username
            rules.confirmOn(username, Sealed(byteArrayOf(0), ByteArray(12), password.toByteArray(Charsets.UTF_8)))
        }
    }

    private fun phone() = Phone(tmp.newFolder("unlock"))
    private fun opened(rules: BiometricRules, username: String) = rules.sealed(username)?.body?.toString(Charsets.UTF_8)

    @Test fun afterARestartItStillOpens() {
        val phone = phone()
        val first = phone.start()
        assertFalse(first.canOpen("alice"))
        phone.turnOn(first, "alice", "pw-1")
        assertTrue(first.canOpen("alice"))
        val fresh = phone.start()                       // the process was killed; a cold start
        assertTrue(fresh.canOpen("alice"))
        assertEquals("pw-1", opened(fresh, "alice"))
        assertFalse(fresh.canOpen("bob"))
    }

    @Test fun anUnlockWithThePasswordKeepsItForTheNextStart() {
        val phone = phone()
        val rules = phone.start()
        phone.turnOn(rules, "alice", "pw-1")
        rules.remember("alice", "pw-1")
        rules.remember("bob", "other")                  // off for bob: nothing sealed, nothing kept
        val fresh = phone.start()
        assertEquals("pw-1", opened(fresh, "alice"))
        assertFalse(fresh.canOpen("bob"))
        assertNull(fresh.sealed("bob"))
    }

    @Test fun lockingKeepsIt() {
        val phone = phone()
        val rules = phone.start()
        phone.turnOn(rules, "alice", "pw-1")
        // AppState.lock() calls nothing on Biometric: the copy stays, in memory and on the phone.
        val lock = File("src/main/kotlin/io/github/usermanegermane/secretspace/AppState.kt").readText(Charsets.UTF_8)
            .substringAfter("fun lock() {").substringBefore("\n    }")
        assertFalse(lock.contains("Biometric"))
        assertTrue(rules.canOpen("alice"))
        assertTrue(phone.start().canOpen("alice"))
    }

    @Test fun turningItOffDeletesEverything() {
        val phone = phone()
        val rules = phone.start()
        phone.turnOn(rules, "alice", "pw-1")
        phone.turnOn(rules, "bob", "pw-b")
        rules.turnOff("alice")
        assertFalse(rules.isOn("alice"))
        assertFalse(rules.canOpen("alice"))
        assertNull(rules.sealed("alice"))
        assertFalse("alice" in phone.keys)
        val fresh = phone.start()
        assertNull(fresh.sealed("alice"))
        assertTrue(fresh.canOpen("bob"))                // the other account is untouched
        assertEquals(listOf(SealedFilesTest.nameOf("bob")), phone.dir.list()!!.toList())
    }

    @Test fun anInvalidatedKeyDeletesItOnTheNextSeal() {
        val phone = phone()
        val rules = phone.start()
        phone.turnOn(rules, "alice", "pw-1")
        phone.keyGone = true                            // a new fingerprint: Android invalidated the key
        rules.remember("alice", "pw-1")
        assertFalse(rules.isOn("alice"))
        assertNull(phone.start().sealed("alice"))
        assertTrue(phone.dir.list()!!.isEmpty())
    }

    @Test fun aStaleCopyIsDroppedButStaysOnAndTheNextUnlockSealsAnew() {
        val phone = phone()
        val rules = phone.start()
        phone.turnOn(rules, "alice", "old")
        // The master password was changed on another device: the old one no longer opens the account.
        rules.forget("alice")
        assertTrue(rules.isOn("alice"))
        assertFalse(rules.canOpen("alice"))
        assertFalse(phone.start().canOpen("alice"))     // not on the phone either
        assertTrue("alice" in phone.keys)               // the key stays
        rules.remember("alice", "new")                  // unlocked with the new password
        assertTrue(rules.canOpen("alice"))
        assertEquals("new", opened(phone.start(), "alice"))
    }

    @Test fun aPasswordChangeReplacesTheCopy() {
        val phone = phone()
        val rules = phone.start()
        phone.turnOn(rules, "alice", "pw-1")
        rules.remember("alice", "pw-2")                 // AppState.changePassword
        assertEquals("pw-2", opened(rules, "alice"))
        assertEquals("pw-2", opened(phone.start(), "alice"))
        assertEquals(1, phone.dir.list()!!.size)
    }

    @Test fun whenTheCopyCannotBeWrittenNoOlderOneStays() {
        val phone = phone()
        val rules = phone.start()
        phone.turnOn(rules, "alice", "pw-1")
        val failing = object : SealedStore {
            val files = SealedFiles(phone.dir)
            override fun load(username: String) = files.load(username)
            override fun save(username: String, sealed: Sealed) = throw IOException("disk full")
            override fun delete(username: String) = files.delete(username)
        }
        val switches = object : Switches {
            override fun isOn(username: String) = true
            override fun set(username: String, on: Boolean) {}
        }
        val broken = BiometricRules(failing, switches, { _, p -> Sealed(byteArrayOf(1), ByteArray(12), p.toByteArray()) }, {})
        broken.remember("alice", "pw-2")
        assertEquals("pw-2", opened(broken, "alice"))   // memory has the new one
        assertNull(SealedFiles(phone.dir).load("alice")) // and pw-1 is not left on the phone
        try {
            broken.confirmOn("bob", Sealed(byteArrayOf(1), ByteArray(12), byteArrayOf(2)))
            throw AssertionError("turned on without a kept copy")
        } catch (e: IOException) {
            // Biometric.turnOn then turns it off and says so
        }
    }

    @Test fun theKeptCopyIsUnderNoBackupFilesDir() {
        val source = File("src/main/kotlin/io/github/usermanegermane/secretspace/Biometric.kt").readText(Charsets.UTF_8)
        assertTrue(source.contains("SealedFiles(File(app.noBackupFilesDir, SEALED_DIR))"))
        val manifest = File("src/main/AndroidManifest.xml").readText(Charsets.UTF_8)
        assertTrue(manifest.contains("android:allowBackup=\"false\""))
        assertTrue(manifest.contains("android:dataExtractionRules=\"@xml/no_backup\""))
    }

    @Test fun theStartScreenAsksOnlyWhenItsButtonIsPressed() {
        val start = File("src/main/kotlin/io/github/usermanegermane/secretspace/ui/Start.kt").readText(Charsets.UTF_8)
        assertEquals(listOf("fun withFingerprint() {", "{ withFingerprint() }"),
            Regex("""(fun |\{ )withFingerprint\(\) [{}]""").findAll(start).map { it.value }.toList())
        assertEquals(1, start.split("Biometric.unlock(").size - 1)
        assertFalse(start.contains("LaunchedEffect"))
        val fill = File("src/main/kotlin/io/github/usermanegermane/secretspace/autofill/FillActivity.kt").readText(Charsets.UTF_8)
        assertTrue(fill.contains("inFront && !asked && Biometric.canOpen("))
    }

    @Test fun onlyAWrongPasswordCountsAsStale() {
        val state = File("src/main/kotlin/io/github/usermanegermane/secretspace/AppState.kt").readText(Charsets.UTF_8)
        val body = state.substringAfter("fun unlockWithFingerprint(").substringBefore("opened(")
        assertTrue(body.contains("catch (e: CryptoError)"))
        assertFalse(body.contains("catch (e: Exception)"))
        assertTrue(body.contains("Biometric.forget(context, username)"))
    }
}

class SealedFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    companion object {
        fun nameOf(username: String) = username.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) } + ".sealed"
    }

    @Test fun roundTripAndDelete() {
        val dir = File(tmp.root, "unlock")                  // made on the first save
        val files = SealedFiles(dir)
        assertNull(files.load("ä/../x"))
        files.save("ä/../x", Sealed(byteArrayOf(1, 2, 3), byteArrayOf(4, 5), byteArrayOf(6)))
        assertEquals(listOf(nameOf("ä/../x")), dir.list()!!.toList())   // one file, in the folder, nothing left over
        val back = assertNotNullSealed(SealedFiles(dir).load("ä/../x"))
        assertArrayEquals(byteArrayOf(1, 2, 3), back.wrapped)
        assertArrayEquals(byteArrayOf(4, 5), back.iv)
        assertArrayEquals(byteArrayOf(6), back.body)
        files.save("ä/../x", Sealed(byteArrayOf(9), byteArrayOf(9), byteArrayOf(9)))
        assertArrayEquals(byteArrayOf(9), files.load("ä/../x")!!.wrapped)
        files.delete("ä/../x")
        assertNull(files.load("ä/../x"))
        assertTrue(dir.list()!!.isEmpty())
        files.delete("nobody")                              // nothing there: no error
    }

    @Test fun aDamagedFileIsAsIfNone() {
        val dir = tmp.newFolder("unlock")
        File(dir, nameOf("alice")).writeText("something else\n")
        assertNull(SealedFiles(dir).load("alice"))
        File(dir, nameOf("alice")).writeText("secretspace-sealed-password 1\n!!\n!!\n!!\n")
        assertNull(SealedFiles(dir).load("alice"))
    }

    private fun assertNotNullSealed(s: Sealed?): Sealed {
        assertNotNull(s)
        return s!!
    }
}
