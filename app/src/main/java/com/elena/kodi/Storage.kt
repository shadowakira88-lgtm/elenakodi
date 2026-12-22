package com.elena.kodi

import android.content.Context
import android.os.Environment
import android.os.StatFs
import java.io.File

/**
 * Where the big data lives, and moving it to a USB drive / SD card.
 * Made for devices with small internal storage (an 8 GB Android TV box): downloads and the torrent
 * cache can go to the extra drive, the rest of the app data is small.
 */
object Storage {
    class Vol(val label: String, val dir: File)

    fun free(f: File): Long = try {
        StatFs(f.path).availableBytes
    } catch (e: Exception) {
        0L
    }

    fun size(f: File): Long = try {
        if (!f.exists()) 0L else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } catch (e: Exception) {
        0L
    }

    val dataNames = listOf("meta", "cmeta", "peercache")

    /** Posters / fan art ("meta"), title details ("cmeta", "peercache"): on the user's USB / SD card when it works. */
    fun dataDir(ctx: Context, name: String): File {
        val custom = Prefs.dataDir
        if (custom.isNotEmpty()) {
            // always a sub-folder of its own, so clearing can never touch other files
            val f = File(File(custom, "ShadowKodi-data"), name)
            if ((f.isDirectory || f.mkdirs()) && f.canWrite()) return f
        }
        return File(ctx.filesDir, name).also { it.mkdirs() }
    }

    /** Switches the data folder and moves what is already saved to the new place ("" = back to internal). */
    fun moveData(ctx: Context, newPath: String): String {
        val old = dataNames.map { dataDir(ctx, it) }
        Prefs.dataDir = newPath
        var failed = 0
        for ((i, n) in dataNames.withIndex()) {
            val to = dataDir(ctx, n)
            val from = old[i]
            if (from.absolutePath == to.absolutePath) continue
            try {
                from.copyRecursively(to, true)
                from.deleteRecursively()
            } catch (e: Exception) {
                failed++
            }
        }
        return if (failed == 0) "" else "Some files could not be moved; they will be looked up again."
    }

    /** Deletes what is inside the folder but keeps the folder itself. */
    fun empty(f: File) {
        try {
            f.listFiles()?.forEach { it.deleteRecursively() }
        } catch (e: Exception) {
        }
    }

    /** USB drives / SD cards the app can write to with no permission: its own folder on each extra volume. */
    fun volumes(ctx: Context): List<Vol> {
        val out = ArrayList<Vol>()
        val dirs = try {
            ctx.getExternalFilesDirs(null)
        } catch (e: Exception) {
            return out
        }
        for (i in 1 until dirs.size) {
            val f = dirs[i] ?: continue
            if (Environment.getExternalStorageState(f) != Environment.MEDIA_MOUNTED) continue
            val root = File(f.absolutePath.substringBefore("/Android/"))
            val name = root.name.ifEmpty { "storage" }
            out.add(Vol("$name · ${Downloads.gb(free(f))} free", f))
        }
        return out
    }

    /**
     * Lets the user pick where something goes: a USB / SD card (the app's own folder there, no permission needed),
     * any folder (needs "All files access") or back to the default. [sub] is added to a USB / SD choice ("" = none).
     * [onPick] gets the folder path, or "" for the default.
     */
    fun choose(act: MainActivity, title: String, sub: String, onPick: (String) -> Unit) {
        val labels = ArrayList<String>()
        val runs = ArrayList<() -> Unit>()
        for (v in volumes(act)) {
            labels.add("USB / SD card: ${v.label}")
            runs.add { onPick(if (sub.isEmpty()) v.dir.absolutePath else File(v.dir, sub).absolutePath) }
        }
        labels.add("Choose any folder… (needs All files access)")
        runs.add {
            if (!act.hasAccess()) act.requestAccess()
            else act.push(FolderPickerScreen(act, "Pick a folder") { p -> onPick(p) })
        }
        labels.add("Use the default (internal storage)")
        runs.add { onPick("") }
        act.overlay.showChoice(title, labels, -1) { i -> runs[i]() }
    }
}

