package com.jondude.deskghost

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.AccelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** One thing to present: a short heading, the main text, optionally a picture, and what Jon asked. */
data class Card(val title: String, val body: String, val image: Bitmap? = null, val asked: String = "", val art: List<FloatArray>? = null)

/**
 * The card that slides in from the viewer's right while the eyes step aside. Big, high-contrast text
 * sized to fill the space, so it reads through the mirror box. A picture, when there is one, sits above the text.
 */
class CardPanel(ctx: Context) : FrameLayout(ctx) {
    private val box = LinearLayout(ctx)
    private val asked = TextView(ctx)
    private val title = TextView(ctx)
    private val image = ImageView(ctx)
    private val body = TextView(ctx)
    private val footer = TextView(ctx)
    /** Set when the whole screen is mirrored left-right, so "from the right" still means the viewer's right. */
    var mirroredX = false
    val showing get() = visibility == View.VISIBLE && translationX == 0f

    init {
        visibility = View.GONE
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER_VERTICAL
        box.background = GradientDrawable().apply {
            cornerRadius = dp(26f); setColor(Color.rgb(10, 18, 24)); setStroke(dp(2f).toInt(), Color.argb(150, 120, 230, 255))
        }
        val pad = dp(22f).toInt()
        box.setPadding(pad, pad, pad, pad)

        asked.setTextColor(Color.argb(170, 170, 200, 215)); asked.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        asked.maxLines = 1; asked.ellipsize = android.text.TextUtils.TruncateAt.END
        title.setTextColor(Color.rgb(120, 230, 255)); title.typeface = Typeface.DEFAULT_BOLD
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f); title.maxLines = 2
        image.scaleType = ImageView.ScaleType.FIT_CENTER; image.adjustViewBounds = true
        body.setTextColor(Color.WHITE); body.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        body.gravity = Gravity.CENTER_VERTICAL
        body.setAutoSizeTextTypeUniformWithConfiguration(22, 80, 2, TypedValue.COMPLEX_UNIT_SP)
        body.setLineSpacing(0f, 1.08f)

        box.addView(asked, LinearLayout.LayoutParams(-1, -2))
        box.addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4f).toInt() })
        box.addView(image, LinearLayout.LayoutParams(-1, 0, 1.2f).apply { topMargin = dp(10f).toInt() })
        box.addView(body, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8f).toInt() })
        footer.setTextColor(Color.argb(200, 120, 230, 255)); footer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        footer.visibility = View.GONE
        box.addView(footer, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6f).toInt() })
        addView(box, LayoutParams(-1, -1))
    }

    /** Swap what's on the card in place (listening → what was heard → the answer), with a soft crossfade. */
    fun update(c: Card) {
        if (visibility != View.VISIBLE) { show(c); return }
        box.animate().cancel()
        box.animate().alpha(0f).setDuration(120).withEndAction { fill(c); box.animate().alpha(1f).setDuration(180).start() }.start()
    }

    /** A small line at the bottom of the card, e.g. "Listening for a follow-up…"; blank hides it. */
    fun footer(text: String) {
        footer.text = text
        if (text.isBlank()) footer.animate().alpha(0f).setDuration(200).withEndAction { footer.visibility = View.GONE }.start()
        else { footer.alpha = 0f; footer.visibility = View.VISIBLE; footer.animate().alpha(1f).setDuration(250).start() }
    }

    /** Live text while listening, without any animation. */
    fun live(text: String) { body.text = text }

    private fun fill(c: Card) {
        footer.visibility = View.GONE
        asked.text = if (c.asked.isBlank()) "" else "“${c.asked}”"
        asked.visibility = if (c.asked.isBlank()) View.GONE else View.VISIBLE
        title.text = c.title
        title.visibility = if (c.title.isBlank()) View.GONE else View.VISIBLE
        if (c.art != null) image.setImageDrawable(StrokeDrawable(c.art).also { it.start() }) else image.setImageBitmap(c.image)
        val pic = c.image != null || c.art != null
        image.visibility = if (pic) View.VISIBLE else View.GONE
        (image.layoutParams as LinearLayout.LayoutParams).weight = if (c.art != null && c.body.isBlank()) 3f else 1.2f
        body.text = c.body
        body.visibility = if (c.body.isBlank()) View.GONE else View.VISIBLE
        // With a picture, the text gets less room; without, it fills the card.
        (body.layoutParams as LinearLayout.LayoutParams).weight = if (!pic) 1f else 0.5f
    }

    fun show(c: Card) {
        fill(c)
        box.alpha = 1f
        val off = offscreen()
        if (visibility != View.VISIBLE) { translationX = off; alpha = 1f; visibility = View.VISIBLE }
        animate().cancel()
        animate().translationX(0f).setDuration(480).setInterpolator(DecelerateInterpolator(2f)).start()
    }

    fun hide(after: (() -> Unit)? = null) {
        if (visibility != View.VISIBLE) { after?.invoke(); return }
        animate().cancel()
        animate().translationX(offscreen()).setDuration(380).setInterpolator(AccelerateInterpolator(1.6f))
            .withEndAction { visibility = View.GONE; image.setImageBitmap(null); after?.invoke() }.start()
    }

    /** Just past the viewer's right edge. */
    private fun offscreen(): Float {
        val w = (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).toFloat()
        return (w + dp(60f)) * (if (mirroredX) -1 else 1)
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density

    companion object {
        /** On screen 5–10 s: longer for more words or a picture. */
        fun secondsFor(c: Card): Long {
            val words = (c.title + " " + c.body).split(Regex("\\s+")).count { it.isNotBlank() }
            if (c.art != null) return 12 // time to watch it draw, then admire it
            return (5 + words / 6 + (if (c.image != null) 2 else 0)).toLong().coerceIn(5, 10)
        }
    }
}
