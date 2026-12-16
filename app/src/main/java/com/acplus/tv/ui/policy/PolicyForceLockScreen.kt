package com.acplus.tv.ui.policy

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.acplus.tv.R
import com.acplus.tv.policy.PolicyProduct
import com.acplus.tv.ui.home.ShelfClock
import com.acplus.tv.ui.home.rememberNow
import com.acplus.tv.ui.home.timeText
import com.acplus.tv.policy.media.PolicyMediaKind
import com.acplus.tv.ui.policy.lockdesktop.LockDesktopBackdrop
import com.acplus.tv.ui.policy.lockdesktop.PolicyLockFilm
import com.acplus.tv.ui.theme.Motion
import com.acplus.tv.ui.theme.Palette
import com.acplus.tv.ui.theme.Type
import com.planyourtv.policy.PolicyUiState
import java.time.Instant
import java.time.ZoneId

/**
 * The parent's force lock: the child wallpaper, the desktop clock and a lock mark, with no
 * icons, chrome or focusable controls. It replaces the whole child gate, so no Home, lock dock or
 * quiz surface is composed underneath it. The same screen serves the LOCAL Web and the hosted
 * rule guard; only the lease source differs.
 *
 * The screen is read-only. Back is consumed, the pad consumes every product key it understands,
 * and Home/recents/other launches stay with the existing Home Guard backstop (`isLockScreen`).
 * Only the parent Web or phone can end the lease early; otherwise it ends by itself at its
 * deadline.
 */
@Composable
internal fun PolicyForceLockScreen(
    state: PolicyUiState,
    childWallpaper: PolicyChildWallpaper?,
) {
    val parentCenterVisible by PolicyProduct.parentCenterVisible.collectAsState()
    val focus = remember { FocusRequester() }
    // The parent center, if it was open when the lock started, is closed by the gate in the same
    // frame; take focus once it is gone, so the remote cannot reach the panel's controls.
    LaunchedEffect(parentCenterVisible) {
        if (!parentCenterVisible) runCatching { focus.requestFocus() }
    }
    BackHandler(enabled = true) { }
    val now by rememberNow()
    // The film's first frame fades in over its poster; a picture replacing a film waits until it
    // is decoded, so the last frame never flashes the window's black.
    val source = childWallpaper?.source
    val sourceKind = source?.kind
    val stillReady = childWallpaper == null || childWallpaper.imageReady
    val filmCover = remember { Animatable(0f) }
    LaunchedEffect(sourceKind, stillReady) {
        if (sourceKind != PolicyMediaKind.VIDEO && stillReady) {
            filmCover.animateTo(0f, tween(450, easing = Motion.EaseOut))
        }
    }
    val unlockAt = remember(state.forceLockUntilEpochMs) {
        Instant.ofEpochMilli(state.forceLockUntilEpochMs).atZone(ZoneId.systemDefault())
            .toLocalDateTime()
    }
    val remainingSeconds = state.forceLockRemainingSeconds.coerceAtLeast(0L)
    val remainingText = if (remainingSeconds < 60L) {
        stringResource(R.string.policy_force_lock_less_than_minute)
    } else {
        val minutes = (remainingSeconds + 59L) / 60L
        if (minutes > 60L) {
            stringResource(
                R.string.policy_force_lock_remaining_hours,
                (minutes / 60L).toInt(),
                (minutes % 60L).toInt(),
            )
        } else {
            stringResource(R.string.policy_force_lock_remaining_minutes, minutes.toInt())
        }
    }
    val autoUnlock = stringResource(
        R.string.policy_force_lock_auto_unlock,
        timeText(unlockAt),
    )
    Box(
        Modifier
            .fillMaxSize()
            // A window-wide opaque fill would hide the wallpaper film's SurfaceView, which sits
            // behind the window. The backdrop keeps its own opaque base for still pictures.
            .background(if (childWallpaper != null) Color.Transparent else Color.Black)
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) {
                    false
                } else {
                    when (event.key) {
                        Key.DirectionUp,
                        Key.DirectionDown,
                        Key.DirectionLeft,
                        Key.DirectionRight,
                        Key.Enter,
                        Key.NumPadEnter,
                        Key.DirectionCenter,
                        Key.Menu,
                        Key.Back -> true
                        else -> false
                    }
                }
            },
    ) {
        PolicyLockFilm(
            source = source,
            cover = filmCover,
            // The force lock is silent: no wallpaper audio, no video sound, no cues.
            soundEnabled = false,
            loop = (childWallpaper?.playlistSize ?: 1) <= 1,
            onEnded = childWallpaper?.onVideoEnded,
            onError = childWallpaper?.onVideoError,
        )
        LockDesktopBackdrop(
            dockSlots = 0,
            cover = { filmCover.value },
            policyDefault = true,
            policyImage = childWallpaper?.image,
            policyFrosted = childWallpaper?.frosted,
        )
        // A flat scrim keeps the white text readable on a bright picture without hiding the
        // wallpaper; the backdrop already darkens its edges for Home's chrome.
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.18f)))
        ShelfClock(
            now = now,
            modifier = Modifier.align(Alignment.TopStart).padding(start = 48.dp, top = 32.dp),
        )
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            ForceLockMark()
            Spacer(Modifier.height(24.dp))
            BasicText(
                text = stringResource(R.string.policy_force_lock_title),
                style = Type.LargeTitle.copy(
                    fontSize = 30.sp,
                    color = Palette.Label,
                    shadow = ForceLockShadow,
                ),
            )
            Spacer(Modifier.height(10.dp))
            BasicText(
                text = "$remainingText · $autoUnlock",
                style = Type.Title.copy(
                    fontSize = 18.sp,
                    color = Palette.Label.copy(alpha = 0.92f),
                    textAlign = TextAlign.Center,
                    shadow = ForceLockShadow,
                ),
            )
        }
    }
}

