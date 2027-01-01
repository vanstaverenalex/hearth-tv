package com.vanstaveren.hearthtv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The landscapes in the right-hand panel. Each one is a still (built into the app, so it's instant)
 * plus a slow seamless 4K loop that is downloaded once. The still is the loop's first frame, so the
 * hand-over from picture to video can't be seen.
 */
object Scenes {
    private const val LIST_URL = "https://raw.githubusercontent.com/vanstaverenalex/hearth-tv/main/scenes.json"
    private const val MIN_FREE = 900L * 1024 * 1024

    data class Scene(val id: String, val version: Int, val use: String, val place: String?)

    @Volatile private var list: List<Scene> = emptyList()
    @Volatile private var base = ""
    private var refreshedAt = 0L

    private fun parse(text: String) {
        val root = JSONObject(text)
        val arr = root.getJSONArray("scenes")
        list = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Scene(o.getString("id"), o.optInt("v", 1), o.optString("use", "app"), o.optString("place", "").ifBlank { null })
        }
        base = root.optString("release", "")
    }

    private fun load(ctx: Context) {
        if (list.isNotEmpty()) return
        synchronized(this) {
            if (list.isEmpty()) try { parse(ctx.assets.open("scenes.json").bufferedReader().use { it.readText() }) } catch (_: Exception) {}
        }
    }

    /** Pick up re-made clips now and then. Off the main thread. */
    private fun refresh(ctx: Context) {
        load(ctx)
        if (System.currentTimeMillis() - refreshedAt < 12 * 3600_000L) return
        refreshedAt = System.currentTimeMillis()
        try {
            val c = (URL(LIST_URL).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 8000 }
            if (c.responseCode == 200) parse(c.inputStream.bufferedReader().use { it.readText() })
            c.disconnect()
        } catch (_: Exception) {}
    }

    fun placeOf(ctx: Context, id: String): String? { load(ctx); return list.firstOrNull { it.id == id }?.place }

    /** Scenes for the home screen in this mode, in a steady order. */
    private fun home(ctx: Context, dark: Boolean): List<String> {
        load(ctx)
        return list.filter { it.use == if (dark) "home-dark" else "home-light" }.map { it.id }
            .ifEmpty { listOf(if (dark) "clouds-at-dusk" else "mountain-lake-calm") }
    }

    fun vale(dark: Boolean) = if (dark) "sea-of-clouds" else "clouds-over-ridge"

    private fun sp(ctx: Context) = ctx.getSharedPreferences("hearth_bg", 0)
    private fun key(dark: Boolean) = if (dark) "scene_dark" else "scene_light"

    fun homeScene(ctx: Context, dark: Boolean): String {
        val all = home(ctx, dark)
        return sp(ctx).getString(key(dark), null)?.takeIf { it in all } ?: all.first()
    }

    fun nextHomeScene(ctx: Context, dark: Boolean): String {
        val all = home(ctx, dark)
        val n = all[(all.indexOf(homeScene(ctx, dark)) + 1) % all.size]
        sp(ctx).edit().putString(key(dark), n).apply()
        return n
    }

    // ---------------------------------------------------------------- stills

    private val stills = object : LruCache<String, Bitmap>(28 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun cachedStill(id: String): Bitmap? = stills.get(id)

    /** Off the main thread (about 20 ms). */
    fun still(ctx: Context, id: String): Bitmap? = stills.get(id) ?: try {
        ctx.assets.open("scenes/$id.jpg").use { BitmapFactory.decodeStream(it) }?.also { stills.put(id, it) }
    } catch (_: Exception) { null }

    // ---------------------------------------------------------------- clips

    private fun dir(ctx: Context) = File(ctx.filesDir, "scenes").apply { mkdirs() }
    private fun file(ctx: Context, s: Scene) = File(dir(ctx), "${s.id}.v${s.version}.mp4")

    /** The moving clip, if it's already on the TV. */
    fun clip(ctx: Context, id: String): File? {
        load(ctx)
        val s = list.firstOrNull { it.id == id } ?: return null
        return file(ctx, s).takeIf { it.exists() && it.length() > 0 }
    }

    /** Fetch the clips we'll need, one at a time. Slow; its own thread. [ready] is called as each one lands. */
    fun fetch(ctx: Context, ids: List<String>, ready: (String) -> Unit) {
        refresh(ctx)
        // The old app's full-screen clips aren't used any more; give that space back.
        File(ctx.filesDir, "bg").takeIf { it.exists() }?.deleteRecursively()
        val want = ids.distinct().mapNotNull { id -> list.firstOrNull { it.id == id } }
        val keep = want.map { file(ctx, it).name }.toSet()
        dir(ctx).listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
        for (s in want) {
            val f = file(ctx, s)
            if (f.exists() && f.length() > 0) continue
            if (dir(ctx).usableSpace < MIN_FREE) { Diag.log(ctx, "scenes: low on storage, keeping ${s.id} as a picture"); return }
            try {
                val tmp = File(dir(ctx), "${s.id}.part")
                val c = (URL("$base${s.id}.mp4").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000; readTimeout = 30000; instanceFollowRedirects = true
                }
                if (c.responseCode !in 200..299) { Diag.log(ctx, "scenes: ${s.id} HTTP ${c.responseCode}"); c.disconnect(); continue }
                val expected = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
                c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it, 1 shl 16) } }
                c.disconnect()
                if (expected > 0 && tmp.length() != expected) { tmp.delete(); continue }
                tmp.renameTo(f)
                ready(s.id)
            } catch (e: Exception) { Diag.log(ctx, "scenes: ${s.id} ${e.message}") }
        }
    }
}
