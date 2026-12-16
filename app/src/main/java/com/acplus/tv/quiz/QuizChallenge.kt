package com.acplus.tv.quiz

import com.planyourtv.quiz.*
import com.planyourtv.runtime.FamilyHub
import com.acplus.tv.policy.PolicyModeCoordinator
import com.planyourtv.policy.Activation
import com.planyourtv.policy.LockReason
import com.planyourtv.policy.PolicyFlowTrace
import com.planyourtv.policy.PolicyMode
import com.planyourtv.policy.PolicySource
import com.planyourtv.policy.PolicyUiState
import com.planyourtv.policy.RejectReason
import com.planyourtv.policy.RemotePolicyMode
import com.planyourtv.policy.SessionStartResult
import com.planyourtv.policy.SessionState
import com.planyourtv.policy.quiz.QUIZ_DOC_MAX_MAX_EARNED_SECONDS
import com.planyourtv.policy.quiz.QUIZ_EXTRA_PRACTICE_BATCH
import com.planyourtv.policy.quiz.QUIZ_MAX_EARNED_MINUTES
import com.planyourtv.policy.quiz.QUIZ_MAX_EXPLANATION_CHARS
import com.planyourtv.policy.quiz.QUIZ_MAX_ITEMS
import com.planyourtv.policy.quiz.QUIZ_MAX_PULL_COUNT
import com.planyourtv.policy.quiz.QUIZ_MIN_LOCAL_PULL_COUNT
import com.planyourtv.policy.quiz.QuizConfig
import com.planyourtv.policy.quiz.QuizDictationText
import com.planyourtv.policy.quiz.QuizExtraPracticeGate
import com.planyourtv.policy.quiz.QuizFeedbackHold
import com.planyourtv.policy.quiz.QuizItem
import com.planyourtv.policy.quiz.QuizLevelPackage
import com.planyourtv.policy.quiz.QuizPackageSource
import com.planyourtv.policy.quiz.QuizRun
import com.planyourtv.policy.quiz.QuizTypeFilter
import com.planyourtv.policy.quiz.QuizScoringV6
import com.planyourtv.policy.quiz.QuizSession
import com.planyourtv.policy.quiz.QuizSessionStatus
import com.planyourtv.policy.quiz.QuizSubmission
import com.planyourtv.quiz.QuizQuestionCache
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.acplus.tv.ProductTraits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import kotlin.math.min
import org.json.JSONObject

/**
 * The exam-like challenge state machine. It deliberately lives outside the policy
 * engines and outside the Aerial UI: the only integration point is the same
 * [PolicyModeCoordinator.startLocalManualSession] call the manual lock-screen
 * flow already uses. Every question in the round is answered, including after a
 * wrong answer. After each answer the round stays RUNNING with [QuizRun.feedbackOpen]
 * set, which pauses the next question; only [closeFeedback] resumes it, and the
 * last answer becomes SETTLING at that point so the child reads the feedback
 * before the positive report. The earned session starts only after
 * [completeReview]. Every answer is persisted before the next question so a
 * process restart cannot re-roll the round.
 */
object QuizChallenge {
    private const val TAG = "QuizChallenge"
    const val LOCAL_BANK_SESSION_SOURCE = "local-bank"
    private const val LOCAL_BANK_SESSION_TTL_MS = 7L * 24 * 60 * 60 * 1000L

    sealed interface BeginResult {
        data object Started : BeginResult
        data class Rejected(val code: String) : BeginResult
    }

    sealed interface AnswerOutcome {
        /** The answer is stored; feedback is now open and the round is paused. */
        data object Answered : AnswerOutcome
        /**
         * [message] is safe to show verbatim when the server refused with a
         * business reason; null means the UI falls back to the stable code.
         */
        data class Failed(val code: String, val message: String? = null) : AnswerOutcome
    }

    sealed interface FeedbackOutcome {
        /** Feedback is closed and the next question's full time has started. */
        data object Resumed : FeedbackOutcome
        /**
         * One question group ended and extra practice is available. The session
         * is still RUNNING and unsettled; the group-end dialog owns the choice.
         */
        data class BatchDone(val offer: ExtraPracticeOffer) : FeedbackOutcome
        /** The last answer has settled; the report screen now owns the round. */
        data class Finished(val result: Result) : FeedbackOutcome
        data class Failed(val code: String, val message: String? = null) : FeedbackOutcome
    }

    sealed interface AppendOutcome {
        data object Started : AppendOutcome
        data class Failed(val code: String, val message: String? = null) : AppendOutcome
    }

    /**
     * Read-only numbers the group-end dialog shows. They are computed from the
     * frozen session profile and the same V44 planner the report uses.
     */
    data class ExtraPracticeOffer(
        val thresholdSeconds: Int,
        val earnedSeconds: Int,
        val grantSeconds: Long,
        val capSeconds: Long,
        val quotaRemainingSeconds: Long?,
        /** True when a later wrong answer could drop the score below the threshold. */
        val penaltyPossible: Boolean,
        /**
         * True when another full extra-practice batch can actually be appended:
         * the question budget (pack or local bank) has room and the item cap
         * allows one more batch.
         */
        val canContinue: Boolean = true,
    ) {
        /** The most this round can grant: the lower of the per-session cap and today's quota. */
        val ceilingSeconds: Long
            get() = minOf(capSeconds, quotaRemainingSeconds ?: capSeconds)

        val deficitSeconds: Int
            get() = (thresholdSeconds - earnedSeconds).coerceAtLeast(0)

        val unlockReached: Boolean
            get() = thresholdSeconds == 0 || earnedSeconds >= thresholdSeconds

        /** Below the threshold there is deliberately no result button. */
        val viewResultVisible: Boolean
            get() = unlockReached && grantSeconds > 0L

        /** The result button is the only way out below the threshold. */
        val resultVisible: Boolean
            get() = viewResultVisible
    }

    sealed interface ReviewOutcome {
        /** The earned session is running and the quiz record has been cleared. */
        data object Started : ReviewOutcome
        /** No time was earned; the quiz record has been cleared. */
        data object Cleared : ReviewOutcome
        /** The review is still readable and the policy engine refused to start. */
        data class Failed(val code: String) : ReviewOutcome

        /** Stable label for logs; R8 renames the classes themselves in release builds. */
        fun logLabel(): String = when (this) {
            Started -> "STARTED"
            Cleared -> "CLEARED"
            is Failed -> "FAILED($code)"
        }
    }

    /**
     * Outcome of a child-confirmed exit from a running round.
     *
     * Unlike [abandon], this path owns the server round: a unified QB run is
     * cancelled so the next entry starts over at the level picker, and only a
     * crash / process death keeps a round resumable.
     */
    sealed interface RunningExitResult {
        /** The round is gone; the next entry starts from the level picker. */
        data object Cleared : RunningExitResult
        /**
         * The round could not be ended (local storage failed or the server was
         * unreachable). It stays resumable and the screen offers a retry.
         */
        data object Kept : RunningExitResult
    }

    data class Result(
        val correct: Boolean,
        val timedOut: Boolean,
        val correctIndex: Int,
        val explanation: String,
        val correctCount: Int,
        val earnedMinutes: Int,
        val earnedSeconds: Int,
    )

    /**
     * Starts a round. Local rounds use [levelId] to pick one of the parent
     * designed levels; a null id falls back to the first level for old callers.
     * Cloud/hosted rounds ignore the id and keep their own scope.
     */
    @Synchronized
    fun start(
        nowMs: Long = System.currentTimeMillis(),
        levelId: String? = null,
    ): BeginResult {
        val policy = PolicyModeCoordinator.state.value
        // Unbound TV: locally produced bank. Bound TV: the cloud source. The
        // engine reserves only from the scope selected by the policy mode.
        // Legacy redemption is a manual grant too; it has no local window, so the
        // phone is the authority instead of LockReason.MANUAL_WAITING.
        val redeemManual = isBoundRedeem(policy)
        // A waiting manual grant (the phone precomputed the time for a redemption)
        // reports PENDING with lockReason NONE. It is still the same manual channel.
        val manualPending = policy.activation == Activation.MANUAL &&
            policy.sessionState == SessionState.PENDING
        val localMode = policy.mode == PolicyMode.LOCAL
        val hostedMode = policy.mode == PolicyMode.CLOUD &&
            (policy.source == PolicySource.HOSTED || redeemManual)
        val policyReady = (localMode || hostedMode) &&
            policy.activation == Activation.MANUAL &&
            !policy.noTimedApps &&
            (policy.lockReason == LockReason.MANUAL_WAITING || redeemManual ||
                manualPending) &&
            policy.sessionState != SessionState.ACTIVE
        PolicyFlowTrace.event(
            "quiz.start.check",
            "mode" to policy.mode,
            "source" to policy.source,
            "activation" to policy.activation,
            "session" to policy.sessionState,
            "lock" to policy.lockReason,
            "redeemManual" to redeemManual,
            "manualPending" to manualPending,
            "noTimedApps" to policy.noTimedApps,
            "ready" to policyReady,
        )
        if (!policyReady) {
            PolicyFlowTrace.event("quiz.start.reject", "reason" to "NOT_AVAILABLE")
            return BeginResult.Rejected("NOT_AVAILABLE")
        }

        if (localMode) {
            var state = QuizRuntime.refresh()
            val existing = state.session
            if (existing != null) {
                when (existing.status) {
                    QuizSessionStatus.READY -> {
                        if (existing.source == QbClient.CLOUD_SESSION_SOURCE) {
                            return BeginResult.Rejected("NOT_READY")
                        }
                        // A session left by the old publish flow becomes bank
                        // rows before the first bank-backed round.
                        if (!QuizRecovery.importLegacyLocalReady(nowMs)) {
                            return BeginResult.Rejected("NOT_READY")
                        }
                        state = QuizRuntime.refresh()
                    }
                    QuizSessionStatus.DRAFT -> {
                        QuizSessionStore.clearSession()
                        QuizRuntime.refresh()
                    }
                    QuizSessionStatus.RUNNING -> return BeginResult.Rejected("ALREADY_RUNNING")
                    else -> return BeginResult.Rejected("NOT_READY")
                }
            }
            return startLocalRound(nowMs, levelId)
        }

        val state = QuizRuntime.refresh()
        val session = state.session ?: return BeginResult.Rejected("NOT_READY")
        if (session.status != QuizSessionStatus.READY) {
            return BeginResult.Rejected(if (session.status == QuizSessionStatus.RUNNING) "ALREADY_RUNNING" else "NOT_READY")
        }
        if (session.expiresAt <= nowMs) {
            QuizQuestionCache.release(session.id)
            QuizSessionStore.clearSession()
            QuizRuntime.refresh()
            return BeginResult.Rejected("EXPIRED")
        }
        // Cloud pack round: the items carry the answers and the engine grades,
        // rewards and settles locally exactly like a local-bank round; the
        // network is only used for the pack fetch and the best-effort result
        // report. No question-cache reservation happens here.
        if (session.cloudRunUid != null) {
            return startUnifiedRound(session, nowMs)
        }
        // Pre-unified cloud attempts are gone together with the legacy QB
        // attempt endpoints. Recovery normally discards them first; if one still
        // reaches here, drop it explicitly instead of resuming a dead round.
        Log.w(TAG, "refusing pre-unified cloud session: id=${session.id}")
        QuizQuestionCache.clearCloudScopes()
        QuizSessionStore.clearSession()
        QuizRuntime.refresh()
        return BeginResult.Rejected("NOT_READY")
    }

