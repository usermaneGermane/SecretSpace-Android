package io.github.usermanegermane.secretspace

import io.github.usermanegermane.secretspace.autofill.AppTrust
import io.github.usermanegermane.secretspace.autofill.Browsers
import io.github.usermanegermane.secretspace.autofill.FillActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Only a browser signed by its maker is believed about the page it shows (5.4.0). */
class BrowsersTest {
    private val chrome = "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83"

    @Test fun nameAndSignatureTogether() {
        assertEquals(AppTrust.BROWSER, Browsers.trust("com.android.chrome") { it == chrome })
        assertEquals(AppTrust.FAKE, Browsers.trust("com.android.chrome") { false })
        assertEquals(AppTrust.OTHER, Browsers.trust("com.flashlight.free") { true })
        assertEquals(AppTrust.OTHER, Browsers.trust("") { true })
    }

    @Test fun theListIsWhole() {
        assertTrue(Browsers.KNOWN.size >= 60)
        for ((app, digests) in Browsers.KNOWN) {
            assertTrue(app, Regex("[A-Za-z0-9_.]+").matches(app) && digests.isNotEmpty())
            assertTrue(app, digests.all { Regex("[0-9a-f]{64}").matches(it) })
        }
        for (app in listOf("com.android.chrome", "org.mozilla.firefox", "com.sec.android.app.sbrowser", "com.brave.browser",
            "com.microsoft.emmx", "com.opera.browser", "com.duckduckgo.mobile.android", "com.vivaldi.browser")) {
            assertTrue(app, app in Browsers.KNOWN)
        }
        // the certificate Android's emulator images sign Chrome with is anybody's
        assertTrue(Browsers.KNOWN.values.none { "1975b2f17177bc89a5dff31f9e64a6cae281a53dc1d1d59b1d147fe1c82afa00" in it })
        // and so can be the key of a debug build
        assertTrue(Browsers.KNOWN.keys.none { it.endsWith(".debug") })
    }

    @Test fun theWindowSaysWhoAsksAndWhyNothingIsSuggested() {
        assertEquals("Chrome · bank.example", FillActivity.asker("Chrome", "com.android.chrome", "bank.example"))
        assertEquals("Shop (com.shop.app)", FillActivity.asker("Shop", "com.shop.app", null))
        assertEquals("com.shop.app", FillActivity.asker("com.shop.app", "com.shop.app", null))
        assertNull(FillActivity.trustNote("Shop", null, false))
        assertTrue(FillActivity.trustNote("Shop", "bank.example", false)!!.contains("does not know this app as a browser"))
        assertTrue(FillActivity.trustNote("Chrome", "bank.example", true)!!.contains("may be a fake"))
        assertTrue(FillActivity.mixedNote("a.example", "b.example").contains("a.example and b.example"))
    }

    /** Android's own classes cannot be made in a plain test, so the way through them is read from the source. */
    @Test fun theServiceAsksBeforeItBelieves() {
        fun source(name: String) =
            File("src/main/kotlin/io/github/usermanegermane/secretspace/autofill/$name.kt").readText(Charsets.UTF_8)
        val service = source("FillService")
        assertTrue("fields.page(trust == AppTrust.BROWSER)" in service)
        assertTrue("webDomain" !in service)
        val window = source("FillActivity")
        assertTrue("if (mixed != null)" in window && window.indexOf("if (mixed != null)") < window.indexOf("else Pick("))
        assertTrue("if (Matching.mayPick(entry, scheme)) fill(" in window)
        assertTrue("found.filter { Matching.mayPick(it.second, scheme) }" in window)
        assertTrue("asker(appName, app, domain)" in window)
    }
}
