package io.github.usermanegermane.secretspace

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import secretspace.core.AccountServer
import secretspace.core.AdminPage
import secretspace.core.Disk.text
import secretspace.core.AccountStore
import secretspace.core.AccountSync
import secretspace.core.AutoSync
import secretspace.core.Merge
import secretspace.core.NeedsConversion
import secretspace.core.NewAccount
import secretspace.core.OnlyHere
import secretspace.core.OpenAccount
import secretspace.core.CryptoError
import secretspace.core.DeviceSecretStore
import secretspace.core.Lockout
import secretspace.core.LoginFailed
import secretspace.core.LoginForgotten
import secretspace.core.MasterProof
import secretspace.core.Recovery
import secretspace.core.SecretKeyNeeded
import secretspace.core.ServerUnreachable
import secretspace.core.Unsynced
import java.io.File

/** Where the app is. */
sealed interface Screen {
    data object Welcome : Screen
    data object SignIn : Screen
    data object Create : Screen
    data object CreateKit : Screen
    data object CreateWords : Screen
    data object CreateCheck : Screen
    data class Unlock(val username: String) : Screen
    data object Vault : Screen
    data class Entry(val vaultId: String, val entryId: String) : Screen
    data class Edit(val vaultId: String, val entryId: String?) : Screen
    data class History(val vaultId: String, val entryId: String) : Screen
    data class Archive(val vaultId: String) : Screen
    data object Settings : Screen
    data object Vaults : Screen
    data class Members(val vaultId: String) : Screen
    /** "Check the members of this vault"; ``remove``: who was to go, or null; ``newKey``: a Change key waits for it. */
    data class CheckMembers(val vaultId: String, val remove: String? = null, val newKey: Boolean = false) : Screen
    data class Activity(val vaultId: String) : Screen
    data object NewPhrase : Screen
    data class Recover(val username: String) : Screen
    data object RecoverPassword : Screen
    data object RecoverKit : Screen
    data class ServerLog(val vaultId: String) : Screen
    data object Connect : Screen
}

/** A new account on its way: made in memory, not on the server or this phone yet. No ``url``: phone only. */
class Creating(val url: String?, val caFile: String, var code: String, val made: NewAccount)

/** A sync stopped on a vault with conflicts, waiting for the user's choices. */
class Question(val vaultName: String, val result: Merge.Result, val answer: CompletableDeferred<Map<String, String>?>)

/**
 * The app's one state: what is open, which screen shows, what is running.
 * Compose reads the mutable fields; ``version`` changes whenever the open
 * account's data does, so lists that read it are drawn again.
 */
