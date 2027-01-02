package com.vanstaveren.hearthtv

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Vale's brain. Everything here runs on the TV: no account, no key, nothing leaves the house.
 * It works out what was meant (loosely, typos included), answers from what the TV already knows
 * (installed apps, the forecast, the live guide), and says so plainly when it doesn't know.
 */
class Brain(private val luck: java.util.Random = java.util.Random(), private val now: () -> Long = { System.currentTimeMillis() }) {

    sealed class Act {
        class Open(val pkg: String) : Act()
        class Watch(val channelId: String) : Act()
        /** One film or show, in the app that has it. */
        class Play(val pkg: String, val link: String, val title: String) : Act()
        class Ask(val text: String) : Act()
        class Mode(val mode: String) : Act()
        object NextScene : Act()
        object Guide : Act()
        object Settings : Act()
        object None : Act()
    }

    class Item(val title: String, val sub: String = "", val meta: String = "", val act: Act = Act.None)

    /** [auto] is done straight away, after the reply has been shown for a moment. */
    class Answer(val say: String, val items: List<Item> = emptyList(), val hint: String = ASK, val auto: Act? = null, val knew: Boolean = true)

    class World(val apps: List<AppEntry>, val weather: WeatherNow?, val lineup: Guide.Lineup?, val favorites: Set<String> = emptySet(), val titles: List<Picks.Title> = emptyList())

    private var last: Answer? = null
    private var wish: Picks.Wish? = null          // the last thing asked for, so "something else" works
    private val offered = LinkedHashSet<String>()

    fun hello(w: World): Answer {
        val items = ArrayList<Item>()
        items += Item("What's on right now?", act = Act.Ask("What's on right now?"))
        if (w.titles.isNotEmpty()) items += Item("Pick a movie", act = Act.Ask("Pick a movie"))
        items += Item("What's the weather?", act = Act.Ask("What's the weather?"))
        w.apps.firstOrNull { it.pkg == "com.hulu.plus" }?.let { items += Item("Open ${it.label}", act = Act.Ask("Open ${it.label}")) }
        items += Item("Is there a game on?", act = Act.Ask("Is there a game on?"))
        return Answer("What are you in the mood for?", items.take(4))
    }

    fun ask(raw: String, w: World): Answer = answer(raw, w).also { last = it }

    // ------------------------------------------------------------------ understanding

