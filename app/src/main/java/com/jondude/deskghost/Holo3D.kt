package com.jondude.deskghost

import android.content.Context
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** One 3D polyline, points in roughly -1..1. */
class HoloPart(val pts: List<FloatArray>, val closed: Boolean = false)
class HoloLabel(val text: String, val p: FloatArray)
class HoloModel(val title: String, val parts: List<HoloPart>, val labels: List<HoloLabel> = emptyList())

/**
 * Hologram models: what Atlas designs when Jon asks for "a hologram of a dragon". The model comes back from Hermes as
 * JSON, is checked and clamped here, and drawn as a spinning wireframe. A few common shapes are built locally, so
 * they work instantly and even with no network.
 */
object Holo {
    const val MAX_PARTS = 70
    const val MAX_PTS = 80
    const val MAX_LABELS = 10

    /** Pulls a model out of a reply (which may wrap the JSON in prose or fences). Null if it isn't usable. */
    fun parse(raw: String): HoloModel? = try {
        val a = raw.indexOf('{'); val b = raw.lastIndexOf('}')
        if (a < 0 || b <= a) null else {
            val o = JSONObject(raw.substring(a, b + 1))
            val parts = ArrayList<HoloPart>()
            val arr = o.optJSONArray("parts") ?: JSONArray()
            for (i in 0 until min(arr.length(), MAX_PARTS)) {
                val po = arr.optJSONObject(i)
                val pa = po?.optJSONArray("pts") ?: arr.optJSONArray(i) ?: continue
                val pts = ArrayList<FloatArray>()
                for (j in 0 until min(pa.length(), MAX_PTS)) {
                    val q = pa.optJSONArray(j) ?: continue
                    if (q.length() < 3) continue
                    val x = q.optDouble(0, Double.NaN); val y = q.optDouble(1, Double.NaN); val z = q.optDouble(2, Double.NaN)
                    if (x.isNaN() || y.isNaN() || z.isNaN()) continue
                    pts += floatArrayOf(clamp(x), clamp(y), clamp(z))
                }
                if (pts.size >= 2) parts += HoloPart(pts, po?.optBoolean("closed", false) ?: false)
            }
            val labels = ArrayList<HoloLabel>()
            val la = o.optJSONArray("labels") ?: JSONArray()
            for (i in 0 until min(la.length(), MAX_LABELS)) {
                val lo = la.optJSONObject(i) ?: continue
                val p = lo.optJSONArray("p") ?: continue
                val t = lo.optString("t").trim().take(24)
                if (t.isEmpty() || p.length() < 3) continue
                labels += HoloLabel(t, floatArrayOf(clamp(p.optDouble(0)), clamp(p.optDouble(1)), clamp(p.optDouble(2))))
            }
            if (parts.size < 3) null else HoloModel(o.optString("title").trim().take(40), parts, labels)
        }
    } catch (_: Exception) { null }

    private fun clamp(v: Double) = v.coerceIn(-1.0, 1.0).toFloat()

    private fun ring(r: Float, y: Float = 0f, n: Int = 40, tiltX: Float = 0f): HoloPart {
        val pts = (0 until n).map { i ->
            val a = (2 * PI * i / n).toFloat()
            val x = r * cos(a); val z = r * sin(a)
            floatArrayOf(x, y + z * sin(tiltX), z * cos(tiltX))
        }
        return HoloPart(pts, true)
    }

    private fun sphere(r: Float, lat: Int = 5, lon: Int = 8): List<HoloPart> {
        val out = ArrayList<HoloPart>()
        for (i in 1..lat) {
            val a = (PI * (i.toDouble() / (lat + 1) - 0.5)).toFloat()
            out += ring(r * cos(a), r * sin(a))
        }
        for (k in 0 until lon) {
            val a = (PI * k / lon).toFloat()
            val pts = (0..32).map { i ->
                val b = (2 * PI * i / 32).toFloat()
                floatArrayOf(r * cos(b) * cos(a), r * sin(b), r * cos(b) * sin(a))
            }
            out += HoloPart(pts, true)
        }
        return out
    }

