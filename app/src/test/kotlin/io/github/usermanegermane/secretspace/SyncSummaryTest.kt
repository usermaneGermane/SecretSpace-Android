package io.github.usermanegermane.secretspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import secretspace.core.AccountSync
import secretspace.core.OpenAccount
import secretspace.core.LoginFailed
import secretspace.core.ServerUnreachable
import secretspace.core.SyncError

/** What a sync says it did (SEC-64: a vault that failed is named, with its reason, and the sync is not "complete"). */
class SyncSummaryTest {
    @Test fun aVaultThatFailedIsNamedWithItsReason() {
        val report = OpenAccount.SyncReport()
        assertTrue(SyncSummary.complete(report))
        report.failed += AccountSync.FailedVault("a1", "Team", "Server error 500.")
        report.failed += AccountSync.FailedVault("b2", "", "The key has no signature.")
        report.changes += "Home: 1 new"
        assertEquals(listOf("“Team” was not synced: Server error 500.",
            "A new vault on the server was not synced: The key has no signature."), SyncSummary.failed(report))
        assertEquals(listOf("Home: 1 new"), SyncSummary.others(report))
        assertFalse(SyncSummary.complete(report))
    }

    @Test fun whatWaitsIsNotComplete() {
        assertFalse(SyncSummary.complete(OpenAccount.SyncReport().also { it.leftForLater += "Home" }))
        // 5.4.0: a vault whose new key waits for its members to be checked is said, and is no failure
        val waits = OpenAccount.SyncReport().also { it.toCheck += "Home"; it.vaultList = secretspace.core.AccountSync.VaultChanges() }
        assertEquals(listOf("Home: check its members, then it gets its new key (see Vaults)"), SyncSummary.others(waits))
        assertTrue(SyncSummary.complete(waits))
        assertFalse(SyncSummary.complete(OpenAccount.SyncReport().also { it.tooNew += "Home" }))
        assertTrue(SyncSummary.complete(OpenAccount.SyncReport().also { it.changes += "Home: 1 new" }))
    }

    @Test fun onlyAnErrorOfTheWholeServerEndsTheSync() {
        assertTrue(LocalNetworkRefused().endsSync)
        assertTrue(ServerUnreachable("https://x", "timeout").endsSync)
        assertTrue(LoginFailed("no").endsSync)
        assertFalse(SyncError("Server error 500.").endsSync)
    }
}
