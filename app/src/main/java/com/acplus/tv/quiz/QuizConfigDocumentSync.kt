package com.acplus.tv.quiz

import com.planyourtv.quiz.*
import com.planyourtv.log.TvLog
import com.planyourtv.policy.PolicyRuntime
import com.planyourtv.policy.activeMemberIsAdult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * 绑定态的 QCD 云端同步（Phase 2 只读）。
 *
 * 流程：QB 选中孩子 → 主后端 `quiz-rules`（规则）→ QB `deviceLevels`（关卡）→ 组装 + 校验
 * → 原子写 `quiz.doc.cloud.<learnerId>` 与 `quiz.doc.active` → `QuizRuntime.refresh()`。
 *
 * 失败时**永远保留当前 activeDoc**：网络失败不把来源从 CLOUD 换成 LOCAL，也不静默用本机
 * 文档顶替；状态只写状态码，细节进日志。规则与关卡可能独立变化：主后端 ETag 只覆盖规则，
 * 关卡由 QB 的 `levelsEtag` 标识，二者分开比较。
 */
object QuizConfigDocumentSync {
    private const val TAG = "QuizDocSync"

    const val STATE_UNBOUND = "UNBOUND"
    const val STATE_BOUND_SYNCED = "BOUND_SYNCED"
    const val STATE_BOUND_OFFLINE = "BOUND_OFFLINE"
    const val STATE_BOUND_PENDING_LOCAL = "BOUND_PENDING_LOCAL"
    const val STATE_BOUND_CONFLICT = "BOUND_CONFLICT"
    const val STATE_BOUND_OFFLINE_PENDING = "BOUND_OFFLINE_PENDING"
    const val STATE_BOUND_NO_LEARNER = "BOUND_NO_LEARNER"
    const val STATE_CREDENTIAL_INVALID = "BOUND_CREDENTIAL_INVALID"
    const val STATE_INVALID_DOCUMENT = "INVALID_DOCUMENT"
    const val STATE_UNSUPPORTED = "UNSUPPORTED"
    const val STATE_REVISION_REUSE = "REVISION_REUSE"
    const val STATE_STORAGE = "STORAGE"

    private const val THROTTLE_MS = 15_000L
    private val RETRY_DELAYS_MS = longArrayOf(
        2_000L,
        5_000L,
        15_000L,
        60_000L,
        5 * 60_000L,
        10 * 60_000L,
    )
    // Right after a binding the backend can take a moment to expose the QB learner for the
    // new active member. Poll briefly and quickly instead of treating that gap as "no child".
    private val LEARNER_RETRY_DELAYS_MS = longArrayOf(
        500L,
        1_000L,
        1_500L,
        2_000L,
        3_000L,
        3_000L,
        5_000L,
        5_000L,
        5_000L,
        5_000L,
        10_000L,
        10_000L,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private val lock = Any()

    private var retryJob: Job? = null
    private var retryAttempt = 0
    private var lastRequestAt = 0L
    private var learnerWait = false
    private var learnerAttempt = 0
    private var learnerWaitMemberId: Long? = null
    @Volatile
    private var learnerRetryPending = false

    private val _status = MutableStateFlow(QuizDocSyncStatus(state = STATE_UNBOUND))
    val status: StateFlow<QuizDocSyncStatus> = _status.asStateFlow()

    /**
     * True while [syncNow] is fetching. The quiz UI shows "syncing" rather than mistaking the
     * cleared active document for an empty bank, which on the first binding used to look like
     * "a parent has not configured the quiz yet" until the cold sync finished.
     */
    @Volatile
    var syncing: Boolean = false
        private set

    /**
     * 节流刷新：启动/周期配置/MQTT 都会调用；15 秒内重复调用被丢弃。
     * 未绑定直接返回，不产生任何网络请求。
     */
    fun requestSync(force: Boolean = false) {
        val cloud = PolicyRuntime.state.value
        if (!cloud.bound || cloud.deviceNo.isBlank()) {
            ensureCacheSchema(bound = false)
            _status.value = QuizDocSyncStatus(state = STATE_UNBOUND)
            return
        }
        TvLog.i(
            TAG,
            "requestSync force=$force member=${cloud.cloudActiveMemberId} syncing=$syncing",
        )
        // The epoch reset must finish before the first network sync after an upgrade;
        // otherwise an envelope written by the old cache contract could be activated.
        if (!ensureCacheSchema(bound = true)) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (!force && now - lastRequestAt < THROTTLE_MS) return
            lastRequestAt = now
        }
        scope.launch { syncNow() }
    }

