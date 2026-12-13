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

/** Winter's frame counter: the launcher's letters on a dark stroke of the brush that marks the choice in its menus. */
class WinterLook(private val ctx: Context) : HudLook() {
    override val text = 0xFFEEF2F8.toInt()
    override val muted = 0xFFC8D2E2.toInt()
    override val fpsSize = 27f
    override val rowSize = 12.5f
    override val atRight = true
    /** The stroke thins out to the left: it goes on well past the words. */
    override val padding = floatArrayOf(84f, 3f, 16f, 6f)

    private val head = Winter.font(ctx, "head", 800)
    private val body = Winter.font(ctx, "body", 600)

    override fun face(bold: Boolean): Typeface = if (bold) head else body

    override fun card(density: Float): Drawable = Stroke(ctx)

    /** "60 к/с  16,6 мс": whole frames, large (the measure reads 60.6 at a limit of 60); the rest small beside it. */
    override fun fps(fps: String, frameMs: String, generated: String): CharSequence {
        val n = fps.toFloatOrNull()
        val sb = SpannableStringBuilder(if (n == null || n <= 0f) "—" else (n + 0.3f).toInt().toString())
        val start = sb.length
        sb.append("  ").append(tr("fps", "к/с", "к/с")).append("    ").append(if (L10n.russian) frameMs.replace('.', ',') else frameMs)
        for (s in listOf(ForegroundColorSpan(muted), RelativeSizeSpan(rowSize / fpsSize), TypefaceSpan(body)))
            sb.setSpan(s, start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }

    /** The brush stroke, dark and dense enough for white letters over snow. It has no size of its own. */
    private class Stroke(ctx: Context) : Drawable() {
        private val picture = runCatching { ctx.assets.open("ui/smear.png").use { BitmapFactory.decodeStream(it) } }.getOrNull()
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(floatArrayOf(0f, 0f, 0f, 0f, 8f, 0f, 0f, 0f, 0f, 13f, 0f, 0f, 0f, 0f, 24f, 0f, 0f, 0f, 6.5f, 0f))
        }

        override fun draw(c: Canvas) {
            val save = c.save()
            c.scale(-1f, 1f, bounds.exactCenterX(), 0f)
            picture?.let { c.drawBitmap(it, null, bounds, paint) }
            c.restoreToCount(save)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(f: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
