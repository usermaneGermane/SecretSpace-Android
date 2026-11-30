package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The membership check right after every unlock (owner, 2026-11-30; the
 * PC's test_membership_at_unlock.py): a vault this account was removed from
 * goes from the phone at once -- always, not only with "Sync when I unlock"
 * -- and nothing else changes until a sync. Against the lab server, with
 * bob's PC (the PC's own code) sharing and removing.
 */
class MembershipAtUnlockTest {
    private val labFile = System.getenv("SECRETSPACE_LAB")?.takeIf { it.isNotEmpty() }
    private val lab by lazy { Json.parseToJsonElement(File(labFile!!).readText(Charsets.UTF_8)).jsonObject }

    private fun pc(action: String, body: Map<String, Any?> = emptyMap()): Obj {
        val c = URI(lab["control"]!!.jsonPrimitive.content + "/" + action).toURL().openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.readTimeout = 120_000
        c.outputStream.use { it.write(Py.dumps(body).toByteArray(Charsets.UTF_8)) }
        val status = c.responseCode
        val text = (if (status < 400) c.inputStream else c.errorStream).use { it.readBytes().toString(Charsets.UTF_8) }
        val reply = Py.asObj(Py.native(Json.parseToJsonElement(text)))!!
        if (status != 200) fail("the PC could not $action: ${reply["error"]}\n${reply["trace"]}")
        return reply
    }

    @Suppress("UNCHECKED_CAST")
    private fun pcVaults(who: String) = Py.asObj(pc("sync", mapOf("who" to who))["vaults"])!! as Map<String, Obj>
    private fun pcSites(vault: Obj?) = Entries.accountsOf(Py.asObj(vault!!["data"])!!).map { it["site"] }.toSet()
    private fun sites(open: OpenAccount, id: String) = Entries.accountsOf(open.data.getValue(id)).map { it["site"] }.toSet()

    private fun sync(open: OpenAccount) = open.sync { _, result -> fail("no conflicts expected: ${result.conflicts}") }

    /** hank on a fresh phone, signed in and synced. */
    private fun hank(tag: String): OpenAccount {
        if (System.getenv("SECRETSPACE_LAB_REQUIRED") == "1") assertNotNull(labFile, "the lab server did not start")
        assumeTrue(labFile != null, "no lab server (tools/lab_server.py)")
        val hank = lab["hank"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
        val store = AccountStore(Files.createTempDirectory("hank-$tag").toFile(), PasswordSecretStore())
        val signed = AccountSync.signIn(store, lab["url"]!!.jsonPrimitive.content, lab["ca_file"]!!.jsonPrimitive.content,
            "hank", hank.getValue("password"), hank.getValue("secret_key_text"))
        return OpenAccount(signed.account).also { it.load() }
    }

    /** A vault of bob's, made on his PC, shared with hank, and on hank's phone after a sync. */
    private fun bobShares(open: OpenAccount, name: String, site: String, role: String = AccountStore.ROLE_EDITOR): String {
        pc("make_vault", mapOf("who" to "bob", "name" to name, "site" to site, "password" to "pw-$site"))
        pc("share", mapOf("who" to "bob", "name" to name, "to" to "hank", "role" to role))
        assertTrue(name in sync(open).vaultList!!.added)
        return open.vaults().single { it.name == name }.id
    }

    @Test fun aMemberStillInTheVaultKeepsIt() {
        val open = hank("still")
        val id = bobShares(open, "Bob's porch", "Porch")
        assertEquals(emptyList(), open.checkMembership())
        assertTrue(id in open.account.vaultIds())
        assertEquals(setOf("Porch"), sites(open, id))
    }

    @Test fun aRemovedMemberLosesTheVaultAtTheCheck() {
        val open = hank("removed")
        val id = bobShares(open, "Bob's bin", "Bin")
        val file = open.account.vaultFile(id).path
        assertTrue(file.exists())
        pc("remove", mapOf("who" to "bob", "name" to "Bob's bin", "member" to "hank"))
        assertEquals(listOf("Bob's bin"), open.checkMembership())
        assertFalse(id in open.account.vaultIds())
        assertFalse(id in open.data, "nothing of it is left in memory either")
        assertFalse(file.exists(), "nor on the phone's disk")
        assertEquals(emptyList(), open.checkMembership())
        val after = sync(open).vaultList!!                 // the sync after has nothing left to do
        assertEquals(emptyList(), after.removed)
        assertEquals(emptyList(), after.gone)
        assertEquals(emptyList(), after.uploaded)
    }

    @Test fun aVaultDeletedByItsOwnerGoesFromAMember() {
        val open = hank("deleted")
        val id = bobShares(open, "Bob's crate box", "Crate box")
        pc("delete_vault", mapOf("who" to "bob", "name" to "Bob's crate box"))
        assertEquals(listOf("Bob's crate box"), AccountSync.checkMembership(open.account))
        assertFalse(id in open.account.vaultIds())
    }

    @Test fun anOwnersCopyIsLeftForTheSyncToMark() {
        val open = hank("co-owner")
        val id = bobShares(open, "Bob's attic", "Attic", AccountStore.ROLE_OWNER)
        pc("delete_vault", mapOf("who" to "bob", "name" to "Bob's attic"))
        assertEquals(emptyList(), open.checkMembership())
        assertTrue(id in open.account.vaultIds())
        assertEquals(setOf("Attic"), sites(open, id))
        assertEquals(listOf("Bob's attic"), sync(open).vaultList!!.gone)    // the sync marks it, as before
    }

    @Test fun aVaultMadeHereAndNotYetSentStays() {
        val open = hank("made-here")
        val id = open.createVault("Hank's draft")
        assertEquals(emptyList(), open.checkMembership())
        assertTrue(id in open.account.vaultIds())
        assertTrue(id in open.data)
    }

    /** A new entry on either side waits for a sync. */
    @Test fun nothingElseIsTakenOrSent() {
        val open = hank("nothing-else")
        val id = bobShares(open, "Bob's tray", "Tray")
        pc("add", mapOf("who" to "bob", "name" to "Bob's tray", "site" to "Printer", "password" to "pr1nt"))
        open.add(id, "Fax", "me", "f4x")
        assertEquals(emptyList(), open.checkMembership())
        assertEquals(setOf("Tray", "Fax"), sites(open, id))
        assertEquals(setOf("Tray", "Fax"), sites(OpenAccount(open.account).also { it.load() }, id))
        assertEquals(setOf("Tray", "Printer"), pcSites(pcVaults("bob")["Bob's tray"]))
    }

    @Test fun anUnreachableServerChangesNothing() {
        val open = hank("unreachable")
        val id = bobShares(open, "Bob's lid", "Lid")
        pc("remove", mapOf("who" to "bob", "name" to "Bob's lid", "member" to "hank"))
        val closed = ServerSocket(0).use { it.localPort }
        // Written as it is, not with setServer: a new address would forget what is on the server.
        open.account.setInfo("server", JsonObject(mapOf("url" to JsonPrimitive("https://127.0.0.1:$closed"),
            "ca_file" to JsonPrimitive(lab["ca_file"]!!.jsonPrimitive.content))))
        assertFailsWith<ServerUnreachable> { open.checkMembership() }
        assertTrue(id in open.account.vaultIds())
        assertTrue(open.account.vaultFile(id).path.exists())
        assertEquals(setOf("Lid"), sites(open, id))
    }
}