    /** 启动/回到 CLOUD 模式：重置退避并强制对齐一次。 */
    fun resume() {
        synchronized(lock) {
            retryAttempt = 0
            resetLearnerWaitLocked()
            cancelRetryLocked()
        }
        requestSync(force = true)
    }

    /**
     * 新绑定：先丢弃上一个家庭的云端缓存与 active。本机 QCD 保留。
     * 不在这一步发起同步——绑定交接（设备信息/规则上报）完成后再由调用方触发。
     */
    fun onBindingConfirmed() {
        synchronized(lock) {
            retryAttempt = 0
            resetLearnerWaitLocked()
            cancelRetryLocked()
            lastRequestAt = 0L
        }
        syncing = false
        QuizConfigDocumentStore.clearSyncStates()
        QuizConfigDocumentStore.clearActiveDocument()
        QuizConfigDocumentStore.clearCloudDocuments()
        _status.value = QuizDocSyncStatus(state = STATE_BOUND_PENDING_LOCAL)
        TvLog.i(TAG, "onBindingConfirmed cleared active document")
    }

    /** 解绑：清除云端缓存与 active，恢复本机文档执行；本机 QCD 原样保留。 */
    fun onUnbound() {
        synchronized(lock) {
            retryAttempt = 0
            resetLearnerWaitLocked()
            cancelRetryLocked()
            lastRequestAt = 0L
        }
        syncing = false
        QuizConfigDocumentStore.clearSyncStates()
        QuizConfigDocumentStore.clearActiveDocument()
        QuizConfigDocumentStore.clearCloudDocuments()
        _status.value = QuizDocSyncStatus(state = STATE_UNBOUND)
        TvLog.i(TAG, "onUnbound cleared active document")
    }

    /** 单次同步。并发调用串行化；不抛异常，失败通过 [QuizDocSyncStatus] 返回。 */
    suspend fun syncNow(): QuizDocSyncStatus {
        val queuedAtNs = System.nanoTime()
        return syncMutex.withLock {
            val cloud = PolicyRuntime.state.value
            if (!cloud.bound || cloud.deviceNo.isBlank()) {
                ensureCacheSchema(bound = false)
                return@withLock publish(QuizDocSyncStatus(state = STATE_UNBOUND))
            }
            // 大果农没有 QB 孩子档案（QB 的 deviceLearners 只列小果农），这是永久状态，
            // 不是新绑定后的短暂空档。必须在这里直接结束：若落入 learner 重试窗口，每次
            // 配置轮询都会重新武装重试，答题入口会长期停在「正在同步云端题库」。
            // 上一个孩子的 active 文档原样保留，切回孩子后随正常同步立即恢复。
            if (cloud.activeMemberIsAdult()) {
                synchronized(lock) { cancelRetryLocked() }
                // 成人不读 QCD，同步态必须显式收尾：否则残留的 syncing=true（上一次
                // 孩子同步未走完 finally）会让答题入口一直显示「正在同步云端题库」。
                syncing = false
                TvLog.i(TAG, "skip cloud sync: active member is an adult (adult fun bank)")
                val status = fail(STATE_BOUND_NO_LEARNER, "ADULT_MEMBER", null)
                // 与正常同步收尾一致：状态变化后重算答题入口，让页面立刻显示成人提示。
                QuizRuntime.refresh()
                return@withLock status
            }
            val waitedMs = (System.nanoTime() - queuedAtNs) / 1_000_000L
            val startedNs = System.nanoTime()
            TvLog.i(
                TAG,
                "sync begin wait=${waitedMs}ms member=${cloud.cloudActiveMemberId}",
            )
            syncing = true
            // Make the route panel and the quiz page show progress immediately: the active
            // document was just cleared, so levels are temporarily absent.
            QuizRuntime.refresh()
            var result: QuizDocSyncStatus? = null
            try {
                result = syncNowLocked()
            } finally {
                // Keep "syncing" through the short learner-readiness backoff; otherwise the UI
                // falls back to "a parent has not configured the quiz" between attempts.
                syncing = learnerRetryPending
                QuizRuntime.refresh()
                TvLog.i(
                    TAG,
                    "sync end state=${result?.state ?: "THREW"} " +
                        "error=${result?.lastError} " +
                        "elapsed=${(System.nanoTime() - startedNs) / 1_000_000L}ms",
                )
            }
            result ?: _status.value
        }
    }

