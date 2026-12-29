package secretspace.core

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

/**
 * What gives the account away needs the master password again (5.4.0): a
 * plain-text export, the Emergency Kit, a new phrase. And the wait after
 * wrong passwords does not go by the date.
 */
class MasterProofTest {
    private fun account(name: String): Account {
        val store = AccountStore(Files.createTempDirectory("proof").toFile(), PasswordSecretStore(1, 64, 1))
        return NewAccount.prepare(store, name, "pw", 1, 64, 1).createHere(store)
    }

    @Test fun onlyTheRightPasswordGivesTheExportTheKitAndNewWords() {
        val open = OpenAccount(account("dana")).also { it.load() }
        val vault = open.account.personalId
        open.add(vault, "Bank", "me", "b4nk")
        assertFailsWith<IllegalArgumentException> { open.account.prove("wrong") }
        assertFailsWith<IllegalArgumentException> { open.account.prove("") }
        val proof = open.account.prove("pw")
        assertContains(open.exportText(vault, true, proof).first, "b4nk")
        assertEquals(1, open.exportText(vault, false, proof).second)
        assertContains(open.account.emergencyKit(proof), open.account.secretKeyText)
        assertEquals(12, Recovery.NewPhrase(proof).recoveryPhrase.split(" ").size)
        // somebody else's proof opens nothing here
        val other = account("erin").prove("pw")
        assertFailsWith<IllegalArgumentException> { open.exportText(vault, true, other) }
        assertFailsWith<IllegalArgumentException> { open.account.emergencyKit(other) }
    }

    @Test fun theWaitGoesByThePhonesRunningTime() {
        val file = File(Files.createTempDirectory("lock").toFile(), "unlock_failures.json")
        var boot = 7L
        var now = 5_000L
        val lock = Lockout(file, { boot }) { now }
        repeat(7) { lock.recordFailure("dana") }
        assertEquals(300, lock.remaining("dana"))
        now += 100
        assertEquals(200, lock.remaining("dana"))
        // restarted: only the time since then counts, whatever the clock says
        boot = 8
        now = 30
        assertEquals(270, lock.remaining("dana"))
        now = 400
        assertEquals(0, lock.remaining("dana"))
        // a time later than now cannot be: the whole wait again
        boot = 7
        now = 40
        assertEquals(260, lock.remaining("dana"))
    }

    @Test fun aRecordFromBeforeStillWaits() {
        val file = File(Files.createTempDirectory("lock").toFile(), "unlock_failures.json")
        file.writeText("""{"dana":{"failures":7,"until":1}}""")          // the date was set forward: "over" before 5.4.0
        assertEquals(290, Lockout(file, { 1 }) { 10 }.remaining("dana"))
    }

    /** HTTPS:// with a certificate of the user's own must pin it as https:// does. */
    @Test fun theSchemeOfTheServerAddressInAnyCase() {
        for (url in listOf("https://127.0.0.1:1", "HTTPS://127.0.0.1:1", "HttpS://127.0.0.1:1")) {
            val e = assertFailsWith<SyncError>(url) { AccountServer(url, "/no/such/file.crt").health() }
            assertContains(assertNotNull(e.message), "certificate file cannot be read", message = url)
        }
    }
}
