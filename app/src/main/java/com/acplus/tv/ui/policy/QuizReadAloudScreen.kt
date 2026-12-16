package com.acplus.tv.ui.policy

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.acplus.tv.ProductTraits
import com.acplus.tv.R
import com.acplus.tv.quiz.AndroidReadAloudRecorder
import com.acplus.tv.quiz.QuizChallenge
import com.acplus.tv.quiz.QuizSpeechFailure
import com.acplus.tv.quiz.QuizSpeechPlayer
import com.acplus.tv.quiz.ReadAloudClipPlayer
import com.acplus.tv.quiz.TencentSoeClient
import com.acplus.tv.ui.components.CjkBoldText
import com.acplus.tv.ui.components.Pressable
import com.acplus.tv.ui.phoneIsTablet
import com.acplus.tv.ui.phoneIsWide
import com.acplus.tv.ui.phoneShortLandscape
import com.acplus.tv.ui.theme.Palette
import com.acplus.tv.ui.theme.Type
import com.planyourtv.policy.quiz.QuizItem
import com.planyourtv.quiz.InvalidReason
import com.planyourtv.quiz.QuizRuntime
import com.planyourtv.quiz.ReadAloudScoreRequest
import com.planyourtv.quiz.ReadAloudScoreResult
import com.planyourtv.quiz.QuizSessionStore
import com.planyourtv.quiz.RecordingResult
import com.planyourtv.quiz.ScoreFailureKind
import com.acplus.tv.system.DiagLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import kotlin.math.sin
import kotlin.math.sqrt

/** The read-aloud page states; every transition is driven by the page itself. */
private enum class ReadAloudPhase {
    /** Microphone permission is missing (or was just denied). */
    PERMISSION,
    READY,
    RECORDING,
    /** The recorder is finishing the raw clip after the finger lifted. */
    CHECKING,
    /**
     * The clip waits for the child: play it back, record again, or submit it
     * with the submit button. Without a submit the clip held when the deadline
     * arrives is the answer and is scored then.
     */
    REVIEW,
    /** Network scoring or committing the answer. */
    SCORING,
    /** The scorer rejected the clip itself (for example unreadable audio). Re-record. */
    INVALID,
    /** The scorer refused or the transport failed; the round is untouched. */
    FAILED,
}

/**
 * A score round trip is a network call (the cloud transport itself allows up
 * to 45s). A page still in SCORING after this long recovers to a retryable
 * failure instead of freezing every control until the request finishes.
 */
private const val ScoringWatchdogMs = 20_000L

/**
 * The phone-only English read-aloud question. The shared page chrome (progress,
 * timer, reward hint, exit) is mirrored from [QuizQuestionPage]; the body is a
 * big English word with an optional phonetic/meaning, and the answer is a
 * recording scored by Tencent SOE.
 *
 * The English prompt always plays once when the question is presented, like
 * the dictation page, and the listen pill replays it on demand. Only a wrong
 * or timed-out answer plays the English correction (handled by the feedback
 * page).
 * Recording is fully manual: holding the
 * microphone records the raw clip and releasing ends it; nothing stops the
 * take on its own and no local check judges silence or length. The clip is
 * then held for review: the child plays it back, or records again with the
 * same microphone, which stays on screen under the take bar and replaces the
 * previous take. The submit button (left of exit, same pill as the dictation
 * page) submits the take at once; without a submit the take held when the
 * deadline arrives is the answer and is scored then, and a question with no
 * take times out. A failed recording or a failed score never becomes a wrong
 * answer or a 0; the child retries the same clip or re-records.
 */
