package com.acplus.tv.phone.compat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.acplus.tv.system.DiagLog

/**
 * Keeps the vendor super-power-save tile out of the quick-settings panel.
 *
 * Every skin in scope is an AOSP fork that persists its quick-settings list in
 * [SETTING_KEY]. Removing a tile's token there removes the live tile immediately (measured on
 * ColorOS 14, OPPO Pad, 2026-12-06). The quick-settings editor can add the tile back, so
 * [GuardForegroundService] re-applies this on every change and on a periodic sweep.
 *
 * Matching is semantic on purpose, because the vendors name the same feature differently:
 * - ColorOS / Realme UI / OxygenOS use `superpowersave` (measured).
 * - EMUI's QSTileHost maps `superpower` to SuperPowerModeTile (decompiled); MagicOS inherits
 *   that lineage. `super_power_mode` is accepted for newer builds.
 * - HyperOS and OriginOS/Funtouch are AOSP forks too; a token that combines super/ultra/extreme
 *   with power/battery and saving is matched even though the exact string was not measured.
 *
 * Only the super/ultra mode is targeted. The normal power-save tiles (`powersave`, `powersaver`,
 * `saver`, `battery`, `datasaver`) never match and are preserved.
 *
 * Android 14 annotates the key `@Readable(maxTargetSdk = 33)`: both the Settings helper and
 * SettingsProvider reject callers targeting 34+ (only system, platform-signed and test-only apps
 * are exempt). The phone flavor therefore targets 33 in app/build.gradle.kts. Reads go straight
 * to the settings provider so the read-back after a write is not served from the framework cache.
 * Writes have no such restriction and still use the normal WRITE_SECURE_SETTINGS-protected write.
 */
object QsTileGuard {
    const val SETTING_KEY = "sysui_qs_tiles"

    private const val TAG = "QsTileGuard"
    private const val DEFAULT_TOKEN = "default"

    /**
     * Huawei's QSTileHost.loadTileSpecs expands a literal `default` token from this
     * Settings.System key (or from a resource when the key is empty). Reading the key lets the
     * guard inspect the effective list; it is never written.
     */
    private const val HUAWEI_DEFAULT_KEY = "def_cust_tile"

    private const val PREFS = "qs_tile_guard"
    private const val PREF_REMOVED_ONCE = "removed_once"
    private const val PREF_LAST_TOKENS = "last_removed_tokens"

    /** Normalized aliases that do not carry a `sav` fragment and therefore need an exact match. */
    private val EXACT_NORMALIZED = setOf(
        "superpowersave", // ColorOS 14 (OPPO Pad, measured 2026-12-06)
        "superpower", // EMUI / MagicOS SuperPowerModeTile
        "superpowermode", // newer Huawei naming around HWSYSTEMMANAGER_START_SUPER_POWERMODE
    )

    @Volatile
    private var warnedNoPermission = false

    @Volatile
    private var lastFailure: String? = null

    fun isSuperPowerSaveToken(token: String): Boolean {
        val raw = token.trim().lowercase()
        if (raw.isEmpty() || raw == DEFAULT_TOKEN) return false
        val normalized = raw.filter { it.isLetterOrDigit() }
        if (normalized.isEmpty()) return false
        if (normalized in EXACT_NORMALIZED) return true
        val effort = normalized.contains("super") ||
            normalized.contains("ultra") ||
            normalized.contains("extreme")
        val power = normalized.contains("power") || normalized.contains("battery")
        val saving = normalized.contains("sav")
        return effort && power && saving
    }

    fun matchingTokens(value: String): List<String> =
        value.split(',').map { it.trim() }.filter { isSuperPowerSaveToken(it) }

    /** The original tokens minus every matching one, or null when nothing changed. */
    fun strip(value: String): String? {
        val tokens = value.split(',')
        if (tokens.none { isSuperPowerSaveToken(it) }) return null
        return tokens.filterNot { isSuperPowerSaveToken(it) }.joinToString(",")
    }

    /**
     * Expands a literal `default` token with the same list Huawei's QSTileHost would use.
     * Returns null when the value has no default token, or when the defaults are unavailable;
     * the latter is unknown state, never "there is no tile".
     */
    internal fun expandDefaultTokens(value: String, defaults: String?): String? {
        val tokens = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (!tokens.contains(DEFAULT_TOKEN)) return null
        if (defaults.isNullOrBlank()) return null
        val defaultTokens = defaults.split(',').map { it.trim() }
            .filter { it.isNotEmpty() && it != DEFAULT_TOKEN }
        return tokens.flatMap { if (it == DEFAULT_TOKEN) defaultTokens else listOf(it) }
            .joinToString(",")
    }

    /**
     * The raw stored list and the tokens that are actually effective. [tokens] is null when the
     * list contains `default` but the defaults cannot be read.
     */
    data class StoredList(val raw: String, val tokens: List<String>?)

    /** Outcome of one settings-provider query; [Absent] means the row does not exist. */
    internal sealed class SettingRead {
        data class Value(val value: String?) : SettingRead()
        object Absent : SettingRead()
        data class Failed(val reason: String) : SettingRead()
    }

