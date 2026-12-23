package com.fen.loid

import android.animation.AnimatorInflater
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.InputType
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.fen.loid.Flame.at

/** The colours in use right now. The screen sets them before it builds its views. */
var look = Palette.at(12f, false)

/** Nunito (SIL Open Font License), one variable file reduced to Latin letters and the weights 600 to 800. */
object Fonts {
    private val made = HashMap<Int, Typeface>()
    fun get(c: Context, weight: Int): Typeface = made.getOrPut(weight) {
        if (Build.VERSION.SDK_INT >= 26) Typeface.Builder(c.assets, "nunito.ttf").setFontVariationSettings("'wght' $weight").build() ?: Typeface.DEFAULT
        else Typeface.create(Typeface.createFromAsset(c.assets, "nunito.ttf"), if (weight > 700) Typeface.BOLD else Typeface.NORMAL)
    }
}

const val FILL = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.isDark() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
fun Context.dp(v: Int) = (v * resources.displayMetrics.density + .5f).toInt()
fun Context.rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
/** A rounded shape that shows touches. */
fun Context.touchable(color: Int, radius: Int) = RippleDrawable(ColorStateList.valueOf(Palette.alpha(look.ink, .12f)), rounded(color, radius), rounded(-1, radius))

// ── Layout ──
fun Context.column(gap: Int = 0, block: LinearLayout.() -> Unit = {}) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; spacing(gap); block() }
fun Context.row(gap: Int = 0, block: LinearLayout.() -> Unit = {}) = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; spacing(gap); block() }
private fun LinearLayout.spacing(gap: Int) {
    if (gap == 0) return
    dividerDrawable = GradientDrawable().apply { setSize(context.dp(gap), context.dp(gap)) }
    showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
}
/** Lines that belong together. */
fun Context.group(block: LinearLayout.() -> Unit) = column { background = rounded(look.card, 20); clipToOutline = true; block() }
fun LinearLayout.addWide(v: View) = addView(v, LinearLayout.LayoutParams(0, WRAP, 1f))
fun LinearLayout.addFull(v: View, top: Int = 0) = addView(v, LinearLayout.LayoutParams(FILL, WRAP).apply { topMargin = context.dp(top) })

/** Tells screen readers that a plain view is a button. */
fun <T : View> T.asButton(onClick: () -> Unit): T = apply {
    setOnClickListener { onClick() }
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(host, info); info.className = Button::class.java.name }
    }
}

// ── Text ──
fun Context.text(value: CharSequence, size: Int = 16, color: Int = look.ink, weight: Int = 600) = TextView(this).apply {
    text = value; textSize = size.toFloat(); setTextColor(color); typeface = Fonts.get(context, weight); fontFeatureSettings = "tnum"
}
fun Context.muted(value: CharSequence, size: Int = 14) = text(value, size, look.muted)
fun Context.title(value: CharSequence, size: Int = 28, color: Int = look.ink) = text(value, size, color, 800).apply {
    setLineSpacing(0f, .85f); includeFontPadding = false; letterSpacing = -.015f; breakStrategy = Layout.BREAK_STRATEGY_BALANCED
    if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
}
fun <T : TextView> T.oneLine(): T = apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
fun Context.icon(id: Int, size: Int, color: Int) = ImageView(this).apply { setImageResource(id); setColorFilter(color); layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)) }

// ── Controls ──
enum class Kind { MAIN, QUIET, DANGER }

fun Context.go(label: String, kind: Kind = Kind.MAIN, onClick: () -> Unit) = Button(this, null, 0).apply {
    val back = when (kind) { Kind.MAIN -> look.main; Kind.QUIET -> look.line; Kind.DANGER -> look.error }
    text = label; textSize = 16f; typeface = Fonts.get(context, 800); isAllCaps = false; gravity = Gravity.CENTER
    minHeight = dp(56); setPadding(dp(16), dp(8), dp(16), dp(8))
    setTextColor(when (kind) { Kind.MAIN -> look.onMain; Kind.QUIET -> look.ink; Kind.DANGER -> Palette.on(back) })
    background = touchable(back, 18)
    stateListAnimator = AnimatorInflater.loadStateListAnimator(context, R.animator.press)
    setOnClickListener { onClick() }
}