private val ForceLockShadow = Shadow(Color.Black.copy(alpha = 0.55f), Offset(0f, 2f), 12f)

/**
 * A simple product-drawn padlock on a dark glass disc; no emoji or icon library. The disc is dark
 * on purpose: the default child wallpaper's sky is nearly white, and a white-on-white mark
 * disappeared on it. The soft shadow and lit rim keep the disc separate from bright or busy
 * pictures without covering the wallpaper.
 */
@Composable
private fun ForceLockMark() {
    Box(
        Modifier
            .size(104.dp)
            .shadow(20.dp, CircleShape, clip = false)
            .clip(CircleShape)
            .background(
                Brush.verticalGradient(
                    listOf(Color.Black.copy(alpha = 0.42f), Color.Black.copy(alpha = 0.52f)),
                ),
            )
            .border(1.5.dp, Color.White.copy(alpha = 0.28f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(54.dp)) {
            val w = size.width
            val h = size.height
            val stroke = w * 0.10f
            val color = Color.White.copy(alpha = 0.97f)
            // Body: a rounded plate in the lower half.
            val bodyLeft = w * 0.14f
            val bodyTop = h * 0.46f
            val bodyWidth = w * 0.72f
            val bodyHeight = h * 0.46f
            val corner = bodyWidth * 0.14f
            drawRoundRect(
                color = color,
                topLeft = Offset(bodyLeft, bodyTop),
                size = Size(bodyWidth, bodyHeight),
                cornerRadius = CornerRadius(corner, corner),
                style = Stroke(width = stroke),
            )
            // Shackle: two legs and the upper half circle between them.
            val leftX = w * 0.32f
            val rightX = w * 0.68f
            val legBottom = bodyTop + stroke
            val radius = (rightX - leftX) / 2f
            val centerY = h * 0.30f
            val path = Path().apply {
                moveTo(leftX, legBottom)
                lineTo(leftX, centerY)
                arcTo(
                    rect = Rect(
                        left = leftX,
                        top = centerY - radius,
                        right = rightX,
                        bottom = centerY + radius,
                    ),
                    startAngleDegrees = 180f,
                    sweepAngleDegrees = 180f,
                    forceMoveTo = false,
                )
                lineTo(rightX, legBottom)
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            // Keyhole.
            val keyX = w / 2f
            val keyY = bodyTop + bodyHeight * 0.42f
            drawCircle(color = color, radius = w * 0.06f, center = Offset(keyX, keyY))
            drawLine(
                color = color,
                start = Offset(keyX, keyY + w * 0.055f),
                end = Offset(keyX, keyY + w * 0.17f),
                strokeWidth = stroke * 0.9f,
                cap = StrokeCap.Round,
            )
        }
    }
}