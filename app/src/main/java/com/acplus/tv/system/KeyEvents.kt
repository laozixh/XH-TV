package com.acplus.tv.system

import android.view.KeyEvent

/**
 * A physical keyboard's Escape plays the remote's Back, so that a keyboard alone can drive every
 * page. Every activity's key dispatch starts with this: every page's BackHandler and its own key
 * routers then see the Back key itself, exactly as if the remote's Back had been pressed.
 *
 * A Back key is synthesized rather than the back dispatcher called directly: pages such as the
 * parent center handle Back at key level to walk their levels, and Escape must follow the same
 * route.
 */
fun KeyEvent.escapeAsBack(): KeyEvent =
    if (keyCode != KeyEvent.KEYCODE_ESCAPE) {
        this
    } else {
        KeyEvent(
            downTime,
            eventTime,
            action,
            KeyEvent.KEYCODE_BACK,
            repeatCount,
            metaState,
            deviceId,
            scanCode,
            flags,
            source,
        )
    }

/**
 * The press that belongs before a lift that reached the app alone. The input method takes
 * Escape's press and lets only its lift through to the app (RU Keyboard on the HK1 box: every
 * Escape press hides the keyboard and only the lift arrives), and Android calls Back's
 * onBackPressed only for a lift whose press it tracked (KeyEvent.DispatcherState starts tracking
 * in onKeyDown). A page that never saw the press would ignore the lone lift, so this press is
 * dispatched right before it and Escape then walks the same path as the remote's Back.
 */
fun KeyEvent.pressForLift(): KeyEvent =
    KeyEvent(
        downTime,
        downTime,
        KeyEvent.ACTION_DOWN,
        keyCode,
        0,
        metaState,
        deviceId,
        scanCode,
        flags,
        source,
    )