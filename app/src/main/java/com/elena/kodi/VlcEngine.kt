package com.elena.kodi

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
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
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IVLCVout

/**
 * The VLC engine dressed as a media3 [Player], so ElenaKodi's own player screen (OSD, gestures, VR,
 * subtitles, history) works the same with it. VLC decodes what ExoPlayer can't (.mov/ProRes, HEVC 10-bit,
 * DTS/TrueHD, AVI with several audio tracks…). Video goes into the same surface ExoPlayer would use,
 * so VR mode renders it for both eyes.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class VlcEngine(ctx: Context, private val headers: Map<String, String>, private val gl: VideoGlView? = null, hw: Boolean = true) :
    SimpleBasePlayer(Looper.getMainLooper()), IVLCVout.OnNewVideoLayoutListener, AltEngine {

    override val engineName = "VLC"

    private val ui = Handler(Looper.getMainLooper())
    private val appCtx = ctx.applicationContext
    private val lib = LibVLC(
        ctx.applicationContext,
        arrayListOf(
            "--network-caching=4000", "--file-caching=2000", "--audio-time-stretch", "--avcodec-skiploopfilter=1",
            "--avcodec-threads=0",
            // subtitles are drawn by the app (one at a time): VLC must not show its own or pick up .srt files
            "--no-sub-autodetect-file",
            // frames decoded in software are written as RGBA: the YUV (YV12) default shows up as a flat
            // colour on some MediaTek GPUs when it goes through our GL/VR surface
            "--android-display-chroma=RV32"
        ).also {
            // Software decoding (e.g. 10-bit x265 that the phone's chip can't do): let the GPU turn the
            // decoded YUV into the picture, like Kodi does, instead of converting every frame on the CPU.
            if (!hw) it.add("--vout=gles2,android_display")
        }
    )
    private val mp = MediaPlayer(lib)

    /** Hardware (MediaCodec) or software (avcodec) video decoding. Some phones' hardware decoders give
     *  grey, smeared blocks on files they don't really support (e.g. 10-bit x265): software is slower but correct. */
    override val hwDecode = hw

    init {
        ErrLog.append(ctx, "[vlc] decoding: " + if (hw) "hardware (MediaCodec)" else "software (FFmpeg) + GPU output")
    }
    private var items: List<MediaItem> = emptyList()
    private var index = 0
    private var playWhenReady = false
    private var state = Player.STATE_IDLE
    private var error: PlaybackException? = null
    private var videoSize = VideoSize.UNKNOWN
    private var speed = 1f
    private var params: TrackSelectionParameters = TrackSelectionParameters.DEFAULT
    private var surface: Surface? = null
    private var pendingSeek = -1L

    // VLC only updates its play time a few times a second (sometimes once a second), so subtitles
    // driven by it blink and short lines can be missed. Between updates the time is moved on
    // with the clock; small differences are smoothed out, big ones (a seek) are taken as they are.
    private var tRaw = -1L
    private var tBase = 0L
    private var tAt = 0L

    private fun resetClock() {
        tRaw = -1L
    }

    private fun smoothTime(): Long {
        val raw = mp.time.coerceAtLeast(0)
        val now = android.os.SystemClock.elapsedRealtime()
        val playing = mp.isPlaying
        if (!playing) {
            tRaw = raw
            tBase = raw
            tAt = now
            return raw
        }
        if (raw != tRaw) {
            val est = if (tRaw >= 0) tBase + ((now - tAt) * speed).toLong() else raw
            tRaw = raw
            tBase = if (Math.abs(raw - est) > 600) raw else (est * 3 + raw) / 4
            tAt = now
        }
        val e = tBase + ((now - tAt) * speed).toLong()
        // never run far ahead of VLC (e.g. while it is buffering)
        return e.coerceIn(raw - 600, raw + 1500)
    }
    private var tracks = Tracks.EMPTY
    private var lastLen = 0L

    init {
        mp.setEventListener { ev ->
            if (released) return@setEventListener
            when (ev.type) {
                MediaPlayer.Event.Playing -> {
                    state = Player.STATE_READY
                    if (pendingSeek > 0) {
                        mp.setTime(pendingSeek)
                        pendingSeek = -1
                    }
                    if (mp.spuTrack != -1) mp.setSpuTrack(-1)
                    refreshTracks()
                    sizeFromTrack()
                    pollSize(0)
                }
                MediaPlayer.Event.Paused -> if (state == Player.STATE_BUFFERING) state = Player.STATE_READY
                MediaPlayer.Event.Buffering -> state = if (ev.buffering < 100f) Player.STATE_BUFFERING else Player.STATE_READY
                MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESDeleted, MediaPlayer.Event.ESSelected -> {
                    // VLC turns on a "default" subtitle track by itself: that would sit on top of ours
                    if (mp.spuTrack != -1) mp.setSpuTrack(-1)
                    refreshTracks()
                    sizeFromTrack()
                }
                MediaPlayer.Event.Vout -> {
                    sizeFromTrack()
                    ErrLog.append(appCtx, "[vlc] video outputs: ${ev.voutCount}, size ${videoSize.width}x${videoSize.height}")
                }
                MediaPlayer.Event.LengthChanged -> lastLen = mp.length
                MediaPlayer.Event.EndReached -> {
                    if (index < items.size - 1) {
                        index++
                        load(0L)
                    } else state = Player.STATE_ENDED
                }
                MediaPlayer.Event.EncounteredError -> {
                    error = PlaybackException("VLC could not open this video", null, PlaybackException.ERROR_CODE_UNSPECIFIED)
                    state = Player.STATE_IDLE
                }
            }
            invalidateState()
        }
    }

    /** The picture size is needed by the GL/VR view to draw anything; take it from the video track. */
    private fun sizeFromTrack() {
        if (released) return
        try {
            val t = mp.currentVideoTrack ?: return
            if (t.width <= 0 || t.height <= 0) return
            val par = if (t.sarNum > 0 && t.sarDen > 0) t.sarNum.toFloat() / t.sarDen else 1f
            val rot = t.orientation == org.videolan.libvlc.interfaces.IMedia.VideoTrack.Orientation.RightTop ||
                t.orientation == org.videolan.libvlc.interfaces.IMedia.VideoTrack.Orientation.LeftBottom
            val nv = if (rot) VideoSize(t.height, t.width, par) else VideoSize(t.width, t.height, par)
            if (nv != videoSize) {
                videoSize = nv
                try {
                    gl?.setBufferSize(t.width, t.height)
                    mp.vlcVout.setWindowSize(t.width, t.height)
                } catch (e: Exception) {
                }
                ErrLog.append(appCtx, "[vlc] video ${t.width}x${t.height} codec=${t.codec} sar=${t.sarNum}/${t.sarDen}")
                invalidateState()
            }
        } catch (e: Throwable) {
        }
    }

    private fun pollSize(n: Int) {
        if (videoSize.width > 0 || n > 20) return
        ui.postDelayed({
            sizeFromTrack()
            pollSize(n + 1)
        }, 500)
    }

    // ------------------------------------------------------------ video output

    @Volatile private var released = false

    /** Take VLC off the GL texture before the GL view is paused/destroyed (else native crash). */
    override fun detachVideo() {
        if (released) return
        try {
            if (mp.vlcVout.areViewsAttached()) mp.vlcVout.detachViews()
        } catch (e: Throwable) {
        }
        surface = null
    }

    private fun attach(s: Surface) {
        if (released) return
        val vout = mp.vlcVout
        if (vout.areViewsAttached()) vout.detachViews()
        val w = videoSize.width.takeIf { it > 0 } ?: 1920
        val h = videoSize.height.takeIf { it > 0 } ?: 1080
        // Give VLC the SurfaceTexture itself (not a Surface made from it) and a real buffer size:
        // a SurfaceTexture starts with a 1x1 buffer, which shows the whole video as one flat colour.
        val st = gl?.surfaceTexture
        gl?.setBufferSize(w, h)
        if (st != null) vout.setVideoSurface(st) else vout.setVideoSurface(s, null)
        vout.setWindowSize(w, h)
        vout.attachViews(this)
        ErrLog.append(appCtx, "[vlc] video surface attached (${if (st != null) "texture" else "surface"}) ${w}x$h")
        if (waitingForSurface) {
            waitingForSurface = false
            if (playWhenReady) mp.play()
        } else if (mp.hasMedia() && (mp.isPlaying || mp.time > 0)) {
            // video output changed while playing (e.g. VR on/off): make VLC re-open its video output
            ui.postDelayed({ restartVideo() }, 150)
        }
    }

    private var waitingForSurface = false

    private fun restartVideo() {
        if (released) return
        try {
            val vt = mp.videoTrack
            val list = mp.videoTracks ?: return
            val id = if (vt >= 0) vt else list.firstOrNull { it.id != -1 }?.id ?: return
            mp.setVideoTrack(-1)
            mp.setVideoTrack(id)
        } catch (e: Throwable) {
        }
    }

    override fun onNewVideoLayout(vlcVout: IVLCVout?, width: Int, height: Int, visibleWidth: Int, visibleHeight: Int, sarNum: Int, sarDen: Int) {
        if (visibleWidth <= 0 || visibleHeight <= 0) return
        val par = if (sarNum > 0 && sarDen > 0) sarNum.toFloat() / sarDen else 1f
        val nv = VideoSize(visibleWidth, visibleHeight, par)
        if (nv != videoSize) {
            videoSize = nv
            // render 1:1 into the surface; the GL view does the scaling (and the VR split)
            try {
                gl?.setBufferSize(visibleWidth, visibleHeight)
                mp.vlcVout.setWindowSize(visibleWidth, visibleHeight)
            } catch (e: Exception) {
            }
            invalidateState()
        }
    }

    override fun handleSetVideoOutput(videoOutput: Any): ListenableFuture<*> {
        if (videoOutput is Surface) {
            surface = videoOutput
            attach(videoOutput)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleClearVideoOutput(videoOutput: Any?): ListenableFuture<*> {
        if (videoOutput == null || videoOutput === surface) {
            if (mp.vlcVout.areViewsAttached()) mp.vlcVout.detachViews()
            surface = null
        }
        return Futures.immediateVoidFuture()
    }

    // ------------------------------------------------------------ media

    private fun load(startMs: Long) {
        resetClock()
        val item = items.getOrNull(index) ?: return
        val uri = item.localConfiguration?.uri ?: return
        val m = if (uri.scheme == "file") Media(lib, uri.path ?: "") else Media(lib, uri)
        for ((k, v) in headers) {
            when (k.lowercase()) {
                "user-agent" -> m.addOption(":http-user-agent=$v")
                "referer" -> m.addOption(":http-referrer=$v")
            }
        }
        m.setHWDecoderEnabled(hwDecode, false)
        if (!hwDecode) {
            // software: use every core, and skip only the in-loop filter of non-reference frames to keep up
            m.addOption(":avcodec-threads=0")
            m.addOption(":avcodec-skiploopfilter=1")
        }
        mp.setMedia(m)
        m.release()
        error = null
        lastLen = 0
        videoSize = VideoSize.UNKNOWN
        tracks = Tracks.EMPTY
        pendingSeek = startMs
        state = Player.STATE_BUFFERING
        if (speed != 1f) mp.setRate(speed)
        // start only once the video surface exists, otherwise VLC plays sound with no picture
        if (playWhenReady) {
            if (surface != null && mp.vlcVout.areViewsAttached()) mp.play() else waitingForSurface = true
        }
        invalidateState()
    }

    override fun handleSetMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        items = mediaItems.toList()
        index = if (startIndex == C.INDEX_UNSET) 0 else startIndex.coerceIn(0, maxOf(0, items.size - 1))
        pendingSeek = if (startPositionMs == C.TIME_UNSET) 0 else startPositionMs
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        load(pendingSeek.coerceAtLeast(0))
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        this.playWhenReady = playWhenReady
        if (playWhenReady && surface == null) {
            waitingForSurface = true
        } else if (playWhenReady) {
            if (state == Player.STATE_ENDED) {
                mp.setTime(0)
                state = Player.STATE_READY
            }
            mp.play()
        } else mp.pause()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val pos = if (positionMs == C.TIME_UNSET) 0L else positionMs
        if (mediaItemIndex != C.INDEX_UNSET && mediaItemIndex != index && mediaItemIndex in items.indices) {
            index = mediaItemIndex
            load(pos)
        } else if (state == Player.STATE_BUFFERING && mp.time <= 0) {
            pendingSeek = pos
        } else {
            resetClock()
            mp.setTime(pos)
            if (state == Player.STATE_ENDED) state = Player.STATE_READY
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        speed = playbackParameters.speed
        mp.setRate(speed)
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        mp.stop()
        state = Player.STATE_IDLE
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        if (released) return Futures.immediateVoidFuture()
        released = true
        ui.removeCallbacksAndMessages(null)
        try {
            mp.setEventListener(null)
        } catch (e: Throwable) {
        }
        try {
            if (mp.vlcVout.areViewsAttached()) mp.vlcVout.detachViews()
        } catch (e: Throwable) {
        }
        // stopping/freeing VLC can take a moment; do it off the UI thread so closing the player is instant
        Thread {
            try {
                mp.stop()
                mp.release()
                lib.release()
            } catch (e: Throwable) {
            }
        }.start()
        return Futures.immediateVoidFuture()
    }

    // ------------------------------------------------------------ tracks (audio languages / embedded subtitles)

    private fun refreshTracks() {
        val groups = ArrayList<Tracks.Group>()
        val curA = mp.audioTrack
        for (t in mp.audioTracks ?: emptyArray()) {
            if (t.id == -1) continue
            val name = t.name ?: "Track ${t.id}"
            val f = Format.Builder().setId("a${t.id}").setLabel(name).setLanguage(langOf(name))
                .setSampleMimeType(MimeTypes.AUDIO_UNKNOWN).build()
            groups.add(Tracks.Group(TrackGroup("a${t.id}", f), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(t.id == curA)))
        }
        val curS = mp.spuTrack
        for (t in mp.spuTracks ?: emptyArray()) {
            if (t.id == -1) continue
            val name = t.name ?: "Track ${t.id}"
            val f = Format.Builder().setId("s${t.id}").setLabel(name).setLanguage(langOf(name))
                .setSampleMimeType(MimeTypes.TEXT_UNKNOWN).build()
            groups.add(Tracks.Group(TrackGroup("s${t.id}", f), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(t.id == curS)))
        }
        tracks = Tracks(groups)
    }

    private fun langOf(name: String): String? {
        val m = Regex("\\[([A-Za-z]{2,3})\\]").find(name) ?: return null
        return m.groupValues[1].lowercase()
    }

    override fun handleSetTrackSelectionParameters(trackSelectionParameters: TrackSelectionParameters): ListenableFuture<*> {
        params = trackSelectionParameters
        if (trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) mp.setSpuTrack(-1)
        for ((group, _) in trackSelectionParameters.overrides) {
            val id = group.id
            val n = id.drop(1).toIntOrNull() ?: continue
            if (id.startsWith("a")) mp.setAudioTrack(n) else if (id.startsWith("s")) mp.setSpuTrack(n)
        }
        ui.postDelayed({
            if (!released) {
                refreshTracks()
                invalidateState()
            }
        }, 300)
        return Futures.immediateVoidFuture()
    }

    // ------------------------------------------------------------ state

    override fun getState(): State {
        val playlist = items.mapIndexed { i, it ->
            val b = MediaItemData.Builder("item$i").setMediaItem(it)
            if (i == index && lastLen > 0) b.setDurationUs(lastLen * 1000)
            if (i == index) b.setTracks(tracks)
            b.build()
        }
        val cmds = Player.Commands.Builder().addAllCommands().build()
        val b = State.Builder()
            .setAvailableCommands(cmds)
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
            b.setContentPositionMs {
                if (released) 0L else if (pendingSeek > 0 && mp.time <= 0) pendingSeek else smoothTime()
            }
        }
        return b.build()
    }

    /** Text for the "Video info" screen. */
    override fun info(): String {
        val sb = StringBuilder("Engine: VLC (" + (if (hwDecode) "hardware" else "software") + " decoding)\n")
        if (videoSize.width > 0) sb.append("Video: ${videoSize.width}x${videoSize.height}\n")
        sb.append("Audio tracks: ${(mp.audioTracks ?: emptyArray()).count { it.id != -1 }}\n")
        sb.append("Subtitle tracks: ${(mp.spuTracks ?: emptyArray()).count { it.id != -1 }}\n")
        return sb.toString()
    }
}
