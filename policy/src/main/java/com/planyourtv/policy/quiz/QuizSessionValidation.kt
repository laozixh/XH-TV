package com.planyourtv.policy.quiz

/**
 * Validation is a server-side (TV-side) boundary. The web page may validate for
 * UX, but a session is accepted only after this object has checked every field.
 */
object QuizSessionValidation {
    const val MIN_TTL_MS = 60 * 60 * 1000L
    const val MAX_TTL_MS = 7 * 24 * 60 * 60 * 1000L

    private val sessionId = Regex("sess_[A-Za-z0-9_-]{8,64}")
    private val questionId = Regex("[A-Za-z][A-Za-z0-9_-]{7,63}")
    private val source = Regex("[a-z][a-z0-9_-]{0,23}")
    private val language = Regex("[a-z]{2,3}(-[A-Za-z]{2,8})?")
    private val date = Regex("\\d{4}-\\d{2}-\\d{2}")
    private val difficulties = setOf("easy", "medium", "hard")
    private val DAY_TYPES = setOf("WEEKDAY", "WEEKEND")
    private val preparedLevelId = Regex("cloud:-?[0-9]{1,18}")
    private val localLevelId = Regex("^[A-Za-z0-9_-]{1,40}$")
    private val localSubjectUserId = Regex("^[A-Za-z0-9_-]{1,80}$")
    private val cloudRunUid = Regex("^[A-Za-z0-9_-]{8,80}$")
    private const val CLOUD_RUN_TOKEN_MAX_CHARS = 256

    /** Checks every stored field, including runtime consistency. */
    fun validateStored(session: QuizSession): List<String> {
        val errors = mutableListOf<String>()
        if (session.schemaVersion != QUIZ_SCHEMA_VERSION) errors += "session.schemaVersion: unsupported"
        if (session.originSchemaVersion !in QUIZ_MIN_SCHEMA_VERSION..QUIZ_SCHEMA_VERSION) {
            errors += "session.originSchemaVersion: unsupported"
        }
        if (!sessionId.matches(session.id)) errors += "session.id: invalid"
        if (!source.matches(session.source)) errors += "session.source: invalid"
        if (!language.matches(session.language)) errors += "session.language: invalid"
        if (session.createdAt <= 0) errors += "session.createdAt: invalid"
        if (session.updatedAt < session.createdAt) errors += "session.updatedAt: before createdAt"
        if (session.expiresAt <= 0) errors += "session.expiresAt: invalid"
        if (session.docRevision < 0) errors += "session.docRevision: invalid"
        if (session.dayType.isNotEmpty() && session.dayType !in DAY_TYPES) {
            errors += "session.dayType: invalid"
        }
        if (session.rewardProfile != null) {
            QuizConfigDocumentValidator.rewardProfileIssues(
                "session.rewardProfile",
                session.rewardProfile,
            ).forEach { errors += "${it.field}: ${it.code}" }
        }
        if (session.cloudMemberId != null && session.cloudMemberId <= 0L) {
            errors += "session.cloudMemberId: invalid"
        }
        if (session.qbLearnerId != null && session.qbLearnerId <= 0L) {
            errors += "session.qbLearnerId: invalid"
        }
        session.preparedLevelId?.let {
            if (!preparedLevelId.matches(it)) errors += "session.preparedLevelId: invalid"
        }
        session.localLevelId?.let {
            if (!localLevelId.matches(it)) errors += "session.localLevelId: invalid"
        }
        session.localSubjectUserId?.let {
            if (!localSubjectUserId.matches(it)) {
                errors += "session.localSubjectUserId: invalid"
            }
        }
        session.cloudRunUid?.let { uid ->
            if (!cloudRunUid.matches(uid)) errors += "session.cloudRunUid: invalid"
            if (session.cloudRunToken.isNullOrEmpty()) {
                errors += "session.cloudRunToken: required"
            }
            if (session.cloudRunTokenExpiresAt <= 0) {
                errors += "session.cloudRunTokenExpiresAt: required"
            }
            if (session.cloudRunRequest == null) {
                errors += "session.cloudRunRequest: required"
            }
        }
        if (session.cloudRunToken != null &&
            session.cloudRunToken.length > CLOUD_RUN_TOKEN_MAX_CHARS
        ) {
            errors += "session.cloudRunToken: invalid"
        }
        if (session.cloudAutoExtraPrompt != null && session.cloudRunUid == null) {
            errors += "session.cloudAutoExtraPrompt: not allowed without a cloud run"
        }
        if (session.items.any { !it.answerKnown } && session.cloudRunUid == null) {
            errors += "session.cloudRunUid: required for unanswered items"
        }
        validateConfig(session.config, errors)
        validateItems(session.items, errors)
        validateStatus(session, errors)
        return errors
    }

