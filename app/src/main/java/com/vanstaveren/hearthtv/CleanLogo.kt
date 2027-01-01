package com.vanstaveren.hearthtv

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.DisplayMetrics
import android.util.LruCache
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * An app's own logo with no box around it. Uses the artwork already inside the installed app:
 *  1. its TV banner, with the plain or gently shaded background lifted off;
 *  2. otherwise the front layer of its icon, which has no background to begin with;
 *  3. otherwise nothing: the app's name on the left is enough, and a boxed icon would look wrong here.
 */
object CleanLogo {
    private const val W = 640
    private val cache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val none = HashSet<String>()

    fun cached(pkg: String): Bitmap? = cache.get(pkg)

    /** Off the main thread. */
    @Synchronized
    fun get(ctx: Context, app: AppEntry): Bitmap? {
        cache.get(app.pkg)?.let { return it }
        if (app.pkg in none || app.isSpecial) return null
        val (b, how) = make(ctx, app)
        Diag.log(ctx, "logo ${app.pkg}: $how${if (b != null) " ${b.width}x${b.height}" else ""}")
        if (b == null) none += app.pkg else cache.put(app.pkg, b)
        return b
    }

    private fun make(ctx: Context, app: AppEntry): Pair<Bitmap?, String> {
        val pm = ctx.packageManager
        val banner = try { sharpBanner(pm, app) } catch (_: Exception) { null }
        var why = "no banner"
        if (banner != null && banner.intrinsicWidth > 0 && banner.intrinsicWidth.toFloat() / maxOf(1, banner.intrinsicHeight) >= 1.3f) {
            val h = (W * banner.intrinsicHeight.toFloat() / banner.intrinsicWidth).toInt()
            val b = Bitmap.createBitmap(W, h, Bitmap.Config.ARGB_8888)
            banner.setBounds(0, 0, W, h); banner.draw(Canvas(b))
            val px = IntArray(W * h); b.getPixels(px, 0, W, 0, 0, W, h); b.recycle()
            val (out, note) = lift(px, W, h)
            if (out != null) return trim(out, W, h) to "banner ($note)"
            why = "banner kept its background: $note"
        }
        if (Build.VERSION.SDK_INT >= 26) try {
            val res = pm.getResourcesForApplication(app.pkg)
            val id = pm.getApplicationInfo(app.pkg, 0).icon
            val icon = (if (id != 0) res.getDrawableForDensity(id, DisplayMetrics.DENSITY_XXXHIGH, null) else null) ?: pm.getApplicationIcon(app.pkg)
            val fg = (icon as? AdaptiveIconDrawable)?.foreground
            if (fg != null) {
                val n = 512
                val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
                fg.setBounds(0, 0, n, n); fg.draw(Canvas(b))
                val px = IntArray(n * n); b.getPixels(px, 0, n, 0, 0, n, n); b.recycle()
                val filled = px.count { Color.alpha(it) > 40 }.toFloat() / px.size
                if (filled in 0.01f..0.62f) { brighten(px); return trim(px, n, n) to "icon front layer ($why)" }
                why += "; icon layer fills the square"
            }
        } catch (e: Exception) { why += "; ${e.message}" }
        return null to "none ($why)"
    }

    private fun sharpBanner(pm: PackageManager, app: AppEntry): Drawable? {
        val ai = pm.getApplicationInfo(app.pkg, 0)
        val res = pm.getResourcesForApplication(ai)
        val act = app.component?.let { try { pm.getActivityInfo(it, 0) } catch (_: Exception) { null } }
        for (id in listOf(act?.banner ?: 0, ai.banner)) if (id != 0) {
            try { res.getDrawableForDensity(id, DisplayMetrics.DENSITY_XXXHIGH, null)?.let { return it } } catch (_: Exception) {}
        }
        return pm.getApplicationBanner(ai) ?: app.component?.let { pm.getActivityBanner(it) }
    }

