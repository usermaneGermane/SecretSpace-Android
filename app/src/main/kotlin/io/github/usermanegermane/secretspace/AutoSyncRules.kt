package io.github.usermanegermane.secretspace

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** Where the app may sync by itself after a change (AutoSyncRulesTest); the when is secretspace.core.AutoSync. */
object AutoSyncRules {
    /** Screens to look at. Not one with a form, with steps to go through, or that is asking the server itself. */
    fun mayRunOn(screen: Screen): Boolean = when (screen) {
        Screen.Vault, Screen.Settings, Screen.Vaults, is Screen.Entry, is Screen.History, is Screen.Archive,
        is Screen.Activity, is Screen.ServerLog -> true
        else -> false
    }

    /** The vault a screen shows, when it cannot be shown without it. A form stays: what was typed is the user's. */
    fun vaultOf(screen: Screen): String? = when (screen) {
        is Screen.Entry -> screen.vaultId
        is Screen.History -> screen.vaultId
        is Screen.Archive -> screen.vaultId
        is Screen.Members -> screen.vaultId
        is Screen.CheckMembers -> screen.vaultId
        is Screen.Activity -> screen.vaultId
        is Screen.ServerLog -> screen.vaultId
        else -> null
    }
}

/** How many of the app's dialogs are up (ui/Parts.kt counts them): a sync by itself waits for them. */
object OpenDialogs {
    private var up by mutableIntStateOf(0)
    val none: Boolean get() = up == 0
    fun opened() { up++ }
    fun closed() { up-- }
}