    /**
     * Adds the rules that apply only when a phone page creates/replaces a session.
     * A READY session cannot carry runtime state, and its lifetime is bounded.
     */
    fun validateForPublish(session: QuizSession, nowMs: Long): List<String> {
        val errors = validateStored(session).toMutableList()
        if (session.originSchemaVersion != QUIZ_SCHEMA_VERSION) {
            errors += "session.schemaVersion: only the current schema may be published"
        }
        if (session.status != QuizSessionStatus.DRAFT && session.status != QuizSessionStatus.READY) {
            errors += "session.status: only DRAFT or READY may be published"
        }
        if (session.run != null) errors += "session.run: must be null when publishing"
        if (session.expiresAt < nowMs + MIN_TTL_MS || session.expiresAt > nowMs + MAX_TTL_MS) {
            errors += "session.expiresAt: outside allowed lifetime"
        }
        if (session.updatedAt > nowMs + 5 * 60 * 1000L) errors += "session.updatedAt: in the future"
        return errors
    }

    private fun validateConfig(config: QuizConfig, errors: MutableList<String>) {
        if (config.defaultTimeLimitSec !in QUIZ_MIN_TIME_LIMIT_SEC..QUIZ_MAX_TIME_LIMIT_SEC) errors += "config.defaultTimeLimitSec: out of range"
        if (config.minutesPerPoint !in 1..30) errors += "config.minutesPerPoint: out of range"
        if (config.minCorrectCount !in 1..QUIZ_MAX_ITEMS) errors += "config.minCorrectCount: out of range"
        if (config.maxEarnedMinutes !in 1..QUIZ_MAX_EARNED_MINUTES) {
            errors += "config.maxEarnedMinutes: out of range"
        }
        if (config.answerDisplaySec !in QUIZ_MIN_ANSWER_DISPLAY_SEC..QUIZ_MAX_ANSWER_DISPLAY_SEC) {
            errors += "config.answerDisplaySec: out of range"
        }
        if (config.feedbackExtraHoldSec !in 0..QUIZ_DOC_MAX_EXTRA_HOLD_SEC) {
            errors += "config.feedbackExtraHoldSec: out of range"
        }
        if (config.dictationHintLetters !in
            QUIZ_DICTATION_HINT_MIN_LETTERS..QUIZ_DICTATION_HINT_MAX_LETTERS
        ) {
            errors += "config.dictationHintLetters: out of range"
        }
        if (config.pullCount !in QUIZ_MIN_PULL_COUNT..QUIZ_MAX_PULL_COUNT) {
            errors += "config.pullCount: out of range"
        }
        if (config.minutesPerQuestion !in 1..30) errors += "config.minutesPerQuestion: out of range"
        if (config.pointsPerQuestion != 1) errors += "config.pointsPerQuestion: must be 1"
        // v5 scoring is independent per difficulty. The cap may deliberately be
        // below one question's reward; the web treats that as a soft warning,
        // never a hard save error.
        val scoreRange = 0..QUIZ_MAX_DIFFICULTY_MINUTES
        if (config.easyRewardMinutes !in scoreRange) errors += "config.easyRewardMinutes: out of range"
        if (config.mediumRewardMinutes !in scoreRange) errors += "config.mediumRewardMinutes: out of range"
        if (config.hardRewardMinutes !in scoreRange) errors += "config.hardRewardMinutes: out of range"
        if (config.easyPenaltyMinutes !in scoreRange) errors += "config.easyPenaltyMinutes: out of range"
        if (config.mediumPenaltyMinutes !in scoreRange) errors += "config.mediumPenaltyMinutes: out of range"
        if (config.hardPenaltyMinutes !in scoreRange) errors += "config.hardPenaltyMinutes: out of range"
        if (config.minUnlockMinutes !in 0..QUIZ_MAX_UNLOCK_MINUTES) {
            errors += "config.minUnlockMinutes: out of range"
        }
    }

