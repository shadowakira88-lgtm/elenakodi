package com.elena.kodi

import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Movies / TV shows folders shown like Kodi's library: real titles, posters, fan art, plot and trailer;
 * TV shows grouped into show → season → episode with episode titles. Looked up with LibScan.
 */

private fun img(u: String?): String? = u?.takeIf { it.startsWith("http") }?.let { "img:$it" }

private fun resume(path: String): Pair<String, Float> {
    val h = History.get(path) ?: return Pair("", 0f)
    return Pair(if (h.pos > 5000) fmtTime(h.pos) else "", if (h.dur > 0) h.pos.toFloat() / h.dur else 0f)
}

/**
 * Folder menu: "Search this show online (wrong show?)" and "Set content for this video only".
 * Search, pick the right title, and this folder shows it (nothing else changes). [anyProvider] adds "another provider".
 */
fun metaFolderFix(act: MainActivity, ref: MetaRef, query: String, prov: String = Providers.defaultId, anyProvider: Boolean = false, done: () -> Unit) {
    val type = if (ref.tv) "series" else "movie"
    act.promptText(if (ref.tv) "TV show name" else "Movie name", query) { q ->
        act.overlay.showMessage("Searching", "Looking up \"$q\"…", null)
        Thread {
            val hits = LibScan.search(type, q, prov)
            act.ui.post {
                act.overlay.dismiss()
                val others = if (anyProvider) Providers.all().filter { it.id != prov && it.types.contains(type) && (!it.needsKey || it.key.isNotEmpty()) } else emptyList()
                val labels = hits.map { h -> h.name + (if (h.year.isNotEmpty()) " (${h.year})" else "") } +
                    "Search again with another name…" +
                    (if (anyProvider) listOf("Search with another provider… (now: ${Providers.byId(prov)?.name ?: prov})") else emptyList()) +
                    "None of these — show the folder name"
                act.overlay.showChoice(if (hits.isEmpty()) "Nothing found for \"$q\"" + ((Providers.byId(prov) as? Providers.Tmdb)?.lastError?.takeIf { it.isNotEmpty() }?.let { " – $it" } ?: "") else "Which one is it?", labels, 0) { i ->
                    if (i == hits.size) {
                        metaFolderFix(act, ref, q, prov, anyProvider, done)
                        return@showChoice
                    }
                    if (anyProvider && i == hits.size + 1) {
                        if (others.isEmpty()) {
                            act.overlay.showMessage("Providers", "No other provider is ready for this. Download more in Set content → Information providers (some need an API key).", "OK", true)
                            return@showChoice
                        }
                        act.overlay.showChoice("Search with which provider?", others.map { it.name }, 0) { k ->
                            metaFolderFix(act, ref, q, others[k].id, anyProvider, done)
                        }
                        return@showChoice
                    }
                    val h = hits.getOrNull(i)
                    Meta.setOverride(act, ref, type, h?.id ?: "", h?.name ?: "", h?.year ?: "")
                    done()
                }
            }
        }.start()
    }
}

/** Folder menu: change the small picture (poster) or the wallpaper (fan art) by searching the providers, or by an image address. */
fun metaFolderImage(act: MainActivity, ref: MetaRef, poster: Boolean, query: String, done: () -> Unit) {
    val type = if (ref.tv) "series" else "movie"
    act.promptText(if (poster) "Search posters for" else "Search wallpapers for", query) { q ->
        act.push(AsyncList(act, if (poster) "Choose a poster" else "Choose a wallpaper") {
            val out = ArrayList<Entry>()
            out.add(Entry("Type an image address (URL)…", "https://…") {
                act.promptText("Image address", "https://") { u ->
                    Meta.setImage(act, ref, poster, u.trim())
                    act.pop()
                    done()
                }
            })
            val seen = HashSet<String>()
            for (p in Providers.all().filter { it.types.contains(type) && (!it.needsKey || it.key.isNotEmpty()) }) {
                val hits = try { LibScan.search(type, q, p.id) } catch (e: Exception) { emptyList() }
                for (h in hits.take(8)) {
                    val url = if (poster) h.poster else (try { LibScan.meta(act, type, h.id, false)?.optString("background") } catch (e: Exception) { null } ?: "")
                    if (!url.startsWith("http") || !seen.add(url)) continue
                    out.add(Entry(h.name + (if (h.year.isNotEmpty()) " (${h.year})" else ""), p.name, thumb = "img:$url") {
                        Meta.setImage(act, ref, poster, url)
                        act.pop()
                        done()
                    })
                }
            }
            if (out.size == 1) out.add(Entry("No pictures found for \"$q\"", "Go back and search with another name") {})
            out
        })
    }
}

