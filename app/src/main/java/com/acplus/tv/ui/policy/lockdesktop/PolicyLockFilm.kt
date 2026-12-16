package com.acplus.tv.ui.policy.lockdesktop

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.exoplayer.ExoPlayer
import com.acplus.tv.policy.media.PolicyMediaKind
import com.acplus.tv.policy.media.PolicyVideoSource
import com.acplus.tv.ui.theme.Motion

/**
 * The child-mode film chosen in the parent center, looping behind the lock desktop. It is
 * silent unless the parent turned the wallpaper sound on and the film has a decodable audio
 * track; parent mode never uses this composable or reads that preference.
 *
 * A SurfaceView sits behind the window, so the lock screen keeps its root transparent while
 * this is composed and fades its own underlay picture out through [cover] once the first frame
 * is ready. Sound fades in only after that frame, so a decoder error never leaves audio running
 * over the fallback picture.
 *
 * [source] is null (or a still picture) between two films. The SurfaceView stays composed then
 * with no player, so the last video frame remains behind the window while the caller fades its
 * next picture in. Removing the view at that point dropped the frame and flashed the window's
 * black between a film and a photo.
 *
 * The decoder is released with the lock screen and paused when the app stops. A film that
 * cannot be decoded leaves [cover] at zero, so the caller's picture simply stays.
 *
 * The window stops with the app (screen off) and its surface is destroyed; a fresh, empty
 * surface comes back on the way in. The surface's first buffers can be composited before the
 * decoder's crop scaling settles, which stretched a landscape film into the portrait window
 * for a moment. A surface without a frame is therefore covered by the caller's poster again
 * until the decoder reports a new first frame on it.
 *
 * [active] false releases the decoder and drops [cover] back to zero while the caller shows its
 * poster instead (a screensaver, or a quiz start shell with an intro film of its own). The same
 * source starts again, from its first frame, once the caller lets it play.
 */
