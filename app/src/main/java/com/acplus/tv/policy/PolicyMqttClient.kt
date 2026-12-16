package com.acplus.tv.policy

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.acplus.tv.BuildConfig
import com.planyourtv.policy.Activation
import com.planyourtv.policy.ForceLockRejectReason
import com.planyourtv.policy.ForceLockStartResult
import com.planyourtv.policy.PolicyFlowTrace
import com.planyourtv.policy.PolicyRuntime
import com.planyourtv.policy.PolicyVoiceBus
import com.planyourtv.policy.PolicyVoiceCue
import com.planyourtv.policy.RejectReason
import com.planyourtv.policy.SessionStartResult
import com.planyourtv.runtime.MqttCommandVerifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.eclipse.paho.client.mqttv3.IMqttActionListener
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.IMqttToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection

/**
 * Command-only MQTT channel.
 *
 * Config and usage stay on [PolicyCloud]'s HTTP host: one authoritative request/response path.
 * MQTT exists only so a parent's "提前结束"/"撤销下发" reaches the TV immediately instead of
 * waiting for the next config poll. A queued QoS 1 command plus the recordId check makes a
 * reconnect safe; a command for an old record is ignored by PolicyRuntime.
 *
 * The broker URL/topic prefix are build-time values; the username/password are fetched per
 * device over the ACTIVE v2 HTTPS channel and never compiled into the APK. An empty URL
 * disables this channel and leaves the HTTP path working.
 */
