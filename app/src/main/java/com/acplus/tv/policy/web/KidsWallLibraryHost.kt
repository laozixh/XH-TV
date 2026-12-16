package com.acplus.tv.policy.web

import android.content.Context
import com.acplus.tv.policy.media.PolicyAudioLibrary
import com.acplus.tv.policy.media.PolicyMediaProfile
import com.acplus.tv.policy.media.PolicyMediaSubject
import com.acplus.tv.policy.media.PolicyVideoLibrary
import com.acplus.tv.policy.media.PolicyVideoValidation
import com.acplus.tv.quiz.QuizIntroVideo
import com.planyourtv.policy.PolicyRuntime
import com.planyourtv.runtime.FamilyHub
import com.planyourtv.web.KidsWallAction
import com.planyourtv.web.KidsWallHost
import com.planyourtv.web.KidsWallSubject
import com.planyourtv.web.LocalMediaPlayback
import com.planyourtv.web.ParentCenterActions
import com.planyourtv.web.ParentCenterActions.Outcome
import com.planyourtv.web.RawMediaReceive
import org.json.JSONObject
import java.io.InputStream

/**
 * TV/phone shell implementation of the independent kids-wallpaper service.
 *
 * The page edits exactly one child, chosen when the TV created the session. Every write and
 * snapshot therefore goes through the explicit-key [PolicyVideoLibrary] API with that child's
 * storage key, never through the device-wide wrappers the parent center uses; switching users
 * on the TV cannot retarget an open phone page.
 *
 * The catalogue refresh, downloads and audio downloads belong to the device, not to a child,
 * so they reuse [TvParentCenterActions] unchanged. Media files are device-shared as well; only
 * the selections and rotations are per child.
 */
object KidsWallLibraryHost : KidsWallHost {
    override fun supported(): Boolean = true

    override fun currentSubject(): KidsWallSubject? {
        val subject = PolicyVideoLibrary.currentSubject()
        return when (subject) {
            is PolicyMediaSubject.Local -> KidsWallSubject(
                storageKey = subject.storageKey,
                name = FamilyHub.state.value.members
                    .firstOrNull { it.userId == subject.userId }
                    ?.displayName
                    .orEmpty(),
                cloud = false,
            )
            is PolicyMediaSubject.Cloud -> KidsWallSubject(
                storageKey = subject.storageKey,
                name = PolicyRuntime.state.value.cloudMembers
                    .firstOrNull { it.memberId == subject.memberId }
                    ?.name
                    .orEmpty(),
                cloud = true,
            )
            // A device-wide or absent identity cannot be scoped to one child; the TV shows an
            // explicit "cannot open" state instead of opening a page on a borrowed namespace.
            PolicyMediaSubject.DeviceLegacy, PolicyMediaSubject.Unavailable -> null
        }
    }

    override fun snapshot(
        context: Context,
        subject: KidsWallSubject,
        refreshCatalog: Boolean,
        refreshAudioCatalog: Boolean,
    ): JSONObject {
        val media = mediaSubjectOf(subject)
            ?: throw IllegalArgumentException("kids wallpaper subject unavailable")
        return PolicyVideoLibrary.snapshotFor(
            context,
            media,
            autoRefreshCatalog = refreshCatalog,
            autoRefreshAudioCatalog = refreshAudioCatalog,
        )
    }

    override fun poster(context: Context, subject: KidsWallSubject, id: String): ByteArray? =
        PolicyVideoLibrary.poster(context, id)

    override fun playback(
        context: Context,
        subject: KidsWallSubject,
        id: String,
    ): LocalMediaPlayback? =
        PolicyVideoLibrary.playbackFile(context, id)?.let { LocalMediaPlayback(it.file, it.mime) }

    override fun audioPlayback(
        context: Context,
        subject: KidsWallSubject,
        id: String,
    ): LocalMediaPlayback? =
        PolicyAudioLibrary.playbackFile(context, id)?.let { LocalMediaPlayback(it.file, it.mime) }

    // The local receiver bounds a film by free space, not a fixed byte count (V66).
    override fun mediaMaxRequestBytes(): Long = PolicyVideoValidation.UNBOUNDED_REQUEST_BYTES

    override fun audioMaxBytes(): Long = PolicyAudioLibrary.MAX_AUDIO_BYTES

