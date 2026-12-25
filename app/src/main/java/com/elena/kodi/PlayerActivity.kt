package com.elena.kodi

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.widget.Toast
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.SpannableStringBuilder
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** "Play with VLC" from a menu: the next playback opens in the built-in VLC engine. */
object EngineOnce {
    @Volatile private var at = 0L
    fun set() {
        at = System.currentTimeMillis()
    }

    /** True once, if "Play with VLC" was chosen in the last 3 minutes (torrents can take a while to start). */
    fun take(): Boolean {
        val v = at > 0 && System.currentTimeMillis() - at < 180_000
        at = 0L
        return v
    }
}

class PlayerActivity : Activity(), Player.Listener {
    private class Emb(val group: Tracks.Group, val index: Int, val label: String, val lang: String)

    private val ui = Handler(Looper.getMainLooper())
    private var player: Player? = null
    /** A non-ExoPlayer engine is playing (VLC or mpv). */
    private var useVlc = false
    /** …and it is mpv. */
    private var useMpv = false
    private var paths: List<String> = emptyList()

    private lateinit var gl: VideoGlView
    private lateinit var vrc: VrContainer
    private lateinit var ov: FrameLayout
    private lateinit var overlay: Overlay
    private lateinit var subTv: TextView
    private lateinit var titleTv: TextView
    private lateinit var clockTv: TextView
    private lateinit var endsTv: TextView
    private lateinit var playTv: TextView
    private var osdNav = false
    private var swallowUp = 0
    private lateinit var pauseTv: TextView
    private lateinit var curTv: TextView
    private lateinit var durTv: TextView
    private lateinit var statusTv: TextView
    private lateinit var msgTv: TextView
    private lateinit var seek: SeekBarView
    private lateinit var topPanel: LinearLayout
    private lateinit var bottomPanel: LinearLayout
    private lateinit var seekRow: LinearLayout
    private val osdBtns = ArrayList<TextView>()
    private var swX = 0f
    private var swY = 0f
    private var swPos = 0L
    private var swTarget = 0L
    private var swiping = false
    private lateinit var topBar: View
    /** The TV channel playing now (null = an ordinary video). */
    private var live: TvChannel? = null
    private lateinit var chBtn: TextView
    private val seekBtns = ArrayList<TextView>()
    private var httpFactory: androidx.media3.datasource.okhttp.OkHttpDataSource.Factory? = null
    /** Addresses of this channel that already failed since it was chosen. */
    private val liveTried = HashSet<String>()
    private lateinit var bottomBar: View

    private var curSurface: android.view.Surface? = null
    private var osdOn = false
    private var tickN = 0

    // sarikata
    private var subMode = 0 // 0 mati, 1 fail luar, 2 terbenam
    private var extSubs: List<SubSource> = emptyList()
    private var extIndex = -1
    private var cues: List<SubCue> = emptyList()
    private var embSubs: List<Emb> = emptyList()
    private var audios: List<Emb> = emptyList()
    private var curEmb: Emb? = null
    private var delayMs = 0L
    private var subLabel = "Off"
    private var subChosen = false
    private var lastSubKey = -1
    /** The user picked a subtitle (or Off) for this video: don't let auto-selection override it. */
    private var userPicked = false

    // ---- per-video subtitle memory: "off", "ext:<path or label>", "emb:<label>"
    private fun subPrefs() = getSharedPreferences("subpick", MODE_PRIVATE)
    private fun subKey(): String? = curPath()?.let { cleanUrl(it) }
    private fun rememberSub(v: String) {
        val k = subKey() ?: return
        subPrefs().edit().putString(k, v).apply()
    }
    private fun rememberedSub(): String? = subKey()?.let { subPrefs().getString(it, null) }
    private fun extKey(s: SubSource) = "ext:" + (s.path ?: s.label)

    /** Picked by the user from the menu or the toggle: remember it for next time. */
    private fun pickExternal(i: Int) {
        userPicked = true
        extSubs.getOrNull(i)?.let { rememberSub(extKey(it)) }
        selectExternal(i)
    }

    private fun pickEmbedded(e: Emb) {
        userPicked = true
        rememberSub("emb:" + e.label)
        selectEmbedded(e)
    }

    private fun pickOff() {
        userPicked = true
        if (subMode == 1) lastSubOn = extIndex
        rememberSub("off")
        setSubOff()
    }

    /** Re-applies what was chosen last time for this video. True when it decided (even "off"). */
    private fun applyRemembered(): Boolean {
        val r = rememberedSub() ?: return false
        if (r == "off") {
            if (subMode != 0) setSubOff() else setTextDisabled(true)
            return true
        }
        if (r.startsWith("ext:")) {
            val i = extSubs.indexOfFirst { extKey(it) == r }
            if (i >= 0) {
                if (!(subMode == 1 && extIndex == i)) selectExternal(i)
                return true
            }
        } else if (r.startsWith("emb:")) {
            val e = embSubs.firstOrNull { "emb:" + it.label == r }
            if (e != null) {
                if (curEmb !== e) selectEmbedded(e)
                return true
            }
        }
        return false
    }

    private fun isBound(label: String) = label.contains("Bound subtitle") || label.endsWith("(default)")

    private val hideRun = Runnable { if (!overlay.isOpen) hideOsd() }
    private val msgHide = Runnable { msgTv.visibility = View.GONE }
    private val tick = object : Runnable {
        override fun run() {
            onTick()
            ui.postDelayed(this, 100)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        goImmersive(this)
        try {
            // keep Wi-Fi at full speed while playing (power-save mode causes stutter on network streams)
            val wm = applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(
                if (Build.VERSION.SDK_INT >= 29) android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                else android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "elenakodi:play"
            ).also { it.setReferenceCounted(false); it.acquire() }
        } catch (e: Exception) {
        }
        val (list, index) = resolvePaths()
        if (list.isEmpty()) {
            finish()
            return
        }
        paths = list
        useVlc = intent.getBooleanExtra("vlc", false) || Prefs.engine == 2 || Prefs.engine == 3 || EngineOnce.take()
        useMpv = useVlc && (intent.getBooleanExtra("mpv", false) || (Prefs.engine == 3 && !intent.hasExtra("mpv")))
        buildUi()
        initPlayer(index)
        attachAiJob()
        applyAll()
    }

    private fun resolvePaths(): Pair<List<String>, Int> {
        val l = intent.getStringArrayListExtra("paths")
        if (l != null && l.isNotEmpty()) {
            return Pair(l.toList(), intent.getIntExtra("index", 0).coerceIn(0, l.size - 1))
        }
        val d = intent.data ?: return Pair(emptyList(), 0)
        val p = if (d.scheme == "file") (d.path ?: d.toString()) else d.toString()
        return Pair(listOf(p), 0)
    }

    private fun cleanUrl(p: String): String = p.substringBefore('|')

    private fun toUri(p: String): Uri {
        val c = cleanUrl(p)
        return if (c.startsWith("/")) Uri.fromFile(File(c)) else Uri.parse(c)
    }

    private fun headerMap(p: String): Map<String, String> {
        val out = HashMap<String, String>()
        if (!p.contains('|')) return out
        for (kv in p.substringAfter('|').split('&')) {
            val k = kv.substringBefore('=', "").trim()
            if (k.isEmpty()) continue
            out[k] = try {
                java.net.URLDecoder.decode(kv.substringAfter('=', ""), "UTF-8")
            } catch (e: Exception) {
                kv.substringAfter('=', "")
            }
        }
        return out
    }

    // ------------------------------------------------------------ UI

    private fun grad(top: Boolean): GradientDrawable {
        val a = Color.parseColor("#B0000000")
        val b = Color.parseColor("#00000000")
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            if (top) intArrayOf(a, b) else intArrayOf(b, a)
        )
    }

    private fun touchBtn(label: String, run: () -> Unit): TextView {
        val t = tv(this, label, 15f, Col.TEXT, true)
        t.setPadding(dp(14), dp(7), dp(14), dp(7))
        val sl = android.graphics.drawable.StateListDrawable()
        sl.addState(intArrayOf(android.R.attr.state_focused), rounded(Color.BLACK, dp(10).toFloat(), Color.WHITE, dp(3)))
        sl.addState(intArrayOf(), rounded(Color.parseColor("#F20B0F16"), dp(10).toFloat(), Col.ACCENT, dp(2)))
        t.background = sl
        t.isClickable = true
        t.isFocusable = true
        t.setOnClickListener {
            run()
            showOsd(true)
        }
        osdBtns.add(t)
        return t
    }

    private fun btnBg(compact: Boolean): android.graphics.drawable.Drawable {
        val sl = android.graphics.drawable.StateListDrawable()
        sl.addState(intArrayOf(android.R.attr.state_focused), rounded(Color.parseColor("#33FFFFFF"), dp(6).toFloat(), Color.WHITE, dp(2)))
        if (compact) sl.addState(intArrayOf(), rounded(Color.TRANSPARENT, dp(6).toFloat(), Color.TRANSPARENT, 0))
        else sl.addState(intArrayOf(), rounded(Color.parseColor("#F20B0F16"), dp(10).toFloat(), Col.ACCENT, dp(2)))
        return sl
    }

