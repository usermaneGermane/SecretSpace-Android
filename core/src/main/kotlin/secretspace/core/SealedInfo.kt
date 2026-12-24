package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import secretspace.core.Disk.int
import secretspace.core.Disk.obj
import secretspace.core.Disk.text
import secretspace.core.AccountCrypto as ac

/**
 * What this phone keeps about the account's vaults and contacts cannot be
 * read: the sealed part of account.json is damaged, missing or was changed
 * by someone. Never taken for "no vaults, nobody known yet".
 */
class NamesDamaged(val username: String) : Exception(
    "The list of vaults and known contacts of “$username” on this phone is damaged or was changed. " +
        "Your Personal vault still opens. Nothing was synced or changed.",
)

/**
 * account.json from 5.1.8 on (format 3): what names vaults or contacts, or
 * shows who shares what, is one AES-256-GCM blob that opens only once the
 * account is unlocked. In the clear stays only what is needed before that
 * ([CLEAR]); anything else, also a field a later version adds, is sealed.
 *
 *     "sealed": {"v": 1, "nonce": <12 bytes, base64>, "ciphertext": <base64>}
 *
 * key:   HKDF-SHA256(personal vault key, no salt, "SecretSpace4 account file key|v1")
 * AAD:   "SecretSpace4 account file" 0x00 "v1" 0x00 username (NFKC)
 * plain: the sealed fields as a JSON object, UTF-8
 *
 * The PC apps (5.3.7, account_crypto.seal_account_info) and the iPhone app
 * write the same. SecretSpace 5.1.7 and older refuse format 3 ("made by a
 * newer SecretSpace; update this one") and change nothing.
 */
object SealedInfo {
    const val FORMAT = 3
    const val FIELD = "sealed"

    /** A sealed part that did not open and that the user chose to go on without: kept, unread (the PC keeps it too). */
    const val DAMAGED = "sealed_damaged"
    const val VERSION = 1

    /**
     * format: which kind of file this is. username: whose. secret_key: opens
     * the account. personal_vault: which vault file the account key is for,
     * and whether a sign-in is for this same account. server: a recovery
     * with the 12 words asks it before anything is open.
     */
    val CLEAR = setOf("format", "username", "secret_key", "personal_vault", "server", DAMAGED)

    private const val KEY_LABEL = "SecretSpace4 account file key|v1"
    private const val LABEL = "SecretSpace4 account file\u0000v1\u0000"

    private fun aad(username: String) = LABEL.toByteArray(Charsets.US_ASCII) + ac.nfkc(username)

    /** The key of the blob, from an opened keyset. */
    fun key(keyset: Map<String, String>): ByteArray =
        ac.hkdf(ac.unb64(keyset["personal_vault_key"], "vault key"), ByteArray(0), KEY_LABEL.toByteArray(Charsets.US_ASCII))

    /** Is ``stored`` (an account.json) sealed, or meant to be? */
    fun isSealed(stored: JsonObject): Boolean = stored.int("format") == FORMAT || FIELD in stored

    /** The blob's version is one only a later SecretSpace knows. */
    fun isNewer(stored: JsonObject): Boolean = (stored.obj(FIELD)?.int("v") ?: VERSION) > VERSION

    /** ``info``, all in the clear, as it goes into account.json: opened again to check it first. */
    fun seal(info: JsonObject, key: ByteArray, username: String, nonce: ByteArray = ac.randomBytes(ac.NONCE_LEN)): JsonObject {
        val (clear, hidden) = info.filterKeys { it != FIELD }.toList().partition { it.first in CLEAR }
        val whole = JsonObject((clear + hidden).toMap() + ("format" to JsonPrimitive(FORMAT)))
        val plain = Disk.sorted(JsonObject(hidden.toMap())).toString().toByteArray(Charsets.UTF_8)
        val stored = JsonObject(whole.filterKeys { it in CLEAR } + (FIELD to JsonObject(mapOf(
            "v" to JsonPrimitive(VERSION), "nonce" to JsonPrimitive(ac.b64(nonce)),
            "ciphertext" to JsonPrimitive(ac.b64(ac.gcmSeal(key, nonce, plain, aad(username)))),
        ))))
        val again = Json.parseToJsonElement(Disk.prettyJson(stored)) as JsonObject
        check(open(again, key, username) == whole) { "The account file could not be sealed." }
        return stored
    }

    /**
     * Everything in ``stored`` in the clear. A file from before 5.1.8 comes
     * back as it is; a sealed one whose blob does not open is [NamesDamaged].
     * Fields beside the blob that belong in it are not believed.
     */
    fun open(stored: JsonObject, key: ByteArray, username: String): JsonObject {
        if (!isSealed(stored)) return stored
        val plain = try {
            val blob = stored.obj(FIELD)!!
            require(blob.int("v") == VERSION)
            val nonce = ac.unb64(blob.text("nonce"), "nonce")
            require(nonce.size == ac.NONCE_LEN)
            ac.gcmOpen(key, nonce, ac.unb64(blob.text("ciphertext"), "blob"), aad(username))!!
        } catch (e: Exception) {
            throw NamesDamaged(username)
        }
        val hidden = Json.parseToJsonElement(plain.toString(Charsets.UTF_8)) as JsonObject
        return JsonObject(hidden.filterKeys { it !in CLEAR } + clear(stored))
    }

    /** Only what stands in the clear in ``stored``. */
    fun clear(stored: JsonObject) = JsonObject(stored.filterKeys { it in CLEAR } + ("format" to JsonPrimitive(FORMAT)))

    /** What is left of ``stored`` when its sealed part does not open: that part goes along unread, as [DAMAGED]. */
    fun withoutSealed(stored: JsonObject): JsonObject {
        val bad = stored[FIELD]
        return if (bad == null || bad is JsonNull) clear(stored) else JsonObject(clear(stored) + (DAMAGED to bad))
    }
}
