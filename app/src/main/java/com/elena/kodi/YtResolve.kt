package com.elena.kodi

import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONObject
import java.net.URLEncoder

/** Resolves a YouTube link or search text to a direct stream URL, via yt-dlp (Chaquopy Python, same host the Kodi add-ons use). */
object YtResolve {
    /** Must be called off the UI thread (it hits the network) — wrap in act.runBusy. */
    fun resolve(act: MainActivity, query: String): JSONObject {
        if (!Python.isStarted()) Python.start(AndroidPlatform(act.applicationContext))
        val raw = Python.getInstance().getModule("ytresolve").callAttr("resolve", query).toString()
        return JSONObject(raw)
    }

    fun play(act: MainActivity, query: String, titleHint: String = "") {
        var result: JSONObject? = null
        var err: String? = null
        act.runBusy("Finding the live stream…", {
            try {
                result = resolve(act, query)
            } catch (e: Exception) {
                err = e.message
            }
        }) {
            val r = result
            if (err != null || r == null) {
                act.overlay.showMessage("Could not open this YouTube live stream", err ?: "Unknown error")
                return@runBusy
            }
            if (r.has("error")) {
                act.overlay.showMessage("Could not open this YouTube live stream", r.optString("error"))
                return@runBusy
            }
            val url = r.getString("url")
            val title = titleHint.ifEmpty { r.optString("title", "YouTube Live") }
            val hdrs = r.optJSONObject("headers")
            val parts = ArrayList<String>()
            hdrs?.keys()?.forEach { k ->
                parts.add("${k}=" + URLEncoder.encode(hdrs.getString(k), "UTF-8"))
            }
            act.startPlayer(url, title, emptyList(), parts.joinToString("&"))
        }
    }
}

fun youtubeLiveScreen(act: MainActivity): AsyncList {
    lateinit var self: AsyncList
    val presets = listOf(
        "Astro Awani live" to "Astro Awani — Malaysian news, officially free on YouTube",
        "Bernama TV live" to "Bernama TV — Malaysian national news agency, officially free on YouTube",
        "Parlimen Malaysia live" to "Parliament of Malaysia sittings, when in session"
    )
    self = AsyncList(act, "YouTube Live") {
        val out = ArrayList<Entry>()
        for ((q, desc) in presets) out.add(Entry(q.removeSuffix(" live"), desc) { YtResolve.play(act, q) })
        out.add(Entry("Search / paste a YouTube link…", "Any channel's own live stream or video") {
            act.promptText("YouTube link or channel name", "") { q ->
                if (q.isNotBlank()) YtResolve.play(act, q)
            }
        })
        out
    }
    return self
}
