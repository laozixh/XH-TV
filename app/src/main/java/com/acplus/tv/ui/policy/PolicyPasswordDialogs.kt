package com.acplus.tv.ui.policy

import android.content.Context
import android.os.Build
import android.text.Html
import android.view.KeyEvent as NativeKeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.acplus.tv.ProductTraits
import com.acplus.tv.R
import com.acplus.tv.policy.PolicyModeCoordinator
import com.acplus.tv.system.Sounds
import com.acplus.tv.ui.PhoneLayout
import com.acplus.tv.ui.components.consumeTaps
import com.acplus.tv.ui.components.dismissOnTap
import com.acplus.tv.ui.components.liquidGlass
import com.acplus.tv.ui.phoneWindowSize
import com.acplus.tv.ui.theme.Palette
import com.acplus.tv.ui.theme.Type
import com.planyourtv.policy.LocalRecovery
import com.planyourtv.policy.PinResult
import java.io.ByteArrayInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val DIALOG_PIN_LENGTH = 6

/** All PIN prompts share one frame so step changes cannot resize or move the glass panel. */
private val PIN_DIALOG_WIDTH = 400.dp
private val PIN_DIALOG_MIN_HEIGHT = 400.dp

/** Pad slots: 0-8 are "1".."9"; the bottom row is close, 0 and delete under them. */
private const val PAD_ZERO = 10
private const val PAD_DELETE = 11
private const val PAD_CLOSE = 12

private val CONFIRM_KEYS = setOf(
    NativeKeyEvent.KEYCODE_DPAD_CENTER,
    NativeKeyEvent.KEYCODE_ENTER,
    NativeKeyEvent.KEYCODE_NUMPAD_ENTER,
    NativeKeyEvent.KEYCODE_BUTTON_A,
    NativeKeyEvent.KEYCODE_BUTTON_SELECT,
)

private val DIALOG_KEYS = CONFIRM_KEYS + setOf(
    NativeKeyEvent.KEYCODE_DPAD_UP,
    NativeKeyEvent.KEYCODE_DPAD_DOWN,
    NativeKeyEvent.KEYCODE_DPAD_LEFT,
    NativeKeyEvent.KEYCODE_DPAD_RIGHT,
)

/** Keys that scroll the legal document, including the channel/page keys many TV remotes send. */
private val LEGAL_SCROLL_KEYS = setOf(
    NativeKeyEvent.KEYCODE_DPAD_UP,
    NativeKeyEvent.KEYCODE_DPAD_DOWN,
    NativeKeyEvent.KEYCODE_CHANNEL_UP,
    NativeKeyEvent.KEYCODE_CHANNEL_DOWN,
    NativeKeyEvent.KEYCODE_PAGE_UP,
    NativeKeyEvent.KEYCODE_PAGE_DOWN,
)

private val LEGAL_SCROLL_DOWN_KEYS = setOf(
    NativeKeyEvent.KEYCODE_DPAD_DOWN,
    NativeKeyEvent.KEYCODE_CHANNEL_DOWN,
    NativeKeyEvent.KEYCODE_PAGE_DOWN,
)

private val LEGAL_PAGE_KEYS = setOf(
    NativeKeyEvent.KEYCODE_CHANNEL_UP,
    NativeKeyEvent.KEYCODE_CHANNEL_DOWN,
    NativeKeyEvent.KEYCODE_PAGE_UP,
    NativeKeyEvent.KEYCODE_PAGE_DOWN,
)

/**
 * Where a d-pad move lands on the PIN pad. The bottom row mirrors the columns above it: close
 * under 7, 0 under 8 and delete under 9. Every move that leaves the pad is clamped, so no
 * direction can strand focus on a hole.
 */
private fun movePadSelection(index: Int, keyCode: Int): Int = when (keyCode) {
    NativeKeyEvent.KEYCODE_DPAD_UP -> when {
        index in 3..8 -> index - 3
        index in 0..2 -> index
        index == PAD_CLOSE -> 6
        index == PAD_ZERO -> 7
        index == PAD_DELETE -> 8
        else -> index
    }
    NativeKeyEvent.KEYCODE_DPAD_DOWN -> when {
        index in 0..5 -> index + 3
        index == 6 -> PAD_CLOSE
        index == 7 -> PAD_ZERO
        index == 8 -> PAD_DELETE
        else -> index
    }
    NativeKeyEvent.KEYCODE_DPAD_LEFT -> when {
        index in 0..8 && index % 3 > 0 -> index - 1
        index == PAD_DELETE -> PAD_ZERO
        index == PAD_ZERO -> PAD_CLOSE
        else -> index
    }
    NativeKeyEvent.KEYCODE_DPAD_RIGHT -> when {
        index in 0..8 && index % 3 < 2 -> index + 1
        index == PAD_CLOSE -> PAD_ZERO
        index == PAD_ZERO -> PAD_DELETE
        else -> index
    }
    else -> index
}

/**
 * Shared modal frame, drawn inside the parent center's own window like Aerial's PinPad instead
 * of a separate Dialog window. A Dialog gets its own window, and the first remote presses after
 * it opened were sometimes delivered before that window settled, so the keypad felt dead for a
 * moment. Keys now travel through the parent center's always-focused root, which routes them
 * here; the PIN keys are drawn from a selection index, so the first highlight is part of the
 * very first frame and no focus traversal is involved.
 */
