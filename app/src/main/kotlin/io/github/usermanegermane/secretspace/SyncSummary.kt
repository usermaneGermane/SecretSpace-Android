package io.github.usermanegermane.secretspace

import secretspace.core.AccountSync
import secretspace.core.OpenAccount

/** What a sync did, in lines (SyncSummaryTest). */
object SyncSummary {
    /** The vaults that were not synced, and why. */
    fun failed(report: OpenAccount.SyncReport): List<String> = report.failed.map {
        (if (it.name.isEmpty()) "A new vault on the server" else "“${it.name}”") + " was not synced: ${it.message}"
    }

    /** What happened to the list of vaults (the PC's sync summary). */
    fun vaultList(report: OpenAccount.SyncReport): List<String> {
        val v = report.vaultList ?: return emptyList()
        return v.added.map { "New from the server: $it" } +
            v.removed.map { "$it: no longer shared with you, so removed from this phone" } +
            v.gone.map { "$it: not on the server any more, kept on this phone only (see Vaults)" } +
            // Owner decision U (5.0): an owner's sync gives a vault not yet post-quantum for everyone a new key.
            (if (report.upgraded.isEmpty()) emptyList() else
                listOf("New post-quantum key for: " + report.upgraded.joinToString(", "))) +
            report.toCheck.map { "$it: check its members, then it gets its new key (see Vaults)" }
    }

    /** Everything but [failed]. */
    fun others(report: OpenAccount.SyncReport): List<String> =
        vaultList(report) + report.changes + report.leftForLater.map { "$it: left for the next Sync" } +
            report.tooNew.map { "$it: changed by a newer SecretSpace, nothing changed" } +
            report.readOnly.map { "$it: read only, nothing sent" }

    /** The vaults that left the server or this phone: said also by a sync that is otherwise quiet. */
    fun lostVaults(report: OpenAccount.SyncReport): List<String> {
        val v = report.vaultList ?: return emptyList()
        return vaultList(OpenAccount.SyncReport().also { only ->
            only.vaultList = AccountSync.VaultChanges().also { it.removed += v.removed; it.gone += v.gone }
        })
    }

    /** What a sync that ran by itself could not do without the user, in one message; null: nothing. */
    fun waiting(report: OpenAccount.SyncReport, toCheckToo: Boolean = true): String? = (failed(report) +
        (if (toCheckToo) report.toCheck.map { "$it: check its members, then it gets its new key (see Vaults)" } else emptyList()) +
        (if (report.leftForLater.isEmpty()) emptyList() else listOf("Changes on both sides wait in " +
            report.leftForLater.joinToString(", ") + ": press Sync to decide.")) +
        report.tooNew.map { "$it: changed by a newer SecretSpace, nothing changed" } +
        report.readOnly.map { "$it: read only, nothing sent" }).joinToString("\n").ifEmpty { null }

    /** Nothing of the account still waits: the account's line may say when it was synced. */
    fun complete(report: OpenAccount.SyncReport) =
        report.leftForLater.isEmpty() && report.tooNew.isEmpty() && report.failed.isEmpty()
}

/** The dialog after a sync that could not do every vault. */
class SyncTrouble(val before: String, val failed: List<String>, val others: List<String>)
