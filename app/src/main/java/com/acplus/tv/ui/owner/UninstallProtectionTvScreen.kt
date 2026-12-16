package com.acplus.tv.ui.owner

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.acplus.tv.R
import com.acplus.tv.owner.OwnerStatus
import com.acplus.tv.owner.UninstallProtectionUiState
import com.acplus.tv.ui.home.MenuRow
import com.acplus.tv.ui.components.Pressable
import com.acplus.tv.ui.components.liquidGlass
import com.acplus.tv.ui.components.smoothBackground
import com.acplus.tv.ui.theme.Glyph
import com.acplus.tv.ui.theme.GlyphIcon
import com.acplus.tv.ui.theme.Palette
import com.acplus.tv.ui.theme.Type

/**
 * The TV face of the uninstall-protection page. It follows the quiz screen's dark, full-canvas
 * layout: a status line, one card with the three account types, and a small "More" card once
 * super control is already on. The page never writes an optimistic switch state: it re-reads
 * [OwnerStatus] after every action.
 */
@Composable
fun UninstallProtectionTvScreen(
    state: UninstallProtectionUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onKeepAliveChange: (Boolean) -> Unit,
    onOpenSystemAccounts: () -> Unit,
    onOpenUserAccounts: () -> Unit,
    onApplyUninstall: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var dialog by remember { mutableStateOf<TvDialog>(TvDialog.None) }
    val keepAliveFocus = remember { FocusRequester() }
    val systemFocus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    LaunchedEffect(state.checking, state.snapshot?.accountsReadable) {
        // The keep-alive row is not focusable until the snapshot is readable. Start on the
        // always-enabled system row instead, then move to the keep-alive row once it can take
        // focus. Without this the page can open with no focused control at all.
        val target = if (!state.checking && state.snapshot?.accountsReadable == true) {
            keepAliveFocus
        } else {
            systemFocus
        }
        withFrameNanos { }
        runCatching { target.requestFocus() }
    }
    BackHandler(enabled = dialog == TvDialog.None, onBack = onBack)

    val snapshot = state.snapshot
    val owner = snapshot != null && isOwner(snapshot.level)
    val status = statusText(state)

    Box(
        modifier
            .fillMaxSize()
            .background(Palette.Background),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(horizontal = 52.dp, vertical = 22.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TopButton(
                    glyph = Glyph.ChevronLeft,
                    label = stringResource(R.string.uninstall_back),
                    onClick = onBack,
                )
                BasicText(
                    stringResource(R.string.super_control_title),
                    style = Type.LargeTitle,
                )
                Spacer(Modifier.weight(1f))
                TopButton(
                    glyph = Glyph.Check,
                    label = stringResource(R.string.super_control_recheck),
                    enabled = !state.busy && !state.checking,
                    onClick = onRefresh,
                )
            }

            Spacer(Modifier.height(14.dp))
            StatusCard(state, status)
            Spacer(Modifier.height(12.dp))

            Column(
                Modifier
                    .fillMaxWidth()
                    .smoothBackground(Palette.Fill, 16.dp)
                    .padding(4.dp),
            ) {
                val keepOn = snapshot != null && keepAliveIsOn(snapshot)
                ProtectionRow(
                    glyph = Glyph.Shield,
                    title = stringResource(R.string.uninstall_keepalive),
                    subtitle = keepAliveHint(state),
                    enabled = snapshot != null && snapshot.accountsReadable && !state.busy,
                    focusRequester = keepAliveFocus,
                    onClick = {
                        val current = state.snapshot
                        if (current != null && current.accountsReadable && !state.busy) {
                            if (keepAliveIsOn(current)) {
                                dialog = if (isOwner(current.level)) {
                                    TvDialog.Locked
                                } else {
                                    TvDialog.DisableKeepAlive
                                }
                            } else {
                                onKeepAliveChange(true)
                            }
                        }
                    },
                    trailing = { focused -> TvSwitch(on = keepOn, focused = focused) },
                )
                RowDivider()
                ProtectionRow(
                    glyph = Glyph.Gear,
                    title = stringResource(R.string.uninstall_system_account),
                    subtitle = stringResource(R.string.uninstall_system_account_tv_hint),
                    enabled = !state.busy,
                    focusRequester = systemFocus,
                    onClick = onOpenSystemAccounts,
                    trailing = { focused -> Chevron(focused) },
                )
                RowDivider()
                ProtectionRow(
                    glyph = Glyph.Check,
                    title = stringResource(R.string.uninstall_user_accounts),
                    subtitle = stringResource(R.string.uninstall_user_accounts_hint),
                    enabled = !state.busy,
                    onClick = onOpenUserAccounts,
                    trailing = { focused -> Chevron(focused) },
                )
            }

            Spacer(Modifier.height(10.dp))
            if (state.removalUnsupported) {
                BasicText(
                    stringResource(R.string.super_control_removal_unsupported),
                    style = Type.Caption.copy(color = Palette.Orange),
                )
                Spacer(Modifier.height(6.dp))
            }
            BasicText(
                stringResource(
                    if (snapshot?.level == OwnerStatus.Level.DEVICE_OWNER) {
                        R.string.uninstall_owner_footnote
                    } else {
                        R.string.uninstall_pre_owner_footnote
                    },
                ),
                style = Type.Caption.copy(color = Palette.SecondaryLabel),
            )
            Spacer(Modifier.height(6.dp))
            BasicText(
                stringResource(R.string.super_control_accounts_android_hint),
                style = Type.Caption.copy(color = Palette.TertiaryLabel),
            )
            state.note?.let { note ->
                Spacer(Modifier.height(8.dp))
                BasicText(
                    note.text,
                    style = Type.Caption.copy(
                        color = if (note.warning) Palette.Orange else Palette.Green,
                    ),
                )
            }

            if (owner) {
                Spacer(Modifier.height(16.dp))
                BasicText(
                    stringResource(R.string.uninstall_more),
                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                    modifier = Modifier.padding(start = 8.dp, bottom = 6.dp),
                )
                Column(
                    Modifier
                        .fillMaxWidth()
                        .smoothBackground(Palette.Fill, 14.dp)
                        .padding(4.dp),
                ) {
                    if (snapshot?.uninstallBlocked == false) {
                        MenuRow(
                            Glyph.Shield,
                            stringResource(R.string.super_control_apply_uninstall),
                            onClick = onApplyUninstall,
                        )
                    }
                    MenuRow(
                        Glyph.Gear,
                        stringResource(R.string.super_control_exit),
                        onClick = {
                            dialog = if (state.removalUnsupported) {
                                TvDialog.ExitUnsupported
                            } else {
                                TvDialog.Exit
                            }
                        },
                        destructive = true,
                    )
                }
            }
        }

        if (dialog != TvDialog.None) {
            TvDialogCard(
                dialog = dialog,
                onDismiss = { dialog = TvDialog.None },
                onDisableKeepAlive = {
                    dialog = TvDialog.None
                    onKeepAliveChange(false)
                },
                onExit = {
                    dialog = TvDialog.None
                    onExit()
                },
            )
        }
    }
}

