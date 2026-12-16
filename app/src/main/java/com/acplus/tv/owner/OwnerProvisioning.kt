package com.acplus.tv.owner

import android.content.Context

/**
 * Device-owner identifiers used by the AI install guide (site/agent.md).
 *
 * The in-app page no longer shows these commands; an assistant on the user's computer runs them.
 * This object stays the single source for the component id and the two ADB commands.
 */
object OwnerProvisioning {
    fun adminId(context: Context): String = OwnerStatus.component(context).flattenToString()

    fun command(context: Context): String =
        "adb shell dpm set-device-owner --user 0 ${adminId(context)}"

    /**
     * Read-only preflight for the computer step. Device owner setup refuses to run while user 0
     * has any account, and Android 8+ hides other apps' accounts from this app, so the page
     * hands the account check to the computer instead of guessing.
     */
    fun accountCheckCommand(): String = "adb shell dumpsys account"
}
