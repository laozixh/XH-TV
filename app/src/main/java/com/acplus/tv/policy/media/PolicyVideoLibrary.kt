package com.acplus.tv.policy.media

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import com.acplus.tv.quiz.QuizIntroVideo
import com.acplus.tv.quiz.QuizIntroVideoEntry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import com.planyourtv.policy.PolicyFlowTrace
import com.planyourtv.runtime.FamilyHub

/** A playable file or a still picture, plus the cover the child surfaces show before a video frame. */
data class PolicyVideoSource(
    val uri: Uri,
    val official: Boolean,
    val poster: File?,
    val kind: PolicyMediaKind = PolicyMediaKind.VIDEO,
    /** Whether this film has an audio track the TV can decode; the sound switch checks it. */
    val hasAudio: Boolean = false,
    /**
     * The item's own duration. A carousel image stays for the configured interval; a video
     * plays to its end and the rotation only uses this as an upper bound when the decoder
     * never reports one.
     */
    val durationMs: Long = 0L,
)

/** One playable wallpaper in the active child's rotation, kept with the id the page edits. */
data class PolicyWallpaperItem(val id: String, val source: PolicyVideoSource)

/** The child wallpaper rotation. One item keeps the old single-wallpaper behaviour. */
data class PolicyWallpaperSelection(
    val items: List<PolicyWallpaperItem>,
    val intervalMs: Long,
)

/**
 * The quiz start backdrop: one picture or film, optionally accompanied by the member's own
 * audio. [audio] is resolved from the local library only; [audioEnabled] is the stored switch,
 * so a missing file falls back to the visual's original audio instead of silently failing.
 *
 * A video is muted while [audioEnabled] has a usable track, and an image is silent otherwise.
 * Hosted/cloud media stays video-only and never carries custom audio.
 */
data class PolicyQuizIntro(
    val visual: PolicyVideoSource?,
    val audio: PolicyAudioEntry? = null,
    val audioEnabled: Boolean = false,
) {
    val customAudio: Boolean get() = audioEnabled && audio != null
}

/**
 * One child's dictation sound setup.
 *
 * [sfxId] is either the bundled [DICTATION_BUILTIN_SFX] or a verified local download of a
 * `keyboard-sfx` catalogue entry. [music] is the optional looping `keyboard-music` track.
 * Missing or wrong-kind files are reported through [error] and resolve to a null file, never
 * to another track: the child hears no key sound / no music instead of somebody else's choice.
 */
data class DictationSoundConfig(
    val enabled: Boolean,
    val sfxId: String,
    val sfxPitched: Boolean,
    val sfxFile: java.io.File?,
    val sfxTrack: OfficialAudioTrack?,
    /** The raw stored music selection, even while its file is missing. */
    val musicId: String?,
    val music: PolicyAudioEntry?,
    val musicBpm: Int?,
    val volume: Int,
    /** False while the active mode has no child identity; the page then cannot persist. */
    val subjectAvailable: Boolean,
    val error: String?,
    /** True when [sfxId] names an ordered clip pack that the dictation page plays itself. */
    val sfxSequence: Boolean = false,
)

/** Result of one dictation-sound save, mapped to the web page's explicit error codes. */
sealed class DictationSaveResult {
    data object Ok : DictationSaveResult()
    data object SfxInvalid : DictationSaveResult()
    data object MusicInvalid : DictationSaveResult()
    data object VolumeInvalid : DictationSaveResult()
    data object SubjectUnavailable : DictationSaveResult()
    data object WriteFailed : DictationSaveResult()
}

/**
 * The owner of the child-mode media selections.
 *
 * LOCAL/NONE keeps using the local family roster id exactly as before. CLOUD uses a separate
 * `cloud:<memberId>` namespace, so neither mode can read or overwrite the other's selections.
 * [DeviceLegacy] is the pre-V41 device-wide slot; it survives only for the one-shot local
 * migration and unit tests. [Unavailable] is an explicit "no subject" answer when the active
 * mode has no identity yet (for example a cloud session whose member has not loaded): reads
 * show the bundled defaults and writes fail instead of borrowing another namespace.
 */
sealed class PolicyMediaSubject {
    abstract val storageKey: String?

    data class Local(val userId: String) : PolicyMediaSubject() {
        init {
            require(userId.isNotBlank()) { "local media subject needs a user id" }
        }

        override val storageKey: String get() = userId
    }

    data class Cloud(val memberId: Long) : PolicyMediaSubject() {
        init {
            require(memberId > 0L) { "cloud media subject needs a member id" }
        }

        override val storageKey: String get() = "cloud:$memberId"
    }

    data object DeviceLegacy : PolicyMediaSubject() {
        override val storageKey: String? get() = null
    }

    data object Unavailable : PolicyMediaSubject() {
        override val storageKey: String? get() = null
    }

    companion object {
        fun local(userId: String?): PolicyMediaSubject {
            val id = userId?.trim().orEmpty()
            return if (id.isEmpty()) Unavailable else Local(id)
        }

        fun cloud(memberId: Long?): PolicyMediaSubject =
            memberId?.takeIf { it > 0L }?.let(::Cloud) ?: Unavailable
    }
}

/**
 * The one read/write surface for policy films: official downloads, local
 * uploads and the two role slots.
 *
 * Role preferences live in the existing `quiz-intro` SharedPreferences, so an
 * upgrade keeps a previously chosen local upload. `builtin:*` values are
 * removed once; they are never accepted again. A role only resolves to a file
 * that is actually present and complete, and a missing file quietly falls back
 * to the Aerial default wallpaper at the call site.
 *
 * The two role slots and the wallpaper sound belong to the active child-mode
 * subject: the parent mode and child mode are already separate Aerial surfaces,
 * and two children must not inherit each other's wallpaper or quiz intro. The
 * library of files itself stays shared; only the selections are scoped.
 */
object PolicyVideoLibrary {
    private const val TAG = "PolicyVideoLibrary"
    private const val PREFS = "quiz-intro"
    private const val SCHEMA_KEY = "media_schema"
    private const val SCHEMA = 1
    private const val MEMBER_SCHEMA_KEY = "media_member_schema"
    private const val MEMBER_SCHEMA = 1
    private const val LOCK_SOUND_KEY = "lock_sound"
    private const val LOCK_PLAYLIST_KEY = "lock_playlist"
    private const val LOCK_AUDIO_KEY = "lock_audio"
    private const val QUIZ_AUDIO_KEY = "quiz_audio"
    private const val QUIZ_AUDIO_ENABLED_KEY = "quiz_audio_enabled"
    private const val DICTATION_ENABLED_KEY = "dictation_sound_enabled"
    private const val DICTATION_SFX_KEY = "dictation_sfx_id"
    private const val DICTATION_MUSIC_KEY = "dictation_music_id"
    private const val DICTATION_VOLUME_KEY = "dictation_sound_volume"

    /** The bundled, always-available key sound; no download and no network dependency. */
    const val DICTATION_BUILTIN_SFX = "builtin:ding"
    const val DICTATION_MUSIC_NONE = "none"
    const val DICTATION_DEFAULT_VOLUME = 40
    const val DICTATION_MIN_VOLUME = 0
    const val DICTATION_MAX_VOLUME = 100
    const val DICTATION_VOLUME_STEP = 5

    /** The page offers these bounds; the API rejects anything outside them. */
    const val WALLPAPER_MAX_ITEMS = 20
    const val WALLPAPER_MIN_INTERVAL_MS = 15_000L
    const val WALLPAPER_MAX_INTERVAL_MS = 300_000L
    const val WALLPAPER_DEFAULT_INTERVAL_MS = 30_000L

    private val localIdPattern = Regex("[a-f0-9]{32}")
    private val officialIdPattern = Regex("official:[a-z0-9-]{1,48}")

    /**
     * The active child-mode subject. The product wiring installs this after the local roster
     * and the cloud runtime exist; until then (or in unit tests) selections keep using the
     * legacy device-wide keys. Production never selects [PolicyMediaSubject.DeviceLegacy].
     */
    @Volatile
    private var subjectScope: () -> PolicyMediaSubject = { PolicyMediaSubject.DeviceLegacy }

    internal fun installSubjectScope(provider: () -> PolicyMediaSubject) {
        subjectScope = provider
    }

    /** Test/setup compatibility: a null id keeps the pre-V41 device-wide slot. */
    internal fun installMemberScope(provider: () -> String?) {
        subjectScope = {
            val id = provider()?.trim().orEmpty()
            if (id.isEmpty()) PolicyMediaSubject.DeviceLegacy else PolicyMediaSubject.Local(id)
        }
    }

    internal fun currentSubject(): PolicyMediaSubject = subjectScope()

    /**
     * Resolves the active subject for a read. Only the local subject runs the one-shot member
     * migration; a cloud subject must never inherit the local roster's pre-V41 selection.
     */
    private fun readSubject(context: Context): PolicyMediaSubject {
        val subject = subjectScope()
        if (subject is PolicyMediaSubject.Local) ensureMemberMigrated(context, subject)
        return subject
    }

    /**
     * Readies an explicitly resolved subject before a caller uses the key-based internal API
     * (the kids-wallpaper service does this). Local subjects run the one-shot migration; a
     * cloud subject never reads the local roster's keys.
     */
    internal fun prepareSubject(context: Context, subject: PolicyMediaSubject) {
        if (subject is PolicyMediaSubject.Unavailable) return
        ensureMigrated(context)
        if (subject is PolicyMediaSubject.Local) ensureMemberMigrated(context, subject)
    }

    /** A write can only proceed with an explicit subject namespace. */
    private sealed class WriteSubject {
        data class Ready(val id: String?) : WriteSubject()
        data object Unavailable : WriteSubject()
    }

    private fun writeSubject(context: Context): WriteSubject =
        when (val subject = subjectScope()) {
            PolicyMediaSubject.Unavailable -> WriteSubject.Unavailable
            is PolicyMediaSubject.Local -> {
                ensureMemberMigrated(context, subject)
                WriteSubject.Ready(subject.userId)
            }
            is PolicyMediaSubject.Cloud -> WriteSubject.Ready(subject.storageKey)
            PolicyMediaSubject.DeviceLegacy -> WriteSubject.Ready(null)
        }

    /** The preference key for one subject; the unsuffixed key is the pre-V41 device scope. */
    private fun memberKey(base: String, memberId: String?): String =
        if (memberId.isNullOrEmpty()) base else "$base:$memberId"