@Composable
private fun PolicyDialogRoot(
    maxWidth: Dp,
    keyRouter: PolicyDialogKeyRouter,
    onDismiss: () -> Unit,
    dismissible: () -> Boolean,
    onKey: (NativeKeyEvent) -> Boolean,
    fixedWidth: Boolean = false,
    minHeight: Dp = 0.dp,
    // PHONE-SEAM: single-step prompts hug their keypad instead of claiming the window width.
    // Multi-step prompts keep the fixed frame so the glass does not resize between steps.
    compactPhone: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val current by rememberUpdatedState(onKey)
    DisposableEffect(keyRouter) {
        val registration: (NativeKeyEvent) -> Boolean = { current(it) }
        keyRouter.attach(registration)
        // Only clear our own slot: a prompt that replaces another in the same frame must not
        // have its registration removed by the one that left.
        onDispose { keyRouter.detach(registration) }
    }
    // Touch shells (phone / tablet) never route keys through the parent center's catcher, so
    // the prompt itself owns BACK; the TV keeps its router path and is handled above.
    BackHandler(enabled = dismissible()) { onDismiss() }
    // PHONE-SEAM: every prompt was sized for a 960dp canvas — some fixed at 400dp, others up to
    // 900dp. A phone takes the window width inside the sheet margin, keeps its stable PIN height
    // even when scrolled, and scrolls its body because the longest prompt is taller than a
    // portrait phone. PIN prompts keep the TV's fixed width on a phone too: filling a tablet's
    // width left wide empty margins around the much narrower keypad. TV keeps the exact frame.
    val phone = ProductTraits.isPhone
    val widthModifier = when {
        phone && fixedWidth && compactPhone ->
            Modifier.widthIn(max = maxWidth).wrapContentWidth().padding(horizontal = PhoneLayout.sheetMargin)
        phone && fixedWidth ->
            Modifier.widthIn(max = maxWidth).fillMaxWidth().padding(horizontal = PhoneLayout.sheetMargin)
        phone -> Modifier.fillMaxWidth().padding(horizontal = PhoneLayout.sheetMargin)
        fixedWidth -> Modifier.width(maxWidth)
        else -> Modifier.widthIn(max = maxWidth)
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .dismissOnTap { if (dismissible()) onDismiss() },
        contentAlignment = Alignment.Center,
    ) {
        Box {
            Column(
                modifier = Modifier
                    .then(widthModifier)
                    .heightIn(min = minHeight)
                    .then(if (phone) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                    .consumeTaps()
                    .liquidGlass(24.dp)
                    .padding(
                        start = if (phone) 20.dp else 28.dp,
                        end = if (phone) 20.dp else 28.dp,
                        top = 22.dp,
                        bottom = 22.dp,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
                content = content,
            )
        }
    }
}

/** Width left inside a phone dialog's card, for full-bleed action tiles. */
@Composable
private fun phoneDialogContentWidth(): Dp =
    phoneWindowSize().first - (PhoneLayout.sheetMargin + 20.dp) * 2

/**
 * Fixed frame shared by every PIN prompt. The dialog used to size itself to its content, so
 * hiding a description or switching to a shorter step made the glass panel shrink and re-center
 * between steps. Keep the outer frame stable; only the content inside changes.
 */
@Composable
private fun PolicyPinDialogRoot(
    keyRouter: PolicyDialogKeyRouter,
    onDismiss: () -> Unit,
    dismissible: () -> Boolean,
    onKey: (NativeKeyEvent) -> Boolean,
    minHeight: Dp = PIN_DIALOG_MIN_HEIGHT,
    compactPhone: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    PolicyDialogRoot(
        maxWidth = PIN_DIALOG_WIDTH,
        keyRouter = keyRouter,
        onDismiss = onDismiss,
        dismissible = dismissible,
        onKey = onKey,
        fixedWidth = true,
        minHeight = minHeight,
        compactPhone = compactPhone,
        content = content,
    )
}

/**
 * PHONE-SEAM: the parent's temporary exit from child mode. The lock screen's own pad fills the
 * window and sits straight on the clock; this card is the same glass frame as the parent
 * center's PIN prompts (touch keypad, top-right close anchor), sized to the keypad so it reads
 * as a small modal instead of a full-screen overlay.
 */
@Composable
internal fun PolicyExitChildModePinDialog(
    enteredLength: Int,
    errorRes: Int?,
    busy: Boolean,
    onDigit: (Char) -> Unit,
    onErase: () -> Unit,
    onRecovery: () -> Unit,
    onDismiss: () -> Unit,
) {
    // The card is touch-only; the lock screen keeps its own key handling.
    val keyRouter = remember { PolicyDialogKeyRouter() }
    PolicyPinDialogRoot(
        keyRouter = keyRouter,
        onDismiss = onDismiss,
        dismissible = { !busy },
        onKey = { false },
        // A single step: no frame to stabilise, so the card hugs the keypad and drops the
        // reserved height that left blank glass below the bottom row.
        minHeight = 0.dp,
        compactPhone = true,
    ) {
        BasicText(stringResource(R.string.policy_parent_pin_prompt), style = Type.Title)
        Spacer(Modifier.height(12.dp))
        PolicyPinDots(enteredLength, DIALOG_PIN_LENGTH)
        Spacer(Modifier.height(6.dp))
        BasicText(
            errorRes?.let { stringResource(it) } ?: " ",
            style = Type.Caption.copy(color = Palette.Red),
        )
        Spacer(Modifier.height(8.dp))
        DialogPinPad(selected = -1, onDigit = onDigit, onErase = onErase, onClose = onDismiss)
        // The full-window pad offered the recovery code here; keep it reachable from the
        // compact prompt too, a parent who forgot the PIN has no other way out of child mode.
        Spacer(Modifier.height(6.dp))
        BasicText(
            stringResource(R.string.policy_recovery_key),
            style = Type.Caption.copy(color = Palette.Focus),
            // Touch target first: padding applied after the pointer node is inside the hit area.
            modifier = Modifier
                .pointerInput(Unit) { detectTapGestures { if (!busy) onRecovery() } }
                .padding(horizontal = 24.dp, vertical = 10.dp),
        )
    }
}

/** Back closes a dialog unless a save is in flight. */
private fun handleBackKey(e: NativeKeyEvent, enabled: Boolean, onDismiss: () -> Unit): Boolean {
    if (e.keyCode != NativeKeyEvent.KEYCODE_BACK) return false
    if (e.action == NativeKeyEvent.ACTION_DOWN && e.repeatCount == 0 && enabled) onDismiss()
    return true
}

/**
 * Carries remote keys from the parent center's key catcher to the PIN prompt drawn in that same
 * window. The prompt has no focusable of its own, so the key catcher stays focused. Presses that
 * arrive between the state change that opened the prompt and its first composition (normally
 * under a frame, longer while the TV is busy) are kept and replayed, so a fast second press is
 * not swallowed.
 */
internal class PolicyDialogKeyRouter {
    private var handler: ((NativeKeyEvent) -> Boolean)? = null
    private val pending = mutableListOf<NativeKeyEvent>()

    fun dispatch(event: NativeKeyEvent): Boolean {
        val target = handler
        if (target == null) {
            pending += event
            return true
        }
        return target(event)
    }

    fun attach(target: (NativeKeyEvent) -> Boolean) {
        handler = target
        if (pending.isEmpty()) return
        val replay = pending.toList()
        pending.clear()
        replay.forEach { target(it) }
    }

    fun detach(target: (NativeKeyEvent) -> Boolean) {
        if (handler === target) handler = null
    }

    fun clear() {
        handler = null
        pending.clear()
    }
}

/** A stateless key/button that shows the selection from the index instead of the focus state. */
@Composable
private fun DialogTile(
    label: String,
    focused: Boolean,
    width: Dp,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    val background = when {
        focused -> Palette.Focus
        primary -> Palette.FillStrong
        else -> Palette.Fill
    }
    Box(
        modifier = Modifier
            .width(width)
            .height(48.dp)
            .graphicsLayer {
                scaleX = if (focused) 1.05f else 1f
                scaleY = scaleX
            }
            .clip(RoundedCornerShape(13.dp))
            .background(background)
            .pointerInput(Unit) { detectTapGestures { onClick() } }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            label,
            style = Type.Headline.copy(
                color = if (focused) Palette.OnFocus else Palette.Label,
                textAlign = TextAlign.Center,
            ),
        )
    }
}

/**
 * Reserves a stable subtitle slot so switching steps or languages cannot move the PIN dots and
 * keypad. Two lines is the common height; longer translations may still grow the slot.
 */
@Composable
private fun DialogSubtitle(text: String, style: TextStyle, minHeight: Dp = 32.dp) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight),
        contentAlignment = Alignment.TopCenter,
    ) {
        BasicText(text, style = style)
    }
}

@Composable
private fun DialogPinPad(
    selected: Int,
    onDigit: (Char) -> Unit,
    onErase: () -> Unit,
    onClose: () -> Unit,
) {
    val rows = listOf("123", "456", "789")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEachIndexed { rowIndex, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEachIndexed { colIndex, digit ->
                    DialogTile(
                        label = digit.toString(),
                        focused = selected == rowIndex * 3 + colIndex,
                        width = 74.dp,
                        onClick = { onDigit(digit) },
                    )
                }
            }
        }
        // The bottom row fills every column of the grid: close under 7, 0 under 8 and delete
        // under 9. Nothing hangs below the pad, so the keys read as one aligned block.
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogTile(
                label = stringResource(R.string.policy_parent_close),
                focused = selected == PAD_CLOSE,
                width = 74.dp,
                onClick = onClose,
            )
            DialogTile(
                label = "0",
                focused = selected == PAD_ZERO,
                width = 74.dp,
                onClick = { onDigit('0') },
            )
            DialogTile(
                label = stringResource(R.string.policy_delete),
                focused = selected == PAD_DELETE,
                width = 74.dp,
                onClick = onErase,
            )
        }
    }
}

/** True when this key is a d-pad/OK key the dialogs consume, so key-up never leaks behind. */
private fun NativeKeyEvent.isDialogKey(): Boolean = keyCode in DIALOG_KEYS

/**
 * Parent-center change-password flow. When the parent center already holds a verified PIN
 * (temporary unlock or this screen's gate), [knownOldPin] skips the redundant repeat and the
 * dialog starts at the new PIN. Without it the old PIN is still required.
 */
