package com.K1rAQu.Machlator

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * The one screen of "Зима" / "Winter". What is seen is a page of the app's own (assets/ui, no network); this class holds
 * the state it shows ([push]), does what it asks for ([act]) and passes the controller's buttons on.
 */
class WinterActivity : Activity() {
    private val experimental get() = packageName.endsWith(".experimental")
    private val modKeys by lazy {
        if (experimental) listOf("safe","scene","windows","camera","interiors") else listOf("safe","scene","windows")
    }
    private companion object {
        const val PICK_GAME = 1
        const val PICK_PARENT = 2
        const val PICK_DRIVER = 3
        const val SAVE_EXPORT = 4
        const val SAVE_IMPORT = 5
        const val ASK_NOTIFY = 6
        const val KEY_PARENT = "winter_parent"
    }

    private val main = Handler(Looper.getMainLooper())
    /** Files are read and written here, one job after another. */
    private val work = Executors.newSingleThreadExecutor { Thread(it, "winter-work") }
    private lateinit var root: FrameLayout
    private var web: WebView? = null
    private var ready = false

    // What the page shows and takes a look at the files to know; written on [work], read on the main thread.
    @Volatile private var found: Winter.Found? = null
    @Volatile private var entry: GameEntry? = null
    @Volatile private var away = ""
    @Volatile private var looked = false
    @Volatile private var shaders = 0 to 0
    @Volatile private var saves = 0
    @Volatile private var log: File? = null
    @Volatile private var drivers: List<DriverStore.Driver> = emptyList()
    @Volatile private var gpu = ""
    private var seeking = false
    /** A download has ended and its game is being read: the page stays where it is until that is done. */
    @Volatile private var settling = false
    private var prep: StorePrep? = null
    private var afterAccess: (() -> Unit)? = null
    private var wanted: List<Int> = emptyList()

    @Volatile private var snapshots: List<File> = emptyList()
    @Volatile private var preparingMods = false
    private val prefs get() = Winter.prefs(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Winter.load(this)
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        root = FrameLayout(this).apply { setBackgroundColor(getColor(android.R.color.transparent)) }
        setContentView(root)
        hideBars()
        look()
    }

    override fun onStart() {
        super.onStart()
        if (web == null) openPage()
        SteamStore.onChange = { post() }
        StoreJob.onChange = { post() }
        StoreJob.onProgress = { tick() }
        StoreJob.onLibraryChanged = { settling = true; main.post { look() } }
    }

    override fun onResume() {
        super.onResume()
        hideBars()
        starting = false
        web?.onResume()
        if (!Winter.gameRunning(this)) StoreJob.resumeAfterGame(this)
        // The system's page for the files permission has no answer of its own: coming back is the answer.
        afterAccess?.let { then -> afterAccess = null; if (Environment.isExternalStorageManager()) then() }
        look()
        // The game's process may still be on its way out: whether it runs is looked at again.
        main.postDelayed({ if (!isDestroyed) look() }, 1500L)
    }

    override fun onPause() {
        super.onPause()
        stopRepeat()
        web?.onPause()
    }

    override fun onStop() {
        super.onStop()
        // The page's process holds memory the game can use: it is opened again when the player is back.
        if (Winter.gameRunning(this)) closePage()
    }

    override fun onDestroy() {
        if (isFinishing) { SteamStore.onChange = null; StoreJob.onChange = null; StoreJob.onProgress = null; StoreJob.onLibraryChanged = null }
        main.removeCallbacksAndMessages(null)
        closePage()
        work.shutdown()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    private fun hideBars() {
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.let {
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            it.hide(WindowInsets.Type.systemBars())
        }
    }

    // ---------------------------------------------------------------- the page

    @SuppressLint("SetJavaScriptEnabled")
    private fun openPage() {
        val w = runCatching { WebView(this) }.getOrElse { e ->
            // Android's WebView is being updated or is switched off: nothing of the launcher can be shown.
            root.addView(android.widget.TextView(this).apply {
                text = tr("Android System WebView is not available: ", "Недоступен Android System WebView: ") + e.message
                setTextColor(-1); textSize = 18f; setPadding(80, 80, 80, 80)
            })
            return
        }
        w.setBackgroundColor(0)
        w.overScrollMode = WebView.OVER_SCROLL_NEVER
        w.isVerticalScrollBarEnabled = false
        w.isHorizontalScrollBarEnabled = false
        w.settings.apply {
            javaScriptEnabled = true
            blockNetworkLoads = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            textZoom = 100
            allowContentAccess = false
            allowFileAccess = false
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                // Its process was taken for memory: the page is opened anew, the launcher lives on.
                closePage()
                if (!isFinishing && !isDestroyed && window.decorView.isShown) openPage()
                return true
            }
        }
        w.addJavascriptInterface(Bridge(), "App")
        root.removeAllViews()
        root.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        web = w
        w.loadUrl("file:///android_asset/ui/index.html")
    }

