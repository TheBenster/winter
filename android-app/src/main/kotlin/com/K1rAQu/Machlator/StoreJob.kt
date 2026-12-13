package com.K1rAQu.Machlator

import android.content.Context
import java.io.File

/**
 * The download of the game. (The list may hold several; they go one after another, each can be paused, continued or
 * removed on its own.) It outlives the screen that shows it.
 *
 * What is kept on disk (files/store/download.tsv, a line for each download, and each one's journal in
 * files/store/<store>_<id>/) is enough to continue after the app was closed or killed: the downloads come back
 * paused, and "continue" has the store read the game's file lists again, after which the journal - or, where it is
 * missing or of an older version of this app, a look at the files themselves - says what is already there.
 */
object StoreJob {
    enum class State { QUEUED, PREPARING, RUNNING, PAUSED, FAILED }

    class Job(val store: String, val id: String, val name: String, val dest: String) {
        @Volatile var state = State.PAUSED; internal set
        @Volatile var done = 0L; internal set
        @Volatile var total = 0L; internal set
        @Volatile var phase = StoreDownload.PHASE_DOWNLOAD; internal set
        @Volatile var error: String? = null; internal set
        @Volatile var speed = 0L; internal set  // bytes a second, over the last second
        @Volatile internal var stop = false
        /** The player cancelled it while it was at work: removed (with what it downloaded) as soon as its worker ends. */
        @Volatile var discarding = false; internal set
        /** A pause was asked and the worker has not ended yet. */
        val stopping: Boolean get() = stop && (state == State.RUNNING || state == State.PREPARING)
        /** Why a paused download was paused, when it was not the player who did it (the system's limit, a game started). */
        @Volatile var pauseNote: String? = null; internal set
        /** Paused because a game was started: continued when the player is back in the launcher. */
        @Volatile internal var afterGame = false
        /** What paused it passed (Wi-Fi is back, the game ended) before its worker had ended: it goes on as soon as that ends. */
        @Volatile internal var resumeOnEnd = false
        /** Waits for a network that is not mobile or metered ([StoreNet]): continued by itself when one is there. */
        @Volatile var waitWifi = false; internal set
        /** Paused after the servers did not answer for a long time: continued by itself at this time (System.currentTimeMillis). */
        @Volatile var retryAt = 0L; internal set
        /** While it runs: why no data comes, in words for the player (servers not answering); null when data comes. */
        @Volatile var note: String? = null; internal set
        /** While what the folder held before is looked at: files looked at, files to look at. */
        @Volatile var checkDone = 0L; internal set
        @Volatile var checkTotal = 0L; internal set
        // What the store prepared for this download; gone after a restart of the app, then asked for again.
        internal var plan: StoreDownload.Plan? = null
        internal var source: StoreDownload.Source? = null
        /** While the store reads the file lists again (PREPARING): what a pause or a cancel stops that reading with. */
        @Volatile internal var prep: StorePrep? = null
        val share: Float get() = if (total > 0) (done.toDouble() / total).coerceIn(0.0, 1.0).toFloat() else 0f
    }

    /** Reads a game's file lists again for a download that was kept: gives (plan, source) or the reason it cannot. */
    fun interface Preparer {
        fun prepare(ctx: Context, job: Job, done: (StoreDownload.Plan?, StoreDownload.Source?, String?) -> Unit)
    }

    @Volatile var jobs: List<Job> = emptyList(); private set

    /** The folders of cancelled downloads whose files are being deleted: gigabytes take a while. */
    @Volatile private var emptied: List<String> = emptyList()

    /** Called on any thread: [onChange] when the set of downloads or a state changed, [onProgress] when only numbers did. */
    @Volatile var onChange: (() -> Unit)? = null
    @Volatile var onProgress: (() -> Unit)? = null
    @Volatile var onLibraryChanged: (() -> Unit)? = null

    private val preparers = HashMap<String, Preparer>()
    private var loaded = false

    const val THREADS = 8

