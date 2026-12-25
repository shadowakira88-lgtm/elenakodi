package com.elena.kodi

import android.content.Context
import java.io.File

/** Subtitles built into .mp4 files (and into videos on a paired device) as .srt files our own subtitle renderer can show. */
object EmbeddedSubs {
    private fun label(lang: String, name: String, def: Boolean, many: Boolean): String {
        val l = SubSearch.langName(lang.substringBefore('-'))
        return (if (name.isNotEmpty()) "$l · $name" else l) + (if (def && many) " (default)" else "")
    }

    private fun fileName(num: Int, label: String) = "$num.${label.replace(Regex("[^A-Za-z0-9 ·()_-]"), "_")}.srt"

    private fun list(dir: File): List<Pair<String, File>> =
        (dir.listFiles() ?: emptyArray()).filter { it.name.endsWith(".srt") }
            .sortedBy { it.name.substringBefore('.').toIntOrNull() ?: 0 }
            .map { "Embedded: " + it.name.substringAfter('.').removeSuffix(".srt") to it }

    /** An .mp4 / .m4v / .mov on this phone. */
    fun mp4(ctx: Context, video: File, cancelled: () -> Boolean = { false }): List<Pair<String, File>> {
        val key = (video.absolutePath + video.length() + video.lastModified()).hashCode().toUInt().toString(16)
        val dir = File(ctx.cacheDir, "mp4subs/$key")
        val done = File(dir, ".done")
        if (!done.exists()) {
            dir.deleteRecursively()
            dir.mkdirs()
            val tracks = Mp4Subs.extract(video, cancelled)
            if (cancelled()) return emptyList()
            tracks.forEachIndexed { i, t ->
                File(dir, fileName(i + 1, label(t.lang, t.name, false, tracks.size > 1))).writeText(Mp4Subs.toSrt(t.cues))
            }
            done.writeText("ok")
        }
        return list(dir)
    }

    /** A video on a paired device: that device cuts the subtitles out of its own file and sends them as text. */
    fun peer(ctx: Context, p: Peer, path: String, cancelled: () -> Boolean = { false }): List<Pair<String, File>> {
        val key = (p.id + "|" + path).hashCode().toUInt().toString(16)
        val dir = File(ctx.cacheDir, "peersubs/$key")
        val done = File(dir, ".done")
        if (!done.exists()) {
            val a = Peers.subs(p, path).optJSONArray("tracks")
            if (cancelled()) return emptyList()
            dir.deleteRecursively()
            dir.mkdirs()
            val n = a?.length() ?: 0
            for (i in 0 until n) {
                val o = a!!.getJSONObject(i)
                val lb = label(o.optString("lang"), o.optString("name"), o.optBoolean("def"), n > 1)
                File(dir, fileName(i + 1, lb)).writeText(o.optString("srt"))
            }
            done.writeText("ok")
        }
        return list(dir)
    }
}
