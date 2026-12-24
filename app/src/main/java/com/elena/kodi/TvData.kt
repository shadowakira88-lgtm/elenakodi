package com.elena.kodi

import java.io.InputStream
import java.io.Reader
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

// Live TV data: M3U playlists and XMLTV guides. No Android classes here, so it can be tested on a computer.

/** One address of a channel, with the headers its playlist asks for. */
data class TvStream(val url: String, val headers: Map<String, String> = emptyMap()) {
    val headerText: String get() = headers.entries.joinToString("&") { it.key + "=" + URLEncoder.encode(it.value, "UTF-8") }
    /** Same form as the player's paths: url|Header=value&… */
    val path: String get() = if (headers.isEmpty()) url else "$url|$headerText"
}

class TvChannel(
    val name: String,
    val streams: List<TvStream>,
    val group: String = "",
    val logo: String = "",
    val tvgId: String = "",
    val number: Int = 0,
    val builtin: Boolean = false
) {
    /** Stays the same when the lists are read again. */
    val id: String = name + "|" + streams[0].url
    /** Which of [streams] is used now. */
    @Volatile var pick = 0
    val stream: TvStream get() = streams[pick.coerceIn(0, streams.size - 1)]
}

class TvProg(val start: Long, val stop: Long, val title: String, val desc: String)

object TvNames {
    private val brackets = Regex("[(\\[].*?[)\\]]")
    private val prefix = Regex("^[A-Za-z]{2,3}\\s*[:|]\\s*")
    private val quality = Regex("\\b(hd|sd|fhd|uhd|4k)\\b", RegexOption.IGNORE_CASE)
    private val junk = Regex("[^\\p{L}\\p{N}+]")
    private val alias = mapOf(
        "didiktvkpm" to "ntv7", "didiktv" to "ntv7", "tvokey" to "okey", "tvsarawak" to "tvs",
        "bernama" to "bernamatv", "sukan+" to "sukanrtm"
    )

    fun clean(n: String): String = n.replace(brackets, "").replace(Regex("\\s+"), " ").trim()

    /** The same channel is written in many ways ("MY: TV3 HD", "TV3 (1080p)"): this makes them equal. */
    fun key(n: String): String {
        val k = clean(n).replace(prefix, "").replace(quality, "").replace(junk, "").lowercase()
        return alias[k] ?: k
    }
}

object M3u {
    class Playlist(val channels: List<TvChannel>, val guides: List<String>, val locked: Int)

    private val attr = Regex("([A-Za-z0-9_-]+)=\"([^\"]*)\"")
    private val video = Regex("\\.(mp4|mkv|avi|mov)$", RegexOption.IGNORE_CASE)
    const val MAX = 6000

