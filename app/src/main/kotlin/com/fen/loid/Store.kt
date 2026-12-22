package com.fen.loid

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.util.Calendar

/** Settings and data. Keys and value types match the 4.x app (MAUI Preferences uses this same file). */
class Store(context: Context) {
    val prefs: SharedPreferences = context.getSharedPreferences(context.packageName + "_preferences", Context.MODE_PRIVATE)

    private fun flag(key: String, default: Boolean = false) = prefs.getBoolean(key, default)
    private fun edit(block: SharedPreferences.Editor.() -> Unit) = prefs.edit().apply(block).apply()

    // ── Friends ──
    fun friends(): MutableList<Friend> =
        runCatching { Friend.listFrom(prefs.getString(FRIENDS, null) ?: "[]") }.getOrElse { mutableListOf() }

    fun saveFriends(friends: List<Friend>) = edit { putString(FRIENDS, Friend.listToJson(friends)) }

    /** The service and the screens both change friends, so always change the current stored copy. */
    fun changeFriends(block: (MutableList<Friend>) -> Unit) = synchronized(lock) { saveFriends(friends().also(block)) }
    fun changeFriend(id: String, block: Friend.() -> Unit) = changeFriends { all -> all.find { it.id == id }?.block() }

    /** Conversation ID -> username, learned while opening chats, so later runs go straight to the right one. */
    fun knownChats(): JSONObject = runCatching { JSONObject(prefs.getString(CHATS, null) ?: "{}") }.getOrElse { JSONObject() }
    fun saveKnownChats(map: JSONObject) = edit { putString(CHATS, map.toString()) }

    // ── History ──
    fun runs(): List<Run> = runCatching {
        prefs.getString(RUNS, null)?.let { return@runCatching Run.listFrom(it) }
        val old = prefs.getString(LEGACY_RUNS, null) ?: return@runCatching emptyList()
        Run.listFromLegacy(old).also { runs -> edit { putString(RUNS, Run.listToJson(runs)); remove(LEGACY_RUNS) } }
    }.getOrElse { emptyList() }

    fun addRun(run: Run) { val all = listOf(run) + runs(); edit { putString(RUNS, Run.listToJson(all)) } }
    fun clearRuns() = edit { remove(RUNS); remove(LEGACY_RUNS) }

    // ── Settings ──
    var message: String
        get() = prefs.getString("message_text", null)?.ifBlank { null } ?: "Streak"
        set(v) = edit { putString("message_text", v) }
    var randomize get() = flag("randomize_normal_messages"); set(v) = edit { putBoolean("randomize_normal_messages", v) }
    var priority: String
        get() = prefs.getString("chat_priority", null) ?: "mixed"
        set(v) = edit { putString("chat_priority", v) }
    var autoDisable get() = flag("skip_unreachable_users"); set(v) = edit { putBoolean("skip_unreachable_users", v) }
    var scheduled get() = flag("is_scheduled"); set(v) = edit { putBoolean("is_scheduled", v) }
    var fixedTime get() = flag("use_fixed_time"); set(v) = edit { putBoolean("use_fixed_time", v) }
    val intervalHours get() = prefs.getInt("interval_hours", 23).coerceIn(1, 23)
    val hour get() = prefs.getInt("fixed_time_hour", Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
    val minute get() = prefs.getInt("fixed_time_minute", Calendar.getInstance().get(Calendar.MINUTE))
    fun setTime(hour: Int, minute: Int) = edit { putInt("fixed_time_hour", hour); putInt("fixed_time_minute", minute) }
    var sendOnBatteryLow get() = flag("send_on_battery_low", true); set(v) = edit { putBoolean("send_on_battery_low", v) }
    var lastRun: Long
        get() = Dates.fromTicks(prefs.getLong("last_run", 0))
        set(v) = edit { putLong("last_run", Dates.toTicks(v)) }

    /** Time of a pending retry, 0 when none. */
    var retryAt: Long
        get() = prefs.getLong("retry_at", 0)
        set(v) = edit { putLong("retry_at", v) }
    fun nextRun(now: Long = System.currentTimeMillis()): Long {
        val start = Schedule.cycleStart(lastRun, friends().filter { it.enabled }.map { it.lastSent }, intervalHours)
        return Schedule.next(now, start, intervalHours, fixedTime, hour, minute, retryAt = retryAt)
    }
    fun due(now: Long = System.currentTimeMillis()) = friends().filter { it.enabled && it.target.isNotBlank() &&
        (BuildConfig.DRY_RUN || Schedule.due(now, it.lastSent, intervalHours, fixedTime, hour, minute)) }

    // ── Per-day counters ──
    private fun today() = Calendar.getInstance().run { "${get(Calendar.YEAR)}-${get(Calendar.DAY_OF_YEAR)}" }
    fun countRetry(): Int {
        val n = (if (prefs.getString("retry_day", null) == today()) prefs.getInt("retry_count_today", 0) else 0) + 1
        edit { putString("retry_day", today()); putInt("retry_count_today", n) }
        return n
    }
    fun resetRetries() = edit { putInt("retry_count_today", 0) }
    /** True the first time it is called on a given day. */
    fun claimBatteryRun(): Boolean = (prefs.getString("battery_day", null) != today()).also { edit { putString("battery_day", today()) } }

    // ── Profile and session ──
    var loggedIn: Boolean
        get() = prefs.getBoolean("session_valid", false)
        set(v) = edit { putBoolean("session_valid", v) }
    var userName: String
        get() = prefs.getString("session_display_name", null) ?: "User"
        set(v) = edit { putString("session_display_name", v.trim().ifEmpty { "User" }) }
    var photo: String
        get() = prefs.getString("session_profile_photo", null).orEmpty()
        set(v) = edit { putString("session_profile_photo", v) }
    /** The session must keep the user agent it was created with. */
    val userAgent get() = prefs.getString("session_login_ua", null)?.ifEmpty { null } ?: DESKTOP_UA
    fun rememberUserAgent() = edit { putString("session_login_ua", userAgent) }

    fun dropBurstData() { if (prefs.contains("burst_messages_list") || prefs.contains("is_burst_mode_active")) edit { prefs.all.keys.filter { "burst" in it }.forEach { remove(it) } } }

    companion object {
        private val lock = Any()
        const val FRIENDS = "friends_list"
        const val RUNS = "runs_v2"
        private const val LEGACY_RUNS = "run_history"
        private const val CHATS = "known_chats"
        const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}
