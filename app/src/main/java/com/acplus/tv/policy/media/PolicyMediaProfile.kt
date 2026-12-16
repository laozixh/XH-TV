package com.acplus.tv.policy.media

import com.acplus.tv.BuildConfig
import com.acplus.tv.ProductTraits

/**
 * The single place that knows which frame the policy media targets.
 *
 * The TV build keeps the landscape 1920x1080 / 16:9 frame and the TV catalogue manifest. The
 * phone product flavor is portrait only: official media and local uploads are 9:16, posters are
 * 540x960 and the catalogue comes from [BuildConfig.TV_MEDIA_CATALOG_PORTRAIT_URL].
 *
 * There is no fallback between the two profiles: a portrait build without a valid HTTPS portrait
 * manifest fails explicitly on first use instead of silently loading the TV catalogue.
 */
object PolicyMediaProfile {

    /** Tolerance for the stored / reported frame ratio against [aspectRatio]. */
    const val ASPECT_TOLERANCE = 0.03

    /** True for the phone product flavor; the TV flavor stays landscape. */
    val isPortrait: Boolean = ProductTraits.isPhone

    /** Backend custom-wallpaper / theme orientation this build consumes. */
    val direction: String = if (isPortrait) "portrait" else "landscape"

    /** Exact size of a stored policy picture; local uploads are normalized to it. */
    val imageWidth: Int = if (isPortrait) 1080 else 1920
    val imageHeight: Int = if (isPortrait) 1920 else 1080

    /** Largest accepted video frame; local and official files must not exceed it. */
    val maxVideoWidth: Int = imageWidth
    val maxVideoHeight: Int = imageHeight

    /** Poster size for video cards; same orientation as the frame. */
    val posterWidth: Int = if (isPortrait) 540 else 960
    val posterHeight: Int = if (isPortrait) 960 else 540

    /** Width / height of the stored frame. */
    val aspectRatio: Double
        get() = imageWidth.toDouble() / imageHeight

    /**
     * Catalogue manifest for this profile.
     *
     * The phone build reads its own portrait catalogue and never the TV one. A blank value
     * disables the catalogue (public-snapshot / debug builds); a phone release cannot ship
     * blank because `app/build.gradle.kts` fails the task graph without the URL. A non-blank
     * value must still be absolute HTTPS here, so a bad URL fails loudly on first use. The TV
     * value may stay empty in a community build (the parent center then offers local uploads
     * only), matching the field's documented behaviour before this profile existed.
     */
    val manifestUrl: String by lazy {
        if (isPortrait) {
            val raw = BuildConfig.TV_MEDIA_CATALOG_PORTRAIT_URL.trim()
            if (raw.isNotEmpty()) {
                check(raw.startsWith("https://")) {
                    "policy media manifest for portrait must be an absolute HTTPS URL"
                }
            }
            raw
        } else {
            BuildConfig.TV_MEDIA_CATALOG_URL.trim()
        }
    }
}