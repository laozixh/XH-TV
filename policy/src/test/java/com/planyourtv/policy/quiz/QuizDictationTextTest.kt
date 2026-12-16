package com.planyourtv.policy.quiz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuizDictationTextTest {
    @Test
    fun normalizationKeepsLettersOnlyAndIgnoresCase() {
        assertEquals("tshirt", QuizDictationText.answerLetters("T-shirt"))
        assertEquals("dont", QuizDictationText.answerLetters("don't"))
        assertEquals("icecream", QuizDictationText.normalizeInput("ICE-CREAM"))
        assertTrue(QuizDictationText.isMatch("T-shirt", "tshirt"))
        assertTrue(QuizDictationText.isMatch("don't", "DONT"))
        assertFalse(QuizDictationText.isMatch("T-shirt", "tshrit"))
        assertFalse(QuizDictationText.isMatch("apple", ""))
    }

    @Test
    fun promptAcceptsSeededPunctuationAndRejectsForeignText() {
        assertTrue(QuizDictationText.isValidPrompt("T-shirt"))
        assertTrue(QuizDictationText.isValidPrompt("a.m."))
        assertTrue(QuizDictationText.isValidPrompt("Hong Kong-Zhuhai-Macao Bridge"))
        assertTrue(QuizDictationText.isValidPrompt("don't"))
        assertTrue(QuizDictationText.isValidPrompt("What's your mother's job?"))
        assertTrue(QuizDictationText.isValidPrompt("Hello! Mark speaking."))
        assertTrue(QuizDictationText.isValidPrompt("Whose sweater is this, Mum?"))
        assertFalse(QuizDictationText.isValidPrompt(""))
        assertFalse(QuizDictationText.isValidPrompt("苹果"))
        assertFalse(QuizDictationText.isValidPrompt("apple1"))
        assertFalse(QuizDictationText.isValidPrompt("apple#"))
        assertFalse(QuizDictationText.isValidPrompt("  "))
    }

    @Test
    fun slotsKeepSentencePunctuationFixed() {
        val words = QuizDictationText.slots("Hi, Mark! How are you?")
        assertEquals(5, words.size)
        assertEquals(
            listOf(
                DictationToken.Letter(0),
                DictationToken.Letter(1),
                DictationToken.Fixed(","),
            ),
            words[0].tokens,
        )
        assertEquals(
            listOf(
                DictationToken.Letter(2),
                DictationToken.Letter(3),
                DictationToken.Letter(4),
                DictationToken.Letter(5),
                DictationToken.Fixed("!"),
            ),
            words[1].tokens,
        )
        assertEquals(DictationToken.Fixed("?"), words[4].tokens.last())
    }

    @Test
    fun slotsGroupByWordAndKeepPunctuationFixed() {
        val words = QuizDictationText.slots("T-shirt don't")
        assertEquals(2, words.size)
        assertEquals(
            listOf(
                DictationToken.Letter(0),
                DictationToken.Fixed("-"),
                DictationToken.Letter(1),
                DictationToken.Letter(2),
                DictationToken.Letter(3),
                DictationToken.Letter(4),
                DictationToken.Letter(5),
            ),
            words[0].tokens,
        )
        assertEquals(
            listOf(
                DictationToken.Letter(6),
                DictationToken.Letter(7),
                DictationToken.Letter(8),
                DictationToken.Fixed("'"),
                DictationToken.Letter(9),
            ),
            words[1].tokens,
        )
    }

    @Test
    fun letterWordCountIgnoresPunctuationOnlyTokens() {
        assertEquals(1, QuizDictationText.letterWordCount("T-shirt"))
        assertEquals(3, QuizDictationText.letterWordCount("He is short."))
        // QB's wordLengths / wordPhonetics split ignores whitespace tokens
        // without letters, even though slots keeps them in place.
        assertEquals(3, QuizDictationText.letterWordCount("He is thin ."))
    }

    @Test
    fun wordHintsFollowLetterWordsAndLeaveMissingDataBlank() {
        val words = QuizDictationText.slots("He is thin .")
        assertEquals(
            listOf("/hiː/", "/ɪz/", "/θɪn/", null),
            QuizDictationText.wordHints(words, "", listOf("/hiː/", "/ɪz/", "/θɪn/")),
        )
        // A multi-word prompt without per-word data stays blank instead of
        // hanging the phrase phonetic under one arbitrary word.
        assertEquals(
            listOf(null, null, null, null),
            QuizDictationText.wordHints(words, "/hiː ɪz θɪn/", emptyList()),
        )
        // Local single-word items keep their phrase-level phonetic.
        assertEquals(
            listOf("/ˈæpəl/"),
            QuizDictationText.wordHints(
                QuizDictationText.slots("apple"),
                "/ˈæpəl/",
                emptyList(),
            ),
        )
    }

    @Test
    fun submissionInputMustBeLowercaseLetters() {
        assertTrue(QuizDictationText.isValidInput("tshirt"))
        assertTrue(QuizDictationText.isValidInput(""))
        assertFalse(QuizDictationText.isValidInput("Tshirt"))
        assertFalse(QuizDictationText.isValidInput("t-shirt"))
        assertFalse(QuizDictationText.isValidInput("x".repeat(QuizDictationText.MAX_INPUT_LETTERS + 1)))
    }

    @Test
    fun typedAnswerKeepsWordSpacesAndFixedPunctuation() {
        // The stored submission is one letter run; the review restores the
        // prompt's own spaces and punctuation around the typed letters.
        assertEquals(
            "hi, mark! how are you?",
            QuizDictationText.formatTypedAnswer(
                "Hi, Mark! How are you?",
                "himarkhowareyou",
            ),
        )
        assertEquals(
            "t-shirt",
            QuizDictationText.formatTypedAnswer("T-shirt", "tshirt"),
        )
        // A wrong spelling stays worded; only the letters differ, the fixed
        // punctuation keeps its place.
        assertEquals(
            "hi, mark!",
            QuizDictationText.formatTypedAnswer("Hi, Mark!", "himark"),
        )
    }

    @Test
    fun typedAnswerLeavesUnfilledWordsEmpty() {
        // A child who typed only the first word keeps the prompt's fixed
        // punctuation instead of gluing everything together; words without
        // any typed letter drop out rather than leaving double spaces.
        assertEquals(
            "he .",
            QuizDictationText.formatTypedAnswer("He is thin .", "he"),
        )
        assertEquals(
            ".",
            QuizDictationText.formatTypedAnswer("He is thin .", ""),
        )
    }

    @Test
    fun hintLettersTakeTheNextDistinctAnswerKeys() {
        // The parent setting counts keys, not letter positions: a repeated
        // letter owns one key.
        assertEquals(setOf('k', 's'), QuizDictationText.hintLetters("bookstore", 3, 2))
        assertEquals(setOf('k', 's', 't'), QuizDictationText.hintLetters("bookstore", 3, 3))
        assertEquals(emptySet<Char>(), QuizDictationText.hintLetters("bookstore", 3, 0))
        assertEquals(setOf('p', 'l'), QuizDictationText.hintLetters("apple", 1, 2))
        assertEquals(setOf('p'), QuizDictationText.hintLetters("apple", 1, 1))
        // A tail with fewer distinct letters than the count lights only what
        // is left; the caret past the last slot has nothing to hint.
        assertEquals(setOf('e'), QuizDictationText.hintLetters("apple", 4, 3))
        assertEquals(emptySet<Char>(), QuizDictationText.hintLetters("apple", 5, 3))
        // Spaces are not keys, so a multi-word window keeps taking letters
        // from the following word.
        assertEquals(
            setOf('i', 'c', 'e', 'r', 'a'),
            QuizDictationText.hintLetters("ice cream", 0, 5),
        )
        // Fixed punctuation is decoration, not a key.
        assertEquals(setOf('m', 'a'), QuizDictationText.hintLetters("Hi, Mark!", 2, 2))
    }
}