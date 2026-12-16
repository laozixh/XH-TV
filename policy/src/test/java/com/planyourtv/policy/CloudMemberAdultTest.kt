package com.planyourtv.policy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The single adult/child test used by the quiz sync and planner (2026-12-04). */
class CloudMemberAdultTest {
    private fun state(activeId: Long?, members: List<CloudMember>) = PolicyUiState(
        cloudActiveMemberId = activeId,
        cloudMembers = members,
    )

    @Test
    fun theActiveAdultIsDetected() {
        val state = state(
            activeId = 5L,
            members = listOf(
                CloudMember(memberId = 5L, name = "妈妈", isChild = false),
                CloudMember(memberId = 9L, name = "小明", isChild = true),
            ),
        )

        assertTrue(state.activeMemberIsAdult())
    }

    @Test
    fun anActiveChildIsNotAnAdult() {
        val state = state(
            activeId = 9L,
            members = listOf(CloudMember(memberId = 9L, name = "小明", isChild = true)),
        )

        assertFalse(state.activeMemberIsAdult())
    }

    @Test
    fun anUnknownFlagOrMissingMemberStaysUnknown() {
        // Older backends do not ship the flag; guessing "adult" would break the child's quiz.
        assertFalse(
            state(activeId = 5L, members = listOf(CloudMember(memberId = 5L))).activeMemberIsAdult(),
        )
        assertFalse(
            state(activeId = 5L, members = listOf(CloudMember(memberId = 9L, isChild = true)))
                .activeMemberIsAdult(),
        )
        assertFalse(state(activeId = null, members = emptyList()).activeMemberIsAdult())
    }
}