package com.acplus.tv.ui.policy

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.acplus.tv.policy.media.PolicyMediaKind
import com.acplus.tv.policy.media.PolicyVideoLibrary
import com.acplus.tv.policy.media.PolicyVideoSource
import com.acplus.tv.policy.media.PolicyWallpaperSelection
import com.acplus.tv.ui.policy.lockdesktop.PolicyLockFilm
import com.acplus.tv.wallpaper.Images
import com.acplus.tv.wallpaper.Wallpapers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.planyourtv.log.TvLog
import com.planyourtv.policy.PolicyFlowTrace

/**
 * The self-discipline wallpaper, used by the lock screen and by the active child session's Home.
 * Quiz pages deliberately keep their plain dark background: a moving picture there would pull
 * attention away from the questions. The lock role owns the picture: its poster is the still
 * frame the lock video was taken from, so the child surfaces show the same wallpaper even while
 * the video is paused or not yet rendering.
 *
 * The parent center can give the child a rotation of pictures and videos. [lockId] and [source]
 * describe the active item; [image] and [frosted] are the frame the surfaces draw underneath it.
 * While a film is playing that underlay stays on the previous picture, not on the film's own
 * poster: the player fades its first frame in over it, so an image -> film change never shows a
 * poster frame that the film immediately replaces. When the player is released ([playing] false,
 * e.g. under the screensaver) the active film's poster becomes the underlay instead.
 * [playlistSize], [onVideoEnded] and [onVideoError] let the players know whether to loop and how
 * to move on. An image holds for the configured interval, a video plays to its end, and a single
 * item keeps the old looping behaviour.
 *
 * The fallback is [PolicyDefaultWallpaper], never the owner's Home wallpaper. A missing or
 * unreadable poster therefore leaves child mode on the bundled kids picture instead of leaking the
 * parent wallpaper into the child's screens.
 *
 * Posters are decoded and shaded on a small per-process cache. [PolicyChildWallpaper] can be
 * returned before the first one finishes ([loading]); the lock screen can draw the shared default
 * meanwhile, while [PolicyHomeGate] keeps Home back until the frame is ready. Later rotation
 * changes keep the previous frame until the next one is decoded, so advanced navigation never
 * flashes the fallback.
 */
internal data class PolicyChildWallpaper(
    val lockId: String?,
    /** The active loop; null when the role's file is missing or unreadable. */
    val source: PolicyVideoSource?,
    val image: ImageBitmap?,
    val frosted: ImageBitmap?,
    /**
     * True once the active item's own still is decoded ([lockId]'s picture or poster), so a
     * surface that still shows a previous film's last frame can fade to it without waiting.
     * When [lockId] is null the bundled default is the still and this is true.
     */
    val imageReady: Boolean,
    val loading: Boolean,
    /** The parent-center sound preference; the player also requires [source] to have audio. */
    val soundEnabled: Boolean = false,
    /** Two or more items make the player advance; one keeps the old loop. */
    val playlistSize: Int = 1,
    val intervalMs: Long = PolicyVideoLibrary.WALLPAPER_DEFAULT_INTERVAL_MS,
    /** Called with the film that reached its natural end; null for a single looping item. */
    val onVideoEnded: ((PolicyVideoSource) -> Unit)? = null,
    /** Called with the film that cannot be decoded, so the rotation can skip it. */
    val onVideoError: ((PolicyVideoSource) -> Unit)? = null,
)

/**
 * Wallpaper for Home while a child session is active. Null means Aerial's own wallpaper.
 *
 * [PolicyHomeFilm] draws the lock role's video under Home; [cover] is how far its first frame
 * has replaced the poster.
 */
internal class PolicyHomeWallpaper(
    val image: ImageBitmap?,
    val frosted: ImageBitmap?,
    internal val source: PolicyVideoSource?,
    internal val filmCover: Animatable<Float, *>,
    internal val soundEnabled: Boolean = false,
    internal val playlistSize: Int = 1,
    internal val onVideoEnded: ((PolicyVideoSource) -> Unit)? = null,
    internal val onVideoError: ((PolicyVideoSource) -> Unit)? = null,
) {
    val cover: () -> Float = { filmCover.value }
}

/** The child wallpaper's film under Home. [active] false lets the screensaver's decoder have it. */
@Composable
internal fun PolicyHomeFilm(wallpaper: PolicyHomeWallpaper, active: Boolean) {
    // A picture is drawn by HomeBackground, but the film's SurfaceView stays composed: its last
    // frame must remain while the next picture fades in.
    val source = wallpaper.source?.takeIf { it.kind == PolicyMediaKind.VIDEO }
    PolicyLockFilm(
        source = source,
        cover = wallpaper.filmCover,
        active = active,
        soundEnabled = wallpaper.soundEnabled && source?.hasAudio == true,
        loop = wallpaper.playlistSize <= 1,
        onEnded = wallpaper.onVideoEnded,
        onError = wallpaper.onVideoError,
    )
}

