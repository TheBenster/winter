// PC test of two Android-free pieces of the launcher:
//  - DownloadControl: what the cross of a download does, and which files a cancelled download deletes;
//  - TlsNames: host names in certificates.
// Run by tests/test_library/run_store_logic_test.py.

import com.K1rAQu.Machlator.DownloadControl
import com.K1rAQu.Machlator.DownloadControl.Phase
import com.K1rAQu.Machlator.TlsNames

private var failures = 0
private var checks = 0

private fun check(what: String, ok: Boolean, detail: String = "") {
    checks++
    if (ok) println("ok   $what") else { failures++; println("FAIL $what ${if (detail.isNotEmpty()) "-- $detail" else ""}") }
}

private fun <T> eq(what: String, got: T, want: T) = check(what, got == want, "got <$got>, want <$want>")

fun downloadControlTests() {
    // The cross: now for what does not run; stop first, then remove, for what runs.
    eq("cross running", DownloadControl.cross(Phase.RUNNING, false), DownloadControl.Cross.STOP_THEN_DISCARD)
    eq("cross preparing", DownloadControl.cross(Phase.PREPARING, false), DownloadControl.Cross.STOP_THEN_DISCARD)
    eq("cross paused", DownloadControl.cross(Phase.PAUSED, false), DownloadControl.Cross.DISCARD_NOW)
    eq("cross failed", DownloadControl.cross(Phase.FAILED, false), DownloadControl.Cross.DISCARD_NOW)
    eq("cross queued", DownloadControl.cross(Phase.QUEUED, false), DownloadControl.Cross.DISCARD_NOW)
    eq("cross twice", DownloadControl.cross(Phase.RUNNING, true), DownloadControl.Cross.NONE)
    // The worker ends.
    eq("ended, cancelled", DownloadControl.afterWorker(installed = false, discarding = true), DownloadControl.After.DISCARD)
    eq("ended, paused", DownloadControl.afterWorker(false, false), DownloadControl.After.KEEP)
    eq("ended installed, cancel too late", DownloadControl.afterWorker(true, true), DownloadControl.After.INSTALLED)
    // What a cancel deletes: never anything but the store's files in a folder that was there before.
    eq("own folder: all", DownloadControl.filesToDelete(listOf("A.app/x"), createdByDownload = true), null)
    eq("folder was there: the list", DownloadControl.filesToDelete(listOf("A.app/x", "A.app/y"), false), listOf("A.app/x", "A.app/y"))
    eq("folder was there, no list: nothing", DownloadControl.filesToDelete(null, false), emptyList<String>())
    eq("unknown, list known: the list", DownloadControl.filesToDelete(listOf("a"), null), listOf("a"))
    eq("unknown, no list: the folder", DownloadControl.filesToDelete(null, null), null)
    eq("paths leaving the folder dropped", DownloadControl.filesToDelete(listOf("../x", "/etc/y", "a/../../z", "ok/f"), false), listOf("ok/f"))
}

fun tlsNameTests() {
    // RFC 6125 name matching of the game's SecTrust checks (HostNet.verifyChain).
    check("exact", TlsNames.patternMatches("api.example.dev", "API.Example.dev"))
    check("wildcard one label", TlsNames.patternMatches("*.example.dev", "api.example.dev"))
    check("wildcard not the bare domain", !TlsNames.patternMatches("*.example.dev", "example.dev"))
    check("wildcard not two labels", !TlsNames.patternMatches("*.example.dev", "a.b.example.dev"))
    check("wildcard too wide", !TlsNames.patternMatches("*.com", "example.com"))
    check("other host", !TlsNames.patternMatches("api.example.dev", "api.example.dev.evil.com"))
    check("trailing dot", TlsNames.patternMatches("api.example.dev.", "api.example.dev"))
    check("empty", !TlsNames.patternMatches("", "a.b"))
    eq("empty der not apple root", TlsNames.appleRootTrustName(ByteArray(0)), null)
    eq("arbitrary der not apple root", TlsNames.appleRootTrustName(byteArrayOf(0x30, 0x03, 0x01, 0x01, 0x00)), null)
}

fun main() {
    downloadControlTests()
    tlsNameTests()
    println("\n$checks checks, $failures failed")
    if (failures > 0) kotlin.system.exitProcess(1)
}
