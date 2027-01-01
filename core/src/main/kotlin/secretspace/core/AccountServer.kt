package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import secretspace.core.Disk.flag
import secretspace.core.Disk.int
import secretspace.core.Disk.obj
import secretspace.core.Disk.text
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.IDN
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManagerFactory
import secretspace.core.AccountCrypto as ac

/** Anything that stopped a sync, phrased for the user. */
open class SyncError(message: String) : Exception(message) {
    /** True: nothing more of this sync can work. Else it concerns one vault, and the others still sync. */
    open val endsSync: Boolean get() = false
}
class Conflict409(message: String) : SyncError(message)
/** No answer: not on its network, switched off, or the connection broke off. ``detail`` is the system's own word for it. */
class ServerUnreachable(val url: String, val detail: String) : SyncError(
    "Your server can't be reached ($url). Check that this phone is on its network or VPN, and that the server is on.",
) {
    override val endsSync get() = true
}
class LoginFailed(message: String) : SyncError(message) {
    override val endsSync get() = true
}
/** The server has had too many (failed) logins and takes none for a moment. */
class TooManyLogins(message: String) : SyncError(message) {
    override val endsSync get() = true
}
/**
 * The server says it has never seen this account's login signature, though
 * this phone knows it has. It is not handed in again unasked: that is what a
 * server would say to get back to the login of 5.x. The honest cause is a
 * backup from before 6.0 that was put back; then the user says so
 * (``registerAgain``).
 */
class LoginForgotten : SyncError(
    "This server does not know this account's login any more, though it knew it before. Nothing was changed. Press " +
        "Sync in the app: it says what that can mean and what you can do.",
) {
    override val endsSync get() = true
}
/** A signed request has to be made anew: its one-time number is too old or was used. */
class SignAgain(message: String) : SyncError(message)
class KeyNotTrusted(message: String) : SyncError(message)
class KeyChanged(message: String) : SyncError(message)
/**
 * A new vault key was to go to members this user never gave access to on
 * this phone, nor confirmed ([Account.confirmedMembers]). Nothing was
 * changed; ``names`` says who, for the user to confirm or remove.
 */
class MembersNotConfirmed(val names: List<String>) : SyncError(
    "Check the members of this vault first. Not confirmed on this phone: ${names.joinToString(", ")}. Nothing was changed.",
)
class NeedsNewerApp(message: String) : SyncError(message)
/** The user changed the vault while a sync had it in hand: nothing was written over that; the vault is synced again. */
class ChangedMeanwhile(name: String) : SyncError("“$name” was changed during the sync. Nothing is lost: press Sync again.")

/**
 * Makes a request's body from the certificate of the connection it goes over
 * ([AccountServer.certificateOf]). Asked again for every connection, and its
 * length must be the same whatever the certificate.
 */
internal typealias SignedBody = (certificate: String) -> JsonElement

/**
 * The server's API v2 (the PC's account_sync.AccountServer on
 * sync_client's transport). ``token`` is the session once [login] ran.
 * Open, so a test can stand in for an older server (one without "pq1", or
 * one that answers /members without "wrap"), as the PC's tests monkeypatch.
 */
