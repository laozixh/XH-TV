package com.planyourtv.web

import com.planyourtv.policy.ForceLockRejectReason
import com.planyourtv.policy.ForceLockStartResult
import com.planyourtv.policy.GuardStatus
import com.planyourtv.policy.PolicyMode
import com.planyourtv.policy.SessionState
import com.planyourtv.policy.WebManualStartReason
import com.planyourtv.policy.WebManualStartResult
import com.planyourtv.runtime.ManualSessionLimits
import org.json.JSONObject
import java.util.Locale

/**
 * Command layer for the independent web "Control" page.
 *
 * The page sends a desired state, never a toggle: already being in that state is a successful
 * `NOOP`. Every action re-reads the live TV state under this object's monitor, and destructive
 * actions return a short-lived single-use confirmation token instead of letting the page decide
 * whether a confirmation is needed. Results are cached per editor + action + requestId so a
 * network retry cannot end a session twice.
 *
 * This deliberately stays separate from [ParentCenterActions]: that object owns configuration
 * writes and snapshots, while these are short commands with their own idempotency and
 * confirmation lifecycle.
 */
object ParentControlActions {
    private val host get() = WebHostHolder.require()

    enum class Action {
        TAKE_OVER,
        ENTER_CHILD_MODE,
        STOP_TIMER,
        START_MANUAL,
        FORCE_LOCK,
        CANCEL_FORCE_LOCK;

        companion object {
            fun parse(value: String): Action? = entries.firstOrNull {
                it.name == value.uppercase(Locale.ROOT)
            }
        }
    }

    data class Confirm(
        val token: String,
        val reason: String,
        val expiresAtMs: Long,
    )

    data class Outcome(
        val ok: Boolean,
        val action: String,
        val requestId: String,
        val result: String,
        val code: String,
        val messageKey: String,
        val retryAfterSeconds: Long = 0L,
        val confirm: Confirm? = null,
    )

    private const val RESULT_TTL_MS = 5 * 60_000L
    private const val CONFIRM_TTL_MS = 60_000L
    /** Keep an expired token around long enough to answer CONFIRM_EXPIRED, not STALE_CONFIRM. */
    private const val CONFIRM_RETAIN_MS = 10 * 60_000L
    private const val MAX_RESULTS = 64
    private const val MAX_REQUESTS = 256
    private const val MAX_CONFIRMS = 128
    private val REQUEST_ID_RE = Regex("[A-Za-z0-9_-]{16,64}")

    private data class RequestKey(val editorDigest: String, val requestId: String)
    private data class ResultKey(
        val editorDigest: String,
        val action: Action,
        val requestId: String,
    )

    private data class RequestRecord(val action: Action, val atMs: Long)
    private data class CachedResult(
        val result: String,
        val code: String,
        val messageKey: String,
        val atMs: Long,
    )
    private data class ConfirmRecord(
        val action: Action,
        val requestId: String,
        val editorDigest: String,
        val fingerprint: String,
        val reason: String,
        val expiresAtMs: Long,
    )

    private val results = LinkedHashMap<ResultKey, CachedResult>()
    private val requests = LinkedHashMap<RequestKey, RequestRecord>()
    private val confirms = LinkedHashMap<String, ConfirmRecord>()