    private fun answer(raw: String, w: World): Answer {
        val q = clean(raw)
        val words = q.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return hello(w)
        fun has(vararg any: String) = any.any { k -> if (' ' in k) k in q else words.any { close(it, k) } }

        // "the second one", "number 3", "first"
        pick(words)?.let { i ->
            val it = last?.items?.getOrNull(if (i < 0) (last?.items?.size ?: 0) - 1 else i)
            if (it != null && it.act != Act.None) return follow(it, w)
        }

        if (words.size <= 3 && has("thanks", "thank", "thx")) return Answer("Anytime.", hello(w).items)
        if (words.size <= 3 && has("hi", "hello", "hey", "howdy")) return Answer("Hi there. What can I find for you?", hello(w).items)
        if (has("what can you do", "help me", "how do you work") || q == "help")
            return Answer("I can pick a movie or show, open apps, check the weather, and find what's on live TV.", hello(w).items)

        if (has("dark mode", "night mode", "dark theme") || (has("dark") && has("switch", "turn", "make", "go"))) return Answer("Switching to dark.", auto = Act.Mode("dark"))
        if (has("light mode", "day mode", "light theme") || (words.contains("light") && has("switch", "turn", "make", "go"))) return Answer("Switching to light.", auto = Act.Mode("light"))
        if (has("background", "wallpaper", "scenery") || (has("scene") && has("next", "change", "new", "different"))) return Answer("Here's a new one.", auto = Act.NextScene)
        if (q in setOf("settings", "open settings", "go to settings")) return Answer("Opening settings.", auto = Act.Settings)
        if (has("open the guide", "tv guide", "live guide", "show me the guide", "channel guide") || q == "guide") return Answer("Opening Live TV.", auto = Act.Guide)

        if (has("what time", "the time") && !has("on")) return Answer("It's ${time(now())}.", hello(w).items)
        if (has("what day", "what is today", "todays date", "what date")) return Answer("It's ${SimpleDateFormat("EEEE, MMMM d", Locale.US).format(Date(now()))}.", hello(w).items)

        // "the weather channel" is a channel, not a forecast
        if (!q.contains("weather channel") && (has("weather", "forecast", "temperature", "umbrella", "jacket", "snowing", "raining", "snow", "outside", "degrees", "windy", "sunny", "storm") ||
                words.any { it in setOf("rain", "cold", "hot", "warm", "temp", "coat", "freezing") } && !has("movie", "show", "episode")))
            return weather(words, w)

        val verb = words.any { it in OPEN_WORDS }
        val rest = words.dropWhile { it in LEAD_WORDS }.filter { it !in FILLER }
        val asksWhatsOn = has("whats on", "what is on", "anything on", "anything good", "on now", "on right now", "on tonight", "playing now", "on tv", "live tv", "what else is on")

        // A channel or an app by name
        val ch = channel(rest, w)
        val app = app(rest, w)
        if (ch != null && (asksWhatsOn || has("whats on", "on later", "next", "schedule"))) return channelNow(ch, w)
        if (app != null && !asksWhatsOn && (verb || rest.size <= 3) && (ch == null || score(rest, app.label) >= score(rest, ch.name)))
            return Answer("Opening ${app.label}.", auto = Act.Open(app.pkg))
        // "is there golf on" is a question, not a request for the Golf channel
        val asking = !verb && words[0] in setOf("is", "are", "any", "when", "does", "do", "anything")
        if (ch != null && !asksWhatsOn && !asking && (verb || rest.size <= 3)) return Answer("Putting on ${ch.name}.", auto = Act.Watch(ch.id))

        picks(q, words, w, asksWhatsOn)?.let { return it }
        // A film or show by its full name, when it's more than one plain word ("the game" is a question about sports)
        val named = title(rest, w)
        if (named != null && !asksWhatsOn && !asking && rest.count { it !in ARTICLES } >= 2) return play(named, verb, w)

        // A show by name, if it's in today's guide
        if (!asksWhatsOn || rest.size >= 2) show(rest, w)?.let { return it }

        // Live TV by kind
        val later = has("tonight", "later", "this evening") && !has("now")
        if (has("game", "games", "sports", "football", "basketball", "hockey", "baseball", "soccer", "golf", "nfl", "nba", "nhl", "mlb")) return sports(words, later, w)
        if (has("movie", "movies", "film", "films")) return movies(w)
        if (has("news", "headlines")) return kind("news", "Here's the news on now.", "There's no news on your channels right now.", w)
        if (has("kids", "kid", "cartoon", "cartoons", "children", "toddler")) return kind("kids", "These are on for the kids now.", "Nothing for the kids is on right now.", w)
        if (has("cooking", "food", "house", "hgtv", "home improvement")) return kind("lifestyle", "Home and food shows on now.", "No home or food shows are on right now.", w)
        if (has("documentary", "documentaries", "nature", "history", "science")) return kind("docs", "Here are some real-life ones on now.", "No documentaries are on right now.", w)
        if (asksWhatsOn || has("bored", "something to watch", "watch something", "recommend", "suggest", "surprise")) return whatsOn(later, w)

        if (named != null && !asksWhatsOn) return play(named, verb, w)
        if (verb && rest.isNotEmpty()) return Answer("I couldn't find \u201c${rest.joinToString(" ")}\u201d in your apps or on live TV today.", hello(w).items)
        return Answer("I'm not sure what you mean. Try one of these, or say it another way.", hello(w).items, knew = false)
    }

    private fun follow(it: Item, w: World): Answer = when (val a = it.act) {
        is Act.Ask -> answer(a.text, w)
        is Act.Watch -> Answer("Putting on ${it.title}.", auto = a)
        is Act.Open -> Answer("Opening ${it.title}.", auto = a)
        is Act.Play -> Answer("Opening ${a.title}.", auto = a)
        else -> Answer("Done.", auto = a)
    }

    private fun pick(words: List<String>): Int? {
        if (words.size > 5) return null
        if (words.none { it in setOf("one", "number", "first", "second", "third", "fourth", "last", "that", "1", "2", "3", "4") }) return null
        if (words.any { it in setOf("show", "channel", "app", "on", "fox") }) return null
        return when {
            words.any { it == "first" || it == "1" } -> 0
            words.any { it == "second" || it == "2" } -> 1
            words.any { it == "third" || it == "3" } -> 2
            words.any { it == "fourth" || it == "4" } -> 3
            words.any { it == "last" } -> -1
            else -> null
        }
    }

