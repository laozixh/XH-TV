package com.planyourtv.web

import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Pins the name the TV offers the parent shell: the device name set on the TV first, then the
 * firmware model with underscores read as spaces, then the manufacturer. A blank result is a
 * real answer — the shell keeps its own default name instead of the TV inventing one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TvDisplayNameTest {
    @Test
    fun prefersTheDeviceNameSetOnTheTv() {
        val context = RuntimeEnvironment.getApplication()
        Settings.Global.putString(context.contentResolver, "device_name", " 客厅电视 ")

        assertEquals("客厅电视", TvDisplayName.of(context))
    }

    @Test
    fun fallsBackFromTheModelToTheManufacturer() {
        assertEquals("MiTV AESP0", TvDisplayName.choose(null, "MiTV_AESP0", "Xiaomi"))
        assertEquals("MiTV AESP0", TvDisplayName.choose("   ", "MiTV_AESP0", "Xiaomi"))
        assertEquals("Xiaomi", TvDisplayName.choose(null, " ", "Xiaomi"))
        assertEquals("", TvDisplayName.choose(null, null, null))
    }

    @Test
    fun keepsAnExplicitNameAsTyped() {
        assertEquals("Salon_TV", TvDisplayName.choose(" Salon_TV ", "MiTV_AESP0", "Xiaomi"))
    }

    @Test
    fun capsTheNameLength() {
        assertEquals(64, TvDisplayName.choose("x".repeat(100), null, null).length)
    }
}