package com.vanstaveren.hearthtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** Things the family would really say. A build that gets any of these wrong never reaches the TVs. */
class BrainTest {
    private val t0 = Calendar.getInstance().apply { set(2027, 0, 1, 19, 42, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    private fun at(h: Int, m: Int) = Calendar.getInstance().apply { timeInMillis = t0; set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m) }.timeInMillis
    private fun app(pkg: String, label: String) = AppEntry(pkg, null, label, true)
    private fun ch(id: String, name: String, cat: String) = Guide.Channel(id, name, listOf(Brain.clean(name).replace(" ", "")), null, cat, null)
    private fun pr(s: Long, e: Long, t: String, d: String = "", live: Boolean = false) = Guide.Program(s, e, t, d, isLive = live, rich = true)

    private val world = Brain.World(
        apps = listOf(app("com.hulu.plus", "Hulu"), app("com.disney.disneyplus", "Disney+"), app("com.netflix.ninja", "Netflix"), app("com.tubitv", "Tubi"),
            app("com.amazon.avod", "Prime Video"), app("com.amazon.firetv.youtube", "YouTube"), app("com.spotify.tv.android", "Spotify Music")),
        weather = WeatherNow(28, 31, 19, 71, false, null, null, listOf(
            WeatherNow.Day("Friday", 31, 19, 71, 80, 1.2), WeatherNow.Day("Saturday", 33, 24, 3, 10, 0.0), WeatherNow.Day("Sunday", 35, 20, 73, 70, 3.0))),
        lineup = Guide.Lineup(
            listOf(ch("abc", "ABC", "local"), ch("espn", "ESPN", "sports"), ch("golf", "Golf", "sports"), ch("nfl", "NFL Network", "sports"), ch("disney", "Disney Channel", "kids"), ch("cnn", "CNN", "news"), ch("tcm", "TCM", "movies"), ch("weather", "The Weather Channel", "news"), ch("foxnews", "Fox News", "news")),
            mapOf(
                "abc" to listOf(pr(at(19, 30), at(20, 0), "Jeopardy!"), pr(at(22, 0), at(22, 30), "College Football Playoff Postgame"), pr(at(20, 0), at(22, 0), "Shark Tank")),
                "espn" to listOf(pr(at(19, 0), at(22, 30), "College Football", "Michigan at Ohio State", true), pr(at(22, 30), at(23, 30), "SportsCenter")),
                "golf" to listOf(pr(at(19, 0), at(21, 0), "PGA Tour Golf", "2026: Charles Schwab Challenge, Final Round")),
                "nfl" to listOf(pr(at(19, 0), at(21, 0), "NFL Games of the Year", "Bears vs. Lions")),
                "disney" to listOf(pr(at(19, 30), at(20, 0), "Bluey")),
                "cnn" to listOf(pr(at(19, 0), at(20, 0), "Erin Burnett OutFront")),
                "tcm" to listOf(pr(at(19, 0), at(21, 15), "Casablanca")),
            ), t0))
    private val brain = Brain(java.util.Random(1)) { t0 }
    private fun ask(q: String) = brain.ask(q, world)
    private fun opens(q: String, pkg: String) = assertEquals(q, pkg, (ask(q).auto as? Brain.Act.Open)?.pkg)
    private fun tunes(q: String, id: String) = assertEquals(q, id, (ask(q).auto as? Brain.Act.Watch)?.channelId)
    private fun says(q: String, part: String) { val a = ask(q); assertTrue("$q -> ${a.say}", a.say.contains(part, true)) }

    @Test fun opensApps() {
        opens("Open Hulu", "com.hulu.plus"); opens("hulu", "com.hulu.plus"); opens("put on netflix please", "com.netflix.ninja")
        opens("can you open disney plus", "com.disney.disneyplus"); opens("open disney+", "com.disney.disneyplus"); opens("neflix", "com.netflix.ninja")
        opens("launch prime", "com.amazon.avod"); opens("open you tube", "com.amazon.firetv.youtube"); opens("play spotify", "com.spotify.tv.android")
        opens("i want to watch tubi", "com.tubitv")
    }

    @Test fun weather() {
        says("whats the weather", "28\u00b0 and snowing"); says("is it cold outside", "28\u00b0"); says("will it snow tomorrow", "No snow tomorrow"); says("will it snow sunday", "Yes, about 3 inches of snow Sunday")
        says("is it gonna snow", "inch of snow today"); says("do i need an umbrella", "rain"); says("whats the weather", "drops to 24\u00b0 tonight")
        says("do i need a jacket", "28\u00b0"); says("weather sunday", "Sunday"); says("whats the wether", "28\u00b0")
        assertEquals(3, ask("whats the forecast").items.size)
    }

    @Test fun liveTv() {
        assertTrue(ask("whats on right now").items.isNotEmpty()); assertTrue(ask("anything good on").items.isNotEmpty())
        says("is there a game on", "on now"); says("any football on", "football"); says("is there hockey on", "hockey")
        says("whats on espn", "College Football"); tunes("put on espn", "espn"); tunes("turn on abc", "abc"); tunes("the weather channel", "weather")
        says("when is jeopardy on", "Jeopardy! is on ABC now"); says("when does shark tank come on", "8:00 PM"); says("is bluey on", "Bluey")
        says("anything for the kids", "kids"); says("put on the news", "news"); says("any good movies", "live TV")
        assertEquals("Casablanca", ask("any movies on").items.first().title)
    }

    private val shelf = listOf(
        Picks.Title("Frozen", 2013, minutes = 102, rated = "PG", critics = 90, fame = 110, kids = true, moods = setOf("family", "animated", "music", "fantasy"), on = mapOf("disney" to "f", "netflix" to "1")),
        Picks.Title("Moana", 2016, minutes = 107, rated = "PG", critics = 95, fame = 80, kids = true, moods = setOf("family", "animated", "music"), on = mapOf("disney" to "m")),
        Picks.Title("Home Alone", 1990, minutes = 103, rated = "PG", critics = 66, fame = 70, kids = true, moods = setOf("funny", "christmas", "family"), on = mapOf("disney" to "h")),
        Picks.Title("Alien", 1979, minutes = 117, rated = "R", critics = 93, fame = 90, moods = setOf("scary", "scifi"), on = mapOf("hulu" to "movie/a")),
        Picks.Title("Scary Movie", 2000, minutes = 88, rated = "R", critics = 51, fame = 60, moods = setOf("scary", "funny"), on = mapOf("hulu" to "movie/s")),
        Picks.Title("Airplane!", 1980, minutes = 88, rated = "PG", critics = 97, fame = 60, moods = setOf("funny"), on = mapOf("hulu" to "movie/p")),
        Picks.Title("The Bear", 2022, show = true, fame = 40, moods = setOf("funny", "drama"), on = mapOf("hulu" to "series/b")),
        Picks.Title("The Game", 1997, minutes = 129, rated = "R", critics = 77, fame = 50, moods = setOf("thriller"), on = mapOf("netflix" to "2")),
        Picks.Title("Elsewhere Only", 2020, fame = 500, moods = setOf("funny"), on = mapOf("peacock" to "https://x")))
    private val full = Brain.World(world.apps, world.weather, world.lineup, emptySet(), shelf)
    private fun picks(q: String) = brain.ask(q, full).let { a -> assertEquals("$q -> ${a.say}", null, a.auto); a.items.map { it.title } }
    private fun plays(q: String, title: String) = assertEquals(q, title, (brain.ask(q, full).auto as? Brain.Act.Play)?.title)

    @Test fun picksByMood() {
        assertTrue(picks("something funny").let { "Airplane!" in it && "Elsewhere Only" !in it })
        assertEquals(listOf("Alien"), picks("pick a scary movie"))
        assertEquals(setOf("Frozen", "Moana", "Home Alone"), Brain(java.util.Random(1)) { t0 }.ask("a movie for the kids", full).items.map { it.title }.toSet())
        assertEquals(listOf("The Bear"), Brain(java.util.Random(1)) { t0 }.ask("recommend a good series", full).items.map { it.title })
        assertEquals(listOf("Airplane!"), Brain(java.util.Random(1)) { t0 }.ask("a funny movie on hulu from the 80s", full).items.map { it.title })
        assertEquals("Moana", Brain(java.util.Random(1)) { t0 }.ask("something like frozen", full).items.first().title)
        assertEquals(3, Brain(java.util.Random(1)) { t0 }.ask("what should we watch tonight", full).items.size)
    }

    @Test fun somethingElseMeansOthers() {
        val first = picks("pick a movie"); val second = picks("something else")
        assertEquals(3, first.size); assertTrue(second.isNotEmpty() && second.none { it in first })
    }

    @Test fun playsByName() {
        plays("play home alone", "Home Alone"); plays("put on frozen", "Frozen"); plays("watch the bear", "The Bear"); plays("play airplane", "Airplane!")
        val a = brain.ask("play moana", full).auto as Brain.Act.Play
        assertEquals("com.disney.disneyplus", a.pkg); assertEquals("https://www.disneyplus.com/browse/m", a.link)
    }

    @Test fun picksLeaveTheRestAlone() {
        for (q in listOf("is there a game on", "put on the game", "whats on espn", "put on the news", "is bluey on", "open hulu", "turn on abc", "will it snow tomorrow", "any movies on", "whats on right now"))
            assertEquals(q, Brain(java.util.Random(1)) { t0 }.ask(q, world).say, Brain(java.util.Random(1)) { t0 }.ask(q, full).say)
    }

    @Test fun oldGamesArentOn() {
        assertEquals(listOf("College Football"), ask("is there a game on").items.map { it.title })
        says("is there golf on", "don't see any golf")
    }

    @Test fun followsUp() {
        ask("is there a game on"); assertEquals("espn", (ask("the first one").auto as? Brain.Act.Watch)?.channelId)
    }

    @Test fun controls() {
        assertEquals("dark", (ask("dark mode").auto as Brain.Act.Mode).mode); assertEquals("light", (ask("switch to light mode").auto as Brain.Act.Mode).mode)
        assertTrue(ask("change the background").auto is Brain.Act.NextScene); assertTrue(ask("open the guide").auto is Brain.Act.Guide)
        says("what time is it", "7:42")
    }

    @Test fun admitsIt() {
        for (q in listOf("sing me a song", "asdfgh", "open the garage door")) { val a = ask(q); assertEquals("$q -> ${a.say}", null, a.auto); assertTrue(a.items.isNotEmpty()) }
    }
}
