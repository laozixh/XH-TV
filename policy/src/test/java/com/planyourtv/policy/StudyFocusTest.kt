package com.planyourtv.policy

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StudyFocusTest {
    private val sessionId = "tvstudy-2026-11-29-1000-1a2b3c"

    private fun event(
        action: StudyFocusAction = StudyFocusAction.PROGRESS,
        session: String = sessionId,
        studiedSeconds: Long = 60L,
        endReason: String? = null,
        seq: Long = 0L,
    ) = StudyFocusEvent(
        sessionId = session,
        action = action,
        learnerId = 42L,
        studyPackage = "com.example.study",
        plannedSeconds = 3600L,
        studiedSeconds = studiedSeconds,
        endReason = endReason,
        seq = seq,
    )

    @Test
    fun newerProgressReplacesThePendingEvent() {
        val queue = StudyFocusQueue.empty()
        queue.enqueue(event(action = StudyFocusAction.START, studiedSeconds = 0L))
        queue.enqueue(event(studiedSeconds = 30L))
        queue.enqueue(event(studiedSeconds = 60L))
        assertEquals(1, queue.snapshot().size)
        val pending = queue.snapshot().single()
        assertEquals(StudyFocusAction.PROGRESS, pending.action)
        assertEquals(60L, pending.studiedSeconds)
        assertEquals(3L, pending.seq)
    }

    @Test
    fun endBlocksLateProgress() {
        val queue = StudyFocusQueue.empty()
        queue.enqueue(event())
        queue.enqueue(event(action = StudyFocusAction.END, endReason = "COMPLETED"))
        val blocked = queue.enqueue(event(studiedSeconds = 120L))
        assertEquals(StudyFocusAction.END, blocked.action)
        assertEquals(StudyFocusAction.END, queue.snapshot().single().action)
    }

    @Test
    fun acknowledgeKeepsAProgressEventQueuedDuringTheRequest() {
        val queue = StudyFocusQueue.empty()
        queue.enqueue(event(studiedSeconds = 30L))
        val delivered = queue.snapshot()
        queue.enqueue(event(studiedSeconds = 60L))
        queue.acknowledge(delivered)
        assertEquals(60L, queue.snapshot().single().studiedSeconds)

        queue.acknowledge(queue.snapshot())
        assertTrue(queue.isEmpty)
    }

    @Test
    fun discardDropsOnlyTheSettledRound() {
        val queue = StudyFocusQueue.empty()
        queue.enqueue(event(session = "a"))
        queue.enqueue(event(session = "b"))
        assertTrue(queue.discard("a"))
        assertFalse(queue.discard("missing"))
        assertEquals(listOf("b"), queue.snapshot().map { it.sessionId })
    }

    @Test
    fun jsonRoundTripKeepsAllFields() {
        val original = event(action = StudyFocusAction.END, endReason = "MEMBER_SWITCH", seq = 9L)
        assertEquals(original, StudyFocusCodec.fromJson(StudyFocusCodec.toJson(original)))
    }

    @Test
    fun apiJsonOmitsTheLocalSequence() {
        val array = StudyFocusCodec.toApiJsonArray(listOf(event(seq = 7L)))
        val json = array.getJSONObject(0)
        assertFalse(json.has("seq"))
        assertEquals(sessionId, json.getString("sessionId"))
        assertEquals("PROGRESS", json.getString("action"))
        assertEquals(42L, json.getLong("learnerId"))
    }

    @Test
    fun invalidEntriesAreSkippedWhenRestoring() {
        val valid = StudyFocusCodec.toJson(event(seq = 1L))
        val array = JSONArray().put(valid).put("not-an-event").put(42)
        assertEquals(1, StudyFocusCodec.fromJsonArray(array.toString()).size)
        assertTrue(StudyFocusCodec.fromJsonArray("{not json").isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun endNeedsAReason() {
        event(action = StudyFocusAction.END)
    }

    @Test(expected = IllegalArgumentException::class)
    fun progressCannotCarryAnEndReason() {
        event(endReason = "COMPLETED")
    }

    @Test(expected = IllegalArgumentException::class)
    fun anEventNeedsALearner() {
        event().copy(learnerId = 0L)
    }
}