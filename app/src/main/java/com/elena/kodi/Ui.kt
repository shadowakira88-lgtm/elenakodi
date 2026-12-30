package com.elena.kodi

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView

object Col {
    val BG_TOP = Color.parseColor("#000000")
    val BG_BOTTOM = Color.parseColor("#000000")
    val ACCENT = Color.parseColor("#6FA8DC")
    val ACCENT_DARK = Color.parseColor("#4A7FB0")
    val TEXT = Color.parseColor("#E6E6E6")
    val DIM = Color.parseColor("#A8A8A8")
    val BORDER = Color.parseColor("#A0A0A0")
    val LINE = Color.parseColor("#2A2A2A")
    val CARD = Color.parseColor("#F20B0F16")
    val SCRIM = Color.parseColor("#D9000000")
}

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

fun tv(c: Context, t: String, sp: Float = 16f, color: Int = Col.TEXT, bold: Boolean = false): TextView {
    val v = TextView(c)
    v.text = t
    v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
    v.setTextColor(color)
    if (bold) v.typeface = Typeface.DEFAULT_BOLD
    return v
}

fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeW: Int = 0): GradientDrawable {
    val g = GradientDrawable()
    g.setColor(color)
    g.cornerRadius = radius
    if (strokeW > 0) g.setStroke(strokeW, stroke)
    return g
}

fun bgGradient(): GradientDrawable =
    GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Col.BG_TOP, Col.BG_BOTTOM))

fun focusBg(c: Context): Drawable {
    fun hl(): Drawable {
        val g = GradientDrawable()
        g.setColor(Color.parseColor("#55000000")) // see-through so a wallpaper behind the row stays visible
        g.cornerRadius = c.dp(4).toFloat()
        g.setStroke(c.dp(2), Col.BORDER)
        return g
    }
    val s = StateListDrawable()
    s.addState(intArrayOf(android.R.attr.state_focused), hl())
    s.addState(intArrayOf(android.R.attr.state_pressed), hl())
    s.addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
    return s
}

@Suppress("DEPRECATION")
fun goImmersive(a: Activity) {
    a.window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        or View.SYSTEM_UI_FLAG_FULLSCREEN
        or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
    if (Build.VERSION.SDK_INT >= 28) {
        val lp = a.window.attributes
        lp.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        a.window.attributes = lp
    }
}

/** Baris yang boleh difokus (D-pad / gamepad). Butang A / Enter / Center = pilih. */
open class FocusRow(c: Context) : LinearLayout(c) {
    var onActivate: (() -> Unit)? = null
    var onSide: ((Int) -> Boolean)? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        isFocusable = true
        isClickable = true
        setPadding(c.dp(14), c.dp(9), c.dp(14), c.dp(9))
        background = focusBg(c)
        setOnClickListener { onActivate?.invoke() }
    }

    var focusScale = 1f
    var onFocus: ((Boolean) -> Unit)? = null

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        onFocus?.invoke(gainFocus)
        if (focusScale != 1f) {
            val t = if (gainFocus) focusScale else 1f
            animate().scaleX(t).scaleY(t).setDuration(140).start()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if ((event?.repeatCount ?: 0) == 0) performClick()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> if (onSide?.invoke(-1) == true) return true
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (onSide?.invoke(1) == true) return true
        }
        return super.onKeyDown(keyCode, event)
    }
}

