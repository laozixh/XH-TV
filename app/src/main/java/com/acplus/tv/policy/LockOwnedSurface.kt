package com.acplus.tv.policy

/**
 * A full-screen surface of this app that covers the lock desktop without replacing it.
 *
 * On a phone the Personalize row opens the children-wallpaper page in its own activity
 * ([com.acplus.tv.ui.policy.KidsWallWebActivity]); Aerial stays the task root but reports
 * itself paused. On a device without Home Guard the no-guard watchdog would then read the page
 * as an app the child opened and bring the lock screen back about half a second after it
 * opened, which looks like the page crashing.
 *
 * The activity holds this marker while it is visible, so the watchdog knows the front is still
 * the app's own surface without a lock permit or usage stats (a plain `adb install` phone has
 * neither).
 */
internal object LockOwnedSurface {
    private var visible = 0

    @Synchronized
    fun enter() {
        visible++
    }

    @Synchronized
    fun exit() {
        if (visible > 0) visible--
    }

    @Synchronized
    fun isVisible(): Boolean = visible > 0
}