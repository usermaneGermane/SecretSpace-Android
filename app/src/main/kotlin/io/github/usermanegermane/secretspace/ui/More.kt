package io.github.usermanegermane.secretspace.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.autofill.AutofillManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import io.github.usermanegermane.secretspace.AppState
import secretspace.core.AccountSync
import secretspace.core.ServerUnreachable
import io.github.usermanegermane.secretspace.Prefs
import io.github.usermanegermane.secretspace.Biometric
import secretspace.core.OpenAccount
import io.github.usermanegermane.secretspace.Question
import io.github.usermanegermane.secretspace.Updates
import io.github.usermanegermane.secretspace.Screen
import io.github.usermanegermane.secretspace.SyncTrouble
import secretspace.core.AdminPage
import secretspace.core.AppVersion
import secretspace.core.Disk.text
import secretspace.core.Merge
import secretspace.core.Obj
import secretspace.core.Py
import secretspace.core.Times

@Composable
fun ArchiveScreen(state: AppState, vaultId: String) {
    val open = state.open ?: return
    @Suppress("UNUSED_VARIABLE") val redraw = state.version
    val canWrite = open.account.canWrite(vaultId)
    var doomed by remember { mutableStateOf<Obj?>(null) }
    val entries = open.entries(vaultId, archived = true)
    Page("Archive", { state.screen = Screen.Vault }) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Sp.l, end = Sp.l, bottom = Sp.xxl),
            verticalArrangement = Arrangement.spacedBy(Sp.s)) {
            item {
                Muted(if (entries.isEmpty()) "Nothing archived." else "Archived entries of “${open.vaultName(vaultId)}”",
                    Modifier.padding(vertical = Sp.xs))
            }
            items(entries, key = { it["id"] as String }) { e ->
                val id = e["id"] as String
                Column(Modifier.fillMaxWidth()) {
                    RowCard(Py.text(e, "site"), "Archived " + Times.long(Py.text(e, "archived_at")) +
                        (if (Py.asObj(e["moved"]) != null) " · moved to another vault" else ""),
                        { state.screen = Screen.Entry(vaultId, id) })
                    if (canWrite) Row(Modifier.padding(top = Sp.xs, start = Sp.s), horizontalArrangement = Arrangement.spacedBy(Sp.s)) {
                        QuietButton("Restore", { state.change { it.restore(vaultId, id) } })
                        QuietButton("Delete for good", { doomed = e }, danger = true)
                    }
                }
            }
        }
    }
    doomed?.let { e ->
        AlertDialog(
            onDismissRequest = { doomed = null }, containerColor = Look.c.card, shape = Radius.dialog,
            title = { Text("Delete “${Py.text(e, "site")}” for good?", style = Type.heading) },
            text = { Text("This cannot be undone, here or on your other devices after they sync.", style = Type.body,
                color = Look.c.muted) },
            confirmButton = { DangerButton("Delete for good", {
                doomed = null
                state.change { it.purge(vaultId, e["id"] as String) }
            }) },
            dismissButton = { QuietButton("Cancel", { doomed = null }) },
        )
    }
}

const val PRIVACY_POLICY = "https://github.com/usermaneGermane/SecretSpace-Android/blob/main/PRIVACY.md"

