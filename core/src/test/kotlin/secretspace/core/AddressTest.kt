package secretspace.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An entry's Address (5.1.5, the PC's tests/test_web_address.py): a web
 * address, or an ssh://, sftp:// or rdp:// one, kept for copying, never
 * opened.
 */
class AddressTest {
    private val copyOnly = listOf("ssh://192.168.222.133", "ssh://user@host:2222", "sftp://host/path", "rdp://10.0.0.5",
        "ssh://[fe80::1]:22", "sftp://me@files.example.com:2022/home/me")

    @Test fun sshSftpAndRdpAddressesAreStoredAsTyped() {
        for (typed in copyOnly) {
            assertEquals(typed to "", Weblink.clean(typed), typed)
            assertEquals(typed to "", Weblink.clean("  $typed\t"), typed)
            assertEquals(typed, Weblink.storable(typed), typed)
            assertTrue(Weblink.copyOnly(typed), typed)
        }
    }

    @Test fun theSchemeOfACopyOnlyAddressIsLowerCase() {
        assertEquals("ssh://192.168.222.133" to "", Weblink.clean("SSH://192.168.222.133"))
        assertEquals("sftp://Host/Path" to "", Weblink.clean("Sftp://Host/Path"))
        assertEquals("rdp://10.0.0.5" to "", Weblink.clean("RDP://10.0.0.5"))
    }

    @Test fun aBareHostOrIpIsStillAWebAddress() {
        assertEquals("https://192.168.222.133" to "", Weblink.clean("192.168.222.133"))
        assertEquals("https://192.168.222.133:22" to "", Weblink.clean("192.168.222.133:22"))
        assertEquals("https://github.com/login" to "", Weblink.clean("github.com/login"))
        assertFalse(Weblink.copyOnly("https://192.168.222.133"))
    }

    @Test fun otherSchemesAndHostlessAddressesAreStillRefused() {
        for (typed in listOf("ssh://", "sftp://", "rdp://", "ssh:///nohost", "rdp://:3389", "ssh:192.168.222.133",
                "sftp:host", "rdp:10.0.0.5x", "ssh://two words", "ssh://host:99999", "telnet://10.0.0.5",
                "vnc://10.0.0.5", "smb://server/share", "ftp://example.com", "sftps://host", "ssh+git://host",
                "x-ssh://host", "mailto:root@host", "javascript:alert(1)", "file:///etc/passwd")) {
            assertTrue(Weblink.clean(typed).second.isNotEmpty(), typed)
            assertEquals("", Weblink.storable(typed), typed)
            assertNull(Weblink.openable(typed), typed)
        }
    }

    @Test fun theRefusalNamesEverySchemeTheFieldTakes() {
        val problem = Weblink.clean("javascript:alert(1)").second
        for (scheme in listOf("http://", "https://", "ssh://", "sftp://", "rdp://")) assertTrue(scheme in problem, scheme)
        assertEquals("only http://, https://, ssh://, sftp:// and rdp:// addresses can be saved.", problem)
        assertEquals(problem, Weblink.clean("ftp://example.com").second)
        assertEquals("an address has no spaces.", Weblink.clean("two words.com").second)
        assertEquals("the address has no site or host name in it.", Weblink.clean("ssh://").second)
        // Where the PC's urlsplit raises ValueError (before 5.2.1 the PC did not catch it, so these are not
        // in the lab's list of links): a port that is no number or too big, brackets that are not IPv6.
        for (typed in listOf("ssh:192.168.222.133", "ssh://host:99999", "https://example.com:65536", "https://[nothex]/",
                "https://a[::1]/", "https://[::1/", "https://[::1]x/")) {
            assertEquals("the address cannot be read.", Weblink.clean(typed).second, typed)
        }
        assertEquals("", Weblink.clean("https://example.com:65535").second)
    }

    @Test fun aCopyOnlyAddressIsNeverOpenable() {
        for (address in copyOnly + listOf("SSH://192.168.222.133", " rdp://10.0.0.5 ")) {
            assertNull(Weblink.openable(address), address)
        }
    }

    @Test fun httpAndHttpsStillOpen() {
        assertEquals("https://192.168.222.133", Weblink.openable("https://192.168.222.133"))
        assertEquals("http://router.local", Weblink.openable("http://router.local"))
        assertEquals("https://localhost:8080", Weblink.openable("localhost:8080"))
    }

    @Test fun ipAddressesAreReadAsPythonReadsThem() {
        for (ip in listOf("10.10.10.3", "0.0.0.0", "255.255.255.255", "::1", "fe80::1", "2001:db8::8:800:200c:417a",
                "::ffff:10.0.0.1", "1:2:3:4:5:6:7:8", "[::1]")) assertTrue(Ip.isIp(ip), ip)
        for (not in listOf("10.3", "10.10.10", "256.1.1.1", "01.2.3.4", "bank.example", "1:2:3:4:5:6:7:8:9", "1::2::3",
                ":::", "12345::", "", "10.10.10.3.")) assertFalse(Ip.isIp(not), not)
    }
}
