package com.acplus.tv.ui.policy.lockdesktop

import com.acplus.tv.HomeViewModel
import com.acplus.tv.apps.AppCatalog
import com.acplus.tv.apps.AppEntry
import com.acplus.tv.apps.Folder
import com.acplus.tv.policy.HomeLayoutStores
import com.acplus.tv.policy.LayoutScope

/**
 * The Home arrangement the child desktop draws and rearranges.
 *
 * [HomeChildDesktopLayout] delegates to the [HomeViewModel] the policy gate already holds. The
 * product layout plane chooses that view model's store from the active scope, so the child
 * desktop sees the same arrangement as the session desktop for the same member, while the
 * owner's Home and each sibling's Home stay in their own preferences. The unit tests back the
 * same port with a plain [com.acplus.tv.apps.LayoutStore], so the drop decision is tested
 * without an Android view model.
 *
 * The policy only decides *which* apps are visible; [home] and [folderApps] are the active
 * environment's arrangement, and the caller filters each folder's children to the member's lists
 * before drawing or launching anything.
 */
internal interface ChildDesktopLayout {
    /** Home's top-level tiles in Home's order; a folder tile carries its [AppEntry.folder]. */
    val home: List<AppEntry>

    /** Every folder's children, in the folder's own order. */
    val folderApps: Map<String, List<AppEntry>>

    /** Moves [sourceKey] to [targetKey]'s slot among the top-level tiles. */
    fun move(sourceKey: String, targetKey: String)

    /** Moves the folder-held [sourceKey] to [targetKey]'s slot on Home. */
    fun moveOutOfFolder(sourceKey: String, targetKey: String)

    /**
     * Folds [sourceKey] and [targetKey] into a folder, or puts [sourceKey] into the folder
     * [targetKey] is in. Returns the folder's key, or null when the drop means nothing.
     */
    fun mergeInto(sourceKey: String, targetKey: String): String?

    /**
     * The same for an app coming out of a folder. The source folder follows Home's own rule
     * (the phone dissolves a folder left with one app; the TV keeps it).
     */
    fun mergeOutOfFolder(sourceKey: String, targetKey: String): String?

    /**
     * Puts [sourceKey] at the end of folder [folderId], or into a new folder in the app's place
     * when [folderId] is null. Returns the folder's key.
     */
    fun putInFolder(sourceKey: String, folderId: String?): String

    /** Moves [sourceKey] onto [targetKey]'s slot inside the folder holding them both. */
    fun moveInFolder(sourceKey: String, targetKey: String)

    /** Takes [sourceKey] out of its folder; it lands just after the folder on Home. */
    fun takeOutOfFolder(sourceKey: String)

    /** Renames folder [folderId]. */
    fun renameFolder(folderId: String, name: String)

    /** Dissolves folder [folderId]; its apps go back to Home. */
    fun dissolveFolder(folderId: String)

    /** Home's folders in Home's order, for the menu's "Move to Folder" page. */
    fun folders(): List<Folder>

    /** Hides [sourceKey] from Home. */
    fun hide(sourceKey: String)

    /** Drops the picture the phone page chose for [sourceKey]. */
    fun resetIcon(sourceKey: String)

    /** The app or folder tile [key] names, as Home knows it (boot target and pinned inputs). */
    fun appEntry(key: String): AppEntry?

    /** Sets what the TV opens on boot. */
    fun chooseBootTarget(packageName: String?, sourceId: String?)

    /** Takes the TV input [sourceKey] off Home. */
    fun unpinSource(sourceKey: String)
}

/**
 * The production port: the active environment's arrangement. Every call is a [HomeViewModel]
 * call the launcher's own drag and menu paths make, so the child desktop cannot grow a second
 * folder rule.
 *
 * The port is created for [scope] and drops mutations once another scope becomes active. The
 * desktop re-keys on [HomeLayoutStores.activeScope], so this only catches a callback that was
 * already queued when the member/environment switched; it must not write the next member's
 * layout while the old one is still on screen.
 *
 * Never construct a second [com.acplus.tv.apps.LayoutStore] here: the product plane owns the
 * store choice, and a second instance would cache its own copy of the same preferences.
 */
internal class HomeChildDesktopLayout(
    private val vm: HomeViewModel,
    private val scope: LayoutScope,
) : ChildDesktopLayout {
    override val home: List<AppEntry> get() = vm.apps

    override val folderApps: Map<String, List<AppEntry>> get() = vm.folderApps

    /** A queued callback from the outgoing layout must not touch the incoming member's store. */
    private fun inScope(): Boolean = HomeLayoutStores.activeScope.value == scope

    private fun homeIndex(key: String): Int = vm.apps.indexOfFirst { it.key == key }

    override fun move(sourceKey: String, targetKey: String) {
        if (!inScope()) return
        val to = homeIndex(targetKey)
        if (to >= 0) vm.dropMove(sourceKey, to)
    }

    override fun moveOutOfFolder(sourceKey: String, targetKey: String) {
        if (!inScope()) return
        val to = homeIndex(targetKey)
        if (to >= 0) vm.dropOutOfFolder(sourceKey, to)
    }

    override fun mergeInto(sourceKey: String, targetKey: String): String? =
        if (inScope()) vm.dropOnTile(sourceKey, targetKey) else null

    override fun mergeOutOfFolder(sourceKey: String, targetKey: String): String? =
        if (inScope()) vm.dropOutOfFolderOnTile(sourceKey, targetKey) else null

    override fun putInFolder(sourceKey: String, folderId: String?): String =
        if (inScope()) vm.putInFolder(sourceKey, folderId) else ""

    /**
     * The launcher's own in-folder step, from the same [AppCatalog.layout] port the phone page
     * arranges through: [HomeViewModel] keeps the step to itself, and this must not grow a
     * second layout store.
     */
    override fun moveInFolder(sourceKey: String, targetKey: String) {
        if (!inScope()) return
        val ops = AppCatalog.layout ?: error("Home's layout port is not installed")
        ops.moveInFolder(sourceKey, targetKey)
    }

    override fun takeOutOfFolder(sourceKey: String) {
        if (inScope()) vm.takeOutOfFolder(sourceKey)
    }

    override fun renameFolder(folderId: String, name: String) {
        if (inScope()) vm.renameFolder(folderId, name)
    }

    override fun dissolveFolder(folderId: String) {
        if (inScope()) vm.ungroup(folderId)
    }

    override fun folders(): List<Folder> = vm.folders()

    override fun hide(sourceKey: String) {
        if (inScope()) vm.hide(sourceKey)
    }

    override fun resetIcon(sourceKey: String) {
        if (inScope()) vm.resetIcon(sourceKey)
    }

    override fun appEntry(key: String): AppEntry? = vm.entry(key)

    override fun chooseBootTarget(packageName: String?, sourceId: String?) {
        if (inScope()) vm.chooseBootTarget(packageName, sourceId)
    }

    override fun unpinSource(sourceKey: String) {
        if (!inScope()) return
        vm.entry(sourceKey)?.source?.let { vm.setSourcePinned(it, false) }
    }
}