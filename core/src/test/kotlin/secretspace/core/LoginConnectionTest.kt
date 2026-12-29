package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import secretspace.core.Disk.text
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Collections
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import secretspace.core.AccountCrypto as ac

/**
 * A signed login goes over the connection it was signed for, or nowhere
 * (AccountServer.sendSigned). HttpURLConnection keeps connections and, when a
 * kept one turns out to be broken, may open another by itself and send the
 * request again -- to whoever answers there now. The server here breaks its
 * connections at every point of a request, and every new connection shows
 * another certificate, which the app trusts as well. (This is the JDK's
 * HttpURLConnection. Android has another one: the same was tried with it, on
 * Android 8.0 and 17, for 6.0.0.)
 */
class LoginConnectionTest {
    /** Where a connection ends, once its [Conn.answers] requests are answered. */
    private enum class End { STAYS, CLOSED, RESET, AFTER_HEAD, AFTER_BODY }
    private class Conn(val certificate: Int, val answers: Int = Int.MAX_VALUE, val end: End = End.STAYS)
    private class Got(val certificate: Int, val line: String, val body: String?)

    private companion object {
        const val PASS = "lab-only"
        const val NONCE = "QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVphYmNkZWY="

        /** Two certificates for 127.0.0.1, each its own issuer (made with the JDK's keytool). */
        val stores: List<KeyStore> by lazy {
            val folder = Files.createTempDirectory("certs").toFile()
            (0..1).map { n ->
                val file = File(folder, "$n.p12")
                val tool = ProcessBuilder(File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "s",
                    "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=server $n", "-ext", "san=ip:127.0.0.1",
                    "-ext", "bc=ca:true", "-validity", "30", "-storetype", "PKCS12", "-keystore", file.path, "-storepass", PASS)
                    .redirectErrorStream(true).start()
                val said = tool.inputStream.readBytes().toString(Charsets.UTF_8)
                check(tool.waitFor(60, TimeUnit.SECONDS) && tool.exitValue() == 0) { said }
                KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASS.toCharArray()) } }
            }
        }
        val certificates by lazy { stores.map { it.getCertificate("s") as X509Certificate } }
        /** What the app must sign for each. */
        val shown by lazy { certificates.map { ac.sha256(it.encoded).toHex() } }
        /** Both, in one file: the app trusts either. */
        val trusted: String by lazy {
            Files.createTempFile("both", ".crt").toFile().apply {
                writeText(certificates.joinToString("") { "-----BEGIN CERTIFICATE-----\n" +
                    Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(it.encoded) + "\n-----END CERTIFICATE-----\n" })
            }.path
        }
        val contexts by lazy {
            stores.map { store ->
                val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, PASS.toCharArray()) }
                SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
            }
        }
    }

    /** Each connection as [plan] says, the last one for all that follow. */
    private class Swapping(val plan: List<Conn>) {
        val got: MutableList<Got> = Collections.synchronizedList(mutableListOf())
        private val listening = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val url = "https://127.0.0.1:${listening.localPort}"
        private val open = Collections.synchronizedList(mutableListOf<Socket>())

        init {
            thread(isDaemon = true) {
                var n = 0
                while (true) {
                    val raw = try { listening.accept() } catch (e: Exception) { break }
                    open += raw
                    val conn = plan[minOf(n++, plan.size - 1)]
                    thread(isDaemon = true) { try { serve(raw, conn) } catch (e: Exception) { raw.close() } }
                }
            }
        }

        private fun serve(raw: Socket, conn: Conn) {
            val tls = contexts[conn.certificate].socketFactory.createSocket(raw, null, raw.port, true) as SSLSocket
            tls.useClientMode = false
            val from = tls.inputStream
            var answered = 0
            while (true) {
                if (answered == conn.answers) when (conn.end) {
                    End.CLOSED -> return tls.close()
                    End.RESET -> { raw.setSoLinger(true, 0); return raw.close() }
                    else -> Unit
                }
                val head = head(from) ?: return tls.close()
                if (answered == conn.answers && conn.end == End.AFTER_HEAD) {
                    got += Got(conn.certificate, head[0], null)
                    raw.setSoLinger(true, 0)
                    return raw.close()
                }
                val size = head.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
                val body = from.readNBytes(size)
                got += Got(conn.certificate, head[0], if (body.isEmpty()) null else body.toString(Charsets.UTF_8))
                if (answered == conn.answers && conn.end == End.AFTER_BODY) return tls.close()
                val reply = """{"nonce": "$NONCE", "session": "s"}""".toByteArray()
                tls.outputStream.write("HTTP/1.1 200 OK\r\nContent-Length: ${reply.size}\r\n\r\n".toByteArray() + reply)
                tls.outputStream.flush()
                answered++
            }
        }

        private fun head(from: InputStream): List<String>? {
            val text = StringBuilder()
            while (!text.endsWith("\r\n\r\n")) text.append(from.read().also { if (it < 0) return null }.toChar())
            return text.trim().split("\r\n")
        }

        /** The requests that carry a signature, as (certificate of the connection, body). */
        val signed get() = got.toList().filter { "/v2/challenge" !in it.line }

        fun stop() {
            listening.close()
            open.toList().forEach { it.close() }
        }
    }

    private val servers = mutableListOf<Swapping>()
    private fun server(vararg plan: Conn) = Swapping(plan.toList()).also { servers += it }
    @AfterTest fun stop() = servers.forEach { it.stop() }

    private val key = ByteArray(32) { 1 }
    private val seed = ByteArray(32) { 2 }
    private val keyset = ac.newKeyset()

    /** Whatever arrived names the certificate of the connection it arrived over, and is signed so. */
    private fun assertBound(s: Swapping) {
        for (g in s.signed) {
            val body = Json.parseToJsonElement(g.body ?: continue).jsonObject
            assertEquals(shown[g.certificate], body.text("certificate"), "sent over a connection it was not signed for")
            assertEquals(s.url, body.text("origin"))
            val message = ac.loginMessage(if ("/v2/login" in g.line) ac.LOGIN else ac.LOGIN_KEY, "alice", NONCE,
                shown[g.certificate], s.url, if ("/v2/login" in g.line) "-" else ac.loginPublicOf(seed))
            val signer = if ("/v2/login" in g.line) ac.unb64(ac.loginPublicOf(seed), "x") else ac.signingKeyOf(keyset)
            assertTrue(ac.verify(signer, message, body.text("signature")!!))
        }
    }

    private val calls = mapOf<String, (AccountServer) -> Unit>(
        "login" to { it.login("alice", key, seed) },
        "login key" to { it.putLoginKey("alice", keyset, seed) },
        "new password" to { it.putKeyset("alice", keyset, key, seed, "sealed") })

    // ------------------------------------------------------------------ the app
    @Test fun aLoginNamesTheCertificateOfItsConnection() {
        for ((what, call) in calls) for (n in 0..1) {
            val s = server(Conn(n))
            call(AccountServer(s.url, trusted))
            assertEquals(1, s.signed.size, what)
            assertEquals(shown[n], Json.parseToJsonElement(s.signed.single().body!!).jsonObject.text("certificate"))
            assertBound(s)
        }
    }

    @Test fun aConnectionThatIsGoneAfterTheNumberIsMadeAgainAndSignedAnew() {
        // the server says that it closes, so the next request goes over a new connection: signed for that one
        val s = server(Conn(0, 1, End.CLOSED), Conn(1))
        val app = AccountServer(s.url, trusted)
        app.challenge()
        Thread.sleep(200)
        app.login("alice", key, seed)
        assertEquals(1, s.signed.single().certificate)
        assertBound(s)
        // and back on the first certificate: never the one seen before
        val back = server(Conn(1, 1, End.CLOSED), Conn(0))
        AccountServer(back.url, trusted).also { it.challenge(); Thread.sleep(200); it.login("alice", key, seed) }
        assertEquals(0, back.signed.single().certificate)
        assertBound(back)
    }

    @Test fun whereverTheConnectionBreaksNothingGoesToAnotherCertificate() {
        val seen = mutableMapOf<String, Int>()
        for (end in listOf(End.CLOSED, End.RESET, End.AFTER_HEAD, End.AFTER_BODY)) for ((what, call) in calls) repeat(6) { n ->
            val s = server(Conn(0, 1, end), Conn(1))
            val outcome = try {
                call(AccountServer(s.url, trusted))
                "went through"
            } catch (e: ServerUnreachable) {
                "broke off"
            }
            seen.merge("$end: $outcome", 1, Int::plus)
            assertBound(s)
            if (end == End.AFTER_BODY || end == End.AFTER_HEAD) {
                assertEquals("broke off", outcome, "$what $n")
                assertEquals(listOf(0), s.signed.map { it.certificate }, "sent again to another connection ($what)")
            }
            assertTrue(s.signed.count { it.body != null } <= 1, "$end $what $n")
            s.stop()
        }
        println("LoginConnectionTest: $seen")
    }

    // ------------------------------------------------------------------ why: what HttpURLConnection does by itself
    private fun factory(): SSLSocketFactory {
        val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            certificates.forEachIndexed { n, c -> setCertificateEntry("$n", c) }
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
        return SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory
    }

    private fun connect(s: Swapping, factory: SSLSocketFactory, path: String, method: String) =
        (URI(s.url + path).toURL().openConnection() as HttpsURLConnection).apply {
            sslSocketFactory = factory
            requestMethod = method
        }

    /** The obvious way: connect, read the certificate, write a body for it. ``streamed`` as the app sends its bodies. */
    private fun obvious(s: Swapping, streamed: Boolean): String {
        val factory = factory()
        connect(s, factory, "/v2/challenge", "GET").apply { assertEquals(200, responseCode); inputStream.use { it.readBytes() } }
        Thread.sleep(50)
        val c = connect(s, factory, "/v2/me/keyset", "PUT")
        c.doOutput = true
        if (streamed) c.setFixedLengthStreamingMode(64)
        c.connect()
        val certificate = AccountServer.certificateOf(c as HttpURLConnection)
        try {
            c.outputStream.use { it.write(certificate.toByteArray()) }
            c.responseCode
        } catch (e: java.io.IOException) {
            // broke off
        }
        return certificate
    }

    /**
     * The control: without the app's order and streaming, a body made for one
     * certificate does arrive at the other. If this ever fails, the test above
     * no longer shows anything.
     */
    @Test fun withoutTheAppsCareABodyIsSentAgainToAnotherCertificate() {
        val s = server(Conn(0, 1, End.AFTER_BODY), Conn(1))
        val signedFor = obvious(s, streamed = false)
        assertEquals(shown[0], signedFor)
        assertEquals(listOf(0, 1), s.signed.map { it.certificate })
        assertEquals(listOf(signedFor, signedFor), s.signed.map { it.body })
        assertNotEquals(shown[1], signedFor)
    }

    /** Streaming alone is not enough: a connection that breaks before the head is sent is replaced after the certificate was read. */
    @Test fun norIsStreamingAloneEnough() {
        var wrong = 0
        repeat(20) {
            val s = server(Conn(0, 1, End.RESET), Conn(1))
            obvious(s, streamed = true)
            wrong += s.signed.count { it.body == shown[0] && it.certificate == 1 }
            s.stop()
        }
        println("LoginConnectionTest: with the certificate read too early, $wrong of 20 went to another certificate")
        assertTrue(wrong > 0)
    }

    @Test fun aServerWithNeitherCertificateIsRefusedAndGetsNothing() {
        val s = server(Conn(0))
        assertFailsWith<SyncError> { AccountServer(s.url, "").login("alice", key, seed) }
        assertTrue(s.got.isEmpty())
    }
}