@Composable
internal fun QuizReadAloudQuestionPage(
    item: QuizItem,
    questionNumber: Int,
    total: Int,
    deadlineAt: Long,
    rewardSeconds: Int,
    penaltySeconds: Int?,
    serverScored: Boolean = false,
    onExit: () -> Unit,
) {
    val spec = item.readAloud
    if (spec == null) {
        // The session boundary rejects a read-aloud item without its spec, so
        // reaching this is a corrupt record: say so instead of inventing 90%.
        QuizReadAloudBrokenPage(item, onExit)
        return
    }
    if (!ProductTraits.isPhone) {
        QuizReadAloudUnsupportedPage(item, onExit)
        return
    }

    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val recorder = remember(item.questionId) {
        AndroidReadAloudRecorder(context)
    }
    val scorer = remember { TencentSoeClient() }
    val clipPlayer = remember(item.questionId) { ReadAloudClipPlayer() }
    val level by recorder.level.collectAsState()
    val playing by clipPlayer.playing.collectAsState()
    val playbackFailed by clipPlayer.failed.collectAsState()
    // The prompt's own reading speaks through the shared quiz player, the
    // same control every other kind puts in the corner. A silent prompt
    // explains itself immediately left of that control, not under the card.
    val speaking by QuizSpeechPlayer.speaking.collectAsState()
    val speechFailure by QuizSpeechPlayer.failure.collectAsState()

    var phase by remember(item.questionId) {
        mutableStateOf(
            if (hasRecordPermission(context)) ReadAloudPhase.READY else ReadAloudPhase.PERMISSION,
        )
    }
    var permissionDenied by remember(item.questionId) { mutableStateOf(false) }
    var statusError by remember(item.questionId) { mutableStateOf<Int?>(null) }
    var statusErrorMessage by remember(item.questionId) { mutableStateOf<String?>(null) }
    var failureKind by remember(item.questionId) { mutableStateOf<ScoreFailureKind?>(null) }
    var canRetryScore by remember(item.questionId) { mutableStateOf(false) }
    // Idempotency key for the cloud scoring endpoint, one per recording
    // attempt: a retry of the same clip replays the stored outcome instead of
    // scoring it twice, a fresh take gets a fresh key.
    var cloudRequestId by remember(item.questionId) {
        mutableStateOf(UUID.randomUUID().toString())
    }
    var recordedWav by remember(item.questionId) { mutableStateOf<ByteArray?>(null) }
    var recordedAt by remember(item.questionId) { mutableLongStateOf(0L) }
    var recordedDurationMs by remember(item.questionId) { mutableLongStateOf(0L) }
    var remaining by remember(item.questionId, deadlineAt) {
        mutableLongStateOf(QuizChallenge.remainingSeconds())
    }
    var submitting by remember(item.questionId) { mutableStateOf(false) }
    // The microphone now records while the finger is down, so the page has to
    // know about a press whose start (permission, AudioRecord creation) is
    // still in flight when the finger lifts.
    var starting by remember(item.questionId) { mutableStateOf(false) }
    var pressActive by remember(item.questionId) { mutableStateOf(false) }
    var promptFailed by remember(item.questionId) { mutableStateOf(false) }
    val busy = phase == ReadAloudPhase.CHECKING || phase == ReadAloudPhase.SCORING
    // The page must never trap the child. Every control greys out at 0s and the
    // exit shortcut used to grey out too while scoring; the diagnostic log
    // records every transition so a later report can be traced.
    LaunchedEffect(item.questionId) {
        DiagLog.i(
            "quiz read-aloud open: qid=${item.questionId} passScore=${spec.passScore}" +
                " maxRecordSec=${spec.maxRecordSec} serverScored=$serverScored" +
                " remaining=${QuizChallenge.remainingSeconds()}",
        )
    }
    LaunchedEffect(item.questionId, phase) {
        DiagLog.i(
            "quiz read-aloud phase: qid=${item.questionId} phase=$phase" +
                " remaining=${QuizChallenge.remainingSeconds()} submitting=$submitting" +
                " takeMs=$recordedDurationMs",
        )
    }
    // A score round trip may hang on the transport (the cloud client allows up
    // to 45s). At 0s every control is disabled by the deadline rule, so a
    // stalled request used to freeze the page with no way out; recover to a
    // retryable failure instead of waiting on the network.
    LaunchedEffect(item.questionId, phase) {
        if (phase != ReadAloudPhase.SCORING) return@LaunchedEffect
        delay(ScoringWatchdogMs)
        if (phase == ReadAloudPhase.SCORING) {
            DiagLog.i(
                "quiz read-aloud watchdog: qid=${item.questionId} scoring exceeded" +
                    " ${ScoringWatchdogMs}ms; recovering to retry",
            )
            submitting = false
            statusErrorMessage = null
            statusError = R.string.policy_quiz_read_error_network
            failureKind = null
            canRetryScore = recordedWav != null
            phase = ReadAloudPhase.FAILED
        }
    }
    // The prompt may be replayed whenever the page is not recording or moving
    // the answer to storage; a take stops the prompt before it starts.
    val replayEnabled =
        !busy && phase != ReadAloudPhase.RECORDING && !starting

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            permissionDenied = false
            if (phase == ReadAloudPhase.PERMISSION) phase = ReadAloudPhase.READY
        } else {
            permissionDenied = true
        }
    }

    /**
     * The greyed microphone is the single entry point for the permission: the
     * first tap opens the system dialog; once the system no longer shows it,
     * the tap opens this app's settings instead.
     */
    fun requestMicPermission() {
        val activity = context.findActivity()
        val canAsk = activity != null &&
            ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.RECORD_AUDIO,
            )
        if (permissionDenied && !canAsk) {
            openAppSettings(context)
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // Coming back from the system settings page re-checks the grant.
    DisposableEffect(lifecycle, item.questionId) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME &&
                phase == ReadAloudPhase.PERMISSION &&
                hasRecordPermission(context)
            ) {
                permissionDenied = false
                phase = ReadAloudPhase.READY
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // Leaving the page (feedback replaced it) must release the microphone, the
    // clip playback and any correction audio still playing.
    DisposableEffect(recorder) {
        onDispose { recorder.cancel() }
    }
    DisposableEffect(clipPlayer) {
        onDispose { clipPlayer.release() }
    }
    // The prompt may still be playing when this page is replaced (feedback) or
    // the quiz closes; it must not run into the next page.
    DisposableEffect(item.questionId) {
        onDispose { QuizSpeechPlayer.stop() }
    }

    fun submitTimeout() {
        if (submitting) return
        DiagLog.i(
            "quiz read-aloud timeout submit: qid=${item.questionId}" +
                " serverScored=$serverScored remaining=${QuizChallenge.remainingSeconds()}",
        )
        submitting = true
        recorder.cancel()
        clipPlayer.stop()
        QuizSpeechPlayer.stop()
        statusError = null
        statusErrorMessage = null
        phase = ReadAloudPhase.SCORING
        // The runtime treats this as an incorrect answer; it never carries a
        // fabricated score.
        announceAnswer(correct = false, timedOut = true)
        scope.launch {
            val outcome = withContext(Dispatchers.Default) {
                if (serverScored) {
                    QuizChallenge.answerReadAloudCloud(
                        null, true, System.currentTimeMillis(), cloudRequestId,
                    )
                } else {
                    QuizChallenge.answerReadAloud(null, true, System.currentTimeMillis())
                }
            }
            if (outcome is QuizChallenge.AnswerOutcome.Failed) {
                DiagLog.i(
                    "quiz read-aloud timeout submit failed: qid=${item.questionId}" +
                        " code=${outcome.code} message=${outcome.message}",
                )
                submitting = false
                statusErrorMessage = null
        statusError = R.string.policy_quiz_error
                failureKind = null
                canRetryScore = false
                phase = ReadAloudPhase.FAILED
            } else {
                DiagLog.i("quiz read-aloud timeout submit answered: qid=${item.questionId}")
            }
            // Answered: the run now opens its feedback page, which replaces
            // this one on the next composition.
        }
    }

    fun commitScore(score: Int, stoppedAt: Long) {
        if (submitting) return
        val correct = score >= spec.passScore
        DiagLog.i(
            "quiz read-aloud scored: qid=${item.questionId} score=$score" +
                " passScore=${spec.passScore} correct=$correct" +
                " remaining=${QuizChallenge.remainingSeconds()}",
        )
        submitting = true
        phase = ReadAloudPhase.SCORING
        // The result is deterministic from the score and the stamped pass line,
        // so the cue plays before storage so a recomposition that removes this
        // page cannot swallow it.
        announceAnswer(correct = correct, timedOut = false)
        scope.launch {
            val outcome = withContext(Dispatchers.Default) {
                QuizChallenge.answerReadAloud(score, false, stoppedAt)
            }
            if (outcome is QuizChallenge.AnswerOutcome.Failed) {
                DiagLog.i(
                    "quiz read-aloud scored answer failed: qid=${item.questionId}" +
                        " code=${outcome.code} message=${outcome.message}",
                )
                submitting = false
                statusErrorMessage = null
        statusError = R.string.policy_quiz_error
                failureKind = null
                canRetryScore = false
                phase = ReadAloudPhase.FAILED
            } else {
                DiagLog.i("quiz read-aloud scored answer stored: qid=${item.questionId}")
            }
        }
    }

    fun failScore(kind: ScoreFailureKind, retryable: Boolean, message: String? = null) {
        DiagLog.i(
            "quiz read-aloud score failed: qid=${item.questionId} kind=$kind" +
                " retryable=$retryable message=$message",
        )
        // The clip was recorded (and confirmed) before the deadline, so a
        // transport or service failure is retryable even after the timer ran
        // out. Only the page that never got a clip turns into a timeout.
        failureKind = kind
        canRetryScore = retryable && kind != ScoreFailureKind.INVALID_AUDIO
        // 远程额度/权益提示必须原样展示接口文案（含下次可用时间）；本地模式
        // 与无业务文案的服务错误继续使用本地字符串。
        if (message.isNullOrBlank()) {
            statusErrorMessage = null
            statusError = scoreFailureText(kind)
        } else {
            statusErrorMessage = message
            statusError = null
        }
        phase = if (kind == ScoreFailureKind.INVALID_AUDIO) {
            ReadAloudPhase.INVALID
        } else {
            ReadAloudPhase.FAILED
        }
    }

    fun scoreClip(wav: ByteArray, stoppedAt: Long) {
        DiagLog.i(
            "quiz read-aloud scoring: qid=${item.questionId} wavBytes=${wav.size}" +
                " serverScored=$serverScored remaining=${QuizChallenge.remainingSeconds()}",
        )
        // The prompt must never talk over scoring or the feedback page.
        QuizSpeechPlayer.stop()
        phase = ReadAloudPhase.SCORING
        statusError = null
        statusErrorMessage = null
        if (serverScored) {
            // Cloud rounds are scored by the question bank with Tencent behind
            // it; the phone holds no paid credentials and never computes a
            // score itself. Correctness only exists after the server answers,
            // so the cue follows the stored submission.
            scope.launch {
                val outcome = withContext(Dispatchers.Default) {
                    QuizChallenge.answerReadAloudCloud(wav, false, stoppedAt, cloudRequestId)
                }
                if (outcome is QuizChallenge.AnswerOutcome.Answered) {
                    val submission = QuizRuntime.refresh().session?.run
                        ?.submissions?.lastOrNull()
                    if (submission != null && submission.questionId == item.questionId) {
                        DiagLog.i(
                            "quiz read-aloud cloud answered: qid=${item.questionId}" +
                                " correct=${submission.correct} timedOut=${submission.timedOut}" +
                                " score=${submission.score}",
                        )
                        announceAnswer(submission.correct, submission.timedOut)
                    } else {
                        // The server stored the answer but this page cannot
                        // see it. Recover to a retryable failure instead of
                        // leaving the page in SCORING forever.
                        DiagLog.i(
                            "quiz read-aloud cloud answered without a matching" +
                                " submission: qid=${item.questionId}" +
                                " last=${submission?.questionId}",
                        )
                        failScore(ScoreFailureKind.INVALID_RESPONSE, retryable = true)
                    }
                } else if (outcome is QuizChallenge.AnswerOutcome.Failed) {
                    failScore(
                        cloudScoreFailureKind(outcome.code),
                        cloudScoreFailureRetryable(outcome.code),
                        outcome.message,
                    )
                }
            }
            return
        }
        scope.launch {
            val result = scorer.score(
                ReadAloudScoreRequest(
                    wav = wav,
                    refText = item.prompt,
                    maxRecordSec = spec.maxRecordSec,
                    requestId = UUID.randomUUID().toString(),
                ),
            )
            when (result) {
                is ReadAloudScoreResult.Scored -> commitScore(result.score, stoppedAt)
                is ReadAloudScoreResult.Failed ->
                    failScore(result.kind, result.retryable, result.message)
            }
        }
    }

    /**
     * Scores the take under review. The submit button calls it at once and the
     * deadline calls it when the clock runs out: whatever the child last
     * recorded is the reading to score. A take captured just after the deadline
     * (the recording started in time) comes through [stopRecording] and is
     * submitted the same way.
     */
    fun submitReviewedClip() {
        if (phase != ReadAloudPhase.REVIEW || submitting) return
        val wav = recordedWav ?: return
        val stoppedAt = recordedAt
        if (stoppedAt <= 0L) return
        clipPlayer.stop()
        scoreClip(wav, stoppedAt)
    }

    fun stopRecording() {
        if (phase != ReadAloudPhase.RECORDING) return
        phase = ReadAloudPhase.CHECKING
        val stoppedAt = System.currentTimeMillis()
        scope.launch {
            when (val result = recorder.stop()) {
                is RecordingResult.Captured -> {
                    DiagLog.i(
                        "quiz read-aloud take captured: qid=${item.questionId}" +
                            " wavBytes=${result.wav.size} durationMs=${result.durationMs}" +
                            " remaining=${QuizChallenge.remainingSeconds()}",
                    )
                    // The clip is held for review instead of being scored now,
                    // so a misread or a silent recording is caught by the child
                    // before it costs a score; the microphone below the bar
                    // replaces it with a new take.
                    recordedWav = result.wav
                    recordedAt = stoppedAt
                    recordedDurationMs = result.durationMs
                    statusError = null
        statusErrorMessage = null
                    failureKind = null
                    canRetryScore = false
                    clipPlayer.reset()
                    phase = ReadAloudPhase.REVIEW
                    if (QuizChallenge.remainingSeconds() <= 0L) {
                        // The recording started in time but the clock ran out
                        // while it was finishing: this take is the answer, so
                        // it is scored right away.
                        submitReviewedClip()
                    } else {
                        // The clip plays itself once the bar appears so the
                        // child hears the take right away; the bar still
                        // replays it on tap.
                        clipPlayer.play(result.wav)
                    }
                }

                is RecordingResult.Invalid -> {
                    if (QuizChallenge.remainingSeconds() <= 0L) {
                        submitTimeout()
                    } else {
                        // A tap that lifts before the child reads is now easy
                        // to make, so the two refusals say which one happened.
                        statusErrorMessage = null
                        statusError = when (result.reason) {
                            InvalidReason.TOO_SHORT -> R.string.policy_quiz_read_too_short
                            InvalidReason.SILENT -> R.string.policy_quiz_read_invalid
                        }
                        failureKind = null
                        canRetryScore = false
                        phase = ReadAloudPhase.INVALID
                    }
                }

                is RecordingResult.Failed -> {
                    if (QuizChallenge.remainingSeconds() <= 0L) {
                        submitTimeout()
                    } else {
                        statusErrorMessage = null
        statusError = R.string.policy_quiz_read_recorder_failed
                        failureKind = null
                        canRetryScore = false
                        phase = ReadAloudPhase.FAILED
                    }
                }
            }
        }
    }

    fun startRecording() {
        if (starting) return
        if (phase != ReadAloudPhase.READY &&
            phase != ReadAloudPhase.INVALID &&
            phase != ReadAloudPhase.FAILED &&
            // A reviewed take can be replaced by a new one before the deadline.
            phase != ReadAloudPhase.REVIEW
        ) {
            return
        }
        // A clip made before the deadline stays retryable, but a fresh
        // recording cannot start after it.
        if (QuizChallenge.remainingSeconds() <= 0L) {
            submitTimeout()
            return
        }
        if (!hasRecordPermission(context)) {
            phase = ReadAloudPhase.PERMISSION
            return
        }
        starting = true
        // A take replaces the prompt audio: the microphone is for reading
        // aloud, not for recording over the teacher.
        QuizSpeechPlayer.stop()
        scope.launch {
            val result = recorder.start()
            starting = false
            if (result.isSuccess) {
                DiagLog.i(
                    "quiz read-aloud recording started: qid=${item.questionId}" +
                        " remaining=${QuizChallenge.remainingSeconds()}",
                )
                recordedWav = null
                recordedAt = 0L
                recordedDurationMs = 0L
                // A fresh take is a fresh scoring attempt.
                cloudRequestId = UUID.randomUUID().toString()
                clipPlayer.reset()
                statusError = null
        statusErrorMessage = null
                failureKind = null
                canRetryScore = false
                phase = ReadAloudPhase.RECORDING
                // The finger may already be up: a tap must never leave the
                // microphone recording after the touch has ended.
                if (!pressActive) stopRecording()
            } else {
                val kind = AndroidReadAloudRecorder.failureKind(result.exceptionOrNull())
                DiagLog.i(
                    "quiz read-aloud recording start failed: qid=${item.questionId}" +
                        " kind=$kind",
                )
                if (kind == com.planyourtv.quiz.RecorderFailure.PERMISSION_DENIED) {
                    permissionDenied = true
                    phase = ReadAloudPhase.PERMISSION
                } else {
                    statusErrorMessage = null
        statusError = R.string.policy_quiz_read_recorder_failed
                    failureKind = null
                    canRetryScore = false
                    phase = ReadAloudPhase.FAILED
                }
            }
        }
    }

    /** The clip bar replaces the microphone while a recorded clip waits. */
    fun clipIsShown(): Boolean =
        phase == ReadAloudPhase.REVIEW ||
            (phase == ReadAloudPhase.FAILED && canRetryScore && recordedWav != null)

    /**
     * A new take replaces the clip under review without scoring it: the
     * microphone is the only re-record control now that the take bar has no
     * delete button. The caller has already checked the deadline.
     */
    fun discardClip() {
        if (!clipIsShown()) return
        clipPlayer.reset()
        recordedWav = null
        recordedAt = 0L
        recordedDurationMs = 0L
        statusError = null
        statusErrorMessage = null
        failureKind = null
        canRetryScore = false
        phase = ReadAloudPhase.READY
    }

    /** Hold-to-record: the microphone starts while the finger is down. */
    fun onMicPress() {
        pressActive = true
        if (!hasRecordPermission(context)) {
            // The greyed microphone is the permission entry point: the tap
            // asks for the grant instead of starting a take.
            requestMicPermission()
            return
        }
        if (phase == ReadAloudPhase.RECORDING) return
        // A press after the deadline must never throw away a take the child
        // made in time; the deadline effect is already settling the page.
        if (QuizChallenge.remainingSeconds() <= 0L) return
        // The microphone is the only re-record control: a new take replaces
        // the clip being reviewed.
        if (clipIsShown()) discardClip()
        startRecording()
    }

    /** Release ends the clip; a release before start completes stops it there. */
    fun onMicRelease() {
        pressActive = false
        if (phase == ReadAloudPhase.RECORDING) stopRecording()
    }

    fun retryScore() {
        val wav = recordedWav ?: return
        val stoppedAt = recordedAt
        if (stoppedAt <= 0L) return
        DiagLog.i(
            "quiz read-aloud retry score: qid=${item.questionId}" +
                " remaining=${QuizChallenge.remainingSeconds()}",
        )
        scoreClip(wav, stoppedAt)
    }

    fun togglePlayback() {
        if (!clipIsShown()) return
        if (playing) {
            clipPlayer.stop()
        } else {
            // Only one clip speaks at a time: the take replaces the prompt.
            QuizSpeechPlayer.stop()
            recordedWav?.let(clipPlayer::play)
        }
    }

    /**
     * Plays the prompt for follow-along. A take bar that is already playing is
     * stopped first: the prompt and the recorded clip never sound together.
     */
    fun playPrompt(manual: Boolean = false) {
        clipPlayer.stop()
        promptFailed = false
        if (serverScored) {
            // A unified QB round plays the run's own teacher recording; local
            // rounds synthesize the English text with the fixed English voice.
            QuizSpeechPlayer.speakReadAloudPromptCloud(context, item, manual) {
                promptFailed = true
            }
        } else {
            QuizSpeechPlayer.speakReadAloudPrompt(context, item.prompt, manual) {
                promptFailed = true
            }
        }
    }

    /**
     * The corner replay keeps the shared speech switch every quiz page uses:
     * a stop silences later pages, a replay restores automatic reading.
     */
    fun togglePromptAudio() {
        if (speaking) {
            QuizSpeechPlayer.stop()
            QuizSessionStore.setSpeechAutoRead(false)
        } else {
            QuizSessionStore.setSpeechAutoRead(true)
            playPrompt(manual = true)
        }
    }

    fun leave() {
        // The page must never trap the child: a stalled score request is
        // abandoned with the page (its coroutine belongs to this composition),
        // so leaving works in every phase, including SCORING at 0s.
        DiagLog.i(
            "quiz read-aloud leave: qid=${item.questionId} phase=$phase" +
                " remaining=${QuizChallenge.remainingSeconds()}",
        )
        recorder.cancel()
        clipPlayer.stop()
        QuizSpeechPlayer.stop()
        onExit()
    }

    BackHandler { leave() }

    LaunchedEffect(item.questionId, deadlineAt) {
        remaining = QuizChallenge.remainingSeconds()
        while (isActive) {
            val left = QuizChallenge.remainingSeconds()
            remaining = left
            if (left <= 0L) {
                when (phase) {
                    ReadAloudPhase.PERMISSION,
                    ReadAloudPhase.READY,
                    ReadAloudPhase.INVALID,
                    -> submitTimeout()
                    // A retryable score failure keeps its retry button: the
                    // clip was made in time and may still be scored.
                    ReadAloudPhase.FAILED ->
                        if (clipIsShown()) Unit else submitTimeout()
                    // An unsubmitted clip held at the deadline is the answer:
                    // the timer submits it.
                    ReadAloudPhase.REVIEW -> submitReviewedClip()
                    // A running recording is allowed to finish; its clip
                    // started before the deadline and stopRecording submits
                    // it. Checking/scoring are already in flight.
                    ReadAloudPhase.RECORDING,
                    ReadAloudPhase.CHECKING,
                    ReadAloudPhase.SCORING,
                    -> Unit
                }
                break
            }
            delay(1_000)
        }
    }

    // The prompt plays once when the question appears, like the dictation
    // page. The effect is keyed on the question, so a mere recomposition (a
    // permission return, a phase change) never re-speaks it. Automatic
    // playback follows the shared remembered switch exactly like the choice
    // page: once the child stops the reading, later questions stay silent
    // until the corner control is tapped again (2026-12-10 user rule).
    LaunchedEffect(item.questionId) {
        playPrompt()
    }

    // A short landscape phone window only has ~360dp of height; it keeps
    // smaller margins so the text card, the take bar and the microphone all
    // fit. Portrait and TV keep the generous page margins.
    val compactLandscape = ProductTraits.isPhone && phoneShortLandscape()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                horizontal = if (compactLandscape) 16.dp else 32.dp,
                vertical = if (compactLandscape) 8.dp else 16.dp,
            ),
    ) {
        QuizHeaderBar(
            questionNumber = questionNumber,
            total = total,
            remaining = remaining,
            hint = when {
                serverScored -> stringResource(R.string.policy_quiz_server_hint)
                penaltySeconds == null -> stringResource(
                    R.string.policy_quiz_points_hint_duration,
                    durationText(rewardSeconds),
                )
                penaltySeconds > 0 -> stringResource(
                    R.string.policy_quiz_scored_hint_duration,
                    durationText(rewardSeconds),
                    durationText(penaltySeconds),
                )
                else -> stringResource(
                    R.string.policy_quiz_scored_hint_no_penalty_duration,
                    durationText(rewardSeconds),
                )
            },
            // Exit stays usable while checking/scoring too: that was the only
            // control left at 0s, and greying it made a slow request look like
            // a frozen page.
            exitEnabled = true,
            onExit = ::leave,
        )
        Spacer(Modifier.height(8.dp))
        val failureHint = when (speechFailure) {
            QuizSpeechFailure.BING -> stringResource(R.string.policy_quiz_speech_bing_failed)
            QuizSpeechFailure.OTHER -> stringResource(R.string.policy_quiz_dictation_audio_failed)
            null -> null
        }
        val titleRow: @Composable () -> Unit = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    stringResource(R.string.policy_quiz_read_title),
                    style = Type.Headline.copy(color = Palette.Orange),
                )
                Spacer(Modifier.width(10.dp))
                // A failed prompt keeps its retry control; the reason sits
                // beside that control instead of below the prompt card.
                if (failureHint != null) {
                    BasicText(
                        failureHint,
                        style = Type.Caption.copy(
                            color = Palette.Orange,
                            textAlign = TextAlign.End,
                        ),
                        maxLines = 2,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    BasicText(
                        stringResource(R.string.policy_quiz_read_prompt_hint),
                        style = Type.Caption.copy(color = Palette.SecondaryLabel),
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.width(10.dp))
                // The replay lives in the same corner as every other quiz
                // kind's read control instead of a pill under the prompt card.
                QuizSpeechButton(
                    speaking = speaking,
                    enabled = replayEnabled,
                    compact = compactLandscape,
                    failed = promptFailed,
                    onClick = ::togglePromptAudio,
                )
            }
        }
        val promptCard: @Composable (Modifier) -> Unit = { cardModifier ->
            ReadAloudPromptCard(
                prompt = item.prompt,
                phonetic = spec.phonetic,
                wordPhonetics = spec.wordPhonetics,
                meaning = spec.meaning.takeIf { it.isNotBlank() },
                modifier = cardModifier,
            )
        }
        val status = when (phase) {
            ReadAloudPhase.PERMISSION ->
                stringResource(R.string.policy_quiz_read_permission_required)
            // The prompt's failure reason lives beside the corner speaker; the
            // status line always returns to the recording instruction.
            ReadAloudPhase.READY -> stringResource(R.string.policy_quiz_read_tap_hint)
            ReadAloudPhase.RECORDING -> stringResource(R.string.policy_quiz_read_recording_hint)
            ReadAloudPhase.CHECKING -> stringResource(R.string.policy_quiz_read_checking)
            ReadAloudPhase.REVIEW -> stringResource(
                if (playbackFailed) {
                    R.string.policy_quiz_read_play_failed
                } else {
                    R.string.policy_quiz_read_review_hint
                },
            )
            ReadAloudPhase.SCORING -> stringResource(R.string.policy_quiz_read_scoring)
            ReadAloudPhase.INVALID,
            ReadAloudPhase.FAILED,
            -> statusErrorMessage ?: statusError?.let { stringResource(it) }.orEmpty()
        }
        val statusText: @Composable () -> Unit = {
            BasicText(
                status,
                style = Type.Caption.copy(
                    color = if (phase == ReadAloudPhase.PERMISSION ||
                        phase == ReadAloudPhase.INVALID ||
                        phase == ReadAloudPhase.FAILED ||
                        (phase == ReadAloudPhase.REVIEW && playbackFailed) ||
                        (phase == ReadAloudPhase.READY && promptFailed)
                    ) {
                        Palette.Orange
                    } else {
                        Palette.SecondaryLabel
                    },
                    textAlign = TextAlign.Center,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val recordEnabled = when (phase) {
            // A running recording stays stoppable after the deadline; its
            // clip was started in time.
            ReadAloudPhase.RECORDING -> true
            // The greyed microphone asks for the permission instead.
            ReadAloudPhase.PERMISSION -> true
            ReadAloudPhase.READY,
            ReadAloudPhase.INVALID,
            // A reviewed take can be replaced by a new one until the deadline.
            ReadAloudPhase.REVIEW,
            -> remaining > 0L && !starting
            ReadAloudPhase.FAILED ->
                (canRetryScore || failureKind == null) && remaining > 0L && !starting
            else -> false
        }
        val mic: @Composable () -> Unit = {
            ReadAloudMicButton(
                recording = phase == ReadAloudPhase.RECORDING || starting,
                enabled = recordEnabled,
                greyed = phase == ReadAloudPhase.PERMISSION,
                level = level,
                onPress = ::onMicPress,
                onRelease = ::onMicRelease,
            )
        }
        val clipVisible = clipIsShown()
        // The take bar keeps one fixed slot directly above the microphone,
        // and the microphone itself never moves: recording again and
        // reviewing the take use the same spot every time. Reserving the empty
        // slot compresses the text card by exactly the bar's height instead of
        // letting the card jump when a take appears.
        val takeBar: @Composable () -> Unit = {
            if (clipVisible) {
                ReadAloudClipBar(
                    playing = playing,
                    durationMs = recordedDurationMs,
                    onTogglePlayback = ::togglePlayback,
                )
            }
        }
        // The bottom actions hug their labels and sit at the bottom-right,
        // the same corner the master phone pages use. Exit lives beside the
        // progress line, so Confirm answer is the rightmost action here.
        // PHONE-SEAM: retry and Confirm keep the same generous touch gap as
        // the question page so a tap cannot slip between them; TV keeps 8dp.
        val actions: @Composable () -> Unit = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(
                    if (ProductTraits.isPhone) 24.dp else 8.dp,
                    Alignment.End,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (clipVisible && phase == ReadAloudPhase.FAILED) {
                    // A score failure keeps the same clip: the retry scores it
                    // again without a new take.
                    QuizCompactActionButton(
                        label = stringResource(R.string.policy_quiz_read_retry_score),
                        onClick = ::retryScore,
                        primary = true,
                        enabled = !busy,
                    )
                }
                // The confirm pill is the rightmost action, the same corner the
                // dictation page uses. It submits the take under review right
                // away; without a press the deadline submits that take.
                QuizCompactActionButton(
                    label = stringResource(R.string.policy_quiz_confirm_answer),
                    onClick = ::submitReviewedClip,
                    primary = true,
                    enabled = phase == ReadAloudPhase.REVIEW && !busy,
                )
            }
        }
        // A landscape phone mirrors the read-aloud review page: the prompt
        // card scrolls on the left, the microphone and the actions live in a
        // narrow rail on the right. Portrait keeps the vertical flow.
        val landscapeRail = ProductTraits.isPhone && phoneIsWide()
        if (landscapeRail) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    titleRow()
                    Spacer(Modifier.height(8.dp))
                    promptCard(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                }
                Spacer(Modifier.width(16.dp))
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(Palette.Hairline),
                )
                Spacer(Modifier.width(16.dp))
                Column(
                    modifier = Modifier
                        .width(240.dp)
                        .fillMaxHeight(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Center the take bar and the microphone while they fit
                    // and scroll on a shorter window; the actions stay pinned
                    // below either way, exactly like the review rail.
                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .heightIn(min = maxHeight),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 72.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                takeBar()
                            }
                            Spacer(Modifier.height(8.dp))
                            statusText()
                            Spacer(Modifier.height(8.dp))
                            mic()
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    actions()
                }
            }
        } else {
            titleRow()
            Spacer(Modifier.height(8.dp))
            promptCard(
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 72.dp),
                contentAlignment = Alignment.Center,
            ) {
                takeBar()
            }
            Spacer(Modifier.height(8.dp))
            statusText()
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                mic()
            }
            Spacer(Modifier.height(12.dp))
            actions()
        }
    }
}

