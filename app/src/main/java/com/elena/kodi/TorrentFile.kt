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
        fun matchSubs(v: Int): List<Int> {
            if (vids.size <= 1) return subs
            val base = File(fs.filePath(v)).nameWithoutExtension.lowercase()
            val ep = Regex("s\\d{1,2}e\\d{1,3}", RegexOption.IGNORE_CASE).find(base)?.value?.lowercase()
            return subs.filter {
                val p = fs.filePath(it).lowercase()
                p.contains(base) || (ep != null && p.contains(ep))
            }
        }

        /** Starts the downloads here; when the torrent has subtitle files abang first picks which ones to get. */
        fun downloadHere(vs: List<Int>) {
            val cand = if (vs.size == 1) matchSubs(vs[0]) else subs
            val start: (List<Int>) -> Unit = { picked ->
                var msg = ""
                for (v in vs) {
                    val mine = matchSubs(v).filter { it in picked }
                    msg = Downloads.addTorrent(act, File(fs.filePath(v)).nameWithoutExtension, hash, v, trackers, magnet, subPick = mine)
                }
                act.overlay.showMessage(
                    "Download started",
                    (if (vs.size > 1) "${vs.size} videos are downloading in the background.\n" else "") + msg +
                        "\n\n" + (if (picked.isEmpty()) "No subtitle files chosen." else "${picked.size} subtitle files chosen.")
                )
                Unit
            }
            if (cand.isEmpty()) start(emptyList())
            else act.push(
                SubPickScreen(
                    act, "Choose subtitles to download",
                    cand.map { SubPickScreen.Item(it, fs.filePath(it), fs.fileSize(it)) },
                    cand.filter { SubPickScreen.likely(fs.filePath(it)) }.toSet(), "Download with the chosen subtitles", start
                )
            )
        }

        /** Here, or at a paired device (its Shadow Explorer downloads the chosen videos). */
        fun download(vs: List<Int>) {
            val peers = Peers.all(act)
            if (peers.isEmpty()) {
                downloadHere(vs)
                return
            }
            act.overlay.showChoice("Download where?", listOf("Download in this device") + peers.map { "Download at ${it.name}" }, 0) { i ->
                if (i == 0) {
                    downloadHere(vs)
                    return@showChoice
                }
                val p = peers[i - 1]
                val pickerBase = act.depth()
                act.push(PeerDirs.picker(act, p, null, "Folder on ${p.name}") { picked ->
                    val dir = picked.removePrefix("peer:").split('|').getOrElse(1) { "" }
                    fun send(chosen: List<Int>) {
                        var err: String? = null
                        val ids = ArrayList<Pair<String, String>>()
                        act.runBusy("Asking ${p.name} to download…", {
                            try {
                                for (v in vs) {
                                    val nm = File(fs.filePath(v)).nameWithoutExtension
                                    val mine = matchSubs(v).filter { it in chosen }
                                    ids.add(Peers.remoteDlAddTorrent(p, Torrents.magnet(hash, nm, trackers), dir, nm, v, mine) to nm)
                                }
                            } catch (e: Exception) {
                                err = e.message
                            }
                        }) {
                            for ((id, nm) in ids) RemoteJobs.add(p, id, nm, dir)
                            if (err != null) act.overlay.showMessage("Could not start it on ${p.name}", err ?: "")
                            else {
                                while (act.depth() > pickerBase && act.depth() > 1) act.pop()
                                act.overlay.showMessage(
                                "Download started on ${p.name}",
                                "Progress is in Add-ons → Downloads here (📡) and in Shadow Explorer on ${p.name}." +
                                    (if (chosen.isEmpty()) "" else "\n${chosen.size} subtitle files will be saved next to the video.")
                                )
                            }
                        }
                    }
                    val cand = if (vs.size == 1) matchSubs(vs[0]) else subs
                    if (cand.isEmpty()) send(emptyList())
                    else act.push(
                        SubPickScreen(
                            act, "Choose subtitles to download",
                            cand.map { SubPickScreen.Item(it, fs.filePath(it), fs.fileSize(it)) },
                            cand.filter { SubPickScreen.likely(fs.filePath(it)) }.toSet(), "Send with the chosen subtitles"
                        ) { picked2 -> send(picked2) }
                    )
                })
            }
        }

        act.push(ListScreen(act, ti.name()) {
            val out = ArrayList<Entry>()
            if (vids.size > 1) {
                out.add(Entry("Download all ${vids.size} videos", Downloads.gb(vids.sumOf { fs.fileSize(it) }) + (if (subs.isNotEmpty()) " · ${subs.size} subtitle files to choose from" else "")) {
                    download(vids)
                })
            }
            for (i in vids) {
                val name = File(fs.filePath(i)).name
                val mySubs = matchSubs(i)
                val play = { streamFile(act, hash, i, name, trackers) }
                out.add(
                    Entry(
                        name.substringBeforeLast('.'), name + (if (mySubs.isNotEmpty()) " · ${mySubs.size} subtitle files" else ""),
                        Downloads.gb(fs.fileSize(i)),
                        menu = {
                            listOf(
                                "Play (stream)" to play,
                                "Play with VLC (built-in)" to { EngineOnce.set(); play() },
                                "Download" to { download(listOf(i)) }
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

/** Pick which of the torrent's subtitle files to download (tick / untick, then confirm). */
class SubPickScreen(
    act: MainActivity, title: String, private val items: List<Item>, pre: Set<Int>,
    private val okLabel: String, private val onDone: (List<Int>) -> Unit
) : ListScreen(act, title, { emptyList() }) {
    class Item(val idx: Int, val path: String, val size: Long)

    private val sel = pre.toMutableSet()
    private var showAll = false
    private val eng = items.filter { likely(it.path) }
    /** English files only, unless the torrent has none or abang asks for all of them. */
    private fun visible() = if (showAll || eng.isEmpty()) items else eng

    init {
        provider = { build() }
    }

    private fun build(): List<Entry> {
        val out = ArrayList<Entry>()
        out.add(
            Entry(
                if (sel.isEmpty()) "Continue without subtitles" else "$okLabel (${sel.size})",
                if (sel.isEmpty()) "Nothing ticked" else "Only the ticked files are downloaded"
            ) {
                act.pop()
                onDone(sel.sorted())
            }
        )
        val vis = visible()
        val allOn = vis.all { it.idx in sel }
        out.add(Entry(if (allOn) "Untick all" else "Tick all", "${vis.size} subtitle files shown") {
            if (allOn) sel.removeAll(vis.map { it.idx }.toSet()) else sel.addAll(vis.map { it.idx })
            reload()
        })
        if (eng.isNotEmpty() && eng.size < items.size) {
            out.add(Entry(if (showAll) "Show English only" else "Show all languages", if (showAll) "${items.size} files shown" else "${items.size - eng.size} other-language files hidden") {
                showAll = !showAll
                reload()
            })
        }
        for (it in vis.sortedBy { x -> x.path.lowercase() }) {
            val on = it.idx in sel
            out.add(Entry((if (on) "☑ " else "☐ ") + File(it.path).name, it.path.substringBeforeLast('/', ""), Downloads.gb(it.size).let { g -> if (it.size < 1_000_000) "${it.size / 1024} KB" else g }) {
                if (on) sel.remove(it.idx) else sel.add(it.idx)
                reload()
            })
        }
        out.add(Entry("Cancel") { act.pop() })
        return out
    }

    companion object {
        private val LIKELY = Regex("(?i)(^|[^a-z])(eng|english|en)([^a-z]|$)")
        fun likely(path: String) = LIKELY.containsMatchIn(path)
    }
}

/** Same chooser for a job's saved list ("index|path|size"). */
fun pickTorrentSubs(act: MainActivity, list: List<String>, current: List<Int>?, ok: String, cb: (List<Int>) -> Unit) {
    val items = list.mapNotNull {
        val p = it.split('|')
        if (p.size < 3) null else p[0].toIntOrNull()?.let { i -> SubPickScreen.Item(i, p[1], p[2].toLongOrNull() ?: 0L) }
    }
    act.push(SubPickScreen(act, "Choose subtitles", items, current?.toSet() ?: items.filter { SubPickScreen.likely(it.path) }.map { it.idx }.toSet(), ok, cb))
}
