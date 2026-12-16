package com.acplus.tv.phone.compat

/**
 * A ROM family and its major version parsed from a build string.
 *
 * [UNKNOWN] is a legal value. The catalog never guesses a version or falls back to "the closest
 * known one": an unrecognised build simply has no version, and the vendor's base routes are used.
 */
data class VendorVersion(
    val family: String?,
    val major: Int?,
    val raw: String,
) {
    val isKnown: Boolean get() = family != null

    companion object {
        val UNKNOWN = VendorVersion(family = null, major = null, raw = "")

        private val FAMILIES = mapOf(
            "miui" to "MIUI",
            "hyperos" to "HyperOS",
            "coloros" to "ColorOS",
            "oxygenos" to "OxygenOS",
            "originos" to "OriginOS",
            "funtouch" to "Funtouch",
            "magicos" to "MagicOS",
            "emui" to "EMUI",
            "harmonyos" to "HarmonyOS",
            "one ui" to "One UI",
            "zui" to "ZUI",
        )

        private val PATTERN = Regex(
            "\\b(MIUI|HyperOS|ColorOS|OxygenOS|OriginOS|Funtouch|MagicOS|EMUI|HarmonyOS|One UI|ZUI)\\s*(\\d+(?:\\.\\d+)*)?",
            RegexOption.IGNORE_CASE,
        )

        fun parse(raw: String?): VendorVersion {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return UNKNOWN
            val match = PATTERN.find(text) ?: return VendorVersion(null, null, text)
            val family = FAMILIES[match.groupValues[1].lowercase()] ?: return VendorVersion(null, null, text)
            val major = match.groupValues[2]
                .substringBefore('.')
                .toIntOrNull()
            return VendorVersion(family, major, text)
        }
    }
}