package com.jondude.deskghost

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The JARVIS moment: a status hologram that spins up in the box. Rings turn, a scan sweeps, and each
 * system comes online one by one around the core — cyan when fine, amber when it needs a look, red when down.
 */
class HologramView(ctx: Context) : View(ctx) {
    private var items: List<Sys> = emptyList()
    private var start = 0L
    private var until = 0L
    private var scanning = false
    var onDone: (() -> Unit)? = null

    private val cyan = Color.rgb(120, 230, 255)
    private val amber = Color.rgb(255, 180, 60)
    private val red = Color.rgb(255, 80, 80)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD) }
    private val rect = RectF()

    init { visibility = GONE; setBackgroundColor(Color.TRANSPARENT) }

    /** Start the rings while the checks run. */
    fun scan() { scanning = true; items = emptyList(); start = System.currentTimeMillis(); until = start + 30_000; alpha = 1f; visibility = VISIBLE; invalidate() }

    /** The results are in: systems come online one by one, then it folds away after [holdMs]. */
    fun show(list: List<Sys>, holdMs: Long = 14_000) {
        items = list; scanning = false
        val now = System.currentTimeMillis()
        if (visibility != VISIBLE) { start = now; visibility = VISIBLE }
        revealAt = now; until = now + holdMs
        invalidate()
    }

    fun close() { if (visibility == VISIBLE) animate().alpha(0f).setDuration(500).withEndAction { visibility = GONE; alpha = 1f; onDone?.invoke() }.start() }

    private var revealAt = 0L

    override fun onDraw(c: Canvas) {
        val now = System.currentTimeMillis()
        if (now > until) { close(); return }
        val W = width.toFloat(); val H = height.toFloat()
        val cx = W / 2; val cy = H / 2
        val R = min(W, H) * 0.30f
        val t = (now - start) / 1000f
        val boot = ((now - start) / 900f).coerceIn(0f, 1f) // rings unfold first

        // Rings: three broken arcs turning at different speeds.
        line.color = withA(cyan, 150); line.strokeWidth = H * 0.004f
        for ((i, rr) in listOf(0.38f, 0.62f, 0.86f).withIndex()) {
            val r = R * rr * boot
            rect.set(cx - r, cy - r, cx + r, cy + r)
            val spin = t * (if (i % 2 == 0) 40f else -28f) * (1 + i * 0.3f)
            val segs = 3 + i * 2
            for (k in 0 until segs) c.drawArc(rect, spin + k * 360f / segs, 360f / segs * 0.62f, false, line)
        }
        // Tick marks on the outer ring.
        line.color = withA(cyan, 90); line.strokeWidth = H * 0.002f
        for (k in 0 until 60) {
            val ang = (k * 6 + t * 6) * PI / 180
            val r1 = R * 0.93f * boot; val r2 = R * (if (k % 5 == 0) 1.0f else 0.97f) * boot
            c.drawLine(cx + (cos(ang) * r1).toFloat(), cy + (sin(ang) * r1).toFloat(), cx + (cos(ang) * r2).toFloat(), cy + (sin(ang) * r2).toFloat(), line)
        }
        // Scan sweep.
        val sweep = (t * 120f) % 360f
        fill.color = withA(cyan, 40)
        rect.set(cx - R, cy - R, cx + R, cy + R)
        c.drawArc(rect, sweep - 30f, 30f, true, fill)

        // Core: time and headline.
        val pulse = 0.85f + 0.15f * sin(t * 4f)
        fill.color = withA(cyan, (60 * pulse).toInt()); c.drawCircle(cx, cy, R * 0.28f * boot, fill)
        line.color = withA(cyan, 220); line.strokeWidth = H * 0.005f; c.drawCircle(cx, cy, R * 0.28f * boot, line)
        txt.textAlign = Paint.Align.CENTER
        txt.color = Color.WHITE; txt.textSize = H * 0.07f
        c.drawText(LocalTime.now().format(DateTimeFormatter.ofPattern("h:mm")), cx, cy + H * 0.02f, txt)
        txt.textSize = H * 0.035f
        if (scanning || items.isEmpty()) {
            txt.color = withA(cyan, (160 + 90 * sin(t * 6f)).toInt().coerceIn(0, 255))
            c.drawText("SCANNING…", cx, cy + H * 0.075f, txt)
        } else {
            val bad = items.any { it.state != Sys.State.OK }
            txt.color = if (bad) amber else cyan
            c.drawText(Status.headline(items), cx, cy + H * 0.075f, txt)
        }

        // Systems coming online around the core, one every 0.35 s.
        val n = items.size
        for ((i, s) in items.withIndex()) {
            val appear = ((now - revealAt - i * 350) / 400f).coerceIn(0f, 1f)
            if (appear <= 0f) continue
            val ang = -PI / 2 + PI / n + i * 2 * PI / n
            val ox = cx + (cos(ang) * R * 1.0f).toFloat(); val oy = cy + (sin(ang) * R * 0.92f).toFloat()
            val nx = cx + (cos(ang) * R * 1.32f).toFloat(); val ny = cy + (sin(ang) * R * 1.12f).toFloat()
            val col = when (s.state) { Sys.State.OK -> cyan; Sys.State.WARN -> amber; Sys.State.DOWN -> red }
            line.color = withA(col, (200 * appear).toInt()); line.strokeWidth = H * 0.003f
            c.drawLine(ox, oy, ox + (nx - ox) * appear, oy + (ny - oy) * appear, line)
            val blink = if (s.state == Sys.State.OK) 1f else 0.6f + 0.4f * sin(t * 8f)
            fill.color = withA(col, (230 * appear * blink).toInt()); c.drawCircle(nx, ny, H * 0.016f, fill)
            val right = cos(ang) >= -0.01
            txt.textAlign = if (right) Paint.Align.LEFT else Paint.Align.RIGHT
            val tx = nx + (if (right) 1 else -1) * H * 0.035f
            txt.color = withA(Color.WHITE, (255 * appear).toInt()); txt.textSize = H * 0.045f
            c.drawText(s.name.uppercase(), tx, ny, txt)
            txt.color = withA(col, (220 * appear).toInt()); txt.textSize = H * 0.034f
            c.drawText(s.detail, tx, ny + H * 0.045f, txt)
        }
        postInvalidateOnAnimation()
    }

    private fun withA(c: Int, a: Int) = Color.argb(a.coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))
}
