package dev.watchlab.netcore

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

object Ui {
    const val FG = 0xFFFFFFFF.toInt()
    const val DIM = 0xFFAAAAAA.toInt()
    const val GOOD = 0xFF66BB6A.toInt()
    const val WARN = 0xFFFFCA28.toInt()
    const val BAD = 0xFFEF5350.toInt()
    const val CARD = 0xFF1C1C1C.toInt()

    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newCachedThreadPool()

    fun bg(f: () -> Unit) {
        pool.execute {
            try {
                f()
            } catch (t: Throwable) {
                Log.e("netapps", "background task failed", t)
            }
        }
    }

    fun ui(f: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) f() else main.post(f)
    }

    fun later(ms: Long, f: Runnable) = main.postDelayed(f, ms)
    fun cancel(f: Runnable) = main.removeCallbacks(f)

    fun isWatch(ctx: Context) = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_WATCH)

    fun color(l: Level) = when (l) {
        Level.GOOD -> GOOD
        Level.INFO -> DIM
        Level.WARN -> WARN
        Level.BAD -> BAD
    }

    fun time(ms: Long = System.currentTimeMillis()): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
}

/**
 * One scrolling column, built in code. Adapts padding and text size to round watch screens
 * vs. phones, and makes the watch crown (rotary input) scroll.
 */
class Screen(private val act: Activity, val accent: Int, private val title: String) {
    val watch = Ui.isWatch(act)
    private val density = act.resources.displayMetrics.density
    private val scale = if (watch) 1f else 1.2f
    val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
    val scroll = ScrollView(act).apply {
        setBackgroundColor(Color.BLACK)
        isFocusableInTouchMode = true
        addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    init {
        val w = act.resources.displayMetrics.widthPixels
        val h = act.resources.displayMetrics.heightPixels
        if (watch) col.setPadding((w * 0.11).toInt(), (h * 0.13).toInt(), (w * 0.11).toInt(), (h * 0.3).toInt())
        else col.setPadding(dp(18f), dp(36f), dp(18f), dp(48f))
        scroll.setOnGenericMotionListener { _, e ->
            if (e.action == MotionEvent.ACTION_SCROLL && e.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
                val delta = -e.getAxisValue(MotionEvent.AXIS_SCROLL) * ViewConfiguration.get(act).scaledVerticalScrollFactor
                scroll.smoothScrollBy(0, delta.roundToInt())
                true
            } else false
        }
        act.setContentView(scroll)
        scroll.requestFocus()
    }

    fun dp(v: Float) = (v * density).toInt()

    fun clear() = col.removeAllViews()

    fun header(sub: String? = null): TextView {
        val t = text(title, 17f, accent, bold = true)
        if (sub != null) text(sub, 11f, Ui.DIM)
        return t
    }

    fun text(s: CharSequence, sp: Float = 13f, color: Int = Ui.FG, bold: Boolean = false, center: Boolean = true): TextView {
        val tv = TextView(act).apply {
            text = s
            textSize = sp * scale
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            gravity = if (center) Gravity.CENTER_HORIZONTAL else Gravity.START
            setPadding(0, dp(2f), 0, dp(2f))
        }
        col.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return tv
    }

    private fun pill(label: String, color: Int, onClick: () -> Unit): TextView = TextView(act).apply {
        text = label
        textSize = 13f * scale
        setTextColor(Color.BLACK)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
        background = GradientDrawable().apply { cornerRadius = dp(40f).toFloat(); setColor(color) }
        setOnClickListener { onClick() }
    }

    fun button(label: String, color: Int = accent, onClick: () -> Unit): TextView {
        val b = pill(label, color, onClick)
        col.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })
        return b
    }

    /** A row of small buttons (keep to two on the watch). */
    fun buttons(vararg items: Pair<String, () -> Unit>): LinearLayout {
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        items.forEachIndexed { i, (label, f) ->
            row.addView(pill(label, accent, f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) leftMargin = dp(6f)
            })
        }
        col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })
        return row
    }

    /** A card with an icon, a main line and a dim second line. */
    fun row(icon: String?, primary: CharSequence, secondary: CharSequence? = null, color: Int = Ui.FG, onClick: (() -> Unit)? = null): LinearLayout {
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
            background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(Ui.CARD) }
            if (onClick != null) setOnClickListener { onClick() }
        }
        if (icon != null) card.addView(TextView(act).apply {
            text = icon
            textSize = 16f * scale
            setTextColor(color)
            setPadding(0, 0, dp(8f), 0)
        })
        val texts = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(act).apply {
            text = primary
            textSize = 13.5f * scale
            setTextColor(color)
            maxLines = 2
        })
        if (!secondary.isNullOrEmpty()) texts.addView(TextView(act).apply {
            text = secondary
            textSize = 11f * scale
            setTextColor(Ui.DIM)
            maxLines = 4
        })
        card.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) })
        return card
    }

    fun edit(hint: String, value: String?, password: Boolean = false): EditText {
        val e = EditText(act).apply {
            this.hint = hint
            setText(value ?: "")
            textSize = 13f * scale
            setTextColor(Ui.FG)
            setHintTextColor(Ui.DIM)
            isSingleLine = true
            inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        col.addView(e, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return e
    }

    fun space(h: Float = 6f) {
        col.addView(View(act), LinearLayout.LayoutParams(1, dp(h)))
    }

    fun add(v: View, heightDp: Float) {
        col.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)).apply { topMargin = dp(4f) })
    }
}
