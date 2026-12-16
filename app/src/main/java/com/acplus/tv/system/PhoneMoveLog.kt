package com.acplus.tv.system

import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * Diagnostics for the phone's finger drag (reported on a vivo phone, 2026-12-04: an icon carried
 * towards the top of the screen stops there and cannot be put into the dock row). One tag,
 * `PhoneMove`, so `adb logcat -s PhoneMove` shows the whole gesture without the rest of logcat:
 * the pick-up with its geometry, throttled positions, every edge-scroll decision, and the release
 * or cancel. Each line starts with the uptime, so a gesture that stops reporting reads at once.
 *
 * A drag reports one MOVE per frame; [throttled] keeps those to a readable rate while state
 * changes (blocked on a row, dwell started, scroll applied) still go through [i]. The lines are
 * temporary; remove them together with the fix.
 */
object PhoneMoveLog {
    private const val TAG = "PhoneMove"
    private val last = ConcurrentHashMap<String, Long>()

    fun i(message: String) {
        val line = "${SystemClock.uptimeMillis()} $message"
        Log.i(TAG, line)
        // Vivo (like some TV firmwares) prints nothing from apps to logcat; DiagLog keeps the
        // line in the in-memory ring buffer that `dumpsys activity <component>` prints.
        DiagLog.i("$TAG $line")
    }

    /** At most one line per [windowMs] per [key]. */
    fun throttled(key: String, windowMs: Long, message: () -> String) {
        val now = SystemClock.uptimeMillis()
        val before = last.put(key, now)
        if (before != null && now - before < windowMs) return
        i(message())
    }
}