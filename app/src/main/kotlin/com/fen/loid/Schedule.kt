package com.fen.loid

import java.util.Calendar
import java.util.TimeZone

/** Timing rules, free of Android classes so they can be tested directly. */
object Schedule {
    const val HOUR = 3_600_000L
    const val MAX_RETRIES_PER_DAY = 3

    fun next(now: Long, lastRun: Long, intervalHours: Int, fixed: Boolean, hour: Int, minute: Int, zone: TimeZone = TimeZone.getDefault()): Long {
        if (fixed) {
            val c = Calendar.getInstance(zone)
            c.timeInMillis = now
            c.set(Calendar.HOUR_OF_DAY, hour); c.set(Calendar.MINUTE, minute); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
            if (c.timeInMillis <= now) c.add(Calendar.DAY_OF_MONTH, 1)
            return c.timeInMillis
        }
        if (lastRun <= 0 || lastRun > now) return now + intervalHours * HOUR
        return maxOf(lastRun + intervalHours * HOUR, now + 60_000)
    }

    /**
     * Whether a friend still needs a message. Uses elapsed time, not the calendar date: with a 23 h cycle a run at
     * 00:20 is followed by one at 23:20 the same day, and skipping that one would leave a 46 h gap.
     */
    fun due(now: Long, lastSent: Long, intervalHours: Int) = lastSent <= 0 || lastSent > now || now - lastSent >= intervalHours * HOUR / 2
}