/** ListView ala Kodi: pilihan terserlah dengan warna biru. */
class KodiList(c: Context) : ListView(c) {
    // Touch: first tap only highlights the row (the info panel shows its details), a second tap on
    // the same row opens it. Keypad: the highlighted row is "armed" too, so one tap opens it.
    private var armed = -1
    /** called when a row is picked by a first touch (the list's own selection callback is not reliable in touch mode) */
    var onPicked: ((Int) -> Unit)? = null
    private val taps = android.view.GestureDetector(c, object : android.view.GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapUp(e: MotionEvent): Boolean = true
    })

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val tap = taps.onTouchEvent(ev) && ev.actionMasked == MotionEvent.ACTION_UP
        if (!tap) return super.onTouchEvent(ev)
        val cancel = MotionEvent.obtain(ev)
        cancel.action = MotionEvent.ACTION_CANCEL
        super.onTouchEvent(cancel)
        cancel.recycle()
        val p = pointToPosition(ev.x.toInt(), ev.y.toInt())
        if (p >= 0 && adapter != null && adapter.isEnabled(p)) {
            if (p == armed) {
                val v = getChildAt(p - firstVisiblePosition)
                performItemClick(v, p, getItemIdAtPosition(p))
            } else {
                armed = p
                requestFocus()
                // keep the row where it is (setSelection would scroll it to the top of the list)
                setSelectionFromTop(p, getChildAt(p - firstVisiblePosition)?.top ?: 0)
                onPicked?.invoke(p)
            }
        }
        return true
    }

    init {
        divider = null
        dividerHeight = 0
        selector = focusBg(c)
        isFocusable = true
        isFocusableInTouchMode = true
        cacheColorHint = 0
        overScrollMode = OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
    }

    override fun setAdapter(adapter: android.widget.ListAdapter?) {
        armed = -1
        super.setAdapter(adapter)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode != KeyEvent.KEYCODE_BUTTON_A) {
            val r = super.onKeyDown(keyCode, event)
            armed = selectedItemPosition
            return r
        }
        if (keyCode == KeyEvent.KEYCODE_BUTTON_A && (event?.repeatCount ?: 0) == 0) {
            val p = selectedItemPosition
            val v = selectedView
            if (p >= 0 && v != null) {
                performItemClick(v, p, adapter.getItemId(p))
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}

class MaxHeightScroll(c: Context, private val maxH: Int) : ScrollView(c) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
    }
}

class SeekBarView(c: Context) : View(c) {
    var progress: Float = 0f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidate()
        }
    var onSeek: ((Float) -> Unit)? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val w = width.toFloat()
        val th = context.dp(4).toFloat()
        val cy = h / 2f
        p.color = Color.parseColor("#55FFFFFF")
        canvas.drawRoundRect(0f, cy - th / 2, w, cy + th / 2, th, th, p)
        p.color = Col.ACCENT
        canvas.drawRoundRect(0f, cy - th / 2, w * progress, cy + th / 2, th, th, p)
        canvas.drawCircle(w * progress, cy, context.dp(if (dragging) 10 else 7).toFloat(), p)
        if (isFocused) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = context.dp(2).toFloat()
            p.color = Color.WHITE
            canvas.drawCircle(w * progress, cy, context.dp(11).toFloat(), p)
            p.style = Paint.Style.FILL
        }
    }

    var dragging = false
        private set
    var onScrub: ((Float) -> Unit)? = null

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                progress = (e.x - paddingLeft) / (width - paddingLeft - paddingRight).coerceAtLeast(1)
                onScrub?.invoke(progress)
            }
            MotionEvent.ACTION_UP -> {
                dragging = false
                onSeek?.invoke(progress)
            }
            MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }
}

// ---------------------------------------------------------------- tetapan

class SettingItem(
    val title: String,
    val value: () -> String,
    val change: (Int) -> Unit,
    val focusable: Boolean = true,
    val adjustable: Boolean = true
)

fun toggleItem(title: String, get: () -> Boolean, set: (Boolean) -> Unit) =
    SettingItem(title, { if (get()) "On" else "Off" }, { set(!get()) })

fun choiceItem(title: String, options: List<String>, get: () -> Int, set: (Int) -> Unit) =
    SettingItem(title, { options.getOrElse(get()) { "?" } }, { d ->
        val n = options.size
        set(((get() + (if (d == 0) 1 else d)) % n + n) % n)
    })

fun numberItem(
    title: String, min: Int, max: Int, step: Int, unit: String,
    get: () -> Int, set: (Int) -> Unit
) = SettingItem(title, { "${get()}$unit" }, { d ->
    var n = get() + (if (d == 0) step else d * step)
    if (n > max) n = if (d == 0) min else max
    if (n < min) n = min
    set(n)
})

fun actionItem(title: String, value: () -> String = { "" }, run: () -> Unit) =
    SettingItem(title, value, { d -> if (d == 0) run() }, true, false)

fun infoItem(title: String, value: String) = SettingItem(title, { value }, {}, focusable = false)

fun arrowBtn(c: Context, label: String, run: () -> Unit): TextView {
    val b = tv(c, label, 24f, Col.DIM, true)
    b.gravity = Gravity.CENTER
    b.isClickable = true
    b.isFocusable = false
    b.setOnClickListener { run() }
    return b
}

class SettingRow(c: Context, val item: SettingItem) : FocusRow(c) {
    private val valueTv = tv(c, "", 17f, Col.TEXT, false)
    var onChanged: (() -> Unit)? = null

