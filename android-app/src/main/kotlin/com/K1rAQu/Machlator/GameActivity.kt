package com.K1rAQu.Machlator

import android.app.Activity
import android.app.GameManager
import android.app.GameState
import android.content.Context
import android.graphics.Color
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** The game's screen: its picture, the frame counter, the touch controller, and the run of the game itself. */
class GameActivity : Activity(), SurfaceHolder.Callback {
    companion object {
        // UI thread only. A recreated activity must not start a second writer.
        private var backupRunning = false

        // Process-wide (the game runs in the ":game" process): Android may destroy and recreate this
        // activity while it is in the background; the new instance must reattach to the running game
        // instead of starting a second nativeRunGame in the same process.
        @Volatile
        private var launched = false
        /** nativeRunGame returned: nothing native may be called any more, from any screen of this process. */
        @Volatile
        private var gameReturned = false
        /** A quit of this process is under way (the player's, or the game's task removed): started once. */
        @Volatile
        private var quitStarted = false

        /** How long the game may take to save and end when the player quits. */
        private const val QUIT_GAME_MS = 6000L

        /**
         * Ends the running game: it is asked to quit as by Cmd+Q (it may save) and has [QUIT_GAME_MS] for that, then the
         * runtime saves its caches and the process ends. A timer ends it anyway if the native side does not come back.
         * [screen]: closed at the end, null when there is none.
         */
        private fun endGame(ctx: Context, screen: Activity?) {
            quitStarted = true
            val end = { Process.killProcess(Process.myPid()) }
            Handler(Looper.getMainLooper()).postDelayed(end, QUIT_GAME_MS + 6000L)
            val app = ctx.applicationContext
            Thread({
                try {
                    if (launched && !gameReturned) {
                        MachlatorJni.nativeRequestQuit()
                        val until = SystemClock.elapsedRealtime() + QUIT_GAME_MS
                        while (!gameReturned && SystemClock.elapsedRealtime() < until && MachlatorJni.nativeQuitState() != 2) Thread.sleep(50)
                        // Told that it ends, the game returns from its main() on its own when its loop was AppKit's.
                        val grace = SystemClock.elapsedRealtime() + 1000L
                        while (!gameReturned && MachlatorJni.nativeQuitState() == 2 && SystemClock.elapsedRealtime() < grace) Thread.sleep(50)
                    }
                    if (launched && !gameReturned) MachlatorJni.nativeShutdown()
                } catch (_: Throwable) {
                }
                GameKeepAliveService.stop(app)
                // The screen goes first: one whose process ends under it is started again by the system.
                if (screen == null) end() else screen.runOnUiThread { screen.finish(); end() }
            }, "WinterQuit").start()
        }

        /**
         * Ends the game when there is no screen to do it from: the player swiped its task away in Recents, the activity
         * went with it, but GameKeepAliveService keeps the process alive, and the game would go on with its music.
         */
        fun quitWithoutScreen(ctx: Context, why: String) {
            if (quitStarted || !launched || gameReturned) return
            Log.i("MLR_GAME", "Quitting the game: $why")
            endGame(ctx, null)
        }

        /** After the system reports the end of this screen's coming up: the last frames of it. */
        private const val SCREEN_SETTLE_MS = 120L
        /** The longest the start waits for that report, counted from the surface. */
        private const val SCREEN_SETTLE_TIMEOUT_MS = 1500L

        const val EXTRA_GAME_ROOT = "game_root"               // the folder that holds the .app
        const val EXTRA_GAME_ID = "game_id"                   // GameLibrary id: whose settings and data this run uses
        const val EXTRA_APP_BUNDLE = "app_bundle"
        const val EXTRA_EXE_PATH = "exe_path"
        const val EXTRA_DATA_DIR = "data_dir"
        const val EXTRA_LOG_PATH = "log_path"
        // Arguments a game gave the program it started in its place ("open X.app --args ..."; MachlatorJni.launchApp).
        const val EXTRA_PROGRAM_ARGS = "program_args"
        const val EXTRA_RENDER_WIDTH = "render_width"
        const val EXTRA_RENDER_HEIGHT = "render_height"
        const val EXTRA_VK_DRIVER_DIR = "vk_driver_dir"
        const val EXTRA_VK_DRIVER_LIB = "vk_driver_lib"
        const val EXTRA_GPU_TURBO = "gpu_turbo"

        /** Shader compiling: all cores, the player waits for it. */
        private const val COMPILE_FAST = 0
        /** Android's performance hints for the game's frame threads. */
        private const val ADPF_ON = 1

        /** 16:9 render resolutions: width and height. */
        private val RESOLUTIONS = listOf(426 to 240, 640 to 360, 854 to 480, 960 to 540, 1280 to 720, 1600 to 900, 1920 to 1080, 2560 to 1440, 3840 to 2160)

        fun resolutionForHeight(h: Int): Pair<Int, Int> = RESOLUTIONS.firstOrNull { it.second == h } ?: (1280 to 720)
    }

