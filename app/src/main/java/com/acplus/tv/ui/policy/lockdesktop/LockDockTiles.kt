package com.acplus.tv.ui.policy.lockdesktop

import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import com.acplus.tv.ui.home.AppTile
import com.acplus.tv.ui.theme.LocalReducedMotion
import kotlin.math.roundToInt

/**
 * Finger drag callbacks for the phone shell. Fixed action cards never receive them: only the
 * policy apps and folder tiles can be picked up.
 */
internal class LockDockDrag(
    val onStart: (LockDockItem, Rect?, Offset) -> Unit,
    val onDrag: (LockDockItem, Offset) -> Unit,
    val onEnd: (LockDockItem, Boolean) -> Unit,
    val onCancel: (LockDockItem) -> Unit,
)

/**
 * The child desktop's tiles, drawn in one full-canvas layer that scrolls as Home's content does.
 * Geometry, focus zoom, press bounce, ring, shadow and sounds all come from [AppTile]; this file
 * places the tiles and forwards focus, click, long-press and phone drag callbacks, so the TV dock
 * and the phone desktop differ only in what they pass in.
 *
 * [moving] enters the TV's move mode: the fixed actions leave focus search so the D-pad stays
 * among the tiles that can be a target, and [movingKey] is the icon being carried (the item key),
 * which wobbles like Home's moving app. The two are separate because an icon carried out of a
 * folder has no tile of its own on the desktop. [dragKey] and [mergeTargetKey] are the phone's
 * finger drag: the icon under the finger and the tile a drop would fold into.
 */