    // ------------------------------------------------------------------ weather

    private fun weather(words: List<String>, w: World): Answer {
        val n = w.weather ?: return Answer("I can't reach the forecast right now. Try again in a minute.", hello(w).items)
        val days = n.days
        fun item(d: WeatherNow.Day, i: Int) = Item(when (i) { 0 -> "Today"; 1 -> "Tomorrow"; else -> d.name },
            Weather.words(d.code) + if (d.snowInches >= 0.5) ", about ${inches(d.snowInches)} of snow" else if (d.rainChance >= 30) ", ${d.rainChance}% chance of rain or snow" else "",
            "${d.high}\u00b0 / ${d.low}\u00b0")
        val later = "Try \u201cwill it snow tomorrow?\u201d"

        // One day by name
        val named = days.indexOfFirst { d -> words.any { close(it, d.name.lowercase(Locale.US)) } }
        val at = when { words.any { close(it, "tomorrow") } -> 1; named >= 0 -> named; else -> -1 }
        val snow = asksSnow(words); val rain = !snow && asksRain(words)
        if ((snow || rain) && days.isNotEmpty() && words.none { close(it, "weekend") }) {
            val on = maxOf(0, at); val d = days[on]
            val dayName = when (on) { 0 -> "today"; 1 -> "tomorrow"; else -> d.name }
            val next = if (at >= 0) null else days.withIndex().drop(1).firstOrNull { if (snow) snowy(it.value) else rainy(it.value) }
            return Answer(
                when {
                    snow && snowy(d) -> "Yes, " + (if (d.snowInches >= 0.5) "about ${inches(d.snowInches)} of snow" else "a little snow") + " $dayName."
                    rain && rainy(d) -> "Yes, it looks like rain $dayName."
                    rain && snowy(d) -> "No rain, but snow is likely $dayName."
                    snow && rainy(d) && d.low > 35 -> "No snow $dayName, but it looks like rain."
                    d.rainChance >= 30 -> "Maybe. There's a ${d.rainChance}% chance of ${if (snow) "snow or rain" else "rain"} $dayName."
                    else -> "No ${if (snow) "snow" else "rain"} $dayName. " + if (next != null) "It could come ${if (next.index == 1) "tomorrow" else next.value.name}." else "Expect a high of ${d.high}\u00b0."
                }, days.withIndex().drop(on).take(3).map { item(it.value, it.index) })
        }
        if (at in days.indices && at > 0) {
            val d = days[at]; val name = if (at == 1) "Tomorrow" else d.name
            return Answer("$name: ${sky(d)}, with a high of ${d.high}\u00b0 and a low of ${d.low}\u00b0.", days.withIndex().drop(at).take(3).map { item(it.value, it.index) }, "Ask Vale anything")
        }
        if (words.any { close(it, "weekend") } && days.isNotEmpty()) {
            val wk = days.withIndex().filter { it.value.name == "Saturday" || it.value.name == "Sunday" }.take(2)
            if (wk.isNotEmpty()) return Answer("Here's the weekend.", wk.map { item(it.value, it.index) }, later)
        }
        val sky = Weather.words(n.code).lowercase(Locale.US)
        val first = "It's ${n.temp}\u00b0" + if (sky.isNotEmpty()) " and " + when (sky) { "snow" -> "snowing"; "rain" -> "raining"; "heavy snow" -> "snowing hard"; "heavy rain" -> "raining hard"; "drizzle" -> "drizzling"; "fog" -> "foggy"; "thunderstorms" -> "storming"; else -> sky } else ""
        val hour = java.util.Calendar.getInstance().apply { timeInMillis = now() }.get(java.util.Calendar.HOUR_OF_DAY)
        // From late afternoon on, tonight's low is tomorrow morning's, and today's high is behind us.
        val evening = hour >= 16
        val tonight = if (evening) days.getOrNull(1)?.low ?: n.low else n.low
        val second = if (evening) when {
            tonight <= n.temp - 3 -> " It drops to $tonight\u00b0 tonight" + if (tonight <= 25) ", so bundle up." else "."
            else -> ""
        } else when {
            n.low <= n.temp - 8 && n.low <= 25 -> " It drops to ${n.low}\u00b0 tonight, so bundle up."
            n.low <= n.temp - 5 -> " It gets down to ${n.low}\u00b0 later."
            n.high >= n.temp + 5 -> " It's heading up to ${n.high}\u00b0."
            else -> ""
        }
        return Answer("$first.$second", days.withIndex().take(3).map { item(it.value, it.index) }, later)
    }

