package com.planyourtv.quiz

import android.util.Log
import androidx.annotation.VisibleForTesting
import com.planyourtv.policy.PolicyRuntime
import com.planyourtv.policy.activeMemberIsAdult
import com.planyourtv.policy.quiz.QuizConfig
import com.planyourtv.policy.quiz.QuizConfigDocument
import com.planyourtv.policy.quiz.QuizConfigDocumentValidator
import com.planyourtv.policy.quiz.QuizDayType
import com.planyourtv.policy.quiz.QuizDeviceCapabilities
import com.planyourtv.policy.quiz.QuizDocOrigin
import com.planyourtv.policy.quiz.QuizLevelOrigin
import com.planyourtv.policy.quiz.QuizRewardProfile
import com.planyourtv.policy.quiz.QuizRewardResolver
import org.json.JSONArray
import org.json.JSONObject

/** One enabled cloud level plus the QB availability that arrived with the QCD. */
data class QuizCloudLevel(
    /** QCD level id, `cloud:<qbLevelId>`. */
    val id: String,
    /**
     * QB level id; built-in default levels are negative, never zero. The adult fun bank is
     * not a QCD level and uses 0 only as a display sentinel (the server picks its scope).
     */
    val qbLevelId: Long,
    val name: String,
    val questionCount: Int,
    val sources: List<String>,
    val questionTypes: List<String>,
    /** QB 出题范围原文，创建 run 时原样交给主后端；null = 该关卡不可用。 */
    val runScope: JSONObject?,
    val available: Int,
    val unavailableReason: String?,
    /** QCD 关卡自带的年级；null = 综合练习等未绑定教材的关卡，展示回落到 [QuizCloudRoundPlan.learnerGrade]。 */
    val grade: Int? = null,
)

/**
 * Everything one cloud round is allowed to read from the active QCD.
 *
 * The document, member identity, day type and reward profile are frozen into the
 * READY session by [CloudQuizPreparer], so a parent edit during the round cannot
 * change its questions or payout.
 *
 * The adult fun bank (大果农) has no QCD and no reward profile: [document],
 * [qbLearnerId], [dayType] and [profile] stay null and [adult] is true. The TV must
 * not read those fields without checking [adult] first.
 */
data class QuizCloudRoundPlan(
    /** Null for the adult fun bank. */
    val document: QuizConfigDocument?,
    val memberId: Long,
    /** Null for the adult fun bank: the QB run is created from the device entry. */
    val qbLearnerId: Long?,
    val config: QuizConfig,
    /** Null for the adult fun bank. */
    val dayType: QuizDayType?,
    /** Null for the adult fun bank (no child reward document). */
    val profile: QuizRewardProfile?,
    val levels: List<QuizCloudLevel>,
    val checkinBlocked: Boolean,
    val checkinMessage: String?,
    /** True = 成人趣味题库; the runtime must not treat it as a child QCD round. */
    val adult: Boolean = false,
    /** QB 孩子当前年级（主后端学业档案覆盖后）；只用于答题页核对题库实际使用的年级。 */
    val learnerGrade: Int? = null,
    /** Levels QB hid because this TV cannot answer their question types (read-aloud). */
    val excludedLevelCount: Int? = null,
) {
    /** The adult bank is always enabled; a child plan follows its QCD. */
    val enabled: Boolean get() = adult || document?.enabled == true
}

sealed interface QuizCloudPlanResult {
    data class Ready(val plan: QuizCloudRoundPlan) : QuizCloudPlanResult

    /** [code] is internal; the UI maps it to human copy and never shows it raw. */
    data class Rejected(val code: String) : QuizCloudPlanResult
}

/**
 * Projects the bound TV's active cloud QCD onto the execution values a round
 * needs. Local mode uses [QuizLocalRoundPlanner] instead; the two must not fall
 * back to each other.
 */
object QuizCloudRoundPlanner {
    private const val TAG = "QuizCloudPlanner"

