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
        val id: String, val kind: String, var name: String, val hash: String, var fileIdx: Int,
        val trackers: List<String>, val dir: String,
        var state: String = "active", var path: String = "", var size: Long = 0, var done: Long = 0,
        var dmId: Long = -1, var err: String = "",
        val url: String = "", val hdr: String = "", var hls: Boolean = false, val meta: String = "",
        var extras: List<Int> = emptyList(), val subsOnly: Boolean = false, val subsFor: String = "",
        var placed: List<String> = emptyList()
    ) {
        @Volatile var lastDone = -1L
        @Volatile var lastChange = 0L
        @Volatile var rate = 0
        @Volatile var seeds = 0
        @Volatile var peers = 0
        @Volatile var prioSet = false
        @Volatile var startedAt = 0L
        /** the subtitle files abang chose (indexes in the torrent); null = none chosen yet */
        var subPick: List<Int>? = null
        /** every subtitle file inside the torrent: "index|path|size" (known once the torrent's file list arrived) */
        var subList: List<String> = emptyList()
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
                        o.optString("url"), o.optString("hdr"), o.optBoolean("hls"), o.optString("meta"),
                        o.optString("ex").split(',').mapNotNull { it.toIntOrNull() }, o.optBoolean("so"), o.optString("sf"),
                        o.optString("pl").split('\n').filter { it.isNotEmpty() }
                    ).also { jb ->
                        if (o.optBoolean("spset")) jb.subPick = o.optString("sp").split(',').mapNotNull { it.toIntOrNull() }
                        jb.subList = o.optString("sl").split('\n').filter { it.isNotEmpty() }
                    }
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
                    .put("url", j.url).put("hdr", j.hdr).put("hls", j.hls).put("meta", j.meta)
                    .put("ex", j.extras.joinToString(",")).put("so", j.subsOnly).put("sf", j.subsFor).put("pl", j.placed.joinToString("\n"))
                    .put("spset", j.subPick != null).put("sp", j.subPick?.joinToString(",") ?: "").put("sl", j.subList.joinToString("\n"))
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

    fun addTorrent(
        ctx: Context, name: String, hash: String, fileIdx: Int, trackers: List<String>, magnet: String = "", meta: String = "",
        subPick: List<Int>? = null
    ): String {
        val h = hash.lowercase()
        val ex = list().firstOrNull { it.kind == "torrent" && it.hash == h && it.fileIdx == fileIdx }
        if (ex != null && ex.state != "error") {
            if (subPick != null) setSubPick(ctx, ex, subPick)
            if (ex.state == "paused") ex.state = "active"
            save()
            startService(ctx)
            return "Already in Downloads: ${ex.name}"
        }
        ex?.let { list().remove(it) }
        val dir = folder(ctx)
        list().add(Job("t" + System.nanoTime(), "torrent", name, h, fileIdx, trackers, dir.absolutePath, url = magnet, meta = meta).also { it.subPick = subPick })
        save()
        startService(ctx)
        return "Downloading in the background to:\n${dir.absolutePath}\n\nSee progress in Add-ons → Downloads or the notification."
    }

    /** Only these subtitle files of the torrent are downloaded with the video. */
    fun setSubPick(ctx: Context, j: Job, picks: List<Int>) {
        j.subPick = picks
        if (j.prioSet) j.extras = picks
        save()
        startService(ctx)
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
        j.rate = 0
        save()
        // torrents: the loop drops this file's priority (and pauses the torrent when nothing else needs it)
        if (j.kind == "torrent") applyTorrent(ctx, j.hash)
    }

    fun resume(ctx: Context, j: Job) {
        if (j.kind == "url") return
        j.state = "active"
        j.err = ""
        save()
        j.prioSet = false
        j.startedAt = 0L
        startService(ctx)
    }

    /** Start again from zero (after a failure or a broken file). */
    fun restart(ctx: Context, j: Job) {
        if (j.kind == "url") return
        try {
            if (j.path.isNotEmpty() && !j.subsOnly) {
                File(j.path).delete()
                File(j.path + ".parts").delete()
            }
        } catch (e: Exception) {
        }
        j.done = 0
        j.err = ""
        j.state = "active"
        j.prioSet = false
        j.startedAt = 0L
        save()
        if (j.kind == "torrent") {
            try {
                Torrents.session().find(Sha1Hash.parseHex(j.hash))?.let { if (it.isValid) it.forceRecheck() }
            } catch (e: Throwable) {
            }
        }
        startService(ctx)
    }

    /** Rename a finished file (keeps the extension). Returns an error or null. */
    fun rename(j: Job, newName: String): String? {
        val f = File(j.path)
        if (!f.exists()) return "File not found"
        val base = newName.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
        if (base.isEmpty()) return "Empty name"
        val ext = f.extension
        val nf = File(f.parentFile, if (ext.isNotEmpty() && !base.endsWith(".$ext", true)) "$base.$ext" else base)
        if (nf.exists()) return "A file with that name already exists"
        if (!f.renameTo(nf)) return "Rename failed"
        j.path = nf.absolutePath
        j.name = nf.nameWithoutExtension
        save()
        return null
    }

    /** Move a finished file to another folder (also across SD card / internal storage). */
    fun move(j: Job, dir: String): String? {
        val f = File(j.path)
        if (!f.exists()) return "File not found"
        val nf = File(dir, f.name)
        if (nf.exists()) return "That folder already has a file with this name"
        if (!f.renameTo(nf)) {
            try {
                f.inputStream().use { i -> nf.outputStream().use { o -> i.copyTo(o, 1 shl 20) } }
                if (nf.length() != f.length()) {
                    nf.delete()
                    return "Copy failed"
                }
                f.delete()
            } catch (e: Exception) {
                nf.delete()
                return "Move failed: ${e.message}"
            }
        }
        j.path = nf.absolutePath
        save()
        return null
    }

    /** The file is not where the job says: look for it (same name) in the job's folder and the save folders. */
    fun relocate(ctx: Context, j: Job): Boolean {
        if (j.path.isEmpty()) return false
        if (File(j.path).exists()) return true
        val name = File(j.path).name
        val roots = listOfNotNull(
            File(j.dir), folder(ctx), Prefs.downloadDir.takeIf { it.isNotEmpty() }?.let { File(it) },
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "ElenaKodi")
        ).distinct().filter { it.isDirectory }
        for (r in roots) {
            val f = try {
                r.walkTopDown().maxDepth(5).firstOrNull { it.isFile && it.name == name }
            } catch (e: Exception) {
                null
            }
            if (f != null) {
                j.path = f.absolutePath
                save()
                return true
            }
        }
        return false
    }

    /** The folder holding the download (or the nearest folder above it that exists). */
    fun containingDir(j: Job): File? {
        var d: File? = File(j.path).parentFile
        while (d != null && !d.isDirectory) d = d.parentFile
        return d
    }

    /** Opens the folder in the phone's Files app. */
    fun showInFiles(ctx: Context, dir: File): String? {
        val root = "/storage/emulated/0/"
        val p = dir.absolutePath
        if (!p.startsWith(root)) return "This folder is not on the phone's main storage:\n$p"
        return try {
            val uri = android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:" + p.removePrefix(root))
            ctx.startActivity(
                android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, android.provider.DocumentsContract.Document.MIME_TYPE_DIR)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            null
        } catch (e: Exception) {
            "No Files app could open it.\nThe folder is:\n$p"
        }
    }

    fun eta(j: Job): String {
        if (j.rate <= 0 || j.state != "active") return ""
        val left = if (j.hls) {
            val per = if (j.done > 0) File(j.path).length() / j.done else 0L
            (j.size - j.done) * per
        } else j.size - j.done
        if (left <= 0) return ""
        val sec = left / j.rate
        return " · " + when {
            sec >= 3600 -> "${sec / 3600}h ${(sec / 60) % 60}m left"
            sec >= 60 -> "${sec / 60}m ${sec % 60}s left"
            else -> "${sec}s left"
        }
    }

    fun remove(ctx: Context, j: Job, deleteFile: Boolean) {
        list().remove(j)
        save()
        if (j.kind == "torrent") {
            try {
                val s = Torrents.session()
                val h = s.find(Sha1Hash.parseHex(j.hash))
                val others = list().any { it.kind == "torrent" && it.hash == j.hash && (it.state == "active" || it.state == "paused") }
                if (h != null && h.isValid && !Torrents.isStreaming(j.hash)) {
                    if (!others) s.remove(h) else applyTorrent(ctx, j.hash)
                }
            } catch (e: Throwable) {
            }
        } else if (j.kind == "url" && (j.state == "active" || deleteFile)) {
            try {
                (ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).remove(j.dmId)
            } catch (e: Exception) {
            }
        }
        if (deleteFile && j.path.isNotEmpty() && !j.subsOnly) {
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
        val hashes = list().filter { it.kind == "torrent" && (it.state == "active" || it.state == "paused") }.map { it.hash }.distinct()
        for (hash in hashes) {
            if (tickTorrent(ctx, s, hash)) any = true
            changed = true
        }
        for (j in list().filter { it.kind == "http" && it.state == "active" }) {
            any = true
            if (workers.add(j.id)) Thread { runHttp(ctx, j) }.start()
        }
        if (changed) save()
        return any || list().any { (it.kind == "torrent" || it.kind == "http") && it.state == "active" }
    }

    private val lastWanted = HashMap<String, Set<Int>>()

    /** Re-apply file priorities for one torrent right away (pause/remove). */
    fun applyTorrent(ctx: Context, hash: String) {
        lastWanted.remove(hash)
        try {
            tickTorrent(ctx, Torrents.session(), hash)
        } catch (e: Throwable) {
        }
        save()
    }

    /**
     * One torrent can hold several of our downloads (e.g. episodes of a season pack). Only the files of
     * active downloads are fetched; when nothing is left the torrent is removed, so nothing is seeded.
     */
    private fun tickTorrent(ctx: Context, s: org.libtorrent4j.SessionManager, hash: String): Boolean {
        val jobs = list().filter { it.kind == "torrent" && it.hash == hash }
        val active = jobs.filter { it.state == "active" }
        val sha = Sha1Hash.parseHex(hash)
        var h = s.find(sha)
        val streaming = Torrents.isStreaming(hash)
        if (active.isEmpty()) {
            if (h != null && h.isValid && !streaming) {
                if (jobs.none { it.state == "paused" }) s.remove(h) else h.pause()
            }
            return false
        }
        val first = active[0]
        if (h == null || !h.isValid) {
            File(first.dir).mkdirs()
            val mag = if (first.url.startsWith("magnet:")) first.url else Torrents.magnet(hash, first.name, first.trackers)
            s.download(mag, File(first.dir), TorrentFlags.DEFAULT_DONT_DOWNLOAD)
            h = s.find(sha)
        }
        if (h == null || !h.isValid) return true
        val now = System.currentTimeMillis()
        val st = h.status()
        val ti = h.torrentFile()
        for (j in active) {
            if (j.startedAt == 0L) j.startedAt = now
            j.rate = st.downloadRate() / active.size.coerceAtLeast(1)
            j.seeds = st.numSeeds()
            j.peers = st.numPeers()
        }
        if (ti == null) {
            for (j in active) {
                if (now - j.startedAt > 180_000 && st.numPeers() == 0) {
                    j.state = "error"
                    j.err = "No peers found (dead torrent). Try Restart later or pick another stream."
                }
            }
            return true
        }
        val fs = ti.files()
        for (j in jobs) {
            if (j.subsOnly && !j.prioSet && !j.subsFor.endsWith("/")) {
                val want = File(j.subsFor).nameWithoutExtension
                j.fileIdx = (0 until fs.numFiles()).firstOrNull { File(fs.filePath(it)).nameWithoutExtension == want }
                    ?: if (j.fileIdx in 0 until fs.numFiles()) j.fileIdx else Torrents.bestFile(fs)
            }
            if (j.fileIdx !in 0 until fs.numFiles()) j.fileIdx = Torrents.bestFile(fs)
            if (j.path.isEmpty() || !j.prioSet) {
                // subtitle files that belong to this video (separate .srt/.ass in the torrent, e.g. a Subs folder)
                j.subList = (0 until fs.numFiles()).filter { fs.filePath(it).substringAfterLast('.', "").lowercase() in SUB_EXT }
                    .map { "$it|${fs.filePath(it)}|${fs.fileSize(it)}" }
                // only the subtitles abang chose (a "subtitles only" job without a choice takes the ones that fit the video)
                j.extras = j.subPick?.filter { it in 0 until fs.numFiles() } ?: if (j.subsOnly) subtitleFiles(fs, j.fileIdx) else emptyList()
                if (j.subsOnly) {
                    // no video here: name the subtitles after the torrent's video file, in the download folder
                    j.path = if (j.subsFor.endsWith("/")) File(j.subsFor, File(fs.filePath(j.fileIdx)).name).absolutePath else j.subsFor
                    j.size = j.extras.sumOf { fs.fileSize(it) }
                } else {
                    j.path = File(j.dir, fs.filePath(j.fileIdx)).absolutePath
                    j.size = fs.fileSize(j.fileIdx)
                    j.name = File(fs.filePath(j.fileIdx)).nameWithoutExtension
                }
                j.prioSet = true
                if (j.subsOnly && j.extras.isEmpty()) {
                    j.state = "error"
                    j.err = "This torrent has no separate subtitle files (subtitles may be embedded in the video)."
                }
            }
        }
        val wanted = active.filter { it.state == "active" }.flatMap { (if (it.subsOnly) emptyList() else listOf(it.fileIdx)) + it.extras }.toSet()
        if (lastWanted[hash] != wanted) {
            if (!streaming) {
                for (i in 0 until fs.numFiles()) h.filePriority(i, if (i in wanted) Priority.DEFAULT else Priority.IGNORE)
            } else for (i in wanted) h.filePriority(i, Priority.DEFAULT)
            lastWanted[hash] = wanted
        }
        h.resume()
        val prog = try {
            h.fileProgress()
        } catch (e: Throwable) {
            null
        }
        for (j in active) {
            if (j.state != "active") continue
            var subsDone = j.extras.all { (prog?.getOrNull(it) ?: 0L) >= fs.fileSize(it) }
            val d = if (j.subsOnly) j.extras.sumOf { prog?.getOrNull(it) ?: 0L } else prog?.getOrNull(j.fileIdx) ?: 0L
            if (d != j.lastDone) {
                j.lastDone = d
                j.lastChange = now
            }
            j.done = d
            // subtitle files are tiny: if the last bit is stuck for a minute, keep the complete ones
            if (j.subsOnly && j.size > 0 && d >= j.size * 9 / 10 && now - j.lastChange > 60_000) subsDone = true
            if (j.size > 0 && (d >= j.size || (j.subsOnly && subsDone)) && subsDone) {
                j.state = "done"
                j.rate = 0
                placeSubs(j, fs, prog, try { h.savePath() } catch (e: Throwable) { j.dir })
                if (j.extras.isEmpty() && !j.subsOnly) SubBind.autoFetch(ctx, j)
                try {
                    android.media.MediaScannerConnection.scanFile(ctx, arrayOf(j.path), null, null)
                } catch (e: Exception) {
                }
            }
        }
        if (jobs.none { it.state == "active" || it.state == "paused" } && !streaming) {
            // everything finished: take the torrent out of the session so it does not seed
            s.remove(h)
            lastWanted.remove(hash)
            return false
        }
        return true
    }

    private val SUB_EXT = setOf("srt", "ass", "ssa", "vtt", "sub", "idx")

    /** Subtitle files in the torrent that go with video file [v]. */
    private fun subtitleFiles(fs: org.libtorrent4j.FileStorage, v: Int): List<Int> {
        val subs = (0 until fs.numFiles()).filter { fs.filePath(it).substringAfterLast('.', "").lowercase() in SUB_EXT }
        if (subs.isEmpty()) return emptyList()
        val videos = (0 until fs.numFiles()).count { fs.filePath(it).substringAfterLast('.', "").lowercase() in Library.VIDEO_EXT }
        if (videos <= 1) return subs
        val base = File(fs.filePath(v)).nameWithoutExtension.lowercase()
        val ep = Regex("s\\d{1,2}e\\d{1,3}", RegexOption.IGNORE_CASE).find(base)?.value?.lowercase()
        return subs.filter {
            val p = fs.filePath(it).lowercase()
            p.contains(base) || (ep != null && p.contains(ep))
        }
    }

    /** Puts the torrent's subtitle files next to the video, named after it, so the player finds them. */
    private fun placeSubs(j: Job, fs: org.libtorrent4j.FileStorage, prog: LongArray?, base: String) {
        val video = File(j.path)
        val dir = video.parentFile ?: return
        val used = HashSet<String>()
        val placed = ArrayList<String>()
        for (e in j.extras) {
            try {
                // the torrent is shared by every job of the same hash: its files are in the folder it was added with
                var src = File(base, fs.filePath(e))
                if (!src.isFile) src = File(j.dir, fs.filePath(e))
                if (!src.isFile || (prog?.getOrNull(e) ?: 0L) < fs.fileSize(e)) continue
                val own = src.absolutePath.startsWith(File(j.dir).absolutePath)
                var label = src.nameWithoutExtension.replace(video.nameWithoutExtension, "").trim('.', '_', ' ', '-')
                if (label.isEmpty()) label = src.parentFile?.name ?: "sub"
                var dest = File(dir, "${video.nameWithoutExtension}.$label.${src.extension}")
                if (dest != src && dest.isFile && dest.length() == src.length()) {
                    // already saved earlier: keep that one, no duplicate
                    placed.add(dest.absolutePath)
                    if (own) src.delete()
                    continue
                }
                var k = 2
                while ((dest.exists() && dest != src) || !used.add(dest.name)) dest = File(dir, "${video.nameWithoutExtension}.$label.$k.${src.extension}").also { k++ }
                if (dest != src) {
                    // a file that belongs to another job's torrent folder is copied, not moved
                    if (!own || !src.renameTo(dest)) {
                        src.copyTo(dest, true)
                        if (own) src.delete()
                    }
                }
                placed.add(dest.absolutePath)
            } catch (e: Exception) {
            }
        }
        j.placed = placed
    }

    /** Subtitle files of a torrent whose video was not downloaded here: saved in the download folder, named after the video. */
    fun addSubsOnlyTorrent(ctx: Context, hash: String, fileIdx: Int, trackers: List<String>, name: String, meta: String, picks: List<Int>? = null): String {
        val dir = File(ctx.cacheDir, "subdl").also { it.mkdirs() }
        list().add(
            Job(
                "s" + System.nanoTime(), "torrent", "$name (subtitles)", hash.lowercase(), fileIdx, trackers, dir.absolutePath,
                meta = meta, subsOnly = true, subsFor = folder(ctx).absolutePath + "/"
            ).also { it.subPick = picks }
        )
        save()
        startService(ctx)
        return "Getting the subtitle files inside this torrent (small, quick).\nThey are saved in ${folder(ctx).absolutePath}, named after the video.\n\nSee progress in Add-ons → Downloads."
    }

    /** Fetch only the subtitle files of an already downloaded torrent video. */
    fun addSubsOnly(ctx: Context, j: Job, picks: List<Int>? = null): String {
        val dir = File(ctx.cacheDir, "subdl").also { it.mkdirs() }
        list().add(
            Job(
                "s" + System.nanoTime(), "torrent", j.name + " (subtitles)", j.hash, j.fileIdx, j.trackers, dir.absolutePath,
                url = j.url, meta = j.meta, subsOnly = true, subsFor = j.path
            ).also { it.subPick = picks }
        )
        save()
        startService(ctx)
        return "Getting the subtitle files of this torrent. They are saved next to the video."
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
            .setContentTitle("Shadow Kodi downloads")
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
        return if (Prefs.dlKeepAlive) START_STICKY else START_NOT_STICKY
    }

    /** App swiped away: with "Keep downloads running" off, stop; jobs stay saved and resume when the app is opened. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!Prefs.dlKeepAlive) {
            running = false
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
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
        out.add(Entry("Storage & free space", "Move downloads and the torrent cache to a USB drive / SD card") { act.push(storageScreen(act)) })
        AutoSubs.load(act)
        if (AutoSubs.jobs.isNotEmpty()) {
            val act0 = AutoSubs.active()
            val run = act0.firstOrNull { it.state == "running" }
            out.add(
                Entry(
                    title = "📁 Auto-generated subtitles",
                    sub = when {
                        run != null -> "Making: ${run.title} · ${run.pct}%" + (if (act0.size > 1) " · ${act0.size - 1} waiting" else "")
                        else -> "${AutoSubs.jobs.size} item(s) · nothing running"
                    },
                    right = run?.let { "${it.pct}%" } ?: "",
                    progress = (run?.pct ?: 0) / 100f
                ) { act.push(autoSubsScreen(act)) }
            )
        }
        val fixed = out.size
        out.addAll(RemoteJobs.entries(act) { self?.reload() })
        for (j in Downloads.list().reversed()) {
            val pct = if (j.size > 0) (j.done * 100 / j.size).toInt() else 0
            if (j.subsOnly) {
                val vid = File(j.path)
                val langs = j.placed.map { File(it).nameWithoutExtension.removePrefix(vid.nameWithoutExtension).trim('.') }
                out.add(
                    Entry(
                        title = "Subtitles · " + vid.nameWithoutExtension,
                        sub = when (j.state) {
                            "done" -> "${j.placed.size} subtitle files (.srt) saved next to the video · " + langs.take(6).joinToString(", ") +
                                (if (langs.size > 6) "…" else "")
                            "error" -> "Failed · ${j.err}"
                            "paused" -> "Paused · $pct%"
                            else -> "Getting subtitle files… $pct%"
                        },
                        right = if (j.state == "active") "$pct%" else "",
                        progress = if (j.size > 0) j.done.toFloat() / j.size else 0f,
                        menu = {
                            val l = ArrayList<Pair<String, () -> Unit>>()
                            if (vid.isFile) l.add("Play the video (subtitles are in the Subtitles menu)" to { act.playPaths(listOf(vid.absolutePath), 0) })
                            if (j.placed.isNotEmpty()) l.add("Show subtitle files" to {
                                act.overlay.showMessage("Subtitle files", "Folder: ${vid.parent}\n\n" + j.placed.joinToString("\n") { File(it).name })
                            })
                            if (j.state != "done") l.add("Restart" to { Downloads.restart(act, j); self?.reload() })
                            l.add("Remove from list (keep subtitles)" to { Downloads.remove(act, j, false); self?.reload() })
                            if (j.placed.isNotEmpty()) l.add("Delete these subtitle files" to {
                                for (f in j.placed) File(f).delete()
                                Downloads.remove(act, j, false)
                                self?.reload()
                            })
                            l
                        }
                    ) {
                        if (vid.isFile && j.state == "done") act.playPaths(listOf(vid.absolutePath), 0) else act.showContext()
                    }
                )
                continue
            }
            val sub = when (j.state) {
                "done" -> "Done · ${if (j.hls) Downloads.gb(File(j.path).length()) else Downloads.gb(j.size)} · ${j.path}"
                "paused" -> if (j.hls) "Paused · $pct% · part ${j.done} / ${j.size}" else "Paused · $pct% · ${Downloads.gb(j.done)} / ${Downloads.gb(j.size)}"
                "error" -> "Failed · ${j.err}"
                else -> if (j.kind == "torrent" && !j.prioSet && j.size == 0L) "Finding peers… · seeds ${j.seeds} · peers ${j.peers}"
                else if (j.hls) "$pct% · part ${j.done} / ${j.size} · ${j.rate / 1000} KB/s" + Downloads.eta(j)
                else if (j.kind == "http" && j.size == 0L) "Starting… · ${Downloads.gb(j.done)}"
                else "$pct% · ${Downloads.gb(j.done)} / ${Downloads.gb(j.size)}" +
                    (if (j.kind == "torrent") " · ${j.rate / 1000} KB/s · ${j.seeds} seeds" else " · ${j.rate / 1000} KB/s") + Downloads.eta(j)
            }
            val playable = j.path.isNotEmpty() && File(j.path).exists()
            out.add(
                Entry(
                    title = j.name, sub = sub, right = if (j.state == "active") "$pct%" else "",
                    progress = if (j.size > 0) j.done.toFloat() / j.size else 0f,
                    menu = {
                        val l = ArrayList<Pair<String, () -> Unit>>()
                        if (playable) l.add("Play" to { act.playPaths(listOf(j.path), 0) })
                        if (j.path.isNotEmpty() && j.state == "done" && !j.subsOnly) {
                            l.add("Open file directory" to {
                                val dir = Downloads.containingDir(j)
                                if (dir == null) act.overlay.showMessage("Folder", "The folder is gone:\n${File(j.path).parent}")
                                else act.push(ListScreen(act, dir.name) { videoEntries(act, MediaDirs.videos(dir.absolutePath), false) }.enableDetail())
                            })
                            l.add("Show in Files app" to {
                                val dir = Downloads.containingDir(j)
                                val e = if (dir == null) "The folder is gone:\n${File(j.path).parent}" else Downloads.showInFiles(act, dir)
                                if (e != null) act.overlay.showMessage("Folder", e)
                            })
                        }
                        if (j.state == "done" && !playable && !j.subsOnly) l.add("Find the file again" to {
                            act.runBusy("Looking for the file…", { Downloads.relocate(act, j) }) {
                                act.overlay.showMessage(
                                    "Find the file",
                                    if (File(j.path).exists()) "Found it:\n${j.path}" else "The video is not in ${j.dir} or your save folder any more (it may have been moved or deleted)."
                                )
                                self?.reload()
                            }
                        })
                        if (playable) l.add("Play with VLC (built-in)" to { EngineOnce.set(); act.playPaths(listOf(j.path), 0) })
                        if (j.state == "active" && j.kind != "url") l.add("Pause" to { Downloads.pause(act, j); self?.reload() })
                        if (j.state == "paused" || (j.state == "error" && j.kind != "url")) l.add("Resume" to { Downloads.resume(act, j); self?.reload() })
                        if (j.state == "error" || j.state == "paused" || j.state == "active") l.add("Restart download (from zero)" to {
                            Downloads.restart(act, j); self?.reload()
                        })
                        if (j.kind == "torrent" && !j.subsOnly && j.subList.isNotEmpty() && (j.state == "active" || j.state == "paused")) {
                            l.add("Choose subtitles (${j.subList.size} in this torrent)" to {
                                pickTorrentSubs(act, j.subList, j.subPick, "Download the chosen subtitles") { picks ->
                                    Downloads.setSubPick(act, j, picks)
                                    self?.reload()
                                }
                            })
                        }
                        if (j.state == "done" && playable && j.kind == "torrent" && !j.subsOnly) {
                            l.add("Download subtitles only (choose from this torrent)" to {
                                if (j.subList.isEmpty()) {
                                    act.overlay.showMessage("Subtitles", Downloads.addSubsOnly(act, j))
                                    self?.reload()
                                } else pickTorrentSubs(act, j.subList, j.subPick, "Download the chosen subtitles") { picks ->
                                    act.overlay.showMessage("Subtitles", Downloads.addSubsOnly(act, j, picks))
                                    self?.reload()
                                }
                            })
                        }
                        if (j.state == "done" && playable && !j.subsOnly) {
                            l.add("Rename" to {
                                act.promptText("New name", j.name) { n ->
                                    val e = Downloads.rename(j, n)
                                    if (e != null) act.overlay.showMessage("Rename", e)
                                    self?.reload()
                                }
                            })
                            l.add("Send to folder / SD card…" to {
                                Storage.choose(act, "Send \"${j.name}\" to", "Download") { dir ->
                                    if (dir.isEmpty()) return@choose
                                    var e: String? = null
                                    act.runBusy("Moving…", { File(dir).mkdirs(); e = Downloads.move(j, dir) }) {
                                        act.overlay.showMessage("Send to folder", e ?: "Moved to:\n$dir")
                                        self?.reload()
                                    }
                                }
                            })
                        }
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
                    if (j.state == "done" && !j.subsOnly && !playable) {
                        // the file is not at the saved place: look for it before giving up
                        act.runBusy("Looking for the file…", { Downloads.relocate(act, j) }) {
                            if (File(j.path).exists()) {
                                self?.reload()
                                act.playPaths(listOf(j.path), 0)
                            } else act.overlay.showMessage("File not found", "The video is not at:\n${j.path}\n\nHold this item and choose \"Open file directory\" to look for it.")
                        }
                    } else if (playable && j.state == "done") act.playPaths(listOf(j.path), 0)
                    else act.showContext()
                }
            )
        }
        if (out.size == fixed) out.add(Entry("No downloads yet", "Long-press a torrent stream (or press Menu) and choose Download") {})
        out
    }
    self = s
    val tick = object : Runnable {
        override fun run() {
            if (act.current() === s && !act.overlay.isOpen && (Downloads.list().any { it.state == "active" } || AutoSubs.active().isNotEmpty())) s.reload()
            if (act.current() === s) {
                RemoteJobs.refresh(act) { if (act.current() === s && !act.overlay.isOpen) s.reload() }
                act.ui.postDelayed(this, 2000)
            }
        }
    }
    s.onShown = {
        RemoteJobs.refresh(act) { if (act.current() === s) s.reload() }
        act.ui.postDelayed(tick, 2000)
    }
    return s
}


/** Downloads → Auto-generated subtitles: every AI subtitle job with its progress. */
fun autoSubsScreen(act: MainActivity): ListScreen {
    var self: ListScreen? = null
    val s = ListScreen(act, "Auto-generated subtitles") {
        AutoSubs.load(act)
        val out = ArrayList<Entry>()
        val list = AutoSubs.jobs.toList()
        // running first, then waiting, then the rest newest first
        val order = list.filter { it.state == "running" } + list.filter { it.state == "queued" } +
            list.filter { it.state != "running" && it.state != "queued" }.reversed()
        val lang: (AutoSubs.Job) -> String = { j ->
            if (j.translate) "→ English" else AutoSubs.LANGS.firstOrNull { it.first == j.lang }?.second ?: j.lang
        }
        for (j in order) {
            val local = j.src.startsWith("/")
            val sub = when (j.state) {
                "running" -> "Making subtitles… ${j.pct}% · ${j.lines} lines · ${lang(j)} · ${j.model.id}" + (if (j.speed > 0) " · %.1fx speed".format(j.speed) else "")
                "queued" -> "Waiting in queue · ${lang(j)} · ${j.model.id}"
                "done" -> "Done ✔ · ${j.lines} lines · ${j.out.name}"
                "cancelled" -> "Stopped at ${j.pct}% · ${j.lines} lines kept · you can continue"
                "stopped" -> "Interrupted at ${j.pct}% (the app was closed) · ${j.lines} lines kept · Continue to finish"
                else -> "Failed · ${j.error ?: ""}" + (if (AutoSubs.canResume(j)) " · ${j.lines} lines kept · you can continue" else "")
            }
            val menu: () -> List<Pair<String, () -> Unit>> = {
                val l = ArrayList<Pair<String, () -> Unit>>()
                if (local && File(j.src).isFile) l.add("Play the video (AI subtitles in the Subtitles menu)" to { act.playPaths(listOf(j.src), 0) })
                if (!j.done) l.add("Stop" to { AutoSubs.cancel(act, j); self?.reload() })
                if (AutoSubs.canResume(j) && (!local || File(j.src).isFile)) l.add("Continue from ${j.resumeMs / 60000}:${"%02d".format((j.resumeMs / 1000) % 60)} (keeps ${j.lines} lines)" to { AutoSubs.resume(act, j); self?.reload() })
                if (j.done && j.state != "done" && (!local || File(j.src).isFile)) l.add("Restart from the beginning" to { AutoSubs.restart(act, j); self?.reload() })
                l.add("Show where the file is" to {
                    act.overlay.showMessage("Subtitle file", "${j.out.absolutePath}\n\n" + (if (j.out.isFile) "${j.out.length() / 1024} KB" else "Not written yet"))
                })
                l.add("Remove from list (keep subtitle file)" to { AutoSubs.remove(act, j, false); self?.reload() })
                l.add("Remove and delete the subtitle file" to { AutoSubs.remove(act, j, true); self?.reload() })
                l
            }
            out.add(
                Entry(
                    title = j.title.ifEmpty { j.out.nameWithoutExtension },
                    sub = sub,
                    right = when (j.state) {
                        "running" -> "${j.pct}%"
                        "queued" -> "waiting"
                        "done" -> "✔"
                        else -> ""
                    },
                    progress = if (j.state == "running" || j.state == "cancelled" || j.state == "stopped") j.pct / 100f else 0f,
                    menu = menu
                ) {
                    val items = menu()
                    act.overlay.showChoice(j.title.ifEmpty { j.out.name }, items.map { it.first }, 0) { i -> items[i].second() }
                }
            )
        }
        if (out.isEmpty()) out.add(Entry("Nothing here yet", "In the player: Subtitles → Generate subtitles from audio (AI)") {})
        out
    }
    self = s
    val tick = object : Runnable {
        override fun run() {
            if (act.current() === s && !act.overlay.isOpen && AutoSubs.active().isNotEmpty()) s.reload()
            if (act.current() === s) act.ui.postDelayed(this, 2000)
        }
    }
    s.onShown = { act.ui.postDelayed(tick, 2000) }
    return s
}


/** After a restart of the device: with "Keep downloads running" on, unfinished downloads continue by themselves. */
class BootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        try {
            if (Prefs.dlKeepAlive) Downloads.startService(ctx)
        } catch (e: Throwable) {
            ErrLog.append(ctx, "[download] boot start: $e")
        }
    }
}