@Composable
internal fun PolicyChangePinDialog(
    keyRouter: PolicyDialogKeyRouter,
    onDismiss: () -> Unit,
    knownOldPin: String? = null,
    onSave: (oldPin: String, newPin: String, onResult: (Boolean) -> Unit) -> Unit,
) {
    val trustedOldPin = knownOldPin?.takeIf {
        it.length == DIALOG_PIN_LENGTH && it.all { ch -> ch in '0'..'9' }
    }
    var step by remember { mutableStateOf(if (trustedOldPin != null) 1 else 0) }
    var entered by remember { mutableStateOf("") }
    var oldPin by remember { mutableStateOf(trustedOldPin.orEmpty()) }
    var firstNew by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    fun type(digit: Char) {
        if (busy || entered.length >= DIALOG_PIN_LENGTH) return
        entered += digit
        error = null
        if (entered.length == DIALOG_PIN_LENGTH) {
            val candidate = entered
            entered = ""
            when (step) {
                0 -> {
                    busy = true
                    scope.launch {
                        val result = withContext(Dispatchers.Default) {
                            PolicyModeCoordinator.verifyPin(candidate)
                        }
                        busy = false
                        if (result == PinResult.OK) {
                            oldPin = candidate
                            selected = 0
                            step = 1
                        } else {
                            error = R.string.policy_wrong_pin
                        }
                    }
                }
                1 -> {
                    firstNew = candidate
                    selected = 0
                    step = 2
                }
                2 -> {
                    if (candidate != firstNew) {
                        error = R.string.policy_setup_pin_mismatch
                    } else {
                        busy = true
                        onSave(oldPin, candidate) { ok ->
                            busy = false
                            if (ok) onDismiss() else error = R.string.policy_wrong_pin
                        }
                    }
                }
            }
        }
    }

    fun erase() {
        if (!busy && entered.isNotEmpty()) {
            entered = entered.dropLast(1)
            error = null
        }
    }

    fun activate() {
        if (busy) return
        Sounds.select()
        when (selected) {
            in 0..8 -> type('1' + selected)
            PAD_ZERO -> type('0')
            PAD_DELETE -> erase()
            PAD_CLOSE -> onDismiss()
        }
    }

    fun handleKey(e: NativeKeyEvent): Boolean {
        if (handleBackKey(e, !busy, onDismiss)) return true
        if (e.keyCode in NativeKeyEvent.KEYCODE_0..NativeKeyEvent.KEYCODE_9) {
            if (e.action == NativeKeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                type('0' + (e.keyCode - NativeKeyEvent.KEYCODE_0))
            }
            return true
        }
        if (e.keyCode == NativeKeyEvent.KEYCODE_DEL) {
            if (e.action == NativeKeyEvent.ACTION_DOWN && e.repeatCount == 0) erase()
            return true
        }
        if (e.action != NativeKeyEvent.ACTION_DOWN) return e.isDialogKey()
        return when (e.keyCode) {
            NativeKeyEvent.KEYCODE_DPAD_UP,
            NativeKeyEvent.KEYCODE_DPAD_DOWN,
            NativeKeyEvent.KEYCODE_DPAD_LEFT,
            NativeKeyEvent.KEYCODE_DPAD_RIGHT,
            -> {
                // Repeats count too: holding a direction must keep moving like focus traversal.
                val next = movePadSelection(selected, e.keyCode)
                if (next != selected) {
                    selected = next
                    Sounds.focusMoved()
                }
                true
            }
            in CONFIRM_KEYS -> {
                if (e.repeatCount == 0) activate()
                true
            }
            else -> false
        }
    }

    PolicyPinDialogRoot(
        keyRouter = keyRouter,
        onDismiss = onDismiss,
        dismissible = { !busy },
        onKey = ::handleKey,
    ) {
        BasicText(stringResource(R.string.policy_parent_change_pin), style = Type.Title)
        Spacer(Modifier.height(6.dp))
        DialogSubtitle(
            text = stringResource(
                when (step) {
                    0 -> R.string.policy_parent_old_pin
                    1 -> R.string.policy_parent_new_pin
                    else -> R.string.policy_setup_pin_again
                },
            ),
            style = Type.Body,
        )
        Spacer(Modifier.height(12.dp))
        PolicyPinDots(entered.length, DIALOG_PIN_LENGTH)
        Spacer(Modifier.height(6.dp))
        BasicText(
            error?.let { stringResource(it) } ?: " ",
            style = Type.Caption.copy(color = Palette.Red),
        )
        Spacer(Modifier.height(8.dp))
        DialogPinPad(selected, ::type, ::erase, onClose = { if (!busy) onDismiss() })
    }
}

/**
 * One-time speech disclosure before the first child-mode enable.
 *
 * Local quizzes default to keyless Bing speech, which sends question, option, answer and
 * explanation text to Microsoft. The parent can keep that default or turn reading off here;
 * either choice still turns child mode on. The notice is separate from the parent PIN so the
 * data flow is not buried in the PIN copy, and its version is recorded so later enables do not
 * ask again.
 */
@Composable
internal fun PolicySpeechConsentDialog(
    keyRouter: PolicyDialogKeyRouter,
    onContinue: (useBing: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var useBing by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf(2) } // 0 toggle, 1 cancel, 2 continue

    fun activate() {
        Sounds.select()
        when (selected) {
            0 -> useBing = !useBing
            1 -> onDismiss()
            else -> onContinue(useBing)
        }
    }

    fun moveTo(next: Int) {
        if (next == selected) return
        selected = next
        Sounds.focusMoved()
    }

    fun handleKey(e: NativeKeyEvent): Boolean {
        if (handleBackKey(e, true, onDismiss)) return true
        if (e.action != NativeKeyEvent.ACTION_DOWN) return e.isDialogKey()
        return when (e.keyCode) {
            NativeKeyEvent.KEYCODE_DPAD_LEFT -> {
                if (selected == 2) moveTo(1)
                true
            }
            NativeKeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (selected == 1) moveTo(2)
                true
            }
            NativeKeyEvent.KEYCODE_DPAD_UP -> {
                if (selected != 0) moveTo(0)
                true
            }
            NativeKeyEvent.KEYCODE_DPAD_DOWN -> {
                if (selected == 0) moveTo(2)
                true
            }
            in CONFIRM_KEYS -> {
                if (e.repeatCount == 0) activate()
                true
            }
            else -> false
        }
    }

    PolicyDialogRoot(
        maxWidth = 760.dp,
        keyRouter = keyRouter,
        onDismiss = onDismiss,
        dismissible = { true },
        onKey = ::handleKey,
    ) {
        BasicText(
            stringResource(R.string.policy_v6_speech_consent_title),
            style = Type.Title,
        )
        Spacer(Modifier.height(10.dp))
        BasicText(
            stringResource(R.string.policy_v6_speech_consent_positioning),
            style = Type.Body.copy(fontSize = 13.sp, lineHeight = 18.sp, color = Palette.Orange),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        ConsentPoint(stringResource(R.string.policy_v6_speech_consent_data))
        Spacer(Modifier.height(6.dp))
        ConsentPoint(stringResource(R.string.policy_v6_speech_consent_stability))
        Spacer(Modifier.height(6.dp))
        ConsentPoint(stringResource(R.string.policy_v6_speech_consent_personal))
        Spacer(Modifier.height(8.dp))
        BasicText(
            stringResource(R.string.policy_v6_speech_consent_hint),
            style = Type.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp, color = Palette.SecondaryLabel),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (selected == 0) Palette.FillStrong else Color.Transparent)
                .pointerInput(Unit) {
                    detectTapGestures {
                        useBing = !useBing
                        Sounds.select()
                    }
                }
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (useBing) Palette.Green else Color.Transparent)
                    .border(
                        width = 1.5.dp,
                        color = if (selected == 0) Palette.Focus else Palette.TertiaryLabel,
                        shape = RoundedCornerShape(5.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (useBing) {
                    BasicText(
                        "✓",
                        style = Type.Headline.copy(fontSize = 13.sp, color = Palette.Background),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            BasicText(
                stringResource(R.string.policy_v6_speech_consent_toggle),
                style = Type.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, color = Palette.Label),
            )
        }
        Spacer(Modifier.height(12.dp))
        if (ProductTraits.isPhone) {
            // PHONE-SEAM: the 160dp + 300dp pair does not fit a phone card, so it stacks.
            val width = phoneDialogContentWidth()
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DialogTile(
                    label = stringResource(R.string.policy_v6_speech_consent_cancel),
                    focused = selected == 1,
                    width = width,
                    onClick = {
                        Sounds.select()
                        onDismiss()
                    },
                )
                DialogTile(
                    label = stringResource(R.string.policy_v6_speech_consent_continue),
                    focused = selected == 2,
                    width = width,
                    primary = true,
                    onClick = {
                        Sounds.select()
                        onContinue(useBing)
                    },
                )
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DialogTile(
                    label = stringResource(R.string.policy_v6_speech_consent_cancel),
                    focused = selected == 1,
                    width = 160.dp,
                    onClick = {
                        Sounds.select()
                        onDismiss()
                    },
                )
                DialogTile(
                    label = stringResource(R.string.policy_v6_speech_consent_continue),
                    focused = selected == 2,
                    width = 300.dp,
                    primary = true,
                    onClick = {
                        Sounds.select()
                        onContinue(useBing)
                    },
                )
            }
        }
    }
}

