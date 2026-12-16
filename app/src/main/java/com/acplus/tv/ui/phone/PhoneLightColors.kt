package com.acplus.tv.ui.phone

import androidx.compose.ui.graphics.Color

/**
 * The light palette shared by the phone-only full pages (parent center, status check).
 *
 * The values match the `up_*` colors of the uninstall-protection screen
 * (`res/values/colors.xml`), so every Android-style phone page reads as one system.
 */
internal object PhoneLightColors {
    val Background = Color(0xFFF2F2F5)
    val Card = Color.White
    val Ink = Color(0xFF1A1A1A)
    val Secondary = Color(0xFF7A7A7A)
    val Accent = Color(0xFF0A84FF)
    val Danger = Color(0xFFD93A2B)
    val Success = Color(0xFF1E8E3E)
    val Warning = Color(0xFFB26A00)
    val Divider = Color(0xFFE5E5EA)
    val TrackOn = Color(0xFF30D158)
    val TrackOff = Color(0xFFD8D8DE)
    val Knob = Color.White
    val SelectedTint = Color(0x140A84FF)
    val Tile = Color(0xFFF2F2F5)
}