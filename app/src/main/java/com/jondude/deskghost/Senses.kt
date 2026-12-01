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

/**
 * Finger snaps from the mic, in 10 ms frames. A snap is a sudden, bright (high-frequency), very short burst:
 * far louder than the room for a frame or two, then gone within ~60 ms. Speech is slower and darker,
 * so it doesn't count. Reports how many snaps came in a row (1, 2 or 3) once the pattern is clear.
 */
class SnapDetector {
    private var bg = 0.0
    private var cand = -1L          // time of a burst being checked
    private var candE = 0.0
    private var lastSnap = -1L
    private var count = 0
    private var quietUntil = 0L
    private var prevE = 0.0

    /** [e] mean square of the frame, [hf] share of its energy that's high-frequency (0–1), [t] ms. Returns 0, or 1–3 snaps. */
    fun feed(e: Double, hf: Double, t: Long): Int {
        val before = prevE; prevE = e
        var out = 0
        // The count is only final once the window for another snap has passed.
        if (lastSnap >= 0 && t - lastSnap > DOUBLE_MS) { out = count; lastSnap = -1; count = 0 }

        if (cand >= 0) {
            // Is it dying away fast enough to be a snap (not a voice or a thud)?
            if (e < candE / DECAY) {
                cand = -1
                count = if (lastSnap >= 0) count + 1 else 1
                lastSnap = t; quietUntil = t + 100
                if (count >= 3) { lastSnap = -1; count = 0; quietUntil = t + 600; return 3 }
            } else if (t - cand > 70) { cand = -1; quietUntil = t + 300 } // too long to be a snap
            return out
        }
        // A snap comes out of quiet: the frame before must be far softer.
        if (t >= quietUntil && e > MIN_E && e > bg * ATTACK && e > before * 8 && hf > MIN_HF) { cand = t; candE = e; return out }
        // Follow the room's background, ignoring the bursts themselves.
        bg = if (bg == 0.0) e else bg + (e - bg) * (if (e > bg * 3) 0.002 else 0.03)
        return out
    }

    companion object {
        const val ATTACK = 14.0       // this many times louder than the room…
        const val MIN_E = 350.0 * 350 // …and at least this loud (16-bit RMS 350)
        const val MIN_HF = 0.22       // bright, not boomy (the box muffles a little)
        const val DECAY = 6.0         // and down to a sixth within 70 ms
        const val DOUBLE_MS = 650L    // the next snap within this counts toward the same group
    }
}
