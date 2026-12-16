package com.acplus.tv.ui.policy

import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.acplus.tv.ProductTraits
import com.acplus.tv.R
import com.acplus.tv.ui.components.isSelect
import com.acplus.tv.ui.phoneIsTablet
import com.acplus.tv.ui.phoneIsWide
import com.acplus.tv.ui.phoneWindowSize
import com.acplus.tv.ui.theme.Palette
import com.acplus.tv.ui.theme.Type
import com.acplus.tv.ui.wallpaper.latestBringIntoView
import com.planyourtv.policy.quiz.QuizItem
import com.planyourtv.policy.quiz.QuizPresentation
import kotlinx.coroutines.launch

/**
 * Routes a question body by its presentation layer. The answer semantics stay
 * inside the choice renderer: answerKind only decides whether an option commits
 * immediately or joins a confirmed set. A future picture or geometry question
 * adds one [QuizPresentation] branch and reuses the same page chrome, timer and
 * feedback flow.
 */
@Composable
internal fun QuizQuestionBodyRouter(
    item: QuizItem,
    submitting: Boolean,
    selectedIndices: Set<Int>,
    promptFocus: FocusRequester,
    optionFocuses: List<FocusRequester>,
    afterOptionsFocus: FocusRequester,
    speechFocus: FocusRequester,
    onOptionClick: (Int) -> Unit,
    compactLandscape: Boolean,
    showPinyin: Boolean,
    modifier: Modifier = Modifier,
    /** Diagnostic hook: an answer row gained or lost focus. */
    onOptionFocused: (Int, Boolean) -> Unit = { _, _ -> },
) {
    when (item.presentation) {
        QuizPresentation.CHOICE -> QuizChoiceQuestionBody(
            item = item,
            submitting = submitting,
            selectedIndices = selectedIndices,
            promptFocus = promptFocus,
            optionFocuses = optionFocuses,
            afterOptionsFocus = afterOptionsFocus,
            speechFocus = speechFocus,
            onOptionClick = onOptionClick,
            compactLandscape = compactLandscape,
            showPinyin = showPinyin,
            modifier = modifier,
            onOptionFocused = onOptionFocused,
        )

        // The phone branches to the dedicated read-aloud page before the shared
        // router, so this body is only reached when a non-phone shell somehow
        // shows the question. Say so instead of rendering an empty card.
        QuizPresentation.READ_ALOUD -> QuizReadAloudUnsupportedBody(
            item = item,
            showPinyin = showPinyin,
            modifier = modifier,
        )

        // The normal flow routes dictation to the shared phone/TV page, so a
        // synced or stale document reaching this router is corrupt. Say so
        // without printing the prompt: the prompt is the spelling answer.
        QuizPresentation.DICTATION -> QuizDictationUnsupportedBody(modifier)
    }
}

