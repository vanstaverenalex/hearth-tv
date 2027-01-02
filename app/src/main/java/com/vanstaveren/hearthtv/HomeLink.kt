package com.vanstaveren.hearthtv

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.view.KeyEvent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * This TV's line to Vale's home base in the cloud. The TV always calls out (nothing on the network can
 * call in), keeps one request open, and carries out the command that comes back. It runs inside
 * HomeWatcher's service because that is the part Fire OS keeps alive behind other apps.
 * Nothing happens until someone in the family has typed this TV's code on the Vale page.
 */
object HomeLink {
    private const val BASE = "https://wwsvjgwujfojgducuaaa.supabase.co/functions/v1/tv"

    /** Name the family gave this TV, or null while it isn't connected. */
    fun name(ctx: Context): String? = prefs(ctx).getString("link_name", null)

    /** The app Vale opened last; "" while Vale itself is in front. Set from HomeWatcher.noteLaunch / noteHearthShown. */
    @Volatile var foreground = ""

    @Volatile private var service: AccessibilityService? = null
    @Volatile private var thread: Thread? = null
    @Volatile private var conn: HttpURLConnection? = null
    private val main = Handler(Looper.getMainLooper())

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("hearth", Context.MODE_PRIVATE)

    // ---- pairing, used by the Settings page (call off the main thread) ----

    /** Ask for a fresh 6-digit code (good for 10 minutes). Null means already connected. Throws if offline. */
    fun newCode(ctx: Context): String? {
        val r = call(ctx, JSONObject().put("action", "pair").put("info", info(ctx)), 15_000)
        if (r.optBoolean("paired")) { connected(ctx, r.getString("name")); return null }
        return r.getString("code")
    }

    /** True once the code has been typed in on the Vale page. Ask every 3 seconds while the code is showing. */
    fun checkPaired(ctx: Context): Boolean {
        val r = call(ctx, JSONObject().put("action", "poll").put("quick", true).put("state", state(ctx)), 15_000)
        if (!r.optBoolean("paired")) return false
        connected(ctx, r.getString("name"))
        r.optJSONObject("command")?.let { /* dropped: too early to act */ }
        return true
    }

    private fun connected(ctx: Context, name: String) {
        prefs(ctx).edit().putString("link_name", name).apply()
        service?.let { start(it) }
    }

    // ---- pressing buttons (see TvRemote). Arrows and OK need the one-time PIN; Back and play work without it.

    private val remote = TvRemote("127.0.0.1")

    fun fullRemote(ctx: Context) = prefs(ctx).getString("remote_token", null) != null

    /** Shows the TV's PIN. Off the main thread; throws if this TV won't have us. */
    fun showPin() = remote.showPin()

    /** False when the PIN was wrong. Off the main thread. */
    fun usePin(ctx: Context, pin: String): Boolean {
        val t = remote.token(pin) ?: return false
        prefs(ctx).edit().putString("remote_token", t).remove("quick_way").apply()
        sendInfoAgain()
        return true
    }

    @Volatile private var infoAt = 0L

    /** Tell home base right away what this TV can do now, instead of within the hour. */
    private fun sendInfoAgain() {
        infoAt = 0L
        conn?.let { c -> Thread { try { c.disconnect() } catch (_: Exception) {} }.start() }
    }

    private fun press(s: AccessibilityService, key: String): String {
        if (key !in TvRemote.KEYS) throw IllegalStateException("This TV needs a newer Vale for that.")
        prefs(s).getString("remote_token", null)?.let { t ->
            try { remote.press(key, t); return "OK" } catch (e: TvRemote.Refused) {
                Diag.log(s, "remote: $key refused: ${e.message}")
                if (e.code == 401 || e.code == 403) { prefs(s).edit().remove("remote_token").apply(); infoAt = 0L }
            } catch (e: java.io.IOException) { Diag.log(s, "remote: $key failed: $e") }
        }
        val audio = s.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        fun media(code: Int) { val t = SystemClock.uptimeMillis(); for (a in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) audio.dispatchMediaKeyEvent(KeyEvent(t, t, a, code, 0)) }
        fun nudge(way: Int) = audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, way, AudioManager.FLAG_SHOW_UI)
        when (key) {
            "back" -> s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            "play" -> media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "rewind" -> media(KeyEvent.KEYCODE_MEDIA_REWIND)
            "forward" -> media(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            "volume_up" -> nudge(AudioManager.ADJUST_RAISE)
            "volume_down" -> nudge(AudioManager.ADJUST_LOWER)
            "mute" -> nudge(AudioManager.ADJUST_TOGGLE_MUTE)
            else -> throw IllegalStateException("On the TV, open Settings, Phone control, Full remote.")
        }
        return "OK"
    }

