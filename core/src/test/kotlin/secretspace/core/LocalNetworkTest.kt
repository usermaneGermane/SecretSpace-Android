package secretspace.core

import secretspace.core.LocalNetwork.Place
import java.net.InetAddress
import java.net.UnknownHostException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which servers are on the user's own network (Android 17 asks before an app may reach those). */
class LocalNetworkTest {
    @AfterTest fun noHook() { AccountServer.beforeContact = null }

    private fun ip(text: String) = InetAddress.getByName(text)          // literals: nothing is looked up

    @Test fun privateAddressesAreLocal() {
        for (a in listOf("10.0.0.1", "10.10.10.3", "10.255.255.255", "172.16.0.1", "172.31.255.254", "192.168.0.10",
                "169.254.1.1", "100.64.0.1", "100.127.255.254", "fe80::1", "fc00::1", "fd12:3456::1", "::ffff:192.168.1.1"))
            assertTrue(LocalNetwork.isLocal(ip(a)), a)
    }

    @Test fun publicAndLoopbackAddressesAreNot() {
        for (a in listOf("9.255.255.255", "11.0.0.1", "172.15.255.255", "172.32.0.1", "192.167.1.1", "192.169.0.1",
                "169.253.1.1", "100.63.255.255", "100.128.0.1", "1.1.1.1", "2606:4700::1111", "fe00::1",
                "127.0.0.1", "127.8.8.8", "::1"))
            assertFalse(LocalNetwork.isLocal(ip(a)), a)
    }

    @Test fun theHostOfAnAddress() {
        assertEquals("10.10.10.3", LocalNetwork.hostOf(" https://10.10.10.3:59872/ "))
        assertEquals("fd00::1", LocalNetwork.hostOf("https://[fd00::1]:59872"))
        assertEquals("my_nas", LocalNetwork.hostOf("https://my_nas:59872/x"))
        assertEquals("nas.local", LocalNetwork.hostOf("https://nas.local.:59872"))
        for (bad in listOf("", "https://", "10.10.10.3", "not a server")) assertNull(LocalNetwork.hostOf(bad), bad)
    }

    @Test fun whatTheNameResolvesToDecides() {
        fun place(url: String, vararg found: String) = LocalNetwork.placeOf(url) { found.map(::ip) }
        assertEquals(Place.LOCAL, place("https://vault.example.org", "192.168.1.5"))
        assertEquals(Place.ELSEWHERE, place("https://vault.example.org", "93.184.216.34"))
        assertEquals(Place.LOCAL, place("https://vault.example.org", "93.184.216.34", "fd00::5"), "one is enough")
        assertEquals(Place.ELSEWHERE, place("https://localhost:1", "127.0.0.1", "::1"))
        assertEquals(Place.LOCAL, LocalNetwork.placeOf("https://10.0.2.2:59872"))
        assertEquals(Place.ELSEWHERE, LocalNetwork.placeOf("https://127.0.0.1:59872"))
    }

    @Test fun dotLocalIsLocalWithoutAskingAndNoAnswerIsUnknown() {
        assertEquals(Place.LOCAL, LocalNetwork.placeOf("https://NAS.local:59872") { error("not to be looked up") })
        assertEquals(Place.UNKNOWN, LocalNetwork.placeOf("https://nas:59872") { throw UnknownHostException(it) })
        assertEquals(Place.UNKNOWN, LocalNetwork.placeOf("https://nas:59872") { emptyList() })
        assertEquals(Place.ELSEWHERE, LocalNetwork.placeOf("https://") { error("no host") })
    }

    /** Whatever contacts a server passes the check, once per server object, before anything is sent. */
    @Test fun theCheckRunsBeforeTheFirstContactAndStopsIt() {
        java.net.ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { listening ->
            listening.soTimeout = 300
            val url = "http://127.0.0.1:${listening.localPort}"
            var asked = 0
            AccountServer.beforeContact = { assertEquals(url, it); asked++; throw SyncError("not allowed") }
            val server = AccountServer(url, timeoutMs = 500)
            assertEquals("not allowed", assertFailsWith<SyncError> { server.health() }.message)
            assertFailsWith<java.net.SocketTimeoutException>("nothing connected") { listening.accept() }
            AccountServer.beforeContact = { asked++ }
            repeat(2) { assertFailsWith<SyncError> { server.health() } }        // allowed now; this server never answers
            assertEquals(2, asked, "refused, then allowed once")
        }
    }

    @Test fun fiveOneTenIsNewerThanFiveOneNine() {
        assertTrue(UpdateCheck.isNewer("v5.1.10", "5.1.9"))
        assertFalse(UpdateCheck.isNewer("v5.1.9", "5.1.10"))
        assertFalse(Disk.older("5.1.10", "5.1.9"))
        assertTrue(Disk.older("5.1.9", "5.1.10"))
        assertFalse(Disk.older("5.1.10", "5.0.0"))
    }
}
