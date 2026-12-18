package com.elena.kodi

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.util.concurrent.Executors

class VideoItem(val path: String, val name: String, val size: Long, val modified: Long)

class SubSource(val label: String, val lang: String, val path: String?, val bytes: ByteArray?)

object Library {
    val VIDEO_EXT = setOf(
        "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "m4v", "ts", "mpg", "mpeg",
        "3gp", "m2ts", "mts", "vob", "ogv", "divx"
    )
    val SUB_EXT = setOf("srt", "vtt", "ass", "ssa")

    @Volatile var items: List<VideoItem> = emptyList()
    @Volatile var scanned = false
    @Volatile var scanning = false

    private val main = Handler(Looper.getMainLooper())
    private val waiting = ArrayList<() -> Unit>()

    fun roots(ctx: Context): List<File> {
        val out = LinkedHashSet<File>()
        out.add(Environment.getExternalStorageDirectory())
        for (f in ctx.getExternalFilesDirs(null)) {
            if (f == null) continue
            val p = f.absolutePath
            val i = p.indexOf("/Android/")
            if (i > 0) out.add(File(p.substring(0, i)))
        }
        return out.filter { it.exists() }
    }

    fun isVideo(f: File): Boolean = f.extension.lowercase() in VIDEO_EXT

    fun scan(ctx: Context, done: () -> Unit) {
        synchronized(waiting) {
            waiting.add(done)
            if (scanning) return
            scanning = true
        }
        val roots = roots(ctx)
        Thread {
            val list = ArrayList<VideoItem>()
            try {
                for (r in roots) {
                    r.walkTopDown()
                        .onEnter { d -> !d.name.startsWith(".") && !(d.name == "Android" && d.parentFile == r) }
                        .forEach { f ->
                            if (f.isFile && !f.name.startsWith(".") && isVideo(f)) {
                                list.add(VideoItem(f.absolutePath, f.name, f.length(), f.lastModified()))
                            }
                        }
                }
            } catch (e: Exception) {
                // ignore scan errors
            }
            items = list.distinctBy { it.path }
            scanned = true
            val cbs = synchronized(waiting) {
                scanning = false
                val c = ArrayList(waiting)
                waiting.clear()
                c
            }
            main.post { cbs.forEach { it() } }
        }.start()
    }

    fun findSubs(videoPath: String): List<SubSource> {
        if (videoPath.startsWith("http") || videoPath.startsWith("content:")) return emptyList()
        val v = File(videoPath)
        val dir = v.parentFile ?: return emptyList()
        val base = v.nameWithoutExtension
        val out = ArrayList<SubSource>()
        val dirs = listOf(dir, File(dir, "Subs"), File(dir, "Subtitles"), File(dir, "Sub"), File(dir, "subs"))
        val others = ArrayList<SubSource>()
        for (d in dirs) {
            val all = d.listFiles() ?: continue
            for (f in all) {
                if (!f.isFile || f.extension.lowercase() !in SUB_EXT || f.name.startsWith(base, ignoreCase = true)) continue
                others.add(SubSource("${f.name}", f.nameWithoutExtension.lowercase(), f.absolutePath, null))
            }
        }
        for (d in dirs) {
            val files = d.listFiles() ?: continue
            for (f in files.sortedBy { it.name.lowercase() }) {
                if (!f.isFile || f.extension.lowercase() !in SUB_EXT) continue
                if (!f.name.startsWith(base, ignoreCase = true)) continue
                var lab = f.nameWithoutExtension.substring(base.length).trim('.', '_', '-', ' ')
                if (lab.isEmpty()) lab = "Subtitle"
                out.add(SubSource("$lab (${f.extension.lowercase()})", lab.lowercase(), f.absolutePath, null))
            }
        }
        // Subtitles with a different name in the same folder (e.g. downloaded from a website) are listed too.
        if (others.size <= 30) out.addAll(others.sortedBy { it.label.lowercase() })
        return out
    }
}

object Thumbs {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val exec = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun peek(path: String, w: Int = 400): Bitmap? = cache.get(if (w == 400) path else "$path@$w")

    fun load(path: String, wanted: () -> Boolean, w: Int = 400, cb: (Bitmap?) -> Unit) {
        val ck = if (w == 400) path else "$path@$w"
        val isImg = path.startsWith("img:")
        if (!isImg && (path.startsWith("http") || path.startsWith("content:"))) return
        exec.execute {
            if (!wanted()) return@execute
            var bmp: Bitmap? = cache.get(ck)
            if (bmp == null && isImg) {
                try {
                    val src = path.substring(4)
                    // decode a reduced size: posters can be thousands of pixels wide and would fill the memory
                    fun opts(b: android.graphics.BitmapFactory.Options): android.graphics.BitmapFactory.Options {
                        var sample = 1
                        while (b.outWidth / (sample * 2) >= w * 2) sample *= 2
                        return android.graphics.BitmapFactory.Options().also { it.inSampleSize = sample }
                    }
                    val raw: Bitmap? = if (src.startsWith("file:")) {
                        val b = android.graphics.BitmapFactory.Options().also { it.inJustDecodeBounds = true }
                        android.graphics.BitmapFactory.decodeFile(src.substring(5), b)
                        android.graphics.BitmapFactory.decodeFile(src.substring(5), opts(b))
                    } else {
                        val c = java.net.URL(src).openConnection() as java.net.HttpURLConnection
                        c.connectTimeout = 10000
                        c.readTimeout = 15000
                        c.setRequestProperty("User-Agent", "Kodi/21.0 ElenaKodi")
                        val bytes = c.inputStream.use { it.readBytes() }
                        val b = android.graphics.BitmapFactory.Options().also { it.inJustDecodeBounds = true }
                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, b)
                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts(b))
                    }
                    if (raw != null) {
                        val tw = if (raw.width < w) raw.width else w
                        val h = (raw.height * tw / raw.width.toFloat()).toInt().coerceAtLeast(1)
                        val s = Bitmap.createScaledBitmap(raw, tw, h, true)
                        if (s !== raw) raw.recycle()
                        cache.put(ck, s)
                        bmp = s
                    }
                } catch (e: OutOfMemoryError) {
                    cache.evictAll()
                } catch (e: Exception) {
                    // no image
                }
            } else if (bmp == null) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(path)
                    val f = r.getFrameAtTime(5_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: r.getFrameAtTime(0)
                    if (f != null) {
                        val w = 320
                        val h = (f.height * w / f.width.toFloat()).toInt().coerceAtLeast(1)
                        val s = Bitmap.createScaledBitmap(f, w, h, true)
                        if (s !== f) f.recycle()
                        cache.put(path, s)
                        bmp = s
                    }
                } catch (e: Exception) {
                    // no thumbnail
                } finally {
                    try {
                        r.release()
                    } catch (e: Exception) {
                    }
                }
            }
            val result = bmp
            main.post { cb(result) }
        }
    }
}

fun fmtSize(b: Long): String {
    if (b < 1024) return "$b B"
    val kb = b / 1024.0
    if (kb < 1024) return String.format("%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format("%.1f MB", mb)
    return String.format("%.2f GB", mb / 1024.0)
}

fun fmtTime(ms: Long): String {
    val t = (ms.coerceAtLeast(0) / 1000)
    val h = t / 3600
    val m = (t % 3600) / 60
    val s = t % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
}
