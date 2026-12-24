package com.K1rAQu.Machlator

import kotlin.math.abs
import kotlin.math.hypot

/** Negative codes are mouse buttons, the rest are Mac virtual key codes. */
interface TouchOutput {
    fun button(code: Int, down: Boolean)
    fun relative(x: Float, y: Float)
    fun absolute(x: Float, y: Float)
    fun cursorFree(): Boolean
    fun scroll(y: Float)
}

/** Native mouse motion accumulates, unlike a stick position. At 200 Hz the old delta was 3 per sample. */
class TouchGyro {
    private var previousNs = 0L

    fun reset() { previousNs = 0L }

    fun gain(timestampNs: Long): Float {
        val previous = previousNs
        previousNs = timestampNs
        val elapsed = timestampNs - previous
        // Prime on start and discard stale intervals instead of turning through a sensor outage.
        if (previous <= 0L || elapsed !in 1L..50_000_000L) return 0f
        return 3f * (elapsed / 5_000_000f)
    }
}

class NativeTouch(private val out: TouchOutput) {
    companion object {
        const val LEFT = -1
        const val RIGHT = -2
        const val ESC = 53
        private const val SHIFT = 56
    }
    val stick = PadControl(PadControl.Kind.LEFT_STICK, -1, "", 0f, 0f, 0f, 0f, 12f)
    private fun key(code: Int, label: String, x: Float, y: Float) =
        PadControl(PadControl.Kind.BUTTON, code, label, 1f, 1f, x, y, 7f, 5f)
    val buttons = listOf(key(ESC,"Esc",-11f,-92f), key(34,"Bag",-11f,-74f),
        key(46,"Map",-11f,-61f), key(LEFT,"Use/Fire",-13f,-24f),
        key(RIGHT,"Aim",-30f,-80f), key(8,"Crouch",-13f,-11f),
        key(49,"Wheel",-30f,-12f), key(15,"Reload",-13f,-38f))
    val wheel = buttons.first { it.code == 49 }
    val wheelActive get() = wheel.pressed
    private var wheelX = 0f
    private var wheelY = 0f
    private var dxWheel = 0f
    private var dyWheel = 0f
    private var aspect = 1f
    private var pointed = false
    private var manual = false
    private var closing = false

    // The thumb starts on Wheel. Unity draws its radial at the centre of the game surface.
    fun pointWheel() {
        if (!wheelActive || closing || manual || !out.cursorFree()) return
        val length = hypot(dxWheel,dyWheel)
        pointed = length >= 3.5f*u
        val radius = if (pointed) .24f / length else 0f
        out.absolute(.5f + dxWheel*radius/aspect, .5f + dyWheel*radius)
    }

    fun releaseWheel() {
        if (!wheelActive) return
        wheel.pointer = -1
        wheel.pressed = false
        closing = false
        set(wheel.code,false)
    }

    // A guide for the existing movement finger, never a second touch target.
    val run = key(SHIFT,"Run",0f,0f)
    var showRun = false
        private set

    private fun updateRun(x: Float, y: Float) {
        val r = stick.radius
        val distance = hypot(x-run.cx, y-run.cy) / r
        showRun = distance <= .85f
        // A wider release boundary prevents flicker near the edge.
        run.pressed = distance <= (if (run.pressed) .53f else .40f)
        set(SHIFT,run.pressed)
    }
    val aim get() = buttons.any { it.code == RIGHT && it.pressed }
    var menu = true
        private set
    private var width = 1f
    private var u = 1f
    private var look = -1
    private var lastX = 0f
    private var lastY = 0f
    private var scrolling = false
    private var startY = 0f
    private val held = mutableSetOf<Int>()
    private fun set(code: Int, down: Boolean) {
        if (if (down) held.add(code) else held.remove(code)) out.button(code, down)
    }

    fun layout(w: Float, h: Float) {
        reset()
        width = w
        u = minOf(w,h) / 100f
        for (b in buttons + run) {
            b.cx = if (b.code == RIGHT) 14*u else w + b.dx*u
            b.cy = h + b.dy*u
            b.hw = b.halfW*u
            b.hh = b.halfH*u
        }
        stick.hw = 12*u
        stick.hh = stick.hw
    }