    /**
     * Parses and executes one command. The HTTP layer must already have validated the editor
     * lease; the editor token is used only as an opaque cache/confirmation partition and is
     * never stored or logged.
     */
    @Synchronized
    fun handle(
        body: JSONObject,
        editorToken: String,
        nowMs: Long = System.currentTimeMillis(),
        sensitiveToken: String = "",
    ): Outcome {
        sweep(nowMs)
        val rawAction = body.optString("action", "").trim()
        val action = Action.parse(rawAction)
            ?: return error(rawAction, body.optString("requestId", ""), "INVALID_ACTION")
        val requestId = body.optString("requestId", "").trim()
        if (!REQUEST_ID_RE.matches(requestId)) {
            return error(action.name, requestId, "INVALID_REQUEST_ID")
        }
        val editorDigest = ParentWebCrypto.sha256Hex(editorToken)
        val requestKey = RequestKey(editorDigest, requestId)
        val previous = requests[requestKey]
        if (previous != null && previous.action != action) {
            return error(action.name, requestId, "REQUEST_ID_MISMATCH")
        }
        // Re-insert on every touch so eviction is least-recently-used, not first-written.
        requests.remove(requestKey)
        requests[requestKey] = RequestRecord(action, nowMs)
        trim(requests, MAX_REQUESTS)

        val resultKey = ResultKey(editorDigest, action, requestId)
        val cached = results.remove(resultKey)
        if (cached != null) {
            results[resultKey] = cached
            return Outcome(
                ok = true,
                action = action.name,
                requestId = requestId,
                result = cached.result,
                code = cached.code,
                messageKey = cached.messageKey,
            )
        }

        if (action == Action.FORCE_LOCK) {
            // Validate before asking for a PIN: a malformed number is not a security action.
            val minutes = body.optInt("minutes", -1)
            if (!com.planyourtv.policy.ForceLockTiming.isValidMinutes(minutes)) {
                return error(Action.FORCE_LOCK.name, requestId, "INVALID_DURATION")
            }
        }

        val forceActive = host.forceLockActive()
        if (forceActive) {
            // The force lease is the highest-priority state. Every other control is refused
            // here even if the page's disabled button were forged; no handler gets a chance to
            // clear the lease or start something underneath the forced surface.
            val code = when (action) {
                Action.TAKE_OVER,
                Action.ENTER_CHILD_MODE,
                Action.STOP_TIMER,
                Action.START_MANUAL,
                -> "FORCE_LOCKED"
                else -> ""
            }
            if (code.isNotEmpty()) return error(action.name, requestId, code)
        }
        if (action == Action.FORCE_LOCK && forceActive) {
            // Repeating a valid lease is a no-op and must not ask for or consume a PIN.
            return finish(
                Action.FORCE_LOCK,
                requestId,
                "NOOP",
                "FORCE_LOCK_NOOP",
                editorDigest,
                nowMs,
            )
        }
        if (action == Action.CANCEL_FORCE_LOCK && !forceActive) {
            // The lock may have expired a moment ago; report the desired state, not an error.
            return finish(
                Action.CANCEL_FORCE_LOCK,
                requestId,
                "NOOP",
                "FORCE_LOCK_CANCEL_NOOP",
                editorDigest,
                nowMs,
            )
        }

        // Temporary exit is the one command that leaves the child guard, so it needs the
        // short single-use PIN proof. That PIN is also the confirmation: V48 removed the extra
        // dialog so an active timer or quiz round is discarded immediately. A duplicate
        // requestId returns its cached result above and does not ask again. Being in
        // PARENT_OVERRIDE is already the desired state and stays a no-op without a fresh proof.
        val sensitiveScope = when {
            action == Action.TAKE_OVER &&
                host.uiState().guardState != GuardStatus.PARENT_OVERRIDE ->
                ParentSensitiveAuth.Scope.TAKE_OVER
            action == Action.FORCE_LOCK || action == Action.CANCEL_FORCE_LOCK ->
                ParentSensitiveAuth.Scope.FORCE_LOCK
            else -> null
        }
        if (sensitiveScope != null) {
            when (ParentSensitiveAuth.check(
                token = sensitiveToken,
                scope = sensitiveScope,
                editorToken = editorToken,
                nowMs = nowMs,
            )) {
                ParentSensitiveAuth.Status.OK -> Unit
                ParentSensitiveAuth.Status.REQUIRED ->
                    return error(action.name, requestId, "SENSITIVE_REQUIRED")
                ParentSensitiveAuth.Status.EXPIRED ->
                    return error(action.name, requestId, "SENSITIVE_EXPIRED")
                ParentSensitiveAuth.Status.SCOPE ->
                    return error(action.name, requestId, "SENSITIVE_SCOPE")
            }
        }

        return when (action) {
            Action.TAKE_OVER ->
                takeOver(editorToken, editorDigest, requestId, sensitiveToken, nowMs)
            Action.ENTER_CHILD_MODE -> enterChildMode(editorDigest, requestId, nowMs)
            Action.STOP_TIMER -> stopTimer(body, editorDigest, requestId, nowMs)
            Action.START_MANUAL -> startManual(body, editorDigest, requestId, nowMs)
            Action.FORCE_LOCK ->
                forceLock(body, editorToken, editorDigest, requestId, sensitiveToken, nowMs)
            Action.CANCEL_FORCE_LOCK ->
                cancelForceLock(editorToken, editorDigest, requestId, sensitiveToken, nowMs)
        }
    }