    /**
     * Opens Fire TV's own side panel (picture, sound, sleep). Amazon has no open door to it for apps, so try the
     * ways there are, harmless ones first, and remember which one worked here. The full Settings screen is the
     * fallback, because that one always opens.
     */
    private fun quickSettings(s: AccessibilityService): String {
        onMain { wake(s); "" }
        val p = prefs(s)
        val token = p.getString("remote_token", null)
        fun shown(since: Long, ms: Long): Boolean {
            val until = SystemClock.uptimeMillis() + ms
            while (SystemClock.uptimeMillis() < until) { if (HomeWatcher.quickSettingsAt >= since) return true; Thread.sleep(50) }
            return false
        }
        val known = p.getString("quick_way", null)
        for (way in listOf("panel", "screen", "hold")) {
            if (known != null && known != way) continue
            val since = System.currentTimeMillis()
            val ok = try {
                when (way) {
                    "panel" -> { s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS); shown(since, 800) }
                    "screen" -> {
                        s.startActivity(Intent().setClassName("com.amazon.tv.quicksettings.ui", "com.amazon.tv.quicksettings.ui.StartQSUIActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        shown(since, 1200)
                    }
                    else -> if (token == null) false else {
                        remote.holdHome(token)
                        // If the TV took it as a plain Home press, Amazon's home shows up instead.
                        shown(since, 1500) || HomeWatcher.amazonHomeAt < since
                    }
                }
            } catch (e: Exception) { Diag.log(s, "quick settings: $way: $e"); false }
            Diag.log(s, "quick settings: $way ${if (ok) "worked" else "didn't"}")
            if (ok) { p.edit().putString("quick_way", way).apply(); return "Quick settings are open" }
        }
        // What worked before may have been a bad moment: look again next time.
        if (known == null) p.edit().putString("quick_way", "settings").apply() else if (known != "settings") p.edit().remove("quick_way").apply()
        return onMain {
            HomeWatcher.noteLaunch(s, "com.amazon.tv.settings.v2", true)
            s.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "Opened the TV's Settings"
        }
    }

    /** Level 0 to 100, or a step. Stays that way for the mode (light or dark) Vale is in. */
    private fun brightness(s: AccessibilityService, c: JSONObject): String {
        val now = Display.brightness(s) ?: throw IllegalStateException("This TV doesn't let apps change the brightness.")
        val to = if (c.has("by")) now + c.getInt("by") else c.getInt("level")
        val after = Display.setBrightness(s, Display.isDark(Prefs(s), null), to.coerceIn(0, 100))
        Diag.log(s, "link: brightness $now -> $to, now $after")
        return "Brightness $after"
    }

    private val WITHOUT_PIN = listOf("back", "play", "rewind", "forward", "volume_up", "volume_down", "mute")

    // ---- talking: the phone is the microphone

    /** Shows what the phone hears or Vale says: state, text, loudness. Main thread. False if Vale isn't on screen. */
    @Volatile var onTalk: ((String, String, List<Int>) -> Boolean)? = null
    /** Answers from what this TV knows (guide, apps, games), or null. Off the main thread. */
    @Volatile var onAsk: ((String) -> String?)? = null

    /** Ask Vale is open (or closed) here. Returns how many phones have Vale open. Off the main thread. */
    fun listen(ctx: Context, on: Boolean): Int = call(ctx, JSONObject().put("action", "listen").put("on", on), 10_000).optInt("phones")

    private fun talk(c: JSONObject): String {
        val l = c.optJSONArray("levels")
        val levels = if (l == null) emptyList() else List(l.length()) { l.optInt(it) }
        if (onTalk?.invoke(c.optString("state"), c.optString("text"), levels) != true) throw IllegalStateException("Vale isn't on the screen.")
        return "OK"
    }

    // ---- the open line ----

    @Synchronized fun start(s: AccessibilityService) {
        service = s
        if (name(s) == null || thread?.isAlive == true) return
        thread = Thread({ loop(s) }, "vale-link").apply { isDaemon = true; start() }
    }

    @Synchronized fun stop() {
        service = null
        thread?.interrupt(); thread = null
        conn?.let { c -> Thread { try { c.disconnect() } catch (_: Exception) {} }.start() }
    }

    private fun loop(s: AccessibilityService) {
        var done: JSONObject? = null
        var pause = 2_000L
        while (service === s && !Thread.currentThread().isInterrupted) {
            try {
                val body = JSONObject().put("action", "poll").put("state", state(s))
                done?.let { body.put("done", it) }
                val sendInfo = System.currentTimeMillis() - infoAt > 3_600_000L
                if (sendInfo) body.put("info", info(s))
                val r = call(s, body, 75_000)
                done = null; pause = 2_000L
                if (sendInfo) infoAt = System.currentTimeMillis()
                if (!r.optBoolean("paired")) {                 // removed on the Vale page
                    prefs(s).edit().remove("link_name").apply()
                    Diag.log(s, "link: no longer connected"); return
                }
                r.optString("name").takeIf { it.isNotEmpty() && it != name(s) }?.let { prefs(s).edit().putString("link_name", it).apply() }
                val c = r.optJSONObject("command") ?: continue
                val id = c.getLong("id")
                if (c.optString("do") != "talk") Diag.log(s, "link: ${c.optString("do")} ${c.optString("app")}")
                if (c.optString("do") == "off") {
                    // Answer first: the network can drop the moment the screen goes off.
                    val ok = Build.VERSION.SDK_INT >= 28
                    val note = if (ok) "Turning off" else "This TV is too old to be turned off by an app."
                    call(s, JSONObject().put("action", "poll").put("quick", true).put("state", state(s).put("screen", !ok)).put("done", answer(id, ok, note)), 15_000)
                    if (ok) onMain { s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN); "" }
                    Thread.sleep(1500)
                    continue
                }
                done = try { answer(id, true, when (c.optString("do")) {
                    "volume", "volume_step" -> volume(s, c)
                    "key" -> when (val k = c.getString("key")) {
                        "home" -> onMain { act(s, JSONObject().put("do", "home")) }
                        "quick_settings" -> quickSettings(s)
                        else -> press(s, k)
                    }
                    "brightness", "brightness_step" -> brightness(s, c)
                    "talk" -> onMain { talk(c) }
                    "ask" -> onAsk?.invoke(c.getString("text")) ?: throw IllegalStateException("This TV doesn't know that one.")
                    "on" -> { remote.wake(); onMain { act(s, c) } }
                    else -> onMain { act(s, c) }
                }) } catch (e: Exception) { answer(id, false, e.message ?: "The TV couldn't do that.") }
            } catch (_: InterruptedException) { return
            } catch (e: Exception) {
                try { Thread.sleep(pause) } catch (_: InterruptedException) { return }
                pause = (pause * 2).coerceAtMost(60_000L)
            }
        }
    }

    private fun answer(id: Long, ok: Boolean, message: String) = JSONObject().put("id", id).put("ok", ok).put("message", message)

    /**
     * Runs on the link's own thread. The bedroom Toshiba ignores setStreamVolume without saying so, but follows
     * adjustStreamVolume (that is how Mute works there), so move one notch at a time, like the remote does.
     */
    private fun volume(s: AccessibilityService, c: JSONObject): String {
        val audio = s.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (audio.isVolumeFixed) throw IllegalStateException("This TV doesn't let apps change the volume.")
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        fun now() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val before = now()
        var to = if (c.getString("do") == "volume") Math.round(c.getInt("level").coerceIn(0, 100) * max / 100f)
            else before + Math.round(c.getInt("by") * max / 100f)
        if (c.has("by") && to == before) to += Integer.signum(c.getInt("by"))       // small steps always move it
        to = to.coerceIn(0, max)
        val way = if (to > before) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        repeat(Math.abs(to - before)) {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, way, AudioManager.FLAG_SHOW_UI)
            Thread.sleep(25)
        }
        if (to != before) Thread.sleep(300)
        if (to != before && now() == before && fullRemote(s)) {      // the TV's own remote service moves the volume too
            repeat(Math.abs(to - before).coerceAtMost(10)) { press(s, if (to > before) "volume_up" else "volume_down") }
            return if (to > before) "Louder" else "Quieter"
        }
        val after = now()
        Diag.log(s, "link: volume $before -> $to of $max, now $after")
        if (to != before && after == before) throw IllegalStateException("The TV didn't change its volume.")
        return "Volume ${Math.round(after * 100f / max)}"
    }

