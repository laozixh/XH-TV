package com.acplus.tv.ui.policy.lockdesktop

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.acplus.tv.R
import com.acplus.tv.apps.AppEntry
import com.acplus.tv.system.Sounds
import com.acplus.tv.ui.PhoneLayout
import com.acplus.tv.ui.components.dismissOnTap
import com.acplus.tv.ui.components.liquidGlass
import com.acplus.tv.ui.home.AppTile
import com.acplus.tv.ui.theme.Motion
import com.acplus.tv.ui.theme.Palette
import com.acplus.tv.ui.theme.Type
import androidx.compose.ui.text.style.TextAlign

/**
 * PHONE-SEAM: the phone's app search, shared by the child desktop (the lock screen) and the
 * parent Home. A phone can carry dozens of apps and folders, and finding one by scrolling rows
 * of icons is slow. The box sits at the bottom of the screen, where the thumb already is: it
 * slides up once the desktop has scrolled off its shelf, opens a field in that same seat, and
 * matches app names as they are typed, launching the picked app through the same callbacks the
 * desktop tiles use, so every policy gate (routes, quota, rest interval) still applies.
 *
 * Only the phone shell composes this file; the TV desktop keeps its D-pad grid untouched.
 */

/** One launchable app the search can offer, with the category that decides its launch entry. */
internal data class LockDockSearchHit(
    val app: AppEntry,
    val category: LockDockCategory,
    val enabled: Boolean,
)

/**
 * One row of the shared search: the app and its tile, whether it can be opened, and whatever
 * the caller keeps with it — the lock desktop keeps the app's category, Home keeps the app.
 */
internal data class AppSearchHit<T>(val app: AppEntry, val enabled: Boolean, val value: T)

/** The search box's height. */
internal val LockDockSearchPillHeight = 48.dp

/** PHONE-SEAM: the air the bottom search box keeps above the system navigation bar. */
internal val LockDockSearchBarGap = 12.dp

/**
 * PHONE-SEAM: extra room under the last row of scrolled tiles, so the revealed bottom search
 * box never covers that row's name. The desktop's scroll already keeps 36dp clear of the edge;
 * this is added on top of it.
 */
internal val LockDockSearchBarClearance = 16.dp

// PHONE-SEAM: the search box is light on a phone, like a launcher's own search field: dark glyph
// and hint on white glass. The TV never composes this file.
private val SearchGlyphInk = Color(0xFF4A4D52)
private val SearchHintInk = Color(0xFF4B4F55)
private val SearchTextInk = Color(0xFF1B1B1D)
private val SearchActionFill = Color(0x0F000000)
private val SearchActionInk = Color(0xFF33363B)

/**
 * PHONE-SEAM: white glass at 88% over the wallpaper, a faint dark hairline so a light box still
 * has an edge on a light picture, and a soft shadow to lift it off the desktop.
 */
@Composable
private fun Modifier.phoneSearchGlass(corner: Dp): Modifier {
    val shape = RoundedCornerShape(corner)
    return shadow(
        elevation = 10.dp,
        shape = shape,
        clip = false,
        ambientColor = Color.Black.copy(alpha = 0.10f),
        spotColor = Color.Black.copy(alpha = 0.16f),
    )
        .liquidGlass(corner, light = true)
        .border(0.5.dp, Color.Black.copy(alpha = 0.06f), shape)
}

/**
 * Whether the desktop holds anything the search can find. The fixed action cards (quiz, start,
 * parent) are commands rather than apps and stay out; a folder counts through its children.
 */
internal fun lockDockSearchable(items: List<LockDockItem>): Boolean = items.any { item ->
    when (item) {
        is LockDockItem.Action -> false
        is LockDockItem.App -> true
        is LockDockItem.FolderItem -> item.children.isNotEmpty()
    }
}

/**
 * The apps matching [query], in the desktop's own order: a folder's children are listed where
 * the folder sits, in the folder's order. The match is a case-insensitive substring of the app's
 * name or package, so "vid" finds "Video" and "com.tencent.mm" answers to "tencent". An empty
 * query has no results: the overlay shows its hint instead of every app on the desktop.
 */