    private fun closePage() {
        ready = false
        web?.let { root.removeView(it); it.destroy() }
        web = null
    }

    private inner class Bridge {
        @JavascriptInterface
        fun act(name: String, json: String) {
            val v = runCatching { JSONTokener(json).nextValue() }.getOrNull().takeIf { it != JSONObject.NULL }
            main.post { if (!isDestroyed) this@WinterActivity.act(name, v) }
        }
    }

    private fun js(code: String) { if (ready) web?.evaluateJavascript(code, null) }
    private fun event(name: String, v: Any) = js("ev(${JSONObject.quote(name)},${if (v is JSONObject) v else JSONObject.quote(v.toString())})")
    private fun toast(en: String, ru: String) = main.post { event("toast", tr(en, ru)) }
    private fun ask(act: String, title: String, text: String, yes: String) =
        event("ask", JSONObject().put("act", act).put("title", title).put("text", text).put("yes", yes))

    private var posted = false
    /** Any thread: the page gets the state as it is then; many changes at once make one message. */
    private fun post() = main.post {
        if (posted) return@post
        posted = true
        main.postDelayed({ posted = false; push() }, 40L)
    }

    private var lastTick = 0L
    private fun tick() {
        val now = SystemClock.uptimeMillis()
        if (now - lastTick < 500L) return
        lastTick = now
        post()
    }

    private fun push() {
        if (!ready || isDestroyed) return
        js("ui(${runCatching { state() }.getOrElse { StoreLog.i("MLR_STORE", "winter: $it"); return }})")
    }

    private fun shortPath(p: String): String = p.removePrefix(Environment.getExternalStorageDirectory().path).removePrefix("/storage").trim('/')

    private fun state(): JSONObject {
        val f = found
        val g = entry
        val running = Winter.gameRunning(this)
        val live = LiveSettings.load(this)
        val bounds = windowManager.maximumWindowMetrics.bounds
        val w = maxOf(bounds.width(), bounds.height())
        val h = minOf(bounds.width(), bounds.height())
        return JSONObject().apply {
            put("experimental", experimental)
            put("ver", packageManager.getPackageInfo(packageName, 0).versionName)
            put("lang", if (L10n.russian) "ru" else "en")
            put("hands", InputDevice.getDeviceIds().any { id ->
                InputDevice.getDevice(id)?.let { !it.isVirtual && it.supportsSource(InputDevice.SOURCE_GAMEPAD) } == true
            })
            put("running", running)
            put("seek", seeking)
            put("away", shortPath(away))
            put("game", if (f == null || g == null) JSONObject.NULL else JSONObject().apply {
                val okVer = f.main.version == Winter.VERSION
                val store = f.main.store
                val okStore = store.equals("Steam", true)
                val arm = f.main.arch.hasArm64
                put("path", shortPath(f.main.appDir.parent ?: ""))
                put("ver", f.main.version)
                put("store", store)
                put("arch", arm)
                put("okVer", okVer)
                put("okStore", okStore)
                put("ok", arm && ((okVer && okStore) || Winter.accepted(this@WinterActivity) == mark(f.main)))
                put("parts", JSONObject().put("survival", f.main.version).put("wm14", f.wm14?.version ?: JSONObject.NULL)
                    .put("wm5", f.wm5?.version ?: JSONObject.NULL))
            })
            put("gfx", JSONObject().put("res", Winter.renderHeight(this@WinterActivity)).put("up", live.spatialUpscaler).put("sharp", live.spatialSharpness)
                .put("aspect", live.aspectMode).put("fps", live.fpsLimit).put("turbo", live.gpuTurbo).put("heat", if (live.thermalGuard) 1 else 0).put("hud", live.hudMode.coerceIn(0, 2)))
            put("screen", JSONObject().put("w", w).put("h", h).put("ratio", ratio(w, h)))
            put("drivers", JSONArray(drivers.map { JSONObject().put("id", it.id).put("name", it.name).put("info", it.driverVersion.ifEmpty { it.description }) }))
            put("drv", Winter.driverId(this@WinterActivity).takeIf { id -> drivers.any { it.id == id } } ?: "")
            put("gpu", gpu)
            put("sh", JSONObject().put("total", shaders.first).put("ready", shaders.second))
            put("ctl", JSONObject().put("pad", live.padEnabled).put("gyro", live.gyro).put("buzz", live.rumble).put("battery", live.batterySaver))
            put("mods", JSONObject().apply {
                for (key in modKeys)
                    put(key,prefs.getBoolean("mods.$key",false))
                put("backups",JSONArray(snapshots.map { it.name }))
                put("busy",preparingMods)
            })
            put("saves", saves)
            put("log", log != null)
            put("licences", JSONArray(licences))
            put("steam", steam())
            put("prep", prep?.let { JSONObject().put("text", stageText(it)) }
                ?: if (settling) JSONObject().put("text", tr("Reading the game", "Читаем игру")) else JSONObject.NULL)
            put("job", StoreJob.find("steam", Winter.STEAM_APP.toString())?.let { job(it) } ?: JSONObject.NULL)
        }
    }