/** A setting or action: icon, name, then its value or an arrow. */
fun Context.line(icon: Int, title: String, value: String = "", detail: String = "", arrow: Boolean = true, danger: Boolean = false, onClick: () -> Unit) = row(14) {
    minimumHeight = dp(56); setPadding(dp(16), dp(8), dp(16), dp(8)); background = touchable(look.card, 0)
    addView(icon(icon, 22, if (danger) look.error else look.main))
    addWide(column { addFull(text(title, color = if (danger) look.error else look.ink)); if (detail.isNotEmpty()) addFull(muted(detail)) })
    if (value.isNotEmpty()) addView(text(value, color = look.muted).oneLine().apply { maxWidth = dp(130) })
    if (arrow) addView(icon(R.drawable.i_caret_right, 16, look.muted))
    asButton(onClick)
}

@SuppressLint("UseSwitchCompatOrMaterialCode")   // no support library in this app
fun Context.knob(on: Boolean, change: (Boolean) -> Unit) = Switch(this).apply {
    fun pill(color: Int) = rounded(color, 14).apply { setSize(dp(48), dp(28)) }
    val off = if (look.dark) 0xFF6B7482.toInt() else 0xFF8C919C.toInt()
    thumbTintList = null; trackTintList = null
    trackDrawable = StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_checked), pill(look.main)); addState(intArrayOf(), pill(off)) }
    // Not an InsetDrawable: a switch makes its track smaller by those insets, and the knob would hide the end of it.
    fun dot(color: Int) = LayerDrawable(arrayOf(rounded(color, 11).apply { setSize(dp(22), dp(22)) })).apply { setLayerInset(0, dp(3), dp(3), dp(3), dp(3)) }
    thumbDrawable = StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_checked), dot(look.onMain)); addState(intArrayOf(), dot(-1)) }
    switchMinWidth = dp(48); showText = false; background = null; isChecked = on
    setOnCheckedChangeListener { _, v -> change(v) }
}

/** The whole line is the switch, so there is one thing to touch and one thing to read out. */
fun Context.flip(icon: Int, title: String, on: Boolean, detail: String = "", change: (Boolean) -> Unit) = knob(on, change).apply {
    text = SpannableStringBuilder(title).apply {
        if (detail.isNotEmpty()) { val at = length + 1; append("\n").append(detail); setSpan(ForegroundColorSpan(look.muted), at, length, 0); setSpan(AbsoluteSizeSpan((14 * textScale()).toInt()), at, length, 0) }
    }
    textSize = 16f; setTextColor(look.ink); typeface = Fonts.get(context, 600); gravity = Gravity.CENTER_VERTICAL
    minHeight = dp(56); setPadding(dp(16), dp(8), dp(16), dp(8)); background = touchable(look.card, 0)
    compoundDrawablePadding = dp(14); switchPadding = dp(12)
    setCompoundDrawablesRelative(getDrawable(icon)!!.mutate().apply { setTint(look.main); setBounds(0, 0, dp(22), dp(22)) }, null, null, null)
}
/** Pixels per scaled text unit. */
fun Context.textScale() = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, resources.displayMetrics)

fun Context.choice(labels: List<String>, on: Int, pick: (Int) -> Unit) = row {
    background = rounded(look.card, 18); setPadding(dp(4), dp(4), dp(4), dp(4))
    labels.forEachIndexed { i, label ->
        addWide(text(label, color = if (i == on) look.onMain else look.ink, weight = if (i == on) 800 else 600).apply {
            gravity = Gravity.CENTER; minHeight = dp(48); isSelected = i == on; background = touchable(if (i == on) look.main else 0, 14)
            asButton { if (i != on) pick(i) }
        })
    }
}

