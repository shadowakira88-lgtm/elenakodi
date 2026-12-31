package com.elena.kodi

import java.io.File

/** Folders chosen by the user for the Movies and TV shows menus. */
object MediaDirs {
    private fun key(kind: String) = "dirs_$kind"

    fun get(kind: String): List<String> =
        (Prefs.sp.getString(key(kind), "") ?: "").split('\n').filter { it.isNotBlank() }

    private fun put(kind: String, l: List<String>) {
        Prefs.sp.edit().putString(key(kind), l.joinToString("\n")).apply()
    }

    fun add(kind: String, path: String) {
        val l = get(kind).toMutableList()
        if (path !in l) l.add(path)
        put(kind, l)
    }

    /** Move a folder up (-1) or down (+1) in the list. */
    fun move(kind: String, path: String, delta: Int) {
        val l = get(kind).toMutableList()
        val i = l.indexOf(path)
        val j = i + delta
        if (i < 0 || j !in l.indices) return
        l.removeAt(i)
        l.add(j, path)
        put(kind, l)
    }

    /** Put [new] where [old] was (used when a folder moves to another device). */
    fun replace(kind: String, old: String, new: String) {
        val l = get(kind).toMutableList()
        val i = l.indexOf(old)
        if (new in l) l.remove(old)
        else if (i >= 0) l[i] = new
        else l.add(new)
        put(kind, l)
    }

    fun remove(kind: String, path: String) {
        put(kind, get(kind).filter { it != path })
    }

    /** All videos under a folder (recursive). */
    fun videos(path: String): List<VideoItem> {
        val p = path.trimEnd('/')
        if (Library.scanned) {
            val fromLib = Library.items.filter { it.path.startsWith("$p/") }
            if (fromLib.isNotEmpty()) return fromLib.sortedBy { it.name.lowercase() }
        }
        return File(p).walkTopDown()
            .maxDepth(6)
            .onEnter { !it.name.startsWith(".") }
            .filter { it.isFile && Library.isVideo(it) }
            .sortedBy { it.name.lowercase() }
            .map { VideoItem(it.absolutePath, it.name, it.length(), it.lastModified()) }
            .toList()
    }
}