    private fun takeOver(
        editorToken: String,
        editorDigest: String,
        requestId: String,
        sensitiveToken: String,
        nowMs: Long,
    ): Outcome {
        val ui = host.uiState()
        if (ui.guardState == GuardStatus.PARENT_OVERRIDE) {
            return finish(Action.TAKE_OVER, requestId, "NOOP", "TAKE_OVER_NOOP", editorDigest, nowMs)
        }
        // V48: the sensitive PIN already confirms ending the current timer or quiz round, so
        // take-over executes in one step. `takeOverFromWeb()` keeps the used time and skips rest.
        val applied = host.takeOverFromWeb()
        if (applied) clearConfirms(editorDigest)
        // The proof is single-use and is consumed after the action is applied or found to be a
        // no-op.
        ParentSensitiveAuth.consume(
            token = sensitiveToken,
            scope = ParentSensitiveAuth.Scope.TAKE_OVER,
            editorToken = editorToken,
            nowMs = nowMs,
        )
        return finish(
            Action.TAKE_OVER,
            requestId,
            if (applied) "APPLIED" else "NOOP",
            if (applied) "TAKE_OVER_APPLIED" else "TAKE_OVER_NOOP",
            editorDigest,
            nowMs,
        )
    }

    private fun enterChildMode(
        editorDigest: String,
        requestId: String,
        nowMs: Long,
    ): Outcome {
        if (host.uiState().guardState != GuardStatus.PARENT_OVERRIDE) {
            return finish(
                Action.ENTER_CHILD_MODE,
                requestId,
                "NOOP",
                "ENTER_CHILD_NOOP",
                editorDigest,
                nowMs,
            )
        }
        val applied = host.enterChildModeFromWeb()
        if (applied) clearConfirms(editorDigest)
        return finish(
            Action.ENTER_CHILD_MODE,
            requestId,
            if (applied) "APPLIED" else "NOOP",
            if (applied) "ENTER_CHILD_APPLIED" else "ENTER_CHILD_NOOP",
            editorDigest,
            nowMs,
        )
    }

    private fun stopTimer(
        body: JSONObject,
        editorDigest: String,
        requestId: String,
        nowMs: Long,
    ): Outcome {
        val active = host.uiState().sessionState == SessionState.ACTIVE
        val supplied = body.optString("confirmToken", "").trim()
        if (supplied.isNotEmpty()) {
            val failure = validateConfirm(
                token = supplied,
                action = Action.STOP_TIMER,
                requestId = requestId,
                editorDigest = editorDigest,
                nowMs = nowMs,
            )
            if (failure != null) return failure
        } else if (active) {
            // The child's exit timer always asks first; the page must not decide that itself.
            return confirmRequired(
                Action.STOP_TIMER,
                requestId,
                editorDigest,
                "END_TIMER",
                nowMs,
            )
        }
        if (!active) {
            return finish(
                Action.STOP_TIMER,
                requestId,
                "NOOP",
                "STOP_TIMER_NOOP",
                editorDigest,
                nowMs,
            )
        }
        val applied = host.stopTimerFromWeb()
        if (applied) clearConfirms(editorDigest)
        return finish(
            Action.STOP_TIMER,
            requestId,
            if (applied) "APPLIED" else "NOOP",
            if (applied) "STOP_TIMER_APPLIED" else "STOP_TIMER_NOOP",
            editorDigest,
            nowMs,
        )
    }

