package secretspace.core

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The rest of 6.0.1 against the real server: forms, locking, what is unsynced, logging out, the new password. */
class Sync601Test {
    private fun unsynced(open: OpenAccount) = Unsynced.of(open).map { it.name to it.entries }
    private fun files(p: Lab.Phone): Map<String, String> = p.store.home.walkTopDown().filter { it.isFile }
        .associate { it.path to it.readText(Charsets.ISO_8859_1) }

    // ------------------------------------------------------------------ forms
    @Test fun aFormOpenedBeforeASyncChangesOnlyWhatWasTyped() {
        val p = Lab.phone("form")
        val id = p.open.add(p.personal, "Bank", "me", "old", notes = "n")["id"] as String
        Lab.sync(p.open)
        val was = mapOf("site" to "Bank", "username" to "me", "password" to "old", "notes" to "n")
        Lab.pcChanges(p.who, "Bank", "from the PC")
        Lab.pc("add", "who" to p.who, "name" to "Personal", "site" to "Another", "password" to "x")
        Lab.sync(p.open)
        assertTrue(p.open.edit(p.personal, id, was + ("notes" to "typed"), was))
        val entry = p.open.find(p.personal, id)!!
        assertEquals(listOf("Bank", "typed", "from the PC"), listOf(entry["site"], entry["notes"], entry["password"]))
        assertEquals(null, Entries.accountsOf(p.open.data.getValue(p.personal)).first { it["site"] == "Another" }["notes"])
        assertFalse(p.open.edit(p.personal, id, was, was), "nothing typed, nothing changed")
    }

    @Test fun aFormWhoseEntryIsGoneSaysSo() {
        val p = Lab.phone("gone")
        assertFailsWith<NoSuchElementException> { p.open.edit(p.personal, "nope", mapOf("site" to "x"), emptyMap()) }
    }

    // ------------------------------------------------------------------ locking during a sync
    @Test fun aSyncTheAppWasLockedOverNeverTouchesTheNextSession() {
        val p = Lab.phone("lock")
        var n = 0
        while (true) {
            Lab.pc("add", "who" to p.who, "name" to "Personal", "site" to "Pulled $n", "password" to "x")
            p.open.add(p.personal, "Pushed $n", "me", "x")
            val old = p.open
            var hit = false
            try {
                Lab.sync(old, Lab.Watched { i, _ ->
                    if (i == n) {
                        hit = true
                        Lab.elsewhere {                 // locked, unlocked, and something typed
                            old.account.close()
                            p.open = p.again()
                            p.open.add(p.personal, "After $n", "me", "x")
                        }
                    }
                })
            } catch (e: AccountClosed) {
                assertTrue(hit)
            }
            if (!hit) break                             // the sync has no n-th request
            for (o in listOf(p.open, p.again())) {
                assertContains(p.sites(from = o), "After $n", "before request $n")
                assertContains(p.sites(from = o), "Pushed $n", "before request $n")
            }
            assertFailsWith<AccountClosed> { old.add(old.account.personalId, "Late", "me", "x") }
            n++
        }
        assertTrue(n >= 6, "$n")
    }

    // ------------------------------------------------------------------ conflicts and a push that fails
    @Test fun anAnswerIsNotAskedForTwiceWhenThePushFailed() {
        val p = Lab.phone("twice")
        val id = p.open.add(p.personal, "Bank", "me", "start")["id"] as String
        Lab.sync(p.open)
        Lab.pcChanges(p.who, "Bank", "from the PC")
        p.open.edit(p.personal, id, mapOf("password" to "from the phone"))
        val cut = Lab.Watched { _, call -> if (call.startsWith("PUT /v2/vaults/")) throw ServerUnreachable(Lab.url, "cut") }
        assertFailsWith<ServerUnreachable> {
            p.open.sync(cut) { _, r -> r.conflicts.associate { it.id to Merge.KEEP_BOTH } }
        }
        assertEquals(2, p.sites().count { it == "Bank" })
        assertTrue(Unsynced.of(p.open).isNotEmpty())
        Lab.sync(p.open)                                // fails the test if it asks
        assertEquals(2, p.sites().count { it == "Bank" })
        assertEquals(2, Lab.onPc(p.who, "Personal", "Bank").size)
        assertEquals(emptyList(), Unsynced.of(p.open))
    }

