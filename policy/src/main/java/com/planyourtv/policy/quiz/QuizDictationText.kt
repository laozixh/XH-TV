package com.planyourtv.policy.quiz

/**
 * The single spelling-normalization rule for dictation.
 *
 * The prompt is also the answer, so the codec, the submission validator and
 * the answer page must all agree on what "the same spelling" means. Only
 * letters count: spaces, apostrophes, hyphens, periods, commas, exclamation
 * marks and question marks are fixed decoration rendered by the page, and
 * capitalization never changes correctness. Symbols are never dictated or
 * typed (2026-12-09 user rule).
 */
object QuizDictationText {
    /** Technical guard for one answer; seeded prompts are far below this. */
    const val MAX_INPUT_LETTERS = 120

    /**
     * A dictation prompt must be a short English spelling with only letters
     * plus the punctuation that the answer page renders as fixed slots
     * (apostrophe, hyphen, period, comma, exclamation and question marks).
     */
    fun isValidPrompt(text: String): Boolean {
        if (text.isBlank() || text.length > QUIZ_MAX_PROMPT_CHARS) return false
        if (text.any { !isAllowedPromptChar(it) }) return false
        return answerLetters(text).length in 1..MAX_INPUT_LETTERS
    }

    /** Normalized submissions are lowercase ASCII letters only. */
    fun isValidInput(text: String): Boolean =
        text.length <= MAX_INPUT_LETTERS && text.all { it in 'a'..'z' }

    fun answerLetters(text: String): String = buildString {
        for (ch in text) {
            if (ch in 'A'..'Z' || ch in 'a'..'z') append(ch.lowercaseChar())
        }
    }

    fun normalizeInput(text: String): String = answerLetters(text)

    /**
     * The keys the page keyboard highlights for the next [count] letters.
     *
     * The window starts at the caret, not at the first blank slot: typing
     * writes at the caret, and correcting a middle letter follows the caret.
     * Repeated letters own one key, so a tail with fewer distinct letters than
     * [count] lights fewer keys. The caret after the last slot (or [count] <=
     * 0) has nothing to hint. Only a-z exist here, so the result is a set of
     * lowercase keys.
     */
    fun hintLetters(prompt: String, cursor: Int, count: Int): Set<Char> {
        if (count <= 0) return emptySet()
        val answer = answerLetters(prompt)
        if (answer.isEmpty()) return emptySet()
        val start = cursor.coerceIn(0, answer.length)
        if (start >= answer.length) return emptySet()
        return answer.substring(start).asSequence().distinct().take(count).toSet()
    }

    fun isMatch(prompt: String, input: String): Boolean {
        val answer = answerLetters(prompt)
        return answer.isNotEmpty() && answer == normalizeInput(input)
    }

    /**
     * Splits the prompt into words of input slots and fixed punctuation. Letter
     * indexes follow the normalized answer so the page can place typed letters
     * without re-deriving the punctuation rules.
     */
    fun slots(prompt: String): List<DictationWord> {
        val words = ArrayList<DictationWord>()
        var letterIndex = 0
        for (word in prompt.trim().split(WHITESPACE)) {
            if (word.isEmpty()) continue
            val tokens = ArrayList<DictationToken>(word.length)
            for (ch in word) {
                if (ch in 'A'..'Z' || ch in 'a'..'z') {
                    tokens += DictationToken.Letter(
                        index = letterIndex++,
                        uppercase = ch in 'A'..'Z',
                    )
                } else {
                    tokens += DictationToken.Fixed(ch.toString())
                }
            }
            words += DictationWord(tokens)
        }
        return words
    }

    /**
     * Number of words that own letter slots — the unit of QB's `wordLengths`
     * and `wordPhonetics`, whose split ignores whitespace tokens without
     * letters. [slots] keeps punctuation-only tokens so their decoration stays
     * in place, so per-word hints must count with this rule instead of
     * `slots(prompt).size`.
     */
    fun letterWordCount(prompt: String): Int = slots(prompt).count { word ->
        word.tokens.any { it is DictationToken.Letter }
    }

    /**
     * Per-word phonetic hints aligned 1:1 with [words] (`slots` output); null
     * means that word has no data and shows nothing. [wordPhonetics] is 1:1
     * with letter-bearing words, so punctuation-only words get null. A
     * single-word prompt without per-word data falls back to its phrase-level
     * [phonetic] — the local bank stores that shape; a multi-word prompt
     * without per-word data stays blank instead of reusing the phrase-level
     * phonetic under one arbitrary word.
     */
    fun wordHints(
        words: List<DictationWord>,
        phonetic: String,
        wordPhonetics: List<String>,
    ): List<String?> {
        if (wordPhonetics.isNotEmpty()) {
            var index = 0
            return words.map { word ->
                if (word.tokens.any { it is DictationToken.Letter }) {
                    wordPhonetics.getOrNull(index++)
                } else {
                    null
                }
            }
        }
        if (words.count { word -> word.tokens.any { it is DictationToken.Letter } } != 1 ||
            phonetic.isBlank()
        ) {
            return words.map { null }
        }
        var used = false
        return words.map { word ->
            if (!used && word.tokens.any { it is DictationToken.Letter }) {
                used = true
                phonetic
            } else {
                null
            }
        }
    }

    /**
     * Renders a typed answer with the prompt's fixed punctuation and word
     * spaces. The runtime stores the typed letters as one run because that is
     * what grading compares; the review page must not show that glued string.
     * Letters are taken in typed order and fixed punctuation stays in place;
     * slots the child never filled stay empty.
     */
    fun formatTypedAnswer(prompt: String, typed: String): String {
        var index = 0
        val words = slots(prompt).map { word ->
            buildString {
                word.tokens.forEach { token ->
                    when (token) {
                        is DictationToken.Letter -> {
                            if (index < typed.length) append(typed[index])
                            index++
                        }
                        is DictationToken.Fixed -> append(token.text)
                    }
                }
            }
        }
        // A word the child never reached stays out instead of leaving a gap
        // between spaces; its fixed punctuation (if any) still shows.
        return words.filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun isAllowedPromptChar(ch: Char): Boolean =
        ch in 'A'..'Z' || ch in 'a'..'z' || ch == ' ' || ch == '\'' || ch == '-' ||
            ch == '.' || ch == ',' || ch == '!' || ch == '?'

    private val WHITESPACE = Regex("\\s+")
}

data class DictationWord(val tokens: List<DictationToken>)

sealed interface DictationToken {
    /**
     * One editable slot; [index] is the position in the normalized answer. [uppercase]
     * follows the prompt's own spelling ("Ms", a sentence start) so the page can show
     * the letter's real case without making the child type a case-sensitive answer.
     */
    data class Letter(val index: Int, val uppercase: Boolean = false) : DictationToken

    /** Punctuation rendered in place and never typed by the child. */
    data class Fixed(val text: String) : DictationToken
}
