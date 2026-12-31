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

    /** One matched file. type = "movie" or "series"; s/e only for series. id = "" when nothing was found. */
    class Match(val id: String, val type: String, val s: Int, val e: Int, val query: String, val mod: Long)

    private val files = HashMap<String, Match>()
    /** "type|normalized title" -> id the user picked with Fix match ("-" = leave unmatched) */
    private val fixes = HashMap<String, String>()
    private val metas = HashMap<String, JSONObject>()
    /** Folders the user set with "Set content": path -> (kind "movie"/"tv", provider id) */
    private val dirs = HashMap<String, Pair<String, String>>()
    /** Files whose content the user set by hand ("Set content for this video only"): scans never change them. */
    private val pins = HashSet<String>()
    private var loaded = false

    private fun store(ctx: android.content.Context) = File(ctx.filesDir, "library.json")
    private fun metaDir(ctx: android.content.Context) = Storage.dataDir(ctx, "cmeta")

    @Synchronized fun load(ctx: android.content.Context) {
        if (loaded) return
        loaded = true
        Providers.load(ctx)
        try {
            val j = JSONObject(store(ctx).readText())
            val dd = j.optJSONObject("dirs") ?: JSONObject()
            for (k in dd.keys()) {
                val o = dd.getJSONObject(k)
                dirs[k] = Pair(o.optString("kind"), o.optString("prov", "cinemeta"))
            }
            val f = j.optJSONObject("files") ?: JSONObject()
            for (k in f.keys()) {
                val o = f.getJSONObject(k)
                files[k] = Match(o.optString("id"), o.optString("type"), o.optInt("s"), o.optInt("e"), o.optString("q"), o.optLong("mod"))
            }
            val x = j.optJSONObject("fix") ?: JSONObject()
            for (k in x.keys()) fixes[k] = x.getString(k)
            j.optJSONArray("pin")?.let { a -> for (i in 0 until a.length()) pins.add(a.getString(i)) }
        } catch (e: Exception) {
        }
    }

    @Synchronized private fun save(ctx: android.content.Context) {
        try {
            val f = JSONObject()
            for ((k, m) in files) f.put(k, JSONObject().put("id", m.id).put("type", m.type).put("s", m.s).put("e", m.e).put("q", m.query).put("mod", m.mod))
            val x = JSONObject()
            for ((k, v) in fixes) x.put(k, v)
            val dd = JSONObject()
            for ((k, v) in dirs) dd.put(k, JSONObject().put("kind", v.first).put("prov", v.second))
            store(ctx).writeText(JSONObject().put("files", f).put("fix", x).put("dirs", dd).put("pin", org.json.JSONArray(pins.toList())).toString())
        } catch (e: Exception) {
        }
    }

    /** The "Set content" of this folder or the nearest folder above it, or null. */
    @Synchronized fun dirSetting(ctx: android.content.Context, path: String): Pair<String, String>? {
        load(ctx)
        var p: String? = path.trimEnd('/')
        while (!p.isNullOrEmpty()) {
            dirs[p]?.let { return it }
            p = File(p).parent
        }
        return null
    }

    /** The folder that holds the "Set content" valid for [path]: the folder itself or the nearest one above it, or null. */
    @Synchronized fun dirSettingKey(ctx: android.content.Context, path: String): String? {
        load(ctx)
        var p: String? = path.trimEnd('/')
        while (!p.isNullOrEmpty()) {
            if (dirs.containsKey(p)) return p
            p = File(p).parent
        }
        return null
    }

    fun providerFor(ctx: android.content.Context, dir: String): String = dirSetting(ctx, dir)?.second ?: Providers.defaultId

    /** kind = "movie" / "tv", or "" to go back to a plain file list. Matches below the folder are forgotten. */
    fun setDir(ctx: android.content.Context, path: String, kind: String, prov: String) {
        load(ctx)
        val p = path.trimEnd('/')
        synchronized(this) {
            if (kind.isEmpty()) dirs.remove(p) else dirs[p] = Pair(kind, prov)
        }
        forget(ctx, p)
    }

    @Synchronized fun match(path: String): Match? = files[path]

    @Synchronized fun isPinned(key: String) = key in pins

    /** "Set content for this video only": [id] = "" shows the plain file name. */
    fun setFile(ctx: android.content.Context, key: String, type: String, id: String) {
        load(ctx)
        synchronized(this) {
            val old = files[key]
            files[key] = Match(id, type, old?.s ?: 0, old?.e ?: 0, old?.query ?: "", old?.mod ?: 0L)
            pins.add(key)
        }
        if (id.isNotEmpty()) meta(ctx, type, id, false)
        save(ctx)
    }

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

    /**
     * TV shows the Kodi way: when the videos are sorted in folders, the folder is the show.
     * [dir] is the folder being scanned; its first-level sub-folders are the shows. Episode and season come from the
     * file name (S01E02, 1x02, "Ep 5", "Episode 5", a number) and from "Season N" folders.
     */
    fun tvInfo(dir: String, f: File): Triple<String, Int, Int>? {
        val pe = parseEpisode(f)
        val rel = f.path.removePrefix(dir.trimEnd('/') + "/")
        val parts = rel.split('/')
        val folder: String? = if (parts.size >= 2) parts[0] else if (pe == null) f.parentFile?.name else null
        if (folder == null) return pe
        val show = Meta.clean(folder.replace(Regex("(?i)[ ._-]s\\d{1,2}([ ._-].*)?$"), "")).first.trim()
        if (show.length < 2) return pe
        if (pe != null) return Triple(show, pe.second, pe.third)
        var season = 1
        for (d in parts.drop(1).dropLast(1)) Regex("(?i)^(?:season|series|s)\\s*(\\d{1,2})$").find(d.trim())?.let { season = it.groupValues[1].toInt() }
        val name = f.nameWithoutExtension
        val ep = Regex("(?i)(?:^|[ ._\\-\\[(])(?:ep|episode|e|part|pt)[ ._\\-]?(\\d{1,3})(?![0-9])").find(name)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("(?<![0-9])(\\d{1,3})(?![0-9]|p\\b)").findAll(name).map { it.groupValues[1].toInt() }.lastOrNull { it !in setOf(264, 265, 480, 720, 1080) }
            ?: 0
        return Triple(show, season, ep)
    }

    fun norm(s: String) = s.lowercase().replace("&", "and").replace(Regex("[^a-z0-9]+"), " ").trim()

    // ------------------------------------------------------------ online

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    class Hit(val id: String, val name: String, val year: String, val poster: String)

    fun search(type: String, q: String, provider: String = Providers.defaultId): List<Hit> {
        val p = Providers.byId(provider) ?: return emptyList()
        return try {
            p.search(type, q, p.key)
        } catch (e: Exception) {
            emptyList()
        }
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
        val key = "${type}_$id".replace(Regex("[^A-Za-z0-9_.-]"), "_")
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
        val (pid, raw) = Providers.split(id)
        val p = Providers.byId(pid)
        val m = try {
            p?.meta(type, raw, p.key)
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
        val key = "${type}_$id".replace(Regex("[^A-Za-z0-9_.-]"), "_")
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
            !isPinned(v.path) && (force || m == null || m.mod != v.modified || (tv && m.type != "series"))
        }
        if (todo.isEmpty()) return 0
        // one lookup per title, not per file
        val cache = HashMap<String, String>()
        val prov = providerFor(ctx, dir)
        var n = 0
        for (v in todo) {
            progress(++n, todo.size)
            try {
                val f = File(v.path)
                val ep = if (tv) tvInfo(dir, f) else null
                val type = if (ep != null) "series" else "movie"
                val (title, year) = if (ep != null) Pair(ep.first, "") else Meta.clean(f.nameWithoutExtension)
                val fk = "$type|${norm(title)}"
                val id = synchronized(this) { fixes[fk] } ?: cache.getOrPut(fk) {
                    best(search(type, title, prov), title, year)?.id ?: ""
                }
                val realId = if (id == "-") "" else id
                if (realId.isNotEmpty()) meta(ctx, type, realId, force)
                synchronized(this) { files[v.path] = Match(realId, type, ep?.second ?: 0, ep?.third ?: 0, title, v.modified) }
            } catch (e: OutOfMemoryError) {
                synchronized(this) { metas.clear() }
                System.gc()
            } catch (e: Exception) {
                ErrLog.append(ctx, "[library] ${v.path}: $e")
            }
            // keep the work done so far: if the app is closed halfway, the next scan continues from here
            if (n % 10 == 0) save(ctx)
        }
        save(ctx)
        return todo.size
    }

    /**
     * Like [scan] but for a list of names, e.g. a folder on a paired device. items = (key, file name).
     * Works without the files being reachable (the matches are kept, so the folder shows offline too).
     */
    fun scanNames(
        ctx: android.content.Context, dirKey: String, tv: Boolean, force: Boolean, items: List<Pair<String, String>>,
        /** TV shows the Kodi way: (show, season, episode) of a file name, from the folder names too; null = use the file name only. */
        epOf: ((String) -> Triple<String, Int, Int>?)? = null
    ): Int {
        load(ctx)
        val todo = items.filter { !isPinned(it.first) && (force || match(it.first) == null) }
        if (todo.isEmpty()) return 0
        val cache = HashMap<String, String>()
        val prov = providerFor(ctx, dirKey)
        for ((key, fname) in todo) {
            val base = fname.substringBeforeLast('.')
            val ep = if (tv) (epOf?.invoke(fname) ?: parseEpisode(File(fname))) else null
            val type = if (ep != null) "series" else "movie"
            val (title, year) = if (ep != null) Pair(ep.first, "") else Meta.clean(base)
            val fk = "$type|${norm(title)}"
            val id = synchronized(this) { fixes[fk] } ?: cache.getOrPut(fk) {
                best(search(type, title, prov), title, year)?.id ?: ""
            }
            val realId = if (id == "-") "" else id
            if (realId.isNotEmpty()) meta(ctx, type, realId, force)
            synchronized(this) { files[key] = Match(realId, type, ep?.second ?: 0, ep?.third ?: 0, title, 0L) }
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
                if (m.type == type && norm(m.query) == norm(query) && p !in pins) files[p] = Match(id, m.type, m.s, m.e, m.query, m.mod)
            }
        }
        if (id.isNotEmpty()) meta(ctx, type, id, true)
        save(ctx)
    }

    /** A folder moved: carry its "Set content", matches, fixes and pins from the old root key to the new one. */
    fun migratePrefix(ctx: android.content.Context, oldRoot: String, newRoot: String) {
        load(ctx)
        val o = oldRoot.trimEnd('/')
        val n = newRoot.trimEnd('/')
        fun map(k: String): String? = if (k == o || k.startsWith("$o/")) n + k.substring(o.length) else null
        synchronized(this) {
            for (k in dirs.keys.toList()) map(k)?.let { nk -> dirs.remove(k)?.let { v -> dirs[nk] = v } }
            for (k in files.keys.toList()) map(k)?.let { nk -> files.remove(k)?.let { v -> files[nk] = v } }
            for (k in fixes.keys.toList()) map(k)?.let { nk -> fixes.remove(k)?.let { v -> fixes[nk] = v } }
            for (k in pins.toList()) map(k)?.let { nk -> pins.remove(k); pins.add(nk) }
        }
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
