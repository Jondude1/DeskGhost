package com.jondude.deskghost

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.animation.LinearInterpolator
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import kotlin.math.hypot
import kotlin.random.Random

/** Things it does on its own, unasked. */
enum class MomentKind { RESEARCH, JOKE, DRAWING, CHECKIN, REMARK }

/** What a moment shows: a card, maybe a picture URL or a line drawing, maybe a trick to go with it. */
data class Moment(
    val kind: MomentKind, val title: String, val body: String,
    val imageUrl: String? = null, val art: List<FloatArray>? = null, val trick: Trick = Trick.NONE,
)

/**
 * When to do something unasked, and what. Random gaps of 20–55 minutes, a daily cap, never the same
 * kind twice in a row, at most two check-in questions a day. Pure logic, so it can be tested.
 */
class MomentPlanner(private val rnd: Random = Random.Default) {
    var nextAt = 0L; private set
    var today = ""; private set
    var countToday = 0; private set
    var checkinsToday = 0; private set
    var last: MomentKind? = null; private set

    fun schedule(now: Long) { nextAt = now + (20 + rnd.nextInt(36)) * 60_000L }
    /** Nothing for at least [minMin]–[maxMin] minutes (after arriving, or a conversation). */
    fun holdOff(now: Long, minMin: Int, maxMin: Int) {
        nextAt = maxOf(nextAt, now + (minMin + rnd.nextInt(maxMin - minMin + 1)) * 60_000L)
    }

    fun due(now: Long, day: String): Boolean {
        if (day != today) { today = day; countToday = 0; checkinsToday = 0 }
        if (nextAt == 0L) { holdOff(now, 12, 25); return false }
        return now >= nextAt && countToday < DAILY_CAP
    }

    fun pick(canAsk: Boolean): MomentKind {
        val w = mutableMapOf(
            MomentKind.RESEARCH to 26, MomentKind.JOKE to 20, MomentKind.DRAWING to 20,
            MomentKind.CHECKIN to if (canAsk && checkinsToday < 2) 14 else 0, MomentKind.REMARK to 20,
        )
        last?.let { w[it] = 0 }
        var r = rnd.nextInt(w.values.sum())
        for ((k, v) in w) { if (r < v) return k; r -= v }
        return MomentKind.REMARK
    }

    fun did(kind: MomentKind, now: Long) {
        last = kind; countToday++
        if (kind == MomentKind.CHECKIN) checkinsToday++
        schedule(now)
    }

    companion object { const val DAILY_CAP = 12 }
}

object Moments {
    val CHECKINS = listOf(
        "How's the day going?", "What are you working on right now?", "Done anything fun today?",
        "How's your energy? Need a break?", "What's the best thing that's happened today?",
        "Got any plans tonight?", "What are you listening to lately?", "Is it a good day or a long day?",
    )

    /** Little things it notices with its own senses, no network needed. Null if nothing fits right now. */
    fun remark(hereMinutes: Long, dow: DayOfWeek, hour: Int, energy: Float, weatherNow: String?, weatherBefore: String?, rnd: Random = Random.Default): Moment? {
        val c = mutableListOf<Moment>()
        if (hereMinutes >= 120) c += Moment(MomentKind.REMARK, "Two hours straight", "You've been at it a while. Stretch with me?", trick = Trick.STRETCH)
        if (dow == DayOfWeek.FRIDAY && hour >= 13) c += Moment(MomentKind.REMARK, "It's Friday", "Friday afternoon. We're almost there.", trick = Trick.DANCE)
        if (dow == DayOfWeek.MONDAY && hour < 11) c += Moment(MomentKind.REMARK, "New week", "Monday again. I'm glad you're here.", trick = Trick.BOUNCE)
        if (hour in 14..15 && energy < 0.7f) c += Moment(MomentKind.REMARK, "Afternoon slump", "The three o'clock slump is real. I'm feeling it too.", trick = Trick.YAWN)
        val wet = Regex("snow|rain|drizzle|storm|sleet|shower")
        if (weatherNow != null && wet.containsMatchIn(weatherNow) && (weatherBefore == null || !wet.containsMatchIn(weatherBefore)))
            c += Moment(MomentKind.REMARK, "Look outside", "Looks like it's started ${weatherNow.lowercase()} out there.", trick = Trick.LOOK_AROUND)
        if (hour == 11 || hour == 12) c += Moment(MomentKind.REMARK, "Lunch?", "Is it lunch yet? I'd eat if I could.", trick = Trick.LOOK_AROUND)
        c += Moment(MomentKind.REMARK, "Just checking", "Making sure you're still there. Okay, good.", trick = Trick.NOD)
        c += Moment(MomentKind.REMARK, "Nice view", "This shelf has a great view, you know.", trick = Trick.LOOK_AROUND)
        // Prefer something that actually fits the moment over the fillers.
        val fitting = c.dropLast(2)
        return if (fitting.isNotEmpty() && rnd.nextFloat() < 0.8f) fitting.random(rnd) else c.random(rnd)
    }

