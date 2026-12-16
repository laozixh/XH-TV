package com.acplus.tv.policy.phone

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log

/**
 * PHONE-SEAM: the phone shell's emergency apps.
 *
 * A child must always be able to call and be called. The dialer, the messaging app and the
 * contacts app are preinstalled default apps whose package names differ by brand, so they are
 * resolved through the system's own default handlers instead of a per-brand list. Resolution
 * needs no permission: [PackageManager.resolveActivity] with MATCH_DEFAULT_ONLY names the app
 * the system would open for these intents. TV builds never call this object.
 *
 * The installed-only fallback lists cover ROMs whose contacts app registers no standard default
 * intent. A category only falls back when its intents resolve to nothing, so a second installed
 * dialer (for example Google Dialer next to the OEM one) never becomes an extra desktop tile.
 */
internal object PhoneEssentialApps {
    private const val TAG = "PhoneEssentialApps"

    /** API 30 category constants, inlined here so the minSdk 21 build needs no version guard. */
    private const val CATEGORY_APP_MESSAGING = "android.intent.category.APP_MESSAGING"
    private const val CATEGORY_APP_CONTACTS = "android.intent.category.APP_CONTACTS"

    private val DIALER_INTENTS = listOf(
        Intent(Intent.ACTION_DIAL, Uri.parse("tel:")),
    )
    private val SMS_INTENTS = listOf(
        Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")),
        Intent(Intent.ACTION_MAIN).addCategory(CATEGORY_APP_MESSAGING),
    )
    private val CONTACTS_INTENTS = listOf(
        Intent(Intent.ACTION_VIEW, Uri.parse("content://contacts/people/")),
        Intent(Intent.ACTION_VIEW, Uri.parse("content://com.android.contacts/contacts")),
        Intent(Intent.ACTION_MAIN).addCategory(CATEGORY_APP_CONTACTS),
    )

    private val DIALER_FALLBACKS = setOf(
        "com.android.dialer",
        "com.google.android.dialer",
        "com.samsung.android.dialer",
        // MIUI / ColorOS / OxygenOS ship Phone and Contacts in one package.
        "com.android.contacts",
        "com.huawei.contacts", // EMUI / HarmonyOS
        "com.hihonor.contacts", // MagicOS
    )
    private val SMS_FALLBACKS = setOf(
        "com.android.mms",
        "com.android.messaging",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.huawei.mms",
        "com.hihonor.mms",
    )
    private val CONTACTS_FALLBACKS = setOf(
        "com.android.contacts",
        "com.google.android.contacts",
        "com.samsung.android.app.contacts",
        "com.huawei.contacts",
        "com.hihonor.contacts",
    )

    /** Logging-only state so the 5 minute refresh stays quiet while the app set is unchanged. */
    @Volatile
    private var lastLogged: Set<String>? = null

    /**
     * Every package the phone shell must keep usable without a quiz and without consuming time:
     * the default dialer, the default SMS app and the contacts app. Empty on a device without
     * telephony or without any resolvable handler; the caller then publishes nothing new.
     */
    fun packages(context: Context): Set<String> {
        val app = context.applicationContext
        val manager = app.packageManager
        val resolved = LinkedHashSet<String>()
        resolved += resolve(manager, "dialer", DIALER_INTENTS, DIALER_FALLBACKS)
        resolved += resolve(manager, "sms", SMS_INTENTS, SMS_FALLBACKS)
        resolved += resolve(manager, "contacts", CONTACTS_INTENTS, CONTACTS_FALLBACKS)
        resolved.remove(app.packageName)
        if (resolved != lastLogged) {
            lastLogged = resolved
            Log.i(TAG, "essential telephony packages: ${resolved.sorted()}")
        }
        return resolved
    }

    /**
     * Default handlers first; the fallback table is consulted only when this category resolved to
     * nothing, and only for packages actually installed. Resolution failures are logged, never
     * translated into an empty result silently.
     */
    private fun resolve(
        manager: PackageManager,
        category: String,
        intents: List<Intent>,
        fallbacks: Set<String>,
    ): Set<String> {
        val found = LinkedHashSet<String>()
        intents.forEach { intent ->
            runCatching {
                manager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
                    ?.activityInfo?.packageName
            }.onFailure { error ->
                Log.w(TAG, "cannot resolve $category for ${intent.action}: ${error.message}")
            }.getOrNull()?.takeIf { it.isNotEmpty() }?.let(found::add)
        }
        if (found.isNotEmpty()) return found
        fallbacks.filterTo(found) { installed(manager, it) }
        if (found.isEmpty()) {
            Log.w(TAG, "no $category app resolved")
        } else {
            Log.i(TAG, "$category app not resolvable; using installed fallback(s) ${found.sorted()}")
        }
        return found
    }

    private fun installed(manager: PackageManager, packageName: String): Boolean = runCatching {
        @Suppress("DEPRECATION")
        manager.getPackageInfo(packageName, 0)
        true
    }.getOrDefault(false)
}