/**
 * First-run local enable. The switch checks for a parent PIN first; this dialog asks for one
 * twice and shows the one-time recovery code before child mode is switched on. The interaction
 * mirrors [com.acplus.tv.ui.policy.PolicySetupScreen] so the PIN UI is the same on both paths.
 */
@Composable
internal fun PolicyInitialPinDialog(
    keyRouter: PolicyDialogKeyRouter,
    onDismiss: () -> Unit,
    onSave: (pin: String, recoveryCode: String, onResult: (Boolean) -> Unit) -> Unit,
) {
    var step by remember { mutableStateOf(0) } // 0 PIN, 1 confirm, 2 recovery
    var entered by remember { mutableStateOf("") }
    var firstPin by remember { mutableStateOf("") }
    var recoveryCode by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(0) }

    fun advance(candidate: String) {
        when (step) {
            0 -> {
                firstPin = candidate
                entered = ""
                error = null
                selected = 0
                step = 1
            }
            1 -> {
                if (candidate != firstPin) {
                    entered = ""
                    error = R.string.policy_setup_pin_mismatch
                } else {
                    entered = ""
                    error = null
                    recoveryCode = LocalRecovery.newCode()
                    selected = PAD_CLOSE
                    step = 2
                }
            }
        }
    }

    fun type(digit: Char) {
        if (busy || step >= 2 || entered.length >= DIALOG_PIN_LENGTH) return
        entered += digit
        error = null
        if (entered.length == DIALOG_PIN_LENGTH) advance(entered)
    }

    fun erase() {
        if (!busy && step < 2 && entered.isNotEmpty()) {
            entered = entered.dropLast(1)
            error = null
        }
    }

    fun save() {
        if (busy) return
        busy = true
        error = null
        onSave(firstPin, recoveryCode) { ok ->
            busy = false
            if (!ok) error = R.string.policy_v6_save_failed
        }
    }

    fun activate() {
        if (busy) return
        Sounds.select()
        if (step >= 2) {
            save()
            return
        }
        when (selected) {
            in 0..8 -> type('1' + selected)
            PAD_ZERO -> type('0')
            PAD_DELETE -> erase()
            PAD_CLOSE -> onDismiss()
        }
    }

    fun handleKey(e: NativeKeyEvent): Boolean {
        if (handleBackKey(e, !busy, onDismiss)) return true
        if (step >= 2) {
            if (e.action != NativeKeyEvent.ACTION_DOWN || e.repeatCount != 0) {
                return e.isDialogKey()
            }
            if (e.keyCode in CONFIRM_KEYS) {
                activate()
                return true
            }
            return e.isDialogKey()
        }
        if (e.keyCode in NativeKeyEvent.KEYCODE_0..NativeKeyEvent.KEYCODE_9) {
            if (e.action == NativeKeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                type('0' + (e.keyCode - NativeKeyEvent.KEYCODE_0))
            }
            return true
        }
        if (e.keyCode == NativeKeyEvent.KEYCODE_DEL) {
            if (e.action == NativeKeyEvent.ACTION_DOWN && e.repeatCount == 0) erase()
            return true
        }
        if (e.action != NativeKeyEvent.ACTION_DOWN) return e.isDialogKey()
        return when (e.keyCode) {
            NativeKeyEvent.KEYCODE_DPAD_UP,
            NativeKeyEvent.KEYCODE_DPAD_DOWN,
            NativeKeyEvent.KEYCODE_DPAD_LEFT,
            NativeKeyEvent.KEYCODE_DPAD_RIGHT,
            -> {
                // Repeats count too: holding a direction must keep moving like focus traversal.
                val next = movePadSelection(selected, e.keyCode)
                if (next != selected) {
                    selected = next
                    Sounds.focusMoved()
                }
                true
            }
            in CONFIRM_KEYS -> {
                if (e.repeatCount == 0) activate()
                true
            }
            else -> false
        }
    }

    PolicyPinDialogRoot(
        keyRouter = keyRouter,
        onDismiss = onDismiss,
        dismissible = { !busy },
        onKey = ::handleKey,
    ) {
        BasicText(
            stringResource(
                when (step) {
                    0 -> R.string.policy_setup_pin_title
                    1 -> R.string.policy_setup_pin_again
                    else -> R.string.policy_setup_recovery_title
                },
            ),
            style = Type.Title,
        )
        Spacer(Modifier.height(6.dp))
        DialogSubtitle(
            text = stringResource(
                when (step) {
                    0 -> R.string.policy_setup_body
                    1 -> R.string.policy_setup_pin_again_hint
                    else -> R.string.policy_setup_recovery_body
                },
            ),
            style = Type.Caption.copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(12.dp))
        if (step < 2) {
            PolicyPinDots(entered.length, DIALOG_PIN_LENGTH)
            Spacer(Modifier.height(6.dp))
            BasicText(
                error?.let { stringResource(it) } ?: " ",
                style = Type.Caption.copy(color = Palette.Red),
            )
            Spacer(Modifier.height(8.dp))
            DialogPinPad(selected, ::type, ::erase, onClose = { if (!busy) onDismiss() })
        } else {
            BasicText(recoveryCode, style = Type.LargeTitle.copy(color = Palette.Focus))
            Spacer(Modifier.height(12.dp))
            BasicText(
                error?.let { stringResource(it) } ?: " ",
                style = Type.Caption.copy(color = Palette.Red),
            )
            Spacer(Modifier.height(8.dp))
            DialogTile(
                label = stringResource(R.string.policy_setup_recovery_saved),
                focused = selected == PAD_CLOSE,
                width = 280.dp,
                primary = true,
                onClick = ::save,
            )
        }
    }
}

