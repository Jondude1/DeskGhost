package com.jondude.deskghost

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Eyelid moods, the RoboEyes vocabulary. */
enum class Lids { DEFAULT, TIRED, ANGRY, HAPPY }

/** Short-lived expressions and states layered over the mood. */
enum class Mood { CALM, HAPPY, STARTLED, LISTENING, THINKING, CURIOUS, SQUINT, SLEEPY, ASLEEP }

enum class Trick { NONE, WINK, SPIRAL, CROSS, LAUGH, CONFUSED, BOUNCE, LOOK_AROUND, DANCE, STRETCH, YAWN, NOD, SWEAT }

/** One eye, in unit space: the screen is 1.0 wide; sizes are fractions of the screen's short side. */
data class Eye(val dx: Float, val w: Float, val h: Float, val radius: Float, val open: Float)

/** Everything the drawing needs for one frame. */
data class FaceFrame(
    val left: Eye,
    val right: Eye,
    val lookX: Float,          // -1 … 1, where both eyes sit
    val lookY: Float,
    val tilt: Float,           // degrees
    val bob: Float,            // -1 … 1
    val tiredLid: Float,       // 0 … 1, droop from the outer top corner
    val angryLid: Float,       // 0 … 1, slant from the inner top corner
    val happyLid: Float,       // 0 … 1, cheek rising from below
    val spiral: Float,         // 0 off, else rotation in degrees
    val cross: Float,          // 0 … 1, eyes pulled together
    val sweat: Boolean,
    val zzz: Boolean,
    val glow: Float,           // 0.25 … 1 brightness of the eyes
    val mood: Mood
)

/**
 * The ghost's life. Call [tick] every frame; poke it with sound events, tricks and states.
 * Idle life: breathing, blinks (single, double, long and slow), wandering gaze that settles,
 * and every few minutes a small unprompted moment: a curious tilt, a look around, a bounce, a squint.
 * Mood drifts with the day: bright before lunch, droopier mid-afternoon, sleepy at the end.
 */
class FaceEngine(private val rnd: Random = Random.Default) {
    var phase = DayPhase.AWAKE
    /** 0 … 1 energy from the time of day; lower = droopier lids, slower life. */
    var energy = 1f
    /** LISTENING / THINKING while Jon is talking to it. */
    var busy: Mood? = null

    private var transient: Mood? = null
    private var transientUntil = 0L
    private var trick = Trick.NONE
    private var trickStart = 0L
    private var trickLen = 0L

    /** Lingering feelings, 0 … 1, that fade slowly: a noisy morning makes it jumpy, thanks make it warm. */
    var jumpy = 0f; private set
    var warmth = 0f; private set
    /** True when the room has been empty a while: it dozes, whatever the time. */
    var dozing = false
    /** The minute before 8:05: it stirs in its sleep. */
    var stirring = false
    private var lastTick = 0L
    private var vx = 0f; private var vy = 0f
    private var noticedAt = -10_000L

    private var gx = 0f; private var gy = 0f
    private var tx = 0f; private var ty = 0f
    private var nextGaze = 0L
    private var blinkStart = -1L
    private var blinkLen = 150L
    private var secondBlinkAt = -1L
    private var nextBlink = 0L
    private var nextQuirk = 0L
    private var swayUntil = 0L
    private var bounceSleep = -10_000L

    fun perform(t: Trick, now: Long) {
        trick = t; trickStart = now
        trickLen = when (t) {
            Trick.WINK -> 700; Trick.SPIRAL -> 2600; Trick.CROSS -> 2200; Trick.LAUGH -> 1200; Trick.CONFUSED -> 900
            Trick.BOUNCE -> 900; Trick.LOOK_AROUND -> 3200; Trick.DANCE -> 4000; Trick.STRETCH -> 3500
            Trick.YAWN -> 3000; Trick.NOD -> 1200; Trick.SWEAT -> 3000; Trick.NONE -> 0
        }
    }

    val performing get() = trick != Trick.NONE

    fun mood(m: Mood, now: Long, ms: Long) { transient = m; transientUntil = now + ms }

    /** Look toward a side of the room (-1 left … 1 right) for a while. */
    fun glance(x: Float, y: Float, now: Long, holdMs: Long) { tx = x; ty = y; nextGaze = now + holdMs }

    fun hear(e: SoundEvent, now: Long) {
        if (busy != null) return
        if (phase == DayPhase.ASLEEP || dozing) {
            // Asleep it only stirs; a startle just makes it shift.
            if (e == SoundEvent.STARTLE) { bounceSleep = now }
            return
        }
        when (e) {
            SoundEvent.STARTLE -> { jumpy = (jumpy + 0.35f).coerceAtMost(1f); mood(Mood.STARTLED, now, 1100); glance(0f, -0.3f, now, 1500); blink(now, 120) }
            SoundEvent.LAUGH -> { mood(Mood.HAPPY, now, 1600); blink(now, 120); secondBlinkAt = now + 280 }
            SoundEvent.VOICE -> { mood(Mood.LISTENING, now, 3000); glance(if (rnd.nextBoolean()) 0.75f else -0.75f, 0.05f, now, 3000) }
            SoundEvent.MUSIC -> { swayUntil = now + 10_000; mood(Mood.HAPPY, now, 10_000) }
            SoundEvent.NONE -> {}
        }
    }

