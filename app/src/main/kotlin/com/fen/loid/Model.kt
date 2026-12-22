package com.fen.loid

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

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
) {
    /** What the chat is matched by: groups have no username. */
    val target get() = if (group) displayName else username
    val label get() = displayName.ifEmpty { username }

    fun toJson(): JSONObject = JSONObject()
        .put("Id", id).put("Username", username).put("DisplayName", displayName).put("IsEnabled", enabled)
        .put("LastMessageSent", if (lastSent > 0) Dates.format(lastSent) else JSONObject.NULL)
        .put("SuccessCount", successes).put("FailureCount", failures)
        .put("ConsecutiveFailures", failuresInARow).put("IsGroup", group)

    companion object {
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

/** One finished run. Successful friends are only counted; 50 runs stay at a few KB. */
class Run(val time: Long, val durationMs: Long, val sent: Int, val total: Int, val error: String, val failed: List<String>) {
    val ok get() = error.isEmpty() && failed.isEmpty()

    fun toJson(): JSONObject = JSONObject().put("t", time).put("d", durationMs).put("s", sent).put("n", total).apply {
        if (error.isNotEmpty()) put("e", error)
        if (failed.isNotEmpty()) put("f", JSONArray(failed))
    }

    companion object {
        const val KEEP = 50

        fun listFrom(json: String): List<Run> {
            val a = JSONArray(json)
            return List(a.length()) {
                val o = a.getJSONObject(it)
                Run(o.getLong("t"), o.optLong("d"), o.optInt("s"), o.optInt("n"), o.text("e"), o.optJSONArray("f").strings())
            }
        }

        fun listToJson(runs: List<Run>) = JSONArray(runs.take(KEEP).map { it.toJson() }).toString()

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

    fun format(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT).format(Date(ms))

    /** Accepts .NET dates such as 2026-05-15T04:01:22.1234567+07:00. Returns 0 when unreadable. */
    fun parse(s: String): Long {
        if (s.length < 19) return 0
        val zone = Regex("(Z|[+-]\\d\\d:\\d\\d)$").find(s)?.value.orEmpty()
        return runCatching {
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
