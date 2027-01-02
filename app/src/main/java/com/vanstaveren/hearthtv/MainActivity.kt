package com.vanstaveren.hearthtv

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Vale, the home screen. Left: a menu and one page at a time (Home, Live TV, All apps, Settings, Vale),
 * in flat color. Right: a landscape with the clock. Landing on an app recolors the whole screen to match it.
 */
class MainActivity : Activity() {

    private enum class Page { HOME, GUIDE, APPS, SETTINGS, VALE, LIST }

    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val guideWorker = Executors.newSingleThreadExecutor()
    private val sceneWorker = Executors.newSingleThreadExecutor()
    private val artWorker = Executors.newSingleThreadExecutor()
    private val linkWorker = Executors.newSingleThreadExecutor()

    private lateinit var repo: AppRepository
    private lateinit var prefs: Prefs
    private val brain = Brain()

    private var dark = true
    private var shotDark: Boolean? = null
    private var weather: WeatherNow? = null
    private var lastWeatherAt = 0L
    private var allApps: List<AppEntry> = emptyList()
    private var demo = false         // the emulator has none of the family's apps, so its screenshots use stand-ins
    private var page = Page.HOME
    private var landed: AppEntry? = null
    private var resumed = false
    private var started = false

    private lateinit var root: FrameLayout
    private lateinit var left: FrameLayout
    private lateinit var panel: ScenePanel

    private lateinit var navVale: NavItem
    private val nav = LinkedHashMap<Page, NavItem>()

    private lateinit var home: HomeList
    private lateinit var guidePage: FrameLayout
    private lateinit var guideTabs: Tabs
    private lateinit var grid: TimeGrid
    private lateinit var guideNote: TextView
    private lateinit var appsPage: FrameLayout
    private lateinit var appTabs: Tabs
    private lateinit var names: AppNames
    private lateinit var appsHint: TextView
    private lateinit var settingsRows: Rows
    private lateinit var listPage: LinearLayout
    private lateinit var listTitle: TextView
    private lateinit var listRows: Rows
    private lateinit var valePage: FrameLayout
    private lateinit var saidText: TextView
    private lateinit var replyMark: SquiggleView
    private lateinit var replyText: TextView
    private lateinit var valeRows: Rows
    private lateinit var wave: VoiceWave
    private lateinit var voiceNote: TextView
    private val pages = HashMap<Page, View>()

    private var skin = Skins.house(true)
    private var skinAnim: ValueAnimator? = null
    private val behind = ColorDrawable(Color.BLACK)      // shows around the keyboard

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = AppRepository(this)
        prefs = Prefs(this)
        dark = Display.isDark(prefs, null)
        skin = Skins.house(dark)
        build()
        window.setBackgroundDrawable(behind)
        setContentView(root)
        paint(skin)
        setNav(Page.HOME)
        refreshScene()
        HomeLink.onTalk = { state, text, levels -> heard(state, text, levels) }
        HomeLink.onAsk = { answerFor(it) }
        intent?.let { i -> root.post { handle(i, first = true) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent, first = false)
    }

    /** Home button → the home screen, always. Live/Guide button → our guide. Also the screenshot helper. */
    private fun handle(i: Intent, first: Boolean) {
        when (i.getStringExtra(EXTRA_SHOT)) {
            null -> if (shotDark != null) { shotDark = null; applyMode(true) }
            "light" -> { shotDark = false; applyMode(true) }
            "dark" -> { shotDark = true; applyMode(true) }
            else -> { shotDark = null; applyMode(true) }
        }
        if (i.getBooleanExtra("hearth_demo", false) != demo) { demo = !demo; reloadApps() }
        if (i.hasExtra("vale_dim")) HomeWatcher.running?.let { Dimmer.set(it, i.getIntExtra("vale_dim", 100)) }
        when (i.getStringExtra(EXTRA_OPEN)) {
            "guide" -> openGuide()
            "apps" -> openApps()
            "settings" -> openSettings()
            "vale" -> {
                openVale()
                i.getStringExtra("vale_say")?.let { ask(it) }
                i.getStringExtra("vale_talk")?.let { st -> root.postDelayed({ heard(st, i.getStringExtra("vale_text").orEmpty(), List(20) { n -> 35 + (n * 37) % 60 }) }, 900) }
            }
            else -> if (!first) goHome()
        }
    }

    override fun onResume() {
        super.onResume()
        HomeWatcher.noteHearthShown()
        resumed = true
        tick()
        reloadApps()
        if (System.currentTimeMillis() - lastWeatherAt > 20 * 60_000L) refreshWeather()
        applyMode(true)
        panel.start()
        if (page == Page.LIST && listTitle.tag == LINK) phoneControl()      // the code page stops checking while away
        fetchScenes()
        if (page == Page.VALE) startListening()
        // Have the listings ready before anyone asks.
        ui.postDelayed({ if (stale()) loadGuide() }, 2500L)
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        HomeWatcher.hearthInFront = false
        if (page == Page.VALE) stopListening()
        ui.removeCallbacksAndMessages(null)
        panel.stop()         // never hold the video decoder while another app is on screen
        setThinking(false)
    }

    // ------------------------------------------------------------------ layout

