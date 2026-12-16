package com.acplus.tv.ui.policy.lockdesktop

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.KeyEvent as NativeKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.acplus.tv.ProductTraits
import com.acplus.tv.apps.AppEntry
import com.acplus.tv.apps.FOLDER_KEY_PREFIX
import com.acplus.tv.apps.Folder
import com.acplus.tv.apps.SourceLooks
import com.acplus.tv.settings.AerialSettings
import com.acplus.tv.ui.PhoneLayout
import com.acplus.tv.ui.home.AppMenu
import com.acplus.tv.ui.home.FolderView
import com.acplus.tv.ui.home.LocalChildMenu
import com.acplus.tv.ui.home.homeGridColumns
import com.acplus.tv.ui.phoneWindowSize
import com.acplus.tv.ui.home.PlatePadH
import com.acplus.tv.ui.home.PlatePadV
import com.acplus.tv.ui.home.gridGap
import com.acplus.tv.ui.home.restTileWidth

/**
 * The lock desktop's shared left edge: the clock, the estimate band, the dock row and its hint all
 * start on this margin, which is Aerial's own grid margin. PHONE-SEAM: the phone shell keeps the
 * same margin as its Home grid instead (32dp on phones, 40dp on tablets); TV stays at Aerial's
 * 56dp. Read it only inside composition: the phone margin follows the window width.
 */
internal val LockDesktopStart: Dp
    @Composable get() = lockDesktopStartAtWindow()

/** [LockDesktopStart] for the window in front, callable from non-composable geometry. */
@Composable
internal fun lockDesktopStartAtWindow(): Dp =
    if (ProductTraits.isPhone) PhoneLayout.gridMargin(phoneWindowSize().first) else 56.dp

/** Home's shelf constants (HomeScreen.GridMetrics), for the lock screen's dock row. */
private val LockDockScreenW = 960.dp
private val LockDockScreenH = 540.dp
private val LockDockRowNameRoom = 50.dp
private val LockDockPlateMarginBottom = 30.dp
private val LockDockPeekClearance = 12.dp
private val LockDockHintGap = 4.dp
private val LockDockRowAboveTop = 72.dp

/**
 * Aerial's one-row grid, reproduced for the lock desktop: the dock is the top row on the glass
 * plate, and the parent's study apps continue in the rows below, scrolling up as on Home. Real
 * app tiles name the focused app under it, as Home does; the fixed action cards already carry
 * their names in their artwork and draw no second label. The rows already reserve name room, so
 * Home's two-row shelf and the extra name room on its plate do not apply here.
 */
internal data class LockDockMetrics(
    val columns: Int,
    val tileCount: Int,
    val rows: Int,
    val tileW: Dp,
    val tileH: Dp,
    val gap: Dp,
    val left: Dp,
    val top: Dp,
    val rowWidth: Dp,
    val plateOn: Boolean,
    val peek: Boolean,
    val pitchX: Dp,
    val pitchY: Dp,
    val restY: Dp,
    val collapse: Dp,
    /** The screen height these numbers were laid out for; TV's 540dp unless on a phone. */
    val screenH: Dp = LockDockScreenH,
    /**
     * PHONE-SEAM: room under the last row at the end of the scroll. 36dp keeps the row clear of
     * the screen edge; a phone adds [LockDockSearchBarClearance] so the bottom search box that
     * slides in at that point never sits over the row's name.
     */
    val bottomRoom: Dp = 36.dp,
) {
    /** The plate's bottom, or the top row's bottom when Home draws no plate. */
    val shelfBottom: Dp
        get() = top + tileH + if (plateOn) PlatePadV else 0.dp

    /** Just under the shelf, in the little space Home leaves below its top row. */
    val hintTop: Dp get() = shelfBottom + LockDockHintGap

    val plateLeft: Dp get() = left - PlatePadH
    val plateTop: Dp get() = top - PlatePadV
    val plateRight: Dp get() = left + rowWidth + PlatePadH

    /** Rows below the shelf wait for the scroll unless the next one peeks under it. */
    val hiddenFrom: Int get() = if (peek) Int.MAX_VALUE else columns

    fun slot(index: Int): Pair<Dp, Dp> =
        (left + pitchX * (index % columns)) to (top + pitchY * (index / columns))

    /**
     * How far the grid scrolls for a row: Home's own limit, keeping the row above in view and the
     * bottom of the last row clear of the screen edge.
     */
    fun scrollFor(row: Int): Dp {
        if (row <= 0) return 0.dp
        val wanted = top + pitchY * row - restY
        val bottom = top + pitchY * rows + bottomRoom - screenH
        return minOf(wanted, maxOf(bottom, top + pitchY - restY))
    }

    val maxScroll: Dp get() = scrollFor(rows - 1).coerceAtLeast(0.dp)
}