internal fun searchLockDockHits(items: List<LockDockItem>, query: String): List<LockDockSearchHit> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    val hits = ArrayList<LockDockSearchHit>()
    for (item in items) {
        when (item) {
            is LockDockItem.Action -> Unit
            is LockDockItem.App -> if (matchesApp(item.app, needle)) {
                hits += LockDockSearchHit(item.app, item.category, item.enabled)
            }
            is LockDockItem.FolderItem -> item.children.forEach { child ->
                if (matchesApp(child.app, needle)) {
                    hits += LockDockSearchHit(child.app, child.category, child.enabled)
                }
            }
        }
    }
    return hits
}

/**
 * PHONE-SEAM: the Home apps matching [query], in Home's own order — the parent Home's list and
 * the child session's filtered list alike. A folder's apps are listed where the folder sits, in
 * the folder's order; the folder's own tile is not a result (it opens a folder, not an app) and
 * hidden apps are not on Home, so neither is offered. The match is [matchesApp].
 */
internal fun searchHomeApps(
    apps: List<AppEntry>,
    folderApps: Map<String, List<AppEntry>>,
    query: String,
): List<AppEntry> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    val hits = ArrayList<AppEntry>()
    for (entry in apps) {
        val folder = entry.folder
        if (folder == null) {
            if (matchesApp(entry, needle)) hits += entry
        } else {
            folderApps[folder.id].orEmpty().forEach { child ->
                if (matchesApp(child, needle)) hits += child
            }
        }
    }
    return hits
}

/** The shared match rule of both searches: a case-insensitive substring of the name or package. */
private fun matchesApp(app: AppEntry, needle: String): Boolean =
    app.label.contains(needle, ignoreCase = true) ||
        app.packageName.contains(needle, ignoreCase = true)

/**
 * PHONE-SEAM: how far a bottom-anchored phone surface (the search box and its field) sits above
 * the window's bottom edge: clear of the navigation bar band with the same air on both desktops.
 */
@Composable
internal fun phoneSearchBarBottom(): Dp =
    WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + LockDockSearchBarGap

/**
 * PHONE-SEAM: the desktop's bottom edge while the search box is out. The box owns a seat at the
 * bottom of the screen, and when it is out the content above it is cut at the box's top edge,
 * following the box's slide, so an icon or a name never draws under the glass — the phone's own
 * launcher likewise keeps the app grid inside the search box's seat instead of letting it run
 * beneath. The cut starts at the seat's bottom (the box's own line above the navigation bar) and
 * rises with the box; with the box gone nothing is cut, and the shelf keeps its full height.
 */
@Composable
internal fun Modifier.searchBarContentClip(visible: Boolean): Modifier {
    val density = LocalDensity.current
    val seat = with(density) { phoneSearchBarBottom().toPx() }
    val pill = with(density) { LockDockSearchPillHeight.toPx() }
    // The same clocks as [AppSearchBar]'s slide, so the cut and the glass travel together.
    val shown by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(if (visible) 240 else 170, easing = Motion.EaseOut),
        label = "search-bar-clip",
    )
    val inset = seat + pill * shown
    return Modifier.drawWithContent {
        if (shown > 0f) {
            clipRect(bottom = size.height - inset) { this@drawWithContent.drawContent() }
        } else {
            drawContent()
        }
    }
}

/**
 * PHONE-SEAM: the closed search box, anchored at the bottom of a desktop. It slides up from
 * under the edge when [visible] turns true and back down when the shelf returns, so the box is
 * out of the way until the row is scrolled into the grid. The caller supplies the seat, the
 * width and the reveal rule; both desktops read it the same way.
 */
@Composable
internal fun AppSearchBar(
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(
            animationSpec = tween(240, easing = Motion.EaseOut),
            initialOffsetY = { it },
        ) + fadeIn(animationSpec = tween(180, easing = Motion.EaseOut)),
        exit = slideOutVertically(
            animationSpec = tween(170, easing = Motion.EaseOut),
            targetOffsetY = { it },
        ) + fadeOut(animationSpec = tween(120, easing = Motion.EaseOut)),
        modifier = modifier,
    ) {
        AppSearchPill(onClick = onClick, modifier = Modifier.fillMaxWidth())
    }
}

/**
 * The closed search box on the desktop: a light glass capsule, the magnifier and the hint. The
 * caller places it; [AppSearchBar] gives it the slide-up seat both desktops use.
 */
