package com.acplus.tv.policy.web

import android.content.Context
import com.acplus.tv.guard.HomeGuardService
import com.acplus.tv.policy.media.DictationSaveResult
import com.acplus.tv.policy.media.OfficialAudioCatalog
import com.acplus.tv.policy.media.OfficialAudioDownloader
import com.acplus.tv.policy.media.OfficialMediaCatalog
import com.acplus.tv.policy.media.OfficialMediaDownloader
import com.acplus.tv.policy.media.PolicyVideoLibrary
import com.acplus.tv.policy.media.PolicyVideoRole
import com.acplus.tv.quiz.QuizIntroVideo
import com.acplus.tv.update.Updates
import com.planyourtv.runtime.PolicyInstalledApps
import com.planyourtv.web.ParentCenterActions
import com.planyourtv.web.ParentCenterActions.Outcome
import org.json.JSONArray
import org.json.JSONObject

/**
 * TV-only surfaces of the web parent center.
 *
 * Films, wallpaper/audio downloads, the app list and the software update belong to the TV
 * shell; the shared [ParentCenterActions] keeps the platform-independent projection and
 * writes. The HTTP layer authorizes every call before it reaches this object.
 */
object TvParentCenterActions {
    private var appContext: Context? = null

    fun install(context: Context) {
        appContext = context.applicationContext
    }

    fun stop() {
        appContext = null
    }

    /** The TV-only fields of the snapshot. */
    fun snapshotExtras(context: Context): JSONObject = JSONObject()
        .put("autoUpdate", Updates.auto)
        .put("update", updateJson(context))
        .put("introVideo", QuizIntroVideo.snapshot(context))
        // The main page only needs the current roles. Opening "Videos & wallpapers"
        // triggers GET /api/parent/media, which is the one place that refreshes the
        // catalogue, so merely opening the parent center never contacts the media host.
        .put("media", PolicyVideoLibrary.snapshot(context, autoRefreshCatalog = false))

    /**
     * The TV's software update, as the web "More" page shows it. The update code owns the flow;
     * this projection only tells the page what state to render and which manual fallback exists.
     */
    private fun updateJson(context: Context): JSONObject {
        val app = context.applicationContext
        val install = Updates.install
        val state = when (install) {
            Updates.Install.Idle -> "idle"
            is Updates.Install.Downloading -> "downloading"
            Updates.Install.Waiting -> "waiting"
            Updates.Install.Opened -> "opened"
            Updates.Install.NeedsPermission -> "needsPermission"
            Updates.Install.NeedsStoragePermission -> "needsStoragePermission"
            is Updates.Install.Failed -> "failed"
        }
        val failure = (install as? Updates.Install.Failed)?.reason?.let {
            when (it) {
                Updates.Failure.Download -> "download"
                Updates.Failure.Blocked -> "blocked"
                Updates.Failure.NotOfficial -> "notOfficial"
                Updates.Failure.NotNewer -> "notNewer"
            }
        }
        val notes = JSONArray()
        Updates.notes.take(5).forEach { release ->
            val changes = JSONArray()
            release.changes.take(8).forEach(changes::put)
            notes.put(JSONObject().put("version", release.version).put("changes", changes))
        }
        return JSONObject()
            .put("current", Updates.current)
            .put("available", Updates.available ?: JSONObject.NULL)
            .put("checking", Updates.checking)
            .put("checkFailed", Updates.checkFailed)
            .put("lastCheckedAt", Updates.lastCheckedAt())
            .put("installState", state)
            .put("installFraction", (install as? Updates.Install.Downloading)?.fraction ?: 0.0)
            .put("installFailure", failure ?: JSONObject.NULL)
            .put("auto", Updates.auto)
            .put("autoReady", Updates.autoReady ?: JSONObject.NULL)
            .put("autoBusy", Updates.autoBusy)
            .put("autoFailure", Updates.autoFailure ?: JSONObject.NULL)
            .put("autoSupported", Updates.silentInstallSupported(app))
            .put("installPermissionMissing", Updates.installPermissionMissing(app))
            .put("manualSupported", Updates.canInstall(app))
            .put("notes", notes)
    }

    // ----------------------------------------------------------------- intro videos