@Composable
private fun ReadAloudPromptCard(
    prompt: String,
    phonetic: String,
    wordPhonetics: List<String>,
    meaning: String?,
    modifier: Modifier = Modifier,
) {
    val meaningLabel = stringResource(R.string.policy_quiz_read_meaning)
    // A tablet's prompt block starts at the card's left padding, so its
    // Chinese annotation sits under the English word instead of drifting to
    // the middle of the card. Phones keep the centred annotation they shipped
    // with (2026-12-10 user rule).
    val subStyle = Type.Callout.copy(
        color = Palette.SecondaryLabel,
        textAlign = if (phoneIsTablet()) TextAlign.Start else TextAlign.Center,
    )
    // A long prompt wraps into more word pairs than the card can show on a
    // short landscape window or a narrow portrait one. The block scrolls
    // inside the card and the bar on its right edge stays put, matching the
    // review body; a short prompt keeps the old centered look.
    val scroll = rememberScrollState()
    BoxWithConstraints(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Palette.Fill),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .quizScrollBar(scroll, false)
                .verticalScroll(scroll)
                .heightIn(min = maxHeight)
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            // The same word→reading pairing as the dictation question: the
            // child reads each word with its IPA underneath before recording.
            // The block adapts to phone / pad portrait and landscape; a word
            // without data simply has no reading, never a placeholder or the
            // sentence phonetic.
            ReadAloudWordPairs(
                prompt = prompt,
                phonetic = phonetic,
                wordPhonetics = wordPhonetics,
                wordColor = Palette.Label,
            )
            if (meaning != null) {
                Spacer(Modifier.height(8.dp))
                // The TV's CJK fallback has no bold face, so the Chinese
                // translation takes the faux-bold pass; the label rides along
                // in the same line.
                CjkBoldText(
                    meaningLabel + "  " + meaning,
                    style = subStyle,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}


@Composable
private fun QuizReadAloudUnsupportedPage(item: QuizItem, onExit: () -> Unit) {
    BackHandler(onBack = onExit)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BasicText(
            item.prompt,
            style = Type.LargeTitle.copy(textAlign = TextAlign.Center),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        BasicText(
            stringResource(R.string.policy_quiz_read_unsupported),
            style = Type.Body.copy(color = Palette.SecondaryLabel, textAlign = TextAlign.Center),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(20.dp))
        LockButton(
            label = stringResource(R.string.policy_quiz_exit),
            onClick = onExit,
            width = 200.dp,
            primary = true,
        )
    }
}

@Composable
private fun QuizReadAloudBrokenPage(item: QuizItem, onExit: () -> Unit) {
    BackHandler(onBack = onExit)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BasicText(
            item.prompt,
            style = Type.LargeTitle.copy(textAlign = TextAlign.Center),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        BasicText(
            stringResource(R.string.policy_quiz_read_broken),
            style = Type.Body.copy(color = Palette.Orange, textAlign = TextAlign.Center),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(20.dp))
        LockButton(
            label = stringResource(R.string.policy_quiz_exit),
            onClick = onExit,
            width = 200.dp,
            primary = true,
        )
    }
}

/**
 * Hold-to-record microphone: the clip starts on press and ends when the finger
 * lifts, like a voice assistant. While recording, the glyph turns into a live
 * waveform in the same spot — there is no stop button, because releasing is the
 * only control. A release that lands before the recorder has finished starting
 * is handled by the page (it stops the clip as soon as it starts); this control
 * only reports press and release. A greyed microphone (permission missing)
 * stays tappable so the page can ask for the grant.
 */
@Composable
internal fun ReadAloudMicButton(
    recording: Boolean,
    enabled: Boolean,
    greyed: Boolean,
    level: Float,
    onPress: () -> Unit,
    onRelease: () -> Unit,
) {
    val currentEnabled = rememberUpdatedState(enabled)
    val currentRecording = rememberUpdatedState(recording)
    val currentPress = rememberUpdatedState(onPress)
    val currentRelease = rememberUpdatedState(onRelease)
    var held by remember { mutableStateOf(false) }
    val dimmed = !enabled || greyed
    val label = stringResource(
        when {
            greyed -> R.string.policy_quiz_read_permission_required
            recording -> R.string.policy_quiz_read_stop
            else -> R.string.policy_quiz_read_start
        },
    )
    Box(
        modifier = Modifier
            .size(76.dp)
            // The recognizer is keyed on nothing: READY flips to RECORDING while
            // the finger is still down, and a keyed pointerInput would cancel the
            // gesture and eat the release.
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        if (currentEnabled.value) {
                            held = true
                            currentPress.value()
                            tryAwaitRelease()
                            held = false
                            currentRelease.value()
                        }
                    },
                )
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = label
                if (!enabled) disabled()
                // TalkBack cannot hold a finger down; its click toggles instead.
                onClick {
                    if (currentRecording.value) {
                        currentRelease.value()
                    } else {
                        currentPress.value()
                    }
                    true
                }
            }
            .focusable(enabled),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(
                    when {
                        dimmed -> Palette.Fill.copy(alpha = 0.55f)
                        recording || held -> Palette.Red
                        else -> Palette.FillStrong
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (recording && !dimmed) {
                RecordingWaveIcon(level = level, modifier = Modifier.size(36.dp))
            } else {
                Canvas(Modifier.size(36.dp)) {
                    val tint = if (dimmed) Palette.SecondaryLabel else Color.White
                    val stem = size.width * 0.06f
                    val capsuleWidth = size.width * 0.30f
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(
                            (size.width - capsuleWidth) / 2f,
                            size.height * 0.06f,
                        ),
                        size = Size(capsuleWidth, size.height * 0.50f),
                        cornerRadius = CornerRadius(capsuleWidth / 2f),
                    )
                    drawArc(
                        color = tint,
                        startAngle = 0f,
                        sweepAngle = 180f,
                        useCenter = false,
                        topLeft = Offset(size.width * 0.17f, size.height * 0.26f),
                        size = Size(size.width * 0.66f, size.height * 0.44f),
                        style = Stroke(width = stem, cap = StrokeCap.Round),
                    )
                    drawLine(
                        color = tint,
                        start = Offset(size.width / 2f, size.height * 0.70f),
                        end = Offset(size.width / 2f, size.height * 0.90f),
                        strokeWidth = stem,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = tint,
                        start = Offset(size.width * 0.30f, size.height * 0.90f),
                        end = Offset(size.width * 0.70f, size.height * 0.90f),
                        strokeWidth = stem,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}

/**
 * The live "receiving audio" glyph shown while recording. The bars keep moving
 * on their own (the take is running) and grow with the captured level, so the
 * child sees the microphone is listening without any extra meter. It is only
 * composed while recording, so nothing animates on an idle page.
 */
@Composable
private fun RecordingWaveIcon(level: Float, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "read-aloud-wave")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_100, easing = LinearEasing),
        ),
        label = "wave-phase",
    )
    val voice = sqrt(level.coerceIn(0f, 1f))
    Canvas(modifier) {
        val barWidth = size.width * 0.14f
        val gap = size.width * 0.11f
        val totalWidth = barWidth * 3 + gap * 2
        val left = (size.width - totalWidth) / 2f
        repeat(3) { index ->
            val wave = sin(phase + index * 1.05f)
            val factor = (0.42f + 0.22f * wave + 0.50f * voice).coerceIn(0.18f, 1f)
            val barHeight = size.height * factor
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(
                    left + index * (barWidth + gap),
                    (size.height - barHeight) / 2f,
                ),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f),
            )
        }
    }
}

