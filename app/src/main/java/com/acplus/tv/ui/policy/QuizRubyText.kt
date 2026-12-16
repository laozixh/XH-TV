package com.acplus.tv.ui.policy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import com.planyourtv.policy.quiz.PinyinSpan
import com.planyourtv.policy.quiz.isHanCodePoint

/**
 * Draws [text] with pinyin above the annotated Han characters.
 *
 * Compose has no ruby layout, so each annotated character becomes a small
 * column (pinyin over the character) inside a [FlowRow]. Plain runs stay as
 * ordinary text tokens, which keeps the lines no taller than before wherever a
 * question has no annotation. When [enabled] is false, [pinyin] is empty, or
 * every span is unusable, the exact pre-pinyin [BasicText] path is kept.
 *
 * The writer owns the annotation and its UTF-16 indexes; this renderer never
 * computes pinyin and never invents a placeholder for a missing one.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuizRubyText(
    text: String,
    pinyin: List<PinyinSpan>,
    style: TextStyle,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val lines = remember(text, pinyin, enabled) {
        if (!enabled || pinyin.isEmpty() || text.isEmpty()) {
            emptyList()
        } else {
            buildRubyLines(text, pinyin)
        }
    }
    if (lines.isEmpty() || lines.all { line -> line.tokens.none { it.pinyin != null } }) {
        BasicText(text, style = style, modifier = modifier)
        return
    }
    Column(modifier = modifier) {
        lines.forEach { line ->
            if (line.tokens.isEmpty()) {
                // Keep an explicit blank line's height.
                BasicText(" ", style = style)
            } else {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    itemVerticalAlignment = Alignment.Bottom,
                ) {
                    line.tokens.forEach { token ->
                        val ruby = token.pinyin
                        if (ruby == null) {
                            BasicText(
                                token.text,
                                style = style,
                                softWrap = false,
                                maxLines = 1,
                            )
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                BasicText(
                                    ruby,
                                    style = rubyStyle(style),
                                    softWrap = false,
                                    maxLines = 1,
                                )
                                BasicText(
                                    token.text,
                                    style = style,
                                    softWrap = false,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class RubyToken(val text: String, val pinyin: String?)
private data class RubyLine(val tokens: List<RubyToken>)

/**
 * Splits [text] into visual lines and wrap tokens. A UTF-16 index from a
 * [PinyinSpan] always starts a ruby token; everything else is grouped into
 * Latin/digit words (so they never wrap mid-word) or single characters (so CJK
 * text and punctuation keep their usual break opportunities).
 */
private fun buildRubyLines(text: String, pinyin: List<PinyinSpan>): List<RubyLine> {
    val annotations = HashMap<Int, String>(pinyin.size)
    pinyin.forEach { span ->
        if (span.index in text.indices && span.pinyin.isNotEmpty() &&
            !Character.isLowSurrogate(text[span.index])
        ) {
            val codePoint = text.codePointAt(span.index)
            if (isHanCodePoint(codePoint)) {
                annotations[span.index] = span.pinyin
            }
        }
    }
    if (annotations.isEmpty()) return emptyList()
    val lines = ArrayList<RubyLine>()
    var lineStart = 0
    while (true) {
        val newline = text.indexOf('\n', lineStart)
        val lineEnd = if (newline < 0) text.length else newline
        val contentEnd = if (lineEnd > lineStart && text[lineEnd - 1] == '\r') {
            lineEnd - 1
        } else {
            lineEnd
        }
        lines += RubyLine(tokenize(text, lineStart, contentEnd, annotations))
        if (newline < 0) break
        lineStart = newline + 1
    }
    return lines
}

private fun tokenize(
    text: String,
    start: Int,
    end: Int,
    annotations: Map<Int, String>,
): List<RubyToken> {
    val tokens = ArrayList<RubyToken>()
    var plainStart = -1
    fun flushPlain(plainEnd: Int) {
        if (plainStart < 0) return
        appendPlain(text, plainStart, plainEnd, tokens)
        plainStart = -1
    }

    var index = start
    while (index < end) {
        val codePoint = text.codePointAt(index)
        val count = Character.charCount(codePoint)
        val ruby = annotations[index]
        if (ruby != null) {
            flushPlain(index)
            tokens += RubyToken(text.substring(index, index + count), ruby)
        } else if (plainStart < 0) {
            plainStart = index
        }
        index += count
    }
    flushPlain(end)
    return tokens
}

private fun appendPlain(
    text: String,
    start: Int,
    end: Int,
    tokens: MutableList<RubyToken>,
) {
    var index = start
    while (index < end) {
        val codePoint = text.codePointAt(index)
        val count = Character.charCount(codePoint)
        if (isWordCodePoint(codePoint)) {
            var wordEnd = index + count
            while (wordEnd < end) {
                val next = text.codePointAt(wordEnd)
                if (!isWordCodePoint(next)) break
                wordEnd += Character.charCount(next)
            }
            tokens += RubyToken(text.substring(index, wordEnd), null)
            index = wordEnd
        } else {
            tokens += RubyToken(text.substring(index, index + count), null)
            index += count
        }
    }
}

/** Latin/digit word characters; Han is deliberately excluded so it can wrap. */
private fun isWordCodePoint(codePoint: Int): Boolean {
    if (isHanCodePoint(codePoint)) return false
    if (Character.isLetterOrDigit(codePoint)) return true
    return codePoint == '\''.code || codePoint == '’'.code
}

private fun rubyStyle(base: TextStyle): TextStyle {
    val size = if (base.fontSize.isSpecified) {
        (base.fontSize.value * 0.58f).coerceAtLeast(8f).sp
    } else {
        9.sp
    }
    return base.copy(
        fontSize = size,
        lineHeight = TextUnit.Unspecified,
        letterSpacing = 0.sp,
        fontWeight = FontWeight.W500,
        color = if (base.color.isSpecified) base.color.copy(alpha = 0.72f) else Color.Unspecified,
    )
}