package com.planyourtv.policy.quiz

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuizDeviceCapabilitiesTest {
    @Test
    fun validLocalDocumentIsExecutable() {
        val document = decode("valid-local.json")
        assertTrue(QuizDeviceCapabilities.issues(document, cloudRound = false).isEmpty())
    }

    @Test
    fun cloudDocumentWithFillIsRejected() {
        val codes = codesFor("valid-cloud.json", cloudRound = true)
        assertTrue("questionPolicy.allowedTypes:UNSUPPORTED_FILL" in codes)
    }

    @Test
    fun cloudRoundAcceptsRemoteQuestionCountUpToOneThousand() {
        val document = decode("valid-local.json")
        val remoteCount = document.copy(rules = document.rules.copy(questionCount = 31))
        assertFalse(
            "rules.questionCount:QUESTION_COUNT_EXCEEDS_CAPABILITY" in
                QuizDeviceCapabilities.issues(remoteCount, cloudRound = true)
                    .map { "${it.field}:${it.code}" }
                    .toSet(),
        )
        val technicalMax = document.copy(
            rules = document.rules.copy(questionCount = QUIZ_DOC_MAX_QUESTION_COUNT),
        )
        assertTrue(
            QuizDeviceCapabilities.issues(technicalMax, cloudRound = true).isEmpty(),
        )
        val overLimit = document.copy(
            rules = document.rules.copy(questionCount = QUIZ_DOC_MAX_QUESTION_COUNT + 1),
        )
        val issue = QuizDeviceCapabilities.issues(overLimit, cloudRound = true)
            .firstOrNull { it.code == "QUESTION_COUNT_EXCEEDS_CAPABILITY" }
        assertTrue(
            issue != null &&
                issue.field == "rules.questionCount" &&
                issue.requested == QUIZ_DOC_MAX_QUESTION_COUNT + 1 &&
                issue.max == QUIZ_DOC_MAX_QUESTION_COUNT,
        )
        assertFalse(
            QuizDeviceCapabilities.issues(overLimit, cloudRound = false)
                .any { it.code == "QUESTION_COUNT_EXCEEDS_CAPABILITY" },
        )
    }

    @Test
    fun timeLimitOverTheDocumentMaximumIsRejected() {
        val document = decode("valid-local.json")
        val longLimit = document.copy(
            rules = document.rules.copy(timeLimitSec = QUIZ_DOC_MAX_TIME_LIMIT_SEC + 1),
        )
        assertTrue(
            "rules.timeLimitSec:TIME_LIMIT_OVER_MAX" in
                QuizDeviceCapabilities.issues(longLimit, cloudRound = false)
                    .map { "${it.field}:${it.code}" }
                    .toSet(),
        )
        // The old 300-second TV ceiling is gone; the web editor already offered 30 minutes.
        val fiveMinutes = document.copy(rules = document.rules.copy(timeLimitSec = 5 * 60))
        assertTrue(
            QuizDeviceCapabilities.issues(fiveMinutes, cloudRound = false).isEmpty(),
        )
    }

    @Test
    fun moreThanTwentyLevelsIsRejected() {
        val codes = codesFor("invalid-levels.json", cloudRound = false)
        assertTrue("levels:LEVEL_LIMIT_20" in codes)
    }

    private fun codesFor(name: String, cloudRound: Boolean): Set<String> =
        QuizDeviceCapabilities.issues(decode(name), cloudRound)
            .map { "${it.field}:${it.code}" }
            .toSet()

    private fun decode(name: String): QuizConfigDocument {
        val raw = checkNotNull(
            javaClass.classLoader?.getResource("quiz-doc/$name"),
        ) { "missing fixture quiz-doc/$name" }.readText(Charsets.UTF_8)
        val result = QuizConfigDocumentCodec.decode(raw)
        return when (result) {
            is QuizDocDecodeResult.Success -> result.document
            is QuizDocDecodeResult.Failure -> error("decode failed for $name: ${result.issues}")
        }
    }
}