/** Search again and let abang pick the right title (applies to the whole show / every copy of the movie). */
fun libFixMatch(act: MainActivity, type: String, query: String, prov: String = Providers.defaultId, fileKey: String? = null, done: () -> Unit) {
    act.promptText(if (type == "series") "TV show name" else "Movie name", query) { q ->
        act.overlay.showMessage("Searching", "Looking up \"$q\"…", null)
        Thread {
            val hits = LibScan.search(type, q, prov)
            act.ui.post {
                act.overlay.dismiss()
                val others = if (fileKey != null) Providers.all().filter { it.id != prov && it.types.contains(type) && (!it.needsKey || it.key.isNotEmpty()) } else emptyList()
                val labels = hits.map { h -> h.name + (if (h.year.isNotEmpty()) " (${h.year})" else "") } +
                    "Search again with another name…" + (if (fileKey != null) listOf("Search with another provider… (now: ${Providers.byId(prov)?.name ?: prov})") else emptyList()) +
                    "None of these — show the file name"
                act.overlay.showChoice(if (hits.isEmpty()) "Nothing found for \"$q\"" + ((Providers.byId(prov) as? Providers.Tmdb)?.lastError?.takeIf { it.isNotEmpty() }?.let { " – $it" } ?: "") else "Which one is it?", labels, 0) { i ->
                    if (i == hits.size) {
                        libFixMatch(act, type, q, prov, fileKey, done)
                        return@showChoice
                    }
                    if (fileKey != null && i == hits.size + 1) {
                        if (others.isEmpty()) {
                            act.overlay.showMessage("Providers", "No other provider is ready for this. Download more in Set content → Information providers (some need an API key).", "OK", true)
                            return@showChoice
                        }
                        act.overlay.showChoice("Search with which provider?", others.map { it.name }, 0) { k ->
                            libFixMatch(act, type, q, others[k].id, fileKey, done)
                        }
                        return@showChoice
                    }
                    val id = hits.getOrNull(i)?.id ?: ""
                    act.overlay.showMessage("Library", "Saving…", null)
                    Thread {
                        if (fileKey != null) LibScan.setFile(act, fileKey, type, id) else LibScan.setFix(act, type, query, id)
                        act.ui.post {
                            act.overlay.dismiss()
                            done()
                        }
                    }.start()
                }
            }
        }.start()
    }
}

