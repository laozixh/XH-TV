package com.acplus.tv.ui.policy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.acplus.tv.ProductTraits
import com.acplus.tv.ui.phoneIsTablet
import com.acplus.tv.ui.theme.Palette
import com.acplus.tv.ui.theme.Type
import com.planyourtv.policy.quiz.QuizDictationText

/**
 * Read-aloud word pairing copied from the dictation question: every word owns
 * its phonetic underneath, the words wrap between pairs, and the word/hint
 * sizes follow the window width. This serves both the answering page (the
 * phonetic is the reading hint before recording) and the feedback page.
 *
 * A word without data simply has no hint. The block never falls back to the
 * sentence-level phonetic, never shows "暂无音标", and never moves a reading
 * under an arbitrary word.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReadAloudWordPairs(
    prompt: String,
    phonetic: String,
    wordPhonetics: List<String>,
    modifier: Modifier = Modifier,
    wordColor: Color = Palette.Label,
) {
    val words = remember(prompt) {
        prompt.trim().split(WHITESPACE).filter { it.isNotEmpty() }
    }
    if (words.isEmpty()) return
    val slots = remember(prompt) { QuizDictationText.slots(prompt) }
    val hints = remember(prompt, phonetic, wordPhonetics) {
        QuizDictationText.wordHints(slots, phonetic, wordPhonetics)
    }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        // Phone portrait keeps one pair compact enough to read; a phone in
        // landscape and a pad get progressively larger words and readings.
        // The pair block itself wraps, so all three orientations share one rule.
        // A tablet reuses this exact renderer but may grow a single word or a
        // short phrase past the phone ladder; sentences keep the ladder
        // unchanged (2026-12-10 user rule).
        val isPad = ProductTraits.isPhone && phoneIsTablet()
        val widestWordWidthPerSp = remember(words, measurer, density) {
            if (words.isEmpty()) {
                0f
            } else {
                words.maxOf { word ->
                    measurer.measure(
                        AnnotatedString(word),
                        style = Type.Headline.copy(fontSize = 100.sp),
                        softWrap = false,
                        maxLines = 1,
                    ).size.width / density.density / 100f
                }
            }
        }
        val wordSize = readAloudWordSizeSp(
            wordCount = words.size,
            isPad = isPad,
            maxWidthDp = maxWidth.value,
            widestWordWidthPerSp = widestWordWidthPerSp,
        ).sp
        val hintSize = (wordSize.value * 0.56f).coerceIn(18f, 28f).sp
        val wordStyle = Type.Headline.copy(fontSize = wordSize, color = wordColor)
        val hintStyle = Type.Body.copy(
            fontSize = hintSize,
            color = Palette.Orange,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            words.forEachIndexed { index, word ->
                Column(horizontalAlignment = Alignment.Start) {
                    BasicText(
                        word,
                        style = wordStyle,
                        softWrap = false,
                        maxLines = 1,
                    )
                    val hint = hints.getOrNull(index)?.takeIf { it.isNotBlank() }
                    if (hint != null) {
                        Spacer(Modifier.height(2.dp))
                        BasicText(
                            hint,
                            style = hintStyle,
                            maxLines = 2,
                        )
                    }
                }
            }
        }
    }
}

private val WHITESPACE = Regex("\\s+")

/** A tablet's read-aloud ceilings: a single word may grow past the phone ladder. */
private const val PadWordMaxSp = 120f
private const val PadPhraseMaxSp = 96f
private const val PadMinSp = 24f
private const val PadPhraseWordLimit = 3
private const val PadWidthSafety = 0.96f

/**
 * Read-aloud word size for the current window. Phones keep the exact width
 * ladder this page shipped with. A tablet only enlarges a single word or a
 * short phrase; a sentence (four or more words) stays on the same ladder.
 * The tablet size is the largest that keeps the widest word inside the card,
 * capped per content kind, so a long word shrinks instead of overflowing.
 * The returned value is sp.
 */
internal fun readAloudWordSizeSp(
    wordCount: Int,
    isPad: Boolean,
    maxWidthDp: Float,
    widestWordWidthPerSp: Float,
): Float {
    val base = when {
        maxWidthDp >= 1000f -> 56f
        maxWidthDp >= 760f -> 48f
        maxWidthDp >= 560f -> 40f
        else -> 32f
    }
    if (!isPad || wordCount > PadPhraseWordLimit) return base
    val cap = if (wordCount == 1) PadWordMaxSp else PadPhraseMaxSp
    val fitted = if (maxWidthDp > 0f && widestWordWidthPerSp > 0f) {
        maxWidthDp * PadWidthSafety / widestWordWidthPerSp
    } else {
        cap
    }
    // A pathological long word may need to go below the readable floor; it
    // must still fit rather than spill out of the card.
    return if (fitted >= PadMinSp) minOf(fitted, cap) else fitted
}