    /**
     * Chooses a film from the local intro library. An empty id restores the built-in film.
     * These writes intentionally do not check the cloud read-only state: the films never
     * leave this TV, and the HTTP layer already requires the single parent-center editor lease.
     */
    fun selectIntroVideo(context: Context, body: JSONObject): Outcome {
        val id = body.optString("id", "").trim()
        if (id.isEmpty()) {
            QuizIntroVideo.clearActive(context)
            return ParentCenterActions.ok("INTRO_VIDEO_RESTORED")
        }
        if (!QuizIntroVideo.select(context, id)) {
            return ParentCenterActions.error("INTRO_VIDEO_NOT_FOUND")
        }
        return ParentCenterActions.ok("INTRO_VIDEO_SELECTED")
    }

    fun deleteIntroVideo(context: Context, body: JSONObject): Outcome {
        val id = body.optString("id", "").trim()
        if (!QuizIntroVideo.delete(context, id)) {
            return ParentCenterActions.error("INTRO_VIDEO_NOT_FOUND")
        }
        return ParentCenterActions.ok("INTRO_VIDEO_DELETED")
    }

    // ----------------------------------------------------------------- cloud media
    //
    // The catalogue is read-only and a film is fetched only when the parent asks for this one
    // id. These writes are device-local like the intro upload: a bound TV still lets the holder
    // of the editor lease choose its own wallpaper, and the lease is checked by the HTTP layer.

    fun refreshMedia(context: Context): Outcome {
        if (!OfficialMediaCatalog.isConfigured()) {
            return ParentCenterActions.error("CATALOG_UNAVAILABLE")
        }
        OfficialMediaCatalog.requestRefresh(context.applicationContext, force = true)
        return ParentCenterActions.ok("MEDIA_REFRESHING")
    }

    fun downloadMedia(context: Context, body: JSONObject): Outcome {
        val id = body.optString("id", "").trim()
        if (id.isEmpty()) return ParentCenterActions.error("MEDIA_NOT_FOUND")
        val roles = PolicyVideoRole.fromOptionalRequest(body.optString("role", ""))
            ?: return ParentCenterActions.error("MEDIA_ROLE_INVALID")
        return when (OfficialMediaDownloader.start(context.applicationContext, id, roles)) {
            is OfficialMediaDownloader.StartResult.Started ->
                ParentCenterActions.ok("MEDIA_DOWNLOAD_STARTED")
            is OfficialMediaDownloader.StartResult.AlreadyReady ->
                ParentCenterActions.ok("MEDIA_ALREADY_READY")
            is OfficialMediaDownloader.StartResult.Running ->
                ParentCenterActions.ok("MEDIA_DOWNLOADING")
            OfficialMediaDownloader.StartResult.Busy -> ParentCenterActions.error("MEDIA_BUSY")
            OfficialMediaDownloader.StartResult.NotFound ->
                ParentCenterActions.error("MEDIA_NOT_FOUND")
            OfficialMediaDownloader.StartResult.RoleInvalid ->
                ParentCenterActions.error("MEDIA_ROLE_INVALID")
            OfficialMediaDownloader.StartResult.NoSpace ->
                ParentCenterActions.error("MEDIA_NO_SPACE")
        }
    }

    fun cancelMediaDownload(body: JSONObject): Outcome {
        val id = body.optString("id", "").trim()
        if (id.isEmpty() || !OfficialMediaDownloader.cancel(id)) {
            return ParentCenterActions.error("MEDIA_NOT_FOUND")
        }
        return ParentCenterActions.ok("MEDIA_CANCELLED")
    }

