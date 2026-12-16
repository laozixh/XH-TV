package com.acplus.tv.policy.web

import com.planyourtv.quiz.*
import android.content.Context
import com.acplus.tv.BuildConfig
import com.acplus.tv.ProductTraits
import com.acplus.tv.policy.FamilyAvatarStore
import com.acplus.tv.policy.MemberSwitchAuth
import com.acplus.tv.policy.PolicyModeCoordinator
import com.acplus.tv.policy.PolicyProduct
import com.acplus.tv.policy.SourceEntrySettings
import com.acplus.tv.policy.SwitchProtectionSettings
import com.acplus.tv.policy.SystemEntrySettings
import com.acplus.tv.policy.UserConfigPinSettings
import com.acplus.tv.policy.media.PolicyAudioLibrary
import com.acplus.tv.policy.media.PolicyMediaProfile
import com.acplus.tv.policy.media.PolicyVideoLibrary
import com.acplus.tv.policy.media.PolicyVideoValidation
import com.planyourtv.web.QuizAccess
import com.acplus.tv.quiz.CloudQuizPreparer
import com.acplus.tv.quiz.QuizConfigSync
import com.acplus.tv.quiz.QuizIntroVideo
import com.acplus.tv.quiz.QuizSpeechPlayer
import com.acplus.tv.quiz.TencentSoeClient
import kotlinx.coroutines.runBlocking
import com.planyourtv.quiz.QuizSettings
import com.planyourtv.quiz.QuizSpeechSource
import com.planyourtv.quiz.QuizSubjectScope
import com.planyourtv.policy.FamilyMember
import com.planyourtv.policy.ForceLockStartResult
import com.planyourtv.policy.ManualTimerScope
import com.planyourtv.policy.PinResult
import com.planyourtv.policy.PolicyMode
import com.planyourtv.policy.PolicyRuntime
import com.planyourtv.policy.PolicyUiState
import com.planyourtv.policy.SwitchProtection
import com.planyourtv.policy.SwitchResult
import com.planyourtv.policy.WebManualStartResult
import com.planyourtv.policy.WebManualStartStatus
import com.planyourtv.policy.WebUnlockResult
import com.planyourtv.policy.WebUnlockStatus
import com.planyourtv.web.LocalMediaPlayback
import com.planyourtv.web.MemberAvatarReceive
import com.planyourtv.web.ParentCenterActions
import com.planyourtv.web.RawMediaReceive
import com.planyourtv.web.WebAudioAction
import com.planyourtv.web.WebHost
import com.planyourtv.web.WebIntroVideoAction
import com.planyourtv.web.WebMediaAction
import com.planyourtv.web.WebUpdateAction
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream

/**
 * TV shell implementation of the shared web parent-center host.
 *
 * The mode coordinator, the quiz login and the PIN limiter already live in the TV app;
 * this adapter only exposes them to the platform-independent web center. It holds no
 * state of its own, so installing it again (a test, a restart of the embedded server)
 * changes nothing.
 */
class TvWebHost : WebHost {
    private val readAloudScorer by lazy { TencentSoeClient() }

    override fun modeLoaded(): Boolean = PolicyModeCoordinator.state.value.loaded

    override fun mode(): PolicyMode = PolicyModeCoordinator.mode

    override fun cloudEnabled(): Boolean = PolicyProduct.cloudEnabled

    override fun remoteBound(): Boolean = PolicyRuntime.state.value.bound

    override fun quizAdminValid(token: String): Boolean = QuizAccess.adminValid(token)

    override fun quizFingerprint(token: String): String = QuizAccess.fingerprint(token)

    override fun sensitiveActionLockedSeconds(nowMs: Long): Long =
        QuizAccess.sensitiveActionLockedSeconds(nowMs)

    override fun lockSensitiveActionOut(nowMs: Long) = QuizAccess.lockSensitiveActionOut(nowMs)

    override fun onSensitiveActionResult(success: Boolean, nowMs: Long) =
        QuizAccess.onSensitiveActionResult(success, nowMs)

    override fun verifyParentPin(pin: String): PinResult = PolicyModeCoordinator.verifyPin(pin)

