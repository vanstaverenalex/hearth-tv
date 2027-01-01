package com.vanstaveren.hearthtv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.view.KeyEvent
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** The live guide: channel logos on the left, shows lined up under the times. One view, drawn directly. */
class TimeGrid(context: Context) : View(context) {
    var skin: Skin? = null
        set(v) { field = v; invalidate() }
    var light = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var onLand: (Guide.Channel, Guide.Program?) -> Unit = { _, _ -> }
    var onWatch: (Guide.Channel) -> Unit = {}
    var onMenu: (Guide.Channel) -> Unit = {}
    var onUp: () -> Unit = {}

    private var lineup: Guide.Lineup? = null
    private var rows: List<Guide.Channel> = emptyList()
    private var favs: Set<String> = emptySet()
    private var cat = "all"
    private var row = 0
    private var cursor = System.currentTimeMillis()
    private var browsing = false                 // true once you've moved off "now"
    private var winStart = halfHour(System.currentTimeMillis())
    private var winShown = winStart.toDouble()   // glides after winStart
    private var scroll = 0f
    private var last = 0L

    private val labels = u(100f)
    private val head = u(46f)
    private val cellH = u(54f)
    private val pitch = u(58f)
    private val gap = u(4f)
    private val timeP = textPaint(context, 18f, 500)
    private val nameP = textPaint(context, 17f, 700)
    private val showP = textPaint(context, 19f, 500)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val r = RectF()
    private val clock = SimpleDateFormat("h:mm", Locale.US)

    init { isFocusable = true }

    private fun halfHour(t: Long) = t / HALF * HALF
    private val perMs get() = (width - labels + gap) / (3.0 * HALF)
    private fun progs(ch: Guide.Channel) = lineup?.programs?.get(ch.id) ?: emptyList()

    fun setData(l: Guide.Lineup, favorites: Set<String>, category: String) {
        val keep = rows.getOrNull(row)?.id
        lineup = l; favs = favorites; cat = category
        filter()
        row = rows.indexOfFirst { it.id == keep }.coerceAtLeast(0)
        if (!browsing) cursor = System.currentTimeMillis()
        tell(); invalidate()
    }

    fun setCategory(c: String) { cat = c; filter(); row = 0; scroll = 0f; backToNow() }

    private fun filter() {
        val all = lineup?.channels ?: emptyList()
        rows = when (cat) {
            // Favorites float to the top of "All" too.
            "all" -> all.sortedBy { if (it.id in favs) 0 else 1 }
            "favorites" -> all.filter { it.id in favs }
            else -> all.filter { it.category == cat }
        }
    }

    /** Opening the guide always starts at what's on now. */
    fun resetToNow() { row = 0; scroll = 0f; backToNow() }

    private fun backToNow() {
        browsing = false; cursor = System.currentTimeMillis(); winStart = halfHour(cursor); winShown = winStart.toDouble()
        tell(); invalidate()
    }

    /** Once a minute: keep up with the clock unless someone is browsing ahead. */
    fun tick() {
        val now = System.currentTimeMillis()
        if (!browsing) { cursor = now; winStart = halfHour(now) } else if (winStart < halfHour(now)) { winStart = halfHour(now); cursor = maxOf(cursor, now) }
        tell(); last = 0L; invalidate()
    }

    fun channel(): Guide.Channel? = rows.getOrNull(row)
    fun program(): Guide.Program? = channel()?.let { ch -> progs(ch).firstOrNull { cursor >= it.start && cursor < it.end } }
    private fun tell() { channel()?.let { onLand(it, program()) } }

    override fun onFocusChanged(g: Boolean, d: Int, prev: android.graphics.Rect?) { super.onFocusChanged(g, d, prev); if (g) tell(); invalidate() }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> { if (row > 0) go(row - 1) else if (e.repeatCount == 0) onUp(); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { go(row + 1); return true }
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> { go(row - 6); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> { go(row + 6); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { step(1); return true }
            KeyEvent.KEYCODE_DPAD_LEFT -> { step(-1); return true }
            KeyEvent.KEYCODE_MENU -> { if (e.repeatCount == 0) channel()?.let(onMenu); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (e.repeatCount == 0) e.startTracking(); return true
            }
        }
        return super.onKeyDown(code, e)
    }

    override fun onKeyLongPress(code: Int, e: KeyEvent): Boolean {
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) { channel()?.let(onMenu); return true }
        return super.onKeyLongPress(code, e)
    }

