package com.elena.kodi

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File

/**
 * Second playback engine (VLC). Decodes almost every format in software: .mov/ProRes, HEVC 10-bit,
 * DTS/TrueHD, AVI with several audio tracks, odd subtitle formats… Used when ExoPlayer cannot play a file,
 * or always when chosen in settings.
 */
class VlcPlayerActivity : Activity() {
    companion object {
        fun start(ctx: Context, path: String, title: String, subs: List<String>, posMs: Long = -1L) {
            val i = Intent(ctx, VlcPlayerActivity::class.java)
            i.putExtra("path", path)
            i.putExtra("title", title)
            i.putStringArrayListExtra("subs", ArrayList(subs))
            i.putExtra("pos", posMs)
            if (ctx !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
        }
    }

    private val ui = Handler(Looper.getMainLooper())
    private var lib: LibVLC? = null
    private var mp: MediaPlayer? = null
    private lateinit var layout: VLCVideoLayout
    private lateinit var osd: LinearLayout
    private lateinit var titleTv: TextView
    private lateinit var timeTv: TextView
    private lateinit var seek: SeekBarView
    private lateinit var playBtn: TextView
    private lateinit var overlay: Overlay
    private lateinit var msgTv: TextView
    private var path = ""
    private var historyKey = ""
    private var startPos = -1L
    private var scale = 0
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    private val scales = listOf(
        MediaPlayer.ScaleType.SURFACE_BEST_FIT, MediaPlayer.ScaleType.SURFACE_FIT_SCREEN,
        MediaPlayer.ScaleType.SURFACE_FILL, MediaPlayer.ScaleType.SURFACE_16_9, MediaPlayer.ScaleType.SURFACE_4_3
    )
    private val scaleNames = listOf("Fit", "Fit screen (crop)", "Stretch", "16:9", "4:3")

    private val hideOsd = Runnable { osd.visibility = View.GONE }
    private val tick = object : Runnable {
        override fun run() {
            val p = mp
            if (p != null && !seek.dragging) {
                val len = p.length
                val t = p.time
                if (len > 0) seek.progress = t.toFloat() / len
                timeTv.text = fmt(t) + " / " + fmt(len)
                playBtn.text = if (p.isPlaying) "⏸" else "▶"
            }
            ui.postDelayed(this, 500)
        }
    }

    private fun fmt(ms: Long): String {
        if (ms <= 0) return "0:00"
        val s = ms / 1000
        return if (s >= 3600) String.format("%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60) else String.format("%d:%02d", s / 60, s % 60)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        goImmersive(this)
        try {
            val wm = applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(
                if (Build.VERSION.SDK_INT >= 29) android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                else android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "elenakodi:vlc"
            ).also { it.setReferenceCounted(false); it.acquire() }
        } catch (e: Exception) {
        }
        path = intent.getStringExtra("path") ?: intent.data?.toString() ?: run {
            finish()
            return
        }
        historyKey = path
        startPos = intent.getLongExtra("pos", -1L)
        buildUi()
        startVlc()
    }

    private fun btn(t: String, go: () -> Unit): FocusRow {
        val fr = FocusRow(this)
        fr.setPadding(dp(12), dp(4), dp(12), dp(4))
        fr.background = rounded(Color.TRANSPARENT, dp(6).toFloat())
        fr.foreground = focusBg(this)
        fr.addView(tv(this, t, 15f, Color.WHITE, true))
        fr.onActivate = {
            go()
            showOsd()
        }
        return fr
    }

    private fun buildUi() {
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        layout = VLCVideoLayout(this)
        root.addView(layout, FrameLayout.LayoutParams(-1, -1))

        msgTv = tv(this, "Loading (VLC engine)…", 15f, Color.parseColor("#B8C4D6"))
        root.addView(msgTv, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        osd = LinearLayout(this)
        osd.orientation = LinearLayout.VERTICAL
        osd.setBackgroundColor(Color.parseColor("#99000000"))
        osd.setPadding(dp(12), dp(6), dp(12), dp(6))
        titleTv = tv(this, intent.getStringExtra("title")?.ifEmpty { null } ?: Uri.decode(path.substringBefore('|').substringAfterLast('/')), 14f, Color.WHITE, true)
        titleTv.setSingleLine(true)
        osd.addView(titleTv)
        seek = SeekBarView(this)
        seek.isFocusable = true
        seek.onScrub = { f ->
            val len = mp?.length ?: 0L
            timeTv.text = fmt((len * f).toLong()) + " / " + fmt(len)
            showOsd()
        }
        seek.onSeek = { f ->
            mp?.let { p -> if (p.length > 0) p.setTime((p.length * f).toLong()) }
            showOsd()
        }
        osd.addView(seek, LinearLayout.LayoutParams(-1, dp(26)))
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        timeTv = tv(this, "0:00 / 0:00", 12f, Color.WHITE)
        row.addView(timeTv, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(btn("⏪") { jump(-10_000) })
        playBtn = tv(this, "⏸", 15f, Color.WHITE, true)
        val pb = FocusRow(this)
        pb.setPadding(dp(12), dp(4), dp(12), dp(4))
        pb.foreground = focusBg(this)
        pb.addView(playBtn)
        pb.onActivate = {
            togglePlay()
            showOsd()
        }
        row.addView(pb)
        row.addView(btn("⏩") { jump(10_000) })
        row.addView(btn("Audio") { audioMenu() })
        row.addView(btn("Subtitles") { subMenu() })
        row.addView(btn("Aspect") {
            scale = (scale + 1) % scales.size
            mp?.setVideoScale(scales[scale])
            toast("Aspect: " + scaleNames[scale])
        })
        osd.addView(row)
        root.addView(osd, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        val ov = FrameLayout(this)
        root.addView(ov, FrameLayout.LayoutParams(-1, -1))
        overlay = Overlay(this, ov)

        var downX = 0f
        var downT = 0L
        var swiping = false
        var base = 0L
        layout.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x
                    downT = System.currentTimeMillis()
                    swiping = false
                    base = mp?.time ?: 0L
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - downX
                    if (!swiping && Math.abs(dx) > dp(30)) swiping = true
                    if (swiping) {
                        val delta = (dx / layout.width * 150_000f).toLong()
                        msgTv.visibility = View.VISIBLE
                        msgTv.text = (if (delta >= 0) "+" else "-") + fmt(Math.abs(delta)) + "  →  " + fmt((base + delta).coerceAtLeast(0))
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (swiping) {
                        val delta = ((e.x - downX) / layout.width * 150_000f).toLong()
                        mp?.setTime((base + delta).coerceAtLeast(0))
                        msgTv.visibility = View.GONE
                        showOsd()
                    } else if (System.currentTimeMillis() - downT < 400) {
                        if (osd.visibility == View.VISIBLE) osd.visibility = View.GONE else showOsd()
                    }
                }
            }
            true
        }
        setContentView(root)
        showOsd()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    private fun showOsd() {
        osd.visibility = View.VISIBLE
        ui.removeCallbacks(hideOsd)
        ui.postDelayed(hideOsd, 4000)
    }

    private fun jump(ms: Long) {
        val p = mp ?: return
        p.setTime((p.time + ms).coerceIn(0, if (p.length > 0) p.length else Long.MAX_VALUE))
    }

    private fun togglePlay() {
        val p = mp ?: return
        if (p.isPlaying) p.pause() else p.play()
    }

    private fun startVlc() {
        try {
            val opts = arrayListOf(
                "--network-caching=3000", "--file-caching=1500", "--audio-time-stretch",
                "--avcodec-skiploopfilter=1", "--subsdec-encoding=UTF-8", "-vv"
            )
            val l = LibVLC(this, opts)
            lib = l
            val p = MediaPlayer(l)
            mp = p
            p.attachViews(layout, null, true, false)
            val clean = path.substringBefore('|')
            val m = if (clean.startsWith("/")) Media(l, clean) else Media(l, Uri.parse(clean))
            if (path.contains('|')) {
                for (kv in path.substringAfter('|').split('&')) {
                    val k = kv.substringBefore('=', "").trim().lowercase()
                    val v = try {
                        java.net.URLDecoder.decode(kv.substringAfter('=', ""), "UTF-8")
                    } catch (e: Exception) {
                        kv.substringAfter('=', "")
                    }
                    when (k) {
                        "user-agent" -> m.addOption(":http-user-agent=$v")
                        "referer" -> m.addOption(":http-referrer=$v")
                    }
                }
            }
            m.setHWDecoderEnabled(true, false)
            p.setMedia(m)
            m.release()
            for (s in intent.getStringArrayListExtra("subs") ?: arrayListOf()) addSub(s, false)
            if (clean.startsWith("/")) for (s in Library.findSubs(clean)) s.path?.let { addSub(it, false) }
            p.setEventListener { ev ->
                when (ev.type) {
                    MediaPlayer.Event.Playing -> {
                        msgTv.visibility = View.GONE
                        if (startPos < 0) {
                            val h = History.get(historyKey)
                            if (Prefs.resume && h != null && h.pos > 10_000 && (h.dur <= 0 || h.pos < h.dur - 20_000)) {
                                p.setTime(h.pos)
                                toast("Resume from " + fmt(h.pos))
                            }
                            startPos = 0
                        } else if (startPos > 0) {
                            p.setTime(startPos)
                            startPos = 0
                        }
                    }
                    MediaPlayer.Event.Buffering -> {
                        if (ev.buffering < 100f) {
                            msgTv.visibility = View.VISIBLE
                            msgTv.text = "Buffering ${ev.buffering.toInt()}%"
                        } else msgTv.visibility = View.GONE
                    }
                    MediaPlayer.Event.EndReached -> {
                        History.update(historyKey, 0, p.length)
                        finish()
                    }
                    MediaPlayer.Event.EncounteredError -> {
                        ErrLog.append(this, "[vlc] cannot play $clean")
                        overlay.showMessage("Video playback error (VLC)", "VLC could not open this video.\n\n$clean", "OK", true)
                    }
                }
            }
            p.play()
            ui.post(tick)
        } catch (e: Throwable) {
            ErrLog.append(this, "[vlc] start failed: $e")
            overlay.showMessage("VLC engine error", e.toString(), "OK", true)
        }
    }

    private fun addSub(s: String, select: Boolean) {
        val u = if (s.startsWith("/")) Uri.fromFile(File(s)) else Uri.parse(s)
        mp?.addSlave(org.videolan.libvlc.interfaces.IMedia.Slave.Type.Subtitle, u, select)
    }

    private fun audioMenu() {
        val p = mp ?: return
        val tr = p.audioTracks ?: emptyArray()
        if (tr.isEmpty()) {
            toast("No audio tracks")
            return
        }
        val cur = p.audioTrack
        overlay.showChoice("Audio", tr.map { it.name ?: "Track ${it.id}" }, tr.indexOfFirst { it.id == cur }.coerceAtLeast(0)) { i ->
            p.setAudioTrack(tr[i].id)
        }
    }

    private fun subMenu() {
        val p = mp ?: return
        val tr = p.spuTracks ?: emptyArray()
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        for (t in tr) {
            labels.add(if (t.id == -1) "Off" else (t.name ?: "Track ${t.id}"))
            acts.add { p.setSpuTrack(t.id) }
        }
        if (tr.isEmpty()) {
            labels.add("Off")
            acts.add { p.setSpuTrack(-1) }
        }
        labels.add("Load subtitle from file…")
        acts.add {
            val i = Intent(Intent.ACTION_GET_CONTENT)
            i.type = "*/*"
            i.addCategory(Intent.CATEGORY_OPENABLE)
            @Suppress("DEPRECATION")
            startActivityForResult(i, 78)
        }
        labels.add("Subtitle delay +100 ms")
        acts.add { p.setSpuDelay(p.spuDelay + 100_000); toast("Delay ${p.spuDelay / 1000} ms") }
        labels.add("Subtitle delay −100 ms")
        acts.add { p.setSpuDelay(p.spuDelay - 100_000); toast("Delay ${p.spuDelay / 1000} ms") }
        val sel = tr.indexOfFirst { it.id == p.spuTrack }.coerceAtLeast(0)
        overlay.showChoice("Subtitles", labels, sel) { i -> acts[i]() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 78 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            val f = File(cacheDir, "vlcsub_" + System.currentTimeMillis() + ".srt")
            contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            addSub(f.absolutePath, true)
            toast("Subtitle loaded")
        } catch (e: Exception) {
            toast("Failed to read subtitle file")
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (overlay.isOpen) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_DOWN) {
            val osdOn = osd.visibility == View.VISIBLE
            when (e.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_BUTTON_X -> {
                    togglePlay(); showOsd(); return true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    jump(30_000); showOsd(); return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    jump(-10_000); showOsd(); return true
                }
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_Y -> {
                    showOsd(); audioMenu(); return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> if (!osdOn) {
                    jump(if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -10_000 else 10_000)
                    showOsd()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_A,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> if (!osdOn) {
                    showOsd()
                    seek.requestFocus()
                    return true
                }
            }
            if (osdOn) showOsd()
        }
        return super.dispatchKeyEvent(e)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (overlay.isOpen) {
            overlay.dismiss()
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onPause() {
        super.onPause()
        mp?.let { p ->
            if (p.length > 0) {
                var pos = p.time
                if (pos > p.length - 15_000) pos = 0
                History.update(historyKey, pos, p.length)
            }
            p.pause()
        }
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        try {
            wifiLock?.release()
        } catch (e: Exception) {
        }
        try {
            mp?.stop()
            mp?.detachViews()
            mp?.release()
            lib?.release()
        } catch (e: Throwable) {
        }
        mp = null
        lib = null
        super.onDestroy()
    }
}
