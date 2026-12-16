package com.planyourtv.quiz

import com.planyourtv.policy.TvStore
import com.planyourtv.policy.quiz.QuizAnswerScope
import com.planyourtv.policy.quiz.QuizConfig
import com.planyourtv.policy.quiz.QuizConfigDocument
import com.planyourtv.policy.quiz.QuizDifficultySeconds
import com.planyourtv.policy.quiz.QuizFeedbackRules
import com.planyourtv.policy.quiz.QuizLevel
import com.planyourtv.policy.quiz.QuizReward
import com.planyourtv.policy.quiz.QuizRewardProfile
import com.planyourtv.policy.quiz.QuizRewardProfiles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The old form cannot express weekday/weekend profiles, feedback rules or
 * unknown extension fields. Saving from it must apply only what it shows and
 * keep everything else, otherwise a cached page silently erases JSON settings.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class QuizLegacyConfigAdapterTest {
    @Before
    fun setUp() {
        QuizHostHolder.install(QuizTestHost)
        TvStore.init(RuntimeEnvironment.getApplication())
    }

    @Test
    fun oldFormSaveKeepsProfilesFeedbackAndUnknownExtensions() {
        val current = currentDocument()
        val weekend = requireNotNull(current.reward.profiles.weekend)

        val saved = QuizLegacyConfigAdapter.apply(
            current = current,
            config = legacyConfig(),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = false,
            levels = null,
        )

        // Only the default profile is projected from the old minute fields.
        assertEquals(60, saved.reward.profiles.default?.correctSeconds?.easy)
        assertEquals(1800, saved.reward.profiles.default?.maxEarnedSeconds)
        assertEquals(current.reward.profiles.weekday, saved.reward.profiles.weekday)
        assertEquals(weekend, saved.reward.profiles.weekend)
        // Feedback the old form never sent stays untouched.
        assertEquals(5, saved.rules.feedback.extraHoldSec)
        assertEquals(20, saved.rules.feedback.answerRevealSec)
        assertTrue(saved.rules.feedback.autoNext)
        // Unknown extension fields survive; the legacy echo is not rewritten.
        assertEquals(1, saved.extensions.getJSONObject("cloud").getInt("keep"))
        assertEquals(9, saved.extensions.getJSONObject("local").getInt("legacyAnswerDisplaySec"))
    }

    @Test
    fun explicitFeedbackFieldsOverrideOnlyThemselves() {
        val saved = QuizLegacyConfigAdapter.apply(
            current = currentDocument(),
            config = legacyConfig(),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(extraHoldSec = 7),
            hasAnswerDisplaySec = false,
            levels = null,
        )

        assertEquals(7, saved.rules.feedback.extraHoldSec)
        assertEquals(20, saved.rules.feedback.answerRevealSec)
        assertTrue(saved.rules.feedback.autoNext)
    }

    @Test
    fun answerDisplaySecOnlyUpdatesTheLegacyEcho() {
        val config = legacyConfig().copy(answerDisplaySec = 12)

        val saved = QuizLegacyConfigAdapter.apply(
            current = currentDocument(),
            config = config,
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = true,
            levels = null,
        )

        assertEquals(12, saved.extensions.getJSONObject("local").getInt("legacyAnswerDisplaySec"))
        assertEquals(5, saved.rules.feedback.extraHoldSec)
    }

    @Test
    fun extraPracticeFlagIsTriState() {
        val untouched = QuizLegacyConfigAdapter.apply(
            current = currentDocument(),
            config = legacyConfig(),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = false,
            levels = null,
        )
        assertTrue(untouched.rules.extraPractice.enabled)

        // A cached page that predates the switch sends no field and must not
        // change the parent's setting by saving the rest of the form.
        val kept = QuizLegacyConfigAdapter.apply(
            current = untouched,
            config = legacyConfig(),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = false,
            levels = null,
        )
        assertTrue(kept.rules.extraPractice.enabled)

        val disabled = QuizLegacyConfigAdapter.apply(
            current = kept,
            config = legacyConfig(),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = false,
            levels = null,
            extraPracticeEnabled = false,
        )
        assertTrue(!disabled.rules.extraPractice.enabled)

        val enabled = QuizLegacyConfigAdapter.apply(
            current = disabled,
            config = legacyConfig(),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = false,
            levels = null,
            extraPracticeEnabled = true,
        )
        assertTrue(enabled.rules.extraPractice.enabled)
    }

    @Test
    fun showPinyinIsTriStateAndMarksTheChoiceAsConfigured() {
        // Saving before the switch existed (or from a member it does not apply
        // to) leaves the QCD value and the local marker untouched.
        val untouched = QuizLegacyConfigAdapter.apply(
            current = currentDocument(),
            config = legacyConfig(),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = false,
            levels = null,
        )
        assertTrue(!untouched.rules.showPinyin)
        assertTrue(!untouched.extensions.getJSONObject("local").has("pinyinConfigured"))

        val disabled = QuizLegacyConfigAdapter.apply(
            current = untouched,
            config = legacyConfig(),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = false,
            levels = null,
            showPinyin = false,
        )
        assertTrue(!disabled.rules.showPinyin)
        assertTrue(disabled.extensions.getJSONObject("local").getBoolean("pinyinConfigured"))

        val enabled = QuizLegacyConfigAdapter.apply(
            current = disabled,
            config = legacyConfig(),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = false,
            levels = null,
            showPinyin = true,
        )
        assertTrue(enabled.rules.showPinyin)
        assertTrue(enabled.extensions.getJSONObject("local").getBoolean("pinyinConfigured"))
    }

    @Test
    fun exactSecondsOverrideKeepsSubMinuteRewards() {
        val current = currentDocument()
        val weekend = requireNotNull(current.reward.profiles.weekend)

        val saved = QuizLegacyConfigAdapter.apply(
            current = current,
            config = legacyConfig(),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = false,
            levels = null,
            scoringSeconds = QuizLegacyConfigAdapter.ScoringSecondsOverride(
                correct = QuizDifficultySeconds(easy = 90, medium = 150, hard = 240),
                penalty = QuizDifficultySeconds(easy = 5, medium = 15, hard = 25),
            ),
        )

        // Sub-minute seconds reach the QCD verbatim; the legacy minutes are not
        // re-read once the page sent the exact values.
        assertEquals(90, saved.reward.profiles.default?.correctSeconds?.easy)
        assertEquals(150, saved.reward.profiles.default?.correctSeconds?.medium)
        assertEquals(240, saved.reward.profiles.default?.correctSeconds?.hard)
        assertEquals(5, saved.reward.profiles.default?.penaltySeconds?.easy)
        assertEquals(15, saved.reward.profiles.default?.penaltySeconds?.medium)
        assertEquals(25, saved.reward.profiles.default?.penaltySeconds?.hard)
        // Cap and unlock threshold stay on the legacy minute fields.
        assertEquals(1800, saved.reward.profiles.default?.maxEarnedSeconds)
        assertEquals(600, saved.reward.profiles.default?.minUnlockSeconds)
        // Everything the form cannot express is still preserved.
        assertEquals(current.reward.profiles.weekday, saved.reward.profiles.weekday)
        assertEquals(weekend, saved.reward.profiles.weekend)
        assertEquals(1, saved.extensions.getJSONObject("cloud").getInt("keep"))
    }

    @Test
    fun cachedPageWithoutSecondsStillUsesMinutes() {
        // A page cached before the unit switch sends only the minute fields;
        // that save keeps the minute conversion instead of inventing seconds.
        val saved = QuizLegacyConfigAdapter.apply(
            current = currentDocument(),
            config = legacyConfig().copy(easyRewardMinutes = 1, mediumRewardMinutes = 2),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = false,
            levels = null,
            scoringSeconds = null,
        )

        assertEquals(60, saved.reward.profiles.default?.correctSeconds?.easy)
        assertEquals(120, saved.reward.profiles.default?.correctSeconds?.medium)
        assertEquals(300, saved.reward.profiles.default?.correctSeconds?.hard)
        assertEquals(60, saved.reward.profiles.default?.penaltySeconds?.medium)
    }

    @Test
    fun levelsAreRebuiltOnlyWhenTheFormSendsThem() {
        val kept = QuizLegacyConfigAdapter.apply(
            current = currentDocument(),
            config = legacyConfig(),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = false,
            levels = null,
        )
        assertEquals(1, kept.levels.size)
        assertEquals("local:lvl-old", kept.levels.first().levelId)

        val level = requireNotNull(QuizLevel.create(scope(), "新关卡", "lvl-new"))
        val replaced = QuizLegacyConfigAdapter.apply(
            current = currentDocument(),
            config = legacyConfig(),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = false,
            levels = listOf(level),
        )
        assertEquals(1, replaced.levels.size)
        assertEquals("local:lvl-new", replaced.levels.first().levelId)
        assertEquals(0, replaced.levels.first().sortNo)
    }

    @Test
    fun dictationHintCountIsTriState() {
        val current = currentDocument().let { base ->
            base.copy(rules = base.rules.copy(dictationHintLetters = 4))
        }

        // An old cached page carries no key: keep the parent's saved count.
        val untouched = QuizLegacyConfigAdapter.apply(
            current = current,
            config = legacyConfig(),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = false,
            levels = null,
        )
        assertEquals(4, untouched.rules.dictationHintLetters)

        // A new page can turn hints off (0), and an explicit 0 must apply.
        val off = QuizLegacyConfigAdapter.apply(
            current = current,
            config = legacyConfig(),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = false,
            levels = null,
            dictationHintLetters = 0,
        )
        assertEquals(0, off.rules.dictationHintLetters)

        val three = QuizLegacyConfigAdapter.apply(
            current = current,
            config = legacyConfig(),
            feedback = QuizLegacyConfigAdapter.FeedbackOverride(),
            hasAnswerDisplaySec = false,
            levels = null,
            dictationHintLetters = 3,
        )
        assertEquals(3, three.rules.dictationHintLetters)
    }

    private fun currentDocument(): QuizConfigDocument {
        val base = QuizLocalConfigDocument.create(
            installId = "test-install",
            nowMs = 1_760_000_000_000L,
            config = legacyConfig(),
            legacyAnswerDisplaySec = 9,
            levels = listOf(requireNotNull(QuizLevel.create(scope(), "旧关卡", "lvl-old"))),
            migrated = false,
        )
        return QuizLocalConfigDocument.withContentHashes(
            base.copy(
                rules = base.rules.copy(
                    feedback = QuizFeedbackRules(extraHoldSec = 5, answerRevealSec = 20, autoNext = true),
                ),
                reward = QuizReward(
                    profiles = QuizRewardProfiles(
                        default = profile(60, 120, 300),
                        weekday = profile(30, 60, 120),
                        weekend = profile(90, 150, 330),
                    ),
                ),
                extensions = JSONObject()
                    .put("cloud", JSONObject().put("keep", 1))
                    .put("local", JSONObject().put("legacyAnswerDisplaySec", 9)),
            ),
        )
    }

    private fun legacyConfig(): QuizConfig = QuizConfig(
        pullCount = 8,
        defaultTimeLimitSec = 45,
        maxEarnedMinutes = 30,
        easyRewardMinutes = 1,
        mediumRewardMinutes = 2,
        hardRewardMinutes = 5,
        easyPenaltyMinutes = 0,
        mediumPenaltyMinutes = 1,
        hardPenaltyMinutes = 2,
        minUnlockMinutes = 10,
    )

    private fun scope(): QuizAnswerScope = requireNotNull(
        QuizAnswerScope.create(
            grade = 3,
            semester = 1,
            subject = "MATH",
            textbook = "XINANDA",
            scopeType = "UNIT",
            unitNo = 1,
            difficulty = "EASY",
        ),
    )

    private fun profile(easy: Int, medium: Int, hard: Int): QuizRewardProfile = QuizRewardProfile(
        correctSeconds = QuizDifficultySeconds(easy, medium, hard),
        penaltySeconds = QuizDifficultySeconds(5, 10, 20),
        maxEarnedSeconds = 1800,
        minUnlockSeconds = 600,
    )
}
