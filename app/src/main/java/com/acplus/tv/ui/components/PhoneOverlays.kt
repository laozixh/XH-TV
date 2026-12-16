package com.acplus.tv.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.acplus.tv.ui.PhoneLayout
import com.acplus.tv.ui.phoneWindowSize

/**
 * PHONE-SEAM: the one card every centered phone modal wears.
 *
 * The TV authors these surfaces as fixed 900x500dp canvases with Back (or a chevron row) as the
 * only exit. On a touch screen the card takes the window width inside [PhoneLayout.overlayMargin],
 * stops growing past [PhoneLayout.overlayMaxHeightFraction] of the window and scrolls its body.
 * The caller draws the dimmed scrim behind the card and makes a tap on it run the same
 * [onDismiss]; there is no close button on the card itself.
 *
 * Only the frame lives here: the content comes from the same composables the TV sheet uses, so a
 * later TV change shows up on the phone without a phone edit.
 */
@Composable
fun PhoneModalCard(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    scrollable: Boolean = true,
    maxWidth: Dp = PhoneLayout.dialogMaxWidth,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit,
) {
    val (_, height) = phoneWindowSize()
    Box(modifier.padding(horizontal = PhoneLayout.overlayMargin)) {
        Column(
            Modifier
                .widthIn(max = maxWidth)
                .fillMaxWidth()
                .heightIn(max = height * PhoneLayout.overlayMaxHeightFraction)
                .consumeTaps()
                .liquidGlass(24.dp)
                .padding(
                    start = 20.dp,
                    end = 20.dp,
                    top = 22.dp,
                    bottom = 22.dp,
                )
                .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            verticalArrangement = verticalArrangement,
            content = content,
        )
    }
}