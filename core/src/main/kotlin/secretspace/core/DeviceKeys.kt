package secretspace.core

import java.io.File
import java.io.IOException
import secretspace.core.AccountCrypto as ac

/** The account's device key does not exist (any more): only the Emergency Kit helps. */
class DeviceKeyLost(message: String) : Exception(message)

/**
 * The device key could not be read or made just now, and nothing says it is
 * gone: the key store may answer the next time. Nothing was deleted.
 */
class DeviceKeyBusy(cause: Throwable?) :
    Exception("The phone's key store did not answer (${cause?.let { it.message ?: it.javaClass.simpleName } ?: "no reason given"}).", cause)

/**
 * Keys that never leave this device: 32 random bytes per account, the second
 * half of what opens its stored Secret Key ([DeviceSecretStore]). On the
 * phone they are kept wrapped by the Android Keystore; the tests use a fake.
 */
interface DeviceKeys {
    /** The account's key: [DeviceKeyLost] when there is none (any more), [DeviceKeyBusy] when it may come back. */
    fun existing(username: String): ByteArray

    /**
     * The account's key, made now if there is none; a new one is returned
     * only once it was stored and read back. Any exception: there is no key
     * to use now. A key that may still be there is never replaced.
     */
    fun obtain(username: String): ByteArray

    /** Forget the account's key; quiet when there is none. */
    fun delete(username: String)
}

/**
 * A key store whose keys cannot be read out, only used (the Android
 * Keystore), one key per alias. An exception other than [DeviceKeyLost]
 * means "not now".
 */
interface KeyWrapper {
    /** A new key under ``alias``, replacing one that is there. */
    fun makeKey(alias: String)
    fun wrap(alias: String, plain: ByteArray, aad: ByteArray): ByteArray
    /** [DeviceKeyLost] when the key is gone for good, or is not the one this was wrapped with. */
    fun unwrap(alias: String, wrapped: ByteArray, aad: ByteArray): ByteArray
    fun deleteKey(alias: String)
}

/**
 * The device keys as files in [dir] (on the phone under ``noBackupFilesDir``),
 * each wrapped by a key of its own in [wrapper]. The rules, apart from
 * Android so that they are tested on a PC:
 *
 * - "Lost" is said only when two tries in a row both say so; anything else
 *   that fails twice is [DeviceKeyBusy], and the file and the key store's key
 *   are left exactly as they are.
 * - A new key is made only when there is none or it is lost, and it is used
 *   only after it was written, read back and found the same.
 */
class DeviceKeyFiles(private val dir: File, private val wrapper: KeyWrapper,
                     private val pauseMillis: Long = 150) : DeviceKeys {
    private companion object {
        const val HEAD = "secretspace-device-key 1"
        const val KEY_LEN = 32
        /** One at a time in the whole app: the app's own window and the autofill one share the keys. */
        val lock = Any()
    }

    private fun hex(username: String) = username.trim().toByteArray(Charsets.UTF_8).toHex()
    private fun alias(username: String) = "secretspace-device-${hex(username)}"
    private fun file(username: String) = File(dir, hex(username) + ".key")
    private fun aad(username: String) =
        "SecretSpace device key 1\u0000".toByteArray(Charsets.US_ASCII) + username.trim().toByteArray(Charsets.UTF_8)

    private fun readOnce(username: String): ByteArray {
        val file = file(username)
        if (!file.exists()) throw DeviceKeyLost("There is no device key for “$username”.")
        val lines = file.readText(Charsets.US_ASCII).lines()              // an IOException: not now
        if (lines.size < 2 || lines[0] != HEAD) throw DeviceKeyLost("The device key's file is damaged.")
        val wrapped = try {
            ac.unb64(lines[1], "device key")
        } catch (e: CryptoError) {
            throw DeviceKeyLost("The device key's file is damaged.")
        }
        val raw = wrapper.unwrap(alias(username), wrapped, aad(username))
        if (raw.size != KEY_LEN) throw DeviceKeyLost("The device key is damaged.")
        return raw
    }

    private fun read(username: String): ByteArray {
        val first = try {
            return readOnce(username)
        } catch (e: Exception) {
            e
        }
        if (pauseMillis > 0) Thread.sleep(pauseMillis)
        val second = try {
            return readOnce(username)
        } catch (e: Exception) {
            e
        }
        if (first is DeviceKeyLost && second is DeviceKeyLost) throw second
        throw DeviceKeyBusy(if (second is DeviceKeyLost) first else second)
    }

    override fun existing(username: String): ByteArray = synchronized(lock) { read(username) }

    override fun obtain(username: String): ByteArray = synchronized(lock) {
        // No file: nothing to lose and no need to try twice. DeviceKeyBusy goes through: that key may still be there.
        if (file(username).exists()) try {
            return read(username)
        } catch (e: DeviceKeyLost) {
            // gone for good: a new one below
        }
        make(username)
    }

    private fun make(username: String): ByteArray {
        val raw = ac.randomBytes(KEY_LEN)
        try {
            wrapper.makeKey(alias(username))
            val wrapped = wrapper.wrap(alias(username), raw, aad(username))
            Disk.writeText(file(username), "$HEAD\n${ac.b64(wrapped)}\n")
            if (!readOnce(username).contentEquals(raw)) throw IOException("The device key did not read back the same.")
            return raw
        } catch (e: Exception) {
            delete(username)                    // half made, never used: nothing depends on it
            throw DeviceKeyBusy(e)
        }
    }

    override fun delete(username: String): Unit = synchronized(lock) {
        runCatching { file(username).delete() }
        runCatching { wrapper.deleteKey(alias(username)) }
    }
}