open class LibFolderScreen(act: MainActivity, protected val tv: Boolean, title: String, protected val path: String) :
    ListScreen(act, title, { emptyList() }) {
    @Volatile private var scanning = false

    init {
        provider = { if (tv) showEntries() else movieEntries() }
        enableDetail()
        saveHere = SItem(title, "dir", path)
    }

    override fun onShow() {
        super.onShow()
        scan(false)
    }

    fun scan(force: Boolean) {
        if (scanning) return
        scanning = true
        Thread {
            val n = try {
                LibScan.scan(act, path, tv, force) { i, total ->
                    act.ui.post { subTv.text = "Looking up titles online… $i / $total" }
                }
            } catch (e: Throwable) {
                0
            }
            act.ui.post {
                scanning = false
                subTv.text = ""
                if (n > 0 || force) reload()
            }
        }.start()
    }

    protected fun folderMenu(l: ArrayList<Pair<String, () -> Unit>>) {
        l.add("Set content (information provider)" to { act.push(SetContentScreen(act, path, File(path).name)) })
        l.add("Update library (look up everything again)" to { scan(true) })
    }

    // ---------------------------------------------------------------- movies

    private fun movieEntries(): List<Entry> {
        LibScan.load(act)
        val vids = MediaDirs.videos(path)
        class Row(val v: VideoItem, val m: JSONObject?, val q: String, val name: String)
        val rows = vids.map { v ->
            val mt = LibScan.match(v.path)
            val m = if (mt != null && mt.id.isNotEmpty()) LibScan.cachedMeta(act, "movie", mt.id) else null
            val nm = m?.let { it.optString("name") + (it.optString("releaseInfo").take(4).takeIf { y -> y.isNotEmpty() }?.let { y -> " ($y)" } ?: "") }
                ?: v.name.substringBeforeLast('.')
            Row(v, m, mt?.query ?: Meta.clean(v.name.substringBeforeLast('.')).first, nm)
        }.sortedBy { it.name.lowercase() }
        val paths = rows.map { it.v.path }
        if (rows.isEmpty()) return listOf(Entry("No videos in this folder", path) {})
        return rows.mapIndexed { i, r ->
            val (right, prog) = resume(r.v.path)
            val m = r.m
            Entry(
                title = r.name,
                sub = if (m != null) LibScan.infoLine(m) else "${fmtSize(r.v.size)} · not found online (Options → Fix match)",
                right = right,
                thumb = img(m?.optString("background")) ?: img(m?.optString("poster")) ?: r.v.path,
                progress = prog,
                poster = img(m?.optString("poster")),
                fanart = img(m?.optString("background")),
                plot = m?.optString("description") ?: r.v.name,
                videoPath = r.v.path,
                save = SItem(r.name, "file", r.v.path, "", r.v.path),
                pinKey = r.v.path,
                menu = {
                    val l = ArrayList<Pair<String, () -> Unit>>()
                    l.add("Play" to { act.playPaths(paths, i) })
                    l.add("Play with VLC (built-in)" to { EngineOnce.set(); act.playPaths(paths, i) })
                    if (m != null) l.add("Watch trailer" to { LibScan.openTrailer(act, m) })
                    l.add("Fix match (wrong movie?)" to { libFixMatch(act, "movie", r.q, LibScan.providerFor(act, path)) { reload() } })
                    l.add("Set content for this video only" to {
                        libFixMatch(act, "movie", r.v.name.substringBeforeLast('.').let { n -> Meta.clean(n).first }, LibScan.providerFor(act, path), r.v.path) { reload() }
                    })
                    l.addAll(pinMenu(act, r.v.path, r.q, false) { reload() })
                    l.add("File information" to {
                        act.overlay.showMessage(r.name, "File: ${r.v.path}\nSize: ${fmtSize(r.v.size)}")
                    })
                    l.add("Open with another installed app" to { openExternal(act, r.v.path, r.name) })
                    if (History.get(r.v.path) != null) l.add("Clear resume point" to { History.remove(r.v.path); reload() })
                    folderMenu(l)
                    l
                }
            ) { act.playPaths(paths, i) }
        }
    }

    // ---------------------------------------------------------------- TV shows

    private fun showEntries(): List<Entry> {
        LibScan.load(act)
        val vids = MediaDirs.videos(path)
        val matched = HashMap<String, MutableList<Pair<VideoItem, LibScan.Match>>>()
        val other = ArrayList<VideoItem>()
        val unknownShows = HashMap<String, MutableList<VideoItem>>()
        for (v in vids) {
            val mt = LibScan.match(v.path)
            when {
                mt != null && mt.id.isNotEmpty() && mt.type == "series" -> matched.getOrPut(mt.id) { ArrayList() }.add(v to mt)
                mt != null && mt.type == "series" -> unknownShows.getOrPut(mt.query) { ArrayList() }.add(v)
                else -> other.add(v)
            }
        }
        val out = ArrayList<Entry>()
        val shows = matched.map { (id, list) -> Triple(id, list, LibScan.cachedMeta(act, "series", id)) }
            .sortedBy { (it.third?.optString("name") ?: it.second.first().second.query).lowercase() }
        for ((id, list, m) in shows) {
            val name = m?.optString("name")?.ifEmpty { null } ?: list.first().second.query
            val seasons = list.map { it.second.s }.distinct().sorted()
            val query = list.first().second.query
            out.add(
                Entry(
                    title = name,
                    sub = (if (seasons.size == 1) "Season ${seasons[0]}" else "${seasons.size} seasons") + " · ${list.size} episodes" +
                        (m?.let { " · " + LibScan.infoLine(it) } ?: ""),
                    thumb = img(m?.optString("background")) ?: img(m?.optString("poster")),
                    poster = img(m?.optString("poster")),
                    fanart = img(m?.optString("background")),
                    plot = m?.optString("description") ?: "",
                    pinKey = "lib:series:$id",
                    menu = {
                        val l = ArrayList<Pair<String, () -> Unit>>()
                        l.add("Open" to { openShow(id, name, list, m) })
                        l.addAll(pinMenu(act, "lib:series:$id", query, true) { reload() })
                        if (m != null) l.add("Watch trailer" to { LibScan.openTrailer(act, m) })
                        l.add("Fix match (wrong show?)" to { libFixMatch(act, "series", query, LibScan.providerFor(act, path)) { reload() } })
                        folderMenu(l)
                        l
                    }
                ) { openShow(id, name, list, m) }
            )
        }
        for ((q, list) in unknownShows.toSortedMap()) {
            out.add(
                Entry(
                    title = q, sub = "${list.size} episodes · not found online (Options → Fix match)",
                    thumb = list.first().path,
                    pinKey = "lib:show:$q",
                    menu = {
                        val l = ArrayList<Pair<String, () -> Unit>>()
                        l.add("Open" to { act.push(videoListScreen(act, q, list.sortedBy { it.name.lowercase() }, false)) })
                        l.addAll(pinMenu(act, "lib:show:$q", q, true) { reload() })
                        l.add("Fix match" to { libFixMatch(act, "series", q, LibScan.providerFor(act, path)) { reload() } })
                        folderMenu(l)
                        l
                    }
                ) { act.push(videoListScreen(act, q, list.sortedBy { it.name.lowercase() }, false)) }
            )
        }
        if (other.isNotEmpty()) {
            out.add(Entry("Other videos", "${other.size} videos without season/episode in the name") {
                act.push(videoListScreen(act, "Other videos", other.sortedBy { it.name.lowercase() }))
            })
        }
        if (out.isEmpty()) out.add(Entry("No videos in this folder", path) {})
        return out
    }

    private fun openShow(id: String, name: String, list: List<Pair<VideoItem, LibScan.Match>>, m: JSONObject?) {
        val seasons = list.map { it.second.s }.distinct().sorted()
        if (seasons.size == 1) act.push(LibEpisodesScreen(act, name, seasons[0], list, m))
        else act.push(ListScreen(act, name) {
            seasons.map { s ->
                val eps = list.filter { it.second.s == s }
                Entry(
                    title = if (s == 0) "Specials" else "Season $s",
                    sub = "${eps.size} episodes",
                    thumb = img(m?.optString("background")),
                    poster = img(m?.optString("poster")),
                    fanart = img(m?.optString("background")),
                    plot = m?.optString("description") ?: ""
                ) { act.push(LibEpisodesScreen(act, name, s, eps, m)) }
            }
        }.enableDetail())
    }
}