    private fun log(line: String) { StoreLog.i("MLR_STORE", line) }
    private fun dir(ctx: Context) = File(ctx.filesDir, "store").apply { mkdirs() }
    private fun descriptor(ctx: Context) = File(dir(ctx), "download.tsv")
    fun journalDir(ctx: Context, store: String, id: String) = File(dir(ctx), "${store}_$id")
    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    fun find(store: String, id: String): Job? = jobs.firstOrNull { it.store == store && it.id == id }
    val active: Job? get() = jobs.firstOrNull { it.state == State.RUNNING || it.state == State.PREPARING }

    fun register(store: String, preparer: Preparer) { synchronized(preparers) { preparers[store] = preparer } }

    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        StoreLog.init(ctx)
        StoreNet.watch(ctx.applicationContext)
        val list = ArrayList<Job>()
        fun add(store: String, id: String, name: String, dest: String, total: Long, done: Long) {
            if (id.isEmpty() || dest.isEmpty() || list.any { it.store == store && it.id == id }) return
            list += Job(store, id, name, dest).also { it.total = total; it.done = done.coerceAtMost(total) }
        }
        runCatching {
            val f = descriptor(ctx)
            if (f.isFile) for (line in f.readLines()) {
                val p = line.split('\t')
                if (p.size >= 4) add(p[0], p[1], p[2], p[3], p.getOrNull(4)?.toLongOrNull() ?: 0L, p.getOrNull(5)?.toLongOrNull() ?: 0L)
            }
        }.onFailure { log("downloads: $it") }
        // A record whose folder holds an installed game is of a download that has ended: it is dropped, the game is not touched.
        val installed = installedAppDirs(ctx)
        // One whose journal has no "done" is under way: an installed game being repaired or getting its add-ons.
        fun unfinished(j: Job) = runCatching {
            File(journalDir(ctx, j.store, j.id), "journal.txt").let { it.isFile && it.readLines().lastOrNull() != "done" }
        }.getOrDefault(false)
        val stale = list.filter { StoreDownload.holdsInstalled(it.dest, installed) && !unfinished(it) }
        for (j in stale) {
            log("downloads: the record of ${j.store} ${j.id} is dropped, its folder holds an installed game: ${j.dest}")
            journalDir(ctx, j.store, j.id).deleteRecursively()
        }
        list.removeAll(stale)
        jobs = list
        if (list.isNotEmpty() || stale.isNotEmpty()) save(ctx)
        if (list.isNotEmpty()) log("downloads kept from before: ${list.joinToString { "${it.store} ${it.id}" }}")
    }

    /** Under the lock: the screens and the download's thread write the same file. */
    @Synchronized
    private fun save(ctx: Context) {
        runCatching {
            val f = descriptor(ctx)
            val all = jobs
            if (all.isEmpty()) { f.delete(); return }
            val tmp = File(f.path + ".tmp")
            tmp.writeText(all.joinToString("") { "${it.store}\t${it.id}\t${clean(it.name)}\t${it.dest}\t${it.total}\t${it.done}\n" })
            tmp.renameTo(f)
        }
    }

    /** Adds a download the store has just prepared (or takes the kept one of the same game) and lets it take its turn. */
    fun enqueue(ctx: Context, store: String, id: String, plan: StoreDownload.Plan, source: StoreDownload.Source, remaining: Long) {
        val app = ctx.applicationContext
        synchronized(this) {
            val old = find(store, id)
            if (old != null && (old.state == State.RUNNING || old.state == State.PREPARING)) return
            val job = if (old != null && old.dest == plan.dest.absolutePath) old else Job(store, id, plan.name, plan.dest.absolutePath)
            job.plan = plan; job.source = source
            job.total = plan.bytes; job.done = plan.bytes - remaining
            job.error = null; job.stop = false
            job.state = State.QUEUED
            jobs = jobs.filter { it !== old } + job
            save(app)
            markDest(app, job)
        }
        onChange?.invoke()
        pump(app)
        DownloadService.sync(app)
    }

    /**
     * A download asked for while it may not use the network ("wait for Wi-Fi"): kept with no plan yet; when it may go,
     * the store prepares it like a continued download (file lists, room) and it runs.
     */
    fun enqueueWaiting(ctx: Context, store: String, id: String, name: String, dest: File) {
        val app = ctx.applicationContext
        synchronized(this) {
            if (find(store, id) != null) return
            jobs = jobs + Job(store, id, name, dest.absolutePath).also { it.state = State.QUEUED }
            save(app)
        }
        log("download: $store $id ($name) queued to wait for Wi-Fi")
        onChange?.invoke()
        pump(app)
        DownloadService.sync(app)
    }

    /** Puts a paused or stopped download back in the line. */
    fun resume(ctx: Context, job: Job) {
        synchronized(this) {
            if (job.state != State.PAUSED && job.state != State.FAILED) return
            job.error = null; job.stop = false; job.resumeOnEnd = false; job.pauseNote = null; job.afterGame = false; job.waitWifi = false; job.retryAt = 0L
            // What the store prepared before the pause may hold a connection that is gone: it is asked for again.
            job.plan = null; job.source = null
            job.state = State.QUEUED
        }
        onChange?.invoke()
        pump(ctx.applicationContext)
        DownloadService.sync(ctx.applicationContext)
    }

    /**
     * What paused the download has passed: it goes on, at once or - its worker has not ended yet (a chunk under way may
     * take a minute) - when that worker ends.
     */
    private fun resumeWhenStopped(ctx: Context, job: Job) {
        synchronized(this) {
            if (job.stopping && !job.discarding) { job.resumeOnEnd = true; return }
        }
        if (job.state == State.PAUSED) resume(ctx, job)
    }

    fun phaseOf(s: State) = DownloadControl.Phase.valueOf(s.name)

    /**
     * The cross on a card: a download that is not at work is removed now with what it downloaded; one at work is
     * stopped and removed when its worker ends (the card says "Cancelling…" until then).
     */
    fun cancel(ctx: Context, job: Job) {
        val app = ctx.applicationContext
        val now: Boolean
        synchronized(this) {
            when (DownloadControl.cross(phaseOf(job.state), job.discarding)) {
                DownloadControl.Cross.NONE -> return
                DownloadControl.Cross.DISCARD_NOW -> now = true
                DownloadControl.Cross.STOP_THEN_DISCARD -> { job.discarding = true; job.stop = true; now = false }
            }
        }
        job.prep?.cancel()  // a download whose file lists are being read: that reading ends at its next step
        log("download: ${job.store} ${job.id}: cancel asked (${job.state}${if (now) ", removed now" else ", removed when its worker ends"})")
        if (now) discard(app, job, deleteFiles = true) else onChange?.invoke()
    }

    fun pause(ctx: Context, job: Job) {
        log("download: ${job.store} ${job.id}: pause asked (${job.state})")
        synchronized(this) {
            job.resumeOnEnd = false
            if (job.pauseNote == null) { job.waitWifi = false; job.retryAt = 0L }  // the player's own pause
            when (job.state) {
                State.RUNNING, State.PREPARING -> { job.stop = true; job.prep?.cancel() }  // the worker ends it as PAUSED
                State.QUEUED -> job.state = State.PAUSED
                // The player pauses one that waits to go on by itself (for Wi-Fi, for the servers): it no longer does.
                State.PAUSED -> if (job.waitWifi || job.retryAt != 0L) { job.waitWifi = false; job.retryAt = 0L; job.pauseNote = null } else return
                else -> return
            }
        }
        onChange?.invoke()
    }

    /** Pauses everything that is at work or waits, with [why] shown beside each (the system's doing, not the player's). */
    fun pauseAll(ctx: Context, why: String?) {
        for (j in jobs) if (j.state == State.RUNNING || j.state == State.PREPARING || j.state == State.QUEUED) {
            j.pauseNote = why
            pause(ctx, j)
        }
    }

    /**
     * A game is about to start: the downloads make way for it (the network, the disk and the memory are the game's),
     * and are marked to go on when the player is back in the launcher.
     */
    fun pauseForGame(ctx: Context) {
        for (j in jobs) if (j.state == State.RUNNING || j.state == State.PREPARING || j.state == State.QUEUED) {
            j.afterGame = true
            j.pauseNote = tr("Paused while a game runs; continues when you are back in the launcher.", "На паузе, пока запущена игра; продолжится, когда вернётесь в лаунчер.")
            pause(ctx, j)
        }
    }

    /** The player is back in the launcher and no game runs: what [pauseForGame] paused goes on. */
    fun resumeAfterGame(ctx: Context) {
        for (j in jobs) if (j.afterGame) resumeWhenStopped(ctx, j)
    }

    private fun installedAppDirs(ctx: Context): List<String> = runCatching { GameLibrary.load(ctx).map { it.appDir } }.getOrDefault(emptyList())

    /** Whether the folder of [job] holds a game of the library: then removing the download never deletes files. */
    fun holdsInstalledGame(ctx: Context, job: Job): Boolean = StoreDownload.holdsInstalled(job.dest, installedAppDirs(ctx))

    /**
     * Forgets a download that is not at work. [deleteFiles]: also removes what was downloaded (the download's own
     * folder) - never when that folder holds a game of the library: an installed game is removed only from Games.
     */
    fun discard(ctx: Context, job: Job, deleteFiles: Boolean) {
        val app = ctx.applicationContext
        val delete = deleteFiles && !holdsInstalledGame(app, job)
        if (deleteFiles && !delete) log("download: the files of ${job.dest} are kept, the folder holds an installed game")
        synchronized(this) {
            if (job.state == State.RUNNING || job.state == State.PREPARING) return
            jobs = jobs.filter { it !== job }
            save(app)
        }
        // After a restart of the app the store's list is not loaded: the copy of it in the journal's folder is read.
        val kept = if (delete && job.plan == null) readPlanList(app, job) else null
        val which = if (delete) DownloadControl.filesToDelete(job.plan?.files?.map { it.path } ?: kept?.first, destCreated(app, job)) else emptyList()
        val folders = job.plan?.folders ?: kept?.second.orEmpty()
        if (delete && which != null && which.isEmpty() && job.done > 0 && File(job.dest).exists()) {
            log("download: ${job.dest} was there before the download and what the download put there is not known: nothing deleted")
        }
        journalDir(app, job.store, job.id).deleteRecursively()
        job.discarding = false
        if (delete) synchronized(this) { emptied = emptied + job.dest }
        onChange?.invoke()
        if (delete) Thread({
            try {
                val dest = File(job.dest)
                if (which == null) {
                    dest.deleteRecursively()  // the folder is the download's own: everything in it goes
                    log("download: removed ${job.dest}")
                } else {
                    val n = which.count { File(dest, it).delete() }
                    // Folders the download made that are now empty, deepest first; then the folder itself if empty.
                    for (d in folders.sortedByDescending { it.count { c -> c == '/' } }) File(dest, d).delete()
                    dest.list()?.let { if (it.isEmpty()) dest.delete() }
                    log("download: removed $n downloaded files of ${job.dest}; nothing else in the folder was touched")
                }
            } catch (e: Throwable) {
                log("download: removing the files of ${job.dest}: $e")
            } finally {
                synchronized(this) { emptied = emptied - job.dest }
                onChange?.invoke()
                pump(app)  // a download of the same folder waited for this
                DownloadService.sync(app)
            }
        }, "mlr-store-discard").start()
        pump(app)
    }

    /** What a download waiting for Wi-Fi shows. */
    fun waitWifiNote(): String = tr("Waiting for Wi‑Fi: downloading over a mobile or metered network is off.",
        "Ждёт Wi‑Fi: загрузка через мобильную или лимитную сеть выключена.")

    /**
     * The network changed ([StoreNet] calls this on its own thread): on a mobile or metered network with that not
     * allowed, what runs or waits its turn is paused to wait for Wi-Fi; on another network what waited goes on.
     */
    fun networkChanged(ctx: Context) {
        val app = ctx.applicationContext
        val blocked = StoreNet.blocked(app)
        val online = StoreNet.metered(app) != null
        if (blocked) {
            for (j in jobs) if (j.state == State.RUNNING || j.state == State.PREPARING || j.state == State.QUEUED) {
                log("network: ${j.store} ${j.id} paused to wait for Wi-Fi (mobile or metered network, not allowed)")
                j.waitWifi = true
                j.pauseNote = waitWifiNote()
                pause(app, j)
            }
        } else if (online) {
            for (j in jobs) if (j.waitWifi && (j.state == State.PAUSED || j.stopping)) {
                log("network: ${j.store} ${j.id} continues (a network that may be used is there)")
                resumeWhenStopped(app, j)
            }
        }
        onChange?.invoke()
    }

    /** The servers did not answer for a long time: the download rests and goes on by itself later. */
    private fun scheduleRetry(app: Context, job: Job) {
        job.retryAt = System.currentTimeMillis() + RETRY_AFTER_OUTAGE_MS
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (job.state == State.PAUSED && job.retryAt != 0L && jobs.any { it === job }) {
                log("download: ${job.store} ${job.id}: trying the servers again")
                resume(app, job)
            }
        }, RETRY_AFTER_OUTAGE_MS)
    }

    private const val RETRY_AFTER_OUTAGE_MS = 10L * 60 * 1000

    private fun driveAway(): String = tr("The drive this game is downloaded to is not connected. Connect it and continue: what is downloaded stays.",
        "Накопитель, на который скачивается игра, не подключён. Подключите его и продолжите: скачанное останется.")

    /** A download's error in a few words for its card; the whole text is in the store log. */
    private fun shortError(e: Throwable): String {
        val m = e.message ?: e.toString()
        return when {
            m.contains(StoragePaths.NOT_CONNECTED) -> driveAway()
            m.contains("not enough room") || m.contains("ENOSPC") || m.contains("No space left") -> tr("Not enough free space on the storage.", "Не хватает свободного места в памяти.")
            e is OutOfMemoryError -> tr("The launcher ran out of memory. Close other apps and continue: what is downloaded stays.",
                "Лаунчеру не хватило памяти. Закройте другие приложения и продолжите: скачанное останется.")
            m.contains("could not be written") -> tr("The game's folder could not be written to.", "Не удалось записать в папку игры.")
            m.contains("refuse") -> tr("Steam's servers refuse part of the game's files, also after asking for them again. Try later or sign in again.",
                "Серверы Steam отказывают в части файлов игры, даже после повторного запроса. Попробуйте позже или войдите заново.")
            m.contains("checksum") || m.contains("do not match") -> tr("Downloaded data came damaged again and again; nothing damaged was kept. Try again later.",
                "Загруженные данные снова и снова приходили повреждёнными; повреждённое не сохранено. Попробуйте позже.")
            m.contains("no content server") -> tr("Steam named no server to download from.", "Steam не назвал серверов для загрузки.")
            else -> if (m.length > 160) m.take(157) + "…" else m
        }
    }

    private fun beingDeleted(dest: String): Boolean {
        val d = File(dest).absolutePath + File.separator
        return emptied.any { val c = File(it).absolutePath + File.separator; d.startsWith(c, true) || c.startsWith(d, true) }
    }

    /** Starts the next download in the line when none is at work. */
    private fun pump(app: Context) {
        val job: Job
        synchronized(this) {
            if (active != null) return
            if (jobs.none { it.state == State.QUEUED }) return
            // On a mobile or metered network that is not allowed nothing starts: what waits, waits for Wi-Fi.
            if (StoreNet.blocked(app)) {
                for (j in jobs) if (j.state == State.QUEUED) {
                    j.state = State.PAUSED; j.waitWifi = true; j.pauseNote = waitWifiNote()
                    log("network: ${j.store} ${j.id} waits for Wi-Fi (mobile or metered network, not allowed)")
                }
                job = jobs.first()
            } else {
                // A folder still being emptied (a cancelled download) is not written to: the deleting thread goes by
                // paths and would take the new download's files with it. Its end calls pump again.
                job = jobs.firstOrNull { it.state == State.QUEUED && !beingDeleted(it.dest) } ?: return
                job.state = State.PREPARING
            }
        }
        if (job.state != State.PREPARING) { save(app); onChange?.invoke(); return }
        onChange?.invoke()
        val plan = job.plan
        val source = job.source
        if (plan != null && source != null) { run(app, job, plan, source); return }
        val preparer = synchronized(preparers) { preparers[job.store] }
        if (preparer == null) { end(app, job, State.FAILED, "no store \"${job.store}\" to continue this download"); return }
        // A pause or a cancel ends the reading of the file lists at its next step.
        job.prep = StorePrep { log(it) }
        preparer.prepare(app, job) { p, s, why ->
            job.prep = null
            when {
                job.stop -> end(app, job, State.PAUSED, null)  // paused or cancelled meanwhile: not a failure
                p == null || s == null -> end(app, job, State.FAILED,
                    if (why?.contains(StoragePaths.NOT_CONNECTED) == true) driveAway() else why ?: "?")
                p.dest.absolutePath != job.dest -> end(app, job, State.FAILED, "the folder changed: ${p.dest} / ${job.dest}")
                else -> { job.plan = p; job.source = s; run(app, job, p, s) }
            }
        }
    }

    private fun end(app: Context, job: Job, state: State, error: String?) {
        val after: DownloadControl.After
        val goOn: Boolean
        synchronized(this) {
            goOn = job.resumeOnEnd && state == State.PAUSED
            job.resumeOnEnd = false
            job.error = error
            job.speed = 0
            job.note = null
            job.state = state
            after = DownloadControl.afterWorker(installed = jobs.none { it === job }, discarding = job.discarding)
        }
        if (after == DownloadControl.After.DISCARD) {
            log("download: ${job.store} ${job.id}: stopped, now removed as asked")
            discard(app, job, deleteFiles = true)
            return
        }
        save(app)
        if (goOn && jobs.any { it === job }) { resume(app, job); return }
        onChange?.invoke()
        pump(app)
    }

    /** Notes whether the download's folder is its own (made by it) before anything is written there. */
    private fun markDest(app: Context, job: Job) {
        val jd = journalDir(app, job.store, job.id)
        if (File(jd, DEST_CREATED).exists() || File(jd, DEST_EXISTED).exists()) return
        jd.mkdirs()
        runCatching { File(jd, if (File(job.dest).exists()) DEST_EXISTED else DEST_CREATED).writeText("1") }
    }

    private fun destCreated(app: Context, job: Job): Boolean? {
        val jd = journalDir(app, job.store, job.id)
        return when { File(jd, DEST_CREATED).exists() -> true; File(jd, DEST_EXISTED).exists() -> false; else -> null }
    }

    /** The files and folders of the store's list ("f" / "d" lines), for a removal after a restart ([discard]). */
    private fun writePlanList(app: Context, job: Job, plan: StoreDownload.Plan) {
        runCatching {
            val f = File(journalDir(app, job.store, job.id).apply { mkdirs() }, PLAN_LIST)
            val tmp = File(f.path + ".tmp")
            tmp.bufferedWriter().use { w ->
                for (x in plan.files) if ('\n' !in x.path) { w.write("f\t"); w.write(x.path); w.write("\n") }
                for (d in plan.folders) if ('\n' !in d) { w.write("d\t"); w.write(d); w.write("\n") }
            }
            tmp.renameTo(f)
        }.onFailure { log("download: ${job.store} ${job.id}: the list of files not kept: $it") }
    }

    private fun readPlanList(app: Context, job: Job): Pair<List<String>, List<String>>? = runCatching {
        val f = File(journalDir(app, job.store, job.id), PLAN_LIST)
        if (!f.isFile) return null
        val files = ArrayList<String>(); val folders = ArrayList<String>()
        f.forEachLine { l -> if (l.startsWith("f\t")) files += l.substring(2) else if (l.startsWith("d\t")) folders += l.substring(2) }
        files to folders
    }.getOrNull()

    private const val PLAN_LIST = "files.txt"
    private const val DEST_CREATED = "dest_created"
    private const val DEST_EXISTED = "dest_existed"

    private fun run(app: Context, job: Job, plan: StoreDownload.Plan, source: StoreDownload.Source) {
        markDest(app, job)
        writePlanList(app, job, plan)
        job.state = State.RUNNING
        job.total = plan.bytes
        onChange?.invoke()
        Thread({
            var state = State.PAUSED
            var error: String? = null
            try {
                val down = StoreDownload(source, ::log)
                down.hurry = { job.discarding }
                down.onStatus = { s ->
                    job.note = s?.let {
                        if (it.retryInSec > 0) tr("Steam servers are not answering (${it.reason}); retrying in ${it.retryInSec} s",
                            "Серверы Steam не отвечают (${it.reason}); повтор через ${it.retryInSec} с")
                        else tr("Steam servers are not answering (${it.reason}); retrying", "Серверы Steam не отвечают (${it.reason}); повторяю")
                    }
                    onProgress?.invoke()
                }
                var lastTick = System.nanoTime()
                var lastBytes = -1L
                var lastSave = lastTick
                val outcome = down.run(plan, THREADS, progress@{ d, t, ph ->
                    job.phase = ph
                    if (ph == StoreDownload.PHASE_ADOPT) { job.checkDone = d; job.checkTotal = t; onProgress?.invoke(); return@progress }
                    job.done = d; job.total = t
                    val now = System.nanoTime()
                    if (lastBytes < 0) lastBytes = d
                    if (now - lastTick >= 1_000_000_000L) {
                        job.speed = if (ph == StoreDownload.PHASE_DOWNLOAD) ((d - lastBytes) * 1_000_000_000L / (now - lastTick)).coerceAtLeast(0) else 0
                        lastTick = now; lastBytes = d
                    }
                    if (now - lastSave > 15_000_000_000L) { lastSave = now; save(app) }
                    onProgress?.invoke()
                }) { job.stop }
                if (outcome == StoreDownload.Outcome.UNREACHABLE) {
                    job.pauseNote = tr("Steam servers have not answered for 30 minutes; the download tries again by itself in 10 minutes.",
                        "Серверы Steam не отвечают 30 минут; загрузка сама попробует снова через 10 минут.")
                    scheduleRetry(app, job)
                    log("download: ${job.store} ${job.id}: the servers do not answer; trying again in ${RETRY_AFTER_OUTAGE_MS / 60000} min")
                }
                if (outcome == StoreDownload.Outcome.DONE) {
                    // Recorded here, so that the game is there even if no screen is open.
                    val game = Winter.find(plan.dest)?.main
                    if (game != null) GameLibrary.add(app, game, job.store, plan.dest.absolutePath, job.id)
                    log("download: done, ${if (game != null) "the game is ${game.appDir}" else "no game found in ${plan.dest}"}")
                    // Its own record goes, and any other record of the same folder with it.
                    synchronized(this) { jobs = jobs.filter { it !== job && it.dest != job.dest } }
                    journalDir(app, job.store, job.id).deleteRecursively()
                    onLibraryChanged?.invoke()
                }
            } catch (e: Throwable) {
                log("download: ${job.store} ${job.id} stopped: $e")
                e.cause?.let { log("download: cause: $it") }
                state = State.FAILED
                error = shortError(e)
            }
            end(app, job, state, error)
        }, "mlr-store-download").start()
    }

    /** The folder a store's installed game really is in; null when it is not installed from that store. */
    private fun installedDir(ctx: Context, store: String, id: String): File? = runCatching { GameLibrary.load(ctx) }.getOrDefault(emptyList())
        .firstOrNull { it.installedBy == store && it.storeAppId == id && it.installDir.isNotEmpty() }
        ?.let { File(it.installDir) }?.takeIf { it.isDirectory }

    /** Where an installed game's folder stands: add-ons and repairs go there, not into the folder for new games. */
    fun installedParent(ctx: Context, store: String, id: String): File? = installedDir(ctx, store, id)?.parentFile

    /** The folder of a download inside [parent]: the installed game's own one when it is there (the store may name the
     *  game differently by now), else the one named after the game. */
    fun destFor(ctx: Context, store: String, id: String, parent: File, gameName: String, fallback: String): File =
        installedDir(ctx, store, id)?.takeIf { it.parentFile?.absolutePath == parent.absolutePath } ?: folderFor(parent, gameName, fallback)

    /** The folder a game is downloaded into, inside the folder for installed games. */
    fun folderFor(parent: File, gameName: String, fallback: String): File =
        File(parent, gameName.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), " ").replace(Regex("\\s+"), " ").trim().trimEnd('.').ifEmpty { fallback })
}
