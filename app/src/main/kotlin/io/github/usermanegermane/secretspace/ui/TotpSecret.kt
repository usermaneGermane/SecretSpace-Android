package io.github.usermanegermane.secretspace.ui

/** Under the edit screen's 2FA secret when one is saved (the PC's TOTP_HINT, 5.3.0). */
const val TOTP_HINT = "Hidden like the password. Show asks for your master password."

/** Under a 2FA secret being typed: a new entry, or none saved yet (the PC's TOTP_HINT_NEW). */
const val TOTP_HINT_NEW = "Hidden like the password."

/**
 * The 2FA secret on the edit screen (5.1.6, the PC's 5.3.0 rule in
 * dialogs.py): hidden like the password, with Show / Hide. A SAVED secret is
 * shown only after the master password, asked every time, as the entry's 2FA
 * code; the fingerprint does not count. One being typed (a new entry, none
 * saved, or the field emptied first, or scanned from a QR code) is the user's
 * own and shows at once. Hide never asks.
 */
class TotpSecretRule(saved: String) {
    /** Whether the entry had a secret when the screen opened: it picks the hint, as on the PC. */
    val hasSaved = saved.isNotBlank()

    /** What is in the field is the user's own, not the saved secret. */
    var fresh = !hasSaved
        private set

    val hint: String get() = if (hasSaved) TOTP_HINT else TOTP_HINT_NEW

    /** The field changed: emptied, what is typed from now on is new. */
    fun typed(value: String) {
        if (value.isEmpty()) fresh = true
    }

    /** A secret scanned from a QR code replaced what was there: the user's own too. */
    fun replaced() {
        fresh = true
    }

    /** Whether Show must ask for the master password first, for what is in the field now. */
    fun needsPassword(current: String): Boolean = !fresh && current.isNotBlank()
}
