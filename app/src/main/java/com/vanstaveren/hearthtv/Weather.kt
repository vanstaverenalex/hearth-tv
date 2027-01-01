package com.vanstaveren.hearthtv

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.roundToInt

data class WeatherNow(
    val temp: Int,
    val high: Int,
    val low: Int,
    val code: Int,
    val isDay: Boolean,
    val sunriseMs: Long?,
    val sunsetMs: Long?,
    /** Today first. */
    val days: List<Day> = emptyList(),
) {
    data class Day(val name: String, val high: Int, val low: Int, val code: Int, val rainChance: Int, val snowInches: Double)
}

/** Free weather from Open-Meteo, no account or key needed. */
object Weather {
    // Kalamazoo, MI. Change these two numbers to move the forecast.
    const val LAT = 42.29
    const val LON = -85.59

    fun fetch(): WeatherNow? = try {
        val url = URL(
            "https://api.open-meteo.com/v1/forecast?latitude=$LAT&longitude=$LON" +
                "&current=temperature_2m,weather_code,is_day" +
                "&daily=temperature_2m_max,temperature_2m_min,sunrise,sunset,weather_code,precipitation_probability_max,snowfall_sum" +
                "&temperature_unit=fahrenheit&precipitation_unit=inch&timezone=auto&forecast_days=7"
        )
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("User-Agent", "HearthTV/1.0")
        }
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        val json = JSONObject(body)
        val current = json.getJSONObject("current")
        val daily = json.getJSONObject("daily")
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US)
        fun parse(key: String): Long? = try {
            fmt.parse(daily.getJSONArray(key).getString(0))?.time
        } catch (e: Exception) { null }
        WeatherNow(
            temp = current.getDouble("temperature_2m").roundToInt(),
            high = daily.getJSONArray("temperature_2m_max").getDouble(0).roundToInt(),
            low = daily.getJSONArray("temperature_2m_min").getDouble(0).roundToInt(),
            code = current.getInt("weather_code"),
            isDay = current.optInt("is_day", 1) == 1,
            sunriseMs = parse("sunrise"),
            sunsetMs = parse("sunset"),
            days = try {
                val at = daily.getJSONArray("time"); val name = SimpleDateFormat("EEEE", Locale.US); val day = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                (0 until at.length()).map { i ->
                    WeatherNow.Day(
                        name = day.parse(at.getString(i))?.let { name.format(it) } ?: "",
                        high = daily.getJSONArray("temperature_2m_max").getDouble(i).roundToInt(),
                        low = daily.getJSONArray("temperature_2m_min").getDouble(i).roundToInt(),
                        code = daily.getJSONArray("weather_code").getInt(i),
                        rainChance = daily.optJSONArray("precipitation_probability_max")?.optInt(i, 0) ?: 0,
                        snowInches = daily.optJSONArray("snowfall_sum")?.optDouble(i, 0.0) ?: 0.0,
                    )
                }
            } catch (e: Exception) { emptyList() },
        )
    } catch (e: Exception) {
        null
    }

    /** WMO weather code → words. */
    fun words(code: Int): String = when (code) {
        0 -> "Clear"
        1 -> "Mostly clear"
        2 -> "Partly cloudy"
        3 -> "Cloudy"
        45, 48 -> "Fog"
        51, 53, 55, 56, 57 -> "Drizzle"
        61, 63, 80, 81 -> "Rain"
        65, 82 -> "Heavy rain"
        66, 67 -> "Freezing rain"
        71, 73, 77, 85 -> "Snow"
        75, 86 -> "Heavy snow"
        95, 96, 99 -> "Thunderstorms"
        else -> ""
    }
}