@Composable
internal fun ReadAloudPlayButton(
    playing: Boolean,
    onClick: () -> Unit,
    diameter: Dp = 76.dp,
    enabled: Boolean = true,
) {
    val focusRequester = remember { FocusRequester() }
    Pressable(
        onClick = onClick,
        enabled = enabled,
        focusRequester = focusRequester,
        focusedScale = 1.05f,
        label = stringResource(
            if (playing) R.string.policy_quiz_read_stop_play else R.string.policy_quiz_read_play,
        ),
        modifier = Modifier.size(diameter),
    ) { state ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(
                    when {
                        !enabled -> Palette.Fill.copy(alpha = 0.55f)
                        playing -> Palette.Orange
                        state.focused -> Palette.Focus
                        else -> Palette.FillStrong
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(diameter * 0.48f)) {
                val tint = when {
                    !enabled -> Palette.SecondaryLabel
                    !playing && state.focused -> Palette.OnFocus
                    else -> Color.White
                }
                if (playing) {
                    val side = size.minDimension * 0.52f
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset((size.width - side) / 2f, (size.height - side) / 2f),
                        size = Size(side, side),
                        cornerRadius = CornerRadius(side * 0.16f),
                    )
                } else {
                    val path = Path().apply {
                        moveTo(size.width * 0.30f, size.height * 0.12f)
                        lineTo(size.width * 0.86f, size.height * 0.50f)
                        lineTo(size.width * 0.30f, size.height * 0.88f)
                        close()
                    }
                    drawPath(path, tint)
                }
            }
        }
    }
}

