package com.K1rAQu.Machlator

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

// What the on-screen controller does with fingers, without an Android class: PadView hands it the touches of a
// MotionEvent and draws what it holds; the state goes to a PadSink (the runtime; a recorder in tests/test_controls).

/** Where the controller's state goes. */
interface PadSink {
    fun pad(buttons: Int, lx: Float, ly: Float, rx: Float, ry: Float, lt: Float, rt: Float)

    /** A control took a press. */
    fun haptic()
}

/**
 * Buttons of the virtual controller. Bit numbers must match VirtualGamepadButton in
 * runtime/frameworks/frameworks_core.hpp; the two triggers are analog axes, not bits.
 */
object PadButtons {
    const val A = 0
    const val B = 1
    const val X = 2
    const val Y = 3
    const val LB = 4
    const val RB = 5
    const val L3 = 6
    const val R3 = 7
    const val UP = 8
    const val DOWN = 9
    const val LEFT = 10
    const val RIGHT = 11
    const val MENU = 12
    const val OPTIONS = 13
    const val LT = 100
    const val RT = 101
}

/** Turning the console while aiming, as a push of the right stick. */
object GyroStick {
    /** The turn (rad/s) that is a full stick at 100 %. */
    private const val FULL_RATE = 2.4f
    /** Turning slower than this is a hand that holds still. */
    private const val STILL = 0.03f
    /** A game ignores a stick near its centre: even a slow turn starts above that. */
    private const val MIN_OUT = 0.16f

    fun of(yawRight: Float, pitchUp: Float, sens: Int, invertX: Boolean, invertY: Boolean): Pair<Float, Float> {
        if (sens <= 0 || hypot(yawRight, pitchUp) < STILL) return 0f to 0f
        val k = sens / 100f / FULL_RATE
        val x = yawRight * k * (if (invertX) -1f else 1f)
        val y = pitchUp * k * (if (invertY) -1f else 1f)
        val len = hypot(x, y)
        val m = (MIN_OUT + (1f - MIN_OUT) * len.coerceAtMost(1f)) / len
        return x * m to y * m
    }
}

/**
 * One control on the screen. Its centre is ([ax] x view width + [dx] units, [ay] x view height + [dy] units), a unit
 * being 1 % of the view's shorter side; [halfW] / [halfH] are the half sizes in units: a control stays at the same
 * distance from its edge on every screen.
 */
class PadControl(val kind: Kind, val code: Int, val label: String, val ax: Float, val ay: Float, val dx: Float, val dy: Float,
                 val halfW: Float, val halfH: Float = halfW) {
    /** EYE hides the others and brings them back. */
    enum class Kind { BUTTON, LEFT_STICK, RIGHT_STICK, DPAD, EYE, MORE }

    // On this screen, pixels.
    var cx = 0f
    var cy = 0f
    var homeX = 0f
    var homeY = 0f
    var hw = 0f
    var hh = 0f
    /** The finger on it, -1 = none. */
    var pointer = -1
    var pressed = false
    /** A stick or the d-pad: where it is pushed, -1..1 (+y up). */
    var nx = 0f
    var ny = 0f

    val isStick get() = kind == Kind.LEFT_STICK || kind == Kind.RIGHT_STICK
    val radius get() = min(hw, hh)

    fun hit(x: Float, y: Float, slack: Float): Boolean = abs(x - cx) <= hw + slack && abs(y - cy) <= hh + slack

    companion object {
        private fun b(code: Int, label: String, ax: Float, ay: Float, dx: Float, dy: Float, hw: Float, hh: Float = hw) =
            PadControl(Kind.BUTTON, code, label, ax, ay, dx, dy, hw, hh)

        /** An Xbox controller: left stick and d-pad, face buttons and right stick, shoulders above. */
        fun layout(): List<PadControl> = listOf(
            PadControl(Kind.LEFT_STICK, -1, "", 0f, 1f, 24f, -33f, 14f),
            PadControl(Kind.RIGHT_STICK, -1, "", 1f, 1f, -60f, -18f, 12.5f),
            PadControl(Kind.DPAD, -1, "", 0f, 1f, 54f, -15f, 10f),
            b(PadButtons.Y, "Y", 1f, 1f, -24f, -46.5f, 5.6f),
            b(PadButtons.A, "A", 1f, 1f, -24f, -25.5f, 5.6f),
            b(PadButtons.X, "X", 1f, 1f, -34.5f, -36f, 5.6f),
            b(PadButtons.B, "B", 1f, 1f, -13.5f, -36f, 5.6f),
            b(PadButtons.L3, "L3", 0f, 1f, 44f, -51f, 4f),
            b(PadButtons.R3, "R3", 1f, 1f, -60f, -39f, 4f),
            b(PadButtons.LT, "LT", 0f, 0f, 11f, 38f, 7.2f, 4.4f),
            b(PadButtons.LB, "LB", 0f, 0f, 28f, 38f, 7.2f, 4.4f),
            b(PadButtons.RB, "RB", 1f, 0f, -28f, 38f, 7.2f, 4.4f),
            b(PadButtons.RT, "RT", 1f, 0f, -11f, 38f, 7.2f, 4.4f),
            b(PadButtons.OPTIONS, "⧉", 0.5f, 1f, -8f, -5.5f, 4.8f, 3.2f),
            b(PadButtons.MENU, "≡", 0.5f, 1f, 8f, -5.5f, 4.8f, 3.2f),
            PadControl(Kind.MORE, -1, "+", 0.5f, 0f, 11f, 5.5f, 4f),
            PadControl(Kind.EYE, -1, "", 0.5f, 0f, 0f, 5.5f, 3.4f),
        )
    }
}

