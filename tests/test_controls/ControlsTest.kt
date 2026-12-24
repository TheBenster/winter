// PC test of the on-screen controller (android-app/.../PadEngine.kt): what fingers do, what reaches the game.
// Run by tests/test_controls/run_controls_test.py.

import com.K1rAQu.Machlator.TouchGyro
import com.K1rAQu.Machlator.NativeTouch
import com.K1rAQu.Machlator.GyroStick
import com.K1rAQu.Machlator.PadButtons
import com.K1rAQu.Machlator.PadControl
import com.K1rAQu.Machlator.PadEngine
import com.K1rAQu.Machlator.PadSink
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.system.exitProcess

private var failures = 0
private var checks = 0

private fun check(what: String, ok: Boolean, detail: Any? = null) {
    checks++
    if (ok) println("ok   $what") else { failures++; println("FAIL $what${detail?.let { " -- $it" } ?: ""}") }
}

private fun <T> eq(what: String, got: T, want: T) = check(what, got == want, "got <$got>, want <$want>")

private class Recorder : PadSink {
    var buttons = 0
    var lx = 0f; var ly = 0f; var rx = 0f; var ry = 0f; var lt = 0f; var rt = 0f
    var sent = 0
    var haptics = 0
    override fun pad(buttons: Int, lx: Float, ly: Float, rx: Float, ry: Float, lt: Float, rt: Float) {
        this.buttons = buttons; this.lx = lx; this.ly = ly; this.rx = rx; this.ry = ry; this.lt = lt; this.rt = rt
        sent++
    }
    override fun haptic() { haptics++ }
    val neutral get() = buttons == 0 && lx == 0f && ly == 0f && rx == 0f && ry == 0f && lt == 0f && rt == 0f
}

private const val W = 1920f
private const val H = 1080f

private class Setup(w: Float = W, h: Float = H, expanded: Boolean = true) {
    val out = Recorder()
    val pad = PadEngine(out, expanded).apply { layout(w, h) }
    fun b(code: Int) = pad.controls.first { it.kind == PadControl.Kind.BUTTON && it.code == code }
    fun k(kind: PadControl.Kind) = pad.controls.first { it.kind == kind }
    fun down(id: Int, c: PadControl, dx: Float = 0f, dy: Float = 0f) = pad.pointerDown(id, c.cx + dx, c.cy + dy)
}

private fun bit(code: Int) = 1 shl code

private fun layoutTests() {
    println("-- layout")
    for ((w, h) in listOf(1920f to 1080f, 2340f to 1080f, 1280f to 960f, 1080f to 1920f)) {
        val s = Setup(w, h)
        check("$w x $h: everything on the screen", s.pad.controls.all { it.cx - it.hw >= -0.5f && it.cx + it.hw <= w + 0.5f && it.cy - it.hh >= -0.5f && it.cy + it.hh <= h + 0.5f })
    }
    val s = Setup()
    val c = s.pad.controls
    val overlaps = ArrayList<String>()
    for (i in c.indices) for (j in i + 1 until c.size)
        if (abs(c[i].cx - c[j].cx) < c[i].hw + c[j].hw - 1f && abs(c[i].cy - c[j].cy) < c[i].hh + c[j].hh - 1f) {
            // Round ones only touch when the circles do.
            val round = c[i].hw == c[i].hh && c[j].hw == c[j].hh
            if (!round || hypot(c[i].cx - c[j].cx, c[i].cy - c[j].cy) < c[i].hw + c[j].hw - 1f) overlaps += "${c[i].kind} ${c[i].label} / ${c[j].kind} ${c[j].label}"
        }
    eq("nothing lies over another control", overlaps, emptyList<String>())
    val codes = c.filter { it.kind == PadControl.Kind.BUTTON }.map { it.code }
    eq("each button once", codes.size, codes.toSet().size)
    check("the whole controller is there", listOf(PadButtons.A, PadButtons.B, PadButtons.X, PadButtons.Y, PadButtons.LB, PadButtons.RB, PadButtons.LT,
        PadButtons.RT, PadButtons.L3, PadButtons.R3, PadButtons.MENU, PadButtons.OPTIONS).all { it in codes })
}

