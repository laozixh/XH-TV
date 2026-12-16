package com.acplus.tv.ui.policy

import com.planyourtv.quiz.*
import android.view.KeyEvent as NativeKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.acplus.tv.ProductTraits
import com.acplus.tv.R
import com.acplus.tv.apps.AppEntry
import com.acplus.tv.quiz.CloudQuizPreparer
import com.acplus.tv.quiz.QuizChallenge
import com.acplus.tv.quiz.QuizConfigDocumentSync
import com.planyourtv.policy.PolicyFlowTrace
import com.planyourtv.policy.PolicyRuntime
import com.planyourtv.runtime.FamilyHub
import com.acplus.tv.policy.PolicyModeCoordinator
import com.acplus.tv.policy.PolicyProduct
import com.acplus.tv.policy.web.ParentWebCenter
import com.acplus.tv.policy.QuizAudioGate
import com.acplus.tv.policy.media.PolicyVideoLibrary
import com.acplus.tv.quiz.QuizRecovery
import com.planyourtv.quiz.QuizResultTone
import com.planyourtv.quiz.QuizRuntime
import com.planyourtv.quiz.QuizSessionStore
import com.acplus.tv.quiz.QuizSpeechFailure
import com.acplus.tv.quiz.QuizSpeechPlayer
import com.acplus.tv.system.DiagLog
import com.acplus.tv.system.Sounds
import com.acplus.tv.ui.PhoneLayout
import com.acplus.tv.ui.components.CjkBoldText
import com.acplus.tv.ui.components.Pressable
import com.acplus.tv.ui.components.consumeTaps
import com.acplus.tv.ui.components.dismissOnTap
import com.acplus.tv.ui.components.glassEdge
import com.acplus.tv.ui.phoneWindowSize
import com.acplus.tv.ui.components.isSelect
import com.acplus.tv.ui.components.liquidGlass
import com.acplus.tv.ui.phoneContentMaxHeight
import com.acplus.tv.ui.phoneIsTablet
import com.acplus.tv.ui.phoneIsWide
import com.acplus.tv.ui.phoneShortLandscape
import com.acplus.tv.ui.theme.Glyph
import com.acplus.tv.ui.theme.LocalReducedMotion
import com.acplus.tv.ui.theme.Motion
import com.acplus.tv.ui.theme.GlyphIcon
import com.acplus.tv.ui.theme.Palette
import com.acplus.tv.ui.theme.Type
import com.acplus.tv.ui.wallpaper.latestBringIntoView
import com.acplus.tv.wallpaper.PhoneServer
import com.planyourtv.policy.PolicyVoiceBus
import com.planyourtv.policy.PolicyVoiceCue
import com.planyourtv.policy.quiz.PinyinSpan
import com.planyourtv.policy.quiz.QuizAnswerScope
import com.planyourtv.policy.quiz.QuizConfig
import com.planyourtv.policy.quiz.QuizDictationText
import com.planyourtv.policy.quiz.QuizItem
import com.planyourtv.policy.quiz.QuizPresentation
import com.planyourtv.policy.quiz.QuizRewardProfile
import com.planyourtv.policy.quiz.QuizScoring
import com.planyourtv.policy.quiz.QuizScoringV6
import com.planyourtv.policy.quiz.QuizSession
import com.planyourtv.policy.quiz.QuizSessionStatus
import com.planyourtv.policy.quiz.QuizSubmission
import com.planyourtv.policy.quiz.normalizeAnswerHoldSec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Quiz-only score colors. Gold means the child earned something (a reward, an
 * unlocked score, a correct celebration); red means a deduction, a wrong
 * answer or an unmet threshold, matching the app's warning color. Green marks
 * the right answer in the review, so it keeps its usual success meaning. The
 * score palette stays local to the quiz and must not be promoted into
 * [Palette].
 */
internal val QuizGold = Color(0xFFFFD45A)
private val QuizLoss = Palette.Red
private val QuizCorrect = Palette.Green
// Format is not a score, so it must not borrow the quiz's red loss or gold
// reward colors. The banner marks single choice in green, multiple in orange.
private val QuizFormatSingle = Color(0xFF64D2FF)

/**
 * The lock-screen quiz entry. It has three faces: the parent setup QR while a
 * session is missing or still a draft, the challenge itself once READY, and the
 * result after the TV has settled the round. Question data never leaves this
 * screen except through the encrypted session record.
 */
@Composable
fun PolicyQuizScreen(
    /**
     * The entertainment app that opened this quiz, or null for the dedicated quiz tile.
     * Only a successful start opens it; every other outcome returns to the desktop.
     */
    target: AppEntry?,
    onClose: () -> Unit,
) {
    val state by QuizRuntime.state.collectAsState()
    var loaded by remember { mutableStateOf(false) }
    var confirmExit by remember { mutableStateOf(false) }
    var exitBusy by remember { mutableStateOf(false) }
    var exitFailed by remember { mutableStateOf(false) }
    val exitFailedText = stringResource(R.string.policy_quiz_exit_failed)
    // The correct-answer reward flash lives above the round face, so the last
    // answer's flash still plays while the report replaces the round.
    var reward by remember { mutableStateOf<QuizReward?>(null) }
    // A bound TV always goes through the cloud preparer first; the local QR
    // setup belongs exclusively to unbound TVs.
    val hosted = QuizChallenge.isHosted()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    // The pool is small and quiz-scoped: preload it while the start film plays,
    // then release it as soon as the child leaves the challenge.
    DisposableEffect(context) {
        QuizSfx.install(context)
        onDispose {
            QuizSfx.release()
            // Leaving the challenge must not leave a synthesized question
            // talking over the desktop or the target app.
            QuizSpeechPlayer.stop()
        }
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            // Import a legacy local READY session or finish a round interrupted
            // by process death before choosing the screen branch.
            QuizRecovery.reconcile()
            QuizRuntime.refresh()
            // The lock screen keeps an expired record only long enough to explain
            // it. Opening the entry clears it and falls through to the setup QR.
            if (QuizRuntime.state.value.sessionState == "expired") QuizChallenge.abandon()
        }
        loaded = true
    }

    fun closeCleanly() {
        QuizSpeechPlayer.stop()
        onClose()
    }

    fun abandonAndClose() {
        scope.launch {
            withContext(Dispatchers.IO) { QuizChallenge.abandon() }
            closeCleanly()
        }
    }

    // The child confirmed leaving a running round: cancel the server round so
    // the next entry starts from the level picker again. A failed cancellation
    // keeps the round and shows the error instead of wiping it locally.
    fun confirmExitRound() {
        if (exitBusy) return
        exitBusy = true
        exitFailed = false
        scope.launch {
            val result = QuizChallenge.exitRunningRound()
            exitBusy = false
            when (result) {
                QuizChallenge.RunningExitResult.Cleared -> closeCleanly()
                QuizChallenge.RunningExitResult.Kept -> exitFailed = true
            }
        }
    }

    BackHandler {
        // Back may open the exit dialog before the child commits; stop the
        // reading so it does not talk over the confirmation.
        QuizSpeechPlayer.stop()
        when {
            confirmExit -> if (!exitBusy) confirmExit = false
            state.sessionState == "running" -> confirmExit = true
            // The report screen owns Back while it is visible: it completes
            // the review, dismisses after a failed settlement, or exits after
            // a failed start.
            state.sessionState == "settling" ||
                state.sessionState == "starting" ||
                state.sessionState == "start_failed" -> Unit
            else -> closeCleanly()
        }
    }

    // A timeout can open the feedback page while the exit confirmation is
    // still up. Close the dialog when the round leaves the question face, so
    // it cannot sit over the feedback with focus on the page behind it.
    val feedbackOpen = state.session?.run?.feedbackOpen == true
    LaunchedEffect(state.sessionState, feedbackOpen) {
        if (state.sessionState != "running" || feedbackOpen) confirmExit = false
    }

    // PHONE-SEAM: the quiz paints its own full-screen gradient edge-to-edge, but its
    // bottom action rows must clear the always-visible 3-button navigation bar (with
    // gesture navigation it is only a thin strip). The gradient stays full-bleed and
    // only the content is inset. TV has no navigation bar and keeps the exact previous
    // layout.
    val quizNavBottom = if (ProductTraits.isPhone) {
        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    } else {
        0.dp
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF101827), Color(0xFF03060C))))
            .padding(bottom = quizNavBottom),
        contentAlignment = Alignment.Center,
    ) {
        when {
            !loaded -> QuizLoading()
            state.sessionState == "ready" && !hosted -> QuizReadyScreen(
                session = state.session ?: return@Box,
                questionCount = state.readyQuestionCount,
                answerScope = state.answerScope,
                onClose = ::closeCleanly,
            )
            state.sessionState == "running" -> QuizRoundScreen(
                session = state.session ?: return@Box,
                onExit = {
                    exitFailed = false
                    confirmExit = true
                },
                onReward = { reward = it },
            )
            state.sessionState == "settling" ||
                state.sessionState == "starting" ||
                state.sessionState == "start_failed" -> QuizReviewScreen(
                session = state.session ?: return@Box,
                startTarget = target?.packageName,
                onComplete = ::closeCleanly,
                // A gateway entry starts the target from the host, above the lock screen;
                // this composition is usually gone by the time the settle returns.
                onStarted = { if (target == null) closeCleanly() },
                // Keep the round when the screen is dismissed after a failed
                // settlement: the child can re-enter the quiz and retry, and
                // Back must not trap them on the report.
                onDismiss = ::closeCleanly,
                onExit = ::abandonAndClose,
            )
            hosted -> QuizCloudSetupScreen(
                state = state,
                onClose = ::closeCleanly,
            )
            // A leftover or unreadable record can only be reset through the
            // parent page, so keep the setup QR available in that case.
            state.sessionState != "none" || !state.enabled -> QuizSetupScreen(
                onClose = ::closeCleanly,
            )
            // An empty or short bank still opens the level picker: the page already carries the
            // level list, the scan hint and the parent's QR, and the availability check waits
            // for the child's own start press instead of a separate full-screen notice.
            state.bankState == "blocked" || state.bankState == "paused" -> QuizBankEmptyScreen(
                state = state,
                onClose = ::closeCleanly,
            )
            else -> QuizBankStartScreen(
                state = state,
                onClose = ::closeCleanly,
            )
        }

        reward?.let { burst ->
            QuizRewardBurst(burst, onDone = { reward = null })
        }

        if (confirmExit) {
            QuizExitConfirm(
                // Exiting cancels the unified server round as well, so the copy
                // promises a wipe for both local and cloud challenges.
                busy = exitBusy,
                error = if (exitFailed) exitFailedText else null,
                onCancel = {
                    if (!exitBusy) {
                        confirmExit = false
                        exitFailed = false
                    }
                },
                onConfirm = { confirmExitRound() },
            )
        }
    }
}

@Composable
private fun QuizLoading() {
    BasicText(
        stringResource(R.string.policy_quiz_loading),
        style = Type.Caption.copy(color = Palette.SecondaryLabel),
    )
}

/**
 * Parent setup. The QR is a fixed LAN URL for this TV; the web page asks for the
 * parent PIN once and then remembers that phone. It cannot configure anything
 * except the quiz.
 */
@Composable
private fun QuizSetupScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val state by QuizRuntime.state.collectAsState()
    var qr by remember { mutableStateOf<ImageBitmap?>(null) }
    var url by remember { mutableStateOf<String?>(null) }
    var qrLoading by remember { mutableStateOf(true) }
    val backFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        val link = withContext(Dispatchers.IO) {
            PhoneServer.start(context)?.let { "${it}quiz" }
        }
        url = link
        qr = link?.let {
            withContext(Dispatchers.Default) {
                runCatching { PhoneServer.qr(it, scale = 12).asImageBitmap() }.getOrNull()
            }
        }
        qrLoading = false
    }
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(2_000)
            withContext(Dispatchers.IO) { QuizRuntime.refresh() }
        }
    }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { backFocus.requestFocus() }
    }

    val ready = state.sessionState == "ready"
    val title = when (state.sessionState) {
        "ready" -> stringResource(R.string.policy_quiz_ready_title)
        "running", "settling", "starting" -> stringResource(R.string.policy_quiz_running_title)
        else -> stringResource(R.string.policy_quiz_scan_title)
    }
    val body = when (state.sessionState) {
        "ready" -> stringResource(
            R.string.policy_quiz_ready_body,
            state.readyQuestionCount,
            state.challengeConfig.minCorrectCount,
            state.challengeConfig.minutesPerQuestion,
        )
        "running", "settling", "starting" -> stringResource(R.string.policy_quiz_running_body)
        else -> stringResource(R.string.policy_quiz_scan_body)
    }

    // PHONE-SEAM: the 900dp two-column sheet stacks into one scrolling card on a phone.
    if (ProductTraits.isPhone) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .heightIn(max = phoneWindowSize().second - 24.dp)
                .verticalScroll(rememberScrollState())
                .liquidGlass(24.dp)
                .padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            QuizQrCard(qr = QuizQr(url, qr, qrLoading), size = 176.dp)
            url?.let {
                Spacer(Modifier.height(8.dp))
                BasicText(
                    it,
                    style = Type.Caption.copy(
                        color = Palette.SecondaryLabel,
                        textAlign = TextAlign.Center,
                    ),
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(Glyph.Shield, Palette.Label, 22.dp)
                Spacer(Modifier.width(10.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_kicker),
                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                )
            }
            Spacer(Modifier.height(10.dp))
            BasicText(title, style = Type.LargeTitle)
            Spacer(Modifier.height(8.dp))
            BasicText(
                body,
                style = Type.Body.copy(color = Palette.SecondaryLabel),
            )
            if (!ready) {
                Spacer(Modifier.height(8.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_scan_hint),
                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                )
            }
            Spacer(Modifier.height(20.dp))
            LockButton(
                label = stringResource(R.string.policy_back),
                onClick = onClose,
                width = 220.dp,
                focusRequester = backFocus,
                onKey = linearDpadFocus(),
            )
        }
        return
    }

    Row(
        modifier = Modifier
            .widthIn(max = 900.dp)
            .liquidGlass(28.dp)
            .padding(horizontal = 40.dp, vertical = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(36.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(236.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.White)
                    .padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                qr?.let {
                    Image(
                        bitmap = it,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.None,
                        modifier = Modifier.fillMaxSize(),
                    )
                } ?: BasicText(
                    stringResource(
                        if (qrLoading) R.string.policy_quiz_qr_loading else R.string.policy_quiz_offline,
                    ),
                    style = Type.Caption.copy(
                        color = Color(0xFF444B57),
                        textAlign = TextAlign.Center,
                    ),
                    modifier = Modifier.padding(12.dp),
                )
            }
            url?.let {
                Spacer(Modifier.height(8.dp))
                BasicText(
                    it,
                    style = Type.Caption.copy(
                        color = Palette.SecondaryLabel,
                        textAlign = TextAlign.Center,
                    ),
                    modifier = Modifier.widthIn(max = 236.dp),
                )
            }
        }

        Column(modifier = Modifier.width(470.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(Glyph.Shield, Palette.Label, 22.dp)
                Spacer(Modifier.width(10.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_kicker),
                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                )
            }
            Spacer(Modifier.height(10.dp))
            BasicText(title, style = Type.LargeTitle)
            Spacer(Modifier.height(8.dp))
            BasicText(
                body,
                style = Type.Body.copy(color = Palette.SecondaryLabel),
                modifier = Modifier.widthIn(max = 450.dp),
            )
            if (!ready) {
                Spacer(Modifier.height(8.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_scan_hint),
                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                    modifier = Modifier.widthIn(max = 450.dp),
                )
            }
            Spacer(Modifier.height(20.dp))
            LockButton(
                label = stringResource(R.string.policy_back),
                onClick = onClose,
                width = 220.dp,
                focusRequester = backFocus,
                onKey = linearDpadFocus(),
            )
        }
    }
}

internal data class QuizQr(
    val url: String?,
    val bitmap: ImageBitmap?,
    val loading: Boolean,
)

/**
 * The quiz page link is stable for the life of the TV. A failed start leaves the
 * bitmap null so the caller can explain the offline state instead of showing an
 * empty square.
 */
@Composable
internal fun rememberQuizQr(
    scale: Int,
    attempt: Int = 0,
    enabled: Boolean = true,
    fragment: String? = null,
): QuizQr {
    val context = LocalContext.current
    var qr by remember { mutableStateOf(QuizQr(null, null, true)) }
    LaunchedEffect(scale, attempt, enabled, fragment) {
        // A pre-drawn but hidden panel may compose this; only a visible one may start the
        // phone server or spend CPU on the bitmap.
        if (!enabled) return@LaunchedEffect
        qr = QuizQr(qr.url, qr.bitmap, true)
        val link = withContext(Dispatchers.IO) {
            PhoneServer.start(context)?.let { "${it}quiz${fragment.orEmpty()}" }
        }
        val bitmap = link?.let {
            withContext(Dispatchers.Default) {
                runCatching { PhoneServer.qr(it, scale = scale).asImageBitmap() }.getOrNull()
            }
        }
        qr = QuizQr(link, bitmap, false)
    }
    return qr
}

@Composable
private fun QuizQrCard(qr: QuizQr, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White)
            .padding(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        qr.bitmap?.let {
            Image(
                bitmap = it,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.None,
                modifier = Modifier.fillMaxSize(),
            )
        } ?: BasicText(
            stringResource(
                if (qr.loading) R.string.policy_quiz_qr_loading else R.string.policy_quiz_offline,
            ),
            style = Type.Caption.copy(
                color = Color(0xFF444B57),
                textAlign = TextAlign.Center,
            ),
            modifier = Modifier.padding(12.dp),
        )
    }
}

/**
 * Which phone surface the quiz faces advertise. It asks the same router the Control Center's
 * hint uses, so the quiz can never disagree with it: a bound cloud TV shows the mini program,
 * a local TV shows the LAN parent page, and a build without either surface shows nothing.
 */
@Composable
private fun rememberQuizQrTarget(): ParentQrTarget {
    val coordinator by PolicyModeCoordinator.state.collectAsState()
    val runtime by PolicyRuntime.state.collectAsState()
    return parentQrTarget(
        loaded = coordinator.loaded,
        mode = coordinator.mode,
        bound = runtime.bound,
        cloudEnabled = PolicyProduct.cloudEnabled,
        webEnabled = ParentWebCenter.ENABLED,
    )
}

/**
 * The white plate the quiz faces put the code on. The mini program code is a static asset, so
 * only the local parent page starts PhoneServer and waits for a bitmap.
 */
@Composable
private fun QuizQrPlate(target: ParentQrTarget, size: Dp) {
    when (target) {
        ParentQrTarget.HIDDEN -> Unit
        ParentQrTarget.MINI_PROGRAM -> Box(
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(18.dp))
                .background(Color.White)
                .padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.policy_mini_program_qr),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        ParentQrTarget.LOCAL_WEB -> {
            val qr = rememberQuizQr(scale = 8)
            QuizQrCard(qr = qr, size = size)
        }
    }
}

/** Caption under [QuizQrPlate]; the local page keeps the bank hint, the mini program the remote one. */
@Composable
private fun quizQrCaption(target: ParentQrTarget): String = stringResource(
    if (target == ParentQrTarget.MINI_PROGRAM) {
        R.string.policy_parent_qr_remote_hint
    } else {
        R.string.policy_quiz_bank_qr_hint
    },
)

/**
 * The shared film-first start surface. The glass card and QR rise in with a
 * spring on the first frame after entry, over the film rather than after it;
 * the film keeps playing as the background. OK is swallowed until the card is
 * visible so repeated presses can never pick a level or begin a round. A round
 * starts on a fresh OK press once the card is visible.
 *
 * PHONE-SEAM: on a touch screen the start face is its own exit — a tap on any
 * blank area around the card runs the same close path as Back. The card, its
 * panels and the QR block consume their own taps, so only blank areas dismiss.
 * The TV build has no touch surface and keeps the remote's Back key as the
 * only exit.
 */
@Composable
private fun QuizStartShell(
    busy: Boolean,
    leaving: Boolean,
    onStart: () -> Unit,
    onStep: ((Int) -> Unit)?,
    onDismiss: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val reduced = LocalReducedMotion.current
    var revealed by remember { mutableStateOf(false) }
    var inputReady by remember { mutableStateOf(false) }
    var okPressed by remember { mutableStateOf(false) }
    var pendingRelease by remember { mutableStateOf<Int?>(null) }
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Resolve once per entry and per child: a film selected in the parent center applies to the
    // next quiz entry, never half-way through this screen, and each member keeps their own
    // intro. Null means Aerial's default wallpaper, which is also the out-of-the-box state.
    val activeChild by FamilyHub.state.collectAsState()
    val introSource = remember(context, activeChild.activeUserId) {
        PolicyVideoLibrary.quizIntro(context)
    }

    fun reveal(byKey: Int?) {
        if (revealed || leaving) return
        revealed = true
        pendingRelease = byKey
        if (byKey != null) Sounds.focusMoved()
    }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { focus.requestFocus() }
        // A focus request can lose the race with the screen transition; one
        // quiet retry covers that without stealing focus later.
        delay(80)
        runCatching { focus.requestFocus() }
    }
    LaunchedEffect(Unit) {
        delay(ENTRY_INPUT_GUARD_MS)
        inputReady = true
    }
    LaunchedEffect(Unit) {
        // The card is the point of this screen, not a reward for watching the
        // film. Reveal it on the first frame after layout so entry never waits
        // for the video or for a timer that the startup jank can push back.
        // The player's end callback still runs, but reveal() ignores it once
        // the card is already visible.
        withFrameNanos { }
        reveal(null)
    }
    LaunchedEffect(reduced) {
        if (reduced) reveal(null)
    }
    // A key-up can be lost when the screen is backgrounded mid-press; a short
    // timer keeps that from locking the card out of navigation and OK.
    LaunchedEffect(pendingRelease) {
        val pending = pendingRelease ?: return@LaunchedEffect
        delay(PRESS_RELEASE_GUARD_MS)
        if (pendingRelease == pending) pendingRelease = null
    }

    val revealProgress by animateFloatAsState(
        targetValue = if (revealed) 1f else 0f,
        animationSpec = if (reduced) tween(0) else tween(240, easing = Motion.EaseOut),
        label = "quiz-start-reveal",
    )
    // The card pops in like a game panel: a fast spring with a visible
    // overshoot, while the alpha and rise stay on a tween so the text never
    // fades in and out again.
    val revealScale by animateFloatAsState(
        targetValue = if (revealed) 1f else 0.84f,
        animationSpec = if (reduced) tween(0) else spring(dampingRatio = 0.55f, stiffness = 480f),
        label = "quiz-start-pop",
    )

    Box(Modifier.fillMaxSize()) {
        QuizStartBackdrop(
            intro = introSource,
            fadeOut = busy || leaving,
            onIntroFinished = {
                scope.launch {
                    // Let the final frame land before the card covers part of it.
                    delay(INTRO_END_BEAT_MS)
                    reveal(null)
                }
            },
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                // PHONE-SEAM: the whole start face owns the tap-outside exit, so the blank
                // margins inside the sheet column (e.g. beside the QR) dismiss too. The card,
                // its panels and the code block consume their own taps.
                .then(
                    if (ProductTraits.isPhone) {
                        onDismiss?.let { Modifier.dismissOnTap(it) } ?: Modifier
                    } else {
                        Modifier
                    },
                )
                .focusRequester(focus)
                .focusable()
                .onPreviewKeyEvent { event ->
                    val code = event.nativeKeyEvent.keyCode
                    val down = event.type == KeyEventType.KeyDown
                    val up = event.type == KeyEventType.KeyUp
                    val repeat = event.nativeKeyEvent.repeatCount > 0
                    if (!isStartNavKey(code) && !event.isSelect()) {
                        return@onPreviewKeyEvent false
                    }

                    // Swallow the key-up that opened this page and the first
                    // moments of the transition, so neither can reveal or start.
                    if (!inputReady) return@onPreviewKeyEvent true

                    if (!revealed) {
                        // Only a direction key reveals the card. OK is
                        // swallowed here on purpose: a child mashing OK should
                        // not reveal the card and then start a round with the
                        // next press.
                        if (down && !repeat && isStartNavKey(code)) {
                            reveal(code)
                        } else if (up && pendingRelease == code) {
                            pendingRelease = null
                        }
                        return@onPreviewKeyEvent true
                    }

                    if (pendingRelease != null) {
                        // The press that revealed the card must be fully
                        // released before the card accepts navigation or OK.
                        if (up) pendingRelease = null
                        return@onPreviewKeyEvent true
                    }

                    if (busy || leaving) {
                        okPressed = false
                        return@onPreviewKeyEvent true
                    }

                    if (event.isSelect()) {
                        if (down && !repeat) {
                            okPressed = true
                        } else if (up) {
                            val pressed = okPressed
                            okPressed = false
                            if (pressed) {
                                Sounds.select()
                                onStart()
                            }
                        }
                        return@onPreviewKeyEvent true
                    }

                    if (down && !repeat) {
                        when (code) {
                            NativeKeyEvent.KEYCODE_DPAD_UP -> onStep?.invoke(-1)
                            NativeKeyEvent.KEYCODE_DPAD_DOWN -> onStep?.invoke(1)
                            // Left/right only reveal the card from the film;
                            // the level wheel stays a vertical up/down list.
                            else -> Unit
                        }
                    }
                    true
                },
        ) {
            // A light scrim separates the glass card from the moving film
            // without hiding the picture behind it. The tap-outside exit lives
            // on the start face itself; the card consumes its own taps.
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.12f * revealProgress)),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = revealProgress
                        translationY = (1f - revealProgress) * 30.dp.toPx()
                        scaleX = revealScale
                        scaleY = revealScale
                        transformOrigin = TransformOrigin(0.5f, 1f)
                    },
            ) {
                content()
            }
        }
    }
}