    private fun asksSnow(w: List<String>) = w.any { it in setOf("snow", "snowing", "snowy") }
    private fun asksRain(w: List<String>) = w.any { it in setOf("rain", "raining", "rainy", "umbrella") }
    private fun snowy(d: WeatherNow.Day) = d.code in setOf(71, 73, 75, 77, 85, 86) || d.snowInches >= 0.2
    private fun rainy(d: WeatherNow.Day) = d.code in 51..67 || d.code in 80..82 || d.code >= 95

    private fun sky(d: WeatherNow.Day): String {
        val s = Weather.words(d.code).lowercase(Locale.US)
        return if (d.snowInches >= 0.5) "$s, around ${inches(d.snowInches)}" else s
    }
    private fun inches(v: Double): String { val r = maxOf(1, Math.round(v).toInt()); return "$r inch${if (r == 1) "" else "es"}" }

    // ------------------------------------------------------------------ live tv

    private fun noGuide(w: World) = Answer("The TV listings are still loading. Give me a few seconds and ask again.", hello(w).items)

    private fun airing(w: World, c: Guide.Channel, t: Long = now()) = w.lineup?.programs?.get(c.id)?.firstOrNull { t >= it.start && t < it.end }

    private fun live(c: Guide.Channel, p: Guide.Program): Item {
        val t = now()
        val left = ((p.end - t) / 60_000).toInt()
        val whenText = if (t >= p.start) (if (left <= 90) "$left min left" else "until ${time(p.end)}") else "at ${time(p.start)}"
        return Item(p.title, (if (p.detail.isNotBlank()) "${c.name}, $whenText. ${p.detail}" else "${c.name}, $whenText"), if (t >= p.start) "On now" else time(p.start), Act.Watch(c.id))
    }

    private fun whatsOn(later: Boolean, w: World): Answer {
        val l = w.lineup ?: return noGuide(w)
        val t = if (later) evening() else now()
        val order = listOf("local", "entertainment", "movies", "lifestyle", "sports", "docs", "kids")
        val picks = l.channels.asSequence().mapNotNull { c -> airing(w, c, t)?.takeIf { !it.gap && it.end - t > 8 * 60_000L && it.title != "Paid Programming" }?.let { c to it } }
            .sortedByDescending { (c, p) -> (if (c.id in w.favorites) 40 else 0) + (if (p.isLive || p.sport) 12 else 0) + (if (p.isNew) 10 else 0) + (order.size - order.indexOf(c.category).let { if (it < 0) order.size else it }) * 2 + (if (p.art != null) 3 else 0) }
            .distinctBy { it.second.title }.distinctBy { it.first.category }.take(3).toList()
        if (picks.isEmpty()) return noGuide(w)
        return Answer(if (later) "Here's some of what's on tonight." else "Here's some of what's on right now.", picks.map { live(it.first, it.second) }, "Try \u201cis there a game on?\u201d")
    }

    private fun evening(): Long {
        val c = java.util.Calendar.getInstance().apply { timeInMillis = now(); set(java.util.Calendar.HOUR_OF_DAY, 20); set(java.util.Calendar.MINUTE, 5) }
        return maxOf(now(), c.timeInMillis)
    }

    private fun channelNow(c: Guide.Channel, w: World): Answer {
        val t = now()
        val next = w.lineup?.programs?.get(c.id)?.filter { it.end > t && !it.gap }?.take(3) ?: emptyList()
        if (next.isEmpty()) return Answer("I don't have listings for ${c.name}, but I can put it on.", listOf(Item("Watch ${c.name}", act = Act.Watch(c.id))))
        return Answer(if (next[0].start <= t) "${next[0].title} is on ${c.name} now." else "${next[0].title} starts on ${c.name} at ${time(next[0].start)}.", next.map { live(c, it) })
    }

    private val leagues = mapOf("football" to listOf("football", "nfl", "bowl"), "nfl" to listOf("nfl"), "basketball" to listOf("basketball", "nba"), "nba" to listOf("nba"),
        "hockey" to listOf("hockey", "nhl"), "nhl" to listOf("nhl", "hockey"), "baseball" to listOf("baseball", "mlb"), "mlb" to listOf("mlb", "baseball"), "soccer" to listOf("soccer", "mls", "premier league"), "golf" to listOf("golf", "pga"))