/** One-time sync of a locally changed PIN to the cloud; the TV never stores the plaintext. */
@Composable
internal fun PolicySyncPinDialog(
    keyRouter: PolicyDialogKeyRouter,
    onDismiss: () -> Unit,
    onSync: (pin: String, onResult: (Boolean) -> Unit) -> Unit,
) {
    var entered by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    fun submit(candidate: String) {
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                PolicyModeCoordinator.verifyPin(candidate)
            }
            if (result != PinResult.OK) {
                busy = false
                error = R.string.policy_wrong_pin
                return@launch
            }
            onSync(candidate) { ok ->
                busy = false
                if (ok) onDismiss() else error = R.string.policy_parent_pin_sync_failed
            }
        }
    }

    fun type(digit: Char) {
        if (busy || entered.length >= DIALOG_PIN_LENGTH) return
        entered += digit
        error = null
        if (entered.length == DIALOG_PIN_LENGTH) {
            val candidate = entered
            entered = ""
            submit(candidate)
        }
    }

    fun erase() {
        if (!busy && entered.isNotEmpty()) {
            entered = entered.dropLast(1)
            error = null
        }
    }

    fun activate() {
        if (busy) return
        Sounds.select()
        when (selected) {
            in 0..8 -> type('1' + selected)
            PAD_ZERO -> type('0')
            PAD_DELETE -> erase()
            PAD_CLOSE -> onDismiss()
        }
    }

    fun handleKey(e: NativeKeyEvent): Boolean {
        if (handleBackKey(e, !busy, onDismiss)) return true
        if (e.keyCode in NativeKeyEvent.KEYCODE_0..NativeKeyEvent.KEYCODE_9) {
            if (e.action == NativeKeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                type('0' + (e.keyCode - NativeKeyEvent.KEYCODE_0))
            }
            return true
        }
        if (e.keyCode == NativeKeyEvent.KEYCODE_DEL) {
            if (e.action == NativeKeyEvent.ACTION_DOWN && e.repeatCount == 0) erase()
            return true
        }
        if (e.action != NativeKeyEvent.ACTION_DOWN) return e.isDialogKey()
        return when (e.keyCode) {
            NativeKeyEvent.KEYCODE_DPAD_UP,
            NativeKeyEvent.KEYCODE_DPAD_DOWN,
            NativeKeyEvent.KEYCODE_DPAD_LEFT,
            NativeKeyEvent.KEYCODE_DPAD_RIGHT,
            -> {
                // Repeats count too: holding a direction must keep moving like focus traversal.
                val next = movePadSelection(selected, e.keyCode)
                if (next != selected) {
                    selected = next
                    Sounds.focusMoved()
                }
                true
            }
            in CONFIRM_KEYS -> {
                if (e.repeatCount == 0) activate()
                true
            }
            else -> false
        }
    }

    PolicyPinDialogRoot(
        keyRouter = keyRouter,
        onDismiss = onDismiss,
        dismissible = { !busy },
        onKey = ::handleKey,
    ) {
        BasicText(stringResource(R.string.policy_parent_pin_sync), style = Type.Title)
        Spacer(Modifier.height(6.dp))
        BasicText(
            stringResource(R.string.policy_parent_pin_sync_hint),
            style = Type.Body,
        )
        Spacer(Modifier.height(4.dp))
        BasicText(stringResource(R.string.policy_parent_old_pin), style = Type.Caption)
        Spacer(Modifier.height(10.dp))
        PolicyPinDots(entered.length, DIALOG_PIN_LENGTH)
        Spacer(Modifier.height(6.dp))
        BasicText(
            error?.let { stringResource(it) } ?: " ",
            style = Type.Caption.copy(color = Palette.Red),
        )
        Spacer(Modifier.height(8.dp))
        DialogPinPad(selected, ::type, ::erase, onClose = { if (!busy) onDismiss() })
    }
}

/**
 * One-time remote-management notice. It separates the free/open-source TV app from the
 * commercial hosted service provided in 家长端, and requires one agreement checkbox before
 * the TV starts the bind flow. Focus defaults to "stay local"; the primary action validates
 * the checkbox instead of treating a single OK press as consent. The agreement link opens the
 * same offline legal document the phone page uses, so consent is never asked for unseen terms.
 */
