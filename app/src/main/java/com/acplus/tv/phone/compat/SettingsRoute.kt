package com.acplus.tv.phone.compat

import android.content.Intent

/**
 * The outcome of resolving one vendor settings screen.
 *
 * [Unavailable] is a first-class result, not an error: the caller must show [manualSteps]
 * instead of opening nothing or pretending the screen is reachable.
 */
sealed interface SettingsRoute {
    data class Available(val intent: Intent) : SettingsRoute

    data class Unavailable(
        val reason: UnavailableReason,
        val manualSteps: List<String>,
    ) : SettingsRoute
}

enum class UnavailableReason {
    /** The vendor profile has no route for this key (not measured, or the ROM lacks it). */
    NO_PROFILE_ROUTE,

    /** A route exists but no activity on this device answers it. */
    ROUTE_NOT_RESOLVABLE,

    /** The route resolved but launch failed; the manual steps are the only remaining path. */
    ROUTE_NOT_LAUNCHABLE,
}