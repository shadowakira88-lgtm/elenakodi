package com.elena.kodi

import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import org.json.JSONArray
import org.json.JSONObject
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import java.io.File

/** Background downloads: torrents (own foreground service, keeps going when the app is closed) and links (Android DownloadManager). */
object Downloads {
    class Job(
        val id: String, val kind: String, val name: String, val hash: String, val fileIdx: Int,
        val trackers: List<String>, val dir: String,
        var state: String = "active", var path: String = "", var size: Long = 0, var done: Long = 0,
        var dmId: Long = -1, var err: String = "",
        val url: String = "", val hdr: String = "", var hls: Boolean = false
    ) {
        @Volatile var rate = 0
        @Volatile var seeds = 0
        @Volatile var peers = 0
        @Volatile var prioSet = false
    }

    private var jobs: MutableList<Job>? = null

    @Synchronized
    fun list(): MutableList<Job> {
        jobs?.let { return it }
        val l = ArrayList<Job>()
        try {
            val a = JSONArray(Prefs.sp.getString("downloads_v1", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val tr = ArrayList<String>()
                o.optJSONArray("tr")?.let { t -> for (k in 0 until t.length()) tr.add(t.getString(k)) }
                l.add(
                    Job(
                        o.getString("id"), o.optString("kind", "torrent"), o.optString("name"), o.optString("hash"),
                        o.optInt("idx", -1), tr, o.optString("dir"), o.optString("state", "active"),
                        o.optString("path"), o.optLong("size"), o.optLong("done"), o.optLong("dm", -1), o.optString("err"),
                        o.optString("url"), o.optString("hdr"), o.optBoolean("hls")
                    )
                )
            }
        } catch (e: Exception) {
        }
        jobs = l
        return l
    }

    @Synchronized
    fun save() {
        val a = JSONArray()
        for (j in list()) {
            a.put(
                JSONObject().put("id", j.id).put("kind", j.kind).put("name", j.name).put("hash", j.hash).put("idx", j.fileIdx)
                    .put("tr", JSONArray(j.trackers)).put("dir", j.dir).put("state", j.state).put("path", j.path)
                    .put("size", j.size).put("done", j.done).put("dm", j.dmId).put("err", j.err)
                    .put("url", j.url).put("hdr", j.hdr).put("hls", j.hls)
            )
        }
        Prefs.sp.edit().putString("downloads_v1", a.toString()).apply()
    }

    /** Save folder: the user's choice, else Download/ElenaKodi (needs "All files access"), else the app's own folder. */
    fun folder(ctx: Context): File {
        val custom = Prefs.downloadDir
        if (custom.isNotEmpty()) {
            val f = File(custom)
            if ((f.isDirectory || f.mkdirs()) && f.canWrite()) return f
        }
        val canPublic = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true
        if (canPublic) {
            val f = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "ElenaKodi")
            if ((f.isDirectory || f.mkdirs()) && f.canWrite()) return f
        }
        return File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: ctx.filesDir, "ElenaKodi").also { it.mkdirs() }
    }

    /** Torrent save folder in use for this hash (so streaming the same torrent reads the downloaded file). */
    fun dirFor(hash: String): File? =
        list().firstOrNull { it.kind == "torrent" && it.hash.equals(hash, true) && it.state != "error" }?.let { File(it.dir) }

    fun isDownloading(hash: String): Boolean =
        list().any { it.kind == "torrent" && it.hash.equals(hash, true) && (it.state == "active" || it.state == "paused") }

    fun addTorrent(ctx: Context, name: String, hash: String, fileIdx: Int, trackers: List<String>): String {
        val h = hash.lowercase()
        val ex = list().firstOrNull { it.kind == "torrent" && it.hash == h && it.fileIdx == fileIdx }
        if (ex != null && ex.state != "error") {
            if (ex.state == "paused") ex.state = "active"
            save()
            startService(ctx)
            return "Already in Downloads: ${ex.name}"
        }
        ex?.let { list().remove(it) }
        val dir = folder(ctx)
        list().add(Job("t" + System.currentTimeMillis(), "torrent", name, h, fileIdx, trackers, dir.absolutePath))
        save()
        startService(ctx)
        return "Downloading in the background to:\n${dir.absolutePath}\n\nSee progress in Add-ons → Downloads or the notification."
    }

    fun addUrl(ctx: Context, name: String, url: String): String {
        val ext = Regex("\\.(mkv|mp4|avi|mov|m4v|webm|ts)(\\?|$)", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1) ?: "mp4"
        val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120) + "." + ext
        val r = DownloadManager.Request(Uri.parse(url))
            .setTitle(name)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "ElenaKodi/$safe")
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val id = dm.enqueue(r)
        val path = File(File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "ElenaKodi"), safe).absolutePath
        list().add(Job("u" + System.currentTimeMillis(), "url", name, "", -1, emptyList(), "", "active", path, dmId = id))
        save()
        return "Downloading in the background to:\nDownload/ElenaKodi/$safe"
    }

    private fun safeName(n: String) = n.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_").trim().take(120).ifEmpty { "video" }

    /** Direct link or HLS (.m3u8) from an add-on, with the add-on's headers (Referer, User-Agent, cookies…). */
    fun addHttp(ctx: Context, name: String, url: String, headers: String): String {
        val hls = url.substringBefore('?').lowercase().endsWith(".m3u8") || url.contains("m3u8")
        val ext = if (hls) "ts" else Regex("\\.(mkv|mp4|avi|mov|m4v|webm|flv|ts)(\\?|$)", RegexOption.IGNORE_CASE)
            .find(url.substringBefore('?') + "?")?.groupValues?.get(1)?.lowercase() ?: "mp4"
        val dir = folder(ctx)
        var f = File(dir, safeName(name) + "." + ext)
        var k = 2
        while (f.exists() || list().any { it.path == f.absolutePath }) f = File(dir, safeName(name) + " ($k)." + ext).also { k++ }
        list().add(Job("h" + System.currentTimeMillis(), "http", name, "", -1, emptyList(), dir.absolutePath, "active", f.absolutePath, url = url, hdr = headers, hls = hls))
        save()
        startService(ctx)
        return "Downloading in the background to:\n${f.absolutePath}\n\nSee progress in Add-ons → Downloads or the notification."
    }

    fun startService(ctx: Context) {
        if (list().none { (it.kind == "torrent" || it.kind == "http") && it.state == "active" }) return
        val i = Intent(ctx, DownloadService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        } catch (e: Exception) {
            ErrLog.append(ctx, "[download] cannot start service: $e")
        }
    }

    /** Refresh link downloads from DownloadManager. */
    fun pollUrls(ctx: Context) {
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        var changed = false
        for (j in list().filter { it.kind == "url" && it.state == "active" }) {
            try {
                dm.query(DownloadManager.Query().setFilterById(j.dmId)).use { c ->
                    if (c.moveToFirst()) {
                        j.size = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                        j.done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                        when (c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                            DownloadManager.STATUS_SUCCESSFUL -> {
                                j.state = "done"; changed = true
                            }
                            DownloadManager.STATUS_FAILED -> {
                                j.state = "error"; j.err = "Download failed"; changed = true
                            }
                        }
                    } else {
                        j.state = "error"; j.err = "Cancelled"; changed = true
                    }
                }
            } catch (e: Exception) {
            }
        }
        if (changed) save()
    }

    fun pause(ctx: Context, j: Job) {
        if (j.kind == "url") return
        j.state = "paused"
        save()
        if (j.kind == "http") return
        try {
            Torrents.session().find(Sha1Hash.parseHex(j.hash))?.let { if (it.isValid) it.pause() }
        } catch (e: Throwable) {
        }
    }

    fun resume(ctx: Context, j: Job) {
        if (j.kind == "url") return
        j.state = "active"
        j.err = ""
        save()
        if (j.kind == "http") {
            startService(ctx)
            return
        }
        try {
            Torrents.session().find(Sha1Hash.parseHex(j.hash))?.let { if (it.isValid) it.resume() }
        } catch (e: Throwable) {
        }
        startService(ctx)
    }

    fun remove(ctx: Context, j: Job, deleteFile: Boolean) {
        list().remove(j)
        save()
        if (j.kind == "torrent") {
            try {
                val s = Torrents.session()
                val h = s.find(Sha1Hash.parseHex(j.hash))
                if (h != null && h.isValid && !Torrents.isStreaming(j.hash)) {
                    if (deleteFile) s.remove(h, SessionHandle.DELETE_FILES) else s.remove(h)
                }
            } catch (e: Throwable) {
            }
        } else if (j.kind == "url" && (j.state == "active" || deleteFile)) {
            try {
                (ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).remove(j.dmId)
            } catch (e: Exception) {
            }
        }
        if (deleteFile && j.path.isNotEmpty()) {
            try {
                File(j.path).delete()
            } catch (e: Exception) {
            }
        }
    }

    fun gb(b: Long): String = when {
        b >= 1_000_000_000L -> String.format("%.2f GB", b / 1e9)
        b >= 1_000_000L -> String.format("%.0f MB", b / 1e6)
        else -> "${b / 1000} KB"
    }

    /** One pass of the torrent loop. Returns true while something is still downloading. */
    fun tick(ctx: Context): Boolean {
        val s = Torrents.session()
        var any = false
        var changed = false
        for (j in list().filter { it.kind == "torrent" }) {
            if (j.state != "active") continue
            any = true
            try {
                val sha = Sha1Hash.parseHex(j.hash)
                var h = s.find(sha)
                if (h == null || !h.isValid) {
                    File(j.dir).mkdirs()
                    s.download(Torrents.magnet(j.hash, j.name, j.trackers), File(j.dir), TorrentFlags.DEFAULT_DONT_DOWNLOAD)
                    h = s.find(sha)
                }
                if (h == null || !h.isValid) continue
                val ti = h.torrentFile()
                if (ti != null && !j.prioSet) {
                    val fs = ti.files()
                    var idx = j.fileIdx
                    if (idx !in 0 until fs.numFiles()) idx = Torrents.bestFile(fs)
                    if (!Torrents.isStreaming(j.hash)) {
                        for (i in 0 until fs.numFiles()) h.filePriority(i, if (i == idx) Priority.DEFAULT else Priority.IGNORE)
                    } else {
                        h.filePriority(idx, Priority.DEFAULT)
                    }
                    h.resume()
                    j.path = File(j.dir, fs.filePath(idx)).absolutePath
                    j.size = fs.fileSize(idx)
                    j.prioSet = true
                    changed = true
                }
                val st = h.status()
                j.rate = st.downloadRate()
                j.seeds = st.numSeeds()
                j.peers = st.numPeers()
                if (j.prioSet) {
                    j.done = st.totalWantedDone()
                    if (st.totalWanted() > 0 && st.totalWantedDone() >= st.totalWanted()) {
                        j.state = "done"
                        j.done = j.size
                        changed = true
                        if (!Torrents.isStreaming(j.hash)) s.remove(h)
                        try {
                            android.media.MediaScannerConnection.scanFile(ctx, arrayOf(j.path), null, null)
                        } catch (e: Exception) {
                        }
                    }
                }
            } catch (e: Throwable) {
                j.err = e.toString()
            }
        }
        for (j in list().filter { it.kind == "http" && it.state == "active" }) {
            any = true
            if (workers.add(j.id)) Thread { runHttp(ctx, j) }.start()
        }
        if (changed) save()
        return any || list().any { (it.kind == "torrent" || it.kind == "http") && it.state == "active" }
    }

    private val workers = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun headers(j: Job): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        if (j.hdr.isEmpty()) return out
        for (kv in j.hdr.split('&')) {
            val k = kv.substringBefore('=', "").trim()
            if (k.isEmpty()) continue
            out[k] = try {
                java.net.URLDecoder.decode(kv.substringAfter('=', ""), "UTF-8")
            } catch (e: Exception) {
                kv.substringAfter('=', "")
            }
        }
        if (out.keys.none { it.equals("User-Agent", true) }) out["User-Agent"] = "Kodi/21.0 (Linux; Android) ElenaKodi"
        return out
    }

    private fun req(j: Job, url: String, range: String? = null): okhttp3.Response {
        val b = okhttp3.Request.Builder().url(url)
        for ((k, v) in headers(j)) b.header(k, v)
        if (range != null) b.header("Range", range)
        val r = Http.client.newCall(b.build()).execute()
        if (!r.isSuccessful) {
            r.close()
            throw Exception("HTTP ${r.code} (the link may have expired — start the download again)")
        }
        return r
    }

    private fun runHttp(ctx: Context, j: Job) {
        try {
            if (j.hls) runHls(j) else runDirect(j)
            if (j.state == "active") {
                j.state = "done"
                try {
                    android.media.MediaScannerConnection.scanFile(ctx, arrayOf(j.path), null, null)
                } catch (e: Exception) {
                }
            }
        } catch (e: Throwable) {
            if (j.state == "active") {
                j.state = "error"
                j.err = e.message ?: e.toString()
                ErrLog.append(ctx, "[download] ${j.name}: ${j.err}")
            }
        } finally {
            j.rate = 0
            workers.remove(j.id)
            save()
        }
    }

    private fun runDirect(j: Job) {
        val f = File(j.path)
        f.parentFile?.mkdirs()
        val have = if (f.exists()) f.length() else 0L
        req(j, j.url, if (have > 0) "bytes=$have-" else null).use { r ->
            val append = have > 0 && r.code == 206
            val len = r.body?.contentLength() ?: -1L
            j.size = if (len > 0) len + (if (append) have else 0L) else 0L
            j.done = if (append) have else 0L
            val ins = r.body!!.byteStream()
            java.io.FileOutputStream(f, append).use { out ->
                val buf = ByteArray(256 * 1024)
                var t0 = System.currentTimeMillis()
                var acc = 0L
                var lastSave = t0
                while (true) {
                    if (j.state != "active") return
                    val n = ins.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    j.done += n
                    acc += n
                    val now = System.currentTimeMillis()
                    if (now - t0 >= 1000) {
                        j.rate = (acc * 1000 / (now - t0)).toInt()
                        acc = 0
                        t0 = now
                    }
                    if (now - lastSave > 5000) {
                        save()
                        lastSave = now
                    }
                }
            }
            if (j.size <= 0) j.size = j.done
        }
    }

    private fun resolveUrl(base: String, u: String): String = java.net.URI(base).resolve(u.trim()).toString()

    private fun attr(line: String, key: String): String? =
        Regex("$key=(\"[^\"]*\"|[^,]*)").find(line)?.groupValues?.get(1)?.trim('"')

    private fun runHls(j: Job) {
        var plUrl = j.url
        var text = req(j, plUrl).use { it.body!!.string() }
        if (text.contains("#EXT-X-STREAM-INF")) {
            // master playlist: take the best quality
            val lines = text.lines()
            var best = -1L
            var pick: String? = null
            for (i in lines.indices) {
                if (lines[i].startsWith("#EXT-X-STREAM-INF")) {
                    val bw = attr(lines[i], "BANDWIDTH")?.toLongOrNull() ?: 0L
                    val nxt = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: continue
                    if (bw > best) {
                        best = bw
                        pick = nxt
                    }
                }
            }
            plUrl = resolveUrl(plUrl, pick ?: throw Exception("Empty HLS playlist"))
            text = req(j, plUrl).use { it.body!!.string() }
        }
        class Seg(val url: String, val key: String?, val iv: ByteArray?, val seq: Long)
        val segs = ArrayList<Seg>()
        var key: String? = null
        var iv: ByteArray? = null
        var seq = 0L
        var initUrl: String? = null
        for (l in text.lines()) {
            val t = l.trim()
            when {
                t.startsWith("#EXT-X-MEDIA-SEQUENCE") -> seq = t.substringAfter(':').trim().toLongOrNull() ?: 0L
                t.startsWith("#EXT-X-KEY") -> {
                    val m = attr(t, "METHOD")
                    if (m == "NONE") {
                        key = null; iv = null
                    } else if (m == "AES-128") {
                        key = resolveUrl(plUrl, attr(t, "URI") ?: "")
                        iv = attr(t, "IV")?.removePrefix("0x")?.removePrefix("0X")?.let { h ->
                            val p = h.padStart(32, '0')
                            ByteArray(16) { p.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
                        }
                    } else throw Exception("This video is DRM-protected ($m) and cannot be downloaded.")
                }
                t.startsWith("#EXT-X-MAP") -> initUrl = attr(t, "URI")?.let { resolveUrl(plUrl, it) }
                t.isNotEmpty() && !t.startsWith("#") -> {
                    segs.add(Seg(resolveUrl(plUrl, t), key, iv, seq))
                    seq++
                }
            }
        }
        if (segs.isEmpty()) throw Exception("No video parts in the HLS playlist")
        j.size = segs.size.toLong()
        val f = File(j.path)
        f.parentFile?.mkdirs()
        // resume: j.done = number of finished parts (file is truncated to the last finished part)
        val partsDone = j.done.toInt().coerceIn(0, segs.size)
        val sizes = File(j.path + ".parts")
        val doneBytes = try {
            sizes.readText().trim().toLongOrNull() ?: 0L
        } catch (e: Exception) {
            0L
        }
        val start = if (partsDone > 0 && f.exists() && f.length() >= doneBytes && doneBytes > 0) {
            java.io.RandomAccessFile(f, "rw").use { it.setLength(doneBytes) }
            partsDone
        } else {
            f.delete()
            0
        }
        j.done = start.toLong()
        val keys = HashMap<String, ByteArray>()
        java.io.FileOutputStream(f, start > 0).use { out ->
            if (start == 0 && initUrl != null) out.write(req(j, initUrl!!).use { it.body!!.bytes() })
            var t0 = System.currentTimeMillis()
            var acc = 0L
            for (i in start until segs.size) {
                if (j.state != "active") return
                val sg = segs[i]
                var data: ByteArray? = null
                for (attempt in 0..2) {
                    try {
                        data = req(j, sg.url).use { it.body!!.bytes() }
                        break
                    } catch (e: Exception) {
                        if (attempt == 2) throw e
                        Thread.sleep(1500)
                    }
                }
                var bytes = data!!
                if (sg.key != null) {
                    val k = keys.getOrPut(sg.key) { req(j, sg.key).use { it.body!!.bytes() } }
                    val ivb = sg.iv ?: ByteArray(16).also { b -> for (x in 0 until 8) b[15 - x] = (sg.seq shr (8 * x)).toByte() }
                    val c = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
                    c.init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(k, "AES"), javax.crypto.spec.IvParameterSpec(ivb))
                    bytes = c.doFinal(bytes)
                }
                out.write(bytes)
                out.flush()
                j.done = (i + 1).toLong()
                acc += bytes.size
                val now = System.currentTimeMillis()
                if (now - t0 >= 1000) {
                    j.rate = (acc * 1000 / (now - t0)).toInt()
                    acc = 0
                    t0 = now
                }
                try {
                    sizes.writeText(f.length().toString())
                } catch (e: Exception) {
                }
                if (i % 10 == 0) save()
            }
        }
        sizes.delete()
    }
}