    /**
     * Starts a READY cloud pack round. The items carry the answers, so grading
     * is local; the option shuffle must move the answer indices with the
     * options exactly like a local-bank round.
     */
    private fun startUnifiedRound(session: QuizSession, nowMs: Long): BeginResult {
        if (session.items.isEmpty()) return BeginResult.Rejected("NOT_READY")
        // Read-aloud items are rendered by the dedicated read-aloud page and
        // scored through answerReadAloudCloud; the option shuffle below leaves
        // them untouched.
        val items = if (session.config.shuffleOptions) {
            shuffleOptions(session.items)
        } else {
            session.items
        }
        val startedRun = QuizRun(
            startedAt = nowMs,
            startedDate = QuizSessionStore.today(nowMs),
            index = 0,
            deadlineAt = nowMs + items[0].timeLimitSec * 1_000L,
        )
        val running = session.copy(
            status = QuizSessionStatus.RUNNING,
            items = items,
            run = startedRun,
            // 本地执行轮次的加练可用标记在取包时算出（服务端对这类轮次恒不提示），
            // 这里必须原样带进 RUNNING，组末弹窗靠它判断还能不能继续加练。
            cloudAutoExtraPrompt = session.cloudAutoExtraPrompt,
            updatedAt = nowMs,
        )
        if (!QuizSessionStore.saveSession(running)) {
            return BeginResult.Rejected("STORAGE")
        }
        QuizRuntime.refresh()
        PolicyFlowTrace.event(
            "quiz.start.ok",
            "source" to "CLOUD_RUN",
            "questions" to items.size,
        )
        return BeginResult.Started
    }

    /**
     * An explicit id names exactly one enabled package; without one, take the
     * first enabled package in the parent's order that can supply at least one
     * question. Paused levels never reach the child, even through a stale id.
     */
    private fun resolveLocalLevel(
        levelId: String?,
        packages: List<QuizLevelPackage>,
        nowMs: Long,
        subjectUserId: String?,
    ): QuizLevelPackage? {
        if (!levelId.isNullOrBlank()) {
            return packages.firstOrNull { it.id == levelId && it.enabled }
        }
        return packages.firstOrNull {
            it.enabled && QuizQuestionCache.packageAvailability(
                it,
                nowMs,
                subjectUserId = subjectUserId,
                activeSubjectUserId = subjectUserId,
            ).available > 0
        }
    }

    /**
     * Local rounds are created at start time from the bank; there is no READY
     * session to publish. The reservation and the session write are paired so a
     * failed save cannot leave questions stranded in RESERVED.
     */
    private fun startLocalRound(nowMs: Long, levelId: String?): BeginResult {
        // One read supplies the document and its package extension. A missing,
        // invalid or broken package list is refused instead of silently falling
        // back to stale legacy keys the parent can no longer see.
        val loaded = when (val result = QuizLevelPackageStore.load(nowMs)) {
            is QuizLevelPackageStore.LoadResult.Ok -> result
            is QuizLevelPackageStore.LoadResult.Unreadable,
            QuizLevelPackageStore.LoadResult.Storage ->
                return BeginResult.Rejected("DOCUMENT_UNREADABLE")
        }
        val plan = when (val planned = QuizLocalRoundPlanner.plan(
            loaded.document,
            nowMs,
            loaded.packages,
        )) {
            is QuizLocalPlanResult.Ready -> planned.plan
            is QuizLocalPlanResult.Rejected -> return BeginResult.Rejected(planned.code)
        }
        // The round runs for the child the TV is switched to. Public seed rows
        // are shared; every private row belongs to exactly one member.
        val family = FamilyHub.state.value
        val subject = family.activeUserId.takeIf { family.ready }
        val config = plan.config
        // A paused level that is still selected on a stale dialog gets its own
        // reason instead of looking like a deleted level. Without an id, take
        // the first enabled package that can actually supply a question.
        if (!levelId.isNullOrBlank() &&
            plan.packages.any { it.id == levelId && !it.enabled }
        ) {
            return BeginResult.Rejected("LEVEL_PAUSED")
        }
        val target = resolveLocalLevel(levelId, plan.packages, nowMs, subject)
            ?: return BeginResult.Rejected("NO_LEVELS")
        val explicitLevel = !levelId.isNullOrBlank()
        val scope = QuizQuestionCache.LOCAL_SCOPE
        val availability = QuizQuestionCache.packageAvailability(
            target,
            nowMs,
            subjectUserId = subject,
            activeSubjectUserId = subject,
        )
        // A level containing read-aloud sources never silently starts without
        // them: missing device support, scoring key, consent or rows each get
        // their own refusal so the phone page can name the exact setup step.
        // A mixed source draws read-aloud rows too, so it needs the same setup
        // gate even though it has no explicit read-aloud source.
        val mixedReadAloud = target.sources.any { source ->
            source is QuizPackageSource.Course &&
                source.answerKind == QuizTypeFilter.ANY &&
                QuizQuestionCache.availableTypeCounts(
                    answerScope = source.queryScope,
                    subjectUserId = subject,
                    activeSubjectUserId = subject,
                    origin = source.origin,
                ).readAloud > 0
        }
        readAloudStartIssue(target, availability, mixedReadAloud)?.let {
            return BeginResult.Rejected(it)
        }
        // Dictation needs no scoring key or consent on any shell, but an empty
        // derived bank must not start a round that silently omits those sources.
        dictationStartIssue(target, availability)?.let { return BeginResult.Rejected(it) }
        val unused = availability.available
        if (unused <= 0) return BeginResult.Rejected("LOCAL_BANK_EMPTY")
        // Any level the child explicitly picked, including wrong review, must
        // supply the full configured round. Only the legacy caller without a
        // level id keeps the old clamp.
        val requiresFullRound = explicitLevel
        if (requiresFullRound && unused < config.pullCount) {
            return BeginResult.Rejected("LOCAL_BANK_INSUFFICIENT")
        }
        val count = if (requiresFullRound) config.pullCount else min(config.pullCount, unused)
        val required = if (requiresFullRound) config.pullCount else 1
        val roundId = QbClient.SESSION_ID_PREFIX + UUID.randomUUID().toString().replace("-", "")
        val reserved = try {
            QuizQuestionCache.reservePackageForRound(
                level = target,
                count = count,
                sessionId = roundId,
                minRequired = required,
                nowMs = nowMs,
                scopeKey = scope,
                subjectUserId = subject,
            )
        } catch (_: QuizQuestionCache.CacheException) {
            return BeginResult.Rejected("CACHE_UNAVAILABLE")
        }
        if (reserved.isEmpty()) return BeginResult.Rejected("LOCAL_BANK_INSUFFICIENT")

        val published = reserved.map { publishReserved(it, config.defaultTimeLimitSec) }
        val items = if (config.shuffleOptions) shuffleOptions(published) else published
        if (items.isEmpty()) {
            QuizQuestionCache.settleRound(roundId, scope, emptyList(), nowMs)
            return BeginResult.Rejected("LOCAL_BANK_EMPTY")
        }
        // Keep the configured legacy field untouched; v5 ignores it. Only the
        // reserved count is frozen into the round snapshot. The shared codec
        // still enforces its configured-pull range, so a legacy no-id start
        // with a short bank must not persist a snapshot the next load rejects
        // as unreadable; the round itself is always driven by [items].
        val runtimeConfig = config.copy(
            pullCount = items.size.coerceIn(QUIZ_MIN_LOCAL_PULL_COUNT, QUIZ_MAX_PULL_COUNT),
        )
        val run = QuizRun(
            startedAt = nowMs,
            startedDate = QuizSessionStore.today(nowMs),
            index = 0,
            deadlineAt = nowMs + items[0].timeLimitSec * 1_000L,
        )
        val session = QuizSession(
            id = roundId,
            source = LOCAL_BANK_SESSION_SOURCE,
            createdAt = nowMs,
            updatedAt = nowMs,
            expiresAt = nowMs + LOCAL_BANK_SESSION_TTL_MS,
            status = QuizSessionStatus.RUNNING,
            language = "zh",
            config = runtimeConfig,
            items = items,
            run = run,
            // The payout is decided by the document as it was at start: a later
            // edit or midnight itself must not rewrite this round's reward.
            docRevision = plan.document.revision,
            docEtag = plan.document.etag,
            levelsEtag = plan.document.levelsEtag,
            dayType = plan.dayType.name,
            rewardProfile = plan.profile,
            // Extra practice must draw from the same package and child even if
            // the active switch or a level edit lands mid-round.
            localLevelId = target.id,
            localSubjectUserId = subject,
        )
        if (!QuizSessionStore.saveSession(session)) {
            QuizQuestionCache.settleRound(roundId, scope, emptyList(), nowMs)
            return BeginResult.Rejected("STORAGE")
        }
        QuizRuntime.refresh()
        PolicyFlowTrace.event(
            "quiz.start.ok",
            "source" to "LOCAL",
            "questions" to items.size,
        )
        return BeginResult.Started
    }