    /** Runs on the main thread. Returns what happened, or throws with a sentence for the family. */
    private fun act(s: AccessibilityService, c: JSONObject): String {
        val audio = s.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return when (c.getString("do")) {
            "open" -> {
                val pkg = c.getString("app")
                val pm = s.packageManager
                val i = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
                    ?: throw IllegalStateException("That app isn't on this TV.")
                wake(s)
                HomeWatcher.noteLaunch(s, pkg, false)
                s.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "Opened"
            }
            "home" -> {
                wake(s)
                s.startActivity(Intent(s, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    .putExtra(MainActivity.EXTRA_OPEN, "home"))
                "Vale is open"
            }
            "on" -> { wake(s); "On" }
            "mute" -> {
                if (audio.isVolumeFixed) throw IllegalStateException("This TV doesn't let apps change the volume.")
                val on = c.optBoolean("on")
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (on) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                if (on) "Muted" else "Sound on"
            }
            else -> throw IllegalStateException("This TV needs a newer Vale for that.")
        }
    }

    @Suppress("DEPRECATION")
    private fun wake(ctx: Context) {
        val power = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (power.isInteractive) return
        power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "vale:wake").acquire(3_000L)
    }

    private fun onMain(work: () -> String): String {
        val out = AtomicReference<Result<String>>()
        val latch = CountDownLatch(1)
        main.post { out.set(runCatching(work)); latch.countDown() }
        if (!latch.await(5, TimeUnit.SECONDS)) throw IllegalStateException("The TV was too busy.")
        return out.get().getOrThrow()
    }

