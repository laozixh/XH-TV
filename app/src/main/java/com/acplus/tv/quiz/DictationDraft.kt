package com.acplus.tv.quiz

import com.planyourtv.policy.quiz.DictationToken
import com.planyourtv.policy.quiz.DictationWord
import com.planyourtv.policy.quiz.QuizDictationText

/**
 * The typed state of one dictation answer. Every letter of the normalized
 * answer owns a slot; the punctuation between letters is fixed decoration the
 * page renders in place and the child never types. Slots are indexed in answer
 * order, so the page can render them by word without re-deriving the spelling
 * rules.
 *
 * The draft is immutable: every edit returns a new instance (or this instance
 * when the edit changes nothing), which keeps the Compose page free of manual
 * change counters. Correctness comes only from [answer] through
 * [QuizDictationText.isMatch]; the draft itself never judges.
 */
class DictationDraft private constructor(
    val words: List<DictationWord>,
    private val letters: Array<Char?>,
    val cursor: Int,
) {
    constructor(prompt: String) : this(
        words = QuizDictationText.slots(prompt),
        letters = arrayOfNulls(QuizDictationText.answerLetters(prompt).length),
        cursor = 0,
    )

    val letterCount: Int get() = letters.size

    /** The typed letter at [index], or null while that slot is still blank. */
    fun letterAt(index: Int): Char? = letters.getOrNull(index)

    /**
     * The zero-based position of answer slot [slot] inside its own word. The key sound uses
     * this for the pentatonic pitch, so every word starts on the root note again instead of
     * climbing across the whole phrase. Returns 0 for a slot the draft does not draw.
     */
    fun letterIndexInWord(slot: Int): Int {
        for (word in words) {
            var index = 0
            for (token in word.tokens) {
                if (token is DictationToken.Letter) {
                    if (token.index == slot) return index
                    index++
                }
            }
        }
        return 0
    }

    /** Letters in answer order with blank slots removed; submit this text. */
    fun answer(): String = buildString {
        letters.forEach { if (it != null) append(it) }
    }

    fun hasInput(): Boolean = letters.any { it != null }

    fun isComplete(): Boolean = letters.isNotEmpty() && letters.all { it != null }

    /**
     * Writes one letter at the cursor. Spelling is case-insensitive, so an
     * uppercase key is stored as its lowercase letter and shown that way;
     * digits and punctuation are refused instead of being dropped silently,
     * because the runtime accepts only a-z and a dropped character would
     * shift every later slot.
     */
    fun typeLetter(ch: Char): DictationDraft {
        val normalized = if (ch in 'A'..'Z') ch.lowercaseChar() else ch
        if (normalized !in 'a'..'z' || cursor >= letterCount) return this
        val next = letters.copyOf()
        next[cursor] = normalized
        return DictationDraft(words, next, cursor + 1)
    }

    /**
     * Moves the caret by [delta] letter slots and clamps it to the slots the
     * page draws. After the last letter the caret sits past the final slot
     * ([letterCount]); only a leftward move brings it back onto a visible
     * letter, so a right press at the end never jumps backwards.
     */
    fun moveCursor(delta: Int): DictationDraft {
        if (letterCount == 0) return this
        val last = letterCount - 1
        if (cursor > last) {
            return if (delta < 0) DictationDraft(words, letters.copyOf(), last) else this
        }
        val target = (cursor + delta).coerceIn(0, last)
        return if (target == cursor) this else DictationDraft(words, letters.copyOf(), target)
    }

    /**
     * Parks the caret on [index], for touch screens that tap a slot instead of
     * stepping with the remote. Typing then overwrites that slot and advances,
     * exactly like typing at the end.
     */
    fun setCursor(index: Int): DictationDraft {
        if (letterCount == 0) return this
        val target = index.coerceIn(0, letterCount - 1)
        return if (target == cursor) this else DictationDraft(words, letters.copyOf(), target)
    }

    /**
     * Removes the nearest typed letter at or before the cursor and parks the
     * cursor on its slot. Slots skipped with [jumpToNextWord] are blank, so a
     * plain cursor-1 would land on nothing and leave the visible last letter
     * undeletable.
     */
    fun backspace(): DictationDraft {
        var index = cursor - 1
        while (index >= 0 && letters[index] == null) index--
        if (index < 0) return this
        val next = letters.copyOf()
        next[index] = null
        return DictationDraft(words, next, index)
    }

    /**
     * The phone keyboard's space key on a multi-word prompt: move to the next
     * word's first slot without typing anything. A single-word prompt, the
     * last word, and a cursor already sitting on the next word's first slot
     * all keep the draft unchanged.
     */
    fun jumpToNextWord(): DictationDraft {
        val starts = words.mapNotNull { word ->
            word.tokens.firstNotNullOfOrNull { (it as? DictationToken.Letter)?.index }
        }
        if (starts.size < 2) return this
        val current = starts.indexOfLast { it <= cursor }
        if (current < 0 || current >= starts.lastIndex) return this
        val target = starts[current + 1]
        if (target <= cursor) return this
        return DictationDraft(words, letters.copyOf(), target)
    }

    fun clear(): DictationDraft =
        if (!hasInput()) this else DictationDraft(words, arrayOfNulls(letterCount), 0)
}
