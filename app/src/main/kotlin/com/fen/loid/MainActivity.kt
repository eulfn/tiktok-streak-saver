package com.fen.loid

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.LayerDrawable
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import com.fen.loid.Flame.Mood
import com.fen.loid.Scene.Weather
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** All three tabs and the first start. A screen is rebuilt when its data changes; only the picture at the top moves on its own. */
class MainActivity : Activity() {
    /** What the little flame has to say. The first one that applies wins. */
    private enum class State(val mood: Mood, val weather: Weather) {
        RUN(Mood.RUN, Weather.CLEAR), START(Mood.WAIT, Weather.CLEAR), OUT(Mood.OUT, Weather.FOG), NOBODY(Mood.WAIT, Weather.CLEAR),
        BAD(Mood.BAD, Weather.RAIN), DONE(Mood.DONE, Weather.CLEAR), OFF(Mood.OFF, Weather.NIGHT), BLOCKED(Mood.BAD, Weather.CLOUDY), WAIT(Mood.WAIT, Weather.CLEAR)
    }

    private lateinit var store: Store
    private lateinit var root: FrameLayout
    private lateinit var page: LinearLayout
    private lateinit var body: FrameLayout
    private lateinit var foot: LinearLayout
    private lateinit var nav: LinearLayout
    private val big by lazy { Scene(this, Scene.Size.BIG) }
    private val small by lazy { Scene(this, Scene.Size.SMALL) }
    private val tall by lazy { Scene(this, Scene.Size.TALL) }
    private val main = Handler(Looper.getMainLooper())
    private var state = State.WAIT
    private var tab = HOME
    private var insetTop = 0      // not just "top": inside a layout block that would be the view's own position
    private var insetBottom = 0
    private var scroll: ScrollView? = null
    private var sheet: Sheet? = null
    private var wasRunning = false
    private var wasLooking = false
    private var shownAt = 0L
    // Changed in place while something is running
    private var headline: TextView? = null
    private var detail: TextView? = null
    private var bar: ClipDrawable? = null
    private var ring: Day? = null
    private var nextUp: String? = null
    private var flying: String? = null
    private val refresh = Runnable {
        if (StreakService.busy != wasRunning) finished() else if (wasRunning) progress() else if (wasLooking && !StreakService.running) reload()
        wasLooking = StreakService.running
    }
    private val minute = object : BroadcastReceiver() {
        private var last = -1
        /** The colours change four times a day, and the calendar at midnight. */
        override fun onReceive(c: Context, i: Intent) { val now = Palette.part(hour()) + 10 * Dates.day(System.currentTimeMillis()); if (last != -1 && last != now && sheet == null) reload(); last = now }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        store = Store(this)
        tab = saved?.getInt("tab") ?: HOME
        StreakService.channels(this)
        body = FrameLayout(this)
        foot = column { setPadding(dp(16), dp(10), dp(16), dp(6)) }
        nav = row { setPadding(dp(16), 0, dp(16), 0) }
        page = column { addView(body, LinearLayout.LayoutParams(FILL, 0, 1f)); addFull(foot); addFull(nav) }
        root = FrameLayout(this).apply { addView(page, FILL, FILL) }
        root.setOnApplyWindowInsetsListener { _, insets ->
            val (t, b) = if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()).let { page.setPadding(it.left, 0, it.right, it.bottom); it.top to it.bottom }
            else @Suppress("DEPRECATION") { page.setPadding(insets.systemWindowInsetLeft, 0, insets.systemWindowInsetRight, insets.systemWindowInsetBottom); insets.systemWindowInsetTop to insets.systemWindowInsetBottom }
            if (t != insetTop || b != insetBottom) { insetTop = t; insetBottom = b; listOf(big, small, tall).forEach { it.inset = t }; main.post { show(tab, keep = true) } }
            insets
        }
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        else @Suppress("DEPRECATION") run { window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN }
        setContentView(root)
        thread { store.dropBurstData(); Updater.deleteOldDownloads(this); store.friends().forEach { Faces.of(this, it.chat) } }   // decoded before the list needs them
        checkForUpdate(quiet = true)
        if (saved == null && !starting()) askToNotify()
    }

    override fun onStart() {
        super.onStart()
        if (store.scheduled && !StreakService.busy) Alarms.setNext(this)   // a force stop wipes alarms
        StreakService.listener = { main.removeCallbacks(refresh); main.post(refresh) }
        registerReceiver(minute, IntentFilter(Intent.ACTION_TIME_TICK))
        show(tab, keep = scroll != null)
        main.postDelayed(peek, 1000)   // starting TikTok's page holds up the screen, which must be complete by then
    }

    /** Who has not written back is only as true as the last look, so opening the app takes a new one, unless every streak is safe for today anyway. */
    private val peek = Runnable {
        val now = System.currentTimeMillis()
        val every = if (getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) Schedule.HOUR else LOOK_EVERY   // a look costs about 1 MB
        if (starting() || !store.loggedIn || StreakService.running || now - looked in 0 until every || !Alarms.online(this)) return@Runnable
        // Without the pictures, everybody who updates would see none until the next run
        if (!Faces.never(this) && (now - store.streaksSeen in 0 until every || store.streaks().none { it.alive(now) && !it.keptToday(now) })) return@Runnable
        looked = now
        runCatching { StreakService.start(this, StreakService.FIND, quiet = true) }
    }

    override fun onStop() {
        StreakService.listener = null; main.removeCallbacks(refresh); main.removeCallbacks(peek); unregisterReceiver(minute)
        if (tab == FRIENDS && !isChangingConfigurations) store.fresh = emptySet()
        super.onStop()
    }
    override fun onDestroy() { sheet?.dismiss(); super.onDestroy() }
    override fun onSaveInstanceState(out: Bundle) { out.putInt("tab", tab); super.onSaveInstanceState(out) }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) = reload()
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = if (tab != HOME) show(HOME) else @Suppress("DEPRECATION") super.onBackPressed()

    // ── Frame ──
    private fun hour() = Calendar.getInstance().run { get(Calendar.HOUR_OF_DAY) + get(Calendar.MINUTE) / 60f }
    private fun reload() = show(tab, keep = true)

    private fun show(index: Int, keep: Boolean = false) {
        val y = if (keep) scroll?.scrollY ?: 0 else 0
        if (tab == FRIENDS && index != FRIENDS) store.fresh = emptySet()
        look = Palette.at(hour(), isDark())
        state = state()
        val start = starting()
        tab = if (start) HOME else index
        wasRunning = StreakService.busy
        wasLooking = StreakService.running
        shownAt = SystemClock.uptimeMillis()
        headline = null; detail = null; bar = null; ring = null; scroll = null
        body.removeAllViews(); foot.removeAllViews(); nav.removeAllViews()
        root.setBackgroundColor(look.ground)
        when { start -> start(); tab == HOME -> home(enter = !keep); tab == FRIENDS -> friends(); else -> settings() }
        foot.visibility = if (foot.childCount > 0) View.VISIBLE else View.GONE
        nav.visibility = if (start) View.GONE else View.VISIBLE
        val scene = if (start) tall else if (tab == HOME) big else small
        val fresh = store.fresh.size
        listOf(Triple("Home", R.drawable.i_house, R.drawable.i_house_fill), Triple("Friends", R.drawable.i_users, R.drawable.i_users_fill), Triple("Settings", R.drawable.i_gear_six, R.drawable.i_gear_six_fill)).forEachIndexed { i, (name, line, full) ->
            val on = i == tab; val color = if (on) look.ink else look.muted
            nav.addWide(column {
                gravity = Gravity.CENTER; minimumHeight = dp(56); isSelected = on; background = touchable(0, 16)
                addView(FrameLayout(context).apply {
                    addView(icon(if (on) full else line, 24, color), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
                    if (i == FRIENDS && fresh > 0 && !on) addView(View(context).apply { background = rounded(look.error, 5) }, FrameLayout.LayoutParams(dp(9), dp(9), Gravity.END or Gravity.TOP))
                }, LinearLayout.LayoutParams(dp(32), dp(24)))
                addView(text(name, 14, color, if (on) 800 else 600).apply { gravity = Gravity.CENTER })
                if (i == FRIENDS && fresh > 0) contentDescription = "Friends, $fresh new"
                asButton { if (!on) show(i) }
            })
        }
        systemBars(scene.clockColor())
        if (y > 0) scroll?.run { post { scrollTo(0, y) } }
    }

    private fun systemBars(clock: Int) {
        val darkIcons = Palette.light(clock) < .5
        if (Build.VERSION.SDK_INT >= 30) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance((if (darkIcons) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0) or if (look.dark) 0 else WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS, mask)
        } else @Suppress("DEPRECATION") run {
            val light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility and light.inv() or if (darkIcons) light else 0
        }
        if (Build.VERSION.SDK_INT < 35) @Suppress("DEPRECATION") run {
            // Before Android 8 the buttons are always white.
            window.navigationBarColor = if (Build.VERSION.SDK_INT < 26 && !look.dark) 0xFF000000.toInt() else look.ground
            if (Build.VERSION.SDK_INT in 26..29) window.decorView.systemUiVisibility = window.decorView.systemUiVisibility.let { val f = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR; if (look.dark) it and f.inv() else it or f }
        }
    }

    private fun open(build: LinearLayout.(Sheet) -> Unit) {
        sheet?.dismiss()
        sheet = Sheet(this, build).apply { setOnDismissListener { if (sheet === this) sheet = null }; show() }
    }
    private fun tell(title: String, message: String) = open { s -> heading(title, message); addFull(go("OK") { s.dismiss() }, 4) }
    private fun ask(title: String, message: String, yes: String, danger: Boolean = false, action: () -> Unit) = open { s ->
        heading(title, message)
        addFull(go(yes, if (danger) Kind.DANGER else Kind.MAIN) { s.dismiss(); action() }, 4)
        addFull(go("Cancel", Kind.QUIET) { s.dismiss() })
    }
    private fun LinearLayout.heading(title: String, message: String = "") = addFull(column(4) {
        setPadding(dp(4), 0, dp(4), 0); addFull(title(title, 20)); if (message.isNotEmpty()) addFull(muted(message, 16))
    })

    // ── Words ──
    private fun clock(ms: Long): String = DateFormat.getTimeFormat(this).format(Date(ms))
    private fun clock(h: Int, m: Int) = clock(Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m) }.timeInMillis)
    private fun day(ms: Long) = when (Dates.day(ms) - Dates.day(System.currentTimeMillis())) { 0 -> "today"; 1 -> "tomorrow"; -1 -> "yesterday"; in 2..6 -> "on " + format("EEEE", ms); else -> "on " + format("d MMMM", ms) }
    private fun format(pattern: String, ms: Long) = SimpleDateFormat(pattern, Locale.ENGLISH).format(Date(ms))
    private fun friends(n: Int) = if (n == 1) "1 friend" else "$n friends"
    private fun names(l: List<String>) = if (l.size < 2) l.firstOrNull().orEmpty() else l.dropLast(1).joinToString() + " and " + l.last()
    private fun took(ms: Long) = if (ms < 60_000) "${ms / 1000} s" else "${ms / 60_000} min ${ms / 1000 % 60} s"

    // ── State ──
    private fun batteryLimits() = !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    private fun mayNotify() = Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    private fun askToNotify() { if (!mayNotify()) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0) }

    /** Nothing has ever been set up or sent. */
    private fun starting() = !store.prefs.contains("is_scheduled") && store.lastRun == 0L && store.runs().isEmpty()
    private fun lastToday() = store.runs().firstOrNull()?.takeIf { Dates.day(it.time) == Dates.day(System.currentTimeMillis()) }

    private fun state(): State {
        val on = store.friends().filter { it.enabled && it.reachable }
        val due = store.due(early = true); val last = lastToday()
        return when {
            StreakService.busy -> State.RUN
            starting() -> State.START
            !store.loggedIn -> State.OUT
            on.isEmpty() -> State.NOBODY
            last != null && !last.ok && (due.isNotEmpty() || last.failed.isNotEmpty()) -> State.BAD
            if (BuildConfig.DRY_RUN) last?.ok == true else due.isEmpty() && store.daily().isNotEmpty() -> State.DONE
            !store.scheduled -> State.OFF
            (batteryLimits() || !Alarms.canBeExact(this)) && !store.prefs.getBoolean("asked_battery", false) -> State.BLOCKED
            else -> State.WAIT
        }
    }

    // ── Home ──
    private fun home(enter: Boolean) {
        // Fewer weeks on a short screen, so that everything fits without scrolling.
        val room = resources.displayMetrics.heightPixels - insetTop - insetBottom
        val note = notice()
        val free = room / resources.displayMetrics.density - 498 - (if (note == null) 0 else 68) - (if (state == State.OFF && store.due(early = true).isNotEmpty()) 66 else 0)
        val tight = free < 44
        val weeks = (free / 44).toInt().coerceIn(1, 5)
        val content = column {
            gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(16), insetTop + dp(172), dp(16), 0)
            addFull(title("").apply { gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM; minHeight = dp(if (tight) 40 else 64) }.also { headline = it })
            if (state == State.WAIT) addView(row(8) {
                fun pill(id: Int, label: String, what: String, onClick: () -> Unit) = addView(row(8) {
                    minimumHeight = dp(48); setPadding(dp(16), 0, dp(16), 0); background = touchable(look.card, 16); contentDescription = "$what: $label"
                    addView(icon(id, 20, look.main)); addView(text(label, weight = 700).oneLine().apply { maxWidth = dp(150) })
                    asButton(onClick)
                })
                pill(R.drawable.i_chat_circle, if (store.randomize) "Surprise" else "“${store.message}”", "Message", ::messageSheet)
                pill(R.drawable.i_clock, clock(store.nextRun()), "Time", ::timeSheet)
            }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(8) })
            else addFull(muted("", 16).apply { gravity = Gravity.CENTER_HORIZONTAL; minHeight = dp(if (tight) 28 else 56); setPadding(dp(12), dp(6), dp(12), 0); breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED }.also { detail = it })
            addView(Space(context), LinearLayout.LayoutParams(1, 0, 1f))
            note?.let { (words, action) -> addFull(row(12) {
                minimumHeight = dp(56); setPadding(dp(16), dp(8), dp(16), dp(8)); background = touchable(look.card, 18)
                addView(icon(R.drawable.i_fire_fill, 22, Palette.FLAME)); addWide(text(words, 14, weight = 700)); addView(icon(R.drawable.i_caret_right, 16, look.muted))
                asButton(action)
            }, 12) }
            addFull(calendar(weeks, enter), 14)
            addView(Space(context), LinearLayout.LayoutParams(1, 0, 1f))
        }
        (big.parent as? ViewGroup)?.removeView(big)
        scroll = ScrollView(this).apply {
            isFillViewport = true; isVerticalScrollBarEnabled = false
            addView(FrameLayout(context).apply { addView(big, FrameLayout.LayoutParams(FILL, WRAP)); addView(content, FrameLayout.LayoutParams(FILL, FILL)) })
        }
        body.addView(scroll)
        say(big)
    }

    /** Fills in the headline, the line below it and the button. */
    private fun say(scene: Scene) {
        val due = store.due(early = true); val next = store.nextRun(); val last = lastToday()
        fun words(title: String, sub: String = "") { headline?.text = title; detail?.text = sub }
        scene.show(state.mood, state.weather)
        when (state) {
            State.RUN -> {
                foot.addFull(go("Stop", Kind.QUIET) { if (SystemClock.uptimeMillis() - shownAt > 700) StreakService.stop(this) }.apply {   // not by a double tap on "Send now"
                    bar = ClipDrawable(rounded(look.soft, 18), Gravity.START, ClipDrawable.HORIZONTAL)
                    background = LayerDrawable(arrayOf(rounded(look.line, 18), bar))
                })
                nextUp = null; flying = null
                progress()
            }
            State.OUT -> { words("TikTok logged you out", "Nothing is sent until you log in again."); foot.addFull(go("Log in to TikTok", onClick = ::logIn)) }
            State.NOBODY -> { words("Who should I write to?", "Switch on who gets a message every day."); foot.addFull(go("Choose friends") { show(FRIENDS) }) }
            State.BAD -> {
                val missing = due.filter { f -> last!!.failed.any { it == f.label || it == f.target } }.ifEmpty { due }
                if (missing.isEmpty()) {
                    words("Please check ${if (last!!.failed.size < 3) names(last.failed) else friends(last.failed.size)}", last.why.lastOrNull().orEmpty())
                    foot.addFull(go("See who got it", Kind.QUIET) { daySheet(Dates.day(System.currentTimeMillis())) })
                } else {
                    val why = last!!.error.takeIf { it.isNotEmpty() }?.let { StreakService.plain(it) + ". " }.orEmpty()
                    words((if (missing.size < 3) names(missing.map { it.label }) else friends(missing.size)) + (if (missing.size == 1) " is" else " are") + " still missing",
                        why + if (store.retryAt > System.currentTimeMillis()) "I will try again at ${clock(store.retryAt)}." else if (store.scheduled) "My next try is ${day(next)} at ${clock(next)}." else "")
                    foot.addFull(go(if (missing.size == 1) "Try again" else "Try ${missing.size} again") { StreakService.start(this, early = true) })
                }
            }
            State.DONE -> {
                words("Everyone got it!", if (store.scheduled) "See you ${day(next)} at ${clock(next)}" else "Daily sending is off, so tomorrow it’s your turn.")
                foot.addFull(go("See who got it", Kind.QUIET) { daySheet(Dates.day(System.currentTimeMillis())) })
            }
            State.OFF -> {
                words("I’m taking a break", "Daily sending is off, so nobody gets a message.")
                foot.addFull(go("Turn it back on") { schedule(true) })
                if (due.isNotEmpty()) foot.addFull(go("Send once now", Kind.QUIET) { StreakService.start(this, early = true) }, 10)
            }
            State.BLOCKED -> { words("Your phone may stop me", "Battery saving can delay your messages."); foot.addFull(go("Let me run", onClick = ::allowRunning)) }
            State.WAIT -> if (due.isEmpty()) {   // only groups are switched on, and those wait for the evening
                words("Groups are checked tonight"); foot.addFull(go("Check now") { StreakService.start(this, StreakService.CHECK) })
            } else { words("${friends(due.size)} ${if (due.size == 1) "gets" else "get"} this ${day(next)}"); foot.addFull(go("Send now") { StreakService.start(this, early = true) }) }
            State.START -> {}
        }
    }

    private fun progress() {
        val scene = if (starting()) tall else big
        val all = StreakService.total; val done = StreakService.done; val queue = StreakService.queue
        val looking = (StreakService.job == StreakService.FIND || StreakService.job == StreakService.CHECK) && queue.isEmpty()
        val now = queue.firstOrNull(); val flies = StreakService.sending; val sent = all > 0 && done == all
        headline?.text = if (StreakService.stopping) "Stopping…" else if (looking) "Looking at your chats…" else if (sent) "All sent!" else if (now == null) "Opening TikTok…" else "${now.label} is next"
        detail?.text = if (StreakService.stopping) "One message is still on its way." else if (looking) if (StreakService.found == 0) "This takes a moment." else "${StreakService.found} streaks so far" else if (sent) "Now I’m looking at your streaks." else "$done of $all sent"
        // The day may have started with an earlier run in which only some got their message.
        if (StreakService.job == StreakService.SEND && all > 0) ring?.run { val day = maxOf(all, Run.byDay(store.runs())[Dates.day(System.currentTimeMillis())]?.second ?: 0); part = (day - all + done).toFloat() / day }
        bar?.level = if (all == 0) 0 else 10_000 * done / all
        scene.show(Mood.RUN, Weather.CLEAR, grow = if (all == 0) 1f else .94f + .1f * done / all, queue = queue.map { Avatar(this, it) }, next = now != null && nextUp != now.id, flies = flies != null && flying != flies)
        nextUp = now?.id; flying = flies
    }

    private fun finished() {
        val sent = StreakService.job == StreakService.SEND
        reload()
        if (wasRunning) return
        if (sent && state == State.DONE && motion() && tab == HOME) {
            var view: View? = null
            view = Confetti(this, look) { root.removeView(view) }
            root.addView(view, FILL, FILL)
        } else if (!sent && StreakService.problem.isNotEmpty() && sheet == null) tell(if (StreakService.job == StreakService.ONE) "That message did not go out" else "I could not look at your chats", StreakService.plain(StreakService.problem) + ".")
    }

    /** The one thing worth knowing right now, and what a tap on it does. */
    private fun notice(): Pair<String, () -> Unit>? {
        val now = System.currentTimeMillis()
        val by = store.friends().associateBy { it.chat }
        val all = store.streaks().filter { it.alive(now) && it.chat in by }.sortedByDescending { it.n ?: 0 }
        all.find { it.canRestore(now) }?.let { s -> return "Your ${s.words} with ${by[s.chat]!!.label} ended. You can restore it until ${clock(s.till)}." to { friendSheet(by[s.chat]!!.id) } }
        store.fresh.size.let { if (it > 0 && state != State.RUN) return (if (it == 1) "I found a new streak" else "I found $it new streaks") to { show(FRIENDS) } }
        val waiting = all.filter { it.owed != null }
        if (waiting.isEmpty()) return null
        return (if (waiting.size > 3) "${waiting.size} friends have" else names(waiting.map { by[it.chat]!!.label }) + if (waiting.size == 1) " has" else " have") +
            " not written back" + (if (waiting.all { it.owed == Dates.day(now) }) " today" else "") to { show(FRIENDS) }
    }

    private fun calendar(weeks: Int, enter: Boolean) = column {
        val runs = Run.byDay(store.runs()); val now = System.currentTimeMillis(); val today = Dates.day(now)
        val first = runs.keys.minOrNull() ?: today
        val c = Calendar.getInstance(); val week = c.firstDayOfWeek
        val start = today - (c.get(Calendar.DAY_OF_WEEK) - week + 7) % 7 - 7 * (weeks - 1)
        val dayOf = { d: Int -> now + (d - today) * Dates.DAY }
        val good = { d: Int -> runs[d]?.first?.ok == true }
        val clean = store.cleanDays(now)
        addFull(row(6) {
            setPadding(dp(6), 0, dp(6), 0)
            if (runs.isEmpty()) addView(muted("Every day I send shows up here", 16).apply { minHeight = dp(34) })
            else { addView(title("$clean")); addView(muted(if (clean == 1) "day without a miss" else "days without a miss", 16)) }
        })
        addFull(row { for (i in 0 until 7) addWide(muted(format("EEEEE", dayOf(start + i))).apply { gravity = Gravity.CENTER; minHeight = dp(24); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }) }, 4)
        val cells = mutableListOf<Day>()
        for (w in 0 until weeks) addView(row {
            for (i in 0 until 7) {
                val d = start + w * 7 + i; val (run, total) = runs[d] ?: (null to 0)
                val done = if (run == null) 0f else (total - run.failed.size).coerceAtLeast(0).toFloat() / total.coerceAtLeast(1)
                addView(Day(context, format("d", dayOf(d)), good(d), good(d) && i > 0 && good(d - 1), good(d) && i < 6 && good(d + 1), d == today, if (d > today || d < first) null else done, d == today && state == State.BAD).apply {
                    if (d in first..today) {
                        contentDescription = "${dayName(d)}, " + if (run == null) "nothing sent" else if (run.ok) "everyone got it" else "${total - run.failed.size} of $total sent"
                        asButton { daySheet(d) }
                    } else importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    cells += this; if (d == today) ring = this
                }, LinearLayout.LayoutParams(0, FILL, 1f))
            }
        }, LinearLayout.LayoutParams(FILL, dp(44)))
        if (enter && motion()) ValueAnimator.ofFloat(0f, 950f).setDuration(950).apply {
            interpolator = null
            val ease = DecelerateInterpolator(2f)
            addUpdateListener { a -> cells.forEachIndexed { n, cell -> cell.grow = ease.getInterpolation((((a.animatedValue as Float) - (n % 7 + n / 7 * 3) * 32) / 300f).coerceIn(0f, 1f)) } }
            cells.forEach { it.grow = 0f }; start()
        }
    }

    private fun dayName(d: Int): String { val now = System.currentTimeMillis(); return when (val n = Dates.day(now) - d) { 0 -> "Today"; 1 -> "Yesterday"; else -> format("EEEE, d MMMM", now - n * Dates.DAY) } }

    private fun daySheet(d: Int) = open { s ->
        val today = d == Dates.day(System.currentTimeMillis())
        val all = store.friends(); val runs = store.runs().filter { Dates.day(it.time) == d }
        val run = runs.maxByOrNull { it.time }; val total = runs.maxOfOrNull { it.total } ?: 0
        heading(dayName(d), when {
            run == null -> if (today && store.scheduled) "${friends(store.due(early = true).size)}, planned for ${clock(store.nextRun())}" else "Nothing was sent. Maybe your phone was off."
            run.ok && total == 0 -> "Everyone already had their message"
            run.ok -> (if (total == 1) "1 friend got it" else "All $total got it") + " at ${clock(run.time)}, in ${took(run.durationMs)}"
            else -> "${(total - run.failed.size).coerceAtLeast(0)} of ${friends(total)} got it"
        })
        run?.failed.orEmpty().forEachIndexed { i, name ->
            val f = all.find { it.label == name || it.target == name } ?: Friend(displayName = name)
            addFull(row(14) { minimumHeight = dp(56); setPadding(dp(4), 0, dp(4), 0); addView(face(f, 44)); addWide(column { addFull(text(name, weight = 800)); addFull(text(run!!.why.getOrNull(i) ?: StreakService.plain(run.error), 14, look.error)) }) })
        }
        // Only today's messages are remembered by name; older days keep just the count and the problems.
        val got = if (today) all.filter { it.lastSent > 0 && Dates.day(it.lastSent) == d && run?.failed?.contains(it.label) != true } else emptyList()
        if (got.isNotEmpty()) {
            if (!run?.failed.isNullOrEmpty()) addFull(muted("Got it").apply { setPadding(dp(4), 0, 0, 0) })
            addFull(Flow(context).apply { got.forEach { f -> addView(row(8) { background = rounded(look.card, 16); setPadding(dp(4), dp(4), dp(12), dp(4)); addView(face(f, 24)); addView(text(f.label, 14).oneLine()) }) } })
        }
        addFull(go("Close", Kind.QUIET) { s.dismiss() }, 4)
    }

    // ── First start ──
    private fun start() {
        val loggedIn = store.loggedIn; val all = store.friends(); val running = StreakService.busy
        val step = if (!loggedIn) 0 else if (all.none { it.enabled }) 1 else 2
        val content = column {
            gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(16), insetTop + dp(276), dp(16), 0)
            addFull(title("").apply { gravity = Gravity.CENTER_HORIZONTAL }.also { headline = it })
            addFull(muted("", 16).apply { gravity = Gravity.CENTER_HORIZONTAL; minHeight = dp(46); breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED }.also { detail = it }, 8)
            listOf("Log in to TikTok" to R.drawable.i_sign_in, "Choose your friends" to R.drawable.i_users, "Choose a time" to R.drawable.i_clock).forEachIndexed { i, (label, id) ->
                addFull(row(16) {
                    minimumHeight = dp(56); setPadding(dp(20), dp(8), dp(20), dp(8)); background = rounded(if (i == step) look.soft else look.card, 18)
                    addView(icon(if (i < step) R.drawable.i_check else id, 22, if (i < step) look.main else if (i == step) look.onSoft else look.muted))
                    addWide(text(label, color = if (i == step) look.onSoft else look.muted, weight = if (i == step) 800 else 600))
                    if (i < step) contentDescription = "$label, done"
                }, if (i == 0) 24 else 8)
            }
        }
        (tall.parent as? ViewGroup)?.removeView(tall)
        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(FrameLayout(context).apply { addView(tall, FrameLayout.LayoutParams(FILL, WRAP)); addView(content, FrameLayout.LayoutParams(FILL, WRAP)) }) }
        body.addView(scroll)
        fun words(title: String, sub: String) { headline?.text = title; detail?.text = sub }
        if (running) return say(tall)
        tall.show(if (step == 0) Mood.DONE else Mood.WAIT, Weather.CLEAR, grow = .72f + .14f * step)
        when {
            step == 0 -> { words("Hi! I help keep your streaks alive", "Every day I send your friends a message on TikTok, even when you forget."); foot.addFull(go("Log in to TikTok", onClick = ::logIn)) }
            step == 2 -> { words("Last one: when should I send?", "Same time every day. Your phone can stay locked."); foot.addFull(go("Choose a time", onClick = ::timeSheet)) }
            all.isNotEmpty() -> {
                words(if (all.size == 1) "I found a streak!" else "I found ${all.size} streaks!", "Nobody gets a message until you switch them on.")
                foot.addFull(go("Choose friends", onClick = ::pickSheet)); foot.addFull(go("Type a name instead", Kind.QUIET) { nameSheet(null) }, 10)
            }
            else -> {
                if (store.streaksSeen > 0) words("I found no streaks yet", "You can type who should get a message.") else words("Great! Who should I write to?", "I can look who you have a streak with. That sends nothing.")
                foot.addFull(go("Find my streaks", onClick = ::find)); foot.addFull(go("Type a name instead", Kind.QUIET) { nameSheet(null) }, 10)
            }
        }
    }

    private fun pickSheet() = open { s ->
        heading("Who gets a message every day?", "A group only gets one if nobody has written by the evening.")
        addFull(column { sorted(store.friends()).forEach { person(it) } })
        addFull(go("Done") { s.dismiss(); store.fresh = emptySet(); reload() }, 4)
    }

    /** Also brings back people who were removed from the list, because the user asked for it. */
    private fun find() { store.hidden = emptySet(); StreakService.start(this, StreakService.FIND) }

    // ── Friends ──
    private fun header(title: String, add: (() -> Unit)? = null) = FrameLayout(this).apply {
        (small.parent as? ViewGroup)?.removeView(small)
        addView(small, FrameLayout.LayoutParams(FILL, WRAP))
        small.show(state.mood, state.weather)
        addView(row {
            setPadding(dp(20), insetTop, dp(12), 0); minimumHeight = insetTop + dp(66)
            addWide(title(title, color = small.titleColor()))
            add?.let { addView(icon(R.drawable.i_plus, 48, look.ink).apply { setPadding(dp(12), dp(12), dp(12), dp(12)); background = touchable(look.ground, 16); contentDescription = "Add a friend"; asButton(it) }) }
        }, FrameLayout.LayoutParams(FILL, WRAP))
    }
    private fun list(build: LinearLayout.() -> Unit) = ScrollView(this).also { scroll = it }.apply { isVerticalScrollBarEnabled = false; addView(column { setPadding(dp(16), dp(8), dp(16), dp(16)); build() }) }
    private fun LinearLayout.section(name: String) = addFull(text(name, 14, look.muted, 800).apply { setPadding(dp(16), dp(20), dp(16), dp(8)); if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true })

    /** Longest streak first, and everyone who is switched off below. */
    private fun sorted(all: List<Friend>): List<Friend> { val n = store.streaks().associate { it.chat to if (it.ended) -1 else it.count ?: 0 }; return all.sortedWith(compareBy({ !it.enabled }, { -(n[it.chat] ?: -1) })) }

    private fun friends() {
        val all = sorted(store.friends()); val fresh = store.fresh; val running = StreakService.busy
        val (new, known) = all.partition { it.chat in fresh && it.chat.isNotEmpty() }
        val content = list {
            if (new.isNotEmpty()) {
                section("New streaks I found"); new.forEach { person(it) }
                val off = new.filter { !it.enabled && !it.group }
                if (off.size > 1) addFull(go("Switch on all ${off.size}", Kind.QUIET) { val ids = off.map { it.id }; store.changeFriends { l -> l.forEach { if (it.id in ids) it.enabled = true } }; reload() }, 8)
                if (known.isNotEmpty()) section("Your friends")
            }
            known.forEach { person(it) }
            if (all.isEmpty()) addFull(muted("Nobody here yet. I can look who you have a streak with, or you add someone with the plus.", 16).apply { setPadding(dp(4), dp(16), dp(4), dp(8)) })
            if (store.loggedIn) {
                addFull(go(if (!running) "Look for streaks" else if (StreakService.job == StreakService.FIND) "Looking… this takes a moment" else "Busy, please wait", Kind.QUIET) { find(); reload() }.apply { isEnabled = !running; alpha = if (running) .6f else 1f }, 20)
                if (store.streaksSeen > 0) addFull(muted("Last looked ${day(store.streaksSeen)} at ${clock(store.streaksSeen)}").apply { gravity = Gravity.CENTER_HORIZONTAL }, 8)
            }
        }
        body.addView(column { addFull(header("Friends") { nameSheet(null) }); addView(content, LinearLayout.LayoutParams(FILL, 0, 1f)) })
    }

    private fun face(f: Friend, size: Int, grey: Boolean = false) = ImageView(this).apply { setImageDrawable(Avatar(context, f, grey)); layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)) }

    private fun LinearLayout.person(f: Friend) = addFull(row {
        val now = System.currentTimeMillis(); val s = store.streaks().find { it.chat == f.chat && f.chat.isNotEmpty() && it.alive(now) }
        val face = ImageView(context); val name = text(f.label, weight = 800).oneLine(); val sub = muted("")
        fun paint() {
            face.setImageDrawable(Avatar(context, f, grey = !f.enabled)); name.setTextColor(if (f.enabled) look.ink else look.muted)
            val (words, bad) = status(f, s, now); sub.text = words; sub.setTextColor(if (bad) look.error else look.muted)
        }
        paint()
        addWide(row(14) {
            minimumHeight = dp(64); setPadding(0, dp(6), 0, dp(6)); background = touchable(0, 16)
            addView(face, LinearLayout.LayoutParams(dp(44), dp(44)))
            addWide(column {
                // The number stands right behind the name, as in TikTok. Laid out from the right, so that it is measured first and a long name gets the rest.
                addFull(row(8) { layoutDirection = View.LAYOUT_DIRECTION_RTL; gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL; s?.let { addView(count(it, 15).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }) }; addView(name) })
                addFull(sub)
            })
            asButton { friendSheet(f.id) }
        })
        addView(knob(f.enabled) { on -> f.enabled = on; switch(f.id, on); paint() }.apply { contentDescription = "Send to ${f.label} every day"; gravity = Gravity.END or Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(dp(64), dp(56)))
    })

    private fun count(s: Streak, size: Int) = row(3) {
        addView(icon(R.drawable.i_fire_fill, size, if (s.ended || s.waits(System.currentTimeMillis())) look.muted else Palette.FLAME)); if (s.label.isNotEmpty()) addView(text(s.label, size, weight = 800))
        contentDescription = if (s.label.isEmpty()) "Streak" else "${s.label} days"
    }

    private fun switch(id: String, on: Boolean) { store.changeFriend(id) { enabled = on; if (on) failuresInARow = 0 }; if (store.scheduled) Alarms.setNext(this) }

    /** One short line about a friend, and whether it is bad news. */
    private fun status(f: Friend, s: Streak?, now: Long): Pair<String, Boolean> {
        val owed = s?.owed
        return when {
            s != null && s.canRestore(now) -> "Ended. Restore it until ${clock(s.till)}" to true
            f.enabled && f.failuresInARow > 0 && f.lastError.isNotEmpty() -> f.lastError to true
            owed != null -> "Has not written back ${since(owed, now)}" to false
            f.group && s?.waits(now) == true -> "Nobody has written today" to false
            !f.enabled -> (if (s?.waitsForMe(now) == true) "You have not written today" else "Switched off") to false
            f.group && s?.keptToday(now) == true -> "Someone wrote today" to false
            f.lastSent > 0 -> "Sent ${day(f.lastSent)}, ${clock(f.lastSent)}" to false
            f.group && store.checksEvenings -> "If nobody writes by ${clock(store.eveningHour, store.eveningMinute)}" to false
            else -> "Not sent yet" to false
        }
    }

    private fun since(d: Int, now: Long) = if (d == Dates.day(now)) "today" else "since " + day(now - (Dates.day(now) - d) * Dates.DAY).removePrefix("on ")

    private fun friendSheet(id: String) { store.friends().find { it.id == id }?.let(::friendSheet) }
    private fun friendSheet(f: Friend) = open { s ->
        val id = f.id; val now = System.currentTimeMillis(); val streak = store.streaks().find { it.chat == f.chat && f.chat.isNotEmpty() && it.alive(now) }
        addFull(row(14) {
            setPadding(dp(4), 0, dp(4), 0); addView(face(f, 64))
            addWide(column { addFull(title(f.label, 20)); addFull(muted(if (f.group) "Group chat" else if (f.username.isEmpty()) "On TikTok" else "@${f.username}")) })
            streak?.let { addView(count(it, 24)) }
        })
        if (streak != null) {
            addFull(week(streak, now))
            val (words, bad) = when {
                streak.canRestore(now) -> "This streak ended. You can restore it in TikTok until ${clock(streak.till)}." to true
                Dates.day(streak.seen) != Dates.day(now) -> (streak.owed?.let { "${f.label} has not written back ${since(it, now)}. " }.orEmpty() + "I last looked ${day(streak.seen)} at ${clock(streak.seen)}.") to false
                streak.keptToday(now) -> "Safe for today." to false
                streak.group -> "Nobody has written today." to false
                streak.waitsForThem(now) -> "You wrote today. ${f.label} had not written back at ${clock(streak.seen)}." to false
                else -> "You had not written today at ${clock(streak.seen)}." to false
            }
            addFull(text(words, 14, if (bad) look.error else look.muted).apply { setPadding(dp(4), 0, dp(4), 0) })
        }
        addFull(group {
            addFull(flip(R.drawable.i_bell, "Send every day", f.enabled, if (f.group && store.checksEvenings) "Only if nobody has written by ${clock(store.eveningHour, store.eveningMinute)}" else "") { switch(id, it); reload() })
            if (store.loggedIn && !StreakService.busy) addFull(line(R.drawable.i_paper_plane_tilt, "Send to ${f.label} now", arrow = false) { s.dismiss(); StreakService.start(this@MainActivity, only = listOf(id)); show(HOME) })
            addFull(line(R.drawable.i_pencil_simple, "Change the name") { nameSheet(f) })
            addFull(line(R.drawable.i_trash, "Remove", arrow = false, danger = true) {
                ask("Remove ${f.label}?", "They will not get messages from me any more.", "Remove", danger = true) {
                    store.changeFriends { l -> l.removeAll { it.id == id } }; if (f.chat.isNotEmpty()) store.hidden += f.chat; reload()
                }
            })
        })
    }

    /** The last seven days of one streak: a check for each day that counted. */
    private fun week(s: Streak, now: Long) = row {
        val today = Dates.day(now); val kept = { d: Int -> (s.week[d] ?: 0).let { if (s.group) it > 0 else it == 3 } }
        for (d in today - 6..today) addWide(column(4) {
            val on = kept(d); val l = on && d > today - 6 && kept(d - 1); val r = on && d < today && kept(d + 1); val round = dp(17).toFloat()
            addView(FrameLayout(context).apply {
                if (on) background = android.graphics.drawable.GradientDrawable().apply { setColor(look.soft); val a = if (l) 0f else round; val b = if (r) 0f else round; cornerRadii = floatArrayOf(a, a, b, b, b, b, a, a) }
                if (on) addView(icon(R.drawable.i_check, 16, look.onSoft), FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER))
                else if (s.week[d] != null) addView(View(context).apply { background = rounded(0, 17).apply { setStroke(dp(3), look.line) } }, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
            }, LinearLayout.LayoutParams(FILL, dp(34)))
            addFull(muted(format("EE", now - (today - d) * Dates.DAY).take(2)).apply { gravity = Gravity.CENTER })
            contentDescription = dayName(d) + ": " + if (on) "counted" else when (s.week[d]) { null -> "not known"; 1 -> "only you wrote"; 2 -> "only they wrote"; else -> "nobody wrote" }
        })
    }

    /** Adds someone, or changes a name. A chat that was found is known by its ID, so then only the shown name matters. */
    private fun nameSheet(f: Friend?) {
        var group = f?.group ?: false
        open { s ->
            heading(if (f != null) "Change the name" else "Add a friend")
            if (f == null) addFull(choice(listOf("Friend", "Group chat"), if (group) 1 else 0) { group = it == 1; s.redo() })
            val found = f != null && f.chat.isNotEmpty()
            val user = if (group || found) null else labelled("TikTok name", field(f?.username?.let { "@$it" } ?: "@").apply { inputType = inputType or EditorInfo.TYPE_TEXT_VARIATION_URI })
            val name = labelled(if (group && !found) "Name of the group, exactly as in TikTok" else "Name you want to see", field(f?.displayName.orEmpty(), if (group || found) "" else "Optional"))
            val wrong = text("", 14, look.error).apply { visibility = View.GONE; setPadding(dp(4), 0, dp(4), 0); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
            addFull(wrong)
            addFull(go(if (f == null) "Add" else "Save") {
                val u = user?.text?.toString()?.trim()?.removePrefix("@")?.trim() ?: f?.username.orEmpty(); val n = name.text.toString().trim(); val key = if (group || found) n else u
                val problem = when {
                    key.isEmpty() -> if (group || found) "Please type a name." else "Please type the TikTok name."
                    !found && store.friends().any { it.id != f?.id && it.group == group && it.target.equals(key, true) } -> "$key is already on your list."
                    else -> ""
                }
                if (problem.isNotEmpty()) { wrong.text = problem; wrong.visibility = View.VISIBLE; return@go }
                store.changeFriends { l -> val old = l.find { it.id == f?.id }; if (old == null) l += Friend(username = u, displayName = n, group = group) else { old.username = u; old.displayName = n; old.failuresInARow = 0 } }
                if (store.scheduled) Alarms.setNext(this@MainActivity)
                s.dismiss(); reload()
            }, 4)
        }
    }

    // ── Message and time ──
    private fun messageSheet() = open { s ->
        heading("Your message")
        val text = labelled("Everyone gets this", field(store.message, max = 80))
        var random = store.randomize
        addFull(group { addFull(flip(R.drawable.i_shuffle, "Surprise me", random, "Each friend gets a different ready-made message") { random = it }) })
        addFull(go("Save") { text.text.toString().trim().let { if (it.isNotEmpty()) store.message = it }; store.randomize = random; s.dismiss(); reload() }, 4)
    }

    private fun timeSheet() {
        var fixed = store.fixedTime || !store.prefs.contains("use_fixed_time")
        open { s ->
            heading("When should I send?")
            addFull(choice(listOf("Same time", "Every ${store.intervalHours} hours"), if (fixed) 0 else 1) { fixed = it == 0; s.redo() })
            var pick: (() -> Pair<Int, Int>)? = null
            if (fixed) addFull(wheels(store.hour, store.minute) { pick = it })
            else addFull(muted("I send ${24 - store.intervalHours} hour${if (store.intervalHours == 23) "" else "s"} earlier each day, so a streak never waits a full day.", 16).apply { setPadding(dp(4), dp(8), dp(4), dp(8)) })
            addFull(go("Save") {
                pick?.invoke()?.let { (h, m) -> store.setTime(h, m) }
                store.fixedTime = fixed; s.dismiss(); schedule(true)
            }, 4)
        }
    }

    private fun wheels(h: Int, m: Int, ready: (() -> Pair<Int, Int>) -> Unit) = FrameLayout(this).apply {
        val hours = if (DateFormat.is24HourFormat(context)) Wheel(context, 24, h, "hours") else Wheel(context, 24, h, "hours") { "${(it + 11) % 12 + 1} ${if (it < 12) "AM" else "PM"}" }
        val minutes = Wheel(context, 60, m, "minutes")
        addView(View(context).apply { background = rounded(look.card, 16) }, FrameLayout.LayoutParams(FILL, dp(56), Gravity.CENTER).apply { marginStart = dp(32); marginEnd = dp(32) })
        addView(row(12) { addView(hours, dp(128), dp(240)); addView(minutes, dp(96), dp(240)) }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        ready { hours.value to minutes.value }
    }

    private fun schedule(on: Boolean) {
        store.scheduled = on
        if (on) { Alarms.setNext(this); askToNotify() } else Alarms.cancel(this)
        reload()
    }

    private fun allowRunning() {
        store.prefs.edit().putBoolean("asked_battery", true).apply()
        settingsPage(if (batteryLimits()) Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS else Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
    }
    private fun settingsPage(action: String) { runCatching { startActivity(Intent(action, Uri.parse("package:$packageName"))) } }

    // ── Settings ──
    private fun settings() {
        val content = list {
            addFull(group {
                addFull(row(14) {
                    minimumHeight = dp(64); setPadding(dp(16), dp(10), dp(16), dp(10)); background = touchable(look.card, 20)
                    addView(photo(44)); addWide(column { addFull(text(store.userName, weight = 800).oneLine()); addFull(text(if (store.loggedIn) "Logged in to TikTok" else "Not logged in", 14, if (store.loggedIn) look.muted else look.error)) })
                    addView(icon(R.drawable.i_caret_right, 16, look.muted)); asButton(::meSheet)
                })
            }, 8)
            val blocks = listOfNotNull(
                if (batteryLimits()) Triple("Let me run in the background", "Battery saving can delay your messages") { settingsPage(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) } else null,
                if (!Alarms.canBeExact(context)) Triple("Let me be on time", "Without this I may start late") { settingsPage(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM) } else null,
                if (!mayNotify()) Triple("Let me tell you things", "Or you won’t hear when a streak is in danger") { runCatching { startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) }; Unit } else null,
            )
            if (blocks.isNotEmpty()) { section("Needs your OK"); addFull(group { blocks.forEach { (t, d, go) -> addFull(line(R.drawable.i_battery_charging, t, detail = d, onClick = go)) } }) }
            section("Sending")
            addFull(group {
                addFull(flip(R.drawable.i_bell, "Send every day", store.scheduled, change = ::schedule))
                addFull(line(R.drawable.i_clock, "Time", if (store.fixedTime) clock(store.hour, store.minute) else "Every ${store.intervalHours} h", onClick = ::timeSheet))
                addFull(line(R.drawable.i_chat_circle, "Message", if (store.randomize) "Surprise" else store.message, onClick = ::messageSheet))
                addFull(line(R.drawable.i_sort_ascending, "Who goes first", ORDERS.firstOrNull { it.first == store.priority }?.second ?: ORDERS[0].second, onClick = ::orderSheet))
                addFull(flip(R.drawable.i_battery_charging, "Send early if the battery is low", store.sendOnBatteryLow) { store.sendOnBatteryLow = it })
                addFull(flip(R.drawable.i_user_minus, "Switch off friends I can’t find", store.autoDisable) { store.autoDisable = it })
            })
            section("Evening check")
            addFull(group {
                addFull(flip(R.drawable.i_moon, "Check in the evening", store.evening, "I tell you who has not written back, and write to groups that were silent all day") { store.evening = it; if (store.scheduled) Alarms.setNext(this@MainActivity); reload() })
                if (store.evening) addFull(line(R.drawable.i_clock, "Time", clock(store.eveningHour, store.eveningMinute), detail = if (!store.scheduled) "Works when “Send every day” is on" else if (store.eveningHour < 12) "Too early: friends need the day to write back" else "", onClick = ::eveningSheet))
            })
            section("Friend list")
            addFull(group {
                addFull(line(R.drawable.i_download_simple, "Load a list from a file") { pickFile(IMPORT, "*/*") })
                if (store.friends().isNotEmpty()) {
                    addFull(line(R.drawable.i_upload_simple, "Save your list to a file") { runCatching { @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_TITLE, "feener_friends.json"), EXPORT) } })
                    addFull(line(R.drawable.i_trash, "Remove all friends", arrow = false) { ask("Remove all ${store.friends().size}?", "Save your list to a file first if you want a backup.", "Remove all", danger = true) { store.changeFriends { l -> store.hidden += l.mapNotNull { it.chat.ifEmpty { null } }; l.clear() }; reload() } })
                }
            })
            section("Feener")
            addFull(group {
                addFull(line(R.drawable.i_arrows_clockwise, "Look for an update", BuildConfig.VERSION_NAME) { checkForUpdate(quiet = false) })
                addFull(line(R.drawable.i_file_text, "Share the last report") {
                    val log = StreakService.logFile(context)
                    if (log.exists()) startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, log.readText()), "Share the report")) else tell("No report yet", "I write one each time I run.")
                })
                addFull(line(R.drawable.i_trash, "Clear the calendar", arrow = false) { ask("Clear the calendar?", "Your streaks on TikTok stay as they are.", "Clear", danger = true) { store.clearRuns(); reload() } })
            })
            addFull(muted("Original app by Jon2G\nMaintained by @eulfen on TikTok").apply { gravity = Gravity.CENTER; setPadding(0, dp(20), 0, dp(12)) })
        }
        body.addView(column { addFull(header("Settings")); addView(content, LinearLayout.LayoutParams(FILL, 0, 1f)) })
    }

    private fun meSheet() = open { s ->
        heading("You")
        addFull(row(14) {
            addView(photo(64).apply { contentDescription = "Change your photo"; asButton { pickFile(PHOTO, "image/*") } })
            addWide(column { labelled("Your name", field(store.userName).apply { addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(t: android.text.Editable) { store.userName = t.toString() }
            }) }) })
        })
        addFull(group {
            addFull(line(R.drawable.i_tiktok_logo, if (store.loggedIn) "Open TikTok here" else "Log in to TikTok") { s.dismiss(); logIn() })
            if (store.loggedIn) addFull(line(R.drawable.i_sign_in, "Log out", arrow = false, danger = true) { ask("Log out of TikTok?", "I can’t send anything until you log in again.", "Log out", danger = true) { TikTokWeb.logOut(this@MainActivity); reload() } })
        })
        addFull(go("Done") { s.dismiss(); reload() }, 4)
    }

    private fun orderSheet() = open { s ->
        heading("Who goes first?")
        addFull(group { ORDERS.forEach { (key, label) -> addFull(line(if (store.priority == key) R.drawable.i_check else R.drawable.i_sort_ascending, label, arrow = false) { store.priority = key; s.dismiss(); reload() }) } })
    }

    private fun eveningSheet() = open { s ->
        heading("When should I check?", "Late enough that friends had time to write, early enough to remind them.")
        var pick: (() -> Pair<Int, Int>)? = null
        addFull(wheels(store.eveningHour, store.eveningMinute) { pick = it })
        addFull(go("Save") { pick!!().let { (h, m) -> store.setEvening(h, m) }; if (store.scheduled) Alarms.setNext(this@MainActivity); s.dismiss(); reload() }, 4)
    }

    private fun logIn() = startActivity(Intent(this, LoginActivity::class.java))

    // ── Updates ──
    private fun checkForUpdate(quiet: Boolean) {
        val now = System.currentTimeMillis()
        if (quiet && now - store.prefs.getLong("update_checked", 0) in 0 until 24 * Schedule.HOUR) return
        thread {
            val result = runCatching { Updater.check() }
            main.post {
                if (isDestroyed) return@post
                if (result.isSuccess) store.prefs.edit().putLong("update_checked", now).apply()
                val update = result.getOrNull()
                when {
                    update != null -> if (!quiet || sheet == null) open { s ->
                        heading("Feener ${update.version} is here")
                        addFull(go("Install") { s.dismiss(); install(update) }, 4); addFull(go("Later", Kind.QUIET) { s.dismiss() })
                        addFull(muted(update.notes.replace(Regex("[#*`]+ ?"), "").trim(), 16).apply { setPadding(dp(4), dp(12), dp(4), 0) })   // last, or long notes would push the buttons off the screen
                    }
                    quiet -> {}
                    result.isSuccess -> tell("You have the newest version", "Feener ${BuildConfig.VERSION_NAME}")
                    else -> tell("I could not check", "Please look at your internet and try again.")
                }
            }
        }
    }

    private fun install(update: Update) {
        var words: TextView? = null
        open { s -> s.setCancelable(false); heading("Getting the update"); addFull(text("0%", 28, weight = 800).apply { setPadding(dp(4), 0, 0, dp(12)) }.also { words = it }) }
        val status = sheet
        thread {
            var shown = 0
            val result = runCatching { Updater.install(this, update) { p -> if (p != shown) { shown = p; main.post { words?.text = "$p%" } } } }
            main.post {
                if (isDestroyed) return@post
                status?.dismiss()
                if (result.isFailure) ask("The update did not finish", "You can get it from the download page instead.", "Open the page") { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Updater.PAGE))) }
            }
        }
    }

    /** The system installer reports back here, first of all to ask the user for confirmation. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action != INSTALL_RESULT) return checkForUpdate(quiet = true)   // the notification about a new version was tapped
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> @Suppress("DEPRECATION") intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let(::startActivity)
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> {}
            else -> tell("The update did not work", intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Android refused it.")
        }
    }

    // ── Files ──
    @Suppress("DEPRECATION")
    private fun pickFile(request: Int, type: String) { runCatching { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type), request) }.onFailure { tell("No file picker", "This phone has no app to choose files.") } }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val uri = data?.data?.takeIf { result == RESULT_OK } ?: return
        runCatching {
            when (request) {
                IMPORT -> import(contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() })
                EXPORT -> contentResolver.openOutputStream(uri, "wt")!!.use { it.write(Friend.listToJson(store.friends(), indent = true).toByteArray()) }
                PHOTO -> {
                    val file = File(filesDir, "photo")
                    contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
                    // The old app kept the photo under its original name.
                    File(store.photo).takeIf { store.photo.isNotEmpty() && it != file && it.parentFile == filesDir }?.delete()
                    store.photo = file.path
                    sheet?.redo(); reload()
                }
            }
        }.onFailure { tell("Something went wrong", it.message ?: "I could not use this file.") }
    }

    private fun import(json: String) {
        val incoming = runCatching { Friend.listFrom(json) }.getOrNull()?.filter { it.target.length >= 2 || it.chat.isNotEmpty() } ?: return tell("I can’t read this file", "It is not a Feener friend list.")
        var added = 0
        store.changeFriends { l ->
            incoming.forEach { n ->
                val i = l.indexOfFirst { n.chat.isNotEmpty() && it.chat == n.chat || it.group == n.group && it.target.isNotEmpty() && it.target.equals(n.target, true) }
                if (i < 0) { l += n; added++ } else l[i] = Friend(l[i].id, n.username, n.displayName, n.enabled, maxOf(l[i].lastSent, n.lastSent), n.successes, n.failures, n.failuresInARow, n.group, n.chat.ifEmpty { l[i].chat })
            }
        }
        reload()
        tell("Your list is loaded", "$added added, ${incoming.size - added} updated.")
    }

    // ── Photo ──
    private fun photo(size: Int) = ImageView(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)); scaleType = ImageView.ScaleType.CENTER_CROP
        background = rounded(look.line, size / 2); outlineProvider = ViewOutlineProvider.BACKGROUND; clipToOutline = true
        // One picked by hand comes before the one from TikTok
        val picked = File(store.photo).takeIf { store.photo.isNotEmpty() && it.exists() }?.let { runCatching { Faces.thumbnail(it, dp(size)) }.getOrNull() }
        (picked ?: Faces.of(context, Faces.ME))?.let(::setImageBitmap) ?: setImageResource(R.drawable.ic_foreground)
    }

    companion object {
        const val INSTALL_RESULT = "com.fen.loid.INSTALL_RESULT"
        private const val LOOK_EVERY = 15 * 60_000L
        /** When the app last looked by itself, so that a look that fails is not repeated each time the app is opened. */
        private var looked = 0L
        private const val HOME = 0
        private const val FRIENDS = 1
        private const val IMPORT = 1
        private const val EXPORT = 2
        private const val PHOTO = 3
        private val ORDERS = listOf("mixed" to "List order", "friends" to "Friends", "groups" to "Groups")
    }
}
