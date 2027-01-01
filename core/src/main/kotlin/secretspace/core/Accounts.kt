package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import secretspace.core.Disk.flag
import secretspace.core.Disk.int
import secretspace.core.Disk.long
import secretspace.core.Disk.obj
import secretspace.core.Disk.text
import secretspace.core.Disk.with
import secretspace.core.Disk.without
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import secretspace.core.AccountCrypto as ac

/**
 * This device does not hold the account's Secret Key: ask for the Emergency
 * Kit. ``mayPass``: its key store did not answer just now, so the same try
 * again may do as well.
 */
class SecretKeyNeeded(val username: String, val mayPass: Boolean = false) : Exception(
    if (mayPass) "The phone's key store did not answer. Try again, or enter the Secret Key from the Emergency Kit " +
        "of “$username”."
    else "Enter the Secret Key from the Emergency Kit of “$username”.",
)

/** A key this vault had before its present one: whoever was removed since still has it, so it is never taken again. */
class OldKey : IllegalArgumentException("it is an old key of that vault")

/** An account still in the format of SecretSpace 3. The phone never converts one. */
class NeedsConversion(val username: String) : Exception(
    "The account “$username” is still in the format of SecretSpace 3. Open it once with " +
        "SecretSpace on a PC, which converts it, then sign in here again. Nothing was changed.",
)

/**
 * The accounts on this device, in the PC's folder layout (accounts.py):
 *
 *     <home>/accounts/<username>/account.json, keyset.ssk, recovery.ssk,
 *                               vaults/<id>.ssv (+ .bak, + .base)
 *
 * One made on a PC opens here, Secret Key storage permitting. One written
 * here is format 3 since 5.1.8: the names of vaults and contacts in its
 * account.json are sealed ([SealedInfo]), as the PC does from 5.3.7 on.
 */
class AccountStore(val home: File, val secrets: SecretStore = PasswordSecretStore()) {
    companion object {
        const val ACCOUNTS_DIR = "accounts"
        const val ACCOUNT_FILE = "account.json"
        const val KEYSET_FILE = "keyset.ssk"
        const val RECOVERY_FILE = "recovery.ssk"
        /** The recovery copy from before a server handed out another one that the account did not sign ([receiveRecovery]). */
        const val EARLIER_RECOVERY_FILE = "recovery-earlier.ssk"
        /** How many recovery copies that were replaced are remembered (their hashes). */
        const val RECOVERY_REPLACED_KEPT = 20
        const val VAULTS_DIR = "vaults"
        const val VAULT_SUFFIX = ".ssv"
        /** In the clear, as the PC and SecretSpace up to 5.1.7 write it: read, and sealed at the next unlock. */
        const val ACCOUNT_FORMAT = 2
        const val OLD_ACCOUNT_FORMAT = 1
        const val MODE_PERSONAL = "personal"
        const val PERSONAL_NAME = "Personal"
        const val ROLE_OWNER = "owner"
        const val ROLE_EDITOR = "editor"
        const val ROLE_READER = "reader"
        val ROLES = listOf(ROLE_OWNER, ROLE_EDITOR, ROLE_READER)
        /**
         * One change of an account.json at a time: the app's window, the autofill
         * one and work still running for an account locked meanwhile share a process.
         */
        private val infoLock = Any()
        /** One per account folder, for every [Account] opened from it in this process ([Account.onDisk]). */
        private val folderLocks = ConcurrentHashMap<String, Any>()
        /** How many characters of a vault id the server's admin page shows (accounts.SHORT_ID_LENGTH). */
        const val SHORT_ID_LENGTH = 8

        /**
         * The first characters of a vault id, as the server's admin page shows
         * them: `4c7f7ed9`. "" for no id (accounts.short_vault_id).
         */
        fun shortVaultId(vaultId: String?): String = (vaultId ?: "").trim().take(SHORT_ID_LENGTH)

        private val VAULT_ID = Regex("[0-9a-f]{32}")

        /** Is this written exactly as a vault's id? It names the vault's files: "AB..." could mean another vault's. */
        fun validVaultId(vaultId: String?): Boolean = vaultId != null && VAULT_ID.matches(vaultId)

        /** A vault name as it is stored, or IllegalArgumentException saying what is wrong. */
        fun cleanVaultName(name: String?): String {
            val clean = (name ?: "").split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
            if (clean.isEmpty()) throw IllegalArgumentException("Give the vault a name.")
            if (clean.codePointCount(0, clean.length) > ac.VAULT_NAME_CHARS ||
                clean.toByteArray(Charsets.UTF_8).size > ac.VAULT_NAME_BYTES
            ) throw IllegalArgumentException("A vault name can be up to ${ac.VAULT_NAME_CHARS} characters.")
            if (clean.any { it.code < 32 || it.code == 127 }) {
                throw IllegalArgumentException("A vault name cannot contain control characters.")
            }
            return clean
        }
    }

    val accountsDir: File get() = File(home, ACCOUNTS_DIR)
    fun accountDir(username: String) = File(accountsDir, Disk.validateUsername(username))
    internal fun path(username: String, name: String) = File(accountDir(username), name)
    internal fun folderLock(username: String): Any =
        folderLocks.getOrPut(accountDir(username).absoluteFile.normalize().path.lowercase()) { Any() }

    /** The server an account syncs with, read while it is locked: {"url", "ca_file"}, or null for one on this device only. */
    fun serverOf(username: String): JsonObject? = try {
        readAnyInfo(username).takeIf { it.int("format") != OLD_ACCOUNT_FORMAT }?.obj("server")
            ?.takeIf { !it.text("url").isNullOrEmpty() }
    } catch (e: Exception) {
        null
    }

    fun listAccounts(): List<String> = (accountsDir.listFiles() ?: emptyArray())
        .filter { f -> runCatching { Disk.validateUsername(f.name) }.isSuccess && File(f, ACCOUNT_FILE).isFile }
        .map { it.name }.sortedBy { it.lowercase() }

    fun accountExists(username: String) = path(username, ACCOUNT_FILE).isFile