/**
 * The footer that replaces the old Start/Back buttons: the keys are physically
 * on the remote, so the card shows what they will do without adding a focusable
 * control that could steal the level wheel's keys. It is deliberately flat and
 * muted so it reads as a caption, not as another button row.
 */
@Composable
private fun QuizKeyHintRow(busy: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        QuizKeyHint(
            key = stringResource(R.string.policy_quiz_key_ok),
            action = stringResource(
                if (busy) R.string.policy_quiz_preparing else R.string.policy_quiz_start,
            ),
        )
        Spacer(Modifier.width(24.dp))
        QuizKeyHint(
            key = stringResource(R.string.policy_back),
            action = stringResource(R.string.policy_quiz_back_hint),
        )
    }
}

@Composable
private fun QuizKeyHint(key: String, action: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        BasicText(
            key,
            style = Type.Caption.copy(
                color = Palette.SecondaryLabel.copy(alpha = 0.9f),
                fontWeight = FontWeight.SemiBold,
            ),
        )
        Spacer(Modifier.width(6.dp))
        BasicText(
            action,
            style = Type.Caption.copy(color = Palette.SecondaryLabel.copy(alpha = 0.75f)),
        )
    }
}

/**
 * PHONE-SEAM: a rotated phone / tablet window is wide enough for the TV face geometry, so the
 * quiz start card and its QR corner follow the TV layout instead of the portrait sheet. The TV
 * build never calls this: its layouts are already the reference. The shared predicate lives in
 * `PhoneLayout.kt` so the quiz body file answers the same question the same way.
 */
@Composable
private fun isPhoneWide(): Boolean = phoneIsWide()

/**
 * PHONE-SEAM: a landscape window wide and tall enough for two legible panels gets the two-pane
 * start face: the round contract on the left with the QR below it, the level cards on the right. The
 * height floor is 300dp because a high-density phone (e.g. 530dpi, window insets included)
 * lands at ~315dp in landscape — above the old 340dp gate nothing triggered and the page fell
 * back to the single sheet, which overflows such a short window. The card slots and height
 * floor drop with it so the cards still fit in the remaining room.
 */
@Composable
private fun isPhoneTwoPane(): Boolean {
    if (!ProductTraits.isPhone) return false
    val (width, height) = phoneWindowSize()
    return width > height && width >= 700.dp && height >= 300.dp
}

/**
 * PHONE-SEAM: how many level cards the two-pane wheel shows at once. A short landscape window
 * (a rotated 530dpi phone lands near 315dp) drops to two, so each card grows from a sliver to
 * a thumb-sized row; a taller tablet keeps the TV face's three.
 */
@Composable
private fun phoneTwoPaneSlots(): Int {
    val (_, height) = phoneWindowSize()
    return if (height < 500.dp) 2 else 3
}

/**
 * PHONE-SEAM: how many level cards the portrait single sheet shows at once. Three 96dp cards
 * plus the rules table and the QR footer overflow a 360x800dp phone by about 30dp, which clips
 * the bottom of the QR behind the fold. Two slots keep the centred card and a half-card peek of
 * each neighbour, and the whole page (QR included) fits without scrolling. A tablet keeps the
 * TV face's three cards.
 */
@Composable
private fun phoneSheetSlots(): Int = if (phoneIsTablet()) 3 else 2

/**
 * PHONE-SEAM: the level cards' height on a phone two-pane start face. The wheel reserves
 * [slots] cards, so the cards take whatever height is left after the fixed rows of the right
 * panel: the window's outer padding, the panel padding, the close-button header row and the
 * card gaps. [sourceLine] adds the local bank's grade line, which the cloud face shows on
 * its left panel instead; [reserveStatus] adds the one status row, which only exists when
 * there is something to say — an idle face gives that room to the cards instead of leaving
 * the column shorter than the contract panel beside it. The floor keeps a card tappable on
 * a very short window; the ceiling keeps a tablet's cards from growing into posters.
 */
@Composable
private fun phoneTwoPaneCardHeight(
    sourceLine: Boolean,
    slots: Int,
    reserveStatus: Boolean,
): Dp {
    val (_, height) = phoneWindowSize()
    val short = height < 500.dp
    val gap = if (short) 8.dp else 10.dp
    val status = if (reserveStatus) 36.dp else 0.dp
    val fixed = if (short) {
        // outer 16 + 14, panel 10 + 10, header 40, header gap 4, status 36 when shown.
        30.dp + 20.dp + 40.dp + 4.dp + status +
            if (sourceLine) 20.dp else 0.dp
    } else {
        // outer 36 + 28, panel 18 + 18, header 40, header gap 4, status 36 when shown.
        64.dp + 36.dp + 40.dp + 4.dp + status +
            if (sourceLine) 20.dp else 0.dp
    }
    // A tall tablet window has room for TV-sized cards; the old 144dp ceiling left a bare
    // glass band under the wheel. A short or mid window keeps the thumb-sized cap.
    val ceiling = if (height >= 600.dp) 200.dp else 144.dp
    return ((height - fixed - gap * (slots - 1)) / slots).coerceIn(48.dp, ceiling)
}

/**
 * The kicker + title every start face opens with. Split out so the two-pane left panel and the
 * single sheet name the round the same way.
 */
@Composable
private fun QuizStartTitle(kicker: String, glyph: Glyph, showTitle: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        GlyphIcon(glyph, Palette.Label, 20.dp)
        Spacer(Modifier.width(10.dp))
        BasicText(
            kicker,
            style = Type.Caption.copy(color = Palette.SecondaryLabel),
        )
    }
    if (showTitle) {
        Spacer(Modifier.height(8.dp))
        BasicText(
            stringResource(R.string.policy_quiz_start_title),
            style = Type.LargeTitle,
        )
    }
}

/**
 * PHONE-SEAM: the approved landscape start face (owner 2026-12-08). The round's contract sits
 * in a compact smoked-glass panel on the left, with the QR standing alone in the corner below
 * it; the right panel holds only the level cards and fills the window height. There is no
 * separate start button: a card is dragged to switch, and the centred one starts the round on
 * a tap. The layout uses the vertical room the old bottom-end card left empty.
 */
@Composable
private fun BoxScope.QuizPhoneTwoPaneStart(
    left: @Composable ColumnScope.() -> Unit,
    right: @Composable ColumnScope.() -> Unit,
    qr: (@Composable () -> Unit)? = null,
) {
    val (width, height) = phoneWindowSize()
    val short = height < 500.dp
    val outerH = if (short) 16.dp else 36.dp
    val outerTop = if (short) 16.dp else 36.dp
    val outerBottom = if (short) 14.dp else 28.dp
    val gapMin = if (short) 16.dp else 32.dp
    // A wide tablet gives the contract column extra room so the enlarged rules keep their
    // label column; a mid-sized window keeps the compact 320dp pane.
    val leftWidth = if (width >= 1000.dp) 420.dp else 320.dp
    val maxRight = if (short) 440.dp else 560.dp
    val rightWidth = (width - outerH * 2 - gapMin - leftWidth)
        .coerceIn(300.dp, maxRight)
    val panelPadH = if (short) 14.dp else 20.dp
    val panelPadV = if (short) 10.dp else 18.dp
    val corner = if (short) 20.dp else 28.dp
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = outerH, end = outerH, top = outerTop, bottom = outerBottom),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        // The contract panel wraps its content (owner 2026-12-10): a full-height pane left a
        // long bare glass band under the rules, so the QR now stands alone in the corner
        // below the panel instead of stretching the glass down to it. The level panel still
        // fills the height so its wheel and its header share the same top edge.
        Column(
            modifier = Modifier
                .width(leftWidth)
                .fillMaxHeight(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .startFilmGlass(corner)
                    // Each panel owns its taps so the tap-outside exit only sees the
                    // film around the panels, never a press on them.
                    .consumeTaps()
                    .padding(horizontal = panelPadH, vertical = panelPadV),
                content = left,
            )
            if (qr != null) {
                Spacer(Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .padding(top = 12.dp, start = 4.dp)
                        .consumeTaps(),
                ) {
                    qr()
                }
            }
        }
        Column(
            modifier = Modifier
                .width(rightWidth)
                .fillMaxHeight()
                .startFilmGlass(corner)
                .consumeTaps()
                .padding(horizontal = panelPadH, vertical = panelPadV),
            content = right,
        )
    }
}

/**
 * PHONE-SEAM: the start card on a phone. The TV face pins a 460dp card to the bottom end and a
 * QR to the bottom start; on a 360dp sheet those overlap. The phone stacks a full-width card and
 * an optional footer in one scrolling column. A rotated phone or tablet has the TV's proportions,
 * so it keeps the TV geometry instead: the card stays a bottom-end half-screen card over the film,
 * the QR keeps its bottom-start corner, and only the touch affordances differ from the TV face.
 *
 * A face with a level wheel starts by tapping the selected level (the touch form of OK), so it
 * passes [showTouchStart] = false; a face without a wheel keeps the dedicated start button.
 * The TV branch is the original card, unchanged.
 */
@Composable
private fun BoxScope.QuizStartCard(
    busy: Boolean,
    onStart: () -> Unit,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    showTouchStart: Boolean = true,
    wideSheet: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!ProductTraits.isPhone) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 40.dp, bottom = 28.dp)
                .widthIn(max = 460.dp)
                .startFilmGlass(28.dp)
                .padding(horizontal = 28.dp, vertical = 24.dp),
        ) {
            content()
            Spacer(Modifier.height(14.dp))
            QuizKeyHintRow(busy = busy)
        }
        return
    }
    val (_, windowHeight) = phoneWindowSize()
    // PHONE-SEAM: a rotated phone or tablet gets the TV's half-screen card back. Only a narrow
    // portrait window has no room for the film and a side panel, so it keeps the full-width
    // sheet; landscape uses the same 460dp bottom-end card the TV face has always used. The
    // level faces pass [wideSheet] = false because their cards need the centred sheet's width.
    if (isPhoneWide() && wideSheet) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 40.dp, bottom = 28.dp)
                .widthIn(max = 460.dp)
                // Leave room for the card to breathe even when the window is shorter than
                // the TV's 540dp canvas; the content scrolls instead of clipping.
                .heightIn(max = windowHeight - 56.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Box(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .startFilmGlass(28.dp)
                        // The card owns its taps so the tap-outside exit only sees the
                        // film around it, never a press on the card.
                        .consumeTaps()
                        .padding(horizontal = 28.dp, vertical = 24.dp),
                ) {
                    content()
                    if (showTouchStart) {
                        Spacer(Modifier.height(16.dp))
                        QuizTouchStartButton(busy = busy, onStart = onStart)
                    }
                }
            }
        }
        // PHONE-SEAM: the rotated sheet mirrors the TV face exactly — the QR keeps its own
        // bottom-start corner (TV: start 36dp / bottom 28dp / 160dp wide) instead of stacking
        // under the card as it does on a portrait sheet.
        footer?.let {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 36.dp, bottom = 28.dp)
                    .width(160.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { it() }
        }
        return
    }
    Column(
        modifier = Modifier
            .align(Alignment.Center)
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .heightIn(max = phoneWindowSize().second - 16.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .startFilmGlass(24.dp)
                    // The card owns its taps so the scrim's tap-outside exit only sees
                    // the film around it, never a press on the card.
                    .consumeTaps()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
            ) {
                content()
                if (showTouchStart) {
                    Spacer(Modifier.height(16.dp))
                    QuizTouchStartButton(busy = busy, onStart = onStart)
                }
            }
        }
        footer?.let {
            Spacer(Modifier.height(10.dp))
            // The QR block inside consumes its own taps; the rest of this full-width row is
            // deliberately left empty so it reaches the scrim's tap-outside exit.
            Column(modifier = Modifier.fillMaxWidth()) { it() }
        }
        Spacer(Modifier.height(18.dp))
    }
}

/** The remote's OK key is gone on a phone; the start card carries its own button. */
@Composable
private fun QuizTouchStartButton(busy: Boolean, onStart: () -> Unit) {
    // PHONE-SEAM: a phone (portrait and landscape alike) hugs this primary action
    // to its label like every other phone button, instead of stretching a
    // two-character label across the whole card. TV keeps the full-width bar.
    val compact = ProductTraits.isPhone
    Pressable(
        onClick = onStart,
        enabled = !busy,
        focusedScale = 1f,
    ) { state ->
        Box(
            modifier = Modifier
                .then(if (compact) Modifier.widthIn(max = 260.dp) else Modifier.fillMaxWidth())
                .height(if (compact) 40.dp else 52.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    when {
                        busy -> Palette.Fill.copy(alpha = 0.6f)
                        state.pressed -> Palette.Green.copy(alpha = 0.82f)
                        else -> Palette.Green
                    },
                )
                .padding(horizontal = if (compact) 14.dp else 0.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                stringResource(
                    if (busy) R.string.policy_quiz_preparing else R.string.policy_quiz_start,
                ),
                style = (if (compact) Type.Callout else Type.Headline).copy(color = Palette.OnFocus),
            )
        }
    }
}

private fun isStartNavKey(code: Int): Boolean = when (code) {
    NativeKeyEvent.KEYCODE_DPAD_UP,
    NativeKeyEvent.KEYCODE_DPAD_DOWN,
    NativeKeyEvent.KEYCODE_DPAD_LEFT,
    NativeKeyEvent.KEYCODE_DPAD_RIGHT -> true
    else -> false
}

private const val ENTRY_INPUT_GUARD_MS = 350L
private const val PRESS_RELEASE_GUARD_MS = 700L
private const val INTRO_END_BEAT_MS = 200L

/**
 * Unbound start face. The child sees the same round summary as the cloud start and the parent
 * keeps a small QR to add more questions between rounds. An empty or short bank stays on this
 * face too: the level list (or the missing-level hint) and the QR are already here, so there is
 * no separate scan screen and the availability check runs only on the child's start press.
 */
@Composable
private fun QuizBankStartScreen(
    state: QuizRuntime.UiState,
    onClose: () -> Unit,
) {
    val config = state.defaultChallengeConfig
    val levels = state.answerLevels
    // Default to the first level that can fill a round, so the child does not
    // land on a short level after the parent reorders the list.
    val fallbackIndex = remember(levels, config.pullCount) {
        levels.indexOfFirst { it.available >= config.pullCount }.coerceAtLeast(0)
    }
    var selectedLevelId by remember { mutableStateOf<String?>(null) }
    val matchedIndex = levels.indexOfFirst { it.id == selectedLevelId }
    val selectedIndex = if (matchedIndex >= 0) matchedIndex else fallbackIndex
    val selected = levels.getOrNull(selectedIndex)
    // The contract is always the configured round size; a short level must not
    // silently turn it into a smaller round. Wrong review follows the same rule:
    // it may only start when enough mistakes remain to fill the full round.
    val roundCount = config.pullCount
    var busy by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var shortShakeTick by remember { mutableIntStateOf(0) }
    val shortShake = remember { Animatable(0f) }
    val reduced = LocalReducedMotion.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(shortShakeTick) {
        if (shortShakeTick == 0) return@LaunchedEffect
        shortShake.snapTo(0f)
        if (reduced) return@LaunchedEffect
        // A single damped nudge, matching the lock screen's error shake. It
        // only moves the short-level warning, never the whole start card.
        shortShake.animateTo(
            0f,
            animationSpec = keyframes {
                durationMillis = 340
                -12f at 40
                12f at 80
                -8f at 130
                8f at 180
                -4f at 240
                0f at 300
            },
        )
    }
    LaunchedEffect(selectedIndex) {
        shortShake.snapTo(0f)
    }

    LaunchedEffect(Unit) {
        while (isActive) {
            delay(3_000)
            withContext(Dispatchers.IO) { QuizRuntime.refresh() }
        }
    }

    fun choose(delta: Int) {
        // Read the current selection from state, not the value captured at the
        // last recomposition: two quick presses can arrive between frames.
        val current = levels.indexOfFirst { it.id == selectedLevelId }
            .takeIf { it >= 0 } ?: fallbackIndex
        val next = current + delta
        if (next !in levels.indices) return
        selectedLevelId = levels[next].id
        error = null
    }

    fun begin() {
        if (busy || leaving) return
        if (selected != null && selected.available < config.pullCount) {
            // Keep the dialog open and point at the reason instead of starting
            // a round that is shorter than the parent configured.
            error = null
            shortShakeTick += 1
            return
        }
        busy = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                QuizChallenge.start(levelId = selected?.id)
            }
            busy = false
            if (result is QuizChallenge.BeginResult.Rejected) {
                error = result.code
                withContext(Dispatchers.IO) { QuizRuntime.refresh() }
            }
            // The start cue is emitted by QuizRoundScreen once the intro film
            // is gone; never layer TTS over the MP4's own soundtrack.
        }
    }

    fun close() {
        if (leaving) return
        leaving = true
        scope.launch {
            delay(220)
            onClose()
        }
    }

    // The parent screen only needs BACK when a round is running; on this face
    // the fade-out belongs to the local close path.
    BackHandler { close() }

    // PHONE-SEAM: the local source line folds the grade in so the parent can check what the
    // question bank will actually use; it moves under the phone cards instead of below the wheel.
    val selectedGrade = gradeLabel(selected?.grade)
    val sourceLine = if (levels.isEmpty()) {
        null
    } else {
        when {
            selected?.wrongReview == true -> stringResource(
                R.string.policy_quiz_wrong_stock,
                selected?.available ?: 0,
            )
            selectedGrade != null -> stringResource(
                R.string.policy_quiz_bank_stock_grade,
                selectedGrade,
                selected?.available ?: 0,
            )
            else -> stringResource(
                R.string.policy_quiz_bank_stock,
                selected?.available ?: 0,
            )
        }
    }
    val shortNotice = selected?.takeIf { it.available < config.pullCount }?.let {
        stringResource(
            R.string.policy_quiz_level_short,
            it.available,
            config.pullCount,
        )
    }
    // One status line under the cards, most actionable first: a rejected start points at the
    // reason, a short level points at the missing stock, and an empty bank points at the QR.
    val phoneStatus = error?.let {
        stringResource(R.string.policy_quiz_start_rejected, rejectText(it))
    } ?: shortNotice ?: if (levels.isEmpty()) {
        stringResource(R.string.policy_quiz_level_empty_hint)
    } else {
        null
    }
    val twoPane = ProductTraits.isPhone && isPhoneTwoPane()
    val (_, phoneHeight) = phoneWindowSize()
    val cardSlots = phoneTwoPaneSlots()
    val cardHeight = when {
        twoPane -> phoneTwoPaneCardHeight(
            sourceLine = sourceLine != null,
            slots = cardSlots,
            reserveStatus = phoneStatus != null,
        )
        phoneIsTablet() -> 112.dp
        else -> 96.dp
    }
    // PHONE-SEAM: only the single sheet stacks the QR under the card; the two-pane face pins
    // it to the bottom-start corner outside its compact contract panel. TV keeps its own
    // bottom-start corner below. The code and the caption follow the same router as the
    // Control Center hint, so a bound cloud TV never shows the LAN parent page that is
    // read-only there.
    val qrTarget = rememberQuizQrTarget()
    val phoneQrFooter: (@Composable ColumnScope.() -> Unit)? =
        if (ProductTraits.isPhone && qrTarget != ParentQrTarget.HIDDEN) {
            {
                // The caption sits under the code, so the rest of the footer row stays empty:
                // that blank is part of the scrim's tap-outside exit, and only the code block
                // consumes its own taps.
                Column(
                    modifier = Modifier
                        .widthIn(max = 220.dp)
                        .consumeTaps(),
                ) {
                    QuizQrPlate(target = qrTarget, size = 84.dp)
                    Spacer(Modifier.height(6.dp))
                    BasicText(
                        quizQrCaption(qrTarget),
                        style = Type.Caption.copy(color = Palette.SecondaryLabel),
                    )
                }
            }
        } else {
            null
        }

    QuizStartShell(
        busy = busy,
        leaving = leaving,
        onStart = ::begin,
        onStep = ::choose,
        onDismiss = ::close,
    ) {
        if (twoPane) {
            QuizPhoneTwoPaneStart(
                left = {
                    QuizStartTitle(
                        kicker = stringResource(R.string.policy_quiz_challenge_kicker),
                        glyph = Glyph.Shield,
                        showTitle = phoneHeight >= 400.dp,
                    )
                    Spacer(Modifier.height(10.dp))
                    // v5 local rounds show the exact difficulty table before the first
                    // question, including the child-visible penalties and unlock gate.
                    QuizScoringRules(config = config, roundCount = roundCount)
                },
                // The code stands alone in the bottom-start corner, outside the contract
                // panel, so the panel wraps its rules instead of stretching to the floor.
                qr = if (qrTarget != ParentQrTarget.HIDDEN) {
                    {
                        val qrSize = when {
                            phoneHeight < 380.dp -> 84.dp
                            phoneHeight < 500.dp -> 96.dp
                            else -> 140.dp
                        }
                        Column(
                            modifier = Modifier.width(160.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            QuizQrPlate(target = qrTarget, size = qrSize)
                            Spacer(Modifier.height(8.dp))
                            BasicText(
                                quizQrCaption(qrTarget),
                                style = Type.Caption.copy(
                                    color = Palette.SecondaryLabel,
                                    textAlign = TextAlign.Center,
                                ),
                                modifier = Modifier.widthIn(max = 150.dp),
                            )
                        }
                    }
                } else {
                    null
                },
                right = {
                    QuizLevelCards(
                        levels = levels,
                        selectedIndex = selectedIndex,
                        onSelect = { index ->
                            selectedLevelId = levels[index].id
                            error = null
                        },
                        onStart = if (!busy) ::begin else null,
                        busy = busy,
                        cardHeight = cardHeight,
                        gap = if (phoneHeight < 500.dp) 8.dp else 10.dp,
                        visibleSlots = cardSlots,
                        requiredCount = { config.pullCount },
                        shortBlocks = true,
                        sourceLine = sourceLine,
                        status = phoneStatus,
                        statusColor = Palette.Orange,
                        statusOffsetPx = shortShake.value,
                        // The centred card already says "tap to start"; the right panel keeps
                        // only the cards and their status so all three fill the height.
                        showHint = false,
                    )
                },
            )
        } else {
            QuizStartCard(
                busy = busy,
                onStart = ::begin,
                footer = phoneQrFooter,
                // The level cards own the start tap on a phone; TV ignores this.
                showTouchStart = false,
                // The level faces need the centred sheet on every phone window.
                wideSheet = false,
            ) {
                QuizStartTitle(
                    kicker = stringResource(R.string.policy_quiz_challenge_kicker),
                    glyph = Glyph.Shield,
                )
                Spacer(Modifier.height(10.dp))
                // v5 local rounds show the exact difficulty table before the first
                // question, including the child-visible penalties and unlock gate.
                QuizScoringRules(config = config, roundCount = roundCount)
                Spacer(Modifier.height(10.dp))
                if (ProductTraits.isPhone) {
                    QuizLevelCards(
                        levels = levels,
                        selectedIndex = selectedIndex,
                        onSelect = { index ->
                            selectedLevelId = levels[index].id
                            error = null
                        },
                        // Tapping the centred card is the touch form of OK; busy removes
                        // the tap so a second tap cannot start twice.
                        onStart = if (!busy) ::begin else null,
                        busy = busy,
                        cardHeight = cardHeight,
                        // Two slots keep the QR footer above the fold on a portrait phone.
                        visibleSlots = phoneSheetSlots(),
                        requiredCount = { config.pullCount },
                        shortBlocks = true,
                        sourceLine = sourceLine,
                        status = phoneStatus,
                        statusColor = Palette.Orange,
                        statusOffsetPx = shortShake.value,
                    )
                } else {
                    QuizLevelWheel(
                        levels = levels,
                        selectedIndex = selectedIndex,
                        onSelect = null,
                        onStart = null,
                        busy = busy,
                    )
                    if (levels.isEmpty()) {
                        // The wheel already says no level is set; the parent's next step is
                        // scanning the QR below, so the hint sits directly under the level box.
                        Spacer(Modifier.height(4.dp))
                        BasicText(
                            stringResource(R.string.policy_quiz_level_empty_hint),
                            style = Type.Caption.copy(color = Palette.Orange),
                            modifier = Modifier.widthIn(max = 404.dp),
                        )
                    } else {
                        Spacer(Modifier.height(8.dp))
                        // 本地题库的来源行追加年级，家长在 Web 成员设置里改年级后可在此核对。
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            GlyphIcon(Glyph.Home, Palette.SecondaryLabel, 15.dp)
                            Spacer(Modifier.width(7.dp))
                            BasicText(
                                sourceLine.orEmpty(),
                                style = Type.Caption.copy(color = Palette.SecondaryLabel),
                            )
                        }
                    }
                    shortNotice?.let {
                        Spacer(Modifier.height(4.dp))
                        BasicText(
                            it,
                            style = Type.Caption.copy(color = Palette.Orange),
                            modifier = Modifier
                                .widthIn(max = 404.dp)
                                .offset { IntOffset(shortShake.value.roundToInt(), 0) },
                        )
                    }
                    error?.let {
                        Spacer(Modifier.height(8.dp))
                        BasicText(
                            stringResource(R.string.policy_quiz_start_rejected, rejectText(it)),
                            style = Type.Caption.copy(color = Palette.Orange),
                            modifier = Modifier.widthIn(max = 404.dp),
                        )
                    }
                }
            }

            if (!ProductTraits.isPhone && qrTarget != ParentQrTarget.HIDDEN) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 36.dp, bottom = 28.dp)
                        .width(160.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    QuizQrPlate(target = qrTarget, size = 124.dp)
                    Spacer(Modifier.height(10.dp))
                    BasicText(
                        quizQrCaption(qrTarget),
                        style = Type.Caption.copy(
                            color = Palette.SecondaryLabel,
                            textAlign = TextAlign.Center,
                        ),
                        modifier = Modifier.widthIn(max = 150.dp),
                    )
                }
            }
        }
    }
}

