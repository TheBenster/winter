package com.K1rAQu.Machlator

import android.content.Context
import `in`.dragonbra.javasteam.steam.cdn.Server
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.File
import java.security.Security
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Everything of Steam that outlives a screen: the session, the sign-in in progress, the cached list of the account's
 * games, and what a download is made of. The launcher's page draws this state and calls its actions.
 *
 * Kept on disk: the account's name and the refresh token Steam issued (private settings "machlator_steam"; never the
 * password) and the list of games (files/store/steam_library.tsv).
 */
object SteamStore {
    enum class Auth { SIGNED_OUT, BUSY, WAIT_APP, NEED_CODE, QR, SIGNED_IN }

    class Prepared(val game: SteamSession.Game, val steam: SteamDownload.Prepared, val room: Long, val free: Long,
                   /** Bytes not on disk yet (all of them for a new download). */ val remaining: Long) {
        val plan: StoreDownload.Plan get() = steam.plan
    }

    // ---- sign-in and library
    @Volatile var auth = Auth.SIGNED_OUT; private set
    @Volatile var busyText = ""; private set
    @Volatile var error: String? = null
    @Volatile var qrUrl: String? = null; private set
    /** While [auth] is NEED_CODE: "" for the Steam app's code, else the masked address a code was mailed to. */
    @Volatile var codeMailedTo = ""; private set
    @Volatile var codeWasWrong = false; private set
    @Volatile var account: String? = null; private set
    @Volatile var games: List<SteamSession.Game> = emptyList(); private set
    /** The add-ons (DLC) the account owns for those games, as Steam describes them. */
    @Volatile var addOns: List<SteamSession.Game> = emptyList(); private set
    @Volatile var gamesOnAccount = 0; private set
    @Volatile var updatedAt = 0L; private set
    @Volatile var refreshing = false; private set

    /** Called on any thread when what the tab shows changed. */
    @Volatile var onChange: (() -> Unit)? = null

    private var session: SteamSession? = null
    private var sessionReady = false
    private var codeAnswer: CompletableFuture<String?>? = null
    @Volatile private var generation = 0
    private var loaded = false

    private fun log(line: String) = StoreLog.i("MLR_STEAM", line)
    private fun changed() { onChange?.invoke() }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("machlator_steam", Context.MODE_PRIVATE)
    private fun dir(ctx: Context) = File(ctx.filesDir, "store").apply { mkdirs() }
    private fun libraryFile(ctx: Context) = File(dir(ctx), "steam_library.tsv")

