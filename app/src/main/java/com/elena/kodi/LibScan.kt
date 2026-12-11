package com.elena.kodi

import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Kodi-style "scan to library" for the Movies / TV shows folders: every video file is matched to a
 * movie or a TV episode on Cinemeta (IMDb data, no key needed). The screens then show real titles,
 * posters, fan art, plot, trailers, and TV shows sorted by season and episode.
 * Files on the phone are never renamed: only the names shown in the app change.
 */
object LibScan {
    private const val CM = "https://v3-cinemeta.strem.io"

    /** One matched file. type = "movie" or "series"; s/e only for series. id = "" when nothing was found. */
    class Match(val id: String, val type: String, val s: Int, val e: Int, val query: String, val mod: Long)

    private val files = HashMap<String, Match>()
    /** "type|normalized title" -> id the user picked with Fix match ("-" = leave unmatched) */
    private val fixes = HashMap<String, String>()
    private val metas = HashMap<String, JSONObject>()
    private var loaded = false

    private fun store(ctx: android.content.Context) = File(ctx.filesDir, "library.json")
    private fun metaDir(ctx: android.content.Context) = File(ctx.filesDir, "cmeta").also { it.mkdirs() }

    @Synchronized fun load(ctx: android.content.Context) {
        if (loaded) return
        loaded = true
        try {
            val j = JSONObject(store(ctx).readText())
            val f = j.optJSONObject("files") ?: JSONObject()
            for (k in f.keys()) {
                val o = f.getJSONObject(k)
                files[k] = Match(o.optString("id"), o.optString("type"), o.optInt("s"), o.optInt("e"), o.optString("q"), o.optLong("mod"))
            }
            val x = j.optJSONObject("fix") ?: JSONObject()
            for (k in x.keys()) fixes[k] = x.getString(k)
        } catch (e: Exception) {
        }
    }

    @Synchronized private fun save(ctx: android.content.Context) {
        try {
            val f = JSONObject()
            for ((k, m) in files) f.put(k, JSONObject().put("id", m.id).put("type", m.type).put("s", m.s).put("e", m.e).put("q", m.query).put("mod", m.mod))
            val x = JSONObject()
            for ((k, v) in fixes) x.put(k, v)
            store(ctx).writeText(JSONObject().put("files", f).put("fix", x).toString())
        } catch (e: Exception) {
        }
    }

    @Synchronized fun match(path: String): Match? = files[path]

    // ------------------------------------------------------------ names

    private val EP = Regex("(?i)(?:^|[ ._\\-\\[(])s(\\d{1,2})[ ._\\-]?e(\\d{1,3})|(?:^|[ ._\\-\\[(])(\\d{1,2})x(\\d{2,3})(?:[ ._\\-\\])]|$)")

    /** "Show.Name.S01E03.1080p…" -> ("Show Name", 1, 3). Show name falls back to the folder name. */
    fun parseEpisode(f: File): Triple<String, Int, Int>? {
        val n = f.nameWithoutExtension
        val m = EP.find(n) ?: return null
        val s = (m.groupValues[1].ifEmpty { m.groupValues[3] }).toIntOrNull() ?: return null
        val e = (m.groupValues[2].ifEmpty { m.groupValues[4] }).toIntOrNull() ?: return null
        var show = Meta.clean(n.substring(0, m.range.first)).first.trim()
        if (show.length < 2 || show == n) {
            // "S01E03.mkv" inside "Show Name/Season 1/": use the folder names
            var d = f.parentFile
            while (d != null && Regex("(?i)^(season|s)\\s*\\d+$").matches(d.name.trim())) d = d.parentFile
            show = d?.let { Meta.clean(it.name.replace(Regex("(?i)[ ._-]s\\d{1,2}([ ._-].*)?$"), "")).first } ?: ""
        }
        return if (show.isEmpty()) null else Triple(show, s, e)
    }

    fun norm(s: String) = s.lowercase().replace("&", "and").replace(Regex("[^a-z0-9]+"), " ").trim()

    // ------------------------------------------------------------ online

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    class Hit(val id: String, val name: String, val year: String, val poster: String)