    /**
     * Read-aloud start gates, in the order the parent can fix them. A level
     * without read-aloud sources is unaffected. Returning the first issue keeps
     * the refusal concrete; a selected level never falls through to a
     * choice-only round when one of its sources cannot be executed.
     */
    @VisibleForTesting
    internal fun readAloudStartIssue(
        target: QuizLevelPackage,
        availability: QuizQuestionCache.PackageAvailability,
        /** A mixed source can draw read-aloud rows without listing one. */
        mixedReadAloud: Boolean = false,
        phone: Boolean = ProductTraits.isPhone,
    ): String? {
        val readAloud = target.readAloudSourceIndexes()
        if (readAloud.isEmpty() && !mixedReadAloud) return null
        // The TV has no recording UI; hiding the entry is not enough because a
        // level id can still be passed from a stale or synced document.
        if (!phone) return "READ_ALOUD_UNSUPPORTED_DEVICE"
        if (!ReadAloudScoringStore.configured()) return "READ_ALOUD_KEY_MISSING"
        if (!ReadAloudScoringStore.consentAccepted()) return "READ_ALOUD_CONSENT_MISSING"
        if (readAloud.any { availability.sourceCounts.getOrElse(it) { 0 } <= 0 }) {
            return "READ_ALOUD_BANK_EMPTY"
        }
        return null
    }

    /**
     * Dictation start gates. It runs on every shell and needs neither a scoring
     * key nor consent, but at least one derived row per dictation source is
     * mandatory. An empty bank refuses instead of silently dropping those
     * questions from the round.
     */
    @VisibleForTesting
    internal fun dictationStartIssue(
        target: QuizLevelPackage,
        availability: QuizQuestionCache.PackageAvailability,
    ): String? {
        val dictation = target.dictationSourceIndexes()
        if (dictation.isEmpty()) return null
        if (dictation.any { availability.sourceCounts.getOrElse(it) { 0 } <= 0 }) {
            return "DICTATION_BANK_EMPTY"
        }
        return null
    }

    /**
     * A drawn row becomes a session item. Choice questions and dictation keep
     * the round's default time limit (2026-12-08: dictation timing is just the
     * quiz's configured per-question limit); a read-aloud item keeps its own
     * recording window, because the generic limit would cut long readings short.
     */
    @VisibleForTesting
    internal fun publishReserved(
        cached: QuizQuestionCache.CachedQuestion,
        defaultTimeLimitSec: Int,
    ): QuizItem {
        val item = cached.question.copy(
            cacheId = cached.cacheId,
            sourceKind = cached.sourceKind,
            sourceRef = cached.sourceRef.orEmpty(),
        )
        if (item.isReadAloud) return item
        return item.copy(
            timeLimitSec = defaultTimeLimitSec,
            recommendedTimeSec = defaultTimeLimitSec,
        )
    }

    fun answer(
        selectedIndex: Int?,
        timedOut: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): AnswerOutcome = answer(
        selectedIndices = if (selectedIndex == null) emptyList() else listOf(selectedIndex),
        timedOut = timedOut,
        nowMs = nowMs,
    )

    /**
     * Commits one answer. Single-choice callers pass a one-element list; a
     * multiple-choice caller passes the complete confirmed set. The submission
     * stores display-order indices for feedback, while the cache and cloud
     * mapping convert back through [QuizItem.optionOrder].
     */
    @Synchronized
    fun answer(
        selectedIndices: List<Int>,
        timedOut: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): AnswerOutcome {
        val state = QuizRuntime.refresh()
        val session = state.session ?: return AnswerOutcome.Failed("NOT_RUNNING")
        if (session.status != QuizSessionStatus.RUNNING) return AnswerOutcome.Failed("NOT_RUNNING")
        val run = session.run ?: return AnswerOutcome.Failed("NOT_RUNNING")
        if (run.feedbackOpen) return AnswerOutcome.Failed("FEEDBACK_OPEN")
        val item = session.items.getOrNull(run.index) ?: return AnswerOutcome.Failed("STATE")
        // Read-aloud answers go through answerReadAloud and dictation answers
        // through answerDictation; a tap path must never grade either as a
        // choice question.
        if (item.isReadAloud || item.isDictation) {
            return AnswerOutcome.Failed("WRONG_ANSWER_KIND")
        }
        // One answer per question, ever. This is the final guard behind the UI's
        // submitting flag: a timeout and a tap can race, but only the first call
        // can append a submission and therefore only one score applies.
        if (run.submissions.any { it.questionId == item.questionId }) {
            return AnswerOutcome.Failed("DUPLICATE_ANSWER")
        }
        // A tap that lands after the deadline must never beat the clock, even if
        // the 1 Hz UI timer has not fired yet.
        val expired = timedOut || nowMs >= run.deadlineAt
        val chosen = selectedIndices.distinct().sorted()
        if (!expired) {
            if (chosen.isEmpty() || chosen.any { it !in item.options.indices }) {
                return AnswerOutcome.Failed("INVALID_ANSWER")
            }
            if (!item.isMultipleChoice && chosen.size != 1) {
                return AnswerOutcome.Failed("INVALID_ANSWER")
            }
        }
        // Cloud pack rounds and local-bank rounds share this exact judging:
        // the pack carries the answers, so nothing here depends on the network.
        val correct = !expired && chosen.isNotEmpty() && chosen.toSet() == item.correctIndices.toSet()
        // v6 freezes the nominal feedback floor when the answer is recorded, so
        // a later config edit cannot shorten the stay this child already sees.
        // v5 records keep null and use their historical answerDisplaySec.
        val feedbackHoldMs = QuizFeedbackHold.frozenHoldMs(
            correct = correct,
            timedOut = expired,
            extraHoldSec = session.config.feedbackExtraHoldSec,
            originSchemaVersion = session.originSchemaVersion,
        )
        val submission = QuizSubmission(
            questionId = item.questionId,
            selectedIndex = if (expired) null else chosen.firstOrNull(),
            correct = correct,
            timedOut = expired,
            answeredAt = nowMs,
            feedbackHoldMs = feedbackHoldMs,
            selectedIndices = if (expired || !item.isMultipleChoice) emptyList() else chosen,
        )
        return commitSubmission(session, run, item, submission, nowMs)
    }

    /**
     * Commits one read-aloud answer. Scoring happens before this call: a failed
     * scoring request must leave the round untouched and be retried by the
     * answer page. It is not a wrong answer and must never produce a fabricated
     * score. [recordedAt] is when the recording stopped, so a slow network
     * response cannot turn a timely recording into a timeout.
     */
    @Synchronized
    fun answerReadAloud(
        score: Int?,
        timedOut: Boolean,
        recordedAt: Long,
        nowMs: Long = System.currentTimeMillis(),
    ): AnswerOutcome {
        val state = QuizRuntime.refresh()
        val session = state.session ?: return AnswerOutcome.Failed("NOT_RUNNING")
        if (session.status != QuizSessionStatus.RUNNING) return AnswerOutcome.Failed("NOT_RUNNING")
        val run = session.run ?: return AnswerOutcome.Failed("NOT_RUNNING")
        if (run.feedbackOpen) return AnswerOutcome.Failed("FEEDBACK_OPEN")
        val item = session.items.getOrNull(run.index) ?: return AnswerOutcome.Failed("STATE")
        if (!item.isReadAloud) return AnswerOutcome.Failed("WRONG_ANSWER_KIND")
        // Cloud rounds are scored by the server; their answers go through
        // answerReadAloudCloud and never carry a client-computed score.
        if (session.cloudRunUid != null) {
            return AnswerOutcome.Failed("READ_ALOUD_CLOUD_UNSUPPORTED")
        }
        if (run.submissions.any { it.questionId == item.questionId }) {
            return AnswerOutcome.Failed("DUPLICATE_ANSWER")
        }
        val spec = item.readAloud ?: return AnswerOutcome.Failed("STATE")
        if (recordedAt <= 0L) return AnswerOutcome.Failed("INVALID_ANSWER")
        if (timedOut) {
            // A timeout means no recording was accepted, so a score would be
            // fabricated; the round still counts it as an incorrect answer.
            if (score != null) return AnswerOutcome.Failed("INVALID_ANSWER")
        } else if (score == null || score !in 0..100) {
            return AnswerOutcome.Failed("INVALID_ANSWER")
        }
        val correct = !timedOut && score != null && score >= spec.passScore
        // Freeze the same nominal hold as a choice answer: a wrong reading shows
        // the correction audio and needs the same explanation time.
        val feedbackHoldMs = QuizFeedbackHold.frozenHoldMs(
            correct = correct,
            timedOut = timedOut,
            extraHoldSec = session.config.feedbackExtraHoldSec,
            originSchemaVersion = session.originSchemaVersion,
        )
        val submission = QuizSubmission(
            questionId = item.questionId,
            selectedIndex = null,
            correct = correct,
            timedOut = timedOut,
            answeredAt = recordedAt,
            feedbackHoldMs = feedbackHoldMs,
            selectedIndices = emptyList(),
            score = if (timedOut) null else score,
        )
        return commitSubmission(session, run, item, submission, nowMs)
    }

