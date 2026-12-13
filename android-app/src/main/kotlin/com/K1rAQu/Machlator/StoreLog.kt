package com.K1rAQu.Machlator

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The log lines of Steam and the download (MLR_STEAM, MLR_STORE): to logcat, which keeps them for minutes, and to
 * Android/data/<package>/files/logs/store_<date>.log.
 */
object StoreLog {
    @Volatile private var dir: File? = null
    private val lock = Any()
    private val day = SimpleDateFormat("yyyyMMdd", Locale.US)
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private const val MAX_BYTES = 8L shl 20  // a day's file stops growing here
    private const val KEEP_FILES = 7

    /** Any context; the first call picks the folder and drops files older than the last [KEEP_FILES]. */
    fun init(ctx: Context) {
        if (dir != null) return
        val d = runCatching { ctx.applicationContext.getExternalFilesDir("logs") }.getOrNull() ?: return
        synchronized(lock) {
            if (dir != null) return
            dir = d
            runCatching {
                d.listFiles { f -> f.name.startsWith("store_") && f.name.endsWith(".log") }
                    ?.sortedByDescending { it.name }?.drop(KEEP_FILES)?.forEach { it.delete() }
            }
        }
    }

    fun i(tag: String, line: String) {
        Log.i(tag, line)
        val d = dir ?: return
        synchronized(lock) {
            runCatching {
                val now = Date()
                val f = File(d, "store_${day.format(now)}.log")
                if (f.length() < MAX_BYTES) f.appendText("${time.format(now)} $tag ${line}\n")
            }
        }
    }
}
