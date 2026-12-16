package com.planyourtv.policy.quiz

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * A level is an ordered package of question sources rather than one source
 * type. At round start the TV visits the sources in order, starting at a random
 * offset, and draws one question from each until the round is full.
 *
 * The package shape is local today. Keeping it in `policy` gives the future
 * cloud document one JSON shape to adopt, but cloud still reads its own levels.
 */
data class QuizLevelPackage(
    val id: String,
    val name: String,
    val sources: List<QuizPackageSource>,
    /**
     * A paused level stays configured and keeps its questions, but the child's
     * challenge hides it and an explicit start is refused. Missing on old
     * records means enabled, so an upgrade never pauses a parent's levels.
     */
    val enabled: Boolean = true,
) {
    /** Read-aloud source positions, in declared order. */
    fun readAloudSourceIndexes(): List<Int> = sources.mapIndexedNotNull { index, source ->
        if (source is QuizPackageSource.Course &&
            source.answerKind == QuizTypeFilter.READ_ALOUD
        ) {
            index
        } else {
            null
        }
    }

    fun hasReadAloudSources(): Boolean = readAloudSourceIndexes().isNotEmpty()

    /**
     * Returns a copy with the read-aloud course sources removed, or null when
     * none of the other sources remain. Since 2026-12-10 every answer kind
     * (read-aloud and dictation included) is part of the extra-practice pool,
     * so the group-end flow no longer calls this; it stays as a package helper.
     */
    fun withoutReadAloud(): QuizLevelPackage? {
        if (!hasReadAloudSources()) return this
        val kept = sources.filterNot { source ->
            source is QuizPackageSource.Course &&
                source.answerKind == QuizTypeFilter.READ_ALOUD
        }
        return if (kept.isEmpty()) null else copy(sources = kept)
    }

    /** Dictation source positions, in declared order. */
    fun dictationSourceIndexes(): List<Int> = sources.mapIndexedNotNull { index, source ->
        if (source is QuizPackageSource.Course &&
            source.answerKind == QuizTypeFilter.DICTATION
        ) {
            index
        } else {
            null
        }
    }

    fun hasDictationSources(): Boolean = dictationSourceIndexes().isNotEmpty()

    /**
     * Returns a copy with the dictation course sources removed, or null when
     * none of the other sources remain. Since 2026-12-10 every answer kind is
     * part of the extra-practice pool, so the group-end flow no longer calls
     * this; it stays as a package helper.
     */
    fun withoutDictation(): QuizLevelPackage? {
        if (!hasDictationSources()) return this
        val kept = sources.filterNot { source ->
            source is QuizPackageSource.Course &&
                source.answerKind == QuizTypeFilter.DICTATION
        }
        return if (kept.isEmpty()) null else copy(sources = kept)
    }

    fun encode(): JSONObject {
        val array = JSONArray()
        sources.forEach { array.put(encodeSource(it)) }
        return JSONObject()
            .put("id", id)
            .put("name", name)
            .put("sources", array)
            .put("enabled", enabled)
    }

    companion object {
        /** Existing course + custom + wrong total was capped at 20 by the web. */
        const val MAX_LEVELS = QuizLevel.MAX_LEVELS
        const val MAX_SOURCES = 8
        const val MAX_NAME_CODE_POINTS = QuizLevel.MAX_NAME_CODE_POINTS

        private val ID_PATTERN = Regex("^[A-Za-z0-9_-]{1,40}$")
        private val COLLECTION_ID_PATTERN = Regex("^col-[A-Za-z0-9_-]{1,40}$")

        fun newId(): String = QuizLevel.newId()

        fun normalizeName(raw: String): String? = QuizLevel.normalizeName(raw)

        fun create(
            sources: List<QuizPackageSource>,
            name: String = "",
            id: String? = null,
            enabled: Boolean = true,
        ): QuizLevelPackage? {
            val cleanName = normalizeName(name) ?: return null
            val cleanId = id?.trim()?.takeIf { it.isNotEmpty() } ?: newId()
            if (!ID_PATTERN.matches(cleanId)) return null
            if (sourceIssue(sources) != null) return null
            return QuizLevelPackage(cleanId, cleanName, sources, enabled)
        }

        /**
         * Strict parse of one stored/web package. A missing id is assigned a new
         * one; a present but malformed id is rejected instead of remapped.
         * Package ordering is the caller's list order.
         */
        fun parse(json: JSONObject?): QuizLevelPackage? {
            if (json == null) return null
            val name = normalizeName(json.optString("name", "")) ?: return null
            val rawId = if (json.has("id") && !json.isNull("id")) {
                json.optString("id", "").trim()
            } else {
                ""
            }
            val id = rawId.ifEmpty { newId() }
            if (!ID_PATTERN.matches(id)) return null
            val enabled = when {
                !json.has("enabled") || json.isNull("enabled") -> true
                json.opt("enabled") is Boolean -> json.getBoolean("enabled")
                else -> return null
            }
            val array = json.optJSONArray("sources") ?: return null
            if (array.length() > MAX_SOURCES) return null
            val sources = ArrayList<QuizPackageSource>(array.length())
            for (index in 0 until array.length()) {
                sources += parseSource(array.optJSONObject(index)) ?: return null
            }
            if (sourceIssue(sources) != null) return null
            return QuizLevelPackage(id, name, sources, enabled)
        }

        /**
         * Parses 0..[max] packages and rejects duplicate package ids. [max]
         * exists so migration can preserve a legacy list that is already over
         * the new limit instead of silently dropping a parent's levels.
         */
        fun parseList(
            array: JSONArray?,
            max: Int = MAX_LEVELS,
        ): List<QuizLevelPackage>? {
            if (array == null) return null
            if (max < 0 || array.length() > max) return null
            val levels = ArrayList<QuizLevelPackage>(array.length())
            val ids = HashSet<String>(array.length())
            for (index in 0 until array.length()) {
                val level = parse(array.optJSONObject(index)) ?: return null
                if (!ids.add(level.id)) return null
                levels += level
            }
            return levels
        }

        fun encodeList(levels: List<QuizLevelPackage>): JSONArray {
            val array = JSONArray()
            levels.forEach { array.put(it.encode()) }
            return array
        }

        /** First invalid source rule, or null when [sources] is saveable. */
        fun sourceIssue(sources: List<QuizPackageSource>): SourceIssue? {
            if (sources.isEmpty()) return SourceIssue.EMPTY
            if (sources.size > MAX_SOURCES) return SourceIssue.TOO_MANY
            val courses = HashSet<String>(sources.size)
            val collections = HashSet<String>(sources.size)
            val presets = HashSet<QuizPresetBank>(sources.size)
            var wrong = false
            sources.forEach { source ->
                when (source) {
                    is QuizPackageSource.Course -> {
                        if (!readAloudSourceValid(source)) {
                            return SourceIssue.INVALID_READ_ALOUD
                        }
                        if (!dictationSourceValid(source)) {
                            return SourceIssue.INVALID_DICTATION
                        }
                        if (!courses.add(courseKey(source))) return SourceIssue.DUPLICATE_COURSE
                    }
                    is QuizPackageSource.Collection -> {
                        if (!COLLECTION_ID_PATTERN.matches(source.collectionId)) {
                            return SourceIssue.INVALID_COLLECTION
                        }
                        if (!collections.add(source.collectionId)) {
                            return SourceIssue.DUPLICATE_COLLECTION
                        }
                    }
                    is QuizPackageSource.Preset -> {
                        if (!presets.add(source.bank)) return SourceIssue.DUPLICATE_PRESET
                    }
                    QuizPackageSource.WrongReview -> {
                        if (wrong) return SourceIssue.DUPLICATE_WRONG
                        wrong = true
                    }
                }
            }
            return null
        }

        /**
         * Read-aloud sources follow any English stage/unit (phone-only at
         * runtime). New sources use the ordinary difficulty filter and keep
         * the category at ANY; legacy sources (category word/phrase/sentence)
         * keep an empty difficulty so the old pool width remains readable.
         * Every origin is allowed: the preset bank ships words and phrases,
         * while AI generation adds words, phrases and sentences. Non-read-aloud
         * sources must keep the read-aloud fields at their defaults so they
         * cannot silently carry a stale configuration.
         */
        private fun readAloudSourceValid(source: QuizPackageSource.Course): Boolean {
            if (source.answerKind != QuizTypeFilter.READ_ALOUD) {
                // Dictation keeps the same defaults, but its own validator owns
                // the error code so the web can point at the right field.
                if (source.answerKind == QuizTypeFilter.DICTATION) return true
                return source.readAloudCategory == ReadAloudCategory.ANY &&
                    source.readAloudPassScore == QUIZ_DEFAULT_READ_ALOUD_PASS_SCORE
            }
            val scope = source.scope
            val legacyCategory = source.readAloudCategory != ReadAloudCategory.ANY
            return scope.subject.trim().uppercase(Locale.ROOT) == "ENGLISH" &&
                // The level editor may offer any textbook the bank knows for
                // the selected grade (including the ALL wildcard); validating
                // against the whole catalogue keeps every selectable source
                // saveable instead of silently narrowing the editor's list.
                QuizAnswerScope.isSupportedTextbook(scope.textbook) &&
                (scope.difficulty == null ||
                    QuizAnswerScope.isSupportedDifficulty(scope.difficulty)) &&
                (!legacyCategory || scope.difficulty == null) &&
                source.dictationCategory == ReadAloudCategory.ANY &&
                source.readAloudPassScore in
                QUIZ_MIN_READ_ALOUD_PASS_SCORE..QUIZ_MAX_READ_ALOUD_PASS_SCORE
        }

        /**
         * Dictation follows the English subject at any stage or unit: a level
         * may draw per-lesson AI/imported rows as well as the whole-book
         * review. New sources use the ordinary difficulty filter and keep the
         * category at ANY; legacy sources (category word/phrase/sentence) keep
         * an empty difficulty so the old pool width remains readable. There is
         * no scoring threshold.
         */
        private fun dictationSourceValid(source: QuizPackageSource.Course): Boolean {
            if (source.answerKind != QuizTypeFilter.DICTATION) {
                return source.dictationCategory == ReadAloudCategory.ANY
            }
            val scope = source.scope
            val legacyCategory = source.dictationCategory != ReadAloudCategory.ANY
            return scope.subject.trim().uppercase(Locale.ROOT) == "ENGLISH" &&
                // Same rule as read-aloud: accept every textbook the level
                // editor can offer (grade list, bank extras and ALL).
                QuizAnswerScope.isSupportedTextbook(scope.textbook) &&
                (scope.difficulty == null ||
                    QuizAnswerScope.isSupportedDifficulty(scope.difficulty)) &&
                (!legacyCategory || scope.difficulty == null) &&
                source.readAloudCategory == ReadAloudCategory.ANY &&
                source.readAloudPassScore == QUIZ_DEFAULT_READ_ALOUD_PASS_SCORE
        }

        private fun integralInt(value: Any?): Int? {
            if (value !is Number) return null
            val double = value.toDouble()
            if (double != value.toLong().toDouble()) return null
            return value.toInt()
        }

        fun courseKey(source: QuizPackageSource.Course): String {
            val base =
                source.scope.signature() + "|" + source.answerKind.wire + "|" + source.origin.wire
            // The pass score is deliberately excluded: two sources that differ
            // only by threshold are duplicates of the same pool.
            return when (source.answerKind) {
                QuizTypeFilter.READ_ALOUD -> base + "|" + source.readAloudCategory.wire
                QuizTypeFilter.DICTATION -> base + "|" + source.dictationCategory.wire
                else -> base
            }
        }

        private fun encodeSource(source: QuizPackageSource): JSONObject = when (source) {
            is QuizPackageSource.Course -> JSONObject()
                .put("type", "course")
                .put("scope", source.scope.encode())
                .put("answerKind", source.answerKind.wire)
                // Old packages have no origin and keep the combined preset + AI
                // behavior; only explicit new sources need the extra field.
                .apply {
                    if (source.origin != CourseOrigin.ALL) put("origin", source.origin.wire)
                }
                .apply {
                    if (source.answerKind == QuizTypeFilter.READ_ALOUD) {
                        put("readAloudCategory", source.readAloudCategory.wire)
                        put("readAloudPassScore", source.readAloudPassScore)
                    }
                }
                .apply {
                    if (source.answerKind == QuizTypeFilter.DICTATION) {
                        put("dictationCategory", source.dictationCategory.wire)
                    }
                }

            is QuizPackageSource.Collection -> JSONObject()
                .put("type", "collection")
                .put("collectionId", source.collectionId)

            is QuizPackageSource.Preset -> JSONObject()
                .put("type", "preset")
                .put("bankId", source.bank.wire)

            QuizPackageSource.WrongReview -> JSONObject().put("type", "wrong")
        }

        /** Parses one source row so a caller can name the exact invalid row. */
        fun parseSource(json: JSONObject?): QuizPackageSource? {
            if (json == null) return null
            return when (json.optString("type", "").trim().lowercase()) {
                "course" -> {
                    val scope = QuizAnswerScope.parse(json.optJSONObject("scope")) ?: return null
                    val kind = if (json.has("answerKind") && !json.isNull("answerKind")) {
                        QuizTypeFilter.fromWire(json.optString("answerKind", "")) ?: return null
                    } else {
                        QuizTypeFilter.ANY
                    }
                    val origin = if (json.has("origin") && !json.isNull("origin")) {
                        CourseOrigin.fromWire(json.optString("origin", "")) ?: return null
                    } else {
                        CourseOrigin.ALL
                    }
                    val category = if (json.has("readAloudCategory") &&
                        !json.isNull("readAloudCategory")
                    ) {
                        val raw = json.opt("readAloudCategory") as? String ?: return null
                        ReadAloudCategory.fromWire(raw) ?: return null
                    } else {
                        ReadAloudCategory.ANY
                    }
                    val passScore = if (json.has("readAloudPassScore") &&
                        !json.isNull("readAloudPassScore")
                    ) {
                        val value = integralInt(json.opt("readAloudPassScore")) ?: return null
                        if (value !in QUIZ_MIN_READ_ALOUD_PASS_SCORE..
                            QUIZ_MAX_READ_ALOUD_PASS_SCORE
                        ) {
                            return null
                        }
                        value
                    } else {
                        QUIZ_DEFAULT_READ_ALOUD_PASS_SCORE
                    }
                    if (kind != QuizTypeFilter.READ_ALOUD &&
                        (category != ReadAloudCategory.ANY ||
                            passScore != QUIZ_DEFAULT_READ_ALOUD_PASS_SCORE)
                    ) {
                        return null
                    }
                    val dictationCategory = if (json.has("dictationCategory") &&
                        !json.isNull("dictationCategory")
                    ) {
                        val raw = json.opt("dictationCategory") as? String ?: return null
                        ReadAloudCategory.fromWire(raw) ?: return null
                    } else {
                        ReadAloudCategory.ANY
                    }
                    if (kind != QuizTypeFilter.DICTATION &&
                        dictationCategory != ReadAloudCategory.ANY
                    ) {
                        return null
                    }
                    QuizPackageSource.Course(
                        scope,
                        kind,
                        origin,
                        category,
                        passScore,
                        dictationCategory,
                    )
                }
                "collection" -> {
                    val collectionId = json.optString("collectionId", "").trim()
                    if (!COLLECTION_ID_PATTERN.matches(collectionId)) return null
                    QuizPackageSource.Collection(collectionId)
                }
                "preset" -> {
                    val bank = QuizPresetBank.fromWire(json.optString("bankId", ""))
                        ?: return null
                    QuizPackageSource.Preset(bank)
                }
                "wrong" -> QuizPackageSource.WrongReview
                else -> null
            }
        }
    }
}

