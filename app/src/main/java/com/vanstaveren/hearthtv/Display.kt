package com.vanstaveren.hearthtv

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import java.util.Calendar

/**
 * Light/dark mode and the TV backlight.
 *
 * Android has no standard backlight API for TVs; TCL/Toshiba keep it in their own
 * picture settings. Some TVs expose it as a hidden setting (e.g. "picture_backlight").
 * We scan for any backlight-like setting and, if the app was granted
 * WRITE_SECURE_SETTINGS during setup, write 0 (dark) or 100 (light) to it.
 */
object Display {
    private const val TAG = "HearthDisplay"
    private val pattern = Regex("(?i)backlight|picture.*bright|panel.*bright")

    data class Found(val table: String, val key: String, val value: String?)

    fun isDark(prefs: Prefs, weather: WeatherNow?): Boolean = when (prefs.mode) {
        "dark" -> true
        "light" -> false
        else -> {
            val now = System.currentTimeMillis()
            val rise = weather?.sunriseMs
            val set = weather?.sunsetMs
            if (rise != null && set != null) now < rise || now > set
            else Calendar.getInstance().get(Calendar.HOUR_OF_DAY).let { it < 7 || it >= 19 }
        }
    }

    fun canWriteSecure(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** Every setting on this TV whose name looks like a backlight control. */
    fun scan(ctx: Context): List<Found> {
        val out = ArrayList<Found>()
        val tables = listOf(
            "global" to Settings.Global.CONTENT_URI,
            "system" to Settings.System.CONTENT_URI,
            "secure" to Settings.Secure.CONTENT_URI,
        )
        for ((name, uri) in tables) {
            try {
                ctx.contentResolver.query(uri, arrayOf("name", "value"), null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val key = c.getString(0) ?: continue
                        if (pattern.containsMatchIn(key)) out += Found(name, key, c.getString(1))
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "scan $name failed: ${e.message}")
            }
        }
        // Known names some TV makers use, in case the table listing is restricted.
        for (key in listOf("picture_backlight", "backlight", "tv_picture_backlight", "picture_backlight_level")) {
            if (out.none { it.key == key }) {
                val v = try { Settings.Global.getString(ctx.contentResolver, key) } catch (e: Exception) { null }
                if (v != null) out += Found("global", key, v)
            }
        }
        out.forEach { Log.i(TAG, "found ${it.table}/${it.key}=${it.value}") }
        return out
    }

    /** Push the backlight to 0 (dark) or max (light). Returns a short status line. */
    fun applyBacklight(ctx: Context, dark: Boolean): String {
        val found = scan(ctx)
        // Fire TV smart TVs (e.g. Fire OS 8) drive the panel backlight from screen_brightness (0-255).
        val brightness = applyScreenBrightness(ctx, dark)
        if (found.isEmpty()) return brightness ?: "No backlight setting found on this TV"
        if (!canWriteSecure(ctx)) return "Backlight found (${found.first().key}); needs one-time setup permission"
        var wrote = 0
        for (f in found) {
            val target = if (dark) 0 else 100
            try {
                val ok = when (f.table) {
                    "global" -> Settings.Global.putInt(ctx.contentResolver, f.key, target)
                    "secure" -> Settings.Secure.putInt(ctx.contentResolver, f.key, target)
                    else -> Settings.System.putInt(ctx.contentResolver, f.key, target)
                }
                if (ok) wrote++
                // Nudge any app watching this setting.
                ctx.contentResolver.notifyChange(Uri.withAppendedPath(Settings.Global.CONTENT_URI, f.key), null)
                Log.i(TAG, "set ${f.table}/${f.key}=$target ok=$ok")
            } catch (e: Exception) {
                Log.w(TAG, "set ${f.key} failed: ${e.message}")
            }
        }
        return if (wrote > 0) "Backlight set to ${if (dark) "0" else "100"}" else "Couldn't change backlight"
    }

    private fun saved(ctx: Context) = ctx.getSharedPreferences("hearth", Context.MODE_PRIVATE)

    /** How bright the family wants this mode, 0 to 100. Until they choose: dark is dim, light is bright. */
    private fun level(ctx: Context, dark: Boolean) = saved(ctx).getInt(if (dark) "bright_dark" else "bright_light", if (dark) 0 else 100)

    /** The screen's brightness now, 0 to 100, or null if this TV won't say or won't let us change it. */
    fun brightness(ctx: Context): Int? = try {
        if (!canWriteSecure(ctx) && !Settings.System.canWrite(ctx)) null
        else Math.round(Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 2.55f).coerceIn(0, 100)
    } catch (_: Exception) { null }

    /** Sets the brightness and keeps it for this mode (light or dark). Returns what the TV says it is afterwards. */
    fun setBrightness(ctx: Context, dark: Boolean, level: Int): Int? {
        saved(ctx).edit().putInt(if (dark) "bright_dark" else "bright_light", level.coerceIn(0, 100)).apply()
        applyScreenBrightness(ctx, dark)
        return brightness(ctx)
    }

    private fun applyScreenBrightness(ctx: Context, dark: Boolean): String? {
        val cr = ctx.contentResolver
        val current = try { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS) } catch (e: Exception) { return null }
        if (!canWriteSecure(ctx) && !Settings.System.canWrite(ctx)) return "Screen brightness found ($current); needs setup permission"
        val target = Math.round(level(ctx, dark) * 2.55f)
        return try {
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, target)
            Log.i(TAG, "screen_brightness $current -> $target")
            "Brightness set to $target"
        } catch (e: Exception) {
            Log.w(TAG, "screen_brightness failed: ${e.message}")
            null
        }
    }

    fun homeTakeoverOn(ctx: Context): Boolean {
        val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        return enabled.contains(ctx.packageName + "/")
    }
}
