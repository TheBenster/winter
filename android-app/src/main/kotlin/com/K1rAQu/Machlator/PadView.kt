package com.K1rAQu.Machlator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.MotionEvent
import android.view.View

/**
 * The on-screen controller: hands the touches to PadEngine, draws its controls with WinterPainter and passes the state to
 * the runtime's GCController. It fades out a few seconds after the last touch and still works then: the first touch
 * acts and brings the picture back.
 */
class PadView(ctx: Context, private val surface: View) : View(ctx), PadSink {
    private companion object {
        const val FADE_MS = 350L
        const val HIDE_AFTER_MS = 5000L
        const val OPACITY = 0.8f
    }

    private val engine = PadEngine(this)
    private enum class Mode { PAD, AUTO, PLAY, MENU }
    private var mode = Mode.PAD
    private val touch = NativeTouch(object : TouchOutput {
        override fun button(code: Int, down: Boolean) = MachlatorJni.nativeTouchButton(code, down)
        override fun relative(x: Float, y: Float) = MachlatorJni.nativeTouchMotion(0, x, y)
        override fun absolute(x: Float, y: Float) = MachlatorJni.nativeTouchMotion(1, x, y)
        override fun cursorFree() = MachlatorJni.nativeCursorMode() == 1
        override fun scroll(y: Float) = MachlatorJni.nativeTouchMotion(2, 0f, y)
    })
    private val switch = Mode.values().associateWith {
        PadControl(PadControl.Kind.BUTTON, -20, it.name, 0f,0f,0f,0f,9f,4f)
    }
    private var fingers = 0
    private val closeWheel = Runnable { touch.releaseWheel(); wake() }
    private val trackWheel = object : Runnable {
        override fun run() {
            if (!touch.wheelActive || touch.wheel.pointer < 0) return
            touch.pointWheel()
            postDelayed(this, 50L)
        }
    }
    private fun cancelNative() {
        removeCallbacks(trackWheel)
        removeCallbacks(closeWheel)
        touch.reset()
    }
    private val monitor = object : Runnable {
        override fun run() {
            if (mode != Mode.AUTO || !controlsEnabled || !isAttachedToWindow || !hasWindowFocus()) return
            val menu = MachlatorJni.nativeCursorMode() != 2
            if (!touch.wheelActive && menu != touch.menu) {
                touch.switchMenu(menu)
                wake()
            }
            postDelayed(this, if (fingers == 0) 400L else 100L)
        }
    }
    private fun refreshMode() {
        removeCallbacks(monitor)
        when (mode) {
            Mode.AUTO -> monitor.run()
            Mode.PLAY -> touch.switchMenu(false)
            Mode.MENU -> touch.switchMenu(true)
            Mode.PAD -> Unit
        }
    }
    private val painter = WinterPainter(ctx)

    /** Off: a real controller is in use, or the player switched the controls off. */
    var controlsEnabled = true
        set(v) {
            if (field == v) return
            field = v
            reset()
            engine.enabled = v
            refreshMode()
            wake()
        }

    fun setGyro(sens: Int, invertX: Boolean, invertY: Boolean) {
        engine.gyroSens = sens
        engine.gyroInvertX = invertX
        engine.gyroInvertY = invertY
    }

    private val touchGyro = TouchGyro()

    /** The console turned (GyroAim). */
    fun gyro(yawRight: Float, pitchUp: Float, timestampNs: Long) {
        if (mode == Mode.PAD) engine.gyro(yawRight, pitchUp)
        else {
            val gain = touchGyro.gain(timestampNs)
            if (gain == 0f || !controlsEnabled || touch.wheelActive || !touch.aim) return
            val (x,y) = GyroStick.of(yawRight,pitchUp,engine.gyroSens,engine.gyroInvertX,engine.gyroInvertY)
            if (x != 0f || y != 0f) MachlatorJni.nativeTouchMotion(0, x * gain, -y * gain)
        }
    }

    override fun pad(buttons: Int, lx: Float, ly: Float, rx: Float, ry: Float, lt: Float, rt: Float) =
        MachlatorJni.nativeSetGamepadState(buttons, lx, ly, rx, ry, lt, rt)

    private val vibrator: Vibrator? by lazy {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator?.takeIf { it.hasVibrator() }
    }