internal val LocalPolicyHomeWallpaper = compositionLocalOf<PolicyHomeWallpaper?> { null }

/**
 * True on the Home Aerial draws for a child desktop (an active session or Study mode). Home then
 * names the focused app on its glass plate too, with the plate grown to hold it; parent Home and
 * policy-off Home keep Aerial's own name behavior.
 */
internal val LocalPolicyFocusNames = compositionLocalOf { false }

private data class CachedWallpaperImage(
    val image: ImageBitmap?,
    val frosted: ImageBitmap?,
)

/**
 * Three entries (previous, showing, next) are enough for a rotation and keep the memory cost
 * bounded: every entry is a pair of full-screen pictures plus its shaded copy remains in the
 * bitmap itself. A fresh decode still uses the bundled default until the poster is ready.
 */
private val wallpaperCache = object : LinkedHashMap<String, CachedWallpaperImage>(4, 0.75f, true) {
    override fun removeEldestEntry(
        eldest: MutableMap.MutableEntry<String, CachedWallpaperImage>,
    ): Boolean = size > 3
}

private val loadLock = Mutex()

/**
 * Loads and advances the active child's wallpaper rotation.
 *
 * An image holds for the configured interval; a video is never cut at that interval but plays
 * to its natural end (with a duration-based watchdog for decoders that never report one). An
 * item that fails to decode is skipped. [playing] is false while the screensaver hides Home: the
 * frame stays, but neither the interval nor a carousel video's end moves the rotation on. The
 * timer also waits while the screen is not STARTED, so a paused app does not consume intervals.
 */
