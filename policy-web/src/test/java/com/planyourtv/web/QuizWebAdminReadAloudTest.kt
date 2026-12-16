package com.planyourtv.web

import com.planyourtv.policy.quiz.CourseOrigin
import com.planyourtv.policy.quiz.QuizAnswerScope
import com.planyourtv.policy.quiz.QuizLevelPackage
import com.planyourtv.policy.quiz.QuizPackageSource
import com.planyourtv.policy.quiz.QuizTypeFilter
import com.planyourtv.quiz.QuizGeneration
import com.planyourtv.quiz.ReadAloudScoringStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Read-aloud levels belong to the phone. A TV save must be refused instead of
 * writing a level whose every question needs a microphone; a rules-only save
 * (no level list) must stay unaffected on either device.
 */
class QuizWebAdminReadAloudTest {
    private val englishReview = QuizAnswerScope.create(
        grade = 4,
        semester = 1,
        subject = "ENGLISH",
        textbook = "PEP",
        scopeType = "REVIEW",
        unitNo = null,
        difficulty = null,
    )!!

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
    fun aTvCannotSaveAReadAloudLevel() {
        assertTrue(QuizWebAdmin.readAloudSaveBlocked(listOf(readAloudPackage), "tv"))
    }

    @Test
    fun aPhoneCanSaveAReadAloudLevel() {
        assertFalse(QuizWebAdmin.readAloudSaveBlocked(listOf(readAloudPackage), "phone"))
    }

    @Test
    fun aRulesOnlySaveIsUnaffected() {
        assertFalse(QuizWebAdmin.readAloudSaveBlocked(null, "tv"))
    }

    @Test
    fun aChoiceLevelStillSavesOnATv() {
        assertFalse(QuizWebAdmin.readAloudSaveBlocked(listOf(choicePackage), "tv"))
    }

    private val savedKey = ReadAloudScoringStore.Credentials(
        appId = "app-old",
        secretId = "id-old",
        secretKey = "key-old",
    )

    @Test
    fun aBlankFormTestsTheSavedKey() {
        assertEquals(
            QuizWebAdmin.ReadAloudKeyResolution.Resolved(savedKey),
            QuizWebAdmin.resolveReadAloudKey("", "  ", "", savedKey),
        )
    }

    @Test
    fun anUnstoredTypedKeyCanBeTestedWithoutSaving() {
        assertEquals(
            QuizWebAdmin.ReadAloudKeyResolution.Resolved(
                ReadAloudScoringStore.Credentials("app", "id", "key"),
            ),
            QuizWebAdmin.resolveReadAloudKey(" app ", "id", " key ", null),
        )
    }

    @Test
    fun typedFieldsOverrideSavedOnesAndBlankFieldsKeepIt() {
        assertEquals(
            QuizWebAdmin.ReadAloudKeyResolution.Resolved(
                ReadAloudScoringStore.Credentials("app-new", "id-old", "key-new"),
            ),
            QuizWebAdmin.resolveReadAloudKey("app-new", "", "key-new", savedKey),
        )
    }

    @Test
    fun aPartialKeyWithoutSavedValuesIsRequired() {
        assertEquals(
            QuizWebAdmin.ReadAloudKeyResolution.Required,
            QuizWebAdmin.resolveReadAloudKey("app", "", "", null),
        )
    }

    @Test
    fun anEmptyFormWithoutASavedKeyIsNotConfigured() {
        assertEquals(
            QuizWebAdmin.ReadAloudKeyResolution.NotConfigured,
            QuizWebAdmin.resolveReadAloudKey("", "", "", null),
        )
    }

    @Test
    fun anOversizedFieldIsInvalid() {
        assertEquals(
            QuizWebAdmin.ReadAloudKeyResolution.Invalid,
            QuizWebAdmin.resolveReadAloudKey("x".repeat(4097), "id", "key", null),
        )
    }

    @Test
    fun readAloudGenerationIsPhoneOnly() {
        assertFalse(
            QuizWebAdmin.readAloudGenerationBlocked(
                QuizGeneration.QUESTION_TYPE_READ_ALOUD,
                "phone",
            ),
        )
        assertTrue(
            QuizWebAdmin.readAloudGenerationBlocked(
                QuizGeneration.QUESTION_TYPE_READ_ALOUD,
                "tv",
            ),
        )
        // Choice generation is unchanged on either device.
        assertFalse(
            QuizWebAdmin.readAloudGenerationBlocked(
                QuizGeneration.QUESTION_TYPE_SINGLE,
                "tv",
            ),
        )
    }
}