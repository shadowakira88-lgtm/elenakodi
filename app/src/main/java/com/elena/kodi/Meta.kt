package com.elena.kodi

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.Executors

/** What to look up: a movie file, or a TV series folder. */
class MetaRef(val title: String, val tv: Boolean, val dir: String?, val own: Boolean, val file: String?)

class MetaInfo(
    val title: String, val year: String, val rating: String, val genres: String, val plot: String,
    val poster: String?, val fanart: String?
) {
    fun line(): String =
        listOf(year, if (rating.isNotEmpty()) "★ $rating" else "", genres).filter { it.isNotEmpty() }.joinToString("  ·  ")
}

private class Raw(
    var title: String = "", var year: String = "", var rating: String = "", var genres: String = "",
    var plot: String = "", var posterUrl: String? = null, var fanartUrl: String? = null
)

/**
 * Details + poster + fan art. Order: local files (poster.jpg, fanart.jpg, .nfo) → cache → online.
 * Online: TMDB if the user set a key, else TVMaze (series) / Wikipedia (movies). Everything is cached on disk.
 */
object Meta {
    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val IMG = listOf("jpg", "jpeg", "png", "webp")

    fun lookupAsync(ctx: Context, ref: MetaRef, cb: (MetaInfo?) -> Unit) {
        exec.execute {
            val r = try {
                lookup(ctx.applicationContext, ref)
            } catch (e: Exception) {
                null
            }
            main.post { cb(r) }
        }
    }

    private fun dir(ctx: Context): File = Storage.dataDir(ctx, "meta")

    // ---- "Search this show online" / "Set content for this video only" / change poster or wallpaper on a folder:
    // the user's own pick for that name. Stored as JSON: type, provider id, name, year, own poster / fan art address, none.
    private class Ov(val none: Boolean, val type: String, val id: String, val name: String, val year: String, val poster: String, val fanart: String) {
        fun json(): String = JSONObject().put("none", none).put("t", type).put("id", id).put("n", name).put("y", year)
            .put("p", poster).put("f", fanart).toString()
    }

    private val over = HashMap<String, String>()
    private var overLoaded = false
    private fun overFile(ctx: Context) = File(ctx.filesDir, "metaover.json")
    private fun rawName(ref: MetaRef) = if (ref.file != null) File(ref.file).nameWithoutExtension else ref.title
    private fun overKey(ref: MetaRef) = "${ref.tv}|" + rawName(ref).lowercase().trim()

    @Synchronized private fun loadOver(ctx: Context) {
        if (overLoaded) return
        overLoaded = true
        try {
            val j = JSONObject(overFile(ctx).readText())
            for (k in j.keys()) over[k] = j.optString(k)
        } catch (e: Exception) {
        }
    }

    @Synchronized private fun override(ref: MetaRef): Ov? {
        val s = over[overKey(ref)] ?: return null
        return try {
            val j = JSONObject(s)
            Ov(j.optBoolean("none"), j.optString("t"), j.optString("id"), j.optString("n"), j.optString("y"), j.optString("p"), j.optString("f"))
        } catch (e: Exception) {
            null
        }
    }

    @Synchronized private fun putOver(ctx: Context, ref: MetaRef, o: Ov) {
        loadOver(ctx)
        over[overKey(ref)] = o.json()
        try {
            val j = JSONObject()
            for ((k, v) in over) j.put(k, v)
            overFile(ctx).writeText(j.toString())
        } catch (e: Exception) {
        }
    }

    /** The user picked a title from a provider ([id] "" = no online details, show the plain name). Own pictures are reset. */
    fun setOverride(ctx: Context, ref: MetaRef, type: String, id: String, name: String, year: String) {
        loadOver(ctx)
        putOver(ctx, ref, Ov(id.isEmpty(), type, id, name, year, "", ""))
    }

    /** The user chose their own poster ([poster] = true) or wallpaper (fan art) for this folder. */
    fun setImage(ctx: Context, ref: MetaRef, poster: Boolean, url: String) {
        loadOver(ctx)
        val o = override(ref) ?: Ov(false, "", "", "", "", "", "")
        putOver(ctx, ref, Ov(o.none, o.type, o.id, o.name, o.year, if (poster) url else o.poster, if (poster) o.fanart else url))
    }

