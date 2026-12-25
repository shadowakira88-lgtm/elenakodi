package com.elena.kodi

import android.os.Build
import java.io.File

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

object Net {
    fun get(url: String, timeout: Int = 15000): String? = try {
        val cl = Http.client.newBuilder()
            .connectTimeout(timeout.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(timeout.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()
        val req = okhttp3.Request.Builder().url(url)
            .header("User-Agent", "ElenaKodi/1.0 (Android)")
            .header("Cache-Control", "no-cache")
            .header("Accept", "application/json").build()
        cl.newCall(req).execute().use { r -> if (!r.isSuccessful) null else r.body?.string() }
    } catch (e: Exception) {
        null
    }
}

/** Client for the Stremio add-on protocol (manifest / catalog / meta / stream / subtitles over HTTP). */
object Stremio {
    private val cache = ConcurrentHashMap<String, JSONObject>()

    class Cat(
        val base: String, val addon: String, val type: String, val id: String, val name: String,
        val searchable: Boolean, val browsable: Boolean,
        val genres: List<String> = emptyList(), val genreRequired: Boolean = false
    )

    /** Forget cached manifests so catalogs/add-on changes are picked up (called when Stremio opens). */
    fun refresh() = cache.clear()

    fun norm(input: String): String {
        var u = input.trim().replace("stremio://", "https://")
        if (u.endsWith("/manifest.json")) u = u.removeSuffix("/manifest.json")
        return u.trimEnd('/')
    }

    fun bases(): List<String> = Prefs.stremio.lines().map { it.trim() }.filter { it.isNotEmpty() }

    fun save(list: List<String>) {
        Prefs.stremio = list.distinct().joinToString("\n")
    }

    fun manifest(base: String): JSONObject? {
        cache[base]?.let { return it }
        val t = Net.get("$base/manifest.json") ?: return null
        return try {
            JSONObject(t).also { cache[base] = it }
        } catch (e: Exception) {
            null
        }
    }

    fun addons(): List<Pair<String, JSONObject>> = bases().mapNotNull { b -> manifest(b)?.let { Pair(b, it) } }

    fun enc(s: String): String = Uri.encode(s)

    private fun typeOk(a: JSONArray?, type: String): Boolean {
        if (a == null || a.length() == 0) return true
        for (i in 0 until a.length()) if (a.optString(i) == type) return true
        return false
    }

    private fun prefixOk(a: JSONArray?, id: String): Boolean {
        if (a == null || a.length() == 0) return true
        for (i in 0 until a.length()) if (id.startsWith(a.optString(i))) return true
        return false
    }

    fun provides(m: JSONObject, res: String, type: String, id: String): Boolean {
        val arr = m.optJSONArray("resources") ?: return false
        for (i in 0 until arr.length()) {
            val r = arr.get(i)
            if (r is String) {
                if (r == res && typeOk(m.optJSONArray("types"), type) && prefixOk(m.optJSONArray("idPrefixes"), id)) return true
            } else if (r is JSONObject) {
                if (r.optString("name") == res &&
                    typeOk(r.optJSONArray("types") ?: m.optJSONArray("types"), type) &&
                    prefixOk(r.optJSONArray("idPrefixes") ?: m.optJSONArray("idPrefixes"), id)
                ) return true
            }
        }
        return false
    }

    fun catalogs(): List<Cat> {
        val out = ArrayList<Cat>()
        for ((base, m) in addons()) {
            val cs = m.optJSONArray("catalogs") ?: continue
            for (i in 0 until cs.length()) {
                val c = cs.getJSONObject(i)
                var searchable = false
                var searchReq = false
                var otherReq = false
                var genreReq = false
                val genres = ArrayList<String>()
                val ex = c.optJSONArray("extra")
                if (ex != null) {
                    for (j in 0 until ex.length()) {
                        val e = ex.getJSONObject(j)
                        val n = e.optString("name")
                        val req = e.optBoolean("isRequired", false)
                        if (n == "search") {
                            searchable = true
                            if (req) searchReq = true
                        } else if (n == "genre") {
                            e.optJSONArray("options")?.let { o -> for (k in 0 until o.length()) genres.add(o.optString(k)) }
                            if (req) genreReq = true
                        } else if (n != "skip" && req) {
                            otherReq = true
                        }
                    }
                }
                if (genres.isEmpty()) c.optJSONArray("genres")?.let { o -> for (k in 0 until o.length()) genres.add(o.optString(k)) }
                val sup = c.optJSONArray("extraSupported")
                if (sup != null) for (j in 0 until sup.length()) if (sup.optString(j) == "search") searchable = true
                val rq = c.optJSONArray("extraRequired")
                if (rq != null) {
                    for (j in 0 until rq.length()) {
                        val n = rq.optString(j)
                        if (n == "search") searchReq = true else if (n == "genre") genreReq = true else if (n != "skip") otherReq = true
                    }
                }
                val id = c.optString("id")
                out.add(
                    Cat(
                        base, m.optString("name", base), c.optString("type"), id,
                        c.optString("name", id), searchable, !searchReq && !otherReq && !genreReq,
                        genres.filter { it.isNotEmpty() }, genreReq
                    )
                )
            }
        }
        return out
    }

    fun catalogUrl(base: String, type: String, id: String, search: String?, skip: Int, genre: String? = null): String {
        val parts = ArrayList<String>()
        if (!genre.isNullOrEmpty()) parts.add("genre=" + enc(genre))
        if (!search.isNullOrEmpty()) parts.add("search=" + enc(search))
        if (skip > 0) parts.add("skip=$skip")
        val extra = if (parts.isEmpty()) "" else "/" + parts.joinToString("&")
        return "$base/catalog/${enc(type)}/${enc(id)}$extra.json"
    }

    fun subtitles(type: String, id: String): List<String> {
        val out = ArrayList<String>()
        for ((base, m) in addons()) {
            if (!provides(m, "subtitles", type, id)) continue
            val t = Net.get("$base/subtitles/${enc(type)}/${enc(id)}.json", 8000) ?: continue
            try {
                val a = JSONObject(t).optJSONArray("subtitles") ?: continue
                for (i in 0 until a.length()) {
                    val u = a.getJSONObject(i).optString("url", "")
                    if (u.isNotEmpty() && out.size < 6) out.add(u)
                }
            } catch (e: Exception) {
            }
        }
        return out
    }
}

// ------------------------------------------------------------------ screens

private fun metaEntries(act: MainActivity, base: String, metas: JSONArray): List<Entry> {
    val out = ArrayList<Entry>()
    for (i in 0 until metas.length()) {
        val m = metas.getJSONObject(i)
        val type = m.optString("type")
        val id = m.optString("id")
        val name = m.optString("name", id)
        val rating = m.optString("imdbRating", "")
        val bits = listOf(m.optString("releaseInfo", ""), if (rating.isNotEmpty()) "★ $rating" else "").filter { it.isNotEmpty() }
        val poster = m.optString("poster", "")
        val bg = m.optString("background", "")
        out.add(
            Entry(
                title = name,
                sub = bits.joinToString(" · "),
                thumb = if (poster.isNotEmpty()) "img:$poster" else null,
                fanart = if (bg.isNotEmpty()) "img:$bg" else null,
                plot = m.optString("description", ""),
                save = SItem(name, "stremio", "$type|$id|$base", "", if (poster.isNotEmpty()) "img:$poster" else "")
            ) {
                if (type == "movie") act.push(stremioStreams(act, type, id, name)) else act.push(stremioMeta(act, base, type, id, name))
            }
        )
    }
    return out
}

private fun typeName(t: String) = when (t) {
    "movie" -> "Movies"
    "series" -> "Series"
    "tv" -> "TV channels"
    else -> t.replaceFirstChar { it.uppercase() }
}

fun stremioHome(act: MainActivity): AsyncList = AsyncList(act, "Stremio") {
    Torrents.warm()
    Stremio.refresh() // always read the add-ons' current catalogs
    val out = ArrayList<Entry>()
    val cats = Stremio.catalogs()
    val types = cats.filter { it.searchable }.map { it.type }.distinct()
    out.add(Entry("Update", "New and updated movies and series, like Stremio's Board") { act.push(stremioUpdates(act)) })
    out.add(Entry("Search all", "Movies and series from every Stremio add-on") {
        act.promptText("Search Stremio", "") { q -> act.push(stremioSearch(act, q, null)) }
    })
    for (t in types.filter { it == "movie" || it == "series" } + types.filter { it != "movie" && it != "series" }) {
        out.add(Entry("Search ${typeName(t).lowercase()}", "Only ${typeName(t).lowercase()}") {
            act.promptText("Search ${typeName(t).lowercase()}", "") { q -> act.push(stremioSearch(act, q, t)) }
        })
    }
    // category browsing: genres (and years) offered by the catalogs
    for (c in cats.filter { it.genres.isNotEmpty() }) {
        val isYear = c.genres.all { it.matches(Regex("\\d{4}")) }
        val label = if (isYear) "${typeName(c.type)} by year" else "${typeName(c.type)} by category · ${c.name}"
        out.add(Entry(label, "${c.addon} · ${c.genres.size} ${if (isYear) "years" else "categories"}") {
            act.push(stremioGenres(act, c))
        })
        if (isYear) {
            val newest = c.genres.maxOrNull()
            if (newest != null) out.add(Entry("New ${typeName(c.type).lowercase()} $newest", "${c.addon} · latest releases") {
                act.push(stremioCatalog(act, c.base, c.type, c.id, "${typeName(c.type)} $newest", null, 0, newest))
            })
        }
    }
    for (c in cats.filter { it.browsable }) {
        out.add(Entry(c.name, "${c.addon} · ${c.type}", save = SItem("${c.name} (${c.type})", "stremiocat", "${c.base}|${c.type}|${c.id}")) {
            act.push(stremioCatalog(act, c.base, c.type, c.id, c.name, null, 0))
        })
    }
    if (cats.isEmpty()) {
        out.add(Entry("No catalogs available", "Check your internet, or add a Stremio addon below") {})
    }
    out.add(Entry("Manage Stremio addons", "Add or remove Stremio addons (URL)") { act.push(stremioManager(act)) })
    out
}

/** "Update": the newest movies and series from the add-ons' catalogs (re-read every time it opens). */
fun stremioUpdates(act: MainActivity): AsyncList {
    val s = AsyncList(act, "New & updated") {
        Stremio.refresh()
        val out = ArrayList<Entry>()
        val cats = Stremio.catalogs()
        var any = false
        for (type in listOf("movie", "series")) {
            val ofType = cats.filter { it.type == type }
            // the catalog that lists by year gives the newest releases; otherwise the first catalog of the type
            val yc = ofType.firstOrNull { c -> c.genres.isNotEmpty() && c.genres.all { it.matches(Regex("\\d{4}")) } }
            val c = yc ?: ofType.firstOrNull { it.browsable } ?: continue
            val newest = yc?.genres?.maxOrNull()
            val t = Net.get(Stremio.catalogUrl(c.base, c.type, c.id, null, 0, newest), 25000) ?: continue
            val metas = try {
                JSONObject(t).optJSONArray("metas") ?: JSONArray()
            } catch (e: Exception) {
                JSONArray()
            }
            if (metas.length() == 0) continue
            any = true
            out.add(Entry("— New ${typeName(type).lowercase()}${if (newest != null) " $newest" else ""} —", "${c.addon} · updated just now") {})
            out.addAll(metaEntries(act, c.base, metas))
        }
        if (!any) out.add(Entry("Nothing new could be loaded", "Check your internet, or the Stremio add-ons (Manage Stremio addons)") {})
        out
    }
    s.enableDetail()
    return s
}

fun stremioGenres(act: MainActivity, c: Stremio.Cat): ListScreen = ListScreen(act, "${typeName(c.type)} · ${c.name}") {
    val out = ArrayList<Entry>()
    val opts = if (c.genres.all { it.matches(Regex("\\d{4}")) }) c.genres.sortedDescending() else c.genres
    if (!c.genreRequired) out.add(Entry("All", c.name) { act.push(stremioCatalog(act, c.base, c.type, c.id, c.name, null, 0)) })
    for (g in opts) out.add(Entry(g, "${typeName(c.type)} · ${c.addon}") {
        act.push(stremioCatalog(act, c.base, c.type, c.id, "$g · ${typeName(c.type)}", null, 0, g))
    })
    out
}

fun stremioCatalog(act: MainActivity, base: String, type: String, id: String, title: String, search: String?, skip: Int, genre: String? = null): AsyncList {
    val s = AsyncList(act, title) {
        val t = Net.get(Stremio.catalogUrl(base, type, id, search, skip, genre), 25000)
        if (t == null) {
            listOf(Entry("Could not load", "Check your internet connection") {})
        } else {
            val metas = JSONObject(t).optJSONArray("metas") ?: JSONArray()
            val out = ArrayList(metaEntries(act, base, metas))
            if (out.isEmpty()) {
                out.add(Entry("Nothing found", "") {})
            } else if (metas.length() >= 10) {
                out.add(Entry("More…", "Next page") {
                    act.push(stremioCatalog(act, base, type, id, title, search, skip + metas.length(), genre))
                })
            }
            out
        }
    }
    s.enableDetail()
    return s
}

fun stremioSearch(act: MainActivity, q: String, type: String? = null): AsyncList {
    val s = AsyncList(act, "Search" + (if (type != null) " ${typeName(type).lowercase()}" else "") + ": $q") {
        val out = ArrayList<Entry>()
        val seen = HashSet<String>()
        for (c in Stremio.catalogs().filter { it.searchable && (type == null || it.type == type) }) {
            val t = Net.get(Stremio.catalogUrl(c.base, c.type, c.id, q, 0), 25000) ?: continue
            try {
                val metas = JSONObject(t).optJSONArray("metas") ?: continue
                for (e in metaEntries(act, c.base, metas)) {
                    if (seen.add(c.type + "|" + e.title)) out.add(e)
                }
            } catch (e: Exception) {
            }
        }
        if (out.isEmpty()) out.add(Entry("Nothing found", "Try another search") {})
        out
    }
    s.enableDetail()
    return s
}

private fun streamItems(act: MainActivity, type: String, id: String, display: String): List<Pair<String, Entry>> {
    val adds = Stremio.addons().filter { Stremio.provides(it.second, "stream", type, id) }
    if (adds.isEmpty()) {
        return listOf(
            Pair("", Entry("No stream addons for this title", "Add a Stremio addon that provides streams (Manage Stremio addons)") {
                act.push(stremioManager(act))
            })
        )
    }
    val results = arrayOfNulls<JSONArray>(adds.size)
    val threads = adds.mapIndexed { i, a ->
        Thread {
            results[i] = try {
                JSONObject(Net.get("${a.first}/stream/${Stremio.enc(type)}/${Stremio.enc(id)}.json", 25000) ?: "{}")
                    .optJSONArray("streams")
            } catch (e: Exception) {
                null
            }
        }.also { it.start() }
    }
    threads.forEach { it.join() }
    val out = ArrayList<Pair<String, Entry>>()
    for (i in adds.indices) {
        val arr = results[i] ?: continue
        val addonName = adds[i].second.optString("name", adds[i].first)
        for (k in 0 until arr.length()) {
            val s = arr.getJSONObject(k)
            val name = s.optString("name", "").replace("\n", " ").ifEmpty { addonName }
            val desc = s.optString("title", s.optString("description", ""))
            val seeds = Regex("\\x{1F464}\\s*(\\d+)").find(desc)?.groupValues?.get(1)
            val size = Regex("\\x{1F4BE}\\s*([\\d.,]+\\s*[KMGT]?B)").find(desc)?.groupValues?.get(1)
            val isTorrent = s.has("infoHash")
            val right = when {
                seeds != null -> "$seeds seeds"
                adds.size > 1 -> addonName
                else -> ""
            }
            val firstLine = desc.lines().firstOrNull() ?: ""
            val risk = DeviceCaps.verdict(name + " " + desc)
            val subLine0 = if (isTorrent && size != null) "$firstLine  ·  $size" else firstLine
            val subLine = if (risk != null) "[$risk] $subLine0" else subLine0
            val ent = Entry(
                        title = if (size != null) "$name  ·  $size" else name,
                        sub = subLine,
                        right = right,
                        plot = (if (risk != null) "$risk\n" else "") +
                            desc.replace("\uD83D\uDC64", "Seeders:").replace("\uD83D\uDCBE", "Size:").replace("\u2699\uFE0F", "Source:"),
                        menu = {
                            val l = ArrayList<Pair<String, () -> Unit>>()
                            l.add("Play" to { playStream(act, s, type, id, display) })
                            l.add("Play with VLC (built-in)" to { EngineOnce.set(); playStream(act, s, type, id, display) })
                            val u = s.optString("url", "")
                            if (isTorrent || u.startsWith("http")) l.add("Download" to { downloadStream(act, s, display, firstLine, type, id) })
                            l.add("Download subtitles only" to { downloadSubsOnly(act, s, firstLine, type, id) })
                            l
                        }
            ) { playStream(act, s, type, id, display) }
            StreamSrc[ent] = Pair(s, firstLine)
            out.add(Pair(resKey(name + " " + desc) + (if (risk != null) "|risky" else ""), ent))
        }
    }
    if (out.isEmpty()) out.add(Pair("", Entry("No streams found", "The installed addons returned nothing for this title") {}))
    return out
}

/** The stream (addon JSON) and first line behind each row of the torrent list, for the "subtitles only (multiple)" option. */
private val StreamSrc: MutableMap<Entry, Pair<JSONObject, String>> = java.util.Collections.synchronizedMap(java.util.IdentityHashMap())

/** Subtitle files only, from several torrents of the list at once (best seeded first). */
private fun downloadSubsMany(act: MainActivity, rows: List<Entry>, type: String, id: String) {
    class T(val s: JSONObject, val line: String, val seeds: Int)
    val ts = rows.mapNotNull { e ->
        val src = StreamSrc[e] ?: return@mapNotNull null
        if (!src.first.has("infoHash")) null
        else T(src.first, src.second, Regex("(\\d+)").find(e.right)?.groupValues?.get(1)?.toIntOrNull() ?: 0)
    }.sortedByDescending { it.seeds }
    if (ts.isEmpty()) {
        act.overlay.showMessage("Subtitles", "There is no torrent in this list.")
        return
    }
    val counts = listOf(5, 10, 20).filter { it < ts.size } + minOf(ts.size, 60)
    val labels = counts.mapIndexed { i, n -> if (i == counts.size - 1) "All shown (${n}${if (ts.size > 60) ", the 60 best seeded" else ""})" else "The $n best seeded" }
    act.overlay.showChoice("Subtitle files only, from how many torrents?", labels, counts.size - 1) { i ->
        val pick = ts.take(counts[i])
        val meta = if (id.isNotEmpty()) "$type|$id" else ""
        for (t in pick) {
            val fileName = t.s.optJSONObject("behaviorHints")?.optString("filename", "")?.ifEmpty { null } ?: t.line
            val base = fileName.substringBeforeLast('.').ifEmpty { id }.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            val idx = if (t.s.has("fileIdx")) t.s.optInt("fileIdx", -1) else -1
            Downloads.addSubsOnlyTorrent(act, t.s.optString("infoHash"), idx, torrentTrackers(t.s), base, meta)
        }
        act.overlay.showMessage("Subtitles", "Started ${pick.size} subtitle downloads (small files).\nThey are saved in the download folder, named after each video.\n\nSee progress in Add-ons → Downloads.")
    }
}

private fun streamEntries(act: MainActivity, type: String, id: String, display: String): List<Entry> =
    streamItems(act, type, id, display).map { it.second }

fun resKey(t: String): String {
    val s = t.lowercase()
    return when {
        s.contains("2160") || Regex("\\b4k\\b").containsMatchIn(s) || s.contains("uhd") -> "4K"
        s.contains("1080") -> "1080p"
        s.contains("720") -> "720p"
        s.contains("480") || s.contains("360") || Regex("\\bsd\\b").containsMatchIn(s) -> "480p / SD"
        else -> "Other"
    }
}

class StreamScreen(act: MainActivity, private val type: String, private val id: String, private val display: String) :
    ListScreen(act, display, { emptyList() }) {
    private var items: List<Pair<String, Entry>> = emptyList()
    private var loading = true
    private var started = false
    private var sel = 0
    private var keys = listOf("All")

    init {
        enableDetail()
        hidePoster()
        provider = { visible() }
    }

    private var showAll = false

    private fun isRisky(it: Pair<String, Entry>) = it.first.endsWith("|risky")
    private fun usable(): List<Pair<String, Entry>> =
        if (showAll || !Prefs.onlyPlayable) items else items.filter { !isRisky(it) }

    private fun matches(k: String, it: Pair<String, Entry>): Boolean = when {
        k == "All" -> true
        k.startsWith("lang:") -> k.removePrefix("lang:") in streamLangs(it.second)
        else -> it.first.substringBefore('|') == k
    }

    private fun visible(): List<Entry> {
        if (loading) return listOf(Entry("Loading…", "Searching streams, please wait") {})
        val k = keys.getOrElse(sel) { "All" }
        val f = usable().filter { matches(k, it) }
        val sorted = f.sortedBy { if (isRisky(it)) 1 else 0 }.map { it.second }.toMutableList()
        val hidden = items.count { isRisky(it) }
        if (sorted.isEmpty()) sorted.add(Entry("Nothing here", "Pick another resolution on the left") {})
        else if (f.any { it.second.let { e -> StreamSrc[e]?.first?.has("infoHash") == true } }) {
            val rowsNow = f.map { it.second }
            sorted.add(0, Entry("\u2B07 Download subtitles only (multiple)…", "Get the subtitle files of all, or the best seeded, torrents in this list") {
                downloadSubsMany(act, rowsNow, type, id)
            })
        }
        if (Prefs.onlyPlayable && hidden > 0) {
            sorted.add(
                Entry(
                    if (showAll) "Hide $hidden streams this phone can't play" else "$hidden streams hidden (not supported by this phone)",
                    if (showAll) "Show only formats your chipset can decode" else "Press to show them anyway"
                ) {
                    showAll = !showAll
                    rebuild(false)
                }
            )
        }
        return sorted
    }

    private fun rebuild(focus: Boolean) {
        val order = listOf("4K", "1080p", "720p", "480p / SD", "Other")
        val pool = usable()
        val present = order.filter { r -> pool.any { it.first.substringBefore('|') == r } }
        if (sel >= present.size + 1) sel = 0
        // audio languages found in the stream names (flags / "Multi audio" / "Hindi"…)
        val langCount = LinkedHashMap<String, Int>()
        for (it in pool) for (l in streamLangs(it.second)) langCount[l] = (langCount[l] ?: 0) + 1
        val langs = langCount.keys.sortedWith(compareBy({ if (it == "Multi / Dual audio") 0 else 1 }, { -(langCount[it] ?: 0) }))
        keys = listOf("All") + present + langs.map { "lang:$it" }
        if (sel >= keys.size) sel = 0
        val labels = keys.map { k ->
            val n = pool.count { matches(k, it) }
            if (k.startsWith("lang:")) "\uD83D\uDD0A ${k.removePrefix("lang:")}  ($n)" else "$k  ($n)"
        }
        setFilters(labels, sel) { i ->
            sel = i
            rebuild(true)
        }
        reload()
        if (focus) focusFilter(sel)
    }

    override fun onShow() {
        super.onShow()
        if (started) return
        started = true
        Thread {
            val r = try {
                streamItems(act, type, id, display)
            } catch (e: Exception) {
                listOf(Pair("", Entry("Error", e.message ?: e.toString()) {}))
            }
            act.ui.post {
                items = r
                loading = false
                // default: the best resolution this phone handles (1080p), else everything
                val pool = if (Prefs.onlyPlayable) r.filter { !it.first.endsWith("|risky") } else r
                val ks = listOf("All") + listOf("4K", "1080p", "720p", "480p / SD", "Other").filter { x -> pool.any { it.first.substringBefore('|') == x } }
                sel = ks.indexOf("1080p").takeIf { it >= 0 } ?: 0
                rebuild(false)
            }
        }.start()
    }
}

private val FLAG_LANG = mapOf(
    "GB" to "English", "US" to "English", "IT" to "Italian", "ES" to "Spanish", "MX" to "Spanish (Latino)",
    "FR" to "French", "DE" to "German", "PT" to "Portuguese", "BR" to "Portuguese (Brazil)", "RU" to "Russian",
    "IN" to "Hindi", "JP" to "Japanese", "KR" to "Korean", "CN" to "Chinese", "TW" to "Chinese", "TR" to "Turkish",
    "PL" to "Polish", "NL" to "Dutch", "ID" to "Indonesian", "MY" to "Malay", "TH" to "Thai", "VN" to "Vietnamese",
    "UA" to "Ukrainian", "CZ" to "Czech", "HU" to "Hungarian", "GR" to "Greek", "SE" to "Swedish", "DK" to "Danish",
    "NO" to "Norwegian", "FI" to "Finnish", "RO" to "Romanian", "IL" to "Hebrew", "SA" to "Arabic", "AE" to "Arabic", "IR" to "Persian"
)

private val WORD_LANG = listOf(
    Regex("(?i)\\b(multi[ .-]?audio|dual[ .-]?audio|multi)\\b") to "Multi / Dual audio",
    Regex("(?i)\\bhindi\\b") to "Hindi", Regex("(?i)\\btamil\\b") to "Tamil", Regex("(?i)\\btelugu\\b") to "Telugu",
    Regex("(?i)\\b(ita|italian)\\b") to "Italian", Regex("(?i)\\b(latino|castellano|spanish|esp)\\b") to "Spanish",
    Regex("(?i)\\b(french|vff|vf|truefrench)\\b") to "French", Regex("(?i)\\b(german|deutsch)\\b") to "German",
    Regex("(?i)\\b(rus|russian)\\b") to "Russian", Regex("(?i)\\b(korean|kor)\\b") to "Korean",
    Regex("(?i)\\b(japanese|jpn)\\b") to "Japanese", Regex("(?i)\\b(dublado|portuguese)\\b") to "Portuguese",
    Regex("(?i)\\b(malay|melayu)\\b") to "Malay", Regex("(?i)\\b(indonesian|indo)\\b") to "Indonesian"
)

/** Audio languages a stream advertises (Torrentio uses country flags; others use words). */
fun streamLangs(e: Entry): Set<String> {
    val txt = e.title + " " + (e.sub ?: "") + " " + (e.plot ?: "")
    val out = LinkedHashSet<String>()
    val cps = txt.codePoints().toArray()
    var i = 0
    while (i < cps.size - 1) {
        val a = cps[i]
        val b = cps[i + 1]
        if (a in 0x1F1E6..0x1F1FF && b in 0x1F1E6..0x1F1FF) {
            val cc = "" + ('A' + (a - 0x1F1E6)) + ('A' + (b - 0x1F1E6))
            FLAG_LANG[cc]?.let { out.add(it) }
            i += 2
        } else i++
    }
    for ((r, l) in WORD_LANG) if (r.containsMatchIn(txt)) out.add(l)
    if (out.count { it != "Multi / Dual audio" } >= 2) out.add("Multi / Dual audio")
    return out
}

/** Subtitles without the video: from inside the torrent, or the OpenSubtitles list Stremio shows. */
private fun downloadSubsOnly(act: MainActivity, s: JSONObject, firstLine: String, type: String, id: String) {
    val fileName = s.optJSONObject("behaviorHints")?.optString("filename", "")?.ifEmpty { null } ?: firstLine
    val base = fileName.substringBeforeLast('.').ifEmpty { id }.replace(Regex("[\\\\/:*?\"<>|]"), "_")
    val labels = ArrayList<String>()
    val acts = ArrayList<() -> Unit>()
    if (s.has("infoHash")) {
        labels.add("Subtitle files inside this torrent")
        acts.add {
            val trackers = torrentTrackers(s)
            val idx = if (s.has("fileIdx")) s.optInt("fileIdx", -1) else -1
            val meta = if (id.isNotEmpty()) "$type|$id" else ""
            withTorrentFiles(act, s, base) { files ->
                if (files == null) {
                    act.overlay.showMessage("Subtitles", Downloads.addSubsOnlyTorrent(act, s.optString("infoHash"), idx, trackers, base, meta))
                    return@withTorrentFiles
                }
                val cand = Torrents.subCandidates(files, Torrents.pickVideo(files, idx))
                if (cand.isEmpty()) {
                    act.overlay.showMessage("Subtitles", "This torrent has no separate subtitle files (they may be inside the video).")
                    return@withTorrentFiles
                }
                act.push(
                    SubPickScreen(
                        act, "Choose subtitles to download", cand.map { SubPickScreen.Item(it.first, it.second, it.third) },
                        cand.filter { SubPickScreen.likely(it.second) }.map { it.first }.toSet(), "Download the chosen subtitles"
                    ) { picks ->
                        act.overlay.showMessage("Subtitles", Downloads.addSubsOnlyTorrent(act, s.optString("infoHash"), idx, trackers, base, meta, picks))
                    }
                )
            }
        }
    }
    if (id.isNotEmpty()) {
        labels.add("OpenSubtitles (same list as Stremio)")
        acts.add {
            var subs: List<SubSearch.Sub> = emptyList()
            val parts = id.split(':')
            act.runBusy("Getting subtitle list…", {
                subs = SubSearch.subtitles(SubSearch.Title(parts[0], type, base, ""), parts.getOrNull(1)?.toIntOrNull() ?: 0, parts.getOrNull(2)?.toIntOrNull() ?: 0)
            }) {
                if (subs.isEmpty()) {
                    act.overlay.showMessage("Subtitles", "No subtitles found for this title.")
                    return@runBusy
                }
                val byLang = subs.groupBy { it.lang }
                val langs = byLang.keys.sortedWith(compareBy({ val i = SubBind.preferredLangs().indexOf(it); if (i < 0) 99 else i }, { SubSearch.langName(it) }))
                act.overlay.showChoice("Language", langs.map { "${SubSearch.langName(it)}  (${byLang.getValue(it).size})" }, 0) { li ->
                    val l = langs[li]
                    val files = byLang.getValue(l).take(5)
                    var saved = 0
                    val dir = Downloads.folder(act)
                    act.runBusy("Downloading ${SubSearch.langName(l)} subtitles…", {
                        files.forEachIndexed { i, f ->
                            try {
                                val b = SubSearch.download(f.url)
                                if (b.size > 50) {
                                    File(dir, "$base.$l${if (i > 0) ".${i + 1}" else ""}.srt").writeBytes(b)
                                    saved++
                                }
                            } catch (e: Exception) {
                            }
                        }
                    }) {
                        act.overlay.showMessage(
                            "Subtitles",
                            if (saved == 0) "Download failed." else "Saved $saved ${SubSearch.langName(l)} subtitle file(s) to:\n${dir.absolutePath}\n\n" +
                                "Named after the video ($base), so they show up automatically when that video is in the same folder. " +
                                "If one is out of sync, pick #2, #3… in the player."
                        )
                    }
                }
            }
        }
    }
    if (labels.isEmpty()) {
        act.overlay.showMessage("Subtitles", "No subtitle source for this stream.")
        return
    }
    act.overlay.showChoice("Download subtitles only", labels, 0) { i -> acts[i]() }
}

private fun torrentTrackers(s: JSONObject): List<String> {
    val trackers = ArrayList<String>()
    s.optJSONArray("sources")?.let { src ->
        for (i in 0 until src.length()) {
            val v = src.optString(i)
            if (v.startsWith("tracker:")) trackers.add(v.removePrefix("tracker:"))
        }
    }
    return trackers
}

/** Reads the torrent's file list (metadata only), then calls [cb]; null = it could not be read. */
private fun withTorrentFiles(act: MainActivity, s: JSONObject, display: String, cb: (List<Triple<Int, String, Long>>?) -> Unit) {
    val status = act.overlay.showMessage("Reading torrent", "Getting the file list…", null)
    val hash = s.optString("infoHash")
    val trackers = torrentTrackers(s)
    Thread {
        val r = try {
            Torrents.listFiles(act, hash, display, trackers, { t -> act.ui.post { status(t) } }, { !act.overlay.isOpen })
        } catch (e: Exception) {
            null
        }
        act.ui.post {
            if (!act.overlay.isOpen) return@post // abang closed the box: cancelled
            act.overlay.dismiss()
            cb(r)
        }
    }.start()
}

private fun downloadStream(act: MainActivity, s: JSONObject, display: String, fileName: String, type: String = "", id: String = "") {
    val go = { picks: List<Int>? ->
        val msg = if (s.has("infoHash")) {
            val idx = if (s.has("fileIdx")) s.optInt("fileIdx", -1) else -1
            Downloads.addTorrent(
                act, fileName.ifEmpty { display }, s.optString("infoHash"), idx, torrentTrackers(s),
                meta = if (id.isNotEmpty()) "$type|$id" else "", subPick = picks
            )
        } else {
            Downloads.addUrl(act, display, s.optString("url"))
        }
        act.overlay.showMessage("Download started", msg)
    }
    val goLocal = {
        // a torrent: read its file list first so abang can choose which subtitle files to get
        val idx = if (s.has("fileIdx")) s.optInt("fileIdx", -1) else -1
        withTorrentFiles(act, s, fileName.ifEmpty { display }) { files ->
            val cand = if (files == null) emptyList() else Torrents.subCandidates(files, Torrents.pickVideo(files, idx))
            if (cand.isEmpty()) go(null)
            else act.push(
                SubPickScreen(
                    act, "Choose subtitles to download", cand.map { SubPickScreen.Item(it.first, it.second, it.third) },
                    cand.filter { SubPickScreen.likely(it.second) }.map { it.first }.toSet(), "Download with the chosen subtitles"
                ) { picks -> go(picks) }
            )
        }
    }
    var pickerBase = -1
    val goRemote = { p: Peer, dir: String ->
        val name = fileName.ifEmpty { display }
        val idx = if (s.has("fileIdx")) s.optInt("fileIdx", -1) else -1
        val magnet = Torrents.magnet(s.optString("infoHash"), name, torrentTrackers(s))
        fun send(picks: List<Int>) {
            var err: String? = null
            var jobId = ""
            act.runBusy("Asking ${p.name} to download…", {
                try {
                    jobId = Peers.remoteDlAddTorrent(p, magnet, dir, display, idx, picks)
                } catch (e: Exception) {
                    err = e.message
                }
            }) {
                if (err != null) act.overlay.showMessage(
                    "Could not start it on ${p.name}", (err ?: "") +
                        "\n\nNota: Shadow Explorer kat ${p.name} tu kena versi baru yang support download torrent dulu."
                )
                else {
                    RemoteJobs.add(p, jobId, display, dir)
                    // back to the list of streams (not the folder picker that is still open under this message)
                    if (pickerBase >= 0) while (act.depth() > pickerBase && act.depth() > 1) act.pop()
                    act.overlay.showMessage(
                        "Download started on ${p.name}",
                        "Progress is in Add-ons → Downloads here (📡) and in Shadow Explorer on ${p.name}." +
                            (if (picks.isEmpty()) "" else "\n${picks.size} subtitle files will be saved next to the video.")
                    )
                }
            }
        }
        // read the torrent's file list so abang can choose subtitle files, like a download in this device
        withTorrentFiles(act, s, name) { files ->
            val cand = if (files == null) emptyList() else Torrents.subCandidates(files, Torrents.pickVideo(files, idx))
            if (cand.isEmpty()) send(emptyList())
            else act.push(
                SubPickScreen(
                    act, "Choose subtitles to download", cand.map { SubPickScreen.Item(it.first, it.second, it.third) },
                    cand.filter { SubPickScreen.likely(it.second) }.map { it.first }.toSet(), "Send with the chosen subtitles"
                ) { picks -> send(picks) }
            )
        }
    }
    if (Build.VERSION.SDK_INT >= 33 &&
        act.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
    ) {
        act.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4720)
    }
    if (!s.has("infoHash")) {
        go(null)
        return
    }
    val peers = Peers.all(act)
    if (peers.isEmpty()) {
        goLocal()
        return
    }
    val labels = listOf("Download in this device") + peers.map { "Download at ${it.name}" }
    act.overlay.showChoice("Download where?", labels, 0) { i ->
        if (i == 0) goLocal()
        else {
            val p = peers[i - 1]
            pickerBase = act.depth()
            act.push(PeerDirs.picker(act, p, null, "Folder on ${p.name}") { picked ->
                val path = picked.removePrefix("peer:").split('|').getOrElse(1) { "" }
                goRemote(p, path)
            })
        }
    }
}

internal fun playTorrent(act: MainActivity, s: JSONObject, type: String, id: String, display: String) {
    val hash = s.optString("infoHash")
    val fileIdx = if (s.has("fileIdx")) s.optInt("fileIdx", -1) else -1
    val trackers = ArrayList<String>()
    val src = s.optJSONArray("sources")
    if (src != null) {
        for (i in 0 until src.length()) {
            val v = src.optString(i)
            if (v.startsWith("tracker:")) trackers.add(v.removePrefix("tracker:"))
        }
    }
    val status = act.overlay.showMessage("Torrent: $display", "Starting…", null)
    Thread {
        var url: String? = null
        var err: String? = null
        val subs = ArrayList<String>()
        try {
            url = Torrents.prepare(
                act, hash, display, fileIdx, trackers,
                { t -> act.ui.post { status(t) } },
                { !act.overlay.isOpen }
            )
            val inl = s.optJSONArray("subtitles")
            if (inl != null) {
                for (i in 0 until inl.length()) {
                    val u = inl.optJSONObject(i)?.optString("url", "") ?: ""
                    if (u.isNotEmpty()) subs.add(u)
                }
            }
            if (id.isNotEmpty()) subs.addAll(Stremio.subtitles(type, id))
        } catch (e: Exception) {
            err = e.message ?: e.toString()
        } catch (e: Throwable) {
            err = "Torrent engine error: $e"
        }
        act.ui.post {
            if (err != null) {
                if (act.overlay.isOpen) act.overlay.dismiss()
                if (err != "Cancelled") act.overlay.showMessage("Torrent", err, "OK", true)
            } else {
                act.overlay.dismiss()
                act.startPlayer(url!!, display, subs, "")
            }
        }
    }.start()
}

private fun playStream(act: MainActivity, s: JSONObject, type: String, id: String, display: String) {
    AddonHistory.add(SItem(display, "stremio", "$type|$id|", "", ""))
    val url = s.optString("url", "")
    if (url.isEmpty()) {
        val yt = s.optString("ytId", "")
        val ext = s.optString("externalUrl", "")
        when {
            s.has("infoHash") -> playTorrent(act, s, type, id, display)
            yt.isNotEmpty() -> act.overlay.showMessage("YouTube stream", "YouTube streams are not supported yet.\nhttps://www.youtube.com/watch?v=$yt")
            ext.isNotEmpty() -> act.overlay.showMessage("External link", ext)
            else -> act.overlay.showMessage("Stream", "This stream has no playable link.")
        }
        return
    }
    val hdr = StringBuilder()
    val ph = s.optJSONObject("behaviorHints")?.optJSONObject("proxyHeaders")?.optJSONObject("request")
    if (ph != null) {
        for (k in ph.keys()) {
            if (hdr.isNotEmpty()) hdr.append('&')
            hdr.append(URLEncoder.encode(k, "UTF-8")).append('=').append(URLEncoder.encode(ph.optString(k), "UTF-8"))
        }
    }
    val subs = ArrayList<String>()
    val inl = s.optJSONArray("subtitles")
    if (inl != null) {
        for (i in 0 until inl.length()) {
            val u = inl.optJSONObject(i)?.optString("url", "") ?: ""
            if (u.isNotEmpty()) subs.add(u)
        }
    }
    act.runBusy("Loading subtitles", { subs.addAll(Stremio.subtitles(type, id)) }) {
        act.startPlayer(url, display, subs, hdr.toString())
    }
}

fun stremioStreams(act: MainActivity, type: String, id: String, display: String): ListScreen =
    StreamScreen(act, type, id, display)

fun stremioMeta(act: MainActivity, base: String, type: String, id: String, name: String): AsyncList {
    val s = AsyncList(act, name) {
        var meta: JSONObject? = null
        val candidates = listOf(base) + Stremio.addons()
            .filter { it.first != base && Stremio.provides(it.second, "meta", type, id) }.map { it.first }
        for (b in candidates) {
            val t = Net.get("$b/meta/${Stremio.enc(type)}/${Stremio.enc(id)}.json", 20000) ?: continue
            try {
                meta = JSONObject(t).optJSONObject("meta")
                if (meta != null) break
            } catch (e: Exception) {
            }
        }
        val vids = meta?.optJSONArray("videos")
        val episodes = ArrayList<JSONObject>()
        if (vids != null) {
            for (i in 0 until vids.length()) {
                val v = vids.getJSONObject(i)
                if (v.has("season") || v.has("episode")) episodes.add(v)
            }
        }
        if (episodes.isEmpty()) {
            streamEntries(act, type, id, name)
        } else {
            val bg = meta?.optString("background", "") ?: ""
            val plot = meta?.optString("description", "") ?: ""
            val bySeason = episodes.groupBy { it.optInt("season", 0) }
            bySeason.keys.sorted().map { sn ->
                val eps = bySeason.getValue(sn).sortedBy { it.optInt("episode", 0) }
                Entry(
                    title = if (sn == 0) "Specials" else "Season $sn",
                    sub = "${eps.size} episodes",
                    fanart = if (bg.isNotEmpty()) "img:$bg" else null,
                    plot = plot
                ) { act.push(stremioEpisodes(act, type, name, sn, eps)) }
            }
        }
    }
    s.enableDetail()
    s.saveHere = SItem(name, "stremio", "$type|$id|$base")
    return s
}

private fun stremioEpisodes(act: MainActivity, type: String, name: String, season: Int, eps: List<JSONObject>): ListScreen {
    val s = ListScreen(act, if (season == 0) "$name – Specials" else "$name – Season $season") {
        eps.map { v ->
            val ep = v.optInt("episode", 0)
            val t = v.optString("title", v.optString("name", "Episode $ep"))
            val thumb = v.optString("thumbnail", "")
            Entry(
                title = "$ep. $t",
                sub = v.optString("released", "").take(10),
                thumb = if (thumb.isNotEmpty()) "img:$thumb" else null,
                plot = v.optString("overview", v.optString("description", ""))
            ) { act.push(stremioStreams(act, type, v.optString("id"), "$name S${season}E$ep")) }
        }
    }
    s.enableDetail()
    return s
}

fun stremioManager(act: MainActivity): AsyncList {
    var self: AsyncList? = null
    fun add(u: String) {
        val b = Stremio.norm(u)
        var ok = false
        act.runBusy("Checking addon", { ok = Stremio.manifest(b) != null }) {
            if (!ok) {
                act.overlay.showMessage("Stremio", "Could not read manifest.json from that address.", "OK", true)
            } else {
                Stremio.save(Stremio.bases() + b)
                self?.refresh()
            }
        }
    }
    val s = AsyncList(act, "Stremio addons") {
        val out = ArrayList<Entry>()
        for (b in Stremio.bases()) {
            val m = Stremio.manifest(b)
            val nm = m?.optString("name", b) ?: b
            out.add(
                Entry(nm, if (m != null) "v${m.optString("version")} · $b" else "Cannot reach this addon · $b") {
                    act.overlay.showChoice(nm, listOf("Details", "Remove"), -1) { i ->
                        if (i == 0) {
                            act.overlay.showMessage(nm, (m?.optString("description", "") ?: "") + "\n\n" + b)
                        } else {
                            Stremio.save(Stremio.bases() - b)
                            self?.refresh()
                        }
                    }
                }
            )
        }
        out.add(Entry("+ Add Torrentio (torrent streams)", "Default setup, no account. Torrents play inside this app") {
            add("https://torrentio.strem.fun")
        })
        out.add(Entry("Clear torrent cache", "Delete downloaded torrent data") {
            var sz = 0L
            act.runBusy("Clearing…", { sz = Torrents.cacheSize(act); Torrents.clearCache(act) }) {
                act.overlay.showMessage("Torrent cache", "Cleared " + (sz / 1_000_000) + " MB")
            }
        })
        out.add(Entry("+ Add Stremio addon (URL)", "manifest.json link or stremio:// link") {
            act.promptText("Addon URL", "https://") { u -> add(u) }
        })
        out.add(Entry("Reset to default", "Only Cinemeta (movie & series catalogs)") {
            Stremio.save(listOf("https://v3-cinemeta.strem.io"))
            self?.refresh()
        })
        out
    }
    self = s
    return s
}