    /**
     * Commits one dictation answer. The prompt is the answer, so grading is a
     * case-insensitive letter comparison; the page only sends letters. A
     * timeout keeps whatever the child had typed (the feedback page shows it)
     * but is always wrong. [answeredAt] is when the answer was submitted, so a
     * slow save cannot turn a timely spelling into a timeout.
     */
    @Synchronized
    fun answerDictation(
        textAnswer: String?,
        timedOut: Boolean,
        answeredAt: Long,
        nowMs: Long = System.currentTimeMillis(),
    ): AnswerOutcome {
        val state = QuizRuntime.refresh()
        val session = state.session ?: return AnswerOutcome.Failed("NOT_RUNNING")
        if (session.status != QuizSessionStatus.RUNNING) return AnswerOutcome.Failed("NOT_RUNNING")
        val run = session.run ?: return AnswerOutcome.Failed("NOT_RUNNING")
        if (run.feedbackOpen) return AnswerOutcome.Failed("FEEDBACK_OPEN")
        val item = session.items.getOrNull(run.index) ?: return AnswerOutcome.Failed("STATE")
        if (!item.isDictation) return AnswerOutcome.Failed("WRONG_ANSWER_KIND")
        // The pack must carry the spelling; without it there is nothing to
        // grade locally, and server grading is no longer a fallback.
        if (!item.answerKnown) return AnswerOutcome.Failed("DICTATION_ANSWER_UNKNOWN")
        if (run.submissions.any { it.questionId == item.questionId }) {
            return AnswerOutcome.Failed("DUPLICATE_ANSWER")
        }
        if (answeredAt <= 0L) return AnswerOutcome.Failed("INVALID_ANSWER")
        if (!timedOut && textAnswer.isNullOrBlank()) {
            return AnswerOutcome.Failed("INVALID_ANSWER")
        }
        // Normalize before the length guard so a stylus/IME path that inserts
        // decoration cannot smuggle in an overlong answer.
        val normalized = QuizDictationText.normalizeInput(textAnswer.orEmpty())
        if (normalized.length > QuizDictationText.MAX_INPUT_LETTERS) {
            return AnswerOutcome.Failed("INVALID_ANSWER")
        }
        val correct = !timedOut && QuizDictationText.isMatch(item.prompt, normalized)
        // Freeze the same nominal hold as a choice answer; a wrong spelling
        // shows the answer and hints for the same explanation time.
        val feedbackHoldMs = QuizFeedbackHold.frozenHoldMs(
            correct = correct,
            timedOut = timedOut,
            extraHoldSec = session.config.feedbackExtraHoldSec,
            originSchemaVersion = session.originSchemaVersion,
        )
        val submission = QuizSubmission(
            questionId = item.questionId,
            selectedIndex = null,
            correct = correct,
            timedOut = timedOut,
            answeredAt = answeredAt,
            feedbackHoldMs = feedbackHoldMs,
            selectedIndices = emptyList(),
            textAnswer = normalized,
        )
        return commitSubmission(session, run, item, submission, nowMs)
    }

    /**
     * Commits one cloud read-aloud answer. The audio (or the timeout marker)
     * goes to the QB scoring endpoint; the returned score / correctness are
     * authoritative and are mirrored into the session submission. Retrying the
     * same [clientRequestId] replays the stored outcome instead of consuming a
     * new attempt, which is how a lost response is recovered. The item itself
     * stays serverJudged=false — the read-aloud item codec forbids patching
     * server results into it.
     */
    @Synchronized
    fun answerReadAloudCloud(
        wav: ByteArray?,
        timedOut: Boolean,
        recordedAt: Long,
        clientRequestId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): AnswerOutcome {
        val state = QuizRuntime.refresh()
        val session = state.session ?: return AnswerOutcome.Failed("NOT_RUNNING")
        if (session.status != QuizSessionStatus.RUNNING) return AnswerOutcome.Failed("NOT_RUNNING")
        val run = session.run ?: return AnswerOutcome.Failed("NOT_RUNNING")
        if (run.feedbackOpen) return AnswerOutcome.Failed("FEEDBACK_OPEN")
        val item = session.items.getOrNull(run.index) ?: return AnswerOutcome.Failed("STATE")
        if (!item.isReadAloud) return AnswerOutcome.Failed("WRONG_ANSWER_KIND")
        if (session.cloudRunUid == null) return AnswerOutcome.Failed("STATE")
        if (run.submissions.any { it.questionId == item.questionId }) {
            return AnswerOutcome.Failed("DUPLICATE_ANSWER")
        }
        val spec = item.readAloud ?: return AnswerOutcome.Failed("STATE")
        if (recordedAt <= 0L) return AnswerOutcome.Failed("INVALID_ANSWER")
        if (timedOut) {
            if (wav != null && wav.isNotEmpty()) return AnswerOutcome.Failed("INVALID_ANSWER")
        } else if (wav == null || wav.isEmpty()) {
            return AnswerOutcome.Failed("INVALID_ANSWER")
        }
        val orderNo = CloudRunClient.orderNoOf(item.questionId)
            ?: return AnswerOutcome.Failed("STATE")
        if (orderNo != run.index + 1) return AnswerOutcome.Failed("STATE")
        val spentMs = item.timeLimitSec * 1_000L - (run.deadlineAt - recordedAt).coerceAtLeast(0L)
        val elapsedSec = spentMs.coerceIn(0L, 3_600_000L).toInt() / 1_000
        val call = try {
            CloudRunClient.scoreReadAloud(
                session = session,
                orderNo = orderNo,
                clientRequestId = clientRequestId,
                audio = wav,
                timedOut = timedOut,
                elapsedSec = elapsedSec,
            )
        } catch (error: CloudRunClient.RunExpiredException) {
            Log.w(TAG, "read-aloud refused: run expired", error)
            return AnswerOutcome.Failed("EXPIRED", "本轮答题已经结束，请返回重新选择关卡")
        } catch (error: QbClient.QbContractException) {
            Log.e(TAG, "read-aloud contract failed", error)
            return AnswerOutcome.Failed("CONTRACT")
        } catch (error: QbClient.QbException) {
            val rejection = readAloudRejection(error)
            // The server already has this answer (the response was lost, or the
            // app restarted and this retry used a new idempotency key). Rebuild
            // the session from the authoritative run state so the child sees
            // the real result instead of a dead, apparently unanswered question.
            if (rejection is AnswerOutcome.Failed &&
                rejection.code == "READ_ALOUD_ALREADY_ANSWERED" &&
                recoverReadAloudAnswer(session, run, item, orderNo, recordedAt, nowMs)
            ) {
                Log.w(TAG, "read-aloud already answered server-side; outcome recovered from pack")
                QuizRuntime.refresh()
                return AnswerOutcome.Answered
            }
            return rejection
        } catch (error: IOException) {
            Log.w(TAG, "read-aloud failed", error)
            return AnswerOutcome.Failed("NETWORK")
        }
        val result = call.result
        if (result.optString("runUid", "").trim() != session.cloudRunUid) {
            return AnswerOutcome.Failed("CONTRACT")
        }
        if (result.optInt("orderNo", 0) != orderNo) return AnswerOutcome.Failed("CONTRACT")
        if (!"READ_ALOUD".equals(result.optString("questionType", "").trim(), ignoreCase = true)) {
            return AnswerOutcome.Failed("CONTRACT")
        }
        val passScore = result.optInt("passScore", 0)
        if (passScore != spec.passScore) return AnswerOutcome.Failed("CONTRACT")
        val serverTimedOut = result.optBoolean("timedOut", false)
        val serverCorrect = result.optBoolean("correct", false)
        if (serverTimedOut && serverCorrect) return AnswerOutcome.Failed("CONTRACT")
        val score = if (result.isNull("readAloudScore")) {
            null
        } else {
            result.optInt("readAloudScore", -1)
        }
        if (serverTimedOut) {
            // A timeout carries no score; a replay of an already-scored
            // question comes back with timedOut=false above and is handled
            // by the scored branch.
            if (score != null) return AnswerOutcome.Failed("CONTRACT")
        } else {
            if (score == null || score !in 0..100) return AnswerOutcome.Failed("CONTRACT")
            if (serverCorrect != (score >= passScore)) return AnswerOutcome.Failed("CONTRACT")
        }
        val rewardSeconds = result.optInt("rewardSeconds", 0)
        val penaltySeconds = result.optInt("penaltySeconds", 0)
        if (rewardSeconds !in 0..QUIZ_DOC_MAX_MAX_EARNED_SECONDS ||
            penaltySeconds !in 0..QUIZ_DOC_MAX_MAX_EARNED_SECONDS ||
            (rewardSeconds > 0 && penaltySeconds > 0)
        ) {
            return AnswerOutcome.Failed("CONTRACT")
        }
        val submission = QuizSubmission(
            questionId = item.questionId,
            selectedIndex = null,
            correct = serverCorrect,
            timedOut = serverTimedOut,
            answeredAt = recordedAt,
            feedbackHoldMs = QuizFeedbackHold.frozenHoldMs(
                correct = serverCorrect,
                timedOut = serverTimedOut,
                extraHoldSec = session.config.feedbackExtraHoldSec,
                originSchemaVersion = session.originSchemaVersion,
            ),
            selectedIndices = emptyList(),
            rewardSeconds = rewardSeconds,
            penaltySeconds = penaltySeconds,
            score = score,
        )
        val nextIndex = run.index + 1
        val nextItem = session.items.getOrNull(nextIndex)
        val nextRun = run.copy(
            index = nextIndex,
            correctCount = run.correctCount + if (serverCorrect) 1 else 0,
            earnedPoints = run.earnedPoints + if (serverCorrect) item.points else 0,
            feedbackOpen = true,
            feedbackRemainingMs = nextItem?.timeLimitSec?.times(1_000L) ?: 0L,
            submissions = run.submissions + submission,
        )
        val answered = session.copy(
            run = nextRun,
            cloudRunToken = call.credential.token,
            cloudRunTokenExpiresAt = call.credential.tokenExpiresAt,
            // 加练可用标记由取包时的冻结预算决定，服务端对本地执行的轮次不提示；
            // 答完一题不会改变「还能不能加练」，原样保留即可。
            cloudAutoExtraPrompt = session.cloudAutoExtraPrompt,
            updatedAt = nowMs,
        )
        if (!QuizSessionStore.saveSession(answered)) return AnswerOutcome.Failed("STORAGE")
        QuizRuntime.refresh()
        return AnswerOutcome.Answered
    }