/**
 * The recorded clip, shown in the slot directly above the microphone: play it
 * on the left. The bar has no delete action — the microphone below it stays on
 * screen for the whole review, so a new take simply replaces this one.
 */
@Composable
private fun ReadAloudClipBar(
    playing: Boolean,
    durationMs: Long,
    onTogglePlayback: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Palette.Fill),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ReadAloudPlayButton(
                    playing = playing,
                    onClick = onTogglePlayback,
                    diameter = 48.dp,
                )
                Spacer(Modifier.width(14.dp))
                Column {
                    BasicText(
                        clockText(durationMs),
                        style = Type.Headline,
                    )
                    Spacer(Modifier.height(2.dp))
                    BasicText(
                        stringResource(
                            if (playing) {
                                R.string.policy_quiz_read_playing
                            } else {
                                R.string.policy_quiz_read_play
                            },
                        ),
                        style = Type.Caption.copy(color = Palette.SecondaryLabel),
                    )
                }
            }
        }
    }
}


/**
 * Compact pill for the phone quiz pages' bottom actions: it hugs its label (no
 * fixed width, no side blank space), matching the phone pages on master. The
 * read-aloud question page, the wrong read-aloud feedback page and the
 * practice strip share this one shape.
 */
@Composable
internal fun QuizCompactActionButton(
    label: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null,
    onFocused: ((Boolean) -> Unit)? = null,
    onKey: ((KeyEvent) -> Boolean)? = null,
    height: Dp = 40.dp,
    labelStyle: TextStyle = Type.Callout,
    labelColor: Color? = null,
) {
    Pressable(
        onClick = onClick,
        enabled = enabled,
        focusRequester = focusRequester,
        focusedScale = 1.04f,
        onFocused = onFocused,
        onKey = onKey,
        label = label,
    ) { state ->
        Box(
            modifier = Modifier
                .height(height)
                .clip(RoundedCornerShape(13.dp))
                .background(
                    when {
                        !enabled -> Palette.Fill.copy(alpha = 0.55f)
                        primary && state.focused -> Palette.Focus
                        primary -> Palette.FillStrong
                        state.focused -> Palette.Focus
                        else -> Palette.Fill
                    },
                )
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                label,
                style = labelStyle.copy(
                    color = when {
                        !enabled -> Palette.SecondaryLabel
                        // On the near-white focus plate white text vanishes;
                        // the focused state inverts to the dark content color.
                        state.focused -> Palette.OnFocus
                        labelColor != null -> labelColor
                        primary -> Color.White
                        else -> Palette.Label
                    },
                ),
                maxLines = 1,
            )
        }
    }
}

