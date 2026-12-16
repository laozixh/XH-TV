package com.acplus.tv.ui.policy

import android.content.res.Configuration
import android.util.Log
import android.view.KeyEvent as NativeKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.paint
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.acplus.tv.ProductTraits
import com.acplus.tv.R
import com.acplus.tv.policy.media.DictationSequencePackLoader
import com.acplus.tv.policy.media.LocalPackResult
import com.acplus.tv.policy.media.PolicyVideoLibrary
import com.acplus.tv.quiz.DictationDraft
import com.acplus.tv.quiz.QuizChallenge
import com.acplus.tv.quiz.QuizSpeechFailure
import com.acplus.tv.quiz.QuizSpeechPlayer
import com.acplus.tv.ui.components.CjkBoldText
import com.acplus.tv.ui.components.Pressable
import com.acplus.tv.ui.phoneShortLandscape
import com.acplus.tv.ui.theme.Glyph
import com.acplus.tv.ui.theme.GlyphIcon
import com.acplus.tv.ui.theme.LocalReducedMotion
import com.acplus.tv.ui.theme.Palette
import com.acplus.tv.ui.theme.Type
import com.planyourtv.policy.quiz.DictationToken
import com.planyourtv.policy.quiz.QuizDictationText
import com.planyourtv.policy.quiz.QuizItem
import com.planyourtv.quiz.QuizDictationSettings
import com.planyourtv.quiz.QuizSessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The page's own answer states; audio loading and failure live in the audio control. */
private enum class DictationPhase {
    ANSWERING,
    SUBMITTING,
    /** The answer is committed; the runtime replaces this page with feedback. */
    DONE,
}

private const val DICTATION_TAG = "DictationSound"

/**
 * Where focus came from when it left the keyboard or the page action row.
 * Compose's default search is geometric: walking down from a key and back up
 * could land on a neighbour (or on the answer line) instead of the key the
 * child actually left, which reads as a jump. Each slot re-requests the exact
 * control, so the D-pad path retraces the walk instead of guessing.
 *
 * Deliberately not a snapshot state: only key handlers read it, and focus
 * changes must not trigger recomposition.
 */
private class DictationFocusReturn {
    /** The keyboard key that last held focus; Down from the answer line returns to it. */
    var lastKey: (() -> Unit)? = null

    /** Set only when Down leaves the action row; Up from submit returns to that key. */
    var actionKey: (() -> Unit)? = null

    /** Set when a page-row button holds focus; Down from the answer line returns to it. */
    var pageButton: (() -> Unit)? = null

    fun clear() {
        lastKey = null
        actionKey = null
        pageButton = null
    }
}

/**
 * The shared phone/TV English dictation question. The page never shows the word
 * it asks for: the child hears the teacher reading, sees the phonetic and the
 * meaning, and spells the word into per-letter slots. Input comes from the
 * page's own QWERTY keyboard (the remote drives it on TV) and from a physical
 * keyboard; no system IME is ever attached, because a Compose text field would
 * cover half the page. A TV child who hides the on-screen keyboard gets the
 * physical-keyboard layout and keeps that choice per child: Enter submits a
 * typed answer there, while with the on-screen keyboard up it acts as the
 * remote's OK on whichever key holds focus. Space jumps to the next word, and
 * the confirm button stays in the bottom action row beside restore/clear. The
 * remote focus follows the answer's intent: on replay while nothing is typed (one OK
 * press re-hears the word), on the confirm button as soon as the first letter
 * lands (finishing with OK or Enter needs no navigation), and back on replay
 * once every letter is erased. Typing itself needs no focus.
 *
 * The answer shares its size with the meaning and the phonetic on every
 * shell: the TV stacks them as three equal bands across the page, while
 * phone and tablet keep the meaning right above the spelling and hang each
 * word's own reading underneath its slots. On phone and tablet a long
 * prompt wraps between word pairs and, when even the readable floor cannot
 * fit the room the keyboard leaves, the stack scrolls. The answer never
 * splits a word.
 *
 * The answer is graded by [QuizChallenge.answerDictation] with only the typed
 * letters; fixed punctuation and the spaces between words are decoration the
 * child cannot edit. A timeout submits whatever is typed and is always wrong,
 * exactly like every other question kind. Audio is required to hear the word,
 * so a failed load stays visible and retryable instead of being hidden; it
 * never submits on its own, but the countdown keeps running until the child
 * retries or the answer is committed.
 *
 * A unified QB round uses this same page: its pack carries the spelling
 * (`dictation.answerText`), so the slots, local grading and feedback are
 * identical to the local bank. Only the prompt clip differs — [cloudAudio]
 * plays the run's own teacher recording instead of local synthesis.
 */