    fun visible(b: PadControl) = !menu || b.code == ESC
    fun switchMenu(value: Boolean) {
        if (value != menu) {
            reset()
            menu = value
        }
    }

    fun down(id: Int, x: Float, y: Float, nx: Float, ny: Float, surfaceAspect: Float = 1f) {
        if (closing) releaseWheel()
        val b = buttons.firstOrNull { visible(it) && it.hit(x,y,u) }
        if (b != null) {
            if (!b.pressed) {
                if (b === wheel) {
                    if (LEFT in held) return
                    wheelX = x
                    wheelY = y
                    dxWheel = 0f
                    dyWheel = 0f
                    aspect = surfaceAspect.coerceAtLeast(.5f)
                    pointed = false
                    manual = false
                } else if (wheelActive && b.code == LEFT) {
                    manual = true
                }
                b.pointer = id
                b.pressed = true
                set(b.code,true)
            }
        } else if (!menu && x < width/2) {
            if (stick.pressed) return
            stick.pointer = id
            stick.pressed = true
            stick.cx = x
            stick.cy = y
            run.cx = x
            run.cy = y - 1.9f * stick.radius
        } else if (look == -1) {
            if (wheelActive) manual = true // Preserve second-thumb aiming and manual selection.
            if (menu) {
                if (nx !in 0f..1f || ny !in 0f..1f) return
                out.absolute(nx,ny)
            }
            look = id
            lastX = x
            lastY = y
            startY = y
            scrolling = false
        }
    }

    fun move(id: Int, x: Float, y: Float) {
        if (id == wheel.pointer) {
            dxWheel = x-wheelX
            dyWheel = y-wheelY
            pointWheel()
        } else if (id == stick.pointer) {
            val r = stick.radius
            val dx = x-stick.cx
            val dy = stick.cy-y
            val scale = maxOf(r,hypot(dx,dy))
            stick.nx = dx/scale
            stick.ny = dy/scale
            updateRun(x,y)
            set(13,stick.ny > .32f) // W
            set(1,stick.ny < -.32f) // S
            set(0,stick.nx < -.32f) // A
            set(2,stick.nx > .32f) // D
        } else if (id == look) {
            val dx = x-lastX
            val dy = y-lastY
            if (menu) {
                if (abs(y-startY) > 1.8f*u) scrolling = true
                if (scrolling && dy != 0f) out.scroll(dy/(4*u))
            } else if ((!wheelActive || manual) && (dx != 0f || dy != 0f)) {
                val gain = (if (aim) 3f else 7f)/u
                out.relative(dx*gain,dy*gain)
            }
            lastX = x
            lastY = y
        }
    }

    fun up(id: Int, cancelled: Boolean = false) {
        if (id == wheel.pointer) {
            if (!cancelled && pointed && !manual && out.cursorFree()) {
                // Queue selection before releasing Space so Unity can process the click first.
                wheel.pointer = -1
                closing = true
                set(LEFT,true)
                set(LEFT,false)
            } else releaseWheel()
            return
        }
        if (id == look) {
            if (menu && !cancelled && !scrolling) {
                set(LEFT,true)
                set(LEFT,false)
            }
            look = -1
        }
        if (id == stick.pointer) {
            showRun = false
            run.pressed = false
            set(SHIFT,false)
            stick.pointer = -1
            stick.pressed = false
            stick.nx = 0f
            stick.ny = 0f
            for (code in intArrayOf(13,1,0,2)) set(code,false)
        }
        for (b in buttons) if (b.pointer == id) {
            b.pointer = -1
            b.pressed = false
            set(b.code,false)
        }
    }

    fun sync(ids: IntArray) {
        for (id in listOf(look,stick.pointer) + buttons.map { it.pointer })
            if (id >= 0 && id !in ids) up(id,true)
    }
    fun reset() {
        sync(intArrayOf())
        releaseWheel()
    }
}
