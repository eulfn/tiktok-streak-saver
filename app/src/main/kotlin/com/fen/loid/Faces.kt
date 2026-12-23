package com.fen.loid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Profile pictures from TikTok. Their addresses expire after some days, so the pictures themselves are kept, one small file per chat. */
object Faces {
    /** The user's own picture, beside those of the chats. */
    const val ME = "me"
    private const val SIZE = 168   // pixels, as TikTok gives them for people; groups come larger
    private val shown = HashMap<String, Bitmap?>()

    private fun dir(c: Context) = File(c.filesDir, "faces")
    private fun owner(chat: String) = chat.replace(Regex("\\W"), "_") + "."
    private fun files(dir: File, owner: String) = dir.listFiles { f -> f.name.startsWith(owner) }.orEmpty()

    /** Not even tried yet, as after the update from a version without pictures. */
    fun never(c: Context) = !dir(c).exists()

    fun has(c: Context, chat: String) = files(dir(c), owner(chat)).isNotEmpty()

    /** Null when there is no picture yet. */
    fun of(c: Context, chat: String): Bitmap? = synchronized(shown) {
        if (chat !in shown) shown[chat] = files(dir(c), owner(chat)).firstOrNull()?.let { runCatching { thumbnail(it, SIZE) }.getOrNull() }
        shown[chat]
    }

    /** Brings the pictures of these [chats] up to date and says how many are new. Blocks, for about 20 seconds at most. */
    fun update(c: Context, chats: List<String>, urls: JSONObject): Int {
        val agent = Store(c).userAgent
        val new = sync(dir(c), chats + ME, urls::text) { url ->
            val bytes = Updater.connect(url, agent).inputStream.use { it.readBytes() }
            BitmapFactory.Options().run { inJustDecodeBounds = true; BitmapFactory.decodeByteArray(bytes, 0, bytes.size, this); if (outWidth > 0) bytes else null }
        }
        if (new > 0) synchronized(shown) { shown.clear() }
        return new
    }

    /**
     * Loads what is new or was changed, and deletes what belongs to nobody any more. An address differs every time in its host and
     * in all that follows the "?". The part between them stays the same until somebody changes their picture.
     */
    fun sync(dir: File, chats: List<String>, url: (String) -> String, load: (String) -> ByteArray?): Int {
        dir.mkdirs()
        val new = AtomicInteger()
        val owners = chats.filter { it.isNotEmpty() }.associateBy(::owner)
        dir.listFiles()?.filter { it.name.substringBefore('.') + "." !in owners }?.forEach { it.delete() }
        val pool = Executors.newFixedThreadPool(4)
        for ((owner, chat) in owners) {
            val from = url(chat)
            val file = File(dir, owner + from.substringBefore('?').substringAfter("//").substringAfter('/').hashCode())
            if (from.startsWith("https://") && !file.exists()) pool.execute {
                runCatching {
                    val part = File(dir, "part." + file.name)   // cut off halfway, it belongs to nobody and is deleted next time
                    part.writeBytes(load(from) ?: return@runCatching)
                    val old = files(dir, owner)
                    if (part.renameTo(file)) { old.forEach { it.delete() }; new.incrementAndGet() }
                }   // no connection: the old picture stays and the next run tries again
            }
        }
        pool.shutdown(); pool.awaitTermination(20, TimeUnit.SECONDS)
        return new.get()
    }

    /** Decodes at display size; a phone photo at full size would take about 50 MB of memory. */
    fun thumbnail(file: File, px: Int): Bitmap =
        if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { d, info, _ -> d.setTargetSampleSize(maxOf(1, minOf(info.size.width, info.size.height) / px)) }
        else BitmapFactory.Options().run {
            inJustDecodeBounds = true; BitmapFactory.decodeFile(file.path, this)
            inJustDecodeBounds = false; inSampleSize = maxOf(1, minOf(outWidth, outHeight) / px)
            BitmapFactory.decodeFile(file.path, this)
        }
}
