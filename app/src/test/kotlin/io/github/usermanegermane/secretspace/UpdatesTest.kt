package io.github.usermanegermane.secretspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Only the build from GitHub looks for updates; one from an app store never does. Runs in both builds. */
class UpdatesTest {
    private val ui = "src/main/kotlin/io/github/usermanegermane/secretspace"
    private val state = File("$ui/AppState.kt").readText(Charsets.UTF_8).replace("\r\n", "\n")
    private val more = File("$ui/ui/More.kt").readText(Charsets.UTF_8).replace("\r\n", "\n")

    @Test fun theStoreBuildNeverChecksAlsoWithTheSettingOfAnEarlierInstall() {
        assertFalse(Updates.allowed(selfUpdate = false))
        assertFalse(Updates.atStart(turnedOn = true, selfUpdate = false))
        assertFalse(Updates.atStart(turnedOn = false, selfUpdate = false))
    }

    @Test fun theGithubBuildChecksWhenAskedAndAtStartOnlyWhenTurnedOn() {
        assertTrue(Updates.allowed(selfUpdate = true))
        assertTrue(Updates.atStart(turnedOn = true, selfUpdate = true))
        assertFalse(Updates.atStart(turnedOn = false, selfUpdate = true))
    }

    @Test fun eachBuildIsWhatItsNameSays() {
        assertTrue(BuildConfig.FLAVOR in listOf("github", "store"))
        assertEquals(BuildConfig.FLAVOR == "github", BuildConfig.SELF_UPDATE)
        assertEquals(BuildConfig.SELF_UPDATE, Updates.allowed())
        assertEquals("io.github.usermanegermane.secretspace", BuildConfig.APPLICATION_ID)
    }

    /** The one place that asks GitHub is guarded itself, before anything else. */
    @Test fun nothingAsksGithubBeforeTheGuard() {
        val check = state.substringAfter("fun checkForUpdate(quiet: Boolean = false) {\n")
        assertTrue(check.trimStart().startsWith("if (!Updates.allowed()) return\n"))
        val askers = File("src/main/kotlin").walk().filter { it.isFile && "UpdateCheck.latest(" in it.readText() }.toList()
        assertEquals(listOf("AppState.kt"), askers.map { it.name })
        assertEquals(1, state.split("UpdateCheck.latest(").size - 1)
        assertTrue(state.contains("if (Updates.atStart(Prefs.checkUpdates)) checkForUpdate(quiet = true)"))
    }

    @Test fun theStoreBuildsSettingsOfferNothing() {
        assertTrue(more.contains("if (Updates.allowed()) UpdateSettings(state) else StoreUpdates()"))
        assertEquals("called once, defined once", 2, more.split("UpdateSettings(state").size - 1)
        val card = more.substringAfter("private fun StoreUpdates(").substringBefore("\n}\n")
        assertTrue(card.contains("AppVersion.VERSION") && card.contains("Updates.STORE_TEXT"))
        for (no in listOf("Button", "openLink", "Switch", "checkForUpdate")) assertFalse(no, card.contains(no))
    }
}