    private suspend fun syncNowLocked(): QuizDocSyncStatus {
        val cloud = PolicyRuntime.state.value
        if (!cloud.bound || cloud.deviceNo.isBlank()) {
            ensureCacheSchema(bound = false)
            return publish(QuizDocSyncStatus(state = STATE_UNBOUND))
        }
        if (!ensureCacheSchema(bound = true)) return _status.value

        // 跟随家长端当前用户（device_list.active_member_id）：用户切换后必须重新解析 QB 孩子，
        // 否则 QB 上次的选择会继续生效，把上一个孩子的题库下发给新用户。
        val activeMemberId = cloud.cloudActiveMemberId
        var stageNs = System.nanoTime()
        val selection = CloudLevelsClient.resolveForMember(activeMemberId)
                TvLog.i(
            TAG,
            "stage learners member=$activeMemberId result=${selection.javaClass.simpleName} " +
                "detail=${(selection as? CloudLevelsResult.Rejected)?.message ?: "-"} " +
                "elapsed=${(System.nanoTime() - stageNs) / 1_000_000L}ms",
        )
        val selected = when (selection) {
            is CloudLevelsResult.Ok -> selection.bundle
            is CloudLevelsResult.Unauthorized -> return fail(
                STATE_CREDENTIAL_INVALID,
                "QB_AUTH",
                null,
            )
            is CloudLevelsResult.Retryable -> return offline("QB_LEARNERS", null)
            is CloudLevelsResult.Rejected -> return waitForLearner(activeMemberId, selection.message)
            is CloudLevelsResult.Invalid -> return fail(
                STATE_INVALID_DOCUMENT,
                "QB_LEARNER_INVALID",
                null,
            )
        }
        val memberId = selected.memberId
            ?: return fail(STATE_BOUND_NO_LEARNER, "MEMBER_ID_MISSING", selected.learnerId)
        val learnerId = selected.learnerId
        val previous = QuizConfigDocumentStore.cloudDocument(learnerId)

        val conditionalEtag = previous?.takeIf { it.rulesPart != null }?.rulesHttpEtag
        stageNs = System.nanoTime()
        val rulesResult = CloudQuizRulesClient.fetch(memberId, conditionalEtag)
                TvLog.i(
            TAG,
            "stage rules member=$memberId conditional=${conditionalEtag != null} " +
                "result=${rulesResult.javaClass.simpleName} " +
                "elapsed=${(System.nanoTime() - stageNs) / 1_000_000L}ms",
        )
        val rulesJson: JSONObject
        var rulesHttpEtag: String? = null
        when (rulesResult) {
            is CloudRulesResult.Ok -> {
                rulesJson = rulesResult.response.document
                rulesHttpEtag = rulesResult.response.etag
            }
            is CloudRulesResult.NotModified -> {
                // 只有确实带着旧规则发出条件请求时才可能收到 304。
                val cached = previous?.rulesPart
                    ?: return fail(STATE_INVALID_DOCUMENT, "RULES_CACHE_MISSING", learnerId)
                rulesJson = cached
                rulesHttpEtag = rulesResult.etag ?: previous.rulesHttpEtag
            }
            is CloudRulesResult.Unauthorized -> return fail(
                STATE_CREDENTIAL_INVALID,
                "RULES_AUTH",
                learnerId,
            )
            is CloudRulesResult.Retryable -> return offline("RULES", learnerId)
            is CloudRulesResult.Rejected -> {
                // A 422 is the capability gate refusing this document. The old active
                // document must stop executing: it is exactly what the backend rejected.
                if (rulesResult.apiCode == 422) {
                    clearActiveForRejection()
                }
                return fail(
                    if (rulesResult.apiCode == 422) STATE_UNSUPPORTED else STATE_INVALID_DOCUMENT,
                    rulesResult.reason ?: "RULES_REJECTED",
                    learnerId,
                    message = rulesResult.message,
                    field = rulesResult.field,
                    requested = rulesResult.requested,
                    max = rulesResult.max,
                )
            }
            is CloudRulesResult.Invalid -> return fail(
                STATE_INVALID_DOCUMENT,
                "RULES_INVALID",
                learnerId,
            )
        }

        stageNs = System.nanoTime()
        val levelsResult = CloudLevelsClient.fetch(learnerId)
                TvLog.i(
            TAG,
            "stage levels learner=$learnerId result=${levelsResult.javaClass.simpleName} " +
                "elapsed=${(System.nanoTime() - stageNs) / 1_000_000L}ms",
        )
        val levels = when (levelsResult) {
            is CloudLevelsResult.Ok -> levelsResult.bundle
            is CloudLevelsResult.Unauthorized -> return fail(
                STATE_CREDENTIAL_INVALID,
                "QB_AUTH",
                learnerId,
            )
            is CloudLevelsResult.Retryable -> return offline("QB_LEVELS", learnerId)
            is CloudLevelsResult.Rejected -> return fail(
                STATE_INVALID_DOCUMENT,
                "QB_LEVELS_REJECTED",
                learnerId,
            )
            is CloudLevelsResult.Invalid -> return fail(
                STATE_INVALID_DOCUMENT,
                "QB_LEVELS_INVALID",
                learnerId,
            )
        }
        if (levels.memberId != null && levels.memberId != memberId) {
            return fail(STATE_INVALID_DOCUMENT, "MEMBER_MISMATCH", learnerId)
        }

        val assembled = QuizConfigDocumentAssembler.assemble(rulesJson, levels)
        val bundle = when (assembled) {
            is QuizConfigDocumentAssembler.Result.Ok -> assembled.bundle
            is QuizConfigDocumentAssembler.Result.Invalid -> return fail(
                STATE_INVALID_DOCUMENT,
                "ASSEMBLE_INVALID",
                learnerId,
            )
            is QuizConfigDocumentAssembler.Result.Unsupported -> {
                clearActiveForRejection()
                val issue = assembled.issues.firstOrNull()
                return fail(
                    STATE_UNSUPPORTED,
                    issue?.code ?: "CAPABILITY",
                    learnerId,
                    message = capabilityMessage(issue),
                    field = issue?.field,
                    requested = issue?.requested,
                    max = issue?.max,
                )
            }
        }

        val now = System.currentTimeMillis()
        val candidate = CloudQuizDocument(
            document = bundle.document,
            fetchedAt = now,
            qbRevision = bundle.qbRevision,
            levelsSource = bundle.levelsSource,
            checkin = JSONObject(bundle.checkin.toString()),
            levelStatus = JSONObject(bundle.levelStatus.toString()),
            rulesHttpEtag = rulesHttpEtag,
            rulesPart = JSONObject(rulesJson.toString()),
            learnerGrade = bundle.learnerGrade,
            excludedLevelCount = bundle.excludedLevelCount,
        )

        // The active document may still belong to the previous garden member. Its cached
        // revision can be identical to the new member's (decide() says Unchanged), so the
        // decision alone must not skip the local activation.
        val active = QuizConfigDocumentStore.activeCloudDocument()
        return when (decide(previous, candidate)) {
            RevisionDecision.Unchanged -> {
                if (needsActivation(active, learnerId, candidate)) {
                    if (!QuizConfigDocumentStore.activateCloud(learnerId, candidate)) {
                        return fail(STATE_STORAGE, "STORE_ACTIVE", learnerId, previous)
                    }
                    QuizRuntime.refresh()
                    TvLog.i(
                        TAG,
                        "activated cached cloud quiz document: learner=$learnerId " +
                            "revision=${candidate.document.revision} " +
                            "levels=${candidate.document.levels.size}",
                    )
                } else {
                    // 关卡可用题数/打卡状态每天都变；刷新云信封但不改 active 文档。
                    // The refreshed envelope is what the lock-screen preflight reads
                    // (activeCloudDocument matches by id+revision, which did not change),
                    // so the runtime must re-read it or the quiz row keeps a stale reason.
                    if (!QuizConfigDocumentStore.saveCloudDocument(learnerId, candidate)) {
                        return fail(STATE_STORAGE, "STORE_CLOUD", learnerId)
                    }
                    QuizRuntime.refresh()
                }
                publish(
                    QuizDocSyncStatus(
                        state = STATE_BOUND_SYNCED,
                        learnerId = learnerId,
                        revision = candidate.document.revision,
                        levelsEtag = candidate.document.levelsEtag,
                        syncedAt = now,
                    ),
                )
            }
            RevisionDecision.Stale -> {
                if (previous != null && needsActivation(active, learnerId, previous)) {
                    // A member switch can also observe an older candidate against the new
                    // member's cached document. Activate the cached (newer) one rather than
                    // leaving the previous member's document executable.
                    if (!QuizConfigDocumentStore.activateCloud(learnerId, previous)) {
                        return fail(STATE_STORAGE, "STORE_ACTIVE", learnerId, previous)
                    }
                    QuizRuntime.refresh()
                    TvLog.i(
                        TAG,
                        "activated cached cloud quiz document after member switch: " +
                            "learner=$learnerId revision=${previous.document.revision}",
                    )
                } else {
                    TvLog.i(
                        TAG,
                        "ignored older cloud revision ${candidate.document.revision} " +
                            "< ${previous?.document?.revision}",
                    )
                }
                publish(statusOf(STATE_BOUND_SYNCED, previous, learnerId))
            }
            RevisionDecision.Reuse -> fail(
                STATE_REVISION_REUSE,
                "REVISION_REUSE",
                learnerId,
                previous,
                message = "云端答题规则已变化但版本没有更新，请家长在 App 里重新保存一次；" +
                    "若仍失败请升级电视端",
            )
            RevisionDecision.Apply -> {
                if (!QuizConfigDocumentStore.activateCloud(learnerId, candidate)) {
                    return fail(STATE_STORAGE, "STORE_ACTIVE", learnerId, previous)
                }
                QuizRuntime.refresh()
                TvLog.i(
                    TAG,
                    "activated cloud quiz document: learner=$learnerId " +
                        "revision=${candidate.document.revision} " +
                        "levels=${candidate.document.levels.size}",
                )
                publish(
                    QuizDocSyncStatus(
                        state = STATE_BOUND_SYNCED,
                        learnerId = learnerId,
                        revision = candidate.document.revision,
                        levelsEtag = candidate.document.levelsEtag,
                        syncedAt = now,
                    ),
                )
            }
        }
    }