@Composable
private fun QuizDictationUnsupportedBody(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Palette.Fill)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BasicText(
            stringResource(R.string.policy_quiz_dictation_title),
            style = Type.Title,
            modifier = Modifier.fillMaxWidth(),
        )
        BasicText(
            stringResource(R.string.policy_quiz_dictation_unsupported),
            style = Type.Callout,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun QuizReadAloudUnsupportedBody(
    item: QuizItem,
    showPinyin: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Palette.Fill)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        QuizRubyText(
            text = item.prompt,
            pinyin = item.promptPinyin,
            style = Type.Title,
            modifier = Modifier.fillMaxWidth(),
            enabled = showPinyin,
        )
        BasicText(
            stringResource(R.string.policy_quiz_read_unsupported),
            style = Type.Callout,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuizChoiceQuestionBody(
    item: QuizItem,
    submitting: Boolean,
    selectedIndices: Set<Int>,
    promptFocus: FocusRequester,
    optionFocuses: List<FocusRequester>,
    afterOptionsFocus: FocusRequester,
    speechFocus: FocusRequester,
    onOptionClick: (Int) -> Unit,
    compactLandscape: Boolean,
    showPinyin: Boolean,
    modifier: Modifier = Modifier,
    onOptionFocused: (Int, Boolean) -> Unit = { _, _ -> },
) {
    val promptScroll = remember(item.questionId) { ScrollState(0) }
    val optionsScroll = remember(item.questionId) { ScrollState(0) }
    val contentScroll = remember(item.questionId) { ScrollState(0) }
    var promptFocused by remember(item.questionId) { mutableStateOf(false) }
    val lastFocus = afterOptionsFocus
    // Exam layout for questions with a figure: the prompt gets its own
    // full-width strip, then the answers keep the left of the body and the
    // figure sits to their right. Keeping the figure beside the option rows
    // avoids a wide empty card next to a short prompt. Text-only questions
    // keep the original card, width and focus chain unchanged.
    val hasVisual = item.visual?.rich != null
    // The compact landscape figure question takes the TV exam sizing instead
    // (see the compact branch below); this band is the fallback beside the
    // answers on a portrait phone or a window that is not short landscape.
    val visualHeight = 190.dp

    val optionButton: @Composable (index: Int) -> Unit = { index ->
        QuizOptionButton(
            label = item.options[index],
            labelPrefix = optionLabel(index) + "  ",
            labelPinyin = item.optionPinyin.getOrNull(index).orEmpty(),
            showPinyin = showPinyin,
            onClick = { onOptionClick(index) },
            focusRequester = optionFocuses[index],
            enabled = !submitting,
            selected = index in selectedIndices,
            multiple = item.isMultipleChoice,
            compact = compactLandscape,
            // Up from the first answer jumps straight to the read control;
            // Left still returns to the prompt for normal backward
            // navigation. The last answer hands Down/Right to confirmation
            // (multiple) or exit (single).
            onKey = linearDpadFocus(
                previous = if (index == 0) promptFocus else optionFocuses[index - 1],
                next = if (index == item.options.lastIndex) {
                    lastFocus
                } else {
                    optionFocuses[index + 1]
                },
                up = if (index == 0) speechFocus else optionFocuses[index - 1],
            ),
            onFocused = { focused -> onOptionFocused(index, focused) },
        )
    }

    if (compactLandscape) {
        // PHONE-SEAM: a short landscape window keeps every answer on screen.
        // A figure question mirrors the TV exam layout: the prompt and the
        // answers share the left pane, while the figure takes the full body
        // height on the right and widens until the answers keep their minimum
        // width. A figure question is answered by looking at the picture, so
        // it gets every dp the window can spare. The left pane stacks one
        // answer per row — four answers fit under the prompt — and scrolls
        // with a vertical scroll bar when a long prompt or answer needs more
        // room, so every option stays reachable. A text-only question keeps
        // the prompt on the left and the answers on the right, where the
        // buttons hug their text in a flow row so a short answer stays a small
        // pill instead of a half-pane bar. The prompt drops to the headline
        // size, so the text stays readable without pushing options below the
        // fold. TV and portrait never take this branch.
        if (hasVisual) {
            BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
                val compactVisualSize = quizVisualSize(item, maxHeight, maxWidth)
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .quizScrollBar(contentScroll, promptFocused)
                            .verticalScroll(contentScroll)
                            .latestBringIntoView(contentScroll)
                            .padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        QuizPromptCard(
                            item = item,
                            promptFocus = promptFocus,
                            promptScroll = promptScroll,
                            promptFocused = promptFocused,
                            optionFocuses = optionFocuses,
                            speechFocus = speechFocus,
                            onPromptFocusChanged = { promptFocused = it },
                            compact = true,
                            showPinyin = showPinyin,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                            // One answer per row: the left pane is as wide as
                            // the figure leaves it, so four answers read as a
                            // vertical list instead of two pill pairs.
                            maxItemsInEachRow = 1,
                        ) {
                            item.options.indices.forEach { index ->
                                optionButton(index)
                            }
                        }
                    }
                    QuizQuestionVisual(
                        item = item,
                        modifier = Modifier
                            .align(Alignment.Top)
                            .size(compactVisualSize),
                    )
                }
            }
            return
        }
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .quizScrollBar(contentScroll, promptFocused)
                    .verticalScroll(contentScroll)
                    .latestBringIntoView(contentScroll)
                    .padding(end = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuizPromptCard(
                    item = item,
                    promptFocus = promptFocus,
                    promptScroll = promptScroll,
                    promptFocused = promptFocused,
                    optionFocuses = optionFocuses,
                    speechFocus = speechFocus,
                    onPromptFocusChanged = { promptFocused = it },
                    compact = true,
                    showPinyin = showPinyin,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .quizScrollBar(optionsScroll, false),
            ) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(optionsScroll)
                        .latestBringIntoView(optionsScroll)
                        .padding(end = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    item.options.indices.forEach { index ->
                        optionButton(index)
                    }
                }
            }
        }
        return
    }

    Column(modifier = modifier.fillMaxWidth()) {
        QuizPromptCard(
            item = item,
            promptFocus = promptFocus,
            promptScroll = promptScroll,
            promptFocused = promptFocused,
            optionFocuses = optionFocuses,
            speechFocus = speechFocus,
            onPromptFocusChanged = { promptFocused = it },
            showPinyin = showPinyin,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 190.dp),
        )
        Spacer(Modifier.height(12.dp))
        // PHONE-SEAM: side by side squeezes the option rows on a portrait phone, so
        // the figure takes the full content width as the first item of the scrolling
        // answer column. TV and wide phones keep the exam layout below.
        if (ProductTraits.isPhone && !phoneIsWide() && hasVisual) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .quizScrollBar(optionsScroll, false)
                    .verticalScroll(optionsScroll)
                    .latestBringIntoView(optionsScroll)
                    .padding(end = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuizQuestionVisual(
                    item = item,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(phoneVisualHeight(item, phoneWindowSize().first - 64.dp)),
                )
                item.options.forEachIndexed { index, _ ->
                    optionButton(index)
                }
            }
        } else {
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                // TV exam layout: a figure question is answered by looking at
                // the picture, so the figure takes the whole body height and
                // grows its width with it while the answers narrow to their
                // minimum readable width. Phones keep the old fixed band; a
                // tablet window is large enough for the exam geometry too.
                val tvVisualSize = if (hasVisual && (!ProductTraits.isPhone || phoneIsTablet())) {
                    quizVisualSize(item, maxHeight, maxWidth)
                } else {
                    null
                }
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .quizScrollBar(optionsScroll, false),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(optionsScroll)
                                .latestBringIntoView(optionsScroll)
                                .padding(end = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            item.options.forEachIndexed { index, _ ->
                                optionButton(index)
                            }
                        }
                    }
                    if (hasVisual) {
                        if (tvVisualSize != null) {
                            QuizQuestionVisual(
                                item = item,
                                modifier = Modifier
                                    .align(Alignment.Top)
                                    .size(tvVisualSize),
                            )
                        } else {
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
    }
}

