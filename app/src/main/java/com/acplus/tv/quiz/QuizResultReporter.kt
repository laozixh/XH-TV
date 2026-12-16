package com.acplus.tv.quiz

import android.util.Log
import androidx.annotation.VisibleForTesting
import com.planyourtv.policy.PolicyFlowTrace
import com.planyourtv.policy.quiz.QuizItem
import com.planyourtv.policy.quiz.QuizSession
import com.planyourtv.quiz.UploadOutbox
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Durable result-report outbox for locally executed cloud rounds.
 *
 * The round itself never waits for the network: settlement and timing are
 * already final on the TV. This reporter only mirrors them to the two ledgers
 * (main backend record + QB per-question snapshot). Every finished round is
 * written to [UploadOutbox] first — placeholder at settlement, final grant when
 * the child actually starts the reward session — and uploaded from a 15s loop.
 * A failed upload is retried with backoff until it succeeds or is rejected
 * permanently (400/403/404/409), so a network drop only delays the record.
 *
 * The outbox row is transport-only. Its payload is the full product body:
 * `{learnerId, runUid, mainBody, answers}`.
 */
object QuizResultReporter {
    private const val TAG = "QuizResultReporter"
    private const val KIND = "quiz.result"
    private const val TICK_MS = 15_000L
    private const val MIN_BACKOFF_MS = 15_000L
    private const val MAX_BACKOFF_MS = 10 * 60_000L

    /** Rows unfinalized for this long are released as "finished, nothing granted". */
    private const val ORPHAN_GRACE_MS = 24L * 60 * 60 * 1000

    /**
     * 终局拒绝：主后端 400/403/409、QB 400/404、路由不存在。其余（网络、500/503、
     * 401 鉴权暂不可用）都按可重试处理——上报宁可延迟也不丢。
     */
    private val TERMINAL_CODES = setOf(400, 403, 404, 409)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val flushing = AtomicBoolean(false)
    private var job: Job? = null

    /** Starts the retry loop and uploads any rows a previous process left behind. */
    @Synchronized
    fun start(context: android.content.Context) {
        if (!UploadOutbox.init(context.applicationContext)) {
            Log.e(TAG, "result outbox init failed; finished rounds cannot be reported")
        }
        if (job == null) {
            job = scope.launch {
                while (isActive) {
                    delay(TICK_MS)
                    flushOnce()
                }
            }
        }
        scope.launch { flushOnce() }
    }

    /**
     * First phase, called by the settlement path: the round is finished and the
     * answers are final, but the granted seconds are not known until the child
     * actually starts the reward session. The placeholder keeps every other
     * field, so a crash before finalize still uploads a valid "nothing granted"
     * body instead of losing the round.
     */
    fun enqueue(session: QuizSession): Boolean {
        val runUid = session.cloudRunUid ?: return false
        if (!UploadOutbox.isReady()) {
            Log.e(TAG, "result outbox unavailable; run=$runUid is not queued")
            PolicyFlowTrace.event("quiz.result.outbox_missing", "run" to runUid)
            return false
        }
        val payload = try {
            buildPayload(session, earnedSecondsOf(session), grantedSeconds = 0).toString()
        } catch (error: Exception) {
            // 上报永远不能影响本地答题与计时：构造失败只记录，不抛出。
            Log.e(TAG, "result payload build failed at settlement: run=$runUid", error)
            PolicyFlowTrace.event("quiz.result.enqueue_failed", "run" to runUid)
            return false
        }
        val queued = UploadOutbox.enqueue(KIND, dedupeKey(runUid), payload)
        PolicyFlowTrace.event(
            "quiz.result.enqueue",
            "run" to runUid,
            "queued" to queued,
            "answers" to runUidAnswerCount(session),
        )
        if (!queued) Log.e(TAG, "result row not queued: run=$runUid")
        return queued
    }

