package secretspace.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which site a login form is on (5.4.0): only a browser's word counts, and the fields decide. */
class FormPageTest {
    private fun site(domain: String, scheme: String? = "https") = FormPage.Site(domain, scheme)
    private val bank = site("bank.example")
    private val evil = site("evil.example")

    @Test fun anAppThatIsNoBrowserIsNotBelieved() {
        val r = assertIs<FormPage.Result.App>(FormPage.of(listOf(listOf(bank)), listOf(bank), browser = false))
        assertEquals("bank.example", r.claimed)
        assertNull(assertIs<FormPage.Result.App>(FormPage.of(listOf(emptyList()), emptyList(), false)).claimed)
        assertNull(assertIs<FormPage.Result.App>(FormPage.of(listOf(emptyList()), emptyList(), true)).claimed)
        // and so none of the site's logins are suggested to it
        val entry: Obj = linkedMapOf("site" to "Bank", "url" to "https://bank.example")
        assertFalse(Matching.matches(entry, null, null, "com.flashlight.free"))
    }

    @Test fun theFieldsOwnPageCountsNotTheFirstOne() {
        // another page named earlier on the screen: the fields are on bank.example
        val r = assertIs<FormPage.Result.Page>(FormPage.of(listOf(listOf(bank), listOf(bank)), listOf(evil, bank), true))
        assertEquals("bank.example", r.domain)
        assertEquals("https", r.scheme)
    }

    @Test fun aFrameOfAnotherSiteGetsNothing() {
        // bank.example's page with a frame of evil.example in it that holds the login fields
        val framed = listOf(bank, evil)
        val r = assertIs<FormPage.Result.Mixed>(FormPage.of(listOf(framed, framed), listOf(bank, evil), true))
        assertEquals("bank.example" to "evil.example", r.page to r.other)
        assertIs<FormPage.Result.Mixed>(FormPage.of(listOf(listOf(evil, bank)), listOf(evil, bank), true))
        // two tenants of a public suffix are two owners
        assertIs<FormPage.Result.Mixed>(FormPage.of(listOf(listOf(site("a.github.io"), site("b.github.io"))),
            listOf(site("a.github.io")), true))
        // a frame of the same owner is no stranger, and its own host counts
        val login = site("login.bank.example")
        assertEquals("login.bank.example", assertIs<FormPage.Result.Page>(
            FormPage.of(listOf(listOf(bank, login), listOf(bank, login)), listOf(bank, login), true)).domain)
    }

    @Test fun fieldsOnDifferentSitesGetNothing() {
        assertIs<FormPage.Result.Mixed>(FormPage.of(listOf(listOf(bank), listOf(evil)), listOf(bank, evil), true))
        assertIs<FormPage.Result.Mixed>(FormPage.of(listOf(listOf(bank), listOf(site("www.bank.example"))), listOf(bank), true))
    }

    @Test fun aFieldThatNamesNoPageIsOnTheOnlyOne() {
        assertEquals("bank.example", assertIs<FormPage.Result.Page>(
            FormPage.of(listOf(emptyList(), listOf(bank)), listOf(bank), true)).domain)
        assertIs<FormPage.Result.Mixed>(FormPage.of(listOf(emptyList()), listOf(evil, bank), true))
    }

    @Test fun oneUnencryptedPartMakesTheFormUnencrypted() {
        val r = assertIs<FormPage.Result.Page>(FormPage.of(listOf(listOf(site("Bank.example", "http"), bank)), listOf(bank), true))
        assertEquals("http", r.scheme)
        assertNull(assertIs<FormPage.Result.Page>(FormPage.of(listOf(listOf(site("bank.example", null))), listOf(bank), true)).scheme)
    }

    /** #33: what the search finds may be picked only if it is not saved for https on an http page. */
    @Test fun theSearchDoesNotFillHttpsLoginsOnAnHttpPage() {
        fun entry(url: String): Obj = linkedMapOf("site" to "x", "url" to url)
        for (url in listOf("https://bank.example", "bank.example", "HTTPS://other.example")) {
            assertFalse(Matching.mayPick(entry(url), "http"), url)
            assertTrue(Matching.mayPick(entry(url), "https"), url)
            assertTrue(Matching.mayPick(entry(url), null), url)
        }
        assertTrue(Matching.mayPick(entry("http://router.example"), "http"))
        assertTrue(Matching.mayPick(entry(""), "http"))
        assertFalse(Matching.mayPick(entry("http://router.example"), "ftp"))
    }
}