@Composable
fun SettingsScreen(state: AppState) {
    val open = state.open ?: return
    @Suppress("UNUSED_VARIABLE") val redraw = state.version
    val account = open.account
    val vaultId = state.vaultId?.takeIf { it in open.data } ?: account.personalId       // not "All vaults"
    var removing by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    Page("Settings", { state.screen = Screen.Vault }) {
        Body {
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(account.username, 48.dp)
                    Spacer(Modifier.width(Sp.m))
                    Column {
                        Text(account.username, style = Type.leadBold, color = Look.c.text)
                        Muted(state.whereText, style = Type.caption)
                    }
                }
                Rule()
                SectionLabel("Fingerprint")
                Text(account.fingerprint, style = Type.mono, color = Look.c.text)
                Gap(Sp.xs)
                Muted("Read it out to someone who shares a vault with you, so they can check it is you.", style = Type.caption)
            }
            Gap(Sp.m)
            PasswordSettings(state)
            Gap(Sp.m)
            ServerSettings(state)
            Gap(Sp.m)
            PqSettings(state)
            Gap(Sp.m)
            SecuritySettings(state)
            Gap(Sp.m)
            AppearanceSettings()
            Gap(Sp.m)
            if (Updates.allowed()) UpdateSettings(state) else StoreUpdates()
            if (account.canWrite(vaultId)) {
                Gap(Sp.m)
                Card {
                    SectionLabel("Archive of “${open.vaultName(vaultId)}”")
                    val days = open.purgeDays(vaultId)
                    listOf(0, 30, 90, 180, 365).forEach { choice ->
                        RadioRow(days == choice, if (choice == 0) "Keep archived entries until I delete them"
                            else "Delete them after $choice days") { state.change { it.setPurgeDays(vaultId, choice) } }
                    }
                }
            }
            if (account.server != null) {
                Gap(Sp.m)
                LogOutCard(state, open)
            } else {
                Gap(Sp.l)
                QuietButton("Remove this account from this phone", { password = ""; wrong = null; removing = true }, danger = true)
            }
            Gap(Sp.l)
            LinkButton("Privacy policy", { openLink(context, PRIVACY_POLICY) })
            Muted("SecretSpace for Android ${AppVersion.VERSION}", style = Type.caption)
        }
    }
    if (removing) AlertDialog(
        onDismissRequest = { removing = false }, containerColor = Look.c.card, shape = Radius.dialog,
        title = { Text("Remove “${account.username}” from this phone?", style = Type.heading) },
        text = { Column {
            Text("This account is on this phone only: removing it deletes all its passwords for good.",
                style = Type.body, color = Look.c.muted)
            Gap(Sp.s)
            Field("Master password", password, { password = it }, secret = true)
            wrong?.let { Text(it, style = Type.small, color = Look.c.danger) }
        } },
        confirmButton = { DangerButton("Remove", {
            wrong = null
            state.prove(password, { wrong = it }) { proof ->
                removing = false
                state.removeAccount(proof)
            }
        }, enabled = password.isNotEmpty() && state.busy == null) },
        dismissButton = { QuietButton("Cancel", { removing = false }) },
    )
}

/** Settings -> This device (6.0.1, the PC's): an account on a server leaves this phone, and nothing is lost unsaid. */
@Composable
private fun LogOutCard(state: AppState, open: OpenAccount) {
    var asking by remember { mutableStateOf(false) }
    Card {
        SectionLabel("This device")
        Text("Log out of this device", style = Type.bodyBold, color = Look.c.text)
        Muted("Removes “${open.account.username}” from this phone. The account stays on your server.")
        Gap(Sp.s)
        QuietButton("Log out…", { asking = true }, enabled = state.busy == null)
    }
    if (asking) LogOutDialog(state, open) { asking = false }
}

@Composable
private fun LogOutDialog(state: AppState, open: OpenAccount, dismiss: () -> Unit) {
    var password by remember { mutableStateOf("") }
    var haveKit by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf<String?>(null) }
    val saveKit = rememberKitSaver(state, open)
    AlertDialog(
        onDismissRequest = dismiss, containerColor = Look.c.card, shape = Radius.dialog,
        title = { Text("Log out of this device", style = Type.heading) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("This removes the account and its vaults from this phone. They stay on your server and on your other " +
                "devices. To come back you sign in with the server address, your master password and your Secret Key.",
                style = Type.body, color = Look.c.muted)
            Gap(Sp.s)
            Field("Master password", password, { password = it; wrong = null }, secret = true)
            wrong?.let { Text(it, style = Type.small, color = Look.c.danger) }
            Gap(Sp.s)
            CheckRow(haveKit, "I have my Secret Key or Emergency Kit", { haveKit = it })
            QuietButton("Save kit…", { state.prove(password, { wrong = it }) { saveKit(it) } },
                enabled = password.isNotEmpty() && state.busy == null)
            if (password.isEmpty()) Muted("To save the kit, enter your master password first.", style = Type.caption)
        } },
        confirmButton = { MainButton("Log out", {
            state.prove(password, { wrong = it }) { proof ->
                dismiss()
                state.logOut(proof)
            }
        }, enabled = password.isNotEmpty() && haveKit && state.busy == null) },
        dismissButton = { QuietButton("Cancel", dismiss) },
    )
}

