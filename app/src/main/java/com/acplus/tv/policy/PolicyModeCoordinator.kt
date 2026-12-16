package com.acplus.tv.policy

import com.planyourtv.quiz.*
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.acplus.tv.BuildConfig
import com.acplus.tv.ProductTraits
import com.acplus.tv.policy.phone.PhoneEssentialApps
import com.acplus.tv.policy.phone.PhoneGardenApk
import com.acplus.tv.R
import com.acplus.tv.guard.HomeGuardService
import com.acplus.tv.policy.media.CloudMediaSync
import com.acplus.tv.policy.web.ParentWebCenter
import com.planyourtv.web.ParentWebAccess
import com.planyourtv.web.QuizAccess
import com.acplus.tv.quiz.QuizChallenge
import com.acplus.tv.quiz.QuizConfigDocumentSync
import com.acplus.tv.quiz.QuizConfigSync
import com.acplus.tv.quiz.QuizResultReporter
import com.planyourtv.quiz.QuizRuntime
import com.planyourtv.policy.AccessMode
import com.planyourtv.policy.Activation
import com.planyourtv.policy.ForceLockEndReason
import com.planyourtv.policy.ForceLockRejectReason
import com.planyourtv.policy.ForceLockStartResult
import com.planyourtv.policy.GuardStatus
import com.planyourtv.policy.HandoffResult
import com.planyourtv.policy.HostedFruitFacts
import com.planyourtv.policy.LocalPin
import com.planyourtv.policy.LocalRuleSets
import com.planyourtv.policy.LocalRules
import com.planyourtv.policy.LocalRulesError
import com.planyourtv.policy.ManualTimerScope
import com.planyourtv.policy.ParentAuthSession
import com.planyourtv.policy.PinResult
import com.planyourtv.policy.PolicyFlowTrace
import com.planyourtv.policy.PolicyMode
import com.planyourtv.policy.PolicyGuardChoice
import com.planyourtv.policy.PolicyGuardSelector
import com.planyourtv.policy.PolicyModeStore
import com.planyourtv.policy.PolicyRuntime
import com.planyourtv.policy.PolicySource
import com.planyourtv.policy.PolicyUiState
import com.planyourtv.policy.RejectReason
import com.planyourtv.policy.SessionStartResult
import com.planyourtv.policy.PolicyVoiceBus
import com.planyourtv.policy.RemoteHandoffState
import com.planyourtv.policy.RemoteModeAnnouncer
import com.planyourtv.policy.RemotePolicy
import com.planyourtv.policy.RemotePolicyMode
import com.planyourtv.policy.SessionState
import com.planyourtv.policy.SwitchResult
import com.planyourtv.policy.TvStore
import com.planyourtv.policy.WebManualStartReason
import com.planyourtv.policy.WebManualStartResult
import com.planyourtv.policy.WebManualStartStatus
import com.planyourtv.policy.WebUnlockReason
import com.planyourtv.policy.WebUnlockResult
import com.planyourtv.policy.WebUnlockStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import com.planyourtv.runtime.LocalPolicyRuntime
import com.planyourtv.runtime.LockLaunchPermit
import com.planyourtv.runtime.ManualSessionLimits

/**
 * Owns the NONE/LOCAL/CLOUD choice and makes sure at most one engine is active. NONE is a real
 * mode: no lock screen, no PIN gate, no cloud polling or MQTT. The UI, HomeGuard and MainActivity
 * read this facade, never the engines directly.
 */
object PolicyModeCoordinator {
    /**
     * Outcome of the garden's remote single session. [message] is shown to the parent verbatim
     * in the orchard page, so it must always be human text.
     */
    data class RemoteSingleSessionResult(val ok: Boolean, val message: String)

    private const val TAG = "PolicyMode"
    private const val MODE_HEARTBEAT_MS = 5 * 60_000L

    /**
     * 2026-12-11: the first report after binding must land without the parent having to
     * refresh. Retry quickly (2s) until one succeeds; the five-minute heartbeat covers the
     * rest, so no further bursts are needed.
     */
    private const val BIND_REPORT_ATTEMPTS = 5
    private const val BIND_REPORT_RETRY_MS = 2_000L

    /**
     * Garden "single session" bounds; mirrors the orchard page (1–180 minutes).
     * 2026-11-21: minimum lowered from 5 to 1 so parents can run quick end-to-end tests.
     */
    private const val SINGLE_SESSION_MIN_MINUTES = 1
    private const val SINGLE_SESSION_MAX_MINUTES = 180

    /**
     * A remote timer first aligns the TV's cloud active member, so the wait covers one config
     * fetch plus a possible second fetch when the switch landed mid-request.
     */
    private const val SINGLE_SESSION_SYNC_TIMEOUT_MS = 10_000L
    private const val SINGLE_SESSION_SYNC_POLL_MS = 250L

    /**
     * 2026-11-19: QR binding reports this TV's own device state only. It no longer uploads
     * the local rules or the parent password; the cloud config and the local config stay
     * independent. The handoff implementation below is kept intact as a rollback path, but
     * it must not be invoked while this is false.
     */
    const val LOCAL_RULES_UPLOAD_ENABLED = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var context: Context? = null
    private var devPin: String? = null
    private var initialized = false
    private var collectorsStarted = false
    private var heartbeatStarted = false
    /** In-flight first-report-after-binding retry loop; a new binding replaces it. */
    private var firstReportJob: Job? = null

    /**
     * V58 TV-initiated hosted fruit exchange. Before the HTTP request the TV records the one
     * dispatch it is about to receive, so the record-less `start_session` that follows starts
     * the timer in one step instead of showing a second confirm gate. The window is short and
     * cleared when the request returns: a late dispatch after a rolled-back exchange must not
     * start anything.
     */
    private data class FruitDispatchExpectation(
        val memberId: Long,
        val durationSeconds: Long,
        val expiresAtEpochMs: Long,
    )

    private class FruitBatch(
        val uid: String,
        val fruits: Int,
        val createdAtMs: Long,
    )

    /**
     * Outcome of a TV-initiated hosted exchange; [message] is the orchard's own text.
     * [membershipLimit] marks the 4001 refusal (membership expired for this device), which the
     * lock screen turns into the QR renewal sheet (2026-11-27).
     */
    data class HostedFruitExchangeResult(
        val started: Boolean,
        val message: String?,
        val membershipLimit: Boolean = false,
    )

    private const val FRUIT_DISPATCH_WINDOW_MS = 45_000L
    private const val FRUIT_BATCH_TTL_MS = 10 * 60_000L
    private const val FORCE_REPORT_RETRY_MS = 10_000L
    @Volatile
    private var fruitDispatchExpectation: FruitDispatchExpectation? = null
    private val fruitExchangeInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    private val fruitBatches = HashMap<String, FruitBatch>()

    @Volatile
    var mode: PolicyMode = PolicyMode.NONE
        private set

    /**
     * A bound V6 TV in RULE (or handoff PENDING) runs the same local rule engine behind the
     * cloud facade. PolicyRuntime keeps owning network/binding; this flag selects the guard.
     */
    private var ruleGuardActive = false
    private var appliedRemoteMode: RemotePolicyMode? = null
    private var appliedRemoteVersion = 0L
    private val handoffInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Speaks only after the first observed cloud mode, so startup stays quiet. */
    private val remoteModeAnnouncer = RemoteModeAnnouncer()

    private val _state = MutableStateFlow(PolicyUiState(mode = PolicyMode.NONE, loaded = false))
    val state: StateFlow<PolicyUiState> = _state.asStateFlow()

    /**
     * A parent who verified the PIN in the parent center or on the lock screen is not asked for
     * it again during the same temporary unlock. Only the proof expiry is persisted to MMKV;
     * the PIN itself stays in memory. Screen-off, guard resume, mode switch and unbind clear it,
     * and [start] drops a restored proof unless the live guard is still temporarily unlocked.
     */
    private val parentAuth = ParentAuthSession()
    val parentAuthenticated: StateFlow<Boolean> = parentAuth.authenticated

    /**
     * The PIN that proved the current parent access. The parent center uses it for actions that
     * need the value (disable guard, handoff), matching what typing the PIN at its own gate
     * would have provided. Null when only a restored, secret-free proof exists.
     */
    fun sharedParentPin(): String? =
        if (parentAuth.authenticated.value) parentAuth.verifiedPin else null

    /** Share a PIN verified by the parent-center gate or dialog with the rest of the TV. */
    fun markParentVerified(pin: String) {
        parentAuth.onParentVerified(pin)
    }

    /**
     * Whether the shared parent proof is still inside its TTL. The web parent center cannot
     * rely on [parentAuthenticated]: the flow may stay true until the next guard event.
     */
    fun parentProofValid(): Boolean = parentAuth.proofValid()

    /** Remaining parent proof time in milliseconds; zero when no proof is valid. */
    fun parentProofRemainingMs(): Long = parentAuth.remainingMs()

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    /**
     * The layout data plane asks Home to rebuild after a mode/member switch. Home already
     * reloads on [revision]; keeping the same channel avoids another Aerial hook.
     */
    internal fun requestHomeReload() {
        _revision.value = _revision.value + 1L
    }

    /** Last local access scope seen by the collector; Home reloads only when this changes. */
    private var lastLocalScopeFingerprint: String? = null
    /**
     * Last local session state seen by the collector. The engines publish every second, but a
     * real PENDING/ACTIVE/IDLE transition must reach the phone without waiting for the five
     * minute heartbeat, because the phone uses it as the device-level start mutex.
     */
    private var lastObservedSessionState: SessionState? = null
    /** Last force-lock state reported to the cloud device row; null until the first sample. */
    private var lastReportedForceLock: Pair<Boolean, Long>? = null
    /** A value whose report failed; only the same value waits for the retry cooldown. */
    private var failedForceLockReport: Pair<Boolean, Long>? = null
    private var forceReportAttemptAt = 0L
    @Volatile private var forceReportInFlight = false
    /** Serializes writes so a fast unlock can never be overtaken by the earlier lock report. */
    private val forceReportMutex = Mutex()
    /** Dedupe for the hosted-flow trace; the engines publish every second. */
    private var lastFlowStateTrace = ""

    @Synchronized
    fun start(ctx: Context, debugPin: String? = null) {
        val app = ctx.applicationContext
        context = app
        devPin = debugPin
        if (!TvStore.isReady && !TvStore.init(app)) return
        // Before the user is unlocked, credential-protected storage is unavailable. Do not
        // decide a mode here: the boot receiver would otherwise save a guess.
        if (!TvStore.isReady) return
        // PHONE-SEAM: the phone shell hard-codes the Youxiaobei Orchard app and the device's
        // emergency apps (dialer, SMS, contacts) as unlimited apps. The runtime receives an
        // empty set on TV flavors, so their published scope is unchanged. Setting it before
        // initialize() also covers the first publish.
        applyPhonePlatformUnlimited(app)
        // The session object exists before the store is ready; restore the persisted proof now
        // that reads are real. The guard check below still drops it unless it is still unlocked.
        parentAuth.reloadFromStore()
        if (!initialized) {
            val stored = PolicyModeStore.load()
            // Fresh installs have no stored mode and no cloud identity: NONE. An old cloud
            // install with no mode key is migrated to CLOUD; an unbound one falls back to NONE
            // below. The choice is persisted so a later update cannot silently flip it.
            val restored = stored ?: if (PolicyRuntime.hasStoredCloudIdentity()) PolicyMode.CLOUD else PolicyMode.NONE
            // A community build has no backend to talk to. If it inherits a cloud choice (for
            // example after a build made without -PtvApiBase), start unguarded instead of
            // showing a binding screen that can never complete.
            mode = if (!BuildConfig.CLOUD_ENABLED && restored == PolicyMode.CLOUD) {
                Log.i(TAG, "cloud mode requested without a backend; starting in NONE")
                PolicyMode.NONE
            } else {
                restored
            }
            PolicyModeStore.save(mode)
            PolicyRuntime.start(
                app,
                devPin = if (mode == PolicyMode.CLOUD) debugPin else null,
                active = mode == PolicyMode.CLOUD,
            )
            // Bound execution is cloud-only (2026-12-03). A restored LOCAL value from an old
            // build, a crash or a manual mode key can coexist with a live binding; repair it
            // before the guard attaches. NONE (child mode off) is still allowed while bound.
            if (mode == PolicyMode.LOCAL && PolicyRuntime.state.value.bound) {
                Log.w(TAG, "bound TV restored in LOCAL mode; repairing to CLOUD")
                mode = PolicyMode.CLOUD
                PolicyModeStore.save(mode)
                PolicyRuntime.start(app, devPin = debugPin, active = true)
            }
            // One-time cloud quiz cache reset must happen before any collector can read a
            // stale envelope from the previous APK's cache contract.
            QuizConfigDocumentSync.ensureCacheSchemaAtStartup()
            LocalPolicyRuntime.initialize(app, RuntimeHosts.create(app))
            // A restart while the binding screen was open must not cancel the pending cloud
            // choice; keep CLOUD and show the binding screen again. Only an explicit Back or a
            // confirmed unbind returns to NONE.
            if (mode == PolicyMode.CLOUD && !PolicyRuntime.state.value.bound) {
                PolicyRuntime.setTemporaryUnlock(true)
            }
            initialized = true
            startCollectors()
            startModeHeartbeat()
            applyRemotePolicyMode(PolicyRuntime.remotePolicy.value)
            if (mode == PolicyMode.CLOUD) QuizConfigSync.resume()
            when (mode) {
                PolicyMode.LOCAL -> {
                    LocalPolicyRuntime.setSource(PolicySource.LOCAL)
                    // Do not reset the guard here: initialize() has already restored a
                    // parent override or study lease that still has live evidence.
                    LocalPolicyRuntime.activate()
                }
                PolicyMode.CLOUD -> {
                    if (!ruleGuardActive) {
                        LocalPolicyRuntime.setSource(PolicySource.NONE)
                        LocalPolicyRuntime.deactivate()
                    }
                }
                PolicyMode.NONE -> {
                    LocalPolicyRuntime.setSource(PolicySource.NONE)
                    LocalPolicyRuntime.deactivate()
                }
            }
            _state.value = currentEngineState()
            reconcileForceLockAtStartup()
            // A restored MMKV proof is only valid if this process still holds the temporary
            // unlock. After a restart the guard is enforcing again, so the proof is dropped.
            parentAuth.onGuardStatus(_state.value.guardState)
            reportModeNow()
        } else {
            // Later callers (HomeGuard/MainActivity) must not re-enable the wrong engine.
            PolicyRuntime.start(
                app,
                devPin = if (mode == PolicyMode.CLOUD) debugPin else null,
                active = mode == PolicyMode.CLOUD,
            )
            if (mode == PolicyMode.LOCAL && PolicyRuntime.state.value.bound) {
                Log.w(TAG, "bound TV in LOCAL mode; repairing to CLOUD")
                mode = PolicyMode.CLOUD
                PolicyModeStore.save(mode)
                PolicyRuntime.start(app, devPin = debugPin, active = true)
            }
            QuizConfigDocumentSync.ensureCacheSchemaAtStartup()
            LocalPolicyRuntime.initialize(app, RuntimeHosts.create(app))
            applyRemotePolicyMode(PolicyRuntime.remotePolicy.value)
            if (mode == PolicyMode.CLOUD) QuizConfigSync.resume()
            if (mode == PolicyMode.NONE) _state.value = noneState()
            parentAuth.onGuardStatus(currentEngineState().guardState)
            startModeHeartbeat()
            reportModeNow()
        }
        if (ProductTraits.isPhone) PhoneGardenApk.onStart(app)
    }

    /**
     * PHONE-SEAM: publish the platform-level unlimited set. The garden app is always exempt;
     * the phone shell adds the device's default dialer / SMS / contacts so emergency calls are
     * never blocked by child mode. Resolved from the system defaults (no permissions, no
     * per-brand table); recomputed on start and on the mode heartbeat so a changed default
     * app takes effect without an app restart. TV flavors never reach this.
     */
    private fun applyPhonePlatformUnlimited(app: Context) {
        if (!ProductTraits.isPhone) return
        LocalPolicyRuntime.setPlatformUnlimitedPackages(
            PhoneGardenApk.EXEMPT_PACKAGES + PhoneEssentialApps.packages(app),
        )
    }

