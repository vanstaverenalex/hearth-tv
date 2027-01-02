package com.vanstaveren.hearthtv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.abs
import kotlin.math.roundToInt

private fun TextPaint.fit(s: String, w: Float): String =
    if (measureText(s) <= w) s else TextUtils.ellipsize(s, this, w, TextUtils.TruncateAt.END).toString()

/** Baseline that centers capitals on [cy]. */
private fun Paint.mid(cy: Float): Float { val m = fontMetrics; return cy - (m.ascent + m.descent) / 2f }

private val OK_KEYS = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A)

/** A small arrow, drawn rather than typed so it always matches the text beside it. */
private fun Canvas.arrow(x: Float, cy: Float, size: Float, p: Paint) {
    val k = size / 24f
    val path = Path().apply {
        moveTo(x + 4 * k, cy); lineTo(x + 19 * k, cy)
        moveTo(x + 13 * k, cy - 6 * k); lineTo(x + 19 * k, cy); lineTo(x + 13 * k, cy + 6 * k)
    }
    p.style = Paint.Style.STROKE; p.strokeWidth = 2f * k; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
    drawPath(path, p)
    p.style = Paint.Style.FILL
}

/** Top menu: one pill of focus that slides between words. */
class NavItem(context: Context, private val label: String, size: Float, weight: Int, withMark: Boolean = false) : View(context) {
    var skin: Skin? = null
        set(v) { field = v; invalidate() }
    var current = false
        set(v) { field = v; invalidate() }
    var tint: Int? = null
        set(v) { field = v; invalidate() }
    private val tp = textPaint(context, size, weight, if (withMark) -0.02f else 0f)
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private var f = 0f
    private var anim: ValueAnimator? = null
    val mark = if (withMark) SquiggleView(context, 4.6f) else null
    private val pad = u(14f)
    private val textLeft = pad + if (withMark) u(62f) else 0f

    init { isFocusable = true; contentDescription = label }

    val wide get() = (textLeft + tp.measureText(label) + pad).roundToInt()

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(wide, ui(44f))

    override fun onFocusChanged(gain: Boolean, direction: Int, prev: android.graphics.Rect?) {
        super.onFocusChanged(gain, direction, prev)
        anim?.cancel()
        anim = ValueAnimator.ofFloat(f, if (gain) 1f else 0f).apply {
            duration = 180; interpolator = Ease.out; addUpdateListener { f = it.animatedValue as Float; invalidate() }; start()
        }
    }

    /** What the scribble beside the words should be painted in right now. */
    fun ink(): Int { val s = skin ?: return Color.WHITE; return Skin.lerp(tint ?: if (current) s.ink else s.soft, s.focusInk, f) }

    override fun onDraw(c: Canvas) {
        val s = skin ?: return
        if (f > 0f) {
            bg.color = s.focus; bg.alpha = (Color.alpha(s.focus) * f).toInt()
            r.set(0f, 0f, width.toFloat(), height.toFloat()); c.drawRoundRect(r, height / 2f, height / 2f, bg)
        }
        tp.color = ink()
        c.drawText(label, textLeft, tp.mid(height / 2f), tp)
        mark?.color = tp.color
    }
}

/** Underlined tabs. Left/right picks; the strip slides if there are more than fit. */
class Tabs(context: Context) : View(context) {
    var skin: Skin? = null
        set(v) { field = v; invalidate() }
    var items: List<String> = emptyList()
        set(v) { field = v; sel = sel.coerceIn(0, maxOf(0, v.size - 1)); place(false) }
    var onSelect: (Int) -> Unit = {}
    var onDown: () -> Unit = {}
    var onUp: () -> Unit = {}
    var sel = 0
        private set
    private val tp = textPaint(context, 20f, 500)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val gap = u(30f)
    private var lineL = 0f; private var lineR = 0f; private var scroll = 0f
    private var anim: ValueAnimator? = null

    init { isFocusable = true }

    fun select(i: Int, animate: Boolean = true) { sel = i.coerceIn(0, maxOf(0, items.size - 1)); place(animate) }

    private fun left(i: Int): Float { var x = 0f; for (k in 0 until i) x += tp.measureText(items[k]) + gap; return x }

