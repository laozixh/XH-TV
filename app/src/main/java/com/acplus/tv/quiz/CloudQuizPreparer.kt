package com.acplus.tv.quiz

import com.planyourtv.quiz.*
import android.util.Log
import com.planyourtv.policy.PolicyFlowTrace
import com.planyourtv.policy.PolicyRuntime
import com.planyourtv.policy.quiz.QuizConfig
import com.planyourtv.policy.quiz.QuizItem
import com.planyourtv.policy.quiz.QuizSession
import com.planyourtv.policy.quiz.QuizSessionStatus
import com.planyourtv.policy.quiz.QuizVisual
import com.planyourtv.quiz.QuizQuestionCache
import com.planyourtv.quiz.QuizTtsCache
import com.planyourtv.quiz.QuizVisualAssetStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONObject

/**
 * Prepares one cloud round on the unified QB run lifecycle.
 *
 * 2026-12-08 用户口径：云端题库只作为本地执行的数据源。开轮后立即取 QB
 * `pack`（题目 + 答案 + 解析 + 听力原文），READY 会话的题项因此**带答案**；
 * 判分、加练、结算全部复用本地题库同一套引擎，取包之后断网不影响答题与计时。
 * 网络只剩开轮取包、轮内加练取包与事后结果回传。A bound TV always goes
 * through here; an unbound TV keeps the local QR flow and never touches the
 * network.
 *
 * Reuse rule: if the existing READY unified session belongs to the same
 * unexpired run and the same QCD revision / day profile / level, it is
 * returned as-is. Everything else is dropped before opening a new round; a
 * legacy (pre-run) cloud READY session is discarded explicitly, never
 * consumed as a fallback.
 */
object CloudQuizPreparer {
    private const val TAG = "CloudQuizPreparer"
    private const val VISUAL_DOWNLOAD_CONCURRENCY = 4
    private const val QB_STATUS_IN_PROGRESS = "IN_PROGRESS"
    /** `cloudAutoExtraPrompt` 里本地执行轮次的加练可用标记（服务端对此类轮次恒为 null）。 */
    internal const val CAN_CONTINUE_FIELD = "canContinue"
    private val prepareMutex = Mutex()

    sealed interface Outcome {
        data object Ready : Outcome
        /** [message] is safe to show verbatim; never contains server internals. */
        data class Unavailable(val message: String) : Outcome
    }

