package com.acplus.tv.ui.policy

import android.Manifest
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.acplus.tv.R
import com.acplus.tv.quiz.AndroidReadAloudRecorder
import com.acplus.tv.quiz.CloudReadAloudPractice
import com.acplus.tv.quiz.CloudRunClient
import com.acplus.tv.quiz.QuizSpeechPlayer
import com.acplus.tv.quiz.ReadAloudClipPlayer
import com.acplus.tv.quiz.TencentSoeClient
import com.acplus.tv.ui.components.Pressable
import com.acplus.tv.ui.theme.LocalReducedMotion
import com.acplus.tv.ui.theme.Palette
import com.acplus.tv.ui.theme.Type
import com.planyourtv.policy.quiz.QuizItem
import com.planyourtv.policy.quiz.QuizReadAloudSpec
import com.planyourtv.quiz.InvalidReason
import com.planyourtv.quiz.QuizRuntime
import com.planyourtv.quiz.ReadAloudScoreRequest
import com.planyourtv.quiz.ReadAloudScoreResult
import com.planyourtv.quiz.RecorderFailure
import com.planyourtv.quiz.RecordingResult
import com.planyourtv.quiz.ScoreFailureKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

private const val TAG = "QuizReadAloudPractice"

/** The practice strip's own state; it never touches the graded round. */
private enum class PracticePhase {
    /** Microphone permission is missing (or was just denied). */
    PERMISSION,
    READY,
    RECORDING,
    /** The recorder is finishing the raw clip after the finger lifted. */
    CHECKING,
    /** The clip is on its way to the scorer; releasing the mic scores it. */
    SCORING,
    /** A score came back; [lastScore] says pass or fail. */
    RESULT,
    /** The scorer refused or the transport failed; the clip can be retried. */
    FAILED,
}

/**
 * The follow-read practice appended to a wrong read-aloud feedback page.
 *
 * It exists only on that page and never changes the graded round: recording,
 * scoring and the score itself stay local to this strip. Releasing the
 * microphone scores the clip immediately (no confirm step, unlike the graded
 * question) so the child learns right away. A passing take turns the clip bar
 * gold with a ✓ score chip and a short ding; a failing take shows the score in
 * orange. The microphone stays on screen under the bar so a new take is one
 * press away, and a retryable scoring failure can re-score the same clip from
 * the bar.
 */
