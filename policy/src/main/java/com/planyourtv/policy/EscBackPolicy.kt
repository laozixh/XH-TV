package com.planyourtv.policy

/**
 * The keyboard's Escape as the remote's Back in other apps, decided without Android so a unit
 * test can hold the rule still across Aerial merges. The device side is EscBackService in the
 * product package; it needs nothing from HomeGuardService or any other Aerial file.
 */
object EscBackPolicy {
    /** What to do with one Escape event; repeats and the lift go with the press. */
    enum class Escape { PASS_THROUGH, SWALLOW, SWALLOW_AND_BACK }

    /**
     * One Back a press. Repeats and the lift are swallowed so a held key does not walk back
     * through several screens. With the screen off the key is left to the system: the filter is
     * only a keyboard convenience, not a wake path.
     */
    fun takeEscape(
        interactive: Boolean,
        isDown: Boolean,
        repeatCount: Int,
    ): Escape = when {
        !interactive -> Escape.PASS_THROUGH
        isDown && repeatCount == 0 -> Escape.SWALLOW_AND_BACK
        else -> Escape.SWALLOW
    }
}