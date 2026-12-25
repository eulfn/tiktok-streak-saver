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
        assertFalse(Schedule.due(sent + 11 * hour, sent, 23)); assertTrue(Schedule.due(sent + 12 * hour, sent, 23))   // due again after half a cycle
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
        assertEquals(failed + 23 * hour, Schedule.next(failed, failed, 23, false, 0, 0, retryAt = failed + 3 * hour)) // set back by only a few hours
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

    @Test fun `sending by hand at noon does not send again in the evening`() {
        val noon = at("2026-05-15 12:00")
        assertFalse(Schedule.due(at("2026-05-15 19:00"), noon, 23, true, 19, 0))
        assertTrue(Schedule.due(at("2026-05-16 19:00"), noon, 23, true, 19, 0))
        assertTrue(Schedule.due(at("2026-05-15 23:50"), noon + hour, 23, true, 23, 50))   // tomorrow's run may reach this friend only after midnight
    }

    @Test fun `today's message can be sent from the morning on`() {
        val sent = at("2026-05-14 19:01"); val morning = at("2026-05-15 06:20")
        assertTrue(Schedule.due(morning, sent, 23, true, 19, 0, early = true)); assertFalse(Schedule.due(morning, sent, 23, true, 19, 0))
        assertFalse(Schedule.due(at("2026-05-15 19:00"), at("2026-05-15 07:00"), 23, true, 19, 0))   // and then the evening is done
        assertFalse(Schedule.due(at("2026-05-15 00:10"), at("2026-05-14 23:01"), 23, true, 23, 0, early = true))   // just sent
    }

    @Test fun `no day is left out, whatever is sent by hand`() {
        val random = java.util.Random(7); val start = at("2026-05-14 00:00"); val minute = 60_000L; val full = 24 * 60
        for (t in 0 until full step 25) {
            val normal = t in 60 until full - 60
            val sends = mutableListOf(start + t * minute)
            for (d in 1..60) {
                val hand = if (normal && t % 2 == 0) 60 + random.nextInt(full - 120) else random.nextInt(full)
                for ((m, early) in listOf(hand to true, t to false).sortedBy { it.first }) {
                    val now = start + d * 24 * hour + m * minute
                    if (Schedule.due(now, sends.last(), 23, true, t / 60, t % 60, early = early)) sends += now
                }
            }
            for (edge in -1..1) { val days = sends.map { Dates.day(it + edge * 59 * minute) }.distinct(); assertEquals("daily at minute $t", days.last() - days.first() + 1, days.size) }
            if (normal && t % 2 == 0) assertEquals("daily at minute $t", 61, sends.size)   // away from midnight never two on one day
        }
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

    @Test fun `the history stays small`() {
        val runs = List(100) { Run(at("2026-05-15 09:00"), 60_000, 19, 20, "", listOf("friend_user_001"), listOf("Not found in your chats")) }
        val json = Run.listToJson(runs)
        assertEquals(80, Run.listFrom(json).size); assertTrue("${json.length} bytes", json.length < 10_000)
        assertEquals("Not found in your chats", Run.listFrom(json)[0].why.single())
    }

    @Test fun `days without a miss`() {
        fun play(vararg runs: Pair<Int, Boolean>): Int { var n = 0; var last = 0; for ((day, ok) in runs) { n = Schedule.cleanDays(n, last, day, ok); last = if (ok) day else if (last == day) day - 1 else last }; return n }
        assertEquals(3, play(10 to true, 11 to true, 12 to true))
        assertEquals(3, play(10 to true, 11 to true, 11 to true, 12 to true))                 // two runs in one day
        assertEquals(3, play(10 to true, 11 to true, 12 to false, 12 to false, 12 to true))   // a retry saved the day
        assertEquals(3, play(10 to true, 11 to true, 12 to true, 12 to false, 12 to true))    // good, bad, good again
        assertEquals(1, play(10 to true, 11 to false, 12 to true))
        assertEquals(1, play(10 to true, 12 to true))                                         // the phone was off for a day
    }

    @Test fun `the calendar shows how each day ended`() {
        fun run(s: String, sent: Int, total: Int, vararg failed: String) = Run(at(s), 1, sent, total, "", failed.toList())
        val runs = listOf(run("2026-05-15 10:00", 1, 1), run("2026-05-15 09:00", 13, 14, "a"), run("2026-05-14 09:00", 14, 14), run("2026-05-13 09:00", 10, 14, "a", "b", "c", "d"))
        val today = Dates.day(at("2026-05-15 12:00"))
        assertTrue(Run.byDay(runs)[today]!!.first.ok); assertEquals(14, Run.byDay(runs)[today]!!.second)   // the retry was about one friend, the day about 14
        assertEquals(2, Run.cleanDays(runs, today)); assertEquals(2, Run.cleanDays(runs, today + 1)); assertEquals(0, Run.cleanDays(runs, today + 2))
    }

    @Test fun `somebody who got it after all no longer counts as missing`() {
        val run = Run(at("2026-05-15 09:00"), 1, 12, 14, "Stopped by user", listOf("a", "b"), listOf("Maybe sent, please check", "The chat did not open"))
        val one = run.settle(over = false) { it == "b" }
        assertEquals(listOf("b"), one.failed); assertEquals(listOf("The chat did not open"), one.why); assertEquals(13, one.sent); assertFalse(one.ok)
        assertFalse(run.settle(over = false) { false }.ok)   // it was stopped, so others are still waiting
        assertFalse(run.settle(over = true) { it == "a" }.ok)
        assertTrue(run.settle(over = true) { false }.ok)
    }

    private fun streak(n: Int?, me: Boolean, them: Boolean, day: Int = -1, idle: Int = 1, ended: Boolean = false, till: Long = 0, group: Boolean = false, seen: String = "2026-05-15 20:00") =
        Streak("c", group, "Nick", "user", n, Dates.day(at(seen)) + day, false, ended, till, me, them, idle, mapOf(Dates.day(at(seen)) to (if (me) 1 else 0) + (if (them) 2 else 0)), at(seen))

    @Test fun `a streak goes up once both have written today`() {
        assertEquals(204, streak(204, me = true, them = false).count); assertEquals(205, streak(204, me = true, them = true).count)
        assertEquals(204, streak(204, me = true, them = true, day = 0).count)        // the note is from today, so today is already in it
        assertEquals(12, streak(11, me = false, them = true, group = true).count)    // in a group anyone will do
        assertEquals(null, streak(null, me = true, them = true).count)
    }

    @Test fun `who still has to write today`() {
        val evening = at("2026-05-15 20:05"); val nextDay = at("2026-05-16 08:00")
        assertTrue(streak(9, me = true, them = false).waitsForThem(evening)); assertFalse(streak(9, me = true, them = true).waitsForThem(evening))
        assertTrue(streak(9, me = false, them = true).waitsForMe(evening))
        assertTrue(streak(9, me = true, them = false).hasMine(evening)); assertFalse(streak(9, me = false, them = true).hasMine(evening))
        assertFalse(streak(9, me = true, them = false).hasMine(nextDay))     // yesterday's message says nothing about today's
        assertFalse(streak(9, me = false, them = false).waitsForThem(evening))   // they cannot answer what was never sent
        assertFalse(streak(9, me = true, them = false).waitsForThem(nextDay)); assertFalse(streak(9, me = false, them = false).waitsForMe(nextDay))   // yesterday's look says nothing about today
        assertFalse(streak(9, me = true, them = false, group = true).waitsForThem(evening))
    }

    @Test fun `who owes an answer stays marked until they write`() {
        val today = Dates.day(at("2026-05-15 09:00")); val evening = at("2026-05-15 20:05"); val nextDay = at("2026-05-16 08:00")
        /** Newest day first. 1: only I wrote, 2: only they, 3: both, 0: nobody. */
        fun week(vararg days: Int, group: Boolean = false, ended: Boolean = false) = Streak("c", group, "Nick", "user", 9, today - 1, false, ended, 0,
            days[0] and 1 != 0, days[0] and 2 != 0, 0, days.withIndex().associate { (ago, who) -> today - ago to who }, at("2026-05-15 20:00"))
        assertEquals(listOf(today, null, null, null), listOf(week(1, 3), week(3, 3), week(2, 3), week(0, 3)).map { it.owed })   // the last one got nothing to answer yet
        assertEquals(today - 2, week(0, 1, 1, 3).owed); assertEquals(today - 1, week(1, 1, 2).owed)   // since the first message without an answer
        assertEquals(null, week(3, 1, 1).owed); assertEquals(null, week(2, 1).owed)                  // answered in the end
        assertTrue(week(1, 3).waits(evening)); assertTrue(week(1, 3).waits(nextDay)); assertFalse(week(3, 1).waits(evening)); assertFalse(week(1, 3, ended = true).waits(evening))
        assertTrue(week(0, 3, group = true).waits(evening)); assertFalse(week(1, 3, group = true).waits(evening))   // in a group my own message is enough
        assertFalse(week(0, 3, group = true).waits(nextDay)); assertEquals(null, week(1, 3, group = true).owed)
    }

    @Test fun `an ended streak stays until it can no longer be restored`() {
        val till = at("2026-05-16 01:00")
        val s = streak(62, me = false, them = false, ended = true, till = till)
        assertTrue(s.canRestore(at("2026-05-15 23:00"))); assertTrue(s.alive(till - 1)); assertFalse(s.alive(till + 1)); assertFalse(s.canRestore(till + 1))
    }

    @Test fun `a silent streak is gone after three days`() {
        val evening = at("2026-05-15 20:05"); val nextDay = at("2026-05-16 08:00")
        fun silent(days: Int) = streak(9, me = false, them = false, idle = days)
        assertTrue(silent(3).alive(evening)); assertFalse(silent(3).alive(nextDay))
        assertTrue(silent(2).alive(nextDay)); assertTrue(silent(2).alive(nextDay + 9 * Dates.DAY))   // nobody looked since, so those days say nothing
    }

    @Test fun `streaks survive saving, and a short look keeps the days already known`() {
        val old = streak(9, me = true, them = true, seen = "2026-05-14 20:00"); val new = streak(null, me = true, them = false).with(old)
        val s = Streak.listFrom(Streak.listToJson(listOf(new))).single()
        assertEquals(mapOf(Dates.day(at("2026-05-14 09:00")) to 3, Dates.day(at("2026-05-15 09:00")) to 1), s.week)
        assertEquals(null, s.n); assertEquals(new.seen, s.seen); assertTrue(s.waitsForThem(at("2026-05-15 21:00")))
        fun days(old: String) = streak(9, me = true, them = true).with(streak(9, me = true, them = true, seen = old)).week.size
        assertEquals(2, days("2026-05-09 20:00")); assertEquals(1, days("2026-05-08 20:00"))   // the app shows seven days
    }

    @Test fun `someone typed in and also found is one friend`() {
        val all = mutableListOf(Friend(id = "typed", username = "some.one", enabled = true, lastSent = 5), Friend(id = "found", displayName = "Nick", enabled = false, chat = "c1"), Friend(id = "g", displayName = "Fam", group = true))
        assertTrue(Friend.tie(all, "c1", group = false, user = "Some.One", name = ""))
        assertEquals(listOf("typed", "g"), all.map { it.id }); assertEquals("c1", all[0].chat); assertEquals("Nick", all[0].displayName); assertTrue(all[0].enabled)
        assertTrue(Friend.tie(all, "g1", group = true, user = "", name = "fam")); assertEquals("g1", all[1].chat)
        assertFalse(Friend.tie(all, "c2", group = false, user = "", name = "Stranger")); assertEquals(2, all.size)
        assertEquals("c1", Friend.listFrom(Friend.listToJson(all))[0].chat)
        val person = mutableListOf(Friend(username = "fam"))
        assertFalse(Friend.tie(person, "g2", group = true, user = "", name = "Fam")); assertEquals("", person[0].chat)   // a group may be called like a person
    }

    @Test fun `a new name replaces the old one, but not one the user chose`() {
        fun after(shown: String, before: String, now: String, user: String = "new.user", group: Boolean = false): Friend {
            val all = mutableListOf(Friend(username = if (group) "" else "old.user", displayName = shown, chat = "c1", group = group))
            assertTrue(Friend.tie(all, "c1", group, user, now, before)); return all.single()
        }
        after("Bima", "Bima", "Bima 2").run { assertEquals("Bima 2", displayName); assertEquals("new.user", username) }
        assertEquals("My best friend", after("My best friend", "Bima", "Bima 2").displayName)
        after("Bima", "Bima", "", user = "").run { assertEquals("Bima", displayName); assertEquals("old.user", username) }   // their row was not in sight this time
        assertEquals("Fam 2027", after("fam", "Fam", "Fam 2027", user = "", group = true).displayName)   // typed in without the capital letter
    }

    @Test fun `profile pictures are loaded once, again only when changed, and go with the friend`() {
        val dir = java.nio.file.Files.createTempDirectory("faces").toFile(); val loaded = java.util.Collections.synchronizedList(mutableListOf<String>())
        fun sync(chats: Map<String, String>, works: Boolean = true): Int { loaded.clear(); return Faces.sync(dir, chats.keys.toList(), { chats[it].orEmpty() }) { loaded += it; if (works) it.toByteArray() else throw java.io.IOException() } }
        fun kept() = dir.listFiles()!!.map { it.name.substringBefore('.') to it.readText() }.toMap()
        val a = "0:1:12:34"; val b = "0:1:12:345"; val group = "7:2:../../x"
        assertEquals(3, sync(mapOf(a to "https://p16.x.com/av/1.jpeg?sig=1", b to "https://p16.x.com/av/2.jpeg?sig=1", group to "https://im.x.com/g/3?sig=1", "" to "https://p16.x.com/av/9.jpeg")))
        assertEquals(setOf("0_1_12_34", "0_1_12_345", "7_2_______x"), kept().keys); assertEquals(3, loaded.size)
        sync(mapOf(a to "https://p19.x.com/av/1.jpeg?sig=2", b to "", group to "http://im.x.com/g/4"))   // another server and signature, not seen this time, not encrypted
        assertEquals(emptyList<String>(), loaded.toList()); assertEquals(3, kept().size)
        assertEquals(0, sync(mapOf(a to "https://p16.x.com/av/5.jpeg?sig=3", b to "https://p16.x.com/av/2.jpeg?sig=3", group to ""), works = false))
        assertEquals("https://p16.x.com/av/1.jpeg?sig=1", kept()["0_1_12_34"])                          // no connection: the old one stays
        sync(mapOf(a to "https://p16.x.com/av/5.jpeg?sig=4", b to "https://p16.x.com/av/2.jpeg?sig=4"))   // changed; the group was removed
        assertEquals(mapOf("0_1_12_34" to "https://p16.x.com/av/5.jpeg?sig=4", "0_1_12_345" to "https://p16.x.com/av/2.jpeg?sig=1"), kept()); assertEquals(1, loaded.size)
        assertEquals(2, dir.listFiles()!!.size); dir.deleteRecursively()
    }

    /** The colours move all day long, so no single screenshot can show that text stays readable. 4.5 is the WCAG AA limit. */
    @Test fun `text is readable at every time of day`() {
        for (dark in listOf(false, true)) for (i in 0 until 96) Palette.at(i / 4f, dark).run {
            fun check(what: String, a: Int, b: Int, least: Double = 4.5) = assertTrue("$what at ${i / 4f}, dark $dark: ${Palette.contrast(a, b)}", Palette.contrast(a, b) >= least)
            for (back in listOf(ground, card)) { check("ink", ink, back); check("muted", muted, back); check("error", error, back); check("icon", main, back, 3.0) }
            check("button", onMain, main); check("soft", onSoft, soft); check("quiet button", ink, line); check("on a warning", Palette.on(error), error)
        }
    }

    @Test fun `dotnet ticks round trip`() {
        assertEquals(at("2026-05-15 04:01"), Dates.fromTicks(Dates.toTicks(at("2026-05-15 04:01"))))
        assertEquals(at("1970-01-02 00:00"), Dates.fromTicks(621355968000000000L + 864000000000L))
        assertEquals(0, Dates.fromTicks(0))
    }

    @Test fun `what went wrong is said in the right words`() {
        assertEquals("I could not write in this chat", StreakService.plain("Message box not found")); assertEquals("I could not write in this chat", StreakService.plain("Send button not found"))
        assertEquals("Not found in your chats", StreakService.plain("User not found in chat list")); assertEquals("The chat did not open", StreakService.plain("Chat did not open"))
        assertEquals("TikTok changed its page", StreakService.plain("TikTok changed its page"))
    }

    @Test fun `an evening check that is late is made up for, once and on its own day`() {
        fun next(now: String, checked: String, tried: String = "2026-05-01 20:00") = Schedule.nextCheck(at(now), at(checked), at(tried), 20, 0)
        assertEquals(at("2026-05-15 20:00"), next("2026-05-15 09:00", "2026-05-14 20:01"))
        assertEquals(at("2026-05-15 20:11"), next("2026-05-15 20:10", "2026-05-14 20:01"))   // the alarm is late, and the app was opened
        assertEquals(at("2026-05-16 20:00"), next("2026-05-15 20:10", "2026-05-15 20:05"))   // done
        assertEquals(at("2026-05-15 21:00"), next("2026-05-15 20:10", "2026-05-14 20:01", tried = "2026-05-15 20:00"))   // did not work, or the app was killed
        assertEquals(at("2026-05-15 23:01"), next("2026-05-15 23:00", "2026-05-14 20:01", tried = "2026-05-15 20:00"))   // the phone was off for the second try
        assertEquals(at("2026-05-16 20:00"), next("2026-05-15 23:30", "2026-05-14 20:01", tried = "2026-05-15 23:20"))   // not after midnight
        assertEquals(at("2026-05-16 20:00"), next("2026-05-16 09:00", "2026-05-14 20:01"))   // yesterday's is over
        assertEquals(at("2026-05-16 20:00"), next("2026-05-15 20:10", "2026-05-15 20:09"))   // only switched on now
    }

    @Test fun `only a check that failed the same evening uses up its second try`() {
        fun second(now: String, checked: String, tried: String) = Schedule.isSecondTry(at(now), at(checked), at(tried), 20, 0)
        assertTrue(second("2026-05-15 21:00", "2026-05-14 20:01", "2026-05-15 20:00"))
        assertFalse(second("2026-05-15 20:00", "2026-05-15 15:01", "2026-05-15 15:00"))   // "Check now" worked in the afternoon
        assertFalse(second("2026-05-15 20:00", "2026-05-14 20:01", "2026-05-15 15:00"))   // and here it did not
        assertFalse(second("2026-05-15 20:00", "2026-05-14 20:01", "2026-05-14 20:00"))
    }

    @Test fun `every day has its right name, also when the clocks change`() {
        for (id in listOf("Asia/Jakarta", "Europe/Berlin", "America/New_York", "Pacific/Kiritimati", "Pacific/Pago_Pago")) {
            val zone = TimeZone.getTimeZone(id)
            for (d in 20_400..20_800) { assertEquals(id, d, Dates.day(Dates.noon(d, zone), zone)); assertEquals(id, 12 * hour, Math.floorMod(Dates.noon(d, zone) + zone.getOffset(Dates.noon(d, zone)), Dates.DAY)) }
        }
    }

    @Test fun `loading an old list never puts anybody on it twice`() {
        fun entry(id: String, user: String, chat: String = "", sent: Long = 0) = Friend(id = id, username = user, chat = chat, lastSent = sent)
        val now = mutableListOf(entry("a", "new.name", "c1", 5), entry("b", "bima", "c2"), entry("x", "typed"))
        assertEquals(1, Friend.merge(now, listOf(entry("a", "old.name"), entry("z", "bima.old", "c2"), entry("y", "Typed"), entry("n", "nadia"))))
        assertEquals(listOf("a", "b", "x", "n"), now.map { it.id }); assertEquals(listOf("c1", "c2", "", ""), now.map { it.chat }); assertEquals(5, now[0].lastSent)
    }

    @Test fun `a message counts even if the entry became one with another meanwhile`() {
        val all = mutableListOf(Friend(id = "found", displayName = "Bima", chat = "c1"), Friend(id = "typed", username = "bima"))
        assertTrue(Friend.tie(all, "c1", false, "bima", "Bima"))
        assertEquals("typed", Friend.find(all, "found", "c1")!!.id); assertEquals(null, Friend.find(all, "gone", ""))
    }

    @Test fun `release notes are readable without their signs`() =
        assertEquals("What is new\nIt works again. TikTok changed.\nOne\n- Two", Updater.plain("## What is new\n**It works again.** TikTok changed.\n* One\n- `Two`\n"))

    @Test fun `version comparison`() {
        assertTrue(Updater.newer("5.0.0", "4.1.0")); assertTrue(Updater.newer("4.10.0", "4.9.9"))
        assertFalse(Updater.newer("4.1.0", "4.1.0")); assertFalse(Updater.newer("4.0.9", "4.1.0")); assertFalse(Updater.newer("", "4.1.0"))
    }
}