    private fun sports(words: List<String>, later: Boolean, w: World): Answer {
        val l = w.lineup ?: return noGuide(w)
        val t = now()
        val league = leagues.keys.firstOrNull { k -> words.any { close(it, k) } }
        val want = league?.let { leagues[it] }
        val game = Regex("(?i)\\b(football|basketball|hockey|baseball|soccer|golf|nfl|nba|nhl|mlb|wnba|mls|bowl|racing|nascar|tennis|ufc|boxing|wrestling)\\b| at | vs\\.? ")
        val talk = Regex("(?i)sportscenter|postgame|pregame|scoreboard|countdown|tonight|talk|show|classic|replay|huddle|gameday|insiders|live$|now$|today")
        // Old games shown again: "Games of the Year", "Greatest Races", or a detail that opens with a past year.
        val thisYear = java.util.Calendar.getInstance().apply { timeInMillis = now() }.get(java.util.Calendar.YEAR)
        fun rerun(p: Guide.Program) = !p.sport && !p.isLive && (Regex("(?i)of the year|greatest|best of|classics?\\b|flashback|encore|all.?time").containsMatchIn(p.title) ||
            Regex("^((?:19|20)\\d\\d)\\b").find(p.detail)?.let { it.groupValues[1].toInt() < thisYear } == true)
        fun hits(at: (Guide.Program) -> Boolean) = l.channels.flatMap { c -> (l.programs[c.id] ?: emptyList()).filter { p ->
            at(p) && !p.gap && !rerun(p) && (p.sport || (c.category == "sports" || p.isLive) && game.containsMatchIn(p.title + " " + p.detail) && !talk.containsMatchIn(p.title)) &&
                (want == null || want.any { k -> (p.title + " " + p.detail).contains(k, true) })
        }.map { c to it } }.sortedWith(compareBy({ !(it.second.isLive || it.second.sport) }, { it.second.start })).distinctBy { it.second.title + it.second.detail }
        val on = if (later) emptyList() else hits { t >= it.start && t < it.end }
        val soon = hits { it.start > t && it.start < t + 7 * 3600_000L }
        val name = league?.let { if (it.length == 3) it.uppercase(Locale.US) else it }
        if (on.isNotEmpty()) return Answer(if (name != null) "Yes, there's $name on now." else "Yes, here's what's on now.", (on + soon).distinctBy { it.second.title }.take(3).map { live(it.first, it.second) })
        if (soon.isNotEmpty()) return Answer(if (name != null) "No $name right now, but it's on later." else "No games right now, but these are coming up.", soon.take(3).map { live(it.first, it.second) })
        return Answer(if (name != null) "I don't see any $name on your channels today." else "I don't see any games on your channels today.", hello(w).items)
    }

    private fun movies(w: World): Answer {
        val l = w.lineup ?: return noGuide(w)
        val t = now()
        val on = l.channels.filter { it.category == "movies" || it.category == "entertainment" }.mapNotNull { c ->
            airing(w, c)?.takeIf { p -> !p.gap && p.detail.isBlank() && p.end - p.start >= 80 * 60_000L && p.end - t > 20 * 60_000L }?.let { c to it } }.distinctBy { it.second.title }.take(3)
        if (on.isEmpty()) return Answer("I don't see a movie on live TV right now.", hello(w).items)
        return Answer("These movies are on live TV now.", on.map { live(it.first, it.second) })
    }

    // ------------------------------------------------------------------ films and shows on the apps