class LibEpisodesScreen(
    act: MainActivity, show: String, season: Int, private val eps: List<Pair<VideoItem, LibScan.Match>>, private val m: JSONObject?
) : ListScreen(act, if (season == 0) "$show – Specials" else "$show – Season $season", { emptyList() }) {
    init {
        provider = { build() }
        enableDetail()
    }

    private fun build(): List<Entry> {
        val sorted = eps.sortedWith(compareBy({ it.second.e }, { it.first.name.lowercase() }))
        val paths = sorted.map { it.first.path }
        val df = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        return sorted.mapIndexed { i, (v, mt) ->
            val ep = m?.let { LibScan.episode(it, mt.s, mt.e) }
            val epTitle = ep?.optString("name")?.ifEmpty { null } ?: ep?.optString("title")?.ifEmpty { null }
            val (right, prog) = resume(v.path)
            val aired = ep?.optString("released")?.take(10) ?: df.format(Date(v.modified))
            val title = "${mt.e}. " + (epTitle ?: "Episode ${mt.e}")
            Entry(
                title = title,
                sub = "S%02dE%02d · %s · %s".format(mt.s, mt.e, aired, fmtSize(v.size)),
                right = right,
                thumb = img(ep?.optString("thumbnail")) ?: v.path,
                progress = prog,
                poster = img(ep?.optString("thumbnail")) ?: img(m?.optString("poster")),
                fanart = img(m?.optString("background")),
                plot = ep?.optString("overview")?.ifEmpty { null } ?: ep?.optString("description") ?: "",
                videoPath = v.path,
                save = SItem(title, "file", v.path, "", v.path),
                menu = {
                    val l = ArrayList<Pair<String, () -> Unit>>()
                    l.add("Play" to { act.playPaths(paths, i) })
                    l.add("Play with VLC (built-in)" to { EngineOnce.set(); act.playPaths(paths, i) })
                    if (m != null) l.add("Watch trailer" to { LibScan.openTrailer(act, m) })
                    l.add("File information" to { act.overlay.showMessage(title, "File: ${v.path}\nSize: ${fmtSize(v.size)}") })
                    if (History.get(v.path) != null) l.add("Clear resume point" to { History.remove(v.path); reload() })
                    l
                }
            ) { act.playPaths(paths, i) }
        }
    }
}