    /**
     * Scoring rejection → UI retry code. The api code is the primary contract
     * (400 unusable audio, 409 conflict, 429 quota / throttle, 503 definite
     * scoring failure); the message text only separates the cases the QB
     * documents with the same code. Messages themselves reach the child
     * verbatim, so no server detail is invented here.
     */
    private fun readAloudRejection(error: QbClient.QbException): AnswerOutcome {
        Log.w(
            TAG,
            "read-aloud refused: http=${error.httpCode} code=${error.apiCode}",
            error,
        )
        val message = error.businessMessage
        val code = when {
            error.httpCode == 401 || error.apiCode == 401 -> "EXPIRED"
            // 2026-12-09: QB no longer rate-limits; 429 only means the family
            // 30-day window is exhausted and carries the next available time.
            // The server message is shown verbatim, retry is pointless.
            error.apiCode == 429 -> "READ_ALOUD_EXHAUSTED"
            error.apiCode == 400 -> "READ_ALOUD_INVALID_AUDIO"
            error.apiCode == 409 && message?.contains("正在评分") == true -> "READ_ALOUD_SCORING"
            error.apiCode == 409 && message?.contains("已经评过") == true ->
                "READ_ALOUD_ALREADY_ANSWERED"
            error.apiCode == 409 && message?.contains("已经结束") == true -> "EXPIRED"
            error.apiCode == 409 -> "SERVER_REJECTED"
            error.apiCode == 503 -> "READ_ALOUD_UNKNOWN"
            message != null -> "SERVER_REJECTED"
            else -> "NETWORK"
        }
        return AnswerOutcome.Failed(code, message)
    }

    /**
     * Shared submission tail for choice and read-aloud answers. The caller has
     * already validated the answer; this advances the run, persists the
     * session, mirrors the outcome into the bank rows and refreshes the runtime.
     */
    private fun commitSubmission(
        session: QuizSession,
        run: QuizRun,
        item: QuizItem,
        submission: QuizSubmission,
        nowMs: Long,
    ): AnswerOutcome {
        val correct = submission.correct
        val expired = submission.timedOut
        // A wrong answer or timeout never ends the round. The child still gets
        // every remaining question, and the score is settled only after the last
        // feedback page closes. This keeps one mistake from throwing away the
        // whole attempt.
        val nextIndex = run.index + 1
        val nextItem = session.items.getOrNull(nextIndex)
        val nextRun = run.copy(
            index = nextIndex,
            correctCount = run.correctCount + if (correct) 1 else 0,
            earnedPoints = run.earnedPoints + if (correct) item.points else 0,
            // The whole next question's time is saved while feedback is open;
            // closeFeedback turns it into a fresh deadline starting then, so
            // reading an explanation never eats the next question's clock.
            feedbackOpen = true,
            feedbackRemainingMs = nextItem?.timeLimitSec?.times(1_000L) ?: 0L,
            submissions = run.submissions + submission,
        )
        val answered = session.copy(run = nextRun, updatedAt = nowMs)
        if (!QuizSessionStore.saveSession(answered)) return AnswerOutcome.Failed("STORAGE")
        // Local bank rows keep the per-question outcome immediately. Cloud runs
        // have no local scope here: the server owns their grading state.
        QuizRecovery.scopeFor(session, PolicyModeCoordinator.state.value.deviceNo)?.let { cacheScope ->
            // Cache rows are stored in the published option order. Map every
            // selected display index, not just the first one.
            val storedIndices = submission.selectedIndices.mapNotNull { displayIndex ->
                if (item.optionOrder.isEmpty()) displayIndex else item.optionOrder.getOrNull(displayIndex)
            }
            val storedIndex = submission.selectedIndex?.let { displayIndex ->
                if (item.optionOrder.isEmpty()) displayIndex else item.optionOrder.getOrNull(displayIndex)
            }
            QuizQuestionCache.writeAnswers(
                session.id,
                cacheScope,
                listOf(
                    QuizQuestionCache.AnswerWrite(
                        cacheId = item.cacheId,
                        questionId = item.questionId,
                        selectedIndex = storedIndex,
                        correct = correct,
                        timedOut = expired,
                        answeredAt = submission.answeredAt,
                        selectedIndices = storedIndices,
                    ),
                ),
                nowMs,
            )
        }
        QuizRuntime.refresh()
        return AnswerOutcome.Answered
    }

    /**
     * Closes the answer-feedback page. The next question is resumed only here,
     * after its full saved time is restored. On the last answer this settles the
     * round instead, which is what makes the report appear only after the child
     * has read the final explanation.
     */
    @Synchronized
    fun closeFeedback(nowMs: Long = System.currentTimeMillis()): FeedbackOutcome {
        val state = QuizRuntime.refresh()
        val session = state.session ?: return FeedbackOutcome.Failed("NOT_RUNNING")
        if (session.status != QuizSessionStatus.RUNNING) {
            return FeedbackOutcome.Failed("NOT_RUNNING")
        }
        val run = session.run ?: return FeedbackOutcome.Failed("NOT_RUNNING")
        if (!run.feedbackOpen) return FeedbackOutcome.Failed("STATE")
        val lastSubmission = run.submissions.lastOrNull()
            ?: return FeedbackOutcome.Failed("STATE")
        // Wrong/timeout feedback is a minimum stay, enforced here rather than
        // only by the disabled button so Back or any future caller cannot skip
        // it. Correct answers keep their immediate reward transition.
        if (QuizFeedbackHold.isLocked(lastSubmission, session.config.answerDisplaySec, nowMs)) {
            return FeedbackOutcome.Failed("FEEDBACK_HOLD")
        }

        val nextItem = session.items.getOrNull(run.index)
        if (nextItem != null) {
            val remainingMs = run.feedbackRemainingMs.takeIf { it > 0L }
                ?: (nextItem.timeLimitSec * 1_000L)
            val resumed = session.copy(
                run = run.copy(
                    deadlineAt = nowMs + remainingMs,
                    feedbackOpen = false,
                    feedbackRemainingMs = 0L,
                ),
                updatedAt = nowMs,
            )
            if (!QuizSessionStore.saveSession(resumed)) return FeedbackOutcome.Failed("STORAGE")
            QuizRuntime.refresh()
            return FeedbackOutcome.Resumed
        }

        // The group ended: keep the session RUNNING when another complete group
        // is genuinely useful, so the child can choose. Otherwise settle exactly
        // as before.
        extraPracticeOffer(session, nowMs)?.let { offer ->
            val paused = session.copy(
                run = run.copy(feedbackOpen = false, feedbackRemainingMs = 0L),
                updatedAt = nowMs,
            )
            if (!QuizSessionStore.saveSession(paused)) return FeedbackOutcome.Failed("STORAGE")
            QuizRuntime.refresh()
            PolicyFlowTrace.event(
                "quiz.extra.offer",
                "questions" to session.items.size,
                "threshold" to offer.thresholdSeconds,
                "grant" to offer.grantSeconds,
            )
            return FeedbackOutcome.BatchDone(offer)
        }
        return settleFinished(session, run, lastSubmission, nowMs)
    }

    /**
     * Settles the current group. The group-end dialog calls this for “查看结果”;
     * with extra practice off [closeFeedback] calls it directly, preserving the
     * old report flow.
     */
    @Synchronized
    fun finishBatch(nowMs: Long = System.currentTimeMillis()): FeedbackOutcome {
        val session = QuizRuntime.refresh().session ?: return FeedbackOutcome.Failed("NOT_RUNNING")
        if (session.status != QuizSessionStatus.RUNNING) {
            return FeedbackOutcome.Failed("NOT_RUNNING")
        }
        val run = session.run ?: return FeedbackOutcome.Failed("NOT_RUNNING")
        if (run.feedbackOpen || run.index < session.items.size) {
            return FeedbackOutcome.Failed("STATE")
        }
        val lastSubmission = run.submissions.lastOrNull()
            ?: return FeedbackOutcome.Failed("STATE")
        return settleFinished(session, run, lastSubmission, nowMs)
    }

    private fun settleFinished(
        session: QuizSession,
        run: QuizRun,
        lastSubmission: QuizSubmission,
        nowMs: Long,
    ): FeedbackOutcome {
        val config = session.config
        // v6 rounds use the frozen seconds profile and v5 rounds the minute
        // engine ([QuizSettlement]); v2/v3/v4 records keep the legacy fields below.
        val earnedSeconds = QuizSettlement.earnedSeconds(session) ?: when {
            session.originSchemaVersion >= 4 -> {
                if (run.correctCount >= config.minCorrectCount) {
                    min(
                        run.correctCount * config.minutesPerQuestion,
                        min(config.maxEarnedMinutes, QUIZ_MAX_EARNED_MINUTES),
                    ) * 60
                } else {
                    0
                }
            }
            run.correctCount >= config.minCorrectCount -> {
                min(run.earnedPoints * config.minutesPerPoint, config.maxEarnedMinutes) * 60
            }
            else -> 0
        }
        // Old UI and the policy engine still read minutes; v6 seconds are kept
        // separately so a sub-minute payout is never truncated before settlement.
        val earnedMinutes = earnedSeconds / 60
        val settling = session.copy(
            status = QuizSessionStatus.SETTLING,
            run = run.copy(
                earnedMinutes = earnedMinutes,
                earnedSeconds = earnedSeconds,
                feedbackOpen = false,
                feedbackRemainingMs = 0L,
            ),
            updatedAt = nowMs,
        )
        if (!QuizSessionStore.saveSession(settling)) return FeedbackOutcome.Failed("STORAGE")
        // 云端题库轮次：先落本地上报队列（占位 granted=0），真正开始娱乐会话时再
        // 用实际发放秒数补全。网络只影响上报延迟，不影响本地计时与下一题。
        if (session.cloudRunUid != null) {
            QuizResultReporter.enqueue(settling)
        }
        QuizRecovery.scopeFor(session, PolicyModeCoordinator.state.value.deviceNo)?.let { cacheScope ->
            QuizQuestionCache.settleRound(
                roundId = session.id,
                scopeKey = cacheScope,
                answers = QuizRecovery.answerWrites(session),
                nowMs = nowMs,
            )
        }
        QuizRuntime.refresh()
        val answeredItem = session.items.firstOrNull {
            it.questionId == lastSubmission.questionId
        } ?: session.items.last()
        return FeedbackOutcome.Finished(
            result(
                answeredItem,
                lastSubmission.correct,
                lastSubmission.timedOut,
                run.correctCount,
                earnedMinutes,
                earnedSeconds,
            ),
        )
    }

