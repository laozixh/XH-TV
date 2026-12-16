package com.acplus.tv.owner

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.util.Log
import com.acplus.tv.MainActivity

/**
 * Reads and changes the optional device-owner state.
 *
 * Device owner is the only mode that can stop a normal uninstall on both phones and TVs. A
 * profile owner (what Shizuku-style setup gives an app on some phones) can block uninstall of
 * this app too, while device admin alone cannot. The UI shows the exact level rather than
 * treating every admin as "protected".
 */
object OwnerStatus {
    private const val TAG = "OwnerStatus"

    enum class Level { NONE, ADMIN, PROFILE_OWNER, DEVICE_OWNER }

    data class Snapshot(
        val level: Level,
        val ownAccountCount: Int,
        val accountsReadable: Boolean,
        val otherAccounts: List<OwnerAccounts.Entry>,
        val otherAccountsReadable: Boolean,
        val canEnumerateAllAccounts: Boolean,
        val otherAdmins: List<ComponentName>,
        val uninstallBlocked: Boolean,
        val homeDefault: Boolean,
        val revivalSuspended: Boolean,
    )

    fun component(context: Context): ComponentName = ComponentName(context, OwnerAdminReceiver::class.java)

    fun level(context: Context): Level {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return when {
            dpm.isDeviceOwnerApp(context.packageName) -> Level.DEVICE_OWNER
            dpm.isProfileOwnerApp(context.packageName) -> Level.PROFILE_OWNER
            dpm.isAdminActive(component(context)) -> Level.ADMIN
            else -> Level.NONE
        }
    }

    fun read(context: Context): Snapshot {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val own = component(context)
        val level = level(context)
        val accounts = OwnerAccounts.ownAccounts(context)
        val visible = OwnerAccounts.visibleAccounts(context)
        val otherAdmins = dpm.activeAdmins.orEmpty().filter { it != own }
        val blocked = when (level) {
            Level.DEVICE_OWNER, Level.PROFILE_OWNER ->
                dpm.isUninstallBlocked(own, context.packageName)
            Level.ADMIN, Level.NONE -> false
        }
        return Snapshot(
            level = level,
            ownAccountCount = accounts.getOrNull()?.size ?: 0,
            accountsReadable = accounts.isSuccess,
            otherAccounts = visible.getOrNull().orEmpty().filterNot { it.own },
            otherAccountsReadable = visible.isSuccess,
            canEnumerateAllAccounts = OwnerAccounts.canEnumerateAll(context),
            otherAdmins = otherAdmins,
            uninstallBlocked = blocked,
            homeDefault = homeDefaultIsSelf(context),
            revivalSuspended = OwnerAccounts.isRevivalSuspended(context),
        )
    }

    /**
     * True when the system currently resolves the HOME intent to this app. State is read from
     * the package manager rather than a local flag, so a preference changed in system settings
     * is reflected instead of being overwritten by a stale cache.
     */
    fun homeDefaultIsSelf(context: Context): Boolean {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .addCategory(Intent.CATEGORY_DEFAULT)
        val resolved = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
        return resolved?.activityInfo?.packageName == context.packageName
    }