@Composable
internal fun PolicyLockFilm(
    source: PolicyVideoSource?,
    cover: Animatable<Float, *>,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    soundEnabled: Boolean = false,
    /** A single wallpaper loops; a carousel item ends so the rotation can move on. */
    loop: Boolean = true,
    /** Called with the non-looping item that reached its end; advances the rotation once. */
    onEnded: ((PolicyVideoSource) -> Unit)? = null,
    /** Called with the carousel item that cannot be decoded, so the caller can skip it. */
    onError: ((PolicyVideoSource) -> Unit)? = null,
) {
    // A still picture is drawn by the caller's backdrop; it must never reach ExoPlayer. It does
    // keep the SurfaceView below, though.
    val video = source?.takeIf { it.kind == PolicyMediaKind.VIDEO }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // The SurfaceView survives source changes. Re-keying it here reset the reference to null
    // while the AndroidView factory kept the old view, so every carousel item after the first
    // prepared its player without any surface and stayed on its poster.
    var surface by remember { mutableStateOf<SurfaceView?>(null) }
    var failed by remember(video) { mutableStateOf(false) }
    var firstFrame by remember(video) { mutableStateOf(false) }
    // Counts the surfaces this view has had, and the surface whose frame is on screen. The
    // window stop destroys the surface; the one that comes back starts empty and must stay
    // behind the caller's poster until the decoder renders into it again.
    var surfaceGeneration by remember { mutableIntStateOf(0) }
    var frameGeneration by remember { mutableIntStateOf(0) }
    var player by remember(video) { mutableStateOf<ExoPlayer?>(null) }
    val playerNow by rememberUpdatedState(player)
    val videoNow by rememberUpdatedState(video)
    val onEndedNow by rememberUpdatedState(onEnded)
    val onErrorNow by rememberUpdatedState(onError)
    val loopNow by rememberUpdatedState(loop)
    val activeNow by rememberUpdatedState(active)

    // The cover is not reset when the source changes. A picture-to-film change must keep the
    // picture opaque until the player reports its first frame; a film-to-picture change is the
    // caller's own fade, started only once the next picture is decoded (see PolicyLockScreen).
    LaunchedEffect(active) {
        if (!active) {
            // The next player renders its first frame again; until then the caller's poster is
            // the picture, not the frame this one stopped on.
            firstFrame = false
            cover.snapTo(0f)
        }
    }
    LaunchedEffect(firstFrame, failed, surfaceGeneration, frameGeneration) {
        when {
            failed -> cover.snapTo(0f)
            // The surface on screen has not rendered a frame of its own yet. The generation
            // pair makes this independent of event order: a frame reported before this effect
            // ran has already claimed the new surface, so there is nothing to hide.
            frameGeneration < surfaceGeneration -> {
                firstFrame = false
                cover.snapTo(0f)
            }
            firstFrame -> cover.animateTo(
                targetValue = 1f,
                animationSpec = tween(540, easing = Motion.EaseOut),
            )
        }
    }

    // The wallpaper is quiet by default; a parent who enabled sound gets a low, duckable
    // music stream. Tying the fade to firstFrame keeps audio and picture together.
    val targetVolume = if (soundEnabled && active && firstFrame && !failed) {
        FILM_VOLUME
    } else {
        0f
    }
    val audioVolume by animateFloatAsState(
        targetValue = targetVolume,
        animationSpec = tween(if (targetVolume > 0f) 500 else 250, easing = Motion.EaseOut),
        label = "policy-lock-film-volume",
    )
    LaunchedEffect(player, audioVolume) {
        player?.volume = audioVolume
    }
    // Switching the parent-center toggle must not restart the wallpaper. Apply the audio track
    // choice to the live player; a muted film also stops requesting audio focus.
    LaunchedEffect(player, loop) {
        player?.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }
    LaunchedEffect(player, soundEnabled) {
        val exo = player ?: return@LaunchedEffect
        exo.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            soundEnabled,
        )
        exo.trackSelectionParameters = TrackSelectionParameters.Builder()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !soundEnabled)
            .build()
        if (!soundEnabled) exo.volume = 0f
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> playerNow?.pause()
                Lifecycle.Event.ON_START -> playerNow?.let { exo ->
                    // A film that ended while the app was stopped stays ENDED after play();
                    // report it again so the rotation does not park on its last frame. Use the
                    // live source: this observer outlives carousel advances.
                    val film = videoNow
                    if (activeNow && !loopNow && film != null &&
                        exo.playbackState == Player.STATE_ENDED
                    ) {
                        onEndedNow?.invoke(film)
                    } else {
                        exo.play()
                    }
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    DisposableEffect(video, failed, active) {
        val film = video
        if (film == null || failed || !active) return@DisposableEffect onDispose { }

        var active = true
        val exo = ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(film.uri))
            repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
            videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                soundEnabled,
            )
            volume = 0f
            trackSelectionParameters = TrackSelectionParameters.Builder()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !soundEnabled)
                .build()
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (!active) return
                    // The frame belongs to whatever surface the decoder is attached to now;
                    // it can be reported before composition has seen the new generation.
                    frameGeneration = surfaceGeneration
                    firstFrame = true
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (!active) return
                    failed = true
                    // A broken carousel item must not hold the desktop until a timer fires.
                    if (!loopNow) onErrorNow?.invoke(film)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    // A carousel film moves on at its natural end; a single wallpaper keeps
                    // its old repeat-one loop.
                    if (active && !loopNow && playbackState == Player.STATE_ENDED) {
                        onEndedNow?.invoke(film)
                    }
                }
            })
            surface?.let { setVideoSurfaceView(it) }
            prepare()
            playWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        player = exo

        onDispose {
            active = false
            if (player === exo) player = null
            exo.release()
        }
    }

    // Always composed, even for a still picture or a null source: releasing the old player
    // leaves its last frame on the surface, and the next picture fades in over exactly that
    // frame instead of over the window's black.
    AndroidView(
        factory = { ctx ->
            SurfaceView(ctx).also { view ->
                surface = view
                // The holder outlives a window stop: report every surface the view loses or
                // gets back so the poster can cover the empty one until the decoder renders.
                view.holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        surfaceGeneration++
                    }

                    override fun surfaceChanged(
                        holder: SurfaceHolder,
                        format: Int,
                        width: Int,
                        height: Int,
                    ) = Unit

                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        surfaceGeneration++
                    }
                })
                player?.setVideoSurfaceView(view)
            }
        },
        onRelease = { view ->
            player?.clearVideoSurfaceView(view)
            if (surface === view) surface = null
        },
        modifier = modifier.fillMaxSize(),
    )
}

/** Low enough to sit under quiz prompts and parent speech, loud enough to be audible. */
private const val FILM_VOLUME = 0.40f
