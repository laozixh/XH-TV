package com.acplus.tv.quiz

import com.planyourtv.quiz.*
import android.util.Log
import com.planyourtv.policy.PolicyFlowTrace
import com.planyourtv.policy.PolicyRuntime
import com.planyourtv.policy.quiz.QUIZ_MAX_EXPLANATION_CHARS
import com.planyourtv.policy.quiz.QUIZ_MAX_ITEMS
import com.planyourtv.policy.quiz.QUIZ_MAX_LISTEN_TEXT_CHARS
import com.planyourtv.policy.quiz.QUIZ_MAX_MEANING_CHARS
import com.planyourtv.policy.quiz.QUIZ_MAX_OPTION_CHARS
import com.planyourtv.policy.quiz.QUIZ_MAX_OPTIONS
import com.planyourtv.policy.quiz.QUIZ_MAX_PHONETIC_CHARS
import com.planyourtv.policy.quiz.QUIZ_MAX_PROMPT_CHARS
import com.planyourtv.policy.quiz.QUIZ_MAX_READ_ALOUD_PASS_SCORE
import com.planyourtv.policy.quiz.QUIZ_MAX_READ_ALOUD_RECORD_SEC
import com.planyourtv.policy.quiz.QUIZ_MAX_TIME_LIMIT_SEC
import com.planyourtv.policy.quiz.QUIZ_MIN_OPTIONS
import com.planyourtv.policy.quiz.QUIZ_MIN_READ_ALOUD_PASS_SCORE
import com.planyourtv.policy.quiz.QUIZ_MIN_READ_ALOUD_RECORD_SEC
import com.planyourtv.policy.quiz.QUIZ_MIN_TIME_LIMIT_SEC
import com.planyourtv.policy.quiz.QuizAnswerKind
import com.planyourtv.policy.quiz.QuizDictationSpec
import com.planyourtv.policy.quiz.QuizDictationText
import com.planyourtv.policy.quiz.QuizDifficultySeconds
import com.planyourtv.policy.quiz.QuizItem
import com.planyourtv.policy.quiz.QuizPresentation
import com.planyourtv.policy.quiz.QuizReadAloudSpec
import com.planyourtv.policy.quiz.QuizRewardProfile
import com.planyourtv.policy.quiz.QuizSession
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * 云模式统一取题链路：主后端 `quiz-unlock/runs` + QB `quiz/runs` 的唯一客户端。
 *
 * 2026-12-08 用户口径：云端题库只作为本地执行的数据源。开轮后电视用 QB `pack`
 * 一次取齐题目 + 答案 + 解析 + 听力原文，之后判分、计时、结算全部在本地完成，
 * 与本地 Web 题库走完全相同的 [QuizChallenge] 流程；取包之后断网不影响本轮答题
 * 与解锁计时。网络只剩三件事：开轮取包、轮内加练取包、事后结果回传。
 *
 * 身份链（三段，全部一次到位，不缓存跨轮票据）：
 * 1. 设备凭证 → 主后端 `device-entry` 换一次性入口票；
 * 2. 入口票 → `quiz-unlock/sessions` 换受限会话；
 * 3. 受限会话 → `quiz-unlock/runs` 创建 / 续答轮次，拿 `qbTicket`；
 * 4. `qbTicket` → QB `auth/sessions` 换 `qbr_` 轮次令牌，之后所有 QB 调用带它。
 *
 * `qbTicket` 有效期只有 60 秒且一次性；令牌过期或 401 时用本轮留档的
 * [QuizSession.cloudRunRequest] 重新走 3+4（主后端对未结束轮次原样返回并补发新票），
 * 轮次 id 必须不变——变了说明原轮次已不可续答，显式按过期处理，绝不悄悄换一轮。
 */
object CloudRunClient {
    private const val TAG = "CloudRunClient"

    private const val MAIN_TIMEOUT_MS = 10_000
    private const val RUN_TIMEOUT_MS = 15_000
    private const val TTS_TIMEOUT_MS = 20_000
    /** 令牌剩余不足 2 分钟就先换新，避免提交途中过期。 */
    private const val TOKEN_MARGIN_MS = 120_000L

    private val RUN_UID = Regex("^[A-Za-z0-9_-]{8,80}$")
    private val RUN_QUESTION_ID = Regex("^qb_([0-9]{1,4})_[0-9a-f]{16}$")
    private val DIFFICULTIES = setOf("easy", "medium", "hard")

    /** 非朗读关卡沿用历史上的选择题型：创建轮次时冻结，QB 快照按此过滤。 */
    private val CHOICE_QUESTION_TYPES = listOf("SINGLE", "MULTIPLE")
    private const val READ_ALOUD_QUESTION_TYPE = "READ_ALOUD"
    private const val DICTATION_QUESTION_TYPE = "DICTATION"
    /** 听写题与朗读共用最长输入限制（QB 侧同为 200 字符）。 */
    private const val MAX_DICTATION_INPUT_CHARS = 200
    /** 与 QB 同一幂等键规则：网络未知 / 正在评分时用同一个 id 重试。 */
    private val READ_ALOUD_REQUEST_ID = Regex("^[A-Za-z0-9_-]{8,64}$")
    /** 覆盖 QB 侧 30s 上游超时 + 排队余量；客户端评分超时约 45s。 */
    private const val READ_ALOUD_TIMEOUT_MS = 45_000
    private const val MAX_ELAPSED_SEC = 3_600
    /** 与 QCD 校验同口径：最低解锁门槛最多 (Int.MAX/60) 分钟。 */
    private const val MAX_MIN_UNLOCK_MINUTES = Int.MAX_VALUE / 60
    /** 加练预算的契约上限（业务配置远小于此，仅防溢出）。 */
    private const val MAX_AUTO_EXTRA_QUESTIONS = 1_000

    private const val OTHER_DEVICE_MESSAGE =
        "这一轮答题已经开始过了，请先完成那一轮再试"
    private const val MANUAL_ROUND_MESSAGE =
        "这一轮答题是在手动计时模式下开始的，请先在手机上完成那一轮再试"
    /** 设备端只做本地时间结算；果时轮次归 QB web 独立结算，不能跨链路上报。 */
    private const val FRUIT_ROUND_MESSAGE =
        "这一轮答题按果时结算，请先在手机端完成这一轮再试"
    private const val RUN_MODE_DEVICE_MINUTES = "DEVICE_MINUTES"
    private const val RUN_MODE_MANUAL_MINUTES = "MANUAL_MINUTES"
    private const val RUN_MODE_FRUIT = "FRUIT"
    private const val REWARD_UNIT_FRUIT = "FRUIT"
    private const val RUN_STATUS_CREATED = "CREATED"
    private const val QB_STATUS_IN_PROGRESS = "IN_PROGRESS"

    /** 业务拒绝（人话可直接展示，不含服务器内部细节）。 */
    class RunRejectedException(val userMessage: String) : IOException(userMessage)

    /** 轮次已不可续答（票据换了另一轮 / 轮次记录缺失）：显式过期，绝不静默重开。 */
    class RunExpiredException(message: String) : IOException(message)

    /** 本轮 QB 令牌；[tokenExpiresAt] 是墙钟毫秒，跨进程重启仍然有效。 */
    data class Credential(
        val runUid: String,
        val token: String,
        val tokenExpiresAt: Long,
    )

    /** 一次成功创建/续答的轮次：留档 [requestJson] 供 401 后原样重放。 */
    data class OpenedRun(
        val runUid: String,
        val credential: Credential,
        val requestJson: JSONObject,
        val runExpiresAt: Long,
        val runStatus: String,
        val state: JSONObject,
    )

    data class CallResult(
        /** 已剥掉 `{code,message,result}` 外壳的业务数据。 */
        val result: JSONObject,
        val credential: Credential,
    )

