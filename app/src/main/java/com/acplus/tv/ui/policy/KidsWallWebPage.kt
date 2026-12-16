package com.acplus.tv.ui.policy

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/**
 * Opens the children-wallpaper page the QR serves, in [KidsWallWebActivity].
 *
 * The page is loaded by a dedicated activity, exactly the way the parent app shows it, not by a
 * WebView embedded in this Compose tree: hosted inside the desktop's composition, the page's
 * media-query viewport reads zero height (window.innerWidth/Height stay correct), so every
 * vh-sized sheet — the media sheet and the download preview — collapses even though the page
 * body renders. The activity hosting matches the parent app, where the QR's page works.
 *
 * Back from the page (the activity finishing) returns to [onClose].
 */
@Composable
internal fun KidsWallWebPage(onClose: () -> Unit) {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { onClose() }
    LaunchedEffect(Unit) {
        launcher.launch(Intent(context, KidsWallWebActivity::class.java))
    }
    // The activity covers this; keep the frame under it light so no dark flash leaks through.
    Box(Modifier.fillMaxSize().background(Color.White))
}