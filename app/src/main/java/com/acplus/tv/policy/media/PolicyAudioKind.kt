package com.acplus.tv.policy.media

import org.json.JSONObject

/**
 * What an audio asset is for.
 *
 * The official catalogue used to contain only wallpaper background music; the dictation feature
 * adds two more roles. The wire value is persisted in the manifest, in every downloaded
 * `info.json` and in the web snapshot, so these strings are a compatibility contract.
 * Older entries without a `kind` are wallpaper music and stay valid.
 */
object PolicyAudioKind {
    const val WALLPAPER = "wallpaper"
    const val KEYBOARD_SFX = "keyboard-sfx"
    const val KEYBOARD_MUSIC = "keyboard-music"

    val ALL = setOf(WALLPAPER, KEYBOARD_SFX, KEYBOARD_MUSIC)
}

internal data class PolicyAudioFields(
    val kind: String,
    val pitched: Boolean,
    val bpm: Int?,
)

/**
 * Reads `kind` / `pitched` / `bpm` from an untrusted manifest entry or a local `info.json`.
 *
 * Absent `kind` means wallpaper (every pre-dictation entry). A field that belongs to another
 * kind, a value of the wrong JSON type, or an out-of-range BPM is a publishing error and
 * returns null, so the whole entry is rejected instead of being guessed.
 */
internal fun parsePolicyAudioFields(root: JSONObject): PolicyAudioFields? {
    val kindValue = root.opt("kind")
    val kind = when {
        kindValue == null || kindValue == JSONObject.NULL -> PolicyAudioKind.WALLPAPER
        kindValue is String && kindValue in PolicyAudioKind.ALL -> kindValue
        else -> return null
    }
    val pitched = when {
        kind == PolicyAudioKind.KEYBOARD_SFX -> when {
            !root.has("pitched") || root.opt("pitched") == JSONObject.NULL -> false
            else -> root.opt("pitched") as? Boolean ?: return null
        }
        root.has("pitched") && root.opt("pitched") != JSONObject.NULL -> return null
        else -> false
    }
    val bpm = when {
        kind == PolicyAudioKind.KEYBOARD_MUSIC -> {
            if (!root.has("bpm") || root.opt("bpm") == JSONObject.NULL) {
                null
            } else {
                val number = root.opt("bpm") as? Number ?: return null
                val value = number.toInt()
                if (number.toDouble() != value.toDouble() || value !in 40..220) return null
                value
            }
        }
        root.has("bpm") && root.opt("bpm") != JSONObject.NULL -> return null
        else -> null
    }
    return PolicyAudioFields(kind, pitched, bpm)
}
