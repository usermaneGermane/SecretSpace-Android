package io.github.usermanegermane.secretspace

/**
 * secretspace.core.LoginForgotten, put to the user (6.0; the PC's
 * account_sync_ui.ask_register_again): only they can find out whether a
 * backup from before 6.0 was put back. [again] does what was asked for once
 * more, and hands the login in again; [no], if given, is what "Cancel" does. Asked only for what the user started
 * (Sync, Sync server, signing in); a sync that runs by itself says it in a
 * message.
 */
class LoginQuestion(val again: () -> Unit, val no: (() -> Unit)? = null) {
    companion object {
        const val TITLE = "The server has forgotten this login"
        const val TEXT = "This account has logged in to this server with SecretSpace 6.0 before. The server now says " +
            "that it does not know that login.\n\nThis is right only if the server's admin put back a backup from " +
            "before the update to 6.0. Ask them first. If they did, choose “Register again”.\n\nIf nobody put back a " +
            "backup, choose “Cancel”: this may not be the real server. Your vaults stay on this phone either way."
        const val YES = "Register again"
        const val NOT_SYNCED = "Not synced: the server does not know this account's login any more"
    }
}
