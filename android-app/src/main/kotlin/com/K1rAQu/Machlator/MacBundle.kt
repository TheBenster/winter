package com.K1rAQu.Machlator

import java.io.File
import java.io.RandomAccessFile

// What the launcher reads from the game on disk: the .app bundle's Info.plist, the processors its executable is for and
// the store it came from. It only reads files, and uses no Android classes.

/** The header of a macOS executable: which processors it is built for. */
object MachO {
    const val CPU_ARM64 = 0x0100000C
    const val CPU_X86_64 = 0x01000007

    /** [cpuTypes] is empty when the file is not a 64-bit Mach-O executable or a universal binary. */
    class Info(val cpuTypes: List<Int>, val universal: Boolean) {
        val isMachO: Boolean get() = cpuTypes.isNotEmpty()
        val hasArm64: Boolean get() = CPU_ARM64 in cpuTypes

        fun describe(): String = when {
            !isMachO -> "not a Mach-O executable"
            else -> cpuTypes.joinToString(" + ") { cpuName(it) } + if (universal) " (universal)" else ""
        }
    }

    fun cpuName(cpu: Int): String = when (cpu) {
        CPU_ARM64 -> "arm64"
        CPU_X86_64 -> "x86_64"
        7 -> "i386"
        12 -> "arm"
        0x0200000C -> "arm64_32"
        else -> "cpu 0x%x".format(cpu)
    }

    /**
     * Thin 64-bit file: magic 0xFEEDFACF (little-endian on disk), then the CPU type. Universal file: magic 0xCAFEBABE
     * (32-bit slice table) or 0xCAFEBABF (64-bit), big-endian, a slice count and one record per slice starting with its
     * CPU type. Java class files share 0xCAFEBABE: there the "slice count" is a class file version (45 and up), so a
     * count above 30 is not taken for a universal binary.
     */
    fun probe(file: File): Info {
        val head = ByteArray(4096)
        val n = try {
            RandomAccessFile(file, "r").use { it.read(head) }
        } catch (_: Exception) {
            -1
        }
        return probe(head, n)
    }

    fun probe(head: ByteArray, length: Int): Info {
        if (length < 8) return Info(emptyList(), false)
        val be = be32(head, 0)
        val le = Integer.reverseBytes(be)
        if (le == 0xFEEDFACF.toInt()) return Info(listOf(Integer.reverseBytes(be32(head, 4))), false)
        if (be == 0xCAFEBABE.toInt() || be == 0xCAFEBABF.toInt()) {
            val count = be32(head, 4)
            val record = if (be == 0xCAFEBABF.toInt()) 32 else 20
            if (count !in 1..30) return Info(emptyList(), false)
            val cpus = ArrayList<Int>()
            for (i in 0 until count) {
                val o = 8 + i * record
                if (o + 4 > length) break
                cpus += be32(head, o)
            }
            return Info(cpus, true)
        }
        return Info(emptyList(), false)
    }

    private fun be32(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)
}

/** One game found on disk. Paths are absolute. */
class MacBundle(
    val appDir: File,
    /** CFBundleIdentifier; for a bundle without one, "noid." + the .app's name (so it still has a stable key). */
    val bundleId: String,
    val name: String,
    val version: String,
    val executable: File?,
    val arch: MachO.Info,
    val store: String,
)

object MacBundles {
    private const val MAX_DEPTH = 4

    /**
     * Every *.app with Contents/Info.plist under [root], at most [maxDepth] levels below it ([root] itself may be the
     * .app). A bundle's own contents are not searched (a game's files are never listed), hidden folders and Android's
     * own folders are skipped. [cancelled] is polled between folders.
     */
    fun scan(root: File, maxDepth: Int = MAX_DEPTH, cancelled: () -> Boolean = { false }): List<MacBundle> {
        val out = ArrayList<MacBundle>()
        fun walk(dir: File, depth: Int) {
            if (cancelled()) return
            if (isAppDir(dir)) {
                inspect(dir)?.let { out += it }
                return
            }
            if (depth >= maxDepth) return
            val children = dir.listFiles() ?: return
            for (c in children.sortedBy { it.name.lowercase() }) {
                if (!c.isDirectory || c.name.startsWith(".")) continue
                if (depth == 0 && c.name.equals("Android", ignoreCase = true)) continue
                walk(c, depth + 1)
            }
        }
        walk(root, 0)
        return out
    }

    fun isAppDir(dir: File): Boolean =
        dir.isDirectory && dir.name.endsWith(".app", ignoreCase = true) && infoPlist(dir) != null

    private fun infoPlist(app: File): File? = child(child(app, "Contents"), "Info.plist")?.takeIf { it.isFile }

    /**
     * A file or folder of [dir] by name, the exact spelling first and then any case: the game was made for a
     * case-insensitive file system, and part of the phones' storage is case-sensitive.
     */
    fun child(dir: File?, name: String): File? {
        if (dir == null) return null
        val exact = File(dir, name)
        if (exact.exists()) return exact
        return dir.listFiles()?.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }

    /** Reads one bundle. Null only when [app] has no readable Info.plist dictionary at all. */
    fun inspect(app: File): MacBundle? {
        val plistFile = infoPlist(app) ?: return null
        val plist = try {
            Plist.parseDict(plistFile.readBytes())
        } catch (_: Exception) {
            return null
        }
        fun str(key: String): String? = (plist[key] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val appName = app.name.removeSuffix(".app")
        val contents = child(app, "Contents")
        val exeName = str("CFBundleExecutable")
        val exe = exeName?.let { child(child(contents, "MacOS"), it) }?.takeIf { it.isFile }
        val id = str("CFBundleIdentifier")
        return MacBundle(
            appDir = app.absoluteFile,
            bundleId = id ?: "noid.$appName",
            name = str("CFBundleDisplayName") ?: str("CFBundleName")?.takeIf { it != exeName } ?: appName,
            version = str("CFBundleShortVersionString") ?: str("CFBundleVersion") ?: "",
            executable = exe,
            arch = exe?.let { MachO.probe(it) } ?: MachO.Info(emptyList(), false),
            store = detectStore(contents, app.absoluteFile.parentFile ?: app, id ?: ""),
        )
    }

    /**
     * Where the copy came from, by what each store's build carries: GOG's info files or its library, Steam's library
     * (Unity keeps it as a plug-in, steam_api.bundle), the App Store's receipt; "" when none of them is there.
     */
    private fun detectStore(contents: File?, dataRoot: File, bundleId: String): String {
        val frameworks = (child(contents, "Frameworks")?.listFiles()?.map { it.name.lowercase() }.orEmpty()) +
            (child(contents, "MacOS")?.listFiles()?.map { it.name.lowercase() }.orEmpty())
        val beside = dataRoot.listFiles()?.map { it.name.lowercase() }.orEmpty()
        return when {
            child(contents, "_MASReceipt") != null -> "App Store"
            beside.any { it.startsWith("goggame-") && it.endsWith(".info") } ||
                frameworks.any { it.startsWith("libgalaxy") } || bundleId.endsWith(".gog") -> "GOG"
            beside.contains("steam_appid.txt") || frameworks.any { it.startsWith("libsteam_api") } ||
                child(child(contents, "PlugIns"), "steam_api.bundle") != null -> "Steam"
            else -> ""
        }
    }
}
