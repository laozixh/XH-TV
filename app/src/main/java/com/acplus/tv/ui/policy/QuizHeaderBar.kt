package com.acplus.tv.ui.policy

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.acplus.tv.ProductTraits
import com.acplus.tv.R
import com.acplus.tv.ui.phoneIsWide
import com.acplus.tv.ui.theme.Palette
import com.acplus.tv.ui.theme.Type

/**
 * The header shared by every quiz page: exit, challenge kicker, question
 * counter, countdown and scoring hint.
 *
 * A portrait phone is narrower than the side-by-side header needs; beside the
 * long countdown/hint column the kicker line collapsed into a vertical stack
 * of single characters. Portrait therefore splits the header into two rows —
 * exit + kicker + countdown first, question counter + hint second — which
 * keeps every line readable while exit stays in the page's top-left corner.
 * TV, tablets and landscape phones have the width for one row and keep the
 * side-by-side arrangement.
 */
@Composable
internal fun QuizHeaderBar(
    questionNumber: Int,
    total: Int,
    remaining: Long,
    hint: String,
    exitEnabled: Boolean,
    onExit: () -> Unit,
    exitFocusRequester: FocusRequester? = null,
    exitOnKey: ((KeyEvent) -> Boolean)? = null,
) {
    val timeColor = when {
        remaining <= 5 -> Palette.Red
        remaining <= 10 -> Palette.Orange
        else -> Palette.Label
    }
    val timeStyle = Type.Title.copy(color = timeColor)
    val hintStyle = Type.Caption.copy(
        color = Palette.SecondaryLabel,
        textAlign = TextAlign.End,
    )
    if (ProductTraits.isPhone && !phoneIsWide()) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QuizExitIconButton(
                    onClick = onExit,
                    enabled = exitEnabled,
                    focusRequester = exitFocusRequester,
                    onKey = exitOnKey,
                )
                Spacer(Modifier.width(10.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_challenge_kicker),
                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_time_left, remaining),
                    style = timeStyle,
                )
            }
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    stringResource(R.string.policy_quiz_progress, questionNumber, total),
                    style = Type.Headline,
                )
                Spacer(Modifier.width(10.dp))
                BasicText(
                    hint,
                    style = hintStyle,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    QuizExitIconButton(
                        onClick = onExit,
                        enabled = exitEnabled,
                        focusRequester = exitFocusRequester,
                        onKey = exitOnKey,
                    )
                    Spacer(Modifier.width(10.dp))
                    BasicText(
                        stringResource(R.string.policy_quiz_challenge_kicker),
                        style = Type.Caption.copy(color = Palette.SecondaryLabel),
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(2.dp))
                BasicText(
                    stringResource(R.string.policy_quiz_progress, questionNumber, total),
                    style = Type.Headline,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                BasicText(
                    stringResource(R.string.policy_quiz_time_left, remaining),
                    style = timeStyle,
                )
                BasicText(
                    hint,
                    style = hintStyle,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}