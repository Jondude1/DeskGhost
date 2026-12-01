package com.jondude.deskghost

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Choreographer
import android.view.View
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Hologram screensavers. One scene per session; the eyes leave the middle of the box and live inside it:
 * the core of the orbit clock, peeking from the weather house's window, watching the ISS cross the globe,
 * peering over the horizon at tonight's sky, the hub of the network, the star on the Christmas tree.
 */
class ScreensaverView(ctx: Context, private val engine: FaceEngine, private val face: FaceView) : View(ctx), Choreographer.FrameCallback {
    var scene: Scene? = null; private set
    /** 0 … 1, how loud the room is right now (smoothed by the caller). */
    @Volatile var level = 0f
    /** Fetches the systems for the network scene; called off the main thread. */
    var gatherSystems: (() -> List<Sys>)? = null

    private var start = 0L
    private var running = false
    private var nextGaze = 0L
    private var lastReact = 0L
    private var focus = 0

    // Data that background threads fill in for the scenes.
    @Volatile private var systems: List<Sys> = emptyList()
    @Volatile private var iss: DoubleArray? = null      // lat, lon, alt km, speed km/h
    private val issTrail = ArrayList<DoubleArray>()
    @Volatile private var session = 0

    private val cyan = Color.rgb(120, 230, 255)
    private val amber = Color.rgb(255, 180, 60)
    private val red = Color.rgb(255, 80, 80)
    private val green = Color.rgb(110, 255, 170)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD) }
    private val dash = DashPathEffect(floatArrayOf(10f, 12f), 0f)
    private val path = Path()
    private val rect = RectF()
    private val rnd = Random(7)
    private val motes = List(70) { floatArrayOf(rnd.nextFloat(), rnd.nextFloat(), 0.3f + rnd.nextFloat() * 0.7f, rnd.nextFloat()) }

    init { visibility = GONE; setBackgroundColor(Color.TRANSPARENT) }

    val active get() = scene != null

    fun start(s: Scene) {
        scene = s; start = System.currentTimeMillis(); focus = 0; nextGaze = 0
        val id = ++session
        issTrail.clear()
        alpha = 0f; visibility = VISIBLE
        animate().alpha(1f).setDuration(2500).start()
        face.avatar = avatarFor(s, 0f)
        if (!running) { running = true; Choreographer.getInstance().postFrameCallback(this) }
        // Live data for the scenes that need it, refreshed while the session lasts.
        Thread {
            while (session == id && scene == s) {
                try {
                    when (s) {
                        Scene.WEATHER -> Weather.refresh()
                        Scene.NETWORK -> gatherSystems?.invoke()?.let { systems = it }
                        Scene.GLOBE -> fetchIss()
                        else -> return@Thread
                    }
                } catch (_: Exception) {}
                Thread.sleep(when (s) { Scene.GLOBE -> 10_000L; Scene.NETWORK -> 60_000L; else -> 600_000L })
            }
        }.apply { isDaemon = true }.start()
    }

    /** Folds away (about a second) and hands the eyes back. */
    fun stop() {
        if (scene == null) return
        scene = null; session++
        face.avatar = null
        engine.glance(0f, 0f, System.currentTimeMillis(), 800)
        animate().alpha(0f).setDuration(900).withEndAction { if (scene == null) { visibility = GONE; running = false } }.start()
    }

    override fun doFrame(frameTimeNanos: Long) { if (running) { invalidate(); Choreographer.getInstance().postFrameCallback(this) } }

    private fun fetchIss() {
        val r = Net.get("https://api.wheretheiss.at/v1/satellites/25544", 6000, 4000)
        if (r.code != 200) return
        val o = JSONObject(r.body)
        val p = doubleArrayOf(o.getDouble("latitude"), o.getDouble("longitude"), o.getDouble("altitude"), o.getDouble("velocity"))
        iss = p
        post { issTrail.add(p); while (issTrail.size > 40) issTrail.removeAt(0) }
    }

    /** Where the eyes live in each scene: x, y (fractions of the screen) and their size. */
    private fun avatarFor(s: Scene, t: Float): FloatArray = when (s) {
        Scene.ORBIT_CLOCK -> floatArrayOf(0.5f, 0.5f, 0.3f)
        Scene.WEATHER -> floatArrayOf(0.27f, 0.6f, 0.17f)
        Scene.GLOBE -> floatArrayOf(0.17f, 0.74f, 0.22f)
        Scene.SKY -> floatArrayOf(0.5f, 0.9f, 0.2f)
        Scene.NETWORK -> floatArrayOf(0.5f, 0.5f, 0.2f)
        Scene.COUNTDOWN -> if (Countdown.next(LocalDateTime.now()).tree) floatArrayOf(0.3f, 0.16f, 0.12f) else floatArrayOf(0.5f, 0.5f, 0.22f)
        Scene.AMBIENT -> floatArrayOf(0.5f + 0.24f * sin(t * 0.07f), 0.5f + 0.12f * sin(t * 0.113f), 0.28f)
    }

    /** Point the eyes at (px, py) on screen, from where they sit. */
    private fun lookAt(px: Float, py: Float, W: Float, H: Float, now: Long, hold: Long = 700) {
        val a = face.avatar ?: return
        val dx = ((px - a[0] * W) / (W * 0.25f)).coerceIn(-1f, 1f)
        val dy = ((py - a[1] * H) / (H * 0.3f)).coerceIn(-1f, 1f)
        engine.glance(dx, dy, now, hold)
    }

    private fun react(now: Long, every: Long, block: () -> Unit) { if (now - lastReact > every) { lastReact = now; block() } }

    private fun c(col: Int, a: Float) = Color.argb((255 * a.coerceIn(0f, 1f)).toInt(), Color.red(col), Color.green(col), Color.blue(col))

    private fun text(cv: Canvas, s: String, x: Float, y: Float, size: Float, col: Int, a: Float = 0.9f, align: Paint.Align = Paint.Align.CENTER) {
        txt.textSize = size; txt.color = c(col, a); txt.textAlign = align; cv.drawText(s, x, y, txt)
    }

    override fun onDraw(cv: Canvas) {
        val s = scene ?: return
        val now = System.currentTimeMillis()
        val W = width.toFloat(); val H = height.toFloat()
        val t = (now - start) / 1000f
        if (s == Scene.AMBIENT) face.avatar = avatarFor(s, t)
        val gaze = now >= nextGaze
        if (gaze) nextGaze = now + 320
        when (s) {
            Scene.ORBIT_CLOCK -> orbit(cv, W, H, t, now, gaze)
            Scene.WEATHER -> weather(cv, W, H, t, now, gaze)
            Scene.GLOBE -> globe(cv, W, H, t, now, gaze)
            Scene.SKY -> sky(cv, W, H, t, now, gaze)
            Scene.NETWORK -> network(cv, W, H, t, now, gaze)
            Scene.COUNTDOWN -> countdown(cv, W, H, t, now, gaze)
            Scene.AMBIENT -> ambient(cv, W, H, t, now, gaze)
        }
    }

    // ── 1. Orbit clock: the eyes are the sun; hours, minutes and seconds are planets around them. ──
    private var lastMinute = -1
    private fun orbit(cv: Canvas, W: Float, H: Float, t: Float, now: Long, gaze: Boolean) {
        val cx = W / 2; val cy = H / 2; val m = min(W, H)
        val time = LocalDateTime.now()
        val sec = time.second + (now % 1000) / 1000f
        val min = time.minute + sec / 60f
        val hr = (time.hour % 12) + min / 60f
        val boot = (t / 2f).coerceIn(0f, 1f)
        val orbits = listOf(Triple(m * 0.42f * boot, hr / 12f, m * 0.028f), Triple(m * 0.62f * boot, min / 60f, m * 0.02f), Triple(m * 0.8f * boot, sec / 60f, m * 0.012f))
        var secX = cx; var secY = cy
        orbits.forEachIndexed { i, (r, f, size) ->
            val ry = r * 0.42f
            line.strokeWidth = 2f; line.color = c(cyan, 0.25f + 0.1f * i)
            rect.set(cx - r, cy - ry, cx + r, cy + ry); cv.drawOval(rect, line)
            // Ticks on the hour ring.
            if (i == 0) for (k in 0 until 12) {
                val a = 2 * PI * k / 12 - PI / 2
                fill.color = c(cyan, 0.5f); cv.drawCircle(cx + (r * cos(a)).toFloat(), cy + (ry * sin(a)).toFloat(), 3f, fill)
            }
            val a = 2 * PI * f - PI / 2
            val px = cx + (r * cos(a)).toFloat(); val py = cy + (ry * sin(a)).toFloat()
            // A short comet tail behind each planet.
            for (k in 1..8) {
                val b = a - k * 0.04 * (3 - i)
                fill.color = c(cyan, 0.35f * (1 - k / 9f))
                cv.drawCircle(cx + (r * cos(b)).toFloat(), cy + (ry * sin(b)).toFloat(), size * (1 - k / 10f), fill)
            }
            fill.color = c(if (i == 0) amber else cyan, 0.25f); cv.drawCircle(px, py, size * 2.2f, fill)
            fill.color = c(if (i == 0) amber else cyan, 1f); cv.drawCircle(px, py, size, fill)
            if (i == 2) { secX = px; secY = py }
        }
        text(cv, time.format(DateTimeFormatter.ofPattern("h:mm")), cx, H * 0.93f, H * 0.075f, cyan, 0.85f)
        val end = time.toLocalDate().atTime(16, 58)
        if (time.dayOfWeek.value <= 5 && time.hour >= 8 && time.isBefore(end))
            text(cv, Countdown.words(time, end) + " to 4:58", cx, H * 0.1f, H * 0.045f, cyan, 0.5f)
        if (gaze) lookAt(secX, secY, W, H, now, 500)
        // On the hour it nods along; every minute a little blink-glance.
        if (time.minute != lastMinute) { if (lastMinute >= 0 && time.minute == 0) engine.perform(Trick.NOD, now); lastMinute = time.minute }
    }

    // ── 2. Weather diorama: a little wireframe house (the eyes in its window), the sky outside, the next 12 hours. ──
    private fun weather(cv: Canvas, W: Float, H: Float, t: Float, now: Long, gaze: Boolean) {
        val w = Weather.latest
        val code = w?.code ?: 3
        val m = min(W, H)
        val hx = W * 0.27f; val s = m * 0.42f
        val base = H * 0.86f; val top = base - s * 0.75f
        val wet = code in 51..67 || code in 80..82 || code in 95..99
        val snow = code in 71..77 || code in 85..86
        // Sky first, behind the house.
        if (code <= 2) {
            val sx = W * 0.08f; val sy = H * 0.14f
            fill.color = c(amber, 0.2f); cv.drawCircle(sx, sy, m * 0.09f, fill)
            fill.color = c(amber, 0.85f); cv.drawCircle(sx, sy, m * 0.05f, fill)
            line.color = c(amber, 0.6f); line.strokeWidth = 3f
            for (k in 0 until 10) { val a = k * PI / 5 + t * 0.2; cv.drawLine(sx + (m * 0.07f * cos(a)).toFloat(), sy + (m * 0.07f * sin(a)).toFloat(), sx + (m * 0.1f * cos(a)).toFloat(), sy + (m * 0.1f * sin(a)).toFloat(), line) }
        }
        if (code >= 1) for (k in 0 until (if (code >= 3) 3 else 1)) cloud(cv, W * (0.12f + 0.15f * k) + (t * 6 % (W * 0.1f)), H * (0.14f + 0.04f * (k % 2)), m * 0.07f, code)
        if (wet || snow) {
            val n = if (code in 63..67 || code in 81..82 || code >= 95) 60 else 34
            for (i in 0 until n) {
                val x0 = ((i * 97) % 100) / 100f * W * 0.5f
                val sp = if (snow) 0.08f else 0.6f
                val y = ((i * 37 % 100) / 100f + t * sp) % 1f * (base - H * 0.18f) + H * 0.18f
                if (snow) { fill.color = c(Color.WHITE, 0.75f); cv.drawCircle(x0 + sin(t + i) * 8, y, 3.5f, fill) }
                else { line.color = c(cyan, 0.55f); line.strokeWidth = 2f; cv.drawLine(x0, y, x0 - 6, y + H * 0.04f, line) }
            }
            if (code >= 95 && (now / 150) % 40 == 0L) { fill.color = c(Color.WHITE, 0.25f); cv.drawRect(0f, 0f, W * 0.55f, H, fill) }
        }
        // The house.
        line.color = c(cyan, 0.85f); line.strokeWidth = 3f; line.pathEffect = null
        cv.drawRect(hx - s / 2, top, hx + s / 2, base, line)
        path.reset(); path.moveTo(hx - s * 0.62f, top + 2); path.lineTo(hx, top - s * 0.42f); path.lineTo(hx + s * 0.62f, top + 2); cv.drawPath(path, line)
        cv.drawRect(hx + s * 0.22f, top - s * 0.38f, hx + s * 0.34f, top - s * 0.18f, line) // chimney
        if (w != null && w.tempF < 45) for (k in 0 until 3) { // smoke when it's cold
            val p = ((t * 0.3f + k / 3f) % 1f)
            fill.color = c(cyan, 0.35f * (1 - p)); cv.drawCircle(hx + s * 0.28f + p * s * 0.2f, top - s * (0.42f + p * 0.4f), s * (0.03f + p * 0.05f), fill)
        }
        line.color = c(cyan, 0.6f)
        rect.set(hx - s * 0.32f, top + s * 0.1f, hx + s * 0.32f, top + s * 0.42f); cv.drawRoundRect(rect, 8f, 8f, line) // the window the eyes look out of
        cv.drawRect(hx + s * 0.28f, base - s * 0.26f, hx + s * 0.42f, base, line)
        if (snow) { fill.color = c(Color.WHITE, 0.6f); cv.drawRect(hx - s * 0.62f, base - 4, hx + s * 0.62f + W * 0.2f, base + 6, fill) }
        line.color = c(cyan, 0.4f); cv.drawLine(0f, base, W * 0.55f, base, line)
        face.avatar?.let { it[1] = (top + s * 0.26f) / H }

        // The forecast ring.
        val fx = W * 0.72f; val fy = H * 0.5f; val R = m * 0.36f
        line.color = c(cyan, 0.3f); cv.drawCircle(fx, fy, R, line)
        text(cv, w?.let { "${it.tempF}°" } ?: "--", fx, fy + H * 0.04f, H * 0.13f, cyan)
        text(cv, w?.words?.uppercase() ?: "LOOKING OUTSIDE…", fx, fy + H * 0.11f, H * 0.04f, cyan, 0.6f)
        if (w != null) text(cv, "H ${w.highF}°  L ${w.lowF}°", fx, fy - H * 0.11f, H * 0.035f, cyan, 0.5f)
        val hrs = w?.hours.orEmpty()
        var wettest = -1
        hrs.forEachIndexed { i, h ->
            val shown = ((t - 1f) * 4 - i).coerceIn(0f, 1f)
            val a = 2 * PI * (h.hour % 12) / 12 - PI / 2
            val x = fx + (R * cos(a)).toFloat(); val y = fy + (R * sin(a)).toFloat()
            val bad = h.code >= 51
            if (bad && wettest < 0) wettest = i
            fill.color = c(if (bad) amber else cyan, 0.9f * shown); cv.drawCircle(x, y, if (i == 0) 9f else 6f, fill)
            text(cv, "${h.tempF}°", fx + ((R + m * 0.07f) * cos(a)).toFloat(), fy + ((R + m * 0.07f) * sin(a)).toFloat() + H * 0.012f, H * 0.032f, if (bad) amber else cyan, 0.75f * shown)
        }
        if (gaze) {
            // Mostly it watches what's falling; now and then it checks the forecast (the first bad hour, if any).
            val phase = ((t / 4).toInt()) % 3
            if (phase == 2 && hrs.isNotEmpty()) {
                val h = hrs[if (wettest >= 0) wettest else 0]; val a = 2 * PI * (h.hour % 12) / 12 - PI / 2
                lookAt(fx + (R * cos(a)).toFloat(), fy + (R * sin(a)).toFloat(), W, H, now, 900)
            } else engine.glance(if (wet || snow) -0.2f + 0.3f * sin(t) else -0.6f, -0.85f, now, 900)
        }
        if (snow) react(now, 60_000) { engine.mood(Mood.HAPPY, now, 2000) }
    }

    private fun cloud(cv: Canvas, x: Float, y: Float, r: Float, code: Int) {
        line.color = c(if (code >= 61) Color.rgb(150, 170, 190) else cyan, 0.6f); line.strokeWidth = 2.5f
        rect.set(x - r, y - r * 0.5f, x, y + r * 0.5f); cv.drawArc(rect, 90f, 180f, false, line)
        rect.set(x - r * 0.6f, y - r * 0.9f, x + r * 0.6f, y + r * 0.3f); cv.drawArc(rect, 180f, 180f, false, line)
        rect.set(x, y - r * 0.5f, x + r, y + r * 0.5f); cv.drawArc(rect, 270f, 180f, false, line)
        cv.drawLine(x - r * 0.5f, y + r * 0.5f, x + r * 0.5f, y + r * 0.5f, line)
    }

    // ── 3. Wireframe globe: day and night, home, and the ISS going over. The eyes follow the station. ──
    private var cheeredIss = 0L
    private fun globe(cv: Canvas, W: Float, H: Float, t: Float, now: Long, gaze: Boolean) {
        val m = min(W, H)
        val gx = W * 0.6f; val gy = H * 0.5f; val R = m * 0.44f * (t / 1.5f).coerceIn(0.2f, 1f)
        val st = iss
        val lon0 = if (st != null) Sky.LON + angDiff(st[1], Sky.LON) * 0.5 else Sky.LON + 60 * sin(t * 0.05)
        val lat0 = 22.0
        fun proj(lat: Double, lon: Double): FloatArray? {
            val p = Math.toRadians(lat); val l = Math.toRadians(lon - lon0); val p0 = Math.toRadians(lat0)
            val vis = sin(p0) * sin(p) + cos(p0) * cos(p) * cos(l)
            if (vis < 0) return null
            return floatArrayOf(gx + (R * cos(p) * sin(l)).toFloat(), gy - (R * (cos(p0) * sin(p) - sin(p0) * cos(p) * cos(l))).toFloat())
        }
        fun poly(pts: List<Pair<Double, Double>>, col: Int, a: Float, w: Float) {
            line.color = c(col, a); line.strokeWidth = w
            var prev: FloatArray? = null
            for ((la, lo) in pts) { val q = proj(la, lo); if (q != null && prev != null) cv.drawLine(prev[0], prev[1], q[0], q[1], line); prev = q }
        }
        fill.color = c(cyan, 0.05f); cv.drawCircle(gx, gy, R, fill)
        line.color = c(cyan, 0.5f); line.strokeWidth = 2f; cv.drawCircle(gx, gy, R, line)
        for (la in -60..60 step 30) poly((0..72).map { la.toDouble() to it * 5.0 - 180 }, cyan, 0.15f, 1.5f)
        for (lo in -180 until 180 step 30) poly((0..36).map { it * 5.0 - 90 to lo.toDouble() }, cyan, 0.15f, 1.5f)
        for (coast in Sky.COASTS) poly(interp(coast), cyan, 0.85f, 2.5f)
        // Night: the terminator is the great circle 90° from the point under the sun.
        val (slat, slon) = Sky.subsolar(ZonedDateTime.now(ZoneOffset.UTC))
        val term = (0..120).map { k ->
            val a = 2 * PI * k / 120; val p1 = Math.toRadians(slat)
            val lat = Math.toDegrees(asin(cos(p1) * cos(a)))
            val lon = slon + Math.toDegrees(atan2(sin(a) * cos(p1), -sin(p1) * sin(Math.toRadians(lat))))
            lat to lon
        }
        line.pathEffect = dash; poly(term, amber, 0.55f, 2f); line.pathEffect = null
        proj(slat, slon)?.let { fill.color = c(amber, 0.8f); cv.drawCircle(it[0], it[1], 6f, fill) }
        // Home.
        val home = proj(Sky.LAT, Sky.LON)
        if (home != null) {
            val pulse = (t % 2f) / 2f
            line.color = c(green, 0.8f * (1 - pulse)); cv.drawCircle(home[0], home[1], 6f + pulse * 24f, line)
            fill.color = c(green, 1f); cv.drawCircle(home[0], home[1], 6f, fill)
            text(cv, "HOME", home[0] + 14, home[1] - 10, H * 0.03f, green, 0.8f, Paint.Align.LEFT)
        }
        // The station and its trail.
        var issXY: FloatArray? = null
        if (st != null) {
            poly(issTrail.map { it[0] to it[1] }, amber, 0.5f, 2f)
            issXY = proj(st[0], st[1])
            issXY?.let {
                fill.color = c(Color.WHITE, 0.3f); cv.drawCircle(it[0], it[1], 16f, fill)
                fill.color = c(Color.WHITE, 1f); cv.drawCircle(it[0], it[1], 6f, fill)
                text(cv, "ISS", it[0] + 14, it[1] + 6, H * 0.035f, Color.WHITE, 0.9f, Paint.Align.LEFT)
            }
            val km = haversine(st[0], st[1], Sky.LAT, Sky.LON)
            text(cv, "ISS  %.0f km up · %,.0f km/h".format(st[2], st[3]), W * 0.03f, H * 0.1f, H * 0.04f, cyan, 0.8f, Paint.Align.LEFT)
            text(cv, if (km < 2200) "PASSING NEAR YOU NOW" else "%,.0f km from Edinboro".format(km), W * 0.03f, H * 0.16f, H * 0.035f, if (km < 2200) green else cyan, 0.6f, Paint.Align.LEFT)
            if (km < 2200 && now - cheeredIss > 10 * 60_000) { cheeredIss = now; engine.cheer(now) }
        } else text(cv, "FINDING THE ISS…", W * 0.03f, H * 0.1f, H * 0.04f, cyan, 0.6f, Paint.Align.LEFT)
        if (gaze) {
            val target = issXY ?: home
            if (target != null) lookAt(target[0], target[1], W, H, now, 600) else lookAt(gx, gy, W, H, now, 600)
        }
    }

    private fun interp(pts: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        for (i in 0 until pts.size - 1) { val (a, b) = pts[i]; val (c2, d) = pts[i + 1]; for (k in 0 until 4) out += (a + (c2 - a) * k / 4) to (b + (d - b) * k / 4) }
        out += pts.last(); return out
    }

    // ── 4. Tonight's sky: the stars over Edinboro after dark, constellations drawing themselves in. ──
    private fun sky(cv: Canvas, W: Float, H: Float, t: Float, now: Long, gaze: Boolean) {
        val nowT = LocalDateTime.now()
        val sunset = Sky.sunset(nowT.toLocalDate())
        val at = if (nowT.isBefore(sunset.plusMinutes(60))) sunset.plusMinutes(90) else nowT
        val utc = at.atZone(java.time.ZoneId.of("America/New_York")).withZoneSameInstant(ZoneOffset.UTC)
        val horizon = H * 0.82f; val topY = H * 0.06f
        fun xy(alt: Double, az: Double): FloatArray {
            val d = ((az - 180 + 540) % 360) - 180   // south in the middle
            return floatArrayOf(W / 2 + (d / 180 * W / 2).toFloat(), horizon - (alt / 90 * (horizon - topY)).toFloat())
        }
        val pos = HashMap<String, FloatArray>()
        for (s in Sky.STARS) {
            val (alt, az) = Sky.altAz(s.raH, s.dec, utc)
            if (alt < 0) continue
            val p = xy(alt, az); pos[s.name] = p
            val tw = 0.75f + 0.25f * sin(t * 2.3f + s.raH.toFloat() * 7)
            val r = (5.5 - s.mag * 1.4).toFloat().coerceIn(1.5f, 8f)
            fill.color = c(Color.WHITE, 0.15f * tw); cv.drawCircle(p[0], p[1], r * 2.5f, fill)
            fill.color = c(Color.WHITE, 0.9f * tw); cv.drawCircle(p[0], p[1], r, fill)
        }
        // One constellation at a time, every seven seconds, only those fully up.
        val up = Sky.LINES.filter { (_, ls) -> ls.all { (a, b) -> a in pos && b in pos } }.keys.toList()
        var centroid: FloatArray? = null
        if (up.isNotEmpty()) {
            val idx = (t / 7).toInt() % up.size
            val name = up[idx]; val p = ((t % 7) / 2.5f).coerceIn(0f, 1f)
            val segs = Sky.LINES.getValue(name)
            line.color = c(cyan, 0.8f); line.strokeWidth = 2.5f
            var sx = 0f; var sy = 0f; var n = 0
            segs.forEachIndexed { i, (a, b) ->
                val f = (p * segs.size - i).coerceIn(0f, 1f)
                val pa = pos.getValue(a); val pb = pos.getValue(b)
                if (f > 0) cv.drawLine(pa[0], pa[1], pa[0] + (pb[0] - pa[0]) * f, pa[1] + (pb[1] - pa[1]) * f, line)
                sx += pa[0] + pb[0]; sy += pa[1] + pb[1]; n += 2
            }
            centroid = floatArrayOf(sx / n, sy / n)
            text(cv, name.uppercase(), sx / n, sy / n - H * 0.07f, H * 0.04f, cyan, 0.8f * p)
            // Following the line being drawn, then resting on the whole figure.
            if (gaze) {
                val cur = segs[((p * segs.size).toInt()).coerceAtMost(segs.size - 1)]
                val tgt = if (p < 1f) pos.getValue(cur.second) else centroid
                lookAt(tgt[0], tgt[1], W, H, now, 500)
            }
            if (p >= 1f && (t % 7) < 2.6f) react(now, 6500) { engine.mood(Mood.HAPPY, now, 900) }
        }
        line.color = c(cyan, 0.6f); line.strokeWidth = 2f; cv.drawLine(0f, horizon, W, horizon, line)
        for ((lbl, az) in listOf("E" to 90.0, "S" to 180.0, "W" to 270.0)) text(cv, lbl, xy(0.0, az)[0], horizon + H * 0.06f, H * 0.04f, cyan, 0.5f)
        // Moon phase and the sunset countdown.
        val ph = Sky.moonPhase(ZonedDateTime.now(ZoneOffset.UTC))
        val mx = W * 0.92f; val my = H * 0.12f; val mr = H * 0.05f
        // Dark disc, the lit half (right while waxing), then an ellipse that's lit (gibbous) or dark (crescent).
        val lit = Color.rgb(230, 235, 240); val dark = Color.rgb(40, 46, 54)
        fill.color = dark; cv.drawCircle(mx, my, mr, fill)
        rect.set(mx - mr, my - mr, mx + mr, my + mr)
        fill.color = c(lit, 0.9f); cv.drawArc(rect, if (ph < 0.5) -90f else 90f, 180f, true, fill)
        val ex = mr * abs(cos(2 * PI * ph)).toFloat()
        rect.set(mx - ex, my - mr, mx + ex, my + mr)
        fill.color = if (ph in 0.25..0.75) c(lit, 0.9f) else dark
        cv.drawOval(rect, fill)
        text(cv, Sky.moonName(ph), mx - mr * 1.6f, my + H * 0.015f, H * 0.035f, cyan, 0.6f, Paint.Align.RIGHT)
        val fmt = DateTimeFormatter.ofPattern("h:mm")
        val cap = if (nowT.isBefore(sunset)) "SUNSET ${sunset.format(fmt)} · IN ${Countdown.words(nowT, sunset).uppercase()}" else "SKY NOW"
        text(cv, cap, W * 0.03f, H * 0.1f, H * 0.04f, amber, 0.75f, Paint.Align.LEFT)
        if (at != nowT) text(cv, "TONIGHT AT ${at.format(fmt)}", W * 0.03f, H * 0.16f, H * 0.035f, cyan, 0.55f, Paint.Align.LEFT)
        if (centroid == null && gaze) engine.glance(0.3f * sin(t * 0.4f), -0.9f, now, 900)
    }

    // ── 5. Network constellation: the eyes are the desk node; pings fly out to every system. ──
    private var worried = ""
    private fun network(cv: Canvas, W: Float, H: Float, t: Float, now: Long, gaze: Boolean) {
        val cx = W / 2; val cy = H / 2
        val nodes = systems.filter { it.name != "Desk" && it.name != "You" }
        if (nodes.isEmpty()) {
            val r = min(W, H) * 0.3f * ((t % 1.5f) / 1.5f)
            line.color = c(cyan, 0.6f * (1 - r / (min(W, H) * 0.3f))); line.strokeWidth = 3f; cv.drawCircle(cx, cy, r, line)
            text(cv, "PINGING…", cx, H * 0.92f, H * 0.04f, cyan, 0.6f)
            if (gaze) engine.glance(sin(t * 1.3f) * 0.8f, 0f, now, 400)
            return
        }
        val rx = W * 0.36f; val ry = H * 0.36f
        val pinged = ((t / 1.4f).toInt()) % nodes.size
        val pingP = (t % 1.4f) / 1.4f
        var down: FloatArray? = null; var downName = ""
        var pingXY: FloatArray? = null
        nodes.forEachIndexed { i, n ->
            val a = -PI / 2 + 2 * PI * i / nodes.size
            val x = cx + (rx * cos(a)).toFloat(); val y = cy + (ry * sin(a)).toFloat()
            val col = when (n.state) { Sys.State.OK -> cyan; Sys.State.WARN -> amber; Sys.State.DOWN -> red }
            val blink = if (n.state == Sys.State.DOWN) 0.4f + 0.6f * ((now / 400) % 2) else 1f
            line.color = c(col, 0.35f * blink); line.strokeWidth = 2f
            line.pathEffect = if (n.state == Sys.State.OK) null else dash
            cv.drawLine(cx, cy, x, y, line); line.pathEffect = null
            fill.color = c(col, 0.2f * blink); cv.drawCircle(x, y, H * 0.05f, fill)
            line.color = c(col, 0.9f * blink); cv.drawCircle(x, y, H * 0.035f, line)
            text(cv, n.name.uppercase(), x, y + H * 0.085f, H * 0.035f, col, 0.9f)
            text(cv, n.detail, x, y + H * 0.125f, H * 0.026f, col, 0.55f)
            if (i == pinged && n.state != Sys.State.DOWN) {
                val p = if (pingP < 0.5f) pingP * 2 else 2 - pingP * 2 // out and back
                fill.color = c(Color.WHITE, 0.95f); cv.drawCircle(cx + (x - cx) * p, cy + (y - cy) * p, 5f, fill)
                pingXY = floatArrayOf(x, y)
            }
            if (n.state == Sys.State.DOWN && down == null) { down = floatArrayOf(x, y); downName = n.name }
        }
        val bad = nodes.count { it.state != Sys.State.OK }
        text(cv, if (bad == 0) "ALL SYSTEMS NOMINAL" else "$bad NEED${if (bad == 1) "S" else ""} ATTENTION", cx, H * 0.97f, H * 0.035f, if (bad == 0) cyan else amber, 0.7f)
        val d = down
        if (gaze) {
            // It keeps glancing back at whatever is down, and watches the pings otherwise.
            if (d != null && ((t / 3).toInt()) % 2 == 0) lookAt(d[0], d[1], W, H, now, 700)
            else pingXY?.let { lookAt(it[0], it[1], W, H, now, 500) }
        }
        if (d != null && worried != downName) { worried = downName; engine.perform(Trick.SWEAT, now) }
        if (d == null && worried.isNotEmpty()) { worried = ""; engine.cheer(now) }
    }

    // ── 6. Countdowns: a Christmas tree with an ornament for every December day so far; the eyes are the star. ──
    private fun countdown(cv: Canvas, W: Float, H: Float, t: Float, now: Long, gaze: Boolean) {
        val nowT = LocalDateTime.now()
        val target = Countdown.next(nowT)
        val days = java.time.temporal.ChronoUnit.DAYS.between(nowT.toLocalDate(), target.at.toLocalDate())
        val tx = W * 0.72f
        text(cv, if (days >= 1) "$days" else Countdown.words(nowT, target.at), tx, H * 0.48f, H * (if (days >= 1) 0.28f else 0.12f), cyan)
        text(cv, (if (days >= 1) (if (days == 1L) "DAY" else "DAYS") + " UNTIL " else "UNTIL ") + target.name.uppercase(), tx, H * 0.6f, H * 0.045f, cyan, 0.7f)
        text(cv, Countdown.words(nowT, target.at), tx, H * 0.68f, H * 0.035f, cyan, 0.45f)
        if (target.tree) {
            val cx = W * 0.3f; val top = H * 0.24f; val bottom = H * 0.84f; val half = min(W, H) * 0.3f
            line.color = c(green, 0.85f); line.strokeWidth = 3f
            path.reset()
            val tiers = 4
            for (k in 0 until tiers) {
                val y0 = top + (bottom - top) * k / tiers * 0.9f; val y1 = top + (bottom - top) * (k + 1) / tiers
                val w0 = half * (k / tiers.toFloat()) * 0.7f; val w1 = half * (k + 1) / tiers
                path.moveTo(cx - w0, y0); path.lineTo(cx - w1, y1); path.lineTo(cx + w1, y1); path.lineTo(cx + w0, y0)
            }
            cv.drawPath(path, line)
            cv.drawRect(cx - half * 0.08f, bottom, cx + half * 0.08f, bottom + H * 0.07f, line)
            // The star glow behind the eyes.
            val g = 0.5f + 0.3f * sin(t * 2)
            fill.color = c(amber, 0.18f * g); cv.drawCircle(cx, H * 0.16f, H * 0.11f, fill)
            line.color = c(amber, 0.5f * g); line.strokeWidth = 2f
            for (k in 0 until 8) { val a = k * PI / 4 + t * 0.15; cv.drawLine(cx + (H * 0.09 * cos(a)).toFloat(), H * 0.16f + (H * 0.09 * sin(a)).toFloat(), cx + (H * 0.13 * cos(a)).toFloat(), H * 0.16f + (H * 0.13 * sin(a)).toFloat(), line) }
            // Ornaments: one per day of December so far; today's arrives with a sparkle.
            val count = nowT.dayOfMonth.coerceAtMost(25)
            val r = Random(2026)
            val colors = intArrayOf(red, amber, cyan, Color.rgb(255, 120, 220), Color.WHITE)
            var focusXY: FloatArray? = null
            val look = ((t / 1.6f).toInt()) % count
            for (i in 0 until count) {
                val fy = 0.18f + r.nextFloat() * 0.8f
                val y = top + (bottom - top) * fy
                val x = cx + (r.nextFloat() * 2 - 1) * half * fy * 0.85f
                val today = i == count - 1
                val drop = if (today) ((t - 1.5f) / 1.2f).coerceIn(0f, 1f) else 1f
                val yy = top - H * 0.2f + (y - top + H * 0.2f) * drop
                val tw = 0.7f + 0.3f * sin(t * 3 + i)
                fill.color = c(colors[i % colors.size], 0.25f * tw); cv.drawCircle(x, yy, 14f, fill)
                fill.color = c(colors[i % colors.size], 0.95f * tw); cv.drawCircle(x, yy, if (today) 8f else 6f, fill)
                if (i == look) focusXY = floatArrayOf(x, yy)
                if (today && drop in 0.05f..0.99f) focusXY = floatArrayOf(x, yy)
            }
            if (gaze) focusXY?.let { lookAt(it[0], it[1], W, H, now, 500) }
            if (t in 2.7f..3.2f) react(now, 30_000) { engine.cheer(now) }
        } else {
            // A ring that fills as the moment gets closer; the eyes in the middle watch the leading edge.
            val cx = W * 0.32f; val cy = H * 0.5f; val R = min(W, H) * 0.36f
            val from = if (target.name == "the weekend") target.at.minusDays(4).withHour(8).withMinute(0) else target.at.minusDays(7)
            val total = java.time.temporal.ChronoUnit.MINUTES.between(from, target.at).toDouble().coerceAtLeast(1.0)
            val left = java.time.temporal.ChronoUnit.MINUTES.between(nowT, target.at).toDouble()
            val f = (1 - left / total).coerceIn(0.0, 1.0).toFloat()
            line.color = c(cyan, 0.2f); line.strokeWidth = 6f; cv.drawCircle(cx, cy, R, line)
            line.color = c(cyan, 0.85f); rect.set(cx - R, cy - R, cx + R, cy + R); cv.drawArc(rect, -90f, 360f * f, false, line)
            val a = -PI / 2 + 2 * PI * f
            val ex = cx + (R * cos(a)).toFloat(); val ey = cy + (R * sin(a)).toFloat()
            fill.color = c(Color.WHITE, 0.9f); cv.drawCircle(ex, ey, 7f, fill)
            if (gaze) lookAt(ex, ey, W, H, now, 800)
        }
    }

    // ── 7. Ambient: aurora curtains and drifting motes that swell with the room. The eyes float through it. ──
    private var calmSince = 0L
    private fun ambient(cv: Canvas, W: Float, H: Float, t: Float, now: Long, gaze: Boolean) {
        val lv = level
        val bands = listOf(Triple(green, 0.35f, 0f), Triple(cyan, 0.45f, 2f), Triple(Color.rgb(170, 120, 255), 0.25f, 4f))
        line.strokeWidth = W / 90f
        for ((col, yb, ph) in bands) {
            var x = 0f
            while (x <= W) {
                val u = x / W
                val y = H * (yb + 0.08f * sin(u * 5 + t * 0.3f + ph) + 0.04f * sin(u * 13 - t * 0.5f))
                val len = H * (0.18f + 0.12f * sin(u * 9 + t * 0.7f + ph) + 0.35f * lv)
                val a = (0.08f + 0.1f * sin(u * 20 + t + ph) + 0.25f * lv).coerceIn(0.03f, 0.5f)
                line.color = c(col, a)
                cv.drawLine(x, y, x, y + len, line)
                x += W / 70f
            }
        }
        for (mo in motes) {
            mo[1] = (mo[1] - (0.0006f + 0.004f * lv) * mo[2] + 1f) % 1f
            val x = mo[0] * W + sin(t * 0.5f + mo[3] * 10) * W * 0.02f
            fill.color = c(Color.WHITE, (0.2f + 0.5f * lv) * mo[2])
            cv.drawCircle(x, mo[1] * H, 2f + 3f * mo[2] * (1 + lv), fill)
        }
        if (gaze) {
            // It looks where it's drifting, and turns toward a sudden swell of sound.
            val vx = cos(t * 0.07f) * 0.24f * 0.07f; val vy = cos(t * 0.113f) * 0.12f * 0.113f
            engine.glance((vx * 40).coerceIn(-0.8f, 0.8f), (vy * 60).coerceIn(-0.6f, 0.6f), now, 600)
        }
        if (lv > 0.65f) react(now, 25_000) { engine.perform(Trick.BOUNCE, now) }
        if (lv < 0.1f) { if (calmSince == 0L) calmSince = now; if (now - calmSince > 120_000) { calmSince = now; engine.perform(Trick.STRETCH, now) } } else calmSince = 0L
    }

    companion object {
        fun angDiff(a: Double, b: Double) = ((a - b + 540) % 360) - 180
        fun haversine(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
            val p1 = Math.toRadians(la1); val p2 = Math.toRadians(la2)
            val dp = p2 - p1; val dl = Math.toRadians(lo2 - lo1)
            val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
            return 6371 * 2 * asin(sqrt(h))
        }
    }
}
