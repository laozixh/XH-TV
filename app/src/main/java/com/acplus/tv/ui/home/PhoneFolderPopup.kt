package com.acplus.tv.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.acplus.tv.apps.AppEntry
import com.acplus.tv.ui.PhoneLayout
import com.acplus.tv.ui.components.consumeTaps
import com.acplus.tv.ui.components.dismissOnTap
import com.acplus.tv.ui.components.liquidGlass
import com.acplus.tv.ui.phoneWindowSize
import com.acplus.tv.ui.theme.Motion
import com.acplus.tv.ui.theme.Type

/**
 * PHONE-SEAM: an open folder on the phone, as the iPad and AOSP Launcher3 open one — a card
 * floating over Home, not a full screen (Launcher3's PopupContainer over the workspace). Home
 * stays visible and dimmed behind it, so a finger can carry an app out of the folder and drop it
 * anywhere on the grid (Launcher3: the folder closes as the drag leaves it, and Workspace.onDrop
 * decides what the drop point means).
 *
 * The card reports its window bounds through [onCardBounds]; Home decides whether a dragged finger
 * has left it. The picked-up app is hidden in place ([dragKey]) while Home draws the tile that
 * follows the finger above the card, so the drag can cross the card's edge without losing its
 * gesture (the source tile must stay composed for the whole drag; only the card fades).
 *
 * The TV keeps [FolderView] whole-screen; this composable is only called when ProductTraits says
 * the shell is the phone one.
 */
@Composable
fun PhoneFolderPopup(
    name: String?,
    apps: List<AppEntry>,
    /** Open; the popup may still be on screen under its app's menu without taking taps. */
    visible: Boolean,
    enabled: Boolean,
    tileW: Dp,
    tileH: Dp,
    columns: Int,
    /** The app a finger picked up, drawn greyed out in place; Home draws it following the finger. */
    dragKey: String?,
    /** Finger drag-to-rearrange, as on the home grid. */
    canDrag: Boolean,
    /** The drag left the card: the card fades away but stays composed until the drop ends. */
    dragHidden: Boolean,
    onDragStart: (AppEntry, Rect, Offset) -> Unit,
    onDrag: (AppEntry, Offset) -> Unit,
    onDragEnd: (AppEntry, moved: Boolean) -> Unit,
    onDragCancel: (AppEntry) -> Unit,
    onCardBounds: (Rect) -> Unit,
    onLaunch: (AppEntry, Rect?) -> Unit,
    onLongPress: (AppEntry, Rect?) -> Unit,
    onDismiss: () -> Unit,
) {
    val shownName = rememberLatest(name) ?: return
    val shownApps = rememberLatest(apps.takeIf { it.isNotEmpty() }) ?: return
    val requesters = remember { HashMap<String, FocusRequester>() }
    fun requester(key: String) = requesters.getOrPut(key) { FocusRequester() }
    val scroll = rememberScrollState()
    val (windowWidth, windowHeight) = phoneWindowSize()

    BackHandler(enabled = visible && enabled, onBack = onDismiss)

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200, easing = Motion.EaseOut)) +
            scaleIn(tween(300, easing = Motion.Drawer), initialScale = 0.94f),
        exit = fadeOut(tween(150, easing = Motion.EaseOut)) +
            scaleOut(tween(150, easing = Motion.EaseOut), targetScale = 0.97f),
        modifier = Modifier.fillMaxSize(),
    ) {
        // The card fades as the drag leaves it, but its content stays composed: the dragged tile
        // owns the pointer gesture, and removing it would drop every MOVE and the UP with it.
        val fade by animateFloatAsState(
            targetValue = if (dragHidden) 0f else 1f,
            animationSpec = tween(160, easing = Motion.EaseOut),
            label = "folder-popup-drag-fade",
        )
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = fade }) {
            Box(
                Modifier
                    .fillMaxSize()
                    .dismissOnTap(onDismiss)
                    .background(Color.Black.copy(alpha = 0.40f)),
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = PhoneLayout.overlayMargin),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.widthIn(max = PhoneLayout.dialogMaxWidth).fillMaxWidth()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = windowHeight * PhoneLayout.overlayMaxHeightFraction)
                            .consumeTaps()
                            .liquidGlass(24.dp)
                            .onGloballyPositioned { onCardBounds(it.boundsInWindow()) }
                            .padding(
                                start = 20.dp,
                                end = 20.dp,
                                top = 22.dp,
                                bottom = 22.dp,
                            ),
                    ) {
                        BasicText(
                            shownName,
                            style = Type.LargeTitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(16.dp))
                        // The grid takes what height the title leaves; more rows than fit scroll.
                        BoxWithConstraints(Modifier.weight(1f, fill = false)) {
                            val gap = PhoneLayout.folderGap(maxWidth, tileW, columns)
                            val rowSpace = PhoneLayout.nameRoom + PhoneLayout.rowGap(windowWidth)
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(scroll)
                                    // The last row's name is drawn below the tile's box; keep it
                                    // off the card's bottom edge at the end of the scroll.
                                    .padding(bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(rowSpace),
                            ) {
                                shownApps.chunked(columns).forEach { row ->
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(gap),
                                    ) {
                                        row.forEach { app ->
                                            AppTile(
                                                app = app,
                                                width = tileW,
                                                height = tileH,
                                                focusRequester = requester(app.key),
                                                enabled = enabled,
                                                moving = false,
                                                // The tile following the finger replaces this one
                                                // while it is out (Home draws it above the card).
                                                opacity = { if (app.key == dragKey) 0f else 1f },
                                                onFocused = {},
                                                onClick = { bounds -> if (dragKey == null) onLaunch(app, bounds) },
                                                onLongPress = { bounds -> if (dragKey == null) onLongPress(app, bounds) },
                                                nameAlways = true,
                                                onDragStart = if (canDrag) {
                                                    { bounds, grab ->
                                                        if (bounds != null) onDragStart(app, bounds, grab)
                                                    }
                                                } else null,
                                                onDrag = if (canDrag) { { delta -> onDrag(app, delta) } } else null,
                                                onDragEnd = if (canDrag) { { moved -> onDragEnd(app, moved) } } else null,
                                                onDragCancel = if (canDrag) { { onDragCancel(app) } } else null,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}