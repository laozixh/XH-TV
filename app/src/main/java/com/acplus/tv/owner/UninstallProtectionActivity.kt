package com.acplus.tv.owner

import android.accounts.AccountManager
import android.accounts.OnAccountsUpdateListener
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.acplus.tv.ProductTraits
import com.acplus.tv.R
import com.acplus.tv.guard.RevivalSync
import com.acplus.tv.system.escapeAsBack
import com.acplus.tv.system.pressForLift
import com.acplus.tv.ui.components.UhdCanvas
import com.acplus.tv.ui.owner.UninstallProtectionTvScreen
import com.acplus.tv.ui.theme.canvasDensity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The full-screen uninstall-protection page.
 *
 * The page deliberately shows only three account types: the keep-alive account owned by this
 * app, the phone maker's system account, and ordinary user accounts. The last two are read and
 * changed on the device's own settings screens; this page never invents counts or statuses for
 * accounts Android 8+ hides from the app.
 */
class UninstallProtectionActivity : ComponentActivity() {
    private val state = MutableStateFlow(UninstallProtectionUiState())
    private val refreshMutex = Mutex()
    private var refreshJob: Job? = null
    private var autoUninstallTried = false
    private var consecutiveReadFailures = 0
    private var readFailureNote: UninstallProtectionNote? = null
    private var vendorCenterAwaitingResume = false
    private var vendorCenterLeftScreen = false
    private var vendorCenterLeftAt = 0L
    private var pendingSystemAccountsFallback = false