    private fun place(animate: Boolean) {
        if (items.isEmpty()) { invalidate(); return }
        val l = left(sel); val rr = l + tp.measureText(items[sel])
        val total = left(items.size) - gap
        val s = (l - width * 0.4f).coerceIn(0f, maxOf(0f, total - width))
        anim?.cancel()
        if (!animate || width == 0) { lineL = l; lineR = rr; scroll = if (width == 0) 0f else s; invalidate(); return }
        val a = floatArrayOf(lineL, lineR, scroll)
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240; interpolator = Ease.out
            addUpdateListener { val t = it.animatedValue as Float; lineL = a[0] + (l - a[0]) * t; lineR = a[1] + (rr - a[1]) * t; scroll = a[2] + (s - a[2]) * t; invalidate() }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = place(false)
    override fun onFocusChanged(g: Boolean, d: Int, prev: android.graphics.Rect?) { super.onFocusChanged(g, d, prev); invalidate() }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean = when (code) {
        KeyEvent.KEYCODE_DPAD_LEFT -> { if (sel > 0) { select(sel - 1); onSelect(sel) }; true }
        KeyEvent.KEYCODE_DPAD_RIGHT -> { if (sel < items.size - 1) { select(sel + 1); onSelect(sel) }; true }
        KeyEvent.KEYCODE_DPAD_DOWN -> { onDown(); true }
        KeyEvent.KEYCODE_DPAD_UP -> { onUp(); true }
        else -> if (code in OK_KEYS) { onDown(); true } else super.onKeyDown(code, e)
    }

    override fun onDraw(c: Canvas) {
        val s = skin ?: return
        val total = left(items.size) - gap
        c.save(); c.clipRect(-u(14f), -u(4f), width.toFloat(), height.toFloat()); c.translate(-scroll, 0f)
        val base = u(22f)
        if (isFocused) {
            p.color = s.focus; r.set(lineL - u(12f), 0f, lineR + u(12f), u(33f)); c.drawRoundRect(r, r.height() / 2, r.height() / 2, p)
        }
        var x = 0f
        for ((i, t) in items.withIndex()) {
            tp.color = if (i == sel) (if (isFocused) s.focusInk else s.ink) else s.soft
            c.drawText(t, x, base + u(1f), tp)
            x += tp.measureText(t) + gap
        }
        if (!isFocused) { p.color = s.accent; r.set(lineL, u(35f), lineR, u(38f)); c.drawRoundRect(r, u(1.5f), u(1.5f), p) }
        c.restore()
        // More tabs than fit: the words soften at the side they continue on.
        if (total - scroll > width + 1f) soften(c, s.bg, width - u(70f), width.toFloat(), false)
        if (scroll > 1f) soften(c, s.bg, -u(14f), u(50f), true)
    }
}

private fun Tabs.soften(c: Canvas, bg: Int, l: Float, r: Float, fromLeft: Boolean) {
    val clear = bg and 0x00FFFFFF
    val p = Paint().apply {
        shader = android.graphics.LinearGradient(l, 0f, r, 0f, if (fromLeft) bg else clear, if (fromLeft) clear else bg, android.graphics.Shader.TileMode.CLAMP)
    }
    c.drawRect(l, -u(4f), r, height.toFloat(), p)
}

/**
 * The home list: every app in plain large type. The one you land on grows; everything above slides up to
 * make room. With nothing selected it greets you instead.
 */
class HomeList(context: Context) : View(context) {
    class Item(val app: AppEntry, val label: String)

    var skin: Skin? = null
        set(v) { field = v; invalidate() }
    var greeting = ""
        set(v) { field = v; invalidate() }
    var onLand: (AppEntry?) -> Unit = {}
    var onOpen: (AppEntry) -> Unit = {}
    var onMenu: (AppEntry) -> Unit = {}
    var onUp: () -> Unit = {}

    private var items: List<Item> = emptyList()
    private var grow = FloatArray(0)
    private var big = arrayOfNulls<Bitmap>(0)
    private var bigSize = FloatArray(0)
    private var hello = 1f
    var sel = -1
        private set
    private var want = 0
    private var last = 0L
    private val tp = textPaint(context, 42f, 500, -0.045f)
    private val heavy = textPaint(context, 112f, 600, -0.045f)
    private val hi = textPaint(context, 104f, 600, -0.045f)
    private val bp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ap = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dst = RectF()

    init { isFocusable = true }

    fun setApps(list: List<AppEntry>) {
        if (list.map { it.pkg } == items.map { it.app.pkg }) return
        val keep = items.getOrNull(sel)?.app?.pkg
        items = list.map { Item(it, it.label) }
        grow = FloatArray(items.size); big = arrayOfNulls(items.size); bigSize = FloatArray(items.size) { -1f }
        sel = if (isFocused) items.indexOfFirst { it.app.pkg == keep }.takeIf { it >= 0 } ?: 0.takeIf { items.isNotEmpty() } ?: -1 else -1
        if (sel >= 0) grow[sel] = 1f
        invalidate()
    }