/**
 * Aerial's desktop geometry for the lock's dock row and the grid below it, on the 960×540 dp
 * canvas. The same `peekNextRow`, `homePlate` and `homeColumns` settings move both screens.
 *
 * PHONE-SEAM: the phone shell passes its real window size so the row is laid out on the screen
 * it actually has; the defaults keep every TV call exactly as it was.
 */
internal fun lockDockMetrics(
    columns: Int,
    tiles: Int,
    screenW: Dp = LockDockScreenW,
    screenH: Dp = LockDockScreenH,
    start: Dp = 56.dp,
): LockDockMetrics {
    val cols = columns.coerceAtLeast(1)
    val count = tiles.coerceAtLeast(0)
    val rows = ((count + cols - 1) / cols).coerceAtLeast(1)
    // PHONE-SEAM: square icons and Home's row pitch on the phone; TV's 16:9 tiles otherwise.
    val phone = ProductTraits.isPhone
    val tileW = restTileWidth(screenW, screenH, cols)
    val tileH = if (phone) tileW else tileW * 9f / 16f
    val gap = gridGap(cols, screenW, screenH)
    val pitchX = tileW + gap
    val pitchY = if (phone) PhoneLayout.rowPitch(tileH, screenW) else tileH + LockDockRowNameRoom
    val plateOn = AerialSettings.homePlate
    // PHONE-SEAM: the phone lock dock does not peek the next row, matching the parent home.
    val peek = AerialSettings.peekNextRow && !ProductTraits.isPhone
    val plateMarginBottom =
        if (phone) PhoneLayout.dockMarginBottom(screenW, screenH) else LockDockPlateMarginBottom
    val top = when {
        peek -> screenH - pitchY - LockDockPeekClearance
        plateOn -> screenH - tileH - (plateMarginBottom + PlatePadV)
        else -> screenH - tileH - 70.dp
    }
    val restY = maxOf(screenH * 0.37f, LockDockRowAboveTop + pitchY)
    val collapse = (top - restY).coerceAtLeast(pitchY / 2)
    val rowWidth = tileW * cols + gap * (cols - 1).coerceAtLeast(0)
    return LockDockMetrics(
        columns = cols,
        tileCount = count,
        rows = rows,
        tileW = tileW,
        tileH = tileH,
        gap = gap,
        left = start,
        top = top,
        rowWidth = rowWidth,
        plateOn = plateOn,
        peek = peek,
        pitchX = pitchX,
        pitchY = pitchY,
        restY = restY,
        collapse = collapse,
        screenH = screenH,
        bottomRoom = if (phone) 36.dp + LockDockSearchBarClearance else 36.dp,
    )
}

/**
 * [lockDockMetrics] for the window actually in front: the TV canvas on a TV build, the real
 * window on the phone shell. Both the dock and the plate behind it ask here, so they always agree.
 */
