package com.jondude.deskghost

import kotlin.math.abs

/**
 * Bumps from the accelerometer: one knock on the box is a TAP, a jostle is a SHAKE.
 * Feed it the acceleration magnitude (m/s²); it settles each bump after a short window.
 */
class MotionSense {
    enum class Bump { NONE, TAP, SHAKE }
    private var base = 9.81f
    private var windowStart = 0L
    private var spikes = 0
    private var lastSpike = 0L
    private var peak = 0f
    private var quietUntil = 0L

    fun feed(mag: Float, now: Long): Bump {
        val dev = abs(mag - base)
        if (dev < SPIKE) base += (mag - base) * 0.05f // follow gravity, ignore the bumps themselves
        if (now < quietUntil) return Bump.NONE
        if (dev >= SPIKE) {
            if (windowStart == 0L) { windowStart = now; spikes = 0; peak = 0f }
            if (now - lastSpike > 80) { spikes++; lastSpike = now }
            if (dev > peak) peak = dev
        }
        if (windowStart != 0L && now - windowStart > WINDOW) {
            val b = if (spikes >= 4 || peak > 8f) Bump.SHAKE else Bump.TAP
            windowStart = 0L; quietUntil = now + 700
            return b
        }
        return Bump.NONE
    }

    companion object { const val SPIKE = 1.2f; const val WINDOW = 600L }
}

/**
 * Office lights from the light sensor. Learns how bright the room normally reads, and calls it
 * DARK when the reading falls far below that for a while, LIGHT when it comes back.
 * Stays out of it entirely if the sensor never sees meaningful light.
 */
class LightSense {
    enum class Change { NONE, DARK, LIGHT }
    var dayLevel = 0f; private set
    var dark = false; private set
    private var lowSince = 0L
    private var highSince = 0L

    fun feed(lux: Float, now: Long): Change {
        if (!dark) dayLevel = if (dayLevel == 0f) lux else dayLevel + (lux - dayLevel) * 0.01f
        if (dayLevel < MIN_DAY) return Change.NONE
        if (!dark) {
            if (lux < maxOf(1f, dayLevel * 0.25f)) {
                if (lowSince == 0L) lowSince = now
                if (now - lowSince >= DARK_MS) { dark = true; highSince = 0L; return Change.DARK }
            } else lowSince = 0L
        } else {
            if (lux > dayLevel * 0.5f) {
                if (highSince == 0L) highSince = now
                if (now - highSince >= 3_000) { dark = false; lowSince = 0L; return Change.LIGHT }
            } else highSince = 0L
        }
        return Change.NONE
    }

    companion object { const val MIN_DAY = 4f; const val DARK_MS = 45_000L }
}