    private fun startCollectors() {
        if (collectorsStarted) return
        collectorsStarted = true
        scope.launch {
            PolicyRuntime.state.collect { cloud ->
                if (mode == PolicyMode.CLOUD) {
                    // The redemption engine resumes the guard on screen-off even if HomeGuard
                    // was not the one that observed it; the parent auth must expire with it.
                    // Read the live state: a slow collector can still be handling the previous
                    // RUNNING emission after submitPin has already moved the engine to PAUSED.
                    if (!ruleGuardActive) parentAuth.onGuardStatus(PolicyRuntime.state.value.guardState)
                    _state.value = if (ruleGuardActive) ruleCloudState(cloud) else cloudState(cloud)
                }
            }
        }
        scope.launch {
            LocalPolicyRuntime.state.collect { local ->
                if (mode == PolicyMode.LOCAL || (mode == PolicyMode.CLOUD && ruleGuardActive)) {
                    // Live state for the same reason as the cloud collector above.
                    parentAuth.onGuardStatus(LocalPolicyRuntime.state.value.guardState)
                }
                when {
                    mode == PolicyMode.LOCAL -> _state.value = local.copy(mode = PolicyMode.LOCAL)
                    mode == PolicyMode.CLOUD && ruleGuardActive ->
                        _state.value = ruleCloudState(PolicyRuntime.state.value)
                }
                // The phone reads the device row, not this flow. Mirror every lease transition
                // (start, remote unlock, natural expiry, restored lease) into the backend.
                if (mode == PolicyMode.CLOUD && ruleGuardActive) {
                    reportForceLockIfChanged(local)
                }
                // Prime silently on the first emission; a later PENDING/ACTIVE/IDLE move is a
                // real session transition the phone must see before its next heartbeat.
                val sessionNow = local.sessionState
                val previousSession = lastObservedSessionState
                lastObservedSessionState = sessionNow
                if (previousSession != null && previousSession != sessionNow &&
                    mode == PolicyMode.CLOUD && ruleGuardActive
                ) {
                    reportModeNow()
                }
                // The local engine publishes every second, but Home only needs a reload when the
                // usable-app scope actually changes. This is what makes a local/cloud app-list
                // edit visible immediately instead of at the next session.
                val fingerprint = accessFingerprint(local)
                val previous = lastLocalScopeFingerprint
                lastLocalScopeFingerprint = fingerprint
                if (previous != null && previous != fingerprint) {
                    _revision.value = _revision.value + 1L
                }
            }
        }
        scope.launch {
            PolicyRuntime.remotePolicy.collect { remote ->
                if (mode == PolicyMode.CLOUD) {
                    applyRemotePolicyMode(remote)
                    // 入口展示是设备级字段（2026-11-21），单独改它不会改规则版本，也不会经过
                    // applyRemoteRule 的状态回写；这里重算一次 UiState，让信号源入口立即跟随。
                    // 值相等时 StateFlow 不发射，不会造成额外重组。
                    _state.value = currentEngineState()
                }
            }
        }
        // 设备级「入口展示 → 答题闯关」（2026-11-21）：入口可见性由 QuizRuntime 合成到锁屏，
        // 单独改这一项不会改规则版本，因此在这里显式让它重算一次；刷新在后台协程执行，
        // 不阻塞主线程。首次发射也刷新一次：进程重启后磁盘里的快照可能已经把入口关掉，
        // 不能只等下一次变化。null（旧后端）→ 值 的变化同样触发（后端升级路径）。
        scope.launch {
            PolicyRuntime.remotePolicy
                .map { it?.quizEntryVisible }
                .distinctUntilChanged()
                .collect { QuizRuntime.refresh() }
        }
        // Hosted state is partitioned per garden member. A switch can arrive through the config
        // poll without any rule change, so the executor must re-scope on the member id itself —
        // otherwise the outgoing child's ledger and rest cursor stay in memory and the new child
        // inherits them (2026-11-21: 佳奇's 6-minute rest followed the switch to another user).
        scope.launch {
            PolicyRuntime.state
                .map { it.cloudActiveMemberId }
                .distinctUntilChanged()
                .collect { member ->
                    if (mode != PolicyMode.CLOUD) return@collect
                    // 题库跟着当前用户切换（2026-11-21）：先让锁屏/答题页立刻反映「切换中」，
                    // 再强制重同步 QCD——同步内部会按 memberId 重新 select QB 孩子并激活新文档。
                    // 首次发射也执行：进程重启后磁盘 active 文档可能属于上一个用户。
                    QuizRuntime.refresh()
                    QuizConfigDocumentSync.requestSync(force = true)
                    if (!LocalPolicyRuntime.isHostedExecutionLoaded()) return@collect
                    if (LocalPolicyRuntime.ensureHostedSubject(member ?: 0L)) publishCurrent()
                }
        }
        // The REST grant poll is a delivery path equal to the MQTT command. In hosted mode it
        // must arm the local confirm gate, never the legacy PENDING session.
        scope.launch {
            PolicyRuntime.cloudGrant.collect { grant ->
                if (mode != PolicyMode.CLOUD || !ruleGuardActive) return@collect
                if (LocalPolicyRuntime.state.value.source != PolicySource.HOSTED) return@collect
                // The grant poll re-sends a decreasing window each tick, so only a transition
                // into PENDING may bring Home forward; repeated merges must stay quiet.
                val wasPending =
                    LocalPolicyRuntime.state.value.sessionState == SessionState.PENDING
                val result = if (grant != null) {
                    // Warm the avatar cache before arming. The gate's first PENDING frame then
                    // shows the recipient identity together with the orange button and voice,
                    // instead of swapping the apple a frame later.
                    if (grant.userIconUrl.isNotBlank()) {
                        context?.let { PolicyAvatarStore.load(it, grant.userIconUrl) }
                    }
                    LocalPolicyRuntime.armRemoteManualSessionFromGrant(grant)
                } else {
                    LocalPolicyRuntime.onHostedGrantRemoved()
                    null
                }
                PolicyFlowTrace.event(
                    "grant.deliver",
                    "recordId" to (grant?.recordId ?: 0),
                    "wasPending" to wasPending,
                    "result" to when (result) {
                        is SessionStartResult.Pending -> "PENDING"
                        is SessionStartResult.Started -> "STARTED"
                        is SessionStartResult.Rejected -> "REJECTED:${result.reason}"
                        null -> "REMOVED"
                    },
                )
                if (!wasPending && result is SessionStartResult.Pending) {
                    PolicyRuntime.bringHome()
                }
                publishCurrent()
            }
        }
        // Keep the old "reload Home when cloud policy changes" behaviour. Local state updates
        // every second, so it must not drive Home reloads.
        scope.launch {
            PolicyRuntime.revision.collect {
                if (mode == PolicyMode.CLOUD) _revision.value = _revision.value + 1L
            }
        }
        if (PolicyFlowTrace.enabled()) {
            scope.launch {
                _state.collect { traceFlowState(it) }
            }
        }
    }

    private fun noneState(): PolicyUiState {
        val cloud = PolicyRuntime.state.value
        val local = LocalPolicyRuntime.state.value
        return PolicyUiState(
            loaded = initialized,
            mode = PolicyMode.NONE,
            sessionState = SessionState.IDLE,
            guardState = GuardStatus.ENFORCING,
            pinConfigured = false,
            bound = cloud.bound,
            deviceNo = cloud.deviceNo,
            localRulesConfigured = LocalPolicyRuntime.currentRules?.isUsable == true,
            setupRequired = false,
            dailyUsedSeconds = local.dailyUsedSeconds,
            dailyLimitSeconds = local.dailyLimitSeconds,
            sessionLimitSeconds = local.sessionLimitSeconds,
            sessionCapSeconds = local.sessionCapSeconds,
            unlockRoutePlan = local.unlockRoutePlan,
            nextWindowLabel = local.nextWindowLabel,
            todayWindowsLabel = local.todayWindowsLabel,
            windowRemainingSeconds = local.windowRemainingSeconds,
            nextWindowInSeconds = local.nextWindowInSeconds,
        )
    }

    /** A bound CLOUD TV with no active session always needs a grant; the UI uses this for the
     *  mini-program guide. Deriving it here keeps the guide correct even if a config poll was
     *  missed or failed. */
    private fun cloudState(state: PolicyUiState): PolicyUiState = state.copy(
        mode = PolicyMode.CLOUD,
        remoteMode = PolicyRuntime.remotePolicy.value?.mode,
        cloudNeedsGrant = state.bound && state.sessionState == SessionState.IDLE,
    )

    private fun currentEngineState(): PolicyUiState {
        val base = when (mode) {
            PolicyMode.CLOUD -> if (ruleGuardActive) {
                ruleCloudState(PolicyRuntime.state.value)
            } else {
                cloudState(PolicyRuntime.state.value)
            }
            PolicyMode.LOCAL -> LocalPolicyRuntime.state.value.copy(mode = PolicyMode.LOCAL)
            PolicyMode.NONE -> noneState()
        }
        if (mode != PolicyMode.CLOUD) return base
        // 入口展示（2026-11-21）：设备级云端开关。字段缺失（旧后端）按「显示」保持历史行为。
        // 放进 UiState 是为了让只改这一项、规则版本没变的刷新也能触发界面重组。
        val remote = PolicyRuntime.remotePolicy.value
        return base.copy(
            sourceEntryVisible = remote?.sourceEntryVisible ?: true,
            quizEntryVisible = remote?.quizEntryVisible ?: true,
            // 切换用户密码 + 免密时段（2026-11-25）：只在 CLOUD 模式投影。null（旧后端）
            // 保持历史行为（云端切换不校验）；LOCAL 模式由 SwitchProtectionSettings 负责。
            switchProtection = remote?.switchProtection,
        )
    }

    /**
     * Cloud identity/binding fields from PolicyRuntime, guard fields from the rule engine.
     * The UI still sees mode=CLOUD; only the guard source changes.
     */
    private fun ruleCloudState(cloud: PolicyUiState): PolicyUiState {
        val local = LocalPolicyRuntime.state.value
        return cloud.copy(
            remoteMode = PolicyRuntime.remotePolicy.value?.mode,
            sessionState = local.sessionState,
            guardState = local.guardState,
            activation = local.activation,
            source = PolicySource.HOSTED,
            policyEpoch = local.policyEpoch,
            studyModeAvailable = local.studyModeAvailable,
            studyModeActive = local.studyModeActive,
            studyPackages = local.studyPackages,
            studyEarnPackages = local.studyEarnPackages,
            studyEarnStudyMinutes = local.studyEarnStudyMinutes,
            studyEarnRewardMinutes = local.studyEarnRewardMinutes,
            // Hosted focus rounds run in the local executor too. Without this copy the lock
            // screen never sees studyRound, so leaving the study app fell back to the kids
            // desktop while every unlock route still reported BUSY (2026-11-26).
            studyRound = local.studyRound,
            quizGateEnabled = local.quizGateEnabled,
            studyEarnEnabled = local.studyEarnEnabled,
            directStartEnabled = local.directStartEnabled,
            unlockRoutePlan = local.unlockRoutePlan,
            // The hosted fruit wheel renders from the live orchard account, not from the cloud
            // snapshot's (absent) fruit fields. Without this copy the plan is right while the
            // wheel says "0 果 · 1 果 = 0 分钟" and can never start.
            fruitAvailableFruitHundredths = local.fruitAvailableFruitHundredths,
            fruitExchangeRateMinutesPerFruit = local.fruitExchangeRateMinutesPerFruit,
            // The account name and refusal reasons are HOSTED-only display metadata from the
            // same orchard context. Copying only the numbers left the row with its generic
            // hint even though the backend had answered "新增可用" (found on the TV 2026-11-27).
            fruitBalanceType = local.fruitBalanceType,
            fruitBalanceTypeLabel = local.fruitBalanceTypeLabel,
            fruitBlockers = local.fruitBlockers,
            // Family membership gate for the four unlock routes. The hosted executor owns the
            // cache; the cloud identity snapshot does not carry it. LOCAL mode never sees it.
            hostedDeviceControlAllowed = local.hostedDeviceControlAllowed,
            hostedDeviceControlTierLabel = local.hostedDeviceControlTierLabel,
            hostedDeviceControlRemainingText = local.hostedDeviceControlRemainingText,
            hostedDeviceControlMessage = local.hostedDeviceControlMessage,
            noTimedApps = local.noTimedApps,
            totalSeconds = local.totalSeconds,
            remainingSeconds = local.remainingSeconds,
            effectiveRemainingSeconds = local.effectiveRemainingSeconds,
            activeSessionOutsidePlan = local.activeSessionOutsidePlan,
            // The armed grant's "valid until" label comes from the local pending object; the
            // legacy field is identity-only in hosted mode.
            validUntil = local.validUntil,
            // The REST-armed pending object carries the recipient identity in the same publish
            // as the button/voice. A record-less PTV dispatch leaves these empty, so the cloud
            // identity (the previous avatar) stays unchanged.
            userName = local.userName.ifEmpty { cloud.userName },
            userIconUrl = local.userIconUrl.ifEmpty { cloud.userIconUrl },
            pinConfigured = local.pinConfigured,
            cloudNeedsGrant = false,
            localRulesConfigured = local.localRulesConfigured,
            setupRequired = local.setupRequired,
            dailyUsedSeconds = local.dailyUsedSeconds,
            dailyLimitSeconds = local.dailyLimitSeconds,
            sessionLimitSeconds = local.sessionLimitSeconds,
            sessionCapSeconds = local.sessionCapSeconds,
            configuredRestMinutes = local.configuredRestMinutes,
            configuredBufferMinutes = local.configuredBufferMinutes,
            nextWindowLabel = local.nextWindowLabel,
            todayWindowsLabel = local.todayWindowsLabel,
            windowRemainingSeconds = local.windowRemainingSeconds,
            nextWindowInSeconds = local.nextWindowInSeconds,
            restRemainingSeconds = local.restRemainingSeconds,
            parentUnlockRemainingSeconds = local.parentUnlockRemainingSeconds,
            lockReason = local.lockReason,
            // The app scope is a live access decision, not a session-budget snapshot: the
            // latest synced rules must apply to a session that is already running.
            accessMode = local.accessMode,
            allowedPackages = local.allowedPackages,
            // 2026-11-21: the lock screen docks render unlimited tiles from this set. Omitting
            // it here silently dropped the cloud-projected "无限制应用" (for example 央视频).
            unlimitedPackages = local.unlimitedPackages,
            // The hosted rule guard owns its own force lease (parent phone → MQTT). Project it
            // exactly like the LOCAL one so the dedicated lock screen and its countdown work
            // without a mode-specific branch in the UI.
            forceLocked = local.forceLocked,
            forceLockUntilEpochMs = local.forceLockUntilEpochMs,
            forceLockRemainingSeconds = local.forceLockRemainingSeconds,
            forceLockDurationMinutes = local.forceLockDurationMinutes,
        )
    }

    /**
     * Selects the guard from the latest read-only cloud policy.
     *
     * - bound + DONE + RULE: remote rules become the local template and usage is reported.
     * - bound + PENDING with existing local rules: keep the local rule guard during migration.
     * - bound + REDEEM / old backend / no policy node: existing redemption engine.
     */
    @Synchronized
    private fun applyRemotePolicyMode(remote: RemotePolicy?) {
        val choice = PolicyGuardSelector.select(
            bound = mode == PolicyMode.CLOUD && PolicyRuntime.state.value.bound,
            policy = remote,
            localRulesUsable = LocalPolicyRuntime.currentRules?.isUsable == true,
        )
        announceRemoteMode(remote)
        when (choice) {
            PolicyGuardChoice.Inactive -> {
                stopRuleGuard()
                publishCurrent()
                return
            }
            PolicyGuardChoice.CloudRedeem -> {
                stopRuleGuard()
                // Leaving the rule guard is what applies REDEEM. Record it before reporting:
                // the phone's exchange guard compares appliedMode/appliedVersion with the
                // cloud config, and reportModeOnce() only sends these two fields. Without
                // this the TV keeps reporting the previous RULE version, so every exchange
                // stays blocked as "still switching" even though the engine already changed.
                val redeem = remote?.takeIf {
                    it.handoffState == RemoteHandoffState.DONE &&
                        it.mode == RemotePolicyMode.REDEEM
                }
                if (redeem != null) {
                    val changed = appliedRemoteMode != RemotePolicyMode.REDEEM ||
                        appliedRemoteVersion != redeem.configVersion
                    appliedRemoteMode = RemotePolicyMode.REDEEM
                    appliedRemoteVersion = redeem.configVersion
                    publishCurrent()
                    // Report immediately instead of waiting for the 5-minute mode heartbeat.
                    if (changed) reportModeNow()
                } else {
                    publishCurrent()
                }
                return
            }
            is PolicyGuardChoice.RemoteRule -> {
                if (!applyRemoteRule(choice.policy)) {
                    stopRuleGuard()
                    publishCurrent()
                    return
                }
            }
            PolicyGuardChoice.PendingLocalRule -> {
                // Migration is not complete: keep counting with the TV's own rules, but do not
                // attach the cloud usage outbox yet.
                if (LocalPolicyRuntime.isHostedExecutionLoaded()) {
                    // A hosted session is already running, so a PENDING handoff is stale (the
                    // migration had completed). Flipping the source here would checkpoint the
                    // hosted usage into the local partition; keep the hosted executor until a
                    // complete document replaces the template.
                    Log.w(TAG, "policy regressed to PENDING while hosted execution is loaded; keeping hosted session")
                } else {
                    LocalPolicyRuntime.setSource(PolicySource.LOCAL)
                    RuleUsageReporter.stop()
                    StudyFocusReporter.stop()
                }
            }
        }

        if (!ruleGuardActive) {
            // Stop the legacy grant engine before the local one starts: it remains the network
            // and identity adapter, but only the local executor may own a pending gate.
            PolicyRuntime.setHostedRuleActive(true)
            // Attaching the guard is not a mode switch: a cold start may be attaching after
            // initialize() restored an evidence-backed override. Genuine LOCAL/CLOUD/NONE
            // transitions reset the guard at their own call sites.
            LocalPolicyRuntime.activate()
            ruleGuardActive = true
            if (LocalPolicyRuntime.state.value.source == PolicySource.HOSTED) {
                val wasPending =
                    LocalPolicyRuntime.state.value.sessionState == SessionState.PENDING
                val result = PolicyRuntime.cloudGrant.value?.let {
                    LocalPolicyRuntime.armRemoteManualSessionFromGrant(it)
                }
                if (!wasPending && result is SessionStartResult.Pending) {
                    PolicyRuntime.bringHome()
                }
            }
        }
        publishCurrent()
        // The hosted partition can be attached after the initial start() reconciliation (for
        // example a cold start that loads its saved rule document afterwards). It restores a
        // force lease in that step, so the quiz/session exits and Home jump must run again.
        reconcileForceLockAtStartup()
        reportModeNow()
    }

