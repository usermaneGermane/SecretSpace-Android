package secretspace.core

import secretspace.core.AutoSync.Ended
import secretspace.core.AutoSync.Note
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Sync after every change": when it syncs, when it does not, and what it says. */
class AutoSyncTest {
    private val five = 5 * 60_000L

    @Test fun oneSecondAfterTheLastChange() {
        val a = AutoSync()
        assertNull(a.dueIn(0))
        a.changed(100)
        assertEquals(1_000, a.dueIn(100))
        a.changed(900)                                  // a second change starts the wait again
        assertEquals(800, a.dueIn(1_100))
        assertEquals(0, a.dueIn(5_000))
        a.started()
        assertNull(a.dueIn(5_000))
        assertNull(a.ended(5_100, Ended.DONE, left = false))
        assertNull(a.dueIn(9_000_000))
        assertNull(a.note)
    }

    @Test fun aChangeDuringASyncStartsOneMore() {
        val a = AutoSync()
        a.changed(0)
        a.started()
        a.changed(1_500)
        a.changed(1_800)
        assertNull(a.ended(2_000, Ended.DONE, left = true))
        assertEquals(800, a.dueIn(2_000))
        assertNull(a.note, "it is on its way")
        a.started()
        a.ended(3_500, Ended.DONE, left = false)
        assertNull(a.dueIn(3_500), "one more, not two")
    }

    @Test fun aServerThatIsAwayIsTriedEveryFiveMinutesWithoutAWord() {
        val a = AutoSync()
        a.changed(0)
        var now = 1_000L
        repeat(4) {
            a.started()
            assertNull(a.ended(now, Ended.UNREACHABLE, left = true, message = "away"))
            assertEquals(Note.WILL_TRY_AGAIN, a.note)
            assertEquals(five, a.dueIn(now))
            now += five
        }
        a.changed(now - 1_000)                          // a change does not wait for the five minutes
        assertEquals(0, a.dueIn(now))
        a.started()
        a.ended(now, Ended.UNREACHABLE, left = false)
        assertNull(a.dueIn(now), "nothing unsynced: nothing to try for")
        assertNull(a.note)
    }

    @Test fun anyOtherErrorIsSaidOnceAndWaits() {
        val a = AutoSync()
        a.changed(0)
        a.started()
        assertEquals("full", a.ended(10, Ended.ERROR, left = true, message = "full"))
        assertNull(a.dueIn(10), "no loop")
        assertEquals(Note.WAITING, a.note)
        a.changed(20)
        assertEquals(1_000, a.dueIn(20))
        a.started()
        assertNull(a.ended(30, Ended.ERROR, left = true, message = "full"), "said already")
        a.changed(40)
        a.started()
        assertEquals("other", a.ended(50, Ended.ERROR, left = true, message = "other"))
        a.changed(60)
        a.started()
        a.ended(70, Ended.DONE, left = false)
        a.changed(80)
        a.started()
        assertEquals("other", a.ended(90, Ended.ERROR, left = true, message = "other"), "it worked in between")
    }

    @Test fun aRefusedLoginIsNotTriedAgainUntilThePress() {
        val a = AutoSync()
        a.changed(0)
        a.started()
        assertEquals("no", a.ended(10, Ended.REFUSED, left = true, message = "no"))
        a.changed(20)
        a.leftOver(30)
        assertNull(a.dueIn(9_000_000))
        assertEquals(Note.WAITING, a.note)
        for (how in listOf(Ended.UNREACHABLE, Ended.ERROR, Ended.REFUSED)) {     // a press that did not get past the login
            a.started()
            a.ended(35, how, left = true, pressed = true)
            a.changed(36)
            assertNull(a.dueIn(9_000_000), "$how")
            assertEquals(Note.WAITING, a.note)
        }
        a.started()
        assertNull(a.ended(40, Ended.DONE, left = false, pressed = true))
        a.changed(50)
        assertEquals(1_000, a.dueIn(50))
    }

    @Test fun aPressTakesOverWhatWasWaiting() {
        val a = AutoSync()
        a.changed(0)
        a.started()
        assertTrue(a.running)
        assertNull(a.ended(500, Ended.ERROR, left = true, message = "x", pressed = true), "the app says that itself")
        assertFalse(a.running)
        assertNull(a.dueIn(500))
    }

    @Test fun whatIsLeftFromBeforeGoesAtOnce() {
        val a = AutoSync()
        a.leftOver(700)
        assertEquals(0, a.dueIn(700))
        a.stop()
        assertNull(a.dueIn(700))
    }
}