    const val NO_ACTIVE_DOCUMENT = "NO_ACTIVE_DOCUMENT"
    const val CLOUD_ENVELOPE_MISSING = "CLOUD_ENVELOPE_MISSING"
    const val NOT_CLOUD_DOCUMENT = "NOT_CLOUD_DOCUMENT"
    const val DOCUMENT_INVALID = "DOCUMENT_INVALID"
    const val DOCUMENT_UNSUPPORTED = "DOCUMENT_UNSUPPORTED"
    const val DISABLED = "DISABLED"
    const val QUESTION_COUNT_UNSUPPORTED = "QUESTION_COUNT_UNSUPPORTED"
    const val LEVEL_STATUS_MISSING = "LEVEL_STATUS_MISSING"
    const val LEVEL_ORIGIN_INVALID = "LEVEL_ORIGIN_INVALID"
    const val MEMBER_UNKNOWN = "MEMBER_UNKNOWN"
    const val MEMBER_SWITCH_PENDING = "MEMBER_SWITCH_PENDING"

    /** 成人趣味题库：大果农没有 QB 孩子档案，也没有按孩子的 QCD。 */
    const val ADULT_LEVEL_ID = "cloud:0"
    const val ADULT_QUESTION_COUNT = 5
    private const val ADULT_LEVEL_NAME = "趣味题库"
    private const val ADULT_SUBJECT = "ADULT"
    private val ADULT_SOURCES = listOf(ADULT_SUBJECT)
    private val ADULT_QUESTION_TYPES = listOf("SINGLE", "MULTIPLE")

    private val DOCUMENT_ID = Regex("^quizcfg:family:([0-9]+):member:([0-9]+)$")

    /**
     * Reads the active document and its envelope; null active is an explicit refusal.
     *
     * 大果农（成人）走成人趣味题库：主后端 `quiz-unlock/runs` + QB `SOURCE_ADULT` 已支持，
     * 设备端开轮时显式携带 deviceNo，走设备娱乐分钟 + 本地时间结算（2026-12-10 用户口径：
     * 与 QB web / 家长端入口的果时结算互相独立）。不读孩子的 QCD（QB 的 deviceLearners 只列
     * 小果农，等文档同步只会永远停在「正在同步」）。
     */
    fun plan(nowMs: Long = System.currentTimeMillis()): QuizCloudPlanResult {
        val state = PolicyRuntime.state.value
        if (state.activeMemberIsAdult()) {
            val memberId = state.cloudActiveMemberId?.takeIf { it > 0L }
                ?: return QuizCloudPlanResult.Rejected(MEMBER_UNKNOWN)
            return QuizCloudPlanResult.Ready(adultPlan(memberId))
        }
        if (QuizConfigDocumentStore.activeDocument() == null) {
            return QuizCloudPlanResult.Rejected(NO_ACTIVE_DOCUMENT)
        }
        val active = QuizConfigDocumentStore.activeCloudDocument()
            ?: return QuizCloudPlanResult.Rejected(CLOUD_ENVELOPE_MISSING)
        // 家长端切换用户后，上一个孩子的 active QCD 不能再执行（题库按孩子不同）：
        // 等 QuizConfigDocumentSync 把新用户的文档同步并激活后再放行。
        val documentMemberId = memberIdOf(active.cloud.document)
        val activeMemberId = state.cloudActiveMemberId
        if (documentMemberId != null && activeMemberId != null &&
            activeMemberId != documentMemberId
        ) {
            return QuizCloudPlanResult.Rejected(MEMBER_SWITCH_PENDING)
        }
        return plan(active, nowMs)
    }

