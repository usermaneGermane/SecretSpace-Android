package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Autofill's suggestions: the entries of the site or app a login form is on. */
class MatchingTest {
    private fun entry(site: String, url: String = "") = linkedMapOf<String, Any?>("site" to site, "url" to url)

    @Test fun hostsAreReadAsTheBrowserShowsThem() {
        assertEquals("www.bank.example", Matching.siteOf("https://www.Bank.example/login?x=1"))
        assertEquals("bank.example", Matching.siteOf("bank.example/login"))
        assertEquals("10.10.10.3", Matching.siteOf("https://10.10.10.3:59872"))
        assertEquals("fe80:0:0:0:0:0:0:1", Matching.siteOf("[fe80::1]"))
        assertEquals("0:0:0:0:0:ffff:a00:1", Matching.siteOf("https://[::ffff:10.0.0.1]/"))
        assertEquals("xn--bcher-kva.example", Matching.siteOf("Bücher.example."))
        for (none in listOf("", "   ", null, "https://", "https://a..b", "https://.a", "https://a b", "https://a%2eb",
            "https://a:x/", "https://" + "a".repeat(64) + ".example", "https://" + "ü".repeat(64) + ".example",
            "https://" + "a.".repeat(130) + "example")) assertNull(Matching.siteOf(none), none)
    }

    /** The same table is in the iPhone app; the PC apps have one of the same shape. */
    @Test fun theTableOfSites() {
        val table = Json.parseToJsonElement(
            javaClass.getResource("/autofill-matching.json")!!.readText(Charsets.UTF_8)).jsonArray.map { it.jsonObject }
        assertTrue(table.size > 80)
        val wrong = table.filter { row ->
            fun s(key: String) = row[key]!!.jsonPrimitive.content
            val scheme = if ("scheme" in row) row["scheme"]!!.jsonPrimitive.contentOrNull else "https"
            Matching.matches(entry("x", s("saved")), s("page"), scheme, "com.android.chrome") != row["match"]!!.jsonPrimitive.boolean
        }
        assertEquals(emptyList(), wrong)
        assertTrue(table.count { "scheme" in it } > 30)
    }

    /**
     * The PC's own cases, its file as it is (tests/fixtures/site_match_cases.json
     * of SecretSpace-Client-Windows): [saved address, page, offered, why]. The
     * page is taken apart as Android does it for an autofill service.
     */
    @Test fun thePcsOwnCases() {
        val cases = Json.parseToJsonElement(
            javaClass.getResource("/pc-site-match-cases.json")!!.readText(Charsets.UTF_8)).jsonObject
        var http = 0
        for (group in listOf("matches", "pc_only", "subdomains", "suffixes", "idn", "odd_hosts")) for (case in cases[group]!!.jsonArray) {
            val (saved, page, offered, why) = case.jsonArray.map { it.jsonPrimitive }
            val address = if (group == "matches") "https://${page.content}/" else page.content
            val scheme = Regex("^([a-z][a-z0-9+.-]*):").find(address)!!.groupValues[1]
            if (scheme == "http") http++
            assertEquals(offered.boolean, Matching.matches(entry("x", saved.content), Matching.siteOf(address), scheme, ""),
                "$group: ${saved.content} on $address: ${why.content}")
        }
        assertTrue(http >= 10)
    }

    @Test fun anUnencryptedPageGetsOnlyEntriesSavedForHttp() {
        val chrome = "com.android.chrome"
        assertFalse(Matching.matches(entry("Bank", "https://bank.example"), "bank.example", "http", chrome))
        assertFalse(Matching.matches(entry("Bank", "bank.example"), "bank.example", "http", chrome), "no scheme counts as https")
        assertTrue(Matching.matches(entry("Router", "http://router.example"), "router.example", "http", chrome))
        assertTrue(Matching.matches(entry("Router", "http://router.example"), "router.example", "https", chrome))
        assertTrue(Matching.matches(entry("Bank", "https://bank.example"), "bank.example", null, chrome),
            "not known (Android 8): the host alone decides")
        assertTrue(Matching.matches(entry("Netflix", "https://netflix.example"), null, null, "com.netflix.mediaclient"),
            "an app has no page")
    }

    @Test fun oneSchemeForAForm() {
        assertEquals("https", Matching.pageScheme(listOf("https", "HTTPS")))
        assertEquals("http", Matching.pageScheme(listOf("https", "http")), "a field in an unencrypted frame")
        assertEquals("http", Matching.pageScheme(listOf(null, "HTTP")))
        assertNull(Matching.pageScheme(listOf("https", null)), "never https on a part's word")
        assertNull(Matching.pageScheme(listOf("")))
        assertNull(Matching.pageScheme(emptyList()))
        assertEquals("file", Matching.pageScheme(listOf("https", "file")))
    }

