package com.elena.kodi

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.jdtech.mpv.MPVLib
import org.json.JSONArray
import java.io.File

/** What the player screen needs from a non-ExoPlayer engine (VLC or mpv). */
interface AltEngine {
    val engineName: String
    val hwDecode: Boolean
    fun detachVideo()
    fun info(): String
}

/**
 * mpv (libmpv, the same FFmpeg decoders as Kodi) dressed as a media3 [Player], so the normal
 * ElenaKodi player screen, VR and the app's own subtitles work with it. Decodes in hardware when the
 * phone's chip can, else in software, and does the colour conversion on the GPU — this is what plays
 * HEVC 10-bit smoothly on phones whose chip can't.
 * libmpv keeps one instance per app process: only one MpvEngine may exist at a time.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MpvEngine(ctx: Context, private val headers: Map<String, String>, private val gl: VideoGlView? = null) :
    SimpleBasePlayer(Looper.getMainLooper()), MPVLib.EventObserver, AltEngine {

    override val engineName = "mpv"
    override val hwDecode = true

    private val ui = Handler(Looper.getMainLooper())
    private val appCtx = ctx.applicationContext

    private var items: List<MediaItem> = emptyList()
    private var index = 0
    private var playWhenReady = false
    private var state = Player.STATE_IDLE
    private var error: PlaybackException? = null
    private var videoSize = VideoSize.UNKNOWN
    private var speed = 1f
    private var params: TrackSelectionParameters = TrackSelectionParameters.DEFAULT
    private var surface: Surface? = null
    private var tracks = Tracks.EMPTY
    private var durMs = 0L
    private var pendingSeek = -1L
    private var loaded = false
    @Volatile private var released = false
    private var hwdecNow = ""
    private var decoderNow = ""

    // play clock: mpv reports time-pos often, but smooth it like the VLC engine so subtitles never jump
    @Volatile private var posRaw = 0.0
    private var tBase = 0L
    private var tAt = 0L
    private var tRawSeen = -1L

    init {
        val conf = File(appCtx.filesDir, "mpv").also { it.mkdirs() }
        val cache = File(appCtx.cacheDir, "mpv").also { it.mkdirs() }
        MPVLib.create(appCtx)
        MPVLib.setOptionString("config", "no")
        MPVLib.setOptionString("config-dir", conf.path)
        MPVLib.setOptionString("gpu-shader-cache-dir", cache.path)
        MPVLib.setOptionString("profile", "fast")
        MPVLib.setOptionString("vo", "gpu")
        MPVLib.setOptionString("gpu-context", "android")
        MPVLib.setOptionString("opengl-es", "yes")
        MPVLib.setOptionString("ao", "audiotrack,opensles")
        // hardware decoding where the chip supports the profile; mpv falls back to software (FFmpeg) itself,
        // e.g. for HEVC 10-bit on chips that only do 8-bit
        MPVLib.setOptionString("hwdec", "mediacodec-copy")
        MPVLib.setOptionString("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1")
        MPVLib.setOptionString("vd-lavc-threads", "0")
        MPVLib.setOptionString("tls-verify", "no")
        MPVLib.setOptionString("cache", "yes")
        MPVLib.setOptionString("demuxer-max-bytes", "64MiB")
        MPVLib.setOptionString("demuxer-max-back-bytes", "32MiB")
        // the app draws the subtitles itself (one at a time, VR-aware)
        MPVLib.setOptionString("sid", "no")
        MPVLib.setOptionString("sub-auto", "no")
        MPVLib.setOptionString("force-window", "no")
        MPVLib.setOptionString("keep-open", "yes")
        MPVLib.setOptionString("idle", "yes")
        MPVLib.setOptionString("ytdl", "no")
        MPVLib.setOptionString("input-default-bindings", "no")
        MPVLib.setOptionString("save-position-on-quit", "no")
        headers.entries.firstOrNull { it.key.equals("user-agent", true) }?.let { MPVLib.setOptionString("user-agent", it.value) }
        headers.entries.firstOrNull { it.key.equals("referer", true) }?.let { MPVLib.setOptionString("referrer", it.value) }
        val other = headers.filterKeys { !it.equals("user-agent", true) && !it.equals("referer", true) }
        if (other.isNotEmpty()) MPVLib.setOptionString("http-header-fields", other.map { "${it.key}: ${it.value.replace(",", "\\,")}" }.joinToString(","))
        MPVLib.init()
        MPVLib.addObserver(this)
        for ((n, f) in listOf(
            "time-pos" to MPVLib.MPV_FORMAT_DOUBLE,
            "duration" to MPVLib.MPV_FORMAT_DOUBLE,
            "pause" to MPVLib.MPV_FORMAT_FLAG,
            "paused-for-cache" to MPVLib.MPV_FORMAT_FLAG,
            "eof-reached" to MPVLib.MPV_FORMAT_FLAG,
            "track-list" to MPVLib.MPV_FORMAT_STRING,
            "width" to MPVLib.MPV_FORMAT_INT64,
            "height" to MPVLib.MPV_FORMAT_INT64,
            "video-params/par" to MPVLib.MPV_FORMAT_DOUBLE,
            "hwdec-current" to MPVLib.MPV_FORMAT_STRING,
            "video-codec" to MPVLib.MPV_FORMAT_STRING,
        )) MPVLib.observeProperty(n, f)
    }

    // ------------------------------------------------------------ events (mpv thread → UI thread)

    override fun eventProperty(property: String) {}

    override fun eventProperty(property: String, value: Long) {
        ui.post {
            if (released) return@post
            when (property) {
                "width", "height" -> updateSize()
            }
        }
    }

    override fun eventProperty(property: String, value: Double) {
        if (property == "time-pos") {
            posRaw = value
            return
        }
        ui.post {
            if (released) return@post
            when (property) {
                "duration" -> {
                    durMs = (value * 1000).toLong()
                    invalidateState()
                }
                "video-params/par" -> updateSize()
            }
        }
    }

    override fun eventProperty(property: String, value: Boolean) {
        ui.post {
            if (released) return@post
            when (property) {
                "paused-for-cache" -> if (loaded) {
                    state = if (value) Player.STATE_BUFFERING else Player.STATE_READY
                    invalidateState()
                }
                "eof-reached" -> if (value && loaded) {
                    if (index < items.size - 1) {
                        index++
                        load(0L)
                    } else {
                        state = Player.STATE_ENDED
                        invalidateState()
                    }
                }
            }
        }
    }

    override fun eventProperty(property: String, value: String) {
        ui.post {
            if (released) return@post
            when (property) {
                "track-list" -> {
                    refreshTracks(value)
                    invalidateState()
                }
                "hwdec-current" -> if (value != hwdecNow) {
                    hwdecNow = value
                    ErrLog.append(appCtx, "[mpv] decoding: " + if (value.isEmpty() || value == "no") "software (FFmpeg)" else "hardware ($value)")
                }
                "video-codec" -> decoderNow = value
            }
        }
    }

    override fun event(eventId: Int) {
        ui.post {
            if (released) return@post
            when (eventId) {
                MPVLib.MPV_EVENT_FILE_LOADED -> {
                    loaded = true
                    state = Player.STATE_READY
                    if (pendingSeek > 0) {
                        MPVLib.command(arrayOf("seek", (pendingSeek / 1000.0).toString(), "absolute"))
                    }
                    pendingSeek = -1
                    MPVLib.setPropertyString("sid", "no")
                    updateSize()
                    invalidateState()
                }
                MPVLib.MPV_EVENT_PLAYBACK_RESTART -> {
                    resetClock()
                    if (state == Player.STATE_BUFFERING && loaded) state = Player.STATE_READY
                    invalidateState()
                }
                MPVLib.MPV_EVENT_END_FILE -> if (!loaded && !released && items.isNotEmpty()) {
                    // never got as far as loading: the file/stream could not be opened
                    error = PlaybackException("mpv could not open this video", null, PlaybackException.ERROR_CODE_UNSPECIFIED)
                    state = Player.STATE_IDLE
                    ErrLog.append(appCtx, "[mpv] could not open ${items.getOrNull(index)?.localConfiguration?.uri}")
                    invalidateState()
                }
            }
        }
    }

    private fun updateSize() {
        val w = MPVLib.getPropertyInt("width") ?: return
        val h = MPVLib.getPropertyInt("height") ?: return
        if (w <= 0 || h <= 0) return
        val par = (MPVLib.getPropertyDouble("video-params/par") ?: 1.0).toFloat().takeIf { it > 0 } ?: 1f
        val nv = VideoSize(w, h, par)
        if (nv != videoSize) {
            videoSize = nv
            // render 1:1; the GL view scales it (and splits it for VR)
            gl?.setBufferSize(w, h)
            MPVLib.setPropertyString("android-surface-size", "${w}x$h")
            ErrLog.append(appCtx, "[mpv] video ${w}x$h codec=${MPVLib.getPropertyString("video-codec") ?: "?"}")
            invalidateState()
        }
    }

    // ------------------------------------------------------------ video output

    override fun detachVideo() {
        if (released) return
        try {
            MPVLib.setOptionString("vo", "null")
            MPVLib.setOptionString("force-window", "no")
            MPVLib.detachSurface()
        } catch (e: Throwable) {
        }
        surface = null
    }

    private fun attach(s: Surface) {
        if (released) return
        try {
            MPVLib.detachSurface()
        } catch (e: Throwable) {
        }
        val w = videoSize.width.takeIf { it > 0 } ?: 1920
        val h = videoSize.height.takeIf { it > 0 } ?: 1080
        gl?.setBufferSize(w, h)
        MPVLib.attachSurface(s)
        MPVLib.setOptionString("force-window", "yes")
        MPVLib.setOptionString("vo", "gpu")
        MPVLib.setPropertyString("android-surface-size", "${w}x$h")
        ErrLog.append(appCtx, "[mpv] video surface attached ${w}x$h")
        if (waitingForSurface) {
            waitingForSurface = false
            startLoad()
        }
    }

    private var waitingForSurface = false

    override fun handleSetVideoOutput(videoOutput: Any): ListenableFuture<*> {
        if (videoOutput is Surface) {
            surface = videoOutput
            attach(videoOutput)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleClearVideoOutput(videoOutput: Any?): ListenableFuture<*> {
        if (videoOutput == null || videoOutput === surface) detachVideo()
        return Futures.immediateVoidFuture()
    }

    // ------------------------------------------------------------ media

    private var loadStart = 0L

    private fun load(startMs: Long) {
        resetClock()
        error = null
        loaded = false
        durMs = 0
        videoSize = VideoSize.UNKNOWN
        tracks = Tracks.EMPTY
        posRaw = startMs / 1000.0
        loadStart = startMs
        state = Player.STATE_BUFFERING
        // start once the video surface exists, else mpv plays sound with no picture
        if (surface != null) startLoad() else waitingForSurface = true
        invalidateState()
    }

    private fun startLoad() {
        val item = items.getOrNull(index) ?: return
        val uri = item.localConfiguration?.uri ?: return
        val url = if (uri.scheme == "file") uri.path ?: "" else uri.toString()
        MPVLib.setOptionString("start", if (loadStart > 0) "${loadStart / 1000.0}" else "none")
        MPVLib.setPropertyBoolean("pause", !playWhenReady)
        MPVLib.command(arrayOf("loadfile", url, "replace"))
    }

    override fun handleSetMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        items = mediaItems.toList()
        index = if (startIndex == C.INDEX_UNSET) 0 else startIndex.coerceIn(0, maxOf(0, items.size - 1))
        pendingSeek = if (startPositionMs == C.TIME_UNSET) 0 else startPositionMs
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        val s = pendingSeek.coerceAtLeast(0)
        pendingSeek = -1
        load(s)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        this.playWhenReady = playWhenReady
        if (playWhenReady && state == Player.STATE_ENDED) {
            MPVLib.command(arrayOf("seek", "0", "absolute"))
            state = Player.STATE_READY
        }
        MPVLib.setPropertyBoolean("pause", !playWhenReady)
        resetClock()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val pos = if (positionMs == C.TIME_UNSET) 0L else positionMs
        if (mediaItemIndex != C.INDEX_UNSET && mediaItemIndex != index && mediaItemIndex in items.indices) {
            index = mediaItemIndex
            load(pos)
        } else if (!loaded) {
            loadStart = pos
            pendingSeek = pos
            posRaw = pos / 1000.0
        } else {
            posRaw = pos / 1000.0
            resetClock()
            MPVLib.command(arrayOf("seek", (pos / 1000.0).toString(), "absolute"))
            if (state == Player.STATE_ENDED) state = Player.STATE_READY
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        speed = playbackParameters.speed
        MPVLib.setPropertyDouble("speed", speed.toDouble())
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        MPVLib.command(arrayOf("stop"))
        state = Player.STATE_IDLE
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        if (released) return Futures.immediateVoidFuture()
        released = true
        ui.removeCallbacksAndMessages(null)
        try {
            MPVLib.removeObserver(this)
        } catch (e: Throwable) {
        }
        try {
            MPVLib.setOptionString("vo", "null")
            MPVLib.detachSurface()
        } catch (e: Throwable) {
        }
        try {
            MPVLib.command(arrayOf("stop"))
            MPVLib.destroy()
        } catch (e: Throwable) {
        }
        return Futures.immediateVoidFuture()
    }

    // ------------------------------------------------------------ tracks

    private val audioIds = ArrayList<Int>()

    private fun refreshTracks(json: String) {
        val groups = ArrayList<Tracks.Group>()
        audioIds.clear()
        try {
            val a = JSONArray(json)
            for (i in 0 until a.length()) {
                val t = a.getJSONObject(i)
                val type = t.optString("type")
                if (type != "audio" && type != "sub") continue
                val id = t.optInt("id")
                val lang = t.optString("lang").ifEmpty { null }
                val name = listOfNotNull(
                    t.optString("title").ifEmpty { null }, lang,
                    t.optString("codec").ifEmpty { null }?.uppercase(),
                    if (type == "audio" && t.optInt("demux-channel-count") > 0) "${t.optInt("demux-channel-count")}ch" else null
                ).joinToString(" · ").ifEmpty { "Track $id" }
                val p = if (type == "audio") "a" else "s"
                val f = Format.Builder().setId("$p$id").setLabel(name).setLanguage(lang)
                    .setSampleMimeType(if (type == "audio") MimeTypes.AUDIO_UNKNOWN else MimeTypes.TEXT_UNKNOWN).build()
                groups.add(Tracks.Group(TrackGroup("$p$id", f), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(t.optBoolean("selected"))))
                if (type == "audio") audioIds.add(id)
            }
        } catch (e: Exception) {
        }
        tracks = Tracks(groups)
    }

    override fun handleSetTrackSelectionParameters(trackSelectionParameters: TrackSelectionParameters): ListenableFuture<*> {
        params = trackSelectionParameters
        for ((group, _) in trackSelectionParameters.overrides) {
            val id = group.id
            val n = id.drop(1).toIntOrNull() ?: continue
            if (id.startsWith("a")) MPVLib.setPropertyString("aid", n.toString())
        }
        // subtitles are always drawn by the app
        MPVLib.setPropertyString("sid", "no")
        return Futures.immediateVoidFuture()
    }

    // ------------------------------------------------------------ state

    private fun resetClock() {
        tRawSeen = -1
    }

    private fun smoothTime(): Long {
        val raw = (posRaw * 1000).toLong().coerceAtLeast(0)
        val now = SystemClock.elapsedRealtime()
        val playing = playWhenReady && state == Player.STATE_READY
        if (!playing) {
            tRawSeen = raw
            tBase = raw
            tAt = now
            return raw
        }
        if (raw != tRawSeen) {
            val est = if (tRawSeen >= 0) tBase + ((now - tAt) * speed).toLong() else raw
            tRawSeen = raw
            tBase = if (Math.abs(raw - est) > 400) raw else (est * 3 + raw) / 4
            tAt = now
        }
        val e = tBase + ((now - tAt) * speed).toLong()
        return e.coerceIn(raw - 400, raw + 1000)
    }

    override fun getState(): State {
        val playlist = items.mapIndexed { i, it ->
            val b = MediaItemData.Builder("item$i").setMediaItem(it)
            if (i == index && durMs > 0) b.setDurationUs(durMs * 1000)
            if (i == index) b.setTracks(tracks)
            b.build()
        }
        val b = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(if (items.isEmpty()) Player.STATE_IDLE else state)
            .setPlaylist(playlist)
            .setPlaybackParameters(PlaybackParameters(speed))
            .setTrackSelectionParameters(params)
            .setVideoSize(videoSize)
            .setIsLoading(state == Player.STATE_BUFFERING)
            .setPlayerError(error)
        if (items.isNotEmpty()) {
            b.setCurrentMediaItemIndex(index)
            b.setContentPositionMs { if (released) 0L else smoothTime() }
        }
        return b.build()
    }

    override fun info(): String {
        val sb = StringBuilder("Engine: mpv\n")
        sb.append("Decoding: " + (if (hwdecNow.isEmpty() || hwdecNow == "no") "software (FFmpeg)" else "hardware ($hwdecNow)") + "\n")
        if (decoderNow.isNotEmpty()) sb.append("Codec: $decoderNow\n")
        if (videoSize.width > 0) sb.append("Video: ${videoSize.width}x${videoSize.height}\n")
        MPVLib.getPropertyString("video-params/pixelformat")?.let { sb.append("Pixel format: $it\n") }
        MPVLib.getPropertyInt("frame-drop-count")?.let { sb.append("Dropped frames: $it\n") }
        sb.append("Audio tracks: ${audioIds.size}\n")
        return sb.toString()
    }
}