    // ------------------------------------------------------------------ what is unsynced
    @Test fun whatIsUnsyncedIsReadFromTheBase() {
        val p = Lab.phone("un")
        Lab.sync(p.open)
        assertEquals(emptyList(), unsynced(p.open))
        val id = p.open.add(p.personal, "Bank", "me", "x")["id"] as String
        p.open.add(p.personal, "Mail", "me", "x")
        assertEquals(listOf<Pair<String, Int?>>("Personal" to 2), unsynced(p.open))
        assertEquals(listOf<Pair<String, Int?>>("Personal" to 2), unsynced(p.again()), "not a flag that is lost")
        Lab.sync(p.open)
        assertEquals(emptyList(), unsynced(p.open))
        for (step in listOf<() -> Unit>({ p.open.archive(p.personal, id) }, { p.open.restore(p.personal, id) },
            { p.open.edit(p.personal, id, mapOf("notes" to "n")) }, { p.open.clearHistory(p.personal, id) },
            { p.open.purge(p.personal, id) })) {
            step()
            assertEquals(1, Unsynced.of(p.open).size)
            assertTrue(Unsynced.of(p.open).single().byItself)
            Lab.sync(p.open)
            assertEquals(emptyList(), unsynced(p.open))
        }
        p.open.setPurgeDays(p.personal, 30)
        assertEquals(emptyList(), unsynced(p.open), "that setting never leaves this phone")
        val team = p.open.createVault("Team")
        assertEquals(listOf<Pair<String, Int?>>("Team" to 0), unsynced(p.open))
        Lab.sync(p.open)
        p.open.renameVault(team, "Crew")
        assertEquals(listOf<Pair<String, Int?>>("Crew" to 0), unsynced(p.open))
        Lab.sync(p.open)
        assertEquals(emptyList(), unsynced(p.open))
        assertEquals(emptyList(), unsynced(p.again()))
    }

    /** Changed in a shared vault, and read only there before the sync: a log out names it, however many syncs later. */
    @Test fun whatAReaderChangedBeforeStaysOnlyHere() {
        val owner = Lab.phone("own")
        val p = Lab.phone("rd")
        Lab.sync(owner.open)
        Lab.sync(p.open)
        val team = owner.open.createVault("Team")
        Lab.sync(owner.open)
        owner.open.share(team, owner.open.lookUp(p.who), AccountStore.ROLE_EDITOR)
        Lab.sync(p.open)
        p.open.add(team, "Own", "me", "x")
        owner.open.setRole(team, p.who, AccountStore.ROLE_READER)
        repeat(3) {
            val report = Lab.sync(p.open)
            assertEquals(listOf<Pair<String, Int?>>("Team" to 1), unsynced(p.open))
            assertFalse(Unsynced.of(p.open).single().byItself, "no sync can send it")
            assertContains(OnlyHere.of(p.open, report)!!.text, "1 entry changed here")
        }
        assertFalse(p.open.leave(anyway = false))
        assertEquals(emptyList(), unsynced(owner.open))
    }

    /** Sent, but cut off before this phone noted it: the next sync notes it, and it does not look unsynced for ever. */
    @Test fun aSyncCutOffAfterSendingIsMadeGood() {
        val p = Lab.phone("cut")
        p.open.add(p.personal, "Bank", "me", "x")
        val base = p.open.account.vaultFile(p.personal).basePath
        val before = base.takeIf { it.exists() }?.readBytes()
        Lab.sync(p.open)
        if (before == null) base.delete() else base.writeBytes(before)
        assertEquals(1, Unsynced.of(p.open).size)
        Lab.sync(p.open)
        assertEquals(emptyList(), unsynced(p.open))
    }

