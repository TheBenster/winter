package com.K1rAQu.Machlator

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Winter's words over the game, in the launcher's letters on the dark brush stroke that marks the choice in its menus:
 *  - the frame counter at the top right (the game's own menus have their headings at the left). LiveSettings.HUD_*: off;
 *    frames per second and the frame time; the same with the load and the temperatures;
 *  - a note at the bottom, shown for a moment whatever the counter's mode (a controller came, Back was pressed once).
 * Neither takes a touch.
 */
class GameHud(private val ctx: Context) {
    companion object {
        const val WARN = 0xFFFFB84D.toInt()
        const val DANGER = 0xFFFF5D6C.toInt()
        private const val TEXT = 0xFFEEF2F8.toInt()
        private const val MUTED = 0xFFC8D2E2.toInt()
        private const val FPS_SIZE = 27f
        private const val ROW_SIZE = 12.5f
        private const val NOTE_MS = 3500L
    }

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()
    private val head = Winter.font(ctx, "head", 800)
    private val body = Winter.font(ctx, "body", 600)

    private fun row(size: Float, color: Int, face: Typeface): TextView = TextView(ctx).apply {
        setTextColor(color)
        textSize = size
        typeface = face
        fontFeatureSettings = "tnum"  // digits of one width: the numbers do not jump
        setShadowLayer(3f, 0f, 1f, 0xB0000000.toInt())
        isSingleLine = true
    }

    private val fps = row(FPS_SIZE, TEXT, head)
    val load: TextView = row(ROW_SIZE, MUTED, body)
    val temps: TextView = row(ROW_SIZE, MUTED, body)

    private val card = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.END
        background = Stroke(ctx, toRight = true)
        // The stroke thins out to the left: it goes on well past the words.
        setPadding(dp(84f), dp(3f), dp(16f), dp(6f))
        // Each row as wide as its words: a row stretched to the card is not measured again when its text grows.
        for (v in listOf(fps, load, temps)) addView(v, LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    private val note = row(16f, TEXT, body).apply {
        isSingleLine = false
        maxLines = 3
        gravity = Gravity.CENTER_HORIZONTAL
        background = Stroke(ctx, toRight = false)
        setPadding(dp(30f), dp(8f), dp(72f), dp(10f))
        visibility = View.GONE
    }

    /** The counter and the note's place, over what [parent] holds so far. */
    fun addTo(parent: FrameLayout) {
        fun place(gravity: Int) = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, gravity).apply {
            setMargins(dp(14f), dp(8f), dp(14f), dp(8f))  // clear of the screen's rounded corners
        }
        parent.addView(card, place(Gravity.TOP or Gravity.END))
        parent.addView(note, place(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(26f) })
    }

    var mode = LiveSettings.HUD_OFF
        set(v) {
            field = v
            val full = if (detailed) View.VISIBLE else View.GONE
            load.visibility = full
            temps.visibility = full
            show()
        }

    /** Whether the rows under the counter are on screen (they are filled only then). */
    val detailed: Boolean get() = mode >= LiveSettings.HUD_FULL

    /** True: the counter waits for the game's picture. */
    var held = true
        set(v) {
            field = v
            show()
        }

    private fun show() { card.visibility = if (held || mode == LiveSettings.HUD_OFF) View.GONE else View.VISIBLE }

    init { show() }

    /** "60 к/с  16,6 мс": whole frames, large (the measure reads 60.6 at a limit of 60); the rest small beside it. */
    fun setFps(fpsX10: Long) {
        val sb = SpannableStringBuilder(if (fpsX10 <= 0L) "—" else ((fpsX10 + 3) / 10).toString())
        val start = sb.length
        sb.append("  ").append(tr("fps", "к/с"))
        if (fpsX10 > 0L) sb.append("    ").append(decimal(10_000.0 / fpsX10)).append(tr(" ms", " мс"))
        for (s in listOf(ForegroundColorSpan(MUTED), RelativeSizeSpan(ROW_SIZE / FPS_SIZE), TypefaceSpan(body)))
            sb.setSpan(s, start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        fps.text = sb
    }

    /** One decimal, with the comma of the Russian interface. */
    fun decimal(v: Double): String = String.format(java.util.Locale.US, "%.1f", v).let { if (L10n.russian) it.replace('.', ',') else it }

    /** "label value   label value": the labels quiet, the values in the text colour (or the colour they carry). */
    fun line(vararg parts: Pair<String, CharSequence>): CharSequence {
        val sb = SpannableStringBuilder()
        for ((label, value) in parts) {
            if (sb.isNotEmpty()) sb.append("   ")
            sb.append(label).append(' ')
            val start = sb.length
            sb.append(value)
            if (value !is Spanned) sb.setSpan(ForegroundColorSpan(TEXT), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    /** A value in a state colour ([WARN], [DANGER]). */
    fun colored(text: String, color: Int): CharSequence = SpannableStringBuilder(text).apply {
        setSpan(ForegroundColorSpan(color), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private val hideNote = Runnable { note.animate().alpha(0f).setDuration(350L).withEndAction { note.visibility = View.GONE }.start() }

    /** Shows [text] at the bottom for a moment; [stays]: until the screen goes. */
    fun say(text: String, stays: Boolean = false, ms: Long = NOTE_MS) {
        note.removeCallbacks(hideNote)
        note.animate().cancel()
        note.text = text
        note.alpha = 1f
        note.visibility = View.VISIBLE
        if (!stays) note.postDelayed(hideNote, ms)
    }

    /** The brush stroke, dark and dense enough for white letters over snow. It has no size of its own. */
    private class Stroke(ctx: Context, private val toRight: Boolean) : Drawable() {
        private val picture = runCatching { ctx.assets.open("ui/smear.png").use { BitmapFactory.decodeStream(it) } }.getOrNull()
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(floatArrayOf(0f, 0f, 0f, 0f, 8f, 0f, 0f, 0f, 0f, 13f, 0f, 0f, 0f, 0f, 24f, 0f, 0f, 0f, 6.5f, 0f))
        }

        override fun draw(c: Canvas) {
            val save = c.save()
            if (toRight) c.scale(-1f, 1f, bounds.exactCenterX(), 0f)
            picture?.let { c.drawBitmap(it, null, bounds, paint) }
            c.restoreToCount(save)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(f: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