    private fun startManual(
        body: JSONObject,
        editorDigest: String,
        requestId: String,
        nowMs: Long,
    ): Outcome {
        val requiresPin = host.userConfigPinRequired()
        var pin = ""
        if (requiresPin) {
            val wait = host.sensitiveActionLockedSeconds(nowMs)
            if (wait > 0L) {
                return error(
                    Action.START_MANUAL.name,
                    requestId,
                    "PIN_LOCKED",
                    retryAfterSeconds = wait,
                )
            }
            pin = body.optString("pin", "")
            if (pin.length != 6 || pin.any { !it.isDigit() }) {
                return error(Action.START_MANUAL.name, requestId, "WRONG_PIN")
            }
        }
        val minutes = body.optInt("minutes", -1)
        if (!ManualSessionLimits.isValidWeb(minutes)) {
            return error(Action.START_MANUAL.name, requestId, "INVALID_DURATION")
        }
        val before = host.webManualStartStatus()
        if (!before.eligible) {
            return error(Action.START_MANUAL.name, requestId, "START_BLOCKED")
        }
        return when (
            val result = host.startManualFromWeb(
                pin,
                minutes,
                requirePin = requiresPin,
            )
        ) {
            WebManualStartResult.Ok -> {
                // A pinless start is not a PIN success, so it must not clear another phone's
                // shared sensitive-action lockout.
                if (requiresPin) host.onSensitiveActionResult(success = true, nowMs = nowMs)
                finish(
                    Action.START_MANUAL,
                    requestId,
                    "APPLIED",
                    "START_MANUAL_APPLIED",
                    editorDigest,
                    nowMs,
                )
            }
            WebManualStartResult.InvalidDuration ->
                error(Action.START_MANUAL.name, requestId, "INVALID_DURATION")
            is WebManualStartResult.PinInvalid -> {
                if (!requiresPin) {
                    // Defensive: a pinless call cannot fail PIN validation, but never touch
                    // the shared limiter if it somehow does.
                    error(Action.START_MANUAL.name, requestId, "WRONG_PIN")
                } else {
                    if (result.locked) {
                        host.lockSensitiveActionOut(nowMs)
                    } else {
                        host.onSensitiveActionResult(success = false, nowMs = nowMs)
                    }
                    val retry = host.sensitiveActionLockedSeconds(nowMs)
                    if (retry > 0L) {
                        error(
                            Action.START_MANUAL.name,
                            requestId,
                            "PIN_LOCKED",
                            retryAfterSeconds = retry,
                        )
                    } else {
                        error(Action.START_MANUAL.name, requestId, "WRONG_PIN")
                    }
                }
            }
            is WebManualStartResult.Rejected -> {
                val code = if (
                    result.reason == WebManualStartReason.DEFAULT_PIN
                ) {
                    "DEFAULT_PIN"
                } else {
                    "START_BLOCKED"
                }
                error(Action.START_MANUAL.name, requestId, code)
            }
        }
    }

    private fun forceLock(
        body: JSONObject,
        editorToken: String,
        editorDigest: String,
        requestId: String,
        sensitiveToken: String,
        nowMs: Long,
    ): Outcome {
        val minutes = body.optInt("minutes", -1)
        return when (val result = host.beginForceLockFromWeb(minutes)) {
            ForceLockStartResult.Started -> {
                clearConfirms(editorDigest)
                ParentSensitiveAuth.consume(
                    token = sensitiveToken,
                    scope = ParentSensitiveAuth.Scope.FORCE_LOCK,
                    editorToken = editorToken,
                    nowMs = nowMs,
                )
                finish(
                    Action.FORCE_LOCK,
                    requestId,
                    "APPLIED",
                    "FORCE_LOCK_APPLIED",
                    editorDigest,
                    nowMs,
                )
            }
            ForceLockStartResult.AlreadyActive -> {
                // A race landed on the same desired state; the PIN proved intent but the
                // lease is not extended.
                ParentSensitiveAuth.consume(
                    token = sensitiveToken,
                    scope = ParentSensitiveAuth.Scope.FORCE_LOCK,
                    editorToken = editorToken,
                    nowMs = nowMs,
                )
                finish(
                    Action.FORCE_LOCK,
                    requestId,
                    "NOOP",
                    "FORCE_LOCK_NOOP",
                    editorDigest,
                    nowMs,
                )
            }
            is ForceLockStartResult.Rejected -> error(
                Action.FORCE_LOCK.name,
                requestId,
                forceLockErrorCode(result.reason),
            )
        }
    }

