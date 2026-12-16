package com.planyourtv.policy.quiz

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** The wire schema stored under `quiz.session`. Bump this for any incompatible edit. */
const val QUIZ_SCHEMA_VERSION = 7
/** v2 differs only by the removed daily-attempt limit, so old records remain readable. */
const val QUIZ_MIN_SCHEMA_VERSION = 2

/** Answer semantics are separate from how the question is presented. */
enum class QuizAnswerKind(val wire: String) {
    SINGLE("single"),
    MULTIPLE("multiple"),
    READ_ALOUD("read_aloud"),
    DICTATION("dictation"),
    ;

    companion object {
        fun fromWire(value: String): QuizAnswerKind? =
            entries.firstOrNull { it.wire == value.trim().lowercase() }
    }
}

/** The renderer selector. New presentations must fail closed in older builds. */
enum class QuizPresentation(val wire: String) {
    CHOICE("choice"),
    READ_ALOUD("read_aloud"),
    DICTATION("dictation"),
    ;

    companion object {
        fun fromWire(value: String): QuizPresentation? =
            entries.firstOrNull { it.wire == value.trim().lowercase() }
    }
}
/** Read-aloud scoring is a percentage; the pass line is configured per source. */
const val QUIZ_MIN_READ_ALOUD_PASS_SCORE = 50
const val QUIZ_MAX_READ_ALOUD_PASS_SCORE = 100
const val QUIZ_DEFAULT_READ_ALOUD_PASS_SCORE = 90
const val QUIZ_MIN_READ_ALOUD_RECORD_SEC = 5
const val QUIZ_MAX_READ_ALOUD_RECORD_SEC = 30
const val QUIZ_DEFAULT_READ_ALOUD_RECORD_SEC = 12
const val QUIZ_MAX_PHONETIC_CHARS = 100
const val QUIZ_MAX_MEANING_CHARS = 200

/**
 * The spoken answer's metadata. `passScore` is stamped from the level source at
 * draw time, so the item never carries a second configurable threshold.
 */
data class QuizReadAloudSpec(
    val language: String = "en",
    val phonetic: String = "",
    val meaning: String = "",
    val passScore: Int = QUIZ_DEFAULT_READ_ALOUD_PASS_SCORE,
    val maxRecordSec: Int = QUIZ_DEFAULT_READ_ALOUD_RECORD_SEC,
    /**
     * Per-word phonetics copied from the matching dictation question
     * (`dictation.wordPhonetics`), aligned 1:1 with the words that own
     * letter slots. Empty means the question source has no per-word data;
     * the read-aloud page shows the words without phonetic hints and never
     * falls back to the sentence-level [phonetic] or a placeholder.
     */
    val wordPhonetics: List<String> = emptyList(),
)

/**
 * Dictation metadata. The spelling answer is [QuizItem.prompt] itself; this
 * spec only carries the hints the child may see (phonetic and meaning). The
 * prompt is never rendered on the answer page.
 */
data class QuizDictationSpec(
    val language: String = "en",
    val phonetic: String = "",
    val meaning: String = "",
    /**
     * Per-word phonetics from QB (`dictation.wordPhonetics`), aligned 1:1 with
     * the words that own letter slots. Empty means the source has no per-word
     * data (local bank / offline items); the page then follows the user rule
     * "no data, show nothing" instead of reusing another field.
     */
    val wordPhonetics: List<String> = emptyList(),
)

const val QUIZ_MAX_EARNED_MINUTES = 180
const val QUIZ_MAX_DIFFICULTY_MINUTES = 30
/**
 * No product-level threshold cap. This is the largest whole-minute value whose
 * seconds form still fits in an Int (the QCD wire uses seconds).
 */
const val QUIZ_MAX_UNLOCK_MINUTES = Int.MAX_VALUE / 60
/**
 * The shared session/bank range. Cloud rounds follow the member config (1–1000,
 * capped by [QuizDeviceCapabilities.CLOUD_MAX_QUESTIONS]); local rounds follow
 * [QUIZ_MIN_LOCAL_PULL_COUNT]. There is no product-level upper limit on a
 * round; the technical ceiling matches the QCD question ceiling.
 */
const val QUIZ_MIN_PULL_COUNT = 1
const val QUIZ_MAX_PULL_COUNT = QUIZ_DOC_MAX_QUESTION_COUNT
const val QUIZ_MIN_LOCAL_PULL_COUNT = 1
const val QUIZ_DEFAULT_PULL_COUNT = 5
const val QUIZ_MAX_ITEMS = QUIZ_DOC_MAX_QUESTION_COUNT
const val QUIZ_MIN_ITEMS = 1
const val QUIZ_MIN_OPTIONS = 2
const val QUIZ_MAX_OPTIONS = 6
/** Technical size guard for the encrypted session record; not a UI limit. */
const val QUIZ_MAX_SESSION_CHARS = 4 * 1024 * 1024
const val QUIZ_MAX_PROMPT_CHARS = 200
const val QUIZ_MAX_OPTION_CHARS = 60

/** Longest pinyin syllable written by the annotator (tone marks + erhua). */
const val QUIZ_MAX_PINYIN_CHARS = 24
const val QUIZ_MAX_EXPLANATION_CHARS = 600
/** Technical size guard for the listening transcript; not a UI limit. */
const val QUIZ_MAX_LISTEN_TEXT_CHARS = 1000
const val QUIZ_MIN_ANSWER_DISPLAY_SEC = 1
const val QUIZ_MAX_ANSWER_DISPLAY_SEC = 30
const val QUIZ_DEFAULT_ANSWER_DISPLAY_SEC = 3
/** Old cloud rows could still carry the former auto-advance range. */
const val QUIZ_LEGACY_MAX_ANSWER_DISPLAY_SEC = 120

/**
 * Longest defensible frozen hold: the larger of the timeout voice floor and the
 * largest documented configured minimum. A larger value is a corrupt record,
 * not a policy.
 */
val QUIZ_MAX_FEEDBACK_HOLD_MS: Long =
    maxOf(QuizVoiceHold.TIMEOUT_HOLD_MS, QUIZ_DOC_MAX_EXTRA_HOLD_SEC * 1_000L)

/**
 * Answer display is now a minimum stay, not an auto-advance delay. Values left
 * over from the old range are treated as the new default instead of making an
 * entire persisted session or cloud config unreadable.
 */
fun normalizeAnswerHoldSec(value: Int): Int =
    if (value in QUIZ_MIN_ANSWER_DISPLAY_SEC..QUIZ_MAX_ANSWER_DISPLAY_SEC) {
        value
    } else {
        QUIZ_DEFAULT_ANSWER_DISPLAY_SEC
    }
/** One question's answer window, shared by the web editor and the session codec. */
const val QUIZ_MIN_TIME_LIMIT_SEC = 5
const val QUIZ_MAX_TIME_LIMIT_SEC = 30 * 60

enum class QuizSessionStatus {
    DRAFT,
    READY,
    RUNNING,
    SETTLING,
    STARTING,
    START_FAILED,
}

/**
 * The only quiz data TV owns. There is deliberately no bank, history, or candidate
 * collection here: a challenge is one session, and it is deleted when it ends.
 */
data class QuizConfig(
    val defaultTimeLimitSec: Int = 60,
    /** Legacy field kept for schema v2/v3 sessions and for the binding report. */
    val minutesPerPoint: Int = 5,
    val minCorrectCount: Int = 1,
    val maxEarnedMinutes: Int = 60,
    val shuffleOptions: Boolean = true,
    /** Legacy display-only field. v6 feedback uses [feedbackExtraHoldSec]. */
    val answerDisplaySec: Int = QUIZ_DEFAULT_ANSWER_DISPLAY_SEC,
    /**
     * v6: minimum total stay before Continue unlocks after a wrong or timed-out
     * answer. 0 leaves the local voice floor as the only minimum; a longer voice
     * clip still wins. A correct answer never holds. New configs default to
     * [QUIZ_DEFAULT_EXTRA_HOLD_SEC] seconds. The wire name is kept for
     * compatibility with stored records.
     */
    val feedbackExtraHoldSec: Int = QUIZ_DEFAULT_EXTRA_HOLD_SEC,
    /** v4: how many questions one round reserves from the cache. */
    val pullCount: Int = QUIZ_DEFAULT_PULL_COUNT,
    /** v4: minutes earned per correctly answered question; old rounds and cloud only. */
    val minutesPerQuestion: Int = 5,
    /** v4 internal compatibility assumption. Never displayed to a user. */
    val pointsPerQuestion: Int = 1,
    /** v5: minutes awarded for a correct answer at each difficulty. */
    val easyRewardMinutes: Int = 1,
    val mediumRewardMinutes: Int = 2,
    val hardRewardMinutes: Int = 5,
    /** v5: minutes deducted for a wrong or timed-out answer at each difficulty. */
    val easyPenaltyMinutes: Int = 0,
    val mediumPenaltyMinutes: Int = 0,
    val hardPenaltyMinutes: Int = 0,
    /** v5: minimum net minutes needed to unlock the session; 0 means no gate. */
    val minUnlockMinutes: Int = 0,
    /**
     * Offer the group-end extra-practice entry. Enabled by default; a parent
     * opt-out is stored explicitly. Local Web and the cloud QCD both map their
     * own switch into this flag.
     */
    val extraPracticeEnabled: Boolean = true,
    /**
     * Freeze the annotator instruction into the session. The cloud QCD and the
     * local Web both decide it before the round; the engine only renders the
     * spans that are already stored on each item.
     */
    val showPinyin: Boolean = false,
    /**
     * Dictation keyboard hints: how many distinct upcoming answer letters the
     * page highlights. 0 hides them. Missing in older configs means the
     * product default [QUIZ_DEFAULT_DICTATION_HINT_LETTERS].
     */
    val dictationHintLetters: Int = QUIZ_DEFAULT_DICTATION_HINT_LETTERS,
)

/**
 * One annotated Han character. [index] is a UTF-16 offset into the referenced
 * text; every other code unit renders unchanged. The pinyin is produced once
 * by the writer (cloud / local Web / seed import), never at playback time.
 */
data class PinyinSpan(
    val index: Int,
    val pinyin: String,
)

