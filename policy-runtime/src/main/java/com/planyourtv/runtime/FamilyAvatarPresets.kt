package com.planyourtv.runtime

/**
 * Built-in family portraits shared by the TV, the phone shell and the parent-center Web page.
 *
 * Only IDs live here: the drawables stay in each shell's resources. The retired animal presets
 * stay readable so a stored roster keeps resolving; the next profile save writes the canonical
 * portrait ID.
 */
object FamilyAvatarPresets {
    /** Default portrait for a new member. */
    const val DEFAULT_PRESET = "boy"

    val PRESETS: Set<String> = linkedSetOf(
        "dad", "mom", "grandpa", "grandma", "boy", "girl",
    )

    private val LEGACY_PRESETS = mapOf(
        "rabbit" to "boy",
        "fox" to "girl",
        "bear" to "dad",
        "panda" to "mom",
    )

    /** Returns the canonical portrait ID, or null for an unknown value. */
    fun resolve(preset: String?): String? {
        val key = preset?.trim()?.lowercase().orEmpty()
        return when {
            key in PRESETS -> key
            key in LEGACY_PRESETS -> LEGACY_PRESETS[key]
            else -> null
        }
    }

    fun canonical(preset: String?): String = resolve(preset) ?: DEFAULT_PRESET
}