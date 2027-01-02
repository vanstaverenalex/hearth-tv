package com.vanstaveren.hearthtv

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.view.View
import android.view.WindowManager

/**
 * Brightness the phone can turn down on any Fire TV. The TVs keep their real backlight to Amazon's own menu:
 * the living room TCL saves Android's brightness number and then ignores it. So this lays a
 * see-through black sheet over whatever is showing. 100 is the TV's own picture with nothing on top, so it
 * can only go darker than what the TV is set to.
 */
object Dimmer {
    private const val KEY = "dim_level"
    private const val DARKEST = 0.15f       // at 0 the picture still shows, so nobody thinks the TV broke
    private var sheet: View? = null

    fun level(ctx: Context) = ctx.getSharedPreferences("hearth", Context.MODE_PRIVATE).getInt(KEY, 100).coerceIn(0, 100)

    /** Main thread. */
    fun set(s: AccessibilityService, level: Int) {
        s.getSharedPreferences("hearth", Context.MODE_PRIVATE).edit().putInt(KEY, level.coerceIn(0, 100)).apply()
        show(s)
    }

    /** Puts the saved level on the screen. Main thread. */
    fun show(s: AccessibilityService) {
        val level = level(s)
        val windows = s.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dark = (1f - DARKEST) * (1f - level / 100f)
        if (level == 100) {                 // nothing on top at full, so video plays exactly as before
            sheet?.let { old -> sheet = null; old.animate().alpha(0f).setDuration(200).withEndAction { remove(windows, old) }.start() }
            return
        }
        val v = sheet ?: View(s).apply { setBackgroundColor(Color.BLACK); alpha = 0f }.also {
            val p = WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
            if (Build.VERSION.SDK_INT >= 30) p.fitInsetsTypes = 0
            p.title = "Vale brightness"
            windows.addView(it, p); sheet = it
        }
        v.animate().alpha(dark).setDuration(200).start()
    }

    /** The service is going away, and its windows with it. */
    fun gone(s: AccessibilityService) { sheet?.let { remove(s.getSystemService(Context.WINDOW_SERVICE) as WindowManager, it) }; sheet = null }

    private fun remove(windows: WindowManager, v: View) { try { windows.removeViewImmediate(v) } catch (_: Exception) {} }
}
