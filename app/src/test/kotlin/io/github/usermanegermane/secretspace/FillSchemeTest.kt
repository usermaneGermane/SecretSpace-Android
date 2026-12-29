package io.github.usermanegermane.secretspace

import io.github.usermanegermane.secretspace.autofill.FillActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Autofill on an http page (5.1.9): the page's scheme goes all the way from
 * what Android says to the rule in :core, and the screen says when a page is
 * not encrypted or when that is not known. (Android's ViewNode cannot be made
 * in a plain test, so the way there is read from the source.)
 */
class FillSchemeTest {
    private val folder = "src/main/kotlin/io/github/usermanegermane/secretspace/autofill"
    private fun source(name: String) = File("$folder/$name.kt").readText(Charsets.UTF_8)

    @Test fun theScreenSaysWhatIsKnownOfThePage() {
        assertNull(FillActivity.pageNote("bank.example", "https"))
        assertNull(FillActivity.pageNote(null, null))                       // an app
        assertEquals("This page is not encrypted (http). Logins saved for https are not filled here, not from the search either.",
            FillActivity.pageNote("bank.example", "http"))
        assertTrue(FillActivity.pageNote("bank.example", null)!!.startsWith("Android does not say"))
    }

    @Test fun theSchemeReachesTheRule() {
        val fields = source("Fields")
        assertTrue("if (Build.VERSION.SDK_INT >= 28) node.webScheme else null" in fields)
        assertTrue("outside + FormPage.Site(domain, schemeOf(node))" in fields)           // (5.4.0: FormPageTest)
        assertTrue(".putExtra(FillActivity.EXTRA_SCHEME, (page as? FormPage.Result.Page)?.scheme)" in source("FillService"))
        val screen = source("FillActivity")
        assertTrue("val scheme = intent.getStringExtra(EXTRA_SCHEME)" in screen)
        assertTrue("Pick(domain, scheme, app)" in screen && "pageNote(domain, scheme)" in screen)
        assertTrue("Matching.matches(it.second, domain, scheme, app)" in screen)
    }
}