    override fun onKeyUp(code: Int, e: KeyEvent): Boolean {
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (e.isTracking && !e.isCanceled) channel()?.let(onWatch); return true
        }
        return super.onKeyUp(code, e)
    }

    private fun go(i: Int) {
        val n = i.coerceIn(0, maxOf(0, rows.size - 1))
        if (n == row) return
        row = n; tell(); last = 0L; invalidate()
    }

    private fun step(dir: Int) {
        val ch = channel() ?: return
        val now = System.currentTimeMillis()
        val list = progs(ch)
        val cur = program() ?: return
        if (dir > 0) {
            val next = list.firstOrNull { it.start >= cur.end } ?: return
            cursor = next.start + 60_000L; browsing = true
        } else {
            val prev = list.lastOrNull { it.end <= cur.start && it.end > now } ?: return
            cursor = maxOf(prev.start + 60_000L, now)
            if (now >= prev.start && now < prev.end) browsing = false
        }
        // Keep the show you're on comfortably inside the 90 minutes on screen.
        val sel = program()
        val begin = maxOf(sel?.start ?: cursor, halfHour(now))
        if (begin >= winStart + 3 * HALF - 10 * 60_000L) winStart = halfHour(begin) - HALF
        else if (begin < winStart) winStart = halfHour(begin)
        winStart = maxOf(winStart, halfHour(now))
        tell(); last = 0L; invalidate()
    }

    override fun onDraw(c: Canvas) {
        val s = skin ?: return
        if (width == 0) return
        val t = android.os.SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else ((t - last) / 1000f).coerceAtMost(0.05f)
        last = t
        val k = 1f - kotlin.math.exp(-dt * 14f)
        val maxScroll = maxOf(0f, rows.size * pitch - gap - (height - head))
        val target = (row * pitch - 3 * pitch).coerceIn(0f, maxScroll)
        scroll += (target - scroll) * k; if (abs(target - scroll) < 0.5f) scroll = target
        winShown += (winStart - winShown) * k; if (abs(winStart - winShown) * perMs < 0.5) winShown = winStart.toDouble()
        val now = System.currentTimeMillis()

        fun x(ms: Long) = (labels + (ms - winShown) * perMs).toFloat()

        // Channels and shows
        c.save(); c.clipRect(0f, head - u(2f), width.toFloat(), height.toFloat())
        for ((i, ch) in rows.withIndex()) {
            val top = head + i * pitch - scroll
            if (top > height || top + cellH < head) continue
            val on = i == row && isFocused
            val logo = ch.logo?.let { it + (if (light) "-light" else "") + ".png?v=" + Guide.logoVersion }
            val b = logo?.let { Logos.get(it) ?: run { Logos.request(context, it) { last = 0L; invalidate() }; null } }
            if (b != null) {
                val f = minOf(u(72f) / b.width, u(34f) / b.height)
                r.set(0f, top + (cellH - b.height * f) / 2f, b.width * f, top + (cellH + b.height * f) / 2f)
                bmpP.alpha = if (i == row) 255 else 184
                c.drawBitmap(b, null, r, bmpP)
            } else {
                nameP.color = if (i == row) s.ink else s.soft
                c.drawText(TextUtils.ellipsize(ch.name, nameP, labels - u(12f), TextUtils.TruncateAt.END).toString(), 0f,
                    top + cellH / 2f - (nameP.fontMetrics.ascent + nameP.fontMetrics.descent) / 2f, nameP)
            }
            c.save(); c.clipRect(labels, top, width.toFloat(), top + cellH)
            for (pr in progs(ch)) {
                val l = x(pr.start); val rt = x(pr.end) - gap
                if (rt <= labels || l >= width) continue
                val sel = on && cursor >= pr.start && cursor < pr.end
                // Shows that began earlier get a clean rounded start at the edge of the grid.
                r.set(maxOf(l, labels), top, minOf(rt, width.toFloat()), top + cellH)
                if (r.width() < u(3f)) continue
                p.color = if (sel) s.focus else if (now >= pr.start && now < pr.end) s.block else s.panel2
                val rad = minOf(u(10f), r.width() / 2f)
                c.drawRoundRect(r, rad, rad, p)
                val room = r.width() - u(24f)
                if (room > u(22f)) {
                    showP.color = if (sel) s.focusInk else if (pr.gap) s.soft else s.ink
                    val txt = TextUtils.ellipsize(pr.title, showP, room, TextUtils.TruncateAt.END).toString()
                    c.drawText(txt, r.left + u(14f), top + cellH / 2f - (showP.fontMetrics.ascent + showP.fontMetrics.descent) / 2f, showP)
                }
            }
            c.restore()
        }
        c.restore()

        // Times, and how far into them we are
        timeP.color = s.soft
        c.save(); c.clipRect(labels - u(2f), 0f, width.toFloat(), head)
        var m = halfHour(winShown.toLong())
        while (x(m) < width) { if (x(m) >= labels - u(1f)) c.drawText(clock.format(Date(m)), x(m), u(19f), timeP); m += HALF }
        c.restore()
        p.color = s.bubble; r.set(labels, u(32f), width.toFloat(), u(35f)); c.drawRoundRect(r, u(1.5f), u(1.5f), p)
        val nx = x(now).coerceIn(labels, width.toFloat())
        if (nx > labels + u(1f)) { p.color = s.accent; r.right = nx; c.drawRoundRect(r, u(1.5f), u(1.5f), p) }

        if (scroll != target || winShown != winStart.toDouble()) postInvalidateOnAnimation() else last = 0L
    }

    private companion object { const val HALF = 30 * 60_000L }
}
