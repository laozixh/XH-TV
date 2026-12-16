package com.planyourtv.policy

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostedEntitlementTest {
    private val now = 1_760_000_000_000L

    private fun entitlement(
        deviceControl: Boolean = true,
        tier: String = "VIP",
        tierLabel: String = "含设备会员",
        message: String = "",
        fetchedAtEpochMs: Long = now,
    ) = HostedEntitlement(
        deviceControl = deviceControl,
        tier = tier,
        tierLabel = tierLabel,
        message = message,
        fetchedAtEpochMs = fetchedAtEpochMs,
    )

    /** The TV caches the server verdict and reads it again after a restart. */
    @Test
    fun theDocumentRoundTripsThroughJson() {
        val original = entitlement(deviceControl = false, tier = "无设备会员", tierLabel = "免费版",
            message = "请家长在服务端配置的开通提示里完成升级后再解锁").copy(
            active = true,
            lifetime = false,
            endDateMillis = now + 3_600_000L,
            remainingMinutes = 60L,
            remainingText = "剩余 60 分钟",
        )
        val decoded = HostedEntitlement.decode(original.encode().toString())

        assertEquals(original, decoded)
    }

    @Test
    fun aRefusalKeepsItsReason() {
        val decoded = HostedEntitlement.decode(entitlement(deviceControl = false).encode().toString())

        assertNotNull(decoded)
        assertFalse(decoded!!.deviceControl)
    }

    /**
     * An old backend does not send `entitlement` at all. That must decode to "unknown", never to a
     * refusal: gating on a missing field would lock every family out during a rolling upgrade.
     */
    @Test
    fun aMissingVerdictIsUnknownRatherThanRefused() {
        val json = JSONObject(entitlement().encode().toString())
        json.remove("deviceControl")
        assertNull(HostedEntitlement.decode(json.toString()))

        assertNull(HostedEntitlement.decode("""{"schemaVersion":1,"fetchedAtEpochMs":$now}"""))
    }

    @Test
    fun fetchTimeAndSchemaAreMandatory() {
        assertNull(HostedEntitlement.decode(entitlement(fetchedAtEpochMs = 0L).encode().toString()))

        val otherSchema = JSONObject(entitlement().encode().toString()).put("schemaVersion", 2)
        assertNull(HostedEntitlement.decode(otherSchema.toString()))
    }

    @Test
    fun garbageIsRejectedInsteadOfGuessed() {
        assertNull(HostedEntitlement.decode("not json"))
        assertNull(HostedEntitlement.decode(""))
        assertNull(HostedEntitlement.decode(null))
    }

    @Test
    fun displayTextIsTrimmedAndCapped() {
        val decoded = HostedEntitlement.decode(
            entitlement(tier = "  VIP  ", message = " ".repeat(4) + "x".repeat(300))
                .encode().toString(),
        )

        assertNotNull(decoded)
        assertEquals("VIP", decoded!!.tier)
        assertEquals(120, decoded.message.length)
    }

    /**
     * The backend sends `message: null` when the family is allowed. org.json's `optString`
     * would turn that into the literal "null", which must never reach the unlock panel (and
     * older caches may already hold that value).
     */
    @Test
    fun absentServerTextIsEmptyRatherThanTheLiteralNull() {
        val decoded = HostedEntitlement.decode(
            """{"schemaVersion":1,"deviceControl":false,"tier":"无设备会员","tierLabel":null,"message":null,"fetchedAtEpochMs":$now}""",
        )
        assertNotNull(decoded)
        assertEquals("", decoded!!.tierLabel)
        assertEquals("", decoded.remainingText)
        assertEquals("", decoded.message)

        val legacy = JSONObject(entitlement().encode().toString())
            .put("message", "null")
            .put("remainingText", "null")
        assertEquals("", HostedEntitlement.decode(legacy.toString())!!.message)
        assertEquals("", HostedEntitlement.decode(legacy.toString())!!.remainingText)
    }

    @Test
    fun futureFieldsAreIgnored() {
        val json = JSONObject(entitlement().encode().toString()).put("seats", 3)
        val decoded = HostedEntitlement.decode(json.toString())

        assertNotNull(decoded)
        assertTrue(decoded!!.deviceControl)
    }
}