    /**
     * 一次 `pack` 的完整投影：带答案的题项 + 本轮冻结的结算参数。
     *
     * 奖励秒数 / 单轮上限 / 最低门槛全部来自 QB 轮次计划（主后端开轮时冻结），
     * 设备据此在本地完成与主后端逐位一致的结算：
     * net = Σ(对题奖励) − Σ(错题扣减)，再按 [maxEarnedSeconds] 截断、按
     * [minUnlockSeconds] 判门槛。加练预算（[autoExtraEnabled] /
     * [autoExtraMaxQuestions] 与 [questionCount] − [plannedCount]）用于本地判断
     * 「还能不能继续加练」——本地执行轮次服务端看不到作答行，提示恒为 null。
     */
    data class RunItems(
        val items: List<QuizItem>,
        /** 内部题 id -> 需要预下载的公共图形题地址。 */
        val imageUrls: Map<String, String>,
        val rewardSeconds: QuizDifficultySeconds,
        val penaltySeconds: QuizDifficultySeconds,
        val maxEarnedSeconds: Int,
        val minUnlockSeconds: Int,
        /** QB 快照里的总题数（含已追加的加练题）。 */
        val questionCount: Int,
        /** 开轮计划题数（不含加练）。 */
        val plannedCount: Int,
        val autoExtraEnabled: Boolean,
        val autoExtraMaxQuestions: Int,
    ) {
        /** 与本地 v6 结算完全同一口径的冻结奖励画像。 */
        fun rewardProfile(): QuizRewardProfile = QuizRewardProfile(
            correctSeconds = rewardSeconds,
            penaltySeconds = penaltySeconds,
            maxEarnedSeconds = maxEarnedSeconds,
            minUnlockSeconds = minUnlockSeconds,
        )

        /**
         * 本轮是否还能继续加练：开关 + 还有剩余加练额度。2026-12-10 用户口径：
         * 朗读/听写与其它题型一样支持加练，不再按题型关闭；朗读评分成本由主后端冻结的
         * 加练额度（受每轮朗读题数上限约束）与家庭日额度封顶。
         */
        fun canContinueExtra(): Boolean =
            autoExtraEnabled &&
                autoExtraMaxQuestions > 0 &&
                questionCount - plannedCount < autoExtraMaxQuestions
    }

    // ------------------------------------------------------------------
    // 开轮
    // ------------------------------------------------------------------

    /**
     * 为 [level] 创建（或续答）一轮。所有校验失败都以异常返回：
     * - [QbClient.QbException]：服务器业务拒绝，[QbClient.QbException.businessMessage] 可直接展示；
     * - [RunRejectedException]：电视侧判定的确定性拒绝（别的设备 / 手动计时轮次）；
     * - [RunExpiredException]：轮次身份不一致；
     * - [QbClient.QbContractException] / [IOException]：契约不符或网络失败。
     */
    fun open(
        plan: QuizCloudRoundPlan,
        level: QuizCloudLevel,
        deviceNo: String,
    ): OpenedRun {
        if (deviceNo.isBlank()) {
            throw RunRejectedException("这台电视还没有绑定到家庭，请先在 App 里绑定")
        }
        // 成人趣味题库同样从设备端开轮（带 deviceNo，主后端走设备时间结算）；
        // 若服务端仍返回果时轮次，下面的 runMode 校验会显式拒绝，不在设备端跨链路结算。
        val request = buildRunRequest(plan, level, deviceNo)
        var allowCancelRetry = true
        while (true) {
            val run = createRun(request)
            val runUid = run.optString("runUid", "").trim()
            if (!RUN_UID.matches(runUid)) throw QbClient.QbContractException("run missing runUid")

            val runMode = runModeOf(run)
            if (runMode == RUN_MODE_FRUIT) {
                Log.w(TAG, "refusing fruit reward run on the device: $runUid")
                throw RunRejectedException(FRUIT_ROUND_MESSAGE)
            }
            if (runMode == RUN_MODE_MANUAL_MINUTES) {
                Log.w(TAG, "resumed run belongs to manual timing: $runUid")
                throw RunRejectedException(MANUAL_ROUND_MESSAGE)
            }
            if (runMode != RUN_MODE_DEVICE_MINUTES) {
                throw QbClient.QbContractException("run has an unknown run mode: $runMode")
            }
            val runDeviceNo = run.optJSONObject("device")
                ?.optString("deviceNo", "")?.trim().orEmpty()
            if (runDeviceNo.isEmpty() || runDeviceNo != deviceNo) {
                // 续答由主后端按 (familyId, memberId) 恢复，轮次可能落在别的设备：
                // 结算会把时长下发给那台设备，电视照答等于白答，显式拒绝。
                Log.w(TAG, "resumed run belongs to another device: $runUid")
                throw RunRejectedException(OTHER_DEVICE_MESSAGE)
            }

            val runStatus = run.optString("status", "").trim()
            // qbTicket 一次性：只兑换一次，start 直接复用这份凭证。
            val credential = credentialFrom(run, runUid)
            val state = startRun(credential, runUid)
            val qbStatus = state.optString("status", "").trim()
            val answeredCount = state.optInt("answeredCount", 0)

            // 已经完全答完、只差结算 / 已结算的轮次交给调用方走 finish；
            // 答到一半的轮次不能抢答，显式拒绝，不静默作废孩子的进度。
            if (qbStatus == QB_STATUS_IN_PROGRESS && answeredCount > 0) {
                Log.w(TAG, "resumed run already has answers: run=$runUid answered=$answeredCount")
                throw RunRejectedException(OTHER_DEVICE_MESSAGE)
            }

            // 主后端续答不比较来源 / 范围（2026-11-25 口径只认 cancel 重开），所以
            // 之前没答过就被中断的轮次可能属于另一个关卡：它与本次选择的关卡不一致时
            // 显式 cancel 后按本次请求重开一轮。有作答的轮次绝不 cancel（上面已拒绝）。
            val mismatched = runStatus == RUN_STATUS_CREATED &&
                qbStatus == QB_STATUS_IN_PROGRESS &&
                !resumedMatchesRequest(run, request)
            if (mismatched && allowCancelRetry) {
                Log.i(TAG, "resumed unstarted run does not match the selected level; cancelling: $runUid")
                PolicyFlowTrace.event("quiz.cloudrun.cancel_stale", "run" to runUid)
                cancelRun(runUid, request.optLong("learnerId", 0L))
                allowCancelRetry = false
                continue
            }

            val expiresAt = parseTimestamp(run.opt("expiresAt"))
            if (expiresAt <= 0L) throw QbClient.QbContractException("run missing expiresAt")
            PolicyFlowTrace.event(
                "quiz.cloudrun.open",
                "run" to runUid,
                "status" to runStatus,
                "qbStatus" to qbStatus,
                "questions" to state.optJSONArray("items")?.length().orZero(),
            )
            Log.i(
                TAG,
                "cloud run opened: run=$runUid status=$runStatus qb=$qbStatus " +
                    "adult=${run.optBoolean("adult", false)} " +
                    "source=${run.optString("source", "-")} " +
                    "sources=${run.optJSONArray("sources")} " +
                    "questions=${state.optJSONArray("items")?.length().orZero()} " +
                    "expiresAt=$expiresAt",
            )
            return OpenedRun(
                runUid = runUid,
                credential = credential,
                // 留档给 401 重放 / 进程重启后补取题包的请求体不能带 fresh：
                // 重放必须续答同一 runUid，带 fresh 会被主后端当成全新一轮。
                requestJson = withoutFresh(request),
                runExpiresAt = expiresAt,
                runStatus = runStatus,
                state = state,
            )
        }
    }

    /**
     * 续答轮次与本次请求是否是同一关：来源集合、范围、题型快照都一致才算。
     * 题数不参与比较——免费家庭 / 当日剩余额度会让服务端合法截断题数。
     */
    private fun resumedMatchesRequest(run: JSONObject, request: JSONObject): Boolean {
        val runSources = stringSet(run.optJSONArray("sources"))
        if (runSources.isEmpty()) {
            run.optString("source", "").trim().takeIf { it.isNotEmpty() }
                ?.let { runSources += it.uppercase(Locale.ROOT) }
        }
        if (runSources != stringSet(request.optJSONArray("sources"))) return false
        val requestScope = request.optJSONObject("scope") ?: return true
        val runScope = run.optJSONObject("scope") ?: return false
        if (canonicalJson(runScope) != canonicalJson(requestScope)) return false
        // 旧轮次没有题型快照时主后端已按不兼容拒绝，这里只校验显式快照。
        val runTypes = run.optJSONObject("plan")?.optJSONArray("questionTypes") ?: return true
        val requestTypes = stringSet(request.optJSONArray("questionTypes"))
        if (requestTypes.isEmpty()) return false
        return stringSet(runTypes) == requestTypes
    }

    /**
     * 深拷贝请求体并去掉 `fresh`：持久化 / 401 重放的请求必须续答同一 runUid，
     * 一次性「开新轮」标记只属于本次创建请求。
     */
    private fun withoutFresh(request: JSONObject): JSONObject =
        JSONObject(request.toString()).apply { remove("fresh") }

    private fun stringSet(array: JSONArray?): MutableSet<String> {
        if (array == null) return mutableSetOf()
        val values = mutableSetOf<String>()
        for (index in 0 until array.length()) {
            val value = array.optString(index, "").trim().uppercase(Locale.ROOT)
            if (value.isNotEmpty()) values += value
        }
        return values
    }

    /**
     * Key-order independent JSON comparison. Android's org.json has no `similar`,
     * and the echoed scope may reorder keys or widen whole numbers, so compare a
     * canonical form instead of raw strings.
     */
    private fun canonicalJson(value: Any?): String = when (value) {
        is JSONObject -> value.keys().asSequence().sorted()
            .joinToString(prefix = "{", postfix = "}") { key ->
                JSONObject.quote(key) + ":" + canonicalJson(value.opt(key))
            }
        is JSONArray -> (0 until value.length()).joinToString(prefix = "[", postfix = "]") {
            canonicalJson(value.opt(it))
        }
        is Number -> value.toString()
        is Boolean -> value.toString()
        JSONObject.NULL, null -> "null"
        else -> JSONObject.quote(value.toString())
    }

