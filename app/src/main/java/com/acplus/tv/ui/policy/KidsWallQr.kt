package com.acplus.tv.ui.policy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.acplus.tv.wallpaper.PhoneServer
import com.planyourtv.log.TvLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What the children-wallpaper QR on the Control Center stands for. */
internal sealed class KidsWallQr {
    data object Loading : KidsWallQr()

    data class Ready(val url: String, val bitmap: ImageBitmap) : KidsWallQr()

    data class Unavailable(val reason: Reason) : KidsWallQr() {
        enum class Reason { NO_CHILD, NO_NETWORK, SERVER_UNAVAILABLE, QR_FAILED }
    }
}

/** KidsWallAdmin keeps a session for 30 minutes after its last request; stay well inside it. */
private const val SESSION_REFRESH_MS = 20 * 60 * 1000L
private const val RETRY_MS = 10_000L

/**
 * The QR that opens the independent children-wallpaper page on a phone.
 *
 * Each [PhoneServer.kidsWallLink] call opens a new session bound to the child who is active at
 * that moment, so the link is created when the page opens and then redrawn [SESSION_REFRESH_MS]
 * later — never per poll: polling would open a session every few seconds. A page already open
 * on a phone keeps its own session (it is touched by the phone's requests, which slides its
 * life); a fresh code simply binds whatever child the TV shows by then.
 *
 * Failures keep the reason explicit and retry the same path: no other data source is tried, and
 * the caller shows what is wrong instead of a QR that cannot work.
 */
@Composable
internal fun rememberKidsWallQr(scale: Int, enabled: Boolean = true): KidsWallQr {
    val context = LocalContext.current
    var state by remember { mutableStateOf<KidsWallQr>(KidsWallQr.Loading) }
    LaunchedEffect(scale, enabled) {
        if (!enabled) return@LaunchedEffect
        while (true) {
            when (val link = withContext(Dispatchers.IO) { PhoneServer.kidsWallLink(context) }) {
                is PhoneServer.Companion.KidsWallLink.Ready -> {
                    val bitmap = withContext(Dispatchers.Default) {
                        runCatching { PhoneServer.qr(link.url, scale = scale).asImageBitmap() }
                            .onFailure { TvLog.w("KidsWallQr", "could not draw the QR", it) }
                            .getOrNull()
                    }
                    if (bitmap == null) {
                        state = KidsWallQr.Unavailable(KidsWallQr.Unavailable.Reason.QR_FAILED)
                        delay(RETRY_MS)
                    } else {
                        state = KidsWallQr.Ready(link.url, bitmap)
                        delay(SESSION_REFRESH_MS)
                    }
                }
                PhoneServer.Companion.KidsWallLink.NoSubject -> {
                    state = KidsWallQr.Unavailable(KidsWallQr.Unavailable.Reason.NO_CHILD)
                    delay(RETRY_MS)
                }
                PhoneServer.Companion.KidsWallLink.NoNetwork -> {
                    state = KidsWallQr.Unavailable(KidsWallQr.Unavailable.Reason.NO_NETWORK)
                    delay(RETRY_MS)
                }
                PhoneServer.Companion.KidsWallLink.ServerUnavailable -> {
                    state = KidsWallQr.Unavailable(KidsWallQr.Unavailable.Reason.SERVER_UNAVAILABLE)
                    delay(RETRY_MS)
                }
            }
        }
    }
    return state
}