@Composable
internal fun LockDockTiles(
    items: List<LockDockItem>,
    metrics: LockDockMetrics,
    state: LockDockState,
    requesters: Map<String, FocusRequester>,
    firstFocus: FocusRequester,
    startFocus: FocusRequester,
    resetFocus: Boolean,
    /** False while a modal sheet owns the screen; keeps every tile out of focus search. */
    interactive: Boolean,
    /** False while an action message uses the line under the dock, so a name cannot overlap it. */
    showNames: Boolean,
    /** PHONE-SEAM: draw every name under its icon, focused or not. */
    nameAlways: Boolean = false,
    movingKey: String? = null,
    /** The TV's move mode is on: fixed actions are not drop targets and leave focus search. */
    moving: Boolean = movingKey != null,
    dragKey: String? = null,
    mergeTargetKey: String? = null,
    /** The finger's content position of the tile [dragKey] names; it follows the finger there. */
    dragPosition: (() -> Offset)? = null,
    onFocused: (LockDockItem) -> Unit,
    onClick: (LockDockItem, Rect?) -> Unit,
    onLongPress: (LockDockItem, Rect?) -> Unit,
    drag: LockDockDrag? = null,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val density = LocalDensity.current
    val reducedMotion = LocalReducedMotion.current
    val columns = metrics.columns
    val rowEnd = items.lastIndex
    val collapsePx = with(density) { metrics.collapse.toPx() }
    val firstEnabledKey = items.firstOrNull { it.enabled }?.key

    // The row the scroll follows. Only a row change recomposes the dock; moves within a row only
    // update the stored index. Focusing the status badge above the grid (resetFocus) returns to
    // the shelf, as Up on Home does.
    val targetRow by remember(metrics, resetFocus) {
        derivedStateOf {
            if (resetFocus) return@derivedStateOf 0
            val index = state.focusedIndex ?: return@derivedStateOf 0
            if (index !in 0 until metrics.tileCount) return@derivedStateOf 0
            index / columns
        }
    }
    val maxScrollPx = with(density) { metrics.maxScroll.toPx() }.coerceAtLeast(0f)
    val targetPx = with(density) { metrics.scrollFor(targetRow).toPx() }
    LaunchedEffect(targetPx, maxScrollPx, state.dragLive) {
        state.scroll.updateBounds(0f, maxScrollPx)
        // PHONE-SEAM: the finger owns the scroll while an icon is picked up, as on Home. The
        // pick-up takes focus, and retargeting the shelf row here animated the whole layer —
        // the lifted icon with it — out from under the still finger: a long press "threw" the
        // icon about three rows above the touch (owner report, 2026-12-05). Home has the same
        // gate; this dock was missing it. A drag start also cancels an in-flight retarget.
        if (state.dragLive) return@LaunchedEffect
        // PHONE-SEAM: a phone drag that scrolled the grid leaves it where the finger released
        // it. Retargeting here on release sprang the grid back to the row the icon was picked
        // up from (usually the bottom), so a drag into the top rows could not stay there. The
        // flag is cleared by the next explicit focus change (onFocused below); the TV never
        // sets it, so its focus-follow scroll is unchanged.
        if (state.fingerScrolled) return@LaunchedEffect
        if (reducedMotion) {
            state.scroll.snapTo(targetPx)
        } else {
            // Home's own scroll: a quick second press retargets the spring mid-flight.
            state.scroll.animateTo(targetPx, spring(dampingRatio = 1f, stiffness = 280f))
        }
    }

    // One full-canvas layer for the grid, scrolled as Home's own content is. Tiles keep their
    // grid slots and the whole layer moves, so focus search and the scroll travel together.
    Box(
        modifier
            .fillMaxSize()
            .offset { IntOffset(0, -state.scroll.value.roundToInt()) },
    ) {
        items.forEachIndexed { index, item ->
            key(item.key) {
                val (x, y) = metrics.slot(index)
                val slot = with(density) { IntOffset(x.roundToPx(), y.roundToPx()) }
                // The finger's offset is read inside the layout lambda: a drag moves only the
                // tile's placement, never recomposing the grid frame by frame.
                fun placed(): IntOffset {
                    val at = dragPosition?.takeIf { item.key == dragKey }?.invoke() ?: return slot
                    return IntOffset(at.x.roundToInt(), at.y.roundToInt())
                }
                val requester = when {
                    item.key == firstEnabledKey -> firstFocus
                    item is LockDockItem.Action && item.slot.id == LockDockId.START -> startFocus
                    else -> requesters.getValue(item.key)
                }
                // A fixed action card is never a move target, so it leaves focus search while an
                // icon is picked up and the D-pad stays among the tiles a drop can land on.
                val enabled = item.enabled && interactive &&
                    (!moving || item !is LockDockItem.Action)
                // Only policy apps and folder tiles can be picked up; the fixed action cards keep
                // the tap/long-press pair.
                val handlers = drag?.takeIf { item !is LockDockItem.Action }
                AppTile(
                    app = item.app,
                    width = metrics.tileW,
                    height = metrics.tileH,
                    focusRequester = requester,
                    enabled = enabled,
                    moving = item.key == movingKey,
                    // Disabled action cards already use the supplied gray artwork; dimming again
                    // would double-gray the picture. Real app icons have no gray variant, so the
                    // quiz triggers dim themselves while the quiz cannot be opened; a folder of
                    // nothing but those follows them.
                    opacity = {
                        if (!item.enabled && item !is LockDockItem.Action) 0.35f else 1f
                    },
                    onFocused = {
                        state.focusedIndex = index
                        // An explicit focus move takes the scroll back from the finger drag.
                        state.fingerScrolled = false
                        onFocused(item)
                    },
                    onClick = { bounds -> onClick(item, bounds) },
                    onLongPress = { bounds -> onLongPress(item, bounds) },
                    modifier = Modifier
                        .offset { placed() }
                        .then(
                            // Rows below the shelf stay out of sight until the grid scrolls to
                            // them, as Home's do. The icon under the finger is exempt: its
                            // alpha must not follow the scroll, or it faded out mid-drag as the
                            // edge scroll brought the grid back to the clock (Home already
                            // exempts the dragged tile the same way).
                            if (item.key != dragKey && index >= metrics.hiddenFrom) {
                                // No offscreen buffer: it would clip the focus frame to the tile.
                                Modifier.graphicsLayer {
                                    alpha = (state.scroll.value / collapsePx * 2.5f)
                                        .coerceIn(0f, 1f)
                                    compositingStrategy = CompositingStrategy.ModulateAlpha
                                }
                            } else {
                                Modifier
                            },
                        ),
                    // Fixed action cards are whole pictures whose names are already in the art.
                    showName = showNames && item !is LockDockItem.Action,
                    // The dock row sits on the plate; its name must not step down past the frame.
                    nameOnPlate = metrics.plateOn && index < columns,
                    nameAlways = nameAlways,
                    lifted = item.key == dragKey,
                    mergeTarget = item.key == mergeTargetKey,
                    rowEnd = index % columns == columns - 1 || index == rowEnd,
                    onDragStart = handlers?.let { h -> { bounds, grab -> h.onStart(item, bounds, grab) } },
                    onDrag = handlers?.let { h -> { offset -> h.onDrag(item, offset) } },
                    onDragEnd = handlers?.let { h -> { moved -> h.onEnd(item, moved) } },
                    onDragCancel = handlers?.let { h -> { h.onCancel(item) } },
                )
            }
        }
    }
}