@Composable
internal fun lockDockMetricsAtWindow(columns: Int, tiles: Int): LockDockMetrics =
    if (ProductTraits.isPhone) {
        val (width, height) = phoneWindowSize()
        // PHONE-SEAM: the dock and the rows under it stop above the system navigation bar (the
        // 3-button keys are always visible there; gesture navigation only takes a thin strip),
        // while the wallpaper keeps the whole window. TV hides its bars and keeps its canvas.
        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        lockDockMetrics(columns, tiles, width, height - navBottom, lockDesktopStartAtWindow())
    } else {
        lockDockMetrics(columns, tiles)
    }

/**
 * Shared by the dock, the backdrop's plate and the identity above it: the grid's scroll and the
 * index of the dock tile holding focus. The scroll is read in draw or layout only, so entering
 * the grid does not recompose the lock screen frame by frame.
 */
@Stable
internal class LockDockState {
    val scroll = Animatable(0f)
    var focusedIndex by mutableStateOf<Int?>(null)

    /** The folder whose overlay is open, by store key (`folder:<id>`); null when none is. */
    var openFolderId by mutableStateOf<String?>(null)

    /** The store key of the icon the TV's move mode has picked up; null when not moving. */
    var movingKey by mutableStateOf<String?>(null)

    /** The folder the moving icon came out of, by store key; null when it came from the desktop. */
    var movingFromFolderId by mutableStateOf<String?>(null)

    /** A tile to take focus once the next arrangement is composed, by store key. */
    var pendingFocusKey by mutableStateOf<String?>(null)

    /** The app or folder tile whose Home menu is open; null while no menu is. */
    var menuTarget by mutableStateOf<LockDockMenuTarget?>(null)

    /** The menu's anchor on screen, from the tile's own bounds. */
    var menuAnchor by mutableStateOf<Rect?>(null)

    /**
     * The menu's Move carried an app inside the open folder: the folder stays up and the D-pad
     * reorders its children, exactly as Home's in-folder move does. Distinct from a pickup
     * ([movingKey] with [movingFromFolderId] null on the desktop) and from moving an app out
     * ([movingFromFolderId] set, the folder closed).
     */
    var movingInsideFolder by mutableStateOf(false)

    // PHONE-SEAM: the finger drag, ported from Home's phone grid. [dragKey] is the AppTile key
    // of the icon under the finger (a LockDockItem key from the desktop, a child's package name
    // from inside a folder), [dragPos] its content offset as it follows the finger, and
    // [mergeHover] the index of the tile a release would fold it into.
    var dragKey by mutableStateOf<String?>(null)
    var dragFrom by mutableIntStateOf(-1)
    var dragBounds by mutableStateOf<Rect?>(null)
    var dragLive by mutableStateOf(false)
    var dragPos by mutableStateOf(Offset.Zero)
    var dragGrab by mutableStateOf(Offset.Zero)
    var mergeHover by mutableIntStateOf(-1)
    var dragFolderId by mutableStateOf<String?>(null)
    var dragGhost by mutableStateOf<AppEntry?>(null)
    var folderCardBounds by mutableStateOf(Rect.Zero)

    /**
     * PHONE-SEAM: a finger drag scrolled the dock's grid. [LockDockTiles]' focus-follow retarget
     * must leave the grid where the finger released it instead of springing back to the focused
     * row (usually the row the icon was picked up from); the next explicit focus change clears
     * this. Only [PhoneLockDesktop]'s edge scroll sets it, so the TV's focus-follow is unchanged.
     */
    var fingerScrolled by mutableStateOf(false)

    /**
     * [folderCardBounds] has been left at least once during the current folder drag. One-way
     * for the rest of the gesture: the live geometry alone faded the popup back in when the
     * carried icon crossed the card's old place again (owner report, 2026-12-05).
     */
    var folderLeft by mutableStateOf(false)

    val moving: Boolean get() = movingKey != null
    val folderOpen: Boolean get() = openFolderId != null
    val dragging: Boolean get() = dragKey != null
    val menuOpen: Boolean get() = menuTarget != null
}

