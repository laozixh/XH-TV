package com.acplus.tv.guard

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.acplus.tv.ProductTraits
import com.acplus.tv.phone.nav.PhoneNavigation
import com.acplus.tv.phone.nav.PhoneNavigationState

/**
 * Whether Home can come back after standby or a restart. Read-only: the status page and the
 * first-install prompt only report what they find, and the system settings pages do the changing.
 *
 * The guard being listed in accessibility is not proof that Android bound it: after an update
 * Android keeps the list entry but may never bind the new version. [guardRunning] is the authority
 * for that, and the Home status alone is not enough either: Aerial can be the default home while
 * the guard is dead.
 */
data class GuardHealth(
    /** The system resolves Home to PlanYourTV. Null when PackageManager could not answer. */
    val homeDefault: Boolean?,
    /** Accessibility master switch, as far as the app may read it. */
    val accessibilityOn: Boolean,
    /** Home Guard is in the enabled accessibility services list. */
    val guardListed: Boolean,
    /** Home Guard is actually bound. */
    val guardRunning: Boolean,
    /** WRITE_SECURE_SETTINGS: the guard can put itself back after the system turns it off. */
    val selfHeal: Boolean,
    /** The revival notification listener is enabled, by exact component. Null when unreadable. */
    val revival: Boolean?,
    /** Usage access: used to tell which app is in front. Null when unreadable. */
    val usageAccess: Boolean?,
    /** Overlay permission, for the policy countdown window. Null when unreadable. */
    val overlay: Boolean?,
    /**
     * PHONE-SEAM: whether [selfHeal] counts. TVs receive WRITE_SECURE_SETTINGS from the install
     * script; a phone has no ADB at install, and its recovery relies on the vendor autostart
     * page instead. The dimension is not applicable there, so it is not counted as a failure.
     */
    val selfHealApplicable: Boolean = true,
    /**
     * PHONE-SEAM: POST_NOTIFICATIONS, required from Android 13 to show the foreground anchor's
     * notification. Null on TV flavors, where no such service exists.
     */
    val notifications: Boolean? = null,
    /**
     * PHONE-SEAM: the system may keep the process under battery restrictions. Null on TV
     * flavors, which have no comparable switch.
     */
    val batteryExempt: Boolean? = null,
    /**
     * PHONE-SEAM: the foreground anchor is alive in this process. Null on TV flavors. A phone
     * without it loses the guard when the process is swiped away.
     */
    val foregroundService: Boolean? = null,
    /**
     * PHONE-SEAM: the system navigation in effect. Null on TV flavors. The install script is the
     * only writer (ADB); this is what the system reports now, so the status page can send a parent
     * to the manual switch when the write did not take. An unreadable value stays UNKNOWN and is
     * never counted as virtual buttons.
     */
    val navigation: PhoneNavigationState? = null,
) {
    /** Home is either the default launcher or covered by the running guard. */
    val homeReady: Boolean get() = homeDefault == true || guardRunning

    /** Failures that stop the guard from bringing Home back now, or after the system resets it. */
    val coreIssues: Int get() =
        listOf(
            !homeReady,
            !guardRunning,
            selfHealApplicable && !selfHeal,
            foregroundService == false,
        ).count { it }

    /** Failures that do not stop the guard now but make later recovery less reliable. */
    val warningIssues: Int get() =
        listOf(
            revival == false,
            usageAccess == false,
            overlay == false,
            notifications == false,
            batteryExempt == false,
            navigation?.threeButton == false,
        ).count { it }

    val issues: Int get() = coreIssues + warningIssues

    val coreBroken: Boolean get() = coreIssues > 0

    /** Every required item was read and is on. Unknown states are never green. */
    val healthy: Boolean get() =
        !coreBroken && revival == true && usageAccess == true && overlay != false &&
            notifications != false && batteryExempt != false &&
            (navigation == null || navigation.threeButton == true)

    companion object {
        fun read(context: Context): GuardHealth {
            val pm = context.packageManager
            val homeDefault = runCatching {
                val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == context.packageName
            }.getOrNull()

            val guard = ComponentName(context, HomeGuardService::class.java)
            val accessibility = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
            val accessibilityOn = runCatching {
                Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
            }.getOrDefault(false)
            val guardListed = listed(accessibility, guard)
            val selfHeal = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_SECURE_SETTINGS,
            ) == PackageManager.PERMISSION_GRANTED
            val revival = runCatching {
                val listeners = Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners",
                )
                listed(listeners, ComponentName(context, RevivalListener::class.java))
            }.getOrNull()
            val usageAccess = runCatching { HomeGuardService.usageStatsAllowed(context) }.getOrNull()
            val overlay = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
                true
            } else {
                runCatching { Settings.canDrawOverlays(context) }.getOrNull()
            }

            val phone = ProductTraits.isPhone
            return GuardHealth(
                homeDefault = homeDefault,
                accessibilityOn = accessibilityOn,
                guardListed = guardListed,
                guardRunning = HomeGuardService.isRunning,
                selfHeal = selfHeal,
                revival = revival,
                usageAccess = usageAccess,
                overlay = overlay,
                selfHealApplicable = !phone,
                notifications = if (phone) KeepAlive.notificationsGranted(context) else null,
                batteryExempt = if (phone) KeepAlive.batteryExempt(context) else null,
                foregroundService = if (phone) GuardForegroundService.isRunning() else null,
                navigation = if (phone) PhoneNavigation.read(context) else null,
            )
        }

        /** Usage access settings, where the TV has a page for them. */
        fun usageAccessSettingsIntent(context: Context): Intent? =
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) null
            else resolvable(context, Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))

        /** This app's overlay permission page, where the TV has one. */
        fun overlaySettingsIntent(context: Context): Intent? =
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) null
            else resolvable(
                context,
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                ),
            )

        /** This app's notification page (Android 13+ gates the foreground notification there). */
        fun notificationSettingsIntent(context: Context): Intent? {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            } else {
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}"),
                )
            }
            return resolvable(context, intent)
        }

        /**
         * The system's own exemption dialog. It is the documented route to the battery whitelist
         * on every phone that has the permission; vendor battery pages are only a different UI
         * for the same state and are not opened here.
         */
        fun batterySettingsIntent(context: Context): Intent? =
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) null
            else resolvable(
                context,
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${context.packageName}"),
                ),
            )

        private fun resolvable(context: Context, intent: Intent): Intent? =
            intent.takeIf { context.packageManager.resolveActivity(it, 0) != null }
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        private fun listed(value: String?, component: ComponentName): Boolean =
            value.orEmpty()
                .split(':')
                .any { it.isNotBlank() && ComponentName.unflattenFromString(it) == component }
    }
}
