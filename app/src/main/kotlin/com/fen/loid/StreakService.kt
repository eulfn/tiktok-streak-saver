package com.fen.loid

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.TrafficStats
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Opens TikTok's chat page once, does one job, then stops: [SEND] messages the due friends, [CHECK] is the evening look at who
 * has not written back, [FIND] only looks for streaks. Every job reads the streaks. All state below is touched on the main thread only.
 */
class StreakService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var store: Store
    private var wake: PowerManager.WakeLock? = null
    private var web: WebView? = null
    private var generation = 0
    private var restarts = 0
    private var started = 0L
    private var rx = 0L
    private var tx = 0L
    private var skipped = 0
    private var pending = LinkedHashMap<String, Friend>()
    private var messages = emptyMap<String, String>()
    private var mode = SEND
    private var picked = false
    /** This evening check is the second try. */
    private var second = false
    /** An alarm that went off while another job was running. It has its turn right after. */
    private var missed: String? = null
    private val failed = mutableListOf<String>()
    private val why = mutableListOf<String>()
    private val disabled = mutableListOf<String>()
    private var retryUseful = false
    private var scanned = false
    private var sent = 0
    private var lastResult = 0L
    private val silence = Runnable { restart("TikTok stopped responding") }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        store = Store(this)
        channels(this)
        foreground("Preparing…")
        if (intent?.action == STOP) {
            if (!running) stopSelf()
            // Cut off halfway through a message, nobody could tell whether it went out. A second tap does not wait for the answer.
            else if (sending != null && !stopping) { stopping = true; foreground("Stopping…") }
            else cut(STOPPED)
            return START_NOT_STICKY
        }
        val wanted = intent?.getStringExtra(MODE) ?: SEND
        val unasked = intent?.getBooleanExtra(QUIET, false) == true
        // Nobody is waiting for a look the app takes by itself, so anything else takes its place.
        if (running && quiet && !unasked) { closePage(); main.removeCallbacksAndMessages(null); wake?.release(); scanned = false; restarts = 0; running = false }
        if (running) { if (wanted != FIND && intent?.hasExtra(ONLY) != true && (wanted != mode || picked)) missed = wanted; return comeback() }
        running = true
        quiet = unasked
        started = System.currentTimeMillis()
        lines.clear()
        done = 0
        found = 0
        queue = emptyList()
        sending = null
        stopping = false
        mode = wanted
        job = mode
        begin(intent?.getStringArrayExtra(ONLY)?.toSet(), intent?.getBooleanExtra(EARLY, false) == true)
        return comeback()
    }

    /**
     * After a kill Android starts a sticky service again. Friends already messaged are no longer due, so a daily run simply
     * continues. The other jobs must not come back: without its intent the service would take them for a daily run and send too early.
     */
    private fun comeback() = if (mode == SEND && !picked) START_STICKY else START_NOT_STICKY

    private fun begin(only: Set<String>?, early: Boolean) {
        picked = only != null
        if (picked) job = ONE
        val all = when (mode) { SEND -> store.daily(); CHECK -> store.friends().filter { it.group && it.enabled && it.reachable }; else -> emptyList() }
        val due = if (only != null) store.friends().filter { it.id in only && it.reachable } else if (mode == SEND) store.due(early = early) else all
        skipped = if (only != null || mode != SEND) 0 else all.size - due.size
        val ordered = when (store.priority) {
            "friends" -> due.sortedBy { it.group }
            "groups" -> due.sortedByDescending { it.group }
            else -> due
        }
        ordered.associateByTo(pending) { it.id }
        total = pending.size
        val pool = if (store.randomize) BUILT_IN.shuffled() else listOf(store.message)
        messages = ordered.withIndex().associate { (i, f) -> f.id to pool[i % pool.size] }
        if (mode == CHECK) {
            second = Schedule.isSecondTry(started, store.checked, store.checkTried, store.eveningHour, store.eveningMinute)
            store.checkTried = started
            Alarms.setCheck(this)   // in an hour, in case the app is killed meanwhile. The end of the check sets the right time
        }
        log(if (mode == SEND) "$total to message, $skipped already done" else if (mode == CHECK) "Evening check, $total groups" else "Looking for streaks")

        if (mode == SEND && total == 0) return finish(if (all.isEmpty()) "Nobody is switched on" else "")
        if (!TikTokWeb.checkLogin(this)) return finish(LOGIN)
        if (!Alarms.online(this)) return finish(OFFLINE)

        foreground(if (mode == SEND) "Sending…" else "Looking at your streaks…")
        val limit = 5 * 60_000L + total * 20_000L + SCAN_MS
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Feener::Streak").apply { setReferenceCounted(false); acquire(limit + 60_000) }
        main.postDelayed({ cut("Run took too long") }, limit)
        if (mode == SEND && !picked && store.scheduled) Alarms.setAt(this, started + limit + Schedule.HOUR)   // in case the app is killed meanwhile
        rx = TrafficStats.getUidRxBytes(Process.myUid()); tx = TrafficStats.getUidTxBytes(Process.myUid())
        open()
    }

    private fun open() {
        val mine = ++generation
        var injected = false
        found = 0
        heartbeat(60_000)
        web = TikTokWeb.create(this, background = true, onCrash = { if (mine == generation) restart("TikTok page crashed") }, onPage = { url ->
            if (mine != generation || injected) return@create
            if ("/login" in url) return@create finish(LOGIN)
            if ("/messages" in url) { injected = true; inject() }
        }).apply {
            // Must be attached before the page loads, or the page never sees it.
            addJavascriptInterface(object {
                @JavascriptInterface fun post(json: String) {
                    val m = JSONObject(json)
                    main.post { if (mine == generation) receive(m) }
                    if (m.text("t") != "faces") return
                    // Loaded right here on the page's own thread, so that the run waits and the phone stays awake. Asked on the
                    // main thread, because that has then dealt with everybody who was found just before.
                    val chats = FutureTask { if (mine == generation) store.friends().map { it.chat } else null }
                    main.post(chats)
                    val new = Faces.update(this@StreakService, runCatching { chats.get(5, TimeUnit.SECONDS) }.getOrNull() ?: return, m.getJSONObject("urls"))
                    main.post { if (mine == generation && new > 0) log("New pictures: $new") }
                }
            }, "StreakApp")
            loadUrl(TikTokWeb.MESSAGES)
        }
    }

    private fun inject() {
        val job = JSONObject()
            .put("targets", JSONArray(pending.values.map { JSONObject().put("key", it.id).put("chat", it.chat).put("name", it.target).put("group", it.group).put("message", messages[it.id]).put("ifQuiet", mode == CHECK) }))
            .put("scan", JSONObject().apply { store.streaks().forEach { put(it.chat, it.base()) } }).put("scanMs", SCAN_MS)
            .put("bare", JSONArray(store.friends().map { it.chat }.filter { it.isNotEmpty() && !Faces.has(this, it) }))
            .put("groups", JSONArray(if (quiet) emptyList() else store.friends().filter { it.group && !it.enabled && it.chat.isEmpty() && it.target.isNotBlank() }.map { JSONObject().put("key", it.id).put("name", it.target) }))
            .put("known", store.knownChats()).put("paceMs", PACE_MS).put("dryRun", BuildConfig.DRY_RUN)
        val engine = assets.open("engine.js").bufferedReader().use { it.readText() }
        val post = "(m) => StreakApp.post(JSON.stringify(m))"
        web?.evaluateJavascript("$engine\nfeenerRun($job, $post).catch((e) => ($post)({ t: 'done', error: 'Script error: ' + e.message }));", null)
        heartbeat()
    }

    private fun heartbeat(ms: Long = 45_000) { main.removeCallbacks(silence); main.postDelayed(silence, ms) }

    private fun receive(m: JSONObject) {
        heartbeat()
        when (m.text("t")) {
            "log" -> log(m.text("m"))
            "learn" -> {
                store.saveKnownChats(store.knownChats().put(m.text("id"), m.text("user")))
                store.changeFriends { l -> Friend.tie(l, m.text("id"), group = false, user = m.text("user"), name = "") }
            }
            "streak" -> streak(Streak.fromJson(m, System.currentTimeMillis()))
            "scanned" -> { store.streaksSeen = System.currentTimeMillis(); scanned = true }
            "group" -> store.changeFriends { l ->
                val f = l.find { it.id == m.text("key") } ?: return@changeFriends
                if (m.text("id").isNotEmpty()) Friend.tie(l, m.text("id"), group = true, user = "", name = f.displayName)
                else if (!f.enabled) { l -= f; log("${f.label}: taken off the list, no group has this name any more") }
            }
            "renamed" -> { log("Username changed to ${m.text("user")}"); store.changeFriend(m.text("key")) { username = m.text("user") } }
            "next" -> {
                val key = m.text("key"); val rest = pending.filterKeys { it != key }
                queue = listOfNotNull(pending[key], rest[m.text("after")] ?: rest.values.firstOrNull()); changed()
            }
            "sending" -> { sending = m.text("key"); changed() }
            "result" -> { sending = null; result(m.text("key"), m.text("status"), m.text("error")); if (stopping) cut(STOPPED) }
            "done" -> when (val e = m.text("error")) {
                "" -> finish("")
                "login" -> finish(LOGIN)
                "captcha" -> finish("TikTok is asking for a captcha. Open Login in the app to solve it")
                "nochats" -> restart(NO_CHATS)
                "changed" -> repair(CHANGED)
                else -> restart(e)
            }
        }
    }

    /** TikTok's page is no longer the one Feener knows. A newer Feener may know it, so the user hears about one now and not only at the next daily look. */
    private fun repair(reason: String) {
        val mine = generation
        thread {
            val update = runCatching { Updater.check() }.getOrNull()
            main.post {
                if (mine != generation) return@post
                if (update != null) {
                    store.prefs.edit().remove("update_checked").apply()   // so that the app offers it as soon as it is opened
                    alert(1004, "Feener ${update.version} is here", "It may fix what TikTok changed.")
                }
                finish(reason)
            }
        }
    }

    private fun streak(new: Streak) {
        val now = System.currentTimeMillis()
        val old = store.streaks().find { it.chat == new.chat }
        val s = store.saveStreak(new, now)
        found++
        changed()
        val friend = store.friends().find { it.chat == s.chat } ?: return
        log("${friend.label}: ${s.words}" + if (s.ended) " ended" else "")
        // TikTok never confirmed today's message, but the chat has it, so nobody needs to go and check. A page that sent it
        // itself may only believe so, hence not in the same run.
        if (friend.failuresInARow > 0 && Dates.day(friend.lastSent) == Dates.day(now) && friend.label !in failed && s.hasMine(now)) {
            store.changeFriend(friend.id) { successes++; failuresInARow = 0 }
            log("${friend.label}: arrived after all")
        }
        // Announced once, however often it is read before the time to restore it runs out.
        if (s.canRestore(now) && !(old != null && old.ended && old.till == s.till))
            alert(s.chat.hashCode(), "Your ${s.words} with ${friend.label} ended", "You can restore it in TikTok until ${clock(s.till)}.")
    }

    private fun clock(ms: Long): String = android.text.format.DateFormat.getTimeFormat(this).format(Date(ms))

    /** What the evening check is for: Feener cannot write for the other person, but the user can still nudge them. */
    private fun remind() {
        val now = System.currentTimeMillis()
        val friends = store.friends().associateBy { it.chat }
        val open = store.streaks().filter { it.chat in friends && it.alive(now) && !it.ended }.sortedByDescending { it.n ?: 0 }
        val them = open.filter { it.waitsForThem(now) }
        val me = open.filter { it.waitsForMe(now) && !friends[it.chat]!!.enabled }   // a failed message to the others was already reported
        val names = { l: List<Streak> -> l.take(6).joinToString { friends[it.chat]!!.label + if (it.n == null) "" else " (${it.label})" } + if (l.size > 6) " and ${l.size - 6} more" else "" }
        val text = listOfNotNull(if (them.isEmpty()) null else names(them), if (me.isEmpty()) null else "You have not written to ${names(me)}").joinToString("\n")
        if (text.isEmpty()) return
        alert(1003, if (them.isEmpty()) "Some streaks still need you today" else if (them.size == 1) "One friend has not written back today" else "${them.size} friends have not written back today", text)
    }

    private fun alert(id: Int, title: String, text: String) =
        getSystemService(NotificationManager::class.java).notify(id, notification(this, REMINDER_CHANNEL, text).setContentTitle(title).setAutoCancel(true).build())

    private fun result(key: String, status: String, error: String) {
        val friend = pending.remove(key) ?: return
        val now = System.currentTimeMillis()
        if (status == "quiet") { total--; return log("${friend.label}: someone already wrote today") }
        if (status == "sent" || status == "dry") {
            sent++
            if (status == "sent") store.changeFriend(key, friend.chat) { successes++; failuresInARow = 0; lastSent = now }
            log("${friend.label}: $status $error")
        } else {
            failed += friend.label; why += plain(error)
            // An unconfirmed message may have arrived, so it is reported but never sent again automatically.
            if (status != "unconfirmed") retryUseful = true
            store.changeFriend(key, friend.chat) {
                failures++; failuresInARow++; lastError = plain(error)
                if (status == "unconfirmed") lastSent = now
                if (status == "notfound" && store.autoDisable && failuresInARow >= 3) { enabled = false; disabled += label }
            }
            log("${friend.label}: $error")
        }
        done = total - pending.size
        if (pending.isEmpty()) queue = emptyList()
        lastResult = now
        foreground("$done of $total done")
    }

    /** A dead page gets one fresh start for the friends that are left. */
    private fun restart(reason: String) {
        log(reason)
        sending?.let { sending = null; result(it, "unconfirmed", "Page closed while sending") }
        closePage()
        // Everyone got their message and only the look at the streaks is missing: that waits for the next run.
        if (pending.isEmpty() && (mode == SEND || scanned)) return finish("")
        if (stopping) return finish(STOPPED)
        if (restarts++ > 0) return if (reason == NO_CHATS) repair(reason) else finish(reason)
        main.postDelayed({ if (running) open() }, 3000)
    }

    private fun closePage() {
        generation++
        main.removeCallbacks(silence)
        web?.run { stopLoading(); destroy() }
        web = null
    }

    /** Ends a job early. Once everybody has their message only the look at the streaks is missing, and that does not spoil a good run. */
    private fun cut(reason: String) = finish(if (mode == SEND && pending.isEmpty()) "" else reason)

    private fun finish(error: String) {
        if (!running) return
        sending?.let { sending = null; result(it, "unconfirmed", "Stopped while sending") }
        closePage()
        main.removeCallbacksAndMessages(null)
        val now = System.currentTimeMillis()
        val stopped = error == STOPPED
        if (error == LOGIN) store.loggedIn = false
        if (pending.isNotEmpty() && !stopped) {
            retryUseful = true
            pending.values.forEach { failed += it.label; why += plain(error) }
            store.changeFriends { l -> l.forEach { if (it.id in pending) it.lastError = plain(error) } }
        }
        problem = if (stopped) "" else error.ifEmpty { if (picked) why.lastOrNull().orEmpty() else "" }
        if (mode != SEND || picked) return finishExtra(error, stopped, now)
        // Reading the streaks afterwards is not part of how long sending took.
        val run = Run(started, (if (lastResult > 0) lastResult else now) - started, sent, total, error, failed.toList(), why.toList())
        if (total > 0 || error.isNotEmpty()) store.addRun(run)
        store.lastRun = now   // always, or an empty run would be rescheduled every minute

        var note = ""
        store.retryAt = 0
        if (store.scheduled) {
            if (retryUseful && store.countRetry().also { note = " Retry $it of ${Schedule.MAX_RETRIES_PER_DAY} in 1 hour." } <= Schedule.MAX_RETRIES_PER_DAY) {
                store.retryAt = now + Schedule.HOUR
                if (error == OFFLINE) Alarms.retryWhenOnline(this)
            } else {
                note = ""
                if (run.ok) store.resetRetries()
            }
            Alarms.setNext(this)
        }
        val text = when {
            total == 0 && error.isEmpty() -> "Everyone was already messaged"
            error.isNotEmpty() && sent == 0 -> "$error."
            else -> "$sent of $total sent" + (if (failed.isEmpty()) "" else ". Not sent: " + failed.take(5).joinToString() + if (failed.size > 5) " +${failed.size - 5}" else "")
        } + (if (disabled.isEmpty()) "" else " Turned off: ${disabled.joinToString()}.") + note
        log(text)
        if (BuildConfig.DRY_RUN) Log.i("FeenerBench", "impl=native ms=${run.durationMs} rx=${TrafficStats.getUidRxBytes(Process.myUid()) - rx} tx=${TrafficStats.getUidTxBytes(Process.myUid()) - tx} ok=$sent total=$total msg=$error")
        close(text)
    }

    /** The evening check, a search, or a message to hand-picked friends: none of these is the daily run, so its history and schedule stay as they are. */
    private fun finishExtra(error: String, stopped: Boolean, now: Long) {
        log(error.ifEmpty { "Finished" })
        store.settle()
        var again = false
        if (mode == CHECK) {
            // One more try while the evening is still young enough to do something about it.
            val retry = error.isNotEmpty() && !stopped && error != LOGIN && !second
            if (!retry) store.checked = now
            again = Alarms.setCheck(this) <= now + Schedule.HOUR && retry   // "Check now" long before the evening gets none, the evening check itself is still to come
            if (scanned) remind()
        }
        close(when {
            mode == FIND || stopped || again -> ""
            failed.isNotEmpty() -> "Not sent to ${failed.joinToString()}: ${why.last()}"
            picked -> if (sent > 0) "Sent" else error
            error.isNotEmpty() -> "I could not check your streaks. $error."
            else -> if (sent == 0) "" else if (sent == 1) "I wrote in a group that was silent today." else "I wrote in $sent groups that were silent today."
        })
    }

    private fun close(text: String) {
        // Kept on disk so a run that happened overnight can still be looked at, also after the app has taken a look by itself.
        if (!quiet) runCatching { logFile(this).writeText(lines.joinToString("\n")) }
        running = false
        queue = emptyList()
        changed()
        if (text.isNotEmpty()) getSystemService(NotificationManager::class.java).notify(1002, notification(this, STATUS_CHANNEL, text).setAutoCancel(true).build())
        missed?.let { Alarms.setAt(this, System.currentTimeMillis() + 5000, check = it == CHECK) }
        wake?.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { if (running) cut("Stopped by the system"); super.onDestroy() }

    /** Android 15+ limits data-sync services to 6 h a day and crashes the app if this is ignored. */
    override fun onTimeout(startId: Int, fgsType: Int) = cut("Stopped by the system")

    private fun foreground(text: String) {
        val n = notification(this, SERVICE_CHANNEL, text).setOngoing(true).setProgress(total, done, total == 0).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1001, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(1001, n)
        changed()
    }

    private fun log(line: String) {
        if (BuildConfig.DRY_RUN) Log.i("FeenerBench", line)
        if (lines.size >= 300) lines.removeFirst()
        lines.addLast(SimpleDateFormat("HH:mm:ss ", Locale.ROOT).format(Date()) + line)
        changed()
    }

    companion object {
        const val SEND = "send"
        const val CHECK = "check"
        const val FIND = "find"
        /** Hand-picked friends, outside the daily run. */
        const val ONE = "one"
        private const val STOP = "STOP_SERVICE"
        const val EARLY = "early"
        private const val ONLY = "only"
        private const val MODE = "mode"
        private const val QUIET = "quiet"
        private const val SCAN_MS = 240_000L
        private const val REMINDER_CHANNEL = "streak_reminders"
        private const val OFFLINE = "No internet connection"
        private const val LOGIN = "TikTok login required"
        private const val STOPPED = "Stopped by user"
        private const val NO_CHATS = "Chat list did not load"
        private const val CHANGED = "TikTok changed its page"
        private const val PACE_MS = 3000
        private const val SERVICE_CHANNEL = "streak_service_channel"
        private const val STATUS_CHANNEL = "streak_status_channel"

        var running = false; private set
        /** The app looks by itself. The screens stay as they are meanwhile. */
        var quiet = false; private set
        val busy get() = running && !quiet
        var done = 0; private set
        var total = 0; private set
        /** What the running job is, who gets a message now and who after that, how many streaks it has read, and what went wrong with the last job. */
        var job = SEND; private set
        var queue = emptyList<Friend>(); private set
        /** Whose message is on its way right now. */
        var sending: String? = null; private set
        /** "Stop" was tapped meanwhile: only the answer to that message is still awaited. */
        var stopping = false; private set
        var found = 0; private set
        var problem = ""; private set
        val lines = ArrayDeque<String>()
        /** The visible screen, told about every change so that nothing has to poll. */
        var listener: (() -> Unit)? = null
        private fun changed() { listener?.invoke() }

        fun logFile(c: Context) = File(c.filesDir, "last_run.log")

        /** The engine's reasons, in words for people. */
        fun plain(error: String) = when {
            error == OFFLINE -> "No internet at that time"
            error == LOGIN -> "TikTok logged you out"
            error == STOPPED -> "You stopped me"
            error == CHANGED -> CHANGED
            "Message box" in error || "Send button" in error -> "I could not write in this chat"
            "not found" in error -> "Not found in your chats"
            "rejected" in error -> "TikTok refused the message"
            "confirm" in error || "while sending" in error -> "Maybe sent, please check"
            "did not open" in error -> "The chat did not open"
            "captcha" in error -> "TikTok wants a captcha first"
            "Several chats" in error -> "Several groups have this name"
            else -> "TikTok did not answer in time"
        }

        /** [only] holds friend IDs and sends to them right away, even if they already got their message today. [early] does not wait for the daily run. */
        fun start(c: Context, mode: String = SEND, only: List<String>? = null, early: Boolean = false, quiet: Boolean = false) {
            val i = Intent(c, StreakService::class.java).putExtra(MODE, mode).putExtra(EARLY, early).putExtra(QUIET, quiet).apply { only?.let { putExtra(ONLY, it.toTypedArray()) } }
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        fun stop(c: Context) { c.startService(Intent(c, StreakService::class.java).setAction(STOP)) }

        fun channels(c: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            c.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
                NotificationChannel(SERVICE_CHANNEL, "Streak Service", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
                NotificationChannel(STATUS_CHANNEL, "Streak Status", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(REMINDER_CHANNEL, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply { description = "Friends who have not written back, and streaks you can still restore" },
            ))
        }

        @Suppress("DEPRECATION")
        private fun notification(c: Context, channel: String, text: String) =
            (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(c, channel) else Notification.Builder(c))
                .setContentTitle("Feener").setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setSmallIcon(R.drawable.ic_notification).setColor(Palette.FLAME)
                .setContentIntent(PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE))

        private val BUILT_IN = listOf(
            "Streak", "streak", "streakk", "streaak", "streaakkk", "streaaak", "strk", "Strk", "s", "S", "streaks", "Streaks", "streakss",
            "streak lol", "yo streak", "yoo streak", "yoo streakk", "hey streak", "hii streak", "hi streak", "heyy streak", "streak hii",
            "streak hi", "streak yo", "streak yoo", "streakkk", "strek", "streek", "streeek", "streeeek", "yo", "yoo", "yooo", "hey", "hii",
            "heyy", "heyyy", "here", "heree", "strkeee", "streak rn", "quick streak", "streakk lol", "streak lmao", "lol streak",
            "streaaakk", "streakkk lol", "daily streak", "streak streak", "ayo streak",
        )
    }
}
