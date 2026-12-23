package com.fen.loid

import org.json.JSONArray
import org.json.JSONObject

/**
 * One streak as TikTok counts it, read from the chat by engine.js. Days are whole local days since 1970 ([Dates.day]).
 * [n] counts up to and including [day]; null means a streak without a known number.
 */
class Streak(
    val chat: String,
    val group: Boolean,
    val name: String,
    val user: String,
    val n: Int?,
    val day: Int,
    val more: Boolean,          // the count did not fit in the chat history that was loaded, so it is at least n
    val ended: Boolean,
    val till: Long,             // until when an ended streak can be restored, 0 if it cannot
    private val me: Boolean,
    private val them: Boolean,
    private val idle: Int,      // days since it was last kept going, on the day it was read
    val week: Map<Int, Int>,    // day -> 1 only me, 2 only they, 3 both, 0 nobody
    val seen: Long,
) {
    private val seenDay get() = Dates.day(seen)
    private val keptToday get() = if (group) me || them else me && them

    val count get() = n?.plus(if (day < seenDay && keptToday) 1 else 0)
    val label get() = count?.let { "$it" + if (more) "+" else "" }.orEmpty()
    val words get() = if (label.isEmpty()) "streak" else "$label-day streak"

    fun alive(now: Long) = if (ended) till > now else idle + (Dates.day(now) - seenDay).coerceAtMost(1) <= 3
    fun canRestore(now: Long) = ended && till > now

    /** The first day on which the user wrote and got no answer since. Null when they answered. It stays until a later look finds an answer. */
    val owed: Int? get() {
        val answer = week.filterValues { it and 2 != 0 }.keys.maxOrNull() ?: 0
        return if (group || ended) null else week.filter { (day, who) -> who == 1 && day > answer }.keys.minOrNull()
    }
    /** Somebody else has to write before the streak is safe again. In a group that can be anybody. */
    fun waits(now: Long) = owed != null || group && !ended && seenDay == Dates.day(now) && !keptToday

    /** False as soon as the reading is from yesterday: nothing is known about today then. */
    fun waitsForThem(now: Long) = !group && !ended && seenDay == Dates.day(now) && me && !them
    fun waitsForMe(now: Long) = !group && !ended && seenDay == Dates.day(now) && !me
    /** The user's own message of today is in the chat. */
    fun hasMine(now: Long) = seenDay == Dates.day(now) && me
    fun keptToday(now: Long) = !ended && seenDay == Dates.day(now) && keptToday

    /** Later readings load fewer days, so days already known are kept. */
    fun with(old: Streak?) = if (old == null) this else Streak(chat, group, name.ifEmpty { old.name }, user.ifEmpty { old.user }, n, day, more, ended, till, me, them, idle,
        (old.week + week).filterKeys { it > seenDay - 7 }, seen)

    /** What the engine needs to continue counting instead of reading the whole chat again. */
    fun base(): JSONObject = JSONObject().put("n", n ?: JSONObject.NULL).put("day", day).put("more", more).put("ended", ended).put("till", till)

    fun toJson(): JSONObject = base().put("id", chat).put("group", group).put("name", name).put("user", user).put("me", me).put("them", them)
        .put("idle", idle).put("seen", seen).put("week", JSONObject(week.mapKeys { "${it.key}" }))

    companion object {
        /** Reads both the engine's message and the stored form. */
        fun fromJson(o: JSONObject, seen: Long = o.optLong("seen")) = Streak(
            chat = o.getString("id"), group = o.optBoolean("group"), name = o.text("name"), user = o.text("user"),
            n = if (o.isNull("n")) null else o.getInt("n"), day = o.getInt("day"), more = o.optBoolean("more"),
            ended = o.optBoolean("ended"), till = o.optLong("till"), me = o.optBoolean("me"), them = o.optBoolean("them"), idle = o.optInt("idle"),
            week = o.optJSONObject("week")?.let { w -> w.keys().asSequence().associate { it.toInt() to w.getInt(it) } }.orEmpty(), seen = seen,
        )

        fun listFrom(json: String): List<Streak> { val a = JSONArray(json); return List(a.length()) { fromJson(a.getJSONObject(it)) } }
        fun listToJson(all: List<Streak>) = JSONArray(all.map { it.toJson() }).toString()
    }
}
