package com.jondude.deskghost

import kotlin.math.abs
import kotlin.math.max

/** What the room sounds like, from the wake-word mic's level only. No audio is kept. */
enum class SoundEvent { NONE, STARTLE, VOICE, LAUGH, MUSIC }

/**
 * Fed the RMS level of each 100 ms mic block. Tracks a slow background level and reports:
 *  - STARTLE: a sudden bang well above the background,
 *  - VOICE: someone talking nearby (moderate, choppy level for ~1 s),
 *  - LAUGH: rapid loud bursts (several sharp peaks within ~1.5 s, louder than talk),
 *  - MUSIC: steady sound above the background for ~4 s.
 */
class SoundSense {
    /** Grows with each recent startle so repeats stop being scary; fades back over ~10 minutes. */
    var habituation = 1.0; private set
    /** Blocks (100 ms) since anything louder than the room's background. Used to tell an empty office. */
    var quietBlocks = 0; private set
    val roomEmpty get() = quietBlocks > 20 * 60 * 10 // 20 minutes
    var background = 200.0; private set
    private var loudRun = 0
    private var choppy = 0
    private var last = 0.0
    private var cooldown = 0
    private val peaks = ArrayDeque<Int>()
    private var n = 0

    fun feed(rms: Double): SoundEvent {
        n++
        val prev = last
        last = rms
        // The background follows quiet stretches quickly and loud ones slowly.
        background += (rms - background) * (if (rms < background) 0.05 else 0.002)
        background = max(background, 50.0)
        if (cooldown > 0) cooldown--
        habituation = 1.0 + (habituation - 1.0) * 0.9998 // ~10 min to settle back
        if (rms > background * 2.5 && rms > 600) quietBlocks = 0 else quietBlocks++

        if (rms > background * 6 * habituation && rms > 3000 * habituation && rms > prev * 3) {
            habituation = (habituation * 1.5).coerceAtMost(6.0)
            loudRun = 0; choppy = 0; cooldown = 20
            return SoundEvent.STARTLE
        }
        // A peak: a sharp rise to well above talking level.
        if (rms > background * 4 && rms > prev * 1.8) { peaks.addLast(n) }
        while (peaks.isNotEmpty() && n - peaks.first() > 15) peaks.removeFirst()
        if (cooldown == 0 && peaks.size >= 4) { peaks.clear(); cooldown = 30; return SoundEvent.LAUGH }
        if (rms > background * 2) {
            loudRun++
            if (abs(rms - prev) > background) choppy++
        } else {
            loudRun = 0; choppy = 0
        }
        if (cooldown > 0) return SoundEvent.NONE
        if (loudRun >= 40) { cooldown = 30; loudRun = 0; choppy = 0; return SoundEvent.MUSIC }
        if (loudRun >= 10 && choppy >= 4) { cooldown = 40; return SoundEvent.VOICE }
        return SoundEvent.NONE
    }
}