    /** The JSON object inside a model's reply (it may wrap it in prose or code fences). */
    fun jsonIn(text: String): JSONObject? {
        val a = text.indexOf('{'); val b = text.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        return try { JSONObject(text.substring(a, b + 1)) } catch (_: Exception) { null }
    }

    /** Strokes on a 0–100 canvas as [[x,y],…] lists, cleaned up. Null if it isn't a usable drawing. */
    fun strokes(arr: JSONArray?): List<FloatArray>? {
        if (arr == null) return null
        val out = ArrayList<FloatArray>()
        for (i in 0 until minOf(arr.length(), 60)) {
            val s = arr.optJSONArray(i) ?: continue
            val pts = ArrayList<Float>()
            for (j in 0 until minOf(s.length(), 120)) {
                val p = s.optJSONArray(j) ?: continue
                if (p.length() < 2) continue
                pts += p.optDouble(0, Double.NaN).toFloat().coerceIn(0f, 100f)
                pts += p.optDouble(1, Double.NaN).toFloat().coerceIn(0f, 100f)
            }
            if (pts.size >= 4 && pts.none { it.isNaN() }) out += pts.toFloatArray()
        }
        return if (out.size >= 2 && out.sumOf { it.size / 2 } >= 8) out else null
    }
}

/** A line drawing that draws itself, stroke by stroke, in glowing cyan. */
class StrokeDrawable(private val strokes: List<FloatArray>, durationMs: Long = 4500) : Drawable() {
    private var progress = 0f
    private val total = strokes.sumOf { s -> (0 until s.size / 2 - 1).sumOf { i -> hypot(s[2 * i + 2] - s[2 * i], s[2 * i + 3] - s[2 * i + 1]).toDouble() } }.toFloat()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = 0xFF78E6FF.toInt()
    }
    private val glow = Paint(line).apply { color = 0x3378E6FF }
    private val path = Path()
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = durationMs; interpolator = LinearInterpolator()
        addUpdateListener { progress = it.animatedValue as Float; invalidateSelf() }
    }

    fun start() = anim.start()

    override fun draw(c: Canvas) {
        val b = bounds
        val size = minOf(b.width(), b.height()).toFloat()
        val s = size / 100f
        val ox = b.left + (b.width() - size) / 2; val oy = b.top + (b.height() - size) / 2
        line.strokeWidth = size * 0.012f + 2; glow.strokeWidth = line.strokeWidth * 4
        var budget = total * progress
        path.reset()
        for (st in strokes) {
            if (budget <= 0f) break
            path.moveTo(ox + st[0] * s, oy + st[1] * s)
            for (i in 0 until st.size / 2 - 1) {
                val x0 = st[2 * i]; val y0 = st[2 * i + 1]; val x1 = st[2 * i + 2]; val y1 = st[2 * i + 3]
                val seg = hypot(x1 - x0, y1 - y0)
                if (budget >= seg) { path.lineTo(ox + x1 * s, oy + y1 * s); budget -= seg }
                else { val f = if (seg == 0f) 1f else budget / seg; path.lineTo(ox + (x0 + (x1 - x0) * f) * s, oy + (y0 + (y1 - y0) * f) * s); budget = 0f; break }
            }
        }
        c.drawPath(path, glow); c.drawPath(path, line)
    }

    override fun getIntrinsicWidth() = -1
    override fun getIntrinsicHeight() = -1
    override fun setAlpha(a: Int) { line.alpha = a }
    override fun setColorFilter(cf: ColorFilter?) { line.colorFilter = cf }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