    /**
     * 成人趣味题库的固定计划：一个合成关卡，范围只有 `ADULT`，题数固定。
     * 奖励档案 / 日类型为空：成人轮次的结算金额完全以服务端为准。
     *
     * 设备端开轮时显式携带 deviceNo，主后端据此走设备娱乐分钟 + 本地时间结算；
     * 成人从 QB web / 家长端入口答题走独立的果时结算（2026-12-10 用户口径），
     * 两条链路互不影响。
     */
    private fun adultPlan(memberId: Long): QuizCloudRoundPlan {
        val scope = JSONObject().put("subjects", JSONArray().put(ADULT_SUBJECT))
        return QuizCloudRoundPlan(
            document = null,
            memberId = memberId,
            qbLearnerId = null,
            config = QuizConfig(pullCount = ADULT_QUESTION_COUNT),
            dayType = null,
            profile = null,
            levels = listOf(
                QuizCloudLevel(
                    id = ADULT_LEVEL_ID,
                    qbLevelId = 0L,
                    name = ADULT_LEVEL_NAME,
                    questionCount = ADULT_QUESTION_COUNT,
                    sources = ADULT_SOURCES,
                    questionTypes = ADULT_QUESTION_TYPES,
                    runScope = scope,
                    available = ADULT_QUESTION_COUNT,
                    unavailableReason = null,
                ),
            ),
            checkinBlocked = false,
            checkinMessage = null,
            adult = true,
        )
    }

    @VisibleForTesting
    fun plan(
        active: ActiveCloudQuizDocument,
        nowMs: Long,
    ): QuizCloudPlanResult {
        val document = active.cloud.document
        if (document.origin != QuizDocOrigin.CLOUD) {
            return QuizCloudPlanResult.Rejected(NOT_CLOUD_DOCUMENT)
        }
        val validation = QuizConfigDocumentValidator.validate(document)
        if (validation.isNotEmpty()) {
            Log.e(TAG, "cloud quiz document failed validation: $validation")
            return QuizCloudPlanResult.Rejected(DOCUMENT_INVALID)
        }
        val capability = QuizDeviceCapabilities.issues(document, cloudRound = true)
        if (capability.isNotEmpty()) {
            Log.e(TAG, "cloud quiz document exceeds TV capabilities: $capability")
            return QuizCloudPlanResult.Rejected(DOCUMENT_UNSUPPORTED)
        }
        if (!document.enabled) return QuizCloudPlanResult.Rejected(DISABLED)
        if (document.rules.questionCount !in 1..QuizDeviceCapabilities.CLOUD_MAX_QUESTIONS) {
            return QuizCloudPlanResult.Rejected(QUESTION_COUNT_UNSUPPORTED)
        }

        val memberId = memberIdOf(document)
            ?: return QuizCloudPlanResult.Rejected(MEMBER_UNKNOWN)
        if (active.learnerId <= 0L) return QuizCloudPlanResult.Rejected(MEMBER_UNKNOWN)

        val dayType = runCatching {
            QuizRewardResolver.dayType(document.calendar, nowMs)
        }.getOrElse {
            Log.e(TAG, "cloud quiz calendar timezone is unsupported", it)
            return QuizCloudPlanResult.Rejected(DOCUMENT_INVALID)
        }
        // A weekday/weekend entry is a complete replacement; a missing one uses
        // the default profile as a whole, exactly like the local planner.
        val profile = QuizRewardResolver.resolve(document.reward, dayType)
            ?: return QuizCloudPlanResult.Rejected(DOCUMENT_INVALID)

        val levels = ArrayList<QuizCloudLevel>(document.levels.size)
        for (level in document.levels.sortedBy { it.sortNo }) {
            if (!level.enabled) continue
            if (level.origin != QuizLevelOrigin.CLOUD) {
                Log.e(TAG, "cloud document carries a non-cloud level: ${level.levelId}")
                return QuizCloudPlanResult.Rejected(LEVEL_ORIGIN_INVALID)
            }
            val status = active.cloud.levelStatus.optJSONObject(level.levelId)
            if (status == null) {
                Log.e(TAG, "cloud level has no availability status: ${level.levelId}")
                return QuizCloudPlanResult.Rejected(LEVEL_STATUS_MISSING)
            }
            val qbLevelId = status.optLong("qbLevelId", 0L)
            if (qbLevelId == 0L) {
                Log.e(TAG, "cloud level status has no QB id: ${level.levelId}")
                return QuizCloudPlanResult.Rejected(LEVEL_STATUS_MISSING)
            }
            val availableCount = status.optInt("availableCount", 0)
            val questionCount = status.optInt("questionCount", document.rules.questionCount)
            if (questionCount !in 1..QuizDeviceCapabilities.CLOUD_MAX_QUESTIONS) {
                Log.e(TAG, "cloud level question count is unsupported: ${level.levelId}")
                return QuizCloudPlanResult.Rejected(QUESTION_COUNT_UNSUPPORTED)
            }
            val scopeMissing = level.runScope == null
            levels += QuizCloudLevel(
                id = level.levelId,
                qbLevelId = qbLevelId,
                name = level.name,
                questionCount = questionCount,
                sources = level.sources.map { it.name },
                questionTypes = level.questionTypes.map { it.name },
                runScope = level.runScope,
                available = if (!scopeMissing && status.optBoolean("available", false)) {
                    availableCount
                } else {
                    0
                },
                unavailableReason = status.optString("unavailableReason", "").ifBlank {
                    if (scopeMissing) "题库服务未返回出题范围，请升级题库服务后再试" else null
                },
                grade = level.grade,
            )
        }

        val checkin = active.cloud.checkin
        return QuizCloudPlanResult.Ready(
            QuizCloudRoundPlan(
                document = document,
                memberId = memberId,
                qbLearnerId = active.learnerId,
                config = document.cloudConfig(profile, dayType),
                dayType = dayType,
                profile = profile,
                levels = levels,
                checkinBlocked = checkin.optBoolean("blocked", false),
                checkinMessage = checkin.optString("message", "").ifBlank { null },
                learnerGrade = active.cloud.learnerGrade,
                excludedLevelCount = active.cloud.excludedLevelCount,
            ),
        )
    }

