package com.acplus.tv.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.acplus.tv.R
import com.acplus.tv.ui.theme.Palette

/**
 * PHONE-SEAM: the one visible close anchor every phone overlay shares. The TV UI has no such
 * button — its remote's Back key is the exit, and a drawn target would only be dead weight on
 * a 960dp canvas. On a touch screen a dimmed scrim is not an obvious exit, so each surface
 * overlays this button and must run the exact same path as a tap on that scrim (or the surface's
 * own Back handling), which keeps the two exits indistinguishable.
 *
 * Drawn X rather than a glyph: the shared Glyph set serves the TV and has no close symbol. The
 * 40dp circle is the touch target; the dimmed look follows [enabled] the same way a scrim ignores
 * taps while a surface is not dismissible.
 */
@Composable
fun PhoneCloseButton(
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.policy_parent_close)
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = if (enabled) 0.14f else 0.06f))
            .clickable(enabled = enabled, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(15.dp)) {
            val stroke = 1.8.dp.toPx()
            val color = if (enabled) Palette.SecondaryLabel else Palette.SecondaryLabel.copy(alpha = 0.4f)
            drawLine(color, Offset(0f, 0f), Offset(size.width, size.height), stroke, StrokeCap.Round)
            drawLine(color, Offset(0f, size.height), Offset(size.width, 0f), stroke, StrokeCap.Round)
        }
    }
}