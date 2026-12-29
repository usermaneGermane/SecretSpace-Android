package io.github.usermanegermane.secretspace

/**
 * When the app locks after it left the screen. The times are the phone's
 * running time (SystemClock.elapsedRealtime, which counts sleep too), not the
 * date: setting the clock back does not keep the app open (5.4.0). A time that
 * cannot be right counts as long ago.
 */
object AwayRules {
    /**
     * A file picker, the camera's permission question or the fingerprint
     * prompt in front does not lock the app at once, but holds it off for this long at most.
     */
    const val PICKER_MS = 3 * 60_000L

    /** How long the app was away; 0 if it was not. */
    fun gone(leftAt: Long?, now: Long): Long = when {
        leftAt == null -> 0L
        now < leftAt -> Long.MAX_VALUE
        else -> now - leftAt
    }

    /** ``picker``: it was left for something the app itself opened. */
    fun locks(leftAt: Long?, now: Long, lockMinutes: Int, picker: Boolean): Boolean {
        val after = lockMinutes * 60_000L
        return leftAt != null && gone(leftAt, now) >= if (picker) maxOf(after, PICKER_MS) else after
    }
}