/** Sync was pressed and the server does not answer: what that means, and Try again. */
@Composable
fun ServerAwayDialog(state: AppState, away: ServerUnreachable) {
    AlertDialog(
        onDismissRequest = { state.serverAway = null }, containerColor = Look.c.card, shape = Radius.dialog,
        title = { Text("Your server can't be reached", style = Type.heading) },
        text = { Column {
            Text("Your vaults are on this phone and work as usual. Your changes go to the server the next time you " +
                "sync.\n\nMost often the phone is not on the server's network or VPN, or the server is off.",
                style = Type.body, color = Look.c.muted)
            Gap()
            Muted(away.url + "\n" + away.detail, style = Type.caption)
        } },
        confirmButton = { MainButton("Try again", { state.serverAway = null; state.sync() }) },
        dismissButton = { QuietButton("Close", { state.serverAway = null }) },
    )
}

/** A sync left a vault out because of an error: which and why, and what the sync did with the others. */
@Composable
fun SyncTroubleDialog(state: AppState, trouble: SyncTrouble) {
    AlertDialog(
        onDismissRequest = { state.syncTrouble = null }, containerColor = Look.c.card, shape = Radius.dialog,
        title = { Text("Not everything was synced", style = Type.heading) },
        text = { Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
            if (trouble.before.isNotEmpty()) {
                Text(trouble.before, style = Type.body, color = Look.c.muted)
                Gap()
            }
            Text(trouble.failed.joinToString("\n\n"), style = Type.body, color = Look.c.danger)
            if (trouble.others.isNotEmpty()) {
                Gap()
                Text("The rest of this sync:\n" + trouble.others.joinToString("\n"), style = Type.body, color = Look.c.muted)
            }
        } },
        confirmButton = { MainButton("Try again", { state.syncTrouble = null; state.sync() }) },
        dismissButton = { QuietButton("Close", { state.syncTrouble = null }) },
    )
}

/** A sync's question: for each entry changed on both sides, which version to keep. */
@Composable
fun ConflictDialog(state: AppState, question: Question) {
    val choices = remember(question) { mutableStateMapOf<String, String>() }
    AlertDialog(
        onDismissRequest = { }, containerColor = Look.c.card, shape = Radius.dialog,
        title = { Text("“${question.vaultName}”: ${question.result.conflicts.size} to decide", style = Type.heading) },
        text = {
            LazyColumn(Modifier.heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(Sp.s)) {
                items(question.result.conflicts, key = { it.id }) { c ->
                    Column(Modifier.fillMaxWidth().clip(Radius.row).background(Look.c.input).padding(Sp.m)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Tile(c.site, 32.dp)
                            Spacer(Modifier.width(Sp.s))
                            Text(c.site.ifEmpty { "(no name)" }, style = Type.bodyBold, color = Look.c.text)
                        }
                        Gap(Sp.xs)
                        Muted(when (c.kind) {
                            "archive" -> "Archived on one side, changed on the other."
                            "purge" -> "Deleted on one side, changed on the other."
                            "missing" -> "Here, but not on the server (an older or other copy there)."
                            else -> "Changed here and on another device."
                        }, style = Type.caption)
                        if (c.local != null && c.remote != null) {
                            val differ = secretspace.core.Entries.changedFields(c.local!!, c.remote!!)
                            if (differ.isNotEmpty()) Muted("Differs in: " + differ.joinToString(", ") {
                                if (it == "site") "name" else if (it == "totp") "2FA" else if (it == "url") "address" else it
                            }, style = Type.caption)
                        }
                        side("Here", c.local)
                        side("On the server", c.remote)
                        val chosen = choices[c.id] ?: Merge.KEEP_BOTH
                        listOf(Merge.KEEP_LOCAL to "Keep this phone's", Merge.KEEP_REMOTE to "Keep the server's",
                            Merge.KEEP_BOTH to "Keep both").forEach { (value, label) ->
                            RadioRow(chosen == value, label) { choices[c.id] = value }
                        }
                    }
                }
            }
        },
        confirmButton = { MainButton("Done", {
            state.answer(question.result.conflicts.associate { it.id to (choices[it.id] ?: Merge.KEEP_BOTH) })
        }) },
        dismissButton = { QuietButton("Later", { state.answer(null) }) },
    )
}

