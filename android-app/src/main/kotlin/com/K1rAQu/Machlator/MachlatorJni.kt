package com.K1rAQu.Machlator

import android.content.Context
import android.view.Surface

/** The runtime (libmachlator.so): what the launcher calls in it, and what it calls here by name (vibrate, openUrl, launchApp). */
object MachlatorJni {
    @JvmStatic external fun nativeEnableMods(mask: Int)
    @JvmStatic external fun nativeCabinAction(pressed: Boolean): Int
    @JvmStatic external fun nativeModMessage(): String?
    @JvmStatic external fun nativePauseSaveStatus(active: Boolean): Int
    @JvmStatic external fun nativeRequestPauseSave(): Boolean
    @JvmStatic external fun nativeCursorMode(): Int
    @JvmStatic external fun nativeTouchButton(code: Int, down: Boolean)
    @JvmStatic external fun nativeTouchMotion(kind: Int, x: Float, y: Float)
    init {
        System.loadLibrary("machlator")
    }

    // --- The game's controller rumble (runtime/frameworks/core_haptics.cpp -> Rumble.kt) ---

    /** Called by the runtime's haptics mixer thread: each handle's motor 0..255 for durationMs, both 0 = stop. */
    @JvmStatic
    fun vibrate(left: Int, right: Int, durationMs: Int) = Rumble.play(left, right, durationMs)

    // Whether anything can vibrate (Rumble): the runtime's CoreHaptics sink is set only then.
    @JvmStatic
    external fun nativeSetVibrator(present: Boolean)

    // --- Links the game asks the system to open (-[NSWorkspace openURL:]) ---

    @Volatile private var urlContext: Context? = null

    /**
     * Before nativeRunGame: an http / https link the game opens goes to the phone's browser (the sign-in page of the
     * game's online service, its store or support page). The game moves to the background meanwhile, like any app.
     */
    fun attachUrlOpener(context: Context) {
        urlContext = context.applicationContext
        nativeSetUrlOpener(true)
    }

    /** Called by the runtime on a game thread. True: the system took the link. */
    @JvmStatic
    fun openUrl(url: String): Boolean {
        val ctx = urlContext ?: return false
        val uri = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return false
        if (uri.scheme != "https" && uri.scheme != "http") return false
        // On the main thread (0.2.34 started it on the game's thread and the start failed; the reason was not logged).
        val ok = java.util.concurrent.atomic.AtomicBoolean(false)
        val done = java.util.concurrent.CountDownLatch(1)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try {
                ctx.startActivity(
                    android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
                        .addCategory(android.content.Intent.CATEGORY_BROWSABLE)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                ok.set(true)
            } catch (e: RuntimeException) {
                android.util.Log.w("MLR_FW", "openUrl: the browser was not started: $e")  // no browser, or refused
            } finally {
                done.countDown()
            }
        }
        done.await(3, java.util.concurrent.TimeUnit.SECONDS)
        return ok.get()
    }

    @JvmStatic
    external fun nativeSetUrlOpener(present: Boolean)

    // --- A macOS program the game starts in its place before it quits ---
    // The Long Dark: WINTERMUTE in the main menu runs its own .app (Utils.QuitAndRunApplication, "open X.app") and
    // quits. The runtime hands that bundle over at the end of the game's process; it starts as the next game run with
    // the settings of this one (RelaunchActivity waits in the app's main process until this process is gone).

    @Volatile private var launchActivity: android.app.Activity? = null
    @Volatile private var launchTemplate: android.content.Intent? = null

    /** Before nativeRunGame: [template] is the game screen's own start (its extras are copied for the next run). */
    fun attachAppLauncher(activity: android.app.Activity, template: android.content.Intent) {
        launchActivity = activity
        launchTemplate = android.content.Intent(template)
        nativeSetAppLauncher(true)
    }

