package com.acplus.tv.ui.policy

import com.planyourtv.quiz.*
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.acplus.tv.R
import com.planyourtv.quiz.QuizRuntime
import com.acplus.tv.system.Sounds
import com.acplus.tv.ui.theme.Glyph
import com.acplus.tv.ui.theme.GlyphIcon
import com.acplus.tv.ui.theme.LocalReducedMotion
import com.acplus.tv.ui.theme.Palette
import com.acplus.tv.ui.theme.Type
import com.planyourtv.policy.quiz.QuizAnswerScope
import com.planyourtv.policy.quiz.QuizCurriculum
import com.planyourtv.policy.quiz.QuizUnitCatalog
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The scope preview shown on the round-start film. It repeats the parent's
 * answer range and the format in the child's words, so a stale scope cannot
 * start a round silently after the phone setting changed.
 */
@Composable
internal fun QuizScopeCard(scope: QuizAnswerScope?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Palette.Fill)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                stringResource(R.string.policy_quiz_scope_label),
                style = Type.Caption.copy(color = Palette.SecondaryLabel),
            )
            Spacer(Modifier.weight(1f))
            BasicText(
                stringResource(R.string.policy_quiz_format_label),
                style = Type.Caption.copy(color = Palette.SecondaryLabel),
            )
            Spacer(Modifier.width(6.dp))
            BasicText(
                stringResource(R.string.policy_quiz_format_mixed),
                style = Type.Caption.copy(
                    color = Palette.Label,
                    fontWeight = FontWeight.W600,
                ),
            )
        }
        Spacer(Modifier.height(3.dp))
        BasicText(
            scopeSummary(scope),
            style = Type.Callout.copy(color = Palette.Label),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The level wheel on the local challenge start film. The parent designs the
 * ordered list on the phone; the child picks one like a game level with the
 * remote's up/down keys. The selected level's scope and stock are repeated
 * below, so a short or changed level is visible before the round starts.
 */
@Composable
internal fun QuizLevelWheel(
    levels: List<QuizRuntime.LevelState>,
    selectedIndex: Int,
    /**
     * PHONE-SEAM: touch screens pass a target here and tap a visible neighbour to move the wheel.
     * TV passes null and keeps the up/down key path untouched.
     */
    onSelect: ((Int) -> Unit)? = null,
    /**
     * PHONE-SEAM: tapping the selected level is the touch equivalent of the remote's OK key, so
     * a wheel face needs no separate start button. TV passes null and starts on OK as before.
     */
    onStart: (() -> Unit)? = null,
    /** Shows the preparing state in the hint while a touch start is in flight. */
    busy: Boolean = false,
    /**
     * Capability note above the level header (cloud TV): read-aloud levels are
     * withheld by QB, so the child never sees them. Null hides the row entirely.
     */
    notice: String? = null,
) {
    val reducedMotion = LocalReducedMotion.current
    val selected = levels.getOrNull(selectedIndex)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Palette.Fill)
            .padding(horizontal = 14.dp, vertical = 9.dp),
    ) {
        if (notice != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(Glyph.Info, Palette.SecondaryLabel, 13.dp)
                Spacer(Modifier.width(6.dp))
                BasicText(
                    notice,
                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(6.dp))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                stringResource(R.string.policy_quiz_scope_label),
                style = Type.Caption.copy(color = Palette.SecondaryLabel),
            )
            Spacer(Modifier.weight(1f))
            BasicText(
                stringResource(
                    when {
                        onSelect != null && busy -> R.string.policy_quiz_preparing
                        onSelect != null -> R.string.policy_quiz_level_tap_hint
                        else -> R.string.policy_quiz_level_hint
                    },
                ),
                style = Type.Caption.copy(color = Palette.SecondaryLabel),
            )
        }
        Spacer(Modifier.height(4.dp))
        if (levels.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(QuizLevelWheelHeight),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    stringResource(R.string.policy_quiz_reason_no_levels),
                    style = Type.Caption.copy(color = Palette.Orange),
                )
            }
        } else {
            // PHONE-SEAM: touch screens can also drag the wheel; each row height of
            // vertical travel moves the selection one level (swipe up = next). TV
            // passes onSelect = null and keeps the up/down key path untouched.
            val latestSelectedIndex by rememberUpdatedState(selectedIndex)
            val latestOnSelect by rememberUpdatedState(onSelect)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(QuizLevelWheelHeight)
                    .then(
                        if (onSelect != null) {
                            Modifier.pointerInput(levels.size) {
                                val stepPx = QuizLevelRowHeight.toPx()
                                var carried = 0f
                                var cursor = 0
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        carried = 0f
                                        cursor = latestSelectedIndex
                                    },
                                    onDragCancel = { carried = 0f },
                                    onDragEnd = { carried = 0f },
                                ) { change, dragAmount ->
                                    // Claim the drag so the dialog's vertical scroll
                                    // does not fight the wheel while it is being turned.
                                    change.consume()
                                    carried += dragAmount
                                    while (carried <= -stepPx) {
                                        carried += stepPx
                                        if (cursor < levels.lastIndex) {
                                            cursor += 1
                                            // Each step of the wheel gives the same click
                                            // as a tap, so a silent swipe cannot be told
                                            // apart from an ignored gesture.
                                            Sounds.select()
                                            latestOnSelect?.invoke(cursor)
                                        }
                                    }
                                    while (carried >= stepPx) {
                                        carried -= stepPx
                                        if (cursor > 0) {
                                            cursor -= 1
                                            Sounds.select()
                                            latestOnSelect?.invoke(cursor)
                                        }
                                    }
                                }
                            }
                        } else {
                            Modifier
                        },
                    )
                    .then(
                        // PHONE-SEAM: the centre row is the selected level, so tapping it is
                        // the touch form of the remote's OK. Neighbour rows are clickable
                        // children and win their own taps, which keeps selection separate.
                        if (onStart != null) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                Sounds.select()
                                onStart()
                            }
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(QuizLevelPillHeight)
                        .clip(RoundedCornerShape(QuizLevelPillHeight / 2))
                        .background(Palette.Focus),
                )
                AnimatedContent(
                    targetState = selectedIndex,
                    transitionSpec = {
                        val durationMillis = if (reducedMotion) 0 else 160
                        if (targetState > initialState) {
                            (slideInVertically(tween(durationMillis)) { it / 6 } +
                                fadeIn(tween(durationMillis))) togetherWith
                                (slideOutVertically(tween(durationMillis)) { -it / 6 } +
                                    fadeOut(tween(durationMillis)))
                        } else {
                            (slideInVertically(tween(durationMillis)) { -it / 6 } +
                                fadeIn(tween(durationMillis))) togetherWith
                                (slideOutVertically(tween(durationMillis)) { it / 6 } +
                                    fadeOut(tween(durationMillis)))
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(QuizLevelWheelHeight)
                        .clipToBounds(),
                    contentAlignment = Alignment.Center,
                    label = "quiz-level",
                ) { value ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        for (offset in -1..1) {
                            val index = value + offset
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(QuizLevelRowHeight)
                                    .then(
                                        // PHONE-SEAM: the neighbouring rows are already the
                                        // visible levels; tapping one selects it. TV keeps null.
                                        if (onSelect != null && offset != 0 && index in levels.indices) {
                                            Modifier.clickable(
                                                interactionSource = remember {
                                                    MutableInteractionSource()
                                                },
                                                indication = null,
                                            ) {
                                                Sounds.select()
                                                onSelect(index)
                                            }
                                        } else {
                                            Modifier
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                val level = levels.getOrNull(index)
                                if (level != null) {
                                    BasicText(
                                        text = "${index + 1} · " + levelWheelLabel(level),
                                        style = when (offset) {
                                            0 -> Type.Headline.copy(color = Palette.OnFocus)
                                            else -> Type.Caption.copy(
                                                color = Palette.Label.copy(alpha = 0.55f),
                                            )
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            BasicText(
                levelSummary(selected),
                style = Type.Caption.copy(color = Palette.SecondaryLabel),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (selected != null) {
                Spacer(Modifier.height(2.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_level_available, selected.available),
                    style = Type.Caption.copy(
                        color = if (selected.available > 0) {
                            Palette.SecondaryLabel
                        } else {
                            Palette.Orange
                        },
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val QuizLevelRowHeight = 30.dp
private val QuizLevelWheelHeight = QuizLevelRowHeight * 3
private val QuizLevelPillHeight = 30.dp

/**
 * PHONE-SEAM: the touch replacement for [QuizLevelWheel]. The 30dp TV rows are below the
 * Android touch-target minimum, and selection and start shared the same tiny centre row, so
 * a child aiming at a level could start the wrong one. This shows three full-width cards
 * (the selected one centred), moves them continuously under a finger and snaps on release,
 * and separates the two actions: tapping a side card centres it, tapping the centred card
 * starts the round. TV never composes this.
 *
 * A level shorter than [requiredCount] is drawn as a warning badge. When [shortBlocks] is
 * true (local bank) a tap on it is passed to [onStart] so the caller shows the existing
 * reason instead of starting; when false (cloud rounds use the available count) the badge
 * is not a blocker and the caller only shows an explanatory line.
 */
@Composable
internal fun QuizLevelCards(
    levels: List<QuizRuntime.LevelState>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onStart: (() -> Unit)?,
    busy: Boolean,
    cardHeight: Dp,
    gap: Dp = 10.dp,
    /**
     * How many cards the viewport shows at once, centered on the cursor. The phone two-pane
     * start face drops to two on a short landscape window so the cards stay thumb-sized, and
     * the portrait single sheet uses two so its QR footer stays above the fold; the TV face and
     * a portrait tablet keep three.
     */
    visibleSlots: Int = 3,
    requiredCount: (QuizRuntime.LevelState) -> Int,
    shortBlocks: Boolean = true,
    sourceLine: String? = null,
    status: String? = null,
    statusColor: Color = Palette.Orange,
    statusOffsetPx: Float = 0f,
    showHint: Boolean = true,
    headerTrailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val slots = visibleSlots.coerceAtLeast(1)
    val stepPx = with(density) { (cardHeight + gap).toPx() }
    val wheelHeight = cardHeight * slots + gap * (slots - 1)
    val lastIndex = levels.lastIndex
    val initialCursor = selectedIndex.coerceIn(0, lastIndex.coerceAtLeast(0))
    var cursor by remember { mutableIntStateOf(initialCursor) }
    // Distance from the resting position, in px. The cards are laid out from it directly, so a
    // finger moves the whole wheel continuously; only the selection re-anchors by one step.
    var offsetPx by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    var settling by remember { mutableStateOf(false) }
    // Bumped to start a snap; reset to 0 to cancel one when a new drag starts.
    var snapRequest by remember { mutableIntStateOf(0) }
    val latestLevels by rememberUpdatedState(levels)
    val latestStepPx by rememberUpdatedState(stepPx)
    val latestOnSelect by rememberUpdatedState(onSelect)

    // The parent remains the source of truth (its three-second refresh can replace the list).
    // Sync only at rest so a refresh can never yank the wheel out from under a finger.
    LaunchedEffect(selectedIndex, dragging, settling, levels.size) {
        if (dragging || settling) return@LaunchedEffect
        val count = levels.size
        if (count == 0) {
            cursor = 0
            offsetPx = 0f
            return@LaunchedEffect
        }
        val target = selectedIndex.coerceIn(0, count - 1)
        if (target != cursor) {
            cursor = target
            offsetPx = 0f
        }
    }

    LaunchedEffect(snapRequest) {
        if (snapRequest == 0) return@LaunchedEffect
        settling = true
        try {
            if (reduced) {
                offsetPx = 0f
            } else {
                animate(
                    initialValue = offsetPx,
                    targetValue = 0f,
                    animationSpec = spring(dampingRatio = 0.82f, stiffness = 620f),
                ) { value, _ -> offsetPx = value }
            }
        } finally {
            settling = false
        }
    }

    val dragState = rememberDraggableState { delta ->
        val count = latestLevels.size
        if (count <= 1) return@rememberDraggableState
        offsetPx += delta
        var changed = false
        // Cross the halfway line instead of one whole card: the wheel follows the finger, and
        // the selected card changes exactly when the new one is visually closest to centre.
        while (offsetPx <= -latestStepPx / 2f && cursor < count - 1) {
            offsetPx += latestStepPx
            cursor += 1
            changed = true
        }
        while (offsetPx >= latestStepPx / 2f && cursor > 0) {
            offsetPx -= latestStepPx
            cursor -= 1
            changed = true
        }
        // No rubber band at the ends: the first/last card simply stops at centre.
        if (cursor == 0 && offsetPx > 0f) offsetPx = 0f
        if (cursor == count - 1 && offsetPx < 0f) offsetPx = 0f
        if (changed) {
            Sounds.select()
            latestOnSelect(cursor)
        }
    }

    fun onCardTap(index: Int) {
        if (busy || dragging || settling) return
        if (index == cursor) {
            onStart?.let {
                Sounds.select()
                it()
            }
            return
        }
        // Keep the tapped card under the finger, then let the snap carry it to centre.
        offsetPx += (index - cursor) * latestStepPx
        cursor = index
        Sounds.select()
        latestOnSelect(index)
        settling = true
        snapRequest += 1
    }

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                stringResource(R.string.policy_quiz_scope_label),
                style = Type.Caption.copy(color = Palette.SecondaryLabel),
            )
            Spacer(Modifier.weight(1f))
            if (levels.isNotEmpty()) {
                BasicText(
                    stringResource(
                        R.string.policy_quiz_level_position,
                        selectedIndex.coerceIn(0, lastIndex) + 1,
                        levels.size,
                    ),
                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                )
            }
            if (headerTrailing != null) {
                Spacer(Modifier.width(10.dp))
                headerTrailing()
            }
        }
        Spacer(Modifier.height(4.dp))
        if (levels.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(wheelHeight)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Palette.Fill.copy(alpha = 0.6f)),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    stringResource(R.string.policy_quiz_reason_no_levels),
                    style = Type.Callout.copy(color = Palette.SecondaryLabel),
                )
            }
        } else {
            val centerYPx = with(density) { ((wheelHeight - cardHeight) / 2).toPx() }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(wheelHeight)
                    .clipToBounds()
                    .draggable(
                        state = dragState,
                        orientation = Orientation.Vertical,
                        enabled = levels.size > 1 && !busy,
                        onDragStarted = { _ ->
                            // A new touch during a snap takes over from where the wheel is now.
                            snapRequest = 0
                            dragging = true
                            settling = false
                        },
                        onDragStopped = { velocity ->
                            dragging = false
                            val count = latestLevels.size
                            if (count > 1) {
                                // A flick is worth at most two levels; a full-range fling on a
                                // 20-level list would skip most of the parent's order.
                                val steps = (-velocity / latestStepPx / 3f)
                                    .roundToInt()
                                    .coerceIn(-2, 2)
                                if (steps != 0) {
                                    val target = (cursor + steps).coerceIn(0, count - 1)
                                    if (target != cursor) {
                                        offsetPx += (target - cursor) * latestStepPx
                                        cursor = target
                                        Sounds.select()
                                        latestOnSelect(target)
                                    }
                                }
                            }
                            if (offsetPx != 0f) {
                                settling = true
                                snapRequest += 1
                            } else {
                                settling = false
                            }
                        },
                    ),
            ) {
                levels.forEachIndexed { index, level ->
                    val isCenter = index == cursor
                    val dense = cardHeight < 78.dp
                    val shape = RoundedCornerShape(if (dense) 14.dp else 18.dp)
                    val required = requiredCount(level)
                    val short = level.available < required
                    val shortBlocked = short && shortBlocks
                    val stockText = if (shortBlocked) {
                        stringResource(R.string.policy_quiz_level_short_badge)
                    } else {
                        stringResource(
                            R.string.policy_quiz_level_stock_compact,
                            level.available,
                        )
                    }
                    val enabled = !busy && !dragging && !settling
                    val nameStyle = when {
                        dense -> Type.Headline.copy(fontSize = 14.sp)
                        cardHeight >= 100.dp -> Type.Title.copy(fontSize = 18.sp)
                        else -> Type.Headline.copy(fontSize = 16.sp)
                    }
                    val secondary = if (isCenter) {
                        Palette.OnFocus.copy(alpha = 0.62f)
                    } else {
                        Palette.SecondaryLabel
                    }
                    val stockColor = when {
                        shortBlocked -> if (isCenter) {
                            Palette.OnFocus.copy(alpha = 0.78f)
                        } else {
                            Palette.Orange
                        }
                        else -> secondary
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(cardHeight)
                            .offset {
                                IntOffset(
                                    x = 0,
                                    y = (
                                        centerYPx +
                                            (index - cursor) * latestStepPx +
                                            offsetPx
                                        ).roundToInt(),
                                )
                            }
                            .graphicsLayer {
                                val distance = abs(
                                    (index - cursor) * latestStepPx + offsetPx,
                                ) / latestStepPx
                                // Cards in the centre are fully lit; a half-card away dims a
                                // little and the next card a little more, without ever hiding
                                // the level the child is aiming at.
                                alpha = (1f - (distance.coerceIn(0f, 1.6f) / 1.6f) * 0.42f)
                                    .coerceIn(0.55f, 1f)
                            }
                            .clip(shape)
                            .background(
                                if (isCenter) Palette.Focus else Palette.FillStrong.copy(alpha = 0.92f),
                            )
                            .then(
                                if (isCenter) {
                                    Modifier
                                } else {
                                    Modifier.border(1.dp, Palette.Hairline, shape)
                                },
                            )
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                enabled = enabled,
                                onClick = { onCardTap(index) },
                            )
                            .padding(
                                horizontal = if (dense) 10.dp else 14.dp,
                                vertical = if (dense) 8.dp else 10.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(if (dense) 32.dp else 40.dp)
                                .clip(RoundedCornerShape(if (dense) 10.dp else 12.dp))
                                .background(
                                    if (isCenter) {
                                        Palette.OnFocus.copy(alpha = 0.10f)
                                    } else {
                                        Palette.Fill
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            BasicText(
                                (index + 1).toString().padStart(2, '0'),
                                style = (if (dense) Type.Caption else Type.Callout).copy(
                                    color = if (isCenter) Palette.OnFocus else Palette.SecondaryLabel,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                        }
                        Spacer(Modifier.width(if (dense) 10.dp else 14.dp))
                        Column(Modifier.weight(1f)) {
                            BasicText(
                                levelWheelLabel(level),
                                style = nameStyle.copy(
                                    color = if (isCenter) Palette.OnFocus else Palette.Label,
                                ),
                                maxLines = if (dense) 1 else 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!dense) {
                                Spacer(Modifier.height(2.dp))
                                BasicText(
                                    levelSummary(level),
                                    style = Type.Caption.copy(color = secondary),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(horizontalAlignment = Alignment.End) {
                            BasicText(
                                stockText,
                                style = Type.Caption.copy(
                                    color = stockColor,
                                    fontWeight = if (shortBlocked) {
                                        FontWeight.SemiBold
                                    } else {
                                        FontWeight.Medium
                                    },
                                ),
                                maxLines = 1,
                            )
                            if (isCenter && onStart != null && !shortBlocked) {
                                Spacer(Modifier.height(2.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    GlyphIcon(Glyph.Play, Palette.OnFocus, 13.dp)
                                    if (!dense) {
                                        Spacer(Modifier.width(4.dp))
                                        BasicText(
                                            stringResource(R.string.policy_quiz_level_start_cue),
                                            style = Type.Caption.copy(
                                                color = Palette.OnFocus.copy(alpha = 0.78f),
                                            ),
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (sourceLine != null && levels.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            BasicText(
                sourceLine,
                style = Type.Caption.copy(color = Palette.SecondaryLabel),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (status != null) {
            Spacer(Modifier.height(4.dp))
            BasicText(
                text = status,
                style = Type.Caption.copy(color = statusColor),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.offset {
                    IntOffset(statusOffsetPx.roundToInt(), 0)
                },
            )
        }
        if (showHint && levels.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            BasicText(
                stringResource(
                    if (busy) {
                        R.string.policy_quiz_preparing
                    } else {
                        R.string.policy_quiz_level_tap_hint
                    },
                ),
                style = Type.Caption.copy(color = Palette.SecondaryLabel),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun levelWheelLabel(level: QuizRuntime.LevelState): String =
    level.name.ifBlank { levelSummary(level) }

/**
 * A mixed package names its source count; a single custom level names its tag;
 * wrong review has its own title; and only single course levels have a scope.
 */
@Composable
private fun levelSummary(level: QuizRuntime.LevelState?): String =
    when {
        level == null -> scopeSummary(null)
        // A cloud level has no local curriculum scope: the question bank owns it.
        // 年级紧随题库名称展示，家长切换年级后可直接核对题库实际使用的年级。
        level.isCloud -> gradeLabel(level.grade)?.let { grade ->
            stringResource(R.string.policy_quiz_scope_cloud_level_grade, grade)
        } ?: stringResource(R.string.policy_quiz_scope_cloud_level)
        level.packageSourceCount > 1 ->
            stringResource(R.string.policy_quiz_scope_mixed_level, level.packageSourceCount)
        level.wrongReview -> stringResource(R.string.policy_quiz_scope_wrong_review)
        level.presetBank != null -> stringResource(R.string.policy_quiz_scope_preset_life)
        level.isCustom -> stringResource(R.string.policy_quiz_scope_custom_tag, level.tagName)
        else -> scopeSummary(level.scope)
    }

/**
 * The grade label the question bank runs with, named by the bundled curriculum
 * so the TV and phone page use the same wording. Null = the source reported no
 * grade (old question-bank service / no scope); the UI then omits it entirely
 * instead of inventing a placeholder.
 */
internal fun gradeLabel(no: Int?): String? {
    if (no == null) return null
    val labels = QuizCurriculum.current()?.grade(no)?.labels
    val language = Locale.getDefault().language
    return labels?.let { it[language] ?: it["en"] ?: it["zh"] } ?: no.toString()
}

@Composable
internal fun scopeSummary(scope: QuizAnswerScope?): String {
    if (scope == null) return stringResource(R.string.policy_quiz_scope_any)
    val curriculum = QuizCurriculum.current()
    val language = Locale.getDefault().language
    // The bundled curriculum owns these labels so the TV and phone page always
    // name a subject or textbook the same way.
    fun label(labels: Map<String, String>?, fallback: String): String =
        labels?.let { it[language] ?: it["en"] ?: it["zh"] } ?: fallback

    val grade = label(curriculum?.grade(scope.grade)?.labels, scope.grade.toString())
    val subject = label(curriculum?.subject(scope.subject)?.labels, scope.subject)
    val textbook = label(
        curriculum?.textbooks?.firstOrNull { it.id == scope.textbook }?.labels,
        scope.textbook,
    )
    val semester = stringResource(
        if (scope.semester == 2) {
            R.string.policy_quiz_semester_second
        } else {
            R.string.policy_quiz_semester_first
        },
    )
    val topic = when (scope.scopeType.uppercase(Locale.ROOT)) {
        "UNIT" -> QuizUnitCatalog.current()?.unitTitle(
            scope.grade,
            scope.semester,
            scope.subject,
            scope.textbook,
            scope.unitNo ?: 1,
        ) ?: stringResource(R.string.policy_quiz_scope_unit, scope.unitNo ?: 1)
        "FINAL" -> stringResource(R.string.policy_quiz_scope_final)
        "REVIEW" -> stringResource(R.string.policy_quiz_scope_review)
        else -> stringResource(R.string.policy_quiz_scope_midterm)
    }
    val difficulty = when (scope.difficulty?.uppercase(Locale.ROOT)) {
        "EASY" -> stringResource(R.string.policy_quiz_difficulty_easy)
        "MEDIUM" -> stringResource(R.string.policy_quiz_difficulty_medium)
        "HARD" -> stringResource(R.string.policy_quiz_difficulty_hard)
        else -> null
    }
    return listOf(grade, subject, semester, textbook, topic, difficulty)
        .filterNotNull()
        .joinToString(" · ")
}
