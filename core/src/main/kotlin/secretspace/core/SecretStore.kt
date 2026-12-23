package secretspace.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import secretspace.core.Disk.int
import secretspace.core.Disk.text
import secretspace.core.Disk.with
import secretspace.core.AccountCrypto as ac

/**
 * This device cannot read the stored Secret Key: ask for the Emergency Kit.
 * ``mayPass``: the phone's key store did not answer, so trying again may do too.
 */
class SecretKeyUnavailable(message: String, val mayPass: Boolean = false) : Exception(message)

/**
 * How this device keeps an account's Secret Key, so that unlocking needs
 * only the master password (the PC's secret_store). A record is a small
 * JSON object in account.json; ``scheme`` says which kind it is.
 */
interface SecretStore {
    fun protect(secret: ByteArray, username: String, password: String): JsonObject

    /** The Secret Key, [SecretKeyUnavailable], or CryptoError for a wrong password. */
    fun unprotect(record: JsonElement?, username: String, password: String): ByteArray

    /**
     * A better record for the ``secret`` that ``record`` just gave, checked to
     * give the same one back; null when ``record`` is as good as it gets here now.
     */
    fun upgrade(record: JsonElement?, secret: ByteArray, username: String, password: String): JsonObject? = null

    /** The account leaves this device: whatever is kept for it outside account.json goes too. */
    fun forget(username: String) {}
}

/**
 * The PC's "password" scheme, byte for byte: Argon2id of the master
 * password with its own salt, then AES-GCM bound to the account. A record
 * written here opens on the PC and the other way round. The phone app uses
 * it for old records, and where [DeviceSecretStore] has no device key.
 */
class PasswordSecretStore(
    private val passes: Int = ac.ARGON2_PASSES,
    private val memoryKib: Int = ac.ARGON2_MEMORY_KIB,
    private val lanes: Int = ac.ARGON2_LANES,
) : SecretStore {
    companion object {
        const val SCHEME = "password"
        const val RECORD_VERSION = 2

        fun context(username: String): ByteArray =
            "SecretSpace 4 Secret Key\u0000".toByteArray(Charsets.US_ASCII) + username.toByteArray(Charsets.UTF_8)
    }

    private fun key(password: String, salt: ByteArray, passes: Int, memoryKib: Int, lanes: Int): ByteArray {
        ac.checkCost(passes, memoryKib, lanes)
        return ac.argon2id(ac.nfkc(password), salt, passes, memoryKib, lanes)
    }

    override fun protect(secret: ByteArray, username: String, password: String): JsonObject =
        seal(SCHEME, secret, username, password) { it }

    /** A record under ``finish`` of the stretched password (the password scheme: as it is). */
    internal fun seal(scheme: String, secret: ByteArray, username: String, password: String,
                      finish: (ByteArray) -> ByteArray): JsonObject {
        val salt = ac.randomBytes(ac.SALT_LEN)
        val nonce = ac.randomBytes(ac.NONCE_LEN)
        val sealed = ac.gcmSeal(finish(key(password, salt, passes, memoryKib, lanes)), nonce, secret, context(username))
        return JsonObject(mapOf(
            "scheme" to JsonPrimitive(scheme), "v" to JsonPrimitive(RECORD_VERSION),
            "salt" to JsonPrimitive(ac.b64(salt)), "nonce" to JsonPrimitive(ac.b64(nonce)),
            "passes" to JsonPrimitive(passes), "memory_kib" to JsonPrimitive(memoryKib),
            "lanes" to JsonPrimitive(lanes), "sealed" to JsonPrimitive(ac.b64(sealed)),
        ))
    }

    override fun unprotect(record: JsonElement?, username: String, password: String): ByteArray {
        if (record !is JsonObject) throw SecretKeyUnavailable("This device does not hold the Secret Key yet.")
        when (record.text("scheme")) {
            SCHEME -> {}
            "dpapi" -> throw SecretKeyUnavailable("The Secret Key was stored by Windows.")
            else -> throw SecretKeyUnavailable("The stored Secret Key is in a form this SecretSpace does not know.")
        }
        return open(record, username, password) { it }
    }

    /** The Secret Key from a record [seal] made with the same ``finish``. */
    internal fun open(record: JsonObject, username: String, password: String, finish: (ByteArray) -> ByteArray): ByteArray {
        // A record without "v" was written by SecretSpace 3, which never ran here.
        if (record.int("v") != RECORD_VERSION) throw SecretKeyUnavailable("The stored Secret Key is damaged.")
        val parts = try {
            listOf("salt", "nonce", "sealed").map { ac.unb64(record.text(it), "Secret Key") }
        } catch (e: CryptoError) {
            throw SecretKeyUnavailable("The stored Secret Key is damaged.")
        }
        val cost = listOf("passes", "memory_kib", "lanes").map {
            record.int(it) ?: throw SecretKeyUnavailable("The stored Secret Key is damaged.")
        }
        val raw = ac.gcmOpen(finish(key(password, parts[0], cost[0], cost[1], cost[2])), parts[1], parts[2],
            context(username)) ?: throw CryptoError("Wrong master password or Secret Key.")
        if (raw.size != ac.SECRET_KEY_LEN) throw SecretKeyUnavailable("The stored Secret Key is damaged.")
        return raw
    }
}