fun Context.field(value: String, hint: String = "", max: Int = 200) = EditText(this).apply {
    setText(value); this.hint = hint; textSize = 16f; typeface = Fonts.get(context, 600); background = rounded(look.card, 16)
    setTextColor(look.ink); setHintTextColor(look.muted); highlightColor = look.soft; setPadding(dp(16), 0, dp(16), 0)
    if (Build.VERSION.SDK_INT >= 29) textCursorDrawable = rounded(look.main, 1).apply { setSize(dp(2), 0) }
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; isSingleLine = true; minHeight = dp(56)   // in this order: a single line resets the height
    filters = arrayOf(android.text.InputFilter.LengthFilter(max))
    setSelection(text.length)
}
fun LinearLayout.labelled(label: String, field: EditText): EditText {
    if (field.id == View.NO_ID) field.id = View.generateViewId()
    addFull(context.column(4) { addFull(context.muted(label).apply { setPadding(context.dp(4), 0, 0, 0); labelFor = field.id }); addFull(field) })
    return field
}

/** Puts small views next to each other and starts a new line when one is full. */
class Flow(context: Context, private val gap: Int = context.dp(8)) : ViewGroup(context) {
    override fun onMeasure(w: Int, h: Int) {
        for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w), MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
        setMeasuredDimension(MeasureSpec.getSize(w), place(MeasureSpec.getSize(w)) { _, _, _ -> })
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { place(r - l) { v, x, y -> v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight) } }
    private fun place(width: Int, put: (View, Int, Int) -> Unit): Int {
        var x = 0; var y = 0; var high = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (x > 0 && x + v.measuredWidth > width) { x = 0; y += high + gap; high = 0 }
            put(v, x, y); x += v.measuredWidth + gap; high = maxOf(high, v.measuredHeight)
        }
        return y + high
    }
}

/** A column of numbers that snaps to the one in the middle. */
@SuppressLint("ViewConstructor")
class Wheel(context: Context, count: Int, start: Int, unit: String, label: (Int) -> String = { "%02d".format(it) }) : ScrollView(context) {
    var value = start; private set
    private val step = context.dp(48)
    private var held = false
    private val settle = Runnable { if (!held) smoothScrollTo(0, value * step) }
    init {
        isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(context.dp(100))
        addView(context.column {
            setPadding(0, step * 2, 0, step * 2)
            repeat(count) { i ->
                addView(context.text(label(i), weight = 800).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, minOf(28 * context.textScale(), step * .8f)); gravity = Gravity.CENTER; contentDescription = "$i $unit"
                    asButton { value = i; settle.run() }
                }, LinearLayout.LayoutParams(FILL, step))
            }
        })
        setOnScrollChangeListener { _, _, y, _, _ -> value = ((y + step / 2) / step).coerceIn(0, count - 1); later() }
        post { scrollTo(0, start * step) }
    }
    private fun later() { removeCallbacks(settle); postDelayed(settle, 120) }
    override fun getTopFadingEdgeStrength() = 1f
    override fun getBottomFadingEdgeStrength() = 1f
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        held = e.actionMasked != MotionEvent.ACTION_UP && e.actionMasked != MotionEvent.ACTION_CANCEL
        parent.requestDisallowInterceptTouchEvent(held)   // or the sheet would scroll instead
        if (!held) later()
        return super.dispatchTouchEvent(e)
    }
}

/**
 * One day in the calendar. Good days in a row are one line, a miss breaks it, and a day that was only partly done is a ring.
 * [part] is how much of the day's messages went out, or null when there was nothing to do.
 */
