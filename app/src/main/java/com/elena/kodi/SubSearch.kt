package com.elena.kodi

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Online subtitle search: Cinemeta finds the title (IMDb id), the OpenSubtitles Stremio addon lists subtitles. */
object SubSearch {
    class Title(val id: String, val type: String, val name: String, val year: String)
    class Sub(val url: String, val lang: String)

    private const val CINEMETA = "https://v3-cinemeta.strem.io"
    private const val OPENSUBS = "https://opensubtitles-v3.strem.io"

    /** Query + (season, episode) guessed from a file name or title. */
    fun guess(raw: String): Triple<String, Int, Int> {
        var s = raw.substringBeforeLast('.', raw)
        if (raw.contains(' ') && !raw.matches(Regex(".*\\.[A-Za-z0-9]{2,4}$"))) s = raw
        s = s.replace('.', ' ').replace('_', ' ')
        var season = 0
        var ep = 0
        val m = Regex("(?i)\\bS(\\d{1,2})\\s*E(\\d{1,3})\\b").find(s) ?: Regex("(?i)\\b(\\d{1,2})x(\\d{1,3})\\b").find(s)
        if (m != null) {
            season = m.groupValues[1].toInt()
            ep = m.groupValues[2].toInt()
            s = s.substring(0, m.range.first)
        }
        val cut = Regex("(?i)\\b((19|20)\\d{2}|480p|576p|720p|1080p|2160p|4k|bluray|brrip|webrip|web-dl|webdl|hdrip|dvdrip|x264|x265|h264|h265|hevc|hdr|remux|uhd)\\b").find(s)
        if (cut != null && cut.range.first > 2) s = s.substring(0, cut.range.first)
        s = s.replace(Regex("[\\[\\](){}]"), " ").replace(Regex("\\s+"), " ").trim()
        return Triple(s, season, ep)
    }

    fun findTitles(query: String): List<Title> {
        val out = ArrayList<Title>()
        for (type in listOf("movie", "series")) {
            val t = Net.get("$CINEMETA/catalog/$type/top/search=${android.net.Uri.encode(query)}.json", 15000) ?: continue
            try {
                val a = JSONObject(t).optJSONArray("metas") ?: continue
                for (i in 0 until minOf(a.length(), 5)) {
                    val m = a.getJSONObject(i)
                    out.add(Title(m.optString("id"), type, m.optString("name"), m.optString("releaseInfo", m.optString("year", ""))))
                }
            } catch (e: Exception) {
            }
        }
        return out
    }

    fun subtitles(t: Title, season: Int, ep: Int): List<Sub> {
        val id = if (t.type == "series") "${t.id}:$season:$ep" else t.id
        val txt = Net.get("$OPENSUBS/subtitles/${t.type}/${android.net.Uri.encode(id)}.json", 20000) ?: return emptyList()
        val out = ArrayList<Sub>()
        try {
            val a = JSONObject(txt).optJSONArray("subtitles") ?: return emptyList()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val u = o.optString("url", "")
                if (u.isNotEmpty()) out.add(Sub(u, o.optString("lang", "?")))
            }
        } catch (e: Exception) {
        }
        return out
    }

    fun langName(code: String): String {
        val n = try { Locale(code).displayLanguage } catch (e: Exception) { "" }
        return if (n.isNotEmpty() && !n.equals(code, true)) n.replaceFirstChar { it.uppercase() } else code
    }

    fun download(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 25000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "ElenaKodi/1.0")
        return c.inputStream.use { it.readBytes() }
    }
}