    init {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(c.dp(22), c.dp(9), c.dp(22), c.dp(9))
        val t = tv(c, item.title, 18f)
        onFocus = { has -> t.setTextColor(if (has) Col.ACCENT else Col.TEXT) }
        addView(t, LayoutParams(0, WRAP, 1f))
        valueTv.gravity = Gravity.END
        valueTv.maxLines = 1
        valueTv.ellipsize = TextUtils.TruncateAt.END
        if (item.focusable && item.adjustable) {
            val minus = arrowBtn(c, "‹") {
                item.change(-1)
                onChanged?.invoke()
            }
            val plus = arrowBtn(c, "›") {
                item.change(1)
                onChanged?.invoke()
            }
            addView(minus, LayoutParams(c.dp(36), c.dp(32)))
            addView(valueTv, LayoutParams(WRAP, WRAP))
            addView(plus, LayoutParams(c.dp(36), c.dp(32)))
        } else {
            addView(valueTv, LayoutParams(WRAP, WRAP))
        }
        isFocusable = item.focusable
        isClickable = item.focusable
        onActivate = {
            item.change(0)
            onChanged?.invoke()
        }
        onSide = { d ->
            if (item.focusable) {
                item.change(d)
                onChanged?.invoke()
            }
            true
        }
        refresh()
    }

    fun refresh() {
        valueTv.text = item.value()
    }
}

class SettingsList(c: Context, items: List<SettingItem>, private val after: () -> Unit) : LinearLayout(c) {
    val rows = ArrayList<SettingRow>()

    init {
        orientation = VERTICAL
        for (item in items) {
            val r = SettingRow(c, item)
            r.onChanged = {
                refreshAll()
                after()
            }
            rows.add(r)
            addView(r, LayoutParams(MATCH, WRAP))
        }
    }

    fun refreshAll() {
        rows.forEach { it.refresh() }
    }

    fun focusFirst() {
        rows.firstOrNull { it.isFocusable }?.requestFocusFromTouch()
    }
}

// ---------------------------------------------------------------- dialog

class Overlay(private val ctx: Context, private val host: FrameLayout) {
    private var root: View? = null
    val isOpen: Boolean get() = root != null

    private var cancelCb: (() -> Unit)? = null

    /** Called when the open dialog is closed with Back (e.g. to cancel a running job). */
    fun setOnCancel(cb: (() -> Unit)?) {
        cancelCb = cb
    }

    fun dismiss() {
        root?.let { host.removeView(it) }
        root = null
        val cb = cancelCb
        cancelCb = null
        cb?.invoke()
    }

    private fun open(title: String, body: View, width: Int = ctx.dp(420), pad: Int = 18) {
        dismiss()
        val bg = FrameLayout(ctx)
        bg.setBackgroundColor(Col.SCRIM)
        bg.isClickable = true
        bg.setOnClickListener { dismiss() }
        val card = LinearLayout(ctx)
        card.orientation = LinearLayout.VERTICAL
        card.background = rounded(Col.CARD, ctx.dp(6).toFloat(), Col.BORDER, ctx.dp(2))
        card.setPadding(ctx.dp(pad), ctx.dp(14), ctx.dp(pad), ctx.dp(14))
        card.isClickable = true
        val t = tv(ctx, title, 20f, Col.ACCENT, true)
        t.gravity = Gravity.CENTER_HORIZONTAL
        t.setPadding(0, 0, 0, ctx.dp(10))
        card.addView(t)
        card.addView(body)
        bg.addView(card, FrameLayout.LayoutParams(width, WRAP, Gravity.CENTER))
        host.addView(bg, FrameLayout.LayoutParams(MATCH, MATCH))
        root = bg
    }

    private fun maxH(): Int = (ctx.resources.displayMetrics.heightPixels * 0.62f).toInt()

