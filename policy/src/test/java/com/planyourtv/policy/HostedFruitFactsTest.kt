package com.planyourtv.policy

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostedFruitFactsTest {
    private val now = 1_760_000_000_000L

    private fun facts(
        memberId: Long = 42L,
        feature: Boolean = true,
        route: Boolean = true,
        rate: Int = 2,
        available: Long = 1234L,
        maxFruits: Int = 5,
        dailyRemaining: Int = 3,
        accountType: String = "新增可用",
        accountLabel: String = "新增储备",
        blockers: List<String> = listOf("先完成今天的打卡任务才能解锁娱乐时长"),
    ) = HostedFruitFacts(
        memberId = memberId,
        featureEnabled = feature,
        routeEnabled = route,
        exchangeRateMinutesPerFruit = rate,
        balanceType = accountType,
        balanceTypeLabel = accountLabel,
        availableFruitHundredths = available,
        maxFruits = maxFruits,
        dailyRemaining = dailyRemaining,
        blockers = blockers,
        fetchedAtEpochMs = now,
    )

    /** The cached document is written by the TV and read by the plane planner after a restart. */
    @Test
    fun theDocumentRoundTripsThroughJson() {
        val original = facts()
        val decoded = HostedFruitFacts.decode(original.encode().toString())

        assertEquals(original, decoded)
    }

    @Test
    fun unlimitedAndZeroDailyRemainingAreDistinct() {
        assertEquals(
            -1,
            HostedFruitFacts.decode(facts(dailyRemaining = -1).encode().toString())
                ?.dailyRemaining,
        )
        assertEquals(
            0,
            HostedFruitFacts.decode(facts(dailyRemaining = 0).encode().toString())
                ?.dailyRemaining,
        )
    }

    /** The orchard disabled the route: the cache is still valid, it just hides the card. */
    @Test
    fun aDisabledRouteMayCarryZeroRateAndZeroCeiling() {
        val decoded = HostedFruitFacts.decode(
            facts(feature = false, route = false, rate = 0, maxFruits = 0, available = 0L)
                .encode().toString(),
        )

        assertNotNull(decoded)
        assertFalse(decoded!!.featureEnabled)
        assertFalse(decoded.routeEnabled)
    }

    /**
     * A zero fruit balance keeps the product switch on: the TV shows the row and explains
     * why it cannot exchange, instead of making the row disappear.
     */
    @Test
    fun anEnabledProductWithZeroBalanceKeepsTheRowMetadata() {
        val decoded = HostedFruitFacts.decode(
            facts(feature = true, route = false, available = 0L, maxFruits = 0)
                .encode().toString(),
        )

        assertNotNull(decoded)
        assertTrue(decoded!!.featureEnabled)
        assertFalse(decoded.routeEnabled)
        assertEquals(0L, decoded.availableFruitHundredths)
        assertEquals(0, decoded.maxFruits)
    }

    @Test
    fun anEnabledRouteMustHaveAUsableRateAndAtLeastOneWholeFruit() {
        assertNull(
            HostedFruitFacts.decode(facts(rate = 0).encode().toString()),
        )
        assertNull(
            HostedFruitFacts.decode(facts(rate = 61).encode().toString()),
        )
        assertNull(
            HostedFruitFacts.decode(facts(maxFruits = 0).encode().toString()),
        )
    }

    @Test
    fun memberBalanceAndFetchTimeAreMandatory() {
        assertNull(HostedFruitFacts.decode(facts(memberId = 0L).encode().toString()))
        assertNull(HostedFruitFacts.decode(facts(available = -1L).encode().toString()))
        assertNull(HostedFruitFacts.decode(facts(dailyRemaining = -2).encode().toString()))

        val noTime = JSONObject(facts().encode().toString()).put("fetchedAtEpochMs", 0L)
        assertNull(HostedFruitFacts.decode(noTime.toString()))
    }

    @Test
    fun anotherSchemaAndGarbageAreRejectedInsteadOfGuessed() {
        val otherSchema = JSONObject(facts().encode().toString()).put("schemaVersion", 2)
        assertNull(HostedFruitFacts.decode(otherSchema.toString()))
        assertNull(HostedFruitFacts.decode("not json"))
        assertNull(HostedFruitFacts.decode(""))
        assertNull(HostedFruitFacts.decode(null))
    }

    @Test
    fun unknownFieldsFromANewerBackendAreIgnored() {
        val json = JSONObject(facts().encode().toString())
            .put("blockers", "ignored")
            .put("serverTime", 123L)
        val decoded = HostedFruitFacts.decode(json.toString())

        assertNotNull(decoded)
        assertTrue(decoded!!.routeEnabled)
        assertEquals(1234L, decoded.availableFruitHundredths)
    }

    /** A cache written before account/blocker fields existed still drives the same verdict. */
    @Test
    fun anOlderCacheDefaultsTheDisplayMetadataWithoutLosingTheVerdict() {
        val json = JSONObject(facts().encode().toString())
        json.remove("balanceType")
        json.remove("balanceTypeLabel")
        json.remove("blockers")
        val decoded = HostedFruitFacts.decode(json.toString())

        assertNotNull(decoded)
        assertTrue(decoded!!.routeEnabled)
        assertEquals("", decoded.balanceType)
        assertEquals("", decoded.balanceTypeLabel)
        assertTrue(decoded.blockers.isEmpty())
    }

    @Test
    fun blockerListIsCappedAndBlankEntriesAreDropped() {
        val decoded = HostedFruitFacts.decode(
            facts(
                blockers = List(12) { if (it == 0) "  " else "blocker-$it" },
            ).encode().toString(),
        )

        assertNotNull(decoded)
        // Eight non-blank entries survive, in order; the blank first entry is discarded.
        assertEquals(8, decoded!!.blockers.size)
        assertEquals("blocker-1", decoded.blockers.first())
    }
}