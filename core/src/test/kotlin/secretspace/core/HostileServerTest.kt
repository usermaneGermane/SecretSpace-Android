package secretspace.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import secretspace.core.Disk.flag
import secretspace.core.Disk.int
import secretspace.core.Disk.text
import java.io.File
import java.net.ServerSocket
import java.net.URLDecoder
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import secretspace.core.AccountCrypto as ac

/**
 * What a dishonest server can do to a phone, and no longer can (5.4.0,
 * SEC-67 and on): each attack against a server made up here, in memory, that
 * keeps accounts, vaults and members as the real one does and that the test
 * changes behind the phone's back. SharingTest and its neighbours do the
 * honest half against the real server.
 */
class HostileServerTest {
    // ------------------------------------------------------------------ the server
    private class Member(var role: String, var wrapped: String, var sig: String, var sigPq: String, var signer: String)
    private class Vault(var name: String, val kind: String, var generation: Int = 0, var revision: Int = 0,
                        var blob: String? = null, val members: MutableMap<String, Member> = linkedMapOf())

    private class World {
        val accounts = linkedMapOf<String, MutableMap<String, String>>()
        val vaults = linkedMapOf<String, Vault>()
        var rotated = 0
        /** Rewrites an answer: (method and path, who asks, answer). */
        var lie: (String, String, JsonObject) -> JsonObject = { _, _, reply -> reply }

        fun register(name: String, keyset: Map<String, String>, personal: String, recovery: String = "") {
            accounts[name] = (mapOf("username" to name, "public_key" to ac.b64(ac.publicKeyOf(keyset)),
                "signing_key" to ac.b64(ac.signingKeyOf(keyset)), "personal_vault" to personal, "recovery" to recovery) +
                ac.signPqKeys(keyset, name)).toMutableMap()
            vaults[personal] = Vault("", "personal").also { it.members[name] = Member("owner", "", "", "", "") }
        }
    }