/**
 * Unbound blocked/paused face: the local bank itself is unreadable or every level is paused, so
 * the large QR and the refresh action are the only useful controls. A merely empty or short bank
 * stays on the start face with its inline hint instead of opening this screen, and it keeps
 * refreshing there.
 */
@Composable
private fun QuizBankEmptyScreen(
    state: QuizRuntime.UiState,
    onClose: () -> Unit,
) {
    var attempt by remember { mutableIntStateOf(0) }
    val qr = rememberQuizQr(scale = 12, attempt = attempt)
    val scope = rememberCoroutineScope()
    val refreshFocus = remember { FocusRequester() }
    val backFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        while (isActive) {
            delay(2_500)
            withContext(Dispatchers.IO) { QuizRuntime.refresh() }
        }
    }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { refreshFocus.requestFocus() }
    }

    fun refresh() {
        scope.launch {
            withContext(Dispatchers.IO) { QuizRuntime.refresh() }
            if (qr.bitmap == null) attempt++
        }
    }

    // PHONE-SEAM: the 860dp two-column sheet stacks into one scrolling card on a phone.
    if (ProductTraits.isPhone) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .heightIn(max = phoneWindowSize().second - 24.dp)
                .verticalScroll(rememberScrollState())
                .liquidGlass(24.dp)
                .padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            QuizQrCard(qr = qr, size = 200.dp)
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(Glyph.Shield, Palette.Label, 22.dp)
                Spacer(Modifier.width(10.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_kicker),
                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                )
            }
            Spacer(Modifier.height(10.dp))
            BasicText(
                stringResource(
                    when (state.bankState) {
                        "blocked" -> R.string.policy_quiz_bank_blocked_title
                        "paused" -> R.string.policy_quiz_bank_paused_title
                        else -> R.string.policy_quiz_bank_empty_title
                    },
                ),
                style = Type.LargeTitle,
            )
            Spacer(Modifier.height(8.dp))
            BasicText(
                stringResource(
                    when (state.bankState) {
                        "blocked" -> R.string.policy_quiz_bank_blocked_body
                        "paused" -> R.string.policy_quiz_bank_paused_body
                        else -> R.string.policy_quiz_bank_empty_body
                    },
                ),
                style = Type.Body.copy(color = Palette.SecondaryLabel),
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LockButton(
                    label = stringResource(R.string.policy_quiz_bank_refresh),
                    onClick = ::refresh,
                    width = 150.dp,
                    focusRequester = refreshFocus,
                    primary = true,
                    onKey = linearDpadFocus(next = backFocus),
                )
                LockButton(
                    label = stringResource(R.string.policy_back),
                    onClick = onClose,
                    width = 130.dp,
                    focusRequester = backFocus,
                    onKey = linearDpadFocus(previous = refreshFocus),
                )
            }
        }
        return
    }

    Row(
        modifier = Modifier
            .widthIn(max = 860.dp)
            .liquidGlass(28.dp)
            .padding(horizontal = 44.dp, vertical = 30.dp),
        horizontalArrangement = Arrangement.spacedBy(36.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        QuizQrCard(qr = qr, size = 300.dp)

        Column(modifier = Modifier.width(420.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(Glyph.Shield, Palette.Label, 22.dp)
                Spacer(Modifier.width(10.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_kicker),
                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                )
            }
            Spacer(Modifier.height(10.dp))
            BasicText(
                stringResource(
                    when (state.bankState) {
                        "blocked" -> R.string.policy_quiz_bank_blocked_title
                        "paused" -> R.string.policy_quiz_bank_paused_title
                        else -> R.string.policy_quiz_bank_empty_title
                    },
                ),
                style = Type.LargeTitle,
            )
            Spacer(Modifier.height(8.dp))
            BasicText(
                stringResource(
                    when (state.bankState) {
                        "blocked" -> R.string.policy_quiz_bank_blocked_body
                        "paused" -> R.string.policy_quiz_bank_paused_body
                        else -> R.string.policy_quiz_bank_empty_body
                    },
                ),
                style = Type.Body.copy(color = Palette.SecondaryLabel),
                modifier = Modifier.widthIn(max = 410.dp),
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LockButton(
                    label = stringResource(R.string.policy_quiz_bank_refresh),
                    onClick = ::refresh,
                    width = 180.dp,
                    focusRequester = refreshFocus,
                    primary = true,
                    onKey = linearDpadFocus(next = backFocus),
                )
                LockButton(
                    label = stringResource(R.string.policy_back),
                    onClick = onClose,
                    width = 160.dp,
                    focusRequester = backFocus,
                    onKey = linearDpadFocus(previous = refreshFocus),
                )
            }
        }
    }
}

/**
 * Bound-TV start face. The active QCD owns the rules and the level list, so the
 * child picks a level here and only then fetches a round. There is no QR and no
 * local fallback: a missing document, an unfinished checkin or an empty level
 * list is an explicit notice with a refresh, never a server detail.
 */
@Composable
private fun QuizCloudSetupScreen(
    state: QuizRuntime.UiState,
    onClose: () -> Unit,
) {
    val config = state.defaultChallengeConfig
    val levels = state.answerLevels
    // TV cannot record read-aloud answers, so QB withholds every level that contains
    // that category. Show the reason above the level wheel; the exact count is only
    // known when the QB service reports it (null = older service, generic copy).
    // An empty wheel already has its own empty-state line; the all-filtered case is
    // handled by QuizEntryGate before this screen.
    val excludedLevelCount = state.cloudExcludedLevelCount
    val readAloudNotice = when {
        // The adult fun bank has no read-aloud levels at all; the note would be noise.
        ProductTraits.isPhone || state.cloudAdultQuiz || levels.isEmpty() -> null
        excludedLevelCount == null ->
            stringResource(R.string.policy_quiz_read_aloud_notice_unknown)
        excludedLevelCount > 0 ->
            stringResource(R.string.policy_quiz_read_aloud_notice, excludedLevelCount)
        else -> null
    }
    // Same gate and precedence as the unlock-choice row, so the reason shown on the card and
    // the reason shown here can never disagree.
    val notice = quizCloudEntryBlockMessage(state)
    if (notice != null) {
        QuizCloudNoticeScreen(notice = notice, onClose = onClose)
        return
    }

    // Default to the first level that can fill its own round, so a reordered
    // list does not land the child on a short level.
    val fallbackIndex = remember(levels, config.pullCount) {
        levels.indexOfFirst {
            it.available >= (it.questionCount ?: config.pullCount)
        }.coerceAtLeast(0)
    }
    var selectedLevelId by remember { mutableStateOf<String?>(null) }
    val matchedIndex = levels.indexOfFirst { it.id == selectedLevelId }
    val selectedIndex = if (matchedIndex >= 0) matchedIndex else fallbackIndex
    val selected = levels.getOrNull(selectedIndex)
    val roundCount = selected?.questionCount ?: config.pullCount
    var busy by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var rejectCode by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // The document sync is event-driven; this only reads the stored copy so a
    // parent edit that just landed becomes visible without leaving the page.
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(5_000)
            withContext(Dispatchers.IO) { QuizRuntime.refresh() }
        }
    }

    fun choose(delta: Int) {
        val current = levels.indexOfFirst { it.id == selectedLevelId }
            .takeIf { it >= 0 } ?: fallbackIndex
        val next = current + delta
        if (next !in levels.indices) return
        selectedLevelId = levels[next].id
        error = null
        rejectCode = null
    }

    fun begin() {
        if (busy || leaving) return
        val target = selected ?: return
        busy = true
        error = null
        rejectCode = null
        scope.launch {
            val outcome = CloudQuizPreparer.prepare(target.id)
            when (outcome) {
                CloudQuizPreparer.Outcome.Ready -> {
                    // This face already shows the level, payout and question
                    // source, so start the round in one press. Waiting for the
                    // child to confirm a second start face made cloud feel like
                    // it had asked for the level twice. Local mode keeps its
                    // own ready face and never reaches this branch.
                    val result = withContext(Dispatchers.Default) {
                        QuizChallenge.start()
                    }
                    if (result is QuizChallenge.BeginResult.Rejected) {
                        rejectCode = result.code
                        withContext(Dispatchers.IO) { QuizRuntime.refresh() }
                    }
                }
                is CloudQuizPreparer.Outcome.Unavailable -> {
                    error = outcome.message
                    withContext(Dispatchers.IO) { QuizRuntime.refresh() }
                }
            }
            busy = false
        }
    }

    fun close() {
        if (leaving) return
        leaving = true
        scope.launch {
            delay(220)
            onClose()
        }
    }

    BackHandler { close() }

    // A cloud level draws its own round, so a shorter level is not blocked; the note only
    // explains why the round is smaller. A rejection is the only orange status here.
    val shortNote = selected?.takeIf { it.available < roundCount }?.let {
        stringResource(R.string.policy_quiz_cloud_level_short, it.available)
    }
    val rejection = error ?: rejectCode?.let { rejectText(it) }
    val cloudStatus = rejection?.let {
        stringResource(R.string.policy_quiz_start_rejected, it)
    } ?: shortNote
    val statusColor = if (rejection != null) Palette.Orange else Palette.SecondaryLabel
    val twoPane = ProductTraits.isPhone && isPhoneTwoPane()
    val (_, phoneHeight) = phoneWindowSize()
    val cardSlots = phoneTwoPaneSlots()
    val cardHeight = when {
        twoPane -> phoneTwoPaneCardHeight(
            sourceLine = false,
            slots = cardSlots,
            reserveStatus = cloudStatus != null,
        )
        phoneIsTablet() -> 112.dp
        else -> 96.dp
    }
    // The QR follows the same router as the Control Center hint (owner 2026-12-09 quiz QR
    // unification): a bound cloud TV advertises the mini program, never the LAN parent page,
    // which is read-only while bound. Only the local branch starts PhoneServer.
    val qrTarget = rememberQuizQrTarget()
    // PHONE-SEAM: a portrait phone keeps the single sheet, and the QR the bank face stacks
    // under its card stays under this card too, routed the same way. The caption sits under
    // the code so the rest of the footer row is a blank tap-outside exit.
    val phoneQrFooter: (@Composable ColumnScope.() -> Unit)? =
        if (ProductTraits.isPhone && qrTarget != ParentQrTarget.HIDDEN) {
            {
                Column(
                    modifier = Modifier
                        .widthIn(max = 220.dp)
                        .consumeTaps(),
                ) {
                    QuizQrPlate(target = qrTarget, size = 84.dp)
                    Spacer(Modifier.height(6.dp))
                    BasicText(
                        quizQrCaption(qrTarget),
                        style = Type.Caption.copy(color = Palette.SecondaryLabel),
                    )
                }
            }
        } else {
            null
        }
    val kicker = stringResource(
        if (state.cloudAdultQuiz) {
            R.string.policy_quiz_adult_kicker
        } else {
            R.string.policy_quiz_cloud_kicker
        },
    )

    val rules: @Composable () -> Unit = {
        if (state.cloudAdultQuiz) {
            // 成人趣味题库没有按孩子的奖励档案：只说明题数与结算方式，
            // 不展示按月镜像推导的分钟表（那会把成人轮次说成孩子的奖励规则）。
            QuizAdultRules(roundCount = roundCount)
        } else {
            // The cloud payout is exact seconds, so the table uses the frozen
            // day profile instead of the minute mirrors kept for legacy paths.
            QuizScoringRules(
                config = config,
                roundCount = roundCount,
                profile = state.cloudRewardProfile,
            )
        }
    }

    QuizStartShell(
        busy = busy,
        leaving = leaving,
        onStart = ::begin,
        onStep = ::choose,
        onDismiss = ::close,
    ) {
        if (twoPane) {
            QuizPhoneTwoPaneStart(
                left = {
                    QuizStartTitle(
                        kicker = kicker,
                        glyph = Glyph.Cloud,
                        showTitle = phoneHeight >= 400.dp,
                    )
                    Spacer(Modifier.height(10.dp))
                    rules()
                },
                // Same standalone corner block as the bank two-pane: the code sits outside
                // the contract panel, which stays compact around its rules.
                qr = if (qrTarget != ParentQrTarget.HIDDEN) {
                    {
                        val qrSize = when {
                            phoneHeight < 380.dp -> 84.dp
                            phoneHeight < 500.dp -> 96.dp
                            else -> 140.dp
                        }
                        Column(
                            modifier = Modifier.width(160.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            QuizQrPlate(target = qrTarget, size = qrSize)
                            Spacer(Modifier.height(8.dp))
                            BasicText(
                                quizQrCaption(qrTarget),
                                style = Type.Caption.copy(
                                    color = Palette.SecondaryLabel,
                                    textAlign = TextAlign.Center,
                                ),
                                modifier = Modifier.widthIn(max = 150.dp),
                            )
                        }
                    }
                } else {
                    null
                },
                right = {
                    QuizLevelCards(
                        levels = levels,
                        selectedIndex = selectedIndex,
                        onSelect = { index ->
                            selectedLevelId = levels[index].id
                            error = null
                            rejectCode = null
                        },
                        onStart = if (!busy) ::begin else null,
                        busy = busy,
                        cardHeight = cardHeight,
                        gap = if (phoneHeight < 500.dp) 8.dp else 10.dp,
                        visibleSlots = cardSlots,
                        requiredCount = { it.questionCount ?: config.pullCount },
                        shortBlocks = false,
                        status = cloudStatus,
                        statusColor = statusColor,
                        // The centred card already says "tap to start"; the right panel keeps
                        // only the cards and their status so all three fill the height.
                        showHint = false,
                    )
                },
            )
        } else {
            QuizStartCard(
                busy = busy,
                onStart = ::begin,
                // A portrait phone stacks the routed QR under the card, same as the bank face.
                footer = phoneQrFooter,
                // The level cards own the start tap on a phone; TV ignores this.
                showTouchStart = false,
                // The level faces need the centred sheet on every phone window.
                wideSheet = false,
            ) {
                QuizStartTitle(kicker = kicker, glyph = Glyph.Cloud)
                Spacer(Modifier.height(10.dp))
                rules()
                Spacer(Modifier.height(10.dp))
                if (ProductTraits.isPhone) {
                    QuizLevelCards(
                        levels = levels,
                        selectedIndex = selectedIndex,
                        onSelect = { index ->
                            selectedLevelId = levels[index].id
                            error = null
                            rejectCode = null
                        },
                        // Tapping the centred card is the touch form of OK.
                        onStart = if (!busy) ::begin else null,
                        busy = busy,
                        cardHeight = cardHeight,
                        // Two slots keep the QR footer above the fold on a portrait phone.
                        visibleSlots = phoneSheetSlots(),
                        requiredCount = { it.questionCount ?: config.pullCount },
                        shortBlocks = false,
                        status = cloudStatus,
                        statusColor = statusColor,
                    )
                } else {
                    QuizLevelWheel(
                        levels = levels,
                        selectedIndex = selectedIndex,
                        onSelect = null,
                        onStart = null,
                        busy = busy,
                        notice = readAloudNotice,
                    )
                    shortNote?.let {
                        Spacer(Modifier.height(4.dp))
                        BasicText(
                            it,
                            style = Type.Caption.copy(color = Palette.SecondaryLabel),
                            modifier = Modifier.widthIn(max = 404.dp),
                        )
                    }
                    rejection?.let {
                        Spacer(Modifier.height(8.dp))
                        BasicText(
                            stringResource(R.string.policy_quiz_start_rejected, it),
                            style = Type.Caption.copy(color = Palette.Orange),
                            modifier = Modifier.widthIn(max = 404.dp),
                        )
                    }
                }
            }
            // A bound TV keeps the same bottom-start corner the bank face shows (owner
            // 2026-12-09 quiz QR unification), now carrying the mini program code instead
            // of no code at all.
            if (!ProductTraits.isPhone && qrTarget != ParentQrTarget.HIDDEN) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 36.dp, bottom = 28.dp)
                        .width(160.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    QuizQrPlate(target = qrTarget, size = 124.dp)
                    Spacer(Modifier.height(10.dp))
                    BasicText(
                        quizQrCaption(qrTarget),
                        style = Type.Caption.copy(
                            color = Palette.SecondaryLabel,
                            textAlign = TextAlign.Center,
                        ),
                        modifier = Modifier.widthIn(max = 150.dp),
                    )
                }
            }
        }
    }
}

/**
 * Blocking notice for a bound TV. The only in-page action is a forced sync; the
 * copy comes from the plan or the question bank and never names a server error.
 */
@Composable
private fun QuizCloudNoticeScreen(notice: String, onClose: () -> Unit) {
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val refreshFocus = remember { FocusRequester() }
    val backFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { refreshFocus.requestFocus() }
    }

    fun refresh() {
        if (busy) return
        busy = true
        scope.launch {
            withContext(Dispatchers.IO) {
                QuizConfigDocumentSync.syncNow()
                QuizRuntime.refresh()
            }
            busy = false
        }
    }

    // PHONE-SEAM: the 900dp two-column sheet stacks into one scrolling card on a phone.
    if (ProductTraits.isPhone) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .heightIn(max = phoneWindowSize().second - 24.dp)
                .verticalScroll(rememberScrollState())
                .liquidGlass(24.dp)
                .padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            GlyphIcon(Glyph.Cloud, Palette.Label, 72.dp)
            Spacer(Modifier.height(14.dp))
            BasicText(
                stringResource(R.string.policy_quiz_cloud_kicker),
                style = Type.Caption.copy(color = Palette.SecondaryLabel),
            )
            Spacer(Modifier.height(10.dp))
            BasicText(
                stringResource(R.string.policy_quiz_cloud_unavailable_title),
                style = Type.LargeTitle,
            )
            Spacer(Modifier.height(8.dp))
            BasicText(
                notice,
                style = Type.Body.copy(color = Palette.SecondaryLabel),
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LockButton(
                    label = stringResource(R.string.policy_quiz_cloud_retry),
                    onClick = ::refresh,
                    width = 150.dp,
                    focusRequester = refreshFocus,
                    primary = true,
                    enabled = !busy,
                    onKey = linearDpadFocus(next = backFocus),
                )
                LockButton(
                    label = stringResource(R.string.policy_back),
                    onClick = onClose,
                    width = 130.dp,
                    focusRequester = backFocus,
                    onKey = linearDpadFocus(previous = refreshFocus),
                )
            }
        }
        return
    }

    Row(
        modifier = Modifier
            .widthIn(max = 900.dp)
            .liquidGlass(28.dp)
            .padding(horizontal = 40.dp, vertical = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(36.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(148.dp),
            contentAlignment = Alignment.Center,
        ) {
            GlyphIcon(Glyph.Cloud, Palette.Label, 96.dp)
        }
        Column(modifier = Modifier.width(470.dp)) {
            BasicText(
                stringResource(R.string.policy_quiz_cloud_kicker),
                style = Type.Caption.copy(color = Palette.SecondaryLabel),
            )
            Spacer(Modifier.height(10.dp))
            BasicText(
                stringResource(R.string.policy_quiz_cloud_unavailable_title),
                style = Type.LargeTitle,
            )
            Spacer(Modifier.height(8.dp))
            BasicText(
                notice,
                style = Type.Body.copy(color = Palette.SecondaryLabel),
                modifier = Modifier.widthIn(max = 450.dp),
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LockButton(
                    label = stringResource(R.string.policy_quiz_cloud_retry),
                    onClick = ::refresh,
                    width = 180.dp,
                    focusRequester = refreshFocus,
                    primary = true,
                    enabled = !busy,
                    onKey = linearDpadFocus(next = backFocus),
                )
                LockButton(
                    label = stringResource(R.string.policy_back),
                    onClick = onClose,
                    width = 160.dp,
                    focusRequester = backFocus,
                    onKey = linearDpadFocus(previous = refreshFocus),
                )
            }
        }
    }
}

@Composable
private fun QuizReadyScreen(
    session: QuizSession,
    questionCount: Int,
    answerScope: QuizAnswerScope?,
    onClose: () -> Unit,
) {
    var busy by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun begin() {
        if (busy || leaving) return
        busy = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.Default) { QuizChallenge.start() }
            busy = false
            if (result is QuizChallenge.BeginResult.Rejected) {
                error = result.code
            }
            // The start cue is emitted by QuizRoundScreen once the intro film
            // is gone; never layer TTS over the MP4's own soundtrack.
        }
    }

    fun close() {
        if (leaving) return
        leaving = true
        scope.launch {
            delay(220)
            onClose()
        }
    }

    BackHandler { close() }

    QuizStartShell(
        busy = busy,
        leaving = leaving,
        onStart = ::begin,
        onStep = null,
        onDismiss = ::close,
    ) {
        QuizStartCard(busy = busy, onStart = ::begin) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(Glyph.Shield, Palette.Label, 20.dp)
                Spacer(Modifier.width(10.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_challenge_kicker),
                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                )
            }
            Spacer(Modifier.height(8.dp))
            BasicText(
                stringResource(R.string.policy_quiz_start_title),
                style = Type.LargeTitle,
            )
            Spacer(Modifier.height(10.dp))
            // A frozen v6 profile is exact seconds and wins over the minute
            // mirrors. A legacy hosted round keeps its single-rate body copy.
            when {
                session.rewardProfile != null -> QuizScoringRules(
                    config = session.config,
                    roundCount = questionCount,
                    profile = session.rewardProfile,
                )
                session.originSchemaVersion >= 5 ->
                    QuizScoringRules(config = session.config, roundCount = questionCount)
                else -> BasicText(
                    stringResource(
                        R.string.policy_quiz_start_body,
                        questionCount,
                        session.config.minCorrectCount,
                        session.config.minutesPerQuestion,
                    ),
                    style = Type.Body.copy(color = Palette.SecondaryLabel),
                    modifier = Modifier.widthIn(max = 404.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
            QuizScopeCard(scope = answerScope)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(Glyph.Cloud, Palette.SecondaryLabel, 15.dp)
                Spacer(Modifier.width(7.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_source_cloud),
                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                )
            }
            error?.let {
                Spacer(Modifier.height(8.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_start_rejected, rejectText(it)),
                    style = Type.Caption.copy(color = Palette.Orange),
                    modifier = Modifier.widthIn(max = 404.dp),
                )
            }
        }
    }
}

/**
 * 成人趣味题库的开始卡片：没有按孩子的奖励档案，只说明题数与结算方式。
 * 分钟奖励表由本地兼容镜像推导，对成人轮次不成立，不能展示。
 */
@Composable
private fun QuizAdultRules(
    roundCount: Int,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Palette.Fill)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        BasicText(
            stringResource(R.string.policy_quiz_rules_summary, roundCount),
            style = quizRulesStyle(large = quizRulesLarge(), row = false)
                .copy(color = Palette.SecondaryLabel),
        )
    }
}

/**
 * PHONE-SEAM: a phone or tablet window uses real sp, so a tall window (a tablet, or a phone
 * held upright) enlarges the scoring contract for readability; a short landscape window keeps
 * the compact caption size so the two-pane left column never overflows. TV keeps the caption
 * size it was designed with on the 960×540 canvas.
 */
@Composable
private fun quizRulesLarge(): Boolean =
    ProductTraits.isPhone && phoneWindowSize().second >= 500.dp

private fun quizRulesStyle(large: Boolean, row: Boolean): TextStyle = when {
    !large -> Type.Caption
    row -> Type.Body.copy(fontSize = 15.sp)
    else -> Type.Callout.copy(fontSize = 13.sp)
}

/**
 * The complete scoring contract shown on the transparent start card. Rewards,
 * deductions, unlock threshold and cap are all visible before the first tap, so
 * the child can judge the round without a parent explaining it.
 */
