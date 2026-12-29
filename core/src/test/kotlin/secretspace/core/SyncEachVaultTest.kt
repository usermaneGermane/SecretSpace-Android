package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import secretspace.core.AccountCrypto as ac

/**
 * SEC-64: a vault that cannot be synced is left out and named, and the
 * vaults after it are synced; nothing of it is sent. Against the real
 * server (tools/lab_server.py).
 */
class SyncEachVaultTest {
    private val labFile = System.getenv("SECRETSPACE_LAB")?.takeIf { it.isNotEmpty() }
    private val lab by lazy { Json.parseToJsonElement(File(labFile!!).readText(Charsets.UTF_8)).jsonObject }
    private val url get() = lab["url"]!!.jsonPrimitive.content
    private val ca get() = lab["ca_file"]!!.jsonPrimitive.content

    private fun pc(action: String, body: Map<String, Any?>): Obj {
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

    /** The server, with every call noted; ``trouble`` may throw in place of one. */
    private inner class Spy(val trouble: (method: String, path: String) -> Unit = { _, _ -> }) : AccountServer(url, ca) {
        val sent = mutableListOf<Pair<String, String>>()
        override fun request(method: String, path: String, body: JsonElement?, headers: Map<String, String>,
                             signed: SignedBody?): JsonObject {
            sent += method to path
            trouble(method, path)
            return super.request(method, path, body, headers, signed)
        }
    }

    private class Phone(val open: OpenAccount, val alpha: String, val beta: String, val gamma: String)

    /** An account with Alpha, Beta and Gamma on the server, and a new entry in each that is not there yet. */
    private fun phone(who: String): Phone {
        if (System.getenv("SECRETSPACE_LAB_REQUIRED") == "1") assertNotNull(labFile, "the lab server did not start")
        assumeTrue(labFile != null, "no lab server (tools/lab_server.py)")
        val made = pc("new_account", mapOf("who" to who))
        val store = AccountStore(Files.createTempDirectory("each-$who").toFile(), PasswordSecretStore(1, 64, 1))
        val open = OpenAccount(AccountSync.signIn(store, url, ca, who, made["password"] as String,
            made["secret_key_text"] as String).account).also { it.load() }
        val ids = listOf("Alpha", "Beta", "Gamma").map { open.createVault(it) }
        assertTrue(sync(open).failed.isEmpty())
        ids.forEach { open.add(it, "New", "me", "n3w") }
        return Phone(open, ids[0], ids[1], ids[2])
    }

    private fun sync(open: OpenAccount, server: AccountServer? = null) =
        open.sync(server) { _, result -> fail("no conflicts expected: ${result.conflicts}") }

    /** The entries of a vault as the server holds it. */
    private fun onServer(p: Phone, vault: String): List<Any?> {
        val server = AccountSync.loggedIn(p.open.account)
        try {
            val blob = server.getVault(vault).blob ?: return emptyList()
            return Entries.accountsOf(p.open.account.vaultFile(vault).decrypt(blob)).map { it["site"] }
        } finally {
            server.logout()
        }
    }

    private fun touched(spy: Spy, vault: String) = spy.sent.filter { vault in it.second }

    @Test fun aVaultWhoseKeyIsNotTrustedIsLeftOutAndTheOthersSync() {
        val p = phone("each1")
        // An entry on its way from Beta to Alpha, and one from Alpha to Gamma.
        val bank = p.open.add(p.beta, "Bank", "me", "b4nk")
        p.open.move(p.beta, bank["id"] as String, p.alpha)
        val desk = p.open.add(p.alpha, "Desk", "me", "d3sk")
        p.open.move(p.alpha, desk["id"] as String, p.gamma)
        // The server offers another key for Alpha under the same number: nothing honest does that.
        val members = Py.asObj(pc("members_get", mapOf("vault" to p.alpha))["members"])!!
        val mine = Py.asObj(Py.asObj(members["members"])!!["each1"])!!
        val real = mine["wrapped_key"]
        mine["wrapped_key"] = p.open.account.wrapForSelf(ac.newVaultKey(), p.alpha.fromHex())
        pc("members_put", mapOf("vault" to p.alpha, "members" to members))

        val spy = Spy()
        val report = sync(p.open, spy)
        assertEquals(listOf("Alpha"), report.failed.map { it.name })
        assertContains(report.failed.single().message, "is not the one this phone holds")
        assertEquals(emptyList(), touched(spy, p.alpha), "nothing of Alpha is sent or asked for")
        assertEquals(listOf("New"), onServer(p, p.beta).filter { it != "Bank" })
        assertEquals(setOf<Any?>("New", "Desk"), onServer(p, p.gamma).toSet())
        assertTrue("Bank" in onServer(p, p.beta), "its copy is not on the server yet, so the original stays")

        // The key is the right one again: the next sync does the rest.
        mine["wrapped_key"] = real
        pc("members_put", mapOf("vault" to p.alpha, "members" to members))
        assertTrue(sync(p.open).failed.isEmpty())
        assertEquals(setOf<Any?>("New", "Bank"), onServer(p, p.alpha).toSet())
        assertEquals(listOf<Any?>("New"), onServer(p, p.beta))
    }

    @Test fun aVaultTheServerRefusesIsLeftOutAndTheOthersSync() {
        val p = phone("each2")
        val report = sync(p.open, Spy { method, path ->
            if (method == "PUT" && path == "/v2/vaults/${p.alpha}") throw SyncError("Server error 500.")
            if (method == "PUT" && path == "/v2/vaults/${p.beta}") throw Conflict409("The vault changed on the server.")
        })
        assertEquals(listOf("Alpha: Server error 500.", "Beta: The vault changed on the server."),
            report.failed.map { "${it.name}: ${it.message}" })
        assertEquals(listOf<Any?>("New"), onServer(p, p.gamma))
        assertEquals(emptyList(), onServer(p, p.alpha))
        // nothing is lost: the next sync puts them there
        assertTrue(sync(p.open).failed.isEmpty())
        assertEquals(listOf<Any?>("New"), onServer(p, p.alpha))
        assertEquals(listOf<Any?>("New"), onServer(p, p.beta))
    }

    @Test fun aVaultFileThatCannotBeReadHereIsLeftOutAndTheOthersSync() {
        val p = phone("each3")
        val file = p.open.account.vaultFile(p.alpha).path
        listOf(file, File(file.path + Disk.BACKUP_SUFFIX)).forEach { it.writeText("damaged") }
        val spy = Spy()
        val report = sync(p.open, spy)
        assertEquals(listOf("Alpha"), report.failed.map { it.name })
        assertEquals(emptyList(), touched(spy, p.alpha))
        assertEquals(listOf<Any?>("New"), onServer(p, p.gamma))
    }

    @Test fun aServerThatIsGoneEndsTheSync() {
        val p = phone("each4")
        val spy = Spy { method, path ->
            if (method == "PUT" && path == "/v2/vaults/${p.alpha}") throw ServerUnreachable(url, "timeout")
        }
        assertFailsWith<ServerUnreachable> { sync(p.open, spy) }
        assertEquals(emptyList(), touched(spy, p.gamma), "the others are not tried")
    }
}
