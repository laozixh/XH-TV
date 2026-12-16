package com.acplus.tv.ui.policy

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit

/**
 * Draws [text] on a single line, as large as the measured width of this node
 * allows between [minFontSize] and [maxFontSize].
 *
 * The TV canvas already normalizes every panel to 960x540dp, and the measured
 * width carries that density plus the system font scale. This second layer is
 * what makes a 4:3 or 21:9 TV and an unusual font scale still get a fitting
 * line instead of a hardcoded size. English dictation answers are short words
 * and phrases, so one line can be much larger than the surrounding UI; a long
 * phrase simply ends up smaller. The text never wraps.
 */
@Composable
internal fun QuizFitText(
    text: String,
    style: TextStyle,
    maxFontSize: TextUnit,
    minFontSize: TextUnit,
    modifier: Modifier = Modifier,
    textAlign: TextAlign? = null,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier = modifier) {
        val widthPx = constraints.maxWidth
        val fontSize = remember(
            text,
            style,
            maxFontSize,
            minFontSize,
            widthPx,
            constraints.hasBoundedWidth,
            density,
            measurer,
        ) {
            if (!constraints.hasBoundedWidth || widthPx <= 0) {
                maxFontSize
            } else {
                // Glyph advances scale linearly with the font size, so one
                // measurement at the ceiling is enough to solve the fit.
                val measured = measurer.measure(
                    AnnotatedString(text),
                    style = style.copy(fontSize = maxFontSize),
                    softWrap = false,
                    maxLines = 1,
                ).size.width
                val fit = if (measured <= 0) {
                    maxFontSize
                } else {
                    maxFontSize * (widthPx * FitSafety / measured)
                }
                // TextUnit is not a Comparable<T> for the stdlib coerceIn, so
                // clamp with its own comparison operators.
                when {
                    fit < minFontSize -> minFontSize
                    fit > maxFontSize -> maxFontSize
                    else -> fit
                }
            }
        }
        BasicText(
            text,
            style = style.copy(
                fontSize = fontSize,
                textAlign = textAlign ?: style.textAlign,
            ),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

/** Leaves a hair of room for font hinting drift at the computed size. */
private const val FitSafety = 0.98f