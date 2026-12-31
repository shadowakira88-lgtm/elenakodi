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

    /** Rules "new root -> old root" written when a folder moved to another device, so its hand-picked pictures follow it. */
    private fun aliasFile(ctx: Context) = File(dir(ctx), "aliases.txt")

    @Synchronized fun alias(ctx: Context, newRoot: String, oldRoot: String) {
        val f = aliasFile(ctx)
        f.appendText(newRoot.trimEnd('/') + "\t" + oldRoot.trimEnd('/') + "\n")
        stamp = -1L
    }

    /** This key and the keys it had before folder moves, newest first. */
    @Synchronized private fun keyChain(ctx: Context, key: String): List<String> {
        val out = arrayListOf(key)
        val rules = try { aliasFile(ctx).readLines().mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } } } catch (e: Exception) { emptyList() }
        if (rules.isEmpty()) return out
        var cur = key
        repeat(6) {
            val r = rules.lastOrNull { cur == it.first || cur.startsWith(it.first + "/") } ?: return out
            cur = r.second + cur.substring(r.first.length)
            out.add(cur)
        }
        return out
    }

    /** (poster, wallpaper) as "img:file:…", null where nothing was chosen. */
    fun get(ctx: Context, key: String): Pair<String?, String?> {
        val fs = list(ctx)
        var p: File? = null
        var f: File? = null
        for (k in keyChain(ctx, key)) {
            val h = hash(k)
            if (p == null) p = fs.firstOrNull { it.name.startsWith("${h}_p_") }
            if (f == null) f = fs.firstOrNull { it.name.startsWith("${h}_f_") }
            if (p != null && f != null) break
        }
        return Pair(p?.let { "img:file:" + it.absolutePath }, f?.let { "img:file:" + it.absolutePath })
    }

    @Synchronized fun clear(ctx: Context, key: String, poster: Boolean) {
        for (k in keyChain(ctx, key)) {
            val pre = "${hash(k)}_${if (poster) "p" else "f"}_"
            dir(ctx).listFiles()?.filter { it.name.startsWith(pre) }?.forEach { it.delete() }
        }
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

private fun getText(u: String, referer: String? = null, desktop: Boolean = false): String {
    val c = URL(u).openConnection() as HttpURLConnection
    c.connectTimeout = 10000
    c.readTimeout = 15000
    c.setRequestProperty("User-Agent", if (desktop) "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36" else "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36")
    c.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
    if (referer != null) c.setRequestProperty("Referer", referer)
    if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
    return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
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

private class Hit(val title: String, val sub: String, val thumb: String, val full: String)

private fun urlDecodeHtml(t: String) = t.replace("&quot;", "\"").replace("&amp;", "&").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")

/** Bing image search page (no key needed): a second web source when DuckDuckGo does not answer. */
private fun bingImages(q: String): List<WebImg> {
    val enc = java.net.URLEncoder.encode(q, "UTF-8")
    val html = getText("https://www.bing.com/images/async?q=$enc&first=1&count=35&mmasync=1", null, true)
    val out = ArrayList<WebImg>()
    for (m in Regex(" m=\"(\\{.*?\\})\"").findAll(html)) {
        try {
            val o = org.json.JSONObject(urlDecodeHtml(m.groupValues[1]))
            val full = o.optString("murl")
            if (full.startsWith("http")) out.add(WebImg(o.optString("t"), o.optString("turl"), full, 0, 0))
        } catch (e: Exception) {
        }
    }
    return out
}

private fun webImages(q: String): List<WebImg> {
    var err = ""
    try {
        val r = ddgImages(q)
        if (r.isNotEmpty()) return r
    } catch (e: Exception) {
        err = "DuckDuckGo: " + (e.message ?: e.toString())
    }
    try {
        val r = bingImages(q)
        if (r.isNotEmpty()) return r
    } catch (e: Exception) {
        err += " Bing: " + (e.message ?: e.toString())
    }
    throw java.io.IOException(err.ifEmpty { "no results" })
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
            val webQ = q + (if (poster && !q.lowercase().contains("poster")) " poster" else if (!poster && !q.lowercase().contains("wallpaper")) " wallpaper" else "")
            // the web and every information provider are asked at the same time, each with its own time limit
            val pool = java.util.concurrent.Executors.newFixedThreadPool(6)
            val web = pool.submit<List<WebImg>> { webImages(webQ) }
            val provs = ArrayList<Pair<String, java.util.concurrent.Future<List<Hit>>>>()
            for (p in Providers.all().filter { (it.types.contains("series") || it.types.contains("movie")) && (!it.needsKey || it.key.isNotEmpty()) }) {
                for (t in listOf(type, if (tv) "movie" else "series")) {
                    if (!p.types.contains(t)) continue
                    provs.add(p.name to pool.submit<List<Hit>> {
                        val r = ArrayList<Hit>()
                        val hits = try { LibScan.search(t, q, p.id) } catch (e: Exception) { emptyList() }
                        for (h in hits.take(6)) {
                            val url = if (poster) h.poster else (try { LibScan.meta(act, t, h.id, false)?.optString("background") } catch (e: Exception) { null } ?: "")
                            r.add(Hit(h.name + (if (h.year.isNotEmpty()) " (${h.year})" else ""), p.name, url, url))
                        }
                        r
                    })
                }
            }
            var webErr: String? = null
            try {
                var imgs = web.get(14, java.util.concurrent.TimeUnit.SECONDS)
                val fit = imgs.filter { (it.w <= 0 || it.h <= 0) || (if (poster) it.h >= it.w * 1.2 else it.w >= it.h * 1.3) }
                if (fit.size >= 3) imgs = fit
                for (m in imgs) add(m.title, "Web" + (if (m.w > 0) " · ${m.w}×${m.h}" else ""), m.thumb, m.full)
            } catch (e: java.util.concurrent.TimeoutException) {
                web.cancel(true)
                webErr = "Took too long"
            } catch (e: Exception) {
                webErr = (e.cause?.message ?: e.message ?: e.toString())
            }
            for ((_, f) in provs) {
                try {
                    for (h in f.get(8, java.util.concurrent.TimeUnit.SECONDS)) add(h.title, h.sub, h.thumb, h.full)
                } catch (e: Exception) {
                    f.cancel(true)
                }
            }
            pool.shutdownNow()
            if (webErr != null) out.add(0, Entry("Web search did not work", webErr) {})
            if (out.isEmpty() || (out.size == 1 && webErr != null)) out.add(Entry("No pictures found for \"$q\"", "Go back and search with another name") {})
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
                        out.add(Entry(f.name, fmtSize(f.size), thumb = "img:" + Peers.thumbUrl(act, peer, f.path)) { onPick(f.path) })
                    }
                }
            }
            if (out.isEmpty()) out.add(Entry("No folders or pictures here", "") {})
        } catch (e: Exception) {
            out.add(Entry("Cannot open this", e.message ?: e.toString()) {})
        }
        out
    }
