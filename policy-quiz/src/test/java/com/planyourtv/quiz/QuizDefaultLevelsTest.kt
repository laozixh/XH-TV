package com.planyourtv.quiz

import com.planyourtv.policy.TvStore
import com.planyourtv.policy.quiz.CourseOrigin
import com.planyourtv.policy.quiz.QuizAnswerScope
import com.planyourtv.policy.quiz.QuizConfig
import com.planyourtv.policy.quiz.QuizConfigDocument
import com.planyourtv.policy.quiz.QuizLevel
import com.planyourtv.policy.quiz.QuizLevelPackage
import com.planyourtv.policy.quiz.QuizPackageSource
import com.planyourtv.policy.quiz.QuizTypeFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The starter levels are only useful if the local bank can actually fill them.
 * These tests pin both halves: the scope fields a new profile receives, and the
 * shipped English bank rows that answer those filters.
 */
@RunWith(RobolectricTestRunner::class)
class QuizDefaultLevelsTest {
    private val now = 1_760_000_000_000L
    private val testDb = "quiz_default_levels_test.db"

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
    fun dictationStarterIsBuiltOnEveryShell() {
        val starters = QuizDefaultLevels.starters(readAloudSupported = false)
        assertEquals(listOf(QuizDefaultLevels.DICTATION_LEVEL_ID), starters.map { it.id })

        val level = starters.single()
        assertEquals(QuizDefaultLevels.DICTATION_LEVEL_NAME, level.name)
        assertTrue(level.enabled)
        assertEquals(2, level.sources.size)
        assertEquals(listOf(1, 2), level.sources.map { (it as QuizPackageSource.Course).scope.semester })
        level.sources.forEach { source ->
            val course = source as QuizPackageSource.Course
            assertEquals(QuizTypeFilter.DICTATION, course.answerKind)
            assertEquals(CourseOrigin.PRESET, course.origin)
            assertEquals(4, course.scope.grade)
            assertEquals("ENGLISH", course.scope.subject)
            assertEquals("PEP", course.scope.textbook)
            assertEquals("REVIEW", course.scope.scopeType)
            assertNull(course.scope.unitNo)
            assertNull(course.scope.difficulty)
        }
    }

    @Test
    fun readAloudStarterIsOnlyBuiltWhenTheShellCanScoreIt() {
        val starters = QuizDefaultLevels.starters(readAloudSupported = true)
        assertEquals(
            listOf(
                QuizDefaultLevels.DICTATION_LEVEL_ID,
                QuizDefaultLevels.READ_ALOUD_LEVEL_ID,
            ),
            starters.map { it.id },
        )
        val readAloud = starters.last()
        assertEquals(QuizDefaultLevels.READ_ALOUD_LEVEL_NAME, readAloud.name)
        assertTrue(
            readAloud.sources.all {
                it is QuizPackageSource.Course && it.answerKind == QuizTypeFilter.READ_ALOUD
            },
        )
    }

    @Test
    fun markerAppendsStartersAfterTheLevelsTheProfileAlreadyHas() {
        val legacy = QuizLevel.create(
            QuizAnswerScope.create(
                grade = 4,
                semester = 1,
                subject = "MATH",
                textbook = "BUBIAN",
                scopeType = "MIDTERM",
                unitNo = null,
                difficulty = null,
            )!!,
            name = "数学",
            id = "lvl-legacy",
        )!!
        val base = QuizLevelPackageStore.migrate(listOf(legacy), emptyList(), null)
        val marked = QuizDefaultLevels.markDocument(document(), readAloudSupported = true)

        val packages = QuizDefaultLevels.appendTo(marked, base)
        assertEquals(base.size + 2, packages.size)
        assertEquals(base, packages.take(base.size))
        assertEquals(
            listOf(
                QuizDefaultLevels.DICTATION_LEVEL_ID,
                QuizDefaultLevels.READ_ALOUD_LEVEL_ID,
            ),
            packages.drop(base.size).map { it.id },
        )
        // A second pass over the same output never duplicates a starter.
        assertEquals(packages, QuizDefaultLevels.appendTo(marked, packages))
    }

    @Test
    fun anExistingDocumentWithoutTheMarkerKeepsItsLevels() {
        val plain = document()
        assertTrue(QuizDefaultLevels.appendTo(plain, emptyList()).isEmpty())

        val marker = QuizDefaultLevels.markDocument(plain, readAloudSupported = false)
        val local = marker.extensions.getJSONObject("local")
        assertTrue(local.has(QuizDefaultLevels.MARKER_KEY))
        assertFalse(local.getJSONObject(QuizDefaultLevels.MARKER_KEY).getBoolean("readAloud"))
        // Marking is idempotent; a persisted document is never re-marked.
        assertEquals(marker.etag, QuizDefaultLevels.markDocument(marker, true).etag)
    }

    @Test
    fun shippedEnglishBankFillsEveryStarterSource() {
        val context = RuntimeEnvironment.getApplication()
        assertTrue(QuizSeedBank.installDictation(context) > 0)
        assertTrue(QuizSeedBank.installReadAloud(context) > 0)

        val pull = QuizConfig().pullCount
        QuizDefaultLevels.starters(readAloudSupported = true).forEach { level ->
            val availability = QuizQuestionCache.packageAvailability(level, nowMs = now)
            assertEquals(level.sources.size, availability.sourceCounts.size)
            availability.sourceCounts.forEachIndexed { index, count ->
                assertTrue(
                    "${level.name} source $index has no answerable questions",
                    count >= pull,
                )
            }
        }
    }

    private fun document(): QuizConfigDocument = QuizLocalConfigDocument.create(
        installId = "test-install-id",
        nowMs = now,
        config = QuizConfig(),
        legacyAnswerDisplaySec = 3,
        levels = emptyList(),
        migrated = false,
    )
}