open class AccountServer(url: String, private val caFile: String = "", private val timeoutMs: Int = 20_000) {
    companion object {
        /**
         * Runs before a server object's first connection, on the calling thread
         * (the app: may it reach the local network?). What it throws is the
         * call's error, and nothing was sent.
         */
        @Volatile var beforeContact: ((url: String) -> Unit)? = null

        const val API_VERSION = 2
        const val FEATURE_VAULTS = "vaults"
        const val FEATURE_SHARING = "sharing"
        const val FEATURE_RECOVERY = "recovery"
        const val FEATURE_SIGNED_KEYS = "signed-keys"
        const val FEATURE_FORMAT_2 = "format-2"
        /**
         * A server that keeps accounts' post-quantum keys and hybrid wrapped keys
         * (DESIGN-PQC.md step 1: SecretSpace Server 2.6.0 Linux / 2.5.0 Windows).
         */
        const val FEATURE_PQ = "pq1"
        /**
         * ... and of one that keeps an ML-DSA-65 signature (``key_sig_pq``) next to
         * each wrapped key's Ed25519 one, and takes a missing one afterwards
         * (POST /v2/vaults/{id}/key-sig-pq): DESIGN-PQC.md step 2a.
         */
        const val FEATURE_PQ2 = "pq2"
        /**
         * ... and of SecretSpace Server 5.0, which takes only post-quantum wrapped
         * keys, each with its ML-DSA signature (DESIGN-PQC.md §14). This version
         * writes nothing else, so it needs that server ([MIN_SERVER]).
         */
        const val FEATURE_PQ_ONLY = "pq-only"
        /**
         * ... and of SecretSpace Server 6.0, where a login is signed for the server
         * it is made to (DESIGN-SEC-6.0.md). This version logs in no other way.
         */
        const val FEATURE_LOGIN_SIG = "login-sig"
        /** What this version needs of a server; one without is too old. */
        private val NEEDED = listOf(FEATURE_FORMAT_2, FEATURE_PQ_ONLY, FEATURE_LOGIN_SIG)
        /** This version syncs with nothing older (the README's Compatibility table says the same; a test checks). */
        const val MIN_SERVER = "6.0.0"
        const val CLIENT_HEADER = "X-SecretSpace-Client"
        /** Calls that are not made with the session (or that end it): a 401 on them is an answer, not an expired login. */
        val NO_RELOGIN = listOf("/v2/login", "/v2/logout", "/v2/prelogin/", "/v2/recovery", "/v2/challenge")

        /** A one-time number as a server gives it out (base64). */
        private val NONCE = Regex("[A-Za-z0-9+/]{16,200}={0,2}")

        /**
         * The most this app reads of one reply, so that no server can fill its
         * memory. A vault: what a server takes for one (8 MiB) with base64 and
         * JSON around it. Everything else is far smaller.
         */
        const val MAX_REPLY = 4 * 1024 * 1024
        const val MAX_VAULT_REPLY = 8 * 1024 * 1024 * 4 / 3 + 64 * 1024
        private val VAULT_PATH = Regex("/v2/vaults/[^/]+")

        /** How many bytes the reply to this call may have. */
        internal fun replyLimit(method: String, path: String): Int =
            if (method == "GET" && VAULT_PATH.matches(path.substringBefore('?'))) MAX_VAULT_REPLY else MAX_REPLY

        /** All of ``stream``, never past ``limit``: what the reply says about its own length is not believed. */
        internal fun readReply(stream: InputStream, limit: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val part = ByteArray(64 * 1024)
            while (true) {
                val n = stream.read(part, 0, minOf(part.size, limit + 1 - out.size()))
                if (n < 0) return out.toByteArray()
                out.write(part, 0, n)
                if (out.size() > limit) throw SyncError("The server's answer is far larger than it can be. It was " +
                    "not read, and nothing was changed.")
            }
        }

        const val REDIRECTED = "The server sent this app on to another address. SecretSpace does not follow, so that " +
            "your login goes to no other server. If the server has moved, enter its new address in Settings → Sync server."

        /** A server that is not there is known after this, not after the time an answer may take. */
        const val CONNECT_MS = 10_000

        /** What an exchange that broke off means for the user. A refused certificate is said only when it is one. */
        internal fun failure(url: String, e: IOException): SyncError {
            val causes = generateSequence<Throwable>(e) { it.cause }.take(10).toList()
            return when {
                causes.any { it is CertificateException || it is CertPathValidatorException || it is SSLPeerUnverifiedException } ->
                    SyncError("The server's certificate was rejected (${e.message}). If it is self-signed, " +
                        "give this device the server's certificate file.")
                causes.any { it is SocketException || it is UnknownHostException || it is SocketTimeoutException ||
                    it is EOFException } -> ServerUnreachable(url, e.message ?: e.javaClass.simpleName)
                e is SSLException -> SyncError("No secure connection to the server (${e.message}). Check the address " +
                    "and the port, then try again.")
                else -> SyncError("Unexpected reply from the server: ${e.message}")
            }
        }

        /**
         * An address as a signature names it (6.0, the PC's origin_of):
         * scheme://host:port, small letters, always with the port, IPv6 in [ ],
         * a name with other letters in its xn-- form, and nothing after it. Read
         * from the address the way the connection reads it ([exchange]).
         */
        fun originOf(url: String): String {
            try {
                val there = URI(url.trim()).toURL()
                val scheme = there.protocol.lowercase()
                var host = there.host.lowercase()
                if (':' in host) host = "[" + host.removePrefix("[").removeSuffix("]") + "]"
                else if (host.any { it.code > 127 }) host = IDN.toASCII(host).lowercase()
                val port = if (there.port >= 0) there.port else there.defaultPort
                if ((scheme == "https" || scheme == "http") && host.isNotEmpty() && port in 0..65535) {
                    return "$scheme://$host:$port"
                }
            } catch (e: Exception) {
                // not an address: said below
            }
            throw SyncError("The server's address is not valid. It looks like https://name:port or https://10.0.0.5:port.")
        }

        /**
         * The SHA-256 (hex) of the certificate the other end of this very
         * connection showed; "-" for one without TLS. Only once it is connected.
         */
        internal fun certificateOf(connection: HttpURLConnection): String {
            if (connection !is HttpsURLConnection) return NO_CERTIFICATE
            val shown = connection.serverCertificates?.firstOrNull()
                ?: throw SyncError("The server showed no certificate. Nothing was sent.")
            return ac.sha256(shown.encoded).toHex()
        }

        private const val NO_CERTIFICATE = "-"

        fun quote(name: String): String = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
    }