@Composable
internal fun PolicyCloudConsentDialog(
    keyRouter: PolicyDialogKeyRouter,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    // PHONE-SEAM: the phone parent center is a light touch page, so it renders the same notice
    // with the same strings/actions in its own light style. TV keeps this glass dialog exactly.
    if (ProductTraits.isPhone) {
        PhoneCloudConsentDialog(onAccept = onAccept, onDismiss = onDismiss, onBack = onBack)
        return
    }
    // 0 = checkbox, 1 = legal link, 2 = stay local, 3 = continue
    var selected by remember { mutableStateOf(2) }
    var accepted by remember { mutableStateOf(false) }
    var showCheckError by remember { mutableStateOf(false) }
    var legalOpen by remember { mutableStateOf(false) }

    if (legalOpen) {
        PolicyLegalDialog(
            keyRouter = keyRouter,
            onDismiss = {
                legalOpen = false
                selected = 1
            },
        )
        return
    }

    fun toggleCheck() {
        accepted = !accepted
        if (accepted) {
            showCheckError = false
            // Ticking the box is the last thing asked for; move the selection to the primary
            // action so one more OK press continues instead of leaving focus on the checkbox.
            selected = 3
        }
        Sounds.select()
    }

    fun activate() {
        when (selected) {
            0 -> toggleCheck()
            1 -> {
                Sounds.select()
                legalOpen = true
            }
            2 -> {
                Sounds.select()
                onDismiss()
            }
            else -> {
                if (!accepted) {
                    showCheckError = true
                    selected = 0
                    Sounds.limit()
                } else {
                    Sounds.select()
                    onAccept()
                }
            }
        }
    }

    fun moveTo(next: Int) {
        if (next == selected) return
        selected = next
        Sounds.focusMoved()
    }

    fun handleKey(e: NativeKeyEvent): Boolean {
        if (handleBackKey(e, true, onDismiss)) return true
        if (e.action != NativeKeyEvent.ACTION_DOWN) return e.isDialogKey()
        return when (e.keyCode) {
            NativeKeyEvent.KEYCODE_DPAD_LEFT -> {
                if (selected == 3) moveTo(2)
                true
            }
            NativeKeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (selected == 2) moveTo(3)
                true
            }
            NativeKeyEvent.KEYCODE_DPAD_UP -> {
                when (selected) {
                    3, 2 -> moveTo(1)
                    1 -> moveTo(0)
                }
                true
            }
            NativeKeyEvent.KEYCODE_DPAD_DOWN -> {
                when (selected) {
                    0 -> moveTo(1)
                    1 -> moveTo(2)
                }
                true
            }
            in CONFIRM_KEYS -> {
                if (e.repeatCount == 0) activate()
                true
            }
            else -> false
        }
    }

    PolicyDialogRoot(
        maxWidth = 760.dp,
        keyRouter = keyRouter,
        onDismiss = onDismiss,
        dismissible = { true },
        onKey = ::handleKey,
    ) {
        BasicText(
            stringResource(R.string.policy_v6_consent_title),
            style = Type.Title.copy(fontSize = 22.sp),
        )
        Spacer(Modifier.height(4.dp))
        BasicText(
            stringResource(R.string.policy_v6_consent_subtitle),
            style = Type.Caption.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = Palette.SecondaryLabel,
                textAlign = TextAlign.Center,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        // A plain two-column comparison, not two cards: the common misread was that these were
        // tabs or buttons. A hairline divider and inline badges make the block read as reference
        // text, while the only focusable controls stay at the bottom of the dialog.
        if (ProductTraits.isPhone) {
            // PHONE-SEAM: half the comparison per side is unreadable on a phone; stack the two
            // reference blocks under one horizontal hairline instead.
            Column(modifier = Modifier.fillMaxWidth()) {
                ConsentModeColumn(
                    title = stringResource(R.string.policy_v6_consent_local_title),
                    badge = stringResource(R.string.policy_v6_consent_local_badge),
                    body = stringResource(R.string.policy_v6_consent_local_body),
                    accent = Palette.Green,
                    modifier = Modifier.fillMaxWidth(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                        .height(1.dp)
                        .background(Palette.Hairline),
                )
                ConsentModeColumn(
                    title = stringResource(R.string.policy_v6_consent_remote_title),
                    badge = stringResource(R.string.policy_v6_consent_remote_badge),
                    body = stringResource(R.string.policy_v6_consent_remote_body),
                    accent = Palette.Orange,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                verticalAlignment = Alignment.Top,
            ) {
                ConsentModeColumn(
                    title = stringResource(R.string.policy_v6_consent_local_title),
                    badge = stringResource(R.string.policy_v6_consent_local_badge),
                    body = stringResource(R.string.policy_v6_consent_local_body),
                    accent = Palette.Green,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(end = 16.dp),
                )
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(Palette.Hairline),
                )
                ConsentModeColumn(
                    title = stringResource(R.string.policy_v6_consent_remote_title),
                    badge = stringResource(R.string.policy_v6_consent_remote_badge),
                    body = stringResource(R.string.policy_v6_consent_remote_body),
                    accent = Palette.Orange,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(start = 16.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        BasicText(
            stringResource(R.string.policy_v6_consent_body),
            style = Type.Body.copy(fontSize = 13.sp, lineHeight = 17.sp),
        )
        Spacer(Modifier.height(8.dp))
        ConsentPoint(stringResource(R.string.policy_v6_consent_point_bind))
        Spacer(Modifier.height(3.dp))
        ConsentPoint(stringResource(R.string.policy_v6_consent_point_unbind))
        Spacer(Modifier.height(7.dp))
        BasicText(
            stringResource(R.string.policy_v6_consent_privacy),
            style = Type.Caption.copy(
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = Palette.SecondaryLabel,
            ),
        )
        Spacer(Modifier.height(4.dp))
        BasicText(
            stringResource(R.string.policy_v6_consent_provider),
            style = Type.Caption.copy(
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = Palette.SecondaryLabel,
                textAlign = TextAlign.Center,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (selected == 0) Palette.FillStrong else Color.Transparent)
                .pointerInput(Unit) { detectTapGestures { toggleCheck() } }
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (accepted) Palette.Green else Color.Transparent)
                    .border(
                        width = 1.5.dp,
                        color = if (selected == 0) Palette.Focus else Palette.TertiaryLabel,
                        shape = RoundedCornerShape(5.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (accepted) {
                    BasicText(
                        "✓",
                        style = Type.Headline.copy(fontSize = 13.sp, color = Palette.Background),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            BasicText(
                stringResource(R.string.policy_v6_consent_checkbox),
                style = Type.Caption.copy(
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = Palette.Label,
                ),
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(if (selected == 1) Palette.FillStrong else Color.Transparent)
                .pointerInput(Unit) {
                    detectTapGestures {
                        Sounds.select()
                        legalOpen = true
                    }
                }
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                "›",
                style = Type.Body.copy(fontSize = 14.sp, color = Palette.Orange),
            )
            Spacer(Modifier.width(8.dp))
            BasicText(
                stringResource(R.string.policy_v6_consent_legal_open),
                style = Type.Caption.copy(
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = if (selected == 1) Palette.Label else Palette.Orange,
                    textDecoration = TextDecoration.Underline,
                ),
                modifier = Modifier.weight(1f),
            )
        }
        // Keep this slot even without an error, so a validation message never shifts the buttons.
        BasicText(
            if (showCheckError) stringResource(R.string.policy_v6_consent_need_check) else " ",
            style = Type.Caption.copy(fontSize = 10.sp, color = Palette.Red),
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 40.dp, top = 1.dp),
        )
        Spacer(Modifier.height(7.dp))
        if (ProductTraits.isPhone) {
            // PHONE-SEAM: the 240dp + 360dp pair does not fit a phone card, so it stacks.
            val width = phoneDialogContentWidth()
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DialogTile(
                    label = stringResource(R.string.policy_v6_consent_cancel),
                    focused = selected == 2,
                    width = width,
                    onClick = {
                        Sounds.select()
                        onDismiss()
                    },
                )
                DialogTile(
                    label = stringResource(R.string.policy_v6_consent_agree),
                    focused = selected == 3,
                    width = width,
                    primary = true,
                    onClick = {
                        if (!accepted) {
                            showCheckError = true
                            selected = 0
                            Sounds.limit()
                        } else {
                            Sounds.select()
                            onAccept()
                        }
                    },
                )
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DialogTile(
                    label = stringResource(R.string.policy_v6_consent_cancel),
                    focused = selected == 2,
                    width = 240.dp,
                    onClick = {
                        Sounds.select()
                        onDismiss()
                    },
                )
                DialogTile(
                    label = stringResource(R.string.policy_v6_consent_agree),
                    focused = selected == 3,
                    width = 360.dp,
                    primary = true,
                    onClick = {
                        if (!accepted) {
                            showCheckError = true
                            selected = 0
                            Sounds.limit()
                        } else {
                            Sounds.select()
                            onAccept()
                        }
                    },
                )
            }
        }
    }
}

/** One side of the local/remote comparison. Deliberately has no plate or border. */
@Composable
private fun ConsentModeColumn(
    title: String,
    badge: String,
    body: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(title, style = Type.Headline.copy(fontSize = 14.sp))
            Spacer(Modifier.width(8.dp))
            BasicText(
                badge,
                style = Type.Caption.copy(fontSize = 10.sp, color = accent),
            )
        }
        Spacer(Modifier.height(3.dp))
        BasicText(
            body,
            style = Type.Caption.copy(
                fontSize = 11.sp,
                lineHeight = 14.sp,
                color = Palette.SecondaryLabel,
            ),
        )
    }
}

private class LegalDocumentHolder {
    var view: View? = null
}

/**
 * Offline legal reader. The TV renders the same asset the local phone page ships, so consent can
 * be read without a network request and without sending the parent to another device. The remote
 * only scrolls this view; no link, script or upload is reachable from here.
 */
@Composable
private fun PolicyLegalDialog(
    keyRouter: PolicyDialogKeyRouter,
    onDismiss: () -> Unit,
) {
    val holder = remember { LegalDocumentHolder() }
    val scrollStep = with(LocalDensity.current) { 96.dp.roundToPx() }

    fun pageStep(): Int =
        holder.view?.height?.let { (it * 3 / 4).coerceAtLeast(scrollStep) } ?: scrollStep

    fun handleKey(e: NativeKeyEvent): Boolean {
        if (e.keyCode == NativeKeyEvent.KEYCODE_BACK) {
            if (e.action == NativeKeyEvent.ACTION_DOWN && e.repeatCount == 0) onDismiss()
            return true
        }
        if (e.keyCode in LEGAL_SCROLL_KEYS) {
            if (e.action == NativeKeyEvent.ACTION_DOWN) {
                val amount = if (e.keyCode in LEGAL_PAGE_KEYS) pageStep() else scrollStep
                val direction = if (e.keyCode in LEGAL_SCROLL_DOWN_KEYS) 1 else -1
                holder.view?.scrollBy(0, direction * amount)
            }
            return true
        }
        if (e.action != NativeKeyEvent.ACTION_DOWN) return e.isDialogKey()
        if (e.keyCode in CONFIRM_KEYS) {
            holder.view?.scrollBy(0, pageStep())
            return true
        }
        return e.isDialogKey()
    }

    PolicyDialogRoot(
        maxWidth = 900.dp,
        keyRouter = keyRouter,
        onDismiss = onDismiss,
        dismissible = { true },
        onKey = ::handleKey,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                stringResource(R.string.policy_v6_legal_title),
                style = Type.Title.copy(fontSize = 19.sp),
                modifier = Modifier.weight(1f),
            )
            BasicText(
                stringResource(R.string.policy_v6_legal_version),
                style = Type.Caption.copy(fontSize = 10.sp, color = Palette.TertiaryLabel),
            )
        }
        Spacer(Modifier.height(6.dp))
        BasicText(
            stringResource(R.string.policy_v6_legal_note),
            style = Type.Caption.copy(
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = Palette.SecondaryLabel,
            ),
        )
        Spacer(Modifier.height(8.dp))
        AndroidView(
            factory = { context ->
                buildLegalDocumentView(context).also { holder.view = it }
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(356.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.White),
            onRelease = { view ->
                holder.view = null
                if (view is WebView) {
                    view.stopLoading()
                    view.loadUrl("about:blank")
                    view.destroy()
                }
            },
        )
        Spacer(Modifier.height(8.dp))
        BasicText(
            stringResource(R.string.policy_v6_legal_scroll_hint),
            style = Type.Caption.copy(fontSize = 10.sp, color = Palette.TertiaryLabel),
        )
    }
}

/**
 * The legal asset is a self-contained HTML document. Normally a WebView renders it; if the TV
 * firmware has no usable WebView, a plain TextView keeps the text readable. Either way scrolling
 * is driven by the dialog's key handler, so the reader never needs its own focus target.
 */
internal fun buildLegalDocumentView(context: Context): View =
    try {
        createLegalWebView(context)
    } catch (_: Throwable) {
        createLegalTextView(context)
    }

private fun createLegalWebView(context: Context): WebView =
    WebView(context).apply {
        setBackgroundColor(android.graphics.Color.WHITE)
        // PHONE-SEAM: the legal document is white-with-black-text on TV and phone alike. The
        // page declares color-scheme: light; also switch off WebView's own darkening so a dark
        // app theme can never turn the agreement into white-on-black.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            settings.setAlgorithmicDarkeningAllowed(false)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            settings.forceDark = WebSettings.FORCE_DARK_OFF
            setForceDarkAllowed(false)
        }
        settings.javaScriptEnabled = false
        settings.domStorageEnabled = false
        settings.allowContentAccess = false
        // The asset lives under file:///android_asset; navigation and network stay blocked.
        settings.allowFileAccess = true
        settings.blockNetworkLoads = true
        settings.loadsImagesAutomatically = false
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        settings.displayZoomControls = false
        overScrollMode = View.OVER_SCROLL_NEVER
        isFocusable = false
        isFocusableInTouchMode = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        webViewClient = object : WebViewClient() {
            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = true

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean = true

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                if (request.url.scheme == "file") return null
                return WebResourceResponse(
                    "text/plain",
                    "utf-8",
                    ByteArrayInputStream(ByteArray(0)),
                )
            }
        }
        loadUrl("file:///android_asset/web/legal.html")
    }

@Suppress("DEPRECATION")
private fun createLegalTextView(context: Context): View {
    val body = runCatching {
        context.assets.open("web/legal.html").bufferedReader().use { it.readText() }
    }.getOrNull()
    val pad = (20 * context.resources.displayMetrics.density).toInt()
    val textView = TextView(context).apply {
        setPadding(pad, pad, pad, pad)
        setTextColor(android.graphics.Color.rgb(29, 29, 31))
        textSize = 16f
        setLineSpacing(0f, 1.35f)
        isFocusable = false
        if (body != null) {
            text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                Html.fromHtml(body, Html.FROM_HTML_MODE_LEGACY)
            } else {
                Html.fromHtml(body)
            }
        } else {
            setText(R.string.policy_v6_legal_load_failed)
        }
    }
    return ScrollView(context).apply {
        setBackgroundColor(android.graphics.Color.WHITE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            setForceDarkAllowed(false)
        }
        isFocusable = false
        addView(textView)
    }
}

