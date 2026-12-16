package com.acplus.tv.phone.nav

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import com.acplus.tv.R
import com.acplus.tv.phone.compat.VendorDevice
import com.acplus.tv.phone.compat.VendorVersion

/** The system navigation the phone or tablet is actually using. */
enum class NavigationMode {
    THREE_BUTTON,
    TWO_BUTTON,
    GESTURE,

    /**
     * The ROM did not expose a key this build understands, or reading it failed. The status page
     * must show this as unknown; it is never reported as virtual buttons.
     */
    UNKNOWN,
}

/**
 * The result of one read of the system navigation setting.
 *
 * [source] and [raw] are kept for the diagnostic log and the status row; the UI only decides from
 * [mode]. Reading never changes a setting: the install script is the only writer.
 */
data class PhoneNavigationState(
    val mode: NavigationMode,
    /** The setting key that decided [mode], or empty when nothing could be read. */
    val source: String,
    /** The raw value behind [mode], or null when nothing could be read. */
    val raw: String?,
) {
    /** True only for three-button navigation; null when the ROM could not be read. */
    val threeButton: Boolean?
        get() = when (mode) {
            NavigationMode.THREE_BUTTON -> true
            NavigationMode.TWO_BUTTON, NavigationMode.GESTURE -> false
            NavigationMode.UNKNOWN -> null
        }

    companion object {
        fun unknown(raw: String? = null): PhoneNavigationState =
            PhoneNavigationState(NavigationMode.UNKNOWN, "", raw)
    }
}

/**
 * Reads the navigation mode on phones and tablets, and points a parent at the system page where
 * they can change it by hand.
 *
 * The install script switches the device to virtual buttons over ADB. Some ROMs ignore that
 * write (Honor measured on NDL-W09 / MagicOS 10 ignores the AOSP key), so this object never
 * guesses a successful switch: an unreadable or unrecognised value is [NavigationMode.UNKNOWN],
 * and the status page offers the measured settings route instead of failing back to a default.
 *
 * TV flavors must not call this; their navigation is not part of the product shell.
 */
object PhoneNavigation {
    private const val TAG = "PhoneNavigation"

    /** Honor's settings search page; measured on NDL-W09 (MagicOS 10), also used for the pop-up route. */
    private const val SEARCH_SETTINGS_ACTION = "android.settings.APP_SEARCH_SETTINGS"
    private const val SEARCH_QUERY_EXTRA = "query"

    fun read(context: Context): PhoneNavigationState {
        val device = VendorDevice.current()
        return try {
            val state = when (brandOf(device)) {
                NavBrand.XIAOMI -> readXiaomi(context)
                NavBrand.HONOR, NavBrand.HUAWEI -> readHonor(context)
                NavBrand.VIVO -> readVivo(context, device)
                NavBrand.OPPO, NavBrand.SAMSUNG, NavBrand.LENOVO, NavBrand.GENERIC -> readAosp(context)
            }
            Log.i(
                TAG,
                "navigation mode=${state.mode} source=${state.source} raw=${state.raw} " +
                    "manufacturer=${device.manufacturer} brand=${device.brand} display=${device.display}",
            )
            state
        } catch (e: Exception) {
            // An unreadable setting is an explicit unknown for the status row; it must not be
            // mistaken for "already on virtual buttons".
            Log.e(
                TAG,
                "navigation mode could not be read on " +
                    "${device.manufacturer}/${device.brand}/${device.display}",
                e,
            )
            PhoneNavigationState.unknown()
        }
    }

