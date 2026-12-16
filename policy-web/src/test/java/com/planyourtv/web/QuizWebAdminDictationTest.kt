package com.planyourtv.web

import com.planyourtv.policy.quiz.CourseOrigin
import com.planyourtv.policy.quiz.QuizAnswerScope
import com.planyourtv.policy.quiz.QuizLevelPackage
import com.planyourtv.policy.quiz.QuizPackageSource
import com.planyourtv.policy.quiz.QuizTypeFilter
import com.planyourtv.policy.quiz.ReadAloudCategory
import com.planyourtv.quiz.QuizGeneration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dictation runs on every shell: the child types the spelling, and a TV remote
 * drives the same on-screen keyboard. Read-aloud stays phone-only because it
 * needs the microphone and SOE scoring. These guards prove the read-aloud
 * gates never swallow dictation on a TV.
 */
class QuizWebAdminDictationTest {
    private val englishReview = QuizAnswerScope.create(
        grade = 4,
        semester = 1,
        subject = "ENGLISH",
        textbook = "PEP",
        scopeType = "REVIEW",
        unitNo = null,
        difficulty = null,
    )!!

    private val dictationPackage = QuizLevelPackage(
        id = "lvl-dict",
        name = "英语听写",
        sources = listOf(
            QuizPackageSource.Course(
                scope = englishReview,
                answerKind = QuizTypeFilter.DICTATION,
                origin = CourseOrigin.PRESET,
                dictationCategory = ReadAloudCategory.WORD,
            ),
        ),
    )

    private val readAloudPackage = QuizLevelPackage(
        id = "lvl-ra",
        name = "英语朗读",
        sources = listOf(
            QuizPackageSource.Course(
                scope = englishReview,
                answerKind = QuizTypeFilter.READ_ALOUD,
                origin = CourseOrigin.PRESET,
            ),
        ),
    )

    private val choicePackage = QuizLevelPackage(
        id = "lvl-choice",
        name = "英语选择",
        sources = listOf(
            QuizPackageSource.Course(
                scope = englishReview.copy(difficulty = "EASY"),
                answerKind = QuizTypeFilter.ANY,
                origin = CourseOrigin.PRESET,
            ),
        ),
    )

    @Test
    fun aTvCanSaveADictationLevel() {
        assertFalse(QuizWebAdmin.readAloudSaveBlocked(listOf(dictationPackage), "tv"))
    }

    @Test
    fun aTvCanSaveADictationLevelForOneUnit() {
        val unit = QuizAnswerScope.create(
            grade = 4,
            semester = 1,
            subject = "ENGLISH",
            textbook = "PEP",
            scopeType = "UNIT",
            unitNo = 1,
            difficulty = null,
        )!!
        val unitPackage = QuizLevelPackage(
            id = "lvl-dict-unit",
            name = "Unit 1 听写",
            sources = listOf(
                QuizPackageSource.Course(
                    scope = unit,
                    answerKind = QuizTypeFilter.DICTATION,
                    origin = CourseOrigin.AI,
                    dictationCategory = ReadAloudCategory.WORD,
                ),
            ),
        )
        assertFalse(QuizWebAdmin.readAloudSaveBlocked(listOf(unitPackage), "tv"))
    }

    @Test
    fun aPhoneCanSaveAReadAloudLevelForOneUnit() {
        val unit = QuizAnswerScope.create(
            grade = 4,
            semester = 1,
            subject = "ENGLISH",
            textbook = "PEP",
            scopeType = "UNIT",
            unitNo = 1,
            difficulty = "EASY",
        )!!
        val unitPackage = QuizLevelPackage(
            id = "lvl-ra-unit",
            name = "Unit 1 朗读",
            sources = listOf(
                QuizPackageSource.Course(
                    scope = unit,
                    answerKind = QuizTypeFilter.READ_ALOUD,
                    origin = CourseOrigin.AI,
                ),
            ),
        )
        assertFalse(QuizWebAdmin.readAloudSaveBlocked(listOf(unitPackage), "phone"))
    }

    @Test
    fun aTvCannotSaveAReadAloudLevel() {
        assertTrue(QuizWebAdmin.readAloudSaveBlocked(listOf(readAloudPackage), "tv"))
    }

    @Test
    fun aRulesOnlySaveIsUnaffected() {
        assertFalse(QuizWebAdmin.readAloudSaveBlocked(null, "tv"))
    }

    @Test
    fun aChoiceLevelStillSavesOnATv() {
        assertFalse(QuizWebAdmin.readAloudSaveBlocked(listOf(choicePackage), "tv"))
    }

    @Test
    fun readAloudAndDictationGatesStaySeparate() {
        // The read-aloud gate names the right reason and leaves dictation
        // sources alone, so a mixed level on a TV refuses for read-aloud only.
        assertTrue(QuizWebAdmin.readAloudSaveBlocked(listOf(readAloudPackage), "tv"))
        assertFalse(QuizWebAdmin.readAloudSaveBlocked(listOf(dictationPackage), "tv"))
    }

    @Test
    fun theReadAloudGenerationGateLeavesDictationAlone() {
        assertFalse(
            QuizWebAdmin.readAloudGenerationBlocked(
                QuizGeneration.QUESTION_TYPE_DICTATION,
                "tv",
            ),
        )
        assertTrue(
            QuizWebAdmin.readAloudGenerationBlocked(
                QuizGeneration.QUESTION_TYPE_READ_ALOUD,
                "tv",
            ),
        )
        // Choice generation is not affected by this gate.
        assertFalse(
            QuizWebAdmin.readAloudGenerationBlocked(
                QuizGeneration.QUESTION_TYPE_SINGLE,
                "tv",
            ),
        )
    }
}