    fun selectMedia(context: Context, body: JSONObject): Outcome {
        val roles = PolicyVideoRole.fromRequest(body.optString("role", ""))
            ?: return ParentCenterActions.error("MEDIA_ROLE_INVALID")
        val id = body.optString("id", "").trim()
        return when (PolicyVideoLibrary.select(context.applicationContext, roles, id)) {
            PolicyVideoLibrary.EditResult.Ok -> ParentCenterActions.ok("MEDIA_SELECTED")
            PolicyVideoLibrary.EditResult.NotFound ->
                ParentCenterActions.error("MEDIA_NOT_FOUND")
            PolicyVideoLibrary.EditResult.NotReady ->
                ParentCenterActions.error("MEDIA_NOT_READY")
            PolicyVideoLibrary.EditResult.Busy -> ParentCenterActions.error("MEDIA_BUSY")
            PolicyVideoLibrary.EditResult.RoleInvalid ->
                ParentCenterActions.error("MEDIA_ROLE_INVALID")
            PolicyVideoLibrary.EditResult.PlaylistTooLong,
            PolicyVideoLibrary.EditResult.PlaylistInvalid ->
                ParentCenterActions.error("MEDIA_ROLE_INVALID")
            PolicyVideoLibrary.EditResult.DeleteFailed ->
                ParentCenterActions.error("MEDIA_DOWNLOAD_FAILED")
            PolicyVideoLibrary.EditResult.SubjectUnavailable ->
                ParentCenterActions.error("MEDIA_SUBJECT_UNAVAILABLE")
        }
    }

    /**
     * Replaces the lock wallpaper rotation. The page sends the ids in the order the child should
     * see them; an empty array clears the rotation. The TV re-checks every id and the interval.
     */
    fun saveMediaPlaylist(context: Context, body: JSONObject): Outcome {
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
        return when (
            PolicyVideoLibrary.saveLockPlaylist(context.applicationContext, ids, intervalMs)
        ) {
            PolicyVideoLibrary.EditResult.Ok ->
                ParentCenterActions.ok("MEDIA_PLAYLIST_SAVED")
            PolicyVideoLibrary.EditResult.NotFound ->
                ParentCenterActions.error("MEDIA_NOT_FOUND")
            PolicyVideoLibrary.EditResult.PlaylistTooLong ->
                ParentCenterActions.error("MEDIA_PLAYLIST_TOO_LONG")
            PolicyVideoLibrary.EditResult.PlaylistInvalid ->
                ParentCenterActions.error("MEDIA_PLAYLIST_INVALID")
            PolicyVideoLibrary.EditResult.RoleInvalid ->
                ParentCenterActions.error("MEDIA_ROLE_INVALID")
            PolicyVideoLibrary.EditResult.DeleteFailed ->
                ParentCenterActions.error("MEDIA_DOWNLOAD_FAILED")
            PolicyVideoLibrary.EditResult.NotReady ->
                ParentCenterActions.error("MEDIA_NOT_READY")
            PolicyVideoLibrary.EditResult.Busy -> ParentCenterActions.error("MEDIA_BUSY")
            PolicyVideoLibrary.EditResult.SubjectUnavailable ->
                ParentCenterActions.error("MEDIA_SUBJECT_UNAVAILABLE")
        }
    }

