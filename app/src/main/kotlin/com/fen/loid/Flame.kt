package com.fen.loid

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/**
 * The little flame: one body and one face per mood, drawn on a 240 x 270 board. Original artwork.
 * The glossy body needs blurs, which are slow, so it is painted once per size into two small bitmaps. Everything that moves is
 * drawn on top of them for each frame.
 */
object Flame {
    enum class Mood { WAIT, RUN, DONE, BAD, OUT, OFF }

    const val W = 240f
    const val H = 270f
    private val BODY = svg("M104 4C150 22 184 62 187 116C195 109 200 99 200 86C215 108 223 138 223 168C223 226 179 262 121 262C62 262 18 226 18 168C18 134 36 116 42 80C56 88 64 100 68 114C76 78 124 58 104 4Z")
    private val CORE = svg("M118 98C142 116 160 140 172 164C190 200 172 251 121 251C68 251 50 202 70 170C77 160 82 153 85 141C93 145 98 151 101 159C105 141 124 128 118 98Z")

    /** Reads the absolute M L C Q Z commands of an SVG path. */
    fun svg(d: String) = Path().apply {
        Regex("([MLCQZ])([^MLCQZ]*)").findAll(d).forEach { m ->
            val n = Regex("-?\\d*\\.?\\d+").findAll(m.groupValues[2]).map { it.value.toFloat() }.toList()
            when (m.groupValues[1]) {
                "M" -> moveTo(n[0], n[1])
                "L" -> for (i in n.indices step 2) lineTo(n[i], n[i + 1])
                "C" -> for (i in n.indices step 6) cubicTo(n[i], n[i + 1], n[i + 2], n[i + 3], n[i + 4], n[i + 5])
                "Q" -> for (i in n.indices step 4) quadTo(n[i], n[i + 1], n[i + 2], n[i + 3])
                else -> close()
            }
        }
    }

    private fun rgb(c: Long) = (c or 0xFF000000).toInt()
    private fun down(y0: Float, y1: Float, vararg c: Long) = LinearGradient(0f, y0, 0f, y1, IntArray(c.size) { rgb(c[it]) }, null, Shader.TileMode.CLAMP)
    private fun paint(shader: Shader? = null, color: Int = 0, width: Float = 0f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        if (color != 0) this.color = color
        this.shader = shader
        if (width > 0) { style = Paint.Style.STROKE; strokeWidth = width; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    }

    // ── The still parts ──
    private class Parts(val body: Bitmap, val core: Bitmap)
    private val cache = object : LinkedHashMap<Int, Parts>(8, .75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, Parts>) = size > 6 }

    private fun parts(px: Int, grey: Boolean) = cache.getOrPut(if (grey) -px else px) {
        val k = px / W
        fun layer(draw: Canvas.() -> Unit) = Bitmap.createBitmap(px, ceil(H * k).toInt(), Bitmap.Config.ARGB_8888).also { Canvas(it).run { scale(k, k); draw() } }
        // Blur is measured in pixels here, not on the board.
        fun blur(p: Paint, r: Float) = p.apply { maskFilter = BlurMaskFilter((r * 1.7f * k).coerceAtLeast(.1f), BlurMaskFilter.Blur.NORMAL) }
        fun edge(d: String, color: Long, width: Float, a: Float) = Pair(svg(d), blur(paint(color = Palette.alpha(rgb(color), a), width = width), 3f))
        Parts(
            layer {
                val stops = if (grey) longArrayOf(0xC9CCDA, 0xA5A9BC, 0x7E8399, 0x646980) else longArrayOf(0xFFC93C, 0xFFA31F, 0xFF7A14, 0xFA4B1A, 0xEC2F22)
                val at = if (grey) floatArrayOf(0f, .4f, .75f, 1f) else floatArrayOf(0f, .34f, .58f, .82f, 1f)
                drawPath(BODY, paint(RadialGradient(121f, 202f, 202f, IntArray(stops.size) { rgb(stops[it]) }, at, Shader.TileMode.CLAMP)))
                clipPath(BODY)
                drawPath(BODY, blur(paint(color = Palette.alpha(rgb(if (grey) 0x4E5269 else 0xD81F1B), .5f), width = 16f), 6f))
                listOf(edge("M121 22C150 42 172 72 177 108", if (grey) 0xC4C8D6 else 0xFFB35A, 10f, .7f), edge("M49 98C44 124 32 138 30 164", if (grey) 0xD5D8E4 else 0xFFC26E, 10f, .7f),
                    edge("M62 246Q121 266 180 246", if (grey) 0xFFFFFF else 0xFFD58A, 7f, .45f)).forEach { (path, p) -> drawPath(path, p) }
            },
            layer {
                clipPath(BODY)
                drawPath(CORE, blur(paint(color = Palette.alpha(rgb(if (grey) 0xC9CCDA else 0xFFC02E), .85f)), 10f))
                drawPath(CORE, blur(paint(if (grey) down(98f, 252f, 0xB9BDCC, 0xDDE0EA, 0xC9CDDA) else LinearGradient(0f, 98f, 0f, 252f,
                    intArrayOf(rgb(0xFFB62A), rgb(0xFFD945), rgb(0xFFEB7A), rgb(0xFFD84A)), floatArrayOf(0f, .35f, .72f, 1f), Shader.TileMode.CLAMP)), 3f))
            },
        )
    }

