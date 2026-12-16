package com.planyourtv.web

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log

/**
 * The name a TV offers its local pages, so the parent shell can label a saved device with the
 * TV's own name instead of a numbered default after the QR code is long gone.
 *
 * The name a person gave the TV (Android's "device name") comes first. Many TVs leave it
 * unset, so the firmware model is the fallback, with the underscores firmware uses turned
 * into spaces — the same shape the Aerial page shows. The manufacturer is the last resort
 * for a firmware that reports no model at all. A blank answer is explicit: the shell keeps
 * its own default name rather than inventing one.
 */
object TvDisplayName {
    private const val TAG = "TvDisplayName"

    /** `Settings.Global.DEVICE_NAME` (API 25) by value, so the read works on every TV. */
    private const val DEVICE_NAME_KEY = "device_name"

    /** Long enough for any real name, short enough for a one-line field on the phone. */
    private const val MAX_LENGTH = 64

    fun of(context: Context): String = choose(
        configured = runCatching {
            Settings.Global.getString(context.contentResolver, DEVICE_NAME_KEY)
        }.getOrNull(),
        model = Build.MODEL,
        manufacturer = Build.MANUFACTURER,
    )

    /** The precedence above, as a pure choice, so every source is testable. */
    internal fun choose(configured: String?, model: String?, manufacturer: String?): String {
        val userSet = configured?.trim().orEmpty()
        val firmwareModel = model?.replace('_', ' ')?.trim().orEmpty()
        val maker = manufacturer?.trim().orEmpty()
        val (name, source) = when {
            userSet.isNotEmpty() -> userSet to "settings"
            firmwareModel.isNotEmpty() -> firmwareModel to "model"
            else -> maker to "manufacturer"
        }
        // The name may identify the household; only where it came from reaches the log.
        Log.i(TAG, "tv name source=$source")
        return name.take(MAX_LENGTH)
    }
}