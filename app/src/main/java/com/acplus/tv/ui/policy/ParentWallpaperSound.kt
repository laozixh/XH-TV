package com.acplus.tv.ui.policy

import androidx.compose.runtime.compositionLocalOf

/**
 * Whether the Aerial "My videos" wallpaper under the parent desktop may play its own
 * soundtrack. Defaults to silent: only [PolicyHomeGate] provides the parent switch, so the
 * child lock desktop, the force lock and every other caller stay silent unless they opt in.
 */
internal val LocalParentWallpaperSound = compositionLocalOf { false }
