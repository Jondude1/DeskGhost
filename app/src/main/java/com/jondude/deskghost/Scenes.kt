package com.jondude.deskghost

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan
import kotlin.random.Random

/** The hologram screensavers. */
enum class Scene { ORBIT_CLOCK, WEATHER, GLOBE, SKY, NETWORK, COUNTDOWN, AMBIENT }

/** What the picker knows about right now. */
data class SceneContext(
    val now: LocalDateTime,
    val weatherWords: String?,
    val anySystemDown: Boolean,
    val roomLively: Boolean,
)

/**
 * Picks one scene per screensaver session: never the one it just showed (or the one before),
 * and weighted toward what's actually worth looking at right now.
 */
object ScenePicker {
    fun weights(c: SceneContext): Map<Scene, Double> {
        val h = c.now.hour; val m = c.now.monthValue; val d = c.now.dayOfMonth
        val wet = c.weatherWords?.let { Regex("snow|rain|drizzle|storm|sleet|shower|fog", RegexOption.IGNORE_CASE).containsMatchIn(it) } == true
        val darkSoon = (m >= 10 || m <= 2) && h >= 15
        return mapOf(
            Scene.ORBIT_CLOCK to (if (h >= 15) 1.6 else 1.1),                                 // the 4:58 countdown matters late in the day
            Scene.WEATHER to (if (wet) 3.0 else 1.0),                                        // worth a look when something's falling
            Scene.GLOBE to 1.0,
            Scene.SKY to (if (darkSoon) 2.2 else 0.5),                                       // winter afternoons: tonight's sky is close
            Scene.NETWORK to (if (c.anySystemDown) 5.0 else 0.8),                            // a problem is the most useful thing to show
            Scene.COUNTDOWN to (if (m == 12 && d <= 25) 2.4 else if (c.now.dayOfWeek.value == 5) 1.6 else 0.6),
            Scene.AMBIENT to (if (c.roomLively) 1.8 else 0.8),                               // reacts to the room, best when it's alive
        )
    }

    fun pick(c: SceneContext, recent: List<Scene>, rnd: Random = Random.Default): Scene {
        val w = weights(c).filterKeys { it !in recent.takeLast(2) }.ifEmpty { weights(c).filterKeys { it != recent.lastOrNull() } }
        var r = rnd.nextDouble() * w.values.sum()
        for ((k, v) in w) { if (r < v) return k; r -= v }
        return w.keys.last()
    }
}

/** A little astronomy for the sky and globe scenes. Good to a degree or so, which is plenty here. */
object Sky {
    const val LAT = HOME_LAT
    const val LON = HOME_LON

    /** Bright stars: name, right ascension (hours), declination (degrees), magnitude. */
    val STARS = listOf(
        Star("Betelgeuse", 5.919, 7.41, 0.5), Star("Rigel", 5.242, -8.20, 0.1), Star("Bellatrix", 5.419, 6.35, 1.6),
        Star("Saiph", 5.796, -9.67, 2.1), Star("Alnitak", 5.679, -1.94, 1.8), Star("Alnilam", 5.604, -1.20, 1.7), Star("Mintaka", 5.533, -0.30, 2.2),
        Star("Dubhe", 11.062, 61.75, 1.8), Star("Merak", 11.031, 56.38, 2.4), Star("Phecda", 11.897, 53.69, 2.4), Star("Megrez", 12.257, 57.03, 3.3),
        Star("Alioth", 12.900, 55.96, 1.8), Star("Mizar", 13.399, 54.93, 2.2), Star("Alkaid", 13.792, 49.31, 1.9),
        Star("Caph", 0.153, 59.15, 2.3), Star("Schedar", 0.675, 56.54, 2.2), Star("Gamma Cas", 0.945, 60.72, 2.4), Star("Ruchbah", 1.430, 60.24, 2.7), Star("Segin", 1.907, 63.67, 3.4),
        Star("Deneb", 20.690, 45.28, 1.3), Star("Sadr", 20.370, 40.26, 2.2), Star("Gienah", 20.770, 33.97, 2.5), Star("Delta Cyg", 19.750, 45.13, 2.9), Star("Albireo", 19.512, 27.96, 3.1),
        Star("Vega", 18.616, 38.78, 0.0), Star("Altair", 19.846, 8.87, 0.8),
        Star("Aldebaran", 4.599, 16.51, 0.9), Star("Elnath", 5.438, 28.61, 1.7), Star("Pleiades", 3.791, 24.11, 2.9),
        Star("Castor", 7.577, 31.89, 1.6), Star("Pollux", 7.755, 28.03, 1.1), Star("Sirius", 6.752, -16.72, -1.5), Star("Procyon", 7.655, 5.22, 0.4),
        Star("Capella", 5.278, 46.00, 0.1), Star("Mirfak", 3.405, 49.86, 1.8), Star("Algol", 3.136, 40.96, 2.1),
        Star("Regulus", 10.140, 11.97, 1.4), Star("Denebola", 11.818, 14.57, 2.1), Star("Algieba", 10.333, 19.84, 2.0),
        Star("Polaris", 2.530, 89.26, 2.0), Star("Alpheratz", 0.140, 29.09, 2.1), Star("Scheat", 23.063, 28.08, 2.4), Star("Markab", 23.079, 15.21, 2.5), Star("Algenib", 0.220, 15.18, 2.8),
        Star("Arcturus", 14.261, 19.18, -0.1), Star("Spica", 13.420, -11.16, 1.0), Star("Antares", 16.490, -26.43, 1.0),
    )

