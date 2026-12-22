package com.elena.kodi

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * A folder's or video's own poster and wallpaper, chosen by hand. Kept apart from the content (title, plot, provider)
 * that was set for it: only the pictures change. Files are named <hash of the key>_p_<time>.jpg / _f_<time>.jpg.
 */
object ImgPins {
    private var cFor: String? = null
    private var cDir: File? = null
    private var stamp = -1L
    private var files: List<File> = emptyList()

    @Synchronized private fun dir(ctx: Context): File {
        if (cDir == null || cFor != Prefs.dataDir) {
            cFor = Prefs.dataDir
            cDir = File(Storage.dataDir(ctx, "meta"), "pins").also { it.mkdirs() }
            stamp = -1L
        }
        return cDir!!
    }

    private fun hash(key: String): String =
        MessageDigest.getInstance("MD5").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }.take(12)

    @Synchronized private fun list(ctx: Context): List<File> {
        val d = dir(ctx)
        val m = d.lastModified()
        if (m != stamp) {
            files = d.listFiles()?.toList() ?: emptyList()
            stamp = m
        }
        return files
    }

    /** (poster, wallpaper) as "img:file:…", null where nothing was chosen. */
    fun get(ctx: Context, key: String): Pair<String?, String?> {
        val h = hash(key)
        val fs = list(ctx)
        val p = fs.firstOrNull { it.name.startsWith("${h}_p_") }
        val f = fs.firstOrNull { it.name.startsWith("${h}_f_") }
        return Pair(p?.let { "img:file:" + it.absolutePath }, f?.let { "img:file:" + it.absolutePath })
    }

    @Synchronized fun clear(ctx: Context, key: String, poster: Boolean) {
        val pre = "${hash(key)}_${if (poster) "p" else "f"}_"
        dir(ctx).listFiles()?.filter { it.name.startsWith(pre) }?.forEach { it.delete() }
        stamp = -1L
    }

    @Synchronized fun save(ctx: Context, key: String, poster: Boolean, bytes: ByteArray): Boolean {
        val d = dir(ctx)
        val h = hash(key)
        val tag = if (poster) "p" else "f"
        val f = File(d, "${h}_${tag}_${System.currentTimeMillis()}.jpg")
        if (!Meta.saveBytes(bytes, f, if (poster) 600 else 1280)) {
            f.delete()
            return false
        }
        d.listFiles()?.filter { it.name.startsWith("${h}_${tag}_") && it != f }?.forEach { it.delete() }
        stamp = -1L
        return true
    }
}

private val IMG_EXT = setOf("jpg", "jpeg", "png", "webp")

private fun httpBytes(url: String): ByteArray? {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 10000
    c.readTimeout = 20000
    c.setRequestProperty("User-Agent", "ElenaKodi/1.0 (Android)")
    if (c.responseCode !in 200..299) return null
    val b = c.inputStream.use { it.readBytes() }
    return if (b.size > 40_000_000) null else b
}

/** "Change poster…" and "Change wallpaper…" for a folder or video menu. [key] identifies the folder / video. */
fun pinMenu(act: MainActivity, key: String, query: String, tv: Boolean, done: () -> Unit): List<Pair<String, () -> Unit>> = listOf(
    "Change poster (small picture)…" to { pinChoose(act, key, true, query, tv, done) },
    "Change wallpaper (background)…" to { pinChoose(act, key, false, query, tv, done) }
)

private fun pinSave(act: MainActivity, key: String, poster: Boolean, done: () -> Unit, load: () -> ByteArray?) {
    var ok = false
    act.runBusy("Saving the picture…", {
        ok = try {
            val b = load()
            b != null && ImgPins.save(act, key, poster, b)
        } catch (e: Exception) {
            false
        }
    }) {
        if (!ok) act.overlay.showMessage("Picture", "That picture could not be used.", "OK", true)
        done()
    }
}

private fun pinChoose(act: MainActivity, key: String, poster: Boolean, query: String, tv: Boolean, done: () -> Unit) {
    val pins = ImgPins.get(act, key)
    val pinned = (if (poster) pins.first else pins.second) != null
    val labels = ArrayList<String>()
    val runs = ArrayList<() -> Unit>()
    labels.add("Search online")
    runs.add { pinSearch(act, key, poster, query, tv, done) }
    labels.add("Pick a picture on this device")
    runs.add { pinBrowse(act, key, poster, null, done) }
    for (p in Peers.all(act)) {
        labels.add("Pick a picture on ${p.name}")
        runs.add { pinBrowse(act, key, poster, p, done) }
    }
    labels.add("Type an image address (URL)…")
    runs.add {
        act.promptText("Image address", "https://") { u -> pinSave(act, key, poster, done) { httpBytes(u.trim()) } }
    }
    if (pinned) {
        labels.add("Back to the automatic picture")
        runs.add {
            ImgPins.clear(act, key, poster)
            done()
        }
    }
    act.overlay.showChoice(if (poster) "Poster" else "Wallpaper", labels, -1) { i -> runs[i]() }
}