    /**
     * The phone's mode switch reaches the TV through the config poll. Prime the first observed
     * mode without speaking; only a later RULE/REDEEM transition is a user-visible switch.
     */
    private fun announceRemoteMode(remote: RemotePolicy?) {
        val cue = remoteModeAnnouncer.observe(
            mode = remote?.mode,
            active = mode == PolicyMode.CLOUD && PolicyRuntime.state.value.bound,
        ) ?: return
        PolicyVoiceBus.emit(cue)
    }

    /**
     * An idle TV keeps presenting the frame from before a remote edit, so the new badge, actions
     * and rule details are not seen until a key arrives; see PolicyPanelRefresh for the evidence
     * and the BACK-plus-redraw nudge.
     */
    private fun presentRemoteChangeOnPanel() {
        if (!isLockScreen()) return
        PolicyPanelRefresh.afterRemoteChange()
    }

    /** Applies a DONE/RULE template. The running session keeps its old plan. */
    private fun applyRemoteRule(remote: RemotePolicy): Boolean {
        // Old backends only carry one set; treat it as the manual set. The member mask decides
        // which of the fields the cloud actually projected for the active orchard member.
        val incomingSets = (remote.ruleSets ?: LocalRuleSets.from(remote.rules))
            .preservingDeviceFieldsFrom(
                LocalPolicyRuntime.currentRuleSets,
                remote.memberScopedFields,
            )
        // The first rule after entering CLOUD must switch to the hosted execution partition.
        // Mutating the template alone would keep counting in whatever ledger the previous mode
        // left in memory, and the next checkpoint would persist it under the hosted keys.
        val enteringPartition = !LocalPolicyRuntime.isHostedExecutionLoaded()
        val activeMemberId = PolicyRuntime.state.value.cloudActiveMemberId ?: 0L
        // Member switches that re-project rules must not apply the new template on top of the
        // outgoing member's partition; adopt the new scope first (settles the old session).
        if (!enteringPartition && activeMemberId > 0L) {
            LocalPolicyRuntime.ensureHostedSubject(activeMemberId)
        }
        val rulesChanged = appliedRemoteVersion != remote.configVersion ||
            LocalPolicyRuntime.currentRuleSets != incomingSets
        if (rulesChanged || enteringPartition) {
            // One line per real snapshot change (config polls repeat the same version): which
            // member mask arrived and what the TV will actually enforce. This is the first
            // place to look when a parent edit does not reach the desktop.
            val mask = remote.memberScopedFields
            // Study X/Y live on the materialized rules, not on the rule-set value object.
            val materialized = incomingSets.rules()
            PolicyFlowTrace.event(
                "remote.rules.apply",
                "version" to remote.configVersion,
                "enteringHosted" to enteringPartition,
                "changed" to rulesChanged,
                "mask" to (mask?.joinToString(",") ?: "LEGACY_ALL_LOCAL"),
                "allowed" to incomingSets.shared.allowedPackages.size,
                "study" to incomingSets.shared.studyPackages.size,
                "unlimited" to incomingSets.shared.unlimitedPackages.size,
                "earn" to incomingSets.shared.studyEarnPackages.size,
                "dayGroups" to incomingSets.manual.dayGroups.size,
                "cap" to incomingSets.manual.sessionCapMinutes,
                "freeOn" to incomingSets.manual.directStartEnabled,
                "quizOn" to incomingSets.manual.quizGateEnabled,
                "studyOn" to incomingSets.manual.studyEarnEnabled,
                "fruitOn" to incomingSets.manual.fruitExchangeEnabled,
                "daily" to buildString {
                    append(incomingSets.manual.directDailyFreeCount)
                    append('/')
                    append(incomingSets.manual.quizDailyLimitCount)
                    append('/')
                    append(incomingSets.manual.studyRewardDailyLimitCount)
                    append('/')
                    append(incomingSets.manual.fruitExchangeDailyLimitCount)
                },
                "studyMin" to materialized.studyEarnStudyMinutes,
                "rewardMin" to materialized.studyEarnRewardMinutes,
                "usable" to incomingSets.isUsable,
                // 设备级入口展示（2026-11-21）；LEGACY = 旧后端未投影，电视保持历史组合。
                "sourceEntry" to (remote.sourceEntryVisible?.toString() ?: "LEGACY"),
                "quizEntry" to (remote.quizEntryVisible?.toString() ?: "LEGACY"),
            )
        }
        if (enteringPartition) {
            // A session running under the TV's own rules must not migrate into the cloud
            // partition; settle it into the local ledger before the executor switches.
            LocalPolicyRuntime.endSessionForSwitch()
            if (!LocalPolicyRuntime.enterHostedMode(incomingSets, remote.configVersion, activeMemberId)) {
                PolicyFlowTrace.event(
                    "remote.rules.reject",
                    "stage" to "enterHosted",
                    "version" to remote.configVersion,
                    "usable" to incomingSets.isUsable,
                )
                return false
            }
        } else if (rulesChanged) {
            if (!LocalPolicyRuntime.setRuleSetsWithVersion(incomingSets, remote.configVersion)) {
                PolicyFlowTrace.event(
                    "remote.rules.reject",
                    "stage" to "setRuleSets",
                    "version" to remote.configVersion,
                    "usable" to incomingSets.isUsable,
                )
                return false
            }
        }
        _state.value = currentEngineState()
        // A rule edit changes the lock screen's detail rows; wake that idle panel.
        if (rulesChanged || enteringPartition) presentRemoteChangeOnPanel()
        appliedRemoteMode = RemotePolicyMode.RULE
        appliedRemoteVersion = remote.configVersion
        RuleUsageReporter.start(PolicyRuntime.state.value.deviceNo)
        StudyFocusReporter.start(PolicyRuntime.state.value.deviceNo)
        return true
    }

    /**
     * Leaves the rule guard. A running session is committed as MODE_SWITCH before the engine
     * stops so its END reaches the outbox while the sink is still attached.
     */
    @Synchronized
    private fun stopRuleGuard() {
        if (!ruleGuardActive) {
            PolicyRuntime.setHostedRuleActive(false)
            RuleUsageReporter.stop()
            StudyFocusReporter.stop()
            return
        }
        // Leaving the hosted guard drops its force lease inside deactivate(). Report that to the
        // phone explicitly: the collector below stops with the rule guard, so waiting for it to
        // notice the edge would leave the device row locked until the original deadline.
        val reportUnlock = forceLockActive()
        LocalPolicyRuntime.endSessionForSwitch()
        LocalPolicyRuntime.deactivate()
        LocalPolicyRuntime.setSource(PolicySource.NONE)
        RuleUsageReporter.stop()
        StudyFocusReporter.stop()
        ruleGuardActive = false
        // Hand the guard back to the redemption engine (REDEEM or unbound); its next config
        // poll is authoritative for the legacy PENDING gate.
        PolicyRuntime.setHostedRuleActive(false)
        if (reportUnlock) reportForceLockStopped()
    }

    private fun publishCurrent() {
        _state.value = currentEngineState()
        _revision.value = _revision.value + 1L
    }

    /** One line per visible guard transition; countdown ticks are bucketed to whole minutes. */
    private fun traceFlowState(state: PolicyUiState) {
        if (!PolicyFlowTrace.enabled()) return
        val activeMinute = if (state.sessionState == SessionState.ACTIVE) {
            state.remainingSeconds / 60L
        } else {
            0L
        }
        val key = listOf(
            state.mode,
            state.source,
            state.activation,
            state.sessionState,
            state.guardState,
            state.lockReason,
            state.remoteMode,
            state.bound,
            state.noTimedApps,
            state.windowRemainingSeconds > 0L,
            state.userName.isNotBlank(),
            state.userIconUrl.isNotBlank(),
            state.studyModeAvailable,
            state.studyModeActive,
            activeMinute,
        ).joinToString("|")
        if (key == lastFlowStateTrace) return
        lastFlowStateTrace = key
        PolicyFlowTrace.event(
            "state",
            "mode" to state.mode,
            "source" to state.source,
            "activation" to state.activation,
            "session" to state.sessionState,
            "guard" to state.guardState,
            "lock" to state.lockReason,
            "remoteMode" to state.remoteMode,
            "bound" to state.bound,
            "windowOpen" to (state.windowRemainingSeconds > 0L),
            "windowRemain" to state.windowRemainingSeconds,
            "remaining" to state.remainingSeconds,
            "effective" to state.effectiveRemainingSeconds,
            "rest" to state.restRemainingSeconds,
            "parentUnlock" to state.parentUnlockRemainingSeconds,
            "user" to state.userName.isNotBlank(),
            "icon" to state.userIconUrl.isNotBlank(),
            "studyAvailable" to state.studyModeAvailable,
            "studyActive" to state.studyModeActive,
            "noTimedApps" to state.noTimedApps,
        )
    }

    fun isCloud(): Boolean = mode == PolicyMode.CLOUD

    fun isNone(): Boolean = mode == PolicyMode.NONE

    /**
     * Whether a policy may exist even though [state] has not finished loading. The guard's
     * revival gate must not read the initial `mode = NONE, loaded = false` as "no policy":
     * that would let an automatic revival silence the lock screen. On a fresh install with a
     * ready store and no stored mode this is false, so the gate keeps its ordinary behaviour.
     */
    fun policyMayExist(): Boolean {
        if (mode != PolicyMode.NONE) return true
        val stored = PolicyModeStore.load()
        if (stored != null) return stored != PolicyMode.NONE
        // Credential storage not open, or an old CLOUD install whose mode key was never written.
        return !TvStore.isReady || PolicyRuntime.hasStoredCloudIdentity()
    }

    fun isLockScreen(): Boolean = when (mode) {
        PolicyMode.CLOUD -> if (ruleGuardActive) {
            LocalPolicyRuntime.isLockScreen() || LocalPolicyRuntime.isSetupRequired
        } else {
            PolicyRuntime.isLockScreen()
        }
        PolicyMode.LOCAL -> LocalPolicyRuntime.isLockScreen() || LocalPolicyRuntime.isSetupRequired
        PolicyMode.NONE -> false
    }

    /**
     * True while an APPS rule scope is actually filtering. LOCAL and the cloud rule-guard facade
     * share the local engine, so both must be covered; redemption keeps its own cloud policy.
     */
    fun isEnabled(): Boolean = when (mode) {
        PolicyMode.CLOUD -> if (ruleGuardActive) localRuleScopeActive() else PolicyRuntime.isEnabled()
        PolicyMode.LOCAL -> localRuleScopeActive()
        PolicyMode.NONE -> false
    }

    fun shouldBlock(context: Context, packageName: String): Boolean {
        if (packageName == context.packageName) return false
        if (mode == PolicyMode.LOCAL && SystemEntryCatalog.isSystemEntry(packageName)) {
            if (systemEntriesRestricted() && SystemEntryCatalog.blocksLaunch(packageName)) return true
            if (systemEntriesReleased() && SystemEntryCatalog.blocksLaunch(packageName)) return false
        }
        return when (mode) {
            PolicyMode.CLOUD -> if (ruleGuardActive) {
                localRuleScopeActive() && packageName !in LocalPolicyRuntime.state.value.allowedPackages
            } else {
                PolicyRuntime.shouldBlock(context, packageName)
            }
            PolicyMode.LOCAL ->
                localRuleScopeActive() && packageName !in LocalPolicyRuntime.state.value.allowedPackages
            PolicyMode.NONE -> false
        }
    }

    /** Desktop presentation filter; APPS specific hides sources/inputs. */
    fun allowsHomePackage(packageName: String): Boolean {
        if (mode == PolicyMode.LOCAL && SystemEntryCatalog.isSystemEntry(packageName)) {
            if (systemEntriesRestricted()) return false
            if (systemEntriesReleased()) return true
        }
        return when (mode) {
            PolicyMode.CLOUD -> if (ruleGuardActive) {
                allowsRulePackage(packageName)
            } else {
                PolicyRuntime.allowsPackage(packageName)
            }
            PolicyMode.LOCAL -> allowsRulePackage(packageName)
            PolicyMode.NONE -> true
        }
    }

    /** Screen-level and all_valid allow every source; a specific list hides pinned inputs. */
    fun allowsSource(sourceId: String): Boolean = when (mode) {
        PolicyMode.CLOUD -> if (ruleGuardActive) {
            !localRuleScopeActive()
        } else {
            PolicyRuntime.allowsSource(sourceId)
        }
        PolicyMode.LOCAL -> !localRuleScopeActive()
        PolicyMode.NONE -> true
    }

    /**
     * The parent-center source-entry switch. This is a presentation gate: while child mode is on
     * and the switch is off, Aerial hides every source entry it owns, but the firmware's own
     * Source key and CEC remain outside it. Turning child mode off restores the entries.
     *
     * A local rule set deliberately overrides the old "inputs only when all apps are allowed"
     * rule: with the switch on, the parent chose to expose sources during an active session.
     */
    fun sourceEntriesAllowed(): Boolean = sourceEntryGate("")

    fun allowsSourceEntry(sourceId: String): Boolean = sourceEntryGate(sourceId)

    private fun sourceEntryGate(sourceId: String): Boolean = when (mode) {
        // The switch lives in the child-mode rules; with child mode off there is nothing to hide.
        PolicyMode.NONE -> true
        PolicyMode.CLOUD -> {
            val rulesAllow = if (ruleGuardActive) {
                localSourceEntryAllowed()
            } else {
                PolicyRuntime.allowsSource(sourceId)
            }
            // 设备级「入口展示 → 信号源」（2026-11-21）：云端开关与电视本机开关取交集，
            // 任一关闭即隐藏。null = 旧后端未投影该字段，保持本机开关 × 规则闸门的历史组合。
            SourceEntrySettings.isVisible() && cloudSourceEntryVisible() && rulesAllow
        }
        PolicyMode.LOCAL -> SourceEntrySettings.isVisible() && localSourceEntryAllowed()
    }

    /** 云端入口展示（信号源）；null（旧后端）按显示处理，显式 false 才隐藏。 */
    private fun cloudSourceEntryVisible(): Boolean =
        PolicyRuntime.remotePolicy.value?.sourceEntryVisible != false

    private fun localSourceEntryAllowed(): Boolean {
        val local = LocalPolicyRuntime.state.value
        if (!local.loaded) return true
        return when {
            local.guardState == GuardStatus.PARENT_OVERRIDE -> true
            local.guardState == GuardStatus.STUDY_MODE -> false
            // The switch is the parent's whole decision. The lock screen does not draw Home
            // behind it, so allowing entries while the child is not in a session only affects
            // the parent panel that the lock screen offers from its top-right pill.
            local.guardState == GuardStatus.ENFORCING -> true
            else -> false
        }
    }

    /**
     * LOCAL child mode hides this brand's Settings, security/app-manager and app-market entries
     * unless the parent turned on the device-level [SystemEntrySettings] switch. Study mode keeps
     * them hidden even with the switch on; a parent override shows everything. The switch is
     * LOCAL-only for now: CLOUD has no projected field, so a bound TV keeps its previous
     * behaviour. It does not govern the desktop app menu: every child surface hides the
     * "App info"/"Uninstall" rows in the menu itself (LocalChildMenu).
     */
    fun appManagementAllowed(): Boolean = !systemEntriesRestricted()

    fun systemEntriesRestricted(): Boolean {
        if (mode != PolicyMode.LOCAL) return false
        val local = LocalPolicyRuntime.state.value
        if (!local.loaded) return false
        return when (local.guardState) {
            GuardStatus.PARENT_OVERRIDE -> false
            GuardStatus.STUDY_MODE -> true
            GuardStatus.ENFORCING -> !SystemEntrySettings.isVisible()
        }
    }

    /**
     * The parent released the entries in normal child mode. This also overrides the session's app
     * scope: showing a Settings tile and then bouncing it back to Home would be a dead end.
     * Hide-only brands (TCL's installer/security app) are never foreground-blocked by this gate,
     * so they still obey the ordinary app scope for their launch.
     */
    fun systemEntriesReleased(): Boolean {
        if (mode != PolicyMode.LOCAL) return false
        val local = LocalPolicyRuntime.state.value
        return local.loaded &&
            local.guardState == GuardStatus.ENFORCING &&
            SystemEntrySettings.isVisible()
    }

    /** Stable fingerprint of what the desktop should currently show, used by the readiness gate. */
    fun accessFingerprint(state: PolicyUiState = _state.value): String {
        if (state.mode == PolicyMode.NONE) return "ALL"
        if (state.guardState == GuardStatus.PARENT_OVERRIDE) return "ALL"
        // Study mode has no session but still replaces the visible app scope.
        if (state.sessionState != SessionState.ACTIVE &&
            state.guardState != GuardStatus.STUDY_MODE
        ) {
            return "ALL"
        }
        if (state.accessMode != AccessMode.APPS) return "ALL"
        // Empty is a distinct fingerprint ("APPS:"), not "ALL": a config change from a list to
        // the explicit empty scope must still reload the desktop.
        return "APPS:" + state.allowedPackages.sorted().joinToString(",")
    }

