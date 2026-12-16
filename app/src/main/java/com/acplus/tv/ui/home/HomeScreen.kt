package com.acplus.tv.ui.home

import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent as NativeKeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.acplus.tv.CcPage
import com.acplus.tv.ControlCenterFocus
import com.acplus.tv.apps.SourceLooks
import com.acplus.tv.ProductTraits
import com.acplus.tv.ui.PhoneLayout
import com.acplus.tv.ui.phoneWindowSize
import com.acplus.tv.HomeViewModel
import com.acplus.tv.Overlay
import com.acplus.tv.WallpaperFocus
import com.acplus.tv.STORE_TILE_KEY
import com.acplus.tv.WEATHER_TILE_KEY
import com.acplus.tv.R
import com.acplus.tv.ui.weather.WeatherPage
import com.acplus.tv.ui.weather.WeatherShelf
import com.acplus.tv.weather.Weather
import com.acplus.tv.settings.AerialSettings
import com.acplus.tv.settings.KidsLock
import com.acplus.tv.settings.Restricted
import com.acplus.tv.guard.KidsWatch
import com.acplus.tv.policy.PolicyModeCoordinator
import com.acplus.tv.ui.policy.LocalPolicyFocusNames
import com.acplus.tv.ui.policy.LocalPolicyHomeWallpaper
import com.acplus.tv.ui.policy.PolicyHomeFilm
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import com.acplus.tv.apps.AppBackgrounds
import com.acplus.tv.apps.AppEntry
import com.acplus.tv.apps.BilibiliSubs
import com.acplus.tv.apps.HuyaSubs
import com.acplus.tv.apps.TopShelfContent
import com.acplus.tv.apps.YoutubeSubs
import com.acplus.tv.apps.ShelfHostView
import com.acplus.tv.apps.rememberShelfHost
import com.acplus.tv.ui.control.ControlCenter
import com.acplus.tv.ui.wallpaper.SheetCovers
import com.acplus.tv.ui.wallpaper.WallpaperSheet
import com.acplus.tv.wallpaper.AerialFormats
import com.acplus.tv.wallpaper.ScreensaverMode
import com.acplus.tv.wallpaper.Wallpapers
import com.acplus.tv.ui.components.liquidGlass
import com.acplus.tv.ui.theme.Glyph
import com.acplus.tv.ui.theme.LocalReducedMotion
import com.acplus.tv.ui.theme.Motion
import com.acplus.tv.ui.theme.Type
import com.acplus.tv.ui.components.diagLayer
import androidx.compose.runtime.snapshotFlow
import com.acplus.tv.system.DiagLog
import com.acplus.tv.system.LaunchFallback
import com.acplus.tv.system.Sounds
import com.acplus.tv.system.SystemProbe
import com.acplus.tv.tmdb.TmdbTrending
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val PlateMarginBottom = 30.dp

private val ShelfRowGap = 30.dp

private val RowNameRoom = 50.dp

private val LargeClockTop = 80.dp

private val LargeClockHeight = 152.dp

private val LargeClockTopMin = 28.dp

private val PlateNameRoom = 28.dp

private object ControlCenterWarmed { var done = false }

private const val CC_WARM_AFTER_MS = 3_000L

private val GridMargin = 56.dp

private val RowAboveTop = 72.dp

internal fun gridGap(columns: Int): Dp = when (columns) {
    4 -> 34.dp
    6 -> 24.dp
    else -> 28.dp
}

/** [gridGap] for the window at hand: the phone shell sizes its own from the shorter side. */
internal fun gridGap(columns: Int, screenW: Dp, screenH: Dp): Dp =
    if (ProductTraits.isPhone) PhoneLayout.iconGap(screenW, screenH, columns) else gridGap(columns)

internal fun restTileWidth(screenW: Dp, columns: Int): Dp = (screenW - GridMargin * 2 - gridGap(columns) * (columns - 1)) / columns

/** [restTileWidth] for the window at hand, which the phone measures with both sides. */
internal fun restTileWidth(screenW: Dp, screenH: Dp, columns: Int): Dp {
    if (ProductTraits.isPhone) return PhoneLayout.iconSize(screenW, screenH, columns)
    return restTileWidth(screenW, columns)
}

/**
 * A row's app count on the screen at hand. TV keeps the user's setting; the phone shell derives
 * it from the window width (3–4 on phones, 5–6 on tablets).
 */
@Composable
internal fun homeGridColumns(): Int =
    if (ProductTraits.isPhone) PhoneLayout.homeColumns(phoneWindowSize().first)
    else AerialSettings.homeColumns

private class GridMetrics(screenW: Dp, screenH: Dp, val columns: Int, oneRow: Boolean, plateNames: Boolean, peek: Boolean, plate: Boolean, largeClock: Boolean, clockRight: Boolean) {
    val margin = GridMargin
    val gap = gridGap(columns)
    val tileW = restTileWidth(screenW, columns)
    val tileH = tileW * 9f / 16f
    val pitchX = tileW + gap
    val pitchY = tileH + 50.dp

    val firstGap = if (plateNames) PlateNameRoom else 0.dp

    val shelfSecond = if (plate && !plateNames) tileH + ShelfRowGap else pitchY

    private val twoRowFit = screenH - (if (plate) PlateMarginBottom + PlatePadV + firstGap else RowNameRoom) - shelfSecond - tileH

    val clockY = if (oneRow || !largeClock) LargeClockTop else
        (twoRowFit - (if (plate) PlatePadV else 0.dp) - LargeClockHeight)
            .coerceIn(if (clockRight) LargeClockTop else LargeClockTopMin, LargeClockTop)

    private val twoRowFloor = if (largeClock) clockY + LargeClockHeight + if (plate) PlatePadV else 0.dp else 0.dp

    val topRowY = when {
        !oneRow -> maxOf(twoRowFit, twoRowFloor)
        peek -> screenH - pitchY - 12.dp - firstGap
        plate -> screenH - tileH - (PlateMarginBottom + PlatePadV) - firstGap
        else -> screenH - tileH - 70.dp
    }

    val restY = maxOf(screenH * 0.37f, RowAboveTop + pitchY)
    val screenH = screenH

    val collapse = (topRowY - restY).coerceAtLeast(pitchY / 2)

    val shelfLift = if (oneRow) 0.dp else topRowY - twoRowFit

    val shelfRows = if (oneRow) 1 else 2

    fun slot(index: Int, onTop: Boolean): Pair<Dp, Dp> {
        val row = index / columns
        val y = when {
            row == 1 && onTop && shelfRows > 1 -> topRowY + shelfSecond
            else -> topRowY + pitchY * row + if (row > 0 && onTop) firstGap else 0.dp
        }
        return Pair(margin + pitchX * (index % columns), y)
    }

    fun scrollFor(row: Int, rows: Int): Dp {
        if (row <= 0) return 0.dp
        val wanted = topRowY + pitchY * row - restY
        val bottom = topRowY + pitchY * rows + 36.dp - screenH
        return minOf(wanted, maxOf(bottom, topRowY + pitchY - restY))
    }
}

private const val FILM_SAVER_WAIT_MS = 10_000L

internal const val CLOCK_BACK_MS = 1000

private const val HOME_SHOT_AFTER_MS = 450L

private const val HOME_SHOT_EVERY_MS = 30_000L

