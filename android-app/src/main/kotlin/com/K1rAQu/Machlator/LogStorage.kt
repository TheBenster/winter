package com.K1rAQu.Machlator

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/** Where the launcher's preferences, the game's and the logs are. */
object LogStorage {
    /** The launcher's own preferences (the interface language, the game's folder). The game's: [gamePrefs]. */
    const val PREFS_NAME = "machlator_prefs"
    const val KEY_RENDER_HEIGHT = "render_height"
    const val KEY_VK_DRIVER = "vk_driver_id"  // DriverStore id, "" = system driver

    /** Preferences of the game ([GameLibrary.current]); the launcher's own while there is none. */
    fun gamePrefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(GameLibrary.current?.let { GameLibrary.prefsName(it.id) } ?: PREFS_NAME, Context.MODE_PRIVATE)

    fun getLogsDir(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "logs").apply { mkdirs() }
}