    fun parse(text: String): Playlist {
        val out = ArrayList<TvChannel>()
        val guides = ArrayList<String>()
        var locked = 0
        var name = ""
        var at: Map<String, String> = emptyMap()
        var group = ""
        var hdr = LinkedHashMap<String, String>()
        var drm = false
        fun reset() {
            name = ""; at = emptyMap(); group = ""; hdr = LinkedHashMap(); drm = false
        }
        for (raw in text.lineSequence()) {
            val line = raw.trim().removePrefix("\uFEFF")
            when {
                line.isEmpty() -> {}
                line.startsWith("#EXTM3U") -> for (m in attr.findAll(line)) {
                    val k = m.groupValues[1].lowercase()
                    if (k == "url-tvg" || k == "x-tvg-url") {
                        for (u in m.groupValues[2].split(',')) if (u.trim().startsWith("http")) guides.add(u.trim())
                    }
                }
                line.startsWith("#EXTINF") -> {
                    reset()
                    at = attr.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }
                    // the name is after the first comma that is not inside quotes
                    var q = false
                    var cut = -1
                    for ((i, c) in line.withIndex()) {
                        if (c == '"') q = !q else if (c == ',' && !q) { cut = i; break }
                    }
                    name = if (cut >= 0) line.substring(cut + 1).trim() else ""
                    if (name.isEmpty()) name = at["tvg-name"] ?: ""
                    group = at["group-title"] ?: ""
                }
                line.startsWith("#EXTGRP:") -> if (group.isEmpty()) group = line.substringAfter(':').trim()
                line.startsWith("#EXTVLCOPT:", true) -> {
                    val kv = line.substringAfter(':')
                    val v = kv.substringAfter('=', "").trim()
                    when (kv.substringBefore('=').trim().lowercase()) {
                        "http-referrer", "http-referer" -> hdr["Referer"] = v
                        "http-user-agent" -> hdr["User-Agent"] = v
                        "http-origin" -> hdr["Origin"] = v
                    }
                }
                line.startsWith("#KODIPROP", true) -> if (line.contains("license", true)) drm = true
                line.startsWith("#") -> {}
                else -> {
                    if (name.isNotEmpty() && line.startsWith("http", true)) {
                        val url = line.substringBefore('|')
                        if (line.contains('|')) for (kv in line.substringAfter('|').split('&')) {
                            val k = kv.substringBefore('=').trim()
                            val v = kv.substringAfter('=', "").trim()
                            if (k.isNotEmpty() && v.isNotEmpty()) hdr[k] = try {
                                java.net.URLDecoder.decode(v, "UTF-8")
                            } catch (e: Exception) { v }
                        }
                        val film = url.contains("/movie/") || url.contains("/series/") || video.containsMatchIn(url.substringBefore('?'))
                        if (drm) locked++
                        else if (!film && out.size < MAX) out.add(
                            TvChannel(
                                name, listOf(TvStream(url, hdr)), group, at["tvg-logo"] ?: "", at["tvg-id"] ?: "",
                                (at["tvg-chno"] ?: at["ch-number"] ?: "").toIntOrNull() ?: 0
                            )
                        )
                    }
                    reset()
                }
            }
        }
        return Playlist(out, guides, locked)
    }

    /** Joins the public Malaysian lists: one entry per channel, with every address found for it. */
    fun mergeMalaysia(iptvOrg: String, freeview: String): List<TvChannel> {
        val skip = listOf("vietnam", "cinemaworld", "upin")
        val a = parse(iptvOrg).channels.filter { c -> skip.none { c.name.lowercase().contains(it) } }
        // second list: only its TV group, and only addresses that open without pretending to be another site
        val b = parse(freeview).channels.filter { c ->
            c.group.contains("TV", false) && !c.group.contains("Radio") && !c.group.contains("Olympic") &&
                !c.stream.url.contains("ythls") && !c.stream.url.contains("live-xtra")
        }
        val map = LinkedHashMap<String, MutableList<TvChannel>>()
        for (c in a + b) map.getOrPut(TvNames.key(c.name)) { ArrayList() }.add(c)
        return map.map { (k, l) ->
            val streams = l.flatMap { c ->
                if (c in b) listOf(TvStream(c.stream.url, c.stream.headers.filterKeys { it != "Referer" && it != "Origin" })) else c.streams
            }.distinct()
            TvChannel(
                if (k == "ntv7") "NTV7" else TvNames.clean(l.first().name), streams, "Malaysia Free TV",
                l.firstOrNull { it.logo.isNotEmpty() }?.logo ?: "", "", l.maxOf { it.number }, true
            )
        }.sortedBy { if (it.number > 0) it.number else 9999 }
    }
}

object Xmltv {
    /** "20261224003000 +0800" → epoch ms; without an offset the phone's own time zone is used. */
    fun time(s: String): Long {
        val d = s.trim()
        if (d.length < 12) return 0L
        return try {
            fun n(a: Int, b: Int) = d.substring(a, b).toInt()
            val sec = if (d.length >= 14 && d[12].isDigit()) n(12, 14) else 0
            val t = LocalDateTime.of(n(0, 4), n(4, 6), n(6, 8), n(8, 10), n(10, 12), sec)
            val z = d.substring(if (d.length >= 14 && d[12].isDigit()) 14 else 12).trim()
            if (z.length >= 5 && (z[0] == '+' || z[0] == '-')) {
                t.toInstant(ZoneOffset.of(z.substring(0, 3) + ":" + z.substring(z.length - 2))).toEpochMilli()
            } else if (z == "Z" || z == "UTC") t.toInstant(ZoneOffset.UTC).toEpochMilli()
            else t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        } catch (e: Exception) {
            0L
        }
    }

