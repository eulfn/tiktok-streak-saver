package com.fen.loid

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/** Small helpers over plain framework views; they replace a UI toolkit dependency. */
fun Context.dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
private val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
const val FILL = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.rounded(color: Int, radius: Int = 16) = GradientDrawable().apply { setColor(getColor(color)); cornerRadius = dp(radius).toFloat() }

fun Context.column(gap: Int = 0, block: LinearLayout.() -> Unit = {}) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    spacing(gap)
    block()
}

fun Context.row(gap: Int = 0, block: LinearLayout.() -> Unit = {}) = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    spacing(gap)
    block()
}

private fun LinearLayout.spacing(gap: Int) {
    if (gap == 0) return
    dividerDrawable = GradientDrawable().apply { setSize(dp(gap), dp(gap)) }
    showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
}
private fun View.dp(v: Int) = context.dp(v)

fun Context.card(gap: Int = 8, block: LinearLayout.() -> Unit) = column(gap) {
    background = rounded(R.color.card)
    setPadding(dp(16), dp(14), dp(16), dp(14))
    block()
}

fun Context.text(value: CharSequence, size: Int = 14, color: Int = R.color.text, bold: Boolean = false) = TextView(this).apply {
    text = value; textSize = size.toFloat(); setTextColor(getColor(color)); if (bold) typeface = medium
}
fun Context.muted(value: CharSequence, size: Int = 13) = text(value, size, R.color.muted)

fun Context.button(label: String, color: Int = R.color.primary, onClick: () -> Unit) = Button(this, null, 0).apply {
    val filled = color == R.color.primary
    text = label; isAllCaps = false; typeface = medium; textSize = 14f; gravity = Gravity.CENTER
    minHeight = dp(48); setPadding(dp(16), 0, dp(16), 0)
    setTextColor(getColor(if (filled) R.color.on_primary else color))
    background = RippleDrawable(ColorStateList.valueOf(0x33888888), rounded(if (filled) R.color.primary else R.color.field, 24), null)
    setOnClickListener { onClick() }
}

fun Context.field(value: String, hint: String, lines: Int = 1) = EditText(this).apply {
    setText(value); this.hint = hint; textSize = 15f; background = rounded(R.color.field, 12)
    setTextColor(getColor(R.color.text)); setHintTextColor(getColor(R.color.muted)); setPadding(dp(12), dp(12), dp(12), dp(12))
    inputType = InputType.TYPE_CLASS_TEXT or if (lines > 1) InputType.TYPE_TEXT_FLAG_MULTI_LINE else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    minLines = lines
}

@Suppress("UseSwitchCompatOrMaterialCode")
fun Context.toggle(title: String, detail: String, on: Boolean, change: (Boolean) -> Unit) = Switch(this).apply {
    text = android.text.SpannableStringBuilder(title).append("\n").append(detail, android.text.style.ForegroundColorSpan(getColor(R.color.muted)), 0)
    textSize = 14f; setTextColor(getColor(R.color.text)); isChecked = on; minHeight = dp(48)
    setOnCheckedChangeListener { _, v -> change(v) }
}

fun LinearLayout.addWide(v: View) = addView(v, LinearLayout.LayoutParams(0, WRAP, 1f))
fun LinearLayout.addFull(v: View) = addView(v, LinearLayout.LayoutParams(FILL, WRAP))

fun Activity.ask(title: String, message: String, yes: String, action: () -> Unit) {
    AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton(yes) { _, _ -> action() }.setNegativeButton("Cancel", null).show()
}
fun Activity.tell(title: String, message: String) { AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("OK", null).show() }

fun Activity.prompt(title: String, vararg fields: Pair<String, String>, save: (List<String>) -> Unit) {
    val inputs = fields.map { (hint, value) -> field(value, hint) }
    val body = FrameLayout(this).apply { setPadding(dp(20), dp(12), dp(20), 0); addView(column(8) { inputs.forEach { addFull(it) } }) }
    AlertDialog.Builder(this).setTitle(title).setView(body).setNegativeButton("Cancel", null)
        .setPositiveButton("Save") { _, _ -> save(inputs.map { it.text.toString().trim() }) }.show()
}
