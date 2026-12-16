package com.acplus.tv.ui.policy.lockdesktop

import androidx.annotation.DrawableRes
import com.acplus.tv.apps.AppEntry
import com.acplus.tv.apps.FOLDER_KEY_PREFIX
import com.acplus.tv.apps.Folder
import com.acplus.tv.apps.TileArtFactory
import com.acplus.tv.apps.folderEntry

/** The fixed lock-screen actions, in the order the desktop dock draws them. */
enum class LockDockId { QUIZ, START, PARENT }

/**
 * One dock tile. The host decides availability and copy from the policy state; this model is
 * otherwise pure, so the dock never reads business state or resources.
 */
data class LockDockSlot(
    val id: LockDockId,
    @param:DrawableRes val art: Int,
    /** Used for accessibility and tracing only; the finished artwork already carries the name. */
    val label: String,
    /** The selected description under the dock, copied from the existing footer logic. */
    val hint: String,
    val enabled: Boolean,
)

/**
 * What clicking a configured app does, as the policy decides it. A gateway app opens the unlock
 * routes (quiz, direct start, fruit time); study and unlimited apps keep their own entry points.
 * When the policy lists a package twice the stricter entry wins: study over unlimited over gateway.
 */
internal enum class LockDockCategory { GATEWAY, STUDY, UNLIMITED }

/** A configured app together with the policy entry it came from. */
internal data class LockDockApp(
    val app: AppEntry,
    val category: LockDockCategory,
    val enabled: Boolean = true,
)

/**
 * One tile the child desktop draws. The host builds these from the fixed actions and the policy
 * catalog, and both surfaces (TV and phone) draw the same list: what differs between them is only
 * how a tile is picked up and where it may be dropped.
 */
internal sealed interface LockDockItem {
    val key: String
    val app: AppEntry
    val enabled: Boolean

    /** A fixed action card. It never enters the saved layout and is never a drop target. */
    data class Action(val slot: LockDockSlot, override val app: AppEntry) : LockDockItem {
        override val key: String get() = "action:${slot.id.name}"
        override val enabled: Boolean get() = slot.enabled
    }

    data class App(
        override val app: AppEntry,
        val category: LockDockCategory,
        override val enabled: Boolean,
    ) : LockDockItem {
        override val key: String get() = "app:${app.packageName}"
    }

    /**
     * A folder tile. [folder] carries only the children this learner can see, so the tile and the
     * overlay it opens agree; Home keeps the rest for when a parent lists them again.
     */
    data class FolderItem(
        val folder: Folder,
        val children: List<LockDockApp>,
        override val app: AppEntry,
    ) : LockDockItem {
        override val key: String get() = folder.key
        /** A folder opens when at least one child does. */
        override val enabled: Boolean get() = children.any { it.enabled }
    }
}

/**
 * One tile the child desktop can draw, after Home's arrangement is filtered to the policy:
 * [folder] is null for an app; a folder carries the children this member can see.
 */
internal data class VisibleLockSlot(
    val key: String,
    val folder: Folder?,
    val visibleChildren: List<String>,
)

/**
 * The key the shared Home arrangement knows this tile by: the package name for an app, the
 * folder key for a folder tile. Fixed action cards are drawn but never laid out, so they have
 * none.
 */
internal val LockDockItem.storeKey: String?
    get() = when (this) {
        is LockDockItem.Action -> null
        is LockDockItem.App -> app.packageName
        is LockDockItem.FolderItem -> folder.key
    }

/**
 * The configured apps by package name: the gateway apps, the study apps and the unlimited apps
 * the parent configured on the web. Home decides their order and folders; this catalog only
 * decides what a tile does when opened and whether it is enabled.
 */
internal data class LockDockCatalog(
    val apps: Map<String, LockDockApp>,
)

internal fun buildLockDockCatalog(
    gatewayApps: List<AppEntry>,
    gatewayEnabled: Boolean,
    studyApps: List<AppEntry>,
    unlimitedApps: List<AppEntry>,
): LockDockCatalog {
    val apps = LinkedHashMap<String, LockDockApp>()
    // Study first, then unlimited, then gateway: an app the policy lists twice keeps the entry
    // that bypasses fewer rules.
    studyApps.forEach { apps[it.packageName] = LockDockApp(it, LockDockCategory.STUDY) }
    unlimitedApps.forEach {
        if (it.packageName !in apps) {
            apps[it.packageName] = LockDockApp(it, LockDockCategory.UNLIMITED)
        }
    }
    gatewayApps.forEach {
        if (it.packageName !in apps) {
            apps[it.packageName] = LockDockApp(it, LockDockCategory.GATEWAY, gatewayEnabled)
        }
    }
    return LockDockCatalog(apps)
}

