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

/** Search again and let abang pick the right title (applies to the whole show / every copy of the movie). */
fun libFixMatch(act: MainActivity, type: String, query: String, done: () -> Unit) {
    act.promptText(if (type == "series") "TV show name" else "Movie name", query) { q ->
        val st = act.overlay.showMessage("Searching", "Looking up \"$q\"…", null)
        Thread {
            val hits = LibScan.search(type, q)
            act.ui.post {
                act.overlay.dismiss()
                val labels = hits.map { h -> h.name + (if (h.year.isNotEmpty()) " (${h.year})" else "") } + "None of these — show the file name"
                act.overlay.showChoice("Which one is it?", labels, 0) { i ->
                    val id = hits.getOrNull(i)?.id ?: ""
                    act.overlay.showMessage("Library", "Saving…", null)
                    Thread {
                        LibScan.setFix(act, type, query, id)
                        act.ui.post {
                            act.overlay.dismiss()
                            done()
                        }
                    }.start()
                }
            }
        }.start()
        st("Looking up \"$q\"…")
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
            } catch (e: Exception) {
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
                menu = {
                    val l = ArrayList<Pair<String, () -> Unit>>()
                    l.add("Play" to { act.playPaths(paths, i) })
                    l.add("Play with VLC (built-in)" to { EngineOnce.set(); act.playPaths(paths, i) })
                    if (m != null) l.add("Watch trailer" to { LibScan.openTrailer(act, m) })
                    l.add("Fix match (wrong movie?)" to { libFixMatch(act, "movie", r.q) { reload() } })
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
                    menu = {
                        val l = ArrayList<Pair<String, () -> Unit>>()
                        l.add("Open" to { openShow(id, name, list, m) })
                        if (m != null) l.add("Watch trailer" to { LibScan.openTrailer(act, m) })
                        l.add("Fix match (wrong show?)" to { libFixMatch(act, "series", query) { reload() } })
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
                    menu = {
                        val l = ArrayList<Pair<String, () -> Unit>>()
                        l.add("Open" to { act.push(videoListScreen(act, q, list.sortedBy { it.name.lowercase() }, false)) })
                        l.add("Fix match" to { libFixMatch(act, "series", q) { reload() } })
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