    /**
     * 孩子主动退出本轮：取消服务端轮次，下次进入必须重新选关。
     *
     * 自动重开链路（[open]）只对从未作答的轮次调用 [cancelRun]；主动退出是
     * 用户明确放弃，答到一半的轮次也照常取消，服务端只拒绝已结算轮次。
     * 业务拒绝与网络失败都原样抛出：前者说明轮次已不可用，后者说明服务端
     * 状态未知，都不能假装已经作废。
     */
    fun cancelRound(session: QuizSession) {
        val runUid = session.cloudRunUid ?: throw RunExpiredException("cloud run is missing")
        val learnerId = session.cloudRunRequest?.optLong("learnerId", 0L) ?: 0L
        if (learnerId <= 0L) throw QbClient.QbContractException("run request has no learnerId")
        cancelRun(runUid, learnerId)
        PolicyFlowTrace.event("quiz.cloudrun.cancel_exit", "run" to runUid)
        Log.i(TAG, "cloud run cancelled on child exit: run=$runUid")
    }

    /** 取消一轮未结算轮次；调用方决定有作答的轮次是否允许取消。 */
    private fun cancelRun(runUid: String, learnerId: Long) {
        val entry = createDeviceEntry(learnerId)
        val sessionToken = createSession(entry.ticket)
        val result = requireResult(
            CloudRunHttp.post(
                url = "${QbClient.mainApiBase()}/quiz-unlock/runs/$runUid/cancel",
                token = sessionToken,
                body = "{}",
                timeoutMs = RUN_TIMEOUT_MS,
            ),
            "quiz-unlock cancel",
        )
        val cancelled = result.optString("runUid", "").trim()
        if (cancelled != runUid) {
            throw QbClient.QbContractException("cancel returned another run")
        }
        Log.i(TAG, "cloud run cancelled: run=$runUid")
    }

    /**
     * 用留档的创建请求重新走「换票 → 换会话 → 续答」链，只接受同一轮次。
     * 轮次不同 = 原轮次已过期 / 被作废，显式过期。
     */
    fun reauthorize(session: QuizSession): Credential {
        val runUid = session.cloudRunUid ?: throw RunExpiredException("cloud run is missing")
        val request = session.cloudRunRequest ?: throw RunExpiredException("cloud run is missing")
        val run = createRun(request)
        val resumedUid = run.optString("runUid", "").trim()
        if (resumedUid != runUid || !RUN_UID.matches(resumedUid)) {
            Log.w(TAG, "reauthorize returned another run: expected=$runUid actual=$resumedUid")
            throw RunExpiredException("cloud run is no longer resumable")
        }
        if (runModeOf(run) != RUN_MODE_DEVICE_MINUTES) {
            // 设备端只续答本地时间结算轮次；果时 / 手动计时轮次不可在设备继续。
            throw RunExpiredException("cloud run is no longer resumable")
        }
        val credential = credentialFrom(run, runUid)
        Log.i(TAG, "cloud run reauthorized: run=$runUid")
        PolicyFlowTrace.event("quiz.cloudrun.reauth", "run" to runUid)
        return credential
    }

    // ------------------------------------------------------------------
    // 题包 / 加练 / 语音
    // ------------------------------------------------------------------

    /**
     * 取整轮题包（题目 + 答案 + 解析 + 听力原文）。[opened] 来自 [open]，此时会话
     * 还没落库；令牌过期 / 401 时按留档请求原样重放后重试一次，轮次 id 必须不变。
     */
    fun pack(opened: OpenedRun): CallResult {
        val url = "${QbClient.qbBase}/api/v1/quiz/runs/${opened.runUid}/pack"
        return try {
            CallResult(
                requireResult(
                    CloudRunHttp.request("POST", url, opened.credential.token, "{}", RUN_TIMEOUT_MS),
                    "qb run pack",
                ),
                opened.credential,
            )
        } catch (error: QbClient.QbException) {
            if (!isAuthFailure(error)) throw error
            Log.w(TAG, "cloud run token rejected during pack; reauthorizing run=${opened.runUid}")
            val run = createRun(opened.requestJson)
            val resumedUid = run.optString("runUid", "").trim()
            if (resumedUid != opened.runUid) {
                throw RunExpiredException("cloud run is no longer resumable")
            }
            val fresh = credentialFrom(run, resumedUid)
            CallResult(
                requireResult(
                    CloudRunHttp.request("POST", url, fresh.token, "{}", RUN_TIMEOUT_MS),
                    "qb run pack",
                ),
                fresh,
            )
        }
    }

    /** 轮内加练后重新取包（含新追加题目的答案）；与 [pack] 同一契约。 */
    fun pack(session: QuizSession): CallResult =
        call(session, "POST", "/pack", JSONObject(), RUN_TIMEOUT_MS)

    /**
     * 提交一道听写（拼写）。答案由 QB 判定，电视只上传孩子键入的文本；
     * 超时由调用方把 [elapsedSec] 推到限时之外保留已键入内容，服务端判超时错误。
     */
    fun answerDictation(
        session: QuizSession,
        orderNo: Int,
        textAnswer: String,
        elapsedSec: Int,
    ): CallResult {
        if (orderNo !in 1..QUIZ_MAX_ITEMS) {
            throw QbClient.QbContractException("dictation order is invalid")
        }
        if (elapsedSec !in 0..MAX_ELAPSED_SEC) {
            throw QbClient.QbContractException("dictation elapsed is invalid")
        }
        if (textAnswer.length > MAX_DICTATION_INPUT_CHARS) {
            throw QbClient.QbContractException("dictation answer is too long")
        }
        val body = JSONObject()
            .put("orderNo", orderNo)
            .put("elapsedSec", elapsedSec)
            .put("textAnswer", textAnswer)
        return call(session, "POST", "/answers", body, RUN_TIMEOUT_MS)
    }

    /**
     * 提交一次朗读评分（腾讯云 SOE 由 QB 服务端代理，电视 / 手机不持有任何密钥）。
     *
     * [audio] 是 16 kHz / 16-bit / 单声道 WAV；超时标记不传音频，服务端免费受理。
     * [clientRequestId] 是幂等键：网络未知 / 服务端「正在评分」时用同一个 id 重试，
     * 已经评过分时服务端原样返回权威结果；只有明确失败（上游 503）之后才换新 id，
     * 换新 id 会消耗一次尝试。参考文本由本轮快照决定，这里只转发音频。
     */
    fun scoreReadAloud(
        session: QuizSession,
        orderNo: Int,
        clientRequestId: String,
        audio: ByteArray?,
        timedOut: Boolean,
        elapsedSec: Int,
    ): CallResult {
        if (orderNo !in 1..QUIZ_MAX_ITEMS) {
            throw QbClient.QbContractException("read-aloud order is invalid")
        }
        if (!READ_ALOUD_REQUEST_ID.matches(clientRequestId)) {
            throw QbClient.QbContractException("read-aloud request id is invalid")
        }
        if (elapsedSec !in 0..MAX_ELAPSED_SEC) {
            throw QbClient.QbContractException("read-aloud elapsed is invalid")
        }
        if (timedOut) {
            if (audio != null && audio.isNotEmpty()) {
                throw QbClient.QbContractException("timed-out read-aloud must not carry audio")
            }
        } else if (audio == null || audio.isEmpty()) {
            throw QbClient.QbContractException("read-aloud audio is missing")
        }
        val fields = linkedMapOf(
            "orderNo" to orderNo.toString(),
            "clientRequestId" to clientRequestId,
            "elapsedSec" to elapsedSec.toString(),
        )
        if (timedOut) fields["timedOut"] = "true"
        return callMultipart(
            session = session,
            path = "/read-aloud/score",
            fields = fields,
            audio = if (timedOut) null else audio,
            timeoutMs = READ_ALOUD_TIMEOUT_MS,
        )
    }

    /**
     * 提交一次解析页跟读练习评分（与计分同一 QB 付费代理）。
     *
     * 只对已作答的朗读题开放：服务端只回分数，不修改本轮判分状态、不消耗计分
     * 尝试次数；与计分共用家庭日额度 / 全局预算 / 限流。参考文本仍由本轮快照
     * 决定，这里只转发录音与幂等键。
     */
    fun scoreReadAloudPractice(
        session: QuizSession,
        orderNo: Int,
        clientRequestId: String,
        audio: ByteArray,
    ): CallResult {
        if (orderNo !in 1..QUIZ_MAX_ITEMS) {
            throw QbClient.QbContractException("read-aloud practice order is invalid")
        }
        if (!READ_ALOUD_REQUEST_ID.matches(clientRequestId)) {
            throw QbClient.QbContractException("read-aloud practice request id is invalid")
        }
        if (audio.isEmpty()) {
            throw QbClient.QbContractException("read-aloud practice audio is missing")
        }
        return callMultipart(
            session = session,
            path = "/read-aloud/practice-score",
            fields = linkedMapOf(
                "orderNo" to orderNo.toString(),
                "clientRequestId" to clientRequestId,
            ),
            audio = audio,
            timeoutMs = READ_ALOUD_TIMEOUT_MS,
        )
    }

