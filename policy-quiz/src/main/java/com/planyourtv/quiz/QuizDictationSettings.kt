package com.planyourtv.quiz

import com.planyourtv.policy.TvStore

/**
 * The child's on-screen-keyboard preference on the dictation page.
 *
 * A TV child who answers with a USB or Bluetooth keyboard hides the page's own
 * QWERTY once; the choice is remembered per child so every later dictation page
 * keeps the physical-keyboard layout. The preference belongs to the child, not
 * to the TV, so it uses [QuizSubjectScope.key]: the default member keeps the
 * legacy bare key, and every other member gets its own `#userId` suffix. Phone
 * always shows its keyboard and never reads or writes this.
 *
 * Device-local interaction state only; nothing here is synced to the cloud.
 */
object QuizDictationSettings {
    internal const val KEY_KEYBOARD_HIDDEN = "quiz.dictationKeyboardHidden"

    /** Hidden means the child answers with a physical keyboard; default is visible. */
    fun keyboardHidden(): Boolean =
        TvStore.getBoolean(QuizSubjectScope.key(KEY_KEYBOARD_HIDDEN), false)

    fun setKeyboardHidden(hidden: Boolean) {
        TvStore.putBoolean(QuizSubjectScope.key(KEY_KEYBOARD_HIDDEN), hidden)
    }
}