package com.acplus.tv.ui.owner

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.acplus.tv.ProductTraits
import com.acplus.tv.R
import com.acplus.tv.guard.RevivalSync
import com.acplus.tv.owner.AccountSettings
import com.acplus.tv.owner.OwnerAccounts
import com.acplus.tv.owner.OwnerStatus
import com.acplus.tv.ui.components.PhoneModalCard
import com.acplus.tv.ui.components.dismissOnTap
import com.acplus.tv.ui.components.liquidGlass
import com.acplus.tv.ui.components.smoothBackground
import com.acplus.tv.ui.home.MenuRow
import com.acplus.tv.ui.theme.Glyph
import com.acplus.tv.ui.theme.GlyphIcon
import com.acplus.tv.ui.theme.Palette
import com.acplus.tv.ui.theme.Type
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Uninstall protection: reports whether this app can be kept from being uninstalled, turns the
 * protection on, and lets the owner step back out.
 *
 * Device owner cannot be granted from inside an app, so the page stays short on purpose. The ADB
 * steps live in the AI install guide (site/agent.md) and are performed by the assistant on the
 * user's computer; this page never shows commands.
 */
@Composable
internal fun SuperControlSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val phone = ProductTraits.isPhone
    val closeFocus = remember { FocusRequester() }
    val removalUnsupported = remember { OwnerStatus.removalUnsupported(context) }
    var snapshot by remember { mutableStateOf<OwnerStatus.Snapshot?>(null) }
    var checking by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var exitConfirm by remember { mutableStateOf(false) }
    var removeConfirm by remember { mutableStateOf(false) }
    var autoUninstallTried by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    suspend fun readSnapshot(): OwnerStatus.Snapshot = withContext(Dispatchers.IO) { OwnerStatus.read(context) }

    fun refresh() {
        if (checking) return
        scope.launch {
            checking = true
            runCatching { readSnapshot() }
                .onSuccess { snapshot = it }
                .onFailure { message = context.getString(R.string.super_control_read_failed) }
            checking = false
        }
    }

    fun runAction(success: String, failure: String, block: () -> Unit) {
        if (busy) return
        scope.launch {
            busy = true
            message = null
            runCatching {
                withContext(Dispatchers.IO) {
                    block()
                    OwnerStatus.read(context)
                }
            }.onSuccess {
                snapshot = it
                message = success
            }.onFailure {
                Log.e("SuperControlSheet", "uninstall protection action failed: $failure", it)
                message = failure
            }
            busy = false
        }
    }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { closeFocus.requestFocus() }
        snapshot = readSnapshot()
        checking = false
    }

    // Device owner and profile owner may block uninstall; do it as soon as the page sees either
    // level, so the user does not have to know about a second switch. Failures stay visible.
    LaunchedEffect(snapshot?.level, snapshot?.uninstallBlocked) {
        val current = snapshot ?: return@LaunchedEffect
        val owner = current.level == OwnerStatus.Level.DEVICE_OWNER || current.level == OwnerStatus.Level.PROFILE_OWNER
        if (autoUninstallTried || !owner || current.uninstallBlocked) return@LaunchedEffect
        autoUninstallTried = true
        runCatching {
            withContext(Dispatchers.IO) {
                OwnerStatus.setUninstallBlocked(context, true)
                OwnerStatus.read(context)
            }
        }.onSuccess {
            snapshot = it
        }.onFailure {
            Log.e("SuperControlSheet", "failed to enable uninstall blocking", it)
            message = context.getString(R.string.super_control_uninstall_failed)
        }
    }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !busy,
            dismissOnClickOutside = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Palette.OnFocus.copy(alpha = 0.72f))
                .then(if (phone) Modifier.navigationBarsPadding() else Modifier)
                // PHONE-SEAM: the dimmed area closes the page, exactly as its close button and
                // Back do; a tap on the card itself is consumed by the card.
                .then(if (phone) Modifier.dismissOnTap { if (!busy) onDismiss() } else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            // The rows are the TV page, unchanged; the phone shows the same content in the
            // shared centered-card frame (PhoneModalCard) instead.
            val content: @Composable ColumnScope.() -> Unit = {
                MenuRow(
                    Glyph.ChevronLeft,
                    stringResource(R.string.super_control_title),
                    focusRequester = closeFocus,
                    trailing = stringResource(R.string.super_control_optional),
                    onClick = { if (!busy) onDismiss() },
                )

                val current = snapshot
                val level = current?.level ?: OwnerStatus.Level.NONE
                val tone = when (level) {
                    OwnerStatus.Level.NONE, OwnerStatus.Level.ADMIN -> Palette.Orange
                    OwnerStatus.Level.PROFILE_OWNER -> Palette.Orange
                    OwnerStatus.Level.DEVICE_OWNER -> Palette.Green
                }
                val title = when (level) {
                    OwnerStatus.Level.NONE, OwnerStatus.Level.ADMIN ->
                        stringResource(R.string.super_control_status_none)
                    OwnerStatus.Level.PROFILE_OWNER -> stringResource(R.string.super_control_status_profile)
                    OwnerStatus.Level.DEVICE_OWNER -> stringResource(R.string.super_control_status_owner)
                }
                val hint = when (level) {
                    OwnerStatus.Level.NONE -> stringResource(R.string.super_control_none_hint)
                    OwnerStatus.Level.ADMIN -> stringResource(R.string.super_control_admin_hint)
                    OwnerStatus.Level.PROFILE_OWNER -> stringResource(R.string.super_control_profile_hint)
                    OwnerStatus.Level.DEVICE_OWNER -> stringResource(R.string.super_control_owner_hint)
                }
                Row(
                    modifier = Modifier.fillMaxWidth().smoothBackground(Palette.Fill, 14.dp).padding(14.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    GlyphIcon(Glyph.Shield, tone, 22.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        if (current == null) {
                            BasicText(
                                stringResource(R.string.super_control_checking),
                                style = Type.Title.copy(color = tone),
                            )
                        } else {
                            BasicText(title, style = Type.Title.copy(color = tone))
                            BasicText(hint, style = Type.Caption.copy(color = Palette.SecondaryLabel))
                            if (current.uninstallBlocked) {
                                BasicText(
                                    stringResource(R.string.super_control_uninstall_on),
                                    style = Type.Caption.copy(color = Palette.Green),
                                )
                            }
                        }
                    }
                }

                if (current != null && removalUnsupported &&
                    (level == OwnerStatus.Level.NONE || level == OwnerStatus.Level.ADMIN)
                ) {
                    BasicText(
                        stringResource(R.string.super_control_removal_unsupported),
                        style = Type.Caption.copy(color = Palette.Orange),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }

                // Device-owner setup refuses to run while user 0 has any account. This app's own
                // keep-alive account is removable here; RevivalSync is paused for as long as the
                // parent keeps it removed, and resumes by itself once device owner is granted.
                // Other apps' accounts can only be reviewed in the system account screen.
                SectionTitle(R.string.super_control_accounts)
                val preOwner = level == OwnerStatus.Level.NONE || level == OwnerStatus.Level.ADMIN
                if (current != null && !current.accountsReadable) {
                    BasicText(
                        stringResource(R.string.super_control_accounts_failed),
                        style = Type.Caption.copy(color = Palette.Orange),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                    )
                } else if (current != null && preOwner && current.ownAccountCount > 0) {
                    MenuRow(
                        Glyph.Shield,
                        if (removeConfirm) {
                            stringResource(R.string.super_control_tap_again)
                        } else {
                            stringResource(R.string.super_control_remove_account)
                        },
                        destructive = true,
                        onClick = {
                            if (busy) return@MenuRow
                            if (!removeConfirm) {
                                removeConfirm = true
                                return@MenuRow
                            }
                            removeConfirm = false
                            runAction(
                                success = context.getString(R.string.super_control_remove_account_done),
                                failure = context.getString(R.string.super_control_remove_account_failed),
                            ) { OwnerAccounts.suspendRevivalAccount(context) }
                        },
                    )
                    BasicText(
                        stringResource(R.string.super_control_remove_account_hint),
                        style = Type.Caption.copy(color = Palette.SecondaryLabel),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                    )
                }
                if (current != null && preOwner && current.revivalSuspended &&
                    current.ownAccountCount == 0
                ) {
                    MenuRow(
                        Glyph.Check,
                        stringResource(R.string.super_control_restore_account),
                        onClick = {
                            runAction(
                                success = context.getString(R.string.super_control_restore_account_done),
                                failure = context.getString(R.string.super_control_restore_account_failed),
                            ) { RevivalSync.restoreAccount(context) }
                        },
                    )
                    BasicText(
                        stringResource(R.string.super_control_restore_account_hint),
                        style = Type.Caption.copy(color = Palette.SecondaryLabel),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                    )
                }
                MenuRow(
                    Glyph.Gear,
                    stringResource(R.string.super_control_accounts_open),
                    trailing = stringResource(R.string.super_control_accounts_open_where),
                    onClick = {
                        if (busy) return@MenuRow
                        scope.launch {
                            busy = true
                            message = null
                            val result = withContext(Dispatchers.IO) { AccountSettings.open(context) }
                            message = when (result) {
                                AccountSettings.Result.AccountsPage -> null
                                AccountSettings.Result.SystemSettings -> context.getString(
                                    R.string.super_control_accounts_opened_settings,
                                )
                                is AccountSettings.Result.Failed -> context.getString(
                                    R.string.super_control_open_settings_failed,
                                )
                            }
                            busy = false
                        }
                    },
                )
                BasicText(
                    stringResource(R.string.super_control_accounts_android_hint),
                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                )

                // PHONE-SEAM: as device owner the app can pin itself as Home, so the Home key
                // cannot leave the guard. State comes from package resolution, not from what
                // this app last asked for; a release that does not take effect throws and the
                // hint explains the system-settings path.
                if (phone && level == OwnerStatus.Level.DEVICE_OWNER && current != null) {
                    val homeDefault = current.homeDefault
                    MenuRow(
                        Glyph.Home,
                        stringResource(R.string.super_control_home_default),
                        trailing = stringResource(
                            if (homeDefault) R.string.super_control_home_on
                            else R.string.super_control_home_off,
                        ),
                        onClick = {
                            if (busy) return@MenuRow
                            runAction(
                                success = context.getString(
                                    if (homeDefault) R.string.super_control_home_cleared
                                    else R.string.super_control_home_done,
                                ),
                                failure = context.getString(R.string.super_control_home_failed),
                            ) { OwnerStatus.setHomeDefault(context, !homeDefault) }
                        },
                    )
                    BasicText(
                        stringResource(R.string.super_control_home_hint),
                        style = Type.Caption.copy(color = Palette.SecondaryLabel),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                    )
                }

                if (level == OwnerStatus.Level.DEVICE_OWNER || level == OwnerStatus.Level.PROFILE_OWNER) {
                    if (level == OwnerStatus.Level.DEVICE_OWNER && removalUnsupported) {
                        BasicText(
                            stringResource(R.string.super_control_exit_unsupported),
                            style = Type.Caption.copy(color = Palette.Orange),
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                        )
                    }
                    if (current?.uninstallBlocked != true) {
                        MenuRow(
                            Glyph.Shield,
                            stringResource(R.string.super_control_apply_uninstall),
                            onClick = {
                                runAction(
                                    success = context.getString(R.string.super_control_uninstall_done),
                                    failure = context.getString(R.string.super_control_uninstall_failed),
                                ) { OwnerStatus.setUninstallBlocked(context, true) }
                            },
                        )
                    }
                    MenuRow(
                        Glyph.Power,
                        if (exitConfirm) {
                            stringResource(R.string.super_control_exit_confirm)
                        } else {
                            stringResource(R.string.super_control_exit)
                        },
                        destructive = true,
                        onClick = {
                            if (busy) return@MenuRow
                            if (!exitConfirm) {
                                exitConfirm = true
                                return@MenuRow
                            }
                            runAction(
                                success = context.getString(R.string.super_control_exit_done),
                                failure = context.getString(
                                    if (level == OwnerStatus.Level.DEVICE_OWNER && removalUnsupported) {
                                        R.string.super_control_exit_unsupported
                                    } else {
                                        R.string.super_control_exit_failed
                                    },
                                ),
                            ) { OwnerStatus.clearOwner(context) }
                            exitConfirm = false
                        },
                    )
                }

                MenuRow(
                    Glyph.Check,
                    stringResource(R.string.super_control_recheck),
                    trailing = if (checking) stringResource(R.string.super_control_checking) else null,
                    onClick = ::refresh,
                )

                message?.let {
                    val warning = it == context.getString(R.string.super_control_uninstall_failed) ||
                        it == context.getString(R.string.super_control_exit_unsupported) ||
                        it == context.getString(R.string.super_control_read_failed)
                    BasicText(
                        it,
                        style = Type.Caption.copy(color = if (warning) Palette.Orange else Palette.SecondaryLabel),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                    )
                }
            }
            if (phone) {
                PhoneModalCard(
                    onDismiss = onDismiss,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    content = content,
                )
            } else {
                Column(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .heightIn(max = 500.dp)
                        .verticalScroll(rememberScrollState())
                        .liquidGlass(26.dp)
                        .padding(horizontal = 36.dp, vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(title: Int) {
    BasicText(
        stringResource(title),
        style = Type.Headline,
        modifier = Modifier.padding(start = 4.dp, top = 10.dp, bottom = 2.dp),
    )
}