internal fun hasRecordPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

/** Compose's LocalContext can be a wrapper; the permission API needs the activity. */
internal fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

internal fun openAppSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    )
    try {
        context.startActivity(intent)
    } catch (error: Exception) {
        Log.e("QuizReadAloud", "cannot open app settings", error)
    }
}

internal fun scoreFailureText(kind: ScoreFailureKind): Int = when (kind) {
    ScoreFailureKind.NOT_CONFIGURED -> R.string.policy_quiz_read_error_not_configured
    ScoreFailureKind.AUTH -> R.string.policy_quiz_read_error_auth
    ScoreFailureKind.SERVICE_NOT_OPENED -> R.string.policy_quiz_read_error_service
    ScoreFailureKind.QUOTA -> R.string.policy_quiz_read_error_quota
    ScoreFailureKind.INVALID_AUDIO -> R.string.policy_quiz_read_error_invalid_audio
    ScoreFailureKind.REF_TEXT_REJECTED -> R.string.policy_quiz_read_error_ref_text
    ScoreFailureKind.INVALID_RESPONSE -> R.string.policy_quiz_read_error_response
    ScoreFailureKind.NETWORK,
    ScoreFailureKind.TIMEOUT,
    -> R.string.policy_quiz_read_error_network
    ScoreFailureKind.SERVER -> R.string.policy_quiz_read_error_generic
}