    /**
     * Keeps D-pad focus inside the open dialog: at the first/last row the key does nothing instead of
     * jumping to the screen behind (from where it could not come back). [keyCode] is the key after remapping.
     * True = the key was dealt with here.
     */
    fun guard(keyCode: Int, e: KeyEvent): Boolean {
        val r = root as? ViewGroup ?: return false
        val dir = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            else -> return false
        }
        val f = r.findFocus()
        if (f == null) {
            // focus already got out: bring it back to the dialog
            if (e.action == KeyEvent.ACTION_DOWN) {
                val first = r.getFocusables(View.FOCUS_DOWN).firstOrNull { it.isShown }
                first?.requestFocusFromTouch()
            }
            return true
        }
        val next = android.view.FocusFinder.getInstance().findNextFocus(r, f, dir)
        if (next != null) {
            if (dir == View.FOCUS_UP || dir == View.FOCUS_DOWN) {
                // move inside the dialog ourselves: the normal search also sees the screen behind and may jump there
                if (e.action == KeyEvent.ACTION_DOWN) next.requestFocusFromTouch()
                return true
            }
            return false
        }
        if (e.action == KeyEvent.ACTION_DOWN && (dir == View.FOCUS_LEFT || dir == View.FOCUS_RIGHT)) {
            // rows with ‹ › values change on left/right
            f.dispatchKeyEvent(KeyEvent(e.downTime, e.eventTime, e.action, keyCode, e.repeatCount, e.metaState))
        }
        return true
    }

    fun showChoice(
        title: String, labels: List<String>, selected: Int,
        onCancel: (() -> Unit)? = null, onPick: (Int) -> Unit
    ) {
        val list = LinearLayout(ctx)
        list.orientation = LinearLayout.VERTICAL
        val rows = ArrayList<FocusRow>()
        labels.forEachIndexed { i, l ->
            val r = FocusRow(ctx)
            val lt = tv(ctx, (if (i == selected) "• " else "") + l, 18f, if (i == selected) Col.ACCENT else Col.TEXT)
            r.addView(lt)
            r.onFocus = { has -> lt.setTextColor(if (has || i == selected) Col.ACCENT else Col.TEXT) }
            r.onActivate = {
                cancelCb = null
                dismiss()
                onPick(i)
            }
            rows.add(r)
            list.addView(r, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        val sc = MaxHeightScroll(ctx, maxH())
        sc.addView(list)
        open(title, sc)
        cancelCb = onCancel
        val target = rows.getOrNull(selected) ?: rows.firstOrNull()
        target?.post { target.requestFocusFromTouch() }
    }

    /**
     * In-app keyboard. It lives inside the host view, so VR mode draws it in both eyes (the system
     * keyboard and dialogs cannot be split). Works with touch, D-pad / gamepad (A = type) and number keys.
     */
    fun showKeyboard(title: String, default: String, onCancel: (() -> Unit)? = null, onDone: (String) -> Unit) {
        val sb = StringBuilder(default)
        var shift = false
        var symbols = false
        val hostH = host.height.takeIf { it > 0 } ?: ctx.resources.displayMetrics.heightPixels
        val hostW = host.width.takeIf { it > 0 } ?: ctx.resources.displayMetrics.widthPixels
        val cardW = minOf(ctx.dp(480), hostW - ctx.dp(12))
        val kh = ((hostH - ctx.dp(100)) / 7).coerceIn(ctx.dp(26), ctx.dp(40))

        val field = tv(ctx, "", 18f, Col.TEXT, true)
        field.setSingleLine(true)
        field.ellipsize = TextUtils.TruncateAt.START
        field.gravity = Gravity.CENTER_VERTICAL
        field.setPadding(ctx.dp(10), 0, ctx.dp(10), 0)
        field.background = rounded(Color.parseColor("#14181F"), ctx.dp(4).toFloat(), Col.BORDER, ctx.dp(1))
        fun refresh() {
            field.text = sb.toString() + "|"
        }
        refresh()

        val letters = listOf(
            "1 2 3 4 5 6 7 8 9 0", "q w e r t y u i o p", "a s d f g h j k l DEL",
            "SHIFT z x c v b n m . -", "SYM / : SPACE _ Paste Clear"
        ).map { it.split(" ") }
        val syms = listOf(
            "1 2 3 4 5 6 7 8 9 0", "@ # \$ % & * ( ) + =", "! ? \" ' ; , < > ~ DEL",
            "[ ] { } | ^ ` . - _", "ABC / : SPACE _ Paste Clear"
        ).map { it.split(" ") }

        val keysBox = LinearLayout(ctx)
        keysBox.orientation = LinearLayout.VERTICAL

        fun focusTag(tag: String) {
            for (r in 0 until keysBox.childCount) {
                val row = keysBox.getChildAt(r) as LinearLayout
                for (k in 0 until row.childCount) {
                    val v = row.getChildAt(k)
                    if (v.tag == tag) {
                        v.requestFocusFromTouch()
                        return
                    }
                }
            }
        }

        lateinit var rebuild: (String?) -> Unit
        fun press(k: String) {
            when (k) {
                "DEL" -> if (sb.isNotEmpty()) sb.deleteCharAt(sb.length - 1)
                "SHIFT" -> {
                    shift = !shift
                    rebuild("SHIFT")
                }
                "SYM" -> {
                    symbols = true
                    rebuild("ABC")
                }
                "ABC" -> {
                    symbols = false
                    rebuild("SYM")
                }
                "SPACE" -> sb.append(' ')
                "Clear" -> sb.setLength(0)
                "Paste" -> try {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    val t = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: ""
                    sb.append(t.replace("\n", " ").trim())
                } catch (e: Exception) {
                }
                else -> {
                    sb.append(if (shift) k.uppercase() else k)
                    if (shift) {
                        shift = false
                        rebuild(null)
                    }
                }
            }
            refresh()
        }

        rebuild = { keep ->
            keysBox.removeAllViews()
            for (row in if (symbols) syms else letters) {
                val rl = LinearLayout(ctx)
                rl.orientation = LinearLayout.HORIZONTAL
                for (k in row) {
                    val fr = FocusRow(ctx)
                    fr.setPadding(0, 0, 0, 0)
                    fr.tag = k
                    fr.background = rounded(Color.parseColor("#2A2F38"), ctx.dp(4).toFloat())
                    fr.foreground = focusBg(ctx)
                    val label = when (k) {
                        "DEL" -> "\u232B"
                        "SHIFT" -> if (shift) "\u21EA" else "\u21E7"
                        "SYM" -> "?123"
                        "SPACE" -> "space"
                        else -> if (shift && k.length == 1) k.uppercase() else k
                    }
                    val t = tv(ctx, label, if (k.length > 1) 14f else 17f, Col.TEXT, k.length > 1)
                    fr.addView(t)
                    fr.onFocus = { has -> t.setTextColor(if (has) Col.ACCENT else Col.TEXT) }
                    fr.onActivate = { press(k) }
                    val w = when (k) {
                        "SPACE" -> 3f
                        "SYM", "ABC", "Paste", "Clear", "SHIFT", "DEL" -> 1.5f
                        else -> 1f
                    }
                    rl.addView(fr, LinearLayout.LayoutParams(0, kh, w).also { it.setMargins(1, 1, 1, 1) })
                }
                keysBox.addView(rl, LinearLayout.LayoutParams(MATCH, WRAP))
            }
            if (keep != null) keysBox.post { focusTag(keep) }
        }
        rebuild(null)

        val actions = LinearLayout(ctx)
        actions.orientation = LinearLayout.HORIZONTAL
        fun action(label: String, color: Int, go: () -> Unit) {
            val fr = FocusRow(ctx)
            fr.setPadding(0, 0, 0, 0)
            fr.background = rounded(Color.parseColor("#2A2F38"), ctx.dp(4).toFloat())
            fr.foreground = focusBg(ctx)
            val t = tv(ctx, label, 17f, color, true)
            fr.addView(t)
            fr.onActivate = go
            actions.addView(fr, LinearLayout.LayoutParams(0, kh, 1f).also { it.setMargins(1, 3, 1, 1) })
        }
        action("Cancel", Col.TEXT) { dismiss() }
        if (ctx is android.app.Activity) action("Phone kb", Col.DIM) {
            val cur = sb.toString()
            cancelCb = null
            dismiss()
            val et = android.widget.EditText(ctx)
            et.setText(cur)
            et.setSingleLine(true)
            et.setSelection(cur.length)
            android.app.AlertDialog.Builder(ctx).setTitle(title).setView(et)
                .setPositiveButton("OK") { _, _ -> onDone(et.text.toString()) }
                .setNegativeButton("Cancel") { _, _ -> onCancel?.invoke() }
                .setOnCancelListener { onCancel?.invoke() }
                .show()
        }
        action("OK", Col.ACCENT) {
            cancelCb = null
            dismiss()
            onDone(sb.toString())
        }

        // Number keys / letters from a remote or physical keyboard type directly.
        val col = object : LinearLayout(ctx) {
            override fun dispatchKeyEvent(e: KeyEvent): Boolean {
                if (e.action == KeyEvent.ACTION_DOWN) {
                    if (e.keyCode == KeyEvent.KEYCODE_DEL) {
                        if (sb.isNotEmpty()) sb.deleteCharAt(sb.length - 1)
                        refresh()
                        return true
                    }
                    val c = e.unicodeChar
                    if (c >= 32 && e.keyCode != KeyEvent.KEYCODE_ENTER && e.keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER && !e.isCtrlPressed) {
                        sb.append(c.toChar())
                        refresh()
                        return true
                    }
                }
                return super.dispatchKeyEvent(e)
            }
        }
        col.orientation = LinearLayout.VERTICAL
        col.addView(field, LinearLayout.LayoutParams(MATCH, kh).also { it.bottomMargin = ctx.dp(4) })
        col.addView(keysBox, LinearLayout.LayoutParams(MATCH, WRAP))
        col.addView(actions, LinearLayout.LayoutParams(MATCH, WRAP))

        open(title, col, cardW, 8)
        cancelCb = onCancel
        col.post { focusTag("q") }
    }

    fun showSettings(title: String, items: List<SettingItem>, after: () -> Unit = {}) {
        val sl = SettingsList(ctx, items, after)
        val sc = MaxHeightScroll(ctx, maxH())
        sc.addView(sl)
        open(title, sc)
        sl.post { sl.focusFirst() }
    }

    /** Pulangkan fungsi untuk kemas kini teks mesej. button=null → tiada butang. */
    fun showMessage(title: String, text: String, button: String? = "OK", shareLog: Boolean = false): (String) -> Unit {
        val withLog = button != null && (shareLog || title.contains("error", ignoreCase = true))
        if (withLog) ErrLog.append(ctx, "[ui] $title: ${text.take(1500)}")
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        val m = tv(ctx, text, 16f)
        m.setPadding(ctx.dp(6), ctx.dp(4), ctx.dp(6), ctx.dp(10))
        col.addView(m)
        val btn: FocusRow? = if (button != null) {
            val b = FocusRow(ctx)
            b.addView(tv(ctx, button, 17f, Col.TEXT, true))
            b.gravity = Gravity.CENTER
            b.onActivate = { dismiss() }
            col.addView(b, LinearLayout.LayoutParams(MATCH, WRAP))
            if (withLog && ctx is android.app.Activity) {
                val sh = FocusRow(ctx)
                sh.addView(tv(ctx, "Send log to Elena", 17f, Col.ACCENT, true))
                sh.gravity = Gravity.CENTER
                sh.onActivate = { ErrLog.share(ctx) }
                col.addView(sh, LinearLayout.LayoutParams(MATCH, WRAP).also { it.topMargin = ctx.dp(6) })
            }
            b
        } else {
            null
        }
        val sc = MaxHeightScroll(ctx, maxH())
        sc.addView(col)
        open(title, sc)
        if (btn != null) btn.post { btn.requestFocusFromTouch() }
        return { s -> m.text = s }
    }

    /** Message + percentage bar. Returns an updater (percent, text; empty text keeps the old one). */
    fun showProgress(title: String, text: String = "Starting…"): (Int, String) -> Unit {
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        val m = tv(ctx, text, 16f)
        m.setPadding(ctx.dp(6), ctx.dp(4), ctx.dp(6), ctx.dp(12))
        col.addView(m)
        val bar = PercentBar(ctx)
        col.addView(bar, LinearLayout.LayoutParams(MATCH, ctx.dp(28)))
        val sc = MaxHeightScroll(ctx, maxH())
        sc.addView(col)
        open(title, sc)
        return { pct, s ->
            bar.pct = pct
            if (s.isNotEmpty()) m.text = s
        }
    }
}


/** Move focus by hand for synthesized D-pad keys (the framework only does this for real key events). */
fun android.app.Activity.moveFocus(keyCode: Int): Boolean {
    val dir = when (keyCode) {
        android.view.KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
        android.view.KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
        android.view.KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
        android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
        else -> return false
    }
    val cur = currentFocus
    if (cur == null) return window.decorView.requestFocus()
    val next = cur.focusSearch(dir) ?: return false
    return next.requestFocus(dir) || next.requestFocusFromTouch()
}

class PercentBar(c: Context) : View(c) {
    var pct = 0
        set(v) {
            field = v.coerceIn(0, 100)
            invalidate()
        }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = context.dp(6).toFloat()
        p.style = Paint.Style.FILL
        p.color = Color.parseColor("#33FFFFFF")
        canvas.drawRoundRect(0f, 0f, w, h, r, r, p)
        p.color = Col.ACCENT
        canvas.drawRoundRect(0f, 0f, w * pct / 100f, h, r, r, p)
        p.color = Color.WHITE
        p.textAlign = Paint.Align.CENTER
        p.textSize = context.dp(14).toFloat()
        p.typeface = android.graphics.Typeface.DEFAULT_BOLD
        canvas.drawText("$pct%", w / 2f, h / 2f + p.textSize / 3f, p)
    }
}