    /**
     * Appends one fixed-size extra group from the same level and child. A short
     * reserve is rolled back by the cache; a failed session write releases the
     * new rows and leaves the dialog open.
     */
    @Synchronized
    fun appendBatch(nowMs: Long = System.currentTimeMillis()): AppendOutcome {
        val session = QuizRuntime.refresh().session
            ?: return AppendOutcome.Failed("NOT_RUNNING")
        if (session.status != QuizSessionStatus.RUNNING) {
            return AppendOutcome.Failed("NOT_RUNNING")
        }
        val run = session.run ?: return AppendOutcome.Failed("NOT_RUNNING")
        if (run.feedbackOpen || run.index < session.items.size) {
            return AppendOutcome.Failed("STATE")
        }
        if (!session.config.extraPracticeEnabled) return AppendOutcome.Failed("DISABLED")
        // Unified QB run: the server owns the extra-practice pool and the
        // remaining-batch counter; the TV only replays its decision.
        if (session.cloudRunUid != null) {
            return appendUnifiedBatch(session, run, nowMs)
        }
        if (session.items.size + QUIZ_EXTRA_PRACTICE_BATCH > QUIZ_MAX_ITEMS) {
            return AppendOutcome.Failed("LIMIT")
        }
        if (session.source == QbClient.CLOUD_SESSION_SOURCE) {
            return AppendOutcome.Failed("UNSUPPORTED")
        }
        if (session.source != LOCAL_BANK_SESSION_SOURCE || session.originSchemaVersion < 6) {
            return AppendOutcome.Failed("UNSUPPORTED")
        }
        val levelId = session.localLevelId ?: return AppendOutcome.Failed("NO_LEVEL")
        val loaded = when (val result = QuizLevelPackageStore.load(nowMs)) {
            is QuizLevelPackageStore.LoadResult.Ok -> result
            is QuizLevelPackageStore.LoadResult.Unreadable,
            QuizLevelPackageStore.LoadResult.Storage,
            -> return AppendOutcome.Failed("LEVEL_UNAVAILABLE")
        }
        val target = loaded.packages.firstOrNull { it.id == levelId && it.enabled }
            ?: return AppendOutcome.Failed("LEVEL_UNAVAILABLE")
        // 2026-12-10 用户口径：所有题型都支持加练。加练题块与初始题块走同一套题目页面
        // （朗读/听写各自有答题页），因此不再把朗读/听写来源从加练池里剔掉。
        val practiceTarget = target
        val reserved = try {
            QuizQuestionCache.reserveExtraForRound(
                level = practiceTarget,
                count = QUIZ_EXTRA_PRACTICE_BATCH,
                sessionId = session.id,
                existingItems = session.items,
                nowMs = nowMs,
                scopeKey = QuizQuestionCache.LOCAL_SCOPE,
                subjectUserId = session.localSubjectUserId,
            )
        } catch (_: QuizQuestionCache.CacheException) {
            return AppendOutcome.Failed("CACHE_UNAVAILABLE")
        }
        if (reserved.size < QUIZ_EXTRA_PRACTICE_BATCH) {
            return AppendOutcome.Failed("LOCAL_BANK_INSUFFICIENT")
        }
        val published = reserved.map {
            publishReserved(it, session.config.defaultTimeLimitSec)
        }
        val batchItems = if (session.config.shuffleOptions) {
            shuffleOptions(published)
        } else {
            published
        }
        val first = batchItems.firstOrNull()
        if (first == null) {
            QuizQuestionCache.release(session.id)
            return AppendOutcome.Failed("LOCAL_BANK_EMPTY")
        }
        val updated = session.copy(
            items = session.items + batchItems,
            run = run.copy(
                deadlineAt = nowMs + first.timeLimitSec * 1_000L,
                feedbackOpen = false,
                feedbackRemainingMs = 0L,
            ),
            updatedAt = nowMs,
        )
        if (!QuizSessionStore.saveSession(updated)) {
            // The first group is already consumed; only the new rows are still
            // RESERVED, so releasing this session cannot strand the bank.
            QuizQuestionCache.release(session.id)
            return AppendOutcome.Failed("STORAGE")
        }
        QuizRuntime.refresh()
        PolicyFlowTrace.event(
            "quiz.extra.append",
            "batch" to batchItems.size,
            "total" to updated.items.size,
        )
        return AppendOutcome.Started
    }

    /**
     * Appends one server-side auto-extra batch to a unified QB run.
     *
     * 本地执行口径：QB 的 auto-extra 只负责扩题（响应里的题项不带答案），追加后
     * 必须重新取一次 `pack` 拿到新题答案，再走与本地题库完全相同的物化 / 打乱 /
     * 展示流程。加练预算是取包时冻结的（`cloudAutoExtraPrompt.canContinue`），
     * 追加完成后按新包重算，供下一次组末判断。
     */
    private fun appendUnifiedBatch(
        session: QuizSession,
        run: QuizRun,
        nowMs: Long,
    ): AppendOutcome {
        val prompt = session.cloudAutoExtraPrompt ?: return AppendOutcome.Failed("LIMIT")
        if (!prompt.optBoolean(CloudQuizPreparer.CAN_CONTINUE_FIELD, false)) {
            return AppendOutcome.Failed("LIMIT", "加练已达上限，可以按当前已获得的时间解锁")
        }
        // `cloudRunUid` lives in the :policy module, so read it into a local
        // before the null check — a cross-module property never smart-casts.
        val runUid = session.cloudRunUid ?: return AppendOutcome.Failed("CONTRACT")
        val call = try {
            CloudRunClient.autoExtra(session)
        } catch (error: CloudRunClient.RunExpiredException) {
            Log.w(TAG, "unified auto-extra refused: run expired", error)
            return AppendOutcome.Failed("EXPIRED", "本轮答题已经结束，请返回重新选择关卡")
        } catch (error: QbClient.QbContractException) {
            Log.e(TAG, "unified auto-extra contract failed", error)
            return AppendOutcome.Failed("CONTRACT")
        } catch (error: QbClient.QbException) {
            Log.w(
                TAG,
                "unified auto-extra refused: http=${error.httpCode} code=${error.apiCode}",
                error,
            )
            return AppendOutcome.Failed(
                "SERVER_REJECTED",
                error.businessMessage ?: "加练暂时不可用，请重试",
            )
        } catch (error: IOException) {
            Log.w(TAG, "unified auto-extra failed", error)
            return AppendOutcome.Failed("NETWORK")
        }
        val result = call.result
        if (result.optString("runUid", "").trim() != runUid) {
            return AppendOutcome.Failed("CONTRACT")
        }
        val added = result.optInt("autoExtraAdded", 0)
        if (added <= 0) return AppendOutcome.Failed("CONTRACT")
        if (session.items.size + added > QUIZ_MAX_ITEMS) {
            return AppendOutcome.Failed("LIMIT", "加练题目已经超出本轮上限，请直接结算")
        }
        // 新题必须从带答案的包里取：服务端 auto-extra 响应只供旧前端展示，不含答案。
        val packed = try {
            CloudRunClient.pack(
                session.copy(
                    cloudRunToken = call.credential.token,
                    cloudRunTokenExpiresAt = call.credential.tokenExpiresAt,
                ),
            )
        } catch (error: CloudRunClient.RunExpiredException) {
            Log.w(TAG, "unified auto-extra pack refused: run expired", error)
            return AppendOutcome.Failed("EXPIRED", "本轮答题已经结束，请返回重新选择关卡")
        } catch (error: QbClient.QbException) {
            Log.w(TAG, "unified auto-extra pack refused: ${error.message}", error)
            return AppendOutcome.Failed(
                "SERVER_REJECTED",
                error.businessMessage ?: "加练题目获取失败，请重试",
            )
        } catch (error: IOException) {
            Log.w(TAG, "unified auto-extra pack failed", error)
            return AppendOutcome.Failed("NETWORK")
        }
        val packItems = try {
            CloudRunClient.parsePackItems(packed.result, runUid, 1)
        } catch (error: QbClient.QbContractException) {
            Log.e(TAG, "unified auto-extra pack is invalid", error)
            return AppendOutcome.Failed("CONTRACT")
        } catch (error: IOException) {
            Log.w(TAG, "unified auto-extra pack parsing failed", error)
            return AppendOutcome.Failed("NETWORK")
        }
        // 包内前 session.items.size 题就是本轮已物化的题（顺序冻结），追加部分在其后。
        val newItems = packItems.items.drop(session.items.size)
        if (newItems.size != added) {
            Log.e(
                TAG,
                "unified auto-extra pack disagrees with the added count: " +
                    "added=$added fresh=${newItems.size} known=${session.items.size}",
            )
            return AppendOutcome.Failed("CONTRACT")
        }
        val attachedItems = when (
            val attached = CloudQuizPreparer.attachVisualsNow(packItems.copy(items = newItems))
        ) {
            is CloudQuizPreparer.VisualAttachResult.Ready -> attached.items
            is CloudQuizPreparer.VisualAttachResult.Failed -> {
                Log.w(TAG, "unified auto-extra figure failed: ${attached.reason}")
                return AppendOutcome.Failed("VISUAL", "题目图片下载失败，请检查网络后重试")
            }
        }
        // 带答案的题项与本地题库同一套打乱：答案下标随选项一起移动。
        val prepared = if (session.config.shuffleOptions) {
            shuffleOptions(attachedItems)
        } else {
            attachedItems
        }
        val appended = session.copy(
            items = session.items + prepared,
            run = run.copy(
                deadlineAt = nowMs + prepared.first().timeLimitSec * 1_000L,
                feedbackOpen = false,
                feedbackRemainingMs = 0L,
            ),
            cloudRunToken = packed.credential.token,
            cloudRunTokenExpiresAt = packed.credential.tokenExpiresAt,
            cloudAutoExtraPrompt = JSONObject().put(
                CloudQuizPreparer.CAN_CONTINUE_FIELD,
                packItems.canContinueExtra(),
            ),
            updatedAt = nowMs,
        )
        if (!QuizSessionStore.saveSession(appended)) {
            // 服务端已扩题但本地没落盘：重新进关卡会按新包重建，绝不在这里悄悄换题。
            return AppendOutcome.Failed("STORAGE")
        }
        QuizRuntime.refresh()
        PolicyFlowTrace.event(
            "quiz.extra.append",
            "source" to "CLOUD_PACK",
            "batch" to prepared.size,
            "total" to appended.items.size,
        )
        return AppendOutcome.Started
    }