@Composable
internal fun AppSearchPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .height(LockDockSearchPillHeight)
            .phoneSearchGlass(corner = LockDockSearchPillHeight / 2)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SearchGlyph(18.dp, SearchGlyphInk)
        Spacer(Modifier.width(10.dp))
        BasicText(
            text = stringResource(R.string.policy_desktop_search_hint),
            style = Type.Headline.copy(color = SearchHintInk),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The search overlay: the caller's own search box, at the exact place and size it drew it,
 * becomes the field. The keyboard comes up under it and the matches fill the space above it in
 * an icon grid, the way the phone's own launcher shows them — no second field is drawn at the
 * top of the screen, so only one box is ever on screen. The picked app leaves this overlay
 * before it is launched, so the caller's route logic (quiz, direct start, fruit, study, a plain
 * app launch) draws over the desktop as it always does.
 *
 * [search] is keyed by [remember]: the caller hoists it against the app list so that typing
 * re-runs the match without re-running it on every unrelated recomposition.
 */
@Composable
internal fun <T> AppSearchOverlay(
    fieldStart: Dp,
    fieldBottom: Dp,
    fieldWidth: Dp,
    search: (String) -> List<AppSearchHit<T>>,
    onDismiss: () -> Unit,
    onLaunch: (AppSearchHit<T>) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val hits = remember(search, query) { search(query) }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val emptyLabel = stringResource(R.string.policy_desktop_search_empty)
    // The grid keeps the desktop's four columns; a narrow window shrinks the icon instead of
    // dropping a column, so a hit never lands in a row of three.
    val columnGap = 12.dp
    val icon = minOf(56.dp, (fieldWidth - columnGap * 3) / 4)

    BackHandler(onBack = onDismiss)
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        withFrameNanos { }
        keyboard?.show()
    }

    Box(Modifier.fillMaxSize()) {
        // The dimmed desktop is the dismissal surface: a tap anywhere the field and the grid
        // do not own closes the search, as a sheet's scrim does.
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.55f))
                .dismissOnTap(onDismiss),
        )
        Column(
            Modifier
                .fillMaxSize()
                .padding(start = fieldStart, bottom = fieldBottom),
            // The field keeps the seat the closed box had; everything it finds stacks above it.
            verticalArrangement = Arrangement.Bottom,
        ) {
            when {
                query.isBlank() -> Unit
                hits.isEmpty() -> BasicText(
                    text = emptyLabel,
                    style = Type.Body.copy(
                        color = Palette.SecondaryLabel,
                        textAlign = TextAlign.Center,
                    ),
                    modifier = Modifier.width(fieldWidth).padding(bottom = 24.dp),
                )
                else -> LazyVerticalGrid(
                    // PHONE-SEAM: sized to its rows, not to the whole space above the field. A
                    // full-height grid would swallow taps on the blank space above the last
                    // row; with the grid ending at its content, every tap off the field and
                    // the tiles is a scrim tap and closes the search. Many hits still fill and
                    // scroll as before.
                    columns = GridCells.Fixed(4),
                    modifier = Modifier.width(fieldWidth).weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(columnGap),
                ) {
                    items(hits) { hit ->
                        SearchResultTile(hit = hit, icon = icon, onLaunch = onLaunch)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            SearchField(
                query = query,
                onQueryChange = { query = it },
                focusRequester = focusRequester,
                keyboard = keyboard,
                onDismiss = onDismiss,
                modifier = Modifier.width(fieldWidth),
            )
        }
    }
}

/** The child desktop's search over its dock items: [AppSearchOverlay] with the category kept. */
@Composable
internal fun LockDesktopSearchOverlay(
    items: List<LockDockItem>,
    fieldStart: Dp,
    fieldBottom: Dp,
    fieldWidth: Dp,
    onDismiss: () -> Unit,
    onLaunch: (LockDockSearchHit) -> Unit,
) {
    val search = remember(items) {
        { query: String ->
            searchLockDockHits(items, query).map { AppSearchHit(it.app, it.enabled, it) }
        }
    }
    AppSearchOverlay(
        fieldStart = fieldStart,
        fieldBottom = fieldBottom,
        fieldWidth = fieldWidth,
        search = search,
        onDismiss = onDismiss,
        onLaunch = { hit -> onLaunch(hit.value) },
    )
}

/**
 * The field is the desktop's search box, now typing: the same light glass capsule at the same
 * place, its content dark now that the box is light. Its one ✕ clears what was typed and, once
 * there is nothing left to clear, closes the search, so the two actions cannot be mistaken for
 * one another and no second control crowds the box.
 */
@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    focusRequester: FocusRequester,
    keyboard: SoftwareKeyboardController?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasQuery = query.isNotEmpty()
    val actionLabel = stringResource(
        if (hasQuery) R.string.policy_desktop_search_clear else R.string.policy_desktop_search_close,
    )
    Row(
        modifier = modifier
            .height(LockDockSearchPillHeight)
            .phoneSearchGlass(corner = LockDockSearchPillHeight / 2)
            // A tap on the pill's frame (the icon, the padding around the text) focuses the
            // field; without this it would fall through to the scrim behind and close the
            // search. A tap on the text itself is the field's own and places the cursor.
            .pointerInput(focusRequester) {
                detectTapGestures(onTap = { focusRequester.requestFocus() })
            }
            .padding(start = 16.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SearchGlyph(18.dp, SearchGlyphInk)
        Spacer(Modifier.width(10.dp))
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.weight(1f).focusRequester(focusRequester),
            textStyle = Type.Headline.copy(color = SearchTextInk),
            singleLine = true,
            cursorBrush = SolidColor(Palette.Blue),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }),
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        BasicText(
                            text = stringResource(R.string.policy_desktop_search_hint),
                            style = Type.Headline.copy(color = SearchHintInk),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
            },
        )
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(SearchActionFill)
                .clickable(role = Role.Button) {
                    if (hasQuery) onQueryChange("") else onDismiss()
                }
                .semantics { contentDescription = actionLabel },
            contentAlignment = Alignment.Center,
        ) {
            CrossGlyph(if (hasQuery) 10.dp else 13.dp, SearchActionInk)
        }
    }
}