/** One boundary rule, kept as a single scannable line rather than a paragraph. */
@Composable
private fun ConsentPoint(text: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        BasicText("•", style = Type.Body.copy(fontSize = 12.sp, color = Palette.Orange))
        Spacer(Modifier.width(7.dp))
        BasicText(
            text,
            style = Type.Body.copy(
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = Palette.Label,
            ),
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * The first child-mode enable explains that it also turns auto update on. The choice is
 * device-level and one-time: after this, the parent center's own switch is the only place it
 * changes, so a parent who turned auto update off is not asked again by child mode.
 */
@Composable
internal fun PolicyAutoUpdateConsentDialog(
    keyRouter: PolicyDialogKeyRouter,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by remember { mutableStateOf(1) } // 1 = confirm

    fun activate() {
        Sounds.select()
        if (selected == 0) onDismiss() else onConfirm()
    }

    fun handleKey(e: NativeKeyEvent): Boolean {
        if (handleBackKey(e, true, onDismiss)) return true
        if (e.action != NativeKeyEvent.ACTION_DOWN) return e.isDialogKey()
        return when (e.keyCode) {
            NativeKeyEvent.KEYCODE_DPAD_LEFT -> {
                if (selected != 0) {
                    selected = 0
                    Sounds.focusMoved()
                }
                true
            }
            NativeKeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (selected != 1) {
                    selected = 1
                    Sounds.focusMoved()
                }
                true
            }
            NativeKeyEvent.KEYCODE_DPAD_UP,
            NativeKeyEvent.KEYCODE_DPAD_DOWN,
            -> true
            in CONFIRM_KEYS -> {
                if (e.repeatCount == 0) activate()
                true
            }
            else -> false
        }
    }

    PolicyDialogRoot(
        maxWidth = 680.dp,
        keyRouter = keyRouter,
        onDismiss = onDismiss,
        dismissible = { true },
        onKey = ::handleKey,
    ) {
        BasicText(stringResource(R.string.policy_v6_auto_consent_title), style = Type.Title)
        Spacer(Modifier.height(10.dp))
        // Say what the mode is for before explaining the auto-update side effect.
        BasicText(
            stringResource(R.string.kids_position),
            style = Type.Body.copy(fontSize = 14.sp),
        )
        Spacer(Modifier.height(10.dp))
        BasicText(
            stringResource(R.string.policy_v6_auto_consent_body),
            style = Type.Body.copy(fontSize = 14.sp),
        )
        Spacer(Modifier.height(16.dp))
        if (ProductTraits.isPhone) {
            // PHONE-SEAM: the 160dp + 280dp pair does not fit a phone card, so it stacks.
            val width = phoneDialogContentWidth()
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DialogTile(
                    label = stringResource(R.string.policy_v6_auto_consent_cancel),
                    focused = selected == 0,
                    width = width,
                    onClick = onDismiss,
                )
                DialogTile(
                    label = stringResource(R.string.policy_v6_auto_consent_confirm),
                    focused = selected == 1,
                    width = width,
                    primary = true,
                    onClick = onConfirm,
                )
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DialogTile(
                    label = stringResource(R.string.policy_v6_auto_consent_cancel),
                    focused = selected == 0,
                    width = 160.dp,
                    onClick = onDismiss,
                )
                DialogTile(
                    label = stringResource(R.string.policy_v6_auto_consent_confirm),
                    focused = selected == 1,
                    width = 280.dp,
                    primary = true,
                    onClick = onConfirm,
                )
            }
        }
    }
}

/**
 * The parent-center confirmation path for an OFF-origin session. The start screen can be
 * opened and child mode enabled without a PIN; switching or turning protection off still
 * needs the stored PIN. The consequence text lives in this dialog so one modal covers both
 * authorization and confirmation.
 */