private fun pinSearch(act: MainActivity, key: String, poster: Boolean, query: String, tv: Boolean, done: () -> Unit) {
    val type = if (tv) "series" else "movie"
    act.promptText(if (poster) "Search posters for" else "Search wallpapers for", query) { q ->
        act.push(AsyncList(act, if (poster) "Choose a poster" else "Choose a wallpaper") {
            val out = ArrayList<Entry>()
            val seen = HashSet<String>()
            // both kinds of title: a "movie" folder can hold a series and the other way round
            for (p in Providers.all().filter { (it.types.contains("series") || it.types.contains("movie")) && (!it.needsKey || it.key.isNotEmpty()) }) {
                for (t in listOf(type, if (tv) "movie" else "series")) {
                    if (!p.types.contains(t)) continue
                    val hits = try { LibScan.search(t, q, p.id) } catch (e: Exception) { emptyList() }
                    for (h in hits.take(8)) {
                        val url = if (poster) h.poster else (try { LibScan.meta(act, t, h.id, false)?.optString("background") } catch (e: Exception) { null } ?: "")
                        if (!url.startsWith("http") || !seen.add(url)) continue
                        out.add(Entry(h.name + (if (h.year.isNotEmpty()) " (${h.year})" else ""), p.name, thumb = "img:$url") {
                            act.pop()
                            pinSave(act, key, poster, done) { httpBytes(url) }
                        })
                    }
                }
            }
            if (out.isEmpty()) out.add(Entry("No pictures found for \"$q\"", "Go back and search with another name") {})
            out
        })
    }
}

private fun pinBrowse(act: MainActivity, key: String, poster: Boolean, peer: Peer?, done: () -> Unit) {
    if (peer == null && !act.hasAccess()) {
        act.requestAccess()
        return
    }
    val base = act.depth()
    val pick: (String) -> Unit = { path ->
        while (act.depth() > base) act.pop()
        pinSave(act, key, poster, done) {
            if (peer == null) {
                File(path).takeIf { it.length() < 40_000_000 }?.readBytes()
            } else {
                val c = URL(Peers.streamUrl(act, peer, path)).openConnection() as HttpURLConnection
                c.connectTimeout = 10000
                c.readTimeout = 30000
                val b = c.inputStream.use { it.readBytes() }
                if (b.size > 40_000_000) null else b
            }
        }
    }
    act.push(imageBrowser(act, peer, null, peer?.name ?: "This device", pick))
}

/** Folders and pictures (jpg, png, webp) on this device or on a paired device; pick a picture to use it. */
fun imageBrowser(act: MainActivity, peer: Peer?, path: String?, title: String, onPick: (String) -> Unit): ListScreen =
    AsyncList(act, title) {
        val out = ArrayList<Entry>()
        try {
            if (peer == null) {
                if (path == null) {
                    for (r in Library.roots(act)) {
                        val label = if (r == android.os.Environment.getExternalStorageDirectory()) "Internal storage" else r.name
                        out.add(Entry(label, r.absolutePath) { act.push(imageBrowser(act, null, r.absolutePath, label, onPick)) })
                    }
                } else {
                    val kids = File(path).listFiles()?.filter { !it.name.startsWith(".") } ?: emptyList()
                    for (d in kids.filter { it.isDirectory }.sortedBy { it.name.lowercase() }) {
                        out.add(Entry(d.name, "Folder") { act.push(imageBrowser(act, null, d.absolutePath, d.name, onPick)) })
                    }
                    for (f in kids.filter { it.isFile && it.extension.lowercase() in IMG_EXT }.sortedBy { it.name.lowercase() }) {
                        out.add(Entry(f.name, fmtSize(f.length()), thumb = "img:file:" + f.absolutePath) { onPick(f.absolutePath) })
                    }
                }
            } else {
                if (path == null) {
                    for (r in Peers.roots(peer)) out.add(Entry(r.name, r.path) { act.push(imageBrowser(act, peer, r.path, r.name, onPick)) })
                } else {
                    val items = Peers.list(peer, path).filter { !it.name.startsWith(".") }
                    for (d in items.filter { it.dir }.sortedBy { it.name.lowercase() }) {
                        out.add(Entry(d.name, "Folder") { act.push(imageBrowser(act, peer, d.path, d.name, onPick)) })
                    }
                    for (f in items.filter { !it.dir && it.name.substringAfterLast('.', "").lowercase() in IMG_EXT }.sortedBy { it.name.lowercase() }) {
                        out.add(Entry(f.name, fmtSize(f.size)) { onPick(f.path) })
                    }
                }
            }
            if (out.isEmpty()) out.add(Entry("No folders or pictures here", "") {})
        } catch (e: Exception) {
            out.add(Entry("Cannot open this", e.message ?: e.toString()) {})
        }
        out
    }
