package com.fen.loid

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Stored in the same JSON shape as the 4.x (.NET) app, so an update needs no migration. */
class Friend(
    val id: String = UUID.randomUUID().toString(),
    var username: String = "",
    var displayName: String = "",
    var enabled: Boolean = true,
    var lastSent: Long = 0,
    var successes: Int = 0,
    var failures: Int = 0,
    var failuresInARow: Int = 0,
    val group: Boolean = false,
    /** TikTok's permanent ID of the chat, known once Feener has found it itself. */
    var chat: String = "",
    /** Why the last message did not go out; only meaningful while [failuresInARow] is above 0. */
    var lastError: String = "",
) {
    /** What the chat is matched by: groups have no username. */
    val target get() = if (group) displayName else username
    val label get() = displayName.ifEmpty { username }
    val reachable get() = target.isNotBlank() || chat.isNotEmpty()

    fun toJson(): JSONObject = JSONObject()
        .put("Id", id).put("Username", username).put("DisplayName", displayName).put("IsEnabled", enabled)
        .put("LastMessageSent", if (lastSent > 0) Dates.format(lastSent) else JSONObject.NULL)
        .put("SuccessCount", successes).put("FailureCount", failures)
        .put("ConsecutiveFailures", failuresInARow).put("IsGroup", group)
        .apply { if (chat.isNotEmpty()) put("ChatId", chat); if (failuresInARow > 0 && lastError.isNotEmpty()) put("LastError", lastError) }

    companion object {
        /**
         * Ties a chat to the friend it belongs to, and says whether there is one. If the user had already typed in someone who was
         * also found, the two become one entry, so that nobody is on the list twice. When somebody changes their name, or a group
         * gets a new one, the entry changes too, unless the user has chosen another name than TikTok's. [before]: what TikTok said last time.
         */
        fun tie(all: MutableList<Friend>, chat: String, group: Boolean, user: String, name: String, before: String = ""): Boolean {
            val found = all.find { it.chat == chat }
            val key = if (group) name else user
            val typed = if (key.isEmpty()) null else all.find { it !== found && it.chat.isEmpty() && it.group == group && it.target.equals(key, true) }
            val f = typed ?: found ?: return false
            if (typed != null && found != null) {
                typed.enabled = typed.enabled || found.enabled; typed.lastSent = maxOf(typed.lastSent, found.lastSent)
                if (typed.displayName.isEmpty()) typed.displayName = found.displayName
                all -= found
            }
            f.chat = chat
            if (f.displayName.isEmpty() || name.isNotBlank() && f.displayName.equals(before, true)) f.displayName = name
            if (user.isNotEmpty()) f.username = user
            return true
        }

        /** An entry may have become one with another during a run, see [tie]. Its chat is the same. */
        fun find(all: List<Friend>, id: String, chat: String) = all.find { it.id == id } ?: all.find { chat.isNotEmpty() && it.chat == chat }

        /** Loads a [saved] list into this one and says how many are new. Names may have changed since it was saved, so they count last. */
        fun merge(all: MutableList<Friend>, saved: List<Friend>): Int {
            var added = 0
            saved.forEach { n ->
                val old = find(all, n.id, n.chat) ?: all.find { it.group == n.group && it.target.isNotEmpty() && it.target.equals(n.target, true) }
                if (old == null) { all += n; added++ }
                else all[all.indexOf(old)] = Friend(old.id, n.username, n.displayName, n.enabled, maxOf(old.lastSent, n.lastSent), n.successes, n.failures, n.failuresInARow, n.group, n.chat.ifEmpty { old.chat })
            }
            return added
        }

        /** Property names are matched case-insensitively, as the old app did for imported files. */
        fun fromJson(raw: JSONObject): Friend {
            val o = JSONObject()
            raw.keys().forEach { o.put(it.lowercase(Locale.ROOT), raw.get(it)) }
            return Friend(
                id = o.text("id").ifEmpty { UUID.randomUUID().toString() },
                username = o.text("username").trim().removePrefix("@"),
                displayName = o.text("displayname").trim(),
                enabled = o.optBoolean("isenabled", true),
                lastSent = Dates.parse(o.text("lastmessagesent")),
                successes = o.optInt("successcount"),
                failures = o.optInt("failurecount"),
                failuresInARow = o.optInt("consecutivefailures"),
                group = o.optBoolean("isgroup"),
                chat = o.text("chatid"),
                lastError = o.text("lasterror"),
            )
        }

        fun listFrom(json: String): MutableList<Friend> {
            val a = JSONArray(json)
            return MutableList(a.length()) { fromJson(a.getJSONObject(it)) }
        }

        fun listToJson(friends: List<Friend>, indent: Boolean = false): String {
            val a = JSONArray(friends.map { it.toJson() })
            return if (indent) a.toString(2) else a.toString()
        }
    }
}

/** One finished run. Successful friends are only counted, so the whole history stays at a few KB. [why] has a reason for each of [failed]. */
class Run(val time: Long, val durationMs: Long, val sent: Int, val total: Int, val error: String, val failed: List<String>, val why: List<String> = emptyList()) {
    val ok get() = error.isEmpty() && failed.isEmpty()