@Composable
private fun side(label: String, entry: Obj?) {
    Muted("$label: " + if (entry == null) "deleted" else
        listOfNotNull(Py.text(entry, "username").takeIf { it.isNotEmpty() },
            Py.text(entry, "updated_at").takeIf { it.isNotEmpty() }?.let { "changed ${Times.long(it)}" },
            Py.text(entry, "updated_by").takeIf { it.isNotEmpty() }?.let { "by $it" },
            if (Py.text(entry, "archived_at").isNotEmpty()) "archived" else null).joinToString(" · "),
        style = Type.caption)
}

/**
 * Settings -> Sync server: the server this account syncs with, or -- for
 * one on this phone only -- putting it on one (the PC's Connect & sync).
 */
@Composable
private fun ServerSettings(state: AppState) {
    val open = state.open ?: return
    val server = open.account.server
    var leaving by remember { mutableStateOf(false) }
    Card {
        SectionLabel("Sync server")
        if (server == null) {
            Text("On this phone only", style = Type.bodyBold, color = Look.c.text)
            Muted("If the phone is lost, broken or reset, its passwords are gone. Put the account on your " +
                "SecretSpace server to keep a copy there and use it on your PCs.")
            Gap(Sp.m)
            QuietButton("Connect to a server…", { state.screen = Screen.Connect })
        } else {
            Text(server.text("url") ?: "", style = Type.bodyBold, color = Look.c.text)
            Muted("Changes go both ways each time you sync." + (open.account.serverVersion?.let {
                "\nSecretSpace Server $it" } ?: ""))
            Gap(Sp.s)
            var atUnlock by remember(open) { mutableStateOf(AccountSync.syncOnUnlock(open.account)) }
            SwitchRow("Sync when I unlock", "On this phone. Questions wait until you press Sync.", atUnlock, true) { on ->
                AccountSync.setSyncOnUnlock(open.account, on)
                atUnlock = on
            }
            var afterChange by remember(open) { mutableStateOf(AccountSync.syncAfterChange(open.account)) }
            SwitchRow("Sync after every change", "On this phone. Questions wait until you press Sync.", afterChange, true) { on ->
                state.setSyncAfterChange(on)
                afterChange = on
            }
            Gap(Sp.s)
            QuietButton("Change address or certificate…", { state.screen = Screen.Connect })
            Gap(Sp.s)
            QuietButton("Stop syncing on this phone", { leaving = true })
            AdminPageLink(state, server.text("url") ?: "")
        }
    }
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false }, containerColor = Look.c.card, shape = Radius.dialog,
        title = { Text("Stop syncing on this phone?", style = Type.heading) },
        text = { Text("The entries stay on this phone and the server keeps its copy, but changes no longer go " +
            "between them. You can connect again later.", style = Type.body, color = Look.c.muted) },
        confirmButton = { MainButton("Stop syncing", { leaving = false; state.disconnect() }) },
        dismissButton = { QuietButton("Cancel", { leaving = false }) },
    )
}

/**
 * Settings -> Sync server -> Server admin (5.1.2, as on the iPhone and the
 * PC): the server's own admin web page, linked only when its `GET /health`
 * lists "admin-web"; asked each time the card shows.
 */
@Composable
private fun AdminPageLink(state: AppState, url: String) {
    val context = LocalContext.current
    LaunchedEffect(state.open, url) { state.checkAdminPage() }
    when (state.adminPage) {
        is AdminPage.Link -> {
            Rule()
            Text("Server admin", style = Type.bodyBold, color = Look.c.text)
            Muted("Accounts, vaults, sign-up and the log are managed on the server's own web page, " +
                "with its admin password.", style = Type.caption)
            LinkButton("Open server admin page", { state.openAdminPage(context) })
        }
        AdminPage.Off -> {
            Rule()
            Text("Server admin", style = Type.bodyBold, color = Look.c.text)
            Muted(AdminPage.OFF_TEXT, style = Type.caption)
        }
        AdminPage.Hidden -> {}
    }
}

