package com.jondude.deskghost

import org.json.JSONObject
import kotlin.math.roundToInt

data class WeatherNow(val tempF: Int, val highF: Int, val lowF: Int, val glyph: String, val words: String, val code: Int = 0,
                      val hours: List<HourWx> = emptyList())

/** One hour of the forecast: hour of day (0-23), temperature, WMO code. */
data class HourWx(val hour: Int, val tempF: Int, val code: Int)

object Weather {
    @Volatile var latest: WeatherNow? = null; private set
    @Volatile private var fetchedAt = 0L

    /** Open-Meteo, no key. Refreshes at most every 20 minutes. Call off the main thread. */
    fun refresh(force: Boolean = false): WeatherNow? {
        if (!force && latest != null && System.currentTimeMillis() - fetchedAt < 20 * 60_000) return latest
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$HOME_LAT&longitude=$HOME_LON" +
            "&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min" +
            "&hourly=temperature_2m,weather_code&forecast_hours=12" +
            "&temperature_unit=fahrenheit&timezone=America%2FNew_York&forecast_days=2"
        val res = Net.get(url)
        if (res.code != 200) return latest
        return try { parse(res.body).also { latest = it; fetchedAt = System.currentTimeMillis() } } catch (_: Exception) { latest }
    }

    fun parse(body: String): WeatherNow {
        val o = JSONObject(body)
        val cur = o.getJSONObject("current")
        val d = o.getJSONObject("daily")
        val code = cur.getInt("weather_code")
        val (g, w) = describe(code)
        return WeatherNow(
            cur.getDouble("temperature_2m").roundToInt(),
            d.getJSONArray("temperature_2m_max").getDouble(0).roundToInt(),
            d.getJSONArray("temperature_2m_min").getDouble(0).roundToInt(),
            g, w, code, hours(o)
        )
    }

    private fun hours(o: JSONObject): List<HourWx> = try {
        val h = o.getJSONObject("hourly")
        val t = h.getJSONArray("time"); val tf = h.getJSONArray("temperature_2m"); val wc = h.getJSONArray("weather_code")
        (0 until minOf(12, t.length())).map { i -> HourWx(t.getString(i).substring(11, 13).toInt(), tf.getDouble(i).roundToInt(), wc.getInt(i)) }
    } catch (_: Exception) { emptyList() }

    /** WMO weather code → glyph and a few words. */
    fun describe(code: Int): Pair<String, String> = when (code) {
        0 -> "☀" to "clear"
        1, 2 -> "⛅" to "partly cloudy"
        3 -> "☁" to "cloudy"
        45, 48 -> "🌫" to "foggy"
        in 51..57 -> "🌦" to "drizzle"
        in 61..67, in 80..82 -> "🌧" to "rain"
        in 71..77, 85, 86 -> "❄" to "snow"
        in 95..99 -> "⛈" to "storms"
        else -> "·" to "—"
    }
}
