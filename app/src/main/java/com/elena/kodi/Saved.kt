package com.elena.kodi

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One saved video / folder link. kind: file, plugin, pluginfolder, stremio, url */
class SItem(val title: String, val kind: String, val data: String, val extra: String = "", val thumb: String = "", var ts: Long = 0L)

class SFolder(var name: String, val folders: MutableList<SFolder> = ArrayList(), val items: MutableList<SItem> = ArrayList())

/** User library: Movies, TV shows and Favourites, each a tree of folders (e.g. show → season). */
object Saved {
    val KINDS = listOf("movies" to "Movies", "tv" to "TV shows", "fav" to "Favourites", "link" to "Links")
    private var roots: MutableMap<String, SFolder>? = null

    fun label(kind: String): String = KINDS.firstOrNull { it.first == kind }?.second ?: kind

    private fun itemJson(i: SItem) = JSONObject().put("t", i.title).put("k", i.kind).put("d", i.data).put("e", i.extra).put("th", i.thumb).put("ts", i.ts)
    private fun itemFrom(o: JSONObject) = SItem(o.optString("t"), o.optString("k"), o.optString("d"), o.optString("e"), o.optString("th"), o.optLong("ts"))

    private fun folderJson(f: SFolder): JSONObject {
        val o = JSONObject().put("n", f.name)
        val fa = JSONArray()
        f.folders.forEach { fa.put(folderJson(it)) }
        val ia = JSONArray()
        f.items.forEach { ia.put(itemJson(it)) }
        return o.put("f", fa).put("i", ia)
    }

    private fun folderFrom(o: JSONObject): SFolder {
        val f = SFolder(o.optString("n"))
        o.optJSONArray("f")?.let { a -> for (i in 0 until a.length()) f.folders.add(folderFrom(a.getJSONObject(i))) }
        o.optJSONArray("i")?.let { a -> for (i in 0 until a.length()) f.items.add(itemFrom(a.getJSONObject(i))) }
        return f
    }

    private fun load(): MutableMap<String, SFolder> {
        roots?.let { return it }
        val m = HashMap<String, SFolder>()
        try {
            val raw = Prefs.sp.getString("saved_v1", "") ?: ""
            if (raw.isNotEmpty()) {
                val o = JSONObject(raw)
                for ((k, _) in KINDS) o.optJSONObject(k)?.let { m[k] = folderFrom(it) }
            }
        } catch (e: Exception) {
        }
        for ((k, n) in KINDS) if (k !in m) m[k] = SFolder(n)
        roots = m
        return m
    }

    private fun save() {
        val o = JSONObject()
        for ((k, f) in load()) o.put(k, folderJson(f))
        Prefs.sp.edit().putString("saved_v1", o.toString()).apply()
    }

    fun folder(kind: String, path: List<String>): SFolder? {
        var f: SFolder? = load()[kind]
        for (n in path) f = f?.folders?.firstOrNull { it.name == n }
        return f
    }

    fun addFolder(kind: String, path: List<String>, name: String): Boolean {
        val n = name.trim()
        val f = folder(kind, path) ?: return false
        if (n.isEmpty() || f.folders.any { it.name.equals(n, true) }) return false
        f.folders.add(SFolder(n))
        save()
        return true
    }

    fun addItem(kind: String, path: List<String>, item: SItem) {
        val f = folder(kind, path) ?: return
        f.items.removeAll { it.kind == item.kind && it.data == item.data }
        item.ts = System.currentTimeMillis()
        f.items.add(item)
        save()
    }

    fun removeItem(kind: String, path: List<String>, item: SItem) {
        folder(kind, path)?.items?.remove(item)
        save()
    }

    fun removeFolder(kind: String, path: List<String>, name: String) {
        folder(kind, path)?.folders?.removeAll { it.name == name }
        save()
    }

    fun count(f: SFolder): Int = f.items.size + f.folders.sumOf { count(it) }
}