    fun autoExtra(session: QuizSession): CallResult =
        call(session, "POST", "/auto-extra", JSONObject(), RUN_TIMEOUT_MS)

    // ------------------------------------------------------------------
    // 结果补报（本地执行轮次的唯一上报出口）
    // ------------------------------------------------------------------

    /**
     * 把一轮本地执行的完整结果补报给两套账：
     *
     * 1. 主后端 `POST /quiz-unlock/runs/{runUid}/result`：只镜像记账（轮次 /
     *    每日统计 / 设备娱乐额度），不做下发决策也不碰秒池；响应里补发一张
     *    60 秒一次性 `qbTicket`。
     * 2. QB `POST /quiz/runs/{runUid}/result-report`：逐题回填快照（错题本 /
     *    轮次计数 / 时间轴）。用第 1 步的新票据换 `qbr_` 令牌，不依赖开轮时的
     *    旧令牌（可能早已过期）。
     *
     * 全链路幂等：主后端按 counts / 时长比对重复上报，QB 跳过已作答行。
     * [mainBody] 与 [answers] 均来自设备本地留档，由调用方解析持久化 payload 得到。
     * 网络失败 / 5xx / 业务 500 原样抛出由调用方退避重试；400 / 403 / 404 / 409
     * 等确定性拒绝也原样抛出，由调用方判断为终局并丢弃队列项。
     */
    fun reportLocalResult(
        learnerId: Long,
        runUid: String,
        mainBody: JSONObject,
        answers: JSONArray,
    ) {
        if (!RUN_UID.matches(runUid)) {
            throw QbClient.QbContractException("result report run id is invalid")
        }
        if (answers.length() == 0 || answers.length() > QUIZ_MAX_ITEMS) {
            throw QbClient.QbContractException("result report answers are out of range")
        }
        val entry = createDeviceEntry(learnerId)
        val sessionToken = createSession(entry.ticket)
        val recorded = requireResult(
            CloudRunHttp.post(
                url = "${QbClient.mainApiBase()}/quiz-unlock/runs/$runUid/result",
                token = sessionToken,
                body = mainBody.toString(),
                timeoutMs = RUN_TIMEOUT_MS,
            ),
            "quiz-unlock result",
        )
        val echoed = recorded.optString("runUid", "").trim()
        if (echoed != runUid) {
            throw QbClient.QbContractException("result report belongs to another run")
        }
        val credential = credentialFrom(recorded, runUid)
        val qbBody = JSONObject()
            .put("startedAtMs", mainBody.optLong("startedAtMs", 0L))
            .put("finishedAtMs", mainBody.optLong("finishedAtMs", 0L))
            .put("answers", answers)
        val applied = requireResult(
            CloudRunHttp.post(
                url = "${QbClient.qbBase}/api/v1/quiz/runs/$runUid/result-report",
                token = credential.token,
                body = qbBody.toString(),
                timeoutMs = RUN_TIMEOUT_MS,
            ),
            "qb run result-report",
        )
        val status = applied.optString("status", "").trim()
        if (status !in QB_RESULT_STATUSES) {
            throw QbClient.QbContractException("result report returned an unexpected run status")
        }
        PolicyFlowTrace.event(
            "quiz.cloudrun.result_report",
            "run" to runUid,
            "status" to status,
            "applied" to applied.optInt("applied", -1),
            "skipped" to applied.optInt("skipped", -1),
        )
        Log.i(
            TAG,
            "cloud result reported: run=$runUid status=$status " +
                "applied=${applied.optInt("applied", -1)} " +
                "skipped=${applied.optInt("skipped", -1)} " +
                "settled=${recorded.optBoolean("justSettled", false)} " +
                "granted=${recorded.optInt("grantedSeconds", 0)}s",
        )
    }

    /**
     * 取本轮某题的读题语音地址；[part] 是 QB 的发布口径（stem/optionN/answer/explanation）。
     *
     * [letters] 只用于 answerText：选项在客户端打乱，屏幕字母只有客户端知道；
     * 服务端按发布顺序把它与答案文本拼成同一句话合成，不据此判分、不拼音频。
     */
    fun ttsClip(session: QuizSession, orderNo: Int, part: String,
                letters: String? = null): QbClient.CloudTtsClip {
        val path = buildString {
            append("/tts?orderNo=").append(orderNo)
            append("&part=").append(URLEncoder.encode(part, "UTF-8"))
            if (!letters.isNullOrEmpty()) {
                append("&letters=").append(URLEncoder.encode(letters, "UTF-8"))
            }
        }
        val result = call(session, "GET", path, null, TTS_TIMEOUT_MS).result
        return QbClient.parseTtsResult(result, part)
    }

    
    // ------------------------------------------------------------------
    // 题集解析（唯一入口：开轮状态与加练追加共用）
    // ------------------------------------------------------------------

    /**
     * 把 QB `pack` 的题集投影成可离线执行的电视题项。
     *
     * 题项**必须带答案**（[QuizItem.answerKnown] = true）：判分与奖励完全在本地，
     * 与本地题库同一套流程。答案缺失 / 越界 / 重复或题型不支持一律抛
     * [QbClient.QbContractException]，绝不猜答案或降级成服务端判分。
     */
    fun parsePackItems(
        pack: JSONObject,
        runUid: String,
        expectedStartOrderNo: Int,
        showPinyin: Boolean = false,
    ): RunItems {
        val echoedUid = pack.optString("runUid", "").trim()
        if (echoedUid != runUid) {
            throw QbClient.QbContractException("run pack belongs to another run")
        }
        if (pack.optString("status", "").trim() != QB_STATUS_IN_PROGRESS) {
            throw QbClient.QbContractException("run pack is not in progress")
        }
        val array = pack.optJSONArray("items")
            ?: throw QbClient.QbContractException("run pack missing items")
        if (array.length() == 0) throw QbClient.QbContractException("run has no questions")
        if (array.length() > QUIZ_MAX_ITEMS) {
            throw QbClient.QbContractException("run question count is out of range")
        }
        val imageUrls = linkedMapOf<String, String>()
        val items = (0 until array.length()).map { index ->
            val raw = array.optJSONObject(index)
                ?: throw QbClient.QbContractException("run item is not an object")
            val orderNo = raw.optInt("orderNo", 0)
            if (orderNo != expectedStartOrderNo + index) {
                throw QbClient.QbContractException("run item order is not sequential")
            }
val parsed = parsePackItem(raw, runUid, orderNo)
            val item = if (showPinyin) QuizPinyinAnnotator.annotate(parsed) else parsed
            QbClient.parseImageUrl(raw)?.let { imageUrls[item.questionId] = it }
            item
        }
        // 结算与加练参数必须随包一次到齐：缺任何一项都说明服务端契约不一致，
        // 显式拒绝整轮，绝不本地补默认值（那会让结算与主后端对不上）。
        val counted = pack.optInt("questionCount", -1)
        if (counted != items.size) {
            throw QbClient.QbContractException("run pack question count disagrees with its items")
        }
        val planned = pack.optInt("plannedCount", -1)
        if (planned !in 1..items.size) {
            throw QbClient.QbContractException("run pack planned count is out of range")
        }
        val maxEarnedSeconds = pack.optInt("maxEarnedSeconds", -1)
        if (maxEarnedSeconds !in 60..10_800) {
            throw QbClient.QbContractException("run pack reward cap is out of range")
        }
        val minUnlockMinutes = pack.optInt("minUnlockMinutes", -1)
        if (minUnlockMinutes !in 0..MAX_MIN_UNLOCK_MINUTES) {
            throw QbClient.QbContractException("run pack unlock threshold is out of range")
        }
        val autoExtraMax = pack.optInt("autoExtraMaxQuestions", -1)
        if (autoExtraMax !in 0..MAX_AUTO_EXTRA_QUESTIONS) {
            throw QbClient.QbContractException("run pack extra practice budget is out of range")
        }
        // 取包链路排查：题数 / 首题题型 / 首题题干前缀（不记听写答案）。
        val firstLabel = items.first().let { first ->
            if (first.isDictation) "dictation" else first.prompt.take(30)
        }
        Log.i(
            TAG,
            "run pack parsed: run=$runUid count=${items.size} planned=$planned " +
                "figures=${imageUrls.size} cap=${maxEarnedSeconds}s " +
                "threshold=${minUnlockMinutes}min extra=$autoExtraMax first=$firstLabel",
        )
        return RunItems(
            items = items,
            imageUrls = imageUrls,
            rewardSeconds = difficultySeconds(pack, "rewardsSeconds"),
            penaltySeconds = difficultySeconds(pack, "penaltiesSeconds"),
            maxEarnedSeconds = maxEarnedSeconds,
            minUnlockSeconds = minUnlockMinutes * 60,
            questionCount = counted,
            plannedCount = planned,
            autoExtraEnabled = pack.optBoolean("autoExtraEnabled", false),
            autoExtraMaxQuestions = autoExtraMax,
        )
    }

