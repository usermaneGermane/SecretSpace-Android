package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue
import secretspace.core.Disk.int
import secretspace.core.Disk.text
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A faster sync (5.1.4, the PC's tests/test_sync_logins.py and
 * test_sync_speed.py, the iPhone's SyncSpeedTests), against the real server
 * of tools/lab_server.py:
 *
 * - one sync is one login: the session from the start of a sync is used for
 *   every vault in it, a session that ends half-way is logged in again once,
 *   and the sync ends with one logout and leaves no session open;
 * - a shared vault's member list is asked for once per sync, never kept from
 *   one sync to the next;
 * - a vault in step on both sides is not downloaded: /v2/me (asked once per
 *   sync) lists each vault's revision, and when that is the revision this
 *   phone last agreed with the server, under the same key and members, and
 *   the vault here is exactly the agreed state, the GET is skipped. Anything
 *   else downloads, as before -- and the result is the same either way.
 */
class SyncSpeedTest {
    private val labFile = System.getenv("SECRETSPACE_LAB")?.takeIf { it.isNotEmpty() }
    private val lab by lazy { Json.parseToJsonElement(File(labFile!!).readText(Charsets.UTF_8)).jsonObject }
    private val url get() = lab["url"]!!.jsonPrimitive.content
    private val ca get() = lab["ca_file"]!!.jsonPrimitive.content

    private fun needLab() {
        if (System.getenv("SECRETSPACE_LAB_REQUIRED") == "1") assertNotNull(labFile, "the lab server did not start")
        assumeTrue(labFile != null, "no lab server (tools/lab_server.py)")
    }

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

    /**
     * The server as it is, every request kept as "METHOD path"; [before] runs
     * ahead of each one; [hideListing] makes /v2/me's vaults unknown to
     * VaultSync (every vault is downloaded, as before 5.1.4).
     */
    private inner class Counting : AccountServer(url, ca) {
        val sent = mutableListOf<String>()
        var before: ((String, String) -> Unit)? = null
        var hideListing = false

        override fun request(method: String, path: String, body: JsonElement?, headers: Map<String, String>,
                             signed: SignedBody?): JsonObject {
            before?.invoke(method, path)
            sent += "$method $path"
            return super.request(method, path, body, headers, signed)
        }

        override fun listed(vaultId: String): JsonObject? = if (hideListing) null else super.listed(vaultId)

        fun count(call: String) = sent.count { it == call }

        /** The vault downloads among the requests: GET /v2/vaults/<id>. */
        val blobGets: List<String>
            get() = sent.filter { it.startsWith("GET /v2/vaults/") && it.split("/").size == 4 }
                .map { it.removePrefix("GET /v2/vaults/") }
    }

    /**
     * A phone of a new account (made on a PC that stays in the lab) with its
     * personal vault, Team (shared with the partner as an editor) and two more,
     * each with an entry, synced: in step everywhere.
     */
    private class Four(val open: OpenAccount, val folder: File, val password: String, val partner: String,
                       val team: String) {
        val personal: String get() = open.account.personalId
    }

    private companion object {
        var made = 0
    }

    private fun four(tag: String): Four {
        made += 1
        val who = "ksp$tag$made"
        val partner = who + "b"
        val kit = pc("new_account", mapOf("who" to who))
        pc("new_account", mapOf("who" to partner))
        val folder = Files.createTempDirectory("speed-$who").toFile()
        val store = AccountStore(folder, PasswordSecretStore(1, 64, 1))
        val signed = AccountSync.signIn(store, url, ca, who, kit["password"] as String, kit["secret_key_text"] as String)
        val open = OpenAccount(signed.account).also { it.load() }
        open.add(open.account.personalId, "Mail", "me", "m41l")
        val team = open.createVault("Team")
        open.add(team, "Team router", "me", "r0uter")
        for (name in listOf("Home", "Work")) open.add(open.createVault(name), "$name router", "me", "pw-$name")
        sync(open)
        open.share(team, open.lookUp(partner), AccountStore.ROLE_EDITOR)
        pc("sync", mapOf("who" to partner))
        sync(open)
        sync(open)
        return Four(open, folder, kit["password"] as String, partner, team)
    }

    private fun sync(open: OpenAccount, server: AccountServer? = null) =
        open.sync(server) { _, result -> fail("no conflicts expected: ${result.conflicts}") }

    @Suppress("UNCHECKED_CAST")
    private fun sessions(): Set<String> = (pc("sessions")["sessions"] as List<String>).toSet()

    private fun keepsConnections(version: String): Boolean {
        val parts = version.split(".").map { it.toIntOrNull() ?: 0 } + listOf(0, 0, 0)
        return compareValuesBy(parts, listOf(5, 1, 7), { it[0] }, { it[1] }, { it[2] }) >= 0
    }

    private fun connections(): Long = (pc("connections")["connections"] as Number).toLong()

    private fun sites(open: OpenAccount, vaultId: String?) =
        Entries.accountsOf(open.account.vaultFile(vaultId).load()).map { it["site"] }

    // ===================================================================== one login per sync
    @Test
    fun `a sync of four vaults logs in once and out once`() {
        needLab()
        val f = four("a")
        assertEquals(4, f.open.account.vaultIds().size)
        val before = sessions()
        val spy = Counting()
        sync(f.open, spy)
        assertEquals(1, spy.count("GET /health"), "${spy.sent}")
        assertEquals(1, spy.count("POST /v2/login"))
        assertEquals(1, spy.count("POST /v2/logout"))
        assertTrue((sessions() - before).isEmpty(), "nothing left open")
    }

    @Test
    fun `each member list is asked for once per sync`() {
        needLab()
        val f = four("m")
        val spy = Counting()
        sync(f.open, spy)
        val lists = spy.sent.filter { it.startsWith("GET ") && it.endsWith("/members") }
        assertEquals(1, spy.count("GET /v2/vaults/${f.team}/members"), "$lists")
        assertEquals(lists.size, lists.toSet().size, "each at most once: $lists")
        // The next sync asks again: nothing is kept from one sync to the next.
        spy.sent.clear()
        sync(f.open, spy)
        assertEquals(1, spy.count("GET /v2/vaults/${f.team}/members"))
    }

    @Test
    fun `a session that ends half-way is logged in again`() {
        needLab()
        val f = four("r")
        // A change here, so the vault is downloaded and the ended session is met there.
        f.open.add(f.personal, "Changed meanwhile", "me", "x")
        val spy = Counting()
        var ended = false
        spy.before = { method, path ->
            if (!ended && method == "GET" && path == "/v2/vaults/${f.personal}") {
                ended = true
                pc("end_sessions")
            }
        }
        sync(f.open, spy)
        assertTrue(ended)
        assertEquals(2, spy.count("POST /v2/login"), "${spy.sent}")
        assertEquals(1, spy.count("POST /v2/logout"))
        assertEquals(emptySet(), sessions())
        assertTrue("Changed meanwhile" in sites(f.open, null))
    }

    @Test
    fun `a login that is refused again is not tried a third time`() {
        needLab()
        val f = four("x")
        f.open.add(f.personal, "Changed meanwhile", "me", "x")
        val spy = Counting()
        val kept = f.open.account.loginKey
        spy.before = { method, path ->
            if (method == "GET" && path == "/v2/vaults/${f.personal}" && f.open.account.loginKey === kept) {
                pc("end_sessions")
                f.open.account.loginKey = ByteArray(32) { 1 }
            }
        }
        try {
            assertFailsWith<LoginFailed> { sync(f.open, spy) }
        } finally {
            f.open.account.loginKey = kept
        }
        assertEquals(2, spy.count("POST /v2/login"), "${spy.sent}")
    }

    @Test
    fun `a change to a vault's members drops the list kept`() {
        needLab()
        val f = four("d")
        val spy = Counting()
        val session = AccountSync.loggedIn(f.open.account, spy)
        try {
            val first = session.membersOnce(f.team)
            assertTrue(session.membersOnce(f.team) === first)
            session.vaultLog(f.team)                              // a GET changes nothing
            val file = f.open.account.vaultFile(f.team)
            session.putVault(f.team, file.encryptForServer(file.load()), session.getVault(f.team).revision)
            assertTrue(session.membersOnce(f.team) === first, "a new blob is not a change of members")
            session.putMember(f.team, f.partner, AccountStore.ROLE_READER)
            assertFalse(session.membersOnce(f.team) === first)
            assertEquals(2, spy.count("GET /v2/vaults/${f.team}/members"))
        } finally {
            session.logout()
        }
        assertTrue(session.membersKept.isEmpty())
    }

    @Test
    fun `the membership check at unlock always asks the server`() {
        needLab()
        val f = four("u")
        val spy = Counting()
        AccountSync.checkMembership(f.open.account, spy)
        AccountSync.checkMembership(f.open.account, spy)
        assertEquals(2, spy.count("GET /v2/me"))
        assertEquals(2, spy.count("POST /v2/logout"))
    }

    // ===================================================================== unchanged vaults are not downloaded
    @Test
    fun `a sync with nothing changed downloads no vault`() {
        needLab()
        val f = four("n")
        val spy = Counting()
        val opened = connections()
        sync(f.open, spy)
        val connected = connections() - opened
        assertEquals(emptyList(), spy.blobGets, "${spy.sent}")
        assertEquals(1, spy.count("GET /v2/me"))                // asked once, as before
        // A server that keeps connections open (5.1.7 and later) gets the
        // whole sync over one connection (a dropped one may be opened again).
        if (keepsConnections(spy.version)) {
            assertTrue(connected <= 2, "$connected TCP connections for ${spy.sent.size} requests")
        }
        // The same sync with every vault downloaded (as before 5.1.4).
        val all = Counting()
        all.hideListing = true
        sync(f.open, all)
        assertEquals(f.open.account.vaultIds().toSet(), all.blobGets.toSet())
        println("SYNC-SPEED requests for a sync with nothing changed, 4 vaults: ${spy.sent.size} with the skip " +
            "($connected TCP connections), ${all.sent.size} with every vault downloaded: ${spy.sent}")
    }

    @Test
    fun `a vault moved on by someone else is downloaded`() {
        needLab()
        val f = four("o")
        pc("add", mapOf("who" to f.partner, "name" to "Team", "site" to "Partner's printer", "password" to "pr1nt"))
        val spy = Counting()
        sync(f.open, spy)
        assertEquals(listOf(f.team), spy.blobGets, "${spy.sent}")
        assertTrue("Partner's printer" in sites(f.open, f.team))
    }

    @Test
    fun `a vault changed here is downloaded`() {
        needLab()
        val f = four("h")
        f.open.add(f.personal, "New here", "me", "x")
        val spy = Counting()
        sync(f.open, spy)
        assertEquals(listOf(f.personal), spy.blobGets, "${spy.sent}")
        assertEquals(1, spy.count("PUT /v2/vaults/${f.personal}"))
    }

    /** Key generation, members or revision not as this phone knows them: download, whatever the reason. */
    @Test
    fun `a vault whose listing differs is downloaded`() {
        needLab()
        val f = four("l")
        for (field in listOf("key_generation", "members", "revision")) {
            val spy = Counting()
            val session = AccountSync.loggedIn(f.open.account, spy)
            try {
                AccountSync.reconcileVaults(f.open.account, session)
                val there = session.listedKept.getValue(f.team)
                session.listedKept[f.team] = JsonObject(there + (field to JsonPrimitive((there.int(field) ?: 0) + 1)))
                spy.sent.clear()
                val one = VaultSync(f.open.account, session, f.team)
                one.prepare(one.file.load())
                assertEquals(listOf(f.team), spy.blobGets, field)
                assertFalse(one.skipped, field)
                // ... and the others, listed as they are, are not.
                spy.sent.clear()
                val two = VaultSync(f.open.account, session, f.personal)
                two.prepare(two.file.load())
                assertEquals(emptyList(), spy.blobGets, field)
                assertTrue(two.skipped, field)
            } finally {
                session.logout()
            }
        }
    }

    /** No /v2/me in this session (Change key from the Members screen, one vault's sync): download as before. */
    @Test
    fun `without a listing the vault is downloaded`() {
        needLab()
        val f = four("w")
        val spy = Counting()
        val session = AccountSync.loggedIn(f.open.account, spy)
        try {
            val one = VaultSync(f.open.account, session, f.personal)
            one.prepare(one.file.load())
            assertEquals(listOf(f.personal), spy.blobGets)
            assertFalse(one.skipped)
        } finally {
            session.logout()
        }
    }

    @Test
    fun `anything sent about a vault drops its listing`() {
        needLab()
        val f = four("s")
        val session = AccountSync.loggedIn(f.open.account, Counting())
        try {
            session.me()
            assertNotNull(session.listed(f.team))
            session.putMember(f.team, f.partner, AccountStore.ROLE_READER)
            assertNull(session.listed(f.team))
            assertNotNull(session.listed(f.personal))
        } finally {
            session.logout()
        }
        assertTrue(session.listedKept.isEmpty())
    }

    /**
     * A base agreed with another server, or one whose origin carries more (as
     * the PC marks a base its account conversion rewrote), is not trusted.
     */
    @Test
    fun `a base from another server or a conversion is not trusted`() {
        needLab()
        val f = four("c")
        val file = f.open.account.vaultFile(f.personal)
        val base = file.loadBase()!!
        @Suppress("UNCHECKED_CAST")
        val origin = base.remove(Disk.BASE_ORIGIN_KEY) as Obj
        for (changed in listOf(LinkedHashMap(origin).apply { put("converted", true) },
                               LinkedHashMap(origin).apply { put("url", "https://127.0.0.2:1") })) {
            file.saveBase(base, changed)
            val spy = Counting()
            sync(f.open, spy)
            assertTrue(f.personal in spy.blobGets, "$changed: ${spy.sent}")
        }
    }

    /**
     * The seal logic runs for a skipped vault too: when this account owes a
     * seal, the vault is downloaded, as before.
     */
    @Test
    fun `a seal owed is not skipped`() {
        needLab()
        val f = four("p")
        assertTrue(f.open.account.pqReady)
        val file = f.open.account.vaultFile(f.personal)
        // This phone's own lines, unsealed here and in the agreed base (as an app that sealed nothing).
        val data = file.load()
        assertTrue(Changelog.sealsOf(data).isNotEmpty())
        data.remove(Changelog.SEALS_KEY)
        file.save(data)
        val base = file.loadBase()!!
        @Suppress("UNCHECKED_CAST")
        val origin = base.remove(Disk.BASE_ORIGIN_KEY) as Obj
        base.remove(Changelog.SEALS_KEY)
        file.saveBase(base, origin)
        f.open.load()
        val spy = Counting()
        val session = AccountSync.loggedIn(f.open.account, spy)
        try {
            AccountSync.reconcileVaults(f.open.account, session)
            val one = VaultSync(f.open.account, session, f.personal)
            val local = one.file.load()
            one.prepare(local)
            assertTrue(one.hasWork())
            assertFalse(one.skipped)
            assertEquals(listOf(f.personal), spy.blobGets)
            one.commit(local)
        } finally {
            session.logout()
        }
        assertTrue(Changelog.sealsOf(file.load()).isNotEmpty())
    }

    /** What a sync leaves behind: each vault's entries, log and seals here, and its revision there. */
    private fun snapshot(account: Account): Map<String, String> {
        val session = AccountSync.loggedIn(account)
        val revisions = try {
            (session.me()["vaults"] as JsonArray).associate { (it as JsonObject).text("id") to it.int("revision") }
        } finally {
            session.logout()
        }
        return account.vaultIds().associateWith { id ->
            val data = account.vaultFile(id).load()
            listOf(Py.dumps(Entries.accountsOf(data).sortedBy { it["id"] as String }, sortKeys = true),
                Changelog.linesOf(data).map { it["id"] as String }.sorted().joinToString(","),
                "${Changelog.sealsOf(data).size}", "${revisions[id]}").joinToString("\n")
        }
    }

    private fun copyFolder(from: File, to: File) {
        to.deleteRecursively()
        from.copyRecursively(to)
    }

    /**
     * The same start -- one vault changed here, one there, two untouched --
     * synced with the skip and without it: the same end, here and there.
     */
    @Test
    fun `skipping ends where a full download ends`() {
        needLab()
        val f = four("e")
        pc("add", mapOf("who" to f.partner, "name" to "Team", "site" to "From the partner", "password" to "p"))
        f.open.add(f.personal, "From the phone", "me", "x")

        val store = File(File(labFile!!).parentFile, "store")
        val saved = Files.createTempDirectory("speed-saved").toFile()
        try {
            copyFolder(f.folder, File(saved, "phone"))
            copyFolder(store, File(saved, "store"))

            val spy = Counting()
            sync(f.open, spy)
            assertEquals(setOf(f.team, f.personal), spy.blobGets.toSet(), "${spy.sent}")
            val withSkip = snapshot(f.open.account)

            copyFolder(File(saved, "phone"), f.folder)
            copyFolder(File(saved, "store"), store)
            val again = OpenAccount(AccountStore(f.folder, PasswordSecretStore(1, 64, 1))
                .unlock(f.open.account.username, f.password)).also { it.load() }
            val all = Counting()
            all.hideListing = true
            sync(again, all)
            assertEquals(again.account.vaultIds().toSet(), all.blobGets.toSet())
            assertEquals(withSkip, snapshot(again.account))
        } finally {
            saved.deleteRecursively()
        }
    }
}
