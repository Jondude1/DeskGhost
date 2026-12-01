package com.jondude.deskghost

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Choreographer
import android.view.View
import kotlin.math.min

/**
 * Draws the eyes, RoboEyes style: two glowing rounded rectangles on black, with eyelids cut out of them
 * for tired, angry and happy, plus the extras (spiral, sweat, sleep z's, weather glyph in the corner).
 */
class FaceView(ctx: Context, val engine: FaceEngine) : View(ctx), Choreographer.FrameCallback {
    var eyeColor = Color.rgb(120, 230, 255)
    /** Small corner status: weather glyph + temperature, e.g. "☀ 41°". */
    var corner: String = ""
    /** True while a card is up: the eyes shrink and step to the viewer's left to make room. */
    var presenting = false
    /** Set when the whole screen is mirrored left-right, so "left" still means the viewer's left. */
    var mirroredX = false
    private var present = 0f

    private val eye = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.RIGHT; color = Color.argb(150, 180, 200, 210) }
    private val r = RectF()
    private val path = Path()
    private var running = false

    init { setBackgroundColor(Color.BLACK) }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); running = true; Choreographer.getInstance().postFrameCallback(this) }
    override fun onDetachedFromWindow() { running = false; super.onDetachedFromWindow() }
    override fun doFrame(frameTimeNanos: Long) { if (running) { invalidate(); Choreographer.getInstance().postFrameCallback(this) } }

    override fun onDraw(c: Canvas) {
        val f = engine.tick(System.currentTimeMillis())
        val W = width.toFloat(); val H = height.toFloat()
        // Ease toward presenting / not presenting (~0.5 s), smoothstep so it starts and lands softly.
        present = (present + (if (presenting) 0.035f else -0.035f)).coerceIn(0f, 1f)
        val p = present * present * (3 - 2 * present)
        val scale = 1f - 0.6f * p
        val unit = min(W, H * 1.6f) * scale  // big eyes most of the time; small beside a card
        val homeX = W / 2 + (if (mirroredX) 1 else -1) * (W / 2 - W * 0.19f) * p
        val cx = homeX + f.lookX * W * 0.16f * scale
        val cy = H * 0.46f + (H * 0.04f * p) + f.lookY * H * 0.14f * scale + f.bob * H * 0.02f * scale

        val a = (255 * f.glow).toInt().coerceIn(0, 255)
        eye.color = Color.argb(a, Color.red(eyeColor), Color.green(eyeColor), Color.blue(eyeColor))
        glow.color = Color.argb((a * 0.18f).toInt(), Color.red(eyeColor), Color.green(eyeColor), Color.blue(eyeColor))

        c.save()
        c.rotate(f.tilt, homeX, H / 2)
        if (f.spiral != 0f) {
            drawSpiral(c, cx - unit * 0.19f, cy, unit * 0.13f, f.spiral)
            drawSpiral(c, cx + unit * 0.19f, cy, unit * 0.13f, -f.spiral)
        } else {
            drawEye(c, f.left, cx, cy, unit, f, left = true)
            drawEye(c, f.right, cx, cy, unit, f, left = false)
        }
        c.restore()

        if (f.sweat) {
            text.color = Color.argb(a, 140, 200, 255); text.textSize = unit * 0.08f
            c.drawText("💧", cx + unit * 0.36f, cy - unit * 0.2f, text)
        }
        if (f.zzz) {
            val t = (System.currentTimeMillis() % 3000) / 3000f
            text.color = Color.argb((110 * (1 - t)).toInt(), 160, 190, 220)
            text.textSize = unit * (0.05f + 0.03f * t)
            c.drawText("z", cx + unit * (0.34f + 0.06f * t), cy - unit * (0.12f + 0.14f * t), text)
        }
        if (corner.isNotBlank() && p < 0.5f) {
            small.textSize = H * 0.06f
            small.textAlign = if (mirroredX) Paint.Align.LEFT else Paint.Align.RIGHT
            c.drawText(corner, if (mirroredX) H * 0.05f else W - H * 0.05f, H * 0.1f, small)
        }
    }

    private fun drawEye(c: Canvas, e: Eye, cx: Float, cy: Float, unit: Float, f: FaceFrame, left: Boolean) {
        val w = e.w * unit; val fullH = e.h * unit
        val h = (fullH * e.open).coerceAtLeast(unit * 0.012f)
        val x = cx + e.dx * unit
        r.set(x - w / 2, cy - h / 2, x + w / 2, cy + h / 2)
        val rad = min(e.radius * unit, h / 2)
        // Soft glow behind the eye.
        val g = unit * 0.025f
        c.drawRoundRect(RectF(r.left - g, r.top - g, r.right + g, r.bottom + g), rad + g, rad + g, glow)
        c.drawRoundRect(r, rad, rad, eye)
        if (e.open < 0.2f) return

        // Tired: a heavy, nearly level top lid. Angry: from the inner top corner.
        val outerX = if (left) r.left else r.right
        val innerX = if (left) r.right else r.left
        if (f.tiredLid > 0.01f) {
            val d = fullH * 0.5f * f.tiredLid
            // A heavy, nearly level lid reads as sleepy; a steep outer slant reads as worried, so keep it shallow.
            c.drawRect(r.left - 1, r.top - 1, r.right + 1, r.top + d * 0.9f, lid)
            path.reset(); path.moveTo(outerX, r.top + d * 0.9f - 1); path.lineTo(innerX, r.top + d * 0.9f - 1); path.lineTo(outerX, r.top + d * 1.15f); path.close()
            c.drawPath(path, lid)
        }
        if (f.angryLid > 0.01f) {
            val d = fullH * 0.5f * f.angryLid
            path.reset(); path.moveTo(innerX, r.top - 1); path.lineTo(outerX, r.top - 1); path.lineTo(innerX, r.top + d * 1.6f); path.close()
            c.drawPath(path, lid)
        }
        // Happy: a cheek rising from below, leaving an upturned crescent.
        if (f.happyLid > 0.01f) {
            val up = fullH * 0.55f * f.happyLid
            c.drawRoundRect(RectF(r.left - w * 0.1f, r.bottom - up, r.right + w * 0.1f, r.bottom + fullH), rad * 1.6f, rad * 1.6f, lid)
        }
    }

    private fun drawSpiral(c: Canvas, x: Float, y: Float, rad: Float, rot: Float) {
        eye.style = Paint.Style.STROKE; eye.strokeWidth = rad * 0.16f; eye.strokeCap = Paint.Cap.ROUND
        path.reset()
        var first = true
        for (i in 0..160) {
            val t = i / 160f
            val ang = Math.toRadians((t * 900 + rot).toDouble())
            val rr = rad * t
            val px = x + (rr * Math.cos(ang)).toFloat(); val py = y + (rr * Math.sin(ang)).toFloat()
            if (first) { path.moveTo(px, py); first = false } else path.lineTo(px, py)
        }
        c.drawPath(path, eye)
        eye.style = Paint.Style.FILL
    }
}
