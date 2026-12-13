package com.K1rAQu.Machlator

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The rows under the frame counter - load and temperatures - and the log's lines about heat, the battery and how the
 * last run ended. It reads many small files of /proc and sysfs: [temps] and [load] are called on a thread of their own.
 */
class GameMeters(private val ctx: Context, private val hud: GameHud) {
    private companion object {
        /** A sensor this far above the next hottest of its kind is a momentary misreading. */
        const val TEMP_SPIKE_C = 25.0
        /**
         * Parts of thermal zone names that mark a zone which is not a temperature reading: stepped throttling levels,
         * cooling devices, limits-management and hotplug / isolation zones, trip set points, virtual (skin-model) zones.
         */
        val NOT_A_SENSOR = listOf("step", "cdev", "cooling", "lmh", "limit", "hotplug", "isolat", "trip", "throttl", "virt")
    }

    private val memory = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val memInfo = ActivityManager.MemoryInfo()
    private val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    private var lastAt = 0L
    private var lastCpuMs = 0L
    private var lastGpuNs = 0L
    private var kgslReadable = true
    private var cpuTempZones: List<File>? = null  // thermal_zone*/temp of CPU / GPU sensors, found on first use
    private var gpuTempZones: List<File>? = null
    private var lastSpikeLogAt = Long.MIN_VALUE / 2
    private var lastThermalStatus = -1  // what the log was last told
    private var lastBatteryKey = ""

    init {
        hud.load.text = hud.line("CPU" to "—", "GPU" to "—", tr("RAM", "ОЗУ") to "—")
    }

    /** The share of the CPU, the GPU and the memory in use over the second since the last call. [gpuNs]: how long the GPU worked so far. */
    fun load(gpuNs: Long) {
        val now = SystemClock.elapsedRealtime()
        val cpuMs = Process.getElapsedCpuTime()
        val dtMs = now - lastAt
        if (lastAt != 0L && dtMs > 0 && hud.detailed) {
            // Apps cannot read /proc/stat: the CPU is this process's load over all cores. The GPU is the system's own
            // figure where the console lets apps read it, else the time our command buffers kept it busy.
            val cpuPct = ((cpuMs - lastCpuMs) * 100L / (dtMs * cores)).coerceIn(0L, 100L)
            val gpuPct = readKgslBusy()?.toLong() ?: ((gpuNs - lastGpuNs) / 10_000L / dtMs).coerceIn(0L, 100L)
            memory.getMemoryInfo(memInfo)
            val usedGb = (memInfo.totalMem - memInfo.availMem) / (1024.0 * 1024.0 * 1024.0)
            val row = hud.line("CPU" to "$cpuPct%", "GPU" to "$gpuPct%", tr("RAM", "ОЗУ") to hud.decimal(usedGb) + tr(" GB", " ГБ"))
            hud.load.post { hud.load.text = row }
        }
        lastAt = now
        lastCpuMs = cpuMs
        lastGpuNs = gpuNs
    }

    /**
     * The temperatures of the CPU, the GPU and the battery, every 2 s whatever the counter shows: the runtime slows its
     * background shader compiles by them, and the log says when the system starts to hold the console back.
     */
    fun temps() {
        if (cpuTempZones == null) {
            findTempZones()
            logStartFacts()
        }
        val battery = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val battTenths = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val cpu = maxTempC(cpuTempZones)
        // The background shader compiles (PSO warm-up) slow down as the CPU heats up (compile_gov).
        if (cpu != null) MachlatorJni.nativeSetCpuTemp(cpu.toFloat())
        val gpu = maxTempC(gpuTempZones)
        val batt = if (battTenths != Int.MIN_VALUE) battTenths / 10.0 else null
        val parts = arrayListOf<Pair<String, CharSequence>>(
            "CPU" to tempValue(cpu, false), "GPU" to tempValue(gpu, false), tr("Battery", "Батарея") to tempValue(batt, true))
        // On a nearly empty battery the battery limiter lowers GPU / CPU clocks with no thermal status at all.
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val saver = pm.isPowerSaveMode
        if (pct in 0..15 && !plugged) parts += tr("charge", "заряд") to hud.colored("$pct%", GameHud.DANGER)
        if (hud.detailed) hud.line(*parts.toTypedArray()).let { row -> hud.temps.post { hud.temps.text = row } }
        val batteryKey = "${when { pct < 0 -> -1; pct <= 5 -> 5; pct <= 10 -> 10; pct <= 15 -> 15; pct <= 20 -> 20; else -> 100 }}" +
            "/$plugged/$saver"
        if (batteryKey != lastBatteryKey) {
            MachlatorJni.nativeLogLine(
                "Battery: ${if (pct >= 0) "$pct %" else "?"}, ${if (plugged) "charging" else "not charging"}, power " +
                    "saver ${if (saver) "ON" else "off"}" +
                    if (pct in 0..15 && !plugged) " - LOW: the phone may lower GPU / CPU clocks to protect the battery " +
                        "(fps drops with no thermal status)" else "",
            )
            lastBatteryKey = batteryKey
        }
        val status = pm.currentThermalStatus
        if (status != lastThermalStatus) {
            val name = when (status) {
                PowerManager.THERMAL_STATUS_NONE -> "none"
                PowerManager.THERMAL_STATUS_LIGHT -> "light"
                PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
                PowerManager.THERMAL_STATUS_SEVERE -> "severe"
                PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
                else -> "shutdown"
            }
            val f = { c: Double? -> if (c != null) String.format(Locale.US, "%.1f", c) else "-" }
            MachlatorJni.nativeLogLine(
                "Thermal status ${if (lastThermalStatus < 0) "at start" else "changed"}: $name " +
                    "(CPU ${f(cpu)} C, GPU ${f(gpu)} C, battery ${f(batt)} C)",
            )
            lastThermalStatus = status
        }
    }