    /**
     * The QB learner list can lag the binding by a moment. Keep a bounded, fast retry so the
     * first document appears as soon as the mapping exists; only report "no child" after it
     * still says so over the full retry window.
     */
    private fun waitForLearner(memberId: Long?, message: String): QuizDocSyncStatus {
        // Only expose our own stable codes; QB rejection details stay in the debug log.
        val code = if (message == "NO_LEARNER_FOR_MEMBER") {
            "NO_LEARNER_FOR_MEMBER"
        } else {
            "NO_SELECTED_LEARNER"
        }
        val attempt: Int
        synchronized(lock) {
            if (!learnerWait || learnerWaitMemberId != memberId) {
                learnerWait = true
                learnerAttempt = 0
                learnerWaitMemberId = memberId
            }
            attempt = learnerAttempt
        }
        if (attempt >= LEARNER_RETRY_DELAYS_MS.size) {
            synchronized(lock) { resetLearnerWaitLocked() }
            return fail(STATE_BOUND_NO_LEARNER, code, null)
        }
        val status = publish(
            QuizDocSyncStatus(
                state = STATE_BOUND_NO_LEARNER,
                lastError = "WAITING_FOR_LEARNER",
            ),
        )
        if (scheduleRetry(LEARNER_RETRY_DELAYS_MS[attempt])) {
            synchronized(lock) { learnerAttempt++ }
        }
        return status
    }

