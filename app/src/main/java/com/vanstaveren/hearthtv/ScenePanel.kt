package com.vanstaveren.hearthtv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

/**
 * The right-hand panel: a landscape, the clock, and either a clean logo or (in Live TV) the show you're on.
 * Stills change instantly; the 4K loop takes over once you've stopped moving for a moment, so scrolling
 * through apps never starts and stops video decoders.
 */
class ScenePanel(context: Context) : FrameLayout(context), SurfaceHolder.Callback {

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val video = SurfaceView(context)
    private val front = ImageView(context)      // the still on top
    private val back = ImageView(context)       // the one it is replacing
    private val dim = View(context)
    private val clock = TextView(context)
    private val date = TextView(context)
    private val sky = TextView(context)
    private val squiggle = SquiggleView(context, 4f, shadow = true).apply { setPadding(0, 0, 0, 0) }
    private val logo = ImageView(context)
    private val place = TextView(context)
    private val show = LinearLayout(context)
    private val poster = ImageView(context)
    private val showTitle = TextView(context)
    private val showWhen = TextView(context)
    private val bar = ProgressLine(context)
    private val showAbout = TextView(context)

    private var player: MediaPlayer? = null
    private var surfaceReady = false
    private var running = false
    private var scene = ""
    private var posterId: String? = null