    /**
     * A temperature as a HUD value: plain while it is fine, amber when hot, red when about to throttle. Chip sensors
     * (CPU / GPU) by where Snapdragon parts start and keep throttling (~85-95 °C); the battery by Android's own limits
     * for charging and warnings (~42-45 °C).
     */
    private fun tempValue(c: Double?, battery: Boolean): CharSequence {
        if (c == null) return "—"
        val text = String.format(Locale.US, "%.0f°", c)
        val (hot, crit) = if (battery) 42.0 to 45.0 else 85.0 to 95.0
        return when {
            c >= crit -> hud.colored(text, GameHud.DANGER)
            c >= hot -> hud.colored(text, GameHud.WARN)
            else -> text
        }
    }

    /** Adreno GPU load from kgsl sysfs (system-wide); null when SELinux denies the read on this device. */
    private fun readKgslBusy(): Int? {
        if (!kgslReadable) return null
        for (path in arrayOf(
            "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
            "/sys/class/kgsl/kgsl-3d0/devfreq/gpu_load",
        )) {
            try {
                val v = File(path).readText().trim().removeSuffix("%").trim().toIntOrNull()
                if (v != null) return v.coerceIn(0, 100)
            } catch (_: Exception) {
            }
        }
        kgslReadable = false
        return null
    }

    /**
     * Finds the readable CPU / GPU sensors under /sys/class/thermal (empty when SELinux denies the reads) and writes
     * what it found to the log once.
     *
     * Besides the real sensors, vendors expose zones with "cpu" / "gpu" in the name that are not readings: stepped
     * throttling levels, cooling devices, limits and set points. They are left out by name, and by value at start: a
     * chip sensor far above the others of its kind, or one that would be throttling hard while the console is cool,
     * holds something else. A real sensor that heats up later keeps being read: the check runs once.
     */
    private fun findTempZones() {
        class Zone(val type: String, val file: File, val c: Double)
        val cpu = ArrayList<Zone>()
        val gpu = ArrayList<Zone>()
        val left = ArrayList<String>()
        val fmt = { c: Double -> String.format(Locale.US, "%.1f", c) }
        try {
            File("/sys/class/thermal").listFiles()?.sortedBy { it.name.removePrefix("thermal_zone").toIntOrNull() ?: 0 }
                ?.forEach { zone ->
                    if (!zone.name.startsWith("thermal_zone")) return@forEach
                    val type = try { File(zone, "type").readText().trim().lowercase(Locale.US) } catch (_: Exception) { return@forEach }
                    val temp = File(zone, "temp")
                    val c = readTempC(temp) ?: return@forEach
                    // Sensor names differ by SoC vendor: Qualcomm cpu-0-0-0 / cpuss-0 / gpuss-0, MediaTek mtktscpu /
                    // cpu-big-core0 / soc_max / gpu1, Samsung Exynos and Google Tensor BIG / MID / LITTLE / G3D.
                    val list = when {
                        type.contains("cpu") || type == "big" || type == "mid" || type == "little" -> cpu
                        type.contains("gpu") || type == "g3d" -> gpu
                        else -> return@forEach
                    }
                    if (NOT_A_SENSOR.any { type.contains(it) }) {
                        left.add("${type} ${fmt(c)} (name: not a sensor)")
                        return@forEach
                    }
                    list.add(Zone(type, temp, c))
                }
        } catch (_: Exception) {
        }
        val battTenths = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val batt = if (battTenths != Int.MIN_VALUE) battTenths / 10.0 else null
        val cool = (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus <=
            PowerManager.THERMAL_STATUS_LIGHT
        // At start the sensors of one kind sit close together (cores under load differ by ~10-20 C): one far above
        // the middle of the others is not a reading. With too few sensors to compare, a chip sensor at a level where
        // it would be throttling hard while the phone is cool and the battery cold is not one either.
        fun plausible(list: ArrayList<Zone>): List<File> {
            val median = list.map { it.c }.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }
            return list.filter { z ->
                val why = when {
                    list.size >= 3 && z.c > median + 25.0 -> "far above the other sensors of its kind (middle ${fmt(median)})"
                    cool && z.c >= 95.0 && batt != null && batt < 40.0 && z.c > batt + 55.0 ->
                        "too hot for a cool phone (battery ${fmt(batt)})"
                    else -> null
                }
                if (why != null) left.add("${z.type} ${fmt(z.c)} ($why)")
                why == null
            }.map { it.file }
        }
        val cpuFiles = plausible(cpu)
        val gpuFiles = plausible(gpu).toMutableList()
        val kgsl = File("/sys/class/kgsl/kgsl-3d0/temp")
        val kgslC = if (gpuFiles.isEmpty()) readTempC(kgsl) else null
        if (kgslC != null) gpuFiles.add(kgsl)
        cpuTempZones = cpuFiles
        gpuTempZones = gpuFiles
        fun names(list: ArrayList<Zone>, kept: List<File>) =
            list.filter { kept.contains(it.file) }.joinToString(", ") { "${it.type} ${fmt(it.c)}" }.ifEmpty { "none" }
        MachlatorJni.nativeLogLine(
            "Temperature sensors: CPU = max of ${cpuFiles.size} (${names(cpu, cpuFiles)}) | GPU = max of ${gpuFiles.size} (" +
                (if (kgslC != null) "kgsl-3d0 ${fmt(kgslC)}" else names(gpu, gpuFiles)) + ")" +
                (if (left.isNotEmpty()) " | left out: ${left.joinToString(", ")}" else ""),
        )
    }

