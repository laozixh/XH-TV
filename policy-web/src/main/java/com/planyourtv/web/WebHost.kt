package com.planyourtv.web

import com.planyourtv.policy.PinResult
import com.planyourtv.policy.PolicyMode

/**
 * Platform facts the shared web parent center needs from the shell that hosts it.
 *
 * The TV shell answers them from [app.orchard.tv.policy.PolicyModeCoordinator] /
 * `QuizAccess`; a phone shell will answer from whatever login and mode state it owns. The
 * web center itself owns the rules (when the page is open, how the editor lease and the
 * sensitive PIN proofs behave); the host only supplies observations and the two PIN
 * primitives.
 */
interface WebHost : WebControlHost, WebCenterHost, WebAdminHost, WebQuizHost {
    /** Whether the mode coordinator finished loading (before that the gate answers NOT_READY). */
    fun modeLoaded(): Boolean

    /** The mode the device is in right now. */
    fun mode(): PolicyMode

    /** Whether this build has a cloud backend at all (the community build has none). */
    fun cloudEnabled(): Boolean

    /** Whether the device is currently bound to the cloud backend. */
    fun remoteBound(): Boolean

    /** True while [token] is a live parent login token for the web page. */
    fun quizAdminValid(token: String): Boolean

    /** Stable digest of the login token; a new login produces a different fingerprint. */
    fun quizFingerprint(token: String): String

    /** Seconds the shared sensitive-action limiter is still locked, 0 when unlocked. */
    fun sensitiveActionLockedSeconds(nowMs: Long): Long

    /** Locks the shared sensitive-action limiter because the PIN was locked out. */
    fun lockSensitiveActionOut(nowMs: Long)

    /** Counts one sensitive-action PIN attempt in the shared limiter. */
    fun onSensitiveActionResult(success: Boolean, nowMs: Long)

    /** Verifies the parent PIN (the same one that guards the quiz parent entry). */
    fun verifyParentPin(pin: String): PinResult
}

/**
 * The installed host. Publishing it is part of [ParentWebAccess.install], which runs before
 * the embedded server starts; a web entry point reached without a host is a wiring bug and
 * must fail loudly instead of guessing a default.
 */
internal object WebHostHolder {
    private var installed: WebHost? = null

    fun install(host: WebHost) {
        installed = host
    }

    fun installedOrNull(): WebHost? = installed

    fun require(): WebHost =
        installed ?: error("WebHost is not installed; call ParentWebAccess.install first")
}