private fun buttonTests() {
    println("-- buttons")
    val s = Setup()
    for (c in s.pad.controls.filter { it.kind == PadControl.Kind.BUTTON }) {
        s.down(1, c)
        when (c.code) {
            PadButtons.LT -> check("LT is an axis", s.out.lt == 1f && s.out.buttons == 0)
            PadButtons.RT -> check("RT is an axis", s.out.rt == 1f && s.out.buttons == 0)
            else -> eq("${c.label} alone", s.out.buttons, bit(c.code))
        }
        s.pad.pointerUp(1)
        check("${c.label} let go", s.out.neutral)
    }
    s.down(1, s.b(PadButtons.A)); s.down(2, s.b(PadButtons.LT)); s.down(3, s.b(PadButtons.RB))
    check("three fingers", s.out.buttons == bit(PadButtons.A) or bit(PadButtons.RB) && s.out.lt == 1f)
    s.pad.pointerUp(2)
    check("one of them lifted", s.out.buttons == bit(PadButtons.A) or bit(PadButtons.RB) && s.out.lt == 0f)
    s.pad.reset()
    check("reset lets everything go", s.out.neutral && s.pad.pointerCount == 0)

    val sent = s.out.sent
    s.pad.pointerDown(1, W / 2, H / 2)
    s.pad.pointerMove(1, W / 2 + 50, H / 2)
    s.pad.pointerUp(1)
    eq("a touch beside the controls sends nothing", s.out.sent, sent)

    // A thumb rolls from one button to the next.
    s.down(1, s.b(PadButtons.A))
    val haptics = s.out.haptics
    s.pad.pointerMove(1, s.b(PadButtons.B).cx, s.b(PadButtons.B).cy)
    eq("rolled to B", s.out.buttons, bit(PadButtons.B))
    eq("... felt", s.out.haptics, haptics + 1)
    s.pad.pointerMove(1, W / 2, H / 2)
    eq("sliding off keeps the press", s.out.buttons, bit(PadButtons.B))
    s.pad.pointerUp(1)
    check("... until the finger lifts", s.out.neutral)

    // A lost "up": Android no longer lists the finger.
    s.down(1, s.b(PadButtons.X)); s.down(2, s.b(PadButtons.Y))
    s.pad.syncPointers(intArrayOf(2))
    eq("a lost finger lets its button go", s.out.buttons, bit(PadButtons.Y))
    s.pad.syncPointers(intArrayOf())
    check("and the other", s.out.neutral)
}

private fun stickTests() {
    println("-- sticks and d-pad")
    for (kind in listOf(PadControl.Kind.LEFT_STICK, PadControl.Kind.RIGHT_STICK)) {
        val s = Setup()
        val c = s.k(kind)
        fun x() = if (kind == PadControl.Kind.LEFT_STICK) s.out.lx else s.out.rx
        fun y() = if (kind == PadControl.Kind.LEFT_STICK) s.out.ly else s.out.ry
        s.down(1, c)
        check("$kind centred", x() == 0f && y() == 0f)
        s.pad.pointerMove(1, c.cx + c.radius / 2, c.cy)
        check("$kind half right", abs(x() - 0.5f) < 0.01f && y() == 0f)
        s.pad.pointerMove(1, c.cx, c.cy - c.radius * 3)
        check("$kind up is +1 at most", abs(y() - 1f) < 0.01f && abs(x()) < 0.01f)
        s.pad.pointerMove(1, c.cx - c.radius * 4, c.cy + c.radius * 4)
        check("$kind in a corner stays on the circle", abs(hypot(x(), y()) - 1f) < 0.01f && x() < 0 && y() < 0)
        s.pad.pointerUp(1)
        check("$kind let go", s.out.neutral)
    }
    val s = Setup()
    val d = s.k(PadControl.Kind.DPAD)
    val r = d.radius * 0.8f
    val u = bit(PadButtons.UP); val dn = bit(PadButtons.DOWN); val l = bit(PadButtons.LEFT); val ri = bit(PadButtons.RIGHT)
    for ((name, dx, dy, want) in listOf(Dir("up", 0f, -r, u), Dir("down", 0f, r, dn), Dir("left", -r, 0f, l), Dir("right", r, 0f, ri),
        Dir("up right", r * 0.7f, -r * 0.7f, u or ri), Dir("down left", -r * 0.7f, r * 0.7f, dn or l), Dir("the middle", 2f, 2f, 0))) {
        s.down(1, d, dx, dy)
        eq("d-pad $name", s.out.buttons, want)
        s.pad.pointerUp(1)
    }
    check("d-pad let go", s.out.neutral)
}

