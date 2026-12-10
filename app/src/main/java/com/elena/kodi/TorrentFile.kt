package com.elena.kodi

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import org.libtorrent4j.TorrentInfo
import java.io.File

/** Opens a .torrent file (from a website download or the file manager): lists only videos and .srt. */
object TorrentFile {
    private val SUB = setOf("srt", "ass", "ssa", "vtt", "sub")

    fun openUri(act: MainActivity, uri: Uri) {
        var bytes: ByteArray? = null
        act.runBusy("Reading torrent…", {
            bytes = if (uri.scheme == "file") File(uri.path ?: "").readBytes()
            else act.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }) {
            val b = bytes
            if (b == null || b.isEmpty()) act.overlay.showMessage("Torrent", "Could not read the torrent file.")
            else show(act, b)
        }
    }

    fun openFile(act: MainActivity, f: File) {
        try {
            show(act, f.readBytes())
        } catch (e: Exception) {
            act.overlay.showMessage("Torrent", "Could not read the torrent file: ${e.message}")
        }
    }

    private fun show(act: MainActivity, bytes: ByteArray) {
        val ti = try {
            TorrentInfo(bytes)
        } catch (e: Throwable) {
            act.overlay.showMessage("Torrent", "This is not a valid .torrent file.")
            return
        }
        val fs = ti.files()
        val hash = ti.infoHash().toHex()
        val trackers = announceUrls(bytes)
        val magnet = Torrents.magnet(hash, ti.name(), trackers)
        val vids = ArrayList<Int>()
        val subs = ArrayList<Int>()
        for (i in 0 until fs.numFiles()) {
            val ext = fs.filePath(i).substringAfterLast('.', "").lowercase()
            if (ext in Library.VIDEO_EXT) vids.add(i) else if (ext in SUB) subs.add(i)
        }
        if (vids.isEmpty()) {
            act.overlay.showMessage("Torrent", "No video files in \"${ti.name()}\".")
            return
        }
        vids.sortBy { fs.filePath(it).lowercase() }
        act.push(ListScreen(act, ti.name()) {
            val out = ArrayList<Entry>()
            if (vids.size > 1) {
                out.add(Entry("Download all ${vids.size} videos" + (if (subs.isNotEmpty()) " + ${subs.size} subtitles" else ""), Downloads.gb(vids.sumOf { fs.fileSize(it) })) {
                    for (i in vids + subs) Downloads.addTorrent(act, File(fs.filePath(i)).nameWithoutExtension, hash, i, trackers, magnet)
                    act.overlay.showMessage("Download started", "${vids.size} videos" + (if (subs.isNotEmpty()) " and ${subs.size} subtitles" else "") +
                        " are downloading in the background.\nOnly video and subtitle files are fetched.\n\nSee Add-ons → Downloads.")
                })
            }
            for (i in vids) {
                val name = File(fs.filePath(i)).name
                val base = name.substringBeforeLast('.').lowercase()
                val mySubs = subs.filter { File(fs.filePath(it)).name.lowercase().startsWith(base) }
                val play = { streamFile(act, hash, i, name, trackers) }
                out.add(
                    Entry(
                        name.substringBeforeLast('.'), name + (if (mySubs.isNotEmpty()) " · +${mySubs.size} subtitle" else ""),
                        Downloads.gb(fs.fileSize(i)),
                        menu = {
                            listOf(
                                "Play (stream)" to play,
                                "Play with VLC (built-in)" to { EngineOnce.set(); play() },
                                "Download" to {
                                    val msg = Downloads.addTorrent(act, name.substringBeforeLast('.'), hash, i, trackers, magnet)
                                    for (si in mySubs) Downloads.addTorrent(act, File(fs.filePath(si)).nameWithoutExtension, hash, si, trackers, magnet)
                                    act.overlay.showMessage("Download started", msg)
                                }
                            )
                        }
                    ) { play() }
                )
            }
            out
        })
    }

    /** Tracker URLs ("announce" / "announce-list") read straight from the bencoded file. */
    private fun announceUrls(b: ByteArray): List<String> {
        val out = LinkedHashSet<String>()
        var i = 0
        fun str(): String? {
            var j = i
            while (j < b.size && b[j] in '0'.code.toByte()..'9'.code.toByte()) j++
            if (j >= b.size || b[j] != ':'.code.toByte() || j == i) return null
            val n = String(b, i, j - i).toIntOrNull() ?: return null
            if (j + 1 + n > b.size) return null
            val v = String(b, j + 1, n, Charsets.UTF_8)
            i = j + 1 + n
            return v
        }
        fun skip(depth: Int): Boolean {
            if (i >= b.size || depth > 64) return false
            when (b[i].toInt().toChar()) {
                'i' -> {
                    while (i < b.size && b[i] != 'e'.code.toByte()) i++
                    i++
                }
                'l', 'd' -> {
                    i++
                    while (i < b.size && b[i] != 'e'.code.toByte()) if (!skip(depth + 1)) return false
                    i++
                }
                else -> str() ?: return false
            }
            return true
        }
        fun collect(depth: Int) {
            if (i >= b.size || depth > 8) return
            when (b[i].toInt().toChar()) {
                'l' -> {
                    i++
                    while (i < b.size && b[i] != 'e'.code.toByte()) {
                        if (b[i].toInt().toChar() == 'l') collect(depth + 1)
                        else {
                            val st = i
                            val v = str()
                            if (v == null) {
                                i = st
                                if (!skip(depth + 1)) return
                            } else if (v.startsWith("http") || v.startsWith("udp")) out.add(v)
                        }
                    }
                    i++
                }
                else -> {
                    val st = i
                    val v = str()
                    if (v != null && (v.startsWith("http") || v.startsWith("udp"))) out.add(v)
                    else {
                        i = st
                        skip(depth)
                    }
                }
            }
        }
        try {
            if (b.isEmpty() || b[0] != 'd'.code.toByte()) return emptyList()
            i = 1
            while (i < b.size && b[i] != 'e'.code.toByte()) {
                val k = str() ?: break
                if (k == "announce" || k == "announce-list") collect(0) else if (!skip(0)) break
            }
        } catch (e: Exception) {
        }
        return out.toList()
    }

    private fun streamFile(act: MainActivity, hash: String, idx: Int, name: String, trackers: List<String>) {
        val s = JSONObject().put("infoHash", hash).put("fileIdx", idx)
        val src = JSONArray()
        for (t in trackers) src.put("tracker:$t")
        s.put("sources", src)
        playTorrent(act, s, "movie", "", name.substringBeforeLast('.'))
    }
}