private enum class TvDialog { None, DisableKeepAlive, Locked, Exit, ExitUnsupported }

private data class StatusCopy(
    val title: String,
    val hint: String,
    val tone: Color,
    val extra: String?,
    val extraTone: Color,
)

@Composable
private fun statusText(state: UninstallProtectionUiState): StatusCopy {
    val snapshot = state.snapshot
    if (snapshot == null) {
        return StatusCopy(
            title = stringResource(
                if (state.checking) R.string.super_control_checking
                else R.string.super_control_read_failed,
            ),
            hint = "",
            tone = Palette.SecondaryLabel,
            extra = null,
            extraTone = Palette.SecondaryLabel,
        )
    }
    val title = stringResource(
        when (snapshot.level) {
            OwnerStatus.Level.NONE -> R.string.super_control_status_none
            OwnerStatus.Level.ADMIN -> R.string.super_control_status_admin
            OwnerStatus.Level.PROFILE_OWNER -> R.string.super_control_status_profile
            OwnerStatus.Level.DEVICE_OWNER -> R.string.super_control_status_owner
        },
    )
    val hint = stringResource(
        when (snapshot.level) {
            OwnerStatus.Level.NONE -> R.string.super_control_none_hint
            OwnerStatus.Level.ADMIN -> R.string.super_control_admin_hint
            OwnerStatus.Level.PROFILE_OWNER -> R.string.super_control_profile_hint
            OwnerStatus.Level.DEVICE_OWNER -> R.string.super_control_owner_hint
        },
    )
    val tone = when (snapshot.level) {
        OwnerStatus.Level.DEVICE_OWNER -> Palette.Green
        OwnerStatus.Level.PROFILE_OWNER, OwnerStatus.Level.ADMIN -> Palette.Orange
        OwnerStatus.Level.NONE -> Palette.SecondaryLabel
    }
    val extra = when {
        snapshot.uninstallBlocked -> stringResource(R.string.super_control_uninstall_on)
        isOwner(snapshot.level) -> stringResource(R.string.uninstall_uninstall_pending)
        else -> null
    }
    return StatusCopy(
        title = title,
        hint = hint,
        tone = tone,
        extra = extra,
        extraTone = if (snapshot.uninstallBlocked) Palette.Green else Palette.Orange,
    )
}

