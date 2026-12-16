package com.planyourtv.policy

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The rule that lets a keyboard's Escape play the remote's Back without touching any other key.
 * It must survive Aerial merges: if a change to the guard or the service invalidates it, this
 * test fails before the APK reaches a TV.
 */
class EscBackPolicyTest {
    @Test
    fun oneBackAPress() {
        assertEquals(EscBackPolicy.Escape.SWALLOW_AND_BACK, EscBackPolicy.takeEscape(true, true, 0))
    }

    @Test
    fun repeatsAndTheLiftGoWithThePress() {
        assertEquals(EscBackPolicy.Escape.SWALLOW, EscBackPolicy.takeEscape(true, true, 1))
        assertEquals(EscBackPolicy.Escape.SWALLOW, EscBackPolicy.takeEscape(true, true, 3))
        assertEquals(EscBackPolicy.Escape.SWALLOW, EscBackPolicy.takeEscape(true, false, 0))
    }

    @Test
    fun screenOffLeavesTheKeyToTheSystem() {
        assertEquals(EscBackPolicy.Escape.PASS_THROUGH, EscBackPolicy.takeEscape(false, true, 0))
        assertEquals(EscBackPolicy.Escape.PASS_THROUGH, EscBackPolicy.takeEscape(false, false, 0))
    }
}