    private fun isRoleKey(key: String, role: PolicyVideoRole): Boolean =
        key == role.prefKey || key.startsWith(role.prefKey + ":")

    private fun isLockSoundKey(key: String): Boolean =
        key == LOCK_SOUND_KEY || key.startsWith(LOCK_SOUND_KEY + ":")

    private fun isLockPlaylistKey(key: String): Boolean =
        key == LOCK_PLAYLIST_KEY || key.startsWith(LOCK_PLAYLIST_KEY + ":")

    private fun isLockAudioKey(key: String): Boolean =
        key == LOCK_AUDIO_KEY || key.startsWith(LOCK_AUDIO_KEY + ":")

    private fun isQuizAudioKey(key: String): Boolean =
        key == QUIZ_AUDIO_KEY || key.startsWith(QUIZ_AUDIO_KEY + ":")

    private fun isQuizAudioEnabledKey(key: String): Boolean =
        key == QUIZ_AUDIO_ENABLED_KEY || key.startsWith(QUIZ_AUDIO_ENABLED_KEY + ":")

    private fun isDictationSfxKey(key: String): Boolean =
        key == DICTATION_SFX_KEY || key.startsWith(DICTATION_SFX_KEY + ":")

    private fun isDictationMusicKey(key: String): Boolean =
        key == DICTATION_MUSIC_KEY || key.startsWith(DICTATION_MUSIC_KEY + ":")

    /**
     * A music selection in any consumer: the wallpaper rotation, the quiz intro or either
     * dictation layer. Deleting a shared file must clear and preserve all of them.
     */
    private fun isAudioSelectionKey(key: String): Boolean =
        isLockAudioKey(key) || isQuizAudioKey(key) ||
            isDictationSfxKey(key) || isDictationMusicKey(key)

    /**
     * Child surfaces listen for role/sound/rotation edits, including another member's change.
     * Music selection is deliberately absent: the music player has its own listener, and a
     * track change must not reload the rotation and restart the item on screen.
     */
    internal fun isMediaPreferenceKey(key: String?): Boolean =
        key != null && (PolicyVideoRole.entries.any { isRoleKey(key, it) } ||
            isLockSoundKey(key) || isLockPlaylistKey(key))

    /** The music player only needs the selection keys, not wallpaper or sound edits. */
    internal fun isAudioPreferenceKey(key: String?): Boolean = key != null && isLockAudioKey(key)

    sealed class EditResult {
        data object Ok : EditResult()
        data object NotFound : EditResult()
        data object NotReady : EditResult()
        data object Busy : EditResult()
        data object RoleInvalid : EditResult()
        data object PlaylistTooLong : EditResult()
        data object PlaylistInvalid : EditResult()
        data object DeleteFailed : EditResult()
        /** The active mode has no identity yet; nothing was written. */
        data object SubjectUnavailable : EditResult()
    }

    data class LibraryItem(
        val id: String,
        val source: String,
        val kind: PolicyMediaKind,
        val name: String,
        val nameEn: String,
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val fps: Int,
        val sizeBytes: Long,
        val sha256: String,
        val posterUrl: String?,
        val state: String,
        val roles: Set<PolicyVideoRole>,
        val downloadedAtMs: Long,
        val catalog: OfficialMediaItem?,
        val local: OfficialMediaLocal?,
        val upload: QuizIntroVideoEntry?,
        val capabilityRoles: Set<PolicyVideoRole>,
        val hasAudio: Boolean,
    )

