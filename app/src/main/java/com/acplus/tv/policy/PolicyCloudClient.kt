package com.acplus.tv.policy

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.acplus.tv.BuildConfig
import com.acplus.tv.ProductTraits
import com.acplus.tv.R
import com.acplus.tv.quiz.QuizConfigDocumentSync
import com.acplus.tv.quiz.QuizConfigSync
import com.planyourtv.policy.AccessMode
import com.planyourtv.policy.Activation
import com.planyourtv.policy.CloudMember
import com.planyourtv.policy.CloudPinApplyResult
import com.planyourtv.policy.HostedEntitlement
import com.planyourtv.policy.LocalRuleSets
import com.planyourtv.policy.LocalRules
import com.planyourtv.policy.PolicyConfig
import com.planyourtv.policy.PolicyFlowTrace
import com.planyourtv.policy.PolicyMode
import com.planyourtv.policy.PolicyRuntime
import com.planyourtv.policy.PolicySyncHost
import com.planyourtv.policy.PolicySyncSnapshot
import com.planyourtv.policy.RemotePolicy
import com.planyourtv.policy.RemotePolicyCodec
import com.planyourtv.policy.RemotePolicyMode
import com.planyourtv.policy.RuleUsageCodec
import com.planyourtv.policy.RuleUsageEvent
import com.planyourtv.policy.StudyFocusCodec
import com.planyourtv.policy.StudyFocusEvent
import com.planyourtv.policy.quiz.RemoteQuizConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import com.planyourtv.runtime.LocalPolicyRuntime

/** One row of the TV app inventory sent to the phone/parent backend. */
data class PolicyAppUpload(
    val appName: String,
    val packageName: String,
    val appIcon: String?,
)

/** A short-lived code shown on the TV so the parent can prove they can see this screen. */
data class LinkPairCode(
    val code: String,
    val expiresAtElapsedMs: Long,
)

/** Credential and pairing state owned by the backend. PENDING may only show a pair code. */
data class LinkState(
    val active: Boolean,
    val bound: Boolean,
    val pairCode: LinkPairCode?,
)

/** Per-device broker credentials; never use a shared account and never persist these. */
data class MqttCredentials(
    val username: String,
    val password: String,
)

/**
 * Server-computed quiz reward. The TV sends the per-question outcome; the backend
 * recomputes the payout from the member config it owns and dispatches the trusted
 * start_session. [earnedSeconds] is the exact payout (a cloud round may earn less
 * than one minute); [earnedMinutes] stays for the legacy minute display.
 */
data class QuizSettlement(
    val earnedMinutes: Int,
    val alreadyGranted: Boolean,
    val earnedSeconds: Int,
)

/**
 * The orchard's device-side fruit context. Every field is server-owned: the TV must not invent
 * a rate, a ceiling or a daily count of its own. [maxFruitHundredths] is the backend's verdict
 * for this exchange, so the wheel upper bound is `maxFruitHundredths / 100` whole fruits.
 * [canUnlock] folds config switches, check-in, threshold, quota, window and rest, so a false
 * value hides the route instead of offering an exchange the backend would reject.
 *
 * [balanceType] / [balanceTypeLabel] name the single configured expenditure account. [blockers]
 * are the parent-side reasons `canUnlock` is false; the TV shows them verbatim instead of
 * reducing every refusal to "not enough fruit".
 */