    override fun uiState(): PolicyUiState = PolicyModeCoordinator.state.value

    override fun controlStateFingerprint(): String = PolicyModeCoordinator.controlStateFingerprint()

    override fun quizRoundActive(): Boolean = PolicyModeCoordinator.quizRoundActive()

    override fun forceLockActive(): Boolean = PolicyModeCoordinator.forceLockActive()

    override fun webUnlockStatus(): WebUnlockStatus = PolicyModeCoordinator.webUnlockStatus()

    override fun unlockFromWeb(pin: String): WebUnlockResult =
        PolicyModeCoordinator.unlockFromWeb(pin)

    override fun webManualStartStatus(): WebManualStartStatus =
        PolicyModeCoordinator.webManualStartStatus()

    override fun startManualFromWeb(
        pin: String,
        minutes: Int,
        requirePin: Boolean,
    ): WebManualStartResult = PolicyModeCoordinator.startManualFromWeb(pin, minutes, requirePin)

    override fun manualTimerScope(): ManualTimerScope? = PolicyModeCoordinator.manualTimerScope()

    override fun takeOverFromWeb(): Boolean = PolicyModeCoordinator.takeOverFromWeb()

    override fun enterChildModeFromWeb(): Boolean = PolicyModeCoordinator.enterChildModeFromWeb()

    override fun stopTimerFromWeb(): Boolean = PolicyModeCoordinator.stopTimerFromWeb()

    override fun beginForceLockFromWeb(minutes: Int): ForceLockStartResult =
        PolicyModeCoordinator.beginForceLockFromWeb(minutes)

    override fun cancelForceLockFromWeb(): Boolean = PolicyModeCoordinator.cancelForceLockFromWeb()

    override fun userConfigPinRequired(): Boolean = UserConfigPinSettings.isRequired()

    // ------------------------------------------------- quiz page surfaces

    override fun parentCenterEnabled(): Boolean = ParentWebCenter.ENABLED

    override fun quizConfigCloudManaged(): Boolean = QuizConfigSync.isCloudManaged()

    override fun refreshQuizConfigFromCloud(force: Boolean) =
        QuizConfigSync.refreshFromCloudAsync(force)

    override fun afterQuizConfigLocalEdit() = QuizConfigSync.afterLocalEdit()

    override fun afterQuizConfigLocalScopeChange() = QuizConfigSync.afterLocalScopeChange()

    override fun retryQuizConfigSync() = QuizConfigSync.retryNow()

    override fun useRemoteQuizConfigAfterConflict() =
        QuizConfigSync.useRemoteAfterConflictAsync()

    override fun discardCloudQuizState() = CloudQuizPreparer.discardCloudState()

    override fun quizDeepSeekTtsAvailable(): Boolean =
        QuizSpeechPlayer.deepSeekTtsAvailable()

    override fun previewQuizSpeech(
        context: Context,
        source: QuizSpeechSource,
        voiceId: String,
    ) = QuizSpeechPlayer.preview(context, source, voiceId)

    override fun readAloudScorerAvailable(): Boolean = ProductTraits.isPhone

    override fun scoreReadAloudSample(
        request: ReadAloudScoreRequest,
        credentials: ReadAloudScoringStore.Credentials?,
    ): ReadAloudScoreResult =
        // The key settings page may test a key before saving it, so an explicit
        // credential set overrides the stored one for that one request. The
        // handler runs on a NanoHTTPD worker thread, so the suspend scorer is
        // drained there rather than on the main thread.
        runBlocking {
            val scorer = credentials?.let { TencentSoeClient { it } } ?: readAloudScorer
            scorer.score(request)
        }

    override fun appRecordNumber(): String = BuildConfig.APP_RECORD_NUMBER

    override fun parentProofRemainingMs(): Long = PolicyModeCoordinator.parentProofRemainingMs()

    override fun isDefaultPin(): Boolean = PolicyModeCoordinator.isDefaultPin()

    override fun needsLocalPinSetup(): Boolean = PolicyModeCoordinator.needsLocalPinSetup()

    override fun completeLocalSetup(pin: String): String? =
        PolicyModeCoordinator.completeLocalSetup(pin)

