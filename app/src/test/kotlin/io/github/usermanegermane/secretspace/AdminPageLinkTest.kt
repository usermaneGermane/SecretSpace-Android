package io.github.usermanegermane.secretspace

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * "Open server admin page" in Settings -> Sync server (5.1.2, as on the
 * iPhone): only in the card of an account with a server, asked from /health
 * when the card shows, opened only through AdminPage.openable with an
 * ACTION_VIEW intent, drawn with the theme's tokens.
 */
class AdminPageLinkTest {
    private val ui = "src/main/kotlin/io/github/usermanegermane/secretspace"
    private val more = File("$ui/ui/More.kt").readText(Charsets.UTF_8)
    private val state = File("$ui/AppState.kt").readText(Charsets.UTF_8)

    private fun body(text: String, declaration: String): String {
        val start = text.indexOf(declaration)
        assertTrue("no $declaration", start >= 0)
        val next = Regex("""\n(@Composable|fun |private fun |/\*\*|    /\*\*|    fun )""").find(text, start + declaration.length)
        return text.substring(start, next?.range?.first ?: text.length)
    }

    @Test fun theLinkIsOnlyInTheServerBranchOfTheSyncServerCard() {
        val card = body(more, "private fun ServerSettings(")
        val phoneOnly = card.indexOf("On this phone only")
        val withServer = card.indexOf("} else {", phoneOnly)
        val link = card.indexOf("AdminPageLink(")
        assertTrue(phoneOnly in 0 until withServer && withServer < link)
        assertTrue(card.indexOf("AdminPageLink(") == card.lastIndexOf("AdminPageLink("))
    }

    @Test fun theCardAsksTheServerAndUsesTheTheme() {
        val link = body(more, "private fun AdminPageLink(")
        assertTrue(link.contains("LaunchedEffect") && link.contains("state.checkAdminPage()"))
        assertTrue(link.contains("\"Open server admin page\""))
        assertTrue(link.contains("AdminPage.OFF_TEXT"))
        assertTrue(link.contains("Look.c.text") && link.contains("Type.caption"))
        assertFalse(Regex("""Color\(0x""").containsMatchIn(link))
    }

    @Test fun openingGoesThroughOpenableAndActionView() {
        val open = body(state, "fun openAdminPage(")
        assertTrue(open.contains("AdminPage.openable("))
        assertTrue(open.contains("ACTION_VIEW"))
        val check = body(state, "fun checkAdminPage(")
        assertTrue(check.contains(".health()") && check.contains("Dispatchers.IO"))
        assertFalse(check.contains("loggedIn"))                 // /health without a login
    }
}