    private fun parse(ref: MetaRef): Pair<String, String> {
        val o = override(ref)
        if (o != null && !o.none && o.name.isNotEmpty()) return Pair(o.name, o.year)
        return clean(rawName(ref))
    }

    private fun key(ref: MetaRef): String {
        val (t, y) = parse(ref)
        val o = override(ref)
        val extra = if (o == null) "" else "|${o.id}|${o.poster}|${o.fanart}"
        val md = MessageDigest.getInstance("MD5").digest("${ref.tv}|${t.lowercase()}|$y$extra".toByteArray())
        return md.joinToString("") { "%02x".format(it) }.take(12)
    }

    fun forget(ctx: Context, ref: MetaRef) {
        loadOver(ctx)
        val k = key(ref)
        dir(ctx).listFiles()?.filter { it.name.startsWith(k) }?.forEach { it.delete() }
    }

    fun clearAll(ctx: Context) {
        dir(ctx).listFiles()?.forEach { it.delete() }
    }

    /** "Boruto.Naruto.the.Movie.2015.1080p.BluRay" -> ("Boruto Naruto the Movie", "2015") */
    fun clean(raw: String): Pair<String, String> {
        var s = raw
        var year = ""
        val ym = Regex("[\\(\\[ ._-]((?:19|20)\\d{2})(?=[\\)\\] ._-]|$)").findAll(s).lastOrNull()
        if (ym != null && ym.range.first > 0) {
            year = ym.groupValues[1]
            s = s.substring(0, ym.range.first)
        }
        s = s.replace(Regex("\\[[^\\]]*\\]"), " ").replace(Regex("\\([^)]*\\)"), " ")
        s = s.replace('.', ' ').replace('_', ' ')
        val q = Regex(
            "(?i)\\b(480p|576p|720p|1080p|2160p|4k|uhd|bluray|blu-ray|brrip|bdrip|webrip|web-dl|webdl|hdrip|dvdrip|hdtv|" +
                "x264|x265|h264|h265|hevc|aac|ac3|dts|remux|proper|extended|unrated|multi|dual)\\b"
        ).find(s)
        if (q != null && q.range.first > 0) s = s.substring(0, q.range.first)
        s = s.replace(Regex("\\s+"), " ").trim().trimEnd('-', ' ')
        return Pair(s.ifEmpty { raw }, year)
    }

    // ------------------------------------------------------------ local

    private fun findImg(d: File, names: List<String>): File? {
        for (n in names) for (e in IMG) {
            val f = File(d, "$n.$e")
            if (f.isFile) return f
        }
        return null
    }

