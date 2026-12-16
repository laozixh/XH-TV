package com.acplus.tv.ui.policy

import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.acplus.tv.ProductTraits
import com.acplus.tv.R
import com.acplus.tv.ui.home.MenuRow
import com.acplus.tv.ui.phoneContentMaxHeight
import com.acplus.tv.ui.theme.Glyph
import com.acplus.tv.ui.theme.GlyphIcon
import com.acplus.tv.ui.theme.Palette
import com.acplus.tv.ui.theme.Type

/**
 * Children-mode Personalize: this version has no on-TV editor, so the panel shows the code that
 * opens the independent children-wallpaper page on a phone. The session inside the code is
 * frozen to the child the TV shows when it is made: a phone that already has its page open
 * keeps that child, and scanning a fresh code binds whoever is active by then. The phone page
 * edits local files directly, so nothing goes through the cloud in either mode.
 *
 * Shared by the two kids-mode panels: Control Center's Kids page (study mode / guarded Home)
 * and the lock desktop's top-right panel. The back row takes focus and keeps it: in the lock
 * panel the desktop behind the scrim stays composed, so an unpinned Down would land on a dock
 * tile the child cannot see.
 */
@Composable
internal fun KidsWallPanelContent(takeFocus: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (!takeFocus) return@LaunchedEffect
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
    val qr = rememberKidsWallQr(scale = 8, enabled = takeFocus)
    val phone = ProductTraits.isPhone
    var openFailed by remember { mutableStateOf(false) }
    val ready = qr as? KidsWallQr.Ready
    Column(
        Modifier.then(
            if (phone) {
                Modifier.heightIn(max = phoneContentMaxHeight(72.dp)).verticalScroll(rememberScrollState())
            } else {
                Modifier
            },
        ),
    ) {
        MenuRow(
            Glyph.ChevronLeft,
            stringResource(R.string.cc_kidswall_title),
            focusRequester = first,
            onClick = onBack,
            modifier = Modifier.focusProperties {
                up = first
                down = first
                left = first
                right = first
            },
        )
        Spacer(Modifier.height(10.dp))
        // PHONE-SEAM: a phone cannot scan its own screen; tapping the code opens the same
        // session in the phone's browser, which reaches the local server at its LAN address.
        Row(
            Modifier
                .fillMaxWidth()
                .then(
                    if (phone && ready != null) {
                        Modifier.pointerInput(ready.url) {
                            detectTapGestures {
                                openFailed = !openKidsWall(context, ready.url)
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // The white plate is also the QR quiet zone: PhoneServer.qr draws with MARGIN 0.
            Box(
                Modifier
                    .size(120.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White)
                    .padding(10.dp),
                contentAlignment = Alignment.Center,
            ) {
                when (qr) {
                    is KidsWallQr.Ready -> Image(
                        bitmap = qr.bitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.Low,
                        modifier = Modifier.fillMaxSize(),
                    )
                    KidsWallQr.Loading -> BasicText(
                        "…",
                        style = Type.Caption.copy(fontSize = 16.sp, color = Palette.SecondaryLabel),
                    )
                    is KidsWallQr.Unavailable -> Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        GlyphIcon(Glyph.Offline, Palette.SecondaryLabel, 22.dp)
                        BasicText(
                            stringResource(R.string.policy_parent_qr_offline),
                            style = Type.Caption.copy(
                                fontSize = 9.sp,
                                color = Palette.SecondaryLabel,
                                textAlign = TextAlign.Center,
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Column(Modifier.weight(1f)) {
                BasicText(
                    stringResource(if (phone) R.string.cc_kidswall_phone_hint else R.string.cc_kidswall_hint),
                    style = Type.Caption.copy(color = Palette.SecondaryLabel),
                )
                if (openFailed) {
                    Spacer(Modifier.height(6.dp))
                    BasicText(
                        stringResource(R.string.cc_kidswall_open_failed),
                        style = Type.Caption.copy(color = Palette.Red),
                    )
                }
                val reason = (qr as? KidsWallQr.Unavailable)?.reason
                if (reason != null) {
                    Spacer(Modifier.height(6.dp))
                    BasicText(
                        stringResource(
                            when (reason) {
                                KidsWallQr.Unavailable.Reason.NO_CHILD -> R.string.cc_kidswall_no_child
                                KidsWallQr.Unavailable.Reason.NO_NETWORK -> R.string.cc_kidswall_no_network
                                KidsWallQr.Unavailable.Reason.SERVER_UNAVAILABLE -> R.string.cc_kidswall_unavailable
                                KidsWallQr.Unavailable.Reason.QR_FAILED -> R.string.cc_kidswall_qr_failed
                            },
                        ),
                        style = Type.Caption.copy(color = Palette.SecondaryLabel),
                    )
                }
            }
        }
    }
}

/** Opens a phone-local kids-wall page in the system browser; false when nothing can handle it. */
private fun openKidsWall(context: android.content.Context, url: String): Boolean =
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        .onFailure { Log.w("AerialKidsWall", "no browser for the local wallpaper page", it) }
        .isSuccess