    private fun resetLearnerWaitLocked() {
        learnerWait = false
        learnerAttempt = 0
        learnerWaitMemberId = null
    }

    private fun offline(code: String, learnerId: Long?): QuizDocSyncStatus {
        val previous = learnerId?.let { QuizConfigDocumentStore.cloudDocument(it) }
        val status = statusOf(STATE_BOUND_OFFLINE, previous, learnerId).copy(
            lastError = code,
        )
        synchronized(lock) { resetLearnerWaitLocked() }
        TvLog.w(TAG, "offline code=$code learner=$learnerId retryAttempt=$retryAttempt")
        scheduleRetry()
        return publish(status)
    }

    private fun fail(
        state: String,
        code: String,
        learnerId: Long?,
        previous: CloudQuizDocument? = null,
        message: String? = null,
        field: String? = null,
        requested: Int? = null,
        max: Int? = null,
    ): QuizDocSyncStatus {
        val cached = previous ?: learnerId?.let { QuizConfigDocumentStore.cloudDocument(it) }
        synchronized(lock) { resetLearnerWaitLocked() }
        TvLog.w(TAG, "fail state=$state code=$code learner=$learnerId")
        return publish(
            statusOf(state, cached, learnerId).copy(
                lastError = code,
                lastErrorMessage = message,
                errorField = field,
                requested = requested,
                max = max,
            ),
        )
    }