/**
 * The tiles the child desktop draws for [visibleKeys], in Home's order: an app is drawn only
 * when it is one of the policy's visible keys, and a folder only when at least one of its
 * children is. A folder carries just the children this member can see, so neither its tile nor
 * the overlay it opens can reveal an app the parent did not configure; the folder's other
 * children stay untouched in Home's arrangement.
 */
internal fun visibleLockSlots(
    home: List<AppEntry>,
    folderApps: Map<String, List<AppEntry>>,
    visibleKeys: Set<String>,
): List<VisibleLockSlot> = home.mapNotNull { entry ->
    val folder = entry.folder
    if (folder != null) {
        val children = folderApps[folder.id].orEmpty().filter { it.key in visibleKeys }
        if (children.isEmpty()) {
            null
        } else {
            VisibleLockSlot(
                key = entry.key,
                folder = folder.copy(apps = children.map { it.key }),
                visibleChildren = children.map { it.key },
            )
        }
    } else {
        entry.key.takeIf { it in visibleKeys }?.let { VisibleLockSlot(it, null, emptyList()) }
    }
}

/**
 * The tiles to draw: the fixed actions first, then Home's arrangement filtered to [visible].
 * [folderApp] builds the folder tile's artwork; it is a parameter so the catalog and the item
 * mapping stay free of Android graphics and can be tested on their own.
 */
internal fun buildLockDockItems(
    actions: List<LockDockItem.Action>,
    visible: List<VisibleLockSlot>,
    catalog: LockDockCatalog,
    folderApp: (Folder, List<LockDockApp>) -> AppEntry,
): List<LockDockItem> {
    val items = ArrayList<LockDockItem>(actions.size + visible.size)
    items += actions
    visible.forEach { slot ->
        val folder = slot.folder
        if (folder == null) {
            catalog.apps[slot.key]?.let { apps ->
                items += LockDockItem.App(apps.app, apps.category, apps.enabled)
            }
        } else {
            val children = slot.visibleChildren.mapNotNull(catalog.apps::get)
            if (children.isNotEmpty()) {
                // The folder tile draws only the children this learner can see, in the folder's
                // own order; the hidden ones stay in the store untouched.
                val shown = folder.copy(apps = children.map { it.app.packageName })
                items += LockDockItem.FolderItem(shown, children, folderApp(shown, children))
            }
        }
    }
    return items
}

/** The tile art for a folder of [children], made the way Home makes its folder tiles. */
internal fun lockDockFolderEntry(folder: Folder, children: List<LockDockApp>): AppEntry =
    folderEntry(
        folder,
        TileArtFactory.forFolder(children.take(9).map { it.app.art }),
    )

/**
 * What a drop means: the tile it landed on, whether the arrangement changed, and the key of the
 * folder a merge made (null when no folder was created).
 */
internal class LockDockDrop(
    val targetKey: String,
    val changed: Boolean,
    val madeFolderKey: String?,
)

/**
 * The Home arrangement call a drop means, shared by the TV's move mode ([moving] dropped with a
 * short and a held OK) and the phone's finger drag, so both arrange the desktop exactly alike.
 *
 * [source] is the dropped app's package name or folder key; [fromFolder] is the folder it came
 * out of, if any. A drop back on the icon itself or on the folder it came from means nothing and
 * returns null. Folders never nest: a folder tile only ever moves, and a drop on a folder tile
 * puts the dragged app into it.
 */
internal fun ChildDesktopLayout.applyDrop(
    source: String,
    fromFolder: String?,
    target: LockDockItem,
    merge: Boolean,
): LockDockDrop? {
    val targetKey = target.storeKey ?: return null
    if (targetKey == source || targetKey == fromFolder) return null
    var changed = false
    var made: String? = null
    if (fromFolder != null) {
        if (target is LockDockItem.FolderItem) {
            // Another folder is only ever a place to move into, never a second one inside.
            mergeOutOfFolder(source, targetKey)
            changed = true
        } else if (merge) {
            made = mergeOutOfFolder(source, targetKey)
            changed = made != null
        } else {
            moveOutOfFolder(source, targetKey)
            changed = true
        }
    } else if (source.startsWith(FOLDER_KEY_PREFIX)) {
        // A folder tile takes the target's slot; folders never nest.
        move(source, targetKey)
        changed = true
    } else if (target is LockDockItem.FolderItem) {
        putInFolder(source, target.folder.id)
        changed = true
    } else if (merge) {
        made = mergeInto(source, targetKey)
        changed = made != null
    } else {
        move(source, targetKey)
        changed = true
    }
    return LockDockDrop(targetKey, changed, made)
}