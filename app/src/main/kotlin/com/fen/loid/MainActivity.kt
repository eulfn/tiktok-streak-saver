package com.fen.loid

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** All four tabs. A tab is rebuilt when its data changes; nothing runs on a timer. */
class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var scroll: ScrollView
    private lateinit var tabs: LinearLayout
    private val main = Handler(Looper.getMainLooper())
    private var tab = 0
    private var groups = false
    private var liveLog: TextView? = null
    private var liveBar: ProgressBar? = null
    private var wasRunning = false
    private val refresh = Runnable {
        if (StreakService.running != wasRunning) show(tab, keepScroll = true)
        liveLog?.text = StreakService.lines.takeLast(12).joinToString("\n")
        liveBar?.progress = StreakService.done
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        store = Store(this)
        tab = state?.getInt("tab") ?: 0
        StreakService.channels(this)
        scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        tabs = row { background = rounded(R.color.card, 0) }
        val root = column { addView(scroll, LinearLayout.LayoutParams(FILL, 0, 1f)); addFull(tabs) }
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout()).let { v.setPadding(it.left, it.top, it.right, it.bottom) }
            else @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        thread { store.dropBurstData(); Updater.deleteOldDownloads(this) }
        checkForUpdate(quiet = true)
    }

    override fun onStart() {
        super.onStart()
        if (store.scheduled && !StreakService.running) Alarms.setNext(this)   // a force stop wipes alarms
        StreakService.listener = { main.removeCallbacks(refresh); main.post(refresh) }
        show(tab, keepScroll = true)
    }

    override fun onStop() { StreakService.listener = null; main.removeCallbacks(refresh); super.onStop() }
    override fun onSaveInstanceState(state: Bundle) { state.putInt("tab", tab); super.onSaveInstanceState(state) }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) = show(tab, keepScroll = true)

    private fun show(index: Int, keepScroll: Boolean = false) {
        val y = if (keepScroll) scroll.scrollY else 0
        tab = index
        wasRunning = StreakService.running
        liveLog = null; liveBar = null
        val body = column(12) { setPadding(dp(16), dp(16), dp(16), dp(24)) }
        when (index) { 0 -> dashboard(body); 1 -> history(body); 2 -> friends(body); else -> profile(body) }
        scroll.removeAllViews()
        scroll.addView(body)
        scroll.post { scroll.scrollTo(0, y) }
        tabs.removeAllViews()
        listOf("Home", "History", "Friends", "Profile").forEachIndexed { i, name ->
            tabs.addWide(text(name, 13, if (i == index) R.color.primary else R.color.muted, bold = i == index).apply {
                gravity = Gravity.CENTER; minHeight = dp(56); isSelected = i == index
                setOnClickListener { show(i) }
            })
        }
    }

    private fun reload() = show(tab, keepScroll = true)
    private fun date(ms: Long): String = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(ms))

    // ── Home ──
    private fun dashboard(body: LinearLayout) = body.run {
        val running = StreakService.running
        val all = store.friends().filter { it.enabled }
        val due = store.due()
        val last = store.runs().firstOrNull()
        addFull(row(12) { addView(avatar(44)); addWide(text("Hi, ${store.userName}", 22, bold = true)) })
        permissions(this)
        addFull(card {
            val doneCount = all.size - due.size
            addFull(text("$doneCount of ${all.size} friends messaged", 18, bold = true))
            addFull(progress(all.size, doneCount))
            addFull(muted("Last run: ${if (store.lastRun > 0) date(store.lastRun) else "never"}\nNext run: ${if (store.scheduled) date(store.nextRun()) else "schedule is off (turn it on in Profile)"}"))
        })
        addFull(card {
            addFull(text("Message", 15, bold = true))
            if (store.randomize) addFull(muted("Random messages are on, so each friend gets one of the built-in variants. Change this in Profile."))
            else addFull(field(store.message, "Streak", 2).apply { isEnabled = !running; onEdit { if (it.isNotBlank()) store.message = it } })
        })
        when {
            running -> {
                addFull(card {
                    addFull(text("Sending…", 15, bold = true))
                    addFull(progress(due.size + StreakService.done, StreakService.done).also { liveBar = it })
                    addFull(muted("", 12).also { liveLog = it })
                })
                addFull(button("Stop", R.color.danger) { StreakService.stop(this@MainActivity) })
            }
            !TikTokWeb.loggedIn() -> addFull(button("Log in to TikTok", onClick = ::logIn))
            else -> {
                addFull(button("Run now") {
                    if (due.isEmpty()) tell("Nothing to send", if (all.isEmpty()) "Add a friend first." else "Everyone has been messaged already.")
                    else ask("Run now", "Send your message to ${due.size} friend${if (due.size == 1) "" else "s"}?", "Send") { StreakService.start(this@MainActivity) }
                })
                val retry = last?.failed.orEmpty().filter { name -> all.any { it.target == name } }
                if (retry.isNotEmpty()) addFull(button("Retry ${retry.size} not sent", R.color.text) {
                    ask("Retry", "Send again to ${retry.joinToString()}?", "Send") { StreakService.start(this@MainActivity, retry) }
                })
            }
        }
        refresh.run()
    }

    private fun permissions(body: LinearLayout) {
        fun request(why: String, action: String, scoped: Boolean = true) = body.addFull(card {
            addFull(muted(why))
            addFull(button("Allow", R.color.primary) { runCatching { startActivity(Intent(action).apply { if (scoped) data = Uri.parse("package:$packageName") else putExtra(Settings.EXTRA_APP_PACKAGE, packageName) }) } })
        })
        if (!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))
            request("Android may delay or skip runs while battery optimization is on for Feener.", Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        if (!Alarms.canBeExact(this)) request("Exact alarms are off, so runs may start late.", Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            request("Notifications are off, so you will not see when a run fails.", Settings.ACTION_APP_NOTIFICATION_SETTINGS, scoped = false)
    }

    // ── History ──
    private fun history(body: LinearLayout) = body.run {
        val runs = store.runs()
        addFull(text("History", 22, bold = true))
        val sent = runs.sumOf { it.sent }
        val total = runs.sumOf { it.total }
        addFull(card {
            addFull(text(if (total > 0) "${sent * 100 / total}% sent" else "No runs yet", 18, bold = true))
            if (total > 0) { addFull(progress(total, sent)); addFull(muted("$sent of $total messages in the last ${runs.size} runs. Last run took ${duration(runs[0].durationMs)}.")) }
        })
        runs.forEach { r ->
            addFull(card(4) {
                addFull(row { addWide(text(date(r.time), 15, bold = true)); addView(text(if (r.total > 0) "${r.sent}/${r.total}" else "–", 14, if (r.ok) R.color.good else R.color.danger, bold = true)) })
                if (!r.ok) addFull(muted(listOf(r.error, if (r.failed.isEmpty()) "" else "Not sent: ${r.failed.joinToString()}").filter { it.isNotEmpty() }.joinToString("\n")))
            })
        }
        addFull(row(8) {
            addWide(button("Share last log", R.color.text) {
                val log = StreakService.logFile(this@MainActivity)
                if (log.exists()) startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, log.readText()), "Share log")) else tell("No log yet", "A log is saved after each run.")
            })
            if (runs.isNotEmpty()) addWide(button("Clear", R.color.danger) { ask("Clear history", "Remove all past runs from this list?", "Clear") { store.clearRuns(); reload() } })
        })
    }

    private fun duration(ms: Long) = if (ms < 60_000) "${ms / 1000} s" else "${ms / 60_000} min ${ms / 1000 % 60} s"

    // ── Friends ──
    private fun friends(body: LinearLayout) = body.run {
        val all = store.friends()
        val shown = all.filter { it.group == groups }
        val running = StreakService.running
        val kind = if (groups) "group" else "friend"
        addFull(text("Friends", 22, bold = true))
        addFull(row(8) {
            addWide(button("Friends (${all.count { !it.group }})", if (groups) R.color.text else R.color.primary) { groups = false; reload() })
            addWide(button("Groups (${all.count { it.group }})", if (groups) R.color.primary else R.color.text) { groups = true; reload() })
        })
        if (running) addFull(muted("The list can be changed once the current run ends."))
        else addFull(button("Add $kind", R.color.text) { edit(null) })
        if (shown.isEmpty()) addFull(muted(if (groups) "No groups yet. Use the exact group name shown in TikTok." else "No friends yet."))
        shown.forEach { f ->
            addFull(card(4) {
                addFull(toggle(f.label, (if (f.group) "Group" else "@${f.username}") + (if (f.lastSent > 0) "\nLast sent ${date(f.lastSent)}" else "\nNever sent") + (if (f.failuresInARow > 0) "\n${f.failuresInARow} failed in a row" else ""), f.enabled) { on ->
                    store.changeFriend(f.id) { enabled = on; if (on) failuresInARow = 0 }
                }.apply { isEnabled = !running })
                if (!running) addFull(row(8) {
                    addWide(button("Edit", R.color.text) { edit(f) })
                    addWide(button("Remove", R.color.danger) { ask("Remove ${f.label}", "They will no longer get streak messages.", "Remove") { store.changeFriends { l -> l.removeAll { it.id == f.id } }; reload() } })
                })
            })
        }
        if (!running) addFull(row(8) {
            addWide(button("Import", R.color.text) { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), IMPORT) })
            if (all.isNotEmpty()) addWide(button("Export", R.color.text) {
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_TITLE, "feener_friends.json"), EXPORT)
            })
            if (shown.isNotEmpty()) addWide(button("Clear", R.color.danger) { ask("Remove all ${kind}s", "This removes ${shown.size} ${kind}${if (shown.size == 1) "" else "s"}. Export first if you want a backup.", "Remove") { store.changeFriends { l -> l.removeAll { it.group == groups } }; reload() } })
        })
    }

    private fun edit(f: Friend?) {
        val save = fun(username: String, name: String) {
            val key = if (groups) name else username
            if (key.isEmpty()) return tell("Not saved", if (groups) "Enter the group name." else "Enter a username.")
            if (store.friends().any { it.id != f?.id && it.group == groups && it.target.equals(key, true) }) return tell("Not saved", "$key is already in the list.")
            store.changeFriends { l ->
                val old = l.find { it.id == f?.id }
                if (old == null) l += Friend(username = username, displayName = name, group = groups) else { old.username = username; old.displayName = name; old.failuresInARow = 0 }
            }
            reload()
        }
        if (groups) prompt(if (f == null) "Add group" else "Edit group", "Exact group name in TikTok" to f?.displayName.orEmpty()) { (name) -> save("", name) }
        else prompt(if (f == null) "Add friend" else "Edit friend", "TikTok username" to f?.username.orEmpty(), "Display name (optional)" to f?.displayName.orEmpty()) { (user, name) -> save(user.removePrefix("@"), name) }
    }

    private fun import(json: String) {
        val incoming = runCatching { Friend.listFrom(json) }.getOrNull()?.filter { it.target.length >= 2 } ?: return tell("Import failed", "This file is not a Feener friend list.")
        var added = 0
        store.changeFriends { l ->
            incoming.forEach { n ->
                val i = l.indexOfFirst { it.group == n.group && it.target.equals(n.target, true) }
                if (i < 0) { l += n; added++ } else l[i] = Friend(l[i].id, n.username, n.displayName, n.enabled, maxOf(l[i].lastSent, n.lastSent), n.successes, n.failures, n.failuresInARow, n.group)
            }
        }
        tell("Import complete", "$added added, ${incoming.size - added} updated.")
        reload()
    }

    // ── Profile ──
    private fun profile(body: LinearLayout) = body.run {
        val loggedIn = TikTokWeb.loggedIn()
        addFull(text("Profile", 22, bold = true))
        addFull(card {
            addFull(row(12) {
                addView(avatar(56).apply { contentDescription = "Change photo"; setOnClickListener { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), PHOTO) } })
                addWide(field(store.userName, "Your name").apply { onEdit { store.userName = it } })
            })
            addFull(text(if (loggedIn) "Logged in to TikTok" else "Not logged in", 14, if (loggedIn) R.color.good else R.color.danger))
            addFull(row(8) {
                addWide(button(if (loggedIn) "Open TikTok" else "Log in to TikTok", if (loggedIn) R.color.text else R.color.primary, ::logIn))
                if (loggedIn) addWide(button("Log out", R.color.danger) { ask("Log out", "Runs will stop working until you log in again.", "Log out") { TikTokWeb.logOut(); main.postDelayed(::reload, 300) } })
            })
        })
        addFull(card {
            addFull(toggle("Run automatically", if (store.fixedTime) "Once a day at the time below" else "Every ${store.intervalHours} hours", store.scheduled) { on ->
                store.scheduled = on
                if (on) Alarms.setNext(this@MainActivity) else Alarms.cancel(this@MainActivity)
                reload()
            })
            if (store.scheduled) {
                addFull(toggle("Fixed time", "Run at the same time every day", store.fixedTime) { on ->
                    if (on) store.setTime(store.hour, store.minute)
                    store.fixedTime = on; Alarms.setNext(this@MainActivity); reload()
                })
                if (store.fixedTime) addFull(button("%02d:%02d".format(store.hour, store.minute), R.color.text) {
                    TimePickerDialog(this@MainActivity, { _, h, m -> store.setTime(h, m); Alarms.setNext(this@MainActivity); reload() }, store.hour, store.minute, true).show()
                })
            }
            addFull(toggle("Run early on low battery", "Works only while Feener is still in memory", store.sendOnBatteryLow) { store.sendOnBatteryLow = it })
        })
        addFull(card {
            addFull(toggle("Random messages", "Use built-in variants instead of your message", store.randomize) { store.randomize = it })
            addFull(toggle("Turn off missing friends", "After 3 runs in a row without finding them", store.autoDisable) { store.autoDisable = it })
            val orders = listOf("mixed" to "In list order", "friends" to "Friends first", "groups" to "Groups first")
            addFull(button("Order: ${orders.first { it.first == store.priority || it.first == "mixed" && orders.none { o -> o.first == store.priority } }.second}", R.color.text) {
                AlertDialog.Builder(this@MainActivity).setTitle("Order").setItems(orders.map { it.second }.toTypedArray()) { _, i -> store.priority = orders[i].first; reload() }.show()
            })
        })
        addFull(button("Check for updates", R.color.text) { checkForUpdate(quiet = false) })
        addFull(muted("Feener ${BuildConfig.VERSION_NAME}\nOriginal app by Jon2G (github.com/Jon2G)\nMaintained by @eulfen on TikTok").apply { gravity = Gravity.CENTER })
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
                    update != null -> AlertDialog.Builder(this).setTitle("Feener ${update.version} is available").setMessage(update.notes.replace(Regex("[#*`]+ ?"), "").trim())
                        .setPositiveButton("Install") { _, _ -> install(update) }.setNegativeButton("Later", null).show()
                    quiet -> {}
                    result.isSuccess -> tell("Up to date", "You have the latest version.")
                    else -> tell("Could not check", "Check your connection and try again.")
                }
            }
        }
    }

    private fun install(update: Update) {
        val status = AlertDialog.Builder(this).setTitle("Downloading update").setMessage("0%").setCancelable(false).show()
        thread {
            var shown = 0
            val result = runCatching { Updater.install(this, update) { p -> if (p != shown) { shown = p; main.post { status.setMessage("$p%") } } } }
            main.post {
                if (isDestroyed) return@post
                status.dismiss()
                if (result.isFailure) ask("Update failed", "The download did not finish. Open the download page instead?", "Open") { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Updater.PAGE))) }
            }
        }
    }

    /** The system installer reports back here, first of all to ask the user for confirmation. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action != INSTALL_RESULT) return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> @Suppress("DEPRECATION") intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let(::startActivity)
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> {}
            else -> tell("Update failed", intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Android rejected the update.")
        }
    }

    // ── Files ──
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
                    reload()
                }
            }
        }.onFailure { tell("Something went wrong", it.message ?: "The file could not be used.") }
    }

    // ── Shared views ──
    private fun progress(max: Int, value: Int) = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { this.max = maxOf(max, 1); progress = value }

    private fun avatar(size: Int) = ImageView(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = rounded(R.color.field, size / 2)
        outlineProvider = ViewOutlineProvider.BACKGROUND
        clipToOutline = true
        val file = File(store.photo)
        if (store.photo.isEmpty() || !file.exists()) { background = rounded(R.color.icon_background, size / 2); setImageResource(R.drawable.ic_foreground) }
        else runCatching { setImageBitmap(thumbnail(file, dp(size))) }
    }

    /** Decodes at display size; a phone photo at full size would take about 50 MB of memory. */
    private fun thumbnail(file: File, px: Int) =
        if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { d, info, _ -> d.setTargetSampleSize(maxOf(1, minOf(info.size.width, info.size.height) / px)) }
        else BitmapFactory.Options().run {
            inJustDecodeBounds = true; BitmapFactory.decodeFile(file.path, this)
            inJustDecodeBounds = false; inSampleSize = maxOf(1, minOf(outWidth, outHeight) / px)
            BitmapFactory.decodeFile(file.path, this)
        }

    private fun TextView.onEdit(change: (String) -> Unit) = addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable) = change(s.toString())
    })

    companion object {
        const val INSTALL_RESULT = "com.fen.loid.INSTALL_RESULT"
        private const val IMPORT = 1
        private const val EXPORT = 2
        private const val PHOTO = 3
    }
}