    private inner class Fake(val world: World, val who: String) : AccountServer("http://test.invalid") {
        private fun view(id: String, v: Vault): JsonObject {
            val m = v.members.getValue(who)
            return buildJsonObject {
                put("id", JsonPrimitive(id)); put("kind", JsonPrimitive(v.kind)); put("name", JsonPrimitive(v.name))
                put("role", JsonPrimitive(m.role)); put("key_generation", JsonPrimitive(v.generation))
                put("members", JsonPrimitive(v.members.size)); put("revision", JsonPrimitive(v.revision))
                put("wrapped_key", JsonPrimitive(m.wrapped)); put("key_sig", JsonPrimitive(m.sig))
                put("key_sig_pq", JsonPrimitive(m.sigPq)); put("key_signer", JsonPrimitive(m.signer))
            }
        }

        override fun exchange(method: String, path: String, body: JsonElement?, headers: Map<String, String>,
                             signed: SignedBody?): JsonObject =
            world.lie("$method $path", who, answer(method, path, (body ?: signed?.invoke("-")) as? JsonObject ?: JsonObject(emptyMap()), headers))

        private fun answer(method: String, path: String, body: JsonObject, headers: Map<String, String>): JsonObject {
            val ok = JsonObject(emptyMap())
            val part = path.removePrefix("/").split("/").map { URLDecoder.decode(it, "UTF-8") }
            fun text(key: String) = body.text(key) ?: ""
            if (path == "/health") return buildJsonObject {
                put("version", JsonPrimitive("6.0.0")); put("api", JsonArray(listOf(JsonPrimitive(2))))
                put("features", JsonArray(listOf("vaults", "sharing", "recovery", "signed-keys", "format-2", "pq1", "pq2",
                    "pq-only", "login-sig").map { JsonPrimitive(it) }))
            }
            if (path == "/v2/challenge") return JsonObject(mapOf("nonce" to JsonPrimitive("A".repeat(40))))
            if (path == "/v2/login") return JsonObject(mapOf("session" to JsonPrimitive("s")))
            if (path == "/v2/me") return JsonObject(world.accounts.getValue(who).mapValues { JsonPrimitive(it.value) } + mapOf(
                "can_recover" to JsonPrimitive(true),
                "vaults" to JsonArray(world.vaults.filterValues { who in it.members }.map { (id, v) -> view(id, v) })))
            if (part[1] == "accounts") return JsonObject(world.accounts.entries.firstOrNull { it.key.equals(part[2], true) }?.value
                ?.mapValues { JsonPrimitive(it.value) } ?: throw SyncError("No such account."))
            if (path == "/v2/vaults" && method == "POST") {
                if (text("id") in world.vaults) throw Conflict409("The server already has another vault with this id.")
                world.vaults[text("id")] = Vault(text("name"), "shared").also {
                    it.members[who] = Member("owner", text("wrapped_key"), text("key_sig"), text("key_sig_pq"), who) }
                return ok
            }
            if (part[1] != "vaults") return ok
            val v = world.vaults[part[2]] ?: throw SyncError("No such vault.")
            when ("$method ${part.getOrElse(3) { "" }}") {
                "GET " -> return buildJsonObject {
                    put("blob", JsonPrimitive(v.blob ?: "")); put("revision", JsonPrimitive(v.revision)) }
                "PUT " -> {
                    if (headers["If-Match"] != "${v.revision}") throw Conflict409("moved on")
                    v.blob = text("blob"); v.revision++
                    return JsonObject(mapOf("revision" to JsonPrimitive(v.revision)))
                }
                "DELETE " -> world.vaults.remove(part[2])
                "PUT name" -> v.name = text("name")
                "GET members" -> return buildJsonObject {
                    put("key_generation", JsonPrimitive(v.generation))
                    put("members", JsonArray(v.members.map { (n, m) -> buildJsonObject {
                        put("username", JsonPrimitive(n)); put("role", JsonPrimitive(m.role)); put("format", JsonPrimitive(2))
                        put("wrap", JsonPrimitive(if (m.wrapped.isEmpty()) "classic" else ac.wrapKind(m.wrapped)))
                    } }))
                }
                "PUT members" -> v.members.getOrPut(part[4]) { Member("", "", "", "", "") }.let {
                    it.role = text("role")
                    if (text("wrapped_key").isNotEmpty()) {
                        it.wrapped = text("wrapped_key"); it.sig = text("key_sig"); it.sigPq = text("key_sig_pq"); it.signer = who
                    }
                }
                "POST rotate" -> {
                    world.rotated++
                    (body["remove"] as JsonArray).forEach { v.members.remove((it as JsonPrimitive).content) }
                    v.generation = body.int("generation")!!
                    v.name = text("name"); v.blob = text("blob"); v.revision++
                    for ((n, w) in body["wrapped_keys"] as JsonObject) v.members.getValue(n).let {
                        it.wrapped = (w as JsonPrimitive).content
                        it.sig = (body["key_sigs"] as JsonObject).text(n)!!
                        it.sigPq = (body["key_sigs_pq"] as JsonObject).text(n)!!
                        it.signer = who
                    }
                    return JsonObject(mapOf("revision" to JsonPrimitive(v.revision)))
                }
            }
            return ok
        }
    }

    // ------------------------------------------------------------------ the phones
    private class Phone(val world: World, val store: AccountStore, val open: OpenAccount, val phrase: String) {
        val account get() = open.account
    }

    private fun phone(world: World, name: String): Phone {
        val store = AccountStore(Files.createTempDirectory("phone-$name").toFile(), PasswordSecretStore(1, 64, 1))
        val keyset = ac.newKeyset()
        val secret = ac.newSecretKey()
        val salt = ac.randomBytes(16)
        val phrase = ac.newRecoveryPhrase()
        val (auk, login) = ac.deriveAccountKeys("pw", secret, name, salt, 1, 64, 1)
        val personal = ac.newVaultId().toHex()
        val me = JsonObject(mapOf("personal_vault" to JsonPrimitive(personal),
            "public_key" to JsonPrimitive(ac.b64(ac.publicKeyOf(keyset))),
            "keyset" to JsonPrimitive(ac.sealKeyset(auk, keyset, salt, ac.KDF_ARGON2ID, 1, 64, 1)),
            "recovery" to JsonPrimitive(ac.sealRecovery(phrase, name, keyset))))
        world.register(name, keyset, personal, me.text("recovery")!!)
        store.adoptFromServer(name, me, keyset, secret, login, "pw",
            JsonObject(mapOf("url" to JsonPrimitive("http://test.invalid"), "ca_file" to JsonPrimitive(""))))
            .saveVault(Entries.emptyVault())
        return Phone(world, store, OpenAccount(store.unlock(name, "pw")).also { it.load() }, phrase)
    }