    private val licences: List<String> by lazy {
        assets.list("licenses").orEmpty().sortedWith(compareBy({ !it.startsWith("LICENSE") }, { !it.startsWith("THIRD") }, { it.lowercase() }))
    }

    private fun ratio(w: Int, h: Int): String {
        val r = w.toDouble() / h
        return listOf("16:9" to 16 / 9.0, "16:10" to 1.6, "4:3" to 4 / 3.0, "3:2" to 1.5, "20:9" to 20 / 9.0, "21:9" to 21 / 9.0, "19.5:9" to 19.5 / 9)
            .minByOrNull { abs(it.second - r) }!!.takeIf { abs(it.second - r) < 0.03 }?.first ?: "$w:$h"
    }

    private fun mark(b: MacBundle) = b.store + " " + b.version

    private var qrOf: String? = null
    private var qrRows = JSONArray()

    private fun steam(): JSONObject {
        val s = SteamStore
        val game = s.games.firstOrNull { it.appId == Winter.STEAM_APP }
        val url = s.qrUrl
        if (url != qrOf) {
            qrOf = url
            qrRows = JSONArray(url?.let { QrCode.encode(it) }?.map { row -> String(CharArray(row.size) { if (row[it]) '1' else '0' }) }.orEmpty())
        }
        val parent = parent()
        return JSONObject().put("auth", s.auth.name).put("busy", s.busyText).put("error", s.error ?: JSONObject.NULL)
            .put("qr", if (qrRows.length() > 0) qrRows else JSONObject.NULL).put("mailed", s.codeMailedTo).put("wrong", s.codeWasWrong)
            .put("loading", s.refreshing).put("parent", shortPath(parent.path)).put("free", Winter.freeBytes(parent))
            .put("there", game != null && StoreJob.destFor(this, "steam", Winter.STEAM_APP.toString(), parent, game.name, "The Long Dark").isDirectory)
            .put("sets", JSONArray().apply {
                if (game == null) return@apply
                val extra = s.addOnsOf(game).filter { it.second > 0 }
                val saved = s.choiceFor(this@WinterActivity, game).addOns.map { it.appId }
                val chosen = prefs.getBoolean("winter_chosen", false)
                val own = SteamDownload.depotsOf(game).first.sumOf { it.depot.bytes }
                put(JSONObject().put("id", game.appId).put("name", game.name).put("bytes", own).put("on", true))
                for ((a, bytes) in extra) put(JSONObject().put("id", a.appId).put("name", a.name).put("bytes", bytes).put("on", !chosen || a.appId in saved))
            })
    }

    private fun stageText(p: StorePrep): String = when (p.stage) {
        StorePrep.Stage.CONNECT -> tr("Connecting to Steam", "Соединяемся со Steam")
        StorePrep.Stage.FILE_LISTS -> tr("Reading the file lists", "Читаем списки файлов")
        StorePrep.Stage.EXISTING -> tr("Checking the files on the storage", "Проверяем файлы в папке") + if (p.total > 0) ": ${p.done * 100 / p.total} %" else ""
        else -> tr("Checking the space", "Проверяем место")
    }

