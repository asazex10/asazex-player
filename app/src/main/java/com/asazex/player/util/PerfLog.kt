package com.asazex.player.util

import android.util.Log

/**
 * v3.8 speed timing logs. Debug-only: [ENABLED] is a const false in
 * the shipped build, so Log.d calls are stripped by the compiler
 * and cost nothing on the user's phone. Flip to true locally to see
 * startup / list-load timings in logcat (tag "NSPerf").
 */
object PerfLog {
    const val ENABLED = false
    private const val TAG = "NSPerf"

    fun log(message: String) {
        if (ENABLED) Log.d(TAG, message)
    }

    inline fun <T> timed(label: String, block: () -> T): T {
        if (!ENABLED) return block()
        val start = System.nanoTime()
        val result = block()
        log("$label ${(System.nanoTime() - start) / 1_000_000}ms")
        return result
    }
}