    /** Constellation lines as pairs of star names. */
    val LINES = mapOf(
        "Orion" to listOf("Betelgeuse" to "Bellatrix", "Betelgeuse" to "Alnitak", "Bellatrix" to "Mintaka", "Alnitak" to "Alnilam", "Alnilam" to "Mintaka", "Alnitak" to "Saiph", "Mintaka" to "Rigel"),
        "Big Dipper" to listOf("Dubhe" to "Merak", "Merak" to "Phecda", "Phecda" to "Megrez", "Megrez" to "Dubhe", "Megrez" to "Alioth", "Alioth" to "Mizar", "Mizar" to "Alkaid"),
        "Cassiopeia" to listOf("Caph" to "Schedar", "Schedar" to "Gamma Cas", "Gamma Cas" to "Ruchbah", "Ruchbah" to "Segin"),
        "Cygnus" to listOf("Deneb" to "Sadr", "Sadr" to "Albireo", "Gienah" to "Sadr", "Sadr" to "Delta Cyg"),
        "Gemini" to listOf("Castor" to "Pollux"),
        "Taurus" to listOf("Aldebaran" to "Elnath", "Aldebaran" to "Pleiades"),
        "Pegasus" to listOf("Alpheratz" to "Scheat", "Scheat" to "Markab", "Markab" to "Algenib", "Algenib" to "Alpheratz"),
        "Leo" to listOf("Regulus" to "Algieba", "Algieba" to "Denebola", "Denebola" to "Regulus"),
        "Summer Triangle" to listOf("Vega" to "Deneb", "Deneb" to "Altair", "Altair" to "Vega"),
    )

    data class Star(val name: String, val raH: Double, val dec: Double, val mag: Double)

    private fun rad(d: Double) = d * PI / 180
    private fun deg(r: Double) = r * 180 / PI

    fun daysSinceJ2000(utc: ZonedDateTime): Double =
        ChronoUnit.MILLIS.between(ZonedDateTime.of(2000, 1, 1, 12, 0, 0, 0, ZoneOffset.UTC), utc) / 86_400_000.0

    /** Altitude and azimuth (degrees; azimuth from north, clockwise) of a star at [utc]. */
    fun altAz(raH: Double, dec: Double, utc: ZonedDateTime): Pair<Double, Double> {
        val d = daysSinceJ2000(utc)
        val gmst = ((18.697374558 + 24.06570982441908 * d) % 24 + 24) % 24
        val lst = gmst + LON / 15
        val ha = rad((lst - raH) * 15)
        val phi = rad(LAT); val dl = rad(dec)
        val alt = asin(sin(phi) * sin(dl) + cos(phi) * cos(dl) * cos(ha))
        val az = atan2(-sin(ha), tan(dl) * cos(phi) - sin(phi) * cos(ha))
        return deg(alt) to ((deg(az) + 360) % 360)
    }