/** Kodi's "Set content": what the folder contains, and which information provider looks the details up. */
class SetContentScreen(act: MainActivity, private val dir: String, private val name: String, private val defTv: Boolean = false, private val onDone: (() -> Unit)? = null) :
    ListScreen(act, "Set content – $name", { emptyList() }) {
    private var kind: String
    private var prov: String

    init {
        val cur = LibScan.dirSetting(act, dir)
        kind = cur?.first ?: if (dir.startsWith("peer:")) (if (defTv) "tv" else "movie") else run {
            val vids = MediaDirs.videos(dir).take(8)
            if (vids.isNotEmpty() && vids.all { LibScan.parseEpisode(File(it.path)) != null }) "tv" else "movie"
        }
        prov = cur?.second ?: Providers.defaultId
        provider = { build() }
    }

    private fun type() = if (kind == "tv") "series" else "movie"

    private fun kindLabel() = when (kind) {
        "tv" -> "TV shows"
        "movie" -> "Movies"
        else -> "None"
    }

    private fun build(): List<Entry> {
        val out = ArrayList<Entry>()
        out.add(Entry("This directory contains", "Movies, TV shows, or nothing (plain file list)", kindLabel()) {
            val labels = listOf("Movies", "TV shows", "None (plain file list)")
            act.overlay.showChoice("This directory contains", labels, when (kind) { "movie" -> 0; "tv" -> 1; else -> 2 }) { i ->
                kind = listOf("movie", "tv", "")[i]
                if (kind.isNotEmpty() && Providers.byId(prov)?.types?.contains(type()) != true) prov = "cinemeta"
                reload()
            }
        })
        if (kind.isNotEmpty()) {
            val p = Providers.byId(prov)
            out.add(Entry("Choose information provider", "Where titles, posters and plots come from", p?.name ?: prov) {
                val ps = Providers.forType(type())
                act.overlay.showChoice("Information provider", ps.map { it.name }, ps.indexOfFirst { it.id == prov }) { i ->
                    prov = ps[i].id
                    reload()
                }
            })
            out.add(Entry(
                "- Settings",
                if (p?.needsKey == true) (p.keyHelp.ifEmpty { "This provider needs an API key." }) else "This provider has no settings",
                if (p?.needsKey == true) (if (p.key.isEmpty()) "API key needed" else "API key set ✔") else ""
            ) {
                if (p == null) return@Entry
                if (p.needsKey) act.promptLong("${p.name} – API key", p.key.ifEmpty { "" }) { k ->
                    Providers.setKey(p.id, k)
                    reload()
                } else act.overlay.showMessage("Settings", "${p.name} has no settings.")
            })
            out.add(Entry("Get more information providers…", "Download providers, or add one from a web address") {
                act.push(ProvidersScreen(act))
            })
        }
        out.add(Entry("OK", if (kind.isEmpty()) "Back to a plain file list" else "Save and look up everything in this folder") { apply() })
        out.add(Entry("Cancel") { act.pop() })
        return out
    }

    private fun apply() {
        val p = Providers.byId(prov)
        if (kind.isNotEmpty() && p != null && p.needsKey && p.key.isEmpty()) {
            act.overlay.showMessage("API key needed", "${p.name} needs your own API key.\n${p.keyHelp}\n\nOpen \"- Settings\" and type it in.")
            return
        }
        act.overlay.showMessage("Set content", "Saving…", null)
        Thread {
            LibScan.setDir(act, dir, kind, prov)
            act.ui.post {
                act.overlay.dismiss()
                act.pop() // this dialog
                if (onDone != null) {
                    onDone.invoke()
                    return@post
                }
                act.pop() // the list it was opened from
                if (kind.isEmpty()) {
                    act.push(ListScreen(act, name) { videoEntries(act, MediaDirs.videos(dir)) }.enableDetail().also { it.saveHere = SItem(name, "dir", dir) })
                } else act.push(LibFolderScreen(act, kind == "tv", name, dir))
            }
        }.start()
    }
}