    private fun Phone.sync() = open.sync(Fake(world, account.username)) { _, r -> fail("no conflicts expected: ${r.conflicts}") }

    private fun <T> Phone.on(work: (AccountServer) -> T): T {
        val s = AccountSync.loggedIn(account, Fake(world, account.username))
        try { return work(s) } finally { s.logout() }
    }

    private fun Phone.lookUp(who: String) = on { AccountSync.lookupContact(account, it, who) }
    private fun Phone.share(vault: String, who: String, role: String = AccountStore.ROLE_EDITOR) =
        on { AccountSync.shareVault(account, it, vault, AccountSync.lookupContact(account, it, who), role) }
    private fun Phone.changeKey(vault: String, remove: List<String> = emptyList()) = on {
        open.data[vault] = AccountSync.changeKey(account, it, vault, open.data.getValue(vault), remove) }
    private fun Phone.sites(vault: String) = Entries.accountsOf(open.data.getValue(vault)).map { it["site"] }

    /** A vault with one entry, on the server. */
    private fun Phone.team(name: String = "Team"): String {
        val id = open.createVault(name)
        open.add(id, "Router", "me", "r0uter")
        sync()
        return id
    }

    /** The server puts ``who`` among a vault's members by itself. */
    private fun World.invent(vault: String, who: String, role: String = "owner") {
        vaults.getValue(vault).members[who] = Member(role, "", "", "", who)
    }

    // ================================================================== S1: who gets a new key
    @Test fun aMemberTheServerInventedGetsNoKeyByItself() {
        val world = World()
        val alice = phone(world, "alice"); phone(world, "bob"); phone(world, "mallory")
        val team = alice.team()
        alice.share(team, "bob")
        world.invent(team, "mallory")            // her copy is not post-quantum: an "upgrade" is due
        val report = alice.sync()
        assertEquals(0, world.rotated, "no new key was made for her")
        assertEquals("", world.vaults.getValue(team).members.getValue("mallory").wrapped)
        assertEquals(listOf("Team"), report.toCheck)
        assertTrue(report.failed.isEmpty(), "the rest of the sync goes on")
        assertTrue(alice.open.vaults().single { it.id == team }.checkMembers)
        assertContains(alice.open.vaultStatus(team).first, "Check the members of this vault")
        assertNull(alice.account.contact("mallory"), "and she is not remembered as somebody known")
    }

    @Test fun nobodyUnconfirmedGetsAKeyTheUserAskedForEither() {
        val world = World()
        val alice = phone(world, "alice"); phone(world, "bob"); phone(world, "mallory")
        val team = alice.team()
        alice.share(team, "bob")
        // mallory is well known here, her fingerprint compared -- as a member of another vault
        alice.share(alice.team("Other"), "mallory")
        world.invent(team, "mallory")
        for (remove in listOf(emptyList(), listOf("bob"))) {
            val e = assertFailsWith<MembersNotConfirmed> { alice.changeKey(team, remove) }
            assertEquals(listOf("mallory"), e.names)
        }
        assertEquals(0, world.rotated)
        assertFalse(alice.on { AccountSync.pqUpgradeDue(alice.account, it, team) })
        // the check says who, and with which fingerprint; taking her out needs no word about her
        val found = alice.on { AccountSync.membersToCheck(alice.account, it, team) }.associateBy { it.username }
        assertEquals(setOf("bob", "mallory"), found.keys)
        assertTrue(found.getValue("bob").confirmed)
        assertFalse(found.getValue("mallory").confirmed)
        assertEquals(alice.lookUp("mallory").fingerprint, found.getValue("mallory").keys!!.fingerprint)
        alice.changeKey(team, listOf("mallory"))
        assertEquals(setOf("alice", "bob"), world.vaults.getValue(team).members.keys)
        assertEquals(1, world.rotated)
    }