@Composable
private fun QuizScoringRules(
    config: QuizConfig,
    roundCount: Int,
    modifier: Modifier = Modifier,
    profile: QuizRewardProfile? = null,
) {
    // A frozen cloud profile is exact seconds; the minute mirrors below are
    // only a lossy legacy projection and must not be shown for it.
    val threshold = when {
        profile != null && profile.minUnlockSeconds == 0 ->
            stringResource(R.string.policy_quiz_rules_threshold_none)
        profile != null -> durationText(profile.minUnlockSeconds)
        config.minUnlockMinutes == 0 ->
            stringResource(R.string.policy_quiz_rules_threshold_none)
        else -> stringResource(
            R.string.policy_quiz_rules_threshold_minutes,
            config.minUnlockMinutes,
        )
    }
    val large = quizRulesLarge()
    val summaryStyle = quizRulesStyle(large, row = false)
    val headStyle = if (large) Type.Callout.copy(fontSize = 12.sp) else Type.Caption
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Palette.Fill)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        BasicText(
            stringResource(R.string.policy_quiz_rules_summary, roundCount),
            style = summaryStyle.copy(color = Palette.SecondaryLabel),
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(
                stringResource(R.string.policy_quiz_rules_difficulty),
                style = headStyle.copy(color = Palette.SecondaryLabel),
                // A phone pane is too narrow for the fixed TV columns at the enlarged type,
                // so the three columns share the row by weight instead.
                modifier = Modifier.weight(if (large) 1.2f else 1f),
            )
            BasicText(
                stringResource(R.string.policy_quiz_rules_correct),
                style = headStyle.copy(
                    color = Palette.SecondaryLabel,
                    textAlign = TextAlign.End,
                ),
                modifier = if (large) Modifier.weight(1f) else Modifier.width(92.dp),
            )
            BasicText(
                stringResource(R.string.policy_quiz_rules_wrong),
                style = headStyle.copy(
                    color = Palette.SecondaryLabel,
                    textAlign = TextAlign.End,
                ),
                modifier = if (large) Modifier.weight(1.4f) else Modifier.width(120.dp),
            )
        }
        Spacer(Modifier.height(2.dp))
        if (profile != null) {
            QuizScoringRuleRow(
                large = large,
                label = stringResource(R.string.policy_quiz_difficulty_easy),
                reward = rewardText(profile.correctSeconds.easy),
                penalty = penaltyText(profile.penaltySeconds.easy),
            )
            QuizScoringRuleRow(
                large = large,
                label = stringResource(R.string.policy_quiz_difficulty_medium),
                reward = rewardText(profile.correctSeconds.medium),
                penalty = penaltyText(profile.penaltySeconds.medium),
            )
            QuizScoringRuleRow(
                large = large,
                label = stringResource(R.string.policy_quiz_difficulty_hard),
                reward = rewardText(profile.correctSeconds.hard),
                penalty = penaltyText(profile.penaltySeconds.hard),
            )
            Spacer(Modifier.height(4.dp))
            BasicText(
                stringResource(R.string.policy_quiz_rules_unlock, threshold),
                style = summaryStyle.copy(color = Palette.SecondaryLabel),
            )
        } else {
            QuizScoringRuleRow(
                large = large,
                label = stringResource(R.string.policy_quiz_difficulty_easy),
                reward = stringResource(R.string.policy_quiz_rules_reward, config.easyRewardMinutes),
                penalty = config.easyPenaltyMinutes.takeIf { it > 0 }?.let {
                    stringResource(R.string.policy_quiz_rules_penalty, it)
                },
            )
            QuizScoringRuleRow(
                large = large,
                label = stringResource(R.string.policy_quiz_difficulty_medium),
                reward = stringResource(R.string.policy_quiz_rules_reward, config.mediumRewardMinutes),
                penalty = config.mediumPenaltyMinutes.takeIf { it > 0 }?.let {
                    stringResource(R.string.policy_quiz_rules_penalty, it)
                },
            )
            QuizScoringRuleRow(
                large = large,
                label = stringResource(R.string.policy_quiz_difficulty_hard),
                reward = stringResource(R.string.policy_quiz_rules_reward, config.hardRewardMinutes),
                penalty = config.hardPenaltyMinutes.takeIf { it > 0 }?.let {
                    stringResource(R.string.policy_quiz_rules_penalty, it)
                },
            )
            Spacer(Modifier.height(4.dp))
            BasicText(
                stringResource(R.string.policy_quiz_rules_unlock, threshold),
                style = summaryStyle.copy(color = Palette.SecondaryLabel),
            )
        }
    }
}

@Composable
private fun rewardText(seconds: Int): String =
    stringResource(R.string.policy_quiz_rules_reward_duration, durationText(seconds))

@Composable
private fun penaltyText(seconds: Int): String? =
    seconds.takeIf { it > 0 }?.let {
        stringResource(R.string.policy_quiz_rules_penalty_duration, durationText(it))
    }

/** Human duration for exact-second cloud rules; never a raw seconds count. */
@Composable
internal fun durationText(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    val minutes = safe / 60
    val seconds = safe % 60
    return when {
        minutes <= 0 -> stringResource(R.string.policy_quiz_duration_seconds, seconds)
        seconds == 0 -> stringResource(R.string.policy_quiz_duration_minutes, minutes)
        else -> stringResource(
            R.string.policy_quiz_duration_minutes_seconds,
            minutes,
            seconds,
        )
    }
}

@Composable
private fun QuizScoringRuleRow(
    label: String,
    reward: String,
    penalty: String?,
    large: Boolean,
) {
    // Same column split as the header: fixed TV columns at caption size, weight-shared
    // columns at the enlarged phone size so a narrow pane never clips the reward text.
    val style = if (large) Type.Body.copy(fontSize = 15.sp) else Type.Caption
    Row(verticalAlignment = Alignment.CenterVertically) {
        BasicText(
            label,
            style = style.copy(color = Palette.Label),
            modifier = Modifier.weight(if (large) 1.2f else 1f),
        )
        BasicText(
            reward,
            style = style.copy(
                color = QuizGold,
                textAlign = TextAlign.End,
            ),
            modifier = if (large) Modifier.weight(1f) else Modifier.width(92.dp),
        )
        BasicText(
            penalty ?: stringResource(R.string.policy_quiz_rules_no_penalty),
            style = style.copy(
                color = if (penalty == null) Palette.SecondaryLabel else QuizLoss,
                textAlign = TextAlign.End,
            ),
            modifier = if (large) Modifier.weight(1.4f) else Modifier.width(120.dp),
        )
    }
}

/**
 * The two start cards lie on the intro film, whose picture should stay visible
 * through them, so they use a smoked pane instead of [liquidGlass] (which shows
 * the home wallpaper's frosted glass, not the film). The top is lighter than
 * the bottom so the pane still catches light like the other panels; the rim and
 * sheen come from the shared glass edge. Other sheets keep [liquidGlass].
 */
private fun Modifier.startFilmGlass(corner: Dp): Modifier = this
    .clip(RoundedCornerShape(corner))
    .drawWithCache {
        val radius = corner.toPx()
        val w = size.width.roundToInt().coerceAtLeast(1)
        val h = size.height.roundToInt().coerceAtLeast(1)
        val edge = glassEdge(w, h, radius, 1.2.dp.toPx())
        val smoke = Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.30f),
            1f to Color.Black.copy(alpha = 0.46f),
        )
        onDrawBehind {
            drawRoundRect(brush = smoke, cornerRadius = CornerRadius(radius, radius))
            drawImage(edge, dstSize = IntSize(w, h))
        }
    }

internal fun announceAnswer(correct: Boolean, timedOut: Boolean) {
    // The sound effect and the voice start together; QuizSfx stays well below
    // the voice so the Chinese line remains the thing the child hears.
    when {
        timedOut -> {
            QuizSfx.play(QuizSfx.Event.TIMEOUT)
            PolicyVoiceBus.emit(PolicyVoiceCue.QUIZ_TIMEOUT)
        }
        correct -> {
            QuizSfx.play(QuizSfx.Event.CORRECT)
            PolicyVoiceBus.emit(PolicyVoiceCue.QUIZ_CORRECT)
        }
        else -> {
            QuizSfx.play(QuizSfx.Event.WRONG)
            PolicyVoiceBus.emit(PolicyVoiceCue.QUIZ_WRONG)
        }
    }
}

/**
 * One full-screen face of the round. While [QuizRun.feedbackOpen] is set the
 * answer page replaces the question page; both use the whole 960×540 canvas so
 * a long prompt, option or explanation is never cut off. Text is scrolled with
 * Up/Down instead of ellipsized.
 */
@Composable
private fun QuizRoundScreen(
    session: QuizSession,
    onExit: () -> Unit,
    onReward: (QuizReward) -> Unit,
) {
    val run = session.run ?: return
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // The round owns the speakers from its first question until it leaves this face. The gate
    // keeps background players paused for the whole round, including the wait between questions,
    // and is released before the report film so that film's own soundtrack can play.
    DisposableEffect(lifecycle, context) {
        var held = false

        fun hold() {
            if (!held) {
                QuizAudioGate.acquire(context)
                held = true
            }
        }

        fun release() {
            if (held) {
                QuizAudioGate.release()
                held = false
            }
        }

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> hold()
                Lifecycle.Event.ON_STOP -> release()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) hold()
        onDispose {
            lifecycle.removeObserver(observer)
            release()
        }
    }
    // Every v5+ round — local bank or cloud pack — carries the frozen profile
    // and uses the same difficulty table; only legacy records keep the old
    // single-rate presentation.
    val difficultyScoring = session.originSchemaVersion >= 5
    // The first question is the first moment the intro film has been released,
    // so the start line starts here and never over the MP4's own soundtrack.
    // The short age guard keeps it from replaying when a round is re-opened.
    LaunchedEffect(session.id) {
        val ageMs = System.currentTimeMillis() - run.startedAt
        if (run.index == 0 && run.submissions.isEmpty() && ageMs in 0L..5_000L) {
            PolicyVoiceBus.emit(PolicyVoiceCue.QUIZ_START)
        }
    }
    if (run.feedbackOpen) {
        val submission = run.submissions.lastOrNull()
        val answeredItem = submission?.let { sub ->
            session.items.firstOrNull { it.questionId == sub.questionId }
        }
        if (submission != null && answeredItem != null) {
            // Every question is judged locally, cloud pack included, so the
            // feedback page shows the same frozen-profile amounts the
            // settlement will apply.
            val rewardSeconds =
                session.rewardSecondsFor(answeredItem.difficulty, difficultyScoring)
            val penaltySeconds =
                session.penaltySecondsFor(answeredItem.difficulty, difficultyScoring)
            var resumeFailed by remember(submission.answeredAt) { mutableStateOf(false) }
            if (submission.correct) {
                // A correct answer never opens the answer page: flash the earned
                // time and resume the next question at once. Read-aloud follows
                // the same flow as every other question kind; only its answering
                // UI differs. Only a storage failure falls back to the page so
                // the round cannot hang blank.
                LaunchedEffect(submission.answeredAt) {
                    onReward(
                        QuizReward(
                            answeredAt = submission.answeredAt,
                            seconds = rewardSeconds,
                        ),
                    )
                    val outcome = withContext(Dispatchers.Default) {
                        QuizChallenge.closeFeedback()
                    }
                    if (outcome is QuizChallenge.FeedbackOutcome.Failed) {
                        resumeFailed = true
                    }
                }
                if (!resumeFailed) return
            }
            val feedbackHoldMs = if (submission.correct) {
                0L
            } else {
                // v6 freezes the exact floor; v5 keeps its historical seconds.
                submission.feedbackHoldMs
                    ?: (normalizeAnswerHoldSec(session.config.answerDisplaySec) * 1_000L)
            }
            QuizFeedbackPage(
                item = answeredItem,
                submission = submission,
                questionNumber = run.index.coerceIn(1, session.items.size),
                total = session.items.size,
                isLast = run.index >= session.items.size,
                // With extra practice the final answer closes a group, not the
                // round; the group-end dialog comes before any result.
                finishGroupLabel = run.index >= session.items.size &&
                    session.config.extraPracticeEnabled &&
                    (session.localLevelId != null || session.preparedLevelId != null),
                rewardSeconds = rewardSeconds,
                penaltySeconds = penaltySeconds,
                holdMs = feedbackHoldMs,
                showPinyin = session.config.showPinyin,
                // Remote (QB) rounds must replay the same cloud TTS clip as
                // the question. Bing is local-mode only.
                cloudAudio = session.cloudRunUid != null,
            )
            return
        }
        // A persisted feedback pause always carries its submission; if a
        // corrupt session ever violates that, never leave a blank face.
        QuizFeedbackRecovery(onExit)
        return
    }
    val item = session.items.getOrNull(run.index)
    if (item == null) {
        // The package and bank lookups read disk and SQLite; keep them off the
        // composition thread so a group-end choice never janks the TV.
        var offerLoaded by remember(session.id, session.updatedAt, session.items.size) {
            mutableStateOf(false)
        }
        var offer by remember(session.id, session.updatedAt, session.items.size) {
            mutableStateOf<QuizChallenge.ExtraPracticeOffer?>(null)
        }
        LaunchedEffect(session.id, session.updatedAt, session.items.size) {
            offer = withContext(Dispatchers.Default) {
                QuizChallenge.extraPracticeOffer(session)
            }
            offerLoaded = true
        }
        val currentOffer = offer
        when {
            !offerLoaded -> QuizLoading()
            currentOffer != null -> QuizExtraPracticeDialog(offer = currentOffer, onExit = onExit)
            else -> {
                // A persisted group-end pause whose offer no longer holds (parent
                // changed the cap/quota, bank emptied) must settle into the normal
                // report rather than a recovery face.
                QuizGroupEndFallback(onExit)
            }
        }
        return
    }
    val rewardSeconds = session.rewardSecondsFor(item.difficulty, difficultyScoring)
    val penaltySeconds = session.penaltySecondsFor(item.difficulty, difficultyScoring)
    // Read-aloud has its own answer page (microphone, permission, scoring); the
    // choice page and its speech controls stay untouched.
    if (item.presentation == QuizPresentation.READ_ALOUD) {
        QuizReadAloudQuestionPage(
            item = item,
            questionNumber = run.index + 1,
            total = session.items.size,
            deadlineAt = run.deadlineAt,
            rewardSeconds = rewardSeconds,
            penaltySeconds = penaltySeconds,
            serverScored = session.cloudRunUid != null,
            onExit = onExit,
        )
        return
    }
    // Dictation is its own shared phone/TV page too: it never shows the prompt,
    // so the choice page (which prints the prompt) must not render it.
    if (item.presentation == QuizPresentation.DICTATION) {
        QuizDictationQuestionPage(
            item = item,
            questionNumber = run.index + 1,
            total = session.items.size,
            deadlineAt = run.deadlineAt,
            rewardSeconds = rewardSeconds,
            penaltySeconds = penaltySeconds,
            cloudAudio = session.cloudRunUid != null,
            hintLetterCount = session.config.dictationHintLetters,
            onExit = onExit,
        )
        return
    }
    QuizQuestionPage(
        item = item,
        questionNumber = run.index + 1,
        total = session.items.size,
        deadlineAt = run.deadlineAt,
        rewardSeconds = rewardSeconds,
        penaltySeconds = penaltySeconds,
        // 云端题包已带答案，选择题与听写判分在本地；只有朗读仍由云端评分。
        showPinyin = session.config.showPinyin,
        onExit = onExit,
    )
}

/**
 * A persisted group-end pause whose offer no longer holds should still reach
 * the normal report. If settlement cannot run, the exit face remains available.
 */
@Composable
private fun QuizGroupEndFallback(onExit: () -> Unit) {
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val outcome = withContext(Dispatchers.Default) { QuizChallenge.finishBatch() }
        if (outcome is QuizChallenge.FeedbackOutcome.Failed) failed = true
    }
    if (failed) QuizFeedbackRecovery(onExit) else QuizLoading()
}

/**
 * Group-end choice between another fixed question group and the settled report.
 * Below the threshold only “继续加练” is offered; the child can still leave via
 * the existing exit confirmation. The dialog never starts the timer itself.
 */
@Composable
private fun QuizExtraPracticeDialog(
    offer: QuizChallenge.ExtraPracticeOffer,
    onExit: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var errorCode by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val continueFocus = remember { FocusRequester() }
    val resultFocus = remember { FocusRequester() }
    val exitFocus = remember { FocusRequester() }
    // Below the unlock threshold the result face stays closed; the child may
    // continue practising or leave through the exit confirmation.
    val resultVisible = offer.resultVisible
    val reachedVisible = offer.viewResultVisible
    val canContinue = offer.canContinue
    LaunchedEffect(resultVisible) {
        withFrameNanos { }
        runCatching {
            (if (resultVisible) resultFocus else continueFocus).requestFocus()
        }
    }

    fun append() {
        if (busy) return
        busy = true
        errorCode = null
        errorMessage = null
        scope.launch {
            val outcome = withContext(Dispatchers.Default) { QuizChallenge.appendBatch() }
            if (outcome is QuizChallenge.AppendOutcome.Failed) {
                busy = false
                errorCode = outcome.code
                errorMessage = outcome.message
            }
        }
    }

    fun finish() {
        if (busy) return
        busy = true
        errorCode = null
        errorMessage = null
        scope.launch {
            val outcome = withContext(Dispatchers.Default) { QuizChallenge.finishBatch() }
            if (outcome is QuizChallenge.FeedbackOutcome.Failed) {
                busy = false
                errorCode = outcome.code
                errorMessage = outcome.message
            }
        }
    }

    val threshold = durationText(offer.thresholdSeconds)
    val cap = durationText(offer.capSeconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    val earned = durationText(offer.earnedSeconds)
    val grant = durationText(offer.grantSeconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    val deficit = durationText(offer.deficitSeconds)
    val thresholdVisible = offer.thresholdSeconds > 0

    // PHONE-SEAM: the TV plate only wraps its 200dp answer pills, so on a phone the same
    // dialog ends up a narrow card with 11–14sp type in the middle of a tablet. A phone takes
    // the centered modal width every touch dialog wears and scales the type and the answer
    // pills up; TV keeps the exact plate below.
    val phone = ProductTraits.isPhone
    val (windowWidth, windowHeight) = phoneWindowSize()
    val cardWidth = if (phone) {
        minOf(PhoneLayout.dialogMaxWidth, windowWidth - PhoneLayout.overlayMargin * 2)
    } else {
        null
    }
    val actionGap = 12.dp
    val phoneActionWidth = cardWidth?.let { ((it - 48.dp) - actionGap) / 2 } ?: 0.dp
    val phoneActionFont = when {
        phoneActionWidth >= 200.dp -> 17.sp
        phoneActionWidth >= 110.dp -> 16.sp
        else -> 15.sp
    }
    val titleStyle = if (phone) Type.Title.copy(fontSize = 24.sp) else Type.Title
    val bodyStyle = if (phone) {
        Type.Body.copy(fontSize = 16.sp, lineHeight = 24.sp)
    } else {
        Type.Body
    }
    val captionStyle = if (phone) {
        Type.Caption.copy(fontSize = 13.sp, lineHeight = 20.sp)
    } else {
        Type.Caption
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f)),
        contentAlignment = Alignment.Center,
    ) {
        Box {
        Column(
            modifier = if (phone) {
                Modifier
                    .width(cardWidth!!)
                    .heightIn(max = windowHeight * PhoneLayout.overlayMaxHeightFraction)
                    .liquidGlass(26.dp)
                    .padding(horizontal = 24.dp, vertical = 26.dp)
                    .verticalScroll(rememberScrollState())
            } else {
                Modifier
                    .widthIn(max = 560.dp)
                    .liquidGlass(26.dp)
                    .padding(horizontal = 36.dp, vertical = 28.dp)
            },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BasicText(
                stringResource(
                    if (reachedVisible) {
                        R.string.policy_quiz_extra_title_reached
                    } else {
                        R.string.policy_quiz_extra_title_below
                    },
                ),
                style = titleStyle.copy(textAlign = TextAlign.Center),
            )
            Spacer(Modifier.height(12.dp))
            if (thresholdVisible) {
                BasicText(
                    stringResource(R.string.policy_quiz_extra_gate_line, threshold),
                    style = bodyStyle.copy(
                        color = Palette.SecondaryLabel,
                        textAlign = TextAlign.Center,
                    ),
                )
                Spacer(Modifier.height(6.dp))
            }
            BasicText(
                if (resultVisible && offer.grantSeconds >= offer.earnedSeconds.toLong()) {
                    stringResource(R.string.policy_quiz_extra_net_line, earned)
                } else if (resultVisible) {
                    stringResource(R.string.policy_quiz_extra_available_line, earned, grant)
                } else {
                    stringResource(R.string.policy_quiz_extra_progress_line, earned, deficit)
                },
                style = bodyStyle.copy(
                    color = if (resultVisible) QuizGold else Palette.Label,
                    textAlign = TextAlign.Center,
                ),
            )
            Spacer(Modifier.height(6.dp))
            BasicText(
                stringResource(R.string.policy_quiz_extra_cap_line, cap),
                style = captionStyle.copy(
                    color = Palette.SecondaryLabel,
                    textAlign = TextAlign.Center,
                ),
            )
            Spacer(Modifier.height(12.dp))
            BasicText(
                when {
                    !canContinue -> stringResource(R.string.policy_quiz_extra_limit_hint)
                    reachedVisible ->
                        stringResource(R.string.policy_quiz_extra_reached_hint)
                    else -> stringResource(
                        R.string.policy_quiz_extra_continue_hint,
                        com.planyourtv.policy.quiz.QUIZ_EXTRA_PRACTICE_BATCH,
                    )
                },
                style = captionStyle.copy(
                    color = Palette.SecondaryLabel,
                    textAlign = TextAlign.Center,
                ),
            )
            if (resultVisible && offer.penaltyPossible) {
                Spacer(Modifier.height(6.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_extra_penalty_warning),
                    style = captionStyle.copy(
                        color = QuizLoss,
                        textAlign = TextAlign.Center,
                    ),
                )
            }
            errorCode?.let { code ->
                Spacer(Modifier.height(8.dp))
                BasicText(
                    errorMessage ?: rejectText(code),
                    style = captionStyle.copy(
                        color = Palette.Orange,
                        textAlign = TextAlign.Center,
                    ),
                )
            }
            Spacer(Modifier.height(20.dp))
            if (phone) {
                // PHONE-SEAM: equal halves of the card, 48dp tall, so the answers read as
                // buttons on a touch screen instead of label-hugging pills.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(actionGap, Alignment.CenterHorizontally),
                ) {
                    if (resultVisible) {
                        if (canContinue) {
                            LockButton(
                                label = stringResource(R.string.policy_quiz_extra_continue),
                                onClick = ::append,
                                width = phoneActionWidth,
                                focusRequester = continueFocus,
                                height = 48.dp,
                                labelStyle = Type.Headline.copy(fontSize = phoneActionFont),
                                compactPill = false,
                                onKey = linearDpadFocus(next = resultFocus),
                            )
                        }
                        LockButton(
                            label = stringResource(R.string.policy_quiz_extra_view_result),
                            onClick = ::finish,
                            width = phoneActionWidth,
                            focusRequester = resultFocus,
                            primary = true,
                            height = 48.dp,
                            labelStyle = Type.Headline.copy(fontSize = phoneActionFont),
                            compactPill = false,
                            onKey = linearDpadFocus(
                                previous = if (canContinue) continueFocus else null,
                            ),
                        )
                    } else {
                        if (canContinue) {
                            LockButton(
                                label = stringResource(R.string.policy_quiz_extra_continue),
                                onClick = ::append,
                                width = phoneActionWidth,
                                focusRequester = continueFocus,
                                primary = true,
                                height = 48.dp,
                                labelStyle = Type.Headline.copy(fontSize = phoneActionFont),
                                compactPill = false,
                                onKey = linearDpadFocus(next = exitFocus),
                            )
                        }
                        LockButton(
                            label = stringResource(R.string.policy_quiz_extra_exit),
                            onClick = onExit,
                            width = phoneActionWidth,
                            focusRequester = exitFocus,
                            primary = !canContinue,
                            height = 48.dp,
                            labelStyle = Type.Headline.copy(fontSize = phoneActionFont),
                            compactPill = false,
                            onKey = linearDpadFocus(
                                previous = if (canContinue) continueFocus else null,
                            ),
                        )
                    }
                }
            } else if (resultVisible) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (canContinue) {
                        LockButton(
                            label = stringResource(R.string.policy_quiz_extra_continue),
                            onClick = ::append,
                            width = 200.dp,
                            focusRequester = continueFocus,
                            onKey = linearDpadFocus(next = resultFocus),
                        )
                    }
                    LockButton(
                        label = stringResource(R.string.policy_quiz_extra_view_result),
                        onClick = ::finish,
                        width = 200.dp,
                        focusRequester = resultFocus,
                        primary = true,
                        onKey = linearDpadFocus(
                            previous = if (canContinue) continueFocus else null,
                        ),
                    )
                }
            } else {
                // Below the threshold the two answers sit side by side, like the reached face
                // and every other TV dialog; stacking them read as a menu and left the card
                // taller than its text needed. Both bars keep the 200dp TV action size.
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (canContinue) {
                        LockButton(
                            label = stringResource(R.string.policy_quiz_extra_continue),
                            onClick = ::append,
                            width = 200.dp,
                            focusRequester = continueFocus,
                            primary = true,
                            onKey = linearDpadFocus(next = exitFocus),
                        )
                    }
                    LockButton(
                        label = stringResource(R.string.policy_quiz_extra_exit),
                        onClick = onExit,
                        width = 200.dp,
                        focusRequester = exitFocus,
                        primary = !canContinue,
                        onKey = linearDpadFocus(
                            previous = if (canContinue) continueFocus else null,
                        ),
                    )
                }
            }
        }
        }
    }
}

