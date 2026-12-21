package com.K1rAQu.Machlator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF

/**
 * Winter's on-screen buttons: strokes of the brush that paints its menus, the launcher's letters, orange under the
 * finger. The strokes are white masks in assets/pad, tinted here.
 */
class WinterPainter(ctx: Context) {
    private companion object {
        const val NIGHT = 0xFF0A101C.toInt()
        const val PALE = 0xFFEEF2F8.toInt()
        const val ORANGE = 0xFFF2A24B.toInt()
        const val BODY = 0.80f   // dark enough for pale letters over snow
        const val RIM = 0.62f
    }

    private val assets = ctx.assets
    private fun part(name: String): Bitmap? =
        runCatching { assets.open("pad/$name.png").use { BitmapFactory.decodeStream(it) } }.getOrNull()

    private val dab = part("dab")        // a round dab: buttons, the knob of a stick
    private val bar = part("bar")        // a short stroke: shoulders, menu buttons
    private val rim = part("rim")
    private val ring = part("ring")      // one turn of the brush: the edge of a stick
    private val cross = part("cross")
    private val eye = part("eye")
    private val eyeOff = part("eye_off")

    private val tints = intArrayOf(NIGHT, PALE, ORANGE).associateWith { PorterDuffColorFilter(it, PorterDuff.Mode.SRC_IN) }
    private val brush = Paint(Paint.FILTER_BITMAP_FLAG)
    private val flat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.SQUARE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Winter.font(ctx, "head", 800); textAlign = Paint.Align.CENTER }
    private val capital = Rect().also { text.textSize = 100f; text.getTextBounds("H", 0, 1, it) }.height() / 100f
    private val box = RectF()
    private val path = Path()

    private fun paint(c: Canvas, part: Bitmap?, x: Float, y: Float, hw: Float, hh: Float, color: Int, alpha: Float, mirror: Boolean = false) {
        if (part == null) return
        brush.colorFilter = tints[color]
        brush.alpha = (255 * alpha).toInt().coerceIn(0, 255)
        box.set(x - hw, y - hh, x + hw, y + hh)
        if (!mirror) { c.drawBitmap(part, null, box, brush); return }
        val save = c.save()
        c.scale(-1f, 1f, x, y)
        c.drawBitmap(part, null, box, brush)
        c.restoreToCount(save)
    }

    /** [hidden]: the eye has put the other controls away. */
    fun draw(canvas: Canvas, it: PadControl, hidden: Boolean, expanded: Boolean): Unit = when (it.kind) {
        PadControl.Kind.DPAD -> drawCross(canvas, it)
        PadControl.Kind.LEFT_STICK, PadControl.Kind.RIGHT_STICK -> drawStick(canvas, it)
        PadControl.Kind.MORE -> {
            val r = it.radius
            paint(canvas, dab, it.cx, it.cy, r, r, if (it.pressed) ORANGE else NIGHT, BODY)
            line.color = PALE
            line.strokeWidth = r * 0.14f
            canvas.drawLine(it.cx - r/2, it.cy, it.cx + r/2, it.cy, line)
            if (!expanded) canvas.drawLine(it.cx, it.cy - r/2, it.cx, it.cy + r/2, line)
            Unit
        }
        PadControl.Kind.BUTTON -> drawButton(canvas, it)
        PadControl.Kind.EYE -> {
            val r = it.radius
            paint(canvas, dab, it.cx, it.cy, r * 1.1f, r * 1.1f, if (it.pressed) ORANGE else NIGHT, if (it.pressed) 0.96f else 0.62f)
            paint(canvas, if (hidden) eyeOff else eye, it.cx, it.cy, r * 0.8f, r * 0.8f, if (it.pressed) NIGHT else PALE, 0.95f)
        }
    }

    private fun drawButton(c: Canvas, it: PadControl) {
        val on = it.pressed
        val body = if (on) ORANGE else NIGHT
        val round = it.hw < it.hh * 1.25f
        val m = it.radius
        if (round) {
            paint(c, dab, it.cx, it.cy, m * 1.08f, m * 1.08f, body, if (on) 0.96f else BODY)
            if (!on) paint(c, rim, it.cx, it.cy, m * 1.08f, m * 1.08f, PALE, RIM)
        } else {
            // The shoulders of the right hand are painted from the right edge.
            paint(c, bar, it.cx, it.cy, it.hw * 1.08f, it.hh * 1.08f, body, if (on) 0.96f else BODY, mirror = it.cx > c.width / 2f)
        }
        val ink = if (on) NIGHT else PALE
        when (it.code) {
            PadButtons.MENU, PadButtons.OPTIONS -> {
                val u = m * 0.34f
                line.color = ink
                line.strokeWidth = m * 0.11f
                if (it.code == PadButtons.MENU) {
                    for (i in -1..1) c.drawLine(it.cx - u * 1.2f, it.cy + i * u, it.cx + u * 1.2f, it.cy + i * u, line)
                } else {
                    val s = u * 0.85f
                    val o = u * 0.42f
                    c.drawRect(it.cx - s + o, it.cy - s - o * 0.8f, it.cx + s + o, it.cy + s - o * 0.8f, line)
                    c.drawRect(it.cx - s - o, it.cy - s + o * 0.8f, it.cx + s - o, it.cy + s + o * 0.8f, line)
                }
            }
            else -> {
                text.textSize = m * (if (round && it.label.length > 1) 0.84f else 0.95f)
                val room = (if (round) m else it.hw) * 1.6f
                val w = text.measureText(it.label)
                if (w > room) text.textSize *= room / w
                text.color = ink
                c.drawText(it.label, it.cx, it.cy + text.textSize * capital / 2f, text)
            }
        }
    }

    private fun drawStick(c: Canvas, s: PadControl) {
        val held = s.pointer >= 0
        val radius = s.radius
        paint(c, dab, s.cx, s.cy, radius, radius, NIGHT, 0.28f)
        paint(c, ring, s.cx, s.cy, radius * 1.06f, radius * 1.06f, PALE, if (held) 0.95f else 0.72f)
        val knob = radius * 0.42f
        val kx = s.cx + s.nx * (radius - knob * 0.45f)
        val ky = s.cy - s.ny * (radius - knob * 0.45f)
        paint(c, dab, kx, ky, knob * 1.08f, knob * 1.08f, if (held) ORANGE else NIGHT, if (held) 0.96f else 0.85f)
        if (!held) paint(c, rim, kx, ky, knob * 1.08f, knob * 1.08f, PALE, RIM)
    }

    private fun drawCross(c: Canvas, d: PadControl) {
        val r = d.radius
        val a = r * 0.36f  // half the width of an arm
        paint(c, cross, d.cx, d.cy, r * 1.06f, r * 1.06f, NIGHT, BODY)
        // Arms: up, down, left, right as (direction x, direction y on screen, pressed).
        val arms = arrayOf(
            Triple(0f, -1f, d.ny > 0.5f), Triple(0f, 1f, d.ny < -0.5f), Triple(-1f, 0f, d.nx < -0.5f), Triple(1f, 0f, d.nx > 0.5f))
        for ((ux, uy, on) in arms) {
            val mx = d.cx + ux * (r + a) / 2f
            val my = d.cy + uy * (r + a) / 2f
            if (on) paint(c, dab, mx, my, a * 1.05f, a * 1.05f, ORANGE, 0.96f)
            val t = a * 0.46f
            path.reset()
            path.moveTo(mx + ux * t, my + uy * t)
            path.lineTo(mx - ux * t * 0.6f + uy * t, my - uy * t * 0.6f + ux * t)
            path.lineTo(mx - ux * t * 0.6f - uy * t, my - uy * t * 0.6f - ux * t)
            path.close()
            flat.color = if (on) NIGHT else PALE
            c.drawPath(path, flat)
        }
    }
}