    /** 0 = new, 0.5 = full, back to 1. */
    fun moonPhase(utc: ZonedDateTime): Double {
        val ref = ZonedDateTime.of(2000, 1, 6, 18, 14, 0, 0, ZoneOffset.UTC)
        val days = ChronoUnit.MINUTES.between(ref, utc) / 1440.0
        return ((days % 29.530588) / 29.530588 + 1) % 1
    }

    fun moonName(p: Double) = when {
        p < 0.03 || p > 0.97 -> "New moon"; p < 0.22 -> "Waxing crescent"; p < 0.28 -> "First quarter"; p < 0.47 -> "Waxing gibbous"
        p < 0.53 -> "Full moon"; p < 0.72 -> "Waning gibbous"; p < 0.78 -> "Last quarter"; else -> "Waning crescent"
    }

    /** Local sunset at home on [date] (NOAA's simple sunrise equation). */
    fun sunset(date: LocalDate, zone: ZoneId = ZoneId.of("America/New_York")): LocalDateTime {
        val n = date.dayOfYear
        val g = 2 * PI / 365 * (n - 1)
        val eqt = 229.18 * (0.000075 + 0.001868 * cos(g) - 0.032077 * sin(g) - 0.014615 * cos(2 * g) - 0.040849 * sin(2 * g))
        val decl = 0.006918 - 0.399912 * cos(g) + 0.070257 * sin(g) - 0.006758 * cos(2 * g) + 0.000907 * sin(2 * g) - 0.002697 * cos(3 * g) + 0.00148 * sin(3 * g)
        val ha = acos(cos(rad(90.833)) / (cos(rad(LAT)) * cos(decl)) - tan(rad(LAT)) * tan(decl))
        val utcMin = 720 - 4 * (LON - deg(ha)) - eqt
        return ZonedDateTime.of(date.atStartOfDay(), ZoneOffset.UTC).plusSeconds((utcMin * 60).toLong()).withZoneSameInstant(zone).toLocalDateTime()
    }

    /** The sun's position (lat, lon) right now, for the globe's day/night line. */
    fun subsolar(utc: ZonedDateTime): Pair<Double, Double> {
        val decl = 23.44 * sin(2 * PI * (284 + utc.dayOfYear) / 365.0)
        val hours = utc.hour + utc.minute / 60.0
        val lon = ((12 - hours) * 15 + 540) % 360 - 180
        return decl to lon
    }