    private fun picks(q: String, words: List<String>, w: World, asksWhatsOn: Boolean): Answer? {
        if (w.titles.isEmpty()) return null
        fun says(vararg any: String) = any.any { k -> if (' ' in k) k in q else words.contains(k) }
        val again = wish != null && words.size <= 6 && says("something else", "anything else", "other ones", "more", "another", "others", "different", "none of those", "seen those", "seen them", "next")
        if (again) return offer(wish!!, w, true)

        val film = says("movie", "movies", "film", "films", "flick"); val show = says("series", "sitcom", "sitcoms", "binge", "tv show", "tv shows", "shows") || says("show") && says("a", "good", "new")
        val pick = says("something", "recommend", "suggest", "suggestion", "suggestions", "surprise", "pick", "bored", "what should", "what to watch", "what can we watch", "what can i watch", "in the mood")
        val moods = MOODS.filter { (_, said) -> said.any { says(it) } }.keys.toMutableSet()
        val kids = says("kids", "kid", "family", "children", "toddler", "toddlers", "for the girls", "for the boys")
        val like = Regex("\\b(?:like|similar to) (.+)").find(q)?.groupValues?.get(1)?.split(' ')?.let { title(it, w) }
        val service = Picks.SERVICES.firstOrNull { s -> says(clean(s.name)) || says(s.id) }
        // "the news", "a game", "cartoons on now": live TV answers those
        if (asksWhatsOn || says("on now", "right now", "live", "channel", "news", "game", "games", "sports")) return null
        if (!(film || show || pick || like != null) || !(film || show || like != null || moods.isNotEmpty() || kids || service != null || pick)) return null
        if (film && says("any", "on") && service == null && moods.isEmpty() && !pick && w.lineup != null && says("movies on", "movie on", "film on", "films on")) return null
        val decade = Regex("\\b(?:19)?([2-9]0)s\\b").find(q)?.groupValues?.get(1)?.toInt()
        val thisYear = java.util.Calendar.getInstance().apply { timeInMillis = now() }.get(java.util.Calendar.YEAR)
        return offer(Picks.Wish(moods, if (film && !show) false else if (show && !film) true else null, kids, service?.id,
            if (says("short", "quick", "not too long")) 95 else if (says("under 2 hours", "under two hours", "less than two hours", "less than 2 hours")) 119 else 0,
            if (decade != null) 1900 + decade else if (says("new", "newer", "recent", "latest")) thisYear - 4 else 0,
            if (decade != null) 1909 + decade else if (says("old", "older", "classic", "classics")) 1995 else 9999, like?.name), w, false)
    }

    private fun offer(wi: Picks.Wish, w: World, again: Boolean): Answer {
        val pkgs = w.apps.mapTo(HashSet()) { it.pkg }
        var got = Picks.choose(w.titles, wi, pkgs, offered, luck)
        if (got.isEmpty() && offered.isNotEmpty()) { offered.clear(); got = Picks.choose(w.titles, wi, pkgs, offered, luck) }      // been through them all
        wish = wi
        val app = Picks.SERVICES.firstOrNull { it.id == wi.service }
        if (got.isEmpty()) return if (app != null && app.pkgs.none { it in pkgs }) Answer("${app.name} isn't on this TV.", hello(w).items)
            else if (Picks.SERVICES.none { s -> s.pkgs.any { it in pkgs } }) Answer("None of the apps I can pick from are on this TV yet.", hello(w).items)
            else Answer("I couldn't think of one like that. Try asking for just a mood, like \u201csomething funny\u201d.", hello(w).items)
        offered += got.map { it.name }; while (offered.size > 300) offered.remove(offered.first())
        val what = when (wi.show) { false -> "movies"; true -> "shows"; else -> "ideas" }
        val kind = wi.moods.firstOrNull()?.let { SPOKEN[it] ?: it }
        val say = when {
            again -> "How about these?"
            wi.like != null -> "If you like ${wi.like}, try these."
            wi.kids -> "These are good for the kids."
            kind != null -> "Here are some $kind $what."
            else -> "Here are some $what to try."
        }
        return Answer(say, got.map { card(it, pkgs, wi.service) }, "Say \u201csomething else\u201d for more")
    }

    private fun card(t: Picks.Title, pkgs: Set<String>, only: String? = null): Item {
        val s = Picks.where(t, pkgs, only)!!
        val length = if (t.minutes >= 60) "${t.minutes / 60} h" + (if (t.minutes % 60 > 0) " ${t.minutes % 60} min" else "") else if (t.minutes > 0) "${t.minutes} min" else ""
        return Item(t.name, listOf(if (t.show) "Show from ${t.year}" else "${t.year}", length, if (t.rated.isNotEmpty()) "rated ${t.rated}" else "", if (t.critics > 0) "${t.critics}% from critics" else "")
            .filter { it.isNotEmpty() }.joinToString(", "), s.name, Act.Play(s.pkgs.first { it in pkgs }, s.link(t.on.getValue(s.id)), t.name))
    }