    private fun localRuleScopeActive(): Boolean {
        val local = LocalPolicyRuntime.state.value
        // An explicit empty APPS scope is a real scope: it blocks every other app. Treating it
        // as "inactive" would silently widen zero entertainment / empty study lists to all.
        // Study mode is a scope too, with the study list as its allowlist.
        return local.loaded &&
            local.accessMode == AccessMode.APPS &&
            (
                (local.sessionState == SessionState.ACTIVE &&
                    local.guardState == GuardStatus.ENFORCING) ||
                    local.guardState == GuardStatus.STUDY_MODE
                )
    }

    private fun allowsRulePackage(packageName: String): Boolean =
        !localRuleScopeActive() || packageName in LocalPolicyRuntime.state.value.allowedPackages

    fun isActive(): Boolean = state.value.sessionState == SessionState.ACTIVE

    /** True while the bound hosted rule mirror owns execution; remote commands target it. */
    fun isHostedRuleActive(): Boolean = mode == PolicyMode.CLOUD && ruleGuardActive

    /**
     * Hosted rule guard with its execution partition loaded. The child unlock routes
     * (direct/quiz/study) run on the same local planner as LOCAL mode; only this combination
     * may use them, never the legacy CLOUD redemption engine.
     */
    private fun hostedRuleGuardActive(): Boolean =
        mode == PolicyMode.CLOUD && ruleGuardActive &&
            LocalPolicyRuntime.state.value.source == PolicySource.HOSTED

    fun isTemporaryUnlocked(): Boolean = state.value.guardState == GuardStatus.PARENT_OVERRIDE

    /** Used by the parent center only for the "default PIN, please change" hint. */
    fun isDefaultPin(): Boolean = when (mode) {
        PolicyMode.LOCAL -> PolicyRuntime.isDefaultPin(local = true)
        PolicyMode.CLOUD -> PolicyRuntime.isDefaultPin()
        PolicyMode.NONE -> false
    }

    /**
     * Whether enabling LOCAL mode must first ask the parent to choose a PIN. This is checked
     * while the switch is still off, so it reads the LOCAL store directly instead of [state]
     * (NONE reports pinConfigured=false by design).
     */
    fun needsLocalPinSetup(): Boolean = PolicyRuntime.needsLocalPinSetup()

    /** True for the built-in PINs the first-run dialog must reject. */
    fun isDefaultPinValue(pin: String): Boolean = PolicyRuntime.isDefaultPinValue(pin)