object PolicyMqttClient {
    private const val TAG = "PolicyMqtt"
    private const val RECONNECT_MS = 5_000L
    private const val COMMAND_TTL_MS = 60_000L
    private const val KEY_REFRESH_MS = 5 * 60_000L
    private const val KEY_MAX_AGE_MS = 10 * 60_000L
    private const val KEY_REFRESH_RETRY_MS = 30_000L
    private const val DEFAULT_PARENT_OVERRIDE_MS = 10 * 60_000L
    private const val APPLIED_COMMAND_LIMIT = 64

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)
    private val connecting = AtomicBoolean(false)
    private val subscribed = AtomicBoolean(false)
    private val preparingSubscribe = AtomicBoolean(false)
    private val clientRef = AtomicReference<MqttAsyncClient?>(null)
    private val keyRefreshNextAt = AtomicLong(0L)

    @Volatile
    private var keyRefreshJob: Job? = null

    private var currentDeviceNo = ""
    private var commandTopic = ""
    private var responseTopic = ""

    @Volatile
    private var appContext: Context? = null

    fun install(context: Context) {
        appContext = context.applicationContext
        val url = BuildConfig.TV_MQTT_URL.trim()
        if (url.isEmpty()) {
            Log.i(TAG, "TV_MQTT_URL is empty; MQTT command channel disabled")
            return
        }
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            combine(
                PolicyRuntime.state.map { it.bound to it.deviceNo },
                PolicyRuntime.cloudActive,
            ) { (bound, deviceNo), active -> Triple(active, bound, deviceNo) }
                .distinctUntilChanged()
                .collect { (active, bound, deviceNo) ->
                    if (active && bound && deviceNo.isNotBlank()) {
                        ensureConnected(deviceNo)
                    } else {
                        disconnect()
                    }
                }
        }
    }

    @Synchronized
    private fun ensureConnected(deviceNo: String) {
        val existing = clientRef.get()
        if (existing != null && existing.isConnected && currentDeviceNo == deviceNo) {
            // The connection may be up while the signing-key fetch is still pending. Retry the
            // subscription instead of returning without ever subscribing.
            if (!subscribed.get()) subscribeWhenReady(existing, deviceNo)
            return
        }
        if (connecting.get() && currentDeviceNo == deviceNo) return
        disconnect()
        connect(deviceNo)
    }

    @Synchronized
    private fun connect(deviceNo: String) {
        val url = BuildConfig.TV_MQTT_URL.trim()
        if (url.isEmpty()) return
        if (PolicyRuntime.deviceToken().isBlank()) {
            Log.w(TAG, "no ACTIVE device credential; refusing MQTT connection")
            return
        }
        // A production build that talks to HTTPS must also use TLS for MQTT. The dev broker
        // may stay on tcp:// while TV_API_BASE is plainly HTTP.
        if (BuildConfig.TV_API_BASE.startsWith("https://") && !url.startsWith("ssl://")) {
            Log.e(TAG, "refusing plaintext MQTT while the API uses HTTPS")
            return
        }
        val clientId = BuildConfig.TV_MQTT_CLIENT_PREFIX + deviceNo
        val topicPrefix = BuildConfig.TV_MQTT_TOPIC_PREFIX
        commandTopic = topicPrefix + "command/device/" + deviceNo
        responseTopic = topicPrefix + "response/device/" + deviceNo
        currentDeviceNo = deviceNo
        connecting.set(true)
        scope.launch {
            try {
                // Per-device account fetched over the ACTIVE v2 channel. Fail closed: never
                // fall back to a shared build-time username/password.
                val credentials = PolicyCloud.fetchMqttCredentials(deviceNo).getOrElse { error ->
                    connecting.set(false)
                    Log.w(TAG, "mqtt credentials unavailable; not connecting", error)
                    scheduleReconnect(deviceNo)
                    return@launch
                }
                val client = MqttAsyncClient(url, clientId, MemoryPersistence())
                client.setCallback(object : MqttCallbackExtended {
                    override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                        if (clientRef.get() !== client) return
                        val state = PolicyRuntime.state.value
                        if (!PolicyRuntime.cloudActive.value || !state.bound || state.deviceNo != deviceNo) {
                            disconnect()
                            return
                        }
                        Log.i(TAG, "connected=$reconnect $serverURI")
                        subscribed.set(false)
                        subscribeWhenReady(client, deviceNo)
                    }

                    override fun connectionLost(cause: Throwable?) {
                        if (clientRef.get() !== client) return
                        subscribed.set(false)
                        Log.w(TAG, "connection lost", cause)
                        // Reconnect ourselves so a rotated credential or revoked account is
                        // re-evaluated by the backend instead of being retried by Paho forever.
                        scheduleReconnect(deviceNo)
                    }

                    override fun messageArrived(topic: String?, message: MqttMessage?) {
                        if (clientRef.get() !== client) return
                        val payload = message?.payload?.toString(Charsets.UTF_8) ?: return
                        // Topic suffix is the deviceNo; the full topic also carries the deployment prefix.
                        PolicyFlowTrace.event(
                            "mqtt.recv",
                            "topic" to (topic?.substringAfterLast('/') ?: "-"),
                            "bytes" to payload.length,
                        )
                        onMessage(payload)
                    }

                    override fun deliveryComplete(token: IMqttDeliveryToken?) = Unit
                })
                clientRef.set(client)

                val options = MqttConnectOptions().apply {
                    isAutomaticReconnect = false
                    // V10 remote control is online-only: the server does not queue commands, and
                    // the TV must not replay a stop/start that was issued while it was offline.
                    // A clean session also drops the old persistent subscription state after a
                    // credential rotation. The parent re-reads state and re-issues if needed.
                    isCleanSession = true
                    keepAliveInterval = 20
                    connectionTimeout = 10
                    maxInflight = 10
                    // Paho 1.2.x leaves sslHostnameVerifier null by default, which disables
                    // hostname checks even when the certificate chain is valid. Use the
                    // platform verifier: a certificate issued for another host must never be
                    // accepted as this broker. There is no insecure fallback; a mismatch
                    // fails the connection like any other TLS error.
                    setSSLHostnameVerifier(HttpsURLConnection.getDefaultHostnameVerifier())
                    userName = credentials.username
                    password = credentials.password.toCharArray()
                }
                client.connect(options, null, object : IMqttActionListener {
                    override fun onSuccess(token: IMqttToken?) {
                        connecting.set(false)
                        Log.i(TAG, "connect requested: $clientId")
                    }

                    override fun onFailure(token: IMqttToken?, error: Throwable?) {
                        connecting.set(false)
                        Log.w(TAG, "connect failed: $clientId", error)
                        scheduleReconnect(deviceNo)
                    }
                })
            } catch (error: Throwable) {
                connecting.set(false)
                Log.w(TAG, "client setup failed", error)
                scheduleReconnect(deviceNo)
            }
        }
    }

    /**
     * The signing key is fetched before subscribing, so queued QoS 1 commands cannot arrive
     * while the TV still has an unknown/stale signing state. There is no unsigned fallback:
     * without an enabled, verified key the device never subscribes.
     */
    private fun subscribeWhenReady(client: MqttAsyncClient, deviceNo: String) {
        if (!preparingSubscribe.compareAndSet(false, true)) return
        scope.launch {
            try {
                if (!prepareCommandSigning(deviceNo)) {
                    Log.w(TAG, "command signing state unavailable; delaying subscribe")
                    scheduleReconnect(deviceNo)
                    return@launch
                }
                if (clientRef.get() !== client || !client.isConnected) return@launch
                Log.i(TAG, "subscribe $commandTopic")
                subscribe(client)
            } finally {
                preparingSubscribe.set(false)
            }
        }
    }

    private suspend fun prepareCommandSigning(deviceNo: String): Boolean {
        if (PolicyRuntime.deviceToken().isBlank()) return false
        val state = PolicyRuntime.commandSigning()
        // A recently fetched state is good enough for a reconnect. Fetching on every MQTT flap
        // would turn a flaky network into a key-endpoint rate-limit lockout; the periodic
        // refresh and keyId-mismatch path still pick up rotations and backend changes.
        if (state.known && state.enabled && state.fetchedAtMs > 0L &&
            System.currentTimeMillis() - state.fetchedAtMs <= KEY_MAX_AGE_MS
        ) {
            return true
        }
        val result = PolicyCloud.refreshCommandKey(deviceNo)
        if (result.isSuccess && result.getOrDefault(false)) return true
        Log.w(TAG, "command signing key refresh failed", result.exceptionOrNull())
        return false
    }

    private fun subscribe(client: MqttAsyncClient) {
        try {
            client.subscribe(commandTopic, 1, null, object : IMqttActionListener {
                override fun onSuccess(token: IMqttToken?) {
                    if (clientRef.get() !== client) return
                    subscribed.set(true)
                    startKeyRefresh(currentDeviceNo)
                }

                override fun onFailure(token: IMqttToken?, error: Throwable?) {
                    if (clientRef.get() !== client) return
                    subscribed.set(false)
                    Log.w(TAG, "subscribe failed: $commandTopic", error)
                    scheduleReconnect(currentDeviceNo)
                }
            })
        } catch (error: Throwable) {
            subscribed.set(false)
            Log.w(TAG, "subscribe threw", error)
            scheduleReconnect(currentDeviceNo)
        }
    }

    /** Picks up a backend key rotation without waiting for a reconnect. */
    private fun startKeyRefresh(deviceNo: String) {
        keyRefreshJob?.cancel()
        keyRefreshJob = scope.launch {
            while (isActive) {
                delay(KEY_REFRESH_MS)
                if (!subscribed.get() || currentDeviceNo != deviceNo) return@launch
                PolicyCloud.refreshCommandKey(deviceNo)
                    .onFailure { Log.w(TAG, "periodic command signing key refresh failed", it) }
            }
        }
    }

    private fun scheduleReconnect(deviceNo: String) {
        scope.launch {
            delay(RECONNECT_MS)
            val state = PolicyRuntime.state.value
            if (PolicyRuntime.cloudActive.value && state.bound && state.deviceNo == deviceNo) {
                ensureConnected(deviceNo)
            }
        }
    }

    private fun onMessage(payload: String) {
        val outer = runCatching { JSONObject(payload) }.getOrElse {
            // JSONException messages can include the raw payload; log the shape, not the body.
            Log.w(TAG, "invalid json")
            return
        }
        // Everything on the command topic must carry a backend signature. The decoded signed
        // payload, not the outer envelope, is authoritative.
        val json = requireSignedCommand(outer) ?: return
        val method = json.optString("method", "")
        PolicyFlowTrace.event(
            "mqtt.message",
            "method" to method.ifBlank { "-" },
            "bytes" to payload.length,
            "enabled" to json.optInt("isEnabled", 1),
            "configVersion" to json.optLong("configVersion", 0L),
            "policyVersion" to json.optLong("policyConfigVersion", 0L),
            "command" to json.optString("command", "").ifBlank { "-" },
        )
        if (method == "config_changed" && json.optInt("isEnabled", 1) == 0) {
            verifyUnbindThenApply("", "")
            return
        }
        if (method == "config_changed") {
            // Parent edits (guard mode, whitelist, password) arrive as a notice; pull the config
            // now so the TV reacts immediately instead of waiting for the next poll. Concurrent
            // fetches are deduped inside requestSync.
            PolicyRuntime.requestSync()
            // 2026-11-26: 果时可用性（余额/路线开关）不在 config 快照里，由独立接口提供。
            // config_changed 需同时刷新，否则家长改完「果时解锁」要等下一次轮询才生效。
            PolicyModeCoordinator.refreshHostedFruitFacts()
            if (json.optString("command", "").isBlank()) return
        }

        val command = json.optString("command", "")
        val commandId = json.optString("commandId", "")
        val correlationId = json.optString("correlationId", "")
        val bindStatus = json.optString("bind_status", "")
        val data = json.optJSONObject("data")
        val recordId = data?.optInt("recordId", 0) ?: 0
        // The signer puts issuedAt in the signed payload root. Older payloads may carry it in
        // data; prefer data when present so a delayed temporary unlock cannot outlive its TTL.
        val dataIssuedAt = data?.optLong("issuedAt", 0L) ?: 0L
        val issuedAt = if (dataIssuedAt > 0L) dataIssuedAt else json.optLong("issuedAt", 0L)
        val stale = issuedAt > 0 && System.currentTimeMillis() - issuedAt > COMMAND_TTL_MS
        PolicyFlowTrace.event(
            "mqtt.command",
            "method" to method,
            "command" to command,
            "commandId" to commandId,
            "correlationId" to correlationId,
            "recordId" to recordId,
            "bindStatus" to bindStatus,
            "stale" to stale,
            "hostedRule" to PolicyModeCoordinator.isHostedRuleActive(),
        )

        // A fruit replay must keep the exact reason/status of the first attempt: a redelivered
// rejection cannot become an accepted start just because the TV is now idle.
        if (commandId.isNotBlank() && command == "start_fruit_session") {
            previousFruitResult(commandId)?.let { previous ->
                ack(correlationId, previous.accepted, command, previous.reason, previous.status)
                return
            }
        }
        // A redelivered force command must replay the first result, including endAt. Recomputing
        // it would turn "already locking" into a fresh lock with a moved deadline.
        if (commandId.isNotBlank() && (command == "force_lock" || command == "force_unlock")) {
            previousForceResult(commandId)?.let { previous ->
                ackForceLock(correlationId, previous.success, previous.message, previous.endAt)
                return
            }
        }
        // QoS 1 can redeliver on the same connection. Replaying "start" would now hit BUSY and
        // look like a failure, so return the remembered result for the same commandId.
        if (commandId.isNotBlank()) {
            previousResult(commandId)?.let { handled ->
                ack(correlationId, handled, command)
                return
            }
        }

        // V10 remote control is online-only and short-lived. An untimestamped or expired V10
        // command is never executed; the phone must re-read state and re-issue.
        val hostedRule = PolicyModeCoordinator.isHostedRuleActive()
        val v10Command = command == "set_activation" ||
            command == "start_session" ||
            command == "start_fruit_session" ||
            command == "start_parent_override" ||
            command == "force_lock" ||
            command == "force_unlock"
        if (hostedRule && v10Command && (issuedAt <= 0L || stale)) {
            Log.i(TAG, "ignore stale or untimestamped command: $command")
            val message = if (stale) "命令已过期，请重新操作" else "命令无效，请重新操作"
            if (command == "force_lock" || command == "force_unlock") {
                ackForceLock(correlationId, false, message)
                if (commandId.isNotBlank()) {
                    rememberForceResult(commandId, ForceCommandResult(false, message))
                }
            } else {
                ack(correlationId, false, command, if (stale) "EXPIRED" else "INVALID_COMMAND")
            }
            return
        }
        if (hostedRule && command == "stop_session" && stale) {
            // An old stop must not end a segment that was started after it was issued.
            Log.i(TAG, "ignore stale stop_session")
            ack(correlationId, false, command, "EXPIRED")
            return
        }
        if (command == "start_single_session" && (issuedAt <= 0L || stale)) {
            // A queued timer must not start long after the parent asked for it.
            Log.i(TAG, "ignore stale or untimestamped start_single_session")
            ackResult(correlationId, false, command, "这次计时请求已经过期，请重新发送")
            return
        }

        // Unbind commands can be queued (QoS 1, non-clean session) from an old unbind and be
        // delivered after the parent has already re-bound. Verify the backend before dropping a
        // fresh binding; the periodic binding check remains the fallback.
        if (command == "bind_status_changed" && bindStatus == "unbind") {
            verifyUnbindThenApply(correlationId, command)
            return
        }

        val handled = when (command) {
            "set_activation" -> {
                val activation = parseActivation(data?.optString("activation", ""))
                val expectedVersion = data?.optLong("expectedVersion", -1L) ?: -1L
                val expectedEpoch = data?.optLong("expectedEpoch", Long.MIN_VALUE) ?: Long.MIN_VALUE
                val ok = hostedRule &&
                    activation != null &&
                    expectedVersion >= 0L &&
                    expectedEpoch != Long.MIN_VALUE &&
                    PolicyModeCoordinator.applyRemoteActivation(
                        activation,
                        expectedVersion,
                        expectedEpoch,
                    )
                if (hostedRule && activation != null) {
                    // SetActivation only flips the activation. Pull the mode-specific rules,
                    // windows and app lists as well so the TV runs the same snapshot the phone
                    // has just committed, including when this command was stale and was refused.
                    PolicyRuntime.requestSync()
                }
                ack(correlationId, ok, command)
                ok
            }
            "start_session" -> {
                val durationSeconds = data?.optLong("durationSeconds", 0L) ?: 0L
                val expectedEpoch = data?.optLong("expectedEpoch", Long.MIN_VALUE) ?: Long.MIN_VALUE
                val expiresAt = (data?.optLong("expiresAtEpochMs", 0L) ?: 0L).takeIf { it > 0L }
                val hasScope = data?.has("allowedPackages") == true
                val scope = if (hasScope) parsePackages(data?.optJSONArray("allowedPackages")) else null
                // TV-initiated direct / study rewards carry the member and an initiator marker.
                // They are the one record-less dispatch the child already confirmed, so match it
                // against the in-flight expectation and start it in the same ACK.
                val initiator = data?.optString("initiator", "")?.trim().orEmpty()
                val memberId = data?.optLong("memberId", 0L) ?: 0L
                // A0: a record-backed start is only an acceleration hint. The HTTP snapshot is
                // the sole authority for the recipient identity and the pending gate; arming
                // from MQTT here would show the button/voice before the avatar arrives. A direct
                // PTV dispatch (recordId <= 0) has no record to poll, so it keeps the direct arm.
                val recordBacked = recordId > 0
                val result = when {
                    !hostedRule -> SessionStartResult.Rejected(RejectReason.GUARD_DISABLED)
                    recordBacked -> {
                        PolicyRuntime.requestSync()
                        SessionStartResult.Pending
                    }
                    hasScope && scope == null ->
                        SessionStartResult.Rejected(RejectReason.GUARD_DISABLED)
                    else -> {
                        // A TV-initiated direct / study / fruit exchange is the one
                        // dispatch the child (or completed study round) already confirmed.
                        // Starting it here keeps the backend's record and the timer atomic: a
                        // refusal below ACKs false and rolls the booking back.
                        val autoStart = when (initiator) {
                            // Direct start and study rewards are TV-initiated and now start
                            // locally; no backend dispatch carries these markers anymore. A
                            // stale delivery goes through the normal pending gate instead of
                            // auto-starting.
                            "free_unlock", "study_reward" -> false
                            // Legacy fruit exchanges may still arrive as start_session;
                            // start_fruit_session remains the primary fruit command.
                            else -> PolicyModeCoordinator.consumeHostedFruitDispatch(
                                durationSeconds,
                            )
                        }
                        PolicyModeCoordinator.startRemoteManualSession(
                            durationSeconds = durationSeconds,
                            expectedEpoch = expectedEpoch,
                            allowedPackages = scope,
                            expiresAtEpochMs = expiresAt,
                            recordId = recordId,
                            autoStart = autoStart,
                        )
                    }
                }
                val ok = result is SessionStartResult.Started ||
                    result is SessionStartResult.Pending
                val rejectReason = (result as? SessionStartResult.Rejected)?.reason?.name
                if (rejectReason != null) {
                    Log.i(TAG, "start_session rejected: $rejectReason")
                }
                val status = when (result) {
                    SessionStartResult.Started -> "SESSION_ACTIVE"
                    SessionStartResult.Pending -> "SESSION_PENDING"
                    is SessionStartResult.Rejected -> null
                }
                PolicyFlowTrace.event(
                    "mqtt.start_session",
                    "recordId" to recordId,
                    "recordBacked" to recordBacked,
                    "duration" to durationSeconds,
                    "initiator" to initiator,
                    "memberId" to memberId,
                    "result" to (status ?: "REJECTED"),
                    "reason" to rejectReason,
                )
                ack(correlationId, ok, command, rejectReason, status)
                ok
            }
            "start_fruit_session" -> {
                // Uniapp fruit exchange (2026-11-25). The parent already confirmed in the
                // orchard page, so an idle TV starts immediately; a busy TV rejects with a
                // reason and the backend rolls the fruit debit back.
                val receivedAt = SystemClock.elapsedRealtime()
                val durationSeconds = data?.optLong("durationSeconds", 0L) ?: 0L
                val expectedEpoch =
                    data?.optLong("expectedEpoch", Long.MIN_VALUE) ?: Long.MIN_VALUE
                val expiresAt = (data?.optLong("expiresAtEpochMs", 0L) ?: 0L).takeIf { it > 0L }
                val memberId = data?.optLong("memberId", 0L) ?: 0L
                val hasScope = data?.has("allowedPackages") == true
                val scope = if (hasScope) parsePackages(data?.optJSONArray("allowedPackages")) else null
                val result = when {
                    !hostedRule -> SessionStartResult.Rejected(RejectReason.GUARD_DISABLED)
                    hasScope && scope == null ->
                        SessionStartResult.Rejected(RejectReason.INVALID_SCOPE)
                    else -> PolicyModeCoordinator.startRemoteFruitSession(
                        durationSeconds = durationSeconds,
                        expectedEpoch = expectedEpoch,
                        allowedPackages = scope,
                        expiresAtEpochMs = expiresAt,
                        memberId = memberId,
                    )
                }
                val ok = result is SessionStartResult.Started
                val rejectReason = (result as? SessionStartResult.Rejected)?.reason?.name
                val status = if (ok) "SESSION_ACTIVE" else null
                if (rejectReason != null) {
                    Log.i(TAG, "start_fruit_session rejected: $rejectReason")
                }
                PolicyFlowTrace.event(
                    "mqtt.start_fruit_session",
                    "duration" to durationSeconds,
                    "memberId" to memberId,
                    "pkgs" to scope?.size,
                    "result" to (status ?: "REJECTED"),
                    "reason" to rejectReason,
                    "elapsedMs" to (SystemClock.elapsedRealtime() - receivedAt),
                )
                ack(correlationId, ok, command, rejectReason, status)
                if (commandId.isNotBlank()) {
                    rememberFruitResult(
                        commandId,
                        FruitCommandResult(ok, rejectReason, status),
                    )
                }
                true
            }
            "start_parent_override" -> {
                val requested = data?.optLong("durationSeconds", 0L) ?: 0L
                val durationMs = if (requested > 0L) {
                    requested.coerceIn(60L, 24L * 60L * 60L) * 1_000L
                } else {
                    DEFAULT_PARENT_OVERRIDE_MS
                }
                val ok = hostedRule &&
                    PolicyModeCoordinator.setTemporaryUnlock(true, durationMs)
                ack(correlationId, ok, command)
                ok
            }
            "force_lock" -> {
                // Phone/MQTT control for the hosted rule guard. The signed envelope is the parent
                // proof, so this path skips the LOCAL Web PIN and setup checks; the runtime still
                // requires a child-mode guard phase and supersedes a temporary unlock. The phone
                // reads success + data.endAt for its countdown.
                val minutes = data?.optInt("durationMinutes", 0) ?: 0
                val result = PolicyModeCoordinator.beginForceLockFromRemote(minutes)
                val success = result is ForceLockStartResult.Started ||
                    result is ForceLockStartResult.AlreadyActive
                val rejectReason = (result as? ForceLockStartResult.Rejected)?.reason
                val message = if (success) {
                    "电视已强制锁屏"
                } else {
                    forceLockRejectMessage(rejectReason)
                }
                val endAt = if (success) {
                    PolicyModeCoordinator.state.value.forceLockUntilEpochMs
                } else {
                    0L
                }
                PolicyFlowTrace.event(
                    "mqtt.force_lock",
                    "minutes" to minutes,
                    "ok" to success,
                    "reason" to rejectReason?.name,
                )
                ackForceLock(correlationId, success, message, endAt)
                if (commandId.isNotBlank()) {
                    rememberForceResult(commandId, ForceCommandResult(success, message, endAt))
                }
                // Acked here with the phone-shaped payload; the generic tail must not re-ack.
                true
            }
            "force_unlock" -> {
                // Idempotent: an unlock after natural expiry is still accepted so the phone can
                // clear a device row that missed the transition.
                val ok = PolicyModeCoordinator.cancelForceLockFromRemote()
                val message = if (ok) {
                    "已解除强制锁屏"
                } else {
                    "电视当前不在远程守护模式，无法解除强制锁屏"
                }
                PolicyFlowTrace.event("mqtt.force_unlock", "ok" to ok)
                ackForceLock(correlationId, ok, message)
                if (commandId.isNotBlank()) {
                    rememberForceResult(commandId, ForceCommandResult(ok, message))
                }
                true
            }
            "stop_session" -> if (hostedRule) {
                PolicyModeCoordinator.stopRemoteSession(recordId)
            } else {
                PolicyRuntime.onRemoteStop(recordId)
            }
            "cancel_session" -> if (hostedRule) {
                PolicyModeCoordinator.cancelRemoteSession(recordId)
            } else {
                PolicyRuntime.onRemoteCancel(recordId)
            }
            "modify_password" -> {
                // The payload carries no password. The TV pulls it over HTTPS with its device
                // token, so a queued command cannot leak a stale plaintext password.
                scope.launch {
                    // An explicit parent save is authoritative even if the TV still has a
                    // pending local change; the backend value wins.
                    val ok = PolicyCloud.syncPassword(currentDeviceNo, force = true)
                        .getOrDefault(false)
                    ack(correlationId, ok, command)
                }
                true
            }
            "start_single_session" -> {
                // The orchard page is the remote replacement for the TV's own parent Web timer:
                // align the active member, then reuse the local manual start (one execution
                // chain). Off-thread because the member switch needs HTTP plus a config fetch.
                val minutes = data?.optInt("durationMinutes", 0) ?: 0
                val memberId = data?.optLong("memberId", 0L) ?: 0L
                scope.launch {
                    val outcome = PolicyModeCoordinator.startRemoteSingleSession(minutes, memberId)
                    PolicyFlowTrace.event(
                        "mqtt.start_single_session",
                        "minutes" to minutes,
                        "memberId" to memberId,
                        "ok" to outcome.ok,
                    )
                    ackResult(correlationId, outcome.ok, command, outcome.message)
                    if (commandId.isNotBlank()) rememberResult(commandId, outcome.ok)
                }
                // The generic tail must not ack or remember the real result before the member
                // sync and the local admission finish.
                true
            }
            "wallpaper_preload", "wallpaper_media" -> {
                // Kids wallpaper is now configured from the device-local personalization
                // service, so the old uniapp/cloud media chain must not download anything.
                // Rejecting explicitly keeps a stale backend from believing it succeeded.
                Log.w(TAG, "legacy cloud wallpaper command rejected command=$command")
                ack(correlationId, false, command)
                false
            }
            "tmp_unlock_monitor", "pause_guard" -> {
                if (stale) {
                    // The verifier already rejected expired envelopes; this also covers a
                    // delayed unlock whose signed data.issuedAt is older than the UI TTL.
                    Log.i(TAG, "ignore stale temporary unlock")
                    false
                } else {
                    val wasPaused = PolicyModeCoordinator.isTemporaryUnlocked()
                    val ok = PolicyModeCoordinator.setTemporaryUnlock(true)
                    if (ok && !wasPaused) {
                        PolicyVoiceBus.emit(PolicyVoiceCue.TEMP_UNLOCK)
                    }
                    ack(correlationId, ok, command)
                    ok
                }
            }
            "tmp_lock_monitor", "start_guard" -> {
                // LockSurfaceRelay fronts Aerial from the guard-state edge; do not also
                // bring Home forward here, or countdown and remote restore drift apart.
                val wasPaused = PolicyModeCoordinator.isTemporaryUnlocked()
                val ok = PolicyModeCoordinator.setTemporaryUnlock(false)
                if (ok && wasPaused) {
                    PolicyVoiceBus.emit(PolicyVoiceCue.GUARD_RESUMED)
                }
                ack(correlationId, ok, command)
                ok
            }
            "request_status_check" -> {
                // Read-only: the parent opened the remote status page and wants fresh data.
                // The heartbeat is the only report path, so run one now; it carries a fresh
                // GuardHealth snapshot. Nothing on the device changes.
                PolicyModeCoordinator.reportStatusCheckNow()
                ack(correlationId, true, command)
                true
            }
            else -> {
                Log.i(TAG, "ignore command: $command")
                false
            }
        }
        PolicyFlowTrace.event(
            "mqtt.result",
            "command" to command,
            "recordId" to recordId,
            "handled" to handled,
        )
        if (commandId.isNotBlank() && command != "start_fruit_session") {
            rememberResult(commandId, handled)
        }
        if (command == "stop_session" || command == "cancel_session") {
            ack(correlationId, handled, command)
        }
    }

    /** AUTO is deliberately rejected: local execution no longer has an automatic mode. */
    private fun parseActivation(raw: String?): Activation? = when (raw?.uppercase(java.util.Locale.ROOT)) {
        Activation.MANUAL.name -> Activation.MANUAL
        else -> null
    }

    /** Strict: a malformed scope rejects the command instead of widening it to all apps. */
    private fun parsePackages(array: org.json.JSONArray?): Set<String>? {
        if (array == null) return null
        val packages = LinkedHashSet<String>()
        for (index in 0 until array.length()) {
            val raw = array.opt(index) as? String ?: return null
            val value = raw.trim()
            if (value.isEmpty()) return null
            packages.add(value)
        }
        return packages
    }

    private val appliedCommands = object :
        LinkedHashMap<String, Boolean>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Boolean>?,
        ): Boolean = size > APPLIED_COMMAND_LIMIT
    }

    private data class FruitCommandResult(
        val accepted: Boolean,
        val reason: String?,
        val status: String?,
    )

    /** Fruit dedup keeps the rejection reason; the generic map only remembers a Boolean. */
    private val fruitCommandResults = object :
        LinkedHashMap<String, FruitCommandResult>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, FruitCommandResult>?,
        ): Boolean = size > APPLIED_COMMAND_LIMIT
    }

    private fun previousResult(commandId: String): Boolean? =
        synchronized(appliedCommands) { appliedCommands[commandId] }

    private fun rememberResult(commandId: String, handled: Boolean) {
        synchronized(appliedCommands) { appliedCommands[commandId] = handled }
    }

    private fun previousFruitResult(commandId: String): FruitCommandResult? =
        synchronized(fruitCommandResults) { fruitCommandResults[commandId] }

    private fun rememberFruitResult(commandId: String, result: FruitCommandResult) {
        synchronized(fruitCommandResults) { fruitCommandResults[commandId] = result }
    }

    private data class ForceCommandResult(
        val success: Boolean,
        val message: String,
        val endAt: Long = 0L,
    )

    /** Force replay keeps the phone-shaped result; the generic map only remembers a Boolean. */
    private val forceCommandResults = object :
        LinkedHashMap<String, ForceCommandResult>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, ForceCommandResult>?,
        ): Boolean = size > APPLIED_COMMAND_LIMIT
    }

    private fun previousForceResult(commandId: String): ForceCommandResult? =
        synchronized(forceCommandResults) { forceCommandResults[commandId] }

    private fun rememberForceResult(commandId: String, result: ForceCommandResult) {
        synchronized(forceCommandResults) { forceCommandResults[commandId] = result }
    }

    /** Parent-readable refusals for the phone; the code path never exposes internal names. */
    private fun forceLockRejectMessage(reason: ForceLockRejectReason?): String = when (reason) {
        ForceLockRejectReason.NOT_READY -> "电视守护服务正在启动，请稍后重试"
        ForceLockRejectReason.NOT_LOCAL -> "电视当前不在远程守护模式，无法强制锁屏"
        ForceLockRejectReason.NOT_CHILD_MODE -> "电视当前不处于可锁屏的守护状态"
        ForceLockRejectReason.SETUP_REQUIRED -> "电视尚未完成家长设置，请先在电视上完成设置"
        ForceLockRejectReason.PIN_NOT_SET -> "电视尚未设置家长密码，请先在电视上设置"
        ForceLockRejectReason.INVALID_DURATION -> "锁屏时长需在 1-1440 分钟之间"
        null -> "电视无法强制锁屏，请稍后重试"
    }

    /**
     * Returns the signed payload, or null when the TV must ignore the message. Without an ACTIVE
     * credential, a fetched key, and a valid ECDSA signature there is no execution path.
     */
    private fun requireSignedCommand(json: JSONObject): JSONObject? {
        if (PolicyRuntime.deviceToken().isBlank()) return null
        val state = PolicyRuntime.commandSigning()
        if (!state.known || !state.enabled) {
            Log.w(TAG, "drop command: command signing state unavailable")
            refreshCommandSigningKey()
            return null
        }
        val verified = MqttCommandVerifier.verify(json, currentDeviceNo, state)
        if (verified == null) {
            Log.w(TAG, "drop command: signature rejected")
            if (json.optString("keyId", "") != state.keyId) refreshCommandSigningKey()
            return null
        }
        return verified
    }

    private fun refreshCommandSigningKey() {
        val now = SystemClock.elapsedRealtime()
        val next = keyRefreshNextAt.get()
        if (now < next || !keyRefreshNextAt.compareAndSet(next, now + KEY_REFRESH_RETRY_MS)) return
        val deviceNo = currentDeviceNo
        if (deviceNo.isBlank() || PolicyRuntime.deviceToken().isBlank()) return
        scope.launch {
            PolicyCloud.refreshCommandKey(deviceNo)
                .onFailure { Log.w(TAG, "command signing key refresh failed", it) }
        }
    }

    /**
     * A queued MQTT unbind may belong to an older binding generation. Only apply it when the
     * backend currently says the device is unbound; a network failure keeps the local binding
     * and lets the periodic binding watch decide later.
     */
    private fun verifyUnbindThenApply(correlationId: String, command: String) {
        scope.launch {
            val state = PolicyRuntime.state.value
            if (!state.bound || state.deviceNo.isBlank()) return@launch
            val binding = PolicyCloud.checkBinding(state.deviceNo)
            if (binding.isSuccess && !binding.getOrThrow()) {
                val handled = PolicyModeCoordinator.onCloudUnboundFromBackend()
                ack(correlationId, handled, command)
            } else {
                Log.w(
                    TAG,
                    "ignoring unbind command; backend binding is still ${binding.getOrNull() ?: "unknown"}",
                )
            }
        }
    }

    private fun ack(
        correlationId: String,
        handled: Boolean,
        command: String,
        reason: String? = null,
        status: String? = null,
    ) {
        val client = clientRef.get() ?: return
        if (!client.isConnected || correlationId.isBlank()) return
        val payload = JSONObject().apply {
            put("correlationId", correlationId)
            put("success", true)
            put("code", 200)
            put("message", if (handled) "已处理" else "已收到但忽略")
            // The backend and phone must be able to distinguish "executed" from "received
            // but rejected"; success=true only means the envelope was processed.
            val data = JSONObject().put("accepted", handled)
            if (reason != null) data.put("reason", reason)
            if (status != null) {
                data.put("status", status)
            } else if (command == "cancel_session" && handled) {
                data.put("status", "SESSION_CANCELED")
            }
            put("data", data)
        }
        val message = MqttMessage(payload.toString().toByteArray(Charsets.UTF_8)).apply { qos = 1 }
        runCatching { client.publish(responseTopic, message) }
            .onFailure { Log.w(TAG, "ack failed", it) }
    }

    /**
     * Ack with an explicit success flag. Policy commands keep the TV-wide contract
     * (success=true only means the envelope was processed; the real result is data.accepted),
     * but the orchard single-session command is read by the phone page as success/message —
     * the same shape the guardian APK returns — so a refusal must be visible there.
     */
    private fun ackResult(
        correlationId: String,
        success: Boolean,
        command: String,
        message: String,
    ) {
        val client = clientRef.get() ?: return
        if (!client.isConnected || correlationId.isBlank()) return
        val payload = JSONObject().apply {
            put("correlationId", correlationId)
            put("success", success)
            put("code", if (success) 200 else 400)
            put("message", message)
            put("data", JSONObject().put("accepted", success))
        }
        val outgoing = MqttMessage(payload.toString().toByteArray(Charsets.UTF_8)).apply { qos = 1 }
        runCatching { client.publish(responseTopic, outgoing) }
            .onFailure { Log.w(TAG, "ack failed", it) }
    }

    /**
     * The phone force-lock page reads success/message and data.endAt, matching the orchard
     * single-session ACK. `accepted` stays for the generic device result contract.
     */
    private fun ackForceLock(
        correlationId: String,
        success: Boolean,
        message: String,
        endAt: Long = 0L,
    ) {
        val client = clientRef.get() ?: return
        if (!client.isConnected || correlationId.isBlank()) return
        val payload = JSONObject().apply {
            put("correlationId", correlationId)
            put("success", success)
            put("code", if (success) 200 else 400)
            put("message", message)
            val data = JSONObject().put("accepted", success)
            if (success && endAt > 0L) data.put("endAt", endAt)
            put("data", data)
        }
        val outgoing = MqttMessage(payload.toString().toByteArray(Charsets.UTF_8)).apply { qos = 1 }
        runCatching { client.publish(responseTopic, outgoing) }
            .onFailure { Log.w(TAG, "ack failed", it) }
    }

    @Synchronized
    private fun disconnect() {
        keyRefreshJob?.cancel()
        keyRefreshJob = null
        subscribed.set(false)
        preparingSubscribe.set(false)
        currentDeviceNo = ""
        connecting.set(false)
        val client = clientRef.getAndSet(null) ?: return
        scope.launch {
            runCatching {
                if (client.isConnected) client.disconnectForcibly(0, 1_000)
                client.close()
            }.onFailure { Log.w(TAG, "disconnect failed", it) }
        }
    }
}