    val url: String = url.trimEnd('/')
    var token: String = ""
    var version: String = ""
        private set
    private var features: List<String>? = null
    private var mayContact = false
    /**
     * Set by AccountSync.loggedIn: logs this session in again. A call the
     * server answers 401 (the session expired, or another device ended it)
     * runs it once and is sent again, so a long sync does not fail half-way
     * (5.1.4, the PC's 5.1.3).
     */
    var relogin: (() -> Unit)? = null
    /**
     * Member lists asked for in this session ([membersOnce]): one sync asks the
     * server once per vault. Gone with the session; any change to a vault's
     * members or key drops that vault's.
     */
    internal val membersKept = mutableMapOf<String, JsonObject>()
    /**
     * What /v2/me said about each vault in this session ([listed]): a sync asks
     * /v2/me once, and a vault whose revision there is the one this phone last
     * agreed with is not downloaded again (VaultSync). Gone with the session;
     * anything sent about a vault drops its entry.
     */
    internal val listedKept = mutableMapOf<String, JsonObject>()

    init {
        if (this.url.isEmpty()) throw SyncError("No server address configured.")
    }

    private val tls: SSLContext? by lazy {
        if (!this.url.startsWith("https://", ignoreCase = true) || caFile.isEmpty()) return@lazy null
        // A private server has a self-signed certificate: trust exactly that one.
        val certs = try {
            File(caFile).inputStream().use { CertificateFactory.getInstance("X.509").generateCertificates(it) }
        } catch (e: Exception) {
            throw SyncError("The server's certificate file cannot be read ($caFile).")
        }
        val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            certs.forEachIndexed { i, cert -> setCertificateEntry("server$i", cert) }
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
        SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
    }

    /**
     * One socket factory for every call of this server object: kept
     * connections are only reused for the same factory (5.1.4), so a sync
     * makes its calls over one connection where the server keeps it open
     * (servers 5.1.7 and later).
     */
    private val socketFactory: SSLSocketFactory? by lazy { tls?.socketFactory }