    /**
     * The system page a parent can use to switch navigation manually.
     *
     * Vendor routes are only used where this build has one; a route that does not resolve logs its
     * reason and opens the general settings page, where the status hint tells the parent what to
     * choose. No setting is written from the app.
     */
    fun settingsIntent(context: Context): Intent {
        val device = VendorDevice.current()
        val wanted = when (brandOf(device)) {
            NavBrand.HONOR, NavBrand.HUAWEI -> Intent(SEARCH_SETTINGS_ACTION)
                .putExtra(SEARCH_QUERY_EXTRA, context.getString(R.string.cc_status_navigation_query))
                // Same package the vendor catalog pins for Honor's search screen; without it the
                // action can match the system settings chooser.
                .setPackage("com.android.settings")
            NavBrand.VIVO -> Intent().setComponent(
                ComponentName(
                    "com.vivo.upslide",
                    "com.vivo.upslide.navigation.settings.settings.NavigationSettingsActivity",
                ),
            )
            NavBrand.XIAOMI, NavBrand.OPPO, NavBrand.SAMSUNG, NavBrand.LENOVO, NavBrand.GENERIC ->
                Intent(Settings.ACTION_SETTINGS)
        }
        wanted.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (context.packageManager.resolveActivity(wanted, 0) == null) {
            Log.w(
                TAG,
                "navigation settings route unresolved on " +
                    "${device.manufacturer}/${device.brand}/${device.display}: $wanted",
            )
            return Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return wanted
    }

    /**
     * HyperOS/MIUI keep the authoritative switch in Global; Secure.navigation_mode mirrors it.
     * The global key is read first, and the secure key is the documented secondary when the
     * global one is absent. Both missing is unknown.
     */
    private fun readXiaomi(context: Context): PhoneNavigationState {
        val global = globalSetting(context, "force_fsg_nav_bar")
        when (global) {
            "0" -> return PhoneNavigationState(
                NavigationMode.THREE_BUTTON,
                "global force_fsg_nav_bar",
                global,
            )
            "1" -> return PhoneNavigationState(
                NavigationMode.GESTURE,
                "global force_fsg_nav_bar",
                global,
            )
        }
        return parseAosp(secureSetting(context, "navigation_mode"), "secure navigation_mode")
    }

    /**
     * Honor/Huawei keep vendor values in the AOSP key. Measured on NDL-W09 (MagicOS 10,
     * 10.0.0.153): the three-button overlay makes the system write 202 = three buttons; the
     * gestural overlay writes 105 and the gestural-with-hidden-bar overlay 106, both gesture.
     * 201 is kept for builds that use it for three buttons. Devices that stay on AOSP use 0/1/2
     * there. The AOSP key is read first because the system updates it when the mode changes; the
     * Huawei-specific key is the fallback for ROMs that do not expose navigation_mode.
     */
    private fun readHonor(context: Context): PhoneNavigationState {
        val raw = secureSetting(context, "navigation_mode")
        when (raw) {
            "201", "202" -> return PhoneNavigationState(
                NavigationMode.THREE_BUTTON,
                "secure navigation_mode",
                raw,
            )
            "105", "106" -> return PhoneNavigationState(
                NavigationMode.GESTURE,
                "secure navigation_mode",
                raw,
            )
        }
        if (raw == "0" || raw == "1" || raw == "2") {
            return parseAosp(raw, "secure navigation_mode")
        }
        val fallback = secureSetting(context, "secure_gesture_navigation")
        return when (fallback) {
            "0" -> PhoneNavigationState(
                NavigationMode.THREE_BUTTON,
                "secure secure_gesture_navigation",
                fallback,
            )
            "1" -> PhoneNavigationState(
                NavigationMode.GESTURE,
                "secure secure_gesture_navigation",
                fallback,
            )
            else -> PhoneNavigationState.unknown(fallback ?: raw)
        }
    }

    /**
     * OriginOS 4 and older keep the real switch in navigation_gesture_on (0 = buttons); OriginOS 5
     * moved to the AOSP key. A display string that does not name the ROM is settled by whether the
     * legacy key exists, the same discriminator the install script uses.
     */
    private fun readVivo(context: Context, device: VendorDevice): PhoneNavigationState {
        val version = VendorVersion.parse(device.display)
        val legacyRaw = secureSetting(context, "navigation_gesture_on")
        val useLegacy = when {
            version.family == "OriginOS" && version.major != null -> version.major <= 4
            else -> legacyRaw != null
        }
        Log.i(
            TAG,
            "vivo version=${version.family}:${version.major} legacyKey=${legacyRaw != null} " +
                "useLegacy=$useLegacy",
        )
        if (!useLegacy) {
            return parseAosp(secureSetting(context, "navigation_mode"), "secure navigation_mode")
        }
        return when (legacyRaw) {
            "0" -> PhoneNavigationState(
                NavigationMode.THREE_BUTTON,
                "secure navigation_gesture_on",
                legacyRaw,
            )
            null -> PhoneNavigationState.unknown()
            else -> PhoneNavigationState(
                NavigationMode.GESTURE,
                "secure navigation_gesture_on",
                legacyRaw,
            )
        }
    }

    private fun readAosp(context: Context): PhoneNavigationState =
        parseAosp(secureSetting(context, "navigation_mode"), "secure navigation_mode")

    private fun parseAosp(raw: String?, source: String): PhoneNavigationState = when (raw) {
        "0" -> PhoneNavigationState(NavigationMode.THREE_BUTTON, source, raw)
        "1" -> PhoneNavigationState(NavigationMode.TWO_BUTTON, source, raw)
        "2" -> PhoneNavigationState(NavigationMode.GESTURE, source, raw)
        else -> PhoneNavigationState.unknown(raw)
    }

    private fun secureSetting(context: Context, key: String): String? =
        runCatching { Settings.Secure.getString(context.contentResolver, key) }.getOrNull()

    private fun globalSetting(context: Context, key: String): String? =
        runCatching { Settings.Global.getString(context.contentResolver, key) }.getOrNull()

    private enum class NavBrand { XIAOMI, HONOR, HUAWEI, VIVO, OPPO, SAMSUNG, LENOVO, GENERIC }

    /** Mirrors the manufacturer/brand sets in `phone-vendors.json`, limited to navigation keys. */
    private fun brandOf(device: VendorDevice): NavBrand {
        val manufacturer = device.manufacturer?.trim()?.lowercase().orEmpty()
        val brand = device.brand?.trim()?.lowercase().orEmpty()
        fun matches(vararg values: String) = manufacturer in values || brand in values
        return when {
            matches("xiaomi", "redmi", "poco") -> NavBrand.XIAOMI
            matches("honor") -> NavBrand.HONOR
            matches("huawei") -> NavBrand.HUAWEI
            matches("vivo", "iqoo") -> NavBrand.VIVO
            matches("oppo", "realme", "oneplus") -> NavBrand.OPPO
            matches("samsung") -> NavBrand.SAMSUNG
            matches("lenovo") -> NavBrand.LENOVO
            else -> NavBrand.GENERIC
        }
    }
}