    // The size the game renders at (runtime DisplayConfig: the NSScreen / CGDisplay size it sees).
    private var gameWidth = 1280
    private var gameHeight = 720

    /** SurfaceView that keeps the given aspect ratio inside the space its parent offers. */
    private class AspectSurfaceView(ctx: Context, private val aw: Int, private val ah: Int) : SurfaceView(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            if (w == 0 || h == 0) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                return
            }
            var vw = w
            var vh = (w.toLong() * ah / aw).toInt()
            if (vh > h) {
                vh = h
                vw = (h.toLong() * aw / ah).toInt()
            }
            // The render width is rounded to a multiple of 8, so a picture of the screen's own shape misses it by a few
            // pixels: up to 1 % is filled instead of leaving a thin bar.
            if (w - vw <= w / 100 && h - vh <= h / 100) {
                vw = w
                vh = h
            }
            setMeasuredDimension(vw, vh)
        }
    }

    private lateinit var surfaceView: AspectSurfaceView
    private lateinit var loading: WinterLoading
    private lateinit var hud: GameHud
    private lateinit var meters: GameMeters
    private lateinit var saveButton: android.widget.Button
    private var modsStarted = false
    private var doorButton: android.widget.Button? = null
    private var returnButton: android.widget.Button? = null
    private var doorState = 0

    private fun cabinButton(command: () -> Int) = android.widget.Button(this).apply {
        visibility = View.GONE
        setTextColor(Color.WHITE)
        backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(35,51,64))
        setOnClickListener {
            if (resumed && hasWindowFocus() && !quitStarted && !gameReturned)
                MachlatorJni.nativeCabinAction(command())
        }
    }

    private fun updateDoor() {
        val button = doorButton ?: return
        val state = if (resumed && hasWindowFocus() && !quitStarted && !gameReturned)
            MachlatorJni.nativeCabinAction(0) else 0
        if (state == doorState) return
        doorState = state
        // The low byte identifies the primary action and door. Bit 8 offers Return.
        val primary = state and 255
        returnButton?.visibility = if ((state and 256) != 0) View.VISIBLE else View.GONE
        button.visibility = if (primary == 0) View.GONE else View.VISIBLE
        button.isEnabled = primary != 2
        button.text = when (primary) {
            1 -> tr("Leave cabin", "Выйти из дома")
            2 -> tr("Opening cabin…", "Открываем дом…")
            3 -> tr("Travel to cabin", "К дому")
            else -> tr("Enter cabin", "Войти в дом")
        }
    }
    private var saveUnsupported = false
    private var savePending = false

    private fun backUpAndSave() {
        if (backupRunning || !resumed || !hasWindowFocus() || quitStarted || gameReturned) return
        backupRunning = true
        savePending = true
        saveButton.visibility = View.GONE
        hud.say(tr("Backing up saves…", "Копирование сохранений…"))
        val game = GameLibrary.current
        Thread({
            val failure = runCatching {
                val entry = checkNotNull(game) { tr("No active game", "Игра не выбрана") }
                val info = SaveArchive.Info(entry.id, entry.name, entry.version,
                    packageManager.getPackageInfo(packageName, 0).versionName ?: "?")
                SaveArchive.backup(GameLibrary.savesDir(this, entry.id),
                    SaveArchive.manualDir(Winter.backupDir(this, entry.id)), info)
            }.exceptionOrNull()
            ui.post {
                backupRunning = false
                val pending = savePending
                savePending = false
                if (isDestroyed || isFinishing || gameReturned || quitStarted) return@post
                if (failure != null) {
                    val reason = failure.message ?: failure.javaClass.simpleName
                    hud.say(tr("Not saved. Backup failed: $reason", "Игра не сохранена. Ошибка копирования: $reason"), ms = 6000L)
                    return@post
                }
                // request() starts the native 1.5 second deadline and checks that the panel is still ready.
                if (!pending || !resumed || !hasWindowFocus() || !MachlatorJni.nativeRequestPauseSave())
                    hud.say(tr("Save unavailable", "Сохранение недоступно"))
            }
        }, "winter-save-backup").start()
    }

    private lateinit var pad: PadView
    private lateinit var gyroAim: GyroAim
    private lateinit var power: PowerPolicy
    private lateinit var live: LiveSettings
    private val ui = Handler(Looper.getMainLooper())

    /** Reads the temperatures, /proc and sysfs ([onSensorThread]). */
    private val sensorThread by lazy { HandlerThread("mlr-sensors", Process.THREAD_PRIORITY_BACKGROUND).apply { start() } }
    private val sensorHandler by lazy { Handler(sensorThread.looper) }
    private val sensorJobs = AtomicInteger(0)

    /** [work] on the sensor thread; left out while that thread is behind, and once the runtime is gone. */
    private fun onSensorThread(work: () -> Unit) {
        if (sensorJobs.get() >= 2 || isDestroyed) return
        sensorJobs.incrementAndGet()
        val posted = sensorHandler.post {
            try { if (!gameReturned) work() } catch (e: Exception) { Log.w("MLR_UI", "sensors: $e") } finally { sensorJobs.decrementAndGet() }
        }
        if (!posted) sensorJobs.decrementAndGet()
    }

    // ---------------------------------------------------------------- the screen

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // It comes up on the launcher's picture: no animation of its own.
        if (Build.VERSION.SDK_INT >= 34) overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        L10n.load(this)  // the ":game" process: the language the launcher had when the game was started
        GameLibrary.select(this, intent.getStringExtra(EXTRA_GAME_ID))  // before any setting is read: they are filed per game
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        live = LiveSettings.load(this)
        power = PowerPolicy(live.batterySaver)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        fun whole() = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER)

        // The game renders at its NSScreen size (runtime DisplayConfig = the launcher's resolution choice). The surface
        // gets exactly that size and the view is fitted (aspect kept) and centered: the system compositor scales it onto
        // the screen, so the runtime draws straight into the swapchain with no extra copy. In another aspect mode the
        // height stays and the width follows: a real view of that shape, not a stretch.
        gameHeight = intent.getIntExtra(EXTRA_RENDER_HEIGHT, 720).coerceIn(90, 4320)
        gameWidth = widthFor(live.aspectMode, intent.getIntExtra(EXTRA_RENDER_WIDTH, 1280).coerceIn(160, 7680))
        surfaceView = AspectSurfaceView(this, gameWidth, gameHeight)
        surfaceSize().let { (w, h) -> surfaceView.holder.setFixedSize(w, h) }
        surfaceView.holder.addCallback(this)
        root.addView(surfaceView, whole())

        pad = PadView(this, surfaceView)
        root.addView(pad, whole())
        saveButton = android.widget.Button(this).apply {
            text = tr("Save Game", "Сохранить игру")
            visibility = View.GONE
            setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(35,51,64))
            setOnClickListener { backUpAndSave() }
        }
        root.addView(saveButton, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END).apply {
            bottomMargin = (12 * resources.displayMetrics.density).toInt()
            marginEnd = bottomMargin
        })

        if ((intent.getIntExtra("winter.mods",0) and 8) != 0) {
            val actions = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
            }
            doorButton = cabinButton { doorState and 255 }.also { actions.addView(it) }
            returnButton = cabinButton { 4 }.also {
                it.text = tr("Return", "Вернуться")
                actions.addView(it)
            }
            root.addView(actions, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = (12 * resources.displayMetrics.density).toInt()
            })
        }

        // What the runtime is busy with until the first frame, over the controls: its own keys take touches. Nothing on
        // it moves until this screen is up (settleScreen).
        loading = WinterLoading(this, startLine()).apply {
            onStop = ::stopWarmup
            still = screenSettled.count != 0L
        }
        root.addView(loading, whole())

        hud = GameHud(this)
        hud.mode = live.hudMode
        hud.setFps(0L)
        hud.addTo(root)
        meters = GameMeters(this, hud)

        gyroAim = GyroAim(this) { yaw, pitch, timestampNs ->
            if (controllerThere) controller.gyro(yaw, pitch, live) else pad.gyro(yaw, pitch, timestampNs)
        }
        pad.setGyro(live.gyroSens, live.gyroInvertX, live.gyroInvertY)
        (getSystemService(Context.INPUT_SERVICE) as InputManager).registerInputDeviceListener(inputListener, ui)
        refreshControllers(announce = false)
        applyPad()

        setContentView(root)
        window.insetsController?.let { ctrl ->
            ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /** Render width for the chosen height in an aspect mode, a multiple of 8; at 16:9 it is [width16x9]. */
    private fun widthFor(mode: Int, width16x9: Int): Int {
        val b = windowManager.currentWindowMetrics.bounds
        val screen = maxOf(b.width(), b.height()).toDouble() / minOf(b.width(), b.height()).coerceAtLeast(1)
        val aspect = LiveSettings.aspectRatio(mode, screen)
        if (abs(aspect - 16.0 / 9.0) <= 0.01) return width16x9
        return (Math.round(gameHeight * aspect / 8.0).toInt() * 8).coerceAtLeast(16)
    }

    /**
     * The size of the surface's buffers: the render size (the compositor scales it), or with FSR 1 / SGSR 1 the screen's
     * own pixels at the game's aspect ratio, so the runtime enlarges the frame with the upscaler. The game's screen stays
     * the render size either way. No enlargement when the render size already fills the screen.
     */
    private fun surfaceSize(): Pair<Int, Int> {
        if (live.spatialUpscaler == LiveSettings.SPATIAL_OFF) return gameWidth to gameHeight
        val b = windowManager.currentWindowMetrics.bounds
        val sw = maxOf(b.width(), b.height())
        val sh = minOf(b.width(), b.height())
        var w = sw
        var h = (sw.toLong() * gameHeight / gameWidth.coerceAtLeast(1)).toInt()
        if (h > sh) {
            h = sh
            w = (sh.toLong() * gameWidth / gameHeight.coerceAtLeast(1)).toInt()
        }
        w = w and 1.inv()
        h = h and 1.inv()
        return if (w <= gameWidth || h <= gameHeight) gameWidth to gameHeight else w to h
    }

    // ---------------------------------------------------------------- the start

    /**
     * The game's start (threads on every core) waits for this screen to come up, or that stutters: the start's thread
     * waits here until the system says its animation is over ([onEnterAnimationComplete]) and a moment more; a system that
     * never says so is not waited for longer than [SCREEN_SETTLE_TIMEOUT_MS].
     */
    private val screenSettled = CountDownLatch(1)

    private fun settleScreen() {
        if (screenSettled.count == 0L) return
        loading.still = false
        if (launched) startTicks()
        screenSettled.countDown()
    }

    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        ui.postDelayed(::settleScreen, SCREEN_SETTLE_MS)
    }

    private fun partName() = Winter.partName(intent.getStringExtra(Winter.EXTRA_PART))

    /** Under the bar of the start's picture: what starts and the driver it starts with. */
    private fun startLine(): String {
        val dir = intent.getStringExtra(EXTRA_VK_DRIVER_DIR) ?: ""
        val driver = if (dir.isEmpty()) null else DriverStore.find(this, File(dir).name)?.name
        return partName() + ", " + (driver?.let { tr("$it driver", "драйвер $it") } ?: tr("system driver", "системный драйвер"))
    }

    /** "Skip and play" / "Cancel" on the start's picture. A cancelled start ends when the shaders under way are done. */
    private fun stopWarmup(cancel: Boolean) {
        MachlatorJni.nativeStopWarmup(cancel)
        if (cancel) ui.postDelayed(::leave, 8000L)
    }

    /** The end of the game's process. */
    private fun leave() {
        GameKeepAliveService.stop(this)
        finish()
        Process.killProcess(Process.myPid())
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        // A new layer behind the same Surface object: its frame-rate vote is set again on the next tick.
        votedSurface = null
        if (launched) {
            // Back from the background (possibly in a recreated activity): hand the new surface to the running game.
            MachlatorJni.nativeSurfaceAvailable(holder.surface)
            startTicks()
            return
        }
        launched = true
        val displayHz = (display?.refreshRate ?: 60f).let { if (it in 24f..480f) it else 60f }
        sentDisplayHz = displayHz  // the start value goes through nativeRunGame; changes through checkDisplayRate
        MachlatorJni.nativeSetFpsLimit(power.fps(live.fpsLimit))
        MachlatorJni.nativeSetThermalGuard(power.heatGuard(live.thermalGuard))
        MachlatorJni.nativeSetCompileMode(COMPILE_FAST)
        MachlatorJni.nativeSetLowLatency(false)
        MachlatorJni.nativeSetPresentUpscaler(live.spatialUpscaler, live.spatialSharpness)
        MachlatorJni.nativeSetAdpf(ADPF_ON)
        // Steam answers the game as if it ran offline; its Discord library is answered by the runtime.
        MachlatorJni.nativeSetSteamOfflineStub(true)
        MachlatorJni.nativeSetDiscordStub(true)
        // The game's HTTP(S) and certificate checks go to Android's network stack (HostNet).
        MachlatorJni.nativeSetHostNet(true)
        // The SoC by name for the log and for the CPU name the game reads (SocNames.kt).
        MachlatorJni.nativeSetSocName(SocNames.brand())
        // The game's controller rumble (CoreHaptics): the real controller's motors, else the console's vibrator.
        if (live.rumble) Rumble.attach(this) else MachlatorJni.nativeSetVibrator(false)
        MachlatorJni.attachUrlOpener(this)
        MachlatorJni.attachAppLauncher(this, intent)  // a program the game starts in its place (WINTERMUTE)
        if (screenSettled.count == 0L) startTicks()
        // Keeps the game process from being reclaimed first when another app comes to the front.
        GameKeepAliveService.start(this, partName())
        ui.postDelayed(::settleScreen, SCREEN_SETTLE_TIMEOUT_MS)

        fun extra(name: String) = intent.getStringExtra(name) ?: ""
        val game = GameLibrary.current
        val dataDir = extra(EXTRA_DATA_DIR).ifEmpty { GameLibrary.dataDir(this, game?.id ?: "unknown").absolutePath }
        Thread({
            runCatching { screenSettled.await(SCREEN_SETTLE_TIMEOUT_MS + 1000L, TimeUnit.MILLISECONDS) }
            intent.getStringArrayExtra(EXTRA_PROGRAM_ARGS)?.takeIf { it.isNotEmpty() }?.let { MachlatorJni.nativeSetStoreArgs(it) }
            // The shaders and pipelines, then the game: both inside nativeRunGame (runtime start-up stages).
            MachlatorJni.nativeRunGame(
                holder.surface,
                gameWidth,  // the chosen render size, not the surface's: the game's screen
                gameHeight,
                extra(EXTRA_GAME_ROOT),
                dataDir,
                extra(EXTRA_LOG_PATH),
                extra(EXTRA_VK_DRIVER_DIR),
                extra(EXTRA_VK_DRIVER_LIB),
                power.turbo(intent.getIntExtra(EXTRA_GPU_TURBO, LiveSettings.TURBO_OFF)),
                displayHz,
                extra(EXTRA_APP_BUNDLE),
                extra(EXTRA_EXE_PATH),
                game?.id ?: "",
            )
            // The runtime is gone once nativeRunGame returned (it saved the pipeline cache and flushed the log
            // itself): nothing native may be called from here on.
            gameReturned = true
            runOnUiThread(::leave)
        }, "WinterGame").start()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    // Android lets no thread touch the surface once this returns: the runtime releases its swapchain inside the call
    // (waits for the GPU to go idle, a frame at most).
    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (launched && !gameReturned) MachlatorJni.nativeSurfaceLost()
    }

    // ---------------------------------------------------------------- four times a second

    // [0] frames per second x 10, [1] frames presented, [5] shaders stubbed after GPU faults, [6] GPU busy ns.
    private val perfStats = LongArray(7)
    private var ticks = 0
    private var stubsTold = false
    private val startup = IntArray(4)  // stage, done, total, compile heat level
    private var startupReported = false

    private fun startTicks() {
        ui.removeCallbacks(tick)
        ui.postDelayed(tick, 250L)
    }

    private val tick: Runnable = object : Runnable {
        override fun run() {
            if (!launched || gameReturned) return
            MachlatorJni.nativeGetPerfStats(perfStats)
            if (hud.mode != LiveSettings.HUD_OFF) hud.setFps(perfStats[0])
            updateLoading(perfStats[1])
            if (!quitStarted && resumed && perfStats[1] > 0 && intent.hasExtra("winter.mods")) {
                if (!modsStarted) {
                    modsStarted = true
                    MachlatorJni.nativeEnableMods(intent.getIntExtra("winter.mods", 0))
                }
                if (ticks % 4 == 0) MachlatorJni.nativeModMessage()?.let {
                    hud.say(it, ms = if (it.contains("draws/frame")) 15000L else 5500L)
                }
            }
            if (doorButton != null) {
                // Supply foreground state, but never offer the normal save control for a temporary HOME.
                if (!quitStarted) MachlatorJni.nativePauseSaveStatus(resumed && hasWindowFocus())
                updateDoor()
            } else if (!saveUnsupported && perfStats[1] > 0 && !quitStarted) {
                val status = MachlatorJni.nativePauseSaveStatus(resumed && hasWindowFocus())
                if (status != 1) savePending = false
                saveButton.visibility = if (status == 1 && resumed && !backupRunning) View.VISIBLE else View.GONE
                when (status) {
                    3 -> {
                        saveUnsupported = true
                        hud.say(tr("Manual save unavailable. See WinterSave in the log.",
                            "Сохранение недоступно. См. WinterSave в журнале."))
                    }
                    4 -> hud.say(tr("Save could not be confirmed", "Не удалось подтвердить сохранение"))
                    5 -> hud.say(tr("Save requested. Check the game message.",
                        "Запрос отправлен. Проверьте сообщение игры."))
                }
            }
            tellStubs(perfStats[5])
            updatePreferredDisplayMode()
            checkDisplayRate()
            // Also with the counter off: the runtime and the log follow the temperatures.
            if (ticks % 8 == 0) onSensorThread { meters.temps() }
            if (ticks % 4 == 0) perfStats[6].let { gpuNs -> onSensorThread { meters.load(gpuNs) } }
            ticks++
            ui.postDelayed(this, 250L)
        }
    }

    /** The start's picture; gone for good once the game has presented a frame. */
    private fun updateLoading(frames: Long) {
        if (loading.visibility != View.VISIBLE || loading.alpha < 1f) return
        if (frames > 0) {
            loading.finish()
            hud.held = false
            pad.wake()
            reportGameState(loading = false)
            return
        }
        if (!startupReported) {
            startupReported = true
            reportGameState(loading = true)
        }
        MachlatorJni.nativeGetStartupProgress(startup)
        loading.set(startup[0], startup[1], startup[2])
    }

    /**
     * Shaders the runtime runs as empty stubs because GPU faults were blamed on them (shader_cache/v<N>/gpu_faults.txt):
     * the picture is then incomplete, which is said once a run.
     */
    private fun tellStubs(count: Long) {
        if (count <= 0L || stubsTold || hud.held) return
        stubsTold = true
        hud.say(tr("Shaders switched off after a failure: $count. Driver, Clear brings them back",
            "Отключено шейдеров после сбоя: $count. Вернуть: «Драйвер», «Очистить»"), ms = 8000L)
    }

    /**
     * Android Game Mode: the app declares itself a game (res/xml/game_mode_config.xml), so the system's game dashboard
     * and the maker's game tools can apply their performance profile to it. The mode is the player's choice there; here
     * it is logged, and the start is reported as loading (GameState), which some firmwares use to raise CPU clocks.
     */
    private fun reportGameState(loading: Boolean) {
        try {
            val gm = getSystemService(GameManager::class.java) ?: return
            if (loading) {
                val mode = when (val m = gm.gameMode) {
                    GameManager.GAME_MODE_UNSUPPORTED -> "UNSUPPORTED (the system has no game mode for this app)"
                    GameManager.GAME_MODE_STANDARD -> "STANDARD"
                    GameManager.GAME_MODE_PERFORMANCE -> "PERFORMANCE"
                    GameManager.GAME_MODE_BATTERY -> "BATTERY"
                    4 -> "CUSTOM"  // GAME_MODE_CUSTOM, Android 14
                    else -> "mode $m"
                }
                MachlatorJni.nativeLogLine("Android game mode: $mode")
            }
            if (Build.VERSION.SDK_INT >= 33)
                gm.setGameState(GameState(loading, if (loading) GameState.MODE_NONE else GameState.MODE_GAMEPLAY_UNINTERRUPTIBLE))
        } catch (e: Exception) {
            MachlatorJni.nativeLogLine("Android game mode: not available ($e)")
        }
    }

    // ---------------------------------------------------------------- the display

    // Refresh rate last handed to the runtime; the display mode asked for (0 = none yet); the surface whose frame-rate
    // vote was set.
    private var sentDisplayHz = 0f
    private var requestedModeId = 0
    private var votedSurface: Surface? = null
    private var votedSurfaceHz = 0f

    /**
     * The display's current refresh rate (the rate this app's frames are shown at, frame rate overrides included) to the
     * runtime when it changed: Android switches it on its own while the game runs.
     */
    private fun checkDisplayRate() {
        val hz = display?.refreshRate ?: return
        if (hz < 24f || hz > 480f || abs(hz - sentDisplayHz) < 0.5f) return
        sentDisplayHz = hz
        MachlatorJni.nativeSetDisplayRate(hz)
    }

    // Vote for the same mode on the window and surface. Android can override both.
    private fun updatePreferredDisplayMode() {
        val d = display ?: return
        val cur = d.mode
        val sameSize = d.supportedModes.filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
        val preferred = power.display(sameSize) { it.refreshRate } ?: return
        if (preferred.modeId != requestedModeId) {
            requestedModeId = preferred.modeId
            window.attributes = window.attributes.apply { preferredDisplayModeId = preferred.modeId }
            val rates = sameSize.map { String.format(Locale.US, "%.0f", it.refreshRate) }.distinct().joinToString(" / ")
            MachlatorJni.nativeLogLine(String.format(Locale.US,
                "Display mode: requested mode %d (%.0f Hz, %dx%d; modes at this size: %s Hz; now %.0f Hz)",
                preferred.modeId, preferred.refreshRate, cur.physicalWidth, cur.physicalHeight, rates, d.refreshRate))
        }
        val surface = surfaceView.holder.surface
        if (!surface.isValid || (surface === votedSurface && preferred.refreshRate == votedSurfaceHz)) return
        votedSurface = surface  // also after a failure: no retry every tick
        votedSurfaceHz = preferred.refreshRate
        try {
            surface.setFrameRate(preferred.refreshRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS)
        } catch (e: Exception) {
            MachlatorJni.nativeLogLine("Display mode: the surface's frame-rate vote failed: $e")
        }
    }

    // ---------------------------------------------------------------- controllers

    private val controller = PhysicalGamepad()
    private var controllerThere = false
    private var controllerNames: List<String> = emptyList()
    private var lastControllerReport = ""

    private val inputListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refreshControllers(announce = true)
        override fun onInputDeviceRemoved(deviceId: Int) = refreshControllers(announce = true)
        override fun onInputDeviceChanged(deviceId: Int) = refreshControllers(announce = false)
    }

    /** Looks at the connected input devices; the touch controller is there only while no real one is. */
    private fun refreshControllers(announce: Boolean) {
        val report = PhysicalGamepad.report()
        if (report != lastControllerReport) {
            lastControllerReport = report
            MachlatorJni.nativeLogLine(report)
        }
        Rumble.devicesChanged()
        val names = PhysicalGamepad.connected()
        val there = names.isNotEmpty()
        val changed = names != controllerNames
        controllerNames = names
        if (there != controllerThere) {
            controllerThere = there
            // What the departed source was holding must not stay pressed in the game.
            if (there) pad.reset() else controller.reset()
            applyPad()
        }
        if (announce && changed) hud.say(if (there) tr("Controller connected", "Контроллер подключён") else tr("Controller disconnected", "Контроллер отключён"))
    }

    private fun applyPad() {
        pad.controlsEnabled = live.padEnabled && !controllerThere
        applyGyro()
    }

    /** The gyroscope is listened to only while aiming with it is on, a controller is there and the game is in front. */
    private fun applyGyro() {
        if (resumed && live.gyro && (controllerThere || live.padEnabled)) gyroAim.start() else gyroAim.stop()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (loading.onKey(event) || controller.onKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean = controller.onMotion(ev) || super.dispatchGenericMotionEvent(ev)

    // ---------------------------------------------------------------- front and back

    private var resumed = false
    private var focusSent: Boolean? = null  // what the game was last told

    /** The game's window has the focus while this screen is in front (AppKit's "became key" / "resigned key"). */
    private fun applyGameFocus() {
        if (!launched || focusSent == resumed) return
        focusSent = resumed
        MachlatorJni.nativeSetAppFocused(resumed)
    }

    override fun onPause() {
        super.onPause()
        // Fingers lifted while backgrounded never deliver ACTION_UP: release everything in the game.
        pad.reset()
        if (launched) controller.reset()
        saveButton.visibility = View.GONE
        savePending = false
        resumed = false
        applyGameFocus()
        applyGyro()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        applyGameFocus()
        applyGyro()
    }

    // Memory pressure: the GPU allocator frees its empty blocks. The call only wakes the runtime's allocator thread.
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (launched) MachlatorJni.nativeTrimMemory(level)
    }

    override fun onDestroy() {
        (getSystemService(Context.INPUT_SERVICE) as InputManager).unregisterInputDeviceListener(inputListener)
        // It re-posts itself and holds this activity; a recreated one starts its own in surfaceCreated. The timers that
        // end the process stay.
        ui.removeCallbacks(tick)
        sensorThread.quitSafely()
        // Finished for good (the task was removed, not a re-creation by the system) while the game still runs and no
        // quit was asked for: end the game instead of leaving it running without a screen.
        if (isFinishing) quitWithoutScreen(this, "its screen was closed")
        super.onDestroy()
    }

    private var lastBackMs = 0L

    /** Back ends the game, and only when pressed twice within 2 s: a stray edge swipe must not. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (quitStarted) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastBackMs > 2000L) {
            lastBackMs = now
            hud.say(tr("Press Back again to quit", "Нажмите «Назад» ещё раз, чтобы выйти"), ms = 2000L)
            return
        }
        hud.say(tr("Saving and quitting", "Сохраняем и выходим"), stays = true)
        endGame(this, this)
    }
}
