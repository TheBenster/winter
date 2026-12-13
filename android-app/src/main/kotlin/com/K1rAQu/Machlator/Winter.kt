package com.K1rAQu.Machlator

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Environment
import android.os.StatFs
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** "Зима" / "Winter", the launcher for The Long Dark: what its screen does with the game's files, shaders and start. */
object Winter {
    const val STEAM_APP = 305620
    const val VERSION = "2.61"
    private const val DLC_FILE = "winter_dlc.txt"
    private const val KEY_APP = "winter_app"
    private const val KEY_ANYWAY = "winter_anyway"
    private const val KEY_RUN_DRIVER = "winter_run_driver"
    private const val KEY_RUN_AT = "winter_run_at"
    const val KEY_DLC_DUE = "winter_dlc_due"
    const val KEY_PINS_OFF = "winter_pins_off"

    /** The file lists of 2.61 (the depots' manifests): what is downloaded stays that version when the game is updated. */
    private val PINS = mapOf(305623 to 3425958880215403129L, 305625 to 2110689450928946606L, 2091332 to 3272417907231495580L,
        2095002 to 5854700179501990336L, 4922632 to 435403057216191972L)

    fun prefs(ctx: Context): android.content.SharedPreferences = ctx.getSharedPreferences(LogStorage.PREFS_NAME, Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        L10n.load(ctx)
        usePins(!prefs(ctx).getBoolean(KEY_PINS_OFF, false))
        SteamStore.load(ctx)
        StoreJob.load(ctx)
    }

    fun usePins(on: Boolean) { SteamDownload.pins = if (on) PINS else emptyMap() }

    /** Whether the game's process (":game") lives. */
    fun gameRunning(ctx: Context): Boolean = runCatching {
        ctx.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().any { it.processName.endsWith(":game") }
    }.getOrDefault(false)

    /** Free bytes on the volume of [dir] (asked of its nearest folder that exists); 0 when that volume is not there. */
    fun freeBytes(dir: File): Long {
        if (StoragePaths.missingVolume(dir.path) != null) return 0L
        val there = generateSequence(dir) { it.parentFile }.firstOrNull { it.exists() } ?: Environment.getExternalStorageDirectory()
        return runCatching { StatFs(there.path).availableBytes }.getOrDefault(0L)
    }

    /** Where the saves are kept before others are imported over them. */
    fun backupDir(ctx: Context, id: String): File = File(GameLibrary.dataDir(ctx, id), "save_backups")

    // ---------------------------------------------------------------- the game's files

    /** The game found in a folder: the main .app and the two story apps that lie beside it. */
    class Found(val main: MacBundle, val wm14: MacBundle?, val wm5: MacBundle?)

    private fun ours(b: MacBundle) = b.bundleId.startsWith("com.Hinterland.", ignoreCase = true)
    private fun story(b: MacBundle) = b.appDir.path.contains("/tld_dlc/", ignoreCase = true)

    /** The Long Dark in [folder] (or in a folder inside it); null when it is not there. */
    fun find(folder: File): Found? {
        val main = MacBundles.scan(folder).filter { ours(it) && !story(it) }.minByOrNull { it.appDir.path.length } ?: return null
        return around(main)
    }

    private fun around(main: MacBundle): Found {
        fun part(name: String) = MacBundles.child(MacBundles.child(main.appDir.parentFile, "tld_dlc"), name)
            ?.let { dir -> MacBundles.scan(dir, 2).firstOrNull { ours(it) && it.executable != null && it.arch.hasArm64 } }
        return Found(main, part("wintermute"), part("episode5"))
    }

    /** Makes [found] the launcher's game. */
    fun adopt(ctx: Context, found: Found): GameEntry {
        val entry = GameLibrary.add(ctx, found.main)
        prefs(ctx).edit().putString(KEY_APP, entry.appDir).apply()
        GameLibrary.select(ctx, entry.id)
        setDefaults(ctx)
        return entry
    }

