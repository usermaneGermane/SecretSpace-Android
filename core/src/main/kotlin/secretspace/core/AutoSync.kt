package secretspace.core

/**
 * "Sync after every change" (6.0.1): when the app syncs by itself, and what it
 * says about it. Only the deciding is here; the app looks at [dueIn], runs the
 * sync and reports back. Every time is milliseconds of a clock that only goes
 * forward. Used from one thread.
 *
 * It never loops: after a sync, whatever it ended in, the next one needs a new
 * change, a press of Sync or an unlock. The one exception is a server that did
 * not answer, which is tried again every five minutes while something is
 * unsynced. After a refused login nothing starts by itself until the next
 * unlock (a new [AutoSync]) or a pressed Sync that gets past the login: never
 * one failed login per change, which would run into the server's limit.
 */
class AutoSync(private val wait: Long = 1_000, private val again: Long = 5 * 60_000) {
    enum class Ended {
        DONE, UNREACHABLE, REFUSED, ERROR;

        companion object {
            /** What a sync that threw ``e`` ended in. */
            fun by(e: Throwable): Ended = when (e) {
                is ServerUnreachable -> UNREACHABLE
                is LoginFailed, is LoginForgotten, is TooManyLogins -> REFUSED
                else -> ERROR
            }
        }
    }

    /** The line where "Synced 07:31" stands, or null for that one. */
    enum class Note(val text: String) {
        WILL_TRY_AGAIN("Not synced yet, will try again"),
        WAITING("Not synced yet"),
    }

    private var due: Long? = null
    private var refused = false
    private var changedMeanwhile: Long? = null
    private var said: String? = null
    var running = false
        private set
    var note: Note? = null
        private set

    /** The user saved something that can go to the server by itself. */
    fun changed(now: Long) {
        if (running) changedMeanwhile = now
        else if (!refused) due = now + wait
    }

    /** Something is unsynced from before this unlock. */
    fun leftOver(now: Long) {
        if (!running && !refused) due = now
    }

    /** Milliseconds until a sync is due (0: now), or null. */
    fun dueIn(now: Long): Long? = if (running) null else due?.let { maxOf(0, it - now) }

    /** A sync starts, this one's or one the user pressed for: it takes along all there is. */
    fun started() {
        running = true
        due = null
        changedMeanwhile = null
    }

    /**
     * It ended. ``left``: something is still unsynced. Returns ``message`` when
     * it is to be said now: an error of an automatic sync is said once, not at
     * each following change (``pressed``: the app says it itself, every time).
     */
    fun ended(now: Long, how: Ended, left: Boolean, message: String? = null, pressed: Boolean = false): String? {
        running = false
        if (pressed) said = null
        // Only a sync that went through shows that the login is taken again.
        refused = how == Ended.REFUSED || refused && how != Ended.DONE
        due = when {
            refused -> null
            how == Ended.UNREACHABLE -> if (left) now + again else null
            else -> changedMeanwhile?.let { maxOf(now, it + wait) }
        }
        changedMeanwhile = null
        note = when {
            !left -> null
            how == Ended.UNREACHABLE && !refused -> Note.WILL_TRY_AGAIN
            due != null -> null                         // on its way
            else -> Note.WAITING
        }
        if (how == Ended.DONE && message == null) said = null
        if (pressed || how == Ended.UNREACHABLE || message == null || message == said) return null
        said = message
        return message
    }

    /** Turned off in Settings, or nothing is unsynced any more. */
    fun stop() {
        due = null
        note = null
        changedMeanwhile = null
    }
}