    internal fun readAnyInfo(username: String): JsonObject {
        val file = path(username, ACCOUNT_FILE)
        if (!file.isFile) throw NoSuchElementException("There is no account “$username” on this device.")
        val info = try {
            Json.parseToJsonElement(file.readText(Charsets.UTF_8)) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: throw IllegalStateException("The account file of “$username” is damaged.")
        if (info.int("format") !in listOf(SealedInfo.FORMAT, ACCOUNT_FORMAT, OLD_ACCOUNT_FORMAT) || SealedInfo.isNewer(info)) {
            throw IllegalStateException("The account “$username” was made by a newer SecretSpace; update this one.")
        }
        return info
    }

    /** ``stored`` as it is: already sealed, or a file whose names are left as they were. */
    private fun writeStored(username: String, stored: JsonObject) = synchronized(infoLock) {
        writeFile(path(username, ACCOUNT_FILE), Disk.prettyJson(stored))
    }

    /** How account.json reaches the disk (the tests let it fail). */
    internal var writeFile: (File, String) -> Unit = Disk::writeText

    /** All of ``info``, sealed under ``key`` ([SealedInfo]): how account.json is always written. */
    internal fun writeInfo(username: String, info: JsonObject, key: ByteArray) =
        writeStored(username, SealedInfo.seal(info, key, username))

    /**
     * An open account's settings, written with the Secret Key record that is
     * on disk NOW: an account opened before that record was renewed must not
     * put its old one back. The same goes for the servers that know the login
     * ([LoginsKnown]): none is ever forgotten. Returns what was written.
     */
    internal fun writeSettings(username: String, info: JsonObject, key: ByteArray): JsonObject = synchronized(infoLock) {
        val stored = try {
            readAnyInfo(username)
        } catch (e: Exception) {
            null                                // not written yet, or unreadable: as the caller has it
        }
        val known = LoginsKnown.of(info) + try {
            stored?.let { LoginsKnown.of(SealedInfo.open(it, key, username)) }.orEmpty()
        } catch (e: NamesDamaged) {
            emptyList()
        }
        var fresh = if (known.isEmpty()) info else LoginsKnown.with(info, known)
        stored?.get("secret_key")?.let { fresh = fresh.with("secret_key" to it) }
        writeInfo(username, fresh, key)
        fresh
    }

    /** Only the Secret Key record, in account.json as it is now (names sealed or not). Returns the whole file. */
    internal fun writeSecretRecord(username: String, record: JsonObject): JsonObject = synchronized(infoLock) {
        readAnyInfo(username).with("secret_key" to record).also { writeStored(username, it) }
    }

    /**
     * After an unlock: a file from before 5.1.8 gets its names sealed. It is
     * read again here, so whatever was written meanwhile (the Secret Key's
     * new record, for one) is kept. The sealed file is opened to check it,
     * then replaces the old one in one step; if anything fails the old one
     * stays, the unlock goes on, and the next one tries again.
     */
    private fun sealOldInfo(username: String, key: ByteArray) {
        try {
            synchronized(infoLock) {
                val now = readAnyInfo(username)
                if (now.int("format") == ACCOUNT_FORMAT && !SealedInfo.isSealed(now)) writeInfo(username, now, key)
            }
        } catch (e: Exception) {
            // as it was
        }
    }

    /** An account whose keyset is open, with ``stored``'s names read; if they are damaged, it says so ([Account.namesDamaged]). */
    private fun opened(username: String, stored: JsonObject, keyset: Map<String, String>, secret: ByteArray,
                       loginKey: ByteArray, loginSeed: ByteArray?, upgraded: Boolean = false): Account = try {
        Account(this, username, SealedInfo.open(stored, SealedInfo.key(keyset), username), keyset, secret, loginKey, loginSeed,
            upgraded)
    } catch (e: NamesDamaged) {
        Account(this, username, SealedInfo.withoutSealed(stored), keyset, secret, loginKey, loginSeed, upgraded,
            namesDamaged = true)
    }

    /**
     * After an unlock with the stored record: a better one, if this device can
     * make one (SecretStore.upgrade). Null, and everything as it was, when it
     * cannot, when anything fails, or when the record was changed meanwhile.
     */
    private fun upgradeRecord(username: String, password: String, secret: ByteArray, opened: JsonElement?): JsonObject? = try {
        secrets.upgrade(opened, secret, username, password)?.let { better ->
            synchronized(infoLock) {
                if (readAnyInfo(username)["secret_key"] == opened) writeSecretRecord(username, better) else null
            }
        }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {             // Argon2id's 64 MB, on a phone short of memory
        null
    }

    /**
     * Open an account: [SecretKeyNeeded] when this device does not hold the
     * Secret Key and none was given, CryptoError("Wrong master password or
     * Secret Key.") for a wrong one. A Secret Key typed in is stored once it
     * has opened the account. A stored one is renewed when this device can
     * keep it better now ([Account.secretKeyUpgraded]); that never fails an
     * unlock, and neither does sealing the names in an older account.json.
     */
    fun unlock(username: String, password: String, secretKeyText: String? = null): Account {
        var info = readAnyInfo(username)
        if (info.int("format") == OLD_ACCOUNT_FORMAT) throw NeedsConversion(username)
        val sealed = Disk.readText(path(username, KEYSET_FILE))
        val typed = secretKeyText?.takeIf { it.isNotBlank() }?.let { ac.parseSecretKey(it) }
        val secret = typed ?: try {
            secrets.unprotect(info["secret_key"], username, password)
        } catch (e: SecretKeyUnavailable) {
            throw SecretKeyNeeded(username, e.mayPass)
        }
        val opened = ac.unlockAccount(username, password, secret, sealed)
        var upgraded = false
        if (typed != null) {
            info = writeSecretRecord(username, secrets.protect(typed, username, password))
        } else upgradeRecord(username, password, secret, info["secret_key"])?.let {
            info = it
            upgraded = true
        }
        val account = opened(username, info, opened.keyset, secret, opened.loginKey, opened.loginSeed, upgraded)
        if (!SealedInfo.isSealed(info)) sealOldInfo(username, SealedInfo.key(opened.keyset))
        return account
    }

    /**
     * The Secret Key this device keeps for an account, or [SecretKeyNeeded] --
     * also when it is sealed under a password that is no longer the account's.
     */
    fun storedSecret(username: String, password: String): ByteArray {
        val info = readAnyInfo(username)
        return try {
            secrets.unprotect(info["secret_key"], username, password)
        } catch (e: SecretKeyUnavailable) {
            throw SecretKeyNeeded(username, e.mayPass)
        } catch (e: CryptoError) {
            throw SecretKeyNeeded(username)
        }
    }

    /**
     * Write what a server holds for an account onto this device (``me`` is
     * the server's /v2/me, its keyset already opened by the caller). An
     * account already here keeps its vault files; one with the same name and
     * another personal vault is someone else's and is left alone. If its
     * names are damaged they stay so ([Account.namesDamaged]): signing in
     * again is not how the known contacts are forgotten.
     */
    fun adoptFromServer(username: String, me: JsonObject, keyset: Map<String, String>, secret: ByteArray,
                        loginKey: ByteArray, password: String, server: JsonObject, loginSeed: ByteArray? = null): Account {
        val vaultId = me.text("personal_vault")?.takeIf { validVaultId(it) }
            ?: throw IllegalStateException("The server's answer about this account cannot be used. Nothing was changed.")
        val folder = accountDir(username)
        val key = SealedInfo.key(keyset)
        var info: JsonObject
        if (accountExists(username)) {
            info = readAnyInfo(username)
            if (info.text("personal_vault") != vaultId) throw IllegalStateException(
                "This device already has a different account called “$username”. Delete it first.",
            )
            if (info.int("format") == OLD_ACCOUNT_FORMAT) throw NeedsConversion(username)
            info = try {
                SealedInfo.open(info, key, username)
            } catch (e: NamesDamaged) {
                val record = secrets.protect(secret, username, password)
                Disk.writeText(File(folder, KEYSET_FILE), me.text("keyset") ?: "")
                receiveRecovery(username, keyset, JsonObject(emptyMap()), me.text("recovery"), me.text("recovery_sig"))
                val stored = info.with("server" to server, "secret_key" to record)
                writeStored(username, stored)
                return opened(username, stored, keyset, secret, loginKey, loginSeed)
            }
        } else if (folder.exists()) {
            throw IllegalStateException(
                "A folder for “$username” is already there ($folder) but holds no account. Move it away to use this name.",
            )
        } else {
            if (!folder.mkdirs()) throw IOException("Could not make $folder.")
            info = JsonObject(mapOf(
                "format" to JsonPrimitive(ACCOUNT_FORMAT), "username" to JsonPrimitive(username),
                "mode" to JsonPrimitive(MODE_PERSONAL), "created_at" to JsonPrimitive(Disk.utcNow()),
                "personal_vault" to JsonPrimitive(vaultId), "fingerprints_seen" to JsonObject(emptyMap()),
                "vaults" to JsonObject(emptyMap()),
            ))
        }
        info = info.with(
            "public_key" to (me["public_key"] ?: JsonNull), "server" to server,
            "secret_key" to secrets.protect(secret, username, password),
        ).without("convert")
        Disk.writeText(File(folder, KEYSET_FILE), me.text("keyset") ?: "")
        info = receiveRecovery(username, keyset, info, me.text("recovery"), me.text("recovery_sig"))
        writeInfo(username, info, key)                  // last: it makes it an account
        return Account(this, username, info, keyset, secret, loginKey, loginSeed)
    }

    /**
     * [Account.loginKnown] for a sign-in: the account may be on this phone
     * already, and is not open yet. ``keyset`` is its open one. When what the
     * phone kept is damaged nobody can tell, so the user is asked.
     */
    internal fun loginKnownHere(username: String, keyset: Map<String, String>, url: String): Boolean {
        if (!accountExists(username)) return false
        return try {
            Servers.name(url) in LoginsKnown.of(SealedInfo.open(readAnyInfo(username), SealedInfo.key(keyset), username))
        } catch (e: NamesDamaged) {
            true
        }
    }

    /** The recovery copy on this phone (an account in the format of SecretSpace 3 is not opened here). */
    fun readRecoveryCopy(username: String): String {
        if (readAnyInfo(username).int("format") == OLD_ACCOUNT_FORMAT) throw NeedsConversion(username)
        return readOptional(path(username, RECOVERY_FILE))
    }

    // -- the recovery copy (accounts.py) -------------------------------------
    internal fun readOptional(file: File): String = if (file.isFile) Disk.readText(file) else ""

    private fun copyHash(sealed: String) = ac.sha256(sealed.toByteArray(Charsets.UTF_8)).toHex()

    private fun replacedCopies(info: JsonObject): List<String> =
        (info["recovery_replaced"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    /**
     * ``sealed`` is the account's recovery copy, by its own ``signature``: the
     * copies here before it go. Returns ``info`` with what is to be kept.
     */
    internal fun replaceRecovery(username: String, info: JsonObject, sealed: String, signature: String): JsonObject {
        val current = readOptional(path(username, RECOVERY_FILE))
        val earlier = path(username, EARLIER_RECOVERY_FILE)
        val before = readOptional(earlier)
        Disk.writeText(path(username, RECOVERY_FILE), sealed)
        if (earlier.exists() && !earlier.delete()) throw IOException("Could not delete $earlier.")
        val replaced = (replacedCopies(info) + listOf(before, current).filter { it.isNotEmpty() }.map { copyHash(it) })
            .distinct().filter { it != copyHash(sealed) }
        return info.with("recovery_sig" to JsonPrimitive(signature),
            "recovery_replaced" to JsonArray(replaced.takeLast(RECOVERY_REPLACED_KEPT).map { JsonPrimitive(it) }))
    }

    /**
     * A recovery copy from a server, which must not be able to take the
     * user's way back in away. Returns ``info`` with what is to be kept.
     *
     * - One that is no recovery copy, or has a signature that is not this
     *   account's, is ignored; so is one that was replaced here before.
     * - With the account's signature it replaces the one here (a new phrase
     *   was made on another device; the old phrase opens nothing any more).
     * - Without a signature (an older server or app) nobody can tell a new
     *   phrase from junk: it is taken, and the copy from before is kept
     *   beside it. A recovery tries both ([recoverHere]).
     */
    internal fun receiveRecovery(username: String, keyset: Map<String, String>, info: JsonObject, sealed: String?,
                                 signature: String?): JsonObject {
        val sig = signature ?: ""
        if (sealed == null || !ac.isRecoveryCopy(sealed) ||
            (sig.isNotEmpty() && !ac.recoverySigned(keyset, username, sealed, sig)) ||
            copyHash(sealed) in replacedCopies(info)
        ) return info
        val current = readOptional(path(username, RECOVERY_FILE))
        val earlier = readOptional(path(username, EARLIER_RECOVERY_FILE))
        if (sig.isNotEmpty()) {
            if (sealed == current && earlier.isEmpty() && info.text("recovery_sig") == sig) return info
            return replaceRecovery(username, info, sealed, sig)
        }
        if (sealed == current || sealed == earlier) return info
        if (current.isNotEmpty() && earlier.isEmpty()) Disk.writeText(path(username, EARLIER_RECOVERY_FILE), current)
        Disk.writeText(path(username, RECOVERY_FILE), sealed)
        return info
    }

    /** The keyset from the 12 words and this phone's recovery copy, or the one from before it. CryptoError when they open neither. */
    fun recoverHere(username: String, phrase: String): Map<String, String> {
        var problem: CryptoError? = null
        for (sealed in listOf(readRecoveryCopy(username), readOptional(path(username, EARLIER_RECOVERY_FILE)))) {
            if (sealed.isEmpty()) continue
            try {
                return ac.recoverAccount(username, phrase, sealed)
            } catch (e: CryptoError) {
                if (problem == null) problem = e
            }
        }
        throw problem ?: CryptoError("There is no recovery copy of this account on this phone.")
    }

    /**
     * After a recovery of an account on this phone only: the same keys under
     * the new password and phrase, and the new Secret Key stored for the new
     * password. The vault files are not touched (the PC's replace_keys).
     */
    fun replaceKeys(username: String, sealedKeyset: String, sealedRecovery: String, secret: ByteArray, password: String,
                    keyset: Map<String, String>) {
        val info = readAnyInfo(username)
        if (info.int("format") == OLD_ACCOUNT_FORMAT) throw NeedsConversion(username)
        Disk.writeText(path(username, KEYSET_FILE), sealedKeyset)
        val key = SealedInfo.key(keyset)
        val whole = try {
            SealedInfo.open(info, key, username)
        } catch (e: NamesDamaged) {
            null                                        // said at the unlock that follows
        }
        val kept = replaceRecovery(username, whole ?: JsonObject(emptyMap()), sealedRecovery,
            ac.signRecovery(keyset, username, sealedRecovery))
        val record = secrets.protect(secret, username, password)
        if (whole == null) writeSecretRecord(username, record)
        else synchronized(infoLock) { writeInfo(username, kept.with("secret_key" to record), key) }
    }

    /** Remove the account's folder, and its device key. The caller has checked the password. */
    fun deleteAccount(username: String) {
        val folder = accountDir(username)
        if (!File(folder, ACCOUNT_FILE).isFile) throw NoSuchElementException("There is no account “$username” on this device.")
        folder.deleteRecursively()
        secrets.forget(username)
    }
}

/**
 * One vault of an unlocked account: id, name and key in memory, its files
 * on disk (accounts.VaultFile).
 */
class VaultFile internal constructor(
    folder: File,
    val id: ByteArray,
    private val key: ByteArray,
    val name: String,
    val personal: Boolean,
    val generation: Long = 0,
    val role: String = AccountStore.ROLE_OWNER,
    /** The format the vault has on the server; the file here is always the current one. */
    val fmt: Format = ac.NOW,
    private val tooNew: MutableMap<String, String> = mutableMapOf(),
) {
    val hex: String = id.toHex()
    val path = File(folder, hex + AccountStore.VAULT_SUFFIX)
    val basePath get() = File(path.path + Disk.BASE_SUFFIX)
    val hasFile get() = path.exists()
    val canWrite get() = role != AccountStore.ROLE_READER && hex !in tooNew

    private fun noteLevel(data: Obj) {
        if (Entries.tooNew(data)) tooNew[hex] = Entries.neededVersion(data) else tooNew.remove(hex)
    }

    /** ``data`` under this vault's key, as this device stores it (validated in place, as on the PC). */
    fun encrypt(data: Obj): String = ac.encryptVault(key, id, generation, Py.json(Entries.validateVault(data)))

    /** ... and as the server and the other members' apps expect it: in the vault's own format. */
    fun encryptForServer(data: Obj): String =
        ac.encryptVault(key, id, generation, Py.json(Entries.validateVault(data)), fmt)

    /** A blob of this vault, in either format (it must name this vault). */
    fun decrypt(blob: String): Obj = Entries.validateVault(Py.native(ac.decryptVault(key, blob, id)))

    /** The vault's data; falls back to .bak like the PC does. */
    fun load(): Obj {
        var first: Exception? = null
        for (file in listOf(path, File(path.path + Disk.BACKUP_SUFFIX))) {
            if (!file.exists()) continue
            try {
                return decrypt(Disk.readText(file)).also { noteLevel(it) }
            } catch (e: Exception) {
                if (e !is CryptoError && e !is IllegalArgumentException && e !is IOException) throw e
                if (first == null) first = e
            }
        }
        throw first ?: NoSuchElementException("The vault “$name” is missing on this device.")
    }

    fun save(data: Obj) {
        Disk.rotateBackup(path)
        Disk.writeText(path, encrypt(data))
        noteLevel(data)
    }

    /** The vault as last agreed with the server, or null. */
    fun loadBase(): Obj? = try {
        decrypt(Disk.readText(basePath))
    } catch (e: Exception) {
        null
    }

    fun saveBase(data: Obj, origin: Obj) {
        val copy: Obj = LinkedHashMap(data)
        copy[Disk.BASE_ORIGIN_KEY] = origin
        Disk.writeText(basePath, encrypt(copy))
    }

    fun sealedName(): String = ac.sealVaultName(key, id, name, fmt)
    fun openName(sealed: String): String = ac.openVaultName(key, id, sealed)
    internal val vaultKey: ByteArray get() = key

    fun removeFiles() {
        for (f in listOf(path, File(path.path + Disk.BACKUP_SUFFIX), basePath)) f.delete()
    }
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
fun String.fromHex(): ByteArray {
    require(length % 2 == 0 && all { it in "0123456789abcdef" }) { "Not a vault id." }
    return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}

/**
 * account.json's "logins_known": the servers this account has logged in to
 * with a signature from this phone (6.0), as [Servers.name] writes them. Such
 * a server has the login's public key, and one that asks for it again is not
 * believed ([LoginForgotten]). Sealed like the other names, never cleared.
 */
internal object LoginsKnown {
    private const val FIELD = "logins_known"

    fun of(info: JsonObject): List<String> =
        (info[FIELD] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }

    fun with(info: JsonObject, known: List<String>): JsonObject =
        info.with(FIELD to JsonArray(known.distinct().map { JsonPrimitive(it) }))
}

/**
 * The account was opened anew, or removed from this device, while this
 * [Account] still worked (a sync the user locked the app over): it writes
 * nothing any more. What it had not done goes with the next sync.
 */
class AccountClosed : SyncError("SecretSpace was locked meanwhile. The rest goes with the next sync.") {
    override val endsSync get() = true
}

/** The master password of ``account`` was typed and was right: only [Account.prove] makes one. */
class MasterProof internal constructor(val account: Account)

/** An unlocked account: its keys in memory, its files on disk (accounts.Account). */
class Account internal constructor(
    val store: AccountStore,
    val username: String,
    info: JsonObject,
    val keyset: Map<String, String>,
    private val secret: ByteArray,
    /** What logs this account in to its server; only ever in memory. */
    var loginKey: ByteArray?,
    /** ... and what signs that login (6.0): kept exactly like it. */
    var loginSeed: ByteArray?,
    /** This unlock renewed how the Secret Key is kept: it is now locked to this device too. */
    val secretKeyUpgraded: Boolean = false,
    namesDamaged: Boolean = false,
) {
    /** Everything account.json says, in the clear. It is sealed whenever it is written ([SealedInfo]). */
    @Volatile var info: JsonObject = info
        private set

    // -- one thing at a time (6.0.1) -----------------------------------------
    private val folderLock = store.folderLock(username)
    private val serverTurn = ReentrantLock()
    @Volatile private var closed = false

    /**
     * Reading and writing this account's files (and what is in memory of them)
     * as one step, so that a sync and the user's own changes never write over
     * each other. Short: never held while a server is asked. [AccountClosed]
     * once this account was opened anew.
     */
    fun <T> onDisk(work: () -> T): T = synchronized(folderLock) {
        if (closed) throw AccountClosed()
        work()
    }

    /**
     * One conversation with the server at a time: a press of Sync waits for
     * one that runs by itself. Changing entries does not wait for either. Taken
     * before [onDisk], never inside it.
     */
    fun <T> atServer(work: () -> T): T = serverTurn.withLock(work)

    /** As [onDisk], for looking only: also after [close] (the window that is still drawn). */
    fun <T> reading(work: () -> T): T = synchronized(folderLock, work)

    /** From here on nothing is written through this object: call it before the account is opened again. */
    fun close() = synchronized(folderLock) { closed = true }

    /**
     * What this phone kept about vaults and contacts does not open: the
     * account shows its Personal vault only, syncs and shares nothing and
     * writes nothing over it, until [forgetNames].
     */
    var namesDamaged: Boolean = namesDamaged
        private set
    private val vaultKeys: MutableMap<String, ByteArray> = ConcurrentHashMap<String, ByteArray>()
    private val tooNew: MutableMap<String, String> = ConcurrentHashMap<String, String>()
    var serverVersion: String? = null

    val personalId: String get() = info.text("personal_vault")!!
    private val vaultsFolder get() = File(store.accountDir(username), AccountStore.VAULTS_DIR)
    private val personalKey = ac.unb64(keyset["personal_vault_key"], "vault key")

    val fingerprint: String get() = ac.ownFingerprint(keyset)
    val signingKey: String get() = ac.b64(ac.signingKeyOf(keyset))
    /** Not for the app: [emergencyKit] asks for the master password. */
    internal val secretKeyText: String get() = ac.formatSecretKey(secret)

    private val namesKey = SealedInfo.key(keyset)

    private fun writeInfo(fresh: JsonObject) = onDisk {
        requireNames()
        info = store.writeSettings(username, fresh, namesKey)
    }

    /** [NamesDamaged] unless the vaults and contacts are known: before anything that trusts or changes them. */
    fun requireNames() {
        if (namesDamaged) throw NamesDamaged(username)
    }

    /**
     * The user's decision after [NamesDamaged]: start the lists again, as on
     * a new phone. A sync brings back the vaults that are on the server; a
     * vault on this phone only is lost, and every contact is new again (its
     * fingerprint not compared). The part that does not open is kept in the
     * file, unread: the keys of such a vault are in it.
     */
    fun forgetNames() = onDisk {
        if (!namesDamaged) return@onDisk
        // Which servers know its login was in there too: the one it is on is taken for known, so that a server which
        // asks for the login again is put to the user.
        val known = LoginsKnown.of(info) + listOfNotNull(server?.text("url")).map { Servers.name(it) }
        info = store.writeSettings(username, LoginsKnown.with(info, known).with(
            "fingerprints_seen" to JsonObject(emptyMap()), "vaults" to JsonObject(emptyMap())), namesKey)
        namesDamaged = false
    }

    /** Settings that are this device's own (sync on unlock and the like). */
    fun setInfo(key: String, value: JsonElement) = onDisk { writeInfo(info.with(key to value)) }

    // -- other people ------------------------------------------------------
    /**
     * ``name`` as this phone has it among its contacts. A server knows a name
     * in any letter case; so do the contacts here, or "BOB" would be a
     * stranger beside a known "bob".
     */
    private fun spelling(name: String): String {
        val seen = info.obj("fingerprints_seen") ?: return name
        if (name in seen) return name
        return seen.keys.firstOrNull { it.lowercase() == name.lowercase() } ?: name
    }

    /**
     * Another account's keys. The post-quantum keys are kept only once their
     * signatures checked out (AccountSync.lookupContact); null if none.
     */
    class Contact(val publicKey: ByteArray, val signingKey: ByteArray, val verified: Boolean,
                  val mlkemPublic: ByteArray? = null, val mldsaPublic: ByteArray? = null)

    /** The keys this device has seen for another account, or null. */
    fun contact(name: String): Contact? {
        val found = info.obj("fingerprints_seen")?.obj(spelling(name)) ?: return null
        return try {
            Contact(ac.unb64(found.text("public_key"), "key"), ac.unb64(found.text("signing_key"), "key"),
                found.flag("verified"),
                found.text("mlkem_public")?.takeIf { it.isNotEmpty() }?.let { ac.unb64(it, "key") },
                found.text("mldsa_public")?.takeIf { it.isNotEmpty() }?.let { ac.unb64(it, "key") })
        } catch (e: CryptoError) {
            null
        }
    }

    /** Keep an account's keys, so a later change of them is noticed. The post-quantum keys only when checked (both or none). */
    fun rememberContact(name: String, publicKey: ByteArray, signingKey: ByteArray, verified: Boolean,
                        mlkemPublic: ByteArray? = null, mldsaPublic: ByteArray? = null) = onDisk {
        val fields = linkedMapOf<String, JsonElement>(
            "public_key" to JsonPrimitive(ac.b64(publicKey)), "signing_key" to JsonPrimitive(ac.b64(signingKey)),
            "verified" to JsonPrimitive(verified), "seen_at" to JsonPrimitive(Disk.utcNow()),
        )
        if (mlkemPublic != null && mldsaPublic != null) {
            fields["mlkem_public"] = JsonPrimitive(ac.b64(mlkemPublic))
            fields["mldsa_public"] = JsonPrimitive(ac.b64(mldsaPublic))
        }
        val seen = (info.obj("fingerprints_seen") ?: JsonObject(emptyMap())).with(spelling(name) to JsonObject(fields))
        writeInfo(info.with("fingerprints_seen" to seen))
    }

    // Who may get a vault's key: the members this user gave access to, or
    // confirmed, on this phone. A list per vault, name -> fingerprint, in the
    // vault's record (sealed). Never filled from what a server says.
    fun confirmedMembers(vaultId: String): Map<String, String> =
        vaultRecord(vaultId).obj("confirmed_members").orEmpty()
            .mapNotNull { (n, f) -> (f as? JsonPrimitive)?.contentOrNull?.let { n to it } }.toMap()

    private fun writeConfirmed(vaultId: String, kept: Map<String, String>) =
        markVault(vaultId, "confirmed_members" to JsonObject(kept.mapValues { JsonPrimitive(it.value) }))

    /** The user saw this fingerprint and wants them in this vault. */
    internal fun confirmMember(vaultId: String, name: String, fingerprint: String) = onDisk {
        writeConfirmed(vaultId, confirmedMembers(vaultId).filterKeys { it.lowercase() != name.lowercase() } + (name to fingerprint))
    }

    /** Whoever is not in ``names`` is no member any more: should they come back, the user is asked again. */
    internal fun keepConfirmed(vaultId: String, names: Collection<String>) = onDisk {
        val still = names.map { it.lowercase() }.toSet()
        val before = confirmedMembers(vaultId)
        val kept = before.filterKeys { it.lowercase() in still }
        if (kept != before) writeConfirmed(vaultId, kept)
    }

    /** Is this member confirmed for this vault, with the keys this phone has for them now? */
    fun memberConfirmed(vaultId: String, name: String): Boolean {
        val seen = contact(name) ?: return false
        val told = confirmedMembers(vaultId).entries.firstOrNull { it.key.lowercase() == name.lowercase() } ?: return false
        return told.value == ac.accountFingerprint(seen.publicKey, seen.signingKey, seen.mlkemPublic, seen.mldsaPublic)
    }

    fun signingKeyFor(name: String): ByteArray? =
        if (name == username) ac.signingKeyOf(keyset) else contact(name)?.signingKey

    /**
     * The ML-DSA-65 key to check ``name``'s post-quantum seals with
     * (Changelog.pqChecked), or null: this account's own, or a contact's that
     * was stored once its signatures checked out.
     */
    fun mldsaKeyFor(name: String): ByteArray? =
        if (name == username) ac.mldsaPublicOf(keyset) else contact(name)?.mldsaPublic

    // -- post-quantum protection (DESIGN-PQC.md §14: always on from 5.0) ------
    /**
     * Always on from SecretSpace 5.0: the 1.1 - 1.3 Settings switch is gone.
     * An account file that still says ``pq_on: false`` reads the same; the
     * field is left as it is and no longer means anything.
     */
    val pqEnabled: Boolean get() = true

    /**
     * Has the account's server got its post-quantum keys (seen in /v2/me)?
     * (Whether the own vault keys must carry their post-quantum signature
     * goes by [pqKeysSeen], which never goes back.)
     */
    val pqPublished: Boolean get() = info.flag("pq_published")

    fun setPqPublished(published: Boolean) = onDisk {
        if (pqPublished != published || (published && !pqKeysSeen)) {
            var fresh = info.with("pq_published" to JsonPrimitive(published))
            if (published) fresh = fresh.with("pq_keys_seen" to JsonPrimitive(true))
            writeInfo(fresh)
        }
    }

    /**
     * Has this device ever seen the account's PQ keys on its server? It stays
     * so (only another server forgets it), so a server that later hides or
     * swaps the keys cannot reopen the back-fill window in which the
     * account's own vault keys are taken on Ed25519 alone (AccountSync.checkKey).
     */
    val pqKeysSeen: Boolean get() = info.flag("pq_keys_seen")

    /**
     * Does this account wrap, sign and seal post-quantum? Always from 5.0
     * (BouncyCastle's ML-KEM / ML-DSA are always here): the keys are derived
     * from the keyset, so they need nothing published to be used (they are
     * published at the next sync).
     */
    val pqReady: Boolean get() = true

    /**
     * A vault key wrapped to this account's own keys: hybrid when ``pq``
     * (default: [pqReady], and only in the current format), else classic in ``fmt``.
     */
    fun wrapForSelf(key: ByteArray, vaultId: ByteArray, pq: Boolean? = null, fmt: Format = ac.NOW): String =
        if ((pq ?: pqReady) && fmt === ac.NOW) {
            ac.wrapKeyPq(ac.publicKeyOf(keyset), ac.mlkemPublicOf(keyset), key, vaultId, username)
        } else ac.wrapKey(ac.publicKeyOf(keyset), key, vaultId, username, fmt)

    // -- its vaults --------------------------------------------------------
    /** An id written another way ("AB...") would name another vault's files, the personal one's too: left out. */
    private fun extra(): JsonObject = JsonObject(info.obj("vaults").orEmpty()
        .filterKeys { AccountStore.validVaultId(it) && it != personalId })

    /** The personal vault first, then the others by name. */
    fun vaultIds(): List<String> {
        val extra = extra()
        return listOf(personalId) + extra.keys.sortedWith(compareBy(
            { (extra[it] as? JsonObject)?.text("name")?.lowercase() ?: "" }, { it }))
    }

    fun vaultRecord(vaultId: String): JsonObject = extra().obj(vaultId) ?: JsonObject(emptyMap())

    fun vaultRole(vaultId: String?): String {
        if (vaultId == null || vaultId == personalId) return AccountStore.ROLE_OWNER
        return vaultRecord(vaultId).text("role")?.takeIf { it in AccountStore.ROLES } ?: AccountStore.ROLE_OWNER
    }

    /** Did this account make this vault, or was it ever its owner? Such a vault is never deleted because of what a server says. */
    fun wasOwner(vaultId: String): Boolean =
        vaultRole(vaultId) == AccountStore.ROLE_OWNER || vaultRecord(vaultId).flag("was_owner")

    // -- the keys a vault has had --------------------------------------------
    // info["vault_keys_seen"]: vault id -> {"generation": the key generation
    // last held, "keys": every key held, as ac.vaultKeyId, the newest last}.
    // It stays when the vault goes, so that a server cannot take a vault away
    // and bring it back under a key a removed member has.
    private class KeysSeen(val generation: Long, val keys: List<String>) {
        fun json() = JsonObject(mapOf("generation" to JsonPrimitive(generation),
            "keys" to JsonArray(keys.map { JsonPrimitive(it) })))
    }

    private fun keysSeen(vaultId: String): KeysSeen {
        val found = info.obj("vault_keys_seen")?.obj(vaultId)
        var generation = found?.long("generation") ?: 0L
        val keys = (found?.get("keys") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toMutableList()
        if (vaultId in extra()) {
            // The key held now counts, also one from before this list was kept
            // or one that an older SecretSpace took meanwhile.
            val file = try {
                vaultFile(vaultId)
            } catch (e: CryptoError) {
                return KeysSeen(generation, keys)
            }
            val held = ac.vaultKeyId(vaultId, file.vaultKey)
            if (held !in keys) keys += held
            if (held == keys.last()) generation = file.generation
        }
        return KeysSeen(generation, keys)
    }

    /**
     * Is ``key`` one this vault had before? By its place in the list, and by
     * its generation: a lower one is only taken with the very key that was
     * last held (a vault put on a server again starts at 0 with it).
     */
    internal fun keyIsOld(vaultId: String, key: ByteArray, generation: Long): Boolean {
        val seen = keysSeen(vaultId)
        val offered = ac.vaultKeyId(vaultId, key)
        if (offered in seen.keys.dropLast(1)) return true
        return seen.keys.isNotEmpty() && offered != seen.keys.last() && generation < seen.generation
    }

    /** info["vault_keys_seen"] with what is held of this vault now, and with ``key`` as its newest. */
    private fun withKeySeen(vaultId: String, key: ByteArray? = null, generation: Long = 0): JsonObject {
        var seen = keysSeen(vaultId)
        if (key != null) {
            val offered = ac.vaultKeyId(vaultId, key)
            seen = KeysSeen(generation, if (offered in seen.keys) seen.keys else seen.keys + offered)
        }
        return (info.obj("vault_keys_seen") ?: JsonObject(emptyMap())).with(vaultId to seen.json())
    }

    fun needsNewerApp(vaultId: String?) = (vaultId ?: personalId) in tooNew
    fun canWrite(vaultId: String?) = vaultRole(vaultId) != AccountStore.ROLE_READER && !needsNewerApp(vaultId)

    fun vaultFormat(vaultId: String?): Format {
        if (vaultId == null || vaultId == personalId) return ac.NOW
        val wrapped = vaultRecord(vaultId).text("wrapped_key") ?: return ac.NOW
        return try { ac.wrapFormat(wrapped) } catch (e: CryptoError) { ac.NOW }
    }

    /**
     * The id the account's server keeps this vault under, or "" when the
     * vault is not on a server: an account with no server, a vault the next
     * sync has yet to put there, or one gone from it. The personal vault is
     * on the server as soon as the account is (Account.server_vault_id).
     */
    fun serverVaultId(vaultId: String?): String {
        if (server == null || vaultId.isNullOrEmpty()) return ""
        if (vaultId == personalId) return vaultId
        val record = vaultRecord(vaultId)
        return if (record.flag("on_server") && !record.flag("gone_from_server")) vaultId else ""
    }

    fun isShared(vaultId: String): Boolean =
        (vaultRecord(vaultId).int("members") ?: 1) > 1 || vaultRole(vaultId) != AccountStore.ROLE_OWNER

    fun vaultFile(vaultId: String? = null): VaultFile {
        if (vaultId == null || vaultId == personalId) {
            return VaultFile(vaultsFolder, personalId.fromHex(), personalKey, AccountStore.PERSONAL_NAME, true,
                tooNew = tooNew)
        }
        val record = extra().obj(vaultId) ?: throw NoSuchElementException("This account has no vault $vaultId.")
        val key = vaultKeys.getOrPut(vaultId) {
            ac.unwrapKey(keyset, record.text("wrapped_key") ?: "", vaultId.fromHex(), username)
        }
        return VaultFile(vaultsFolder, vaultId.fromHex(), key, record.text("name") ?: "", false,
            (record.int("key_generation") ?: 0).toLong(), vaultRole(vaultId), vaultFormat(vaultId), tooNew)
    }

    private fun nameTaken(name: String, exceptId: String? = null): Boolean {
        val wanted = name.lowercase()
        if (wanted == AccountStore.PERSONAL_NAME.lowercase()) return true
        return extra().any { (id, r) -> id != exceptId && (r as? JsonObject)?.text("name")?.lowercase() == wanted }
    }

    private fun writeVaults(extra: JsonObject, keysSeen: JsonObject? = null) {
        val fresh = info.with("vaults" to extra)
        writeInfo(if (keysSeen == null) fresh else fresh.with("vault_keys_seen" to keysSeen))
    }

    /** A further vault, empty, made on this device; its key wrapped to this account. */
    fun createVault(name: String): VaultFile = onDisk {
        requireNames()
        val clean = AccountStore.cleanVaultName(name)
        if (nameTaken(clean)) throw IllegalArgumentException("There is already a vault called “$clean”.")
        val id = ac.newVaultId()
        val key = ac.newVaultKey()
        val wrapped = wrapForSelf(key, id)
        val made = VaultFile(vaultsFolder, id, key, clean, false)
        made.save(Entries.emptyVault())
        writeVaults(extra().with(made.hex to JsonObject(mapOf(
            "name" to JsonPrimitive(clean), "wrapped_key" to JsonPrimitive(wrapped),
            "created_at" to JsonPrimitive(Disk.utcNow()), "on_server" to JsonPrimitive(false),
            "key_signer" to JsonPrimitive(username), "was_owner" to JsonPrimitive(true),
        ))), withKeySeen(made.hex, key))
        vaultKeys[made.hex] = key
        made
    }

    /**
     * This phone's copy of a vault as a new vault: a new id, a new key, the
     * same name and entries. For a vault whose id the server has for another
     * one. Its entries get new ids too (the other vault may have the same),
     * and the change log stays behind: its lines are signed for the old vault
     * (accounts.renew_vault).
     */
    internal fun renewVault(vaultId: String): VaultFile = onDisk {
        requireNames()
        val old = vaultFile(vaultId)
        val data: Obj = LinkedHashMap(old.load())
        data.remove(Changelog.CHANGES_KEY)
        data.remove(Changelog.SEALS_KEY)
        data["accounts"] = Entries.accountsOf(data).map { entry ->
            LinkedHashMap(entry).also { it["id"] = Entries.newId(); it.remove(Entries.MOVED_KEY) }
        }.toMutableList<Any?>()
        val id = ac.newVaultId()
        val key = ac.newVaultKey()
        val made = VaultFile(vaultsFolder, id, key, old.name, false)
        made.save(data)
        writeVaults(extra().without(vaultId).with(made.hex to JsonObject(mapOf(
            "name" to JsonPrimitive(old.name), "wrapped_key" to JsonPrimitive(wrapForSelf(key, id)),
            "created_at" to JsonPrimitive(Disk.utcNow()), "on_server" to JsonPrimitive(false),
            "key_signer" to JsonPrimitive(username), "was_owner" to JsonPrimitive(true),
        ))), withKeySeen(made.hex, key))
        vaultKeys[made.hex] = key
        vaultKeys.remove(vaultId)
        old.removeFiles()
        made
    }

    /**
     * A vault the server holds for this account that this device does not
     * have yet. Its key must open with this account's and its name with the
     * vault's key, or nothing is written. [OldKey] for a key the vault had
     * before.
     */
    fun adoptVault(vaultId: String, wrappedKey: String, sealedName: String, role: String = AccountStore.ROLE_OWNER,
                   keyGeneration: Int = 0, members: Int = 1): VaultFile = onDisk {
        require(AccountStore.validVaultId(vaultId) && vaultId !in vaultIds()) { "its id is not one for a new vault" }
        val raw = vaultId.fromHex()
        val key = ac.unwrapKey(keyset, wrappedKey, raw, username)
        if (keyIsOld(vaultId, key, keyGeneration.toLong())) throw OldKey()
        val base = AccountStore.cleanVaultName(ac.openVaultName(key, raw, sealedName))
        var name = base
        var n = 2
        while (nameTaken(name, vaultId)) name = "$base (${n++})"
        writeVaults(extra().with(vaultId to JsonObject(mapOf(
            "name" to JsonPrimitive(name), "wrapped_key" to JsonPrimitive(wrappedKey),
            "created_at" to JsonPrimitive(Disk.utcNow()), "on_server" to JsonPrimitive(true),
            "role" to JsonPrimitive(if (role in AccountStore.ROLES) role else AccountStore.ROLE_OWNER),
            "was_owner" to JsonPrimitive(role != AccountStore.ROLE_EDITOR && role != AccountStore.ROLE_READER),
            "key_generation" to JsonPrimitive(keyGeneration), "members" to JsonPrimitive(maxOf(1, members)),
        ))), withKeySeen(vaultId, key, keyGeneration.toLong()))
        vaultKeys[vaultId] = key
        vaultFile(vaultId)
    }

    /** The vault has a new key: take it, and put this device's copy under it. [OldKey] for one it had before. */
    fun rekeyVault(vaultId: String, wrappedKey: String, generation: Int) = onDisk {
        if (vaultId == personalId || vaultId !in extra()) throw IllegalArgumentException("That vault has no key to change.")
        val newKey = ac.unwrapKey(keyset, wrappedKey, vaultId.fromHex(), username)
        if (keyIsOld(vaultId, newKey, generation.toLong())) throw OldKey()
        val old = vaultFile(vaultId)
        val data = if (old.hasFile) runCatching { old.load() }.getOrNull() else null
        val base = old.loadBase()
        // What each member's copy of the old key was is no longer known.
        writeVaults(extra().with(vaultId to vaultRecord(vaultId).with(
            "wrapped_key" to JsonPrimitive(wrappedKey), "key_generation" to JsonPrimitive(generation))
            .without("wrap_kinds")), withKeySeen(vaultId, newKey, generation.toLong()))
        vaultKeys[vaultId] = newKey
        val new = vaultFile(vaultId)
        if (data != null) new.save(data) else old.removeFiles()
        File(new.path.path + Disk.BACKUP_SUFFIX).delete()
        new.basePath.delete()
        val origin = Py.asObj(base?.remove(Disk.BASE_ORIGIN_KEY))
        if (base != null && !origin.isNullOrEmpty()) new.saveBase(base, origin)
    }

    /** ``pending`` marks a name the server has not been told yet. */
    fun renameVault(vaultId: String, name: String, pending: Boolean = true) = onDisk {
        val clean = AccountStore.cleanVaultName(name)
        if (vaultId == personalId || vaultId !in extra()) throw IllegalArgumentException("That vault cannot be renamed.")
        if (nameTaken(clean, vaultId)) throw IllegalArgumentException("There is already a vault called “$clean”.")
        val record = vaultRecord(vaultId)
        writeVaults(extra().with(vaultId to record.with("name" to JsonPrimitive(clean),
            "rename_pending" to JsonPrimitive(pending && record.flag("on_server")))))
    }

    /** An owner's vault stays marked ``was_owner``, whatever the role becomes. */
    fun markVault(vaultId: String, vararg flags: Pair<String, JsonElement>) = onDisk {
        if (vaultId !in extra()) return@onDisk
        var record = vaultRecord(vaultId)
        if (wasOwner(vaultId) || flags.any { it.first == "role" && (it.second as? JsonPrimitive)?.contentOrNull == AccountStore.ROLE_OWNER }) {
            record = record.with("was_owner" to JsonPrimitive(true))
        }
        writeVaults(extra().with(vaultId to record.with(*flags)))
    }

    fun deleteVault(vaultId: String) = onDisk {
        if (vaultId == personalId || vaultId !in extra()) throw IllegalArgumentException("That vault cannot be deleted.")
        val target = vaultFile(vaultId)
        writeVaults(extra().without(vaultId), withKeySeen(vaultId))      // the keys it had stay known: see keyIsOld
        vaultKeys.remove(vaultId)
        target.removeFiles()
    }

    // -- the personal vault --------------------------------------------------
    fun loadVault() = vaultFile().load()
    fun saveVault(data: Obj) = onDisk { vaultFile().save(data) }
    val hasVaultFile get() = vaultFile().hasFile

    // -- the server ----------------------------------------------------------
    /** {"url", "ca_file"} of the server this account syncs with, or null. */
    val server: JsonObject? get() = info.obj("server")?.takeIf { !it.text("url").isNullOrEmpty() }

    /** Has this account logged in with a signature to the server at ``url`` from this phone ([LoginsKnown])? */
    fun loginKnown(url: String): Boolean = Servers.name(url) in LoginsKnown.of(info)

    /**
     * This server has the login's public key. Never forgotten, also when the
     * account leaves the server and comes back. (While the names are damaged
     * nothing is written; [forgetNames] sees to it.)
     */
    internal fun noteLoginKnown(url: String) = onDisk {
        if (!namesDamaged && !loginKnown(url)) writeInfo(LoginsKnown.with(info, LoginsKnown.of(info) + Servers.name(url)))
    }

    /**
     * Remember the server (null forgets it); account.json only (the PC's
     * Account.set_server). The same server at a changed address keeps what
     * this device knows about its vaults there; another server, or none,
     * makes them this device's own again, to go on whichever comes next.
     */
    fun setServer(url: String?, caFile: String = "") = onDisk {
        val before = server?.text("url")
        val after = url?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        var fresh = info.with("server" to (if (after == null) JsonNull else JsonObject(mapOf(
            "url" to JsonPrimitive(after), "ca_file" to JsonPrimitive(caFile)))))
        if (after != before && !Servers.same(after, before)) {
            val serverOnly = setOf("on_server", "gone_from_server", "rename_pending", "role", "key_generation", "members",
                "wrap_kinds", "id_taken", "confirmed_members", "check_members")
            // (The same name there is another person's account, so nobody is confirmed as a member. Key generations
            // start again there; the keys the vaults had stay known.)
            val known = info.obj("vault_keys_seen").orEmpty().keys + extra().keys
            fresh = fresh.with("vault_keys_seen" to JsonObject(known.associateWith { KeysSeen(0, keysSeen(it).keys).json() }),
                "vaults" to JsonObject(extra().mapValues { (_, record) ->
                JsonObject((record as? JsonObject ?: JsonObject(emptyMap())).filterKeys { it !in serverOnly })
            })).without("pq_published").without("pq_keys_seen")     // that server had the PQ keys
        }
        writeInfo(fresh)
    }

    /**
     * The same keyset under a new password; the vault files are not touched.
     * ``beforeWrite(sealedKeyset, loginKey, loginSeed)`` runs first (AccountSync tells
     * the server there): if it throws, nothing changes here either.
     */
    fun changePassword(newPassword: String, beforeWrite: ((String, ByteArray, ByteArray) -> Unit)? = null) {
        val (sealed, login, seed) = ac.resealWithNewPassword(username, keyset, newPassword, secret)
        onDisk { }                                      // locked meanwhile: the server is not told either
        beforeWrite?.invoke(sealed, login, seed)
        val record = store.secrets.protect(secret, username, newPassword)
        onDisk {
            Disk.writeText(store.path(username, AccountStore.KEYSET_FILE), sealed)
            store.writeSecretRecord(username, record)   // only the record: the names stay as they are, damaged ones too
            info = info.with("secret_key" to record)
        }
        loginKey = login
        loginSeed = seed
    }

    /**
     * The master password typed again, for what gives the account away: a
     * plain-text export, the Emergency Kit, a new recovery phrase (5.4.0).
     */
    fun prove(password: String): MasterProof {
        if (!checkPassword(password)) throw IllegalArgumentException("That is not the master password.")
        return MasterProof(this)
    }

    /** The Emergency Kit again, with the server it is on. */
    fun emergencyKit(proof: MasterProof): String {
        require(proof.account === this) { "That is another account." }
        return kitText(username, secretKeyText, server?.text("url"))
    }

    fun checkPassword(password: String): Boolean = try {
        ac.unlockAccount(username, password, secret, Disk.readText(store.path(username, AccountStore.KEYSET_FILE)))
        true
    } catch (e: Exception) {
        false
    }

    /**
     * A new recovery copy made on this phone (a new phrase); the old copy is
     * replaced, not kept: it would still open with the old phrase.
     */
    fun setRecovery(sealedRecovery: String) = onDisk {
        val fresh = store.replaceRecovery(username, info, sealedRecovery, ac.signRecovery(keyset, username, sealedRecovery))
        if (!namesDamaged) writeInfo(fresh)
    }

    /** The recovery copy the server has, as far as it can be believed ([AccountStore.receiveRecovery]). */
    internal fun takeRecovery(sealedRecovery: String?, signature: String?) = onDisk {
        val fresh = store.receiveRecovery(username, keyset, info, sealedRecovery, signature)
        if (fresh != info) writeInfo(fresh)
    }

    /**
     * The account leaves this device: its files go, and nothing is written
     * through this object afterwards. The caller has checked the password and,
     * for an account on a server, that nothing is only here ([OpenAccount.leave]).
     */
    fun remove() = onDisk {
        closed = true
        store.deleteAccount(username)
    }

    /** What a server keeps so another device can sign in; ``recovery_sig`` is "" when this phone cannot vouch for the copy. */
    fun sealedFiles(): Map<String, String> {
        val recovery = store.readOptional(store.path(username, AccountStore.RECOVERY_FILE))
        val signature = info.text("recovery_sig") ?: ""
        return mapOf("keyset" to Disk.readText(store.path(username, AccountStore.KEYSET_FILE)), "recovery" to recovery,
            "recovery_sig" to if (ac.recoverySigned(keyset, username, recovery, signature)) signature else "")
    }
}
