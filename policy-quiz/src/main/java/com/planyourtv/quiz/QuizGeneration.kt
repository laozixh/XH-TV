package com.planyourtv.quiz

import com.planyourtv.runtime.FamilyHub
import com.planyourtv.policy.quiz.QuizAnswerScope
import com.planyourtv.policy.quiz.QuizCurriculum
import com.planyourtv.policy.quiz.QuizItem
import com.planyourtv.policy.quiz.QuizUnitCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import kotlin.math.min

/**
 * One in-memory AI generation job. Produced questions stay in a temporary
 * batch until the parent selects them on the phone; nothing reaches the bank
 * without an explicit [add] call, so cancelling or leaving the page never
 * writes a half-reviewed batch.
 */
object QuizGeneration {
    // Slow free-tier models can take around two minutes per five-question
    // batch. Keep the whole-run cap generous enough for the 50-question
    // option while still freeing the single in-memory job if the page goes
    // away without cancelling it.
    const val JOB_TTL_MS = 30 * 60 * 1000L
    const val MAX_PROMPT_CHARS = 400
    // "Grade 4 · Semester 1" and its five-language variants all fit here.
    const val MAX_GRADE_CHARS = 32
    // 自定义主题只用于提示词和清单展示，限制长度避免把提示词挤出上限。
    const val MAX_CUSTOM_TOPIC_CHARS = 30
    const val BATCH_SIZE = 5
    const val DEFAULT_TARGET_COUNT = 20
    const val QUESTION_TYPE_SINGLE = "single"
    const val QUESTION_TYPE_MULTIPLE = "multiple"
    const val QUESTION_TYPE_MIXED = "mixed"
    // Read-aloud and dictation generation are English-only and follow the
    // selected English stage/unit. The phone-only read-aloud runtime provides
    // the SOE scoring key; the seed bank remains a PEP/review preset pool, but
    // AI and imported rows can fill any English scope a level draws from.
    const val QUESTION_TYPE_READ_ALOUD = "read_aloud"
    const val QUESTION_TYPE_DICTATION = "dictation"
    const val READ_ALOUD_SUBJECT = "english"
    val READ_ALOUD_DIFFICULTIES = setOf("easy", "medium", "hard")
    val DICTATION_DIFFICULTIES = setOf("easy", "medium", "hard")
    val QUESTION_TYPES = setOf(
        QUESTION_TYPE_SINGLE,
        QUESTION_TYPE_MULTIPLE,
        QUESTION_TYPE_MIXED,
        QUESTION_TYPE_READ_ALOUD,
        QUESTION_TYPE_DICTATION,
    )
    // 版本 3：取消默认“期中必考”，题目要求改为自由输入；旧版 0/2 仍只读兼容。
    const val PRESET_VERSION = 3
    val TARGET_COUNTS = setOf(20, 30, 50)
    private const val LEGACY_BATCH_COUNT = 10
    private const val DEFAULT_OPTIONS = 4
    private const val DEFAULT_TIME_LIMIT_SEC = 60
    private const val DEFAULT_POINTS = 1

    data class Request(
        val targetCount: Int,
        val options: Int,
        val language: String,
        val subject: String,
        val grade: String,
        val prompt: String,
        val difficulty: String,
        /** Canonical range fields used for bank metadata and answer-scope filtering. */
        val subjectId: String = "",
        val gradeNo: Int = 0,
        val semester: Int = 0,
        val textbook: String = "",
        val scopeType: String = "",
        val unitNo: Int? = null,
        /** "single", "multiple" or "mixed"; old pages default to single. */
        val questionType: String = QUESTION_TYPE_SINGLE,
    ) {
        fun scope(): QuizAnswerScope? {
            if (subjectId.isBlank() || gradeNo == 0 || semester == 0) return null
            return QuizAnswerScope.create(
                grade = gradeNo,
                semester = semester,
                subject = subjectId,
                textbook = textbook,
                scopeType = scopeType,
                unitNo = if (scopeType.equals("UNIT", ignoreCase = true)) unitNo else null,
                difficulty = difficulty.ifBlank { null },
            )
        }
    }