    private val ent = Regex("&(#x?[0-9A-Fa-f]+|[a-z]+);")
    fun unescape(s: String): String {
        if (s.indexOf('&') < 0) return s
        return ent.replace(s) { m ->
            when (val e = m.groupValues[1]) {
                "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"
                else -> {
                    val n = if (e.startsWith("#x")) e.substring(2).toIntOrNull(16) else if (e.startsWith("#")) e.substring(1).toIntOrNull() else null
                    if (n != null && Character.isValidCodePoint(n)) String(Character.toChars(n)) else m.value
                }
            }
        }
    }

    private fun attr(tag: String, name: String): String {
        val i = tag.indexOf("$name=")
        if (i < 0 || i + name.length + 1 >= tag.length) return ""
        val q = tag[i + name.length + 1]
        val s = i + name.length + 2
        val e = tag.indexOf(q, s)
        return if (e < 0) "" else unescape(tag.substring(s, e))
    }

    private fun inner(block: String, tag: String): String {
        var i = block.indexOf("<$tag")
        if (i < 0) return ""
        i = block.indexOf('>', i)
        if (i < 0 || block[i - 1] == '/') return ""
        val e = block.indexOf("</$tag>", i)
        if (e < 0) return ""
        return unescape(block.substring(i + 1, e).replace("<![CDATA[", "").replace("]]>", "")).trim()
    }

    /** Reads up to and including [end]; the text is returned, or null at the end of the file. */
    private fun until(r: Reader, end: String, sb: StringBuilder, max: Int = 200_000): Boolean {
        sb.setLength(0)
        val last = end[end.length - 1]
        while (true) {
            val c = r.read()
            if (c < 0) return false
            sb.append(c.toChar())
            if (c.toChar() == last && sb.length >= end.length && sb.endsWith(end)) return true
            if (sb.length > max) sb.delete(0, sb.length - end.length)
        }
    }

    /**
     * Reads a guide in one pass and keeps only programmes of the wanted channels between [from] and [to].
     * [ids] / [names]: guide id / [TvNames.key] → positions in the channel list. Bytes around the XML
     * (some guides are a tar inside the gzip) are skipped.
     */
    fun parse(
        ins: InputStream, ids: Map<String, List<Int>>, names: Map<String, List<Int>>, from: Long, to: Long
    ): Map<Int, List<TvProg>> {
        val out = HashMap<Int, ArrayList<TvProg>>()
        val byGuideId = HashMap<String, List<Int>>()
        val r = ins.bufferedReader(Charsets.UTF_8)
        val tag = StringBuilder()
        val body = StringBuilder()
        fun wanted(id: String): List<Int> = byGuideId.getOrPut(id) {
            ids[id.lowercase()] ?: names[TvNames.key(id)] ?: emptyList()
        }
        while (until(r, ">", tag)) {
            val lt = tag.lastIndexOf("<")
            if (lt < 0) continue
            if (tag.startsWith("<channel ", lt)) {
                val id = attr(tag.substring(lt), "id")
                if (tag[tag.length - 2] == '/') continue
                if (!until(r, "</channel>", body)) break
                val hits = LinkedHashSet<Int>()
                ids[id.lowercase()]?.let { hits.addAll(it) }
                if (hits.isEmpty()) {
                    names[TvNames.key(inner(body.toString(), "display-name"))]?.let { hits.addAll(it) }
                }
                if (hits.isNotEmpty()) byGuideId[id] = hits.toList()
            } else if (tag.startsWith("<programme ", lt)) {
                val t = tag.substring(lt)
                if (!until(r, "</programme>", body)) break
                val w = wanted(attr(t, "channel"))
                if (w.isEmpty()) continue
                val s = time(attr(t, "start"))
                val e = time(attr(t, "stop"))
                if (s <= 0 || e <= s || e < from || s > to) continue
                val b = body.toString()
                val p = TvProg(s, e, inner(b, "title").ifEmpty { "?" }, inner(b, "desc").take(500))
                for (i in w) out.getOrPut(i) { ArrayList() }.add(p)
            }
        }
        for (l in out.values) {
            l.sortBy { it.start }
            // the same programme can be listed twice
            var i = 1
            while (i < l.size) if (l[i].start < l[i - 1].stop && l[i].start == l[i - 1].start) l.removeAt(i) else i++
        }
        return out
    }
}