@Composable
internal fun ReadAloudPracticeBlock(
    item: QuizItem,
    spec: QuizReadAloudSpec,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val recorder = remember(item.questionId) { AndroidReadAloudRecorder(context) }
    val scorer = remember { TencentSoeClient() }
    val clipPlayer = remember(item.questionId) { ReadAloudClipPlayer() }
    val level by recorder.level.collectAsState()
    val playing by clipPlayer.playing.collectAsState()
    val playbackFailed by clipPlayer.failed.collectAsState()

    var phase by remember(item.questionId) {
        mutableStateOf(
            if (hasRecordPermission(context)) PracticePhase.READY else PracticePhase.PERMISSION,
        )
    }
    var permissionDenied by remember(item.questionId) { mutableStateOf(false) }
    var statusError by remember(item.questionId) { mutableStateOf<Int?>(null) }
    var statusErrorMessage by remember(item.questionId) { mutableStateOf<String?>(null) }
    var canRetryScore by remember(item.questionId) { mutableStateOf(false) }
    var recordedWav by remember(item.questionId) { mutableStateOf<ByteArray?>(null) }
    var takeRequestId by remember(item.questionId) { mutableStateOf<String?>(null) }
    var recordedAt by remember(item.questionId) { mutableLongStateOf(0L) }
    var recordedDurationMs by remember(item.questionId) { mutableLongStateOf(0L) }
    var lastScore by remember(item.questionId) { mutableStateOf<Int?>(null) }
    var starting by remember(item.questionId) { mutableStateOf(false) }
    var pressActive by remember(item.questionId) { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            permissionDenied = false
            if (phase == PracticePhase.PERMISSION) phase = PracticePhase.READY
        } else {
            permissionDenied = true
        }
    }

    /**
     * Same single entry point as the graded page: the first tap asks for the
     * grant, and once the system no longer shows its dialog the tap opens this
     * app's settings instead.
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
                phase == PracticePhase.PERMISSION &&
                hasRecordPermission(context)
            ) {
                permissionDenied = false
                phase = PracticePhase.READY
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    DisposableEffect(recorder) {
        onDispose { recorder.cancel() }
    }
    DisposableEffect(clipPlayer) {
        onDispose { clipPlayer.release() }
    }

    /** Drop the take and everything that describes it, but keep [statusError]. */
    fun clearTake() {
        recordedWav = null
        recordedAt = 0L
        recordedDurationMs = 0L
        lastScore = null
        canRetryScore = false
        takeRequestId = null
        clipPlayer.reset()
    }

    fun scoreClip(wav: ByteArray, stoppedAt: Long) {
        clipPlayer.stop()
        phase = PracticePhase.SCORING
        statusError = null
                    statusErrorMessage = null
        canRetryScore = false
        // One id per take: retrying the same clip replays the stored verdict
        // instead of consuming another paid call.
        val requestId = takeRequestId ?: UUID.randomUUID().toString().also {
            takeRequestId = it
        }
        // Cloud rounds are scored by the question bank (Tencent behind it); the
        // phone holds no paid credentials. Local rounds keep the local scorer.
        val cloudSession = QuizRuntime.state.value.session?.takeIf { it.cloudRunUid != null }
        val cloudOrderNo = cloudSession?.let { CloudRunClient.orderNoOf(item.questionId) }
        scope.launch {
            val result = if (cloudSession != null) {
                if (cloudOrderNo == null) {
                    Log.e(
                        TAG,
                        "cloud practice item has no order number: ${item.questionId}",
                    )
                    ReadAloudScoreResult.Failed(ScoreFailureKind.INVALID_RESPONSE, false)
                } else {
                    CloudReadAloudPractice.score(cloudSession, cloudOrderNo, requestId, wav)
                }
            } else {
                scorer.score(
                    ReadAloudScoreRequest(
                        wav = wav,
                        refText = item.prompt,
                        maxRecordSec = spec.maxRecordSec,
                        requestId = requestId,
                    ),
                )
            }
            when (result) {
                is ReadAloudScoreResult.Scored -> {
                    lastScore = result.score
                    statusError = null
                    statusErrorMessage = null
                    canRetryScore = false
                    phase = PracticePhase.RESULT
                    // Practice-only reward: a short ding, no voice line and no
                    // write to the round. The clip bar turns gold on a pass.
                    if (result.score >= spec.passScore) QuizSfx.play(QuizSfx.Event.CORRECT)
                }

                is ReadAloudScoreResult.Failed -> {
                    lastScore = null
                    if (result.message.isNullOrBlank()) {
                        statusErrorMessage = null
                        statusError = scoreFailureText(result.kind)
                    } else {
                        statusErrorMessage = result.message
                        statusError = null
                    }
                    canRetryScore = result.retryable &&
                        result.kind != ScoreFailureKind.INVALID_AUDIO
                    if (result.kind == ScoreFailureKind.INVALID_AUDIO) {
                        // The clip itself is unusable, so keep the microphone
                        // on screen for a fresh reading.
                        clearTake()
                        phase = PracticePhase.READY
                    } else {
                        phase = PracticePhase.FAILED
                    }
                }
            }
        }
    }

    fun stopRecording() {
        if (phase != PracticePhase.RECORDING) return
        phase = PracticePhase.CHECKING
        val stoppedAt = System.currentTimeMillis()
        scope.launch {
            when (val result = recorder.stop()) {
                is RecordingResult.Captured -> {
                    recordedWav = result.wav
                    takeRequestId = UUID.randomUUID().toString()
                    recordedAt = stoppedAt
                    recordedDurationMs = result.durationMs
                    lastScore = null
                    statusError = null
                    statusErrorMessage = null
                    canRetryScore = false
                    clipPlayer.reset()
                    // No confirm step here: the practice is for immediate
                    // right/wrong feedback, unlike the graded question.
                    scoreClip(result.wav, stoppedAt)
                    // The bar plays the take by itself as soon as it appears,
                    // matching the graded page; tapping the bar still replays.
                    clipPlayer.play(result.wav)
                }

                is RecordingResult.Invalid -> {
                    statusError = when (result.reason) {
                        InvalidReason.TOO_SHORT -> R.string.policy_quiz_read_too_short
                        InvalidReason.SILENT -> R.string.policy_quiz_read_invalid
                    }
                    clearTake()
                    phase = PracticePhase.READY
                }

                is RecordingResult.Failed -> {
                    statusError = R.string.policy_quiz_read_recorder_failed
                    clearTake()
                    phase = PracticePhase.READY
                }
            }
        }
    }

    fun startRecording() {
        if (starting) return
        if (phase != PracticePhase.READY &&
            phase != PracticePhase.RESULT &&
            phase != PracticePhase.FAILED
        ) {
            return
        }
        if (!hasRecordPermission(context)) {
            phase = PracticePhase.PERMISSION
            return
        }
        // The English model reading must not land inside this take.
        QuizSpeechPlayer.stop()
        starting = true
        scope.launch {
            val result = recorder.start()
            starting = false
            if (result.isSuccess) {
                clearTake()
                statusError = null
                    statusErrorMessage = null
                phase = PracticePhase.RECORDING
                // The finger may already be up (a quick tap): never leave the
                // microphone recording after the touch has ended.
                if (!pressActive) stopRecording()
            } else {
                val kind = AndroidReadAloudRecorder.failureKind(result.exceptionOrNull())
                if (kind == RecorderFailure.PERMISSION_DENIED) {
                    permissionDenied = true
                    phase = PracticePhase.PERMISSION
                } else {
                    statusError = R.string.policy_quiz_read_recorder_failed
                    phase = PracticePhase.READY
                }
            }
        }
    }

    /** Hold-to-record, exactly like the graded read-aloud page. */
    fun onMicPress() {
        pressActive = true
        if (!hasRecordPermission(context)) {
            requestMicPermission()
            return
        }
        if (phase == PracticePhase.RECORDING) return
        startRecording()
    }

    fun onMicRelease() {
        pressActive = false
        if (phase == PracticePhase.RECORDING) stopRecording()
    }

    fun retryScore() {
        if (phase != PracticePhase.FAILED || !canRetryScore) return
        val wav = recordedWav ?: return
        val stoppedAt = recordedAt
        if (stoppedAt <= 0L) return
        scoreClip(wav, stoppedAt)
    }

    fun togglePlayback() {
        if (phase != PracticePhase.RESULT && phase != PracticePhase.FAILED) return
        if (playing) {
            clipPlayer.stop()
        } else {
            recordedWav?.let(clipPlayer::play)
        }
    }

    val passed = lastScore != null && lastScore!! >= spec.passScore
    val failedText = statusErrorMessage ?: statusError?.let { stringResource(it) }.orEmpty()
    val status = when (phase) {
        PracticePhase.PERMISSION ->
            stringResource(R.string.policy_quiz_read_permission_required)
        PracticePhase.READY -> if (statusError != null) {
            failedText
        } else {
            stringResource(R.string.policy_quiz_read_practice_hint)
        }
        PracticePhase.RECORDING -> stringResource(R.string.policy_quiz_read_recording_hint)
        PracticePhase.CHECKING -> stringResource(R.string.policy_quiz_read_checking)
        PracticePhase.SCORING -> stringResource(R.string.policy_quiz_read_scoring)
        PracticePhase.RESULT -> when {
            playbackFailed -> stringResource(R.string.policy_quiz_read_play_failed)
            passed -> stringResource(R.string.policy_quiz_read_correct_title)
            else -> stringResource(R.string.policy_quiz_read_practice_fail)
        }
        PracticePhase.FAILED -> failedText
    }
    val statusColor = when {
        phase == PracticePhase.PERMISSION -> Palette.Orange
        phase == PracticePhase.READY && statusError != null -> Palette.Orange
        phase == PracticePhase.FAILED -> Palette.Orange
        phase == PracticePhase.RESULT && playbackFailed -> Palette.Orange
        phase == PracticePhase.RESULT && passed -> QuizGold
        phase == PracticePhase.RESULT -> Palette.Orange
        else -> Palette.SecondaryLabel
    }

    // One short pulse when a take passes; it is a confirmation, not a loop.
    val reducedMotion = LocalReducedMotion.current
    var pulse by remember(item.questionId) { mutableStateOf(false) }
    LaunchedEffect(phase, lastScore) {
        if (phase == PracticePhase.RESULT && passed) {
            pulse = true
            delay(180)
            pulse = false
        }
    }
    val pulseScale by animateFloatAsState(
        targetValue = if (pulse && !reducedMotion) 1.025f else 1f,
        animationSpec = tween(durationMillis = 180),
        label = "read-aloud-practice-pass",
    )

    val barVisible = recordedWav != null && recordedDurationMs > 0L &&
        (phase == PracticePhase.SCORING ||
            phase == PracticePhase.RESULT ||
            phase == PracticePhase.FAILED)

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (barVisible) {
            PracticeClipBar(
                playing = playing,
                durationMs = recordedDurationMs,
                scoring = phase == PracticePhase.SCORING,
                score = lastScore,
                passed = passed,
                retryVisible = phase == PracticePhase.FAILED && canRetryScore,
                modifier = Modifier.graphicsLayer {
                    scaleX = pulseScale
                    scaleY = pulseScale
                },
                onTogglePlayback = ::togglePlayback,
                onRetry = ::retryScore,
            )
            Spacer(Modifier.height(8.dp))
        }
        BasicText(
            status,
            style = Type.Caption.copy(color = statusColor, textAlign = TextAlign.Center),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        ReadAloudMicButton(
            recording = phase == PracticePhase.RECORDING || starting,
            enabled = when (phase) {
                PracticePhase.PERMISSION,
                PracticePhase.RECORDING,
                -> true
                PracticePhase.READY,
                PracticePhase.RESULT,
                PracticePhase.FAILED,
                -> !starting
                else -> false
            },
            greyed = phase == PracticePhase.PERMISSION,
            level = level,
            onPress = ::onMicPress,
            onRelease = ::onMicRelease,
        )
    }
}