    data class StagedItem(
        val item: QuizItem,
        val duplicate: Boolean,
    )

    data class Progress(
        val target: Int,
        /** Every valid question kept in the temporary batch, duplicates included. */
        val generated: Int,
        /** Questions that are not already in the bank (and not repeated in this batch). */
        val unique: Int,
        val duplicates: Int,
        val rejected: Int,
        val batchIndex: Int,
        val warnings: List<String>,
        val counts: QuizQuestionCache.BankCounts,
        val expiresAt: Long,
    ) {
        val remaining: Int get() = (target - unique).coerceAtLeast(0)
    }

    sealed interface ParseResult {
        data class Ok(val request: Request) : ParseResult
        data class Invalid(val fields: List<String>) : ParseResult
    }

    sealed interface StartResult {
        data class Started(val jobId: String, val expiresAt: Long) : StartResult
        data class Failure(val code: String) : StartResult
    }

    sealed interface PollResult {
        data class Running(val progress: Progress) : PollResult
        data class Ready(val progress: Progress, val batch: List<StagedItem>) : PollResult
        data class Failed(
            val errorCode: String,
            val progress: Progress,
            val batch: List<StagedItem>,
        ) : PollResult
        data object Lost : PollResult
        data object Expired : PollResult
    }

    sealed interface CommitResult {
        data class Ok(
            val appended: Int,
            val duplicates: Int,
            val rejected: Int,
            val capacityReached: Boolean,
            val counts: QuizQuestionCache.BankCounts,
        ) : CommitResult
        data object Lost : CommitResult
        data object NotReady : CommitResult
        data class BadIndexes(val indexes: List<Int>) : CommitResult
    }

    private enum class State { RUNNING, READY, ERROR }