    private fun readTempC(f: File): Double? = try {
        val raw = f.readText().trim().toLong()
        val c = if (raw > 1000 || raw < -1000) raw / 1000.0 else raw.toDouble()
        if (c > -40.0 && c < 150.0) c else null
    } catch (_: Exception) {
        null
    }

    /**
     * The hottest sensor of a kind, without a lone spike: one Snapdragon core sensor can read ~105 °C for a moment
     * while its neighbours sit at 50-60 °C and the system's thermal status stays "none".
     * A reading more than [TEMP_SPIKE_C] above the next hottest of at least three is skipped (logged, rarely);
     * a real heat-up moves the neighbouring cores too and is shown.
     */
    private fun maxTempC(zones: List<File>?): Double? {
        val all = zones?.mapNotNull { readTempC(it) }?.sortedDescending() ?: return null
        if (all.isEmpty()) return null
        if (all.size >= 3 && all[0] - all[1] > TEMP_SPIKE_C) {
            val now = SystemClock.uptimeMillis()
            if (now - lastSpikeLogAt > 60_000L) {
                lastSpikeLogAt = now
                MachlatorJni.nativeLogLine(String.format(Locale.US,
                    "HUD: temperature spike skipped: one sensor at %.1f C, the next hottest at %.1f C (%d sensors; logged once a minute)",
                    all[0], all[1], all.size))
            }
            return all[1]
        }
        return all[0]
    }

    /**
     * Once per run, into the log: how the previous game process ended. A log that stops without a crash report can be an
     * outside kill, the game's own exit or a lost tail; the system keeps the reason.
     */
    private fun logStartFacts() {
        try {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val prev = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 16)
                .firstOrNull { it.processName.endsWith(":game") && it.pid != Process.myPid() }
            MachlatorJni.nativeLogLine(
                if (prev == null) "Previous game process: no exit record kept by the system" else "Previous game process ${exitRecord(prev)}")
        } catch (e: Exception) {
            MachlatorJni.nativeLogLine("Previous game process: exit record not readable ($e)")
        }
    }

    private fun exitRecord(r: ApplicationExitInfo): String {
        val reason = when (r.reason) {
            ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF (the process called exit)"
            ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED (killed by a signal)"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY (low memory killer)"
            ApplicationExitInfo.REASON_CRASH -> "CRASH (Java)"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
            ApplicationExitInfo.REASON_ANR -> "ANR"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
            ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
            ApplicationExitInfo.REASON_OTHER -> "OTHER"
            else -> "reason ${r.reason}"
        }
        val at = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(r.timestamp))
        return "(pid ${r.pid}) ended at $at: $reason, status ${r.status}" +
            " (for SIGNALED / CRASH_NATIVE the signal number), importance ${r.importance}," +
            " rss ${r.rss / 1024} MiB, pss ${r.pss / 1024} MiB" + (r.description?.let { " | $it" } ?: "")
    }
}
