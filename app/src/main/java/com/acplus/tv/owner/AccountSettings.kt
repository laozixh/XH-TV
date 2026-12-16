package com.acplus.tv.owner

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.acplus.tv.ProductTraits
import com.acplus.tv.phone.compat.RouteKey
import com.acplus.tv.phone.compat.SettingsRoute
import com.acplus.tv.phone.compat.VendorCatalog
import com.acplus.tv.phone.compat.VendorProbe
import com.acplus.tv.system.SystemProbe

/**
 * Opens the system account settings screen from the uninstall-protection page.
 *
 * Device-owner setup refuses to run while user 0 has any account, and the in-app keep-alive
 * account is one of them, so the page has to take the parent straight to the screen where the
 * accounts can be reviewed. Every branch says exactly which screen opened; nothing is launched
 * as a guess and a failed launch is reported instead of being swallowed.
 */
object AccountSettings {
    private const val TAG = "AccountSettings"

    sealed interface Result {
        /** The system account screen itself opened. */
        data object AccountsPage : Result

        /** General settings opened; the parent still has to navigate to the account entry. */
        data object SystemSettings : Result

        data class Failed(val cause: Throwable?) : Result
    }

    /**
     * Result of one explicit account entry on the uninstall-protection page.
     *
     * The system-account row first opens the phone maker's account center. When that center is
     * unavailable or refuses to start, the system account page opens instead so the parent can
     * still verify the account state by hand; [OpenedSystemAccounts] makes that switch explicit
     * to the caller, which shows a note. A failed fallback is still reported as [Failed].
     */
    sealed interface EntryResult {
        data object Opened : EntryResult

        /** The vendor center was unavailable; the system account page opened instead. */
        data object OpenedSystemAccounts : EntryResult

        data class Failed(val cause: Throwable?) : EntryResult
    }

    fun open(context: Context): Result =
        if (ProductTraits.isPhone) openPhone(context) else openTv(context)

    /**
     * Opens the phone maker's own account center.
     *
     * The route is resolved from the shipped vendor table and never from the account state: a
     * logged-out account is exactly when the parent still needs the screen to verify by hand.
     * When the firmware has no verified route, the vendor center refuses to start, or a vendor
     * bridge such as Honor's closes itself immediately (handled by the caller), the system
     * account page opens instead and the switch is reported as [EntryResult.OpenedSystemAccounts]
     * so the page can explain it. A catalog read failure stays a [EntryResult.Failed]: that is a
     * broken app asset, not a device adaptation issue.
     */
    fun openVendorAccountCenter(context: Context): EntryResult {
        if (!ProductTraits.isPhone) {
            Log.i(TAG, "the TV has no vendor account center; opening the system account page")
            return fallbackToSystemAccounts(context)
        }
        val probe = try {
            VendorProbe(context, VendorCatalog.load(context.assets))
        } catch (e: Exception) {
            Log.e(TAG, "phone vendor catalog could not be read", e)
            return EntryResult.Failed(e)
        }
        val profile = probe.profileFor()
        when (val route = probe.resolve(profile, RouteKey.ACCOUNTS)) {
            is SettingsRoute.Available -> {
                if (probe.start(route.intent)) return EntryResult.Opened
                Log.w(
                    TAG,
                    "vendor ${profile.vendor.id} account center refused to start; " +
                        "opening the system account page",
                )
            }
            is SettingsRoute.Unavailable -> Log.i(
                TAG,
                "vendor ${profile.vendor.id} has no account route (${route.reason}); " +
                    "opening the system account page",
            )
        }
        return fallbackToSystemAccounts(context)
    }

    private fun fallbackToSystemAccounts(context: Context): EntryResult =
        when (val result = openSystemAccounts(context)) {
            EntryResult.Opened -> {
                Log.i(TAG, "opened the system account page as the vendor-center fallback")
                EntryResult.OpenedSystemAccounts
            }
            is EntryResult.Failed -> result
            EntryResult.OpenedSystemAccounts -> result
        }

    /**
     * Opens the TV's own settings app. On a TV the maker's account center is the settings app, so
     * the system-account row goes here while the ordinary-account row goes to the account list.
     */
    fun openSystemSettings(context: Context): EntryResult = try {
        SystemProbe.startSettingsIntent(context, SystemProbe.settingsIntent(context))
        EntryResult.Opened
    } catch (e: Exception) {
        Log.e(TAG, "the TV settings app could not be opened", e)
        EntryResult.Failed(e)
    }