    fun selected(): AppEntry? = items.getOrNull(sel)?.app
    /** Land on this app next time the list gets focus. */
    fun aim(i: Int) { want = i; if (isFocused) move(i.coerceIn(0, maxOf(0, items.size - 1))) }

    private fun fullSize(i: Int): Float {
        if (bigSize[i] < 0f) {
            heavy.textSize = u(112f)
            val w = heavy.measureText(items[i].label)
            bigSize[i] = u(112f) * minOf(1f, u(630f) / maxOf(1f, w))
        }
        return bigSize[i]
    }

    private fun move(i: Int) {
        if (i == sel) return
        sel = i
        onLand(selected())
        last = 0L
        invalidate()
    }

    override fun onFocusChanged(gain: Boolean, d: Int, prev: android.graphics.Rect?) {
        super.onFocusChanged(gain, d, prev)
        if (gain) { move(if (items.isEmpty()) -1 else want.coerceIn(0, items.size - 1)); want = 0 } else move(-1)
    }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> { if (sel > 0) move(sel - 1) else if (e.repeatCount == 0) onUp(); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { if (sel < items.size - 1) move(sel + 1); return true }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> return true
            KeyEvent.KEYCODE_MENU -> { selected()?.let(onMenu); return true }
        }
        if (code in OK_KEYS) { if (e.repeatCount == 0) e.startTracking(); return true }
        return super.onKeyDown(code, e)
    }

    override fun onKeyLongPress(code: Int, e: KeyEvent): Boolean {
        if (code in OK_KEYS) { selected()?.let(onMenu); return true }
        return super.onKeyLongPress(code, e)
    }

    override fun onKeyUp(code: Int, e: KeyEvent): Boolean {
        if (code in OK_KEYS) { if (e.isTracking && !e.isCanceled) selected()?.let(onOpen); return true }
        return super.onKeyUp(code, e)
    }

    /** The word at full size as a picture; scaling that is far cheaper than re-drawing huge letters every frame. */
    private fun picture(i: Int): Bitmap {
        big[i]?.let { return it }
        heavy.textSize = fullSize(i); heavy.color = Color.BLACK
        val m = heavy.fontMetrics
        val w = (heavy.measureText(items[i].label) + u(12f)).roundToInt().coerceAtLeast(1)
        val b = Bitmap.createBitmap(w, (m.descent - m.ascent).roundToInt() + 2, Bitmap.Config.ALPHA_8)
        Canvas(b).drawText(items[i].label, 0f, -m.ascent + 1f, heavy)
        b.setHasMipMap(true)
        big[i] = b
        return b
    }

    override fun onDraw(c: Canvas) {
        val s = skin ?: return
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else ((now - last) / 1000f).coerceAtMost(0.05f)
        last = now
        var moving = false
        val k = 1f - kotlin.math.exp(-dt * 15f)
        for (i in grow.indices) {
            val t = if (i == sel) 1f else 0f
            if (grow[i] != t) { grow[i] += (t - grow[i]) * k; if (abs(t - grow[i]) < 0.004f) grow[i] = t else moving = true }
        }
        val ht = if (sel < 0) 1f else 0f
        if (hello != ht) { hello += (ht - hello) * k; if (abs(ht - hello) < 0.004f) hello = ht else moving = true }

        val small = u(42f); val smallH = small * 1.15f; val gap = u(10f)
        var bottom = height.toFloat()
        for (i in items.indices.reversed()) {
            val g = grow[i]
            val full = fullSize(i)
            val size = small + (full - small) * g
            val h = smallH + (full - smallH) * g
            val cy = bottom - h / 2f
            val color = Skin.lerp(s.soft, s.accent, g)
            if (g == 0f || g == 1f) {
                val t = if (g == 1f) heavy.apply { textSize = full } else tp
                t.color = color
                c.drawText(items[i].label, 0f, t.mid(cy), t)
            } else {
                val b = picture(i); val f = size / full
                dst.set(0f, cy - b.height * f / 2f, b.width * f, cy + b.height * f / 2f)
                bp.color = color
                c.drawBitmap(b, null, dst, bp)
            }
            if (g > 0.02f) {
                heavy.textSize = full
                ap.color = s.ink; ap.alpha = (255 * g).toInt()
                c.arrow(heavy.measureText(items[i].label) * (size / full) + u(24f), cy + u(4f), u(50f), ap)
            }
            bottom -= h + gap
        }
        if (hello > 0f && greeting.isNotEmpty()) {
            hi.color = s.accent; hi.alpha = (255 * hello).toInt()
            c.drawText(greeting, 0f, hi.mid(bottom - u(12f) - u(52f)), hi)
        }
        if (moving) postInvalidateOnAnimation() else last = 0L
    }
}

