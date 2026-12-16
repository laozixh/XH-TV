package com.planyourtv.policy.quiz

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuizConfigDocumentCodecTest {
    @Test
    fun validLocalRoundTripsAndPreservesUnknownFields() {
        val document = decodeFixture("valid-local.json")
        assertEquals(QuizDocOrigin.LOCAL, document.origin)
        assertEquals(2, document.levels.size)
        assertEquals(0, document.rules.feedback.extraHoldSec)
        assertEquals(30, document.extensions.getJSONObject("local").getInt("legacyAnswerDisplaySec"))

        val encoded = QuizConfigDocumentCodec.encode(document)
        val root = JSONObject(encoded)
        assertEquals(1, root.getJSONObject("x-top-note").getInt("a"))
        assertEquals("preserve me", root.getJSONObject("rules").getString("x-section-note"))
        assertEquals(
            "preserve me too",
            root.getJSONArray("levels").getJSONObject(0).getString("x-level-note"),
        )
        assertTrue(root.getJSONObject("extensions").getJSONObject("cloudUnknown").getBoolean("keep"))

        val roundTripped = decode(encoded)
        assertEquals(document.documentId, roundTripped.documentId)
        assertEquals(document.levels.size, roundTripped.levels.size)
        assertEquals(
            document.rules.feedback.extraHoldSec,
            roundTripped.rules.feedback.extraHoldSec,
        )
        assertEquals(
            document.rules.feedback.answerRevealSec,
            roundTripped.rules.feedback.answerRevealSec,
        )
        assertEquals(document.rules.feedback.autoNext, roundTripped.rules.feedback.autoNext)
        assertEquals(document.quota.dailyMaxSeconds, roundTripped.quota.dailyMaxSeconds)
        assertEquals(document.quota.enforcedBy, roundTripped.quota.enforcedBy)
    }

    @Test
    fun validCloudParsesFillWithoutExecutingIt() {
        val document = decodeFixture("valid-cloud.json")
        assertEquals(QuizDocOrigin.CLOUD, document.origin)
        assertEquals("quizcfg:family:123:member:456", document.documentId)
        assertTrue(QuizQuestionType.FILL in document.questionPolicy.allowedTypes)
        assertTrue(QuizQuestionType.FILL in document.levels[1].questionTypes)
        assertEquals(88L, document.levels[0].textbookId)
        assertTrue(document.levels[0].sourceScopes != null)
        assertTrue(QuizConfigDocumentValidator.validate(document).isEmpty())
    }

    @Test
    fun emptyFixtureIsAValidMinimalDocument() {
        val document = decodeFixture("empty.json")
        assertTrue(document.levels.isEmpty())
        assertTrue(QuizConfigDocumentValidator.validate(document).isEmpty())
    }

    @Test
    fun invalidJsonIsRejected() {
        val result = QuizConfigDocumentCodec.decode("{")
        assertTrue(result is QuizDocDecodeResult.Failure)
        assertTrue(
            (result as QuizDocDecodeResult.Failure).issues.any {
                it.field == "document" && it.code == "INVALID_JSON"
            },
        )
    }

    @Test
    fun unsupportedSchemaVersionIsRejected() {
        val root = JSONObject(fixture("valid-local.json")).put("schemaVersion", 2)
        val result = QuizConfigDocumentCodec.decode(root)
        assertTrue(result is QuizDocDecodeResult.Failure)
        assertTrue(
            (result as QuizDocDecodeResult.Failure).issues.any {
                it.field == "schemaVersion" && it.code == "UNSUPPORTED_SCHEMA"
            },
        )
    }

    @Test
    fun numbersOutsideIntRangeAreRejectedInsteadOfTruncating() {
        val root = JSONObject(fixture("valid-local.json"))
        root.getJSONObject("quota").put("dailyMaxSeconds", 5_000_000_000L)
        val result = QuizConfigDocumentCodec.decode(root)
        assertTrue(result is QuizDocDecodeResult.Failure)
        assertTrue(
            (result as QuizDocDecodeResult.Failure).issues.any {
                it.field == "quota.dailyMaxSeconds" && it.code == "NOT_INTEGER"
            },
        )
    }

    @Test
    fun extraPracticeDefaultsOnAndRoundTrips() {
        val document = decodeFixture("valid-local.json")
        assertTrue(document.rules.extraPractice.enabled)
        // On is the default and is omitted, so existing etags stay stable.
        assertTrue(
            !JSONObject(QuizConfigDocumentCodec.encode(document))
                .getJSONObject("rules").has("extraPractice"),
        )

        val disabled = document.copy(
            rules = document.rules.copy(
                extraPractice = document.rules.extraPractice.copy(enabled = false),
            ),
        )
        val root = JSONObject(QuizConfigDocumentCodec.encode(disabled))
        assertTrue(
            !root.getJSONObject("rules").getJSONObject("extraPractice").getBoolean("enabled"),
        )

        val roundTripped = decode(root.toString())
        assertTrue(!roundTripped.rules.extraPractice.enabled)
    }

    @Test
    fun missingExtraPracticeSectionMeansOn() {
        val root = JSONObject(fixture("valid-local.json"))
        root.getJSONObject("rules").remove("extraPractice")
        val document = decode(root.toString())
        assertTrue(document.rules.extraPractice.enabled)
    }

    @Test
    fun dictationHintsDefaultAndRoundTrip() {
        val document = decodeFixture("valid-local.json")
        assertEquals(QUIZ_DEFAULT_DICTATION_HINT_LETTERS, document.rules.dictationHintLetters)

        // Missing in a document written before key hints existed means the
        // product default, not a broken document.
        val legacyRoot = JSONObject(fixture("valid-local.json"))
        legacyRoot.getJSONObject("rules").remove("dictationHintLetters")
        assertEquals(
            QUIZ_DEFAULT_DICTATION_HINT_LETTERS,
            decode(legacyRoot.toString()).rules.dictationHintLetters,
        )

        // An explicit opt-out (0) and the 26 ceiling both survive the codec.
        val off = document.copy(rules = document.rules.copy(dictationHintLetters = 0))
        val offRoot = JSONObject(QuizConfigDocumentCodec.encode(off))
        assertEquals(0, offRoot.getJSONObject("rules").getInt("dictationHintLetters"))
        assertEquals(0, decode(offRoot.toString()).rules.dictationHintLetters)

        val max = document.copy(rules = document.rules.copy(dictationHintLetters = 26))
        assertEquals(
            26,
            decode(QuizConfigDocumentCodec.encode(max)).rules.dictationHintLetters,
        )
    }

    @Test
    fun outOfRangeDictationHintsAreRejectedByTheValidator() {
        val document = decodeFixture("valid-local.json")
        val tooHigh = document.copy(rules = document.rules.copy(dictationHintLetters = 27))
        assertTrue(
            QuizConfigDocumentValidator.validate(tooHigh).any {
                it.field == "rules.dictationHintLetters" && it.code == "OUT_OF_RANGE"
            },
        )
    }

    @Test
    fun halfRewardProfileIsRejected() {
        val result = QuizConfigDocumentCodec.decode(fixture("profiles-half.json"))
        assertTrue(result is QuizDocDecodeResult.Failure)
        assertTrue(
            (result as QuizDocDecodeResult.Failure).issues.any {
                it.field == "reward.profiles.weekday.minUnlockSeconds" && it.code == "MISSING"
            },
        )
    }

    private fun decodeFixture(name: String): QuizConfigDocument = decode(fixture(name))

    private fun decode(raw: String): QuizConfigDocument {
        val result = QuizConfigDocumentCodec.decode(raw)
        return when (result) {
            is QuizDocDecodeResult.Success -> result.document
            is QuizDocDecodeResult.Failure -> error("decode failed: ${result.issues}")
        }
    }

    private fun fixture(name: String): String = checkNotNull(
        javaClass.classLoader?.getResource("quiz-doc/$name"),
    ) { "missing fixture quiz-doc/$name" }.readText(Charsets.UTF_8)
}
