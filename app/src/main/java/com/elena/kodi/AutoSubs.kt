package com.elena.kodi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.IBinder
import java.io.File
import java.nio.ByteOrder

/** whisper.cpp (on-device speech recognition). */
object Whisper {
    private var loaded: Boolean? = null

    fun available(): Boolean {
        loaded?.let { return it }
        loaded = try {
            System.loadLibrary("elenawhisper")
            true
        } catch (e: Throwable) {
            false
        }
        return loaded!!
    }

    @JvmStatic external fun nInit(path: String): Long
    @JvmStatic external fun nFree(ctx: Long)
    @JvmStatic external fun nTranscribe(ctx: Long, pcm: FloatArray, lang: String, translate: Boolean, threads: Int): ByteArray
}

/**
 * "Generate subtitles from audio": decodes the audio track, cuts it into 30 s pieces at 16 kHz mono and
 * lets Whisper write the text. The .srt grows while it runs, so the player can show it as it comes.
 */
object AutoSubs {
    class Model(val id: String, val label: String, val file: String, val mb: Int)

    val MODELS = listOf(
        Model("tiny", "Fast (tiny, 31 MB) — OK for clear speech", "ggml-tiny-q5_1.bin", 31),
        Model("base", "Better (base, 57 MB) — recommended", "ggml-base-q5_1.bin", 57),
        Model("small", "Best (small, 181 MB) — slow on phones", "ggml-small-q5_1.bin", 181)
    )

    /** code for Whisper → label */
    val LANGS = listOf(
        "auto" to "Auto-detect language", "en" to "English", "ms" to "Malay", "id" to "Indonesian", "zh" to "Chinese",
        "ja" to "Japanese", "ko" to "Korean", "hi" to "Hindi", "th" to "Thai", "ar" to "Arabic", "es" to "Spanish",
        "fr" to "French", "de" to "German", "ru" to "Russian", "pt" to "Portuguese", "it" to "Italian", "tr" to "Turkish",
        "vi" to "Vietnamese", "ta" to "Tamil"
    )

    class Job(val src: String, val out: File, val lang: String, val translate: Boolean, val model: Model) {
        @Volatile var pct = 0
        @Volatile var status = "Starting…"
        @Volatile var done = false
        @Volatile var error: String? = null
        @Volatile var cancel = false
        @Volatile var lines = 0
        @Volatile var processedMs = 0L
        /** how many seconds of video were done per second of work (1.0 = real time) */
        @Volatile var speed = 0.0
        /** Audio position (ms) up to which the subtitle file is complete: a stopped job continues from here. */
        @Volatile var resumeMs = 0L
        /** queued, running, done, error, cancelled, stopped */
        @Volatile var state = "queued"
        var title = ""

        fun toJson(): org.json.JSONObject = org.json.JSONObject().put("src", src).put("out", out.absolutePath).put("lang", lang)
            .put("tr", translate).put("model", model.id).put("pct", pct).put("lines", lines).put("state", state).put("resume", resumeMs)
            .put("err", error ?: "").put("title", title)
    }

    /** The job being worked on right now. */
    @Volatile var job: Job? = null

    /** Every job (queue + history), newest last. Kept in a file so finished ones still show after a restart. */
    val jobs = java.util.concurrent.CopyOnWriteArrayList<Job>()
    private var loaded = false

    private fun store(ctx: Context) = File(ctx.filesDir, "autosubs.json")