@Composable
internal fun rememberLockDockState(): LockDockState = remember { LockDockState() }

/** The app or folder tile a Home-style menu is open for. */
internal data class LockDockMenuTarget(
    val app: AppEntry,
    val key: String,
    val folder: Folder?,
    val inFolder: Boolean,
)

/**
 * The lock screen's action row and the grid under it, in Aerial's own desktop grammar. The fixed
 * actions come first; then the policy apps, arranged by the same Home arrangement the launcher
 * uses ([HomeChildDesktopLayout]): their order, folders and folder rules are the owner's Home
 * filtered to the member's configured apps. The first row sits where the dock always sat, on its
 * glass plate; what does not fit continues in the rows below. With [AerialSettings.peekNextRow] the second row shows its top edge under the plate, and
 * moving down scrolls the grid up exactly as Home does. [LockDockTiles] draws the tiles for both
 * this dock and the phone shell.
 *
 * Holding OK on an app or folder opens the same tile menu Home's own desktop shows, so the child
 * arranges this desktop with the operations Home taught them: move, move to a folder, hide, app
 * info, boot target, uninstall, and a folder's rename and dissolve. The menu's Move picks the
 * icon up: the D-pad then walks the tiles that can take it (the fixed actions leave focus search),
 * a short OK drops it there and a held OK folds it into the tile it is on. Back puts it back. A
 * folder opens its overlay with OK; holding one of its children gives that child the same menu,
 * whose Move reorders it inside the folder (as Home's does) and whose Move out of folder takes it
 * to the desktop. App info and uninstall are gated by the policy exactly as they are on Home.
 */
