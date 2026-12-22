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

/** Runs one pass over the due friends, then stops. All state below is touched on the main thread only. */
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
    private var sending: String? = null
    private var pending = LinkedHashMap<String, Friend>()
    private var messages = emptyMap<String, String>()
    private val failed = mutableListOf<String>()
    private val disabled = mutableListOf<String>()
    private var retryUseful = false
    private var sent = 0
    private var total = 0
    private val silence = Runnable { restart("TikTok stopped responding") }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        store = Store(this)
        channels(this)
        foreground("Preparing…")
        if (intent?.action == STOP) {
            if (running) finish("Stopped by user") else stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_STICKY
        running = true
        started = System.currentTimeMillis()
        lines.clear()
        done = 0
        begin(intent?.getStringArrayExtra(ONLY)?.toSet())
        // Restarted after a kill: friends already messaged are no longer due, so the run simply continues.
        return START_STICKY
    }

    private fun begin(only: Set<String>?) {
        val all = store.friends().filter { it.enabled && it.target.isNotBlank() }
        val due = if (only != null) all.filter { it.target in only } else store.due()
        skipped = if (only != null) 0 else all.size - due.size
        val ordered = when (store.priority) {
            "friends" -> due.sortedBy { it.group }
            "groups" -> due.sortedByDescending { it.group }
            else -> due
        }
        ordered.associateByTo(pending) { it.id }
        total = pending.size
        val pool = if (store.randomize) BUILT_IN.shuffled() else listOf(store.message)
        messages = ordered.withIndex().associate { (i, f) -> f.id to pool[i % pool.size] }
        log("$total to message, $skipped already done")

        if (total == 0) return finish(if (all.isEmpty()) "No friends configured" else "")
        if (!TikTokWeb.checkLogin(this)) return finish(LOGIN)
        if (!Alarms.online(this)) return finish(OFFLINE)

        val limit = 5 * 60_000L + total * 20_000L
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Feener::Streak").apply { setReferenceCounted(false); acquire(limit + 60_000) }
        main.postDelayed({ finish("Run took too long") }, limit)
        rx = TrafficStats.getUidRxBytes(Process.myUid()); tx = TrafficStats.getUidTxBytes(Process.myUid())
        open()
    }

    private fun open() {
        val mine = ++generation
        var injected = false
        heartbeat(60_000)
        web = TikTokWeb.create(this, background = true, onCrash = { if (mine == generation) restart("TikTok page crashed") }, onPage = { url ->
            if (mine != generation || injected) return@create
            if ("/login" in url) return@create finish(LOGIN)
            if ("/messages" in url) { injected = true; inject() }
        }).apply {
            // Must be attached before the page loads, or the page never sees it.
            addJavascriptInterface(object {
                @JavascriptInterface fun post(json: String) { main.post { if (mine == generation) receive(JSONObject(json)) } }
            }, "StreakApp")
            loadUrl(TikTokWeb.MESSAGES)
        }
    }

    private fun inject() {
        val job = JSONObject()
            .put("targets", JSONArray(pending.values.map { JSONObject().put("key", it.id).put("name", it.target).put("group", it.group).put("message", messages[it.id]) }))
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
            "learn" -> store.saveKnownChats(store.knownChats().put(m.text("id"), m.text("user")))
            "renamed" -> { log("Username changed to ${m.text("user")}"); store.changeFriend(m.text("key")) { username = m.text("user") } }
            "sending" -> sending = m.text("key")
            "result" -> { sending = null; result(m.text("key"), m.text("status"), m.text("error")) }
            "done" -> when (val e = m.text("error")) {
                "" -> finish("")
                "login" -> finish(LOGIN)
                "captcha" -> finish("TikTok is asking for a captcha. Open Login in the app to solve it")
                "nochats" -> restart("Chat list did not load")
                else -> restart(e)
            }
        }
    }

    private fun result(key: String, status: String, error: String) {
        val friend = pending.remove(key) ?: return
        val now = System.currentTimeMillis()
        if (status == "sent" || status == "dry") {
            sent++
            if (status == "sent") store.changeFriend(key) { successes++; failuresInARow = 0; lastSent = now }
            log("${friend.label}: $status $error")
        } else {
            failed += friend.target
            // An unconfirmed message may have arrived, so it is reported but never sent again automatically.
            if (status != "unconfirmed") retryUseful = true
            store.changeFriend(key) {
                failures++; failuresInARow++
                if (status == "unconfirmed") lastSent = now
                if (status == "notfound" && store.autoDisable && failuresInARow >= 3) { enabled = false; disabled += label }
            }
            log("${friend.label}: $error")
        }
        done = total - pending.size
        foreground("$done of $total done")
    }

    /** A dead page gets one fresh start for the friends that are left. */
    private fun restart(reason: String) {
        log(reason)
        sending?.let { sending = null; result(it, "unconfirmed", "Page closed while sending") }
        closePage()
        if (pending.isEmpty()) return finish("")
        if (restarts++ > 0) return finish(reason)
        main.postDelayed({ if (running) open() }, 3000)
    }

    private fun closePage() {
        generation++
        main.removeCallbacks(silence)
        web?.run { stopLoading(); destroy() }
        web = null
    }

    private fun finish(error: String) {
        if (!running) return
        sending?.let { sending = null; result(it, "unconfirmed", "Stopped while sending") }
        closePage()
        main.removeCallbacksAndMessages(null)
        val now = System.currentTimeMillis()
        val stopped = error == "Stopped by user"
        if (pending.isNotEmpty() && !stopped) { retryUseful = true; pending.values.forEach { failed += it.target } }
        val run = Run(started, now - started, sent, total, error, failed.toList())
        if (total > 0 || error.isNotEmpty()) store.addRun(run)
        store.lastRun = now   // always, or an empty run would be rescheduled every minute

        var note = ""
        if (error == LOGIN) store.loggedIn = false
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
        // Kept on disk so a run that happened overnight can still be looked at.
        runCatching { logFile(this).writeText(lines.joinToString("\n")) }
        running = false
        changed()
        getSystemService(NotificationManager::class.java).notify(1002, notification(this, STATUS_CHANNEL, text).setAutoCancel(true).build())
        wake?.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { if (running) finish("Stopped by the system"); super.onDestroy() }

    /** Android 15+ limits data-sync services to 6 h a day and crashes the app if this is ignored. */
    override fun onTimeout(startId: Int, fgsType: Int) = finish("Stopped by the system")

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
        private const val STOP = "STOP_SERVICE"
        private const val ONLY = "only"
        private const val OFFLINE = "No internet connection"
        private const val LOGIN = "TikTok login required"
        private const val PACE_MS = 3000
        private const val SERVICE_CHANNEL = "streak_service_channel"
        private const val STATUS_CHANNEL = "streak_status_channel"

        var running = false; private set
        var done = 0; private set
        val lines = ArrayDeque<String>()
        /** The visible screen, told about every change so that nothing has to poll. */
        var listener: (() -> Unit)? = null
        private fun changed() { listener?.invoke() }

        fun logFile(c: Context) = File(c.filesDir, "last_run.log")

        fun start(c: Context, only: List<String>? = null) {
            val i = Intent(c, StreakService::class.java).apply { only?.let { putExtra(ONLY, it.toTypedArray()) } }
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        fun stop(c: Context) { c.startService(Intent(c, StreakService::class.java).setAction(STOP)) }

        fun channels(c: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            c.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
                NotificationChannel(SERVICE_CHANNEL, "Streak Service", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
                NotificationChannel(STATUS_CHANNEL, "Streak Status", NotificationManager.IMPORTANCE_DEFAULT),
            ))
        }

        @Suppress("DEPRECATION")
        private fun notification(c: Context, channel: String, text: String) =
            (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(c, channel) else Notification.Builder(c))
                .setContentTitle("Feener").setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setSmallIcon(R.drawable.ic_notification)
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
