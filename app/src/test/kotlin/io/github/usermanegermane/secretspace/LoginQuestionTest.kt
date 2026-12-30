package io.github.usermanegermane.secretspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import secretspace.core.AccountServer
import java.io.File

/** 6.0: a server that says it forgot this account's login is put to the user, in the PC's words. */
class LoginQuestionTest {
    private val main = File("src/main/kotlin/io/github/usermanegermane/secretspace")
    private fun source(name: String) = File(main, name).readText(Charsets.UTF_8).replace("\r\n", "\n")

    @Test fun theWordsAreThePcsAndSayThisPhone() {
        assertEquals("The server has forgotten this login", LoginQuestion.TITLE)
        assertEquals("Register again", LoginQuestion.YES)
        assertEquals(3, LoginQuestion.TEXT.split("\n\n").size)
        for (said in listOf("put back a backup from before the update to 6.0. Ask them first.", "choose “Register again”",
            "choose “Cancel”: this may not be the real server.", "Your vaults stay on this phone either way.")) {
            assertTrue(said, said in LoginQuestion.TEXT)
        }
        assertFalse("computer" in LoginQuestion.TEXT)
        assertEquals("6.0.0", AccountServer.MIN_SERVER)
    }

    /** Asked for what the user started; one yes is one more try, which does not ask for itself. */
    @Test fun onlyWhatTheUserStartedAsks() {
        val state = source("AppState.kt")
        assertEquals(3, Regex("registerAgain = true").findAll(state).count())
        for (call in listOf("again = { sync(registerAgain = true) }", "again = { connect(url, certificate, code, registerAgain = true) }",
            "again = { signIn(url, certificate, username, password, kit, registerAgain = true, onNeedsKit) }")) {
            assertTrue(call, call in state)
        }
        // the sync at unlock and the first one of a new account: a message
        assertEquals(1, Regex("""syncNow\(\w+, registerAgain\)""").findAll(state).count())
    }

    @Test fun theQuestionIsNotOverTheLockScreen() {
        val state = source("AppState.kt")
        val lock = state.substringAfter("fun lock(").substringBefore("\n    }\n")
        assertTrue("loginQuestion = null" in lock)
        assertTrue("else if (open === account) loginQuestion" in state)
    }

    @Test fun theDialogIsTheAppsOwnAndANoIsTheWayOut() {
        val root = source("ui/Root.kt")
        assertTrue("ConfirmDialog(LoginQuestion.TITLE, LoginQuestion.TEXT, LoginQuestion.YES, danger = true" in root)
        assertTrue("dismiss = { state.answerLogin(false) }" in root)
    }
}
