// PC probe of the launcher's Steam session (android-app/.../SteamSession.kt). Talks to the real Steam network.
//
// Without arguments beyond app ids: signs on anonymously (no account) and prints what Steam says about those apps -
// which have a macOS build. With "qr" as the first argument: signs in with a QR code
// (the address to turn into a code is printed and written to the given file) and lists the account's own apps.
//
// Arguments: <app id>...   |   qr <file for the QR address>

import com.K1rAQu.Machlator.SteamSession
import java.io.File
import kotlin.system.exitProcess

fun show(g: SteamSession.Game) {
    println("${g.appId}  ${g.name}  [${g.type}]  oslist=${g.osList}  mac=${g.hasMac}")
    if (System.getenv("STEAM_PROBE_DEPOTS") != null) for (d in g.depots) println("      depot ${d.id}  os=${d.os.ifEmpty { "-" }} arch=${d.arch.ifEmpty { "-" }} lang=${d.language.ifEmpty { "-" }} manifest=${d.manifestId} dlc=${d.dlcAppId} ${d.bytes} bytes")
}

fun main(args: Array<String>) {
    val s = SteamSession { println(it) }
    if (!s.connect()) { println("FAIL  no connection to Steam"); exitProcess(1) }
    println("connected")
    if (args.firstOrNull() == "qr") {
        val signed = s.signInWithQr("Winter test") { url -> println("QR address: $url"); File(args[1]).writeText(url) }
        if (signed == null) { println("FAIL  not signed in"); exitProcess(1) }
        println("signed in as an account; logging on")
        val r = s.logOn(signed.account, signed.refreshToken)
        println("logon: $r")
        if (r != "OK") exitProcess(1)
        val all = s.ownedApps()
        val mac = all.filter { it.type.equals("game", true) && it.hasMac }
        println("${all.size} apps, ${all.count { it.type.equals("game", true) }} games, ${mac.size} with a macOS build")
        mac.sortedBy { it.name }.forEach(::show)
    } else {
        val r = s.logOnAnonymous()
        println("anonymous logon: $r")
        if (r != "OK") exitProcess(1)
        val got = s.describe(args.map { it.toInt() })
        got.forEach(::show)
        println("${got.size} of ${args.size} apps described")
        if (got.size != args.size) { s.close(); exitProcess(1) }
    }
    s.close()
    exitProcess(0)
}
