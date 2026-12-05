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
        var dmId: Long = -1, var err: String = ""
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
                        o.optString("path"), o.optLong("size"), o.optLong("done"), o.optLong("dm", -1), o.optString("err")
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

    fun startService(ctx: Context) {
        if (list().none { it.kind == "torrent" && it.state == "active" }) return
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
        if (j.kind != "torrent") return
        j.state = "paused"
        save()
        try {
            Torrents.session().find(Sha1Hash.parseHex(j.hash))?.let { if (it.isValid) it.pause() }
        } catch (e: Throwable) {
        }
    }

    fun resume(ctx: Context, j: Job) {
        if (j.kind != "torrent") return
        j.state = "active"
        j.err = ""
        save()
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
        } else if (j.state == "active" || deleteFile) {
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
        if (changed) save()
        return any || list().any { it.kind == "torrent" && it.state == "active" }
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
                        val act = Downloads.list().filter { it.kind == "torrent" && it.state == "active" }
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
                "done" -> "Done · ${Downloads.gb(j.size)} · ${j.path}"
                "paused" -> "Paused · $pct% · ${Downloads.gb(j.done)} / ${Downloads.gb(j.size)}"
                "error" -> "Failed · ${j.err}"
                else -> if (j.kind == "torrent" && !j.prioSet && j.size == 0L) "Finding peers… · seeds ${j.seeds} · peers ${j.peers}"
                else "$pct% · ${Downloads.gb(j.done)} / ${Downloads.gb(j.size)}" +
                    (if (j.kind == "torrent") " · ${j.rate / 1000} KB/s · ${j.seeds} seeds" else "")
            }
            val playable = j.path.isNotEmpty() && File(j.path).exists()
            out.add(
                Entry(
                    title = j.name, sub = sub, right = if (j.state == "active") "$pct%" else "",
                    progress = if (j.size > 0) j.done.toFloat() / j.size else 0f,
                    menu = {
                        val l = ArrayList<Pair<String, () -> Unit>>()
                        if (playable) l.add("Play" to { act.playPaths(listOf(j.path), 0) })
                        if (j.state == "active" && j.kind == "torrent") l.add("Pause" to { Downloads.pause(act, j); self?.reload() })
                        if (j.state == "paused" || (j.state == "error" && j.kind == "torrent")) l.add("Resume" to { Downloads.resume(act, j); self?.reload() })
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
