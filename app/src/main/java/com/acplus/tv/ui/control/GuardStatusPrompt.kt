package com.acplus.tv.ui.control

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.acplus.tv.ProductTraits
import com.acplus.tv.R
import com.acplus.tv.ui.PhoneLayout
import com.acplus.tv.ui.phoneWindowSize
import com.acplus.tv.ui.components.liquidGlass
import com.acplus.tv.ui.policy.LockButton
import com.acplus.tv.ui.theme.Glyph
import com.acplus.tv.ui.theme.GlyphIcon
import com.acplus.tv.ui.theme.Palette
import com.acplus.tv.ui.theme.Type

/**
 * The one notice a fresh installation gets when Home Guard is not ready. It points to the
 * permanent status row instead of sending the viewer straight into a system settings page.
 */
@Composable
fun GuardStatusPrompt(onOpenStatus: () -> Unit, onDismiss: () -> Unit) {
    val openFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { openFocus.requestFocus() }
    }
    // PHONE-SEAM: the same card-and-pill rule as ExitTimerDialog. The two answers share
    // one width on every window, so the first-install guard notice matches the other TV
    // dialogs instead of pairing a 150dp chip with a 250dp bar.
    val phone = ProductTraits.isPhone
    val (windowWidth, _) = phoneWindowSize()
    val cardWidth = if (phone) {
        minOf(PhoneLayout.dialogMaxWidth, windowWidth - PhoneLayout.overlayMargin * 2)
    } else {
        null
    }
    val actionWidth = if (cardWidth != null) ((cardWidth - 60.dp) - 12.dp) / 2 else 0.dp
    val actionFont = when {
        actionWidth >= 200.dp -> 17.sp
        actionWidth >= 110.dp -> 16.sp
        else -> 15.sp
    }
    Dialog(onDismissRequest = onDismiss) {
        Box {
            Column(
                modifier = Modifier
                    .then(
                        if (cardWidth != null) {
                            Modifier.width(cardWidth)
                        } else {
                            Modifier.widthIn(max = 560.dp)
                        },
                    )
                    .liquidGlass(24.dp)
                    .padding(horizontal = 30.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlyphIcon(Glyph.Shield, Palette.Orange, 26.dp)
                    BasicText(
                        stringResource(R.string.cc_status_prompt_title),
                        style = Type.Title,
                    )
                }
                Spacer(Modifier.height(12.dp))
                BasicText(
                    stringResource(R.string.cc_status_prompt_body),
                    style = Type.Body.copy(color = Palette.SecondaryLabel),
                )
                Spacer(Modifier.height(20.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // PHONE-SEAM: both answers share one width; TV uses the same 200dp
                    // bar as the other dialogs' actions.
                    LockButton(
                        label = stringResource(R.string.cc_status_prompt_later),
                        onClick = onDismiss,
                        width = if (phone) actionWidth else 200.dp,
                        height = 48.dp,
                        labelStyle = if (phone) {
                            Type.Headline.copy(fontSize = actionFont)
                        } else {
                            Type.Headline
                        },
                        compactPill = false,
                    )
                    LockButton(
                        label = stringResource(R.string.cc_status_prompt_open),
                        onClick = onOpenStatus,
                        width = if (phone) actionWidth else 200.dp,
                        focusRequester = openFocus,
                        primary = true,
                        height = 48.dp,
                        labelStyle = if (phone) {
                            Type.Headline.copy(fontSize = actionFont)
                        } else {
                            Type.Headline
                        },
                        compactPill = false,
                    )
                }
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}