    /** Called by the runtime while the game's process ends. True: the next run of [bundle] is on its way. */
    @JvmStatic
    fun launchApp(bundle: String, args: Array<String>): Boolean {
        val activity = launchActivity ?: return false
        val template = launchTemplate ?: return false
        val app = java.io.File(bundle)
        val exe = MacBundles.inspect(app)?.executable ?: return false
        val oldLog = template.getStringExtra(GameActivity.EXTRA_LOG_PATH).orEmpty()
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val logDir = java.io.File(oldLog).parentFile
        val target = android.content.Intent(template).apply {
            putExtra(GameActivity.EXTRA_APP_BUNDLE, app.absolutePath)
            putExtra(GameActivity.EXTRA_EXE_PATH, exe.absolutePath)
            putExtra(GameActivity.EXTRA_GAME_ROOT, app.parentFile?.absolutePath ?: app.absolutePath)
            if (logDir != null) putExtra(GameActivity.EXTRA_LOG_PATH, java.io.File(logDir, "winter_${stamp}.log").absolutePath)
            putExtra(GameActivity.EXTRA_PROGRAM_ARGS, args)
            putExtra(Winter.EXTRA_PART, Winter.partOf(app))
        }
        android.util.Log.i("MLR_FW", "launchApp: $bundle (${args.joinToString(" ")}) -> ${exe.absolutePath}")
        val ok = java.util.concurrent.atomic.AtomicBoolean(false)
        val done = java.util.concurrent.CountDownLatch(1)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try {
                activity.startActivity(
                    android.content.Intent(activity, RelaunchActivity::class.java)
                        .putExtra(RelaunchActivity.EXTRA_TARGET, target)
                        .putExtra(RelaunchActivity.EXTRA_OLD_PID, android.os.Process.myPid())
                )
                @Suppress("DEPRECATION")
                activity.overridePendingTransition(0, 0)
                ok.set(true)
            } catch (e: RuntimeException) {
                android.util.Log.w("MLR_FW", "launchApp: the next run was not started: $e")
            } finally {
                done.countDown()
            }
        }
        done.await(3, java.util.concurrent.TimeUnit.SECONDS)
        return ok.get()
    }

    @JvmStatic
    external fun nativeSetAppLauncher(present: Boolean)

    // Before nativeRunGame: the game's NSURLConnection requests and SecTrust checks go to HostNet (Android's network
    // and the phone's trusted authorities). false = the game has no network (every request fails "not connected").
    @JvmStatic
    external fun nativeSetHostNet(on: Boolean)

    /**
     * Runs the game and returns when it ended. width x height: the size it renders at. vkDriverDir / vkDriverLib: an
     * installed Vulkan driver's folder and HAL file name, "" = the system's. gpuTurbo: LiveSettings.TURBO_*. displayHz:
     * the refresh rate of the display. appBundleDir / exePath / bundleId: the .app, its executable, CFBundleIdentifier.
     */
    @JvmStatic
    external fun nativeRunGame(
        surface: Surface?, width: Int, height: Int, gameRoot: String, dataDir: String, logPath: String,
        vkDriverDir: String, vkDriverLib: String, gpuTurbo: Int, displayHz: Float,
        appBundleDir: String, exePath: String, bundleId: String,
    ): Int

    // --- Before nativeRunGame ---

    /** Steam's library answers the game as if Steam ran offline (SteamAPI_Init succeeds). */
    @JvmStatic external fun nativeSetSteamOfflineStub(on: Boolean)

    /** The bundled Discord library is replaced by the runtime's offline stub. */
    @JvmStatic external fun nativeSetDiscordStub(on: Boolean)

    /** Arguments for the program of the next nativeRunGame. */
    @JvmStatic external fun nativeSetStoreArgs(args: Array<String>)

    /** Shader compiling: 0 fast, 1 balanced, 2 quiet. */
    @JvmStatic external fun nativeSetCompileMode(mode: Int)

    /** The SoC's marketing name (SocNames.brand()): the log's device line and the CPU name the game reads. */
    @JvmStatic external fun nativeSetSocName(name: String)

    // --- Before the game or while it runs ---

    /** The upscaler at present (LiveSettings.SPATIAL_*) and its sharpness in percent; works while the surface is larger than the game's frame. */
    @JvmStatic external fun nativeSetPresentUpscaler(mode: Int, sharpnessPct: Int)

    /** 0 = off, otherwise frames per second (5..240). */
    @JvmStatic external fun nativeSetFpsLimit(fps: Int)

    /** Lowers the frame rate while the console is too hot. */
    @JvmStatic external fun nativeSetThermalGuard(on: Boolean)

    /** The next frame starts only as early as the GPU can begin it. */
    @JvmStatic external fun nativeSetLowLatency(on: Boolean)

    /** ADPF performance hint session for the game's frame threads: 0 = off, 1 = on, 2 = on + prefer power efficiency. */
    @JvmStatic external fun nativeSetAdpf(mode: Int)

    /** The display's refresh rate changed (Hz): frame pacing follows it. */
    @JvmStatic external fun nativeSetDisplayRate(hz: Float)

    /** The hottest CPU sensor in degrees C (every 2 s): background compiles slow down by it. */
    @JvmStatic external fun nativeSetCpuTemp(celsius: Float)

    // --- While the game runs ---

    /** [0] frames per second x 10, [1] frames presented, [3] / [6] GPU busy time in ns, [5] shaders stubbed after GPU faults. */
    @JvmStatic external fun nativeGetPerfStats(outStats: LongArray)

    /** Before the first frame: [0] = stage (1 shaders, 2 pipelines, 3 loading the game, 4 the game starts), [1] = done, [2] = total. */
    @JvmStatic external fun nativeGetStartupProgress(out: IntArray)

    /** Ends the building of shaders, keeping what is built: [cancel] false = the game starts now, true = it does not start. */
    @JvmStatic external fun nativeStopWarmup(cancel: Boolean)

    /** Controller state: buttons = the runtime's VirtualGamepadButton bits, sticks -1..1 with +y up, triggers 0..1. */
    @JvmStatic external fun nativeSetGamepadState(buttons: Int, lx: Float, ly: Float, rx: Float, ry: Float, lt: Float, rt: Float)

    /** Activity resumed / paused: the game's window becomes / resigns key (the game mutes audio in the background). */
    @JvmStatic external fun nativeSetAppFocused(focused: Boolean)

    /** Activity.onTrimMemory: the runtime gives back GPU memory it holds without using (returns at once). */
    @JvmStatic external fun nativeTrimMemory(level: Int)

    /** The SurfaceView's surface went away / came back (the app in the background and back). */
    @JvmStatic external fun nativeSurfaceLost()
    @JvmStatic external fun nativeSurfaceAvailable(surface: Surface)

    /** One line into the runtime's log file. */
    @JvmStatic external fun nativeLogLine(text: String)

    /** The player quits: asks the game to end as Cmd+Q does (it may save first); nativeQuitState() is 2 when it has. */
    @JvmStatic external fun nativeRequestQuit()
    @JvmStatic external fun nativeQuitState(): Int

    /** Orderly exit: saves the pipeline cache and flushes the log. Blocks meanwhile: off the UI thread, then end the process. */
    @JvmStatic external fun nativeShutdown()
}
