package secretspace.core

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 6.0.1, rule number one: no edit is ever lost. A sync talks to the real
 * server (tools/lab_server.py) and the user saves something meanwhile: before
 * EACH of the sync's requests in turn. It is there afterwards, in memory and
 * on disk, together with what the sync brought, and the next sync sends it.
 */
class NoLostEditTest {
    /**
     * ``edit(n)`` before the n-th request of a sync, for every n until the sync
     * has no n-th request (or ``most``). ``prepare`` gives each of those syncs work to do.
     */
    private fun beforeEveryRequest(p: Lab.Phone, prepare: (Int) -> Unit, edit: (Int) -> Unit,
                                   most: Int = Int.MAX_VALUE, check: (Int, String) -> Unit): Int {
        var n = 0
        while (true) {
            if (n == most) return n
            prepare(n)
            var at = ""
            Lab.sync(p.open, Lab.Watched { i, call -> if (i == n) { at = call; Lab.elsewhere { edit(n) } } })
            if (at.isEmpty()) return n
            check(n, "saved before request $n, $at")
            n++
        }
    }

    @Test fun anEntryAddedAtAnyMomentOfASyncIsKept() {
        val p = Lab.phone("add")
        val n = beforeEveryRequest(p, {
            Lab.pc("make_vault", "who" to p.who, "name" to "PC $it", "site" to "From PC $it", "password" to "x")
            Lab.pc("add", "who" to p.who, "name" to "Personal", "site" to "Pulled $it", "password" to "x")
            p.open.add(p.personal, "Pushed $it", "me", "x")
        }, { p.open.add(p.personal, "Meanwhile $it", "me", "x") }, most = 12) { i, at ->       // each vault adds a request
            val wanted = listOf("Pushed $i", "Pulled $i", "Meanwhile $i")
            assertEquals(wanted, wanted.filter { it in p.sites() }, "in memory, $at")
            assertEquals(wanted, wanted.filter { it in p.sites(from = p.again()) }, "on disk, $at")
        }
        assertTrue(n >= 8, "the sync was not busy enough for this test: $n requests")
        Lab.sync(p.open)
        for (i in 0 until n) assertEquals(1, Lab.onPc(p.who, "Personal", "Meanwhile $i").size, "Meanwhile $i on the PC")
    }

    @Test fun aChangedPasswordAtAnyMomentOfASyncIsKept() {
        val p = Lab.phone("edit")
        val id = p.open.add(p.personal, "Bank", "me", "start")["id"] as String
        val n = beforeEveryRequest(p, {
            Lab.pc("add", "who" to p.who, "name" to "Personal", "site" to "Pulled $it", "password" to "x")
        }, { p.open.edit(p.personal, id, mapOf("password" to "new $it")) }) { i, at ->
            for ((where, open) in listOf("in memory" to p.open, "on disk" to p.again())) {
                assertEquals("new $i", open.find(p.personal, id)!!["password"], "$where, $at")
                assertContains(p.sites(from = open), "Pulled $i", "$where, $at")
            }
        }
        Lab.sync(p.open)
        assertEquals("new ${n - 1}", Lab.onPc(p.who, "Personal", "Bank").single()["password"])
    }

    /** The vault gets a new key in this sync (somebody was removed on a PC): its file is written anew. */
    @Test fun anEditIsKeptWhileTheVaultGetsItsNewKey() {
        val p = Lab.phone("key")
        val team = p.open.createVault("Team")
        p.open.add(team, "Router", "me", "x")
        Lab.sync(p.open)
        Lab.pc("sync", "who" to p.who)
        val n = beforeEveryRequest(p, { Lab.pc("change_key", "who" to p.who, "name" to "Team") },
            { p.open.add(team, "Meanwhile $it", "me", "x") }) { i, at ->
            assertContains(p.sites(team), "Meanwhile $i", "in memory, $at")
            assertContains(p.sites(team, p.again()), "Meanwhile $i", "on disk, $at")
        }
        Lab.sync(p.open)
        for (i in 0 until n) assertEquals(1, Lab.onPc(p.who, "Team", "Meanwhile $i").size, "Meanwhile $i on the PC")
    }

    @Test fun aVaultMadeOrRenamedAtAnyMomentOfASyncIsKept() {
        val p = Lab.phone("name")
        val team = p.open.createVault("Team")
        Lab.sync(p.open)
        val n = beforeEveryRequest(p, { p.open.renameVault(team, "Before $it") }, edit = {
            p.open.renameVault(team, "Name $it")
            p.open.createVault("Made $it")
        }, most = 14) { i, at ->                        // each vault made adds a request to every sync after it
            for ((where, open) in listOf("in memory" to p.open, "on disk" to p.again())) {
                val names = open.vaults().map { it.name }
                assertContains(names, "Name $i", "$where, $at")
                assertContains(names, "Made $i", "$where, $at")
            }
        }
        Lab.sync(p.open)
        val there = Py.asObj(Lab.pc("sync", "who" to p.who)["vaults"])!!.keys
        assertEquals((0 until n).map { "Made $it" }.toSet() + "Personal" + "Name ${n - 1}", there)
    }

    /** Conflicts take the user a while: what is saved until they answered is not undone by the answer. */
    @Test fun anEditSavedWhileTheQuestionIsUpIsKept() {
        val p = Lab.phone("ask")
        val id = p.open.add(p.personal, "Bank", "me", "start")["id"] as String
        Lab.sync(p.open)
        Lab.pcChanges(p.who, "Bank", "from the PC")
        p.open.edit(p.personal, id, mapOf("password" to "from the phone"))
        var asked = 0
        p.open.sync { _, result ->
            if (asked++ == 0) Lab.elsewhere { p.open.add(p.personal, "Meanwhile", "me", "x") }
            result.conflicts.associate { it.id to Merge.KEEP_LOCAL }
        }
        for (open in listOf(p.open, p.again())) {
            assertContains(p.sites(from = open), "Meanwhile")
            assertEquals("from the phone", open.find(p.personal, id)!!["password"])
        }
        Lab.sync(p.open)
        assertEquals("from the phone", Lab.onPc(p.who, "Personal", "Bank").single()["password"])
    }
}