    /**
     * Second phase, called when the reward session start is resolved: replace
     * the placeholder with the final grant and make the row uploadable.
     * [grantedSeconds] is the locally granted session length (0 when the round
     * earned nothing or the start was refused).
     */
    fun finalize(session: QuizSession, grantedSeconds: Int): Boolean {
        val runUid = session.cloudRunUid ?: return false
        if (!UploadOutbox.isReady()) {
            Log.e(TAG, "result outbox unavailable; run=$runUid cannot be finalized")
            return false
        }
        val earned = earnedSecondsOf(session)
        val granted = clampGrant(earned, grantedSeconds)
        if (granted != grantedSeconds) {
            // A running session longer than this round earned is not this round's
            // own grant. The server rejects granted > earned outright, which would
            // drop the whole round record; clamp to the round's own maximum and
            // leave the mismatch in the trace.
            Log.w(
                TAG,
                "grant clamped: run=$runUid requested=$grantedSeconds actual=$granted earned=$earned",
            )
            PolicyFlowTrace.event(
                "quiz.result.grant_clamped",
                "run" to runUid,
                "requested" to grantedSeconds,
                "granted" to granted,
                "earned" to earned,
            )
        }
        val payload = try {
            buildPayload(session, earned, granted).toString()
        } catch (error: Exception) {
            Log.e(TAG, "result payload build failed at finalize: run=$runUid", error)
            PolicyFlowTrace.event("quiz.result.finalize_failed", "run" to runUid)
            return false
        }
        val queued = UploadOutbox.finalize(KIND, dedupeKey(runUid), payload)
        PolicyFlowTrace.event(
            "quiz.result.finalize",
            "run" to runUid,
            "granted" to granted,
            "earned" to earned,
            "queued" to queued,
        )
        if (queued) scope.launch { flushOnce() }
        return queued
    }

    /** Uploads immediately; the periodic loop also picks rows up on its own. */
    fun flushSoon() {
        scope.launch { flushOnce() }
    }

    /** Drops every queued row; only for the owner unbind (rows belong to that family). */
    @Synchronized
    fun clear() {
        UploadOutbox.clear(KIND)
    }

    @VisibleForTesting
    internal fun flushOnceForTest(nowMs: Long = System.currentTimeMillis()) = flushOnce(nowMs)

    private fun flushOnce(nowMs: Long = System.currentTimeMillis()) {
        if (!UploadOutbox.isReady()) return
        if (!flushing.compareAndSet(false, true)) return
        try {
            UploadOutbox.sweepOrphans(nowMs, ORPHAN_GRACE_MS)
            for (entry in UploadOutbox.due(KIND, nowMs)) {
                upload(entry)
            }
        } finally {
            flushing.set(false)
        }
    }

    private fun upload(entry: UploadOutbox.Entry) {
        val parsed = try {
            JSONObject(entry.payload)
        } catch (error: JSONException) {
            drop(entry, "payload is not valid json", error)
            return
        }
        val learnerId = parsed.optLong("learnerId", 0L)
        val runUid = parsed.optString("runUid", "").trim()
        val mainBody = parsed.optJSONObject("mainBody")
        val answers = parsed.optJSONArray("answers")
        if (learnerId <= 0L || runUid.isEmpty() || mainBody == null || answers == null) {
            drop(entry, "payload is incomplete", null)
            return
        }
        try {
            CloudRunClient.reportLocalResult(learnerId, runUid, mainBody, answers)
            UploadOutbox.remove(entry.id)
            PolicyFlowTrace.event(
                "quiz.result.reported",
                "run" to runUid,
                "attempts" to entry.attempts,
            )
        } catch (error: QbClient.QbException) {
            if (error.httpCode in TERMINAL_CODES || error.apiCode in TERMINAL_CODES) {
                drop(
                    entry,
                    "rejected http=${error.httpCode} code=${error.apiCode} " +
                        "message=${error.businessMessage ?: error.message}",
                    error,
                )
            } else {
                retry(entry, "http=${error.httpCode} code=${error.apiCode}", error)
            }
        } catch (error: QbClient.QbContractException) {
            drop(entry, "contract: ${error.message}", error)
        } catch (error: IOException) {
            retry(entry, error.message ?: "network", error)
        } catch (error: RuntimeException) {
            // A deterministic bug would otherwise spin forever at the capped
            // backoff; that is still preferable to silently dropping the record.
            retry(entry, error.message ?: error.javaClass.simpleName, error)
        }
    }

