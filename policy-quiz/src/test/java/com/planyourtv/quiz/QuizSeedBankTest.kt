package com.planyourtv.quiz

import android.content.Context
import com.planyourtv.policy.TvStore
import com.planyourtv.policy.quiz.QuizAnswerKind
import com.planyourtv.policy.quiz.QuizAnswerScope
import com.planyourtv.policy.quiz.QuizCurriculum
import com.planyourtv.policy.quiz.QuizPresentation
import com.planyourtv.policy.quiz.QuizPresetBank
import com.planyourtv.policy.quiz.QuizSessionCodec
import com.planyourtv.policy.quiz.QuizTypeFilter
import com.planyourtv.quiz.QuizQuestionCache
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class QuizSeedBankTest {
    private val now = 1_760_000_000_000L
    private val testDb = "quiz_seed_bank_test.db"

    private fun itemJson(id: String, prompt: String = "Question $id", answerIndex: Int = 0) = """
        {
          "questionId": "$id",
          "prompt": "$prompt",
          "options": ["A", "B", "C", "D"],
          "answerIndex": $answerIndex,
          "explanation": "Because.",
          "subject": "数学",
          "grade": "小学一年级",
          "difficulty": "easy",
          "points": 1,
          "timeLimitSec": 60,
          "recommendedTimeSec": 60
        }
    """.trimIndent()

    private fun multiItemJson(
        id: String,
        answerIndices: String = "0, 2",
        prompt: String = "Which animals are mammals?",
    ) = """
        {
          "questionId": "$id",
          "prompt": "$prompt",
          "options": ["whale", "penguin", "bat", "carp"],
          "type": "multiple",
          "presentation": "choice",
          "answerIndices": [$answerIndices],
          "explanation": "Whales and bats are mammals.",
          "subject": "science",
          "grade": "g1",
          "difficulty": "easy",
          "points": 1,
          "timeLimitSec": 60,
          "recommendedTimeSec": 60
        }
    """.trimIndent()

    private fun readAloudItemJson(id: String, prompt: String = "apple") = """
        {
          "questionId": "$id",
          "prompt": "$prompt",
          "options": [],
          "explanation": "Unit 1 · Making friends · 苹果",
          "subject": "英语",
          "grade": "三年级",
          "difficulty": "easy",
          "points": 1,
          "timeLimitSec": 15,
          "recommendedTimeSec": 15,
          "scopeGrade": 3,
          "scopeSemester": 1,
          "scopeSubject": "ENGLISH",
          "scopeTextbook": "PEP",
          "scopeType": "REVIEW",
          "type": "read_aloud",
          "presentation": "read_aloud",
          "readAloud": {
            "language": "en",
            "phonetic": "/ˈæpl/",
            "meaning": "苹果",
            "passScore": 90,
            "maxRecordSec": 8
          }
        }
    """.trimIndent()

    private fun bank(vararg items: String) = """{"items": [${items.joinToString(",")}]}"""

    private fun assetJson(context: Context, asset: String): JSONObject =
        context.assets.open(asset).bufferedReader().use { JSONObject(it.readText()) }

    private fun questionKinds(root: JSONObject): Pair<Int, Int> {
        val items = root.getJSONArray("items")
        var single = 0
        var multiple = 0
        for (index in 0 until items.length()) {
            val indices = items.getJSONObject(index).optJSONArray("answerIndices")
            if (indices == null || indices.length() < 2) single++ else multiple++
        }
        return single to multiple
    }

    private fun question(id: String) = requireNotNull(QuizSessionCodec.decodeItem(itemJson(id)))

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        QuizHostHolder.install(QuizTestHost)
        TvStore.init(context)
        QuizQuestionCache.initForTest(context, testDb)
        QuizQuestionCache.clearBank(QuizQuestionCache.LOCAL_SCOPE, QuizQuestionCache.ClearMode.ALL)
        QuizQuestionCache.releaseOrphans(null)
        QuizSeedBank.clearMarkerForTest()
    }

    @Test
    fun importAppendsItemsOnlyOnce() {
        val raw = bank(itemJson("seed-test-0001"), itemJson("seed-test-0002"))

        assertEquals(2, QuizSeedBank.importJson(raw, version = 1, nowMs = now))
        assertEquals(2, QuizQuestionCache.availableCount(nowMs = now))
        assertEquals(0, QuizSeedBank.importJson(raw, version = 1, nowMs = now))
        assertEquals(2, QuizQuestionCache.availableCount(nowMs = now))
    }

    @Test
    fun clearedBankIsNotResurrected() {
        val raw = bank(itemJson("seed-test-0003"), itemJson("seed-test-0004"))
        assertEquals(2, QuizSeedBank.importJson(raw, version = 1, nowMs = now))

        QuizQuestionCache.clearBank(QuizQuestionCache.LOCAL_SCOPE, QuizQuestionCache.ClearMode.ALL)

        assertEquals(0, QuizSeedBank.importJson(raw, version = 1, nowMs = now))
        assertEquals(0, QuizQuestionCache.availableCount(nowMs = now))
    }

    @Test
    fun newVersionReplacesBundledSeedRows() {
        assertEquals(
            1,
            QuizSeedBank.importJson(bank(itemJson("seed-test-0005")), version = 1, nowMs = now),
        )

        val v2 = bank(itemJson("seed-test-0005"), itemJson("seed-test-0006"))
        assertEquals(2, QuizSeedBank.importJson(v2, version = 2, nowMs = now))
        assertEquals(2, QuizQuestionCache.availableCount(nowMs = now))
    }

    @Test
    fun newVersionKeepsQuestionsGeneratedByTheUser() {
        assertEquals(
            1,
            QuizQuestionCache.appendLocalQuestions(
                "user-batch",
                listOf(question("user-test-0001")),
                now,
            ).appended,
        )
        assertEquals(
            1,
            QuizSeedBank.importJson(bank(itemJson("seed-test-0010")), version = 1, nowMs = now),
        )

        assertEquals(
            1,
            QuizSeedBank.importJson(bank(itemJson("seed-test-0011")), version = 2, nowMs = now),
        )
        assertEquals(2, QuizQuestionCache.availableCount(nowMs = now))
        val ids = QuizQuestionCache.listBank(QuizQuestionCache.LOCAL_SCOPE, "all", nowMs = now)
            .map { it.question.questionId }
            .toSet()
        assertEquals(setOf("user-test-0001", "seed-test-0011"), ids)
    }

    @Test
    fun multipleChoiceBankUsesItsOwnSeedTag() {
        assertEquals(
            1,
            QuizSeedBank.importJson(bank(itemJson("seed-test-0030")), version = 1, nowMs = now),
        )
        assertEquals(
            1,
            QuizSeedBank.importMultiJson(
                bank(multiItemJson("seed-multi-test-0031")),
                version = 1,
                nowMs = now,
            ),
        )
        assertEquals(2, QuizQuestionCache.availableCount(nowMs = now))

        // Replacing the single-choice bank must not delete multiple-choice rows.
        assertEquals(
            1,
            QuizSeedBank.importJson(bank(itemJson("seed-test-0032")), version = 2, nowMs = now),
        )
        assertEquals(2, QuizQuestionCache.availableCount(nowMs = now))
        var kinds = QuizQuestionCache.listBank(QuizQuestionCache.LOCAL_SCOPE, "all", nowMs = now)
            .associate { it.question.questionId to it.question.answerKind }
        assertEquals(QuizAnswerKind.SINGLE, kinds["seed-test-0032"])
        assertEquals(QuizAnswerKind.MULTIPLE, kinds["seed-multi-test-0031"])

        // Replacing the multiple-choice bank must not delete single-choice rows.
        assertEquals(
            1,
            QuizSeedBank.importMultiJson(
                bank(multiItemJson("seed-multi-test-0033")),
                version = 2,
                nowMs = now,
            ),
        )
        assertEquals(2, QuizQuestionCache.availableCount(nowMs = now))
        kinds = QuizQuestionCache.listBank(QuizQuestionCache.LOCAL_SCOPE, "all", nowMs = now)
            .associate { it.question.questionId to it.question.answerKind }
        assertEquals(QuizAnswerKind.SINGLE, kinds["seed-test-0032"])
        assertEquals(QuizAnswerKind.MULTIPLE, kinds["seed-multi-test-0033"])
    }

    @Test
    fun multipleChoiceImportKeepsTheAnswerSet() {
        assertEquals(
            1,
            QuizSeedBank.importMultiJson(
                bank(multiItemJson("seed-multi-test-0040")),
                version = 1,
                nowMs = now,
            ),
        )
        assertEquals(
            0,
            QuizSeedBank.importMultiJson(
                bank(multiItemJson("seed-multi-test-0040")),
                version = 1,
                nowMs = now,
            ),
        )

        val item = QuizQuestionCache.listBank(QuizQuestionCache.LOCAL_SCOPE, "all", nowMs = now)
            .single()
            .question
        assertEquals(QuizAnswerKind.MULTIPLE, item.answerKind)
        assertEquals(listOf(0, 2), item.answerIndices)
        assertEquals(0, item.answerIndex)
    }

    @Test
    fun readAloudBankUsesItsOwnTagAndLeavesChoiceBanksAlone() {
        assertEquals(
            1,
            QuizSeedBank.importJson(bank(itemJson("seed-test-0060")), version = 1, nowMs = now),
        )
        assertEquals(
            1,
            QuizSeedBank.importReadAloudJson(
                bank(readAloudItemJson("seed-ra-test-0061")),
                version = 1,
                nowMs = now,
            ),
        )
        // Mixed means every drawable kind, so the count includes the read-aloud
        // row just like the typed count does.
        assertEquals(2, QuizQuestionCache.availableCount(nowMs = now))
        assertEquals(
            1,
            QuizQuestionCache.availableCount(nowMs = now, answerKind = QuizTypeFilter.READ_ALOUD),
        )

        // A newer read-aloud bank replaces only its own rows.
        assertEquals(
            1,
            QuizSeedBank.importReadAloudJson(
                bank(readAloudItemJson("seed-ra-test-0062", prompt = "pear")),
                version = 2,
                nowMs = now,
            ),
        )
        assertEquals(2, QuizQuestionCache.availableCount(nowMs = now))
        assertEquals(
            1,
            QuizQuestionCache.availableCount(nowMs = now, answerKind = QuizTypeFilter.READ_ALOUD),
        )
        val ids = QuizQuestionCache.listAllBank(QuizQuestionCache.LOCAL_SCOPE, nowMs = now)
            .map { it.question.questionId }
            .toSet()
        assertEquals(setOf("seed-test-0060", "seed-ra-test-0062"), ids)
    }

    @Test
    fun dictationBankDerivesFromReadAloudRowsAndKeepsItsOwnTag() {
        assertEquals(
            1,
            QuizSeedBank.importReadAloudJson(
                bank(readAloudItemJson("ra-test-0061")),
                version = 1,
                nowMs = now,
            ),
        )
        assertEquals(
            1,
            QuizSeedBank.importDictationJson(
                bank(readAloudItemJson("ra-test-0061")),
                version = 1,
                nowMs = now,
            ),
        )
        // The marker makes a repeat import a no-op.
        assertEquals(
            0,
            QuizSeedBank.importDictationJson(
                bank(readAloudItemJson("ra-test-0061")),
                version = 1,
                nowMs = now,
            ),
        )

        val dictation = QuizQuestionCache.listAllBank(QuizQuestionCache.LOCAL_SCOPE, nowMs = now)
            .single { it.question.answerKind == QuizAnswerKind.DICTATION }
        assertEquals("rd-test-0061", dictation.question.questionId)
        assertEquals("apple", dictation.question.prompt)
        assertEquals(-1, dictation.question.answerIndex)
        assertTrue(dictation.question.options.isEmpty())
        assertEquals(null, dictation.question.readAloud)
        assertEquals("/ˈæpl/", dictation.question.dictation?.phonetic)
        assertEquals("苹果", dictation.question.dictation?.meaning)
        assertEquals(30, dictation.question.timeLimitSec)
        assertEquals(30, dictation.question.recommendedTimeSec)
        assertTrue(dictation.sourceRef.orEmpty().startsWith("local:preset-dict-v1:"))

        // Mixed counts every drawable kind: the read-aloud row plus its
        // derived dictation row.
        assertEquals(2, QuizQuestionCache.availableCount(nowMs = now))
        assertEquals(
            1,
            QuizQuestionCache.availableCount(nowMs = now, answerKind = QuizTypeFilter.READ_ALOUD),
        )
        assertEquals(
            1,
            QuizQuestionCache.availableCount(nowMs = now, answerKind = QuizTypeFilter.DICTATION),
        )

        // A newer version replaces only the derived rows; the read-aloud row
        // and its identity survive.
        assertEquals(
            1,
            QuizSeedBank.importDictationJson(
                bank(readAloudItemJson("ra-test-0061", prompt = "pear")),
                version = 2,
                nowMs = now,
            ),
        )
        val rows = QuizQuestionCache.listAllBank(QuizQuestionCache.LOCAL_SCOPE, nowMs = now)
        assertEquals(
            setOf("ra-test-0061", "rd-test-0061"),
            rows.map { it.question.questionId }.toSet(),
        )
        assertEquals(
            "pear",
            rows.single { it.question.isDictation }.question.prompt,
        )
    }

    @Test
    fun dictationDerivationSkipsRowsItCannotSpell() {
        assertEquals(
            0,
            QuizSeedBank.importDictationJson(
                bank(
                    readAloudItemJson("ra-test-0062", prompt = "apple1"),
                    itemJson("seed-test-0063"),
                ),
                version = 1,
                nowMs = now,
            ),
        )
        assertEquals(
            0,
            QuizQuestionCache.availableCount(nowMs = now, answerKind = QuizTypeFilter.DICTATION),
        )
        // Nothing usable leaves the marker unset so a later start retries.
        assertEquals(
            1,
            QuizSeedBank.importDictationJson(
                bank(readAloudItemJson("ra-test-0064", prompt = "pear")),
                version = 1,
                nowMs = now,
            ),
        )
    }

    @Test
    fun shippedReadAloudAssetInstallsTheWholeDictationBank() {
        val context = RuntimeEnvironment.getApplication()
        val root = assetJson(context, "quiz/read_aloud_bank.json")
        val expected = root.getJSONArray("items").length()
        assertTrue(expected > 0)

        assertEquals(expected, QuizSeedBank.installDictation(context))
        // The marker makes a repeat install a no-op, never a duplicate bank.
        assertEquals(0, QuizSeedBank.installDictation(context))

        assertEquals(
            expected,
            QuizQuestionCache.availableCount(nowMs = now, answerKind = QuizTypeFilter.DICTATION),
        )
        // A shell that never ran installReadAloud imports no read-aloud rows,
        // even though the asset they derive from is the same file. The
        // mixed count still sees every derived dictation row.
        assertEquals(expected, QuizQuestionCache.availableCount(nowMs = now))
        assertEquals(
            0,
            QuizQuestionCache.availableCount(nowMs = now, answerKind = QuizTypeFilter.READ_ALOUD),
        )

        val row = QuizQuestionCache.listAllBank(QuizQuestionCache.LOCAL_SCOPE, nowMs = now)
            .first { it.question.isDictation }
        assertEquals(QuizAnswerKind.DICTATION, row.question.answerKind)
        assertEquals(QuizPresentation.DICTATION, row.question.presentation)
        assertNotNull(row.question.dictation)
        assertEquals(null, row.question.readAloud)
        assertTrue(row.sourceRef.orEmpty().startsWith("local:preset-dict-v2:"))
    }

    @Test
    fun shippedParentFunAssetImportsAsItsOwnPresetBank() {
        val context = RuntimeEnvironment.getApplication()
        val root = assetJson(context, "quiz/parent_fun_bank.json")
        val expected = root.optInt("count", 0)
        assertTrue(expected > 0)
        val kinds = questionKinds(root)
        assertEquals(expected, kinds.first + kinds.second)

        assertEquals(expected, QuizSeedBank.installParentFun(context))
        assertEquals(0, QuizSeedBank.installParentFun(context))

        // Life rows are public and unscoped, so they are countable as one bank
        // but can never be drawn by a curriculum course source.
        val preset = QuizQuestionCache.bankCounts(
            QuizQuestionCache.LOCAL_SCOPE,
            nowMs = now,
            presetBank = QuizPresetBank.PARENT_LIFE,
        )
        assertEquals(expected, preset.total)
        assertEquals(expected, preset.unused)
        assertEquals(expected, QuizQuestionCache.availableCount(nowMs = now))

        val courseScope = QuizAnswerScope.create(
            grade = 4,
            semester = 1,
            subject = "MATH",
            textbook = "BUBIAN",
            scopeType = "MIDTERM",
            unitNo = null,
            difficulty = null,
        )!!
        assertEquals(0, QuizQuestionCache.availableCount(nowMs = now, answerScope = courseScope))

        val items = QuizQuestionCache.listAllBank(QuizQuestionCache.LOCAL_SCOPE, nowMs = now)
            .map { it.question }
        assertEquals(expected, items.size)
        assertEquals(kinds.first, items.count { it.answerKind == QuizAnswerKind.SINGLE })
        assertEquals(kinds.second, items.count { it.answerKind == QuizAnswerKind.MULTIPLE })
    }

    @Test
    fun freshInstallDefaultsToMidtermScope() {
        val prefs = QuizStudyProfile.current()

        assertNotNull(prefs)
        assertEquals("MIDTERM", prefs!!.optString("scope"))
        assertEquals(4, prefs.optInt("grade"))
        assertEquals("MATH", prefs.optString("subject"))
    }

    @Test
    fun invalidItemsAreSkipped() {
        val raw = bank(itemJson("seed-test-0007"), itemJson("seed-test-0008", answerIndex = 9))

        assertEquals(1, QuizSeedBank.importJson(raw, version = 1, nowMs = now))
        assertEquals(1, QuizQuestionCache.availableCount(nowMs = now))
    }

    @Test
    fun emptyBankDoesNotSetTheMarker() {
        assertEquals(0, QuizSeedBank.importJson("""{"items": []}""", version = 1, nowMs = now))

        // A later start with a valid asset must still be able to import.
        val raw = bank(itemJson("seed-test-0009"))
        assertEquals(1, QuizSeedBank.importJson(raw, version = 1, nowMs = now))
    }

    @Test
    fun brokenNewBankKeepsThePreviousSeedBank() {
        assertEquals(
            1,
            QuizSeedBank.importJson(bank(itemJson("seed-test-0020")), version = 1, nowMs = now),
        )

        // Streaming import has already deleted the old rows by the time the
        // second item turns out to be truncated; the transaction must roll back.
        val broken = """{"items": [${itemJson("seed-test-0021")}, {"questionId": "seed-test-0022""""
        assertEquals(0, QuizSeedBank.importJson(broken, version = 2, nowMs = now))

        val ids = QuizQuestionCache.listBank(QuizQuestionCache.LOCAL_SCOPE, "all", nowMs = now)
            .map { it.question.questionId }
            .toSet()
        assertEquals(setOf("seed-test-0020"), ids)

        // The marker stayed unset, so a later valid asset can still import.
        assertEquals(
            1,
            QuizSeedBank.importJson(bank(itemJson("seed-test-0022")), version = 2, nowMs = now),
        )
    }

    @Test
    fun unusableNewBankKeepsThePreviousSeedBank() {
        assertEquals(
            1,
            QuizSeedBank.importJson(bank(itemJson("seed-test-0023")), version = 1, nowMs = now),
        )

        val invalid = bank(itemJson("seed-test-0024", answerIndex = 9))
        assertEquals(0, QuizSeedBank.importJson(invalid, version = 2, nowMs = now))
        assertEquals(1, QuizQuestionCache.availableCount(nowMs = now))
    }

    @Test
    fun shippedAssetImportsCleanly() {
        val context = RuntimeEnvironment.getApplication()
        val root = assetJson(context, "quiz/seed_bank.json")
        val expected = root.optInt("count", 0)
        assertTrue(expected > 0)

        assertEquals(expected, QuizSeedBank.installSingle(context))
        assertEquals(expected, QuizQuestionCache.availableCount(nowMs = now))
        assertEquals(0, QuizSeedBank.installSingle(context))
        assertBundledScopes(root, expected)
    }

    @Test
    fun shippedMultiAssetImportsCleanlyWhenBundled() {
        val context = RuntimeEnvironment.getApplication()
        val bundled = context.assets.list("quiz")?.contains("seed_bank_multi.json") == true
        assumeTrue("seed_bank_multi.json is generated separately", bundled)

        val expected = assetJson(context, "quiz/seed_bank_multi.json").optInt("count", 0)
        assertTrue(expected > 0)

        assertEquals(expected, QuizSeedBank.installMulti(context))
        assertEquals(expected, QuizQuestionCache.availableCount(nowMs = now))
        assertEquals(0, QuizSeedBank.installMulti(context))

        // listBank is paged (default 50); this test needs the whole bank.
        val items = QuizQuestionCache.listAllBank(QuizQuestionCache.LOCAL_SCOPE, nowMs = now)
            .map { it.question }
        assertEquals(expected, items.size)
        assertTrue(items.all { it.answerKind == QuizAnswerKind.MULTIPLE })
        assertTrue(items.all { it.answerIndices.size in 2..3 })
        assertEveryBundledScopeHasItems()
    }

    private fun bundledScopes(): List<Pair<String, QuizAnswerScope>> {
        val curriculum = requireNotNull(QuizCurriculum.current())
        val scopes = ArrayList<Pair<String, QuizAnswerScope>>()
        for (grade in 1..9) {
            for (subject in curriculum.subjectIds()) {
                if (subject == QuizAnswerScope.SUBJECT_ALL) continue
                val textbook = curriculum.defaultTextbook(grade, subject) ?: continue
                val scope = QuizAnswerScope.create(
                    grade = grade,
                    semester = 1,
                    subject = subject,
                    textbook = textbook,
                    scopeType = "MIDTERM",
                    unitNo = null,
                    difficulty = null,
                ) ?: continue
                scopes += "$grade/$subject/$textbook" to scope
            }
        }
        for (grade in 1..6) {
            val scope = QuizAnswerScope.create(
                grade = grade,
                semester = 1,
                subject = "MATH",
                textbook = "XINANDA",
                scopeType = "MIDTERM",
                unitNo = null,
                difficulty = null,
            ) ?: continue
            scopes += "XINANDA $grade/MATH" to scope
        }
        return scopes
    }

    private fun assertBundledScopes(root: JSONObject, expectedTotal: Int) {
        val scopes = bundledScopes()
        assertEquals(55, scopes.size)
        val expectedByScope = scopeCounts(root)
        assertEquals(expectedTotal, expectedByScope.values.sum())
        assertEquals(scopes.map { it.first }.toSet(), expectedByScope.keys)
        for ((label, scope) in scopes) {
            val expected = expectedByScope.getValue(label)
            assertTrue("$label has no questions", expected > 0)
            assertEquals(
                label,
                expected,
                QuizQuestionCache.availableCount(nowMs = now, answerScope = scope),
            )
        }
    }

    private fun scopeCounts(root: JSONObject): Map<String, Int> {
        val items = root.getJSONArray("items")
        val counts = HashMap<String, Int>()
        for (index in 0 until items.length()) {
            val item = items.getJSONObject(index)
            val grade = item.getInt("scopeGrade")
            val subject = item.getString("scopeSubject")
            val textbook = item.getString("scopeTextbook")
            val label = if (textbook == "XINANDA") {
                "XINANDA $grade/$subject"
            } else {
                "$grade/$subject/$textbook"
            }
            counts[label] = (counts[label] ?: 0) + 1
        }
        return counts
    }

    private fun assertEveryBundledScopeHasItems() {
        val scopes = bundledScopes()
        assertEquals(55, scopes.size)
        for ((label, scope) in scopes) {
            assertTrue(
                "$label has no multiple-choice questions",
                QuizQuestionCache.availableCount(nowMs = now, answerScope = scope) > 0,
            )
        }
    }
}