    private fun statusOf(
        state: String,
        cached: CloudQuizDocument?,
        learnerId: Long?,
    ): QuizDocSyncStatus = QuizDocSyncStatus(
        state = state,
        learnerId = learnerId,
        revision = cached?.document?.revision,
        levelsEtag = cached?.document?.levelsEtag,
        syncedAt = cached?.fetchedAt,
        activeSource = QuizConfigDocumentStore.activeCloudDocument()?.let { "CLOUD" },
    )

    /**
     * A capability rejection invalidates whatever is currently executable. Clearing the
     * active pointer makes the runtime fail closed until a compatible document syncs,
     * instead of silently keeping the document the backend just refused.
     */
    private fun clearActiveForRejection() {
        if (!QuizConfigDocumentStore.clearActiveDocument()) {
            TvLog.e(TAG, "failed to clear the rejected cloud quiz document")
            return
        }
        QuizRuntime.refresh()
    }

    private fun capabilityMessage(issue: com.planyourtv.policy.quiz.QuizDocIssue?): String {
        if (issue == null) return "电视端不支持这份答题配置，请家长在 App 中调整或升级电视端"
        return when (issue.code) {
            "QUESTION_COUNT_EXCEEDS_CAPABILITY" ->
                if (issue.requested != null && issue.max != null) {
                    "本轮 ${issue.requested} 道题超过电视端上限 ${issue.max} 道，" +
                        "请家长降低每轮题数后重试，或升级电视端"
                } else {
                    "本轮题数超过电视端上限，请家长降低每轮题数后重试，或升级电视端"
                }
            "TIME_LIMIT_OVER_MAX", "LEVEL_LIMIT_20", "UNSUPPORTED_FILL" ->
                "电视端不支持这份答题配置（${issue.field}），请家长在 App 中调整或升级电视端"
            else -> "电视端不支持这份答题配置，请家长在 App 中调整或升级电视端"
        }
    }

