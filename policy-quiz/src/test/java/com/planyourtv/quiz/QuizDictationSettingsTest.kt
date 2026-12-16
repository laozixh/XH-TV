package com.planyourtv.quiz

import com.planyourtv.policy.TvStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The dictation page's on-screen keyboard is visible by default, and the hidden
 * choice is a per-child preference: the settings object reads and writes the
 * subject-scoped key, so one child's choice cannot leak into another's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class QuizDictationSettingsTest {
    private val key = QuizDictationSettings.KEY_KEYBOARD_HIDDEN

    @Before
    fun setUp() {
        TvStore.init(RuntimeEnvironment.getApplication())
        TvStore.remove(QuizSubjectScope.key(key))
    }

    @Test
    fun keyboardStartsVisible() {
        assertFalse(QuizDictationSettings.keyboardHidden())
    }

    @Test
    fun hiddenChoiceSurvivesTheStore() {
        QuizDictationSettings.setKeyboardHidden(true)
        assertTrue(QuizDictationSettings.keyboardHidden())
        assertTrue(TvStore.getBoolean(QuizSubjectScope.key(key), false))

        QuizDictationSettings.setKeyboardHidden(false)
        assertFalse(QuizDictationSettings.keyboardHidden())
    }

    @Test
    fun writesTheSubjectScopedKey() {
        TvStore.putBoolean(QuizSubjectScope.key(key), true)
        assertTrue(QuizDictationSettings.keyboardHidden())

        QuizDictationSettings.setKeyboardHidden(false)
        assertFalse(TvStore.getBoolean(QuizSubjectScope.key(key), true))
    }
}