    private fun build() {
        root = FrameLayout(this).apply { clipChildren = false }
        panel = ScenePanel(this)
        // A fixed height, so the picture stays put when the keyboard opens.
        root.addView(panel, FrameLayout.LayoutParams(ui(460f), resources.displayMetrics.heightPixels, Gravity.END or Gravity.TOP))
        left = FrameLayout(this).apply { clipChildren = false }
        root.addView(left, FrameLayout.LayoutParams(ui(820f), -1, Gravity.START))

        // ---- Menu. Each item carries 14 units of padding for its focus pill, so text lines up at 72.
        val bar = FrameLayout(this).apply { clipChildren = false }
        navVale = NavItem(this, "Ask Vale", 24f, 700, withMark = true)
        bar.addView(navVale, FrameLayout.LayoutParams(-2, -2, Gravity.START))
        bar.addView(navVale.mark, FrameLayout.LayoutParams(ui(52f), ui(26f)).apply { leftMargin = ui(14f); topMargin = ui(9f) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
        for ((p, label) in listOf(Page.HOME to "Home", Page.GUIDE to "Live TV", Page.APPS to "All apps", Page.SETTINGS to "Settings")) {
            val n = NavItem(this, label, 18f, 500)
            nav[p] = n
            row.addView(n, LinearLayout.LayoutParams(-2, -2).apply { if (p != Page.HOME) leftMargin = ui(4f) })
        }
        bar.addView(row, FrameLayout.LayoutParams(-2, -2, Gravity.END))
        left.addView(bar, FrameLayout.LayoutParams(ui(744f), ui(44f)).apply { leftMargin = ui(58f); topMargin = ui(44f) })
        navVale.setOnClickListener { if (page == Page.VALE) focusPage() else openVale() }
        nav[Page.HOME]!!.setOnClickListener { if (page == Page.HOME) home.requestFocus() else goHome(focusMenu = false) }
        nav[Page.GUIDE]!!.setOnClickListener { openGuide() }
        nav[Page.APPS]!!.setOnClickListener { openApps() }
        nav[Page.SETTINGS]!!.setOnClickListener { openSettings() }
        val order = listOf(navVale) + nav.values
        for ((i, n) in order.withIndex()) n.setOnKeyListener { _, code, e ->
            if (e.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { order.getOrNull(i - 1)?.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { order.getOrNull(i + 1)?.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { focusPage(); true }
                KeyEvent.KEYCODE_DPAD_UP -> true
                else -> false
            }
        }

        fun area(top: Float, bottom: Float) = FrameLayout.LayoutParams(ui(716f), -1).apply { leftMargin = ui(72f); topMargin = ui(top); bottomMargin = ui(bottom) }

        // ---- Home
        home = HomeList(this).apply {
            onUp = { focusMenu() }
            onLand = { land(it) }
            onOpen = { open(it) }
            onMenu = { appOptions(it, Page.HOME) }
        }
        left.addView(home, area(100f, 52f)); pages[Page.HOME] = home

        // ---- Live TV
        guidePage = FrameLayout(this).apply { clipChildren = false }
        guideTabs = Tabs(this).apply {
            onUp = { focusMenu() }; onDown = { grid.requestFocus() }
            onSelect = { i -> guideCats.getOrNull(i)?.let { guideCat = it.id; grid.setCategory(it.id) } }
        }
        guidePage.addView(guideTabs, FrameLayout.LayoutParams(-1, ui(40f)))
        grid = TimeGrid(this).apply {
            onUp = { guideTabs.requestFocus() }
            onLand = { c, p -> showProgram(c, p) }
            onWatch = { watch(it) }
            onMenu = { channelOptions(it) }
        }
        guidePage.addView(grid, FrameLayout.LayoutParams(-1, -1).apply { topMargin = ui(56f) })
        guideNote = TextView(this).apply { look(22f, 500); gravity = Gravity.CENTER; text = "Loading listings\u2026" }
        guidePage.addView(guideNote, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        left.addView(guidePage, area(108f, 44f)); pages[Page.GUIDE] = guidePage

        // ---- All apps
        appsPage = FrameLayout(this).apply { clipChildren = false }
        appTabs = Tabs(this).apply {
            onUp = { focusMenu() }; onDown = { names.requestFocus() }
            onSelect = { renderApps() }
        }
        appsPage.addView(appTabs, FrameLayout.LayoutParams(-1, ui(40f)))
        names = AppNames(this).apply {
            onUp = { appTabs.requestFocus() }
            onLand = { land(it) }
            onOpen = { open(it) }
            onMenu = { appOptions(it, Page.APPS) }
        }
        appsPage.addView(names, FrameLayout.LayoutParams(-1, -1).apply { topMargin = ui(64f); bottomMargin = ui(20f) })
        appsHint = TextView(this).apply { look(16f, 500); text = "Hold OK on an app to add, move or hide it" }
        appsPage.addView(appsHint, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM))
        left.addView(appsPage, area(108f, 36f)); pages[Page.APPS] = appsPage

        // ---- Settings, and the plain lists that open from it
        settingsRows = Rows(this).apply { tall = 73f; onUp = { focusMenu() } }
        left.addView(settingsRows, area(124f, 44f)); pages[Page.SETTINGS] = settingsRows
        listPage = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listTitle = TextView(this).apply { look(44f, 600, -0.035f); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        listRows = Rows(this).apply { onUp = { focusMenu() } }
        listPage.addView(listTitle, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui(22f) })
        listPage.addView(listRows, LinearLayout.LayoutParams(-1, 0, 1f))
        left.addView(listPage, area(120f, 44f)); pages[Page.LIST] = listPage

        // ---- Vale
        valePage = FrameLayout(this).apply { clipChildren = false }
        val talk = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        saidText = TextView(this).apply {
            look(22f, 500); setPadding(ui(22f), ui(13f), ui(22f), ui(13f)); maxWidth = ui(520f); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        }
        talk.addView(saidText, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END; bottomMargin = ui(24f) })
        val reply = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
        replyMark = SquiggleView(this, 4.6f)
        reply.addView(replyMark, LinearLayout.LayoutParams(ui(60f), ui(34f)).apply { marginEnd = ui(20f); topMargin = ui(4f) })
        replyText = TextView(this).apply { look(36f, 600, -0.035f); setLineSpacing(0f, 1.08f); maxLines = 3; ellipsize = TextUtils.TruncateAt.END }
        reply.addView(replyText, LinearLayout.LayoutParams(0, -2, 1f))
        talk.addView(reply, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui(24f) })
        valeRows = Rows(this).apply {
            onUp = { focusMenu() }
            tall = 73f
        }
        talk.addView(valeRows, LinearLayout.LayoutParams(-1, 0, 1f))
        valePage.addView(talk, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = ui(112f) })
        voiceNote = TextView(this).apply { look(20f, 500); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        valePage.addView(voiceNote, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = ui(74f) })
        left.addView(valePage, area(124f, 48f)); pages[Page.VALE] = valePage
        wave = VoiceWave(this).apply { visibility = View.INVISIBLE }
        root.addView(wave, FrameLayout.LayoutParams(-1, -1))

        for ((p, v) in pages) if (p != Page.HOME) { v.visibility = View.INVISIBLE; v.alpha = 0f }

    }


    // ------------------------------------------------------------------ colors

    private fun paint(s: Skin) {
        skin = s
        left.setBackgroundColor(s.bg); behind.color = s.bg
        navVale.skin = s; navVale.tint = if (page == Page.VALE) s.accent else s.ink
        for (n in nav.values) n.skin = s
        home.skin = s; guideTabs.skin = s; grid.skin = s; appTabs.skin = s; names.skin = s
        settingsRows.skin = s; listRows.skin = s; valeRows.skin = s
        guideNote.setTextColor(s.soft); appsHint.setTextColor(s.soft); listTitle.setTextColor(s.ink)
        replyText.setTextColor(s.ink); replyMark.color = s.accent
        saidText.setTextColor(s.ink)
        saidText.background = GradientDrawable().apply {
            setColor(s.bubble); val r = u(24f); val t = u(6f); cornerRadii = floatArrayOf(r, r, r, r, t, t, r, r)
        }
        voiceNote.setTextColor(s.soft); wave.color = s.accent
    }

    /** The colors and landscape that belong to where you are right now. */
    private fun wanted(): Pair<Skin, String> {
        val app = landed
        if ((page == Page.HOME || page == Page.APPS) && app != null && !app.isSpecial)
            Skins.app(app.pkg, repo.hue(app.pkg), dark)?.let { return it }
        return Skins.house(dark) to if (page == Page.VALE) Scenes.vale(dark) else Scenes.homeScene(this, dark)
    }

    private fun recolor(animate: Boolean = true) {
        val (to, scene) = wanted()
        panel.setScene(scene)
        skinAnim?.cancel()
        if (!animate) { paint(to); return }
        if (to == skin) return
        val from = skin
        skinAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420; interpolator = Ease.out
            addUpdateListener { paint(from.mix(to, it.animatedValue as Float)) }
            start()
        }
    }

