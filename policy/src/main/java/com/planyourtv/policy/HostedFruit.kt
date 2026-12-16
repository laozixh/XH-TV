package com.planyourtv.policy

import org.json.JSONArray
import org.json.JSONObject

/**
 * The cloud fruit account projected for the hosted rule guard.
 *
 * It is a read-only cache of the orchard's device context (`memberEnabled` / `deviceEnabled` /
 * `canUnlock` / exchange rate / balance / this-time max / daily remaining). The execution layer
 * reads it like any other HOSTED cache: the LOCAL ledger is never touched, and the cloud member
 * id scopes the document so one child's balance cannot appear on another child's lock screen.
 *
 * [featureEnabled] is the product-level switch (parent or device turned fruit exchange off); a
 * false value hides the route. [routeEnabled] is the orchard's live verdict for an exchange that
 * can be submitted right now. Keeping the two apart lets the TV show the row with its blocking
 * reason when the child simply has no fruit yet, instead of making the row disappear and look
 * like a bug. [maxFruits] and [dailyRemaining] are the backend's own ceilings; the planner must
 * not shrink them with unrelated LOCAL counters.
 *
 * [balanceType] / [balanceTypeLabel] and [blockers] are HOSTED display metadata. They never
 * participate in LOCAL planning; the TV uses them only to name the account being debited and to
 * explain why the orchard's live verdict is false.
 */
data class HostedFruitFacts(
    val memberId: Long = 0L,
    val featureEnabled: Boolean = false,
    val routeEnabled: Boolean = false,
    val exchangeRateMinutesPerFruit: Int = 0,
    /** Orchard protocol key (`新增可用` / `总储备` / `累计余额`); the UI localizes it. */
    val balanceType: String = "",
    /** Server-provided fallback name for an account key this TV does not know yet. */
    val balanceTypeLabel: String = "",
    val availableFruitHundredths: Long = 0L,
    val maxFruits: Int = 0,
    /** -1 = unlimited; otherwise successful exchanges still available today. */
    val dailyRemaining: Int = -1,
    /** Parent-side reasons when [routeEnabled] is false; already human-readable server text. */
    val blockers: List<String> = emptyList(),
    val fetchedAtEpochMs: Long = 0L,
) {
    fun encode(): JSONObject = JSONObject()
        .put("schemaVersion", SCHEMA_VERSION)
        .put("memberId", memberId)
        .put("featureEnabled", featureEnabled)
        .put("routeEnabled", routeEnabled)
        .put("exchangeRateMinutesPerFruit", exchangeRateMinutesPerFruit)
        .put("balanceType", balanceType)
        .put("balanceTypeLabel", balanceTypeLabel)
        .put("availableFruitHundredths", availableFruitHundredths)
        .put("maxFruits", maxFruits)
        .put("dailyRemaining", dailyRemaining)
        .put("blockers", JSONArray(blockers))
        .put("fetchedAtEpochMs", fetchedAtEpochMs)

    companion object {
        const val SCHEMA_VERSION = 1
        private const val MAX_FRUIT_HUNDREDTHS = 1_000_000L
        private const val MAX_WHOLE_FRUITS = 10_000
        private const val MAX_ACCOUNT_CHARS = 40
        private const val MAX_BLOCKERS = 8
        private const val MAX_BLOCKER_CHARS = 120

        fun decode(raw: String?): HostedFruitFacts? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val json = JSONObject(raw)
                if (json.optInt("schemaVersion", -1) != SCHEMA_VERSION) return@runCatching null
                val memberId = json.optLong("memberId", 0L)
                val rate = json.optInt("exchangeRateMinutesPerFruit", 0)
                val available = json.optLong("availableFruitHundredths", -1L)
                val maxFruits = json.optInt("maxFruits", -1)
                val dailyRemaining = json.optInt("dailyRemaining", -2)
                val fetchedAt = json.optLong("fetchedAtEpochMs", 0L)
                // Old cached documents have no featureEnabled; fail closed and let the next
                // refresh repopulate it instead of guessing that the row was enabled.
                val featureEnabled = json.optBoolean("featureEnabled", false)
                val routeEnabled = json.optBoolean("routeEnabled", false)
                // Additive display metadata. A cache written before this field existed simply
                // loses the account name until the next context refresh; the verdict itself is
                // still the same document.
                val balanceType = json.optString("balanceType", "").trim()
                val balanceTypeLabel = json.optString("balanceTypeLabel", "").trim()
                    .take(MAX_ACCOUNT_CHARS)
                val blockers = ArrayList<String>()
                val rawBlockers = json.optJSONArray("blockers")
                if (rawBlockers != null) {
                    for (i in 0 until rawBlockers.length()) {
                        if (blockers.size >= MAX_BLOCKERS) break
                        rawBlockers.optString(i, "").trim()
                            .takeIf { it.isNotEmpty() }
                            ?.let { blockers += it.take(MAX_BLOCKER_CHARS) }
                    }
                }
                if (memberId <= 0L ||
                    rate !in 0..FruitFacts.MAX_RATE ||
                    available !in 0L..MAX_FRUIT_HUNDREDTHS ||
                    maxFruits !in 0..MAX_WHOLE_FRUITS ||
                    dailyRemaining !in -1..MAX_WHOLE_FRUITS ||
                    fetchedAt <= 0L
                ) {
                    return@runCatching null
                }
                if (routeEnabled && (rate !in FruitFacts.MIN_RATE..FruitFacts.MAX_RATE ||
                        maxFruits < 1)
                ) {
                    return@runCatching null
                }
                HostedFruitFacts(
                    memberId = memberId,
                    featureEnabled = featureEnabled,
                    routeEnabled = routeEnabled,
                    exchangeRateMinutesPerFruit = rate,
                    balanceType = balanceType.take(MAX_ACCOUNT_CHARS),
                    balanceTypeLabel = balanceTypeLabel.take(MAX_ACCOUNT_CHARS),
                    availableFruitHundredths = available,
                    maxFruits = maxFruits,
                    dailyRemaining = dailyRemaining,
                    blockers = blockers,
                    fetchedAtEpochMs = fetchedAt,
                )
            }.getOrNull()
        }
    }
}