    private fun drop(entry: UploadOutbox.Entry, reason: String, error: Throwable?) {
        UploadOutbox.remove(entry.id)
        Log.e(TAG, "result row dropped: key=${entry.dedupeKey} reason=$reason", error)
        PolicyFlowTrace.event(
            "quiz.result.dropped",
            "key" to entry.dedupeKey,
            "attempts" to entry.attempts,
            "reason" to reason.take(200),
        )
    }

    private fun retry(entry: UploadOutbox.Entry, reason: String, error: Throwable?) {
        val attempts = entry.attempts + 1
        val backoff = min(MIN_BACKOFF_MS * attempts, MAX_BACKOFF_MS)
        UploadOutbox.markAttempt(
            entry.id,
            System.currentTimeMillis() + backoff,
            reason.take(500),
        )
        Log.w(
            TAG,
            "result upload failed; retrying: key=${entry.dedupeKey} attempt=$attempts " +
                "in=${backoff}ms reason=$reason",
            error,
        )
    }

    /** The main backend accepts grantedSeconds only within 0..earnedSeconds. */
    @VisibleForTesting
    internal fun clampGrant(earnedSeconds: Int, grantedSeconds: Int): Int =
        grantedSeconds.coerceIn(0, earnedSeconds.coerceAtLeast(0))

    private fun dedupeKey(runUid: String) = "$KIND:$runUid"

    private fun runUidAnswerCount(session: QuizSession): Int =
        session.run?.submissions?.size ?: 0

    private fun earnedSecondsOf(session: QuizSession): Int {
        val run = session.run ?: return 0
        return if (session.originSchemaVersion >= 6) {
            run.earnedSeconds
        } else {
            run.earnedMinutes * 60
        }
    }

    /**
     * The exact bodies both upload steps consume. Called once at settlement
     * (granted = 0) and once at finalize; every other field is derived from the
     * frozen session record, so the two calls agree byte for byte apart from
     * the grant.
     */
    @VisibleForTesting
    internal fun buildPayload(
        session: QuizSession,
        earnedSeconds: Int,
        grantedSeconds: Int,
    ): JSONObject {
        val runUid = session.cloudRunUid
            ?: throw IllegalStateException("not a unified cloud run")
        val run = session.run ?: throw IllegalStateException("run is missing")
        val learnerId = session.cloudMemberId
            ?: throw IllegalStateException("learner identity is missing")
        val startedAtMs = run.startedAt
        if (startedAtMs <= 0L) throw IllegalStateException("round start time is missing")
        var finishedAtMs = 0L
        for (submission in run.submissions) {
            if (submission.answeredAt > finishedAtMs) finishedAtMs = submission.answeredAt
        }
        if (finishedAtMs <= 0L) throw IllegalStateException("round has no answered questions")
        if (finishedAtMs < startedAtMs) {
            throw IllegalStateException("round finished before it started")
        }

        val itemsById = session.items.associateBy { it.questionId }
        val counts = JSONObject()
        for (difficulty in DIFFICULTY_KEYS) {
            counts.put(difficulty, JSONObject().put("correct", 0).put("wrong", 0).put("timeout", 0))
        }
        val answers = JSONArray()
        var answered = 0
        for (item in session.items) {
            val submission = run.submissions.firstOrNull { it.questionId == item.questionId }
                ?: throw IllegalStateException("round has an unanswered question")
            val orderNo = CloudRunClient.orderNoOf(item.questionId)
                ?: throw IllegalStateException("question id is not a cloud run id")
            val key = difficultyKey(item)
            val detail = counts.getJSONObject(key)
            when {
                submission.correct -> detail.put("correct", detail.getInt("correct") + 1)
                submission.timedOut -> detail.put("timeout", detail.getInt("timeout") + 1)
                else -> detail.put("wrong", detail.getInt("wrong") + 1)
            }
            answers.put(answerBody(item, submission, orderNo))
            answered++
        }
        if (answered == 0 || answered > run.submissions.size) {
            throw IllegalStateException("answer count disagrees with submissions")
        }
        if (itemsById.size != session.items.size) {
            throw IllegalStateException("round carries duplicate question ids")
        }

        val mainBody = JSONObject()
            .put("startedAtMs", startedAtMs)
            .put("finishedAtMs", finishedAtMs)
            .put("earnedSeconds", earnedSeconds)
            .put("grantedSeconds", grantedSeconds)
            .put("counts", counts)
        val deviceNo = session.cloudRunRequest?.optString("deviceNo", "").orEmpty().trim()
        if (deviceNo.isNotEmpty()) mainBody.put("deviceNo", deviceNo)
        return JSONObject()
            .put("learnerId", learnerId)
            .put("runUid", runUid)
            .put("mainBody", mainBody)
            .put("answers", answers)
    }