    /** Shapes it can build without asking anyone. */
    fun builtin(subject: String): HoloModel? {
        val s = subject.lowercase()
        fun has(vararg w: String) = w.any { Regex("\\b$it(s)?\\b").containsMatchIn(s) }
        return when {
            has("solar system", "planets") -> {
                val parts = arrayListOf<HoloPart>(); val labels = arrayListOf<HoloLabel>()
                parts += sphere(0.12f, 2, 4)
                val rs = floatArrayOf(0.25f, 0.4f, 0.55f, 0.7f, 0.85f, 0.97f)
                val names = listOf("Mercury", "Venus", "Earth", "Mars", "Jupiter", "Saturn")
                rs.forEachIndexed { i, r ->
                    parts += ring(r, 0f, 56)
                    val a = i * 1.1f
                    val px = r * cos(a); val pz = r * sin(a)
                    val pr = if (i >= 4) 0.07f else 0.04f
                    parts += sphere(pr, 1, 3).map { p -> HoloPart(p.pts.map { floatArrayOf(it[0] + px, it[1], it[2] + pz) }, p.closed) }
                    labels += HoloLabel(names[i], floatArrayOf(px, 0.14f, pz))
                }
                labels += HoloLabel("Sun", floatArrayOf(0f, 0.2f, 0f))
                HoloModel("The solar system", parts, labels)
            }
            has("earth", "globe", "planet", "world") ->
                HoloModel("Earth", sphere(0.8f, 5, 8) + ring(0.95f, 0f, 48, 0.41f), listOf(HoloLabel("Earth", floatArrayOf(0f, 0.95f, 0f))))
            has("dna", "double helix") -> {
                val a = (0..48).map { i -> val t = i / 48f * 4 * PI.toFloat(); floatArrayOf(0.35f * cos(t), i / 48f * 1.8f - 0.9f, 0.35f * sin(t)) }
                val b = (0..48).map { i -> val t = i / 48f * 4 * PI.toFloat() + PI.toFloat(); floatArrayOf(0.35f * cos(t), i / 48f * 1.8f - 0.9f, 0.35f * sin(t)) }
                val rungs = (2..46 step 3).map { i -> HoloPart(listOf(a[i], b[i])) }
                HoloModel("DNA", listOf(HoloPart(a), HoloPart(b)) + rungs, listOf(HoloLabel("double helix", floatArrayOf(0f, 0.97f, 0f))))
            }
            has("atom") -> HoloModel("An atom", sphere(0.12f, 2, 4) + listOf(ring(0.8f, 0f, 48, 0f), ring(0.8f, 0f, 48, 1.05f), ring(0.8f, 0f, 48, -1.05f)),
                listOf(HoloLabel("nucleus", floatArrayOf(0f, 0.18f, 0f)), HoloLabel("electrons", floatArrayOf(0.8f, 0f, 0f))))
            has("cube", "box") -> {
                val p = { x: Float, y: Float, z: Float -> floatArrayOf(x, y, z) }
                val c = listOf(p(-.6f, -.6f, -.6f), p(.6f, -.6f, -.6f), p(.6f, .6f, -.6f), p(-.6f, .6f, -.6f), p(-.6f, -.6f, .6f), p(.6f, -.6f, .6f), p(.6f, .6f, .6f), p(-.6f, .6f, .6f))
                val e = listOf(0 to 1, 1 to 2, 2 to 3, 3 to 0, 4 to 5, 5 to 6, 6 to 7, 7 to 4, 0 to 4, 1 to 5, 2 to 6, 3 to 7)
                HoloModel("A cube", e.map { HoloPart(listOf(c[it.first], c[it.second])) }, emptyList())
            }
            has("pyramid") -> {
                val p = { x: Float, y: Float, z: Float -> floatArrayOf(x, y, z) }
                val top = p(0f, -.8f, 0f)
                val b = listOf(p(-.7f, .6f, -.7f), p(.7f, .6f, -.7f), p(.7f, .6f, .7f), p(-.7f, .6f, .7f))
                HoloModel("A pyramid", listOf(HoloPart(b, true)) + b.map { HoloPart(listOf(it, top)) }, emptyList())
            }
            has("torus", "donut", "doughnut") -> {
                val parts = ArrayList<HoloPart>()
                for (k in 0 until 12) {
                    val a = (2 * PI * k / 12).toFloat()
                    parts += HoloPart((0 until 20).map { i ->
                        val b = (2 * PI * i / 20).toFloat(); val rr = 0.65f + 0.28f * cos(b)
                        floatArrayOf(rr * cos(a), 0.28f * sin(b), rr * sin(a))
                    }, true)
                }
                parts += ring(0.37f, 0f, 36); parts += ring(0.93f, 0f, 36)
                HoloModel("A torus", parts, emptyList())
            }
            has("house", "home", "cabin") -> {
                val p = { x: Float, y: Float, z: Float -> floatArrayOf(x, y, z) }
                val w = 0.6f; val d = 0.45f
                val fl = listOf(p(-w, .6f, -d), p(w, .6f, -d), p(w, .6f, d), p(-w, .6f, d))
                val wl = listOf(p(-w, 0f, -d), p(w, 0f, -d), p(w, 0f, d), p(-w, 0f, d))
                val r1 = p(-w, -.5f, 0f); val r2 = p(w, -.5f, 0f)
                HoloModel("A house", listOf(HoloPart(fl, true), HoloPart(wl, true)) + (0..3).map { HoloPart(listOf(fl[it], wl[it])) } +
                    listOf(HoloPart(listOf(wl[0], r1, wl[3])), HoloPart(listOf(wl[1], r2, wl[2])), HoloPart(listOf(r1, r2)),
                        HoloPart(listOf(p(-.12f, .6f, d), p(-.12f, .15f, d), p(.12f, .15f, d), p(.12f, .6f, d)))), emptyList())
            }
            has("sphere", "ball", "orb") -> HoloModel("A sphere", sphere(0.85f, 6, 10), emptyList())
            else -> null
        }
    }
}