@Composable
internal fun QuizDictationQuestionPage(
    item: QuizItem,
    questionNumber: Int,
    total: Int,
    deadlineAt: Long,
    rewardSeconds: Int,
    penaltySeconds: Int?,
    cloudAudio: Boolean = false,
    /**
     * How many distinct upcoming answer letters the on-screen keyboard
     * highlights. The frozen rule arrives with the session, so the page does
     * not care whether the rules came from the local Web or the cloud.
     */
    hintLetterCount: Int,
    onExit: () -> Unit,
) {
    val spec = item.dictation
    if (spec == null || !item.answerKnown) {
        // The session boundary rejects a dictation item without its spec, and a
        // unified QB pack must carry the spelling now that grading is local.
        // Reaching this is a corrupt record: say so instead of inventing a word.
        QuizDictationBrokenPage(onExit)
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Read the child's sound setup once per question. The web page's changes apply from the
    // next question.
    val soundConfig = remember(item.questionId) { PolicyVideoLibrary.dictationSound(context) }
    // Prototype path for the unified sequence model: a developer-pushed pack turns every
    // letter into the next phrase of a song. Absent means the normal per-child sound stays
    // in charge; present-but-broken is a visible failure and must not fall back to it.
    // Hashing every clip takes long enough to trip input-dispatch ANR on a slow TV, so the
    // verified load runs on an IO thread. Until it returns the normal sound path stays idle:
    // the child selected the pack, not the built-in ding.
    var localPackResult by remember { mutableStateOf<LocalPackResult?>(null) }
    LaunchedEffect(Unit) {
        localPackResult = withContext(Dispatchers.IO) { DictationSequencePackLoader.load(context) }
    }
    val sequencePack = (localPackResult as? LocalPackResult.Ready)?.pack
    // The prototype pack is a normal selectable key sound in the parent page; it plays only
    // when the child's stored SFX id points at this pack, never as a hidden override.
    val sequenceSelected = sequencePack != null && soundConfig.sfxId == sequencePack.id
    // Start decoding as soon as the pack is selected, not on the first key press. The first
    // letters then already have their clips; loading never runs on the main thread.
    LaunchedEffect(sequenceSelected, sequencePack?.id) {
        val pack = sequencePack ?: return@LaunchedEffect
        if (sequenceSelected) DictationSequenceSession.prepare(context, pack)
    }
    // The guzheng pack is a theme as well as a sound: when it is selected, the matching
    // landscape/portrait artwork sits behind the whole page; other sounds keep the normal
    // background. Null while the pack is absent or still loading, so the page never flashes
    // a theme the child did not choose.
    val themePainter = if (sequenceSelected) {
        val landscape = LocalConfiguration.current.orientation ==
            Configuration.ORIENTATION_LANDSCAPE
        painterResource(
            if (landscape) R.drawable.dictation_theme_landscape
            else R.drawable.dictation_theme_portrait,
        )
    } else {
        null
    }
    // The child's own switch. Off is exactly the page without the added layer: no key sound,
    // no music, no letter hop. The choice is stored per child; a missing identity refuses the
    // write and the current question still flips locally so the child is never trapped by a
    // broken store.
    var soundEnabled by remember(item.questionId) { mutableStateOf(soundConfig.enabled) }
    val dictationSound = remember(soundConfig) { DictationSoundPlayer(context, soundConfig) }
    DisposableEffect(dictationSound) {
        onDispose { dictationSound.release() }
    }
    var draft by remember(item.questionId) { mutableStateOf(DictationDraft(item.prompt)) }
    // The one visual effect: the letter that just landed in a slot hops once. Both the
    // on-screen keys and a physical keyboard go through type(), so the bounce follows either
    // input without reading any bounds or moving the page layout.
    var lastTypedSlot by remember(item.questionId) { mutableIntStateOf(-1) }
    var typeGeneration by remember(item.questionId) { mutableIntStateOf(0) }
    // Per-word phonetic hints under the letter slots. The words are fixed for
    // the question, and a word without data shows nothing.
    val wordHints = remember(item.questionId) {
        QuizDictationText.wordHints(draft.words, spec.phonetic, spec.wordPhonetics)
    }
    // The answer line's word shapes, used only to solve one shared size for
    // the meaning, the spelling and the phonetic (see the phone stack and the
    // TV bands). The words are fixed by the prompt, so typing never changes
    // them.
    val answerShapes = remember(item.questionId) {
        draft.words.map { word ->
            TvWordShape(
                letters = word.tokens.count { it is DictationToken.Letter },
                fixed = word.tokens.count { it is DictationToken.Fixed },
                hint = "",
            )
        }
    }
    var phase by remember(item.questionId) { mutableStateOf(DictationPhase.ANSWERING) }
    var remaining by remember(item.questionId, deadlineAt) {
        mutableLongStateOf(QuizChallenge.remainingSeconds())
    }
    var statusError by remember(item.questionId) { mutableStateOf<Int?>(null) }
    // The corner replay button speaks through the shared quiz player, the
    // same control every other kind puts in that corner. A failed load turns
    // its icon orange, and the reason sits immediately left of the speaker
    // instead of under the phonetic (2026-12-14 user rule).
    val speaking by QuizSpeechPlayer.speaking.collectAsState()
    val speechFailure by QuizSpeechPlayer.failure.collectAsState()
    var speechFailed by remember(item.questionId) { mutableStateOf(false) }
    var speechStarted by remember(item.questionId) { mutableStateOf(false) }
    // Music sits under the teacher's voice: a quiet loop while answering, ducked to about a
    // third of its own level while the prompt speaks, and silent before the first frame.
    val musicTargetGain = if (!soundEnabled || phase != DictationPhase.ANSWERING) {
        0f
    } else {
        (soundConfig.volume / 100f) * 0.4f * if (speaking) 0.3f else 1f
    }
    val musicGain by animateFloatAsState(
        targetValue = musicTargetGain,
        animationSpec = tween(durationMillis = if (speaking) 180 else 200),
        label = "dictation-music-gain",
    )
    LaunchedEffect(dictationSound, musicGain) {
        dictationSound.setMusicGain(musicGain)
    }
    LaunchedEffect(dictationSound, soundEnabled, phase) {
        dictationSound.setMusicActive(
            soundEnabled && phase == DictationPhase.ANSWERING,
        )
    }
    val musicActiveNow by rememberUpdatedState(
        soundEnabled && phase == DictationPhase.ANSWERING,
    )
    DisposableEffect(lifecycle, dictationSound) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> dictationSound.setMusicActive(false)
                Lifecycle.Event.ON_START -> dictationSound.setMusicActive(musicActiveNow)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // A TV child who hides the page keyboard answers with a physical one:
    // remember that per child, so every later question and restart keeps the
    // physical-keyboard layout. Phone always opens with its keyboard.
    var keyboardVisible by remember(item.questionId) {
        mutableStateOf(ProductTraits.isPhone || !QuizDictationSettings.keyboardHidden())
    }
    // PHONE-SEAM: the phone layout is touch-first, so nothing holds a control's
    // focus when the page opens — a TV remote's focus plate would be noise for
    // a finger. A physical keyboard drives the same focus model as the remote
    // once one of its keys arrives: arrows walk the on-screen keys, Enter is
    // the focused control's select, and finishing the word parks on Confirm.
    // Touch alone never turns this on, so the touch layout stays plate-free.
    var hardwareKeys by remember { mutableStateOf(false) }
    val inputFocusEnabled = !ProductTraits.isPhone || hardwareKeys
    val rootFocus = remember { FocusRequester() }
    val firstKeyFocus = remember { FocusRequester() }
    val showKeyboardFocus = remember { FocusRequester() }
    val replayFocus = remember { FocusRequester() }
    val submitFocus = remember { FocusRequester() }
    // The page-row clear button exists only with the on-screen keyboard
    // hidden; it still needs a target so Down/Up retrace instead of jumping.
    val hiddenClearFocus = remember { FocusRequester() }
    val exitFocus = remember { FocusRequester() }
    // The answer line is a focus target of its own on TV: Left/Right move the
    // caret there so a middle letter can be corrected without retyping the
    // tail. Touch screens park the caret by tapping a slot instead.
    val answerFocus = remember { FocusRequester() }
    var answerFocused by remember(item.questionId) { mutableStateOf(false) }
    // Retraces the vertical walk between the keyboard, the answer line and the
    // page action row; see [DictationFocusReturn].
    val focusReturn = remember(item.questionId) { DictationFocusReturn() }
    // A keyboard toggle hides or shows whole focus rows: a remembered key from
    // the other layout would send the next Down to a control that is gone.
    LaunchedEffect(keyboardVisible) { focusReturn.clear() }

    fun setKeyboardVisible(visible: Boolean) {
        keyboardVisible = visible
        if (!ProductTraits.isPhone) QuizDictationSettings.setKeyboardHidden(!visible)
    }

    /** Flips the child's own sound switch and persists it for every later question. */
    fun toggleDictationSound() {
        val next = !soundEnabled
        soundEnabled = next
        if (!PolicyVideoLibrary.setDictationSoundEnabled(context, next)) {
            Log.e(DICTATION_TAG, "could not persist the child's dictation sound switch")
        }
    }

    /**
     * Plays the question's English clip: the run's own teacher recording on a
     * unified QB round, the synthetic reading otherwise.
     */
    fun playPromptAudio(manual: Boolean = false) {
        speechFailed = false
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

    /**
     * The corner replay keeps the shared speech switch every quiz page uses:
     * a stop silences later pages, a replay restores automatic reading. The
     * replay itself is manual, so it sounds even while automatic reading is
     * off; the entry effect stays silent in that state (2026-12-10 user rule).
     */
    fun togglePromptAudio() {
        if (speaking) {
            QuizSpeechPlayer.stop()
            QuizSessionStore.setSpeechAutoRead(false)
        } else {
            QuizSessionStore.setSpeechAutoRead(true)
            playPromptAudio(manual = true)
        }
    }

    fun hasInput(): Boolean = draft.hasInput()

    fun type(letter: Char) {
        if (phase != DictationPhase.ANSWERING) return
        val slot = draft.cursor
        val next = draft.typeLetter(letter)
        // A full word or a caret past the last slot changes nothing and must stay silent:
        // the cue means "this press produced a letter", never "you touched a key".
        if (next === draft) return
        draft = next
        if (soundEnabled) {
            // Both the on-screen keys and a physical keyboard call type(), so both get one
            // key sound.
            lastTypedSlot = slot
            typeGeneration++
            when {
                sequenceSelected -> DictationSequenceSession.play(
                    context = context,
                    pack = sequencePack,
                    masterVolume = soundConfig.volume,
                    ducked = speaking,
                )
                else -> dictationSound.playLetter(
                    pitchIndex = next.letterIndexInWord(slot),
                    masterVolume = soundConfig.volume,
                    ducked = speaking,
                )
            }
        }
    }

    fun backspace() {
        if (phase != DictationPhase.ANSWERING) return
        draft = draft.backspace()
    }

    fun jumpToNextWord() {
        if (phase != DictationPhase.ANSWERING) return
        draft = draft.jumpToNextWord()
    }

    fun clear() {
        if (phase != DictationPhase.ANSWERING) return
        draft = draft.clear()
    }

    fun submit(timedOut: Boolean) {
        if (phase != DictationPhase.ANSWERING) return
        val text = draft.answer()
        // An empty normal submit stays on the page; a timeout with nothing
        // typed is still committed, because running out of time is an answer.
        if (!timedOut && text.isEmpty()) return
        phase = DictationPhase.SUBMITTING
        statusError = null
        QuizSpeechPlayer.stop()
        // The verdict is deterministic from the known spelling, so its cue plays
        // before storage, exactly like every other locally judged question.
        announceAnswer(
            correct = !timedOut && QuizDictationText.isMatch(item.prompt, text),
            timedOut = timedOut,
        )
        scope.launch {
            val outcome = withContext(Dispatchers.Default) {
                QuizChallenge.answerDictation(
                    textAnswer = text,
                    timedOut = timedOut,
                    answeredAt = System.currentTimeMillis(),
                )
            }
            when (outcome) {
                is QuizChallenge.AnswerOutcome.Answered -> {
                    phase = DictationPhase.DONE
                }
                is QuizChallenge.AnswerOutcome.Failed -> {
                    phase = DictationPhase.ANSWERING
                    statusError = R.string.policy_quiz_error
                }
            }
        }
    }

    fun leave() {
        if (phase == DictationPhase.SUBMITTING) return
        QuizSpeechPlayer.stop()
        onExit()
    }

    /**
     * Parks focus where the TV's key model would put it once a hardware key
     * drives the page: the first letter while the on-screen keyboard is up and
     * the word is unfinished, Confirm once it is finished, and replay (or
     * Confirm with something typed) in the physical-keyboard layout.
     */
    fun parkHardwareFocus() {
        runCatching {
            when {
                !keyboardVisible -> (if (hasInput()) submitFocus else replayFocus).requestFocus()
                phase != DictationPhase.ANSWERING -> Unit
                draft.isComplete() -> submitFocus.requestFocus()
                else -> firstKeyFocus.requestFocus()
            }
        }
    }

    fun handlePhysicalKey(event: KeyEvent): Boolean {
        val native = event.nativeKeyEvent
        // PHONE-SEAM: the first hardware key switches the touch layout over to
        // the TV's focus model and parks focus where the TV would have put it.
        // A direction/select press is swallowed here: it was routed to the page
        // root, not to the control it just focused, so letting it through would
        // either do nothing or ride the default focus search. Every later press
        // reaches the focused control through the normal path (Enter = its
        // select, arrows = the keyboard's row walk).
        if (ProductTraits.isPhone && !hardwareKeys && event.type == KeyEventType.KeyDown) {
            hardwareKeys = true
            parkHardwareFocus()
            when (native.keyCode) {
                NativeKeyEvent.KEYCODE_DPAD_UP, NativeKeyEvent.KEYCODE_DPAD_DOWN,
                NativeKeyEvent.KEYCODE_DPAD_LEFT, NativeKeyEvent.KEYCODE_DPAD_RIGHT,
                NativeKeyEvent.KEYCODE_DPAD_CENTER, NativeKeyEvent.KEYCODE_ENTER,
                NativeKeyEvent.KEYCODE_NUMPAD_ENTER -> return true
            }
        }
        // Enter is the focused control's select key, exactly like the
        // remote's OK: on a letter it types that letter, on backspace/clear/
        // show/hide it acts, on a caret key it moves the caret, and on the
        // confirm button it submits. The page never turns Enter into a submit
        // of its own, so whichever button holds the focus keeps its meaning
        // (2026-12-12 user rule). Space, Backspace, Escape and letters remain
        // page-level typing shortcuts.
        if (native.keyCode == NativeKeyEvent.KEYCODE_ENTER ||
            native.keyCode == NativeKeyEvent.KEYCODE_NUMPAD_ENTER
        ) {
            return false
        }
        // Key-up is consumed for keys the page acted on at key-down, so a
        // hardware key never falls through to a focused button's own click.
        if (event.type == KeyEventType.KeyUp) {
            return isDictationPhysicalKey(native)
        }
        if (event.type != KeyEventType.KeyDown) return false
        when (native.keyCode) {
            NativeKeyEvent.KEYCODE_DEL -> backspace()
            // Same word jump as the on-screen space key; a no-op for a
            // single-word prompt.
            NativeKeyEvent.KEYCODE_SPACE -> if (native.repeatCount == 0) jumpToNextWord()
            NativeKeyEvent.KEYCODE_ESCAPE -> if (native.repeatCount == 0) leave()
            else -> {
                val letter = physicalLetter(native) ?: return false
                if (native.repeatCount == 0) type(letter)
            }
        }
        return true
    }

    /**
     * TV remote while the answer line holds focus: Left/Right move the caret,
     * so any slot can be corrected in place; Up returns to the replay control
     * and Down returns to the keyboard (or the page row while it is hidden).
     */
    fun handleAnswerKey(event: KeyEvent): Boolean {
        if (phase != DictationPhase.ANSWERING) return false
        val code = event.nativeKeyEvent.keyCode
        if (code != NativeKeyEvent.KEYCODE_DPAD_LEFT &&
            code != NativeKeyEvent.KEYCODE_DPAD_RIGHT &&
            code != NativeKeyEvent.KEYCODE_DPAD_UP &&
            code != NativeKeyEvent.KEYCODE_DPAD_DOWN
        ) {
            return false
        }
        // Consume the matching key-up too, so the default focus search never
        // double-moves after a handled key-down.
        if (event.type != KeyEventType.KeyDown) return true
        if (event.nativeKeyEvent.repeatCount > 0) return true
        when (code) {
            NativeKeyEvent.KEYCODE_DPAD_LEFT -> draft = draft.moveCursor(-1)
            NativeKeyEvent.KEYCODE_DPAD_RIGHT -> draft = draft.moveCursor(1)
            NativeKeyEvent.KEYCODE_DPAD_UP -> runCatching { replayFocus.requestFocus() }
            NativeKeyEvent.KEYCODE_DPAD_DOWN -> {
                // Retrace, not re-search: return to the key or page button
                // that sent focus up here; a fresh page parks on Q / 键盘.
                val restore = if (keyboardVisible) {
                    focusReturn.lastKey
                } else {
                    focusReturn.pageButton
                }
                if (restore != null) {
                    restore.invoke()
                } else {
                    runCatching {
                        (if (keyboardVisible) firstKeyFocus else showKeyboardFocus)
                            .requestFocus()
                    }
                }
            }
        }
        return true
    }

    BackHandler { leave() }
    DisposableEffect(item.questionId) {
        onDispose { QuizSpeechPlayer.stop() }
    }

    LaunchedEffect(item.questionId, deadlineAt) {
        remaining = QuizChallenge.remainingSeconds()
        while (isActive) {
            val left = QuizChallenge.remainingSeconds()
            remaining = left
            if (left <= 0L) {
                if (phase == DictationPhase.ANSWERING) submit(timedOut = true)
                break
            }
            delay(1_000)
        }
    }
    // Hardware keys need a focused node in the composition; the root preview
    // then sees every key before any focused key button does. A TV has no
    // pointer, and the remote focus follows the answer's intent so no
    // navigation is wasted: the first letter typed (with the on-screen
    // keyboard hidden) parks it on the confirm button, every letter erased
    // parks it back on replay, and a fresh question starts on replay — one OK
    // press hears the word, one more after typing confirms. The on-screen
    // keyboard layout always starts on the first letter, and the phase is a
    // key so a failed submit that leaves this page up restores the focus
    // instead of stranding the physical keyboard.
    // The word is heard once when the question appears, like before the
    // control moved to the corner: the child cannot answer without it, and a
    // later replay comes from that button. Automatic playback follows the
    // shared remembered switch exactly like the choice page: once the child
    // stops the reading, later questions stay silent until the corner control
    // is tapped again (2026-12-10 user rule).
    LaunchedEffect(item.questionId) {
        if (!speechStarted) {
            speechStarted = true
            playPromptAudio()
        }
    }
    LaunchedEffect(item.questionId) {
        if (!ProductTraits.isPhone) return@LaunchedEffect
        withFrameNanos { }
        runCatching { rootFocus.requestFocus() }
    }
    // The visible keyboard parks on its first letter when it appears. It is
    // deliberately not keyed on the draft: typing on the on-screen keys must
    // leave the focus on the key the child is pressing, not yank it back to q
    // after the first letter. Once every letter slot is filled, the answer
    // cannot take more typing, so the remote parks on Confirm and one OK
    // press submits without a trip through the keyboard.
    LaunchedEffect(item.questionId, keyboardVisible, phase, inputFocusEnabled) {
        if (!inputFocusEnabled || !keyboardVisible) return@LaunchedEffect
        withFrameNanos { }
        runCatching { firstKeyFocus.requestFocus() }
    }
    LaunchedEffect(item.questionId, keyboardVisible, phase, draft.isComplete(), inputFocusEnabled) {
        if (!inputFocusEnabled || !keyboardVisible) return@LaunchedEffect
        if (phase != DictationPhase.ANSWERING || !draft.isComplete()) return@LaunchedEffect
        // Only a caret parked past the last slot means the child just finished
        // typing through the word; completing the set while correcting a
        // middle slot must not pull focus off the answer line.
        if (draft.cursor != draft.letterCount) return@LaunchedEffect
        withFrameNanos { }
        runCatching { submitFocus.requestFocus() }
    }
    LaunchedEffect(item.questionId, keyboardVisible, phase, hasInput(), inputFocusEnabled) {
        if (!inputFocusEnabled || keyboardVisible) return@LaunchedEffect
        withFrameNanos { }
        runCatching {
            if (hasInput()) submitFocus.requestFocus() else replayFocus.requestFocus()
        }
    }

    // Keys for the next [hintLetterCount] distinct answer letters. The window
    // follows the caret, so correcting a middle letter highlights what typing
    // there will produce. It is display-only: grading never reads this set.
    val hintLetters = if (phase == DictationPhase.ANSWERING) {
        QuizDictationText.hintLetters(item.prompt, draft.cursor, hintLetterCount)
    } else {
        emptySet()
    }

    val keyboard: @Composable (Modifier, Boolean) -> Unit = { modifier, compact ->
        DictationKeyboard(
            compact = compact,
            enabled = phase == DictationPhase.ANSWERING,
            multiWord = draft.words.count { word ->
                word.tokens.any { it is DictationToken.Letter }
            } > 1,
            hintLetters = hintLetters,
            onLetter = ::type,
            onBackspace = ::backspace,
            onWordJump = ::jumpToNextWord,
            onClear = ::clear,
            onCursorLeft = { draft = draft.moveCursor(-1) },
            onCursorRight = { draft = draft.moveCursor(1) },
            onHide = { setKeyboardVisible(false) },
            soundEnabled = soundEnabled,
            onToggleSound = ::toggleDictationSound,
            modifier = modifier,
            firstKeyFocus = if (inputFocusEnabled) firstKeyFocus else null,
            // Up from the top letter row reaches the answer line above the
            // keyboard, where Left/Right move the caret; Up again reaches the
            // replay control. The grid itself only owns its row moves.
            upFocus = if (inputFocusEnabled) answerFocus else null,
            // Down from the action row lands on the submit button and Up
            // there returns to the same key, so the walk is retraceable in
            // both layouts (TV, phone portrait, phone/tablet side keyboard).
            downFocus = submitFocus,
            keyFocused = { restore ->
                focusReturn.lastKey = restore
                focusReturn.actionKey = null
                focusReturn.pageButton = null
            },
            actionRowDown = { restore -> focusReturn.actionKey = restore },
        )
    }
    val activeSlot = if (phase == DictationPhase.ANSWERING) draft.cursor else -1
    // A short landscape window has no room for the prompt stack and the
    // keyboard stacked; a phone in short landscape splits them side by side
    // instead. Portrait and tall windows keep the vertical flow. A TV is
    // always wide, but it has the room underneath the answer line, so its
    // keyboard spans the full width below the stack.
    val wide = !ProductTraits.isPhone || phoneShortLandscape()
    // A TV child who hid the on-screen keyboard is answering with a physical
    // keyboard: the page becomes one centered column and the answer keeps the
    // widest, largest line the page can give it. Restore/clear/confirm stay in
    // the bottom row (exit lives beside the progress line). Enter still submits
    // a typed answer from any focused node; with nothing typed it reaches that
    // node instead.
    val physicalKeyboardLayout = wide && !ProductTraits.isPhone && !keyboardVisible

    Column(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (themePainter != null) {
                    Modifier
                        .paint(themePainter, contentScale = ContentScale.Crop)
                        // A light scrim keeps the answer line and keyboard readable over
                        // the bright guzheng strings without hiding the artwork.
                        .background(Color.Black.copy(alpha = 0.18f))
                } else {
                    Modifier
                },
            )
            // A full-screen focusable TV root would swallow D-pad searches.
            // The root still previews physical keys from any focused key.
            .then(
                if (ProductTraits.isPhone) {
                    Modifier.focusRequester(rootFocus).focusable()
                } else {
                    Modifier
                },
            )
            .onPreviewKeyEvent { event -> handlePhysicalKey(event) }
            .padding(horizontal = 32.dp, vertical = 16.dp),
    ) {
        QuizHeaderBar(
            questionNumber = questionNumber,
            total = total,
            remaining = remaining,
            hint = when {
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
            exitEnabled = phase != DictationPhase.SUBMITTING,
            onExit = ::leave,
            exitFocusRequester = if (inputFocusEnabled) exitFocus else null,
            exitOnKey = if (inputFocusEnabled) {
                linearDpadFocus(next = replayFocus)
            } else {
                null
            },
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
                    stringResource(R.string.policy_quiz_dictation_title),
                    style = Type.Headline.copy(
                        color = Palette.Orange,
                        fontSize = if (ProductTraits.isPhone) 15.sp else 20.sp,
                    ),
                )
                Spacer(Modifier.width(10.dp))
                // A silent speaker explains itself right beside the corner
                // control; the ordinary hint yields the row to it.
                if (failureHint != null) {
                    BasicText(
                        failureHint,
                        style = Type.Caption.copy(
                            color = Palette.Orange,
                            fontSize = if (ProductTraits.isPhone) 11.sp else 14.sp,
                            textAlign = TextAlign.End,
                        ),
                        maxLines = 2,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    BasicText(
                        stringResource(R.string.policy_quiz_dictation_hint),
                        style = Type.Caption.copy(
                            color = Palette.SecondaryLabel,
                            fontSize = if (ProductTraits.isPhone) 11.sp else 14.sp,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.width(10.dp))
                // The replay lives in the same corner as every other quiz
                // kind's read control, on phone, tablet and TV alike.
                QuizSpeechButton(
                    speaking = speaking,
                    enabled = phase != DictationPhase.SUBMITTING,
                    focusRequester = if (inputFocusEnabled) replayFocus else null,
                    // Left is a dead end at this corner, so it also parks on
                    // the answer line; Right and Down do the same.
                    previousFocus = if (inputFocusEnabled) answerFocus else null,
                    // Down/Right parks on the answer line. Left/Right move
                    // the caret there; Down again reaches the keyboard (or
                    // the page row while it is hidden), so the replay is not
                    // a dead end and the on-screen keyboard stays reachable.
                    nextFocus = if (inputFocusEnabled) answerFocus else null,
                    upFocus = if (inputFocusEnabled) exitFocus else null,
                    compact = ProductTraits.isPhone,
                    failed = speechFailed,
                    onClick = ::togglePromptAudio,
                )
            }
        }

        val statusLine: @Composable () -> Unit = {
            // Only submit errors stay under the card: a failed clip explains
            // itself next to the corner speaker, not below the phonetic.
            val text = statusError?.let { stringResource(it) } ?: ""
            if (text.isNotEmpty()) {
                BasicText(
                    text,
                    style = Type.Caption.copy(
                        color = Palette.Orange,
                        fontSize = if (ProductTraits.isPhone) 11.sp else 15.sp,
                        textAlign = TextAlign.Center,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // A TV sees these pills from the couch, so they grow with the rest of
        // the page; the phone keeps the compact 40dp row.
        val actionHeight = if (ProductTraits.isPhone) 40.dp else 48.dp
        val actionLabelStyle = if (ProductTraits.isPhone) {
            Type.Callout
        } else {
            Type.Callout.copy(fontSize = 16.sp)
        }
        // Up from the bottom row returns to the answer line, where the
        // caret can be moved before going back down to type. Other directions
        // keep their default focus navigation across the row.
        // Vertical keys on the page action row. Up retraces the walk: with the
        // on-screen keyboard up it returns to the action key that sent focus
        // down (or to the answer line after the auto-park on submit); with the
        // keyboard hidden it returns to the answer line. Down is the bottom
        // edge of the page, so it stays put instead of letting the default
        // search jump to an unrelated control.
        val pageActionKey: (KeyEvent) -> Boolean = { event ->
            when (event.nativeKeyEvent.keyCode) {
                NativeKeyEvent.KEYCODE_DPAD_DOWN -> true
                NativeKeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.type != KeyEventType.KeyDown ||
                        event.nativeKeyEvent.repeatCount > 0
                    ) {
                        true
                    } else {
                        val restore = if (keyboardVisible) focusReturn.actionKey else null
                        when {
                            restore != null -> restore.invoke()
                            inputFocusEnabled ->
                                runCatching { answerFocus.requestFocus() }
                            // A touch-only phone keeps the answer line out of
                            // the focus walk; Up still falls back into the
                            // keyboard while it is up.
                            keyboardVisible -> focusReturn.lastKey?.invoke()
                        }
                        true
                    }
                }
                else -> false
            }
        }
        // The show-keyboard button keeps ordinary horizontal movement; the
        // sound switch now lives on the keyboard action row. Up still retraces
        // the walk through [pageActionKey].
        val showKeyboardActionKey: (KeyEvent) -> Boolean = pageActionKey
        val submitAction: @Composable () -> Unit = {
            QuizCompactActionButton(
                label = stringResource(R.string.policy_quiz_confirm_answer),
                onClick = { submit(timedOut = false) },
                primary = true,
                enabled = hasInput() && phase == DictationPhase.ANSWERING,
                // The focus effect above parks the remote here as soon as the
                // physical keyboard produces the first letter.
                focusRequester = submitFocus,
                onFocused = { focused ->
                    if (focused && !keyboardVisible) {
                        focusReturn.pageButton = {
                            runCatching { submitFocus.requestFocus() }
                        }
                    }
                },
                onKey = pageActionKey,
                height = actionHeight,
                labelStyle = actionLabelStyle,
            )
        }

        val actions: @Composable () -> Unit = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // With the on-screen keyboard hidden the page answers from the
                // physical keyboard; the reminder rides the action row on the
                // left, level with the buttons it describes, instead of
                // floating under the answer line.
                if (physicalKeyboardLayout) {
                    BasicText(
                        stringResource(R.string.policy_quiz_dictation_physical_hint),
                        style = Type.Caption.copy(
                            color = Palette.SecondaryLabel,
                            fontSize = 15.sp,
                        ),
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                    )
                } else {
                    // Keeps the existing right-aligned buttons where they are.
                    Spacer(Modifier.weight(1f))
                }
                if (!keyboardVisible) {
                    QuizCompactActionButton(
                        label = stringResource(R.string.policy_quiz_dictation_keyboard_show),
                        onClick = { setKeyboardVisible(true) },
                        enabled = phase == DictationPhase.ANSWERING,
                        focusRequester = showKeyboardFocus,
                        onFocused = { focused ->
                            if (focused) {
                                focusReturn.pageButton = {
                                    runCatching { showKeyboardFocus.requestFocus() }
                                }
                            }
                        },
                        onKey = showKeyboardActionKey,
                        height = actionHeight,
                        labelStyle = actionLabelStyle,
                    )
                    // The on-screen keyboard carries its own clear key, so the
                    // page row only offers clear while the keyboard is hidden
                    // (physical-keyboard layout).
                    QuizCompactActionButton(
                        label = stringResource(R.string.policy_quiz_dictation_clear),
                        onClick = ::clear,
                        enabled = hasInput() && phase == DictationPhase.ANSWERING,
                        focusRequester = hiddenClearFocus,
                        onFocused = { focused ->
                            if (focused) {
                                focusReturn.pageButton = {
                                    runCatching { hiddenClearFocus.requestFocus() }
                                }
                            }
                        },
                        onKey = pageActionKey,
                        height = actionHeight,
                        labelStyle = actionLabelStyle,
                    )
                }
                submitAction()
            }
        }

        // The answer line is a focus target once the remote or a physical
        // keyboard drives the page (TV always; phone after its first hardware
        // key). Left/Right move the caret there, Up reaches replay, Down
        // returns to the keyboard; a touch-only phone keeps tapping slots.
        val answerFocusModifier = if (!inputFocusEnabled) {
            Modifier
        } else {
            Modifier
                .focusRequester(answerFocus)
                .onFocusChanged { answerFocused = it.isFocused }
                .onKeyEvent { handleAnswerKey(it) }
                .focusable()
        }

        // The TV's one-line answer, capped at the size it shares with the
        // meaning and the phonetic rows (the caller passes no per-word hints:
        // the phonetics have their own band). Phone and tablet draw the same
        // cells through [WrappedDictationSlots] instead.
        val answerLine: @Composable (Modifier, List<String?>, TextUnit?) -> Unit =
            { modifier, hints, maxFontSize ->
                TvDictationSlots(
                    draft = draft,
                    activeSlot = activeSlot,
                    hints = hints,
                    modifier = modifier.then(answerFocusModifier),
                    maxFontSize = maxFontSize,
                    cursorFocused = answerFocused,
                    lastTypedSlot = lastTypedSlot,
                    typeGeneration = typeGeneration,
                    onSlotTap = if (ProductTraits.isPhone) {
                        { index ->
                            if (phase == DictationPhase.ANSWERING) draft = draft.setCursor(index)
                        }
                    } else {
                        null
                    },
                )
            }

        // Phone / tablet: the meaning sits above the answer, and every answer
        // word hangs its own phonetic underneath, so a reading always aligns
        // with the word it belongs to. The meaning, the letter slots and the
        // readings share one size. A long sentence wraps between word pairs;
        // when even the readable floor cannot fit the room the keyboard
        // leaves, the stack scrolls instead of shrinking to an unreadable
        // size (2026-12-12 user rule).
        val phoneStack: @Composable (Modifier) -> Unit = { modifier ->
            BoxWithConstraints(modifier.then(answerFocusModifier)) {
                val meaning = spec.meaning
                val density = LocalDensity.current
                val measurer = rememberTextMeasurer()
                val fontSp = remember(
                    meaning,
                    wordHints,
                    answerShapes,
                    constraints,
                    measurer,
                    density,
                ) {
                    val widthPx = constraints.maxWidth
                    val widthDp = widthPx / density.density
                    val availableDp = constraints.maxHeight / density.density
                    val glyphDpPerSp = measurer.measure(
                        AnnotatedString("W"),
                        style = Type.Title.copy(fontSize = 100.sp),
                        softWrap = false,
                        maxLines = 1,
                    ).size.width / density.density / 100f
                    val lineDpPerSp = measurer.measure(
                        AnnotatedString("Ag"),
                        style = Type.Title.copy(fontSize = 100.sp),
                        softWrap = false,
                        maxLines = 1,
                    ).size.height / density.density / 100f
                    val hintLineDpPerSp = measurer.measure(
                        AnnotatedString("Ag"),
                        style = Type.Caption.copy(fontSize = 100.sp),
                        softWrap = false,
                        maxLines = 1,
                    ).size.height / density.density / 100f
                    // A word block is as wide as its letter cells or its IPA
                    // reading, whichever is longer; the wrap and the size
                    // solve both use the block, so a long reading never
                    // spills past the page.
                    val blockWidthsPerSp = answerShapes.mapIndexed { index, shape ->
                        val cellsPerSp = tvWordWidthPerSp(shape, glyphDpPerSp)
                        val hint = wordHints.getOrNull(index)
                        val hintPerSp = if (hint.isNullOrBlank()) {
                            0f
                        } else {
                            measurer.measure(
                                AnnotatedString(hint),
                                style = Type.Caption.copy(fontSize = 100.sp),
                                softWrap = false,
                                maxLines = 1,
                            ).size.width / density.density / 100f
                        }
                        maxOf(cellsPerSp, hintPerSp)
                    }
                    val wordGapPerSp = glyphDpPerSp
                    val widestBlockPerSp = blockWidthsPerSp.maxOrNull() ?: 0f
                    val widthCapSp = if (widestBlockPerSp > 0f) {
                        (widthDp - 4f) / widestBlockPerSp
                    } else {
                        TvMaxAnswerSp.value
                    }

                    // The word flow's height at one size: every wrapped row
                    // holds one line of slots plus the readings hanging below
                    // them, and the rows are 10dp apart.
                    fun flowHeightDp(sp: Float): Float {
                        val slotRowDp = 1.12f * lineDpPerSp * sp + 6f
                        val hintBandDp = (0.16f * sp).coerceIn(2f, 8f) +
                            hintLineDpPerSp * sp
                        var rows = 0
                        var height = 0f
                        var rowWidth = 0f
                        var rowHasHint = false
                        blockWidthsPerSp.forEachIndexed { index, blockPerSp ->
                            val block = blockPerSp * sp
                            val hasHint = !wordHints.getOrNull(index).isNullOrBlank()
                            if (rowWidth > 0f &&
                                rowWidth + wordGapPerSp * sp + block > widthDp - 4f
                            ) {
                                height += slotRowDp + if (rowHasHint) hintBandDp else 0f
                                rows++
                                rowWidth = 0f
                                rowHasHint = false
                            }
                            rowWidth = if (rowWidth == 0f) {
                                block
                            } else {
                                rowWidth + wordGapPerSp * sp + block
                            }
                            rowHasHint = rowHasHint || hasHint
                        }
                        if (rowWidth > 0f) {
                            height += slotRowDp + if (rowHasHint) hintBandDp else 0f
                            rows++
                        }
                        return height + (rows - 1).coerceAtLeast(0) * 10f
                    }

                    fun meaningHeightDp(sp: Float): Float =
                        if (meaning.isBlank()) {
                            0f
                        } else {
                            measurer.measure(
                                AnnotatedString(meaning),
                                style = Type.Callout.copy(fontSize = sp.sp),
                                constraints = Constraints(maxWidth = widthPx),
                            ).size.height / density.density
                        }

                    fun fits(sp: Float): Boolean {
                        if (widestBlockPerSp * sp > widthDp - 4f) return false
                        val total = meaningHeightDp(sp) +
                            (if (meaning.isBlank()) 0f else 10f) +
                            flowHeightDp(sp)
                        return total <= availableDp + 0.5f
                    }

                    // The largest size the room takes; when even the
                    // readable floor overflows, the stack scrolls at that
                    // floor. A single block wider than the page (a
                    // pathological word) lowers the floor instead of letting
                    // it overflow horizontally.
                    val floorSp = minOf(PhoneMinAnswerSp.value, widthCapSp)
                        .coerceAtLeast(TvMinAnswerSp.value)
                    val ceilingSp = minOf(TvMaxAnswerSp.value, widthCapSp)
                        .coerceAtLeast(floorSp)
                    var low = floorSp
                    var high = ceilingSp
                    if (fits(high)) {
                        low = high
                    } else {
                        repeat(24) {
                            val mid = (low + high) / 2f
                            if (fits(mid)) low = mid else high = mid
                        }
                    }
                    low
                }
                val textStyle = Type.Callout.copy(fontSize = fontSp.sp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        // Centres the stack when it fits; the readable floor
                        // lets the rest scroll instead of shrinking.
                        .heightIn(min = maxHeight),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (meaning.isNotBlank()) {
                        CjkBoldText(
                            meaning,
                            style = textStyle.copy(
                                color = Palette.SecondaryLabel,
                                textAlign = TextAlign.Center,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    WrappedDictationSlots(
                        draft = draft,
                        activeSlot = activeSlot,
                        fontSp = fontSp,
                        cursorFocused = answerFocused,
                        hints = wordHints,
                        lastTypedSlot = lastTypedSlot,
                        typeGeneration = typeGeneration,
                        onSlotTap = { index ->
                            if (phase == DictationPhase.ANSWERING) {
                                draft = draft.setCursor(index)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // The TV's three equal bands: the meaning, the spelling and the
        // phonetic, each centred and all drawn at one shared size. The
        // on-screen keyboard is a hint only there (the remote or a physical
        // keyboard does the typing), so hiding it only gives the three bands
        // more room; their relationship never changes (2026-12-12 user
        // rule). The answer solver is capped by the shared size, so the
        // spelling letters, the phonetic and the meaning come out the same
        // size; only a word too long for the width solves smaller.
        val tvBands: @Composable (Modifier) -> Unit = { modifier ->
            BoxWithConstraints(modifier = modifier) {
                val meaning = spec.meaning
                val phonetic = wordHints.filterNotNull().joinToString("   ")
                val density = LocalDensity.current
                val measurer = rememberTextMeasurer()
                val widthDp = constraints.maxWidth / density.density - 8f
                val sharedSp = remember(
                    meaning,
                    phonetic,
                    maxHeight,
                    constraints.maxWidth,
                    measurer,
                    density,
                ) {
                    val byHeight = with(density) {
                        (maxHeight / 3f * 0.55f).toSp().value
                    }
                    minOf(
                        byHeight,
                        promptFitSp(meaning, measurer, density, widthDp),
                        promptFitSp(phonetic, measurer, density, widthDp),
                    ).coerceIn(12f, TvMaxAnswerSp.value)
                }
                Column(Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (meaning.isNotBlank()) {
                            CjkBoldText(
                                meaning,
                                style = Type.Callout.copy(
                                    color = Palette.SecondaryLabel,
                                    fontSize = sharedSp.sp,
                                    textAlign = TextAlign.Center,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                                maxLines = 1,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        answerLine(
                            Modifier.fillMaxWidth(),
                            List(wordHints.size) { null },
                            sharedSp.sp,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (phonetic.isNotEmpty()) {
                            BasicText(
                                phonetic,
                                style = Type.Callout.copy(
                                    color = Palette.Orange,
                                    fontSize = sharedSp.sp,
                                    textAlign = TextAlign.Center,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }

        if (physicalKeyboardLayout) {
            // Keyboard hidden: a physical keyboard answers, so the page
            // keeps the same three equal bands and only loses the keyboard.
            // All three rows grow together instead of the meaning staying at
            // its old 16sp strip while the answer takes the page
            // (2026-12-12 user rule). The physical keyboard reminder lives in
            // the action row itself, beside the buttons.
            titleRow()
            Spacer(Modifier.height(8.dp))
            tvBands(
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
            statusLine()
        } else if (!ProductTraits.isPhone) {
            // TV with the on-screen keyboard: the same three equal bands,
            // squeezed by the hint-only keyboard, which sits a fifth shorter
            // than its old size to leave them room (2026-12-12 user rule).
            titleRow()
            Spacer(Modifier.height(6.dp))
            tvBands(
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
            statusLine()
            keyboard(Modifier.fillMaxWidth(), false)
        } else if (wide) {
            if (!keyboardVisible) {
                // A short landscape phone that dismissed the side keyboard
                // gives the centred stack the whole page, so all three rows
                // grow together into the freed room.
                titleRow()
                Spacer(Modifier.height(8.dp))
                phoneStack(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
                statusLine()
            } else {
                Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize(),
                    ) {
                        titleRow()
                        Spacer(Modifier.height(8.dp))
                        phoneStack(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        )
                        statusLine()
                    }
                    Spacer(Modifier.width(16.dp))
                    keyboard(
                        Modifier
                            .width(360.dp)
                            .fillMaxSize(),
                        true,
                    )
                }
            }
        } else {
            // Portrait phone / tablet: the same centred stack above the
            // keyboard, so the meaning stays glued to the spelling instead of
            // floating at the top of the page (2026-12-12 user rule).
            titleRow()
            Spacer(Modifier.height(8.dp))
            phoneStack(
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
            statusLine()
            if (keyboardVisible) {
                keyboard(Modifier.fillMaxWidth(), false)
                Spacer(Modifier.height(8.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        actions()
    }
}


/**
 * The largest font size at which [text], set in the prompt's type, still fits
 * [lines] lines inside [widthDp]. Measured at 100sp so one probe covers every
 * candidate size; a blank line constrains nothing.
 */
private fun promptFitSp(
    text: String,
    measurer: TextMeasurer,
    density: Density,
    widthDp: Float,
    lines: Int = 1,
): Float {
    if (text.isEmpty()) return Float.MAX_VALUE
    val measured = measurer.measure(
        AnnotatedString(text),
        style = Type.Callout.copy(fontSize = 100.sp),
        softWrap = false,
        maxLines = 1,
    )
    val lineDp = measured.size.width / density.density
    return if (lineDp <= 0f) {
        Float.MAX_VALUE
    } else {
        widthDp * lines * 100f / lineDp
    }
}

/** One answer word's letter cells and punctuation at one sp, in dp. */
private fun tvWordWidthPerSp(shape: TvWordShape, glyphDpPerSp: Float): Float =
    (shape.letters * 1.10f + shape.fixed * 0.55f +
        (shape.letters + shape.fixed - 1).coerceAtLeast(0) * 0.14f) * glyphDpPerSp

/**
 * The phone/tablet answer at one fixed size, wrapping by word: a longer
 * phrase takes another line instead of shrinking, and each word hangs its
 * own phonetic underneath so the reading always aligns with its word. The
 * cells match the TV line's slot ratios, so both shells draw the same
 * answer; the hint is drawn at the same size as the letters.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WrappedDictationSlots(
    draft: DictationDraft,
    activeSlot: Int,
    fontSp: Float,
    cursorFocused: Boolean,
    hints: List<String?> = emptyList(),
    lastTypedSlot: Int = -1,
    typeGeneration: Int = 0,
    onSlotTap: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val glyphDpPerSp = remember(fontSp, measurer, density) {
        measurer.measure(
            AnnotatedString("W"),
            style = Type.Title.copy(fontSize = 100.sp),
            softWrap = false,
            maxLines = 1,
        ).size.width / density.density / 100f
    }
    val lineHeightDpPerSp = remember(fontSp, measurer, density) {
        measurer.measure(
            AnnotatedString("Ag"),
            style = Type.Title.copy(fontSize = 100.sp),
            softWrap = false,
            maxLines = 1,
        ).size.height / density.density / 100f
    }
    val fontSize = fontSp.sp
    val cellWidth = (1.10f * glyphDpPerSp * fontSp).dp
    val letterGap = (0.14f * glyphDpPerSp * fontSp).dp
    val wordGap = (glyphDpPerSp * fontSp).dp
    val punctuationWidth = (0.55f * glyphDpPerSp * fontSp).dp
    val slotHeight = (1.12f * lineHeightDpPerSp * fontSp).dp
    val barWidth = (cellWidth.value * 0.09f).coerceIn(2f, 6f).dp
    val hintGap = (0.16f * fontSp).coerceIn(2f, 8f).dp
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(wordGap, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        draft.words.forEachIndexed { wordIndex, word ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(letterGap),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    word.tokens.forEach { token ->
                        when (token) {
                            is DictationToken.Fixed -> Box(
                                modifier = Modifier.width(punctuationWidth),
                                contentAlignment = Alignment.BottomCenter,
                            ) {
                                BasicText(
                                    token.text,
                                    style = Type.Title.copy(fontSize = fontSize),
                                    modifier = Modifier.padding(bottom = slotHeight * 0.13f),
                                )
                            }
                            is DictationToken.Letter -> DictationSlot(
                                letter = draft.letterAt(token.index),
                                uppercase = token.uppercase,
                                active = token.index == activeSlot,
                                width = cellWidth,
                                fontSize = fontSize,
                                boxHeight = slotHeight,
                                caretHeight = slotHeight * 0.73f,
                                caretWidth = barWidth,
                                underlineHeight = barWidth,
                                cornerRadius = (cellWidth.value * 0.25f).coerceIn(6f, 12f).dp,
                                focused = cursorFocused && token.index == activeSlot,
                                pulse = if (token.index == lastTypedSlot) {
                                    typeGeneration
                                } else {
                                    0
                                },
                                onTap = onSlotTap?.let { tap -> { tap(token.index) } },
                            )
                        }
                    }
                }
                hints.getOrNull(wordIndex)?.takeIf { it.isNotBlank() }?.let { hint ->
                    Spacer(Modifier.height(hintGap))
                    BasicText(
                        hint,
                        style = Type.Caption.copy(
                            fontSize = fontSize,
                            color = Palette.Orange,
                        ),
                        softWrap = false,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** Ceiling for the TV answer line: a poster-sized word on a short prompt. */
private val TvMaxAnswerSp = 96.sp

/**
 * The contract allows up to 120 letters, so the fit may have to go small on a
 * pathological prompt; this floor only keeps the math sane.
 */
private val TvMinAnswerSp = 8.sp

/**
 * The phone/tablet stack's readable floor: when the meaning, the answer and
 * the per-word readings cannot fit at this size, the stack scrolls instead
 * of shrinking further (2026-12-12 user rule).
 */
private val PhoneMinAnswerSp = 20.sp

/**
 * The TV's phonetic hint under an answer word: the same size as the answer
 * itself, so it reads from the couch; the cap keeps a lone short word (solved
 * up to the answer max) from growing an oversized annotation, and the floor
 * keeps the hint legible when the on-screen keyboard squeezes the answer line.
 */
private const val TvHintScale = 1.0f
private const val TvHintMinSp = 28f
private const val TvHintMaxSp = 80f

/**
 * One answer word as the fit sees it: how many letter cells and fixed
 * punctuation marks it owns, plus its phonetic hint (empty = none). A hint
 * can be wider than its slots, so width is solved per word.
 */
private data class TvWordShape(
    val letters: Int,
    val fixed: Int,
    val hint: String,
)

/**
 * The TV's one-line answer. The letter cell, its gaps and the slot height all
 * scale with the solved font size, and the ratios match the phone page at
 * 22sp (24dp cell, 3dp letter gap, 22dp word gap, 30dp box), so the small
 * case is exactly the established look. The per-word phonetic hints sit under
 * the underlines and are part of the fit: both their width (a long IPA can
 * outgrow a short word) and their line height are solved together with the
 * answer, so the line never overruns the panel.
 */
private data class TvLineMetrics(
    val fontSize: Float,
    val hintFontSize: Float,
    val glyphDpPerSp: Float,
    val lineHeightDpPerSp: Float,
)

@Composable
private fun TvDictationSlots(
    draft: DictationDraft,
    activeSlot: Int,
    hints: List<String?>,
    modifier: Modifier = Modifier,
    maxFontSize: TextUnit? = null,
    cursorFocused: Boolean = false,
    lastTypedSlot: Int = -1,
    typeGeneration: Int = 0,
    onSlotTap: ((Int) -> Unit)? = null,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier = modifier) {
        val words = draft.words
        val shapes = words.mapIndexed { index, word ->
            TvWordShape(
                letters = word.tokens.count { it is DictationToken.Letter },
                fixed = word.tokens.count { it is DictationToken.Fixed },
                hint = hints.getOrNull(index).orEmpty(),
            )
        }
        val widthPx = constraints.maxWidth
        val heightPx = constraints.maxHeight
        val metrics = remember(
            shapes,
            widthPx,
            heightPx,
            constraints.hasBoundedWidth,
            constraints.hasBoundedHeight,
            maxFontSize,
            measurer,
            density,
        ) {
            // Measure one capital cell and a line at 100sp: the result in dp
            // already carries the canvas density and the system font scale,
            // so the solved sp value fits this panel, not a hardcoded 1080p
            // one. Advances scale linearly with the size, so one probe per
            // word hint covers every candidate size.
            val probe = measurer.measure(
                AnnotatedString("W"),
                style = Type.Title.copy(fontSize = 100.sp),
                softWrap = false,
                maxLines = 1,
            )
            val glyphDpPerSp = probe.size.width / density.density / 100f
            val lineHeightDpPerSp = probe.size.height / density.density / 100f
            val hintWidthDpPerSp = shapes.map { shape ->
                if (shape.hint.isEmpty()) {
                    0f
                } else {
                    measurer.measure(
                        AnnotatedString(shape.hint),
                        style = Type.Caption.copy(fontSize = 100.sp),
                        softWrap = false,
                        maxLines = 1,
                    ).size.width / density.density / 100f
                }
            }
            val hintLineHeightDpPerSp = measurer.measure(
                AnnotatedString("Ag"),
                style = Type.Caption.copy(fontSize = 100.sp),
                softWrap = false,
                maxLines = 1,
            ).size.height / density.density / 100f
            val widthDp = widthPx / density.density
            val heightDp = heightPx / density.density
            val hasHints = shapes.any { it.hint.isNotEmpty() }

            fun hintSp(answerSp: Float): Float =
                (answerSp * TvHintScale)
                    .coerceIn(TvHintMinSp, TvHintMaxSp)
                    .coerceAtMost(answerSp)

            // Both constraints shrink monotonically with the answer size, so
            // the largest size that still fits is found by bisection.
            fun fits(answerSp: Float): Boolean {
                val glyph = glyphDpPerSp * answerSp
                val hint = hintSp(answerSp)
                var width = (shapes.size - 1).coerceAtLeast(0) * glyph
                shapes.forEachIndexed { index, shape ->
                    // One letter cell = glyph + 10%; punctuation is about
                    // half a cell; 0.14 glyph letter gaps are the phone
                    // page's 3dp at 22sp.
                    // [glyph] already carries the answer size.
                    val cells = tvWordWidthPerSp(shape, glyph)
                    width += maxOf(cells, hintWidthDpPerSp[index] * hint)
                }
                if (constraints.hasBoundedWidth && width > widthDp * 0.98f - 4f) {
                    return false
                }
                if (constraints.hasBoundedHeight) {
                    val slotHeight = 1.12f * lineHeightDpPerSp * answerSp
                    val hintBand = if (hasHints) {
                        (0.16f * hint).coerceIn(2f, 8f) + hintLineHeightDpPerSp * hint
                    } else {
                        0f
                    }
                    // 6dp slack for the underline under the slot box.
                    if (slotHeight + hintBand > heightDp - 6f) return false
                }
                return true
            }

            var low = TvMinAnswerSp.value
            var high = (maxFontSize?.value ?: TvMaxAnswerSp.value)
                .coerceAtMost(TvMaxAnswerSp.value)
                .coerceAtLeast(TvMinAnswerSp.value)
            if (fits(high)) {
                low = high
            } else {
                repeat(24) {
                    val mid = (low + high) / 2f
                    if (fits(mid)) low = mid else high = mid
                }
            }
            TvLineMetrics(
                fontSize = low,
                hintFontSize = hintSp(low),
                glyphDpPerSp = glyphDpPerSp,
                lineHeightDpPerSp = lineHeightDpPerSp,
            )
        }
        val fontSize = metrics.fontSize.sp
        val glyph = metrics.glyphDpPerSp
        val cellWidth = (1.10f * glyph * metrics.fontSize).dp
        val letterGap = (0.14f * glyph * metrics.fontSize).dp
        val wordGap = (glyph * metrics.fontSize).dp
        val punctuationWidth = (0.55f * glyph * metrics.fontSize).dp
        val slotHeight = (1.12f * metrics.lineHeightDpPerSp * metrics.fontSize).dp
        val barWidth = (cellWidth.value * 0.09f).coerceIn(2f, 6f).dp
        val hintFontSize = metrics.hintFontSize.sp
        val hintGap = (0.16f * metrics.hintFontSize).coerceIn(2f, 8f).dp
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(wordGap, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.Top,
        ) {
            words.forEachIndexed { wordIndex, word ->
                // The slots of every word are the same height, so top
                // alignment keeps all underlines on one line while each hint
                // hangs below its own word.
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(letterGap),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        word.tokens.forEach { token ->
                            when (token) {
                                is DictationToken.Fixed -> Box(
                                    modifier = Modifier.width(punctuationWidth),
                                    contentAlignment = Alignment.BottomCenter,
                                ) {
                                    BasicText(
                                        token.text,
                                        style = Type.Title.copy(fontSize = fontSize),
                                        modifier = Modifier.padding(bottom = slotHeight * 0.13f),
                                    )
                                }
                                is DictationToken.Letter -> DictationSlot(
                                    letter = draft.letterAt(token.index),
                                    uppercase = token.uppercase,
                                    active = token.index == activeSlot,
                                    width = cellWidth,
                                    fontSize = fontSize,
                                    boxHeight = slotHeight,
                                    caretHeight = slotHeight * 0.73f,
                                    caretWidth = barWidth,
                                    underlineHeight = barWidth,
                                    cornerRadius = (cellWidth.value * 0.25f).coerceIn(6f, 12f).dp,
                                    focused = cursorFocused && token.index == activeSlot,
                                    pulse = if (token.index == lastTypedSlot) {
                                        typeGeneration
                                    } else {
                                        0
                                    },
                                    onTap = onSlotTap?.let { tap -> { tap(token.index) } },
                                )
                            }
                        }
                    }
                    hints.getOrNull(wordIndex)?.let { hint ->
                        Spacer(Modifier.height(hintGap))
                        BasicText(
                            hint,
                            style = Type.Caption.copy(
                                fontSize = hintFontSize,
                                color = Palette.Orange,
                            ),
                            softWrap = false,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DictationSlot(
    letter: Char?,
    /** The prompt's own case for this slot ("Ms", a sentence start); typing stays case-insensitive. */
    uppercase: Boolean = false,
    active: Boolean,
    width: Dp,
    fontSize: TextUnit = 22.sp,
    boxHeight: Dp = 30.dp,
    caretHeight: Dp = 22.dp,
    caretWidth: Dp = 2.dp,
    underlineHeight: Dp = 2.dp,
    cornerRadius: Dp = 6.dp,
    focused: Boolean = false,
    /** Bumped when this slot just received a letter; 0 means no hop. */
    pulse: Int = 0,
    onTap: (() -> Unit)? = null,
) {
    val reducedMotion = LocalReducedMotion.current
    // Only the letter moves. The slot box, its focus ring and the underline stay exactly
    // where they are, so the page layout and the caret position never change.
    val letterHop = remember { Animatable(0f) }
    val hopPx = with(LocalDensity.current) {
        (if (ProductTraits.isPhone) 4.dp else 6.dp).toPx()
    }
    LaunchedEffect(pulse, reducedMotion) {
        // Typing the next letter moves the pulse to the next slot. The previous slot's
        // running animation is cancelled at whatever value it had, so a slot without a
        // pulse must park at rest; otherwise every quickly typed letter stays slightly
        // raised and scaled, and the whole sentence reads as raised letter bottoms.
        if (pulse <= 0 || reducedMotion) {
            letterHop.snapTo(0f)
            return@LaunchedEffect
        }
        letterHop.snapTo(0f)
        letterHop.animateTo(1f, tween(durationMillis = 90))
        letterHop.animateTo(0f, tween(durationMillis = 130))
    }
    // Bold is switched only when the hop starts/ends, not on every frame: the size and
    // position stay in the graphics layer, so the slot never re-lays out during the bounce.
    val emphasized by remember { derivedStateOf { letterHop.value > 0.02f } }
    // The slot under the cursor shows an input caret instead of staying a
    // blank underline: a thin bar that blinks like the caret in a text field,
    // so the child can see where the next letter goes. The state flips twice
    // a second rather than running an animation clock; a text-field caret
    // blinks the same hard on/off, and every other slot stays still. Only the
    // active slot is ever composed with the caret.
    var caretOn by remember(active) { mutableStateOf(true) }
    LaunchedEffect(active) {
        while (active) {
            delay(500)
            caretOn = !caretOn
        }
    }
    val currentTap by rememberUpdatedState(onTap)
    val tapModifier = if (onTap != null) {
        Modifier.pointerInput(Unit) {
            detectTapGestures { currentTap?.invoke() }
        }
    } else {
        Modifier
    }
    // While the answer line owns the focus the caret and underline flip to the
    // focus colour, so the remote user can see which slot Left/Right will move.
    // The slot box also gets a white ring: the colour flip alone was too quiet
    // on a TV, and the child could not tell that focus had reached the cursor.
    val caretColor = if (focused) Palette.Focus else Palette.Orange
    val boxShape = RoundedCornerShape(topStart = cornerRadius, topEnd = cornerRadius)
    Column(
        modifier = Modifier.width(width).then(tapModifier),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(boxHeight)
                .clip(boxShape)
                .background(
                    when {
                        active && focused -> Palette.Orange.copy(alpha = 0.32f)
                        active -> Palette.Orange.copy(alpha = 0.18f)
                        else -> Color.Transparent
                    },
                )
                .then(
                    if (active && focused) {
                        Modifier.border(3.dp, Palette.Focus, boxShape)
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            when {
                letter != null -> Box(
                    modifier = Modifier.graphicsLayer {
                        translationY = -hopPx * letterHop.value
                        val scale = 1f + 0.20f * letterHop.value
                        scaleX = scale
                        scaleY = scale
                    },
                ) {
                    BasicText(
                        if (uppercase) letter.uppercaseChar().toString() else letter.toString(),
                        style = Type.Title.copy(
                            fontSize = fontSize,
                            color = Palette.Label,
                            fontWeight = if (emphasized) {
                                FontWeight.Bold
                            } else {
                                Type.Title.fontWeight
                            },
                        ),
                    )
                }
                active && caretOn -> Box(
                    modifier = Modifier
                        .width(caretWidth)
                        .height(caretHeight)
                        .clip(RoundedCornerShape(caretWidth / 2))
                        .background(caretColor),
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(underlineHeight)
                .background(
                    when {
                        active && focused -> Palette.Focus
                        active -> Palette.Orange
                        else -> Palette.SecondaryLabel.copy(alpha = 0.6f)
                    },
                ),
        )
    }
}

/** The three letter rows of the page keyboard, in display order. */
private val KeyboardLetterRows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

/** Action-row key widths; the multi-word jump only exists for a phrase. */
private fun keyboardActionWeights(multiWord: Boolean): List<Float> =
    // Backspace, (space), clear, caret left, caret right, sound, hide. The
    // sound switch takes part of the hide key's width, so the row keeps its
    // outer size and every key still fits one line on the narrowest phone.
    if (multiWord) {
        listOf(1.3f, 2.4f, 1.2f, 0.75f, 0.75f, 0.8f, 1.2f)
    } else {
        listOf(1.3f, 1.2f, 0.75f, 0.75f, 0.8f, 1.2f)
    }

/**
 * The focused plate is near-white, so the content on it flips to dark. Every
 * key label and glyph goes through this, otherwise white-on-white vanishes.
 */
private fun keyContentColor(
    enabled: Boolean,
    focused: Boolean,
    hinted: Boolean = false,
): Color = when {
    !enabled -> Palette.SecondaryLabel
    // A hinted key is a solid orange plate with dark content, so the letter
    // has to flip to dark just like the focused white plate; orange-on-orange
    // would be unreadable from the couch.
    focused || hinted -> Palette.OnFocus
    else -> Palette.Label
}

/**
 * The page's own QWERTY keyboard. It emits lowercase letters only and is the
 * only on-screen input for the slots: the page never attaches a system IME, so
 * the keyboard can never cover the slots or the submit row on a short window.
 * The action row carries backspace, the word jump (multi-word prompts only),
 * clear, the caret keys, the key-sound switch and hide.
 *
 * The rows hold different key counts and the action row uses weighted keys,
 * so Compose's spatial search can lose the row-to-row move on TV. The keyboard
 * resolves Up/Down itself by matching horizontal centres. The outer edges
 * still hand the event back: Up on the top row reaches the replay control and
 * Down on the action row reaches the page buttons, so the grid never traps the
 * remote.
 */
@Composable
private fun DictationKeyboard(
    compact: Boolean,
    enabled: Boolean,
    multiWord: Boolean,
    hintLetters: Set<Char>,
    onLetter: (Char) -> Unit,
    onBackspace: () -> Unit,
    onWordJump: () -> Unit,
    onClear: () -> Unit,
    onCursorLeft: () -> Unit,
    onCursorRight: () -> Unit,
    onHide: () -> Unit,
    soundEnabled: Boolean,
    onToggleSound: () -> Unit,
    modifier: Modifier = Modifier,
    firstKeyFocus: FocusRequester? = null,
    upFocus: FocusRequester? = null,
    /** The page control below the action row (the submit button). */
    downFocus: FocusRequester? = null,
    /** A key gained focus; [restore] re-focuses it. Clears stale returns. */
    keyFocused: (() -> Unit) -> Unit = {},
    /** Down leaves the action row; [restore] re-focuses that key on the way back. */
    actionRowDown: (() -> Unit) -> Unit = {},
) {
    // The TV's on-screen keyboard is a hint only (the remote or a physical
    // keyboard types the answer), so it sits a fifth shorter than the old
    // 44dp keys and leaves that height to the equal meaning/spelling/
    // phonetic bands above it (2026-12-12 user rule). The phone keeps the
    // compact sizes it already shipped with.
    val tv = !ProductTraits.isPhone
    val keyHeight = when {
        compact -> 34.dp
        tv -> 35.dp
        else -> 42.dp
    }
    val letterFontSize = when {
        compact -> 14.sp
        tv -> 18.sp
        else -> 16.sp
    }
    val actionWeights = keyboardActionWeights(multiWord)
    val letterRequesters = remember(multiWord, firstKeyFocus) {
        KeyboardLetterRows.mapIndexed { rowIndex, row ->
            List(row.length) { index ->
                // The first letter shares the page's initial-focus requester
                // instead of carrying a second one.
                if (rowIndex == 0 && index == 0 && firstKeyFocus != null) {
                    firstKeyFocus
                } else {
                    FocusRequester()
                }
            }
        }
    }
    val actionRequesters = remember(multiWord) {
        List(actionWeights.size) { FocusRequester() }
    }
    var focusedRow by remember { mutableStateOf(-1) }
    var focusedIndex by remember { mutableStateOf(-1) }

    fun rowLength(row: Int): Int =
        if (row < KeyboardLetterRows.size) KeyboardLetterRows[row].length else actionWeights.size

    // Where a key sits across its row, 0..1. Rows with fewer keys and the
    // weighted action keys shift every centre, so Up/Down picks the key with
    // the nearest centre rather than the same index.
    fun centreFraction(row: Int, index: Int): Float =
        if (row < KeyboardLetterRows.size) {
            (index + 0.5f) / rowLength(row)
        } else {
            val total = actionWeights.sum()
            (actionWeights.take(index).sum() + actionWeights[index] / 2f) / total
        }

    fun nearestIndex(row: Int, fraction: Float): Int {
        var best = 0
        var bestDistance = Float.MAX_VALUE
        for (index in 0 until rowLength(row)) {
            val distance = kotlin.math.abs(centreFraction(row, index) - fraction)
            if (distance < bestDistance) {
                bestDistance = distance
                best = index
            }
        }
        return best
    }

    fun requestKey(row: Int, index: Int) {
        val requester = if (row < KeyboardLetterRows.size) {
            letterRequesters[row][index]
        } else {
            actionRequesters[index]
        }
        runCatching { requester.requestFocus() }
    }

    val handleRowDpad: (KeyEvent) -> Boolean = { event ->
        val code = event.nativeKeyEvent.keyCode
        val row = focusedRow
        val index = focusedIndex
        val isUp = code == NativeKeyEvent.KEYCODE_DPAD_UP
        val isDown = code == NativeKeyEvent.KEYCODE_DPAD_DOWN
        val isLeft = code == NativeKeyEvent.KEYCODE_DPAD_LEFT
        val isRight = code == NativeKeyEvent.KEYCODE_DPAD_RIGHT
        when {
            // Only the four directions the keyboard owns, and only while one
            // of its keys holds the focus. Everything else keeps flowing.
            (!isUp && !isDown && !isLeft && !isRight) || row < 0 || index < 0 -> false
            // Keep the key-up of a move with the keyboard, so the default
            // search never double-moves, and swallow held-key repeats.
            event.type != KeyEventType.KeyDown -> true
            event.nativeKeyEvent.repeatCount > 0 -> true
            isLeft || isRight -> {
                // Walk the row one key at a time and stop at its ends, so
                // Left then Right always retraces. The default search could
                // leave the row or skip a key whose centre is off.
                val target = if (isLeft) index - 1 else index + 1
                if (target in 0 until rowLength(row)) requestKey(row, target)
                true
            }
            isUp -> {
                when {
                    row > 0 -> {
                        requestKey(row - 1, nearestIndex(row - 1, centreFraction(row, index)))
                        true
                    }
                    // Leaving the top row lands on the replay control, the
                    // only focusable above the keyboard.
                    upFocus != null -> {
                        runCatching { upFocus.requestFocus() }
                        true
                    }
                    else -> false
                }
            }
            else -> {
                when {
                    row < KeyboardLetterRows.size -> {
                        requestKey(row + 1, nearestIndex(row + 1, centreFraction(row, index)))
                        true
                    }
                    // The action row is the keyboard's bottom edge: hand
                    // focus to the submit button and remember this key, so
                    // Up there comes back here instead of to the answer line.
                    downFocus != null -> {
                        actionRowDown { requestKey(row, index) }
                        runCatching { downFocus.requestFocus() }
                        true
                    }
                    else -> false
                }
            }
        }
    }

    val focusAction: (Int) -> (Boolean) -> Unit = { index ->
        { focused ->
            if (focused) {
                focusedRow = KeyboardLetterRows.size
                focusedIndex = index
                keyFocused { requestKey(KeyboardLetterRows.size, index) }
            }
        }
    }
    val clearIndex = if (multiWord) 2 else 1
    val leftIndex = clearIndex + 1
    val rightIndex = clearIndex + 2
    val soundIndex = clearIndex + 3
    val hideIndex = clearIndex + 4

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Palette.Fill)
            // 35dp keys with 4dp row gaps and 5dp padding: the whole
            // keyboard drops from 203dp to 162dp, the requested fifth.
            .padding(if (tv) 5.dp else 6.dp)
            .onPreviewKeyEvent { handleRowDpad(it) },
        verticalArrangement = Arrangement.spacedBy(if (tv) 4.dp else 5.dp),
    ) {
        KeyboardLetterRow(
            letters = KeyboardLetterRows[0],
            keyHeight = keyHeight,
            labelFontSize = letterFontSize,
            enabled = enabled,
            hintLetters = hintLetters,
            onLetter = onLetter,
            focusRequesters = letterRequesters[0],
            onFocus = {
                focusedRow = 0
                focusedIndex = it
                keyFocused { requestKey(0, it) }
            },
        )
        KeyboardLetterRow(
            letters = KeyboardLetterRows[1],
            keyHeight = keyHeight,
            labelFontSize = letterFontSize,
            enabled = enabled,
            hintLetters = hintLetters,
            onLetter = onLetter,
            sidePadding = 12.dp,
            focusRequesters = letterRequesters[1],
            onFocus = {
                focusedRow = 1
                focusedIndex = it
                keyFocused { requestKey(1, it) }
            },
        )
        KeyboardLetterRow(
            letters = KeyboardLetterRows[2],
            keyHeight = keyHeight,
            labelFontSize = letterFontSize,
            enabled = enabled,
            hintLetters = hintLetters,
            onLetter = onLetter,
            sidePadding = 32.dp,
            focusRequesters = letterRequesters[2],
            onFocus = {
                focusedRow = 2
                focusedIndex = it
                keyFocused { requestKey(2, it) }
            },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            DictationKeyBox(
                weight = 1.4f,
                height = keyHeight,
                enabled = enabled,
                label = stringResource(R.string.policy_quiz_dictation_backspace),
                onClick = onBackspace,
                focusRequester = actionRequesters[0],
                onFocused = focusAction(0),
            ) { focused ->
                BackspaceGlyph(
                    tint = keyContentColor(enabled, focused),
                    modifier = Modifier.size(if (tv) 22.dp else 20.dp),
                )
            }
            if (multiWord) {
                DictationKeyBox(
                    weight = actionWeights[1],
                    height = keyHeight,
                    enabled = enabled,
                    label = stringResource(R.string.policy_quiz_dictation_space),
                    onClick = onWordJump,
                    focusRequester = actionRequesters[1],
                    onFocused = focusAction(1),
                ) { focused ->
                    Canvas(
                        Modifier.size(
                            width = if (tv) 30.dp else 26.dp,
                            height = if (tv) 16.dp else 14.dp,
                        ),
                    ) {
                        drawLine(
                            color = keyContentColor(enabled, focused),
                            start = Offset(size.width * 0.1f, size.height * 0.75f),
                            end = Offset(size.width * 0.9f, size.height * 0.75f),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                }
            }
            DictationKeyBox(
                weight = actionWeights[clearIndex],
                height = keyHeight,
                enabled = enabled,
                label = stringResource(R.string.policy_quiz_dictation_clear),
                onClick = onClear,
                focusRequester = actionRequesters[clearIndex],
                onFocused = focusAction(clearIndex),
            ) { focused ->
                BasicText(
                    stringResource(R.string.policy_quiz_dictation_clear),
                    style = Type.Caption.copy(
                        color = keyContentColor(enabled, focused),
                        fontSize = if (tv) 14.sp else 12.sp,
                    ),
                    maxLines = 1,
                )
            }
            // Caret keys: the child moves back into the word to fix a letter
            // without erasing everything after it. The caret never leaves the
            // letter slots, so punctuation cannot be edited.
            DictationKeyBox(
                weight = actionWeights[leftIndex],
                height = keyHeight,
                enabled = enabled,
                label = stringResource(R.string.policy_quiz_dictation_cursor_left),
                onClick = onCursorLeft,
                focusRequester = actionRequesters[leftIndex],
                onFocused = focusAction(leftIndex),
            ) { focused ->
                BasicText(
                    "←",
                    style = Type.Callout.copy(
                        color = keyContentColor(enabled, focused),
                        fontSize = if (tv) 18.sp else 14.sp,
                    ),
                    maxLines = 1,
                )
            }
            DictationKeyBox(
                weight = actionWeights[rightIndex],
                height = keyHeight,
                enabled = enabled,
                label = stringResource(R.string.policy_quiz_dictation_cursor_right),
                onClick = onCursorRight,
                focusRequester = actionRequesters[rightIndex],
                onFocused = focusAction(rightIndex),
            ) { focused ->
                BasicText(
                    "→",
                    style = Type.Callout.copy(
                        color = keyContentColor(enabled, focused),
                        fontSize = if (tv) 18.sp else 14.sp,
                    ),
                    maxLines = 1,
                )
            }
            // The child's own key-sound switch rides the action row: Left/Right
            // walk across it and Up/Down treat it like any other key, so the
            // grid keeps one navigation model.
            DictationKeyBox(
                weight = actionWeights[soundIndex],
                height = keyHeight,
                enabled = enabled,
                label = stringResource(
                    if (soundEnabled) {
                        R.string.policy_quiz_dictation_sound_on_desc
                    } else {
                        R.string.policy_quiz_dictation_sound_off_desc
                    },
                ),
                onClick = onToggleSound,
                active = soundEnabled,
                focusRequester = actionRequesters[soundIndex],
                onFocused = focusAction(soundIndex),
            ) { focused ->
                GlyphIcon(
                    glyph = if (soundEnabled) Glyph.Speaker else Glyph.SpeakerMuted,
                    color = when {
                        !enabled -> Palette.SecondaryLabel
                        focused -> Palette.OnFocus
                        soundEnabled -> Palette.Orange
                        else -> Palette.SecondaryLabel
                    },
                    size = if (tv) 22.dp else 18.dp,
                )
            }
            DictationKeyBox(
                weight = actionWeights[hideIndex],
                height = keyHeight,
                enabled = enabled,
                label = stringResource(R.string.policy_quiz_dictation_keyboard_hide),
                onClick = onHide,
                focusRequester = actionRequesters[hideIndex],
                onFocused = focusAction(hideIndex),
            ) { focused ->
                // The key is the page's own hide action, not a decorative
                // monitor icon: print the words so the child knows what it
                // does without guessing.
                BasicText(
                    stringResource(R.string.policy_quiz_dictation_keyboard_hide),
                    style = Type.Caption.copy(
                        color = keyContentColor(enabled, focused),
                        fontSize = if (tv) 14.sp else 12.sp,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun KeyboardLetterRow(
    letters: String,
    keyHeight: Dp,
    labelFontSize: TextUnit,
    enabled: Boolean,
    hintLetters: Set<Char>,
    onLetter: (Char) -> Unit,
    focusRequesters: List<FocusRequester>,
    onFocus: (Int) -> Unit,
    sidePadding: Dp = 0.dp,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = sidePadding),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        letters.forEachIndexed { index, letter ->
            val hinted = letter in hintLetters
            DictationKeyBox(
                weight = 1f,
                height = keyHeight,
                enabled = enabled,
                label = letter.toString(),
                onClick = { onLetter(letter) },
                hinted = hinted,
                focusRequester = focusRequesters.getOrNull(index),
                onFocused = { focused -> if (focused) onFocus(index) },
            ) { focused ->
                BasicText(
                    letter.uppercaseChar().toString(),
                    style = Type.Callout.copy(
                        color = keyContentColor(enabled, focused, hinted),
                        fontSize = labelFontSize,
                        // The hint plate must be readable across the room:
                        // chain the orange fill with a heavier letter.
                        fontWeight = if (hinted) FontWeight.Bold else Type.Callout.fontWeight,
                    ),
                )
            }
        }
    }
}

@Composable
private fun RowScope.DictationKeyBox(
    weight: Float,
    height: Dp,
    enabled: Boolean,
    label: String,
    onClick: () -> Unit,
    /**
     * The next letters the child has to type. A hinted key gets a solid orange
     * plate with dark content; the focused key keeps its white focus plate and
     * an orange ring, so both states read at once.
     */
    hinted: Boolean = false,
    /**
     * A stateful key (the key-sound switch): an orange-tinted plate and ring while
     * it is on, without the solid hint plate reserved for the next letters.
     */
    active: Boolean = false,
    focusRequester: FocusRequester? = null,
    onFocused: ((Boolean) -> Unit)? = null,
    content: @Composable (focused: Boolean) -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Pressable(
        onClick = onClick,
        enabled = enabled,
        focusRequester = focusRequester,
        focusedScale = 1.04f,
        onFocused = onFocused,
        label = label,
        modifier = Modifier
            .weight(weight)
            .height(height),
    ) { state ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .background(
                    when {
                        !enabled -> Palette.FillStrong.copy(alpha = 0.35f)
                        state.focused -> Palette.Focus
                        hinted -> Palette.Orange
                        active -> Palette.Orange.copy(alpha = 0.18f)
                        else -> Palette.FillStrong.copy(alpha = 0.7f)
                    },
                )
                .then(
                    // The fill already marks a hinted key; only a focused hint
                    // keeps the ring so the white focus plate still reads as
                    // both focused and hinted. An active key keeps a quieter
                    // ring while it is unfocused, so its on state never hides.
                    when {
                        !enabled -> Modifier
                        hinted && state.focused -> Modifier.border(2.dp, Palette.Orange, shape)
                        active && !state.focused ->
                            Modifier.border(1.dp, Palette.Orange.copy(alpha = 0.65f), shape)
                        else -> Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            content(state.focused)
        }
    }
}

@Composable
private fun BackspaceGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val stroke = size.width * 0.09f
        drawPath(
            path = androidx.compose.ui.graphics.Path().apply {
                moveTo(size.width * 0.40f, size.height * 0.12f)
                lineTo(size.width * 0.96f, size.height * 0.12f)
                lineTo(size.width * 0.96f, size.height * 0.88f)
                lineTo(size.width * 0.40f, size.height * 0.88f)
                lineTo(size.width * 0.06f, size.height * 0.50f)
                close()
            },
            color = tint,
            style = Stroke(width = stroke),
        )
        drawLine(
            color = tint,
            start = Offset(size.width * 0.54f, size.height * 0.33f),
            end = Offset(size.width * 0.82f, size.height * 0.67f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = Offset(size.width * 0.82f, size.height * 0.33f),
            end = Offset(size.width * 0.54f, size.height * 0.67f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

/** Physical keyboard shortcuts the page itself owns; Enter is left to the focused control. */
private fun isDictationPhysicalKey(event: NativeKeyEvent): Boolean = when (event.keyCode) {
    NativeKeyEvent.KEYCODE_DEL,
    NativeKeyEvent.KEYCODE_SPACE,
    NativeKeyEvent.KEYCODE_ESCAPE,
    -> true
    else -> physicalLetter(event) != null
}

private fun physicalLetter(event: NativeKeyEvent): Char? {
    val unicode = event.unicodeChar
    if (unicode != 0) {
        val ch = unicode.toChar()
        when {
            ch in 'a'..'z' -> return ch
            ch in 'A'..'Z' -> return ch.lowercaseChar()
        }
        // A non-Latin system layout (Cyrillic, CJK) reports a character that
        // is not part of the English answer alphabet. The key position still
        // carries the letter the child sees on the keycaps, so fall through to
        // the key-code mapping instead of dropping the key.
    }
    val code = event.keyCode
    return if (code in NativeKeyEvent.KEYCODE_A..NativeKeyEvent.KEYCODE_Z) {
        'a' + (code - NativeKeyEvent.KEYCODE_A)
    } else {
        null
    }
}

@Composable
private fun QuizDictationBrokenPage(onExit: () -> Unit) {
    BackHandler(onBack = onExit)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BasicText(
            stringResource(R.string.policy_quiz_error),
            style = Type.Body.copy(color = Palette.Orange, textAlign = TextAlign.Center),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(20.dp))
        QuizCompactActionButton(
            label = stringResource(R.string.policy_quiz_exit),
            onClick = onExit,
            primary = true,
        )
    }
}