    fun search(type: String, q: String): List<Hit> {
        val t = Net.get("$CM/catalog/$type/top/search=${enc(q)}.json", 20000) ?: return emptyList()
        val a = try {
            JSONObject(t).optJSONArray("metas") ?: JSONArray()
        } catch (e: Exception) {
            JSONArray()
        }
        val out = ArrayList<Hit>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val id = o.optString("imdb_id", o.optString("id"))
            if (id.isEmpty()) continue
            out.add(Hit(id, o.optString("name"), o.optString("releaseInfo", o.optString("year")).take(4), o.optString("poster")))
        }
        return out
    }

    private fun best(hits: List<Hit>, q: String, year: String): Hit? {
        if (hits.isEmpty()) return null
        val qn = norm(q)
        val qw = qn.split(' ').filter { it.isNotEmpty() }.toSet()
        var top: Hit? = null
        var topScore = -1.0
        for ((i, h) in hits.withIndex()) {
            val hn = norm(h.name)
            val hw = hn.split(' ').filter { it.isNotEmpty() }.toSet()
            var sc = if (hn == qn) 100.0 else 70.0 * qw.intersect(hw).size / (qw.union(hw).size.coerceAtLeast(1))
            if (year.isNotEmpty() && h.year == year) sc += 25
            sc -= i * 0.5 // keep the site's order as a tie-break
            if (sc > topScore) {
                topScore = sc
                top = h
            }
        }
        return if (topScore >= 30) top else null
    }

    /** Full details (episodes, trailers…), cached on disk for a week. */
    fun meta(ctx: android.content.Context, type: String, id: String, fresh: Boolean = false): JSONObject? {
        val key = "${type}_$id"
        synchronized(this) { if (!fresh) metas[key]?.let { return it } }
        val f = File(metaDir(ctx), "$key.json")
        if (!fresh && f.isFile && System.currentTimeMillis() - f.lastModified() < 7L * 24 * 3600 * 1000) {
            try {
                val m = JSONObject(f.readText())
                synchronized(this) { metas[key] = m }
                return m
            } catch (e: Exception) {
            }
        }
        val t = Net.get("$CM/meta/$type/$id.json", 20000)
        val m = try {
            t?.let { JSONObject(it).optJSONObject("meta") }
        } catch (e: Exception) {
            null
        }
        if (m == null) {
            // offline: an old copy is better than nothing
            return try {
                JSONObject(f.readText()).also { synchronized(this) { metas[key] = it } }
            } catch (e: Exception) {
                null
            }
        }
        f.writeText(m.toString())
        synchronized(this) { metas[key] = m }
        return m
    }

    fun cachedMeta(ctx: android.content.Context, type: String, id: String): JSONObject? {
        val key = "${type}_$id"
        synchronized(this) { metas[key]?.let { return it } }
        val f = File(metaDir(ctx), "$key.json")
        return try {
            JSONObject(f.readText()).also { synchronized(this) { metas[key] = it } }
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------------------------ scan

    /**
     * Matches every new or changed video under [dir]. [tv] = the folder is under "TV shows".
     * Returns how many files were looked up. Safe to call often: known files are skipped.
     */
    fun scan(ctx: android.content.Context, dir: String, tv: Boolean, force: Boolean, progress: (Int, Int) -> Unit): Int {
        load(ctx)
        val vids = MediaDirs.videos(dir)
        val todo = vids.filter { v ->
            val m = match(v.path)
            force || m == null || m.mod != v.modified
        }
        if (todo.isEmpty()) return 0
        // one lookup per title, not per file
        val cache = HashMap<String, String>()
        var n = 0
        for (v in todo) {
            progress(++n, todo.size)
            val f = File(v.path)
            val ep = if (tv) parseEpisode(f) else null
            val type = if (ep != null) "series" else "movie"
            val (title, year) = if (ep != null) Pair(ep.first, "") else Meta.clean(f.nameWithoutExtension)
            val fk = "$type|${norm(title)}"
            val id = synchronized(this) { fixes[fk] } ?: cache.getOrPut(fk) {
                best(search(type, title), title, year)?.id ?: ""
            }
            val realId = if (id == "-") "" else id
            if (realId.isNotEmpty()) meta(ctx, type, realId, force)
            synchronized(this) { files[v.path] = Match(realId, type, ep?.second ?: 0, ep?.third ?: 0, title, v.modified) }
        }
        save(ctx)
        return todo.size
    }

    /** Fix match: every file with the same parsed title (a whole show) gets [id]. */
    fun setFix(ctx: android.content.Context, type: String, query: String, id: String) {
        load(ctx)
        val fk = "$type|${norm(query)}"
        synchronized(this) {
            fixes[fk] = id.ifEmpty { "-" }
            for ((p, m) in files.entries.toList()) {
                if (m.type == type && norm(m.query) == norm(query)) files[p] = Match(id, m.type, m.s, m.e, m.query, m.mod)
            }
        }
        if (id.isNotEmpty()) meta(ctx, type, id, true)
        save(ctx)
    }

    fun forget(ctx: android.content.Context, dir: String) {
        load(ctx)
        val p = dir.trimEnd('/') + "/"
        synchronized(this) { files.keys.filter { it.startsWith(p) }.forEach { files.remove(it) } }
        save(ctx)
    }

    // ------------------------------------------------------------ helpers for screens

    fun trailerId(m: JSONObject): String? {
        m.optJSONArray("trailerStreams")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.optString("ytId")?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        m.optJSONArray("trailers")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.optString("source")?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return null
    }

    fun openTrailer(act: MainActivity, m: JSONObject) {
        val yt = trailerId(m)
        if (yt == null) {
            act.overlay.showMessage("Trailer", "No trailer found for ${m.optString("name")}.")
            return
        }
        try {
            act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$yt")))
        } catch (e: Exception) {
            act.overlay.showMessage("Trailer", "No app can open YouTube links.\nhttps://www.youtube.com/watch?v=$yt")
        }
    }

    fun infoLine(m: JSONObject): String = listOf(
        m.optString("releaseInfo").take(9),
        m.optString("imdbRating").takeIf { it.isNotEmpty() }?.let { "★ $it" } ?: "",
        (m.optJSONArray("genres") ?: m.optJSONArray("genre"))?.let { a -> (0 until minOf(3, a.length())).joinToString(", ") { a.optString(it) } } ?: "",
        m.optString("runtime")
    ).filter { it.isNotEmpty() }.joinToString(" · ")

    /** The episode entry in the series meta, if any. */
    fun episode(m: JSONObject, s: Int, e: Int): JSONObject? {
        val a = m.optJSONArray("videos") ?: return null
        for (i in 0 until a.length()) {
            val v = a.optJSONObject(i) ?: continue
            if (v.optInt("season", -1) == s && v.optInt("episode", v.optInt("number", -1)) == e) return v
        }
        return null
    }
}
