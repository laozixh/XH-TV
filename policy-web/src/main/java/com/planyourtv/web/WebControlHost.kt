package com.planyourtv.web

import com.planyourtv.policy.ForceLockStartResult
import com.planyourtv.policy.ManualTimerScope
import com.planyourtv.policy.PolicyUiState
import com.planyourtv.policy.WebManualStartResult
import com.planyourtv.policy.WebManualStartStatus
import com.planyourtv.policy.WebUnlockResult
import com.planyourtv.policy.WebUnlockStatus

/**
 * Live guard state and the parent's out-of-plan commands for the web "Control" page.
 *
 * The shared command layer owns every rule (desired-state semantics, idempotency, confirmation
 * tokens); the shell only executes the state transition and reports the live state. A phone
 * shell answers from its own local session engine; the TV shell delegates to the mode
 * coordinator.
 */
interface WebControlHost {
    /** Current guard/session state. */
    fun uiState(): PolicyUiState

    /** Stable digest of everything a control command may change; a stale confirm is rejected. */
    fun controlStateFingerprint(): String

    /** True while a quiz round occupies the single-session slot. */
    fun quizRoundActive(): Boolean

    /** True while a local force lock owns the screen. */
    fun forceLockActive(): Boolean

    /** Why the page may or may not perform the lock-screen temporary unlock. */
    fun webUnlockStatus(): WebUnlockStatus

    /** Performs the lock-screen temporary unlock after re-checking the live state. */
    fun unlockFromWeb(pin: String): WebUnlockResult

    /** Why the page may or may not start one manual session. */
    fun webManualStartStatus(): WebManualStartStatus

    /** Starts the parent's out-of-plan session after re-checking the live state. */
    fun startManualFromWeb(pin: String, minutes: Int, requirePin: Boolean): WebManualStartResult

    /** App counts for the parent timer sheet; null when no usable local rules exist yet. */
    fun manualTimerScope(): ManualTimerScope?

    /** Ends the child guard and enters the parent override. */
    fun takeOverFromWeb(): Boolean

    /** Leaves the parent override and resumes the child guard. */
    fun enterChildModeFromWeb(): Boolean

    /** Stops the running session. */
    fun stopTimerFromWeb(): Boolean

    /** Starts a force lock (screen lock) for the given minutes. */
    fun beginForceLockFromWeb(minutes: Int): ForceLockStartResult

    /** Cancels an active force lock. */
    fun cancelForceLockFromWeb(): Boolean

    /** Whether the user-configuration PIN protection is on. */
    fun userConfigPinRequired(): Boolean
}