    private fun validateItems(items: List<QuizItem>, errors: MutableList<String>) {
        if (items.size !in QUIZ_MIN_ITEMS..QUIZ_MAX_ITEMS) {
            errors += "items: count out of range"
            return
        }
        val ids = mutableSetOf<String>()
        items.forEachIndexed { i, item ->
            val prefix = "items[$i]"
            if (!questionId.matches(item.questionId)) errors += "$prefix.questionId: invalid"
            if (!ids.add(item.questionId)) errors += "$prefix.questionId: duplicate"
            val readAloud = item.answerKind == QuizAnswerKind.READ_ALOUD
            val dictation = item.answerKind == QuizAnswerKind.DICTATION
            // Remote dictation deliberately ships an empty prompt until the
            // server reveals the spelling; its own branch checks both states.
            if (!dictation && (item.prompt.isBlank() ||
                    item.prompt.length > QUIZ_MAX_PROMPT_CHARS)
            ) {
                errors += "$prefix.prompt: invalid"
            }
            if (item.presentation == QuizPresentation.READ_ALOUD && !readAloud) {
                errors += "$prefix.presentation: read-aloud requires read_aloud answer kind"
            }
            if (item.presentation == QuizPresentation.DICTATION && !dictation) {
                errors += "$prefix.presentation: dictation requires dictation answer kind"
            }
            if (readAloud) {
                if (item.presentation != QuizPresentation.READ_ALOUD) {
                    errors += "$prefix.presentation: read-aloud required"
                }
                val spec = item.readAloud
                if (spec == null) {
                    errors += "$prefix.readAloud: required"
                } else {
                    if (spec.language != "en") {
                        errors += "$prefix.readAloud.language: unsupported"
                    }
                    if (spec.passScore !in
                        QUIZ_MIN_READ_ALOUD_PASS_SCORE..QUIZ_MAX_READ_ALOUD_PASS_SCORE
                    ) {
                        errors += "$prefix.readAloud.passScore: out of range"
                    }
                    if (spec.maxRecordSec !in
                        QUIZ_MIN_READ_ALOUD_RECORD_SEC..QUIZ_MAX_READ_ALOUD_RECORD_SEC
                    ) {
                        errors += "$prefix.readAloud.maxRecordSec: out of range"
                    }
                    if (item.timeLimitSec < spec.maxRecordSec + 2) {
                        errors += "$prefix.timeLimitSec: too short for recording"
                    }
                    if (item.recommendedTimeSec < spec.maxRecordSec + 2) {
                        errors += "$prefix.recommendedTimeSec: too short for recording"
                    }
                    spec.wordPhonetics.forEachIndexed { index, value ->
                        if (value.isBlank() || value.length > QUIZ_MAX_PHONETIC_CHARS) {
                            errors += "$prefix.readAloud.wordPhonetics[$index]: invalid"
                        }
                    }
                    if (item.answerKnown && spec.wordPhonetics.isNotEmpty() &&
                        spec.wordPhonetics.size !=
                        QuizDictationText.letterWordCount(item.prompt)
                    ) {
                        errors += "$prefix.readAloud.wordPhonetics: word count mismatch"
                    }
                }
                if (item.options.isNotEmpty()) {
                    errors += "$prefix.options: read-aloud must be empty"
                }
                if (item.answerIndex != -1) {
                    errors += "$prefix.answerIndex: not allowed for read-aloud"
                }
                if (item.answerIndices.isNotEmpty()) {
                    errors += "$prefix.answerIndices: not allowed for read-aloud"
                }
                if (!item.answerKnown) errors += "$prefix.answerKnown: required for read-aloud"
                if (item.serverJudged) errors += "$prefix.serverJudged: not allowed for read-aloud"
                if (item.hasListen || item.listenText.isNotEmpty()) {
                    errors += "$prefix.listen: not allowed for read-aloud"
                }
                if (item.difficulty !in difficulties) {
                    errors += "$prefix.difficulty: read-aloud requires a known difficulty"
                }
                if (item.optionOrder.isNotEmpty()) {
                    errors += "$prefix.optionOrder: not allowed for read-aloud"
                }
            } else if (dictation) {
                if (item.presentation != QuizPresentation.DICTATION) {
                    errors += "$prefix.presentation: dictation required"
                }
                if (item.readAloud != null) {
                    errors += "$prefix.readAloud: not allowed for dictation"
                }
                val spec = item.dictation
                if (spec == null) {
                    errors += "$prefix.dictation: required"
                } else {
                    if (spec.language != "en") {
                        errors += "$prefix.dictation.language: unsupported"
                    }
                    if (spec.phonetic.length > QUIZ_MAX_PHONETIC_CHARS) {
                        errors += "$prefix.dictation.phonetic: too long"
                    }
                    if (spec.meaning.isBlank() ||
                        spec.meaning.length > QUIZ_MAX_MEANING_CHARS
                    ) {
                        errors += "$prefix.dictation.meaning: invalid"
                    }
                    spec.wordPhonetics.forEachIndexed { index, value ->
                        if (value.isBlank() || value.length > QUIZ_MAX_PHONETIC_CHARS) {
                            errors += "$prefix.dictation.wordPhonetics[$index]: invalid"
                        }
                    }
                    if (item.answerKnown && spec.wordPhonetics.isNotEmpty() &&
                        spec.wordPhonetics.size !=
                        QuizDictationText.letterWordCount(item.prompt)
                    ) {
                        errors += "$prefix.dictation.wordPhonetics: word count mismatch"
                    }
                }
                if (item.answerKnown) {
                    if (!QuizDictationText.isValidPrompt(item.prompt)) {
                        errors += "$prefix.prompt: invalid dictation spelling"
                    }
                } else {
                    if (item.prompt.isNotEmpty()) {
                        errors += "$prefix.prompt: must be empty before the server reveals it"
                    }
                    if (!item.serverJudged) {
                        errors += "$prefix.serverJudged: required for a withheld dictation answer"
                    }
                }
                if (item.options.isNotEmpty()) {
                    errors += "$prefix.options: dictation must be empty"
                }
                if (item.answerIndex != -1) {
                    errors += "$prefix.answerIndex: not allowed for dictation"
                }
                if (item.answerIndices.isNotEmpty()) {
                    errors += "$prefix.answerIndices: not allowed for dictation"
                }
                if (item.hasListen || item.listenText.isNotEmpty()) {
                    errors += "$prefix.listen: not allowed for dictation"
                }
                if (item.difficulty !in difficulties) {
                    errors += "$prefix.difficulty: dictation requires a known difficulty"
                }
                if (item.optionOrder.isNotEmpty()) {
                    errors += "$prefix.optionOrder: not allowed for dictation"
                }
            } else {
                if (item.readAloud != null) {
                    errors += "$prefix.readAloud: only allowed for read-aloud"
                }
                if (item.dictation != null) {
                    errors += "$prefix.dictation: only allowed for dictation"
                }
                if (item.options.size !in QUIZ_MIN_OPTIONS..QUIZ_MAX_OPTIONS) {
                    errors += "$prefix.options: count out of range"
                }
                if (item.options.any { it.isBlank() || it.length > QUIZ_MAX_OPTION_CHARS }) {
                    errors += "$prefix.options: invalid text"
                }
                if (item.options.map { it.trim().lowercase() }.toSet().size != item.options.size) {
                    errors += "$prefix.options: duplicate"
                }
                // Unified QB run items carry no answer until the server judges
                // the submission; there is nothing to range-check before then.
                if (item.answerKnown) {
                    if (item.answerIndex !in item.options.indices) {
                        errors += "$prefix.answerIndex: out of range"
                    }
                    when (item.answerKind) {
                        QuizAnswerKind.SINGLE -> {
                            if (item.answerIndices.isNotEmpty()) {
                                errors += "$prefix.answerIndices: not allowed for single"
                            }
                        }
                        QuizAnswerKind.MULTIPLE -> {
                            // QB-judged answers may mark every option correct; the
                            // local bank keeps the stricter "leave a distractor".
                            val maxCorrect = if (item.serverJudged) {
                                item.options.size
                            } else {
                                item.options.lastIndex
                            }
                            if (!item.serverJudged && item.options.size < 3) {
                                errors += "$prefix.options: multiple-choice requires at least 3"
                            }
                            if (item.answerIndices.size !in 2..maxCorrect) {
                                errors += "$prefix.answerIndices: count out of range"
                            }
                            if (item.answerIndices != item.answerIndices.distinct().sorted()) {
                                errors += "$prefix.answerIndices: not sorted and unique"
                            }
                            if (item.answerIndices.any { it !in item.options.indices }) {
                                errors += "$prefix.answerIndices: out of range"
                            }
                            if (!item.serverJudged && item.answerIndices.size == item.options.size) {
                                errors += "$prefix.answerIndices: must leave a distractor"
                            }
                            if (item.answerIndices.firstOrNull() != item.answerIndex) {
                                errors += "$prefix.answerIndex: mismatch"
                            }
                        }
                        QuizAnswerKind.READ_ALOUD -> Unit
                        // Handled by the outer dictation branch above.
                        QuizAnswerKind.DICTATION -> Unit
                    }
                }
            }
            if (item.explanation.length > QUIZ_MAX_EXPLANATION_CHARS) errors += "$prefix.explanation: too long"
            if (item.listenText.length > QUIZ_MAX_LISTEN_TEXT_CHARS) errors += "$prefix.listenText: too long"
            if (item.subject.length > 32 || item.grade.length > 32) errors += "$prefix.metadata: too long"
            if (item.difficulty.isNotEmpty() && item.difficulty !in difficulties) {
                errors += "$prefix.difficulty: invalid"
            }
            if (item.points !in 1..5) errors += "$prefix.points: out of range"
            if (item.timeLimitSec !in QUIZ_MIN_TIME_LIMIT_SEC..QUIZ_MAX_TIME_LIMIT_SEC) errors += "$prefix.timeLimitSec: out of range"
            if (item.recommendedTimeSec !in QUIZ_MIN_TIME_LIMIT_SEC..QUIZ_MAX_TIME_LIMIT_SEC) errors += "$prefix.recommendedTimeSec: out of range"
            if (item.cacheId.length > 64) errors += "$prefix.cacheId: too long"
            item.visual?.let { visual ->
                QuizVisualCodec.issues(visual, "$prefix.visual").forEach { errors += it }
            }
            if (item.sourceKind.length > 32) errors += "$prefix.sourceKind: too long"
            if (item.sourceRef.length > 128) errors += "$prefix.sourceRef: too long"
        }
    }

