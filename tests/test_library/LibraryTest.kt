// PC test of what the launcher reads from a macOS bundle, without Android classes: property lists (Plist.kt), the
// bundle and its executable's processors (MacBundle.kt), and the copies made in place of symbolic links (BundleLinks.kt).
// Run by tests/test_library/run_library_test.py <folder with the generated lists>; no game file is needed.

import com.K1rAQu.Machlator.BundleLinks
import com.K1rAQu.Machlator.MacBundles
import com.K1rAQu.Machlator.MachO
import com.K1rAQu.Machlator.Plist
import java.io.File
import kotlin.system.exitProcess

private var failures = 0
private var checks = 0

private fun check(what: String, ok: Boolean, detail: String = "") {
    checks++
    if (!ok) {
        failures++
        println("FAIL  $what${if (detail.isNotEmpty()) "  ($detail)" else ""}")
    }
}

private fun <T> eq(what: String, got: T, want: T) = check(what, got == want, "got '$got', want '$want'")

private fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

private fun testGeneratedPlists(dir: File) {
    println("-- property lists")
    // Synthetic: every value type, a non-ASCII string (UTF-16 in the binary form), long strings and many keys.
    for (form in listOf("xml", "bin")) {
        val d = Plist.parseDict(File(dir, "synthetic.$form.plist").readBytes())
        eq("synthetic.$form: ascii", d["ascii"], "Stray-Mac-Shipping")
        eq("synthetic.$form: unicode", d["unicode"], "Киберпанк 2077 — «Ultimate» ✓")
        eq("synthetic.$form: escaped", d["escaped"], "a < b & c > \"d\"")
        eq("synthetic.$form: int", d["int"], 5814786L)
        eq("synthetic.$form: negative", d["negative"], -42L)
        eq("synthetic.$form: big", d["big"], 1L shl 40)
        eq("synthetic.$form: real", d["real"], 15.5)
        eq("synthetic.$form: true", d["yes"], true)
        eq("synthetic.$form: false", d["no"], false)
        eq("synthetic.$form: long string", (d["long"] as? String)?.length, 300)
        eq("synthetic.$form: array", d["array"], listOf("arm64", "x86_64"))
        eq("synthetic.$form: nested", ((d["nested"] as? Map<*, *>)?.get("inner") as? Map<*, *>)?.get("leaf"), "ok")
        eq("synthetic.$form: data", (d["data"] as? ByteArray)?.toList(), listOf<Byte>(0, 1, 2, -1))
        eq("synthetic.$form: 40 keys", (d["many"] as? Map<*, *>)?.size, 40)
    }

    // Damaged input gives FormatException (or any exception inspect() catches), never a hang.
    val bin = File(dir, "synthetic.bin.plist").readBytes()
    var rejected = 0
    val cuts = listOf(0, 7, 8, 20, bin.size / 2, bin.size - 33, bin.size - 1)
    for (cut in cuts) {
        try {
            Plist.parseDict(bin.copyOf(cut))
        } catch (_: Plist.FormatException) {
            rejected++
        }
    }
    eq("truncated binary plists rejected", rejected, cuts.size)
    val garbage = bin.copyOf()
    for (i in garbage.size - 32 until garbage.size) garbage[i] = 0xFF.toByte()
    check("binary plist with a wrecked trailer rejected", runCatching { Plist.parseDict(garbage) }.isFailure)
    check("XML without an end rejected", runCatching { Plist.parseDict("<plist><dict><key>a</key>".toByteArray()) }.isFailure)
    check("not a plist rejected", runCatching { Plist.parseDict("hello".toByteArray()) }.isFailure)
}

private fun testMachO() {
    println("-- Mach-O headers")
    fun probe(bytes: ByteArray) = MachO.probe(bytes.copyOf(4096), bytes.size)
    val thinArm = byteArrayOf(0xCF.toByte(), 0xFA.toByte(), 0xED.toByte(), 0xFE.toByte(), 0x0C, 0, 0, 1)
    val thinX86 = byteArrayOf(0xCF.toByte(), 0xFA.toByte(), 0xED.toByte(), 0xFE.toByte(), 0x07, 0, 0, 1)
    eq("thin arm64", probe(thinArm).describe(), "arm64")
    check("thin x86_64 has no arm64", !probe(thinX86).hasArm64 && probe(thinX86).isMachO)
    eq("thin x86_64", probe(thinX86).describe(), "x86_64")
    // Universal: x86_64 + arm64, 20-byte slice records.
    val fat = be32(0xCAFEBABE.toInt()) + be32(2) +
        be32(MachO.CPU_X86_64) + be32(3) + be32(0x4000) + be32(100) + be32(14) +
        be32(MachO.CPU_ARM64) + be32(0) + be32(0x8000) + be32(100) + be32(14)
    eq("universal", probe(fat).describe(), "x86_64 + arm64 (universal)")
    check("universal has arm64", probe(fat).hasArm64)
    val fatX86 = be32(0xCAFEBABE.toInt()) + be32(1) + be32(MachO.CPU_X86_64) + be32(3) + be32(0x4000) + be32(100) + be32(14)
    check("universal with x86_64 only has no arm64", probe(fatX86).isMachO && !probe(fatX86).hasArm64)
    // A Java class file starts with the same magic; its "count" is the class file version.
    val javaClass = be32(0xCAFEBABE.toInt()) + be32(52) + ByteArray(64)
    check("a Java class file is not Mach-O", !probe(javaClass).isMachO)
    check("a text file is not Mach-O", !probe("#!/bin/sh\necho".toByteArray()).isMachO)
    check("an empty file is not Mach-O", !MachO.probe(ByteArray(4096), 0).isMachO)
}

