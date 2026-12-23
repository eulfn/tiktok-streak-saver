package com.fen.loid

import java.util.Calendar
import java.util.TimeZone

/** Timing rules, free of Android classes so they can be tested directly. */
object Schedule {
    const val HOUR = 3_600_000L
    const val MAX_RETRIES_PER_DAY = 3

    fun next(now: Long, lastRun: Long, intervalHours: Int, fixed: Boolean, hour: Int, minute: Int, zone: TimeZone = TimeZone.getDefault(), retryAt: Long = 0): Long {
        val soon = now + 60_000
        // A pending retry outlives a reboot. One far in the future means the clock was set back.
        if (retryAt > 0 && retryAt < now + 2 * HOUR) return maxOf(retryAt, soon)
        if (fixed) {
            val next = nextFixed(now, hour, minute, zone)
            return if (lastRun in 1..now && tooFar(now, lastRun, next, zone)) soon else next   // the phone was off at the set time
        }
        if (lastRun <= 0 || lastRun > now) return now + intervalHours * HOUR
        return maxOf(lastRun + intervalHours * HOUR, soon)
    }

    fun nextFixed(now: Long, hour: Int, minute: Int, zone: TimeZone): Long {
        val c = Calendar.getInstance(zone)
        c.timeInMillis = now
        c.set(Calendar.HOUR_OF_DAY, hour); c.set(Calendar.MINUTE, minute); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        if (c.timeInMillis <= now) c.add(Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    /**
     * Whether waiting for the next fixed time would leave out a day. TikTok counts calendar days, so one message on each is enough.
     * 4 h keeps the hourly retries from sending twice, and the extra hour is for a run that starts just before midnight.
     */
    private fun tooFar(now: Long, last: Long, nextFixed: Long, zone: TimeZone) = now - last >= 4 * HOUR && Dates.day(nextFixed + HOUR, zone) - Dates.day(last, zone) > 1

    /**
     * Counts days in a row on which everyone got their message. [count] and [day] are the last stored values; returns the new count.
     * A day that starts badly and is fixed by a retry counts as good.
     */
    fun cleanDays(count: Int, day: Int, today: Int, ok: Boolean) = when {
        !ok -> if (day == today) count - 1 else count
        day == today -> count
        day == today - 1 -> count + 1
        else -> 1
    }

    /** When the current cycle's first friend was messaged. Counting from the last run instead would let retries push everyone past 24 h. */
    fun cycleStart(lastRun: Long, lastSent: List<Long>, intervalHours: Int) =
        minOf(lastRun, lastSent.filter { it > lastRun - intervalHours * HOUR / 2 }.minOrNull() ?: lastRun)

    /**
     * Whether a friend still needs a message. Uses elapsed time, not the calendar date: with a 23 h cycle a run at
     * 00:20 is followed by one at 23:20 the same day, and skipping that one would leave a 46 h gap.
     */
    fun due(now: Long, lastSent: Long, intervalHours: Int, fixed: Boolean = false, hour: Int = 0, minute: Int = 0, zone: TimeZone = TimeZone.getDefault()) =
        lastSent <= 0 || lastSent > now || now - lastSent >= intervalHours * HOUR / 2 || fixed && tooFar(now, lastSent, nextFixed(now, hour, minute, zone), zone)
}