    @Test fun thePublicSuffixListIsPackedAndReadWhole() {
        assertTrue(PublicSuffixes.available)
        val text = PublicSuffixes::class.java.getResource(PublicSuffixes.FILE)!!.readText(Charsets.US_ASCII)
        assertTrue("mozilla.org/MPL/2.0" in text && "https://publicsuffix.org/list/public_suffix_list.dat" in text)
        val rules = text.lines().filter { it.isNotEmpty() && !it.startsWith("//") }
        assertTrue(rules.size > 10_000)
        assertEquals(rules.sorted(), rules)
        for (rule in rules) {
            assertTrue(PublicSuffixes.hasRule(rule), rule)
            assertFalse(PublicSuffixes.hasRule("$rule-"), rule)
            assertFalse(PublicSuffixes.hasRule(rule.dropLast(1) + "~"), rule)
        }
        for (none in listOf("", "/", "a", "zzzzzz", "//", "MPL")) assertFalse(PublicSuffixes.hasRule(none), none)
        for (yes in listOf("com", "localhost", "co.uk", "github.io", "x.ck", "x.kawasaki.jp", "a.compute.herokuapp.com"))
            assertTrue(PublicSuffixes.isSuffix(yes), yes)
        for (no in listOf("example.com", "x.github.io", "www.ck", "city.kawasaki.jp", "a.b.ck", "kawasaki.jp"))
            assertFalse(PublicSuffixes.isSuffix(no), no)
    }

    @Test fun aSiteMatchesItsOwnEntriesOnly() {
        val bank = entry("Bank", "https://bank.example")
        assertTrue(Matching.matches(bank, "bank.example", "https", "com.android.chrome"))
        assertTrue(Matching.matches(bank, "www.bank.example", "https", "com.android.chrome"))
        assertTrue(Matching.matches(bank, "login.bank.example", "https", "com.android.chrome"))
        assertFalse(Matching.matches(entry("Bank", "https://login.bank.example"), "bank.example", "https", ""), "never upwards")
        assertFalse(Matching.matches(bank, "bank.example.evil.test", "https", "com.android.chrome"), "not a lookalike")
        assertFalse(Matching.matches(bank, "notbank.example", "https", "com.android.chrome"))
        assertFalse(Matching.matches(entry("bank.example"), "bank.example", "https", ""), "a site needs the web address")
    }

    @Test fun anIpAddressMatchesOnlyItself() {
        assertTrue(Matching.matches(entry("Server", "https://10.10.10.3"), "10.10.10.3", "https", "com.android.chrome"))
        assertTrue(Matching.matches(entry("Server", "10.10.10.3:59872"), "10.10.10.3", "https", "com.android.chrome"))
        assertFalse(Matching.matches(entry("Server", "https://10.3"), "10.10.10.3", "https", "com.android.chrome"),
            "an IP address is not a subdomain")
        assertFalse(Matching.matches(entry("Server", "https://10.10.10.3"), "110.10.10.3", "https", "com.android.chrome"),
            "another IP address")
        assertFalse(Matching.matches(entry("Server", "https://10.10.10.3"), "10.3", "https", "com.android.chrome"))
        assertTrue(Matching.matches(entry("Router", "https://[fe80::1]"), "fe80::1", "https", "com.android.chrome"))
    }

    @Test fun anSshSftpOrRdpEntryIsNeverOffered() {
        val chrome = "com.android.chrome"
        assertFalse(Matching.matches(entry("Server", "ssh://192.168.222.133"), "192.168.222.133", "https", chrome),
            "an ssh address is not a web page, on the same IP neither")
        assertFalse(Matching.matches(entry("Host", "ssh://user@host.example:2222"), "host.example", "https", chrome))
        assertFalse(Matching.matches(entry("Server", "SSH://192.168.222.133"), "192.168.222.133", "https", chrome),
            "the scheme in capitals is still ssh")
        assertFalse(Matching.matches(entry("Files", "sftp://files.example/home/me"), "files.example", "https", chrome))
        assertFalse(Matching.matches(entry("Files", "sftp://files.example"), "www.files.example", "https", chrome))
        assertFalse(Matching.matches(entry("Desktop", "rdp://10.0.0.5"), "10.0.0.5", "https", chrome))
        assertFalse(Matching.matches(entry("Files", "ftp://files.example"), "files.example", "https", chrome),
            "only http(s) or no scheme counts")
        assertFalse(Matching.matches(entry("Termius", "ssh://termius.example"), null, null, "com.server.auditor.ssh.client"),
            "nor for an app")
        assertFalse(Matching.matches(entry("Netflix", "rdp://10.0.0.5"), null, null, "com.netflix.mediaclient"))
        assertTrue(Matching.matches(entry("Server", "192.168.222.133"), "192.168.222.133", "https", chrome), "a bare IP is a web address")
        assertTrue(Matching.isWebAddress("HTTP://bank.example"))
        assertTrue(Matching.isWebAddress(""))
        assertFalse(Matching.isWebAddress(" rdp://10.0.0.5"))
    }

    @Test fun anAppMatchesByTheWordsOfItsPackage() {
        assertTrue(Matching.matches(entry("Netflix"), null, null, "com.netflix.mediaclient"))
        assertTrue(Matching.matches(entry("ProtonMail"), null, null, "ch.protonmail.android"))
        assertFalse(Matching.matches(entry("Bank"), null, null, "com.netflix.mediaclient"))
        assertFalse(Matching.matches(entry("Android"), null, null, "com.android.settings"), "common words do not count")
    }
}