    override fun receiveMedia(
        context: Context,
        input: InputStream,
        declaredLength: Long,
        name: String,
    ): RawMediaReceive =
        when (val result = QuizIntroVideo.receive(context, input, declaredLength, name)) {
            is QuizIntroVideo.ReceiveResult.Ok ->
                RawMediaReceive.Ok(result.entry.id, result.entry.kind.wire)
            is QuizIntroVideo.ReceiveResult.Rejected -> RawMediaReceive.Rejected(result.code)
        }

    override fun receiveAudio(
        context: Context,
        input: InputStream,
        declaredLength: Long,
        name: String,
    ): RawMediaReceive =
        when (val result = PolicyAudioLibrary.receive(context, input, declaredLength, name)) {
            is PolicyAudioLibrary.ReceiveResult.Ok -> RawMediaReceive.Ok(result.entry.id)
            is PolicyAudioLibrary.ReceiveResult.Rejected -> RawMediaReceive.Rejected(result.code)
        }

    override fun action(
        context: Context,
        subject: KidsWallSubject,
        action: KidsWallAction,
        body: JSONObject,
    ): Outcome {
        val media = mediaSubjectOf(subject)
            ?: return ParentCenterActions.error(
                when {
                    action == KidsWallAction.SAVE_DICTATION_SOUNDS ->
                        "DICTATION_SUBJECT_UNAVAILABLE"
                    action.audio() -> "AUDIO_SUBJECT_UNAVAILABLE"
                    else -> "MEDIA_SUBJECT_UNAVAILABLE"
                },
            )
        return when (action) {
            KidsWallAction.REFRESH_MEDIA -> TvParentCenterActions.refreshMedia(context)
            KidsWallAction.DOWNLOAD_MEDIA -> TvParentCenterActions.downloadMedia(context, body)
            KidsWallAction.CANCEL_MEDIA -> TvParentCenterActions.cancelMediaDownload(body)
            KidsWallAction.SAVE_WALLPAPER -> saveWallpaper(context, media, body)
            KidsWallAction.SAVE_QUIZ -> saveQuiz(context, media, body)
            KidsWallAction.DELETE_MEDIA -> deleteMedia(context, media, body)
            KidsWallAction.REFRESH_AUDIO -> TvParentCenterActions.refreshAudio(context)
            KidsWallAction.DOWNLOAD_AUDIO -> TvParentCenterActions.downloadAudio(context, body)
            KidsWallAction.CANCEL_AUDIO -> TvParentCenterActions.cancelAudioDownload(body)
            KidsWallAction.SELECT_AUDIO -> selectAudio(context, media, body)
            KidsWallAction.DELETE_AUDIO -> deleteAudio(context, media, body)
            KidsWallAction.SAVE_DICTATION_SOUNDS -> saveDictationSounds(context, media, body)
        }
    }

    override fun mediaImageOrigin(): String {
        // Same host as the profile's catalogue (portrait on phone, TV catalogue on TV); an
        // unconfigured catalogue yields no extra CSP source, exactly as the parent center.
        val raw = PolicyMediaProfile.manifestUrl
        if (raw.isEmpty()) return ""
        val uri = runCatching { java.net.URI(raw) }.getOrNull() ?: return ""
        val host = uri.host ?: return ""
        if (uri.scheme != "https" || (uri.port != -1 && uri.port != 443) ||
            uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
            !host.matches(Regex("[A-Za-z0-9.-]+"))
        ) {
            return ""
        }
        return " https://" + host
    }

    // ------------------------------------------------------------------ per-subject writes

