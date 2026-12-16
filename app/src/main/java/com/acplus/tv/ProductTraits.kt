package com.acplus.tv

/**
 * PHONE-SEAM: the single place that answers "is this build the phone shell?".
 *
 * The phone flavor reuses the TV Compose UI and policy wiring; it must not fork screens or
 * business logic. TV-only initialisation (CEC, input sources, 4K canvas, TV updates) reads this
 * flag so a `standard` / `guard` build keeps exactly the behaviour it had when the flag was
 * introduced. Never branch business rules on it.
 */
object ProductTraits {
    val isPhone: Boolean = BuildConfig.PHONE_SHELL
}