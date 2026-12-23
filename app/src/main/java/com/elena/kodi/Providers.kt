package com.elena.kodi

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/*
 * "Information providers" for the library (like Kodi's scrapers): where movie / TV show details come from.
 *  - Cinemeta (built in, no key) and TMDb (built in, needs a free API key)
 *  - providers downloaded from the Elena repository (or from any URL): small .json files that describe a
 *    web API (search URL + which fields hold the title, poster, plot, episodes…). No code is downloaded.
 * Every provider returns details in one common shape (name, poster, background, description, releaseInfo,
 * imdbRating, genres, runtime, trailerStreams, videos[season/episode/name/overview/thumbnail/released]).
 * Ids from Cinemeta stay plain ("tt0944947"); ids from other providers are "<provider>:<id>".
 */
object Providers {
    const val INDEX = "https://raw.githubusercontent.com/shadowakira88-lgtm/elenakodi/main/providers/index.json"
    const val BASE = "https://raw.githubusercontent.com/shadowakira88-lgtm/elenakodi/main/providers/"

    abstract class P(val id: String, val name: String, val types: Set<String>, val needsKey: Boolean, val builtin: Boolean) {
        abstract fun search(type: String, q: String, key: String): List<LibScan.Hit>
        abstract fun meta(type: String, id: String, key: String): JSONObject?
        open val keyHelp: String = ""
        // TMDb also uses the key typed in Settings → Online details, so it works from either place
        val key: String get() = (Prefs.sp.getString("pkey_$id", "") ?: "").trim().ifEmpty { if (id == "tmdb") Prefs.tmdbKey.trim() else "" }
        fun prefixed(raw: String) = if (id == "cinemeta") raw else "$id:$raw"
    }

    private val loaded = HashMap<String, P>()
    private var init = false
    private val builtins: List<P> by lazy { listOf(Cinemeta(), Tmdb()) }

    private fun dir(ctx: Context) = File(ctx.filesDir, "providers").also { it.mkdirs() }

    @Synchronized fun load(ctx: Context) {
        if (init) return
        init = true
        loaded.clear()
        dir(ctx).listFiles()?.filter { it.name.endsWith(".json") }?.forEach { f ->
            try {
                val d = Decl(JSONObject(f.readText()))
                loaded[d.id] = d
            } catch (e: Exception) {
            }
        }
    }

    @Synchronized fun all(): List<P> = builtins + loaded.values.sortedBy { it.name.lowercase() }

    @Synchronized fun byId(id: String): P? = builtins.firstOrNull { it.id == id } ?: loaded[id]

    fun forType(type: String) = all().filter { type in it.types }

    var defaultId: String
        get() = Prefs.sp.getString("provDefault", "cinemeta") ?: "cinemeta"
        set(v) = Prefs.sp.edit().putString("provDefault", v).apply()

    fun setKey(id: String, key: String) = Prefs.sp.edit().putString("pkey_$id", key.trim()).apply()

    /** ("tvmaze", "123") for "tvmaze:123"; ("cinemeta", "tt0944947") for a plain id. */
    fun split(id: String): Pair<String, String> =
        if (id.contains(':')) Pair(id.substringBefore(':'), id.substringAfter(':')) else Pair("cinemeta", id)

    // ---------------------------------------------------------------- download / install

    class Remote(val id: String, val name: String, val desc: String, val file: String)

