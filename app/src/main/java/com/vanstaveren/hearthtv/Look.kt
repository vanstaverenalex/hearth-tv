package com.vanstaveren.hearthtv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.TextView
import kotlin.math.pow
import kotlin.math.roundToInt

/** Everything is laid out on a 1280-wide design; [u] turns design units into this TV's pixels. */
fun Context.u(v: Float): Float = v * resources.displayMetrics.widthPixels / 1280f
fun Context.ui(v: Float): Int = u(v).roundToInt()
fun View.u(v: Float): Float = context.u(v)
fun View.ui(v: Float): Int = context.ui(v)

object Ease {
    val out = PathInterpolator(0.2f, 0.8f, 0.2f, 1f)
    val inOut = PathInterpolator(0.4f, 0f, 0.2f, 1f)
}

object Type {
    private val cache = HashMap<Int, Typeface>()
    fun w(ctx: Context, weight: Int): Typeface = cache.getOrPut(weight) {
        try { Typeface.createFromAsset(ctx.assets, "fonts/schibsted_$weight.ttf") } catch (e: Exception) { Typeface.DEFAULT_BOLD }
    }
}

fun TextView.look(size: Float, weight: Int, spacing: Float = 0f) {
    setTextSize(TypedValue.COMPLEX_UNIT_PX, u(size))
    typeface = Type.w(context, weight)
    letterSpacing = spacing
    includeFontPadding = false
}

fun textPaint(ctx: Context, size: Float, weight: Int, spacing: Float = 0f) =
    android.text.TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = ctx.u(size); typeface = Type.w(ctx, weight); letterSpacing = spacing
    }

/** One complete set of colors. The whole screen moves from one skin to the next together. */
data class Skin(
    val bg: Int, val accent: Int, val soft: Int, val ink: Int,
    val focus: Int, val focusInk: Int, val focusSoft: Int,
    val panel: Int, val panel2: Int, val block: Int, val bubble: Int, val edge: Int,
) {
    fun mix(o: Skin, f: Float): Skin {
        if (f <= 0f) return this
        if (f >= 1f) return o
        return Skin(lerp(bg, o.bg, f), lerp(accent, o.accent, f), lerp(soft, o.soft, f), lerp(ink, o.ink, f),
            lerp(focus, o.focus, f), lerp(focusInk, o.focusInk, f), lerp(focusSoft, o.focusSoft, f),
            lerp(panel, o.panel, f), lerp(panel2, o.panel2, f), lerp(block, o.block, f), lerp(bubble, o.bubble, f), lerp(edge, o.edge, f))
    }

    companion object {
        fun lerp(a: Int, b: Int, f: Float): Int {
            fun c(x: Int, y: Int) = (x + (y - x) * f).roundToInt()
            return Color.argb(c(Color.alpha(a), Color.alpha(b)), c(Color.red(a), Color.red(b)),
                c(Color.green(a), Color.green(b)), c(Color.blue(a), Color.blue(b)))
        }
    }
}

object Skins {
    private fun hex(v: Long) = v.toInt()

    private fun build(dark: Boolean, bg: Int, accent: Int, soft: Int) =
        if (dark) Skin(bg, accent, soft, Color.WHITE, hex(0xFFF3D9A4), hex(0xFF1E282C), hex(0xFF3B4246),
            Color.argb(13, 255, 255, 255), hex(0xFF28353A), hex(0xFF34444B), hex(0xFF35444A), hex(0xFF5C6E75))
        else Skin(bg, accent, soft, hex(0xFF1E282C), hex(0xFF0E5566), Color.WHITE, hex(0xFFD3E8ED),
            Color.argb(158, 255, 255, 255), hex(0xFFEFF3F3), Color.WHITE, hex(0xFFC7D3D6), hex(0xFF71838A))

    fun house(dark: Boolean) = if (dark) build(true, hex(0xFF1E282C), hex(0xFFF3D9A4), hex(0xFFA9B8BC))
        else build(false, hex(0xFFE3E9EA), hex(0xFF0E5566), hex(0xFF4B5B61))

