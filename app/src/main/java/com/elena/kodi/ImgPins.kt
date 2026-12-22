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

private class WebImg(val title: String, val thumb: String, val full: String, val w: Int, val h: Int)

private fun getText(u: String, referer: String? = null): String {
    val c = URL(u).openConnection() as HttpURLConnection
    c.connectTimeout = 10000
    c.readTimeout = 15000
    c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36")
    if (referer != null) c.setRequestProperty("Referer", referer)
    if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
    return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
}

/** Google Programmable Search, image search: needs the user's own free API key and search engine id. */
private fun googleImages(q: String, key: String, cx: String): List<WebImg> {
    val out = ArrayList<WebImg>()
    val enc = java.net.URLEncoder.encode(q, "UTF-8")
    for (start in listOf(1, 11)) {
        val j = org.json.JSONObject(getText("https://www.googleapis.com/customsearch/v1?key=$key&cx=$cx&q=$enc&searchType=image&num=10&start=$start&safe=active"))
        val a = j.optJSONArray("items") ?: break
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val im = o.optJSONObject("image")
            out.add(WebImg(o.optString("title"), im?.optString("thumbnailLink") ?: "", o.optString("link"), im?.optInt("width") ?: 0, im?.optInt("height") ?: 0))
        }
    }
    return out
}

/** DuckDuckGo image search (no key needed). */
private fun ddgImages(q: String): List<WebImg> {
    val enc = java.net.URLEncoder.encode(q, "UTF-8")
    val page = getText("https://duckduckgo.com/?q=$enc&iax=images&ia=images")
    val vqd = Regex("vqd=[\"']?([0-9-]+)").find(page)?.groupValues?.get(1) ?: throw java.io.IOException("no search token")
    val j = org.json.JSONObject(getText("https://duckduckgo.com/i.js?l=us-en&o=json&q=$enc&vqd=$vqd&f=,,,,,&p=1", "https://duckduckgo.com/"))
    val a = j.optJSONArray("results") ?: return emptyList()
    val out = ArrayList<WebImg>()
    for (i in 0 until a.length()) {
        val o = a.optJSONObject(i) ?: continue
        out.add(WebImg(o.optString("title"), o.optString("thumbnail"), o.optString("image"), o.optInt("width"), o.optInt("height")))
    }
    return out
}

private fun pinSearch(act: MainActivity, key: String, poster: Boolean, query: String, tv: Boolean, done: () -> Unit) {
    val type = if (tv) "series" else "movie"
    act.promptText(if (poster) "Search posters for" else "Search wallpapers for", query) { q ->
        act.push(AsyncList(act, if (poster) "Choose a poster" else "Choose a wallpaper") {
            val out = ArrayList<Entry>()
            val seen = HashSet<String>()
            fun add(title: String, sub: String, thumb: String, full: String) {
                if (!full.startsWith("http") || !seen.add(full)) return
                out.add(Entry(title.ifEmpty { q }, sub, thumb = "img:" + thumb.ifEmpty { full }) {
                    act.pop()
                    pinSave(act, key, poster, done) {
                        try {
                            httpBytes(full)
                        } catch (e: Exception) {
                            null
                        } ?: (if (thumb.startsWith("http")) httpBytes(thumb) else null)
                    }
                })
            }
            // 1. the web: Google when abang gave a key, else DuckDuckGo
            val webQ = q + (if (poster && !q.lowercase().contains("poster")) " poster" else if (!poster && !q.lowercase().contains("wallpaper")) " wallpaper" else "")
            val useGoogle = Prefs.gKey.isNotEmpty() && Prefs.gCx.isNotEmpty()
            var webErr: String? = null
            try {
                var imgs = if (useGoogle) googleImages(webQ, Prefs.gKey, Prefs.gCx) else ddgImages(webQ)
                val fit = imgs.filter { (it.w <= 0 || it.h <= 0) || (if (poster) it.h >= it.w * 1.2 else it.w >= it.h * 1.3) }
                if (fit.size >= 3) imgs = fit
                for (m in imgs) add(m.title, (if (useGoogle) "Google" else "Web") + (if (m.w > 0) " · ${m.w}×${m.h}" else ""), m.thumb, m.full)
            } catch (e: Exception) {
                webErr = e.message ?: e.toString()
            }
            // 2. the information providers
            for (p in Providers.all().filter { (it.types.contains("series") || it.types.contains("movie")) && (!it.needsKey || it.key.isNotEmpty()) }) {
                for (t in listOf(type, if (tv) "movie" else "series")) {
                    if (!p.types.contains(t)) continue
                    val hits = try { LibScan.search(t, q, p.id) } catch (e: Exception) { emptyList() }
                    for (h in hits.take(8)) {
                        val url = if (poster) h.poster else (try { LibScan.meta(act, t, h.id, false)?.optString("background") } catch (e: Exception) { null } ?: "")
                        add(h.name + (if (h.year.isNotEmpty()) " (${h.year})" else ""), p.name, url, url)
                    }
                }
            }
            if (webErr != null) out.add(0, Entry("Web search did not work", webErr) {})
            out.add(0, Entry(
                if (useGoogle) "Google image search is ON" else "Use Google image search…",
                if (useGoogle) "Tap to change the key or the search engine ID" else "Enter a free key (without it the results come from DuckDuckGo)"
            ) {
                act.promptText("Google API key", Prefs.gKey) { k ->
                    act.promptText("Search engine ID (cx)", Prefs.gCx) { cx ->
                        Prefs.gKey = k.trim()
                        Prefs.gCx = cx.trim()
                        act.overlay.showMessage("Google image search", "Saved. Go back and search again.", "OK", true)
                    }
                }
            })
            out.add(1, Entry("How to get the Google key", "Free, 100 searches a day") {
                act.overlay.showMessage(
                    "Google image search",
                    "1. Make a search engine at programmablesearchengine.google.com: turn on \"Image search\" and \"Search the entire web\", then copy its ID (cx).\n" +
                        "2. Get an API key for \"Custom Search API\" at console.cloud.google.com.\n" +
                        "3. Come back, tap \"Use Google image search\" and enter the key and the ID."
                )
            })
            if (out.size <= 1) out.add(Entry("No pictures found for \"$q\"", "Go back and search with another name") {})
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
