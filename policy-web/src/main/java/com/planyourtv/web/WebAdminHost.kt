package com.planyourtv.web

import android.content.Context
import com.planyourtv.policy.FamilyMember
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream

/** A complete local media file the parent page may stream with Range requests. */
data class LocalMediaPlayback(val file: File, val mime: String)

/** Result of streaming one raw body into a shell-owned local media library. */
sealed class RawMediaReceive {
    /** [kindWire] is the catalogue kind when the library has one (intro films); null otherwise. */
    data class Ok(val id: String, val kindWire: String? = null) : RawMediaReceive()

    data class Rejected(val code: String) : RawMediaReceive()
}

/** Result of streaming one raw body into the shell's member-avatar store. */
sealed class MemberAvatarReceive {
    object Ok : MemberAvatarReceive()

    data class Rejected(val code: String) : MemberAvatarReceive()
}

/** Write actions of the TV media page; the shell owns their execution. */
enum class WebMediaAction {
    REFRESH,
    DOWNLOAD,
    CANCEL,
    SELECT,
    PLAYLIST,
    WALLPAPER,
    QUIZ,
    DELETE,
    SOUND,
    DICTATION,
}

/** Write actions of the wallpaper background-music page. */
enum class WebAudioAction {
    REFRESH,
    DOWNLOAD,
    CANCEL,
    SELECT,
    DELETE,
}

/** Write actions of the quiz-intro film page. */
enum class WebIntroVideoAction {
    SELECT,
    DELETE,
}

/** Write actions of the app-update row in "More". */
enum class WebUpdateAction {
    AUTO_UPDATE,
    CHECK,
    INSTALL,
}

/**
 * Shell-provided surfaces of the web parent center that are not portable policy logic.
 *
 * The shared HTTP layer in [ParentWebAdmin] owns routing, authorization, same-origin checks,
 * body limits, status codes and JSON shapes. This interface only supplies the platform data
 * and the writes: a local media library, the package list, the avatar store and the app-update
 * pipeline. A shell without a surface reports `mediaSupported()` / `updatesSupported()` false,
 * and those routes answer 404 exactly as an absent feature did before the extraction.
 */
interface WebAdminHost {
    /** Whether the shell has a local video/audio library behind `/api/parent/media*`. */
    fun mediaSupported(): Boolean

    /** Whether the shell has an app-update pipeline behind `/api/parent/update*`. */
    fun updatesSupported(): Boolean

    /** Read-only device diagnostics, or null when this shell has no such card. */
    fun deviceStatusJson(context: Context): JSONObject?

    fun introVideoJson(context: Context): JSONObject

    fun introVideoMaxRequestBytes(): Long

    fun receiveIntroVideo(
        context: Context,
        input: InputStream,
        declaredLength: Long,
        name: String,
    ): RawMediaReceive

    fun introVideoAction(
        context: Context,
        action: WebIntroVideoAction,
        body: JSONObject,
    ): ParentCenterActions.Outcome

    fun mediaJson(context: Context): JSONObject

    fun mediaPoster(context: Context, id: String): ByteArray?

    fun mediaPlayback(context: Context, id: String): LocalMediaPlayback?

    fun mediaAction(
        context: Context,
        action: WebMediaAction,
        body: JSONObject,
    ): ParentCenterActions.Outcome

    fun audioPlayback(context: Context, id: String): LocalMediaPlayback?

    fun audioMaxBytes(): Long

    fun receiveAudio(
        context: Context,
        input: InputStream,
        declaredLength: Long,
        name: String,
    ): RawMediaReceive

    fun audioAction(
        context: Context,
        action: WebAudioAction,
        body: JSONObject,
    ): ParentCenterActions.Outcome

    /** Installed apps for the rules page, or null when the shell cannot enumerate apps. */
    fun appsJson(context: Context): JSONArray?

    fun appIcon(context: Context, packageName: String): ByteArray?

    fun readMemberAvatar(context: Context, member: FamilyMember): ByteArray?

    fun memberAvatarMaxUploadBytes(): Long

    fun receiveMemberAvatar(
        context: Context,
        member: FamilyMember,
        input: InputStream,
        declaredLength: Long,
    ): MemberAvatarReceive

    fun presetAvatar(context: Context, preset: String?): ByteArray?

    fun updateAction(
        context: Context,
        action: WebUpdateAction,
        body: JSONObject,
    ): ParentCenterActions.Outcome

    /**
     * Extra CSP source for catalogue covers and un-downloaded previews, including the leading
     * space (e.g. `" https://media.example.com"`), or "" when the shell has no media host.
     */
    fun mediaImageOrigin(): String
}