/** A bundle laid out as The Long Dark's: a Unity player whose Steam library is a plug-in. */
private fun testBundle(tmp: File) {
    println("-- a bundle")
    tmp.deleteRecursively()
    val app = File(tmp, "The Long Dark/tld.app")
    val exe = File(app, "Contents/MacOS/The Long Dark").apply { parentFile.mkdirs() }
    val arm = byteArrayOf(0xCF.toByte(), 0xFA.toByte(), 0xED.toByte(), 0xFE.toByte(), 0x0C, 0, 0, 1) + ByteArray(64)
    exe.writeBytes(arm)
    fun plist(version: String, extra: String = "") = File(app, "Contents/Info.plist").writeText(
        """<?xml version="1.0" encoding="UTF-8"?><plist version="1.0"><dict>
        <key>CFBundleExecutable</key><string>The Long Dark</string><key>CFBundleIdentifier</key><string>com.test.tld</string>
        <key>CFBundleShortVersionString</key><string>$version</string>$extra</dict></plist>""")
    plist("2.61")
    val b = MacBundles.inspect(app)
    eq("bundle id", b?.bundleId, "com.test.tld")
    eq("version", b?.version, "2.61")
    eq("executable", b?.executable?.name, "The Long Dark")
    eq("processors", b?.arch?.describe(), "arm64")
    eq("the .app's name when the list has none", b?.name, "tld")
    eq("no store", b?.store, "")
    plist("2.61", "<key>CFBundleName</key><string>TLD</string>")
    eq("the list's name", MacBundles.inspect(app)?.name, "TLD")
    File(app, "Contents/PlugIns/steam_api.bundle").mkdirs()
    eq("Steam by its plug-in", MacBundles.inspect(app)?.store, "Steam")
    check("Contents found in another case", MacBundles.child(app, "CONTENTS")?.isDirectory == true)

    // Found from the folder above, from itself and with another bundle beside it; nothing inside a bundle is taken.
    File(app, "Contents/Resources/inner.app/Contents").mkdirs()
    File(app, "Contents/Info.plist").copyTo(File(app, "Contents/Resources/inner.app/Contents/Info.plist"))
    eq("found from the folder above", MacBundles.scan(tmp).map { it.appDir }, listOf(app.absoluteFile))
    eq("found from itself", MacBundles.scan(app).map { it.appDir }, listOf(app.absoluteFile))
    val part = File(tmp, "The Long Dark/tld_dlc/wintermute/tld.app/Contents").apply { mkdirs() }
    File(app, "Contents/Info.plist").copyTo(File(part, "Info.plist"))
    eq("both parts found", MacBundles.scan(tmp).size, 2)

    exe.delete()
    eq("no executable", MacBundles.inspect(app)?.executable, null)
    File(app, "Contents/Info.plist").writeText("hello")
    eq("a broken list is no bundle", MacBundles.inspect(app), null)
    tmp.deleteRecursively()
}

/** A framework's links on a disk that has none: copies of what they point at. */
private fun testLinks(tmp: File) {
    println("-- links")
    tmp.deleteRecursively()
    fun file(path: String, size: Long) = BundleLinks.Item(path, false, size)
    fun dir(path: String) = BundleLinks.Item(path, true, 0)
    fun link(path: String, to: String) = BundleLinks.Item(path, false, 0, to)
    val items = listOf(dir("F.framework"), dir("F.framework/Versions"), dir("F.framework/Versions/A"), dir("F.framework/Versions/A/Resources"),
        file("F.framework/Versions/A/F", 5), file("F.framework/Versions/A/Resources/r.txt", 3),
        link("F.framework/Versions/Current", "A"), link("F.framework/F", "Versions/Current/F"), link("F.framework/Resources", "Versions/Current/Resources"),
        link("bad1", "/etc/hosts"), link("bad2", "../../x"), link("bad3", "nothing"), link("F.framework/loop", "."))
    val r = BundleLinks.resolve(items)
    eq("links followed", r.links.associate { it.path to it.target }, mapOf("F.framework/F" to "F.framework/Versions/A/F",
        "F.framework/Resources" to "F.framework/Versions/A/Resources", "F.framework/Versions/Current" to "F.framework/Versions/A"))
    eq("links refused", r.skipped.size, 4)
    eq("bytes of the copies", r.bytes, 5L + 3L + 8L)
    File(tmp, "F.framework/Versions/A/Resources").mkdirs()
    File(tmp, "F.framework/Versions/A/F").writeText("12345")
    File(tmp, "F.framework/Versions/A/Resources/r.txt").writeText("abc")
    repeat(2) { eq("copies made, run ${it + 1}", BundleLinks.materialize(tmp, r.links), emptyList<String>()) }
    eq("a file's copy", File(tmp, "F.framework/F").readText(), "12345")
    eq("a folder's copy", File(tmp, "F.framework/Versions/Current/Resources/r.txt").readText(), "abc")
    tmp.deleteRecursively()
}

fun main(args: Array<String>) {
    val work = File(args[0])
    testMachO()
    testGeneratedPlists(work)
    testBundle(File(work, "bundle"))
    testLinks(File(work, "links"))
    println("\n$checks checks, $failures failed")
    exitProcess(if (failures == 0) 0 else 1)
}
