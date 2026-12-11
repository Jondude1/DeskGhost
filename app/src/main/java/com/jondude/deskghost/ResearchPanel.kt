package com.jondude.deskghost

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The research board and the report, in the same slot as an answer card (the viewer's right, eyes stepped aside).
 *  - Board: topic on top, the current stage with a five-step bar, sources read and blocks built, elapsed time.
 *  - Report: a stack of cards, the summary first, then each block (key points, chart, image, text), sources last.
 *    Tap a card or snap once for the next one; tap a source to open it.
 * Same look as [CardPanel]: big, high-contrast type that reads through the mirror box.
 */
class ResearchPanel(ctx: Context) : FrameLayout(ctx) {
    enum class Mode { NONE, BOARD, REPORT }

    var mode = Mode.NONE; private set
    /** Set when the whole screen is mirrored left-right, so "from the right" still means the viewer's right. */
    var mirroredX = false
    /** Opens a source link. */
    var onOpen: (String) -> Unit = {}
    /** Jon moved through the report (tap or snap), so it shouldn't time out under him. */
    var onActivity: () -> Unit = {}
    /** Fetches a picture off the main thread and hands it back on the main thread. */
    var loadImage: (String, (Bitmap?) -> Unit) -> Unit = { _, done -> done(null) }

    /** The job on the board, or the job whose report is up. */
    var jobId = ""; private set
    var reportTitle = ""; private set

    private val box = LinearLayout(ctx)
    private val kicker = TextView(ctx)
    private val title = TextView(ctx)
    private val content = FrameLayout(ctx)
    private val footer = TextView(ctx)

    // Board
    private val board = LinearLayout(ctx)
    private val stageName = TextView(ctx)
    private val steps = StepsView(ctx)
    private val sourcesN = TextView(ctx)
    private val blocksN = TextView(ctx)
    private val clock = TextView(ctx)
    private var boardStarted = 0L

    // Report
    private var cards: List<Research.Block?> = emptyList() // null = the summary card
    private var summary = ""
    private var index = 0

    init {
        visibility = View.GONE
        box.orientation = LinearLayout.VERTICAL
        box.background = GradientDrawable().apply {
            cornerRadius = dp(26f); setColor(Color.rgb(10, 18, 24)); setStroke(dp(2f).toInt(), Color.argb(150, 120, 230, 255))
        }
        val pad = dp(22f).toInt()
        box.setPadding(pad, pad, pad, pad)

        kicker.setTextColor(Color.argb(200, 120, 230, 255)); kicker.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        kicker.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); kicker.letterSpacing = 0.12f; kicker.isAllCaps = true
        title.setTextColor(Color.rgb(120, 230, 255)); title.typeface = Typeface.DEFAULT_BOLD
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f); title.maxLines = 2; title.ellipsize = TextUtils.TruncateAt.END
        footer.setTextColor(Color.argb(170, 170, 200, 215)); footer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)

        box.addView(kicker, LinearLayout.LayoutParams(-1, -2))
        box.addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2f).toInt() })
        box.addView(content, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(12f).toInt() })
        box.addView(footer, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f).toInt() })
        addView(box, LayoutParams(-1, -1))

        // The board's own layout, built once.
        board.orientation = LinearLayout.VERTICAL
        board.gravity = Gravity.CENTER_VERTICAL
        stageName.setTextColor(Color.WHITE); stageName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f)
        stageName.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); stageName.maxLines = 1
        stageName.ellipsize = TextUtils.TruncateAt.END
        board.addView(stageName, LinearLayout.LayoutParams(-1, -2))
        board.addView(steps, LinearLayout.LayoutParams(-1, dp(14f).toInt()).apply { topMargin = dp(10f).toInt() })
        val counters = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        counters.addView(counter(sourcesN), LinearLayout.LayoutParams(0, -2, 1f))
        counters.addView(counter(blocksN), LinearLayout.LayoutParams(0, -2, 1f))
        board.addView(counters, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18f).toInt() })
        clock.setTextColor(Color.argb(200, 170, 200, 215)); clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        board.addView(clock, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10f).toInt() })

        setOnClickListener { if (mode == Mode.REPORT) next() }
    }

    val showing get() = visibility == View.VISIBLE && mode != Mode.NONE
    val atLastCard get() = mode == Mode.REPORT && index >= cards.size - 1

    private fun counter(v: TextView) = v.apply {
        setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f); setLineSpacing(0f, 1.05f)
    }

    // ───────── Board ─────────

    /** Put the board up for [job] (or refresh it if it's already up for that job). [startedAt] is the local fallback start. */
    fun showBoard(job: Research.Job, startedAt: Long) {
        val fresh = mode != Mode.BOARD || jobId != job.id
        jobId = job.id
        boardStarted = if (job.startedAt > 0) job.startedAt else startedAt
        if (fresh) {
            mode = Mode.BOARD
            content.removeAllViews(); content.addView(board, LayoutParams(-1, -1))
            kicker.text = "Researching"
            title.text = Research.shortTopic(job.topic)
            footer.text = "Snap once to put this away. I'll keep working."
        }
        updateBoard(job)
        if (fresh) slideIn()
    }

    fun updateBoard(job: Research.Job) {
        if (mode != Mode.BOARD || job.id != jobId) return
        val i = Research.stageIndex(job.stage, job.state)
        stageName.text = when {
            job.state == Research.State.DONE -> "Done"
            job.stage.isNotBlank() -> job.stage.replaceFirstChar { it.uppercase() }
            i >= 0 -> Research.STAGES[i]
            else -> "Working"
        }
        steps.lit = i
        steps.invalidate()
        sourcesN.text = "${job.sources}\nsource${if (job.sources == 1) "" else "s"} read"
        blocksN.text = "${job.blocks}\nblock${if (job.blocks == 1) "" else "s"} built"
        tick(System.currentTimeMillis())
    }

    /** Called every second while the board is up, so the clock moves even between polls. */
    fun tick(now: Long) {
        if (mode == Mode.BOARD) clock.text = Research.elapsed(now - boardStarted)
    }

    // ───────── Report ─────────

    fun showReport(jobId: String, r: Research.Report) {
        val wasUp = showing
        this.jobId = jobId
        mode = Mode.REPORT
        reportTitle = r.title
        summary = r.summary
        cards = listOf<Research.Block?>(null) + r.blocks
        index = 0
        if (wasUp) crossfade { fillCard() } else { fillCard(); slideIn() }
    }

    /** Next card. False when there isn't one (the caller then closes the report). */
    fun next(): Boolean {
        if (mode != Mode.REPORT || index >= cards.size - 1) return false
        onActivity()
        index++
        crossfade { fillCard() }
        return true
    }

    fun back(): Boolean {
        if (mode != Mode.REPORT || index == 0) return false
        onActivity()
        index--
        crossfade { fillCard() }
        return true
    }

    private fun fillCard() {
        val b = cards.getOrNull(index)
        kicker.text = if (cards.size > 1) "Report · ${index + 1} of ${cards.size}" else "Report"
        content.removeAllViews()
        footer.text = when {
            b?.kind == Research.Block.Kind.SOURCES -> "Tap a source to open it. Snap once to close."
            index < cards.size - 1 -> "Tap or snap for the next card."
            else -> "Snap once to close. It's saved in Life OS too."
        }
        if (b == null) {
            title.text = reportTitle
            content.addView(scroll(text(summary.ifBlank { "The report came back without a summary." }, 30f)), LayoutParams(-1, -1))
            return
        }
        title.text = b.title.ifBlank {
            when (b.kind) {
                Research.Block.Kind.LIST -> "Key points"
                Research.Block.Kind.CHART -> "By the numbers"
                Research.Block.Kind.SOURCES -> "Sources"
                else -> reportTitle
            }
        }
        when (b.kind) {
            Research.Block.Kind.TEXT -> content.addView(scroll(text(b.text, 26f)), LayoutParams(-1, -1))
            Research.Block.Kind.LIST -> content.addView(scroll(text(b.items.joinToString("\n") { "•  $it" }, 26f).apply { setLineSpacing(dp(6f), 1.05f) }), LayoutParams(-1, -1))
            Research.Block.Kind.CHART -> {
                val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                col.addView(BarsView(context, b.bars, b.unit), LinearLayout.LayoutParams(-1, 0, 1f))
                if (b.text.isNotBlank()) col.addView(text(b.text, 18f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6f).toInt() })
                content.addView(col, LayoutParams(-1, -1))
            }
            Research.Block.Kind.IMAGE -> {
                val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                val img = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                col.addView(img, LinearLayout.LayoutParams(-1, 0, 1f))
                if (b.text.isNotBlank()) col.addView(text(b.text, 20f).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6f).toInt() })
                content.addView(col, LayoutParams(-1, -1))
                val want = b.imageUrl ?: ""
                val at = index
                loadImage(want) { bmp -> if (mode == Mode.REPORT && index == at) { if (bmp != null) img.setImageBitmap(bmp) else img.visibility = View.GONE } }
            }
            Research.Block.Kind.SOURCES -> {
                val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                b.sources.forEachIndexed { i, s ->
                    val row = TextView(context).apply {
                        text = "${i + 1}.  ${s.title}\n     ${Research.hostOf(s.url)}"
                        setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                        val p = dp(8f).toInt(); setPadding(p, p, p, p)
                        background = GradientDrawable().apply { cornerRadius = dp(12f); setColor(Color.argb(40, 120, 230, 255)) }
                        setOnClickListener { onOpen(s.url) }
                    }
                    col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = if (i == 0) 0 else dp(8f).toInt() })
                }
                content.addView(scroll(col), LayoutParams(-1, -1))
            }
        }
    }

    private fun text(s: String, sp: Float) = TextView(context).apply {
        text = s; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setLineSpacing(0f, 1.08f)
    }

    /** Long cards scroll; a tap that isn't a scroll still moves to the next card. */
    private fun scroll(v: View) = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false; isFillViewport = true
        addView(v, LayoutParams(-1, -2))
        if (v !is LinearLayout || mode != Mode.REPORT || cards.getOrNull(index)?.kind != Research.Block.Kind.SOURCES) {
            v.setOnClickListener { next() }
        }
    }

    // ───────── Coming and going ─────────

    private fun crossfade(fill: () -> Unit) {
        box.animate().cancel()
        box.animate().alpha(0f).setDuration(120).withEndAction { fill(); box.animate().alpha(1f).setDuration(180).start() }.start()
    }

    private fun slideIn() {
        box.alpha = 1f
        if (visibility != View.VISIBLE) { translationX = offscreen(); visibility = View.VISIBLE }
        animate().cancel()
        animate().translationX(0f).setDuration(480).setInterpolator(DecelerateInterpolator(2f)).start()
    }

    /** Slide away. The job, if any, keeps running on Nexus; nothing is lost. */
    fun hide(after: (() -> Unit)? = null) {
        if (visibility != View.VISIBLE) { clear(); after?.invoke(); return }
        animate().cancel()
        animate().translationX(offscreen()).setDuration(380).setInterpolator(AccelerateInterpolator(1.6f))
            .withEndAction { visibility = View.GONE; clear(); after?.invoke() }.start()
    }

    /** Gone at once (something else needs the slot right now). */
    fun hideNow() { animate().cancel(); visibility = View.GONE; clear() }

    private fun clear() { mode = Mode.NONE; content.removeAllViews() }

    private fun offscreen(): Float {
        val w = (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).toFloat()
        return (w + dp(60f)) * (if (mirroredX) -1 else 1)
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density

    /** Five segments, the ones up to the current stage lit. */
    private class StepsView(ctx: Context) : View(ctx) {
        var lit = 0
        private val on = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(120, 230, 255) }
        private val off = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(60, 120, 230, 255) }
        private val r = RectF()
        override fun onDraw(c: Canvas) {
            val n = Research.STAGES.size
            val gap = height * 0.6f
            val w = (width - gap * (n - 1)) / n
            for (i in 0 until n) {
                r.set(i * (w + gap), 0f, i * (w + gap) + w, height.toFloat())
                c.drawRoundRect(r, height / 2f, height / 2f, if (i <= lit) on else off)
            }
        }
    }

    /** A plain horizontal bar chart: label, bar, value. Bars scale to the largest value. */
    private class BarsView(ctx: Context, private val bars: List<Pair<String, Double>>, private val unit: String) : View(ctx) {
        private val d = ctx.resources.displayMetrics.density
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 18 * ctx.resources.displayMetrics.scaledDensity }
        private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(120, 230, 255); textSize = 18 * ctx.resources.displayMetrics.scaledDensity; typeface = Typeface.DEFAULT_BOLD }
        private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(120, 230, 255) }
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(40, 120, 230, 255) }
        private val r = RectF()

        override fun onDraw(c: Canvas) {
            if (bars.isEmpty()) return
            val max = bars.maxOf { kotlin.math.abs(it.second) }.takeIf { it > 0 } ?: 1.0
            val rowH = height.toFloat() / bars.size
            val labelW = width * 0.34f
            val valueW = width * 0.2f
            val barX = labelW + 8 * d
            val barW = (width - barX - valueW - 8 * d).coerceAtLeast(10f)
            bars.forEachIndexed { i, (name, v) ->
                val mid = rowH * i + rowH / 2
                val text = TextUtils.ellipsize(name, android.text.TextPaint(label), labelW, TextUtils.TruncateAt.END).toString()
                c.drawText(text, 0f, mid + label.textSize / 3, label)
                val h = (rowH * 0.5f).coerceAtMost(28 * d)
                r.set(barX, mid - h / 2, barX + barW, mid + h / 2); c.drawRoundRect(r, h / 2, h / 2, track)
                r.set(barX, mid - h / 2, barX + (barW * (kotlin.math.abs(v) / max)).toFloat().coerceAtLeast(h), mid + h / 2); c.drawRoundRect(r, h / 2, h / 2, bar)
                c.drawText(fmt(v) + (if (unit.isBlank()) "" else " $unit"), barX + barW + 8 * d, mid + value.textSize / 3, value)
            }
        }

        private fun fmt(v: Double) = if (v == Math.floor(v) && kotlin.math.abs(v) < 1e9) v.toLong().toString() else "%.1f".format(v)
    }
}
