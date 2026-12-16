package com.planyourtv.policy

import org.json.JSONObject

/**
 * Read-only device-control entitlement projected by the orchard (2026-11-28).
 *
 * <p>This is a HOSTED cache only: LOCAL mode never reads it and the desktop must keep its own
 * switches as the sole authority there. It exists so the four unlock routes can be greyed out
 * together before the child taps one, instead of each route discovering the 4001 only after a
 * request. The cache is not a permission boundary: the server re-checks every route and remains
 * the only place that can grant time.
 *
 * <p>[deviceControl] false means the bound family is on a tier without device control (free or
 * no-device). [fetchedAtEpochMs] is written by the TV when it receives the config snapshot;
 * stale documents are accepted because the periodic config poll refreshes them every few
 * seconds, and a missing document means "unknown" (no local gate).
 */
data class HostedEntitlement(
    val deviceControl: Boolean,
    /** Raw tier from the server (`VIP`, `永久免费权益`, `无设备会员`); diagnostics only. */
    val tier: String = "",
    /** Server-projected display name (`含设备会员` / `免费版` / `无设备会员`); display only. */
    val tierLabel: String = "",
    /** Whether the membership is currently active; free/expired is false. */
    val active: Boolean = false,
    /** Lifetime entitlement; the server supplies `remainingText = 永久有效`. */
    val lifetime: Boolean = false,
    /** Raw expiry (epoch millis); 0 when free, unbound, or the backend omitted it. */
    val endDateMillis: Long = 0L,
    /** Remaining minutes from the server, rounded up; 0 when free/lifetime/unknown. */
    val remainingMinutes: Long = 0L,
    /**
     * Server-formatted remaining time (`剩余 29 天` / `剩余 5 小时 20 分钟` / `永久有效`).
     * The TV shows it verbatim: it never computes days or builds localized time copy itself.
     */
    val remainingText: String = "",
    /**
     * Server reason when [deviceControl] is false. The TV shows it verbatim and never localizes
     * or substitutes its own membership copy, so the open-source client carries no brand text.
     */
    val message: String = "",
    val fetchedAtEpochMs: Long = 0L,
) {
    fun encode(): JSONObject = JSONObject()
        .put("schemaVersion", SCHEMA_VERSION)
        .put("deviceControl", deviceControl)
        .put("tier", tier)
        .put("tierLabel", tierLabel)
        .put("active", active)
        .put("lifetime", lifetime)
        .put("endDateMillis", endDateMillis)
        .put("remainingMinutes", remainingMinutes)
        .put("remainingText", remainingText)
        .put("message", message)
        .put("fetchedAtEpochMs", fetchedAtEpochMs)

    companion object {
        const val SCHEMA_VERSION = 1
        private const val MAX_TEXT_CHARS = 120

        /** Older caches stored the literal "null" for an absent server message. */
        private fun JSONObject.optDisplayString(name: String): String {
            if (isNull(name)) return ""
            val value = optString(name, "").trim()
            return if (value == "null") "" else value.take(MAX_TEXT_CHARS)
        }

        fun decode(raw: String?): HostedEntitlement? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val json = JSONObject(raw)
                if (json.optInt("schemaVersion", -1) != SCHEMA_VERSION) return@runCatching null
                if (!json.has("deviceControl")) return@runCatching null
                val fetchedAt = json.optLong("fetchedAtEpochMs", 0L)
                if (fetchedAt <= 0L) return@runCatching null
                HostedEntitlement(
                    deviceControl = json.optBoolean("deviceControl", false),
                    tier = json.optDisplayString("tier"),
                    tierLabel = json.optDisplayString("tierLabel"),
                    active = json.optBoolean("active", false),
                    lifetime = json.optBoolean("lifetime", false),
                    endDateMillis = json.optLong("endDateMillis", 0L).coerceAtLeast(0L),
                    remainingMinutes = json.optLong("remainingMinutes", 0L).coerceAtLeast(0L),
                    remainingText = json.optDisplayString("remainingText"),
                    message = json.optDisplayString("message"),
                    fetchedAtEpochMs = fetchedAt,
                )
            }.getOrNull()
        }
    }
}