@Composable
internal fun PolicyVerifyPinDialog(
    keyRouter: PolicyDialogKeyRouter,
    message: String,
    onDismiss: () -> Unit,
    onVerified: (String) -> Unit,
) {
    var entered by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    fun submit(candidate: String) {
        busy = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                PolicyModeCoordinator.verifyPin(candidate)
            }
            busy = false
            when (result) {
                PinResult.OK -> {
                    onVerified(candidate)
                    onDismiss()
                }
                PinResult.LOCKED_OUT -> error = R.string.policy_locked_out
                else -> error = R.string.policy_wrong_pin
            }
        }
    }

    fun type(digit: Char) {
        if (busy || entered.length >= DIALOG_PIN_LENGTH) return
        entered += digit
        error = null
        if (entered.length == DIALOG_PIN_LENGTH) {
            val candidate = entered
            entered = ""
            submit(candidate)
        }
    }

    fun erase() {
        if (!busy && entered.isNotEmpty()) {
            entered = entered.dropLast(1)
            error = null
        }
    }

    fun activate() {
        if (busy) return
        Sounds.select()
        when (selected) {
            in 0..8 -> type('1' + selected)
            PAD_ZERO -> type('0')
            PAD_DELETE -> erase()
            PAD_CLOSE -> onDismiss()
        }
    }

    fun handleKey(e: NativeKeyEvent): Boolean {
        if (handleBackKey(e, !busy, onDismiss)) return true
        if (e.keyCode in NativeKeyEvent.KEYCODE_0..NativeKeyEvent.KEYCODE_9) {
            if (e.action == NativeKeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                type('0' + (e.keyCode - NativeKeyEvent.KEYCODE_0))
            }
            return true
        }
        if (e.keyCode == NativeKeyEvent.KEYCODE_DEL) {
            if (e.action == NativeKeyEvent.ACTION_DOWN && e.repeatCount == 0) erase()
            return true
        }
        if (e.action != NativeKeyEvent.ACTION_DOWN) return e.isDialogKey()
        return when (e.keyCode) {
            NativeKeyEvent.KEYCODE_DPAD_UP,
            NativeKeyEvent.KEYCODE_DPAD_DOWN,
            NativeKeyEvent.KEYCODE_DPAD_LEFT,
            NativeKeyEvent.KEYCODE_DPAD_RIGHT,
            -> {
                // Repeats count too: holding a direction must keep moving like focus traversal.
                val next = movePadSelection(selected, e.keyCode)
                if (next != selected) {
                    selected = next
                    Sounds.focusMoved()
                }
                true
            }
            in CONFIRM_KEYS -> {
                if (e.repeatCount == 0) activate()
                true
            }
            else -> false
        }
    }

    PolicyPinDialogRoot(
        keyRouter = keyRouter,
        onDismiss = onDismiss,
        dismissible = { !busy },
        onKey = ::handleKey,
    ) {
        BasicText(stringResource(R.string.policy_parent_verify_title), style = Type.Title)
        Spacer(Modifier.height(6.dp))
        DialogSubtitle(text = message, style = Type.Body.copy(fontSize = 15.sp))
        Spacer(Modifier.height(12.dp))
        PolicyPinDots(entered.length, DIALOG_PIN_LENGTH)
        Spacer(Modifier.height(6.dp))
        BasicText(
            error?.let { stringResource(it) } ?: " ",
            style = Type.Caption.copy(color = Palette.Red),
        )
        Spacer(Modifier.height(8.dp))
        DialogPinPad(selected, ::type, ::erase, onClose = { if (!busy) onDismiss() })
    }
}

/**
 * V27: the TV side of the web parent-center pairing. The TV holds the editor lease and shows a
 * one-time 8-digit code; the QR opens the existing quiz page with the code in the URL fragment,
 * so the clear code never reaches the HTTP server. Once the phone pairs, the caller closes this
 * overlay and the phone becomes the only editor. [remainingSeconds] is the lease's handoff TTL.
 */
@Composable
internal fun PolicyWebPairDialog(
    keyRouter: PolicyDialogKeyRouter,
    code: String,
    qr: ImageBitmap?,
    loading: Boolean,
    remainingSeconds: Long,
    onRegenerate: () -> Unit,
    onDismiss: () -> Unit,
) {
    val expired = remainingSeconds <= 0L
    // 0 = new code, 1 = close. Match the safe action: closing a live handoff, replacing a dead one.
    var selected by remember(code) { mutableStateOf(if (expired) 0 else 1) }

    fun activate() {
        Sounds.select()
        if (selected == 0) onRegenerate() else onDismiss()
    }

    fun handleKey(e: NativeKeyEvent): Boolean {
        if (handleBackKey(e, true, onDismiss)) return true
        if (e.action != NativeKeyEvent.ACTION_DOWN) return e.isDialogKey()
        return when (e.keyCode) {
            NativeKeyEvent.KEYCODE_DPAD_LEFT -> {
                if (selected != 0) {
                    selected = 0
                    Sounds.focusMoved()
                }
                true
            }
            NativeKeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (selected != 1) {
                    selected = 1
                    Sounds.focusMoved()
                }
                true
            }
            NativeKeyEvent.KEYCODE_DPAD_UP,
            NativeKeyEvent.KEYCODE_DPAD_DOWN,
            -> true
            in CONFIRM_KEYS -> {
                if (e.repeatCount == 0) activate()
                true
            }
            else -> false
        }
    }

    PolicyDialogRoot(
        maxWidth = 680.dp,
        keyRouter = keyRouter,
        onDismiss = onDismiss,
        dismissible = { true },
        onKey = ::handleKey,
    ) {
        BasicText(stringResource(R.string.policy_parent_web_pair_title), style = Type.Title)
        Spacer(Modifier.height(8.dp))
        BasicText(
            stringResource(R.string.policy_parent_web_pair_lead),
            style = Type.Body.copy(fontSize = 14.sp),
        )
        Spacer(Modifier.height(14.dp))
        val qrBlock: @Composable () -> Unit = {
            Box(
                modifier = Modifier
                    .width(188.dp)
                    .height(188.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White)
                    .padding(10.dp),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    qr != null -> Image(
                        bitmap = qr,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.None,
                        modifier = Modifier.fillMaxSize(),
                    )
                    loading -> BasicText(
                        "…",
                        style = Type.Caption.copy(fontSize = 16.sp, color = Color(0xFF6E6E73)),
                    )
                    else -> BasicText(
                        stringResource(R.string.policy_parent_web_pair_qr_failed),
                        style = Type.Caption.copy(
                            fontSize = 12.sp,
                            color = Color(0xFF6E6E73),
                            textAlign = TextAlign.Center,
                        ),
                    )
                }
            }
        }
        val codeBlock: @Composable ColumnScope.() -> Unit = {
            BasicText(
                stringResource(R.string.policy_parent_web_pair_code),
                style = Type.Caption.copy(color = Palette.SecondaryLabel),
            )
            Spacer(Modifier.height(4.dp))
            BasicText(
                code,
                style = Type.Title.copy(
                    fontSize = 34.sp,
                    letterSpacing = 7.sp,
                    color = if (expired) Palette.SecondaryLabel else Palette.Focus,
                ),
                maxLines = 1,
            )
            Spacer(Modifier.height(6.dp))
            BasicText(
                if (expired) {
                    stringResource(R.string.policy_parent_web_pair_expired)
                } else {
                    stringResource(
                        R.string.policy_parent_web_pair_expires,
                        remainingSeconds.coerceAtLeast(0L),
                    )
                },
                style = Type.Caption.copy(
                    color = if (expired) Palette.Orange else Palette.SecondaryLabel,
                ),
            )
            Spacer(Modifier.height(10.dp))
            BasicText(
                stringResource(R.string.policy_parent_web_pair_hint),
                style = Type.Caption.copy(fontSize = 12.sp, color = Palette.SecondaryLabel),
            )
        }
        if (ProductTraits.isPhone) {
            // PHONE-SEAM: 188dp QR + 350dp code column cannot share a phone row; stack them,
            // centered, and let the two action tiles span the card.
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                qrBlock()
                Spacer(Modifier.height(14.dp))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    content = codeBlock,
                )
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(22.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                qrBlock()
                Column(modifier = Modifier.width(350.dp), content = codeBlock)
            }
        }
        Spacer(Modifier.height(18.dp))
        if (ProductTraits.isPhone) {
            val width = phoneDialogContentWidth()
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DialogTile(
                    label = stringResource(R.string.policy_parent_web_pair_regenerate),
                    focused = selected == 0,
                    width = width,
                    onClick = onRegenerate,
                )
                DialogTile(
                    label = stringResource(R.string.policy_parent_web_pair_close),
                    focused = selected == 1,
                    width = width,
                    primary = true,
                    onClick = onDismiss,
                )
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DialogTile(
                    label = stringResource(R.string.policy_parent_web_pair_regenerate),
                    focused = selected == 0,
                    width = 180.dp,
                    onClick = onRegenerate,
                )
                DialogTile(
                    label = stringResource(R.string.policy_parent_web_pair_close),
                    focused = selected == 1,
                    width = 220.dp,
                    primary = true,
                    onClick = onDismiss,
                )
            }
        }
    }
}