    /** The downTime of the last Escape press seen here; a lift without one gets its press back. */
    private var escapeDownAt = Long.MIN_VALUE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prepareWindow()
        if (ProductTraits.isPhone) bindPhone() else setTvContent()
        observeStatus()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // A physical keyboard's Escape plays the remote's Back; the input method takes its press
        // and leaves the lift here alone, so a lone lift gets its press dispatched before it.
        val escaping = event.keyCode == KeyEvent.KEYCODE_ESCAPE
        if (escaping && event.action == KeyEvent.ACTION_DOWN) escapeDownAt = event.downTime
        val back = event.escapeAsBack()
        if (escaping && event.action == KeyEvent.ACTION_UP && escapeDownAt != event.downTime) {
            super.dispatchKeyEvent(back.pressForLift())
        }
        return super.dispatchKeyEvent(back)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refresh()
    }

    override fun onPause() {
        super.onPause()
        if (vendorCenterAwaitingResume) {
            vendorCenterLeftScreen = true
            vendorCenterLeftAt = SystemClock.elapsedRealtime()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!vendorCenterAwaitingResume || !vendorCenterLeftScreen) return
        val elapsed = SystemClock.elapsedRealtime() - vendorCenterLeftAt
        vendorCenterAwaitingResume = false
        vendorCenterLeftScreen = false
        if (elapsed < VENDOR_CENTER_BOUNCE_MS) {
            // Honor's JumpCenterFromSdkActivity and similar vendor bridges finish themselves
            // immediately when no account is signed in. A person cannot leave and come back this
            // fast, so the vendor screen never stayed up; open the system account page instead
            // and tell the parent, rather than leaving the tap without any visible result.
            Log.i(
                TAG,
                "vendor account center closed after ${elapsed}ms; " +
                    "opening the system account page for manual verification",
            )
            pendingSystemAccountsFallback = true
            runPendingSystemAccountsFallback()
        }
    }

    private fun prepareWindow() {
        if (ProductTraits.isPhone) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            WindowCompat.setDecorFitsSystemWindows(window, true)
            // Light status/navigation icons exist from Android 6 and 8 respectively. Older
            // phones keep the system-settings look with a dark bar and white icons instead of
            // drawing white icons on the light page background.
            val lightStatus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
            val lightNavigation = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = lightStatus
                isAppearanceLightNavigationBars = lightNavigation
            }
            window.statusBarColor = ContextCompat.getColor(
                this,
                if (lightStatus) R.color.up_background else R.color.up_system_bar_dark,
            )
            window.navigationBarColor = ContextCompat.getColor(
                this,
                if (lightNavigation) R.color.up_background else R.color.up_system_bar_dark,
            )
            return
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun bindPhone() {
        setContentView(R.layout.activity_uninstall_protection)
        findViewById<ImageButton>(R.id.upBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.upRefresh).setOnClickListener { refresh(manual = true) }
        findViewById<LinearLayout>(R.id.upRowKeepAlive).setOnClickListener {
            onKeepAliveRowClicked()
        }
        findViewById<LinearLayout>(R.id.upRowSystem).setOnClickListener { openVendorAccounts() }
        findViewById<LinearLayout>(R.id.upRowUser).setOnClickListener { openSystemAccounts() }
        findViewById<LinearLayout>(R.id.upRowHome).setOnClickListener { toggleHomeDefault() }
        findViewById<LinearLayout>(R.id.upRowRetryUninstall).setOnClickListener { applyUninstall() }
        findViewById<LinearLayout>(R.id.upRowExit).setOnClickListener { requestExit() }
        lifecycleScope.launch {
            state.collect { renderPhone(it) }
        }
    }

    private fun setTvContent() {
        val content: @Composable () -> Unit = {
            val ui by state.collectAsState()
            val base = LocalDensity.current
            val canvas = Density(
                density = canvasDensity(resources.displayMetrics),
                fontScale = base.fontScale,
            )
            CompositionLocalProvider(LocalDensity provides canvas) {
                UninstallProtectionTvScreen(
                    state = ui,
                    modifier = Modifier.fillMaxSize(),
                    onBack = ::finish,
                    onRefresh = { refresh(manual = true) },
                    onKeepAliveChange = ::setKeepAlive,
                    onOpenSystemAccounts = ::openTvSystemSettings,
                    onOpenUserAccounts = ::openSystemAccounts,
                    onApplyUninstall = ::applyUninstall,
                    onExit = ::exitProtection,
                )
            }
        }
        val scale = UhdCanvas.scale(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && scale > 1f) {
            setContentView(
                UhdCanvas.host(
                    this,
                    ComposeView(this).apply { setContent(content = content) },
                    scale,
                ),
            )
        } else {
            setContent(content = content)
        }
    }

    /**
     * Watches for owner and account changes while the page is visible. The device-owner
     * broadcasts and the account listener react immediately; the periodic read is the safety net
     * for changes that are not broadcast (vendor settings pages, ADB, home guard changes).
     */
    private fun observeStatus() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        refresh()
                    }
                }
                val filter = IntentFilter().apply {
                    addAction(DevicePolicyManager.ACTION_DEVICE_OWNER_CHANGED)
                    addAction(DevicePolicyManager.ACTION_PROFILE_OWNER_CHANGED)
                }
                var receiverRegistered = false
                try {
                    ContextCompat.registerReceiver(
                        this@UninstallProtectionActivity,
                        receiver,
                        filter,
                        ContextCompat.RECEIVER_NOT_EXPORTED,
                    )
                    receiverRegistered = true
                } catch (error: Throwable) {
                    Log.e(TAG, "could not register the owner-change receiver", error)
                }
                val accountManager = AccountManager.get(this@UninstallProtectionActivity)
                val accountListener = OnAccountsUpdateListener { refresh() }
                var accountListenerRegistered = false
                try {
                    accountManager.addOnAccountsUpdatedListener(
                        accountListener,
                        Handler(Looper.getMainLooper()),
                        false,
                    )
                    accountListenerRegistered = true
                } catch (error: Throwable) {
                    Log.e(TAG, "could not register the account-change listener", error)
                }
                try {
                    refresh()
                    while (true) {
                        delay(
                            if (ProductTraits.isPhone) PHONE_POLL_INTERVAL_MS
                            else TV_POLL_INTERVAL_MS,
                        )
                        refresh()
                    }
                } finally {
                    if (receiverRegistered) {
                        unregisterReceiver(receiver)
                    }
                    if (accountListenerRegistered) {
                        accountManager.removeOnAccountsUpdatedListener(accountListener)
                    }
                }
            }
        }
    }

    private fun refresh(manual: Boolean = false) {
        if (state.value.busy) return
        if (manual) {
            readFailureNote = null
            state.update { it.copy(checking = true, note = null) }
        } else if (state.value.snapshot == null && !state.value.checking) {
            state.update { it.copy(checking = true) }
        }
        if (refreshJob?.isActive == true) return
        refreshJob = lifecycleScope.launch {
            refreshMutex.withLock {
                if (state.value.busy) return@withLock
                readStatusOnce()
            }
        }
    }

    private suspend fun readStatusOnce() {
        val result = try {
            Result.success(
                withContext(Dispatchers.IO) {
                    OwnerStatus.read(this@UninstallProtectionActivity) to
                        OwnerStatus.removalUnsupported(this@UninstallProtectionActivity)
                },
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Result.failure(error)
        }
        result.onSuccess { (snapshot, unsupported) ->
            consecutiveReadFailures = 0
            val failureNote = readFailureNote
            readFailureNote = null
            state.update { old ->
                val failureNoteShowing = failureNote != null && old.note === failureNote
                val unchanged = old.snapshot == snapshot &&
                    old.removalUnsupported == unsupported &&
                    !old.checking &&
                    !failureNoteShowing
                if (unchanged) {
                    old
                } else {
                    old.copy(
                        snapshot = snapshot,
                        removalUnsupported = unsupported,
                        checking = false,
                        note = if (failureNoteShowing) null else old.note,
                    )
                }
            }
            autoApplyUninstallIfNeeded(snapshot)
        }.onFailure { error ->
            Log.e(TAG, "could not read the uninstall-protection status", error)
            consecutiveReadFailures++
            val shouldShow = state.value.snapshot == null ||
                state.value.checking ||
                consecutiveReadFailures == 2
            if (shouldShow) {
                val note = UninstallProtectionNote(
                    getString(R.string.super_control_read_failed),
                    warning = true,
                )
                readFailureNote = note
                state.update { it.copy(checking = false, note = note) }
            } else {
                state.update { it.copy(checking = false) }
            }
        }
    }

    private fun autoApplyUninstallIfNeeded(snapshot: OwnerStatus.Snapshot) {
        if (!isOwner(snapshot.level)) {
            autoUninstallTried = false
            return
        }
        if (snapshot.uninstallBlocked) return
        if (autoUninstallTried) return
        autoUninstallTried = true
        runAction(
            success = null,
            failure = getString(R.string.super_control_uninstall_failed),
        ) {
            OwnerStatus.setUninstallBlocked(this, true)
        }
    }

    private fun runAction(success: String?, failure: String, block: () -> Unit) {
        if (state.value.busy) return
        readFailureNote = null
        state.update { it.copy(busy = true, note = null) }
        lifecycleScope.launch {
            refreshMutex.withLock {
                val result = try {
                    Result.success(
                        withContext(Dispatchers.IO) {
                            block()
                            OwnerStatus.read(this@UninstallProtectionActivity) to
                                OwnerStatus.removalUnsupported(this@UninstallProtectionActivity)
                        },
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    Result.failure(error)
                }
                result.onSuccess { (snapshot, unsupported) ->
                    consecutiveReadFailures = 0
                    state.update {
                        it.copy(
                            snapshot = snapshot,
                            removalUnsupported = unsupported,
                            busy = false,
                            note = success?.let { text ->
                                UninstallProtectionNote(text, warning = false)
                            },
                        )
                    }
                    autoApplyUninstallIfNeeded(snapshot)
                }.onFailure { error ->
                    Log.e(TAG, failure, error)
                    state.update {
                        it.copy(
                            busy = false,
                            note = UninstallProtectionNote(failure, warning = true),
                        )
                    }
                }
            }
        }
    }

    private fun setKeepAlive(enabled: Boolean) {
        val success = getString(
            if (enabled) R.string.super_control_restore_account_done
            else R.string.super_control_remove_account_done,
        )
        val failure = getString(
            if (enabled) R.string.super_control_restore_account_failed
            else R.string.super_control_remove_account_failed,
        )
        runAction(success = success, failure = failure) {
            if (enabled) {
                RevivalSync.restoreAccount(this)
            } else {
                OwnerAccounts.suspendRevivalAccount(this)
            }
        }
    }

    private fun applyUninstall() {
        runAction(
            success = getString(R.string.super_control_uninstall_done),
            failure = getString(R.string.super_control_uninstall_failed),
        ) {
            OwnerStatus.setUninstallBlocked(this, true)
        }
    }

    private fun toggleHomeDefault() {
        val snapshot = state.value.snapshot ?: return
        val next = !snapshot.homeDefault
        runAction(
            success = getString(R.string.super_control_home_done),
            failure = getString(R.string.super_control_home_failed),
        ) {
            OwnerStatus.setHomeDefault(this, next)
        }
    }

    private fun exitProtection() {
        runAction(
            success = getString(R.string.super_control_exit_done),
            failure = getString(R.string.super_control_exit_failed),
        ) {
            OwnerStatus.clearOwner(this)
        }
    }

    private fun openSystemAccounts() {
        openAccountEntry(
            failure = getString(R.string.uninstall_open_accounts_failed),
            target = { AccountSettings.openSystemAccounts(this) },
        )
    }

    private fun openTvSystemSettings() {
        openAccountEntry(
            failure = getString(R.string.uninstall_open_accounts_failed),
            target = { AccountSettings.openSystemSettings(this) },
        )
    }

    private fun openVendorAccounts() {
        openAccountEntry(
            failure = getString(R.string.super_control_accounts_failed),
            vendorCenter = true,
            target = { AccountSettings.openVendorAccountCenter(this) },
        )
    }

    /**
     * Opens one account screen. [vendorCenter] marks the phone maker's account center: it is the
     * only entry that can close itself right after launch (see [onResume]), and only then may the
     * system account page open as a visible, explained fallback. [openedNote] says the child
     * screen that opened is itself the fallback, so the parent knows why.
     */
    private fun openAccountEntry(
        failure: String,
        vendorCenter: Boolean = false,
        openedNote: String? = null,
        target: () -> AccountSettings.EntryResult,
    ) {
        if (state.value.busy) return
        if (vendorCenter) {
            vendorCenterAwaitingResume = true
            vendorCenterLeftScreen = false
        }
        lifecycleScope.launch {
            state.update { it.copy(busy = true, note = null) }
            val result = withContext(Dispatchers.IO) { target() }
            val note = when (result) {
                AccountSettings.EntryResult.Opened ->
                    openedNote?.let { UninstallProtectionNote(it, warning = true) }
                AccountSettings.EntryResult.OpenedSystemAccounts -> UninstallProtectionNote(
                    getString(R.string.uninstall_no_vendor_accounts),
                    warning = true,
                )
                is AccountSettings.EntryResult.Failed -> {
                    Log.e(TAG, "account entry failed to open", result.cause)
                    UninstallProtectionNote(failure, warning = true)
                }
            }
            if (vendorCenter && result != AccountSettings.EntryResult.Opened) {
                vendorCenterAwaitingResume = false
                vendorCenterLeftScreen = false
            }
            state.update { it.copy(busy = false, note = note) }
            runPendingSystemAccountsFallback()
        }
    }

    private fun runPendingSystemAccountsFallback() {
        if (!pendingSystemAccountsFallback || state.value.busy) return
        pendingSystemAccountsFallback = false
        openAccountEntry(
            failure = getString(R.string.uninstall_open_accounts_failed),
            openedNote = getString(R.string.uninstall_no_vendor_accounts),
            target = { AccountSettings.openSystemAccounts(this) },
        )
    }

    private fun onKeepAliveRowClicked() {
        val snapshot = state.value.snapshot ?: return
        if (state.value.busy || !snapshot.accountsReadable) return
        if (keepAliveIsOn(snapshot)) {
            if (isOwner(snapshot.level)) showLockedDialog() else confirmDisableKeepAlive()
        } else {
            setKeepAlive(true)
        }
    }

    private fun requestExit() {
        val snapshot = state.value.snapshot ?: return
        if (state.value.busy) return
        if (snapshot.level == OwnerStatus.Level.DEVICE_OWNER && state.value.removalUnsupported) {
            AlertDialog.Builder(this)
                .setTitle(R.string.super_control_exit)
                .setMessage(R.string.super_control_exit_unsupported)
                .setPositiveButton(R.string.uninstall_ok, null)
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.uninstall_exit_title)
            .setMessage(R.string.uninstall_exit_message)
            .setNegativeButton(R.string.uninstall_cancel, null)
            .setPositiveButton(R.string.uninstall_exit_confirm) { _, _ -> exitProtection() }
            .show()
            .also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                        ?.setTextColor(ContextCompat.getColor(this, R.color.up_danger))
                }
            }
    }

    private fun confirmDisableKeepAlive() {
        AlertDialog.Builder(this)
            .setTitle(R.string.uninstall_disable_keepalive_title)
            .setMessage(R.string.uninstall_disable_keepalive_message)
            .setNegativeButton(R.string.uninstall_cancel, null)
            .setPositiveButton(R.string.uninstall_disable_keepalive_confirm) { _, _ ->
                setKeepAlive(false)
            }
            .show()
            .also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                        ?.setTextColor(ContextCompat.getColor(this, R.color.up_danger))
                }
            }
    }

    private fun showLockedDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.uninstall_locked_title)
            .setMessage(R.string.uninstall_locked_message)
            .setPositiveButton(R.string.uninstall_ok, null)
            .show()
    }

    private fun renderPhone(ui: UninstallProtectionUiState) {
        val snapshot = ui.snapshot
        val statusTitle: String
        val statusHint: String
        val statusTone: Int
        if (snapshot == null) {
            statusTitle = getString(
                if (ui.checking) R.string.super_control_checking else R.string.super_control_read_failed,
            )
            statusHint = ""
            statusTone = R.color.up_text_secondary
        } else {
            statusTitle = getString(
                when (snapshot.level) {
                    OwnerStatus.Level.NONE -> R.string.super_control_status_none
                    OwnerStatus.Level.ADMIN -> R.string.super_control_status_admin
                    OwnerStatus.Level.PROFILE_OWNER -> R.string.super_control_status_profile
                    OwnerStatus.Level.DEVICE_OWNER -> R.string.super_control_status_owner
                },
            )
            statusHint = getString(
                when (snapshot.level) {
                    OwnerStatus.Level.NONE -> R.string.super_control_none_hint
                    OwnerStatus.Level.ADMIN -> R.string.super_control_admin_hint
                    OwnerStatus.Level.PROFILE_OWNER -> R.string.super_control_profile_hint
                    OwnerStatus.Level.DEVICE_OWNER -> R.string.super_control_owner_hint
                },
            )
            statusTone = when (snapshot.level) {
                OwnerStatus.Level.DEVICE_OWNER -> R.color.up_success
                OwnerStatus.Level.PROFILE_OWNER, OwnerStatus.Level.ADMIN -> R.color.up_warning
                OwnerStatus.Level.NONE -> R.color.up_text_secondary
            }
        }
        findViewById<TextView>(R.id.upStatusTitle).text = statusTitle
        findViewById<TextView>(R.id.upStatusHint).apply {
            text = statusHint
            visibility = if (statusHint.isEmpty()) LinearLayout.GONE else LinearLayout.VISIBLE
        }
        val extra = when {
            snapshot == null -> null
            snapshot.uninstallBlocked -> getString(R.string.super_control_uninstall_on)
            isOwner(snapshot.level) -> getString(R.string.uninstall_uninstall_pending)
            else -> null
        }
        findViewById<TextView>(R.id.upStatusExtra).apply {
            text = extra
            visibility = if (extra == null) LinearLayout.GONE else LinearLayout.VISIBLE
            setTextColor(
                ContextCompat.getColor(
                    this@UninstallProtectionActivity,
                    if (snapshot?.uninstallBlocked == true) R.color.up_success else R.color.up_warning,
                ),
            )
        }
        findViewById<TextView>(R.id.upStatusTitle).setTextColor(
            ContextCompat.getColor(this, statusTone),
        )
        // The old sheet refused to hide this warning before setup: on phones whose firmware
        // lacks the telephony provider, enabling device owner makes the app impossible to remove
        // or uninstall. Keep it visible regardless of the current level.
        findViewById<TextView>(R.id.upRemovalWarning).visibility =
            if (ui.removalUnsupported) LinearLayout.VISIBLE else LinearLayout.GONE

        val keepOn = snapshot != null && keepAliveIsOn(snapshot)
        val keepHint = when {
            snapshot == null && ui.checking -> getString(R.string.super_control_checking)
            snapshot == null || !snapshot.accountsReadable ->
                getString(R.string.uninstall_keepalive_unreadable)
            snapshot.revivalSuspended && snapshot.ownAccountCount > 0 ->
                getString(R.string.uninstall_keepalive_abnormal)
            keepOn && isOwner(snapshot.level) ->
                getString(R.string.uninstall_keepalive_locked_hint)
            keepOn -> getString(R.string.uninstall_keepalive_on_hint)
            else -> getString(R.string.uninstall_keepalive_off_hint)
        }
        findViewById<TextView>(R.id.upKeepAliveHint).text = keepHint
        val keepInteractive = snapshot != null && snapshot.accountsReadable && !ui.busy
        findViewById<LinearLayout>(R.id.upRowKeepAlive).isEnabled = keepInteractive
        findViewById<UninstallSwitchView>(R.id.upKeepAliveSwitch).apply {
            isChecked = keepOn
            isEnabled = keepInteractive
        }

        findViewById<LinearLayout>(R.id.upRowSystem).isEnabled = !ui.busy
        findViewById<LinearLayout>(R.id.upRowUser).isEnabled = !ui.busy
        findViewById<ImageButton>(R.id.upRefresh).isEnabled = !ui.busy && !ui.checking

        val owner = snapshot != null && isOwner(snapshot.level)
        findViewById<TextView>(R.id.upFootnote).text = getString(
            if (snapshot?.level == OwnerStatus.Level.DEVICE_OWNER) {
                R.string.uninstall_owner_footnote
            } else {
                R.string.uninstall_pre_owner_footnote
            },
        )
        val moreVisible = owner
        findViewById<TextView>(R.id.upMoreTitle).visibility =
            if (moreVisible) LinearLayout.VISIBLE else LinearLayout.GONE
        findViewById<LinearLayout>(R.id.upMoreCard).visibility =
            if (moreVisible) LinearLayout.VISIBLE else LinearLayout.GONE
        val showHome = ProductTraits.isPhone && snapshot?.level == OwnerStatus.Level.DEVICE_OWNER
        findViewById<LinearLayout>(R.id.upRowHome).apply {
            visibility = if (showHome) LinearLayout.VISIBLE else LinearLayout.GONE
            isEnabled = !ui.busy
        }
        findViewById<TextView>(R.id.upHomeValue).text = getString(
            if (snapshot?.homeDefault == true) {
                R.string.super_control_home_on
            } else {
                R.string.super_control_home_off
            },
        )
        findViewById<TextView>(R.id.upHomeHint).visibility =
            if (showHome) LinearLayout.VISIBLE else LinearLayout.GONE
        val retry = owner && snapshot?.uninstallBlocked == false
        findViewById<LinearLayout>(R.id.upRowRetryUninstall).apply {
            visibility = if (retry) LinearLayout.VISIBLE else LinearLayout.GONE
            isEnabled = !ui.busy
        }
        findViewById<LinearLayout>(R.id.upRowExit).isEnabled = !ui.busy
        val exitVisible = owner
        findViewById<LinearLayout>(R.id.upRowExit).visibility =
            if (exitVisible) LinearLayout.VISIBLE else LinearLayout.GONE
        val dividerHome = findViewById<android.view.View>(R.id.upDividerHome)
        val dividerRetry = findViewById<android.view.View>(R.id.upDividerRetry)
        dividerHome.visibility =
            if (showHome && (retry || exitVisible)) LinearLayout.VISIBLE else LinearLayout.GONE
        dividerRetry.visibility =
            if (retry && exitVisible) LinearLayout.VISIBLE else LinearLayout.GONE
        val noteView = findViewById<TextView>(R.id.upNote)
        noteView.apply {
            val note = ui.note
            if (note == null) {
                text = ""
                visibility = LinearLayout.GONE
            } else {
                text = note.text
                setTextColor(
                    ContextCompat.getColor(
                        this@UninstallProtectionActivity,
                        if (note.warning) R.color.up_danger else R.color.up_success,
                    ),
                )
                visibility = LinearLayout.VISIBLE
            }
        }
    }

    private companion object {
        const val TAG = "UninstallProtection"
        const val PHONE_POLL_INTERVAL_MS = 1_000L
        const val TV_POLL_INTERVAL_MS = 2_000L

        /**
         * A vendor account bridge that closes itself (Honor when signed out) does so in well
         * under 100 ms. A person cannot leave the page and return inside this window, so the
         * round trip is treated as "the vendor screen never stayed up".
         */
        const val VENDOR_CENTER_BOUNCE_MS = 600L

        fun isOwner(level: OwnerStatus.Level): Boolean =
            level == OwnerStatus.Level.DEVICE_OWNER || level == OwnerStatus.Level.PROFILE_OWNER

        fun keepAliveIsOn(snapshot: OwnerStatus.Snapshot): Boolean =
            !snapshot.revivalSuspended && snapshot.ownAccountCount > 0
    }
}