    init {
        clipChildren = false
        video.holder.addCallback(this)
        // The clip is a hair wider than the panel; the extra hides under the left side.
        addView(video, LayoutParams(ui(464f), -1, Gravity.CENTER_HORIZONTAL))
        for (v in listOf(back, front)) { v.scaleType = ImageView.ScaleType.CENTER_CROP; addView(v, LayoutParams(ui(464f), -1, Gravity.CENTER_HORIZONTAL)) }
        back.visibility = INVISIBLE

        addView(View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(158, 0, 0, 0), Color.argb(128, 0, 0, 0), Color.TRANSPARENT))
        }, LayoutParams(-1, ui(340f)))
        dim.setBackgroundColor(0xFF141C1F.toInt()); dim.alpha = 0f
        addView(dim, LayoutParams(-1, -1))

        val top = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        clock.look(88f, 500, -0.05f); clock.setSingleLine()      // one line, always: a wrapped clock loses its minutes
        date.look(18f, 500); sky.look(18f, 500)
        for (t in listOf(clock, date, sky, place, showTitle, showWhen, showAbout)) t.setTextColor(Color.WHITE)
        top.addView(clock)
        top.addView(date, LinearLayout.LayoutParams(-2, -2).apply { topMargin = ui(8f) })
        top.addView(sky, LinearLayout.LayoutParams(-2, -2).apply { topMargin = ui(6f) })
        // A set width: left to wrap, the column is only as wide as the date and cuts the clock off.
        addView(top, LayoutParams(ui(412f), -2).apply { leftMargin = ui(32f); topMargin = ui(40f) })

        addView(squiggle, LayoutParams(ui(300f), ui(170f), Gravity.CENTER).apply { topMargin = ui(66f) })
        logo.scaleType = ImageView.ScaleType.FIT_CENTER
        addView(logo, LayoutParams(ui(300f), ui(170f), Gravity.CENTER).apply { topMargin = ui(66f) })
        logo.alpha = 0f

        place.look(16f, 500); place.alpha = 0f
        place.setShadowLayer(u(3f), 0f, u(1f), Color.argb(150, 0, 0, 0))
        addView(place, LayoutParams(-2, -2, Gravity.BOTTOM).apply { leftMargin = ui(32f); bottomMargin = ui(40f) })

        // Live TV: poster, title, time, progress, description
        show.orientation = LinearLayout.VERTICAL
        poster.scaleType = ImageView.ScaleType.CENTER_CROP
        poster.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, u(16f))
        }
        poster.clipToOutline = true
        show.addView(poster, LinearLayout.LayoutParams(ui(153f), ui(204f)).apply { bottomMargin = ui(18f) })
        showTitle.look(32f, 600, -0.03f); showTitle.maxLines = 2; showTitle.ellipsize = TextUtils.TruncateAt.END
        showWhen.look(18f, 500); showWhen.maxLines = 1; showWhen.ellipsize = TextUtils.TruncateAt.END
        showAbout.look(18f, 500); showAbout.maxLines = 3; showAbout.ellipsize = TextUtils.TruncateAt.END; showAbout.setLineSpacing(0f, 1.2f)
        show.addView(showTitle, LinearLayout.LayoutParams(-1, -2))
        show.addView(showWhen, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui(10f) })
        show.addView(bar, LinearLayout.LayoutParams(-1, ui(6f)).apply { topMargin = ui(16f) })
        show.addView(showAbout, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui(16f) })
        show.alpha = 0f; show.visibility = INVISIBLE
        addView(show, LayoutParams(ui(396f), -2, Gravity.BOTTOM).apply { leftMargin = ui(32f); bottomMargin = ui(40f) })
    }

    fun setClock(time: String, day: String) { clock.text = time; date.text = day }
    fun setSky(text: String) { sky.text = text }

    // ------------------------------------------------------------------ scene

    /** Change the landscape: still right away, moving clip after a short rest. */
    fun setScene(id: String) {
        if (id == scene) return
        scene = id
        main.removeCallbacks(startClip)
        val ready = Scenes.cachedStill(id)
        if (ready != null) { swapStill(ready); return }
        io.execute {
            val b = Scenes.still(context, id)
            main.post { if (scene == id && b != null) swapStill(b) }
        }
    }

    private fun swapStill(b: Bitmap) {
        // Whatever is showing now (still or video) stays underneath while the new picture fades in.
        if (front.alpha > 0.5f && front.drawable != null) {
            back.setImageDrawable(front.drawable); back.alpha = 1f; back.visibility = VISIBLE
        }
        front.animate().cancel()
        front.setImageBitmap(b)
        front.alpha = 0f
        front.animate().alpha(1f).setDuration(420).setInterpolator(Ease.out).withEndAction {
            back.visibility = INVISIBLE; back.setImageDrawable(null)
            releasePlayer()
            main.removeCallbacks(startClip)
            if (running) main.postDelayed(startClip, 700)
        }.start()
    }

    private val startClip = Runnable {
        if (running && surfaceReady && player == null) Scenes.clip(context, scene)?.let { play(it) }
    }

    /** A clip just finished downloading. */
    fun clipReady(id: String) { if (id == scene && player == null && running) { main.removeCallbacks(startClip); main.postDelayed(startClip, 300) } }

    private fun play(f: File) {
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setDataSource(f.absolutePath)
            mp.setDisplay(video.holder)
            mp.isLooping = true
            mp.setVolume(0f, 0f)
            mp.setOnInfoListener { p, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && p === player)
                    front.animate().alpha(0f).setDuration(500).setInterpolator(Ease.inOut).start()
                false
            }
            mp.setOnErrorListener { p, what, extra ->
                Diag.log(context, "scene video error $what/$extra on ${f.name}")
                if (p === player) { front.animate().cancel(); front.alpha = 1f; releasePlayer() }
                true
            }
            mp.setOnPreparedListener { it.start() }
            mp.prepareAsync()
        } catch (e: Exception) {
            Diag.log(context, "scene video: ${e.message}")
            releasePlayer()
        }
    }

    private fun releasePlayer() {
        try { player?.release() } catch (_: Exception) {}
        player = null
    }

    fun start() {
        running = true
        if (player == null) { main.removeCallbacks(startClip); main.postDelayed(startClip, 700) }
    }

    /** Let go of the video decoder completely (before another app opens: TVs have only a few). */
    fun stop() {
        running = false
        main.removeCallbacks(startClip)
        front.animate().cancel(); front.alpha = 1f
        releasePlayer()
    }

    override fun surfaceCreated(holder: SurfaceHolder) { surfaceReady = true; if (running) start() }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) { surfaceReady = false; front.animate().cancel(); front.alpha = 1f; releasePlayer() }

    // ------------------------------------------------------------------ what sits on the landscape

    private fun fade(v: View, on: Boolean) {
        v.animate().cancel()
        if (on) v.visibility = VISIBLE
        v.animate().alpha(if (on) 1f else 0f).setDuration(260).setInterpolator(Ease.out)
            .withEndAction { if (!on) v.visibility = INVISIBLE }.start()
    }

    private var logoShown: Any? = null

    var motion: SquiggleView.Motion
        get() = squiggle.motion
        set(v) { squiggle.motion = v }

    /** Our own squiggle, with where the scene was filmed. */
    fun showMark(placeName: String?) {
        if (logoShown != MARK) { logoShown = MARK; fade(squiggle, !lent); fade(logo, false); fade(show, false); dimTo(0f) }
        place.text = placeName ?: ""
        fade(place, placeName != null && !lent)
    }

    /** While the voice line has the squiggle, the landscape doesn't show a second one. */
    fun lendMark(on: Boolean) {
        if (lent == on) return
        lent = on
        if (logoShown == MARK) { squiggle.animate().cancel(); squiggle.visibility = if (on) INVISIBLE else VISIBLE; squiggle.alpha = if (on) 0f else 1f; fade(place, !on && place.text.isNotEmpty()) }
    }
    private var lent = false

    /** An app's clean logo, straight on the landscape. */
    fun showLogo(b: Bitmap?) {
        fade(squiggle, false); fade(show, false); fade(place, false); dimTo(0f)
        if (b != null && b === logoShown) { fade(logo, true); return }
        logoShown = b ?: NONE
        if (b == null) { fade(logo, false); return }
        logo.animate().cancel()
        logo.visibility = VISIBLE; logo.alpha = 0f; logo.setImageBitmap(b)
        logo.animate().alpha(1f).setDuration(320).setStartDelay(60).setInterpolator(Ease.out).withEndAction { logo.animate().startDelay = 0 }.start()
    }

    fun showProgram(title: String, time: String, progress: Float?, about: String, art: String?) {
        if (logoShown != SHOW) { logoShown = SHOW; fade(squiggle, false); fade(logo, false); fade(place, false); fade(show, true); dimTo(0.66f) }
        showTitle.text = title; showWhen.text = time; showAbout.text = about
        showAbout.visibility = if (about.isBlank()) GONE else VISIBLE
        bar.visibility = if (progress == null) GONE else VISIBLE
        bar.value = progress ?: 0f
        posterId = art
        val have = art?.let { Art.get(it) }
        poster.setImageBitmap(have)
        poster.visibility = if (have != null) VISIBLE else GONE
        if (art != null && have == null) Art.request(context, art) {
            if (posterId == art && logoShown == SHOW) Art.get(art)?.let {
                poster.setImageBitmap(it); poster.visibility = VISIBLE; poster.alpha = 0f
                poster.animate().alpha(1f).setDuration(260).start()
            }
        } else poster.alpha = 1f
    }

    private fun dimTo(a: Float) { dim.animate().cancel(); dim.animate().alpha(a).setDuration(360).setInterpolator(Ease.out).start() }

    private class ProgressLine(ctx: Context) : View(ctx) {
        var value = 0f
            set(v) { field = v; invalidate() }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        override fun onDraw(c: Canvas) {
            val rad = height / 2f
            p.color = Color.argb(72, 255, 255, 255); r.set(0f, 0f, width.toFloat(), height.toFloat()); c.drawRoundRect(r, rad, rad, p)
            if (value > 0f) { p.color = 0xFFF3D9A4.toInt(); r.right = maxOf(height.toFloat(), width * value.coerceAtMost(1f)); c.drawRoundRect(r, rad, rad, p) }
        }
    }

    private companion object { const val MARK = "mark"; const val NONE = "none"; const val SHOW = "show" }
}