class DownloadService : Service() {
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    private fun note(text: String, pct: Int): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel("dl") == null) {
            nm.createNotificationChannel(NotificationChannel("dl", "Downloads", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).putExtra("open", "downloads"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "dl") else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("ElenaKodi downloads")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setProgress(100, pct.coerceIn(0, 100), pct < 0)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = note("Starting…", -1)
        if (Build.VERSION.SDK_INT >= 29) startForeground(77, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(77, n)
        if (!running) {
            running = true
            Thread {
                val wl = (getSystemService(POWER_SERVICE) as android.os.PowerManager)
                    .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "elenakodi:dl")
                try {
                    wl.acquire(6 * 60 * 60 * 1000L)
                } catch (e: Exception) {
                }
                try {
                    while (running) {
                        val busy = try {
                            Downloads.tick(this)
                        } catch (e: Throwable) {
                            ErrLog.append(this, "[download] $e")
                            true
                        }
                        if (!busy) break
                        val act = Downloads.list().filter { (it.kind == "torrent" || it.kind == "http") && it.state == "active" }
                        val size = act.sumOf { it.size }
                        val done = act.sumOf { it.done }
                        val pct = if (size > 0) (done * 100 / size).toInt() else -1
                        val rate = act.sumOf { it.rate }
                        val txt = if (act.size == 1) "${act[0].name} · ${if (pct >= 0) "$pct%" else "connecting"} · ${rate / 1000} KB/s"
                        else "${act.size} downloads · ${if (pct >= 0) "$pct%" else "connecting"} · ${rate / 1000} KB/s"
                        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(77, note(txt, pct))
                        Thread.sleep(2000)
                    }
                } finally {
                    try {
                        if (wl.isHeld) wl.release()
                    } catch (e: Exception) {
                    }
                    running = false
                    @Suppress("DEPRECATION")
                    stopForeground(true)
                    stopSelf()
                }
            }.start()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }
}

fun downloadsScreen(act: MainActivity): ListScreen {
    var self: ListScreen? = null
    val s = ListScreen(act, "Downloads") {
        Downloads.pollUrls(act)
        val out = ArrayList<Entry>()
        out.add(Entry("Save folder", Downloads.folder(act).absolutePath) {
            act.overlay.showChoice("Save folder", listOf("Choose a folder…", "Use default (Download/ElenaKodi)"), 0) { i ->
                if (i == 0) {
                    if (!act.hasAccess()) act.requestAccess()
                    else act.push(FolderPickerScreen(act, "Pick download folder") { p ->
                        Prefs.downloadDir = p
                        act.onBackPressedCompat()
                    })
                } else {
                    Prefs.downloadDir = ""
                    self?.reload()
                }
            }
        })
        for (j in Downloads.list().reversed()) {
            val pct = if (j.size > 0) (j.done * 100 / j.size).toInt() else 0
            val sub = when (j.state) {
                "done" -> "Done · ${if (j.hls) Downloads.gb(File(j.path).length()) else Downloads.gb(j.size)} · ${j.path}"
                "paused" -> if (j.hls) "Paused · $pct% · part ${j.done} / ${j.size}" else "Paused · $pct% · ${Downloads.gb(j.done)} / ${Downloads.gb(j.size)}"
                "error" -> "Failed · ${j.err}"
                else -> if (j.kind == "torrent" && !j.prioSet && j.size == 0L) "Finding peers… · seeds ${j.seeds} · peers ${j.peers}"
                else if (j.hls) "$pct% · part ${j.done} / ${j.size} · ${j.rate / 1000} KB/s"
                else if (j.kind == "http" && j.size == 0L) "Starting… · ${Downloads.gb(j.done)}"
                else "$pct% · ${Downloads.gb(j.done)} / ${Downloads.gb(j.size)}" +
                    (if (j.kind == "torrent") " · ${j.rate / 1000} KB/s · ${j.seeds} seeds" else " · ${j.rate / 1000} KB/s")
            }
            val playable = j.path.isNotEmpty() && File(j.path).exists()
            out.add(
                Entry(
                    title = j.name, sub = sub, right = if (j.state == "active") "$pct%" else "",
                    progress = if (j.size > 0) j.done.toFloat() / j.size else 0f,
                    menu = {
                        val l = ArrayList<Pair<String, () -> Unit>>()
                        if (playable) l.add("Play" to { act.playPaths(listOf(j.path), 0) })
                        if (playable) l.add("Play with VLC (built-in)" to { EngineOnce.set(); act.playPaths(listOf(j.path), 0) })
                        if (j.state == "active" && j.kind != "url") l.add("Pause" to { Downloads.pause(act, j); self?.reload() })
                        if (j.state == "paused" || (j.state == "error" && j.kind != "url")) l.add("Resume" to { Downloads.resume(act, j); self?.reload() })
                        if (j.path.isNotEmpty()) l.add("Add to…" to { act.saveTo(SItem(j.name, "file", j.path, "", j.path)) })
                        l.add("Remove from list (keep file)" to { Downloads.remove(act, j, false); self?.reload() })
                        l.add("Delete file" to {
                            act.overlay.showChoice("Delete \"${j.name}\"?", listOf("Delete", "Cancel"), 1) { n ->
                                if (n == 0) {
                                    Downloads.remove(act, j, true)
                                    self?.reload()
                                }
                            }
                        })
                        l
                    }
                ) {
                    if (playable && j.state == "done") act.playPaths(listOf(j.path), 0)
                    else act.showContext()
                }
            )
        }
        if (out.size == 1) out.add(Entry("No downloads yet", "Long-press a torrent stream (or press Menu) and choose Download") {})
        out
    }
    self = s
    val tick = object : Runnable {
        override fun run() {
            if (act.current() === s && !act.overlay.isOpen) s.reload()
            if (act.current() === s) act.ui.postDelayed(this, 2000)
        }
    }
    s.onShown = { act.ui.postDelayed(tick, 2000) }
    return s
}