    private fun cancelForceLock(
        editorToken: String,
        editorDigest: String,
        requestId: String,
        sensitiveToken: String,
        nowMs: Long,
    ): Outcome {
        val cancelled = host.cancelForceLockFromWeb()
        ParentSensitiveAuth.consume(
            token = sensitiveToken,
            scope = ParentSensitiveAuth.Scope.FORCE_LOCK,
            editorToken = editorToken,
            nowMs = nowMs,
        )
        if (cancelled) clearConfirms(editorDigest)
        return finish(
            Action.CANCEL_FORCE_LOCK,
            requestId,
            if (cancelled) "APPLIED" else "NOOP",
            if (cancelled) "FORCE_LOCK_CANCELLED" else "FORCE_LOCK_CANCEL_NOOP",
            editorDigest,
            nowMs,
        )
    }

    private fun forceLockErrorCode(reason: ForceLockRejectReason): String = when (reason) {
        ForceLockRejectReason.NOT_READY -> "NOT_READY"
        ForceLockRejectReason.NOT_LOCAL -> "NOT_LOCAL"
        ForceLockRejectReason.NOT_CHILD_MODE -> "NOT_CHILD_MODE"
        ForceLockRejectReason.SETUP_REQUIRED -> "SETUP_REQUIRED"
        ForceLockRejectReason.PIN_NOT_SET -> "PIN_NOT_SET"
        ForceLockRejectReason.INVALID_DURATION -> "INVALID_DURATION"
    }