    /**
     * QB 的 difficultyMap 键固定为大写（EASY / MEDIUM / HARD），每项 0..1800 秒。
     * 缺失或越界一律契约异常——结算参数错误不能靠「读成 0」静默吞掉。
     */
    private fun difficultySeconds(pack: JSONObject, key: String): QuizDifficultySeconds {
        val map = pack.optJSONObject(key)
            ?: throw QbClient.QbContractException("run pack missing $key")
        fun value(name: String): Int {
            val seconds = map.optInt(name, -1)
            if (seconds !in 0..1800) {
                throw QbClient.QbContractException("run pack $key.$name is out of range")
            }
            return seconds
        }
        return QuizDifficultySeconds(
            easy = value("EASY"),
            medium = value("MEDIUM"),
            hard = value("HARD"),
        )
    }

    private fun parsePackItem(raw: JSONObject, runUid: String, orderNo: Int): QuizItem {
        val type = raw.optString("questionType", "").trim().uppercase(Locale.ROOT)
        val answerKind = when (type) {
            "SINGLE" -> QuizAnswerKind.SINGLE
            "MULTIPLE" -> QuizAnswerKind.MULTIPLE
            READ_ALOUD_QUESTION_TYPE -> QuizAnswerKind.READ_ALOUD
            DICTATION_QUESTION_TYPE -> QuizAnswerKind.DICTATION
            else -> throw QbClient.QbContractException("run pack carries an unsupported question type")
        }
        if (answerKind == QuizAnswerKind.DICTATION) {
            return parseDictationItem(raw, runUid, orderNo)
        }
        val prompt = raw.optString("stem", "").trim()
        if (prompt.isEmpty() || prompt.length > QUIZ_MAX_PROMPT_CHARS) {
            throw QbClient.QbContractException("run question stem is out of range")
        }
        val optionsArray = raw.optJSONArray("options")
            ?: throw QbClient.QbContractException("run question options missing")
        if (answerKind == QuizAnswerKind.READ_ALOUD) {
            return parseReadAloudItem(raw, runUid, orderNo, prompt, optionsArray.length())
        }
        if (optionsArray.length() !in QUIZ_MIN_OPTIONS..QUIZ_MAX_OPTIONS) {
            throw QbClient.QbContractException("run question option count is out of range")
        }
        val options = (0 until optionsArray.length()).map { index ->
            val text = optionsArray.optString(index, "").trim()
            if (text.isEmpty() || text.length > QUIZ_MAX_OPTION_CHARS) {
                throw QbClient.QbContractException("run question option is out of range")
            }
            text
        }
        if (options.map { it.lowercase(Locale.ROOT) }.toSet().size != options.size) {
            throw QbClient.QbContractException("run question options are duplicated")
        }
        val answerIndices: List<Int>
        val answerIndex: Int
        if (answerKind == QuizAnswerKind.MULTIPLE) {
            val array = raw.optJSONArray("answerIndexes")
                ?: throw QbClient.QbContractException("run pack multiple item missing its answer")
            val parsed = (0 until array.length()).map { array.optInt(it, -1) }
            if (parsed.size !in 2..options.size || parsed.any { it !in options.indices }) {
                throw QbClient.QbContractException("run pack multiple answer is out of range")
            }
            answerIndices = parsed.distinct().sorted()
            if (answerIndices.size != parsed.size) {
                throw QbClient.QbContractException("run pack multiple answer is duplicated")
            }
            // 会话校验要求多选的 answerIndex 与答案集合首项一致（v7 兼容口径）。
            answerIndex = answerIndices.first()
        } else {
            answerIndex = raw.optInt("answerIndex", -1)
            if (answerIndex !in options.indices) {
                throw QbClient.QbContractException("run pack item is missing its answer")
            }
            answerIndices = emptyList()
        }
        val subject = raw.optString("subject", "").trim()
        if (subject.length > 32) throw QbClient.QbContractException("run question subject is too long")
        val difficulty = raw.optString("difficulty", "").trim().lowercase(Locale.ROOT)
        if (difficulty.isNotEmpty() && difficulty !in DIFFICULTIES) {
            throw QbClient.QbContractException("run question difficulty is invalid")
        }
        val source = raw.optString("source", "").trim()
        if (source.length > 32) throw QbClient.QbContractException("run question source is too long")
        val timeLimit = raw.optInt("timeLimitSec", 0)
        if (timeLimit !in QUIZ_MIN_TIME_LIMIT_SEC..QUIZ_MAX_TIME_LIMIT_SEC) {
            throw QbClient.QbContractException("run question time limit is out of range")
        }
        return QuizItem(
            questionId = questionId(runUid, orderNo),
            prompt = prompt,
            options = options,
            answerIndex = answerIndex,
            explanation = boundedText(raw, "explanation", QUIZ_MAX_EXPLANATION_CHARS, runUid, orderNo),
            subject = subject,
            difficulty = difficulty,
            timeLimitSec = timeLimit,
            recommendedTimeSec = timeLimit,
            sourceKind = source,
            answerIndices = answerIndices,
            answerKind = answerKind,
            presentation = QuizPresentation.CHOICE,
            answerKnown = true,
            serverJudged = true,
            hasListen = raw.optBoolean("hasListen", false),
            listenText = boundedText(raw, "listenText", QUIZ_MAX_LISTEN_TEXT_CHARS, runUid, orderNo),
        )
    }

    /**
     * 题包附带的文本字段：JSON null / 缺省读作空串；超过会话上限时截断并告警
     * （解析与听力原文只影响展示，不能因此让整轮无法开始）。
     */
    private fun boundedText(
        raw: JSONObject,
        key: String,
        maxChars: Int,
        runUid: String,
        orderNo: Int,
    ): String {
        if (raw.isNull(key)) return ""
        val text = raw.optString(key, "")
        if (text.length <= maxChars) return text
        Log.w(
            TAG,
            "run pack $key truncated: run=$runUid order=$orderNo " +
                "length=${text.length} max=$maxChars",
        )
        return text.substring(0, maxChars)
    }