@Composable
fun HomeScreen(
    vm: HomeViewModel,
    onLaunch: (AppEntry, Rect?) -> Unit,
    onOpen: (Intent) -> Unit,
    onAppInfo: (String) -> Unit,
    onUninstall: (String) -> Unit,
    onStartScreensaver: () -> Unit,
) {
    val apps = vm.apps
    val overlay = vm.overlay
    val moving = vm.movingKey
    // Kids mode's lock covers Home: nothing under it takes focus.
    val kidsLock = if (Restricted.active) Restricted.lock else null
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val now by rememberNow()
    val scope = rememberCoroutineScope()

    val requesters = remember { HashMap<String, FocusRequester>() }
    fun requester(key: String) = requesters.getOrPut(key) { FocusRequester() }
    val pillRequester = remember { FocusRequester() }
    val heroRequester = remember { FocusRequester() }
    val appContext = LocalContext.current
    val firmwareInputPanel = remember {
        SystemProbe.tclInputPanel(appContext) != null || SystemProbe.coocaaInputPanel(appContext) ||
            SystemProbe.tianciInputPanel(appContext) || SystemProbe.tclSourceManagerPanel(appContext) ||
            SystemProbe.tclQuickPanel(appContext)
    }

    var focusedKey by remember { mutableStateOf<String?>(null) }
    var focusAfterOverlay by remember { mutableStateOf<String?>(null) }
    var indexAfterOverlay by remember { mutableStateOf(0) }
    var pillFocused by remember { mutableStateOf(false) }
    var lastFocusedIndex by remember { mutableStateOf(0) }
    var heroFocused by remember { mutableStateOf(false) }
    var heroDir by remember { mutableStateOf(0) }
    var heroTimerReset by remember { mutableStateOf(0) }
    var trailerPlaying by remember { mutableStateOf(false) }
    // Trailer playing reuses the live preview's cover, so the dock matches it exactly.
    val trailerCover by animateFloatAsState(if (trailerPlaying) 1f else 0f, tween(900, easing = Motion.EaseOut), label = "trailer-cover")
    val focusedIndex = apps.indexOfFirst { it.key == focusedKey }
    val columns = AerialSettings.homeColumns
    val focusedRow = if (pillFocused || focusedIndex < 0) 0 else focusedIndex / columns
    val isDockApp = !pillFocused && focusedIndex in 0 until columns
    var focusBg by remember { mutableStateOf<ImageBitmap?>(null) }
    var focusBgFrosted by remember { mutableStateOf<ImageBitmap?>(null) }
    val focusBgHit = remember(focusedKey, isDockApp, AppBackgrounds.version, Wallpapers.selectedId, focusBg, focusBgFrosted) {
        val key = focusedKey
        if (!isDockApp || key == null || Wallpapers.moves() || Wallpapers.isTrending()) null
        else AppBackgrounds.peekCached(key)?.let { (bmp, frost) -> bmp.asImageBitmap() to frost.asImageBitmap() }
    }
    val focusBgShown = focusBgHit?.first
    val focusBgFrostedShown = focusBgHit?.second
    LaunchedEffect(focusedKey, isDockApp, AppBackgrounds.version, Wallpapers.selectedId) {
        val key = focusedKey
        if (!isDockApp) {
            focusBg = null
            focusBgFrosted = null
            return@LaunchedEffect
        }
        if (key == null || Wallpapers.moves() || Wallpapers.isTrending() || !AppBackgrounds.has(key)) {
            focusBg = null
            focusBgFrosted = null
            return@LaunchedEffect
        }
        if (AppBackgrounds.peekCached(key) != null) return@LaunchedEffect
        focusBg = null
        focusBgFrosted = null
        val (bmp, frost) = withContext(Dispatchers.IO) {
            AppBackgrounds.loadCached(key, Wallpapers.screenW, Wallpapers.screenH)
        } ?: return@LaunchedEffect
        if (focusedKey != key || !isDockApp || Wallpapers.moves() || Wallpapers.isTrending()) return@LaunchedEffect
        focusBg = bmp.asImageBitmap()
        focusBgFrosted = frost.asImageBitmap()
    }
    val shelfHost = rememberShelfHost(
        onExitUp = { pillRequester.requestFocus() },
        onExitDown = { focusedKey?.let { requester(it).requestFocus() } },
    )
    var shelfDataVersion by remember { mutableStateOf(0) }
    val shelfCardsData = remember(focusedKey, isDockApp, shelfDataVersion) {
        isDockApp && focusedKey?.let { TopShelfContent.cardsFor(it).isNotEmpty() } == true
    }
    val shelfPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scope.launch {
            withContext(Dispatchers.IO) { TopShelfContent.reloadAll(appContext) }
            shelfHost.shelf.content(TopShelfContent.allShows())
            shelfDataVersion++
        }
    }
    LaunchedEffect(vm.resumed, YoutubeSubs.version, BilibiliSubs.version, HuyaSubs.version) {
        if (!vm.resumed) return@LaunchedEffect
        shelfHost.shelf.refresh()
        withContext(Dispatchers.IO) {
            TopShelfContent.reloadAll(appContext)
            TopShelfContent.freshArt(appContext)
        }
        shelfHost.shelf.content(TopShelfContent.allShows())
        shelfDataVersion++
    }
    LaunchedEffect(apps.map { it.key }) { TopShelfContent.clearAppCache() }
    LaunchedEffect(focusedKey, isDockApp, focusBg, Wallpapers.selectedId) {
        val key = focusedKey
        if (!isDockApp || key == null) {
            shelfHost.shelf.focus(null, focusedIndex)
            return@LaunchedEffect
        }
        if (YoutubeSubs.isYoutube(key)) {
            YoutubeSubs.refreshAsync(key)
        }
        if (BilibiliSubs.isBilibili(key)) {
            BilibiliSubs.refreshAsync(key)
        }
        if (HuyaSubs.isHuya(key)) {
            HuyaSubs.refreshAsync(key)
        }
        if (Wallpapers.moves() || Wallpapers.isTrending()) {
            shelfHost.shelf.focus(null, focusedIndex)
            return@LaunchedEffect
        }
        val cards = TopShelfContent.cardsFor(key)
        if (cards.isEmpty() && !TopShelfContent.hasListingsPermission(appContext) &&
            !TopShelfContent.listingsAsked(appContext)
        ) {
            TopShelfContent.markListingsAsked(appContext)
            shelfPermLauncher.launch("android.permission.READ_TV_LISTINGS")
        }
        val app = withContext(Dispatchers.IO) {
            if (cards.isEmpty() && (focusBg != null || AppBackgrounds.has(key))) null
            else shelfHost.shelfAppFor(appContext, key)
        }
        if (focusedKey != key || !isDockApp || Wallpapers.moves() || Wallpapers.isTrending()) return@LaunchedEffect
        shelfHost.shelf.focus(app, focusedIndex)
    }
    // The shelf preview reads the shared page cache; if it is empty (fresh
    // start, no refresh yet), load through the same shared path the page
    // uses — throttled to the same 10-minute window, so focusing the tile
    // can never add a fetch.
    LaunchedEffect(focusedKey, isDockApp) {
        if (isDockApp && focusedKey == WEATHER_TILE_KEY) Weather.refreshPage()
    }
    LaunchedEffect(BilibiliSubs.version) {
        val key = focusedKey
        if (!isDockApp || key == null || !BilibiliSubs.isBilibili(key)) return@LaunchedEffect
        if (Wallpapers.moves() || Wallpapers.isTrending()) return@LaunchedEffect
        if (TopShelfContent.cardsFor(key).isEmpty()) return@LaunchedEffect
        shelfHost.shelf.focus(shelfHost.shelfAppFor(appContext, key), focusedIndex)
    }
    LaunchedEffect(HuyaSubs.version) {
        val key = focusedKey
        if (!isDockApp || key == null || !HuyaSubs.isHuya(key)) return@LaunchedEffect
        if (Wallpapers.moves() || Wallpapers.isTrending()) return@LaunchedEffect
        if (TopShelfContent.cardsFor(key).isEmpty()) return@LaunchedEffect
        shelfHost.shelf.focus(shelfHost.shelfAppFor(appContext, key), focusedIndex)
    }
    val gridEnabled = overlay == Overlay.None && kidsLock == null

    // A policy child session owns Home's wallpaper (its film and poster) for the length of the
    // session. This hook is null for parent Home, study mode, parent override and policy-off Home.
    val policyWallpaper = LocalPolicyHomeWallpaper.current
    val policyActive = policyWallpaper != null
    // Every child desktop names the focused app. In an active session and in Study mode this is
    // true; parent Home and policy-off Home keep Aerial's own name behavior.
    val policyFocusNames = LocalPolicyFocusNames.current

    val filmCover = remember { Animatable(0f) }
    val liveFilm = remember { LiveFilm() }
    DisposableEffect(liveFilm) {
        LiveFilm.onHome = liveFilm
        onDispose { if (LiveFilm.onHome === liveFilm) LiveFilm.onHome = null }
    }
    val homeVideo = remember { HomeVideo() }
    DisposableEffect(homeVideo) {
        HomeVideo.onHome = homeVideo
        onDispose { if (HomeVideo.onHome === homeVideo) HomeVideo.onHome = null }
    }
    var filmFailed by remember(vm.screensaverVisible) { mutableStateOf(false) }
    val filmSaverChosen = remember(vm.screensaverVisible) {
        vm.screensaverVisible && saverCarriesWallpaper(appContext) &&
            (filmCover.value > 0.5f || focusedRow == 0 && overlay == Overlay.None && moving == null)
    }
    val filmSaver = filmSaverChosen && !filmFailed
    LaunchedEffect(filmSaverChosen) {
        if (!filmSaverChosen) return@LaunchedEffect
        val moved = withTimeoutOrNull(FILM_SAVER_WAIT_MS) { snapshotFlow { filmCover.value > 0.99f }.first { it } }
        if (moved == null) {
            DiagLog.i("wallpaper film did not move for the screensaver; its own films instead")
            filmFailed = true
        }
    }
    val filmStopped by animateFloatAsState(
        if (liveFilm.stopped) 1f else 0f,
        tween(if (liveFilm.stopped) 250 else 900, easing = Motion.EaseOut), label = "film-stopped",
    )
    val carrying = filmSaver
    var saverOpaque by remember { mutableStateOf(false) }
    LaunchedEffect(vm.screensaverVisible, carrying) {
        saverOpaque = when {
            !vm.screensaverVisible -> false
            carrying -> false
            else -> {
                delay(1_100)
                true
            }
        }
    }
    val toSaver = remember { Animatable(0f) }
    LaunchedEffect(carrying) {
        when {
            reduced -> toSaver.snapTo(if (carrying) 1f else 0f)
            carrying -> toSaver.animateTo(1f, tween(2000, easing = Motion.EaseInOut))
            else -> toSaver.animateTo(0f, tween(650, easing = Motion.EaseOut))
        }
    }
    val clockToSaver = remember { Animatable(0f) }
    LaunchedEffect(carrying) {
        when {
            reduced -> clockToSaver.snapTo(if (carrying) 1f else 0f)
            carrying -> clockToSaver.animateTo(1f, tween(2000, easing = Motion.EaseInOut))
            else -> clockToSaver.animateTo(0f, tween(CLOCK_BACK_MS, easing = Motion.EaseInOut))
        }
    }

    val scroll = remember { Animatable(0f) }
    var dragged by remember { mutableStateOf(false) }
    val movingNow by rememberUpdatedState(moving)

    fun focusApp(index: Int) {
        val app = apps.getOrNull(index.coerceIn(0, (apps.size - 1).coerceAtLeast(0))) ?: return
        runCatching { requester(app.key).requestFocus() }
    }

    LaunchedEffect(vm.loaded, overlay) {
        if (!vm.loaded || overlay != Overlay.None) return@LaunchedEffect
        withFrameNanos { }
        val wanted = focusAfterOverlay
        focusAfterOverlay = null
        if (wanted != null) { focusedKey = wanted; pillFocused = false }
        val index = apps.indexOfFirst { it.key == focusedKey }
        if (pillFocused && focusedKey != null) runCatching { pillRequester.requestFocus() }
        else focusApp(if (index >= 0) index else if (wanted != null) indexAfterOverlay else lastFocusedIndex)
    }
    LaunchedEffect(overlay, vm.folderApps) {
        val open = (overlay as? Overlay.Folder)?.id ?: (overlay as? Overlay.AppMenu)?.inFolder ?: return@LaunchedEffect
        if (vm.folderApps[open].isNullOrEmpty()) vm.overlay = Overlay.None
    }
    LaunchedEffect(apps) {
        if (focusedKey != null && apps.none { it.key == focusedKey } && overlay == Overlay.None) {
            withFrameNanos { }
            focusApp(lastFocusedIndex)
        }
        moving?.let { withFrameNanos { }; runCatching { requester(it).requestFocus() } }
    }
    LaunchedEffect(moving) {
        val key = moving ?: return@LaunchedEffect
        withFrameNanos { }
        runCatching { requester(key).requestFocus() }
    }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused, vm.homeResetPending, vm.loaded) {
        if (windowFocused && vm.homeResetPending && vm.loaded) {
            withFrameNanos { }
            dragged = false
            focusApp(0)
            vm.homeResetPending = false
        }
    }

    LaunchedEffect(vm.homePressedTick) {
        if (vm.homePressedTick == 0 || !heroFocused) return@LaunchedEffect
        withFrameNanos { }
        heroTimerReset++
        heroFocused = false
        focusApp(0)
        vm.homeResetPending = false
    }

    BackHandler(enabled = overlay == Overlay.None && moving == null) {
        if (heroFocused) {
            heroTimerReset++
            heroFocused = false
            focusApp(if (focusedIndex >= 0) focusedIndex else lastFocusedIndex)
        } else {
            val scrolled = dragged && scroll.value > 1f
            dragged = false
            if (focusedRow > 0 || scrolled) focusApp(focusedIndex.coerceAtLeast(0) % columns)
            else if (AerialSettings.backStartsScreensaver) onStartScreensaver()
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { e ->
                if (e.nativeKeyEvent.keyCode != NativeKeyEvent.KEYCODE_BACK) dragged = false
                if (moving != null) {
                    val code = e.nativeKeyEvent.keyCode
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent code != NativeKeyEvent.KEYCODE_HOME
                    when (code) {
                        NativeKeyEvent.KEYCODE_DPAD_LEFT -> vm.moveBy(-1)
                        NativeKeyEvent.KEYCODE_DPAD_RIGHT -> vm.moveBy(1)
                        NativeKeyEvent.KEYCODE_DPAD_UP -> vm.moveBy(-columns)
                        NativeKeyEvent.KEYCODE_DPAD_DOWN -> vm.moveBy(columns)
                        NativeKeyEvent.KEYCODE_BACK, NativeKeyEvent.KEYCODE_DPAD_CENTER,
                        NativeKeyEvent.KEYCODE_ENTER, NativeKeyEvent.KEYCODE_NUMPAD_ENTER -> vm.endMove()
                        else -> return@onPreviewKeyEvent false
                    }
                    return@onPreviewKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.nativeKeyEvent.keyCode) {
                    NativeKeyEvent.KEYCODE_MENU -> {
                        if (overlay == Overlay.None && !pillFocused && focusedIndex >= 0) return@onPreviewKeyEvent false
                        if (overlay is Overlay.Folder) return@onPreviewKeyEvent false
                        vm.overlay = if (overlay is Overlay.ControlCenter) Overlay.None else Overlay.ControlCenter()
                        true
                    }
                    NativeKeyEvent.KEYCODE_SETTINGS -> {
                        // Kids and Elders mode keeps the settings shut, as Control Center does.
                        if (kidsLock != null || Restricted.active) return@onPreviewKeyEvent true
                        vm.whenUnlocked {
                            LaunchFallback.arm(SystemProbe.settingsFallbacks(appContext))
                            onOpen(SystemProbe.settingsIntent(appContext))
                        }
                        true
                    }
                    NativeKeyEvent.KEYCODE_TV_INPUT -> {
                        // Kids and Elders mode switches only to the inputs it shows, as tiles.
                        if (Restricted.active && !firmwareInputPanel) return@onPreviewKeyEvent true
                        if (firmwareInputPanel) {
                            return@onPreviewKeyEvent !PolicyModeCoordinator.sourceEntriesAllowed()
                        }
                        if (!PolicyModeCoordinator.sourceEntriesAllowed()) return@onPreviewKeyEvent true
                        vm.overlay = Overlay.ControlCenter(CcPage.Inputs)
                        true
                    }
                    else -> false
                }
            },
    ) {
        val rows = (apps.size + columns - 1) / columns
        val oneRow = AerialSettings.oneRowHome || rows <= 1
        val inGrid = focusedRow >= if (oneRow) 1 else 2
        val plateNames = AerialSettings.showAllNames && AerialSettings.homePlate
        val peek = AerialSettings.peekNextRow
        val hasPlate = AerialSettings.homePlate
        val largeClock = AerialSettings.largeClock
        val clockRightNow = AerialSettings.clockRight
        val metrics = remember(maxWidth, maxHeight, columns, oneRow, plateNames, peek, hasPlate, largeClock, clockRightNow) {
            GridMetrics(maxWidth, maxHeight, columns, oneRow, plateNames, peek, hasPlate, largeClock, clockRightNow)
        }
        val collapsePx = with(density) { metrics.collapse.toPx() }

        val target = with(density) { metrics.scrollFor(if (inGrid) focusedRow - (metrics.shelfRows - 1) else 0, rows).toPx() }
        val lift by animateFloatAsState(
            with(density) { if (focusedRow > 0 && !inGrid) metrics.shelfLift.toPx() else 0f },
            if (reduced || (focusedRow > 0 && !inGrid)) snap() else spring(dampingRatio = 1f, stiffness = 280f), label = "shelf-lift",
        )
        val maxScroll = with(density) { metrics.scrollFor(rows - 1, rows).toPx() }.coerceAtLeast(0f)
        LaunchedEffect(maxScroll) { scroll.updateBounds(0f, maxScroll) }
        val pastShelf by remember(collapsePx) { derivedStateOf { scroll.value > collapsePx / 2 } }
        val decay = rememberSplineBasedDecay<Float>()
        LaunchedEffect(target, dragged) {
            if (dragged) return@LaunchedEffect
            if (reduced) scroll.snapTo(target)
            else scroll.animateTo(target, spring(dampingRatio = 1f, stiffness = 280f))
        }

        val openFolder = (overlay as? Overlay.Folder)?.id ?: (overlay as? Overlay.AppMenu)?.inFolder
        val folderOpen = overlay is Overlay.HiddenApps || openFolder != null
        val ccOpen = overlay is Overlay.ControlCenter
        var sheetIn by remember { mutableStateOf(false) }
        var sheetWarm by remember { mutableStateOf(false) }
        val backdropFrost by animateFloatAsState(
            if (folderOpen) 1f else 0f,
            tween(320, easing = Motion.EaseOut), label = "backdrop-frost",
        )
        val backdropVeil by animateFloatAsState(
            if (ccOpen) 1f else 0f,
            tween(320, easing = Motion.EaseOut), label = "backdrop-veil",
        )
        val homeLayer = rememberGraphicsLayer()
        var homeShot by remember { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(ccOpen) {
            homeShot = null
            if (!ccOpen || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return@LaunchedEffect
            delay(HOME_SHOT_AFTER_MS)
            while (true) {
                homeShot = runCatching { homeLayer.toImageBitmap() }.getOrNull()
                delay(HOME_SHOT_EVERY_MS)
            }
        }

        val ambientApp = apps.getOrNull(focusedIndex) ?: apps.firstOrNull()

        val dragState = rememberDraggableState { delta ->
            dragged = true
            scope.launch(start = CoroutineStart.UNDISPATCHED) { scroll.snapTo(scroll.value - delta) }
        }
        val previewActive = vm.resumed && !vm.screensaverVisible && Wallpapers.sourceInput == null &&
            isDockApp && focusedIndex >= 0 && apps.getOrNull(focusedIndex)?.source != null
        LaunchedEffect(previewActive) {
            filmCover.snapTo(0f)
        }
        val filmMoves = !policyActive && vm.filmFront && !vm.screenOff && overlay == Overlay.None && !vm.screensaverVisible &&
            !pastShelf && !inGrid && moving == null
        val sourceInput = Wallpapers.sourceInput
            ?: if (previewActive) apps.getOrNull(focusedIndex)?.source?.id else null
        val filmStandsIn = overlay == Overlay.None || overlay is Overlay.ControlCenter || overlay is Overlay.Wallpaper ||
            overlay is Overlay.About || (overlay is Overlay.AppMenu && overlay.inFolder == null)
        when {
            policyActive -> policyWallpaper?.let { PolicyHomeFilm(it, active = !vm.screensaverVisible) }
            !previewActive && (focusBg == null || shelfCardsData) && Wallpapers.selectedId == Wallpapers.LIVE -> LiveWallpaper(
                moving = filmMoves && focusedRow == 0,
                keep = vm.filmFront && (!vm.screensaverVisible || filmSaver),
                cover = filmCover,
                hold = filmSaver && vm.filmFront,
                standIn = filmStandsIn,
                panel = overlay != Overlay.None,
                otherFormatSaver = vm.screensaverVisible && !filmSaver && Wallpapers.screensaver == ScreensaverMode.Aerial &&
                    !AerialFormats.screensaverCarriesWallpaper(appContext),
                lastInputAt = { vm.lastInputAt },
                live = liveFilm,
            )
            !previewActive && (focusBg == null || shelfCardsData) && Wallpapers.isVideo() -> key(Wallpapers.selectedId) {
                VideoWallpaper(
                    moving = filmMoves && focusedRow == 0,
                    keep = vm.filmFront && (!vm.screensaverVisible || filmSaver),
                    hold = filmSaver && vm.filmFront,
                    home = homeVideo,
                    standIn = filmStandsIn,
                    lastInputAt = vm.lastInputAt,
                    cover = filmCover,
                    behindApp = !vm.filmFront,
                )
            }
            sourceInput != null -> SourceWallpaper(sourceInput, show = vm.resumed && !vm.screensaverVisible, cover = filmCover)
        }
        val shelfAway = overlay != Overlay.None || vm.screensaverVisible || moving != null || inGrid
        LaunchedEffect(shelfAway) { shelfHost.shelf.away(shelfAway) }
        val heroVisible = Wallpapers.selectedId == Wallpapers.TRENDING && TmdbTrending.hasContent &&
            overlay == Overlay.None && !Wallpapers.moves() && moving == null && !inGrid && !previewActive
        // Composition gate for the hero itself: same as heroVisible but
        // WITHOUT !inGrid, WITHOUT the overlay check, and WITHOUT
        // !previewActive. When the user goes to the 2nd/3rd app row,
        // inGrid turns true and heroVisible drops the HeroRow from the
        // tree, which destroys the WebView -- coming back then reloads
        // the trailer from scratch and every later title is slow too.
        // Same when an overlay (Control Center) opens, and same when a
        // dock signal source is focused and its live preview shows: the
        // video must pause in place, not disappear. Keeping it composed
        // lets the video stay paused and resume on return instead of
        // reloading. The hero fades out while in the grid / preview
        // (HeroRow alpha) so the frosted backdrop / live preview shows.
        val heroComposed = Wallpapers.selectedId == Wallpapers.TRENDING && TmdbTrending.hasContent &&
            !Wallpapers.moves() && moving == null
        LaunchedEffect(heroComposed) {
            if (!heroComposed && trailerPlaying) trailerPlaying = false
        }
        // Pause the trailer (never destroy it) whenever the hero is not
        // the thing in front: deep in the app grid, an overlay open, the
        // app itself in the background (user inside another app), or a
        // dock signal source focused with its live preview showing.
        // Closing the overlay / coming back to the desktop resumes it
        // in place, no re-focus needed.
        val trailerPaused = inGrid || overlay != Overlay.None || !vm.resumed || previewActive || vm.screensaverVisible
        val shelfHasCards = TopShelfContent.shelfEnabled(appContext) && shelfCardsData &&
            !Wallpapers.moves() && !Wallpapers.isTrending() &&
            overlay == Overlay.None && !vm.screensaverVisible && moving == null && !inGrid
        // Top Shelf weather preview: the weather tile has no Top Shelf cards,
        // so the area above the Dock would stay empty. Show the top half of
        // the weather page there instead (user decision 2026-12-03) — same
        // data, same components, no new fetch path. The shelf owns the area
        // only while the tile is focused; anything else focused (or an
        // overlay, the screensaver, a move, the grid, a moving wallpaper, a
        // trending wallpaper, Top Shelf off, no data) leaves the old
        // behaviour alone.
        // Narrow recomposition (user 2026-12-06): HomeScreen reads only
        // Weather.hasPageData, never pageData itself. The flag flips
        // false -> true once, on the first load, and stays true, so a
        // refresh that only replaces the data object does not recompose
        // HomeScreen at all — only WeatherShelf, which reads pageData
        // internally, re-runs. Visibility conditions are unchanged.
        val weatherShelfVisible = TopShelfContent.shelfEnabled(appContext) &&
            isDockApp && focusedKey == WEATHER_TILE_KEY &&
            !Wallpapers.moves() && !Wallpapers.isTrending() &&
            overlay == Overlay.None && !vm.screensaverVisible && moving == null && !inGrid &&
            Weather.hasPageData && !Weather.pageKeyMissing
        // Focus for the weather shelf (user 2026-12-06: the panel is
        // out of the up/down chain): the shelf is display-only, so
        // there is no panel requester and no onOpen callback — the
        // tile's UP goes straight to the status capsule, the
        // capsule's DOWN comes straight back to the tile, and ENTER
        // on the tile itself opens the full page (see the tile's
        // onClick below). Nothing here needs remembering.
        val shelfUp = shelfHasCards
        val dockSlide by animateFloatAsState(
            targetValue = if (heroFocused) with(density) { (metrics.screenH - metrics.topRowY + 30.dp).toPx() } else 0f,
            animationSpec = if (reduced) snap() else tween(durationMillis = if (heroFocused) 500 else 450, easing = Motion.Ease),
            label = "hero-dock-slide",
        )
        val dotsBottomInset = metrics.screenH - metrics.topRowY
        val dotsShift by animateDpAsState(
            targetValue = if (heroFocused) dotsBottomInset - 10.dp + HeroRestLift else 0.dp,
            animationSpec = if (reduced) snap() else tween(durationMillis = if (heroFocused) 500 else 450, easing = Motion.Ease),
            label = "hero-dots-shift",
        )
        // While a trailer is playing only the logo stays on screen, so the
        // page dots fade out with the rest of the hero info.
        val dotsAlpha by animateFloatAsState(
            targetValue = if (trailerPlaying) 0f else 1f,
            animationSpec = if (reduced) snap() else tween(durationMillis = 400, easing = Motion.Ease),
            label = "hero-dots-alpha",
        )
        // Advance to the next hero slide. Shared by the 8s auto-advance and
        // by the trailer-ended callback, so a finished trailer moves on.
        val advance: () -> Unit = {
            val count = TmdbTrending.items.size
            if (count > 0) {
                heroDir = 1
                TmdbTrending.currentIndex = (TmdbTrending.currentIndex + 1) % count
            }
        }
        LaunchedEffect(heroVisible, heroTimerReset, TmdbTrending.currentIndex, vm.resumed, vm.screensaverVisible, trailerPlaying, heroFocused) {
            if (!heroVisible || !vm.resumed || vm.screensaverVisible) return@LaunchedEffect
            while (true) {
                delay(8_000)
                if (trailerPlaying) continue
                advance()
            }
        }
        LaunchedEffect(TmdbTrending.currentIndex, heroVisible, vm.resumed, vm.screensaverVisible) {
            if (!heroVisible || !vm.resumed || vm.screensaverVisible) return@LaunchedEffect
            Wallpapers.refreshTrendingStill(TmdbTrending.currentIndex)
        }
        LaunchedEffect(TmdbTrending.items.size) {
            val count = TmdbTrending.items.size
            if (count > 0 && TmdbTrending.currentIndex >= count) {
                heroDir = 0
                TmdbTrending.currentIndex = 0
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    if (heroFocused && !heroVisible && overlay == Overlay.None) heroFocused = false
                    if (heroFocused) {
                        when (e.nativeKeyEvent.keyCode) {
                            NativeKeyEvent.KEYCODE_DPAD_UP -> {
                                heroTimerReset++
                                heroFocused = false
                                runCatching { pillRequester.requestFocus() }
                                return@onPreviewKeyEvent true
                            }
                            NativeKeyEvent.KEYCODE_DPAD_DOWN -> {
                                heroTimerReset++
                                heroFocused = false
                                focusApp(if (focusedIndex >= 0) focusedIndex else lastFocusedIndex)
                                return@onPreviewKeyEvent true
                            }
                            NativeKeyEvent.KEYCODE_DPAD_LEFT -> {
                                val count = TmdbTrending.items.size
                                if (count > 0) {
                                    heroDir = -1
                                    TmdbTrending.currentIndex = (TmdbTrending.currentIndex - 1 + count) % count
                                    if (count > 1) Sounds.step() else Sounds.limit()
                                }
                                heroTimerReset++
                                return@onPreviewKeyEvent true
                            }
                            NativeKeyEvent.KEYCODE_DPAD_RIGHT -> {
                                val count = TmdbTrending.items.size
                                if (count > 0) {
                                    heroDir = 1
                                    TmdbTrending.currentIndex = (TmdbTrending.currentIndex + 1) % count
                                    if (count > 1) Sounds.step() else Sounds.limit()
                                }
                                heroTimerReset++
                                return@onPreviewKeyEvent true
                            }
                            else -> return@onPreviewKeyEvent false
                        }
                    }
                    if (heroVisible && isDockApp && e.nativeKeyEvent.keyCode == NativeKeyEvent.KEYCODE_DPAD_UP) {
                        Sounds.focusMoved()
                        heroTimerReset++
                        heroFocused = true
                        return@onPreviewKeyEvent true
                    }
                    val focusedCard = shelfHost.shelf.view().findFocus()
                    when (e.nativeKeyEvent.keyCode) {
                        NativeKeyEvent.KEYCODE_DPAD_LEFT,
                        NativeKeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (focusedCard == null) return@onPreviewKeyEvent false
                            val dir = if (e.nativeKeyEvent.keyCode == NativeKeyEvent.KEYCODE_DPAD_LEFT)
                                android.view.View.FOCUS_LEFT else android.view.View.FOCUS_RIGHT
                            val parent = focusedCard.parent as? android.view.ViewGroup
                            val next = runCatching { parent?.focusSearch(focusedCard, dir) }.getOrNull()
                            if (next != null && next != focusedCard) {
                                runCatching { next.requestFocus() }
                            }
                            true
                        }
                        NativeKeyEvent.KEYCODE_DPAD_UP -> {
                            if (!shelfHasCards) return@onPreviewKeyEvent false
                            if (focusedCard != null) false
                            else {
                                val entry = shelfHost.shelf.cardsEntry()
                                if (entry != null) {
                                    runCatching { entry.requestFocus() }
                                    true
                                } else false
                            }
                        }
                        else -> false
                    }
                }
                .draggable(
                    dragState,
                    Orientation.Vertical,
                    enabled = gridEnabled && rows > 1,
                    onDragStopped = { velocity ->
                        if (!reduced) scroll.animateDecay(-velocity, decay)
                    },
                )
                .pointerInput(Unit) { detectTapGestures { if (movingNow != null) vm.endMove() } }
                .graphicsLayer {
                    alpha = if (backdropFrost > 0.999f || homeShot != null || saverOpaque) 0f else 1f
                }
                .drawWithContent {
                    if (ccOpen && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        homeLayer.record { this@drawWithContent.drawContent() }
                        drawLayer(homeLayer)
                    } else if (sheetIn) {
                        clipRect(bottom = size.height - SheetCovers.toPx()) { this@drawWithContent.drawContent() }
                    } else drawContent()
                },
        ) {
            val plate = if (apps.isEmpty() || !AerialSettings.homePlate) null else with(density) {
                val second = if (metrics.shelfRows > 1) metrics.shelfSecond else 0.dp
                Rect(
                    (metrics.margin - PlatePadH).toPx(),
                    (metrics.topRowY - PlatePadV).toPx(),
                    (metrics.margin + metrics.pitchX * (columns - 1) + metrics.tileW + PlatePadH).toPx(),
                    (metrics.topRowY + metrics.tileH + PlatePadV + metrics.firstGap + second).toPx(),
                )
            }
            LaunchedEffect(Wallpapers.selectedId) { filmCover.snapTo(0f) }
            val pictureClip = remember(Wallpapers.backdrop) { Wallpapers.livePictureSpot()?.first }
            val clip = if (Wallpapers.selectedId == Wallpapers.LIVE) liveFilm.film?.id ?: pictureClip else null
            LaunchedEffect(clip) { Wallpapers.showClipGlass(clip) }
            val clipGlass = Wallpapers.clipGlass?.takeIf { it.first == clip }?.second
            HomeBackground(
                backdrop = if (policyActive) policyWallpaper?.image
                    else if (isDockApp && !shelfCardsData) focusBgShown ?: (Wallpapers.backdrop ?: ambientApp?.art?.backdrop)
                    else Wallpapers.backdrop ?: ambientApp?.art?.backdrop,
                middle = if (Wallpapers.moves()) { {} } else { {
                    val shelfPlateTop = if (AerialSettings.homePlate) metrics.topRowY - PlatePadV else metrics.topRowY - 8.dp
                    LaunchedEffect(shelfPlateTop) { shelfHost.shelf.setPlateTop(shelfPlateTop.value) }
                    ShelfHostView(shelfHost)
                    if (weatherShelfVisible) {
                        // WeatherShelf reads Weather.pageData itself (user
                        // 2026-12-06 narrow recomposition); HomeScreen
                        // never reads it, so a refresh re-runs only the
                        // Shelf, not the whole desktop.
                        WeatherShelf(
                            // Y of the Dock plate top: the Shelf
                            // fills down to 16dp above it (user
                            // 2026-12-06, TV photo: 94.5dp of dead
                            // space below the AQI bar).
                            plateTop = metrics.topRowY - PlatePadV,
                            // No own background in Top Shelf mode (user
                            // decision 2026-12-04): the shelf is
                            // transparent, the focused app's own
                            // background shows through. Display-only
                            // (user 2026-12-06): no onOpen, no focus
                            // wiring — the tile opens the page itself.
                        )
                    }
                } },
                hero = {
                    if (heroComposed) {
                        HeroRow(
                            items = TmdbTrending.items,
                            index = TmdbTrending.currentIndex.coerceIn(0, (TmdbTrending.items.size - 1).coerceAtLeast(0)),
                            dir = heroDir,
                            focused = heroFocused,
                            focusRequester = heroRequester,
                            bottomInset = metrics.screenH - metrics.topRowY,
                            modifier = Modifier.fillMaxSize(),
                            inGrid = inGrid,
                            previewActive = previewActive,
                            paused = trailerPaused,
                            resumed = vm.resumed,
                            screensaverVisible = vm.screensaverVisible,
                            onTrailerPlayingChanged = { playing ->
                                trailerPlaying = playing
                            },
                            onTrailerEnded = { advance() },
                            onOk = { TmdbTrending.playCurrentTrailer(appContext, showToast = false) },
                        )
                    }
                },
                frosted = if (policyActive) policyWallpaper?.frosted
                    else if (isDockApp && !shelfCardsData) focusBgFrostedShown ?: Wallpapers.frosted.takeIf { Wallpapers.backdrop != null }
                    else Wallpapers.frosted.takeIf { Wallpapers.backdrop != null },
                plate = plate,
                scroll = { scroll.value },
                plateSlide = { dockSlide },
                collapse = collapsePx,
                cover = if (policyActive) ({ policyWallpaper?.cover?.invoke() ?: 0f }) else ({ maxOf(filmCover.value, trailerCover) }),
                shadeMoving = !policyActive && sourceInput != null,
                filmStopped = if (policyActive) ({ 0f }) else ({ filmStopped }),
                toSaver = if (policyActive) ({ 0f }) else ({ toSaver.value }),
                filmGlass = if (policyActive) null else (Wallpapers.filmFrost ?: Wallpapers.frosted).takeIf { Wallpapers.moves() && Wallpapers.backdrop != null },
                lift = { lift },
                wallpaper = if (policyActive) "policy:child" else when {
                    isDockApp && focusBgShown != null && !shelfCardsData -> "appbg:$focusedKey"
                    else -> Wallpapers.selectedId
                },
                glassAwaitsStop = !policyActive && Wallpapers.selectedId == Wallpapers.LIVE && clipGlass == null,
                gridGlass = if (policyActive) null else clipGlass,
            )

            if (heroVisible) {
                val dotIndex = TmdbTrending.currentIndex.coerceIn(0, (TmdbTrending.items.size - 1).coerceAtLeast(0))
                HeroDots(
                    TmdbTrending.items.size,
                    dotIndex,
                    Modifier.align(Alignment.BottomCenter).padding(bottom = dotsBottomInset + 12.dp + HeroRestLift).offset(y = dotsShift).graphicsLayer { alpha = dotsAlpha },
                )
            }

            Box(
                Modifier
                    .fillMaxSize()
                    .offset { IntOffset(0, (-scroll.value + dockSlide).roundToInt()) },
            ) {
                val clockRight = AerialSettings.clockRight
                if (AerialSettings.largeClock && !shelfUp && !weatherShelfVisible && !heroVisible && !Wallpapers.isTrending() && !inGrid && !previewActive) {
                    ShelfClock(
                        now = now,
                        alignEnd = clockRight,
                        modifier = Modifier
                            .diagLayer("clock")
                            .align(if (clockRight) Alignment.TopEnd else Alignment.TopStart)
                            .padding(horizontal = metrics.margin)
                            .padding(top = metrics.clockY)
                            .graphicsLayer {
                                alpha = (1f - (scroll.value / collapsePx * 1.6f).coerceIn(0f, 1f))
                                compositingStrategy = CompositingStrategy.ModulateAlpha
                            },
                        toSaver = { clockToSaver.value },
                        saving = vm.screensaverVisible,
                        away = carrying,
                    )
                } else if (!clockRight && !shelfUp && !weatherShelfVisible && !heroVisible && !Wallpapers.isTrending() && Wallpapers.selectedId != Wallpapers.LIVE && !inGrid && !previewActive) {
                    CornerClock(
                        now = now,
                        modifier = Modifier
                            .diagLayer("clock")
                            .padding(start = metrics.margin, top = 28.dp)
                            .graphicsLayer {
                                alpha = (1f - (scroll.value / collapsePx * 1.6f).coerceIn(0f, 1f))
                                compositingStrategy = CompositingStrategy.ModulateAlpha
                            },
                        toSaver = { toSaver.value },
                        saving = vm.screensaverVisible,
                    )
                }

                val hiddenFrom = when {
                    !oneRow -> columns * 2
                    !peek -> columns
                    else -> Int.MAX_VALUE
                }
                apps.forEachIndexed { index, app ->
                    key(app.key) {
                        val (x, y) = metrics.slot(index, onTop = !inGrid)
                        val slotPx = with(density) { IntOffset(x.roundToPx(), y.roundToPx()) }
                        val slot = animateIntOffsetAsState(
                            slotPx,
                            spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow),
                            label = "slot",
                        )
                        val col = index % columns
                        val saverFade = remember(col) { { ((toSaver.value - 0.05f * col) / 0.6f).coerceIn(0f, 1f) } }
                        AppTile(
                            app = app,
                            width = metrics.tileW,
                            height = metrics.tileH,
                            focusRequester = requester(app.key),
                            // Up from the weather tile goes straight to
                            // the status capsule (user 2026-12-06: the
                            // shelf panel is out of the up/down chain);
                            // other tiles keep the default.
                            upRequester = if (app.key == WEATHER_TILE_KEY && weatherShelfVisible) pillRequester else null,
                            enabled = gridEnabled,
                            moving = moving == app.key,
                            opacity = { 1f - saverFade() },
                            nameAlways = policyFocusNames,
                            onFocused = {
                                focusedKey = app.key
                                lastFocusedIndex = index
                                pillFocused = false
                            },
                            onClick = { bounds ->
                                val mover = moving
                                if (mover == null) {
                                    // Built-in tiles open their own overlay, not an external app.
                                    if (app.key == WEATHER_TILE_KEY) vm.overlay = Overlay.Weather
                                    else if (app.key == STORE_TILE_KEY) {
                                        focusAfterOverlay = app.key
                                        indexAfterOverlay = index
                                        vm.overlay = Overlay.QuickStore
                                    }
                                    else {
                                        val folder = app.folder
                                        if (folder == null) onLaunch(app, bounds)
                                        else {
                                            focusAfterOverlay = app.key
                                            indexAfterOverlay = index
                                            vm.overlay = Overlay.Folder(folder.id)
                                        }
                                    }
                                }
                                else if (mover == app.key) vm.endMove()
                                else {
                                    vm.moveBy(index - apps.indexOfFirst { it.key == mover })
                                    runCatching { requester(mover).requestFocus() }
                                }
                            },
                            onLongPress = { bounds ->
                                // The weather tile gets the same menu as a real app;
                                // the rows that need a real package are hidden in AppMenu.
                                if (moving == null && !Restricted.active) {
                                    focusAfterOverlay = app.key
                                    indexAfterOverlay = index
                                    vm.overlay = Overlay.AppMenu(app.key, bounds ?: Rect.Zero)
                                }
                            },
                            modifier = Modifier
                                .diagLayer("tiles")
                                .offset { slot.value }
                                .offset { IntOffset(0, -lift.roundToInt()) }
                                .offset { IntOffset(0, (saverFade() * 18.dp.toPx()).roundToInt()) }
                                .then(
                                    if (index >= hiddenFrom) Modifier.graphicsLayer {
                                        alpha = (scroll.value / collapsePx * 2.5f).coerceIn(0f, 1f)
                                        compositingStrategy = CompositingStrategy.ModulateAlpha
                                    } else Modifier,
                                ),
                            rowStart = index % columns == 0,
                            rowEnd = index % columns == columns - 1 || index == apps.lastIndex,
                            showName = plate == null || index >= columns * metrics.shelfRows || plateNames,
                            nameOnPlate = plate != null && index < columns * metrics.shelfRows,
                        )
                    }
                }
            }
        }

        homeShot?.let { shot -> Canvas(Modifier.fillMaxSize()) { drawImage(shot) } }
        PanelBackdrop(Wallpapers.frosted.takeIf { Wallpapers.backdrop != null }, { backdropFrost }, { backdropVeil })

        Row(
            Modifier
                .align(Alignment.TopEnd)
                .padding(top = 28.dp, end = metrics.margin - 14.dp)
                .graphicsLayer { alpha = if (overlay is Overlay.ControlCenter) 0f else 1f },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!AerialSettings.largeClock && AerialSettings.clockRight && !shelfUp && !weatherShelfVisible && !heroVisible && !Wallpapers.isTrending() && Wallpapers.selectedId != Wallpapers.LIVE && !inGrid && !previewActive) {
                CornerClock(
                    now = now,
                    modifier = Modifier
                        .diagLayer("clock")
                        .padding(end = 14.dp)
                        .graphicsLayer {
                            alpha = (1f - (scroll.value / collapsePx * 1.6f).coerceIn(0f, 1f))
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                        },
                    toSaver = { toSaver.value },
                    saving = vm.screensaverVisible,
                )
            }
            StatusPill(
                now = now,
                network = vm.network,
                // aerial wallpaper (user 2026-12-06): the capsule also shows time + weather
                showTime = shelfHasCards || heroVisible || previewActive || weatherShelfVisible || (Wallpapers.selectedId == Wallpapers.LIVE && !AerialSettings.largeClock) || (if (dragged) pastShelf else inGrid),
                enabled = gridEnabled && moving == null,
                focusRequester = pillRequester,
                modifier = Modifier
                    .diagLayer("pill")
                    .focusProperties {
                        val key = focusedKey
                        if (key != null && apps.indexOfFirst { it.key == key } in 0 until columns) down = requester(key)
                    }
                    .onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown &&
                            e.nativeKeyEvent.keyCode == NativeKeyEvent.KEYCODE_DPAD_DOWN
                        ) {
                            // Weather shelf (user 2026-12-06): the panel
                            // is out of the chain, so DOWN from the
                            // capsule is NOT intercepted here — it falls
                            // through to the focusProperties above, whose
                            // down = requester(focusedKey) returns
                            // straight to the weather tile (focusedKey
                            // still names it: nothing clears it while
                            // the capsule is focused). Focus only, never
                            // launching anything.
                            if (heroVisible) {
                                heroTimerReset++
                                heroFocused = true
                                true
                            } else {
                                false
                            }
                        } else {
                            false
                        }
                    }
                    .graphicsLayer {
                        alpha = 1f - (toSaver.value * 2f).coerceIn(0f, 1f)
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                    },
                onFocused = { gained ->
                    if (gained) {
                        if (heroFocused) heroTimerReset++
                        heroFocused = false
                        if (focusedKey == null) {
                            if (apps.isNotEmpty()) focusApp(0)
                        } else {
                            pillFocused = true
                        }
                    }
                },
                onClick = {
                    pillFocused = true
                    vm.overlay = Overlay.ControlCenter()
                },
            )
        }

        AnimatedVisibility(
            visible = moving != null,
            enter = fadeIn(tween(200, easing = Motion.EaseOut)) + slideInVertically(tween(260, easing = Motion.EaseOut)) { it / 2 },
            exit = fadeOut(tween(150, easing = Motion.EaseOut)) + slideOutVertically(tween(150, easing = Motion.EaseOut)) { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp),
        ) {
            val touch = LocalConfiguration.current.touchscreen != Configuration.TOUCHSCREEN_NOTOUCH
            BasicText(
                stringResource(if (touch) R.string.move_hint_touch else R.string.move_hint),
                style = Type.Body,
                modifier = Modifier
                    .liquidGlass(20.dp)
                    .height(40.dp)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            )
        }

        // Once per process, while Home is idle: Control Center, then Personalize, drawn for a few
        // frames, nearly transparent, so that their first opening is not their first draw (see
        // ControlCenter, WallpaperSheet).
        var ccWarm by remember { mutableStateOf(false) }
        LaunchedEffect(vm.loaded) {
            if (!vm.loaded || ControlCenterWarmed.done) return@LaunchedEffect
            while (true) {
                delay(CC_WARM_AFTER_MS)
                val idle = SystemClock.uptimeMillis() - vm.lastInputAt > CC_WARM_AFTER_MS
                if (idle && vm.overlay == Overlay.None && !vm.screensaverVisible && vm.resumed) break
            }
            ControlCenterWarmed.done = true
            ccWarm = true
            repeat(3) { withFrameNanos { } }
            ccWarm = false
            withFrameNanos { }
            if (vm.overlay != Overlay.None) return@LaunchedEffect
            sheetWarm = true
            repeat(3) { withFrameNanos { } }
            sheetWarm = false
        }
        ControlCenter(
            visible = overlay is Overlay.ControlCenter,
            page = (overlay as? Overlay.ControlCenter)?.page ?: CcPage.Main,
            vm = vm,
            now = now,
            onOpen = { vm.overlay = Overlay.None; onOpen(it) },
            onClose = { vm.overlay = Overlay.None },
            warm = ccWarm,
            onShelf = !pastShelf,
            focusInputSettings = (overlay as? Overlay.ControlCenter)?.focusInputSettings == true,
            focus = (overlay as? Overlay.ControlCenter)?.focus ?: ControlCenterFocus.Default,
        )

        WeatherPage(
            visible = overlay is Overlay.Weather,
            // Opened full-screen page: it covers the Dock (user decision
            // 2026-12-03), so only a small bottom margin is needed. The
            // Top Shelf "Dock visible" rule is a separate path (HeroRow
            // bottomInset, line 810) and is untouched here.
            dockAvoidDp = 8.dp,
            onDismiss = { vm.overlay = Overlay.None },
        )

        FolderView(
            name = openFolder?.let { id -> apps.firstOrNull { it.folder?.id == id }?.label },
            apps = openFolder?.let { vm.folderApps[it] }.orEmpty(),
            visible = openFolder != null,
            enabled = overlay is Overlay.Folder,
            tileW = metrics.tileW,
            tileH = metrics.tileH,
            gap = metrics.gap,
            columns = columns,
            // A tap on the weather tile inside a folder opens the page, just
            // like a tap on the grid; launching it as an app would fail.
            onLaunch = { app, bounds ->
                if (app.key == WEATHER_TILE_KEY) vm.overlay = Overlay.Weather
                else if (app.key == STORE_TILE_KEY) vm.overlay = Overlay.QuickStore
                else onLaunch(app, bounds)
            },
            onLongPress = { app, bounds ->
                if (!Restricted.active) vm.overlay = Overlay.AppMenu(app.key, bounds ?: Rect.Zero, inFolder = openFolder)
            },
            movingKey = moving,
            onMove = { key, target -> vm.moveInFolder(key, target) },
            onEndMove = { vm.endMove() },
            onDismiss = { vm.overlay = Overlay.None },
        )

        val menu = overlay as? Overlay.AppMenu
        fun closeMenu() { vm.overlay = menu?.inFolder?.let { Overlay.Folder(it) } ?: Overlay.None }
        AppMenu(
            app = menu?.let { vm.entry(it.key) },
            anchor = menu?.anchor,
            inFolder = menu?.inFolder != null,
            folders = vm.folders(),
            onMove = { key ->
                val folderId = menu?.inFolder
                if (folderId == null) vm.startMove(key)
                else {
                    vm.startMoveInFolder(key)
                    vm.overlay = Overlay.Folder(folderId)
                }
            },
            onHide = { key ->
                closeMenu()
                vm.hide(key)
            },
            onInfo = { closeMenu(); onAppInfo(it) },
            onUninstall = { closeMenu(); onUninstall(it) },
            onUnpin = { key ->
                closeMenu()
                vm.entry(key)?.source?.let { vm.setSourcePinned(it, false) }
            },
            onResetIcon = { key ->
                closeMenu()
                vm.resetIcon(key)
            },
            onBootTarget = { key ->
                closeMenu()
                val entry = vm.entry(key)
                val source = entry?.source
                when {
                    source != null -> vm.chooseBootTarget(sourceId = source.id.takeIf { it != AerialSettings.bootSource })
                    entry != null -> vm.chooseBootTarget(pkg = key.takeIf { it != AerialSettings.bootApp })
                }
            },
            onSourceDevice = { id, device ->
                closeMenu()
                SourceLooks.chooseDevice(id, device)
            },
            onGrantInstall = { key ->
                closeMenu()
                val entry = vm.entry(key)
                val targetPkg = if (key == STORE_TILE_KEY) appContext.packageName else (entry?.packageName ?: key)
                val label = if (key == STORE_TILE_KEY) null else entry?.label
                vm.notify("正在通过本机 ADB 赋予安装权限…", Glyph.Shield)
                com.acplus.tv.LocalAdbGrants.grantInstallPermission(
                    context = appContext,
                    targetPkg = targetPkg,
                    label = label,
                    onWaiting = { vm.notify("请在电视弹窗中点击允许 ADB 调试", Glyph.Shield) },
                    onResult = { ok, msg -> vm.notify(msg, if (ok) Glyph.Check else Glyph.Shield) },
                )
            },
            onToFolder = { key, id ->
                val folderKey = vm.putInFolder(key, id)
                if (menu?.inFolder == null) focusAfterOverlay = folderKey
                closeMenu()
            },
            onOutOfFolder = { key ->
                vm.takeOutOfFolder(key)
                closeMenu()
            },
            onRenameFolder = { id, name ->
                vm.renameFolder(id, name)
                closeMenu()
            },
            onUngroup = { id ->
                vm.ungroup(id)
                closeMenu()
            },
            onDismiss = { closeMenu() },
        )

        HiddenAppsSheet(
            visible = overlay is Overlay.HiddenApps,
            apps = vm.hiddenApps,
            onUnhide = { key ->
                vm.unhide(key)
                if (vm.hiddenApps.isEmpty()) vm.overlay = Overlay.Wallpaper(WallpaperFocus.HiddenApps)
            },
            // Hidden apps are reached from Personalization, and Back returns there.
            onDismiss = { vm.overlay = Overlay.Wallpaper(WallpaperFocus.HiddenApps) },
        )

        KidsSetupSheet(
            visible = overlay is Overlay.Kids,
            candidates = vm.kidsCandidates,
            onStart = {
                if (!Restricted.enabled) Restricted.chooseEnabled(true)
                Restricted.start()
                vm.overlay = Overlay.None
                vm.homeResetPending = true
                KidsWatch.poke()
            },
            onDismiss = { vm.overlay = Overlay.Wallpaper() },
        )

        // Locked mid-panel (the day's time ran out with Control Center open): the lock is all there is.
        LaunchedEffect(kidsLock != null) {
            if (kidsLock != null) {
                if (vm.overlay !is Overlay.Pin) vm.overlay = Overlay.None
            }
        }
        KidsLockScreen(
            lock = kidsLock,
            pinOpen = overlay is Overlay.Pin,
            onParent = { right -> vm.overlay = Overlay.Pin(PinMode.Unlock) { vm.overlay = Overlay.None; right() } },
            onLeave = { Restricted.suspend(); KidsWatch.poke() },
        )

        WallpaperSheet(
            visible = overlay is Overlay.Wallpaper,
            focusTarget = (overlay as? Overlay.Wallpaper)?.focus ?: WallpaperFocus.Default,
            onSettled = { sheetIn = it },
            warm = sheetWarm,
            onDismiss = { vm.overlay = Overlay.ControlCenter(CcPage.Main, focus = ControlCenterFocus.Personalize) },
            hiddenCount = vm.hiddenApps.size,
            onHiddenApps = { vm.whenUnlocked { vm.overlay = Overlay.HiddenApps } },
            onStartScreensaver = {
                vm.overlay = Overlay.None
                onStartScreensaver()
            },
            onPin = { on ->
                if (on) vm.overlay = Overlay.Pin(PinMode.Create) { vm.overlay = Overlay.Wallpaper() }
                // Kids mode cannot be left without a PIN: it goes with it.
                else vm.whenUnlocked { AerialSettings.choosePin(null); Restricted.chooseEnabled(false); vm.overlay = Overlay.Wallpaper() }
            },
            onKids = vm::setUpKidsMode,
            homeStatus = vm.homeStatus,
            onUpdate = { vm.overlay = Overlay.ControlCenter(CcPage.Update) },
        )

        // From Personalize; Back returns to the sheet it was opened from.
        AboutSheet(
            visible = overlay is Overlay.About,
            onDismiss = { vm.overlay = Overlay.Wallpaper() },
        )

        QuickStoreDialog(
            visible = overlay is Overlay.QuickStore,
            onDismiss = { vm.overlay = Overlay.None },
        )

        val pin = overlay as? Overlay.Pin
        PinPad(
            visible = pin != null,
            mode = pin?.mode,
            onDone = { pin?.onDone?.invoke() },
            onCancel = { vm.overlay = Overlay.None },
        )

        NoticeBanner(vm.notice, Modifier.align(Alignment.TopCenter).padding(top = 24.dp), vm.noticeGlyph)

        Screensaver(visible = vm.screensaverVisible, apps = apps, now = now, skips = vm.screensaverSkips, carry = when {
                filmSaver -> if (Wallpapers.isVideo()) SaverCarry.Video(homeVideo) else SaverCarry.Film(liveFilm)
                else -> null
            },
        )
    }
}
