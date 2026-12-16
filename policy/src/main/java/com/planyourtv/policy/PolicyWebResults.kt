package com.planyourtv.policy

/**
 * Platform-neutral outcomes shared by the mode coordinator, the embedded parent web and the
 * quiz page. They describe state transitions only; no Android or UI type may leak in here.
 */
sealed interface SwitchResult {
    data object Success : SwitchResult
    data class WrongPin(val result: PinResult) : SwitchResult
    data object PendingMustBeCanceled : SwitchResult
    data class CloudSettlementFailed(val message: String) : SwitchResult
    data object NotReady : SwitchResult
    /**
     * A bound TV executes the family's cloud configuration only. LOCAL stays available after
     * the family is unbound (NONE, i.e. child mode off, remains selectable while bound).
     */
    data object ModeLockedWhileBound : SwitchResult
}

/** Why the web page may or may not offer its temporary unlock action. */
enum class WebUnlockReason {
    OK,
    NOT_LOCAL,
    NOT_READY,
    SETUP_REQUIRED,
    PIN_NOT_SET,
    STUDY_MODE,
    ALREADY_UNLOCKED,
    /** A LOCAL force lock owns the screen; every other web start/unlock is closed. */
    FORCE_LOCKED,
    SESSION_ACTIVE,
    QUIZ_ACTIVE,
    SCREEN_OFF,
    NOT_ON_LOCK_SCREEN,
    DEFAULT_PIN,
    STATE_CHANGED,
}

/** Lock state published by the page heartbeat; [eligible] drives the action button. */
data class WebUnlockStatus(
    val eligible: Boolean,
    val reason: WebUnlockReason,
    val unlocked: Boolean,
)

/** Result of the page's unlock action. A rejected PIN never changes the guard. */
sealed interface WebUnlockResult {
    data object Ok : WebUnlockResult
    data class Rejected(val reason: WebUnlockReason) : WebUnlockResult
    data class PinInvalid(val locked: Boolean) : WebUnlockResult
}

/** Why the web page may or may not start one manual session. */
enum class WebManualStartReason {
    OK,
    NOT_LOCAL,
    NOT_READY,
    SETUP_REQUIRED,
    PIN_NOT_SET,
    STUDY_MODE,
    ALREADY_UNLOCKED,
    /** A LOCAL force lock owns the screen; every other web start/unlock is closed. */
    FORCE_LOCKED,
    SESSION_ACTIVE,
    SESSION_PENDING,
    QUIZ_ACTIVE,
    SCREEN_OFF,
    NOT_ON_LOCK_SCREEN,
    DEFAULT_PIN,
    RESTING,
    OUTSIDE_WINDOW,
    DAILY_LIMIT,
    NO_TIMED_APPS,
    /** The manual scope has only unlimited apps, so a countdown would be meaningless. */
    ONLY_UNLIMITED,
    STATE_CHANGED,
}

/** Lock-screen state published to the page; [eligible] drives the single-use action. */
data class WebManualStartStatus(
    val eligible: Boolean,
    val reason: WebManualStartReason,
    val restRemainingSeconds: Long = 0L,
    val remainingSeconds: Long = 0L,
    /**
     * True when [reason] is [WebManualStartReason.SESSION_ACTIVE] and the running session
     * came from the parent's out-of-plan action. Pages must not show a child's plan timer
     * as an out-of-plan countdown.
     */
    val outsidePlan: Boolean = false,
)

/** Result of the page's single-use action. A rejected PIN never starts a session. */
sealed interface WebManualStartResult {
    data object Ok : WebManualStartResult
    data object InvalidDuration : WebManualStartResult
    data class Rejected(val reason: WebManualStartReason) : WebManualStartResult
    data class PinInvalid(val locked: Boolean) : WebManualStartResult
}

/** Result of the one-time local-to-cloud rule handoff. */
sealed interface HandoffResult {
    data object Success : HandoffResult
    data object NotNeeded : HandoffResult
    data object NeedPassword : HandoffResult
    data object NoRules : HandoffResult
    data object Busy : HandoffResult
    data class Failed(val message: String) : HandoffResult
}