    override fun sharedParentPin(): String? = PolicyModeCoordinator.sharedParentPin()

    override fun changePin(oldPin: String, newPin: String): Boolean =
        PolicyModeCoordinator.changePin(oldPin, newPin)

    override suspend fun requestModeSwitch(
        target: PolicyMode,
        pin: String,
        invalidateWeb: Boolean,
    ): SwitchResult = PolicyModeCoordinator.requestModeSwitch(target, pin, invalidateWeb)

    override fun onParentPinReset() {
        QuizAccess.onPinReset()
    }

    override fun invalidateQuizWebSession(reason: String) {
        QuizAccess.invalidateWebSession(reason)
    }

    override fun sourceEntriesVisible(): Boolean = SourceEntrySettings.isVisible()

    override fun setSourceEntriesVisible(visible: Boolean): Boolean =
        SourceEntrySettings.setVisible(visible)

    override fun systemEntriesVisible(): Boolean = SystemEntrySettings.isVisible()

    override fun setSystemEntriesVisible(visible: Boolean): Boolean =
        SystemEntrySettings.setVisible(visible)

    override fun quizEntryVisible(): Boolean = QuizSettings.isLockEntryVisible()

    override suspend fun setQuizEntryVisible(visible: Boolean) =
        QuizSettings.setLockEntryVisible(visible)

    override fun switchProtection(): SwitchProtection = SwitchProtectionSettings.current()

    override fun switchProtectionMigrated(): Boolean = SwitchProtectionSettings.isMigrated()

    override fun setSwitchProtection(policy: SwitchProtection): Boolean =
        SwitchProtectionSettings.setPolicy(policy)

    override fun memberSwitchLegacyFallbackActive(): Boolean =
        MemberSwitchAuth.legacyFallbackActive()

    override fun setUserConfigPinRequired(required: Boolean): Boolean =
        UserConfigPinSettings.setRequired(required)

    override fun defaultAvatarPreset(): String = FamilyAvatarStore.DEFAULT_PRESET

    override fun resolveAvatarPreset(preset: String): Boolean =
        FamilyAvatarStore.resolvePreset(preset) != null

    override fun deleteAllMemberAvatars(context: Context, familyId: String, userId: String) {
        FamilyAvatarStore.deleteAllForMember(context, familyId, userId)
    }

    override fun deleteMemberAvatar(context: Context, member: FamilyMember) {
        FamilyAvatarStore.deleteForMember(context, member)
    }

    override fun provisionMemberDocument(userId: String) {
        QuizSubjectScope.provisionLocalDocument(userId, null)
    }

    override fun centerExtras(context: Context): JSONObject =
        TvParentCenterActions.snapshotExtras(context)

    // ------------------------------------------------- TV media / update surfaces

    override fun mediaSupported(): Boolean = true

    // Both shells update themselves through the same Updates engine; the phone follows the TV
    // release and downloads planyourtv-phone.apk from the same site/GitHub assets.
    override fun updatesSupported(): Boolean = true

    override fun deviceKind(): String = if (ProductTraits.isPhone) "phone" else "tv"

    override fun deviceStatusJson(context: Context): JSONObject =
        ParentDeviceStatus.snapshot(context)

    override fun introVideoJson(context: Context): JSONObject = QuizIntroVideo.snapshot(context)

    override fun introVideoMaxRequestBytes(): Long = PolicyVideoValidation.MAX_REQUEST_BYTES