    private fun refreshScene() { recolor(animate = false); panelContent() }

    private fun applyMode(force: Boolean) {
        val want = shotDark ?: Display.isDark(prefs, weather)
        if (!force && want == dark) return
        val changed = want != dark
        dark = want
        grid.light = !dark
        recolor(animate = changed && resumed)
        panelContent()
        if (shotDark == null) worker.execute { android.util.Log.i("HearthDisplay", Display.applyBacklight(this, want)) }
    }

    /** What sits on the landscape: our mark, an app's logo, or the show under the cursor. */
    private fun panelContent() {
        if (page == Page.GUIDE) { grid.channel()?.let { showProgram(it, grid.program()) } ?: panel.showMark(null); return }
        val app = landed
        if ((page == Page.HOME || page == Page.APPS) && app != null && !app.isSpecial) {
            val have = CleanLogo.cached(app.pkg)
            panel.showLogo(have)
            if (have == null) artWorker.execute {
                val b: Bitmap? = CleanLogo.get(this, app)
                if (b != null) ui.post { if (landed == app && (page == Page.HOME || page == Page.APPS)) panel.showLogo(b) }
            }
            return
        }
        panel.showMark(if (page == Page.VALE) Scenes.placeOf(this, Scenes.vale(dark)) else Scenes.placeOf(this, Scenes.homeScene(this, dark)))
    }

    private fun land(app: AppEntry?) {
        if (app == landed) return
        landed = app
        recolor(); panelContent()
    }

    // ------------------------------------------------------------------ pages

    private fun setNav(p: Page) {
        for ((k, n) in nav) n.current = k == p
        navVale.current = p == Page.VALE
        navVale.tint = if (p == Page.VALE) skin.accent else skin.ink
        val m = if (p == Page.VALE) SquiggleView.Motion.OPEN else SquiggleView.Motion.STILL
        navVale.mark?.motion = m; replyMark.motion = m; panel.motion = m
    }

    private fun show(p: Page) {
        if (p == page) return
        val from = pages[page]!!; val to = pages[p]!!
        page = p
        landed = null
        from.animate().cancel()
        from.animate().alpha(0f).setDuration(130).setInterpolator(Ease.inOut).withEndAction { if (pages[page] !== from) from.visibility = View.INVISIBLE }.start()
        to.animate().cancel()
        to.visibility = View.VISIBLE; to.alpha = 0f; to.translationY = u(14f)
        to.animate().alpha(1f).translationY(0f).setDuration(300).setStartDelay(60).setInterpolator(Ease.out).withEndAction { to.animate().startDelay = 0 }.start()
        setNav(if (p == Page.LIST) listFrom else p)
        if (p != Page.VALE) stopListening()
        recolor(); panelContent()
    }

    private fun focusPage() {
        when (page) {
            Page.HOME -> home.requestFocus()
            Page.GUIDE -> if (lineup != null) grid.requestFocus() else guideTabs.requestFocus()
            Page.APPS -> names.requestFocus()
            Page.SETTINGS -> settingsRows.focusRow(0)
            Page.LIST -> listRows.focusRow(0)
            Page.VALE -> if (valeRows.count > 0) valeRows.focusRow(0) else navVale.requestFocus()
        }
    }

    private fun focusMenu() {
        if (page == Page.VALE) navVale.requestFocus() else nav[if (page == Page.LIST) listFrom else page]?.requestFocus()
    }

    /** The plain home screen, resting on Live TV in the menu (one press from the guide). */
    private fun goHome(focusMenu: Boolean = true) {
        show(Page.HOME)
        home.aim(0)
        if (focusMenu) nav[Page.GUIDE]!!.requestFocus() else home.requestFocus()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (page) {
            Page.HOME -> nav[Page.GUIDE]!!.requestFocus()
            Page.LIST -> listBack()
            else -> goHome()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode in HomeWatcher.GUIDE_KEYS) { openGuide(); return true }
        return super.onKeyDown(keyCode, event)
    }

    // ------------------------------------------------------------------ clock & weather

