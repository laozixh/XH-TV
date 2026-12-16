package com.planyourtv.policy.quiz

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuizSessionCodecTest {
    private fun JSONArray.toIntList(): List<Int> = (0 until length()).map { optInt(it) }

    private val now = 1_760_000_000_000L
    private val item = QuizItem(
        questionId = "q_1234567",
        prompt = "下面哪个是偶数？",
        options = listOf("3", "5", "8", "9"),
        answerIndex = 2,
        explanation = "8 能被 2 整除。",
        subject = "math",
        grade = "g2",
        difficulty = "easy",
        points = 1,
        timeLimitSec = 60,
        recommendedTimeSec = 60,
    )

    private fun session(
        status: QuizSessionStatus = QuizSessionStatus.READY,
        items: List<QuizItem> = listOf(item),
        run: QuizRun? = null,
        config: QuizConfig = QuizConfig(minCorrectCount = 1),
    ) = QuizSession(
        id = "sess_12345678",
        source = "web",
        createdAt = now,
        updatedAt = now,
        expiresAt = now + 24 * 60 * 60 * 1000L,
        status = status,
        language = "zh",
        config = config,
        items = items,
        run = run,
    )

    @Test
    fun roundTripsReadySession() {
        val source = session()
        val decoded = QuizSessionCodec.decode(QuizSessionCodec.encode(source))
        assertTrue(decoded is QuizDecodeResult.Success)
        assertEquals(source, (decoded as QuizDecodeResult.Success).session)
    }

    @Test
    fun keepsSingleChoiceWireAndEncodesMultipleChoiceAsASet() {
        val singleWire = QuizSessionCodec.encodeItem(item)
        assertEquals(2, singleWire.getInt("answerIndex"))
        assertTrue(!singleWire.has("type"))
        assertTrue(!singleWire.has("answerIndices"))

        val multiple = item.copy(
            answerKind = QuizAnswerKind.MULTIPLE,
            answerIndices = listOf(1, 3),
            answerIndex = 1,
        )
        val multiWire = QuizSessionCodec.encodeItem(multiple)
        assertEquals("multiple", multiWire.getString("type"))
        assertEquals("choice", multiWire.getString("presentation"))
        assertEquals(listOf(1, 3), multiWire.getJSONArray("answerIndices").toIntList())
        // Old APKs infer single from answerIndex; omitting it makes them
        // reject the item instead of grading only one correct option.
        assertTrue(!multiWire.has("answerIndex"))
    }

    @Test
    fun roundTripsMultipleChoiceItemsAndSubmissions() {
        val multiple = item.copy(
            answerKind = QuizAnswerKind.MULTIPLE,
            answerIndices = listOf(1, 3),
            answerIndex = 1,
        )
        val run = QuizRun(
            startedAt = now,
            startedDate = "2025-10-09",
            index = 1,
            correctCount = 1,
            earnedPoints = 1,
            deadlineAt = now + 60_000,
            submissions = listOf(
                QuizSubmission(
                    questionId = multiple.questionId,
                    selectedIndex = 1,
                    correct = true,
                    timedOut = false,
                    answeredAt = now + 1_000,
                    selectedIndices = listOf(1, 3),
                ),
            ),
        )
        val source = session(
            status = QuizSessionStatus.RUNNING,
            items = listOf(multiple),
            run = run,
        )
        val encoded = QuizSessionCodec.encode(source)
        val decoded = QuizSessionCodec.decode(encoded)
        assertTrue(decoded is QuizDecodeResult.Success)
        val restored = (decoded as QuizDecodeResult.Success).session
        assertEquals(source, restored)
        assertEquals(
            listOf(1, 3),
            JSONObject(encoded)
                .getJSONObject("run")
                .getJSONArray("submissions")
                .getJSONObject(0)
                .getJSONArray("selectedIndices")
                .toIntList(),
        )
    }

    @Test
    fun decodesSchemaSixSingleChoiceSessionsAsSingle() {
        val encoded = JSONObject(QuizSessionCodec.encode(session()))
            .put("schemaVersion", 6)
            .toString()
        val decoded = QuizSessionCodec.decode(encoded)
        assertTrue(decoded is QuizDecodeResult.Success)
        val restored = (decoded as QuizDecodeResult.Success).session
        assertEquals(QuizAnswerKind.SINGLE, restored.items[0].answerKind)
        assertEquals(QuizPresentation.CHOICE, restored.items[0].presentation)
        assertEquals(6, restored.originSchemaVersion)
    }

    @Test
    fun rejectsInconsistentOrUnsupportedQuestionTypes() {
        val multiple = item.copy(
            answerKind = QuizAnswerKind.MULTIPLE,
            answerIndices = listOf(1, 3),
            answerIndex = 1,
        )
        val multiWire = QuizSessionCodec.encodeItem(multiple)
        assertTrue(
            QuizSessionCodec.decodeItem(
                JSONObject(multiWire.toString()).put("answerIndex", 0).toString(),
            ) == null,
        )
        assertTrue(
            QuizSessionCodec.decodeItem(
                QuizSessionCodec.encodeItem(item)
                    .put("answerIndices", JSONArray(listOf(0, 2)))
                    .toString(),
            ) == null,
        )
        assertTrue(
            QuizSessionCodec.decodeItem(
                JSONObject(multiWire.toString()).put("type", "essay").toString(),
            ) == null,
        )
        assertTrue(
            QuizSessionCodec.decodeItem(
                JSONObject(multiWire.toString()).put("presentation", "geometry").toString(),
            ) == null,
        )
    }

    @Test
    fun rejectsInvalidMultipleChoiceSetsAtDecode() {
        fun decodeMultiple(vararg indices: Int): QuizDecodeResult {
            val multiple = item.copy(
                answerKind = QuizAnswerKind.MULTIPLE,
                answerIndices = indices.toList(),
                answerIndex = indices.firstOrNull() ?: 0,
            )
            return QuizSessionCodec.decode(
                QuizSessionCodec.encode(session(items = listOf(multiple))),
            )
        }
        assertTrue(decodeMultiple(0) is QuizDecodeResult.Failure)
        assertTrue(decodeMultiple(0, 1, 2, 3) is QuizDecodeResult.Failure)
        assertTrue(decodeMultiple(0, 1, 1) is QuizDecodeResult.Failure)
        assertTrue(decodeMultiple(0, 9) is QuizDecodeResult.Failure)
    }

    @Test
    fun roundTripsChallengeConfigDefaults() {
        val config = QuizConfig(
            defaultTimeLimitSec = 90,
            minutesPerPoint = 3,
            minCorrectCount = 2,
            maxEarnedMinutes = 45,
            shuffleOptions = false,
            answerDisplaySec = 12,
        )
        assertEquals(config, QuizSessionCodec.decodeConfig(QuizSessionCodec.encodeConfig(config)))
    }

    @Test
    fun roundTripsExtraPracticeAndLocalTargets() {
        val source = session(
            config = QuizConfig(minCorrectCount = 1),
        ).copy(localLevelId = "lvl-extra", localSubjectUserId = "member_a")

        val wire = JSONObject(QuizSessionCodec.encode(source))
        // On is the default and is omitted, so old session hashes stay stable.
        assertTrue(!wire.getJSONObject("config").has("extraPracticeEnabled"))
        assertEquals("lvl-extra", wire.getString("localLevelId"))
        assertEquals("member_a", wire.getString("localSubjectUserId"))

        val decoded = QuizSessionCodec.decode(wire.toString())
        assertTrue(decoded is QuizDecodeResult.Success)
        val restored = (decoded as QuizDecodeResult.Success).session
        assertTrue(restored.config.extraPracticeEnabled)
        assertEquals("lvl-extra", restored.localLevelId)
        assertEquals("member_a", restored.localSubjectUserId)
    }

    @Test
    fun showPinyinIsOptionalAndOnlyEncodedWhenOn() {
        val on = QuizSessionCodec.encodeConfig(QuizConfig(showPinyin = true))
        assertTrue(on.getBoolean("showPinyin"))
        assertTrue(QuizSessionCodec.decodeConfig(on)!!.showPinyin)

        // Off is the historical default: omitting it keeps the content hash of
        // every pre-pinyin session unchanged.
        val off = QuizSessionCodec.encodeConfig(QuizConfig())
        assertTrue(!off.has("showPinyin"))
        assertTrue(!QuizSessionCodec.decodeConfig(off)!!.showPinyin)
    }

    @Test
    fun dictationHintsAreOptionalAndOnlyEncodedWhenNotTheDefault() {
        // Default 3 is the product default: omitting it keeps the content
        // hash of every pre-hint session unchanged.
        val defaults = QuizSessionCodec.encodeConfig(QuizConfig())
        assertTrue(!defaults.has("dictationHintLetters"))
        assertEquals(3, QuizSessionCodec.decodeConfig(defaults)!!.dictationHintLetters)

        val off = QuizSessionCodec.encodeConfig(QuizConfig(dictationHintLetters = 0))
        assertEquals(0, off.getInt("dictationHintLetters"))
        assertEquals(0, QuizSessionCodec.decodeConfig(off)!!.dictationHintLetters)

        val four = QuizSessionCodec.encodeConfig(QuizConfig(dictationHintLetters = 4))
        assertEquals(4, four.getInt("dictationHintLetters"))
        assertEquals(4, QuizSessionCodec.decodeConfig(four)!!.dictationHintLetters)

        // Out of range is rejected by the strict decoder instead of clamping.
        val tooHigh = JSONObject(QuizSessionCodec.encodeConfig(QuizConfig()).toString())
            .put("dictationHintLetters", 27)
        assertNull(QuizSessionCodec.decodeConfig(tooHigh))
    }

    @Test
    fun roundTripsPinyinAnnotationsWithoutChangingThePlainTextWire() {
        val plain = QuizSessionCodec.encodeItem(item)
        assertTrue(!plain.has("promptPinyin"))
        assertTrue(!plain.has("optionPinyin"))
        assertTrue(!plain.has("explanationPinyin"))
        assertTrue(!plain.has("listenTextPinyin"))

        val annotated = item.copy(
            prompt = "一年级",
            options = listOf("三", "五", "八", "九"),
            promptPinyin = listOf(
                PinyinSpan(0, "yī"),
                PinyinSpan(1, "nián"),
                PinyinSpan(2, "jí"),
            ),
            optionPinyin = listOf(
                listOf(PinyinSpan(0, "sān")),
                emptyList(),
                listOf(PinyinSpan(0, "bā")),
                listOf(PinyinSpan(0, "jiǔ")),
            ),
            explanationPinyin = listOf(PinyinSpan(2, "néng")),
        )
        val wire = QuizSessionCodec.encodeItem(annotated)
        assertEquals(3, wire.getJSONArray("promptPinyin").length())
        assertEquals(4, wire.getJSONArray("optionPinyin").length())
        assertEquals(annotated, QuizSessionCodec.decodeItem(wire.toString()))
    }

    @Test
    fun malformedPinyinDropsTheAnnotationButKeepsTheQuestion() {
        val wire = QuizSessionCodec.encodeItem(item).apply {
            // A whitespace syllable invalidates the whole prompt annotation.
            put(
                "promptPinyin",
                JSONArray().put(JSONArray().put(0).put(" ")),
            )
            // optionPinyin must stay aligned with every option; a short array
            // is dropped instead of shifting the remaining annotations.
            put(
                "optionPinyin",
                JSONArray().put(JSONArray().put(JSONArray().put(0).put("sān"))),
            )
        }
        val decoded = requireNotNull(QuizSessionCodec.decodeItem(wire.toString()))
        assertEquals(item.prompt, decoded.prompt)
        assertTrue(decoded.promptPinyin.isEmpty())
        assertTrue(decoded.optionPinyin.isEmpty())
    }

    @Test
    fun extraPracticeDefaultsOnAndOnlyTheOptOutIsEncoded() {
        val on = QuizSessionCodec.encodeConfig(QuizConfig())
        assertTrue(!on.has("extraPracticeEnabled"))
        assertTrue(QuizSessionCodec.decodeConfig(on)!!.extraPracticeEnabled)

        val off = QuizSessionCodec.encodeConfig(QuizConfig(extraPracticeEnabled = false))
        assertTrue(off.has("extraPracticeEnabled"))
        assertTrue(!off.getBoolean("extraPracticeEnabled"))
        assertTrue(!QuizSessionCodec.decodeConfig(off)!!.extraPracticeEnabled)
    }

    @Test
    fun oldSessionWithoutLocalTargetsDecodesAsNull() {
        val wire = JSONObject(QuizSessionCodec.encode(session()))
            .apply {
                remove("localLevelId")
                remove("localSubjectUserId")
            }
            .toString()
        val decoded = QuizSessionCodec.decode(wire)
        assertTrue(decoded is QuizDecodeResult.Success)
        val restored = (decoded as QuizDecodeResult.Success).session
        assertNull(restored.localLevelId)
        assertNull(restored.localSubjectUserId)
    }

    @Test
    fun defaultsAnswerDisplayTimeForLegacyConfig() {
        val legacy = QuizSessionCodec.encodeConfig(QuizConfig()).apply { remove("answerDisplaySec") }
        assertEquals(
            QUIZ_DEFAULT_ANSWER_DISPLAY_SEC,
            QuizSessionCodec.decodeConfig(legacy)?.answerDisplaySec,
        )
        val legacySession = JSONObject(QuizSessionCodec.encode(session()))
            .also { it.getJSONObject("config").remove("answerDisplaySec") }
            .toString()
        val decoded = QuizSessionCodec.decode(legacySession)
        assertTrue(decoded is QuizDecodeResult.Success)
        assertEquals(
            QUIZ_DEFAULT_ANSWER_DISPLAY_SEC,
            (decoded as QuizDecodeResult.Success).session.config.answerDisplaySec,
        )
    }

    @Test
    fun normalizesOutOfRangeAndLegacyAnswerDisplayTime() {
        val base = QuizSessionCodec.encodeConfig(QuizConfig())
        // 0 is invalid, 31 is outside the new range, and 45/120 are old
        // auto-advance values. None may invalidate the config or become a
        // 45/120-second feedback hold.
        for (value in listOf(0, QUIZ_MAX_ANSWER_DISPLAY_SEC + 1, 45, 120)) {
            val decoded = QuizSessionCodec.decodeConfig(
                JSONObject(base.toString()).put("answerDisplaySec", value),
            )
            assertEquals(QUIZ_DEFAULT_ANSWER_DISPLAY_SEC, decoded?.answerDisplaySec)
        }
        for (value in listOf(QUIZ_MIN_ANSWER_DISPLAY_SEC, QUIZ_MAX_ANSWER_DISPLAY_SEC)) {
            val decoded = QuizSessionCodec.decodeConfig(
                JSONObject(base.toString()).put("answerDisplaySec", value),
            )
            assertEquals(value, decoded?.answerDisplaySec)
        }
    }

    @Test
    fun acceptsFiveSecondTimeLimitAndRejectsBelowIt() {
        val config = QuizSessionCodec.encodeConfig(
            QuizConfig(defaultTimeLimitSec = QUIZ_MIN_TIME_LIMIT_SEC),
        )
        assertEquals(
            QUIZ_MIN_TIME_LIMIT_SEC,
            QuizSessionCodec.decodeConfig(config)?.defaultTimeLimitSec,
        )
        val tooShort = QuizSessionCodec.encodeConfig(QuizConfig())
            .put("defaultTimeLimitSec", QUIZ_MIN_TIME_LIMIT_SEC - 1)
        assertNull(QuizSessionCodec.decodeConfig(tooShort))
    }

    @Test
    fun acceptsThirtyMinuteTimeLimitAndRejectsBeyondIt() {
        val config = QuizSessionCodec.encodeConfig(
            QuizConfig(defaultTimeLimitSec = QUIZ_MAX_TIME_LIMIT_SEC),
        )
        assertEquals(
            QUIZ_MAX_TIME_LIMIT_SEC,
            QuizSessionCodec.decodeConfig(config)?.defaultTimeLimitSec,
        )
        val tooLong = QuizSessionCodec.encodeConfig(QuizConfig())
            .put("defaultTimeLimitSec", QUIZ_MAX_TIME_LIMIT_SEC + 1)
        assertNull(QuizSessionCodec.decodeConfig(tooLong))
    }

    @Test
    fun acceptsLongPerItemTimeAndRejectsBeyondTheCap() {
        val longItem = item.copy(
            timeLimitSec = QUIZ_MAX_TIME_LIMIT_SEC,
            recommendedTimeSec = QUIZ_MAX_TIME_LIMIT_SEC,
        )
        val decoded = QuizSessionCodec.decode(
            QuizSessionCodec.encode(session(items = listOf(longItem))),
        )
        assertTrue(decoded is QuizDecodeResult.Success)
        assertEquals(
            QUIZ_MAX_TIME_LIMIT_SEC,
            (decoded as QuizDecodeResult.Success).session.items[0].timeLimitSec,
        )
        val tooLong = longItem.copy(
            timeLimitSec = QUIZ_MAX_TIME_LIMIT_SEC + 1,
            recommendedTimeSec = QUIZ_MAX_TIME_LIMIT_SEC + 1,
        )
        assertTrue(
            QuizSessionCodec.decode(
                QuizSessionCodec.encode(session(items = listOf(tooLong))),
            ) is QuizDecodeResult.Failure,
        )
    }

    @Test
    fun readsV2SessionAndNormalizesToCurrentSchema() {
        val source = session()
        // A record published before the daily-attempt limit was removed.
        val v2 = JSONObject(QuizSessionCodec.encode(source))
            .put("schemaVersion", 2)
            .also { it.getJSONObject("config").put("maxChallengesPerDay", 1) }
            .toString()
        val decoded = QuizSessionCodec.decode(v2)
        assertTrue(decoded is QuizDecodeResult.Success)
        val success = decoded as QuizDecodeResult.Success
        assertEquals(source.copy(originSchemaVersion = 2), success.session)
        assertEquals(QUIZ_SCHEMA_VERSION, success.session.schemaVersion)
        assertEquals(2, success.session.originSchemaVersion)
    }

    @Test
    fun rejectsOlderSchema() {
        val v1 = JSONObject(QuizSessionCodec.encode(session()))
            .put("schemaVersion", 1)
            .toString()
        assertTrue(QuizSessionCodec.decode(v1) is QuizDecodeResult.Failure)
    }

    @Test
    fun publishValidationRejectsRuntimeState() {
        val run = QuizRun(
            startedAt = now,
            startedDate = "2025-10-09",
            deadlineAt = now + 60_000,
        )
        val errors = QuizSessionValidation.validateForPublish(
            session(status = QuizSessionStatus.RUNNING, run = run),
            now,
        )
        assertTrue(errors.any { it.contains("DRAFT or READY") })
        assertTrue(errors.any { it.contains("must be null") })
    }

    @Test
    fun roundTripsOpenFeedbackPause() {
        val second = item.copy(questionId = "q_7654321", prompt = "下面哪个是奇数？")
        val run = QuizRun(
            startedAt = now,
            startedDate = "2025-10-09",
            index = 1,
            correctCount = 1,
            earnedPoints = 1,
            deadlineAt = now + 60_000,
            feedbackOpen = true,
            feedbackRemainingMs = 45_000,
            submissions = listOf(
                QuizSubmission(item.questionId, 2, true, false, now + 1_000),
            ),
        )
        val source = session(
            status = QuizSessionStatus.RUNNING,
            items = listOf(item, second),
            run = run,
        )
        val decoded = QuizSessionCodec.decode(QuizSessionCodec.encode(source))
        assertTrue(decoded is QuizDecodeResult.Success)
        assertEquals(source, (decoded as QuizDecodeResult.Success).session)
    }

    @Test
    fun defaultsLegacyFeedbackPauseFields() {
        val run = QuizRun(
            startedAt = now,
            startedDate = "2025-10-09",
            index = 1,
            correctCount = 1,
            earnedPoints = 1,
            deadlineAt = now + 60_000,
            submissions = listOf(
                QuizSubmission(item.questionId, 2, true, false, now + 1_000),
            ),
        )
        val second = item.copy(questionId = "q_7654321", prompt = "下面哪个是奇数？")
        val encoded = JSONObject(
            QuizSessionCodec.encode(
                session(
                    status = QuizSessionStatus.RUNNING,
                    items = listOf(item, second),
                    run = run,
                ),
            ),
        ).also {
            it.getJSONObject("run").remove("feedbackOpen")
            it.getJSONObject("run").remove("feedbackRemainingMs")
        }.toString()
        val decoded = QuizSessionCodec.decode(encoded)
        assertTrue(decoded is QuizDecodeResult.Success)
        val restored = (decoded as QuizDecodeResult.Success).session.run
        assertEquals(false, restored?.feedbackOpen)
        assertEquals(0L, restored?.feedbackRemainingMs)
    }

    @Test
    fun rejectsOutOfRangeAnswerAndDuplicateOptions() {
        val invalid = item.copy(answerIndex = 9, options = listOf("A", "A", "B", "C"))
        val decoded = QuizSessionCodec.decode(QuizSessionCodec.encode(session(items = listOf(invalid))))
        assertTrue(decoded is QuizDecodeResult.Failure)
        val errors = (decoded as QuizDecodeResult.Failure).errors
        assertTrue(errors.any { it.contains("answerIndex") })
        assertTrue(errors.any { it.contains("duplicate") })
    }

    @Test
    fun acceptsTheSemesterGradeLabelsPublishedByThePhone() {
        val source = session(items = listOf(item.copy(grade = "Grade 4 · Semester 2")))
        val decoded = QuizSessionCodec.decode(QuizSessionCodec.encode(source))
        assertTrue(decoded is QuizDecodeResult.Success)
        assertEquals(source, (decoded as QuizDecodeResult.Success).session)
    }

    @Test
    fun roundTripsMultilineSolution() {
        val solution = "1. 先看个位\n2. 再除以 2\n3. 结论：8 是偶数"
        val source = session(items = listOf(item.copy(explanation = solution)))
        val decoded = QuizSessionCodec.decode(QuizSessionCodec.encode(source))
        assertTrue(decoded is QuizDecodeResult.Success)
        assertEquals(source, (decoded as QuizDecodeResult.Success).session)
    }

    @Test
    fun acceptsSolutionAtTheCapAndRejectsLongerText() {
        val atCap = session(
            items = listOf(item.copy(explanation = "x".repeat(QUIZ_MAX_EXPLANATION_CHARS))),
        )
        assertTrue(QuizSessionCodec.decode(QuizSessionCodec.encode(atCap)) is QuizDecodeResult.Success)

        val overCap = session(
            items = listOf(item.copy(explanation = "x".repeat(QUIZ_MAX_EXPLANATION_CHARS + 1))),
        )
        val decoded = QuizSessionCodec.decode(QuizSessionCodec.encode(overCap))
        assertTrue(decoded is QuizDecodeResult.Failure)
        assertTrue((decoded as QuizDecodeResult.Failure).errors.any { it.contains("explanation") })
    }

    @Test
    fun omitsListeningFieldsByDefaultAndRoundTripsThem() {
        // Non-listening items keep the pre-listening wire shape byte for byte.
        val plainWire = QuizSessionCodec.encodeItem(item)
        assertTrue(!plainWire.has("hasListen"))
        assertTrue(!plainWire.has("listenText"))

        val listen = item.copy(
            hasListen = true,
            listenText = "W: What time is it? M: It's eight o'clock.",
        )
        val wire = QuizSessionCodec.encodeItem(listen)
        assertTrue(wire.getBoolean("hasListen"))
        assertEquals(listen.listenText, wire.getString("listenText"))
        assertEquals(listen, QuizSessionCodec.decodeItem(wire.toString()))
    }

    @Test
    fun theListenFlagAloneSurvivesBeforeTheTranscriptIsRevealed() {
        // The run state carries only hasListen; listenText arrives with the answer result.
        val wire = QuizSessionCodec.encodeItem(item.copy(hasListen = true))
        assertTrue(wire.getBoolean("hasListen"))
        assertTrue(!wire.has("listenText"))
        val decoded = QuizSessionCodec.decodeItem(wire.toString())!!
        assertTrue(decoded.hasListen)
        assertEquals("", decoded.listenText)
    }

    @Test
    fun acceptsTheListenTranscriptAtTheCapAndRejectsLongerText() {
        val atCap = session(
            items = listOf(
                item.copy(
                    hasListen = true,
                    listenText = "x".repeat(QUIZ_MAX_LISTEN_TEXT_CHARS),
                ),
            ),
        )
        assertTrue(QuizSessionCodec.decode(QuizSessionCodec.encode(atCap)) is QuizDecodeResult.Success)

        val overCap = session(
            items = listOf(
                item.copy(
                    hasListen = true,
                    listenText = "x".repeat(QUIZ_MAX_LISTEN_TEXT_CHARS + 1),
                ),
            ),
        )
        val decoded = QuizSessionCodec.decode(QuizSessionCodec.encode(overCap))
        assertTrue(decoded is QuizDecodeResult.Failure)
        assertTrue((decoded as QuizDecodeResult.Failure).errors.any { it.contains("listenText") })
    }

    @Test
    fun rejectsShortAndLongLifetimes() {
        val tooShort = session().copy(expiresAt = now + 30 * 60 * 1000L)
        val tooLong = session().copy(expiresAt = now + 8 * 24 * 60 * 60 * 1000L)
        assertTrue(QuizSessionValidation.validateForPublish(tooShort, now).any { it.contains("lifetime") })
        assertTrue(QuizSessionValidation.validateForPublish(tooLong, now).any { it.contains("lifetime") })
    }
    @Test
    fun roundTripsV4Config() {
        val config = QuizConfig(
            defaultTimeLimitSec = 90,
            minutesPerPoint = 3,
            minCorrectCount = 2,
            maxEarnedMinutes = 45,
            shuffleOptions = false,
            answerDisplaySec = 12,
            pullCount = 7,
            minutesPerQuestion = 4,
            pointsPerQuestion = 1,
        )
        assertEquals(config, QuizSessionCodec.decodeConfig(QuizSessionCodec.encodeConfig(config)))
    }

    @Test
    fun roundTripsV4ItemSourceMetadata() {
        val cached = item.copy(
            cacheId = "cache-1",
            sourceKind = "CLOUD",
            sourceRef = "qb:attempt:123",
        )
        val source = session(items = listOf(cached))
        val decoded = QuizSessionCodec.decode(QuizSessionCodec.encode(source))
        assertTrue(decoded is QuizDecodeResult.Success)
        val restored = (decoded as QuizDecodeResult.Success).session
        assertEquals(QUIZ_SCHEMA_VERSION, restored.originSchemaVersion)
        assertEquals(cached, restored.items.single())
    }

    @Test
    fun defaultsV4ConfigForOlderConfigJson() {
        val legacy = QuizSessionCodec.encodeConfig(QuizConfig()).apply {
            remove("pullCount")
            remove("minutesPerQuestion")
            remove("pointsPerQuestion")
        }
        val decoded = QuizSessionCodec.decodeConfig(legacy) ?: error("config should decode")
        assertEquals(QUIZ_DEFAULT_PULL_COUNT, decoded.pullCount)
        assertEquals(decoded.minutesPerPoint, decoded.minutesPerQuestion)
        assertEquals(1, decoded.pointsPerQuestion)
    }

    @Test
    fun rejectsOutOfRangeV4Config() {
        val base = QuizSessionCodec.encodeConfig(QuizConfig())
        for ((field, value) in listOf(
            "pullCount" to QUIZ_MIN_PULL_COUNT - 1,
            "pullCount" to QUIZ_MAX_PULL_COUNT + 1,
            "minutesPerQuestion" to 0,
            "minutesPerQuestion" to 31,
        )) {
            val config = JSONObject(base.toString()).put(field, value)
            assertEquals(null, QuizSessionCodec.decodeConfig(config))
        }
        val points = JSONObject(base.toString()).put("pointsPerQuestion", 2)
        assertEquals(null, QuizSessionCodec.decodeConfig(points))
    }

    @Test
    fun roundTripsV5ScoringConfig() {
        val config = QuizConfig(
            maxEarnedMinutes = 90,
            easyRewardMinutes = 1,
            mediumRewardMinutes = 3,
            hardRewardMinutes = 8,
            easyPenaltyMinutes = 0,
            mediumPenaltyMinutes = 2,
            hardPenaltyMinutes = 4,
            minUnlockMinutes = 10,
        )
        assertEquals(config, QuizSessionCodec.decodeConfig(QuizSessionCodec.encodeConfig(config)))
    }

    @Test
    fun defaultsV5ScoringForOlderConfigJson() {
        val legacy = QuizSessionCodec.encodeConfig(QuizConfig()).apply {
            remove("easyRewardMinutes")
            remove("mediumRewardMinutes")
            remove("hardRewardMinutes")
            remove("easyPenaltyMinutes")
            remove("mediumPenaltyMinutes")
            remove("hardPenaltyMinutes")
            remove("minUnlockMinutes")
        }
        val decoded = QuizSessionCodec.decodeConfig(legacy) ?: error("config should decode")
        assertEquals(1, decoded.easyRewardMinutes)
        assertEquals(2, decoded.mediumRewardMinutes)
        assertEquals(5, decoded.hardRewardMinutes)
        assertEquals(0, decoded.easyPenaltyMinutes)
        assertEquals(0, decoded.mediumPenaltyMinutes)
        assertEquals(0, decoded.hardPenaltyMinutes)
        assertEquals(0, decoded.minUnlockMinutes)
    }

    @Test
    fun legacyCloudConfigOmitsDifficultyScoring() {
        val config = QuizConfig(
            easyRewardMinutes = 7,
            minUnlockMinutes = 12,
        )
        val wire = QuizSessionCodec.encodeLegacyConfig(config)
        assertEquals(false, wire.has("easyRewardMinutes"))
        assertEquals(false, wire.has("easyPenaltyMinutes"))
        assertEquals(false, wire.has("minUnlockMinutes"))
        assertEquals(5, wire.getInt("minutesPerQuestion"))
    }

    @Test
    fun rejectsOutOfRangeV5ScoringConfig() {
        val base = QuizSessionCodec.encodeConfig(QuizConfig())
        for ((field, value) in listOf(
            "easyRewardMinutes" to QUIZ_MAX_DIFFICULTY_MINUTES + 1,
            "mediumRewardMinutes" to -1,
            "hardPenaltyMinutes" to QUIZ_MAX_DIFFICULTY_MINUTES + 1,
            "minUnlockMinutes" to QUIZ_MAX_UNLOCK_MINUTES + 1,
        )) {
            val config = JSONObject(base.toString()).put(field, value)
            assertEquals(null, QuizSessionCodec.decodeConfig(config))
        }
    }

    @Test
    fun v5RoundDoesNotRequireMinimumCorrectCountToFitTheRound() {
        val run = QuizRun(
            startedAt = now,
            startedDate = "2025-10-09",
            deadlineAt = now + 60_000,
        )
        val source = session(
            status = QuizSessionStatus.RUNNING,
            run = run,
            config = QuizConfig(minCorrectCount = 10),
        )
        val decoded = QuizSessionCodec.decode(QuizSessionCodec.encode(source))
        assertTrue(decoded is QuizDecodeResult.Success)
    }

    @Test
    fun roundTripsTheMaximumQuestionRound() {
        val items = (1..QUIZ_MAX_ITEMS).map { index ->
            item.copy(questionId = "q_" + index.toString().padStart(7, '0'))
        }
        val source = session(
            items = items,
            config = QuizConfig(pullCount = QUIZ_MAX_PULL_COUNT),
        )
        val decoded = QuizSessionCodec.decode(QuizSessionCodec.encode(source))
        assertTrue(decoded is QuizDecodeResult.Success)
        assertEquals(QUIZ_MAX_ITEMS, (decoded as QuizDecodeResult.Success).session.items.size)
    }

    @Test
    fun engineConfigMapsOnlyEngineFields() {
        val config = QuizConfig(
            defaultTimeLimitSec = 90,
            maxEarnedMinutes = 45,
            answerDisplaySec = 25,
            shuffleOptions = false,
            pullCount = 6,
            minutesPerQuestion = 4,
        )
        val engine = QuizEngineConfig.from(config)
        assertEquals(6, engine.pullCount)
        assertEquals(90, engine.defaultTimeLimitSec)
        assertEquals(25, engine.answerDisplaySec)
        assertEquals(4, engine.minutesPerQuestion)
        assertEquals(false, engine.shuffleOptions)
        val restored = engine.toQuizConfig(legacy = config)
        assertEquals(4, restored.minutesPerQuestion)
        assertEquals(4, restored.minutesPerPoint)
        assertEquals(1, restored.pointsPerQuestion)
        assertEquals(45, restored.maxEarnedMinutes)
    }

    private fun readAloudItem(
        spec: QuizReadAloudSpec = QuizReadAloudSpec(
            phonetic = "/ˈæpəl/",
            meaning = "苹果",
            passScore = 90,
            maxRecordSec = 12,
        ),
    ) = QuizItem(
        questionId = "q_read_aloud",
        prompt = "apple",
        options = emptyList(),
        answerIndex = -1,
        explanation = "",
        subject = "english",
        grade = "g4",
        difficulty = "easy",
        timeLimitSec = 20,
        recommendedTimeSec = 14,
        answerKind = QuizAnswerKind.READ_ALOUD,
        presentation = QuizPresentation.READ_ALOUD,
        readAloud = spec,
    )

    @Test
    fun readAloudItemUsesItsOwnWireShapeWithoutChoiceAnswers() {
        val source = readAloudItem()
        val wire = QuizSessionCodec.encodeItem(source)
        assertEquals("read_aloud", wire.getString("type"))
        assertEquals("read_aloud", wire.getString("presentation"))
        assertEquals(0, wire.getJSONArray("options").length())
        assertTrue(!wire.has("answerIndex"))
        val spec = wire.getJSONObject("readAloud")
        assertEquals(90, spec.getInt("passScore"))
        assertEquals(12, spec.getInt("maxRecordSec"))
        assertEquals(source, QuizSessionCodec.decodeItem(wire.toString()))
    }

    @Test
    fun readAloudSentenceDifficultyRoundTripsAndUnknownDifficultyIsRejected() {
        val sentence = readAloudItem(
            spec = QuizReadAloudSpec(
                phonetic = "",
                meaning = "我坐公交车去上学。",
                passScore = 80,
                maxRecordSec = 20,
            ),
        ).copy(
            prompt = "I go to school by bus",
            difficulty = "hard",
            timeLimitSec = 30,
            recommendedTimeSec = 27,
        )
        val wire = QuizSessionCodec.encodeItem(sentence)
        assertEquals("hard", wire.getString("difficulty"))
        assertEquals(sentence, QuizSessionCodec.decodeItem(wire.toString()))
        wire.put("difficulty", "extreme")
        assertNull(QuizSessionCodec.decodeItem(wire.toString()))
    }

    @Test
    fun readAloudSubmissionCarriesAScoreInsteadOfSelectedOptions() {
        val readAloud = readAloudItem()
        val run = QuizRun(
            startedAt = now,
            startedDate = "2025-10-09",
            index = 1,
            correctCount = 0,
            earnedPoints = 0,
            deadlineAt = now + 20_000,
            submissions = listOf(
                QuizSubmission(
                    questionId = readAloud.questionId,
                    selectedIndex = null,
                    correct = false,
                    timedOut = false,
                    answeredAt = now + 1_000,
                    score = 61,
                ),
            ),
        )
        val source = session(
            status = QuizSessionStatus.RUNNING,
            items = listOf(readAloud),
            run = run,
        )
        val encoded = QuizSessionCodec.encode(source)
        val submission = JSONObject(encoded)
            .getJSONObject("run")
            .getJSONArray("submissions")
            .getJSONObject(0)
        assertEquals(61, submission.getInt("score"))
        val decoded = QuizSessionCodec.decode(encoded)
        assertTrue(decoded is QuizDecodeResult.Success)
        assertEquals(source, (decoded as QuizDecodeResult.Success).session)
    }

    @Test
    fun readAloudWithoutItsSpecIsRejected() {
        val wire = JSONObject(
            """
            {
              "questionId":"q_broken",
              "prompt":"apple",
              "options":[],
              "answerIndex":-1,
              "type":"read_aloud",
              "presentation":"read_aloud",
              "timeLimitSec":20,
              "recommendedTimeSec":14
            }
            """.trimIndent(),
        )
        assertNull(QuizSessionCodec.decodeItem(wire.toString()))
    }

    @Test
    fun readAloudSubmissionScoreMustMatchItsThreshold() {
        val readAloud = readAloudItem()
        val wrongMarking = QuizRun(
            startedAt = now,
            startedDate = "2025-10-09",
            index = 1,
            correctCount = 1,
            earnedPoints = 1,
            deadlineAt = now + 20_000,
            submissions = listOf(
                QuizSubmission(
                    questionId = readAloud.questionId,
                    selectedIndex = null,
                    correct = true,
                    timedOut = false,
                    answeredAt = now + 1_000,
                    score = 61,
                ),
            ),
        )
        val decoded = QuizSessionCodec.decode(
            QuizSessionCodec.encode(
                session(
                    status = QuizSessionStatus.RUNNING,
                    items = listOf(readAloud),
                    run = wrongMarking,
                ),
            ),
        )
        assertTrue(decoded is QuizDecodeResult.Failure)
    }

    private fun dictationItem(
        spec: QuizDictationSpec = QuizDictationSpec(
            phonetic = "/tiː ʃɜːt/",
            meaning = "T恤衫",
            wordPhonetics = listOf("/tiː ʃɜːt/"),
        ),
    ) = QuizItem(
        questionId = "q_dictation1",
        prompt = "T-shirt",
        options = emptyList(),
        answerIndex = -1,
        explanation = "",
        subject = "english",
        grade = "g4",
        difficulty = "medium",
        timeLimitSec = QuizDictationTiming.MEDIUM_SEC,
        recommendedTimeSec = QuizDictationTiming.MEDIUM_SEC,
        answerKind = QuizAnswerKind.DICTATION,
        presentation = QuizPresentation.DICTATION,
        dictation = spec,
    )

    @Test
    fun dictationItemUsesItsOwnWireShapeWithoutChoiceAnswers() {
        val source = dictationItem()
        val wire = QuizSessionCodec.encodeItem(source)
        assertEquals("dictation", wire.getString("type"))
        assertEquals("dictation", wire.getString("presentation"))
        assertEquals(0, wire.getJSONArray("options").length())
        assertTrue(!wire.has("answerIndex"))
        assertTrue(!wire.has("readAloud"))
        assertEquals("/tiː ʃɜːt/", wire.getJSONObject("dictation").getString("phonetic"))
        assertEquals(
            listOf("/tiː ʃɜːt/"),
            wire.getJSONObject("dictation").getJSONArray("wordPhonetics").let { array ->
                (0 until array.length()).map { array.getString(it) }
            },
        )
        assertEquals(source, QuizSessionCodec.decodeItem(wire.toString()))
    }

    @Test
    fun remoteDictationWithholdsTheSpellingUntilTheServerJudges() {
        val remote = dictationItem().copy(
            prompt = "",
            answerKnown = false,
            serverJudged = true,
        )
        val wire = QuizSessionCodec.encodeItem(remote)
        assertEquals("", wire.getString("prompt"))
        assertEquals("dictation", wire.getString("type"))
        assertEquals("dictation", wire.getString("presentation"))
        assertEquals(false, wire.getBoolean("answerKnown"))
        assertTrue(wire.getBoolean("serverJudged"))
        assertTrue(!wire.has("answerIndex"))
        assertTrue(!wire.has("readAloud"))
        assertEquals("/tiː ʃɜːt/", wire.getJSONObject("dictation").getString("phonetic"))
        assertEquals(remote, QuizSessionCodec.decodeItem(wire.toString()))

        // A revealed dictation must carry the spelling again.
        val revealed = JSONObject(wire.toString()).apply { put("answerKnown", true) }
        assertNull(QuizSessionCodec.decodeItem(revealed.toString()))

        // Withholding the answer requires the server to own the verdict.
        val unjudged = JSONObject(wire.toString()).apply { put("serverJudged", false) }
        assertNull(QuizSessionCodec.decodeItem(unjudged.toString()))
    }

    @Test
    fun remoteDictationRequiresItsCloudRunAndRoundTripsInsideIt() {
        val remote = dictationItem().copy(
            prompt = "",
            answerKnown = false,
            serverJudged = true,
        )
        val local = session(items = listOf(remote))
        assertTrue(QuizSessionCodec.decode(QuizSessionCodec.encode(local)) is QuizDecodeResult.Failure)

        val source = local.copy(
            cloudRunUid = "run_abc12345",
            cloudRunToken = "token_abc123",
            cloudRunTokenExpiresAt = now + 600_000,
            cloudRunRequest = JSONObject().put("levelId", "cloud:11"),
        )
        val decoded = QuizSessionCodec.decode(QuizSessionCodec.encode(source))
        assertTrue(decoded is QuizDecodeResult.Success)
        val restored = (decoded as QuizDecodeResult.Success).session
        assertEquals("run_abc12345", restored.cloudRunUid)
        assertEquals(listOf(remote), restored.items)
    }

    @Test
    fun dictationRejectsMissingSpecBadPromptAndEmptyMeaning() {
        val noSpec = JSONObject(QuizSessionCodec.encodeItem(dictationItem()).toString())
            .apply { remove("dictation") }
        assertNull(QuizSessionCodec.decodeItem(noSpec.toString()))

        val badPrompt = JSONObject(QuizSessionCodec.encodeItem(dictationItem()).toString())
            .apply { put("prompt", "苹果") }
        assertNull(QuizSessionCodec.decodeItem(badPrompt.toString()))

        val noMeaning = JSONObject(QuizSessionCodec.encodeItem(dictationItem()).toString())
            .apply { getJSONObject("dictation").remove("meaning") }
        assertNull(QuizSessionCodec.decodeItem(noMeaning.toString()))

        val wrongLanguage = JSONObject(QuizSessionCodec.encodeItem(dictationItem()).toString())
            .apply { getJSONObject("dictation").put("language", "zh") }
        assertNull(QuizSessionCodec.decodeItem(wrongLanguage.toString()))

        // Per-word hints are optional, but present data must be non-blank
        // strings aligned with the words that own letter slots.
        val blankHint = JSONObject(QuizSessionCodec.encodeItem(dictationItem()).toString())
            .apply { getJSONObject("dictation").put("wordPhonetics", JSONArray().put(" ")) }
        assertNull(QuizSessionCodec.decodeItem(blankHint.toString()))

        val shiftedHints = JSONObject(QuizSessionCodec.encodeItem(dictationItem()).toString())
            .apply {
                getJSONObject("dictation").put(
                    "wordPhonetics",
                    JSONArray().put("/a/").put("/b/"),
                )
            }
        assertNull(QuizSessionCodec.decodeItem(shiftedHints.toString()))
    }

    @Test
    fun dictationSubmissionRoundTripsItsTypedLetters() {
        val dictation = dictationItem()
        val run = QuizRun(
            startedAt = now,
            startedDate = "2025-10-09",
            index = 1,
            correctCount = 1,
            earnedPoints = 1,
            deadlineAt = now + 20_000,
            submissions = listOf(
                QuizSubmission(
                    questionId = dictation.questionId,
                    selectedIndex = null,
                    correct = true,
                    timedOut = false,
                    answeredAt = now + 1_000,
                    textAnswer = "tshirt",
                ),
            ),
        )
        val source = session(
            status = QuizSessionStatus.RUNNING,
            items = listOf(dictation),
            run = run,
        )
        val encoded = QuizSessionCodec.encode(source)
        val submission = JSONObject(encoded)
            .getJSONObject("run")
            .getJSONArray("submissions")
            .getJSONObject(0)
        assertEquals("tshirt", submission.getString("textAnswer"))
        val decoded = QuizSessionCodec.decode(encoded)
        assertTrue(decoded is QuizDecodeResult.Success)
        assertEquals(source, (decoded as QuizDecodeResult.Success).session)
    }

    @Test
    fun dictationSubmissionMustMatchItsSpellingAndTimeoutMustBeWrong() {
        val dictation = dictationItem()
        fun run(
            correct: Boolean,
            timedOut: Boolean,
            textAnswer: String,
        ) = QuizRun(
            startedAt = now,
            startedDate = "2025-10-09",
            index = 1,
            correctCount = if (correct) 1 else 0,
            earnedPoints = if (correct) 1 else 0,
            deadlineAt = now + 20_000,
            submissions = listOf(
                QuizSubmission(
                    questionId = dictation.questionId,
                    selectedIndex = null,
                    correct = correct,
                    timedOut = timedOut,
                    answeredAt = now + 1_000,
                    textAnswer = textAnswer,
                ),
            ),
        )
        val wrongMarking = session(
            status = QuizSessionStatus.RUNNING,
            items = listOf(dictation),
            run = run(correct = true, timedOut = false, textAnswer = "tshrit"),
        )
        assertTrue(QuizSessionCodec.decode(QuizSessionCodec.encode(wrongMarking)) is QuizDecodeResult.Failure)
        val timedOutCorrect = session(
            status = QuizSessionStatus.RUNNING,
            items = listOf(dictation),
            run = run(correct = true, timedOut = true, textAnswer = "tshirt"),
        )
        assertTrue(QuizSessionCodec.decode(QuizSessionCodec.encode(timedOutCorrect)) is QuizDecodeResult.Failure)
    }

    @Test
    fun choiceSubmissionRejectsTextAnswer() {
        val run = QuizRun(
            startedAt = now,
            startedDate = "2025-10-09",
            index = 1,
            correctCount = 1,
            earnedPoints = 1,
            deadlineAt = now + 20_000,
            submissions = listOf(
                QuizSubmission(
                    questionId = item.questionId,
                    selectedIndex = item.answerIndex,
                    correct = true,
                    timedOut = false,
                    answeredAt = now + 1_000,
                    textAnswer = "eight",
                ),
            ),
        )
        val source = session(status = QuizSessionStatus.RUNNING, run = run)
        assertTrue(QuizSessionCodec.decode(QuizSessionCodec.encode(source)) is QuizDecodeResult.Failure)
    }

    @Test
    fun sourceConfigRoundTripsAndRejectsUnknownSource() {
        val config = QuizSourceConfig(
            enabled = false,
            source = QuizSource.CLOUD,
            configVersion = 7,
            localVersion = 3,
            updatedAt = now,
        )
        assertEquals(config, QuizSourceConfig.decode(config.encode().toString()))
        assertNull(QuizSourceConfig.decode(null))
        val unknown = JSONObject().put("source", "remote")
        assertEquals(null, QuizSourceConfig.decode(unknown.toString()))
    }

}
