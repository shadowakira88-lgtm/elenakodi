package com.elena.kodi

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.io.File

/** Muted mini preview: plays [seconds] from each of [segs] places across the video, then loops. */
class PreviewPlayer(private val ctx: Context, private val tex: TextureView) {
    private val h = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var gen = 0
    private var pos = LongArray(0)
    private var idx = 0
    private var secs = 2

    fun start(path: String, segs: Int, seconds: Int) {
        stop()
        val g = ++gen
        secs = seconds.coerceIn(1, 10)
        val n = segs.coerceIn(2, 12)
        val p = ExoPlayer.Builder(ctx).build()
        player = p
        p.volume = 0f
        p.setVideoTextureView(tex)
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))))
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (g != gen || state != Player.STATE_READY || pos.isNotEmpty()) return
                val d = p.duration
                if (d <= 0) return
                pos = LongArray(n) { d * (it + 1) / (n + 1) }
                step(g)
            }
        })
        p.prepare()
        p.playWhenReady = true
    }

    private fun step(g: Int) {
        if (g != gen) return
        val p = player ?: return
        if (pos.isEmpty()) return
        p.seekTo(pos[idx % pos.size])
        p.play()
        h.postDelayed({
            if (g == gen) {
                idx++
                step(g)
            }
        }, secs * 1000L)
    }

    fun stop() {
        gen++
        h.removeCallbacksAndMessages(null)
        pos = LongArray(0)
        idx = 0
        try {
            player?.release()
        } catch (e: Exception) {
        }
        player = null
    }

    fun release() = stop()
}
