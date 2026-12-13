package com.K1rAQu.Machlator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.max

/**
 * Winter's screen between "Play" and the game's first frame: the valley at night, over which the northern lights come
 * up from the left as the shaders are built, how many are ready, and two ways out of the wait: A starts the game now
 * (what is built is kept), B goes back to the launcher. Drawn on a stage of 1600 x 900 like the launcher's screens.
 */
class WinterLoading(ctx: Context, private val what: String, private val shadersOnly: Boolean) : LoadingView(ctx, "", null) {
    /** A (true: cancel) was pressed; the runtime ends the warm-up after the shaders under way. */
    var onStop: (cancel: Boolean) -> Unit = {}

    private val night = picture("ui/night.jpg")
    private val dark = picture("ui/night0.jpg")
    private val head = font("ui/fonts/head.ttf", 800, Typeface.BOLD)
    private val body = font("ui/fonts/body.ttf", 500, Typeface.NORMAL)
    private val bold = font("ui/fonts/body.ttf", 700, Typeface.BOLD)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val src = Rect()
    private val dst = RectF()
    private val keyA = RectF()
    private val keyB = RectF()
    private var stage = 0
    private var done = 0
    private var total = 0
    private var stopped = 0  // 1 = skipped, 2 = cancelled
    private var pressed = 0
    private var ready = false  // the parent's constructor calls set() before the fields above exist

    init {
        removeAllViews()
        ready = true
        setWillNotDraw(false)
        setBackgroundColor(NIGHT)
    }