    // ── Faces ──
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val eye by lazy { paint(down(-15.5f, 15.5f, 0x6A3410, 0x3A1604)) }
    private val mouth by lazy { paint(down(200f, 239f, 0x5A1E0A, 0x8A2412)) }
    private val tongue by lazy { paint(RadialGradient(121f, 224f, 22f, rgb(0xFF8A8F), rgb(0xF0455A), Shader.TileMode.CLAMP)) }
    private val blush by lazy { paint(RadialGradient(0f, 0f, 17f, 0x99FF5A2A.toInt(), 0x00FF5A2A, Shader.TileMode.CLAMP)) }
    private val drop by lazy { paint(down(128f, 177f, 0xBFE9FF, 0x3FA9F5)) }
    private val white = paint(color = -1)
    private val glint = paint(color = 0xF0FFFFFF.toInt())
    private val spark = paint(color = 0x4DFFFFFF)
    private val brown = rgb(0x4A1E08)
    private val pen = paint(color = brown, width = 6.5f)
    private val snore = paint(color = -1, width = 7f)

    private val SMILE = svg("M100 207Q121 226 142 207"); private val FROWN = svg("M106 220Q121 207 136 220")
    private val HAPPY = svg("M84 186Q96 166 108 186M134 186Q146 166 158 186"); private val ASLEEP = svg("M84 184Q96 194 108 184M134 184Q146 194 158 184")
    private val EAGER = svg("M88 155Q98 147 110 153M140 151Q152 145 162 154"); private val WORRIED = svg("M80 164Q91 162 102 153M162 164Q151 162 140 153")
    private val OPEN = svg("M105 203Q126 207 146 201Q146 226 127 227Q108 227 105 203Z"); private val OPEN_TEETH = svg("M108 204Q126 208 143 202.5Q143 210 126 211.5Q110 211 108 204Z")
    private val LAUGH = svg("M88 200Q121 207 154 200Q154 239 121 239Q88 239 88 200Z"); private val LAUGH_TEETH = svg("M92 202Q121 208 150 202Q149 214 121 215Q93 214 92 202Z")
    private val TONGUE = svg("M102 230Q108 219 121 222Q134 219 140 230Q133 238.5 121 238.5Q109 238.5 102 230Z")
    private val DROP = svg("M186 128C196 144 202 152 202 162C202 170.3 195.3 177 187 177C178.700 177 172 170.3 172 162C172 152 178 144 186 128Z")
    private val Z1 = svg("M196 50L214 50L196 72L214 72"); private val Z2 = svg("M222 16L235 16L222 32L235 32")

    private fun Canvas.stroke(p: Path, width: Float, color: Int = brown) { pen.strokeWidth = width; pen.color = color; drawPath(p, pen) }

    private fun Canvas.eyes(y: Float, x1: Float, x2: Float, blink: Float, dx: Float = 0f, size: Float = 1f) = at {
        scale(1f, blink, 0f, y + 1.5f)
        for (x in floatArrayOf(x1, x2)) at {
            translate(x, y)
            drawOval(-11.5f * size, -15.5f * size, 11.5f * size, 15.5f * size, eye)
            drawOval(dx - 3 - 4.2f * size, -6 - 5.2f * size, dx - 3 + 4.2f * size, -6 + 5.2f * size, glint)
            drawOval(-.5f, 4.6f, 5.5f, 9.4f, spark)
        }
    }

    private fun Canvas.face(mood: Mood, blink: Float, t: Float) {
        if (mood != Mood.OUT) for (x in floatArrayOf(74f, 168f)) at { translate(x, 203f); scale(1f, 12f / 17f); drawCircle(0f, 0f, 17f, blush) }
        when (mood) {
            Mood.WAIT -> { eyes(181f, 97f, 145f, blink); stroke(SMILE, 6.5f) }
            Mood.RUN -> { eyes(179f, 101f, 149f, blink, 5.5f); stroke(EAGER, 5.5f); drawPath(OPEN, mouth); drawPath(OPEN_TEETH, white) }
            Mood.DONE -> { stroke(HAPPY, 7f); drawPath(LAUGH, mouth); drawPath(LAUGH_TEETH, white); drawPath(TONGUE, tongue) }
            Mood.BAD -> {
                eyes(186f, 97f, 145f, blink, size = 1.06f); stroke(WORRIED, 5.5f); stroke(FROWN, 6.5f)
                val k = if (t < 0) .4f else t / 1.8f % 1f
                val a = when { k < .25f -> k / .25f; k < .6f -> 1f; else -> 1 - (k - .6f) / .4f }
                at { translate(0f, if (k < .25f) -6 + 24 * k else if (k < .6f) 0f else 46 * sq((k - .6f) / .4f)); drop.alpha = (255 * a).toInt(); drawPath(DROP, drop) }
            }
            Mood.OUT -> { stroke(ASLEEP, 6.5f, rgb(0x3E4258)); drawOval(113f, 207.5f, 129f, 220.5f, paint(color = rgb(0x4A4F66))) }
            Mood.OFF -> { stroke(ASLEEP, 6.5f); drawOval(112f, 207.5f, 130f, 222.5f, mouth) }
        }
    }

