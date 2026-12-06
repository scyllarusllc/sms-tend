package com.example.smstend

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The look of every screen, built in code like ADB Ease: midnight surfaces, mint accent, rounded cards with a thin
 * line, large headers, 48dp touch targets. No libraries.
 */
internal const val BG = 0xFF0A0F1D.toInt()
internal const val CARD = 0xFF161E31.toInt()
internal const val FIELD = 0xFF10182A.toInt()
internal const val LINE = 0xFF24324F.toInt()
internal const val MINT = 0xFF34D399.toInt()
internal const val ON_MINT = 0xFF04130C.toInt()
internal const val TEXT = 0xFFE7ECF5.toInt()
internal const val MUTED = 0xFFA4B0C7.toInt()
internal const val DANGER = 0xFFF87171.toInt()

internal fun Context.dp(value: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

internal fun Context.shape(color: Int, radius: Int, stroke: Boolean = false) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
    if (stroke) setStroke(dp(1), LINE)
}

internal fun Context.text(value: CharSequence, sizeSp: Float = 14f, bold: Boolean = false, color: Int = TEXT) =
    TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setLineSpacing(dp(3).toFloat(), 1f)
    }

internal fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

internal fun Context.row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

/** Adds a full-width child with a top margin. */
internal fun LinearLayout.add(view: View, topDp: Int = 0): View {
    addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = context.dp(topDp) })
    return view
}

/** A rounded card with a thin line, added to `parent`. */
internal fun Context.card(parent: LinearLayout, topDp: Int = 16, paddingDp: Int = 16): LinearLayout =
    column().apply {
        setPadding(dp(paddingDp), dp(paddingDp), dp(paddingDp), dp(paddingDp))
        background = shape(CARD, 24, true)
        parent.add(this, topDp)
    }

/** Large page title and a short muted line under it; with `action`, a round mint + button at the right of the title
 *  (the button is passed to `action`, e.g. to anchor a menu). */
internal fun Context.header(parent: LinearLayout, title: String, subtitle: String, actionLabel: String = "", action: ((View) -> Unit)? = null): TextView {
    if (action == null) parent.add(text(title, 34f, true)) else {
        val line = row()
        line.addView(text(title, 34f, true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        line.addView(text("+", 28f, true, ON_MINT).apply {
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape(MINT, 24), null)
            contentDescription = actionLabel
            if (Build.VERSION.SDK_INT >= 26) tooltipText = actionLabel
            setOnClickListener { action(it) }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        parent.add(line)
    }
    return text(subtitle, 14f, false, MUTED).also { parent.add(it, 4) }
}

/** Small mint capitals above a group, e.g. "CONVERSATIONS". */
internal fun Context.section(parent: LinearLayout, label: String, topDp: Int = 24) =
    parent.add(text(label.uppercase(), 12f, true, MINT), topDp)

/** A button: mint and dark text when `primary`, otherwise a card with a line. At least 48dp tall. */
internal fun Context.button(title: String, primary: Boolean, action: () -> Unit): TextView =
    text(title, 14f, true, if (primary) ON_MINT else TEXT).apply {
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = RippleDrawable(ColorStateList.valueOf(0x3034D399), shape(if (primary) MINT else CARD, 16, !primary), null)
        isFocusable = true
        setOnClickListener { action() }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
            }
        }
    }

internal fun Context.input(hint: String, value: String = "", type: Int = InputType.TYPE_CLASS_TEXT): EditText =
    EditText(this).apply {
        setSingleLine(true)
        setTextColor(TEXT)
        setHintTextColor(MUTED)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        this.hint = hint
        setText(value)
        minHeight = dp(52)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        background = shape(FIELD, 14, true)
        inputType = type
        typeface = Typeface.DEFAULT   // a password type switches the field to monospace; keep it like the others
    }

/** A label above an input, linked for screen readers. */
internal fun Context.labeledInput(parent: LinearLayout, label: String, value: String, hint: String, type: Int = InputType.TYPE_CLASS_TEXT): EditText {
    val l = text(label, 12f, true, MUTED)
    parent.add(l, 16)
    return input(hint, value, type).also { it.id = View.generateViewId(); l.labelFor = it.id; parent.add(it, 6) }
}

/** A small rounded count, mint for unread. */
internal fun Context.pill(value: String, mint: Boolean) = text(value, 12f, true, if (mint) ON_MINT else MUTED).apply {
    setPadding(dp(8), dp(1), dp(8), dp(1))
    background = shape(if (mint) MINT else FIELD, 99, !mint)
}

/** Keeps content clear of the status bar, navigation bar, cutout and keyboard (Android 15 draws edge to edge). */
internal fun Activity.fitSystemBars(root: View) {
    root.setOnApplyWindowInsetsListener { v, insets ->
        if (Build.VERSION.SDK_INT >= 30) {
            val s = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            v.setPadding(s.left, s.top, s.right, s.bottom)
        } else {
            @Suppress("DEPRECATION")
            v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
        }
        insets
    }
}

internal fun ago(ms: Long): CharSequence =
    DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)

/**
 * Delete with a way back: the caller hides the item at once, this bar offers Undo for a few seconds, then [show]'s
 * onCommit really deletes it. [flush] commits straight away (the screen is leaving), so nothing is left half-deleted.
 */
internal class UndoBar(private val activity: Activity, private val bottomDp: Int) {
    private val handler = Handler(Looper.getMainLooper())
    private var bar: View? = null
    private var onUndo: (() -> Unit)? = null
    private var onCommit: (() -> Unit)? = null
    private val timeout = Runnable { flush() }

    fun show(message: String, undo: () -> Unit, commit: () -> Unit) {
        flush()
        onUndo = undo; onCommit = commit
        val v = activity.row().apply {
            background = activity.shape(CARD, 16, true)
            setPadding(activity.dp(16), activity.dp(4), activity.dp(8), activity.dp(4))
            elevation = activity.dp(8).toFloat()
            addView(activity.text(message, 14f, false, TEXT), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(activity.text("Undo", 14f, true, MINT).apply {
                gravity = Gravity.CENTER
                minHeight = activity.dp(48); minWidth = activity.dp(64)
                setOnClickListener { undone() }
            })
        }
        bar = v
        (activity.findViewById<ViewGroup>(android.R.id.content) as FrameLayout).addView(v,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
                .apply { setMargins(activity.dp(16), 0, activity.dp(16), activity.dp(bottomDp)) })
        handler.postDelayed(timeout, 6000)
    }

    private fun undone() {
        handler.removeCallbacks(timeout)
        val undo = onUndo; onUndo = null; onCommit = null
        remove()
        undo?.invoke()
    }

    fun flush() {
        handler.removeCallbacks(timeout)
        val commit = onCommit; onUndo = null; onCommit = null
        remove()
        commit?.invoke()
    }

    private fun remove() { bar?.let { (it.parent as? ViewGroup)?.removeView(it) }; bar = null }
}