    /** The game chosen before, read from disk again; null when there is none or its folder is not there now. */
    fun current(ctx: Context): Found? {
        val path = prefs(ctx).getString(KEY_APP, null) ?: return null
        val main = MacBundles.inspect(File(path)) ?: return null
        val e = GameLibrary.load(ctx).firstOrNull { it.appDir == main.appDir.absolutePath }
        if (e == null || e.version != main.version || e.exePath != (main.executable?.absolutePath ?: "")) GameLibrary.add(ctx, main)
        GameLibrary.select(ctx, main.bundleId)
        return around(main)
    }

    fun path(ctx: Context): String = prefs(ctx).getString(KEY_APP, null)?.let { File(it).parent } ?: ""

    fun accepted(ctx: Context): String = prefs(ctx).getString(KEY_ANYWAY, "") ?: ""
    fun accept(ctx: Context, version: String) = prefs(ctx).edit().putString(KEY_ANYWAY, version).apply()

    private fun setDefaults(ctx: Context) {
        val p = LogStorage.gamePrefs(ctx)
        if (p.contains(LogStorage.KEY_RENDER_HEIGHT)) return
        p.edit().putInt(LogStorage.KEY_RENDER_HEIGHT, 720).apply()
        LiveSettings.load(ctx).save(ctx)
    }

    /**
     * After a download from Steam: the game is told of the add-ons the account owns and that were downloaded (the
     * offline Steam stub reads this list beside each .app). A folder the player chose by hand keeps its own list.
     */
    fun writeAddOns(ctx: Context, found: Found) {
        val game = SteamStore.games.firstOrNull { it.appId == STEAM_APP } ?: return
        val chosen = SteamStore.choiceFor(ctx, game).addOns.map { it.appId }
        val list = SteamStore.addOnsOf(game).filter { (a, bytes) -> bytes == 0L || a.appId in chosen }.map { it.first }
        val text = list.joinToString("") { "${it.appId} ${it.name.replace('\n', ' ')}\n" }
        for (b in listOfNotNull(found.main, found.wm14, found.wm5)) {
            runCatching { File(b.appDir.parentFile, DLC_FILE).writeText(text) }.onFailure { StoreLog.i("MLR_STORE", "add-ons list: $it") }
        }
        prefs(ctx).edit().remove(KEY_DLC_DUE).apply()
    }

    // ---------------------------------------------------------------- shaders

    private fun cacheDir(ctx: Context, id: String) = File(GameLibrary.dataDir(ctx, id), "shader_cache")

    /** The last run's driver owns the list of built shaders that run has named (pso_library/last_warmed.txt). */
    private fun noteRun(ctx: Context, id: String) {
        val p = LogStorage.gamePrefs(ctx)
        val note = File(cacheDir(ctx, id), "pso_library/last_warmed.txt")
        val driver = p.getString(KEY_RUN_DRIVER, null) ?: return
        if (!note.isFile || note.lastModified() < p.getLong(KEY_RUN_AT, 0L)) return
        runCatching { p.edit().putString("winter_warmed_$driver", note.readText().trim()).remove(KEY_RUN_DRIVER).apply() }
    }

    /** Shaders the game has shown so far, and those ready for [driver]. */
    fun shaders(ctx: Context, id: String, driver: String): Pair<Int, Int> = runCatching {
        noteRun(ctx, id)
        val states = File(cacheDir(ctx, id), "pso_library/states.txt")
        if (!states.isFile) return 0 to 0
        val all = states.readLines().filterTo(HashSet()) { it.length > 2 && it[0] != 'C' }
        val note = LogStorage.gamePrefs(ctx).getString("winter_warmed_$driver", null)?.split('\n')
        val built = note?.firstOrNull()?.let { File(it) }?.takeIf { it.isFile }?.readLines()?.toHashSet() ?: emptySet()
        val ready = all.count { it in built }
        val never = note?.getOrNull(1)?.toIntOrNull() ?: 0
        (all.size - never).coerceAtLeast(ready) to ready
    }.getOrDefault(0 to 0)

    /** Deletes what is built; what the game has shown stays recorded, so it is built again before the next start. */
    fun clearShaders(ctx: Context, id: String) {
        cacheDir(ctx, id).listFiles()?.forEach { if (it.name != "pso_library" && it.name != "hot_pipelines.txt") it.deleteRecursively() }
    }

    // ---------------------------------------------------------------- the start

