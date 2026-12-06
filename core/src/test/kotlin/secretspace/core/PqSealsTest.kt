package secretspace.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import secretspace.core.AccountCrypto as ac

/**
 * Post-quantum protection, step 2b (DESIGN-PQC.md §13): seals on the change
 * log -- the PC's tests/test_pq2b.py. Each author's new lines get ONE
 * ML-DSA-65 seal per sync -- a list of (line id, SHA-256 of the line's signed
 * message) with one signature -- in the vault's top-level ``change_seals``.
 * Per-line Ed25519 stays and alone decides OK / BAD; a seal only adds the
 * "post-quantum" mark in Activity.
 *
 * - made at sync (VaultSync), when this account's PQ is ready;
 * - merged as whole seals, kept while they cover a line still in the log, at most 200;
 * - a line is post-quantum checked only by a seal of its OWN author that
 *   lists its current hash and verifies with the author's checked ML-DSA key;
 * - an app from before 1.3 keeps the key as one it does not know.
 *
 * The lab part (tools/lab_server.py) has PCs and phones seal and sync the
 * same vaults, each checking the other's seals with its own code.
 */
class PqSealsTest {
    private val vault = "ab".repeat(16)

    companion object {
        private val people by lazy { mapOf("alice" to ac.newKeyset(), "bob" to ac.newKeyset()) }
    }

    private fun ks(who: String) = people.getValue(who)
    private fun key(who: String) = ac.mldsaPublicOf(ks(who))
    private fun unb64(text: Any?) = Base64.getDecoder().decode(text as String)

    @Suppress("UNCHECKED_CAST")
    private fun covers(seal: Map<String, Any?>) = seal["covers"] as List<List<Any?>>

    private fun Map<String, Any?>.with(vararg change: Pair<String, Any?>): Obj =
        LinkedHashMap(this).apply { for ((k, v) in change) put(k, v) }

    /** A signed log line by [who], as Changelog.record writes one. */
    private fun lineBy(keyset: Map<String, String>, who: String, n: Int, vaultHex: String = vault,
                       vararg more: Pair<String, Any?>): Obj {
        val line: Obj = linkedMapOf("id" to "%016x".format(n),
            "at" to "2026-12-05T10:%02d:%02d.%06d+00:00".format(n / 60 % 60, n % 60, n), "by" to who,
            "action" to "edited", "entry" to "e$n", "title" to "Site $n", "fields" to mutableListOf<Any?>("password"),
            "count" to 0L, "sig" to "", "v" to ac.NOW.number.toLong())
        for ((k, v) in more) line[k] = v
        line["sig"] = ac.sign(keyset, Changelog.message(vaultHex, line))
        return line
    }

    /** A seal over [lines] saying [by], signed with [keyset]. */
    private fun signedSeal(keyset: Map<String, String>, by: String, lines: List<Obj>, at: String = "2026-12-05T11:00:00",
                           hashes: Map<Any?, String> = emptyMap()): Obj {
        val seal: Obj = linkedMapOf("by" to by, "at" to at, "covers" to lines.map {
            mutableListOf(it["id"], hashes[it["id"]] ?: Changelog.lineHash(vault, it))
        }.toMutableList<Any?>())
        val sig = ac.signPq(keyset, Changelog.sealMessage(vault, seal))
        return linkedMapOf("id" to Changelog.sealIdOf(sig), "by" to by, "at" to at, "covers" to seal["covers"], "sig_pq" to sig)
    }

    // ===================================================================== A. making and checking a seal
    @Test fun aSealRoundTripCoversTheAuthorsNewLinesOnce() {
        val ks = ks("alice")
        val lines = (0 until 3).map { lineBy(ks, "alice", it) }
        val seal = Changelog.makeSeal(ks, vault, "alice", lines)!!
        assertEquals(lines.map { it["id"] }, covers(seal).map { it[0] })
        assertEquals(3309, unb64(seal["sig_pq"]).size)
        assertTrue(Changelog.sealValid(seal, vault, key("alice")))
        assertFalse(Changelog.sealValid(seal, "cd".repeat(16), key("alice")))
        assertTrue(lines.all { Changelog.pqChecked(it, listOf(seal), vault, key("alice")) })
        assertFalse(Changelog.pqChecked(lines[0], listOf(seal), vault, null))
        // nothing new: no seal; one new line: a seal of that line alone
        assertNull(Changelog.makeSeal(ks, vault, "alice", lines, listOf(seal)))
        assertEquals(seal["id"], Changelog.sealIdOf(seal["sig_pq"] as String))
        assertEquals(seal["id"], ac.sha256(unb64(seal["sig_pq"])).toHex().take(16))
        val more = lines + lineBy(ks, "alice", 3)
        val second = Changelog.makeSeal(ks, vault, "alice", more, listOf(seal))!!
        assertEquals(listOf(more[3]["id"]), covers(second).map { it[0] })
        val pairs = covers(seal).joinToString(",") { "[\"${it[0]}\",\"${it[1]}\"]" }
        assertEquals("[\"SecretSpace4 change seal\",\"$vault\",\"alice\",\"${seal["at"]}\",[$pairs]]",
            String(Changelog.sealMessage(vault, seal), Charsets.US_ASCII))
    }