data class QuizItem(
    val questionId: String,
    val prompt: String,
    val options: List<String>,
    val answerIndex: Int,
    val explanation: String = "",
    val subject: String = "",
    val grade: String = "",
    val difficulty: String = "",
    /**
     * 出题与答题范围共用的规范字段。旧题库没有这些字段，保持 null/空串表示
     * “范围未知”，自定义答题范围不会把这类旧题当成匹配。
     */
    val scopeGrade: Int? = null,
    val scopeSemester: Int? = null,
    val scopeSubject: String = "",
    val scopeTextbook: String = "",
    val scopeType: String = "",
    val scopeUnitNo: Int? = null,
    val points: Int = 1,
    val timeLimitSec: Int = 60,
    val recommendedTimeSec: Int = 60,
    /** Cache identity. Empty for a legacy session that predates the cache. */
    val cacheId: String = "",
    /** Audit-only metadata. The engine never branches on it. */
    val sourceKind: String = "",
    val sourceRef: String = "",
    /**
     * Shuffled display position -> index in the published option order. Empty
     * when the options are shown in their published order. The cloud exam judges
     * in the published order, so a submission is mapped back through this before
     * it is uploaded; the UI keeps using the display index.
     */
    val optionOrder: List<Int> = emptyList(),
    /**
     * v7 multiple-choice correct set: zero-based, ascending, unique. Empty for
     * single-choice items, which continue to use [answerIndex].
     */
    val answerIndices: List<Int> = emptyList(),
    /** v7 answer semantics; old records decode as [QuizAnswerKind.SINGLE]. */
    val answerKind: QuizAnswerKind = QuizAnswerKind.SINGLE,
    /** v7 renderer selector; old records decode as [QuizPresentation.CHOICE]. */
    val presentation: QuizPresentation = QuizPresentation.CHOICE,
    /**
     * Optional visual layer. Text fields remain canonical; a malformed visual
     * is dropped on read instead of failing the question.
     */
    val visual: QuizVisual? = null,
    /**
     * False only for unified QB run items: the server withholds the answer
     * until it judges a submission, so [answerIndex] carries no meaning until
     * the answer response patches it. Local and legacy cloud items stay true.
     */
    val answerKnown: Boolean = true,
    /**
     * True only for answers written back by the QB run judge. The QB contract
     * allows a multiple-choice item where every option is correct, which the
     * local bank forbids (it must leave a distractor); such a server-judged
     * answer is accepted as-is instead of failing the session boundary.
     */
    val serverJudged: Boolean = false,
    /**
     * Unified QB listening item: the question is a recorded clip served by QB's
     * `listen` TTS part, not the stem or options. False for every local and
     * legacy item.
     */
    val hasListen: Boolean = false,
    /**
     * The listening recording's transcript. QB withholds it until the item is
     * answered (anti-cheat), so it stays empty for an unanswered item.
     */
    val listenText: String = "",
    /**
     * Optional pinyin annotations, written once by the agent that produced the
     * cache row. Empty means the text renders exactly as before; a malformed
     * annotation is dropped on read instead of failing the question.
     */
    val promptPinyin: List<PinyinSpan> = emptyList(),
    val optionPinyin: List<List<PinyinSpan>> = emptyList(),
    val explanationPinyin: List<PinyinSpan> = emptyList(),
    val listenTextPinyin: List<PinyinSpan> = emptyList(),
    /**
     * Read-aloud metadata. Null for every choice item; required when
     * [answerKind] is [QuizAnswerKind.READ_ALOUD].
     */
    val readAloud: QuizReadAloudSpec? = null,
    /**
     * Dictation metadata. Null for every other answer kind; required when
     * [answerKind] is [QuizAnswerKind.DICTATION]. The spelling answer lives in
     * [prompt].
     */
    val dictation: QuizDictationSpec? = null,
) {
    val isMultipleChoice: Boolean
        get() = answerKind == QuizAnswerKind.MULTIPLE

    val isReadAloud: Boolean
        get() = answerKind == QuizAnswerKind.READ_ALOUD

    val isDictation: Boolean
        get() = answerKind == QuizAnswerKind.DICTATION

    /** The complete correct set in the current option space. */
    val correctIndices: List<Int>
        get() = when {
            isReadAloud || isDictation -> emptyList()
            isMultipleChoice -> answerIndices
            else -> listOf(answerIndex)
        }
}

data class QuizSubmission(
    val questionId: String,
    val selectedIndex: Int?,
    val correct: Boolean,
    val timedOut: Boolean,
    val answeredAt: Long,
    /**
     * v6 minimum feedback stay, frozen when the answer is recorded. Null on v5
     * records so an in-flight round keeps its old answerDisplaySec semantics.
     */
    val feedbackHoldMs: Long? = null,
    /**
     * v7 multiple-choice selection: zero-based, ascending, unique. Empty for
     * single-choice and timed-out submissions.
     */
    val selectedIndices: List<Int> = emptyList(),
    /**
     * Unified QB run only: per-question award/penalty in seconds exactly as the
     * server judged them. Display-only — the server settles the round; the TV
     * never recomputes these from its own config.
     */
    val rewardSeconds: Int = 0,
    val penaltySeconds: Int = 0,
    /**
     * Read-aloud only: the speech score, 0..100. Null for choice/timeout
     * submissions and for records written before read-aloud existed.
     */
    val score: Int? = null,
    /**
     * Dictation only: the normalized (lowercase letters) spelling the child
     * typed. Null for every other answer kind.
     */
    val textAnswer: String? = null,
)

/**
 * Runtime fields live in the same encrypted record as the questions so a process
 * restart cannot re-roll the challenge. [savedRemainingMs] is written only when
 * the app leaves the foreground or the process is about to stop; the live
 * deadline is authoritative while the challenge screen is visible.
 */
data class QuizRun(
    val startedAt: Long = 0L,
    val startedDate: String = "",
    val index: Int = 0,
    val correctCount: Int = 0,
    val earnedPoints: Int = 0,
    val earnedMinutes: Int = 0,
    /** v6 local payout in canonical seconds. [earnedMinutes] stays for old UI. */
    val earnedSeconds: Int = 0,
    val deadlineAt: Long = 0L,
    val savedRemainingMs: Long = 0L,
    val savedAt: Long = 0L,
    /**
     * Feedback for the last submission is on screen. The next question's timer
     * is paused until [closeFeedback] runs; [feedbackRemainingMs] holds its
     * full remaining time across a process restart.
     */
    val feedbackOpen: Boolean = false,
    val feedbackRemainingMs: Long = 0L,
    val startErrorCode: String? = null,
    /**
     * Hosted settlement refusal in the backend's own user-facing words. Only
     * written together with [startErrorCode] = SERVER_REJECTED; it is never an
     * exception message or transport detail.
     */
    val startErrorMessage: String? = null,
    /**
     * Cloud quiz config version this attempt started with. Hosted settlement sends it
     * back so a parent edit made mid-round is an explicit rejection, not a different
     * reward than the one the child saw. 0 for records written before this field.
     */
    val configVersion: Long = 0L,
    val submissions: List<QuizSubmission> = emptyList(),
)