    /** Coarse continent outlines (lat, lon) for the wireframe globe. */
    val COASTS: List<List<Pair<Double, Double>>> = listOf(
        listOf(71.0 to -156.0, 70.0 to -130.0, 69.0 to -105.0, 73.0 to -85.0, 62.0 to -75.0, 58.0 to -62.0, 47.0 to -53.0, 45.0 to -62.0, 41.0 to -70.0, 35.0 to -76.0, 30.0 to -81.0, 25.0 to -80.0, 30.0 to -84.0, 29.0 to -90.0, 27.0 to -97.0, 21.0 to -97.0, 18.0 to -94.0, 20.0 to -87.0, 15.0 to -88.0, 9.0 to -79.0, 8.0 to -83.0, 15.0 to -92.0, 20.0 to -105.0, 23.0 to -110.0, 32.0 to -117.0, 40.0 to -124.0, 48.0 to -125.0, 55.0 to -132.0, 60.0 to -140.0, 58.0 to -153.0, 65.0 to -168.0, 71.0 to -156.0),
        listOf(12.0 to -72.0, 10.0 to -62.0, 5.0 to -52.0, -5.0 to -35.0, -13.0 to -38.0, -23.0 to -42.0, -33.0 to -52.0, -39.0 to -58.0, -42.0 to -64.0, -52.0 to -68.0, -55.0 to -70.0, -50.0 to -75.0, -40.0 to -73.0, -30.0 to -71.0, -18.0 to -70.0, -14.0 to -76.0, -5.0 to -81.0, 1.0 to -80.0, 8.0 to -77.0, 12.0 to -72.0),
        listOf(35.0 to -6.0, 37.0 to 10.0, 32.0 to 22.0, 31.0 to 32.0, 22.0 to 37.0, 12.0 to 43.0, 11.0 to 51.0, -2.0 to 41.0, -10.0 to 40.0, -15.0 to 40.0, -25.0 to 35.0, -34.0 to 26.0, -35.0 to 19.0, -29.0 to 16.0, -17.0 to 12.0, -6.0 to 12.0, 4.0 to 9.0, 5.0 to -4.0, 5.0 to -9.0, 10.0 to -15.0, 15.0 to -17.0, 21.0 to -17.0, 28.0 to -13.0, 35.0 to -6.0),
        listOf(36.0 to -9.0, 43.0 to -9.0, 48.0 to -5.0, 51.0 to 2.0, 54.0 to 9.0, 57.0 to 10.0, 59.0 to 5.0, 63.0 to 9.0, 70.0 to 25.0, 69.0 to 40.0, 73.0 to 55.0, 73.0 to 80.0, 77.0 to 105.0, 72.0 to 130.0, 70.0 to 160.0, 66.0 to 179.0, 60.0 to 163.0, 55.0 to 155.0, 52.0 to 141.0, 43.0 to 135.0, 38.0 to 122.0, 30.0 to 122.0, 22.0 to 114.0, 20.0 to 107.0, 10.0 to 106.0, 1.0 to 104.0, 8.0 to 98.0, 16.0 to 97.0, 22.0 to 91.0, 15.0 to 80.0, 8.0 to 77.0, 20.0 to 72.0, 25.0 to 67.0, 25.0 to 57.0, 22.0 to 59.0, 13.0 to 45.0, 20.0 to 40.0, 28.0 to 34.0, 31.0 to 32.0, 36.0 to 36.0, 37.0 to 27.0, 40.0 to 26.0, 38.0 to 23.0, 40.0 to 19.0, 45.0 to 13.0, 38.0 to 16.0, 44.0 to 8.0, 43.0 to 3.0, 40.0 to 0.0, 36.0 to -6.0, 36.0 to -9.0),
        listOf(-11.0 to 131.0, -12.0 to 137.0, -11.0 to 142.0, -18.0 to 146.0, -28.0 to 153.0, -38.0 to 148.0, -38.0 to 140.0, -32.0 to 133.0, -34.0 to 123.0, -31.0 to 115.0, -22.0 to 114.0, -14.0 to 127.0, -11.0 to 131.0),
        listOf(60.0 to -44.0, 66.0 to -36.0, 70.0 to -22.0, 81.0 to -15.0, 83.0 to -35.0, 78.0 to -72.0, 76.0 to -68.0, 70.0 to -54.0, 64.0 to -52.0, 60.0 to -44.0),
        listOf(50.0 to -5.0, 51.0 to 1.0, 53.0 to 0.0, 56.0 to -2.0, 58.0 to -3.0, 58.0 to -6.0, 55.0 to -5.0, 53.0 to -4.0, 51.0 to -5.0, 50.0 to -5.0),
    )
}

/** What the countdown scene counts toward. */
object Countdown {
    data class Target(val name: String, val at: LocalDateTime, val tree: Boolean)

    fun next(now: LocalDateTime): Target {
        val y = now.year
        val xmas = LocalDateTime.of(y, 12, 25, 0, 0)
        if (now.monthValue == 12 && now.isBefore(xmas)) return Target("Christmas", xmas, true)
        if (now.monthValue == 12) return Target("New Year", LocalDateTime.of(y + 1, 1, 1, 0, 0), false)
        // Otherwise the weekend: Friday at the end of the workday.
        var d = now.toLocalDate()
        while (d.dayOfWeek.value != 5) d = d.plusDays(1)
        var at = d.atTime(16, 58)
        if (!at.isAfter(now)) at = at.plusDays(7)
        return Target("the weekend", at, false)
    }

    fun words(now: LocalDateTime, at: LocalDateTime): String {
        val mins = ChronoUnit.MINUTES.between(now, at).coerceAtLeast(0)
        val d = mins / 1440; val h = (mins % 1440) / 60; val m = mins % 60
        return when {
            d >= 2 -> "$d days"
            d == 1L -> "1 day, $h hr"
            h >= 1 -> "$h hr $m min"
            else -> "$m min"
        }
    }
}
