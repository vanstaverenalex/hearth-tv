package com.vanstaveren.hearthtv

import android.content.Context
import android.util.JsonReader
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.ln

/**
 * Films and shows Vale can suggest. The list is made once a week from Wikidata by a GitHub Action (tools/vale_picks.py),
 * so there's no account or key, and choosing happens here on the TV. Wikidata knows which app carried a title, not
 * whether it still does, so nothing here promises that.
 */
object Picks {
    private const val LIST = "https://github.com/vanstaverenalex/hearth-tv/releases/download/picks/picks.json"

    class Title(val name: String, val year: Int, val show: Boolean = false, val minutes: Int = 0, val rated: String = "", val critics: Int = 0,
        val fame: Int = 0, val kids: Boolean = false, val moods: Set<String> = emptySet(), val on: Map<String, String> = emptyMap())

    /** Our name for an app, its packages, what people call it, and its web address, which the app itself opens. */
    class Service(val id: String, val pkgs: List<String>, val name: String, private val address: String) { fun link(id: String) = address + id }
    val SERVICES = listOf(
        Service("hulu", listOf("com.hulu.plus"), "Hulu", "https://www.hulu.com/"),
        Service("disney", listOf("com.disney.disneyplus"), "Disney+", "https://www.disneyplus.com/browse/"),
        Service("peacock", listOf("com.peacock.peacockfiretv", "com.peacocktv.peacockandroid"), "Peacock", ""),
        Service("max", listOf("com.wbd.stream", "com.hbo.hbonow"), "HBO Max", ""),
        Service("netflix", listOf("com.netflix.ninja"), "Netflix", "https://www.netflix.com/title/"),
        Service("tubi", listOf("com.tubitv"), "Tubi", "https://tubitv.com/"),
    )

    /** What was asked for. */
    data class Wish(val moods: Set<String> = emptySet(), val show: Boolean? = null, val kids: Boolean = false, val service: String? = null,
        val maxMinutes: Int = 0, val from: Int = 0, val to: Int = 9999, val like: String? = null)

    fun where(t: Title, pkgs: Set<String>, only: String? = null): Service? = SERVICES.firstOrNull { s -> s.id in t.on && (only == null || s.id == only) && s.pkgs.any { it in pkgs } }

    /** The best few that fit, different each time: well known and well reviewed first, with a little luck mixed in. */
    fun choose(all: List<Title>, w: Wish, pkgs: Set<String>, seen: Set<String>, luck: java.util.Random, n: Int = 3): List<Title> {
        val twin = w.like?.let { l -> all.firstOrNull { it.name == l } }
        return all.asSequence().filter { t ->
            (w.show == null || t.show == w.show) && (!w.kids || t.kids) && w.moods.all { it in t.moods } && t.year in w.from..w.to &&
                (w.maxMinutes == 0 || t.minutes in 1..w.maxMinutes) && t.name !in seen && t !== twin && where(t, pkgs, w.service) != null &&
                (twin == null || (t.kids == twin.kids && t.moods.intersect(twin.moods).size >= minOf(2, twin.moods.size))) &&
                (w.kids || t.critics == 0 || t.critics >= 55)
        }.map { t ->
            val alike = if (twin == null) 0.0 else 2.0 * t.moods.intersect(twin.moods).size / (t.moods.size + twin.moods.size).coerceAtLeast(1)
            t to ln(1.0 + t.fame) * 0.55 + (if (t.critics > 0) t.critics / 100.0 else 0.62) * 1.6 + alike * 2 + luck.nextDouble() * 1.1
        }.sortedByDescending { it.second }.map { it.first }.distinctBy { it.name }.take(n).toList()
    }

    /** From the TV's copy, refreshed when it's over three days old. Off the main thread. */
    fun load(ctx: Context): List<Title> {
        val f = File(ctx.filesDir, "picks.json")
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > 3 * 86_400_000L) try {
            val c = (URL(LIST).openConnection() as HttpURLConnection).apply { connectTimeout = 10_000; readTimeout = 20_000 }
            val part = File(ctx.filesDir, "picks.part")
            try { if (c.responseCode == 200) { c.inputStream.use { i -> part.outputStream().use { i.copyTo(it) } }; if (read(part).size > 500) part.renameTo(f) } } finally { c.disconnect() }
        } catch (e: Exception) { Diag.log(ctx, "picks: $e") }
        return if (f.exists()) try { read(f) } catch (e: Exception) { Diag.log(ctx, "picks: $e"); f.delete(); emptyList() } else emptyList()
    }

    private fun read(f: File): List<Title> = JsonReader(f.bufferedReader()).use { r ->
        val out = ArrayList<Title>()
        val moods = HashMap<String, String>()           // one copy of each word, this TV has little memory
        r.beginObject()
        while (r.hasNext()) if (r.nextName() != "titles") r.skipValue() else { r.beginArray(); while (r.hasNext()) out += title(r, moods); r.endArray() }
        r.endObject(); out
    }

    private fun title(r: JsonReader, words: HashMap<String, String>): Title {
        var t = ""; var y = 0; var tv = false; var m = 0; var rate = ""; var c = 0; var p = 0; var k = false
        val g = HashSet<String>(); val s = HashMap<String, String>()
        r.beginObject()
        while (r.hasNext()) when (r.nextName()) {
            "t" -> t = r.nextString(); "y" -> y = r.nextInt(); "tv" -> tv = r.nextInt() == 1; "m" -> m = r.nextInt()
            "r" -> rate = r.nextString().let { words.getOrPut(it) { it } }; "c" -> c = r.nextInt(); "p" -> p = r.nextInt(); "k" -> k = r.nextInt() == 1
            "g" -> { r.beginArray(); while (r.hasNext()) g += r.nextString().let { words.getOrPut(it) { it } }; r.endArray() }
            "s" -> { r.beginObject(); while (r.hasNext()) s[r.nextName().let { words.getOrPut(it) { it } }] = r.nextString(); r.endObject() }
            else -> r.skipValue()
        }
        r.endObject()
        return Title(t, y, tv, m, rate, c, p, k, g, s)
    }
}