    private fun job(j: StoreJob.Job): JSONObject {
        val ru = L10n.russian
        val note = when {
            j.state == StoreJob.State.PAUSED && j.waitWifi -> if (ru) "Ждём Wi-Fi." else "Waiting for Wi-Fi."
            j.state == StoreJob.State.PAUSED && j.afterGame -> if (ru) "Продолжится после игры." else "Continues after the game."
            j.state == StoreJob.State.PAUSED && j.retryAt != 0L -> if (ru) "Steam не отвечает, повторим позже." else "Steam does not answer, trying again later."
            j.state == StoreJob.State.RUNNING && j.note != null -> if (ru) "Steam не отвечает, повторяем." else "Steam does not answer, trying again."
            else -> ""
        }
        val wait = when {
            j.state == StoreJob.State.QUEUED || j.state == StoreJob.State.PREPARING -> tr("Reading the file lists", "Читаем списки файлов")
            j.phase == StoreDownload.PHASE_ADOPT -> tr("Checking the files: ", "Проверяем файлы: ") + "${j.checkDone} / ${j.checkTotal}"
            j.phase == StoreDownload.PHASE_VERIFY -> tr("Checking what is downloaded", "Проверяем скачанное")
            else -> ""
        }
        return JSONObject().put("state", j.state.name).put("done", j.done).put("total", j.total).put("speed", j.speed).put("note", note)
            .put("error", j.error ?: JSONObject.NULL).put("stopping", j.stopping || j.discarding).put("wait", wait)
    }

    // ---------------------------------------------------------------- looking at the files

    /** Reads everything the page shows that is on the storage, then shows it. */
    private fun look() {
        if (work.isShutdown) return
        work.execute {
            runCatching {
                val path = Winter.path(this)
                val f = if (path.isNotEmpty() && Environment.isExternalStorageManager()) Winter.current(this) else null
                val fromSteam = steamFolder()
                if (f == null && fromSteam != null) Winter.find(fromSteam)?.let { Winter.adopt(this, it); found = it } else found = f
                // A new download beside an old folder: the game is the downloaded one from then on.
                if (fromSteam != null && prefs.getBoolean(Winter.KEY_FROM_STEAM, false) && StoreJob.find("steam", Winter.STEAM_APP.toString()) == null) {
                    Winter.find(fromSteam)?.let { Winter.adopt(this, it); found = it; prefs.edit().remove(Winter.KEY_FROM_STEAM).apply() }
                }
                away = if (found == null && path.isNotEmpty()) path else ""
                entry = found?.let { GameLibrary.current }
                drivers = DriverStore.list(this)
                if (gpu.isEmpty()) gpu = gpuName()
                entry?.let { e ->
                    shaders = Winter.shaders(this, e.id, Winter.driverId(this).takeIf { id -> drivers.any { it.id == id } } ?: "")
                    saves = SaveArchive.collect(GameLibrary.savesDir(this, e.id)).size
                    snapshots = SaveArchive.backups(File(Winter.backupDir(this,e.id),"mods"))
                    log = Winter.lastLog(this)
                }
            }.onFailure { StoreLog.i("MLR_STORE", "winter: look: $it") }
            looked = true
            settling = false
            post()
        }
    }

    /** Where Steam's copy of the game is, when one was downloaded here. */
    private fun steamFolder(): File? = GameLibrary.load(this).firstOrNull { it.installedBy == "steam" && it.storeAppId == Winter.STEAM_APP.toString() }
        ?.let { File(it.installDir) }?.takeIf { it.isDirectory }

    private fun gpuName(): String = runCatching {
        val model = File("/sys/class/kgsl/kgsl-3d0/gpu_model").readText().trim()
        Regex("(\\d{3,4})").find(model)?.let { "Qualcomm Adreno ${it.value}" } ?: ""
    }.getOrDefault("")

    // ---------------------------------------------------------------- what the page asks for

