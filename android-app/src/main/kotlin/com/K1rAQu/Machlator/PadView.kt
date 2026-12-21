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
class PadView(ctx: Context) : View(ctx), PadSink {
    private companion object {
        const val FADE_MS = 350L
        const val HIDE_AFTER_MS = 5000L
        const val OPACITY = 0.8f
    }

    private val engine = PadEngine(this)
    private val painter = WinterPainter(ctx)

    /** Off: a real controller is in use, or the player switched the controls off. */
    var controlsEnabled = true
        set(v) {
            if (field == v) return
            field = v
            engine.reset()
            engine.enabled = v
            wake()
        }

    fun setGyro(sens: Int, invertX: Boolean, invertY: Boolean) {
        engine.gyroSens = sens
        engine.gyroInvertX = invertX
        engine.gyroInvertY = invertY
    }

    /** The console turned (GyroAim). */
    fun gyro(yawRight: Float, pitchUp: Float) = engine.gyro(yawRight, pitchUp)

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
        if (engine.pointerCount == 0) postDelayed(fadeOut, HIDE_AFTER_MS)
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        wake()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(fadeOut)
        super.onDetachedFromWindow()
    }

    /** The window lost the focus (a system dialog, the notification shade): no "up" may come for what is held. */
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) reset()
    }

    /** Neutral state to the game. */
    fun reset() {
        engine.reset()
        invalidate()
    }

    // ---------------------------------------------------------------- touches

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val i = ev.actionIndex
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
        for (c in engine.controls) if (engine.shown(c)) painter.draw(canvas, c, engine.hidden, engine.expanded)
    }
}
