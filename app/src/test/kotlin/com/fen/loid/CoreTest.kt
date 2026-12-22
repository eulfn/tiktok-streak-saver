package com.fen.loid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class CoreTest {
    private val hour = Schedule.HOUR
    private fun at(s: String) = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).parse(s)!!.time

    @Before fun zone() = TimeZone.setDefault(TimeZone.getTimeZone("Asia/Jakarta"))

    @Test fun `a run after midnight does not skip the one late the same day`() {
        val sent = at("2026-05-15 00:20")
        val next = Schedule.next(sent + 60_000, sent, 23, false, 0, 0)
        assertEquals(at("2026-05-15 23:20"), next)
        assertTrue(Schedule.due(next, sent, 23))
    }

    @Test fun `friends stay under 24 hours apart for two months`() {
        var sent = at("2026-01-01 09:00")
        repeat(60) {
            val next = Schedule.next(sent, sent, 23, false, 0, 0)
            assertTrue(Schedule.due(next, sent, 23)); assertTrue(next - sent < 24 * hour)
            sent = next + 3 * 60_000
        }
    }

    @Test fun `hourly retries do not message the same friend twice`() {
        val sent = at("2026-05-15 09:00")
        for (h in 1..3) assertFalse(Schedule.due(sent + h * hour, sent, 23))
    }

    @Test fun `overdue and never-run schedules`() {
        val now = at("2026-05-15 09:00")
        assertEquals(now + 60_000, Schedule.next(now, now - 90 * hour, 23, false, 0, 0))
        assertEquals(now + 23 * hour, Schedule.next(now, 0, 23, false, 0, 0))
        assertEquals(now + 23 * hour, Schedule.next(now, now + 500 * hour, 23, false, 0, 0)) // clock was set back
        assertTrue(Schedule.due(now, now + 500 * hour, 23))
    }

    @Test fun `fixed time is today or tomorrow`() {
        assertEquals(at("2026-05-15 21:30"), Schedule.next(at("2026-05-15 09:00"), 0, 23, true, 21, 30))
        assertEquals(at("2026-05-16 21:30"), Schedule.next(at("2026-05-15 21:30"), 0, 23, true, 21, 30))
    }

    @Test fun `fixed time across daylight saving`() {
        val berlin = TimeZone.getTimeZone("Europe/Berlin")
        TimeZone.setDefault(berlin)
        assertEquals(23 * hour, Schedule.next(at("2026-03-28 08:00"), 0, 23, true, 8, 0, berlin) - at("2026-03-28 08:00"))
    }

    @Test fun `a pending retry survives a reboot`() {
        val failed = at("2026-05-15 09:00")
        assertEquals(failed + hour, Schedule.next(failed + 60_000, failed, 23, false, 0, 0, retryAt = failed + hour))
        assertEquals(failed + 5 * hour + 60_000, Schedule.next(failed + 5 * hour, failed, 23, false, 0, 0, retryAt = failed + hour)) // off when it was due
        assertEquals(failed + 23 * hour, Schedule.next(failed, failed, 23, false, 0, 0, retryAt = failed + 500 * hour)) // clock set back
    }

    @Test fun `retries for one friend do not push the others past 24 hours`() {
        val first = at("2026-05-15 09:00")
        val start = Schedule.cycleStart(first + 3 * hour, listOf(first, first + 60_000, first + 3 * hour, first - 90 * hour, 0), 23)
        assertEquals(first + 23 * hour, Schedule.next(first + 3 * hour, start, 23, false, 0, 0))
        assertEquals(first, Schedule.cycleStart(first, listOf(first - 90 * hour), 23)) // a friend who is never found must not cause a loop
    }

    @Test fun `a fixed time missed while the phone was off is caught up`() {
        val sent = at("2026-05-14 21:33")
        val boot = at("2026-05-15 21:40")
        assertEquals(boot + 60_000, Schedule.next(boot, sent, 23, true, 21, 30))
        assertEquals(at("2026-05-15 21:30"), Schedule.next(at("2026-05-15 10:00"), sent, 23, true, 21, 30)) // not missed yet
    }

    @Test fun `an evening manual run does not cancel the next morning's fixed run`() {
        val sent = at("2026-05-14 21:00")
        assertTrue(Schedule.due(at("2026-05-15 08:00"), sent, 23, true, 8, 0))
        for (h in 1..3) assertFalse(Schedule.due(at("2026-05-15 08:00") + h * hour, at("2026-05-15 08:01"), 23, true, 8, 0))
    }

    @Test fun `reads friends saved by 4x`() {
        val f = Friend.listFrom("""[ { "Id": "a1", "Username": "some.one", "DisplayName": "Some One", "IsEnabled": true, "LastMessageSent": "2026-05-15T04:01:22.1234567+07:00",
            "SuccessCount": 12, "FailureCount": 1, "ConsecutiveFailures": 0, "IsGroup": false }, { "Id": "g", "Username": "", "DisplayName": "Fam", "IsEnabled": false, "LastMessageSent": null, "IsGroup": true } ]""")
        assertEquals("some.one", f[0].target); assertEquals(at("2026-05-15 04:01") + 22_000, f[0].lastSent); assertEquals(12, f[0].successes)
        assertEquals("Fam", f[1].target); assertEquals(0, f[1].lastSent); assertFalse(f[1].enabled)
        val again = Friend.listFrom(Friend.listToJson(f))
        assertEquals(f[0].lastSent, again[0].lastSent); assertEquals(f[1].id, again[1].id)
    }

    @Test fun `imports friends with other casing and an at sign`() =
        assertEquals("bob", Friend.listFrom("""[{"username":" @bob ","displayName":"B"}]""")[0].username)

    @Test fun `converts old history and drops burst runs`() {
        val runs = Run.listFromLegacy("""[ {"RunTime":"2026-05-15T04:01:22+07:00","Duration":"00:05:12.5","Success":false,"IsBurstMode":false,"ErrorMessage":"1 of 2 sent",
            "FriendResults":[{"Username":"a","Success":true},{"Username":"b","Success":false,"ErrorMessage":"x"}]}, {"RunTime":"2026-05-15T04:01:22+07:00","IsBurstMode":true,"FriendResults":[]} ]""")
        assertEquals(1, runs.size)
        assertEquals(1, runs[0].sent); assertEquals(2, runs[0].total); assertEquals(listOf("b"), runs[0].failed); assertEquals(312_000, runs[0].durationMs)
    }

    @Test fun `fifty runs stay small`() {
        val runs = List(80) { Run(at("2026-05-15 09:00"), 60_000, 19, 20, "", listOf("friend_user_001")) }
        val json = Run.listToJson(runs)
        assertEquals(50, Run.listFrom(json).size); assertTrue("${json.length} bytes", json.length < 5_000)
    }

    @Test fun `dotnet ticks round trip`() {
        assertEquals(at("2026-05-15 04:01"), Dates.fromTicks(Dates.toTicks(at("2026-05-15 04:01"))))
        assertEquals(at("1970-01-02 00:00"), Dates.fromTicks(621355968000000000L + 864000000000L))
        assertEquals(0, Dates.fromTicks(0))
    }

    @Test fun `version comparison`() {
        assertTrue(Updater.newer("5.0.0", "4.1.0")); assertTrue(Updater.newer("4.10.0", "4.9.9"))
        assertFalse(Updater.newer("4.1.0", "4.1.0")); assertFalse(Updater.newer("4.0.9", "4.1.0")); assertFalse(Updater.newer("", "4.1.0"))
    }
}