    /**
     * Fetches one round from the cloud bank for [levelId] (a QCD `cloud:<id>`).
     * The active QCD supplies the rules and the reward profile; the QB level id
     * provides the question scope. There is deliberately no fallback to the
     * local document or the legacy device config.
     */
    suspend fun prepare(
        levelId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Outcome {
        PolicyFlowTrace.event("quiz.prepare.begin")
        val outcome = prepareMutex.withLock {
            withContext(Dispatchers.IO) {
                prepareLocked(levelId, nowMs)
            }
        }
        PolicyFlowTrace.event(
            "quiz.prepare.result",
            "result" to when (outcome) {
                CloudQuizPreparer.Outcome.Ready -> "READY"
                is CloudQuizPreparer.Outcome.Unavailable -> "UNAVAILABLE"
            },
        )
        return outcome
    }

    /**
     * Drops every cloud trace on this TV. Used when the family binding changes
     * or disappears. Only cloud scopes and a cloud session are touched: a local
     * bank (and a local round in progress) must survive binding changes.
     */
    fun discardCloudState() {
        val session = QuizSessionStore.loadSession()
        val cloudSession = session?.takeIf { it.source == QbClient.CLOUD_SESSION_SOURCE }
        // Legacy pre-unified cloud pools (`cloud:*` banks) are never read again.
        QuizQuestionCache.clearCloudScopes()
        if (cloudSession != null) {
            // Stop the current cloud utterance before its round disappears.
            QuizSpeechPlayer.stop()
            QuizSessionStore.clearSession()
        }
        QuizVisualAssetStore.clearNamespace(QuizVisualAssetStore.QB_FIGURE_ASSET_ID)
        // Cloud audio is derived from the cloud attempt; a local bank never
        // writes here, so clearing it cannot affect local speech.
        QuizTtsCache.clear()
        // Release reservations left by a removed cloud attempt, but keep the
        // active local round's rows reserved.
        QuizQuestionCache.releaseOrphans(QuizSessionStore.loadSession()?.id)
        QbClient.invalidateSession()
        QuizRuntime.refresh()
    }

    private suspend fun prepareLocked(levelId: String, nowMs: Long): Outcome {
        val cloud = PolicyRuntime.state.value
        if (!cloud.bound || cloud.deviceNo.isBlank()) {
            return Outcome.Unavailable("这台电视还没有绑定到家庭，请先在 App 里绑定")
        }

        // The active cloud QCD is the only rule source once bound. A missing or
        // unsupported document is an explicit refusal, never a local fallback.
        val plan = when (val planned = QuizCloudRoundPlanner.plan(nowMs)) {
            is QuizCloudPlanResult.Ready -> planned.plan
            is QuizCloudPlanResult.Rejected -> {
                Log.w(TAG, "cloud quiz plan rejected: ${planned.code}")
                // Prefer the most recent sync's human reason (e.g. the backend's
                // capability message); the generic copy only covers no-detail cases.
                val last = QuizConfigDocumentSync.status.value
                val detail = last.lastErrorMessage
                    ?.takeIf { last.state != QuizConfigDocumentSync.STATE_BOUND_SYNCED }
                return Outcome.Unavailable(detail ?: cloudPlanMessage(planned.code))
            }
        }
        if (plan.checkinBlocked) {
            return Outcome.Unavailable(
                plan.checkinMessage ?: "今天的打卡任务还没有完成，先完成打卡再来答题吧",
            )
        }
        val selected = plan.levels.firstOrNull { it.id == levelId }
            ?: return Outcome.Unavailable("这个关卡已经更新，请返回重新选择")
        if (selected.available <= 0) {
            return Outcome.Unavailable(
                selected.unavailableReason ?: "这个关卡暂时没有可用的题目，请换一关试试",
            )
        }

        // 取题链路排查：这一轮据以开题的云端计划（成人题库无 QCD，document 为 null）。
        val document = plan.document
        Log.i(
            TAG,
            "cloud round plan: adult=${plan.adult} member=${plan.memberId} " +
                "device=${cloud.deviceNo} level=${selected.id} qbLevel=${selected.qbLevelId} " +
                "sources=${selected.sources} types=${selected.questionTypes} " +
                "scope=${selected.runScope} count=${selected.questionCount} " +
                "revision=${document?.revision ?: "-"} dayType=${plan.dayType ?: "-"} " +
                "profile=${plan.profile != null}",
        )
        val roundConfig = plan.config.copy(pullCount = selected.questionCount)

        var session = QuizRuntime.refresh().session
        // Pre-unified READY / RUNNING cloud rounds (attempt-cache pool / outbox)
        // can no longer be resumed: the legacy QB attempt endpoints are gone.
        // Discard them explicitly — including RUNNING ones — instead of stranding
        // the TV on a dead round. A SETTLING round falls through to the normal
        // "not finished" refusal and keeps settling, never dropped.
        if (session != null && session.source == QbClient.CLOUD_SESSION_SOURCE &&
            session.cloudRunUid == null &&
            (session.status == QuizSessionStatus.READY ||
                session.status == QuizSessionStatus.RUNNING)
        ) {
            Log.i(
                TAG,
                "discarding pre-unified cloud session: id=${session.id} status=${session.status}",
            )
            QuizQuestionCache.clearCloudScopes()
            QuizSpeechPlayer.stop()
            QuizSessionStore.clearSession()
            session = null
        }
        if (session != null && session.status != QuizSessionStatus.READY) {
            return Outcome.Unavailable("本轮答题还没有结束，请先完成或在电视上结束它")
        }
        if (session != null && isReusable(session, plan, selected, roundConfig, nowMs)) {
            PolicyFlowTrace.event(
                "quiz.prepare.reuse",
                "run" to (session.cloudRunUid ?: ""),
                "questions" to session.items.size,
                "expiresIn" to ((session.expiresAt - nowMs) / 1_000L),
            )
            return Outcome.Ready
        }
        // Anything left over is a stale local READY session: drop it explicitly
        // and keep the local bank untouched.
        if (session != null) {
            Log.i(
                TAG,
                "dropping non-reusable READY session: id=${session.id} " +
                    "source=${session.source} run=${session.cloudRunUid}",
            )
            QuizSessionStore.clearSession()
        }

        val opened = try {
            CloudRunClient.open(plan, selected, cloud.deviceNo)
        } catch (error: CloudRunClient.RunRejectedException) {
            Log.w(TAG, "cloud run rejected: ${error.userMessage}")
            return Outcome.Unavailable(error.userMessage)
        } catch (error: CloudRunClient.RunExpiredException) {
            Log.w(TAG, "cloud run is no longer resumable", error)
            return Outcome.Unavailable("上一轮答题已经过期，请重新开始")
        } catch (error: QbClient.QbException) {
            Log.w(TAG, "cloud run open refused: ${error.message}")
            return Outcome.Unavailable(error.businessMessage ?: "题目获取失败，请稍后重试")
        } catch (error: IOException) {
            // Protocol or transport failure: details stay in the log, never on screen.
            Log.w(TAG, "cloud run open failed", error)
            return Outcome.Unavailable("题目获取失败，请检查网络后重试")
        }

        val qbStatus = opened.state.optString("status", "").trim()
        if (qbStatus != QB_STATUS_IN_PROGRESS) {
            // 本地执行模型下结束与结算都在设备本地完成，服务端没有可补的 finish：
            // 已结束的旧轮次只提示重新选关，绝不重新打开。
            return Outcome.Unavailable("上一轮答题已经结束，请重新选择关卡开始")
        }

        // One answer-bearing snapshot: after this call the round is fully local.
        val packed = try {
            CloudRunClient.pack(opened)
        } catch (error: CloudRunClient.RunExpiredException) {
            Log.w(TAG, "cloud run expired while fetching pack", error)
            return Outcome.Unavailable("上一轮答题已经过期，请重新开始")
        } catch (error: QbClient.QbException) {
            Log.w(TAG, "cloud run pack refused: ${error.message}")
            return Outcome.Unavailable(error.businessMessage ?: "题目获取失败，请稍后重试")
        } catch (error: IOException) {
            Log.w(TAG, "cloud run pack failed", error)
            return Outcome.Unavailable("题目获取失败，请检查网络后重试")
        }

        val runItems = try {
            CloudRunClient.parsePackItems(
                packed.result,
                opened.runUid,
                1,
                showPinyin = roundConfig.showPinyin,
            )
        } catch (error: QbClient.QbContractException) {
            Log.e(TAG, "cloud run pack contract is invalid", error)
            return Outcome.Unavailable("题目格式异常，请稍后重试")
        } catch (error: IOException) {
            Log.w(TAG, "cloud run pack parsing failed", error)
            return Outcome.Unavailable("题目获取失败，请检查网络后重试")
        }

        // Figures are prefetched before the session is written. A failed picture
        // fails the whole round explicitly: a "如图" question without its figure
        // must never reach the child.
        val items = when (val result = attachVisuals(runItems)) {
            is VisualAttachResult.Ready -> result.items
            is VisualAttachResult.Failed -> {
                Log.w(TAG, "question figure failed: ${result.reason}")
                PolicyFlowTrace.event("quiz.prepare.visual_failed", "reason" to result.reason)
                return Outcome.Unavailable("题目图片下载失败，请检查网络后重试")
            }
        }

        // The pack keeps the QB snapshot's answer window and type; the TV judges
        // locally with the same engine as the local bank and must not re-time it.
        // 结算画像用包内冻结的奖励参数（与主后端逐位一致），不是 QCD 的默认
        // plan.profile——自动加练可能把计划改写过，QCD 画像未必等于本轮冻结值。
        // 成人题库没有 QCD：文档版本 / ETag / 日类型按空值冻结，reuse 判定同口径。
        val rewardProfile = runItems.rewardProfile()
        val prepared = QuizSession(
            id = unifiedSessionId(opened.runUid),
            source = QbClient.CLOUD_SESSION_SOURCE,
            createdAt = nowMs,
            updatedAt = nowMs,
            expiresAt = opened.runExpiresAt,
            status = QuizSessionStatus.READY,
            config = roundConfig.copy(pullCount = items.size),
            docRevision = document?.revision ?: 0L,
            docEtag = document?.etag.orEmpty(),
            levelsEtag = document?.levelsEtag.orEmpty(),
            dayType = plan.dayType?.name.orEmpty(),
            rewardProfile = rewardProfile,
            cloudMemberId = plan.memberId,
            qbLearnerId = plan.qbLearnerId,
            preparedLevelId = selected.id,
            cloudRunUid = opened.runUid,
            cloudRunToken = packed.credential.token,
            cloudRunTokenExpiresAt = packed.credential.tokenExpiresAt,
            cloudRunRequest = opened.requestJson,
            cloudAutoExtraPrompt = JSONObject().put(
                CAN_CONTINUE_FIELD,
                runItems.canContinueExtra(),
            ),
            items = items,
        )
        Log.i(
            TAG,
            "cloud session frozen: adult=${plan.adult} session=${prepared.id} " +
                "run=${opened.runUid} level=${selected.id} questions=${items.size} " +
                "revision=${prepared.docRevision} dayType=${prepared.dayType} " +
                "profile=${prepared.rewardProfile != null} " +
                "expiresIn=${(opened.runExpiresAt - nowMs) / 1_000L}s",
        )
        if (!QuizSessionStore.saveSession(prepared)) {
            return Outcome.Unavailable("题目保存失败，请重试")
        }
        runCatching {
            QuizVisualAssetStore.prune(QuizVisualAssetStore.protectedShas(items))
        }.onFailure { Log.w(TAG, "question figure cache cleanup failed", it) }
        QuizRuntime.refresh()
        PolicyFlowTrace.event(
            "quiz.prepare.fetched",
            "run" to opened.runUid,
            "level" to selected.id,
            "questions" to items.size,
            "revision" to (document?.revision ?: 0L),
        )
        Log.i(
            TAG,
            "cloud round prepared: run=${opened.runUid} level=${selected.id} " +
                "questions=${items.size} revision=${document?.revision ?: 0L} " +
                "adult=${plan.adult}",
        )
        return Outcome.Ready
    }

    /**
     * A READY unified session is reusable only when it still describes this run
     * and this round: same unexpired run, same frozen member/level/document/day
     * profile, answer-bearing items, and every figure still on disk.
     */
    private fun isReusable(
        session: QuizSession,
        plan: QuizCloudRoundPlan,
        selected: QuizCloudLevel,
        roundConfig: QuizConfig,
        nowMs: Long,
    ): Boolean {
        val document = plan.document
        return session.status == QuizSessionStatus.READY &&
            session.source == QbClient.CLOUD_SESSION_SOURCE &&
            session.cloudRunUid != null &&
            session.expiresAt > nowMs &&
            session.cloudMemberId == plan.memberId &&
            session.qbLearnerId == plan.qbLearnerId &&
            session.preparedLevelId == selected.id &&
            session.docRevision == (document?.revision ?: 0L) &&
            session.docEtag == document?.etag.orEmpty() &&
            session.levelsEtag == document?.levelsEtag.orEmpty() &&
            session.dayType == plan.dayType?.name.orEmpty() &&
            // 结算画像来自取包时冻结的轮次参数，只要还在就沿用；QCD 画像可能
            // 因自动加练等改写而与轮次冻结值不同，不能拿它做相等比较。
            session.rewardProfile != null &&
            session.config.copy(pullCount = roundConfig.pullCount) == roundConfig &&
            session.items.isNotEmpty() &&
            session.items.all { it.answerKnown } &&
            QuizVisualAssetStore.hasAllAssets(session.items)
    }

    /** 电视内部会话 id：`sess_` + runUid 的哈希，满足会话校验且不泄露轮次原文。 */
    private fun unifiedSessionId(runUid: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(runUid.toByteArray(Charsets.UTF_8))
        return QbClient.SESSION_ID_PREFIX + digest.take(16).joinToString("") { "%02x".format(it) }
    }

    /** 给题项预下载图片；[answer] 为空表示题项没有配图。 */
    internal sealed interface VisualAttachResult {
        data class Ready(val items: List<QuizItem>) : VisualAttachResult
        data class Failed(val reason: String) : VisualAttachResult
    }

    internal suspend fun attachVisuals(
        runItems: CloudRunClient.RunItems,
    ): VisualAttachResult {
        if (runItems.imageUrls.isEmpty()) return VisualAttachResult.Ready(runItems.items)
        val semaphore = Semaphore(VISUAL_DOWNLOAD_CONCURRENCY)
        val outcomes = coroutineScope {
            runItems.items.map { item ->
                async {
                    val url = runItems.imageUrls[item.questionId]
                        ?: return@async Result.success(item)
                    semaphore.withPermit { downloadVisual(item, url) }
                }
            }.awaitAll()
        }
        val failure = outcomes.firstOrNull { it.isFailure }?.exceptionOrNull()
        if (failure != null) {
            // Never put a URL or a signature into the log or the trace.
            return VisualAttachResult.Failed(failure.javaClass.simpleName)
        }
        return VisualAttachResult.Ready(outcomes.mapNotNull { it.getOrNull() })
    }

    /**
     * [attachVisuals] 的同步版本：供已经在 `Dispatchers.Default` 里的答题引擎
     * （加练追加题）直接调用，不能依赖 runBlocking。
     */
    internal fun attachVisualsNow(runItems: CloudRunClient.RunItems): VisualAttachResult {
        if (runItems.imageUrls.isEmpty()) return VisualAttachResult.Ready(runItems.items)
        val items = ArrayList<QuizItem>(runItems.items.size)
        for (item in runItems.items) {
            val url = runItems.imageUrls[item.questionId]
            if (url == null) {
                items += item
                continue
            }
            val outcome = downloadVisual(item, url).getOrElse { failure ->
                return VisualAttachResult.Failed(failure.javaClass.simpleName)
            }
            items += outcome
        }
        return VisualAttachResult.Ready(items)
    }

    private fun downloadVisual(item: QuizItem, url: String): Result<QuizItem> = try {
        QuizVisualAssetStore.fetchImage(QuizVisualAssetStore.QB_FIGURE_ASSET_ID, url)
            .map { stored -> item.copy(visual = QuizVisual(rich = stored.visual)) }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.failure(error)
    }
}

/**
 * Human copy for a rejected cloud plan. The code itself stays internal; screens
 * show this text and never the raw code.
 */
fun cloudPlanMessage(code: String): String = when (code) {
    QuizCloudRoundPlanner.NO_ACTIVE_DOCUMENT,
    QuizCloudRoundPlanner.CLOUD_ENVELOPE_MISSING,
    -> "答题设置还没有同步到电视，请连接网络稍等一会儿"

    QuizCloudRoundPlanner.DISABLED -> "家长还没有开启答题闯关"

    QuizCloudRoundPlanner.QUESTION_COUNT_UNSUPPORTED ->
        "答题题目数量超出电视支持范围，请让家长调整"

    QuizCloudRoundPlanner.LEVEL_STATUS_MISSING,
    QuizCloudRoundPlanner.LEVEL_ORIGIN_INVALID,
    -> "关卡信息还没有同步完成，请稍后重试"

    QuizCloudRoundPlanner.MEMBER_UNKNOWN -> "答题设置缺少孩子信息，请家长先在 App 里选择孩子"

    QuizCloudRoundPlanner.MEMBER_SWITCH_PENDING ->
        "正在切换孩子的答题题库，请稍等几秒再试"

    else -> "答题设置暂时不可用，请让家长在 App 里重新保存一次"
}
