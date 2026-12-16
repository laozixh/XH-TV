package com.acplus.tv.apps

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

data class Folder(val id: String, val name: String, val apps: List<String>) {
    val key: String get() = FOLDER_KEY_PREFIX + id
}

const val FOLDER_KEY_PREFIX = "folder:"

class Arrangement(val home: List<AppEntry>, val folders: Map<String, List<AppEntry>>, val hidden: List<AppEntry>)

class LayoutStore(
    context: Context,
    /**
     * The iPad rule that a folder left with a single app dissolves and that app takes the
     * folder's place on Home. The phone home follows it; the TV keeps a one-app folder until
     * it is ungrouped, exactly as before. Off by default, so the shared data layer keeps its
     * old behaviour for every caller that does not ask for the rule.
     */
    private val dissolveLoneFolder: Boolean = false,
) {
    private val prefs = context.getSharedPreferences("layout", Context.MODE_PRIVATE)

    private var order: List<String> =
        prefs.getString("order", null)?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
    private var hidden: Set<String> = prefs.getStringSet("hidden", null)?.toSet() ?: emptySet()
    private var folders: Map<String, Folder> = readFolders(prefs.getString("folders", null))
    private var initialized = prefs.getBoolean("initialized", false)

    fun arrange(all: List<AppEntry>, folderTile: (Folder, List<AppEntry>) -> AppEntry): Arrangement {
        val byKey = all.associateBy { it.key }
        if (!initialized) {
            order = all.sortedWith(Defaults.comparator).map { it.key }
            hidden = Defaults.hidden(byKey.keys)
            initialized = true
        }
        val known = order.toHashSet().apply { folders.values.forEach { addAll(it.apps) } }
        val fresh = all.filter { it.key !in known }.sortedWith(Defaults.comparator).map { it.key }
        order = order + fresh
        save()
        val contents = folders.mapValues { (_, f) -> f.apps.mapNotNull(byKey::get).filter { it.key !in hidden } }
        val home = order.mapNotNull { key ->
            val folder = folderOf(key)
            if (folder != null) contents[folder.id]?.takeIf { it.isNotEmpty() }?.let { folderTile(folder, it) }
            else byKey[key]?.takeIf { key !in hidden }
        }
        val inAnyOrder = order + folders.values.flatMap { it.apps }
        return Arrangement(home, contents, inAnyOrder.mapNotNull(byKey::get).filter { it.key in hidden })
    }

    fun folders(): List<Folder> = order.mapNotNull(::folderOf)

    fun leading(tiles: Int, installed: Set<String>): Set<String> = buildSet {
        var n = 0
        for (key in order) {
            if (n >= tiles) break
            if (key in hidden) continue
            val folder = folderOf(key)
            if (folder != null) {
                val inside = folder.apps.filter { it !in hidden && it in installed }
                if (inside.isEmpty()) continue
                addAll(inside.take(9))
            } else if (key in installed) add(key)
            else continue
            n++
        }
    }

    private fun folderHolding(key: String): Folder? = folders.values.firstOrNull { key in it.apps }

    fun putInFolder(key: String, id: String?, newName: String): String {
        val list = order.toMutableList()
        val at = list.indexOf(key).takeIf { it >= 0 }
            ?: folderHolding(key)?.let { list.indexOf(it.key) + 1 }?.takeIf { it > 0 }
            ?: list.size
        takeOut(key, list)
        val folder = id?.let(folders::get)
        val into = if (folder != null) {
            folder.copy(apps = folder.apps + key)
        } else {
            val newId = ((folders.keys.mapNotNull { it.toIntOrNull() }.maxOrNull() ?: 0) + 1).toString()
            Folder(newId, newName, listOf(key)).also { list.add(at.coerceAtMost(list.size), it.key) }
        }
        folders = folders + (into.id to into)
        dropEmpty(list)
        order = list
        save()
        return into.id
    }

    private fun nextFolderId(): String =
        ((folders.keys.mapNotNull { it.toIntOrNull() }.maxOrNull() ?: 0) + 1).toString()

    /**
     * Drops [dragged] onto [target], as the iPad does: into the folder [target] is, or into a
     * new folder called [newName] holding both, which takes the target's place on Home with the
     * target first. A folder tile is only ever reordered, never nested. Returns the folder's id,
     * or null when the drop means nothing.
     */
    fun mergeInto(dragged: String, target: String, newName: String): String? {
        if (dragged == target || folderOf(dragged) != null || folderHolding(dragged) != null) return null
        folderOf(target)?.let { return putInFolder(dragged, it.id, newName) }
        if (target.startsWith(FOLDER_KEY_PREFIX) || target !in order || dragged !in order) return null
        val list = order.toMutableList()
        takeOut(dragged, list)
        val at = list.indexOf(target)
        if (at < 0) return null
        val folder = Folder(nextFolderId(), newName, listOf(target, dragged))
        folders = folders + (folder.id to folder)
        list[at] = folder.key
        dropEmpty(list)
        order = list
        save()
        return folder.id
    }

    /**
     * PHONE-SEAM: takes [key] out of its folder and puts it on Home in [target]'s slot, shifting
     * the target and the ones after it (AOSP Launcher3's `Folder.onDropCompleted` hands the item
     * to the workspace view under the drop). With a null [target] it joins the end of Home. A
     * drop back on the source folder's own tile means nothing. Returns whether Home changed.
     */
    fun moveOutOfFolder(key: String, target: String?): Boolean {
        val folder = folderHolding(key) ?: return false
        if (target == folder.key) return false
        if (target != null && target !in order) return false
        val list = order.toMutableList()
        takeOut(key, list)
        val at = if (target == null) list.size else list.indexOf(target)
        if (at < 0) return false
        list.add(at.coerceIn(0, list.size), key)
        dropEmpty(list)
        order = list
        save()
        return true
    }

    /**
     * PHONE-SEAM: drops the folder-held [key] onto [target] as [mergeInto] does for a Home tile:
     * into the folder [target] is, or into a new folder called [newName] holding both, which takes
     * the target's place with the target first. The source folder follows the usual rules (the
     * phone's one-app dissolve included). Returns the folder's id, or null when the drop means
     * nothing.
     */
    fun mergeOutOfFolder(key: String, target: String, newName: String): String? {
        val holder = folderHolding(key) ?: return null
        if (target == holder.key || target == key || target !in order) return null
        folderOf(target)?.let { return putInFolder(key, it.id, newName) }
        val list = order.toMutableList()
        takeOut(key, list)
        val at = list.indexOf(target)
        if (at < 0) return null
        val folder = Folder(nextFolderId(), newName, listOf(target, key))
        folders = folders + (folder.id to folder)
        list[at] = folder.key
        dropEmpty(list)
        order = list
        save()
        return folder.id
    }

    /** Takes [key] out of its folder and puts it on Home just after the folder, which dissolves
     * once it has a single app left: that app then takes the folder's place, as on the iPad. */
    fun takeOutOfFolder(key: String) {
        val folder = folderHolding(key) ?: return
        val list = order.toMutableList()
        if (!dissolveLoneFolder) {
            // The TV's rule: the app sits just after its folder, which keeps its place.
            takeOut(key, list)
            val at = list.indexOf(folder.key)
            list.add(if (at >= 0) at + 1 else list.size, key)
            dropEmpty(list)
            order = list
            save()
            return
        }
        list.remove(key)
        val at = list.indexOf(folder.key)
        val left = folder.apps - key
        val insertAt = when {
            // The last app out: the folder tile goes and the app takes its place.
            left.isEmpty() -> {
                if (at >= 0) list.removeAt(at)
                if (at >= 0) at else list.size
            }
            // One app left: the folder dissolves, that app takes its slot and the app leaving follows it.
            left.size == 1 -> {
                if (at >= 0) list[at] = left.single() else list.add(left.single())
                if (at >= 0) at + 1 else list.size
            }
            // The folder stays; the app leaving sits just after it.
            else -> if (at >= 0) at + 1 else list.size
        }
        list.add(insertAt.coerceIn(0, list.size), key)
        folders = if (left.size <= 1) folders - folder.id else folders + (folder.id to folder.copy(apps = left))
        dropEmpty(list)
        order = list
        save()
    }

    fun moveInFolder(key: String, target: String) {
        if (key == target) return
        val folder = folderHolding(key)?.takeIf { target in it.apps } ?: return
        val list = folder.apps.toMutableList()
        val from = list.indexOf(key)
        val to = list.indexOf(target)
        list.removeAt(from)
        list.add(list.indexOf(target).let { if (from < to) it + 1 else it }, key)
        folders = folders + (folder.id to folder.copy(apps = list))
        save()
    }

    fun renameFolder(id: String, name: String) {
        val folder = folders[id] ?: return
        folders = folders + (id to folder.copy(name = name))
        save()
    }

    fun ungroup(id: String) {
        val folder = folders[id] ?: return
        val list = order.toMutableList()
        val at = list.indexOf(folder.key)
        list.remove(folder.key)
        list.addAll(if (at >= 0) at else list.size, folder.apps.filter { it !in list })
        folders = folders - id
        order = list
        save()
    }

    private fun folderOf(key: String): Folder? =
        if (key.startsWith(FOLDER_KEY_PREFIX)) folders[key.removePrefix(FOLDER_KEY_PREFIX)] else null

    /**
     * Removes [key] from Home's [list] and from whatever folder holds it. With
     * [dissolveLoneFolder], a folder left with a single app gives that app the folder's place,
     * as the iPad dissolves a folder down to one.
     */
    private fun takeOut(key: String, list: MutableList<String>) {
        list.remove(key)
        val holder = folderHolding(key) ?: return
        val left = holder.apps - key
        if (dissolveLoneFolder && left.size == 1) {
            val at = list.indexOf(holder.key)
            if (at >= 0) list[at] = left.single() else list.add(left.single())
            folders = folders - holder.id
        } else {
            folders = folders + (holder.id to holder.copy(apps = left))
        }
    }

    private fun dropEmpty(list: MutableList<String>) {
        val empty = folders.values.filter { it.apps.isEmpty() }
        empty.forEach { list.remove(it.key) }
        folders = folders - empty.map { it.id }.toSet()
    }

    fun hide(key: String) { hidden = hidden + key; save() }
    fun unhide(key: String) { hidden = hidden - key; save() }

    fun move(key: String, target: String) {
        if (key == target) return
        val list = order.toMutableList()
        val from = list.indexOf(key)
        val to = list.indexOf(target)
        if (from < 0 || to < 0) return
        list.removeAt(from)
        val insertAt = list.indexOf(target).let { if (from < to) it + 1 else it }
        list.add(insertAt, key)
        order = list
        save()
    }

    private fun save() = prefs.edit {
        putString("order", order.joinToString(","))
        putStringSet("hidden", hidden)
        putString("folders", JSONArray().apply {
            folders.values.forEach { f ->
                put(JSONObject().put("id", f.id).put("name", f.name).put("apps", JSONArray(f.apps)))
            }
        }.toString())
        putBoolean("initialized", true)
    }

    private fun readFolders(json: String?): Map<String, Folder> = runCatching {
        val array = JSONArray(json ?: return@runCatching emptyMap())
        (0 until array.length()).associate { i ->
            val o = array.getJSONObject(i)
            val apps = o.getJSONArray("apps").let { a -> (0 until a.length()).map(a::getString) }
            o.getString("id") to Folder(o.getString("id"), o.getString("name"), apps)
        }
    }.getOrDefault(emptyMap())
}

