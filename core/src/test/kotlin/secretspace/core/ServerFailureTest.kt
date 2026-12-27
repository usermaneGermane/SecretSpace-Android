package secretspace.core

import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

/** An exchange that broke off, in words (SEC-63): not reached, a refused certificate and the rest are told apart. */
class ServerFailureTest {
    private val url = "https://10.0.0.5:59872"
    private fun of(e: IOException) = AccountServer.failure(url, e)

    @Test fun noServerThereOrTheConnectionBrokeOff() {
        for (e in listOf(ConnectException("refused"), NoRouteToHostException("no route"), UnknownHostException("nas"),
            SocketTimeoutException("timed out"), SocketException("Connection reset"),
            IOException("unexpected end of stream", EOFException("not found")),
            SSLException("Read error", SocketException("Software caused connection abort")))) {
            val said = assertIs<ServerUnreachable>(of(e), "$e")
            assertEquals(url, said.url)
            assertEquals(e.message, said.detail)
            assertFalse(e.message!! in said.message!!, "the technical part is not in the sentence")
        }
    }

    @Test fun onlyARefusedCertificateIsCalledOne() {
        val refused = SSLHandshakeException("x").apply { initCause(CertificateException("no trust anchor")) }
        assertContains(of(refused).message!!, "certificate was rejected")
        assertContains(of(SSLPeerUnverifiedException("Hostname not verified")).message!!, "certificate was rejected")
        assertContains(of(SSLException("Unable to parse TLS packet header")).message!!, "No secure connection")
        assertContains(of(IOException("odd")).message!!, "Unexpected reply")
    }
}