    /** The same run with only those left who are [still] missing. [over]: nobody is waiting for a message any more. */
    fun settle(over: Boolean, still: (String) -> Boolean): Run {
        val left = failed.indices.filter { still(failed[it]) }
        return Run(time, durationMs, sent + failed.size - left.size, total, if (over && left.isEmpty()) "" else error, left.map { failed[it] }, left.mapNotNull { why.getOrNull(it) })
    }

    fun toJson(): JSONObject = JSONObject().put("t", time).put("d", durationMs).put("s", sent).put("n", total).apply {
        if (error.isNotEmpty()) put("e", error)
        if (failed.isNotEmpty()) put("f", JSONArray(failed)).put("w", JSONArray(why))
    }

    companion object {
        const val KEEP = 80   // the calendar shows five weeks, and a bad day can have several runs

        fun listFrom(json: String): List<Run> {
            val a = JSONArray(json)
            return List(a.length()) {
                val o = a.getJSONObject(it)
                Run(o.getLong("t"), o.optLong("d"), o.optInt("s"), o.optInt("n"), o.text("e"), o.optJSONArray("f").strings(), o.optJSONArray("w").strings())
            }
        }

        fun listToJson(runs: List<Run>) = JSONArray(runs.take(KEEP).map { it.toJson() }).toString()

        /** The outcome of each day: its last run, and how many friends the day was about. */
        fun byDay(runs: List<Run>): Map<Int, Pair<Run, Int>> = runs.groupBy { Dates.day(it.time) }.mapValues { (_, day) -> day.maxBy { it.time } to day.maxOf { it.total } }

        /** Good days in a row up to today, for a history from before this was counted. */
        fun cleanDays(runs: List<Run>, today: Int): Int {
            val days = byDay(runs)
            val ok = { d: Int -> days[d]?.first?.ok == true }
            var d = if (ok(today)) today else today - 1; val last = d
            while (ok(d)) d--
            return last - d
        }

        /** Converts the 4.x history. Burst runs are dropped together with the feature. */
        fun listFromLegacy(json: String): List<Run> {
            val a = JSONArray(json)
            return List(a.length()) { a.getJSONObject(it) }.filter { !it.optBoolean("IsBurstMode") }.map { o ->
                val results = o.optJSONArray("FriendResults") ?: JSONArray()
                val failed = List(results.length()) { results.getJSONObject(it) }.filter { !it.optBoolean("Success") }.map { it.text("Username") }
                val error = if (o.optBoolean("Success")) "" else o.text("ErrorMessage").ifEmpty { "Failed" }
                Run(Dates.parse(o.text("RunTime")), Dates.parseDuration(o.text("Duration")), results.length() - failed.size, results.length(), error, failed)
            }
        }
    }
}

object Dates {
    private const val UNIX_EPOCH_TICKS = 621_355_968_000_000_000L
    const val DAY = 86_400_000L

    /** Whole local days since 1970, the same numbering engine.js uses. */
    fun day(ms: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()) = Math.floorDiv(ms + zone.getOffset(ms), DAY).toInt()

    /** Noon of that day, so that its name is right on both sides of a change to or from summer time. */
    fun noon(day: Int, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): Long = (day * DAY + DAY / 2).let { it - zone.getOffset(it - zone.rawOffset) }

    fun format(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT).format(Date(ms))

    private val read = ConcurrentHashMap<String, Long>()   // the friends are read again and again, always with the same few dates

    /** Accepts .NET dates such as 2026-05-15T04:01:22.1234567+07:00. Returns 0 when unreadable. */
    fun parse(s: String): Long = if (s.length < 19) 0 else read.getOrPut(s) {
        val zone = Regex("(Z|[+-]\\d\\d:\\d\\d)$").find(s)?.value.orEmpty()
        runCatching {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss" + if (zone.isEmpty()) "" else "XXX", Locale.ROOT).parse(s.take(19) + zone)!!.time
        }.getOrDefault(0)
    }

    /** .NET TimeSpan, for example 00:05:12.3456789 */
    fun parseDuration(s: String): Long {
        val p = s.substringBefore('.').split(':').mapNotNull { it.toLongOrNull() }
        return if (p.size == 3) ((p[0] * 60 + p[1]) * 60 + p[2]) * 1000 else 0
    }

    /** The old app stored local wall-clock time as .NET ticks. */
    fun fromTicks(ticks: Long): Long {
        if (ticks <= 0) return 0
        val wall = (ticks - UNIX_EPOCH_TICKS) / 10_000
        return wall - java.util.TimeZone.getDefault().getOffset(wall - java.util.TimeZone.getDefault().rawOffset)
    }

    fun toTicks(ms: Long): Long = (ms + java.util.TimeZone.getDefault().getOffset(ms)) * 10_000 + UNIX_EPOCH_TICKS
}

/** optString turns JSON null into the text "null". */
fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)

fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else List(length()) { getString(it) }