/**
 * The amount one question actually settles, in canonical seconds. A v6 session
 * freezes the exact per-difficulty profile; the minute mirrors below truncate a
 * sub-minute reward to zero, so they only describe pre-v6 records.
 */
private fun QuizSession.rewardSecondsFor(difficulty: String, difficultyScoring: Boolean): Int {
    val profile = rewardProfile
    if (originSchemaVersion >= 6 && profile != null) {
        return QuizScoringV6.correctSeconds(difficulty, profile)
    }
    return if (difficultyScoring) {
        QuizScoring.rewardMinutes(difficulty, config) * 60
    } else {
        config.minutesPerQuestion * 60
    }
}

/**
 * Null means the round shows no per-question deduction on screen. Hosted rounds
 * keep that historic presentation even though v6 still settles their penalties.
 */
private fun QuizSession.penaltySecondsFor(difficulty: String, difficultyScoring: Boolean): Int? {
    if (!difficultyScoring) return null
    val profile = rewardProfile
    if (originSchemaVersion >= 6 && profile != null) {
        return QuizScoringV6.penaltySeconds(difficulty, profile)
    }
    return QuizScoring.penaltyMinutes(difficulty, config) * 60
}

/** Last-resort face for a session that cannot render a question or feedback. */
@Composable
private fun QuizFeedbackRecovery(onExit: () -> Unit) {
    val exitFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { exitFocus.requestFocus() }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BasicText(
            stringResource(R.string.policy_quiz_error),
            style = Type.Title.copy(color = Palette.Orange),
        )
        Spacer(Modifier.height(18.dp))
        LockButton(
            label = stringResource(R.string.policy_quiz_exit),
            onClick = onExit,
            width = 200.dp,
            focusRequester = exitFocus,
            primary = true,
            onKey = linearDpadFocus(),
        )
    }
}

