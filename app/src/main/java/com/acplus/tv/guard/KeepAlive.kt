package com.acplus.tv.guard

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.acplus.tv.owner.OwnerStatus
import com.acplus.tv.system.DiagLog

/**
 * The phone shell's keep-alive permissions and grants, in one place for the foreground service,
 * the first-run request and the status page.
 *
 * Device-owner states come from [OwnerStatus]; vendor auto-start switches are not readable in any
 * reliable way, so they live in the vendor catalog's settings routes instead.
 */
object KeepAlive {
    /** Before Android 13 a foreground service needs no notification permission. */
    fun notificationsGranted(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * A device owner may grant its own runtime permissions without a dialog. Returns whether the
     * permission is granted afterwards; a failure is logged with its real cause and leaves the
     * normal request in the activity to run.
     */
    fun grantNotificationsAsOwner(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        if (notificationsGranted(context)) return true
        if (OwnerStatus.level(context) != OwnerStatus.Level.DEVICE_OWNER) return false
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val result = runCatching {
            dpm.setPermissionGrantState(
                OwnerStatus.component(context),
                context.packageName,
                Manifest.permission.POST_NOTIFICATIONS,
                DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED,
            )
        }.getOrElse {
            DiagLog.e("device owner could not grant the notification permission", it)
            return false
        }
        DiagLog.i("device owner notification grant result=$result")
        return notificationsGranted(context)
    }

    /** False when the system may still freeze or kill the process under Doze restrictions. */
    fun batteryExempt(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        return context.getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(context.packageName)
    }
}