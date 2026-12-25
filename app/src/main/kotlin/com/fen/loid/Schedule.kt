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
            return if (lastRun in 1..now && missed(now, lastRun, hour, minute, zone)) soon else nextFixed(now, hour, minute, zone)   // the phone was off at the set time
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

    private fun dayBefore(time: Long, zone: TimeZone) = Calendar.getInstance(zone).run { timeInMillis = time; add(Calendar.DAY_OF_MONTH, -1); timeInMillis }

    /**
     * When to look in the evening. [checked]: when that was last done. A look that is late is made up for, but only on its own day.
     * [tried]: when the last one began. If it did not work, there is another one an hour later.
     */
    fun nextCheck(now: Long, checked: Long, tried: Long, hour: Int, minute: Int, zone: TimeZone = TimeZone.getDefault()): Long {
        val next = nextFixed(now, hour, minute, zone); val latest = dayBefore(next, zone)
        val soon = maxOf(now + 60_000, if (tried in latest..now) tried + HOUR else 0)
        return if (checked < latest && Dates.day(soon, zone) == Dates.day(latest, zone)) soon else next
    }

    /** Whether an evening check that begins [now] is the second try: the first one began after the set time as well and never got done. */
    fun isSecondTry(now: Long, checked: Long, tried: Long, hour: Int, minute: Int, zone: TimeZone = TimeZone.getDefault()) =
        tried > checked && tried in dayBefore(nextFixed(now, hour, minute, zone), zone)..now

    /**
     * Whether nothing was sent since the latest fixed time, and waiting for the next one would leave out a day. TikTok counts calendar
     * days, so one message on each is enough. Its days may start up to an hour before or after the phone's, so all three must be fine.
     */
    private fun missed(now: Long, last: Long, hour: Int, minute: Int, zone: TimeZone): Boolean {
        val next = nextFixed(now, hour, minute, zone)
        return last < dayBefore(next, zone) && (-1..1).any { Dates.day(next + it * HOUR, zone) - Dates.day(last + it * HOUR, zone) > 1 }
    }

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
     * Whether a friend still needs a message. A cycle uses elapsed time, not the calendar date: with 23 h a run at
     * 00:20 is followed by one at 23:20 the same day, and skipping that one would leave a 46 h gap.
     * [early] is for sending ahead of time: everyone without a message today. Not for retries, which may run past midnight.
     */
    fun due(now: Long, lastSent: Long, intervalHours: Int, fixed: Boolean = false, hour: Int = 0, minute: Int = 0, zone: TimeZone = TimeZone.getDefault(), early: Boolean = false) =
        lastSent <= 0 || lastSent > now || early && now - lastSent >= 4 * HOUR && Dates.day(now, zone) > Dates.day(lastSent, zone) ||
            if (fixed) missed(now, lastSent, hour, minute, zone) else now - lastSent >= intervalHours * HOUR / 2
}