    private fun act(name: String, v: Any?) {
        if (preparingMods && name !in listOf("ready","quit")) return
        when (name) {
            "mod" -> if (v is String && v in modKeys && idle()) {
                val key = "mods.$v"
                val enabled = !prefs.getBoolean(key,false)
                prefs.edit().putBoolean(key,enabled).apply {
                    if (enabled && v == "interiors") remove("mods.camera")
                    if (enabled && v == "camera") remove("mods.interiors")
                }.apply()
                push()
            }
            "restoreMod" -> if (idle()) {
                val archive = snapshots.firstOrNull { it.name == v } ?: return
                work.execute {
                    runCatching {
                        val m = archive.inputStream().use { SaveArchive.unpack(it,staging()) }
                        check(m.bundleId == entry?.id)
                        main.post {
                            ask("import2",tr("Restore backup?", "Восстановить копию?"),
                                m.created.replace('T',' ') + tr(". Current saves will be backed up.", ". Текущие сохранения останутся в резерве."),
                                tr("Restore","Восстановить"))
                        }
                    }.onFailure {
                        SaveArchive.deleteTree(staging())
                        toast("Cannot read backup", "Ошибка чтения копии")
                    }
                }
            }
            "ready" -> { ready = true; if (looked) push() }
            "quit" -> finishAndRemoveTask()
            "lang" -> { L10n.set(this, v as String); push() }
            "play" -> play(v as String)
            "folder" -> withAccess { pickFolder(PICK_GAME) }
            "anyway" -> found?.let { Winter.accept(this, mark(it.main)); push() }
            // ---- Steam
            "qr" -> SteamStore.signInWithQr(this)
            "signstop" -> if (SteamStore.auth != SteamStore.Auth.SIGNED_IN) SteamStore.cancelSignIn()
            "password" -> (v as JSONObject).let { SteamStore.signInWithPassword(this, it.getString("name"), it.getString("pass")) }
            "code" -> SteamStore.submitCode(v as String)
            "library" -> if (v == true || SteamStore.games.none { it.appId == Winter.STEAM_APP }) SteamStore.refresh(this)
            "signout" -> SteamStore.signOut(this)
            "parent" -> withAccess { pickFolder(PICK_PARENT) }
            "download" -> { wanted = (v as JSONArray).let { a -> List(a.length()) { a.getInt(it) } }; withAccess { download(false) } }
            "metered" -> if (v == true) { StoreNet.setAllowMobile(this, true); download(false) } else download(true)
            "stop" -> {
                prep?.let { it.cancel(); prep = null }
                StoreJob.find("steam", Winter.STEAM_APP.toString())?.let { StoreJob.cancel(this, it) }
                prefs.edit().remove(Winter.KEY_FROM_STEAM).apply()
                push()
            }
            "pause" -> StoreJob.find("steam", Winter.STEAM_APP.toString())?.let { it.pauseNote = null; StoreJob.pause(this, it) }
            "resume" -> StoreJob.find("steam", Winter.STEAM_APP.toString())?.let { StoreJob.resume(this, it) }
            // ---- settings
            "gfx" -> (v as JSONObject).let { gfx(it.getString("name"), it.getInt("value")) }
            "toggle" -> LiveSettings.load(this).let { s ->
                when (v) {
                    "pad" -> s.padEnabled = !s.padEnabled
                    "gyro" -> s.gyro = !s.gyro
                    "battery" -> s.batterySaver = !s.batterySaver
                    "buzz" -> s.rumble = !s.rumble
                }
                s.save(this)
                push()
            }
            "driver" -> { setDriver(v as String); push(); look() }
            "adddriver" -> open(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")), PICK_DRIVER)
            "deldriver" -> work.execute {
                DriverStore.delete(this, v as String)
                if (Winter.driverId(this) == v) setDriver("")
                look()
            }
            "clear" -> entry?.let { e ->
                if (idle()) work.execute { Winter.clearShaders(this, e.id); toast("The shaders are cleared", "Шейдеры очищены"); look() }
            }
            // ---- saves, log, licences
            "export" -> open(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE, SaveArchive.defaultName("The Long Dark")), SAVE_EXPORT)
            "import" -> if (idle()) open(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), SAVE_IMPORT)
            "import2" -> work.execute { if (v == true) applySaves() else SaveArchive.deleteTree(staging()) }
            "access" -> if (v == true) openAccess() else afterAccess = null
            "log" -> shareLog()
            "licence" -> work.execute {
                val text = runCatching { assets.open("licenses/$v").bufferedReader().use { it.readText() } }.getOrDefault("")
                main.post { event("licence", text) }
            }
            "keyboard" -> (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).let { ime ->
                val w = web ?: return
                if (v == true) { w.requestFocus(); ime.showSoftInput(w, 0) } else ime.hideSoftInputFromWindow(w.windowToken, 0)
            }
        }
    }

    private fun idle(): Boolean {
        if (!Winter.gameRunning(this)) return true
        toast("Close the game first", "Сначала закройте игру")
        return false
    }

    private fun setDriver(id: String) = LogStorage.gamePrefs(this).edit().putString(LogStorage.KEY_VK_DRIVER, id).apply()

    private fun gfx(name: String, value: Int) {
        if (name == "res") { LogStorage.gamePrefs(this).edit().putInt(LogStorage.KEY_RENDER_HEIGHT, value).apply(); return }
        val s = LiveSettings.load(this)
        when (name) {
            "up" -> s.spatialUpscaler = value
            "sharp" -> s.spatialSharpness = value
            "aspect" -> s.aspectMode = value
            "fps" -> s.fpsLimit = value
            "turbo" -> s.gpuTurbo = value
            "heat" -> s.thermalGuard = value != 0
            "hud" -> s.hudMode = value
        }
        s.save(this)
    }

    private var starting = false  // a start is on its way: a second press does nothing

    private fun play(part: String) {
        if (Winter.gameRunning(this)) {
            startActivity(Intent(this, GameActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            return
        }
        val f = found ?: return
        val e = entry ?: return
        if (starting) return
        if (!f.main.appDir.isDirectory) { look(); return }
        val launch = Winter.startIntent(this, e, f, part)
        val cabins = experimental && prefs.getBoolean("mods.interiors",false)
        val mask = (if (prefs.getBoolean("mods.scene",false)) 1 else 0) or
            (if (prefs.getBoolean("mods.windows",false)) 2 else 0) or
            (if (cabins) 8 else if (experimental && prefs.getBoolean("mods.camera",false)) 4 else 0)
        if (mask == 0 || part != "survival" || prefs.getBoolean("mods.safe",false)) {
            beginGame(launch)
            return
        }
        val info = archiveInfo()
        preparingMods = true
        push()
        toast("Backing up saves before loading mods…","Копирование сохранений перед запуском модов…")
        work.execute {
            val failure = runCatching {
                val dir = File(Winter.backupDir(this,e.id),"mods")
                val backup = SaveArchive.backup(GameLibrary.savesDir(this,e.id),dir,info)
                if (cabins) {
                    val session = SaveArchive.cabinSession(GameLibrary.dataDir(this,e.id),backup,e.id)
                    launch.putExtra(GameActivity.EXTRA_DATA_DIR,session.absolutePath)
                }
                snapshots = SaveArchive.backups(dir)
            }.exceptionOrNull()
            main.post {
                preparingMods = false
                if (!isDestroyed && !isFinishing) {
                    push()
                    if (failure != null) toast("Backup failed. Launch cancelled.","Ошибка копирования. Запуск отменён.")
                    else if (entry?.id == e.id && hasWindowFocus() && idle()) {
                        // One Survival launch only, even if a driver crashes during the test.
                        if ((mask and 4) != 0) prefs.edit().remove("mods.camera").apply()
                        if (cabins) prefs.edit().remove("mods.interiors").apply()
                        beginGame(launch.putExtra("winter.mods",mask))
                    }
                }
            }
        }
    }

    private fun beginGame(launch: Intent) {
        starting = true
        StoreJob.pauseForGame(this)
        startActivity(launch)
        @Suppress("DEPRECATION")  // acts on the start just made, on every Android version
        overridePendingTransition(0, 0)
    }

    // ---------------------------------------------------------------- folders, access, pickers

    /** Runs [then] once the app may read the player's folders; asks for that first. */
    private fun withAccess(then: () -> Unit) {
        if (Environment.isExternalStorageManager()) return then()
        afterAccess = then
        ask("access", tr("Access to files", "Доступ к файлам"), tr("Turn it on for Winter in the settings.", "Включите его для Winter в настройках."),
            tr("Open settings", "Открыть настройки"))
    }

    private fun openAccess() {
        val own = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
        runCatching { startActivity(own) }.onFailure { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
    }

    private fun open(i: Intent, code: Int) {
        @Suppress("DEPRECATION")
        runCatching { startActivityForResult(i, code) }.onFailure { toast("The system has no file picker", "В системе нет выбора файлов") }
    }

    private fun pickFolder(code: Int) {
        val at = if (code == PICK_GAME) File(Winter.path(this).ifEmpty { Environment.getExternalStorageDirectory().path }) else parent()
        val id = shortPath(at.path).takeIf { it.isNotEmpty() && at.path.startsWith(Environment.getExternalStorageDirectory().path) }
        open(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            if (id != null) putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$id"))
        }, code)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            PICK_GAME, PICK_PARENT -> {
                val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return
                val path = StorageVolumes.resolve(this, docId, folder = true).path
                when {
                    path == null -> toast("This folder cannot be read", "Эту папку нельзя прочитать")
                    requestCode == PICK_PARENT -> { prefs.edit().putString(KEY_PARENT, path).apply(); post() }
                    else -> seek(File(path))
                }
            }
            PICK_DRIVER -> work.execute {
                val name = runCatching { contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: "driver.zip"
                runCatching { DriverStore.install(this, uri, name) }
                    .onSuccess { setDriver(it.id); toast("The driver is added", "Драйвер добавлен") }
                    .onFailure { e -> toast("Not a driver: ${e.message}", "Это не драйвер: ${e.message}") }
                look()
            }
            SAVE_EXPORT -> work.execute {
                runCatching {
                    (runCatching { contentResolver.openOutputStream(uri, "wt") }.getOrNull() ?: contentResolver.openOutputStream(uri))!!
                        .use { SaveArchive.export(home(), it, archiveInfo()) }
                }.onSuccess { toast("The saves are exported", "Сохранения выгружены") }
                    .onFailure { e -> toast("Not exported: ${e.message}", "Не выгружено: ${e.message}") }
            }
            SAVE_IMPORT -> work.execute {
                runCatching { contentResolver.openInputStream(uri)!!.use { SaveArchive.unpack(it, staging()) } }
                    .onSuccess { m ->
                        val other = entry?.id != m.bundleId
                        main.post {
                            ask("import2", tr("Import the saves?", "Загрузить сохранения?"),
                                (if (other) "${m.gameTitle}. " else "") + m.created.replace('T', ' ').take(16) + ". " +
                                    tr("The current ones are kept in a backup.", "Текущие останутся в резерве."), tr("Import", "Загрузить"))
                        }
                    }
                    .onFailure { e -> SaveArchive.deleteTree(staging()); toast("Not imported: ${e.message}", "Не загружено: ${e.message}") }
            }
        }
    }

    private fun seek(folder: File) {
        seeking = true
        push()
        work.execute {
            val f = runCatching { Winter.find(folder) }.getOrNull()
            if (f != null) { Winter.adopt(this, f); found = f }
            main.post {
                seeking = false
                if (f == null) toast("The Long Dark for Mac is not in this folder", "В этой папке нет The Long Dark для Mac")
                look()
            }
        }
    }

    // ---------------------------------------------------------------- the download

    private fun parent(): File = prefs.getString(KEY_PARENT, null)?.let { File(it) }
        ?: StoreJob.installedParent(this, "steam", Winter.STEAM_APP.toString())
        ?: File(Environment.getExternalStorageDirectory(), if (experimental) "Games/Winter Experimental" else "Games")

    /** Prepares the download of [wanted] and starts it. [waitWifi]: the network here is metered, it waits for another. */
    private fun download(waitWifi: Boolean, pinned: Boolean = true) {
        val game = SteamStore.games.firstOrNull { it.appId == Winter.STEAM_APP } ?: return
        if (prep != null || StoreJob.find("steam", game.appId.toString()) != null) return
        if (!waitWifi && StoreNet.blocked(this)) { event("metered", ""); return }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), ASK_NOTIFY)
        val extra = SteamStore.addOnsOf(game).map { it.first }.filter { it.appId in wanted }
        SteamStore.saveChoice(this, game, SteamDownload.Choice(extra))
        prefs.edit().putBoolean("winter_chosen", true).putBoolean(Winter.KEY_FROM_STEAM, true).putBoolean(Winter.KEY_PINS_OFF, !pinned).apply()
        Winter.usePins(pinned)
        val parent = parent()
        if (waitWifi) {
            StoreJob.enqueueWaiting(this, "steam", game.appId.toString(), game.name,
                StoreJob.destFor(this, "steam", game.appId.toString(), parent, game.name, "The Long Dark"))
            return
        }
        val p = StorePrep { StoreLog.i("MLR_STEAM", it) }
        p.onChange = { tick() }
        prep = p
        push()
        SteamStore.prepare(this, game, parent, p) { done, why ->
            main.post {
                if (prep !== p) return@post
                prep = null
                when {
                    done == null && pinned && why?.contains("manifest", true) == true -> {
                        // Steam no longer gives the list of 2.61's files: the version it has now.
                        StoreLog.i("MLR_STEAM", "winter: the file lists of ${Winter.VERSION} are not given ($why): the current version")
                        download(false, pinned = false)
                    }
                    done == null -> toast(why ?: "?", why ?: "?")
                    done.free < done.room -> toast("Not enough space: ${gb(done.room)} GB needed", "Не хватает места: нужно ${gb(done.room)} ГБ")
                    else -> SteamStore.start(this, done)
                }
                push()
            }
        }
    }

    private fun gb(b: Long) = String.format(java.util.Locale.US, "%.1f", b / 1e9).let { if (L10n.russian) it.replace('.', ',') else it }

    // ---------------------------------------------------------------- saves and the log

    private fun home() = GameLibrary.savesDir(this, entry!!.id)
    private fun staging() = File(GameLibrary.dataDir(this, entry!!.id), "saves_import")
    private fun archiveInfo() = entry!!.let { SaveArchive.Info(it.id, it.name, it.version, packageManager.getPackageInfo(packageName, 0).versionName ?: "?") }

    private fun applySaves() {
        if (!idle()) return SaveArchive.deleteTree(staging())
        runCatching {
            SaveArchive.backup(home(), Winter.backupDir(this, entry!!.id), archiveInfo())
            SaveArchive.replaceSaves(home(), staging())
        }.onSuccess { toast("The saves are imported", "Сохранения загружены") }
            .onFailure { e -> toast("Not imported: ${e.message}", "Не загружено: ${e.message}") }
        SavesDocumentsProvider.notifyRoots(this)
        look()
    }

    private fun shareLog() {
        val f = log ?: return
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, LogFileProvider.uriForLogFile(this, f))
            .putExtra(Intent.EXTRA_SUBJECT, f.name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(Intent.createChooser(send, f.name)) }
    }

    // ---------------------------------------------------------------- the controller

    private fun press(b: String) = js("pad('$b')")

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val b = when (e.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_START -> "a"
            KeyEvent.KEYCODE_BUTTON_B -> "b"
            KeyEvent.KEYCODE_BUTTON_X -> "x"
            KeyEvent.KEYCODE_BUTTON_Y -> "y"
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            else -> null
        }
        // A keyboard's arrows are the page's own (a text field moves its cursor with them).
        if (b == null || !PhysicalGamepad.isController(e.device)) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_DOWN && (e.repeatCount == 0 || e.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT)) press(b)
        return true
    }

    private var held: String? = null
    private val repeat = object : Runnable {
        override fun run() {
            val b = held ?: return
            press(b)
            main.postDelayed(this, 130L)
        }
    }

    private fun stopRepeat() {
        held = null
        main.removeCallbacks(repeat)
    }

    /** The left stick and a d-pad that comes as an axis choose like the d-pad's buttons, again and again while held. */
    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean {
        if ((e.source and InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK || e.actionMasked != MotionEvent.ACTION_MOVE) return super.dispatchGenericMotionEvent(e)
        fun far(a: Float, b: Float) = if (abs(a) > abs(b)) a else b
        val x = far(e.getAxisValue(MotionEvent.AXIS_X), e.getAxisValue(MotionEvent.AXIS_HAT_X))
        val y = far(e.getAxisValue(MotionEvent.AXIS_Y), e.getAxisValue(MotionEvent.AXIS_HAT_Y))
        val limit = if (held == null) 0.6f else 0.4f
        val b = when {
            maxOf(abs(x), abs(y)) < limit -> null
            abs(x) > abs(y) -> if (x < 0) "left" else "right"
            else -> if (y < 0) "up" else "down"
        }
        if (b != held) {
            stopRepeat()
            held = b
            if (b != null) { press(b); main.postDelayed(repeat, 420L) }
        }
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = if (ready) js("goBack()") else finishAndRemoveTask()
}
