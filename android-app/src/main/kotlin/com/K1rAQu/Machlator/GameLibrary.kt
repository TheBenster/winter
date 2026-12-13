package com.K1rAQu.Machlator

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * A game's record: what [MacBundles.inspect] read from its .app when it was added or last changed. The key is the bundle
 * id (CFBundleIdentifier); the game's settings and caches in the app's own storage are filed under it.
 */
class GameEntry(
    val id: String,
    val name: String,
    val version: String,
    val appDir: String,
    val exePath: String,
    /** "steam" for files the launcher downloaded, with the store's id of the game and the folder made for it; "" = the player's. */
    val installedBy: String = "",
    val storeAppId: String = "",
    val installDir: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("version", version).put("appDir", appDir).put("exePath", exePath)
        .put("installedBy", installedBy).put("storeAppId", storeAppId).put("installDir", installDir)

    companion object {
        fun fromJson(o: JSONObject): GameEntry = GameEntry(
            o.getString("id"), o.optString("name"), o.optString("version"), o.getString("appDir"), o.optString("exePath"),
            o.optString("installedBy"), o.optString("storeAppId"), o.optString("installDir"))
    }
}

/**
 * The records of The Long Dark's bundles (the main game, and WINTERMUTE's two from a download), and where the game's own
 * data lives in the app's storage:
 *
 *   files/library/games.json            the list
 *   files/games/<id>/                   its settings (and the preferences "game_<id>")
 *   files/games/<id>/data/              the runtime's folder for it: HOME, shader and pipeline caches
 *
 * Both processes (launcher and ":game") read it; only the launcher writes it. Each sets [current] before anything reads
 * a setting.
 */
object GameLibrary {
    @Volatile
    var current: GameEntry? = null
        private set

    private fun libraryDir(ctx: Context): File = File(ctx.filesDir, "library").apply { mkdirs() }
    private fun listFile(ctx: Context): File = File(libraryDir(ctx), "games.json")
    /** The list before the last change; read when games.json is damaged. */
    private fun backupFile(ctx: Context): File = File(libraryDir(ctx), "games.json.bak")

    /** A bundle id as a file name: letters, digits, '.', '-' and '_' stay, anything else becomes '_'. */
    fun safeId(id: String): String = id.map { if (it.isLetterOrDigit() || it == '.' || it == '-' || it == '_') it else '_' }
        .joinToString("").ifEmpty { "_" }

    private fun gameDir(ctx: Context, id: String): File = File(File(ctx.filesDir, "games"), safeId(id)).apply { mkdirs() }
    fun dataDir(ctx: Context, id: String): File = File(gameDir(ctx, id), "data")
    /** The game's saves: the runtime's HOME for it (macOS ~/Library/Application Support and the like live there). */
    fun savesDir(ctx: Context, id: String): File = File(dataDir(ctx, id), "home")
    fun prefsName(id: String): String = "game_" + safeId(id)

    /** Folder of the current game's settings file; the app's files folder when there is none yet. */
    fun currentDir(ctx: Context): File = current?.let { gameDir(ctx, it.id) } ?: ctx.filesDir

    /** The entries of a list file; null when it is not a list at all. One entry that cannot be read costs only itself. */
    private fun parse(f: File): List<GameEntry>? {
        val arr = try { JSONArray(f.readText()) } catch (_: Exception) { return null }
        return (0 until arr.length()).mapNotNull { i ->
            runCatching { GameEntry.fromJson(arr.getJSONObject(i)) }
                .onFailure { StoreLog.i("MLR_STORE", "library: entry $i of ${f.name} cannot be read: $it") }.getOrNull()
        }
    }

    /** The records. A damaged list is not an empty one: the list before the last change is used instead. */
    fun load(ctx: Context): List<GameEntry> {
        val f = listFile(ctx)
        if (!f.isFile) return emptyList()
        parse(f)?.let { return it }
        val old = backupFile(ctx).takeIf { it.isFile }?.let { parse(it) }
        StoreLog.i("MLR_STORE", "library: games.json (${f.length()} bytes) is damaged; " +
            if (old != null) "the list before the last change is used" else "there is no earlier list")
        return old ?: emptyList()
    }

    private fun save(ctx: Context, games: List<GameEntry>) {
        val f = listFile(ctx)
        // The backup is made of a list that can be read, never of a damaged one.
        if (f.isFile && parse(f) != null) {
            val b = File(libraryDir(ctx), "games.json.bak.tmp")
            runCatching { f.copyTo(b, overwrite = true); b.renameTo(backupFile(ctx)) }
        }
        val tmp = File(libraryDir(ctx), "games.json.tmp")
        FileOutputStream(tmp).use { it.write(JSONArray(games.map { e -> e.toJson() }).toString(1).toByteArray()); it.fd.sync() }
        if (!tmp.renameTo(f)) throw IOException("games.json could not be replaced")
    }

    /** Makes [id] the game this process works on; null when there is no record of it. */
    fun select(ctx: Context, id: String?): GameEntry? {
        current = if (id.isNullOrEmpty()) null else load(ctx).firstOrNull { it.id == id }
        return current
    }

    /**
     * Records a game, or replaces the record with the same bundle id. [installedBy], [installDir], [storeAppId]: given
     * for a download; else what the record of the same .app said is kept.
     */
    @Synchronized
    fun add(ctx: Context, b: MacBundle, installedBy: String = "", installDir: String = "", storeAppId: String = ""): GameEntry {
        val games = load(ctx)
        val old = if (installedBy.isNotEmpty()) null else games.firstOrNull { it.id == b.bundleId && it.appDir == b.appDir.absolutePath }
        val entry = GameEntry(b.bundleId, b.name, b.version, b.appDir.absolutePath, b.executable?.absolutePath ?: "",
            old?.installedBy ?: installedBy, old?.storeAppId ?: storeAppId, old?.installDir ?: installDir)
        save(ctx, games.filter { it.id != entry.id } + entry)
        return entry
    }
}