    /** The backup is opened for a damaged file; what the damaged one held nobody knows. */
    @Test fun aDamagedVaultCountsAsUnsynced() {
        val p = Lab.phone("bad")
        p.open.add(p.personal, "Bank", "me", "x")
        Lab.sync(p.open)
        p.open.account.vaultFile(p.personal).path.writeText("nonsense")
        assertEquals(listOf<Pair<String, Int?>>("Personal" to null), unsynced(p.again()))
        assertFalse(p.again().leave(anyway = false))
    }

    // ------------------------------------------------------------------ the login refused
    /** The password was changed on another device: one login is refused, not one per edit. */
    @Test fun threeEditsAfterARefusedLoginAreOneLogin() {
        val p = changedElsewhere("refused")
        val auto = AutoSync()
        var now = 0L
        var logins = 0
        val said = mutableListOf<String>()
        /** What the app does when a sync is due (AppState.syncQuietly), or when Sync is pressed. */
        fun sync(pressed: Boolean = false) {
            auto.started()
            val server = Lab.Watched { _, call -> if (call == "POST /v2/login") logins++ }
            val e = assertFailsWith<SyncError> { p.open.sync(server) { _, _ -> null } }
            auto.ended(now, AutoSync.Ended.by(e), left = Unsynced.of(p.open).any { it.byItself }, e.message, pressed)?.let { said += it }
        }
        repeat(3) {
            p.open.add(p.personal, "Edit $it", "me", "x")
            auto.changed(now)
            now += 10 * 60_000L                         // also after the five minutes of a server that is away
            if (auto.dueIn(now) == 0L) sync()
        }
        assertEquals(1, logins)
        assertEquals(listOf("The server did not accept this account's login. If the master password was changed on another " +
            "device, lock SecretSpace, enter the new password and choose “Changed it on another device?”."), said)
        assertEquals("Not synced yet", auto.note?.text)
        sync(pressed = true)                            // pressed, and refused again: still nothing by itself
        p.open.add(p.personal, "Edit 4", "me", "x")
        auto.changed(now)
        assertNull(auto.dueIn(now + 10 * 60_000L))
        assertEquals(2, logins)
    }

    @Test fun theSettingIsOnUntilTurnedOff() {
        val p = Lab.phone("set")
        assertTrue(AccountSync.syncAfterChange(p.open.account))
        AccountSync.setSyncAfterChange(p.open.account, false)
        assertFalse(AccountSync.syncAfterChange(p.again().account))
        AccountSync.setSyncAfterChange(p.open.account, true)
        assertTrue(AccountSync.syncAfterChange(p.again().account))
    }

    // ------------------------------------------------------------------ logging out
    @Test fun loggingOutLosesNothingUnsaid() {
        val p = Lab.phone("out")
        p.open.add(p.personal, "Bank", "me", "x")
        val away = assertNotNull(OnlyHere.of(p.open, null, "away"))
        assertEquals("away", away.why)
        assertEquals("away.\n\nIf you log out now, this is lost:\n•  “Personal”: 1 entry changed here", away.text)
        assertFalse(p.open.leave(anyway = false), "something is only here")
        assertTrue(p.store.listAccounts().contains(p.who))

        val report = Lab.sync(p.open)
        assertNull(OnlyHere.of(p.open, report))
        assertNotNull(OnlyHere.of(p.open, null), "a sync that did not end is not a yes")
        p.open.add(p.personal, "Mail", "me", "x")       // typed after that sync
        assertFalse(p.open.leave(anyway = false))
        assertNull(OnlyHere.of(p.open, Lab.sync(p.open)))
        assertTrue(p.open.leave(anyway = false))
        assertFalse(p.store.listAccounts().contains(p.who))
        assertFailsWith<AccountClosed> { p.open.add(p.personal, "Late", "me", "x") }
        // ... and the account is still on the server
        val back = AccountSync.signIn(p.store, Lab.url, Lab.ca, p.who, p.password, p.secretKey)
        assertEquals(setOf("Bank", "Mail"), p.sites(from = OpenAccount(back.account).also { it.load() }).toSet())
    }