@Composable
private fun QuizQuestionPage(
    item: QuizItem,
    questionNumber: Int,
    total: Int,
    deadlineAt: Long,
    rewardSeconds: Int,
    penaltySeconds: Int?,
    /**
     * Unified QB read-aloud run: the audio is scored by the cloud judge, so the
     * amounts wait for that result instead of the local difficulty table.
     */
    serverScored: Boolean = false,
    /** Frozen round switch; local rows carry annotations even when this is off. */
    showPinyin: Boolean = false,
    onExit: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var submitting by remember(item.questionId) { mutableStateOf(false) }
    var remaining by remember(item.questionId, deadlineAt) {
        mutableLongStateOf(QuizChallenge.remainingSeconds())
    }
    // A server refusal carries a human message; local codes fall back to the
    // generic submit error line.
    var errorText by remember(item.questionId) { mutableStateOf<String?>(null) }
    var needsSelection by remember(item.questionId) { mutableStateOf(false) }
    // Multiple-choice options are a draft until the child confirms the whole
    // set. Single-choice never populates this state and still commits on tap.
    var selectedIndices by remember(item.questionId) { mutableStateOf(emptySet<Int>()) }
    // A remote, a TV's firmware or a second input channel can deliver one OK
    // press twice. A single-choice tap and the confirm button are idempotent
    // (submit() drops the second activation), but a multi-choice toggle is
    // stateful: the duplicate turns the check on and straight back off, which
    // reads as "the option will not stay checked". Collapse a repeat
    // activation of the same option inside this window into one. Two
    // intentional presses of the same option are never this close; different
    // options are unaffected.
    val duplicateToggleMs = 400L
    var lastToggleIndex by remember(item.questionId) { mutableIntStateOf(-1) }
    var lastToggleAt by remember(item.questionId) { mutableLongStateOf(0L) }
    val promptFocus = remember(item.questionId) { FocusRequester() }
    // One requester per option so Up/Left and Down/Right can walk the whole
    // answer list, then hand over to the prompt or the exit button at its ends.
    val optionFocuses = remember(item.questionId, item.options.size) {
        List(item.options.size) { FocusRequester() }
    }
    val exitFocus = remember(item.questionId) { FocusRequester() }
    val confirmFocus = remember(item.questionId) { FocusRequester() }
    val readFocus = remember(item.questionId) { FocusRequester() }
    val speaking by QuizSpeechPlayer.speaking.collectAsState()
    val speechFailure by QuizSpeechPlayer.failure.collectAsState()
    val speechFailureText = when (speechFailure) {
        QuizSpeechFailure.BING -> stringResource(R.string.policy_quiz_speech_bing_failed)
        QuizSpeechFailure.OTHER -> stringResource(R.string.policy_quiz_dictation_audio_failed)
        null -> null
    }

    fun toggleSpeech() {
        if (speaking) {
            QuizSpeechPlayer.stop()
            // The icon is a remembered switch, like the phone quiz: stop saves
            // "no automatic reading" so later pages stay silent. The choice
            // lives in the unified TvStore (MMKV) and survives page changes and
            // restarts.
            QuizSessionStore.setSpeechAutoRead(false)
        } else {
            // Tapping read is the last toggle, so later pages resume automatic
            // reading as well as replaying this page on demand.
            QuizSessionStore.setSpeechAutoRead(true)
            QuizSpeechPlayer.speakQuestion(context, item, manual = true)
        }
    }

    fun submit(selected: List<Int>, timedOut: Boolean) {
        if (submitting) return
        // Stop the read-aloud the moment an answer is committed, including a
        // timeout, so the result cue and the next question start clean.
        QuizSpeechPlayer.stop()
        submitting = true
        errorText = null
        needsSelection = false
        // Use the press time, not the time after storage I/O, so a tap made
        // just before the deadline still counts.
        val answeredAt = System.currentTimeMillis()
        DiagLog.i(
            "quiz choice submit: qid=${item.questionId} multiple=${item.isMultipleChoice}" +
                " selected=${selected.sorted()} timedOut=$timedOut remaining=$remaining",
        )
        scope.launch {
            val outcome = try {
                withContext(Dispatchers.Default) {
                    QuizChallenge.answer(selected, timedOut, answeredAt)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                // A storage failure must not leave the question disabled
                // forever with a grey page. The real cause stays in the log;
                // the row shows its neutral submit error (empty message).
                DiagLog.e("quiz choice submit crashed: qid=${item.questionId}", error)
                submitting = false
                errorText = ""
                return@launch
            }
            when (outcome) {
                QuizChallenge.AnswerOutcome.Answered -> {
                    DiagLog.i("quiz choice submit answered: qid=${item.questionId} timedOut=$timedOut")
                    // The model is authoritative if the tap raced the deadline.
                    val latest = QuizRuntime.state.value.session?.run?.submissions?.lastOrNull()
                    if (latest != null) announceAnswer(latest.correct, latest.timedOut)
                }
                is QuizChallenge.AnswerOutcome.Failed -> {
                    DiagLog.i(
                        "quiz choice submit failed: qid=${item.questionId}" +
                            " code=${outcome.message.orEmpty()}",
                    )
                    submitting = false
                    // Empty means "no human message": the row shows its
                    // generic submit error instead of staying silent.
                    errorText = outcome.message.orEmpty()
                }
            }
        }
    }

    LaunchedEffect(item.questionId, deadlineAt) {
        remaining = QuizChallenge.remainingSeconds()
        while (isActive) {
            val left = QuizChallenge.remainingSeconds()
            remaining = left
            if (left <= 0L) {
                // A timeout submits the empty set even when a multi-choice
                // draft was half checked; the draft only lives on this page.
                DiagLog.i(
                    "quiz choice timeout: qid=${item.questionId} draft=${selectedIndices.sorted()}",
                )
                submit(emptyList(), true)
                break
            }
            delay(1_000)
        }
    }
    LaunchedEffect(item.questionId) {
        DiagLog.i(
            "quiz choice open: qid=${item.questionId} multiple=${item.isMultipleChoice}" +
                " options=${item.options.size} remaining=$remaining",
        )
        withFrameNanos { }
        runCatching { promptFocus.requestFocus() }
    }
    LaunchedEffect(item.questionId) {
        QuizSpeechPlayer.speakQuestion(context, item)
    }

    // PHONE-SEAM: a landscape phone window is only ~360dp tall, so the page keeps
    // 8dp vertical margins and 16dp sides there and hands the body a compact
    // answer grid (see QuizQuestionBodyRouter). TV and portrait keep 32dp sides
    // and 16dp vertical margins.
    val compactLandscape = phoneShortLandscape()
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
            exitEnabled = !submitting,
            onExit = {
                QuizSpeechPlayer.stop()
                onExit()
            },
            exitFocusRequester = exitFocus,
            exitOnKey = linearDpadFocus(
                // Down/Right follow the reading order into the page: the read
                // control first, then the answers in order. Both answer kinds
                // share this one path, so Up/Left walk it back the same way —
                // exit, read, A…Z, then confirm on a multi-choice page. The
                // exit never jumps straight to the last answer.
                next = readFocus,
            ),
        )
        Spacer(Modifier.height(8.dp))
        QuizFormatBanner(
            multiple = item.isMultipleChoice,
            compact = compactLandscape,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The speaking state, the navigation cue and a failure reason
                // all sit beside the read control, so the child never has to
                // look at the far bottom-left corner to understand what the
                // icon is doing.
                QuizSpeechHint(
                    text = speechFailureText ?: if (speaking) {
                        stringResource(R.string.policy_quiz_speaking_hint)
                    } else {
                        // PHONE-SEAM: a touch screen has no key hint; the same slot points
                        // at the speaker button instead. TV keeps its key hint.
                        stringResource(
                            if (ProductTraits.isPhone) {
                                R.string.policy_quiz_question_scroll_hint_touch
                            } else {
                                R.string.policy_quiz_question_scroll_hint
                            },
                        )
                    },
                    color = if (speechFailureText != null) {
                        Palette.Orange
                    } else {
                        Palette.SecondaryLabel
                    },
                    maxLines = if (speechFailureText != null) 2 else 1,
                    modifier = Modifier.widthIn(
                        max = if (speechFailureText != null) 640.dp else 340.dp,
                    ),
                )
                Spacer(Modifier.width(10.dp))
                // Up from the first answer reaches the read control; Up once
                // more moves to the exit shortcut beside the progress line,
                // which has no other way in on a single-choice page. Down
                // comes straight back to the answers, skipping the prompt in
                // both directions. The prompt stays reachable with Left.
                QuizSpeechButton(
                    speaking = speaking,
                    enabled = !submitting,
                    focusRequester = readFocus,
                    previousFocus = exitFocus,
                    nextFocus = optionFocuses.firstOrNull() ?: promptFocus,
                    upFocus = exitFocus,
                    compact = compactLandscape,
                    onClick = ::toggleSpeech,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        QuizQuestionBodyRouter(
            item = item,
            submitting = submitting,
            selectedIndices = selectedIndices,
            promptFocus = promptFocus,
            optionFocuses = optionFocuses,
            afterOptionsFocus = if (item.isMultipleChoice) confirmFocus else exitFocus,
            speechFocus = readFocus,
            onOptionClick = { index ->
                if (item.isMultipleChoice) {
                    val now = System.currentTimeMillis()
                    if (index == lastToggleIndex && now - lastToggleAt < duplicateToggleMs) {
                        // One physical OK press delivered twice: keep the
                        // first toggle instead of checking and unchecking.
                        DiagLog.i(
                            "quiz choice toggle dropped: qid=${item.questionId}" +
                                " index=$index gapMs=${now - lastToggleAt}",
                        )
                    } else {
                        lastToggleIndex = index
                        lastToggleAt = now
                        selectedIndices = if (index in selectedIndices) {
                            selectedIndices - index
                        } else {
                            selectedIndices + index
                        }
                        needsSelection = false
                        DiagLog.i(
                            "quiz choice toggle: qid=${item.questionId}" +
                                " index=$index selected=${selectedIndices.sorted()}",
                        )
                    }
                } else {
                    submit(listOf(index), false)
                }
            },
            compactLandscape = compactLandscape,
            showPinyin = showPinyin,
            modifier = Modifier.weight(1f),
            onOptionFocused = { index, focused ->
                if (focused) DiagLog.i("quiz choice focus option=$index qid=${item.questionId}")
            },
        )
        Spacer(Modifier.height(8.dp))
        // PHONE-SEAM: on a portrait phone the failure text takes its own full-width
        // line; the remaining action row is anchored at the bottom-right like the
        // landscape and TV rows, so Confirm answer always lives in the same corner.
        // TV and wide phones keep the single row. Exit is up beside the progress
        // line on every layout, so no action sits next to Confirm.
        val phoneStacked = ProductTraits.isPhone && !isPhoneWide()
        val failureText = errorText
        val failureMessage = when {
            failureText == null && needsSelection -> stringResource(R.string.policy_quiz_select_at_least_one)
            failureText != null && failureText.isEmpty() -> stringResource(R.string.policy_quiz_error)
            else -> failureText
        }
        if (phoneStacked && failureMessage != null) {
            // The navigation and speaking cues live beside the read
            // control; only action errors stay next to the buttons.
            BasicText(
                failureMessage,
                style = Type.Caption.copy(color = Palette.Orange),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!phoneStacked) {
                if (failureMessage != null) {
                    BasicText(
                        failureMessage,
                        style = Type.Caption.copy(color = Palette.Orange),
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
            }
            if (item.isMultipleChoice) {
                LockButton(
                    label = stringResource(R.string.policy_quiz_confirm_answer),
                    onClick = {
                        if (selectedIndices.isEmpty()) {
                            DiagLog.i(
                                "quiz choice confirm blocked: qid=${item.questionId} no selection",
                            )
                            errorText = null
                            needsSelection = true
                        } else {
                            submit(selectedIndices.sorted(), false)
                        }
                    },
                    width = 200.dp,
                    focusRequester = confirmFocus,
                    enabled = !submitting,
                    primary = true,
                    onFocused = { focused ->
                        if (focused) DiagLog.i("quiz choice focus confirm qid=${item.questionId}")
                    },
                    // PHONE-SEAM: on a phone the shared LockButton rule makes
                    // the pill hug its label, like the answer chips; TV keeps
                    // the fixed-width bar.
                    onKey = linearDpadFocus(
                        previous = optionFocuses.lastOrNull() ?: promptFocus,
                        // Up/Left return to the last answer so a checked set
                        // can still be edited until Confirm is pressed. The
                        // header exit stays reachable Up from the read control
                        // above the answers; Down/Right clamp on the bar.
                    ),
                )
            } else if (phoneStacked) {
                Spacer(Modifier.weight(1f))
            }
        }
    }
}

/**
 * One icon-only control for reading aloud. A speaker means "read this page";
 * while the page is being read it becomes a stop square, so the child sees the
 * current state without a separate switch. The icon is also the remembered
 * automatic-reading choice: stop silences later pages, read restores automatic
 * reading, so the last tap wins.
 */
@Composable
internal fun QuizSpeechButton(
    speaking: Boolean,
    enabled: Boolean,
    focusRequester: FocusRequester? = null,
    previousFocus: FocusRequester? = null,
    nextFocus: FocusRequester? = null,
    // Where Up goes when it should differ from Left; the question page points
    // it at the exit shortcut so that control is reachable on every layout.
    upFocus: FocusRequester? = null,
    compact: Boolean = false,
    // English clips (read-aloud prompt, dictation word) turn the icon orange
    // when their last load failed, mirroring the text controls they replace.
    failed: Boolean = false,
    onClick: () -> Unit,
) {
    val buttonSize = if (compact) 36.dp else 48.dp
    Pressable(
        onClick = onClick,
        enabled = enabled,
        focusRequester = focusRequester,
        focusedScale = 1.05f,
        onKey = linearDpadFocus(
            previous = previousFocus,
            next = nextFocus,
            up = upFocus ?: previousFocus,
        ),
        label = stringResource(
            if (speaking) R.string.policy_quiz_stop_reading else R.string.policy_quiz_read_aloud,
        ),
        modifier = Modifier.size(buttonSize),
    ) { state ->
        Box(
            modifier = Modifier
                .size(buttonSize)
                .clip(RoundedCornerShape(if (compact) 10.dp else 13.dp))
                .background(
                    when {
                        !enabled -> Palette.Fill.copy(alpha = 0.55f)
                        state.focused -> Palette.Focus
                        else -> Palette.Fill
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            val iconColor = when {
                !enabled -> Palette.SecondaryLabel
                state.focused -> Palette.OnFocus
                failed -> Palette.Orange
                else -> Palette.Label
            }
            Canvas(Modifier.size(if (compact) 18.dp else 22.dp)) {
                val w = size.width
                val h = size.height
                if (speaking) {
                    drawRoundRect(
                        color = iconColor,
                        topLeft = Offset(w * 0.18f, h * 0.18f),
                        size = Size(w * 0.64f, h * 0.64f),
                        cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
                    )
                } else {
                    val body = Path().apply {
                        moveTo(w * 0.11f, h * 0.39f)
                        lineTo(w * 0.34f, h * 0.39f)
                        lineTo(w * 0.54f, h * 0.23f)
                        lineTo(w * 0.54f, h * 0.77f)
                        lineTo(w * 0.34f, h * 0.61f)
                        lineTo(w * 0.11f, h * 0.61f)
                        close()
                    }
                    drawPath(body, color = iconColor)
                    drawArc(
                        color = iconColor,
                        startAngle = -55f,
                        sweepAngle = 110f,
                        useCenter = false,
                        topLeft = Offset(w * 0.55f, h * 0.32f),
                        size = Size(w * 0.22f, h * 0.36f),
                        style = Stroke(width = w * 0.075f, cap = StrokeCap.Round),
                    )
                    drawArc(
                        color = iconColor,
                        startAngle = -55f,
                        sweepAngle = 110f,
                        useCenter = false,
                        topLeft = Offset(w * 0.63f, h * 0.24f),
                        size = Size(w * 0.31f, h * 0.52f),
                        style = Stroke(width = w * 0.075f, cap = StrokeCap.Round),
                    )
                }
            }
        }
    }
}

/**
 * The first row under the question header. The colored badge and the sentence
 * both repeat the format, so a child can tell an immediate single-choice commit
 * from a multi-select set that waits for the confirm button. The read control
 * and its hint share the right end of the row.
 */
@Composable
private fun QuizFormatBanner(
    multiple: Boolean,
    // PHONE-SEAM: the compact landscape row is 44dp tall and pairs with the
    // 36dp read control, reclaiming vertical room for the answers.
    compact: Boolean = false,
    readControl: @Composable () -> Unit,
) {
    val accent = if (multiple) Palette.Orange else Palette.Green
    // PHONE-SEAM: on a portrait phone the format sentence and the read control together do not
    // fit one 48dp row; the sentence collapsed to an ellipsis. The banner keeps a badge line and
    // moves the read control to its own right-aligned line. TV and wide phones keep the single
    // 56dp row exactly as before.
    val stacked = ProductTraits.isPhone && !isPhoneWide()
    val badge: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(accent)
                .padding(horizontal = 8.dp, vertical = 2.dp),
        ) {
            BasicText(
                stringResource(
                    if (multiple) {
                        R.string.policy_quiz_format_multiple
                    } else {
                        R.string.policy_quiz_format_single
                    },
                ),
                style = Type.Caption.copy(
                    color = Palette.OnFocus,
                    fontWeight = FontWeight.W700,
                ),
            )
        }
    }
    val hint: @Composable RowScope.() -> Unit = {
        BasicText(
            stringResource(
                if (multiple) {
                    R.string.policy_quiz_multiple_hint
                } else {
                    R.string.policy_quiz_single_hint
                },
            ),
            style = Type.Caption.copy(color = Palette.Label),
            // The English sentence needs a second line once the read control no longer shares
            // its row; the TV keeps its one-line slot.
            maxLines = if (stacked) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
    if (stacked) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(accent.copy(alpha = 0.16f))
                .padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                badge()
                Spacer(Modifier.width(10.dp))
                hint()
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.weight(1f))
                readControl()
            }
        }
        return
    }
    // The banner keeps a fixed height so the answer body below does not shift
    // between formats. The 48dp control fits inside it without vertical padding;
    // the compact row shrinks to 44dp around the 36dp control.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (compact) 44.dp else 56.dp)
            .clip(RoundedCornerShape(if (compact) 8.dp else 10.dp))
            .background(accent.copy(alpha = 0.16f))
            .padding(start = 10.dp, end = if (compact) 6.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        badge()
        Spacer(Modifier.width(if (compact) 8.dp else 10.dp))
        hint()
        Spacer(Modifier.width(if (compact) 8.dp else 10.dp))
        readControl()
    }
}

/** The read state, navigation cue or failure reason shown left of the read icon. */
@Composable
private fun QuizSpeechHint(
    text: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    color: Color = Palette.SecondaryLabel,
) {
    BasicText(
        text,
        style = Type.Caption.copy(
            color = color,
            textAlign = TextAlign.End,
        ),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * A radio ring for single choice and a square for multiple choice. The shape is
 * visible before selection, so the answer format stays readable even when the
 * first option already has focus.
 */
/**
 * PHONE-SEAM: the quiz's type on a tablet. The pad is wide enough to scale the
 * choice question, its options and the review page up without moving a single
 * row or spacer; phones and TVs return 1.0 so their pages stay identical.
 * A landscape tablet has more horizontal room, so it takes the larger step.
 */
@Composable
internal fun tabletQuizFontScale(): Float {
    if (!ProductTraits.isPhone || !phoneIsTablet()) return 1f
    val (width, height) = phoneWindowSize()
    return if (width > height) 1.45f else 1.3f
}

@Composable
private fun QuizOptionMarker(multiple: Boolean, selected: Boolean, focused: Boolean) {
    val accent = if (multiple) Palette.Orange else Palette.Green
    val shape = if (multiple) RoundedCornerShape(5.dp) else CircleShape
    val edge = when {
        selected -> accent
        focused -> Palette.OnFocus
        else -> Palette.SecondaryLabel
    }
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(shape)
            .background(if (selected) accent else Color.Transparent)
            .border(1.5.dp, edge, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            if (multiple) {
                BasicText(
                    "✓",
                    style = Type.Caption.copy(
                        color = Palette.OnFocus,
                        fontWeight = FontWeight.W700,
                    ),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(Palette.OnFocus),
                )
            }
        }
    }
}

@Composable
internal fun QuizOptionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    enabled: Boolean,
    selected: Boolean = false,
    multiple: Boolean = false,
    // PHONE-SEAM: the compact landscape answer hugs its text instead of filling
    // the pane, so a short answer stays a small pill with 8dp side padding and
    // a 36dp floor. TV and portrait keep the full-width 56dp/body row.
    compact: Boolean = false,
    /** "A  " for a choice row; the prefix never carries pinyin. */
    labelPrefix: String = "",
    labelPinyin: List<PinyinSpan> = emptyList(),
    showPinyin: Boolean = false,
    onKey: ((androidx.compose.ui.input.key.KeyEvent) -> Boolean)? = null,
    onFocused: ((Boolean) -> Unit)? = null,
) {
    Pressable(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        focusRequester = focusRequester,
        focusedScale = 1.02f,
        onKey = onKey,
        onFocused = onFocused,
    ) { state ->
        Row(
            modifier = Modifier
                .then(if (compact) Modifier else Modifier.fillMaxWidth())
                .heightIn(min = if (compact) 36.dp else 56.dp)
                .clip(RoundedCornerShape(if (compact) 10.dp else 13.dp))
                .background(
                    when {
                        state.focused -> Palette.Focus
                        selected -> Palette.FillStrong
                        else -> Palette.Fill
                    },
                )
                .padding(
                    horizontal = if (compact) 8.dp else 16.dp,
                    vertical = if (compact) 4.dp else 10.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QuizOptionMarker(
                multiple = multiple,
                selected = selected,
                focused = state.focused,
            )
            Spacer(Modifier.width(if (compact) 6.dp else 10.dp))
            val baseOptionStyle = if (compact) Type.Callout else Type.Body
            val textStyle = baseOptionStyle.copy(
                fontSize = baseOptionStyle.fontSize * tabletQuizFontScale(),
                color = if (state.focused) Palette.OnFocus else Palette.Label,
            )
            if (labelPrefix.isNotEmpty()) {
                BasicText(labelPrefix, style = textStyle)
            }
            QuizRubyText(
                text = label,
                pinyin = labelPinyin,
                style = textStyle,
                // A compact chip measures its own text; the TV and portrait rows
                // stretch the label across the full width.
                modifier = if (compact) Modifier else Modifier.weight(1f),
                enabled = showPinyin,
            )
        }
    }
}

/** A right-edge scroll bar drawn outside the scroll node, so it stays put. */
internal fun Modifier.quizScrollBar(scroll: ScrollState, focused: Boolean): Modifier = drawWithContent {
    drawContent()
    if (scroll.maxValue <= 0) return@drawWithContent
    val track = size.height - 16.dp.toPx()
    if (track <= 0f) return@drawWithContent
    val thumb = (track * size.height / (size.height + scroll.maxValue))
        .coerceAtLeast(12.dp.toPx())
    val top = 8.dp.toPx() + (track - thumb) * scroll.value / scroll.maxValue
    drawRoundRect(
        color = if (focused) Palette.SecondaryLabel else Palette.TertiaryLabel,
        topLeft = Offset(size.width - 7.dp.toPx(), top),
        size = Size(2.5.dp.toPx(), thumb),
        cornerRadius = CornerRadius(1.25.dp.toPx()),
    )
}

/**
 * The post-round report is a positive summary, not a punishment screen. It
 * shows the totals, the round's net score and a warm evaluation; there is no
 * forced wait before the child can start the earned session or go back. The
 * score is gold only when the round actually unlocked time, so a below-threshold
 * round reads as "not enough yet" without turning the whole page negative.
 */
@Composable
private fun QuizReviewScreen(
    session: QuizSession,
    /** The app that opened this round; confirmed for the host only if the session starts. */
    startTarget: String?,
    onComplete: () -> Unit,
    /** The earned session is active; the host opens the target app on its own. */
    onStarted: () -> Unit,
    onDismiss: () -> Unit,
    onExit: () -> Unit,
) {
    val run = session.run ?: return
    val total = session.items.size
    // Every v5+ round settles on the local difficulty table — a cloud pack is
    // only a question source. v6 pays the profile frozen into the session; a
    // v6 record without one (written by an earlier build) falls back to the
    // same v5 engine its settlement used. A cloud pack keeps the per-round cap
    // it froze, matching QuizSettlement.
    val difficultyScoring = session.originSchemaVersion >= 5
    val scoreV6 = if (difficultyScoring && session.originSchemaVersion >= 6) {
        session.rewardProfile?.let {
            QuizScoringV6.score(
                session.items,
                run.submissions,
                it,
                applyCap = QuizChallenge.isCloudSession(session),
            )
        }
    } else {
        null
    }
    val score = if (difficultyScoring && scoreV6 == null) {
        QuizScoring.score(session.items, run.submissions, session.config, applyCap = false)
    } else {
        null
    }
    // The headline is the round's net score, not the granted time: below the
    // unlock threshold the round pays 0 but still has a score to show (for
    // example a 10-minute threshold with a 5-minute net score). Hosted rounds
    // have no local score, so they fall back to the backend's earned minutes.
    // V44: a local report must show exactly what the session will receive, so
    // the same planner that admits the start clamps the displayed value.
    val rawEarnedSeconds = when {
        scoreV6 != null -> scoreV6.earnedSeconds
        score != null -> score.earnedMinutes * 60
        else -> if (run.earnedSeconds > 0) run.earnedSeconds else run.earnedMinutes * 60
    }
    val localGrantedSeconds = if (difficultyScoring) {
        PolicyModeCoordinator.localQuizGrantSeconds(rawEarnedSeconds.toLong())?.toInt()
    } else {
        null
    }
    val scoreMinutes = localGrantedSeconds?.let { it / 60 }
        ?: score?.cappedMinutes
        ?: run.earnedMinutes
    val scoreUnlocked = when {
        scoreV6 != null -> scoreV6.unlockReached
        score != null -> score.unlockReached
        else -> run.earnedMinutes > 0
    } && (localGrantedSeconds == null || localGrantedSeconds > 0)
    val scoreColor = if (
        QuizResultTone.isGold(
            localGrantedSeconds ?: scoreV6?.cappedSeconds ?: scoreMinutes,
            scoreUnlocked,
        )
    ) {
        QuizGold
    } else {
        QuizLoss
    }
    val correct = run.correctCount.coerceIn(0, total)
    val ratio = if (total > 0) correct.toFloat() / total.toFloat() else 0f
    val stars = when {
        ratio >= 1f -> 3
        ratio >= 0.8f -> 2
        else -> 1
    }
    val failed = session.status == QuizSessionStatus.START_FAILED
    val starting = session.status == QuizSessionStatus.STARTING
    val scope = rememberCoroutineScope()
    val actionFocus = remember { FocusRequester() }
    var busy by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    val ready = !busy && !starting && !failed
    // A cloud pack is settled locally like any other round: the same planner
    // decides whether the earned seconds unlock a session.
    val unlocked = localGrantedSeconds?.let { it > 0 }
        ?: (run.earnedMinutes > 0 || run.earnedSeconds > 0)
    // Diagnosis (2026-12-04): one line per report/decision change. When a unified round
    // shows "30 秒" but the button says 返回, this event carries every gate input.
    val actionKey = when {
        failed -> "EXIT"
        busy || starting -> "STARTING"
        unlocked -> "START"
        else -> "RETURN"
    }
    LaunchedEffect(
        session.id,
        session.status,
        run.earnedMinutes,
        run.earnedSeconds,
        localGrantedSeconds,
        scoreUnlocked,
        unlocked,
        actionKey,
    ) {
        PolicyFlowTrace.event(
            "quiz.review.gate",
            "session" to session.id,
            "status" to session.status,
            "originSchema" to session.originSchemaVersion,
            "difficultyScoring" to difficultyScoring,
            "scoreV6" to (scoreV6 != null),
            "score" to (score != null),
            "rawEarnedSeconds" to rawEarnedSeconds,
            "localGrantedSeconds" to localGrantedSeconds,
            "earnedMinutes" to run.earnedMinutes,
            "earnedSeconds" to run.earnedSeconds,
            "scoreMinutes" to scoreMinutes,
            "scoreUnlocked" to scoreUnlocked,
            "unified" to (session.cloudRunUid != null),
            "cloudRunUid" to session.cloudRunUid,
            "action" to actionKey,
        )
    }
    // The reward film hands an unlocked round to its session on its own. The button below
    // already starts early; this only saves the extra press once the film has finished.
    var filmEnded by remember(session.id) { mutableStateOf(false) }
    val errorCode = run.startErrorCode ?: localError
    val gradeTitle = stringResource(
        when {
            ratio >= 1f -> R.string.policy_quiz_report_grade_perfect
            ratio >= 0.8f -> R.string.policy_quiz_report_grade_great
            ratio >= 0.6f -> R.string.policy_quiz_report_grade_good
            else -> R.string.policy_quiz_report_grade_keeper
        },
    )
    val gradeBody = stringResource(
        when {
            ratio >= 1f -> R.string.policy_quiz_report_grade_perfect_body
            ratio >= 0.8f -> R.string.policy_quiz_report_grade_great_body
            ratio >= 0.6f -> R.string.policy_quiz_report_grade_good_body
            else -> R.string.policy_quiz_report_grade_keeper_body
        },
    )

    val finishReview: () -> Unit = {
        if (!busy && !failed) {
            busy = true
            localError = null
            scope.launch {
                val outcome = withContext(Dispatchers.IO) {
                    QuizChallenge.completeReview(targetPackage = startTarget)
                }
                busy = false
                PolicyFlowTrace.event(
                    "quiz.review.outcome",
                    "unified" to QuizChallenge.isCloudSession(session),
                    "action" to actionKey,
                    "earnedMinutes" to run.earnedMinutes,
                    "earnedSeconds" to run.earnedSeconds,
                    "outcome" to outcome.logLabel(),
                )
                when (outcome) {
                    QuizChallenge.ReviewOutcome.Started -> onStarted()
                    QuizChallenge.ReviewOutcome.Cleared -> onComplete()
                    is QuizChallenge.ReviewOutcome.Failed -> localError = outcome.code
                }
            }
        }
    }

    // The report speaks once it has settled. Zero earned minutes gets the
    // neutral line and no celebration sound, so the screen never amplifies a
    // failed round.
    LaunchedEffect(session.id) {
        if (session.status != QuizSessionStatus.SETTLING) return@LaunchedEffect
        delay(180)
        if (unlocked) {
            QuizSfx.play(QuizSfx.Event.SETTLE)
            PolicyVoiceBus.emit(PolicyVoiceCue.QUIZ_SETTLE)
        } else {
            PolicyVoiceBus.emit(PolicyVoiceCue.QUIZ_SETTLE_EMPTY)
        }
    }
    // A STARTING record means the process died between persisting the start and
    // clearing the quiz. completeReview reconciles it: Started/BUSY means the
    // policy session already exists, so the record can be cleared.
    LaunchedEffect(session.id, session.status) {
        if (session.status == QuizSessionStatus.STARTING) {
            withFrameNanos { }
            finishReview()
        }
    }
    // An unlocked report advances by itself once the reward film ends; the button below still
    // offers an early start. The short hold keeps the film's last frame readable. A failed
    // attempt must not loop: the child retries with the button, which shows the reason.
    LaunchedEffect(session.id, unlocked, filmEnded, ready) {
        if (!unlocked || !filmEnded || !ready) return@LaunchedEffect
        if (localError != null) return@LaunchedEffect
        delay(800)
        finishReview()
    }
    LaunchedEffect(ready, failed, busy, starting) {
        if (ready || failed) {
            withFrameNanos { }
            runCatching { actionFocus.requestFocus() }
        }
    }
    BackHandler {
        when {
            // Retrying while the request is in flight would double-submit.
            busy -> Unit
            failed -> onExit()
            // A failed settlement keeps SETTLING for a retry. Back must leave
            // the report instead of repeating the same failing request.
            localError != null -> onDismiss()
            ready -> finishReview()
        }
    }

    // PHONE-SEAM: a portrait phone stacks the header centered and scrolls the card. A
    // rotated phone's window is wide but very short (about 326dp of available height), so
    // the TV's side-by-side card no longer fits: the centered Box clips its bottom edge,
    // and the single action (返回 / 开始计时) is off screen. Landscape phones keep the
    // side-by-side header but tighten the film, gaps and stats, cap the card to the window
    // and scroll as a fallback, so the action stays visible. TV and tablets keep the
    // original card untouched.
    val phoneStacked = ProductTraits.isPhone && !isPhoneWide()
    val phoneLandscape = ProductTraits.isPhone && isPhoneWide() && phoneShortLandscape()
    val (phoneWidth, phoneHeight) = phoneWindowSize()
    val reviewScroll = rememberScrollState()
    Column(
        modifier = when {
            phoneStacked -> Modifier
                .padding(horizontal = 12.dp, vertical = 12.dp)
                .widthIn(max = 880.dp)
                .heightIn(max = phoneHeight - 24.dp)
                .verticalScroll(reviewScroll)
                .liquidGlass(26.dp)
                .padding(horizontal = 20.dp, vertical = 20.dp)
            phoneLandscape -> Modifier
                .padding(horizontal = 12.dp, vertical = 12.dp)
                .widthIn(max = 880.dp)
                .heightIn(max = phoneContentMaxHeight(24.dp))
                .verticalScroll(reviewScroll)
                .liquidGlass(26.dp)
                .padding(horizontal = 20.dp, vertical = 10.dp)
            else -> Modifier
                .widthIn(max = 880.dp)
                .liquidGlass(30.dp)
                .padding(horizontal = 40.dp, vertical = 28.dp)
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (phoneStacked) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                QuizResultVideo(120.dp, onEnded = { filmEnded = true })
                Spacer(Modifier.height(10.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_report_kicker),
                    style = Type.Caption.copy(
                        color = Palette.SecondaryLabel,
                        textAlign = TextAlign.Center,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_result_title),
                    style = Type.LargeTitle.copy(textAlign = TextAlign.Center),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                QuizStarRow(stars, 24.dp)
                Spacer(Modifier.height(10.dp))
                BasicText(
                    gradeTitle,
                    // Praise follows accuracy, not the payout; the score stat
                    // below carries the unlock outcome.
                    style = Type.Title.copy(
                        color = if (failed) Palette.Orange else Palette.Label,
                        textAlign = TextAlign.Center,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                BasicText(
                    gradeBody,
                    style = Type.Body.copy(
                        color = Palette.SecondaryLabel,
                        textAlign = TextAlign.Center,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QuizResultVideo(if (phoneLandscape) 120.dp else 180.dp, onEnded = { filmEnded = true })
                Spacer(Modifier.width(if (phoneLandscape) 16.dp else 26.dp))
                Column(modifier = Modifier.weight(1f)) {
                    BasicText(
                        stringResource(R.string.policy_quiz_report_kicker),
                        style = Type.Caption.copy(color = Palette.SecondaryLabel),
                    )
                    Spacer(Modifier.height(4.dp))
                    BasicText(
                        stringResource(R.string.policy_quiz_result_title),
                        style = Type.LargeTitle,
                    )
                    Spacer(Modifier.height(6.dp))
                    QuizStarRow(stars, 24.dp)
                    Spacer(Modifier.height(10.dp))
                    BasicText(
                        gradeTitle,
                        // Praise follows accuracy, not the payout; the score stat
                        // below carries the unlock outcome.
                        style = Type.Title.copy(color = if (failed) Palette.Orange else Palette.Label),
                    )
                    Spacer(Modifier.height(4.dp))
                    BasicText(
                        gradeBody,
                        style = Type.Body.copy(color = Palette.SecondaryLabel),
                    )
                }
            }
        }
        Spacer(Modifier.height(if (phoneLandscape) 10.dp else 20.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ReportStat(
                label = stringResource(R.string.policy_quiz_report_correct_label),
                value = stringResource(R.string.policy_quiz_report_correct_value, correct, total),
                color = Palette.Label,
                modifier = Modifier.weight(1f),
                compact = phoneLandscape,
            )
            ReportStat(
                // The net score, even when the threshold means none of it is
                // granted. Gold marks an unlocked round; green marks a score
                // that stayed below the line (the threshold hint explains 0
                // granted minutes).
                label = stringResource(R.string.policy_quiz_report_score_label),
                value = when {
                    scoreV6 != null -> quizSecondsText(scoreV6.cappedSeconds)
                    else -> stringResource(R.string.policy_quiz_report_minutes_value, scoreMinutes)
                },
                color = scoreColor,
                modifier = Modifier.weight(1f),
                compact = phoneLandscape,
            )
        }
        if (scoreV6 != null) {
            Spacer(Modifier.height(if (phoneLandscape) 8.dp else 10.dp))
            BasicText(
                if (scoreV6.penaltySeconds > 0) {
                    stringResource(
                        R.string.policy_quiz_report_breakdown_seconds,
                        scoreV6.grossSeconds,
                        scoreV6.penaltySeconds,
                        quizSecondsText(scoreV6.cappedSeconds),
                    )
                } else {
                    stringResource(
                        R.string.policy_quiz_report_breakdown_no_penalty_seconds,
                        scoreV6.grossSeconds,
                        quizSecondsText(scoreV6.cappedSeconds),
                    )
                },
                style = Type.Caption.copy(
                    color = Palette.SecondaryLabel,
                    textAlign = TextAlign.Center,
                ),
            )
            if (scoreV6.netSeconds > scoreV6.cappedSeconds) {
                Spacer(Modifier.height(4.dp))
                BasicText(
                    stringResource(
                        R.string.policy_quiz_report_capped_seconds,
                        quizSecondsText(scoreV6.cappedSeconds),
                    ),
                    style = Type.Caption.copy(
                        color = Palette.SecondaryLabel,
                        textAlign = TextAlign.Center,
                    ),
                )
            }
            if (scoreV6.thresholdSeconds > 0 && !scoreV6.unlockReached) {
                Spacer(Modifier.height(4.dp))
                BasicText(
                    stringResource(
                        R.string.policy_quiz_report_threshold_seconds,
                        quizSecondsText(scoreV6.thresholdSeconds),
                        quizSecondsText(scoreV6.netSeconds),
                    ),
                    style = Type.Caption.copy(
                        color = QuizLoss,
                        textAlign = TextAlign.Center,
                    ),
                )
            }
        } else if (score != null) {
            Spacer(Modifier.height(if (phoneLandscape) 8.dp else 10.dp))
            BasicText(
                if (score.penaltyMinutes > 0) {
                    stringResource(
                        R.string.policy_quiz_report_breakdown,
                        score.grossMinutes,
                        score.penaltyMinutes,
                        score.cappedMinutes,
                    )
                } else {
                    stringResource(
                        R.string.policy_quiz_report_breakdown_no_penalty,
                        score.grossMinutes,
                        score.cappedMinutes,
                    )
                },
                style = Type.Caption.copy(
                    color = Palette.SecondaryLabel,
                    textAlign = TextAlign.Center,
                ),
            )
            if (score.netMinutes > score.cappedMinutes) {
                Spacer(Modifier.height(4.dp))
                BasicText(
                    stringResource(
                        R.string.policy_quiz_report_capped,
                        score.cappedMinutes,
                    ),
                    style = Type.Caption.copy(
                        color = Palette.SecondaryLabel,
                        textAlign = TextAlign.Center,
                    ),
                )
            }
            if (score.thresholdMinutes > 0 && !score.unlockReached) {
                Spacer(Modifier.height(4.dp))
                BasicText(
                    stringResource(
                        R.string.policy_quiz_report_threshold,
                        score.thresholdMinutes,
                        score.netMinutes,
                    ),
                    style = Type.Caption.copy(
                        color = QuizLoss,
                        textAlign = TextAlign.Center,
                    ),
                )
            }
        }
        if (failed && errorCode != null) {
            Spacer(Modifier.height(10.dp))
            BasicText(
                stringResource(
                    R.string.policy_quiz_start_rejected,
                    // The backend's business refusal is already user-facing; a
                    // local code keeps its localized text.
                    run.startErrorMessage ?: rejectText(errorCode),
                ),
                style = Type.Caption.copy(color = Palette.Orange, textAlign = TextAlign.Center),
            )
        } else if (!failed && localError != null) {
            Spacer(Modifier.height(10.dp))
            BasicText(
                stringResource(
                    R.string.policy_quiz_start_rejected,
                    rejectText(localError.orEmpty()),
                ),
                style = Type.Caption.copy(color = Palette.Orange, textAlign = TextAlign.Center),
            )
        }
        Spacer(Modifier.height(if (phoneLandscape) 10.dp else 18.dp))
        LockButton(
            label = when {
                failed -> stringResource(R.string.policy_quiz_exit_confirm)
                // An interrupted start keeps the timer wording while it is reconciled.
                starting -> stringResource(R.string.policy_quiz_review_starting)
                // A plain return keeps its own label while the report is cleared;
                // only an unlocked round is actually starting a timer.
                busy -> if (unlocked) {
                    stringResource(R.string.policy_quiz_review_starting)
                } else {
                    stringResource(R.string.policy_quiz_review_return)
                }
                unlocked -> stringResource(R.string.policy_quiz_review_start)
                else -> stringResource(R.string.policy_quiz_review_return)
            },
            onClick = {
                if (failed) onExit() else finishReview()
            },
            // PHONE-SEAM: the phone card is the full content width, so the single
            // action spans it instead of the TV's 260dp.
            width = if (phoneStacked || phoneLandscape) phoneWidth - 64.dp else 260.dp,
            focusRequester = actionFocus,
            primary = true,
            enabled = failed || ready,
            // The report has a single action; every arrow keeps focus on it.
            onKey = linearDpadFocus(),
        )
    }
}

/** "45 秒" / "1 分 45 秒"; exact minutes reuse the existing minute wording. */
@Composable
private fun quizSecondsText(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    val minutes = safe / 60
    val rest = safe % 60
    return when {
        minutes == 0 -> stringResource(R.string.policy_quiz_report_seconds_value, rest)
        rest == 0 -> stringResource(R.string.policy_quiz_report_minutes_value, minutes)
        else -> stringResource(R.string.policy_quiz_report_minutes_seconds_value, minutes, rest)
    }
}

@Composable
private fun ReportStat(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier,
    /** PHONE-SEAM: a rotated phone's short window tightens the card's vertical padding. */
    compact: Boolean = false,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Palette.Fill)
            .padding(horizontal = 18.dp, vertical = if (compact) 8.dp else 12.dp),
    ) {
        BasicText(
            label,
            style = Type.Caption.copy(color = Palette.SecondaryLabel),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        BasicText(
            value,
            style = Type.Title.copy(color = color),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun QuizStarRow(stars: Int, size: Dp) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(3) { index ->
            QuizSmallStar(size = size, active = index < stars)
        }
    }
}

@Composable
private fun QuizSmallStar(size: Dp, active: Boolean) {
    Canvas(Modifier.size(size)) {
        val radius = this.size.minDimension * 0.48f
        drawPath(
            starPath(center, radius, radius * 0.46f),
            color = if (active) QuizGold else Color.White.copy(alpha = 0.14f),
        )
    }
}

/**
 * Full-screen answer page. The result and the question progress stay fixed;
 * the answer, correct option and explanation form one scrollable body. The
 * continue button always stays on screen, and every D-pad direction reaches
 * it (Up/Down first scroll while there is more to read), but the page never
 * advances by itself: only an explicit OK press on the button confirms.
 */
@Composable
private fun QuizFeedbackPage(
    item: QuizItem,
    submission: QuizSubmission,
    questionNumber: Int,
    total: Int,
    isLast: Boolean,
    /** The final answer closes one group; the next screen is the extra-practice choice. */
    finishGroupLabel: Boolean,
    rewardSeconds: Int,
    penaltySeconds: Int?,
    holdMs: Long,
    showPinyin: Boolean,
    /**
     * A unified QB round: the review page must replay the question's own
     * cloud TTS clip (`part=stem`) and must never synthesize with Bing.
     * Local rounds keep their local Bing prompt.
     */
    cloudAudio: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val scroll = rememberScrollState()
    var busy by remember(item.questionId, submission.answeredAt) { mutableStateOf(false) }
    var error by remember(item.questionId, submission.answeredAt) { mutableStateOf(false) }
    var bodyFocused by remember(item.questionId) { mutableStateOf(false) }
    // The choice review gives the figure whatever height the body has left
    // over after the question text and answer lines, so the picture is as big
    // as the page allows. The prompt section wraps at arbitrary lengths, so it
    // is measured instead of assumed.
    var reviewPromptHeightPx by remember(item.questionId) { mutableIntStateOf(0) }
    val bodyFocus = remember(item.questionId, submission.answeredAt) { FocusRequester() }
    val continueFocus = remember(item.questionId, submission.answeredAt) { FocusRequester() }
    val readFocus = remember(item.questionId, submission.answeredAt) { FocusRequester() }
    // The dictation replay control embedded in the review body. It sits beside
    // the phonetic, so it must be reachable with Up from the body and hand the
    // focus back with Down; otherwise the scrollable body would own every arrow
    // and the remote could never press it.
    val replayFocus = remember(item.questionId, submission.answeredAt) { FocusRequester() }
    val speaking by QuizSpeechPlayer.speaking.collectAsState()
    val speechFailure by QuizSpeechPlayer.failure.collectAsState()
    // A read-aloud or dictation page replays the question's English clip from
    // the same corner button every other kind uses for its read control. The
    // flag colours that icon after a failed load.
    var speechFailed by remember(item.questionId, submission.answeredAt) {
        mutableStateOf(false)
    }
    // PHONE-SEAM: a tablet only scales the choice review's type; every row,
    // spacer and figure keeps its place. Phones and TVs return 1.0.
    val tabletScale = tabletQuizFontScale()
    val reviewBodyStyle = if (tabletScale == 1f) {
        Type.Body
    } else {
        Type.Body.copy(fontSize = Type.Body.fontSize * tabletScale)
    }
    val reviewHeadlineStyle = if (tabletScale == 1f) {
        Type.Headline
    } else {
        Type.Headline.copy(fontSize = Type.Headline.fontSize * tabletScale)
    }
    val reviewLabelStyle = if (tabletScale == 1f) {
        Type.Caption
    } else {
        Type.Caption.copy(fontSize = Type.Caption.fontSize * tabletScale)
    }
    val scrollStep = with(LocalDensity.current) { 84.dp.toPx() }

    val correct = submission.correct
    // A correct answer normally never reaches this page, for any question
    // kind. Only a storage failure on closeFeedback() falls back here, so the
    // round cannot hang blank; do not add a hold to the retry path.
    val readAloud = item.isReadAloud
    val dictation = item.isDictation
    val dictationSpec = item.dictation
    val readAloudSpec = item.readAloud
    val readScore = submission.score
    val readScored = !submission.timedOut && readAloudSpec != null && readScore != null
    val effectiveHoldMs = if (correct) 0L else holdMs
    val holdDeadlineAt = submission.answeredAt + effectiveHoldMs
    var holdRemaining by remember(item.questionId, submission.answeredAt, effectiveHoldMs) {
        mutableStateOf(remainingHoldSeconds(holdDeadlineAt))
    }
    LaunchedEffect(item.questionId, submission.answeredAt, effectiveHoldMs) {
        while (true) {
            val remaining = remainingHoldSeconds(holdDeadlineAt)
            holdRemaining = remaining
            if (remaining == 0) break
            delay(200)
        }
    }
    val selectedReviewIndices = submission.selectedIndices.ifEmpty {
        submission.selectedIndex?.let(::listOf) ?: emptyList()
    }
    val title = stringResource(
        when {
            readAloud && correct -> R.string.policy_quiz_read_correct_title
            readAloud && !submission.timedOut -> R.string.policy_quiz_read_wrong_title
            dictation && correct -> R.string.policy_quiz_dictation_correct_title
            dictation && submission.timedOut -> R.string.policy_quiz_dictation_timeout
            dictation -> R.string.policy_quiz_dictation_wrong_title
            correct -> R.string.policy_quiz_feedback_correct_title
            submission.timedOut -> R.string.policy_quiz_feedback_timeout_title
            else -> R.string.policy_quiz_feedback_wrong_title
        },
    )
    // Read-aloud replaces the generic result sentence with the actual score
    // against the stamped pass line. A missing score is a data error, never a 0.
    val body = if (!readAloud) {
        stringResource(
            when {
                correct -> R.string.policy_quiz_feedback_correct_body
                submission.timedOut -> R.string.policy_quiz_feedback_timeout_body
                else -> R.string.policy_quiz_feedback_wrong_body
            },
        )
    } else if (submission.timedOut) {
        stringResource(R.string.policy_quiz_read_no_score)
    } else if (!readScored) {
        stringResource(R.string.policy_quiz_read_broken)
    } else {
        stringResource(
            if (correct) {
                R.string.policy_quiz_read_score_line
            } else {
                R.string.policy_quiz_read_wrong_score_line
            },
            readScore!!,
            readAloudSpec!!.passScore,
        )
    }

    fun toggleSpeech() {
        if (speaking) {
            QuizSpeechPlayer.stop()
            // Same remembered switch as the question page: a stop always keeps
            // later pages silent, whether this reading was automatic or a
            // manual replay.
            QuizSessionStore.setSpeechAutoRead(false)
        } else {
            // The last toggle wins: a manual replay also restores automatic
            // reading for later pages.
            QuizSessionStore.setSpeechAutoRead(true)
            QuizSpeechPlayer.speakAnswer(context, item, manual = true)
        }
    }

    /**
     * Plays the question's own English clip: the prompt or the dictation word.
     * Automatic playback obeys the shared remembered switch like every other
     * kind; [manual] is the child tapping the corner control.
     */
    fun playEnglishPrompt(manual: Boolean = false) {
        speechFailed = false
        if (readAloud) {
            if (cloudAudio) {
                QuizSpeechPlayer.speakReadAloudPromptCloud(context, item, manual) {
                    speechFailed = true
                }
            } else {
                QuizSpeechPlayer.speakReadAloudPrompt(context, item.prompt, manual) {
                    speechFailed = true
                }
            }
        } else if (dictation) {
            if (cloudAudio) {
                QuizSpeechPlayer.speakDictationPromptCloud(context, item, manual) {
                    speechFailed = true
                }
            } else {
                QuizSpeechPlayer.speakDictationPrompt(context, item.prompt, manual) {
                    speechFailed = true
                }
            }
        }
    }

    /**
     * The corner button on a read-aloud or dictation review. It keeps the
     * shared speech switch every kind uses: a stop silences later pages, a
     * replay restores automatic reading and plays this page manually.
     */
    fun toggleEnglishPrompt() {
        if (speaking) {
            QuizSpeechPlayer.stop()
            QuizSessionStore.setSpeechAutoRead(false)
        } else {
            QuizSessionStore.setSpeechAutoRead(true)
            playEnglishPrompt(manual = true)
        }
    }

    fun close() {
        // Recompute from the clock instead of trusting the last polled state, so
        // a Back press or a late UI frame cannot skip the minimum stay.
        if (busy || remainingHoldSeconds(holdDeadlineAt) > 0) return
        // The next question's reading replaces the answer line; cut it here so
        // the two voices never overlap during the transition.
        QuizSpeechPlayer.stop()
        busy = true
        error = false
        scope.launch {
            val outcome = withContext(Dispatchers.Default) { QuizChallenge.closeFeedback() }
            if (outcome is QuizChallenge.FeedbackOutcome.Failed) {
                busy = false
                // The engine agrees with the same deadline; a boundary race is
                // not a user-visible error, the button simply stays disabled.
                if (outcome.code != "FEEDBACK_HOLD") error = true
            }
        }
    }

    // With extra practice the last answer closes one group, not the round, so
    // its feedback page hands over to the group-end choice on its own once the
    // reading hold ends. Without this the child would have to press a button
    // whose only effect is opening the dialog. Read-aloud is just another
    // question kind and follows the same hand-over as every other answer.
    LaunchedEffect(item.questionId, submission.answeredAt, isLast, finishGroupLabel) {
        if (!isLast || !finishGroupLabel) return@LaunchedEffect
        while (remainingHoldSeconds(holdDeadlineAt) > 0) delay(100)
        close()
    }

    // A dictation or read-aloud review opens on its replay control: hearing the
    // word again is the point of those pages, and Up/Down then shuttle between
    // replay and Continue without the review body sitting between them. Every
    // other kind opens on the explanation, which is what there is to read.
    LaunchedEffect(item.questionId, submission.answeredAt) {
        withFrameNanos { }
        runCatching {
            if (dictation || readAloud) {
                replayFocus.requestFocus()
            } else {
                bodyFocus.requestFocus()
            }
        }
    }
    // Only a wrong or timed-out choice answer reaches this page for reading.
    // The correct answer is never spoken: it would reveal the answer after the
    // child already won. A wrong read-aloud answer replays its model reading
    // once from the corner control; a dictation page never auto-plays here
    // (the child just typed the word).
    LaunchedEffect(item.questionId, submission.answeredAt) {
        when {
            !readAloud && !dictation && !correct ->
                QuizSpeechPlayer.speakAnswer(context, item)
            readAloud && !correct && !submission.timedOut -> playEnglishPrompt()
        }
    }

    // PHONE-SEAM: on a portrait phone the fixed 96dp header cannot hold a wrapping title,
    // the amount and the absolutely placed read control; the hint covered the body line.
    // The phone stacks the same pieces into their own rows at wrap height. TV and wide
    // phones keep the fixed slot and the absolute read control exactly as before.
    val phoneStacked = ProductTraits.isPhone && !isPhoneWide()
    // PHONE-SEAM: a landscape phone is only about 360dp tall, so the stacked
    // review and the practice strip together leave the review almost no room
    // (the clip bar even overflows the page). The read-aloud feedback page
    // alone uses the compact header and splits the body into a review column
    // and a practice rail beside it; portrait and TV keep their layouts.
    val phoneReadAloudLandscape = ProductTraits.isPhone && isPhoneWide() && readAloud
    val phoneContentWidth = phoneWindowSize().first - 64.dp
    val amountText = when {
        correct -> stringResource(
            R.string.policy_quiz_feedback_points_duration,
            durationText(rewardSeconds),
        )
        penaltySeconds != null && penaltySeconds > 0 -> stringResource(
            R.string.policy_quiz_feedback_penalty_duration,
            durationText(penaltySeconds),
        )
        penaltySeconds != null -> stringResource(R.string.policy_quiz_feedback_no_penalty)
        else -> null
    }
    val amountColor = when {
        correct -> QuizGold
        penaltySeconds != null && penaltySeconds > 0 -> QuizLoss
        else -> Palette.SecondaryLabel
    }
    val speechFailureText = when (speechFailure) {
        QuizSpeechFailure.BING -> stringResource(R.string.policy_quiz_speech_bing_failed)
        QuizSpeechFailure.OTHER -> stringResource(R.string.policy_quiz_dictation_audio_failed)
        null -> null
    }
    val speechHintText = speechFailureText ?: if (speaking) {
        stringResource(R.string.policy_quiz_speaking_hint)
    } else {
        // PHONE-SEAM: touch screens point at the speaker button; TV keeps keys.
        stringResource(
            if (ProductTraits.isPhone) {
                R.string.policy_quiz_feedback_scroll_hint_touch
            } else {
                R.string.policy_quiz_feedback_scroll_hint
            },
        )
    }
    // Up from the explanation reaches the read control; Down returns directly to
    // Continue. While the minimum stay is counting down that button is disabled,
    // so fall back to the explanation instead of dropping focus. Every kind
    // shares this one corner control: choice pages read the answer, read-aloud
    // and dictation replay their own English clip from the same spot.
    val speechControl: @Composable () -> Unit = {
        QuizSpeechButton(
            speaking = speaking,
            enabled = !busy,
            focusRequester = if (readAloud || dictation) replayFocus else readFocus,
            previousFocus = null,
            nextFocus = if (!busy && holdRemaining == 0) {
                continueFocus
            } else {
                bodyFocus
            },
            failed = (readAloud || dictation) && speechFailed,
            onClick = if (readAloud || dictation) {
                ::toggleEnglishPrompt
            } else {
                ::toggleSpeech
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 16.dp),
    ) {
        if (phoneStacked) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(
                        stringResource(R.string.policy_quiz_progress, questionNumber, total),
                        style = Type.Caption.copy(color = Palette.SecondaryLabel),
                        modifier = Modifier.weight(1f),
                    )
                    amountText?.let {
                        BasicText(it, style = Type.Title.copy(color = amountColor))
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // The correct-answer mark reuses the published phone app's launcher icon
                    // (an apple with a check); the wrong/timeout mark keeps the drawn face.
                    if (correct) QuizRewardIcon(56.dp) else QuizOopsFace(56.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        BasicText(
                            title,
                            style = Type.Title.copy(
                                // Every review headline — correct, wrong,
                                // timeout, dictation, read-aloud — uses the
                                // quiz-wide correct-answer green (2026-12-10
                                // user rule), so all kinds read alike.
                                color = QuizCorrect,
                            ),
                        )
                        Spacer(Modifier.height(2.dp))
                        BasicText(
                            body,
                            style = Type.Caption.copy(color = Palette.SecondaryLabel),
                        )
                    }
                }
                // Every kind keeps the same hint and corner control: choice pages
                // read the answer, read-aloud and dictation replay the English
                // clip from the identical spot.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Keep the hint beside the icon on both quiz pages; a
                    // failure reason takes its place when speech is silent.
                    QuizSpeechHint(
                        text = speechHintText,
                        color = if (speechFailureText != null) {
                            Palette.Orange
                        } else {
                            Palette.SecondaryLabel
                        },
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                    )
                    Spacer(Modifier.width(10.dp))
                    speechControl()
                }
            }
        } else {
            // Fixed header slot: the read control hangs directly under the
            // reward/penalty line at the same absolute spot as on the question
            // page, so switching pages never moves it.
            // PHONE-SEAM: the landscape read-aloud page spends those 24dp on
            // the review body instead; its header only carries title lines.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (phoneReadAloudLandscape) 72.dp else 96.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // The correct-answer mark reuses the published phone app's launcher icon (an apple
                    // with a check) so the reward the child sees on TV matches the phone app. The
                    // wrong/timeout mark keeps the drawn face.
                    val markSize = if (phoneReadAloudLandscape) 48.dp else 64.dp
                    if (correct) QuizRewardIcon(markSize) else QuizOopsFace(markSize)
                    Spacer(Modifier.width(if (phoneReadAloudLandscape) 12.dp else 16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        BasicText(
                            stringResource(R.string.policy_quiz_progress, questionNumber, total),
                            style = Type.Caption.copy(color = Palette.SecondaryLabel),
                        )
                        Spacer(Modifier.height(2.dp))
                        BasicText(
                            title,
                            style = Type.Title.copy(
                                // Every review headline — correct, wrong,
                                // timeout, dictation, read-aloud — uses the
                                // quiz-wide correct-answer green (2026-12-10
                                // user rule), so all kinds read alike.
                                color = QuizCorrect,
                            ),
                        )
                        Spacer(Modifier.height(2.dp))
                        BasicText(
                            body,
                            style = Type.Caption.copy(color = Palette.SecondaryLabel),
                        )
                    }
                    amountText?.let {
                        BasicText(it, style = Type.Title.copy(color = amountColor))
                    }
                    // The compact landscape read-aloud header is too short for
                    // the absolute corner slot; its control keeps the same
                    // corner inside this row instead.
                    if (phoneReadAloudLandscape) {
                        Spacer(Modifier.width(10.dp))
                        speechControl()
                    }
                }
                // Every kind keeps the same corner control: choice pages read
                // the answer, read-aloud and dictation replay the English clip.
                // The short landscape read-aloud header placed it in the row
                // above.
                if (!phoneReadAloudLandscape) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 48.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Keep the hint beside the icon on both quiz pages, so it no
                        // longer sits alone in the bottom-left corner.
                        QuizSpeechHint(
                            text = speechHintText,
                            color = if (speechFailureText != null) {
                                Palette.Orange
                            } else {
                                Palette.SecondaryLabel
                            },
                            maxLines = if (speechFailureText != null) 2 else 1,
                            modifier = Modifier.widthIn(
                                max = if (speechFailureText != null) 640.dp else 340.dp,
                            ),
                        )
                        Spacer(Modifier.width(10.dp))
                        speechControl()
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Palette.Hairline),
        )
        Spacer(Modifier.height(8.dp))
        // The review body is shared by the vertical page and the landscape
        // read-aloud split; only its outer modifier differs. The viewport
        // height is the height the body itself was given, which the choice
        // layout uses to size the figure; the landscape rail passes 0 because
        // its phone figure keeps the fixed band.
        val reviewBody: @Composable (Modifier, Dp) -> Unit = { reviewModifier, viewportHeight ->
            Column(
                modifier = reviewModifier
                    .clip(RoundedCornerShape(18.dp))
                    .onFocusChanged { bodyFocused = it.isFocused }
                    .focusRequester(bodyFocus)
                    .onKeyEvent { event ->
                        val key = event.nativeKeyEvent.keyCode
                        val arrow = key == NativeKeyEvent.KEYCODE_DPAD_UP ||
                            key == NativeKeyEvent.KEYCODE_DPAD_DOWN ||
                            key == NativeKeyEvent.KEYCODE_DPAD_LEFT ||
                            key == NativeKeyEvent.KEYCODE_DPAD_RIGHT
                        if (!arrow) return@onKeyEvent false
                        if (event.type == KeyEventType.KeyDown) {
                            // Up/Down keep scrolling while there is more to read.
                            // Up at the top reaches the read control (choice) or
                            // the replay control beside the phonetic (dictation
                            // and read-aloud), so the normal scroll path never
                            // hits it by accident; Left/Right and the end of the
                            // page reach continue too.
                            val firstPress = event.nativeKeyEvent.repeatCount == 0
                            when {
                                key == NativeKeyEvent.KEYCODE_DPAD_LEFT ||
                                    key == NativeKeyEvent.KEYCODE_DPAD_RIGHT -> {
                                    if (firstPress) runCatching { continueFocus.requestFocus() }
                                }
                                key == NativeKeyEvent.KEYCODE_DPAD_UP && scroll.value > 0 -> {
                                    scope.launch {
                                        scroll.animateScrollBy(
                                            -scrollStep,
                                            spring(dampingRatio = 1f, stiffness = 500f),
                                        )
                                    }
                                }
                                key == NativeKeyEvent.KEYCODE_DPAD_UP -> {
                                    if (firstPress) {
                                        runCatching {
                                            when {
                                                dictation || readAloud ->
                                                    replayFocus.requestFocus()
                                                else -> readFocus.requestFocus()
                                            }
                                        }
                                    }
                                }
                                key == NativeKeyEvent.KEYCODE_DPAD_DOWN &&
                                    scroll.value < scroll.maxValue -> {
                                    scope.launch {
                                        scroll.animateScrollBy(
                                            scrollStep,
                                            spring(dampingRatio = 1f, stiffness = 500f),
                                        )
                                    }
                                }
                                else -> {
                                    if (firstPress) runCatching { continueFocus.requestFocus() }
                                }
                            }
                        }
                        true
                    }
                    .focusProperties { canFocus = true }
                    .focusable()
                    .quizScrollBar(scroll, bodyFocused)
                    .verticalScroll(scroll)
                    .padding(start = 16.dp, end = 22.dp, top = 6.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (dictation) {
                    // The prompt was never on screen, so this review is the
                    // first time the child sees the spelling. The typed answer
                    // is shown even when it is empty ("not answered"), and the
                    // same teacher clip stays available on every outcome. On
                    // TV and on wide phone/tablet windows the spelling is the
                    // point of the page, so the answer and the model spelling
                    // auto-fit one large line; the portrait phone keeps the
                    // body sizes above. A tablet keeps the large line in
                    // portrait too — the FlowRow's Headline words and 12sp
                    // readings read as footnotes on a 720dp-wide pad body.
                    val tvDictation = !ProductTraits.isPhone ||
                        phoneIsTablet() ||
                        isPhoneWide()
                    val dictationLabelStyle = if (tvDictation) {
                        Type.Caption.copy(fontSize = 14.sp)
                    } else {
                        Type.Caption
                    }
                    // The runtime stores the typed letters only (no spaces, no fixed
                    // punctuation) because that letter run is what gets graded.
                    // The review must not show that glued string: rebuild it
                    // with the prompt's own word spaces and punctuation.
                    val answerText = submission.textAnswer
                        ?.takeIf { it.isNotBlank() }
                        ?.let { QuizDictationText.formatTypedAnswer(item.prompt, it) }
                        ?: stringResource(R.string.policy_quiz_dictation_empty_answer)
                    FeedbackSection(
                        stringResource(R.string.policy_quiz_dictation_your_answer),
                        labelStyle = dictationLabelStyle,
                    ) {
                        if (tvDictation) {
                            QuizFitText(
                                text = answerText,
                                style = Type.Body.copy(
                                    color = if (correct) QuizCorrect else QuizLoss,
                                ),
                                maxFontSize = 32.sp,
                                minFontSize = 10.sp,
                            )
                        } else {
                            BasicText(
                                answerText,
                                style = Type.Body.copy(
                                    color = if (correct) QuizCorrect else QuizLoss,
                                ),
                            )
                        }
                    }
                    // The phonetic hangs under its own word — the same
                    // word→reading pairing the answer page shows under the
                    // letter slots — so the child can tell which reading
                    // belongs to which word. The replay control is the shared
                    // corner button above; the body only carries the reading.
                    val pairWords = remember(item.questionId) {
                        item.prompt.trim().split(Regex("\\s+"))
                            .filter { it.isNotEmpty() }
                    }
                    val pairHints = remember(item.questionId, dictationSpec) {
                        dictationSpec?.let { spec ->
                            QuizDictationText.wordHints(
                                QuizDictationText.slots(item.prompt),
                                spec.phonetic,
                                spec.wordPhonetics,
                            )
                        }.orEmpty()
                    }
                    val paired = pairHints.any { !it.isNullOrBlank() }
                    FeedbackSection(
                        stringResource(R.string.policy_quiz_dictation_correct_answer),
                        labelStyle = dictationLabelStyle,
                    ) {
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                if (paired) {
                                    if (tvDictation) {
                                        DictationWordPairLine(
                                            words = pairWords,
                                            hints = pairHints,
                                        )
                                    } else {
                                        DictationWordPairFlow(
                                            words = pairWords,
                                            hints = pairHints,
                                        )
                                    }
                                } else {
                                    // A prompt without per-word readings (a
                                    // multi-word prompt that only carries the
                                    // phrase-level phonetic) keeps the
                                    // one-line spelling and shows that
                                    // reading below it; no readings at all
                                    // shows the explicit missing marker.
                                    if (tvDictation) {
                                        QuizFitText(
                                            text = item.prompt,
                                            // Green is the quiz-wide "correct
                                            // answer" color, so the model
                                            // spelling stands apart from the
                                            // child's red wrong attempt above.
                                            style = Type.Headline.copy(color = QuizCorrect),
                                            maxFontSize = 56.sp,
                                            minFontSize = 10.sp,
                                        )
                                    } else {
                                        BasicText(
                                            item.prompt,
                                            style = Type.Headline.copy(color = QuizCorrect),
                                        )
                                    }
                                    Spacer(Modifier.height(if (tvDictation) 4.dp else 3.dp))
                                    val fallbackPhonetic =
                                        dictationSpec?.phonetic?.takeIf { it.isNotBlank() }
                                    BasicText(
                                        fallbackPhonetic
                                            ?: stringResource(
                                                R.string.policy_quiz_dictation_phonetic_missing,
                                            ),
                                        style = Type.Body.copy(
                                            color = if (fallbackPhonetic != null) {
                                                Palette.Orange
                                            } else {
                                                Palette.SecondaryLabel
                                            },
                                            fontSize = if (tvDictation) 16.sp else 14.sp,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                    if (dictationSpec != null && dictationSpec.meaning.isNotBlank()) {
                        FeedbackSection(
                            stringResource(R.string.policy_quiz_read_meaning),
                            labelStyle = dictationLabelStyle,
                        ) {
                            // The TV's CJK fallback has no bold face;
                            // the faux-bold pass keeps the translation
                            // legible against the word above it.
                            CjkBoldText(
                                dictationSpec.meaning,
                                style = Type.Body.copy(
                                    color = Palette.SecondaryLabel,
                                    fontSize = if (tvDictation) 18.sp else 14.sp,
                                ),
                            )
                        }
                    }
                } else if (readAloud) {
                    // The prompt and its per-word readings are one block: the
                    // word→phonetic pairing is copied from the dictation
                    // question, and a word without data simply has no reading.
                    // There is deliberately no sentence-level fallback and no
                    // "暂无音标" placeholder. The replay control is the shared
                    // corner button above; only a wrong answer auto-plays the
                    // model reading.
                    FeedbackSection(stringResource(R.string.policy_quiz_read_review_prompt)) {
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ReadAloudWordPairs(
                                prompt = item.prompt,
                                phonetic = readAloudSpec?.phonetic.orEmpty(),
                                wordPhonetics = readAloudSpec?.wordPhonetics.orEmpty(),
                                // Read-aloud is not a spelling question: the words stay white.
                                // Dictation keeps its green correct-spelling
                                // treatment below.
                                wordColor = Palette.Label,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    val meaning = readAloudSpec?.meaning.orEmpty()
                    if (meaning.isNotBlank()) {
                        FeedbackSection(stringResource(R.string.policy_quiz_read_meaning)) {
                            // The TV's CJK fallback has no bold face;
                            // the faux-bold pass keeps the translation
                            // legible against the word above it.
                            CjkBoldText(
                                meaning,
                                style = Type.Body.copy(color = Palette.SecondaryLabel),
                            )
                        }
                    }
                    // The "重听" instruction is not a pronunciation tip: keep
                    // it above the section so the narrated block stays clean.
                    BasicText(
                        stringResource(R.string.policy_quiz_read_tip_listen),
                        style = Type.Body.copy(color = Palette.SecondaryLabel),
                        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                    )
                    // The read-aloud explanation is only "Unit N · meaning"; it
                    // never helped with pronunciation, so this page replaces it
                    // with concrete tips derived from the item's own IPA. Choice
                    // questions keep the normal 解题过程 below.
                    ReadAloudTipsSection(phonetic = readAloudSpec?.phonetic.orEmpty())
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { reviewPromptHeightPx = it.height },
                    ) {
                        FeedbackSection(
                            stringResource(R.string.policy_quiz_review_question),
                            labelStyle = reviewLabelStyle,
                        ) {
                            QuizRubyText(
                                text = item.prompt,
                                pinyin = item.promptPinyin,
                                style = reviewHeadlineStyle,
                                enabled = showPinyin,
                            )
                        }
                    }
                    // Mirror the question page: the answer lines keep the left of the
                    // body and the figure sits to their right, so a short prompt no
                    // longer walls off an empty area beside the image.
                    // PHONE-SEAM: side by side does not fit a portrait phone, so the
                    // figure moves below the answers at the full content width.
                    val answers: @Composable () -> Unit = {
                        FeedbackSection(
                            stringResource(R.string.policy_quiz_review_your_answer),
                            labelStyle = reviewLabelStyle,
                        ) {
                            if (selectedReviewIndices.isEmpty()) {
                                BasicText(
                                    stringResource(R.string.policy_quiz_review_unanswered),
                                    style = reviewBodyStyle.copy(
                                        color = if (correct) QuizCorrect else QuizLoss,
                                    ),
                                )
                            } else {
                                QuizOptionLines(
                                    item = item,
                                    indices = selectedReviewIndices,
                                    style = reviewBodyStyle.copy(
                                        color = if (correct) QuizCorrect else QuizLoss,
                                    ),
                                    showPinyin = showPinyin,
                                )
                            }
                        }
                        FeedbackSection(
                            stringResource(R.string.policy_quiz_review_correct_answer),
                            labelStyle = reviewLabelStyle,
                        ) {
                            // Green is the quiz-wide "correct answer" color, so the
                            // right option stands apart from the child's red wrong
                            // choice instead of blending into the neutral body text.
                            // TV and phone share this page.
                            QuizOptionLines(
                                item = item,
                                indices = item.correctIndices,
                                style = reviewBodyStyle.copy(color = QuizCorrect),
                                showPinyin = showPinyin,
                            )
                        }
                    }
                    if (phoneStacked) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            answers()
                            if (item.visual?.rich != null) {
                                QuizQuestionVisual(
                                    item = item,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(phoneVisualHeight(item, phoneContentWidth)),
                                )
                            }
                        }
                    } else {
                        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                            // TV review layout: the figure takes every dp the
                            // body viewport leaves after the question text,
                            // matching the question page, so the child can
                            // study the picture while the explanation still
                            // scrolls below. The first frame reserves a
                            // one-line prompt and resizes on the next measure.
                            // A tablet window uses the same layout as TV.
                            val tvVisualSize = if ((!ProductTraits.isPhone || phoneIsTablet()) &&
                                item.visual?.rich != null &&
                                viewportHeight > 0.dp
                            ) {
                                val promptHeight = if (reviewPromptHeightPx > 0) {
                                    with(LocalDensity.current) {
                                        reviewPromptHeightPx.toDp()
                                    }
                                } else {
                                    56.dp
                                }
                                val availableHeight = (viewportHeight - 16.dp -
                                    promptHeight - 12.dp).coerceAtLeast(200.dp)
                                quizVisualSize(item, availableHeight, maxWidth)
                            } else {
                                null
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    answers()
                                }
                                if (item.visual?.rich != null) {
                                    if (tvVisualSize != null) {
                                        QuizQuestionVisual(
                                            item = item,
                                            modifier = Modifier
                                                .align(Alignment.Top)
                                                .size(tvVisualSize),
                                        )
                                    } else {
                                        val visualHeight = 200.dp
                                        QuizQuestionVisual(
                                            item = item,
                                            modifier = Modifier
                                                .height(visualHeight)
                                                .width(quizVisualWidth(item, visualHeight)),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (item.listenText.isNotBlank()) {
                        // Listening rounds reveal the transcript only after the server
                        // judged the answer, mirroring the phone feedback page.
                        FeedbackSection(
                            stringResource(R.string.policy_quiz_review_listen_text),
                            labelStyle = reviewLabelStyle,
                        ) {
                            QuizRubyText(
                                text = item.listenText,
                                pinyin = item.listenTextPinyin,
                                style = reviewBodyStyle.copy(color = Palette.SecondaryLabel),
                                enabled = showPinyin,
                            )
                        }
                    }
                    if (item.explanation.isNotBlank()) {
                        FeedbackSection(
                            stringResource(R.string.policy_quiz_review_solution),
                            labelStyle = reviewLabelStyle,
                        ) {
                            QuizRubyText(
                                text = item.explanation,
                                pinyin = item.explanationPinyin,
                                style = reviewBodyStyle.copy(color = Palette.SecondaryLabel),
                                enabled = showPinyin,
                            )
                        }
                    }
                }
            }
        }
        val continueLabel = if (holdRemaining > 0) {
            stringResource(R.string.policy_quiz_feedback_wait, holdRemaining)
        } else {
            stringResource(
                when {
                    isLast && finishGroupLabel -> R.string.policy_quiz_finish_group
                    isLast -> R.string.policy_quiz_view_result
                    else -> R.string.policy_quiz_feedback_continue
                },
            )
        }
        // PHONE-SEAM: a landscape phone cannot fit the review and the practice
        // strip one above the other, so this page alone moves the practice to
        // a rail beside the review. Every other page keeps the vertical flow.
        if (phoneReadAloudLandscape) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                reviewBody(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    // Phone rail: the figure keeps its fixed band here.
                    0.dp,
                )
                Spacer(Modifier.width(20.dp))
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(Palette.Hairline),
                )
                Spacer(Modifier.width(20.dp))
                Column(
                    modifier = Modifier
                        .width(240.dp)
                        .fillMaxHeight(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Center the practice strip while it fits and let it
                    // scroll on a shorter window; the continue action stays
                    // pinned below it either way.
                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        if (!correct) {
                            readAloudSpec?.let { spec ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .verticalScroll(rememberScrollState())
                                        .heightIn(min = maxHeight),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    ReadAloudPracticeBlock(
                                        item = item,
                                        spec = spec,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                    if (error) {
                        BasicText(
                            stringResource(R.string.policy_quiz_error),
                            style = Type.Caption.copy(color = Palette.Orange),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        QuizCompactActionButton(
                            label = continueLabel,
                            onClick = ::close,
                            primary = true,
                            enabled = !busy && holdRemaining == 0,
                            focusRequester = continueFocus,
                            // Up reaches the replay beside the phonetic on
                            // dictation or read-aloud, the same as the stacked
                            // layout; other kinds keep the review body.
                            onKey = linearDpadFocus(
                                previous = bodyFocus,
                                up = if (dictation || readAloud) replayFocus else bodyFocus,
                            ),
                        )
                    }
                }
            }
        } else {
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                reviewBody(
                    Modifier.fillMaxSize(),
                    maxHeight,
                )
            }
            Spacer(Modifier.height(8.dp))
            // The practice strip is append-only: it sits between the scrollable
            // review and the page's own button, never changes the graded round,
            // and stays usable while the child scrolls the tips above.
            if (readAloud && !correct && ProductTraits.isPhone) {
                readAloudSpec?.let { spec ->
                    ReadAloudPracticeBlock(
                        item = item,
                        spec = spec,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
            // PHONE-SEAM: the fixed 300dp button fits the phone content width only when
            // the error line has a row of its own; the phone moves the error above the
            // button and lets the button span the content width.
            if (phoneStacked && error) {
                // The reading cue and hint belong to the read control above;
                // the bottom row only reports a failed continue.
                BasicText(
                    stringResource(R.string.policy_quiz_error),
                    style = Type.Caption.copy(color = Palette.Orange),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
            }
            // The phone read-aloud page hugs its label and stays in the same
            // bottom-right corner, matching the question page and master's phone
            // pages; the fixed-width LockButton remains for TV, wide phones and
            // choice questions.
            if (phoneStacked && (readAloud || dictation)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    QuizCompactActionButton(
                        label = continueLabel,
                        onClick = ::close,
                        primary = true,
                        enabled = !busy && holdRemaining == 0,
                        focusRequester = continueFocus,
                        // Up on dictation or read-aloud reaches the replay
                        // directly; the review body is read through the
                        // replay's own Up.
                        onKey = linearDpadFocus(
                            previous = bodyFocus,
                            up = if (dictation || readAloud) replayFocus else bodyFocus,
                        ),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    // PHONE-SEAM: the single continue action sits in the bottom-right on a
                    // portrait phone too, matching the question page and landscape.
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!phoneStacked) {
                        if (error) {
                            BasicText(
                                stringResource(R.string.policy_quiz_error),
                                style = Type.Caption.copy(color = Palette.Orange),
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                    LockButton(
                        label = continueLabel,
                        onClick = ::close,
                        width = if (phoneStacked) phoneContentWidth else 300.dp,
                        focusRequester = continueFocus,
                        primary = true,
                        enabled = !busy && holdRemaining == 0,
                        // PHONE-SEAM: the phone feedback button, including its countdown
                        // ("N 秒后可继续"), hugs the label instead of being a 300dp bar
                        // with wide empty sides; TV keeps its bar.
                        // Left returns to the explanation; Up goes straight to the
                        // read control on a choice answer and to the replay on a
                        // dictation or read-aloud, so one press is enough.
                        onKey = linearDpadFocus(
                            previous = bodyFocus,
                            up = when {
                                dictation || readAloud -> replayFocus
                                else -> readFocus
                            },
                        ),
                    )
                }
            }
        }
    }
}

/**
 * One option per line so a multiple-choice set stays readable on the TV. The
 * prefix stays outside the ruby so "A" never receives a pinyin annotation; with
 * the switch off this keeps the exact pre-pinyin single-text layout.
 */
@Composable
private fun QuizOptionLines(
    item: QuizItem,
    indices: List<Int>,
    style: TextStyle,
    showPinyin: Boolean,
) {
    if (!showPinyin) {
        BasicText(optionLines(item, indices) ?: "", style = style)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        indices.distinct().forEach { index ->
            val option = item.options.getOrNull(index) ?: return@forEach
            Row(modifier = Modifier.fillMaxWidth()) {
                BasicText(optionLabel(index) + "  ", style = style)
                QuizRubyText(
                    text = option,
                    pinyin = item.optionPinyin.getOrNull(index).orEmpty(),
                    style = style,
                    modifier = Modifier.weight(1f),
                    enabled = true,
                )
            }
        }
    }
}

/** One option per line so a multiple-choice set stays readable on the TV. */
private fun optionLines(item: QuizItem, indices: List<Int>): String? =
    indices.distinct()
        .mapNotNull { index ->
            item.options.getOrNull(index)?.let { option -> optionLabel(index) + "  " + option }
        }
        .joinToString("\n")
        .ifEmpty { null }

/** Ceiling seconds so the countdown never shows 0 before the button is usable. */
private fun remainingHoldSeconds(
    deadlineAt: Long,
    nowMs: Long = System.currentTimeMillis(),
): Int = (((deadlineAt - nowMs).coerceAtLeast(0L) + 999L) / 1000L).toInt()

@Composable
private fun FeedbackSection(
    label: String,
    labelStyle: TextStyle = Type.Caption,
    content: @Composable () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        BasicText(
            label,
            style = labelStyle.copy(color = Palette.SecondaryLabel),
        )
        Spacer(Modifier.height(3.dp))
        content()
    }
}

/** Ceiling for the review's paired spelling: a poster word on a short prompt. */
private const val DictationPairMaxSp = 56f
private const val DictationPairMinSp = 10f
private const val DictationPairHintScale = 0.46f
private const val DictationPairHintMinSp = 12f
private const val DictationPairHintMaxSp = 26f
private const val DictationPairGapDp = 18f

/**
 * The dictation review's paired spelling: every prompt word carries its own
 * phonetic underneath — the same word→reading pairing the answer page hangs
 * under the letter slots — so the child can tell which reading belongs to
 * which word. A word without per-word data shows its word alone. The word
 * size is solved from the measured width of this node, so a phonetic wider
 * than its word still fits: the widest pair decides the line.
 */
@Composable
private fun DictationWordPairLine(
    words: List<String>,
    hints: List<String?>,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val wordStyle = Type.Headline.copy(color = QuizCorrect)
    val hintStyle = Type.Body.copy(color = Palette.Orange)
    BoxWithConstraints(modifier = modifier) {
        val widthPx = constraints.maxWidth
        val bounded = constraints.hasBoundedWidth && widthPx > 0
        // Glyph advances scale linearly with the font size, so one probe per
        // word/hint at 100sp covers every candidate size. Hints that are
        // wider than their word grow the pair, and the solved size keeps the
        // whole line inside the panel.
        val solved = remember(words, hints, widthPx, bounded, measurer, density) {
            val wordWidthPerSp = words.map { word ->
                measurer.measure(
                    AnnotatedString(word),
                    style = wordStyle.copy(fontSize = 100.sp),
                    softWrap = false,
                    maxLines = 1,
                ).size.width / density.density / 100f
            }
            val hintWidthPerSp = hints.map { hint ->
                if (hint.isNullOrBlank()) {
                    0f
                } else {
                    measurer.measure(
                        AnnotatedString(hint),
                        style = hintStyle.copy(fontSize = 100.sp),
                        softWrap = false,
                        maxLines = 1,
                    ).size.width / density.density / 100f
                }
            }
            fun hintSpFor(wordSp: Float): Float =
                (wordSp * DictationPairHintScale)
                    .coerceIn(DictationPairHintMinSp, DictationPairHintMaxSp)
                    .coerceAtMost(wordSp)
            // Both sides of the pair grow monotonically with the word size,
            // so the largest size that still fits is found by bisection.
            fun fits(wordSp: Float): Boolean {
                if (!bounded) return true
                val hintSp = hintSpFor(wordSp)
                var total = (words.size - 1).coerceAtLeast(0) * DictationPairGapDp
                words.indices.forEach { index ->
                    total += maxOf(
                        wordWidthPerSp[index] * wordSp,
                        hintWidthPerSp[index] * hintSp,
                    )
                }
                return total <= (widthPx / density.density) * 0.98f
            }
            var low = DictationPairMinSp
            var high = DictationPairMaxSp
            if (fits(high)) {
                low = high
            } else {
                repeat(24) {
                    val mid = (low + high) / 2f
                    if (fits(mid)) low = mid else high = mid
                }
            }
            low to hintSpFor(low)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(DictationPairGapDp.dp),
            verticalAlignment = Alignment.Top,
        ) {
            words.forEachIndexed { index, word ->
                // Left-aligned pairs keep the word and its reading on the
                // same left edge, so the pair reads as one unit.
                Column(horizontalAlignment = Alignment.Start) {
                    BasicText(
                        word,
                        style = wordStyle.copy(fontSize = solved.first.sp),
                        softWrap = false,
                        maxLines = 1,
                    )
                    val hint = hints.getOrNull(index)?.takeIf { it.isNotBlank() }
                    if (hint != null) {
                        Spacer(Modifier.height(2.dp))
                        BasicText(
                            hint,
                            style = hintStyle.copy(fontSize = solved.second.sp),
                            softWrap = false,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * The portrait phone's pairing: the same word→phonetic columns as
 * [DictationWordPairLine], wrapped between words when the body is narrow.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DictationWordPairFlow(
    words: List<String>,
    hints: List<String?>,
) {
    val wordStyle = Type.Headline.copy(color = QuizCorrect)
    val hintStyle = Type.Caption.copy(
        color = Palette.Orange,
        fontSize = 12.sp,
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        words.forEachIndexed { index, word ->
            Column(horizontalAlignment = Alignment.Start) {
                BasicText(word, style = wordStyle, softWrap = false, maxLines = 1)
                val hint = hints.getOrNull(index)?.takeIf { it.isNotBlank() }
                if (hint != null) {
                    Spacer(Modifier.height(2.dp))
                    BasicText(hint, style = hintStyle, maxLines = 2)
                }
            }
        }
    }
}

/**
 * 发音小技巧 on a wrong read-aloud page: two follow-read steps plus up to
 * three hints derived from the item's IPA. The hints are Chinese learning
 * content (like the bank's meanings); the two step lines are localized. An
 * item without phonetic data (a small part of the bank) keeps just the steps;
 * an unmapped IPA symbol is logged and skipped, never replaced by a made-up
 * tip.
 */
@Composable
private fun ReadAloudTipsSection(phonetic: String) {
    val hints = remember(phonetic) { readAloudPhonemeHints(phonetic) }
    LaunchedEffect(phonetic) { logUnmappedPhonemes(phonetic) }
    FeedbackSection(stringResource(R.string.policy_quiz_read_tips_title)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            hints.forEach { hint -> PronunciationTipLine(hint) }
            PronunciationTipLine(stringResource(R.string.policy_quiz_read_tip_slow))
        }
    }
}

@Composable
private fun PronunciationTipLine(text: String) {
    BasicText(
        "· $text",
        style = Type.Body.copy(color = Palette.SecondaryLabel),
    )
}

/** One correct answer's reward flash, keyed by the time it was answered. */
private data class QuizReward(val answeredAt: Long, val seconds: Int)

/**
 * The reward mark of the published phone app: its launcher icon with the white
 * background cut out, so the apple floats on Aerial's dark surfaces.
 */
@Composable
private fun QuizRewardIcon(size: Dp) {
    Image(
        painter = painterResource(R.drawable.policy_quiz_correct_icon),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = Modifier.size(size),
    )
}

/**
 * Game-style pickup flash for a correct answer: the earned time is the whole
 * reward, so it lands as a large gold number that pops, drifts up and fades
 * out. It takes no focus, so the next question is already live underneath it.
 */
private val QuizRewardTextStyle = Type.LargeTitle.copy(
    // 3× the 26sp LargeTitle: this number is the moment.
    fontSize = 78.sp,
    fontWeight = FontWeight.W900,
    color = QuizGold,
    shadow = Shadow(
        color = Color(0x99FFB300),
        offset = Offset.Zero,
        blurRadius = 24f,
    ),
    textAlign = TextAlign.Center,
)

@Composable
private fun QuizRewardBurst(reward: QuizReward, onDone: () -> Unit) {
    val reduced = LocalReducedMotion.current
    val pop = remember(reward.answeredAt) { Animatable(if (reduced) 1f else 0f) }
    val fade = remember(reward.answeredAt) { Animatable(1f) }
    LaunchedEffect(reward.answeredAt) {
        if (!reduced) {
            pop.animateTo(1f, spring(dampingRatio = 0.48f, stiffness = 460f))
        }
        delay(1100)
        if (!reduced) {
            fade.animateTo(0f, tween(durationMillis = 240, easing = Motion.EaseOut))
        }
        onDone()
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        BasicText(
            stringResource(
                R.string.policy_quiz_feedback_points_duration,
                durationText(reward.seconds),
            ),
            style = QuizRewardTextStyle,
            modifier = Modifier.graphicsLayer {
                alpha = fade.value * pop.value.coerceIn(0f, 1f)
                val scale = 0.58f + 0.42f * pop.value
                scaleX = scale
                scaleY = scale
                translationY = -34.dp.toPx() * pop.value
            },
        )
    }
}

@Composable
private fun QuizOopsFace(size: Dp) {
    Canvas(Modifier.size(size)) {
        val radius = this.size.minDimension * 0.42f
        val c = center
        drawCircle(
            color = Color(0xFF7FA6FF).copy(alpha = 0.14f),
            radius = this.size.minDimension * 0.5f,
            center = c,
        )
        drawCircle(Color(0xFF5E73B8), radius * 0.86f, c)
        drawCircle(
            Color(0xFF5E73B8),
            radius * 0.38f,
            Offset(c.x - radius * 0.52f, c.y - radius * 0.42f),
        )
        drawCircle(
            Color(0xFF5E73B8),
            radius * 0.30f,
            Offset(c.x + radius * 0.52f, c.y - radius * 0.33f),
        )
        drawCircle(
            Color.White.copy(alpha = 0.10f),
            radius * 0.38f,
            Offset(c.x - radius * 0.28f, c.y - radius * 0.44f),
        )
        val eyeY = c.y - radius * 0.12f
        val eyeDx = radius * 0.22f
        val eyeRadius = radius * 0.065f
        drawCircle(Color(0xFF1E2740), eyeRadius, Offset(c.x - eyeDx, eyeY))
        drawCircle(Color(0xFF1E2740), eyeRadius, Offset(c.x + eyeDx, eyeY))
        drawArc(
            color = Color(0xFF1E2740),
            startAngle = 200f,
            sweepAngle = 140f,
            useCenter = false,
            topLeft = Offset(c.x - radius * 0.16f, c.y + radius * 0.22f),
            size = Size(radius * 0.32f, radius * 0.18f),
            style = Stroke(width = radius * 0.06f, cap = StrokeCap.Round),
        )
        // Cool accents only: the wrong/timeout face must not carry the gold
        // that the quiz reserves for earned time.
        drawPath(
            starPath(
                Offset(c.x + radius * 0.86f, c.y - radius * 0.80f),
                radius * 0.22f,
                radius * 0.10f,
            ),
            Color(0xFF8AA6E8),
        )
        drawCircle(
            Color(0xFFD6E0FF).copy(alpha = 0.65f),
            radius * 0.035f,
            Offset(c.x - radius * 0.95f, c.y - radius * 0.58f),
        )
    }
}

private fun starPath(center: Offset, outer: Float, inner: Float): Path {
    val path = Path()
    repeat(10) { index ->
        val radius = if (index % 2 == 0) outer else inner
        val angle = (-PI / 2 + index * PI / 5).toFloat()
        val x = center.x + cos(angle.toDouble()).toFloat() * radius
        val y = center.y + sin(angle.toDouble()).toFloat() * radius
        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    return path
}

@Composable
private fun QuizExitConfirm(
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    keepProgress: Boolean = false,
    busy: Boolean = false,
    error: String? = null,
) {
    val cancelFocus = remember { FocusRequester() }
    val confirmFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { cancelFocus.requestFocus() }
    }
    // PHONE-SEAM: a phone or pad shares one card width and two equal answer pills. The
    // pills used to hug their labels on a touch screen, leaving the exit label floating
    // in a tiny chip; TV keeps its 180/200dp bars.
    val phone = ProductTraits.isPhone
    val (windowWidth, _) = phoneWindowSize()
    val cardWidth = if (phone) {
        minOf(PhoneLayout.dialogMaxWidth, windowWidth - PhoneLayout.overlayMargin * 2)
    } else {
        null
    }
    val actionWidth = if (cardWidth != null) ((cardWidth - 72.dp) - 12.dp) / 2 else 0.dp
    val actionFont = when {
        actionWidth >= 200.dp -> 17.sp
        actionWidth >= 110.dp -> 16.sp
        else -> 15.sp
    }
    val titleStyle = if (phone) Type.Title.copy(fontSize = 24.sp) else Type.Title
    val bodyStyle = if (phone) {
        Type.Body.copy(fontSize = 16.sp, lineHeight = 24.sp)
    } else {
        Type.Body
    }
    val errorStyle = if (phone) {
        Type.Caption.copy(fontSize = 13.sp, lineHeight = 20.sp)
    } else {
        Type.Caption
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f)),
        contentAlignment = Alignment.Center,
    ) {
        Box {
            Column(
                modifier = Modifier
                    .then(
                        if (cardWidth != null) {
                            Modifier.width(cardWidth)
                        } else {
                            Modifier.widthIn(max = 560.dp)
                        },
                    )
                    .liquidGlass(26.dp)
                    .padding(horizontal = 36.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BasicText(
                    stringResource(R.string.policy_quiz_exit_title),
                    style = titleStyle.copy(textAlign = TextAlign.Center),
                )
                Spacer(Modifier.height(8.dp))
                BasicText(
                    stringResource(
                        if (keepProgress) {
                            R.string.policy_quiz_exit_body_keep
                        } else {
                            R.string.policy_quiz_exit_body
                        },
                    ),
                    style = bodyStyle.copy(
                        color = Palette.SecondaryLabel,
                        textAlign = TextAlign.Center,
                    ),
                )
                if (error != null) {
                    Spacer(Modifier.height(12.dp))
                    BasicText(
                        error,
                        style = errorStyle.copy(
                            color = Palette.Red,
                            textAlign = TextAlign.Center,
                        ),
                    )
                }
                Spacer(Modifier.height(20.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LockButton(
                        label = stringResource(R.string.policy_quiz_keep_going),
                        onClick = onCancel,
                        width = if (phone) actionWidth else 180.dp,
                        focusRequester = cancelFocus,
                        primary = true,
                        enabled = !busy,
                        height = 48.dp,
                        labelStyle = if (phone) {
                            Type.Headline.copy(fontSize = actionFont)
                        } else {
                            Type.Headline
                        },
                        compactPill = false,
                        onKey = linearDpadFocus(next = confirmFocus),
                    )
                    LockButton(
                        label = stringResource(
                            when {
                                busy -> R.string.policy_quiz_exit_ending
                                keepProgress -> R.string.policy_quiz_exit
                                else -> R.string.policy_quiz_exit_confirm
                            },
                        ),
                        onClick = onConfirm,
                        width = if (phone) actionWidth else 200.dp,
                        focusRequester = confirmFocus,
                        enabled = !busy,
                        height = 48.dp,
                        labelStyle = if (phone) {
                            Type.Headline.copy(fontSize = actionFont)
                        } else {
                            Type.Headline
                        },
                        compactPill = false,
                        onKey = linearDpadFocus(previous = cancelFocus),
                    )
                }
            }
        }
    }
}

@Composable
private fun rejectText(code: String): String = when (code) {
    "EXPIRED" -> stringResource(R.string.policy_quiz_reason_expired)
    "STORAGE" -> stringResource(R.string.policy_quiz_reason_storage)
    "NOT_READY" -> stringResource(R.string.policy_quiz_reason_not_ready)
    "NOT_AVAILABLE" -> stringResource(R.string.policy_quiz_reason_not_available)
    "RESTING" -> stringResource(R.string.policy_resting_title)
    "OUTSIDE_WINDOW", "WINDOW_END" -> stringResource(R.string.policy_outside_window)
    "NO_TIMED_APPS", "INVALID_SCOPE" -> stringResource(R.string.policy_no_timed_apps_title)
    "SCREEN_OFF" -> stringResource(R.string.policy_quiz_reason_screen)
    "ALREADY_RUNNING" -> stringResource(R.string.policy_quiz_running_title)
    "CACHE_EMPTY", "LOCAL_BANK_EMPTY" -> stringResource(R.string.policy_quiz_reason_cache_empty)
    "NO_LEVELS" -> stringResource(R.string.policy_quiz_reason_no_levels)
    "LEVEL_PAUSED" -> stringResource(R.string.policy_quiz_reason_level_paused)
    "LOCAL_BANK_INSUFFICIENT" -> stringResource(R.string.policy_quiz_reason_cache_insufficient)
    "CACHE_UNAVAILABLE" -> stringResource(R.string.policy_quiz_reason_cache_unavailable)
    "SOURCE_DISABLED" -> stringResource(R.string.policy_quiz_reason_source_disabled)
    "SOURCE_UNSUPPORTED" -> stringResource(R.string.policy_quiz_reason_source_unsupported)
    // These read-aloud messages are full sentences that end with a period for the
    // standalone scoring UI; the start-rejected template appends its own period, so
    // drop the trailing one here to avoid a doubled 「。」.
    "READ_ALOUD_UNSUPPORTED_DEVICE" ->
        stringResource(R.string.policy_quiz_read_unsupported).trimEnd('.', '。')
    "READ_ALOUD_KEY_MISSING" ->
        stringResource(R.string.policy_quiz_read_error_not_configured).trimEnd('.', '。')
    "READ_ALOUD_CONSENT_MISSING" ->
        stringResource(R.string.policy_quiz_read_error_consent).trimEnd('.', '。')
    "READ_ALOUD_BANK_EMPTY" ->
        stringResource(R.string.policy_quiz_read_error_bank_empty).trimEnd('.', '。')
    "DICTATION_UNSUPPORTED_EXTRA" ->
        stringResource(R.string.policy_quiz_dictation_unsupported).trimEnd('.', '。')
    "DICTATION_BANK_EMPTY" ->
        stringResource(R.string.policy_quiz_dictation_error_bank_empty).trimEnd('.', '。')
    else -> stringResource(R.string.policy_quiz_reason_generic)
}
