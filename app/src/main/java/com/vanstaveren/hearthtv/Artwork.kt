package com.vanstaveren.hearthtv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Show posters for the guide's preview: Gracenote artwork, cached on disk and in a small memory cache. */
object Art {
    private val mem = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val missing = HashSet<String>()
    private val loading = HashSet<String>()
    private val io = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun get(id: String): Bitmap? = mem.get(id)

    fun request(ctx: Context, id: String, done: () -> Unit) {
        synchronized(loading) { if (mem.get(id) != null || id in missing || !loading.add(id)) return }
        io.execute {
            val dir = File(ctx.cacheDir, "art360").apply { mkdirs() }
            val f = File(dir, "$id.jpg")
            var bmp: Bitmap? = null
            try {
                if (!f.exists()) {
                    val c = (URL("https://zpmc.tmsimg.com/assets/$id.jpg?w=360").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8000; readTimeout = 12000
                        setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 11; AFT) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124 Safari/537.36")
                    }
                    if (c.responseCode == 200) c.inputStream.use { i -> f.outputStream().use { it.write(i.readBytes()) } }
                    c.disconnect()
                    // keep the disk cache small
                    dir.listFiles()?.takeIf { it.size > 400 }?.sortedBy { it.lastModified() }?.take(100)?.forEach { it.delete() }
                }
                if (f.exists()) bmp = BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })
            } catch (_: Exception) {}
            synchronized(loading) { loading.remove(id); if (bmp == null) missing.add(id) }
            if (bmp != null) { mem.put(id, bmp); main.post(done) }
        }
    }
}

/** Downloads and caches channel logos (small PNGs) for the guide. */
object Logos {
    private val mem = HashMap<String, Bitmap?>()
    private val loading = HashSet<String>()
    private val io = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    fun get(url: String): Bitmap? = synchronized(mem) { mem[url] }

    fun request(ctx: Context, url: String, done: () -> Unit) {
        synchronized(mem) { if (mem.containsKey(url) || !loading.add(url)) return }
        io.execute {
            val f = File(File(ctx.cacheDir, "logos").apply { mkdirs() }, url.substringAfterLast('/'))
            var bmp: Bitmap? = null
            try {
                if (!f.exists() || System.currentTimeMillis() - f.lastModified() > 3 * 24 * 3600_000L) {
                    val c = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 10000 }
                    if (c.responseCode == 200) c.inputStream.use { i -> f.outputStream().use { it.write(i.readBytes()) } }
                    c.disconnect()
                }
                if (f.exists()) bmp = BitmapFactory.decodeFile(f.absolutePath)?.let { trimmed(it) }
            } catch (_: Exception) {}
            synchronized(mem) { mem[url] = bmp; loading.remove(url) }
            if (bmp != null) main.post(done)
        }
    }

    /** Logos arrive padded on a 320x160 canvas; crop to the visible part so sizing is consistent. */
    private fun trimmed(b: Bitmap): Bitmap {
        var l = b.width; var t = b.height; var r = -1; var btm = -1
        for (y in 0 until b.height step 2) for (x in 0 until b.width step 2) {
            if (Color.alpha(b.getPixel(x, y)) > 16) { if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > btm) btm = y }
        }
        if (r < l || btm < t) return b
        return Bitmap.createBitmap(b, l, t, minOf(b.width - l, r - l + 2), minOf(b.height - t, btm - t + 2))
    }
}