/**
 * The practice's take bar: the same 48dp play control and 20dp plate as the
 * graded clip bar, with a score chip on the right instead of the ✕. A passing
 * score turns the plate gold; a failing score stays neutral with an orange
 * score chip. No delete action: a new take simply replaces the clip.
 */
@Composable
private fun PracticeClipBar(
    playing: Boolean,
    durationMs: Long,
    scoring: Boolean,
    score: Int?,
    passed: Boolean,
    retryVisible: Boolean,
    modifier: Modifier = Modifier,
    onTogglePlayback: () -> Unit,
    onRetry: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val gold = !scoring && score != null && passed
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            modifier = modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .clip(shape)
                .background(if (gold) QuizGold.copy(alpha = 0.16f) else Palette.Fill)
                .then(
                    if (gold) {
                        Modifier.border(1.dp, QuizGold.copy(alpha = 0.8f), shape)
                    } else {
                        Modifier
                    },
                ),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ReadAloudPlayButton(
                    playing = playing,
                    onClick = onTogglePlayback,
                    diameter = 48.dp,
                    enabled = !scoring,
                )
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    BasicText(
                        clockText(durationMs),
                        style = Type.Headline,
                    )
                    Spacer(Modifier.height(2.dp))
                    BasicText(
                        stringResource(
                            when {
                                scoring -> R.string.policy_quiz_read_scoring
                                playing -> R.string.policy_quiz_read_playing
                                else -> R.string.policy_quiz_read_play
                            },
                        ),
                        style = Type.Caption.copy(color = Palette.SecondaryLabel),
                    )
                }
                if (!scoring) {
                    when {
                        score != null -> PracticeScoreChip(score = score, passed = passed)
                        retryVisible -> PracticeRetryChip(onRetry = onRetry)
                    }
                }
            }
        }
    }
}

@Composable
private fun PracticeScoreChip(score: Int, passed: Boolean) {
    val color = if (passed) QuizGold else Palette.Orange
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        BasicText(
            stringResource(
                if (passed) {
                    R.string.policy_quiz_read_practice_score_pass
                } else {
                    R.string.policy_quiz_read_practice_score
                },
                score,
            ),
            style = Type.Callout.copy(color = color),
            maxLines = 1,
        )
    }
}

@Composable
private fun PracticeRetryChip(onRetry: () -> Unit) {
    val label = stringResource(R.string.policy_quiz_read_retry_score)
    Pressable(
        onClick = onRetry,
        focusedScale = 1.05f,
        label = label,
    ) { state ->
        Box(
            modifier = Modifier
                .height(30.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (state.focused) Palette.Focus else Palette.FillStrong)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                label,
                style = Type.Caption.copy(
                    color = if (state.focused) Palette.OnFocus else Color.White,
                ),
                maxLines = 1,
            )
        }
    }
}