package com.elena.kodi

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One entry inside a custom menu. kind: folder | url | addon */
class MEntry(var label: String, var kind: String, var target: String)

/** A main-menu item. type: history | latest | library | browse | addons | settings | custom */
class MItem(var label: String, var type: String, val entries: MutableList<MEntry> = ArrayList())

object MenuCfg {
    val TYPES = listOf("history", "latest", "library", "browse", "addons", "settings")
    val TYPE_NAMES = mapOf(
        "history" to "History", "latest" to "Latest", "library" to "Library",
        "browse" to "Browse", "addons" to "Addons", "settings" to "Elenaku"
    )

    fun defaults(): MutableList<MItem> =
        TYPES.map { MItem(TYPE_NAMES.getValue(it), it) }.toMutableList()

    fun load(): MutableList<MItem> {
        val raw = Prefs.sp.getString("menu_cfg", null) ?: return defaults()
        return try {
            val a = JSONArray(raw)
            val out = ArrayList<MItem>()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val m = MItem(o.getString("label"), o.getString("type"))
                val es = o.optJSONArray("entries")
                if (es != null) {
                    for (k in 0 until es.length()) {
                        val e = es.getJSONObject(k)
                        m.entries.add(MEntry(e.getString("label"), e.getString("kind"), e.getString("target")))
                    }
                }
                out.add(m)
            }
            if (out.none { it.type == "settings" }) out.add(MItem("Elenaku", "settings"))
            out
        } catch (e: Exception) {
            defaults()
        }
    }

    fun save(list: List<MItem>) {
        val a = JSONArray()
        for (m in list) {
            val o = JSONObject()
            o.put("label", m.label)
            o.put("type", m.type)
            val es = JSONArray()
            for (e in m.entries) {
                es.put(JSONObject().put("label", e.label).put("kind", e.kind).put("target", e.target))
            }
            o.put("entries", es)
            a.put(o)
        }
        Prefs.sp.edit().putString("menu_cfg", a.toString()).apply()
    }

    fun reset() {
        Prefs.sp.edit().remove("menu_cfg").apply()
    }

    /** Videos inside a folder path (uses the scanned library, falls back to listing the folder). */
    fun folderVideos(path: String): List<VideoItem> {
        val p = path.trimEnd('/')
        val fromLib = Library.items.filter { (File(it.path).parent ?: "") == p || it.path.startsWith("$p/") }
        if (fromLib.isNotEmpty()) return fromLib.sortedBy { it.name.lowercase() }
        val kids = File(p).listFiles() ?: return emptyList()
        return kids.filter { it.isFile && Library.isVideo(it) }
            .sortedBy { it.name.lowercase() }
            .map { VideoItem(it.absolutePath, it.name, it.length(), it.lastModified()) }
    }

    fun openEntry(act: MainActivity, e: MEntry) {
        when (e.kind) {
            "folder" -> act.push(videoListScreen(act, e.label, folderVideos(e.target)))
            "url" -> act.playPaths(listOf(e.target), 0)
            "addon" -> act.push(pluginScreen(act, e.target, e.label))
        }
    }
}

// ------------------------------------------------------------------ editors

private fun reloadCurrent(act: MainActivity) {
    (act.current() as? ListScreen)?.reload()
}

fun menuEditorScreen(act: MainActivity): ListScreen = ListScreen(act, "Edit menus") {
    val items = MenuCfg.load()
    val out = ArrayList<Entry>()
    items.forEachIndexed { i, m ->
        val kind = if (m.type == "custom") "Custom · ${m.entries.size} entries" else "Built-in · " + MenuCfg.TYPE_NAMES[m.type]
        out.add(Entry(m.label, kind) { menuItemActions(act, i) })
    }
    out.add(Entry("+ Add menu", "Custom menu, or restore a built-in one") { addMenu(act) })
    out
}

private fun addMenu(act: MainActivity) {
    val opts = ArrayList<String>()
    opts.add("Custom menu")
    for (t in MenuCfg.TYPES) opts.add("Built-in: " + MenuCfg.TYPE_NAMES[t])
    act.overlay.showChoice("Add menu", opts, -1) { n ->
        if (n == 0) {
            act.promptText("Menu name", "") { name ->
                val l = MenuCfg.load()
                l.add(MItem(name, "custom"))
                MenuCfg.save(l)
                reloadCurrent(act)
            }
        } else {
            val t = MenuCfg.TYPES[n - 1]
            val l = MenuCfg.load()
            l.add(MItem(MenuCfg.TYPE_NAMES.getValue(t), t))
            MenuCfg.save(l)
            reloadCurrent(act)
        }
    }
}