    /**
     * Rebuilds one read-aloud answer the server already recorded even though
     * its response never reached this device (lost response, or a retry with a
     * new idempotency key). The pack's answered view is the authority for the
     * score and correctness; only this one submission is appended, so the rest
     * of the local round — items, option order, earlier submissions — stays
     * exactly as the child saw it.
     */
    private fun recoverReadAloudAnswer(
        session: QuizSession,
        run: QuizRun,
        item: QuizItem,
        orderNo: Int,
        recordedAt: Long,
        nowMs: Long,
    ): Boolean {
        val runUid = session.cloudRunUid ?: return false
        val spec = item.readAloud ?: return false
        val packed = try {
            CloudRunClient.pack(session)
        } catch (error: Exception) {
            Log.w(TAG, "read-aloud recovery pack failed", error)
            return false
        }
        val result = packed.result
        if (result.optString("runUid", "").trim() != runUid) return false
        if (result.optString("status", "").trim() != "IN_PROGRESS") return false
        val view = result.optJSONObject("answers")?.optJSONObject(orderNo.toString())
            ?: return false
        if (!"READ_ALOUD".equals(view.optString("questionType", "").trim(), ignoreCase = true)) {
            return false
        }
        if (view.optInt("passScore", -1) != spec.passScore) return false
        val timedOut = view.optBoolean("timedOut", false)
        val correct = view.optBoolean("correct", false)
        if (timedOut && correct) return false
        val score = if (view.isNull("readAloudScore")) {
            null
        } else {
            view.optInt("readAloudScore", -1)
        }
        if (timedOut) {
            if (score != null) return false
        } else {
            if (score == null || score !in 0..100) return false
            if (correct != (score >= spec.passScore)) return false
        }
        // 每题金额按冻结画像推导（与结算同一口径），不采信服务端响应里的展示字段；
        // 画像缺失说明这不是本地执行轮次，宁可保持失败也不猜一个金额。
        val profile = session.rewardProfile ?: return false
        val submission = QuizSubmission(
            questionId = item.questionId,
            selectedIndex = null,
            correct = correct,
            timedOut = timedOut,
            answeredAt = recordedAt,
            feedbackHoldMs = QuizFeedbackHold.frozenHoldMs(
                correct = correct,
                timedOut = timedOut,
                extraHoldSec = session.config.feedbackExtraHoldSec,
                originSchemaVersion = session.originSchemaVersion,
            ),
            selectedIndices = emptyList(),
            rewardSeconds = if (correct) {
                QuizScoringV6.correctSeconds(item.difficulty, profile)
            } else {
                0
            },
            penaltySeconds = if (correct) {
                0
            } else {
                QuizScoringV6.penaltySeconds(item.difficulty, profile)
            },
            score = if (timedOut) null else score,
        )
        val nextIndex = run.index + 1
        val nextItem = session.items.getOrNull(nextIndex)
        val nextRun = run.copy(
            index = nextIndex,
            correctCount = run.correctCount + if (correct) 1 else 0,
            earnedPoints = run.earnedPoints + if (correct) item.points else 0,
            feedbackOpen = true,
            feedbackRemainingMs = nextItem?.timeLimitSec?.times(1_000L) ?: 0L,
            submissions = run.submissions + submission,
        )
        val recovered = session.copy(
            run = nextRun,
            cloudRunToken = packed.credential.token,
            cloudRunTokenExpiresAt = packed.credential.tokenExpiresAt,
            updatedAt = nowMs,
        )
        Log.w(
            TAG,
            "read-aloud outcome recovered from pack: run=$runUid order=$orderNo " +
                "correct=$correct timedOut=$timedOut",
        )
        return QuizSessionStore.saveSession(recovered)
    }

    /**
     * Null means "settle now". This mirrors the report's arithmetic: the
     * threshold is a score gate, while the single-session cap only limits the
     * usable time, so a threshold above the cap is still reachable.
     */
    fun extraPracticeOffer(
        session: QuizSession,
        nowMs: Long = System.currentTimeMillis(),
    ): ExtraPracticeOffer? {
        val run = session.run ?: return null
        if (session.originSchemaVersion < 6) return null
        val cloud = session.source == QbClient.CLOUD_SESSION_SOURCE
        if (cloud) {
            if (session.preparedLevelId == null) return null
        } else {
            if (session.source != LOCAL_BANK_SESSION_SOURCE) return null
            if (session.localLevelId == null) return null
        }
        val profile = session.rewardProfile ?: return null
        val score = QuizScoringV6.score(
            items = session.items,
            submissions = run.submissions,
            profile = profile,
            // Hosted rounds keep the backend-agreed single-session cap. Local
            // rounds let the day's quota do that job, exactly as V61 does.
            applyCap = cloud,
        )
        // The source only supplies the scoring ceiling; the grant projection is
        // the same local planner for both — a cloud round is only a question
        // source, its payout goes through the identical unlock route. A
        // threshold above the scoring ceiling can never be reached, so more
        // questions would not help. A threshold merely above the session cap is
        // still reachable and must keep the dialog. Null projection = this
        // mode has no local grant route, so continuing would promise nothing.
        val scoringCeiling = if (cloud) {
            profile.maxEarnedSeconds
        } else {
            QUIZ_DOC_MAX_MAX_EARNED_SECONDS
        }
        val projection = PolicyModeCoordinator.localQuizGrantProjection(
            score.earnedSeconds.toLong(),
        ) ?: return null
        // Do not add a source-specific zero-grant stop here: when the threshold
        // is 0 the round is already unlocked, but a below-cap round can still
        // earn time by continuing. Only the shared ceiling decides.
        if (!QuizExtraPracticeGate.canOffer(
                enabled = session.config.extraPracticeEnabled,
                unlockReached = score.unlockReached,
                thresholdSeconds = score.thresholdSeconds,
                scoringCeilingSeconds = scoringCeiling,
                grantSeconds = projection.grantSeconds,
                capSeconds = projection.capSeconds,
                quotaRemainingSeconds = projection.quotaRemainingSeconds,
                fullBatchAvailable = hasFullExtraBatch(session, nowMs),
            )
        ) {
            return null
        }
        return ExtraPracticeOffer(
            thresholdSeconds = score.thresholdSeconds,
            earnedSeconds = score.cappedSeconds,
            grantSeconds = projection.grantSeconds,
            capSeconds = projection.capSeconds,
            quotaRemainingSeconds = projection.quotaRemainingSeconds,
            penaltyPossible = profile.penaltySeconds.easy > 0 ||
                profile.penaltySeconds.medium > 0 ||
                profile.penaltySeconds.hard > 0,
            canContinue = hasFullExtraBatch(session, nowMs) &&
                session.items.size + QUIZ_EXTRA_PRACTICE_BATCH <= QUIZ_MAX_ITEMS,
        )
    }

    private fun hasFullExtraBatch(session: QuizSession, nowMs: Long): Boolean {
        if (session.cloudRunUid != null) {
            return session.cloudAutoExtraPrompt
                ?.optBoolean(CloudQuizPreparer.CAN_CONTINUE_FIELD, false) == true
        }
        if (session.items.size + QUIZ_EXTRA_PRACTICE_BATCH > QUIZ_MAX_ITEMS) return false
        if (session.source == QbClient.CLOUD_SESSION_SOURCE) return false
        if (session.source != LOCAL_BANK_SESSION_SOURCE) return false
        val levelId = session.localLevelId ?: return false
        val loaded = QuizLevelPackageStore.load(nowMs)
        if (loaded !is QuizLevelPackageStore.LoadResult.Ok) return false
        val target = loaded.packages.firstOrNull { it.id == levelId && it.enabled }
            ?: return false
        // 2026-12-10 用户口径：所有题型都支持加练；可用题数按关卡完整来源统计，
        // 与 appendBatch 实际抽取的口径一致（含朗读/听写）。
        val practiceTarget = target
        val availability = QuizQuestionCache.packageAvailability(
            level = practiceTarget,
            nowMs = nowMs,
            scopeKey = QuizQuestionCache.LOCAL_SCOPE,
            subjectUserId = session.localSubjectUserId,
            activeSubjectUserId = session.localSubjectUserId,
        )
        return availability.available >= QUIZ_EXTRA_PRACTICE_BATCH
    }

    /**
     * The child confirmed leaving a running round.
     *
     * A unified QB run is cancelled on the server before the local record is
     * dropped, so the next entry starts from the level picker again; only a
     * crash / process death keeps the round resumable. The cancellation runs
     * outside the quiz monitor because [answer] may hold it while talking to
     * the server.
     *
     * A deterministic business refusal (already settled, cancelled elsewhere,
     * wrong family, run gone) means the run cannot be resumed any more, so the
     * stale local record is cleared as well. A transport or storage failure
     * keeps the round and reports [RunningExitResult.Kept]: the server state is
     * unknown and must not be papered over.
     */
    suspend fun exitRunningRound(nowMs: Long = System.currentTimeMillis()): RunningExitResult =
        withContext(Dispatchers.IO) {
            val session = QuizRuntime.state.value.session
                ?: return@withContext RunningExitResult.Cleared
            val runUid = session.cloudRunUid
            if (runUid == null || session.expiresAt <= nowMs) {
                return@withContext if (abandon(nowMs)) {
                    RunningExitResult.Cleared
                } else {
                    RunningExitResult.Kept
                }
            }
            val cancelled = try {
                CloudRunClient.cancelRound(session)
                true
            } catch (error: QbClient.QbException) {
                // HTTP-level failures leave the run's fate unknown; application
                // rejections (HTTP 200 + business code) are deterministic.
                if (error.httpCode in 200..299) {
                    Log.w(TAG, "exit cancel refused: run=$runUid code=${error.apiCode}", error)
                    true
                } else {
                    Log.w(TAG, "exit cancel http failed: run=$runUid http=${error.httpCode}", error)
                    false
                }
            } catch (error: CloudRunClient.RunRejectedException) {
                Log.w(TAG, "exit cancel rejected: run=$runUid message=${error.message}")
                true
            } catch (error: IOException) {
                Log.w(TAG, "exit cancel failed: run=$runUid", error)
                false
            }
            if (!cancelled) return@withContext RunningExitResult.Kept
            clearExitedRound(runUid)
        }