    /** Thanked or praised: warmer for the next half hour or so. */
    fun cheer(now: Long) { warmth = 1f; mood(Mood.HAPPY, now, 2500); blink(now, 120); secondBlinkAt = now + 280 }

    /** "Atlas": a quick turn-and-widen toward Jon, a beat before listening. */
    fun notice(now: Long) { noticedAt = now; glance(0f, 0f, now, 1500); gx *= 0.3f; gy *= 0.3f }

    private fun blink(now: Long, len: Long) { blinkStart = now; blinkLen = len }

    fun tick(now: Long): FaceFrame {
        val dt = if (lastTick == 0L) 16f else (now - lastTick).coerceIn(1, 100).toFloat()
        lastTick = now
        // Feelings fade: jumpiness over ~15 min, warmth over ~30 min.
        jumpy *= Math.pow(0.5, dt / 300_000.0).toFloat()
        warmth *= Math.pow(0.5, dt / 600_000.0).toFloat()
        val asleep = (phase == DayPhase.ASLEEP || dozing) && busy == null && trick == Trick.NONE
        val life = (0.5f + energy / 2) * (1f + jumpy * 0.6f) // lazier when tired, twitchier when jumpy

        // Gaze wanders, then settles.
        if (nextGaze == 0L) nextGaze = now + 1500
        if (now >= nextGaze && !asleep) {
            if (rnd.nextFloat() < 0.45f) { tx = 0f; ty = 0f } else { tx = rnd.nextFloat() * 1.6f - 0.8f; ty = rnd.nextFloat() * 0.9f - 0.45f }
            nextGaze = now + ((1800 + rnd.nextLong(4500)) / life).toLong()
        }
        // Spring with a little overshoot, so the eyes land and settle like a body, not a slideshow.
        val stiff = 0.0045f * life; val damp = Math.pow(0.86, dt / 16.0).toFloat()
        vx = (vx + (tx - gx) * stiff * 16) * damp; vy = (vy + (ty - gy) * stiff * 16) * damp
        gx += vx * dt / 16; gy += vy * dt / 16

        // Blinks: mostly single, sometimes a double, sometimes long and slow.
        if (nextBlink == 0L) nextBlink = now + 2000
        if (now >= nextBlink && !asleep) {
            val r = rnd.nextFloat()
            blink(now, if (r < 0.12f) 600 else 150)
            if (r in 0.12f..0.27f) secondBlinkAt = now + 260
            nextBlink = now + 2200 + rnd.nextLong(4500)
        }
        if (secondBlinkAt in 1..now) { blink(now, 150); secondBlinkAt = -1 }

        // Every few minutes, a small unprompted moment.
        if (nextQuirk == 0L) nextQuirk = now + 45_000
        if (now >= nextQuirk && !asleep && busy == null && trick == Trick.NONE) {
            when (rnd.nextInt(4)) {
                0 -> mood(Mood.CURIOUS, now, 2600)
                1 -> perform(Trick.LOOK_AROUND, now)
                2 -> perform(Trick.BOUNCE, now)
                else -> mood(Mood.SQUINT, now, 1800)
            }
            nextQuirk = now + 120_000 + rnd.nextLong(180_000)
        }

        if (now > transientUntil) transient = null
        if (trick != Trick.NONE && now - trickStart > trickLen) trick = Trick.NONE

        val mood = busy ?: transient ?: when {
            dozing -> Mood.ASLEEP
            else -> when (phase) {
            DayPhase.ASLEEP -> Mood.ASLEEP
            DayPhase.WINDING_DOWN -> Mood.SLEEPY
            else -> Mood.CALM
        } }

        // Breathing: eyes swell and settle; slower when asleep.
        val breath = sin(2 * PI * now / (if (asleep) 5600.0 else 3800.0)).toFloat()
        var bob = breath * 0.4f
        var w = 0.30f; var h = 0.30f * (1f + breath * 0.03f); val radius = 0.07f
        var tilt = 0f
        var lookX = gx; var lookY = gy
        // Neutral at rest; the lids only get heavy in the real low points (late afternoon, winding down).
        var tired = ((0.62f - energy) * 1.4f).coerceIn(0f, 0.3f)
        var angry = 0f; var happy = 0f
        var openL = 1f; var openR = 1f
        var curiousSide = 0f
        var spiral = 0f; var cross = 0f; var sweat = false
        var flickX = 0f; var flickY = 0f

        when (mood) {
            Mood.ASLEEP -> { openL = 0f; openR = 0f }
            Mood.SLEEPY -> tired = 0.6f
            Mood.HAPPY -> happy = 0.7f
            Mood.STARTLED -> { w *= 1.15f; h *= 1.2f; tired = 0f }
            Mood.LISTENING -> { curiousSide = lookX; tilt = 7f * (if (lookX >= 0) 1 else -1) }
            Mood.THINKING -> { lookX = 0.55f; lookY = -0.55f; tilt = -4f }
            Mood.CURIOUS -> { tilt = 13f; curiousSide = if (lookX == 0f) 0.6f else lookX }
            Mood.SQUINT -> { angry = 0.35f; h *= 0.75f }
            Mood.CALM -> {}
        }
        if (now < swayUntil) { tilt += 9f * sin(2 * PI * now / 850.0).toFloat(); bob += 0.5f * sin(2 * PI * now / 425.0).toFloat() }

        // Asleep: a shift when something bangs, and stirring before 8:05.
        if (asleep) {
            if (now - bounceSleep < 900) bob = -0.8f * sin(PI * (now - bounceSleep) / 900.0).toFloat()
            if (stirring) { tilt = 4f * sin(2 * PI * now / 2600.0).toFloat(); val s2 = sin(2 * PI * now / 1300.0).toFloat(); if (s2 > 0.9f) { openL = 0.12f; openR = 0.12f } }
        }
        // Just noticed Jon: widen for a beat.
        if (now - noticedAt < 450) { val q = sin(PI * (now - noticedAt) / 450.0).toFloat(); w *= 1f + 0.12f * q; h *= 1f + 0.2f * q; tired = 0f }

        // Tricks override.
        val p = if (trickLen > 0) ((now - trickStart).toFloat() / trickLen).coerceIn(0f, 1f) else 0f
        when (trick) {
            Trick.WINK -> { openL = if (p in 0.15f..0.75f) 0.05f else 1f; happy = 0.5f }
            Trick.SPIRAL -> { spiral = 720f * p }
            Trick.CROSS -> { cross = sin(PI * p).toFloat().coerceAtMost(1f) * 1.2f; lookY = 0.1f }
            Trick.LAUGH -> { happy = 0.8f; flickY = 0.05f * sin(2 * PI * p * 8).toFloat() }
            Trick.CONFUSED -> { flickX = 0.05f * sin(2 * PI * p * 6).toFloat() }
            Trick.BOUNCE -> { bob = -2.2f * sin(PI * p).toFloat() }
            Trick.LOOK_AROUND -> { lookX = when { p < 0.3f -> -0.9f; p < 0.6f -> 0.9f; else -> 0f }; lookY = if (p in 0.6f..0.8f) -0.5f else 0f; curiousSide = lookX }
            Trick.DANCE -> { tilt = 14f * sin(2 * PI * p * 6).toFloat(); bob = sin(2 * PI * p * 12).toFloat(); happy = 0.6f }
            Trick.STRETCH -> { h *= 1f + 0.35f * sin(PI * p).toFloat(); w *= 1f - 0.12f * sin(PI * p).toFloat(); openL = if (p < 0.55f) 0.15f else 1f; openR = openL; tired = 0f }
            Trick.YAWN -> { tired = 0.7f; h *= 1f + 0.2f * sin(PI * p).toFloat() }
            Trick.NOD -> { lookY = 0.5f * sin(2 * PI * p * 2).toFloat() }
            Trick.SWEAT -> { sweat = true; tired = 0.2f }
            Trick.NONE -> {}
        }

        // The current blink closes both eyes.
        if (blinkStart >= 0 && now - blinkStart < blinkLen && !asleep) {
            val b = (now - blinkStart).toFloat() / blinkLen
            val c = 1f - sin(PI * b).toFloat()
            openL *= c.coerceAtLeast(0.04f); openR *= c.coerceAtLeast(0.04f)
        }

        // Curious: the eye on the side it looks toward grows.
        val growL = if (curiousSide < -0.3f) 1.25f else 1f
        val growR = if (curiousSide > 0.3f) 1.25f else 1f
        val gap = 0.08f
        val left = Eye(-(w / 2 + gap / 2) + flickX + cross * 0.11f, w, h * growL, radius, openL)
        val right = Eye((w / 2 + gap / 2) + flickX - cross * 0.11f, w, h * growR, radius, openR)

        val glow = when { asleep -> 0.22f; phase == DayPhase.WINDING_DOWN -> 0.6f; else -> 0.75f + 0.25f * energy }
        return FaceFrame(left, right, lookX + flickX, lookY + flickY, tilt, bob, tired, angry, happy, spiral, cross, sweat, asleep, glow, mood)
    }
}
