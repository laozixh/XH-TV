package com.planyourtv.policy

import org.json.JSONArray
import org.json.JSONObject

/** JSON contract for focus study events. Field names match `DeviceStudyFocusReq.Event`. */
object StudyFocusCodec {
    fun toJson(event: StudyFocusEvent): JSONObject = JSONObject()
        .put("sessionId", event.sessionId)
        .put("action", event.action.name)
        .put("learnerId", event.learnerId)
        .put("studyPackage", event.studyPackage)
        .put("plannedSeconds", event.plannedSeconds)
        .put("studiedSeconds", event.studiedSeconds)
        .put("endReason", event.endReason ?: JSONObject.NULL)
        .put("seq", event.seq)

    fun fromJson(json: JSONObject): StudyFocusEvent? = runCatching {
        StudyFocusEvent(
            sessionId = json.getString("sessionId"),
            action = StudyFocusAction.valueOf(json.getString("action")),
            learnerId = json.getLong("learnerId"),
            studyPackage = json.getString("studyPackage"),
            plannedSeconds = json.optLong("plannedSeconds", 0L),
            studiedSeconds = json.optLong("studiedSeconds", 0L),
            endReason = json.stringOrNull("endReason"),
            seq = json.optLong("seq", 0L),
        )
    }.getOrNull()

    fun toJsonArray(events: List<StudyFocusEvent>): JSONArray = JSONArray().also { array ->
        events.forEach { array.put(toJson(it)) }
    }

    /** Wire shape: `seq` is local queue bookkeeping and is not part of the backend contract. */
    fun toApiJsonArray(events: List<StudyFocusEvent>): JSONArray = JSONArray().also { array ->
        events.forEach { event -> array.put(toJson(event).apply { remove("seq") }) }
    }

    fun fromJsonArray(raw: String?): List<StudyFocusEvent> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    fromJson(item)?.let(::add)
                }
            }
        }.getOrDefault(emptyList())
    }
}

/** Persists the focus reporter queue in TvStore. A failed read must not affect execution. */
object StudyFocusStore {
    fun load(): StudyFocusQueue {
        if (!TvStore.isReady) return StudyFocusQueue.empty()
        val raw = TvStore.getString(PolicyKeys.STUDY_FOCUS_QUEUE, null)
        return StudyFocusQueue.restore(StudyFocusCodec.fromJsonArray(raw))
    }

    fun save(queue: StudyFocusQueue) {
        if (!TvStore.isReady) return
        val events = queue.snapshot()
        if (events.isEmpty()) {
            TvStore.remove(PolicyKeys.STUDY_FOCUS_QUEUE)
        } else {
            TvStore.putString(
                PolicyKeys.STUDY_FOCUS_QUEUE,
                StudyFocusCodec.toJsonArray(events).toString(),
            )
        }
        TvStore.sync()
    }

    fun clear() {
        if (!TvStore.isReady) return
        TvStore.remove(PolicyKeys.STUDY_FOCUS_QUEUE)
        TvStore.sync()
    }
}

private fun JSONObject.stringOrNull(name: String): String? {
    if (isNull(name)) return null
    return optString(name, "").takeIf { it.isNotBlank() }
}