    /** A vault shared before 5.4.0 has no list yet: one check, then it goes on by itself. */
    @Test fun aVaultSharedBeforeNeedsOneCheck() {
        val world = World()
        val alice = phone(world, "alice"); phone(world, "bob")
        val team = alice.team()
        alice.share(team, "bob")
        alice.account.markVault(team, "confirmed_members" to JsonObject(emptyMap()))
        world.lie = { call, _, reply -> if (!call.endsWith("/members") || reply["members"] == null) reply else JsonObject(reply +
            ("members" to JsonArray((reply["members"] as JsonArray).map { JsonObject(it as JsonObject + ("wrap" to JsonPrimitive("classic"))) }))) }
        assertEquals(listOf("Team"), alice.sync().toCheck)
        assertEquals(0, world.rotated)
        alice.open.confirmMember(team, alice.lookUp("bob"))
        val report = alice.sync()
        assertEquals(listOf("Team"), report.upgraded)
        assertEquals(emptyList(), report.toCheck)
        assertFalse(alice.open.vaults().single { it.id == team }.checkMembers)
        assertEquals(1, world.rotated)
    }

    @Test fun aVaultWithNoOtherMemberUpgradesByItself() {
        val world = World()
        val alice = phone(world, "alice")
        val team = alice.team()
        world.lie = { call, _, reply -> if (!call.endsWith("/members")) reply else JsonObject(reply +
            ("members" to JsonArray((reply["members"] as JsonArray).map { JsonObject(it as JsonObject + ("wrap" to JsonPrimitive("classic"))) }))) }
        assertEquals(listOf("Team"), alice.sync().upgraded)
        assertEquals(1, world.vaults.getValue(team).generation)
    }

    @Test fun aConfirmedMemberWithOtherKeysGetsNothing() {
        val world = World()
        val alice = phone(world, "alice"); phone(world, "bob")
        val team = alice.team()
        alice.share(team, "bob")
        world.register("bob", ac.newKeyset(), ac.newVaultId().toHex())
        assertFailsWith<KeyChanged> { alice.changeKey(team) }
        assertEquals(0, world.rotated)
        // ... also once the new keys are accepted elsewhere (another vault): the list keeps the fingerprint
        AccountSync.trustContact(alice.account, alice.lookUp("bob"), true)
        assertFailsWith<MembersNotConfirmed> { alice.changeKey(team) }
        assertEquals(0, world.rotated)
    }

    @Test fun whoeverLeftIsAskedAboutAgain() {
        val world = World()
        val alice = phone(world, "alice"); phone(world, "bob")
        val team = alice.team()
        alice.share(team, "bob")
        val copy = world.vaults.getValue(team).members.remove("bob")!!
        alice.sync()
        world.vaults.getValue(team).members["bob"] = copy
        assertFailsWith<MembersNotConfirmed> { alice.changeKey(team) }
    }

    /** The reviewers' second proof: asked about bob, the server answers about "bobx" with keys of its own. */
    @Test fun anAnswerAboutSomebodyElseIsRefused() {
        val world = World()
        val alice = phone(world, "alice"); phone(world, "bob"); phone(world, "bobx")
        val team = alice.team()
        alice.share(team, "bob")
        world.lie = { call, _, reply -> if (call == "GET /v2/accounts/bob/public-key")
            JsonObject(world.accounts.getValue("bobx").mapValues { JsonPrimitive(it.value) }) else reply }
        assertContains(assertFailsWith<SyncError> { alice.lookUp("bob") }.message!!, "answered about “bobx”")
        assertFailsWith<SyncError> { alice.changeKey(team) }
        assertEquals(0, world.rotated)
        // nor does a sign-in take another name than the one typed
        assertFailsWith<SyncError> { AccountSync.sameName("bob", JsonObject(mapOf("username" to JsonPrimitive("bobx")))) }
    }

