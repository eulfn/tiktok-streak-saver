package com.fen.loid

import android.app.Activity
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast

class LoginActivity : Activity() {
    private var web: WebView? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val store = Store(this)
        store.rememberUserAgent()
        val frame = FrameLayout(this).apply { fitsSystemWindows = true; setBackgroundColor(getColor(R.color.background)) }
        val wasLoggedIn = TikTokWeb.checkLogin(this)
        web = TikTokWeb.create(this, background = false, onCrash = { finish() }, onPage = {
            // Already logged in means the user came here to solve a captcha, so leave the page open.
            if (!wasLoggedIn && TikTokWeb.checkLogin(this)) {
                CookieManager.getInstance().flush()
                Toast.makeText(this, "Logged in to TikTok", Toast.LENGTH_SHORT).show()
                finish()
            }
        }).also { frame.addView(it, FrameLayout.LayoutParams(FILL, FILL)); it.loadUrl(if (wasLoggedIn) TikTokWeb.MESSAGES else TikTokWeb.LOGIN) }
        setContentView(frame)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { web?.let { if (it.canGoBack()) return it.goBack() }; @Suppress("DEPRECATION") super.onBackPressed() }

    override fun onDestroy() { web?.destroy(); web = null; super.onDestroy() }
}
