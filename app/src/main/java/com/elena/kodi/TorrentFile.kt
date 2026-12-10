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
        val magnet = try {
            ti.makeMagnetUri()
        } catch (e: Throwable) {
            Torrents.magnet(hash, ti.name(), emptyList())
        }
        val trackers = try {
            ti.trackers().map { it.url() }
        } catch (e: Throwable) {
            emptyList()
        }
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

    private fun streamFile(act: MainActivity, hash: String, idx: Int, name: String, trackers: List<String>) {
        val s = JSONObject().put("infoHash", hash).put("fileIdx", idx)
        val src = JSONArray()
        for (t in trackers) src.put("tracker:$t")
        s.put("sources", src)
        playTorrent(act, s, "movie", "", name.substringBeforeLast('.'))
    }
}