/** Recently played add-on / Stremio videos. */
object AddonHistory {
    private var cache: MutableList<SItem>? = null

    private fun load(): MutableList<SItem> {
        cache?.let { return it }
        val l = ArrayList<SItem>()
        try {
            val a = JSONArray(Prefs.sp.getString("ahist_v1", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                l.add(SItem(o.optString("t"), o.optString("k"), o.optString("d"), o.optString("e"), o.optString("th"), o.optLong("ts")))
            }
        } catch (e: Exception) {
        }
        cache = l
        return l
    }

    private fun save() {
        val a = JSONArray()
        for (i in load()) a.put(JSONObject().put("t", i.title).put("k", i.kind).put("d", i.data).put("e", i.extra).put("th", i.thumb).put("ts", i.ts))
        Prefs.sp.edit().putString("ahist_v1", a.toString()).apply()
    }

    fun list(): List<SItem> = load().toList()

    fun add(item: SItem) {
        val l = load()
        l.removeAll { it.kind == item.kind && it.data == item.data }
        item.ts = System.currentTimeMillis()
        l.add(0, item)
        while (l.size > 100) l.removeAt(l.size - 1)
        save()
    }

    fun remove(item: SItem) {
        load().remove(item)
        save()
    }

    fun clear() {
        load().clear()
        save()
    }
}

fun openSaved(act: MainActivity, i: SItem) {
    when (i.kind) {
        "file" -> if (java.io.File(i.data).exists()) act.playPaths(listOf(i.data), 0)
        else act.overlay.showMessage("Not found", "This file is gone:\n${i.data}")
        "plugin" -> act.resolveAndPlay(i.data, i.title)
        "pluginfolder" -> act.push(pluginScreen(act, i.data, i.title))
        "dir" -> if (java.io.File(i.data).isDirectory) act.push(mediaFolderScreen(act, "tv", i.title, i.data))
        else act.overlay.showMessage("Not found", "This folder is gone:\n${i.data}")
        "peerfile", "peerdir" -> openPeerSaved(act, i)
        "stremiocat" -> {
            val p = i.data.split("|")
            act.push(stremioCatalog(act, p.getOrElse(0) { "" }, p.getOrElse(1) { "movie" }, p.getOrElse(2) { "" }, i.title, null, 0))
        }
        "url" -> act.startPlayer(i.data, i.title, emptyList(), "")
        "stremio" -> {
            val p = i.data.split("|")
            val type = p.getOrElse(0) { "movie" }
            val id = p.getOrElse(1) { "" }
            val base = p.getOrElse(2) { "" }
            if (type == "movie" || id.contains(":") || base.isEmpty()) act.push(stremioStreams(act, type, id, i.title))
            else act.push(stremioMeta(act, base, type, id, i.title))
        }
    }
}

private fun kindText(k: String) = when (k) {
    "file" -> "Local file"
    "plugin" -> "Add-on video"
    "pluginfolder" -> "Add-on folder"
    "dir" -> "Folder"
    "stremiocat" -> "Stremio catalog"
    "peerfile" -> "Paired device video"
    "peerdir" -> "Paired device folder"
    "stremio" -> "Stremio"
    else -> "Link"
}

/** "Add to…": choose Movies / TV shows / Favourites, then a folder (new folders can be created at any depth). */
fun MainActivity.saveTo(item: SItem) {
    overlay.showChoice("Add to", Saved.KINDS.map { it.second }, 0) { i -> pickSaveFolder(this, Saved.KINDS[i].first, emptyList(), item) }
}

private fun pickSaveFolder(act: MainActivity, kind: String, path: List<String>, item: SItem) {
    val f = Saved.folder(kind, path) ?: return
    val where = (listOf(Saved.label(kind)) + path).joinToString(" / ")
    val labels = ArrayList<String>()
    val acts = ArrayList<() -> Unit>()
    labels.add("Add here")
    acts.add {
        Saved.addItem(kind, path, item)
        act.overlay.showMessage("Added", "\"${item.title}\" added to\n$where")
    }
    for (sub in f.folders) {
        labels.add("Folder: ${sub.name}")
        acts.add { pickSaveFolder(act, kind, path + sub.name, item) }
    }
    labels.add("+ New folder")
    acts.add {
        act.promptText("New folder in $where", "") { n ->
            if (Saved.addFolder(kind, path, n)) pickSaveFolder(act, kind, path + n.trim(), item)
            else pickSaveFolder(act, kind, path, item)
        }
    }
    if (path.isNotEmpty()) {
        labels.add("‹ Up one level")
        acts.add { pickSaveFolder(act, kind, path.dropLast(1), item) }
    }
    act.overlay.showChoice(where, labels, 0) { i -> acts[i]() }
}

fun savedScreen(act: MainActivity, kind: String, path: List<String>): ListScreen {
    var self: ListScreen? = null
    val title = if (path.isEmpty()) (if (kind == "fav") "Favourites" else if (kind == "link") "Links" else "Saved " + Saved.label(kind).lowercase()) else path.last()
    val s = ListScreen(act, title) {
        val out = ArrayList<Entry>()
        val f = Saved.folder(kind, path)
        if (f != null) {
            for (sub in f.folders) {
                out.add(
                    Entry(
                        title = sub.name,
                        sub = "${sub.folders.size} folders · ${Saved.count(sub)} videos",
                        menu = {
                            listOf(
                                "Open" to { act.push(savedScreen(act, kind, path + sub.name)) },
                                "Delete folder" to {
                                    act.overlay.showChoice("Delete \"${sub.name}\" and everything in it?", listOf("Delete", "Cancel"), 1) { n ->
                                        if (n == 0) {
                                            Saved.removeFolder(kind, path, sub.name)
                                            self?.reload()
                                        }
                                    }
                                }
                            )
                        }
                    ) { act.push(savedScreen(act, kind, path + sub.name)) }
                )
            }
            for (it in f.items) {
                out.add(
                    Entry(
                        title = it.title,
                        sub = kindText(it.kind),
                        thumb = it.thumb.ifEmpty { null },
                        menu = {
                            listOf(
                                "Open" to { openSaved(act, it) },
                                "Remove" to {
                                    Saved.removeItem(kind, path, it)
                                    self?.reload()
                                }
                            )
                        }
                    ) { openSaved(act, it) }
                )
            }
        }
        out.add(Entry("+ New folder", "Create a folder here (e.g. one per season)") {
            act.promptText("Folder name", "") { n ->
                if (!Saved.addFolder(kind, path, n)) act.overlay.showMessage("Folder", "Name is empty or already exists.")
                self?.reload()
            }
        })
        if (out.size == 1) out.add(0, Entry("Nothing saved here yet",
            if (kind == "link") "Long-press or press Menu on a Stremio title or an add-on video and choose \"Save to link\"" else "Long-press or press Menu on a video and choose \"Add to…\"") {})
        out
    }
    self = s
    return s
}

fun historyScreen(act: MainActivity): ListScreen {
    var self: ListScreen? = null
    val fmt = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
    val s = ListScreen(act, "History") {
        val out = ArrayList<Entry>()
        for (it in AddonHistory.list()) {
            out.add(
                Entry(
                    title = it.title,
                    sub = kindText(it.kind) + " · " + fmt.format(Date(it.ts)),
                    thumb = it.thumb.ifEmpty { null },
                    menu = {
                        listOf(
                            "Open" to { openSaved(act, it) },
                            "Add to…" to { act.saveTo(it) },
                            "Remove from history" to {
                                AddonHistory.remove(it)
                                self?.reload()
                            }
                        )
                    }
                ) { openSaved(act, it) }
            )
        }
        if (out.isEmpty()) out.add(Entry("History is empty", "Videos you play from add-ons and Stremio appear here") {})
        else out.add(Entry("Clear history", "Remove all entries") {
            AddonHistory.clear()
            self?.reload()
        })
        out
    }
    self = s
    return s
}