    /**
     * 云端朗读题：题干即朗读文本，选项必须为空；发音 / 释义 / 及格分 / 录音上限
     * 全部来自 QB 快照。题项对本地是「可见题目 + 不可判分」：answerKnown = true
     * （题干完整）、serverJudged = false（对错只认评分响应，本地绝不判分），
     * 提交结果只写 [QuizSession.run] 的 submission，不回写题项。
     */
    private fun parseReadAloudItem(
        raw: JSONObject,
        runUid: String,
        orderNo: Int,
        prompt: String,
        optionCount: Int,
    ): QuizItem {
        if (optionCount != 0) {
            throw QbClient.QbContractException("run read-aloud question must not carry options")
        }
        if (raw.optBoolean("hasListen", false)) {
            throw QbClient.QbContractException("run read-aloud question must not carry listen text")
        }
        val subject = raw.optString("subject", "").trim()
        if (subject.length > 32) throw QbClient.QbContractException("run question subject is too long")
        val difficulty = raw.optString("difficulty", "").trim().lowercase(Locale.ROOT)
        if (difficulty !in DIFFICULTIES) {
            throw QbClient.QbContractException("run read-aloud difficulty is missing")
        }
        val source = raw.optString("source", "").trim()
        if (source.length > 32) throw QbClient.QbContractException("run question source is too long")
        val timeLimit = raw.optInt("timeLimitSec", 0)
        if (timeLimit !in QUIZ_MIN_TIME_LIMIT_SEC..QUIZ_MAX_TIME_LIMIT_SEC) {
            throw QbClient.QbContractException("run question time limit is out of range")
        }
        val specJson = raw.optJSONObject("readAloud")
            ?: throw QbClient.QbContractException("run read-aloud question is missing its spec")
        val language = specJson.optString("language", "").trim().lowercase(Locale.ROOT)
        if (language != "en") {
            throw QbClient.QbContractException("run read-aloud language is unsupported")
        }
        // org.json returns the literal "null" for a present JSON null, so a
        // question without a phonetic or meaning must be read via isNull.
        val phonetic = if (specJson.isNull("phonetic")) "" else specJson.optString("phonetic", "")
        if (phonetic.length > QUIZ_MAX_PHONETIC_CHARS) {
            throw QbClient.QbContractException("run read-aloud phonetic is too long")
        }
        val meaning = if (specJson.isNull("meaning")) "" else specJson.optString("meaning", "")
        if (meaning.length > QUIZ_MAX_MEANING_CHARS) {
            throw QbClient.QbContractException("run read-aloud meaning is too long")
        }
        val passScore = specJson.optInt("passScore", 0)
        if (passScore !in QUIZ_MIN_READ_ALOUD_PASS_SCORE..QUIZ_MAX_READ_ALOUD_PASS_SCORE) {
            throw QbClient.QbContractException("run read-aloud pass score is out of range")
        }
        val maxRecordSec = specJson.optInt("maxRecordSec", 0)
        if (maxRecordSec !in QUIZ_MIN_READ_ALOUD_RECORD_SEC..QUIZ_MAX_READ_ALOUD_RECORD_SEC) {
            throw QbClient.QbContractException("run read-aloud record window is out of range")
        }
        if (timeLimit < maxRecordSec + 2) {
            throw QbClient.QbContractException("run read-aloud time limit does not cover the recording")
        }
        if (specJson.optInt("remainingAttempts", -1) < 0) {
            throw QbClient.QbContractException("run read-aloud attempts are missing")
        }
        // Per-word phonetics are copied from the matching dictation question.
        // Absent means the source has none and the page shows the words without
        // hints; it must never reuse the sentence-level phonetic or a placeholder.
        // Present data must be complete and aligned with the words that own
        // letter slots, otherwise every later hint would sit under the wrong word.
        val wordPhonetics = ArrayList<String>()
        if (specJson.has("wordPhonetics") && !specJson.isNull("wordPhonetics")) {
            val array = specJson.opt("wordPhonetics")
            if (array !is JSONArray) {
                throw QbClient.QbContractException(
                    "run read-aloud word phonetics are not an array",
                )
            }
            for (index in 0 until array.length()) {
                val value = array.opt(index)
                if (value !is String) {
                    throw QbClient.QbContractException(
                        "run read-aloud word phonetic is not a string",
                    )
                }
                val text = value.trim()
                if (text.isEmpty() || text.length > QUIZ_MAX_PHONETIC_CHARS) {
                    throw QbClient.QbContractException(
                        "run read-aloud word phonetic is out of range",
                    )
                }
                wordPhonetics += text
            }
            if (wordPhonetics.size != QuizDictationText.letterWordCount(prompt)) {
                throw QbClient.QbContractException(
                    "run read-aloud word phonetics do not match the prompt",
                )
            }
        }
        Log.i(
            TAG,
            "read-aloud item: words=${QuizDictationText.letterWordCount(prompt)} " +
                "wordPhonetics=${wordPhonetics.size} ${wordPhonetics.joinToString(" ")}",
        )
        return QuizItem(
            questionId = questionId(runUid, orderNo),
            prompt = prompt,
            options = emptyList(),
            answerIndex = -1,
            explanation = "",
            subject = subject,
            difficulty = difficulty,
            timeLimitSec = timeLimit,
            recommendedTimeSec = timeLimit,
            sourceKind = source,
            answerIndices = emptyList(),
            answerKind = QuizAnswerKind.READ_ALOUD,
            presentation = QuizPresentation.READ_ALOUD,
            answerKnown = true,
            serverJudged = false,
            hasListen = false,
            readAloud = QuizReadAloudSpec(
                language = "en",
                phonetic = phonetic,
                meaning = meaning,
                passScore = passScore,
                maxRecordSec = maxRecordSec,
                wordPhonetics = wordPhonetics,
            ),
        )
    }

    /**
     * 云端听写题：题包在 `dictation.answerText` 里带正确拼写，题项对本地是
     * 「可见答案 + 本地判分」：prompt = answerText、answerKnown = true、
     * serverJudged = false，与本地题库听写走同一套字母槽 UI 与判分逻辑。
     * answerText 缺失 / 拼写非法一律契约异常——绝不猜答案或退回服务端判分。
     */
    private fun parseDictationItem(raw: JSONObject, runUid: String, orderNo: Int): QuizItem {
        if (!raw.isNull("stem") && raw.optString("stem", "").isNotBlank()) {
            throw QbClient.QbContractException("run dictation must not carry the spelling")
        }
        val optionsArray = raw.optJSONArray("options")
        if (optionsArray != null && optionsArray.length() != 0) {
            throw QbClient.QbContractException("run dictation question must not carry options")
        }
        if (raw.optBoolean("hasListen", false)) {
            throw QbClient.QbContractException("run dictation question must not carry listen text")
        }
        val subject = raw.optString("subject", "").trim()
        if (subject.length > 32) throw QbClient.QbContractException("run question subject is too long")
        val difficulty = raw.optString("difficulty", "").trim().lowercase(Locale.ROOT)
        if (difficulty !in DIFFICULTIES) {
            throw QbClient.QbContractException("run dictation difficulty is missing")
        }
        val source = raw.optString("source", "").trim()
        if (source.length > 32) throw QbClient.QbContractException("run question source is too long")
        val timeLimit = raw.optInt("timeLimitSec", 0)
        if (timeLimit !in QUIZ_MIN_TIME_LIMIT_SEC..QUIZ_MAX_TIME_LIMIT_SEC) {
            throw QbClient.QbContractException("run question time limit is out of range")
        }
        val specJson = raw.optJSONObject("dictation")
            ?: throw QbClient.QbContractException("run dictation question is missing its spec")
        val language = specJson.optString("language", "").trim().lowercase(Locale.ROOT)
        if (language != "en") {
            throw QbClient.QbContractException("run dictation language is unsupported")
        }
        val phonetic = if (specJson.isNull("phonetic")) "" else specJson.optString("phonetic", "")
        if (phonetic.length > QUIZ_MAX_PHONETIC_CHARS) {
            throw QbClient.QbContractException("run dictation phonetic is too long")
        }
        val meaning = if (specJson.isNull("meaning")) "" else specJson.optString("meaning", "")
        if (meaning.isBlank() || meaning.length > QUIZ_MAX_MEANING_CHARS) {
            throw QbClient.QbContractException("run dictation meaning is out of range")
        }
        val answerText = if (specJson.isNull("answerText")) {
            ""
        } else {
            specJson.optString("answerText", "").trim()
        }
        if (!QuizDictationText.isValidPrompt(answerText)) {
            throw QbClient.QbContractException("run dictation answer is missing or invalid")
        }
        // Per-word phonetics are optional on the wire: absent means the source
        // itself has none (local bank / older pack) and the page shows nothing.
        // Present data must be complete and aligned with the words that own
        // letter slots, otherwise every later hint would sit under the wrong
        // word — that is a contract error, never trimmed or padded.
        val wordPhonetics = ArrayList<String>()
        if (specJson.has("wordPhonetics") && !specJson.isNull("wordPhonetics")) {
            val array = specJson.opt("wordPhonetics")
            if (array !is JSONArray) {
                throw QbClient.QbContractException("run dictation word phonetics are not an array")
            }
            for (index in 0 until array.length()) {
                val value = array.opt(index)
                if (value !is String) {
                    throw QbClient.QbContractException("run dictation word phonetic is not a string")
                }
                val text = value.trim()
                if (text.isEmpty() || text.length > QUIZ_MAX_PHONETIC_CHARS) {
                    throw QbClient.QbContractException("run dictation word phonetic is out of range")
                }
                wordPhonetics += text
            }
            if (wordPhonetics.size != QuizDictationText.letterWordCount(answerText)) {
                throw QbClient.QbContractException(
                    "run dictation word phonetics do not match the answer",
                )
            }
        }
        Log.i(
            TAG,
            "dictation item: answerWords=${QuizDictationText.letterWordCount(answerText)} " +
                "wordPhonetics=${wordPhonetics.size} ${wordPhonetics.joinToString(" ")}",
        )
        return QuizItem(
            questionId = questionId(runUid, orderNo),
            prompt = answerText,
            options = emptyList(),
            answerIndex = -1,
            explanation = "",
            subject = subject,
            difficulty = difficulty,
            timeLimitSec = timeLimit,
            recommendedTimeSec = timeLimit,
            sourceKind = source,
            answerIndices = emptyList(),
            answerKind = QuizAnswerKind.DICTATION,
            presentation = QuizPresentation.DICTATION,
            answerKnown = true,
            serverJudged = false,
            hasListen = false,
            dictation = QuizDictationSpec(
                language = "en",
                phonetic = phonetic,
                meaning = meaning,
                wordPhonetics = wordPhonetics,
            ),
        )
    }

    // ------------------------------------------------------------------
    // 内部：身份链
    // ------------------------------------------------------------------

