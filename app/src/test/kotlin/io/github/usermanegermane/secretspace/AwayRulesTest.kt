package io.github.usermanegermane.secretspace

import android.text.InputType
import android.view.inputmethod.EditorInfo
import io.github.usermanegermane.secretspace.ui.PrivateInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The auto-lock by the phone's running time, also behind a picker; and what keyboards are told (5.4.0). */
class AwayRulesTest {
    private val minute = 60_000L
    private val source = File("src/main/kotlin/io/github/usermanegermane/secretspace")

    @Test fun locksAfterTheTimeSet() {
        assertFalse(AwayRules.locks(null, 5 * minute, 0, false))
        assertTrue(AwayRules.locks(minute, minute, 0, false))
        assertFalse(AwayRules.locks(minute, 2 * minute - 1, 1, false))
        assertTrue(AwayRules.locks(minute, 2 * minute, 1, false))
    }

    @Test fun aTimeThatCannotBeRightCountsAsLongAgo() {
        assertTrue(AwayRules.locks(10 * minute, minute, 60, false))
        assertTrue(AwayRules.locks(10 * minute, minute, 60, true))
        assertEquals(0L, AwayRules.gone(null, minute))
    }

    @Test fun aPickerHoldsTheLockOffOnlySoLong() {
        assertFalse(AwayRules.locks(0, 2 * minute, 0, true))
        assertTrue(AwayRules.locks(0, AwayRules.PICKER_MS, 0, true))
        assertTrue(AwayRules.locks(0, AwayRules.PICKER_MS, 1, true))
        assertFalse(AwayRules.locks(0, 20 * minute, 30, true))
        assertTrue(AwayRules.locks(0, 30 * minute, 30, true))
    }

    @Test fun theAppGoesByIt() {
        val state = File(source, "AppState.kt").readText(Charsets.UTF_8)
        assertTrue("AwayRules.locks(leftAt, now, Prefs.lockMinutes, away)" in state)
        assertFalse("the date plays no part", "currentTimeMillis" in state)
        assertTrue("clock = { SystemClock.elapsedRealtime() / 1000 }" in state && "Settings.Global.BOOT_COUNT" in state)
    }

    @Test fun keyboardsAreToldNotToLearnOrSuggest() {
        assertTrue(PrivateInput.options(EditorInfo.IME_ACTION_DONE) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        assertEquals(EditorInfo.IME_ACTION_DONE, PrivateInput.options(EditorInfo.IME_ACTION_DONE) and EditorInfo.IME_MASK_ACTION)
        val notes = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        assertEquals(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            PrivateInput.type(notes))
        assertEquals(InputType.TYPE_CLASS_NUMBER, PrivateInput.type(InputType.TYPE_CLASS_NUMBER))
        val parts = File(source, "ui/Parts.kt").readText(Charsets.UTF_8)
        assertTrue("PrivateKeyboard { OutlinedTextField(" in parts && "autoCorrectEnabled = false" in parts)
        // the one place that makes a text field: every screen uses Field
        source.walk().filter { it.extension == "kt" && it.name != "Parts.kt" }.forEach {
            assertFalse(it.name, Regex("\\b(Outlined|Basic|)TextField\\(").containsMatchIn(it.readText(Charsets.UTF_8)))
        }
    }

    @Test fun theExportTheKitAndTheNewWordsAskFirst() {
        val transfer = File(source, "ui/Transfer.kt").readText(Charsets.UTF_8)
        assertTrue(transfer.indexOf("return MasterPasswordDialog(") in 0 until transfer.indexOf("json.launch("))
        val password = File(source, "ui/Password.kt").readText(Charsets.UTF_8)
        assertTrue("emergencyKit(proof)" in password && "{ proof -> state.startNewPhrase(proof) }" in password)
    }
}