/**
 * Maps a cloud scoring failure code to the local scorer's failure state, so
 * the page keeps its original error presentation.
 */
internal fun cloudScoreFailureKind(code: String): ScoreFailureKind = when (code) {
    "READ_ALOUD_INVALID_AUDIO", "INVALID_ANSWER" -> ScoreFailureKind.INVALID_AUDIO
    "READ_ALOUD_EXHAUSTED" -> ScoreFailureKind.QUOTA
    "NETWORK" -> ScoreFailureKind.NETWORK
    else -> ScoreFailureKind.SERVER
}

/**
 * Whether the same clip may be submitted again. Terminal verdicts (attempts /
 * round / family quota exhausted, the round is gone, or a contract violation)
 * must not offer a pointless retry; every other code stays retryable so a
 * transient failure never disables recording for good.
 */
internal fun cloudScoreFailureRetryable(code: String): Boolean = when (code) {
    "READ_ALOUD_INVALID_AUDIO",
    "INVALID_ANSWER",
    "READ_ALOUD_EXHAUSTED",
    "READ_ALOUD_ALREADY_ANSWERED",
    "DUPLICATE_ANSWER",
    "EXPIRED",
    "CONTRACT",
    "NOT_RUNNING",
    "FEEDBACK_OPEN",
    "WRONG_ANSWER_KIND",
    "STATE",
    -> false
    else -> true
}

internal fun clockText(ms: Long): String {
    val total = (ms.coerceAtLeast(0L) / 1_000L).toInt()
    return String.format(Locale.ROOT, "%02d:%02d", total / 60, total % 60)
}
