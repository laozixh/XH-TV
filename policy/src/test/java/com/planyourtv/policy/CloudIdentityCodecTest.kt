package com.planyourtv.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The remote identity cache must round-trip exactly and reject incomplete rows. */
class CloudIdentityCodecTest {
    @Test
    fun activeMemberAndRosterRoundTrip() {
        val snapshot = CloudIdentitySnapshot(
            activeMemberId = 9L,
            activeMemberName = "小明",
            activeMemberIcon = "https://example.invalid/9.png",
            members = listOf(
                CloudMember(memberId = 5L, name = "妈妈", isChild = false),
                CloudMember(memberId = 9L, name = "小明", avatarUrl = "a.png", isChild = true),
            ),
        )

        val decoded = CloudIdentityCodec.decode(CloudIdentityCodec.encode(snapshot))

        assertEquals(snapshot, decoded)
    }

    @Test
    fun nullActiveAndUnknownChildFlagStayNull() {
        val snapshot = CloudIdentitySnapshot(
            activeMemberId = null,
            activeMemberName = "",
            activeMemberIcon = "",
            members = listOf(CloudMember(memberId = 7L, name = "旧后端成员")),
        )

        val decoded = CloudIdentityCodec.decode(CloudIdentityCodec.encode(snapshot))

        assertEquals(null, decoded?.activeMemberId)
        assertEquals(null, decoded?.members?.single()?.isChild)
    }

    @Test
    fun malformedRowsFailTheWholeCache() {
        assertNull(CloudIdentityCodec.decode(null))
        assertNull(CloudIdentityCodec.decode(""))
        assertNull(CloudIdentityCodec.decode("{"))
        assertNull(
            CloudIdentityCodec.decode(
                """{"activeMemberId":9,"members":[{"memberId":0,"name":"坏数据"}]}""",
            ),
        )
    }
}