    @Test fun aSealListsOnlyTheAuthorsOwnGenuineLines() {
        val ks = ks("alice")
        val mine = lineBy(ks, "alice", 1)
        val theirs = lineBy(ks("bob"), "bob", 2)
        val forged = lineBy(ks("bob"), "alice", 3)          // bob, who holds the vault key too, under alice's name
        val seal = Changelog.makeSeal(ks, vault, "alice", listOf(mine, theirs, forged))!!
        assertEquals(listOf(mine["id"]), covers(seal).map { it[0] })
        assertNull(Changelog.makeSeal(ks, vault, "alice", listOf(theirs, forged)))
    }

    @Test fun aSealForgedUnderThisNameDoesNotStopTheRealOne() {
        val ks = ks("alice")
        val lines = (0 until 2).map { lineBy(ks, "alice", it) }
        val fake = Changelog.makeSeal(ks("bob"), vault, "bob", listOf(lineBy(ks("bob"), "bob", 9)))!!
            .with("by" to "alice", "covers" to lines.map { mutableListOf(it["id"], Changelog.lineHash(vault, it)) })
        assertEquals(lines.map { Changelog.clean(it) }, Changelog.unsealed(ks, vault, "alice", lines, listOf(fake)))
        assertNotNull(Changelog.makeSeal(ks, vault, "alice", lines, listOf(fake)))
    }

    @Test fun aLineChangedAfterSealingIsNotPqChecked() {
        val ks = ks("alice")
        val line = lineBy(ks, "alice", 1)
        val seal = Changelog.makeSeal(ks, vault, "alice", listOf(line))!!
        val changed = lineBy(ks, "alice", 1, vault, "title" to "Another title")      // re-signed even
        assertEquals(line["id"], changed["id"])
        assertEquals(Changelog.OK, Changelog.check(changed, vault, ac.signingKeyOf(ks)))
        assertFalse(Changelog.pqChecked(changed, listOf(seal), vault, key("alice")))
        assertEquals(listOf(Changelog.SealProblem(seal["id"] as String, "alice", "line changed")),
            Changelog.sealProblems(listOf(changed), listOf(seal), vault) { key(it) })
        assertEquals(emptyList(), Changelog.sealProblems(listOf(line), listOf(seal), vault) { key(it) })
    }

    @Test fun aSealByAnotherAuthorNeverChecksALine() {
        val line = lineBy(ks("alice"), "alice", 1)
        // bob seals alice's line (a valid seal of his, over the right hash)
        var seal = signedSeal(ks("bob"), "bob", listOf(line))
        assertTrue(Changelog.sealValid(seal, vault, key("bob")))
        for (who in listOf("alice", "bob")) assertFalse(Changelog.pqChecked(line, listOf(seal), vault, key(who)))
        // ... nor does one that says "alice" but is signed by bob
        seal = signedSeal(ks("bob"), "alice", listOf(line))
        assertFalse(Changelog.pqChecked(line, listOf(seal), vault, key("alice")))
    }

    @Test fun aBadSealIsIgnoredAndNotedAndNeverMakesALineBad() {
        val ks = ks("alice")
        val line = lineBy(ks, "alice", 1)
        val seal = Changelog.makeSeal(ks, vault, "alice", listOf(line))!!
        val raw = unb64(seal["sig_pq"]).also { it[50] = (it[50].toInt() xor 1).toByte() }
        val sig = ac.b64(raw)
        val broken = seal.with("id" to Changelog.sealIdOf(sig), "sig_pq" to sig)
        assertFalse(Changelog.pqChecked(line, listOf(broken), vault, key("alice")))
        assertEquals(Changelog.OK, Changelog.check(line, vault, ac.signingKeyOf(ks)))
        assertEquals(listOf(Changelog.SealProblem(broken["id"] as String, "alice", "signature")),
            Changelog.sealProblems(listOf(line), listOf(broken), vault) { key(it) })
        // no key for the author: not judged, not noted
        assertEquals(emptyList(), Changelog.sealProblems(listOf(line), listOf(broken), vault) { null })
        // a good seal beside the broken one still checks the line
        assertTrue(Changelog.pqChecked(line, listOf(broken, seal), vault, key("alice")))
    }