    private fun setTv(t: TextView, sp: Float) = t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp)

    /** Small Kodi-like OSD (full width, thin strips) when VR is off; big centered panels in VR. */
    private fun applyOsdStyle() {
        if (!::topPanel.isInitialized) return
        val c = !Prefs.vr
        fun side(w: View, v: Float) {
            val l = w as LinearLayout
            (l.getChildAt(0).layoutParams as LinearLayout.LayoutParams).weight = v
            (l.getChildAt(2).layoutParams as LinearLayout.LayoutParams).weight = v
            l.requestLayout()
        }
        side(topBar, if (c) 0f else 1f)
        side(bottomBar, if (c) 0f else 1f)
        (topBar.layoutParams as FrameLayout.LayoutParams).topMargin = if (c) 0 else dp(36)
        (bottomBar.layoutParams as FrameLayout.LayoutParams).bottomMargin = if (c) 0 else dp(30)
        topPanel.setBackgroundColor(Color.parseColor(if (c) "#99000000" else "#CC1A1A1A"))
        bottomPanel.setBackgroundColor(Color.parseColor(if (c) "#99262626" else "#CC3A3A3A"))
        topPanel.setPadding(dp(if (c) 14 else 24), dp(if (c) 3 else 10), dp(if (c) 14 else 24), dp(if (c) 3 else 10))
        bottomPanel.setPadding(dp(if (c) 14 else 24), dp(if (c) 2 else 12), dp(if (c) 14 else 24), dp(if (c) 2 else 12))
        setTv(clockTv, if (c) 12f else 15f)
        setTv(titleTv, if (c) 13f else 18f)
        setTv(endsTv, if (c) 12f else 15f)
        setTv(curTv, if (c) 12f else 15f)
        setTv(durTv, if (c) 12f else 15f)
        setTv(pauseTv, if (c) 12f else 15f)
        setTv(statusTv, if (c) 10f else 12f)
        for (b in osdBtns) {
            setTv(b, if (c) 13f else 15f)
            b.setPadding(dp(if (c) 9 else 14), dp(if (c) 3 else 7), dp(if (c) 9 else 14), dp(if (c) 3 else 7))
            b.background = btnBg(c)
        }
        (seekRow.layoutParams as LinearLayout.LayoutParams).topMargin = dp(if (c) 0 else 8)
        topBar.requestLayout()
        bottomBar.requestLayout()
    }

    private fun buildUi() {
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        gl = VideoGlView(this)
        root.addView(gl, FrameLayout.LayoutParams(MATCH, MATCH))
        vrc = VrContainer(this)
        root.addView(vrc, FrameLayout.LayoutParams(MATCH, MATCH))
        ov = FrameLayout(this)
        ov.isClickable = true
        ov.setOnClickListener { if (osdOn) hideOsd() else showOsd(true) }
        ov.setOnTouchListener { _, e -> overlayTouch(e) }
        vrc.addView(ov, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(root)

        subTv = TextView(this)
        subTv.gravity = Gravity.CENTER
        subTv.visibility = View.GONE
        ov.addView(subTv, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))

        val panelBg = Color.parseColor("#CC1A1A1A")
        fun centered(panel: View): LinearLayout {
            val w = LinearLayout(this)
            w.orientation = LinearLayout.HORIZONTAL
            w.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            w.addView(panel, LinearLayout.LayoutParams(0, WRAP, 4f))
            w.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            return w
        }

        // top panel: clock | title | ends
        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setBackgroundColor(panelBg)
        topPanel = top
        top.setPadding(dp(24), dp(10), dp(24), dp(10))
        clockTv = tv(this, "", 15f, Col.TEXT)
        titleTv = tv(this, "", 18f, Col.TEXT, false)
        titleTv.maxLines = 1
        titleTv.gravity = Gravity.CENTER
        titleTv.ellipsize = android.text.TextUtils.TruncateAt.END
        endsTv = tv(this, "", 15f, Col.DIM)
        endsTv.gravity = Gravity.END
        top.addView(clockTv, LinearLayout.LayoutParams(0, WRAP, 1f))
        top.addView(titleTv, LinearLayout.LayoutParams(0, WRAP, 2f))
        top.addView(endsTv, LinearLayout.LayoutParams(0, WRAP, 1f))
        val topWrap = centered(top)
        ov.addView(topWrap, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP).also { it.topMargin = dp(36) })
        topBar = topWrap

        // bottom panel: transport buttons (+ Subtitles / Audio beside Menu), then seek row
        val bottom = LinearLayout(this)
        bottom.orientation = LinearLayout.VERTICAL
        bottom.setBackgroundColor(Color.parseColor("#CC3A3A3A"))
        bottomPanel = bottom
        bottom.setPadding(dp(24), dp(12), dp(24), dp(12))

        val r2 = LinearLayout(this)
        r2.gravity = Gravity.CENTER
        playTv = touchBtn("▶") { handleAct(Act.PLAY_PAUSE, 0) }
        val btns = listOf<Pair<String, () -> Unit>>(
            Pair("■") { handleAct(Act.EXIT, 0) },
            Pair("|◀") { handleAct(Act.PREV, 0) },
            Pair("◀◀") { handleAct(Act.SEEK_BACK, 0) },
            Pair("▶▶") { handleAct(Act.SEEK_FWD, 0) },
            Pair("▶|") { handleAct(Act.NEXT, 0) },
            Pair("≡") { handleAct(Act.QUICK_MENU, 0) },
            Pair("Subtitles") { handleAct(Act.SUB_MENU, 0) },
            Pair("Audio") { handleAct(Act.AUDIO_MENU, 0) },
            Pair("Channels") { showChannelList() },
            Pair("") { showCastMenu() }
        )
        for ((i, bt) in btns.withIndex()) {
            if (i == 3) {
                val lp = LinearLayout.LayoutParams(WRAP, WRAP)
                lp.leftMargin = dp(8)
                r2.addView(playTv, lp)
            }
            val lp = LinearLayout.LayoutParams(WRAP, WRAP)
            lp.leftMargin = dp(8)
            val tb = touchBtn(bt.first, bt.second)
            if (bt.first == "Channels") {
                chBtn = tb
                tb.visibility = View.GONE
            }
            if (i == 2 || i == 3) seekBtns.add(tb)
            if (bt.first.isEmpty()) {
                // the Cast symbol (no text): a small screen with waves
                val d = CastIcon(Color.WHITE)
                d.setBounds(0, 0, dp(26), dp(22))
                tb.setCompoundDrawables(d, null, null, null)
                tb.contentDescription = "Cast"
            }
            r2.addView(tb, lp)
        }
        bottom.addView(r2, LinearLayout.LayoutParams(MATCH, WRAP))

        val r1 = LinearLayout(this)
        seekRow = r1
        r1.gravity = Gravity.CENTER_VERTICAL
        pauseTv = tv(this, "❚❚", 15f, Col.TEXT)
        curTv = tv(this, "00:00", 15f)
        durTv = tv(this, "-00:00", 15f)
        seek = SeekBarView(this)
        seek.isFocusable = true
        seek.onScrub = { f ->
            val p = player
            if (p != null && p.duration != C.TIME_UNSET && live == null) {
                curTv.text = fmtTime((f * p.duration).toLong())
                showOsd(false)
            }
        }
        seek.onSeek = { f ->
            val p = player
            if (p != null && p.duration != C.TIME_UNSET && live == null) p.seekTo((f * p.duration).toLong())
        }
        r1.addView(pauseTv)
        val clp = LinearLayout.LayoutParams(WRAP, WRAP)
        clp.leftMargin = dp(14)
        r1.addView(curTv, clp)
        val slp = LinearLayout.LayoutParams(0, dp(34), 1f)
        slp.leftMargin = dp(12)
        slp.rightMargin = dp(12)
        r1.addView(seek, slp)
        r1.addView(durTv)
        r1.addView(tv(this, "♪", 15f, Col.DIM), LinearLayout.LayoutParams(WRAP, WRAP).also { it.leftMargin = dp(14) })
        bottom.addView(r1, LinearLayout.LayoutParams(MATCH, WRAP).also { it.topMargin = dp(8) })

        statusTv = tv(this, "", 12f, Col.DIM)
        statusTv.maxLines = 1
        statusTv.gravity = Gravity.CENTER
        statusTv.ellipsize = android.text.TextUtils.TruncateAt.END
        bottom.addView(statusTv, LinearLayout.LayoutParams(MATCH, WRAP).also { it.topMargin = dp(4) })
        val botWrap = centered(bottom)
        ov.addView(botWrap, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).also { it.bottomMargin = dp(30) })
        bottomBar = botWrap

        msgTv = tv(this, "", 18f, Col.TEXT, true)
        msgTv.background = rounded(Color.parseColor("#F20B0F16"), dp(10).toFloat(), Col.ACCENT, dp(2))
        msgTv.setPadding(dp(16), dp(8), dp(16), dp(8))
        msgTv.visibility = View.GONE
        val mlp = FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        mlp.topMargin = dp(70)
        ov.addView(msgTv, mlp)

        overlay = Overlay(this, ov)
        applyOsdStyle()
        hideOsd()
    }

    // touch: tap = show/hide OSD, horizontal swipe = fast forward / backward (only when VR is off)
    private fun overlayTouch(e: MotionEvent): Boolean {
        if (Prefs.vr) return false
        val p = player ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swX = e.x
                swY = e.y
                swPos = p.currentPosition
                swiping = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - swX
                val dy = e.y - swY
                if (!swiping && Math.abs(dx) > dp(24) && Math.abs(dx) > Math.abs(dy) * 1.4f) swiping = true
                if (live != null) {
                    // live TV: a swipe changes the channel
                    if (swiping) swTarget = if (dx < 0) 1L else -1L
                    return true
                }
                if (swiping) {
                    val dur = if (p.duration == C.TIME_UNSET) Long.MAX_VALUE else p.duration
                    val w = ov.width.coerceAtLeast(1)
                    val delta = (dx / w * 150_000f).toLong()
                    swTarget = (swPos + delta).coerceIn(0L, if (dur == Long.MAX_VALUE) Long.MAX_VALUE else dur)
                    val sign = if (delta >= 0) "+" else "-"
                    toast("$sign${fmtTime(Math.abs(delta))}   →   ${fmtTime(swTarget)}")
                    showOsd(false)
                    if (dur != Long.MAX_VALUE && dur > 0) seek.progress = swTarget.toFloat() / dur
                    curTv.text = fmtTime(swTarget)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (swiping && live != null) {
                    zap(swTarget.toInt())
                } else if (swiping) {
                    p.seekTo(swTarget)
                    showOsd(true)
                } else if (osdOn) hideOsd() else showOsd(true)
                swiping = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                swiping = false
                return true
            }
        }
        return true
    }

    private fun toast(t: String) {
        msgTv.text = t
        msgTv.visibility = View.VISIBLE
        ui.removeCallbacks(msgHide)
        ui.postDelayed(msgHide, 1800)
    }

    private fun showOsd(autoHide: Boolean) {
        osdOn = true
        topBar.visibility = View.VISIBLE
        bottomBar.visibility = View.VISIBLE
        updateOsd()
        ui.removeCallbacks(hideRun)
        if (autoHide && player?.isPlaying == true) ui.postDelayed(hideRun, if (osdNav) 8000 else 4000)
    }

    private fun enterNav() {
        osdNav = true
        showOsd(true)
        playTv.requestFocusFromTouch()
    }

    private fun exitNav() {
        hideOsd()
    }

    private fun navKey(e: KeyEvent, t: Int): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN) showOsd(true)
        if ((t == KeyEvent.KEYCODE_DPAD_LEFT || t == KeyEvent.KEYCODE_DPAD_RIGHT) && seek.isFocused) {
            if (e.action == KeyEvent.ACTION_DOWN) {
                seekBy((if (t == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1) * Prefs.seekSmall * 1000L)
            }
            return true
        }
        val handled = super.dispatchKeyEvent(KeyEvent(e.downTime, e.eventTime, e.action, t, e.repeatCount, e.metaState))
        if (!handled && e.action == KeyEvent.ACTION_DOWN && t != KeyEvent.KEYCODE_DPAD_CENTER) moveFocus(t)
        return true
    }

    private fun hideOsd() {
        osdOn = false
        osdNav = false
        currentFocus?.clearFocus()
        topBar.visibility = View.GONE
        bottomBar.visibility = View.GONE
        ui.removeCallbacks(hideRun)
    }

    private fun updateOsd() {
        val p = player ?: return
        val pos = p.currentPosition
        val dur = if (p.duration == C.TIME_UNSET) 0L else p.duration
        curTv.text = fmtTime(pos)
        durTv.text = "-" + fmtTime((dur - pos).coerceAtLeast(0))
        playTv.text = if (p.isPlaying) "❚❚" else "▶"
        pauseTv.text = if (p.isPlaying) "▶" else "❚❚"
        val spd = p.playbackParameters.speed.coerceAtLeast(0.1f)
        endsTv.text = "Ends: " + SimpleDateFormat("HH:mm", Locale.getDefault())
            .format(Date(System.currentTimeMillis() + ((dur - pos).coerceAtLeast(0) / spd).toLong()))
        if (!seek.dragging && !swiping) seek.progress = if (dur > 0) pos.toFloat() / dur else 0f
        clockTv.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        val sb = StringBuilder()
        sb.append(if (p.isPlaying) "▶" else "❚❚")
        sb.append("   ${p.currentMediaItemIndex + 1}/${paths.size}")
        val sp = p.playbackParameters.speed
        if (sp != 1f) sb.append("   ${sp}x")
        sb.append("   Subtitles: $subLabel")
        if (subMode == 1 && delayMs != 0L) sb.append(String.format(" (%+.1fs)", delayMs / 1000.0))
        if (Prefs.vr) sb.append("   VR")
        statusTv.text = sb.toString()
        live?.let { liveOsd(it) }
    }

    private fun applySubStyle() {
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, Prefs.subSize.toFloat())
        subTv.setTextColor(Cfg.subColorVals[Prefs.subColor.coerceIn(0, Cfg.subColorVals.size - 1)])
        val bgc = Cfg.subBgVals[Prefs.subBg.coerceIn(0, Cfg.subBgVals.size - 1)]
        subTv.background = rounded(bgc, dp(4).toFloat())
        subTv.setPadding(dp(10), dp(3), dp(10), dp(3))
        subTv.typeface = if (Prefs.subOutline) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        if (Prefs.subOutline) subTv.setShadowLayer(dp(4).toFloat(), 0f, 0f, Color.BLACK)
        else subTv.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        val dm = resources.displayMetrics
        subTv.maxWidth = (dm.widthPixels * (if (Prefs.vr) 0.42f else 0.82f)).toInt()
        val lp = subTv.layoutParams as FrameLayout.LayoutParams
        lp.bottomMargin = (dm.heightPixels * Prefs.subPos / 100f).toInt()
        subTv.layoutParams = lp
    }

    private fun applyAll() {
        gl.configure(
            Prefs.vr, Prefs.vr3d, Cfg.ratioVals[Prefs.vrRatio.coerceIn(0, Cfg.ratioVals.size - 1)],
            Prefs.videoZoom(), Prefs.offsets(), Prefs.frame(), Prefs.aspect
        )
        applyOsdStyle()
        vrc.configure(Prefs.vr, Prefs.uiScale(), Prefs.offsets(), Prefs.frame(), VrGuide.on)
        applySubStyle()
    }

    // ------------------------------------------------------------ pemain

    private fun initPlayer(startIndex: Int) {
        if (useMpv) {
            val mp = try {
                MpvEngine(this, headerMap(paths[startIndex]), gl)
            } catch (e: Throwable) {
                ErrLog.append(this, "[mpv] engine failed: $e")
                toast("mpv engine failed to start, using VLC")
                useMpv = false
                null
            }
            if (mp != null) {
                mp.addListener(this)
                startWith(mp, startIndex)
                toast("mpv engine")
                return
            }
        }
        if (useVlc) {
            val vp = try {
                VlcEngine(this, headerMap(paths[startIndex]), gl, vlcHw())
            } catch (e: Throwable) {
                ErrLog.append(this, "[vlc] engine failed: $e")
                toast("VLC engine failed to start, using the normal engine")
                useVlc = false
                null
            }
            if (vp != null) {
                vp.addListener(this)
                startWith(vp, startIndex)
                toast("VLC engine")
                return
            }
        }
        val rf = DefaultRenderersFactory(this)
            .setExtensionRendererMode(Prefs.ffmpeg.coerceIn(0, 2))
            .setEnableDecoderFallback(true)
        val http = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(Http.client)
        httpFactory = http
        setHttpHeaders(paths[startIndex])
        val msf = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
            androidx.media3.datasource.DefaultDataSource.Factory(this, http)
        )
        // Bigger read-ahead buffer (like Kodi's cache) and a realistic starting bandwidth guess:
        // the defaults start at low quality and switch up slowly, which feels like extra buffering.
        val lc = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(40_000, 120_000, 1_500, 4_000)
            .setTargetBufferBytes(64 * 1024 * 1024)
            .setBackBuffer(20_000, false)
            .build()
        val bm = androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.Builder(this)
            .setInitialBitrateEstimate(25_000_000L)
            .build()
        val p = ExoPlayer.Builder(this, rf).setMediaSourceFactory(msf)
            .setLoadControl(lc).setBandwidthMeter(bm).build()
        p.setAudioAttributes(AudioAttributes.DEFAULT, true)
        p.setHandleAudioBecomingNoisy(true)
        p.addListener(this)
        val audioLang = Cfg.langCodes[Prefs.audioLang.coerceIn(0, Cfg.langCodes.size - 1)]
        val subLang = Cfg.langCodes[Prefs.subLang.coerceIn(0, Cfg.langCodes.size - 1)]
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(if (audioLang.isEmpty()) null else audioLang)
            .setPreferredTextLanguage(if (subLang.isEmpty()) null else subLang)
            .build()
        startWith(p, startIndex)
    }

    private fun setHttpHeaders(path: String) {
        val h = headerMap(path)
        val ua = h.keys.firstOrNull { it.equals("User-Agent", true) }
        httpFactory?.setUserAgent(if (ua != null) h[ua] else "Kodi/21.0 (Linux; Android) ElenaKodi")
        httpFactory?.setDefaultRequestProperties(h.filterKeys { it != ua })
    }

    private fun startWith(p: Player, startIndex: Int) {
        player = p

        gl.surfaceListener = { s ->
            val old = curSurface
            curSurface = s
            player?.setVideoSurface(s)
            if (old != null) ui.postDelayed({ old.release() }, 1000)
        }

        val first = paths[startIndex]
        val tvCh = TvSession.find(first)
        val h = if (tvCh != null) null else History.get(first)
        val extraSubs = intent.getStringArrayListExtra("subs") ?: arrayListOf()
        val forced = if (tvCh != null) -1L else intent.getLongExtra("pos", -1L)
        val resumeAt = if (Prefs.resume && h != null && h.pos > 10_000 && (h.dur <= 0 || h.pos < h.dur - 20_000)) h.pos else 0L

        fun begin(startPos: Long) {
            onNewItem(first)
            p.setMediaItems(paths.map { MediaItem.fromUri(toUri(it)) }, startIndex, if (tvCh != null) C.TIME_UNSET else startPos)
            p.setPlaybackSpeed(if (tvCh != null) 1f else Cfg.speeds[Prefs.speed.coerceIn(0, Cfg.speeds.size - 1)])
            p.prepare()
            p.playWhenReady = true
            ui.post(tick)
            for (u in extraSubs) loadRemoteSub(u)
        }

        when {
            forced > 0 -> begin(forced)
            // switching engine (the "pos" extra is always sent then): carry on silently, do not ask again
            resumeAt > 0 && intent.hasExtra("pos") -> {
                toast("Resume from ${fmtTime(resumeAt)}")
                begin(resumeAt)
            }
            // opening a video that has a resume point: ask first
            resumeAt > 0 -> {
                val name = intent.getStringExtra("title")?.takeIf { it.isNotBlank() } ?: titleOf(cleanUrl(first))
                overlay.showChoice(
                    name, listOf("Resume from ${fmtTime(resumeAt)}", "Start from beginning"), 0,
                    { finish() } // Back = do not play
                ) { i ->
                    if (i == 0) {
                        begin(resumeAt)
                    } else {
                        History.remove(first) // starting over drops the old resume point
                        begin(0L)
                    }
                }
            }
            else -> begin(0L)
        }
    }

    private fun loadRemoteSub(u: String, saveLang: String? = null) {
        Thread {
            try {
                val bytes = SubSearch.download(u)
                var name = u.substringBefore('?').substringAfterLast('/').ifEmpty { "sarikata.srt" }
                if (saveLang != null) {
                    name = "${SubSearch.langName(saveLang)} (online)"
                    saveSubToDisk(bytes, saveLang)
                }
                ui.post {
                    extSubs = extSubs + SubSource(name, name.lowercase(), null, bytes)
                    pickExternal(extSubs.size - 1)
                }
            } catch (e: Exception) {
                // abaikan
            }
        }.start()
    }

    /** Keep the downloaded subtitle next to the video (found again automatically next time). */
    private fun saveSubToDisk(bytes: ByteArray, lang: String) {
        val cp = curPath()?.let { cleanUrl(it) }
        var dir: File? = null
        var base = "subtitle"
        if (cp != null && cp.startsWith("/")) {
            val v = File(cp)
            dir = v.parentFile
            base = v.nameWithoutExtension
        } else {
            base = (intent.getStringExtra("title") ?: "subtitle").replace(Regex("[^A-Za-z0-9._ -]"), "_")
        }
        val targets = listOfNotNull(dir, File(getExternalFilesDir(null) ?: filesDir, "subs"))
        for (d in targets) {
            try {
                d.mkdirs()
                File(d, "$base.$lang.srt").writeBytes(bytes)
                ui.post { toast("Subtitle saved: ${d.name}/$base.$lang.srt") }
                return
            } catch (e: Exception) {
            }
        }
    }

    private fun promptText(title: String, def: String, cb: (String) -> Unit) {
        if (Prefs.inAppKeyboard) {
            overlay.showKeyboard(title, def) { v -> v.trim().takeIf { it.isNotEmpty() }?.let(cb) }
            return
        }
        val et = android.widget.EditText(this)
        et.setText(def)
        et.setSingleLine(true)
        android.app.AlertDialog.Builder(this).setTitle(title).setView(et)
            .setPositiveButton("OK") { _, _ -> et.text.toString().trim().takeIf { it.isNotEmpty() }?.let(cb) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun searchSubsOnline() {
        // downloaded from Stremio: we know the exact title/episode, same list Stremio shows
        val cp = curPath()?.let { cleanUrl(it) }
        val meta = cp?.let { SubBind.metaFor(it) }
        if (meta != null) {
            val parts = meta.second.split(':')
            val t = SubSearch.Title(parts[0], meta.first, titleOf(cp), "")
            listSubs(t, parts.getOrNull(1)?.toIntOrNull() ?: 0, parts.getOrNull(2)?.toIntOrNull() ?: 0)
            return
        }
        val raw = intent.getStringExtra("title")?.takeIf { it.isNotEmpty() } ?: titleOf(curPath() ?: "")
        val g = SubSearch.guess(raw)
        val fromFile = curPath()?.let { SubSearch.guess(titleOf(cleanUrl(it))) }
        val best = if (g.first.length >= 2) g else (fromFile ?: g)
        subTitleSearch(best.first, best.second, best.third)
    }

    private fun subTitleSearch(query: String, s0: Int, e0: Int) {
        val st = overlay.showMessage("Subtitles", "Searching \"$query\"…", null)
        Thread {
            val res = SubSearch.findTitles(query)
            ui.post {
                overlay.dismiss()
                val labels = res.map { "${it.name} ${if (it.year.isNotEmpty()) "(${it.year})" else ""} · ${it.type}" } + "Type another name…"
                if (res.isEmpty()) {
                    overlay.showChoice("No title found for \"$query\"", listOf("Type another name…"), 0) {
                        promptText("Search title", query) { q -> subTitleSearch(q, s0, e0) }
                    }
                } else overlay.showChoice("Which title?", labels, 0) { i ->
                    if (i >= res.size) promptText("Search title", query) { q -> subTitleSearch(q, s0, e0) }
                    else pickEpisodeThenSubs(res[i], s0, e0)
                }
            }
        }.start()
    }

    private fun pickEpisodeThenSubs(t: SubSearch.Title, s0: Int, e0: Int) {
        if (t.type != "series") return listSubs(t, 0, 0)
        if (s0 > 0 && e0 > 0) return listSubs(t, s0, e0)
        promptText("Season x Episode (e.g. 1x3)", "1x1") { v ->
            val m = Regex("(\\d+)\\D+(\\d+)").find(v)
            if (m == null) toast("Use format 1x3") else listSubs(t, m.groupValues[1].toInt(), m.groupValues[2].toInt())
        }
    }

    private fun listSubs(t: SubSearch.Title, season: Int, ep: Int) {
        overlay.showMessage("Subtitles", "Getting subtitle list…", null)
        Thread {
            val subs = SubSearch.subtitles(t, season, ep)
            ui.post {
                overlay.dismiss()
                if (subs.isEmpty()) {
                    overlay.showMessage("Subtitles", "No subtitles found for ${t.name}${if (t.type == "series") " S${season}E$ep" else ""}.")
                    return@post
                }
                val byLang = subs.groupBy { it.lang }
                val pref = listOf("may", "msa", "ms", "ind", "eng", "en")
                val langs = byLang.keys.sortedWith(compareBy({ val i = pref.indexOf(it.lowercase()); if (i < 0) 99 else i }, { it }))
                overlay.showChoice("Language", langs.map { "${SubSearch.langName(it)}  (${byLang.getValue(it).size})" }, 0) { li ->
                    val l = langs[li]
                    val files = byLang.getValue(l).take(25)
                    overlay.showChoice("${SubSearch.langName(l)}: pick a file", files.mapIndexed { i, _ -> "${SubSearch.langName(l)} #${i + 1}" }, 0) { fi ->
                        toast("Downloading subtitle…")
                        loadRemoteSub(files[fi].url, l)
                    }
                }
            }
        }.start()
    }

    /** Cast button: pick a paired device that plays this same video too, starting from where this one is now. */
    private fun showCastMenu() {
        val p = player ?: return
        val cur = curPath() ?: return
        val title = (intent.getStringExtra("title")?.takeIf { it.isNotBlank() } ?: titleOf(cleanUrl(cur)))
        val pos = p.currentPosition
        // work out where the video really lives, so the other device can reach it
        var from = ""      // device that owns the file ("" = a web address)
        var path = ""
        val u = cleanUrl(cur)
        if (u.startsWith("http://127.0.0.1:") && u.contains("/f/")) {
            val up = Uri.parse(u)
            from = up.pathSegments.getOrNull(1) ?: ""
            path = up.getQueryParameter("path") ?: ""
        } else if (u.startsWith("http://127.0.0.1") || u.startsWith("http://localhost") || u.startsWith("content:")) {
            overlay.showMessage("Cast", "This video is served from inside this app (a torrent or another app's file), so another device cannot reach it. Cast works for files and internet links.")
            return
        } else if (u.startsWith("http://") || u.startsWith("https://")) {
            path = u
        } else {
            path = u.removePrefix("file://")
            from = "self"
        }
        if (path.isEmpty()) return
        val st = overlay.showMessage("Cast", "Looking for paired devices…", null)
        Thread {
            val devs = try { Peers.all(this) } catch (e: Exception) { emptyList() }
            val me = if (from == "self") Peers.selfId(this) else ""
            runOnUiThread {
                overlay.dismiss()
                if (devs.isEmpty()) {
                    overlay.showMessage("Cast", "No paired device. Pair another device in Shadow Explorer first.")
                    return@runOnUiThread
                }
                if (from == "self" && me.isEmpty()) {
                    overlay.showMessage("Cast", "Update Shadow Explorer on this device (it must tell Shadow Kodi its own name) and try again.")
                    return@runOnUiThread
                }
                overlay.showChoice("Cast to…", devs.map { it.name }, 0) { i ->
                    val t = devs[i]
                    val src = if (from == "self") me else from
                    // a file that already lives on the target device is simply played from there
                    val fromSend = if (src == t.id) "" else src
                    toast("Sending to ${t.name}…")
                    Thread {
                        val err = try { Peers.cast(t, fromSend, path, title, pos); null } catch (e: Exception) { e.message ?: "Failed" }
                        runOnUiThread {
                            if (err == null) toast("Playing on ${t.name} too") else overlay.showMessage("Cast", "Could not cast: $err\n\nUpdate Shadow Explorer on ${t.name} if it is old, and make sure it is switched on.")
                        }
                    }.start()
                }
            }
        }.start()
    }

    private fun curPath(): String? = paths.getOrNull(player?.currentMediaItemIndex ?: 0)

    private fun onNewItem(path: String) {
        live = TvSession.find(path)
        chBtn.visibility = if (live != null) View.VISIBLE else View.GONE
        for (b in seekBtns) b.visibility = if (live != null) View.GONE else View.VISIBLE
        subMode = 0
        extIndex = -1
        cues = emptyList()
        embSubs = emptyList()
        curEmb = null
        subChosen = false
        userPicked = false
        lastSubOn = -1
        delayMs = 0L
        subLabel = "Off"
        lastSubKey = -1
        extSubs = (if (Prefs.subExt) Library.findSubs(cleanUrl(path)) else emptyList()) + savedOnlineSubs(path)
        loadEmbeddedForVlc(path)
        if (::subTv.isInitialized) setSubText(null)
        if (::titleTv.isInitialized) {
            titleTv.text = intent.getStringExtra("title")?.takeIf { it.isNotEmpty() } ?: titleOf(cleanUrl(path))
        }
        val p = player
        if (p != null) {
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .build()
        }
    }

    private fun resumeIfAny(path: String, p: Player) {
        if (!Prefs.resume) return
        val e = History.get(path) ?: return
        if (e.pos > 10_000 && (e.dur <= 0 || e.pos < e.dur - 20_000)) {
            p.seekTo(e.pos)
            toast("Resume from ${fmtTime(e.pos)}")
        }
    }

    private fun saveHistory() {
        if (live != null) return
        val p = player ?: return
        if (p.playbackState == Player.STATE_IDLE) return
        val path = curPath() ?: return
        val dur = if (p.duration == C.TIME_UNSET) 0L else p.duration
        var pos = p.currentPosition
        if (dur > 0 && pos > dur - 15_000) pos = 0
        History.update(path, pos, dur)
    }

    private fun onTick() {
        val p = player ?: return
        tickN++
        if (subMode == 1) updateExternalSub(p.currentPosition)
        if (osdOn && tickN % 5 == 0) updateOsd()
        if (tickN % 50 == 0) saveHistory()
    }

    // ------------------------------------------------------------ Player.Listener

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED && live != null) {
            liveProblem("The channel stopped sending.", "")
            return
        }
        if (playbackState == Player.STATE_ENDED) {
            val p = player
            if (p == null || !p.hasNextMediaItem()) {
                History.update(curPath() ?: "", 0, 0)
                finish()
            }
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        showOsd(isPlaying)
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        gl.setVideoSize(videoSize.width, videoSize.height, videoSize.pixelWidthHeightRatio)
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val p = player ?: return
        val path = paths.getOrNull(p.currentMediaItemIndex) ?: return
        onNewItem(path)
        if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
            reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        ) {
            resumeIfAny(path, p)
        }
    }

    override fun onCues(cueGroup: CueGroup) {
        if (subMode != 2) return
        val sb = SpannableStringBuilder()
        for (c in cueGroup.cues) {
            val t = c.text ?: continue
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(t)
        }
        setSubText(if (sb.isEmpty()) null else sb)
    }

    private var autoVlcDone = false
    @Volatile private var embedJob = 0

    /**
     * The VLC engine (used for HEVC 10-bit etc.) does not draw embedded subtitles on our video surface,
     * so the text subtitle tracks of an .mkv are read out once (cached) and shown by our own renderer.
     */
    private fun loadEmbeddedForVlc(path: String) {
        val cp = cleanUrl(path)
        if (!useVlc) return
        val low = cp.lowercase()
        val isMkv = cp.startsWith("/") && low.endsWith(".mkv")
        val isMp4 = cp.startsWith("/") && (low.endsWith(".mp4") || low.endsWith(".m4v") || low.endsWith(".mov"))
        val peerUrl = !cp.startsWith("/") && cp.startsWith("http://127.0.0.1:") && cp.contains("/f/")
        if (!isMkv && !isMp4 && !peerUrl) return
        if (!peerUrl && !File(cp).isFile) return
        val my = ++embedJob
        toast("Reading embedded subtitles…")
        Thread {
            val list = try {
                val cancelled = { my != embedJob || isFinishing }
                if (isMkv) MkvSubs.cached(this, File(cp), cancelled)
                else if (isMp4) EmbeddedSubs.mp4(this, File(cp), cancelled)
                else {
                    // a video on a paired device: only mp4 / mkv have subtitles we can read
                    val up = Uri.parse(cp)
                    val pid = up.pathSegments.getOrNull(1) ?: ""
                    val rp = up.getQueryParameter("path") ?: ""
                    val rl = rp.lowercase()
                    val peer = Peers.find(this, pid)
                    if (peer == null || !(rl.endsWith(".mkv") || rl.endsWith(".mp4") || rl.endsWith(".m4v") || rl.endsWith(".mov"))) emptyList()
                    else EmbeddedSubs.peer(this, peer, rp, cancelled)
                }
            } catch (e: Throwable) {
                emptyList()
            }
            ui.post {
                if (my != embedJob || curPath()?.let { cleanUrl(it) } != cp) return@post
                if (list.isEmpty()) return@post
                extSubs = list.map { (label, file) -> SubSource(label, label.lowercase(), file.absolutePath, null) } + extSubs
                toast("${list.size} embedded subtitle${if (list.size > 1) "s" else ""} ready — see Subtitles")
                if (!userPicked && !applyRemembered() && subMode == 0) {
                    // a subtitle bound into the file is marked default: show it straight away
                    val bound = extSubs.indexOfFirst { isBound(it.label) }
                    val code = Cfg.langCodes.getOrElse(Prefs.subLang) { "" }
                    val want = if (code.isEmpty()) "" else SubSearch.langName(code).lowercase()
                    val i = if (bound >= 0) bound else if (Prefs.subAuto) extSubs.indexOfFirst { want.isNotEmpty() && it.lang.contains(want) } else -1
                    if (i >= 0) selectExternal(i)
                }
            }
        }.start()
    }

    /**
     * Auto engine: as soon as ExoPlayer reports that this phone cannot decode the video (or any of the
     * audio tracks), continue in VLC right away instead of waiting for an error.
     */
    private fun checkNeedsVlc(tracks: Tracks): Boolean {
        if (useVlc || autoVlcDone || Prefs.engine != 0 || tracks.groups.isEmpty()) return false
        val vid = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
        val aud = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        val videoBad = vid.isNotEmpty() && vid.none { g -> (0 until g.length).any { g.isTrackSupported(it) } }
        val audioBad = aud.isNotEmpty() && aud.none { g -> (0 until g.length).any { g.isTrackSupported(it) } }
        if (!videoBad && !audioBad) return false
        autoVlcDone = true
        val what = if (videoBad) "video" else "audio"
        ErrLog.append(this, "[ui] ExoPlayer cannot decode the $what of ${curPath()} — switching to VLC")
        toast("This phone can't decode the $what here — switching to VLC")
        ui.post { openInVlc(software = videoBad) }
        return true
    }

    override fun onTracksChanged(tracks: Tracks) {
        if (checkNeedsVlc(tracks)) return
        val s = ArrayList<Emb>()
        val a = ArrayList<Emb>()
        for (g in tracks.groups) {
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                val lang = f.language ?: ""
                if (g.type == C.TRACK_TYPE_TEXT) {
                    s.add(Emb(g, i, trackLabel(f, s.size, false), lang))
                } else if (g.type == C.TRACK_TYPE_AUDIO) {
                    val sup = if (g.isTrackSupported(i)) "" else " (no decoder)"
                    a.add(Emb(g, i, trackLabel(f, a.size, true) + sup, lang))
                }
            }
        }
        embSubs = if (useVlc) emptyList() else s
        audios = a
        autoSelectSub()
    }

    override fun onPlayerError(error: PlaybackException) {
        if (useMpv && !switchingEngine) {
            ErrLog.append(this, "[ui] mpv could not play ${curPath()} — trying VLC")
            toast("mpv couldn't play this — trying VLC")
            openAlt(mpv = false)
            return
        }
        if (live != null && !useVlc && liveError(error)) return
        val url = paths.getOrNull(player?.currentMediaItemIndex ?: 0)?.substringBefore('|') ?: ""
        val host = try { Uri.parse(url).host ?: "" } catch (e: Exception) { "" }
        val causes = StringBuilder()
        var c: Throwable? = error
        while (c != null && causes.length < 600) {
            causes.append(c.javaClass.simpleName).append(": ").append(c.message ?: "").append("\n")
            c = c.cause
        }
        try {
            val f = File(filesDir, "kodi/temp/addon.log")
            f.parentFile?.mkdirs()
            f.appendText(
                java.text.SimpleDateFormat("HH:mm:ss ", java.util.Locale.US).format(java.util.Date()) +
                    "[player] ${error.errorCodeName} url=$url\n$causes\n"
            )
        } catch (e: Exception) {
        }
        val net = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        val hint = if (net) "\n\nCannot reach ${host.ifEmpty { "the video server" }}. The site may be blocked by your internet provider: turn on the VPN (System Settings → VPN) and try again." else ""
        val dec = error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
        val hint2 = if (dec) "\n\nYour phone cannot decode this video format (probably HEVC 10-bit / HDR / 4K). Go back and pick a 1080p or 720p stream without HDR/10bit (H.264 / x264 works on every phone)." else ""
        val msg = "${error.errorCodeName}\n${error.message ?: ""}$hint$hint2"
        ErrLog.append(this, "[ui] Video playback error: $msg")
        if (Prefs.engine == 0 && !net && !useVlc) {
            Toast.makeText(this, "This format needs the VLC engine — switching…", Toast.LENGTH_LONG).show()
            openInVlc()
            return
        }
        overlay.showChoice(
            "Video playback error: " + error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' '),
            listOf("Play with built-in VLC engine", "Open with another installed app", "Send log to Elena", "Show details", "Close"), 0
        ) { i ->
            when (i) {
                0 -> openInVlc()
                1 -> openExternal(this, curPath() ?: url, intent.getStringExtra("title") ?: "")
                2 -> ErrLog.share(this)
                3 -> overlay.showMessage("Video playback error", msg)
            }
        }
    }

    private fun switchToExo() {
        if (switchingEngine || isFinishing) return
        switchingEngine = true
        val pos = player?.currentPosition ?: 0L
        saveHistory()
        val i = Intent(this, PlayerActivity::class.java)
        i.putStringArrayListExtra("paths", ArrayList(paths))
        i.putExtra("index", player?.currentMediaItemIndex ?: 0)
        i.putExtra("title", intent.getStringExtra("title") ?: "")
        i.putStringArrayListExtra("subs", intent.getStringArrayListExtra("subs") ?: arrayListOf())
        i.putExtra("pos", pos)
        if (Prefs.engine == 2 || Prefs.engine == 3) Prefs.engine = 0
        startActivity(i)
        finish()
    }

    /** Continue the same video in the VLC engine (same position, same subtitle list). */
    @Volatile private var switchingEngine = false

    /** Auto: hardware, unless we came to VLC because the phone's hardware can't decode this video. */
    private fun vlcHw(): Boolean = when (Prefs.vlcDec) {
        1 -> true
        2 -> false
        else -> !intent.getBooleanExtra("vlcsw", false)
    }

    /** Opens the same video again in a fresh VLC engine (decoder settings are fixed when it starts). */
    private fun restartVlc() {
        if (switchingEngine || isFinishing) return
        switchingEngine = true
        val pos = player?.currentPosition ?: 0L
        val subs = ArrayList<String>()
        for (s in extSubs) s.path?.let { subs.add(it) }
        subs.addAll(intent.getStringArrayListExtra("subs") ?: arrayListOf())
        saveHistory()
        val i = Intent(this, PlayerActivity::class.java)
        i.putStringArrayListExtra("paths", ArrayList(paths))
        i.putExtra("index", player?.currentMediaItemIndex ?: 0)
        i.putExtra("title", intent.getStringExtra("title") ?: "")
        i.putStringArrayListExtra("subs", ArrayList(subs.distinct()))
        i.putExtra("vlc", true)
        i.putExtra("mpv", false)
        i.putExtra("pos", pos)
        startActivity(i)
        finish()
    }

    /** Auto/fallback: mpv unless the fallback engine is set to VLC. */
    private fun openInVlc(software: Boolean = false) = openAlt(Prefs.fallback == 0, software)

    private fun openAlt(mpv: Boolean, software: Boolean = false) {
        // the error handler and the track check can both ask: only switch once (else two players stay open)
        if (switchingEngine || isFinishing) return
        switchingEngine = true
        val path = curPath() ?: return
        val pos = player?.currentPosition ?: 0L
        val subs = ArrayList<String>()
        for (s in extSubs) s.path?.let { subs.add(it) }
        subs.addAll(intent.getStringArrayListExtra("subs") ?: arrayListOf())
        saveHistory()
        if (useVlc && useMpv == mpv) {
            toast("Already using the ${if (mpv) "mpv" else "VLC"} engine")
            switchingEngine = false
            return
        }
        val i = Intent(this, PlayerActivity::class.java)
        i.putStringArrayListExtra("paths", ArrayList(paths))
        i.putExtra("index", player?.currentMediaItemIndex ?: 0)
        i.putExtra("title", intent.getStringExtra("title") ?: "")
        i.putStringArrayListExtra("subs", ArrayList(subs.distinct()))
        i.putExtra("vlc", true)
        i.putExtra("mpv", mpv)
        if (software) i.putExtra("vlcsw", true)
        i.putExtra("pos", pos)
        startActivity(i)
        finish()
    }

    // ------------------------------------------------------------ sarikata

    private fun codecName(mime: String?): String = when (mime) {
        null -> ""
        "audio/ac3" -> "AC3"
        "audio/eac3", "audio/eac3-joc" -> "E-AC3"
        "audio/vnd.dts" -> "DTS"
        "audio/vnd.dts.hd" -> "DTS-HD"
        "audio/true-hd" -> "TrueHD"
        "audio/mp4a-latm" -> "AAC"
        "audio/mpeg" -> "MP3"
        "audio/opus" -> "Opus"
        "audio/flac" -> "FLAC"
        "application/x-subrip" -> "SRT"
        "text/x-ssa" -> "ASS"
        "text/vtt" -> "VTT"
        "application/pgs" -> "PGS"
        "application/dvbsubs" -> "DVB"
        "video/hevc" -> "HEVC"
        "video/avc" -> "H.264"
        "video/av01" -> "AV1"
        else -> mime.substringAfter('/')
    }

    private fun trackLabel(f: Format, n: Int, audio: Boolean): String {
        val lang = f.language?.takeIf { it != "und" }?.let { Locale.forLanguageTag(it).displayLanguage }
        val name = listOfNotNull(f.label, lang).distinct().joinToString(" · ").ifEmpty { "Trek ${n + 1}" }
        val extra = ArrayList<String>()
        val cn = codecName(f.sampleMimeType)
        if (cn.isNotEmpty()) extra.add(cn)
        if (audio && f.channelCount > 0) extra.add("${f.channelCount}ch")
        return if (extra.isEmpty()) name else name + " · " + extra.joinToString(" ")
    }

    private fun setSubText(t: CharSequence?) {
        if (t == null || t.isBlank()) {
            if (subTv.visibility != View.GONE) subTv.visibility = View.GONE
        } else {
            subTv.text = t
            subTv.visibility = View.VISIBLE
        }
    }

    private fun setTextDisabled(disabled: Boolean) {
        val p = player ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, disabled)
            .build()
    }

    private fun setSubOff() {
        subMode = 0
        curEmb = null
        subLabel = "Off"
        cues = emptyList()
        setSubText(null)
        setTextDisabled(true)
    }

    private fun selectExternal(i: Int) {
        val s = extSubs.getOrNull(i) ?: return
        subMode = 1
        extIndex = i
        curEmb = null
        subLabel = s.label
        lastSubKey = -1
        cues = emptyList()
        setTextDisabled(true)
        val enc = Cfg.encNames[Prefs.subEnc.coerceIn(0, Cfg.encNames.size - 1)]
        Thread {
            val c = try {
                val bytes = s.bytes ?: File(s.path ?: "").readBytes()
                Subs.parse(bytes, s.path ?: s.label, enc)
            } catch (e: Exception) {
                emptyList()
            }
            ui.post {
                if (subMode == 1 && extIndex == i) {
                    cues = c
                    if (c.isEmpty()) toast("This subtitle file could not be read (empty or wrong format)")
                    else toast("Subtitle: ${s.label} (${c.size} lines)")
                }
            }
        }.start()
    }

    private fun selectEmbedded(e: Emb) {
        subMode = 2
        curEmb = e
        extIndex = -1
        cues = emptyList()
        subLabel = e.label
        setSubText(null)
        val p = player ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(TrackSelectionOverride(e.group.mediaTrackGroup, e.index))
            .build()
    }

    private fun autoSelectSub() {
        if (userPicked) return
        if (applyRemembered()) {
            subChosen = true
            return
        }
        if (subChosen) return
        subChosen = true
        // a subtitle bound into the file (marked default) is always shown
        val boundEmb = embSubs.firstOrNull { (it.group.getTrackFormat(it.index).selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0 || isBound(it.label) }
        if (boundEmb != null) {
            selectEmbedded(boundEmb)
            return
        }
        if (!Prefs.subAuto) {
            setTextDisabled(true)
            return
        }
        val lang = Cfg.langCodes[Prefs.subLang.coerceIn(0, Cfg.langCodes.size - 1)]
        val extMatch = if (lang.isNotEmpty()) extSubs.indexOfFirst { it.lang.startsWith(lang) } else -1
        val embMatch = if (lang.isNotEmpty()) embSubs.indexOfFirst { it.lang.startsWith(lang) } else -1
        when {
            extMatch >= 0 -> selectExternal(extMatch)
            embMatch >= 0 -> selectEmbedded(embSubs[embMatch])
            extSubs.isNotEmpty() -> selectExternal(0)
            embSubs.isNotEmpty() -> selectEmbedded(embSubs[0])
            else -> setTextDisabled(true)
        }
    }

    private fun updateExternalSub(pos: Long) {
        val list = cues
        if (list.isEmpty()) return
        val t = pos - delayMs
        var lo = 0
        var hi = list.size - 1
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (list[mid].start <= t) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        val active = ArrayList<Int>()
        var j = idx
        var n = 0
        while (j >= 0 && n < 8) {
            if (list[j].end > t) active.add(j)
            j--
            n++
        }
        val key = if (active.isEmpty()) -1 else active.fold(17) { acc, v -> acc * 31 + v }
        if (key == lastSubKey) return
        lastSubKey = key
        if (active.isEmpty()) {
            setSubText(null)
            return
        }
        active.reverse()
        val sb = SpannableStringBuilder()
        for (k in active) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(list[k].text)
        }
        setSubText(sb)
    }

    /** Subtitles downloaded earlier for a stream (kept in the app folder, by title). */
    private fun savedOnlineSubs(path: String): List<SubSource> {
        val cp = cleanUrl(path)
        if (cp.startsWith("/")) return emptyList()
        val base = (intent.getStringExtra("title") ?: "subtitle").replace(Regex("[^A-Za-z0-9._ -]"), "_")
        val d = File(getExternalFilesDir(null) ?: filesDir, "subs")
        return (d.listFiles() ?: emptyArray()).filter { it.isFile && it.name.startsWith("$base.", true) }
            .map { SubSource(it.name.removePrefix("$base.").substringBeforeLast('.') + " (saved)", it.name.removePrefix("$base.").lowercase(), it.absolutePath, null) }
    }

    private var lastSubOn: Int = -1

    /** One button: subtitles ON (last used / best match) or OFF. */
    private fun toggleSubs() {
        if (subMode != 0) {
            pickOff()
            toast("Subtitles OFF")
            return
        }
        val r = rememberedSub()
        when {
            lastSubOn in extSubs.indices -> pickExternal(lastSubOn)
            r != null && r.startsWith("ext:") && extSubs.any { extKey(it) == r } -> pickExternal(extSubs.indexOfFirst { extKey(it) == r })
            r != null && r.startsWith("emb:") && embSubs.any { "emb:" + it.label == r } -> pickEmbedded(embSubs.first { "emb:" + it.label == r })
            extSubs.size + embSubs.size == 1 -> if (extSubs.isNotEmpty()) pickExternal(0) else pickEmbedded(embSubs[0])
            extSubs.size + embSubs.size > 1 -> {
                // several: let abang choose which one (only one is shown at a time)
                val names = extSubs.map { subName(it.label) } + embSubs.map { "In video: ${it.label}" }
                overlay.showChoice("Turn on which subtitle?", names, 0) { i ->
                    if (i < extSubs.size) pickExternal(i) else pickEmbedded(embSubs[i - extSubs.size])
                    toast("Subtitles ON: $subLabel")
                }
                return
            }
            else -> {
                toast("No subtitle for this video yet")
                showSubMenu()
                return
            }
        }
        toast("Subtitles ON: $subLabel")
    }

    private fun subName(label: String): String = when {
        label.startsWith("Embedded: ") -> "In video: " + label.removePrefix("Embedded: ")
        label.startsWith("AI: ") -> label
        else -> "File: $label"
    }

    private fun showSubMenu() {
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        labels.add(if (subMode == 0) "Turn subtitles ON" else "Turn subtitles OFF")
        acts.add { toggleSubs() }
        labels.add("Off")
        acts.add { pickOff() }
        extSubs.forEachIndexed { i, s ->
            labels.add(subName(s.label))
            acts.add { pickExternal(i) }
        }
        embSubs.forEach { e ->
            labels.add("In video: ${e.label}")
            acts.add { pickEmbedded(e) }
        }
        labels.add("Search subtitles online…")
        acts.add { searchSubsOnline() }
        labels.add("Load subtitle from file…")
        acts.add { browseSubFiles(null) }
        if (torrentSubList() != null) {
            labels.add("Subtitles from the torrent…")
            acts.add { torrentSubsMenu() }
        }
        val aj = aiJobHere()
        labels.add(
            when {
                aj?.state == "running" -> "AI subtitles: ${aj.pct}% (${aj.lines} lines) — stop?"
                aj?.state == "queued" -> "AI subtitles: waiting in queue — stop?"
                else -> "Generate subtitles from audio (AI)…"
            }
        )
        acts.add { autoSubsMenu() }
        val local = curPath()?.let { cleanUrl(it) }?.takeIf { it.startsWith("/") }
        if (Prefs.subBind && local != null && subMode == 1 && cues.isNotEmpty()) {
            labels.add("Bind this subtitle into the video…")
            acts.add { bindSubtitle(File(local)) }
        }
        labels.add("Subtitle settings…")
        acts.add { showSubSettings() }
        var sel = 1
        if (subMode == 1) sel = 2 + extIndex
        else if (subMode == 2) sel = 2 + extSubs.size + embSubs.indexOfFirst { it === curEmb }
        overlay.showChoice("Subtitles", labels, sel.coerceAtLeast(0)) { i -> acts[i]() }
    }

    /** "index|path|size" of the subtitle files in the torrent this video comes from (streamed now, or downloaded), else null. */
    private fun torrentSubList(): List<String>? {
        val cp = curPath()?.let { cleanUrl(it) } ?: return null
        if (cp.startsWith("http://127.0.0.1")) return Torrents.liveSubs()
        if (cp.startsWith("/")) return Downloads.list().firstOrNull { it.kind == "torrent" && !it.subsOnly && it.path == cp }?.subList
        return null
    }

    private fun torrentSubsMenu() {
        val list = torrentSubList()
        if (list == null || list.isEmpty()) {
            overlay.showMessage("Subtitles", "This torrent has no separate subtitle files (they may be inside the video: see the \"In video\" entries).")
            return
        }
        class It(val idx: Int, val path: String, val size: Long)
        val items = list.mapNotNull {
            val q = it.split('|')
            if (q.size < 3) null else q[0].toIntOrNull()?.let { i -> It(i, q[1], q[2].toLongOrNull() ?: 0L) }
        }.sortedBy { it.path.lowercase() }
        val sel = items.filter { SubPickScreen.likely(it.path) }.map { it.idx }.toMutableSet()
        val rows = ArrayList<SettingItem>()
        rows.add(SettingItem("▶ Download the chosen subtitles", { "${sel.size} chosen" }, {
            overlay.dismiss()
            if (sel.isNotEmpty()) downloadTorrentSubs(sel.sorted())
        }))
        for (it in items) {
            rows.add(
                toggleItem("${File(it.path).name}  (${if (it.size < 1_000_000) "${it.size / 1024} KB" else "${it.size / 1_000_000} MB"})",
                    { it.idx in sel }, { on -> if (on) sel.add(it.idx) else sel.remove(it.idx) })
            )
        }
        overlay.showSettings("Subtitles in this torrent (${items.size})", rows)
    }

    private fun downloadTorrentSubs(picks: List<Int>) {
        val cp = curPath()?.let { cleanUrl(it) } ?: return
        if (cp.startsWith("http://127.0.0.1")) {
            // streaming: fetch just those small files from the running torrent and load them here
            val status = overlay.showMessage("Subtitles", "Getting subtitles…", null)
            Thread {
                val files = try {
                    Torrents.fetchLive(picks, { t -> runOnUiThread { status(t) } }, { !overlay.isOpen })
                } catch (e: Exception) {
                    emptyList()
                }
                runOnUiThread {
                    if (!overlay.isOpen) return@runOnUiThread
                    overlay.dismiss()
                    if (files.isEmpty()) {
                        overlay.showMessage("Subtitles", "Could not get those subtitle files (too few peers). Try again in a moment.")
                    } else {
                        val first = extSubs.size
                        extSubs = extSubs + files.filter { f -> extSubs.none { it.path == f.absolutePath } }
                            .map { f -> SubSource(f.name, f.nameWithoutExtension.lowercase(), f.absolutePath, null) }
                        if (extSubs.size > first) pickExternal(first)
                        android.widget.Toast.makeText(this, "${files.size} subtitle files added: see the Subtitles menu", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
            return
        }
        // downloaded video: fetch them next to the video in the background, then add them here
        val job = Downloads.list().firstOrNull { it.kind == "torrent" && !it.subsOnly && it.path == cp } ?: return
        val msg = Downloads.addSubsOnly(this, job, picks)
        android.widget.Toast.makeText(this, "Downloading ${picks.size} subtitle files…", android.widget.Toast.LENGTH_LONG).show()
        Thread {
            val t0 = System.currentTimeMillis()
            while (!isFinishing && System.currentTimeMillis() - t0 < 15 * 60_000L) {
                Thread.sleep(2000)
                val sj = Downloads.list().lastOrNull { it.subsOnly && it.subsFor == job.path } ?: continue
                if (sj.state == "done" || sj.state == "error") {
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        val fresh = Library.findSubs(cp).filter { f -> extSubs.none { it.path == f.path } }
                        extSubs = extSubs + fresh
                        android.widget.Toast.makeText(
                            this,
                            if (fresh.isEmpty()) "No new subtitle files arrived." else "${fresh.size} subtitle files added: see the Subtitles menu",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                    break
                }
            }
        }.start()
        ErrLog.append(this, "[subs] $msg")
    }

    private fun showSubSettings() {
        overlay.showSettings(
            "Subtitle settings",
            listOf(
                numberItem("Subtitle delay (external file)", -30000, 30000, 100, " ms",
                    { delayMs.toInt() }, { delayMs = it.toLong(); lastSubKey = -1 }),
                numberItem("Size", 12, 60, 2, "", { Prefs.subSize }, { Prefs.subSize = it }),
                choiceItem("Color", Cfg.subColors, { Prefs.subColor }, { Prefs.subColor = it }),
                choiceItem("Background", Cfg.subBgs, { Prefs.subBg }, { Prefs.subBg = it }),
                toggleItem("Outline / shadow", { Prefs.subOutline }, { Prefs.subOutline = it }),
                numberItem("Position from bottom", 0, 40, 2, "%", { Prefs.subPos }, { Prefs.subPos = it }),
                toggleItem("Auto-download subtitle for Stremio downloads", { Prefs.subAutoDl }, { Prefs.subAutoDl = it }),
                toggleItem("Allow binding subtitle into video file", { Prefs.subBind }, { Prefs.subBind = it }),
                choiceItem("Encoding (external file)", Cfg.encLabels, { Prefs.subEnc }, {
                    Prefs.subEnc = it
                    if (subMode == 1) selectExternal(extIndex)
                })
            )
        ) { applySubStyle() }
    }

    /** Makes "<name>.sub.mkv" with the current subtitle (and its delay) as a track; optionally replaces the original. */
    private fun bindSubtitle(video: File) {
        overlay.showChoice(
            "Bind \"$subLabel\" into this video?",
            listOf("Yes — subtitle is in sync", "Cancel"), 1
        ) { c ->
            if (c != 0) return@showChoice
            player?.pause()
            var status: ((String) -> Unit)? = null
            val onDone: (File?, String?) -> Unit = { out, err ->
                overlay.dismiss()
                if (out == null) {
                    overlay.showMessage("Bind subtitle", err ?: "Failed", "OK", true)
                } else {
                    overlay.showChoice(
                        "Done: ${out.name}",
                        listOf("Keep both files", "Replace the original video"), 0
                    ) { r ->
                        if (r == 1) {
                            // the result is always .mkv (e.g. movie.mp4 becomes movie.mkv)
                            val target = File(video.parentFile, video.nameWithoutExtension + ".mkv")
                            if (video.delete()) {
                                if (target.exists() && target != video) target.delete()
                                out.renameTo(target)
                                overlay.showMessage("Replaced", "${target.name} now has the subtitle inside.\nClose and open the video again to see it (the subtitle .srt file is no longer needed).")
                            } else toast("Could not delete the original")
                        } else toast("Saved: ${out.name}")
                    }
                }
            }
            val stop = java.util.concurrent.atomic.AtomicBoolean(false)
            var vlcCancel: (() -> Unit)? = null
            val out = File(video.parentFile, video.nameWithoutExtension + ".sub.mkv")
            val list = cues.map { MkvMux.Cue((it.start + delayMs).coerceAtLeast(0), (it.end + delayMs).coerceAtLeast(1), it.text.toString().trim()) }
            val langCode = Regex("\\b(eng|may|msa|ind|chi|zho|ara|jpn|kor|spa|fre|fra|ger|deu|ita|por|rus|tha|vie|hin)\\b", RegexOption.IGNORE_CASE)
                .find(subLabel.lowercase())?.value ?: "und"
            // step 2: our own MKV writer adds a real (default) subtitle track, no re-encoding
            val addTrack: (File, Boolean) -> Unit = { mkv, tmp ->
                Thread {
                    val err = MkvMux.addSubtitle(mkv, out, list, langCode, "Bound subtitle · $subLabel", { pct ->
                        ui.post { status?.invoke((if (tmp) "Step 2/2: " else "") + "Adding subtitle track… $pct%\n(no re-encoding, same quality)") }
                    }, { stop.get() })
                    if (tmp) mkv.delete()
                    ui.post { if (err == null) onDone(out, null) else onDone(null, err) }
                }.start()
            }
            if (video.extension.equals("mkv", true)) {
                addTrack(video, false)
            } else {
                // other formats (mp4, avi, mov, ts…): step 1 copies the streams into an MKV with VLC (no re-encoding)
                val tmp = File(video.parentFile, video.nameWithoutExtension + ".tmp-remux.mkv")
                vlcCancel = SubBind.bind(this, video, null, { pct -> ui.post { status?.invoke("Step 1/2: converting to MKV… $pct%\n(no re-encoding, same quality)") } }, { mkv, err ->
                    if (mkv == null || stop.get()) {
                        tmp.delete()
                        onDone(null, err ?: "Cancelled")
                    } else addTrack(mkv, true)
                }, tmp)
            }
            val cancel: () -> Unit = {
                stop.set(true)
                vlcCancel?.invoke()
            }
            status = overlay.showMessage("Bind subtitle", "Starting…\n(no re-encoding, same quality)", null)
            overlay.setOnCancel { cancel() }
        }
    }

    // ------------------------------------------------------------ AI subtitles (Whisper, on the phone)

    private var aiOut: File? = null
    private var aiJob: AutoSubs.Job? = null

    /** An unfinished AI-subtitle job for the video on screen. */
    private fun aiJobHere(): AutoSubs.Job? {
        AutoSubs.load(this)
        val p = curPath() ?: return null
        val cp = cleanUrl(p)
        return AutoSubs.jobs.lastOrNull { !it.done && (it.src == cp || it.src == p) }
    }

    /** Back in a video whose subtitles are still being made: show them as they come. */
    private fun attachAiJob() {
        val j = aiJobHere() ?: return
        aiJob = j
        aiOut = j.out
        ui.removeCallbacks(aiTick)
        ui.postDelayed(aiTick, 3000)
    }

    private fun autoSubsMenu() {
        val running = aiJobHere()
        if (running != null) {
            overlay.showChoice(
                if (running.state == "queued") "AI subtitles: waiting for the one before to finish"
                else "Making subtitles: ${running.pct}% · ${running.lines} lines",
                listOf("Keep going (also runs after you close the video)", "Stop"), 0
            ) { if (it == 1) AutoSubs.cancel(this, running) }
            return
        }
        val path = curPath() ?: return
        if (!AutoSubs.cloudOn() && !Whisper.available()) {
            overlay.showMessage("AI subtitles", "The speech engine is not in this build.", "OK", true)
            return
        }
        val langLabels = AutoSubs.LANGS.map { "Spoken: ${it.second}" } + "Any language → English (translate)"
        overlay.showChoice("Language spoken in the video", langLabels, 0) { li ->
            val translate = li >= AutoSubs.LANGS.size
            val lang = if (translate) "auto" else AutoSubs.LANGS[li].first
            if (AutoSubs.cloudOn()) {
                startAutoSubs(path, lang, translate, AutoSubs.MODELS[1])
                return@showChoice
            }
            val mLabels = AutoSubs.MODELS.map { m -> m.label + if (AutoSubs.hasModel(this, m)) "  ✔ downloaded" else "" }
            overlay.showChoice("Quality / speed", mLabels, 1) { mi ->
                val m = AutoSubs.MODELS[mi]
                if (AutoSubs.hasModel(this, m)) startAutoSubs(path, lang, translate, m)
                else {
                    val stop = java.util.concurrent.atomic.AtomicBoolean(false)
                    val st = overlay.showMessage("AI subtitles", "Downloading speech model (${m.mb} MB, only once)… 0%", null)
                    overlay.setOnCancel { stop.set(true) }
                    Thread {
                        val err = AutoSubs.downloadModel(this, m, { p -> ui.post { st("Downloading speech model (${m.mb} MB, only once)… $p%") } }, { stop.get() })
                        ui.post {
                            overlay.setOnCancel(null)
                            overlay.dismiss()
                            if (err != null) overlay.showMessage("AI subtitles", err, "OK", true)
                            else startAutoSubs(path, lang, translate, m)
                        }
                    }.start()
                }
            }
        }
    }

    private fun startAutoSubs(path: String, lang: String, translate: Boolean, m: AutoSubs.Model) {
        val cp = cleanUrl(path)
        val tag = if (translate) "ai-en" else "ai-$lang"
        val out = if (cp.startsWith("/")) File(File(cp).parentFile, File(cp).nameWithoutExtension + ".$tag.srt")
        else {
            val base = (intent.getStringExtra("title") ?: "subtitle").replace(Regex("[^A-Za-z0-9._ -]"), "_")
            File(File(getExternalFilesDir(null) ?: filesDir, "subs").also { it.mkdirs() }, "$base.$tag.srt")
        }
        val j = AutoSubs.Job(if (cp.startsWith("/")) cp else path, out, lang, translate, m)
        j.title = intent.getStringExtra("title")?.takeIf { it.isNotBlank() } ?: if (cp.startsWith("/")) File(cp).nameWithoutExtension else out.nameWithoutExtension
        val waiting = AutoSubs.active().size
        AutoSubs.start(this, j)
        aiOut = out
        aiJob = j
        overlay.showMessage(
            "AI subtitles started",
            (if (AutoSubs.cloudOn()) "The audio is sent to Groq's cloud (fast Whisper large) and subtitles come back in pieces of 5 minutes."
            else "The phone is listening to the audio and writing subtitles (${m.label.substringBefore(" —")}).") + "\n\n" +
                "Keep watching: they appear automatically as soon as the first part is ready, and fill in as it goes. " +
                "It keeps running in the background, even after you close the video. Progress: Downloads → Auto-generated subtitles." +
                (if (waiting > 0) "\n\n$waiting other video(s) first, this one waits its turn." else "") +
                "\n\nSaved as: ${out.name}"
        )
        ui.postDelayed(aiTick, 5000)
    }

    /** While AI subtitles are being written: add them to the list, select them, and reload as the file grows. */
    private val aiTick = object : Runnable {
        override fun run() {
            val j = aiJob ?: return
            val out = aiOut ?: return
            if (isFinishing) return
            if (j.lines > 0) {
                var i = extSubs.indexOfFirst { it.path == out.absolutePath }
                if (i < 0) {
                    extSubs = extSubs + SubSource("AI: " + (if (j.translate) "English (translated)" else AutoSubs.LANGS.firstOrNull { it.first == j.lang }?.second ?: j.lang),
                        "ai", out.absolutePath, null)
                    i = extSubs.size - 1
                    if (subMode == 0) selectExternal(i)
                } else if (subMode == 1 && extIndex == i) {
                    val enc = Cfg.encNames[Prefs.subEnc.coerceIn(0, Cfg.encNames.size - 1)]
                    Thread {
                        val c = try {
                            Subs.parse(out.readBytes(), out.name, enc)
                        } catch (e: Exception) {
                            emptyList()
                        }
                        ui.post { if (subMode == 1 && extIndex == i && c.size >= cues.size) cues = c }
                    }.start()
                }
            }
            if (j.done) {
                if (j.error != null && j.error != "Cancelled") toast("AI subtitles failed: ${j.error}")
                else if (j.error == null) toast("AI subtitles finished: ${j.lines} lines")
            } else ui.postDelayed(this, 10_000)
        }
    }

    private val SUB_FILE_EXT = setOf("srt", "ass", "ssa", "vtt", "sub", "smi", "txt")

    /** In-app browser for subtitle files (works in VR and with the keypad, unlike Android's picker). */
    private fun browseSubFiles(dir0: File?) {
        val cp = curPath()?.let { cleanUrl(it) }
        val dir = dir0 ?: cp?.takeIf { it.startsWith("/") }?.let { File(it).parentFile } ?: Downloads.folder(this)
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        val roots = (getExternalFilesDirs(null) ?: emptyArray()).mapNotNull { f ->
            f?.absolutePath?.substringBefore("/Android/")?.let { File(it) }
        }.distinct()
        dir.parentFile?.takeIf { it.canRead() }?.let { up ->
            labels.add("‹ Up: ${up.name.ifEmpty { up.absolutePath }}")
            acts.add { browseSubFiles(up) }
        }
        for (r in roots) {
            if (r == dir) continue
            labels.add("\uD83D\uDCBE ${if (r.absolutePath.contains("emulated")) "Internal storage" else r.name}")
            acts.add { browseSubFiles(r) }
        }
        val kids = (dir.listFiles() ?: emptyArray()).filter { !it.name.startsWith(".") }
        val subs = kids.filter { it.isFile && it.extension.lowercase() in SUB_FILE_EXT }.sortedBy { it.name.lowercase() }
        for (f in subs) {
            labels.add("\uD83D\uDCC4 ${f.name}")
            acts.add { loadSubFile(f) }
        }
        for (d in kids.filter { it.isDirectory }.sortedBy { it.name.lowercase() }) {
            labels.add("\uD83D\uDCC1 ${d.name}")
            acts.add { browseSubFiles(d) }
        }
        labels.add("\uD83D\uDCE1 Paired devices (search)…")
        acts.add { peerSubDevices() }
        labels.add("Use Android file picker…")
        acts.add { pickSubFile() }
        overlay.showChoice(dir.absolutePath.replace("/storage/emulated/0", "Internal"), labels, if (subs.isNotEmpty()) labels.indexOfFirst { it.startsWith("\uD83D\uDCC4") } else 0) { i -> acts[i]() }
    }

    // ------------------------------------------------------------ subtitle files on paired devices

    private fun peerSubDevices() {
        overlay.showMessage("Paired devices", "Looking for paired devices…", null)
        Thread {
            val devs = try { Peers.all(this) } catch (e: Exception) { emptyList() }
            ui.post {
                overlay.dismiss()
                if (devs.isEmpty()) {
                    overlay.showMessage("Paired devices", "No paired device yet. Pair one in Shadow Explorer first.")
                    return@post
                }
                overlay.showChoice("Subtitles on a paired device", devs.map { it.name }, 0) { i -> peerSubMenu(devs[i]) }
            }
        }.start()
    }

    private fun peerSubMenu(p: Peer) {
        val def = SubSearch.guess(titleOf(curPath()?.let { cleanUrl(it) } ?: "")).first
        overlay.showChoice(p.name, listOf("Search by name…", "Browse folders"), 0) { i ->
            if (i == 0) promptText("Subtitle name to search", def) { q -> peerSubSearch(p, q) } else peerSubBrowse(p, null, false)
        }
    }

    private fun peerSubBrowse(p: Peer, dir: String?, top: Boolean) {
        overlay.showMessage(p.name, "Opening…", null)
        Thread {
            val res = try { if (dir == null) Peers.roots(p) else Peers.list(p, dir) } catch (e: Exception) { null }
            ui.post {
                overlay.dismiss()
                if (res == null) {
                    overlay.showMessage(p.name, "Cannot reach this device now. Is it on, and is sharing ON for this phone?")
                    return@post
                }
                val labels = ArrayList<String>()
                val acts = ArrayList<() -> Unit>()
                if (dir != null) {
                    labels.add("‹ Up")
                    acts.add { if (top) peerSubBrowse(p, null, false) else peerSubBrowse(p, dir.trimEnd('/').substringBeforeLast('/', "").ifEmpty { null }, false) }
                }
                val kids = res.sortedBy { it.name.lowercase() }
                for (f in kids.filter { !it.dir && it.name.substringAfterLast('.', "").lowercase() in SUB_FILE_EXT }) {
                    labels.add("\uD83D\uDCC4 ${f.name}")
                    acts.add { peerSubLoad(p, f) }
                }
                for (d in kids.filter { it.dir }) {
                    labels.add("\uD83D\uDCC1 ${d.name}")
                    acts.add { peerSubBrowse(p, d.path, dir == null) }
                }
                if (labels.isEmpty()) labels.add("Nothing here").also { acts.add { } }
                overlay.showChoice(p.name + (dir?.let { " · $it" } ?: ""), labels, 0) { i -> acts[i]() }
            }
        }.start()
    }

    private fun peerSubSearch(p: Peer, q: String) {
        val tokens = q.lowercase().split(Regex("[\\s._-]+")).filter { it.isNotEmpty() }
        val status = overlay.showMessage("Searching ${p.name}", "Looking for \"$q\"… (press Back to stop)", null)
        Thread {
            val found = ArrayList<PeerEntry>()
            val queue = kotlin.collections.ArrayDeque<Pair<String, Int>>()
            try { Peers.roots(p).forEach { queue.add(Pair(it.path, 0)) } } catch (e: Exception) { }
            var visited = 0
            val end = System.currentTimeMillis() + 60_000
            while (queue.isNotEmpty() && overlay.isOpen && found.size < 60 && visited < 800 && System.currentTimeMillis() < end) {
                val (d, depth) = queue.removeFirst()
                val items = try { Peers.list(p, d) } catch (e: Exception) { continue }
                visited++
                if (visited % 8 == 0) runOnUiThread { status("Looked in $visited folders, ${found.size} found…") }
                for (e in items) {
                    if (e.dir) {
                        if (depth < 6 && !e.name.startsWith(".") && e.name != "Android") queue.add(Pair(e.path, depth + 1))
                    } else if (e.name.substringAfterLast('.', "").lowercase() in SUB_FILE_EXT) {
                        val n = e.name.lowercase()
                        if (tokens.all { it in n }) found.add(e)
                    }
                }
            }
            val stopped = !overlay.isOpen
            ui.post {
                if (stopped) return@post
                overlay.dismiss()
                if (found.isEmpty()) {
                    overlay.showMessage(p.name, "No subtitle file with \"$q\" in its name was found (looked in $visited folders).")
                    return@post
                }
                val labels = found.map { "\uD83D\uDCC4 ${it.name}   (${it.path.substringBeforeLast('/').substringAfterLast('/')})" }
                overlay.showChoice("${found.size} found on ${p.name}", labels, 0) { i -> peerSubLoad(p, found[i]) }
            }
        }.start()
    }

    private fun peerSubLoad(p: Peer, f: PeerEntry) {
        Thread {
            try {
                val bytes = Peers.fetchBytes(p, f.path)
                ui.post {
                    extSubs = extSubs + SubSource(f.name, f.name.lowercase(), null, bytes)
                    pickExternal(extSubs.size - 1)
                }
            } catch (e: Exception) {
                ui.post { toast("Could not read that subtitle: ${e.message}") }
            }
        }.start()
    }

    private fun loadSubFile(f: File) {
        val i = extSubs.indexOfFirst { it.path == f.absolutePath }
        if (i >= 0) {
            pickExternal(i)
            return
        }
        extSubs = extSubs + SubSource(f.name, f.nameWithoutExtension.lowercase(), f.absolutePath, null)
        pickExternal(extSubs.size - 1)
    }

    private fun pickSubFile() {
        val i = Intent(Intent.ACTION_GET_CONTENT)
        i.type = "*/*"
        i.addCategory(Intent.CATEGORY_OPENABLE)
        startActivityForResult(i, 77)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 77 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        Thread {
            try {
                val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                var name = "sarikata"
                contentResolver.query(uri, null, null, null, null)?.use { c ->
                    val ix = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (ix >= 0 && c.moveToFirst()) name = c.getString(ix) ?: name
                }
                ui.post {
                    extSubs = extSubs + SubSource(name, name.lowercase(), null, bytes)
                    pickExternal(extSubs.size - 1)
                }
            } catch (e: Exception) {
                ui.post { toast("Failed to read subtitle file") }
            }
        }.start()
    }

    // ------------------------------------------------------------ audio & menu

    private fun showAudioMenu() {
        if (audios.isEmpty()) {
            overlay.showChoice("No audio track found", listOf("Open in VLC engine", "Close"), 0) { if (it == 0) openInVlc() }
            return
        }
        val labels = audios.map { it.label } + (if (useVlc) emptyList() else listOf("Missing an audio language? Open in VLC engine"))
        val sel = audios.indexOfFirst { it.group.isTrackSelected(it.index) }.coerceAtLeast(0)
        overlay.showChoice("Audio (${audios.size} tracks)", labels, sel) { i ->
            if (i >= audios.size) {
                openInVlc()
                return@showChoice
            }
            val e = audios[i]
            val p = player
            if (p != null) {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                    .setOverrideForType(TrackSelectionOverride(e.group.mediaTrackGroup, e.index))
                    .build()
            }
        }
    }

    private fun setSpeed(i: Int) {
        Prefs.speed = i
        player?.setPlaybackSpeed(Cfg.speeds[i])
    }

    private fun showQuickMenu() {
        overlay.showSettings(
            "Quick settings",
            listOf(
                choiceItem("Speed", Cfg.speedLabels, { Prefs.speed }, { setSpeed(it) }),
                choiceItem("Aspect mode", Cfg.aspect, { Prefs.aspect }, { Prefs.aspect = it }),
                toggleItem("VR Mode", { Prefs.vr }, { Prefs.vr = it }),
                *vrCalibrationItems { applyAll() }.toTypedArray(),
                numberItem("VR video zoom", 50, 150, 5, "%", { Prefs.vrZoom }, { Prefs.vrZoom = it }),
                choiceItem("3D video format", Cfg.formats3d, { Prefs.vr3d }, { Prefs.vr3d = it }),
                choiceItem("VR aspect ratio", Cfg.ratios, { Prefs.vrRatio }, { Prefs.vrRatio = it }),
                numberItem("View zoom (VR off)", 50, 150, 5, "%", { Prefs.viewZoom }, { Prefs.viewZoom = it }),
                actionItem("Subtitles…") { overlay.dismiss(); showSubMenu() },
                actionItem(if (useVlc) "Engine: ${if (useMpv) "mpv" else "VLC"} (switch to normal)" else "Switch to mpv engine (built-in)") {
                    overlay.dismiss()
                    if (useVlc) switchToExo() else openAlt(mpv = true)
                },
                actionItem(if (useMpv) "Switch to VLC engine" else if (useVlc) "Switch to mpv engine" else "Switch to VLC engine (built-in)") {
                    overlay.dismiss()
                    openAlt(mpv = useVlc && !useMpv)
                },
                *(if (useVlc && !useMpv) arrayOf(actionItem("VLC decoding: " + (if ((player as? VlcEngine)?.hwDecode != false) "Hardware" else "Software") + " (tap to switch)") {
                    overlay.dismiss()
                    val v = player as? VlcEngine ?: return@actionItem
                    val hw = !v.hwDecode
                    Prefs.vlcDec = if (hw) 1 else 2
                    toast(if (hw) "VLC: hardware decoding" else "VLC: software decoding (fixes grey blocks, uses more battery)")
                    restartVlc()
                }) else emptyArray()),
                actionItem("Audio…") { overlay.dismiss(); showAudioMenu() },
                actionItem("Video info…") { overlay.dismiss(); showInfo() },
                actionItem("Send log to Elena") { overlay.dismiss(); ErrLog.share(this) }
            )
        ) { applyAll() }
    }

    private fun showInfo() {
        val p = player ?: return
        val v = (p as? ExoPlayer)?.videoFormat
        val a = (p as? ExoPlayer)?.audioFormat
        val sb = StringBuilder()
        sb.append("File: ").append(curPath() ?: "").append('\n')
        if (p is AltEngine) sb.append(p.info())
        else sb.append("Engine: ExoPlayer\n")
        if (v != null) {
            sb.append("Video: ${v.width}x${v.height} ${codecName(v.sampleMimeType)}")
            if (v.bitrate > 0) sb.append(" ${v.bitrate / 1000} kbps")
            sb.append('\n')
        }
        if (a != null) {
            sb.append("Audio: ${codecName(a.sampleMimeType)} ${a.channelCount}ch ${a.sampleRate}Hz\n")
        }
        overlay.showMessage("Video info", sb.toString())
    }

    // ------------------------------------------------------------ kawalan

    private fun seekBy(d: Long) {
        if (live != null) return
        val p = player ?: return
        var t = p.currentPosition + d
        val dur = p.duration
        if (dur != C.TIME_UNSET && t > dur - 500) t = (dur - 500).coerceAtLeast(0)
        p.seekTo(t.coerceAtLeast(0))
        showOsd(true)
    }

    private fun delayText(): String = String.format("Subtitle delay: %+.1f s", delayMs / 1000.0)

    // ------------------------------------------------------------ live TV

    /** Up / Down (or CH+ / CH-, L1 / R1) = channel, Left = channel list, Right = this channel's guide. */
    private fun liveKey(a: Act, rep: Int): Boolean {
        val run: (() -> Unit)? = when (a) {
            Act.SEEK_FWD_BIG, Act.NEXT -> ({ zap(1) })
            Act.SEEK_BACK_BIG, Act.PREV -> ({ zap(-1) })
            Act.SEEK_BACK -> ({ showChannelList() })
            Act.SEEK_FWD -> ({ showLiveGuide() })
            Act.SPEED -> ({ })
            else -> null
        }
        if (run == null) return false
        if (rep == 0) run()
        return true
    }

    private fun zap(d: Int) {
        val l = TvSession.list
        val i = l.indexOf(live)
        if (i < 0 || l.size < 2) return
        tune(l[Math.floorMod(i + d, l.size)])
    }

    private fun tune(ch: TvChannel, again: Boolean = false) {
        val p = player ?: return
        if (ch === live && !again) {
            showOsd(true)
            return
        }
        if (!again) liveTried.clear()
        val path = ch.stream.path
        if (p is AltEngine) {
            // VLC / mpv take their headers when they start: open the channel in a fresh player
            if (switchingEngine || isFinishing) return
            switchingEngine = true
            val i = Intent(this, PlayerActivity::class.java)
            i.putStringArrayListExtra("paths", arrayListOf(path))
            i.putExtra("title", ch.name)
            startActivity(i)
            finish()
            return
        }
        paths = listOf(path)
        intent.putStringArrayListExtra("paths", arrayListOf(path))
        intent.putExtra("index", 0)
        intent.putExtra("title", ch.name)
        setHttpHeaders(path)
        onNewItem(path)
        p.setMediaItem(MediaItem.fromUri(toUri(path)))
        p.prepare()
        p.playWhenReady = true
        showOsd(true)
    }

    private fun showChannelList() {
        val all = TvSession.list
        val at = all.indexOf(live)
        if (at < 0) return
        // a very long playlist: only the part around this channel
        val from = (at - 60).coerceAtLeast(0)
        val l = all.subList(from, (at + 100).coerceAtMost(all.size))
        overlay.showChoice("Channels", l.map { c ->
            val n = TvRepo.nowNext(c).first
            c.name + (if (n != null) "  ·  ${n.title}" else "")
        }, at - from) { i -> tune(l[i]) }
    }

    private fun showLiveGuide() {
        val c = live ?: return
        val now = System.currentTimeMillis()
        val l = TvRepo.progs(c).filter { it.stop > now }.take(40)
        if (l.isEmpty()) {
            toast("No guide for ${c.name}")
            return
        }
        overlay.showChoice(c.name, l.map { LiveTv.line(it) }, 0) { i ->
            overlay.showMessage(l[i].title, LiveTv.line(l[i]) + "\n\n" + l[i].desc)
        }
    }

    /** The OSD of a channel: the programme takes the place of the video position. */
    private fun liveOsd(c: TvChannel) {
        val now = System.currentTimeMillis()
        val (n, x) = TvRepo.nowNext(c, now)
        titleTv.text = c.name + (if (n != null) "  ·  ${n.title}" else "")
        val l = TvSession.list
        endsTv.text = "${l.indexOf(c) + 1} / ${l.size}"
        curTv.text = if (n != null) tvClock(n.start) else "LIVE"
        durTv.text = if (n != null) tvClock(n.stop) else ""
        seek.progress = if (n != null) (now - n.start).toFloat() / (n.stop - n.start) else 1f
        statusTv.text = (if (x != null) "Next ${LiveTv.line(x)}   ·   " else "") + "▲▼ channel   ◀ list   ▶ guide"
    }

    /** True when the error was dealt with here. */
    private fun liveError(error: PlaybackException): Boolean {
        val c = live ?: return false
        val p = player ?: return false
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            p.seekToDefaultPosition()
            p.prepare()
            return true
        }
        liveTried.add(c.stream.path)
        val next = c.streams.indexOfFirst { it.path !in liveTried }
        if (next >= 0) {
            c.pick = next
            tune(c, again = true)
            return true
        }
        // wrong format / decoder: let the other engines try. Everything about the connection ends here.
        if (error.errorCode !in 2000..2999) return false
        ErrLog.append(this, "[tv] ${c.name}: ${error.errorCodeName}")
        liveProblem("The channel did not answer. It may be off now, or closed outside its own app. If the VPN is on, turn it off and retry.", error.errorCodeName)
        return true
    }

    private fun liveProblem(why: String, code: String) {
        val c = live ?: return
        overlay.showChoice("${c.name} is not available", listOf("Next channel", "Try again", "Channel list", "Details", "Close"), 0) { i ->
            when (i) {
                0 -> zap(1)
                1 -> {
                    liveTried.clear()
                    tune(c, again = true)
                }
                2 -> showChannelList()
                3 -> overlay.showMessage(c.name, why + (if (code.isNotEmpty()) "\n\n$code" else ""))
                else -> finish()
            }
        }
    }

    private fun handleAct(a: Act, rep: Int) {
        val p = player ?: return
        if (live != null && liveKey(a, rep)) return
        val mult = (1 + rep / 3).coerceAtMost(8)
        when (a) {
            Act.PLAY_PAUSE -> if (rep == 0) {
                if (p.isPlaying) p.pause() else p.play()
                showOsd(true)
            }
            Act.SEEK_BACK -> seekBy(-Prefs.seekSmall * 1000L * mult)
            Act.SEEK_FWD -> seekBy(Prefs.seekSmall * 1000L * mult)
            Act.SEEK_BACK_BIG -> seekBy(-Prefs.seekBig * 1000L)
            Act.SEEK_FWD_BIG -> seekBy(Prefs.seekBig * 1000L)
            Act.PREV -> if (rep == 0) {
                if (p.hasPreviousMediaItem()) p.seekToPreviousMediaItem() else p.seekTo(0)
            }
            Act.NEXT -> if (rep == 0 && p.hasNextMediaItem()) p.seekToNextMediaItem()
            Act.SUB_MENU -> if (rep == 0) showSubMenu()
            Act.AUDIO_MENU -> if (rep == 0) showAudioMenu()
            Act.QUICK_MENU -> if (rep == 0) showQuickMenu()
            Act.VR_TOGGLE -> if (rep == 0) {
                Prefs.vr = !Prefs.vr
                applyAll()
                toast("VR Mode: " + (if (Prefs.vr) "On" else "Off"))
            }
            Act.SUB_DELAY_MINUS -> {
                delayMs -= 100
                lastSubKey = -1
                toast(delayText())
            }
            Act.SUB_DELAY_PLUS -> {
                delayMs += 100
                lastSubKey = -1
                toast(delayText())
            }
            Act.SPEED -> if (rep == 0) {
                val n = (Prefs.speed + 1) % Cfg.speeds.size
                setSpeed(n)
                toast("Speed: " + Cfg.speedLabels[n])
            }
            Act.ASPECT -> if (rep == 0) {
                Prefs.aspect = (Prefs.aspect + 1) % Cfg.aspect.size
                applyAll()
                toast("Aspect: " + Cfg.aspect[Prefs.aspect])
            }
            Act.INFO -> if (rep == 0) showOsd(true)
            Act.EXIT -> if (rep == 0) finish()
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent?): Boolean {
        if (e == null) return super.dispatchKeyEvent(e)
        if (overlay.isOpen) {
            // menus (Quick settings, Subtitles, Audio…) use the keypad mapping from Gamepad controls → "Menus:"
            val sa = SysKeymap.actionFor(e.keyCode)
            if (sa == SysAct.BACK || (sa == null && e.keyCode == KeyEvent.KEYCODE_BUTTON_B && !SysKeymap.isCustom(SysAct.BACK))) {
                if (e.action == KeyEvent.ACTION_UP) overlay.dismiss()
                return true
            }
            val eff = if (sa != null && sa != SysAct.MENU && SysKeymap.isCustom(sa)) sa.target else e.keyCode
            if (overlay.guard(eff, e)) return true
            if (sa != null && sa != SysAct.MENU && SysKeymap.isCustom(sa) && sa.target != e.keyCode) {
                val handled = super.dispatchKeyEvent(KeyEvent(e.downTime, e.eventTime, e.action, sa.target, e.repeatCount, e.metaState))
                if (!handled && e.action == KeyEvent.ACTION_DOWN && sa.target != KeyEvent.KEYCODE_DPAD_CENTER) moveFocus(sa.target)
                return true
            }
            if (sa == null && SysKeymap.isDisabledDefault(e.keyCode) && e.keyCode != KeyEvent.KEYCODE_BACK) return true
            return super.dispatchKeyEvent(e)
        }
        if (e.keyCode == KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_UP && swallowUp == e.keyCode) {
            swallowUp = 0
            return true
        }
        val a = Keymap.actionFor(e.keyCode)
        val media = e.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || e.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY ||
            e.keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE
        val confirm = a == Act.PLAY_PAUSE && !media
        if (osdOn && osdNav) {
            if (a == Act.EXIT) {
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) exitNav()
                return true
            }
            val t = when {
                confirm -> KeyEvent.KEYCODE_DPAD_CENTER
                a == Act.SEEK_BACK -> KeyEvent.KEYCODE_DPAD_LEFT
                a == Act.SEEK_FWD -> KeyEvent.KEYCODE_DPAD_RIGHT
                a == Act.SEEK_FWD_BIG -> KeyEvent.KEYCODE_DPAD_UP
                a == Act.SEEK_BACK_BIG -> KeyEvent.KEYCODE_DPAD_DOWN
                else -> 0
            }
            if (t != 0) return navKey(e, t)
        } else if (confirm && Prefs.osdNav) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                enterNav()
                swallowUp = e.keyCode
            }
            return true
        }
        if (a == null) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_DOWN) handleAct(a, e.repeatCount)
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (overlay.isOpen) overlay.dismiss() else if (osdNav) exitNav() else finish()
    }

    // ------------------------------------------------------------ kitar hayat

    override fun onResume() {
        super.onResume()
        if (::gl.isInitialized) gl.onResume()
        goImmersive(this)
    }

    override fun onPause() {
        saveHistory()
        player?.pause()
        val v = player as? AltEngine
        if (v != null && player != null) {
            if (isFinishing) {
                // free VLC while its video texture still exists
                ui.removeCallbacksAndMessages(null)
                player?.removeListener(this)
                player?.release()
                player = null
            } else v.detachVideo()
        }
        if (::gl.isInitialized) gl.onPause()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive(this)
    }

    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    override fun onDestroy() {
        try {
            wifiLock?.release()
        } catch (e: Exception) {
        }
        ui.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        curSurface?.release()
        curSurface = null
        super.onDestroy()
    }
}