    /** Pins are found under the asked name in any letter case, as the server finds the account. */
    @Test fun anotherLetterCaseIsNotAStranger() {
        val world = World()
        val alice = phone(world, "alice"); phone(world, "bob")
        AccountSync.trustContact(alice.account, alice.lookUp("bob"), true)
        assertEquals("known", alice.lookUp("BOB").status)
        world.register("bob", ac.newKeyset(), ac.newVaultId().toHex())
        world.lie = { call, _, reply -> if (call.endsWith("/public-key")) JsonObject(reply + ("username" to JsonPrimitive("Bob"))) else reply }
        assertEquals("changed", alice.lookUp("bob").status, "the reply's spelling does not make bob new")
        assertEquals("changed", alice.lookUp("BOB").status)
    }

    // ================================================================== S2: ids
    @Test fun anIdWrittenAnotherWayTouchesNothing() {
        val world = World()
        val alice = phone(world, "alice")
        alice.open.add(alice.account.personalId, "Bank", "me", "b4nk")
        alice.sync()
        val file = alice.account.vaultFile().path
        val bytes = file.readBytes()
        val id = alice.account.personalId
        for (bad in listOf(id.uppercase(), " $id", "../$id", id.dropLast(2), "", "z".repeat(32))) {
            world.lie = { call, _, reply -> if (call != "GET /v2/me") reply else JsonObject(reply + ("vaults" to JsonArray(
                (reply["vaults"] as JsonArray) + JsonObject(mapOf("id" to JsonPrimitive(bad), "role" to JsonPrimitive("editor")))))) }
            val report = alice.sync()
            assertEquals(1, report.failed.size, "said, for “$bad”")
            assertEquals(listOf(id), alice.account.vaultIds())
            assertContentEquals(bytes, file.readBytes())
        }
        world.lie = { _, _, reply -> reply }
        alice.sync()                                             // and no longer listed: nothing is deleted for it
        assertContentEquals(bytes, file.readBytes())
        assertFailsWith<IllegalArgumentException> { alice.account.adoptVault(id, "", "") }
        assertFailsWith<IllegalStateException> {
            alice.store.adoptFromServer("carl", JsonObject(mapOf("personal_vault" to JsonPrimitive(id.uppercase()))),
                alice.account.keyset, ByteArray(16), ByteArray(32), "pw", JsonObject(emptyMap()))
        }
    }

    // ================================================================== S3: a vault of one's own stays
    @Test fun aConflictOnCreatingAVaultKeepsIt() {
        val world = World()
        val alice = phone(world, "alice"); phone(world, "mallory")
        val id = alice.open.createVault("Mine")
        alice.open.add(id, "Bank", "me", "b4nk")
        world.vaults[id] = Vault("x", "shared").also { it.members["mallory"] = Member("owner", "", "", "", "mallory") }
        val report = alice.sync()
        assertEquals(listOf("Mine"), report.vaultList!!.gone)
        assertEquals(emptyList(), report.vaultList!!.removed)
        assertEquals(listOf("Bank"), alice.sites(id))
        assertContains(alice.open.vaultStatus(id).first, "another vault with this id")
        assertEquals(emptyList(), alice.sync().vaultList!!.gone, "said once")
        // put on the server: as a new vault, with the same entries
        val fresh = alice.open.putVaultBack(id)
        assertNotEquals(id, fresh)
        assertEquals(listOf("Mine"), alice.sync().vaultList!!.uploaded)
        assertEquals(listOf("Bank"), alice.sites(fresh))
        assertFalse(id in alice.account.vaultIds())
        assertTrue(world.vaults.getValue(fresh).blob!!.isNotEmpty())
        assertEquals(setOf("mallory"), world.vaults.getValue(id).members.keys, "the other vault was left alone")
    }