@SuppressLint("ViewConstructor")
class Day(context: Context, private val number: String, private val good: Boolean, private val left: Boolean, private val right: Boolean,
    private val today: Boolean, part: Float?, private val bad: Boolean) : View(context) {
    var part = part; set(v) { if (field != v) { field = v; invalidate() } }
    var grow = 1f; set(v) { val n = v.coerceIn(0f, 1f); if (field != n) { field = n; invalidate() } }
    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = minOf(14 * context.textScale(), 22 * d); typeface = Fonts.get(context, if (today) 800 else if (part != null) 700 else 600) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3.5f * d; strokeCap = Paint.Cap.ROUND }
    private val bar = Path()
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val x = w / 2; val y = height / 2f; val part = part
        if (good) c.at {
            val r = 17 * d; val a = if (left) 0f else r; val b = if (right) 0f else r
            bar.rewind(); bar.addRoundRect(if (left) -1f else 4 * d, 5 * d, if (right) w + 1 else w - 4 * d, height - 5 * d, floatArrayOf(a, a, b, b, b, b, a, a), Path.Direction.CW)
            scale(grow, 1f, 0f, 0f); fill.color = look.soft; drawPath(bar, fill)
        } else if (part != null) {
            ring.color = look.line; c.drawCircle(x, y, 17 * d, ring)
            ring.color = if (today) if (bad) look.error else Palette.FLAME else look.main
            if (part > 0) c.drawArc(x - 17 * d, y - 17 * d, x + 17 * d, y + 17 * d, -90f, 360 * part.coerceAtMost(1f) * grow, false, ring)
        }
        if (good && today) return c.at { val k = Flame.spring(grow); translate(x - 18 * d, y - 23 * d); scale(k, k, 18 * d, 20 * d); Flame.draw(this, 36 * d, Flame.Mood.DONE) }
        fill.color = if (good) look.onSoft else if (today && bad) look.error else if (part != null) look.ink else look.muted
        c.drawText(number, x, y - (fill.ascent() + fill.descent()) / 2, fill)
    }
}

/** A panel that slides up from the bottom. It can be dragged or tapped away. */
class Sheet(private val a: Activity, private val build: LinearLayout.(Sheet) -> Unit) : Dialog(a, R.style.Sheet) {
    private val inside = a.column(12) { setPadding(a.dp(16), 0, a.dp(16), a.dp(20)) }
    private val panel = a.column()

    init {
        val limit = (a.resources.displayMetrics.heightPixels * .86f).toInt()
        panel.background = GradientDrawable().apply { setColor(look.ground); val r = a.dp(28).toFloat(); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
        panel.addFull(handle())
        panel.addFull(object : ScrollView(a) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec(if (MeasureSpec.getMode(h) == MeasureSpec.UNSPECIFIED) limit else minOf(limit, MeasureSpec.getSize(h)), MeasureSpec.AT_MOST))
        }.apply { isVerticalScrollBarEnabled = false; addView(inside) })
        setContentView(panel)
        window!!.run {
            setLayout(FILL, WRAP); setGravity(Gravity.BOTTOM); setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            if (Build.VERSION.SDK_INT >= 30) {
                // Reach behind the navigation bar, and stay above the keyboard.
                setDecorFitsSystemWindows(false); attributes = attributes.apply { fitInsetsTypes = 0 }
                panel.setOnApplyWindowInsetsListener { v, i -> v.setPadding(0, 0, 0, i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime()).bottom); i }
            }
        }
        redo()
    }

    /** Builds the content again, after a choice in the sheet changed it. */
    fun redo() { inside.removeAllViews(); inside.build(this) }

    @SuppressLint("ClickableViewAccessibility")   // dragging is an extra; Back and a tap outside close it too
    private fun handle() = object : View(a) {
        private var from = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = look.line }
        override fun onDraw(c: Canvas) { val d = context.dp(2).toFloat(); c.drawRoundRect(width / 2 - 9 * d, 4 * d, width / 2 + 9 * d, 6 * d, d, d, paint) }
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), context.dp(28))
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> from = e.rawY
                MotionEvent.ACTION_MOVE -> panel.translationY = (e.rawY - from).coerceAtLeast(0f)
                else -> if (panel.translationY > context.dp(72)) cancel() else panel.animate().translationY(0f)
            }
            return true
        }
    }
}
