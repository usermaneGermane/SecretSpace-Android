package io.github.usermanegermane.secretspace

import io.github.usermanegermane.secretspace.ui.TOTP_HINT
import io.github.usermanegermane.secretspace.ui.TOTP_HINT_NEW
import io.github.usermanegermane.secretspace.ui.TotpSecretRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The edit screen's 2FA secret (5.1.6, the PC's 5.3.0 rule in dialogs.py):
 * hidden like the password; a saved secret shows only after the master
 * password, every time; one being typed shows at once.
 */
class TotpSecretRuleTest {
    @Test fun theHintsAreThePcs() {
        assertEquals("Hidden like the password. Show asks for your master password.", TOTP_HINT)
        assertEquals("Hidden like the password.", TOTP_HINT_NEW)
        assertEquals(TOTP_HINT, TotpSecretRule("JBSWY3DPEHPK3PXP").hint)
        assertEquals(TOTP_HINT_NEW, TotpSecretRule("").hint)
        assertEquals(TOTP_HINT_NEW, TotpSecretRule("   ").hint)
    }

    @Test fun aSavedSecretAsksEveryTime() {
        val rule = TotpSecretRule("JBSWY3DPEHPK3PXP")
        assertTrue(rule.needsPassword("JBSWY3DPEHPK3PXP"))
        // still asks the second time: nothing remembers a right password
        assertTrue(rule.needsPassword("JBSWY3DPEHPK3PXP"))
        // changing it without emptying it first keeps the saved secret's part: it asks
        rule.typed("JBSWY3DPEHPK3PX")
        assertTrue(rule.needsPassword("JBSWY3DPEHPK3PX"))
    }

    @Test fun aNewSecretShowsAtOnce() {
        val rule = TotpSecretRule("")
        assertFalse(rule.needsPassword("JBSWY3DPEHPK3PXP"))
        assertFalse(rule.hasSaved)
    }

    @Test fun anEmptiedFieldIsTheUsersOwnFromThenOn() {
        val rule = TotpSecretRule("JBSWY3DPEHPK3PXP")
        rule.typed("")
        assertFalse(rule.needsPassword("NEWSECRET234567"))
        // the hint stays as it was when the screen opened, as on the PC
        assertEquals(TOTP_HINT, rule.hint)
    }

    @Test fun anEmptyFieldShowsNothingToHide() {
        assertFalse(TotpSecretRule("JBSWY3DPEHPK3PXP").needsPassword(""))
        assertFalse(TotpSecretRule("JBSWY3DPEHPK3PXP").needsPassword("  "))
    }

    @Test fun aScannedSecretIsTheUsersOwn() {
        val rule = TotpSecretRule("JBSWY3DPEHPK3PXP")
        rule.replaced()
        assertFalse(rule.needsPassword("otpauth://totp/x?secret=NEWSECRET234567"))
    }
}
