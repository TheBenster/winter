package com.K1rAQu.Machlator

import kotlin.math.abs

/** Launch-time overrides only. Zero is the launcher's unlimited frame rate. */
class PowerPolicy(private val saver: Boolean) {
    fun fps(limit: Int) = if (saver && (limit == 0 || limit > 30)) 30 else limit
    fun turbo(requested: Int) = if (saver) 0 else requested
    fun heatGuard(enabled: Boolean) = saver || enabled

    // Keep the screen responsive at two refreshes per game frame when available.
    fun <T> display(modes: List<T>, hz: (T) -> Float): T? =
        if (saver) modes.minWithOrNull(compareBy<T> { abs(hz(it) - 60f) }.thenBy { hz(it) })
        else modes.maxByOrNull(hz)
}