    // ===================================================================== B. merging
    private fun fakeSeal(n: Int, lines: List<String>, by: String = "alice", at: String? = null): Obj {
        val sig = ac.b64(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
        return linkedMapOf("id" to Changelog.sealIdOf(sig), "by" to by, "at" to (at ?: "2026-12-05T%08d".format(n)),
            "covers" to lines.map { mutableListOf<Any?>(it, "0".repeat(64)) }.toMutableList<Any?>(), "sig_pq" to sig)
    }

    private fun logOf(vararg ids: String): List<Obj> =
        ids.map { linkedMapOf<String, Any?>("id" to it, "at" to "t", "by" to "alice", "action" to "added") }

    @Test fun mergeUnitesByIdAndIsTheSameEitherWay() {
        val log = logOf("a", "b", "c")
        val (one, two, three) = listOf(fakeSeal(1, listOf("a")), fakeSeal(2, listOf("b")), fakeSeal(3, listOf("c")))
        val merged = Changelog.mergeSeals(listOf(one, two), listOf(two, three), log = log)
        assertEquals(listOf(one, two, three).map { it["id"] }, merged.map { it["id"] })
        assertEquals(merged, Changelog.mergeSeals(listOf(two, three), listOf(one, two), log = log))
        // junk is dropped; an exact duplicate is one seal
        val junk = listOf(null, "x", linkedMapOf("id" to "zz"), one.with("covers" to mutableListOf(mutableListOf("a", "short"))),
            one.with("sig_pq" to ""), one.with("covers" to mutableListOf<Any?>()), one.with("id" to "0".repeat(16)),
            one.with("sig_pq" to two["sig_pq"]))
        assertEquals(listOf<Obj>(one), Changelog.mergeSeals(listOf(one) + junk, listOf(LinkedHashMap(one)), log = log))
        assertEquals(listOf<Obj>(one), Changelog.sealsOf(linkedMapOf("change_seals" to (junk + one).toMutableList())))
    }

    @Test fun aSealWhoseIdIsNotTheHashOfItsSignatureIsDropped() {
        val log = logOf("a")
        val one = fakeSeal(1, listOf("a"))
        assertEquals(listOf<Obj>(one), Changelog.mergeSeals(listOf(one), log = log))
        for (bad in listOf(one.with("id" to (one["id"] as String).reversed()), one.with("id" to "0".repeat(16)),
            one.with("sig_pq" to fakeSeal(2, listOf("a"))["sig_pq"]))) {
            assertEquals(emptyList(), Changelog.mergeSeals(listOf(bad), log = log))
            assertEquals(emptyList(), Changelog.sealsOf(linkedMapOf("change_seals" to mutableListOf<Any?>(bad))))
        }
    }

    @Test fun sealIdsReadBase64AsPythonsStrictDecoderDoes() {
        for (text in listOf("QQ", "QQ=", "QQ===", "QUJD=", "QUJD==", "QUI", "Q", "Q===", "QUJD\n", "QU JD", "=", "QQ==QQ==",
            "not base64 !")) assertNull(Changelog.sealIdOf(text), text)
        for (text in listOf("QQ==", "QUJD", "QUI=")) assertEquals(ac.sha256(Base64.getDecoder().decode(text)).toHex().take(16),
            Changelog.sealIdOf(text), text)
    }

    @Test fun aJunkSealWithAGenuineSealsIdNeverDisplacesIt() {
        val ks = ks("alice")
        val lines = (0 until 2).map { lineBy(ks, "alice", it) }
        val genuine = Changelog.makeSeal(ks, vault, "alice", lines)!!
        val mldsa = key("alice")
        // another signature under the genuine id: not its hash, dropped
        val forgedId = signedSeal(ks("bob"), "alice", lines).with("id" to genuine["id"])
        // the genuine signature (so the genuine id) copied onto changed content
        // -- sorting first in every order a tie-break could use -- kept beside
        // it, never instead of it, and checking nothing
        val copied = genuine.with("at" to "0000", "covers" to mutableListOf(mutableListOf(lines[0]["id"], "0".repeat(64))))
        assertEquals(genuine["id"], copied["id"])
        for (junk in listOf(forgedId, copied)) {
            for (merged in listOf(Changelog.mergeSeals(listOf(junk), listOf(genuine), log = lines),
                Changelog.mergeSeals(listOf(genuine), listOf(junk), log = lines),
                Changelog.mergeSeals(listOf(genuine, junk), log = lines),
                Changelog.mergeSeals(listOf(junk, genuine), log = lines))) {
                assertTrue(genuine in merged)
                assertTrue(lines.all { Changelog.pqChecked(it, merged, vault, mldsa) })
            }
        }
        assertEquals(listOf(genuine), Changelog.mergeSeals(listOf(forgedId), listOf(genuine), log = lines))
        assertEquals(listOf(copied, genuine), Changelog.mergeSeals(listOf(copied), listOf(genuine), log = lines))
        assertEquals(listOf(copied, genuine), Changelog.mergeSeals(listOf(genuine), listOf(copied), log = lines))
        assertFalse(Changelog.sealValid(copied, vault, mldsa))
    }

    @Test fun mergeKeepsASealWhileOneOfItsLinesIsInTheLog() {
        val log = logOf("b", "c")
        val gone = fakeSeal(1, listOf("a"))
        val half = fakeSeal(2, listOf("a", "b"))
        val live = fakeSeal(3, listOf("c"))
        assertEquals(listOf(half["id"], live["id"]), Changelog.mergeSeals(listOf(gone, half, live), log = log).map { it["id"] })
        assertEquals(emptyList(), Changelog.mergeSeals(listOf(gone, half, live), log = emptyList()))
    }

    @Test fun mergeKeepsAtMost200Newest() {
        val log = (0 until 250).map { linkedMapOf<String, Any?>("id" to "l$it", "at" to "t", "by" to "alice", "action" to "added") }
        val seals = (0 until 250).map { fakeSeal(it, listOf("l$it")) }
        val merged = Changelog.mergeSeals(seals.reversed(), log = log)
        assertEquals(200, Changelog.SEALS_LIMIT)
        assertEquals(200, merged.size)
        assertEquals(seals.drop(50).map { it["id"] }, merged.map { it["id"] })
    }

    @Test fun aThousandLineLogWithSealsStaysBounded() {
        val ks = ks("alice")
        var lines = listOf<Obj>()
        var seals = listOf<Obj>()
        for (batch in 0 until 150) {                                       // 1500 lines, 10 per sync
            val new = (0 until 10).map { lineBy(ks, "alice", batch * 10 + it) }
            seals = seals + Changelog.makeSeal(ks, vault, "alice", new)!!
            lines = Changelog.merge(lines, new)
            seals = Changelog.mergeSeals(seals, log = lines)
        }
        assertEquals(Changelog.CHANGES_LIMIT, lines.size)
        assertEquals(100, seals.size)                                      // only those of live lines
        val size = Py.dumps(mapOf("changes" to lines, "change_seals" to seals)).length
        assertTrue(Py.dumps(seals).length < 600_000 && size < 1_000_000)
        assertTrue(Changelog.pqChecked(lines[0], seals, vault, key("alice")))
        // the worst case, a seal per line: the cap holds it under 1 MB
        val oneEach = lines.takeLast(300).map { Changelog.makeSeal(ks, vault, "alice", listOf(it))!! }
        val capped = Changelog.mergeSeals(seals, oneEach, log = lines)
        assertTrue(capped.size == 200 && Py.dumps(capped).length < 1_000_000)
    }

    // ===================================================================== C. an older app keeps the seals
    @Test fun anAppFromBefore13PassesTheSealsOn() {
        val ks = ks("alice")
        val lines = (0 until 2).map { lineBy(ks, "alice", it) }
        val seal = Changelog.makeSeal(ks, vault, "alice", lines)!!
        val entry: Obj = linkedMapOf("id" to "e1", "site" to "Router", "username" to "", "password" to "p",
            "updated_at" to "2026-12-01T00:00:00+00:00")
        val sealed: Obj = linkedMapOf("accounts" to mutableListOf<Any?>(entry), "changes" to lines.toMutableList<Any?>(),
            "change_seals" to mutableListOf<Any?>(seal))
        val plain: Obj = linkedMapOf("accounts" to mutableListOf<Any?>(entry), "changes" to lines.toMutableList<Any?>())
        val known = Merge.KNOWN_VAULT_KEYS
        var out: Obj? = null
        try {
            Merge.KNOWN_VAULT_KEYS = known - Changelog.SEALS_KEY          // the old app's view: a key it does not know
            for ((base, local, remote) in listOf(Triple(plain, plain, sealed), Triple(sealed, sealed, plain),
                Triple(null, plain, sealed))) {
                val result = Merge.mergeVaults(base?.let { Py.deepCopyObj(it) }, Py.deepCopyObj(local), Py.deepCopyObj(remote))
                out = Entries.validateVault(Merge.mergedVault(Py.deepCopyObj(local), Merge.resolve(result), result.extra))
                assertEquals(listOf<Any?>(seal), out[Changelog.SEALS_KEY])
            }
        } finally {
            Merge.KNOWN_VAULT_KEYS = known
        }
        assertTrue(Changelog.SEALS_KEY in Merge.KNOWN_VAULT_KEYS)
        // ... and this version still checks the lines by it
        assertTrue(lines.all { Changelog.pqChecked(it, Changelog.sealsOf(out), vault, key("alice")) })
    }

    // ===================================================================== F. the vectors every port is held to
    @Test fun theChangeSealVectors() {
        val v = Py.asObj(Py.native(Json.parseToJsonElement(javaClass.getResource("/vectors.json")!!.readText(Charsets.UTF_8))))!!
        val group = Py.asObj(v["pq_change_seals"])!!
        val vaultHex = group["vault_hex"] as String
        val authors = Py.asObj(group["authors"])!!.mapValues { (_, keys) ->
            Py.asObj(keys)!!.mapValues { unb64(it.value) }
        }
        @Suppress("UNCHECKED_CAST")
        val lines = group["lines"] as List<Obj>
        for (line in lines) {
            val by = line["by"] as String
            assertEquals(Changelog.OK, Changelog.check(line, vaultHex, authors.getValue(by)["signing_key"]))
            assertEquals(line["hash"], Changelog.lineHash(vaultHex, line))
        }
        @Suppress("UNCHECKED_CAST")
        val cases = group["seals"] as List<Obj>
        assertTrue(cases.count { it["sig_valid"] == true } >= 3)
        assertTrue(cases.count { it["sig_valid"] == false } >= 3)
        assertTrue(cases.count { it["id_valid"] == false } >= 2)
        for (c in cases) {
            val why = c["why"] as String
            val seal = Py.asObj(c["seal"])!!
            val by = seal["by"] as String
            assertEquals(c["id_valid"], seal["id"] == ac.sha256(unb64(seal["sig_pq"])).toHex().take(16), why)
            assertEquals(c["id_valid"], Changelog.sealsOf(linkedMapOf("change_seals" to mutableListOf<Any?>(seal))).isNotEmpty(), why)
            assertEquals(c["message"], ac.b64(Changelog.sealMessage(vaultHex, seal)), why)
            assertEquals(c["sig_valid"], Changelog.sealValid(seal, vaultHex, authors.getValue(by)["mldsa_public"]), why)
            assertEquals(c["checks"], lines.filter {
                Changelog.pqChecked(it, listOf(seal), vaultHex, authors.getValue(it["by"] as String)["mldsa_public"])
            }.map { it["id"] }, why)
        }
    }

    // ===================================================================== D. sync, against the real server, with PCs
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

    /** An account made on a PC (that PC stays in the lab), signed in on a fresh phone. */
    private fun phone(who: String): OpenAccount = signIn(who, pc("new_account", mapOf("who" to who)))

    /** The account a PC made ([made]: new_account's reply), signed in on a fresh phone. */
    private fun signIn(who: String, made: Obj): OpenAccount {
        val store = AccountStore(Files.createTempDirectory("pq2b-$who").toFile(), PasswordSecretStore(1, 64, 1))
        val signed = AccountSync.signIn(store, url, ca, who, made["password"] as String, made["secret_key_text"] as String)
        return OpenAccount(signed.account).also { it.load() }
    }

    private fun sync(open: OpenAccount) = open.sync { _, result -> fail("no conflicts expected: ${result.conflicts}") }

    /** 5.0 has no switch: post-quantum is always ready. */
    private fun pqOn(open: OpenAccount) = assertTrue(open.account.pqReady, "post-quantum protection is ready")

    /** [work] with the PCs making no seals (as an app before 4.17 left its lines); sealing again afterwards. */
    private fun <T> withoutPcSeals(work: () -> T): T {
        pc("sealing", mapOf("on" to false))
        try {
            return work()
        } finally {
            pc("sealing", mapOf("on" to true))
        }
    }

    /** This phone forgets [who]'s PQ keys (as one that met them before they had any), keeping the rest. */
    private fun forgetPqKeys(open: OpenAccount, who: String) {
        val seen = open.account.contact(who)!!
        open.account.rememberContact(who, seen.publicKey, seen.signingKey, seen.verified)
    }

    /** A vault of [open]'s with one entry, on the server, shared with [with] as editors. */
    private fun team(open: OpenAccount, vararg with: String): String {
        val team = open.createVault("Team")
        open.add(team, "Router", "me", "r0uter")
        sync(open)
        for (who in with) open.share(team, open.lookUp(who), AccountStore.ROLE_EDITOR)
        return team
    }

    private fun sealsIn(open: OpenAccount, vaultId: String) = Changelog.sealsOf(open.account.vaultFile(vaultId).load())

    private fun serverSeals(open: OpenAccount, vaultId: String): List<Obj> {
        val session = AccountSync.loggedIn(open.account)
        try {
            return Changelog.sealsOf(open.account.vaultFile(vaultId).decrypt(session.getVault(vaultId).blob!!))
        } finally {
            session.logout()
        }
    }

    /** The PC's own sync of one vault, without the vault list (account_sync.AccountSync as the PC's sync_vault). */
    private fun syncVault(open: OpenAccount, vaultId: String) {
        val session = VaultSync(open.account, null, vaultId)
        try {
            val local = session.file.load()
            val result = session.prepare(local)
            if (!session.hasWork()) return
            assertTrue(result.conflicts.isEmpty())
            session.commit(local)
        } finally {
            session.close()
        }
        open.load()
    }

    private fun marks(open: OpenAccount, vaultId: String) = open.activity(vaultId).map { it.by to it.pq }

    /** What a PC of [who] sees in its vault [name] after a sync, with the PC's changelog code. */
    private class PcView(reply: Obj) {
        @Suppress("UNCHECKED_CAST")
        val seals = reply["seals"] as List<Obj>
        @Suppress("UNCHECKED_CAST")
        val valid = reply["valid"] as List<Boolean>
        @Suppress("UNCHECKED_CAST")
        val rows = (reply["rows"] as List<List<Any?>>).map { Triple(it[0] as String, it[1] as String, it[2] as Boolean) }
        @Suppress("UNCHECKED_CAST")
        val problems = (reply["problems"] as List<List<Any?>>).map { it[1] to it[2] }
    }

    private fun pcSees(who: String, name: String = "Team") = PcView(pc("seals", mapOf("who" to who, "name" to name)))

    @Test fun oneSealPerSyncHoweverManySavesAndThePcChecksIt() {
        needLab()
        val a = phone("s2b1")
        pqOn(a)
        val team = a.createVault("Team")
        for (site in listOf("Router", "Mail", "Bank")) a.add(team, site, "me", "pw-$site")
        sync(a)
        val seal = sealsIn(a, team).single()
        assertEquals("s2b1", seal["by"])
        assertEquals(3, covers(seal).size)
        assertEquals(listOf(seal), serverSeals(a, team))
        assertTrue(a.activity(team).all { it.pq == OpenAccount.PQ_SEALED && it.state == Changelog.OK })
        sync(a)                                                            // nothing new: none
        assertEquals(listOf(seal), sealsIn(a, team))
        a.add(team, "VPN", "me", "vpn")
        sync(a)
        val (first, second) = sealsIn(a, team)
        assertEquals(seal, first)
        assertEquals(1, covers(second).size)
        assertEquals(listOf(first, second), serverSeals(a, team))
        // the account's PC takes them, and its own changelog code checks every line by them
        val onPc = pcSees("s2b1")
        assertEquals(listOf(first, second), onPc.seals)
        assertEquals(listOf(true, true), onPc.valid)
        assertEquals(List(4) { Triple("s2b1", Changelog.OK, true) }, onPc.rows)
        assertEquals(emptyList(), onPc.problems)
    }

    /** Lines from before 5.0 (made by an app before 4.17: no seals) get their seal at this phone's next sync. */
    @Test fun linesFromBefore50AreSealedAtTheNextSync() {
        needLab()
        val made = pc("new_account", mapOf("who" to "s2b2"))
        withoutPcSeals { pc("make_vault", mapOf("who" to "s2b2", "name" to "Team", "site" to "Router", "password" to "r0uter")) }
        val a = signIn("s2b2", made)                                       // signing in fetches, and seals nothing
        val team = a.vaults().single { it.name == "Team" }.id
        assertFalse(Changelog.SEALS_KEY in a.account.vaultFile(team).load())
        assertEquals(listOf(OpenAccount.PQ_NOT_SEALED), a.activity(team).map { it.pq })
        // the lines written before get their seal at the next sync, even with nothing else to sync
        sync(a)
        val seal = sealsIn(a, team).single()
        assertEquals(1, covers(seal).size)
        assertEquals(listOf(seal), serverSeals(a, team))
        assertEquals(listOf(OpenAccount.PQ_SEALED), a.activity(team).map { it.pq })
    }

    @Test fun aReaderNeverSeals() {
        needLab()
        val made = pc("new_account", mapOf("who" to "s2b3"))
        val a = withoutPcSeals {                                           // lines from before the seals
            pc("make_vault", mapOf("who" to "s2b3", "name" to "Team", "site" to "Router", "password" to "r0uter"))
            val phone = signIn("s2b3", made)
            // something to take from the server (the account's PC adds an entry), so the reader's sync does commit
            pc("add", mapOf("who" to "s2b3", "name" to "Team", "site" to "Mail", "password" to "m4il"))
            phone
        }
        val team = a.vaults().single { it.name == "Team" }.id
        pqOn(a)
        a.account.markVault(team, "role" to JsonPrimitive(AccountStore.ROLE_READER))
        assertFalse(a.account.vaultFile(team).canWrite)
        syncVault(a, team)
        assertEquals(2, Changelog.linesOf(a.account.vaultFile(team).load()).size)
        assertEquals(emptyList(), sealsIn(a, team))
        a.account.markVault(team, "role" to JsonPrimitive(AccountStore.ROLE_OWNER))
        syncVault(a, team)
        assertEquals(1, sealsIn(a, team).size)
    }

    /** The phone and the account's PC each seal their own lines in one vault; each checks the other's seal. */
    @Test fun aPhoneAndAPcOfOneAccountCheckEachOthersSeals() {
        needLab()
        val a = phone("s2b7")
        pqOn(a)
        val team = a.createVault("Team")
        a.add(team, "Router", "me", "r0uter")
        sync(a)
        val mine = sealsIn(a, team).single()
        pc("pq_on", mapOf("who" to "s2b7"))
        pc("sync", mapOf("who" to "s2b7"))
        pc("add", mapOf("who" to "s2b7", "name" to "Team", "site" to "Mail", "password" to "m4il"))
        val onPc = pcSees("s2b7")
        assertEquals(2, onPc.seals.size)
        assertEquals(mine, onPc.seals[0])
        assertEquals(listOf(true, true), onPc.valid)
        assertEquals(List(2) { Triple("s2b7", Changelog.OK, true) }, onPc.rows)
        sync(a)
        val (first, second) = sealsIn(a, team)
        assertEquals(mine, first)
        assertEquals(onPc.seals[1], second)
        val log = Changelog.linesOf(a.account.vaultFile(team).load())
        assertEquals(listOf(log[1]["id"]), covers(second).map { it[0] })   // the PC sealed only its new line
        assertTrue(Changelog.sealValid(second, team, ac.mldsaPublicOf(a.account.keyset)))
        assertEquals(listOf("s2b7" to OpenAccount.PQ_SEALED, "s2b7" to OpenAccount.PQ_SEALED), marks(a, team))
        assertEquals(emptyList(), a.ignoredSeals(team))
    }

    /** The phone seals at every sync; a member's PC, which took the vault with the phone account's PQ keys, checks it. */
    @Test fun aMembersPcSeesThePhonesSealsAndThePhoneSeesItsLines() {
        needLab()
        val a = phone("s2a4")
        pc("new_account", mapOf("who" to "s2b4"))
        val team = team(a, "s2b4")
        pc("sync", mapOf("who" to "s2b4"))                                 // bob's PC takes the vault and alice's PQ keys
        pqOn(a)
        a.add(team, "Mail", "me", "m4il")
        sync(a)
        assertEquals(2, sealsIn(a, team).size)                             // one per sync
        assertEquals(listOf("s2a4" to OpenAccount.PQ_SEALED, "s2a4" to OpenAccount.PQ_SEALED), marks(a, team))
        // alice's PC: her own key, nothing to look up
        assertEquals(List(2) { Triple("s2a4", Changelog.OK, true) }, pcSees("s2a4").rows)
        // bob's PC holds her checked PQ keys (taken with the vault): marked
        val bobs = pcSees("s2b4")
        assertEquals(List(2) { Triple("s2a4", Changelog.OK, true) }, bobs.rows)
        assertEquals(listOf(true, true), bobs.valid)
        // bob writes a line on his PC: 5.0 seals his batch too
        pc("add", mapOf("who" to "s2b4", "name" to "Team", "site" to "Bank", "password" to "b4nk"))
        sync(a)
        assertEquals(listOf("s2a4", "s2a4", "s2b4"), sealsIn(a, team).map { it["by"] })
        assertEquals(listOf("s2b4" to OpenAccount.PQ_SEALED, "s2a4" to OpenAccount.PQ_SEALED, "s2a4" to OpenAccount.PQ_SEALED), marks(a, team))
    }

    /** The other way: a PC seals; a phone without the PC account's PQ keys shows "classic" until Check signatures. */
    @Test fun aPhoneMemberSeesAPcsSealsAfterCheckSignatures() {
        needLab()
        pc("new_account", mapOf("who" to "s2a5"))
        val b = phone("s2b5")
        pc("make_vault", mapOf("who" to "s2a5", "name" to "Team", "site" to "Router", "password" to "r0uter"))
        pc("share", mapOf("who" to "s2a5", "name" to "Team", "to" to "s2b5", "role" to AccountStore.ROLE_EDITOR))
        sync(b)                                                            // the phone meets alice with her PQ keys
        val team = b.vaults().single { it.name == "Team" }.id
        assertNotNull(b.account.contact("s2a5")!!.mldsaPublic)
        forgetPqKeys(b, "s2a5")                                            // a phone without them
        pc("add", mapOf("who" to "s2a5", "name" to "Team", "site" to "Mail", "password" to "m4il"))
        sync(b)
        assertEquals(listOf("s2a5", "s2a5"), sealsIn(b, team).map { it["by"] })   // one per sync of alice's PC
        assertEquals(List(2) { Changelog.OK to OpenAccount.PQ_CLASSIC }, b.activity(team).map { it.state to it.pq })
        assertEquals(setOf("s2a5"), b.sealedWithoutKeys(team))
        b.fetchKeys(b.sealedWithoutKeys(team))                             // Activity -> Check signatures
        assertNotNull(b.account.contact("s2a5")!!.mldsaPublic)
        assertEquals(List(2) { Changelog.OK to OpenAccount.PQ_SEALED }, b.activity(team).map { it.state to it.pq })
        assertEquals(emptySet(), b.sealedWithoutKeys(team))
        assertEquals(emptyList(), b.ignoredSeals(team))
        // the phone seals its own line in the same vault; alice's PC checks it with the phone account's PQ keys
        pqOn(b)
        b.add(team, "Bank", "me", "b4nk")
        sync(b)
        assertEquals(listOf("s2a5", "s2a5", "s2b5"), sealsIn(b, team).map { it["by"] })
        assertEquals(listOf("s2b5" to OpenAccount.PQ_SEALED, "s2a5" to OpenAccount.PQ_SEALED, "s2a5" to OpenAccount.PQ_SEALED), marks(b, team))
        assertEquals(true, pc("note_pq_keys", mapOf("who" to "s2a5", "contact" to "s2b5"))["mldsa"])
        val onPc = pcSees("s2a5")
        assertEquals(listOf(true, true, true), onPc.valid)
        assertEquals(listOf(Triple("s2a5", Changelog.OK, true), Triple("s2a5", Changelog.OK, true),
            Triple("s2b5", Changelog.OK, true)), onPc.rows)
    }

    /** A member forges a seal under the owner's name: ignored and noted, on the owner's phone and PC alike. */
    @Test fun aTamperedSealFromTheServerIsIgnoredAndNoted() {
        needLab()
        val a = phone("s2a6")
        val b = phone("s2b6")
        val team = team(a, "s2b6")
        pqOn(a)
        sync(a)
        sync(b)
        val file = b.account.vaultFile(team)
        val data = file.load()
        val seal = Changelog.sealsOf(data).single()
        // under alice's name, but signed by bob, over her line
        val forged: Obj = linkedMapOf("by" to "s2a6", "at" to seal["at"], "covers" to seal["covers"])
        val sig = ac.signPq(b.account.keyset, Changelog.sealMessage(team, forged))
        data[Changelog.SEALS_KEY] = mutableListOf<Any?>(seal, linkedMapOf("id" to Changelog.sealIdOf(sig), "by" to "s2a6",
            "at" to seal["at"], "covers" to seal["covers"], "sig_pq" to sig))
        file.save(data)
        val session = AccountSync.loggedIn(b.account)
        try {
            session.putVault(team, file.encryptForServer(data), session.getVault(team).revision)
        } finally {
            session.logout()
        }
        sync(a)
        assertEquals(listOf(Changelog.OK to OpenAccount.PQ_SEALED), a.activity(team).map { it.state to it.pq })  // her own seal too
        assertEquals(listOf("s2a6" to "signature"), a.ignoredSeals(team).map { it.by to it.why })
        assertEquals(2, sealsIn(a, team).size)
        val onPc = pcSees("s2a6")
        assertEquals(listOf(Triple("s2a6", Changelog.OK, true)), onPc.rows)
        assertEquals(listOf("s2a6" to "signature"), onPc.problems)
        assertNotEquals(onPc.valid[0], onPc.valid[1])
    }
}
