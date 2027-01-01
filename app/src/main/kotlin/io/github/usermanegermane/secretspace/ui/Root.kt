package io.github.usermanegermane.secretspace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.usermanegermane.secretspace.AppState
import io.github.usermanegermane.secretspace.AutoSyncRules
import io.github.usermanegermane.secretspace.LoginQuestion
import io.github.usermanegermane.secretspace.Screen
import secretspace.core.OnlyHere

/** Once per account, after 5.1.7 renewed how its Secret Key is kept. Only OK closes it. */
@Composable
private fun PhoneLockNotice(state: AppState) {
    AlertDialog(
        onDismissRequest = { }, containerColor = Look.c.card, shape = Radius.dialog,
        title = { Text("Your Secret Key is now locked to this phone", style = Type.heading) },
        text = {
            Text("With the master password alone, a copy of the app's files no longer opens anywhere else. " +
                "Unlocking stays the same.\n\nKeep your Emergency Kit: you need it on a new phone, or if this one is " +
                "reset. You can save it again in Settings.", style = Type.body, color = Look.c.muted)
        },
        confirmButton = { MainButton("OK", { state.phoneLockNoticeRead() }) },
    )
}

/** The vaults and contacts this phone kept do not open (5.1.8): said at every unlock until the user decides. */
@Composable
private fun NamesDamagedNotice(state: AppState) {
    val onServer = state.open?.account?.server != null
    AlertDialog(
        onDismissRequest = { }, containerColor = Look.c.card, shape = Radius.dialog,
        title = { Text("Vault list damaged", style = Type.heading) },
        text = {
            Text("The list of your other vaults and of the people you know on this phone cannot be read. The file is " +
                "damaged, or someone changed it. Your Personal vault is fine; nothing is synced for now.\n\n" +
                "Start again makes a new list. " +
                (if (onServer) "The vaults on your server come back. " else "") +
                "A vault that is on this phone only is lost, and you must compare the fingerprints of your contacts again.",
                style = Type.body, color = Look.c.muted)
        },
        confirmButton = { MainButton("Start again", { state.forgetNames() }) },
        dismissButton = { QuietButton("Not now", { state.namesNoticeLater() }) },
    )
}

/**
 * The server says that it does not know this account's login any more: only the user can find out whether a backup
 * from before 6.0 was put back.
 */
@Composable
private fun LoginForgottenDialog(state: AppState) =
    ConfirmDialog(LoginQuestion.TITLE, LoginQuestion.TEXT, LoginQuestion.YES, danger = true,
        dismiss = { state.answerLogin(false) }, yes = { state.answerLogin(true) })

/** Log out: something may be only on this phone. Cancel is the button that stands out. */
@Composable
private fun OnlyHereDialog(state: AppState, found: OnlyHere) {
    AlertDialog(
        onDismissRequest = { state.stayLoggedIn() }, containerColor = Look.c.card, shape = Radius.dialog,
        title = { Text("Log out anyway?", style = Type.heading) },
        text = { Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
            Text(found.text, style = Type.body, color = Look.c.muted)
        } },
        confirmButton = { MainButton("Cancel", { state.stayLoggedIn() }) },
        dismissButton = { DangerButton("Log out anyway", { state.logOutAnyway() }) },
    )
}

/** The screen the state names, the line saying what runs, messages, and a sync's question. */
@Composable
fun Root(state: AppState) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it, withDismissAction = true)
            state.message = null
        }
    }
    state.question?.let { ConflictDialog(state, it) }
    state.serverAway?.let { ServerAwayDialog(state, it) }
    LocalAccessDialogs(state.local)
    if (state.local.prompt != null || state.local.refused) Unit         // one dialog at a time
    else if (state.loginQuestion != null) LoginForgottenDialog(state)
    else if (state.onlyHere != null) OnlyHereDialog(state, state.onlyHere!!)
    else if (state.syncTrouble != null) SyncTroubleDialog(state, state.syncTrouble!!)
    else if (state.namesNotice && state.busy == null) NamesDamagedNotice(state)
    else if (state.phoneLockNotice && state.question == null && state.busy == null) PhoneLockNotice(state)
    // A sync that ran by itself took away the vault on the screen.
    @Suppress("UNUSED_VARIABLE") val redraw = state.version
    val gone = AutoSyncRules.vaultOf(state.screen)?.let { id -> state.open?.let { id !in it.data } } == true
    if (gone) LaunchedEffect(state.screen) { state.screen = Screen.Vault }
    Scaffold(containerColor = Look.c.bg, snackbarHost = {
        SnackbarHost(snackbar) { data ->
            // A toast as on the PC: the card colour, the text colour, a quiet Dismiss.
            Snackbar(data, shape = Radius.inner, containerColor = Look.c.card, contentColor = Look.c.text,
                dismissActionContentColor = Look.c.muted, actionColor = Look.c.green)
        }
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).background(Look.c.bg)) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (!gone) when (val screen = state.screen) {
                    Screen.Welcome -> WelcomeScreen(state)
                    Screen.SignIn -> SignInScreen(state)
                    Screen.Create -> CreateScreen(state)
                    Screen.CreateKit -> CreateKitScreen(state)
                    Screen.CreateWords -> CreateWordsScreen(state)
                    Screen.CreateCheck -> CreateCheckScreen(state)
                    is Screen.Unlock -> UnlockScreen(state, screen.username)
                    Screen.Vault -> VaultScreen(state)
                    is Screen.Entry -> EntryScreen(state, screen.vaultId, screen.entryId)
                    is Screen.Edit -> EditScreen(state, screen.vaultId, screen.entryId)
                    is Screen.History -> HistoryScreen(state, screen.vaultId, screen.entryId)
                    is Screen.Archive -> ArchiveScreen(state, screen.vaultId)
                    Screen.Settings -> SettingsScreen(state)
                    Screen.Vaults -> VaultsScreen(state)
                    is Screen.Members -> MembersScreen(state, screen.vaultId)
                    is Screen.CheckMembers -> CheckMembersScreen(state, screen.vaultId, screen.remove, screen.newKey)
                    is Screen.Activity -> ActivityScreen(state, screen.vaultId)
                    Screen.NewPhrase -> NewPhraseScreen(state)
                    is Screen.Recover -> RecoverScreen(state, screen.username)
                    Screen.RecoverPassword -> RecoverPasswordScreen(state)
                    Screen.RecoverKit -> RecoverKitScreen(state)
                    is Screen.ServerLog -> ServerLogScreen(state, screen.vaultId)
                    Screen.Connect -> ConnectScreen(state)
                }
            }
            // In a place of its own, below (and above the keyboard): over the top it covered the buttons
            // there. The vault screen says it under the account's name.
            state.busy?.takeIf { state.screen != Screen.Vault }?.let {
                Column(Modifier.fillMaxWidth().background(Look.c.header).imePadding()) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Look.c.green, trackColor = Look.c.border)
                    Text(it, Modifier.padding(horizontal = Sp.l, vertical = Sp.s), style = Type.smallBold, color = Look.c.muted)
                }
            }
        }
    }
}