    /** The family's main apps, tuned by hand: name → dark (bg, accent, soft), light (bg, accent, soft), scene. */
    private class Brand(val d: LongArray, val l: LongArray, val scene: String)
    private val hulu = Brand(longArrayOf(0xFF06301D, 0xFF1CE783, 0xFF9CCDB4), longArrayOf(0xFFDCF3E6, 0xFF06713B, 0xFF3A604E), "app-green")
    private val disney = Brand(longArrayOf(0xFF0B1B52, 0xFF8EC5FF, 0xFFA9B9E6), longArrayOf(0xFFDDE6FA, 0xFF1438A8, 0xFF455787), "app-blue")
    private val youtube = Brand(longArrayOf(0xFF8E0B12, 0xFFFFFFFF, 0xFFF3C3C2), longArrayOf(0xFFFBE3E2, 0xFFB3000E, 0xFF7F4447), "app-red")
    private val tubi = Brand(longArrayOf(0xFF3A0C7A, 0xFFFFF34D, 0xFFCBB5EE), longArrayOf(0xFFE9DFFA, 0xFF5B14B8, 0xFF5F4C8A), "app-purple")
    private val netflix = Brand(longArrayOf(0xFF0C0809, 0xFFFF4650, 0xFFB3A5A7), longArrayOf(0xFFF0E9E9, 0xFFB20710, 0xFF665456), "app-lava")
    private val prime = Brand(longArrayOf(0xFF063B66, 0xFF5CCBFF, 0xFFA3C6DF), longArrayOf(0xFFD9EBF8, 0xFF005A94, 0xFF3A5A73), "app-sky")
    private val brands = mapOf(
        "com.hulu.plus" to hulu, "com.disney.disneyplus" to disney, "com.tubitv" to tubi, "com.tubitv.ott" to tubi,
        "com.amazon.firetv.youtube" to youtube, "com.google.android.youtube.tv" to youtube, "com.google.android.youtube.tvkids" to youtube,
        "com.netflix.ninja" to netflix, "com.amazon.avod" to prime, "com.amazon.cloud9.primevideo" to prime,
    )

    /** An app's colors and matching scene. Apps without tuned colors get a set made from their own icon. */
    fun app(pkg: String, hsv: FloatArray?, dark: Boolean): Pair<Skin, String>? {
        brands[pkg]?.let { b ->
            val c = if (dark) b.d else b.l
            return build(dark, hex(c[0]), hex(c[1]), hex(c[2])) to b.scene
        }
        val h = hsv?.get(0) ?: return null
        val scene = when {
            h in 75f..165f -> "app-green"
            h in 165f..212f -> "app-sky"
            h in 212f..252f -> "app-blue"
            h in 252f..325f -> "app-purple"
            h in 18f..75f -> "app-lava"
            else -> "app-red"
        }
        fun c(s: Float, v: Float) = Color.HSVToColor(floatArrayOf(h, s, v))
        val skin = if (dark) {
            var v = 0.34f
            while (v > 0.1f && contrast(c(0.78f, v), Color.WHITE) < 10f) v -= 0.02f
            build(true, c(0.78f, v), c(0.38f, 1f), c(0.20f, 0.86f))
        } else {
            val bg = c(0.11f, 0.97f)
            var v = 0.62f
            while (v > 0.1f && contrast(bg, c(0.92f, v)) < 5.5f) v -= 0.02f
            build(false, bg, c(0.92f, v), c(0.40f, 0.36f))
        }
        return skin to scene
    }

    private fun lum(c: Int): Double {
        fun f(x: Int): Double { val v = x / 255.0; return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * f(Color.red(c)) + 0.7152 * f(Color.green(c)) + 0.0722 * f(Color.blue(c))
    }
    private fun contrast(a: Int, b: Int): Float {
        val x = lum(a); val y = lum(b)
        return ((maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)).toFloat()
    }
}

/**
 * Vale's mark: one loose pen scribble on a 64x32 field. It holds still on the home screen, ripples slowly
 * while Vale is open, and moves faster while Vale is working something out.
 */
class SquiggleView(context: Context, private val stroke: Float, private val shadow: Boolean = false) : View(context) {
    enum class Motion(val speed: Float, val size: Float) { STILL(0f, 0f), OPEN(1.5f, 1.7f), THINKING(5.6f, 2.5f) }

