package io.github.usermanegermane.secretspace

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64

/**
 * A master password sealed to an account's Keystore key: (the AES key wrapped
 * with the key's public half, the IV, the AES-GCM ciphertext). Only the
 * Keystore's private half -- which works only after a fingerprint, face or
 * the phone's PIN -- unwraps the AES key, so this is safe to keep on disk.
 */
class Sealed(val wrapped: ByteArray, val iv: ByteArray, val body: ByteArray)

/** Where the sealed copies are kept on this phone, by username. */
interface SealedStore {
    fun load(username: String): Sealed?
    /** Replaces the older copy; an [IOException] when it cannot be written. */
    fun save(username: String, sealed: Sealed)
    fun delete(username: String)
}

/** Whether unlocking with fingerprint is on, by username (a SharedPreferences file on the phone). */
interface Switches {
    fun isOn(username: String): Boolean
    fun set(username: String, on: Boolean)
}

/**
 * The sealed copies as files in [dir]: one per account, named by the
 * username's UTF-8 bytes in hex, holding a version line and the three parts
 * in base64. On the phone [dir] is under ``noBackupFilesDir``, which Android
 * never backs up nor copies to another device (and the manifest turns all
 * backup off besides).
 */
class SealedFiles(private val dir: File) : SealedStore {
    private companion object {
        const val HEAD = "secretspace-sealed-password 1"
    }

    private fun file(username: String) =
        File(dir, username.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) } + ".sealed")

    override fun load(username: String): Sealed? = try {
        val lines = file(username).takeIf { it.isFile }?.readLines(Charsets.US_ASCII)
        if (lines == null || lines.size < 4 || lines[0] != HEAD) null
        else {
            val d = Base64.getDecoder()
            Sealed(d.decode(lines[1]), d.decode(lines[2]), d.decode(lines[3]))
        }
    } catch (e: Exception) {
        null                                    // unreadable: as if there were none
    }

    override fun save(username: String, sealed: Sealed) {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot make $dir")
        val e = Base64.getEncoder()
        val text = listOf(HEAD, e.encodeToString(sealed.wrapped), e.encodeToString(sealed.iv),
            e.encodeToString(sealed.body)).joinToString("\n", postfix = "\n")
        val target = file(username)
        val temp = File(dir, target.name + ".new")
        try {
            temp.writeText(text, Charsets.US_ASCII)
            // Whole or not at all: the new copy replaces the old one in one step.
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            temp.delete()
            throw e
        }
    }

    override fun delete(username: String) {
        file(username).delete()
        File(dir, file(username).name + ".new").delete()
    }
}

/**
 * The rules of unlocking with fingerprint, without Android (so they are
 * tested on the PC; [Biometric] gives them the Keystore, the switches and the
 * files): the sealed copy is held in memory and kept on this phone, so it
 * opens the account right after the app starts too.
 *
 * - [canOpen]: on, and a sealed copy in memory or on this phone (read once).
 * - [remember] (after an unlock with the master password, or a change of it)
 *   and [confirmOn] (turning it on) seal and keep it, replacing the older copy.
 * - Locking calls nothing here: the copy stays.
 * - [turnOff] (switched off, the account removed, the key invalidated or
 *   gone): the switch, the copy and the key all go.
 * - [forget] (the copy held an old master password, changed on another
 *   device): the copy goes, the switch stays on; the next unlock with the
 *   master password seals the new one.
 */
class BiometricRules(
    private val store: SealedStore,
    private val switches: Switches,
    private val seal: (username: String, password: String) -> Sealed,
    private val deleteKey: (username: String) -> Unit,
) {
    private val held = mutableMapOf<String, Sealed>()

    fun isOn(username: String) = switches.isOn(username)

    /** The sealed password: the one in memory, else the copy kept on this phone (then held). */
    fun sealed(username: String): Sealed? =
        held[username] ?: store.load(username)?.also { held[username] = it }

    /** Ready to open ``username`` without the password: on, and a sealed copy in memory or on this phone. */
    fun canOpen(username: String) = isOn(username) && sealed(username) != null

    /** After an unlock with the master password (or a change of it): seal it again, if this account has it on. */
    fun remember(username: String, password: String) {
        if (!isOn(username)) return
        val sealed = try {
            seal(username, password)
        } catch (e: Exception) {
            return turnOff(username)            // the key is gone (a new fingerprint, a reset lock screen)
        }
        held[username] = sealed
        try {
            store.save(username, sealed)
        } catch (e: Exception) {
            store.delete(username)              // no older copy stays behind; memory still has the new one
        }
    }

    /** Turned on, the key just proven: keep the copy (an exception when it cannot be written), then switch on. */
    fun confirmOn(username: String, sealed: Sealed) {
        store.save(username, sealed)
        switches.set(username, true)
        held[username] = sealed
    }

    /** The copy held an old master password: dropped, here and on this phone; it stays on. */
    fun forget(username: String) {
        held.remove(username)
        store.delete(username)
    }

    /** Off: the switch, the sealed copy (memory and this phone) and the key all go. */
    fun turnOff(username: String) {
        held.remove(username)
        store.delete(username)
        switches.set(username, false)
        try {
            deleteKey(username)
        } catch (e: Exception) {
            // nothing there
        }
    }
}
