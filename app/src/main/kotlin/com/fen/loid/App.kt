package com.fen.loid

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.webkit.WebView

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter(Intent.ACTION_BATTERY_LOW)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(BatteryLowReceiver(), filter, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(BatteryLowReceiver(), filter)
        if (BuildConfig.DRY_RUN) WebView.setWebContentsDebuggingEnabled(true)
    }
}