    /**
     * One save for the whole wallpaper draft: ordered rotation, image hold, sound switch and
     * background music. Split from [TvParentCenterActions.saveMediaWallpaper] only in that it
     * writes the session's explicit key; validation and outcome codes stay identical.
     */
    private fun saveWallpaper(
        context: Context,
        subject: PolicyMediaSubject,
        body: JSONObject,
    ): Outcome {
        val array = body.optJSONArray("ids")
            ?: return ParentCenterActions.error("MEDIA_PLAYLIST_INVALID")
        if (array.length() > PolicyVideoLibrary.WALLPAPER_MAX_ITEMS) {
            return ParentCenterActions.error("MEDIA_PLAYLIST_TOO_LONG")
        }
        val ids = ArrayList<String>(array.length())
        for (index in 0 until array.length()) {
            ids += array.optString(index, "").trim()
        }
        val intervalMs = body.optLong(
            "intervalMs",
            PolicyVideoLibrary.WALLPAPER_DEFAULT_INTERVAL_MS,
        )
        val sound = body.optBoolean("sound", false)
        val audioId = body.optString("audioId", "").trim()
        return when (
            PolicyVideoLibrary.saveLockConfigFor(
                context,
                ids,
                intervalMs,
                sound,
                audioId,
                subject.storageKey,
            )
        ) {
            PolicyVideoLibrary.EditResult.Ok ->
                ParentCenterActions.ok("MEDIA_WALLPAPER_SAVED")
            PolicyVideoLibrary.EditResult.NotFound ->
                ParentCenterActions.error("MEDIA_NOT_FOUND")
            PolicyVideoLibrary.EditResult.PlaylistTooLong ->
                ParentCenterActions.error("MEDIA_PLAYLIST_TOO_LONG")
            PolicyVideoLibrary.EditResult.PlaylistInvalid ->
                ParentCenterActions.error("MEDIA_PLAYLIST_INVALID")
            PolicyVideoLibrary.EditResult.RoleInvalid ->
                ParentCenterActions.error("MEDIA_SOUND_UNAVAILABLE")
            PolicyVideoLibrary.EditResult.DeleteFailed ->
                ParentCenterActions.error("MEDIA_DOWNLOAD_FAILED")
            PolicyVideoLibrary.EditResult.NotReady ->
                ParentCenterActions.error("MEDIA_NOT_READY")
            PolicyVideoLibrary.EditResult.Busy -> ParentCenterActions.error("MEDIA_BUSY")
            PolicyVideoLibrary.EditResult.SubjectUnavailable ->
                ParentCenterActions.error("MEDIA_SUBJECT_UNAVAILABLE")
        }
    }

    /** The quiz-intro visual and its optional custom audio, for this child only. */
    private fun saveQuiz(context: Context, subject: PolicyMediaSubject, body: JSONObject): Outcome {
        val id = body.optString("id", "").trim()
        val audioEnabled = body.optBoolean("audioEnabled", false)
        val audioId = body.optString("audioId", "").trim()
        return when (
            PolicyVideoLibrary.saveQuizIntroFor(
                context,
                id,
                audioEnabled,
                audioId,
                subject.storageKey,
            )
        ) {
            PolicyVideoLibrary.EditResult.Ok -> ParentCenterActions.ok("MEDIA_QUIZ_SAVED")
            PolicyVideoLibrary.EditResult.NotFound ->
                ParentCenterActions.error("MEDIA_NOT_FOUND")
            PolicyVideoLibrary.EditResult.RoleInvalid ->
                ParentCenterActions.error("MEDIA_QUIZ_AUDIO_INVALID")
            PolicyVideoLibrary.EditResult.DeleteFailed ->
                ParentCenterActions.error("MEDIA_DOWNLOAD_FAILED")
            PolicyVideoLibrary.EditResult.NotReady ->
                ParentCenterActions.error("MEDIA_NOT_READY")
            PolicyVideoLibrary.EditResult.Busy -> ParentCenterActions.error("MEDIA_BUSY")
            PolicyVideoLibrary.EditResult.PlaylistTooLong,
            PolicyVideoLibrary.EditResult.PlaylistInvalid ->
                ParentCenterActions.error("MEDIA_ROLE_INVALID")
            PolicyVideoLibrary.EditResult.SubjectUnavailable ->
                ParentCenterActions.error("MEDIA_SUBJECT_UNAVAILABLE")
        }
    }

    /** Drops one film from this child's roles and rotation, keeping every sibling's use. */
    private fun deleteMedia(
        context: Context,
        subject: PolicyMediaSubject,
        body: JSONObject,
    ): Outcome {
        val id = body.optString("id", "").trim()
        if (id.isEmpty()) return ParentCenterActions.error("MEDIA_NOT_FOUND")
        return when (PolicyVideoLibrary.deleteForSubject(context, subject, id)) {
            PolicyVideoLibrary.EditResult.Ok -> ParentCenterActions.ok("MEDIA_DELETED")
            PolicyVideoLibrary.EditResult.NotFound ->
                ParentCenterActions.error("MEDIA_NOT_FOUND")
            PolicyVideoLibrary.EditResult.Busy -> ParentCenterActions.error("MEDIA_BUSY")
            PolicyVideoLibrary.EditResult.DeleteFailed ->
                ParentCenterActions.error("MEDIA_DELETE_FAILED")
            PolicyVideoLibrary.EditResult.NotReady,
            PolicyVideoLibrary.EditResult.RoleInvalid,
            PolicyVideoLibrary.EditResult.PlaylistTooLong,
            PolicyVideoLibrary.EditResult.PlaylistInvalid ->
                ParentCenterActions.error("MEDIA_NOT_FOUND")
            PolicyVideoLibrary.EditResult.SubjectUnavailable ->
                ParentCenterActions.error("MEDIA_SUBJECT_UNAVAILABLE")
        }
    }

