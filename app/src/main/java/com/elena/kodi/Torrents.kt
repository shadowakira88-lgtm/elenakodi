package com.elena.kodi

import android.content.Context
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder

/**
 * Streams a torrent while it downloads: libtorrent (sequential download, piece deadlines) plus a tiny
 * local HTTP server (with Range support) that the player reads from.
 */
object Torrents {
    private var sm: SessionManager? = null
    private var server: ServerSocket? = null

    private class Cur(
        val hash: String, val h: TorrentHandle, val file: File, val size: Long,
        val offset: Long, val pieceLen: Long, val numPieces: Int, val dir: File
    )

    @Volatile private var cur: Cur? = null

    private val videoExt = listOf(".mkv", ".mp4", ".avi", ".mov", ".m4v", ".webm", ".ts", ".wmv", ".flv", ".mpg", ".mpeg")

    /** Start the engine early so DHT is ready by the time a stream is chosen. */
    fun warm() {
        try {
            session()
        } catch (e: Throwable) {
        }
    }

    fun isStreaming(hash: String): Boolean = cur?.hash.equals(hash, true)

    fun bestFile(fs: org.libtorrent4j.FileStorage): Int {
        var best = -1
        var bestSize = -1L
        for (i in 0 until fs.numFiles()) {
            val p = fs.filePath(i).lowercase()
            val vid = videoExt.any { p.endsWith(it) }
            val sz = fs.fileSize(i) + if (vid) (1L shl 50) else 0L
            if (sz > bestSize) {
                bestSize = sz
                best = i
            }
        }
        return best
    }

    @Synchronized
    fun session(): SessionManager {
        sm?.let { return it }
        val s = SessionManager()
        s.start()
        sm = s
        return s
    }

    private fun defaultDir(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.cacheDir, "torrents")

    /** The user's cache folder (USB / SD card…) when it works, else the app's own folder. */
    fun dir(ctx: Context): File {
        val custom = Prefs.torrentDir
        if (custom.isNotEmpty()) {
            // always a sub-folder of its own, so clearing the cache can never touch other files
            val f = File(custom, "ShadowKodi-torrents")
            if ((f.isDirectory || f.mkdirs()) && f.canWrite()) return f
        }
        return defaultDir(ctx).also { it.mkdirs() }
    }

    fun stop() {
        val c = cur ?: return
        cur = null
        if (Downloads.isDownloading(c.hash) || Downloads.dirFor(c.hash) != null) return
        try {
            sm?.remove(c.h, SessionHandle.DELETE_FILES)
        } catch (e: Exception) {
        }
    }

    fun clearCache(ctx: Context) {
        stop()
        try {
            dir(ctx).deleteRecursively()
            defaultDir(ctx).deleteRecursively() // what was left there before the folder was changed
        } catch (e: Exception) {
        }
    }

    fun cacheSize(ctx: Context): Long = try {
        dir(ctx).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } catch (e: Exception) {
        0L
    }

    fun magnet(hash: String, name: String, trackers: List<String>): String {
        val sb = StringBuilder("magnet:?xt=urn:btih:").append(hash)
        if (name.isNotEmpty()) sb.append("&dn=").append(URLEncoder.encode(name, "UTF-8"))
        val tr = trackers.ifEmpty {
            listOf(
                "udp://tracker.opentrackr.org:1337/announce",
                "udp://open.stealth.si:80/announce",
                "udp://tracker.torrent.eu.org:451/announce",
                "udp://exodus.desync.com:6969/announce"
            )
        }
        for (t in tr) sb.append("&tr=").append(URLEncoder.encode(t, "UTF-8"))
        return sb.toString()
    }

    private fun fmt(bytes: Int): String =
        if (bytes > 1_000_000) String.format("%.1f MB/s", bytes / 1_000_000.0) else "${bytes / 1000} KB/s"