    /**
     * The wallpaper page saves its whole draft in one request: ordered rotation, image hold,
     * master sound switch and background music. The TV validates every id and the audio switch
     * together before writing, so the child never observes a half-applied configuration.
     */
    fun saveMediaWallpaper(context: Context, body: JSONObject): Outcome {
        val array = body.optJSONArray("ids")
            ?: return ParentCenterActions.error("MEDIA_PLAYLIST_INVALID")
        if (array.length() > PolicyVideoLibrary.WALLPAPER_MAX_ITEMS) {
            return ParentCenterActions.error("MEDIA_PLAYLIST_TOO_LONG")
        }
        val ids = ArrayList<String>(array.length())
        for (index in 0 until array.length()) {
            ids += bodyArrayString(array, index)
        }
        val intervalMs = body.optLong(
            "intervalMs",
            PolicyVideoLibrary.WALLPAPER_DEFAULT_INTERVAL_MS,
        )
        val sound = body.optBoolean("sound", false)
        val audioId = body.optString("audioId", "").trim()
        return when (
            PolicyVideoLibrary.saveLockConfig(
                context.applicationContext,
                ids,
                intervalMs,
                sound,
                audioId,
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

    /**
     * Saves the quiz-intro visual and its optional custom audio together. A local picture is a
     * valid visual; the hosted cloud path is unchanged and remains video-only.
     */
    fun saveQuizIntro(context: Context, body: JSONObject): Outcome {
        val id = body.optString("id", "").trim()
        val audioEnabled = body.optBoolean("audioEnabled", false)
        val audioId = body.optString("audioId", "").trim()
        return when (
            PolicyVideoLibrary.saveQuizIntro(
                context.applicationContext,
                id,
                audioEnabled,
                audioId,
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

    private fun bodyArrayString(array: JSONArray, index: Int): String =
        array.optString(index, "").trim()

    /**
     * The dictation page's whole draft: switch, key sound, optional music and volume.
     * [memberId] is the kids-wallpaper session's explicitly bound child; null means the parent
     * center's active child. Every field is type-checked here so the library can only fail on
     * business rules (unknown/not-downloaded track, out-of-range volume).
     */
    fun saveDictationSounds(
        context: Context,
        memberId: String?,
        body: JSONObject,
    ): Outcome {
        val enabled = body.opt("enabled") as? Boolean
            ?: return ParentCenterActions.error("DICTATION_ENABLED_INVALID")
        val sfxId = (body.opt("sfxId") as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return ParentCenterActions.error("DICTATION_SFX_INVALID")
        val musicId = (body.opt("musicId") as? String)?.trim()
            ?: return ParentCenterActions.error("DICTATION_MUSIC_INVALID")
        val volumeNumber = body.opt("volume") as? Number
            ?: return ParentCenterActions.error("DICTATION_VOLUME_INVALID")
        val volume = volumeNumber.toInt()
        if (volumeNumber.toDouble() != volume.toDouble() ||
            volume !in PolicyVideoLibrary.DICTATION_MIN_VOLUME..
                PolicyVideoLibrary.DICTATION_MAX_VOLUME
        ) {
            return ParentCenterActions.error("DICTATION_VOLUME_INVALID")
        }
        val result = if (memberId == null) {
            PolicyVideoLibrary.saveDictationSound(
                context.applicationContext,
                enabled,
                sfxId,
                musicId,
                volume,
            )
        } else {
            PolicyVideoLibrary.saveDictationSoundFor(
                context.applicationContext,
                memberId,
                enabled,
                sfxId,
                musicId,
                volume,
            )
        }
        return when (result) {
            DictationSaveResult.Ok ->
                ParentCenterActions.ok("DICTATION_SAVED")
            DictationSaveResult.SfxInvalid ->
                ParentCenterActions.error("DICTATION_SFX_INVALID")
            DictationSaveResult.MusicInvalid ->
                ParentCenterActions.error("DICTATION_MUSIC_INVALID")
            DictationSaveResult.VolumeInvalid ->
                ParentCenterActions.error("DICTATION_VOLUME_INVALID")
            DictationSaveResult.SubjectUnavailable ->
                ParentCenterActions.error("DICTATION_SUBJECT_UNAVAILABLE")
            DictationSaveResult.WriteFailed ->
                ParentCenterActions.error("DICTATION_SAVE_FAILED")
        }
    }

    fun deleteMedia(context: Context, body: JSONObject): Outcome {
        val id = body.optString("id", "").trim()
        if (id.isEmpty()) return ParentCenterActions.error("MEDIA_NOT_FOUND")
        return when (PolicyVideoLibrary.delete(context.applicationContext, id)) {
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

    /**
     * The child wallpaper sound switch. It only changes the child lock/Home player; parent mode
     * never reads this preference. Turning it on requires a selected video with a decodable
     * audio track, while turning it off is always allowed.
     */
    fun setMediaSound(context: Context, body: JSONObject): Outcome {
        val enabled = body.optBoolean("enabled", false)
        if (!PolicyVideoLibrary.setLockSound(context.applicationContext, enabled)) {
            return ParentCenterActions.error("MEDIA_SOUND_UNAVAILABLE")
        }
        return ParentCenterActions.ok("MEDIA_SOUND_SAVED")
    }

    fun refreshAudio(context: Context): Outcome {
        if (!OfficialAudioCatalog.isConfigured()) {
            return ParentCenterActions.error("AUDIO_CATALOG_UNAVAILABLE")
        }
        OfficialAudioCatalog.requestRefresh(context.applicationContext, force = true)
        return ParentCenterActions.ok("AUDIO_REFRESHING")
    }

    fun downloadAudio(context: Context, body: JSONObject): Outcome {
        val id = body.optString("id", "").trim()
        if (id.isEmpty()) return ParentCenterActions.error("AUDIO_NOT_FOUND")
        return when (OfficialAudioDownloader.start(context.applicationContext, id)) {
            is OfficialAudioDownloader.StartResult.Started ->
                ParentCenterActions.ok("AUDIO_DOWNLOAD_STARTED")
            is OfficialAudioDownloader.StartResult.AlreadyReady ->
                ParentCenterActions.ok("AUDIO_ALREADY_READY")
            is OfficialAudioDownloader.StartResult.Running ->
                ParentCenterActions.ok("AUDIO_DOWNLOADING")
            OfficialAudioDownloader.StartResult.Busy -> ParentCenterActions.error("AUDIO_BUSY")
            OfficialAudioDownloader.StartResult.NotFound ->
                ParentCenterActions.error("AUDIO_NOT_FOUND")
            OfficialAudioDownloader.StartResult.NoSpace ->
                ParentCenterActions.error("AUDIO_NO_SPACE")
        }
    }

    fun cancelAudioDownload(body: JSONObject): Outcome {
        val id = body.optString("id", "").trim()
        if (id.isEmpty() || !OfficialAudioDownloader.cancel(id)) {
            return ParentCenterActions.error("AUDIO_NOT_FOUND")
        }
        return ParentCenterActions.ok("AUDIO_CANCELLED")
    }

    /**
     * The child wallpaper's background music. Unlike the embedded video sound switch this is
     * its own track, stored per member and played under every rotation item; an empty id
     * removes it. A cloud id resolves only after its verified download exists. The HTTP layer
     * has already checked the editor lease.
     */
    fun selectAudio(context: Context, body: JSONObject): Outcome {
        val id = body.optString("id", "").trim()
        return when (PolicyVideoLibrary.selectLockAudio(context.applicationContext, id)) {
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

    /**
     * Deletes one uploaded track or downloaded official copy and clears every member's selection
     * that used it. An official cloud entry itself is read-only and remains in the catalogue.
     */
    fun deleteAudio(context: Context, body: JSONObject): Outcome {
        val id = body.optString("id", "").trim()
        return when (PolicyVideoLibrary.deleteLockAudio(context.applicationContext, id)) {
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

    // -------------------------------------------------------------------- update

    fun setAutoUpdate(body: JSONObject): Outcome {
        val context = appContext ?: return ParentCenterActions.error("NOT_READY")
        val enabled = body.optBoolean("enabled", false)
        Updates.setAuto(context, enabled)
        return ParentCenterActions.ok("AUTO_UPDATE_SAVED")
    }

    /** A deliberate "check now" from the "More" page. */
    fun requestUpdateCheck(): Outcome {
        if (appContext == null) return ParentCenterActions.error("NOT_READY")
        if (!Updates.requestCheck()) return ParentCenterActions.error("UPDATE_BUSY")
        return ParentCenterActions.ok("UPDATE_CHECKING")
    }

    /**
     * The manual fallback after a failed or unavailable silent update. The download and the
     * installer continue on the TV; the phone page polls the snapshot for progress.
     */
    fun installUpdate(): Outcome {
        val context = appContext ?: return ParentCenterActions.error("NOT_READY")
        if (!Updates.canInstall(context)) {
            return ParentCenterActions.error("UPDATE_UNSUPPORTED")
        }
        if (Updates.available == null) return ParentCenterActions.error("UPDATE_NONE")
        if (!Updates.requestInstall(context)) return ParentCenterActions.error("UPDATE_BUSY")
        return ParentCenterActions.ok("UPDATE_STARTED")
    }

    // -------------------------------------------------------------------- apps

    fun appsJson(context: Context): JSONArray {
        val array = JSONArray()
        PolicyInstalledApps.scan(context, HomeGuardService.stockHomes()?.keys.orEmpty())
            .take(300)
            .forEach { app ->
                array.put(
                    JSONObject()
                        .put("packageName", app.packageName)
                        .put("label", app.label),
                )
            }
        return array
    }

    fun icon(context: Context, packageName: String): ByteArray? {
        if (packageName.length !in 1..255) return null
        return PolicyInstalledApps.iconBytes(context, packageName, 96, 64 * 1024)
    }
}
