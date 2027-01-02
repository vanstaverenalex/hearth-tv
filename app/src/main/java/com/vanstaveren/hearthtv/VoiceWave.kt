package com.vanstaveren.hearthtv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View
import kotlin.math.exp
import kotlin.math.sin

/**
 * Our squiggle, pulled out into one long line across the bottom of the screen while Vale listens and talks.
 * It starts exactly where the squiggle on the landscape sits, and rises and falls with the sound it's given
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

    /** Its color where it crosses the landscape. */
    var onPicture = Color.WHITE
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
    private val shade = Paint()
    private var out = 0f            // 0: the squiggle on the landscape, 1: the line along the bottom
    private var level = 0f
    private var phase = 0f
    private var last = 0L

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        shade.shader = LinearGradient(0f, h - u(230f), 0f, h.toFloat(), Color.TRANSPARENT, Color.argb(150, 0, 0, 0), Shader.TileMode.CLAMP)
    }

    /** How high the line should stand right now, 0 to 1. */
    private fun aim(now: Long): Float {
        synchronized(sound) {
            if (now >= nextAt && sound.isNotEmpty()) { heard = sound.removeFirst(); nextAt = now + 50 }
            else if (now > nextAt + 200) heard = -1f
        }
        val t = now / 1000f
        return when (state) {
            State.HIDDEN -> 0f
            State.READY -> 0.10f + 0.03f * sin(t * 1.6f)
            State.THINKING -> 0.24f + 0.05f * sin(t * 3f)
            State.LISTENING -> if (heard >= 0f) 0.12f + 0.88f * heard else 0.14f + 0.04f * sin(t * 2f)
            // No sound sent with the words: move the way speech does.
            State.SPEAKING -> if (heard >= 0f) 0.12f + 0.88f * heard else 0.34f + 0.2f * sin(t * 9f) * sin(t * 3.1f) + 0.1f * sin(t * 15f)
        }
    }

    override fun onDraw(c: Canvas) {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else ((now - last) / 1000f).coerceAtMost(0.05f)
        last = now
        val open = state != State.HIDDEN
        out = (out + (if (open) dt / 0.75f else -dt / 0.45f)).coerceIn(0f, 1f)
        val a = aim(now)
        level += (a - level) * (1f - exp(-dt * if (a > level) 18f else 7f))     // jump up with a sound, settle gently
        phase += dt * when (state) { State.THINKING -> 7.5f; State.SPEAKING, State.LISTENING -> 4.2f; else -> 1.8f }
        if (!open && out == 0f) { visibility = INVISIBLE; last = 0L; return }

        val m = Ease.inOut.getInterpolation(out)
        shade.alpha = (255 * m).toInt()
        c.drawRect(u(820f), height - u(230f), width.toFloat(), height.toFloat(), shade)

        // The landscape's squiggle: 300 x 170, 66 below center (so its middle is 33 below).
        val s = u(300f) / 64f
        val cx = width - u(230f); val cy = height / 2f + u(33f)
        val base = height - u(76f)
        val pts = SquiggleView.PTS
        val n = pts.size / 2 - 1
        fun x(i: Int): Float { val from = cx + (pts[i * 2] - 32f) * s; val to = -u(24f) + (width + u(48f)) * i / n; return from + (to - from) * m }
        fun y(i: Int): Float {
            val f = i.toFloat() / n
            val middle = sin(Math.PI.toFloat() * f).coerceAtLeast(0f)
            val wave = (sin(f * 15f - phase) * 0.62f + sin(f * 27f + phase * 0.7f) * 0.28f + sin(f * 41f - phase * 1.6f) * 0.10f) * (0.25f + 0.75f * middle)
            val from = cy + (pts[i * 2 + 1] - 16f) * s; val to = base + wave * level * u(58f)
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
        for (side in 0..1) {
            c.save()
            if (side == 0) c.clipRect(0f, 0f, u(820f), height.toFloat()) else c.clipRect(u(820f), 0f, width.toFloat(), height.toFloat())
            p.color = Skin.lerp(Color.WHITE, if (side == 0) color else onPicture, m)
            c.drawPath(path, p)
            c.restore()
        }
        postInvalidateOnAnimation()
    }
}