    /**
     * 设备端只接受 DEVICE_MINUTES；旧后端没有 runMode 时按历史字段派生。
     * 果时 / 手动计时轮次明确拒绝，不把两套结算逻辑混在一起。
     */
    private fun runModeOf(run: JSONObject): String {
        val stored = run.optString("runMode", "").trim()
        if (stored == RUN_MODE_DEVICE_MINUTES
            || stored == RUN_MODE_MANUAL_MINUTES
            || stored == RUN_MODE_FRUIT
        ) {
            return stored
        }
        if (run.optBoolean("adult", false) || run.optString("rewardUnit", "") == REWARD_UNIT_FRUIT) {
            return RUN_MODE_FRUIT
        }
        if (run.optBoolean("manualTiming", false)) return RUN_MODE_MANUAL_MINUTES
        return RUN_MODE_DEVICE_MINUTES
    }

    private fun buildRunRequest(
        plan: QuizCloudRoundPlan,
        level: QuizCloudLevel,
        deviceNo: String,
    ): JSONObject {
        val sources = level.sources.map { mapSource(it) }.distinct()
        if (sources.isEmpty()) {
            throw RunRejectedException(
                level.unavailableReason ?: "这个关卡暂时没有可用的题目，请换一关试试",
            )
        }
        val scope = level.runScope
            ?: throw RunRejectedException("题库服务未返回出题范围，请升级题库服务后再试")
        return JSONObject()
            .put("learnerId", plan.memberId)
            .put("deviceNo", deviceNo)
            .put("source", sources[0])
            .put("sources", JSONArray(sources))
            .put("scope", scope)
            .put("questionCount", level.questionCount)
            .put("questionTypes", JSONArray(resolveQuestionTypes(level)))
            // 每关都必须是全新抽题（2026-12-08）：本地执行轮次的结果延迟补报，
            // 若沿用主后端「续答最近未完成轮次」，QB 会冻结旧快照、每次抽到完全相同的题。
            // 注意：持久化供 401 重放的请求体要去掉该标记（见 open），否则重放会开新轮次。
            .put("fresh", true)
    }

    /**
     * 本轮题型由关卡声明决定（2026-12-07 用户口径：朗读与选择类可混排，逐题渲染）：
     * 只接受电视能答的题型，未知 / 空声明显式拒绝，绝不私自挑一种题型开轮。
     */
    private fun resolveQuestionTypes(level: QuizCloudLevel): List<String> {
        val declared = level.questionTypes
            .map { it.trim().uppercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (declared.isEmpty()) {
            throw RunRejectedException(
                level.unavailableReason ?: "这个关卡暂时没有可用的题目，请换一关试试",
            )
        }
        val supported = CHOICE_QUESTION_TYPES + READ_ALOUD_QUESTION_TYPE +
            DICTATION_QUESTION_TYPE
        if (declared.any { it !in supported }) {
            throw RunRejectedException("这个关卡的题型配置不正确，请换一关试试")
        }
        return declared
    }

    /**
     * QB 关卡来源 → 主后端来源编码。QB 用 `BANK` 表示公共题库，主后端只认
     * `PUBLIC`；其余代码两端一致。未知代码原样上交，由主后端显式拒绝。
     */
    private fun mapSource(raw: String): String = when {
        raw.isBlank() -> "PUBLIC"
        raw.equals("BANK", ignoreCase = true) -> "PUBLIC"
        else -> raw.trim().uppercase(Locale.ROOT)
    }

    private fun createRun(request: JSONObject): JSONObject {
        val entry = createDeviceEntry(request.optLong("learnerId", 0L))
        val sessionToken = createSession(entry.ticket)
        Log.i(
            TAG,
            "run request: learner=${request.optLong("learnerId", 0L)} " +
                "device=${request.optString("deviceNo", "-")} " +
                "source=${request.optString("source", "-")} " +
                "sources=${request.optJSONArray("sources")} " +
                "questionCount=${request.optInt("questionCount", 0)} " +
                "questionTypes=${request.optJSONArray("questionTypes")} " +
                "scope=${request.optJSONObject("scope")}",
        )
        val result = requireResult(
            CloudRunHttp.post(
                url = "${QbClient.mainApiBase()}/quiz-unlock/runs",
                token = sessionToken,
                body = request.toString(),
                timeoutMs = RUN_TIMEOUT_MS,
            ),
            "quiz-unlock runs",
        )
        // 取题链路排查：主后端实际给出的轮次 / 来源 / 范围 / 题数。票据只记存在性。
        Log.i(
            TAG,
            "run response: run=${result.optString("runUid", "-")} " +
                "status=${result.optString("status", "-")} " +
                "adult=${result.optBoolean("adult", false)} " +
                "manualTiming=${result.optBoolean("manualTiming", false)} " +
                "source=${result.optString("source", "-")} " +
                "sources=${result.optJSONArray("sources")} " +
                "device=${result.optJSONObject("device")?.optString("deviceNo", "-")} " +
                "planQuestionCount=${result.optJSONObject("plan")?.optInt("questionCount", 0)} " +
                "planGrade=${result.optJSONObject("plan")?.optString("grade", "-")} " +
                "scope=${result.optJSONObject("scope")} " +
                "qbTicket=${if (result.optString("qbTicket", "").isBlank()) "missing" else "ok"}",
        )
        return result
    }

    private data class DeviceEntry(
        val ticket: String,
        val learnerId: Long,
        val familyId: Long,
    )

    private fun createDeviceEntry(learnerId: Long): DeviceEntry {
        val deviceToken = PolicyRuntime.deviceToken()
        if (deviceToken.isBlank()) throw IOException("device credential missing")
        if (learnerId <= 0L) throw QbClient.QbContractException("run request has no learnerId")
        val body = JSONObject().put("learnerId", learnerId).put("service", "quiz")
        val result = requireResult(
            CloudRunHttp.post(
                url = "${QbClient.mainApiBase()}/quiz-unlock/device-entry",
                token = deviceToken,
                body = body.toString(),
                timeoutMs = MAIN_TIMEOUT_MS,
            ),
            "quiz-unlock device-entry",
        )
        val ticket = result.optString("ticket", "").trim()
        if (ticket.isEmpty()) throw QbClient.QbContractException("device entry ticket is empty")
        val entryLearnerId = result.optLong("learnerId", 0L)
        // 成人（大果农）同样允许：主后端 device-entry 只对练字拒绝非孩子，答题走 ADULT 题库。
        val isChild = result.optBoolean("isChild", false)
        if (entryLearnerId != learnerId) {
            throw QbClient.QbContractException("device entry learner mismatch")
        }
        val familyId = result.optLong("familyId", 0L)
        if (familyId <= 0L) throw QbClient.QbContractException("device entry family is missing")
        // 取题链路排查：身份链第一步实际拿到的成员身份。票据只记长度，不记内容。
        Log.i(
            TAG,
            "device entry: requested=$learnerId learner=$entryLearnerId isChild=$isChild " +
                "name=${result.optString("learnerName", "-")} family=$familyId " +
                "ticketLength=${ticket.length}",
        )
        return DeviceEntry(ticket, entryLearnerId, familyId)
    }

    private fun createSession(entryTicket: String): String {
        val body = JSONObject().put("ticket", entryTicket)
        val result = requireResult(
            CloudRunHttp.post(
                url = "${QbClient.mainApiBase()}/quiz-unlock/sessions",
                token = null,
                body = body.toString(),
                timeoutMs = MAIN_TIMEOUT_MS,
            ),
            "quiz-unlock sessions",
        )
        val token = result.optString("token", "").trim()
        if (token.isEmpty()) throw QbClient.QbContractException("quiz session token is empty")
        if (result.optLong("expiresIn", 0L) <= 0L) {
            throw QbClient.QbContractException("quiz session ttl is invalid")
        }
        Log.i(TAG, "quiz session: ttl=${result.optLong("expiresIn", 0L)}s length=${token.length}")
        return token
    }

    /** 主后端 runResponse → 一次性 `qbTicket` → QB `qbr_` 令牌。 */
    private fun credentialFrom(run: JSONObject, runUid: String): Credential {
        val ticket = run.optString("qbTicket", "").trim()
        if (ticket.isEmpty()) throw QbClient.QbContractException("run has no qb ticket")
        if (run.optInt("ticketExpiresIn", 0) <= 0) {
            throw QbClient.QbContractException("run ticket ttl is invalid")
        }
        val body = JSONObject().put("ticket", ticket)
        val result = requireResult(
            CloudRunHttp.post(
                url = "${QbClient.qbBase}/api/v1/auth/sessions",
                token = null,
                body = body.toString(),
                timeoutMs = MAIN_TIMEOUT_MS,
            ),
            "qb auth session",
        )
        val token = result.optString("token", "").trim()
        if (token.isEmpty()) throw QbClient.QbContractException("qb run token is empty")
        val scope = result.optString("scope", "").trim()
        if (scope.isNotEmpty() && scope != "QUIZ_RUN") {
            throw QbClient.QbContractException("qb run token scope is invalid")
        }
        val boundRun = result.optString("runUid", "").trim()
        if (boundRun != runUid) {
            throw QbClient.QbContractException("qb run token belongs to another run")
        }
        val expiresIn = result.optLong("expiresIn", 0L)
        if (expiresIn <= 0L) throw QbClient.QbContractException("qb run token ttl is invalid")
        Log.i(
            TAG,
            "qb auth: run=$runUid scope=${scope.ifEmpty { "QUIZ_RUN" }} " +
                "expiresIn=${expiresIn}s tokenLength=${token.length}",
        )
        return Credential(
            runUid = runUid,
            token = token,
            tokenExpiresAt = System.currentTimeMillis() + expiresIn * 1_000L,
        )
    }

    private fun startRun(credential: Credential, runUid: String): JSONObject {
        val result = requireResult(
            CloudRunHttp.post(
                url = "${QbClient.qbBase}/api/v1/quiz/runs/$runUid/start",
                token = credential.token,
                body = "{}",
                timeoutMs = RUN_TIMEOUT_MS,
            ),
            "qb run start",
        )
        val stateRunUid = result.optString("runUid", "").trim()
        if (stateRunUid != runUid) {
            throw QbClient.QbContractException("qb run start returned another run")
        }
        val status = result.optString("status", "").trim()
        if (status !in QB_RUN_STATUSES) {
            throw QbClient.QbContractException("qb run status is invalid")
        }
        val items = result.optJSONArray("items")
        // 取题链路排查：QB 快照实际返回的题集摘要（序号 / 题型 / 科目 / 难度 / 限时）。
        Log.i(
            TAG,
            "qb start: run=$runUid status=$status " +
                "answered=${result.optInt("answeredCount", 0)} " +
                "items=${items?.length() ?: 0} detail=${describeItems(items)}",
        )
        return result
    }

    /** 题集摘要，最多 10 题；只记元数据，不记选项与答案。 */
    private fun describeItems(items: JSONArray?): String {
        if (items == null) return "missing"
        val head = (0 until minOf(items.length(), 10)).joinToString(",") { index ->
            val raw = items.optJSONObject(index)
            if (raw == null) {
                "#$index=bad"
            } else {
                "#${raw.optInt("orderNo", 0)}/${raw.optString("questionType", "-")}/" +
                    "${raw.optString("subject", "-")}/${raw.optString("difficulty", "-")}/" +
                    "limit=${raw.optInt("timeLimitSec", 0)}s" +
                    if (raw.optBoolean("hasListen", false)) "/listen" else ""
            }
        }
        return if (items.length() > 10) "$head,…+${items.length() - 10}" else head
    }

    // ------------------------------------------------------------------
    // 内部：令牌自动续期
    // ------------------------------------------------------------------

    private fun call(
        session: QuizSession,
        method: String,
        path: String,
        body: JSONObject?,
        timeoutMs: Int,
    ): CallResult {
        var credential = credentialOf(session)
        if (credential.tokenExpiresAt - TOKEN_MARGIN_MS <= System.currentTimeMillis()) {
            credential = reauthorize(session)
        }
        val url = "${QbClient.qbBase}/api/v1/quiz/runs/${credential.runUid}$path"
        val text = body?.toString()
        return try {
            CallResult(
                requireResult(
                    CloudRunHttp.request(method, url, credential.token, text, timeoutMs),
                    "qb run $path",
                ),
                credential,
            )
        } catch (error: QbClient.QbException) {
            if (!isAuthFailure(error)) throw error
            // 令牌过期（30 分钟或 QB 重启）：原样重放本轮创建请求后重试一次。
            Log.w(TAG, "cloud run token rejected; reauthorizing run=${credential.runUid}")
            val fresh = reauthorize(session)
            CallResult(
                requireResult(
                    CloudRunHttp.request(method, url, fresh.token, text, timeoutMs),
                    "qb run $path",
                ),
                fresh,
            )
        }
    }

    /** 朗读评分专用：multipart 上传 + 与 [call] 相同的令牌续期 / 401 重放。 */
    private fun callMultipart(
        session: QuizSession,
        path: String,
        fields: Map<String, String>,
        audio: ByteArray?,
        timeoutMs: Int,
    ): CallResult {
        var credential = credentialOf(session)
        if (credential.tokenExpiresAt - TOKEN_MARGIN_MS <= System.currentTimeMillis()) {
            credential = reauthorize(session)
        }
        val url = "${QbClient.qbBase}/api/v1/quiz/runs/${credential.runUid}$path"
        return try {
            CallResult(
                requireResult(
                    CloudRunHttp.upload(url, credential.token, fields, audio, timeoutMs),
                    "qb run $path",
                ),
                credential,
            )
        } catch (error: QbClient.QbException) {
            if (!isAuthFailure(error)) throw error
            Log.w(TAG, "cloud run token rejected; reauthorizing run=${credential.runUid}")
            val fresh = reauthorize(session)
            CallResult(
                requireResult(
                    CloudRunHttp.upload(url, fresh.token, fields, audio, timeoutMs),
                    "qb run $path",
                ),
                fresh,
            )
        }
    }

    private fun credentialOf(session: QuizSession): Credential {
        val runUid = session.cloudRunUid ?: throw RunExpiredException("cloud run is missing")
        if (!RUN_UID.matches(runUid)) throw RunExpiredException("cloud run id is invalid")
        val token = session.cloudRunToken
        if (token.isNullOrEmpty()) throw RunExpiredException("cloud run token is missing")
        if (session.cloudRunTokenExpiresAt <= 0L) {
            throw RunExpiredException("cloud run token expiry is missing")
        }
        return Credential(runUid, token, session.cloudRunTokenExpiresAt)
    }

    internal fun isAuthFailure(error: QbClient.QbException): Boolean =
        error.httpCode == 401 || error.apiCode == 401

    // ------------------------------------------------------------------
    // 内部：题 id
    // ------------------------------------------------------------------

    /**
     * 电视内部题 id：`qb_<orderNo>_<sha256(runUid:orderNo) 前 16 位>`。
     * 前缀固定 `qb_`（语音层据此识别云端题），并满足会话校验的题 id 规则。
     */
    fun questionId(runUid: String, orderNo: Int): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$runUid:$orderNo".toByteArray(Charsets.UTF_8))
        val hex = digest.take(8).joinToString("") { "%02x".format(it) }
        return "qb_${orderNo}_$hex"
    }

