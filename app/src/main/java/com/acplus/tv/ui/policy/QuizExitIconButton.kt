package com.acplus.tv.ui.policy

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.acplus.tv.R
import com.acplus.tv.ui.components.Pressable
import com.acplus.tv.ui.theme.Glyph
import com.acplus.tv.ui.theme.GlyphIcon
import com.acplus.tv.ui.theme.Palette

/**
 * The quiz's single exit control: a slim back pill at the page's top-left,
 * in front of the challenge kicker line. It replaced the bottom-row
 * Exit pill so the only control in the action corner is Confirm answer, which
 * keeps a tap meant for Confirm from landing on Exit and gives phone portrait,
 * phone landscape and TV the same layout. The pill is one line tall so it
 * reads as part of the kicker row instead of a separate block; the pressable
 * area is wider and a little taller than the pill so the phone touch target
 * stays comfortable. The glyph is the app's usual back affordance and carries
 * the exit label for TalkBack.
 */
@Composable
internal fun QuizExitIconButton(
    onClick: () -> Unit,
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null,
    onKey: ((KeyEvent) -> Boolean)? = null,
) {
    val label = stringResource(R.string.policy_quiz_exit)
    Pressable(
        onClick = onClick,
        modifier = Modifier.size(width = 56.dp, height = 28.dp),
        enabled = enabled,
        focusRequester = focusRequester,
        onKey = onKey,
        label = label,
    ) { state ->
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 44.dp, height = 20.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(
                        when {
                            !enabled -> Palette.Fill.copy(alpha = 0.55f)
                            state.focused -> Palette.Focus
                            else -> Palette.Fill
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                GlyphIcon(
                    glyph = Glyph.ChevronLeft,
                    color = when {
                        !enabled -> Palette.SecondaryLabel
                        state.focused -> Palette.OnFocus
                        else -> Palette.Label
                    },
                    size = 13.dp,
                )
            }
        }
    }
}