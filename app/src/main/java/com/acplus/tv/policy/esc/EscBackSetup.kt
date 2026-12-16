package com.acplus.tv.policy.esc

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.acplus.tv.ProductTraits

/**
 * Turns the keyboard Escape service on next to Home Guard, not instead of it.
 *
 * Home Guard enables itself from GuardSetup, an Aerial file. This setup is the product-owned
 * counterpart for the ESC service, called from PolicyProduct.install, so the Aerial files need
 * no knowledge of it beyond that single hook. The enabled list already holds other services
 * (Home Guard, third-party ones): the entry is appended and nothing else is rewritten.
 */
object EscBackSetup {
    private const val TAG = "AerialGuard"

    fun ensure(context: Context) {
        if (ProductTraits.isPhone) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            !(context.getSystemService(Context.USER_SERVICE) as UserManager).isUserUnlocked
        ) {
            // The service is not directBootAware; a locked start enables it after the unlock.
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "no WRITE_SECURE_SETTINGS; a keyboard's Escape stays with the system")
            return
        }
        val me = ComponentName(context, EscBackService::class.java).flattenToString()
        val resolver = context.contentResolver
        val current = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val entries = current.split(':').filter { it.isNotBlank() && it != "null" }
        if (entries.any { ComponentName.unflattenFromString(it)?.flattenToString() == me }) return
        runCatching {
            Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (entries + me).joinToString(":"))
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            Log.i(TAG, "keyboard Escape service turned on")
        }.onFailure { Log.w(TAG, "could not turn the keyboard Escape service on", it) }
    }
}