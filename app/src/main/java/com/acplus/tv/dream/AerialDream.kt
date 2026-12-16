package com.acplus.tv.dream

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.service.dreams.DreamService
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.acplus.tv.MainActivity
import com.acplus.tv.system.DiagLog
import com.acplus.tv.system.MissingClipboard
import com.acplus.tv.ui.theme.canvasDensity
import com.acplus.tv.weather.Weather
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.acplus.tv.ui.home.LiveFilm
import com.acplus.tv.ui.home.Screensaver
import com.acplus.tv.ui.home.ScreensaverSkips
import com.acplus.tv.ui.home.rememberNow
import com.acplus.tv.wallpaper.Wallpapers

class AerialDream : DreamService(), LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    private val skips = ScreensaverSkips()

    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    // See MissingClipboard.
    override fun getSystemService(name: String): Any? =
        super.getSystemService(name) ?: if (name == CLIPBOARD_SERVICE) MissingClipboard.standIn else null

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = true
        isFullscreen = true
        LiveFilm.onHome?.letDecoderGo()
        Wallpapers.init(this)
        Wallpapers.fitScreen(this)
        Weather.init(this)
        val canvas = canvasDensity(resources.displayMetrics)
        setContentView(
            ComposeView(this).apply {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(canvas, LocalDensity.current.fontScale)) {
                        val now by rememberNow()
                        Screensaver(
                            visible = true, apps = emptyList(), now = now, skips = skips,
                            carry = null,
                        )
                    }
                }
            },
        )
        window.decorView.setViewTreeLifecycleOwner(this)
        window.decorView.setViewTreeSavedStateRegistryOwner(this)
    }

    private val keysDown = HashSet<Int>()

    /** When this dream came on screen (uptime), for [strayBack]. */
    private var startedAt = Long.MIN_VALUE / 2

    /**
     * A Back from no input device in the dream's first seconds: no one pressed it. Hisense VIDAA
     * (75E3F, NOVA72691, Android 9) sends one about 1.8 s into every system dream with the remote
     * untouched, even started by PREVIEW_SCREENSAVER from adb; the dream ended, Home flashed, and
     * the dream came back (issue #1599, the reporter's DiagLog). A press on a remote comes from its
     * device (an id above 0), so a real Back still wakes the dream. Not tried on that TV.
     */
    private fun strayBack(event: KeyEvent): Boolean =
        event.keyCode == KeyEvent.KEYCODE_BACK && event.deviceId <= 0 &&
            SystemClock.uptimeMillis() - startedAt < STRAY_BACK_MS

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (strayBack(event)) {
            if (event.action == KeyEvent.ACTION_DOWN) DiagLog.i("dream: Back from no device (${event.deviceId}) ${SystemClock.uptimeMillis() - startedAt} ms in; not ending it")
            return true
        }
        if (skips.onKey(event)) return true
        if (event.action == KeyEvent.ACTION_DOWN) keysDown += event.keyCode
        else if (!event.isCanceled && !keysDown.remove(event.keyCode) && event.keyCode != MainActivity.dreamWokeKey) {
            DiagLog.i("dream: ${KeyEvent.keyCodeToString(event.keyCode)} lifted with no press; ending it")
            finish()
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            MainActivity.dreamWokeAt = event.eventTime
            MainActivity.dreamWokeKey = event.keyCode
            DiagLog.i("dream woken by ${KeyEvent.keyCodeToString(event.keyCode)} at ${event.eventTime}")
            finish()
        }
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled && event.keyCode == MainActivity.dreamWokeKey) MainActivity.dreamWokeKey = -1
        return true
    }

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            DiagLog.i("screen off; ending the dream")
            finish()
        }
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        startedAt = SystemClock.uptimeMillis()
        running = this
        registry.currentState = Lifecycle.State.RESUMED
        runCatching { ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED) }
    }

    override fun onDreamingStopped() {
        if (running === this) running = null
        runCatching { unregisterReceiver(screenOff) }
        if (registry.currentState.isAtLeast(Lifecycle.State.CREATED)) registry.currentState = Lifecycle.State.CREATED
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        if (running === this) running = null
        runCatching { unregisterReceiver(screenOff) }
        registry.currentState = Lifecycle.State.DESTROYED
        super.onDetachedFromWindow()
    }

    companion object {
        private const val STRAY_BACK_MS = 3_000L

        private var running: AerialDream? = null

        /** Aerial's dream is on screen: Kids mode does not count it as watching. */
        val showing: Boolean get() = running != null

        fun endForHome(): Boolean {
            val dream = running ?: return false
            DiagLog.i("dream ended by Home")
            dream.finish()
            return true
        }
    }
}
