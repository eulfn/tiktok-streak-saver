package com.fen.loid

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class Update(val version: String, val notes: String, val apk: String, val size: Long)

/** All functions block; call them from a background thread. */
object Updater {
    const val PAGE = "https://github.com/eulfn/tiktok-streak-saver/releases/latest"
    private const val API = "https://api.github.com/repos/eulfn/tiktok-streak-saver/releases/latest"

    fun connect(url: String, agent: String = "Feener") = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000; readTimeout = 30_000
        setRequestProperty("User-Agent", agent)
        if (responseCode != 200) throw java.io.IOException("HTTP $responseCode")
    }

    /** Null when up to date. */
    fun check(): Update? {
        val release = JSONObject(connect(API).inputStream.bufferedReader().use { it.readText() })
        val version = release.text("tag_name").removePrefix("v")
        if (!newer(version, BuildConfig.VERSION_NAME)) return null
        val assets = release.getJSONArray("assets").let { a -> List(a.length()) { a.getJSONObject(it) } }.filter { it.text("name").endsWith(".apk", true) }
        val apk = assets.find { it.text("name").startsWith("Feener-", true) } ?: assets.firstOrNull() ?: return null
        return Update(version, release.text("body"), apk.text("browser_download_url"), apk.optLong("size"))
    }

    fun newer(remote: String, local: String): Boolean {
        fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 } + listOf(0, 0, 0)
        val (r, l) = parts(remote) to parts(local)
        for (i in 0..2) if (r[i] != l[i]) return r[i] > l[i]
        return false
    }

    /** Release notes without the signs for headings and bold text. */
    fun plain(notes: String) = notes.replace(Regex("(?m)^[#*]+ +|[#*`]+"), "").trim()

    /** Any app can open Feener's window and claim to be the installer, but only the real one hands this back. */
    val secret = java.util.UUID.randomUUID().toString()

    /** Streams straight into the system installer, so no copy is left on disk. Android itself rejects a different signing key. */
    fun install(c: Context, update: Update, progress: (Int) -> Unit) {
        val installer = c.packageManager.packageInstaller
        val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(c.packageName) })
        try {
            installer.openSession(id).use { session ->
                session.openWrite("update", 0, -1).use { out ->
                    connect(update.apk).inputStream.use { input ->
                        val buffer = ByteArray(1 shl 16)
                        var total = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            total += n
                            if (update.size > 0) progress((total * 100 / update.size).toInt())
                        }
                    }
                    session.fsync(out)
                }
                val result = Intent(c, MainActivity::class.java).setAction(MainActivity.INSTALL_RESULT).putExtra(MainActivity.SECRET, secret)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                session.commit(PendingIntent.getActivity(c, 1, result, flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    /** 4.x left every downloaded update in the cache folder. */
    fun deleteOldDownloads(c: Context) { c.cacheDir.listFiles { f -> f.name.startsWith("Feener-") && f.name.endsWith(".apk") }?.forEach { it.delete() } }
}