class AppState(private val context: Context) {
    val home = File(context.filesDir, "home")
    val store = AccountStore(home, DeviceSecretStore(keystoreDeviceKeys(context)))
    /** May the app reach a server on the local network (Android 17)? Checked before every connection to one. */
    val local = LocalAccess(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    var open by mutableStateOf<OpenAccount?>(null)
        private set
    var screen by mutableStateOf<Screen>(Screen.Welcome)
    var vaultId by mutableStateOf<String?>(null)
    var busy by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    var question by mutableStateOf<Question?>(null)
        private set
    /** The open account's one notice that its Secret Key is now locked to this phone too (5.1.7) is still to be read. */
    val phoneLockNotice: Boolean get() = open?.let { it.account.username in Prefs.phoneLockNotices } == true
    /** The open account's vaults and contacts on this phone are damaged (Account.namesDamaged): the dialog about it is up. */
    var namesNotice by mutableStateOf(false)
        private set
    var creating by mutableStateOf<Creating?>(null)
        private set
    /** A recovery on its way: the keyset opened with the words, then the new keys made (not written yet). */
    var recovering by mutableStateOf<Recovery.Opened?>(null)
        private set
    var recovered by mutableStateOf<Recovery.Pending?>(null)
        private set
    /** A new phrase being shown, not saved yet. */
    var newPhrase by mutableStateOf<Recovery.NewPhrase?>(null)
        private set
    /** The delay after wrong master passwords (the PC's lockout). */
    val lockout = Lockout(File(home, "unlock_failures.json"),
        boot = { Settings.Global.getLong(context.contentResolver, Settings.Global.BOOT_COUNT, 0L) },
        clock = { SystemClock.elapsedRealtime() / 1000 })
    var version by mutableIntStateOf(0)
        private set
    /** The server did not answer when it was last asked (the account's line says so). */
    var offline by mutableStateOf(false)
        private set
    /** The dialog after a press of Sync that found no server. */
    var serverAway by mutableStateOf<ServerUnreachable?>(null)
    /** The dialog after a sync that left a vault out because of an error. */
    var syncTrouble by mutableStateOf<SyncTrouble?>(null)

    /** The server says it does not know the account's login any more: the question is up ([LoginQuestion]). */
    var loginQuestion by mutableStateOf<LoginQuestion?>(null)
        private set

    /** The account a wrong master password was just typed for, and what was wrong (the login card says it). */
    var unlockError by mutableStateOf<Pair<String, String>?>(null)
    /** "Log out of this device": something may be only here, so the user is asked once more. */
    var onlyHere by mutableStateOf<OnlyHere?>(null)
        private set

    /** "Synced 14:05", "Offline · synced 14:05", "Not synced yet, will try again" or "On this phone only". */
    val whereText: String get() {
        version                                                // read: a sync that ended draws the line again
        val account = open?.account
        if (account?.server == null) return "On this phone only"
        auto.note?.let { return it.text }
        return secretspace.core.Times.synced(Prefs.lastSynced(context, account.username), offline)
    }

    /** A sync went through: the account's line says when. Not while something of it still waits. */
    private fun synced(account: OpenAccount, report: OpenAccount.SyncReport? = null) {
        offline = false
        if (report != null && !SyncSummary.complete(report)) return
        Prefs.setLastSynced(context, account.account.username, java.time.Instant.now().toString())
    }

    /** When the app went to the background; it locks if it stays there too long. */
    private var leftAt: Long? = null
    /** A picker or the camera is in front: that does not lock the app at once ([AwayRules.PICKER_MS]). */
    var away = false

    init {
        AccountServer.beforeContact = local::check
        home()
        if (Updates.atStart(Prefs.checkUpdates)) checkForUpdate(quiet = true)
    }

    /** The first screen: an account's unlock, or the welcome when this phone has none. */
    fun home() {
        val accounts = store.listAccounts()
        screen = if (accounts.isEmpty()) Screen.Welcome else Screen.Unlock(accounts.first())
    }

    fun changed() {
        version++
    }

    fun say(text: String) {
        message = text
    }

    /**
     * Run ``work`` off the main thread with a line saying what is happening; errors become the message.
     * One thing at a time: with the account open, what is asked for meanwhile is refused in words.
     * ``again``: does the same once more, now registering the login again; asked first when the
     * server has forgotten it ([LoginForgotten]). Without it that is a message like any other.
     * ``after``: once this one is over, whatever it ended in; only there may another one start.
     */
    fun run(what: String, again: (() -> Unit)? = null, after: () -> Unit = {}, work: suspend () -> Unit) {
        busy?.let {
            if (open != null) say(stillRunning(it))
            return
        }
        busy = what
        val account = open
        scope.launch {
            try {
                work()
            } catch (e: LocalNetworkRefused) {
                if (!e.dropped) local.refused = true
            } catch (e: LoginForgotten) {
                if (again == null) message = e.message
                else if (open === account) loginQuestion = LoginQuestion(again)      // not over the lock screen
            } catch (e: Exception) {
                if (e is ServerUnreachable && open != null) offline = true
                message = e.message ?: e.javaClass.simpleName
            } finally {
                busy = null
                changed()
            }
            after()
        }
    }

    // ------------------------------------------------------------------ getting in
    /** The account that was open last. A sync it was locked over may still be ending. */
    private var last: OpenAccount? = null

    /** Before an account is read from this phone again: that sync writes nothing any more (6.0.1). */
    private suspend fun closeLast() {
        val before = last ?: return
        last = null
        withContext(Dispatchers.IO) { before.account.close() }
    }

    fun signIn(url: String, certificate: Uri?, username: String, password: String, kit: String,
               registerAgain: Boolean = false, onNeedsKit: () -> Unit): Unit = run("Signing in…",
        again = { signIn(url, certificate, username, password, kit, registerAgain = true, onNeedsKit) }) {
        val ca = withContext(Dispatchers.IO) { certificate?.let { keepCertificate(it, url) } ?: "" }
        closeLast()
        try {
            val signed = withContext(Dispatchers.Default) {
                AccountSync.signIn(store, url.trim(), ca, username.trim(), password, kit.ifBlank { null },
                    registerAgain)
            }
            val account = OpenAccount(signed.account)
            synced(account)                                    // signing in brought everything
            opened(account, password)
        } catch (e: SecretKeyNeeded) {
            onNeedsKit()
            throw e
        } catch (e: NeedsConversion) {
            throw e
        }
    }

    // ------------------------------------------------------------------ a new account
    /**
     * Step 1: the server answers (if there is one) and the keys are made;
     * nothing is written yet. A null ``url`` is an account on this phone only.
     */
    fun startCreate(url: String?, certificate: Uri?, code: String, username: String, password: String) =
        run("Making the account's keys…") {
            val address = url?.trim()
            val ca = if (address == null) "" else
                withContext(Dispatchers.IO) { certificate?.let { keepCertificate(it, address) } ?: "" }
            val made = withContext(Dispatchers.Default) {
                if (address != null) AccountServer(address, ca).checkApi()   // a wrong address or certificate shows now
                NewAccount.prepare(store, username.trim(), password)
            }
            creating = Creating(address, ca, code, made)
            screen = Screen.CreateKit
        }

    fun saveKit(uri: Uri) {
        val c = creating ?: return
        run("Saving the Emergency Kit…") {
            withContext(Dispatchers.IO) {
                context.contentResolver.openOutputStream(uri, "wt").use { out ->
                    requireNotNull(out) { "That file cannot be written." }
                    out.write(c.made.emergencyKitText(c.url).toByteArray(Charsets.UTF_8))
                }
            }
            say("Emergency Kit saved — print it or keep it offline")
        }
    }

    /** The last step: on the server, then on this phone, then open, with a first Sync. Or this phone only. */
    fun finishCreate(code: String) {
        val c = creating ?: return
        c.code = code
        val url = c.url
        if (url == null) return run("Creating the account…") {
            closeLast()
            val account = withContext(Dispatchers.IO) { c.made.createHere(store) }
            creating = null
            opened(OpenAccount(account), null)
            say("Account “${account.username}” created on this phone. To keep a copy on your server, " +
                "see Settings → Sync server.")
        }
        run("Creating the account…") {
            closeLast()
            val account = withContext(Dispatchers.Default) { c.made.createOn(store, url, c.caFile, code) }
            creating = null
            val open = OpenAccount(account)
            opened(open, null)
            try {
                val report = syncNow(open)
                if (report.failed.isEmpty()) say("Account “${account.username}” created and on the server")
                else tell(open, report, "Account “${account.username}” created. ")
            } catch (e: Exception) {
                say("Account “${account.username}” created. Sync did not run yet: ${e.message}")
            }
        }
    }

    fun cancelCreate() {
        creating = null
        home()
    }

    /** The server's certificate, copied into the app's own files (the account keeps its path). */
    private fun keepCertificate(uri: Uri, url: String): String {
        val folder = File(context.filesDir, "servers").apply { mkdirs() }
        val name = url.substringAfter("://").substringBefore('/').replace(Regex("[^A-Za-z0-9.-]"), "_")
        val target = File(folder, "$name.crt")
        context.contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "That certificate file cannot be read." }
            target.outputStream().use { input.copyTo(it) }
        }
        return target.path
    }

    fun unlock(username: String, password: String, kit: String?, onNeedsKit: () -> Unit) = run("Unlocking…") {
        val wait = lockout.remaining(username)
        if (wait > 0) {
            unlockError = username to waitText(wait)
            return@run
        }
        closeLast()
        try {
            val account = withContext(Dispatchers.Default) { store.unlock(username, password, kit) }
            lockout.reset(username)
            opened(OpenAccount(account), password)
        } catch (e: SecretKeyNeeded) {
            onNeedsKit()
            throw e
        } catch (e: CryptoError) {
            val now = lockout.recordFailure(username)
            unlockError = username to (e.message ?: "Wrong master password or Secret Key.") + tryAgainText(now)
        }
    }

    private fun waitText(seconds: Int) = "Too many wrong tries. Wait $seconds seconds, then try again."
    private fun tryAgainText(seconds: Int) = if (seconds > 0) " Wait $seconds seconds before the next try." else ""

    /**
     * "Changed it on another device?" (6.0.1): the account on this phone opens
     * with the master password it has on its server. ``old`` or ``kit`` opens
     * the Secret Key kept here. ``wrong`` gets what went wrong; nothing was
     * changed then. ``onRefused``: the server took neither; ``done``: the dialog may go.
     */
    fun passwordFromServer(username: String, new: String, old: String, kit: String?, registerAgain: Boolean = false,
                           onNeedsKit: () -> Unit, onRefused: () -> Unit, done: () -> Unit, wrong: (String) -> Unit): Unit =
        run("Asking your server…", again = {
            passwordFromServer(username, new, old, kit, registerAgain = true, onNeedsKit, onRefused, done) { say(it) }
        }) {
            try {
                val wait = if (kit == null) lockout.remaining(username) else 0
                if (wait > 0) return@run wrong(waitText(wait))
                closeLast()
                val account = withContext(Dispatchers.Default) {
                    AccountSync.passwordFromServer(store, username, new, old, kit, registerAgain)
                }
                lockout.reset(username)
                done()
                opened(OpenAccount(account), new, bringUnsynced = true)
            } catch (e: AccountSync.WrongOldPassword) {
                wrong(e.message + tryAgainText(lockout.recordFailure(username)))
            } catch (e: SecretKeyNeeded) {
                onNeedsKit()
                wrong(e.message ?: "")
            } catch (e: LoginFailed) {
                onRefused()
                wrong(e.message ?: "")
            } catch (e: LoginForgotten) {
                done()
                throw e                                 // the same question as at any other sign-in
            } catch (e: LocalNetworkRefused) {
                done()
                throw e
            } catch (e: Exception) {
                wrong(e.message ?: e.javaClass.simpleName)
            }
        }

    // ------------------------------------------------------------------ the master password and the phrase
    /** Settings -> Change master password: the server first, then this phone; the fingerprint keeps working. */
    fun changePassword(current: String, new: String, done: () -> Unit) {
        val account = open?.account ?: return
        run("Changing the master password…") {
            withContext(Dispatchers.Default) {
                if (!account.checkPassword(current)) throw IllegalArgumentException("That is not the current master password.")
                AccountSync.changePassword(account, new)
            }
            Biometric.remember(context, account.username, new)
            done()
            say(if (account.server != null) "Master password changed, here and on the server. Your other devices " +
                "sign in again with the new one." else "Master password changed")
        }
    }

    /** Read: never shown again for this account. */
    fun phoneLockNoticeRead() {
        open?.let { Prefs.phoneLockNoticeRead(context, it.account.username) }
    }

    /** "Not now": the account stays as it is, the Personal vault open; Sync and the next unlock say it again. */
    fun namesNoticeLater() {
        namesNotice = false
    }

    /** "Start again": the damaged list goes; the server's vaults come back, and every contact is new. */
    fun forgetNames() {
        val account = open ?: return
        namesNotice = false
        run("Starting again…") {
            withContext(Dispatchers.IO) { account.account.forgetNames() }
            if (account.account.server == null) say("Done. This phone knows your Personal vault only.")
            else try {
                tell(account, syncNow(account), "Done. Compare your contacts' fingerprints again.\n")
            } catch (e: Exception) {
                say("Done. Sync did not run yet: ${e.message}")
            }
        }
    }

    fun startNewPhrase(proof: MasterProof) {
        if (open?.account !== proof.account) return
        newPhrase = Recovery.NewPhrase(proof)
        screen = Screen.NewPhrase
    }

    fun saveNewPhrase() {
        val fresh = newPhrase ?: return
        run("Saving the new phrase…") {
            withContext(Dispatchers.IO) { fresh.save() }
            newPhrase = null
            screen = Screen.Settings
            say("New recovery phrase saved. The old one opens nothing any more.")
        }
    }

    fun dropNewPhrase() {
        newPhrase = null
        screen = Screen.Settings
    }

    /** Forgot your master password? Step 1: the words open the account's keys (from the server if not here). */
    fun startRecovery(username: String, phrase: String, url: String, certificate: Uri?) = run("Checking the words…") {
        val address = url.trim().takeIf { it.length > 8 } ?: ""
        val ca = if (address.isEmpty()) "" else withContext(Dispatchers.IO) {
            certificate?.let { keepCertificate(it, address) } ?: ""
        }
        recovering = withContext(Dispatchers.Default) { Recovery.openWithPhrase(store, username, phrase, address, ca) }
        screen = Screen.RecoverPassword
    }

    /** Step 2: the new keys under the new password, a new phrase and kit; nothing written yet. */
    fun prepareRecovery(password: String) {
        val opened = recovering ?: return
        run("Making the new keys…") {
            recovered = withContext(Dispatchers.Default) { Recovery.prepare(opened, password) }
            screen = Screen.RecoverKit
        }
    }

    /** Step 3: written (the server first), and the account opens. */
    fun finishRecovery() {
        val pending = recovered ?: return
        run("Recovering the account…") {
            closeLast()
            val account = withContext(Dispatchers.Default) { pending.save(store) }
            lockout.reset(account.username)
            recovering = null
            recovered = null
            opened(OpenAccount(account), pending.password)
            say("Account recovered. Use the new master password from now on" +
                if (account.server != null) "; your other devices sign in again with it and the new Emergency Kit." else ".")
        }
    }

    fun cancelRecovery() {
        recovering = null
        recovered = null
        home()
    }

    /** Write ``text`` to a file the user picked (an Emergency Kit). */
    fun saveText(uri: Uri, text: String, done: String) = run("Saving…") {
        withContext(Dispatchers.IO) {
            context.contentResolver.openOutputStream(uri, "wt").use { out ->
                requireNotNull(out) { "That file cannot be written." }
                out.write(text.toByteArray(Charsets.UTF_8))
            }
        }
        say(done)
    }

    /**
     * The fingerprint gave the password back. A wrong one (changed on another device and synced)
     * is dropped, on this phone too, but unlocking with fingerprint stays on: the master password
     * is asked for, and unlocking with it seals the new one (also for the next start). Any other
     * error is shown, and the sealed copy kept.
     */
    fun unlockWithFingerprint(username: String, password: String) = run("Unlocking…") {
        closeLast()
        val account = try {
            withContext(Dispatchers.Default) { store.unlock(username, password) }
        } catch (e: CryptoError) {
            Biometric.forget(context, username)
            throw IllegalStateException("The master password was changed. Enter the new one.")
        }
        opened(OpenAccount(account), password)
    }

    private suspend fun opened(account: OpenAccount, password: String?, bringUnsynced: Boolean = false) {
        unlockError = null
        if (password != null) Biometric.remember(context, account.account.username, password)
        if (account.account.secretKeyUpgraded) Prefs.phoneLockNoticeDue(context, account.account.username)
        val unreadable = withContext(Dispatchers.IO) {
            val bad = account.load()
            if (!account.account.namesDamaged) {          // else only Personal is known: nothing is tidied up
                account.autoPurge()
                account.finishMoves()
            }
            bad
        }
        open = account
        vaultId = account.account.personalId
        screen = Screen.Vault
        if (unreadable.isNotEmpty()) say("Could not read: " + unreadable.joinToString(", "))
        val newer = account.vaults().filter { it.newerAppText.isNotEmpty() }
        if (newer.isNotEmpty()) say("Read only here: “${newer.first().name}” — update to ${newer.first().newerAppText}")
        namesNotice = account.account.namesDamaged
        if (account.account.namesDamaged) return           // the dialog says it; nothing syncs until it is settled
        if (account.account.server == null) return
        val left = withContext(Dispatchers.IO) { goesByItself(account) }
        if (open !== account) return
        if (AccountSync.syncOnUnlock(account.account) || bringUnsynced) {
            // As on the PC: by itself after the unlock; questions wait until Sync is pressed. Beside the user (6.0.1).
            scope.launch { syncQuietly(account, afterUnlock = true) }
        } else if (left && AccountSync.syncAfterChange(account.account)) {
            // The app was closed or locked before the last changes went: once now.
            auto.leftOver(SystemClock.elapsedRealtime())
            watch()
        } else {
            // Always, setting or not (owner, 2026-11-30): a vault this account was removed from goes now.
            checkMembership(account)
        }
    }

    // ------------------------------------------------------------------ syncing by itself (6.0.1)
    /** "Sync after every change": when. It says nothing to the screen but through [whereText]. */
    private var auto = AutoSync()
    private var watcher: Job? = null

    /** Is something here that a sync can bring to the server without a question? */
    private fun goesByItself(account: OpenAccount): Boolean = try {
        Unsynced.of(account).any { it.byItself }
    } catch (e: Exception) {
        false
    }

    /** The user saved something: it goes to the server a moment later. */
    private fun noteChange(account: OpenAccount) {
        if (account.account.server == null || account.account.namesDamaged ||
            !AccountSync.syncAfterChange(account.account)) return
        scope.launch {
            val left = withContext(Dispatchers.IO) { goesByItself(account) }
            if (!left || open !== account) return@launch
            auto.changed(SystemClock.elapsedRealtime())
            watch()
        }
    }

    /** Settings -> Sync after every change. Turned on: what waited goes now. */
    fun setSyncAfterChange(on: Boolean) {
        val account = open ?: return
        AccountSync.setSyncAfterChange(account.account, on)
        if (on) noteChange(account)
        else {
            watcher?.cancel()
            auto.stop()
        }
        changed()
    }

    /** Wait for the moment [auto] names, then for a moment nobody is typing or being asked something. */
    private fun watch() {
        watcher?.cancel()
        watcher = scope.launch {
            while (true) {
                val account = open ?: return@launch
                val now = SystemClock.elapsedRealtime()
                val wait = auto.dueIn(now) ?: return@launch
                // Away for so long that it locks when it comes back: the rest goes after that unlock.
                if (AwayRules.locks(leftAt, now, Prefs.lockMinutes, away)) return@launch
                if (wait > 0) delay(wait)
                else if (!quietMoment()) delay(QUIET_MS)
                else {
                    // on its own: a later change starts this watch again, not the sync
                    scope.launch { syncQuietly(account, afterUnlock = false) }
                    return@launch
                }
            }
        }
    }

    /** No form, no dialog and nothing else running. */
    private fun quietMoment(): Boolean = busy == null && question == null && loginQuestion == null && serverAway == null &&
        syncTrouble == null && onlyHere == null && !namesNotice && !phoneLockNotice && local.prompt == null && !local.refused &&
        OpenDialogs.none && AutoSyncRules.mayRunOn(screen)

    /**
     * A sync nobody pressed for: the user goes on meanwhile, and what they save
     * stays ([OpenAccount.sync]). No question, no "Syncing…", no word when it
     * went well. ``afterUnlock``: "Sync when I unlock", which says a little more.
     */
    private suspend fun syncQuietly(account: OpenAccount, afterUnlock: Boolean) {
        if (open !== account || account.account.server == null) return
        val mine = auto
        mine.started()
        val moment = if (afterUnlock) LocalAccessRules.Moment.AFTER_UNLOCK else LocalAccessRules.Moment.NEVER_ASK
        var how = AutoSync.Ended.DONE
        var text: String? = null
        var news = emptyList<String>()
        try {
            val report = withContext(Dispatchers.IO) { local.quietly(moment) { account.sync { _, _ -> null } } }
            if (open !== account) return                   // locked meanwhile: the lock screen names no vault
            synced(account, report)
            val listed = vaultListLines(report)
            news = if (afterUnlock) listed else SyncSummary.lostVaults(report)
            if (report.failed.isNotEmpty()) how = AutoSync.Ended.ERROR
            text = SyncSummary.waiting(report, toCheckToo = !afterUnlock)
        } catch (e: LocalNetworkRefused) {
            how = AutoSync.Ended.UNREACHABLE
            if (afterUnlock && open === account) {
                if (e.fresh) local.refused = true
                else if (!e.dropped && local.front != null) say("Sync did not run: ${e.message}")
            }
        } catch (e: ServerUnreachable) {
            // Nobody pressed Sync: the account's line says it, no message at every change away from home.
            how = AutoSync.Ended.UNREACHABLE
            if (open === account) offline = true
        } catch (e: Exception) {
            how = AutoSync.Ended.by(e)
            text = if (how == AutoSync.Ended.REFUSED) e.message else "Sync did not run: ${e.message}"
        } finally {
            if (open === account) ended(account, mine, how, text, news)
        }
    }

    /** After every sync, pressed or not: what the account's line says, and whether another one follows. */
    private suspend fun ended(account: OpenAccount, mine: AutoSync, how: AutoSync.Ended, text: String? = null,
                              news: List<String> = emptyList(), pressed: Boolean = false) {
        val left = withContext(Dispatchers.IO) { goesByItself(account) }
        if (open !== account || auto !== mine) return
        val said = news + listOfNotNull(mine.ended(SystemClock.elapsedRealtime(), how, left, text, pressed))
        if (said.isNotEmpty()) say(said.joinToString("\n"))
        if (!AccountSync.syncAfterChange(account.account)) mine.stop()
        changed()
        watch()
    }

    /**
     * Right after every unlock (OpenAccount.checkMembership), quietly: a
     * vault this account was removed from goes from this phone at once, not
     * at the next Sync. Only a removal is said; a server that cannot be
     * reached leaves everything as it was, and says nothing.
     */
    private fun checkMembership(account: OpenAccount) {
        scope.launch {
            try {
                val removed = withContext(Dispatchers.IO) {
                    local.quietly(LocalAccessRules.Moment.AFTER_UNLOCK) { account.checkMembership() }
                }
                if (open === account) offline = false
                if (open !== account || removed.isEmpty()) return@launch      // locked meanwhile: nothing to show
                // the vault on screen may be one that was just removed
                if (vaultId != ALL && vaultId !in account.account.vaultIds()) vaultId = account.account.personalId
                say("No longer shared with you, so removed from this device: " + removed.joinToString(", "))
                changed()
            } catch (e: LocalNetworkRefused) {
                if (e.fresh) local.refused = true                             // said once, right after the no
            } catch (e: ServerUnreachable) {
                if (open === account) offline = true                          // the account's line says it
            } catch (e: Exception) {
                // the login refused: the vaults stay until the server answers
            }
        }
    }

    /** Settings -> Sync server: the server's admin web page (5.1.2, the iPhone's AdminPage), from its /health. */
    var adminPage by mutableStateOf<AdminPage>(AdminPage.Hidden)
        private set

    /**
     * Ask the account's server's `GET /health` (no login) whether it has an
     * admin page and on which port; quietly: a server that cannot be reached
     * shows no link.
     */
    fun checkAdminPage() {
        adminPage = AdminPage.Hidden
        val account = open ?: return
        val url = account.account.server?.text("url") ?: return
        scope.launch {
            val found = try {
                withContext(Dispatchers.IO) {
                    local.quietly(LocalAccessRules.Moment.NEVER_ASK) {
                        AdminPage.from(url, AccountSync.serverFor(account.account).health())
                    }
                }
            } catch (e: Exception) {
                AdminPage.Hidden
            }
            // only for the account still open, on the same server
            if (open === account && account.account.server?.text("url") == url) adminPage = found
        }
    }

    /** "Open server admin page": the link in the browser, only when it is https. */
    fun openAdminPage(context: Context): Boolean {
        val link = (adminPage as? AdminPage.Link)?.url?.takeIf { open?.account?.server != null }
            ?.let { AdminPage.openable(it) }
        if (link != null) {
            try {
                context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(link))
                    .addCategory(android.content.Intent.CATEGORY_BROWSABLE))
                return true
            } catch (e: android.content.ActivityNotFoundException) {
                // no browser on this phone
            }
        }
        say(if (adminPage == AdminPage.Off) AdminPage.OFF_TEXT else "Could not open the server's admin page")
        return false
    }

    fun lock() {
        local.drop()
        adminPage = AdminPage.Hidden
        question?.answer?.complete(null)
        question = null
        newPhrase = null
        namesNotice = false
        offline = false
        serverAway = null
        syncTrouble = null
        loginQuestion = null
        onlyHere = null
        unlockError = null
        watcher?.cancel()
        auto = AutoSync()
        val name = open?.account?.username
        open?.let { last = it }                         // its sync may end; nothing starts any more
        open = null
        vaultId = null
        if (name != null) screen = Screen.Unlock(name) else home()
        Clipboard.clearNow(context)
    }

    fun wentAway() {
        leftAt = SystemClock.elapsedRealtime()
    }

    fun cameBack() {
        val now = SystemClock.elapsedRealtime()
        val gone = AwayRules.gone(leftAt, now)
        if (open != null && AwayRules.locks(leftAt, now, Prefs.lockMinutes, away)) lock()
        // A new account half made keeps longer (the words are being written down), but not for ever.
        if (creating != null && gone > DROP_NEW_ACCOUNT_MS) cancelCreate()
        if ((recovering != null || recovered != null) && gone > DROP_NEW_ACCOUNT_MS) cancelRecovery()
        if (newPhrase != null && open == null) newPhrase = null
        leftAt = null
        // Back in front: whatever picker or prompt was open is closed now, so the next leaving counts.
        away = false
        watch()                 // a sync that waited while the app was away
        changed()               // what other apps changed meanwhile (the autofill choice) is shown again
    }

    // ------------------------------------------------------------------ changing
    /**
     * A change to the open account, on a worker thread; the lists are drawn
     * again after. ``done``: only when it was saved.
     */
    fun change(what: String = "Saving…", done: () -> Unit = {}, work: (OpenAccount) -> Unit) {
        val account = open ?: return
        run(what) {
            withContext(Dispatchers.IO) { work(account) }
            if (open !== account) return@run
            done()
            noteChange(account)
        }
    }

    fun sync(registerAgain: Boolean = false) {
        val account = open ?: return
        if (account.account.server == null) return say("This account is not on a server.")
        run("Syncing…", again = { sync(registerAgain = true) }) {
            try {
                tell(account, syncNow(account, registerAgain))
            } catch (e: ServerUnreachable) {
                if (open === account) {
                    offline = true
                    serverAway = e
                }
            }
        }
    }

    /** One Sync of every vault; [tell] says what it did. Conflicts are asked in [question]. One that runs by itself is waited for. */
    private suspend fun syncNow(account: OpenAccount, registerAgain: Boolean = false): OpenAccount.SyncReport {
        val mine = auto
        mine.started()
        var how = AutoSync.Ended.ERROR
        try {
            val report = syncAsking(account, registerAgain)
            how = AutoSync.Ended.DONE
            return report
        } catch (e: Exception) {
            how = AutoSync.Ended.by(e)
            throw e
        } finally {
            if (open === account) ended(account, mine, how, pressed = true)
        }
    }

    private suspend fun syncAsking(account: OpenAccount, registerAgain: Boolean): OpenAccount.SyncReport {
        val report = withContext(Dispatchers.IO) {
            account.sync(registerAgain = registerAgain) { name, result ->
                val asked = Question(name, result, CompletableDeferred())
                runBlocking(Dispatchers.Main) {
                    // Locked while the sync ran: left for the next Sync, nothing is shown over the lock screen.
                    if (open === account) question = asked else asked.answer.complete(null)
                }
                try {
                    runBlocking { asked.answer.await() }
                } finally {
                    runBlocking(Dispatchers.Main) { if (question === asked) question = null }
                }
            }
        }
        if (open === account) synced(account, report)
        return report
    }

    /** The answer to [loginQuestion]. A yes counts for one login; a no changes nothing. */
    fun answerLogin(registerAgain: Boolean) {
        val question = loginQuestion ?: return
        loginQuestion = null
        if (registerAgain) question.again()
        else if (question.no != null) question.no.invoke()
        else if (open != null) say(LoginQuestion.NOT_SYNCED)
    }

    /** Say what a sync did, after ``before``: a vault that failed in a dialog that stays, the rest in a message. */
    private fun tell(account: OpenAccount, report: OpenAccount.SyncReport, before: String = "") {
        if (open !== account) return                       // not over the lock screen
        vaultListLines(report)
        val others = SyncSummary.others(report)
        if (report.failed.isNotEmpty()) syncTrouble = SyncTrouble(before.trim(), SyncSummary.failed(report), others)
        else say(before + if (others.isEmpty()) "Up to date" else others.joinToString("\n"))
    }

    /** What happened to the list of vaults; the vault on screen may be one that was just removed. */
    private fun vaultListLines(report: OpenAccount.SyncReport): List<String> {
        if (vaultId != ALL && open?.account?.vaultIds()?.contains(vaultId) != true) vaultId = open?.account?.personalId
        return SyncSummary.vaultList(report)
    }

    // ------------------------------------------------------------------ the sync server
    /**
     * Put the open account (on this phone only so far) on a server: made
     * there with the sign-up code, or joined if it is there already; then a
     * first Sync puts the vaults there.
     */
    fun connect(url: String, certificate: Uri?, code: String, registerAgain: Boolean = false) {
        val account = open ?: return
        run("Connecting to the server…", again = { connect(url, certificate, code, registerAgain = true) }) {
            val address = url.trim()
            val kept = account.account.server?.text("ca_file") ?: ""
            val ca = withContext(Dispatchers.IO) { certificate?.let { keepCertificate(it, address) } ?: kept }
            val editing = account.account.server != null
            val outcome = withContext(Dispatchers.Default) {
                AccountSync.connect(account.account, address, ca, code, registerAgain)
            }
            screen = Screen.Vault
            busy = "Syncing…"
            val first = if (outcome == "created") "Account created on the server" else if (editing)
                "Sync settings changed" else "Connected to the server"
            try {
                tell(account, syncNow(account), "$first. ")
            } catch (e: Exception) {
                say("$first. Sync did not run yet: ${e.message}")
            }
        }
    }

    /** This phone stops syncing the account; the server keeps its copy (the PC's forget_server). */
    fun disconnect() {
        val account = open ?: return
        run("Saving…") {
            withContext(Dispatchers.IO) { account.account.atServer { account.account.setServer(null) } }
            auto.stop()
            say("This phone no longer syncs the account. The server's copy is kept.")
        }
    }

    // ------------------------------------------------------------------ log out of this device (6.0.1)
    /** The master password, typed for something in a dialog that stays up: ``wrong`` says it there. */
    fun prove(password: String, wrong: (String) -> Unit, ok: (MasterProof) -> Unit) {
        val account = open?.account ?: return
        var proof: MasterProof? = null
        // not locked meanwhile; and [ok] may start the next thing
        run("Checking…", after = { proof?.let { if (open?.account === account) ok(it) } }) {
            try {
                proof = withContext(Dispatchers.Default) { account.prove(password) }
            } catch (e: Exception) {
                wrong(e.message ?: "That is not the master password.")
            }
        }
    }

    /**
     * The password was right ([proof]): a sync as if Sync was pressed, then the
     * account leaves this phone -- only if everything is known to be on the
     * server. Else [onlyHere] says what would be lost, and nothing happens
     * until the user decides.
     */
    fun logOut(proof: MasterProof, registerAgain: Boolean = false) {
        val account = open?.takeIf { it.account === proof.account } ?: return
        run("Logging out…") {
            var report: OpenAccount.SyncReport? = null
            var error: String? = null
            try {
                report = syncNow(account, registerAgain)
            } catch (e: LoginForgotten) {
                if (open !== account) return@run
                loginQuestion = LoginQuestion({ logOut(proof, registerAgain = true) }, no = {
                    run("Checking…") { askBeforeLeaving(account, null, "The server does not know this account's login any more.") }
                })
                return@run
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
            if (open !== account) return@run               // locked meanwhile: nothing was removed
            val clear = withContext(Dispatchers.IO) { OnlyHere.of(account, report, error) } == null
            // Looked at once more in the same step: a change saved since the sync stops it.
            if (clear && withContext(Dispatchers.IO) { account.leave(anyway = false) }) loggedOut(account)
            else askBeforeLeaving(account, report, error)
        }
    }

    private suspend fun askBeforeLeaving(account: OpenAccount, report: OpenAccount.SyncReport?, error: String?) {
        val found = withContext(Dispatchers.IO) { OnlyHere.of(account, report, error) } ?: OnlyHere(OnlyHere.NOT_ALL, emptyList())
        if (open === account) onlyHere = found
    }

    fun stayLoggedIn() {
        onlyHere = null
    }

    fun logOutAnyway() {
        val account = open ?: return
        if (onlyHere == null) return
        onlyHere = null
        run("Logging out…") {
            withContext(Dispatchers.IO) { account.leave(anyway = true) }
            loggedOut(account)
        }
    }

    /** What else this phone kept for the account goes too, as when an account is removed. */
    private fun loggedOut(account: OpenAccount) {
        forgetOnPhone(account.account.username)
        if (open === account) lock()
        home()
        say("Logged out. Your account is still on the server.")
    }

    private fun forgetOnPhone(name: String) {
        Biometric.turnOff(context, name)
        Prefs.phoneLockNoticeForget(context, name)
        Prefs.setLastSynced(context, name, null)
        lockout.reset(name)
    }

    /** An account on this phone only is deleted for good; the caller warned and has the password. */
    fun removeAccount(proof: MasterProof) {
        val account = open?.takeIf { it.account === proof.account && it.account.server == null } ?: return
        run("Removing the account…") {
            withContext(Dispatchers.IO) { account.leave(anyway = true) }
            forgetOnPhone(account.account.username)
            if (open === account) lock()
            home()
        }
    }

    // ------------------------------------------------------------------ updates (the PC's update_check)
    var newerRelease by mutableStateOf<secretspace.core.UpdateCheck.Release?>(null)
        private set

    /**
     * Ask GitHub now; ``quiet`` (the check at start) says nothing when there is nothing new or no answer.
     * In a build from an app store it does nothing, whoever calls it ([Updates]).
     */
    fun checkForUpdate(quiet: Boolean = false) {
        if (!Updates.allowed()) return
        scope.launch {
            try {
                val found = withContext(Dispatchers.IO) { secretspace.core.UpdateCheck.latest() }
                if (found != null && secretspace.core.UpdateCheck.isNewer(found.version)) {
                    newerRelease = found
                    say("SecretSpace ${found.version} is available (you have ${secretspace.core.AppVersion.VERSION}): " +
                        "Settings → Updates")
                } else if (!quiet) say("SecretSpace ${secretspace.core.AppVersion.VERSION} is the newest version")
            } catch (e: Exception) {
                if (!quiet) say("Could not check for a new version: ${e.message}")
            }
        }
    }

    fun answer(choices: Map<String, String>?) {
        question?.answer?.complete(choices)
    }

    companion object {
        fun stillRunning(busy: String) = "“$busy” is still running. Try again when it is done."

        /** state.vaultId for "All vaults". */
        const val ALL = "*all*"
        const val DROP_NEW_ACCOUNT_MS = 10 * 60_000L
        /** How often a sync that is due looks whether the form or dialog in its way is closed. */
        const val QUIET_MS = 500L
    }
}