    /**
     * Drops the local record of the round the child just cancelled. Only the
     * same run is cleared: if the session was replaced meanwhile, the newer
     * round is left untouched.
     */
    @Synchronized
    private fun clearExitedRound(runUid: String): RunningExitResult {
        val current = QuizRuntime.state.value.session
        if (current != null && current.cloudRunUid != runUid) {
            Log.w(TAG, "exit clear skipped: session run=${current.cloudRunUid} cancelled=$runUid")
            return RunningExitResult.Cleared
        }
        QuizSpeechPlayer.stop()
        val cleared = QuizSessionStore.clearSession()
        QuizRuntime.refresh()
        PolicyFlowTrace.event("quiz.exit.clear", "run" to runUid, "cleared" to cleared)
        if (!cleared) {
            Log.e(TAG, "exit clear failed: run=$runUid")
            return RunningExitResult.Kept
        }
        return RunningExitResult.Cleared
    }

    /** Clears the round. The next tap starts from the bank again. */
    @Synchronized
    fun abandon(nowMs: Long = System.currentTimeMillis()): Boolean {
        val session = QuizRuntime.state.value.session
        // Unified QB run: the server is the only owner of the round. Leaving
        // an unexpired run keeps it resumable, exactly like the phone putting
        // the quiz away mid-round; only an expired run is cleared locally.
        if (session != null && session.cloudRunUid != null) {
            if (session.expiresAt > nowMs) {
                QuizSpeechPlayer.stop()
                PolicyFlowTrace.event(
                    "quiz.abandon.keep",
                    "run" to session.cloudRunUid,
                    "answered" to (session.run?.submissions?.size ?: 0),
                )
                return false
            }
            val cleared = QuizSessionStore.clearSession()
            QuizRuntime.refresh()
            return cleared
        }
        session?.let {
            val cacheScope = QuizRecovery.scopeFor(it, PolicyModeCoordinator.state.value.deviceNo)
            if (cacheScope != null) {
                // Keep answers already given, return unreached questions to the
                // bank. This is the same rule as a normal finish.
                QuizQuestionCache.settleRound(
                    roundId = it.id,
                    scopeKey = cacheScope,
                    answers = QuizRecovery.answerWrites(it),
                    nowMs = nowMs,
                )
            }
            if (it.source == QbClient.CLOUD_SESSION_SOURCE) {
                // Pre-unified cloud pools must never leak into the next round.
                // Local bank rows stay.
                QuizQuestionCache.clearCloudScopes()
            }
        }
        val cleared = QuizSessionStore.clearSession()
        QuizRuntime.refresh()
        return cleared
    }

    fun remainingSeconds(nowMs: Long = System.currentTimeMillis()): Long {
        val run = QuizRuntime.state.value.session?.run ?: return 0L
        return ((run.deadlineAt - nowMs + 999) / 1_000).coerceAtLeast(0L)
    }

    /**
     * Called by the report screen when the child is ready to continue. SETTLING
     * is first persisted as STARTING so a process death between the policy start
     * and clearing the record can be reconciled on the next launch.
     */
    @Synchronized
    fun completeReview(
        nowMs: Long = System.currentTimeMillis(),
        /**
         * The entertainment app that opened this round, if any. Only a real started session
         * confirms it; the launch happens above the lock screen.
         */
        targetPackage: String? = null,
    ): ReviewOutcome {
        val state = QuizRuntime.refresh()
        val session = state.session ?: return ReviewOutcome.Failed("NOT_READY")
        if (session.status != QuizSessionStatus.SETTLING &&
            session.status != QuizSessionStatus.STARTING &&
            session.status != QuizSessionStatus.START_FAILED
        ) {
            return ReviewOutcome.Failed("STATE")
        }
        val run = session.run ?: return ReviewOutcome.Failed("STATE")
        if (session.status == QuizSessionStatus.START_FAILED) {
            return ReviewOutcome.Failed(run.startErrorCode ?: "NOT_AVAILABLE")
        }
        // A v6 round — local bank or cloud pack, both settled by the local
        // engine — may earn seconds that do not fill a whole minute; the payout
        // uses that exact value. Older rounds paid minutes, so derive it.
        val earnedSeconds = if (session.originSchemaVersion >= 6) {
            run.earnedSeconds
        } else {
            run.earnedMinutes * 60
        }
        if (earnedSeconds <= 0) {
            if (session.cloudRunUid != null) QuizResultReporter.finalize(session, 0)
            QuizSessionStore.clearSession()
            QuizRuntime.refresh()
            return ReviewOutcome.Cleared
        }

        val recovered = session.status == QuizSessionStatus.STARTING
        if (!recovered) {
            val starting = session.copy(
                status = QuizSessionStatus.STARTING,
                updatedAt = nowMs,
            )
            if (!QuizSessionStore.saveSession(starting)) return ReviewOutcome.Failed("STORAGE")
            // Do not refresh here: the UI is already showing the review, and
            // publishing STARTING would make it try to resume concurrently.
        }

        val startResult = runCatching {
            // V44: a local quiz reward is its own route. Admission caps the value and consumes
            // one quiz count only after the session is established; a recovered STARTING round
            // that finds the session already running gets BUSY and is reconciled below.
            PolicyModeCoordinator.startLocalQuizSession(earnedSeconds.toLong())
        }.getOrElse { SessionStartResult.Rejected(RejectReason.INVALID_COMMAND) }
        return when (startResult) {
            SessionStartResult.Started -> {
                // The session is real: remember the app before the lock screen leaves the
                // composition, because this coroutine is canceled with it.
                QuizLaunchTarget.confirm(targetPackage)
                if (session.cloudRunUid != null) {
                    QuizResultReporter.finalize(session, grantedSecondsAfterStart(session.cloudRunUid))
                }
                QuizSessionStore.clearSession()
                QuizRuntime.refresh()
                ReviewOutcome.Started
            }
            // Local quiz reward starts are immediate; a pending remote arm is not a valid
            // outcome for this path, but keep the when exhaustive.
            SessionStartResult.Pending -> {
                QuizSessionStore.saveSession(
                    session.copy(
                        status = QuizSessionStatus.START_FAILED,
                        run = run.copy(startErrorCode = RejectReason.INVALID_COMMAND.name),
                        updatedAt = nowMs,
                    ),
                )
                if (session.cloudRunUid != null) QuizResultReporter.finalize(session, 0)
                QuizRuntime.refresh()
                ReviewOutcome.Failed(RejectReason.INVALID_COMMAND.name)
            }
            is SessionStartResult.Rejected -> {
                // A recovered STARTING record with BUSY means the previous
                // process already started the policy session and died before
                // clearing the quiz record. Treat it as success.
                if (recovered && startResult.reason == RejectReason.BUSY) {
                    QuizLaunchTarget.confirm(targetPackage)
                    if (session.cloudRunUid != null) {
                        QuizResultReporter.finalize(session, grantedSecondsAfterStart(session.cloudRunUid))
                    }
                    QuizSessionStore.clearSession()
                    QuizRuntime.refresh()
                    return ReviewOutcome.Started
                }
                val code = startResult.reason.name
                QuizSessionStore.saveSession(
                    session.copy(
                        status = QuizSessionStatus.START_FAILED,
                        run = run.copy(startErrorCode = code),
                        updatedAt = nowMs,
                    ),
                )
                if (session.cloudRunUid != null) QuizResultReporter.finalize(session, 0)
                QuizRuntime.refresh()
                ReviewOutcome.Failed(code)
            }
        }
    }

    /**
     * Seconds the policy engine actually put on the running session. The
     * coordinator publishes synchronously on a Started start (or keeps the
     * blocking session's budget on a BUSY recovery), so this is the honest
     * grant to report. Never fabricate a value here: an unresolved budget is
     * reported as 0 with an explicit error.
     */
    private fun grantedSecondsAfterStart(runUid: String?): Int {
        val granted = PolicyModeCoordinator.state.value.totalSeconds
        if (granted <= 0L) {
            Log.e(
                TAG,
                "quiz reward start published no budget: run=$runUid totalSeconds=$granted",
            )
            PolicyFlowTrace.event(
                "quiz.result.grant_unresolved",
                "run" to (runUid ?: "-"),
                "state" to granted,
            )
            return 0
        }
        return granted.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /** True when the TV is bound and its policy comes from the phone. */
    fun isHosted(): Boolean {
        val policy = PolicyModeCoordinator.state.value
        return policy.mode == PolicyMode.CLOUD &&
            (policy.source == PolicySource.HOSTED || isBoundRedeem(policy))
    }

    private fun isBoundRedeem(policy: PolicyUiState): Boolean =
        policy.mode == PolicyMode.CLOUD &&
            policy.bound &&
            policy.remoteMode == RemotePolicyMode.REDEEM

    /**
     * Settlement follows the round's own source, not the current binding state:
     * binding can change while a local round is still on screen.
     */
    fun isCloudSession(session: QuizSession): Boolean =
        session.source == QbClient.CLOUD_SESSION_SOURCE

    private fun result(
        item: QuizItem,
        correct: Boolean,
        timedOut: Boolean,
        correctCount: Int,
        earnedMinutes: Int,
        earnedSeconds: Int,
    ) = Result(
        correct = correct,
        timedOut = timedOut,
        correctIndex = item.answerIndex,
        explanation = item.explanation,
        correctCount = correctCount,
        earnedMinutes = earnedMinutes,
        earnedSeconds = earnedSeconds,
    )

    @VisibleForTesting
    internal fun shuffleOptions(items: List<QuizItem>): List<QuizItem> = items.map { item ->
        // Read-aloud and dictation have no options and use answerIndex -1 as a
        // marker; the choice shuffle would rewrite it to 0 and corrupt the round.
        if (item.isReadAloud || item.isDictation) return@map item
        val order = item.options.indices.shuffled()
        val displayIndices = item.correctIndices
            .map { publishedIndex -> order.indexOf(publishedIndex) }
            .sorted()
        item.copy(
            options = order.map { item.options[it] },
            optionPinyin = if (item.optionPinyin.size == order.size) {
                order.map { item.optionPinyin[it] }
            } else {
                emptyList()
            },
            answerIndex = displayIndices.firstOrNull() ?: 0,
            answerIndices = if (item.isMultipleChoice) displayIndices else emptyList(),
            // Display position -> published position, persisted with the session
            // so a process restart cannot lose the cloud upload mapping.
            optionOrder = order,
        )
    }
}
