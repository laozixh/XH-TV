package com.planyourtv.policy

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * The cloud family identity shipped with one `/devices/current/config` snapshot.
 *
 * This is the remote account system's projection, not a local roster. It is cached so a TV that
 * starts while the backend is unreachable still shows the same cloud member it last synced.
 */
internal data class CloudIdentitySnapshot(
    val activeMemberId: Long?,
    val activeMemberName: String,
    val activeMemberIcon: String,
    val members: List<CloudMember>,
)

/**
 * JSON contract for [CloudIdentityStore]. Malformed rows fail the whole cache instead of
 * inventing a member: a missing cloud identity must stay visibly missing on a cloud TV.
 */
internal object CloudIdentityCodec {
    fun encode(snapshot: CloudIdentitySnapshot): String = JSONObject().apply {
        put("activeMemberId", snapshot.activeMemberId ?: JSONObject.NULL)
        put("activeMemberName", snapshot.activeMemberName)
        put("activeMemberIcon", snapshot.activeMemberIcon)
        put("members", JSONArray().apply {
            snapshot.members.forEach { member ->
                put(
                    JSONObject().apply {
                        put("memberId", member.memberId)
                        put("name", member.name)
                        put("avatarUrl", member.avatarUrl)
                        put("isChild", member.isChild ?: JSONObject.NULL)
                    },
                )
            }
        })
    }.toString()

    fun decode(raw: String?): CloudIdentitySnapshot? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val root = JSONObject(raw)
            val activeId = if (root.isNull("activeMemberId")) {
                null
            } else {
                root.optLong("activeMemberId", 0L).takeIf { it > 0L }
            }
            val rows = root.optJSONArray("members") ?: return null
            val members = ArrayList<CloudMember>(rows.length())
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: return null
                val memberId = row.optLong("memberId", 0L)
                if (memberId <= 0L) return null
                val isChild = if (row.has("isChild") && !row.isNull("isChild")) {
                    row.optBoolean("isChild")
                } else {
                    null
                }
                members.add(
                    CloudMember(
                        memberId = memberId,
                        name = row.optString("name", ""),
                        avatarUrl = row.optString("avatarUrl", ""),
                        isChild = isChild,
                    ),
                )
            }
            CloudIdentitySnapshot(
                activeMemberId = activeId,
                activeMemberName = root.optString("activeMemberName", ""),
                activeMemberIcon = root.optString("activeMemberIcon", ""),
                members = members,
            )
        }.getOrNull()
    }
}

/**
 * Remote-identity cache owned by the policy module.
 *
 * Only [PolicyRuntime] writes it, and only from a successful config snapshot. It never reads or
 * writes FamilyHub's keys: switching the TV offline must not surface a local child as a cloud
 * member, and a local setup must never inherit a bound family's roster.
 */
internal object CloudIdentityStore {
    private const val TAG = "CloudIdentityStore"

    fun load(): CloudIdentitySnapshot? {
        if (!TvStore.isReady) return null
        val raw = TvStore.getString(PolicyKeys.CLOUD_IDENTITY, null) ?: return null
        val decoded = CloudIdentityCodec.decode(raw)
        if (decoded == null) {
            Log.w(TAG, "cloud identity cache is unreadable; starting without a cached member")
        }
        return decoded
    }

    fun save(snapshot: CloudIdentitySnapshot) {
        if (!TvStore.isReady) return
        val raw = CloudIdentityCodec.encode(snapshot)
        if (!TvStore.putStringDurable(PolicyKeys.CLOUD_IDENTITY, raw)) {
            Log.w(TAG, "could not persist the cloud identity cache")
        }
        TvStore.sync()
    }

    fun clear() {
        if (!TvStore.isReady) return
        TvStore.removeDurable(PolicyKeys.CLOUD_IDENTITY)
        TvStore.sync()
    }
}