package com.acplus.tv.phone.compat

/** Settings screens a vendor profile can route to. The ids are the JSON route keys. */
enum class RouteKey(val id: String) {
    AUTOSTART("autostart"),
    BATTERY("battery"),
    BACKGROUND_POPUP("backgroundPopup"),
    ACCOUNTS("accounts");

    companion object {
        /** Null for a key the app does not know; the catalog treats that as a data error. */
        fun fromId(id: String): RouteKey? = entries.firstOrNull { it.id == id }
    }
}

/**
 * One explicit settings screen.
 *
 * An action-only route (no [packageName]) is allowed but may match an unrelated app; the catalog
 * only gains entries measured on a real device, and the probe re-checks that the screen resolves.
 *
 * [component] ("package/class") exists for OEM screens whose actions also match another screen in
 * the same package, where an action Intent always lands on a disambiguation chooser (Honor's
 * startup manager, measured on NDL-W09, MagicOS 10). A route may carry both [action] and
 * [component]: vendor account-center jump activities expect their action to be present even when
 * the component is explicit. [category] is optional and only valid together with an action.
 */
data class VendorRoute(
    val action: String?,
    val packageName: String?,
    val component: String?,
    val category: String? = null,
)

/**
 * Behaviour that cannot be expressed as an intent.
 *
 * A null flag means "not measured on this vendor yet". The UI must render it as unknown instead
 * of assuming either direction; only a real-device test may set a value.
 */
data class VendorFlags(
    val resetsAccessibilityOnBoot: Boolean? = null,
    val requiresBackgroundPopup: Boolean? = null,
)

/** Case-insensitive manufacturer/brand sets from the catalog. Empty sets never match. */
data class VendorMatch(
    val manufacturers: Set<String>,
    val brands: Set<String>,
) {
    fun matches(manufacturer: String?, brand: String?): Boolean {
        val normalizedManufacturer = manufacturer?.trim()?.lowercase().orEmpty()
        val normalizedBrand = brand?.trim()?.lowercase().orEmpty()
        return (normalizedManufacturer.isNotEmpty() && normalizedManufacturer in manufacturers) ||
            (normalizedBrand.isNotEmpty() && normalizedBrand in brands)
    }
}

/**
 * How far a vendor's super-power-save entry suppression has been measured.
 *
 * [VERIFIED] is the only state the app or the ADB helper may act on. [CANDIDATE] records package
 * names copied from a real device but not yet re-measured for PlanYourTV, and [UNSUPPORTED] is an
 * explicit "do not touch" for a vendor whose dedicated package is unknown or whose only known
 * package is a system manager that must stay enabled.
 */
enum class PowerSaveSupport(val id: String) {
    VERIFIED("verified"),
    CANDIDATE("candidate"),
    UNSUPPORTED("unsupported");

    companion object {
        fun fromId(id: String): PowerSaveSupport? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Vendor-specific super-power-save facts.
 *
 * [packages] are the packages whose hidden/disabled state removes the vendor's super-power-save
 * entry. [verifiedOn] is a human-readable list of the device/ROM combinations that were measured;
 * it must be non-empty for [PowerSaveSupport.VERIFIED]. [models] pins a verified profile to the
 * exact `Build.MODEL` values that were measured, so another model of the same brand stays
 * read-only. [reason] explains a candidate or unsupported profile to the user without exposing
 * package names, and [manualSteps] is the fallback path that needs no ADB.
 */
data class VendorPowerSave(
    val support: PowerSaveSupport,
    val packages: List<String>,
    val verifiedOn: List<String>,
    val models: List<String>,
    val reason: String?,
    val manualSteps: List<String>,
) {
    /**
     * The support level that applies to [model]. A verified profile is only verified on the
     * measured models; every other model of the same vendor falls back to the read-only
     * candidate behaviour instead of acting on an unmeasured package list.
     */
    fun effectiveSupport(model: String?): PowerSaveSupport {
        if (support != PowerSaveSupport.VERIFIED) return support
        val normalized = model?.trim().orEmpty()
        return if (normalized.isNotEmpty() &&
            models.any { it.equals(normalized, ignoreCase = true) }
        ) {
            PowerSaveSupport.VERIFIED
        } else {
            PowerSaveSupport.CANDIDATE
        }
    }
}

/**
 * Everything the app knows about one vendor. Adding a brand normally means adding an entry to
 * `phone-vendors.json`, not a Kotlin class (feasibility §3.3).
 */
data class VendorProfile(
    val vendor: PhoneVendor,
    val match: VendorMatch,
    val routes: Map<RouteKey, VendorRoute>,
    val flags: VendorFlags,
    /** Shown only when a route cannot be resolved; never silently skipped. */
    val manualSteps: List<String>,
    val powerSave: VendorPowerSave,
)