    /**
     * Compact live state for the control page. All action availability here is advisory; the
     * command handlers repeat the checks under their own lock.
     */
    fun statusJson(): JSONObject {
        val ui = host.uiState()
        val manual = host.webManualStartStatus()
        val quizActive = quizRoundActive()
        val timerActive = ui.sessionState == SessionState.ACTIVE
        val override = ui.guardState == GuardStatus.PARENT_OVERRIDE
        val forceActive = host.forceLockActive()
        // Why the force row cannot start a new lease. Active wins so the row can switch to its
        // cancel form even while another guard condition is temporarily true.
        val forceReason = when {
            forceActive -> "ALREADY_FORCE_LOCKED"
            ui.mode == PolicyMode.NONE -> "NOT_CHILD_MODE"
            ui.mode != PolicyMode.LOCAL -> "NOT_LOCAL"
            !ui.loaded -> "NOT_READY"
            !ui.pinConfigured -> "PIN_NOT_SET"
            ui.setupRequired -> "SETUP_REQUIRED"
            // A temporary unlock is still inside child mode; a parent force lock supersedes it.
            ui.guardState != GuardStatus.ENFORCING &&
                ui.guardState != GuardStatus.STUDY_MODE &&
                ui.guardState != GuardStatus.PARENT_OVERRIDE -> "NOT_CHILD_MODE"
            else -> "OK"
        }
        val manualStart = JSONObject()
            .put("eligible", manual.eligible)
            .put("reason", manual.reason.name)
            .put("requiresPin", host.userConfigPinRequired())
            .put("remainingSeconds", manual.remainingSeconds)
            .put("restRemainingSeconds", manual.restRemainingSeconds)
            .put("outsidePlan", manual.outsidePlan)
            .put("minMinutes", ManualSessionLimits.WEB_MIN_MINUTES)
            .put("maxMinutes", ManualSessionLimits.MAX_MINUTES)
            .put("stepMinutes", ManualSessionLimits.STEP_MINUTES)
            .put("defaultMinutes", ManualSessionLimits.DEFAULT_MINUTES)
        // V45: the parent timer is plan-exempt and launches every configured entertainment,
        // unlimited and (when enabled) study-reward app. The sheet explains that scope; these
        // counts are what the configuration page actually resolved.
        host.manualTimerScope()?.let { scope ->
            manualStart.put(
                "scope",
                JSONObject()
                    .put("entertainmentCount", scope.entertainmentCount)
                    .put("entertainmentAll", scope.entertainmentAll)
                    .put("unlimitedCount", scope.unlimitedCount)
                    .put("studyRewardCount", scope.studyRewardCount)
                    .put("studyRewardIncluded", scope.studyRewardIncluded),
            )
        }
        return JSONObject()
            .put("childModeOn", ui.mode != PolicyMode.NONE)
            .put("guardState", ui.guardState.name)
            .put("sessionState", ui.sessionState.name)
            .put("parentUnlockRemainingSeconds", ui.parentUnlockRemainingSeconds.coerceAtLeast(0L))
            .put(
                "timer",
                JSONObject()
                    .put("active", timerActive)
                    .put(
                        "remainingSeconds",
                        if (timerActive) ui.effectiveRemainingSeconds.coerceAtLeast(0L) else 0L,
                    )
                    .put("restRemainingSeconds", ui.restRemainingSeconds.coerceAtLeast(0L))
                    // V45: the configuration page labels a parent-started timer as
                    // "out-of-plan" instead of the generic countdown.
                    .put("outsidePlan", timerActive && ui.activeSessionOutsidePlan),
            )
            .put("quiz", JSONObject().put("roundActive", quizActive))
            .put(
                "forceLock",
                JSONObject()
                    .put("active", forceActive)
                    .put(
                        "untilEpochMs",
                        if (forceActive) ui.forceLockUntilEpochMs.coerceAtLeast(0L) else 0L,
                    )
                    .put(
                        "remainingSeconds",
                        if (forceActive) ui.forceLockRemainingSeconds.coerceAtLeast(0L) else 0L,
                    )
                    .put(
                        "durationMinutes",
                        if (forceActive) ui.forceLockDurationMinutes else 0,
                    )
                    .put("canCancel", forceActive)
                    .put("requiresPin", true),
            )
            .put("manualStart", manualStart)
            .put(
                "actions",
                JSONObject()
                    .put(
                        "takeOver",
                        JSONObject()
                            .put("enabled", !override && !forceActive)
                            // V48: the parent PIN is the confirmation; no second dialog.
                            .put("requiresConfirm", false)
                            .put(
                                "reason",
                                when {
                                    forceActive -> "FORCE_LOCKED"
                                    override -> "ALREADY_OVERRIDE"
                                    else -> "OK"
                                },
                            ),
                    )
                    .put(
                        "enterChildMode",
                        JSONObject()
                            .put("enabled", override && !forceActive)
                            .put("requiresConfirm", false)
                            .put(
                                "reason",
                                when {
                                    forceActive -> "FORCE_LOCKED"
                                    override -> "OK"
                                    else -> "ALREADY_CHILD_MODE"
                                },
                            ),
                    )
                    .put(
                        "stopTimer",
                        JSONObject()
                            .put("enabled", timerActive && !forceActive)
                            // This action always asks on the TV side, even while the button is
                            // disabled because there is nothing to stop yet.
                            .put("requiresConfirm", true)
                            .put(
                                "reason",
                                when {
                                    forceActive -> "FORCE_LOCKED"
                                    timerActive -> "OK"
                                    else -> "NO_TIMER"
                                },
                            ),
                    )
                    .put(
                        "startManual",
                        JSONObject()
                            .put("enabled", manual.eligible)
                            .put("requiresConfirm", false)
                            .put("reason", manual.reason.name),
                    )
                    .put(
                        "forceLock",
                        JSONObject()
                            .put("enabled", forceReason == "OK")
                            .put("requiresConfirm", false)
                            .put("requiresPin", true)
                            .put("reason", forceReason),
                    )
                    .put(
                        "cancelForceLock",
                        JSONObject()
                            .put("enabled", forceActive)
                            .put("requiresConfirm", false)
                            .put("requiresPin", true)
                            .put("reason", if (forceActive) "OK" else "NO_FORCE_LOCK"),
                    ),
            )
    }

    /** JSON body for an outcome, including the latest control state on every response. */
    fun responseJson(outcome: Outcome): JSONObject {
        val response = JSONObject()
            .put("ok", outcome.ok)
            .put("action", outcome.action)
            .put("requestId", outcome.requestId)
            .put("result", outcome.result)
            .put("code", outcome.code)
            .put("messageKey", outcome.messageKey)
        if (!outcome.ok) response.put("error", outcome.code)
        if (outcome.retryAfterSeconds > 0L) {
            response.put("retryAfterSeconds", outcome.retryAfterSeconds)
        }
        outcome.confirm?.let {
            response.put(
                "confirm",
                JSONObject()
                    .put("token", it.token)
                    .put("reason", it.reason)
                    .put("expiresAtMs", it.expiresAtMs),
            )
        }
        // Best effort: a control response is still useful even if the page is being disabled
        // in the same instant.
        runCatching { response.put("control", statusJson()) }
        return response
    }

