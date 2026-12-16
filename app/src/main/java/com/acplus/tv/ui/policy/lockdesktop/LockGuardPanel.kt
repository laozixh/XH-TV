package com.acplus.tv.ui.policy.lockdesktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.acplus.tv.HomeViewModel
import com.acplus.tv.ProductTraits
import com.acplus.tv.R
import com.acplus.tv.policy.PolicyModeCoordinator
import com.acplus.tv.policy.PolicyProduct
import com.acplus.tv.policy.SourceEntrySettings
import com.acplus.tv.settings.Restricted
import com.acplus.tv.settings.RestrictedKind
import com.acplus.tv.system.HisenseLaserPanel
import com.acplus.tv.system.OutputDevice
import com.acplus.tv.ui.components.consumeTaps
import com.acplus.tv.ui.components.dismissOnTap
import com.acplus.tv.ui.components.liquidGlass
import com.acplus.tv.ui.control.BrightnessRow
import com.acplus.tv.ui.control.PollBrightness
import com.acplus.tv.ui.control.RoundButton
import com.acplus.tv.ui.control.VolumeRow
import com.acplus.tv.ui.home.MenuRow
import com.acplus.tv.ui.home.dateText
import com.acplus.tv.ui.home.rememberNow
import com.acplus.tv.ui.home.timeText
import com.acplus.tv.ui.policy.KidsWallPanelContent
import com.acplus.tv.ui.policy.KidsWallWebPage
import com.acplus.tv.ui.policy.ParentCenterQrHint
import com.acplus.tv.ui.policy.parentQrVisible
import com.acplus.tv.ui.theme.Glyph
import com.acplus.tv.ui.theme.Motion
import com.acplus.tv.ui.theme.Type

/**
 * The lock screen's parent panel, opened from the top-right status pill. It borrows Aerial's
 * Control Center model instead of re-implementing a menu: the same top-right drop-in, 300 dp
 * glass, 16 dp padding and scrim, and the same volume and brightness rows Control Center uses in
 * Kids mode. On a phone those two rows are left out: the phone's own quick settings have both.
 * Network and settings stay off the lock screen; the one addition is the children-only
 * Personalize row: the code page Control Center shows on TV, and on a phone the same page
 * directly in a full-screen WebView (a phone has no second device to scan with). When the parent
 * turned on the TV-input switch, the same round input button Control Center puts at the panel's
 * top-left is a TV-use entry like an entertainment icon: it opens the challenge, and the earned
 * session opens Home's input list. The input itself runs outside Aerial, which is why the parent
 * page calls that switch a presentation choice rather than a hard lock. The last row leaves
 * child mode through the parent PIN,
 * and the exit is temporary: screen off or restart restores the lock.
 *
 * Rows are chained with focus properties so Up stops on the first row, Down on the last, and
 * Left/Right never walk out to the dock behind the scrim; the sliders keep Left/Right for their
 * own level. BACK and a tap outside close the panel; the host owns both and returns focus to the
 * pill.
 */
