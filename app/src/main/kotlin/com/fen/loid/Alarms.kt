package com.fen.loid

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.fen.loid.Receivers.AlarmReceiver

object Alarms {
    private const val NETWORK_JOB = 1

    const val CHECK = "com.fen.loid.ACTION_EVENING_CHECK"

    private fun intent(c: Context, check: Boolean, early: Boolean = false) = PendingIntent.getBroadcast(
        c, if (check) 1002 else 1001, Intent(c, AlarmReceiver::class.java).setAction(if (check) CHECK else "com.fen.loid.ACTION_STREAK_ALARM").putExtra(StreakService.EARLY, early),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun canBeExact(c: Context) = Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun setAt(c: Context, time: Long, check: Boolean = false, early: Boolean = false) {
        val alarms = c.getSystemService(AlarmManager::class.java)
        if (canBeExact(c)) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, intent(c, check, early))
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, intent(c, check, early))
    }

    fun setNext(c: Context) { setAt(c, Store(c).nextRun()); setCheck(c) }

    /** Returns when that is. */
    fun setCheck(c: Context): Long {
        val store = Store(c); val now = System.currentTimeMillis()
        if (!store.checksEvenings) { store.checked = 0; c.getSystemService(AlarmManager::class.java).cancel(intent(c, true)); return Long.MAX_VALUE }
        if (store.checked == 0L) store.checked = now
        return Schedule.nextCheck(now, store.checked, store.checkTried, store.eveningHour, store.eveningMinute).also { setAt(c, it, check = true) }
    }

    fun cancel(c: Context) {
        Store(c).retryAt = 0
        c.getSystemService(AlarmManager::class.java).cancel(intent(c, false))
        setCheck(c)
        c.getSystemService(JobScheduler::class.java).cancel(NETWORK_JOB)
    }

    /** Asks the system to call back once a network is up. Costs nothing meanwhile and survives process death and reboot. */
    fun retryWhenOnline(c: Context) {
        val job = JobInfo.Builder(NETWORK_JOB, ComponentName(c, OnlineJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(5 * 60_000).setPersisted(true).build()
        c.getSystemService(JobScheduler::class.java).schedule(job)
    }

    fun online(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}

/** A job may not start a foreground service from the background, but an exact alarm may, so it only pulls the alarm forward. */
class OnlineJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        if (Store(this).scheduled && !StreakService.busy) Alarms.setAt(this, System.currentTimeMillis() + 1000)
        return false
    }
    override fun onStopJob(params: JobParameters?) = false
}

/** Alarms are lost on reboot, and wrong after a clock or time zone change. */
class RearmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (Store(c).scheduled && !StreakService.busy) Alarms.setNext(c)
    }
}

/** Android delivers this broadcast only while the app process is alive, so it is best effort. */
class BatteryLowReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val store = Store(c)
        if (store.sendOnBatteryLow && store.scheduled && !StreakService.busy && store.due(early = true).isNotEmpty() && store.claimBatteryRun())
            Alarms.setAt(c, System.currentTimeMillis() + 1000, early = true)
    }
}