data class QuizSession(
    val schemaVersion: Int = QUIZ_SCHEMA_VERSION,
    /**
     * The schema version read from disk. It stays below [schemaVersion] for a
     * record written by an older build, so reward compatibility never depends
     * on guessing from optional fields.
     */
    val originSchemaVersion: Int = QUIZ_SCHEMA_VERSION,
    val id: String,
    val source: String = "web",
    val createdAt: Long,
    val updatedAt: Long,
    val expiresAt: Long,
    val status: QuizSessionStatus,
    val language: String = "zh",
    val config: QuizConfig = QuizConfig(),
    /**
     * v6 local rounds freeze the document identity and the resolved day profile
     * at start, so a mid-round parent edit cannot change this round's payout.
     */
    val docRevision: Long = 0L,
    val docEtag: String = "",
    val levelsEtag: String = "",
    /** [QuizDayType] name; empty for records that did not freeze one. */
    val dayType: String = "",
    val rewardProfile: QuizRewardProfile? = null,
    /**
     * Bound cloud rounds freeze the QCD/member identity at prepare time. A
     * later binding change or document sync must not repoint a round that is
     * already on screen. Null for local and legacy sessions.
     */
    val cloudMemberId: Long? = null,
    val qbLearnerId: Long? = null,
    /** QCD level id (`cloud:<qbLevelId>`) this round was fetched from. */
    val preparedLevelId: String? = null,
    /**
     * Local rounds freeze the level package and the family subject they drew
     * from. Extra practice appends questions from exactly the same pool, so a
     * later level edit or child switch cannot repoint a round on screen.
     */
    val localLevelId: String? = null,
    val localSubjectUserId: String? = null,
    /**
     * Unified QB run identity (`qb_user_quiz_run.run_uid`). Cloud rounds that
     * answer through the shared run lifecycle carry it; null means local or a
     * legacy pre-run cloud attempt.
     */
    val cloudRunUid: String? = null,
    /** Short-lived `qbr_` run token; re-authenticated explicitly when rejected. */
    val cloudRunToken: String? = null,
    val cloudRunTokenExpiresAt: Long = 0L,
    /**
     * Server-authored "continue extra practice?" prompt frozen when the last
     * answer of a group lands. Only present for unified run sessions.
     */
    val cloudAutoExtraPrompt: JSONObject? = null,
    /**
     * Exact main-backend create-run body. Re-authentication resubmits it so the
     * backend resumes this same run instead of selecting new questions.
     */
    val cloudRunRequest: JSONObject? = null,
    val items: List<QuizItem> = emptyList(),
    val run: QuizRun? = null,
) {
    /** Content identity for idempotent PUTs; updatedAt and runtime state do not count. */
    fun contentHash(): String {
        val canonical = QuizSessionCodec.encode(copy(updatedAt = 0L, run = null, status = QuizSessionStatus.DRAFT))
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

sealed interface QuizDecodeResult {
    data class Success(val session: QuizSession) : QuizDecodeResult
    data class Failure(val errors: List<String>) : QuizDecodeResult
}

/**
 * JSON is encoded and decoded here, in the policy module, so the same contract is
 * used by the phone API, the TV runtime, and JVM tests. It never logs a payload.
 */
object QuizSessionCodec {
    fun encode(session: QuizSession): String = JSONObject()
        .put("schemaVersion", session.schemaVersion)
        .put("originSchemaVersion", session.originSchemaVersion)
        .put("id", session.id)
        .put("source", session.source)
        .put("createdAt", session.createdAt)
        .put("updatedAt", session.updatedAt)
        .put("expiresAt", session.expiresAt)
        .put("status", session.status.name)
        .put("language", session.language)
        .put("config", encodeConfig(session.config))
        .put("docRevision", session.docRevision)
        .put("docEtag", session.docEtag)
        .put("levelsEtag", session.levelsEtag)
        .put("dayType", session.dayType)
        .put(
            "rewardProfile",
            session.rewardProfile?.let(::encodeRewardProfile) ?: JSONObject.NULL,
        )
        .put("cloudMemberId", session.cloudMemberId ?: JSONObject.NULL)
        .put("qbLearnerId", session.qbLearnerId ?: JSONObject.NULL)
        .put("preparedLevelId", session.preparedLevelId ?: JSONObject.NULL)
        .put("localLevelId", session.localLevelId ?: JSONObject.NULL)
        .put("localSubjectUserId", session.localSubjectUserId ?: JSONObject.NULL)
        .put("cloudRunUid", session.cloudRunUid ?: JSONObject.NULL)
        .put("cloudRunToken", session.cloudRunToken ?: JSONObject.NULL)
        .put("cloudRunTokenExpiresAt", session.cloudRunTokenExpiresAt)
        .put("cloudAutoExtraPrompt", session.cloudAutoExtraPrompt ?: JSONObject.NULL)
        .put("cloudRunRequest", session.cloudRunRequest ?: JSONObject.NULL)
        .put("items", JSONArray().apply { session.items.forEach { put(encodeItem(it)) } })
        .put("run", session.run?.let(::encodeRun) ?: JSONObject.NULL)
        .toString()

    fun decode(raw: String): QuizDecodeResult {
        if (raw.isBlank()) return QuizDecodeResult.Failure(listOf("session: empty"))
        if (raw.length > QUIZ_MAX_SESSION_CHARS) {
            return QuizDecodeResult.Failure(listOf("session: too large"))
        }
        val root = runCatching { JSONObject(raw) }.getOrElse {
            return QuizDecodeResult.Failure(listOf("session: invalid json"))
        }
        val errors = mutableListOf<String>()
        val session = parseSession(root, errors)
        return when {
            errors.isNotEmpty() || session == null -> QuizDecodeResult.Failure(errors.ifEmpty { listOf("session: invalid") })
            else -> {
                val validation = QuizSessionValidation.validateStored(session)
                if (validation.isEmpty()) QuizDecodeResult.Success(session)
                else QuizDecodeResult.Failure(validation)
            }
        }
    }

    private fun parseSession(root: JSONObject, errors: MutableList<String>): QuizSession? {
        val schema = root.requiredInt("schemaVersion", "session", errors)
        val id = root.requiredString("id", "session", errors)
        val source = root.requiredString("source", "session", errors)
        val createdAt = root.requiredLong("createdAt", "session", errors)
        val updatedAt = root.requiredLong("updatedAt", "session", errors)
        val expiresAt = root.requiredLong("expiresAt", "session", errors)
        val statusText = root.requiredString("status", "session", errors)
        val language = root.requiredString("language", "session", errors)
        val configObject = root.requiredObject("config", "session", errors)
        val docRevision = root.optionalLong("docRevision", 0L)
        val docEtag = root.optString("docEtag", "")
        val levelsEtag = root.optString("levelsEtag", "")
        val dayType = root.optString("dayType", "")
        val rewardProfile = parseRewardProfile(root, errors)
        // Encoded as JSON NULL on local sessions; optString would return the
        // literal "null" and fail validation, so absence is checked first.
        val cloudMemberId = if (root.isNull("cloudMemberId")) {
            null
        } else {
            root.optLong("cloudMemberId", 0L).takeIf { it > 0L }
        }
        val qbLearnerId = if (root.isNull("qbLearnerId")) {
            null
        } else {
            root.optLong("qbLearnerId", 0L).takeIf { it > 0L }
        }
        val preparedLevelId = if (root.isNull("preparedLevelId")) {
            null
        } else {
            root.optString("preparedLevelId", "").trim().takeIf { it.isNotEmpty() }
        }
        val localLevelId = if (root.isNull("localLevelId")) {
            null
        } else {
            root.optString("localLevelId", "").trim().takeIf { it.isNotEmpty() }
        }
        val localSubjectUserId = if (root.isNull("localSubjectUserId")) {
            null
        } else {
            root.optString("localSubjectUserId", "").trim().takeIf { it.isNotEmpty() }
        }
        val cloudRunUid = if (root.isNull("cloudRunUid")) {
            null
        } else {
            root.optString("cloudRunUid", "").trim().takeIf { it.isNotEmpty() }
        }
        val cloudRunToken = if (root.isNull("cloudRunToken")) {
            null
        } else {
            root.optString("cloudRunToken", "").trim().takeIf { it.isNotEmpty() }
        }
        val cloudRunTokenExpiresAt = root.optionalLong("cloudRunTokenExpiresAt", 0L)
        val cloudAutoExtraPrompt = parseOptionalObject(root, "cloudAutoExtraPrompt", errors)
        val cloudRunRequest = parseOptionalObject(root, "cloudRunRequest", errors)
        val itemsArray = root.requiredArray("items", "session", errors)
        val config = configObject?.let { parseConfig(it, errors) }
        val items = itemsArray?.let { parseItems(it, errors) }
        val run = when {
            !root.has("run") || root.isNull("run") -> null
            else -> root.requiredObject("run", "session", errors)?.let { parseRun(it, errors) }
        }
        val status = statusText?.let {
            runCatching { QuizSessionStatus.valueOf(it) }.getOrElse {
                errors += "session.status: invalid"
                null
            }
        }
        if (schema == null || schema !in QUIZ_MIN_SCHEMA_VERSION..QUIZ_SCHEMA_VERSION) {
            errors += "session.schemaVersion: unsupported"
        }
        if (id == null || !SESSION_ID_RE.matches(id)) errors += "session.id: invalid"
        if (source == null || !SOURCE_RE.matches(source)) errors += "session.source: invalid"
        if (language == null || !LANGUAGE_RE.matches(language)) errors += "session.language: invalid"
        if (createdAt == null || createdAt <= 0) errors += "session.createdAt: invalid"
        if (updatedAt == null || updatedAt <= 0) errors += "session.updatedAt: invalid"
        if (expiresAt == null || expiresAt <= 0) errors += "session.expiresAt: invalid"
        if (createdAt != null && updatedAt != null && updatedAt < createdAt) {
            errors += "session.updatedAt: before createdAt"
        }
        if (config == null || items == null || status == null) return null
        if (id == null || source == null || language == null || createdAt == null ||
            updatedAt == null || expiresAt == null
        ) {
            return null
        }
        if (run != null && status !in RUNTIME_STATUSES) errors += "session.run: not allowed for status"
        if (run == null && status in RUNTIME_STATUSES) errors += "session.run: required for status"
        if (docRevision < 0) errors += "session.docRevision: invalid"
        if (docEtag.isNotEmpty() && !ETAG_RE.matches(docEtag)) errors += "session.docEtag: invalid"
        if (levelsEtag.isNotEmpty() && !ETAG_RE.matches(levelsEtag)) {
            errors += "session.levelsEtag: invalid"
        }
        if (dayType.isNotEmpty() && dayType !in DAY_TYPES) errors += "session.dayType: invalid"
        if (rewardProfile != null) {
            QuizConfigDocumentValidator.rewardProfileIssues("session.rewardProfile", rewardProfile)
                .forEach { errors += "${it.field}: ${it.code}" }
        }
        if (preparedLevelId != null && !preparedLevelId.matches(PREPARED_LEVEL_ID_RE)) {
            errors += "session.preparedLevelId: invalid"
        }
        if (localLevelId != null && !LOCAL_LEVEL_ID_RE.matches(localLevelId)) {
            errors += "session.localLevelId: invalid"
        }
        if (localSubjectUserId != null && !LOCAL_SUBJECT_ID_RE.matches(localSubjectUserId)) {
            errors += "session.localSubjectUserId: invalid"
        }
        if (cloudRunUid != null && !CLOUD_RUN_UID_RE.matches(cloudRunUid)) {
            errors += "session.cloudRunUid: invalid"
        }
        if (cloudRunToken != null && cloudRunToken.length > CLOUD_RUN_TOKEN_MAX_CHARS) {
            errors += "session.cloudRunToken: invalid"
        }
        if (cloudRunTokenExpiresAt < 0) errors += "session.cloudRunTokenExpiresAt: invalid"
        if (cloudRunUid != null) {
            if (cloudRunToken == null) errors += "session.cloudRunToken: required"
            if (cloudRunTokenExpiresAt <= 0) {
                errors += "session.cloudRunTokenExpiresAt: required"
            }
            if (cloudRunRequest == null) errors += "session.cloudRunRequest: required"
        }
        if (cloudAutoExtraPrompt != null && cloudRunUid == null) {
            errors += "session.cloudAutoExtraPrompt: not allowed without a cloud run"
        }
        if (items != null && items.any { !it.answerKnown } && cloudRunUid == null) {
            errors += "session.cloudRunUid: required for unanswered items"
        }
        return QuizSession(
            // v2/v3 records are upgraded on read so the next save writes the
            // current shape, while [originSchemaVersion] preserves their reward
            // semantics until the session ends.
            schemaVersion = QUIZ_SCHEMA_VERSION,
            originSchemaVersion = schema ?: QUIZ_SCHEMA_VERSION,
            id = id,
            source = source,
            createdAt = createdAt,
            updatedAt = updatedAt,
            expiresAt = expiresAt,
            status = status,
            language = language,
            config = config,
            docRevision = docRevision.coerceAtLeast(0L),
            docEtag = docEtag.takeIf { ETAG_RE.matches(it) }.orEmpty(),
            levelsEtag = levelsEtag.takeIf { ETAG_RE.matches(it) }.orEmpty(),
            dayType = dayType.takeIf { it in DAY_TYPES }.orEmpty(),
            rewardProfile = rewardProfile,
            cloudMemberId = cloudMemberId,
            qbLearnerId = qbLearnerId,
            preparedLevelId = preparedLevelId?.takeIf { it.matches(PREPARED_LEVEL_ID_RE) },
            localLevelId = localLevelId?.takeIf { it.matches(LOCAL_LEVEL_ID_RE) },
            localSubjectUserId = localSubjectUserId?.takeIf {
                it.matches(LOCAL_SUBJECT_ID_RE)
            },
            cloudRunUid = cloudRunUid?.takeIf { it.matches(CLOUD_RUN_UID_RE) },
            cloudRunToken = cloudRunToken,
            cloudRunTokenExpiresAt = cloudRunTokenExpiresAt,
            cloudAutoExtraPrompt = cloudAutoExtraPrompt,
            cloudRunRequest = cloudRunRequest,
            items = items,
            run = run,
        )
    }

    /**
 * Reads `[[utf16Index, pinyin], ...]`. Any malformed entry drops the whole
 * annotation for that field: a partial ruby line would misalign with the text,
 * while plain text is always safe.
 */
internal fun parsePinyinSpans(raw: JSONArray?, text: String): List<PinyinSpan> {
    if (raw == null || raw.length() == 0 || text.isEmpty()) return emptyList()
    val spans = ArrayList<PinyinSpan>(raw.length())
    for (i in 0 until raw.length()) {
        val entry = raw.optJSONArray(i) ?: return emptyList()
        if (entry.length() != 2) return emptyList()
        val index = entry.optInt(0, -1)
        val pinyin = entry.optString(1, "")
        if (!isAnnotatableHan(text, index)) return emptyList()
        if (pinyin.isEmpty() || pinyin.length > QUIZ_MAX_PINYIN_CHARS) return emptyList()
        if (pinyin.any { it.isWhitespace() }) return emptyList()
        spans += PinyinSpan(index, pinyin)
    }
    val sorted = spans.sortedBy { it.index }
    if (sorted.map { it.index }.distinct().size != sorted.size) return emptyList()
    return sorted
}

private fun parseOptionPinyin(raw: JSONArray?, options: List<String>): List<List<PinyinSpan>> {
    if (raw == null || options.isEmpty() || raw.length() != options.size) return emptyList()
    val result = ArrayList<List<PinyinSpan>>(options.size)
    for (i in options.indices) {
        result += parsePinyinSpans(raw.optJSONArray(i), options[i])
    }
    return result
}

private fun isAnnotatableHan(text: String, index: Int): Boolean {
    if (index !in text.indices || Character.isLowSurrogate(text[index])) return false
    val codePoint = text.codePointAt(index)
    return isHanCodePoint(codePoint)
}

private fun parseConfig(root: JSONObject, errors: MutableList<String>): QuizConfig? {
        val defaultTime = root.requiredInt("defaultTimeLimitSec", "config", errors)
        val minutesPerPoint = root.requiredInt("minutesPerPoint", "config", errors)
        val minCorrect = root.requiredInt("minCorrectCount", "config", errors)
        val maxEarned = root.requiredInt("maxEarnedMinutes", "config", errors)
        val shuffle = root.requiredBoolean("shuffleOptions", "config", errors)
        // Optional so records written before configurable answer feedback stay readable.
        // The field used to mean an auto-advance delay (5–120); old values are
        // normalized rather than rejecting the whole config or session.
        val answerDisplay = normalizeAnswerHoldSec(
            root.optInt("answerDisplaySec", QUIZ_DEFAULT_ANSWER_DISPLAY_SEC),
        )
        // v6 optional: old configs and cloud caches carry no extra hold; they
        // now pick up the product default instead of waiting for the voice floor.
        val feedbackExtraHold =
            optionalInt(root, "feedbackExtraHoldSec", "config", errors) ?: QUIZ_DEFAULT_EXTRA_HOLD_SEC
        // v4 fields are optional on read: a v2/v3 record derives them from the
        // legacy fields instead of being rejected.
        val pullCount = root.optInt("pullCount", QUIZ_DEFAULT_PULL_COUNT)
        val minutesPerQuestion = root.optInt("minutesPerQuestion", minutesPerPoint ?: 5)
        val pointsPerQuestion = root.optInt("pointsPerQuestion", 1)
        // v5 difficulty scoring is optional on read: old v4 records and cached
        // pages simply fall back to the product defaults. v4 rounds still use
        // their own settlement formula, selected by originSchemaVersion.
        val easyReward = optionalInt(root, "easyRewardMinutes", "config", errors) ?: 1
        val mediumReward = optionalInt(root, "mediumRewardMinutes", "config", errors) ?: 2
        val hardReward = optionalInt(root, "hardRewardMinutes", "config", errors) ?: 5
        val easyPenalty = optionalInt(root, "easyPenaltyMinutes", "config", errors) ?: 0
        val mediumPenalty = optionalInt(root, "mediumPenaltyMinutes", "config", errors) ?: 0
        val hardPenalty = optionalInt(root, "hardPenaltyMinutes", "config", errors) ?: 0
        val minUnlock = optionalInt(root, "minUnlockMinutes", "config", errors) ?: 0
        val extraPractice = optionalBoolean(root, "extraPracticeEnabled", "config", errors) ?: true
        // Optional: old configs, cache rows and in-flight sessions simply
        // render plain text. The writers freeze the choice into the round.
        val showPinyin = optionalBoolean(root, "showPinyin", "config", errors) ?: false
        // Optional: a record written before key hints existed uses the product
        // default instead of becoming unreadable.
        val dictationHintLetters = optionalInt(
            root,
            "dictationHintLetters",
            "config",
            errors,
        ) ?: QUIZ_DEFAULT_DICTATION_HINT_LETTERS
        if (defaultTime == null || minutesPerPoint == null || minCorrect == null ||
            maxEarned == null || shuffle == null
        ) {
            return null
        }
        if (defaultTime !in TIME_LIMIT_RANGE) errors += "config.defaultTimeLimitSec: out of range"
        if (minutesPerPoint !in 1..30) errors += "config.minutesPerPoint: out of range"
        if (minCorrect !in 1..QUIZ_MAX_ITEMS) errors += "config.minCorrectCount: out of range"
        if (maxEarned !in 1..QUIZ_MAX_EARNED_MINUTES) errors += "config.maxEarnedMinutes: out of range"
        if (pullCount !in QUIZ_MIN_PULL_COUNT..QUIZ_MAX_PULL_COUNT) {
            errors += "config.pullCount: out of range"
        }
        if (minutesPerQuestion !in 1..30) errors += "config.minutesPerQuestion: out of range"
        if (pointsPerQuestion != 1) errors += "config.pointsPerQuestion: must be 1"
        val scoreRange = 0..QUIZ_MAX_DIFFICULTY_MINUTES
        if (easyReward !in scoreRange) errors += "config.easyRewardMinutes: out of range"
        if (mediumReward !in scoreRange) errors += "config.mediumRewardMinutes: out of range"
        if (hardReward !in scoreRange) errors += "config.hardRewardMinutes: out of range"
        if (easyPenalty !in scoreRange) errors += "config.easyPenaltyMinutes: out of range"
        if (mediumPenalty !in scoreRange) errors += "config.mediumPenaltyMinutes: out of range"
        if (hardPenalty !in scoreRange) errors += "config.hardPenaltyMinutes: out of range"
        if (minUnlock !in 0..QUIZ_MAX_UNLOCK_MINUTES) {
            errors += "config.minUnlockMinutes: out of range"
        }
        if (feedbackExtraHold !in 0..QUIZ_DOC_MAX_EXTRA_HOLD_SEC) {
            errors += "config.feedbackExtraHoldSec: out of range"
        }
        if (dictationHintLetters !in
            QUIZ_DICTATION_HINT_MIN_LETTERS..QUIZ_DICTATION_HINT_MAX_LETTERS
        ) {
            errors += "config.dictationHintLetters: out of range"
        }
        return QuizConfig(
            defaultTimeLimitSec = defaultTime,
            minutesPerPoint = minutesPerPoint,
            minCorrectCount = minCorrect,
            maxEarnedMinutes = maxEarned,
            shuffleOptions = shuffle,
            answerDisplaySec = answerDisplay,
            feedbackExtraHoldSec = feedbackExtraHold,
            pullCount = pullCount,
            minutesPerQuestion = minutesPerQuestion,
            pointsPerQuestion = pointsPerQuestion,
            easyRewardMinutes = easyReward,
            mediumRewardMinutes = mediumReward,
            hardRewardMinutes = hardReward,
            easyPenaltyMinutes = easyPenalty,
            mediumPenaltyMinutes = mediumPenalty,
            hardPenaltyMinutes = hardPenalty,
            minUnlockMinutes = minUnlock,
            extraPracticeEnabled = extraPractice,
            showPinyin = showPinyin,
            dictationHintLetters = dictationHintLetters,
        )
    }

    private fun parseItems(root: JSONArray, errors: MutableList<String>): List<QuizItem>? {
        if (root.length() !in QUIZ_MIN_ITEMS..QUIZ_MAX_ITEMS) {
            errors += "items: count out of range"
            return null
        }
        val items = ArrayList<QuizItem>(root.length())
        val ids = mutableSetOf<String>()
        for (i in 0 until root.length()) {
            val item = root.optJSONObject(i)
            if (item == null) {
                errors += "items[$i]: not an object"
                continue
            }
            val prefix = "items[$i]"
            val id = item.requiredString("questionId", prefix, errors)
            val prompt = item.requiredString("prompt", prefix, errors)
            val optionsArray = item.requiredArray("options", prefix, errors)
            val answerIndexRaw = optionalInt(item, "answerIndex", prefix, errors)
            val answerIndicesArray = optionalArray(item, "answerIndices", prefix, errors)
            val hasAnswerIndex = item.has("answerIndex") && !item.isNull("answerIndex")
            val hasAnswerIndices = item.has("answerIndices") && !item.isNull("answerIndices")
            val typeText = optionalString(item, "type", prefix, errors)
            val presentationText = optionalString(item, "presentation", prefix, errors)
            // Unified QB run items ship without answers; the answer response
            // patches them in later. Every other source always knows the answer.
            val answerKnown = optionalBoolean(item, "answerKnown", prefix, errors) ?: true
            val serverJudged = optionalBoolean(item, "serverJudged", prefix, errors) ?: false
            val declaredKind = typeText?.let { raw ->
                QuizAnswerKind.fromWire(raw).also {
                    if (it == null) errors += "$prefix.type: unsupported"
                }
            }
            val presentation = when {
                presentationText == null -> QuizPresentation.CHOICE
                else -> QuizPresentation.fromWire(presentationText).also {
                    if (it == null) errors += "$prefix.presentation: unsupported"
                } ?: QuizPresentation.CHOICE
            }
            val readAloudSpec = parseReadAloudSpec(item, "readAloud", prefix, errors)
            val dictationSpec = parseDictationSpec(item, "dictation", prefix, errors)
            val explanation = item.optString("explanation", "")
            val hasListen = optionalBoolean(item, "hasListen", prefix, errors) ?: false
            val listenText = item.optString("listenText", "")
            val subject = item.optString("subject", "")
            val grade = item.optString("grade", "")
            val difficulty = item.optString("difficulty", "")
            val scopeGrade = optionalInt(item, "scopeGrade", prefix, errors)
            val scopeSemester = optionalInt(item, "scopeSemester", prefix, errors)
            val scopeSubject = item.optString("scopeSubject", "").trim().uppercase()
            val scopeTextbook = item.optString("scopeTextbook", "").trim().uppercase()
            val scopeType = item.optString("scopeType", "").trim().uppercase()
            val scopeUnitNo = optionalInt(item, "scopeUnitNo", prefix, errors)
            val points = item.requiredInt("points", prefix, errors)
            val timeLimit = item.requiredInt("timeLimitSec", prefix, errors)
            val recommended = item.optInt("recommendedTimeSec", timeLimit ?: 60)
            val cacheId = item.optString("cacheId", "").take(64)
            val sourceKind = item.optString("sourceKind", "").take(32)
            val sourceRef = item.optString("sourceRef", "").take(128)
            // Visuals are lenient on read: an unknown or malformed visual only
            // removes the picture, never the text question or the whole bank.
            val visual = QuizVisualCodec.parseOrNull(item.optJSONObject("visual"))
            if (id == null || prompt == null || optionsArray == null ||
                points == null || timeLimit == null
            ) {
                continue
            }
            val options = ArrayList<String>(optionsArray.length())
            for (j in 0 until optionsArray.length()) {
                val option = optionsArray.opt(j)
                if (option !is String) {
                    errors += "$prefix.options[$j]: not a string"
                } else {
                    options += option
                }
            }
            if (!ids.add(id)) errors += "$prefix.questionId: duplicate"
            if (!QUESTION_ID_RE.matches(id)) errors += "$prefix.questionId: invalid"
            val answerKind = declaredKind ?: when {
                presentation == QuizPresentation.READ_ALOUD -> QuizAnswerKind.READ_ALOUD
                presentation == QuizPresentation.DICTATION -> QuizAnswerKind.DICTATION
                hasAnswerIndices -> QuizAnswerKind.MULTIPLE
                else -> QuizAnswerKind.SINGLE
            }
            val isReadAloud = answerKind == QuizAnswerKind.READ_ALOUD ||
                presentation == QuizPresentation.READ_ALOUD
            val isDictation = answerKind == QuizAnswerKind.DICTATION ||
                presentation == QuizPresentation.DICTATION
            // Dictation checks its prompt in the type-specific branch: remote
            // items intentionally ship an empty prompt until the server answers.
            if (!isDictation && (prompt.isBlank() || prompt.length > QUIZ_MAX_PROMPT_CHARS)) {
                errors += "$prefix.prompt: invalid"
            }
            if (presentation == QuizPresentation.READ_ALOUD &&
                answerKind != QuizAnswerKind.READ_ALOUD
            ) {
                errors += "$prefix.presentation: read-aloud requires type=read_aloud"
            }
            if (answerKind == QuizAnswerKind.READ_ALOUD &&
                presentation != QuizPresentation.READ_ALOUD
            ) {
                errors += "$prefix.presentation: read-aloud required"
            }
            if (presentation == QuizPresentation.DICTATION &&
                answerKind != QuizAnswerKind.DICTATION
            ) {
                errors += "$prefix.presentation: dictation requires type=dictation"
            }
            if (answerKind == QuizAnswerKind.DICTATION &&
                presentation != QuizPresentation.DICTATION
            ) {
                errors += "$prefix.presentation: dictation required"
            }
            if (!isReadAloud && readAloudSpec != null) {
                errors += "$prefix.readAloud: only allowed for read-aloud"
            }
            if (!isDictation && dictationSpec != null) {
                errors += "$prefix.dictation: only allowed for dictation"
            }
            if (isReadAloud) {
                if (options.isNotEmpty()) errors += "$prefix.options: read-aloud must be empty"
            } else if (isDictation) {
                if (options.isNotEmpty()) errors += "$prefix.options: dictation must be empty"
            } else {
                if (options.size !in QUIZ_MIN_OPTIONS..QUIZ_MAX_OPTIONS) {
                    errors += "$prefix.options: count out of range"
                }
                if (options.any { it.isBlank() || it.length > QUIZ_MAX_OPTION_CHARS }) {
                    errors += "$prefix.options: invalid text"
                }
                if (options.map { it.trim().lowercase() }.toSet().size != options.size) {
                    errors += "$prefix.options: duplicate"
                }
            }
            val answerIndices = mutableListOf<Int>()
            if (isReadAloud) {
                if (!answerKnown) {
                    errors += "$prefix.answerKnown: read-aloud answer is always known"
                }
                if (hasAnswerIndex || hasAnswerIndices) {
                    errors += "$prefix.answer: not allowed for read-aloud"
                }
                if (serverJudged) errors += "$prefix.serverJudged: not allowed for read-aloud"
                if (hasListen || listenText.isNotEmpty()) {
                    errors += "$prefix.listen: not allowed for read-aloud"
                }
                if (readAloudSpec == null) errors += "$prefix.readAloud: required"
                if (difficulty != "easy" && difficulty != "medium" &&
                    difficulty != "hard"
                ) {
                    errors += "$prefix.difficulty: read-aloud requires easy, medium or hard"
                }
                if (readAloudSpec != null) {
                    if (readAloudSpec.language != "en") {
                        errors += "$prefix.readAloud.language: unsupported"
                    }
                    if (readAloudSpec.passScore !in
                        QUIZ_MIN_READ_ALOUD_PASS_SCORE..QUIZ_MAX_READ_ALOUD_PASS_SCORE
                    ) {
                        errors += "$prefix.readAloud.passScore: out of range"
                    }
                    if (readAloudSpec.maxRecordSec !in
                        QUIZ_MIN_READ_ALOUD_RECORD_SEC..QUIZ_MAX_READ_ALOUD_RECORD_SEC
                    ) {
                        errors += "$prefix.readAloud.maxRecordSec: out of range"
                    }
                    if (timeLimit < readAloudSpec.maxRecordSec + 2) {
                        errors += "$prefix.timeLimitSec: too short for recording"
                    }
                    if (recommended < readAloudSpec.maxRecordSec + 2) {
                        errors += "$prefix.recommendedTimeSec: too short for recording"
                    }
                }
            } else if (isDictation) {
                if (hasAnswerIndex || hasAnswerIndices) {
                    errors += "$prefix.answer: not allowed for dictation"
                }
                if (hasListen || listenText.isNotEmpty()) {
                    errors += "$prefix.listen: not allowed for dictation"
                }
                if (dictationSpec == null) errors += "$prefix.dictation: required"
                if (difficulty != "easy" && difficulty != "medium" &&
                    difficulty != "hard"
                ) {
                    errors += "$prefix.difficulty: dictation requires easy, medium or hard"
                }
                // Remote dictation (QB-judged) withholds the spelling until the
                // answer response: the prompt must stay empty before that point
                // and carry the server's correct text afterwards. Local
                // dictation always knows the answer up front.
                if (!answerKnown && !serverJudged) {
                    errors += "$prefix.serverJudged: required for a withheld dictation answer"
                }
                if (answerKnown) {
                    if (!QuizDictationText.isValidPrompt(prompt)) {
                        errors += "$prefix.prompt: invalid dictation spelling"
                    }
                } else if (prompt.isNotEmpty()) {
                    errors += "$prefix.prompt: must be empty before the server reveals it"
                }
                if (dictationSpec != null) {
                    if (dictationSpec.language != "en") {
                        errors += "$prefix.dictation.language: unsupported"
                    }
                    if (dictationSpec.meaning.isBlank()) {
                        errors += "$prefix.dictation.meaning: required"
                    }
                    // Per-word phonetics describe the words that own letter
                    // slots; a wrong count would shift every later hint.
                    if (answerKnown && dictationSpec.wordPhonetics.isNotEmpty() &&
                        dictationSpec.wordPhonetics.size !=
                        QuizDictationText.letterWordCount(prompt)
                    ) {
                        errors += "$prefix.dictation.wordPhonetics: word count mismatch"
                    }
                }
            } else if (!answerKnown) {
                if (hasAnswerIndex || hasAnswerIndices) {
                    errors += "$prefix.answer: not allowed before the server grades the item"
                }
            } else if (answerIndicesArray != null) {
                for (j in 0 until answerIndicesArray.length()) {
                    val raw = answerIndicesArray.opt(j)
                    if (raw !is Number || raw.toDouble() != raw.toLong().toDouble()) {
                        errors += "$prefix.answerIndices[$j]: not an integer"
                    } else {
                        answerIndices += raw.toInt()
                    }
                }
                if (answerIndices.size != answerIndicesArray.length()) {
                    // Keep the error concrete even when a mixed array also
                    // contains valid integers.
                    errors += "$prefix.answerIndices: invalid"
                }
                if (answerIndices.any { it !in options.indices }) {
                    errors += "$prefix.answerIndices: out of range"
                }
                if (answerIndices.distinct().size != answerIndices.size) {
                    errors += "$prefix.answerIndices: duplicate"
                }
                answerIndices.sort()
            }
            val answerIndex = if (isReadAloud || isDictation || !answerKnown) {
                // Read-aloud and dictation have no option answer; QB items have
                // no answer until the server judges the submission.
                -1
            } else when (answerKind) {
                QuizAnswerKind.READ_ALOUD, QuizAnswerKind.DICTATION -> -1
                QuizAnswerKind.SINGLE -> {
                    if (hasAnswerIndices && answerIndices.isNotEmpty()) {
                        errors += "$prefix.answerIndices: not allowed for single"
                    }
                    if (!hasAnswerIndex || answerIndexRaw == null) {
                        errors += "$prefix.answerIndex: required"
                    } else if (answerIndexRaw !in options.indices) {
                        errors += "$prefix.answerIndex: out of range"
                    }
                    answerIndexRaw
                }
                QuizAnswerKind.MULTIPLE -> {
                    if (!hasAnswerIndices || answerIndicesArray == null) {
                        errors += "$prefix.answerIndices: required"
                    } else if (serverJudged) {
                        // Answers written back by the QB run judge follow the
                        // QB contract: at least two correct options, every
                        // option allowed to be correct.
                        if (answerIndices.size !in 2..options.size) {
                            errors += "$prefix.answerIndices: count out of range"
                        }
                    } else {
                        if (answerIndices.size !in 2..options.lastIndex) {
                            errors += "$prefix.answerIndices: count out of range"
                        }
                        if (options.size < 3) {
                            errors += "$prefix.options: multiple-choice requires at least 3"
                        }
                        if (answerIndices.size == options.size) {
                            errors += "$prefix.answerIndices: must leave a distractor"
                        }
                    }
                    val first = answerIndices.firstOrNull() ?: answerIndexRaw
                    if (first != null && hasAnswerIndex && answerIndexRaw != null &&
                        answerIndexRaw != first
                    ) {
                        errors += "$prefix.answerIndex: mismatch"
                    }
                    first
                }
            }
            if (explanation.length > QUIZ_MAX_EXPLANATION_CHARS) errors += "$prefix.explanation: too long"
            if (listenText.length > QUIZ_MAX_LISTEN_TEXT_CHARS) errors += "$prefix.listenText: too long"
            if (subject.length > 32 || grade.length > 32 || difficulty.length > 16) {
                errors += "$prefix.metadata: too long"
            }
            if (difficulty.isNotEmpty() && difficulty !in DIFFICULTIES) {
                errors += "$prefix.difficulty: invalid"
            }
            val hasAnyScope = scopeGrade != null || scopeSemester != null ||
                scopeSubject.isNotEmpty() || scopeTextbook.isNotEmpty() ||
                scopeType.isNotEmpty() || scopeUnitNo != null
            val normalizedScope = if (hasAnyScope) {
                if (scopeGrade == null || scopeSemester == null || scopeSubject.isEmpty() ||
                    scopeTextbook.isEmpty() || scopeType.isEmpty()
                ) {
                    errors += "$prefix.scope: incomplete"
                    null
                } else {
                    QuizAnswerScope.create(
                        grade = scopeGrade,
                        semester = scopeSemester,
                        subject = scopeSubject,
                        textbook = scopeTextbook,
                        scopeType = scopeType,
                        unitNo = scopeUnitNo,
                        difficulty = null,
                    ).also {
                        if (it == null) errors += "$prefix.scope: invalid"
                    }
                }
            } else {
                null
            }
            if (points !in 1..5) errors += "$prefix.points: out of range"
            if (timeLimit !in TIME_LIMIT_RANGE) errors += "$prefix.timeLimitSec: out of range"
            if (recommended !in TIME_LIMIT_RANGE) errors += "$prefix.recommendedTimeSec: out of range"
            val optionOrder = item.optJSONArray("optionOrder")?.let { orderArray ->
                val order = (0 until orderArray.length()).map { orderArray.optInt(it, -1) }
                when {
                    order.isEmpty() -> emptyList()
                    order.size == options.size && order.toSet() == options.indices.toSet() -> order
                    else -> {
                        errors += "$prefix.optionOrder: invalid"
                        emptyList()
                    }
                }
            } ?: emptyList()
            // Pinyin is a derived display layer: malformed spans drop the
            // annotation, never the question.
            val promptPinyin = parsePinyinSpans(item.optJSONArray("promptPinyin"), prompt)
            val optionPinyin = parseOptionPinyin(item.optJSONArray("optionPinyin"), options)
            val explanationPinyin =
                parsePinyinSpans(item.optJSONArray("explanationPinyin"), explanation)
            val listenTextPinyin =
                parsePinyinSpans(item.optJSONArray("listenTextPinyin"), listenText)
            items += QuizItem(
                questionId = id,
                prompt = prompt,
                options = options,
                // An invalid answer always leaves an error behind; the
                // placeholder keeps construction total without changing the
                // failure result.
                answerIndex = answerIndex ?: 0,
                explanation = explanation,
                subject = subject,
                grade = grade,
                difficulty = difficulty,
                scopeGrade = normalizedScope?.grade ?: scopeGrade,
                scopeSemester = normalizedScope?.semester ?: scopeSemester,
                scopeSubject = normalizedScope?.subject ?: scopeSubject,
                scopeTextbook = normalizedScope?.textbook ?: scopeTextbook,
                scopeType = normalizedScope?.scopeType ?: scopeType,
                scopeUnitNo = normalizedScope?.unitNo ?: scopeUnitNo,
                points = points,
                timeLimitSec = timeLimit,
                recommendedTimeSec = recommended,
                cacheId = cacheId,
                sourceKind = sourceKind,
                sourceRef = sourceRef,
                optionOrder = optionOrder,
                answerIndices = if (answerKind == QuizAnswerKind.MULTIPLE) answerIndices else emptyList(),
                answerKind = answerKind,
                presentation = presentation,
                visual = visual,
                answerKnown = answerKnown,
                serverJudged = serverJudged,
                hasListen = hasListen,
                listenText = listenText,
                promptPinyin = promptPinyin,
                optionPinyin = optionPinyin,
                explanationPinyin = explanationPinyin,
                listenTextPinyin = listenTextPinyin,
                readAloud = readAloudSpec,
                dictation = dictationSpec,
            )
        }
        return if (errors.isEmpty()) items else null
    }

    private fun parseReadAloudSpec(
        root: JSONObject,
        name: String,
        prefix: String,
        errors: MutableList<String>,
    ): QuizReadAloudSpec? {
        if (!root.has(name) || root.isNull(name)) return null
        val obj = root.optJSONObject(name)
        if (obj == null) {
            errors += "$prefix.$name: not an object"
            return null
        }
        val language = optionalString(obj, "language", "$prefix.$name", errors)
            ?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "en"
        val phonetic = optionalString(obj, "phonetic", "$prefix.$name", errors) ?: ""
        val meaning = optionalString(obj, "meaning", "$prefix.$name", errors) ?: ""
        val passScore = obj.requiredInt("passScore", "$prefix.$name", errors)
        val maxRecordSec = obj.requiredInt("maxRecordSec", "$prefix.$name", errors)
        if (phonetic.length > QUIZ_MAX_PHONETIC_CHARS) {
            errors += "$prefix.$name.phonetic: too long"
        }
        if (meaning.length > QUIZ_MAX_MEANING_CHARS) {
            errors += "$prefix.$name.meaning: too long"
        }
        if (passScore == null || maxRecordSec == null) return null
        val wordPhonetics = ArrayList<String>()
        val wordPhoneticsArray = optionalArray(obj, "wordPhonetics", "$prefix.$name", errors)
        if (wordPhoneticsArray != null) {
            for (index in 0 until wordPhoneticsArray.length()) {
                val value = wordPhoneticsArray.opt(index)
                if (value !is String) {
                    errors += "$prefix.$name.wordPhonetics[$index]: not a string"
                    continue
                }
                val text = value.trim()
                if (text.isEmpty()) {
                    errors += "$prefix.$name.wordPhonetics[$index]: empty"
                    continue
                }
                if (text.length > QUIZ_MAX_PHONETIC_CHARS) {
                    errors += "$prefix.$name.wordPhonetics[$index]: too long"
                    continue
                }
                wordPhonetics += text
            }
        }
        return QuizReadAloudSpec(
            language = language,
            phonetic = phonetic,
            meaning = meaning,
            passScore = passScore,
            maxRecordSec = maxRecordSec,
            wordPhonetics = wordPhonetics,
        )
    }

    private fun parseDictationSpec(
        root: JSONObject,
        name: String,
        prefix: String,
        errors: MutableList<String>,
    ): QuizDictationSpec? {
        if (!root.has(name) || root.isNull(name)) return null
        val obj = root.optJSONObject(name)
        if (obj == null) {
            errors += "$prefix.$name: not an object"
            return null
        }
        val language = optionalString(obj, "language", "$prefix.$name", errors)
            ?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "en"
        val phonetic = optionalString(obj, "phonetic", "$prefix.$name", errors) ?: ""
        val meaning = optionalString(obj, "meaning", "$prefix.$name", errors) ?: ""
        if (phonetic.length > QUIZ_MAX_PHONETIC_CHARS) {
            errors += "$prefix.$name.phonetic: too long"
        }
        if (meaning.length > QUIZ_MAX_MEANING_CHARS) {
            errors += "$prefix.$name.meaning: too long"
        }
        val wordPhonetics = ArrayList<String>()
        val wordPhoneticsArray = optionalArray(obj, "wordPhonetics", "$prefix.$name", errors)
        if (wordPhoneticsArray != null) {
            for (index in 0 until wordPhoneticsArray.length()) {
                val value = wordPhoneticsArray.opt(index)
                if (value !is String) {
                    errors += "$prefix.$name.wordPhonetics[$index]: not a string"
                    continue
                }
                val text = value.trim()
                if (text.isEmpty()) {
                    errors += "$prefix.$name.wordPhonetics[$index]: empty"
                    continue
                }
                if (text.length > QUIZ_MAX_PHONETIC_CHARS) {
                    errors += "$prefix.$name.wordPhonetics[$index]: too long"
                    continue
                }
                wordPhonetics += text
            }
        }
        return QuizDictationSpec(
            language = language,
            phonetic = phonetic,
            meaning = meaning,
            wordPhonetics = wordPhonetics,
        )
    }

    private fun parseRun(root: JSONObject, errors: MutableList<String>): QuizRun? {
        val startedAt = root.requiredLong("startedAt", "run", errors)
        val startedDate = root.requiredString("startedDate", "run", errors)
        val index = root.requiredInt("index", "run", errors)
        val correct = root.requiredInt("correctCount", "run", errors)
        val points = root.requiredInt("earnedPoints", "run", errors)
        val minutes = root.requiredInt("earnedMinutes", "run", errors)
        val earnedSeconds = root.optInt("earnedSeconds", 0)
        val deadline = root.requiredLong("deadlineAt", "run", errors)
        val savedRemaining = root.optLong("savedRemainingMs", 0L)
        val savedAt = root.optLong("savedAt", 0L)
        val feedbackOpen = root.optBoolean("feedbackOpen", false)
        val feedbackRemaining = root.optLong("feedbackRemainingMs", 0L)
        val errorCode = root.optString("startErrorCode", "").ifBlank { null }
        val errorMessage = root.optString("startErrorMessage", "").ifBlank { null }
        val configVersion = root.optLong("configVersion", 0L)
        val subs = ArrayList<QuizSubmission>()
        val array = root.optionalArray("submissions", errors)
        if (array != null) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i)
                if (obj == null) {
                    errors += "run.submissions[$i]: not an object"
                    continue
                }
                val prefix = "run.submissions[$i]"
                val questionId = obj.requiredString("questionId", prefix, errors)
                val selected = if (obj.isNull("selectedIndex")) null else obj.requiredInt("selectedIndex", prefix, errors)
                val selectedIndicesArray = optionalArray(obj, "selectedIndices", prefix, errors)
                val selectedIndices = mutableListOf<Int>()
                if (selectedIndicesArray != null) {
                    for (j in 0 until selectedIndicesArray.length()) {
                        val raw = selectedIndicesArray.opt(j)
                        if (raw !is Number || raw.toDouble() != raw.toLong().toDouble()) {
                            errors += "$prefix.selectedIndices[$j]: not an integer"
                        } else {
                            selectedIndices += raw.toInt()
                        }
                    }
                    if (selectedIndices.size != selectedIndicesArray.length()) {
                        errors += "$prefix.selectedIndices: invalid"
                    }
                    if (selectedIndices.distinct().size != selectedIndices.size) {
                        errors += "$prefix.selectedIndices: duplicate"
                    }
                    selectedIndices.sort()
                }
                val isCorrect = obj.requiredBoolean("correct", prefix, errors)
                val timedOut = obj.requiredBoolean("timedOut", prefix, errors)
                val answeredAt = obj.requiredLong("answeredAt", prefix, errors)
                // Null on v5 records; v6 always freezes the nominal hold.
                val holdMs = if (obj.has("feedbackHoldMs") && !obj.isNull("feedbackHoldMs")) {
                    obj.requiredLong("feedbackHoldMs", prefix, errors)
                } else {
                    null
                }
                if (holdMs != null && holdMs !in 0..QUIZ_MAX_FEEDBACK_HOLD_MS) {
                    errors += "$prefix.feedbackHoldMs: out of range"
                }
                // Per-answer amounts mirror the unified server's judgement; absent
                // on local/legacy submissions and optional on the wire.
                val rewardSeconds = obj.optInt("rewardSeconds", 0)
                val penaltySeconds = obj.optInt("penaltySeconds", 0)
                val score = optionalInt(obj, "score", prefix, errors)
                if (score != null && score !in 0..100) {
                    errors += "$prefix.score: out of range"
                }
                val textAnswer = optionalString(obj, "textAnswer", prefix, errors)
                if (textAnswer != null && !QuizDictationText.isValidInput(textAnswer)) {
                    errors += "$prefix.textAnswer: invalid"
                }
                if (rewardSeconds !in 0..QUIZ_DOC_MAX_MAX_EARNED_SECONDS) {
                    errors += "$prefix.rewardSeconds: out of range"
                }
                if (penaltySeconds !in 0..QUIZ_DOC_MAX_MAX_EARNED_SECONDS) {
                    errors += "$prefix.penaltySeconds: out of range"
                }
                if (questionId != null && isCorrect != null && timedOut != null && answeredAt != null) {
                    subs += QuizSubmission(
                        questionId = questionId,
                        selectedIndex = selected,
                        correct = isCorrect,
                        timedOut = timedOut,
                        answeredAt = answeredAt,
                        feedbackHoldMs = holdMs,
                        selectedIndices = selectedIndices,
                        rewardSeconds = rewardSeconds,
                        penaltySeconds = penaltySeconds,
                        score = score,
                        textAnswer = textAnswer,
                    )
                }
            }
        }
        if (startedAt == null || startedDate == null || index == null || correct == null ||
            points == null || minutes == null || deadline == null
        ) {
            return null
        }
        if (!DATE_RE.matches(startedDate)) errors += "run.startedDate: invalid"
        if (startedAt <= 0 || deadline <= 0 || deadline < startedAt) errors += "run.deadlineAt: invalid"
        if (index !in 0..QUIZ_MAX_ITEMS) errors += "run.index: out of range"
        if (correct !in 0..QUIZ_MAX_ITEMS || points !in 0..QUIZ_MAX_ITEMS * 5) {
            errors += "run.score: out of range"
        }
        if (minutes !in 0..180) errors += "run.earnedMinutes: out of range"
        if (earnedSeconds !in 0..QUIZ_DOC_MAX_MAX_EARNED_SECONDS) {
            errors += "run.earnedSeconds: out of range"
        }
        if (savedRemaining < 0 || savedAt < 0) errors += "run.saved: invalid"
        if (feedbackRemaining < 0) errors += "run.feedbackRemainingMs: invalid"
        if (feedbackOpen && subs.isEmpty()) errors += "run.feedbackOpen: missing submission"
        return QuizRun(
            startedAt = startedAt,
            startedDate = startedDate,
            index = index,
            correctCount = correct,
            earnedPoints = points,
            earnedMinutes = minutes,
            earnedSeconds = earnedSeconds,
            deadlineAt = deadline,
            savedRemainingMs = savedRemaining,
            savedAt = savedAt,
            feedbackOpen = feedbackOpen,
            feedbackRemainingMs = feedbackRemaining,
            startErrorCode = errorCode?.take(32),
            startErrorMessage = errorMessage?.take(160),
            configVersion = configVersion.coerceAtLeast(0L),
            submissions = subs,
        )
    }

    fun encodeConfig(config: QuizConfig): JSONObject = encodeConfig(config, includeScoring = true)

    /**
     * The cloud wire contract still knows only the single-rate v4 shape. Local
     * difficulty scoring must not leak into uploads until the backend owns the
     * same fields, so the binding report uses this stripped snapshot.
     */
    fun encodeLegacyConfig(config: QuizConfig): JSONObject =
        encodeConfig(config, includeScoring = false)

    private fun encodeConfig(config: QuizConfig, includeScoring: Boolean): JSONObject = JSONObject()
        .put("defaultTimeLimitSec", config.defaultTimeLimitSec)
        .put("minutesPerPoint", config.minutesPerPoint)
        .put("minCorrectCount", config.minCorrectCount)
        .put("maxEarnedMinutes", config.maxEarnedMinutes)
        .put("shuffleOptions", config.shuffleOptions)
        .put("answerDisplaySec", config.answerDisplaySec)
        .put("pullCount", config.pullCount)
        .put("minutesPerQuestion", config.minutesPerQuestion)
        .put("pointsPerQuestion", config.pointsPerQuestion)
        .apply {
            if (!includeScoring) return@apply
            put("feedbackExtraHoldSec", config.feedbackExtraHoldSec)
            put("easyRewardMinutes", config.easyRewardMinutes)
            put("mediumRewardMinutes", config.mediumRewardMinutes)
            put("hardRewardMinutes", config.hardRewardMinutes)
            put("easyPenaltyMinutes", config.easyPenaltyMinutes)
            put("mediumPenaltyMinutes", config.mediumPenaltyMinutes)
            put("hardPenaltyMinutes", config.hardPenaltyMinutes)
            put("minUnlockMinutes", config.minUnlockMinutes)
            // Local only. Omitted while on so an upgrade does not change the
            // content hash of an in-flight session; an opt-out is explicit.
            if (!config.extraPracticeEnabled) put("extraPracticeEnabled", false)
            // Off is the historical default: omitting it keeps the content
            // hash of every pre-pinyin session unchanged.
            if (config.showPinyin) put("showPinyin", true)
            // Default 2 is the product default; omitting it keeps the content
            // hash of every pre-hint session unchanged.
            if (config.dictationHintLetters != QUIZ_DEFAULT_DICTATION_HINT_LETTERS) {
                put("dictationHintLetters", config.dictationHintLetters)
            }
        }

    /** Decodes stored challenge defaults; returns null when a field is out of range. */
    fun decodeConfig(root: JSONObject): QuizConfig? {
        val errors = mutableListOf<String>()
        val config = parseConfig(root, errors)
        return if (errors.isEmpty()) config else null
    }

    /** Decodes one cached item; null means the stored row is corrupt. */
    fun decodeItem(raw: String): QuizItem? {
        if (raw.isBlank()) return null
        val array = runCatching { JSONArray().put(org.json.JSONObject(raw)) }.getOrNull() ?: return null
        val errors = mutableListOf<String>()
        return parseItems(array, errors)?.firstOrNull()?.takeIf { errors.isEmpty() }
    }

    fun encodeItem(item: QuizItem): JSONObject = JSONObject()
        .put("questionId", item.questionId)
        .put("prompt", item.prompt)
        .put("options", JSONArray(item.options))
        .apply {
            if (!item.answerKnown) {
                // Unified QB run item: the answer is withheld until the server
                // judges the submission. The explicit kind makes an old APK
                // reject the item (it requires an answer) instead of grading it.
                put("answerKnown", false)
                put("type", item.answerKind.wire)
                put("presentation", item.presentation.wire)
                // Remote dictation still needs its visible prompt data
                // (phonetic / meaning) while the spelling stays hidden.
                if (item.isDictation) {
                    put(
                        "dictation",
                        encodeDictation(
                            item.dictation ?: error("dictation item missing its spec"),
                        ),
                    )
                }
            } else if (item.isReadAloud) {
                // No answerIndex/answerIndices: an old APK must reject the
                // unknown type instead of grading it as a choice question.
                put("type", QuizAnswerKind.READ_ALOUD.wire)
                put("presentation", QuizPresentation.READ_ALOUD.wire)
                put(
                    "readAloud",
                    encodeReadAloud(
                        item.readAloud ?: error("read-aloud item missing its spec"),
                    ),
                )
            } else if (item.isDictation) {
                // The spelling answer is `prompt`, so no answerIndex is written;
                // an old APK rejects the unknown type instead of grading it.
                put("type", QuizAnswerKind.DICTATION.wire)
                put("presentation", QuizPresentation.DICTATION.wire)
                put(
                    "dictation",
                    encodeDictation(
                        item.dictation ?: error("dictation item missing its spec"),
                    ),
                )
            } else if (item.isMultipleChoice) {
                // Deliberately omit answerIndex: an old APK then rejects the
                // item instead of grading it as a single-choice question.
                put("type", item.answerKind.wire)
                put("presentation", item.presentation.wire)
                put("answerIndices", JSONArray(item.answerIndices))
            } else {
                // Keep the legacy single-choice wire byte-for-byte compatible.
                put("answerIndex", item.answerIndex)
            }
            // Only QB-judged answers use the server's answer shape; omitting
            // the flag keeps every local item on the strict wire contract.
            if (item.serverJudged) put("serverJudged", true)
        }
        .put("explanation", item.explanation)
        .put("subject", item.subject)
        .put("grade", item.grade)
        .put("difficulty", item.difficulty)
        .apply {
            // 只有新题库条目带范围元数据；旧条目保持旧 wire 形状。
            if (item.scopeGrade != null) put("scopeGrade", item.scopeGrade)
            if (item.scopeSemester != null) put("scopeSemester", item.scopeSemester)
            if (item.scopeSubject.isNotEmpty()) put("scopeSubject", item.scopeSubject)
            if (item.scopeTextbook.isNotEmpty()) put("scopeTextbook", item.scopeTextbook)
            if (item.scopeType.isNotEmpty()) put("scopeType", item.scopeType)
            if (item.scopeUnitNo != null) put("scopeUnitNo", item.scopeUnitNo)
        }
        .put("points", item.points)
        .put("timeLimitSec", item.timeLimitSec)
        .put("recommendedTimeSec", item.recommendedTimeSec)
        .put("cacheId", item.cacheId)
        .put("sourceKind", item.sourceKind)
        .put("sourceRef", item.sourceRef)
        .apply {
            // Omit the identity order so cached/unshuffled items keep the
            // pre-existing wire shape.
            if (item.optionOrder.isNotEmpty()) {
                put("optionOrder", JSONArray(item.optionOrder))
            }
        }
        .apply {
            // Text-only questions keep the exact legacy wire shape.
            item.visual?.let { put("visual", QuizVisualCodec.encode(it)) }
        }
        .apply {
            // Listening metadata is QB-only; omitting the defaults keeps every
            // local record on the pre-listening wire shape.
            if (item.hasListen) put("hasListen", true)
            if (item.listenText.isNotEmpty()) put("listenText", item.listenText)
            // Annotations are absent on every pre-pinyin item, so their wire
            // shape and content hash stay byte-for-byte unchanged.
            if (item.promptPinyin.isNotEmpty()) {
                put("promptPinyin", encodePinyinSpans(item.promptPinyin))
            }
            if (item.optionPinyin.isNotEmpty()) {
                put("optionPinyin", JSONArray().apply {
                    item.optionPinyin.forEach { put(encodePinyinSpans(it)) }
                })
            }
            if (item.explanationPinyin.isNotEmpty()) {
                put("explanationPinyin", encodePinyinSpans(item.explanationPinyin))
            }
            if (item.listenTextPinyin.isNotEmpty()) {
                put("listenTextPinyin", encodePinyinSpans(item.listenTextPinyin))
            }
        }

    private fun encodePinyinSpans(spans: List<PinyinSpan>): JSONArray = JSONArray().apply {
        spans.forEach { span -> put(JSONArray().put(span.index).put(span.pinyin)) }
    }

    private fun encodeReadAloud(spec: QuizReadAloudSpec): JSONObject = JSONObject()
        .put("language", spec.language)
        .apply {
            if (spec.phonetic.isNotEmpty()) put("phonetic", spec.phonetic)
            if (spec.meaning.isNotEmpty()) put("meaning", spec.meaning)
            if (spec.wordPhonetics.isNotEmpty()) {
                put("wordPhonetics", JSONArray(spec.wordPhonetics))
            }
        }
        .put("passScore", spec.passScore)
        .put("maxRecordSec", spec.maxRecordSec)

    private fun encodeDictation(spec: QuizDictationSpec): JSONObject = JSONObject()
        .put("language", spec.language)
        .apply {
            if (spec.phonetic.isNotEmpty()) put("phonetic", spec.phonetic)
            if (spec.meaning.isNotEmpty()) put("meaning", spec.meaning)
            if (spec.wordPhonetics.isNotEmpty()) {
                put("wordPhonetics", JSONArray(spec.wordPhonetics))
            }
        }

    private fun encodeRun(run: QuizRun): JSONObject = JSONObject()
        .put("startedAt", run.startedAt)
        .put("startedDate", run.startedDate)
        .put("index", run.index)
        .put("correctCount", run.correctCount)
        .put("earnedPoints", run.earnedPoints)
        .put("earnedMinutes", run.earnedMinutes)
        .put("earnedSeconds", run.earnedSeconds)
        .put("deadlineAt", run.deadlineAt)
        .put("savedRemainingMs", run.savedRemainingMs)
        .put("savedAt", run.savedAt)
        .put("feedbackOpen", run.feedbackOpen)
        .put("feedbackRemainingMs", run.feedbackRemainingMs)
        .put("startErrorCode", run.startErrorCode ?: JSONObject.NULL)
        .put("startErrorMessage", run.startErrorMessage ?: JSONObject.NULL)
        .put("configVersion", run.configVersion)
        .put("submissions", JSONArray().apply {
            run.submissions.forEach { sub ->
                put(
                    JSONObject()
                        .put("questionId", sub.questionId)
                        .put("selectedIndex", sub.selectedIndex ?: JSONObject.NULL)
                        .put("correct", sub.correct)
                        .put("timedOut", sub.timedOut)
                        .put("answeredAt", sub.answeredAt)
                        .put("feedbackHoldMs", sub.feedbackHoldMs ?: JSONObject.NULL)
                        .apply {
                            // Omit the empty collection so single-choice
                            // submissions keep their old wire shape.
                            if (sub.selectedIndices.isNotEmpty()) {
                                put("selectedIndices", JSONArray(sub.selectedIndices))
                            }
                            // Same for unified-only per-answer amounts.
                            if (sub.rewardSeconds > 0) put("rewardSeconds", sub.rewardSeconds)
                            if (sub.penaltySeconds > 0) put("penaltySeconds", sub.penaltySeconds)
                            // Read-aloud only; choices keep their old wire.
                            sub.score?.let { put("score", it) }
                            // Dictation only; every other kind keeps its wire.
                            sub.textAnswer?.let { put("textAnswer", it) }
                        },
                )
            }
        })

    private fun JSONObject.optionalLong(name: String, fallback: Long): Long {
        if (!has(name) || isNull(name)) return fallback
        val value = opt(name)
        if (value !is Number || value.toDouble() != value.toLong().toDouble()) return fallback
        return value.toLong()
    }

    private fun encodeRewardProfile(profile: QuizRewardProfile): JSONObject = JSONObject()
        .put("correctSeconds", encodeDifficultySeconds(profile.correctSeconds))
        .put("penaltySeconds", encodeDifficultySeconds(profile.penaltySeconds))
        .put("maxEarnedSeconds", profile.maxEarnedSeconds)
        .put("minUnlockSeconds", profile.minUnlockSeconds)

    private fun encodeDifficultySeconds(value: QuizDifficultySeconds): JSONObject = JSONObject()
        .put("easy", value.easy)
        .put("medium", value.medium)
        .put("hard", value.hard)

    private fun parseRewardProfile(
        root: JSONObject,
        errors: MutableList<String>,
    ): QuizRewardProfile? {
        if (!root.has("rewardProfile") || root.isNull("rewardProfile")) return null
        val obj = root.optJSONObject("rewardProfile")
        if (obj == null) {
            errors += "session.rewardProfile: not an object"
            return null
        }
        val correct = parseDifficultySeconds(obj, "correctSeconds", errors) ?: return null
        val penalty = parseDifficultySeconds(obj, "penaltySeconds", errors) ?: return null
        val maxEarned = optionalInt(obj, "maxEarnedSeconds", "session.rewardProfile", errors)
        val minUnlock = optionalInt(obj, "minUnlockSeconds", "session.rewardProfile", errors)
        if (maxEarned == null || minUnlock == null) return null
        return QuizRewardProfile(
            correctSeconds = correct,
            penaltySeconds = penalty,
            maxEarnedSeconds = maxEarned,
            minUnlockSeconds = minUnlock,
        )
    }

    private fun parseDifficultySeconds(
        root: JSONObject,
        name: String,
        errors: MutableList<String>,
    ): QuizDifficultySeconds? {
        val obj = root.optJSONObject(name)
        if (obj == null) {
            errors += "session.rewardProfile.$name: missing"
            return null
        }
        val easy = optionalInt(obj, "easy", "session.rewardProfile.$name", errors)
        val medium = optionalInt(obj, "medium", "session.rewardProfile.$name", errors)
        val hard = optionalInt(obj, "hard", "session.rewardProfile.$name", errors)
        if (easy == null || medium == null || hard == null) return null
        return QuizDifficultySeconds(easy, medium, hard)
    }

    private fun JSONObject.requiredString(name: String, prefix: String, errors: MutableList<String>): String? {
        if (!has(name) || isNull(name)) {
            errors += "$prefix.$name: missing"
            return null
        }
        val value = opt(name)
        if (value !is String) {
            errors += "$prefix.$name: not a string"
            return null
        }
        return value
    }

    private fun JSONObject.requiredInt(name: String, prefix: String, errors: MutableList<String>): Int? {
        if (!has(name) || isNull(name)) {
            errors += "$prefix.$name: missing"
            return null
        }
        val value = opt(name)
        if (value !is Number || value.toDouble() != value.toLong().toDouble()) {
            errors += "$prefix.$name: not an integer"
            return null
        }
        return value.toInt()
    }

    private fun optionalString(
        root: JSONObject,
        name: String,
        prefix: String,
        errors: MutableList<String>,
    ): String? {
        if (!root.has(name) || root.isNull(name)) return null
        val value = root.opt(name)
        if (value !is String) {
            errors += "$prefix.$name: not a string"
            return null
        }
        return value
    }

    private fun optionalArray(
        root: JSONObject,
        name: String,
        prefix: String,
        errors: MutableList<String>,
    ): JSONArray? {
        if (!root.has(name) || root.isNull(name)) return null
        val value = root.opt(name)
        if (value !is JSONArray) {
            errors += "$prefix.$name: not an array"
            return null
        }
        return value
    }

    private fun parseOptionalObject(
        root: JSONObject,
        name: String,
        errors: MutableList<String>,
    ): JSONObject? {
        if (!root.has(name) || root.isNull(name)) return null
        val value = root.opt(name)
        if (value !is JSONObject) {
            errors += "session.$name: invalid"
            return null
        }
        // Copy so later mutation of the parsed session never aliases the
        // decode source.
        return JSONObject(value.toString())
    }

    private fun optionalBoolean(
        root: JSONObject,
        name: String,
        prefix: String,
        errors: MutableList<String>,
    ): Boolean? {
        if (!root.has(name) || root.isNull(name)) return null
        val value = root.opt(name)
        if (value !is Boolean) {
            errors += "$prefix.$name: not a boolean"
            return null
        }
        return value
    }

    private fun optionalInt(
        root: JSONObject,
        name: String,
        prefix: String,
        errors: MutableList<String>,
    ): Int? {
        if (!root.has(name) || root.isNull(name)) return null
        val value = root.opt(name)
        if (value !is Number || value.toDouble() != value.toLong().toDouble()) {
            errors += "$prefix.$name: not an integer"
            return null
        }
        return value.toInt()
    }

    private fun JSONObject.requiredLong(name: String, prefix: String, errors: MutableList<String>): Long? {
        if (!has(name) || isNull(name)) {
            errors += "$prefix.$name: missing"
            return null
        }
        val value = opt(name)
        if (value !is Number || value.toDouble() != value.toLong().toDouble()) {
            errors += "$prefix.$name: not an integer"
            return null
        }
        return value.toLong()
    }

    private fun JSONObject.requiredBoolean(name: String, prefix: String, errors: MutableList<String>): Boolean? {
        if (!has(name) || isNull(name)) {
            errors += "$prefix.$name: missing"
            return null
        }
        val value = opt(name)
        if (value !is Boolean) {
            errors += "$prefix.$name: not a boolean"
            return null
        }
        return value
    }

    private fun JSONObject.requiredObject(name: String, prefix: String, errors: MutableList<String>): JSONObject? {
        if (!has(name) || isNull(name)) {
            errors += "$prefix.$name: missing"
            return null
        }
        val value = opt(name)
        if (value !is JSONObject) {
            errors += "$prefix.$name: not an object"
            return null
        }
        return value
    }

    private fun JSONObject.requiredArray(name: String, prefix: String, errors: MutableList<String>): JSONArray? {
        if (!has(name) || isNull(name)) {
            errors += "$prefix.$name: missing"
            return null
        }
        val value = opt(name)
        if (value !is JSONArray) {
            errors += "$prefix.$name: not an array"
            return null
        }
        return value
    }

    private fun JSONObject.optionalArray(name: String, errors: MutableList<String>): JSONArray? {
        if (!has(name) || isNull(name)) return null
        val value = opt(name)
        if (value !is JSONArray) {
            errors += "$name: not an array"
            return null
        }
        return value
    }

    private val TIME_LIMIT_RANGE = QUIZ_MIN_TIME_LIMIT_SEC..QUIZ_MAX_TIME_LIMIT_SEC
    private val DIFFICULTIES = setOf("easy", "medium", "hard")
    private val RUNTIME_STATUSES = setOf(
        QuizSessionStatus.RUNNING,
        QuizSessionStatus.SETTLING,
        QuizSessionStatus.STARTING,
        QuizSessionStatus.START_FAILED,
    )
    private val SESSION_ID_RE = Regex("sess_[A-Za-z0-9_-]{8,64}")
    private val QUESTION_ID_RE = Regex("[A-Za-z][A-Za-z0-9_-]{7,63}")
    private val SOURCE_RE = Regex("[a-z][a-z0-9_-]{0,23}")
    private val LANGUAGE_RE = Regex("[a-z]{2,3}(-[A-Za-z]{2,8})?")
    private val DATE_RE = Regex("\\d{4}-\\d{2}-\\d{2}")
    private val ETAG_RE = Regex("^sha256:[0-9a-f]{64}$")
    private val DAY_TYPES = setOf("WEEKDAY", "WEEKEND")
    /** QCD level ids are `cloud:<qbLevelId>`; QB built-in levels may be negative. */
    private val PREPARED_LEVEL_ID_RE = Regex("cloud:-?[0-9]{1,18}")
    private val LOCAL_LEVEL_ID_RE = Regex("^[A-Za-z0-9_-]{1,40}$")
    private val LOCAL_SUBJECT_ID_RE = Regex("^[A-Za-z0-9_-]{1,80}$")
    /** QB run id; the server issues `run_` + ULID-style characters. */
    internal val CLOUD_RUN_UID_RE = Regex("^[A-Za-z0-9_-]{8,80}$")
    private const val CLOUD_RUN_TOKEN_MAX_CHARS = 256
}
