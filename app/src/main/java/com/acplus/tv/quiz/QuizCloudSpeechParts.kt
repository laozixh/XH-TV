package com.acplus.tv.quiz

import com.planyourtv.quiz.*
import com.planyourtv.policy.quiz.QuizItem
import com.planyourtv.quiz.QuizTtsCache

/**
 * Maps the parent's speech choices to QB's per-part TTS contract.
 *
 * The server resolves the text from its own attempt set; [QuizTtsCache.Part.cacheText]
 * is only the local source used to key the downloaded MP3. Keeping these two
 * separate means the TV never uploads arbitrary text and can replay a cached
 * clip offline without asking QB for the URL again.
 */
internal object QuizCloudSpeechParts {

    fun question(
        item: QuizItem,
        settings: QuizSpeechSettings,
        manual: Boolean = false,
    ): List<QuizTtsCache.Part> {
        if (!(if (manual) settings.cloudManualActive else settings.cloudActive)) return emptyList()
        if (item.hasListen) {
            // The recording is the question. The Chinese instruction and the
            // options must not be read aloud; QB resolves the hidden clip from
            // its own attempt set.
            return listOf(QuizTtsCache.Part("listen", item.questionId))
        }
        val parts = ArrayList<QuizTtsCache.Part>()
        if (settings.readPrompt) parts += QuizTtsCache.Part("stem", item.prompt)
        if (settings.readOptions) {
            item.options.forEachIndexed { index, option ->
                // QB resolves optionN in published order, while the TV may show a
                // shuffled order. Ask for the published slot that carries the
                // option visible at this display position.
                parts += QuizTtsCache.Part("option${publishedIndex(item, index)}", option)
            }
        }
        return parts
    }

    fun answer(
        item: QuizItem,
        settings: QuizSpeechSettings,
        manual: Boolean = false,
    ): List<QuizTtsCache.Part> {
        if (!(if (manual) settings.cloudManualActive else settings.cloudActive) ||
            !settings.readAnswer
        ) {
            return emptyList()
        }
        val answer = answerSpeech(item) ?: return emptyList()
        val parts = ArrayList<QuizTtsCache.Part>(2)
        // Shuffle happens on this side, so only the client knows the letters on
        // screen. QB reads the answer text from its published snapshot and
        // composes these letters into the same sentence; [Part.letters] joins
        // the cache key so a reshuffle never replays a clip with another letter
        // (2026-12-07: the clip announced A while the screen showed C).
        parts += QuizTtsCache.Part("answerText", answer.text, letters = answer.letters)
        val explanation = item.explanation.trim()
        if (explanation.isNotEmpty()) {
            parts += QuizTtsCache.Part("explanation", explanation)
        }
        return parts
    }

    private data class AnswerSpeech(val text: String, val letters: String?)

    /**
     * Answer text plus the display letters next to the correct options.
     *
     * Both sequences follow published order: the server pairs the letters with
     * its published answer indexes position by position, and QB sorts by
     * published index too. Multiple-choice answers join every correct option
     * with "；". [AnswerSpeech.letters] is null when the item cannot identify
     * the display position of a correct option; QB then speaks the letter-free
     * form, which is still correct, instead of guessing a letter.
     */
    private fun answerSpeech(item: QuizItem): AnswerSpeech? {
        if (item.answerIndices.isNotEmpty()) {
            val correct = item.answerIndices.sortedBy { publishedIndex(item, it) }
            val texts = correct
                .mapNotNull { item.options.getOrNull(it)?.trim() }
                .filter { it.isNotEmpty() }
            if (texts.isEmpty()) return null
            val letters = if (correct.all { it in item.options.indices }) {
                correct.joinToString(",") { ('A' + it).toString() }
            } else {
                null
            }
            return AnswerSpeech(texts.joinToString("；"), letters)
        }
        val index = item.answerIndex
        val text = item.options.getOrNull(index)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val letters = if (index in item.options.indices) ('A' + index).toString() else null
        return AnswerSpeech(text, letters)
    }

    /** Display position -> published position; empty/invalid maps as identity. */
    private fun publishedIndex(item: QuizItem, displayIndex: Int): Int {
        val order = item.optionOrder
        if (order.size != item.options.size) return displayIndex
        if (order.any { it !in item.options.indices }) return displayIndex
        if (order.distinct().size != order.size) return displayIndex
        return order[displayIndex]
    }
}