/** A source-level question-type filter; it never changes how an item is scored. */
enum class QuizTypeFilter(val wire: String) {
    ANY("any"),
    SINGLE("single"),
    MULTIPLE("multiple"),
    READ_ALOUD("read_aloud"),
    DICTATION("dictation"),
    ;

    companion object {
        fun fromWire(value: String): QuizTypeFilter? =
            entries.firstOrNull { it.wire == value.trim().lowercase() }
    }
}

/**
 * Read-aloud pool width. It maps onto the cached rows' difficulty column
 * (word = EASY, phrase = MEDIUM, sentence = HARD) so no schema change is
 * needed.
 */
enum class ReadAloudCategory(val wire: String) {
    ANY("any"),
    WORD("word"),
    PHRASE("phrase"),
    SENTENCE("sentence"),
    ;

    companion object {
        fun fromWire(value: String): ReadAloudCategory? =
            entries.firstOrNull { it.wire == value.trim().lowercase() }
    }
}

/**
 * Which rows a course source may draw. [ALL] is the pre-split behavior and is
 * only produced by packages saved before the origin field existed; the page
 * never offers it as a new source.
 */
enum class CourseOrigin(val wire: String) {
    ALL("all"),
    PRESET("preset"),
    AI("ai"),
    ;

    companion object {
        fun fromWire(value: String): CourseOrigin? =
            entries.firstOrNull { it.wire == value.trim().lowercase() }
    }
}

