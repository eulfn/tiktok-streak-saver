@file:Suppress("PackageName")

package com.fen.loid.Receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.fen.loid.Alarms
import com.fen.loid.StreakService

/** Keeps the 4.x class name: an alarm set before the update still points here. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) =
        StreakService.start(c, if (intent.action == Alarms.CHECK) StreakService.CHECK else StreakService.SEND, early = intent.getBooleanExtra(StreakService.EARLY, false))
}