    private fun picture(name: String): Bitmap? = runCatching {
        context.assets.open(name).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }) }
    }.getOrNull()

    /** The launcher's own fonts are variable ones: the weight is an axis of the file. */
    private fun font(name: String, weight: Int, style: Int): Typeface = runCatching {
        Typeface.Builder(context.assets, name).setFontVariationSettings("'wght' $weight").setWeight(weight).build()
    }.getOrNull() ?: Typeface.create("sans-serif-condensed", style)

    override fun set(stage: Int, done: Int, total: Int, secs: Long, heat: Int) {
        if (!ready) return
        this.stage = stage
        this.done = done
        this.total = total
        invalidate()
    }

    override fun starting() {}

    private val building: Boolean get() = (stage == 1 || stage == 2) && total > 0 && stopped == 0

    /** The share of the shaders that is built: the translation of their sources is the first tenth. */
    private fun share(): Float = when {
        stage == 1 && total > 0 -> 0.1f * done / total
        stage == 2 && total > 0 -> 0.1f + 0.9f * done / total
        stage >= 3 -> 1f
        else -> 0f
    }

    /** True when the press is the screen's: while shaders are built, A and B (and Back). */
    fun onKey(e: KeyEvent): Boolean {
        if (visibility != VISIBLE || alpha < 1f) return false
        val b = when (e.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> 1
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> 2
            else -> return false
        }
        if (!building) return stopped == 2 || (stage in 1..2)
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) press(b)
        return true
    }

    private fun press(b: Int) {
        if (!building || (b == 1 && shadersOnly)) return
        stopped = b
        onStop(b == 2)
        invalidate()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val at = if (keyA.contains(e.x, e.y)) 1 else if (keyB.contains(e.x, e.y)) 2 else 0
        if (e.actionMasked == MotionEvent.ACTION_DOWN) pressed = at
        if (e.actionMasked == MotionEvent.ACTION_UP && at != 0 && at == pressed) press(at)
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))

    private fun cover(c: Canvas, b: Bitmap?, w: Float, h: Float) {
        if (b == null) return
        val k = max(w / b.width, h / b.height)
        val bw = b.width * k
        val bh = b.height * k
        src.set(0, 0, b.width, b.height)
        // The picture's lower edge is snow: what does not fit is cut there, not in the sky.
        dst.set((w - bw) / 2, (h - bh) * 0.6f, (w + bw) / 2, (h - bh) * 0.6f + bh)
        paint.shader = null
        paint.color = -1
        c.drawBitmap(b, src, dst, paint)
    }

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, face: Typeface, right: Boolean = false): Float {
        paint.shader = null
        paint.color = color
        paint.typeface = face
        paint.textSize = size
        val w = paint.measureText(s)
        c.drawText(s, if (right) x - w else x, y, paint)
        return w
    }

    private fun key(c: Canvas, letter: String, label: String, right: Float, y: Float, k: Float, at: RectF): Float {
        paint.typeface = body
        paint.textSize = 24 * k
        val left = right - paint.measureText(label) - 48 * k
        at.set(left - 12 * k, y - 36 * k, right + 12 * k, y + 36 * k)
        paint.shader = null
        paint.color = LIGHT
        c.drawCircle(left + 18 * k, y, 18 * k, paint)
        paint.typeface = bold
        paint.textSize = 22 * k
        paint.color = NIGHT
        c.drawText(letter, left + 18 * k - paint.measureText(letter) / 2, y + 8 * k, paint)
        text(c, label, left + 48 * k, y + 8 * k, 24 * k, LIGHT, body)
        return left - 36 * k
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val k = minOf(w / 1600f, h / 900f)
        val left = (w - 1600 * k) / 2 + 96 * k
        val right = w - left
        val p = share()
        cover(c, if (p >= 1f && night != null) night else dark, w, h)
        // The lights come up from the left with a soft edge.
        if (night != null && p > 0f && p < 1f) {
            val edge = w * 0.22f
            val x = (w + edge) * p
            val save = c.saveLayer(0f, 0f, w, h, null)
            cover(c, night, w, h)
            paint.shader = LinearGradient(x - edge, 0f, x, 0f, -0x1000000, 0, Shader.TileMode.CLAMP)
            paint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
            c.drawRect(0f, 0f, w, h, paint)
            paint.xfermode = null
            paint.shader = null
            c.restoreToCount(save)
        }
        paint.color = -1
        paint.shader = LinearGradient(0f, h, 0f, h - 330 * k, intArrayOf(0xFF06090F.toInt(), 0xFF06090F.toInt(), 0xDB06090F.toInt(), 0x0006090F),
            floatArrayOf(0f, 0.24f, 0.58f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, h - 330 * k, w, h, paint)

        val title = when {
            stopped == 2 -> tr("Stopping", "Останавливаем")
            stage == 1 || stage == 2 -> if (stopped == 1) tr("Starting the game", "Запускаем игру") else tr("Building shaders", "Собираем шейдеры")
            shadersOnly && stage >= 3 -> tr("Done", "Готово")
            else -> tr("Starting the game", "Запускаем игру")
        }
        text(c, title.uppercase(), left, h - 150 * k, 84 * k, WHITE, head)
        if (building) {
            val shown = if (stage == 2) done else 0
            val ofAll = if (stage == 2) tr("of $total", "из $total") else ""
            val n = if (ofAll.isEmpty()) 0f else text(c, ofAll, right, h - 150 * k, 30 * k, SOFT, body, right = true) + 14 * k
            if (n > 0f) text(c, shown.toString(), right - n, h - 150 * k, 84 * k, WHITE, head, right = true)
        }
        paint.shader = null
        paint.color = 0x33E9EEF6
        val top = h - 126 * k
        c.drawRect(left, top, right, top + 8 * k, paint)
        paint.color = GREEN
        if (building || (stage >= 3 && shadersOnly)) c.drawRect(left, top, left + (right - left) * p, top + 8 * k, paint)
        else {
            // No number to show: a block a quarter of the bar wide, there and back in 1.6 s.
            val t = (SystemClock.uptimeMillis() % 1600L) / 1600f
            val q = if (t < 0.5f) t * 2f else 2f - t * 2f
            val x = left + (right - left) * 0.75f * (q * q * (3f - 2f * q))
            if (!still) c.drawRect(x, top, x + (right - left) * 0.25f, top + 8 * k, paint)
            if (!still && visibility == VISIBLE) postInvalidateOnAnimation()
        }
        text(c, what, left, h - 52 * k, 24 * k, SOFT, body)
        keyA.setEmpty()
        keyB.setEmpty()
        if (building) {
            val next = key(c, "B", tr("Cancel", "Отмена"), right, h - 60 * k, k, keyB)
            if (!shadersOnly) key(c, "A", tr("Skip and play", "Пропустить и играть"), next, h - 60 * k, k, keyA)
        }
    }

    private companion object {
        const val NIGHT = 0xFF0A101C.toInt()
        const val LIGHT = 0xFFE9EEF6.toInt()
        const val WHITE = 0xFFEEF2F8.toInt()
        const val SOFT = 0xFFC3CEDF.toInt()
        const val GREEN = 0xFF5FE0B0.toInt()
    }
}