    /** A title by its whole name, if one of this TV's apps should have it. */
    private fun title(said: List<String>, w: World): Picks.Title? {
        val key = said.filter { it !in ARTICLES }.joinToString("")
        if (key.length < 2 || w.titles.isEmpty()) return null
        val pkgs = w.apps.mapTo(HashSet()) { it.pkg }
        val same = w.titles.filter { t -> clean(t.name).split(' ').filter { it !in ARTICLES }.joinToString("") == key }
            .ifEmpty { if (key.length < 7) emptyList() else w.titles.filter { t -> clean(t.name).split(' ').filter { it !in ARTICLES }.joinToString("").let { it.length >= 7 && it[0] == key[0] && edits(it, key) <= 1 } } }
        return same.filter { Picks.where(it, pkgs) != null }.maxByOrNull { it.fame }
    }

    private fun play(t: Picks.Title, now: Boolean, w: World): Answer {
        val i = card(t, w.apps.mapTo(HashSet()) { it.pkg })
        return if (now) Answer("Opening ${t.name} on ${i.meta}.", auto = i.act) else Answer("${t.name} should be on ${i.meta}.", listOf(i))
    }

    private fun kind(cat: String, yes: String, no: String, w: World): Answer {
        val l = w.lineup ?: return noGuide(w)
        val on = l.channels.filter { it.category == cat }.mapNotNull { c -> airing(w, c)?.takeIf { !it.gap }?.let { c to it } }.distinctBy { it.second.title }.take(3)
        return if (on.isEmpty()) Answer(no, hello(w).items) else Answer(yes, on.map { live(it.first, it.second) })
    }

    private fun show(rest: List<String>, w: World): Answer? {
        val l = w.lineup ?: return null
        val key = rest.filter { it !in SHOW_FILLER }
        if (key.isEmpty() || key.joinToString("").length < 4) return null
        val t = now()
        val hits = l.channels.flatMap { c -> (l.programs[c.id] ?: emptyList()).filter { it.end > t && !it.gap }.map { c to it } }
            .map { Triple(it.first, it.second, score(key, it.second.title)) }.filter { it.third >= 0.8f }
            .sortedWith(compareByDescending<Triple<Guide.Channel, Guide.Program, Float>> { it.third }.thenBy { it.second.start })
        if (hits.isEmpty()) return null
        val best = hits.first()
        val same = hits.filter { it.second.title == best.second.title }.distinctBy { it.second.start to it.first.id }.sortedBy { it.second.start }.take(3)
        val (c, p) = same.first()
        return Answer(if (p.start <= t) "${p.title} is on ${c.name} now." else "${p.title} is on ${c.name} at ${time(p.start)}.", same.map { live(it.first, it.second) })
    }

    // ------------------------------------------------------------------ names

    private fun app(rest: List<String>, w: World): AppEntry? {
        if (rest.isEmpty()) return null
        val said = rest.joinToString(" ")
        ALIASES[said]?.let { pkgs -> w.apps.firstOrNull { it.pkg in pkgs }?.let { return it } }
        return w.apps.map { it to score(rest, it.label) }.filter { it.second >= 0.8f }.maxByOrNull { it.second }?.first
    }

    private fun channel(rest: List<String>, w: World): Guide.Channel? {
        val l = w.lineup ?: return null
        val key = rest.filter { it != "channel" && it != "network" && it !in SHOW_FILLER }
        if (key.isEmpty()) return null
        val said = key.joinToString("")
        return l.channels.firstOrNull { c -> said == squash(c.name) || said == squash(c.id) || c.aliases.any { it == said } }
            ?: l.channels.map { it to score(key, it.name) }.filter { it.second >= 0.86f }.maxByOrNull { it.second }?.first
    }

    /** How well the words match a name, 0..1: every word said should be found, and most of the name covered. */
    internal fun score(said: List<String>, name: String): Float {
        val n = clean(name).split(' ').filter { it.isNotEmpty() && it !in setOf("the", "a", "an", "and", "of") }
        val s = said.filter { it !in setOf("the", "a", "an", "and", "of") }
        if (n.isEmpty() || s.isEmpty()) return 0f
        if (s.joinToString("") == n.joinToString("")) return 1f
        if (s.joinToString("").length >= 5 && edits(s.joinToString(""), n.joinToString("")) <= 1) return 0.95f
        val found = s.count { a -> n.any { close(a, it) } }
        if (found < s.size) return 0.5f * found / s.size
        val cover = n.count { b -> s.any { close(it, b) } }.toFloat() / n.size
        return 0.62f + 0.33f * cover + if (close(s[0], n[0])) 0.04f else 0f
    }

