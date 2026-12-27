package io.github.usermanegermane.secretspace

import io.github.usermanegermane.secretspace.ui.activityMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import secretspace.core.Changelog
import secretspace.core.OpenAccount
import java.io.File

/**
 * SecretSpace 5.0 on the screens (the PC's tests/test_v5.py, its UI checks):
 * the Activity marks, the Settings status line in place of the switch, no
 * "Upgrade to post-quantum" card, and the sync summary naming upgraded vaults.
 */
class V5ScreensTest {
    private fun row(state: String, pq: String) = OpenAccount.ActivityRow("2026-12-06T10:00:00Z", "bob", "added “x”", state, pq)

    @Test fun activityMarksSealedNotSealedYetAndClassic() {
        assertEquals("  · post-quantum", activityMark(row(Changelog.OK, OpenAccount.PQ_SEALED)))
        assertEquals("  · not sealed yet", activityMark(row(Changelog.OK, OpenAccount.PQ_NOT_SEALED)))
        assertEquals("  · classic", activityMark(row(Changelog.OK, OpenAccount.PQ_CLASSIC)))
        // a line whose own signature does not check gets no post-quantum word at all
        assertEquals("", activityMark(row(Changelog.BAD, OpenAccount.PQ_SEALED)))
        assertEquals("", activityMark(row(Changelog.UNKNOWN, OpenAccount.PQ_NOT_SEALED)))
    }

    private fun source(name: String): String {
        val base = File("src/main/kotlin/io/github/usermanegermane/secretspace")
        return File(base, name).readText(Charsets.UTF_8)
    }

    /** The body of a Composable, from its declaration to the next top-level declaration. */
    private fun body(text: String, declaration: String): String {
        val start = text.indexOf(declaration)
        assertTrue("no $declaration", start >= 0)
        val next = Regex("""\n(@Composable|fun |private fun |/\*\*)""").find(text, start + declaration.length)
        return text.substring(start, next?.range?.first ?: text.length)
    }

    @Test fun settingsShowsAStatusLineAndNoSwitch() {
        val pq = body(source("ui/More.kt"), "private fun PqSettings(")
        assertFalse(pq.contains("SwitchRow("))
        assertTrue(pq.contains("open.pqHint()"))
        assertFalse(source("ui/More.kt").contains("setPqProtection"))
    }

    @Test fun theMembersUpgradeCardIsGone() {
        val members = source("ui/Members.kt")
        assertFalse(members.contains("Upgrade to post-quantum\","))
        assertFalse(members.contains("MemberAsk.Upgrade"))
        assertFalse(members.contains("membersAndUpgrade"))
        // ... and adding a person without PQ keys is refused before the fingerprint is compared
        assertTrue(members.contains("AccountSync.noPqKeys("))
        assertTrue(members.contains("open.fingerprintNote("))
    }

    @Test fun theSyncSummaryNamesUpgradedVaults() {
        val state = source("SyncSummary.kt")
        assertTrue(state.contains("report.upgraded"))
        assertTrue(state.contains("\"New post-quantum key for: \""))
    }
}