    fun orderNoOf(questionId: String): Int? =
        RUN_QUESTION_ID.matchEntire(questionId)?.groupValues?.get(1)?.toIntOrNull()

    private val QB_RUN_STATUSES = setOf("IN_PROGRESS", "FINISHED", "SETTLED")
    /** result-report 返回的轮次状态（部分回传时可能仍在进行中）。 */
    private val QB_RESULT_STATUSES = QB_RUN_STATUSES

    private fun Int?.orZero(): Int = this ?: 0
}

/** 主后端返回体 `ApiResponse` 的 `result`；缺失即契约失败。 */
private fun requireResult(json: JSONObject, label: String): JSONObject =
    json.optJSONObject("result")
        ?: throw QbClient.QbContractException("$label response missing result")

/**
 * 主后端把 `java.util.Date` 序列化成 ISO-8601 字符串（`write-dates-as-timestamps: false`），
 * 但旧接口 / QB 有的字段是毫秒数，两种都接受；解析不了显式返回 0 由调用方拒绝。
 */
private fun parseTimestamp(raw: Any?): Long = when (raw) {
    is Number -> raw.toLong()
    is String -> {
        val text = raw.trim()
        if (text.isEmpty()) {
            0L
        } else {
            runCatching {
                java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli()
            }.getOrElse {
                runCatching { java.time.Instant.parse(text).toEpochMilli() }.getOrDefault(0L)
            }
        }
    }
    else -> 0L
}

/**
 * 主后端 / QB 的裸 HTTP。业务拒绝（HTTP 200 + 非 200 code）与 HTTP 错误都抛
 * [QbClient.QbException]，`message` 原样保留供 UI 展示。
 */
private object CloudRunHttp {
    fun post(
        url: String,
        token: String?,
        body: String,
        timeoutMs: Int,
    ): JSONObject = request("POST", url, token, body, timeoutMs)

    fun request(
        method: String,
        url: String,
        token: String?,
        body: String?,
        timeoutMs: Int,
    ): JSONObject = QbClient.requestRaw(method, url, token, body, timeoutMs)

    fun upload(
        url: String,
        token: String,
        fields: Map<String, String>,
        audio: ByteArray?,
        timeoutMs: Int,
    ): JSONObject = QbClient.requestMultipart(
        url = url,
        token = token,
        fields = fields,
        audio = audio,
        audioFileName = READ_ALOUD_AUDIO_FILE,
        readTimeoutMs = timeoutMs,
    )
}

/** 评分上传的文件名（QB 只校验音频内容与大小，文件名仅作标识）。 */
private const val READ_ALOUD_AUDIO_FILE = "answer.wav"