    /** Startup hook: reset the cloud cache epoch before any collector reads quiz state. */
    fun ensureCacheSchemaAtStartup() {
        ensureCacheSchema(PolicyRuntime.state.value.bound)
    }

    /** Runs the one-time cache epoch reset; false means storage failed and sync must not start. */
    private fun ensureCacheSchema(bound: Boolean): Boolean {
        when (QuizConfigDocumentStore.ensureCacheSchema(bound)) {
            QuizDocCacheSchemaResult.Ok -> return true
            QuizDocCacheSchemaResult.StorageFailure -> {
                TvLog.e(TAG, "cloud quiz cache reset failed: bound=$bound")
                publish(
                    QuizDocSyncStatus(
                        state = STATE_STORAGE,
                        lastError = "CACHE_SCHEMA_RESET_FAILED",
                        lastErrorMessage = "电视缓存清理失败，请重启电视后重试",
                    ),
                )
                return false
            }
        }
    }

    /**
     * 手机 / 后端可读的同步快照；未绑定时返回 null（不上报过期状态）。
     * 只含状态码、人话原因和请求/上限，不含文档内容或服务器堆栈。
     */
    fun qcdSyncReport(): JSONObject? {
        val status = _status.value
        if (status.state == STATE_UNBOUND) return null
        return JSONObject()
            .put("state", status.state)
            .put("learnerId", status.learnerId ?: JSONObject.NULL)
            .put("revision", status.revision ?: JSONObject.NULL)
            .put("activeSource", status.activeSource ?: JSONObject.NULL)
            .put("syncedAt", status.syncedAt ?: JSONObject.NULL)
            .put("lastError", status.lastError ?: JSONObject.NULL)
            .put("lastErrorMessage", status.lastErrorMessage ?: JSONObject.NULL)
            .put("errorField", status.errorField ?: JSONObject.NULL)
            .put("requested", status.requested ?: JSONObject.NULL)
            .put("max", status.max ?: JSONObject.NULL)
            .put(
                "cacheSchemaVersion",
                QuizConfigDocumentStore.cacheSchemaVersion() ?: JSONObject.NULL,
            )
    }

    private fun publish(status: QuizDocSyncStatus): QuizDocSyncStatus {
        if (_status.value != status) {
            TvLog.i(
                TAG,
                "status ${status.state} error=${status.lastError} learner=${status.learnerId}",
            )
        }
        // 一次成功同步后重新计退避；否则下一次断网会直接跳到最后几档（最长 10 分钟）。
        if (status.state == STATE_BOUND_SYNCED) {
            synchronized(lock) {
                retryAttempt = 0
                resetLearnerWaitLocked()
                cancelRetryLocked()
            }
        }
        _status.value = status
        val learnerId = status.learnerId
            ?: QuizConfigDocumentStore.cloudLearnerIds().firstOrNull()
        if (learnerId != null) {
            QuizConfigDocumentStore.saveSyncState(
                learnerId,
                QuizDocSyncState(
                    state = status.state,
                    lastError = status.lastError,
                    baseRevision = status.revision,
                    lastSyncAt = status.syncedAt,
                    lastErrorMessage = status.lastErrorMessage,
                    errorField = status.errorField,
                    requested = status.requested,
                    max = status.max,
                    cacheSchemaVersion = QuizConfigDocumentStore.cacheSchemaVersion(),
                    activeSource = status.activeSource,
                ),
            )
        }
        return status
    }