    private fun tag(xml: String, name: String): String? =
        Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)?.trim()
            ?.replace("&amp;", "&")?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&quot;", "\"")

    private fun local(ref: MetaRef): MetaInfo? {
        val d = ref.dir?.let { File(it) } ?: return null
        if (!d.isDirectory) return null
        val base = ref.file?.let { File(it).nameWithoutExtension }
        val posterNames = listOfNotNull(base?.let { "$it-poster" }, base, base?.let { "$it-thumb" }) +
            (if (ref.own) listOf("poster", "folder", "cover", "movie") else emptyList())
        val fanartNames = listOfNotNull(base?.let { "$it-fanart" }, base?.let { "$it-backdrop" }) +
            (if (ref.own) listOf("fanart", "backdrop", "background") else emptyList())
        val poster = findImg(d, posterNames)
        val fanart = findImg(d, fanartNames)
        var nfo: File? = null
        if (base != null && File(d, "$base.nfo").isFile) nfo = File(d, "$base.nfo")
        else if (ref.own) nfo = listOf("tvshow.nfo", "movie.nfo").map { File(d, it) }.firstOrNull { it.isFile }
        var title = ""
        var year = ""
        var plot = ""
        var rating = ""
        var genres = ""
        if (nfo != null) {
            try {
                val x = nfo.readText()
                title = tag(x, "title") ?: ""
                year = tag(x, "year") ?: ""
                plot = tag(x, "plot") ?: ""
                rating = (tag(x, "rating") ?: "").take(4)
                genres = Regex("<genre>(.*?)</genre>").findAll(x).map { it.groupValues[1].trim() }.joinToString(", ")
            } catch (e: Exception) {
            }
        }
        if (poster == null && fanart == null && nfo == null) return null
        return MetaInfo(
            title.ifEmpty { parse(ref).first }, year, rating, genres, plot,
            poster?.let { "img:file:" + it.absolutePath }, fanart?.let { "img:file:" + it.absolutePath }
        )
    }

    // ------------------------------------------------------------ main

    private fun lookup(ctx: Context, ref: MetaRef): MetaInfo? {
        loadOver(ctx)
        val ov = override(ref)
        val base = lookupBase(ctx, ref, ov)
        if (ov == null || (ov.poster.isEmpty() && ov.fanart.isEmpty())) return base
        // the user's own pictures win
        val k = key(ref)
        var poster = base?.poster
        var fanart = base?.fanart
        if (ov.poster.startsWith("http")) {
            val f = File(dir(ctx), "${k}_cp.jpg")
            if ((f.isFile && f.length() > 1000) || download(ov.poster, f, 600)) poster = "img:file:" + f.absolutePath
        }
        if (ov.fanart.startsWith("http")) {
            val f = File(dir(ctx), "${k}_cf.jpg")
            if ((f.isFile && f.length() > 1000) || download(ov.fanart, f, 1280)) fanart = "img:file:" + f.absolutePath
        }
        return MetaInfo(
            base?.title ?: parse(ref).first, base?.year ?: "", base?.rating ?: "", base?.genres ?: "", base?.plot ?: "", poster, fanart
        )
    }

    /** The title the user picked from a provider: details and pictures come from that exact entry. */
    private fun fromProvider(ctx: Context, ref: MetaRef, ov: Ov, loc: MetaInfo?): MetaInfo? {
        val m = LibScan.meta(ctx, ov.type, ov.id, false)
        val k = key(ref)
        val pu = m?.optString("poster") ?: ""
        val fu = m?.optString("background") ?: ""
        val pf = File(dir(ctx), "${k}_poster.jpg")
        val ff = File(dir(ctx), "${k}_fanart.jpg")
        val pOk = pu.startsWith("http") && ((pf.isFile && pf.length() > 1000) || download(pu, pf, 600))
        val fOk = fu.startsWith("http") && ((ff.isFile && ff.length() > 1000) || download(fu, ff, 1280))
        val gen = (m?.optJSONArray("genres") ?: m?.optJSONArray("genre"))?.let { a -> (0 until minOf(3, a.length())).joinToString(", ") { a.optString(it) } } ?: ""
        return MetaInfo(
            m?.optString("name")?.ifEmpty { null } ?: ov.name,
            m?.optString("releaseInfo")?.take(4)?.ifEmpty { null } ?: ov.year,
            m?.optString("imdbRating") ?: "", gen, m?.optString("description") ?: "",
            if (pOk) "img:file:" + pf.absolutePath else loc?.poster, if (fOk) "img:file:" + ff.absolutePath else loc?.fanart
        )
    }

    private fun lookupBase(ctx: Context, ref: MetaRef, ov: Ov?): MetaInfo? {
        val loc = local(ref)
        if (ov != null && !ov.none && ov.id.isNotEmpty()) return fromProvider(ctx, ref, ov, loc)
        if (loc != null && loc.poster != null && loc.fanart != null && loc.plot.isNotEmpty()) return loc
        if (!Prefs.metaOn) return loc
        if (ov != null && ov.none) return loc
        val k = key(ref)
        val jf = File(dir(ctx), "$k.json")
        var cached: MetaInfo? = null
        if (jf.isFile) {
            try {
                val j = JSONObject(jf.readText())
                val age = System.currentTimeMillis() - j.optLong("ts", 0)
                if (j.optBoolean("found", false)) {
                    val pf0 = File(dir(ctx), "${k}_poster.jpg")
                    val ff0 = File(dir(ctx), "${k}_fanart.jpg")
                    cached = MetaInfo(
                        j.optString("title"), j.optString("year"), j.optString("rating"), j.optString("genres"),
                        j.optString("plot"), if (pf0.isFile) "img:file:" + pf0.absolutePath else null,
                        if (ff0.isFile) "img:file:" + ff0.absolutePath else null
                    )
                } else if (age < 7L * 24 * 3600 * 1000) {
                    return loc
                }
            } catch (e: Exception) {
            }
        }
        if (cached == null) {
            val (t, y) = parse(ref)
            val raw = online(t, y, ref.tv)
            if (raw == null) {
                jf.writeText(JSONObject().put("found", false).put("ts", System.currentTimeMillis()).toString())
                return loc
            }
            val pf = File(dir(ctx), "${k}_poster.jpg")
            val ff = File(dir(ctx), "${k}_fanart.jpg")
            val pOk = raw.posterUrl != null && download(raw.posterUrl!!, pf, 600)
            val fOk = raw.fanartUrl != null && download(raw.fanartUrl!!, ff, 1280)
            jf.writeText(
                JSONObject().put("found", true).put("ts", System.currentTimeMillis())
                    .put("title", raw.title).put("year", raw.year).put("rating", raw.rating)
                    .put("genres", raw.genres).put("plot", raw.plot)
                    .put("poster", if (pOk) pf.absolutePath else "").put("fanart", if (fOk) ff.absolutePath else "")
                    .toString()
            )
            cached = MetaInfo(
                raw.title, raw.year, raw.rating, raw.genres, raw.plot,
                if (pOk) "img:file:" + pf.absolutePath else null, if (fOk) "img:file:" + ff.absolutePath else null
            )
        }
        // local files win over online data
        return MetaInfo(
            if (loc != null && loc.title.isNotEmpty()) loc.title else cached.title,
            if (loc != null && loc.year.isNotEmpty()) loc.year else cached.year,
            if (loc != null && loc.rating.isNotEmpty()) loc.rating else cached.rating,
            if (loc != null && loc.genres.isNotEmpty()) loc.genres else cached.genres,
            if (loc != null && loc.plot.isNotEmpty()) loc.plot else cached.plot,
            loc?.poster ?: cached.poster, loc?.fanart ?: cached.fanart
        )
    }

    // ------------------------------------------------------------ online

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun http(url: String, auth: String? = null): String? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "ElenaKodi/1.0 (Android)")
        c.setRequestProperty("Accept", "application/json")
        if (auth != null) c.setRequestProperty("Authorization", auth)
        if (c.responseCode !in 200..299) null else c.inputStream.bufferedReader().use { it.readText() }
    } catch (e: Exception) {
        null
    }

    /** Saves the picture shrunk to [maxW] pixels wide (JPEG): providers often send the original, several MB each. */
    private fun download(url: String, f: File, maxW: Int): Boolean = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 20000
        c.setRequestProperty("User-Agent", "ElenaKodi/1.0 (Android)")
        if (c.responseCode !in 200..299) false else saveBytes(c.inputStream.use { it.readBytes() }, f, maxW)
    } catch (e: Exception) {
        false
    } catch (e: OutOfMemoryError) {
        false
    }

    /** Decodes a picture, shrinks it to [maxW] pixels wide and writes it as JPEG to [f]. */
    fun saveBytes(bytes: ByteArray, f: File, maxW: Int): Boolean = try {
        val bo = android.graphics.BitmapFactory.Options().also { it.inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bo)
        if (bytes.size > 40_000_000 || bo.outWidth <= 0) {
            false
        } else {
            var sample = 1
            while (bo.outWidth / (sample * 2) >= maxW) sample *= 2
            val raw = android.graphics.BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().also { it.inSampleSize = sample }
            )
            if (raw == null) {
                false
            } else {
                val bmp = if (raw.width > maxW) {
                    android.graphics.Bitmap.createScaledBitmap(raw, maxW, (raw.height * maxW / raw.width.toFloat()).toInt().coerceAtLeast(1), true)
                } else raw
                f.outputStream().use { o -> bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, o) }
                if (bmp !== raw) raw.recycle()
                bmp.recycle()
                f.length() > 1000
            }
        }
    } catch (e: Exception) {
        false
    } catch (e: OutOfMemoryError) {
        false
    }

    private fun online(title: String, year: String, tv: Boolean): Raw? {
        val key = Prefs.tmdbKey.trim()
        if (key.isNotEmpty()) {
            val r = try {
                tmdb(title, year, tv, key)
            } catch (e: Exception) {
                null
            }
            if (r != null) return r
        }
        return try {
            if (tv) tvmaze(title) else wiki(title, year)
        } catch (e: Exception) {
            null
        }
    }

    private fun tmdb(title: String, year: String, tv: Boolean, key: String): Raw? {
        val type = if (tv) "tv" else "movie"
        val bearer = key.length > 40
        val auth = if (bearer) "Bearer $key" else null
        val k = if (bearer) "" else "&api_key=$key"
        fun search(withYear: Boolean): JSONObject? {
            var u = "https://api.themoviedb.org/3/search/$type?query=${enc(title)}&language=en-US$k"
            if (withYear && year.isNotEmpty()) u += if (tv) "&first_air_date_year=$year" else "&year=$year"
            val arr = JSONObject(http(u, auth) ?: return null).optJSONArray("results") ?: return null
            return if (arr.length() > 0) arr.getJSONObject(0) else null
        }
        val r0 = search(true) ?: (if (year.isNotEmpty()) search(false) else null) ?: return null
        val id = r0.optInt("id")
        val raw = Raw()
        raw.title = r0.optString(if (tv) "name" else "title", title)
        raw.year = r0.optString(if (tv) "first_air_date" else "release_date", "").take(4)
        val va = r0.optDouble("vote_average", 0.0)
        raw.rating = if (va > 0) String.format("%.1f", va) else ""
        raw.plot = r0.optString("overview", "")
        val pp = r0.optString("poster_path", "")
        val bp = r0.optString("backdrop_path", "")
        if (pp.isNotEmpty() && pp != "null") raw.posterUrl = "https://image.tmdb.org/t/p/w500$pp"
        if (bp.isNotEmpty() && bp != "null") raw.fanartUrl = "https://image.tmdb.org/t/p/w1280$bp"
        val d = http("https://api.themoviedb.org/3/$type/$id?language=en-US$k", auth)
        if (d != null) {
            val g = JSONObject(d).optJSONArray("genres")
            if (g != null) raw.genres = (0 until g.length()).joinToString(", ") { g.getJSONObject(it).optString("name") }
        }
        return raw
    }

    private fun stripHtml(s: String) = s.replace(Regex("<[^>]*>"), "").replace("&amp;", "&").replace("&quot;", "\"").trim()

    private fun tvmaze(title: String): Raw? {
        val js = JSONObject(http("https://api.tvmaze.com/singlesearch/shows?q=${enc(title)}") ?: return null)
        val raw = Raw()
        raw.title = js.optString("name", title)
        raw.year = js.optString("premiered", "").take(4)
        raw.plot = stripHtml(js.optString("summary", ""))
        val r = js.optJSONObject("rating")?.optDouble("average", 0.0) ?: 0.0
        raw.rating = if (r > 0) String.format("%.1f", r) else ""
        val g = js.optJSONArray("genres")
        if (g != null) raw.genres = (0 until g.length()).joinToString(", ") { g.getString(it) }
        raw.posterUrl = js.optJSONObject("image")?.optString("original")?.takeIf { it.isNotEmpty() && it != "null" }
        val id = js.optInt("id")
        val imgs = http("https://api.tvmaze.com/shows/$id/images")
        if (imgs != null) {
            val a = JSONArray(imgs)
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                if (o.optString("type") == "background") {
                    raw.fanartUrl = o.optJSONObject("resolutions")?.optJSONObject("original")?.optString("url")
                    if (!raw.fanartUrl.isNullOrEmpty()) break
                }
            }
        }
        return raw
    }

    private fun wiki(title: String, year: String): Raw? {
        val q = "$title ${if (year.isNotEmpty()) "$year " else ""}film"
        val s = http("https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=${enc(q)}&srlimit=1&format=json")
            ?: return null
        val arr = JSONObject(s).optJSONObject("query")?.optJSONArray("search") ?: return null
        if (arr.length() == 0) return null
        val page = arr.getJSONObject(0).optString("title")
        val sum = JSONObject(http("https://en.wikipedia.org/api/rest_v1/page/summary/${enc(page.replace(' ', '_'))}") ?: return null)
        val raw = Raw()
        raw.title = title
        raw.year = year
        raw.plot = sum.optString("extract", "")
        raw.posterUrl = sum.optJSONObject("originalimage")?.optString("source")?.takeIf { it.isNotEmpty() }
            ?: sum.optJSONObject("thumbnail")?.optString("source")
        return if (raw.plot.isEmpty() && raw.posterUrl == null) null else raw
    }
}
