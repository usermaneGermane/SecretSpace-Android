package io.github.usermanegermane.secretspace.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.usermanegermane.secretspace.AppState
import io.github.usermanegermane.secretspace.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import secretspace.core.AccountStore
import secretspace.core.AccountSync

/** Is there still somebody to decide about? Whoever is confirmed or picked to go is settled. */
fun membersLeft(found: List<AccountSync.MemberToCheck>, removing: Set<String>): List<String> =
    found.filter { !it.confirmed && it.username !in removing }.map { it.username }

/**
 * "Check the members of this vault" (5.4.0): the server keeps the list of
 * members, so before a new key goes out the owner confirms each of them for
 * this vault, by the fingerprint, or takes them out. ``remove``: who was
 * about to be removed when somebody else turned out not to be confirmed;
 * ``newKey``: the user asked for a new key, which follows.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CheckMembersScreen(state: AppState, vaultId: String, remove: String?, newKey: Boolean) {
    val open = state.open ?: return
    if (vaultId !in open.data) return
    val name = open.account.vaultFile(vaultId).name
    val owner = open.account.vaultRole(vaultId) == AccountStore.ROLE_OWNER
    var found by remember(vaultId) { mutableStateOf<List<AccountSync.MemberToCheck>?>(null) }
    var removing by remember(vaultId) { mutableStateOf(setOfNotNull(remove)) }
    var asked by remember(vaultId) { mutableStateOf(false) }
    LaunchedEffect(vaultId, state.busy == null) {
        if (!asked && state.busy == null) {
            asked = true
            state.run("Asking the server…") { found = withContext(Dispatchers.IO) { open.membersToCheck(vaultId) } }
        }
    }
    Page("Check the members", { state.screen = Screen.Members(vaultId) }) {
        Body {
            Text("Check the members of this vault", style = Type.heading, color = Look.c.text)
            Gap(Sp.s)
            Muted("“$name” gets a new key only for people you confirmed on this phone. The server keeps the list of " +
                "members, so make sure nobody was added to it. Ask each person to open Vaults → Members in their " +
                "SecretSpace and read you the fingerprint at the top, in person or on the phone.")
            Gap()
            val list = found
            if (list == null) Muted(if (state.busy != null) "Asking the server…" else "The members are not known: the " +
                "server did not answer.")
            else list.forEach { m ->
                CheckCard(m, m.username in removing, state.busy == null, confirm = {
                    state.run("Saving…") {
                        found = withContext(Dispatchers.IO) {
                            open.confirmMember(vaultId, m.keys!!)
                            open.membersToCheck(vaultId)
                        }
                    }
                }, remove = { removing = if (m.username in removing) removing - m.username else removing + m.username })
                Gap(Sp.s)
            }
            if (list != null && owner) {
                val left = membersLeft(list, removing)
                Gap(Sp.s)
                if (left.isNotEmpty()) Muted("Still to check: ${left.joinToString(", ")}.")
                Gap(Sp.s)
                val go = {
                    state.run("Changing the key…") {
                        withContext(Dispatchers.IO) { open.changeKey(vaultId, removing) }
                        state.screen = Screen.Members(vaultId)
                        state.say(if (removing.isEmpty()) "“$name” has a new key" else
                            "Removed ${removing.joinToString(", ")}; “$name” has a new key")
                    }
                }
                val ready = left.isEmpty() && state.busy == null
                if (removing.isEmpty() && !newKey) MainButton("Done", {
                    state.change("Saving…") { o ->
                        o.membersChecked(vaultId)
                        state.screen = Screen.Members(vaultId)
                        state.say("Members of “$name” checked")
                    }
                }, Modifier.fillMaxWidth(), enabled = ready)
                else if (removing.isEmpty()) MainButton("Give the vault its new key", go, Modifier.fillMaxWidth(), enabled = ready)
                else DangerButton("Remove ${removing.joinToString(", ")} and change the key", go, Modifier.fillMaxWidth(),
                    enabled = ready)
                Gap(Sp.xs)
                if (newKey || removing.isNotEmpty()) Muted("The vault is synced first. Whoever is removed can open nothing that is written from then on.",
                    style = Type.caption)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CheckCard(m: AccountSync.MemberToCheck, removing: Boolean, idle: Boolean, confirm: () -> Unit, remove: () -> Unit) {
    val keys = m.keys
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(m.username, 40.dp)
            Spacer(Modifier.width(Sp.m))
            Column(Modifier.weight(1f)) {
                Text(m.username, style = Type.bodyBold, color = Look.c.text)
                Text(roleLabel(m.role) + "  ·  " + when {
                    removing -> "to be removed"
                    m.confirmed -> "confirmed for this vault"
                    else -> "not confirmed for this vault"
                }, style = Type.small, color = if (removing) Look.c.danger else if (m.confirmed) Look.c.green else Look.c.warn)
            }
        }
        if (keys != null) {
            Gap(Sp.s)
            if (keys.status == "changed") {
                Text("Warning: the server now gives DIFFERENT keys for ${m.username} than this phone has seen before. " +
                    "That happens when an account was deleted and made again, or when someone is pretending to be " +
                    "${m.username}.", style = Type.small, color = Look.c.danger)
                Gap(Sp.s)
            }
            SectionLabel("${m.username}'s fingerprint must be")
            Text(keys.fingerprint, style = Type.mono, color = Look.c.text)
        } else {
            Gap(Sp.s)
            Text(m.problem, style = Type.small, color = Look.c.warn)
        }
        FlowRow(Modifier.fillMaxWidth()) {
            if (keys != null && !m.confirmed && !removing) LinkButton("It matches, keep", { if (idle) confirm() })
            LinkButton(if (removing) "Do not remove" else "Remove", { if (idle) remove() }, muted = true)
        }
    }
}