/**
 * Settings -> Post-quantum: a status line (SecretSpace 5.0, DESIGN-PQC.md §14
 * item 1; the 1.1 - 1.3 switch is gone: post-quantum is always on).
 */
@Composable
private fun PqSettings(state: AppState) {
    val open = state.open ?: return
    @Suppress("UNUSED_VARIABLE") val redraw = state.version
    Card {
        SectionLabel("Post-quantum")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Post-quantum protection", style = Type.bodyBold, color = Look.c.text)
                Muted(open.pqHint(), style = Type.small)
            }
            Spacer(Modifier.width(Sp.m))
            Text("On", style = Type.bodyBold, color = Look.c.green)
        }
        Gap(Sp.xs)
        Muted("Vault keys wrapped with X25519 + ML-KEM-768 together; your post-quantum keys are signed with ML-DSA-65.",
            style = Type.caption)
    }
}

/**
 * Put an account that is on this phone only on a server: the address, its
 * certificate and the sign-up code -- or no code, if the account is on that
 * server already.
 */
@Composable
fun ConnectScreen(state: AppState) {
    val open = state.open ?: return
    val editing = open.account.server
    var url by remember { mutableStateOf(editing?.text("url") ?: "https://") }
    var certificate by remember { mutableStateOf<Uri?>(null) }
    var code by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        state.away = false
        if (it != null) certificate = it
    }
    Page(if (editing != null) "Server address or certificate" else "Connect to a server", { state.screen = Screen.Settings }) {
        Body {
            Muted(if (editing != null) "Change one or both — no sign-up code needed; your vaults stay in step. " +
                "Leave the certificate unchosen to keep the one this phone has." else
                "“${open.account.username}” is made on your SecretSpace server with this Secret Key and master " +
                "password, then synced. Your PCs can then sign in to it.", style = Type.body)
            Gap(Sp.m)
            Card {
                Field("Server address", url, { url = it }, keyboard = KeyboardType.Uri,
                    supporting = "As on the PC, e.g. https://10.10.10.3:59872")
                CertificatePicker(certificate) { state.away = true; pick.launch(arrayOf("*/*")) }
                Field("Sign-up code", code, { code = it }, secret = true,
                    supporting = "The server's token: on the server, sudo secretspace-setup show-token. " +
                        "Leave it empty if the account is on that server already.")
            }
            Gap(Sp.l)
            MainButton(if (editing != null) "Save & sync" else "Connect & sync", {
                if (editing != null && url.trim().trimEnd('/') == editing.text("url") && certificate == null && code.isBlank()) {
                    state.screen = Screen.Settings
                    state.say("Nothing changed")
                } else state.connect(url, certificate, code)
            }, Modifier.fillMaxWidth(), enabled = state.busy == null && url.length > 8)
        }
    }
}