private object Defaults {
    private val preferred = listOf(
        "com.acplus.tv.weather",
        "com.acplus.tv.store",
        "com.ktcp.video",
        "com.gitvdemo.video",
        "com.cibn.tv",
        "com.hunantv.license",
        "com.xiaodianshi.tv.yst",
        "com.netflix.ninja",
        "com.google.android.youtube.tv",
        "com.apple.atve.androidtv.appletv",
        "com.disney.disneyplus",
        "com.amazon.amazonvideo.livingroom",
        "com.hbo.hbonow",
        "com.spotify.tv.android",
        "com.mitv.mivideoplayer",
        "com.quark.yun.tv",
    )

    private val utilities = listOf(
        "com.xiaomi.mitv.settings",
        "com.android.tv.settings",
        "com.xiaomi.mitv.tvmanager",
        "com.mitv.tvhome",
        "com.google.android.tvlauncher",
        "com.google.android.apps.tv.launcherx",
    )

    val comparator = compareBy<AppEntry>(
        { preferred.indexOf(it.key).let { i -> if (i < 0) Int.MAX_VALUE else i } },
        { if (it.key in utilities || it.key.startsWith("com.android.")) 1 else 0 },
        { utilities.indexOf(it.key) },
        { it.label.lowercase() },
    )

    fun hidden(installed: Set<String>): Set<String> = buildSet {
        if ("com.xiaomi.mitv.settings" in installed) add("com.android.tv.settings")
    }
}