@Composable
private fun StatusCard(state: UninstallProtectionUiState, copy: StatusCopy) {
    Row(
        Modifier
            .fillMaxWidth()
            .smoothBackground(Palette.Fill, 14.dp)
            .padding(horizontal = 18.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        GlyphIcon(Glyph.Shield, copy.tone, 22.dp)
        Column(Modifier.weight(1f)) {
            BasicText(copy.title, style = Type.Title.copy(color = copy.tone), maxLines = 1)
            if (copy.hint.isNotEmpty()) {
                BasicText(
                    copy.hint,
                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            copy.extra?.let { extra ->
                BasicText(
                    extra,
                    style = Type.Caption.copy(color = copy.extraTone),
                    maxLines = 1,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if (state.checking) {
            BasicText(
                stringResource(R.string.super_control_checking),
                style = Type.Caption.copy(color = Palette.TertiaryLabel),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ProtectionRow(
    glyph: Glyph,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
    trailing: @Composable (focused: Boolean) -> Unit,
    focusRequester: FocusRequester? = null,
) {
    Pressable(
        onClick = onClick,
        enabled = enabled,
        focusRequester = focusRequester,
        focusedScale = 1.02f,
        modifier = Modifier.fillMaxWidth(),
    ) { press ->
        val background by animateColorAsState(
            if (press.focused) Palette.Focus else Color.Transparent,
            tween(130),
            label = "protection-row",
        )
        val foreground = when {
            press.focused -> Palette.OnFocus
            enabled -> Palette.Label
            else -> Palette.TertiaryLabel
        }
        Row(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .smoothBackground(background, 12.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GlyphIcon(glyph, foreground, 19.dp)
            Column(Modifier.weight(1f)) {
                BasicText(
                    title,
                    style = Type.Headline.copy(color = foreground),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                BasicText(
                    subtitle,
                    style = Type.Caption.copy(
                        color = if (press.focused) {
                            Palette.OnFocus.copy(alpha = 0.62f)
                        } else {
                            Palette.SecondaryLabel
                        },
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            trailing(press.focused)
        }
    }
}

@Composable
private fun TvSwitch(on: Boolean, focused: Boolean) {
    val track = when {
        on -> Palette.Green
        focused -> Palette.OnFocus.copy(alpha = 0.22f)
        else -> Palette.FillStrong
    }
    Box(
        Modifier
            .size(width = 42.dp, height = 24.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(track)
            .padding(2.dp),
    ) {
        Box(
            Modifier
                .size(20.dp)
                .align(if (on) Alignment.CenterEnd else Alignment.CenterStart)
                .clip(CircleShape)
                .background(if (on) Palette.Focus else Palette.SecondaryLabel),
        )
    }
}

@Composable
private fun Chevron(focused: Boolean) {
    GlyphIcon(
        Glyph.ChevronRight,
        if (focused) Palette.OnFocus.copy(alpha = 0.7f) else Palette.SecondaryLabel,
        18.dp,
    )
}

@Composable
private fun RowDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp)
            .height(1.dp)
            .background(Palette.Hairline),
    )
}

@Composable
private fun TopButton(glyph: Glyph, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Pressable(
        onClick = onClick,
        enabled = enabled,
        focusedScale = 1.04f,
        label = label,
    ) { press ->
        val background by animateColorAsState(
            if (press.focused) Palette.Focus else Palette.Fill,
            tween(120),
            label = "top-button",
        )
        val foreground = when {
            press.focused -> Palette.OnFocus
            enabled -> Palette.Label
            else -> Palette.TertiaryLabel
        }
        Row(
            Modifier
                .height(40.dp)
                .smoothBackground(background, 10.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlyphIcon(glyph, foreground, 18.dp)
            BasicText(label, style = Type.Callout.copy(color = foreground), maxLines = 1)
        }
    }
}

@Composable
private fun TvDialogCard(
    dialog: TvDialog,
    onDismiss: () -> Unit,
    onDisableKeepAlive: () -> Unit,
    onExit: () -> Unit,
) {
    val title: String
    val message: String
    val confirm: String?
    val destructive: Boolean
    val onConfirm: (() -> Unit)?
    when (dialog) {
        TvDialog.None -> return
        TvDialog.DisableKeepAlive -> {
            title = stringResource(R.string.uninstall_disable_keepalive_title)
            message = stringResource(R.string.uninstall_disable_keepalive_message)
            confirm = stringResource(R.string.uninstall_disable_keepalive_confirm)
            destructive = true
            onConfirm = onDisableKeepAlive
        }
        TvDialog.Locked -> {
            title = stringResource(R.string.uninstall_locked_title)
            message = stringResource(R.string.uninstall_locked_message)
            confirm = null
            destructive = false
            onConfirm = null
        }
        TvDialog.Exit -> {
            title = stringResource(R.string.uninstall_exit_title)
            message = stringResource(R.string.uninstall_exit_message)
            confirm = stringResource(R.string.uninstall_exit_confirm)
            destructive = true
            onConfirm = onExit
        }
        TvDialog.ExitUnsupported -> {
            title = stringResource(R.string.super_control_exit)
            message = stringResource(R.string.super_control_exit_unsupported)
            confirm = null
            destructive = false
            onConfirm = null
        }
    }
    val cancelFocus = remember { FocusRequester() }
    val confirmFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { cancelFocus.requestFocus() }
    }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .widthIn(max = 560.dp)
                .liquidGlass(24.dp)
                .padding(horizontal = 30.dp, vertical = 24.dp),
        ) {
            BasicText(title, style = Type.Title)
            Spacer(Modifier.height(10.dp))
            BasicText(
                message,
                style = Type.Body.copy(color = Palette.SecondaryLabel),
            )
            Spacer(Modifier.height(20.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DialogButton(
                    label = stringResource(
                        if (confirm == null) R.string.uninstall_ok else R.string.uninstall_cancel,
                    ),
                    onClick = onDismiss,
                    focusRequester = cancelFocus,
                    destructive = false,
                )
                if (confirm != null) {
                    DialogButton(
                        label = confirm,
                        onClick = { onConfirm?.invoke() },
                        focusRequester = confirmFocus,
                        destructive = destructive,
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun DialogButton(
    label: String,
    onClick: () -> Unit,
    focusRequester: FocusRequester,
    destructive: Boolean,
) {
    Pressable(
        onClick = onClick,
        focusRequester = focusRequester,
        focusedScale = 1.04f,
        label = label,
    ) { press ->
        val background by animateColorAsState(
            if (press.focused) Palette.Focus else Palette.Fill,
            tween(120),
            label = "dialog-button",
        )
        val foreground = when {
            press.focused -> if (destructive) Color(0xFFD70015) else Palette.OnFocus
            destructive -> Palette.Red
            else -> Palette.Label
        }
        Box(
            Modifier
                .height(42.dp)
                .widthIn(min = 148.dp)
                .smoothBackground(background, 10.dp)
                .padding(horizontal = 18.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(label, style = Type.Headline.copy(color = foreground), maxLines = 1)
        }
    }
}

private fun isOwner(level: OwnerStatus.Level): Boolean =
    level == OwnerStatus.Level.DEVICE_OWNER || level == OwnerStatus.Level.PROFILE_OWNER

private fun keepAliveIsOn(snapshot: OwnerStatus.Snapshot): Boolean =
    !snapshot.revivalSuspended && snapshot.ownAccountCount > 0

@Composable
private fun keepAliveHint(state: UninstallProtectionUiState): String {
    val snapshot = state.snapshot
    if (snapshot == null) {
        return stringResource(
            if (state.checking) R.string.super_control_checking
            else R.string.uninstall_keepalive_unreadable,
        )
    }
    if (!snapshot.accountsReadable) {
        return stringResource(R.string.uninstall_keepalive_unreadable)
    }
    if (snapshot.revivalSuspended && snapshot.ownAccountCount > 0) {
        return stringResource(R.string.uninstall_keepalive_abnormal)
    }
    val on = keepAliveIsOn(snapshot)
    return when {
        on && isOwner(snapshot.level) -> stringResource(R.string.uninstall_keepalive_locked_hint)
        on -> stringResource(R.string.uninstall_keepalive_on_hint)
        else -> stringResource(R.string.uninstall_keepalive_off_hint)
    }
}