    var color: Int = Color.WHITE
        set(v) { if (field != v) { field = v; invalidate() } }
    var motion = Motion.STILL
        set(v) { if (field != v) { field = v; last = 0L; postInvalidateOnAnimation() } }

    private val path = Path()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private var phase = 0f
    private var speed = 0f
    private var size = 0f
    private var last = 0L

    /**
     * The scribble as a string of points with a wave travelling along it, joined into one unbroken curve
     * (each point steers the line, the line passes through the midpoints), so it can never kink.
     */
    private fun shape() {
        val s = minOf(width / 64f, height / 32f)
        val ox = (width - 64f * s) / 2f; val oy = (height - 32f * s) / 2f
        val n = PTS.size / 2 - 1
        fun x(i: Int) = ox + s * (PTS[i * 2] + size * 0.55f * kotlin.math.cos(i * TURN / n - phase))
        fun y(i: Int) = oy + s * (PTS[i * 2 + 1] + size * kotlin.math.sin(i * TURN / n - phase))
        path.rewind()
        path.moveTo(x(0), y(0))
        var px = x(1); var py = y(1)
        for (i in 1 until n) {
            val nx = x(i + 1); val ny = y(i + 1)
            path.quadTo(px, py, (px + nx) / 2f, (py + ny) / 2f)
            px = nx; py = ny
        }
        path.lineTo(px, py)
        p.strokeWidth = stroke * s
    }

    override fun onDraw(canvas: Canvas) {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else ((now - last) / 1000f).coerceAtMost(0.05f)
        last = now
        val ease = 1f - kotlin.math.exp(-dt * 2.6f)     // speed up and settle down gently
        speed += (motion.speed - speed) * ease
        size += (motion.size - size) * ease
        phase = (phase + speed * dt) % (2f * Math.PI.toFloat())
        if (motion == Motion.STILL && size < 0.02f) { size = 0f; speed = 0f }
        shape()
        if (shadow) {   // two soft passes: cheap, and never smudgy
            canvas.save(); canvas.translate(0f, u(2f))
            val w = p.strokeWidth
            p.color = Color.argb(26, 0, 0, 0); p.strokeWidth = w + u(10f); canvas.drawPath(path, p)
            p.color = Color.argb(34, 0, 0, 0); p.strokeWidth = w + u(4f); canvas.drawPath(path, p)
            p.strokeWidth = w; canvas.restore()
        }
        p.color = color
        canvas.drawPath(path, p)
        if (motion != Motion.STILL || size > 0f) postInvalidateOnAnimation() else last = 0L
    }

    internal companion object {
        private const val TURN = 9.424778f      // one and a half waves along the line
        /** The pen stroke, as 73 evenly spaced points. */
        val PTS: FloatArray = Path().apply {
            moveTo(4f, 17f)
            cubicTo(8f, 5f, 16f, 3f, 16f, 11f); cubicTo(16f, 19f, 9f, 28f, 15f, 28f)
            cubicTo(23f, 28f, 25f, 5f, 32f, 6f); cubicTo(38f, 7f, 29f, 22f, 35f, 23f)
            cubicTo(41f, 24f, 43f, 9f, 48f, 11f); cubicTo(53f, 13f, 46f, 20f, 51f, 22f)
            cubicTo(55f, 23.5f, 58f, 20f, 60f, 17f)
        }.let { stroke ->
            val m = android.graphics.PathMeasure(stroke, false)
            val at = FloatArray(2)
            FloatArray(146).also { out ->
                for (i in 0..72) { m.getPosTan(m.length * i / 72f, at, null); out[i * 2] = at[0]; out[i * 2 + 1] = at[1] }
            }
        }
    }
}