    /** Reads what was kept on disk; cheap, safe to call on every opening of the tab. */
    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        // Android's own "BC" provider is a cut-down one; JavaSteam needs the full Bouncy Castle under that name.
        runCatching {
            if (Security.getProvider("BC")?.javaClass != BouncyCastleProvider::class.java) {
                Security.removeProvider("BC")
                Security.addProvider(BouncyCastleProvider())
            }
        }.onFailure { log("security provider: $it") }
        val p = prefs(ctx)
        account = p.getString("account", null)
        if (account != null && p.getString("token", null) != null) auth = Auth.SIGNED_IN
        readLibrary(ctx)
        StoreJob.register("steam", preparer)
    }

    // ---------------------------------------------------------------- the cached list

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    /** A list of another form is read from Steam again. */
    private const val LIBRARY_MAGIC = "winter-steam-library 6"

    private fun writeLibrary(ctx: Context) {
        val sb = StringBuilder("$LIBRARY_MAGIC\t${clean(account ?: "")}\t$updatedAt\t$gamesOnAccount\n")
        for (g in games + addOns) {
            sb.append(g.appId).append('\t').append(clean(g.name)).append('\t').append(clean(g.osList)).append('\t')
            sb.append(g.depots.joinToString(";") { d -> listOf(d.id, d.os, d.arch, d.bytes, d.language, d.manifestId, d.dlcAppId, d.fromAppId).joinToString("|") })
            sb.append('\t').append(clean(g.type)).append('\t').append(g.parent).append('\n')
        }
        val tmp = File(libraryFile(ctx).path + ".tmp")
        tmp.writeText(sb.toString())
        tmp.renameTo(libraryFile(ctx))
    }

    private fun readLibrary(ctx: Context) {
        runCatching {
            val f = libraryFile(ctx)
            if (!f.isFile) return
            val lines = f.readLines()
            val head = lines.firstOrNull()?.split('\t') ?: return
            if (head.size < 4 || head[0] != LIBRARY_MAGIC || head[1] != (account ?: "")) return
            val list = ArrayList<SteamSession.Game>()
            for (line in lines.drop(1)) {
                val p = line.split('\t')
                if (p.size < 6) continue
                val depots = p[3].split(';').filter { it.isNotEmpty() }.mapNotNull { d ->
                    val q = d.split('|')
                    if (q.size < 8) null else SteamSession.Depot(q[0].toInt(), q[1], q[2], q[3].toLong(), q[4], q[5].toLong(), q[6].toInt(), q[7].toInt())
                }
                list += SteamSession.Game(p[0].toInt(), p[1], p[4], p[2], depots, p[5].toIntOrNull() ?: 0)
            }
            games = list.filter { it.isGame }
            addOns = list.filter { it.isAddOn }
            updatedAt = head[2].toLongOrNull() ?: 0L
            gamesOnAccount = head[3].toIntOrNull() ?: 0
        }.onFailure { log("library cache: $it") }
    }

    // ---------------------------------------------------------------- the session

    /** A session that is connected and logged on with the kept token. Throws with the reason when that fails. */
    private fun session(ctx: Context): SteamSession = synchronized(logonLock) { sessionNow(ctx) }

    /** Held while Steam is connected to and logged on to (seconds, with a bad network minutes): not the object's own
     *  monitor, which [load] takes on the UI thread when the tab opens. */
    private val logonLock = Any()

    private fun sessionNow(ctx: Context): SteamSession {
        session?.let { if (sessionReady && it.alive) return it }
        val p = prefs(ctx)
        val name = p.getString("account", null)
        val token = p.getString("token", null)
        if (name == null || token == null) throw IllegalStateException(tr("Not signed in to Steam", "Нет входа в Steam"))
        val s = connect()
        val r = s.logOn(name, token)
        if (r != "OK") {
            if (r == "InvalidPassword" || r == "AccessDenied" || r == "Expired" || r == "InvalidSignature") {
                // The token no longer works (signed out everywhere, or expired): a new sign-in is needed.
                p.edit().remove("token").apply()
                auth = Auth.SIGNED_OUT
            }
            throw IllegalStateException(tr("Steam refused the logon: ", "Steam отказал во входе: ") + r)
        }
        sessionReady = true
        return s
    }

    private fun connect(): SteamSession {
        session?.close()
        sessionReady = false
        val s = SteamSession(::log)
        session = s
        if (!s.connect()) throw IllegalStateException(tr("No connection to Steam", "Нет связи со Steam"))
        return s
    }

    private fun worker(name: String, work: () -> Unit) {
        Thread({
            try { work() } catch (e: Throwable) { log("$name: $e") }
        }, "mlr-steam-$name").start()
    }

    private fun device() = "Winter (${android.os.Build.MODEL})"

    private fun signedIn(ctx: Context, s: SteamSession, signed: SteamSession.SignedIn, gen: Int) {
        if (gen != generation) return  // given up meanwhile: what Steam issued is not kept
        prefs(ctx).edit().putString("account", signed.account).putString("token", signed.refreshToken).apply()
        if (account != signed.account) { games = emptyList(); updatedAt = 0; gamesOnAccount = 0 }
        account = signed.account
        val r = s.logOn(signed.account, signed.refreshToken)
        if (r != "OK") throw IllegalStateException(tr("Steam refused the logon: ", "Steam отказал во входе: ") + r)
        sessionReady = true
        if (gen != generation) return
        auth = Auth.SIGNED_IN
        error = null
        changed()
        refresh(ctx)
    }

    private fun failSignIn(gen: Int, why: String) {
        if (gen != generation) return
        auth = Auth.SIGNED_OUT
        error = why
        changed()
    }

    fun signInWithPassword(ctx: Context, name: String, password: String) {
        val app = ctx.applicationContext
        val gen = ++generation
        auth = Auth.BUSY; busyText = tr("Connecting to Steam…", "Соединение со Steam…"); error = null
        changed()
        worker("signin") {
            try {
                val s = connect()
                val signed = s.signInWithPassword(device(), name, password,
                    askCode = { mailedTo, wrong ->
                        if (gen != generation) null else {
                            val answer = CompletableFuture<String?>()
                            codeAnswer = answer
                            codeMailedTo = mailedTo; codeWasWrong = wrong
                            auth = Auth.NEED_CODE
                            changed()
                            val code = runCatching { answer.get(10, TimeUnit.MINUTES) }.getOrNull()
                            if (gen == generation && code != null) { auth = Auth.BUSY; busyText = tr("Checking the code…", "Проверяю код…"); changed() }
                            code
                        }
                    },
                    onWaitingForApp = { if (gen == generation) { auth = Auth.WAIT_APP; changed() } },
                ) ?: throw IllegalStateException(tr("Steam did not let in: ", "Steam не пустил: ") + s.lastError)
                signedIn(app, s, signed, gen)
            } catch (e: Throwable) {
                log("sign-in: $e")
                failSignIn(gen, e.message ?: e.toString())
            }
        }
    }

    fun submitCode(code: String) { codeAnswer?.complete(code.trim().ifEmpty { null }) }

    fun signInWithQr(ctx: Context) {
        val app = ctx.applicationContext
        val gen = ++generation
        auth = Auth.BUSY; busyText = tr("Connecting to Steam…", "Соединение со Steam…"); error = null; qrUrl = null
        changed()
        worker("qr") {
            try {
                val s = connect()
                val signed = s.signInWithQr(device()) { url ->
                    if (gen == generation) { qrUrl = url; auth = Auth.QR; changed() }
                } ?: throw IllegalStateException(tr("The sign-in was not confirmed", "Вход не был подтверждён"))
                signedIn(app, s, signed, gen)
            } catch (e: Throwable) {
                log("QR sign-in: $e")
                failSignIn(gen, e.message ?: e.toString())
            }
        }
    }

    /** Gives a sign-in in progress up and goes back to the form. */
    fun cancelSignIn() {
        generation++
        codeAnswer?.complete(null)
        auth = Auth.SIGNED_OUT
        error = null
        val s = session
        session = null; sessionReady = false
        if (s != null) worker("close") { s.close() }
        changed()
    }

    fun signOut(ctx: Context) {
        generation++
        prefs(ctx).edit().clear().apply()
        libraryFile(ctx).delete()
        account = null; games = emptyList(); updatedAt = 0; gamesOnAccount = 0
        auth = Auth.SIGNED_OUT; error = null
        val s = session
        session = null; sessionReady = false
        if (s != null) worker("close") { s.close() }
        changed()
    }

    /** Reads the account's list of games again from Steam and replaces the cached one. */
    fun refresh(ctx: Context) {
        val app = ctx.applicationContext
        if (refreshing || auth != Auth.SIGNED_IN) return
        refreshing = true; error = null
        changed()
        worker("library") {
            try {
                val everything = session(app).ownedApps()
                val all = everything.filter { it.isGame }
                val mac = all.filter { it.hasMac }.sortedBy { it.name.lowercase() }
                val macIds = mac.map { it.appId }.toSet()
                addOns = everything.filter { it.isAddOn && it.parent in macIds }.sortedBy { it.name.lowercase() }
                log("library: ${addOns.size} owned add-ons of those games, ${addOns.count { a -> mac.first { it.appId == a.parent }.let { g -> SteamDownload.addOnBytes(g, a) > 0 } }} with macOS files of their own")
                games = mac
                gamesOnAccount = all.size
                updatedAt = System.currentTimeMillis()
                writeLibrary(app)
                log("library: ${all.size} games, ${mac.size} with a macOS build")
            } catch (e: Throwable) {
                log("library: $e")
                error = e.message ?: e.toString()
            } finally {
                refreshing = false
                changed()
            }
        }
    }

    // ---------------------------------------------------------------- the servers

    /** The content servers to download from: Steam's own choice for this place. */
    private fun servers(s: SteamSession): List<Server> = s.contentServers().also { list ->
        log("${list.size} servers: ${list.joinToString(" ") { "${it.host}[${it.cellId}]" }}")
    }

    /** For a download that keeps failing: a logged-on session and its servers, asked for again. */
    private fun reconnect(ctx: Context): Pair<SteamSession, List<Server>> {
        val s = session(ctx)
        return s to servers(s)
    }

    private fun manifestCache(ctx: Context) = File(ctx.cacheDir, "steam_manifests")

    // ---------------------------------------------------------------- installing

    /** The add-ons the player chose for a game; kept, so that a continued download takes the same. */
    fun choiceFor(ctx: Context, game: SteamSession.Game): SteamDownload.Choice {
        val saved = prefs(ctx).getString("choice_${game.appId}", null) ?: return SteamDownload.Choice()
        val ids = saved.substringAfter('|').split(',').mapNotNull { it.toIntOrNull() }.toSet()
        return SteamDownload.Choice(addOns.filter { it.parent == game.appId && it.appId in ids })
    }

    fun saveChoice(ctx: Context, game: SteamSession.Game, choice: SteamDownload.Choice) {
        prefs(ctx).edit().putString("choice_${game.appId}", "|" + choice.addOns.joinToString(",") { it.appId.toString() }).apply()
    }

    /** The owned add-ons of [game], each with what it adds to a download (0: its content is part of the game). */
    fun addOnsOf(game: SteamSession.Game): List<Pair<SteamSession.Game, Long>> {
        return addOns.filter { it.parent == game.appId }.map { it to SteamDownload.addOnBytes(game, it) }
    }

    /** One preparation of a game at a time: a new one waits until a cancelled one has let go of the journal. */
    private val prepareLocks = java.util.concurrent.ConcurrentHashMap<Int, Any>()

    /**
     * Reads the game's file lists and - with [adopt] - at what the folder
     * already holds. [prep] shows each stage and can cancel between them ([StorePrep.Cancelled] is thrown).
     */
    private fun prepareNow(app: Context, game: SteamSession.Game, dest: File, prep: StorePrep?, adopt: Boolean): Prepared =
        synchronized(prepareLocks.getOrPut(game.appId) { Any() }) {
            prep?.check()
            val s = session(app)
            val servers = servers(s)
            if (servers.isEmpty()) throw IllegalStateException(tr("Steam named no content server", "Steam не назвал серверов с файлами"))
            prep?.stage(StorePrep.Stage.FILE_LISTS)
            val choice = choiceFor(app, game)
            val steam = SteamDownload(s, ::log).plan(game, dest,
                StoreJob.journalDir(app, "steam", game.appId.toString()), servers, choice = choice, cacheDir = manifestCache(app), prep = prep,
                reconnect = { reconnect(app) })
            val down = StoreDownload(steam, ::log)
            val plan = steam.plan
            if (adopt) {
                prep?.stage(StorePrep.Stage.EXISTING)
                val (finished, _) = down.adoptExisting(plan, { d, t -> prep?.progress(d, t) }, { prep?.cancelled == true })
                if (!finished) prep?.check()
            }
            prep?.stage(StorePrep.Stage.ROOM)
            val journal = down.readJournal(plan)
            val p = Prepared(game, steam, down.roomNeeded(plan, journal), Winter.freeBytes(plan.dest), down.remaining(plan, journal))
            prep?.finish("${game.name} prepared")
            p
        }

    /**
     * Reads the game's file lists and looks at what the folder already holds (only the journal is
     * written, never the game's files). [done] gets the result or the reason it could not be made, on a worker
     * thread; nothing when [prep] was cancelled.
     */
    fun prepare(ctx: Context, game: SteamSession.Game, parent: File, prep: StorePrep, done: (Prepared?, String?) -> Unit) {
        val app = ctx.applicationContext
        worker("prepare") {
            val p = try { prepareNow(app, game, StoreJob.destFor(app, "steam", game.appId.toString(), parent, game.name, "Steam ${game.appId}"), prep, adopt = true) } catch (e: StorePrep.Cancelled) {
                log("prepare: ${game.name}: cancelled by the player")
                return@worker
            } catch (e: Throwable) {
                log("prepare: $e")
                if (!prep.cancelled) done(null, e.message ?: e.toString())
                return@worker
            }
            if (!prep.cancelled) done(p, null) else log("prepare: ${game.name}: cancelled by the player")
        }
    }

    fun start(ctx: Context, p: Prepared) = StoreJob.enqueue(ctx, "steam", p.game.appId.toString(), p.plan, p.steam, p.remaining)

    /** For a download kept from before: its file lists are read again, then it goes on from what is on disk. */
    private val preparer = StoreJob.Preparer { ctx, job, done ->
        val game = games.firstOrNull { it.appId.toString() == job.id }
        if (game == null) done(null, null, tr("The game is no longer in the list: refresh the library", "Игры уже нет в списке: обновите список"))
        else worker("resume") {
            try {
                val p = prepareNow(ctx.applicationContext, game, File(job.dest), job.prep, adopt = false)
                // No look at the room here: after an update of the game in the store the journal starts anew, and what
                // the folder holds is taken over only by StoreDownload.run, which then asks for what is really missing.
                done(p.plan, p.steam, null)
            } catch (e: StorePrep.Cancelled) {
                log("resume: stopped by the player")
                done(null, null, "stopped")
            } catch (e: Throwable) {
                log("resume: $e")
                done(null, null, e.message ?: e.toString())
            }
        }
    }
}
