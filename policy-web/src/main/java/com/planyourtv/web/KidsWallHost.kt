package com.planyourtv.web

import android.content.Context
import org.json.JSONObject
import java.io.InputStream

/**
 * One child-media subject a kids-wallpaper session is bound to.
 *
 * [storageKey] is the same key `PolicyVideoLibrary` uses for its per-member preferences: the
 * local roster id for LOCAL mode, `cloud:<memberId>` for the hosted roster. The two namespaces
 * are deliberately disjoint, so a session can only ever read and write one child's selections.
 * [name] is shown on the page header only; a blank name is fine (the page falls back to its
 * own title) and is never replaced with another member's name.
 */
data class KidsWallSubject(
    val storageKey: String,
    val name: String,
    val cloud: Boolean,
)

/** Write actions of the kids wallpaper page. */
enum class KidsWallAction {
    REFRESH_MEDIA,
    DOWNLOAD_MEDIA,
    CANCEL_MEDIA,
    SAVE_WALLPAPER,
    SAVE_QUIZ,
    DELETE_MEDIA,
    REFRESH_AUDIO,
    DOWNLOAD_AUDIO,
    CANCEL_AUDIO,
    SELECT_AUDIO,
    DELETE_AUDIO,
    SAVE_DICTATION_SOUNDS,
    ;

    companion object {
        /** The page and this enum share the names; an unknown name is an explicit 400. */
        fun fromWire(wire: String): KidsWallAction? =
            entries.firstOrNull { it.name == wire }
    }
}

/**
 * Shell-provided surfaces of the independent kids wallpaper service.
 *
 * [KidsWallAdmin] owns the HTTP surface: the session lifecycle, same-origin and request-shape
 * checks, body limits, Range streaming and the JSON shapes. This interface only supplies the
 * per-subject media library and the writes. Every read and write takes the session's explicit
 * [KidsWallSubject], so the service never depends on whatever subject happens to be active on
 * the TV while a phone page is open.
 *
 * The media files themselves are device-shared (an upload does not belong to one child); only
 * selections are scoped, and deleting a file removes it when the last subject stops using it.
 */
interface KidsWallHost {
    /** Whether this shell has a local media library at all. */
    fun supported(): Boolean

    /**
     * The subject a newly created session should bind to, or null when the active mode has no
     * identity yet (for example a cloud session whose member has not loaded). A null answer is
     * surfaced to the TV as "cannot open the page" instead of opening one for a borrowed
     * namespace.
     */
    fun currentSubject(): KidsWallSubject?

    /**
     * The media library snapshot for one subject. [refreshCatalog] mirrors the parent center's
     * periodic catalogue refresh (throttled by the shell); action responses pass false so a
     * save never blocks on the media host.
     */
    fun snapshot(
        context: Context,
        subject: KidsWallSubject,
        refreshCatalog: Boolean,
        refreshAudioCatalog: Boolean = false,
    ): JSONObject

    fun poster(context: Context, subject: KidsWallSubject, id: String): ByteArray?

    fun playback(context: Context, subject: KidsWallSubject, id: String): LocalMediaPlayback?

    fun audioPlayback(context: Context, subject: KidsWallSubject, id: String): LocalMediaPlayback?

    /**
     * The largest declared media upload accepted before any bytes are read. [Long.MAX_VALUE]
     * means no fixed cap: the shell's receiver still rejects an upload by free space before
     * reading, so an oversized Content-Length is refused without writing to the TV.
     */
    fun mediaMaxRequestBytes(): Long

    fun audioMaxBytes(): Long

    fun receiveMedia(
        context: Context,
        input: InputStream,
        declaredLength: Long,
        name: String,
    ): RawMediaReceive

    fun receiveAudio(
        context: Context,
        input: InputStream,
        declaredLength: Long,
        name: String,
    ): RawMediaReceive

    fun action(
        context: Context,
        subject: KidsWallSubject,
        action: KidsWallAction,
        body: JSONObject,
    ): ParentCenterActions.Outcome

    /**
     * Extra CSP source for catalogue covers and un-downloaded previews, including the leading
     * space (e.g. `" https://media.example.com"`), or "" when the shell has no media host.
     */
    fun mediaImageOrigin(): String
}
