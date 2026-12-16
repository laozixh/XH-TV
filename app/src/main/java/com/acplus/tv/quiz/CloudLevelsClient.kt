package com.acplus.tv.quiz

import java.io.IOException
import org.json.JSONObject

/**
 * 云端关卡部分：QB `deviceLevels` 的电视端视图。
 *
 * 该文件只定义契约与错误分类，真正的 HTTP/`qbs_` 会话复用由 [QbClient] 负责。
 * `learnerId` 是 QB 的 `qb_learner.id`，与主后端使用的 `memberId` 不是同一个 id；
 * 电视必须同时持有两者才能分别调用 QB 与主后端。
 */
data class CloudLevel(
    val id: Long,
    val name: String,
    val enabled: Boolean,
    val sortNo: Int,
    val sources: List<String>,
    val subjects: List<String>,
    val scopeType: String?,
    val unitNos: List<Int>,
    val unitGroups: List<Int>,
    val textbookId: Long?,
    val grade: Int?,
    val semester: Int?,
    val difficulty: String?,
    val advisoryQuestionCount: Int?,
    val questionTypes: List<String>,
    val sourceScopes: JSONObject,
    /** QB 可还原的出题范围；null 表示该关卡无法原样重建，云模式不可用。 */
    val runScope: JSONObject?,
    val origin: String,
    val questionCount: Int,
    val available: Boolean,
    val availableCount: Int,
    val unavailableReason: String?,
)

/**
 * QB 当前选中的孩子；`memberId` 用于主后端 quiz-rules。
 *
 * [grade] 是主后端学业档案（家长在 Web 成员设置里配置的年级）覆盖到 QB 孩子后的值，
 * 电视只在答题页展示，用于核对题库实际使用的年级。
 */
data class CloudLearner(
    val learnerId: Long,
    val memberId: Long?,
    val name: String,
    val selected: Boolean,
    val grade: Int? = null,
)

data class CloudLevelsBundle(
    val learnerId: Long,
    val memberId: Long?,
    val levels: List<CloudLevel>,
    val checkin: JSONObject,
    val revision: String,
    val levelsSource: String,
    /** QB `learner.grade`；null = 旧题库服务未下发，答题页不展示年级。 */
    val learnerGrade: Int? = null,
    /**
     * 因设备题型能力被整关隐藏的关卡数（电视 = 含朗读的关卡）；null = 旧题库服务未下发，
     * 电视仍会显示不含数量的通用说明。
     */
    val excludedLevelCount: Int? = null,
)

/** 只映射「是否值得重试」和「凭证/内容是否坏了」，不携带服务器内部细节。 */
sealed interface CloudLevelsResult {
    data class Ok(val bundle: CloudLevelsBundle) : CloudLevelsResult

    data class Unauthorized(val message: String) : CloudLevelsResult

    data class Retryable(val message: String) : CloudLevelsResult

    data class Rejected(val message: String) : CloudLevelsResult

    data class Invalid(val message: String) : CloudLevelsResult
}

object CloudLevelsClient {
    private val LEVELS_REVISION = Regex("^sha256:[0-9a-f]{64}$")

    fun fetch(learnerId: Long): CloudLevelsResult {
        if (learnerId <= 0L) return CloudLevelsResult.Invalid("learnerId")
        return try {
            CloudLevelsResult.Ok(QbClient.deviceLevels(learnerId))
        } catch (error: QbClient.QbContractException) {
            // 契约不符是确定性失败：重试不会变好，按 INVALID_DOCUMENT 处理并保留上一版。
            CloudLevelsResult.Invalid(error.message.orEmpty())
        } catch (error: QbClient.QbException) {
            classify(error)
        } catch (error: IOException) {
            CloudLevelsResult.Retryable(error.message.orEmpty())
        }
    }

    fun selectedLearner(): CloudLevelsResult = resolveForMember(null)

    /**
     * 解析电视当前应使用的 QB 孩子。
     *
     * - [memberId] == null：沿用 QB 上次的选择（旧后端未投影 `activeMemberId`）。
     * - [memberId] != null：必须能找到该 `memberId` 对应的 QB 孩子；不是 QB 当前选择时
     *   先 `select`，否则 `/next` 仍按上一个孩子取题。找不到（家长 / 未建档案）显式拒绝，
     *   绝不回退到「QB 上次选择」——那会把别的孩子的题库下发给当前用户。
     */
    fun resolveForMember(memberId: Long?): CloudLevelsResult {
        return try {
            val selection = QbClient.deviceLearners()
            if (memberId == null) {
                val selected = selection.learners.firstOrNull { it.selected }
                    ?: return CloudLevelsResult.Rejected("NO_SELECTED_LEARNER")
                return CloudLevelsResult.Ok(bundleOf(selected))
            }
            val target = selection.learners.firstOrNull { it.memberId == memberId }
                ?: return CloudLevelsResult.Rejected("NO_LEARNER_FOR_MEMBER")
            if (!target.selected) QbClient.selectDeviceLearner(target.learnerId)
            CloudLevelsResult.Ok(bundleOf(target))
        } catch (error: QbClient.QbContractException) {
            // 契约不符是确定性失败：重试不会变好，按 INVALID_DOCUMENT 处理并保留上一版。
            CloudLevelsResult.Invalid(error.message.orEmpty())
        } catch (error: QbClient.QbException) {
            classify(error)
        } catch (error: IOException) {
            CloudLevelsResult.Retryable(error.message.orEmpty())
        }
    }

    private fun bundleOf(learner: CloudLearner): CloudLevelsBundle = CloudLevelsBundle(
        learnerId = learner.learnerId,
        memberId = learner.memberId,
        levels = emptyList(),
        checkin = JSONObject(),
        revision = "",
        levelsSource = "",
        learnerGrade = learner.grade,
        excludedLevelCount = null,
    )

    internal fun classify(error: QbClient.QbException): CloudLevelsResult = when {
        error.httpCode == 401 || error.httpCode == 403 ||
            error.apiCode == 401 || error.apiCode == 403 ->
            CloudLevelsResult.Unauthorized(error.message.orEmpty())
        error.httpCode >= 500 || error.httpCode == 0 ->
            CloudLevelsResult.Retryable(error.message.orEmpty())
        else -> CloudLevelsResult.Rejected(error.message.orEmpty())
    }

    internal fun revisionIsValid(revision: String): Boolean =
        LEVELS_REVISION.matches(revision)
}
