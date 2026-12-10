package com.elena.kodi

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import java.io.File

/** Subtitles for files downloaded from Stremio, and "binding" a subtitle into the video file. */
object SubBind {
    private val LANG3 = mapOf("ms" to "may", "en" to "eng", "id" to "ind", "zh" to "chi", "ar" to "ara", "ja" to "jpn", "ko" to "kor")

    /** Stremio type|id of a downloaded file (null if it was not downloaded from Stremio). */
    fun metaFor(path: String): Pair<String, String>? {
        val j = Downloads.list().firstOrNull { it.path == path && it.meta.isNotEmpty() } ?: return null
        val t = j.meta.substringBefore('|')
        val id = j.meta.substringAfter('|')
        return if (id.isEmpty()) null else t to id
    }

    fun preferredLangs(): List<String> {
        val code = Cfg.langCodes.getOrElse(Prefs.subLang) { "" }
        val first = LANG3[code]
        return listOfNotNull(first, "eng").distinct()
    }

    /** After a Stremio download finishes: save the best subtitle next to the video (same name = found automatically). */
    fun autoFetch(ctx: Context, j: Downloads.Job) {
        if (!Prefs.subAutoDl || j.meta.isEmpty() || j.path.isEmpty()) return
        Thread {
            try {
                val type = j.meta.substringBefore('|')
                val id = j.meta.substringAfter('|')
                val base = id.substringBefore(':')
                val parts = id.split(':')
                val t = SubSearch.Title(base, type, j.name, "")
                val subs = SubSearch.subtitles(t, parts.getOrNull(1)?.toIntOrNull() ?: 0, parts.getOrNull(2)?.toIntOrNull() ?: 0)
                val v = File(j.path)
                for (lang in preferredLangs()) {
                    val s = subs.firstOrNull { it.lang.equals(lang, true) } ?: continue
                    val bytes = SubSearch.download(s.url)
                    if (bytes.size < 50) continue
                    File(v.parentFile, v.nameWithoutExtension + "." + lang + ".srt").writeBytes(bytes)
                    ErrLog.append(ctx, "[subs] saved $lang subtitle for ${v.name}")
                }
            } catch (e: Exception) {
                ErrLog.append(ctx, "[subs] auto subtitle failed for ${j.name}: ${e.message}")
            }
        }.start()
    }

    private fun ts(ms: Long): String {
        val t = ms.coerceAtLeast(0)
        return String.format("%02d:%02d:%02d,%03d", t / 3600000, (t / 60000) % 60, (t / 1000) % 60, t % 1000)
    }

    /** Writes the cues (with the user's delay applied) as a clean UTF-8 .srt. */
    fun writeSrt(cues: List<SubCue>, delayMs: Long, f: File) {
        val sb = StringBuilder()
        cues.forEachIndexed { i, c ->
            sb.append(i + 1).append('\n')
            sb.append(ts(c.start + delayMs)).append(" --> ").append(ts(c.end + delayMs)).append('\n')
            sb.append(c.text.toString().trim()).append("\n\n")
        }
        f.writeText(sb.toString(), Charsets.UTF_8)
    }

    /**
     * Copies the video into a new .mkv with the subtitle as a track (no re-encoding, so quality is the same).
     * Runs with the VLC engine. [done] gets the new file, or null + error text.
     */
    fun bind(ctx: Context, video: File, srt: File?, progress: (Int) -> Unit, done: (File?, String?) -> Unit, outFile: File? = null): () -> Unit {
        val out = outFile ?: File(video.parentFile, video.nameWithoutExtension + ".sub.mkv")
        out.delete()
        val ui = Handler(Looper.getMainLooper())
        val lib = LibVLC(ctx.applicationContext, arrayListOf("--no-audio", "--no-video", "--sout-mux-caching=1500"))
        val mp = MediaPlayer(lib)
        var finished = false
        fun finish(ok: Boolean, err: String?) {
            if (finished) return
            finished = true
            ui.post {
                try {
                    mp.setEventListener(null)
                    mp.stop()
                    mp.release()
                    lib.release()
                } catch (e: Throwable) {
                }
                if (ok && out.isFile && out.length() > video.length() / 2) done(out, null)
                else {
                    out.delete()
                    done(null, err ?: "The new file could not be made.")
                }
            }
        }
        val m = Media(lib, video.absolutePath)
        if (srt != null) m.addOption(":sub-file=${srt.absolutePath}")
        m.addOption(":sout=#std{access=file,mux=mkv,dst='${out.absolutePath.replace("'", "\\'")}'}")
        m.addOption(":sout-all")
        m.addOption(":sout-keep")
        m.addOption(":no-sout-display")
        mp.setMedia(m)
        m.release()
        mp.setEventListener { ev ->
            when (ev.type) {
                MediaPlayer.Event.PositionChanged -> progress((ev.positionChanged * 100).toInt().coerceIn(0, 100))
                MediaPlayer.Event.EndReached -> finish(true, null)
                MediaPlayer.Event.EncounteredError -> finish(false, "VLC could not copy this video.")
            }
        }
        mp.play()
        return { finish(false, "Cancelled") }
    }
}