    private fun selectAudio(
        context: Context,
        subject: PolicyMediaSubject,
        body: JSONObject,
    ): Outcome {
        val id = body.optString("id", "").trim()
        return when (PolicyVideoLibrary.selectLockAudioFor(context, id, subject.storageKey)) {
            PolicyVideoLibrary.EditResult.Ok -> ParentCenterActions.ok("AUDIO_SELECTED")
            PolicyVideoLibrary.EditResult.NotFound ->
                ParentCenterActions.error("AUDIO_NOT_FOUND")
            PolicyVideoLibrary.EditResult.DeleteFailed ->
                ParentCenterActions.error("AUDIO_DELETE_FAILED")
            PolicyVideoLibrary.EditResult.NotReady,
            PolicyVideoLibrary.EditResult.Busy,
            PolicyVideoLibrary.EditResult.RoleInvalid,
            PolicyVideoLibrary.EditResult.PlaylistTooLong,
            PolicyVideoLibrary.EditResult.PlaylistInvalid ->
                ParentCenterActions.error("AUDIO_NOT_FOUND")
            PolicyVideoLibrary.EditResult.SubjectUnavailable ->
                ParentCenterActions.error("AUDIO_SUBJECT_UNAVAILABLE")
        }
    }

    /** The dictation sound draft for the session's explicitly bound child. */
    private fun saveDictationSounds(
        context: Context,
        subject: PolicyMediaSubject,
        body: JSONObject,
    ): Outcome {
        val key = subject.storageKey
            ?: return ParentCenterActions.error("DICTATION_SUBJECT_UNAVAILABLE")
        return TvParentCenterActions.saveDictationSounds(context, key, body)
    }

    /** Deletes one track for this child only; the file stays while any sibling still uses it. */
    private fun deleteAudio(
        context: Context,
        subject: PolicyMediaSubject,
        body: JSONObject,
    ): Outcome {
        val id = body.optString("id", "").trim()
        return when (PolicyVideoLibrary.deleteAudioForSubject(context, subject, id)) {
            PolicyVideoLibrary.EditResult.Ok -> ParentCenterActions.ok("AUDIO_DELETED")
            PolicyVideoLibrary.EditResult.NotFound ->
                ParentCenterActions.error("AUDIO_NOT_FOUND")
            PolicyVideoLibrary.EditResult.DeleteFailed ->
                ParentCenterActions.error("AUDIO_DELETE_FAILED")
            PolicyVideoLibrary.EditResult.NotReady,
            PolicyVideoLibrary.EditResult.Busy,
            PolicyVideoLibrary.EditResult.RoleInvalid,
            PolicyVideoLibrary.EditResult.PlaylistTooLong,
            PolicyVideoLibrary.EditResult.PlaylistInvalid ->
                ParentCenterActions.error("AUDIO_NOT_FOUND")
            PolicyVideoLibrary.EditResult.SubjectUnavailable ->
                ParentCenterActions.error("AUDIO_SUBJECT_UNAVAILABLE")
        }
    }

    /**
     * Maps the session's public subject onto the library's namespace. The storage key is the
     * authority: `cloud:<id>` is the hosted roster, anything else is a local roster id. A key
     * this build cannot parse answers null, and every write then fails explicitly.
     */
    private fun mediaSubjectOf(subject: KidsWallSubject): PolicyMediaSubject? {
        val key = subject.storageKey.trim()
        if (key.isEmpty()) return null
        if (key.startsWith("cloud:")) {
            val memberId = key.removePrefix("cloud:").toLongOrNull() ?: return null
            if (memberId <= 0L) return null
            return PolicyMediaSubject.Cloud(memberId)
        }
        return PolicyMediaSubject.local(key)
    }

    private fun KidsWallAction.audio(): Boolean = when (this) {
        KidsWallAction.REFRESH_AUDIO,
        KidsWallAction.DOWNLOAD_AUDIO,
        KidsWallAction.CANCEL_AUDIO,
        KidsWallAction.SELECT_AUDIO,
        KidsWallAction.DELETE_AUDIO,
        -> true
        else -> false
    }
}