    fun ensureMigrated(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getInt(SCHEMA_KEY, 0) >= SCHEMA) return
        synchronized(this) {
            if (prefs.getInt(SCHEMA_KEY, 0) >= SCHEMA) return
            val editor = prefs.edit()
            PolicyVideoRole.entries.forEach { role ->
                val id = prefs.getString(role.prefKey, null)
                if (id != null && !isPlayable(context, id)) {
                    editor.remove(role.prefKey)
                }
            }
            editor.putInt(SCHEMA_KEY, SCHEMA)
            editor.commit()
        }
    }

    /** Runs once when the product policy starts. */
    fun install(context: Context) {
        ensureMigrated(context)
        OfficialMediaStore.cleanupStale(context)
    }

    /**
     * Moves the pre-V41 device-wide selection to the member that was active at the upgrade,
     * once. Later members start from the bundled default instead of inheriting a sibling's
     * wallpaper. The migration waits until the family roster can name that member, so until
     * then the legacy keys stay authoritative and nothing is lost.
     */
    @Synchronized
    private fun ensureMemberMigrated(context: Context, subject: PolicyMediaSubject) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getInt(MEMBER_SCHEMA_KEY, 0) >= MEMBER_SCHEMA) return
        // A cloud subject must never inherit the local roster's pre-V41 keys. Leave the marker
        // untouched until a local subject exists, so the one-shot migration still happens then.
        if (subject !is PolicyMediaSubject.Local) return
        migrateMemberPreferences(context, subject.userId)
    }

    @Synchronized
    internal fun migrateMemberPreferences(context: Context, memberId: String?) {
        if (memberId.isNullOrEmpty()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getInt(MEMBER_SCHEMA_KEY, 0) >= MEMBER_SCHEMA) return
        val editor = prefs.edit()
        PolicyVideoRole.entries.forEach { role ->
            val legacy = prefs.getString(role.prefKey, null)
            val scoped = memberKey(role.prefKey, memberId)
            if (legacy != null && !prefs.contains(scoped)) editor.putString(scoped, legacy)
        }
        val soundKey = memberKey(LOCK_SOUND_KEY, memberId)
        if (prefs.contains(LOCK_SOUND_KEY) && !prefs.contains(soundKey)) {
            editor.putBoolean(soundKey, prefs.getBoolean(LOCK_SOUND_KEY, true))
        }
        // A pre-V41 TV could already have a rotation? It could not, but copying the key keeps
        // the one-shot migration complete for any intermediate build that wrote it unscoped.
        val playlistKey = memberKey(LOCK_PLAYLIST_KEY, memberId)
        val legacyPlaylist = prefs.getString(LOCK_PLAYLIST_KEY, null)
        if (legacyPlaylist != null && !prefs.contains(playlistKey)) {
            editor.putString(playlistKey, legacyPlaylist)
        }
        val audioKey = memberKey(LOCK_AUDIO_KEY, memberId)
        val legacyAudio = prefs.getString(LOCK_AUDIO_KEY, null)
        if (legacyAudio != null && !prefs.contains(audioKey)) {
            editor.putString(audioKey, legacyAudio)
        }
        editor.putInt(MEMBER_SCHEMA_KEY, MEMBER_SCHEMA)
        editor.commit()
    }

    /**
     * The quiz backdrop for the active child. A cloud subject resolves from its own
     * `cloud:<memberId>` keys; when the cloud has no active member yet the bundled default is
     * shown instead of borrowing the local roster's selection.
     */
    fun quizIntro(context: Context): PolicyQuizIntro {
        val subject = readSubject(context)
        if (subject is PolicyMediaSubject.Unavailable) {
            return PolicyQuizIntro(visual = null)
        }
        return quizIntroFor(context, subject.storageKey)
    }

    /** The visual alone, kept for callers that only need the URI/kind. */
    fun quizSource(context: Context): PolicyVideoSource? = quizIntro(context).visual

    internal fun quizIntroFor(context: Context, memberId: String?): PolicyQuizIntro {
        ensureMigrated(context)
        val visual = roleId(context, PolicyVideoRole.QUIZ_INTRO, memberId)
            ?.let { sourceById(context, it) }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val audio = prefs.getString(memberKey(QUIZ_AUDIO_KEY, memberId), null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { PolicyAudioLibrary.entry(context, it) }
        val enabled = prefs.getBoolean(memberKey(QUIZ_AUDIO_ENABLED_KEY, memberId), false)
        return PolicyQuizIntro(visual = visual, audio = audio, audioEnabled = enabled && audio != null)
    }

    /**
     * The active child's dictation sound setup. Reads only that child's keys; when the active
     * mode has no identity yet, nothing is borrowed and the page receives the product defaults
     * marked as non-persistable.
     */
    fun dictationSound(context: Context): DictationSoundConfig {
        val subject = readSubject(context)
        return when (subject) {
            is PolicyMediaSubject.Local ->
                dictationSoundFor(context, subject.userId, subjectAvailable = true)
            is PolicyMediaSubject.Cloud ->
                dictationSoundFor(context, subject.storageKey, subjectAvailable = true)
            PolicyMediaSubject.Unavailable, PolicyMediaSubject.DeviceLegacy -> {
                Log.i(TAG, "dictation sound: no child subject, using built-in defaults")
                dictationSoundFor(context, memberId = null, subjectAvailable = false)
            }
        }
    }

    internal fun dictationSoundFor(
        context: Context,
        memberId: String?,
        subjectAvailable: Boolean,
    ): DictationSoundConfig {
        if (!subjectAvailable) {
            return DictationSoundConfig(
                enabled = true,
                sfxId = DICTATION_BUILTIN_SFX,
                sfxPitched = true,
                sfxFile = null,
                sfxTrack = null,
                musicId = null,
                music = null,
                musicBpm = null,
                volume = DICTATION_DEFAULT_VOLUME,
                subjectAvailable = false,
                error = null,
            )
        }
        ensureMigrated(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(memberKey(DICTATION_ENABLED_KEY, memberId), true)

        var error: String? = null
        val storedSfx = prefs.getString(memberKey(DICTATION_SFX_KEY, memberId), null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: DICTATION_BUILTIN_SFX
        var sfxFile: java.io.File? = null
        var sfxTrack: OfficialAudioTrack? = null
        var sfxPitched = false
        var sfxSequence = false
        // This runs on the main thread with the dictation page. Only read the manifest id;
        // verifying every clip belongs to the IO-thread load.
        val localPackId = DictationSequencePackLoader.peekId(context)
        if (storedSfx == DICTATION_BUILTIN_SFX) {
            sfxPitched = true
        } else if (localPackId != null && storedSfx == localPackId) {
            // The local sequence pack is already on this device; the page plays its clips.
            sfxPitched = false
            sfxSequence = true
        } else {
            val local = OfficialAudioStore.read(context, storedSfx)
            when {
                local == null -> {
                    error = "DICTATION_SFX_MISSING"
                    Log.e(TAG, "dictation sfx is selected but its local file is missing: $storedSfx")
                }
                local.track.kind != PolicyAudioKind.KEYBOARD_SFX -> {
                    error = "DICTATION_SFX_INVALID"
                    Log.e(TAG, "dictation sfx points at a non-sfx track: $storedSfx")
                }
                else -> {
                    sfxFile = local.file
                    sfxTrack = local.track
                    sfxPitched = local.track.pitched
                }
            }
        }

        val storedMusic = prefs.getString(memberKey(DICTATION_MUSIC_KEY, memberId), null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it != DICTATION_MUSIC_NONE }
        var music: PolicyAudioEntry? = null
        var musicBpm: Int? = null
        if (storedMusic != null) {
            val entry = PolicyAudioLibrary.entry(context, storedMusic)
            when {
                entry == null -> {
                    if (error == null) error = "DICTATION_MUSIC_MISSING"
                    Log.e(TAG, "dictation music is selected but its local file is missing: $storedMusic")
                }
                entry.kind != PolicyAudioKind.KEYBOARD_MUSIC -> {
                    if (error == null) error = "DICTATION_MUSIC_INVALID"
                    Log.e(TAG, "dictation music points at a non-music track: $storedMusic")
                }
                else -> {
                    music = entry
                    musicBpm = entry.bpm
                }
            }
        }

        val storedVolume = prefs.getInt(
            memberKey(DICTATION_VOLUME_KEY, memberId),
            DICTATION_DEFAULT_VOLUME,
        )
        val volume = if (storedVolume in DICTATION_MIN_VOLUME..DICTATION_MAX_VOLUME) {
            storedVolume
        } else {
            Log.e(TAG, "dictation sound volume is out of range: $storedVolume")
            if (error == null) error = "DICTATION_VOLUME_INVALID"
            0
        }

        return DictationSoundConfig(
            enabled = enabled,
            sfxId = storedSfx,
            sfxPitched = sfxPitched,
            sfxFile = sfxFile,
            sfxTrack = sfxTrack,
            musicId = storedMusic,
            music = music,
            musicBpm = musicBpm,
            volume = volume,
            subjectAvailable = true,
            error = error,
            sfxSequence = sfxSequence,
        )
    }

    /**
     * The child page's bottom-left switch. The switch is per child; a device-wide or missing
     * subject refuses the write instead of writing a bare key another build could read.
     */
    fun setDictationSoundEnabled(context: Context, enabled: Boolean): Boolean {
        val subject = readSubject(context)
        val memberId = when (subject) {
            is PolicyMediaSubject.Local -> subject.userId
            is PolicyMediaSubject.Cloud -> subject.storageKey
            PolicyMediaSubject.Unavailable, PolicyMediaSubject.DeviceLegacy -> {
                Log.e(TAG, "dictation switch has no child subject")
                return false
            }
        }
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(memberKey(DICTATION_ENABLED_KEY, memberId), enabled)
            .commit()
    }

    /** Device-wide save used by the parent center's own page. */
    fun saveDictationSound(
        context: Context,
        enabled: Boolean,
        sfxId: String,
        musicId: String,
        volume: Int,
    ): DictationSaveResult {
        val subject = readSubject(context)
        val memberId = when (subject) {
            is PolicyMediaSubject.Local -> subject.userId
            is PolicyMediaSubject.Cloud -> subject.storageKey
            PolicyMediaSubject.Unavailable, PolicyMediaSubject.DeviceLegacy -> {
                Log.e(TAG, "dictation save has no child subject")
                return DictationSaveResult.SubjectUnavailable
            }
        }
        return saveDictationSoundFor(context, memberId, enabled, sfxId, musicId, volume)
    }

    /**
     * One atomic save for the kids-wallpaper session's explicitly bound child. Every field is
     * validated before the single commit, so the child never gets a music track with the old
     * key sound or a volume from a half-applied draft.
     */
    internal fun saveDictationSoundFor(
        context: Context,
        memberId: String?,
        enabled: Boolean,
        sfxId: String,
        musicId: String,
        volume: Int,
    ): DictationSaveResult {
        if (memberId.isNullOrBlank()) return DictationSaveResult.SubjectUnavailable
        if (volume !in DICTATION_MIN_VOLUME..DICTATION_MAX_VOLUME) {
            return DictationSaveResult.VolumeInvalid
        }
        ensureMigrated(context)
        val sfx = sfxId.trim()
        val localPack = (DictationSequencePackLoader.load(context) as? LocalPackResult.Ready)?.pack
        val sfxValid = sfx == DICTATION_BUILTIN_SFX ||
            (localPack != null && sfx == localPack.id) || run {
                val local = OfficialAudioStore.read(context, sfx)
                local != null && local.track.kind == PolicyAudioKind.KEYBOARD_SFX
            }
        if (!sfxValid) return DictationSaveResult.SfxInvalid
        val music = musicId.trim()
        val musicValid = music.isEmpty() || music == DICTATION_MUSIC_NONE || run {
            val entry = PolicyAudioLibrary.entry(context, music)
            entry != null && entry.kind == PolicyAudioKind.KEYBOARD_MUSIC
        }
        if (!musicValid) return DictationSaveResult.MusicInvalid

        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(memberKey(DICTATION_ENABLED_KEY, memberId), enabled)
            .putString(memberKey(DICTATION_SFX_KEY, memberId), sfx)
            .putInt(memberKey(DICTATION_VOLUME_KEY, memberId), volume)
        if (music.isEmpty() || music == DICTATION_MUSIC_NONE) {
            editor.remove(memberKey(DICTATION_MUSIC_KEY, memberId))
        } else {
            editor.putString(memberKey(DICTATION_MUSIC_KEY, memberId), music)
        }
        return if (editor.commit()) DictationSaveResult.Ok else DictationSaveResult.WriteFailed
    }

    private fun dictationJson(config: DictationSoundConfig): JSONObject {
        val builtin = config.sfxId == DICTATION_BUILTIN_SFX
        val sfxSource = when {
            builtin -> "builtin"
            config.sfxSequence -> "local"
            else -> "official"
        }
        val musicSource = if (config.musicId != null) "official" else "none"
        return JSONObject()
            .put("enabled", config.enabled)
            .put(
                "sfx",
                JSONObject()
                    .put("id", config.sfxId)
                    .put(
                        "name",
                        config.sfxTrack?.name
                            ?: if (builtin) "Ding" else JSONObject.NULL,
                    )
                    .put("source", sfxSource)
                    .put("ready", builtin || config.sfxFile != null || config.sfxSequence)
                    .put("pitched", config.sfxPitched),
            )
            .put(
                "music",
                JSONObject()
                    .put("id", config.musicId ?: JSONObject.NULL)
                    .put("name", config.music?.let { PolicyAudioLibrary.displayName(it.name) }
                        ?: JSONObject.NULL)
                    .put("source", musicSource)
                    .put("ready", config.music != null)
                    .put("bpm", config.musicBpm ?: JSONObject.NULL),
            )
            .put("volume", config.volume)
            .put(
                "builtinSfx",
                JSONObject()
                    .put("id", DICTATION_BUILTIN_SFX)
                    .put("name", "Ding"),
            )
            .put(
                "limits",
                JSONObject()
                    .put("volumeMin", DICTATION_MIN_VOLUME)
                    .put("volumeMax", DICTATION_MAX_VOLUME)
                    .put("volumeStep", DICTATION_VOLUME_STEP),
            )
            .put("subjectAvailable", config.subjectAvailable)
            .put("error", config.error ?: JSONObject.NULL)
    }

    /** The first item is the film/shape shown until the rotation advances. */
    fun lockSource(context: Context): PolicyVideoSource? =
        lockSelection(context).items.firstOrNull()?.source

    /**
     * The active child's wallpaper rotation. Missing files are skipped here; an empty list means
     * the call site draws the bundled default. [intervalMs] is only meaningful with two or more
     * items.
     */
    fun lockSelection(context: Context): PolicyWallpaperSelection {
        val subject = readSubject(context)
        val selection = if (subject is PolicyMediaSubject.Unavailable) {
            PolicyWallpaperSelection(emptyList(), WALLPAPER_DEFAULT_INTERVAL_MS)
        } else {
            lockSelectionFor(context, subject.storageKey)
        }
        if (PolicyFlowTrace.enabled()) {
            PolicyFlowTrace.event(
                "wallpaper.ui.read",
                "cloud" to (subject is PolicyMediaSubject.Cloud),
                "items" to selection.items.size,
                "ids" to selection.items.joinToString(",") { it.id },
            )
        }
        return selection
    }

    internal fun lockSelectionFor(
        context: Context,
        memberId: String?,
    ): PolicyWallpaperSelection {
        ensureMigrated(context)
        val ids = lockPlaylistIdsFor(context, memberId)
        // Resolve the local uploads once; a 20-item rotation must not re-list the library per id.
        val local = if (ids.any { localIdPattern.matches(it) }) {
            QuizIntroVideo.all(context).associateBy { it.id }
        } else {
            emptyMap()
        }
        val items = ids.mapNotNull { id ->
            val source = when {
                officialIdPattern.matches(id) -> sourceById(context, id)
                localIdPattern.matches(id) -> local[id]?.let { localSource(context, it) }
                else -> null
            }
            source?.let { PolicyWallpaperItem(id, it) }
        }
        return PolicyWallpaperSelection(items, lockIntervalFor(context, memberId))
    }

    /**
     * The stored lock role id, even when its file is not currently readable. Child surfaces use
     * this to decide whether they own the wallpaper; the picture then falls back to Aerial's
     * default rather than to the owner's Home wallpaper.
     */
    internal fun lockRoleId(context: Context): String? {
        val subject = readSubject(context)
        if (subject is PolicyMediaSubject.Unavailable) return null
        return lockPlaylistIdsFor(context, subject.storageKey).firstOrNull()
    }

    fun source(context: Context, role: PolicyVideoRole): PolicyVideoSource? {
        val subject = readSubject(context)
        if (subject is PolicyMediaSubject.Unavailable) return null
        return sourceFor(context, role, subject.storageKey)
    }

    private fun sourceFor(
        context: Context,
        role: PolicyVideoRole,
        memberId: String?,
    ): PolicyVideoSource? {
        ensureMigrated(context)
        if (role == PolicyVideoRole.LOCK_WALLPAPER) {
            // Match the rotation: skip an unreadable first item instead of falling back.
            return lockSelectionFor(context, memberId).items.firstOrNull()?.source
        }
        val id = roleId(context, role, memberId) ?: return null
        return sourceById(context, id)
    }

    private fun sourceById(context: Context, id: String): PolicyVideoSource? = when {
        officialIdPattern.matches(id) -> {
            val local = OfficialMediaStore.read(context, id) ?: return null
            PolicyVideoSource(
                uri = Uri.fromFile(local.file),
                official = true,
                poster = local.poster,
                kind = local.item.kind,
                hasAudio = local.item.hasAudio,
                durationMs = local.item.durationMs,
            )
        }
        localIdPattern.matches(id) -> {
            val upload = QuizIntroVideo.all(context).firstOrNull { it.id == id } ?: return null
            localSource(context, upload)
        }
        else -> null
    }

    private fun localSource(context: Context, upload: QuizIntroVideoEntry): PolicyVideoSource =
        PolicyVideoSource(
            uri = Uri.fromFile(upload.file),
            official = false,
            poster = QuizIntroVideo.posterOf(context, upload.id),
            kind = upload.kind,
            hasAudio = upload.hasAudio,
            durationMs = upload.durationMs,
        )

    /**
     * Sets a role (or both) to [id]. An empty [id] clears only [roles], so
     * switching quiz back to the wallpaper never disturbs a lock choice.
     *
     * Selecting a single lock item replaces any rotation: the old page's picker and the TV's
     * quick choice both mean "show this one wallpaper".
     */
    fun select(context: Context, roles: Set<PolicyVideoRole>, id: String?): EditResult {
        val subject = writeSubject(context)
        if (subject !is WriteSubject.Ready) return EditResult.SubjectUnavailable
        return selectFor(context, roles, id, subject.id)
    }

    internal fun selectFor(
        context: Context,
        roles: Set<PolicyVideoRole>,
        id: String?,
        memberId: String?,
    ): EditResult {
        if (roles.isEmpty()) return EditResult.RoleInvalid
        ensureMigrated(context)
        val target = id?.trim().orEmpty()
        if (target.isEmpty()) {
            val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            roles.forEach {
                editor.remove(memberKey(it.prefKey, memberId))
                if (it == PolicyVideoRole.LOCK_WALLPAPER) {
                    editor.remove(memberKey(LOCK_PLAYLIST_KEY, memberId))
                }
            }
            val saved = editor.commit()
            return if (saved) EditResult.Ok else EditResult.DeleteFailed
        }
        if (!isPlayable(context, target)) return EditResult.NotFound
        val capability = capabilityRoles(context, target)
        if (!capability.containsAll(roles)) return EditResult.RoleInvalid
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        roles.forEach {
            editor.putString(memberKey(it.prefKey, memberId), target)
            // A single pick is the whole rotation; the lock id above remains its legacy alias.
            if (it == PolicyVideoRole.LOCK_WALLPAPER) {
                editor.remove(memberKey(LOCK_PLAYLIST_KEY, memberId))
            }
        }
        if (!editor.commit()) return EditResult.DeleteFailed
        // The sound preference is independent of which item is selected: a picture or a silent
        // video simply cannot resolve it to "on", and a later audio video keeps the default.
        return EditResult.Ok
    }

    /**
     * Replaces the active child's wallpaper rotation. The order is the order the child sees;
     * an empty [ids] clears it back to the bundled default. The first item also becomes the
     * legacy `lock_id`, so builds from before the rotation still show one of the chosen pictures.
     */
    fun saveLockPlaylist(context: Context, ids: List<String>, intervalMs: Long): EditResult {
        val subject = writeSubject(context)
        if (subject !is WriteSubject.Ready) return EditResult.SubjectUnavailable
        return saveLockPlaylistFor(context, ids, intervalMs, subject.id)
    }

    internal fun saveLockPlaylistFor(
        context: Context,
        ids: List<String>,
        intervalMs: Long,
        memberId: String?,
    ): EditResult {
        ensureMigrated(context)
        val normalized = ids.map { it.trim() }
        if (normalized.size > WALLPAPER_MAX_ITEMS) return EditResult.PlaylistTooLong
        if (normalized.distinct().size != normalized.size) return EditResult.PlaylistInvalid
        if (normalized.any { !officialIdPattern.matches(it) && !localIdPattern.matches(it) }) {
            return EditResult.PlaylistInvalid
        }
        if (normalized.isNotEmpty() &&
            intervalMs !in WALLPAPER_MIN_INTERVAL_MS..WALLPAPER_MAX_INTERVAL_MS
        ) {
            return EditResult.PlaylistInvalid
        }
        normalized.forEach { id ->
            if (!isPlayable(context, id)) return EditResult.NotFound
            if (!capabilityRoles(context, id).contains(PolicyVideoRole.LOCK_WALLPAPER)) {
                return EditResult.RoleInvalid
            }
        }
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        val playlistKey = memberKey(LOCK_PLAYLIST_KEY, memberId)
        val lockKey = memberKey(PolicyVideoRole.LOCK_WALLPAPER.prefKey, memberId)
        if (normalized.isEmpty()) {
            editor.remove(playlistKey).remove(lockKey)
        } else {
            editor.putString(playlistKey, encodePlaylist(normalized, intervalMs))
            editor.putString(lockKey, normalized.first())
        }
        return if (editor.commit()) EditResult.Ok else EditResult.DeleteFailed
    }

    /**
     * One-save wallpaper configuration: rotation, interval, master sound switch and background
     * music. Every field is validated before the single commit, so the child never sees a
     * rotation updated with an old sound choice or a half-applied audio selection.
     */
    fun saveLockConfig(
        context: Context,
        ids: List<String>,
        intervalMs: Long,
        sound: Boolean,
        audioId: String?,
    ): EditResult {
        val subject = writeSubject(context)
        if (subject !is WriteSubject.Ready) return EditResult.SubjectUnavailable
        return saveLockConfigFor(context, ids, intervalMs, sound, audioId, subject.id)
    }

    internal fun saveLockConfigFor(
        context: Context,
        ids: List<String>,
        intervalMs: Long,
        sound: Boolean,
        audioId: String?,
        memberId: String?,
    ): EditResult {
        ensureMigrated(context)
        val normalized = ids.map { it.trim() }
        if (normalized.size > WALLPAPER_MAX_ITEMS) return EditResult.PlaylistTooLong
        if (normalized.distinct().size != normalized.size) return EditResult.PlaylistInvalid
        if (normalized.any { !officialIdPattern.matches(it) && !localIdPattern.matches(it) }) {
            return EditResult.PlaylistInvalid
        }
        if (normalized.isNotEmpty() &&
            intervalMs !in WALLPAPER_MIN_INTERVAL_MS..WALLPAPER_MAX_INTERVAL_MS
        ) {
            return EditResult.PlaylistInvalid
        }
        val sources = ArrayList<PolicyVideoSource>(normalized.size)
        normalized.forEach { id ->
            if (!isPlayable(context, id)) return EditResult.NotFound
            if (!capabilityRoles(context, id).contains(PolicyVideoRole.LOCK_WALLPAPER)) {
                return EditResult.RoleInvalid
            }
            sources += sourceById(context, id) ?: return EditResult.NotFound
        }
        val audioKey = audioId?.trim().orEmpty()
        val audio = if (audioKey.isEmpty()) {
            null
        } else {
            if (!PolicyAudioLibrary.isAudioId(audioKey)) return EditResult.NotFound
            PolicyAudioLibrary.entry(context, audioKey) ?: return EditResult.NotFound
        }
        if (sound && sources.none { it.hasAudio } && audio == null) {
            return EditResult.RoleInvalid
        }
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        val playlistKey = memberKey(LOCK_PLAYLIST_KEY, memberId)
        val lockKey = memberKey(PolicyVideoRole.LOCK_WALLPAPER.prefKey, memberId)
        if (normalized.isEmpty()) {
            editor.remove(playlistKey).remove(lockKey)
        } else {
            editor.putString(playlistKey, encodePlaylist(normalized, intervalMs))
            editor.putString(lockKey, normalized.first())
        }
        editor.putBoolean(memberKey(LOCK_SOUND_KEY, memberId), sound)
        if (audio == null) {
            editor.remove(memberKey(LOCK_AUDIO_KEY, memberId))
        } else {
            editor.putString(memberKey(LOCK_AUDIO_KEY, memberId), audio.id)
        }
        return if (editor.commit()) EditResult.Ok else EditResult.DeleteFailed
    }

    /**
     * One-save quiz-intro configuration. The visual may be a video or a local picture; the
     * optional audio is a complete local/downloaded track. Enabling audio without a track (or
     * without a visual) is rejected instead of producing a silently broken intro.
     */
    fun saveQuizIntro(
        context: Context,
        id: String?,
        audioEnabled: Boolean,
        audioId: String?,
    ): EditResult {
        val subject = writeSubject(context)
        if (subject !is WriteSubject.Ready) return EditResult.SubjectUnavailable
        return saveQuizIntroFor(context, id, audioEnabled, audioId, subject.id)
    }

    internal fun saveQuizIntroFor(
        context: Context,
        id: String?,
        audioEnabled: Boolean,
        audioId: String?,
        memberId: String?,
    ): EditResult {
        ensureMigrated(context)
        val visualId = id?.trim().orEmpty()
        if (visualId.isNotEmpty()) {
            if (!isPlayable(context, visualId)) return EditResult.NotFound
            if (!capabilityRoles(context, visualId).contains(PolicyVideoRole.QUIZ_INTRO)) {
                return EditResult.RoleInvalid
            }
        }
        val audioKey = audioId?.trim().orEmpty()
        val audio = if (audioKey.isEmpty()) {
            null
        } else {
            if (!PolicyAudioLibrary.isAudioId(audioKey)) return EditResult.NotFound
            PolicyAudioLibrary.entry(context, audioKey) ?: return EditResult.NotFound
        }
        if (audioEnabled && (visualId.isEmpty() || audio == null)) {
            return EditResult.RoleInvalid
        }
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        val roleKey = memberKey(PolicyVideoRole.QUIZ_INTRO.prefKey, memberId)
        if (visualId.isEmpty()) editor.remove(roleKey) else editor.putString(roleKey, visualId)
        editor.putBoolean(memberKey(QUIZ_AUDIO_ENABLED_KEY, memberId), audioEnabled)
        if (audio == null) {
            editor.remove(memberKey(QUIZ_AUDIO_KEY, memberId))
        } else {
            editor.putString(memberKey(QUIZ_AUDIO_KEY, memberId), audio.id)
        }
        return if (editor.commit()) EditResult.Ok else EditResult.DeleteFailed
    }

    private data class StoredPlaylist(val ids: List<String>, val intervalMs: Long)

    private fun encodePlaylist(ids: List<String>, intervalMs: Long): String {
        val array = JSONArray()
        ids.forEach { array.put(it) }
        return JSONObject()
            .put("v", 1)
            .put("intervalMs", intervalMs)
            .put("ids", array)
            .toString()
    }

    private fun readPlaylist(raw: String?): StoredPlaylist? {
        if (raw.isNullOrBlank()) return null
        return runCatching<StoredPlaylist?> {
            val json = JSONObject(raw)
            val array = json.optJSONArray("ids") ?: return@runCatching null
            val seen = linkedSetOf<String>()
            for (index in 0 until array.length()) {
                val id = array.optString(index, "").trim()
                if (officialIdPattern.matches(id) || localIdPattern.matches(id)) seen += id
                if (seen.size == WALLPAPER_MAX_ITEMS) break
            }
            val interval = json.optLong("intervalMs", WALLPAPER_DEFAULT_INTERVAL_MS)
                .coerceIn(WALLPAPER_MIN_INTERVAL_MS, WALLPAPER_MAX_INTERVAL_MS)
            StoredPlaylist(seen.toList(), interval)
        }.getOrNull()
    }

    private fun lockPlaylistIdsFor(context: Context, memberId: String?): List<String> {
        ensureMigrated(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = readPlaylist(prefs.getString(memberKey(LOCK_PLAYLIST_KEY, memberId), null))
        if (stored != null && stored.ids.isNotEmpty()) return stored.ids
        // No rotation yet: the single legacy slot is a one-item rotation.
        return listOfNotNull(roleId(context, PolicyVideoRole.LOCK_WALLPAPER, memberId))
    }

    private fun lockIntervalFor(context: Context, memberId: String?): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return readPlaylist(prefs.getString(memberKey(LOCK_PLAYLIST_KEY, memberId), null))
            ?.intervalMs
            ?: WALLPAPER_DEFAULT_INTERVAL_MS
    }

    /** Deletes a local copy/upload and clears every role that pointed at it, for every member. */
    fun delete(context: Context, id: String): EditResult {
        if (!officialIdPattern.matches(id) && !localIdPattern.matches(id)) {
            return EditResult.NotFound
        }
        val active = OfficialMediaDownloader.progress(id)
        if (active?.state == OfficialMediaDownloader.STATE_DOWNLOADING ||
            active?.state == OfficialMediaDownloader.STATE_VERIFYING
        ) {
            return EditResult.Busy
        }
        ensureMigrated(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val all = prefs.all
        // A shared library file can be one member's wallpaper and another member's intro, and it
        // can sit anywhere in a rotation. Clear every slot and strip it from every rotation.
        val before = mutableMapOf<String, Any?>()
        val removals = mutableSetOf<String>()
        val replacements = mutableMapOf<String, String>()
        all.forEach { (key, value) ->
            if (isLockPlaylistKey(key) && value is String) {
                val stored = readPlaylist(value) ?: return@forEach
                if (id !in stored.ids) return@forEach
                before[key] = value
                val remaining = stored.ids.filterNot { it == id }
                if (remaining.isEmpty()) {
                    removals += key
                } else {
                    replacements[key] = encodePlaylist(remaining, stored.intervalMs)
                    // The legacy alias stays a valid first item for a downgraded build.
                    val suffix = key.removePrefix(LOCK_PLAYLIST_KEY)
                    val lockKey = PolicyVideoRole.LOCK_WALLPAPER.prefKey + suffix
                    before.putIfAbsent(lockKey, all[lockKey])
                    replacements[lockKey] = remaining.first()
                }
            } else if (value == id && PolicyVideoRole.entries.any { isRoleKey(key, it) }) {
                before[key] = value
                removals += key
            }
        }
        val playable = isPlayable(context, id)
        if (before.isEmpty() && !playable) return EditResult.NotFound
        val cleared = prefs.edit().apply {
            removals.forEach { key -> if (key !in replacements) remove(key) }
            replacements.forEach { (key, value) -> putString(key, value) }
        }.commit()
        if (!cleared) return EditResult.DeleteFailed
        if (!playable) {
            OfficialMediaDownloader.forget(id)
            return EditResult.Ok
        }

        val deleted = when {
            officialIdPattern.matches(id) -> OfficialMediaStore.delete(context, id)
            else -> QuizIntroVideo.delete(context, id)
        }
        if (!deleted) {
            restorePreferences(prefs, before)
            return EditResult.DeleteFailed
        }
        OfficialMediaDownloader.forget(id)
        return EditResult.Ok
    }

    private fun restorePreferences(prefs: SharedPreferences, before: Map<String, Any?>) {
        val restore = prefs.edit()
        before.forEach { (key, value) ->
            when (value) {
                null -> restore.remove(key)
                is String -> restore.putString(key, value)
                is Boolean -> restore.putBoolean(key, value)
                is Int -> restore.putInt(key, value)
                is Long -> restore.putLong(key, value)
                is Float -> restore.putFloat(key, value)
                is Set<*> -> restore.putStringSet(
                    key,
                    value.filterIsInstance<String>().toSet(),
                )
                else -> Unit
            }
        }
        restore.commit()
    }

    /**
     * Deletes [id] for one subject only. Every role and rotation entry that belongs to
     * [subject] is cleared; other subjects keep their selections. The shared file is removed
     * only when no other subject still points at it, so deleting one child's wallpaper cannot
     * break a sibling's rotation or intro.
     *
     * The kids-wallpaper service must use this instead of [delete], which is the parent
     * center's device-wide operation.
     */
    internal fun deleteForSubject(
        context: Context,
        subject: PolicyMediaSubject,
        id: String,
    ): EditResult {
        if (subject is PolicyMediaSubject.Unavailable) return EditResult.SubjectUnavailable
        if (!officialIdPattern.matches(id) && !localIdPattern.matches(id)) {
            return EditResult.NotFound
        }
        val active = OfficialMediaDownloader.progress(id)
        if (active?.state == OfficialMediaDownloader.STATE_DOWNLOADING ||
            active?.state == OfficialMediaDownloader.STATE_VERIFYING
        ) {
            return EditResult.Busy
        }
        prepareSubject(context, subject)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = subject.storageKey
        val ownKeys = HashSet<String>()
        PolicyVideoRole.entries.forEach { ownKeys += memberKey(it.prefKey, key) }
        ownKeys += memberKey(LOCK_PLAYLIST_KEY, key)

        val before = mutableMapOf<String, Any?>()
        val editor = prefs.edit()
        PolicyVideoRole.entries.forEach { role ->
            val roleKey = memberKey(role.prefKey, key)
            val value = prefs.getString(roleKey, null)
            if (value == id) {
                before[roleKey] = value
                editor.remove(roleKey)
            }
        }
        val playlistKey = memberKey(LOCK_PLAYLIST_KEY, key)
        val rawPlaylist = prefs.getString(playlistKey, null)
        val stored = readPlaylist(rawPlaylist)
        if (stored != null && id in stored.ids) {
            before[playlistKey] = rawPlaylist
            val remaining = stored.ids.filterNot { it == id }
            val lockKey = memberKey(PolicyVideoRole.LOCK_WALLPAPER.prefKey, key)
            if (remaining.isEmpty()) {
                editor.remove(playlistKey)
                if (prefs.getString(lockKey, null) == id) {
                    before[lockKey] = prefs.getString(lockKey, null)
                    editor.remove(lockKey)
                }
            } else {
                editor.putString(playlistKey, encodePlaylist(remaining, stored.intervalMs))
                before.putIfAbsent(lockKey, prefs.getString(lockKey, null))
                editor.putString(lockKey, remaining.first())
            }
        }

        val playable = isPlayable(context, id)
        if (before.isEmpty() && !playable) return EditResult.NotFound
        if (!editor.commit()) return EditResult.DeleteFailed
        if (fileReferencedByOtherSubject(prefs, id, ownKeys)) return EditResult.Ok
        if (!playable) {
            OfficialMediaDownloader.forget(id)
            return EditResult.Ok
        }
        val deleted = when {
            officialIdPattern.matches(id) -> OfficialMediaStore.delete(context, id)
            else -> QuizIntroVideo.delete(context, id)
        }
        if (!deleted) {
            restorePreferences(prefs, before)
            return EditResult.DeleteFailed
        }
        OfficialMediaDownloader.forget(id)
        return EditResult.Ok
    }

    /** A role or rotation in a namespace other than [ownKeys] still points at [id]. */
    private fun fileReferencedByOtherSubject(
        prefs: SharedPreferences,
        id: String,
        ownKeys: Set<String>,
    ): Boolean = prefs.all.any { (key, value) ->
        if (key in ownKeys) return@any false
        when {
            PolicyVideoRole.entries.any { isRoleKey(key, it) } -> value == id
            isLockPlaylistKey(key) ->
                value is String && readPlaylist(value)?.ids?.contains(id) == true
            else -> false
        }
    }

    /**
     * Every material the library knows can fill either role: the quiz intro and the wallpaper
     * accept the same films and pictures (2026-12-10 product decision; there is no length or
     * byte cap beyond the wallpaper's own). Local uploads passed this device's decoder checks
     * and official media passed the catalogue's publish checks, so the catalogue's `roles`
     * field stays a catalogue fact and no longer gates the slots on this device.
     */
    fun capabilityRoles(context: Context, id: String): Set<PolicyVideoRole> = when {
        localIdPattern.matches(id) -> {
            val upload = QuizIntroVideo.all(context).firstOrNull { it.id == id }
            when (upload?.kind) {
                PolicyMediaKind.IMAGE, PolicyMediaKind.VIDEO -> PolicyVideoRole.entries.toSet()
                null -> emptySet()
            }
        }
        officialIdPattern.matches(id) -> {
            val known = OfficialMediaCatalog.find(context, id) != null ||
                OfficialMediaStore.read(context, id) != null
            if (known) PolicyVideoRole.entries.toSet() else emptySet()
        }
        else -> emptySet()
    }

    /** Snapshot for the parent center; call off the main thread. */
    fun snapshot(
        context: Context,
        autoRefreshCatalog: Boolean = true,
        // The main parent page and the wallpaper page already have an explicit catalogue
        // request. Music is fetched only when the BGM picker asks, so merely opening the
        // parent center never contacts the audio host.
        autoRefreshAudioCatalog: Boolean = false,
    ): JSONObject = snapshotFor(
        context,
        readSubject(context),
        autoRefreshCatalog,
        autoRefreshAudioCatalog,
    )

    /**
     * Snapshot for one explicit subject. The kids-wallpaper service resolves its own subject
     * and must use this overload; [PolicyMediaSubject.Unavailable] is rejected instead of
     * silently reading the legacy device-wide keys.
     */
    internal fun snapshotFor(
        context: Context,
        subject: PolicyMediaSubject,
        autoRefreshCatalog: Boolean = true,
        autoRefreshAudioCatalog: Boolean = false,
    ): JSONObject {
        require(subject !is PolicyMediaSubject.Unavailable) {
            "media subject unavailable"
        }
        prepareSubject(context, subject)
        val memberId = subject.storageKey
        val lockIds = lockPlaylistIdsFor(context, memberId)
        val roles = PolicyVideoRole.entries.associateWith { role ->
            if (role == PolicyVideoRole.LOCK_WALLPAPER) lockIds.firstOrNull()
            else roleId(context, role, memberId)
        }
        val catalog = OfficialMediaCatalog.cached(context)
        val downloaded = OfficialMediaStore.list(context).associateBy { it.id }
        val uploads = QuizIntroVideo.all(context)
        val items = ArrayList<LibraryItem>()

        catalog?.items?.forEach { item ->
            val local = downloaded[item.id]
            val progress = OfficialMediaDownloader.progress(item.id)
            val state = when {
                progress?.state == OfficialMediaDownloader.STATE_DOWNLOADING -> "DOWNLOADING"
                progress?.state == OfficialMediaDownloader.STATE_VERIFYING -> "VERIFYING"
                progress?.state == OfficialMediaDownloader.STATE_FAILED -> "FAILED"
                local == null -> "NOT_DOWNLOADED"
                local.item.sha256 == item.sha256 -> "READY"
                else -> "UPDATE_AVAILABLE"
            }
            items += LibraryItem(
                id = item.id,
                source = "official",
                kind = item.kind,
                name = item.name,
                nameEn = item.nameEn,
                durationMs = item.durationMs,
                width = item.width,
                height = item.height,
                fps = item.fps,
                sizeBytes = item.bytes,
                sha256 = item.sha256,
                // A downloaded cover comes from the TV first, so the page still shows it
                // offline and a cloud picture (its own cover) never leaves the device again.
                posterUrl = posterRoute(item.id, local?.poster)
                    ?: item.poster.url.takeIf { it.isNotBlank() },
                state = state,
                roles = roles.filter { it.value == item.id }.keys,
                downloadedAtMs = local?.downloadedAtMs ?: 0L,
                catalog = item,
                local = local,
                upload = null,
                // Either role accepts the same material; the page shows no per-role gate.
                capabilityRoles = PolicyVideoRole.entries.toSet(),
                hasAudio = item.hasAudio,
            )
        }

        // A film removed from the manifest stays playable if it is already on disk. This
        // also keeps downloaded media visible before the catalogue has ever loaded.
        downloaded.values.filter { local ->
            catalog?.items?.any { it.id == local.id } != true
        }
            .forEach { local ->
                items += LibraryItem(
                    id = local.id,
                    source = "official",
                    kind = local.item.kind,
                    name = local.item.name,
                    nameEn = local.item.nameEn,
                    durationMs = local.item.durationMs,
                    width = local.item.width,
                    height = local.item.height,
                    fps = local.item.fps,
                    sizeBytes = local.item.bytes,
                    sha256 = local.item.sha256,
                    posterUrl = posterRoute(local.id, local.poster),
                    state = "READY",
                    roles = roles.filter { it.value == local.id }.keys,
                    downloadedAtMs = local.downloadedAtMs,
                    catalog = null,
                    local = local,
                    upload = null,
                    capabilityRoles = PolicyVideoRole.entries.toSet(),
                    hasAudio = local.item.hasAudio,
                )
            }

        uploads.forEach { upload ->
            items += LibraryItem(
                id = upload.id,
                source = "local",
                kind = upload.kind,
                name = upload.name.substringBeforeLast('.', upload.name),
                nameEn = upload.name.substringBeforeLast('.', upload.name),
                durationMs = upload.durationMs,
                width = upload.width,
                height = upload.height,
                fps = 0,
                sizeBytes = upload.sizeBytes,
                sha256 = "",
                posterUrl = posterRoute(upload.id, QuizIntroVideo.posterOf(context, upload.id)),
                state = "READY",
                roles = roles.filter { it.value == upload.id }.keys,
                downloadedAtMs = upload.createdAt,
                catalog = null,
                local = null,
                upload = upload,
                capabilityRoles = capabilityRoles(context, upload.id),
                hasAudio = upload.hasAudio,
            )
        }

        val itemArray = JSONArray()
        items.forEach { item ->
            val progress = OfficialMediaDownloader.progress(item.id)
            itemArray.put(
                JSONObject()
                    .put("id", item.id)
                    .put("source", item.source)
                    .put("kind", item.kind.wire)
                    .put("name", item.name)
                    .put("nameEn", item.nameEn)
                    .put("durationMs", item.durationMs)
                    .put("width", item.width)
                    .put("height", item.height)
                    .put("fps", item.fps)
                    .put("sizeBytes", item.sizeBytes)
                    .put("sha256", item.sha256)
                    .put("posterUrl", item.posterUrl ?: JSONObject.NULL)
                    // Preview-only cloud URL for the parent page's <video>. The TV execution
                    // paths never read this field and keep playing only the local copy.
                    .put("playUrl", previewPlayUrl(item) ?: JSONObject.NULL)
                    .put("state", item.state)
                    .put("roles", JSONArray(item.roles.map { it.wire }))
                    .put("capabilityRoles", JSONArray(item.capabilityRoles.map { it.wire }))
                    .put("hasAudio", item.hasAudio)
                    .put("downloadedAt", item.downloadedAtMs / 1000L)
                    .put(
                        "download",
                        progress?.toJson() ?: JSONObject()
                            .put("state", item.state)
                            .put(
                                "bytes",
                                if (item.state == "READY" || item.state == "UPDATE_AVAILABLE") item.sizeBytes else 0L,
                            )
                            .put("totalBytes", item.sizeBytes)
                            .put(
                                "percent",
                                if (item.state == "READY" || item.state == "UPDATE_AVAILABLE") 100 else 0,
                            )
                            .put("error", JSONObject.NULL),
                    ),
            )
        }

        val lockId = roles[PolicyVideoRole.LOCK_WALLPAPER]
        val lockHasAudio = lockSelectionFor(context, memberId).items.any { it.source.hasAudio }
        val audioEntries = PolicyAudioLibrary.all(context)
        val audioDownloads = OfficialAudioStore.list(context)
        val selectedAudioId = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(memberKey(LOCK_AUDIO_KEY, memberId), null)
            ?.trim()
            .orEmpty()
        // Resolving through the library means a cloud id counts only after its bytes are here.
        val selectedAudio = audioEntries.firstOrNull { it.id == selectedAudioId }
            ?: audioDownloads.firstOrNull { it.id == selectedAudioId }
                ?.let { PolicyAudioLibrary.entry(context, it.id) }
        val quizAudioId = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(memberKey(QUIZ_AUDIO_KEY, memberId), null)
            ?.trim()
            .orEmpty()
        val quizAudio = audioEntries.firstOrNull { it.id == quizAudioId }
            ?: audioDownloads.firstOrNull { it.id == quizAudioId }
                ?.let { PolicyAudioLibrary.entry(context, it.id) }
        val quizAudioEnabled = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(memberKey(QUIZ_AUDIO_ENABLED_KEY, memberId), false) &&
            quizAudio != null
        val downloadedAudio = audioDownloads.associateBy { it.id }
        val dictation = dictationSoundFor(context, memberId, subjectAvailable = true)
        // The built-in sound has no library entry, so only a downloaded SFX gets a usage badge.
        val dictationSfxId = dictation.sfxId
            .takeIf { it != DICTATION_BUILTIN_SFX }
        val dictationMusicId = dictation.musicId
        val audioArray = JSONArray()
        audioEntries.forEach { entry ->
            audioArray.put(
                JSONObject()
                    .put("id", entry.id)
                    .put("source", entry.source)
                    .put("kind", entry.kind)
                    .put("pitched", entry.pitched)
                    .put("bpm", entry.bpm ?: JSONObject.NULL)
                    .put("name", PolicyAudioLibrary.displayName(entry.name))
                    .put("nameEn", PolicyAudioLibrary.displayName(entry.name))
                    .put("sizeBytes", entry.sizeBytes)
                    .put("durationMs", entry.durationMs)
                    .put("createdAt", entry.createdAt)
                    .put("selected", entry.id == selectedAudio?.id)
                    .put("quizSelected", entry.id == quizAudio?.id)
                    .put(
                        "roles",
                        audioRolesJson(
                            entry.id,
                            selectedAudio,
                            quizAudio,
                            dictationSfxId,
                            dictationMusicId,
                        ),
                    ),
            )
        }

        val cloudAudioArray = JSONArray()
        val audioCatalog = OfficialAudioCatalog.cached(context)
        val cloudSeen = HashSet<String>()
        audioCatalog?.tracks?.forEach { track ->
            cloudSeen += track.id
            cloudAudioArray.put(
                audioCloudJson(
                    track,
                    downloadedAudio[track.id],
                    selectedAudio,
                    quizAudio,
                    dictationSfxId,
                    dictationMusicId,
                ),
            )
        }
        // A downloaded track removed from the catalogue stays visible and playable offline.
        audioDownloads.filter { it.id !in cloudSeen }.forEach { local ->
            cloudAudioArray.put(
                audioCloudJson(
                    local.track,
                    local,
                    selectedAudio,
                    quizAudio,
                    dictationSfxId,
                    dictationMusicId,
                ),
            )
        }
        // The developer-pushed prototype pack is a normal selectable SFX entry, not a
        // hidden override; it disappears from the page as soon as its directory is gone.
        val localPack = (DictationSequencePackLoader.load(context) as? LocalPackResult.Ready)?.pack
        if (localPack != null) {
            cloudAudioArray.put(
                localPackAudioJson(
                    localPack,
                    selectedAudio,
                    quizAudio,
                    dictationSfxId,
                    dictationMusicId,
                ),
            )
        }
        return JSONObject()
            .put("catalog", OfficialMediaCatalog.snapshot(context, autoRefreshCatalog))
            .put(
                "roles",
                JSONObject()
                    .put("quiz", roles[PolicyVideoRole.QUIZ_INTRO] ?: JSONObject.NULL)
                    .put("lock", lockId ?: JSONObject.NULL),
            )
            .put(
                "lockPlaylist",
                JSONObject()
                    .put("intervalMs", lockIntervalFor(context, memberId))
                    .put("ids", JSONArray(lockIds)),
            )
            // The master switch is usable with either a video soundtrack or background music.
            .put(
                "lockSound",
                lockSoundPreference(context, memberId) && (lockHasAudio || selectedAudio != null),
            )
            .put(
                "quizAudio",
                JSONObject()
                    .put("enabled", quizAudioEnabled)
                    .put("selectedId", quizAudio?.id ?: JSONObject.NULL)
                    .put(
                        "selectedName",
                        quizAudio?.let { PolicyAudioLibrary.displayName(it.name) }
                            ?: JSONObject.NULL,
                    ),
            )
            .put("dictation", dictationJson(dictation))
            .put(
                "audio",
                JSONObject()
                    .put("selectedId", selectedAudio?.id ?: JSONObject.NULL)
                    .put(
                        "selectedName",
                        selectedAudio?.let { PolicyAudioLibrary.displayName(it.name) }
                            ?: JSONObject.NULL,
                    )
                    .put("items", audioArray)
                    .put("cloudItems", cloudAudioArray)
                    .put("catalog", OfficialAudioCatalog.snapshot(context, autoRefreshAudioCatalog))
                    .put("downloads", OfficialAudioDownloader.snapshot())
                    .put("maxBytes", PolicyAudioLibrary.MAX_AUDIO_BYTES)
                    .put("maxDurationMs", PolicyAudioLibrary.MAX_AUDIO_DURATION_MS)
                    .put("keepFreeBytes", OfficialAudioDownloader.KEEP_FREE_BYTES),
            )
            .put("items", itemArray)
            .put("downloads", OfficialMediaDownloader.snapshot())
            .put(
                "limits",
                JSONObject()
                    // Neither library has a count or total-byte quota; the page only needs the
                    // per-file limits and the free-space guard below.
                    .put("localKeepFreeBytes", QuizIntroVideo.KEEP_FREE_BYTES)
                    // Free bytes right now. A new page subtracts the reserve and uses that as
                    // the video upload limit; maxWallpaperFileBytes stays the legacy 128 MiB
                    // value only for pages cached before V66.
                    .put("localFreeBytes", QuizIntroVideo.freeBytes(context))
                    .put("maxWallpaperDurationMs", 0L)
                    .put("maxWallpaperFileBytes", PolicyVideoValidation.MAX_WALLPAPER_FILE_BYTES)
                    .put("maxQuizDurationMs", PolicyVideoValidation.MAX_QUIZ_DURATION_MS)
                    .put("maxQuizFileBytes", PolicyVideoValidation.MAX_QUIZ_FILE_BYTES)
                    .put("maxImageUploadBytes", QuizIntroVideo.MAX_UPLOAD_BYTES)
                    .put("maxImageStoredBytes", QuizIntroVideo.MAX_IMAGE_BYTES)
                    .put("maxRequestBytes", PolicyVideoValidation.MAX_REQUEST_BYTES)
                    .put("maxWallpaperItems", WALLPAPER_MAX_ITEMS)
                    .put("minWallpaperIntervalMs", WALLPAPER_MIN_INTERVAL_MS)
                    .put("maxWallpaperIntervalMs", WALLPAPER_MAX_INTERVAL_MS)
                    .put("defaultWallpaperIntervalMs", WALLPAPER_DEFAULT_INTERVAL_MS)
                    // Legacy page aliases. Never widen these to the wallpaper limits.
                    .put("keepFreeBytes", OfficialMediaDownloader.KEEP_FREE_BYTES)
                    .put("maxFileBytes", PolicyVideoValidation.MAX_FILE_BYTES)
                    .put("maxUploadBytes", QuizIntroVideo.MAX_UPLOAD_BYTES)
                    .put("maxImageBytes", QuizIntroVideo.MAX_IMAGE_BYTES)
                    .put("maxDurationMs", PolicyVideoValidation.MAX_DURATION_MS),
            )
    }

    /** Whether video sound is enabled and some item in the active member's rotation can supply it. */
    fun lockSound(context: Context): Boolean {
        val subject = readSubject(context)
        if (subject is PolicyMediaSubject.Unavailable) return false
        return lockSoundPreference(context, subject.storageKey) &&
            lockSelectionFor(context, subject.storageKey).items.any { it.source.hasAudio }
    }

    /** The member's stored switch, independent of whether the current item has audio. */
    fun lockSoundPreference(context: Context): Boolean {
        val subject = readSubject(context)
        if (subject is PolicyMediaSubject.Unavailable) return false
        return lockSoundPreference(context, subject.storageKey)
    }

    internal fun lockSoundPreference(context: Context, memberId: String?): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(memberKey(LOCK_SOUND_KEY, memberId), true)

    /**
     * The parent page's master wallpaper-sound switch. It enables both the video's own
     * soundtrack and the background music. Turning it on requires either a selected video with
     * a decodable audio track or a selected background track; the caller maps `false` to
     * `MEDIA_SOUND_UNAVAILABLE`.
     */
    fun setLockSound(context: Context, enabled: Boolean): Boolean {
        val subject = writeSubject(context)
        if (subject !is WriteSubject.Ready) return false
        return setLockSound(context, enabled, subject.id)
    }

    internal fun setLockSound(context: Context, enabled: Boolean, memberId: String?): Boolean {
        if (enabled &&
            lockSelectionFor(context, memberId).items.none { it.source.hasAudio } &&
            lockAudioFor(context, memberId) == null
        ) {
            return false
        }
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(memberKey(LOCK_SOUND_KEY, memberId), enabled)
            .commit()
    }

    /**
     * The active member's background-music track. It plays under the child wallpaper rotation
     * while the master wallpaper-sound preference is on; [lockSound] only reports the video
     * soundtrack's own availability.
     */
    fun lockAudio(context: Context): PolicyAudioEntry? {
        val subject = readSubject(context)
        if (subject is PolicyMediaSubject.Unavailable) return null
        return lockAudioFor(context, subject.storageKey)
    }

    internal fun lockAudioFor(context: Context, memberId: String?): PolicyAudioEntry? {
        val id = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(memberKey(LOCK_AUDIO_KEY, memberId), null)
            ?.trim()
            .orEmpty()
        if (id.isEmpty()) return null
        return PolicyAudioLibrary.entry(context, id)
    }

    /** Selects one local track for the active member; an empty id removes the background music. */
    fun selectLockAudio(context: Context, id: String?): EditResult {
        val subject = writeSubject(context)
        if (subject !is WriteSubject.Ready) return EditResult.SubjectUnavailable
        return selectLockAudioFor(context, id, subject.id)
    }

    internal fun selectLockAudioFor(
        context: Context,
        id: String?,
        memberId: String?,
    ): EditResult {
        val target = id?.trim().orEmpty()
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        val key = memberKey(LOCK_AUDIO_KEY, memberId)
        if (target.isEmpty()) {
            editor.remove(key)
        } else {
            if (!PolicyAudioLibrary.isAudioId(target)) return EditResult.NotFound
            if (PolicyAudioLibrary.entry(context, target) == null) return EditResult.NotFound
            editor.putString(key, target)
        }
        return if (editor.commit()) EditResult.Ok else EditResult.DeleteFailed
    }

    /**
     * Deletes a track from the shared library and clears every member's selection that points
     * at it. The selection is cleared first so a failed file delete can be rolled back without
     * leaving a role pointing at a half-deleted directory.
     */
    fun deleteLockAudio(context: Context, id: String): EditResult {
        val target = id.trim()
        if (!PolicyAudioLibrary.isAudioId(target)) return EditResult.NotFound
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val selected = mutableMapOf<String, String>()
        val quizAudioEnabled = mutableMapOf<String, Boolean>()
        val editor = prefs.edit()
        prefs.all.forEach { (key, value) ->
            if (isAudioSelectionKey(key) && value == target) {
                selected[key] = target
                editor.remove(key)
                // A quiz intro whose custom audio was deleted must come back with the switch
                // off; the visual then falls back to its own soundtrack or silence.
                if (isQuizAudioKey(key)) {
                    val suffix = key.removePrefix(QUIZ_AUDIO_KEY)
                    val enabledKey = QUIZ_AUDIO_ENABLED_KEY + suffix
                    if (prefs.contains(enabledKey)) {
                        quizAudioEnabled[enabledKey] = prefs.getBoolean(enabledKey, false)
                    }
                    editor.remove(enabledKey)
                }
            }
        }
        val exists = PolicyAudioLibrary.entry(context, target) != null
        if (!exists && selected.isEmpty()) return EditResult.NotFound
        if (!editor.commit()) return EditResult.DeleteFailed
        val deleted = if (!exists) {
            true
        } else if (PolicyAudioLibrary.isOfficialId(target)) {
            // Delete only the downloaded copy; the cloud catalogue is read-only and stays
            // available to another member or a later re-download.
            OfficialAudioDownloader.forget(target)
            OfficialAudioStore.delete(context, target)
        } else {
            PolicyAudioLibrary.delete(context, target)
        }
        if (!deleted) {
            val restore = prefs.edit()
            selected.keys.forEach { restore.putString(it, target) }
            quizAudioEnabled.forEach { (key, value) -> restore.putBoolean(key, value) }
            restore.commit()
            return EditResult.DeleteFailed
        }
        return EditResult.Ok
    }

    /**
     * Deletes a track for one subject only. The subject's background-music, quiz-audio and
     * dictation selections are cleared; other subjects keep theirs. Removing a dictation SFX
     * falls back to the bundled sound and removing a dictation track means "no music" — never
     * another child's selection. The shared file is removed only when no other subject still
     * selects it.
     */
    internal fun deleteAudioForSubject(
        context: Context,
        subject: PolicyMediaSubject,
        id: String,
    ): EditResult {
        if (subject is PolicyMediaSubject.Unavailable) return EditResult.SubjectUnavailable
        val target = id.trim()
        if (!PolicyAudioLibrary.isAudioId(target)) return EditResult.NotFound
        prepareSubject(context, subject)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = subject.storageKey
        val backgroundKey = memberKey(LOCK_AUDIO_KEY, key)
        val quizKey = memberKey(QUIZ_AUDIO_KEY, key)
        val quizEnabledKey = memberKey(QUIZ_AUDIO_ENABLED_KEY, key)
        val dictationSfxKey = memberKey(DICTATION_SFX_KEY, key)
        val dictationMusicKey = memberKey(DICTATION_MUSIC_KEY, key)
        val ownKeys = setOf(
            backgroundKey,
            quizKey,
            quizEnabledKey,
            dictationSfxKey,
            dictationMusicKey,
        )

        val selected = mutableMapOf<String, String>()
        val quizAudioEnabled = mutableMapOf<String, Boolean>()
        val editor = prefs.edit()
        if (prefs.getString(backgroundKey, null) == target) {
            selected[backgroundKey] = target
            editor.remove(backgroundKey)
        }
        if (prefs.getString(quizKey, null) == target) {
            selected[quizKey] = target
            editor.remove(quizKey)
            // A quiz intro whose custom audio was deleted must come back with the switch off;
            // the visual then falls back to its own soundtrack or silence.
            if (prefs.contains(quizEnabledKey)) {
                quizAudioEnabled[quizEnabledKey] = prefs.getBoolean(quizEnabledKey, false)
            }
            editor.remove(quizEnabledKey)
        }
        if (prefs.getString(dictationSfxKey, null) == target) {
            selected[dictationSfxKey] = target
            editor.remove(dictationSfxKey)
        }
        if (prefs.getString(dictationMusicKey, null) == target) {
            selected[dictationMusicKey] = target
            editor.remove(dictationMusicKey)
        }
        val exists = PolicyAudioLibrary.entry(context, target) != null
        if (!exists && selected.isEmpty()) return EditResult.NotFound
        if (!editor.commit()) return EditResult.DeleteFailed
        if (audioReferencedByOtherSubject(prefs, target, ownKeys)) return EditResult.Ok
        val deleted = if (!exists) {
            true
        } else if (PolicyAudioLibrary.isOfficialId(target)) {
            // Delete only the downloaded copy; the cloud catalogue is read-only and stays
            // available to another member or a later re-download.
            OfficialAudioDownloader.forget(target)
            OfficialAudioStore.delete(context, target)
        } else {
            PolicyAudioLibrary.delete(context, target)
        }
        if (!deleted) {
            val restore = prefs.edit()
            selected.forEach { (selectionKey, value) -> restore.putString(selectionKey, value) }
            quizAudioEnabled.forEach { (enabledKey, value) -> restore.putBoolean(enabledKey, value) }
            restore.commit()
            return EditResult.DeleteFailed
        }
        return EditResult.Ok
    }

    private fun audioReferencedByOtherSubject(
        prefs: SharedPreferences,
        id: String,
        ownKeys: Set<String>,
    ): Boolean = prefs.all.any { (key, value) ->
        key !in ownKeys && isAudioSelectionKey(key) && value == id
    }

    /** The picker's cloud rows, with the same download/verification state as a wallpaper. */
    private fun audioRolesJson(
        id: String,
        background: PolicyAudioEntry?,
        quiz: PolicyAudioEntry?,
        dictationSfxId: String? = null,
        dictationMusicId: String? = null,
    ): JSONArray = JSONArray().apply {
        if (id == background?.id) put("lock")
        if (id == quiz?.id) put("quiz")
        if (id == dictationSfxId) put("dictation-sfx")
        if (id == dictationMusicId) put("dictation-music")
    }

    private fun audioCloudJson(
        track: OfficialAudioTrack,
        local: OfficialAudioLocal?,
        selected: PolicyAudioEntry?,
        quizSelected: PolicyAudioEntry?,
        dictationSfxId: String? = null,
        dictationMusicId: String? = null,
    ): JSONObject {
        val progress = OfficialAudioDownloader.progress(track.id)
        val state = when {
            progress?.state == OfficialAudioDownloader.STATE_DOWNLOADING -> "DOWNLOADING"
            progress?.state == OfficialAudioDownloader.STATE_VERIFYING -> "VERIFYING"
            progress?.state == OfficialAudioDownloader.STATE_FAILED -> "FAILED"
            local == null -> "NOT_DOWNLOADED"
            local.track.sha256 == track.sha256 -> "READY"
            else -> "UPDATE_AVAILABLE"
        }
        val ready = state == "READY"
        val bytes = local?.track?.bytes ?: track.bytes
        return JSONObject()
            .put("id", track.id)
            .put("source", PolicyAudioEntry.SOURCE_OFFICIAL)
            .put("kind", track.kind)
            .put("pitched", track.pitched)
            .put("bpm", track.bpm ?: JSONObject.NULL)
            .put("name", track.name)
            .put("nameEn", track.nameEn)
            .put("artist", track.artist ?: JSONObject.NULL)
            .put("license", track.license)
            .put("sourceUrl", track.sourceUrl ?: JSONObject.NULL)
            .put("sizeBytes", bytes)
            .put("durationMs", local?.track?.durationMs ?: track.durationMs)
            .put("downloaded", ready)
            .put("downloadedAt", (local?.downloadedAtMs ?: 0L) / 1000L)
            .put("state", state)
            .put("selected", track.id == selected?.id)
            .put("quizSelected", track.id == quizSelected?.id)
            .put(
                "roles",
                audioRolesJson(
                    track.id,
                    selected,
                    quizSelected,
                    dictationSfxId,
                    dictationMusicId,
                ),
            )
            .put(
                "download",
                progress?.toJson() ?: JSONObject()
                    .put("state", state)
                    .put("bytes", if (ready) bytes else 0L)
                    .put("totalBytes", track.bytes)
                    .put("percent", if (ready) 100 else 0)
                    .put("error", JSONObject.NULL),
            )
    }

    /**
     * The prototype pack as a normal selectable `keyboard-sfx` entry. `source=local` makes
     * the parent page treat it as already playable; it is not removable from the page
     * because its files live in the app's external test directory, not in the audio
     * library. Its bundled whole-song preview is a public UI asset, so the page can play
     * it directly without waiting for an editor ticket.
     */
    private fun localPackAudioJson(
        pack: DictationSequencePack,
        selected: PolicyAudioEntry?,
        quizSelected: PolicyAudioEntry?,
        dictationSfxId: String?,
        dictationMusicId: String?,
    ): JSONObject = JSONObject()
        .put("id", pack.id)
        .put("source", "local")
        .put("kind", PolicyAudioKind.KEYBOARD_SFX)
        .put("pitched", false)
        .put("bpm", JSONObject.NULL)
        .put("name", pack.name)
        .put("nameEn", pack.name)
        .put("artist", JSONObject.NULL)
        .put("license", "local-prototype")
        .put("sourceUrl", JSONObject.NULL)
        .put("sizeBytes", pack.totalBytes)
        .put("durationMs", pack.durationMs)
        .put("downloaded", true)
        .put("downloadedAt", 0L)
        .put("state", "READY")
        .put("selected", false)
        .put("quizSelected", false)
        .put("deletable", false)
        .put("segments", pack.segments.size)
        .put(
            "previewUrl",
            if (pack.preview != null) "dictation-preview.mp3" else JSONObject.NULL,
        )
        .put(
            "roles",
            audioRolesJson(
                pack.id,
                selected,
                quizSelected,
                dictationSfxId,
                dictationMusicId,
            ),
        )
        .put(
            "download",
            JSONObject()
                .put("state", "READY")
                .put("bytes", pack.totalBytes)
                .put("totalBytes", pack.totalBytes)
                .put("percent", 100)
                .put("error", JSONObject.NULL),
        )

    /**
     * The cloud address of an official film, exposed only so the parent page can preview it
     * before downloading. The TV's players never consume this; they resolve [PolicyVideoSource]
     * from the local library instead.
     */
    private fun previewPlayUrl(item: LibraryItem): String? {
        if (item.kind != PolicyMediaKind.VIDEO) return null
        return item.catalog?.url ?: item.local?.item?.url
    }

    /** A complete local file the parent page may stream, with the type its bytes have. */
    data class PlaybackFile(val file: File, val mime: String)

    /**
     * Resolves a parent-page media id to a published file on this TV. Download directories are
     * only handed out by [OfficialMediaStore] once complete, and a local upload goes through the
     * same info.json check, so a half-written file is never served.
     */
    fun playbackFile(context: Context, id: String): PlaybackFile? = when {
        officialIdPattern.matches(id) -> OfficialMediaStore.read(context, id)?.let { local ->
            PlaybackFile(local.file, mimeOf(local.item.kind))
        }
        localIdPattern.matches(id) -> QuizIntroVideo.find(context, id)?.let { entry ->
            PlaybackFile(entry.file, mimeOf(entry.kind))
        }
        else -> null
    }?.takeIf { it.file.isFile && it.file.length() > 0L }

    private fun mimeOf(kind: PolicyMediaKind): String =
        if (kind == PolicyMediaKind.IMAGE) "image/jpeg" else "video/mp4"

    /** The cached cover of a local upload or downloaded official film, for the poster route. */
    fun poster(context: Context, id: String): ByteArray? {
        val file = when {
            officialIdPattern.matches(id) -> OfficialMediaStore.read(context, id)?.poster
            localIdPattern.matches(id) -> QuizIntroVideo.posterOf(context, id)
            else -> null
        } ?: return null
        // A picture is its own cover, so this route serves full-frame JPEGs as well as the much
        // smaller video poster. The page still fetches it with the editor header and blobs it.
        if (file.length() !in 1..PolicyImageValidation.MAX_STORED_BYTES) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        return bytes.takeIf(PolicyVideoValidation::isJpeg)
    }

    internal fun roleId(context: Context, role: PolicyVideoRole, memberId: String?): String? {
        val id = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(memberKey(role.prefKey, memberId), null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        return id.takeIf {
            officialIdPattern.matches(it) || localIdPattern.matches(it)
        }
    }

    private fun isPlayable(context: Context, id: String): Boolean = when {
        officialIdPattern.matches(id) -> OfficialMediaStore.read(context, id) != null
        localIdPattern.matches(id) -> QuizIntroVideo.all(context).any { it.id == id }
        else -> false
    }

    /**
     * Local covers are served by the same-origin poster endpoint, not embedded in every
     * snapshot: a 50 KB JPEG becomes ~67 KB of base64, and the page polls during a download.
     * The page fetches the image with the editor header and turns it into a blob URL.
     */
    private fun posterRoute(id: String, file: File?): String? {
        if (file == null || !file.isFile) return null
        if (file.length() !in 1..PolicyImageValidation.MAX_STORED_BYTES) return null
        return "/api/parent/media/poster?id=" + Uri.encode(id)
    }
}
