package com.elena.kodi

import android.content.Intent
import android.net.Uri
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** A live TV channel: a direct stream URL (M3U/HLS/DASH), with an optional referer header some streams need. */
data class TvChannel(val name: String, val url: String, val referer: String = "", val group: String = "")

object LiveTv {
    /**
     * Malaysia free-to-air channels, read live from the public iptv-org index (streams/my.m3u).
     * Nothing is bundled in the app: the list always reflects what iptv-org currently has working.
     */
    private const val SRC = "https://raw.githubusercontent.com/iptv-org/iptv/master/streams/my.m3u"

    fun fetchMalaysia(): List<TvChannel> {
        val text = URL(SRC).openConnection().let { c ->
            c as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 15000
            c.inputStream.bufferedReader().readText()
        }
        val out = ArrayList<TvChannel>()
        var name = ""
        var referer = ""
        val seen = HashSet<String>()
        for (lineRaw in text.lineSequence()) {
            val line = lineRaw.trim()
            when {
                line.startsWith("#EXTINF") -> {
                    name = line.substringAfter(',', "").trim()
                    referer = ""
                }
                line.startsWith("#EXTVLCOPT:http-referrer=") || line.startsWith("#EXTVLCOPT:http-referer=") ->
                    referer = line.substringAfter('=').trim()
                line.isEmpty() || line.startsWith("#") -> {
                }
                else -> {
                    // skip entries that are not Malaysian free-to-air channels, just tagged "my" by mistake upstream
                    val notMalaysian = name.contains("Vietnam", true) || name.contains("CinemaWorld", true)
                    if (name.isNotEmpty() && !notMalaysian && seen.add(name)) out.add(TvChannel(name, line, referer, "Malaysia Free TV"))
                    name = ""
                    referer = ""
                }
            }
        }
        return out
    }

    fun play(act: MainActivity, ch: TvChannel) {
        val hdr = if (ch.referer.isNotEmpty()) "Referer=" + URLEncoder.encode(ch.referer, "UTF-8") else ""
        act.startPlayer(ch.url, ch.name, emptyList(), hdr)
    }

    /** Opens an installed app by any of the given package names, else falls back to a Play Store search. */
    fun openAppOrStore(act: MainActivity, packages: List<String>, storeQuery: String) {
        for (p in packages) {
            val i = act.packageManager.getLaunchIntentForPackage(p)
            if (i != null) {
                act.startActivity(i)
                return
            }
        }
        try {
            act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$storeQuery")))
        } catch (e: Exception) {
            act.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/search?q=${URLEncoder.encode(storeQuery, "UTF-8")}&c=apps")
                )
            )
        }
    }
}

fun liveTvScreen(act: MainActivity): AsyncList {
    lateinit var self: AsyncList
    self = AsyncList(act, "Live TV") {
        val out = ArrayList<Entry>()
        out.add(
            Entry(
                "Astro GO", "Astro's free + subscribed channels · opens the Astro app (free guest mode + login)"
            ) { LiveTv.openAppOrStore(act, emptyList(), "Astro GO") }
        )
        out.add(
            Entry(
                "Unifi TV", "Unifi's 16 free channels + subscribed ones · opens the Unifi TV app (free account needed)"
            ) { LiveTv.openAppOrStore(act, listOf("com.tm.unifitv.mobile"), "Unifi TV 2.0") }
        )
        out.add(
            Entry(
                "Tonton", "Media Prima's TV3/ntv7/8TV/TV9 catch-up and some live, free to watch · opens the Tonton app"
            ) { LiveTv.openAppOrStore(act, listOf("my.com.tonton.mobile"), "Tonton") }
        )
        out.add(
            Entry(
                "RTMKlik", "RTM's own app: TV1, TV2, Okey, Berita RTM, TV Sukan, TV6, Parlimen · free, no account needed"
            ) { LiveTv.openAppOrStore(act, emptyList(), "RTMKlik") }
        )
        out.add(
            Entry(
                "YouTube Live", "Channels that broadcast openly on YouTube — plays here in Shadow Kodi, no app switch"
            ) { act.push(youtubeLiveScreen(act)) }
        )
        try {
            val channels = LiveTv.fetchMalaysia()
            for (c in channels) {
                out.add(Entry(c.name, "Malaysia Free TV · live stream") { LiveTv.play(act, c) })
            }
            if (channels.isEmpty()) out.add(Entry("No free channels found right now", "Try again later") { self.refresh() })
        } catch (e: Exception) {
            out.add(Entry("Could not load the free channel list", e.message ?: "No internet?") { self.refresh() })
        }
        out
    }
    return self
}