    /**
     * Reads one settings row through the provider. The phone flavor targets 33 because Android
     * 14's `@Readable(maxTargetSdk = 33)` annotation on `sysui_qs_tiles` otherwise makes the
     * provider reject the read; querying directly keeps the read-back after a write out of the
     * framework's settings cache.
     */
    internal fun readSetting(context: Context, uri: Uri, name: String): SettingRead = try {
        context.contentResolver.query(
            uri,
            arrayOf(Settings.NameValueTable.NAME, Settings.NameValueTable.VALUE),
            "${Settings.NameValueTable.NAME}=?",
            arrayOf(name),
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) {
                SettingRead.Absent
            } else {
                val valueIndex = cursor.getColumnIndex(Settings.NameValueTable.VALUE)
                if (valueIndex < 0) {
                    SettingRead.Failed("settings provider returned no value column")
                } else {
                    SettingRead.Value(cursor.getString(valueIndex))
                }
            }
        } ?: SettingRead.Failed("settings provider returned no cursor")
    } catch (e: Exception) {
        SettingRead.Failed("${e.javaClass.simpleName}: ${e.message}")
    }

    fun readList(context: Context): StoredList? {
        val raw = when (val read = readSetting(context, Settings.Secure.CONTENT_URI, SETTING_KEY)) {
            is SettingRead.Value -> read.value
            SettingRead.Absent -> null
            is SettingRead.Failed -> {
                Log.e(TAG, "could not read $SETTING_KEY: ${read.reason}")
                return null
            }
        }
        if (raw.isNullOrBlank()) {
            Log.w(TAG, "$SETTING_KEY is empty; the effective default list cannot be inspected")
            return null
        }
        if (!raw.split(',').any { it.trim() == DEFAULT_TOKEN }) {
            return StoredList(raw, splitTokens(raw))
        }
        val defaults = when (
            val read = readSetting(context, Settings.System.CONTENT_URI, HUAWEI_DEFAULT_KEY)
        ) {
            is SettingRead.Value -> read.value
            SettingRead.Absent -> null
            is SettingRead.Failed -> {
                Log.e(TAG, "could not read $HUAWEI_DEFAULT_KEY: ${read.reason}")
                null
            }
        }
        val expanded = expandDefaultTokens(raw, defaults)
        if (expanded == null) {
            Log.w(TAG, "$SETTING_KEY contains '$DEFAULT_TOKEN' and $HUAWEI_DEFAULT_KEY is unavailable")
            return StoredList(raw, null)
        }
        return StoredList(raw, splitTokens(expanded))
    }

    fun isPermissionGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Removes every matching token and verifies the result by reading it back. The write is a
     * normal Settings.Secure write, so it needs WRITE_SECURE_SETTINGS (granted over ADB by
     * tools/install_phone.sh). No package is hidden or disabled.
     */
    fun enforce(context: Context, source: String): EnforceResult {
        if (!isPermissionGranted(context)) {
            if (!warnedNoPermission) {
                warnedNoPermission = true
                Log.w(TAG, "WRITE_SECURE_SETTINGS is not granted; the tile guard stays inactive")
            }
            return EnforceResult(changed = false, tokens = emptyList(), failure = "no-permission")
        }
        val stored = readList(context)
            ?: return EnforceResult(changed = false, tokens = emptyList(), failure = "list-unreadable")
        val tokens = stored.tokens ?: run {
            noteFailure("defaults-unknown", "$SETTING_KEY depends on unknown defaults; no write")
            return EnforceResult(changed = false, tokens = emptyList(), failure = "defaults-unknown")
        }
        val matches = tokens.filter { isSuperPowerSaveToken(it) }
        if (matches.isEmpty()) {
            lastFailure = null
            return EnforceResult(changed = false, tokens = emptyList(), failure = null)
        }
        val cleaned = tokens.filterNot { isSuperPowerSaveToken(it) }.joinToString(",")
        val wrote = try {
            Settings.Secure.putString(context.contentResolver, SETTING_KEY, cleaned)
        } catch (e: Exception) {
            noteFailure("write-failed", "could not write $SETTING_KEY: ${e.message}")
            return EnforceResult(changed = false, tokens = matches, failure = "write-failed")
        }
        if (!wrote) {
            noteFailure("write-rejected", "the settings provider rejected the $SETTING_KEY write")
            return EnforceResult(changed = false, tokens = matches, failure = "write-rejected")
        }
        val after = when (val read = readSetting(context, Settings.Secure.CONTENT_URI, SETTING_KEY)) {
            is SettingRead.Value -> read.value
            SettingRead.Absent -> ""
            is SettingRead.Failed -> {
                noteFailure("readback-failed", "could not read $SETTING_KEY back: ${read.reason}")
                return EnforceResult(changed = false, tokens = matches, failure = "readback-failed")
            }
        }
        val remaining = matchingTokens(after ?: "")
        if (remaining.isNotEmpty()) {
            noteFailure("readback-mismatch", "tokens ${remaining.joinToString(",")} survived the write")
            return EnforceResult(changed = false, tokens = remaining, failure = "readback-mismatch")
        }
        lastFailure = null
        rememberRemoval(context, matches)
        DiagLog.i("QS super-power-save tile removed source=$source tokens=${matches.joinToString(",")}")
        return EnforceResult(changed = true, tokens = matches, failure = null)
    }

    fun removedBefore(context: Context): Boolean = prefs(context).getBoolean(PREF_REMOVED_ONCE, false)

    fun removedTokens(context: Context): Set<String> =
        prefs(context).getStringSet(PREF_LAST_TOKENS, emptySet()) ?: emptySet()

    private fun splitTokens(value: String): List<String> =
        value.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun rememberRemoval(context: Context, tokens: List<String>) {
        prefs(context).edit()
            .putBoolean(PREF_REMOVED_ONCE, true)
            .putStringSet(PREF_LAST_TOKENS, tokens.toSet())
            .apply()
    }

    /** Logs a persistent failure once instead of every sweep, and resets on recovery. */
    private fun noteFailure(key: String, message: String) {
        if (lastFailure == key) return
        lastFailure = key
        Log.w(TAG, message)
    }

    data class EnforceResult(val changed: Boolean, val tokens: List<String>, val failure: String?)
}