    @Synchronized
    fun resetForTest() {
        results.clear()
        requests.clear()
        confirms.clear()
    }

    private fun finish(
        action: Action,
        requestId: String,
        result: String,
        code: String,
        editorDigest: String,
        nowMs: Long,
    ): Outcome {
        results[ResultKey(editorDigest, action, requestId)] = CachedResult(
            result = result,
            code = code,
            messageKey = code,
            atMs = nowMs,
        )
        trim(results, MAX_RESULTS)
        return Outcome(
            ok = true,
            action = action.name,
            requestId = requestId,
            result = result,
            code = code,
            messageKey = code,
        )
    }

    private fun error(
        action: String,
        requestId: String,
        code: String,
        retryAfterSeconds: Long = 0L,
    ): Outcome = Outcome(
        ok = false,
        action = action,
        requestId = requestId,
        result = "ERROR",
        code = code,
        messageKey = code,
        retryAfterSeconds = retryAfterSeconds,
    )

    private fun confirmRequired(
        action: Action,
        requestId: String,
        editorDigest: String,
        reason: String,
        nowMs: Long,
    ): Outcome {
        // A retry that arrives without the token gets a fresh token, but the same requestId
        // never accumulates more than one live confirmation.
        confirms.entries.removeAll { (_, record) ->
            record.action == action &&
                record.requestId == requestId &&
                record.editorDigest == editorDigest
        }
        val token = ParentWebCrypto.randomToken()
        val expiresAt = nowMs + CONFIRM_TTL_MS
        confirms[token] = ConfirmRecord(
            action = action,
            requestId = requestId,
            editorDigest = editorDigest,
            fingerprint = currentFingerprint(),
            reason = reason,
            expiresAtMs = expiresAt,
        )
        trim(confirms, MAX_CONFIRMS)
        return Outcome(
            ok = true,
            action = action.name,
            requestId = requestId,
            result = "CONFIRM_REQUIRED",
            code = "CONFIRM_REQUIRED",
            messageKey = "CONFIRM_REQUIRED",
            confirm = Confirm(token, reason, expiresAt),
        )
    }

    /**
     * Returns null when the token is valid for this exact command and live state. All failures
     * are 409-class errors; a caller with a stale popup must refresh and issue a new request.
     */
    private fun validateConfirm(
        token: String,
        action: Action,
        requestId: String,
        editorDigest: String,
        nowMs: Long,
    ): Outcome? {
        val record = confirms[token]
            ?: return error(action.name, requestId, "STALE_CONFIRM")
        if (record.expiresAtMs <= nowMs) {
            confirms.remove(token)
            return error(action.name, requestId, "CONFIRM_EXPIRED")
        }
        if (record.action != action ||
            record.requestId != requestId ||
            record.editorDigest != editorDigest ||
            record.fingerprint != currentFingerprint()
        ) {
            // A used/foreign token or a state that moved on cannot be retried: make sure it is
            // gone so a second request with the same value does not accidentally match again.
            confirms.remove(token)
            return error(action.name, requestId, "STALE_CONFIRM")
        }
        confirms.remove(token)
        return null
    }

    private fun clearConfirms(editorDigest: String) {
        confirms.entries.removeAll { (_, record) -> record.editorDigest == editorDigest }
    }

    private fun currentFingerprint(): String =
        ParentWebCrypto.sha256Hex(host.controlStateFingerprint())

    private fun quizRoundActive(): Boolean =
        runCatching { host.quizRoundActive() }.getOrDefault(false)

    private fun sweep(nowMs: Long) {
        results.entries.removeAll { nowMs - it.value.atMs > RESULT_TTL_MS }
        requests.entries.removeAll { nowMs - it.value.atMs > RESULT_TTL_MS }
        confirms.entries.removeAll { nowMs - it.value.expiresAtMs > CONFIRM_RETAIN_MS }
    }

    private fun <K, V> trim(map: LinkedHashMap<K, V>, max: Int) {
        while (map.size > max) {
            val first = map.keys.firstOrNull() ?: break
            map.remove(first)
        }
    }
}
