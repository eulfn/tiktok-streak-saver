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
    fun changeFriend(id: String, chat: String = "", block: Friend.() -> Unit) = changeFriends { Friend.find(it, id, chat)?.block() }

    // ── Streaks ──
    fun streaks(): List<Streak> = runCatching { Streak.listFrom(prefs.getString(STREAKS, null) ?: "[]") }.getOrElse { emptyList() }

    /** Adds or replaces one streak and ties it to a friend. A new one becomes a friend that is switched off until the user says otherwise. */
    fun saveStreak(new: Streak, now: Long = System.currentTimeMillis()): Streak = synchronized(lock) {
        val all = streaks()
        val old = all.find { it.chat == new.chat }
        val s = new.with(old)
        edit { putString(STREAKS, Streak.listToJson(all.filter { it.chat != s.chat && (it.alive(now) || now - it.seen < 3 * Dates.DAY) } + s)) }
        changeFriends { l ->
            if (!Friend.tie(l, s.chat, s.group, s.user, s.name, before = old?.name.orEmpty()) && s.name.isNotBlank() && s.alive(now) && s.chat !in hidden) {
                l += Friend(username = s.user, displayName = s.name, enabled = false, group = s.group, chat = s.chat)
                fresh += s.chat
            }
        }
        s
    }
    /** Found chats the user has not looked at yet. */
    var fresh: Set<String> get() = prefs.getStringSet("new_chats", null).orEmpty(); set(v) = edit { putStringSet("new_chats", v) }
    /** Chats the user removed. Looking for streaks by hand brings them back. */
    var hidden: Set<String> get() = prefs.getStringSet("hidden_chats", null).orEmpty(); set(v) = edit { putStringSet("hidden_chats", v) }
    var streaksSeen: Long get() = prefs.getLong("streaks_seen", 0); set(v) = edit { putLong("streaks_seen", v) }

    /** In the evening Feener looks who has not written back, and writes in switched-on groups that were silent all day. */
    var evening get() = flag("evening_check", true); set(v) = edit { putBoolean("evening_check", v) }
    val eveningHour get() = prefs.getInt("evening_hour", 20)
    val eveningMinute get() = prefs.getInt("evening_minute", 0)
    fun setEvening(hour: Int, minute: Int) = edit { putInt("evening_hour", hour); putInt("evening_minute", minute) }
    /** When the evening check was last done, or first planned. 0 while it is off. */
    var checked: Long get() = prefs.getLong("check_done", 0); set(v) = edit { putLong("check_done", v) }
    /** When the last one began. */
    var checkTried: Long get() = prefs.getLong("check_failed", 0); set(v) = edit { putLong("check_failed", v) }
    val checksEvenings get() = scheduled && evening

    /** Conversation ID -> username, learned while opening chats, so later runs go straight to the right one. */
    fun knownChats(): JSONObject = runCatching { JSONObject(prefs.getString(CHATS, null) ?: "{}") }.getOrElse { JSONObject() }
    fun saveKnownChats(map: JSONObject) = edit { putString(CHATS, map.toString()) }

    // ── History ──
    fun runs(): List<Run> = runCatching {
        prefs.getString(RUNS, null)?.let { return@runCatching Run.listFrom(it) }
        val old = prefs.getString(LEGACY_RUNS, null) ?: return@runCatching emptyList()
        Run.listFromLegacy(old).also { runs -> edit { putString(RUNS, Run.listToJson(runs)); remove(LEGACY_RUNS) } }
    }.getOrElse { emptyList() }

    fun addRun(run: Run, before: List<Run> = runs()) {
        val today = Dates.day(run.time)
        val fresh = !prefs.contains("clean_day")
        val last = if (fresh) today - 1 else prefs.getInt("clean_day", 0)
        val count = Schedule.cleanDays(if (fresh) Run.cleanDays(before, today - 1) else prefs.getInt("clean_days", 0), last, today, run.ok)
        edit {
            putString(RUNS, Run.listToJson(listOf(run) + before)); putInt("clean_days", count)
            putInt("clean_day", if (run.ok) today else if (last == today) today - 1 else last)
        }
    }
    /** Whoever was missing in today's last run may have their message by now: sent by hand, or seen in the chat later. */
    fun settle() {
        val all = runs(); val today = Dates.day(System.currentTimeMillis())
        val last = all.firstOrNull()?.takeIf { !it.ok && Dates.day(it.time) == today } ?: return
        val friends = friends()
        addRun(last.settle(over = due(early = true).isEmpty()) { name ->
            friends.any { (it.label == name || it.target == name) && (it.failuresInARow > 0 || Dates.day(it.lastSent) != today) }
        }, all.drop(1))
    }
    fun clearRuns() = edit { remove(RUNS); remove(LEGACY_RUNS); remove("clean_days"); remove("clean_day") }
    fun cleanDays(now: Long = System.currentTimeMillis()) = when {
        !prefs.contains("clean_day") -> Run.cleanDays(runs(), Dates.day(now))
        prefs.getInt("clean_day", 0) >= Dates.day(now) - 1 -> prefs.getInt("clean_days", 0)
        else -> 0
    }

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
        val start = Schedule.cycleStart(lastRun, friends().filter { it.enabled && !(it.group && checksEvenings) }.map { it.lastSent }, intervalHours)
        val next = Schedule.next(now, start, intervalHours, fixedTime, hour, minute, retryAt = retryAt)
        // After "Send now" nobody may be left for the fixed time of the same day.
        return if (fixedTime && daily().isNotEmpty() && due(next).isEmpty()) Schedule.nextFixed(next, hour, minute, java.util.TimeZone.getDefault()) else next
    }
    /** Who gets a message in the daily run. Groups wait for the evening, because they often do not need one. */
    fun daily() = friends().filter { it.enabled && it.reachable && !(it.group && checksEvenings) }
    /** [early]: whom "Send now" would write to, ahead of the daily run. */
    fun due(now: Long = System.currentTimeMillis(), early: Boolean = false) = daily().filter {
        BuildConfig.DRY_RUN || Schedule.due(now, it.lastSent, intervalHours, fixedTime, hour, minute, early = early) }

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
        private const val STREAKS = "streaks"
        private const val LEGACY_RUNS = "run_history"
        private const val CHATS = "known_chats"
        const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}
