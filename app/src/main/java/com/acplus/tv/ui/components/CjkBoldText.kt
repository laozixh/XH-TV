package com.acplus.tv.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Bold Chinese for the TVs this app runs on. Their firmware ships only
 * NotoSansCJK-Regular — no bold face — and the CJK fallback ignores
 * FontWeight, so `fontWeight = Bold` renders exactly like the regular text.
 * Drawing the same line twice, the fill and then a thin outline in the same
 * color, thickens every glyph the way the platform's faux bold does, for any
 * fallback font, with no bundled CJK font (the phone build has a 12 MiB cap).
 *
 * Only [Stroke] differs between the two passes, so measurement, wrapping and
 * alignment are identical; half of [strokeWidth] lands outside the glyph.
 */
@Composable
fun CjkBoldText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    strokeWidth: Dp = 1.dp,
) {
    val strokePx = with(LocalDensity.current) { strokeWidth.toPx() }
    Box(modifier) {
        BasicText(
            text = text,
            style = style,
            maxLines = maxLines,
            modifier = Modifier.fillMaxWidth(),
        )
        BasicText(
            text = text,
            style = style.copy(drawStyle = Stroke(width = strokePx)),
            maxLines = maxLines,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}