/**
 * A bundled, non-curriculum question bank. The wire id is stable because it
 * also appears in the seed rows' `source_ref`; renaming it would strand the
 * already-imported rows.
 */
enum class QuizPresetBank(val wire: String) {
    PARENT_LIFE("parent-life"),
    ;

    companion object {
        fun fromWire(value: String): QuizPresetBank? =
            entries.firstOrNull { it.wire == value.trim().lowercase() }
    }
}

sealed interface QuizPackageSource {
    data class Course(
        val scope: QuizAnswerScope,
        val answerKind: QuizTypeFilter = QuizTypeFilter.ANY,
        val origin: CourseOrigin = CourseOrigin.ALL,
        /** Only meaningful when [answerKind] is READ_ALOUD. */
        val readAloudCategory: ReadAloudCategory = ReadAloudCategory.ANY,
        /** Only meaningful when [answerKind] is READ_ALOUD; 50..100. */
        val readAloudPassScore: Int = QUIZ_DEFAULT_READ_ALOUD_PASS_SCORE,
        /** Only meaningful when [answerKind] is DICTATION; same pool widths. */
        val dictationCategory: ReadAloudCategory = ReadAloudCategory.ANY,
    ) : QuizPackageSource {
        /**
         * The scope actually queried. Legacy reading sources stored the pool
         * width in the category and left the scope difficulty empty; new
         * sources use the ordinary difficulty filter and keep the category at
         * ANY. The word/phrase/sentence mapping stays in the AI prompt only.
         */
        val queryScope: QuizAnswerScope
            get() {
                val reading = answerKind == QuizTypeFilter.READ_ALOUD ||
                    answerKind == QuizTypeFilter.DICTATION
                if (!reading) return scope
                val category = if (answerKind == QuizTypeFilter.READ_ALOUD) {
                    readAloudCategory
                } else {
                    dictationCategory
                }
                return scope.copy(
                    difficulty = when (category) {
                        ReadAloudCategory.WORD -> "EASY"
                        ReadAloudCategory.PHRASE -> "MEDIUM"
                        ReadAloudCategory.SENTENCE -> "HARD"
                        ReadAloudCategory.ANY -> scope.difficulty
                    },
                )
            }
    }

    data class Collection(val collectionId: String) : QuizPackageSource

    /** One of the banks shipped inside the APK, independent of the curriculum. */
    data class Preset(val bank: QuizPresetBank) : QuizPackageSource

    data object WrongReview : QuizPackageSource
}

/** Why a source list cannot be saved. Kept stable for the web error surface. */
enum class SourceIssue {
    EMPTY,
    TOO_MANY,
    DUPLICATE_COURSE,
    DUPLICATE_COLLECTION,
    DUPLICATE_PRESET,
    DUPLICATE_WRONG,
    INVALID_COLLECTION,
    INVALID_READ_ALOUD,
    INVALID_DICTATION,
}
