package io.github.usermanegermane.secretspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import secretspace.core.AccountSync
import secretspace.core.OpenAccount

/** "Sync after every change" (6.0.1): it waits for forms and dialogs, and says only what needs the user. */
class AutoSyncRulesTest {
    @Test fun notWhileSomethingIsBeingTypedOrDecided() {
        for (screen in listOf(Screen.Vault, Screen.Settings, Screen.Vaults, Screen.Entry("v", "e"), Screen.History("v", "e"),
            Screen.Archive("v"), Screen.Activity("v"))) assertTrue("$screen", AutoSyncRules.mayRunOn(screen))
        for (screen in listOf(Screen.Edit("v", "e"), Screen.Edit("v", null), Screen.CheckMembers("v"), Screen.Members("v"),
            Screen.Connect, Screen.NewPhrase, Screen.Unlock("me"), Screen.Welcome, Screen.SignIn, Screen.RecoverKit))
            assertFalse("$screen", AutoSyncRules.mayRunOn(screen))
    }

    @Test fun aDialogIsInTheWayUntilTheLastOneIsClosed() {
        assertTrue(OpenDialogs.none)
        OpenDialogs.opened()
        OpenDialogs.opened()
        OpenDialogs.closed()
        assertFalse(OpenDialogs.none)
        OpenDialogs.closed()
        assertTrue(OpenDialogs.none)
    }

    @Test fun aScreenOfAVaultThatIsGoneIsLeftButAFormStays() {
        assertEquals("v", AutoSyncRules.vaultOf(Screen.Entry("v", "e")))
        assertEquals("v", AutoSyncRules.vaultOf(Screen.Archive("v")))
        assertNull(AutoSyncRules.vaultOf(Screen.Edit("v", "e")))
        assertNull(AutoSyncRules.vaultOf(Screen.Vault))
    }

    @Test fun aSyncThatWentWellSaysNothing() {
        val report = OpenAccount.SyncReport()
        report.changes += "Personal: 2 uploaded"
        assertNull(SyncSummary.waiting(report))
        report.leftForLater += "Team"
        report.failed += AccountSync.FailedVault("a1", "Home", "Server error 500.")
        assertEquals("“Home” was not synced: Server error 500.\nChanges on both sides wait in Team: press Sync to decide.",
            SyncSummary.waiting(report))
    }
}