    private fun screenInteractive(): Boolean =
        (context?.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true

    /**
     * The lock surface is a Compose screen inside Aerial, not a system window, so the guard
     * state says nothing about what is in front. The parent center shares the same resumed
     * window, which is fine: it is only reachable through the parent PIN.
     */
    private fun lockSurfaceInFront(): Boolean = HomeGuardService.isAerialResumed()

    /**
     * First-run LOCAL enable: saves the chosen PIN together with the current/default rules and
     * a recovery code, then shares the PIN proof so turning the guard off does not ask again.
     * Returns the recovery code for the caller to show, or null when nothing was written.
     */
    @Synchronized
    fun completeLocalSetup(pin: String, recoveryCode: String? = null): String? {
        if (!PolicyRuntime.needsLocalPinSetup()) return null
        val rules = LocalPolicyRuntime.currentRules?.takeIf { it.isUsable }
            ?: LocalRules.DEFAULTS
        val code = LocalPolicyRuntime.completeSetup(pin, rules, recoveryCode) ?: return null
        // completeSetup writes through TvPinStore, which also updates the cloud copy; refresh
        // its cached pinConfigured so a later mode switch sees the same logical PIN.
        PolicyRuntime.reloadPinState()
        // A storage failure can return a code even though no PIN landed; do not enable the
        // guard on a PIN the parent cannot prove.
        if (!LocalPolicyRuntime.state.value.pinConfigured) return null
        parentAuth.onParentVerified(pin)
        return code
    }

    fun submitPin(pin: String): PinResult {
        val result = when (mode) {
            PolicyMode.CLOUD -> if (ruleGuardActive) {
                LocalPolicyRuntime.submitPin(pin)
            } else {
                PolicyRuntime.submitPin(pin)
            }
            PolicyMode.LOCAL -> LocalPolicyRuntime.submitPin(pin)
            PolicyMode.NONE -> PinResult.NOT_SET
        }
        // This is the lock screen's temporary-unlock path. Share that proof with the parent
        // center until the guard resumes (screen-off, remote lock, mode switch or restart).
        parentAuth.onLockScreenPin(pin, result)
        return result
    }

    fun verifyPin(pin: String): PinResult = when (mode) {
        PolicyMode.CLOUD -> if (ruleGuardActive) {
            LocalPolicyRuntime.verifyPin(pin)
        } else {
            PolicyRuntime.verifyPin(pin)
        }
        PolicyMode.LOCAL -> LocalPolicyRuntime.verifyPin(pin)
        PolicyMode.NONE -> PinResult.NOT_SET
    }

    /**
     * Lock state for the local parent page. The page can only mirror the lock-screen PIN, so
     * this uses the same surface rule as the TV: local mode, default guard, no running session,
     * no study mode and a visible screen. The guard state alone does not prove the lock surface
     * is on screen, so Aerial must also be the resumed window; another app or the stock
     * launcher in front is not remotely unlocked. An active quiz round is rejected even though
     * the guard is idle, because the page must never interrupt it.
     */
    @Synchronized
    fun webUnlockStatus(): WebUnlockStatus {
        if (mode != PolicyMode.LOCAL) {
            return WebUnlockStatus(false, WebUnlockReason.NOT_LOCAL, false)
        }
        val ui = state.value
        if (ui.guardState == GuardStatus.PARENT_OVERRIDE) {
            return WebUnlockStatus(false, WebUnlockReason.ALREADY_UNLOCKED, true)
        }
        if (!ui.loaded) return WebUnlockStatus(false, WebUnlockReason.NOT_READY, false)
        if (ui.setupRequired) {
            return WebUnlockStatus(false, WebUnlockReason.SETUP_REQUIRED, false)
        }
        if (!ui.pinConfigured) {
            return WebUnlockStatus(false, WebUnlockReason.PIN_NOT_SET, false)
        }
        if (ui.guardState == GuardStatus.STUDY_MODE) {
            return WebUnlockStatus(false, WebUnlockReason.STUDY_MODE, false)
        }
        if (ui.guardState != GuardStatus.ENFORCING) {
            return WebUnlockStatus(false, WebUnlockReason.NOT_READY, false)
        }
        if (ui.sessionState == SessionState.ACTIVE) {
            return WebUnlockStatus(false, WebUnlockReason.SESSION_ACTIVE, false)
        }
        if (!screenInteractive()) {
            return WebUnlockStatus(false, WebUnlockReason.SCREEN_OFF, false)
        }
        if (!lockSurfaceInFront()) {
            return WebUnlockStatus(false, WebUnlockReason.NOT_ON_LOCK_SCREEN, false)
        }
        if (QuizRuntime.isRoundActive()) {
            return WebUnlockStatus(false, WebUnlockReason.QUIZ_ACTIVE, false)
        }
        if (!LocalPolicyRuntime.canBeginParentOverrideFromLockScreen()) {
            return WebUnlockStatus(false, WebUnlockReason.STATE_CHANGED, false)
        }
        return WebUnlockStatus(true, WebUnlockReason.OK, false)
    }

    /**
     * The page's temporary-unlock action. It intentionally does not call [submitPin]: the
     * runtime's lock-screen-only path refuses running sessions and study mode, so the web
     * page cannot end a timer that the TV itself would not end from the lock screen. The
     * proof is shared only after the atomic transition succeeds.
     */
    @Synchronized
    fun unlockFromWeb(pin: String): WebUnlockResult {
        if (!LocalPin.isValid(pin)) return WebUnlockResult.PinInvalid(locked = false)
        val before = webUnlockStatus()
        if (!before.eligible) return WebUnlockResult.Rejected(before.reason)
        when (verifyPin(pin)) {
            PinResult.OK -> Unit
            PinResult.LOCKED_OUT -> return WebUnlockResult.PinInvalid(locked = true)
            PinResult.WRONG, PinResult.NOT_SET -> return WebUnlockResult.PinInvalid(locked = false)
        }
        // Re-check after the (possibly slow) credential check: a session or quiz may have
        // started, or the screen may have gone dark, while the PIN was being verified.
        val after = webUnlockStatus()
        if (!after.eligible) return WebUnlockResult.Rejected(after.reason)
        if (!LocalPolicyRuntime.tryBeginParentOverrideFromLockScreen()) {
            return WebUnlockResult.Rejected(WebUnlockReason.STATE_CHANGED)
        }
        parentAuth.onLockScreenPin(pin, PinResult.OK)
        return WebUnlockResult.Ok
    }

    /**
     * Lock state for the page's single-use action. V45 makes this a parent authorization that
     * runs outside the child plan: rest, a closed window, an exhausted daily quota and an empty
     * timed plan do not block it. The TV must still be in local child mode, showing the lock
     * surface, with no session, study round, study mode or quiz in progress, and the manual app
     * scope must contain at least one timed app. The page only draws the button from this
     * snapshot; [startManualFromWeb] repeats every check after the PIN and the runtime repeats
     * the policy checks atomically.
     */
    @Synchronized
    fun webManualStartStatus(): WebManualStartStatus {
        if (mode != PolicyMode.LOCAL) {
            return WebManualStartStatus(false, WebManualStartReason.NOT_LOCAL)
        }
        val ui = state.value
        if (ui.guardState == GuardStatus.PARENT_OVERRIDE) {
            return WebManualStartStatus(false, WebManualStartReason.ALREADY_UNLOCKED)
        }
        if (!ui.loaded) return WebManualStartStatus(false, WebManualStartReason.NOT_READY)
        if (ui.forceLocked || LocalPolicyRuntime.isForceLocked()) {
            return WebManualStartStatus(false, WebManualStartReason.FORCE_LOCKED)
        }
        if (ui.setupRequired) {
            return WebManualStartStatus(false, WebManualStartReason.SETUP_REQUIRED)
        }
        if (!ui.pinConfigured) {
            return WebManualStartStatus(false, WebManualStartReason.PIN_NOT_SET)
        }
        if (ui.guardState == GuardStatus.STUDY_MODE) {
            return WebManualStartStatus(false, WebManualStartReason.STUDY_MODE)
        }
        if (ui.guardState != GuardStatus.ENFORCING) {
            return WebManualStartStatus(false, WebManualStartReason.NOT_READY)
        }
        if (ui.sessionState == SessionState.ACTIVE) {
            // The manual-start payload is only allowed to carry progress for an out-of-plan
            // timer. Keeping a plan session's countdown out of it also protects older pages.
            val outsidePlan = ui.activeSessionOutsidePlan
            return WebManualStartStatus(
                eligible = false,
                reason = WebManualStartReason.SESSION_ACTIVE,
                remainingSeconds = if (outsidePlan) ui.effectiveRemainingSeconds else 0L,
                outsidePlan = outsidePlan,
            )
        }
        if (ui.sessionState == SessionState.PENDING) {
            return WebManualStartStatus(false, WebManualStartReason.SESSION_PENDING)
        }
        // A focus round occupies the same single-session slot but keeps the guard ENFORCING.
        if (ui.studyRound != null) {
            return WebManualStartStatus(false, WebManualStartReason.SESSION_ACTIVE)
        }
        // V45: the manual timer is a deliberate out-of-plan authorization. Rest, a closed
        // window, an exhausted daily quota and an empty timed plan must not block it. Only the
        // manual app scope and the live surface checks remain; the runtime repeats them.
        val manualScope = manualTimerScope()
            ?: return WebManualStartStatus(false, WebManualStartReason.NOT_READY)
        if (!manualScope.hasTimedApps) {
            return WebManualStartStatus(
                eligible = false,
                reason = if (manualScope.hasApps) {
                    WebManualStartReason.ONLY_UNLIMITED
                } else {
                    WebManualStartReason.NO_TIMED_APPS
                },
            )
        }
        if (!screenInteractive()) {
            return WebManualStartStatus(false, WebManualStartReason.SCREEN_OFF)
        }
        if (!lockSurfaceInFront()) {
            return WebManualStartStatus(false, WebManualStartReason.NOT_ON_LOCK_SCREEN)
        }
        if (QuizRuntime.isRoundActive()) {
            return WebManualStartStatus(false, WebManualStartReason.QUIZ_ACTIVE)
        }
        return WebManualStartStatus(true, WebManualStartReason.OK)
    }

    /**
     * App counts for the parent timer sheet: configured entertainment, unlimited, and — only
     * while the study-reward feature is on — every selected study app. Null when no usable
     * local rules exist yet.
     */
    fun manualTimerScope(): ManualTimerScope? = LocalPolicyRuntime.manualTimerScope()

    /**
     * The page's single-use action. By default it requires the parent PIN every time; the
     * remembered admin token only authenticates the page, never the start. The PIN is checked
     * before and the whole state is checked again afterwards, so a session, rest, mode switch
     * or quiz that begins during the (slow) credential check cannot be bypassed. The final
     * start still goes through the same local manual path as the lock screen.
     *
     * [requirePin] is false only when the parent deliberately turned off the web
     * user-configuration PIN prompts. The page-login/editor checks and every state check stay
     * in place; the quiz page's own start route keeps the default true.
     */
    @Synchronized
    fun startManualFromWeb(
        pin: String,
        minutes: Int,
        requirePin: Boolean = true,
    ): WebManualStartResult {
        if (!ManualSessionLimits.isValidWeb(minutes)) {
            return WebManualStartResult.InvalidDuration
        }
        if (requirePin && !LocalPin.isValid(pin)) {
            return WebManualStartResult.PinInvalid(locked = false)
        }
        val before = webManualStartStatus()
        if (!before.eligible) return WebManualStartResult.Rejected(before.reason)
        if (requirePin) {
            when (verifyPin(pin)) {
                PinResult.OK -> Unit
                PinResult.LOCKED_OUT -> return WebManualStartResult.PinInvalid(locked = true)
                PinResult.WRONG, PinResult.NOT_SET ->
                    return WebManualStartResult.PinInvalid(locked = false)
            }
        }
        val after = webManualStartStatus()
        if (!after.eligible) return WebManualStartResult.Rejected(after.reason)
        // Close the last window before the runtime's atomic admission. A quiz may have started
        // while the PIN was being verified; the final check is still repeated by the caller's
        // status refresh if the admission itself loses a race.
        if (QuizRuntime.isRoundActive()) {
            return WebManualStartResult.Rejected(WebManualStartReason.QUIZ_ACTIVE)
        }
        return when (val started = startLocalManualSession(
            durationSeconds = minutes * 60L,
            allowHostedRule = true,
            outsidePlan = true,
        )) {
            SessionStartResult.Started -> {
                publishCurrent()
                WebManualStartResult.Ok
            }
            is SessionStartResult.Rejected -> {
                publishCurrent()
                val current = webManualStartStatus()
                WebManualStartResult.Rejected(
                    if (current.eligible) webManualReasonFor(started.reason) else current.reason,
                )
            }
            SessionStartResult.Pending -> {
                publishCurrent()
                WebManualStartResult.Rejected(WebManualStartReason.STATE_CHANGED)
            }
        }
    }

    private fun webManualReasonFor(reason: RejectReason): WebManualStartReason = when (reason) {
        RejectReason.GUARD_DISABLED -> WebManualStartReason.NOT_READY
        RejectReason.HOSTED_MANUAL_REMOTE_ONLY -> WebManualStartReason.NOT_LOCAL
        RejectReason.STALE_EPOCH, RejectReason.STALE_VERSION,
        RejectReason.EXPIRED, RejectReason.INVALID_COMMAND,
        RejectReason.INVALID_SCOPE, RejectReason.ROUTE_LIMIT ->
            WebManualStartReason.STATE_CHANGED
        RejectReason.PARENT_OVERRIDE -> WebManualStartReason.ALREADY_UNLOCKED
        RejectReason.FORCE_LOCKED -> WebManualStartReason.FORCE_LOCKED
        RejectReason.BUSY -> WebManualStartReason.SESSION_ACTIVE
        // Remote-only refusals: the local Web start never produces them, but the enum must stay
        // exhaustive. Reuse the closest public state instead of inventing new web copy.
        RejectReason.QUIZ_ACTIVE -> WebManualStartReason.QUIZ_ACTIVE
        RejectReason.STUDY_ACTIVE -> WebManualStartReason.STUDY_MODE
        RejectReason.PENDING_GRANT -> WebManualStartReason.SESSION_PENDING
        RejectReason.FOREGROUND_IN_USE -> WebManualStartReason.SESSION_ACTIVE
        RejectReason.MEMBER_MISMATCH -> WebManualStartReason.STATE_CHANGED
        RejectReason.STATE_UNKNOWN -> WebManualStartReason.STATE_CHANGED
        RejectReason.RESTING -> WebManualStartReason.RESTING
        RejectReason.SCREEN_OFF -> WebManualStartReason.SCREEN_OFF
        RejectReason.OUTSIDE_WINDOW -> WebManualStartReason.OUTSIDE_WINDOW
        RejectReason.DAILY_LIMIT -> WebManualStartReason.DAILY_LIMIT
        RejectReason.NO_TIMED_APPS -> WebManualStartReason.NO_TIMED_APPS
    }

    /**
     * Parent-center password change. Both engines write both PIN stores through TvPinStore, so
     * the next mode switch keeps the same password. The caller is responsible for pushing the
     * new value to the cloud (or marking it pending when offline).
     */
    fun changePin(oldPin: String, newPin: String): Boolean {
        val changed = when (mode) {
            PolicyMode.CLOUD -> if (ruleGuardActive) {
                LocalPolicyRuntime.changePin(oldPin, newPin).also {
                    if (it) PolicyRuntime.reloadPinState()
                }
            } else {
                PolicyRuntime.changePin(oldPin, newPin)
            }
            PolicyMode.LOCAL -> LocalPolicyRuntime.changePin(oldPin, newPin).also {
                if (it) PolicyRuntime.reloadPinState()
            }
            PolicyMode.NONE -> false
        }
        if (changed) parentAuth.onParentVerified(newPin)
        return changed
    }

    /** Remote temporary unlock is only meaningful while the cloud engine owns the guard. */
    fun setTemporaryUnlock(enabled: Boolean, durationMs: Long = 0L): Boolean {
        if (mode != PolicyMode.CLOUD) return false
        if (!enabled) parentAuth.clear()
        if (ruleGuardActive) {
            LocalPolicyRuntime.setTemporaryUnlock(enabled, durationMs)
        } else {
            PolicyRuntime.setTemporaryUnlock(enabled)
        }
        return true
    }

    /**
     * The lock screen's PENDING button. In hosted mode it confirms the locally armed remote
     * grant (the MQTT/REST paths only arm); in redemption mode it starts the legacy record.
     */
    fun startSession(): SessionStartResult = when {
        mode == PolicyMode.CLOUD && ruleGuardActive ->
            LocalPolicyRuntime.confirmRemoteManualSession()
        mode == PolicyMode.CLOUD -> {
            PolicyRuntime.startSession()
            if (PolicyRuntime.isActive()) {
                SessionStartResult.Started
            } else {
                SessionStartResult.Rejected(RejectReason.INVALID_COMMAND)
            }
        }
        else -> SessionStartResult.Rejected(RejectReason.GUARD_DISABLED)
    }

    /**
     * Focus-study entry. [targetPackage] is the entertainment app the child tapped in the
     * unlock-choice route, or null for the direct study tile. It never starts an entertainment
     * session; the runtime starts the reward session only after the round ends.
     *
     * 2026-11-21: hosted rule guard runs the same route as LOCAL mode because the cloud
     * projection carries the parent's complete member configuration. The legacy CLOUD
     * redemption engine still rejects it.
     */
    fun startStudyRound(
        studyPackage: String,
        targetPackage: String?,
        fromStudyMode: Boolean = false,
    ): SessionStartResult {
        if (mode != PolicyMode.LOCAL && !hostedRuleGuardActive()) {
            PolicyFlowTrace.event(
                "study.round.reject",
                "reason" to RejectReason.INVALID_COMMAND,
                "mode" to mode,
                "source" to LocalPolicyRuntime.state.value.source,
                "ruleGuard" to ruleGuardActive,
            )
            return SessionStartResult.Rejected(RejectReason.INVALID_COMMAND)
        }
        val result = LocalPolicyRuntime.startStudyRound(
            studyPackage = studyPackage,
            targetPackage = targetPackage,
            fromStudyMode = fromStudyMode,
        )
        PolicyFlowTrace.event(
            "study.round.entry",
            "study" to studyPackage,
            "target" to (targetPackage ?: "-"),
            "fromStudyMode" to fromStudyMode,
            "result" to result,
        )
        publishCurrent()
        return result
    }

    /**
     * A study launcher tile: the admission starts a timed round and leaves the launcher only
     * when it succeeds. MainActivity calls this before opening the app, so a closed study
     * window or an exhausted study quota cannot open an untimed app.
     */
    fun startStudyFromStudyMode(studyPackage: String): SessionStartResult =
        startStudyRound(studyPackage, targetPackage = null, fromStudyMode = true)

    /** Foreground reporting from the Home guard, used to pause/resume around unlimited apps. */
    fun onForegroundChanged(packageName: String) {
        if (packageName.isBlank()) return
        when (mode) {
            PolicyMode.LOCAL -> LocalPolicyRuntime.onForegroundChanged(packageName)
            PolicyMode.CLOUD -> if (ruleGuardActive) {
                LocalPolicyRuntime.onForegroundChanged(packageName)
            }
            PolicyMode.NONE -> Unit
        }
    }

    /**
     * The guard's foreground source answered but the front app did not change. Keeps the
     * freshness marker used by `start_fruit_session` alive while a child stays in one app.
     */
    fun noteForegroundObserved() {
        when (mode) {
            PolicyMode.LOCAL -> LocalPolicyRuntime.noteForegroundObserved()
            PolicyMode.CLOUD -> if (ruleGuardActive) LocalPolicyRuntime.noteForegroundObserved()
            PolicyMode.NONE -> Unit
        }
    }

    /**
     * Freezes a running focus round. Aerial coming back to the front, screen off and a launch the
     * study app never covered all call this; only 继续学习 resumes it.
     */
    fun pauseStudyRound(reason: String): Boolean {
        if (mode != PolicyMode.LOCAL && !hostedRuleGuardActive()) return false
        val paused = LocalPolicyRuntime.pauseStudyRound(reason)
        if (paused) {
            PolicyFlowTrace.event("study.round.pause.entry", "reason" to reason, "mode" to mode)
            publishCurrent()
        }
        return paused
    }

    /** Child-confirmed resume from the focus desktop. Re-checks the window and quota. */
    fun resumeStudyRound(): SessionStartResult {
        if (mode != PolicyMode.LOCAL && !hostedRuleGuardActive()) {
            PolicyFlowTrace.event(
                "study.round.resume.reject",
                "reason" to RejectReason.INVALID_COMMAND,
                "mode" to mode,
                "source" to LocalPolicyRuntime.state.value.source,
            )
            return SessionStartResult.Rejected(RejectReason.INVALID_COMMAND)
        }
        val result = LocalPolicyRuntime.resumeStudyRound()
        PolicyFlowTrace.event("study.round.resume.entry", "result" to result)
        publishCurrent()
        return result
    }

    /** Leaves a focus round without a reward. Idempotent. */
    fun cancelStudyRound(
        reason: String,
        bringHome: Boolean = false,
        applyRest: Boolean = false,
    ): Boolean {
        if (mode != PolicyMode.LOCAL && !hostedRuleGuardActive()) return false
        val canceled = LocalPolicyRuntime.cancelStudyRound(reason, bringHome, applyRest)
        if (canceled) {
            PolicyFlowTrace.event(
                "study.round.cancel.entry",
                "reason" to reason,
                "bringHome" to bringHome,
                "rest" to applyRest,
            )
            publishCurrent()
        }
        return canceled
    }

    /**
     * Parent-confirmed local manual start; the caller already verified the parent PIN.
     * [allowHostedRule] is set by the lock-screen picker and the local parent web page: the
     * V10 hosted rule guard accepts a local start in manual mode, while legacy boundaries
     * (REDEEM, migration and quiz rewards) keep the old local-only behaviour.
     *
     * [outsidePlan] is V45's parent Web timer: a plan-exempt authorization that uses the manual
     * app scope and never writes the daily ledger, route counts or rest. The TV lock-screen
     * picker keeps the in-plan default.
     */
    fun startLocalManualSession(
        durationSeconds: Long,
        expiresAtEpochMs: Long? = null,
        allowHostedRule: Boolean = false,
        outsidePlan: Boolean = false,
    ): SessionStartResult = when {
        mode == PolicyMode.LOCAL ->
            LocalPolicyRuntime.startManualSession(durationSeconds, expiresAtEpochMs, outsidePlan)
        mode == PolicyMode.CLOUD && allowHostedRule && ruleGuardActive &&
            LocalPolicyRuntime.state.value.source == PolicySource.HOSTED ->
            LocalPolicyRuntime.startManualSession(durationSeconds, expiresAtEpochMs, outsidePlan)
        else -> SessionStartResult.Rejected(RejectReason.HOSTED_MANUAL_REMOTE_ONLY)
    }

    /**
     * Garden "single session" (2026-11-21). The orchard page replaces the TV's own parent Web
     * timer, so this aligns the cloud active member with the selected child and then calls
     * [startLocalManualSession] — the exact runtime entry the TV picker and the parent Web page
     * use. There is no second execution chain: the cloud only supplies the member and duration.
     *
     * <p>Runs off the MQTT callback thread (the caller launches a coroutine) because the member
     * switch needs HTTP and a config fetch.
     */
    suspend fun startRemoteSingleSession(
        durationMinutes: Int,
        memberId: Long,
    ): RemoteSingleSessionResult {
        if (durationMinutes < SINGLE_SESSION_MIN_MINUTES ||
            durationMinutes > SINGLE_SESSION_MAX_MINUTES
        ) {
            return remoteSingleSessionRejected("duration", "minutes" to durationMinutes)
        }
        if (memberId <= 0L) {
            return remoteSingleSessionRejected("member")
        }
        if (!hostedRuleGuardActive()) {
            PolicyFlowTrace.event(
                "remote.single.reject",
                "reason" to "notHosted",
                "minutes" to durationMinutes,
                "memberId" to memberId,
                "mode" to mode,
                "source" to LocalPolicyRuntime.state.value.source,
                "ruleGuard" to ruleGuardActive,
                "activation" to LocalPolicyRuntime.state.value.activation,
            )
            // The garden projection only reaches the TV in hosted rule mode; LOCAL mode has its
            // own identity model, so a member-scoped timer must not be guessed into it.
            return RemoteSingleSessionResult(
                false,
                "电视当前不是云端托管模式，请在电视上切换到云端模式后再试",
            )
        }
        val before = PolicyRuntime.state.value
        if (before.deviceNo.isBlank()) {
            return remoteSingleSessionRejected("unbound")
        }
        if (before.cloudActiveMemberId != memberId) {
            val switched = PolicyCloud.switchActiveMember(before.deviceNo, memberId)
            if (switched.isFailure) {
                val error = switched.exceptionOrNull()
                PolicyFlowTrace.event(
                    "remote.single.reject",
                    "reason" to "switchMember",
                    "memberId" to memberId,
                    "detail" to (error?.let { PolicyCloud.errorDetail(it) } ?: "-"),
                )
                val message = error?.let { PolicyCloud.businessMessage(it) }
                    ?: "切换电视当前用户失败，请稍后重试"
                return RemoteSingleSessionResult(false, message)
            }
            PolicyRuntime.requestSync()
        }
        // Also when the member already matches, the last projection may belong to a switch the
        // TV just made locally (cloudActiveMemberId updates before the rule fetch completes).
        // Starting with the previous child's scope would grant the wrong apps, so wait for the
        // rule set this snapshot will install; an applied snapshot passes immediately.
        val aligned = withTimeoutOrNull(SINGLE_SESSION_SYNC_TIMEOUT_MS) {
            while (PolicyRuntime.state.value.cloudActiveMemberId != memberId) {
                delay(SINGLE_SESSION_SYNC_POLL_MS)
                // A switch that landed while a fetch was in flight needs one more pull.
                PolicyRuntime.requestSync()
            }
            // onCloudMembers is published before onRemotePolicy; wait for the projected rule
            // set too, so the timer starts with this child's app scope, not the previous one.
            var expected = expectedRemoteRuleSets()
            while (expected != null && LocalPolicyRuntime.currentRuleSets != expected) {
                delay(SINGLE_SESSION_SYNC_POLL_MS)
                PolicyRuntime.requestSync()
                expected = expectedRemoteRuleSets()
            }
            true
        } ?: false
        if (!aligned) {
            PolicyFlowTrace.event(
                "remote.single.reject",
                "reason" to "syncTimeout",
                "memberId" to memberId,
                "active" to PolicyRuntime.state.value.cloudActiveMemberId,
            )
            return RemoteSingleSessionResult(false, "电视还没同步到这个用户的配置，请稍后重试")
        }
        val seconds = durationMinutes.toLong() * 60L
        // outsidePlan = the same plan-exempt parent timer as the TV picker / local Web page.
        val result = startLocalManualSession(
            durationSeconds = seconds,
            allowHostedRule = true,
            outsidePlan = true,
        )
        val ok = result !is SessionStartResult.Rejected
        PolicyFlowTrace.event(
            "remote.single.result",
            "minutes" to durationMinutes,
            "memberId" to memberId,
            "result" to result,
            "ok" to ok,
        )
        if (ok) publishCurrent()
        return when (result) {
            SessionStartResult.Started ->
                RemoteSingleSessionResult(true, "已在电视上开始 $durationMinutes 分钟计时")
            SessionStartResult.Pending ->
                RemoteSingleSessionResult(true, "已发送到电视，请在电视上确认开始")
            is SessionStartResult.Rejected ->
                RemoteSingleSessionResult(false, remoteSingleSessionRejectMessage(result.reason))
        }
    }

    /** The rule set the remote collector will install for the current snapshot. */
    private fun expectedRemoteRuleSets(): LocalRuleSets? {
        val remote = PolicyRuntime.remotePolicy.value ?: return null
        return (remote.ruleSets ?: LocalRuleSets.from(remote.rules))
            .preservingDeviceFieldsFrom(
                LocalPolicyRuntime.currentRuleSets,
                remote.memberScopedFields,
            )
    }

    private fun remoteSingleSessionRejected(
        reason: String,
        vararg extras: Pair<String, Any?>,
    ): RemoteSingleSessionResult {
        PolicyFlowTrace.event("remote.single.reject", "reason" to reason, *extras)
        return RemoteSingleSessionResult(
            false,
            when (reason) {
                "duration" -> "单次计时需要在 1-180 分钟之间"
                "member" -> "请先选择要计时的用户"
                "unbound" -> "电视还没有绑定家庭，请先在家长端里完成绑定"
                else -> "电视当前无法开始计时"
            },
        )
    }

    /** Human text for every admission result; the orchard page shows it without changes. */
    private fun remoteSingleSessionRejectMessage(reason: RejectReason): String = when (reason) {
        RejectReason.GUARD_DISABLED -> "电视的儿童模式当前没有运行，请先在电视上进入儿童模式"
        RejectReason.BUSY -> "电视正在使用中，等当前计时结束后再试"
        RejectReason.SCREEN_OFF -> "电视屏幕已关闭，请点亮电视后再试"
        RejectReason.PARENT_OVERRIDE -> "电视当前处于家长临时解锁状态，请结束后再试"
        RejectReason.FORCE_LOCKED -> "电视正在强制锁屏，解除后再试"
        RejectReason.RESTING -> "电视还在休息时间，暂时不能开始计时"
        RejectReason.OUTSIDE_WINDOW -> "当前不在可用时段，暂时不能开始计时"
        RejectReason.DAILY_LIMIT -> "今天的娱乐额度已经用完了"
        RejectReason.ROUTE_LIMIT -> "今天的解锁次数已经用完了"
        RejectReason.EXPIRED -> "这次计时请求已经过期，请重试"
        RejectReason.STALE_EPOCH, RejectReason.STALE_VERSION ->
            "电视上的配置刚刚更新过，请重试"
        RejectReason.NO_TIMED_APPS, RejectReason.INVALID_SCOPE ->
            "这台电视上没有可计时的娱乐应用，请先在配置里添加"
        RejectReason.HOSTED_MANUAL_REMOTE_ONLY -> "电视当前不允许远程计时"
        RejectReason.INVALID_COMMAND -> "电视当前配置不允许开始计时"
        RejectReason.QUIZ_ACTIVE -> "电视正在答题闯关，等本轮结束后再试"
        RejectReason.STUDY_ACTIVE -> "电视正在专注学习，等学习结束后再试"
        RejectReason.PENDING_GRANT -> "电视上还有一次待开始的授权，请先处理后再试"
        RejectReason.FOREGROUND_IN_USE -> "电视上正在使用其他应用，请先退出到桌面再试"
        RejectReason.MEMBER_MISMATCH -> "电视当前登录的不是这个用户，请先在电视上切换用户"
        RejectReason.STATE_UNKNOWN -> "电视状态还没同步，请稍后再试"
    }

    /**
     * Child-started direct session. The hosted rule guard runs the same route: the cloud
     * projection carries the parent's direct-start switch, watch duration and daily count.
     * The legacy CLOUD redemption engine keeps rejecting it.
     */
    fun startLocalDirectSession(): SessionStartResult {
        if (mode != PolicyMode.LOCAL && !hostedRuleGuardActive()) {
            PolicyFlowTrace.event(
                "session.direct.reject",
                "reason" to RejectReason.INVALID_COMMAND,
                "mode" to mode,
                "source" to LocalPolicyRuntime.state.value.source,
            )
            return SessionStartResult.Rejected(RejectReason.INVALID_COMMAND)
        }
        val result = LocalPolicyRuntime.startDirectSession()
        PolicyFlowTrace.event("session.direct.entry", "mode" to mode, "result" to result)
        if (result !is SessionStartResult.Rejected) publishCurrent()
        return result
    }

    /**
     * V44 child quiz route. The report shows [localQuizGrantSeconds]; this start repeats the
     * same planner calculation inside the runtime, so the count/cap/quota can never be bypassed
     * by the UI. Hosted rules use the same route; the legacy CLOUD redemption engine keeps the
     * historical manual path unchanged.
     */
    fun startLocalQuizSession(earnedSeconds: Long): SessionStartResult = when {
        mode == PolicyMode.LOCAL || hostedRuleGuardActive() -> {
            val result = LocalPolicyRuntime.startQuizRewardSession(earnedSeconds)
            PolicyFlowTrace.event(
                "session.quiz.entry",
                "earned" to earnedSeconds,
                "mode" to mode,
                "result" to result,
            )
            if (result !is SessionStartResult.Rejected) publishCurrent()
            result
        }
        else -> startLocalManualSession(earnedSeconds)
    }

    /**
     * V58 LOCAL fruit exchange. The child already chose a whole-fruit count in the wheel; the
     * runtime re-reads the account, re-runs the V44 planner and debits before the session starts.
     * HOSTED has its own account system and is rejected here rather than guessed from LOCAL data.
     */
    fun startLocalFruitSession(fruits: Int, title: String): SessionStartResult {
        if (mode != PolicyMode.LOCAL) {
            PolicyFlowTrace.event(
                "session.fruit.reject",
                "reason" to "notLocal",
                "mode" to mode,
                "fruits" to fruits,
            )
            return SessionStartResult.Rejected(RejectReason.INVALID_COMMAND)
        }
        val result = LocalPolicyRuntime.startFruitSession(fruits, title)
        PolicyFlowTrace.event(
            "session.fruit.entry",
            "fruits" to fruits,
            "result" to result,
        )
        if (result !is SessionStartResult.Rejected) publishCurrent()
        return result
    }

    /**
     * V58 hosted fruit: pull the orchard's live context for the active child and project it
     * into the HOSTED cache. A failure keeps the previous projection (the wheel just stays on
     * the last known values) instead of showing an empty account.
     */
    fun refreshHostedFruitFacts(onDone: ((Boolean) -> Unit)? = null) {
        if (mode != PolicyMode.CLOUD || !hostedRuleGuardActive()) {
            // The lock screen asks as soon as it composes; on a cold start that can happen a
            // frame before the hosted guard finishes attaching. Trace the refusal so a missing
            // wheel is diagnosable instead of silently empty.
            PolicyFlowTrace.event(
                "fruit.context.skip",
                "stage" to "guard",
                "mode" to mode.name,
                "ruleGuard" to ruleGuardActive,
                "source" to LocalPolicyRuntime.state.value.source.name,
            )
            onDone?.invoke(false)
            return
        }
        val before = PolicyRuntime.state.value
        val memberId = before.cloudActiveMemberId ?: 0L
        val deviceNo = before.deviceNo
        if (memberId <= 0L || deviceNo.isBlank()) {
            PolicyFlowTrace.event(
                "fruit.context.skip",
                "stage" to "identity",
                "member" to memberId,
                "deviceBlank" to deviceNo.isBlank(),
            )
            onDone?.invoke(false)
            return
        }
        PolicyFlowTrace.event("fruit.context.start", "member" to memberId)
        scope.launch {
            val result = PolicyCloud.fetchFruitUnlockContext(deviceNo, memberId)
            withContext(Dispatchers.Main) {
                val live = PolicyRuntime.state.value
                val stillCurrent = mode == PolicyMode.CLOUD &&
                    live.cloudActiveMemberId == memberId
                val context = result.getOrNull()
                val applied = stillCurrent && context != null &&
                    LocalPolicyRuntime.setHostedFruitFacts(
                        HostedFruitFacts(
                            memberId = memberId,
                            featureEnabled = context.featureEnabled,
                            routeEnabled = context.routeEnabled,
                            exchangeRateMinutesPerFruit = context.exchangeRate,
                            balanceType = context.balanceType,
                            balanceTypeLabel = context.balanceTypeLabel,
                            availableFruitHundredths = context.availableFruitHundredths,
                            maxFruits = context.maxWholeFruits,
                            dailyRemaining = context.dailyRemaining,
                            blockers = context.blockers,
                            fetchedAtEpochMs = System.currentTimeMillis(),
                        ),
                    )
                if (applied) publishCurrent()
                PolicyFlowTrace.event(
                    "fruit.context",
                    "memberId" to memberId,
                    "ok" to result.isSuccess,
                    "applied" to applied,
                    "feature" to (context?.featureEnabled == true),
                    "route" to (context?.routeEnabled == true),
                    "rate" to (context?.exchangeRate ?: 0),
                    "available" to (context?.availableFruitHundredths ?: 0L),
                    "max" to (context?.maxWholeFruits ?: 0),
                    "daily" to (context?.dailyRemaining ?: -2),
                    "account" to (context?.balanceType?.takeIf { it.isNotEmpty() } ?: "-"),
                    "blockers" to (context?.blockers?.size ?: -1),
                    "firstBlocker" to (context?.blockers?.firstOrNull()?.take(80) ?: "-"),
                    "error" to (result.exceptionOrNull()?.let { PolicyCloud.errorDetail(it) } ?: "-"),
                )
                onDone?.invoke(applied)
            }
        }
    }

    /**
     * V58 hosted fruit: the child confirmed the wheel; the orchard debits the cloud account and
     * starts this TV's timer over MQTT inside one transaction. The TV records the dispatch it
     * expects first, and the MQTT handler starts that one without asking for a second
     * confirmation. A refused start ACKs false, which makes the backend roll the fruit back.
     */
    fun startHostedFruitSession(
        fruits: Int,
        onResult: (HostedFruitExchangeResult) -> Unit,
    ) {
        val main = Handler(Looper.getMainLooper())
        val finish = { result: HostedFruitExchangeResult -> main.post { onResult(result) } }
        if (mode != PolicyMode.CLOUD || !hostedRuleGuardActive()) {
            finish(HostedFruitExchangeResult(false, null))
            return
        }
        val before = PolicyRuntime.state.value
        val memberId = before.cloudActiveMemberId ?: 0L
        val deviceNo = before.deviceNo
        val facts = LocalPolicyRuntime.currentHostedFruitFacts()
        val rate = facts?.exchangeRateMinutesPerFruit ?: 0
        val usable = facts != null &&
            facts.routeEnabled &&
            facts.memberId == memberId &&
            memberId > 0L &&
            deviceNo.isNotBlank() &&
            rate in 1..60 &&
            fruits in 1..facts.maxFruits
        if (!usable) {
            PolicyFlowTrace.event(
                "fruit.start.reject",
                "reason" to "staleContext",
                "fruits" to fruits,
                "member" to memberId,
                "rate" to rate,
                "max" to (facts?.maxFruits ?: -1),
            )
            finish(HostedFruitExchangeResult(false, null))
            return
        }
        if (!fruitExchangeInFlight.compareAndSet(false, true)) {
            finish(HostedFruitExchangeResult(false, null))
            return
        }
        val durationSeconds = fruits.toLong() * rate * 60L
        val expectation = FruitDispatchExpectation(
            memberId = memberId,
            durationSeconds = durationSeconds,
            expiresAtEpochMs = System.currentTimeMillis() + FRUIT_DISPATCH_WINDOW_MS,
        )
        fruitDispatchExpectation = expectation
        val batchUid = fruitBatchUid(deviceNo, memberId, fruits)
        PolicyFlowTrace.event(
            "fruit.start.request",
            "fruits" to fruits,
            "rate" to rate,
            "duration" to durationSeconds,
            "member" to memberId,
        )
        scope.launch {
            val result = PolicyCloud.executeFruitUnlock(deviceNo, memberId, batchUid, fruits)
            val error = result.exceptionOrNull()
            // The request is over: any dispatch that has not arrived by now belongs to a
            // rolled-back transaction and must not start a session.
            val pending = fruitDispatchExpectation
            if (pending != null && pending.memberId == memberId &&
                pending.durationSeconds == durationSeconds
            ) {
                fruitDispatchExpectation = null
            }
            fruitExchangeInFlight.set(false)
            val businessRejected = error != null && PolicyCloud.isServerRejection(error)
            if (error == null || businessRejected) {
                clearFruitBatch(deviceNo, memberId, fruits)
            }
            PolicyFlowTrace.event(
                "fruit.start.result",
                "ok" to result.isSuccess,
                "rejected" to businessRejected,
                "duration" to durationSeconds,
                "message" to (result.getOrNull()?.message?.isNotEmpty() == true),
                "error" to (error?.let { PolicyCloud.errorDetail(it) } ?: "-"),
            )
            withContext(Dispatchers.Main) {
                if (result.isSuccess) {
                    finish(HostedFruitExchangeResult(true, result.getOrNull()?.message))
                } else {
                    finish(
                        HostedFruitExchangeResult(
                            false,
                            error?.let { PolicyCloud.businessMessage(it) },
                            membershipLimit = error != null &&
                                PolicyCloud.isMembershipLimit(error),
                        ),
                    )
                }
            }
            refreshHostedFruitFacts()
        }
    }

    /**
     * True exactly once for the record-less `start_session` this TV requested itself. A dispatch
     * that does not match the pending expectation (a parent-issued start racing in, or a late
     * delivery after the request failed) keeps the normal PENDING gate.
     */
    fun consumeHostedFruitDispatch(durationSeconds: Long): Boolean {
        if (mode != PolicyMode.CLOUD || !ruleGuardActive) return false
        if (durationSeconds <= 0L) return false
        val expectation = fruitDispatchExpectation ?: return false
        if (System.currentTimeMillis() > expectation.expiresAtEpochMs) {
            fruitDispatchExpectation = null
            return false
        }
        if (expectation.durationSeconds != durationSeconds) return false
        fruitDispatchExpectation = null
        return true
    }

    private fun fruitBatchUid(deviceNo: String, memberId: Long, fruits: Int): String {
        val nowMs = System.currentTimeMillis()
        synchronized(fruitBatches) {
            fruitBatches.values.removeAll { nowMs - it.createdAtMs > FRUIT_BATCH_TTL_MS }
            val key = "$deviceNo|$memberId"
            val existing = fruitBatches[key]
            // Reuse the key only for an identical amount still inside the retry window; a
            // different amount is a different submission and must not inherit the old UID.
            if (existing != null && existing.fruits == fruits) return existing.uid
            val uid = "tvf" + UUID.randomUUID().toString().replace("-", "").take(24)
            fruitBatches[key] = FruitBatch(uid, fruits, nowMs)
            return uid
        }
    }

    private fun clearFruitBatch(deviceNo: String, memberId: Long, fruits: Int) {
        synchronized(fruitBatches) {
            val key = "$deviceNo|$memberId"
            if (fruitBatches[key]?.fruits == fruits) fruitBatches.remove(key)
        }
    }

    /** The exact quiz grant the report must display, in seconds; null outside rule modes. */
    fun localQuizGrantSeconds(earnedSeconds: Long): Long? = when {
        mode == PolicyMode.LOCAL || hostedRuleGuardActive() ->
            LocalPolicyRuntime.quizGrantSeconds(earnedSeconds)
        else -> null
    }

    /** Grant plus the cap/quota ceilings used by the group-end extra-practice dialog. */
    fun localQuizGrantProjection(earnedSeconds: Long): LocalPolicyRuntime.QuizGrantProjection? =
        when {
            mode == PolicyMode.LOCAL || hostedRuleGuardActive() ->
                LocalPolicyRuntime.quizGrantProjection(earnedSeconds)
            else -> null
        }

    /**
     * Hosted control-plane start. The caller (command admission) has already verified TV
     * presence, the signed envelope and the command TTL; the executor repeats every policy check
     * locally against the cached config and epoch.
     */
    fun startRemoteManualSession(
        durationSeconds: Long,
        expectedEpoch: Long,
        allowedPackages: Set<String>?,
        expiresAtEpochMs: Long? = null,
        recordId: Int = 0,
        autoStart: Boolean = false,
    ): SessionStartResult {
        if (mode != PolicyMode.CLOUD || !ruleGuardActive) {
            return SessionStartResult.Rejected(RejectReason.GUARD_DISABLED)
        }
        val wasPending = LocalPolicyRuntime.state.value.sessionState == SessionState.PENDING
        val result = LocalPolicyRuntime.startRemoteManualSession(
            durationSeconds = durationSeconds,
            expectedEpoch = expectedEpoch,
            allowedPackages = allowedPackages,
            expiresAtEpochMs = expiresAtEpochMs,
            recordId = recordId,
            autoStart = autoStart,
        )
        if (!wasPending && result is SessionStartResult.Pending) PolicyRuntime.bringHome()
        publishCurrent()
        return result
    }

    /**
     * Uniapp fruit exchange: start immediately when the TV is idle, with no lock-screen
     * confirmation. The MQTT envelope is already verified; the runtime repeats every policy
     * check and returns a reason when the TV is busy.
     */
    fun startRemoteFruitSession(
        durationSeconds: Long,
        expectedEpoch: Long,
        allowedPackages: Set<String>?,
        expiresAtEpochMs: Long? = null,
        memberId: Long,
    ): SessionStartResult {
        if (mode != PolicyMode.CLOUD || !ruleGuardActive) {
            return SessionStartResult.Rejected(RejectReason.GUARD_DISABLED)
        }
        val result = LocalPolicyRuntime.startRemoteFruitSession(
            durationSeconds = durationSeconds,
            expectedEpoch = expectedEpoch,
            allowedPackages = allowedPackages,
            expiresAtEpochMs = expiresAtEpochMs,
            memberId = memberId,
        )
        publishCurrent()
        return result
    }

    /** MQTT cancel_session while the hosted grant is still waiting for the child. */
    fun cancelRemoteSession(commandRecordId: Int): Boolean {
        if (mode != PolicyMode.CLOUD) return false
        if (!ruleGuardActive) return PolicyRuntime.onRemoteCancel(commandRecordId)
        val canceled = LocalPolicyRuntime.cancelRemotePending(commandRecordId)
        if (canceled) publishCurrent()
        return canceled
    }

    /**
     * Hosted SetActivation. Execution is manual-only now, so the command is accepted only when
     * it still matches the current config version and policy epoch. An AUTO command never
     * reaches here: MQTT parsing rejects it.
     */
    fun applyRemoteActivation(
        activation: Activation,
        expectedVersion: Long,
        expectedEpoch: Long,
    ): Boolean {
        if (mode != PolicyMode.CLOUD || !ruleGuardActive) return false
        val remote = PolicyRuntime.remotePolicy.value ?: return false
        if (expectedVersion != remote.configVersion) return false
        if (expectedEpoch != LocalPolicyRuntime.state.value.policyEpoch) return false
        PolicyFlowTrace.event(
            "remote.activation.apply",
            "via" to "command",
            "version" to expectedVersion,
            "activation" to activation,
        )
        return true
    }

    /** Hosted StopSession: either a running segment or a grant still waiting for the child. */
    fun stopRemoteSession(commandRecordId: Int = 0): Boolean {
        if (mode != PolicyMode.CLOUD || !ruleGuardActive) return false
        val stopped = LocalPolicyRuntime.stopRemoteSessionByParent(commandRecordId)
        if (stopped) publishCurrent()
        return stopped
    }

    /**
     * Child action from the TV control center. This is a rule-session action only; the old
     * redemption session keeps its parent-start/stop path.
     */
    fun endSessionByUser(): Boolean {
        val ruleSessionActive = mode == PolicyMode.LOCAL ||
            (mode == PolicyMode.CLOUD && ruleGuardActive)
        if (!ruleSessionActive || !LocalPolicyRuntime.isActive) return false
        val ended = LocalPolicyRuntime.endSessionByUser()
        if (ended) publishCurrent()
        return ended
    }

    /**
     * Web control: temporarily hand the TV to the parent from any child-mode subflow.
     *
     * This is intentionally not the lock-screen unlock path. It ends a running session and
     * skips that segment's rest, clears a quiz round without paying its reward, and leaves a
     * pending remote grant in place. Repeating it while already overridden is a no-op and must
     * not extend the override deadline. Returns false when there was nothing to change.
     */
    @Synchronized
    fun takeOverFromWeb(): Boolean {
        if (mode != PolicyMode.LOCAL) return false
        if (LocalPolicyRuntime.isForceLocked()) return false
        if (state.value.guardState == GuardStatus.PARENT_OVERRIDE) return false
        // Clear a live round before the guard moves. If the round's review thread wins the
        // race, the runtime admission below still refuses a reward under PARENT_OVERRIDE.
        QuizChallenge.abandon()
        LocalPolicyRuntime.beginParentOverride()
        publishCurrent()
        return true
    }

    /** Web control: leave the parent override and return to the normal child guard. */
    @Synchronized
    fun enterChildModeFromWeb(): Boolean {
        if (mode != PolicyMode.LOCAL) return false
        if (LocalPolicyRuntime.isForceLocked()) return false
        if (state.value.guardState != GuardStatus.PARENT_OVERRIDE) return false
        resumeChildGuard()
        // resumeChildGuard() delegates to onScreenOff(), whose runtime publishes on its own
        // thread; mirror it here so the HTTP response already carries the restored state.
        publishCurrent()
        return true
    }

    /**
     * Web control: the child's "exit timer" action. It keeps the used time and follows the
     * normal USER_EXIT path, which starts the configured rest instead of skipping it.
     */
    @Synchronized
    fun stopTimerFromWeb(): Boolean {
        if (mode != PolicyMode.LOCAL) return false
        if (LocalPolicyRuntime.isForceLocked()) return false
        if (LocalPolicyRuntime.state.value.sessionState != SessionState.ACTIVE) return false
        val ended = LocalPolicyRuntime.endSessionByUser()
        if (ended) publishCurrent()
        return ended
    }

    /** True while a force lock is the active parent surface in the current guard. */
    fun forceLockActive(): Boolean = when {
        mode == PolicyMode.LOCAL -> LocalPolicyRuntime.isForceLocked()
        mode == PolicyMode.CLOUD -> ruleGuardActive && LocalPolicyRuntime.isForceLocked()
        else -> false
    }

    /**
     * Web control: start the LOCAL force lock. The lease is written before any exit so every
     * admission path is already closed when the quiz/round/session is torn down. A valid lease
     * is never extended; the caller receives [ForceLockStartResult.AlreadyActive] instead.
     */
    @Synchronized
    fun beginForceLockFromWeb(minutes: Int): ForceLockStartResult {
        if (mode == PolicyMode.NONE) {
            return ForceLockStartResult.Rejected(ForceLockRejectReason.NOT_CHILD_MODE)
        }
        if (mode != PolicyMode.LOCAL) {
            return ForceLockStartResult.Rejected(ForceLockRejectReason.NOT_LOCAL)
        }
        return when (val result = LocalPolicyRuntime.beginForceLock(minutes)) {
            ForceLockStartResult.Started -> {
                reconcileForceLockExits()
                // The forced surface is always Aerial's dedicated page, never a background app
                // that happened to be in front when the parent pressed the button.
                PolicyRuntime.bringHome()
                publishCurrent()
                result
            }
            ForceLockStartResult.AlreadyActive -> result
            is ForceLockStartResult.Rejected -> result
        }
    }

    /** Web control: end the LOCAL force lock. It restores no quiz, study round or timer. */
    @Synchronized
    fun cancelForceLockFromWeb(): Boolean {
        if (mode != PolicyMode.LOCAL) return false
        val cancelled = LocalPolicyRuntime.cancelForceLock(ForceLockEndReason.USER_CANCEL)
        if (cancelled) publishCurrent()
        return cancelled
    }

    /**
     * Phone/MQTT control: start a hosted force lock. The signed command is the parent proof, so
     * the local Web PIN is not required; the executor still requires a child-mode guard phase,
     * and a temporary unlock is superseded the same way as on the local path. The lease is
     * written before the exits, exactly like the LOCAL path.
     */
    @Synchronized
    fun beginForceLockFromRemote(minutes: Int): ForceLockStartResult {
        if (mode != PolicyMode.CLOUD || !ruleGuardActive) {
            return ForceLockStartResult.Rejected(ForceLockRejectReason.NOT_CHILD_MODE)
        }
        return when (val result = LocalPolicyRuntime.beginForceLock(minutes, remote = true)) {
            ForceLockStartResult.Started -> {
                reconcileForceLockExits()
                PolicyRuntime.bringHome()
                publishCurrent()
                result
            }
            ForceLockStartResult.AlreadyActive -> {
                publishCurrent()
                result
            }
            is ForceLockStartResult.Rejected -> result
        }
    }

    /**
     * Phone/MQTT control: end the hosted force lease. Idempotent: a stale phone button that
     * arrives after natural expiry still gets an accepted ACK, and an explicit unlock report
     * clears a device row that missed the expiry transition.
     */
    @Synchronized
    fun cancelForceLockFromRemote(): Boolean {
        if (mode != PolicyMode.CLOUD || !ruleGuardActive) return false
        LocalPolicyRuntime.cancelForceLock(ForceLockEndReason.USER_CANCEL)
        publishCurrent()
        return true
    }

    /**
     * The local half of the force-lock entry, also used after startup when the process died
     * between the lease write and these exits. Every call is idempotent.
     */
    private fun reconcileForceLockExits() {
        QuizChallenge.abandon()
        LocalPolicyRuntime.cancelStudyRound("FORCE_LOCK", bringHome = false)
        LocalPolicyRuntime.endSessionForForceLock()
        // The runtime also ends the temporary unlock when it writes the lease; this covers a
        // process death between that write and the guard update. It is a no-op otherwise.
        LocalPolicyRuntime.endParentOverride()
        LocalPolicyRuntime.exitStudyMode()
        LockLaunchPermit.clearAll()
    }

    /**
     * Startup reconciliation: an active lease must hide any quiz/session/round restored from
     * disk, and an expired lease still proves the parent wanted those activities ended.
     */
    private fun reconcileForceLockAtStartup() {
        val ruleGuard = mode == PolicyMode.LOCAL ||
            (mode == PolicyMode.CLOUD && ruleGuardActive)
        if (!ruleGuard) return
        val interrupted = LocalPolicyRuntime.consumeForceLockInterruptedAtStartup()
        if (!interrupted && !LocalPolicyRuntime.isForceLocked()) return
        reconcileForceLockExits()
        if (LocalPolicyRuntime.isForceLocked()) PolicyRuntime.bringHome()
        _state.value = currentEngineState()
    }

    /** Live quiz state for the control page. Refreshes the lightweight persisted snapshot. */
    fun quizRoundActive(): Boolean = QuizRuntime.isRoundActive()

    /**
     * Values that make a confirmation token single-use for the exact guard/session/quiz it was
     * issued against. Countdowns are deliberately absent: a token remains valid while the same
     * timer runs, but a new timer or a quiz round transition changes the string.
     */
    fun controlStateFingerprint(): String {
        val ui = state.value
        val quiz = QuizRuntime.state.value.session
        val quizPart = quiz?.let {
            "${it.id}:${it.status.name}:${it.run?.startedAt ?: 0L}"
        } ?: "none"
        return listOf(
            ui.mode.name,
            ui.guardState.name,
            ui.sessionState.name,
            ui.activation.name,
            ui.lockReason.name,
            ui.studyModeActive.toString(),
            LocalPolicyRuntime.activeSessionStartedAtEpochMs().toString(),
            LocalPolicyRuntime.forceLockFingerprint(),
            quizPart,
        ).joinToString("|")
    }

    /**
     * Study mode is an access state entered from the lock-screen overlay. The lock screen shows
     * the entry in every mode, so the redemption engine needs one too instead of delegating only
     * to the hosted/local rule executor.
     */
    fun enterStudyMode(): Boolean {
        val entered = when (mode) {
            PolicyMode.CLOUD -> if (ruleGuardActive) {
                LocalPolicyRuntime.enterStudyMode()
            } else {
                PolicyRuntime.enterStudyMode()
            }
            PolicyMode.LOCAL -> LocalPolicyRuntime.enterStudyMode()
            PolicyMode.NONE -> false
        }
        if (entered) publishCurrent()
        return entered
    }

    fun exitStudyMode() {
        val exited = when {
            LocalPolicyRuntime.isStudyMode() -> {
                LocalPolicyRuntime.exitStudyMode()
                true
            }
            PolicyRuntime.isStudyMode() -> {
                PolicyRuntime.exitStudyMode()
                true
            }
            else -> false
        }
        if (exited) publishCurrent()
    }

    /**
     * Parent chose to return to the child guard without turning the screen off. It follows the
     * same lifecycle as standby: the temporary unlock ends and its PIN proof is dropped. Guarded
     * so a stray call can never pause a running child session or leave study mode.
     */
    fun resumeChildGuard() {
        if (state.value.guardState != GuardStatus.PARENT_OVERRIDE) return
        onScreenOff()
    }

    fun onScreenOff() {
        // Only the temporary-unlock proof expires with the guard. The web parent center is
        // authenticated by the normal quiz parent login in V29, so a screen-off no longer
        // logs the web page out.
        parentAuth.clear()
        when (mode) {
            PolicyMode.CLOUD -> if (ruleGuardActive) {
                LocalPolicyRuntime.onScreenOff()
            } else {
                PolicyRuntime.onScreenOff()
            }
            PolicyMode.LOCAL -> LocalPolicyRuntime.onScreenOff()
            PolicyMode.NONE -> Unit
        }
    }

    /** Screen on only resumes a paused rule session; it never starts a new one. */
    fun onScreenOn() {
        when (mode) {
            PolicyMode.CLOUD -> if (ruleGuardActive) LocalPolicyRuntime.onScreenOn()
            PolicyMode.LOCAL -> LocalPolicyRuntime.onScreenOn()
            PolicyMode.NONE -> Unit
        }
    }

    /**
     * Manual mode change. Leaving a guarded mode needs that mode's PIN; entering from NONE does
     * not. ACTIVE is ended first (cloud settlement is required; pending cloud time is refused),
     * and the target mode never inherits the source mode's temporary unlock.
     */
    suspend fun requestModeSwitch(
        target: PolicyMode,
        pin: String,
        invalidateWeb: Boolean = true,
    ): SwitchResult {
        if (!initialized) return SwitchResult.NotReady
        if (target == PolicyMode.CLOUD && !BuildConfig.CLOUD_ENABLED) return SwitchResult.NotReady
        if (target == mode) return SwitchResult.Success
        // Binding makes the cloud the only executable configuration (2026-12-03). The check
        // runs before the PIN so the page cannot look like a wrong-password retry loop, and
        // it covers CLOUD→LOCAL as well as NONE→LOCAL. Unbinding lifts it; NONE stays allowed.
        if (target == PolicyMode.LOCAL && PolicyRuntime.state.value.bound) {
            return SwitchResult.ModeLockedWhileBound
        }
        if (mode != PolicyMode.NONE) {
            val verified = verifyPin(pin)
            if (verified != PinResult.OK) return SwitchResult.WrongPin(verified)
        }
        // A TV-driven mode switch revokes both the quiz login and the parent editor: the web
        // page is only valid in LOCAL and unbound, so the authorization changed underneath it.
        if (invalidateWeb) invalidateWebSessions("mode_switch")
        parentAuth.clear()
        return when (mode) {
            PolicyMode.CLOUD -> {
                stopRuleGuard()
                val ended = PolicyRuntime.endCloudSessionForSwitch()
                if (ended.isFailure) {
                    val error = ended.exceptionOrNull()
                    if (error?.message?.contains("pending") == true) SwitchResult.PendingMustBeCanceled
                    else SwitchResult.CloudSettlementFailed(error?.message.orEmpty())
                } else {
                    PolicyRuntime.setCloudActive(false)
                    when (target) {
                        PolicyMode.NONE -> {
                            mode = PolicyMode.NONE
                            PolicyModeStore.save(mode)
                            LocalPolicyRuntime.setSource(PolicySource.NONE)
                            LocalPolicyRuntime.deactivate()
                        }
                        PolicyMode.LOCAL -> {
                            mode = PolicyMode.LOCAL
                            PolicyModeStore.save(mode)
                            activateLocalFromStorage()
                        }
                        PolicyMode.CLOUD -> Unit
                    }
                    publishModeChange()
                    SwitchResult.Success
                }
            }
            PolicyMode.LOCAL -> {
                LocalPolicyRuntime.endSessionForSwitch()
                LocalPolicyRuntime.deactivate()
                when (target) {
                    PolicyMode.NONE -> {
                        mode = PolicyMode.NONE
                        PolicyModeStore.save(mode)
                        LocalPolicyRuntime.setSource(PolicySource.NONE)
                        PolicyRuntime.setCloudActive(false)
                    }
                    PolicyMode.CLOUD -> {
                        mode = PolicyMode.CLOUD
                        PolicyModeStore.save(mode)
                        if (!activateCloud()) return SwitchResult.NotReady
                    }
                    PolicyMode.LOCAL -> Unit
                }
                publishModeChange()
                SwitchResult.Success
            }
            PolicyMode.NONE -> {
                when (target) {
                    PolicyMode.LOCAL -> {
                        mode = PolicyMode.LOCAL
                        PolicyModeStore.save(mode)
                        activateLocalFromStorage()
                    }
                    PolicyMode.CLOUD -> {
                        mode = PolicyMode.CLOUD
                        PolicyModeStore.save(mode)
                        if (!activateCloud()) return SwitchResult.NotReady
                    }
                    PolicyMode.NONE -> Unit
                }
                publishModeChange()
                SwitchResult.Success
            }
        }
    }

    /**
     * The parent center's switch is a one-step local mode: a fresh install must not fall into
     * the local setup screen just because no rules were saved yet. Existing rules are preserved.
     */
    private fun ensureLocalRules() {
        if (LocalPolicyRuntime.currentRules?.isUsable != true) {
            LocalPolicyRuntime.setRules(
                LocalRules.DEFAULTS,
            )
        }
    }

    /**
     * (Re)attaches the LOCAL child-mode engine. Leaving the cloud partition must reload the
     * local rules/ledger from disk instead of activating whatever the hosted executor left in
     * memory; otherwise the first tick would count against the cloud session under local rules.
     * When the source is already LOCAL the in-memory state is kept (setup and test flows).
     */
    private fun activateLocalFromStorage(resetGuard: Boolean = true) {
        val leavingHosted = LocalPolicyRuntime.state.value.source != PolicySource.LOCAL
        LocalPolicyRuntime.setSource(PolicySource.LOCAL)
        if (leavingHosted) LocalPolicyRuntime.reloadActiveSubject()
        ensureLocalRules()
        if (resetGuard) LocalPolicyRuntime.resetGuardForModeSwitch()
        LocalPolicyRuntime.activate()
    }

    private fun activateCloud(): Boolean {
        val app = context ?: return false
        PolicyRuntime.start(app, devPin = devPin, active = true)
        // The target mode starts guarded; it must not inherit another mode's unlock.
        PolicyRuntime.setTemporaryUnlock(false)
        if (!PolicyRuntime.state.value.bound) {
            // Show the existing binding screen until the phone scans the code.
            PolicyRuntime.setTemporaryUnlock(true)
        } else {
            // The local bound flag can be stale after an out-of-band unbind; verify it before
            // presenting this as a usable cloud guard. The binding screen path is left alone.
            scope.launch { PolicyCloud.syncOnStartup() }
        }
        applyRemotePolicyMode(PolicyRuntime.remotePolicy.value)
        return true
    }

    private fun publishModeChange() {
        _state.value = currentEngineState()
        _revision.value = _revision.value + 1L
        reportModeNow()
        if (mode == PolicyMode.CLOUD && PolicyRuntime.state.value.bound) {
            PolicyAppInventory.requestSync("mode-cloud", immediate = true)
        }
    }

    /** Starts the low-frequency mode heartbeat once per process. */
    private fun startModeHeartbeat() {
        if (heartbeatStarted) return
        heartbeatStarted = true
        scope.launch {
            while (isActive) {
                delay(MODE_HEARTBEAT_MS)
                context?.let { applyPhonePlatformUnlimited(it) }
                reportModeOnce()
            }
        }
    }

    /**
     * One revocation point for every transition that invalidates web authorization. Clearing
     * the remembered quiz token as well as the editor lease is what forces the page back to
     * its login or disabled screen instead of letting a cached tab keep editing.
     */
    private fun invalidateWebSessions(reason: String) {
        if (ParentWebCenter.ENABLED) ParentWebAccess.invalidate(reason)
        QuizAccess.invalidateWebSession(reason)
    }

    /** Report immediately after binding, mode switch, or when HomeGuard asks for a refresh. */
    fun reportModeNow() {
        scope.launch { reportModeOnce() }
    }

    /**
     * 2026-12-11: the parent tapped "refresh" on the remote status page. Run one heartbeat now;
     * it carries a freshly read GuardHealth snapshot. Read-only: it changes no guard state.
     * A failure is logged and the five-minute heartbeat retries on its own.
     */
    fun reportStatusCheckNow() {
        if (!initialized) return
        scope.launch { reportModeOnce() }
    }

    /**
     * 2026-12-11: the first report after binding must be reliable. Report immediately; on
     * failure retry every 2s up to 5 attempts, stopping at the first success. This covers the
     * transient window right after binding (Wi-Fi/MQTT reconnect, credential activation) so
     * the parent's status page fills in without a manual refresh. The five-minute heartbeat
     * and the explicit `request_status_check` refresh remain the later fallbacks.
     *
     * Shared by the phone and TV flavors: only the reported payload differs.
     */
    @Synchronized
    fun reportFirstAfterBind() {
        if (!initialized) return
        val cloud = PolicyRuntime.state.value
        if (!cloud.bound || cloud.deviceNo.isBlank()) return
        firstReportJob?.cancel()
        firstReportJob = scope.launch {
            repeat(BIND_REPORT_ATTEMPTS) { attempt ->
                // Unbind or reset during the retries must stop the loop immediately.
                if (!PolicyRuntime.state.value.bound) return@launch
                if (reportModeOnce()) {
                    Log.i(TAG, "first report after bind ok (attempt ${attempt + 1})")
                    return@launch
                }
                if (attempt < BIND_REPORT_ATTEMPTS - 1) delay(BIND_REPORT_RETRY_MS)
            }
            Log.w(TAG, "first report after bind failed after $BIND_REPORT_ATTEMPTS attempts; heartbeat will retry")
        }
    }

    /**
     * Mirrors the hosted force lease into the device row the phone lists. The TV is the source
     * of truth: the first sample also clears a stale "locked" row left by a crash. A failed
     * report keeps the last value unreported and retries from the next state tick, so a flaky
     * network cannot leave the phone showing the wrong lock state until the next reboot.
     */
    private fun reportForceLockIfChanged(local: PolicyUiState) {
        if (!local.loaded) return
        val cloud = PolicyRuntime.state.value
        if (!cloud.bound || cloud.deviceNo.isBlank()) return
        val current = local.forceLocked to local.forceLockUntilEpochMs
        if (current == lastReportedForceLock) return
        if (forceReportInFlight) return
        val now = SystemClock.elapsedRealtime()
        if (current == failedForceLockReport &&
            forceReportAttemptAt != 0L &&
            now - forceReportAttemptAt < FORCE_REPORT_RETRY_MS
        ) {
            return
        }
        forceReportAttemptAt = now
        forceReportInFlight = true
        val deviceNo = cloud.deviceNo
        scope.launch {
            try {
                forceReportMutex.withLock {
                    // Read the lease again after waiting for any earlier report: the parent may
                    // have unlocked while the previous request was on the wire.
                    val latest = currentHostedForceLock()
                    if (latest == lastReportedForceLock) return@withLock
                    PolicyCloud.reportForceLockState(deviceNo, latest.first, latest.second)
                        .onSuccess {
                            lastReportedForceLock = latest
                            failedForceLockReport = null
                        }
                        .onFailure {
                            failedForceLockReport = latest
                            Log.w(TAG, "force-lock status report failed", it)
                        }
                }
            } finally {
                forceReportInFlight = false
            }
        }
    }

    /** The hosted lease currently projected by the executor; false on any other partition. */
    private fun currentHostedForceLock(): Pair<Boolean, Long> {
        val local = LocalPolicyRuntime.state.value
        return if (local.source == PolicySource.HOSTED) {
            local.forceLocked to local.forceLockUntilEpochMs
        } else {
            false to 0L
        }
    }

    /** One explicit unlock report for a rule-guard exit that clears the hosted lease. */
    private fun reportForceLockStopped() {
        val cloud = PolicyRuntime.state.value
        if (!cloud.bound || cloud.deviceNo.isBlank()) {
            lastReportedForceLock = null
            return
        }
        val deviceNo = cloud.deviceNo
        scope.launch {
            // Wait for an in-flight report first; it may still carry the old locked state.
            forceReportMutex.withLock {
                PolicyCloud.reportForceLockState(deviceNo, false, 0L)
                    .onSuccess {
                        lastReportedForceLock = false to 0L
                        failedForceLockReport = null
                    }
                    .onFailure {
                        // A later RULE session starts with a null sample, so the first hosted
                        // state is reported instead of being skipped as unchanged.
                        lastReportedForceLock = null
                        failedForceLockReport = null
                        Log.w(TAG, "force-lock unlock report failed", it)
                    }
            }
        }
    }

    private suspend fun reportModeOnce(): Boolean {
        if (!initialized) return false
        val cloud = PolicyRuntime.state.value
        if (cloud.deviceNo.isBlank()) return false
        // Status check rides the existing heartbeat (no extra request). Read it on IO: the
        // reader touches Settings/PackageManager and must not block the heartbeat coroutine.
        val appContext = context
        val statusCheck = appContext?.let { ctx ->
            withContext(Dispatchers.IO) {
                runCatching { StatusCheckReport.build(ctx) }
                    .onFailure { Log.w(TAG, "status check snapshot failed; heartbeat continues", it) }
                    .getOrNull()
            }
        }
        // Report NONE/unbound too: the phone's device page reads this field and must not keep
        // showing a stale "cloud" mode after the TV was unbound locally or reset.
        return PolicyCloud.reportPolicyMode(
            deviceNo = cloud.deviceNo,
            mode = mode,
            version = PolicyModeStore.version(),
            bound = cloud.bound,
            sessionState = state.value.sessionState.name,
            // This build understands the V6 policy node and handoff. Report it so an existing
            // binding upgraded from an older APK can move from the legacy redeem page to V6;
            // old builds omit the field and keep the backend's stored capability.
            supportsUnifiedPolicy = true,
            appliedMode = appliedRemoteMode,
            appliedConfigVersion = appliedRemoteVersion.takeIf { it > 0 },
            policyEpoch = state.value.policyEpoch,
            quizCapabilities = QuizConfigSync.capabilityReport(),
            appliedQuizVersion = QuizConfigSync.appliedVersion().takeIf { it > 0 },
            // QCD sync observability (2026-12-03): state, revision and the last human reason.
            // The phone card shows it read-only; null means "not bound / nothing to report".
            quizSync = QuizConfigDocumentSync.qcdSyncReport(),
            // V52: this build can cache the whole wallpaper library before the page allows a
            // save. The backend turns the assets-first flow on per device from this flag.
            supportsWallpaperPreload = true,
            // V53: this build executes a mixed playlist with an explicit image hold and accepts
            // a built-in catalog video as the quiz intro. Old builds omit it and the page keeps
            // those modules frozen with a truthful reason.
            supportsWallpaperPlaylist = true,
            // V54: this build downloads and plays the parent's cloud background music from the
            // hosted manifest. Old builds omit it and the backend keeps that module frozen.
            supportsWallpaperBgm = true,
            // V56: this build reports real media-center state and executes remote download
            // commands; the backend enables the new remote page only when this flag is true.
            supportsWallpaperMediaCenter = true,
            // V57: this build verifies the target member's garden login password and honors
            // the remote exemption window in CLOUD mode. Old builds omit it and the phone
            // page disables the remote window instead of pretending it works.
            supportsSwitchProtection = true,
            // 2026-12-05: the phone shell consumes the portrait (9:16) media profile. The TV
            // flavor reports false so the backend never hands it a portrait catalogue.
            supportsPortraitWallpaper = ProductTraits.isPhone,
            // 2026-12-11: the exact GuardHealth snapshot behind the TV's "Status check" page.
            // Null when the read failed; the backend keeps the last snapshot and marks it stale.
            statusCheck = statusCheck,
        ).fold(
            onSuccess = { true },
            onFailure = {
                Log.w(TAG, "mode report failed; heartbeat will retry", it)
                false
            },
        )
    }

    /**
     * A parent just confirmed the scan binding. Binding success is itself the mode decision:
     * force CLOUD (even if the screen was reached from NONE), keep the guard RUNNING and report
     * the mode and device status immediately. This is the one-step flow; a later Back must not
     * undo it. Only status is reported: the local rules and parent password stay on the TV.
     */
    @Synchronized
    fun confirmCloudBinding() {
        val app = context ?: return
        Log.i(TAG, "confirm cloud binding; previous mode=$mode")
        if (PolicyFlowTrace.enabled()) {
            PolicyFlowTrace.event("cloud.bind.confirm", "previousMode" to mode.name)
        }
        // Binding hands the TV to the phone app. Any web page authorized for the local,
        // unbound state must lose both its quiz login and its editor lease.
        invalidateWebSessions("cloud_bound")
        if (mode != PolicyMode.CLOUD) {
            // The embedded binding guide runs while LOCAL is still protecting the TV. End that
            // session before handing the guard to the cloud engine; the scan is the consent.
            if (mode == PolicyMode.LOCAL) LocalPolicyRuntime.endSessionForSwitch()
            mode = PolicyMode.CLOUD
            PolicyModeStore.save(mode)
            LocalPolicyRuntime.setSource(PolicySource.NONE)
            LocalPolicyRuntime.deactivate()
        }
        PolicyRuntime.start(app, devPin = devPin, active = true)
        PolicyRuntime.onCloudBound()
        applyRemotePolicyMode(PolicyRuntime.remotePolicy.value)
        _state.value = currentEngineState()
        _revision.value = _revision.value + 1L
        reportFirstAfterBind()
        PolicyAppInventory.requestSync("bound", immediate = true)
    }

    /**
     * Binding detected inside the parent center. Switch synchronously so the bound pane can
     * appear immediately, then run the post-bind reports on the coordinator scope so they
     * survive the guide leaving composition.
     */
    fun confirmCloudBindingFromGuide(deviceNo: String) {
        confirmCloudBinding()
        if (deviceNo.isNotBlank()) {
            scope.launch { PolicyCloud.onBound(deviceNo) }
        }
    }

    /**
     * Legacy one-time handoff from the local rules to the cloud.
     *
     * 2026-11-19: binding no longer uploads local data, so this returns [HandoffResult.NotNeeded]
     * and never touches local rules or the parent password. Remote binding only reports device
     * status; the cloud and local configurations are independent. The implementation stays for
     * a controlled rollback via [LOCAL_RULES_UPLOAD_ENABLED].
     */
    suspend fun completeHandoff(pin: String = ""): HandoffResult {
        if (!LOCAL_RULES_UPLOAD_ENABLED) return HandoffResult.NotNeeded
        val cloud = PolicyRuntime.state.value
        if (mode != PolicyMode.CLOUD || !cloud.bound) {
            return HandoffResult.Failed("device is not bound")
        }
        val remote = PolicyRuntime.remotePolicy.value
            ?: return HandoffResult.Failed("cloud policy is not loaded")
        if (remote.handoffState != RemoteHandoffState.PENDING) return HandoffResult.NotNeeded
        val syncPin = pin.takeIf { it.length == 6 && it.all { ch -> ch in '0'..'9' } }
        val rules = LocalPolicyRuntime.currentRules
        if (rules == null ||
            rules.validationError() != LocalRulesError.NONE ||
            rules.weekdayWindows.isEmpty() ||
            rules.weekendWindows.isEmpty()
        ) {
            return HandoffResult.NoRules
        }
        // A backend that stores two sets needs both; if the local v2 document is unavailable
        // while the backend advertises rule sets, fail closed instead of uploading one set and
        // silently collapsing the other.
        val localSets = LocalPolicyRuntime.currentRuleSets
        if (remote.supportsRuleSets && localSets == null) return HandoffResult.NoRules
        val deviceNo = cloud.deviceNo
        if (deviceNo.isBlank()) return HandoffResult.Failed("device number is empty")
        if (!handoffInFlight.compareAndSet(false, true)) return HandoffResult.Busy
        return try {
            if (syncPin != null) {
                PolicyCloud.updatePassword(deviceNo, syncPin).getOrElse {
                    return HandoffResult.Failed(it.message ?: "password update failed")
                }
                PolicyRuntime.clearPasswordSyncPending()
            } else {
                Log.i(TAG, "handoff without verified parent PIN; cloud password untouched")
            }
            val policy = PolicyCloud.handoff(
                deviceNo = deviceNo,
                rules = rules,
                activation = LocalPolicyRuntime.state.value.activation,
                ruleSets = localSets.takeIf { remote.supportsRuleSets },
                // 2026-11-12: 交接只上传本地规则，不再携带本机答题配置。
                // 绑定后答题配置完全以云端为准（题库孩子级配置 + TV 关卡）。
                // 回滚：恢复 quiz = QuizConfigSync.reportPayload()。
                quiz = null,
            ).getOrElse {
                return HandoffResult.Failed(it.message ?: "handoff failed")
            } ?: return HandoffResult.Failed("handoff returned no policy")
            PolicyRuntime.onRemotePolicy(policy)
            applyRemotePolicyMode(policy)
            // 上行关闭后 retryNow 是 no-op（只清理旧版本遗留的 pending 标记）。
            QuizConfigSync.retryNow()
            publishCurrent()
            if (policy.handoffState == RemoteHandoffState.DONE) {
                HandoffResult.Success
            } else {
                HandoffResult.Failed("handoff did not complete")
            }
        } finally {
            handoffInFlight.set(false)
        }
    }

    /** Read-only summary refresh; never switches the guard on its own beyond the policy state. */
    fun refreshRemotePolicy() {
        scope.launch { refreshRemotePolicyNow() }
    }

    /**
     * Suspend variant for the parent-center retry button: the caller needs to know whether a
     * config was actually loaded so it can show a failure instead of silently doing nothing.
     */
    suspend fun refreshRemotePolicyNow(): Boolean {
        val cloud = PolicyRuntime.state.value
        if (!cloud.bound || cloud.deviceNo.isBlank()) return false
        return PolicyCloud.fetchConfig(cloud.deviceNo).fold(
            onSuccess = { snapshot ->
                val policy = snapshot.remotePolicy
                if (policy == null) {
                    // HTTP succeeded, but the backend has not produced the V6 policy node yet;
                    // that is still "waiting for config" from the parent center's point of view.
                    false
                } else {
                    PolicyRuntime.onRemotePolicy(policy)
                    applyRemotePolicyMode(policy)
                    QuizConfigSync.applyRemote(snapshot.quiz)
                    QuizConfigDocumentSync.requestSync(force = true)
                    true
                }
            },
            onFailure = { false },
        )
    }

    /**
     * Called by the MQTT bind_status_changed command or the binding-status poll. The backend
     * has already made the database authoritative; the TV stops the cloud engine and returns to
     * NONE. Settlement is best-effort only and never blocks this transition.
     */
    @Synchronized
    fun onCloudUnboundFromBackend(): Boolean {
        if (mode != PolicyMode.CLOUD) return false
        // The web parent center was authorized against the local, unbound state. It is not
        // available while bound, but an old tab may still hold a login; revoke it.
        invalidateWebSessions("cloud_unbound")
        parentAuth.clear()
        Log.i(TAG, "cloud unbound from backend; child mode is turned off")
        stopRuleGuard()
        RuleUsageReporter.clear()
        // Pending quiz result rows belong to the removed family's ledgers; a new
        // binding must not receive them.
        QuizResultReporter.clear()
        StudyFocusReporter.clear()
        // This queues one final usage report for an ACTIVE record; it is not awaited.
        PolicyRuntime.onCloudUnbound()
        PolicyRuntime.setCloudActive(false)
        // Do not delete the local question cache: it is this TV's own content. Only the cloud
        // source selection and any pending upload belong to the removed family.
        QuizConfigSync.onUnbound()
        // Hosted child media is the removed family's content, unlike the local uploads below in
        // /files/policy-videos and /files/quiz-intro. Delete it now; rebinding starts cold.
        CloudMediaSync.clearForUnbind()
        // The cloud family owned the guard. Switching straight into the TV's own child mode
        // would start limiting apps under a plan nobody just confirmed on this TV, so an
        // unbind leaves it unguarded (NONE). The local rules and ledger stay on disk; the
        // parent turns child mode back on manually from the local parent center.
        mode = PolicyMode.NONE
        PolicyModeStore.save(mode)
        // Deactivate before dropping the source: a pending cloud grant must be discarded into
        // the hosted partition, not checkpointed into the local one on the way out.
        LocalPolicyRuntime.deactivate()
        LocalPolicyRuntime.setSource(PolicySource.NONE)
        // The removed family's usage/guard/study state must not come back on a later rebind.
        LocalPolicyRuntime.clearHostedExecution()
        publishModeChange()
        notifyCloudUnboundChildModeOff()
        return true
    }

    /** Unbinding is visible on the TV; say that limits stopped instead of changing silently. */
    private fun notifyCloudUnboundChildModeOff() {
        val app = context ?: return
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(app, R.string.cloud_unbound_child_mode_off, Toast.LENGTH_LONG).show()
        }
    }