/**
 * Draws a [HoloModel] as a slowly spinning, glowing wireframe, in over about three seconds as if being built, then labels.
 * Tap to dismiss. Mirroring for the Pepper's ghost glass is done by the root view, so this draws normally.
 */
class HoloModelView(ctx: Context) : View(ctx) {
    var onDone: (() -> Unit)? = null
    private var model: HoloModel? = null
    /** A Gemini-made turntable sheet: [cols] x [rows] frames of one object turning a full 360. */
    private var sheet: Bitmap? = null
    private var cols = 5
    private var rows = 3
    private val pic = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        // Pepper's ghost shows only light: crush the near-blacks to true black and lift the brights.
        colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
            1.35f, 0f, 0f, 0f, -28f, 0f, 1.35f, 0f, 0f, -28f, 0f, 0f, 1.35f, 0f, -28f, 0f, 0f, 0f, 1f, 0f)))
    }
    private var t0 = 0L
    private var until = 0L
    private var closing = false
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }
    private val total: Int get() = model?.parts?.sumOf { it.pts.size + if (it.closed) 1 else 0 } ?: 0

    init { visibility = GONE; setBackgroundColor(Color.TRANSPARENT); setOnClickListener { close() } }

    fun show(m: HoloModel, holdMs: Long = 50_000) {
        if (m.parts.isNotEmpty()) sheet = null
        model = m; t0 = System.currentTimeMillis(); until = t0 + holdMs; closing = false
        animate().cancel(); alpha = 0f; visibility = VISIBLE
        animate().alpha(1f).setDuration(600).start()
        invalidate()
    }

    /** Plays the sheet as a looping turntable: each frame crossfades into the next, with a slow float. */
    fun showSheet(bmp: Bitmap, cols: Int = 5, rows: Int = 3, holdMs: Long = 60_000) {
        sheet = bmp; this.cols = cols; this.rows = rows
        show(HoloModel("", emptyList()), holdMs)
        model = null
    }

    fun close() {
        if (visibility != VISIBLE || closing) return
        closing = true
        animate().cancel()
        animate().alpha(0f).setDuration(500).withEndAction { visibility = GONE; alpha = 1f; closing = false; onDone?.invoke() }.start()
    }

    private fun drawSheet(c: Canvas, bmp: Bitmap, el: Float) {
        val n = cols * rows
        val cw = bmp.width / cols; val ch = bmp.height / rows
        val pos = (el * 4.5f) % n            // 4.5 frames a second: a turn in a little over three seconds
        val i = pos.toInt(); val f = pos - i
        val w = width.toFloat(); val h = height.toFloat()
        val s = min(w * 0.92f / cw, h * 0.86f / ch)
        val dw = cw * s; val dh = ch * s
        val bob = sin(el * 1.3f) * h * 0.012f
        val dst = RectF((w - dw) / 2, (h - dh) / 2 + bob, (w + dw) / 2, (h + dh) / 2 + bob)
        fun src(k: Int) = Rect((k % cols) * cw, (k / cols) * ch, (k % cols) * cw + cw, (k / cols) * ch + ch)
        pic.alpha = 255
        c.drawBitmap(bmp, src(i % n), dst, pic)
        pic.alpha = (255 * f).toInt()
        c.drawBitmap(bmp, src((i + 1) % n), dst, pic)
        postInvalidateOnAnimation()
    }

    override fun onDraw(c: Canvas) {
        val bmp = sheet
        if (bmp != null) {
            val now = System.currentTimeMillis()
            if (now > until) { close(); return }
            drawSheet(c, bmp, (now - t0) / 1000f)
            return
        }
        val m = model ?: return
        val now = System.currentTimeMillis()
        if (now > until) { close(); return }
        val el = (now - t0) / 1000f
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2; val cy = h * 0.52f
        val sc = min(w, h) * 0.40f
        val yaw = el * 0.55f; val tilt = 0.32f
        val sy = sin(yaw); val cyw = cos(yaw); val st = sin(tilt); val ct = cos(tilt)
        fun proj(p: FloatArray): FloatArray {
            val x = p[0] * cyw + p[2] * sy; val z0 = -p[0] * sy + p[2] * cyw
            val y = p[1] * ct - z0 * st; val z = p[1] * st + z0 * ct
            val f = 1f / (1f + 0.25f * z)
            return floatArrayOf(cx + x * sc * f, cy + y * sc * f, z)
        }
        val grow = min(1f, el / 3.2f) * total
        var drawn = 0f
        for (part in m.parts) {
            val n = part.pts.size + if (part.closed) 1 else 0
            if (drawn >= grow) break
            val segs = min(n.toFloat(), grow - drawn)
            drawn += n
            val steps = max(1, kotlin.math.ceil(segs).toInt())
            var prev = proj(part.pts[0])
            for (i in 1 until min(n, steps + 1)) {
                val cur = proj(part.pts[i % part.pts.size])
                val frac = if (i > segs) (segs - (i - 1)).coerceIn(0f, 1f) else 1f
                val ex = prev[0] + (cur[0] - prev[0]) * frac; val ey = prev[1] + (cur[1] - prev[1]) * frac
                val depth = ((prev[2] + cur[2]) / 2f).coerceIn(-1f, 1f)
                val a = (0.55f + 0.4f * (1f - depth) / 2f)
                line.strokeWidth = sc * 0.045f; line.color = Color.argb((60 * a).toInt(), 80, 220, 255)
                c.drawLine(prev[0], prev[1], ex, ey, line)
                line.strokeWidth = sc * 0.012f + 1f; line.color = Color.argb((255 * a).toInt(), 150, 245, 255)
                c.drawLine(prev[0], prev[1], ex, ey, line)
                prev = cur
            }
        }
        val labelA = ((el - 3.4f) / 1.2f).coerceIn(0f, 1f)
        if (labelA > 0f) {
            text.textSize = sc * 0.085f
            for (l in m.labels) {
                val q = proj(l.p)
                if (q[2] > 0.2f) continue // behind the model
                text.color = Color.argb((230 * labelA).toInt(), 190, 250, 255)
                c.drawText(l.text, q[0], q[1], text)
            }
            if (m.title.isNotBlank()) {
                text.textSize = sc * 0.11f; text.color = Color.argb((200 * labelA).toInt(), 150, 235, 255)
                c.drawText(m.title, cx, h * 0.93f, text)
            }
        }
        postInvalidateOnAnimation()
    }
}
