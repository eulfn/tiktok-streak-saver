package com.fen.loid

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream

/** One WebView setup for both the login screen and background runs, so the session always looks the same. */
object TikTokWeb {
    const val LOGIN = "https://www.tiktok.com/login"
    const val MESSAGES = "https://www.tiktok.com/messages?lang=en"
    private val HEAVY = Regex("\\.(mp4|webm|m3u8|ts|m4a|mp3|aac|woff2?|ttf|otf)$", RegexOption.IGNORE_CASE)

    @SuppressLint("SetJavaScriptEnabled")
    fun create(context: Context, background: Boolean, onPage: (String) -> Unit, onCrash: () -> Unit) = WebView(context).apply {
        if (BuildConfig.DRY_RUN) WebView.setWebContentsDebuggingEnabled(true)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.userAgentString = Store(context).userAgent
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        if (background) {
            settings.blockNetworkImage = true
            // Without a size TikTok's virtualised chat list renders no rows.
            layout(0, 0, 1920, 1080)
            resumeTimers()
        }
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) = onPage(url)

            /** TikTok redirects to tiktok:// and aweme:// links, which a WebView cannot open. */
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.scheme !in setOf("https", "http")

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (background && HEAVY.containsMatchIn(request.url.path.orEmpty())) WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))) else null

            /** Without this the system kills the whole app together with the page. */
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { onCrash(); return true }
        }
    }

    /** Loads the whole browser engine (over a second on slow phones), so screens read the saved [Store.loggedIn] instead. */
    fun checkLogin(c: Context) = runCatching { Regex("(^|;\\s*)sessionid=[^;]").containsMatchIn(CookieManager.getInstance().getCookie("https://www.tiktok.com").orEmpty()) }.getOrDefault(false)
        .also { Store(c).loggedIn = it }

    fun logOut(c: Context) { Store(c).loggedIn = false; CookieManager.getInstance().run { removeAllCookies(null); flush() } }
}
