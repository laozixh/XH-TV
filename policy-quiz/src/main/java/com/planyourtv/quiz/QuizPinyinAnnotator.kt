package com.planyourtv.quiz

import androidx.annotation.VisibleForTesting
import com.planyourtv.policy.quiz.PinyinSpan
import com.planyourtv.policy.quiz.QuizItem
import com.planyourtv.policy.quiz.isHanCodePoint
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * Writes ruby-pinyin annotations into a question once, before it reaches the
 * local cache. The TV/phone renderer only reads [PinyinSpan]s; it never runs a
 * pinyin engine or touches the network.
 *
 * The lexicon is derived from pinyin-pro's MIT-licensed data and matched by the
 * longest phrase first, so multi-character words keep their context reading
 * (妈妈 mā ma, 种子 zhǒng zi). Single characters fall back to their default
 * reading. The only contextual rules applied on top are the standard 一/不
 * tone changes and the neutral tone in A一A / A不A patterns; phrase readings are
 * trusted as-is.
 */
object QuizPinyinAnnotator {
    private const val LEXICON_RESOURCE = "/com/planyourtv/quiz/pinyin_lexicon.tsv"
    private const val NUMERIC_PREFIX = "十百千万"

    private data class Lexicon(
        val words: Map<String, String>,
        val maxCodePoints: Int,
    )

    private data class Token(
        val index: Int,
        val char: String,
        var pinyin: String,
        /** Multi-character dictionary hit; its context reading wins. */
        val trusted: Boolean,
    )

    private data class Match(
        val codePointCount: Int,
        val utf16Length: Int,
        val syllables: List<String>,
    )

    private val lexicon: Lexicon by lazy { loadLexicon() }

    /**
     * Annotates every text field of [item]. Existing prompt/option annotations
     * are kept (a cached row is already correct); the explanation and listen
     * transcript are recomputed from their current text.
     */
    fun annotate(item: QuizItem): QuizItem {
        val promptPinyin = if (item.promptPinyin.isEmpty()) {
            pinyinFor(item.prompt)
        } else {
            item.promptPinyin
        }
        val optionPinyin = if (item.optionPinyin.size == item.options.size) {
            item.optionPinyin
        } else {
            val annotated = item.options.map { pinyinFor(it) }
            if (annotated.any { it.isNotEmpty() }) annotated else emptyList()
        }
        val explanationPinyin = pinyinFor(item.explanation)
        val listenTextPinyin = pinyinFor(item.listenText)
        if (promptPinyin == item.promptPinyin &&
            optionPinyin == item.optionPinyin &&
            explanationPinyin == item.explanationPinyin &&
            listenTextPinyin == item.listenTextPinyin
        ) {
            return item
        }
        return item.copy(
            promptPinyin = promptPinyin,
            optionPinyin = optionPinyin,
            explanationPinyin = explanationPinyin,
            listenTextPinyin = listenTextPinyin,
        )
    }

    /**
     * Seed-bank rows carry their scope, so only grades that can show pinyin are
     * annotated. Every other row keeps its old, annotation-free JSON.
     */
    fun annotateSeed(item: QuizItem): QuizItem {
        val grade = item.scopeGrade ?: item.grade.trim().toIntOrNull()
        return if (grade != null && grade in 0..2) annotate(item) else item
    }

