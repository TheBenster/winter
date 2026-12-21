package com.K1rAQu.Machlator

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.util.Properties

/**
 * The settings of the game's pictures and controls, kept in files/games/<id>/live_settings.properties: the launcher
 * (its own process) and the game read and write the same file.
 */
class LiveSettings {
    /** Adreno GPU Turbo: TURBO_OFF, TURBO_MAX_CLOCK (KGSL power constraint), TURBO_KEEP_AWAKE (KGSL PWRCTRL). */
    var gpuTurbo = TURBO_OFF
    /** The touch controller. */
    var padEnabled = true
    var batterySaver = false
    /** Turning the console moves the aim while the left trigger is held. */
    var gyro = false
    /** Percent. */
    var gyroSens = 100
    var gyroInvertX = false
    var gyroInvertY = false
    var rumble = true
    var hudMode = HUD_OFF
    /** What enlarges the picture to the screen's pixels. */
    var spatialUpscaler = SPATIAL_OFF
    /** Percent, in steps of 5. */
    var spatialSharpness = 80
    var aspectMode = ASPECT_16_9
    /** Frames per second, 0 = no limit. */
    var fpsLimit = 60
    /** Limits the GPU before the console itself gets hot. */
    var thermalGuard = true

    /** The values as this object last read or wrote them: what differs from them now was changed here ([save]). */
    private var known = Properties()

    private fun toProperties(): Properties = Properties().apply {
        setProperty("gpu_turbo", gpuTurbo.toString())
        setProperty("battery_saver", batterySaver.toString())
        setProperty("pad_enabled", padEnabled.toString())
        setProperty("gyro_mode", if (gyro) "1" else "0")
        setProperty("gyro_sens", gyroSens.toString())
        setProperty("gyro_invert_x", gyroInvertX.toString())
        setProperty("gyro_invert_y", gyroInvertY.toString())
        setProperty("rumble", rumble.toString())
        setProperty("hud_mode", hudMode.toString())
        setProperty("spatial_upscaler", spatialUpscaler.toString())
        setProperty("spatial_sharpness", spatialSharpness.toString())
        setProperty("aspect_mode", aspectMode.toString())
        setProperty("fps_limit", fpsLimit.toString())
        setProperty("thermal_guard", thermalGuard.toString())
    }

    /**
     * Writes what was changed through this object. The launcher and the game each hold the settings for as long as
     * their screen lives: a value the other one changed meanwhile is in the file only, and it stays.
     */
    fun save(ctx: Context) {
        val mine = toProperties()
        val target = file(ctx)
        val onDisk = Properties()
        if (target.exists()) runCatching { target.inputStream().use { onDisk.load(it) } }
        val p = Properties()
        for (key in mine.stringPropertyNames()) {
            val now = mine.getProperty(key)
            p.setProperty(key, if (now == known.getProperty(key)) onDisk.getProperty(key) ?: now else now)
        }
        val tmp = File(target.parentFile, target.name + ".tmp")
        try {
            FileOutputStream(tmp).use { p.store(it, "Winter"); it.fd.sync() }
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
            known = mine
        } catch (_: Exception) {
            tmp.delete()
        }
    }

    companion object {
        const val TURBO_OFF = 0
        const val TURBO_MAX_CLOCK = 1
        const val TURBO_KEEP_AWAKE = 2

        const val HUD_OFF = 0
        const val HUD_FPS = 1
        const val HUD_FULL = 2

        const val SPATIAL_OFF = 0
        const val SPATIAL_SGSR1 = 2

        const val ASPECT_16_9 = 0
        const val ASPECT_SCREEN = 1
        const val ASPECT_21_9 = 2
        const val ASPECT_16_10 = 3
        const val ASPECT_4_3 = 4

        private const val FPS_LIMIT_MIN = 10
        private const val FPS_LIMIT_MAX = 120

        /** Long side / short side of the game's screen in [mode]; [screen]: that of the console's own. */
        fun aspectRatio(mode: Int, screen: Double): Double = when (mode) {
            ASPECT_SCREEN -> screen
            ASPECT_21_9 -> 21.0 / 9.0
            ASPECT_16_10 -> 16.0 / 10.0
            ASPECT_4_3 -> 4.0 / 3.0
            else -> 16.0 / 9.0
        }

        private fun file(ctx: Context): File = File(GameLibrary.currentDir(ctx), "live_settings.properties")

        fun load(ctx: Context): LiveSettings {
            val s = LiveSettings()
            val p = Properties()
            val f = file(ctx)
            if (f.exists()) runCatching { f.inputStream().use { p.load(it) } }
            fun int(key: String, fallback: Int): Int = p.getProperty(key)?.trim()?.toIntOrNull() ?: fallback
            fun bool(key: String, fallback: Boolean): Boolean = p.getProperty(key)?.trim()?.let { it == "true" } ?: fallback
            s.gpuTurbo = int("gpu_turbo", s.gpuTurbo).let { if (it in TURBO_OFF..TURBO_KEEP_AWAKE) it else TURBO_OFF }
            s.batterySaver = bool("battery_saver", false)
            s.padEnabled = bool("pad_enabled", s.padEnabled)
            s.gyro = int("gyro_mode", 0) > 0
            s.gyroSens = int("gyro_sens", s.gyroSens).coerceIn(20, 300)
            s.gyroInvertX = bool("gyro_invert_x", false)
            s.gyroInvertY = bool("gyro_invert_y", false)
            s.rumble = bool("rumble", s.rumble)
            s.hudMode = int("hud_mode", s.hudMode).coerceIn(HUD_OFF, HUD_FULL)
            s.spatialUpscaler = int("spatial_upscaler", s.spatialUpscaler).coerceIn(SPATIAL_OFF, SPATIAL_SGSR1)
            s.spatialSharpness = int("spatial_sharpness", s.spatialSharpness).coerceIn(0, 100) / 5 * 5
            s.aspectMode = int("aspect_mode", s.aspectMode).coerceIn(ASPECT_16_9, ASPECT_4_3)
            s.fpsLimit = int("fps_limit", s.fpsLimit).let { if (it == 0) 0 else it.coerceIn(FPS_LIMIT_MIN, FPS_LIMIT_MAX) }
            s.thermalGuard = bool("thermal_guard", s.thermalGuard)
            s.known = s.toProperties()
            return s
        }
    }
}