    private fun memberIdOf(document: QuizConfigDocument): Long? {
        val match = DOCUMENT_ID.matchEntire(document.documentId) ?: return null
        val familyId = match.groupValues[1].toLongOrNull() ?: return null
        val memberId = match.groupValues[2].toLongOrNull() ?: return null
        if (familyId <= 0L || memberId <= 0L) return null
        return memberId
    }
}

/**
 * The display/legacy projection of a cloud round.
 *
 * [profile] is the resolved day profile, not necessarily `reward.profiles.default`:
 * the minute mirrors must describe the round that will actually run. The v6
 * payout still uses the frozen profile itself; these fields are display-only.
 */
private fun QuizConfigDocument.cloudConfig(
    profile: QuizRewardProfile,
    dayType: QuizDayType,
): QuizConfig = QuizConfig(
    defaultTimeLimitSec = rules.timeLimitSec,
    minutesPerPoint = rules.legacy?.minutesPerPoint ?: 5,
    minCorrectCount = rules.legacy?.minCorrectCount ?: 1,
    maxEarnedMinutes = (profile.maxEarnedSeconds / 60).coerceIn(1, 180),
    shuffleOptions = rules.shuffleOptions,
    answerDisplaySec = 30,
    feedbackExtraHoldSec = rules.feedback.extraHoldSec,
    pullCount = rules.questionCount,
    minutesPerQuestion = rules.legacy?.minutesPerQuestion ?: 5,
    pointsPerQuestion = rules.legacy?.pointsPerQuestion ?: 1,
    easyRewardMinutes = profile.correctSeconds.easy / 60,
    mediumRewardMinutes = profile.correctSeconds.medium / 60,
    hardRewardMinutes = profile.correctSeconds.hard / 60,
    easyPenaltyMinutes = profile.penaltySeconds.easy / 60,
    mediumPenaltyMinutes = profile.penaltySeconds.medium / 60,
    hardPenaltyMinutes = profile.penaltySeconds.hard / 60,
    minUnlockMinutes = profile.minUnlockSeconds / 60,
    extraPracticeEnabled = rules.extraPractice.enabled,
    showPinyin = rules.showPinyin,
    dictationHintLetters = rules.dictationHintLetters,
)