    fun driverId(ctx: Context): String = LogStorage.gamePrefs(ctx).getString(LogStorage.KEY_VK_DRIVER, "") ?: ""
    fun renderHeight(ctx: Context): Int = LogStorage.gamePrefs(ctx).getInt(LogStorage.KEY_RENDER_HEIGHT, 720)

    /** What starts [part] of the game ("survival", "wm14", "wm5"): its shaders are built first, then it runs. */
    fun startIntent(ctx: Context, entry: GameEntry, found: Found, part: String): Intent {
        val app = when (part) { "wm14" -> found.wm14; "wm5" -> found.wm5; else -> null } ?: found.main
        val driver = DriverStore.find(ctx, driverId(ctx))
        val data = GameLibrary.dataDir(ctx, entry.id).apply { mkdirs() }
        val log = File(LogStorage.getLogsDir(ctx), "winter_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".log")
        LogStorage.gamePrefs(ctx).edit()
            .putString(KEY_RUN_DRIVER, driver?.id ?: "").putLong(KEY_RUN_AT, System.currentTimeMillis() / 1000 * 1000).apply()
        val (w, h) = GameActivity.resolutionForHeight(renderHeight(ctx))
        return Intent(ctx, GameActivity::class.java)
            .putExtra(GameActivity.EXTRA_GAME_ROOT, app.appDir.parent)
            .putExtra(GameActivity.EXTRA_GAME_ID, entry.id)
            .putExtra(GameActivity.EXTRA_APP_BUNDLE, app.appDir.absolutePath)
            .putExtra(GameActivity.EXTRA_EXE_PATH, app.executable?.absolutePath ?: "")
            .putExtra(GameActivity.EXTRA_DATA_DIR, data.absolutePath)
            .putExtra(GameActivity.EXTRA_LOG_PATH, log.absolutePath)
            .putExtra(GameActivity.EXTRA_RENDER_WIDTH, w)
            .putExtra(GameActivity.EXTRA_RENDER_HEIGHT, h)
            .putExtra(GameActivity.EXTRA_VK_DRIVER_DIR, driver?.dir?.absolutePath ?: "")
            .putExtra(GameActivity.EXTRA_VK_DRIVER_LIB, driver?.libraryName ?: "")
            .putExtra(GameActivity.EXTRA_GPU_TURBO, LiveSettings.load(ctx).gpuTurbo)
            // What the game's own menu passes when it starts WINTERMUTE in its place.
            .apply { if (app !== found.main) putExtra(GameActivity.EXTRA_PROGRAM_ARGS, arrayOf("-skipintro")) }
            .putExtra(EXTRA_PART, part)
    }

    const val EXTRA_PART = "winter_part"

    private const val KEEP_LOGS = 8
    private val LOG_NAME = Regex("(winter|machlator)_\\d{8}_\\d{6}\\.log")  // "machlator_": versions before 0.4.4

    /** The log of the last start; older ones than the newest [KEEP_LOGS] are deleted. */
    fun lastLog(ctx: Context): File? {
        val logs = LogStorage.getLogsDir(ctx).listFiles { f -> f.isFile && LOG_NAME.matches(f.name) }.orEmpty().sortedByDescending { it.name.substringAfter('_') }
        logs.drop(KEEP_LOGS).forEach { it.delete() }
        return logs.firstOrNull()
    }

    /** The launcher's own fonts ("head", "body") are variable ones: the weight is an axis of the file. */
    fun font(ctx: Context, name: String, weight: Int): Typeface = runCatching {
        Typeface.Builder(ctx.assets, "ui/fonts/$name.ttf").setFontVariationSettings("'wght' $weight").setWeight(weight).build()
    }.getOrNull() ?: Typeface.create("sans-serif-condensed", if (weight >= 700) Typeface.BOLD else Typeface.NORMAL)

    /** The part a bundle is, by the folder Steam's download puts it in. */
    fun partOf(app: File): String = when {
        app.path.contains("/wintermute/", ignoreCase = true) -> "wm14"
        app.path.contains("/episode5/", ignoreCase = true) -> "wm5"
        else -> "survival"
    }

    fun partName(part: String?): String = when (part) {
        "wm14" -> "Wintermute 1–4"
        "wm5" -> "Wintermute 5"
        else -> tr("Survival", "Выживание")
    }
}