    /**
     * Opens the system page that lists ordinary user accounts. There is deliberately no fallback
     * to general settings: on the page this entry promises the account list, and a firmware that
     * does not answer ACTION_SYNC_SETTINGS is reported as a failure instead.
     */
    fun openSystemAccounts(context: Context): EntryResult {
        val sync = Intent(Settings.ACTION_SYNC_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val resolved = context.packageManager.resolveActivity(sync, 0)?.activityInfo
        if (resolved == null) {
            Log.i(TAG, "no screen answers ${Settings.ACTION_SYNC_SETTINGS}")
            return EntryResult.Failed(null)
        }
        if (!resolved.exported) {
            Log.e(
                TAG,
                "account screen ${resolved.packageName}/${resolved.name} is not exported",
            )
            return EntryResult.Failed(SecurityException("account screen is not exported"))
        }
        return try {
            context.startActivity(sync)
            Log.i(TAG, "opened the system account screen ${resolved.packageName}/${resolved.name}")
            EntryResult.Opened
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "account screen ${resolved.packageName}/${resolved.name} did not start", e)
            EntryResult.Failed(e)
        } catch (e: SecurityException) {
            Log.e(TAG, "account screen ${resolved.packageName}/${resolved.name} refused to start", e)
            EntryResult.Failed(e)
        }
    }

    /**
     * AOSP TvSettings exposes its AccountActivity for ACTION_SYNC_SETTINGS, so a TV usually lands
     * on accounts directly. Firmware whose settings app lacks that screen gets its own settings
     * app (including the vendor-specific entries SystemState knows) instead.
     */
    private fun openTv(context: Context): Result {
        val sync = Intent(Settings.ACTION_SYNC_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val resolved = context.packageManager.resolveActivity(sync, 0)?.activityInfo
        if (resolved != null && resolved.exported) {
            return try {
                context.startActivity(sync)
                Log.i(TAG, "opened the TV account screen ${resolved.packageName}/${resolved.name}")
                Result.AccountsPage
            } catch (e: ActivityNotFoundException) {
                Log.e(TAG, "account screen ${resolved.packageName}/${resolved.name} did not start", e)
                Result.Failed(e)
            } catch (e: SecurityException) {
                Log.e(TAG, "account screen ${resolved.packageName}/${resolved.name} refused to start", e)
                Result.Failed(e)
            }
        }
        Log.i(TAG, "no TV screen answers ${Settings.ACTION_SYNC_SETTINGS}; opening the settings app")
        return try {
            SystemProbe.startSettingsIntent(context, SystemProbe.settingsIntent(context))
            Result.SystemSettings
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "the TV settings app did not start", e)
            Result.Failed(e)
        } catch (e: SecurityException) {
            Log.e(TAG, "the TV settings app refused to start", e)
            Result.Failed(e)
        }
    }

    /**
     * A measured vendor account center is used when the shipped table has one. Huawei has no
     * verified route yet and the generic Android page then opens; a table that cannot be read is
     * reported, never treated as "no route".
     */
    private fun openPhone(context: Context): Result {
        val probe = try {
            VendorProbe(context, VendorCatalog.load(context.assets))
        } catch (e: Exception) {
            Log.e(TAG, "phone vendor catalog could not be read", e)
            return Result.Failed(e)
        }
        val profile = probe.profileFor()
        when (val route = probe.resolve(profile, RouteKey.ACCOUNTS)) {
            is SettingsRoute.Available -> {
                if (probe.start(route.intent)) return Result.AccountsPage
                return Result.Failed(null)
            }
            is SettingsRoute.Unavailable -> Log.i(
                TAG,
                "vendor ${profile.vendor.id} has no account route (${route.reason}); " +
                    "opening the generic account page",
            )
        }

        val sync = Intent(Settings.ACTION_SYNC_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (startable(context, sync)) return launch(context, sync, Result.AccountsPage)

        val settings = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (startable(context, settings)) return launch(context, settings, Result.SystemSettings)

        Log.e(
            TAG,
            "no account or settings screen resolves on ${Build.MANUFACTURER} ${Build.MODEL}",
        )
        return Result.Failed(null)
    }

    private fun startable(context: Context, intent: Intent): Boolean {
        val info = context.packageManager.resolveActivity(intent, 0)?.activityInfo ?: return false
        return info.exported
    }

    private fun launch(context: Context, intent: Intent, result: Result): Result = try {
        context.startActivity(intent)
        Log.i(TAG, "opened ${intent.action}")
        result
    } catch (e: ActivityNotFoundException) {
        Log.e(TAG, "no activity starts ${intent.action}", e)
        Result.Failed(e)
    } catch (e: SecurityException) {
        Log.e(TAG, "the activity for ${intent.action} refused to start", e)
        Result.Failed(e)
    }
}