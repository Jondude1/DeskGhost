package com.jondude.deskghost

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime

/** Where DeskGhost is in its day. Weekdays it wakes at 8:05 and winds down at 4:58; otherwise it sleeps. */
enum class DayPhase { ASLEEP, WAKING, AWAKE, WINDING_DOWN }

object DayArc {
    val WAKE: LocalTime = LocalTime.of(8, 5)
    val WIND_DOWN: LocalTime = LocalTime.of(16, 58)
    val SLEEP: LocalTime = LocalTime.of(17, 0)
    /** How long the morning stretch lasts. */
    const val WAKING_SECONDS = 60L

    fun isWorkday(d: DayOfWeek) = d != DayOfWeek.SATURDAY && d != DayOfWeek.SUNDAY

    fun phase(now: LocalDateTime): DayPhase {
        if (!isWorkday(now.dayOfWeek)) return DayPhase.ASLEEP
        val t = now.toLocalTime()
        return when {
            t.isBefore(WAKE) -> DayPhase.ASLEEP
            t.isBefore(WAKE.plusSeconds(WAKING_SECONDS)) -> DayPhase.WAKING
            t.isBefore(WIND_DOWN) -> DayPhase.AWAKE
            t.isBefore(SLEEP) -> DayPhase.WINDING_DOWN
            else -> DayPhase.ASLEEP
        }
    }

    /** The minute before waking: it stirs in its sleep. */
    fun stirring(now: LocalDateTime): Boolean = isWorkday(now.dayOfWeek) &&
        !now.toLocalTime().isBefore(WAKE.minusMinutes(1)) && now.toLocalTime().isBefore(WAKE)

    /** The office can wake it early: from 7:30 on a workday, the first real sounds of the morning. */
    fun earlyWakeWindow(now: LocalDateTime): Boolean = isWorkday(now.dayOfWeek) &&
        !now.toLocalTime().isBefore(LocalTime.of(7, 30)) && now.toLocalTime().isBefore(WAKE)

    /** Five minutes before winding down, the yawns start. */
    fun yawny(now: LocalDateTime): Boolean = isWorkday(now.dayOfWeek) &&
        !now.toLocalTime().isBefore(WIND_DOWN.minusMinutes(5)) && now.toLocalTime().isBefore(SLEEP)

    /**
     * Energy through the day, 0 … 1: perky after waking, brightest late morning, a dip after lunch,
     * droopiest around 3pm, a small second wind, then fading toward the end of the day.
     */
    fun energy(now: LocalDateTime): Float {
        val m = now.hour * 60 + now.minute
        val pts = listOf(485 to 0.8f, 540 to 0.95f, 690 to 1f, 750 to 0.85f, 810 to 0.75f, 900 to 0.55f, 945 to 0.7f, 990 to 0.6f, 1018 to 0.45f)
        if (m <= pts.first().first) return pts.first().second
        if (m >= pts.last().first) return pts.last().second
        for (i in 0 until pts.size - 1) {
            val (a, va) = pts[i]; val (b, vb) = pts[i + 1]
            if (m in a..b) return va + (vb - va) * (m - a).toFloat() / (b - a)
        }
        return 0.8f
    }

    /** True once per workday, during waking hours, when the morning card hasn't been shown yet. */
    fun morningCardDue(now: LocalDateTime, lastShownDate: String): Boolean {
        val p = phase(now)
        return (p == DayPhase.WAKING || p == DayPhase.AWAKE) && lastShownDate != now.toLocalDate().toString() &&
            now.toLocalTime().isBefore(LocalTime.of(11, 0))
    }
}