class PadEngine(private val sink: PadSink, initiallyExpanded: Boolean = false) {
    var expanded = initiallyExpanded
        private set
    val controls = PadControl.layout()
    /** Pixels in a layout unit. */
    var unit = 1f
        private set

    /** Off: nothing is shown and no touch is taken (a real controller is in use, or the player switched it off). */
    var enabled = true
    /** The player hid the controls with the eye: only the eye is left. */
    var hidden = false
        private set

    var gyroSens = 100
    var gyroInvertX = false
    var gyroInvertY = false

    private var midpoint = 0f
    private var centerY = 0f

    fun layout(w: Float, h: Float) {
        midpoint = w / 2f
        centerY = h / 2f
        unit = (min(w, h) / 100f).coerceAtLeast(0.01f)
        for (c in controls) {
            c.hw = c.halfW * unit
            c.hh = c.halfH * unit
            // A control that would hang off a narrow screen is pulled back inside.
            c.cx = (c.ax * w + c.dx * unit).coerceIn(min(c.hw, w / 2f), w - min(c.hw, w / 2f))
            c.cy = (c.ay * h + c.dy * unit).coerceIn(min(c.hh, h / 2f), h - min(c.hh, h / 2f))
            c.homeX = c.cx
            c.homeY = c.cy
        }
    }

    fun shown(c: PadControl): Boolean {
        if (!enabled || hidden) return enabled && c.kind == PadControl.Kind.EYE
        if (c.isStick) return c.pressed
        if (expanded) return true
        return c.kind != PadControl.Kind.DPAD && c.code != PadButtons.L3 &&
            c.code != PadButtons.R3 && c.code != PadButtons.OPTIONS
    }

    // ---------------------------------------------------------------- touches

    private val pointers = HashSet<Int>()

    /** Fingers on the screen now. */
    val pointerCount: Int get() = pointers.size

    fun pointerDown(id: Int, x: Float, y: Float) {
        pointers += id
        fun free(c: PadControl) = shown(c) && c.pointer < 0
        // The eye first: it is what is left when the others are hidden.
        val c = controls.firstOrNull { (it.kind == PadControl.Kind.EYE || it.kind == PadControl.Kind.MORE) && free(it) && it.hit(x, y, unit) }
            ?: controls.lastOrNull { it.kind == PadControl.Kind.BUTTON && free(it) && it.hit(x, y, unit * 1.2f) }
            ?: controls.firstOrNull { it.kind == PadControl.Kind.DPAD && free(it) && hypot(x - it.cx, y - it.cy) <= it.radius * 1.4f }
            ?: floatingStick(x, y) ?: return
        c.pointer = id
        c.pressed = true
        sink.haptic()
        if (c.isStick || c.kind == PadControl.Kind.DPAD) push(c, x, y)
        send()
    }

    // Empty space acts as a relative stick. Never borrow a second finger on a held button.
    private fun floatingStick(x: Float, y: Float): PadControl? {
        if (hypot(x - midpoint, y - centerY) < 8f * unit) return null
        if (!enabled || hidden || controls.any { shown(it) && it.hit(x, y, unit * 1.2f) }) return null
        val kind = if (x < midpoint) PadControl.Kind.LEFT_STICK else PadControl.Kind.RIGHT_STICK
        val stick = controls.firstOrNull { it.kind == kind && it.pointer < 0 } ?: return null
        stick.cx = x
        stick.cy = y
        return stick
    }

    fun pointerMove(id: Int, x: Float, y: Float) {
        val c = controls.firstOrNull { it.pointer == id } ?: return
        when (c.kind) {
            PadControl.Kind.MORE, PadControl.Kind.EYE -> c.pressed = c.hit(x, y, unit * 2f)  // sliding off cancels the tap
            PadControl.Kind.BUTTON -> {
                // Sliding a finger between buttons moves the press, as a thumb rolls over real ones.
                val over = controls.firstOrNull {
                    it !== c && it.kind == PadControl.Kind.BUTTON && it.pointer < 0 && shown(it) && it.hit(x, y, unit * 0.5f)
                } ?: return
                release(c)
                over.pointer = id
                over.pressed = true
                sink.haptic()
            }
            else -> push(c, x, y)
        }
        send()
    }

