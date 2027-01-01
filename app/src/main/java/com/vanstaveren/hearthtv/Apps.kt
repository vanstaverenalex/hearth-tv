package com.vanstaveren.hearthtv

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/** One launchable thing on the home screen. Special tiles use a package name starting with "__". */
data class AppEntry(
    val pkg: String,
    val component: ComponentName?,
    val label: String,
    val isTvApp: Boolean,
) {
    val isSpecial get() = pkg.startsWith("__")
}

object Specials {
    const val SETTINGS = "__settings__"
    const val FIRE_HOME = "__firehome__"
}

/** Finds installed apps and remembers each one's main color. */
class AppRepository(private val context: Context) {

    private val pm = context.packageManager
    /** The main color of each app's icon (hue, saturation, value), or missing when it's black, white or gray. */
    private val hues = java.util.concurrent.ConcurrentHashMap<String, FloatArray>()
    private val looked = java.util.Collections.synchronizedSet(HashSet<String>())

    fun hue(pkg: String): FloatArray? = hues[pkg]

    fun load(): List<AppEntry> {
        val found = LinkedHashMap<String, AppEntry>()
        val categories = listOf(
            Intent.CATEGORY_LEANBACK_LAUNCHER to true,
            Intent.CATEGORY_LAUNCHER to false,
        )
        for ((category, isTv) in categories) {
            val query = Intent(Intent.ACTION_MAIN).addCategory(category)
            val results = try { pm.queryIntentActivities(query, 0) } catch (e: Exception) { emptyList() }
            for (ri in results) {
                val pkg = ri.activityInfo.packageName
                if (pkg == context.packageName || found.containsKey(pkg)) continue
                val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
                found[pkg] = AppEntry(pkg, ComponentName(pkg, ri.activityInfo.name), label, isTv)
            }
        }
        for (app in found.values) if (looked.add(app.pkg)) mainColor(app.pkg)?.let { hues[app.pkg] = it }
        return found.values.sortedBy { it.label.lowercase() }
    }

    private fun mainColor(pkg: String): FloatArray? = try {
        val d = pm.getApplicationIcon(pkg)
        val n = 24
        val bmp = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, n, n); d.draw(android.graphics.Canvas(bmp))
        val weight = FloatArray(24); val hsv = FloatArray(3)
        var colored = 0
        for (x in 0 until n) for (y in 0 until n) {
            val p = bmp.getPixel(x, y)
            if (android.graphics.Color.alpha(p) < 128) continue
            android.graphics.Color.colorToHSV(p, hsv)
            if (hsv[1] < 0.28f || hsv[2] < 0.18f) continue
            weight[(hsv[0] / 15f).toInt() % 24] += hsv[1] * hsv[2]; colored++
        }
        if (colored < n * n / 16) null
        else { val b = weight.indices.maxByOrNull { weight[it] + 0.5f * (weight[(it + 1) % 24] + weight[(it + 23) % 24]) }!!; floatArrayOf(b * 15f + 7.5f, 0.8f, 0.8f) }
    } catch (e: Exception) { null }

    fun launchIntent(app: AppEntry): Intent? {
        val intent = (if (app.isTvApp) pm.getLeanbackLaunchIntentForPackage(app.pkg) else null)
            ?: pm.getLaunchIntentForPackage(app.pkg)
            ?: app.component?.let { Intent(Intent.ACTION_MAIN).setComponent(it) }
        return intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/** Remembers favorites (in order) and hidden apps on this TV. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("hearth", Context.MODE_PRIVATE)

    var favorites: MutableList<String>
        get() = sp.getString("favorites", "")!!.split(",").filter { it.isNotBlank() }.toMutableList()
        set(value) { sp.edit().putString("favorites", value.joinToString(",")).apply() }

    var hidden: MutableSet<String>
        get() = sp.getStringSet("hidden", emptySet())!!.toMutableSet()
        set(value) { sp.edit().putStringSet("hidden", value).apply() }

    var seeded: Boolean
        get() = sp.getBoolean("seeded", false)
        set(value) { sp.edit().putBoolean("seeded", value).apply() }

    /** Theme: "dark", "light" or "auto". */
    var mode: String
        get() = sp.getString("mode", "auto")!!
        set(value) { sp.edit().putString("mode", value).apply() }

    /** First run: pin the family's main apps first, then other common ones. */
    fun seedFavorites(installed: Collection<String>) {
        if (seeded) return
        val common = listOf(
            "com.hulu.plus",                     // Hulu
            "com.disney.disneyplus",             // Disney+
            "com.tubitv",                        // Tubi
            "com.amazon.firetv.youtube",         // YouTube
            "com.google.android.youtube.tv",     // YouTube (Android TV build)
            "com.netflix.ninja",                 // Netflix
            "com.wbd.stream",                    // Max
            "com.amazon.avod",                   // Prime Video
        )
        favorites = common.filter { it in installed }.take(6).toMutableList()
        seeded = true
    }
}
