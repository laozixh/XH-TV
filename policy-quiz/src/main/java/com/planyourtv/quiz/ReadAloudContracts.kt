package com.planyourtv.quiz

import kotlinx.coroutines.flow.StateFlow

/**
 * Recording and scoring seams for English read-aloud questions.
 *
 * They live in `policy-quiz` so the runtime, the circular timing and the error
 * classification can be unit-tested without a microphone or a network. The
 * platform implementations ([ReadAloudRecorder] uses AudioRecord, the scorer
 * talks to Tencent SOE) stay in `:app`.
 *
 * Contract rules:
 * - a recording that did not capture usable speech is [RecordingResult.Invalid]
 *   and is never submitted as an answer;
 * - a scoring call that failed is [ReadAloudScoreResult.Failed] and never turns
 *   into a wrong answer or a 0 score;
 * - the caller keeps the recorded bytes only until the score is committed, then
 *   drops them.
 */
interface ReadAloudRecorder {
    /** 0..1 input level for the live meter; 0 outside a recording. */
    val level: StateFlow<Float>

    /** Starts capturing. The returned failure keeps the page in READY. */
    suspend fun start(): Result<Unit>

    /** Stops capturing and returns the captured WAV or a typed failure. */
    suspend fun stop(): RecordingResult

    /** Releases the microphone without returning audio (timeout, page exit). */
    fun cancel()
}

sealed interface RecordingResult {
    /** 16 kHz / 16-bit / mono PCM WAV, already checked locally. */
    data class Captured(val wav: ByteArray, val durationMs: Long) : RecordingResult

    /** The microphone worked but the clip cannot be scored. Re-record. */
    data class Invalid(val reason: InvalidReason) : RecordingResult

    data class Failed(val kind: RecorderFailure) : RecordingResult
}

enum class InvalidReason {
    /** Shorter than one word / phrase. */
    TOO_SHORT,

    /** The clip is below the silence threshold. */
    SILENT,
}

enum class RecorderFailure {
    PERMISSION_DENIED,
    START_FAILED,
    INTERRUPTED,
}

interface ReadAloudScorer {
    suspend fun score(request: ReadAloudScoreRequest): ReadAloudScoreResult
}

data class ReadAloudScoreRequest(
    val wav: ByteArray,
    /** English text exactly as shown on the question page. */
    val refText: String,
    val maxRecordSec: Int,
    /** Fresh per attempt; used only in logs. */
    val requestId: String,
)

sealed interface ReadAloudScoreResult {
    /**
     * [score] is the service's total score (Tencent `SuggestedScore`), rounded
     * to 0..100. Missing, non-numeric or out-of-range values are
     * [ReadAloudScoreResult.Failed] with [ScoreFailureKind.INVALID_RESPONSE],
     * never a silent 0.
     */
    data class Scored(
        val score: Int,
        val accuracy: Double? = null,
        val fluency: Double? = null,
        val completion: Double? = null,
    ) : ReadAloudScoreResult

    data class Failed(
        val kind: ScoreFailureKind,
        val retryable: Boolean,
        /**
         * Human-readable message from the question bank (already safe to show
         * verbatim). Null means the UI falls back to its local string for
         * [kind]; remote quota / window messages must be carried here.
         */
        val message: String? = null,
    ) : ReadAloudScoreResult
}

enum class ScoreFailureKind {
    /** No key (or consent) saved on this device. */
    NOT_CONFIGURED,

    /** 4002 or a signature / key mismatch. */
    AUTH,

    /** 4003: the Tencent Cloud account has not opened SOE. */
    SERVICE_NOT_OPENED,

    /** 4004 / 4005 / 4006: exhausted package, arrears, concurrency. */
    QUOTA,

    /** 4000 / 4007 / 4011 / 4014 / 4105 / 4107 / 4108 / 4115. */
    INVALID_AUDIO,

    /** ref_text rejected by the engine (4102 / 4103 / 4104 / 4110-4114). */
    REF_TEXT_REJECTED,

    /** The service answered, but without a usable total score. */
    INVALID_RESPONSE,

    /** Socket / DNS / TLS failure. */
    NETWORK,

    /** Connect or result deadline. */
    TIMEOUT,

    /** 4008 / 5000 / 5001 / 5002 and other service-side faults. */
    SERVER,
}