    companion object {
        const val ASK = "Ask Vale anything"
        private val OPEN_WORDS = setOf("open", "launch", "start", "play", "watch", "go", "put", "turn", "load", "run", "pull", "tune", "switch")
        private val LEAD_WORDS = setOf("can", "could", "would", "will", "you", "please", "hey", "ok", "okay", "vale", "i", "we", "id", "lets", "let", "us", "want", "wanna", "need", "like", "to", "just",
            "open", "launch", "start", "play", "watch", "go", "put", "turn", "load", "run", "pull", "up", "on", "tune", "switch", "find", "show", "me", "give", "when", "is", "does", "whens", "what", "whats", "channel")
        private val ARTICLES = setOf("the", "a", "an", "and", "of")
        private val MOODS = mapOf(
            "funny" to listOf("funny", "comedy", "comedies", "laugh", "hilarious", "silly", "sitcom", "sitcoms"), "scary" to listOf("scary", "horror", "spooky", "creepy", "ghost"),
            "action" to listOf("action", "adventure", "exciting", "explosions"), "thriller" to listOf("thriller", "thrillers", "suspense", "mystery", "mysteries", "crime", "detective"),
            "romance" to listOf("romantic", "romance", "love story", "date night", "romcom", "rom com"), "scifi" to listOf("sci fi", "scifi", "science fiction", "space", "aliens"),
            "fantasy" to listOf("fantasy", "magic", "dragons"), "drama" to listOf("drama", "dramas", "serious", "sad"), "true" to listOf("documentary", "documentaries", "true story", "true crime"),
            "animated" to listOf("animated", "cartoon", "cartoons", "anime", "animation"), "superhero" to listOf("superhero", "superheroes", "super hero", "marvel"),
            "christmas" to listOf("christmas"), "music" to listOf("musical", "musicals"), "war" to listOf("war"), "western" to listOf("western", "westerns", "cowboy"))
        private val SPOKEN = mapOf("scifi" to "sci-fi", "romance" to "romantic", "true" to "true", "music" to "musical", "christmas" to "Christmas", "war" to "war", "thriller" to "suspenseful")
        private val FILLER = setOf("please", "app", "now", "for", "me", "us", "right", "up", "tv", "vale")
        private val SHOW_FILLER = setOf("on", "is", "the", "when", "what", "whats", "time", "channel", "tonight", "today", "later", "come", "comes", "air", "airing", "show", "live", "good", "anything", "there", "any", "a", "something", "to", "put", "watch", "playing", "next")
        private val ALIASES = mapOf(
            "prime" to listOf("com.amazon.avod", "com.amazon.cloud9.primevideo"), "amazon" to listOf("com.amazon.avod"), "amazon prime" to listOf("com.amazon.avod"), "prime video" to listOf("com.amazon.avod"),
            "disney" to listOf("com.disney.disneyplus"), "disney plus" to listOf("com.disney.disneyplus"), "youtube" to listOf("com.amazon.firetv.youtube", "com.google.android.youtube.tv"),
            "max" to listOf("com.wbd.stream", "com.hbo.hbonow"), "hbo" to listOf("com.wbd.stream", "com.hbo.hbonow"),
        )

        fun clean(s: String) = s.lowercase(Locale.US).replace("+", " plus ").replace("&", " and ").replace(Regex("['\u2019]"), "")
            .replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim().replace("you tube", "youtube")
        private fun squash(s: String) = s.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")

        /** Same word, allowing a small typo in longer ones. */
        fun close(a: String, b: String): Boolean {
            if (a == b) return true
            val n = minOf(a.length, b.length)
            if (n < 4 || a[0] != b[0]) return false
            return edits(a, b) <= if (n >= 8) 2 else if (n >= 5) 1 else if (a.length != b.length) 0 else 0
        }

        /** Typing mistakes between two words, counting swapped neighbors as one. */
        fun edits(a: String, b: String): Int {
            if (kotlin.math.abs(a.length - b.length) > 2) return 9
            val d = Array(a.length + 1) { IntArray(b.length + 1) }
            for (i in 0..a.length) d[i][0] = i
            for (j in 0..b.length) d[0][j] = j
            for (i in 1..a.length) for (j in 1..b.length) {
                val c = if (a[i - 1] == b[j - 1]) 0 else 1
                d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + c)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
            }
            return d[a.length][b.length]
        }

        fun time(t: Long): String = SimpleDateFormat("h:mm a", Locale.US).format(Date(t))
    }
}