    private fun state(ctx: Context): JSONObject {
        val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return JSONObject()
            .put("screen", (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive)
            .put("app", foreground)
            .put("muted", audio.isStreamMute(AudioManager.STREAM_MUSIC))
            .apply { Display.brightness(ctx)?.let { put("brightness", it) } }
            .apply { if (!audio.isVolumeFixed) put("volume", Math.round(audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max)) }
    }

    /** The TV's model and its apps, the family's favorites first, without the ones they hid. */
    private fun info(ctx: Context): JSONObject {
        val p = Prefs(ctx)
        val favorites = p.favorites; val hidden = p.hidden
        val apps = AppRepository(ctx).load().filter { it.isTvApp && !it.isSpecial && it.pkg !in hidden }
            .sortedBy { a -> favorites.indexOf(a.pkg).let { if (it < 0) Int.MAX_VALUE else it } }.take(40)
        val list = JSONArray()
        for (a in apps) list.put(JSONObject().put("id", a.pkg).put("name", a.label))
        return JSONObject().put("model", Build.MODEL).put("sdk", Build.VERSION.SDK_INT).put("apps", list)
            .put("keys", JSONArray((if (fullRemote(ctx)) TvRemote.KEYS else WITHOUT_PIN) + listOf("home", "quick_settings")))
            .put("can", JSONArray(listOfNotNull("ask", "talk", "brightness".takeIf { Display.brightness(ctx) != null })))
    }

    private fun token(ctx: Context): String = synchronized(this) {
        prefs(ctx).getString("link_token", null) ?: ByteArray(32).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }.also { prefs(ctx).edit().putString("link_token", it).commit() }
    }

    private fun call(ctx: Context, body: JSONObject, readMs: Int): JSONObject {
        val c = URL(BASE).openConnection() as HttpURLConnection
        val line = Thread.currentThread() === thread
        if (line) conn = c
        try {
            c.requestMethod = "POST"; c.connectTimeout = 10_000; c.readTimeout = readMs; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("x-vale-tv", token(ctx))
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            if (c.responseCode != 200) throw java.io.IOException("home base answered ${c.responseCode}")
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally { c.disconnect(); if (line) conn = null }
    }
}