/** Settings -> Security: unlock with fingerprint (as Windows Hello on the PC), and autofill. */
@Composable
private fun SecuritySettings(state: AppState) {
    val open = state.open ?: return
    val username = open.account.username
    val activity = LocalActivity.current as FragmentActivity
    @Suppress("UNUSED_VARIABLE") val redraw = state.version
    var on by remember(username) { mutableStateOf(Biometric.isOn(activity, username)) }
    var asking by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    val why = Biometric.whyNot(activity)
    Card {
        SectionLabel("Security")
        SwitchRow("Unlock with fingerprint", why ?: ((if (Biometric.pinAllowed) "Your fingerprint, face or the phone's " +
            "PIN opens this account, also when SecretSpace starts — so can anyone who knows the phone's PIN." else
            "Your fingerprint opens this account, also when SecretSpace starts.") + " The master password stays " +
            "sealed to this phone's secure hardware, on this phone only."), on, on || why == null) { want ->
            if (!want) {
                Biometric.turnOff(activity, username)
                on = false
            } else {
                password = ""
                asking = true
            }
        }
        Rule()
        Text("Lock", style = Type.bodyBold, color = Look.c.text)
        Muted("When SecretSpace is away from the screen. Locking does not clear a password you copied: that " +
            "clears after 30 seconds.", style = Type.caption)
        Prefs.LOCK_CHOICES.forEach { m -> RadioRow(Prefs.lockMinutes == m, Prefs.lockLabel(m)) { Prefs.setLockMinutes(activity, m) } }
        Rule()
        val autofill = activity.getSystemService(AutofillManager::class.java)
        val ours = autofill?.hasEnabledAutofillServices() == true
        Row(Modifier.padding(vertical = Sp.s), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Autofill", style = Type.bodyBold, color = Look.c.text)
                Muted(when {
                    autofill == null || !autofill.isAutofillSupported -> "This phone does not offer autofill to apps."
                    ours -> "On: SecretSpace offers your logins in apps and browsers that support Android's autofill."
                    else -> "Let SecretSpace fill in logins in other apps and browsers: choose it as the autofill service."
                })
            }
            if (autofill?.isAutofillSupported == true) {
                Spacer(Modifier.width(Sp.m))
                QuietButton(if (ours) "Change" else "Turn on", {
                    // Android's own settings: that is leaving the app, so it locks if left there.
                    try {
                        activity.startActivity(Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE,
                            Uri.parse("package:" + activity.packageName)))
                    } catch (e: Exception) {
                        state.say("Open Android's settings → Passwords & accounts → Autofill service, and choose SecretSpace.")
                    }
                })
            }
        }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false }, containerColor = Look.c.card, shape = Radius.dialog,
        title = { Text("Unlock with fingerprint", style = Type.heading) },
        text = { Column {
            Text("Enter the master password of “$username” to turn it on.", style = Type.body, color = Look.c.muted)
            Gap(Sp.s)
            Field("Master password", password, { password = it }, secret = true)
        } },
        confirmButton = { MainButton("Turn on", {
            if (!open.account.checkPassword(password)) return@MainButton state.say("That is not the master password.")
            asking = false
            state.away = true
            Biometric.turnOn(activity, username, password, {
                state.away = false
                on = true
                state.say("Unlock with fingerprint is on")
            }, { error ->
                state.away = false
                on = false
                if (error != null) state.say(error)
            })
        }) },
        dismissButton = { QuietButton("Cancel", { asking = false }) },
    )
}

/** Settings -> Appearance (the PC's "Light or dark"). */
@Composable
private fun AppearanceSettings() {
    val context = LocalContext.current
    Card {
        SectionLabel("Appearance")
        Prefs.APPEARANCES.forEach { (value, label) ->
            RadioRow(Prefs.appearance == value, label) { Prefs.setAppearance(context, value) }
        }
    }
}

/** Settings -> Updates in a build from an app store: the store updates the app, nothing is asked or offered here. */
@Composable
private fun StoreUpdates() {
    Card {
        SectionLabel("Updates")
        Text("SecretSpace ${AppVersion.VERSION}", style = Type.bodyBold, color = Look.c.text)
        Muted(Updates.STORE_TEXT, style = Type.caption)
    }
}

/** Settings -> Updates (the PC's update check): asked of GitHub only when you want; the browser downloads the APK. */
@Composable
private fun UpdateSettings(state: AppState) {
    val context = LocalContext.current
    Card {
        SectionLabel("Updates")
        state.newerRelease?.let { r ->
            Text("SecretSpace ${r.version} is available", style = Type.bodyBold, color = Look.c.text)
            Gap(Sp.xs)
            val apk = r.download
            if (apk != null) {
                MainButton("Download ${r.version}", { openLink(context, apk) })
                Gap(Sp.xs)
                Muted("Your browser downloads the APK. Open it from the notification or Downloads to install: it " +
                    "updates SecretSpace and keeps your accounts. Android may ask you once to allow installs from " +
                    "your browser.", style = Type.caption)
                Gap(Sp.xs)
                LinkButton("What is new in ${r.version}", { openLink(context, r.page) })
            } else MainButton("Open its page", { openLink(context, r.page) })
            Gap(Sp.s)
        }
        Muted("One request to GitHub for this app's releases; it sends nothing about you or your vaults. A newer " +
            "version is downloaded by your browser: installing it stays your choice.", style = Type.caption)
        Gap(Sp.s)
        QuietButton("Check for a new version", { state.checkForUpdate() }, enabled = state.busy == null)
        Gap(Sp.s)
        SwitchRow("Check when SecretSpace starts", "Off until you turn it on.", Prefs.checkUpdates, true) {
            Prefs.setCheckUpdates(context, it)
        }
    }
}
