package com.acplus.tv.policy

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the owner's own ("My videos") Aerial wallpaper on the parent desktop plays its own
 * soundtrack. Switched on the phone's Personalize page, right under "Keep playing"; device-wide
 * and local only. It never applies to the child desktop, the force lock or any screensaver.
 * Default on, as the child wallpaper's sound switch is.
 */
object ParentWallpaperSoundSettings {
    private const val PREFS = "policy_parent_wallpaper"
    private const val KEY_SOUND = "sound"

    private var prefs: SharedPreferences? = null

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** Called from PolicyProduct before Home builds its first wallpaper. */
    fun install(context: Context) {
        if (prefs != null) return
        val loaded = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = loaded
        _enabled.value = loaded.getBoolean(KEY_SOUND, true)
    }

    fun isEnabled(): Boolean = _enabled.value

    fun setEnabled(enabled: Boolean): Boolean {
        val loaded = prefs ?: return false
        val stored = runCatching {
            loaded.edit().putBoolean(KEY_SOUND, enabled).commit()
        }.getOrDefault(false)
        if (!stored) return false
        _enabled.value = enabled
        return true
    }

    /** Test seam: forget the singleton and optionally clear its storage. */
    internal fun resetForTest(clearStorage: Boolean = true) {
        if (clearStorage) prefs?.edit()?.clear()?.commit()
        prefs = null
        _enabled.value = true
    }
}