    /** Back/"bind later" on the remote-mode binding screen: remote guard needs a binding. */
    @Synchronized
    fun cancelRemoteBinding() {
        if (mode != PolicyMode.CLOUD) return
        invalidateWebSessions("cloud_bind_canceled")
        parentAuth.clear()
        // Once the backend has confirmed the binding, Back must not silently leave the TV in
        // NONE; the one-step flow is already committed at that point.
        if (PolicyRuntime.state.value.bound) return
        stopRuleGuard()
        PolicyRuntime.setCloudActive(false)
        mode = PolicyMode.LOCAL
        PolicyModeStore.save(mode)
        // Backing out of the binding screen never ran a cloud session: restore the local child
        // mode that was running before it, from disk, instead of adopting hosted leftovers.
        LocalPolicyRuntime.clearHostedExecution()
        activateLocalFromStorage()
        publishModeChange()
    }

    /** Debug-only: used by the adb harness to avoid waiting for a real clock. */
    internal fun debugForceMode(target: PolicyMode) {
        when (target) {
            PolicyMode.NONE -> {
                PolicyRuntime.setCloudActive(false)
                LocalPolicyRuntime.deactivate()
                LocalPolicyRuntime.setSource(PolicySource.NONE)
            }
            PolicyMode.LOCAL -> {
                PolicyRuntime.setCloudActive(false)
                // The debug switch mirrors a real manual start, but never resets an override
                // the harness is about to exercise.
                activateLocalFromStorage(resetGuard = false)
            }
            PolicyMode.CLOUD -> {
                LocalPolicyRuntime.deactivate()
                LocalPolicyRuntime.setSource(PolicySource.NONE)
                context?.let {
                    PolicyRuntime.start(it, devPin = devPin, active = true)
                    PolicyRuntime.setTemporaryUnlock(!PolicyRuntime.state.value.bound)
                }
            }
        }
        mode = target
        PolicyModeStore.save(target)
        _state.value = currentEngineState()
        _revision.value = _revision.value + 1L
        reportModeNow()
    }

    internal fun debugSetLocalRules(rules: com.planyourtv.policy.LocalRules) {
        LocalPolicyRuntime.setRules(rules)
    }

    internal fun debugLocalSetup(pin: String, rules: com.planyourtv.policy.LocalRules): String? =
        LocalPolicyRuntime.completeSetup(pin, rules)
}