/** One line in Settings, Vale's answers and app options. */
class Line(val title: String, val sub: String = "", val meta: String = "", val go: () -> Unit = {})

/** Even rows, the focused one filled. Scrolls when there are more than fit. */
class Rows(context: Context) : ScrollView(context) {
    var skin: Skin? = null
        set(v) { field = v; for (i in 0 until col.childCount) (col.getChildAt(i) as Row).invalidate() }
    var onUp: () -> Unit = {}
    var onDown: () -> Boolean = { true }
    /** Height of a two-line row. Settings uses a slightly tighter one so all of its rows fit. */
    var tall = 85f
    private val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    val count get() = col.childCount
    val focusedRow get() = (0 until col.childCount).firstOrNull { col.getChildAt(it).isFocused } ?: -1

    init {
        isVerticalScrollBarEnabled = false; isFocusable = false
        overScrollMode = OVER_SCROLL_NEVER
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
        addView(col, LayoutParams(-1, -2))
    }

    /** New lines; if the same number are already here they're updated in place, so focus never jumps. */
    fun set(lines: List<Line>) {
        if (lines.size == col.childCount) { for ((i, l) in lines.withIndex()) (col.getChildAt(i) as Row).line = l; return }
        col.removeAllViews()
        for ((i, l) in lines.withIndex()) col.addView(Row(l), LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = ui(6f) })
        scrollTo(0, 0)
    }

    fun focusRow(i: Int): Boolean = col.getChildAt(i.coerceIn(0, maxOf(0, col.childCount - 1)))?.requestFocus() ?: false

    private inner class Row(l: Line) : View(context) {
        var line = l
            set(v) { val resized = (v.sub.isBlank() != field.sub.isBlank()); field = v; contentDescription = v.title; if (resized) requestLayout(); invalidate() }
        private val t = textPaint(context, 26f, 600, -0.02f)
        private val d = textPaint(context, 18f, 500)
        private val m = textPaint(context, 20f, 600)
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        private var f = 0f
        private var anim: ValueAnimator? = null

        init { isFocusable = true; contentDescription = l.title; setOnClickListener { line.go() } }

        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), ui(if (line.sub.isBlank()) 58f else tall))

        override fun onFocusChanged(g: Boolean, dir: Int, prev: android.graphics.Rect?) {
            super.onFocusChanged(g, dir, prev)
            anim?.cancel()
            anim = ValueAnimator.ofFloat(f, if (g) 1f else 0f).apply {
                duration = 160; interpolator = Ease.out; addUpdateListener { f = it.animatedValue as Float; invalidate() }; start()
            }
        }

        override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
            val i = col.indexOfChild(this)
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> { if (i > 0) col.getChildAt(i - 1).requestFocus() else if (e.repeatCount == 0) onUp(); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { if (i < col.childCount - 1) col.getChildAt(i + 1).requestFocus() else if (e.repeatCount == 0) onDown(); return true }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> return true
            }
            return super.onKeyDown(code, e)
        }

        override fun onDraw(c: Canvas) {
            val s = skin ?: return
            r.set(0f, 0f, width.toFloat(), height.toFloat())
            p.color = s.panel; c.drawRoundRect(r, u(16f), u(16f), p)
            if (f > 0f) { p.color = s.focus; p.alpha = (255 * f).toInt(); c.drawRoundRect(r, u(16f), u(16f), p) }
            val x = u(22f)
            m.color = Skin.lerp(s.soft, s.focusSoft, f)
            val mw = if (line.meta.isBlank()) 0f else m.measureText(line.meta) + u(24f)
            if (mw > 0f) c.drawText(line.meta, width - x - m.measureText(line.meta), m.mid(height / 2f), m)
            val room = width - 2 * x - mw
            t.color = Skin.lerp(s.ink, s.focusInk, f)
            if (line.sub.isBlank()) c.drawText(t.fit(line.title, room), x, t.mid(height / 2f), t)
            else {
                d.color = Skin.lerp(s.soft, s.focusSoft, f)
                c.drawText(t.fit(line.title, room), x, t.mid(u(tall / 2f - 13.5f)), t)
                c.drawText(d.fit(line.sub, room), x, d.mid(u(tall / 2f + 15.5f)), d)
            }
        }
    }
}