/**
 * One hit in the result grid, drawn as the desktop draws an app: its own square icon with its
 * name under it. The tile itself is inert; the cell around it is the one target, so a tap
 * anywhere on the icon or the name launches once, and TalkBack reads one node per app.
 */
@Composable
private fun <T> SearchResultTile(
    hit: AppSearchHit<T>,
    icon: Dp,
    onLaunch: (AppSearchHit<T>) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(icon + PhoneLayout.nameRoom)
            .clickable(enabled = hit.enabled) {
                Sounds.select()
                onLaunch(hit)
            }
            .semantics { contentDescription = hit.app.label }
            .graphicsLayer {
                alpha = if (hit.enabled) 1f else 0.35f
                compositingStrategy = CompositingStrategy.ModulateAlpha
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.clearAndSetSemantics { }) {
            AppTile(
                app = hit.app,
                width = icon,
                height = icon,
                focusRequester = remember { FocusRequester() },
                enabled = false,
                moving = false,
                onFocused = {},
                onClick = {},
                onLongPress = {},
                showName = true,
                nameAlways = true,
            )
        }
    }
}

/** The magnifier: a ring and a handle, drawn because the glyph set has no search mark. */
@Composable
private fun SearchGlyph(size: Dp, color: Color) {
    Canvas(Modifier.size(size)) {
        val s = this.size.minDimension
        val stroke = s * 0.11f
        val center = Offset(s * 0.42f, s * 0.42f)
        val radius = s * 0.31f
        drawCircle(color = color, radius = radius, center = center, style = Stroke(width = stroke))
        val diagonal = radius * 0.707f
        drawLine(
            color = color,
            start = Offset(center.x + diagonal, center.y + diagonal),
            end = Offset(s * 0.88f, s * 0.88f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

/** The ✕ of the clear and close buttons. */
@Composable
private fun CrossGlyph(size: Dp, color: Color) {
    Canvas(Modifier.size(size)) {
        val s = this.size.minDimension
        val stroke = s * 0.13f
        val inset = s * 0.2f
        drawLine(
            color = color,
            start = Offset(inset, inset),
            end = Offset(s - inset, s - inset),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(s - inset, inset),
            end = Offset(inset, s - inset),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}