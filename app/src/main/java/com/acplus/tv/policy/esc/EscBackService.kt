package com.acplus.tv.policy.esc

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.acplus.tv.ProductTraits
import com.acplus.tv.system.DiagLog
import com.planyourtv.policy.EscBackPolicy

/**
 * A keyboard's Escape as the remote's Back in every app.
 *
 * Product-owned and deliberately separate from Home Guard: it is its own accessibility service,
 * so Aerial upgrades touch none of it beyond the manifest entry. The filter is requested only
 * while a typing keyboard is plugged in; without one every key stays the system's, exactly as
 * Aerial leaves it. Aerial's own pages turn Escape into Back themselves (MainActivity /
 * system/KeyEvents.kt); this service sees the key first and sends Back, which walks the same
 * path, so the two cannot double-back.
 */
class EscBackService : AccessibilityService() {
    private var filterOn = false
    private var listening = false

    private val inputListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refreshFilter()
        override fun onInputDeviceRemoved(deviceId: Int) = refreshFilter()
        override fun onInputDeviceChanged(deviceId: Int) = refreshFilter()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (ProductTraits.isPhone) {
            Log.i(TAG, "phone shell; a keyboard's Escape stays with the system")
            return
        }
        val manager = getSystemService(Context.INPUT_SERVICE) as? InputManager
        if (manager != null && !listening) {
            listening = true
            runCatching { manager.registerInputDeviceListener(inputListener, null) }
                .onFailure { Log.w(TAG, "could not watch input devices", it) }
        }
        refreshFilter()
    }

    override fun onDestroy() {
        if (listening) {
            listening = false
            runCatching {
                (getSystemService(Context.INPUT_SERVICE) as? InputManager)?.unregisterInputDeviceListener(inputListener)
            }.onFailure { Log.w(TAG, "could not stop watching input devices", it) }
        }
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_ESCAPE) return false
        val interactive = (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
        return when (EscBackPolicy.takeEscape(interactive, event.action == KeyEvent.ACTION_DOWN, event.repeatCount)) {
            EscBackPolicy.Escape.PASS_THROUGH -> false
            EscBackPolicy.Escape.SWALLOW -> true
            EscBackPolicy.Escape.SWALLOW_AND_BACK -> {
                Log.i(TAG, "Escape taken as Back")
                // In the diagnostics too: on TVs whose logcat cannot be read, nothing says
                // whether the key was taken (same reason as the Home Guard diagnostic).
                DiagLog.i("esc: Escape taken as Back")
                if (!performGlobalAction(GLOBAL_ACTION_BACK)) Log.w(TAG, "Back was not performed")
                true
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    private fun refreshFilter() {
        val attached = runCatching {
            InputDevice.getDeviceIds().any { id ->
                InputDevice.getDevice(id)?.let(::isTypingKeyboard) == true
            }
        }.onFailure { Log.w(TAG, "could not list input devices", it) }.getOrDefault(false)
        applyFilter(attached)
    }

    /** A keyboard someone types on; not a virtual one and not a gamepad with a keyboard face. */
    private fun isTypingKeyboard(device: InputDevice): Boolean =
        !device.isVirtual &&
            device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC &&
            // Built-in stand-ins (TCL's sim-kb) are not external; only public from Android 10.
            (Build.VERSION.SDK_INT < 29 || device.isExternal) &&
            !device.supportsSource(InputDevice.SOURCE_GAMEPAD)

    @Synchronized
    private fun applyFilter(on: Boolean) {
        val info = serviceInfo ?: return
        val flags = if (on) {
            info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        } else {
            info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS.inv()
        }
        if (flags == info.flags && on == filterOn) return
        info.flags = flags
        serviceInfo = info
        filterOn = on
        Log.i(TAG, if (on) "keyboard attached; Escape is filtered" else "no keyboard; keys left to the system")
    }

    private companion object {
        const val TAG = "AerialGuard"
    }
}