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
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.assertNotNull
import kotlin.test.fail

/** The lab server (tools/lab_server.py) for the tests of 6.0.1: accounts made on a PC, phones that sign in to them. */
object Lab {
    private val file = System.getenv("SECRETSPACE_LAB")?.takeIf { it.isNotEmpty() }
    private val lab by lazy { Json.parseToJsonElement(File(file!!).readText(Charsets.UTF_8)).jsonObject }
    val url get() = lab["url"]!!.jsonPrimitive.content
    val ca get() = lab["ca_file"]!!.jsonPrimitive.content

    fun need() {
        if (System.getenv("SECRETSPACE_LAB_REQUIRED") == "1") assertNotNull(file, "the lab server did not start")
        assumeTrue(file != null, "no lab server (tools/lab_server.py)")
    }

    /** One step on a PC, done by the PC's own code. */
    fun pc(action: String, vararg body: Pair<String, Any?>): Obj {
        val c = URI(lab["control"]!!.jsonPrimitive.content + "/" + action).toURL().openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.readTimeout = 120_000
        c.outputStream.use { it.write(Py.dumps(body.toMap()).toByteArray(Charsets.UTF_8)) }
        val status = c.responseCode
        val text = (if (status < 400) c.inputStream else c.errorStream).use { it.readBytes().toString(Charsets.UTF_8) }
        val reply = Py.asObj(Py.native(Json.parseToJsonElement(text)))!!
        if (status != 200) fail("the PC could not $action: ${reply["error"]}\n${reply["trace"]}")
        return reply
    }

    /** A PC has what is on the server, and gives the entry another password there. */
    fun pcChanges(who: String, site: String, password: String) {
        pc("sync", "who" to who)
        pc("edit", "who" to who, "site" to site, "fields" to mapOf("password" to password))
        check(onPc(who, "Personal", site).single()["password"] == password)
    }

    /** What an entry ``site`` of a PC's vault is there, after a sync of that PC. */
    fun onPc(who: String, vault: String, site: String): List<Obj> {
        val found = Py.asObj(Py.asObj(pc("sync", "who" to who)["vaults"])!![vault]) ?: return emptyList()
        return Entries.accountsOf(Py.asObj(found["data"])!!).filter { it["site"] == site }
    }

    class Phone(val store: AccountStore, val who: String, val password: String, val secretKey: String, var open: OpenAccount) {
        val personal: String get() = open.account.personalId
        /** What is written on this phone now, read as a start of the app would. */
        fun again(): OpenAccount = OpenAccount(store.unlock(who, password)).also { it.load() }
        fun sites(vaultId: String = personal, from: OpenAccount = open) =
            Entries.accountsOf(from.data.getValue(vaultId)).map { it["site"] as String }
    }

    private var made = 0

    /** A new account, made on a PC that stays in the lab, on a phone of its own. */
    fun phone(tag: String): Phone {
        need()
        val who = "x601$tag${++made}"
        val kit = pc("new_account", "who" to who)
        val store = AccountStore(Files.createTempDirectory(who).toFile(), PasswordSecretStore(1, 64, 1))
        val password = kit["password"] as String
        val key = kit["secret_key_text"] as String
        val open = OpenAccount(AccountSync.signIn(store, url, ca, who, password, key).account).also { it.load() }
        return Phone(store, who, password, key, open)
    }

    /** The server; ``before`` runs ahead of each request, told how many came before it. */
    class Watched(val before: (n: Int, call: String) -> Unit = { _, _ -> }) : AccountServer(url, ca) {
        val sent = mutableListOf<String>()
        override fun request(method: String, path: String, body: JsonElement?, headers: Map<String, String>,
                             signed: SignedBody?): JsonObject {
            sent += "$method $path"
            before(sent.size - 1, sent.last())
            return super.request(method, path, body, headers, signed)
        }
    }

    /** As the app's window does it: on another thread than the sync, which must not make it wait. */
    fun <T> elsewhere(work: () -> T): T = CompletableFuture.supplyAsync(work).get(20, TimeUnit.SECONDS)

    fun sync(open: OpenAccount, server: AccountServer? = null) =
        open.sync(server) { _, result -> fail("no conflicts expected: ${result.conflicts}") }
}