    /**
     * Blocking: starts the torrent, waits for metadata and the first pieces, returns the local URL.
     * Throws with a readable message on failure/cancel.
     */
    fun prepare(
        ctx: Context, hash: String, name: String, fileIdx: Int, trackers: List<String>,
        status: (String) -> Unit, cancelled: () -> Boolean
    ): String {
        stop()
        val s = session()
        val h0 = hash.lowercase()
        val dir = Downloads.dirFor(h0) ?: dir(ctx)
        s.download(
            magnet(h0, name, trackers), dir,
            TorrentFlags.DEFAULT_DONT_DOWNLOAD.or_(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        )
        val sha = Sha1Hash.parseHex(h0)
        var h: TorrentHandle? = null
        var ti: org.libtorrent4j.TorrentInfo? = null
        val t0 = System.currentTimeMillis()
        while (ti == null) {
            if (cancelled()) {
                abort(sha)
                throw Exception("Cancelled")
            }
            h = s.find(sha)
            if (h != null && h.isValid) {
                ti = h.torrentFile()
                if (ti == null) {
                    val st = h.status()
                    status("Finding peers…\nPeers: ${st.numPeers()}  Seeders: ${st.numSeeds()}")
                }
            } else {
                status("Starting…")
            }
            if (ti == null) {
                if (System.currentTimeMillis() - t0 > 120_000) {
                    abort(sha)
                    throw Exception("Could not get the torrent info (no peers found). This torrent may be dead, try another one.")
                }
                Thread.sleep(500)
            }
        }
        val handle = h!!
        val fs = ti.files()
        var idx = fileIdx
        if (idx !in 0 until fs.numFiles()) {
            var best = -1
            var bestSize = -1L
            for (i in 0 until fs.numFiles()) {
                val p = fs.filePath(i).lowercase()
                val vid = videoExt.any { p.endsWith(it) }
                val sz = fs.fileSize(i) + if (vid) (1L shl 50) else 0L
                if (sz > bestSize) {
                    bestSize = sz
                    best = i
                }
            }
            idx = best
        }
        if (Downloads.isDownloading(h0)) handle.filePriority(idx, Priority.DEFAULT)
        else for (i in 0 until fs.numFiles()) handle.filePriority(i, if (i == idx) Priority.DEFAULT else Priority.IGNORE)
        handle.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        handle.resume()

        val pl = ti.pieceLength().toLong()
        val offset = fs.fileOffset(idx)
        val size = fs.fileSize(idx)
        val first = (offset / pl).toInt()
        val last = ((offset + size - 1) / pl).toInt()
        val c = Cur(h0, handle, File(dir, fs.filePath(idx)), size, offset, pl, ti.numPieces(), dir)

        val headN = minOf(last - first + 1, maxOf(2, ((5_000_000L + pl - 1) / pl).toInt()))
        for (k in 0 until headN) handle.setPieceDeadline(first + k, 200 + k * 150)
        for (k in 0 until minOf(2, last - first + 1)) handle.setPieceDeadline(last - k, 1500 + k * 300)

        val t1 = System.currentTimeMillis()
        while (true) {
            if (cancelled()) {
                abort(sha)
                throw Exception("Cancelled")
            }
            var have = 0
            for (k in 0 until headN) if (handle.havePiece(first + k)) have++
            var tail = true
            for (k in 0 until minOf(2, last - first + 1)) if (!handle.havePiece(last - k)) tail = false
            val st = handle.status()
            val pct = have * 100 / headN
            status("Buffering $pct%\nSeeders: ${st.numSeeds()}  Peers: ${st.numPeers()}  Speed: ${fmt(st.downloadRate())}")
            if (have >= headN && tail) break
            // the tail pieces (index of mp4/mkv) may be slow: start once the head is ready and 45s passed
            if (have >= headN && System.currentTimeMillis() - t1 > 15_000) break
            if (System.currentTimeMillis() - t1 > 240_000) {
                abort(sha)
                throw Exception("Too slow: not enough data after 4 minutes (few seeders). Try another torrent.")
            }
            Thread.sleep(500)
        }
        cur = c
        return "http://127.0.0.1:${ensureServer()}/video"
    }

    // ---------------------------------------------------------------- file list / subtitle files

    private val SUBX = setOf("srt", "ass", "ssa", "vtt", "sub", "idx")

    /** (index, path, size) of every file in the torrent. Waits for the metadata only; nothing is downloaded. */
    fun listFiles(
        ctx: Context, hash: String, name: String, trackers: List<String>,
        status: (String) -> Unit, cancelled: () -> Boolean
    ): List<Triple<Int, String, Long>> {
        val h0 = hash.lowercase()
        fun grab(ti: org.libtorrent4j.TorrentInfo): List<Triple<Int, String, Long>> {
            val fs = ti.files()
            return (0 until fs.numFiles()).map { Triple(it, fs.filePath(it), fs.fileSize(it)) }
        }
        cur?.takeIf { it.hash == h0 }?.h?.torrentFile()?.let { return grab(it) }
        val s = session()
        val sha = Sha1Hash.parseHex(h0)
        val had = s.find(sha)?.isValid == true
        if (!had) s.download(magnet(h0, name, trackers), dir(ctx), TorrentFlags.DEFAULT_DONT_DOWNLOAD)
        val t0 = System.currentTimeMillis()
        try {
            while (true) {
                if (cancelled()) throw Exception("Cancelled")
                val h = s.find(sha)
                if (h != null && h.isValid) {
                    val ti = h.torrentFile()
                    if (ti != null) return grab(ti)
                    val st = h.status()
                    status("Finding peers…\nPeers: ${st.numPeers()}  Seeders: ${st.numSeeds()}")
                }
                if (System.currentTimeMillis() - t0 > 90_000) throw Exception("No peers found, could not read the file list.")
                Thread.sleep(500)
            }
        } finally {
            if (!had) abort(sha)
        }
    }

    /** The subtitle files that go with video file [video] (all of them when the torrent has one video). */
    fun subCandidates(files: List<Triple<Int, String, Long>>, video: Int): List<Triple<Int, String, Long>> {
        val subs = files.filter { it.second.substringAfterLast('.', "").lowercase() in SUBX }
        val videos = files.count { f -> videoExt.any { f.second.lowercase().endsWith(it) } }
        if (videos <= 1) return subs
        val base = File(files.firstOrNull { it.first == video }?.second ?: return subs).nameWithoutExtension.lowercase()
        val ep = Regex("s\\d{1,2}e\\d{1,3}", RegexOption.IGNORE_CASE).find(base)?.value?.lowercase()
        return subs.filter { val p = it.second.lowercase(); p.contains(base) || (ep != null && p.contains(ep)) }
    }

    /** The video file that will be played/downloaded: [fileIdx] when valid, else the biggest video. */
    fun pickVideo(files: List<Triple<Int, String, Long>>, fileIdx: Int): Int {
        if (files.any { it.first == fileIdx }) return fileIdx
        return files.filter { f -> videoExt.any { f.second.lowercase().endsWith(it) } }.maxByOrNull { it.third }?.first ?: -1
    }

    /** Subtitle files of the torrent being streamed right now, as "index|path|size" (null = nothing is streaming). */
    fun liveSubs(): List<String>? {
        val c = cur ?: return null
        val ti = try {
            c.h.torrentFile()
        } catch (e: Throwable) {
            null
        } ?: return null
        val fs = ti.files()
        return (0 until fs.numFiles()).filter { fs.filePath(it).substringAfterLast('.', "").lowercase() in SUBX }
            .map { "$it|${fs.filePath(it)}|${fs.fileSize(it)}" }
    }

    /** Downloads these subtitle files of the streaming torrent (small) and returns them once complete. */
    fun fetchLive(idxs: List<Int>, status: (String) -> Unit, cancelled: () -> Boolean): List<File> {
        val c = cur ?: throw Exception("The stream has stopped.")
        val fs = c.h.torrentFile()?.files() ?: throw Exception("The torrent info is not ready.")
        for (i in idxs) c.h.filePriority(i, Priority.DEFAULT)
        val t0 = System.currentTimeMillis()
        while (true) {
            if (cancelled()) throw Exception("Cancelled")
            val prog = c.h.fileProgress()
            val done = idxs.count { prog[it] >= fs.fileSize(it) }
            status("Getting subtitles… $done / ${idxs.size}")
            if (done == idxs.size) break
            if (System.currentTimeMillis() - t0 > 180_000) break
            Thread.sleep(500)
        }
        val prog = c.h.fileProgress()
        return idxs.filter { prog[it] >= fs.fileSize(it) }.map { File(c.dir, fs.filePath(it)) }.filter { it.isFile }
    }

    private fun abort(sha: Sha1Hash) {
        if (Downloads.dirFor(sha.toHex()) != null) return
        try {
            val hh = sm?.find(sha)
            if (hh != null && hh.isValid) sm?.remove(hh, SessionHandle.DELETE_FILES)
        } catch (e: Exception) {
        }
    }

    // ---------------------------------------------------------------- local HTTP server

    @Synchronized
    private fun ensureServer(): Int {
        server?.let { return it.localPort }
        val ss = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        server = ss
        Thread {
            while (!ss.isClosed) {
                try {
                    val sock = ss.accept()
                    Thread { serve(sock) }.start()
                } catch (e: Exception) {
                    break
                }
            }
        }.start()
        return ss.localPort
    }

    private fun mime(name: String): String {
        val n = name.lowercase()
        return when {
            n.endsWith(".mkv") -> "video/x-matroska"
            n.endsWith(".webm") -> "video/webm"
            n.endsWith(".avi") -> "video/x-msvideo"
            n.endsWith(".ts") -> "video/mp2t"
            else -> "video/mp4"
        }
    }

    private fun haveRange(c: Cur, pos: Long, n: Int): Boolean {
        val p0 = ((c.offset + pos) / c.pieceLen).toInt()
        val p1 = ((c.offset + pos + n - 1) / c.pieceLen).toInt()
        for (p in p0..p1) if (!c.h.havePiece(p)) return false
        return true
    }

    private fun hint(c: Cur, pos: Long) {
        val p0 = ((c.offset + pos) / c.pieceLen).toInt()
        var k = 0
        var p = p0
        while (k < 14 && p < c.numPieces) {
            if (!c.h.havePiece(p)) {
                c.h.setPieceDeadline(p, 300 + k * 250)
                k++
            }
            p++
        }
    }

    private fun serve(sock: Socket) {
        try {
            sock.soTimeout = 0
            val inp = sock.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val reqLine = inp.readLine() ?: return
            var rangeHdr: String? = null
            while (true) {
                val l = inp.readLine() ?: break
                if (l.isEmpty()) break
                if (l.lowercase().startsWith("range:")) rangeHdr = l.substring(6).trim()
            }
            val c = cur
            val out = sock.getOutputStream()
            if (c == null) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val total = c.size
            var start = 0L
            var end = total - 1
            var partial = false
            if (rangeHdr != null && rangeHdr.startsWith("bytes=")) {
                val spec = rangeHdr.removePrefix("bytes=").substringBefore(',')
                val a = spec.substringBefore('-')
                val b = spec.substringAfter('-', "")
                if (a.isEmpty()) {
                    val len = b.toLongOrNull() ?: 0L
                    start = maxOf(0L, total - len)
                } else {
                    start = a.toLongOrNull() ?: 0L
                    if (b.isNotEmpty()) end = minOf(end, b.toLongOrNull() ?: end)
                }
                partial = true
            }
            if (start >= total || start > end) {
                out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val len = end - start + 1
            val sb = StringBuilder()
            sb.append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            sb.append("Content-Type: ").append(mime(c.file.name)).append("\r\n")
            sb.append("Accept-Ranges: bytes\r\n")
            sb.append("Content-Length: ").append(len).append("\r\n")
            if (partial) sb.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(total).append("\r\n")
            sb.append("Connection: close\r\n\r\n")
            out.write(sb.toString().toByteArray())
            out.flush()
            if (reqLine.startsWith("HEAD")) return

            var raf: RandomAccessFile? = null
            try {
                var pos = start
                val buf = ByteArray(128 * 1024)
                while (pos <= end) {
                    if (cur !== c) return
                    val n = minOf(buf.size.toLong(), end - pos + 1).toInt()
                    var waited = 0
                    while (!haveRange(c, pos, n)) {
                        if (cur !== c) return
                        hint(c, pos)
                        Thread.sleep(150)
                        waited++
                        if (waited > 4000) return // ~10 minutes without data
                    }
                    if (raf == null) raf = RandomAccessFile(c.file, "r")
                    raf.seek(pos)
                    val r = raf.read(buf, 0, n)
                    if (r <= 0) return
                    out.write(buf, 0, r)
                    pos += r
                }
                out.flush()
            } finally {
                try {
                    raf?.close()
                } catch (e: Exception) {
                }
            }
        } catch (e: Exception) {
            // client closed the connection (seek / stop): normal
        } finally {
            try {
                sock.close()
            } catch (e: Exception) {
            }
        }
    }
}
