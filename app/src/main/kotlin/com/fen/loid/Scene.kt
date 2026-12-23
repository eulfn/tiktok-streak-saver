package com.fen.loid

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import com.fen.loid.Flame.Mood
import com.fen.loid.Flame.at
import com.fen.loid.Palette.Companion.alpha
import com.fen.loid.Palette.Companion.mix
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** A friend's picture from TikTok, cut round. Until there is one: a soft coloured circle with their first letter, always in the same colour. */
class Avatar(context: Context, friend: Friend, private val grey: Boolean = false) : Drawable() {
    private val colors = Palette.person(friend.chat.ifEmpty { friend.target })
    private val letter = friend.label.codePoints().toArray().let { all -> String(Character.toChars(Character.toUpperCase(all.firstOrNull(Character::isLetterOrDigit) ?: all.firstOrNull() ?: '?'.code))) }
    private val icon = if (friend.group) context.getDrawable(R.drawable.i_users_fill)!!.mutate() else null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.get(context, 800); textAlign = Paint.Align.CENTER }
    private val face = Faces.of(context, friend.chat)
    private val place = Matrix()
    private val print = face?.let { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        shader = BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        if (grey) { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }); alpha = 130 }
    } }
    override fun draw(c: Canvas) {
        val b = bounds; val r = minOf(b.width(), b.height()) / 2f
        if (face != null) {
            val s = 2 * r / minOf(face.width, face.height)
            place.setScale(s, s); place.postTranslate(b.exactCenterX() - face.width * s / 2, b.exactCenterY() - face.height * s / 2)
            print!!.shader.setLocalMatrix(place)
            return c.drawCircle(b.exactCenterX(), b.exactCenterY(), r, print)
        }
        paint.color = if (grey) mix(colors[0], 0xFFBFC3CB.toInt(), .8f) else colors[0]
        c.drawCircle(b.exactCenterX(), b.exactCenterY(), r, paint)
        paint.color = if (grey) 0xFF55595F.toInt() else colors[1]
        if (icon != null) { icon.setTint(paint.color); val h = (r * .52f).toInt(); icon.setBounds(b.centerX() - h, b.centerY() - h, b.centerX() + h, b.centerY() + h); icon.draw(c) }
        else { paint.textSize = r * .86f; c.drawText(letter, b.exactCenterX(), b.exactCenterY() - (paint.ascent() + paint.descent()) / 2, paint) }
    }
    override fun setAlpha(a: Int) { paint.alpha = a }
    override fun setColorFilter(f: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

fun Context.motion() = if (Build.VERSION.SDK_INT >= 26) ValueAnimator.areAnimatorsEnabled() else Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0

/**
 * The living picture at the top of each screen: the real time of day, weather that shows how things are going, and the flame.
 * It draws about 30 times a second while it is on screen and in front, and not at all otherwise.
 */
@SuppressLint("ViewConstructor")
class Scene(context: Context, private val size: Size) : View(context) {
    enum class Size(val height: Int, val hills: Int) { BIG(204, 110), SMALL(90, 56), TALL(266, 130) }
    enum class Weather { CLEAR, RAIN, CLOUDY, FOG, NIGHT }

    private val d = resources.displayMetrics.density
    var inset = 0; set(v) { if (field != v) { field = v; requestLayout() } }
    private var palette = now()
    private var paletteAt = 0L
    private var mood = Mood.WAIT
    private var weather = Weather.CLEAR
    private var moodSince = 0L
    private var poked = 0L
    private var grow = 1f
    private var queue = emptyList<Drawable>()
    private var arrived = 0L
    private var flight = 0L
    private var last = 0L
    private val moving = context.motion()
    // How far each kind of weather has faded in
    private var storm = 0f; private var fog = 0f; private var night = 0f; private var rays = 0f; private var rain = 0f; private var scaled = 1f

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    private fun now(): Palette { val c = Calendar.getInstance(); return Palette.at(c.get(Calendar.HOUR_OF_DAY) + c.get(Calendar.MINUTE) / 60f, context.isDark()) }

    /**
     * [grow] is the flame's size, [queue] who gets the next message: the first one large, the one after that small.
     * [next] is true when somebody new has moved up, [flies] when their message has just left.
     */
    fun show(mood: Mood, weather: Weather, grow: Float = 1f, queue: List<Drawable> = emptyList(), next: Boolean = false, flies: Boolean = false) {
        val time = SystemClock.uptimeMillis()
        if (mood != this.mood || moodSince == 0L) moodSince = time
        if (next) arrived = time
        if (flies) flight = time
        val first = last == 0L
        this.mood = mood; this.weather = weather; this.grow = grow; this.queue = queue
        if (first || !moving) settle(1f)
        invalidate()
    }

    private fun settle(k: Float) {
        fun go(v: Float, on: Boolean) = v + ((if (on) 1f else 0f) - v) * k
        storm = go(storm, weather == Weather.RAIN || weather == Weather.CLOUDY); rain = go(rain, weather == Weather.RAIN); fog = go(fog, weather == Weather.FOG)
        night = go(night, weather == Weather.NIGHT); rays = go(rays, mood == Mood.DONE && size == Size.BIG); scaled += (grow - scaled) * k
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), inset + (size.height * d).toInt())
    override fun onWindowFocusChanged(focus: Boolean) { super.onWindowFocusChanged(focus); if (focus) { last = SystemClock.uptimeMillis(); invalidate() } }

    @SuppressLint("ClickableViewAccessibility")   // only a joke: the flame hops when it is touched
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val (x, y, w) = flame()
        val inside = size == Size.BIG && e.x in x..x + w && e.y in y..y + w * Flame.H / Flame.W
        if (inside && e.action == MotionEvent.ACTION_UP) { poked = SystemClock.uptimeMillis(); invalidate() }
        return inside
    }

    private fun flame(): Triple<Float, Float, Float> = when (size) {
        Size.BIG -> Triple(width / 2f - 71 * d, inset + 4 * d, 142 * d)
        Size.SMALL -> Triple(width * .5f, inset + 4 * d, 62 * d)
        Size.TALL -> Triple(width / 2f - 102 * d, inset + 26 * d, 204 * d)
    }

    // ── Drawing ──
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sky = Paint(); private val stormy = Paint(); private val foggy = Paint(); private val nightly = Paint()
    private val beam = Paint(Paint.ANTI_ALIAS_FLAG); private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private var painted: Any? = null

    private fun prepare() {
        val time = SystemClock.uptimeMillis()
        if (time - paletteAt > 30_000) { palette = now(); paletteAt = time }
        val key = listOf(palette, height, width)
        if (painted == key) return
        painted = key
        val bottom = height - 6 * d; val dark = palette.dark
        fun shade(stop: Float, vararg c: Int) = LinearGradient(0f, 0f, 0f, bottom, c, floatArrayOf(0f, stop, .9f), Shader.TileMode.CLAMP)
        sky.shader = shade(.52f, palette.sky[0], palette.sky[1], palette.sky[2])
        stormy.shader = if (dark) shade(.55f, 0xFF18212F.toInt(), 0xFF3A485E.toInt(), 0xFF69727F.toInt()) else shade(.55f, 0xFF7C95B5.toInt(), 0xFFB1C1D3.toInt(), 0xFFE3E7EB.toInt())
        foggy.shader = if (dark) shade(.55f, 0xFF1B1F28.toInt(), 0xFF40464F.toInt(), 0xFF6E7075.toInt()) else shade(.55f, 0xFFA7B1C0.toInt(), 0xFFCDD3DB.toInt(), 0xFFEDEDEC.toInt())
        nightly.shader = shade(.52f, 0xFF070F26.toInt(), 0xFF152C5E.toInt(), 0xFF5575AB.toInt())
        val r = 228 * d
        // Fifteen rays as a shader: turning a path this large would be cut into triangles again for every frame.
        val rays = SweepGradient(0f, 0f, IntArray(60) { if (it % 4 in 1..2) -1 else 0x00FFFFFF }, FloatArray(60) { it / 4 / 15f + floatArrayOf(0f, .002f, .023f, .025f)[it % 4] })
        beam.shader = ComposeShader(rays, RadialGradient(0f, 0f, r, 0x70FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP), PorterDuff.Mode.DST_IN)
        glow.shader = RadialGradient(0f, 0f, 1f, if (dark) 0x80FF8A3C.toInt() else 0x59FF8A2E, 0x00FF8A2E, Shader.TileMode.CLAMP)
    }

    /** Text on the sky changes with the weather too. */
    fun clockColor() = when (weather) { Weather.NIGHT -> -1; Weather.CLEAR -> palette.clock; else -> if (palette.dark) -1 else 0xFF141C2B.toInt() }
    fun titleColor() = when (weather) { Weather.NIGHT -> -1; Weather.CLEAR -> palette.title; else -> if (palette.dark) -1 else 0xFF141C2B.toInt() }

    override fun onDraw(c: Canvas) {
        val time = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0f else ((time - last) / 1000f).coerceAtMost(.1f)
        last = time
        if (moving) settle(1 - exp(-5 * dt))
        prepare()
        val t = if (moving) time % 7_200_000 / 1000f else -1f
        val x = width / 360f; val w = width.toFloat(); val dark = palette.dark

        c.drawPaint(fill.apply { shader = null; color = palette.ground })
        val bottom = height - 6 * d
        c.drawRect(0f, 0f, w, bottom, sky)
        for ((p, a) in arrayOf(stormy to storm, foggy to fog, nightly to night)) if (a > .01f) { p.alpha = (a * 255).toInt(); c.drawRect(0f, 0f, w, bottom, p) }

        val stars = maxOf(palette.stars * (1 - maxOf(storm, fog)), night)
        if (stars > .01f) STARS.forEachIndexed { i, s ->
            fill.color = alpha(-1, stars * if (t < 0) .9f else 1 - .8f * Flame.wave(t + i * .37f, 2.6f))
            c.drawCircle(s[0] * x, inset * .5f + s[1] * d * (if (size == Size.SMALL) .6f else 1f), s[2] * d, fill)
        }

        val away = maxOf(storm, fog)
        if (rays > .01f) c.at { translate(w / 2, inset + 52 * d); if (t >= 0) rotate(t * 9); beam.alpha = (rays * 140).toInt(); drawCircle(0f, 0f, 228 * d, beam) }
        if (away < .99f) {
            val rise = Palette.height(palette.orbit)
            var cx = (if (size == Size.SMALL) 165f else 37 + palette.orbit.coerceAtMost(1f) * 280) * x
            var cy = inset + (if (size == Size.SMALL) 17f else 85 - 62 * rise) * d
            var r = (if (size == Size.SMALL) 15 else 23) * d
            cx += (w / 2 - cx) * rays; cy += (inset + 74 * d - cy) * rays; r += (62 * d - r) * rays
            fill.color = alpha(mix(palette.sun, 0xFFF4EBD0.toInt(), night), 1 - away)
            c.drawCircle(cx, cy + away * 70 * d, r, fill)
        }

        val cloud = mix(mix(palette.cloud, if (dark) 0xFF4B596E.toInt() else 0xFF62788F.toInt(), storm), if (dark) 0xFF565C67.toInt() else 0xFFE6E9ED.toInt(), fog).let { mix(it, 0x2EFFFFFF, night) }
        fun drift(left: Float, period: Float) = if (t < 0) left else if (mood == Mood.RUN && size == Size.BIG) ((left + 380 - t % 2.4f / 2.4f * 580) + 580) % 580 - 180 else left - 16 + 34 * Flame.wave(t, period * 2)
        cloud(c, cloud, drift(if (size == Size.SMALL) 266f else 252f, 17f) * x, inset + (if (size == Size.SMALL) -4 else 10) * d, if (size == Size.SMALL) 70f else 92f)
        if (size != Size.SMALL) cloud(c, cloud, drift(8f, 23f) * x, inset + 58 * d, 66f)

        if (rain > .01f) {
            fill.color = alpha(if (dark) 0xFF9DBCE2.toInt() else 0xFF3F6FA6.toInt(), .7f * rain)
            for (i in 0 until 16) c.at {
                translate((8 + i * 22.5f) * x, ((40 + i * 37 % 90) + if (t < 0) 0f else -70 + 220 * ((t / .75f + i * .31f) % 1)) * d)
                rotate(12f); drawRoundRect(0f, 0f, 2.5f * d, 15 * d, 2 * d, 2 * d, fill)
            }
        }
        if (size == Size.SMALL) flameAt(c, t, time, mood)   // it peeks over the hills
        hills(c, t)
        if (size != Size.SMALL) stage(c, t, time)
        if (moving && isShown && hasWindowFocus()) postInvalidateDelayed(if (time - moodSince < 1200 || time - poked < 1200 || time - arrived < 500 || time - flight < 900) 8 else 26)
    }

    private fun cloud(c: Canvas, color: Int, left: Float, top: Float, width: Float) = c.at { translate(left, top); (width * d / 116).let { scale(it, it) }; fill.color = color; drawPath(CLOUD, fill) }

    private fun hills(c: Canvas, t: Float) = c.at {
        val h = size.hills * d
        translate(-3 * d, height + d - h); scale((width + 6 * d) / 360, h / 110)
        fun tone(day: Int, moon: Int): Int {
            val grey = (Palette.light(day).let { Math.pow(it, 1 / 2.2) } * 255).toInt().let { 0xFF shl 24 or (it shl 16) or (it shl 8) or it }
            return mix(mix(mix(day, mix(mix(day, grey, .65f), 0xFF000000.toInt(), .12f), storm), grey, fog), moon, night)
        }
        fun sway(period: Float, path: Path, color: Int) = at {
            val k = if (t < 0) 0f else Flame.wave(t, period * 2)
            translate(-10 - 4 * k, 4 * k); scale(1.07f, 1f); fill.color = color; drawPath(path, fill)
        }
        sway(11f, HILL1, tone(palette.dunes[0], if (palette.dark) 0xFF1B356A.toInt() else 0xFF6E8FC4.toInt()))
        sway(8f, HILL2, tone(palette.dunes[1], if (palette.dark) 0xFF13264E.toInt() else 0xFFAFC5E6.toInt()))
        fill.color = palette.ground; drawPath(HILL3, fill)
    }

    private fun flameAt(c: Canvas, t: Float, time: Long, mood: Mood) {
        val (x, y, w) = flame()
        val start = if (time - poked < 1200) poked else moodSince
        c.at { translate(x, y); scale(scaled, scaled, w / 2, w * Flame.H / Flame.W); Flame.draw(c, w, mood, t, (time - start) / 1000f, clockColor()) }
    }

    /** Home: the flame with its glow, embers and sparks, and the message flying to whoever is next. */
    private fun stage(c: Canvas, t: Float, time: Long) {
        val (x, y, w) = flame(); val mx = x + w / 2; val h = w * Flame.H / Flame.W; val my = y + h * .56f
        val fun_ = time - poked < 1200 && moving
        val shown = if (fun_) Mood.DONE else mood
        if (mood != Mood.OUT) c.at {
            val k = if (t < 0) 0f else Flame.wave(t, 1.3f)
            translate(mx, y + h - 7 * d); scale(115 * d * (1 + .08f * k), 23 * d * (1 + .15f * k)); glow.alpha = if (mood == Mood.OFF) 115 else (255 - 64 * k).toInt(); drawCircle(0f, 0f, 1f, glow)
        }
        flameAt(c, t, time, shown)
        if (t >= 0 && mood != Mood.OUT && mood != Mood.OFF) EMBERS.forEachIndexed { i, e ->
            val k = ((t - e[2]) / 3.4f).let { it - Math.floor(it.toDouble()).toFloat() }
            fill.color = alpha(if (i % 2 == 0) 0xFFFFB03A.toInt() else Palette.FLAME, if (k < .18f) k / .18f else 1 - (k - .18f) / .82f)
            c.drawCircle(mx + e[0] * (.6f + .75f * k) * d, my + (30 - 158 * k) * d, (if (i % 2 == 0) 3 else 2) * (1 - .7f * k) * d, fill)
        }
        if (shown == Mood.DONE) SPARKS.forEachIndexed { i, s ->
            val k = if (t < 0) 1f else Flame.spring(((time - (if (fun_) poked else moodSince)) - i * 9) / 600f)
            fill.color = when (i % 3) { 0 -> 0xFFFFC23D.toInt(); 1 -> Palette.FLAME; else -> -1 }
            if (k > 0) c.drawCircle(mx + s[0] * k * d, my + s[1] * k * d, 5 * d * k.coerceIn(.4f, 1f), fill)
        }
        if (mood == Mood.RUN) queue(c, t, time, mx)
    }

    private fun queue(c: Canvas, t: Float, time: Long, mx: Float) {
        val age = if (t < 0) 9f else (time - arrived) / 1000f; val out = if (t < 0) 9f else (time - flight) / 1000f
        fun person(i: Int, cx: Float, cy: Float, r: Float, ring: Boolean) {
            val p = queue.getOrNull(i) ?: return
            if (ring) { fill.color = palette.ground; c.drawCircle(cx, cy, r + 4 * d, fill) }
            p.setBounds((cx - r).toInt(), (cy - r).toInt(), (cx + r).toInt(), (cy + r).toInt()); p.draw(c)
        }
        val k = Flame.spring(age / .42f); val bump = if (out in .52f.. .82f) 1 + .12f * sin((out - .52f) / .3f * PI).toFloat() else 1f
        val top = inset + 4 * d
        person(1, mx + (151 + 30 * (1 - k)) * d, top + (27 - 10 * (1 - k)) * d, 17 * d * k.coerceAtLeast(.1f), false)
        person(0, mx + (116 + 26 * (1 - k)) * d, top + (76 - 30 * (1 - k)) * d, 32 * d * (.5f + .5f * k) * bump, true)
        val f = (out - .1f) / .5f
        if (f in 0f..1f) c.at {
            val e = f * f
            translate(mx + (60 - 60 * (1 - e) + 48 * e) * d, top + (68 + 40 * (1 - e)) * d); rotate(12 + 18 * e); (28 * d / 32 * (.4f + .6f * sin(PI * f).toFloat())).let { scale(it, it) }
            val a = if (f < .25f) f / .25f else if (f > .8f) (1 - f) / .2f else 1f
            fill.color = alpha(-1, a); drawPath(PLANE1, fill); fill.color = alpha(0xFFC9E4FF.toInt(), a); drawPath(PLANE2, fill)
        }
    }

    private companion object {
        val CLOUD = Flame.svg("M34 60C14 60 4 48 6 36C8 24 20 18 30 21C34 8 48 1 62 5C73 8 80 16 82 25C94 22 108 28 109 42C110 54 100 60 88 60Z")
        val HILL1 = Flame.svg("M0 46C60 8 120 20 176 44C232 68 300 70 360 26L360 110L0 110Z")
        val HILL2 = Flame.svg("M0 40C70 74 130 78 196 50C262 22 310 12 360 40L360 110L0 110Z")
        val HILL3 = Flame.svg("M0 84C90 40 250 40 360 78L360 112L0 112Z")
        val PLANE1 = Flame.svg("M2 14L30 2L20 30L14 18Z"); val PLANE2 = Flame.svg("M14 18L30 2L20 30Z")
        val STARS = arrayOf(28 to 52, 70 to 30, 112 to 64, 46 to 96, 250 to 40, 300 to 72, 330 to 34, 222 to 24, 338 to 110, 16 to 128, 160 to 18, 276 to 120)
            .mapIndexed { i, (x, y) -> floatArrayOf(x.toFloat(), y.toFloat(), floatArrayOf(1.6f, 1.1f, 1.3f, 1f, 1.8f, 1.2f)[i % 6]) }
        val EMBERS = arrayOf(floatArrayOf(-46f, -30f, 0f), floatArrayOf(38f, -52f, 1.1f), floatArrayOf(-22f, -86f, 2f), floatArrayOf(56f, -8f, .6f), floatArrayOf(14f, -100f, 1.6f), floatArrayOf(-62f, -64f, 2.5f), floatArrayOf(66f, -78f, 3f))
        val SPARKS = arrayOf(floatArrayOf(-112f, -6f), floatArrayOf(-96f, -62f), floatArrayOf(-44f, -92f), floatArrayOf(52f, -92f), floatArrayOf(94f, -60f), floatArrayOf(116f, -8f), floatArrayOf(104f, 46f), floatArrayOf(-104f, 46f))
    }
}

/** Confetti over the whole screen, once, when everyone has got their message. */
@SuppressLint("ViewConstructor")
class Confetti(context: Context, private val palette: Palette, private val over: () -> Unit) : View(context) {
    private val start = SystemClock.uptimeMillis()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density; val t = (SystemClock.uptimeMillis() - start) / 1000f
        if (t > 3.3f) { post(over); return }
        for (i in 0 until 26) {
            val k = (t - i * .071f % .9f) / 2.3f
            if (k !in 0f..1f) continue
            paint.color = alpha(intArrayOf(0xFFFFC23D.toInt(), Palette.FLAME, palette.main, palette.soft)[i % 4], if (k < .85f) 1f else (1 - k) / .15f)
            c.at {
                translate((i * 53 + 17) % 352 / 352f * width + (if (i % 2 == 0) 1 else -1) * (10 + i * 7 % 30) * k * d, (-20 * d) + height * 1.05f * (k * .5f + k * k * .5f))
                rotate((200 + i * 67 % 400) * k); drawRoundRect(-4 * d, -6 * d, 4 * d, 6 * d, 2 * d, 2 * d, paint)
            }
        }
        postInvalidateOnAnimation()
    }
}
