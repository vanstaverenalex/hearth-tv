package com.vanstaveren.hearthtv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.exp
import kotlin.math.sin

/**
 * Our squiggle, pulled out into one long line across the bottom of the card while Vale listens and talks.
 * It starts exactly where the squiggle on the landscape sits, slides over and leaves the landscape clear. It rises and falls with the sound it's given
 * (the phone's microphone, or Vale's own voice).
 */
class VoiceWave(context: Context) : View(context) {
    enum class State { HIDDEN, READY, LISTENING, THINKING, SPEAKING }

    var state = State.HIDDEN
        set(v) {
            if (field == v) return
            field = v; if (v != State.LISTENING && v != State.SPEAKING) synchronized(sound) { sound.clear() }
            last = 0L; visibility = VISIBLE; postInvalidateOnAnimation()
        }
    var color = Color.WHITE
        set(v) { field = v; invalidate() }

    private val sound = ArrayDeque<Float>()
    private var nextAt = 0L
    private var heard = 0f

    /** Loudness, 0 to 100, 20 values a second. */
    fun hear(levels: List<Int>) = synchronized(sound) {
        for (l in levels) sound.addLast(l.coerceIn(0, 100) / 100f)
        while (sound.size > 24) sound.removeFirst()      // never fall more than about a second behind
    }

    private val path = Path()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private var out = 0f            // 0: the squiggle on the landscape, 1: the line along the bottom
    private var soft = 0f           // the sound, smoothed once; level is smoothed again, so the line never jerks
    private var level = 0f
    private var speed = 1.6f
    private var phase = 0f
    private var clock = 0f
    private val past = FloatArray(40)       // level over the last 0.65 s: a sound starts mid-line and rolls out to both ends
    private var pastAt = 0
    private var pastRest = 0f
    private var last = 0L

    /** How high the line should stand right now, 0 to 1. */
    private fun aim(now: Long): Float {
        synchronized(sound) {
            if (now >= nextAt && sound.isNotEmpty()) { heard = sound.removeFirst(); nextAt = now + 50 }
            else if (now > nextAt + 700) heard = -1f            // sound comes in bursts over the network: bridge the gaps
            else if (now > nextAt + 100) heard *= 0.97f
        }
        val t = clock
        return when (state) {
            State.HIDDEN -> 0f
            State.READY -> 0.10f + 0.03f * sin(t * 1.6f)
            State.THINKING -> 0.24f + 0.05f * sin(t * 3f)
            State.LISTENING -> if (heard >= 0f) 0.12f + 0.88f * heard else 0.14f + 0.04f * sin(t * 2f)
            // No sound sent with the words: move the way speech does.
            State.SPEAKING -> if (heard >= 0f) 0.12f + 0.88f * heard else 0.38f + 0.22f * sin(t * 5.2f) * sin(t * 2.1f) + 0.08f * sin(t * 8.3f)
        }
    }

    override fun onDraw(c: Canvas) {
        val now = drawingTime       // the time this frame is for, not when we got around to it: even steps, no shiver
        val dt = if (last == 0L) 0.016f else ((now - last) / 1000f).coerceAtMost(0.05f)
        last = now
        val open = state != State.HIDDEN
        out = (out + (if (open) dt / 0.75f else -dt / 0.45f)).coerceIn(0f, 1f)
        val a = aim(now)
        soft += (a - soft) * (1f - exp(-dt * if (a > soft) 16f else 6f))         // rise with a sound, settle gently
        level += (soft - level) * (1f - exp(-dt * 12f))
        speed += (when (state) { State.THINKING -> 5f; State.SPEAKING, State.LISTENING -> 3.4f; else -> 1.6f } - speed) * (1f - exp(-dt * 3f))
        phase += dt * speed; clock += dt
        pastRest += dt * 60f
        while (pastRest >= 1f) { pastRest -= 1f; pastAt = (pastAt + 1) % past.size; past[pastAt] = level }
        if (!open && out == 0f) { visibility = INVISIBLE; last = 0L; fill(true); return }

        val m = Ease.inOut.getInterpolation(out)
        val card = u(820f)

        // The landscape's squiggle: 300 x 170, 66 below center (so its middle is 33 below).
        val s = u(300f) / 64f
        val w = screenW.toFloat(); val h = screenH.toFloat()
        val cx = w - u(230f); val cy = h / 2f + u(33f)
        val base = h - u(76f)
        val pts = SquiggleView.PTS
        val n = pts.size / 2 - 1
        fun x(i: Int): Float { val from = cx + (pts[i * 2] - 32f) * s; val to = -u(24f) + (card + u(48f)) * i / n; return from + (to - from) * m }
        fun y(i: Int): Float {
            val f = i.toFloat() / n
            val middle = sin(Math.PI.toFloat() * f).coerceAtLeast(0f)
            val wave = (sin(f * 9f - phase) * 0.64f + sin(f * 15f + phase * 0.6f) * 0.27f + sin(f * 21f - phase * 1.3f) * 0.09f) * (0.25f + 0.75f * middle)
            val from = cy + (pts[i * 2 + 1] - 16f) * s; val to = base + wave * heardAt(f) * u(58f)
            return from + (to - from) * m
        }
        path.rewind()
        path.moveTo(x(0), y(0))
        var px = x(1); var py = y(1)
        for (i in 1 until n) {
            val nx = x(i + 1); val ny = y(i + 1)
            path.quadTo(px, py, (px + nx) / 2f, (py + ny) / 2f)
            px = nx; py = ny
        }
        path.lineTo(px, py)
        p.strokeWidth = 4f * s + (u(9f) - 4f * s) * m
        c.translate(-left.toFloat(), -top.toFloat())
        c.save(); c.clipRect(0f, 0f, card, h)
        p.color = Skin.lerp(Color.WHITE, color, m)
        c.drawPath(path, p); c.restore()
        if (m < 1f) {               // on its way from the landscape (or back)
            c.save(); c.clipRect(card, 0f, w, h)
            p.color = Color.WHITE; p.alpha = (255 * (1f - m * m)).toInt()
            c.drawPath(path, p); c.restore()
        }
        fill(m < 1f)
        postInvalidateOnAnimation()
    }

    /** How strong the sound is at this spot on the line (0 is the left end, 1 the right). */
    private fun heardAt(f: Float): Float {
        val back = kotlin.math.abs(f - 0.5f) * 2f * (past.size - 3) + 1f - pastRest
        val i = back.toInt(); val part = back - i
        fun at(k: Int) = past[(pastAt - k + past.size * 2) % past.size]
        return at(i) + (at(i + 1) - at(i)) * part
    }

    private var screenW = 0
    private var screenH = 0

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { screenW = r - l; screenH = b - t }

    /**
     * Every frame redraws everything under this view. While the line rests at the bottom, shrink to that strip, so a
     * TV with little power isn't repainting a whole 4K screen 60 times a second.
     */
    private fun fill(whole: Boolean) {
        val t = if (whole) 0 else screenH - u(190f).toInt(); val r = if (whole) screenW else u(820f).toInt()
        if (top != t || right != r) post { top = t; right = r }
    }
}
