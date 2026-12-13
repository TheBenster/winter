package com.K1rAQu.Machlator

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/**
 * Which network the downloads from Steam may use. A mobile network
 * (TRANSPORT_CELLULAR) or any metered one (no NET_CAPABILITY_NOT_METERED: a phone's hotspot, a capped Wi-Fi) is used
 * only when the player allowed it (the launcher asks, off by default). Otherwise a download waits for Wi-Fi: it is
 * paused - the journal keeps what is on disk - and goes on by itself when such a network is there ([StoreJob.networkChanged]).
 */
object StoreNet {
    private const val KEY_ALLOW_MOBILE = "store_allow_mobile_data"
    @Volatile private var watching = false
    @Volatile private var lastSeen = ""

    private fun log(line: String) = StoreLog.i("MLR_STORE", line)
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(LogStorage.PREFS_NAME, Context.MODE_PRIVATE)

    fun allowMobile(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ALLOW_MOBILE, false)

    fun setAllowMobile(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_ALLOW_MOBILE, on).apply()
        log("network: downloading over a mobile or metered network ${if (on) "allowed" else "not allowed"} by the player")
        StoreJob.networkChanged(ctx)
    }

    /** Whether the network in use is mobile or metered; null when there is no network with internet. */
    fun metered(ctx: Context): Boolean? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val n = cm.activeNetwork ?: return null
        val c = cm.getNetworkCapabilities(n) ?: return null
        return meteredOf(c)
    }

    private fun meteredOf(c: NetworkCapabilities): Boolean? {
        if (!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null
        return c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** A download may not start or go on now: the network is mobile or metered and the player did not allow that. */
    fun blocked(ctx: Context): Boolean = metered(ctx) == true && !allowMobile(ctx)

    private fun describe(c: NetworkCapabilities?): String {
        if (c == null) return "none"
        val kind = listOfNotNull(
            "wifi".takeIf { c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) },
            "cellular".takeIf { c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) },
            "ethernet".takeIf { c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) },
            "vpn".takeIf { c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) },
        ).joinToString("+").ifEmpty { "other" }
        return "$kind, ${if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) "not metered" else "metered"}"
    }

    /** Follows the default network for as long as the process lives (registered once). */
    fun watch(ctx: Context) {
        if (watching) return
        val app = ctx.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        watching = true
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = seen(app, describe(caps))
                override fun onLost(network: Network) = seen(app, describe(null))
            })
        }.onFailure { watching = false; log("network: cannot follow the network: $it") }
    }

    private fun seen(app: Context, what: String) {
        // Capabilities are told again for small changes (signal strength): only a change of kind is acted on.
        if (what == lastSeen) return
        lastSeen = what
        log("network: now $what; downloads over mobile or metered networks ${if (allowMobile(app)) "allowed" else "not allowed"}")
        StoreJob.networkChanged(app)
    }
}
