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
    private val brain = Brain { t0 }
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