    fun available(): List<Remote>? {
        val t = Net.get(INDEX, 20000) ?: return null
        return try {
            val a = JSONArray(t)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Remote(o.getString("id"), o.optString("name", o.getString("id")), o.optString("desc"), o.getString("file"))
            }
        } catch (e: Exception) {
            null
        }
    }

    /** Downloads and installs a provider definition. Returns an error text, or null when it worked. */
    fun installFrom(ctx: Context, url: String): String? {
        load(ctx)
        val t = Net.get(url, 20000) ?: return "Could not download it."
        return install(ctx, t)
    }

    fun install(ctx: Context, json: String): String? {
        load(ctx)
        return try {
            val o = JSONObject(json)
            val d = Decl(o)
            if (builtins.any { it.id == d.id }) return "The name \"${d.id}\" is already built in."
            File(dir(ctx), "${d.id}.json").writeText(o.toString())
            synchronized(this) { loaded[d.id] = d }
            null
        } catch (e: Exception) {
            "This is not a valid provider file (${e.message})."
        }
    }

    fun remove(ctx: Context, id: String) {
        load(ctx)
        File(dir(ctx), "$id.json").delete()
        synchronized(this) { loaded.remove(id) }
        Prefs.sp.edit().remove("pkey_$id").apply()
        if (defaultId == id) defaultId = "cinemeta"
    }

    fun installed(id: String) = synchronized(this) { loaded.containsKey(id) }

    // ---------------------------------------------------------------- common helpers

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun json(t: String?): JSONObject? = try {
        t?.let { JSONObject(it) }
    } catch (e: Exception) {
        null
    }

    // ---------------------------------------------------------------- Cinemeta

    class Cinemeta : P("cinemeta", "Cinemeta (IMDb data)", setOf("movie", "series"), false, true) {
        private val cm = "https://v3-cinemeta.strem.io"
        override fun search(type: String, q: String, key: String): List<LibScan.Hit> {
            val t = Net.get("$cm/catalog/$type/top/search=${enc(q)}.json", 20000) ?: return emptyList()
            val a = json(t)?.optJSONArray("metas") ?: JSONArray()
            val out = ArrayList<LibScan.Hit>()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val id = o.optString("imdb_id", o.optString("id"))
                if (id.isEmpty()) continue
                out.add(LibScan.Hit(id, o.optString("name"), o.optString("releaseInfo", o.optString("year")).take(4), o.optString("poster")))
            }
            return out
        }

        override fun meta(type: String, id: String, key: String): JSONObject? =
            json(Net.get("$cm/meta/$type/$id.json", 20000))?.optJSONObject("meta")
    }

    // ---------------------------------------------------------------- TMDb (needs the user's own free key)

    class Tmdb : P("tmdb", "TMDb (themoviedb.org)", setOf("movie", "series"), true, true) {
        private val api = "https://api.themoviedb.org/3"
        private val img = "https://image.tmdb.org/t/p/"
        override val keyHelp = "Free API key (v3 auth): create an account on themoviedb.org → Settings → API."

        // a short key (v3) goes in the address; the long "API Read Access Token" (v4) is sent as a Bearer header
        private fun get(path: String, key: String, extra: String = ""): JSONObject? = try {
            val k = key.trim()
            val bearer = k.length > 40
            val u = "$api$path?language=en-US$extra" + if (bearer) "" else "&api_key=${enc(k)}"
            val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 10000
            c.readTimeout = 20000
            c.setRequestProperty("User-Agent", "ElenaKodi/1.0 (Android)")
            c.setRequestProperty("Accept", "application/json")
            if (bearer) c.setRequestProperty("Authorization", "Bearer $k")
            if (c.responseCode !in 200..299) {
                lastError = if (c.responseCode == 401) "TMDb refused the key (401). Check it is copied fully." else "TMDb error ${c.responseCode}"
                null
            } else {
                lastError = ""
                json(c.inputStream.bufferedReader().use { it.readText() })
            }
        } catch (e: Exception) {
            lastError = "TMDb: " + (e.message ?: "no connection")
            null
        }
        var lastError: String = ""

        override fun search(type: String, q: String, key: String): List<LibScan.Hit> {
            if (key.isEmpty()) return emptyList()
            val kind = if (type == "series") "tv" else "movie"
            val a = get("/search/$kind", key, "&query=${enc(q)}")?.optJSONArray("results") ?: return emptyList()
            val out = ArrayList<LibScan.Hit>()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val poster = o.optString("poster_path").takeIf { it.isNotEmpty() && it != "null" }?.let { "${img}w342$it" } ?: ""
                out.add(
                    LibScan.Hit(
                        prefixed(o.optInt("id").toString()),
                        o.optString("title", o.optString("name")),
                        o.optString("release_date", o.optString("first_air_date")).take(4),
                        poster
                    )
                )
            }
            return out
        }

        override fun meta(type: String, id: String, key: String): JSONObject? {
            if (key.isEmpty()) return null
            val kind = if (type == "series") "tv" else "movie"
            val m = get("/$kind/$id", key, "&append_to_response=videos") ?: return null
            val out = JSONObject()
            out.put("name", m.optString("title", m.optString("name")))
            m.optString("poster_path").takeIf { it.isNotEmpty() && it != "null" }?.let { out.put("poster", "${img}w500$it") }
            m.optString("backdrop_path").takeIf { it.isNotEmpty() && it != "null" }?.let { out.put("background", "${img}w1280$it") }
            out.put("description", m.optString("overview"))
            out.put("releaseInfo", m.optString("release_date", m.optString("first_air_date")).take(4))
            m.optDouble("vote_average", 0.0).takeIf { it > 0 }?.let { out.put("imdbRating", "%.1f".format(it)) }
            val g = JSONArray()
            m.optJSONArray("genres")?.let { a -> for (i in 0 until a.length()) g.put(a.getJSONObject(i).optString("name")) }
            out.put("genres", g)
            val rt = if (kind == "movie") m.optInt("runtime") else m.optJSONArray("episode_run_time")?.optInt(0) ?: 0
            if (rt > 0) out.put("runtime", "$rt min")
            m.optJSONObject("videos")?.optJSONArray("results")?.let { a ->
                for (i in 0 until a.length()) {
                    val v = a.getJSONObject(i)
                    if (v.optString("site") == "YouTube" && v.optString("type") == "Trailer") {
                        out.put("trailerStreams", JSONArray().put(JSONObject().put("ytId", v.optString("key"))))
                        break
                    }
                }
            }
            if (kind == "tv") {
                val vids = JSONArray()
                val seasons = m.optJSONArray("seasons")
                if (seasons != null) for (i in 0 until minOf(seasons.length(), 40)) {
                    val sn = seasons.getJSONObject(i).optInt("season_number", -1)
                    if (sn < 0) continue
                    val s = get("/tv/$id/season/$sn", key) ?: continue
                    val eps = s.optJSONArray("episodes") ?: continue
                    for (k in 0 until eps.length()) {
                        val e = eps.getJSONObject(k)
                        vids.put(
                            JSONObject().put("season", sn).put("episode", e.optInt("episode_number"))
                                .put("name", e.optString("name")).put("overview", e.optString("overview"))
                                .put("thumbnail", e.optString("still_path").takeIf { it.isNotEmpty() && it != "null" }?.let { "${img}w300$it" } ?: "")
                                .put("released", e.optString("air_date"))
                        )
                    }
                }
                out.put("videos", vids)
            }
            return out
        }
    }

    // ---------------------------------------------------------------- downloaded (declarative) providers

    /** Walks "a.b.0.c" through JSON. "" = the value itself. */
    private fun path(o: Any?, p: String): Any? {
        var cur: Any? = o
        if (p.isEmpty()) return cur
        for (seg in p.split('.')) {
            cur = when (cur) {
                is JSONObject -> if (cur.has(seg)) cur.opt(seg) else null
                is JSONArray -> seg.toIntOrNull()?.let { cur.opt(it) }
                else -> null
            }
            if (cur == null || cur === JSONObject.NULL) return null
        }
        return cur
    }

    private fun str(o: Any?, p: String?): String? {
        if (p.isNullOrEmpty()) return null
        val v = path(o, p) ?: return null
        if (v is JSONObject || v is JSONArray) return null
        val s = v.toString()
        return if (s.contains('<')) android.text.Html.fromHtml(s, android.text.Html.FROM_HTML_MODE_LEGACY).toString().trim() else s
    }

    class Decl(private val def: JSONObject) : P(
        def.getString("id").also { require(Regex("[a-z0-9_-]{2,30}").matches(it)) { "bad id" } },
        def.optString("name", def.getString("id")),
        def.getJSONObject("types").keys().asSequence().toSet().also { require(it.isNotEmpty()) { "no types" } },
        def.optBoolean("needsKey", false),
        false
    ) {
        override val keyHelp: String = def.optString("keyHelp")
        val desc: String = def.optString("desc")
        private val imgBase = def.optString("imgBase")

        private fun fill(url: String, q: String = "", id: String = "", key: String = "") =
            url.replace("{q}", enc(q)).replace("{id}", id).replace("{key}", enc(key))

        private fun img(v: String?): String? = v?.takeIf { it.isNotEmpty() && it != "N/A" }?.let { if (it.startsWith("http")) it else imgBase + it }

        override fun search(type: String, q: String, key: String): List<LibScan.Hit> {
            val t = def.optJSONObject("types")?.optJSONObject(type)?.optJSONObject("search") ?: return emptyList()
            if (needsKey && key.isEmpty()) return emptyList()
            val root = json(Net.get(fill(t.getString("url"), q = q, key = key), 20000)) ?: return emptyList()
            val a = path(root, t.optString("list")) as? JSONArray ?: return emptyList()
            val out = ArrayList<LibScan.Hit>()
            for (i in 0 until a.length()) {
                val o = a.opt(i) ?: continue
                val rid = str(o, t.optString("id")) ?: continue
                val nm = str(o, t.optString("name")) ?: continue
                out.add(LibScan.Hit(prefixed(rid), nm, (str(o, t.optString("year")) ?: "").take(4), img(str(o, t.optString("poster"))) ?: ""))
            }
            return out
        }

        override fun meta(type: String, id: String, key: String): JSONObject? {
            val t = def.optJSONObject("types")?.optJSONObject(type)?.optJSONObject("meta") ?: return null
            if (needsKey && key.isEmpty()) return null
            val raw = json(Net.get(fill(t.getString("url"), id = id, key = key), 20000)) ?: return null
            val root = path(raw, t.optString("root")) ?: raw
            val out = JSONObject()
            str(root, t.optString("name"))?.let { out.put("name", it) }
            img(str(root, t.optString("poster")))?.let { out.put("poster", it) }
            img(str(root, t.optString("background")))?.let { out.put("background", it) }
            str(root, t.optString("description"))?.let { out.put("description", it) }
            str(root, t.optString("releaseInfo"))?.let { out.put("releaseInfo", it.take(10)) }
            str(root, t.optString("imdbRating"))?.let { out.put("imdbRating", it) }
            str(root, t.optString("runtime"))?.let { out.put("runtime", if (it.all { c -> c.isDigit() }) "$it min" else it) }
            str(root, t.optString("trailer"))?.let { out.put("trailerStreams", JSONArray().put(JSONObject().put("ytId", it))) }
            (path(root, t.optString("genres")) as? JSONArray)?.let { a ->
                val g = JSONArray()
                for (i in 0 until a.length()) {
                    val x = a.opt(i)
                    g.put(if (x is JSONObject) x.optString("name") else x.toString())
                }
                out.put("genres", g)
            }
            val ep = t.optJSONObject("episodes")
            if (ep != null) {
                val vids = JSONArray()
                var eroot: Any? = root
                if (ep.has("url")) eroot = json(Net.get(fill(ep.getString("url"), id = id, key = key), 20000))
                val a = path(eroot, ep.optString("list")) as? JSONArray
                if (a != null) for (i in 0 until a.length()) {
                    val e = a.opt(i) ?: continue
                    val s = str(e, ep.optString("season"))?.toDoubleOrNull()?.toInt() ?: continue
                    val n = str(e, ep.optString("episode"))?.toDoubleOrNull()?.toInt() ?: continue
                    vids.put(
                        JSONObject().put("season", s).put("episode", n)
                            .put("name", str(e, ep.optString("name")) ?: "")
                            .put("overview", str(e, ep.optString("overview")) ?: "")
                            .put("thumbnail", img(str(e, ep.optString("thumbnail"))) ?: "")
                            .put("released", str(e, ep.optString("released")) ?: "")
                    )
                }
                out.put("videos", vids)
            }
            return if (out.has("name")) out else null
        }
    }
}