    // ── Movement ──
    private fun sq(v: Float) = v * v
    /** 0 at the start and end of each period, 1 in the middle, and soft in between. */
    fun wave(t: Float, period: Float) = (1 - cos(2 * PI * t / period).toFloat()) / 2
    /** Settles at 1 after going a little too far. */
    fun spring(k: Float): Float { val x = k.coerceIn(0f, 1f) - 1; return 1 + 2.7f * x * x * x + 1.7f * x * x }
    inline fun Canvas.at(block: Canvas.() -> Unit) { val n = save(); block(); restoreToCount(n) }

    /**
     * Draws the flame [width] wide with its top left corner at 0,0. [t] is a running clock in seconds, or negative for a still picture.
     * [since] is how long this mood has been showing, for the hop or shake at its start.
     */
    fun draw(c: Canvas, width: Float, mood: Mood, t: Float = -1f, since: Float = 9f, sleep: Int = -1) = c.at {
        val live = t >= 0
        val px = ceil(width).toInt().coerceAtLeast(8)
        val p = parts(px, mood == Mood.OUT)
        val k = width / W
        scale(k, k)
        at {
            pivot(mood, t, since, live)
            at { scale(1 / k * width / px, 1 / k * width / px); drawBitmap(p.body, 0f, 0f, smooth) }
            at {
                if (live) { val b = sin(2 * PI * t / 1.1).toFloat(); scale(1 - .035f * b, 1 + .05f * b, 121f, 251f) }
                scale(1 / k * width / px, 1 / k * width / px); drawBitmap(p.core, 0f, 0f, smooth)
            }
            translate(0f, 6f)
            if (live) look(t % 9)
            val b = if (live) t % 4.4f / 4.4f else 0f
            face(mood, if (b < .94f) 1f else 1 - .92f * (1 - Math.abs(b - .97f) / .03f), t)
        }
        if (mood == Mood.OUT || mood == Mood.OFF) {
            snore.color = if (sleep == -1) rgb(0x7FA6E8) else sleep
            zed(Z1, 7f, if (live) t / 2.8f % 1 else .5f); zed(Z2, 5.5f, if (live) (t + 2.3f) / 2.8f % 1 else .5f)
        }
    }

    private fun Canvas.zed(p: Path, width: Float, k: Float) = at {
        translate(-10 + 18 * k, 16 - 30 * k)
        val full = snore.color
        snore.strokeWidth = width; snore.alpha = (255 * when { k < .4f -> k / .4f; k < .65f -> 1f; else -> 1 - (k - .65f) / .35f }).toInt()
        drawPath(p, snore); snore.color = full
    }

    private fun Canvas.look(t: Float) {
        fun go(a: Float, b: Float) = ((t / 9 - a) / (b - a)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        val left = go(.38f, .43f) - go(.50f, .55f); val right = go(.50f, .55f) - go(.59f, .62f)
        translate(-7 * left + 7 * right, 2 * left + right)
    }

    private fun Canvas.pivot(mood: Mood, t: Float, since: Float, live: Boolean) {
        val x = 120.5f; val y = 262f
        if (mood == Mood.OUT) { val w = if (live) wave(t, 4f) else 0f; return scale(.86f + .03f * w, .86f - .03f * w, x, y) }
        if (!live) return
        translate(x, y)
        when {
            mood == Mood.DONE && since < .75f -> {
                val k = since / .75f
                val jump = sin(PI * (k / .72f).coerceAtMost(1f)).toFloat()
                translate(0f, -34 * jump / 1f)
                scale(1 + .12f * (1 - k) * (1 - 2 * jump), 1 - .2f * (1 - k) * (1 - 2 * jump))
            }
            mood == Mood.BAD && since < .5f -> rotate(6 * sin(since / .5 * 2 * PI).toFloat() * (1 - since))
            mood == Mood.RUN -> { val w = wave(t, .7f); rotate(1 + 5 * w); scale(1f, 1 + .03f * w) }
            else -> { val w = wave(t, if (mood == Mood.BAD) 2.6f else if (mood == Mood.OFF) 4f else 1.9f); skew(-.0244f * w, 0f); scale(1 + .025f * w, 1 - .028f * w) }
        }
        translate(-x, -y)
    }
}
