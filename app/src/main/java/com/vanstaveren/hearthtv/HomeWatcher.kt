package com.vanstaveren.hearthtv

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Makes Hearth the real home screen. Fire TVs won't let you change the default
 * launcher, so this watches for Amazon's home screen opening (after the Home button
 * or power-on) and immediately brings Hearth to the front instead.
 */
class HomeWatcher : AccessibilityService() {

    private var lastLaunch = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val seen = ++windowsSeen
        if (QUICK_SETTINGS.containsMatchIn("$pkg/${event.className}")) quickSettingsAt = System.currentTimeMillis()
        if (pkg in AMAZON_HOMES) amazonHomeAt = System.currentTimeMillis()
        if (pkg == HomeLink.foreground) launchedAppSeen = true
        if (pkg !in AMAZON_HOMES) return
        val cls = event.className?.toString().orEmpty()
        val now = System.currentTimeMillis()
        val decision = decide(cls, now)
        Diag.log(this, "window $pkg/$cls → $decision")
        if (decision.startsWith("wait")) {
            // Amazon's home also flashes by while an app or Settings opens. If nothing follows it, it really is home.
            val launch = launchedAt
            handler.postDelayed({
                if (seen == windowsSeen && launch == launchedAt && !hearthInFront) { Diag.log(this, "Amazon home stayed, taking over"); takeOver() }
            }, if (amazonUiOpen) 1500L else 3000L)
            return
        }
        if (decision == "take") takeOver()
    }

    private var windowsSeen = 0

    private fun takeOver() {
        val now = System.currentTimeMillis()
        if (now - lastLaunch < 800) return
        lastLaunch = now
        amazonUiOpen = false
        bringHome()
        // Amazon's home can draw a second time and land on top of ours. Check that we really ended up in front.
        for (wait in longArrayOf(700, 1600, 3000)) handler.postDelayed({
            if (!hearthInFront && launchedAt < now && System.currentTimeMillis() >= pausedUntil(this)) {
                Diag.log(this, "still not in front after $wait ms, trying again"); bringHome()
            }
        }, wait)
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun bringHome() = startActivity(
        Intent(this, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        ).putExtra(MainActivity.EXTRA_OPEN, "home")
    )

    /**
     * Amazon's launcher package also hosts its own screens (Settings pages, the Appstore, app start-up
     * transitions, TV inputs). Only take over when it's really the Amazon home screen:
     * right after the Home button, or a launcher window that isn't one of those other screens.
     */
    private fun decide(cls: String, now: Long): String {
        if (now - homePressedAt < 4000) return "take"                     // Home button: always ours
        if (now < pausedUntil(this)) return "skip:paused"
        // Fire OS never tells us about the Home button itself (TV report, 2027-01-01), so go by Amazon's home appearing.
        if (AMAZON_HOME_SCREEN.containsMatchIn(cls)) return when {
            amazonUiOpen -> "wait:amazon-ui-open"
            now - launchedAt < 20_000 && !launchedAppSeen -> "wait:app-starting"
            else -> "take"
        }
        if (amazonUiOpen && now - launchedAt < 15 * 60_000L) return "skip:amazon-ui-open"
        if (now - launchedAt < 20_000) return "skip:app-starting"          // Fire OS shows launcher frames while an app loads
        if (NOT_HOME.containsMatchIn(cls)) return "skip:not-home"
        return "take"
    }

    /**
     * The remote's Live / Guide button opens Hearth's guide from anywhere (even inside Hulu).
     * Unrecognised special buttons are remembered so the setup menu can show their code.
     */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) okInHulu(this)
            else if (code == KeyEvent.KEYCODE_BACK) dropChannel()
        }
        if (code == KeyEvent.KEYCODE_HOME && event.action == KeyEvent.ACTION_DOWN) {
            homePressedAt = System.currentTimeMillis()
            amazonUiOpen = false
            Diag.log(this, "key HOME")
            return false
        }
        if (code in GUIDE_KEYS) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                Diag.log(this, "key guide $code → Hearth guide")
                startActivity(
                    Intent(this, MainActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    ).putExtra(MainActivity.EXTRA_OPEN, "guide")
                )
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && code !in COMMON_KEYS) {
            getSharedPreferences("hearth", Context.MODE_PRIVATE).edit()
                .putString("last_key", "${KeyEvent.keyCodeToString(code)} ($code)").apply()
        }
        return false
    }

    override fun onInterrupt() {}

    /** The phone's line to this TV lives here: Fire OS keeps this service running behind other apps. */
    override fun onServiceConnected() { super.onServiceConnected(); running = this; HomeLink.start(this); Dimmer.show(this) }
    override fun onDestroy() { running = null; Dimmer.gone(this); HomeLink.stop(); super.onDestroy() }

    companion object {
        val AMAZON_HOMES = setOf("com.amazon.tv.launcher", "com.amazon.firebat")

        /** Amazon screens that live inside the launcher package but are not the home screen. */
        private val NOT_HOME = Regex(
            "(?i)setting|store|venezia|search|profile|notification|input|hdmi|tuner|livetv|player|playback|" +
                "detail|dialog|alexa|voice|account|parental|update|ota|keyboard|ime|purchase|login|signin|" +
                "screensaver|ambient|photo|apps|library|manage|error|toast|popup|overlay|transition|splash|loading"
        )

        /** Fire TV's side panel: its own app, or on older versions a screen of the Settings app. */
        private val QUICK_SETTINGS = Regex("(?i)quicksettings|settings.*hud")
        /** The service itself, while Fire OS keeps it running. */
        @Volatile var running: HomeWatcher? = null
            private set

        @Volatile var quickSettingsAt = 0L
            private set
        @Volatile var amazonHomeAt = 0L
            private set

        /** True while our own screen is the one showing. */
        @Volatile var hearthInFront = false
        @Volatile private var homePressedAt = 0L
        @Volatile private var launchedAt = 0L
        @Volatile private var amazonUiOpen = false
        /** The app we opened last has shown its window, so Amazon's home after that means someone pressed Home. */
        @Volatile private var launchedAppSeen = false
        private val AMAZON_HOME_SCREEN = Regex("\\.HomeActivity")

        /** Hearth just opened something: don't fight the launcher frames Fire OS shows while it starts. */
        fun noteLaunch(ctx: Context, pkg: String, amazonUi: Boolean) {
            launchedAt = System.currentTimeMillis()
            amazonUiOpen = amazonUi
            launchedAppSeen = false
            dropChannel()
            if (pkg != HULU) huluReadyAt = 0L          // other apps push Hulu out of this TV's small memory
            HomeLink.foreground = pkg
            Diag.log(ctx, "launch $pkg${if (amazonUi) " (Amazon screen)" else ""}")
        }

        // ---- Channels in Hulu. A channel link only works once Hulu is open and a profile is picked; sent to a
        // closed Hulu it ends on "We're having trouble loading this" (seen on the TV). So a closed Hulu is opened
        // normally first, and the channel follows a few seconds after the profile is picked.

        const val HULU = "com.hulu.plus"
        private const val READY_FOR = 60 * 60_000L      // after this long in the background, don't count on Hulu still being open
        private const val STARTING = 5_000L             // OK presses this soon are before "Who's watching?" shows
        private const val AFTER_PROFILE = 8_000L
        private const val NO_PROFILE_ASKED = 30_000L    // Hulu was still open after all, or didn't ask

        private val later = android.os.Handler(android.os.Looper.getMainLooper())
        private var huluReadyAt = 0L
        private var sendChannel: Runnable? = null

        fun huluReady() = huluReadyAt > 0 && System.currentTimeMillis() - huluReadyAt < READY_FOR

        /** Call after opening Hulu normally. */
        fun channelWhenReady(ctx: Context, link: Intent) {
            val app = ctx.applicationContext
            dropChannel()
            sendChannel = Runnable {
                sendChannel = null
                huluReadyAt = System.currentTimeMillis()
                Diag.log(app, "hulu ready, sending channel ${link.data}")
                try { app.startActivity(link.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { Diag.log(app, "channel failed: $e") }
            }.also { later.postDelayed(it, NO_PROFILE_ASKED) }
        }

        private fun okInHulu(ctx: Context) {
            if (HomeLink.foreground != HULU || hearthInFront) return
            val now = System.currentTimeMillis()
            if (now - launchedAt < STARTING) return
            huluReadyAt = now
            sendChannel?.let { Diag.log(ctx, "profile picked"); later.removeCallbacks(it); later.postDelayed(it, AFTER_PROFILE) }
        }

        private fun dropChannel() { sendChannel?.let { later.removeCallbacks(it) }; sendChannel = null }

        /** Hearth is in front again. */
        fun noteHearthShown() { dropChannel(); hearthInFront = true; HomeLink.foreground = ""; amazonUiOpen = false; launchedAt = 0L }

        /** Live / Guide / TV buttons found on Fire TV and smart-TV remotes. */
        val GUIDE_KEYS = setOf(KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_TV, KeyEvent.KEYCODE_DVR, KeyEvent.KEYCODE_LAST_CHANNEL)

        private val COMMON_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_SEARCH,
        )

        /** Let the family reach Amazon's home (TV inputs, antenna) for a couple of minutes. */
        fun pause(ctx: Context, ms: Long) {
            ctx.getSharedPreferences("hearth", Context.MODE_PRIVATE).edit()
                .putLong("home_paused_until", System.currentTimeMillis() + ms).apply()
        }

        fun pausedUntil(ctx: Context): Long =
            ctx.getSharedPreferences("hearth", Context.MODE_PRIVATE).getLong("home_paused_until", 0L)
    }
}

/** Small on-TV diagnostics log (Android/data/<app>/files/hearth-log.txt), read by the PC's log script. */
object Diag {
    private val fmt = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US)
    @Synchronized fun log(ctx: Context, msg: String) {
        Log.i("HearthHome", msg)
        try {
            val f = java.io.File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "hearth-log.txt")
            if (f.length() > 256 * 1024) f.writeText(f.readLines().takeLast(800).joinToString("\n", postfix = "\n"))
            f.appendText("${fmt.format(java.util.Date())}  $msg\n")
        } catch (_: Exception) {}
    }
}
