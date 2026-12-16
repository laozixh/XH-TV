package com.acplus.tv.policy

import android.content.Context
import com.acplus.tv.ProductTraits
import com.planyourtv.runtime.RuntimeHost

/**
 * PHONE-SEAM: the only place the shared policy runtime learns which product shell is running.
 * TV builds keep [TvRuntimeHost] exactly as before; the phone flavor uses [PhoneRuntimeHost].
 */
internal object RuntimeHosts {
    fun create(context: Context): RuntimeHost =
        if (ProductTraits.isPhone) PhoneRuntimeHost(context) else TvRuntimeHost(context)
}