@Composable
internal fun rememberPolicyChildWallpaperState(playing: Boolean = true): PolicyChildWallpaper {
    val context = LocalContext.current.applicationContext
    // Each child-mode subject owns a rotation. Switching the TV's member (local or cloud)
    // changes this key, so the rotation must be resolved again even though no preference key
    // was touched.
    val subjectKey = rememberPolicyMediaSubjectKey()
    // The parent center is an overlay above the lock screen: choosing a wallpaper there must
    // update the picture underneath it without waiting for the next lock entry.
    var roleRevision by remember(context) { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val prefs = context.getSharedPreferences("quiz-intro", Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (PolicyVideoLibrary.isMediaPreferenceKey(key)) roleRevision++
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    // These are deliberately not keyed by the member: a member switch must keep the picture that
    // is already on screen until the next member's first frame is decoded. Re-keying reset every
    // one of them, which flashed the bundled default between the two children's wallpapers.
    var selection by remember(context) {
        mutableStateOf<PolicyWallpaperSelection?>(null)
    }
    var activeIndex by remember(context) { mutableIntStateOf(0) }
    var firstReady by remember(context) { mutableStateOf(false) }
    var images by remember(context) {
        mutableStateOf<Map<String, CachedWallpaperImage>>(emptyMap())
    }
    var lastShown by remember(context) { mutableStateOf<CachedWallpaperImage?>(null) }
    val sound = remember(context, subjectKey, roleRevision) {
        // Preferences only. The player checks the item's audio capability separately.
        runCatching { PolicyVideoLibrary.lockSoundPreference(context) }.getOrDefault(true)
    }

    LaunchedEffect(context, subjectKey, roleRevision) {
        // Keep the current picture when an unrelated preference (e.g. sound) changes; only
        // restart at the first item when the active one was removed or replaced.
        val previousId = selection?.items?.getOrNull(activeIndex)?.id
        // Read preferences and resolve the playable files off the main thread; changing the
        // wallpaper must not spend a frame on the library's filesystem checks.
        val loaded = withContext(Dispatchers.IO) {
            runCatching { PolicyVideoLibrary.lockSelection(context) }
                .getOrElse { error ->
                    TvLog.w(PolicyFlowTrace.TAG, "wallpaper.ui.read failed", error)
                    PolicyWallpaperSelection(emptyList(), 0L)
                }
        }
        selection = loaded
        val retained = loaded.items.indexOfFirst { it.id == previousId }
        activeIndex = if (retained >= 0) retained else 0
        if (PolicyFlowTrace.enabled()) {
            PolicyFlowTrace.event(
                "wallpaper.ui.selection",
                "subject" to subjectKey,
                "items" to loaded.items.size,
                "index" to activeIndex,
                "active" to (loaded.items.getOrNull(activeIndex)?.id ?: "-"),
                "interval" to loaded.intervalMs,
                "retained" to (retained >= 0),
            )
        }
    }

    val items = selection?.items.orEmpty()
    val active = items.getOrNull(activeIndex)
    val fallback = cachedPolicyDefaultWallpaper()
    val defaultStill = remember(fallback?.image, fallback?.frosted) {
        CachedWallpaperImage(fallback?.image, fallback?.frosted)
    }
    val activeStill = active?.let { images[it.id] }
    val resolved = selection != null
    val shown = when {
        // The first selection is still being read: keep the frame already on screen.
        !resolved -> lastShown ?: defaultStill
        // No configured item (or a role whose file is gone): the bundled kids picture.
        active == null -> defaultStill
        // A still picture: show it as soon as it is decoded.
        active.source.kind != PolicyMediaKind.VIDEO -> activeStill ?: lastShown ?: defaultStill
        // A film whose player is released (screensaver, parent center) shows its poster. Its
        // player may have been released before a new frame was decoded, so prefer the poster.
        !playing -> activeStill ?: lastShown ?: defaultStill
        // A playing film fades in over the frame that was already there, never over a poster
        // taken from a different moment of the video.
        else -> lastShown ?: activeStill ?: defaultStill
    }
    // A new picture is only "ready" when the active item's own image is decoded. The parent uses
    // this to fade a film's cover out to it; otherwise the last frame stays until then.
    val imageReady = resolved && (active == null || activeStill != null)

    LaunchedEffect(selection, activeIndex) {
        val expectedSelection = selection ?: return@LaunchedEffect
        if (active == null) {
            if (PolicyFlowTrace.enabled()) {
                PolicyFlowTrace.event(
                    "wallpaper.ui.default",
                    "reason" to "no-active-item",
                    "items" to items.size,
                )
            }
            loadPolicyDefaultWallpaper(context)
            firstReady = true
            return@LaunchedEffect
        }
        val expectedIndex = activeIndex
        val next = if (items.size > 1) {
            items[(expectedIndex + 1) % items.size].takeIf { it.id != active.id }
        } else {
            null
        }
        // Keep the already-decoded preload if it is still the next item; replacing the map with
        // only the active entry would throw it away and decode the same poster twice.
        val cachedNext = next?.let { images[it.id] }
        val activeImage = images[active.id] ?: loadWallpaperImage(context, active.source)
        // The member or rotation may have changed while the bitmap was decoding. An old result
        // must not overwrite the new member's picture.
        if (selection !== expectedSelection || activeIndex != expectedIndex) return@LaunchedEffect
        // Publish the frame that is about to be shown before decoding the preload, so an image
        // switch does not wait for two bitmaps.
        images = buildMap {
            put(active.id, activeImage)
            if (next != null && cachedNext != null) put(next.id, cachedNext)
        }
        firstReady = true
        // Decode the next poster ahead of the timer. It is the only preload: a 20-item rotation
        // must not keep 20 full-screen pictures in memory, so this map holds just these two.
        if (next != null && cachedNext == null) {
            val nextImage = loadWallpaperImage(context, next.source)
            if (selection === expectedSelection && activeIndex == expectedIndex) {
                images = images + (next.id to nextImage)
            }
        }
    }

    // Remember the last picture (or the bundled default) that was fully resolved. A playing film
    // never replaces it: the frame is exactly what the film's first frame fades in over. A film
    // whose player is released does replace it with its poster, so resuming the player does not
    // dissolve back to a picture from an earlier rotation item.
    LaunchedEffect(resolved, active?.id, activeStill, playing) {
        if (!resolved) return@LaunchedEffect
        val stable = when {
            active == null -> defaultStill
            active.source.kind != PolicyMediaKind.VIDEO -> activeStill
            !playing -> activeStill
            else -> null
        }
        if (stable != null && lastShown != stable) lastShown = stable
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var foreground by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> foreground = true
                Lifecycle.Event.ON_STOP -> foreground = false
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    // A carousel callback can arrive while playback is paused (screensaver, parent center, or a
    // stopped activity). Keep that event instead of dropping it, and apply it when playback
    // resumes. The URI identifies the item, so a late callback from a released player cannot
    // skip the item that replaced it.
    var pendingAdvance by remember(context, subjectKey) { mutableStateOf<String?>(null) }
    // Reads the live index, so a natural end and a timer cannot advance the same item twice.
    val advance: (Int) -> Unit = { expected ->
        if (activeIndex == expected && items.size > 1) {
            activeIndex = (expected + 1) % items.size
        }
    }
    val requestAdvance: (PolicyVideoSource) -> Unit = { ended ->
        if (items.size > 1 && ended.uri == active?.source?.uri) {
            if (playing && foreground) {
                activeIndex = (activeIndex + 1) % items.size
            } else {
                pendingAdvance = ended.uri.toString()
            }
        }
    }
    LaunchedEffect(selection, activeIndex, playing, foreground, pendingAdvance) {
        if (!playing || !foreground || items.size < 2) return@LaunchedEffect
        val pending = pendingAdvance
        if (pending != null) {
            pendingAdvance = null
            if (pending == active?.source?.uri?.toString()) {
                activeIndex = (activeIndex + 1) % items.size
            }
            return@LaunchedEffect
        }
        val expected = activeIndex
        val source = items.getOrNull(expected)?.source ?: return@LaunchedEffect
        when {
            // A still picture has no natural end; the configured interval is its hold.
            source.kind == PolicyMediaKind.IMAGE -> {
                delay(selection?.intervalMs ?: PolicyVideoLibrary.WALLPAPER_DEFAULT_INTERVAL_MS)
                advance(expected)
            }
            // The player normally reports its end. If a decoder stalls without an error, the
            // film's own duration plus a grace period still releases the rotation.
            source.durationMs > 0L -> {
                delay(source.durationMs + ROTATION_VIDEO_GRACE_MS)
                advance(expected)
            }
            // A video without duration metadata may also report no end on some decoders; a
            // generous cap keeps the rotation from parking on it forever.
            else -> {
                delay(ROTATION_VIDEO_UNKNOWN_DURATION_MS)
                advance(expected)
            }
        }
    }

    return PolicyChildWallpaper(
        lockId = active?.id,
        source = active?.source,
        image = shown.image,
        frosted = shown.frosted,
        imageReady = imageReady,
        loading = selection == null || !firstReady,
        soundEnabled = sound,
        playlistSize = items.size,
        intervalMs = selection?.intervalMs ?: PolicyVideoLibrary.WALLPAPER_DEFAULT_INTERVAL_MS,
        onVideoEnded = if (items.size > 1) requestAdvance else null,
        onVideoError = if (items.size > 1) requestAdvance else null,
    )
}

/**
 * How long after a film's own duration the carousel waits before treating the decoder as
 * stalled. Long enough for buffering a local file, short enough that a broken item does not
 * hold the desktop forever.
 */
private const val ROTATION_VIDEO_GRACE_MS = 4_000L

/**
 * Last-resort hold for a film whose metadata and player both fail to report an end. Wallpaper
 * uploads normally carry a duration; this only keeps a broken item from freezing the rotation
 * until the next key press.
 */
private const val ROTATION_VIDEO_UNKNOWN_DURATION_MS = 10L * 60 * 1000

private suspend fun loadWallpaperImage(
    context: Context,
    source: PolicyVideoSource,
): CachedWallpaperImage = loadLock.withLock {
    wallpaperCache[source.uri.toString()]?.let { return@withLock it }
    val poster = source.poster?.takeIf { it.isFile && it.length() > 0 }
    val decoded = poster?.let {
        withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull()
        }
    }
    if (decoded == null) {
        // The lock role can be selected while its file is still unavailable (deleted outside
        // the app). In that case the default wallpaper is the child backdrop, not Home's.
        val fallback = loadPolicyDefaultWallpaper(context)
        return@withLock CachedWallpaperImage(fallback?.image, fallback?.frosted)
            .also { wallpaperCache[source.uri.toString()] = it }
    }
    val loaded = withContext(Dispatchers.Default) {
        val frosted = runCatching { Images.frost(decoded) }.getOrNull()
        // Shade after frosting, as the shared default does; Home expects the same shading on
        // this picture as on any other static wallpaper.
        val shaded = runCatching { Images.shadeForHome(decoded) }.getOrNull() ?: decoded
        CachedWallpaperImage(shaded.asImageBitmap(), frosted?.asImageBitmap())
    }
    wallpaperCache[source.uri.toString()] = loaded
    loaded
}

/**
 * The background for the short "preparing desktop" wait. A child transition keeps the child
 * wallpaper; a parent unlock shows the owner's wallpaper, so leaving the session does not flash
 * black or the child's picture.
 */
@Composable
internal fun PolicyPreparingBackdrop(
    wallpaper: PolicyChildWallpaper?,
    childActive: Boolean,
    modifier: Modifier = Modifier,
) {
    if (childActive) {
        val fallback = rememberPolicyDefaultWallpaperState()
        PreparingBackdrop(wallpaper?.image ?: fallback?.image, modifier)
        return
    }
    PreparingBackdrop(Wallpapers.backdrop, modifier)
}

@Composable
private fun PreparingBackdrop(image: ImageBitmap?, modifier: Modifier) {
    Box(modifier.fillMaxSize().background(PolicyBackdropBase)) {
        image?.let {
            Image(
                bitmap = it,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(Modifier.fillMaxSize().background(PolicyPreparingScrim))
    }
}

private val PolicyBackdropBase = Color(0xFF03060C)

private val PolicyPreparingScrim = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = 0.26f),
    0.5f to Color.Black.copy(alpha = 0.16f),
    1f to Color.Black.copy(alpha = 0.42f),
)
