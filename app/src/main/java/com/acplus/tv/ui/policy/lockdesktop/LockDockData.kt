package com.acplus.tv.ui.policy.lockdesktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.acplus.tv.HomeViewModel
import com.acplus.tv.apps.AppEntry
import com.acplus.tv.policy.HomeLayoutStores

/**
 * Everything both child desktop shells draw: the active environment's Home arrangement, the
 * policy catalog of the member in front, and the tiles built from the two. The host composes
 * this once, so the TV dock and the phone desktop always agree on the item count and the
 * arrangement they rearrange.
 */
@Stable
internal class LockDockData(
    val layout: ChildDesktopLayout,
    val catalog: LockDockCatalog,
    val items: List<LockDockItem>,
)

/**
 * Builds the child desktop's tiles: the fixed actions first, then the active environment's
 * arrangement filtered to the apps the current member can see. The item list is read again
 * whenever Home's arrangement changes, so a move made here, on the launcher or from the parent's
 * phone shows up in place.
 */
@Composable
internal fun rememberLockDockData(
    slots: List<LockDockSlot>,
    gatewayApps: List<AppEntry>,
    gatewayEnabled: Boolean,
    studyApps: List<AppEntry>,
    unlimitedApps: List<AppEntry>,
    vm: HomeViewModel,
): LockDockData {
    val context = LocalContext.current
    val catalog = remember(gatewayApps, gatewayEnabled, studyApps, unlimitedApps) {
        buildLockDockCatalog(gatewayApps, gatewayEnabled, studyApps, unlimitedApps)
    }
    val activeScope by HomeLayoutStores.activeScope.collectAsState()
    val layout = remember(vm, activeScope) { HomeChildDesktopLayout(vm, activeScope) }
    // Read through the port so Compose tracks Home's own state: a move made elsewhere, a folder
    // edited on the phone page or a policy change all recompose the desktop.
    val home = layout.home
    val folderApps = layout.folderApps
    val items = remember(slots, catalog, home, folderApps) {
        val actions = slots.map { LockDockItem.Action(it, LockDockArt.entry(context, it)) }
        LockDockData(
            layout = layout,
            catalog = catalog,
            items = buildLockDockItems(
                actions,
                visibleLockSlots(home, folderApps, catalog.apps.keys),
                catalog,
                ::lockDockFolderEntry,
            ),
        )
    }
    return items
}