fun storageScreen(act: MainActivity): AsyncList {
    lateinit var self: AsyncList
    self = AsyncList(act, "Storage") {
        val out = ArrayList<Entry>()
        val st = try {
            StatFs(Environment.getDataDirectory().path)
        } catch (e: Exception) {
            null
        }
        if (st != null) {
            out.add(Entry("Internal storage", "${Downloads.gb(st.availableBytes)} free of ${Downloads.gb(st.totalBytes)}") {})
        }
        val vols = Storage.volumes(act)
        if (vols.isEmpty()) {
            out.add(Entry("No USB drive / SD card found", "Plug it in and open this screen again") {})
        } else {
            for (v in vols) out.add(Entry("USB / SD card", v.label) {})
        }

        val dl = Downloads.folder(act)
        out.add(Entry("Downloads folder", dl.absolutePath + " · " + Downloads.gb(Storage.size(dl)), "Change") {
            Storage.choose(act, "Downloads folder", "Download") { p ->
                Prefs.downloadDir = p
                self.refresh()
                act.overlay.showMessage(
                    "Downloads folder",
                    (if (p.isEmpty()) "Back to the default folder." else "New downloads go to:\n$p") +
                        "\n\nFiles already downloaded stay where they are."
                )
            }
        })

        val td = Torrents.dir(act)
        out.add(Entry("Torrent cache folder", td.absolutePath + " · " + Downloads.gb(Storage.size(td)), "Change") {
            Storage.choose(act, "Torrent cache folder", "") { p ->
                Prefs.torrentDir = p
                self.refresh()
                act.overlay.showMessage(
                    "Torrent cache folder",
                    (if (p.isEmpty()) "Back to the default folder." else "Torrent streams are kept in:\n$p/ShadowKodi-torrents") +
                        "\n\nOnly this one sub-folder is ever cleared."
                )
            }
        })
        out.add(Entry("Clear torrent cache", "Deletes streamed torrent data that is not a download") {
            var sz = 0L
            act.runBusy("Clearing…", { sz = Torrents.cacheSize(act); Torrents.clearCache(act) }) {
                self.refresh()
                act.overlay.showMessage("Torrent cache", "Cleared " + Downloads.gb(sz))
            }
        })

        val wh = File(act.filesDir, "whisper")
        out.add(Entry("AI subtitle models", "Downloaded again when you need them · " + Downloads.gb(Storage.size(wh)), "Delete") {
            act.overlay.showChoice("Delete the AI subtitle models?", listOf("Delete", "Cancel"), 1) { i ->
                if (i == 0) act.runBusy("Deleting…", { Storage.empty(wh) }) { self.refresh() }
            }
        })

        val dd = Storage.dataDir(act, "meta").parentFile ?: act.filesDir
        out.add(Entry("Posters, fan art and title details folder", dd.absolutePath + " · " + Downloads.gb(Storage.dataNames.sumOf { Storage.size(Storage.dataDir(act, it)) }), "Change") {
            Storage.choose(act, "Posters, fan art and title details", "") { p ->
                var warn = ""
                act.runBusy("Moving…", { warn = Storage.moveData(act, p) }) {
                    self.refresh()
                    act.overlay.showMessage(
                        "Posters, fan art and title details",
                        (if (p.isEmpty()) "Back to the internal storage." else "Saved in:\n$p/ShadowKodi-data") +
                            "\n\nWhat was already saved was moved too." + (if (warn.isEmpty()) "" else "\n\n$warn") +
                            "\n\nIf the drive is not plugged in, the app uses the internal storage until it is back."
                    )
                }
            }
        })
        val pics = Storage.dataDir(act, "meta")
        out.add(Entry("Posters and fan art from the information provider", "Downloaded again (smaller) when needed · " + Downloads.gb(Storage.size(pics)), "Clear") {
            act.overlay.showChoice("Clear the posters and fan art?", listOf("Clear", "Cancel"), 1) { i ->
                if (i == 0) act.runBusy("Clearing…", { Storage.empty(pics) }) { self.refresh() }
            }
        })

        val libDirs = listOf(Storage.dataDir(act, "cmeta"), Storage.dataDir(act, "peercache"))
        out.add(Entry("Titles and details cache", "Looked up online again when needed (needs internet) · " + Downloads.gb(libDirs.sumOf { Storage.size(it) }), "Clear") {
            act.overlay.showChoice("Clear the titles and details cache?", listOf("Clear", "Cancel"), 1) { i ->
                if (i == 0) act.runBusy("Clearing…", { libDirs.forEach { Storage.empty(it) } }) { self.refresh() }
            }
        })

        out.add(Entry("Temporary files", Downloads.gb(Storage.size(act.cacheDir)), "Clear") {
            act.runBusy("Clearing…", { Storage.empty(act.cacheDir) }) { self.refresh() }
        })

        // what really takes the space: every folder or file of 50 MB or more inside the app's own data
        val big = ArrayList<Triple<String, String, Long>>() // label, full path, size
        fun walk(root: File, tag: String, d: File, depth: Int) {
            val kids = d.listFiles() ?: return
            for (k in kids) {
                val sz = if (k.isDirectory) Storage.size(k) else k.length()
                if (sz < 50_000_000L) continue
                big.add(Triple(tag + k.absolutePath.removePrefix(root.absolutePath), k.absolutePath, sz))
                if (k.isDirectory && depth < 3) walk(root, tag, k, depth + 1)
            }
        }
        walk(act.filesDir, "app data", act.filesDir, 1)
        act.getExternalFilesDir(null)?.let { walk(it, "app files", it, 1) }
        if (big.isNotEmpty()) {
            out.add(Entry("— Biggest items in the app's data —", "Folders and files of 50 MB or more") {})
            for (b in big.sortedByDescending { it.third }.take(12)) {
                out.add(Entry(b.first, b.second, Downloads.gb(b.third)) {
                    act.overlay.showMessage(Downloads.gb(b.third), b.second)
                })
            }
        }
        out
    }
    return self
}