    private fun tick() {
        val now = Date()
        panel.setClock(SimpleDateFormat("h:mm", Locale.US).format(now), SimpleDateFormat("EEEE, MMMM d", Locale.US).format(now))
        home.greeting = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) { in 5..11 -> "Good morning"; in 12..16 -> "Good afternoon"; in 17..21 -> "Good evening"; else -> "Good night" }
        applyMode(false)
        if (page == Page.GUIDE) grid.tick()
        if (stale() && lineup != null) loadGuide()
        ui.postDelayed(::tick, 60_000 - (System.currentTimeMillis() % 60_000) + 50)
    }

    private fun refreshWeather() {
        worker.execute {
            val w = Weather.fetch()
            ui.post {
                if (w != null) {
                    weather = w; lastWeatherAt = System.currentTimeMillis()
                    panel.setSky("${w.temp}\u00b0 ${Weather.words(w.code)}".trim())
                    applyMode(false)
                }
                ui.postDelayed(::refreshWeather, if (w == null) 60_000L else 30 * 60_000L)
            }
        }
    }

    // ------------------------------------------------------------------ apps

    private fun reloadApps() {
        worker.execute {
            val apps = if (demo) DEMO else repo.load()
            ui.post {
                allApps = apps
                if (!demo) prefs.seedFavorites(apps.map { it.pkg })
                renderHome()
                if (page == Page.APPS) renderApps()
                if (!started) { started = true; if (page == Page.HOME) nav[Page.GUIDE]!!.requestFocus() }
                // Get the logos and pictures for the home apps ready, so the first visit is instant too.
                val favs = homeApps()
                artWorker.execute { for (a in favs) { CleanLogo.get(this, a); Skins.app(a.pkg, repo.hue(a.pkg), dark)?.let { Scenes.still(this, it.second) } } }
            }
        }
    }

    private fun homeApps(): List<AppEntry> { if (demo) return allApps.take(MAX_HOME); val by = allApps.associateBy { it.pkg }; return prefs.favorites.mapNotNull { by[it] }.take(MAX_HOME) }

    private fun renderHome() = home.setApps(homeApps())

    private fun fetchScenes() {
        val d = dark
        sceneWorker.execute {
            val apps = (if (demo) DEMO.map { it.pkg } else prefs.favorites).take(MAX_HOME).mapNotNull { Skins.app(it, repo.hue(it), d)?.second }
            val ids = listOf(Scenes.homeScene(this, d)) + apps + Scenes.vale(d) + Scenes.homeScene(this, !d) + Scenes.vale(!d)
            Scenes.fetch(this, ids) { id -> ui.post { panel.clipReady(id) } }
        }
    }

    private val kinds = listOf(
        "Streaming" to Regex("(?i)hulu|disney|youtube|tubi|netflix|prime video|peacock|paramount|hbo|^max$|pluto|apple tv|crackle|roku|plex|freevee|philo|sling|fubo|discovery|starz|showtime|vudu|fandango|crunchyroll|amc|britbox|kanopy|hoopla|pbs|twitch|movies"),
        "Sports" to Regex("(?i)espn|nfl|nba|mlb|nhl|fox sports|dazn|ufc|golf|sport|bally"),
        "Music" to Regex("(?i)spotify|pandora|music|iheart|tunein|sirius|radio|soundcloud|deezer"),
    )
    private fun kindOf(a: AppEntry) = kinds.firstOrNull { it.second.containsMatchIn(a.label) }?.first ?: "Tools"

    private fun renderApps() {
        val hidden = prefs.hidden
        val shown = allApps.filter { it.pkg !in hidden } + AppEntry(Specials.SETTINGS, null, "Fire TV settings", false) + AppEntry(Specials.FIRE_HOME, null, "Fire TV home", false)
        val favs = prefs.favorites
        val sorted = shown.sortedBy { favs.indexOf(it.pkg).let { i -> if (i < 0) 99 else i } }
        val present = sorted.map { kindOf(it) }.toSet()
        val tabs = listOf("All") + listOf("Streaming", "Sports", "Music", "Tools").filter { it in present } + if (hidden.isNotEmpty()) listOf("Hidden") else emptyList()
        if (appTabs.items != tabs) { val was = appTabs.items.getOrNull(appTabs.sel); appTabs.items = tabs; appTabs.select(tabs.indexOf(was).coerceAtLeast(0), false) }
        names.setApps(when (val t = tabs[appTabs.sel]) {
            "All" -> sorted
            "Hidden" -> allApps.filter { it.pkg in hidden }
            else -> sorted.filter { kindOf(it) == t }
        })
    }

    private fun openApps() { renderApps(); if (appTabs.sel != 0) { appTabs.select(0, false); renderApps() }; show(Page.APPS); names.requestFocus() }

    private fun open(app: AppEntry) {
        HomeWatcher.noteLaunch(this, app.pkg, amazonUi = app.pkg == Specials.SETTINGS || app.pkg in AMAZON_SCREENS)
        when (app.pkg) {
            Specials.SETTINGS -> safeStart(Intent(Settings.ACTION_SETTINGS))
            Specials.FIRE_HOME -> {
                HomeWatcher.pause(this, 3 * 60_000L)
                safeStart(packageManager.getLaunchIntentForPackage("com.amazon.tv.launcher")
                    ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage("com.amazon.tv.launcher"))
            }
            else -> repo.launchIntent(app)?.let { safeStart(it) } ?: toast("Can't open ${app.label}")
        }
    }

    private fun safeStart(i: Intent) {
        Diag.log(this, "start ${i.component?.flattenToShortString() ?: i.action} pkg=${i.`package`}")
        launchSoon {
            try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) {
                Diag.log(this, "start failed: $e"); toast("Couldn't open that"); panel.start()
            }
        }
    }

    /**
     * Free the background video's decoder first, then open the app a moment later.
     * Hulu (and other streaming apps) show "reload or quit" when they start while a decoder is still busy.
     */
    private fun launchSoon(go: () -> Unit) { panel.stop(); root.postDelayed(go, 150) }

    // ------------------------------------------------------------------ settings & lists

    private var listFrom = Page.SETTINGS
    private var listBack: () -> Unit = {}

    private fun openSettings() { renderSettings(); show(Page.SETTINGS); settingsRows.focusRow(0) }

    private fun renderSettings() {
        val mode = when (prefs.mode) { "dark" -> "Dark"; "light" -> "Light"; else -> "Auto" }
        settingsRows.set(listOf(
            Line("Appearance", "Light, dark, or switch on its own at sunset", mode) {
                prefs.mode = when (prefs.mode) { "dark" -> "light"; "light" -> "auto"; else -> "dark" }
                shotDark = null; applyMode(true); renderSettings()
            },
            Line("Background", "Skip to the next scene", "Next") { nextScene() },
            Line("Home apps", "Pick what shows on Home and in what order", homeApps().size.let { if (it == 1) "1 app" else "$it apps" }) { homeAppsList() },
            Line("Hidden apps", "Bring back anything you hid from All apps", prefs.hidden.size.let { if (it == 0) "None" else "$it" }) { hiddenList() },
            Line("Phone control", "Run this TV from Vale on your phone", if (HomeLink.name(this) != null) "On" else "Set up") { phoneControl() },
            Line("Fire TV settings", "Wi-Fi, sound, inputs and remotes", "Open") { open(AppEntry(Specials.SETTINGS, null, "Settings", false)) },
            Line("This TV", "Home button, brightness and app version", if (Display.homeTakeoverOn(this)) "All good" else "Check") { thisTv() },
        ))
    }

    private fun nextScene() {
        val id = Scenes.nextHomeScene(this, dark)
        recolor(); panelContent()
        sceneWorker.execute { Scenes.still(this, id) }
        fetchScenes()
    }

    private fun openList(title: String, lines: List<Line>, from: Page, focus: Int = 0, back: () -> Unit) {
        listFrom = from; listBack = back
        listTitle.look(44f, 600, -0.035f); listTitle.text = title; listTitle.tag = null
        listRows.set(lines)
        show(Page.LIST)
        setNav(from)
        listRows.focusRow(focus)
    }

    private fun homeAppsList(focus: Int = 0) {
        val favs = prefs.favorites.filter { f -> allApps.any { it.pkg == f } }
        val rest = allApps.filter { it.pkg !in favs && it.pkg !in prefs.hidden }
        val by = allApps.associateBy { it.pkg }
        val lines = favs.mapIndexed { i, pkg -> Line(by[pkg]!!.label, "", "On Home, ${i + 1}") { appOptions(by[pkg]!!, Page.SETTINGS) } } +
            rest.map { a -> Line(a.label, "", "Add") { addHome(a); homeAppsList(listRows.focusedRow.coerceAtLeast(0)) } }
        openList("Home apps", lines, Page.SETTINGS, focus) { openSettings(); settingsRows.focusRow(2) }
    }

    private fun addHome(a: AppEntry) {
        val f = prefs.favorites
        if (a.pkg in f) return
        if (homeApps().size >= MAX_HOME) { toast("Home holds $MAX_HOME apps. Remove one first."); return }
        prefs.favorites = f.apply { add(a.pkg) }; renderHome(); fetchScenes()
    }

    private fun hiddenList() {
        val h = allApps.filter { it.pkg in prefs.hidden }
        if (h.isEmpty()) { toast("Nothing is hidden"); return }
        openList("Hidden apps", h.map { a -> Line(a.label, "", "Bring back") {
            prefs.hidden = prefs.hidden.apply { remove(a.pkg) }
            if (prefs.hidden.isEmpty()) { openSettings(); settingsRows.focusRow(3) } else hiddenList()
        } }, Page.SETTINGS) { openSettings(); settingsRows.focusRow(3) }
    }

    // ---- Phone control: a 6-digit code to type into Vale on a phone

    private var linkTurn = 0          // whichever visit to this page is current; older ones stop on their own

    private fun linking(turn: Int) = resumed && turn == linkTurn && page == Page.LIST && listTitle.tag == LINK

    private fun linkPage(title: String, lines: List<Line>) {
        openList(title, lines, Page.SETTINGS) { linkTurn++; openSettings(); settingsRows.focusRow(4) }
        listTitle.tag = LINK
    }

    private fun phoneControl() {
        val turn = ++linkTurn
        val name = HomeLink.name(this)
        if (name != null) {
            linkPage("Phone control", listOf(Line("Connected", "On your phone, this TV is called $name", "On"),
                if (HomeLink.fullRemote(this)) Line("Full remote", "Arrows and OK on your phone work in every app", "On") { askPin() }
                else Line("Full remote", "Use arrows and OK on your phone, in every app", "Set up") { askPin() },
                Line("Remove it", "Open Vale on your phone and take this TV off there")))
            return
        }
        linkPage("Phone control", listOf(Line("Getting a code\u2026")))
        linkWorker.execute {
            val code = try { Result.success(HomeLink.newCode(this)) } catch (e: Exception) { Diag.log(this, "link: no code: ${e.message}"); Result.failure(e) }
            ui.post {
                if (!linking(turn)) return@post
                if (code.isFailure) { linkPage("Phone control", listOf(Line("Try again", "Couldn't get a code. Check this TV's internet connection") { phoneControl() })); return@post }
                val digits = code.getOrNull()
                if (digits == null) { phoneControl(); return@post }
                linkPage(digits.chunked(3).joinToString(" "), listOf(Line("Type this code on your phone", "On your phone, open Vale and tap Add a TV"), Line("Get a new code", "This one works for 10 minutes") { phoneControl() }))
                listTitle.look(104f, 600, 0f)      // readable from the couch
                val until = System.currentTimeMillis() + 10 * 60_000L
                ui.postDelayed({ waitForPhone(turn, until) }, 3000)
            }
        }
    }

    // The TV shows a 4-digit PIN of its own (once); up and down change a digit, left and right move, OK sends it.

    private val pin = IntArray(4)
    private var pinAt = 0
    private var pinBusy = false

    private fun askPin() {
        val turn = ++linkTurn
        linkPage("Full remote", listOf(Line("Asking this TV for a PIN\u2026")))
        listTitle.tag = PIN
        HomeWatcher.noteLaunch(this, "", amazonUi = true)       // the PIN is Amazon's own screen: leave it be
        linkWorker.execute {
            val err = try { HomeLink.showPin(); null } catch (e: Exception) { Diag.log(this, "remote: no PIN: $e"); e }
            runOnUiThread {
                if (turn != linkTurn || listTitle.tag != PIN) return@runOnUiThread
                if (err != null) { pinNote("This TV didn't show a PIN", "Press OK to try again"); return@runOnUiThread }
                pin.fill(0); pinAt = 0; pinBusy = false
                pinPage("Type the PIN this TV shows", "Up and down change a number, left and right move. Then press OK")
            }
        }
    }

    private fun pinNote(title: String, sub: String) { linkPage("Full remote", listOf(Line(title, sub) { askPin() })); listTitle.tag = PIN_NOTE }

    private fun pinPage(title: String, sub: String) {
        linkPage("", listOf(Line(title, sub)))
        listTitle.tag = PIN_ENTRY
        listTitle.look(104f, 600, 0f)
        drawPin()
    }

    private fun drawPin() {
        val t = android.text.SpannableString(pin.joinToString("  "))
        t.setSpan(android.text.style.UnderlineSpan(), pinAt * 3, pinAt * 3 + 1, 0)
        listTitle.text = t
    }

    private fun pinKey(code: Int): Boolean {
        if (pinBusy) return code != KeyEvent.KEYCODE_BACK
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> pin[pinAt] = (pin[pinAt] + 1) % 10
            KeyEvent.KEYCODE_DPAD_DOWN -> pin[pinAt] = (pin[pinAt] + 9) % 10
            KeyEvent.KEYCODE_DPAD_LEFT -> pinAt = maxOf(0, pinAt - 1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> pinAt = minOf(3, pinAt + 1)
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> { pin[pinAt] = code - KeyEvent.KEYCODE_0; pinAt = minOf(3, pinAt + 1) }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { sendPin(); return true }
            else -> return false
        }
        drawPin()
        return true
    }

    private fun sendPin() {
        pinBusy = true
        val turn = linkTurn
        listRows.set(listOf(Line("Checking the PIN\u2026", " ")))
        linkWorker.execute {
            val ok = try { HomeLink.usePin(this, pin.joinToString("")) } catch (e: Exception) { Diag.log(this, "remote: PIN failed: $e"); false }
            runOnUiThread {
                pinBusy = false
                if (turn != linkTurn || listTitle.tag != PIN_ENTRY) return@runOnUiThread
                if (ok) { toast("Your phone is a full remote now"); phoneControl() } else pinNote("That PIN didn't work", "Press OK to get a new one")
            }
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (page == Page.LIST && listTitle.tag == PIN_ENTRY && e.keyCode != KeyEvent.KEYCODE_BACK) {
            if (e.action == KeyEvent.ACTION_DOWN && (e.repeatCount == 0 || e.keyCode == KeyEvent.KEYCODE_DPAD_UP || e.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) && pinKey(e.keyCode)) return true
            if (e.action == KeyEvent.ACTION_UP && e.keyCode in PIN_KEYS) return true
        }
        return super.dispatchKeyEvent(e)
    }

    private fun waitForPhone(turn: Int, until: Long) {
        if (!linking(turn)) return
        if (System.currentTimeMillis() > until) { phoneControl(); return }
        linkWorker.execute {
            val done = try { HomeLink.checkPaired(this) } catch (_: Exception) { false }
            ui.post {
                if (!linking(turn)) return@post
                if (done) { toast("Your phone can run this TV now"); phoneControl() } else ui.postDelayed({ waitForPhone(turn, until) }, 3000)
            }
        }
    }

    private fun thisTv() {
        worker.execute {
            val found = Display.scan(this); val home = Display.homeTakeoverOn(this); val write = Display.canWriteSecure(this)
            val key = getSharedPreferences("hearth", MODE_PRIVATE).getString("last_key", null)
            ui.post {
                openList("This TV", listOfNotNull(
                    Line("Home button", if (home) "Opens Vale" else "Still opens Amazon's home. Run setup again on your PC", if (home) "On" else "Off"),
                    Line("Brightness", if (found.isEmpty()) "Follows light and dark mode" else "Uses ${found.first().key}", if (write) "On" else "Needs setup"),
                    Line("TV listings", lineup?.source ?: "Not loaded yet", ""),
                    key?.let { Line("Last special remote button", it) },
                    Line("Version", "Landscapes from Pexels. Listings from Gracenote, TVmaze and ESPN", packageManager.getPackageInfo(packageName, 0).versionName ?: ""),
                ), Page.SETTINGS) { openSettings(); settingsRows.focusRow(6) }
            }
        }
    }

    private fun appOptions(app: AppEntry, from: Page) {
        if (app.isSpecial) return
        val favs = prefs.favorites
        val i = favs.indexOf(app.pkg); val hidden = app.pkg in prefs.hidden
        val back: () -> Unit = when (from) {
            Page.HOME -> { { show(Page.HOME); home.aim(maxOf(0, homeApps().indexOfFirst { it.pkg == app.pkg })); home.requestFocus() } }
            Page.APPS -> { { renderApps(); show(Page.APPS); names.requestFocus() } }
            else -> { { homeAppsList(maxOf(0, prefs.favorites.indexOf(app.pkg))) } }
        }
        fun move(d: Int) { val f = prefs.favorites; val at = f.indexOf(app.pkg); val to = at + d
            if (at >= 0 && to in f.indices) { f.removeAt(at); f.add(to, app.pkg); prefs.favorites = f; renderHome(); appOptionsAgain(app, from) } }
        val lines = ArrayList<Line>()
        lines += Line("Open") { open(app) }
        if (i >= 0) {
            if (i > 0) lines += Line("Move up", "", "Now ${i + 1} of ${favs.size}") { move(-1) }
            if (i < favs.size - 1) lines += Line("Move down", "", if (i == 0) "Now 1 of ${favs.size}" else "") { move(1) }
            lines += Line("Take off Home") { prefs.favorites = prefs.favorites.apply { remove(app.pkg) }; renderHome(); back() }
        } else lines += Line("Put on Home") { addHome(app); back() }
        lines += if (hidden) Line("Show in All apps") { prefs.hidden = prefs.hidden.apply { remove(app.pkg) }; back() }
            else Line("Hide from All apps") { prefs.hidden = prefs.hidden.apply { add(app.pkg) }; back() }
        lines += Line("App info", "Storage, permissions, uninstall") { safeStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.pkg}"))) }
        openList(app.label, lines, from, 0, back)
    }

    private fun appOptionsAgain(app: AppEntry, from: Page) { val f = listRows.focusedRow; appOptions(app, from); listRows.focusRow(minOf(maxOf(0, f), listRows.count - 1)) }

    // ------------------------------------------------------------------ live tv

    private var lineup: Guide.Lineup? = null
    private var guideCats: List<Guide.Category> = emptyList()
    private var guideCat = "all"
    private var guideLoading = false
    private var guideTriedAt = 0L

    private fun stale() = System.currentTimeMillis() - (lineup?.loadedAt ?: 0L) > 20 * 60_000L && System.currentTimeMillis() - guideTriedAt > 60_000L

    private fun favChannels(): MutableSet<String> =
        getSharedPreferences("hearth", MODE_PRIVATE).getString("fav_channels", "")!!.split(",").filter { it.isNotBlank() }.toMutableSet()

    private fun openGuide() {
        show(Page.GUIDE)
        guideCat = "all"; guideTabs.select(maxOf(0, guideCats.indexOfFirst { it.id == "all" }), false)
        if (lineup != null) { grid.setCategory("all"); grid.resetToNow(); grid.requestFocus() } else guideTabs.requestFocus()
        if (stale() || lineup == null) loadGuide()
    }

    private fun loadGuide() {
        if (guideLoading) return
        guideLoading = true; guideTriedAt = System.currentTimeMillis()
        val firstEver = lineup == null
        if (firstEver) { guideNote.text = "Loading listings\u2026"; guideNote.visibility = View.VISIBLE }
        val slow = Runnable { if (guideLoading && lineup == null) guideNote.text = "Still loading listings\u2026 the internet seems slow" }
        root.postDelayed(slow, 12_000)
        guideWorker.execute {
            // What's saved on the TV shows instantly; fresh listings replace it when they arrive.
            if (firstEver) {
                val saved = try { Guide.load(this, offline = true) } catch (_: Exception) { null }
                if (saved != null && saved.channels.isNotEmpty()) root.post { if (lineup == null) showLineup(saved) }
            }
            val l = try { Guide.load(this) } catch (e: Exception) { Diag.log(this, "guide: load failed: $e"); null }
            root.post {
                guideLoading = false
                root.removeCallbacks(slow)
                if (l == null || l.channels.isEmpty()) { if (lineup == null) guideNote.text = "Couldn't load the channel list. Check the internet connection." }
                else showLineup(l)
            }
        }
    }

    private fun showLineup(l: Guide.Lineup) {
        val first = lineup == null
        lineup = l
        renderGuideTabs()
        grid.setData(l, favChannels(), guideCat)
        guideNote.visibility = View.GONE
        if (first && page == Page.GUIDE && guideTabs.isFocused) grid.requestFocus()
    }

    private fun renderGuideTabs() {
        val favs = favChannels()
        val present = lineup?.channels?.map { it.category }?.toSet() ?: emptySet()
        val all = Guide.categories.filter { it.id == "all" }.ifEmpty { listOf(Guide.Category("all", "All")) }
        guideCats = all + Guide.categories.filter { it.id != "all" && ((it.id == "favorites" && favs.isNotEmpty()) || it.id in present) }
        if (guideCats.none { it.id == guideCat }) guideCat = "all"
        guideTabs.items = guideCats.map { it.name }
        guideTabs.select(guideCats.indexOfFirst { it.id == guideCat }.coerceAtLeast(0), false)
    }

    private fun showProgram(c: Guide.Channel, p: Guide.Program?) {
        if (page != Page.GUIDE) return
        val now = System.currentTimeMillis()
        if (p == null || p.gap) { panel.showProgram(c.name, "Live now", null, "No listing for this one. Press OK to watch.", null); return }
        val airing = now >= p.start && now < p.end
        val range = "${SHORT.format(Date(p.start))} to ${SHORT.format(Date(p.end))}"
        val tail = when { airing -> ", ${maxOf(1, (p.end - now) / 60_000)} min left"; else -> "" }
        panel.showProgram(p.title, "${c.name}, $range$tail", if (airing) (now - p.start).toFloat() / (p.end - p.start) else null,
            listOf(p.detail, p.desc).filter { it.isNotBlank() }.joinToString(". ").replace("  \u00b7  ", ", "), p.art)
    }

    @Volatile private var titles: List<Picks.Title> = emptyList()

    private fun loadTitles() {
        if (titles.isNotEmpty()) return
        voiceWorker.execute {
            if (titles.isEmpty()) { titles = Picks.load(this); Diag.log(this, "picks: ${titles.size} titles") }
            ui.post { if (page == Page.VALE && saidText.text.isNullOrBlank() && titles.isNotEmpty()) showAnswer("", brain.hello(world())) }
        }
    }

    /** Opens a film or show in its app. If the app won't take the title, it still opens, and the name is on screen to search for. */
    private fun play(a: Brain.Act.Play) {
        val plain = packageManager.getLeanbackLaunchIntentForPackage(a.pkg) ?: packageManager.getLaunchIntentForPackage(a.pkg)
        if (plain == null) { toast("That app isn't on this TV"); return }
        val hulu = a.pkg == HomeWatcher.HULU
        val ready = HomeWatcher.huluReady()
        HomeWatcher.noteLaunch(this, a.pkg, amazonUi = false)
        val link = Intent(Intent.ACTION_VIEW, Uri.parse(a.link)).setPackage(a.pkg)
        if (a.pkg == "com.netflix.ninja") link.putExtra("source", "30")       // Netflix ignores title links without this
        val takes = link.resolveActivity(packageManager) != null
        Diag.log(this, "play ${a.title} -> ${a.link}${if (takes) "" else " (the app doesn't take links)"}")
        launchSoon {
            try {
                if (takes && hulu && !ready) {
                    startActivity(plain.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); HomeWatcher.channelWhenReady(this, link)
                    Toast.makeText(this, "Opening Hulu. Pick your profile and ${a.title} will come up", Toast.LENGTH_LONG).show()
                } else {
                    startActivity((if (takes) link else plain).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    if (!takes) Toast.makeText(this, "Search for ${a.title}", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Diag.log(this, "play failed: $e")
                try { startActivity(plain.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); Toast.makeText(this, "Search for ${a.title}", Toast.LENGTH_LONG).show() } catch (_: Exception) { toast("Couldn't open that"); panel.start() }
            }
        }
    }

    private fun watch(ch: Guide.Channel) {
        val hulu = HomeWatcher.HULU
        val link = ch.hulu
        val intent = if (link != null) Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(hulu)
            else packageManager.getLeanbackLaunchIntentForPackage(hulu) ?: packageManager.getLaunchIntentForPackage(hulu)
        val wasReady = HomeWatcher.huluReady()
        HomeWatcher.noteLaunch(this, hulu, amazonUi = false)
        Diag.log(this, "watch ${ch.id} -> ${link ?: "(Hulu home)"}")
        if (intent == null) { toast("Hulu isn't installed on this TV"); return }
        val plain = packageManager.getLeanbackLaunchIntentForPackage(hulu) ?: packageManager.getLaunchIntentForPackage(hulu)
        if (link != null && plain != null && !wasReady) {
            launchSoon {
                try {
                    startActivity(plain.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    HomeWatcher.channelWhenReady(this, intent)
                    Toast.makeText(this, "Opening Hulu. Pick your profile and ${ch.name} will start", Toast.LENGTH_LONG).show()
                } catch (e: Exception) { Diag.log(this, "opening Hulu failed: $e"); toast("Couldn't open Hulu"); panel.start() }
            }
            return
        }
        launchSoon {
            try {
                // Tested on the TV: while Hulu is open (profile picked) this link tunes straight to the channel.
                // Restarting Hulu (CLEAR_TASK) makes it show an error first, so never do that.
                startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                if (link == null) Toast.makeText(this, "Opening Hulu. Pick ${ch.name} in Live", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Diag.log(this, "watch link failed: $e")
                try {
                    if (plain != null) startActivity(plain.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) else { toast("Hulu isn't installed on this TV"); panel.start() }
                } catch (_: Exception) { panel.start() }
            }
        }
    }

    private fun channelOptions(ch: Guide.Channel) {
        val favs = favChannels()
        val adding = favs.add(ch.id)
        if (!adding) favs.remove(ch.id)
        getSharedPreferences("hearth", MODE_PRIVATE).edit().putString("fav_channels", favs.joinToString(",")).apply()
        renderGuideTabs()
        lineup?.let { grid.setData(it, favs, guideCat) }
        toast(if (adding) "${ch.name} added to Favorites" else "${ch.name} removed from Favorites")
    }

    // ------------------------------------------------------------------ vale

    private var thinking = 0

    private fun world() = Brain.World(allApps.filter { it.pkg !in prefs.hidden }, weather, lineup, favChannels(), titles)

    private fun openVale() {
        thinking++
        setThinking(false)
        showAnswer("", brain.hello(world()))
        show(Page.VALE)
        setNav(Page.VALE)
        valeRows.focusRow(0)
        if (lineup == null) loadGuide()
        loadTitles()
        startListening()
    }

    private fun setThinking(on: Boolean) {
        val m = if (on) SquiggleView.Motion.THINKING else if (page == Page.VALE) SquiggleView.Motion.OPEN else SquiggleView.Motion.STILL
        navVale.mark?.motion = m; replyMark.motion = m; panel.motion = m
    }

    private fun showAnswer(said: String, a: Brain.Answer) {
        saidText.text = said
        saidText.visibility = if (said.isBlank()) View.GONE else View.VISIBLE
        replyMark.visibility = if (said.isBlank()) View.GONE else View.VISIBLE
        replyText.look(if (said.isBlank()) 52f else 36f, 600, -0.035f)
        replyText.text = a.say
        val focused = valeRows.focusedRow >= 0
        valeRows.set(a.items.map { i -> Line(i.title, i.sub, i.meta) { pick(i) } })
        if (focused && valeRows.count > 0) valeRows.focusRow(0)
    }

    private fun pick(i: Brain.Item) {
        when (val a = i.act) {
            is Brain.Act.Ask -> ask(a.text)
            is Brain.Act.None -> {}
            else -> act(a)
        }
    }

    private fun ask(q: String) {
        if (page != Page.VALE) openVale()
        val turn = ++thinking
        saidText.text = q; saidText.visibility = View.VISIBLE
        replyMark.visibility = View.VISIBLE
        replyText.look(36f, 600, -0.035f); replyText.text = "Let me look\u2026"
        // Focus waits on Ask Vale while the old rows are gone.
        navVale.requestFocus(); valeRows.set(emptyList())
        setThinking(true)
        val w = world(); val began = System.currentTimeMillis()
        artWorker.execute {
            val a = try { synchronized(brain) { brain.ask(q, w) } } catch (e: Exception) { Diag.log(this, "vale: $e"); Brain.Answer("Something went wrong on my end. Try asking another way.") }
            Diag.log(this, "vale: \"$q\" -> ${a.say}")
            // Long enough to see it working, never long enough to wait for.
            ui.postDelayed({
                if (turn != thinking || page != Page.VALE) return@postDelayed
                setThinking(a.auto != null)
                showAnswer(q, a)
                if (valeRows.count > 0) valeRows.focusRow(0)
                a.auto?.let { act -> ui.postDelayed({ if (turn == thinking && page == Page.VALE) { setThinking(false); act(act) } }, 900) }
            }, maxOf(0L, 650 - (System.currentTimeMillis() - began)))
        }
    }

    private fun act(a: Brain.Act) {
        when (a) {
            is Brain.Act.Open -> allApps.firstOrNull { it.pkg == a.pkg }?.let { open(it) }
            is Brain.Act.Watch -> lineup?.channels?.firstOrNull { it.id == a.channelId }?.let { watch(it) }
            is Brain.Act.Play -> play(a)
            is Brain.Act.Mode -> { prefs.mode = a.mode; shotDark = null; applyMode(true) }
            is Brain.Act.NextScene -> { Scenes.nextHomeScene(this, dark); goHome(); fetchScenes() }
            is Brain.Act.Guide -> openGuide()
            is Brain.Act.Settings -> openSettings()
            is Brain.Act.Ask -> ask(a.text)
            is Brain.Act.None -> {}
        }
    }

    // ---- Talking: the phone is the microphone, the line along the bottom shows what it hears.

    private var voiceTurn = 0
    private val voiceWorker = Executors.newSingleThreadExecutor()

    private fun startListening() {
        voiceTurn++
        panel.lendMark(true)
        if (wave.state == VoiceWave.State.HIDDEN) wave.state = VoiceWave.State.READY
        if (HomeLink.name(this) == null) { voiceNote.text = "To talk to Vale, connect your phone in Settings, Phone control"; return }
        voiceNote.text = "Getting your phone\u2026"
        keepListening(voiceTurn)
    }

    /** Asks the phone for its microphone, and keeps asking while this page is open. */
    private fun keepListening(turn: Int) {
        if (turn != voiceTurn || page != Page.VALE || !resumed) return
        voiceWorker.execute {
            val phones = try { HomeLink.listen(this, true) } catch (e: Exception) { Diag.log(this, "voice: $e"); -1 }
            ui.post {
                if (turn != voiceTurn || page != Page.VALE) return@post
                if (wave.state == VoiceWave.State.READY) voiceNote.text = when {
                    phones < 0 -> "Can't reach your phone right now"
                    phones == 0 -> "Open Vale on your phone to talk"
                    else -> "Talk to Vale on your phone"
                }
                ui.postDelayed({ keepListening(turn) }, if (phones > 0) 20_000L else 4_000L)
            }
        }
    }

    private fun stopListening() {
        if (wave.state == VoiceWave.State.HIDDEN) return
        voiceTurn++
        wave.state = VoiceWave.State.HIDDEN
        root.postDelayed({ if (wave.state == VoiceWave.State.HIDDEN) panel.lendMark(false) }, 430)
        if (HomeLink.name(this) != null) voiceWorker.execute { try { HomeLink.listen(this, false) } catch (_: Exception) {} }
    }

    /** The phone went silent without saying goodbye. */
    private val quiet = Runnable { heard("idle", "", emptyList()) }

    /** What the phone hears or Vale says, as it happens. False if we're not on screen to show it. */
    private fun heard(state: String, text: String, levels: List<Int>): Boolean {
        if (!resumed) return false
        if (page != Page.VALE) { if (state == "idle") return true; openVale() }
        wave.hear(levels)
        ui.removeCallbacks(quiet)
        if (state != "idle") ui.postDelayed(quiet, 20_000L)
        wave.state = when (state) { "listening" -> VoiceWave.State.LISTENING; "thinking" -> VoiceWave.State.THINKING; "speaking" -> VoiceWave.State.SPEAKING; else -> VoiceWave.State.READY }
        when (state) {
            "listening" -> voiceNote.text = text.ifBlank { "Listening" }
            "thinking" -> {
                thinking++; setThinking(true); voiceNote.text = "Thinking"
                if (text.isNotBlank()) { saidText.text = text; saidText.visibility = View.VISIBLE; replyMark.visibility = View.VISIBLE; replyText.look(36f, 600, -0.035f); replyText.text = "Let me look\u2026"; navVale.requestFocus(); valeRows.set(emptyList()) }
            }
            "speaking" -> {
                setThinking(false); voiceNote.text = ""
                if (text.isNotBlank() && text != replyText.text.toString()) { thinking++; showAnswer(saidText.text.toString(), Brain.Answer(text)) }
            }
            else -> { setThinking(false); voiceNote.text = "Talk to Vale on your phone" }
        }
        return true
    }

    /** A question from the phone that this TV can answer itself. Null if it can't. Called off the main thread. */
    private fun answerFor(q: String): String? {
        val w = world()
        val a = try { synchronized(brain) { brain.ask(q, w) } } catch (e: Exception) { Diag.log(this, "vale: $e"); return null }
        if (!a.knew) return null
        ui.post {
            if (resumed) {
                if (page != Page.VALE) openVale()
                thinking++; setThinking(false); showAnswer(q, a)
                if (valeRows.count > 0) valeRows.focusRow(0)
            }
            a.auto?.let { act -> root.postDelayed({ act(act) }, 900) }
        }
        return a.say
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    companion object {
        private const val MAX_HOME = 6
        private const val LINK = "link"
        private const val PIN = "pin"; private const val PIN_ENTRY = "pin-entry"; private const val PIN_NOTE = "pin-note"
        private val PIN_KEYS = setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER)
        private val DEMO = listOf("com.hulu.plus" to "Hulu", "com.disney.disneyplus" to "Disney+", "com.amazon.firetv.youtube" to "YouTube",
            "com.tubitv" to "Tubi", "com.netflix.ninja" to "Netflix", "com.amazon.avod" to "Prime Video").map { AppEntry(it.first, null, it.second, true) }
        private val SHORT = SimpleDateFormat("h:mm", Locale.US)
        /** "home" (Home button) or "guide" (remote's Live/Guide button), sent by [HomeWatcher]. */
        const val EXTRA_OPEN = "hearth_open"
        const val EXTRA_SHOT = "hearth_shot"
        /** Amazon apps whose screens live inside the launcher package (Appstore, Settings, inputs). */
        val AMAZON_SCREENS = setOf("com.amazon.venezia", "com.amazon.tv.settings.v2", "com.amazon.tv.settings", "com.amazon.tv.launcher", "com.amazon.firebat", "com.amazon.tv.livetv", "com.amazon.tv.inputpreference.service")
    }
}