    @Synchronized fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        try {
            val a = org.json.JSONArray(store(ctx).readText())
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val m = MODELS.firstOrNull { it.id == o.optString("model") } ?: MODELS[1]
                val j = Job(o.getString("src"), File(o.getString("out")), o.optString("lang", "auto"), o.optBoolean("tr"), m)
                j.pct = o.optInt("pct")
                j.lines = o.optInt("lines")
                j.resumeMs = o.optLong("resume")
                j.title = o.optString("title")
                j.error = o.optString("err").ifEmpty { null }
                // the app was closed while it was working: it can be continued from resumeMs
                j.state = o.optString("state").let { if (it == "running" || it == "queued") "stopped" else it }
                j.done = true
                jobs.add(j)
            }
        } catch (e: Exception) {
        }
    }

    @Synchronized fun save(ctx: Context) {
        try {
            val a = org.json.JSONArray()
            for (j in jobs.toList().takeLast(50)) a.put(j.toJson())
            store(ctx).writeText(a.toString())
        } catch (e: Exception) {
        }
    }

    fun active(): List<Job> = jobs.filter { it.state == "queued" || it.state == "running" }

    fun cancel(ctx: Context, j: Job) {
        j.cancel = true
        if (j.state == "queued") {
            j.state = "cancelled"
            j.error = "Cancelled"
            j.done = true
        }
        save(ctx)
    }

    fun remove(ctx: Context, j: Job, deleteFile: Boolean) {
        if (!j.done) cancel(ctx, j)
        jobs.remove(j)
        if (deleteFile) j.out.delete()
        save(ctx)
    }

    /** Same settings, from the beginning. */
    fun restart(ctx: Context, j: Job) {
        jobs.remove(j)
        val n = Job(j.src, j.out, j.lang, j.translate, j.model)
        n.title = j.title
        start(ctx, n)
    }

    /** Continue from where it stopped (the finished part of the subtitle file is kept). */
    fun resume(ctx: Context, j: Job) {
        jobs.remove(j)
        val n = Job(j.src, j.out, j.lang, j.translate, j.model)
        n.title = j.title
        n.resumeMs = j.resumeMs
        n.lines = j.lines
        n.pct = j.pct
        start(ctx, n)
    }

    fun canResume(j: Job) = j.done && j.state != "done" && j.resumeMs > 0 && j.out.isFile

    fun modelFile(ctx: Context, m: Model) = File(File(ctx.filesDir, "whisper").also { it.mkdirs() }, m.file)

    fun hasModel(ctx: Context, m: Model): Boolean = modelFile(ctx, m).let { it.isFile && it.length() > m.mb * 900_000L }

    /** Downloads a model from Hugging Face (ggml-org/whisper.cpp). */
    fun downloadModel(ctx: Context, m: Model, progress: (Int) -> Unit, cancelled: () -> Boolean): String? {
        val f = modelFile(ctx, m)
        val tmp = File(f.absolutePath + ".part")
        return try {
            val req = okhttp3.Request.Builder().url("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/${m.file}").build()
            Http.client.newBuilder().readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build().newCall(req).execute().use { r ->
                if (!r.isSuccessful) return "Download failed (HTTP ${r.code})"
                val total = r.body!!.contentLength()
                var got = 0L
                r.body!!.byteStream().use { i ->
                    tmp.outputStream().use { o ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            if (cancelled()) return "Cancelled"
                            val n = i.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            got += n
                            if (total > 0) progress((got * 100 / total).toInt())
                        }
                    }
                }
            }
            if (!tmp.renameTo(f)) "Could not save the model" else null
        } catch (e: Exception) {
            tmp.delete()
            "Download failed: ${e.message}"
        }
    }

    fun start(ctx: Context, j: Job) {
        load(ctx)
        // the same video again: replace its old entry
        jobs.filter { it.src == j.src && it.out.absolutePath == j.out.absolutePath && it.done }.forEach { jobs.remove(it) }
        j.state = "queued"
        jobs.add(j)
        save(ctx)
        val i = Intent(ctx, AutoSubsService::class.java)
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
    }

    private fun ts(ms: Long): String =
        String.format("%02d:%02d:%02d,%03d", ms / 3600000, (ms / 60000) % 60, (ms / 1000) % 60, ms % 1000)

    /** Whisper often "hears" these in music or silence. */
    private val JUNK = Regex(
        "^[\\s.…♪♫*\\-]*$|^\\(.*\\)$|^\\[.*\\]$|thank(s| you) for watching|subscribe|subtitles by|amara\\.org",
        RegexOption.IGNORE_CASE
    )

    /**
     * Threads for Whisper. Phones mix fast and slow cores, and one slow core makes every step wait for it,
     * so only the fast ones are used (the cores whose top speed is close to the best core's).
     */
    private fun fastCores(): Int {
        val all = Runtime.getRuntime().availableProcessors()
        try {
            val f = (0 until all).mapNotNull {
                File("/sys/devices/system/cpu/cpu$it/cpufreq/cpuinfo_max_freq").takeIf { x -> x.canRead() }?.readText()?.trim()?.toLongOrNull()
            }
            if (f.size == all && f.isNotEmpty()) {
                val top = f.max()
                val n = f.count { it >= top * 0.75 }
                return n.coerceIn(2, 6)
            }
        } catch (e: Exception) {
        }
        return all.coerceIn(2, 4)
    }

    fun cloudOn(): Boolean = Prefs.aiCloud && Prefs.groqKey.isNotBlank()

    private fun wav(chunk: FloatArray): ByteArray {
        val n = chunk.size
        val bb = java.nio.ByteBuffer.allocate(44 + n * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVE".toByteArray()).put("fmt ".toByteArray())
        bb.putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
        bb.put("data".toByteArray()).putInt(n * 2)
        for (v in chunk) bb.putShort((v.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        return bb.array()
    }

    /** One audio piece to Groq's Whisper. Returns the "segments" array. Waits and retries when Groq says "slow down". */
    private fun groq(key: String, audio: ByteArray, lang: String, translate: Boolean, cancelled: () -> Boolean): org.json.JSONArray {
        val boundary = "----elena" + System.nanoTime()
        fun field(o: java.io.OutputStream, n: String, v: String) {
            o.write("--$boundary\r\nContent-Disposition: form-data; name=\"$n\"\r\n\r\n$v\r\n".toByteArray())
        }
        var attempt = 0
        while (true) {
            if (cancelled()) throw Exception("Cancelled")
            val c = java.net.URL("https://api.groq.com/openai/v1/audio/" + (if (translate) "translations" else "transcriptions")).openConnection() as java.net.HttpURLConnection
            try {
                c.requestMethod = "POST"
                c.doOutput = true
                c.connectTimeout = 20000
                c.readTimeout = 180000
                c.setRequestProperty("Authorization", "Bearer $key")
                c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                c.setFixedLengthStreamingMode(-1)
                c.outputStream.use { o ->
                    field(o, "model", if (translate) "whisper-large-v3" else "whisper-large-v3-turbo")
                    field(o, "response_format", "verbose_json")
                    field(o, "temperature", "0")
                    if (!translate && lang != "auto") field(o, "language", lang)
                    o.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.wav\"\r\nContent-Type: audio/wav\r\n\r\n".toByteArray())
                    o.write(audio)
                    o.write("\r\n--$boundary--\r\n".toByteArray())
                }
                val code = c.responseCode
                if (code == 200) {
                    val body = c.inputStream.bufferedReader().readText()
                    return org.json.JSONObject(body).optJSONArray("segments") ?: org.json.JSONArray()
                }
                val err = (c.errorStream ?: c.inputStream).bufferedReader().readText().take(300)
                if (code == 401) throw Exception("Groq says the API key is wrong. Check it in Kodi Settings → Player.")
                if ((code == 429 || code >= 500) && attempt < 5) {
                    attempt++
                    val wait = (c.getHeaderField("retry-after")?.toDoubleOrNull() ?: (10.0 * attempt)).coerceIn(3.0, 90.0)
                    var w = 0
                    while (w < wait * 10 && !cancelled()) {
                        Thread.sleep(100)
                        w++
                    }
                    continue
                }
                throw Exception("Groq error $code: $err")
            } finally {
                c.disconnect()
            }
        }
    }

    /** Cloud mode: 5-minute audio pieces go to Groq (fast Whisper large). Needs internet and the user's own Groq key. */
    private fun runCloud(ctx: Context, j: Job) {
        val key = Prefs.groqKey.trim()
        val srt = StringBuilder()
        var n = 0
        var lastText = ""
        var from = 0L
        val t0wall = System.currentTimeMillis()
        try {
            j.out.parentFile?.mkdirs()
            if (j.resumeMs > 0 && j.out.isFile) {
                val old = j.out.readText()
                srt.append(old.trimEnd()).append("\n\n")
                n = old.split("\n\n").count { it.isNotBlank() }
                j.lines = n
                from = j.resumeMs
            } else j.resumeMs = 0
            decode(j, from, 300, { chunk, startMs ->
                if (j.cancel) return@decode false
                j.status = "Cloud: sending audio…"
                var e = 0.0
                for (v in chunk) e += v * v
                val rms = Math.sqrt(e / chunk.size.coerceAtLeast(1))
                if (rms > 0.002) {
                    val segs = groq(key, wav(chunk), j.lang, j.translate) { j.cancel }
                    for (i in 0 until segs.length()) {
                        val o = segs.getJSONObject(i)
                        val text = o.optString("text").trim()
                        if (o.optDouble("no_speech_prob", 0.0) > 0.6) continue
                        if (text.isEmpty() || JUNK.containsMatchIn(text) || text == lastText) continue
                        val t0 = startMs + (o.optDouble("start") * 1000).toLong()
                        val t1 = (startMs + (o.optDouble("end") * 1000).toLong()).coerceAtLeast(t0 + 500)
                        lastText = text
                        n++
                        srt.append(n).append('\n').append(ts(t0)).append(" --> ").append(ts(t1)).append('\n').append(text).append("\n\n")
                    }
                    j.out.writeText(srt.toString())
                    j.lines = n
                }
                j.processedMs = startMs + chunk.size / 16L
                j.resumeMs = j.processedMs
                val took = System.currentTimeMillis() - t0wall
                if (took > 3000) j.speed = (j.processedMs - from).toDouble() / took
                save(ctx)
                true
            })
            if (j.speed > 0) ErrLog.append(ctx, "[autosubs] cloud (Groq): %.2fx real time".format(j.speed))
            if (j.cancel) j.error = "Cancelled"
        } catch (e: Throwable) {
            j.error = e.message ?: e.toString()
            ErrLog.append(ctx, "[autosubs] cloud ${j.src}: " + (e.message ?: e.toString()))
        }
    }

    fun run(ctx: Context, j: Job) {
        if (cloudOn()) {
            runCloud(ctx, j)
            return
        }
        if (!Whisper.available()) {
            j.error = "Speech engine is missing in this build."
            return
        }
        val model = Whisper.nInit(modelFile(ctx, j.model).absolutePath)
        if (model == 0L) {
            j.error = "Could not load the speech model (try downloading it again)."
            modelFile(ctx, j.model).delete()
            return
        }
        val threads = fastCores()
        val srt = StringBuilder()
        var n = 0
        var lastText = ""
        var from = 0L
        val t0wall = System.currentTimeMillis()
        try {
            j.out.parentFile?.mkdirs()
            if (j.resumeMs > 0 && j.out.isFile) {
                // continue: keep what is already written
                val old = j.out.readText()
                srt.append(old.trimEnd()).append("\n\n")
                n = old.split("\n\n").count { it.isNotBlank() }
                j.lines = n
                from = j.resumeMs
            } else j.resumeMs = 0
            decode(j, from, 30, { chunk, startMs ->
                if (j.cancel) return@decode false
                // skip near-silent pieces (Whisper invents text there)
                var e = 0.0
                for (v in chunk) e += v * v
                val rms = Math.sqrt(e / chunk.size.coerceAtLeast(1))
                if (rms > 0.004) {
                    val txt = String(Whisper.nTranscribe(model, chunk, j.lang, j.translate, threads), Charsets.UTF_8)
                    for (line in txt.lines()) {
                        if (line.isEmpty() || line.startsWith("#lang")) continue
                        val p = line.split('\t')
                        if (p.size < 3) continue
                        val t0 = (p[0].toLongOrNull() ?: continue) + startMs
                        val t1 = ((p[1].toLongOrNull() ?: continue) + startMs).coerceAtLeast(t0 + 500)
                        val text = p[2].trim()
                        if (text.isEmpty() || JUNK.containsMatchIn(text) || text == lastText) continue
                        lastText = text
                        n++
                        srt.append(n).append('\n').append(ts(t0)).append(" --> ").append(ts(t1)).append('\n').append(text).append("\n\n")
                    }
                    j.out.writeText(srt.toString())
                    j.lines = n
                }
                j.processedMs = startMs + chunk.size / 16L
                j.resumeMs = j.processedMs
                val took = System.currentTimeMillis() - t0wall
                if (took > 3000) j.speed = (j.processedMs - from).toDouble() / took
                save(ctx)
                true
            })
            if (j.speed > 0) ErrLog.append(ctx, "[autosubs] ${j.model.id}, $threads threads: %.2fx real time".format(j.speed))
            if (j.cancel) j.error = "Cancelled"
        } catch (e: Throwable) {
            j.error = e.message ?: e.toString()
            ErrLog.append(ctx, "[autosubs] ${j.src}: " + android.util.Log.getStackTraceString(e).lines().take(6).joinToString(" | "))
        } finally {
            Whisper.nFree(model)
        }
    }

    /** Audio → 16 kHz mono float pieces of 30 s. */
    private fun decode(j: Job, startAtMs: Long, chunkSec: Int = 30, onChunk: (FloatArray, Long) -> Boolean) {
        val ex = MediaExtractor()
        val src = j.src
        if (src.startsWith("/")) ex.setDataSource(src)
        else {
            val url = src.substringBefore('|')
            val hdr = HashMap<String, String>()
            if (src.contains('|')) for (kv in src.substringAfter('|').split('&')) {
                val k = kv.substringBefore('=', "")
                if (k.isNotEmpty()) hdr[k] = java.net.URLDecoder.decode(kv.substringAfter('=', ""), "UTF-8")
            }
            ex.setDataSource(url, hdr)
        }
        var track = -1
        var fmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                track = i
                fmt = f
                break
            }
        }
        if (track < 0 || fmt == null) throw Exception("This video has no audio track.")
        val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
        ex.selectTrack(track)
        if (startAtMs > 0) ex.seekTo(startAtMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val mime = fmt.getString(MediaFormat.KEY_MIME)!!
        val codec = try {
            // some files declare a tiny max sample size: give the decoder room for big audio frames
            val need = if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
            fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(need, 1 shl 20))
            MediaCodec.createDecoderByType(mime).also { it.configure(fmt, null, null, 0) }
        } catch (e: Exception) {
            throw Exception("This phone cannot decode this audio ($mime). Try another video version.")
        }
        codec.start()
        val chunkLen = chunkSec * 16000
        var chunk = FloatArray(chunkLen)
        var filled = 0
        var chunkStart = startAtMs
        var outSamples = startAtMs * 16L
        var rate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 48000
        var ch = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
        var isFloat = false
        var acc = 0.0
        var accN = 0
        var phase = 0.0
        val info = MediaCodec.BufferInfo()
        // read each sample into our own big buffer first: MediaExtractor throws a bare
        // IllegalArgumentException when the decoder's input buffer is too small
        var tmp = java.nio.ByteBuffer.allocateDirect(1 shl 21)
        var inEos = false
        var stop = false
        try {
            while (!stop) {
                if (!inEos) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val b = codec.getInputBuffer(ii)!!
                        val want = ex.sampleSize
                        if (want > tmp.capacity()) tmp = java.nio.ByteBuffer.allocateDirect(want.toInt() + 4096)
                        tmp.clear()
                        val n = if (want < 0 && ex.sampleTrackIndex < 0) -1 else ex.readSampleData(tmp, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inEos = true
                        } else if (n > b.capacity()) {
                            // still too big for this decoder: skip the frame (a few ms of audio)
                            codec.queueInputBuffer(ii, 0, 0, ex.sampleTime, 0)
                            ex.advance()
                        } else {
                            tmp.position(0)
                            tmp.limit(n)
                            b.clear()
                            b.put(tmp)
                            codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = codec.outputFormat
                    rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    isFloat = Build.VERSION.SDK_INT >= 24 && of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (oi >= 0) {
                    val b = codec.getOutputBuffer(oi)!!.order(ByteOrder.nativeOrder())
                    b.position(info.offset)
                    b.limit(info.offset + info.size)
                    val step = rate / 16000.0
                    val frames = if (isFloat) info.size / 4 / ch else info.size / 2 / ch
                    val fb = if (isFloat) b.asFloatBuffer() else null
                    val sb = if (!isFloat) b.asShortBuffer() else null
                    for (f in 0 until frames) {
                        var s = 0f
                        for (c in 0 until ch) s += if (fb != null) fb.get() else sb!!.get() / 32768f
                        acc += s / ch
                        accN++
                        phase += 1.0
                        if (phase >= step) {
                            phase -= step
                            chunk[filled++] = (acc / accN).toFloat()
                            acc = 0.0
                            accN = 0
                            outSamples++
                            if (filled == chunkLen) {
                                if (!onChunk(chunk, chunkStart)) {
                                    stop = true
                                    break
                                }
                                chunkStart = outSamples * 1000 / 16000
                                chunk = FloatArray(chunkLen)
                                filled = 0
                                if (durUs > 0) j.pct = (chunkStart * 1000 * 100 / durUs).toInt().coerceIn(0, 99)
                            }
                        }
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            if (!stop && filled > 16000) onChunk(chunk.copyOf(filled), chunkStart)
        } finally {
            try {
                codec.stop()
                codec.release()
            } catch (e: Exception) {
            }
            ex.release()
        }
    }
}

class AutoSubsService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    private fun note(text: String, pct: Int, ongoing: Boolean): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel("autosubs") == null) {
            nm.createNotificationChannel(NotificationChannel("autosubs", "Auto subtitles", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "autosubs") else @Suppress("DEPRECATION") Notification.Builder(this)
        b.setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("Shadow Kodi: making subtitles").setContentText(text)
            .setOngoing(ongoing).setOnlyAlertOnce(true).setContentIntent(open)
        if (ongoing) b.setProgress(100, pct.coerceIn(0, 100), pct <= 0)
        return b.build()
    }

    @Volatile private var working = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = note("Starting…", 0, true)
        if (Build.VERSION.SDK_INT >= 29) startForeground(78, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(78, n)
        if (working) return START_NOT_STICKY
        if (AutoSubs.jobs.none { it.state == "queued" }) {
            stopSelf()
            return START_NOT_STICKY
        }
        working = true
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        Thread {
            val wl = (getSystemService(POWER_SERVICE) as android.os.PowerManager).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "elenakodi:subs")
            try {
                wl.acquire(8 * 60 * 60 * 1000L)
            } catch (e: Exception) {
            }
            try {
                while (true) {
                    val j = AutoSubs.jobs.firstOrNull { it.state == "queued" } ?: break
                    AutoSubs.job = j
                    j.state = "running"
                    AutoSubs.save(this)
                    val ticker = Thread {
                        var k = 0
                        while (!j.done) {
                            val left = AutoSubs.jobs.count { it.state == "queued" }
                            nm.notify(78, note("${j.pct}% · ${j.lines} lines · ${j.out.name}" + (if (left > 0) " · $left waiting" else ""), j.pct, true))
                            if (++k % 5 == 0) AutoSubs.save(this)
                            try {
                                Thread.sleep(2000)
                            } catch (e: InterruptedException) {
                                break
                            }
                        }
                    }
                    ticker.start()
                    try {
                        AutoSubs.run(this, j)
                    } catch (e: Throwable) {
                        if (j.error == null) j.error = e.message ?: e.toString()
                    }
                    j.state = when {
                        j.error == "Cancelled" -> "cancelled"
                        j.error != null -> "error"
                        else -> "done"
                    }
                    if (j.error == null) j.pct = 100
                    j.done = true
                    ticker.interrupt()
                    AutoSubs.save(this)
                    if (j.error != "Cancelled") {
                        nm.notify(79, note(j.error?.let { "Failed: $it" } ?: "Done: ${j.lines} lines · ${j.out.name}", 100, false))
                    }
                    if (j.error != null && j.error != "Cancelled") ErrLog.append(this, "[autosubs] ${j.error}")
                }
            } finally {
                working = false
                if (AutoSubs.jobs.any { it.state == "queued" }) {
                    // one was added just as the last finished
                    val i = Intent(this, AutoSubsService::class.java)
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
                }
                try {
                    if (wl.isHeld) wl.release()
                } catch (e: Exception) {
                }
                @Suppress("DEPRECATION")
                stopForeground(true)
                stopSelf()
            }
        }.start()
        return START_NOT_STICKY
    }
}