    @Test fun aQuestionLeftOpenStandsInTheWayOfLoggingOut() {
        val p = Lab.phone("outq")
        val id = p.open.add(p.personal, "Bank", "me", "start")["id"] as String
        Lab.sync(p.open)
        Lab.pcChanges(p.who, "Bank", "from the PC")
        p.open.edit(p.personal, id, mapOf("password" to "from the phone"))
        val report = p.open.sync { _, _ -> null }
        assertEquals(1, assertNotNull(OnlyHere.of(p.open, report)).lost.size)
        assertFalse(p.open.leave(anyway = false))
        assertTrue(p.open.leave(anyway = true))
        assertFalse(p.store.listAccounts().contains(p.who))
    }

    @Test fun aVaultTheServerLostStandsInTheWayOfLoggingOut() {
        val p = Lab.phone("outv")
        val team = p.open.createVault("Team")
        p.open.add(team, "Router", "me", "x")
        Lab.sync(p.open)
        Lab.pc("sync", "who" to p.who)
        Lab.pc("delete_vault", "who" to p.who, "name" to "Team")
        val report = Lab.sync(p.open)
        assertEquals(listOf("“Team”: not on the server any more, 1 entry"), assertNotNull(OnlyHere.of(p.open, report)).lost)
    }

    // ------------------------------------------------------------------ the master password changed elsewhere
    private fun changedElsewhere(tag: String): Lab.Phone {
        val p = Lab.phone(tag)
        val other = AccountStore(java.nio.file.Files.createTempDirectory("other").toFile(), PasswordSecretStore(1, 64, 1))
        val there = AccountSync.signIn(other, Lab.url, Lab.ca, p.who, p.password, p.secretKey).account
        p.open.add(p.personal, "Only here", "me", "x")
        AccountSync.changePassword(there, "new one")
        return p
    }

    @Test fun theNewPasswordOpensTheVaultAndKeepsWhatWasNotSynced() {
        val p = changedElsewhere("pw")
        p.open.account.close()
        assertFailsWith<CryptoError> { p.store.unlock(p.who, "new one") }
        val account = AccountSync.passwordFromServer(p.store, p.who, "new one", p.password)
        val open = OpenAccount(account).also { it.load() }
        assertEquals(listOf("Only here"), p.sites(from = open))
        assertEquals(1, Unsynced.of(open).size)
        assertFailsWith<CryptoError> { p.store.unlock(p.who, p.password) }
        Lab.sync(OpenAccount(p.store.unlock(p.who, "new one")).also { it.load() })
        assertEquals(emptyList(), unsynced(OpenAccount(p.store.unlock(p.who, "new one")).also { it.load() }))
    }

    @Test fun orWithTheSecretKeyInsteadOfTheOldPassword() {
        val p = changedElsewhere("pwk")
        val open = OpenAccount(AccountSync.passwordFromServer(p.store, p.who, "new one", "", p.secretKey)).also { it.load() }
        assertEquals(listOf("Only here"), p.sites(from = open))
    }

