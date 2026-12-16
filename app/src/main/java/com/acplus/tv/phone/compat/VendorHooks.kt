package com.acplus.tv.phone.compat

import android.content.Context

/**
 * Code-only vendor behaviour. Only add an implementation when a real device proves the JSON
 * table cannot express it; the implementation must name the measured model and ROM version.
 * The default is a no-op, so no vendor accidentally inherits another vendor's workaround.
 */
interface VendorHooks {
    /** Runs after boot before the accessibility watchdog checks the service. */
    fun onBootCompleted(context: Context) = Unit

    companion object {
        val NONE: VendorHooks = object : VendorHooks {}
    }
}