    /**
     * Makes this app the persistent Home handler, or releases it. Device owner only.
     *
     * A persistent preferred activity cannot be read back directly, so the requested state is
     * verified through [homeDefaultIsSelf] and a mismatch throws: releasing cannot undo a Home
     * choice the user made in system settings, and pretending it did would be a silent no-op.
     */
    fun setHomeDefault(context: Context, enabled: Boolean) {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = component(context)
        if (!dpm.isDeviceOwnerApp(context.packageName)) {
            throw IllegalStateException("Default Home requires device owner")
        }
        if (enabled) {
            val filter = IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addCategory(Intent.CATEGORY_DEFAULT)
            }
            dpm.addPersistentPreferredActivity(admin, filter, ComponentName(context, MainActivity::class.java))
        } else {
            dpm.clearPackagePersistentPreferredActivities(admin, context.packageName)
        }
        val actual = homeDefaultIsSelf(context)
        Log.i(TAG, "setHomeDefault enabled=$enabled actual=$actual")
        if (actual != enabled) {
            throw IllegalStateException("Default Home did not change: wanted $enabled, resolved $actual")
        }
    }

    fun setUninstallBlocked(context: Context, blocked: Boolean) {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        dpm.setUninstallBlocked(component(context), context.packageName, blocked)
    }

    /**
     * True when this system is known to make device-owner removal impossible.
     *
     * Clearing a device owner disables override APNs before the owner record is deleted. TV
     * firmware that declares the telephony feature without shipping a telephony provider makes
     * that step throw, and the framework then aborts before the owner is cleared, so no public
     * API can remove the owner on such firmware. Super control must not be set up there.
     *
     * Only a missing provider counts as unsupported. Permission errors mean a provider exists
     * and removal is unaffected.
     */
    fun removalUnsupported(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val pm = context.packageManager
        if (!pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) return false
        val client = try {
            context.contentResolver.acquireContentProviderClient(Uri.parse("content://telephony/carriers"))
        } catch (t: Throwable) {
            Log.w(TAG, "telephony provider check failed; assuming removal works", t)
            return false
        }
        if (client == null) {
            Log.w(TAG, "telephony feature declared but no telephony provider exists")
            return true
        }
        client.close()
        return false
    }

    /**
     * Gives up the level this app currently holds, leaving Home Guard and everything else in
     * place. This exists so the optional step can be undone without a factory reset.
     *
     * A device owner blocks normal uninstall, so this path has to be reliable, not just
     * best-effort. Order follows the phone guardian's hardened uninstall flow:
     * lift uninstall blocking and user restrictions first (both need the owner role still
     * active), then clear device owner, profile owner and the admin role in independent steps.
     * Every step is logged with its real exception; the caller only sees a generic message.
     */
    fun clearOwner(context: Context) {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val own = component(context)
        val pkg = context.packageName
        val initial = level(context)
        Log.i(TAG, "clearOwner start: level=$initial adminActive=${dpm.isAdminActive(own)}")
        if (initial == Level.NONE) return

        val failures = mutableListOf<Throwable>()

        // 1. Lift uninstall blocking while the owner role is still valid.
        if (initial == Level.DEVICE_OWNER || initial == Level.PROFILE_OWNER) {
            try {
                if (dpm.isUninstallBlocked(own, pkg)) {
                    dpm.setUninstallBlocked(own, pkg, false)
                    Log.i(TAG, "uninstall blocking lifted")
                }
            } catch (t: Throwable) {
                failures += t
                Log.e(TAG, "failed to lift uninstall blocking", t)
            }
        }

        // 2. Clear restrictions we may have applied while the admin can still change them.
        //    Clearing them after the owner role is gone would fail.
        if (dpm.isAdminActive(own)) {
            clearUserRestriction(dpm, own, UserManager.DISALLOW_SAFE_BOOT, failures)
            clearUserRestriction(dpm, own, UserManager.DISALLOW_ADD_USER, failures)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                clearUserRestriction(dpm, own, UserManager.DISALLOW_USER_SWITCH, failures)
                clearUserRestriction(dpm, own, UserManager.DISALLOW_DEBUGGING_FEATURES, failures)
                clearUserRestriction(dpm, own, UserManager.DISALLOW_CONFIG_DATE_TIME, failures)
                clearUserRestriction(dpm, own, UserManager.DISALLOW_INSTALL_APPS, failures)
            }
        }

        // 3. Device owner. A failure here keeps the app un-uninstallable, so it must be logged.
        if (dpm.isDeviceOwnerApp(pkg)) {
            try {
                dpm.clearDeviceOwnerApp(pkg)
                Log.i(TAG, "device owner cleared")
            } catch (t: Throwable) {
                failures += t
                Log.e(TAG, "clearDeviceOwnerApp failed", t)
            }
        }

        // 4. Profile owner: device-owner setup also assigns it unless it used
        //    --device-owner-only, and leaving it in place still blocks uninstall.
        if (dpm.isProfileOwnerApp(pkg)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    dpm.clearProfileOwner(own)
                    Log.i(TAG, "profile owner cleared")
                } catch (t: Throwable) {
                    failures += t
                    Log.e(TAG, "clearProfileOwner failed", t)
                }
            } else {
                val t = IllegalStateException("Clearing a profile owner requires Android 7.0 or newer")
                failures += t
                Log.e(TAG, "profile owner cannot be cleared", t)
            }
        }

        // 5. Device admin. An owner must stay an active admin, so removeActiveAdmin returns
        //    without doing anything while the owner role is still there; verify instead of
        //    logging success unconditionally.
        if (dpm.isAdminActive(own)) {
            try {
                dpm.removeActiveAdmin(own)
                if (dpm.isAdminActive(own)) {
                    Log.w(TAG, "device admin still active; owners keep their admin role")
                } else {
                    Log.i(TAG, "device admin removed")
                }
            } catch (t: Throwable) {
                failures += t
                Log.e(TAG, "removeActiveAdmin failed", t)
            }
        }

        // 6. Verify: a remaining role must surface instead of looking like success.
        val remaining = level(context)
        Log.i(TAG, "clearOwner end: level=$remaining failures=${failures.size}")
        if (remaining != Level.NONE) {
            val error = IllegalStateException("Super control is still active: $remaining")
            failures.forEach(error::addSuppressed)
            throw error
        }
    }

    private fun clearUserRestriction(
        dpm: DevicePolicyManager,
        admin: ComponentName,
        restriction: String,
        failures: MutableList<Throwable>,
    ) {
        try {
            // Removing a restriction that was never set is a no-op; no pre-check so this
            // stays available on Android 5.0 where getUserRestrictions does not exist.
            dpm.clearUserRestriction(admin, restriction)
            Log.i(TAG, "cleared user restriction $restriction")
        } catch (t: Throwable) {
            failures += t
            Log.e(TAG, "failed to clear user restriction $restriction", t)
        }
    }
}