    /** A short tick, the way a key of the system keyboard answers. */
    override fun haptic() {
        runCatching { vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)) }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        engine.layout(w.toFloat(), h.toFloat())
        touch.layout(w.toFloat(),h.toFloat())
        for (c in switch.values) {
            c.cx = 16f*engine.unit
            c.cy = 6f*engine.unit
            c.hw = 9f*engine.unit
            c.hh = 4f*engine.unit
        }
        // Edge swipes over the controls must reach them, not Android's back gesture.
        val m = 4 * engine.unit
        systemGestureExclusionRects = engine.controls.map {
            Rect((it.cx - it.hw - m).toInt(), (it.cy - it.hh - m).toInt(), (it.cx + it.hw + m).toInt(), (it.cy + it.hh + m).toInt())
        }
    }

    // ---------------------------------------------------------------- fading

    private var faded = false
    private val fadeOut = Runnable {
        faded = true
        animate().alpha(0f).setDuration(FADE_MS).start()
    }

    init {
        isClickable = true
        alpha = OPACITY
    }

    /** Shows the controls now and restarts the countdown (it runs only while no finger is down). */
    fun wake() {
        removeCallbacks(fadeOut)
        if (faded) {
            faded = false
            animate().cancel()
        }
        alpha = OPACITY
        if (fingers == 0) postDelayed(fadeOut, HIDE_AFTER_MS)
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshMode()
        wake()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(fadeOut)
        removeCallbacks(monitor)
        cancelNative()
        super.onDetachedFromWindow()
    }

    /** The window lost the focus (a system dialog, the notification shade): no "up" may come for what is held. */
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) refreshMode() else {
            removeCallbacks(monitor)
            reset()
        }
    }

    /** Neutral state to the game. */
    fun reset() {
        touchGyro.reset()
        fingers = 0
        cancelNative()
        engine.reset()
        invalidate()
    }

    // ---------------------------------------------------------------- touches

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!controlsEnabled) return false
        val i = ev.actionIndex
        val action = ev.actionMasked
        fingers = when (action) {
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> 0
            MotionEvent.ACTION_POINTER_UP -> ev.pointerCount - 1
            else -> ev.pointerCount
        }
        if (action == MotionEvent.ACTION_DOWN && switch.getValue(mode).hit(ev.x,ev.y,0f)) {
            reset()
            mode = Mode.values()[(mode.ordinal+1) % Mode.values().size]
            refreshMode()
            haptic()
            wake()
            return true
        }
        if (mode != Mode.PAD) {
            when (action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (action == MotionEvent.ACTION_DOWN) {
                        cancelNative()
                        requestUnbufferedDispatch(ev)
                        refreshMode()
                    }
                    val x = ev.getX(i)
                    val y = ev.getY(i)
                    removeCallbacks(closeWheel)
                    touch.down(ev.getPointerId(i),x,y,(x-surface.left)/surface.width.coerceAtLeast(1),
                        (y-surface.top)/surface.height.coerceAtLeast(1),
                        surface.width.toFloat()/surface.height.coerceAtLeast(1))
                    if (ev.getPointerId(i) == touch.wheel.pointer) {
                        removeCallbacks(trackWheel)
                        postDelayed(trackWheel, 50L)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    touch.sync(IntArray(ev.pointerCount) { ev.getPointerId(it) })
                    for (p in 0 until ev.pointerCount) touch.move(ev.getPointerId(p),ev.getX(p),ev.getY(p))
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    val id = ev.getPointerId(i)
                    val wheelUp = id == touch.wheel.pointer
                    if (wheelUp) {
                        removeCallbacks(trackWheel)
                        touch.move(id,ev.getX(i),ev.getY(i))
                    }
                    touch.up(id)
                    if (wheelUp && touch.wheelActive) postDelayed(closeWheel, 100L)
                    if (action == MotionEvent.ACTION_UP) touch.sync(intArrayOf())
                }
                MotionEvent.ACTION_CANCEL -> cancelNative()
            }
            wake()
            return true
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // The touches of this gesture come as the screen reports them, not gathered into one event per display
                // frame: a stick's move reaches the game up to a frame sooner.
                requestUnbufferedDispatch(ev)
                // A first finger: nothing can still be held by an earlier one whose "up" never came.
                engine.syncPointers(IntArray(0))
                engine.pointerDown(ev.getPointerId(0), ev.x, ev.y)
            }
            MotionEvent.ACTION_POINTER_DOWN -> engine.pointerDown(ev.getPointerId(i), ev.getX(i), ev.getY(i))
            MotionEvent.ACTION_MOVE -> {
                engine.syncPointers(IntArray(ev.pointerCount) { ev.getPointerId(it) })
                for (p in 0 until ev.pointerCount) engine.pointerMove(ev.getPointerId(p), ev.getX(p), ev.getY(p))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                engine.pointerUp(ev.getPointerId(i))
                if (ev.actionMasked == MotionEvent.ACTION_UP) engine.syncPointers(IntArray(0))
            }
            MotionEvent.ACTION_CANCEL -> engine.syncPointers(IntArray(0))
        }
        wake()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        if (!controlsEnabled) return
        painter.draw(canvas,switch.getValue(mode),false,false)
        if (mode != Mode.PAD) {
            if (touch.stick.pressed) painter.draw(canvas,touch.stick,false,false)
            for (b in touch.buttons) if (touch.visible(b)) painter.draw(canvas,b,false,false)
            if (touch.showRun) painter.draw(canvas,touch.run,false,false)
            return
        }
        for (c in engine.controls) if (engine.shown(c)) painter.draw(canvas, c, engine.hidden, engine.expanded)
    }
}