private data class Dir(val name: String, val dx: Float, val dy: Float, val want: Int)

private fun eyeTests() {
    println("-- the eye")
    val s = Setup()
    val eye = s.k(PadControl.Kind.EYE)
    s.down(1, s.b(PadButtons.A))
    s.down(2, eye); s.pad.pointerUp(2)
    check("hidden, and what was held is let go", s.pad.hidden && s.out.neutral)
    s.pad.pointerUp(1)
    s.down(1, s.b(PadButtons.B)); s.down(3, s.k(PadControl.Kind.LEFT_STICK), 40f)
    check("hidden controls take no touch", s.out.neutral)
    s.pad.pointerUp(1); s.pad.pointerUp(3)
    eq("only the eye is drawn", s.pad.controls.filter { s.pad.shown(it) }.map { it.kind }, listOf(PadControl.Kind.EYE))
    s.down(1, eye); s.pad.pointerMove(1, W / 2, H / 2); s.pad.pointerUp(1)
    check("sliding off the eye is no tap", s.pad.hidden)
    s.down(1, eye); s.pad.pointerUp(1)
    check("back again", !s.pad.hidden && s.pad.controls.filterNot { it.isStick }.all { s.pad.shown(it) })

    s.pad.enabled = false
    s.down(1, s.b(PadButtons.A)); s.down(2, eye); s.pad.pointerUp(2)
    check("switched off: nothing is drawn, nothing is pressed", s.pad.controls.none { s.pad.shown(it) } && s.out.neutral && !s.pad.hidden)
}

private fun touchGyroTests() {
    val gyro = TouchGyro()
    val start = 900_000_000_000_000L
    for (hz in listOf(50, 100, 200, 400)) {
        gyro.reset()
        eq("prime at $hz Hz", gyro.gain(start), 0f)
        var total = 0f
        for (i in 1..hz) total += gyro.gain(start + i * 1_000_000_000L / hz)
        eq("one second of mouse motion at $hz Hz", total, 600f)
    }
    val t = start + 2_000_000_000L
    eq("discard long gap", gyro.gain(t), 0f)
    eq("original 200 Hz gain", gyro.gain(t + 5_000_000), 3f)
    eq("duplicate timestamp", gyro.gain(t + 5_000_000), 0f)
    eq("backwards timestamp", gyro.gain(t), 0f)
    gyro.reset()
    eq("resume after short pause", gyro.gain(t + 10_000_000), 0f)
}

private fun gyroTests() {
    println("-- gyroscope")
    val s = Setup()
    s.pad.gyro(1f, 0.5f)
    check("no aim: the camera stays", s.out.neutral)
    s.down(1, s.b(PadButtons.LT))
    s.pad.gyro(1f, 0.5f)
    check("with LT it turns right and up", s.out.rx > 0f && s.out.ry > 0f && s.out.lt == 1f)
    val c = s.k(PadControl.Kind.RIGHT_STICK)
    s.down(2, c, c.radius)
    s.pad.gyro(9f, 0f)
    check("with the stick it stays within a full push", hypot(s.out.rx, s.out.ry) <= 1.001f)
    s.pad.pointerUp(2)
    s.pad.pointerUp(1)
    s.pad.gyro(1f, 0.5f)
    check("LT let go: it stops", s.out.neutral)
    s.down(1, s.b(PadButtons.RT)); s.pad.gyro(1f, 0f)
    check("RT is not the aim", s.out.rx == 0f)
    s.pad.reset()

    eq("a hand that holds still", GyroStick.of(0.01f, 0.01f, 100, false, false), 0f to 0f)
    eq("sensitivity 0", GyroStick.of(2f, 2f, 0, false, false), 0f to 0f)
    check("a slow turn passes the game's dead zone", GyroStick.of(0.05f, 0f, 100, false, false).first >= 0.16f)
    check("never more than a full stick", abs(GyroStick.of(50f, 0f, 200, false, false).first - 1f) < 0.001f)
    val a = GyroStick.of(0.8f, 0.4f, 100, false, false)
    val b = GyroStick.of(0.8f, 0.4f, 100, true, true)
    check("both axes turned over", abs(a.first + b.first) < 1e-6f && abs(a.second + b.second) < 1e-6f)
    check("a higher sensitivity turns more", GyroStick.of(0.8f, 0f, 150, false, false).first > a.first)
}

