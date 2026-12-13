package com.K1rAQu.Machlator

/**
 * What cancelling a download does, and what becomes of the download when its worker ends. No Android classes: checked by
 * the PC test (tests/test_library/run_store_logic_test.py).
 *
 * A download at work (PREPARING, RUNNING) cannot stop at once: the worker ends at its next chunk or file.
 */
object DownloadControl {
    enum class Phase { QUEUED, PREPARING, RUNNING, PAUSED, FAILED }
    enum class Cross { DISCARD_NOW, STOP_THEN_DISCARD, NONE }
    enum class After { KEEP, DISCARD, INSTALLED }

    fun working(p: Phase) = p == Phase.RUNNING || p == Phase.PREPARING

    /** The cross: a download that is not at work goes now; one at work is stopped first and then goes. */
    fun cross(p: Phase, discarding: Boolean): Cross = when {
        discarding -> Cross.NONE
        working(p) -> Cross.STOP_THEN_DISCARD
        else -> Cross.DISCARD_NOW
    }

    /** The worker ended; [installed]: the game was installed (then a cancel that came too late does not delete it). */
    fun afterWorker(installed: Boolean, discarding: Boolean): After = when {
        installed -> After.INSTALLED
        discarding -> After.DISCARD
        else -> After.KEEP
    }

    /**
     * Which files a cancelled download deletes, as paths inside its folder. [planned]: the files the store's list names
     * (null when the list is not loaded); [createdByDownload]: the folder did not exist before the download made it,
     * null when that is not known (its folder is then the one the launcher named after the game). Returns null for "the whole folder", else the
     * files of the store's list: never anything else in a folder that was there before.
     */
    fun filesToDelete(planned: List<String>?, createdByDownload: Boolean?): List<String>? = when {
        createdByDownload == true -> null
        planned != null -> planned.filter { it.isNotEmpty() && !it.startsWith("/") && it.split('/').none { s -> s == ".." } }
        createdByDownload == null -> null
        else -> emptyList()
    }
}
