package com.acplus.tv.phone.compat

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * Build facts that pick a profile. Read from the device, never inferred from a model name:
 * profile selection uses manufacturer/brand only, while [model] pins an already-verified
 * power-save profile to the exact models that were measured.
 */
data class VendorDevice(
    val manufacturer: String?,
    val brand: String?,
    val display: String?,
    val model: String? = null,
) {
    val version: VendorVersion get() = VendorVersion.parse(display)

    companion object {
        fun current(): VendorDevice = VendorDevice(
            manufacturer = Build.MANUFACTURER,
            brand = Build.BRAND,
            display = Build.DISPLAY,
            model = Build.MODEL,
        )
    }
}

/**
 * Picks a [VendorProfile] and resolves its settings routes against this device.
 *
 * A route is only [SettingsRoute.Available] when the package manager really resolves it. Every
 * failure is logged with manufacturer/model/build/action and returned as
 * [SettingsRoute.Unavailable] together with the profile's manual steps; nothing is silently
 * skipped and no other vendor's route is tried.
 */
class VendorProbe(
    private val context: Context,
    private val catalog: VendorCatalog,
) {
    private val packageManager = context.packageManager

    fun profileFor(device: VendorDevice = VendorDevice.current()): VendorProfile {
        val profile = catalog.profileFor(device.manufacturer, device.brand)
        Log.i(
            TAG,
            "vendor=${profile.vendor.id} manufacturer=${device.manufacturer} " +
                "brand=${device.brand} version=${device.version.family ?: "UNKNOWN"}",
        )
        return profile
    }

    fun resolve(profile: VendorProfile, key: RouteKey): SettingsRoute {
        val route = profile.routes[key]
        if (route == null) {
            return unavailable(profile, key, UnavailableReason.NO_PROFILE_ROUTE, route = null)
        }
        val intent = Intent().setAction(route.action)
        if (route.component != null) {
            val component = ComponentName.unflattenFromString(route.component)
                ?: return unavailable(profile, key, UnavailableReason.ROUTE_NOT_RESOLVABLE, route)
            intent.setComponent(component)
        } else {
            route.packageName?.let(intent::setPackage)
        }
        route.category?.let(intent::addCategory)
        if (packageManager.resolveActivity(intent, 0) == null) {
            return unavailable(profile, key, UnavailableReason.ROUTE_NOT_RESOLVABLE, route)
        }
        return SettingsRoute.Available(intent)
    }

    /**
     * Launches a resolved route. Returns false (and logs the action/package) when the screen is
     * gone or refuses a foreign caller by the time the parent taps it; the caller then shows the
     * manual steps instead of crashing.
     */
    fun start(intent: Intent): Boolean = try {
        context.startActivity(
            Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        true
    } catch (e: ActivityNotFoundException) {
        Log.e(
            TAG,
            "settings route did not launch action=${intent.action} package=${intent.`package`}",
            e,
        )
        false
    } catch (e: SecurityException) {
        // A resolved OEM screen can still refuse a foreign caller. Report it like any other
        // unavailable route so the UI can show the manual path instead of crashing.
        Log.e(
            TAG,
            "settings route is not exported action=${intent.action} package=${intent.`package`}",
            e,
        )
        false
    }

    private fun unavailable(
        profile: VendorProfile,
        key: RouteKey,
        reason: UnavailableReason,
        route: VendorRoute?,
    ): SettingsRoute.Unavailable {
        Log.w(
            TAG,
            "route ${key.id} unavailable reason=$reason vendor=${profile.vendor.id} " +
                "manufacturer=${Build.MANUFACTURER} model=${Build.MODEL} " +
                "display=${Build.DISPLAY} action=${route?.action ?: "-"} " +
                "package=${route?.packageName ?: "-"}",
        )
        return SettingsRoute.Unavailable(reason, profile.manualSteps)
    }

    private companion object {
        const val TAG = "PhoneVendorProbe"
    }
}