    @Test fun aConflictWithTheAccountsOwnUploadGoesOn() {
        val world = World()
        val alice = phone(world, "alice")
        val id = alice.team()
        alice.account.markVault(id, "on_server" to JsonPrimitive(false))      // as another device that restored it
        var asked = 0
        world.lie = { call, _, reply -> if (call == "GET /v2/me" && asked++ == 0) JsonObject(reply + ("vaults" to JsonArray(emptyList()))) else reply }
        val report = alice.sync()
        assertEquals(emptyList(), report.vaultList!!.gone + report.vaultList!!.removed)
        assertTrue(alice.account.vaultRecord(id).flag("on_server"))
        assertFalse(alice.account.vaultRecord(id).flag("gone_from_server"))
        assertEquals(listOf("Router"), alice.sites(id))
    }

    /** First "you are only an editor", then the vault is no longer listed: it was enough to delete it. */
    @Test fun aVaultOnceOwnedIsNeverDeletedByAServer() {
        for (atUnlock in listOf(false, true)) {
            val world = World()
            val alice = phone(world, "alice")
            val id = alice.team()
            world.vaults.getValue(id).members.getValue("alice").role = AccountStore.ROLE_EDITOR
            alice.sync()
            assertEquals(AccountStore.ROLE_EDITOR, alice.account.vaultRole(id))
            world.vaults.remove(id)
            if (atUnlock) assertEquals(emptyList(), AccountSync.checkMembership(alice.account, Fake(world, "alice")))
            val report = alice.sync()
            assertEquals(listOf("Team"), report.vaultList!!.gone)
            assertEquals(listOf("Router"), alice.sites(id))
            assertTrue(alice.open.vaults().single { it.id == id }.goneFromServer)
            assertEquals(id, alice.open.putVaultBack(id))
            assertEquals(listOf("Team"), alice.sync().vaultList!!.uploaded)
        }
    }

    @Test fun aVaultOnlySharedWithMeStillGoes() {
        val world = World()
        val alice = phone(world, "alice"); val bob = phone(world, "bob")
        val team = alice.team()
        alice.share(team, "bob")
        assertEquals(listOf("Team"), bob.sync().vaultList!!.added)
        assertFalse(bob.account.wasOwner(team))
        alice.changeKey(team, listOf("bob"))
        assertEquals(listOf("Team"), bob.sync().vaultList!!.removed)
        assertFalse(team in bob.account.vaultIds())
    }

    // ================================================================== S4: no way back to an old key
    @Test fun anOldKeyIsRefusedAlsoAfterTheVaultWasGone() {
        val world = World()
        val alice = phone(world, "alice"); val bob = phone(world, "bob"); phone(world, "eve")
        val team = alice.team()
        alice.share(team, "bob"); alice.share(team, "eve")
        bob.sync()
        val vault = world.vaults.getValue(team)
        val old = vault.members.getValue("bob").let { Member(it.role, it.wrapped, it.sig, it.sigPq, it.signer) }
        val oldName = vault.name
        alice.changeKey(team, listOf("eve"))
        bob.sync()
        assertEquals(1L, bob.account.vaultFile(team).generation)
        // the server takes it away, then brings it back under the key eve still has
        val now = vault.members.remove("bob")!!
        bob.sync()
        assertFalse(team in bob.account.vaultIds())
        vault.members["bob"] = old; vault.generation = 0; vault.name = oldName
        val report = bob.sync()
        assertContains(report.failed.single().message, "older key")
        assertFalse(team in bob.account.vaultIds())
        // the key it had last is fine
        vault.members["bob"] = now; vault.generation = 1
        vault.name = alice.account.vaultFile(team).sealedName()
        assertEquals(listOf("Team"), bob.sync().vaultList!!.added)
        // a phone that starts again remembers
        val again = bob.store.unlock("bob", "pw")
        assertTrue(again.keyIsOld(team, ac.unwrapKey(again.keyset, old.wrapped, team.fromHex(), "bob"), 0))
        val sealed = File(bob.store.accountDir("bob"), "account.json").readText()
        assertFalse("vault_keys_seen" in sealed || "was_owner" in sealed || "confirmed_members" in sealed, "sealed")
    }

