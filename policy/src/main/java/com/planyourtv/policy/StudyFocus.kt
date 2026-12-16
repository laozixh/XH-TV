package com.planyourtv.policy

/** The three reportable moments of a focus study round. */
enum class StudyFocusAction {
    START,
    PROGRESS,
    END,
}

/**
 * One START/PROGRESS/END report for a TV focus study round.
 *
 * The TV remains the execution authority; these events only let the cloud account show the
 * round on the parent's device card, records page and study page. [sessionId] must equal the
 * id later sent to `/study-reward` so the backend can map the progress record and the reward
 * to the same study session.
 */
data class StudyFocusEvent(
    val sessionId: String,
    val action: StudyFocusAction,
    /** Cloud member id (`hostedSubjectId`); the backend rejects events without a learner. */
    val learnerId: Long,
    val studyPackage: String,
    val plannedSeconds: Long,
    val studiedSeconds: Long,
    /** Only END carries a reason. */
    val endReason: String? = null,
    /** Filled by [StudyFocusQueue]; the reporter sends batches in this order. */
    val seq: Long = 0L,
) {
    init {
        require(sessionId.isNotBlank() && sessionId.length <= 64) { "invalid sessionId" }
        require(learnerId > 0L) { "learnerId must be positive" }
        require(studyPackage.isNotBlank() && studyPackage.length <= 200) {
            "invalid studyPackage"
        }
        require(plannedSeconds >= 0L) { "plannedSeconds must not be negative" }
        require(studiedSeconds >= 0L) { "studiedSeconds must not be negative" }
        require(endReason == null || endReason.length <= 64) { "endReason is too long" }
        require(seq >= 0L) { "seq must not be negative" }
        if (action == StudyFocusAction.END) {
            require(!endReason.isNullOrBlank()) { "END needs a reason" }
        } else {
            require(endReason == null) { "only END carries an end reason" }
        }
    }

    companion object {
        /** The backend caps a focus record at one day; larger values are clamped before send. */
        const val MAX_SECONDS = 24L * 60L * 60L
    }
}

/** The runtime's one-way report channel; null while the hosted rule guard is detached. */
fun interface StudyFocusSink {
    fun onStudyFocus(event: StudyFocusEvent)
}

/**
 * In-memory reporter queue. Only the newest START/PROGRESS per session is pending; END
 * replaces everything and blocks later events, exactly like [RuleUsageQueue]. Acknowledge only
 * removes the exact delivered sequence so an event enqueued during a request is not lost.
 */
class StudyFocusQueue private constructor(
    restored: List<StudyFocusEvent>,
    nextSequence: Long,
) {
    private val pending = LinkedHashMap<String, StudyFocusEvent>()
    private var nextSequence = nextSequence

    init {
        restored.sortedBy { it.seq }.forEach { event -> pending[event.sessionId] = event }
    }

    fun enqueue(event: StudyFocusEvent): StudyFocusEvent {
        val current = pending[event.sessionId]
        if (current != null && current.action == StudyFocusAction.END &&
            event.action != StudyFocusAction.END
        ) {
            return current
        }
        val stamped = event.copy(seq = nextSequence)
        nextSequence += 1L
        pending[event.sessionId] = stamped
        return stamped
    }

    /** A stable batch in enqueue order; nothing is removed until [acknowledge]. */
    fun snapshot(): List<StudyFocusEvent> = pending.values.sortedBy { it.seq }

    fun acknowledge(delivered: List<StudyFocusEvent>) {
        for (event in delivered) {
            val current = pending[event.sessionId] ?: continue
            if (current.seq == event.seq) pending.remove(event.sessionId)
        }
    }

    /** Drops a round's unsent events after the backend settled it through `/study-reward`. */
    fun discard(sessionId: String): Boolean = pending.remove(sessionId) != null

    val isEmpty: Boolean get() = pending.isEmpty()

    companion object {
        fun empty(): StudyFocusQueue = StudyFocusQueue(emptyList(), nextSequence = 1L)

        fun restore(events: List<StudyFocusEvent>): StudyFocusQueue {
            val next = (events.maxOfOrNull { it.seq } ?: 0L) + 1L
            return StudyFocusQueue(events, nextSequence = next)
        }
    }
}