@Composable
internal fun LockDesktopDock(
    data: LockDockData,
    onFocused: (LockDockId) -> Unit,
    onSelect: (LockDockId) -> Unit,
    onGatewayAppFocused: (AppEntry) -> Unit,
    onGatewayAppSelected: (AppEntry) -> Unit,
    onStudyAppFocused: (AppEntry) -> Unit,
    onStudyAppSelected: (AppEntry, Rect?) -> Unit,
    onUnlimitedAppFocused: (AppEntry) -> Unit,
    onUnlimitedAppSelected: (AppEntry, Rect?) -> Unit,
    firstFocus: FocusRequester,
    startFocus: FocusRequester,
    state: LockDockState,
    resetFocus: Boolean = false,
    /** False while a modal sheet owns the screen; keeps every tile out of focus search. */
    interactive: Boolean = true,
    /** False while an action message uses the line under the dock, so a name cannot overlap it. */
    showNames: Boolean = true,
    /**
     * A folder tile owns the dock's focus now, by its store key. The host keeps this apart from
     * the action and app markers so its idle key handler knows the dock owns the D-pad; without
     * it the handler kept re-focusing the first enabled tile on every press.
     */
    onFolderFocused: (String) -> Unit = {},
    /**
     * Whether the policy lets this surface open App info / Uninstall, read at click time the way
     * MainActivity gates Home's own menu. The lock desktop only shows under the enforcing gate, so
     * this is what PolicyModeCoordinator's LOCAL app-management switch decides.
     */
    canManageApps: () -> Boolean = { false },
    modifier: Modifier = Modifier,
) {
    val items = data.items
    if (items.isEmpty()) return

    val context = LocalContext.current

    // The open folder, while it is still one of the desktop's tiles.
    val openFolder = state.openFolderId?.let { key -> items.firstOrNull { it.key == key } as? LockDockItem.FolderItem }
    // A folder can lose its last visible child (or the policy its last app) while it is open.
    LaunchedEffect(state.openFolderId, openFolder) {
        if (state.openFolderId != null && openFolder == null) state.openFolderId = null
    }
    // The menu's target can disappear while the menu is up (the policy changed, Home was edited
    // from the phone page). Its tile is gone, so the menu goes with it.
    LaunchedEffect(items, state.menuTarget) {
        val target = state.menuTarget ?: return@LaunchedEffect
        val present = if (target.inFolder) {
            openFolder?.children?.any { it.app.packageName == target.key } == true
        } else {
            items.any { it.storeKey == target.key }
        }
        if (!present) {
            state.menuTarget = null
            state.menuAnchor = null
        }
    }

    val metrics = lockDockMetricsAtWindow(homeGridColumns(), items.size)
    // Actions and apps share one grid; keying by tile keeps its focus and press state when an
    // action card appears, disappears, or the app lists are edited.
    val requesters = remember(items.map { it.key }) {
        items.associate { it.key to FocusRequester() }
    }
    val movingItemKey = state.movingKey?.let { key -> items.firstOrNull { it.storeKey == key }?.key }

    // The first enabled tile and START are wired to the host's own requesters, as they always
    // were; everything else uses its own from the map. Focus must be asked of the one attached.
    val firstEnabledKey = items.firstOrNull { it.enabled }?.key
    fun requesterFor(item: LockDockItem): FocusRequester = when {
        item.key == firstEnabledKey -> firstFocus
        item is LockDockItem.Action && item.slot.id == LockDockId.START -> startFocus
        else -> requesters.getValue(item.key)
    }

    // After a move or a merge, the tile it touched takes focus once the new order is composed.
    LaunchedEffect(items, state.pendingFocusKey) {
        val key = state.pendingFocusKey ?: return@LaunchedEffect
        val tile = items.firstOrNull { it.storeKey == key }
        withFrameNanos { }
        if (tile != null) runCatching { requesterFor(tile).requestFocus() }
        state.pendingFocusKey = null
    }

    /** Ends a move without arranging anything: the icon goes back where it was. */
    fun cancelMove() {
        val source = state.movingKey
        val from = state.movingFromFolderId
        state.movingKey = null
        state.movingFromFolderId = null
        state.movingInsideFolder = false
        if (from != null) {
            // Back into the folder it came out of; FolderView reopens on the icon it remembers.
            state.openFolderId = from
        } else {
            state.pendingFocusKey = source
        }
    }

    /** Ends the menu's in-folder move: the folder stays open on the app's new slot. */
    fun endInsideFolderMove() {
        state.movingKey = null
        state.movingFromFolderId = null
        state.movingInsideFolder = false
    }

    /** The menu's Move: picks [key] up on the desktop, or inside the open folder. */
    fun startMenuMove(key: String) {
        val inFolder = state.menuTarget?.inFolder == true
        state.menuTarget = null
        state.menuAnchor = null
        state.movingFromFolderId = null
        state.movingKey = key
        if (inFolder) {
            // The folder stays up; the D-pad reorders its children, as Home's in-folder move does.
            state.movingInsideFolder = true
        } else {
            state.movingInsideFolder = false
            state.openFolderId = null
        }
    }

    /**
     * Drops the moving icon on [item]: a short OK moves it to the target's slot, a held OK folds
     * the two into a folder (or into the target folder). Folders never nest; the fixed actions
     * never reach here. Every path is the same Home arrangement call the phone's finger drag
     * makes, so the child desktop and the launcher share one folder rule.
     */
    fun drop(item: LockDockItem, merge: Boolean) {
        val source = state.movingKey ?: return
        if (!interactive) return
        val result = data.layout.applyDrop(source, state.movingFromFolderId, item, merge)
        // Dropped on the icon itself, or back on the folder it came out of: nothing to arrange.
        if (result == null) {
            cancelMove()
            return
        }
        if (result.changed) {
            state.movingKey = null
            state.movingFromFolderId = null
            state.movingInsideFolder = false
            state.pendingFocusKey = result.madeFolderKey ?: result.targetKey
        } else {
            cancelMove()
        }
    }

    /** Opens Home's tile menu for a tile on the desktop. */
    fun openItemMenu(item: LockDockItem, bounds: Rect?) {
        val key = item.storeKey ?: return
        if (!item.enabled || !interactive || state.moving) return
        state.menuTarget = LockDockMenuTarget(item.app, key, item.app.folder, inFolder = false)
        state.menuAnchor = bounds ?: Rect.Zero
    }

    /** Opens the same menu for an app inside the open folder. */
    fun openAppMenu(app: AppEntry, bounds: Rect?) {
        if (!interactive || state.moving) return
        state.menuTarget = LockDockMenuTarget(app, app.packageName, folder = null, inFolder = true)
        state.menuAnchor = bounds ?: Rect.Zero
    }

    /** Moves the menu's carried app one slot inside the open folder, as Home's moveBy does. */
    fun moveInsideFolderBy(delta: Int) {
        val folder = openFolder ?: return
        val kids = folder.children.map { it.app.packageName }
        val from = kids.indexOf(state.movingKey)
        if (from < 0) return
        val to = (from + delta).coerceIn(0, kids.lastIndex)
        if (to == from) return
        data.layout.moveInFolder(kids[from], kids[to])
    }

    /** The next tile focus should take when [key] disappears from the arrangement. */
    fun neighborKey(key: String): String? {
        val index = items.indexOfFirst { it.storeKey == key }
        if (index < 0) return items.firstOrNull { it.enabled }?.storeKey
        for (i in index + 1 until items.size) {
            if (items[i].enabled) items[i].storeKey?.let { return it }
        }
        for (i in index - 1 downTo 0) {
            if (items[i].enabled) items[i].storeKey?.let { return it }
        }
        return null
    }

    fun launchChild(child: LockDockApp, bounds: Rect?) {
        when (child.category) {
            LockDockCategory.GATEWAY -> onGatewayAppSelected(child.app)
            LockDockCategory.STUDY -> onStudyAppSelected(child.app, bounds)
            LockDockCategory.UNLIMITED -> onUnlimitedAppSelected(child.app, bounds)
        }
    }

    if (state.moving && !state.movingInsideFolder) BackHandler { cancelMove() }

    // The desktop leaving composition (a PIN, the timer sheet or the quiz replaces it) must not
    // come back mid-move, inside a folder, or with a menu open.
    DisposableEffect(Unit) {
        onDispose {
            state.movingKey = null
            state.movingFromFolderId = null
            state.movingInsideFolder = false
            state.openFolderId = null
            state.pendingFocusKey = null
            state.menuTarget = null
            state.menuAnchor = null
        }
    }

    Box(
        modifier
            .fillMaxSize()
            // The menu's in-folder move takes the remote here rather than on the moving tile, as
            // HomeScreen does: the folder stays up and each D-pad press reorders the child among
            // the folder's visible apps. OK or Back ends the move and leaves the folder open.
            .onPreviewKeyEvent { e ->
                if (!state.movingInsideFolder) return@onPreviewKeyEvent false
                val code = e.nativeKeyEvent.keyCode
                if (e.type != KeyEventType.KeyDown) {
                    return@onPreviewKeyEvent code != NativeKeyEvent.KEYCODE_HOME
                }
                when (code) {
                    NativeKeyEvent.KEYCODE_DPAD_LEFT -> moveInsideFolderBy(-1)
                    NativeKeyEvent.KEYCODE_DPAD_RIGHT -> moveInsideFolderBy(1)
                    NativeKeyEvent.KEYCODE_DPAD_UP -> moveInsideFolderBy(-metrics.columns)
                    NativeKeyEvent.KEYCODE_DPAD_DOWN -> moveInsideFolderBy(metrics.columns)
                    NativeKeyEvent.KEYCODE_BACK, NativeKeyEvent.KEYCODE_DPAD_CENTER,
                    NativeKeyEvent.KEYCODE_ENTER, NativeKeyEvent.KEYCODE_NUMPAD_ENTER ->
                        endInsideFolderMove()
                    else -> return@onPreviewKeyEvent false
                }
                true
            },
    ) {
        LockDockTiles(
            items = items,
            metrics = metrics,
            state = state,
            requesters = requesters,
            firstFocus = firstFocus,
            startFocus = startFocus,
            resetFocus = resetFocus,
            // A folder's overlay or a tile menu owns the keys while it is open, as Home's does.
            interactive = interactive && openFolder == null && !state.menuOpen,
            showNames = showNames,
            moving = state.moving,
            movingKey = movingItemKey,
            onFocused = { item ->
                // Walking the grid while moving must not move the policy's own focus markers.
                if (!state.moving) {
                    when (item) {
                        is LockDockItem.Action -> onFocused(item.slot.id)
                        is LockDockItem.App -> when (item.category) {
                            LockDockCategory.GATEWAY -> onGatewayAppFocused(item.app)
                            LockDockCategory.STUDY -> onStudyAppFocused(item.app)
                            LockDockCategory.UNLIMITED -> onUnlimitedAppFocused(item.app)
                        }
                        is LockDockItem.FolderItem -> onFolderFocused(item.folder.key)
                    }
                }
            },
            onClick = { item, bounds ->
                if (state.moving) {
                    drop(item, merge = false)
                } else {
                    when (item) {
                        is LockDockItem.Action -> onSelect(item.slot.id)
                        is LockDockItem.App -> when (item.category) {
                            LockDockCategory.GATEWAY -> onGatewayAppSelected(item.app)
                            LockDockCategory.STUDY -> onStudyAppSelected(item.app, bounds)
                            LockDockCategory.UNLIMITED -> onUnlimitedAppSelected(item.app, bounds)
                        }
                        is LockDockItem.FolderItem -> state.openFolderId = item.folder.key
                    }
                }
            },
            // A held OK opens the same menu Home's tiles open; while an icon is carried it is the
            // held-OK drop that folds the two into a folder.
            onLongPress = { item, bounds ->
                if (state.moving) drop(item, merge = true) else openItemMenu(item, bounds)
            },
            modifier = Modifier.fillMaxSize(),
        )

        // Kept composed through its exit animation, as Home keeps it; before any folder is opened
        // it draws nothing. Its children's menu keeps the folder up underneath, as Home's does.
        FolderView(
            name = openFolder?.folder?.name,
            apps = openFolder?.children?.map { it.app }.orEmpty(),
            visible = openFolder != null,
            enabled = openFolder != null && interactive && !state.menuOpen &&
                (!state.moving || state.movingInsideFolder),
            movingKey = state.movingKey.takeIf { state.movingInsideFolder },
            tileW = metrics.tileW,
            tileH = metrics.tileH,
            gap = metrics.gap,
            columns = metrics.columns,
            margin = metrics.left,
            onLaunch = { app, bounds ->
                if (!state.moving) {
                    val folder = openFolder
                    val child = folder?.children?.firstOrNull { it.app.packageName == app.packageName }
                    if (child != null && child.enabled) {
                        state.openFolderId = null
                        launchChild(child, bounds)
                    }
                }
            },
            onLongPress = { app, bounds ->
                if (!state.moving) {
                    val folder = openFolder
                    val child = folder?.children?.firstOrNull { it.app.packageName == app.packageName }
                    if (folder != null && child != null && child.enabled && interactive) {
                        openAppMenu(child.app, bounds)
                    }
                }
            },
            onDismiss = {
                val key = state.openFolderId
                state.openFolderId = null
                state.pendingFocusKey = key
            },
        )

        // Home ends its in-folder move with Back too. Composed after FolderView so this handler
        // is the one Back reaches first; the key ends the move instead of closing the folder.
        BackHandler(enabled = state.movingInsideFolder) { endInsideFolderMove() }

        // Home's own tile menu, unchanged: the child arranges this desktop with the operations
        // Home taught them. The parent-only rows ("Hide from Home", "Open on boot", "App info",
        // "Uninstall") stay out of the child's menu on both child surfaces, so every app offers
        // the same arrange menu; the actions themselves are still wired below.
        CompositionLocalProvider(LocalChildMenu provides true) {
            AppMenu(
                app = state.menuTarget?.app,
            anchor = state.menuAnchor,
            inFolder = state.menuTarget?.inFolder == true,
            folders = data.layout.folders(),
            onMove = { key -> startMenuMove(key) },
            onHide = { key ->
                // Inside a folder FolderView picks its own focus again; a desktop tile's
                // neighbour would be behind the folder and not focusable.
                val inFolder = state.menuTarget?.inFolder == true
                val next = if (inFolder) null else neighborKey(key)
                state.menuTarget = null
                state.menuAnchor = null
                data.layout.hide(key)
                state.pendingFocusKey = next
            },
            onInfo = { key ->
                val inFolder = state.menuTarget?.inFolder == true
                val next = if (inFolder) null else neighborKey(key)
                state.menuTarget = null
                state.menuAnchor = null
                state.pendingFocusKey = next
                if (canManageApps()) {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", key, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            },
            onUninstall = { key ->
                val inFolder = state.menuTarget?.inFolder == true
                val next = if (inFolder) null else neighborKey(key)
                state.menuTarget = null
                state.menuAnchor = null
                state.pendingFocusKey = next
                if (canManageApps()) {
                    context.startActivity(
                        Intent(Intent.ACTION_DELETE, Uri.fromParts("package", key, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            },
            onUnpin = { key ->
                state.menuTarget = null
                state.menuAnchor = null
                state.pendingFocusKey = neighborKey(key)
                data.layout.unpinSource(key)
            },
            onResetIcon = { key ->
                state.menuTarget = null
                state.menuAnchor = null
                state.pendingFocusKey = key
                data.layout.resetIcon(key)
            },
            onBootTarget = { key ->
                state.menuTarget = null
                state.menuAnchor = null
                state.pendingFocusKey = key
                val entry = data.layout.appEntry(key)
                val source = entry?.source
                when {
                    source != null ->
                        data.layout.chooseBootTarget(null, source.id.takeIf { it != AerialSettings.bootSource })
                    entry != null ->
                        data.layout.chooseBootTarget(key.takeIf { it != AerialSettings.bootApp }, null)
                }
            },
            onSourceDevice = { id, device ->
                state.menuTarget = null
                state.menuAnchor = null
                SourceLooks.chooseDevice(id, device)
            },
            onToFolder = { key, id ->
                val folderKey = data.layout.putInFolder(key, id)
                state.menuTarget = null
                state.menuAnchor = null
                state.pendingFocusKey = folderKey
            },
            onOutOfFolder = { key ->
                data.layout.takeOutOfFolder(key)
                state.openFolderId = null
                state.menuTarget = null
                state.menuAnchor = null
                state.pendingFocusKey = key
            },
            onRenameFolder = { id, name ->
                data.layout.renameFolder(id, name)
                state.menuTarget = null
                state.menuAnchor = null
                state.pendingFocusKey = FOLDER_KEY_PREFIX + id
            },
            onUngroup = { id ->
                // The folder tile goes; focus its first visible child, where the store puts it.
                val firstChild = state.menuTarget?.folder?.apps?.firstOrNull()
                data.layout.dissolveFolder(id)
                state.openFolderId = null
                state.menuTarget = null
                state.menuAnchor = null
                state.pendingFocusKey = firstChild
            },
            onDismiss = {
                    val target = state.menuTarget
                    state.menuTarget = null
                    state.menuAnchor = null
                    // Inside a folder FolderView takes focus back itself; on the desktop the
                    // tile does, as Home's closing menu does.
                    if (target?.inFolder != true) state.pendingFocusKey = target?.key
                },
            )
        }
    }
}
