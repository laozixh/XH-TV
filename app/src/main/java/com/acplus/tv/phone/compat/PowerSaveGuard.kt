package com.acplus.tv.phone.compat

import android.content.Context
import android.util.Log
import com.acplus.tv.guard.GuardForegroundService

/**
 * The readable state of the vendor super-power-save quick-settings tile.
 *
 * Green is reserved for [BLOCKED]: the token is absent, the ADB permission is held, the keep-alive
 * service is running and this app has removed the tile at least once. [NO_TILE] is factual but
 * grey: the ROM does not expose the tile under a known name. [UNKNOWN] means the list could not be
 * inspected (unreadable, still using an unreadable `default` list), never "safe".
 */
enum class PowerSaveState {
    BLOCKED,
    TILE_PRESENT,
    NEEDS_PERMISSION,
    GUARD_OFF,
    NO_TILE,
    UNKNOWN,
}

data class PowerSaveReport(
    val state: PowerSaveState,
    val presentTokens: List<String>,
    val removedBefore: Boolean,
)

/**
 * Reads what the quick-settings tile guard actually achieved.
 *
 * The guard ([QsTileGuard]) removes the vendor super-power-save tile from
 * Settings.Secure.sysui_qs_tiles and keeps it out while [GuardForegroundService] runs. This reader
 * only reports facts about that mechanism; it does not hide or disable any vendor package.
 */
class PowerSaveGuard(private val context: Context) {
    fun read(): PowerSaveReport {
        val removedBefore = QsTileGuard.removedBefore(context)
        val stored = QsTileGuard.readList(context)
        if (stored == null) {
            Log.w(TAG, "quick-settings tile list is unreadable; power-save state is unknown")
            return PowerSaveReport(PowerSaveState.UNKNOWN, emptyList(), removedBefore)
        }
        val tokens = stored.tokens
        if (tokens == null) {
            Log.w(TAG, "quick-settings tile list depends on unknown defaults; state is unknown")
            return PowerSaveReport(PowerSaveState.UNKNOWN, emptyList(), removedBefore)
        }
        val present = tokens.filter { QsTileGuard.isSuperPowerSaveToken(it) }
        val permission = QsTileGuard.isPermissionGranted(context)
        val guardRunning = GuardForegroundService.isRunning()
        val state = powerSaveState(
            present = present.isNotEmpty(),
            permission = permission,
            guardRunning = guardRunning,
            removedBefore = removedBefore,
        )
        Log.i(
            TAG,
            "state=$state present=${present.joinToString(",")} permission=$permission " +
                "guard=$guardRunning removedBefore=$removedBefore",
        )
        return PowerSaveReport(state, present, removedBefore)
    }

    private companion object {
        const val TAG = "PowerSaveGuard"
    }
}

/**
 * The status row's honesty rule, kept pure so it can be tested:
 * - green ([PowerSaveState.BLOCKED]) requires the ADB permission, a running keep-alive and a
 *   successful removal in the past;
 * - a present tile is red unless the guard cannot act, in which case the reason is named;
 * - a device where no tile was ever seen is grey ([PowerSaveState.NO_TILE]), never green.
 */
internal fun powerSaveState(
    present: Boolean,
    permission: Boolean,
    guardRunning: Boolean,
    removedBefore: Boolean,
): PowerSaveState = when {
    present && !permission -> PowerSaveState.NEEDS_PERMISSION
    present && !guardRunning -> PowerSaveState.GUARD_OFF
    present -> PowerSaveState.TILE_PRESENT
    !permission && removedBefore -> PowerSaveState.NEEDS_PERMISSION
    removedBefore && !guardRunning -> PowerSaveState.GUARD_OFF
    removedBefore -> PowerSaveState.BLOCKED
    else -> PowerSaveState.NO_TILE
}