@Composable
fun LockGuardPanel(
    visible: Boolean,
    vm: HomeViewModel,
    onDismiss: () -> Unit,
    onExitChildMode: () -> Unit,
    onSourceEntry: () -> Unit,
) {
    val context = LocalContext.current
    val laser = remember { HisenseLaserPanel.usable(context) }
    // PHONE-SEAM: a phone changes sound and brightness from its own quick settings, so this
    // panel does not repeat those sliders (TV keeps them).
    val showsVolume = remember { !ProductTraits.isPhone && OutputDevice.showsVolume(context) }
    val showsBrightness = remember { !ProductTraits.isPhone && OutputDevice.showsBrightness() }
    // A null level means Aerial cannot change this panel's brightness; its row would fall back to
    // the TV's picture settings, which a child must not reach from the lock screen. Leave it out.
    val hasBrightness = showsBrightness && vm.brightness != null
    val volumeFocus = remember { FocusRequester() }
    val brightnessFocus = remember { FocusRequester() }
    val inputsFocus = remember { FocusRequester() }
    val personalizeFocus = remember { FocusRequester() }
    val exitFocus = remember { FocusRequester() }
    // Children only: an elders-mode TV has no children wallpaper to personalize.
    val personalizeVisible = Restricted.kind == RestrictedKind.Kids
    // The code page replaces the rows inside this panel. BACK leaves the page first; a second
    // BACK (or a tap outside) closes the panel as before. On a phone the page is a full-screen
    // WebView instead, and owns BACK there (closing it returns to this panel).
    var personalizeOpen by remember { mutableStateOf(false) }
    var personalizeWasOpen by remember { mutableStateOf(false) }
    BackHandler(enabled = visible && personalizeOpen && !ProductTraits.isPhone) { personalizeOpen = false }
    LaunchedEffect(visible) { if (!visible) personalizeOpen = false }
    LaunchedEffect(personalizeOpen) {
        if (personalizeOpen) {
            personalizeWasOpen = true
        } else if (personalizeWasOpen) {
            personalizeWasOpen = false
            if (visible) {
                withFrameNanos { }
                runCatching { personalizeFocus.requestFocus() }
            }
        }
    }
    // The switch is the parent's decision; sourceEntriesAllowed() is the same gate Control
    // Center uses, and it no longer requires a running session (the lock screen itself is not
    // Home, so this only reaches the parent panel).
    val policy by PolicyModeCoordinator.state.collectAsState()
    val switchOn by SourceEntrySettings.visible.collectAsState()
    val sources = if (policy.loaded && switchOn && PolicyModeCoordinator.sourceEntriesAllowed()) {
        vm.shownSources.filter { PolicyModeCoordinator.allowsSourceEntry(it.id) }
    } else {
        emptyList()
    }
    val showInputs = sources.isNotEmpty()
    PollBrightness(vm, laser, enabled = visible)
    // The level is not polled on every TV, and the lock screen keeps the view model alive, so read
    // it again when the panel opens rather than showing a stale or missing row.
    LaunchedEffect(visible) {
        if (visible) vm.refreshBrightness()
    }
    // Open on the first control. Sources can arrive a moment after the panel.
    LaunchedEffect(visible, showInputs) {
        if (!visible) return@LaunchedEffect
        withFrameNanos { }
        // Same first control as Control Center's main page: the input button at top-left.
        val target = when {
            showInputs -> inputsFocus
            showsVolume -> volumeFocus
            hasBrightness -> brightnessFocus
            personalizeVisible -> personalizeFocus
            else -> exitFocus
        }
        runCatching { target.requestFocus() }
    }
    // PHONE-SEAM: a phone cannot scan its own screen and needs no second device, so Personalize
    // opens the same wallpaper page the code opens, directly in a full-screen WebView. The panel
    // and its scrim are left out while the page is up; closing it returns to the panel. TV keeps
    // the QR page below, unchanged.
    if (ProductTraits.isPhone && personalizeOpen) {
        KidsWallWebPage(onClose = { personalizeOpen = false })
        return
    }
    // The scrim and the panel animate separately, as Control Center's do: it fades in over the
    // dock while the glass grows out of the corner.
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(220, easing = Motion.EaseOut)),
        exit = fadeOut(tween(180, easing = Motion.EaseOut)),
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .dismissOnTap(onDismiss)
                .background(Color.Black.copy(alpha = 0.28f)),
        )
    }
    Box(
        Modifier.fillMaxSize().padding(top = 24.dp, end = 32.dp),
        contentAlignment = Alignment.TopEnd,
    ) {
        AnimatedVisibility(
            visible = visible,
            // Grows out of the corner where the pill lives; leaves faster than it came.
            enter = fadeIn(tween(200, easing = Motion.EaseOut)) +
                scaleIn(
                    tween(280, easing = Motion.Drawer),
                    initialScale = 0.9f,
                    transformOrigin = TransformOrigin(1f, 0f),
                ),
            exit = fadeOut(tween(160, easing = Motion.EaseOut)) +
                scaleOut(
                    tween(160, easing = Motion.EaseOut),
                    targetScale = 0.95f,
                    transformOrigin = TransformOrigin(1f, 0f),
                ),
        ) {
            val now by rememberNow()
            Box {
                Column(
                    Modifier
                        .width(300.dp)
                        .consumeTaps()
                        // The lock screen's panel sits over the wallpaper alone, the case where
                        // Control Center uses its see-through film glass.
                        .liquidGlass(24.dp, seeThroughFilm = true)
                        .padding(16.dp),
                ) {
                    BasicText(
                        timeText(now),
                        style = Type.SmallClock.copy(fontSize = Type.LargeTitle.fontSize * 1.05f),
                    )
                    BasicText(dateText(now), style = Type.Callout)
                    Spacer(Modifier.height(12.dp))
                    if (personalizeOpen) {
                        // The code page takes the whole panel while it is open; BACK returns here.
                        KidsWallPanelContent(
                            takeFocus = visible,
                            onBack = { personalizeOpen = false },
                        )
                    } else {
                        // The input button sits where Aerial's Control Center puts it: top-left,
                        // under the clock, above the volume slider. It is a quiz entry, not a shortcut
                        // to a list the child could browse before the challenge.
                        if (showInputs) {
                            Row(Modifier.fillMaxWidth()) {
                                RoundButton(
                                    glyph = Glyph.Input,
                                    label = stringResource(R.string.cc_inputs),
                                    focusRequester = inputsFocus,
                                    modifier = Modifier.focusProperties {
                                        up = inputsFocus
                                        down = when {
                                            showsVolume -> volumeFocus
                                            hasBrightness -> brightnessFocus
                                            personalizeVisible -> personalizeFocus
                                            else -> exitFocus
                                        }
                                        left = inputsFocus
                                        right = inputsFocus
                                    },
                                ) {
                                    onDismiss()
                                    onSourceEntry()
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                        if (showsVolume) {
                            VolumeRow(
                                vm = vm,
                                returnTo = volumeFocus,
                                focusRequester = volumeFocus,
                                modifier = Modifier.focusProperties {
                                    up = if (showInputs) inputsFocus else volumeFocus
                                    down = when {
                                        hasBrightness -> brightnessFocus
                                        personalizeVisible -> personalizeFocus
                                        else -> exitFocus
                                    }
                                },
                            )
                            Spacer(Modifier.height(6.dp))
                        }
                        if (hasBrightness) {
                            BrightnessRow(
                                vm = vm,
                                laser = laser,
                                focusRequester = brightnessFocus,
                                modifier = Modifier.focusProperties {
                                    up = when {
                                        showsVolume -> volumeFocus
                                        showInputs -> inputsFocus
                                        else -> brightnessFocus
                                    }
                                    down = if (personalizeVisible) personalizeFocus else exitFocus
                                },
                            )
                            Spacer(Modifier.height(6.dp))
                        }
                        // Children only: the same Personalize door Control Center shows, here
                        // right above the exit row. It opens the phone code page, not an editor.
                        if (personalizeVisible) {
                            MenuRow(
                                glyph = Glyph.Photo,
                                text = stringResource(R.string.cc_personalize),
                                onClick = { personalizeOpen = true },
                                focusRequester = personalizeFocus,
                                modifier = Modifier.focusProperties {
                                    up = when {
                                        hasBrightness -> brightnessFocus
                                        showsVolume -> volumeFocus
                                        showInputs -> inputsFocus
                                        else -> personalizeFocus
                                    }
                                    down = exitFocus
                                    left = personalizeFocus
                                    right = personalizeFocus
                                },
                                trailing = "›",
                            )
                            Spacer(Modifier.height(6.dp))
                        }
                        MenuRow(
                            glyph = Glyph.Shield,
                            text = stringResource(R.string.policy_exit_child_mode),
                            onClick = onExitChildMode,
                            focusRequester = exitFocus,
                            modifier = Modifier.focusProperties {
                                up = if (personalizeVisible) {
                                    personalizeFocus
                                } else {
                                    when {
                                        hasBrightness -> brightnessFocus
                                        showsVolume -> volumeFocus
                                        showInputs -> inputsFocus
                                        else -> exitFocus
                                    }
                                }
                                down = exitFocus
                                left = exitFocus
                                right = exitFocus
                            },
                        )
                        Spacer(Modifier.height(12.dp))
                        // PHONE-SEAM: the phone keeps the TV's parent-center block verbatim; only
                        // the code plate is smaller. A phone cannot scan its own screen, so the
                        // block opens the in-app parent center when tapped. When the mode has no
                        // usable phone surface the block is hidden, and the row keeps the in-app
                        // door reachable.
                        if (ProductTraits.isPhone) {
                            if (parentQrVisible()) {
                                ParentCenterQrHint(
                                    load = visible,
                                    compact = true,
                                    onClick = { PolicyProduct.openParentSettings() },
                                )
                            } else {
                                MenuRow(
                                    glyph = Glyph.Shield,
                                    text = stringResource(R.string.cc_parent_control),
                                    onClick = { PolicyProduct.openParentSettings() },
                                    trailing = "›",
                                )
                            }
                        } else {
                            ParentCenterQrHint(load = visible)
                        }
                    }
                }
            }
        }
    }
}
