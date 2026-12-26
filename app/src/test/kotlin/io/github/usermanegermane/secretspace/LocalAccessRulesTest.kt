package io.github.usermanegermane.secretspace

import io.github.usermanegermane.secretspace.LocalAccessRules.Moment
import io.github.usermanegermane.secretspace.LocalAccessRules.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import secretspace.core.LocalNetwork.Place
import java.io.File

/** When SecretSpace asks to reach the local network (5.1.10, Android 17). */
class LocalAccessRulesTest {
    private fun step(place: Place, moment: Moment = Moment.ACTION, sdk: Int = 37, granted: Boolean = false) =
        LocalAccessRules.step(sdk, granted, moment) { place }

    @Test fun onlyFromAndroid17AndOnlyForALocalServer() {
        assertEquals(Step.NEED, step(Place.LOCAL))
        assertEquals(Step.NEED, step(Place.LOCAL, Moment.AFTER_UNLOCK))
        assertEquals(Step.GO, step(Place.LOCAL, sdk = 36))
        assertEquals(Step.GO, step(Place.LOCAL, sdk = 26))
        assertEquals(Step.GO, step(Place.LOCAL, granted = true))
        for (m in Moment.entries) assertEquals(Step.GO, step(Place.ELSEWHERE, m))
    }

    @Test fun nothingIsLookedUpWhenItDoesNotMatter() {
        LocalAccessRules.step(36, false, Moment.ACTION) { error("looked up") }
        LocalAccessRules.step(37, true, Moment.ACTION) { error("looked up") }
    }

    @Test fun aNameThatDoesNotResolveCountsAsLocalForAnActionOnly() {
        assertEquals(Step.NEED, step(Place.UNKNOWN))
        assertEquals(Step.GO, step(Place.UNKNOWN, Moment.AFTER_UNLOCK))
        assertEquals(Step.GO, step(Place.UNKNOWN, Moment.NEVER_ASK))
    }

    @Test fun askedOnceAStartAndOnlyOnTheScreen() {
        fun may(moment: Moment = Moment.ACTION, asked: Boolean = false, front: Boolean = true, android: Boolean = true) =
            LocalAccessRules.mayAsk(moment, asked, front, android)
        assertTrue(may())
        assertTrue(may(Moment.AFTER_UNLOCK))
        assertFalse(may(Moment.NEVER_ASK))
        assertFalse("once per start", may(asked = true))
        assertFalse("the autofill window", may(front = false))
        assertFalse("Android would refuse by itself", may(android = false))
    }

    @Test fun aNoIsRememberedAClosedQuestionIsNot() {
        assertTrue("the first no", LocalAccessRules.countsAsNo(false, true, 3000))
        assertTrue("the second no", LocalAccessRules.countsAsNo(true, false, 3000))
        assertTrue("refused without a question", LocalAccessRules.countsAsNo(false, false, 60))
        assertFalse("closed", LocalAccessRules.countsAsNo(false, false, 3000))
    }

    @Test fun itIsWiredIn() {
        val ui = "src/main/kotlin/io/github/usermanegermane/secretspace"
        val state = File("$ui/AppState.kt").readText()
        assertTrue(state.contains("AccountServer.beforeContact = local::check"))
        assertFalse("autofill never asks", File("$ui/autofill/FillActivity.kt").readText().contains("local.front"))
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android.permission.ACCESS_LOCAL_NETWORK"))
        assertTrue(Regex("""android\.hardware\.camera" android:required="false"""").containsMatchIn(manifest))
        for (words in listOf("Apps → SecretSpace → Permissions → Nearby devices", "vaults on this phone keep working"))
            assertTrue(LocalAccessRules.REFUSED.contains(words))
    }
}