    private data class GenerationJob(
        val id: String,
        val owner: String,
        val state: State,
        val progress: Progress,
        val batch: List<StagedItem> = emptyList(),
        val errorCode: String? = null,
        /** V41: the member who will own this batch; null keeps legacy shared behavior. */
        val subjectUserId: String? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: GenerationJob? = null
    private var network: Job? = null

    @Synchronized
    fun start(
        ownerToken: String,
        request: Request,
        subjectUserId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): StartResult {
        if (!QuizSessionStore.consentAccepted()) return StartResult.Failure("CONSENT_REQUIRED")
        val key = QuizSessionStore.providerKey() ?: return StartResult.Failure("PROVIDER_NOT_CONFIGURED")
        if (!QuizQuestionCache.isReady()) return StartResult.Failure("CACHE_UNAVAILABLE")
        val meta = QuizSessionStore.loadProviderMeta()
        val owner = QuizOwnerKey.fingerprint(ownerToken)
        val subject = normalizeSubject(subjectUserId)
        val current = job
        if (current != null && current.state == State.RUNNING &&
            current.owner == owner && nowMs < current.progress.expiresAt
        ) {
            // One in-memory job serves one member. Editing another member's
            // bank replaces the previous batch instead of reporting BUSY.
            if (sameSubject(current.subjectUserId, subject)) {
                return StartResult.Failure("BUSY")
            }
            network?.cancel()
            job = null
        }
        val active = FamilyHub.state.value.let { family ->
            family.activeUserId.takeIf { family.ready }
        }
        val counts = QuizQuestionCache.bankCounts(
            QuizQuestionCache.LOCAL_SCOPE,
            nowMs,
            subjectUserId = subject,
            activeSubjectUserId = active,
        )
        if (QuizQuestionCache.remainingCapacity(subject, QuizQuestionCache.BANK_CAPACITY) <
            request.targetCount
        ) {
            return StartResult.Failure("BANK_FULL")
        }

        val id = "job_" + UUID.randomUUID().toString().replace("-", "").take(20)
        val expiresAt = nowMs + JOB_TTL_MS
        val progress = Progress(
            target = request.targetCount,
            generated = 0,
            unique = 0,
            duplicates = 0,
            rejected = 0,
            batchIndex = 0,
            warnings = emptyList(),
            counts = counts,
            expiresAt = expiresAt,
        )
        val next = GenerationJob(
            id = id,
            owner = owner,
            state = State.RUNNING,
            progress = progress,
            subjectUserId = subject,
        )
        network?.cancel()
        job = next
        network = scope.launch {
            runJob(id, meta, key, request, expiresAt, subject)
        }
        return StartResult.Started(id, expiresAt)
    }

    @Synchronized
    fun poll(
        ownerToken: String,
        jobId: String,
        subjectUserId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): PollResult {
        val current = job ?: return PollResult.Lost
        if (current.owner != QuizOwnerKey.fingerprint(ownerToken) || current.id != jobId) {
            return PollResult.Lost
        }
        if (!sameSubject(current.subjectUserId, normalizeSubject(subjectUserId))) {
            return PollResult.Lost
        }
        if (nowMs >= current.progress.expiresAt) {
            job = null
            network?.cancel()
            return PollResult.Expired
        }
        val progress = current.progress.copy(
            counts = countsFor(current.subjectUserId, nowMs),
        )
        return when (current.state) {
            State.RUNNING -> PollResult.Running(progress)
            State.READY -> PollResult.Ready(progress, current.batch)
            State.ERROR -> PollResult.Failed(current.errorCode ?: "AI_FAILED", progress, current.batch)
        }
    }

    /**
     * Stops the network work but keeps everything already produced. The page
     * then polls once more and receives a READY partial batch to review.
     */
    @Synchronized
    fun cancel(ownerToken: String, jobId: String, subjectUserId: String? = null): Boolean {
        val current = job ?: return false
        if (current.owner != QuizOwnerKey.fingerprint(ownerToken) || current.id != jobId) return false
        if (!sameSubject(current.subjectUserId, normalizeSubject(subjectUserId))) return false
        if (current.state == State.RUNNING) {
            job = current.copy(state = State.READY, errorCode = null)
        }
        network?.cancel()
        network = null
        return true
    }

    /** Re-checks the chosen rows, appends them, and discards the batch on success. */
    @Synchronized
    fun add(
        ownerToken: String,
        jobId: String,
        indexes: List<Int>,
        subjectUserId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): CommitResult {
        val current = job ?: return CommitResult.Lost
        if (current.owner != QuizOwnerKey.fingerprint(ownerToken) || current.id != jobId) {
            return CommitResult.Lost
        }
        if (!sameSubject(current.subjectUserId, normalizeSubject(subjectUserId))) {
            return CommitResult.Lost
        }
        if (current.state == State.RUNNING) return CommitResult.NotReady
        if (current.batch.isEmpty()) return CommitResult.BadIndexes(indexes.take(8))
        val uniqueIndexes = indexes.distinct()
        val invalid = uniqueIndexes.filter { it !in current.batch.indices }
        if (invalid.isNotEmpty() || uniqueIndexes.isEmpty()) {
            return CommitResult.BadIndexes(invalid.take(8).ifEmpty { listOf(-1) })
        }
        val selected = uniqueIndexes
            .filterNot { current.batch[it].duplicate }
            .map { current.batch[it].item }
        if (selected.isEmpty()) {
            return CommitResult.Ok(
                appended = 0,
                duplicates = uniqueIndexes.size,
                rejected = 0,
                capacityReached = false,
                counts = countsFor(current.subjectUserId, nowMs),
            )
        }
        val append = QuizQuestionCache.appendLocalQuestions(
            current.id,
            selected,
            nowMs,
            ownerUserId = current.subjectUserId,
        )
        val counts = countsFor(current.subjectUserId, nowMs)
        job = null
        network?.cancel()
        network = null
        return CommitResult.Ok(
            appended = append.appended,
            duplicates = append.duplicates,
            rejected = append.rejected,
            capacityReached = append.capacityReached,
            counts = counts,
        )
    }

    /** Throws away the temporary batch without writing anything to the bank. */
    @Synchronized
    fun discard(ownerToken: String, jobId: String, subjectUserId: String? = null): Boolean {
        val current = job ?: return false
        if (current.owner != QuizOwnerKey.fingerprint(ownerToken) || current.id != jobId) return false
        if (!sameSubject(current.subjectUserId, normalizeSubject(subjectUserId))) return false
        job = null
        network?.cancel()
        network = null
        return true
    }

    private suspend fun runJob(
        id: String,
        meta: QuizProviderMeta,
        key: String,
        request: Request,
        expiresAt: Long,
        subjectUserId: String?,
    ) {
        var generated = 0
        var unique = 0
        var duplicates = 0
        var rejected = 0
        var batchIndex = 0
        var warnings = emptyList<String>()
        var errorCode: String? = null
        var batchCap = BATCH_SIZE
        var parseRetries = 0
        val staged = mutableListOf<QuizItem>()
        val maxAttempts = ((request.targetCount + BATCH_SIZE - 1) / BATCH_SIZE) * 3 + 2

        while (unique < request.targetCount) {
            if (!isRunning(id)) return
            if (System.currentTimeMillis() >= expiresAt) {
                errorCode = "JOB_EXPIRED"
                break
            }
            if (batchIndex >= maxAttempts) {
                warnings = (warnings + "BANK_DUPLICATE_LIMIT").takeLast(8)
                break
            }
            val count = min(batchCap, request.targetCount - unique).coerceAtLeast(1)
            val result = runCatching {
                QuizAiClient.generate(meta, key, request.toAiRequest(count))
            }.getOrElse { QuizAiClient.Result.Failure("PROVIDER_NETWORK") }
            if (!isRunning(id)) return
            when (result) {
                is QuizAiClient.Result.Failure -> {
                    val retryable = result.code == "PROVIDER_INVALID_RESPONSE" ||
                        result.code == "AI_EMPTY"
                    if (retryable && parseRetries < 2 && batchIndex + 1 < maxAttempts &&
                        expiresAt - System.currentTimeMillis() > 10_000L) {
                        // A long five-question response can hit the provider's
                        // output limit; retry with a shorter batch so the JSON
                        // has a chance to finish. Keep three per call so a
                        // 50-question target still fits the job TTL.
                        parseRetries++
                        batchCap = min(batchCap, 3)
                        warnings = (warnings + "generation: retrying a shorter batch").takeLast(8)
                        batchIndex++
                        delay(600)
                        continue
                    }
                    errorCode = result.code
                    break
                }
                is QuizAiClient.Result.Success -> {
                    parseRetries = 0
                    staged += result.items.map { request.stamp(it) }
                    val flags = QuizQuestionCache.duplicateFlags(staged, subjectUserId)
                    val batch = staged.mapIndexed { index, item ->
                        StagedItem(item, flags[index])
                    }
                    generated = batch.size
                    unique = flags.count { !it }
                    duplicates = flags.count { it }
                    warnings = (warnings + result.warnings).takeLast(8)
                    val progress = Progress(
                        target = request.targetCount,
                        generated = generated,
                        unique = unique,
                        duplicates = duplicates,
                        rejected = rejected,
                        batchIndex = batchIndex + 1,
                        warnings = warnings,
                        counts = countsFor(subjectUserId),
                        expiresAt = expiresAt,
                    )
                    val finished = unique >= request.targetCount
                    synchronized(this@QuizGeneration) {
                        val active = job
                        if (active?.id != id || active.state != State.RUNNING) return
                        job = active.copy(
                            state = if (finished) State.READY else State.RUNNING,
                            progress = progress,
                            batch = batch,
                        )
                    }
                    if (finished) return
                }
            }
            batchIndex++
        }

        synchronized(this@QuizGeneration) {
            val active = job
            if (active?.id != id || active.state != State.RUNNING) return
            val progress = active.progress.copy(
                counts = countsFor(subjectUserId),
            )
            job = active.copy(
                state = if (errorCode == null) State.READY else State.ERROR,
                progress = progress,
                errorCode = errorCode,
            )
        }
    }

    @Synchronized
    private fun isRunning(id: String): Boolean =
        job?.id == id && job?.state == State.RUNNING

    private fun normalizeSubject(userId: String?): String? =
        userId?.trim()?.takeIf { it.isNotEmpty() }

    private fun sameSubject(left: String?, right: String?): Boolean =
        normalizeSubject(left) == normalizeSubject(right)

    /**
     * Counts for one member. A non-active member's answer state is projected
     * from their snapshot, so the progress card is correct while the parent
     * edits a child the TV is not currently running.
     */
    private fun countsFor(
        subjectUserId: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): QuizQuestionCache.BankCounts {
        val family = FamilyHub.state.value
        val active = family.activeUserId.takeIf { family.ready }
        return QuizQuestionCache.bankCounts(
            QuizQuestionCache.LOCAL_SCOPE,
            nowMs,
            subjectUserId = subjectUserId,
            activeSubjectUserId = active,
        )
    }

    private fun Request.toAiRequest(count: Int): QuizAiClient.Request = QuizAiClient.Request(
        count = count,
        options = options,
        language = language,
        subject = subject,
        grade = grade,
        prompt = prompt,
        difficulty = difficulty,
        points = DEFAULT_POINTS,
        timeLimitSec = DEFAULT_TIME_LIMIT_SEC,
        gradeNo = gradeNo,
        questionType = questionType,
    )

    private fun Request.stamp(item: QuizItem): QuizItem {
        val answerScope = scope() ?: return item
        // 全科出题的公共范围仍然有效；单题学科尽量从模型返回的 subject 识别，
        // 识别不了就保留 ALL，避免把题硬塞进某一科。
        val perItem = if (answerScope.subject == QuizAnswerScope.SUBJECT_ALL) {
            canonicalSubject(item.subject)?.let { subject ->
                subject to defaultTextbook(answerScope.grade, subject)
            }
        } else {
            null
        }
        return item.copy(
            // 入题时以出题配置为准，避免模型自报难度导致答题范围统计漂移。
            difficulty = difficulty.ifBlank { item.difficulty },
            scopeGrade = answerScope.grade,
            scopeSemester = answerScope.semester,
            scopeSubject = perItem?.first ?: answerScope.subject,
            scopeTextbook = perItem?.second ?: answerScope.textbook,
            scopeType = answerScope.scopeType,
            scopeUnitNo = answerScope.unitNo,
        )
    }

    private fun canonicalSubject(raw: String): String? {
        val value = raw.trim().lowercase(Locale.ROOT)
        if (value.isBlank()) return null
        val curriculum = QuizCurriculum.current() ?: return null
        return curriculum.subjects.firstOrNull { subject ->
            subject.aliases.any { value.contains(it.lowercase(Locale.ROOT)) } ||
                subject.labels.values.any { value.contains(it.lowercase(Locale.ROOT)) }
        }?.id
    }

    private fun defaultTextbook(grade: Int, subject: String): String =
        QuizCurriculum.current()?.defaultTextbook(grade, subject) ?: "GENERAL"

    fun parseRequest(root: JSONObject): ParseResult {
        val errors = mutableListOf<String>()
        val targetCount = when {
            root.has("targetCount") -> {
                val value = root.optInt("targetCount", 0)
                if (value !in TARGET_COUNTS) errors += "targetCount: out of range"
                value
            }
            root.has("count") -> {
                // A cached pre-V17 page sends a single batch of at most 10.
                val value = root.optInt("count", 0)
                if (value !in 1..LEGACY_BATCH_COUNT) errors += "count: out of range"
                value
            }
            else -> DEFAULT_TARGET_COUNT
        }
        val options = root.optInt("options", DEFAULT_OPTIONS)
        val language = root.optString("language", "zh").trim()
        val subject = root.optString("subject", "").trim()
        val grade = root.optString("grade", "").trim()
        val prompt = root.optString("prompt", "").trim()
        val difficulty = root.optString("difficulty", "").trim().lowercase()
        val questionType = root.optString("questionType", QUESTION_TYPE_SINGLE)
            .trim()
            .lowercase()
        val subjectId = root.optString("subjectId", "").trim().lowercase()
        val gradeNo = root.optInt("gradeNo", 0)
        val semester = root.optInt("semester", 0)
        val textbook = root.optString("textbook", "").trim().lowercase()
        val scopeType = root.optString(
            "scopeType",
            root.optString("scope", ""),
        ).trim().lowercase()
        val unitNo = when {
            root.has("unitNo") && !root.isNull("unitNo") -> root.optInt("unitNo", 0)
            root.has("unit") -> root.optInt("unit", 0)
            else -> null
        }
        if (options !in 2..6) errors += "options: out of range"
        if (!Regex("[a-z]{2,3}(-[A-Za-z]{2,8})?").matches(language)) errors += "language: invalid"
        if (subject.length > 32) errors += "subject: too long"
        if (grade.length > MAX_GRADE_CHARS) errors += "grade: too long"
        if (prompt.length > MAX_PROMPT_CHARS) errors += "prompt: too long"
        if (difficulty.isNotEmpty() && difficulty !in setOf("easy", "medium", "hard")) {
            errors += "difficulty: invalid"
        }
        if (questionType !in QUESTION_TYPES) errors += "questionType: invalid"
        if (questionType == QUESTION_TYPE_READ_ALOUD || questionType == QUESTION_TYPE_DICTATION) {
            // Both reading types follow the selected English stage/unit. The
            // phone-only read-aloud runtime gate (microphone + SOE scoring) is
            // enforced at draw/save time, not here; dictation runs on every
            // shell. Difficulty is the word/phrase/sentence instruction the
            // prompt carries, so it cannot be left blank.
            val readingType = if (questionType == QUESTION_TYPE_READ_ALOUD) {
                "read-aloud"
            } else {
                "dictation"
            }
            if (subjectId != READ_ALOUD_SUBJECT) {
                errors += "questionType: $readingType requires english"
            }
            if (difficulty !in READ_ALOUD_DIFFICULTIES) {
                // The difficulty is the word/phrase/sentence instruction the
                // prompt carries, so it cannot be left blank.
                errors += "difficulty: $readingType requires easy, medium or hard"
            }
        }
        val hasScopeMetadata = subjectId.isNotEmpty() || gradeNo != 0 || semester != 0 ||
            textbook.isNotEmpty() || scopeType.isNotEmpty() || unitNo != null
        if (hasScopeMetadata) {
            val curriculum = QuizCurriculum.current()
            if (curriculum == null) {
                errors += "curriculum: unavailable"
            } else {
                if (!curriculum.isGradeSupported(gradeNo)) errors += "gradeNo: out of range"
                if (semester !in 1..2) errors += "semester: out of range"
                if (!curriculum.isSubjectSupported(gradeNo, subjectId)) {
                    errors += "subjectId: invalid"
                }
                if (!curriculum.isTextbookSupported(gradeNo, subjectId, textbook)) {
                    errors += "textbook: invalid"
                }
                if (scopeType !in SCOPE_TYPES) errors += "scopeType: invalid"
                if (scopeType == "unit") {
                    val unitMax = QuizUnitCatalog.current()
                        ?.unitMax(gradeNo, semester, subjectId, textbook)
                        ?: curriculum.unitMax(gradeNo)
                    if (unitMax == null || unitNo == null || unitNo !in 1..unitMax) {
                        errors += "unitNo: out of range"
                    }
                } else if (unitNo != null) {
                    errors += "unitNo: must be empty outside unit scope"
                }
            }
        }
        return if (errors.isEmpty()) {
            ParseResult.Ok(
                Request(
                    targetCount = targetCount,
                    options = options,
                    language = language,
                    subject = subject,
                    grade = grade,
                    prompt = prompt,
                    difficulty = difficulty,
                    subjectId = subjectId,
                    gradeNo = gradeNo,
                    semester = semester,
                    textbook = textbook,
                    scopeType = scopeType,
                    unitNo = if (scopeType == "unit") unitNo else null,
                    questionType = questionType,
                ),
            )
        } else {
            ParseResult.Invalid(errors)
        }
    }

    /**
     * The web editor's remembered form. Unknown target counts are rejected so a
     * stale page cannot start a batch size the current UI does not offer.
     */
    fun parsePreferences(root: JSONObject): JSONObject? {
        val grade = root.optString("grade", "")
        val subject = root.optString("subject", "")
        val textbook = root.optString("textbook", "")
        val scope = root.optString("scope", "")
        val unit = root.optInt("unit", 0)
        val options = root.optInt("options", 0)
        val difficulty = root.optString("difficulty", "").trim().lowercase()
        val questionType = root.optString("questionType", QUESTION_TYPE_SINGLE)
            .trim()
            .lowercase()
        val rawCustomTopic = if (root.has("customTopic") && !root.isNull("customTopic")) {
            root.opt("customTopic")
        } else {
            null
        }
        if (rawCustomTopic != null && rawCustomTopic !is String) return null
        val customTopic = (rawCustomTopic as? String ?: "")
            .trim()
            .replace(Regex("\\s+"), " ")
        if (customTopic.any { it.isISOControl() } ||
            customTopic.length > MAX_CUSTOM_TOPIC_CHARS
        ) {
            return null
        }
        val rawAutoAdd = if (root.has("autoAdd") && !root.isNull("autoAdd")) {
            root.opt("autoAdd")
        } else {
            null
        }
        if (rawAutoAdd != null && rawAutoAdd !is Boolean) return null
        val autoAdd = rawAutoAdd as? Boolean ?: true
        val rawPresetVersion = if (root.has("presetVersion") && !root.isNull("presetVersion")) {
            root.opt("presetVersion")
        } else {
            null
        }
        if (rawPresetVersion != null && rawPresetVersion !is Number) return null
        val presetVersion = (rawPresetVersion as? Number)?.toInt() ?: 0
        if (presetVersion != 0 && presetVersion != 2 && presetVersion != PRESET_VERSION) return null
        val targetCount = when {
            root.has("targetCount") -> root.optInt("targetCount", 0)
            root.has("count") -> root.optInt("count", 0)
            else -> DEFAULT_TARGET_COUNT
        }
        val curriculum = QuizCurriculum.current() ?: return null
        val gradeNo = curriculum.gradeNoForCode(grade) ?: return null
        val semester = curriculum.semesterForCode(grade) ?: return null
        val valid = curriculum.isSubjectSupported(gradeNo, subject) &&
            curriculum.isTextbookSupported(gradeNo, subject, textbook) &&
            scope in SCOPE_TYPES &&
            // Only a unit scope needs a unit limit. The earlier form stored a
            // stale unit for midterm/final/review and must stay readable.
            (scope != "unit" || unit in 1..(QuizUnitCatalog.current()
                ?.unitMax(gradeNo, semester, subject, textbook)
                ?: curriculum.unitMax(gradeNo) ?: Int.MAX_VALUE)) &&
            options in setOf(4, 6) &&
            difficulty in setOf("", "easy", "medium", "hard") &&
            questionType in QUESTION_TYPES &&
            // Both reading types only require English and an explicit
            // word/phrase/sentence difficulty; they may target any supported
            // textbook or stage. The phone-only read-aloud runtime is gated
            // when the level is drawn/saved.
            ((questionType != QUESTION_TYPE_READ_ALOUD &&
                questionType != QUESTION_TYPE_DICTATION) ||
                (subject == READ_ALOUD_SUBJECT &&
                    difficulty in READ_ALOUD_DIFFICULTIES)) &&
            (targetCount in TARGET_COUNTS || (root.has("count") && targetCount in 1..LEGACY_BATCH_COUNT))
        if (!valid) return null
        val effectiveTarget = if (targetCount in TARGET_COUNTS) targetCount else DEFAULT_TARGET_COUNT
        return JSONObject()
            .put("grade", grade)
            .put("subject", subject)
            .put("textbook", textbook)
            .put("scope", scope)
            .put("unit", unit)
            .put("targetCount", effectiveTarget)
            .put("options", options)
            .put("difficulty", difficulty)
            .put("questionType", questionType)
            .put("customTopic", customTopic)
            .put("autoAdd", autoAdd)
            .put("presetVersion", presetVersion)
    }

    private val SCOPE_TYPES = setOf("unit", "midterm", "final", "review")
}