    /** A recovery with the 12 words makes a new Secret Key: the one kept here is refused, with the right password too. */
    @Test fun afterARecoveryElsewhereTheNewSecretKeyIsTyped() {
        val p = Lab.phone("pwr")
        val words = Recovery.NewPhrase(p.open.account.prove(p.password)).also { it.save() }.recoveryPhrase
        p.open.add(p.personal, "Only here", "me", "x")
        val other = AccountStore(java.nio.file.Files.createTempDirectory("other").toFile(), PasswordSecretStore(1, 64, 1))
        val recovered = Recovery.prepare(Recovery.openWithPhrase(other, p.who, words, Lab.url, Lab.ca), "new one", 1, 64, 1)
        recovered.save(other)
        val before = files(p)
        assertFailsWith<LoginFailed> { AccountSync.passwordFromServer(p.store, p.who, "new one", p.password) }
        assertEquals(before, files(p))
        AccountSync.passwordFromServer(p.store, p.who, "new one", p.password, recovered.secretKeyText)
        val open = OpenAccount(p.store.unlock(p.who, "new one")).also { it.load() }     // the new key is kept here now
        assertEquals(listOf("Only here"), p.sites(from = open))
        Lab.sync(open)
        assertEquals(emptyList(), unsynced(open))
    }

    /** What an account object from before a lock knows is old: it writes nothing over what the open one wrote. */
    @Test fun anAccountFromBeforeALockWritesNoAccountInfo() {
        val p = Lab.phone("stale")
        val old = p.open.account
        old.close()
        val now = p.store.unlock(p.who, p.password)
        now.noteLoginKnown("https://127.0.0.1:9")
        now.setInfo("sync_after_change", kotlinx.serialization.json.JsonPrimitive(false))
        val before = files(p)
        assertFailsWith<AccountClosed> { old.noteLoginKnown("https://127.0.0.1:10") }
        assertFailsWith<AccountClosed> { AccountSync.setSyncOnUnlock(old, false) }
        assertFailsWith<AccountClosed> { old.markVault(p.personal) }
        assertFailsWith<AccountClosed> { AccountSync.changePassword(old, "another") }
        assertEquals(before, files(p))
        val then = p.store.unlock(p.who, p.password)
        AccountSync.loggedIn(then).logout()             // nor was the server told a new password
        assertTrue(then.loginKnown("https://127.0.0.1:9") && then.loginKnown(Lab.url))
        assertFalse(AccountSync.syncAfterChange(then))
    }

    @Test fun threeErrorsAndNothingChanged() {
        val p = changedElsewhere("pwe")
        val before = files(p)
        val old = assertFailsWith<AccountSync.WrongOldPassword> { AccountSync.passwordFromServer(p.store, p.who, "new one", "no") }
        val new = assertFailsWith<LoginFailed> { AccountSync.passwordFromServer(p.store, p.who, "no", p.password) }
        assertContains(new.message!!, "new master password")
        assertFailsWith<LoginFailed> { AccountSync.passwordFromServer(p.store, p.who, "no", "", p.secretKey) }
        assertTrue(old.message != new.message)
        assertEquals(before, files(p))
        // the server away: the address kept here is where it goes
        p.open.account.setServer("https://127.0.0.1:9", Lab.ca)
        val then = files(p)
        assertFailsWith<ServerUnreachable> { AccountSync.passwordFromServer(p.store, p.who, "new one", p.password) }
        assertEquals(then, files(p))
        assertEquals(p.who, p.store.unlock(p.who, p.password).username)
    }

    @Test fun aServerThatForgotTheLoginIsPutToTheUserHereToo() {
        val p = changedElsewhere("pwf")
        Lab.pc("forget_login", "who" to p.who)
        val before = files(p)
        assertFailsWith<LoginForgotten> { AccountSync.passwordFromServer(p.store, p.who, "new one", p.password) }
        assertEquals(before, files(p))
        AccountSync.passwordFromServer(p.store, p.who, "new one", p.password, registerAgain = true)
        assertEquals(p.who, p.store.unlock(p.who, "new one").username)
    }

    @Test fun onlyAnAccountOnAServerCanAskOne() {
        val p = Lab.phone("srv")
        assertEquals(Lab.url, (p.store.serverOf(p.who)!!["url"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertNull(p.store.serverOf("nobody"))
    }
}