private fun menuItemActions(act: MainActivity, idx: Int) {
    val l = MenuCfg.load()
    val m = l.getOrNull(idx) ?: return
    val opts = ArrayList<String>()
    opts.add("Rename")
    opts.add("Move left / up")
    opts.add("Move right / down")
    if (m.type == "custom") opts.add("Edit entries")
    opts.add("Delete")
    act.overlay.showChoice(m.label, opts, -1) { n ->
        when (opts[n]) {
            "Rename" -> act.promptText("Menu name", m.label) { v ->
                val l2 = MenuCfg.load()
                l2.getOrNull(idx)?.label = v
                MenuCfg.save(l2)
                reloadCurrent(act)
            }
            "Move left / up" -> {
                if (idx > 0) {
                    val l2 = MenuCfg.load()
                    val x = l2.removeAt(idx)
                    l2.add(idx - 1, x)
                    MenuCfg.save(l2)
                    reloadCurrent(act)
                }
            }
            "Move right / down" -> {
                if (idx < l.size - 1) {
                    val l2 = MenuCfg.load()
                    val x = l2.removeAt(idx)
                    l2.add(idx + 1, x)
                    MenuCfg.save(l2)
                    reloadCurrent(act)
                }
            }
            "Edit entries" -> act.push(entriesEditorScreen(act, idx))
            else -> {
                if (m.type == "settings") {
                    act.overlay.showMessage("Cannot delete", "Elenaku holds the settings, so it must stay. You can rename or move it.")
                } else {
                    val l2 = MenuCfg.load()
                    if (idx in l2.indices) l2.removeAt(idx)
                    MenuCfg.save(l2)
                    reloadCurrent(act)
                }
            }
        }
    }
}

fun entriesEditorScreen(act: MainActivity, menuIdx: Int): ListScreen =
    ListScreen(act, MenuCfg.load().getOrNull(menuIdx)?.label ?: "Entries") {
        val m = MenuCfg.load().getOrNull(menuIdx)
        val out = ArrayList<Entry>()
        if (m != null) {
            m.entries.forEachIndexed { k, e ->
                out.add(Entry(e.label, "${kindName(e.kind)} · ${e.target}") { entryActions(act, menuIdx, k) })
            }
        }
        out.add(Entry("+ Add entry", "Folder, stream URL or addon") { addEntry(act, menuIdx) })
        out
    }

private fun kindName(k: String) = when (k) {
    "folder" -> "Folder"
    "url" -> "Stream URL"
    else -> "Addons"
}

private fun addEntry(act: MainActivity, menuIdx: Int) {
    val kinds = listOf("folder", "url", "addon")
    act.overlay.showChoice("Entry type", listOf("Folder (videos on this device)", "Stream URL", "Addon (plugin://…)"), -1) { n ->
        val kind = kinds[n]
        act.promptText("Entry name", "") { label ->
            val hint = when (kind) {
                "folder" -> "/storage/emulated/0/Movies"
                "url" -> "https://"
                else -> "plugin://"
            }
            act.promptText(if (kind == "folder") "Folder path" else if (kind == "url") "Stream URL" else "Addon URL", hint) { target ->
                val l = MenuCfg.load()
                l.getOrNull(menuIdx)?.entries?.add(MEntry(label, kind, target))
                MenuCfg.save(l)
                reloadCurrent(act)
            }
        }
    }
}

private fun entryActions(act: MainActivity, menuIdx: Int, k: Int) {
    val m = MenuCfg.load().getOrNull(menuIdx) ?: return
    val e = m.entries.getOrNull(k) ?: return
    val opts = listOf("Rename", "Change target", "Move up", "Move down", "Delete")
    act.overlay.showChoice(e.label, opts, -1) { n ->
        val l = MenuCfg.load()
        val es = l.getOrNull(menuIdx)?.entries ?: return@showChoice
        val cur = es.getOrNull(k) ?: return@showChoice
        when (n) {
            0 -> act.promptText("Entry name", cur.label) { v ->
                val l2 = MenuCfg.load()
                l2.getOrNull(menuIdx)?.entries?.getOrNull(k)?.label = v
                MenuCfg.save(l2)
                reloadCurrent(act)
            }
            1 -> act.promptText("Target", cur.target) { v ->
                val l2 = MenuCfg.load()
                l2.getOrNull(menuIdx)?.entries?.getOrNull(k)?.target = v
                MenuCfg.save(l2)
                reloadCurrent(act)
            }
            2 -> if (k > 0) {
                es.add(k - 1, es.removeAt(k))
                MenuCfg.save(l)
                reloadCurrent(act)
            }
            3 -> if (k < es.size - 1) {
                es.add(k + 1, es.removeAt(k))
                MenuCfg.save(l)
                reloadCurrent(act)
            }
            else -> {
                es.removeAt(k)
                MenuCfg.save(l)
                reloadCurrent(act)
            }
        }
    }
}
