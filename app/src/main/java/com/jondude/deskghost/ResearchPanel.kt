package com.jondude.deskghost

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.SuperscriptSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The research board and the report, in the same slot as an answer card (the viewer's right, eyes stepped aside).
 * Drawn for the Pepper's ghost box: black is clear glass there, so everything is light on black and glows.
 *  - Board: the topic, a live orbit where every source read becomes a point of light, the five stages as a
 *    timeline with the current one pulsing, and counters for sources, blocks and time.
 *  - Report: a stack of cards. The summary first, then key points, figures, charts and pictures, sources last.
 *    Tap a card or snap once for the next one; tap a source to open it. Citations show as small lit numbers.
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
    private val footRow = LinearLayout(ctx)
    private val footer = TextView(ctx)
    private val dots = DotsView(ctx)

    // Board
    private val board = LinearLayout(ctx)
    private val orbit = OrbitView(ctx)
    private val stages = StagesView(ctx)
    private val sourcesN = Stat(ctx, "sources read")
    private val blocksN = Stat(ctx, "blocks built")
    private val clock = Stat(ctx, "so far")
    private var boardStarted = 0L

    // Report
    private var cards: List<Research.Block?> = emptyList() // null = the summary card
    private var summary = ""
    private var index = 0

    init {
        visibility = View.GONE
        box.orientation = LinearLayout.VERTICAL
        box.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.rgb(12, 24, 32), Color.rgb(6, 12, 17))).apply {
            cornerRadius = dp(26f); setStroke(dp(2f).toInt(), Color.argb(150, 120, 230, 255))
        }
        val pad = dp(22f).toInt()
        box.setPadding(pad, dp(18f).toInt(), pad, dp(16f).toInt())

        kicker.setTextColor(Color.argb(210, 120, 230, 255)); kicker.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        kicker.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); kicker.letterSpacing = 0.16f; kicker.isAllCaps = true
        kicker.maxLines = 1; kicker.ellipsize = TextUtils.TruncateAt.END
        title.setTextColor(CYAN); title.typeface = Typeface.DEFAULT_BOLD
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f); title.maxLines = 2; title.ellipsize = TextUtils.TruncateAt.END
        title.setShadowLayer(dp(12f), 0f, 0f, Color.argb(170, 80, 210, 255))
        footer.setTextColor(Color.argb(170, 170, 200, 215)); footer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        footer.maxLines = 1; footer.ellipsize = TextUtils.TruncateAt.END

        box.addView(kicker, LinearLayout.LayoutParams(-1, -2))
        box.addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2f).toInt() })
        box.addView(content, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(12f).toInt() })
        footRow.orientation = LinearLayout.HORIZONTAL; footRow.gravity = Gravity.CENTER_VERTICAL
        footRow.addView(footer, LinearLayout.LayoutParams(0, -2, 1f))
        footRow.addView(dots, LinearLayout.LayoutParams(dp(120f).toInt(), dp(14f).toInt()))
        box.addView(footRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f).toInt() })
        addView(box, LayoutParams(-1, -1))

        // The board's own layout, built once.
        board.orientation = LinearLayout.VERTICAL
        val middle = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        middle.addView(orbit, LinearLayout.LayoutParams(0, -1, 1f))
        middle.addView(stages, LinearLayout.LayoutParams(0, -1, 1.15f).apply { marginStart = dp(12f).toInt() })
        board.addView(middle, LinearLayout.LayoutParams(-1, 0, 1f))
        val counters = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(sourcesN, blocksN, clock).forEach { counters.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        board.addView(counters, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10f).toInt() })

        setOnClickListener { if (mode == Mode.REPORT) next() }
    }

    val showing get() = visibility == View.VISIBLE && mode != Mode.NONE
    val atLastCard get() = mode == Mode.REPORT && index >= cards.size - 1

    // ───────── Board ─────────

    /** Put the board up for [job] (or refresh it if it's already up for that job). [startedAt] is the local fallback start. */
    fun showBoard(job: Research.Job, startedAt: Long) {
        // The first board goes up before Nexus has named the job; the real one takes its place without a fresh slide.
        val swap = mode == Mode.BOARD && jobId.startsWith("posting-") && jobId != job.id
        val fresh = !swap && (mode != Mode.BOARD || jobId != job.id)
        jobId = job.id
        boardStarted = if (job.startedAt > 0) job.startedAt else startedAt
        if (fresh) {
            mode = Mode.BOARD
            box.animate().cancel(); box.alpha = 1f
            content.animate().cancel(); content.translationX = 0f; content.alpha = 1f
            content.removeAllViews(); content.addView(board, LayoutParams(-1, -1))
            orbit.reset(); stages.reset()
            sourcesN.set(0, now = true); blocksN.set(0, now = true)
            dots.set(0, 0)
        }
        val update = job.followUp.isNotBlank()
        kicker.text = if (update) "Updating · ${job.title.ifBlank { job.topic }}" else "Researching"
        title.text = Research.shortTopic(if (update) job.followUp else job.title.ifBlank { job.topic })
        footer.text = "Snap once to put this away. I'll keep working."
        updateBoard(job)
        if (fresh) slideIn()
    }

    fun updateBoard(job: Research.Job) {
        if (mode != Mode.BOARD || job.id != jobId) return
        if (job.title.isNotBlank() && job.followUp.isBlank()) title.text = Research.shortTopic(job.title)
        val i = Research.stageIndex(job.stage, job.state).let { if (it < 0) stages.lit else it }
        stages.set(i, done = job.state == Research.State.DONE)
        orbit.set(job.sources, job.blocks, i)
        sourcesN.set(job.sources); blocksN.set(job.blocks)
        tick(System.currentTimeMillis())
    }

    /** Called every second while the board is up, so the clock moves even between polls. */
    fun tick(now: Long) {
        if (mode == Mode.BOARD) clock.text(Research.elapsed(now - boardStarted))
    }

    // ───────── Report ─────────

    fun showReport(jobId: String, r: Research.Report) {
        val fromBoard = mode == Mode.BOARD && showing && this.jobId == jobId
        val wasUp = showing
        this.jobId = jobId
        reportTitle = r.title
        summary = r.summary
        cards = listOf<Research.Block?>(null) + r.blocks
        index = 0
        mode = Mode.REPORT
        if (fromBoard) {
            // The work lands: every stage lights, the orbit flares, then the board turns into the report.
            stages.set(Research.STAGES.size - 1, done = true)
            orbit.complete()
            postDelayed({ if (mode == Mode.REPORT && this.jobId == jobId && index == 0) turn(+1) { fillCard() } }, 650)
        } else if (wasUp) turn(+1) { fillCard() }
        else { fillCard(); slideIn() }
    }

    /** Next card. False when there isn't one (the caller then closes the report). */
    fun next(): Boolean {
        if (mode != Mode.REPORT || index >= cards.size - 1) return false
        onActivity()
        index++
        turn(+1) { fillCard() }
        return true
    }

    fun back(): Boolean {
        if (mode != Mode.REPORT || index == 0) return false
        onActivity()
        index--
        turn(-1) { fillCard() }
        return true
    }

    private fun fillCard() {
        val b = cards.getOrNull(index)
        kicker.text = if (cards.size > 1) "Report · ${index + 1} of ${cards.size}" else "Report"
        dots.set(cards.size, index)
        content.removeAllViews()
        footer.text = when {
            b?.kind == Research.Block.Kind.SOURCES -> "Tap a source to open it. Snap to close."
            index < cards.size - 1 -> "Tap or snap for the next card."
            else -> "Snap to close. It's in Life OS too."
        }
        if (b == null) {
            title.text = reportTitle
            val t = text(summary.ifBlank { "The report came back without a summary." }, 26f).apply {
                setAutoSizeTextTypeUniformWithConfiguration(20, 44, 1, TypedValue.COMPLEX_UNIT_SP)
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { next() }
            }
            content.addView(t, LayoutParams(-1, -1))
            arrive(t, 0)
            return
        }
        title.text = b.title.ifBlank {
            when (b.kind) {
                Research.Block.Kind.LIST -> "Key points"
                Research.Block.Kind.CHART, Research.Block.Kind.FIGURES -> "By the numbers"
                Research.Block.Kind.SOURCES -> "Sources"
                else -> reportTitle
            }
        }
        when (b.kind) {
            Research.Block.Kind.TEXT -> content.addView(scroll(text(b.text, 24f)), LayoutParams(-1, -1))
            Research.Block.Kind.LIST -> content.addView(scroll(points(b.items)), LayoutParams(-1, -1))
            Research.Block.Kind.FIGURES -> content.addView(scroll(figures(b.figures)), LayoutParams(-1, -1))
            Research.Block.Kind.CHART -> {
                val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                col.addView(ChartView(context, b.bars, b.unit, b.line), LinearLayout.LayoutParams(-1, 0, 1f))
                if (b.text.isNotBlank()) col.addView(text(b.text, 17f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6f).toInt() })
                col.setOnClickListener { next() }
                content.addView(col, LayoutParams(-1, -1))
            }
            Research.Block.Kind.IMAGE -> {
                val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                val img = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER; adjustViewBounds = true
                    background = GradientDrawable().apply { cornerRadius = dp(18f); setColor(Color.argb(30, 120, 230, 255)) }
                    outlineProvider = ViewOutlineProvider.BACKGROUND; clipToOutline = true
                    alpha = 0f
                }
                col.addView(img, LinearLayout.LayoutParams(-2, 0, 1f))
                if (b.text.isNotBlank()) col.addView(text(b.text, 18f).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f).toInt() })
                col.setOnClickListener { next() }
                content.addView(col, LayoutParams(-1, -1))
                val at = index
                loadImage(b.imageUrl ?: "") { bmp ->
                    if (mode != Mode.REPORT || index != at) return@loadImage
                    if (bmp != null) { img.setImageBitmap(bmp); img.animate().alpha(1f).setDuration(400).start() } else img.visibility = View.GONE
                }
            }
            Research.Block.Kind.SOURCES -> content.addView(scroll(sources(b.sources)), LayoutParams(-1, -1))
        }
    }

    // ───────── Pieces of a card ─────────

    private fun text(s: String, sp: Float) = TextView(context).apply {
        text = cited(s); setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setLineSpacing(0f, 1.1f)
    }

    /** Citation marks drawn small, raised and lit, so they point at the sources card without getting in the way. */
    private fun cited(s: String): CharSequence {
        val marks = Research.cites(s)
        if (marks.isEmpty()) return s
        val out = SpannableStringBuilder(s)
        for ((range, nums) in marks.asReversed()) {
            val start = range.first
            out.replace(start, range.last + 1, " " + nums)
            val from = start + 1
            val to = from + nums.length
            out.setSpan(SuperscriptSpan(), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.setSpan(RelativeSizeSpan(0.58f), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.setSpan(ForegroundColorSpan(CYAN), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }

    /** Key points: a lit marker and the point, each arriving a beat after the last. */
    private fun points(items: List<String>): View {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        items.forEachIndexed { i, item ->
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(Marker(context), LinearLayout.LayoutParams(dp(18f).toInt(), dp(30f).toInt()).apply { marginEnd = dp(10f).toInt() })
            row.addView(text(item, 22f), LinearLayout.LayoutParams(0, -2, 1f))
            col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = if (i == 0) 0 else dp(12f).toInt() })
            arrive(row, i)
        }
        return col
    }

    /** Big numbers, two to a row. */
    private fun figures(figs: List<Research.Figure>): View {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        figs.chunked(2).forEachIndexed { r, pair ->
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { c, f ->
                val tile = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    val p = dp(14f).toInt(); setPadding(p, dp(10f).toInt(), p, dp(12f).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = dp(18f); setColor(Color.argb(26, 120, 230, 255)); setStroke(dp(1f).toInt(), Color.argb(70, 120, 230, 255))
                    }
                }
                tile.addView(TextView(context).apply {
                    text = f.value; setTextColor(CYAN); typeface = Typeface.DEFAULT_BOLD; maxLines = 1
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f); ellipsize = TextUtils.TruncateAt.END
                    setShadowLayer(dp(10f), 0f, 0f, Color.argb(150, 80, 210, 255))
                })
                tile.addView(TextView(context).apply {
                    text = f.label; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); maxLines = 2
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                })
                if (f.note.isNotBlank()) tile.addView(TextView(context).apply {
                    text = cited(f.note); setTextColor(Color.argb(170, 170, 200, 215)); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                row.addView(tile, LinearLayout.LayoutParams(0, -1, 1f).apply { if (c == 1) marginStart = dp(10f).toInt() })
                arrive(tile, r * 2 + c)
            }
            if (pair.size == 1) row.addView(View(context), LinearLayout.LayoutParams(0, 0, 1f).apply { marginStart = dp(10f).toInt() })
            col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = if (r == 0) 0 else dp(10f).toInt() })
        }
        return col
    }

    /** Sources, numbered as the citations are: a lit number, the page's title and its site. Tap opens it. */
    private fun sources(list: List<Research.Source>): View {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        list.forEachIndexed { i, s ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                val p = dp(10f).toInt(); setPadding(p, p, p, p)
                background = GradientDrawable().apply { cornerRadius = dp(14f); setColor(Color.argb(24, 120, 230, 255)) }
                setOnClickListener { onActivity(); onOpen(s.url) }
            }
            row.addView(TextView(context).apply {
                text = "${i + 1}"; gravity = Gravity.CENTER; setTextColor(CYAN); typeface = Typeface.DEFAULT_BOLD
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(1.5f).toInt(), CYAN) }
            }, LinearLayout.LayoutParams(dp(34f).toInt(), dp(34f).toInt()).apply { marginEnd = dp(12f).toInt() })
            val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            words.addView(TextView(context).apply {
                text = s.title; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f); maxLines = 2
                ellipsize = TextUtils.TruncateAt.END; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            words.addView(TextView(context).apply {
                text = Research.hostOf(s.url); setTextColor(Color.argb(170, 120, 230, 255)); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); maxLines = 1
            })
            row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
            col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = if (i == 0) 0 else dp(8f).toInt() })
            arrive(row, i)
        }
        return col
    }

    /** Each item fades up a beat after the one before it. */
    private fun arrive(v: View, i: Int) {
        v.alpha = 0f; v.translationY = dp(14f)
        v.animate().alpha(1f).translationY(0f).setStartDelay(90L + 70L * min(i, 8)).setDuration(320)
            .setInterpolator(DecelerateInterpolator(1.6f)).start()
    }

    /** Long cards scroll; a tap that isn't a scroll still moves to the next card (except on sources, where rows open). */
    private fun scroll(v: View) = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false; isFillViewport = true; overScrollMode = View.OVER_SCROLL_NEVER
        addView(v, LayoutParams(-1, -2))
        if (cards.getOrNull(index)?.kind != Research.Block.Kind.SOURCES) v.setOnClickListener { next() }
    }

    // ───────── Coming and going ─────────

    /** The card in hand slides out toward the viewer's left as the next comes in from the right ([dir] -1 reverses). */
    private fun turn(dir: Int, fill: () -> Unit) {
        val s = (if (mirroredX) -1 else 1) * dir * dp(36f)
        content.animate().cancel(); title.animate().cancel()
        content.animate().alpha(0f).translationX(-s).setDuration(140).setInterpolator(AccelerateInterpolator()).withEndAction {
            fill()
            content.translationX = s
            content.animate().alpha(1f).translationX(0f).setDuration(260).setInterpolator(DecelerateInterpolator(1.8f)).start()
            title.alpha = 0f; title.animate().alpha(1f).setDuration(260).start()
        }.start()
    }

    private fun slideIn() {
        box.alpha = 1f; content.alpha = 1f; content.translationX = 0f; title.alpha = 1f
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

    private fun clear() {
        mode = Mode.NONE
        content.animate().cancel(); content.removeAllViews(); content.alpha = 1f; content.translationX = 0f
    }

    private fun offscreen(): Float {
        val w = (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).toFloat()
        return (w + dp(60f)) * (if (mirroredX) -1 else 1)
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density

    // ───────── Drawn things ─────────

    /** A counter that rolls up to its new value: a big number over a small caption. */
    private class Stat(ctx: Context, caption: String) : LinearLayout(ctx) {
        private val big = TextView(ctx)
        private var shown = 0
        private var anim: ValueAnimator? = null

        init {
            orientation = VERTICAL
            big.setTextColor(Color.WHITE); big.typeface = Typeface.DEFAULT_BOLD; big.setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
            big.setShadowLayer(14f, 0f, 0f, Color.argb(130, 80, 210, 255)); big.text = "0"; big.maxLines = 1
            addView(big)
            addView(TextView(ctx).apply {
                text = caption; setTextColor(Color.argb(180, 120, 230, 255)); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); letterSpacing = 0.05f
                maxLines = 1
            })
        }

        fun set(v: Int, now: Boolean = false) {
            if (now) { anim?.cancel(); shown = v; big.text = "$v"; return }
            if (v == shown) return
            anim?.cancel()
            val from = shown
            shown = v
            anim = ValueAnimator.ofInt(from, v).apply {
                duration = (250L + 60L * abs(v - from)).coerceAtMost(900L); interpolator = DecelerateInterpolator()
                addUpdateListener { big.text = "${it.animatedValue}" }
                start()
            }
            big.animate().cancel(); big.scaleX = 1.18f; big.scaleY = 1.18f; big.pivotX = 0f
            big.animate().scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(OvershootInterpolator(2f)).start()
        }

        fun text(s: String) { big.text = s }
    }

    /** The live core of the board: rings, a slow sweep, and a point of light for every source read and block built. */
    private class OrbitView(ctx: Context) : View(ctx) {
        private val d = ctx.resources.displayMetrics.density
        private var stage = 0
        /** When each source and block first appeared, so new ones flare in. */
        private val bornS = ArrayList<Long>()
        private val bornB = ArrayList<Long>()
        private var doneAt = 0L
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.argb(70, 120, 230, 255) }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CYAN }
        private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
        private val core = Paint(Paint.ANTI_ALIAS_FLAG)
        private val sweep = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; alpha = 90 }
        private val m = Matrix()

        fun reset() { stage = 0; bornS.clear(); bornB.clear(); doneAt = 0; invalidate() }

        fun set(s: Int, b: Int, st: Int) {
            val t = SystemClock.uptimeMillis()
            // New ones arrive one after another rather than all at once.
            var k = 0
            while (bornS.size < min(s, 36)) bornS += t + 110L * k++
            k = 0
            while (bornB.size < min(b, 12)) bornB += t + 140L * k++
            stage = max(stage, st)
            invalidate()
        }

        fun complete() { doneAt = SystemClock.uptimeMillis(); stage = Research.STAGES.size - 1; invalidate() }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            val r = min(w, h) / 2f
            if (r <= 0f) return
            core.shader = RadialGradient(w / 2f, h / 2f, r * 0.34f,
                intArrayOf(Color.argb(255, 210, 250, 255), Color.argb(150, 120, 230, 255), Color.TRANSPARENT),
                floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
            sweep.shader = SweepGradient(w / 2f, h / 2f, intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(200, 120, 230, 255)),
                floatArrayOf(0f, 0.72f, 1f))
        }

        override fun onDraw(c: Canvas) {
            val t = SystemClock.uptimeMillis()
            val cx = width / 2f
            val cy = height / 2f
            val r = min(width, height) / 2f * 0.92f
            if (r <= 0f) return
            val radii = floatArrayOf(r * 0.48f, r * 0.72f, r * 0.96f)
            ring.strokeWidth = 1.2f * d
            radii.forEach { c.drawCircle(cx, cy, it, ring) }

            // The sweep goes round faster as the work goes deeper, and stops once it's done.
            val flare = if (doneAt > 0) ((t - doneAt) / 650f).coerceIn(0f, 1f) else 0f
            if (doneAt == 0L) {
                val speed = 0.05f + 0.025f * stage
                m.setRotate((t * speed) % 360f, cx, cy)
                sweep.shader?.setLocalMatrix(m)
                sweep.strokeWidth = r * 0.5f
                c.drawCircle(cx, cy, r * 0.72f, sweep)
            }

            // The core breathes; when the report lands it swells and brightens.
            val grow = (1f + 0.06f * sin(t / 520.0).toFloat()) * (1f + 0.5f * flare)
            c.save(); c.scale(grow, grow, cx, cy); c.drawCircle(cx, cy, r * 0.34f, core); c.restore()

            // Sources orbit on the outer rings, blocks on the inner one.
            for (i in bornS.indices) {
                val age = t - bornS[i]
                if (age < 0) continue
                val ringR = radii[1 + i % 2]
                val a = (i * 137.5 * PI / 180) + t / (if (i % 2 == 0) 9000.0 else -12000.0)
                point(c, cx + (ringR * cos(a)).toFloat(), cy + (ringR * sin(a)).toFloat(), age, 3.2f * d, flare, false)
            }
            for (i in bornB.indices) {
                val age = t - bornB[i]
                if (age < 0) continue
                val a = (i * 2 * PI / max(bornB.size, 1)) - t / 7000.0
                point(c, cx + (radii[0] * cos(a)).toFloat(), cy + (radii[0] * sin(a)).toFloat(), age, 4.6f * d, flare, true)
            }
            if (isShown) postInvalidateOnAnimation()
        }

        private fun point(c: Canvas, x: Float, y: Float, age: Long, size: Float, flare: Float, square: Boolean) {
            val pop = if (age < 500) 1f + 1.6f * (1f - age / 500f) else 1f
            val s = size * pop * (1f + 0.6f * flare)
            halo.shader = RadialGradient(x, y, s * 3.2f, Color.argb(if (age < 500) 200 else 110, 120, 230, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawCircle(x, y, s * 3.2f, halo)
            if (square) { c.save(); c.rotate(45f, x, y); c.drawRect(x - s, y - s, x + s, y + s, dot); c.restore() }
            else c.drawCircle(x, y, s, dot)
        }
    }

    /** The five stages as a timeline: done ones ticked, the current one pulsing, the rest waiting. */
    private class StagesView(ctx: Context) : View(ctx) {
        private val d = ctx.resources.displayMetrics.density
        private val sd = ctx.resources.displayMetrics.scaledDensity
        var lit = 0; private set
        private var done = false
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(60, 120, 230, 255) }
        private val lineOn = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CYAN }
        private val node = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CYAN }
        private val ringP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = CYAN }
        private val dim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.argb(80, 120, 230, 255) }
        private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; color = Color.rgb(6, 14, 20); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        private val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
        private val path = Path()

        fun reset() { lit = 0; done = false; invalidate() }

        fun set(i: Int, done: Boolean) {
            lit = i.coerceIn(0, Research.STAGES.size - 1)
            this.done = done
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            val t = SystemClock.uptimeMillis()
            val n = Research.STAGES.size
            val rowH = height.toFloat() / n
            if (rowH <= 0f) return
            val nodeR = min(9 * d, rowH * 0.22f)
            val x = nodeR * 2.2f
            label.textSize = min(21 * sd, rowH * 0.42f)
            for (i in 0 until n - 1) {
                val y0 = rowH * i + rowH / 2
                val y1 = y0 + rowH
                c.drawRect(x - 1.2f * d, y0 + nodeR, x + 1.2f * d, y1 - nodeR, if (i < lit || done) lineOn else line)
            }
            for (i in 0 until n) {
                val y = rowH * i + rowH / 2
                val isDone = i < lit || done
                val isNow = i == lit && !done
                when {
                    isDone -> {
                        c.drawCircle(x, y, nodeR, node)
                        tick.strokeWidth = nodeR * 0.32f
                        path.reset()
                        path.moveTo(x - nodeR * 0.45f, y); path.lineTo(x - nodeR * 0.1f, y + nodeR * 0.38f); path.lineTo(x + nodeR * 0.5f, y - nodeR * 0.35f)
                        c.drawPath(path, tick)
                    }
                    isNow -> {
                        val p = (t % 1400) / 1400f
                        ringP.strokeWidth = 2 * d
                        ringP.alpha = 255; c.drawCircle(x, y, nodeR, ringP)
                        c.drawCircle(x, y, nodeR * 0.45f, node)
                        ringP.alpha = (200 * (1f - p)).toInt(); c.drawCircle(x, y, nodeR * (1f + 1.4f * p), ringP)
                    }
                    else -> { dim.strokeWidth = 1.5f * d; c.drawCircle(x, y, nodeR * 0.7f, dim) }
                }
                label.color = when {
                    isNow -> Color.WHITE
                    isDone -> Color.argb(200, 120, 230, 255)
                    else -> Color.argb(90, 170, 200, 215)
                }
                label.isFakeBoldText = isNow
                val tx = x + nodeR + 12 * d
                val words = TextUtils.ellipsize(Research.STAGES[i], label, (width - tx).coerceAtLeast(1f), TextUtils.TruncateAt.END).toString()
                c.drawText(words, tx, y + label.textSize * 0.36f, label)
            }
            if (isShown && !done) postInvalidateOnAnimation()
        }
    }

    /** Bars that grow in, or a line with a soft fill when the report asked for one. Label, mark, value. */
    private class ChartView(ctx: Context, private val bars: List<Pair<String, Double>>, private val unit: String, private val line: Boolean) : View(ctx) {
        private val d = ctx.resources.displayMetrics.density
        private val sd = ctx.resources.displayMetrics.scaledDensity
        private val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = 17 * sd; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CYAN; textSize = 17 * sd; typeface = Typeface.DEFAULT_BOLD }
        private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(34, 120, 230, 255) }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; color = CYAN; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        private val path = Path()
        private var grow = 0f
        private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 800; startDelay = 120; interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener { grow = it.animatedValue as Float; invalidate() }
        }

        override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
        override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

        override fun onDraw(c: Canvas) {
            if (bars.isEmpty() || width <= 0 || height <= 0) return
            if (line && bars.size >= 2) drawLine(c) else drawBars(c)
        }

        private fun drawBars(c: Canvas) {
            val peak = bars.maxOf { abs(it.second) }.takeIf { it > 0 } ?: 1.0
            val rowH = height.toFloat() / bars.size
            val labelW = width * 0.32f
            val valueW = width * 0.22f
            val barX = labelW + 10 * d
            val barW = (width - barX - valueW - 8 * d).coerceAtLeast(10f)
            bar.shader = LinearGradient(barX, 0f, barX + barW, 0f, Color.rgb(60, 160, 210), CYAN, Shader.TileMode.CLAMP)
            bars.forEachIndexed { i, (name, v) ->
                val mid = rowH * i + rowH / 2
                val text = TextUtils.ellipsize(name, label, labelW, TextUtils.TruncateAt.END).toString()
                c.drawText(text, 0f, mid + label.textSize / 3, label)
                val h = (rowH * 0.46f).coerceAtMost(26 * d)
                r.set(barX, mid - h / 2, barX + barW, mid + h / 2); c.drawRoundRect(r, h / 2, h / 2, track)
                val g = (grow * 1.15f - 0.15f * i / bars.size).coerceIn(0f, 1f)
                r.set(barX, mid - h / 2, barX + max(h, (barW * (abs(v) / peak)).toFloat() * g), mid + h / 2); c.drawRoundRect(r, h / 2, h / 2, bar)
                value.alpha = (255 * g).toInt()
                c.drawText(fmt(v), barX + barW + 8 * d, mid + value.textSize / 3, value)
            }
        }

        private fun drawLine(c: Canvas) {
            val lo = min(0.0, bars.minOf { it.second })
            val hi = bars.maxOf { it.second }.takeIf { it > lo } ?: (lo + 1)
            val top = value.textSize * 1.6f
            val bottom = height - label.textSize * 1.8f
            val left = 8 * d
            val right = width - 8 * d
            val step = (right - left) / (bars.size - 1)
            fun yOf(v: Double) = (bottom - (bottom - top) * ((v - lo) / (hi - lo))).toFloat()
            c.drawRect(left, bottom, right, bottom + 1.2f * d, track)
            val shown = (bars.size - 1) * grow
            path.reset()
            for (i in bars.indices) {
                val x = left + step * i
                val y = yOf(bars[i].second)
                if (i == 0) { path.moveTo(x, y); continue }
                if (i <= shown) { path.lineTo(x, y); continue }
                val f = shown - (i - 1)
                if (f > 0f) {
                    val px = left + step * (i - 1)
                    val py = yOf(bars[i - 1].second)
                    path.lineTo(px + (x - px) * f, py + (y - py) * f)
                }
                break
            }
            val area = Path(path)
            area.lineTo(left + step * shown, bottom); area.lineTo(left, bottom); area.close()
            fill.shader = LinearGradient(0f, top, 0f, bottom, Color.argb(90, 120, 230, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawPath(area, fill)
            stroke.strokeWidth = 3 * d
            c.drawPath(path, stroke)
            val every = max(1, (bars.size + 5) / 6)
            value.alpha = 255
            bars.forEachIndexed { i, (name, v) ->
                if (i > shown + 0.01f) return@forEachIndexed
                val x = left + step * i
                val y = yOf(v)
                c.drawCircle(x, y, 4.5f * d, value)
                if (i % every == 0 || i == bars.size - 1) {
                    val tv = fmt(v)
                    val tw = value.measureText(tv)
                    c.drawText(tv, (x - tw / 2).coerceIn(0f, (width - tw).coerceAtLeast(0f)), y - 10 * d, value)
                    val ln = TextUtils.ellipsize(name, label, step * every * 0.95f, TextUtils.TruncateAt.END).toString()
                    val lw = label.measureText(ln)
                    c.drawText(ln, (x - lw / 2).coerceIn(0f, (width - lw).coerceAtLeast(0f)), bottom + label.textSize * 1.3f, label)
                }
            }
        }

        private fun fmt(v: Double): String {
            val n = if (v == Math.floor(v) && abs(v) < 1e9) v.toLong().toString() else "%.1f".format(v)
            return when {
                unit.isBlank() -> n
                unit == "$" || unit == "£" || unit == "€" -> unit + n
                unit == "%" -> n + unit
                else -> "$n $unit"
            }
        }
    }

    /** Where you are in the report: one dot per card, the current one long and lit. */
    private class DotsView(ctx: Context) : View(ctx) {
        private var n = 0
        private var at = 0
        private val on = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CYAN }
        private val off = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 120, 230, 255) }
        private val r = RectF()

        fun set(count: Int, current: Int) { n = count; at = current; invalidate() }

        override fun onDraw(c: Canvas) {
            if (n <= 1 || width <= 0) return
            val h = height * 0.5f
            val gap = h * 0.9f
            val wide = h * 3f
            val total = (n - 1) * (h + gap) + wide
            val scale = if (total > width) width / total else 1f
            var x = width - total * scale
            val y = height / 2f
            for (i in 0 until n) {
                val w = (if (i == at) wide else h) * scale
                r.set(x, y - h * scale / 2, x + w, y + h * scale / 2)
                c.drawRoundRect(r, h, h, if (i == at) on else off)
                x += w + gap * scale
            }
        }
    }

    /** The lit marker beside a key point. */
    private class Marker(ctx: Context) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CYAN }
        private val halo = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(c: Canvas) {
            if (width <= 0) return
            val x = width / 2f
            val y = height * 0.55f
            val s = width * 0.2f
            halo.shader = RadialGradient(x, y, s * 3f, Color.argb(150, 120, 230, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawCircle(x, y, s * 3f, halo)
            c.save(); c.rotate(45f, x, y); c.drawRect(x - s, y - s, x + s, y + s, p); c.restore()
        }
    }

    companion object {
        private val CYAN = Color.rgb(120, 230, 255)
    }
}