    private fun scheduleRetry(delayMs: Long? = null): Boolean {
        synchronized(lock) {
            if (retryJob?.isActive == true) return false
            val attempt: Int
            val wait: Long
            if (delayMs != null) {
                attempt = learnerAttempt
                wait = delayMs
                learnerRetryPending = true
            } else {
                attempt = retryAttempt
                wait = RETRY_DELAYS_MS[attempt.coerceAtMost(RETRY_DELAYS_MS.lastIndex)]
                retryAttempt = attempt + 1
            }
            val kind = if (delayMs != null) "learner" else "network"
            TvLog.i(TAG, "retry scheduled in ${wait}ms kind=$kind attempt=$attempt")
            retryJob = scope.launch {
                delay(wait)
                synchronized(lock) {
                    // This job has fired; stop counting it as a pending retry so a failed
                    // attempt can schedule the next one from inside syncNow().
                    retryJob = null
                    learnerRetryPending = false
                }
                TvLog.i(TAG, "retry firing kind=$kind attempt=$attempt")
                syncNow()
            }
            return true
        }
    }

    private fun cancelRetryLocked() {
        retryJob?.cancel()
        retryJob = null
        learnerRetryPending = false
    }

    /**
     * Whether the active cloud document already represents [learnerId] and this exact
     * revision. A garden member switch leaves the previous child's document active; the new
     * child's cached revision may be unchanged, so [decide] returns Unchanged while execution
     * is still pointed at the wrong member.
     */
    internal fun needsActivation(
        active: ActiveCloudQuizDocument?,
        learnerId: Long,
        candidate: CloudQuizDocument,
    ): Boolean {
        if (active == null) return true
        if (active.learnerId != learnerId) return true
        return active.cloud.document.documentId != candidate.document.documentId ||
            active.cloud.document.revision != candidate.document.revision
    }

    /**
     * 云端版本决策。
     *
     * - 主 `revision` 回退：忽略（不降级）。
     * - revision 前进：应用。
     * - revision 相同：规则 ETag 与关卡 `levelsEtag` 都相同 → 无变化；规则变了 → REVISION_REUSE；
     *   只有关卡变（QB 独立版本前进）→ 应用。
     * - 缺少主后端 ETag 时退回整文档 etag 比较（保守）。
     */
    internal fun decide(
        previous: CloudQuizDocument?,
        candidate: CloudQuizDocument,
    ): RevisionDecision {
        if (previous == null) return RevisionDecision.Apply
        val previousDoc = previous.document
        val candidateDoc = candidate.document
        if (candidateDoc.documentId != previousDoc.documentId) {
            return RevisionDecision.Reuse
        }
        if (candidateDoc.revision < previousDoc.revision) return RevisionDecision.Stale
        if (candidateDoc.revision > previousDoc.revision) return RevisionDecision.Apply
        val levelsSame = candidateDoc.levelsEtag == previousDoc.levelsEtag
        val rulesSame = when {
            candidate.rulesHttpEtag != null && previous.rulesHttpEtag != null ->
                candidate.rulesHttpEtag == previous.rulesHttpEtag
            levelsSame -> candidateDoc.etag == previousDoc.etag
            else -> false
        }
        if (rulesSame && levelsSame) return RevisionDecision.Unchanged
        if (!rulesSame) return RevisionDecision.Reuse
        return RevisionDecision.Apply
    }
}

internal sealed interface RevisionDecision {
    data object Apply : RevisionDecision
    data object Unchanged : RevisionDecision
    data object Stale : RevisionDecision
    data object Reuse : RevisionDecision
}

/** 同步状态快照：只含状态码/版本/时间/人话原因，不含文档内容或服务器堆栈。 */
data class QuizDocSyncStatus(
    val state: String,
    val learnerId: Long? = null,
    val revision: Long? = null,
    val levelsEtag: String? = null,
    val syncedAt: Long? = null,
    val lastError: String? = null,
    val lastErrorMessage: String? = null,
    val errorField: String? = null,
    val requested: Int? = null,
    val max: Int? = null,
    val activeSource: String? = null,
)
