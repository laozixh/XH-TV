package com.planyourtv.quiz

import android.util.Log
import com.planyourtv.policy.quiz.CourseOrigin
import com.planyourtv.policy.quiz.QuizAnswerScope
import com.planyourtv.policy.quiz.QuizConfigDocument
import com.planyourtv.policy.quiz.QuizLevelPackage
import com.planyourtv.policy.quiz.QuizPackageSource
import com.planyourtv.policy.quiz.QuizTypeFilter
import org.json.JSONObject

/**
 * The starter levels the first-install default child receives.
 *
 * Without them a brand-new local user opens the quiz wheel and is told to ask
 * a parent for a level. Both starters reuse the bundled English bank's own
 * scope fields — grade 4, PEP, REVIEW, one source per semester — so the
 * filters hit real rows (214 dictation / 214 read-aloud for the shipped bank)
 * instead of drawing an empty wheel. Read-aloud is phone-only: a TV shell has
 * no microphone or SOE scoring and never imports that pool.
 *
 * Only the default child of a data-empty install is marked; members added
 * later start clean (the starters are a first-run demo, not a household
 * policy), upgraded documents keep exactly their levels, and a parent's later
 * "delete all levels" is not resurrected: a present extension, even an empty
 * one, wins over the marker.
 */
object QuizDefaultLevels {
    private const val TAG = "QuizDefaultLevels"

    const val MARKER_KEY = "starterLevels"
    const val MARKER_VERSION = 1

    const val DICTATION_LEVEL_ID = "seed-en-dict-g4"
    const val DICTATION_LEVEL_NAME = "四年级英语听写"
    const val READ_ALOUD_LEVEL_ID = "seed-en-ra-g4"
    const val READ_ALOUD_LEVEL_NAME = "四年级英语朗读"

    // Same values as the shipped read_aloud_bank.json rows these levels draw.
    private const val GRADE = 4
    private const val SUBJECT = "ENGLISH"
    private const val TEXTBOOK = "PEP"
    private const val SCOPE_TYPE = "REVIEW"

    /** The enabled starter packages for a shell; empty when the curriculum cannot build them. */
    fun starters(readAloudSupported: Boolean): List<QuizLevelPackage> {
        val result = ArrayList<QuizLevelPackage>(2)
        packageOf(DICTATION_LEVEL_ID, DICTATION_LEVEL_NAME, QuizTypeFilter.DICTATION)
            ?.let(result::add)
        if (readAloudSupported) {
            packageOf(READ_ALOUD_LEVEL_ID, READ_ALOUD_LEVEL_NAME, QuizTypeFilter.READ_ALOUD)
                ?.let(result::add)
        }
        return result
    }

    /**
     * Marks a freshly created local document so its first package migration
     * appends the starters. Returns the document unchanged when it is already
     * marked; the caller must persist the returned document.
     */
    fun markDocument(
        document: QuizConfigDocument,
        readAloudSupported: Boolean,
    ): QuizConfigDocument {
        val extensions = JSONObject(document.extensions.toString())
        val local = extensions.optJSONObject("local")?.let { JSONObject(it.toString()) }
            ?: JSONObject()
        if (local.has(MARKER_KEY)) return document
        local.put(
            MARKER_KEY,
            JSONObject()
                .put("version", MARKER_VERSION)
                .put("readAloud", readAloudSupported),
        )
        extensions.put("local", local)
        return QuizLocalConfigDocument.withContentHashes(document.copy(extensions = extensions))
    }

    /**
     * Appends the starter packages when [document] carries the marker. Called
     * only while materializing an absent package extension; the ordering keeps
     * the legacy course levels first, matching what the parent already saw.
     */
    fun appendTo(
        document: QuizConfigDocument,
        packages: List<QuizLevelPackage>,
    ): List<QuizLevelPackage> {
        val marker = document.extensions.optJSONObject("local")
            ?.optJSONObject(MARKER_KEY)
            ?: return packages
        if (marker.optInt("version", -1) != MARKER_VERSION) return packages
        val room = QuizLevelPackage.MAX_LEVELS - packages.size
        if (room <= 0) return packages
        val existing = packages.mapTo(HashSet()) { it.id }
        val fresh = starters(marker.optBoolean("readAloud", false))
            .filter { it.id !in existing }
        if (fresh.isEmpty()) return packages
        return packages + fresh.take(room)
    }

    private fun packageOf(
        id: String,
        name: String,
        kind: QuizTypeFilter,
    ): QuizLevelPackage? {
        val sources = (1..2).mapNotNull { semester ->
            val scope = QuizAnswerScope.create(
                grade = GRADE,
                semester = semester,
                subject = SUBJECT,
                textbook = TEXTBOOK,
                scopeType = SCOPE_TYPE,
                unitNo = null,
                difficulty = null,
            ) ?: return@mapNotNull null
            QuizPackageSource.Course(
                scope = scope,
                answerKind = kind,
                origin = CourseOrigin.PRESET,
            )
        }
        if (sources.size != 2) {
            Log.e(TAG, "cannot build $id: curriculum rejects grade $GRADE $SUBJECT/$TEXTBOOK")
            return null
        }
        val level = QuizLevelPackage.create(sources, name = name, id = id)
        if (level == null) Log.e(TAG, "cannot build $id: invalid source configuration")
        return level
    }
}