/**
 * The phone's own scheme, "device" (5.1.7): the fields of "password", but
 * the AES key is HKDF-SHA256(Argon2id(master password) || device key), so
 * the record opens only with BOTH the password and a key that never leaves
 * this phone ([DeviceKeys]). Someone who copies the app's files cannot try
 * passwords on them any more. ``device_key_id`` names the device key (a
 * short hash of its 256 random bytes, which tells nothing about it), so
 * another device key is told apart from a wrong password.
 *
 * Without a device key (a phone whose key store does not work) it keeps the
 * Secret Key under the password alone, as before; such a record, or one from
 * before 5.1.7, still opens and is renewed by [upgrade]. Any other app sees a
 * scheme it does not know in a "device" record and asks for the Emergency Kit.
 */
class DeviceSecretStore(
    private val keys: DeviceKeys,
    private val byPassword: PasswordSecretStore = PasswordSecretStore(),
) : SecretStore {
    companion object {
        const val SCHEME = "device"
        const val KEY_ID = "device_key_id"
        private const val KEY_ID_LEN = 8
        private val INFO = "SecretSpace device-locked Secret Key 1".toByteArray(Charsets.US_ASCII)
        private val ID_LABEL = "SecretSpace device key id 1\u0000".toByteArray(Charsets.US_ASCII)

        internal fun keyId(deviceKey: ByteArray): String = ac.sha256(ID_LABEL, deviceKey).copyOf(KEY_ID_LEN).toHex()
        private fun both(deviceKey: ByteArray): (ByteArray) -> ByteArray =
            { stretched -> ac.hkdf(stretched + deviceKey, ByteArray(0), INFO) }
    }

    /** The account's device key, made if need be; null when this phone cannot give one now. */
    private fun deviceKey(username: String): ByteArray? = try {
        keys.obtain(username)
    } catch (e: Exception) {
        null
    }

    private fun seal(secret: ByteArray, username: String, password: String, deviceKey: ByteArray): JsonObject =
        byPassword.seal(SCHEME, secret, username, password, both(deviceKey))
            .with(KEY_ID to JsonPrimitive(keyId(deviceKey)))

    override fun protect(secret: ByteArray, username: String, password: String): JsonObject {
        val deviceKey = deviceKey(username) ?: return byPassword.protect(secret, username, password)
        return seal(secret, username, password, deviceKey)
    }

    override fun unprotect(record: JsonElement?, username: String, password: String): ByteArray {
        if (record !is JsonObject || record.text("scheme") != SCHEME) return byPassword.unprotect(record, username, password)
        val id = record.text(KEY_ID) ?: throw SecretKeyUnavailable("The stored Secret Key is damaged.")
        val deviceKey = try {
            keys.existing(username)
        } catch (e: DeviceKeyLost) {
            throw SecretKeyUnavailable("This phone's key for the stored Secret Key is gone.")
        } catch (e: Exception) {
            throw SecretKeyUnavailable("The phone's key store did not answer.", mayPass = true)
        }
        if (keyId(deviceKey) != id) throw SecretKeyUnavailable("The Secret Key was stored with another device key.")
        return byPassword.open(record, username, password, both(deviceKey))
    }

    override fun upgrade(record: JsonElement?, secret: ByteArray, username: String, password: String): JsonObject? {
        if ((record as? JsonObject)?.text("scheme") != PasswordSecretStore.SCHEME) return null
        val deviceKey = deviceKey(username) ?: return null
        val better = seal(secret, username, password, deviceKey)
        return better.takeIf { unprotect(it, username, password).contentEquals(secret) }
    }

    override fun forget(username: String) = keys.delete(username)
}