    /**
     * One call, with the session: what it changes drops what this session kept
     * about that vault, and a 401 on a session that ended half-way logs in
     * again once ([relogin]) and sends the call again. A second 401 is an
     * answer. ``signed`` stands in for ``body`` where the body is signed for the
     * connection it goes over. Open, so a test can see what is sent.
     */
    internal open fun request(method: String, path: String, body: JsonElement? = null,
                         headers: Map<String, String> = emptyMap(), signed: SignedBody? = null): JsonObject {
        if (method != "GET" && path.startsWith("/v2/vaults/")) {
            val vaultId = path.split("/").getOrElse(3) { "" }
            // Whatever changes a vault's members or key makes a member list
            // asked for before it stale (a new blob does not) ...
            if (!(method == "PUT" && path == "/v2/vaults/$vaultId")) membersKept.remove(vaultId)
            // ... and its revision, key or members as /v2/me listed them: the
            // next sync of it downloads.
            listedKept.remove(vaultId)
        }
        try {
            return exchange(method, path, body, headers, signed)
        } catch (e: LoginFailed) {
            val again = relogin
            if (again == null || token.isEmpty() || NO_RELOGIN.any { path.startsWith(it) } ||
                (method == "POST" && path == "/v2/accounts")
            ) throw e
            // The session is gone: log in once more, then send the call again.
            relogin = null
            try {
                again()
            } finally {
                relogin = again
            }
        }
        return exchange(method, path, body, headers, signed)
    }

    /** One HTTP exchange. Answers are JSON objects. */
    internal open fun exchange(method: String, path: String, body: JsonElement? = null,
                               headers: Map<String, String> = emptyMap(), signed: SignedBody? = null): JsonObject {
        if (!mayContact) {
            beforeContact?.invoke(url)
            mayContact = true
        }
        val connection = try {
            URI(url + path).toURL().openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw SyncError("That is not a server address: $url")
        }
        var finished = false
        try {
            if (connection is HttpsURLConnection) socketFactory?.let { connection.sslSocketFactory = it }
            connection.requestMethod = method
            connection.connectTimeout = minOf(timeoutMs, CONNECT_MS)
            connection.readTimeout = timeoutMs
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty(CLIENT_HEADER, "${AppVersion.PLATFORM}/${AppVersion.VERSION}")
            headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
            if (signed != null) sendSigned(connection, signed)
            else if (body != null) bytesOf(body).let { raw -> openBody(connection, raw.size).use { it.write(raw) } }
            val status = connection.responseCode
            if (status in 300..399) throw SyncError(REDIRECTED)      // no SecretSpace server sends one
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            val text = stream?.use { readReply(it, replyLimit(method, path)).toString(Charsets.UTF_8) } ?: ""
            // The answer was read to its end and closed: the connection goes
            // back to the pool for the next call, not shut (5.1.4).
            finished = true
            if (status >= 400) throw httpError(status, text)
            return try {
                Json.parseToJsonElement(text) as? JsonObject
            } catch (e: Exception) {
                null
            } ?: throw SyncError("Unexpected reply from the server.")
        } catch (e: IOException) {
            throw failure(url, e)
        } finally {
            // Only a call that broke off shuts its connection: one read to its
            // end is kept for the next call.
            if (!finished) connection.disconnect()
        }
    }

    private fun bytesOf(body: JsonElement) = body.toString().toByteArray(Charsets.UTF_8)

    /**
     * Connects, sends the head and gives the stream for a body of ``size``
     * bytes. The fixed length matters: such a body is streamed, not kept, so
     * HttpURLConnection cannot send it a second time by itself.
     */
    private fun openBody(connection: HttpURLConnection, size: Int): OutputStream {
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setFixedLengthStreamingMode(size)
        return connection.outputStream
    }

    /**
     * A body that is signed for the connection it goes over. The order is what
     * makes it safe: first the stream, because until the head is sent
     * HttpURLConnection may still replace a kept connection that turns out to
     * be broken; only then the certificate of the connection that stream
     * belongs to, and the body for it. From there on it is this connection or
     * none: a streamed body is never sent again ([openBody]), and what breaks
     * off is an error here. (LoginConnectionTest shows both halves.)
     */
    private fun sendSigned(connection: HttpURLConnection, signed: SignedBody) {
        val anyOne = if (connection is HttpsURLConnection) "0".repeat(64) else NO_CERTIFICATE
        val size = bytesOf(signed(anyOne)).size
        openBody(connection, size).use { stream ->
            val raw = bytesOf(signed(certificateOf(connection)))
            check(raw.size == size) { "a signed body changed its length" }
            stream.write(raw)
        }
    }

