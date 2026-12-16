package com.planyourtv.runtime

/**
 * Platform surface the shared policy runtime needs from its shell.
 *
 * The TV shell implements this with Aerial's launcher, guard and quiz objects; the phone shell
 * will implement it with its own home, accessibility guard and quiz runtime. Everything here is
 * an effect or a platform fact — the runtime keeps every policy decision on its own side.
 *
 * The host is installed through `LocalPolicyRuntime.initialize(context, host)`; there is no
 * global fallback, so a missing host is a programming error and surfaces immediately.
 */
interface RuntimeHost {
    /** Kernel boot id of the running boot, or null when the platform cannot report one. */
    fun bootId(): String?

    /** Whether a screen-off was recorded in this boot after [elapsedMs]. */
    fun screenOffSince(elapsedMs: Long): Boolean

    /** Records that the screen went off right now, for the next boot's recovery. */
    fun noteScreenOff()

    /** Shell build version, injected into the family store for provisioning. */
    fun versionName(): String

    /** Whether [packageName] is a stock launcher; those are never a child app or an idle screen. */
    fun isStockHome(packageName: String): Boolean

    /** Launchable packages the policy sees; excludes our own launcher and stock homes. */
    fun launchablePackages(): Set<String>

    /** Confirms the one-shot quiz launch target after an earned session really started. */
    fun confirmQuizLaunch(packageName: String?)

    /**
     * Localized label for a scheduled window: "today" / "tomorrow" / a medium date plus HH:mm.
     * Returns an empty string for negative offsets, matching the runtime's own guard.
     */
    fun windowLabel(dayOffset: Int, minuteOfDay: Int): String

    /** Quiz snapshot gate for the remote-start hot path. False until the quiz state loaded. */
    fun isQuizStateLoaded(): Boolean

    /** Quiz gate for the remote-start hot path: a round may be on screen or still settling. */
    fun isQuizRoundActiveCached(): Boolean
}