package com.K1rAQu.Machlator

import android.content.Context
import java.util.Locale

/**
 * The interface language, English or Russian. Until the player chooses, it follows the console's language. Texts are
 * written where they are used, as tr("English", "Русский"). Each process (launcher, ":game") calls [load] when it starts.
 */
object L10n {
    const val EN = "en"
    const val RU = "ru"
    private const val KEY_LANGUAGE = "ui_language"

    @Volatile
    var language: String = EN
        private set

    val russian: Boolean get() = language == RU

    fun load(ctx: Context) {
        val saved = ctx.getSharedPreferences(LogStorage.PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_LANGUAGE, null)
        language = saved?.takeIf { it == EN || it == RU } ?: if (Locale.getDefault().language == "ru") RU else EN
    }

    fun set(ctx: Context, code: String) {
        if (code != EN && code != RU) return
        language = code
        ctx.getSharedPreferences(LogStorage.PREFS_NAME, Context.MODE_PRIVATE).edit().putString(KEY_LANGUAGE, code).apply()
    }
}

/** The text in the interface language. */
fun tr(en: String, ru: String): String = if (L10n.russian) ru else en