    /**
     * Take the background off. The colors along the edge are fitted with a flat plane per channel, which
     * covers solid fills and smooth gradients; if the edge doesn't fit (a photo, a busy pattern) give up.
     */
    internal fun lift(px: IntArray, w: Int, h: Int): Pair<IntArray?, String> {
        var clear = 0
        val edge = ArrayList<Int>()
        // A little inside the border, so rounded corners and hairline frames don't confuse it.
        for (inset in intArrayOf(h / 40 + 1, h / 16 + 2)) {
            for (x in inset until w - inset step 3) { edge += inset * w + x; edge += (h - 1 - inset) * w + x }
            for (y in inset until h - inset step 3) { edge += y * w + inset; edge += y * w + w - 1 - inset }
        }
        for (i in edge) if (Color.alpha(px[i]) < 24) clear++
        if (clear > edge.size * 0.9) { brighten(px); return px to "already clear" }
        if (clear > edge.size * 0.1) return null to "partly clear edge"

        val fit = Array(3) { ch ->
            fun v(c: Int) = when (ch) { 0 -> Color.red(c); 1 -> Color.green(c); else -> Color.blue(c) }.toDouble()
            plane(edge, px, w, h, ::v)
        }
        fun bg(x: Int, y: Int, ch: Int): Float { val f = fit[ch]; return (f[0] + f[1] * (x.toDouble() / w - 0.5) + f[2] * (y.toDouble() / h - 0.5)).toFloat() }
        var miss = 0
        for (i in edge) {
            val x = i % w; val y = i / w; val c = px[i]
            val d = dist(Color.red(c) - bg(x, y, 0), Color.green(c) - bg(x, y, 1), Color.blue(c) - bg(x, y, 2))
            if (d > 26f) miss++
        }
        if (miss > edge.size * 0.06) return null to "busy edge"

        val lo = 16f; val hi = 74f
        val out = IntArray(px.size)
        var kept = 0
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x; val c = px[i]
            val r = Color.red(c).toFloat(); val g = Color.green(c).toFloat(); val b = Color.blue(c).toFloat()
            val br = bg(x, y, 0); val bgG = bg(x, y, 1); val bb = bg(x, y, 2)
            val a = ((dist(r - br, g - bgG, b - bb) - lo) / (hi - lo)).coerceIn(0f, 1f) * Color.alpha(c) / 255f
            if (a <= 0.01f) continue
            // Take the background's tint back out of the soft edge pixels, so there's no halo.
            fun un(v: Float, k: Float) = ((v - k * (1 - a)) / a).coerceIn(0f, 255f).toInt()
            out[i] = Color.argb((a * 255).toInt(), un(r, br), un(g, bgG), un(b, bb))
            if (a > 0.5f) kept++
        }
        val share = kept.toFloat() / px.size
        if (share < 0.004f) return null to "nothing left"
        if (share > 0.55f) return null to "mostly picture"
        brighten(out)
        return out to "lifted, ${(share * 100).toInt()}% ink"
    }

    private fun dist(a: Float, b: Float, c: Float) = sqrt(a * a + b * b + c * c)

    /** Least-squares plane through the edge colors, then again without the outliers (a logo touching the edge). */
    private fun plane(at: List<Int>, px: IntArray, w: Int, h: Int, v: (Int) -> Double): DoubleArray {
        var use = at
        var f = doubleArrayOf(0.0, 0.0, 0.0)
        repeat(3) {
            val m = Array(3) { DoubleArray(4) }
            for (i in use) {
                val q = doubleArrayOf(1.0, (i % w).toDouble() / w - 0.5, (i / w).toDouble() / h - 0.5); val z = v(px[i])
                for (a in 0..2) { for (b in 0..2) m[a][b] += q[a] * q[b]; m[a][3] += q[a] * z }
            }
            f = solve(m) ?: return f
            val g = f
            use = at.filter { i -> abs(g[0] + g[1] * ((i % w).toDouble() / w - 0.5) + g[2] * ((i / w).toDouble() / h - 0.5) - v(px[i])) < 18 }.ifEmpty { at }
        }
        return f
    }

    private fun solve(m: Array<DoubleArray>): DoubleArray? {
        for (i in 0..2) {
            val p = (i..2).maxByOrNull { abs(m[it][i]) }!!
            val t = m[i]; m[i] = m[p]; m[p] = t
            if (abs(m[i][i]) < 1e-9) return null
            for (k in 0..2) if (k != i) { val f = m[k][i] / m[i][i]; for (j in i..3) m[k][j] -= f * m[i][j] }
        }
        return DoubleArray(3) { m[it][3] / m[it][it] }
    }

    /** Black or dark-gray lettering would vanish on a landscape: turn it white, leave real colors alone. */
    private fun brighten(px: IntArray) {
        for (i in px.indices) {
            val c = px[i]; val a = Color.alpha(c); if (a == 0) continue
            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
            if (mx - mn < 46 && mx < 130) { val v = 255 - mx / 6; px[i] = Color.argb(a, v, v, v) }
        }
    }

    private fun trim(px: IntArray, w: Int, h: Int): Bitmap {
        var l = w; var t = h; var r = -1; var b = -1
        for (y in 0 until h) for (x in 0 until w) if (Color.alpha(px[y * w + x]) > 30) {
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
        }
        val full = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        if (r < l || b < t) return full
        return Bitmap.createBitmap(full, l, t, r - l + 1, b - t + 1)
    }
}