    /** One `QuizRunResultReportRequest.Answer` body judged locally on the TV. */
    private fun answerBody(
        item: QuizItem,
        submission: com.planyourtv.policy.quiz.QuizSubmission,
        orderNo: Int,
    ): JSONObject {
        val answer = JSONObject()
            .put("orderNo", orderNo)
            .put("correct", submission.correct)
            .put("timedOut", submission.timedOut)
        when {
            item.isReadAloud -> {
                // 超时题不带评分；正常题必须带本地评分，缺失即快照损坏。
                if (!submission.timedOut) {
                    val score = submission.score
                        ?: throw IllegalStateException("read-aloud answer has no score")
                    answer.put("score", score)
                }
            }
            item.isDictation -> {
                submission.textAnswer?.let { answer.put("textAnswer", it) }
            }
            item.isMultipleChoice -> {
                if (!submission.timedOut) {
                    val mapped = submission.selectedIndices
                        .map { publishedIndex(item, it) }
                        .distinct()
                        .sorted()
                    if (mapped.isEmpty()) {
                        throw IllegalStateException("multiple-choice answer has no selection")
                    }
                    answer.put("choiceIndexes", JSONArray(mapped))
                }
            }
            else -> {
                if (!submission.timedOut) {
                    val selected = submission.selectedIndex
                        ?: throw IllegalStateException("choice answer has no selection")
                    answer.put("choiceIndex", publishedIndex(item, selected))
                }
            }
        }
        return answer
    }

    /** Display position -> published position, frozen with the session. */
    private fun publishedIndex(item: QuizItem, displayIndex: Int): Int {
        val order = item.optionOrder
        if (order.isEmpty()) return displayIndex
        return order.getOrNull(displayIndex)
            ?: throw IllegalStateException("answer position is outside the option order")
    }

    /**
     * QB / main-backend counts use the uppercase difficulty keys. A cloud item
     * without a difficulty was already accepted by the pack parser; it counts
     * as MEDIUM here (the server-side default bucket) with an explicit log.
     */
    private fun difficultyKey(item: QuizItem): String {
        return when (val raw = item.difficulty.trim().uppercase(Locale.ROOT)) {
            "EASY", "MEDIUM", "HARD" -> raw
            "" -> {
                Log.w(TAG, "quiz item has no difficulty; counted as MEDIUM: ${item.questionId}")
                "MEDIUM"
            }
            else -> throw IllegalStateException("unexpected quiz difficulty: $raw")
        }
    }

    private val DIFFICULTY_KEYS = listOf("EASY", "MEDIUM", "HARD")
}