    private fun validateStatus(session: QuizSession, errors: MutableList<String>) {
        // v5 has no minimum-correct gate: minCorrectCount is a legacy/cloud field
        // and may legitimately be larger than one local round. Older records
        // keep the historical consistency check.
        if (session.originSchemaVersion < 5 &&
            session.config.minCorrectCount > session.items.size
        ) {
            errors += "config.minCorrectCount: greater than item count"
        }
        val run = session.run
        when (session.status) {
            QuizSessionStatus.DRAFT, QuizSessionStatus.READY -> {
                if (run != null) errors += "session.run: not allowed for status"
            }
            QuizSessionStatus.RUNNING, QuizSessionStatus.SETTLING,
            QuizSessionStatus.STARTING, QuizSessionStatus.START_FAILED,
            -> {
                if (run == null) {
                    errors += "session.run: required for status"
                    return
                }
                if (run.startedAt <= 0) errors += "run.startedAt: invalid"
                if (!date.matches(run.startedDate)) errors += "run.startedDate: invalid"
                if (run.deadlineAt < run.startedAt) errors += "run.deadlineAt: invalid"
                if (run.index !in 0..session.items.size) errors += "run.index: out of range"
                if (run.correctCount !in 0..session.items.size) errors += "run.correctCount: out of range"
                if (run.earnedPoints !in 0..session.items.sumOf { it.points }) {
                    errors += "run.earnedPoints: out of range"
                }
                // Local v5+ rounds have no per-round reward cap; the day's quota limits the
                // session they can start. Hosted rounds keep the server-agreed cap.
                val localUncapped = session.cloudMemberId == null &&
                    session.originSchemaVersion >= 5
                val maxEarned = when {
                    // Unified runs are settled by the QB/main backend; the TV
                    // only mirrors the server's per-answer amounts for display.
                    session.cloudRunUid != null -> QUIZ_MAX_EARNED_MINUTES
                    localUncapped -> QUIZ_MAX_EARNED_MINUTES
                    session.originSchemaVersion >= 4 ->
                        minOf(session.config.maxEarnedMinutes, QUIZ_MAX_EARNED_MINUTES)
                    else -> session.config.maxEarnedMinutes
                }
                if (run.earnedMinutes !in 0..maxEarned) {
                    errors += "run.earnedMinutes: out of range"
                }
                if (run.earnedSeconds !in 0..QUIZ_DOC_MAX_MAX_EARNED_SECONDS) {
                    errors += "run.earnedSeconds: out of range"
                }
                if (run.earnedSeconds > 0 && session.originSchemaVersion < 6) {
                    errors += "run.earnedSeconds: not allowed before schema 6"
                }
                if (run.savedRemainingMs < 0 || run.savedAt < 0) errors += "run.saved: invalid"
                if (run.feedbackRemainingMs < 0) errors += "run.feedbackRemainingMs: invalid"
                if (run.feedbackOpen) {
                    if (run.submissions.isEmpty()) errors += "run.feedbackOpen: missing submission"
                    if (run.index < session.items.size && run.feedbackRemainingMs <= 0) {
                        errors += "run.feedbackRemainingMs: required while feedback is open"
                    }
                    if (run.index >= session.items.size && run.feedbackRemainingMs != 0L) {
                        errors += "run.feedbackRemainingMs: unexpected after the last answer"
                    }
                } else if (run.feedbackRemainingMs != 0L) {
                    errors += "run.feedbackRemainingMs: only allowed while feedback is open"
                }
                val known = session.items.map { it.questionId }.toSet()
                val submitted = mutableSetOf<String>()
                run.submissions.forEachIndexed { i, sub ->
                    val item = session.items.firstOrNull { it.questionId == sub.questionId }
                    if (item == null) {
                        errors += "run.submissions[$i].questionId: unknown"
                    } else if (item.isReadAloud) {
                        if (sub.selectedIndex != null) {
                            errors += "run.submissions[$i].selectedIndex: not allowed for read-aloud"
                        }
                        if (sub.selectedIndices.isNotEmpty()) {
                            errors += "run.submissions[$i].selectedIndices: not allowed for read-aloud"
                        }
                        val spec = item.readAloud
                        if (spec == null) {
                            errors += "run.submissions[$i].readAloud: missing spec"
                        } else if (sub.timedOut) {
                            if (sub.score != null) {
                                errors += "run.submissions[$i].score: timeout must be null"
                            }
                            if (sub.correct) {
                                errors += "run.submissions[$i].correct: timeout must be wrong"
                            }
                        } else {
                            val score = sub.score
                            if (score == null || score !in 0..100) {
                                errors += "run.submissions[$i].score: required 0..100"
                            } else if (sub.correct != (score >= spec.passScore)) {
                                errors += "run.submissions[$i].correct: inconsistent with score"
                            }
                        }
                    } else if (item.isDictation) {
                        if (sub.selectedIndex != null) {
                            errors += "run.submissions[$i].selectedIndex: not allowed for dictation"
                        }
                        if (sub.selectedIndices.isNotEmpty()) {
                            errors += "run.submissions[$i].selectedIndices: not allowed for dictation"
                        }
                        if (sub.score != null) {
                            errors += "run.submissions[$i].score: not allowed for dictation"
                        }
                        val answer = sub.textAnswer
                        if (answer == null || !QuizDictationText.isValidInput(answer)) {
                            errors += "run.submissions[$i].textAnswer: required lowercase letters"
                        } else if (sub.timedOut) {
                            if (sub.correct) {
                                errors += "run.submissions[$i].correct: timeout must be wrong"
                            }
                        } else if (sub.correct != QuizDictationText.isMatch(item.prompt, answer)) {
                            errors += "run.submissions[$i].correct: inconsistent with textAnswer"
                        }
                    } else {
                        if (sub.score != null) {
                            errors += "run.submissions[$i].score: only allowed for read-aloud"
                        }
                        if (sub.textAnswer != null) {
                            errors += "run.submissions[$i].textAnswer: only allowed for dictation"
                        }
                        if (sub.selectedIndex != null && sub.selectedIndex !in item.options.indices) {
                            errors += "run.submissions[$i].selectedIndex: out of range"
                        } else {
                            when (item.answerKind) {
                                QuizAnswerKind.SINGLE -> {
                                    if (sub.selectedIndices.isNotEmpty()) {
                                        errors += "run.submissions[$i].selectedIndices: not allowed for single"
                                    }
                                }
                                QuizAnswerKind.MULTIPLE -> {
                                    if (sub.timedOut) {
                                        if (sub.selectedIndex != null || sub.selectedIndices.isNotEmpty()) {
                                            errors += "run.submissions[$i].selectedIndices: timeout must be empty"
                                        }
                                    } else {
                                        if (sub.selectedIndices.isEmpty()) {
                                            errors += "run.submissions[$i].selectedIndices: required"
                                        }
                                        if (sub.selectedIndices.any { it !in item.options.indices }) {
                                            errors += "run.submissions[$i].selectedIndices: out of range"
                                        }
                                        if (sub.selectedIndices != sub.selectedIndices.distinct().sorted()) {
                                            errors += "run.submissions[$i].selectedIndices: not sorted and unique"
                                        }
                                        if (sub.selectedIndex != sub.selectedIndices.firstOrNull()) {
                                            errors += "run.submissions[$i].selectedIndex: mismatch"
                                        }
                                    }
                                }
                                QuizAnswerKind.READ_ALOUD -> Unit
                                // Handled by the outer dictation branch above.
                                QuizAnswerKind.DICTATION -> Unit
                            }
                        }
                    }
                    if (!submitted.add(sub.questionId)) errors += "run.submissions[$i].questionId: duplicate"
                    if (sub.answeredAt <= 0) errors += "run.submissions[$i].answeredAt: invalid"
                    if (sub.rewardSeconds !in 0..QUIZ_DOC_MAX_MAX_EARNED_SECONDS) {
                        errors += "run.submissions[$i].rewardSeconds: out of range"
                    }
                    if (sub.penaltySeconds !in 0..QUIZ_DOC_MAX_MAX_EARNED_SECONDS) {
                        errors += "run.submissions[$i].penaltySeconds: out of range"
                    }
                    if (sub.rewardSeconds > 0 && sub.penaltySeconds > 0) {
                        errors += "run.submissions[$i].rewardSeconds: conflicts with penalty"
                    }
                    val hold = sub.feedbackHoldMs
                    if (hold != null) {
                        if (hold !in 0..QUIZ_MAX_FEEDBACK_HOLD_MS) {
                            errors += "run.submissions[$i].feedbackHoldMs: out of range"
                        }
                        if (sub.correct && hold != 0L) {
                            errors += "run.submissions[$i].feedbackHoldMs: correct answer must be 0"
                        }
                    }
                }
                if (run.correctCount != run.submissions.count { it.correct }) {
                    errors += "run.correctCount: inconsistent"
                }
                if (run.earnedPoints != run.submissions.filter { it.correct }.sumOf { sub ->
                        session.items.firstOrNull { it.questionId == sub.questionId }?.points ?: 0
                    }
                ) {
                    errors += "run.earnedPoints: inconsistent"
                }
            }
        }
    }
}
