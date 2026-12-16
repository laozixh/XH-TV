package com.acplus.tv.guard

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.acplus.tv.MainActivity
import com.acplus.tv.ProductTraits
import com.acplus.tv.R
import com.acplus.tv.phone.compat.QsTileGuard
import com.acplus.tv.system.DiagLog

/**
 * The phone shell's foreground anchor.
 *
 * A phone kills a plain background process freely; with the accessibility service alone the guard
 * was gone after a swipe from recents with no restart for up to 30 minutes (Honor NDL-W09,
 * Android 16, 2026-12-02). A foreground service keeps the process at foreground priority and
 * START_STICKY asks the system to bring it back after a kill.
 *
 * Phones only: TV flavors never start it ([ensureStarted] returns for them), and the service is
 * declared in src/phone/AndroidManifest.xml alone.
 */
class GuardForegroundService : Service() {
    private val enforceHandler = Handler(Looper.getMainLooper())

    /**
     * Re-applies the quick-settings tile removal while the process is alive. The content observer
     * is the prompt path (the editor writes the setting and the tile disappears seconds later);
     * the periodic sweep covers a missed or coalesced callback and a settings provider restart.
     */
    private val periodicEnforce = object : Runnable {
        override fun run() {
            QsTileGuard.enforce(this@GuardForegroundService, "periodic")
            enforceHandler.postDelayed(this, TILE_GUARD_INTERVAL_MS)
        }
    }

    private val enforceOnChange = Runnable {
        QsTileGuard.enforce(this@GuardForegroundService, "settings-change")
    }

    private val tileObserver = object : ContentObserver(enforceHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            enforceHandler.removeCallbacks(enforceOnChange)
            enforceHandler.postDelayed(enforceOnChange, TILE_GUARD_DEBOUNCE_MS)
        }
    }

    private var tileGuardStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        startForegroundCompat()
        startTileGuard()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Also runs after START_STICKY restarts the process: the notification belongs to this
        // process and has to be posted again.
        startForegroundCompat()
        startTileGuard()
        return START_STICKY
    }

    override fun onDestroy() {
        stopTileGuard()
        running = false
        super.onDestroy()
    }

    private fun startTileGuard() {
        if (tileGuardStarted) return
        tileGuardStarted = true
        runCatching {
            contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(QsTileGuard.SETTING_KEY),
                false,
                tileObserver,
            )
        }.onFailure { DiagLog.e("QS tile observer not registered", it) }
        DiagLog.i(
            "QS tile guard started; removedBefore=${QsTileGuard.removedBefore(this)} " +
                "tokens=${QsTileGuard.removedTokens(this).joinToString(",")}",
        )
        QsTileGuard.enforce(this, "service-start")
        enforceHandler.postDelayed(periodicEnforce, TILE_GUARD_INTERVAL_MS)
    }

    private fun stopTileGuard() {
        if (!tileGuardStarted) return
        tileGuardStarted = false
        enforceHandler.removeCallbacksAndMessages(null)
        runCatching { contentResolver.unregisterContentObserver(tileObserver) }
            .onFailure { DiagLog.e("QS tile observer not unregistered", it) }
    }

    private fun startForegroundCompat() {
        // Channels and the Class-based getSystemService exist from Android 8/6; the phone shell
        // still declares minSdk 21, so nothing here may run unguarded below those versions.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.guard_channel_name),
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = getString(R.string.guard_channel_description)
                        setShowBadge(false)
                    },
                )
            }
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_guard_notification)
            .setContentTitle(getString(R.string.guard_notification_title))
            .setContentText(getString(R.string.guard_notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL_ID = "guard_status"
        private const val NOTIFICATION_ID = 0x4755
        private const val TILE_GUARD_INTERVAL_MS = 10_000L
        private const val TILE_GUARD_DEBOUNCE_MS = 300L

        @Volatile
        private var running = false

        /** Same process as the status page, so it reflects the service this process started. */
        fun isRunning(): Boolean = running

        /**
         * Starts the anchor after boot, after an update and whenever the shell is in front. The
         * boot broadcasts and a visible activity are the cases Android allows a background
         * foreground-service start from. A refusal is logged, never replaced with a silent
         * fallback: the status page reads [isRunning] and shows the failure.
         */
        fun ensureStarted(context: Context) {
            if (!ProductTraits.isPhone || running) return
            if (!GuardSetup.isUserUnlocked(context)) return
            // A device owner may grant its own notification permission without a dialog, and the
            // anchor's notification is only visible once that grant is in.
            KeepAlive.grantNotificationsAsOwner(context)
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, GuardForegroundService::class.java))
            }.onFailure { DiagLog.e("guard foreground service not started", it) }
        }

        /** Re-posts the notification after a permission change; the service itself keeps running. */
        fun refresh(context: Context) {
            if (!ProductTraits.isPhone || !running) return
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, GuardForegroundService::class.java))
            }.onFailure { DiagLog.e("guard foreground service not refreshed", it) }
        }
    }
}