/** Installed information providers, and the ones that can be downloaded. */
class ProvidersScreen(act: MainActivity) : ListScreen(act, "Information providers", { emptyList() }) {
    @Volatile private var remote: List<Providers.Remote>? = null
    @Volatile private var failed = false

    init {
        provider = { build() }
        Thread {
            val r = Providers.available()
            remote = r
            failed = r == null
            act.ui.post { reload() }
        }.start()
    }

    private fun work(title: String, job: () -> String?) {
        act.overlay.showMessage(title, "Please wait…", null)
        Thread {
            val err = job()
            act.ui.post {
                act.overlay.dismiss()
                if (err != null) act.overlay.showMessage(title, err)
                reload()
            }
        }.start()
    }

    private fun build(): List<Entry> {
        val out = ArrayList<Entry>()
        for (p in Providers.all()) {
            out.add(Entry(p.name, (if (p.builtin) "Built in" else "Downloaded") + " · " + p.types.joinToString(" + ") { if (it == "series") "TV shows" else "Movies" },
                if (Providers.defaultId == p.id) "default ✔" else "") {
                val items = ArrayList<String>()
                items.add("Use as the default provider")
                if (p.needsKey) items.add("API key (${if (p.key.isEmpty()) "not set" else "set"})")
                if (!p.builtin) items.add("Remove")
                items.add("Cancel")
                act.overlay.showChoice(p.name, items, 0) { i ->
                    when (items[i]) {
                        "Use as the default provider" -> {
                            Providers.defaultId = p.id
                            reload()
                        }
                        "Remove" -> {
                            Providers.remove(act, p.id)
                            reload()
                        }
                        else -> if (items[i].startsWith("API key")) act.promptLong("${p.name} – API key", p.key) { k ->
                            Providers.setKey(p.id, k)
                            reload()
                        }
                    }
                }
            })
        }
        val r = remote
        if (r == null && !failed) out.add(Entry("Looking for providers to download…") {})
        if (failed) out.add(Entry("Could not reach the provider list", "Check the internet, then come back") {})
        r?.forEach { x ->
            val have = Providers.installed(x.id)
            out.add(Entry("⬇ ${x.name}", x.desc, if (have) "installed ✔" else "download") {
                work("Downloading ${x.name}") { Providers.installFrom(act, Providers.BASE + x.file) }
            })
        }
        out.add(Entry("Add from a web address…", "A provider .json file (advanced)") {
            act.promptText("Provider .json address", "https://") { u -> work("Downloading") { Providers.installFrom(act, u) } }
        })
        return out
    }
}