    /** A vault put on the server again starts at generation 0 with the key it had: honest, for everybody in it. */
    @Test fun theSameKeyFromTheStartAgainIsFine() {
        val world = World()
        val alice = phone(world, "alice"); val bob = phone(world, "bob"); phone(world, "eve")
        val team = alice.team()
        alice.share(team, "bob"); alice.share(team, "eve")
        alice.changeKey(team, listOf("eve"))
        bob.sync()
        assertEquals(1L, bob.account.vaultFile(team).generation)
        world.vaults.remove(team)
        alice.sync()
        alice.open.putVaultBack(team)
        alice.sync()
        alice.share(team, "bob")
        val report = bob.sync()
        assertEquals(emptyList(), report.failed)
        assertEquals(0L, bob.account.vaultFile(team).generation)
        assertEquals(listOf("Router"), bob.sites(team))
    }

    // ================================================================== S5: nothing newer is lost
    @Test fun aVersionReplacedByASyncStaysInTheHistory() {
        fun entry(password: String, at: String) = linkedMapOf<String, Any?>("id" to "e1", "site" to "Bank", "username" to "me",
            "password" to password, "totp" to "", "updated_at" to at)
        fun vault(e: Obj): Obj = linkedMapOf("accounts" to mutableListOf<Any?>(e))
        val newest = entry("newest", "2026-12-02T00:00:00Z")
        // the server hands out an old copy of what this phone last agreed on
        val out = Merge.mergeVaults(vault(LinkedHashMap(newest)), vault(LinkedHashMap(newest)),
            vault(entry("old", "2026-01-01T00:00:00Z"))).accounts.single()
        assertEquals("old", out["password"])
        val kept = Py.asList(out["history"])!!.map { Py.asObj(it)!! }
        assertEquals(listOf<Any?>("newest"), kept.map { it["password"] })
        // an honest edit elsewhere has it in the history already: not twice
        val edited = entry("next", "2026-12-03T00:00:00Z")
        Entries.addRevision(edited, newest, listOf("password"))
        val once = Merge.mergeVaults(vault(LinkedHashMap(newest)), vault(LinkedHashMap(newest)), vault(edited)).accounts.single()
        assertEquals(1, Py.asList(once["history"])!!.size)
        // a history somebody cleared stays clear
        val cleared = entry("next", "2026-12-03T00:00:00Z").also { it["history_cleared_at"] = "2026-12-03T00:00:00.000000Z" }
        assertNull(Merge.mergeVaults(vault(LinkedHashMap(newest)), vault(LinkedHashMap(newest)), vault(cleared)).accounts.single()["history"])
    }

    // ================================================================== S6: the recovery copy
    private fun Phone.serverRecovery(copy: String, sig: String? = null) {
        world.accounts.getValue(account.username)["recovery"] = copy
        world.accounts.getValue(account.username).apply { if (sig == null) remove("recovery_sig") else put("recovery_sig", sig) }
        sync()
    }

    private fun Phone.opens(words: String) = runCatching { store.recoverHere(account.username, words) }.isSuccess

    @Test fun theSignedTextIsThePcs() {
        assertEquals("[\"SecretSpace4 recovery copy\",\"M\\u00e1ria\"," +
            "\"5ffce0ed705d81cfd59d0d78fda2b8416304587777857029227e2532ec0cefe0\"]", String(ac.recoveryMessage("Mária", "abc+/=")))
        assertEquals("4144a69146db5dc9ef37b654fe023ee7", ac.vaultKeyId("ab".repeat(16), ByteArray(32) { it.toByte() }))
    }