data class HostedFruitContext(
    val learnerId: Long,
    val memberEnabled: Boolean,
    val deviceEnabled: Boolean,
    val exchangeRate: Int,
    val balanceType: String,
    val balanceTypeLabel: String,
    val availableFruitHundredths: Long,
    val maxFruitHundredths: Long,
    val maxMinutes: Int,
    val dailyRemaining: Int,
    val blockers: List<String>,
    val canUnlock: Boolean,
) {
    val maxWholeFruits: Int
        get() = (maxFruitHundredths / 100L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

    /**
     * The product-level switch: the parent has not disabled fruit exchange and this device is
     * allowed to use that unlock method. Unlike [routeEnabled] this stays true when the child
     * has no fruit yet, so the TV can keep the row visible and explain the blocker on tap.
     */
    val featureEnabled: Boolean
        get() = memberEnabled && deviceEnabled &&
            exchangeRate in FruitFactsRange.MIN_RATE..FruitFactsRange.MAX_RATE

    val routeEnabled: Boolean
        get() = featureEnabled && canUnlock &&
            // The TV only spends whole fruits. A positive but sub-fruit ceiling (rate > 1 and
            // less than one fruit available) is a valid parent-side exchange on the phone, but
            // it would render a wheel with no selectable value here.
            maxFruitHundredths >= 100L
}

/** The small amount of planner vocabulary the adapter needs without importing execution state. */
internal object FruitFactsRange {
    const val MIN_RATE = 1
    const val MAX_RATE = 60
    const val MAX_HUNDREDTHS = 1_000_000L
}

/** What the TV shows after a device-initiated fruit unlock. [message] is the server's text. */
data class HostedFruitOutcome(
    val minutes: Int,
    val message: String?,
)

/**
 * One membership term the family can buy from the TV (2026-11-27).
 *
 * [amountCents] and [originalPriceCents] are cents; [bonusDays] > 0 means this term is a
 * renewal bonus the backend already priced in, and [renewalEndDate] is the resulting end date
 * after paying. The TV only displays these server-owned values.
 */
data class TerminalRenewalPlan(
    val code: String,
    val label: String,
    val amountCents: Int,
    val originalPriceCents: Int,
    val sellingPoints: String?,
    val membershipType: String?,
    val bonusDays: Int,
    val renewalEndDate: String?,
)

/**
 * The short-lived terminal renewal session, exchanged with this TV's device credential.
 * [sessionToken] must never be persisted or logged: it only authenticates the three
 * `/payments/terminal/` endpoints for [expiresIn] seconds.
 */
data class TerminalRenewalSession(
    val sessionToken: String,
    val expiresIn: Long,
    val familyName: String?,
    val plans: List<TerminalRenewalPlan>,
    val currentEndDate: String?,
    val currentActive: Boolean,
    val currentLifetime: Boolean,
    val currentTier: String?,
    val firstVipPurchase: Boolean,
)

/** A WeChat Native order. [codeUrl] is the QR payload and is never logged or persisted. */
data class TerminalRenewalOrder(
    val orderNo: String,
    val amountCents: Int,
    val codeUrl: String,
    val expiresAt: String?,
    val currentEndDate: String?,
    val currentActive: Boolean,
    val currentLifetime: Boolean,
    val familyName: String?,
)

/** Order status as seen by the QR screen; only the WeChat callback can set [paid]. */
data class TerminalRenewalStatus(
    val orderNo: String,
    val status: String,
    val paid: Boolean,
    val amountCents: Int,
    val expiresAt: String?,
    val currentEndDate: String?,
    val currentActive: Boolean,
    val currentLifetime: Boolean,
    val familyName: String?,
)

/**
 * One answered question as reported for cloud settlement. The server owns the
 * reward amounts: difficulty only selects a bucket in the member's reward profile.
 */
data class QuizSettlementAnswer(
    val questionId: String,
    val difficulty: String,
    val correct: Boolean,
    val timedOut: Boolean,
)

/**
 * The TV side of the guard-device protocol.
 *
 * The stable deviceNo is a public identifier and the value the parent scans. On a fresh
 * install the TV exchanges it for a v2 deviceToken and stores that secret in product storage;
 * every authenticated request then uses the token. There is no public-deviceNo bearer fallback:
 * without an ACTIVE v2 credential the cloud path stays closed.
 */
/**
 * v2 reports a revoked credential two ways: interceptor-protected endpoints use HTTP 401,
 * while `/enroll/status` returns HTTP 200 with business code 401. Treat either as lost.
 */
internal fun isCredentialUnauthorized(httpCode: Int, apiCode: Int): Boolean =
    httpCode == 401 || apiCode == 401

object PolicyCloud : PolicySyncHost {
    private const val TAG = "PolicyCloud"
    private const val BINDING_CHECK_MS = 60_000L
    private const val STATUS_PENDING = "PENDING"
    private const val STATUS_ACTIVE = "ACTIVE"
    const val DEVICE_TYPE = "TV_APP"
    private const val TIMEOUT_MS = 5_000
    /**
     * `configured-apps` aggregates the child's apps, quotas, daily counters and the whole
     * wallpaper catalogue; on the dev LAN it has been measured at 2.4-5.4 s. The 5 s default
     * aborted the response right after binding and left the TV on the previous cache until the
     * 10-minute periodic sync. Give this one endpoint room for the backend's tail latency.
     */
    private const val CONFIGURED_APPS_TIMEOUT_MS = 20_000
    /** The settlement dispatch waits up to 12 s for the TV ACK before it answers. */
    private const val SETTLE_TIMEOUT_MS = 25_000
    private const val ENROLL_RETRY_MS = 10_000L
    @Volatile
    private var appContext: Context? = null
    /** Only emit a grant trace when the backend snapshot actually changed. */
    private val lastGrantTrace = AtomicReference("")
    private val watchStarted = AtomicBoolean(false)
    private val watchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val enrollMutex = Mutex()
    @Volatile
    private var enrollNextAttemptAt = 0L

    /** Installs the HTTP host and the MQTT command listener. */
    fun install(context: Context) {
        appContext = context.applicationContext
        PolicyRuntime.attachSyncHost(this)
        PolicyMqttClient.install(context.applicationContext)
        startBindingWatch()
    }

    /**
     * MQTT is the immediate path; this poll covers a command the TV never received. Only a
     * confirmed unbound while locally bound changes the mode. Network errors leave it alone.
     */
    private fun startBindingWatch() {
        if (!watchStarted.compareAndSet(false, true)) return
        watchScope.launch {
            combine(
                PolicyRuntime.cloudActive,
                PolicyModeCoordinator.state.map { it.mode }.distinctUntilChanged(),
            ) { active, mode -> active && mode == PolicyMode.CLOUD }
                .distinctUntilChanged()
                .collectLatest { shouldWatch ->
                    if (!shouldWatch) return@collectLatest
                    while (isActive && PolicyRuntime.cloudActive.value &&
                        PolicyModeCoordinator.mode == PolicyMode.CLOUD
                    ) {
                        delay(BINDING_CHECK_MS)
                        val state = PolicyRuntime.state.value
                        if (!state.bound || state.deviceNo.isBlank()) continue
                        val result = checkBinding(state.deviceNo)
                        if (result.isSuccess && !result.getOrThrow()) {
                            PolicyModeCoordinator.onCloudUnboundFromBackend()
                            return@collectLatest
                        }
                        if (result.isFailure) {
                            Log.w(TAG, "binding poll failed; keeping the current mode", result.exceptionOrNull())
                        }
                    }
                }
        }
    }

    private val apiBase: String
        get() {
            val raw = BuildConfig.TV_API_BASE.trimEnd('/')
            // Accept both the origin and the full /api/v1 base; the paths below are relative.
            return if (raw.endsWith("/api/v1")) raw else "$raw/api/v1"
        }

    /** Enrollment lives under /api/v2 while the remaining device endpoints stay /api/v1. */
    private val linkBase: String
        get() {
            val raw = BuildConfig.TV_API_BASE.trimEnd('/')
            val origin = when {
                raw.endsWith("/api/v1") -> raw.dropLast("/api/v1".length)
                raw.endsWith("/api/v2") -> raw.dropLast("/api/v2".length)
                else -> raw
            }
            return "$origin/api/v2"
        }

    /**
     * Registers or refreshes this TV. A fresh device gets a PENDING credential and the pair code
     * the parent must type; an ACTIVE device also reports its metadata. There is no v1 fallback:
     * if enrollment cannot produce a usable credential, binding stops here.
     */
    suspend fun register(deviceNo: String): Result<LinkState> = withContext(Dispatchers.IO) {
        runCatching {
            require(deviceNo.isNotBlank()) { "deviceNo is empty" }
            val link = refreshLinkState(deviceNo).getOrThrow()
            if (!link.active) return@runCatching link
            reportDeviceInfo(deviceNo).getOrThrow()
            link
        }
    }

    /**
     * Uploads device_info. The backend only accepts this with an ACTIVE credential, so it runs
     * after binding. This is device status, not local policy: 2026-11-19 binding no longer
     * uploads the TV's rules or parent password, leaving cloud and local data independent.
     */
    private suspend fun reportDeviceInfo(deviceNo: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(deviceNo.isNotBlank()) { "deviceNo is empty" }
                val body = JSONObject()
                    .put("deviceNo", deviceNo)
                    .put("macAddress", macFor(deviceNo))
                    .put("deviceType", DEVICE_TYPE)
                    .put("model", Build.MODEL.orEmpty())
                    .put("osVersion", Build.VERSION.RELEASE.orEmpty())
                    .put("appVersion", BuildConfig.VERSION_NAME)
                    .put("brandClean", Build.BRAND.orEmpty().lowercase(Locale.ROOT))
                    .put("androidApi", Build.VERSION.SDK_INT)
                    // Stats-only label: the server stores it without interpretation and no
                    // business logic reads it (device type stays TV_APP for both flavors).
                    .put("deviceForm", if (ProductTraits.isPhone) "PHONE" else "TV")
                request("POST", "/devices/report/info", authToken(), body = body)
                Unit
            }
        }

    /**
     * Refreshes the backend-owned credential/pairing state. A stored token that the backend
     * rejects is kept and sent as `previousToken`: only the original installation can re-enroll
     * a REVOKED credential, and an ACTIVE credential cannot be enrolled again at all.
     */
    suspend fun refreshLinkState(deviceNo: String): Result<LinkState> = withContext(Dispatchers.IO) {
        enrollMutex.withLock {
            if (deviceNo.isBlank()) {
                return@withLock Result.failure(IOException("deviceNo is empty"))
            }
            val token = PolicyRuntime.deviceToken()
            if (PolicyFlowTrace.enabled()) {
                PolicyFlowTrace.event(
                    "link.state",
                    "device" to deviceNo,
                    "hasToken" to token.isNotBlank(),
                )
            }
            if (token.isBlank()) return@withLock enroll(deviceNo, null)
            val state = queryEnrollmentStatus(deviceNo, token)
            val error = state.exceptionOrNull()
            if (error.isUnauthorized()) {
                Log.w(TAG, "stored device credential was revoked; re-enrolling with previous token")
                return@withLock enroll(deviceNo, token)
            }
            state
        }
    }

    private suspend fun enroll(deviceNo: String, previousToken: String?): Result<LinkState> {
        if (SystemClock.elapsedRealtime() < enrollNextAttemptAt) {
            return Result.failure(IOException("device credential enrollment is cooling down"))
        }
        if (PolicyFlowTrace.enabled()) {
            PolicyFlowTrace.event(
                "link.enroll",
                "device" to deviceNo,
                "renew" to !previousToken.isNullOrBlank(),
            )
        }
        return try {
            val body = JSONObject().put("deviceNo", deviceNo)
            if (!previousToken.isNullOrBlank()) body.put("previousToken", previousToken)
            val json = requestRaw(
                method = "POST",
                path = "/devices/enroll",
                token = null,
                bodyText = body.toString(),
                base = linkBase,
            )
            val data = json.optJSONObject("result")
                ?: throw IOException("enroll response missing result")
            val returnedDeviceNo = data.optString("deviceNo", "").trim()
            val token = data.optString("deviceToken", "").trim()
            val status = data.optString("status", "").trim()
            if (returnedDeviceNo != deviceNo) {
                throw IOException("enroll returned a different deviceNo")
            }
            if (status != STATUS_PENDING && status != STATUS_ACTIVE) {
                throw IOException("enroll returned an invalid status")
            }
            if (!PolicyRuntime.storeDeviceToken(token)) {
                throw IOException("device credential could not be stored")
            }
            val now = SystemClock.elapsedRealtime()
            Log.i(TAG, "link v2 credential enrolled: status=$status")
            if (PolicyFlowTrace.enabled()) {
                PolicyFlowTrace.event("link.enroll.ok", "device" to deviceNo, "status" to status)
            }
            Result.success(
                LinkState(
                    active = status == STATUS_ACTIVE,
                    bound = status == STATUS_ACTIVE,
                    pairCode = parsePairCode(data, now),
                ),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            enrollNextAttemptAt = SystemClock.elapsedRealtime() + ENROLL_RETRY_MS
            Log.w(TAG, "link v2 enrollment failed", error)
            if (PolicyFlowTrace.enabled()) {
                PolicyFlowTrace.event(
                    "link.enroll.fail",
                    "device" to deviceNo,
                    "error" to error.javaClass.simpleName,
                )
            }
            Result.failure(error)
        }
    }

    /**
     * PENDING and ACTIVE are both accepted by `/enroll/status`; the token is never changed here.
     * A 401 is returned as [ApiException] so the caller can decide whether to re-enroll.
     */
    private fun queryEnrollmentStatus(deviceNo: String, token: String): Result<LinkState> {
        return try {
            val json = requestRaw(
                method = "POST",
                path = "/devices/enroll/status",
                token = token,
                bodyText = "{}",
                base = linkBase,
            )
            val data = json.optJSONObject("result")
                ?: throw IOException("enroll status response missing result")
            val returnedDeviceNo = data.optString("deviceNo", "").trim()
            val status = data.optString("status", "").trim()
            if (returnedDeviceNo != deviceNo) {
                throw IOException("enroll status returned a different deviceNo")
            }
            if (status != STATUS_PENDING && status != STATUS_ACTIVE) {
                throw IOException("enroll status returned an invalid status")
            }
            val now = SystemClock.elapsedRealtime()
            val bound = data.optBoolean("bound", false)
            if (PolicyFlowTrace.enabled()) {
                PolicyFlowTrace.event(
                    "link.status",
                    "device" to deviceNo,
                    "status" to status,
                    "bound" to bound,
                )
            }
            Result.success(
                LinkState(
                    active = status == STATUS_ACTIVE,
                    bound = bound,
                    pairCode = if (status == STATUS_PENDING) parsePairCode(data, now) else null,
                ),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            if (PolicyFlowTrace.enabled()) {
                PolicyFlowTrace.event(
                    "link.status.fail",
                    "device" to deviceNo,
                    "error" to error.javaClass.simpleName,
                )
            }
            Result.failure(error)
        }
    }

    /** The backend returns the pair code under different field names in enroll/status. */
    private fun parsePairCode(data: JSONObject, nowElapsedMs: Long): LinkPairCode? {
        val code = data.optString("pairCode", "").trim()
        val expiresIn = data.optLong(
            "pairCodeExpiresInSeconds",
            data.optLong("expiresInSeconds", 0L),
        )
        if (!code.matches(Regex("^\\d{6}$")) || expiresIn <= 0L) return null
        return LinkPairCode(code, nowElapsedMs + expiresIn * 1_000L)
    }

    /**
     * QR payload understood by the uniapp parent app. The pair code is not a secret on its own,
     * but including it makes the scan one gesture and still requires the logged-in parent.
     * Keep the uxb scheme: the released parent app only parses uxb://bind, and changing it
     * would break every TV/parent pair until the app ships an update.
     */
    fun bindingUri(deviceNo: String, pairCode: String): String {
        val encoded = URLEncoder.encode(deviceNo, Charsets.UTF_8.name())
        return "uxb://bind?deviceNo=$encoded&pairCode=$pairCode&v=2"
    }

    /** Business endpoints require the stored secret; a missing token is a hard failure. */
    private fun authToken(): String =
        PolicyRuntime.deviceToken().ifBlank { throw IOException("device credential missing") }

    /**
     * Binding watch and unbind checks. `/enroll/status` answers for both PENDING and ACTIVE, so
     * this does not mistake "waiting for the parent" for a network failure. A 401 means the
     * credential was revoked; only then is "not bound" returned without a re-enroll side effect.
     */
    suspend fun checkBinding(deviceNo: String): Result<Boolean> = withContext(Dispatchers.IO) {
        enrollMutex.withLock {
            val token = PolicyRuntime.deviceToken()
            if (token.isBlank()) return@withLock Result.success(false)
            val state = queryEnrollmentStatus(deviceNo, token)
            state.fold(
                onSuccess = { Result.success(it.bound) },
                onFailure = { error ->
                    if (error.isUnauthorized()) {
                        Result.success(false)
                    } else {
                        Result.failure(error)
                    }
                },
            )
        }
    }

    /**
     * Fetches the backend's MQTT command-signing public key over the authenticated v2 channel.
     *
     * Signing is mandatory on the hard-cut path. A missing endpoint, a disabled signer, or a
     * malformed key is a failure: the MQTT client must not subscribe and must not accept
     * unsigned commands as a fallback.
     */
    suspend fun refreshCommandKey(deviceNo: String): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            if (deviceNo.isBlank()) throw IOException("deviceNo is empty")
            val token = PolicyRuntime.deviceToken()
            if (token.isBlank()) throw IOException("device credential missing")
            val json = requestRaw(
                method = "GET",
                path = "/devices/current/command-key",
                token = token,
                base = linkBase,
            )
            val data = json.optJSONObject("result")
                ?: throw IOException("command-key response missing result")
            if (!data.optBoolean("enabled", false)) {
                throw IOException("command signing is disabled on the backend")
            }
            val algorithm = data.optString("algorithm", "").trim()
            val keyId = data.optString("keyId", "").trim()
            val publicKey = data.optString("publicKey", "").trim()
            if (algorithm != "SHA256withECDSA") {
                throw IOException("unsupported command signing algorithm")
            }
            if (!PolicyRuntime.storeCommandSigning(true, keyId, publicKey)) {
                throw IOException("command signing key could not be stored")
            }
            Log.i(TAG, "command signing key updated")
            true
        }
    }

    /**
     * Fetches the per-device broker account. The username must equal the public deviceNo; a
     * shared account or any other username is rejected rather than used.
     */
    suspend fun fetchMqttCredentials(deviceNo: String): Result<MqttCredentials> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (deviceNo.isBlank()) throw IOException("deviceNo is empty")
                val token = PolicyRuntime.deviceToken()
                if (token.isBlank()) throw IOException("device credential missing")
                val json = requestRaw(
                    method = "POST",
                    path = "/devices/current/mqtt-credentials",
                    token = token,
                    bodyText = "{}",
                    base = linkBase,
                )
                val data = json.optJSONObject("result")
                    ?: throw IOException("mqtt-credentials response missing result")
                val username = data.optString("username", "").trim()
                val password = data.optString("password", "").trim()
                if (username != deviceNo || !password.startsWith("gm_") || password.length < 24) {
                    throw IOException("invalid mqtt credentials")
                }
                MqttCredentials(username, password)
            }
        }

    /** The parent list maps guardStatus=1 to the green "守护中" state. */
    suspend fun reportGuardStatus(deviceNo: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject().put("guardStatus", 1)
            request("POST", "/devices/report/guard-status", authToken(), body)
            Unit
        }
    }

    /**
     * Reports the hosted force-lock state to the device row the phone lists. Only the TV knows
     * the real lease, so every start, remote unlock, natural expiry and restart mirrors it here.
     * The backend keeps the previous value when the fields are absent; this build always sends
     * both, including an explicit unlock, so a stale row cannot survive.
     */
    suspend fun reportForceLockState(
        deviceNo: String,
        locked: Boolean,
        untilEpochMs: Long,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(deviceNo.isNotBlank()) { "deviceNo is empty" }
            val body = JSONObject()
                .put("guardStatus", 1)
                .put("source", "tv_force_lock")
                .put("forceLockStatus", if (locked) 1 else 0)
            if (locked && untilEpochMs > 0L) body.put("forceLockUntil", untilEpochMs)
            request("POST", "/devices/report/status-sync", authToken(), body)
            Unit
        }
    }

    /**
     * Reports the locally selected NONE/LOCAL/CLOUD mode. Only called for a bound TV; an
     * unbound device has no owner to report to. The backend ignores stale versions, so a
     * retry cannot move the cloud state back from LOCAL to CLOUD.
     */
    suspend fun reportPolicyMode(
        deviceNo: String,
        mode: PolicyMode,
        version: Long,
        bound: Boolean,
        sessionState: String,
        supportsUnifiedPolicy: Boolean? = null,
        appliedMode: RemotePolicyMode? = null,
        appliedConfigVersion: Long? = null,
        policyEpoch: Long? = null,
        quizCapabilities: JSONObject? = null,
        appliedQuizVersion: Long? = null,
        /** QCD sync snapshot: state/revision/last human reason, for the phone's read-only row. */
        quizSync: JSONObject? = null,
        /** V52: this build downloads the wallpaper library before the page allows a save. */
        supportsWallpaperPreload: Boolean? = null,
        /** V53: this build executes a mixed playlist, image hold and built-in quiz intro. */
        supportsWallpaperPlaylist: Boolean? = null,
        /** V54: this build executes cloud background music from the hosted manifest. */
        supportsWallpaperBgm: Boolean? = null,
        /** V56: this build reports media-center state and accepts its download commands. */
        supportsWallpaperMediaCenter: Boolean? = null,
        /** V57: this build verifies switch passwords and honors the remote exemption window. */
        supportsSwitchProtection: Boolean? = null,
        /** 2026-12-05: phone shell consumes the portrait media profile (9:16 catalogue). */
        supportsPortraitWallpaper: Boolean? = null,
        /**
         * 2026-12-11: "Status check" snapshot (GuardHealth items) piggybacked on the existing
         * five-minute heartbeat. Null on old builds / when the read failed; the backend keeps
         * the last snapshot and marks it stale instead of inventing values.
         */
        statusCheck: JSONObject? = null,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject()
                .put("policyMode", mode.name)
                .put("modeVersion", version)
                .put("bound", bound)
                .put("sessionState", sessionState)
                .put("timestamp", System.currentTimeMillis())
            // Never send a default capability here: an old build must not overwrite the
            // backend's handoff/capability state with a guess.
            if (supportsUnifiedPolicy != null) {
                body.put("supportsUnifiedPolicy", supportsUnifiedPolicy)
            }
            if (appliedMode != null) body.put("appliedMode", appliedMode.name)
            if (appliedConfigVersion != null) {
                body.put("appliedConfigVersion", appliedConfigVersion)
            }
            // Remote start/activation commands carry this epoch; without a fresh report the
            // backend rejects them rather than guessing which local policy generation is live.
            if (policyEpoch != null) body.put("policyEpoch", policyEpoch)
            if (appliedQuizVersion != null) {
                body.put("appliedQuizVersion", appliedQuizVersion)
            }
            if (quizCapabilities != null) {
                body.put("capabilities", quizCapabilities)
            }
            if (quizSync != null) {
                body.put("quizSync", quizSync)
            }
            if (supportsWallpaperPreload != null) {
                body.put("supportsWallpaperPreload", supportsWallpaperPreload)
            }
            if (supportsWallpaperPlaylist != null) {
                body.put("supportsWallpaperPlaylist", supportsWallpaperPlaylist)
            }
            if (supportsWallpaperBgm != null) {
                body.put("supportsWallpaperBgm", supportsWallpaperBgm)
            }
            if (supportsWallpaperMediaCenter != null) {
                body.put("supportsWallpaperMediaCenter", supportsWallpaperMediaCenter)
            }
            if (supportsSwitchProtection != null) {
                body.put("supportsSwitchProtection", supportsSwitchProtection)
            }
            if (supportsPortraitWallpaper != null) {
                body.put("supportsPortraitWallpaper", supportsPortraitWallpaper)
            }
            if (statusCheck != null) {
                body.put("statusCheck", statusCheck)
            }
            request("POST", "/devices/report/policy-mode", authToken(), body)
            Unit
        }
    }

    /**
     * V52 assets-first progress report. Full item snapshot per call; the backend merges only
     * keys it is waiting for and ignores stale requestIds. Transient failures are retried with
     * 1s/2s/4s backoff so a flaky Wi-Fi does not leave the page polling a preparing state.
     */
    suspend fun reportWallpaperPreload(
        requestId: String,
        memberId: Long,
        libraryVersion: String,
        items: JSONArray,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("requestId", requestId)
            .put("memberId", memberId)
            .put("libraryVersion", libraryVersion)
            .put("items", items)
        val retryDelaysMs = longArrayOf(1_000L, 2_000L, 4_000L)
        var lastError: Throwable? = null
        for (attempt in 0..retryDelaysMs.size) {
            val result = runCatching {
                request("POST", "/devices/current/wallpaper-preload/report", authToken(), body)
            }
            if (result.isSuccess) return@withContext Result.success(Unit)
            lastError = result.exceptionOrNull()
            if (attempt < retryDelaysMs.size) delay(retryDelaysMs[attempt])
        }
        Result.failure(lastError ?: IOException("wallpaper preload report failed"))
    }

    /**
     * V56 full media-center snapshot. Only a schema-5 backend sends this endpoint; the body is
     * built by [com.acplus.tv.policy.media.CloudMediaStateReporter] and carries no URLs.
     * A failure is retried by the next reporter tick, never hidden.
     */
    suspend fun reportWallpaperMediaState(snapshot: JSONObject): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                request(
                    "POST",
                    "/devices/current/wallpaper-media/report",
                    authToken(),
                    snapshot,
                )
                Unit
            }
        }

    /**
     * V56 device-level custom upload library. A missing `result` is a hard failure so the caller
     * keeps its cache instead of treating a malformed response as an empty library.
     */
    suspend fun fetchWallpaperCustomLibrary(): Result<JSONObject> =
        withContext(Dispatchers.IO) {
            runCatching {
                val json = request(
                    "GET",
                    "/devices/current/wallpaper-media/custom-library",
                    authToken(),
                )
                json.optJSONObject("result")
                    ?: throw IOException("wallpaper custom library result missing")
            }
        }

    /**
     * Legacy local-rules upload. 2026-11-19 binding no longer calls this: the cloud config and
     * the TV's local config are independent. Kept for the rollback path guarded by
     * [PolicyModeCoordinator.LOCAL_RULES_UPLOAD_ENABLED].
     */
    suspend fun handoff(
        deviceNo: String,
        rules: LocalRules,
        activation: Activation,
        /** Only sent to a backend that advertises rule-set support. */
        ruleSets: LocalRuleSets? = null,
        quiz: JSONObject? = null,
    ): Result<RemotePolicy?> =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = JSONObject()
                    .put("rules", RemotePolicyCodec.rulesToJson(rules))
                    .put("activation", activation.name)
                ruleSets?.let { sets ->
                    body.put("manualRules", RemotePolicyCodec.ruleSetToJson(sets.manual))
                }
                // The same snapshot as the binding report; the backend merges by localVersion.
                if (quiz != null) body.put("quiz", quiz)
                val result = request("POST", "/devices/current/policy-handoff", authToken(), body)
                    .optJSONObject("result")
                RemotePolicyCodec.parse(result)
            }
        }

    /** Full replacement of this TV's launchable-app inventory. */
    suspend fun uploadApps(deviceNo: String, apps: List<PolicyAppUpload>): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val array = JSONArray()
                apps.forEach { app ->
                    array.put(
                        JSONObject()
                            .put("appName", app.appName)
                            .put("packageName", app.packageName)
                            .put("appIcon", app.appIcon.orEmpty()),
                    )
                }
                val body = JSONObject().put("deviceId", deviceNo).put("apps", array)
                request("PUT", "/devices/current/apps", authToken(), body)
                Unit
            }
        }

    /** Returns the subset of hashes the backend does not have yet. */
    suspend fun missingIcons(deviceNo: String, hashes: List<String>): Result<Set<String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (hashes.isEmpty()) return@runCatching emptySet()
                val body = JSONArray().apply { hashes.forEach { put(it) } }
                val json = requestRaw("POST", "/icons/check", authToken(), body.toString())
                val result = json.optJSONArray("result") ?: JSONArray()
                buildSet {
                    for (i in 0 until result.length()) {
                        result.optString(i, "").takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
            }
        }

    /** Uploads one PNG icon; the backend keys it by its content hash. */
    suspend fun uploadIcon(deviceNo: String, hash: String, base64Data: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = JSONObject()
                    .put("iconHash", hash)
                    .put("base64Data", base64Data)
                request("POST", "/icons/upload", authToken(), body)
                Unit
            }
        }

    /**
     * Phase 1 reads this in PolicyRuntime. For now it proves the downlink after
     * binding: recordId/status arrive from the same deviceNo.
     */
    suspend fun fetchConfigJson(deviceNo: String): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching {
            val json = request("GET", "/devices/current/config", authToken())
            json.optJSONObject("result") ?: JSONObject()
        }
    }

    /**
     * V50 hosted child media. The URL-bearing payload is returned to the hosted media sync and
     * is never persisted; a missing `result` is a hard failure so the caller keeps its old cache
     * instead of planning an empty wallpaper from a malformed response.
     */
    suspend fun fetchConfiguredApps(learnerId: Long): Result<JSONObject> =
        withContext(Dispatchers.IO) {
            if (PolicyFlowTrace.enabled()) {
                PolicyFlowTrace.event("wallpaper.fetch", "learner" to learnerId)
            }
            val startedAt = SystemClock.elapsedRealtime()
            val outcome = runCatching {
                val json = request(
                    "GET",
                    "/devices/current/configured-apps?learnerId=$learnerId",
                    authToken(),
                    readTimeoutMs = CONFIGURED_APPS_TIMEOUT_MS,
                )
                json.optJSONObject("result")
                    ?: throw IOException("configured-apps result missing")
            }
            val elapsedMs = SystemClock.elapsedRealtime() - startedAt
            if (PolicyFlowTrace.enabled()) {
                outcome
                    .onSuccess { result ->
                        PolicyFlowTrace.event(
                            "wallpaper.fetch.ok",
                            "learner" to learnerId,
                            "member" to result.optLong("learnerId", 0L),
                            "schema" to result.optInt("wallpaperMediaSchema", 4),
                            "theme" to result.optString("wallpaperTheme", ""),
                            "rotate" to result.optString("wallpaperRotateMode", ""),
                            "playlistSet" to result.opt("wallpaperPlaylistSet"),
                            "playlist" to (result.optJSONArray("wallpaperPlaylist")?.length() ?: -1),
                            "ms" to elapsedMs,
                        )
                    }
                    .onFailure { error ->
                        PolicyFlowTrace.event(
                            "wallpaper.fetch.fail",
                            "learner" to learnerId,
                            "error" to error.javaClass.simpleName,
                            "ms" to elapsedMs,
                        )
                    }
            }
            outcome
        }

    /**
     * V58 hosted fruit: the orchard's live device context for the active child. A missing
     * `result` or a member mismatch is a hard failure so the caller keeps the previous cache
     * instead of planning against a half-read account.
     */
    suspend fun fetchFruitUnlockContext(
        deviceNo: String,
        learnerId: Long,
    ): Result<HostedFruitContext> = withContext(Dispatchers.IO) {
        runCatching {
            if (deviceNo.isBlank()) throw IOException("deviceNo is empty")
            if (learnerId <= 0L) throw IOException("learnerId is empty")
            val json = request(
                "GET",
                "/devices/$deviceNo/fruit-unlock/context?learnerId=$learnerId",
                authToken(),
            )
            val result = json.optJSONObject("result")
                ?: throw IOException("fruit context result missing")
            parseFruitContext(result, learnerId)
        }
    }

    /**
     * V58 hosted fruit: submit one whole-fruit exchange for this TV.
     *
     * The backend debits the fruit, dispatches `start_session` over MQTT and waits for the TV
     * ACK inside one transaction, so the read timeout must outlast its 12 s ACK wait. The
     * [batchUid] is the idempotency key: retrying the same submission is safe, but the caller
     * must issue a new one after the amount changes.
     */
    suspend fun executeFruitUnlock(
        deviceNo: String,
        learnerId: Long,
        batchUid: String,
        fruits: Int,
    ): Result<HostedFruitOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            if (deviceNo.isBlank()) throw IOException("deviceNo is empty")
            if (learnerId <= 0L) throw IOException("learnerId is empty")
            if (batchUid.isBlank()) throw IOException("batchUid is empty")
            if (fruits <= 0) throw IOException("fruit amount is invalid")
            val body = JSONObject()
                .put("learnerId", learnerId)
                .put("batchUid", batchUid)
                .put("fruit", fruits)
            val result = request(
                "POST",
                "/devices/$deviceNo/fruit-unlock",
                authToken(),
                body,
                readTimeoutMs = SETTLE_TIMEOUT_MS,
            ).optJSONObject("result")
                ?: throw IOException("fruit unlock returned no result")
            HostedFruitOutcome(
                minutes = result.optInt("minutes", result.optInt("grantedMinutes", 0)),
                message = result.optString("message", "").trim().ifEmpty { null },
            )
        }
    }

    /**
     * Terminal renewal (2026-11-27): exchange this TV's device credential for a 30-minute
     * `rns_` session bound to the device's family. The response also carries the purchasable
     * membership terms, so the TV never needs the USER-only `/payments/plans`.
     */
    suspend fun createTerminalRenewalSession(): Result<TerminalRenewalSession> =
        withContext(Dispatchers.IO) {
            runCatching {
                val result = request("POST", "/payments/terminal/sessions", authToken())
                    .optJSONObject("result")
                    ?: throw IOException("terminal session returned no result")
                val token = result.optString("sessionToken", "").trim()
                if (token.isEmpty()) throw IOException("terminal session missing token")
                val plans = ArrayList<TerminalRenewalPlan>()
                val rawPlans = result.optJSONArray("plans")
                if (rawPlans != null) {
                    for (i in 0 until rawPlans.length()) {
                        val plan = rawPlans.optJSONObject(i) ?: continue
                        val code = plan.optString("code", "").trim()
                        if (code.isEmpty()) continue
                        plans += TerminalRenewalPlan(
                            code = code,
                            label = plan.optString("label", "").trim().ifEmpty { code },
                            amountCents = plan.optInt("amountCents", 0),
                            originalPriceCents = plan.optInt("originalPriceCents", 0),
                            sellingPoints = plan.optString("sellingPoints", "").trim()
                                .ifEmpty { null },
                            membershipType = plan.optString("membershipType", "").trim()
                                .ifEmpty { null },
                            bonusDays = plan.optInt("bonusDays", 0),
                            renewalEndDate = plan.optString("renewalEndDate", "").trim()
                                .ifEmpty { null },
                        )
                    }
                }
                TerminalRenewalSession(
                    sessionToken = token,
                    expiresIn = result.optLong("expiresIn", 0L),
                    familyName = result.optString("familyName", "").trim().ifEmpty { null },
                    plans = plans,
                    currentEndDate = result.optString("currentEndDate", "").trim()
                        .ifEmpty { null },
                    currentActive = result.optBoolean("currentActive", false),
                    currentLifetime = result.optBoolean("currentLifetime", false),
                    currentTier = result.optString("currentTier", "").trim().ifEmpty { null },
                    firstVipPurchase = result.optBoolean("firstVipPurchase", false),
                )
            }
        }

    /**
     * Create one WeChat Native order for the chosen term. [sessionToken] is the `rns_` value
     * from [createTerminalRenewalSession]; the response carries the QR payload.
     */
    suspend fun createTerminalRenewalOrder(
        sessionToken: String,
        planCode: String,
    ): Result<TerminalRenewalOrder> = withContext(Dispatchers.IO) {
        runCatching {
            if (sessionToken.isBlank()) throw IOException("renewal session missing")
            if (planCode.isBlank()) throw IOException("planCode is empty")
            val body = JSONObject().put("planCode", planCode)
            val result = request("POST", "/payments/terminal/orders", sessionToken, body)
                .optJSONObject("result")
                ?: throw IOException("terminal order returned no result")
            val orderNo = result.optString("orderNo", "").trim()
            if (orderNo.isEmpty()) throw IOException("terminal order missing orderNo")
            val codeUrl = result.optString("codeUrl", "").trim()
            if (codeUrl.isEmpty()) throw IOException("terminal order missing codeUrl")
            TerminalRenewalOrder(
                orderNo = orderNo,
                amountCents = result.optInt("amountCents", 0),
                codeUrl = codeUrl,
                expiresAt = result.optString("expiresAt", "").trim().ifEmpty { null },
                currentEndDate = result.optString("currentEndDate", "").trim().ifEmpty { null },
                currentActive = result.optBoolean("currentActive", false),
                currentLifetime = result.optBoolean("currentLifetime", false),
                familyName = result.optString("familyName", "").trim().ifEmpty { null },
            )
        }
    }

    /** Read-only order status. The WeChat callback owns payment; this endpoint only reports it. */
    suspend fun getTerminalRenewalOrder(
        sessionToken: String,
        orderNo: String,
    ): Result<TerminalRenewalStatus> = withContext(Dispatchers.IO) {
        runCatching {
            if (sessionToken.isBlank()) throw IOException("renewal session missing")
            if (orderNo.isBlank()) throw IOException("orderNo is empty")
            val result = request(
                "GET",
                "/payments/terminal/orders/${URLEncoder.encode(orderNo, Charsets.UTF_8.name())}",
                sessionToken,
            ).optJSONObject("result")
                ?: throw IOException("terminal order status returned no result")
            TerminalRenewalStatus(
                orderNo = result.optString("orderNo", orderNo),
                status = result.optString("status", "").trim(),
                paid = result.optBoolean("paid", false),
                amountCents = result.optInt("amountCents", 0),
                expiresAt = result.optString("expiresAt", "").trim().ifEmpty { null },
                currentEndDate = result.optString("currentEndDate", "").trim().ifEmpty { null },
                currentActive = result.optBoolean("currentActive", false),
                currentLifetime = result.optBoolean("currentLifetime", false),
                familyName = result.optString("familyName", "").trim().ifEmpty { null },
            )
        }
    }

    private fun parseFruitContext(result: JSONObject, learnerId: Long): HostedFruitContext {
        val returnedLearner = result.optLong("learnerId", 0L)
        if (returnedLearner != learnerId) {
            throw IOException("fruit context returned a different learner")
        }
        val rate = result.optInt("exchangeRate", 0)
        if (rate !in FruitFactsRange.MIN_RATE..FruitFactsRange.MAX_RATE) {
            throw IOException("fruit context returned an invalid exchange rate")
        }
        val available = decimalHundredths(result.opt("availableFruit"))
            ?: throw IOException("fruit context missing availableFruit")
        val maxFruit = decimalHundredths(result.opt("maxFruit"))
            ?: throw IOException("fruit context missing maxFruit")
        val dailyRemaining = result.optInt("dailyFruitRemaining", -2)
        if (dailyRemaining < -1 || dailyRemaining > 10_000) {
            throw IOException("fruit context returned an invalid daily count")
        }
        val blockers = ArrayList<String>()
        val rawBlockers = result.optJSONArray("blockers")
        if (rawBlockers != null) {
            for (i in 0 until rawBlockers.length()) {
                rawBlockers.optString(i, "").trim()
                    .takeIf { it.isNotEmpty() }
                    ?.let { blockers += it.take(120) }
            }
        }
        return HostedFruitContext(
            learnerId = learnerId,
            memberEnabled = result.optBoolean("memberEnabled", false),
            deviceEnabled = result.optBoolean("deviceEnabled", false),
            exchangeRate = rate,
            // Display-only metadata: an older backend may omit both. The UI then falls back to
            // the generic balance line, never to a guessed account name.
            balanceType = result.optString("balanceType", "").trim(),
            balanceTypeLabel = result.optString("balanceTypeLabel", "").trim().take(40),
            availableFruitHundredths = available.coerceIn(0L, FruitFactsRange.MAX_HUNDREDTHS),
            maxFruitHundredths = maxFruit.coerceIn(0L, FruitFactsRange.MAX_HUNDREDTHS),
            maxMinutes = result.optInt("maxMinutes", 0).coerceAtLeast(0),
            dailyRemaining = dailyRemaining,
            blockers = blockers,
            canUnlock = result.optBoolean("canUnlock", false),
        )
    }

    /** Orchard decimals are JSON numbers; truncate to hundredths like the Web balance. */
    private fun decimalHundredths(raw: Any?): Long? {
        if (raw == null || raw == JSONObject.NULL) return null
        val decimal = runCatching { BigDecimal(raw.toString()) }.getOrNull() ?: return null
        if (decimal.signum() < 0) return null
        return (decimal.setScale(2, RoundingMode.DOWN).movePointRight(2)).toLong()
    }

    /**
     * PolicySyncHost: the adapter owns JSON and turns it into the pure snapshot. The V6 policy
     * node is parsed even when there is no active redemption grant.
     */
    override suspend fun fetchConfig(deviceNo: String): Result<PolicySyncSnapshot> =
        withContext(Dispatchers.IO) {
            runCatching {
                // HTTP 200 with no result is not "no grant": treating it as one would stop a
                // running remote session. Keep the last valid snapshot and let the poll retry.
                val result = request("GET", "/devices/current/config", authToken())
                    .optJSONObject("result")
                    ?: throw IOException("config snapshot missing result")
                // The config poll doubles as the password self-heal channel: a fingerprint
                // changes only when the cloud PIN changes, so no extra request is made while
                // it is stable. MQTT remains the immediate path.
                val passwordVersion = result.optString("passwordVersion", "").trim()
                    .takeIf { it.isNotEmpty() }
                if (passwordVersion != null &&
                    passwordVersion != PolicyRuntime.cloudPinVersion() &&
                    !PolicyRuntime.isPasswordSyncPending()
                ) {
                    syncPassword(deviceNo, passwordVersion)
                        .onFailure { Log.w(TAG, "password sync from config failed", it) }
                }
                val grant = parseGrant(result)
                if (PolicyFlowTrace.enabled()) {
                    val rawRecordId = result.optInt("recordId", 0)
                    val rawStatus = result.optInt("status", 0)
                    val rawTotal = result.optLong("totalOrderTime", 0L)
                    val rawCost = result.optLong("costTime", 0L)
                    // Polls run every few seconds while a grant is pending. Trace the snapshot
                    // only when its grant fields change, so one redemption is one readable line.
                    val grantTrace = listOf(
                        rawRecordId,
                        rawStatus,
                        rawTotal,
                        rawCost,
                        grant?.validWindowSeconds,
                        grant?.accessMode,
                        grant?.allowedPackages?.size,
                        grant?.userName?.isNotEmpty(),
                        grant?.userIconUrl?.isNotEmpty(),
                    ).joinToString("|")
                    if (lastGrantTrace.getAndSet(grantTrace) != grantTrace) {
                        PolicyFlowTrace.event(
                            "config.grant",
                            "recordId" to rawRecordId,
                            "status" to rawStatus,
                            "total" to rawTotal,
                            "cost" to rawCost,
                            "remaining" to grant?.remainingSeconds,
                            "window" to grant?.validWindowSeconds,
                            "access" to grant?.accessMode,
                            "pkgs" to grant?.allowedPackages?.size,
                            "user" to (grant?.userName?.isNotEmpty() == true),
                            "icon" to (grant?.userIconUrl?.isNotEmpty() == true),
                        )
                    }
                }
                val snapshot = PolicySyncSnapshot(
                    grant = grant,
                    remotePolicy = RemotePolicyCodec.parse(result.optJSONObject("policy")),
                    quiz = RemoteQuizConfig.parse(result.optJSONObject("quiz")),
                    activeMemberId = result.optLong("activeMemberId", 0L)
                        .takeIf { it > 0L },
                    activeMemberName = result.optString("activeMemberName", "").trim(),
                    activeMemberIcon = result.optString("activeMemberIcon", "").trim(),
                    members = parseCloudMembers(result.optJSONArray("members")),
                )
                // Membership entitlement projection (2026-11-28): cache it in HOSTED and let it
                // gray out the unlock panel. The server's 4001 remains the real boundary; a
                // missing field means an older backend, so do not gate in that case.
                parseHostedEntitlement(result.optJSONObject("entitlement"))?.let {
                    if (LocalPolicyRuntime.setHostedEntitlement(it)) {
                        PolicyFlowTrace.event(
                            "config.entitlement",
                            "deviceControl" to it.deviceControl,
                            "tier" to it.tierLabel.ifBlank { it.tier },
                        )
                    }
                }
                // The periodic policy poll and the MQTT-triggered sync both go through this
                // fetch. Apply the quiz node here so a remote switch reaches the lock screen
                // without reopening the local quiz page; callers that apply it again are
                // idempotent (applyRemote ignores equal versions).
                QuizConfigSync.applyRemote(snapshot.quiz)
                snapshot
            }.onFailure {
                if (PolicyFlowTrace.enabled()) {
                    PolicyFlowTrace.event(
                        "config.fetch.fail",
                        "error" to it.javaClass.simpleName,
                    )
                }
            }
        }

    /**
     * Called after [PolicyRuntime] applied the snapshot, so the active member is current.
     * Rules and levels can change independently of the roster; every config poll still aligns
     * the QCD. Doing it here (not inside [fetchConfig]) avoids syncing with the member before
     * the first binding's snapshot is applied.
     */
    override fun onConfigApplied(snapshot: PolicySyncSnapshot) {
        QuizConfigDocumentSync.requestSync()
    }

    /**
     * Reads the optional family entitlement from `/devices/current/config`.
     * Missing fields are the old-backend / unbound case and must stay "unknown" (no gate),
     * never a default of false that would grey every route on a local TV.
     */
    private fun parseHostedEntitlement(json: JSONObject?): HostedEntitlement? {
        if (json == null || !json.has("deviceControl")) return null
        return HostedEntitlement(
            deviceControl = json.optBoolean("deviceControl", false),
            tier = json.optNullableString("tier"),
            tierLabel = json.optNullableString("tierLabel"),
            active = json.optBoolean("active", false),
            lifetime = json.optBoolean("lifetime", false),
            endDateMillis = json.optLong("endDateMillis", 0L).coerceAtLeast(0L),
            remainingMinutes = json.optLong("remainingMinutes", 0L).coerceAtLeast(0L),
            remainingText = json.optNullableString("remainingText"),
            message = json.optNullableString("message"),
            fetchedAtEpochMs = System.currentTimeMillis(),
        )
    }

    /**
     * `optString` renders a JSON `null` as the literal "null"; the entitlement fields are
     * intentionally null when the family is allowed (no refusal message), so normalize them to
     * empty before they reach the UI.
     */
    private fun JSONObject.optNullableString(name: String): String =
        if (isNull(name)) "" else optString(name, "").trim()

    /**
     * Binding/retry upload. The backend deduplicates by localVersion, so a lost response can be
     * retried safely. A CLOUD result means the parent already owns this config; the TV must take
     * that response rather than overwrite it.
     */
    suspend fun reportQuizConfig(
        deviceNo: String,
        quiz: JSONObject,
    ): Result<RemoteQuizConfig?> = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject().put("quiz", quiz)
            val result = request("POST", "/devices/current/quiz-config/report", authToken(), body)
                .optJSONObject("result")
                ?: throw IOException("quiz config report returned no result")
            RemoteQuizConfig.parse(result)
                ?: throw IOException("quiz config report returned an invalid config")
        }
    }

    /** Local parent edit upload; baseVersion is the configVersion this edit was made against. */
    suspend fun updateQuizConfig(
        deviceNo: String,
        config: JSONObject,
        localVersion: Long,
        baseVersion: Long,
    ): Result<RemoteQuizConfig?> = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject()
                .put("config", config)
                .put("localVersion", localVersion)
                .put("baseVersion", baseVersion)
            val result = request("POST", "/devices/current/quiz-config", authToken(), body)
                .optJSONObject("result")
                ?: throw IOException("quiz config update returned no result")
            RemoteQuizConfig.parse(result)
                ?: throw IOException("quiz config update returned an invalid config")
        }
    }

    /**
     * Hosted quiz settlement: the TV reports the round identity and the
     * per-question outcome, and the backend recomputes the payout from the
     * member config it owns. Cloud rounds carry [learnerId], [docRevision] and
     * [answers]; the legacy path omits them and keeps the old score-only
     * request. The trusted start_session is dispatched while this call waits
     * for the TV ACK, so the read timeout must outlast the backend's 12 s wait.
     */
    suspend fun settleQuizEarned(
        deviceNo: String,
        sessionId: String,
        totalCount: Int,
        correctCount: Int,
        configVersion: Long,
        learnerId: Long? = null,
        docRevision: Long? = null,
        answers: List<QuizSettlementAnswer> = emptyList(),
    ): Result<QuizSettlement> = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject()
                .put("sessionId", sessionId)
                .put("totalCount", totalCount)
                .put("correctCount", correctCount)
                .put("configVersion", configVersion)
            if (learnerId != null) body.put("learnerId", learnerId)
            if (docRevision != null) body.put("docRevision", docRevision)
            if (answers.isNotEmpty()) {
                val encoded = JSONArray()
                answers.forEach { answer ->
                    encoded.put(
                        JSONObject()
                            .put("questionId", answer.questionId)
                            .put("difficulty", answer.difficulty)
                            .put("correct", answer.correct)
                            .put("timedOut", answer.timedOut),
                    )
                }
                body.put("answers", encoded)
            }
            val result = request(
                "POST",
                "/devices/current/quiz/earned-session",
                authToken(),
                body,
                readTimeoutMs = SETTLE_TIMEOUT_MS,
                // OWASP CRS 943120 treats a JSON field named sessionId with no
                // Referer as a session-fixation attempt. This is a native API
                // client, not a browser session, so send the API origin to keep
                // the preview WAF from rejecting the settlement with a bare 403.
                referer = apiBase,
            ).optJSONObject("result")
                ?: throw IOException("quiz settlement returned no result")
            val earnedMinutes = result.optInt("earnedMinutes", 0)
            QuizSettlement(
                earnedMinutes = earnedMinutes,
                alreadyGranted = result.optBoolean("alreadyGranted", false),
                earnedSeconds = result.optInt(
                    "earnedSeconds",
                    result.optInt("durationSeconds", earnedMinutes * 60),
                ),
            )
        }
    }

    /**
     * Business rejections (HTTP 200 with a non-200 API code) are retried only when the caller
     * decides they are transient. Transport failures must never be mistaken for a version
     * conflict, so keep the distinction available to [QuizConfigSync].
     */
    fun isServerRejection(error: Throwable): Boolean = error is ApiException

    /**
     * 4001 = the family's membership tier does not include this device feature. The TV shows the
     * QR renewal page instead of a generic rejection: the backend's own text already explains
     * which tier is active.
     */
    fun isMembershipLimit(error: Throwable): Boolean =
        (error as? ApiException)?.apiCode == 4001

    /**
     * The short-lived `rns_` renewal session expired (or was revoked). The screen exchanges a new
     * one with the device credential instead of retrying the same token forever.
     */
    fun isSessionExpired(error: Throwable): Boolean =
        (error as? ApiException)?.let { isCredentialUnauthorized(it.httpCode, it.apiCode) } == true

    /**
     * The backend's user-facing rejection text for a business failure. Returns null
     * for transport/HTTP failures so the UI can show its own neutral message
     * instead of leaking infrastructure details.
     */
    fun businessMessage(error: Throwable): String? = (error as? ApiException)?.businessMessage

    /**
     * 409 = the same settlement is already in flight. That is a wait-and-retry,
     * not a reason to mark the round permanently failed.
     */
    fun isRetryableSettlement(error: Throwable): Boolean =
        (error as? ApiException)?.apiCode == 409

    /**
     * A short, safe description of a failure for diagnostics: status codes and the
     * server's message are enough to tell a 401 from a 5xx without logging bodies,
     * which may contain tokens. R8 renames exception classes, so the class name
     * alone is useless in release builds.
     */
    fun errorDetail(error: Throwable): String {
        val cause = error.cause?.let { " cause=${it.message.orEmpty().take(80)}" }.orEmpty()
        return if (error is ApiException) {
            "http=${error.httpCode} api=${error.apiCode} msg=${error.message.orEmpty().take(120)}$cause"
        } else {
            "${error.javaClass.name}: ${error.message.orEmpty().take(120)}$cause"
        }
    }

    private fun parseGrant(result: JSONObject): PolicyConfig? {
        // The grant poll is also the stop fallback, so absence must be explicit. A truncated
        // 200 body must fail the fetch, not look like a terminal record that ends the session.
        if (!result.has("recordId") || !result.has("status")) {
            throw IOException("config snapshot missing recordId/status")
        }
        val recordId = result.optInt("recordId", -1)
        val status = result.optInt("status", 0)
        val total = result.optLong("totalOrderTime", 0L)
        val cost = result.optLong("costTime", 0L)
        val remaining = (total - cost).coerceAtLeast(0L)
        if (recordId > 0 && status == 1 &&
            (!result.has("totalOrderTime") || !result.has("costTime"))
        ) {
            throw IOException("active grant missing duration fields")
        }
        if (recordId <= 0 || status != 1 || remaining <= 0) return null
        val (windowSeconds, validUntil) = windowInfo(
            result.optString("validEndTime", ""),
            result.optString("currentTime", ""),
        )
        return PolicyConfig(
            recordId = recordId,
            totalSeconds = total,
            costSeconds = cost,
            status = status,
            userName = result.optString("userName", ""),
            userIconUrl = result.optString("userIcon", ""),
            validWindowSeconds = windowSeconds,
            validUntilLabel = validUntil,
            accessMode = parseAccessMode(result.optString("accessMode", "")),
            allowedPackages = parsePackages(result),
        )
    }

    /** Garden family roster shipped with the config; absent members stay an empty list. */
    private fun parseCloudMembers(array: JSONArray?): List<CloudMember> {
        if (array == null || array.length() == 0) return emptyList()
        val out = ArrayList<CloudMember>(array.length())
        for (index in 0 until array.length()) {
            val row = array.optJSONObject(index) ?: continue
            val memberId = row.optLong("memberId", 0L)
            if (memberId <= 0L) continue
            out.add(
                CloudMember(
                    memberId = memberId,
                    name = row.optString("name", "").trim(),
                    avatarUrl = row.optString("avatar", "").trim(),
                    isChild = if (row.has("isChild") && !row.isNull("isChild")) {
                        row.optBoolean("isChild")
                    } else {
                        null
                    },
                ),
            )
        }
        return out
    }

    /**
     * Switch the desktop user among the bound garden family (2026-11-21).
     *
     * <p>The backend re-projects that member's apps onto the next config poll and notifies the
     * guard after commit, so the caller only needs [PolicyRuntime.requestSync] once this
     * succeeds. A refusal is shown verbatim: the backend answers with human-readable reasons,
     * and pretending a failed switch worked would leave the desktop on the wrong member.
     */
    suspend fun switchActiveMember(deviceNo: String, memberId: Long): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(deviceNo.isNotBlank()) { "missing deviceNo" }
                require(memberId > 0L) { "missing memberId" }
                val body = JSONObject().put("memberId", memberId)
                request("PUT", "/devices/current/active-member", authToken(), body)
                Unit
            }
        }

    /**
     * Verifies the target garden member's login password before a protected cloud switch
     * (2026-11-25). The backend owns the credential, rate limit and human-readable refusal;
     * the TV never stores the password and never logs it. [deviceNo] is accepted for parity with
     * the other calls — the credential in the header decides the device.
     */
    suspend fun verifySwitchPassword(
        deviceNo: String,
        memberId: Long,
        password: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(deviceNo.isNotBlank()) { "missing deviceNo" }
            require(memberId > 0L) { "missing memberId" }
            require(password.isNotEmpty()) { "missing password" }
            val body = JSONObject()
                .put("learnerId", memberId)
                .put("password", password)
            val json = request(
                "POST",
                "/devices/current/verify-switch-password",
                authToken(),
                body,
            )
            val result = json.optJSONObject("result")
            if (result == null || !result.optBoolean("verified", false)) {
                throw IOException("verify-switch-password result missing")
            }
            Unit
        }
    }

    override suspend fun reportUsage(
        deviceNo: String,
        recordId: Int,
        durationSeconds: Long,
        timeout: Boolean,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject()
                .put("recordId", recordId)
                .put("duration", durationSeconds)
                .put("packageName", DEVICE_TYPE)
                .put("isTimeout", timeout)
            request("POST", "/usage-records", authToken(), body)
            Unit
        }
    }

    /**
     * V6 rule usage batch. Statistics only: a failure never blocks the local rule engine, and
     * the caller keeps the events queued for retry.
     */
    suspend fun reportRuleUsage(
        deviceNo: String,
        events: List<RuleUsageEvent>,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (events.isEmpty()) return@runCatching Unit
            val body = JSONObject().put("events", RuleUsageCodec.toJsonArray(events))
            request("POST", "/devices/current/rule-usage", authToken(), body)
            Unit
        }
    }

    /**
     * Hosted focus-study progress (2026-11-29). The TV owns the study timer; these events only
     * feed the parent device card / records / study page. A failure keeps the queue for retry
     * and never blocks the local countdown. The preview WAF's CRS 943120 rule treats a JSON
     * `sessionId` without a Referer as a session-fixation attempt, so send the API origin.
     */
    suspend fun reportStudyFocus(
        deviceNo: String,
        events: List<StudyFocusEvent>,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (events.isEmpty()) return@runCatching Unit
            if (deviceNo.isBlank()) throw IOException("deviceNo is empty")
            val body = JSONObject().put("events", StudyFocusCodec.toApiJsonArray(events))
            request(
                "POST",
                "/devices/$deviceNo/study-focus",
                authToken(),
                body,
                referer = apiBase,
            )
            Unit
        }
    }

    /** Reads the per-device admin/unlock password. The MQTT command carries no plaintext. */
    suspend fun fetchPassword(deviceNo: String): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            val json = request("GET", "/devices/current/password", authToken())
            json.optString("result", "").trim().ifEmpty { null }
        }
    }

    /** TV parent-center -> cloud password sync. Uses the device token, never a user token. */
    suspend fun updatePassword(deviceNo: String, password: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                request(
                    "PUT",
                    "/devices/current/password",
                    authToken(),
                    JSONObject().put("password", password),
                )
                Unit
            }
        }

    /**
     * Applies the cloud password to the local PIN stores. If a local change is waiting for a
     * one-time sync, keep the local value; the parent center asks for the current PIN instead.
     * [force] is used for an explicit parent action (MQTT modify_password), which supersedes a
     * pending offline local change. [passwordVersion] is stored only after the cloud value has
     * been applied or already matches, so a failed sync is retried by the next config poll.
     */
    suspend fun syncPassword(
        deviceNo: String,
        passwordVersion: String? = null,
        force: Boolean = false,
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        if (!force && PolicyRuntime.isPasswordSyncPending()) {
            Log.i(TAG, "password sync pending; keeping local PIN")
            return@withContext Result.success(false)
        }
        fetchPassword(deviceNo).map { password ->
            if (password != null) {
                when (PolicyRuntime.applyCloudPin(password)) {
                    CloudPinApplyResult.APPLIED,
                    CloudPinApplyResult.UNCHANGED,
                    -> {
                        if (!passwordVersion.isNullOrBlank()) {
                            PolicyRuntime.setCloudPinVersion(passwordVersion)
                        }
                        if (force) PolicyRuntime.clearPasswordSyncPending()
                    }
                    // Legacy default before handoff: remember the fingerprint to avoid
                    // refetching it every poll. The handoff upload changes the fingerprint.
                    CloudPinApplyResult.IGNORED -> {
                        if (!passwordVersion.isNullOrBlank()) {
                            PolicyRuntime.setCloudPinVersion(passwordVersion)
                        }
                    }
                    CloudPinApplyResult.INVALID,
                    CloudPinApplyResult.NOT_READY,
                    -> Unit
                }
            }
            true
        }
    }

    /**
     * Called once per process start. A cloud binding is authoritative: an unbound TV returns to
     * NONE, while a still-bound TV keeps CLOUD. A network failure leaves the current mode alone.
     */
    suspend fun syncOnStartup() {
        if (PolicyModeCoordinator.mode != PolicyMode.CLOUD) return
        val state = PolicyRuntime.state.value
        val deviceNo = state.deviceNo
        if (deviceNo.isBlank()) return
        if (!state.bound) {
            // CLOUD without a local binding is a pending binding screen, not an unbind. Keep
            // the screen alive; the binding poll decides when it completes.
            return
        }
        checkBinding(deviceNo)
            .onSuccess { bound ->
                if (!bound) {
                    PolicyModeCoordinator.onCloudUnboundFromBackend()
                } else {
                    // Re-report metadata on startup so the phone's device page is current.
                    // This does not upload local rules: cloud and local data are independent.
                    reportDeviceInfo(deviceNo)
                        .onFailure { Log.w(TAG, "startup device info report failed", it) }
                    syncPassword(deviceNo)
                        .onFailure { Log.w(TAG, "startup password sync failed", it) }
                }
            }
            .onFailure { Log.w(TAG, "startup binding check failed", it) }
    }

    /**
     * Called by the binding screen after the parent app binds this deviceNo. The cloud guard
     * becomes RUNNING immediately; the first config check decides between PENDING/ACTIVE and
     * the "no grant yet" mini-program guide. The follow-up writes must finish even if the
     * binding screen leaves composition.
     */
    suspend fun onBound(deviceNo: String) {
        // Binding success is the mode switch. This also makes Back on the binding screen unable
        // to drop a confirmed TV back to NONE.
        Log.i(TAG, "binding confirmed by backend; switching to CLOUD")
        if (PolicyFlowTrace.enabled()) {
            PolicyFlowTrace.event("link.bound", "device" to deviceNo)
        }
        PolicyModeCoordinator.confirmCloudBinding()
        // PHONE-SEAM: after a phone is bound, fetch the Youxiaobei Orchard APK for the parent to
        // install. TV builds must never download a second app (AGENTS.md), so this is phone-only.
        if (ProductTraits.isPhone) {
            appContext?.let { com.acplus.tv.policy.phone.PhoneGardenApk.onBound(it) }
        }
        withContext(NonCancellable) {
            // A new binding is a new family: drop any previous family's CLOUD quiz source
            // before the backend resets its row.
            QuizConfigSync.onBindingConfirmed(deviceNo)
            // 2026-11-19: the scan binds the device and immediately reports its status. Device
            // metadata, guard status and mode are status only; local rules and the parent
            // password stay on the TV, so cloud and local configuration remain independent.
            // Report before fetchConfig so the parent app sees this TV as soon as it scans.
            reportDeviceInfo(deviceNo)
                .onFailure { Log.w(TAG, "device info report after bind failed", it) }
            reportGuardStatus(deviceNo)
                .onFailure { Log.w(TAG, "guard status report failed", it) }
            // confirmCloudBinding already reported the mode; the device and guard reports above
            // do not wait for the five-minute mode heartbeat.
            // 2026-11-12: 绑定不再上传本机答题配置。绑定后答题配置完全以云端为准
            // （题库孩子级配置 + TV 关卡），上报本机旧结构会覆盖云端并引入不兼容。
            // 保留下行拉取（fetchConfig → applyRemote）与 QuizConfigDocumentSync 的 QCD 同步。
            // 回滚：把 QuizConfigSync.LOCAL_QUIZ_UPLOAD_ENABLED 改回 true 并恢复此行。
            // QuizConfigSync.reportBinding(deviceNo)
            fetchConfig(deviceNo)
                .onSuccess { snapshot ->
                    Log.i(
                        TAG,
                        "config after bind: recordId=${snapshot.grant?.recordId ?: 0} " +
                            "status=${snapshot.grant?.status ?: 0} " +
                            "mode=${snapshot.remotePolicy?.mode} " +
                            "handoff=${snapshot.remotePolicy?.handoffState} " +
                            "quizVersion=${snapshot.quiz?.version ?: 0}",
                    )
                    PolicyFlowTrace.event(
                        "link.bound.config",
                        "device" to deviceNo,
                        "record" to (snapshot.grant?.recordId ?: 0L),
                        "grantStatus" to (snapshot.grant?.status ?: 0),
                        "mode" to snapshot.remotePolicy?.mode,
                        "member" to snapshot.activeMemberId,
                        "roster" to snapshot.members.size,
                    )
                    // Apply the family identity before any quiz sync: QCD resolves the QB
                    // child from cloudActiveMemberId, and syncing with the previous (or no)
                    // member could fetch the wrong child's document on the first binding.
                    PolicyRuntime.onCloudMembers(snapshot)
                    PolicyRuntime.onRemotePolicy(snapshot.remotePolicy)
                    PolicyRuntime.onCloudConfig(snapshot.grant)
                    QuizConfigSync.applyRemote(snapshot.quiz)
                    // The binding cleared the cloud quiz document. Now that the snapshot's
                    // active member is applied, fetch the child's document immediately
                    // instead of waiting for throttling or a later member-change event.
                    QuizConfigDocumentSync.requestSync(force = true)
                }
                .onFailure {
                    Log.w(TAG, "config fetch failed", it)
                    PolicyFlowTrace.event(
                        "link.bound.config",
                        "device" to deviceNo,
                        "ok" to false,
                        "error" to it.javaClass.simpleName,
                    )
                    // Keep the TV guarded and show the mini-program guide rather than Home.
                    PolicyRuntime.onCloudConfig(null)
                }
            syncPassword(deviceNo).onFailure {
                Log.w(TAG, "password sync after bind failed", it)
            }
        }
    }

    /** device_info.mac_address is not a real MAC on a TV app; it only needs to be unique/stable. */
    private fun macFor(deviceNo: String): String = "tv_app-$deviceNo"

    private fun parseAccessMode(raw: String): AccessMode =
        if (raw.equals("APPS", ignoreCase = true)) AccessMode.APPS else AccessMode.SCREEN

    private fun parsePackages(result: JSONObject): Set<String> {
        val out = linkedSetOf<String>()
        val list = result.optJSONArray("packageNameList")
        if (list != null) {
            for (i in 0 until list.length()) {
                list.optString(i, "").takeIf { it.isNotBlank() }?.let { out += it }
            }
            return out
        }
        val raw = result.optString("packageName", "")
        if (raw.isBlank()) return out
        if (raw.trim().startsWith("[")) {
            runCatching {
                val array = JSONArray(raw)
                for (i in 0 until array.length()) {
                    array.optString(i, "").takeIf { it.isNotBlank() }?.let { out += it }
                }
            }.onFailure { Log.w(TAG, "packageNameList parse failed", it) }
        } else {
            raw.split(',').map { it.trim() }.filter { it.isNotBlank() }.forEach { out += it }
        }
        return out
    }

    /**
     * The backend returns validEndTime and currentTime in server-local time. Only the delta
     * matters, so parse the clock part and count this window from the fetch instant. A
     * negative delta is treated as expired rather than adding a day: the backend's own
     * lazy settlement is the authority, and a just-expired record must not gain 24 hours.
     */
    private fun windowInfo(validEndTime: String, currentTime: String): Pair<Long?, String> {
        val label = endDisplay(validEndTime)
        val end = clockSeconds(validEndTime) ?: return null to label
        val now = clockSeconds(currentTime) ?: return null to label
        return (end - now).coerceAtLeast(0L) to label
    }

    /**
     * The phone app's format: "最晚今天HH:mm结束" / "最晚明天HH:mm结束" /
     * "最晚<date> HH:mm结束". Kept in the adapter because it needs app resources.
     */
    private fun endDisplay(raw: String): String {
        val text = raw.trim()
        val fallback = text.substringAfter(' ', text).take(5)
        val context = appContext ?: return fallback
        val clean = text.substringBefore('.')
        if (clean.isBlank()) return fallback
        val end = if (clean.contains('-')) {
            runCatching { LocalDateTime.parse(clean.replace(' ', 'T')) }.getOrNull()
        } else {
            runCatching { LocalDateTime.of(LocalDate.now(), LocalTime.parse(clean)) }.getOrNull()
        } ?: return fallback
        val time = String.format(Locale.getDefault(), "%02d:%02d", end.hour, end.minute)
        val today = LocalDate.now()
        return when (end.toLocalDate()) {
            today -> context.getString(R.string.policy_end_today, time)
            today.plusDays(1) -> context.getString(R.string.policy_end_tomorrow, time)
            else -> {
                val date = end.toLocalDate().format(
                    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                        .withLocale(Locale.getDefault()),
                )
                context.getString(R.string.policy_end_date, "$date $time")
            }
        }
    }

    private fun clockSeconds(raw: String): Long? {
        val text = raw.substringAfter(' ', raw).trim()
        val parts = text.split(':')
        if (parts.size < 2) return null
        val hour = parts[0].toIntOrNull() ?: return null
        val minute = parts[1].toIntOrNull() ?: return null
        val second = parts.getOrNull(2)?.substringBefore('.')?.toIntOrNull() ?: 0
        if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
        return hour.toLong() * 3600 + minute * 60 + second
    }

    private fun request(
        method: String,
        path: String,
        token: String?,
        body: JSONObject? = null,
        readTimeoutMs: Int = TIMEOUT_MS,
        referer: String? = null,
    ): JSONObject = requestRaw(
        method,
        path,
        token,
        body?.toString(),
        readTimeoutMs = readTimeoutMs,
        referer = referer,
    )

    /** Same request path, for endpoints that take a JSON array (icons/check). */
    private fun requestRaw(
        method: String,
        path: String,
        token: String?,
        bodyText: String? = null,
        base: String = apiBase,
        readTimeoutMs: Int = TIMEOUT_MS,
        referer: String? = null,
    ): JSONObject {
        val connection = (URL(base + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = TIMEOUT_MS
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json")
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
            if (referer != null) setRequestProperty("Referer", referer)
            if (bodyText != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                outputStream.use { it.write(bodyText.toByteArray(Charsets.UTF_8)) }
            }
        }
        try {
            val httpCode = connection.responseCode
            val stream = if (httpCode in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            // Never put the raw body in an exception: a malformed enroll/pair-code response can
            // contain the device token or pair code, and these exceptions reach Logcat and the UI.
            val json = if (text.isBlank()) {
                JSONObject()
            } else {
                try {
                    JSONObject(text)
                } catch (_: JSONException) {
                    JSONObject()
                }
            }
            if (httpCode !in 200..299) {
                val apiCode = json.optInt("code", httpCode)
                val message = json.optString("message", "").trim().take(160)
                throw ApiException(
                    httpCode,
                    apiCode,
                    if (message.isEmpty()) "HTTP $httpCode" else "HTTP $httpCode: $message",
                )
            }
            if (json.length() == 0) {
                throw IOException("invalid server response (HTTP $httpCode)")
            }
            val code = json.optInt("code", 200)
            if (code != 200) {
                val message = json.optString("message", "").trim().take(160)
                throw ApiException(
                    httpCode,
                    code,
                    if (message.isEmpty()) "API $code" else "API $code: $message",
                    businessMessage = message.ifEmpty { null },
                )
            }
            return json
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Both signals mean "this installation lost its credential" and must drive re-enroll or
     * unbind, not a retry-forever failure. See [isCredentialUnauthorized].
     */
    private fun Throwable?.isUnauthorized(): Boolean =
        this is ApiException && isCredentialUnauthorized(httpCode, apiCode)

    /** The business code matters to callers: 409 means "already enrolled/bound", not a failure. */
    private class ApiException(
        val httpCode: Int,
        val apiCode: Int,
        message: String,
        /** Only set for an HTTP 200 response carrying a business code: the backend's
         *  user-facing rejection text, already free of server internals. */
        val businessMessage: String? = null,
    ) : IOException(message)
}