    override fun receiveIntroVideo(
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

    override fun introVideoAction(
        context: Context,
        action: WebIntroVideoAction,
        body: JSONObject,
    ): ParentCenterActions.Outcome = when (action) {
        WebIntroVideoAction.SELECT -> TvParentCenterActions.selectIntroVideo(context, body)
        WebIntroVideoAction.DELETE -> TvParentCenterActions.deleteIntroVideo(context, body)
    }

    override fun mediaJson(context: Context): JSONObject = PolicyVideoLibrary.snapshot(context)

    override fun mediaPoster(context: Context, id: String): ByteArray? =
        PolicyVideoLibrary.poster(context, id)

    override fun mediaPlayback(context: Context, id: String): LocalMediaPlayback? =
        PolicyVideoLibrary.playbackFile(context, id)?.let { LocalMediaPlayback(it.file, it.mime) }

    override fun mediaAction(
        context: Context,
        action: WebMediaAction,
        body: JSONObject,
    ): ParentCenterActions.Outcome = when (action) {
        WebMediaAction.REFRESH -> TvParentCenterActions.refreshMedia(context)
        WebMediaAction.DOWNLOAD -> TvParentCenterActions.downloadMedia(context, body)
        WebMediaAction.CANCEL -> TvParentCenterActions.cancelMediaDownload(body)
        WebMediaAction.SELECT -> TvParentCenterActions.selectMedia(context, body)
        WebMediaAction.PLAYLIST -> TvParentCenterActions.saveMediaPlaylist(context, body)
        WebMediaAction.WALLPAPER -> TvParentCenterActions.saveMediaWallpaper(context, body)
        WebMediaAction.QUIZ -> TvParentCenterActions.saveQuizIntro(context, body)
        WebMediaAction.DELETE -> TvParentCenterActions.deleteMedia(context, body)
        WebMediaAction.SOUND -> TvParentCenterActions.setMediaSound(context, body)
        WebMediaAction.DICTATION ->
            TvParentCenterActions.saveDictationSounds(context, memberId = null, body = body)
    }

    override fun audioPlayback(context: Context, id: String): LocalMediaPlayback? =
        PolicyAudioLibrary.playbackFile(context, id)?.let { LocalMediaPlayback(it.file, it.mime) }

    override fun audioMaxBytes(): Long = PolicyAudioLibrary.MAX_AUDIO_BYTES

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

    override fun audioAction(
        context: Context,
        action: WebAudioAction,
        body: JSONObject,
    ): ParentCenterActions.Outcome = when (action) {
        WebAudioAction.REFRESH -> TvParentCenterActions.refreshAudio(context)
        WebAudioAction.DOWNLOAD -> TvParentCenterActions.downloadAudio(context, body)
        WebAudioAction.CANCEL -> TvParentCenterActions.cancelAudioDownload(body)
        WebAudioAction.SELECT -> TvParentCenterActions.selectAudio(context, body)
        WebAudioAction.DELETE -> TvParentCenterActions.deleteAudio(context, body)
    }

    override fun appsJson(context: Context): JSONArray = TvParentCenterActions.appsJson(context)

    override fun appIcon(context: Context, packageName: String): ByteArray? =
        TvParentCenterActions.icon(context, packageName)

    override fun readMemberAvatar(context: Context, member: FamilyMember): ByteArray? =
        FamilyAvatarStore.read(context, member)

    override fun memberAvatarMaxUploadBytes(): Long = FamilyAvatarStore.MAX_UPLOAD_BYTES

    override fun receiveMemberAvatar(
        context: Context,
        member: FamilyMember,
        input: InputStream,
        declaredLength: Long,
    ): MemberAvatarReceive =
        when (
            val result = FamilyAvatarStore.receive(
                context = context,
                familyId = member.familyId,
                userId = member.userId,
                input = input,
                declaredLength = declaredLength,
            )
        ) {
            is FamilyAvatarStore.ReceiveResult.Ok -> MemberAvatarReceive.Ok
            is FamilyAvatarStore.ReceiveResult.Rejected -> MemberAvatarReceive.Rejected(result.code)
        }

    override fun presetAvatar(context: Context, preset: String?): ByteArray? =
        FamilyAvatarStore.presetBytes(context, preset)

    override fun updateAction(
        context: Context,
        action: WebUpdateAction,
        body: JSONObject,
    ): ParentCenterActions.Outcome = when (action) {
        WebUpdateAction.AUTO_UPDATE -> TvParentCenterActions.setAutoUpdate(body)
        WebUpdateAction.CHECK -> TvParentCenterActions.requestUpdateCheck()
        WebUpdateAction.INSTALL -> TvParentCenterActions.installUpdate()
    }

    override fun mediaImageOrigin(): String {
        // Same host as the profile's catalogue (portrait on phone, TV catalogue on TV); an
        // unconfigured TV catalogue yields an empty origin, exactly as before.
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
}