    private fun httpError(status: Int, text: String): SyncError {
        val message = try {
            (Json.parseToJsonElement(text) as? JsonObject)?.text("error") ?: ""
        } catch (e: Exception) {
            ""
        }
        return when (status) {
            401 -> LoginFailed(message.ifEmpty { "The server did not accept the login." })
            429 -> TooManyLogins(message.ifEmpty { "Too many logins at once. Wait a minute, then try again." })
            412 -> SignAgain(message.ifEmpty { "The login took too long. Try again." })
            409, 428 -> Conflict409(message.ifEmpty { "The vault changed on the server." })
            else -> SyncError(message.ifEmpty { "Server error $status." })
        }
    }

    // -- calls -----------------------------------------------------------------
    open fun health(): JsonObject = request("GET", "/health")

    fun checkApi() {
        val health = health()
        features = (health["features"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList()
        version = (health.text("version") ?: "").take(32)
        val needed = health.obj("min_client")?.text(AppVersion.PLATFORM)
        if (Disk.older(AppVersion.VERSION, needed)) throw SyncError(
            "This server needs SecretSpace $needed or newer on this device. Update SecretSpace, " +
                "then sync again. Nothing was changed.",
        )
        val apis = (health["api"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content?.toIntOrNull() }
            ?: listOf(1)
        if (API_VERSION !in apis || !features!!.containsAll(NEEDED)) throw SyncError(
            "This server is too old for this SecretSpace: it needs SecretSpace Server $MIN_SERVER or newer. " +
                "Update the server, then sync again. Nothing was changed.",
        )
    }

    private fun has(feature: String): Boolean {
        if (features == null) {
            features = (health()["features"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList()
        }
        return feature in features!!
    }

    fun hasVaults() = has(FEATURE_VAULTS)
    fun hasSharing() = has(FEATURE_SHARING)
    fun hasRecovery() = has(FEATURE_RECOVERY)
    fun hasSignedKeys() = has(FEATURE_SIGNED_KEYS)
    fun hasPq() = has(FEATURE_PQ)
    fun hasPq2() = has(FEATURE_PQ2)

    private fun obj(vararg pairs: Pair<String, String>) =
        JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) })

    fun prelogin(username: String) = request("GET", "/v2/prelogin/" + quote(username))

    // -- logging in (6.0) -------------------------------------------------------
    /** A one-time number for one signature. */
    open fun challenge(): String = request("GET", "/v2/challenge").text("nonce")?.takeIf { NONCE.matches(it) }
        ?: throw SyncError("The server's answer to the login cannot be used. Nothing was changed.")

    /**
     * A request with a signature that is good once and for this server only:
     * ``sign`` (message -> base64) signs [AccountCrypto.loginMessage]. The
     * certificate in it is the one of the very connection the request goes
     * over, as this phone sees it ([sendSigned]). A number that was refused is
     * replaced once.
     */
    private fun signed(method: String, path: String, what: String, username: String, extra: String,
                       body: Map<String, String>, sign: (ByteArray) -> String): JsonObject {
        val origin = originOf(url)
        fun once(): JsonObject {
            val nonce = challenge()
            return request(method, path) { certificate ->
                JsonObject((body + mapOf("nonce" to nonce, "certificate" to certificate, "origin" to origin,
                    "signature" to sign(ac.loginMessage(what, username, nonce, certificate, origin, extra))))
                    .mapValues { JsonPrimitive(it.value) })
            }
        }
        return try {
            once()
        } catch (e: SignAgain) {
            once()
        }
    }

    /**
     * Open a session. True when the server says it does not have this login's
     * public key ("enrol": an account from before 6.0): the session can then
     * only hand it in ([putLoginKey]).
     */
    fun login(username: String, loginKey: ByteArray, loginSeed: ByteArray): Boolean {
        val reply = signed("POST", "/v2/login", ac.LOGIN, username, "-",
            mapOf("username" to username, "login_key" to ac.b64(loginKey))) { ac.signLogin(loginSeed, it) }
        token = reply.text("session") ?: throw SyncError("Unexpected reply from the server.")
        membersKept.clear()
        listedKept.clear()
        return reply.flag("enrol")
    }

    /** A request that says how the account logs in from now on, with its signing key (in ``keyset``) vouching for it. */
    private fun putLogin(path: String, username: String, keyset: Map<String, String>, loginSeed: ByteArray,
                         body: Map<String, String>) {
        val public = ac.loginPublicOf(loginSeed)
        signed("PUT", path, ac.LOGIN_KEY, username, public, body + ("login_public" to public)) { ac.sign(keyset, it) }
    }

    /**
     * The login's public key, for an account that has none there. Set once
     * (409 for another one). The account's signing key comes along: an account
     * that never synced since 3.0 has none there either.
     */
    open fun putLoginKey(username: String, keyset: Map<String, String>, loginSeed: ByteArray) =
        putLogin("/v2/me/login-key", username, keyset, loginSeed,
            mapOf("signing_key" to ac.b64(ac.signingKeyOf(keyset))))

    fun logout() {
        membersKept.clear()
        listedKept.clear()
        if (token.isEmpty()) return
        try {
            request("POST", "/v2/logout", JsonObject(emptyMap()))
        } catch (e: SyncError) {
            // the session ends on the server by itself
        }
        token = ""
    }

    open fun me(): JsonObject {
        val reply = request("GET", "/v2/me")
        listedKept.clear()
        for (v in (reply["vaults"] as? JsonArray).orEmpty()) {
            val o = v as? JsonObject ?: continue
            val id = o.text("id")
            if (!id.isNullOrEmpty()) listedKept[id] = o
        }
        return reply
    }

    /** The vault as /v2/me listed it in this session, or null (not asked, or something about it was sent since). */
    open fun listed(vaultId: String): JsonObject? = listedKept[vaultId]

    /** ``keyset`` is what ``sealedKeyset`` holds, open. */
    fun putKeyset(username: String, keyset: Map<String, String>, loginKey: ByteArray, loginSeed: ByteArray,
                  sealedKeyset: String) =
        putLogin("/v2/me/keyset", username, keyset, loginSeed,
            mapOf("login_key" to ac.b64(loginKey), "keyset" to sealedKeyset))

    fun putSigningKey(signingKey: String) {
        request("PUT", "/v2/me/signing-key", obj("signing_key" to signingKey))
    }

    /**
     * The account's post-quantum public keys and their two signatures
     * (AccountCrypto.signPqKeys). Set once; the server refuses a replacement (409).
     */
    open fun putPqKeys(fields: Map<String, String>) {
        request("PUT", "/v2/me/pq-keys", JsonObject(listOf("mlkem_public", "mldsa_public", "pq_sig", "pq_sig_mldsa")
            .associateWith { JsonPrimitive(fields.getValue(it)) }))
    }

    fun putRecoveryProof(proof: ByteArray) {
        request("PUT", "/v2/me/recovery-proof", obj("recovery_proof" to ac.b64(proof)))
    }

    /** The account's recovery copy: it opens only with the 12 words. */
    fun recoveryCopy(username: String) = request("GET", "/v2/recovery/" + quote(username))

    /**
     * The same keys under a new password and phrase, proven with the recovery
     * proof and a signature by the account's signing key. ``body`` holds the
     * account under them; ``keyset`` is the open one.
     */
    fun recover(username: String, keyset: Map<String, String>, loginSeed: ByteArray, body: Map<String, String>): JsonObject {
        val public = ac.loginPublicOf(loginSeed)
        return signed("POST", "/v2/recovery", ac.RECOVER, username,
            ac.recoverExtra(public, body.getValue("keyset"), body.getValue("recovery")),
            body + mapOf("username" to username, "login_public" to public)) { ac.sign(keyset, it) }
    }

    /** A new recovery copy with the account's signature on it (a server before 5.4 does not keep the signature). */
    fun putRecovery(sealedRecovery: String, signature: String) {
        request("PUT", "/v2/me/recovery", obj("recovery" to sealedRecovery, "recovery_sig" to signature))
    }

    open fun publicKeys(username: String) = request("GET", "/v2/accounts/" + quote(username) + "/public-key")

    open fun members(vaultId: String) = request("GET", "/v2/vaults/$vaultId/members")

    /**
     * [members], asked once per session: one sync's back-fill and its upgrade
     * check share it. Never kept past the session (logout), so each sync --
     * and the membership check after every unlock -- asks the server again.
     */
    fun membersOnce(vaultId: String): JsonObject = membersKept[vaultId] ?: members(vaultId).also { membersKept[vaultId] = it }

    fun putKeySig(vaultId: String, keySig: String, keySigPq: String = "") {
        val body = linkedMapOf("key_sig" to keySig)
        if (keySigPq.isNotEmpty()) body["key_sig_pq"] = keySigPq
        request("PUT", "/v2/vaults/$vaultId/key-sig", obj(*body.toList().toTypedArray()))
    }

    /**
     * Add the ML-DSA signature to ``member``'s wrapped key, which this account
     * signed with Ed25519 before (step 2a back-fill). Set once.
     */
    fun putKeySigPq(vaultId: String, member: String, keySigPq: String) {
        request("POST", "/v2/vaults/$vaultId/key-sig-pq", obj("member" to member, "key_sig_pq" to keySigPq))
    }

    fun createVault(vaultId: String, sealedName: String, wrappedKey: String, keySig: String = "",
                    keySigPq: String = ""): JsonObject {
        val body = linkedMapOf("id" to vaultId, "name" to sealedName, "wrapped_key" to wrappedKey, "key_sig" to keySig)
        if (keySigPq.isNotEmpty()) body["key_sig_pq"] = keySigPq
        return request("POST", "/v2/vaults", obj(*body.toList().toTypedArray()))
    }

    fun renameVault(vaultId: String, sealedName: String) =
        request("PUT", "/v2/vaults/$vaultId/name", obj("name" to sealedName))

    /** Add a member or change their role; a new member comes with their wrapped key and its signature. */
    fun putMember(vaultId: String, username: String, role: String, wrappedKey: String? = null,
                  keySig: String? = null, keySigPq: String? = null): JsonObject {
        val body = linkedMapOf<String, JsonElement>("role" to JsonPrimitive(role))
        if (!wrappedKey.isNullOrEmpty()) body["wrapped_key"] = JsonPrimitive(wrappedKey)
        if (!keySig.isNullOrEmpty()) body["key_sig"] = JsonPrimitive(keySig)
        if (!keySigPq.isNullOrEmpty()) body["key_sig_pq"] = JsonPrimitive(keySigPq)
        return request("PUT", "/v2/vaults/$vaultId/members/" + quote(username), JsonObject(body))
    }

    /** A new key for the vault: every staying member's copy, the name and the vault under it, in one step. */
    fun rotate(vaultId: String, body: JsonObject): JsonObject = request("POST", "/v2/vaults/$vaultId/rotate", body)

    /** What the server itself recorded about the vault (uploads, members, keys), for its owners. */
    fun vaultLog(vaultId: String): List<JsonObject> =
        (request("GET", "/v2/vaults/$vaultId/log")["lines"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    /** The owner deletes the vault for every member. */
    fun deleteVault(vaultId: String) {
        request("DELETE", "/v2/vaults/$vaultId")
    }

    /** A member leaves (or an owner takes ``username`` out without a new key: not used by the app). */
    fun leaveVault(vaultId: String, username: String) {
        request("DELETE", "/v2/vaults/$vaultId/members/" + quote(username))
    }

    class Stored(val blob: String?, val revision: Int)

    fun getVault(vaultId: String): Stored {
        val reply = request("GET", "/v2/vaults/$vaultId")
        return Stored(reply.text("blob")?.takeIf { it.isNotEmpty() }, reply.int("revision") ?: 0)
    }

    /** A new revision unless the server moved past ``revision`` (Conflict409). */
    fun putVault(vaultId: String, blob: String, revision: Int): Int {
        val reply = request("PUT", "/v2/vaults/$vaultId", obj("blob" to blob), mapOf("If-Match" to "$revision"))
        return reply.int("revision") ?: (revision + 1)
    }
}

/** What a sync base records: the server and revision it was agreed at. */
fun baseOrigin(url: String, revision: Int): Obj = linkedMapOf("url" to url.trimEnd('/'), "revision" to revision.toLong())
