package com.planyourtv.policy.quiz

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuizLevelPackageTest {
    private fun scope(subject: String = "CHINESE", unitNo: Int = 2) = QuizAnswerScope.create(
        grade = 4,
        semester = 1,
        subject = subject,
        textbook = "BUBIAN",
        scopeType = "UNIT",
        unitNo = unitNo,
        difficulty = null,
    )!!

    private fun course(
        subject: String = "CHINESE",
        unitNo: Int = 2,
        kind: QuizTypeFilter = QuizTypeFilter.ANY,
    ) = QuizPackageSource.Course(scope(subject, unitNo), kind)

    @Test
    fun roundTripsMixedSourcesAndTypeFilters() {
        val levels = listOf(
            QuizLevelPackage(
                id = "lvl-a",
                name = "语文数学错题",
                sources = listOf(
                    course("CHINESE", 2, QuizTypeFilter.SINGLE),
                    course("MATH", 1, QuizTypeFilter.MULTIPLE),
                    QuizPackageSource.Collection("col-a"),
                    QuizPackageSource.WrongReview,
                ),
            ),
            QuizLevelPackage(
                id = "wrong-legacy",
                name = "",
                sources = listOf(QuizPackageSource.WrongReview),
            ),
        )
        assertEquals(levels, QuizLevelPackage.parseList(QuizLevelPackage.encodeList(levels)))

        val encoded = levels.first().encode().getJSONArray("sources")
        assertEquals("course", encoded.getJSONObject(0).getString("type"))
        assertEquals("single", encoded.getJSONObject(0).getString("answerKind"))
        assertEquals("multiple", encoded.getJSONObject(1).getString("answerKind"))
    }

    @Test
    fun enabledDefaultsToTrueAndPausedLevelsRoundTrip() {
        val legacy = JSONObject()
            .put("id", "lvl-legacy")
            .put("sources", JSONArray().put(JSONObject().put("type", "wrong")))
        assertTrue(QuizLevelPackage.parse(legacy)!!.enabled)

        val paused = QuizLevelPackage(
            id = "lvl-paused",
            name = "复习",
            sources = listOf(QuizPackageSource.WrongReview),
            enabled = false,
        )
        val parsed = QuizLevelPackage.parse(paused.encode())!!
        assertFalse(parsed.enabled)
        assertEquals(paused, parsed)

        // A malformed value must not silently resume a paused level.
        assertNull(QuizLevelPackage.parse(paused.encode().put("enabled", "false")))
    }

    @Test
    fun missingTypeFilterMeansMixedAndUnknownValuesAreRejected() {
        val json = JSONObject()
            .put("id", "lvl-a")
            .put(
                "sources",
                JSONArray().put(
                    JSONObject()
                        .put("type", "course")
                        .put("scope", scope().encode()),
                ),
            )
        assertEquals(
            QuizTypeFilter.ANY,
            (QuizLevelPackage.parse(json)!!.sources.single() as QuizPackageSource.Course).answerKind,
        )

        json.getJSONArray("sources").getJSONObject(0).put("answerKind", "essay")
        assertNull(QuizLevelPackage.parse(json))
    }

    @Test
    fun sameScopeCanAppearWithDifferentTypeFiltersButNotTwiceWithTheSame() {
        val mixed = QuizLevelPackage.create(
            listOf(
                course(kind = QuizTypeFilter.SINGLE),
                course(kind = QuizTypeFilter.MULTIPLE),
                course(kind = QuizTypeFilter.ANY),
            ),
        )
        assertNotNull(mixed)

        val duplicate = QuizLevelPackage.create(
            listOf(course(kind = QuizTypeFilter.SINGLE), course(kind = QuizTypeFilter.SINGLE)),
        )
        assertNull(duplicate)
        assertEquals(
            SourceIssue.DUPLICATE_COURSE,
            QuizLevelPackage.sourceIssue(
                listOf(course(kind = QuizTypeFilter.SINGLE), course(kind = QuizTypeFilter.SINGLE)),
            ),
        )
    }

    @Test
    fun missingOriginMeansAllAndExplicitOriginsRoundTrip() {
        val json = JSONObject()
            .put("id", "lvl-a")
            .put(
                "sources",
                JSONArray().put(
                    JSONObject()
                        .put("type", "course")
                        .put("scope", scope().encode()),
                ),
            )
        assertEquals(
            CourseOrigin.ALL,
            (QuizLevelPackage.parse(json)!!.sources.single() as QuizPackageSource.Course).origin,
        )

        val preset = QuizPackageSource.Course(scope(), QuizTypeFilter.ANY, CourseOrigin.PRESET)
        val ai = QuizPackageSource.Course(scope(), QuizTypeFilter.ANY, CourseOrigin.AI)
        val encoded = QuizLevelPackage("lvl-b", "", listOf(preset, ai)).encode()
        val sources = encoded.getJSONArray("sources")
        assertEquals("preset", sources.getJSONObject(0).getString("origin"))
        assertEquals("ai", sources.getJSONObject(1).getString("origin"))
        assertEquals(
            listOf(preset, ai),
            QuizLevelPackage.parse(encoded)!!.sources,
        )

        // A legacy source keeps the combined behavior and writes no field.
        val legacy = QuizPackageSource.Course(scope())
        assertFalse(
            QuizLevelPackage("lvl-c", "", listOf(legacy)).encode()
                .getJSONArray("sources").getJSONObject(0).has("origin"),
        )

        json.getJSONArray("sources").getJSONObject(0).put("origin", "cloud")
        assertNull(QuizLevelPackage.parse(json))
    }

    @Test
    fun sameScopeCanAppearWithDifferentOriginsButNotTwiceWithTheSame() {
        val preset = QuizPackageSource.Course(scope(), QuizTypeFilter.ANY, CourseOrigin.PRESET)
        val ai = QuizPackageSource.Course(scope(), QuizTypeFilter.ANY, CourseOrigin.AI)
        assertNotNull(QuizLevelPackage.create(listOf(preset, ai)))
        assertEquals(
            SourceIssue.DUPLICATE_COURSE,
            QuizLevelPackage.sourceIssue(listOf(preset, preset)),
        )
    }

    @Test
    fun presetBankSourceRoundTripsAndRejectsUnknownBanks() {
        val preset = QuizPackageSource.Preset(QuizPresetBank.PARENT_LIFE)
        val level = QuizLevelPackage("lvl-life", "生活常识", listOf(preset))
        val encoded = level.encode()
        val source = encoded.getJSONArray("sources").getJSONObject(0)
        assertEquals("preset", source.getString("type"))
        assertEquals("parent-life", source.getString("bankId"))
        assertEquals(level, QuizLevelPackage.parse(encoded))

        assertNull(
            QuizLevelPackage.parseSource(
                JSONObject().put("type", "preset").put("bankId", "parent-fun"),
            ),
        )
        assertEquals(
            SourceIssue.DUPLICATE_PRESET,
            QuizLevelPackage.sourceIssue(listOf(preset, preset)),
        )
        assertNull(QuizLevelPackage.create(listOf(preset, preset)))
    }

    private fun englishReview(
        semester: Int = 1,
        category: ReadAloudCategory = ReadAloudCategory.ANY,
        passScore: Int = QUIZ_DEFAULT_READ_ALOUD_PASS_SCORE,
    ) = QuizPackageSource.Course(
        scope = QuizAnswerScope.create(
            grade = 4,
            semester = semester,
            subject = "ENGLISH",
            textbook = "PEP",
            scopeType = "REVIEW",
            unitNo = null,
            difficulty = null,
        )!!,
        answerKind = QuizTypeFilter.READ_ALOUD,
        origin = CourseOrigin.PRESET,
        readAloudCategory = category,
        readAloudPassScore = passScore,
    )

    @Test
    fun readAloudSourcesRoundTripCategoryAndThreshold() {
        val word = englishReview(category = ReadAloudCategory.WORD, passScore = 85)
        val encoded = QuizLevelPackage("lvl-ra", "英语朗读", listOf(word)).encode()
        val source = encoded.getJSONArray("sources").getJSONObject(0)
        assertEquals("read_aloud", source.getString("answerKind"))
        assertEquals("word", source.getString("readAloudCategory"))
        assertEquals(85, source.getInt("readAloudPassScore"))
        assertEquals(
            QuizLevelPackage("lvl-ra", "英语朗读", listOf(word)),
            QuizLevelPackage.parse(encoded),
        )
        assertEquals("EASY", word.queryScope.difficulty)
        // The sentence lane maps to the cached HARD difficulty that AI
        // generation writes for full sentences.
        assertEquals("HARD", englishReview(category = ReadAloudCategory.SENTENCE).queryScope.difficulty)

        // The threshold is not part of the dedupe key; only the pool shape is.
        val samePoolOtherScore = word.copy(readAloudPassScore = 95)
        assertEquals(QuizLevelPackage.courseKey(word), QuizLevelPackage.courseKey(samePoolOtherScore))
        assertEquals(
            SourceIssue.DUPLICATE_COURSE,
            QuizLevelPackage.sourceIssue(listOf(word, samePoolOtherScore)),
        )
    }

    @Test
    fun readAloudSourceShapeIsValidated() {
        val phrase = englishReview(category = ReadAloudCategory.PHRASE)
        assertNotNull(QuizLevelPackage.create(listOf(phrase)))
        assertEquals("MEDIUM", phrase.queryScope.difficulty)
        assertNull(englishReview().queryScope.difficulty)
        // New sources use the ordinary difficulty filter; the category stays
        // ANY and the AI prompt owns the word/phrase/sentence mapping.
        val easyReview = englishReview().copy(
            scope = englishReview().scope.copy(difficulty = "EASY"),
        )
        assertEquals("EASY", easyReview.queryScope.difficulty)
        assertNotNull(QuizLevelPackage.create(listOf(easyReview)))
        // A legacy category and a normal difficulty are ambiguous.
        assertEquals(
            SourceIssue.INVALID_READ_ALOUD,
            QuizLevelPackage.sourceIssue(
                listOf(
                    englishReview(category = ReadAloudCategory.WORD).copy(
                        scope = englishReview().scope.copy(difficulty = "EASY"),
                    ),
                ),
            ),
        )

        assertNotNull(QuizLevelPackage.create(listOf(englishReview())))
        // The preset bank ships words and phrases; AI generation adds all
        // three widths to the same pool, so every origin may draw it.
        assertNotNull(
            QuizLevelPackage.create(listOf(englishReview().copy(origin = CourseOrigin.AI))),
        )
        assertEquals(
            SourceIssue.INVALID_READ_ALOUD,
            QuizLevelPackage.sourceIssue(
                listOf(englishReview().copy(readAloudPassScore = 49)),
            ),
        )

        val chinese = QuizPackageSource.Course(
            scope = scope("CHINESE"),
            answerKind = QuizTypeFilter.READ_ALOUD,
            origin = CourseOrigin.PRESET,
        )
        assertEquals(SourceIssue.INVALID_READ_ALOUD, QuizLevelPackage.sourceIssue(listOf(chinese)))

        // Any English textbook the curriculum supports is available; the source
        // no longer has to be the PEP review pool.
        assertNotNull(
            QuizLevelPackage.create(
                listOf(
                    englishReview().copy(
                        scope = englishReview().scope.copy(textbook = "YILIN"),
                    ),
                ),
            ),
        )
        // The level editor offers "all textbooks" for every grade; a primary
        // English scope must stay saveable even though the per-grade textbook
        // list has no explicit ALL entry (the bank treats it as a wildcard).
        assertNotNull(
            QuizLevelPackage.create(
                listOf(
                    englishReview().copy(
                        scope = englishReview().scope.copy(textbook = "ALL"),
                    ),
                ),
            ),
        )
        // A single unit is a valid read-aloud range too, independent of the
        // dictation flow; the difficulty is the ordinary bank filter.
        assertNotNull(
            QuizLevelPackage.create(
                listOf(
                    englishReview().copy(
                        scope = QuizAnswerScope.create(
                            grade = 4,
                            semester = 1,
                            subject = "ENGLISH",
                            textbook = "PEP",
                            scopeType = "UNIT",
                            unitNo = 1,
                            difficulty = null,
                        )!!,
                    ),
                ),
            ),
        )
        val otherTextbook = englishReview().copy(
            scope = englishReview().scope.copy(textbook = "WYSXX"),
        )
        assertEquals(
            SourceIssue.INVALID_READ_ALOUD,
            QuizLevelPackage.sourceIssue(listOf(otherTextbook)),
        )

        // Non-read-aloud sources must not carry read-aloud settings.
        assertEquals(
            SourceIssue.INVALID_READ_ALOUD,
            QuizLevelPackage.sourceIssue(
                listOf(course().copy(readAloudPassScore = 80)),
            ),
        )
    }

    @Test
    fun missingReadAloudFieldsDefaultAndMalformedValuesRejectTheLevel() {
        val json = QuizLevelPackage("lvl-ra", "英语朗读", listOf(englishReview())).encode()
        val source = json.getJSONArray("sources").getJSONObject(0)
        source.remove("readAloudCategory")
        source.remove("readAloudPassScore")
        val parsed = QuizLevelPackage.parse(json)!!.sources.single() as QuizPackageSource.Course
        assertEquals(ReadAloudCategory.ANY, parsed.readAloudCategory)
        assertEquals(QUIZ_DEFAULT_READ_ALOUD_PASS_SCORE, parsed.readAloudPassScore)

        source.put("readAloudPassScore", 101)
        assertNull(QuizLevelPackage.parse(json))
        source.put("readAloudPassScore", 90.5)
        assertNull(QuizLevelPackage.parse(json))
        source.put("readAloudPassScore", "90")
        assertNull(QuizLevelPackage.parse(json))
        source.put("readAloudPassScore", 90)
        source.put("readAloudCategory", "paragraph")
        assertNull(QuizLevelPackage.parse(json))
        source.put("readAloudCategory", "sentence")
        assertEquals(
            ReadAloudCategory.SENTENCE,
            (QuizLevelPackage.parse(json)!!.sources.single() as QuizPackageSource.Course)
                .readAloudCategory,
        )

        // Old clients do not know READ_ALOUD; the field must be explicit only
        // for read-aloud sources so choice wire stays byte-for-byte unchanged.
        val choice = QuizPackageSource.Course(scope(), QuizTypeFilter.SINGLE)
        val choiceWire = QuizLevelPackage("lvl-c", "", listOf(choice)).encode()
            .getJSONArray("sources").getJSONObject(0)
        assertFalse(choiceWire.has("readAloudCategory"))
        assertFalse(choiceWire.has("readAloudPassScore"))
    }

    private fun englishDictation(
        category: ReadAloudCategory = ReadAloudCategory.ANY,
        semester: Int = 1,
    ) = QuizPackageSource.Course(
        scope = QuizAnswerScope.create(
            grade = 4,
            semester = semester,
            subject = "ENGLISH",
            textbook = "PEP",
            scopeType = "REVIEW",
            unitNo = null,
            difficulty = null,
        )!!,
        answerKind = QuizTypeFilter.DICTATION,
        origin = CourseOrigin.PRESET,
        dictationCategory = category,
    )

    @Test
    fun dictationSourcesRoundTripCategoryAndPoolWidth() {
        val word = englishDictation(ReadAloudCategory.WORD)
        val encoded = QuizLevelPackage("lvl-dict", "英语听写", listOf(word)).encode()
        val source = encoded.getJSONArray("sources").getJSONObject(0)
        assertEquals("dictation", source.getString("answerKind"))
        assertEquals("word", source.getString("dictationCategory"))
        assertFalse(source.has("readAloudCategory"))
        assertFalse(source.has("readAloudPassScore"))
        assertEquals(
            QuizLevelPackage("lvl-dict", "英语听写", listOf(word)),
            QuizLevelPackage.parse(encoded),
        )

        assertEquals("EASY", word.queryScope.difficulty)
        assertEquals(
            "MEDIUM",
            englishDictation(ReadAloudCategory.PHRASE).queryScope.difficulty,
        )
        assertEquals(
            "HARD",
            englishDictation(ReadAloudCategory.SENTENCE).queryScope.difficulty,
        )
        assertNull(englishDictation().queryScope.difficulty)
        // New dictation sources use the ordinary difficulty filter too.
        val easyDictation = englishDictation().copy(
            scope = englishDictation().scope.copy(difficulty = "EASY"),
        )
        assertEquals("EASY", easyDictation.queryScope.difficulty)
        assertNotNull(QuizLevelPackage.create(listOf(easyDictation)))

        // Different pool widths are different sources; the same width and the
        // same origin is a duplicate regardless of threshold-like fields.
        assertNotNull(
            QuizLevelPackage.create(
                listOf(word, englishDictation(ReadAloudCategory.PHRASE)),
            ),
        )
        assertEquals(
            SourceIssue.DUPLICATE_COURSE,
            QuizLevelPackage.sourceIssue(listOf(word, englishDictation(ReadAloudCategory.WORD))),
        )
    }

    @Test
    fun dictationSourceShapeIsValidated() {
        assertNotNull(QuizLevelPackage.create(listOf(englishDictation(ReadAloudCategory.PHRASE))))
        assertNotNull(QuizLevelPackage.create(listOf(englishDictation())))
        assertNotNull(
            QuizLevelPackage.create(
                listOf(englishDictation().copy(origin = CourseOrigin.AI)),
            ),
        )
        // The same scope may host read-aloud and dictation side by side.
        assertNotNull(
            QuizLevelPackage.create(listOf(englishReview(), englishDictation())),
        )

        val chinese = QuizPackageSource.Course(
            scope = scope("CHINESE"),
            answerKind = QuizTypeFilter.DICTATION,
            origin = CourseOrigin.PRESET,
        )
        assertEquals(
            SourceIssue.INVALID_DICTATION,
            QuizLevelPackage.sourceIssue(listOf(chinese)),
        )
        // Any English textbook the curriculum supports is available; the
        // source no longer has to be the PEP review pool.
        assertNotNull(
            QuizLevelPackage.create(
                listOf(
                    englishDictation().copy(
                        scope = englishDictation().scope.copy(textbook = "YILIN"),
                    ),
                ),
            ),
        )
        assertNotNull(
            QuizLevelPackage.create(
                listOf(
                    englishDictation().copy(
                        scope = englishDictation().scope.copy(textbook = "ALL"),
                    ),
                ),
            ),
        )
        assertEquals(
            SourceIssue.INVALID_DICTATION,
            QuizLevelPackage.sourceIssue(
                listOf(
                    englishDictation().copy(
                        scope = englishDictation().scope.copy(textbook = "WYSXX"),
                    ),
                ),
            ),
        )
        // A single unit is a valid dictation range too; the difficulty is the
        // ordinary bank filter (the AI prompt owns the word/phrase/sentence
        // mapping).
        assertNotNull(
            QuizLevelPackage.create(
                listOf(
                    englishDictation(ReadAloudCategory.WORD).copy(
                        scope = QuizAnswerScope.create(
                            grade = 4,
                            semester = 1,
                            subject = "ENGLISH",
                            textbook = "PEP",
                            scopeType = "UNIT",
                            unitNo = 1,
                            difficulty = null,
                        )!!,
                    ),
                ),
            ),
        )
        val unitNormal = englishDictation().copy(
            scope = QuizAnswerScope.create(
                grade = 4,
                semester = 1,
                subject = "ENGLISH",
                textbook = "PEP",
                scopeType = "UNIT",
                unitNo = 1,
                difficulty = "EASY",
            )!!,
        )
        assertEquals("EASY", unitNormal.queryScope.difficulty)
        assertNotNull(QuizLevelPackage.create(listOf(unitNormal)))
        // A legacy category and a normal difficulty are ambiguous.
        assertEquals(
            SourceIssue.INVALID_DICTATION,
            QuizLevelPackage.sourceIssue(
                listOf(
                    englishDictation(ReadAloudCategory.WORD).copy(
                        scope = englishDictation().scope.copy(difficulty = "EASY"),
                    ),
                ),
            ),
        )
        // Dictation must not carry read-aloud settings or a read-aloud pool.
        assertEquals(
            SourceIssue.INVALID_DICTATION,
            QuizLevelPackage.sourceIssue(
                listOf(englishDictation().copy(readAloudPassScore = 80)),
            ),
        )
        assertEquals(
            SourceIssue.INVALID_DICTATION,
            QuizLevelPackage.sourceIssue(
                listOf(englishDictation().copy(readAloudCategory = ReadAloudCategory.WORD)),
            ),
        )
        // No other source may carry a dictation pool.
        assertEquals(
            SourceIssue.INVALID_DICTATION,
            QuizLevelPackage.sourceIssue(
                listOf(course().copy(dictationCategory = ReadAloudCategory.WORD)),
            ),
        )
    }

    @Test
    fun dictationWireIsExplicitAndStrict() {
        val json = QuizLevelPackage("lvl-dict", "英语听写", listOf(englishDictation())).encode()
        val source = json.getJSONArray("sources").getJSONObject(0)
        assertEquals("any", source.getString("dictationCategory"))
        source.remove("dictationCategory")
        assertEquals(
            ReadAloudCategory.ANY,
            (QuizLevelPackage.parse(json)!!.sources.single() as QuizPackageSource.Course)
                .dictationCategory,
        )

        source.put("dictationCategory", "paragraph")
        assertNull(QuizLevelPackage.parse(json))
        source.put("dictationCategory", "sentence")
        assertEquals(
            ReadAloudCategory.SENTENCE,
            (QuizLevelPackage.parse(json)!!.sources.single() as QuizPackageSource.Course)
                .dictationCategory,
        )

        // Choice wire stays byte-for-byte unchanged and rejects the field.
        val choice = QuizPackageSource.Course(scope(), QuizTypeFilter.SINGLE)
        val choiceWire = QuizLevelPackage("lvl-c", "", listOf(choice)).encode()
            .getJSONArray("sources").getJSONObject(0)
        assertFalse(choiceWire.has("dictationCategory"))
        choiceWire.put("dictationCategory", "word")
        assertNull(QuizLevelPackage.parse(JSONObject().put("id", "lvl-c").put(
            "sources",
            JSONArray().put(choiceWire),
        )))
    }

    @Test
    fun withoutDictationKeepsTheRemainingSources() {
        val mixed = QuizLevelPackage(
            "lvl-mixed",
            "混合",
            listOf(course(), englishDictation(ReadAloudCategory.WORD)),
        )
        val stripped = mixed.withoutDictation()!!
        assertEquals(listOf(course()), stripped.sources)
        assertEquals(mixed.id, stripped.id)
        assertEquals(mixed.name, stripped.name)
        assertNull(
            QuizLevelPackage("lvl-dict-only", "听写", listOf(englishDictation()))
                .withoutDictation(),
        )

        val choiceOnly = QuizLevelPackage("lvl-c", "", listOf(course()))
        assertEquals(choiceOnly, choiceOnly.withoutDictation())
    }

    @Test
    fun duplicateTagsAndWrongSourcesAreRejected() {
        assertEquals(
            SourceIssue.DUPLICATE_COLLECTION,
            QuizLevelPackage.sourceIssue(
                listOf(
                    QuizPackageSource.Collection("col-a"),
                    QuizPackageSource.Collection("col-a"),
                ),
            ),
        )
        assertEquals(
            SourceIssue.DUPLICATE_WRONG,
            QuizLevelPackage.sourceIssue(
                listOf(QuizPackageSource.WrongReview, QuizPackageSource.WrongReview),
            ),
        )
        assertEquals(
            SourceIssue.INVALID_COLLECTION,
            QuizLevelPackage.sourceIssue(listOf(QuizPackageSource.Collection("bad"))),
        )
    }

    @Test
    fun sourceListIsBoundedAndNeverEmpty() {
        assertEquals(SourceIssue.EMPTY, QuizLevelPackage.sourceIssue(emptyList()))
        val tooMany = (0..QuizLevelPackage.MAX_SOURCES).map {
            QuizPackageSource.Collection("col-$it")
        }
        assertEquals(SourceIssue.TOO_MANY, QuizLevelPackage.sourceIssue(tooMany))
        assertNull(
            QuizLevelPackage.sourceIssue(
                (0 until QuizLevelPackage.MAX_SOURCES).map {
                    QuizPackageSource.Collection("col-$it")
                },
            ),
        )
    }

    @Test
    fun parseListRejectsDuplicateIdsAndTooManyPackages() {
        val first = QuizLevelPackage("lvl-a", "", listOf(QuizPackageSource.WrongReview))
        val duplicate = QuizLevelPackage("lvl-a", "另一个", listOf(QuizPackageSource.WrongReview))
        assertNull(
            QuizLevelPackage.parseList(
                JSONArray().put(first.encode()).put(duplicate.encode()),
            ),
        )
        val many = JSONArray()
        repeat(QuizLevelPackage.MAX_LEVELS + 1) {
            many.put(QuizLevelPackage("lvl-$it", "", listOf(QuizPackageSource.WrongReview)).encode())
        }
        assertNull(QuizLevelPackage.parseList(many))
        assertTrue(QuizLevelPackage.parseList(many, max = Int.MAX_VALUE)!!.size == many.length())
    }

    @Test
    fun missingIdsAreAssignedAndMalformedIdsRejected() {
        val parsed = QuizLevelPackage.parse(
            JSONObject().put(
                "sources",
                JSONArray().put(JSONObject().put("type", "wrong")),
            ),
        )
        assertNotNull(parsed)
        assertNotNull(parsed!!.id)
        assertTrue(parsed.id.startsWith("lvl-"))

        assertNull(
            QuizLevelPackage.parse(
                JSONObject()
                    .put("id", "bad id")
                    .put("sources", JSONArray().put(JSONObject().put("type", "wrong"))),
            ),
        )
    }

    @Test
    fun nameKeepsTheLegacyTenCodePointLimit() {
        assertEquals("", QuizLevelPackage.normalizeName("   "))
        assertNull(QuizLevelPackage.normalizeName("一二三四五六七八九十一"))
    }
}