/** All apps: big names in two columns. */
class AppNames(context: Context) : View(context) {
    var skin: Skin? = null
        set(v) { field = v; invalidate() }
    var onLand: (AppEntry?) -> Unit = {}
    var onOpen: (AppEntry) -> Unit = {}
    var onMenu: (AppEntry) -> Unit = {}
    var onUp: () -> Unit = {}
    private var items: List<AppEntry> = emptyList()
    private var sel = -1
    private var remembered = 0
    private var scroll = 0f
    private var last = 0L
    private val tp = textPaint(context, 36f, 500, -0.035f)
    private val hp = textPaint(context, 36f, 600, -0.035f)
    private val ep = textPaint(context, 20f, 500)
    private val ap = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fade = Paint()
    private val rowH = u(60f)

    init { isFocusable = true }

    fun setApps(list: List<AppEntry>) {
        val keep = items.getOrNull(sel)?.pkg
        items = list
        if (isFocused) { sel = list.indexOfFirst { it.pkg == keep }.takeIf { it >= 0 } ?: if (list.isEmpty()) -1 else minOf(maxOf(0, sel), list.size - 1); onLand(items.getOrNull(sel)) }
        else { sel = -1; remembered = 0; scroll = 0f }
        invalidate()
    }

    private fun move(i: Int) { sel = i; if (i >= 0) remembered = i; onLand(items.getOrNull(i)); last = 0L; invalidate() }

    override fun onFocusChanged(g: Boolean, d: Int, prev: android.graphics.Rect?) {
        super.onFocusChanged(g, d, prev)
        move(if (!g || items.isEmpty()) -1 else remembered.coerceIn(0, items.size - 1))
    }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { if (sel % 2 == 1) move(sel - 1); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (sel % 2 == 0 && sel + 1 < items.size) move(sel + 1); return true }
            KeyEvent.KEYCODE_DPAD_UP -> { if (sel >= 2) move(sel - 2) else if (e.repeatCount == 0) onUp(); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (sel + 2 < items.size) move(sel + 2) else if (sel / 2 < (items.size - 1) / 2) move(items.size - 1)
                return true
            }
            KeyEvent.KEYCODE_MENU -> { items.getOrNull(sel)?.let(onMenu); return true }
        }
        if (code in OK_KEYS) { if (e.repeatCount == 0) e.startTracking(); return true }
        return super.onKeyDown(code, e)
    }

    override fun onKeyLongPress(code: Int, e: KeyEvent): Boolean {
        if (code in OK_KEYS) { items.getOrNull(sel)?.let(onMenu); return true }
        return super.onKeyLongPress(code, e)
    }

    override fun onKeyUp(code: Int, e: KeyEvent): Boolean {
        if (code in OK_KEYS) { if (e.isTracking && !e.isCanceled) items.getOrNull(sel)?.let(onOpen); return true }
        return super.onKeyUp(code, e)
    }

    override fun onDraw(c: Canvas) {
        val s = skin ?: return
        if (items.isEmpty()) { ep.color = s.soft; c.drawText("Nothing here yet", 0f, u(30f), ep); return }
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else ((now - last) / 1000f).coerceAtMost(0.05f)
        last = now
        val rows = (items.size + 1) / 2
        val row = maxOf(0, if (sel >= 0) sel / 2 else remembered / 2)
        val target = (row * rowH - height / 2f + rowH / 2f).coerceIn(0f, maxOf(0f, rows * rowH - height))
        scroll += (target - scroll) * (1f - kotlin.math.exp(-dt * 14f))
        if (abs(target - scroll) < 0.5f) scroll = target
        val col = (width + u(32f)) / 2f
        val room = col - u(32f) - u(46f)
        for ((i, a) in items.withIndex()) {
            val cy = (i / 2) * rowH + rowH / 2f - scroll
            if (cy < -rowH || cy > height + rowH) continue
            val x = (i % 2) * col
            // Names soften as they leave the top or bottom instead of being cut off.
            val edge = minOf(1f, minOf(if (scroll > 1f) (cy / rowH) else 1f, if (scroll < rows * rowH - height - 1f) ((height - cy) / rowH) else 1f)).coerceIn(0f, 1f)
            val p = if (i == sel) hp else tp
            p.color = if (i == sel) s.accent else s.soft
            p.alpha = (255 * edge).toInt()
            val t = p.fit(a.label, room)
            c.drawText(t, x, p.mid(cy), p)
            if (i == sel) { ap.color = s.ink; c.arrow(x + p.measureText(t) + u(14f), cy + u(1f), u(30f), ap) }
        }
        if (scroll != target) postInvalidateOnAnimation() else last = 0L
    }
}
