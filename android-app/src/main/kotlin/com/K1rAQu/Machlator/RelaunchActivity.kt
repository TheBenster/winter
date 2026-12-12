package com.K1rAQu.Machlator

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File

/**
 * The next game run a game asked for before it quit (MachlatorJni.launchApp; fork addition, 2026-12-12): The Long
 * Dark's WINTERMUTE is its own .app, which the main game starts ("open X.app") and then quits. This screen lives in the
 * app's main process: it waits until the old game process is gone (one game process at a time) and starts the game
 * screen with the new bundle. It shows only the black of the game theme meanwhile.
 */
class RelaunchActivity : Activity() {
    companion object {
        const val EXTRA_TARGET = "relaunch_target"
        const val EXTRA_OLD_PID = "relaunch_old_pid"
        private const val WAIT_MS = 30_000L
        private const val POLL_MS = 250L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var startedAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startedAt = System.currentTimeMillis()
        handler.post(::poll)
    }

    private fun poll() {
        val pid = intent.getIntExtra(EXTRA_OLD_PID, 0)
        val alive = pid > 0 && File("/proc/$pid").exists()
        if (alive && System.currentTimeMillis() - startedAt < WAIT_MS) {
            handler.postDelayed(::poll, POLL_MS)
            return
        }
        @Suppress("DEPRECATION")
        val target = intent.getParcelableExtra<Intent>(EXTRA_TARGET)
        if (target != null && !alive) {
            Log.i("MLR_FW", "RelaunchActivity: process $pid ended, starting ${target.getStringExtra(GameActivity.EXTRA_APP_BUNDLE)}")
            startActivity(target)
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        } else {
            Log.w("MLR_FW", "RelaunchActivity: process $pid still runs after ${WAIT_MS / 1000} s: nothing started")
        }
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