    fun pointerUp(id: Int) {
        pointers -= id
        lift(id, cancelled = false)
    }

    private fun lift(id: Int, cancelled: Boolean) {
        val c = controls.firstOrNull { it.pointer == id } ?: return
        val tapped = c.pressed && !cancelled
        release(c)
        if (c.kind == PadControl.Kind.MORE && tapped) {
            expanded = !expanded
            for (o in controls) if (!shown(o)) release(o)
        }
        if (c.kind == PadControl.Kind.EYE && tapped) {
            hidden = !hidden
            if (hidden) for (o in controls) release(o)
        }
        send()
    }

    /**
     * The fingers Android reports now ([ids]). A finger still counted here but no longer listed never sent its "up" (a
     * gesture taken by the system, a lost event): whatever it held is let go, so nothing stays pressed.
     */
    fun syncPointers(ids: IntArray) {
        for (id in pointers.filter { it !in ids }) {
            pointers -= id
            lift(id, cancelled = true)
        }
    }

    private fun release(c: PadControl) {
        c.cx = c.homeX
        c.cy = c.homeY
        c.pointer = -1
        c.pressed = false
        c.nx = 0f
        c.ny = 0f
    }

    private fun push(c: PadControl, x: Float, y: Float) {
        val r = c.radius.coerceAtLeast(1f)
        var vx = (x - c.cx) / r
        var vy = -(y - c.cy) / r
        val len = hypot(vx, vy)
        if (c.kind == PadControl.Kind.DPAD) {
            // Eight directions: an arm is pressed when the finger is clearly on its side of the centre.
            fun arm(v: Float) = if (len < 0.25f || abs(v) / len <= 0.38f) 0f else if (v > 0f) 1f else -1f
            vx = arm(vx)
            vy = arm(vy)
        } else if (len > 1f) {
            vx /= len
            vy /= len
            // Only the camera follows overreach. Walking stays relative to touchdown.
            if (c.kind == PadControl.Kind.RIGHT_STICK) {
                c.cx = x - vx * r
                c.cy = y + vy * r
            }
        }
        c.nx = vx
        c.ny = vy
    }

    // ---------------------------------------------------------------- gyroscope

    private var gyroX = 0f
    private var gyroY = 0f

    /** The console turns, rad/s as the player sees it: it moves the right stick while LT, the aim, is held. */
    fun gyro(yawRight: Float, pitchUp: Float) {
        val aiming = enabled && controls.any { it.code == PadButtons.LT && it.pressed }
        val (x, y) = if (aiming) GyroStick.of(yawRight, pitchUp, gyroSens, gyroInvertX, gyroInvertY) else 0f to 0f
        if (x == gyroX && y == gyroY) return
        gyroX = x
        gyroY = y
        send()
    }

    // ---------------------------------------------------------------- output

    private var last: FloatArray? = null

    private fun send() {
        var mask = 0
        var lt = 0f
        var rt = 0f
        var lx = 0f
        var ly = 0f
        var rx = gyroX
        var ry = gyroY
        for (c in controls) when (c.kind) {
            PadControl.Kind.BUTTON -> if (c.pressed) when (c.code) {
                PadButtons.LT -> lt = 1f
                PadButtons.RT -> rt = 1f
                else -> mask = mask or (1 shl c.code)
            }
            PadControl.Kind.DPAD -> {
                if (c.ny > 0.5f) mask = mask or (1 shl PadButtons.UP)
                if (c.ny < -0.5f) mask = mask or (1 shl PadButtons.DOWN)
                if (c.nx < -0.5f) mask = mask or (1 shl PadButtons.LEFT)
                if (c.nx > 0.5f) mask = mask or (1 shl PadButtons.RIGHT)
            }
            PadControl.Kind.LEFT_STICK -> { lx = c.nx; ly = c.ny }
            PadControl.Kind.RIGHT_STICK -> { rx += c.nx; ry += c.ny }
            PadControl.Kind.MORE, PadControl.Kind.EYE -> {}
        }
        val len = hypot(rx, ry)
        if (len > 1f) { rx /= len; ry /= len }
        val now = floatArrayOf(mask.toFloat(), lx, ly, rx, ry, lt, rt)
        if (last?.contentEquals(now) == true) return
        last = now
        sink.pad(mask, lx, ly, rx, ry, lt, rt)
    }

    /** Neutral state to the game: everything released. */
    fun reset() {
        for (c in controls) release(c)
        pointers.clear()
        gyroX = 0f
        gyroY = 0f
        send()
    }
}