    @VisibleForTesting
    internal fun pinyinFor(text: String): List<PinyinSpan> {
        if (text.isEmpty()) return emptyList()
        val tokens = ArrayList<Token>(text.length)
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            if (!isHanCodePoint(codePoint)) {
                index += Character.charCount(codePoint)
                continue
            }
            val match = findMatch(text, index)
            if (match == null) {
                index += Character.charCount(codePoint)
                continue
            }
            var offset = index
            for (syllable in match.syllables) {
                val charCodePoint = text.codePointAt(offset)
                val char = text.substring(offset, offset + Character.charCount(charCodePoint))
                tokens += Token(
                    index = offset,
                    char = char,
                    pinyin = syllable,
                    trusted = match.codePointCount > 1,
                )
                offset += Character.charCount(charCodePoint)
            }
            index += match.utf16Length
        }
        applyToneSandhi(tokens)
        return tokens.map { PinyinSpan(index = it.index, pinyin = it.pinyin) }
    }

    private fun findMatch(text: String, start: Int): Match? {
        var end = start
        var codePointCount = 0
        while (end < text.length && codePointCount < lexicon.maxCodePoints) {
            val codePoint = text.codePointAt(end)
            if (!isHanCodePoint(codePoint)) break
            end += Character.charCount(codePoint)
            codePointCount++
        }
        // Longest first: a 4-character word wins over its 2-character prefix.
        for (length in codePointCount downTo 1) {
            val word = substringByCodePoints(text, start, length) ?: continue
            val pinyin = lexicon.words[word] ?: continue
            val syllables = pinyin.split(' ')
            if (syllables.size != length) continue
            return Match(
                codePointCount = length,
                utf16Length = word.length,
                syllables = syllables,
            )
        }
        return null
    }

    private fun substringByCodePoints(text: String, start: Int, count: Int): String? {
        var end = start
        repeat(count) {
            if (end >= text.length) return null
            val codePoint = text.codePointAt(end)
            if (!isHanCodePoint(codePoint)) return null
            end += Character.charCount(codePoint)
        }
        return text.substring(start, end)
    }

    private fun applyToneSandhi(tokens: List<Token>) {
        for (k in tokens.indices) {
            val token = tokens[k]
            if (token.trusted) continue
            val prev = tokens.getOrNull(k - 1)
            val next = tokens.getOrNull(k + 1)
            val adjacentPrev = prev != null &&
                prev.index + prev.char.length == token.index
            val adjacentNext = next != null &&
                next.index == token.index + token.char.length
            if (token.char == "一" && token.pinyin == "yī") {
                // A一A (看一看) and the second 一 of 一X一X (一个一个) are neutral.
                if (adjacentPrev && adjacentNext && prev != null && prev.char == next?.char) {
                    token.pinyin = "yi"
                    continue
                }
                if (adjacentPrev && prev?.char == "第") continue
                if (adjacentPrev && prev != null &&
                    prev.char.length == 1 && prev.char[0] in NUMERIC_PREFIX
                ) {
                    continue
                }
                // A quoted or listed 一 (一（ ）) is cited, not counted.
                if (!adjacentNext || next == null) continue
                when (toneOf(next.pinyin)) {
                    4 -> token.pinyin = "yí"
                    1, 2, 3 -> token.pinyin = "yì"
                }
            } else if (token.char == "不" && token.pinyin == "bù") {
                // A不A (好不好, 一动不动) is neutral.
                if (adjacentPrev && adjacentNext && prev != null && prev.char == next?.char) {
                    token.pinyin = "bu"
                    continue
                }
                if (next != null && toneOf(next.pinyin) == 4) token.pinyin = "bú"
            }
        }
    }

    private fun toneOf(pinyin: String): Int {
        for (index in pinyin.lastIndex downTo 0) {
            when (pinyin[index]) {
                'ā', 'ē', 'ī', 'ō', 'ū', 'ǖ' -> return 1
                'á', 'é', 'í', 'ó', 'ú', 'ǘ' -> return 2
                'ǎ', 'ě', 'ǐ', 'ǒ', 'ǔ', 'ǚ' -> return 3
                'à', 'è', 'ì', 'ò', 'ù', 'ǜ' -> return 4
            }
        }
        return 0
    }

    private fun loadLexicon(): Lexicon {
        val stream = QuizPinyinAnnotator::class.java.getResourceAsStream(LEXICON_RESOURCE)
            ?: throw IllegalStateException("pinyin lexicon is missing: $LEXICON_RESOURCE")
        val words = HashMap<String, String>(32_768)
        var maxCodePoints = 0
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
            var lineNumber = 0
            while (true) {
                val line = reader.readLine() ?: break
                lineNumber++
                if (line.isEmpty() || line.startsWith('#')) continue
                val tab = line.indexOf('\t')
                if (tab <= 0 || tab == line.lastIndex) {
                    throw IllegalStateException("pinyin lexicon line $lineNumber is malformed")
                }
                val word = line.substring(0, tab)
                val pinyin = line.substring(tab + 1)
                val codePoints = word.codePointCount(0, word.length)
                if (pinyin.split(' ').size != codePoints) {
                    throw IllegalStateException("pinyin lexicon line $lineNumber has a syllable mismatch")
                }
                words[word] = pinyin
                if (codePoints > maxCodePoints) maxCodePoints = codePoints
            }
        }
        if (words.isEmpty()) throw IllegalStateException("pinyin lexicon is empty")
        return Lexicon(words = words, maxCodePoints = maxCodePoints)
    }
}