private fun floatingTests() {
    val s = Setup()
    val right = s.k(PadControl.Kind.RIGHT_STICK)
    val home = right.cx to right.cy
    s.pad.pointerDown(1, 700f, 400f)
    s.pad.pointerDown(2, 1250f, 400f)
    check("floating sticks start neutral", s.out.neutral)
    s.pad.pointerMove(1, 700f, 150f)
    s.pad.pointerMove(2, 1500f, 400f)
    s.down(3, s.b(PadButtons.LT))
    check("walk, look and aim together", s.out.ly == 1f && s.out.rx == 1f && s.out.lt == 1f)
    s.pad.syncPointers(intArrayOf(1))
    eq("lost look finger restores stick", right.cx to right.cy, home)
    check("movement continues alone", s.out.ly == 1f && s.out.rx == 0f && s.out.lt == 0f)
    s.pad.reset()
    check("reset stops walking", s.out.neutral)
    s.pad.enabled = false
    s.pad.pointerDown(4, 1250f, 400f)
    s.pad.pointerMove(4, 1500f, 400f)
    check("disabled pad ignores open space", s.out.neutral)
}

private fun compactTests() {
    val s = Setup(expanded = false)
    val stick = s.k(PadControl.Kind.LEFT_STICK)
    val more = s.k(PadControl.Kind.MORE)
    val d = s.k(PadControl.Kind.DPAD)
    check("compact at rest", !s.pad.shown(stick) && !s.pad.shown(d))
    val x = stick.cx + 60f
    val y = stick.cy
    s.pad.pointerDown(1, x, y)
    check("old stick area starts neutral under thumb", s.pad.shown(stick) && stick.cx == x && s.out.neutral)
    s.pad.pointerMove(1, x, y - 500f)
    check("walk stays anchored", stick.cx == x && stick.cy == y && s.out.ly == 1f)
    s.pad.pointerMove(1, x, y - 300f)
    check("easing back still walks forward", s.out.ly == 1f)
    s.pad.pointerMove(1, x, y)
    check("original center stops movement", s.out.neutral)
    s.pad.pointerUp(1)
    check("stick vanishes", !s.pad.shown(stick) && s.out.neutral)
    s.down(1, more); s.pad.pointerUp(1)
    check("expand without game input", s.pad.shown(d) && s.out.neutral)
    s.down(2, d, d.radius)
    check("expanded dpad works", s.out.buttons == bit(PadButtons.RIGHT))
    s.down(1, more); s.pad.pointerUp(1)
    check("collapse clears held direction", s.out.neutral && !s.pad.shown(d))
}

private fun powerTests() {
    val eco = com.K1rAQu.Machlator.PowerPolicy(true)
    val normal = com.K1rAQu.Machlator.PowerPolicy(false)
    val rates = listOf(30f,59.94f,90f,120f)
    eq("saver chooses near 60Hz", eco.display(rates) { it }, 59.94f)
    eq("normal keeps fastest", normal.display(rates) { it }, 120f)
    eq("fixed display", eco.display(listOf(90f)) { it }, 90f)
    eq("saver limits", listOf(0,24,30,60,120).map(eco::fps), listOf(30,24,30,30,30))
    check("saver overrides", eco.turbo(2) == 0 && eco.heatGuard(false))
    check("normal keeps preferences", normal.fps(0) == 0 && normal.turbo(2) == 2 && !normal.heatGuard(false))
}