    @Test fun aServerCannotTakeTheRecoveryPhraseAway() {
        val alice = phone(World(), "alice")
        val own = alice.account.sealedFiles().getValue("recovery")
        // no recovery copy at all, or one signed by somebody else: ignored
        alice.serverRecovery("junk")
        alice.serverRecovery(ac.sealRecovery(ac.newRecoveryPhrase(), "alice", ac.newKeyset()), "AAAA")
        assertEquals(own, alice.account.sealedFiles()["recovery"])
        // a well-formed one without a signature may be a new phrase from an older app, or junk: both are kept
        val words = ac.newRecoveryPhrase()
        alice.serverRecovery(ac.sealRecovery(words, "alice", alice.account.keyset))
        assertTrue(alice.opens(words))
        assertTrue(alice.opens(alice.phrase), "the copy from before is still tried")
        alice.serverRecovery(ac.sealRecovery(ac.newRecoveryPhrase(), "alice", ac.newKeyset()))
        assertTrue(alice.opens(alice.phrase))
        assertTrue(Recovery.openWithPhrase(alice.store, "alice", alice.phrase).local)
    }

    @Test fun aSignedCopyReplacesTheOldPhrase() {
        val alice = phone(World(), "alice")
        val before = alice.account.sealedFiles().getValue("recovery")
        val words = ac.newRecoveryPhrase()
        val copy = ac.sealRecovery(words, "alice", alice.account.keyset)
        alice.serverRecovery(copy, ac.signRecovery(alice.account.keyset, "alice", copy))
        assertTrue(alice.opens(words))
        assertFalse(alice.opens(alice.phrase), "the old phrase opens nothing any more")
        // and the server cannot bring the old one back
        alice.serverRecovery(before)
        assertFalse(alice.opens(alice.phrase))
        assertTrue(alice.opens(words))
        assertTrue(alice.account.sealedFiles().getValue("recovery_sig").isNotEmpty())
    }

    // ================================================================== S7: replies
    /** Answers every connection with ``head`` and then ``body`` written by [write]; says what was asked. */
    private class Raw(private val write: (java.io.OutputStream) -> Unit) : AutoCloseable {
        private val socket = ServerSocket(0)
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        val url = "http://127.0.0.1:${socket.localPort}"
        init {
            thread(isDaemon = true) {
                while (true) {
                    val c = try { socket.accept() } catch (e: Exception) { return@thread }
                    thread(isDaemon = true) { try {
                        c.use {
                            val reader = it.getInputStream().bufferedReader()
                            asked += generateSequence { reader.readLine()?.takeIf { l -> l.isNotEmpty() } }.joinToString("\n")
                            write(it.getOutputStream())
                            it.getOutputStream().flush()
                        }
                    } catch (e: Exception) { /* the app hung up */ } }
                }
            }
        }
        override fun close() = socket.close()
    }

    @Test fun aRedirectIsNotFollowed() {
        Raw { it.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}".toByteArray()) }.use { other ->
            for (status in listOf(301, 302, 307, 308)) Raw {
                it.write("HTTP/1.1 $status Moved\r\nLocation: ${other.url}/v2/me\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray())
            }.use { server ->
                val e = assertFailsWith<SyncError> { AccountServer(server.url).also { it.token = "secret" }.me() }
                assertEquals(AccountServer.REDIRECTED, e.message)
            }
            assertEquals(emptyList(), other.asked.toList(), "the login went nowhere else")
        }
    }

    @Test fun anEndlessReplyIsNotReadToItsEnd() {
        var sent = 0L
        for (status in listOf("200 OK", "500 Oops")) Raw { out ->
            out.write("HTTP/1.1 $status\r\nConnection: close\r\n\r\n".toByteArray())
            val part = ByteArray(1 shl 20) { ' '.code.toByte() }
            repeat(200) { out.write(part); sent += part.size }
        }.use { server ->
            sent = 0
            val e = assertFailsWith<SyncError> { AccountServer(server.url).me() }
            assertContains(e.message!!, "far larger than it can be")
            assertTrue(sent < 40L shl 20, "stopped after $sent bytes")
        }
        assertEquals(AccountServer.MAX_VAULT_REPLY, AccountServer.replyLimit("GET", "/v2/vaults/${"a".repeat(32)}"))
        assertEquals(AccountServer.MAX_REPLY, AccountServer.replyLimit("GET", "/v2/vaults/${"a".repeat(32)}/members"))
        assertTrue(AccountServer.MAX_VAULT_REPLY > 8 * 1024 * 1024 / 3 * 4, "a vault of the server's own limit still fits")
    }
}