/**
 * The focusable prompt card. It keeps Up/Down for reading and hands Left/Right
 * (or OK) to the answers, so a long prompt never blocks the D-pad path.
 */
@Composable
private fun QuizPromptCard(
    item: QuizItem,
    promptFocus: FocusRequester,
    promptScroll: ScrollState,
    promptFocused: Boolean,
    optionFocuses: List<FocusRequester>,
    speechFocus: FocusRequester,
    onPromptFocusChanged: (Boolean) -> Unit,
    compact: Boolean = false,
    showPinyin: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val scrollStep = with(LocalDensity.current) { 80.dp.toPx() }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(if (compact) 14.dp else 18.dp))
            .background(if (promptFocused) Palette.FillStrong else Palette.Fill),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { onPromptFocusChanged(it.isFocused) }
                .focusRequester(promptFocus)
                .onKeyEvent { event ->
                    val key = event.nativeKeyEvent.keyCode
                    when (key) {
                        NativeKeyEvent.KEYCODE_DPAD_UP,
                        NativeKeyEvent.KEYCODE_DPAD_DOWN -> {
                            val down = key == NativeKeyEvent.KEYCODE_DPAD_DOWN
                            if (event.type == KeyEventType.KeyDown) {
                                if (!down && promptScroll.value <= 0) {
                                    // Up at the top is the only way into the
                                    // top-right read control, so answering
                                    // downwards never reaches it by accident.
                                    if (event.nativeKeyEvent.repeatCount == 0) {
                                        runCatching { speechFocus.requestFocus() }
                                    }
                                } else if (down && promptScroll.value >= promptScroll.maxValue) {
                                    if (event.nativeKeyEvent.repeatCount == 0) {
                                        optionFocuses.firstOrNull()?.let {
                                            runCatching { it.requestFocus() }
                                        }
                                    }
                                } else {
                                    val delta = when {
                                        down && promptScroll.value < promptScroll.maxValue -> scrollStep
                                        !down && promptScroll.value > 0 -> -scrollStep
                                        else -> 0f
                                    }
                                    if (delta != 0f) {
                                        scope.launch {
                                            promptScroll.animateScrollBy(
                                                delta,
                                                spring(dampingRatio = 1f, stiffness = 500f),
                                            )
                                        }
                                    }
                                }
                            }
                            true
                        }

                        // The prompt keeps Up/Down for reading. Left/Right skip
                        // straight to the answers, so the buttons are reachable
                        // without scrolling a long prompt to its end.
                        NativeKeyEvent.KEYCODE_DPAD_LEFT,
                        NativeKeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (event.type == KeyEventType.KeyDown &&
                                event.nativeKeyEvent.repeatCount == 0
                            ) {
                                optionFocuses.firstOrNull()?.let {
                                    runCatching { it.requestFocus() }
                                }
                            }
                            true
                        }

                        else -> if (event.isSelect()) {
                            if (event.type == KeyEventType.KeyDown) {
                                optionFocuses.firstOrNull()?.let {
                                    runCatching { it.requestFocus() }
                                }
                            }
                            true
                        } else {
                            false
                        }
                    }
                }
                .focusProperties { canFocus = true }
                .focusable()
                // PHONE-SEAM: in the compact landscape pane the card scrolls with
                // the figure, so it must not own a scroll node of its own. The
                // prompt state stays at zero, which keeps the same key path:
                // Up reaches the read control and Down jumps to the answers.
                .then(
                    if (compact) {
                        Modifier
                    } else {
                        Modifier
                            .quizScrollBar(promptScroll, promptFocused)
                            .verticalScroll(promptScroll)
                    },
                )
                .padding(
                    start = if (compact) 14.dp else 18.dp,
                    end = if (compact) 18.dp else 24.dp,
                    top = if (compact) 8.dp else 12.dp,
                    bottom = if (compact) 8.dp else 12.dp,
                ),
        ) {
            val promptStyle = if (compact) Type.Headline else Type.Title
            QuizRubyText(
                text = item.prompt,
                pinyin = item.promptPinyin,
                style = promptStyle.copy(
                    fontSize = promptStyle.fontSize * tabletQuizFontScale(),
                ),
                modifier = Modifier.fillMaxWidth(),
                enabled = showPinyin,
            )
        }
    }
}

internal fun optionLabel(index: Int): String =
    if (index in 0..5) ('A' + index).toString() else (index + 1).toString()