fun main() {
    powerTests()
    nativeTests()
    compactTests()
    floatingTests()
    layoutTests()
    buttonTests()
    stickTests()
    eyeTests()
    gyroTests()
    touchGyroTests()
    println("\n$checks checks, $failures failed")
    exitProcess(if (failures == 0) 0 else 1)
}
private fun nativeTests() {
    val held = mutableSetOf<Int>()
    var free = false
    var clicks = 0
    var scroll = 0f
    var look = 0f
    var cursor = 0f
    val t = NativeTouch(object : com.K1rAQu.Machlator.TouchOutput {
        override fun button(code: Int, down: Boolean) {
            if (down) held.add(code) else held.remove(code)
            if (code == -1 && down) clicks++
        }
        override fun relative(x: Float,y: Float) { look += x }
        override fun absolute(x: Float,y: Float) { cursor = x }
        override fun cursorFree() = free
        override fun scroll(y: Float) { scroll += y }
    })
    t.layout(W,H)
    t.down(1,300f,400f,-.1f,.4f)
    t.up(1)
    check("letterbox ignored", clicks == 0)
    t.down(1,300f,400f,.2f,.4f)
    t.up(1)
    check("menu click", cursor == .2f && clicks == 1 && held.isEmpty())
    t.down(1,300f,400f,.2f,.4f)
    t.move(1,300f,500f)
    t.up(1)
    check("scroll without click", scroll > 0 && clicks == 1)
    t.down(1,300f,400f,.2f,.4f)
    t.switchMenu(false)
    t.up(1)
    check("cursor lock cancels tap", clicks == 1)
    val x = t.wheel.cx + 30f
    val y = t.wheel.cy
    fun startWheel() = t.down(5,x,y,.8f,.9f,W/H)
    startWheel()
    t.move(5,x+80f,y)
    t.up(5)
    check("locked camera never fires", clicks == 1 && held.isEmpty())
    startWheel()
    free = true
    t.move(5,x+80f,y)
    check("radial offset uses game aspect", abs(cursor-(.5f+.24f*H/W)) < .001f && look == 0f)
    t.up(5)
    check("one selection with space held", clicks == 2 && held == setOf(49))
    t.releaseWheel()
    check("wheel closes", held.isEmpty())
    startWheel()
    t.move(5,x+80f,y)
    t.move(5,x,y)
    t.up(5)
    check("center cancels", clicks == 2 && cursor == .5f && held.isEmpty())
    startWheel()
    t.move(5,x-80f,y)
    t.reset()
    check("focus loss cancels wheel", clicks == 2 && held.isEmpty())
    t.down(1,300f,500f,.2f,.5f)
    t.move(1,300f,50f)
    t.move(1,300f,350f)
    check("native walk stays forward after easing back", t.stick.cy == 500f && held == setOf(13))
    t.move(1,300f,500f)
    check("native walk stops at touchdown", held.isEmpty())
    t.move(1,300f,350f)
    check("walk reveals Run without sprinting", t.showRun && held == setOf(13))
    val target = t.run.cy
    t.move(1,300f,target)
    check("hover holds Shift", held == setOf(13,56) && t.run.pressed)
    t.move(1,300f,target + .48f*t.stick.radius)
    check("small drift keeps running", t.run.pressed)
    t.move(1,300f,370f)
    check("back to walk hides Run", !t.showRun && held == setOf(13))
    t.move(1,300f,target)
    t.move(1,300f,50f)
    check("overshoot keeps walking without sprint", !t.showRun && held == setOf(13))
    t.move(1,300f,target)
    t.up(1)
    check("lift releases Run", !t.showRun && held.isEmpty())
    t.down(1,350f,600f,.2f,.5f)
    check("new thumb sets new anchor", t.stick.cy == 600f && t.run.cx == 350f)
    t.move(1,350f,470f)
    t.down(2,1200f,500f,.6f,.5f)
    t.move(2,1300f,500f)
    val aim = t.buttons.first { it.code == -2 }
    t.down(3,aim.cx,aim.cy,0f,0f)
    check("walk, aim and swipe", held == setOf(13,-2) && look > 0)
    val previous = look
    t.move(2,1300f,500f)
    check("stationary thumb stops camera", previous == look)
    t.sync(intArrayOf(1,2))
    check("lost aim released", held == setOf(13))
    t.switchMenu(true)
    check("menu releases movement", held.isEmpty() && !t.stick.pressed)
}
