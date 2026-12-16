package com.acplus.tv.policy

import android.util.Log
import com.planyourtv.policy.StudyFocusAction
import com.planyourtv.policy.StudyFocusEvent
import com.planyourtv.policy.StudyFocusQueue
import com.planyourtv.policy.StudyFocusSink
import com.planyourtv.policy.StudyFocusStore
import com.planyourtv.policy.TvStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.planyourtv.runtime.LocalPolicyRuntime

/**
 * Hosted focus-study outbox.
 *
 * A focus round is executed entirely on the TV; these START/PROGRESS/END events exist so the
 * parent's cloud account can show the same round. The queue is persisted before the request,
 * a failed batch is retried, and the local study timer never waits for the report. The sink is
 * attached only while the hosted rule guard owns the engine, and the runtime additionally
 * refuses to emit LOCAL rounds.
 */
object StudyFocusReporter {
    private const val TAG = "StudyFocusReporter"
    private const val RETRY_MS = 15_000L
    /** The backend rejects batches larger than this. */
    private const val MAX_BATCH = 50

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val flushMutex = Mutex()
    private var job: Job? = null
    private var deviceNo = ""
    private var queue = StudyFocusQueue.empty()
    private var queueLoaded = false
    private var attached = false

    private val sink = StudyFocusSink { event -> enqueue(event) }

    /**
     * Starts the outbox and attaches it to the runtime. Idempotent.
     *
     * The engine callback takes the engine lock and then this object's lock, so
     * [LocalPolicyRuntime.setStudyFocusSink] must run outside this object's monitor to keep
     * the lock order one-way.
     */
    fun start(deviceNo: String) {
        synchronized(this) {
            if (!TvStore.isReady) return
            if (deviceNo.isNotBlank()) this.deviceNo = deviceNo
            if (!queueLoaded) {
                queue = StudyFocusStore.load()
                queueLoaded = true
            }
            attached = true
            if (job?.isActive != true) {
                job = scope.launch {
                    while (isActive) {
                        delay(RETRY_MS)
                        flush()
                        val finished = synchronized(this@StudyFocusReporter) {
                            !attached && queue.isEmpty
                        }
                        if (finished) break
                    }
                }
            }
        }
        LocalPolicyRuntime.setStudyFocusSink(sink)
        scope.launch { flush() }
    }

    /**
     * Detaches from the engine. A pending END keeps retrying because an active backend focus
     * record otherwise leaves the parent page showing "学习中" until the next study round.
     */
    fun stop() {
        LocalPolicyRuntime.setStudyFocusSink(null)
        val keepRetrying = synchronized(this) {
            attached = false
            queue.snapshot().isNotEmpty()
        }
        if (keepRetrying) {
            scope.launch { flush() }
        } else {
            synchronized(this) {
                job?.cancel()
                job = null
            }
        }
    }

    /** Explicit reset when the device is unbound; never called by a normal rule end. */
    @Synchronized
    fun clear() {
        queue = StudyFocusQueue.empty()
        queueLoaded = true
        StudyFocusStore.clear()
        job?.cancel()
        job = null
        attached = false
    }

    /**
     * Drops a round's unsent events after `/study-reward` settled it on the backend. Without
     * this a progress event queued before the reward could create a fresh active record and
     * leave the parent page stuck on "学习中".
     */
    @Synchronized
    fun discard(sessionId: String) {
        if (queue.discard(sessionId)) StudyFocusStore.save(queue)
    }

    /**
     * Waits for the current queue to reach the backend. The reward path calls this before
     * `/study-reward` so the focus session exists and can be settled in the same transaction.
     */
    suspend fun flushNow() {
        synchronized(this) {
            if (!queueLoaded && TvStore.isReady) {
                queue = StudyFocusStore.load()
                queueLoaded = true
            }
        }
        flush()
    }

    private fun enqueue(event: StudyFocusEvent) {
        val shouldFlush = synchronized(this) {
            queue.enqueue(event)
            StudyFocusStore.save(queue)
            event.action == StudyFocusAction.START || event.action == StudyFocusAction.END
        }
        if (shouldFlush) scope.launch { flush() }
    }

    /** Serialized so a reward-time flush waits for an in-flight retry instead of racing it. */
    private suspend fun flush() {
        flushMutex.withLock {
            while (true) {
                val (target, events) = synchronized(this) {
                    deviceNo to queue.snapshot().take(MAX_BATCH)
                }
                if (target.isBlank() || events.isEmpty()) return
                val result = PolicyCloud.reportStudyFocus(target, events)
                if (result.isFailure) {
                    Log.w(TAG, "study focus report failed; will retry", result.exceptionOrNull())
                    return
                }
                synchronized(this) {
                    queue.acknowledge(events)
                    StudyFocusStore.save(queue)
                }
                if (events.size < MAX_BATCH) return
            }
        }
    }
}
