package secretspace.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Autofill's suggestions: the entries of the site or app a login form is on. */
class MatchingTest {
    private fun entry(site: String, url: String = "") = linkedMapOf<String, Any?>("site" to site, "url" to url)

    @Test fun hostsAreReadAsTheBrowserShowsThem() {
        assertEquals("bank.example", Matching.hostOf("https://www.Bank.example/login?x=1"))
        assertEquals("bank.example", Matching.hostOf("bank.example/login"))
        assertEquals("10.10.10.3", Matching.hostOf("https://10.10.10.3:59872"))
        assertNull(Matching.hostOf(""))
        assertNull(Matching.hostOf("   "))
        assertNull(Matching.hostOf(null))
    }

    @Test fun aSiteMatchesItsOwnEntriesOnly() {
        val bank = entry("Bank", "https://bank.example")
        assertTrue(Matching.matches(bank, "bank.example", "com.android.chrome"))
        assertTrue(Matching.matches(bank, "www.bank.example", "com.android.chrome"))
        assertTrue(Matching.matches(bank, "login.bank.example", "com.android.chrome"))
        assertTrue(Matching.matches(entry("Bank", "https://login.bank.example"), "bank.example", ""))
        assertFalse(Matching.matches(bank, "bank.example.evil.test", "com.android.chrome"), "not a lookalike")
        assertFalse(Matching.matches(bank, "notbank.example", "com.android.chrome"))
        assertFalse(Matching.matches(entry("bank.example"), "bank.example", ""), "a site needs the web address")
    }

    @Test fun anIpAddressMatchesOnlyItself() {
        assertTrue(Matching.matches(entry("Server", "https://10.10.10.3"), "10.10.10.3", "com.android.chrome"))
        assertTrue(Matching.matches(entry("Server", "10.10.10.3:59872"), "10.10.10.3", "com.android.chrome"))
        assertFalse(Matching.matches(entry("Server", "https://10.3"), "10.10.10.3", "com.android.chrome"),
            "an IP address is not a subdomain")
        assertFalse(Matching.matches(entry("Server", "https://10.10.10.3"), "110.10.10.3", "com.android.chrome"),
            "another IP address")
        assertFalse(Matching.matches(entry("Server", "https://10.10.10.3"), "10.3", "com.android.chrome"))
        assertTrue(Matching.matches(entry("Router", "https://[fe80::1]"), "fe80::1", "com.android.chrome"))
    }

    @Test fun anSshSftpOrRdpEntryIsNeverOffered() {
        val chrome = "com.android.chrome"
        assertFalse(Matching.matches(entry("Server", "ssh://192.168.222.133"), "192.168.222.133", chrome),
            "an ssh address is not a web page, on the same IP neither")
        assertFalse(Matching.matches(entry("Host", "ssh://user@host.example:2222"), "host.example", chrome))
        assertFalse(Matching.matches(entry("Server", "SSH://192.168.222.133"), "192.168.222.133", chrome),
            "the scheme in capitals is still ssh")
        assertFalse(Matching.matches(entry("Files", "sftp://files.example/home/me"), "files.example", chrome))
        assertFalse(Matching.matches(entry("Files", "sftp://files.example"), "www.files.example", chrome))
        assertFalse(Matching.matches(entry("Desktop", "rdp://10.0.0.5"), "10.0.0.5", chrome))
        assertFalse(Matching.matches(entry("Files", "ftp://files.example"), "files.example", chrome),
            "only http(s) or no scheme counts")
        assertFalse(Matching.matches(entry("Termius", "ssh://termius.example"), null, "com.server.auditor.ssh.client"),
            "nor for an app")
        assertFalse(Matching.matches(entry("Netflix", "rdp://10.0.0.5"), null, "com.netflix.mediaclient"))
        assertTrue(Matching.matches(entry("Server", "192.168.222.133"), "192.168.222.133", chrome), "a bare IP is a web address")
        assertTrue(Matching.isWebAddress("HTTP://bank.example"))
        assertTrue(Matching.isWebAddress(""))
        assertFalse(Matching.isWebAddress(" rdp://10.0.0.5"))
    }

    @Test fun anAppMatchesByTheWordsOfItsPackage() {
        assertTrue(Matching.matches(entry("Netflix"), null, "com.netflix.mediaclient"))
        assertTrue(Matching.matches(entry("ProtonMail"), null, "ch.protonmail.android"))
        assertFalse(Matching.matches(entry("Bank"), null, "com.netflix.mediaclient"))
        assertFalse(Matching.matches(entry("Android"), null, "com.android.settings"), "common words do not count")
    }
}
