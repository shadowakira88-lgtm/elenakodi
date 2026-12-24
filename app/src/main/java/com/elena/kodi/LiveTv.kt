package com.elena.kodi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.text.TextUtils
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.io.PushbackInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

fun tvClock(t: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(t))

/** The channels the player can zap through: the list that was open when a channel was started. */
object TvSession {
    @Volatile var list: List<TvChannel> = emptyList()

    fun find(path: String?): TvChannel? =
        if (path == null) null else list.firstOrNull { c -> c.streams.any { it.path == path } }
}

/** Channels and TV guide. Nothing is bundled in the app: lists and guides are read from the internet and cached. */
object TvRepo {
    private const val IPTV_ORG = "https://raw.githubusercontent.com/iptv-org/iptv/master/streams/my.m3u"
    private const val FREEVIEW = "https://raw.githubusercontent.com/weareblahs/freeview/main/mytv_broadcasting.m3u8"
    private const val EPG = "https://raw.githubusercontent.com/AqFad2811/epg/main/compressed/"
    private val EPG_MY = listOf(EPG + "rtmklik.xml.gz", EPG + "unifitv.xml.gz", EPG + "astro.xml.gz")
    private const val LIST_AGE = 30 * 60_000L
    private const val GUIDE_AGE = 6 * 3600_000L

    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()

    @Volatile var channels: List<TvChannel> = emptyList()
        private set
    /** Built-in channels whose stream did not answer at the last check. */
    @Volatile var offline: List<TvChannel> = emptyList()
        private set
    /** Playlists that could not be read, and why. */
    @Volatile var problems: List<String> = emptyList()
        private set
    @Volatile var guideProblem = ""
        private set
    @Volatile var loading = false
        private set
    @Volatile var guideLoading = false
        private set
    @Volatile private var guide: Map<String, List<TvProg>> = emptyMap()
    @Volatile private var listAt = 0L
    @Volatile private var guideAt = 0L

    fun lists(): List<String> = Prefs.tvLists.split('\n').filter { it.isNotBlank() }
    fun guides(): List<String> = Prefs.tvGuides.split('\n').filter { it.isNotBlank() }

    fun listen(f: () -> Unit) {
        listeners.add(f)
    }

    fun unlisten(f: () -> Unit) {
        listeners.remove(f)
    }

    private fun tell() {
        main.post { for (l in listeners.toList()) l() }
    }

    fun progs(c: TvChannel): List<TvProg> = guide[c.id] ?: emptyList()

    /** What is on at [t], and what comes after it. */
    fun nowNext(c: TvChannel, t: Long = System.currentTimeMillis()): Pair<TvProg?, TvProg?> {
        val l = progs(c)
        return Pair(l.firstOrNull { t >= it.start && t < it.stop }, l.firstOrNull { it.start > t })
    }

    /** Settings changed: the next [ensure] reads everything again. */
    fun changed() {
        listAt = 0L
        guideAt = 0L
    }

    /** Loads what is missing or old, in the background. Call from the UI thread. */
    fun ensure(ctx: Context, force: Boolean = false) {
        if (loading || guideLoading) return
        val now = System.currentTimeMillis()
        val needList = force || channels.isEmpty() || now - listAt > LIST_AGE
        val needGuide = needList || now - guideAt > GUIDE_AGE
        if (!needGuide) return
        loading = needList
        guideLoading = true
        val dir = File(ctx.applicationContext.cacheDir, "tv").also { it.mkdirs() }
        tell()
        Thread {
            var declared: List<String> = lastDeclared
            if (needList) {
                try {
                    declared = loadChannels(dir)
                } catch (e: Throwable) {
                    problems = listOf(e.message ?: e.toString())
                }
                lastDeclared = declared
                listAt = System.currentTimeMillis()
                loading = false
                tell()
            }
            try {
                loadGuide(dir, declared, force)
            } catch (e: Throwable) {
                guideProblem = e.message ?: e.toString()
            }
            guideAt = System.currentTimeMillis()
            guideLoading = false
            tell()
        }.start()
    }

    private var lastDeclared: List<String> = emptyList()

    private fun get(url: String): okhttp3.Response =
        Http.client.newCall(Request.Builder().url(url).header("User-Agent", "Kodi/21.0 (Linux; Android) ElenaKodi").build()).execute()

    private fun cacheFile(dir: File, url: String) = File(dir, Integer.toHexString(url.hashCode()) + "-" + url.length)

    /** Downloads [url] to the cache. When that fails the older copy is used, if there is one. */
    private fun fetch(dir: File, url: String, maxAge: Long): File {
        val f = cacheFile(dir, url)
        if (f.length() > 0 && System.currentTimeMillis() - f.lastModified() < maxAge) return f
        val tmp = File(dir, f.name + ".tmp")
        try {
            get(url).use { r ->
                if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
                r.body!!.byteStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            }
            if (tmp.length() == 0L) throw java.io.IOException("empty answer")
            f.delete()
            tmp.renameTo(f)
        } catch (e: Exception) {
            tmp.delete()
            if (f.length() == 0L) throw e
        }
        return f
    }

    /** Opens a file that may be gzipped, whatever its name says. */
    private fun open(f: File): InputStream {
        val p = PushbackInputStream(f.inputStream().buffered(65536), 2)
        val a = p.read()
        val b = p.read()
        if (b >= 0) p.unread(b)
        if (a >= 0) p.unread(a)
        return if (a == 0x1f && b == 0x8b) GZIPInputStream(p, 65536) else p
    }

    private fun loadChannels(dir: File): List<String> {
        val all = ArrayList<TvChannel>()
        val dead = ArrayList<TvChannel>()
        val bad = ArrayList<String>()
        val declared = ArrayList<String>()
        if (Prefs.tvBuiltin) {
            fun text(u: String): String = try {
                open(fetch(dir, u, LIST_AGE)).use { it.bufferedReader().readText() }
            } catch (e: Exception) {
                bad.add("Malaysia Free TV: ${e.message}")
                ""
            }
            val my = M3u.mergeMalaysia(text(IPTV_ORG), text(FREEVIEW))
            val ex = Executors.newFixedThreadPool(6)
            for (c in my) ex.execute { if (!check(c)) synchronized(dead) { dead.add(c) } }
            ex.shutdown()
            ex.awaitTermination(40, TimeUnit.SECONDS)
            val gone = synchronized(dead) { dead.toList() }
            all.addAll(my.filter { it !in gone })
        }
        for (u in lists()) {
            try {
                val t = open(fetch(dir, u, LIST_AGE)).use { it.bufferedReader().readText() }
                val p = M3u.parse(t)
                all.addAll(p.channels)
                declared.addAll(p.guides)
                if (p.channels.isEmpty()) {
                    // do not keep a web page in the cache as if it was a playlist
                    cacheFile(dir, u).delete()
                    bad.add("$u: " + (if (p.locked > 0) "only locked (DRM) channels" else "this link is not an M3U playlist"))
                }
            } catch (e: Exception) {
                bad.add("$u: ${e.message}")
            }
        }
        channels = all
        offline = synchronized(dead) { dead.sortedBy { it.number } }
        problems = bad
        return declared.distinct()
    }

    private val quick by lazy { Http.client.newBuilder().callTimeout(9, TimeUnit.SECONDS).build() }

    /** Picks the first address of the channel that answers with a real stream. */
    private fun check(c: TvChannel): Boolean {
        for ((i, s) in c.streams.withIndex()) {
            try {
                val b = Request.Builder().url(s.url).header("User-Agent", "Kodi/21.0 (Linux; Android) ElenaKodi")
                for ((k, v) in s.headers) b.header(k, v)
                val ok = quick.newCall(b.build()).execute().use { r ->
                    if (!r.isSuccessful) false
                    else {
                        val head = r.peekBody(4096).string()
                        head.contains("#EXTM3U") || head.contains("<MPD") || (r.header("Content-Type") ?: "").startsWith("video/")
                    }
                }
                if (ok) {
                    c.pick = i
                    return true
                }
            } catch (e: Exception) {
            }
        }
        return false
    }

    private fun loadGuide(dir: File, declared: List<String>, force: Boolean) {
        val chs = channels
        if (chs.isEmpty()) return
        val from = System.currentTimeMillis() - 3 * 3600_000L
        val to = from + 51 * 3600_000L
        val got = HashMap<String, List<TvProg>>()
        val names = HashMap<String, MutableList<Int>>()
        val ids = HashMap<String, MutableList<Int>>()
        for ((i, c) in chs.withIndex()) {
            val k = TvNames.key(c.name)
            if (k.isNotEmpty()) names.getOrPut(k) { ArrayList() }.add(i)
            if (c.tvgId.isNotEmpty()) ids.getOrPut(c.tvgId.lowercase()) { ArrayList() }.add(i)
        }
        var err = ""
        // the user's own guides and those named by the playlists come first; ids are only trusted there
        val own = (guides() + declared).distinct()
        for (u in (own + EPG_MY).distinct()) {
            try {
                val f = fetch(dir, u, if (force) 0L else GUIDE_AGE)
                val r = open(f).use { Xmltv.parse(it, if (u in own) ids else emptyMap(), names, from, to) }
                for ((i, l) in r) if (chs[i].id !in got) got[chs[i].id] = l
            } catch (e: Exception) {
                err = "${u.substringAfterLast('/')}: ${e.message}"
            }
            guide = HashMap(got)
            tell()
        }
        guideProblem = err
        // forget files that were not used for a week
        dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 7 * 86400_000L) it.delete() }
    }
}

object LiveTv {
    /** Starts [ch]; the player zaps through [list]. */
    fun play(act: MainActivity, ch: TvChannel, list: List<TvChannel>) {
        TvSession.list = if (ch in list) list else listOf(ch)
        act.startPlayer(ch.stream.url, ch.name, emptyList(), ch.stream.headerText)
    }

    fun line(p: TvProg): String = "${tvClock(p.start)}–${tvClock(p.stop)}  ${p.title}"
}

private fun logoOf(c: TvChannel): String? = if (c.logo.startsWith("http")) "img:" + c.logo else null

/** Channels with what is on now and next. [group] = null: everything (or the groups, when the list is long). */
class TvChannelsScreen(act: MainActivity, private val group: String? = null) :
    ListScreen(act, group ?: "Channels", { emptyList() }) {
    private var showing = false
    private val onData: () -> Unit = { if (showing) refreshRows() }
    private val minute = object : Runnable {
        override fun run() {
            if (!showing) return
            refreshRows()
            act.ui.postDelayed(this, 60_000)
        }
    }

    init {
        provider = { build() }
    }

    private fun refreshRows() {
        subTv.text = when {
            TvRepo.loading -> "Checking which channels are on air…"
            TvRepo.guideLoading -> "Loading the TV guide…"
            else -> ""
        }
        reload()
    }

    private fun build(): List<Entry> {
        val all = TvRepo.channels
        val out = ArrayList<Entry>()
        val groups = all.map { it.group.ifEmpty { "Other" } }.distinct()
        if (group == null && all.size > 60 && groups.size > 1) {
            out.add(Entry("All channels", "${all.size} channels") { act.push(TvChannelsScreen(act, ALL)) })
            for (g in groups) {
                out.add(Entry(g, "${all.count { it.group.ifEmpty { "Other" } == g }} channels") { act.push(TvChannelsScreen(act, g)) })
            }
        } else {
            val l = if (group == null || group == ALL) all else all.filter { it.group.ifEmpty { "Other" } == group }
            val t = System.currentTimeMillis()
            for (c in l) {
                val (n, x) = TvRepo.nowNext(c, t)
                val sub = when {
                    n != null -> LiveTv.line(n) + (if (x != null) "   ·   Next ${tvClock(x.start)} ${x.title}" else "")
                    x != null -> "Next ${LiveTv.line(x)}"
                    else -> "No guide for this channel"
                }
                out.add(
                    Entry(
                        c.name, sub, if (c.number > 0) "${c.number}" else "", thumb = logoOf(c),
                        progress = if (n != null) ((t - n.start).toFloat() / (n.stop - n.start)).coerceIn(0.01f, 1f) else 0f,
                        menu = {
                            listOf(
                                Pair("Watch") { LiveTv.play(act, c, l) },
                                Pair("Guide for ${c.name}") { act.push(tvChannelGuide(act, c, l)) },
                                Pair("Check channels again") { TvRepo.ensure(act, true) }
                            )
                        }
                    ) { LiveTv.play(act, c, l) }
                )
            }
        }
        if (group == null) {
            if (all.isEmpty()) {
                if (TvRepo.loading) out.add(Entry("Loading…", "Checking which channels are on air") {})
                else out.add(Entry("No channel found right now", "Tap to try again") { TvRepo.ensure(act, true) })
            }
            out.add(Entry("YouTube Live", "Astro Awani, Bernama and others that broadcast on YouTube") { act.push(youtubeLiveScreen(act)) })
            val off = TvRepo.offline
            if (off.isNotEmpty() && !TvRepo.loading) {
                out.add(Entry("Not available now (${off.size})", off.joinToString(", ") { it.name }) {
                    act.overlay.showMessage(
                        "Not available now",
                        off.joinToString(", ") { it.name } +
                            "\n\nTheir stream did not answer. It may be closed to other apps, blocked by a VPN, or off for now. Long-press a channel → Check channels again."
                    )
                })
            }
            for (p in TvRepo.problems) out.add(Entry("Playlist problem", p) { act.overlay.showMessage("Playlist problem", p) })
        }
        return out
    }

    override fun onShow() {
        showing = true
        TvRepo.listen(onData)
        TvRepo.ensure(act)
        super.onShow()
        act.ui.removeCallbacks(minute)
        minute.run()
    }

    override fun onHide() {
        showing = false
        TvRepo.unlisten(onData)
        act.ui.removeCallbacks(minute)
        super.onHide()
    }

    companion object {
        private const val ALL = "All channels"
    }
}

/** The schedule of one channel. */
fun tvChannelGuide(act: MainActivity, c: TvChannel, list: List<TvChannel>): ListScreen = ListScreen(act, c.name) {
    val now = System.currentTimeMillis()
    val day = SimpleDateFormat("EEE", Locale.getDefault())
    val l = TvRepo.progs(c).filter { it.stop > now }.map { p ->
        val on = now >= p.start
        Entry("${tvClock(p.start)}  ${p.title}", p.desc, if (on) "Now" else day.format(Date(p.start))) {
            tvProgramme(act, c, p, list)
        }
    }
    l.ifEmpty { listOf(Entry("No guide for this channel", "Tap to watch it") { LiveTv.play(act, c, list) }) }
}

/** On now → play. Later → details, with a way to watch the channel. */
fun tvProgramme(act: MainActivity, c: TvChannel, p: TvProg?, list: List<TvChannel>) {
    if (p == null || System.currentTimeMillis() in p.start until p.stop) {
        LiveTv.play(act, c, list)
        return
    }
    act.overlay.showChoice("${p.title} · ${c.name} ${tvClock(p.start)}–${tvClock(p.stop)}", listOf("Watch ${c.name} now", "Details", "Close"), 0) { i ->
        when (i) {
            0 -> LiveTv.play(act, c, list)
            1 -> act.overlay.showMessage(p.title, "${c.name}\n${LiveTv.line(p)}\n\n${p.desc}")
        }
    }
}

/** Playlists (M3U) and guides (XMLTV) used by TV Channel. */
fun tvSourcesScreen(act: MainActivity): ListScreen {
    lateinit var self: ListScreen
    fun done() {
        TvRepo.changed()
        self.reload()
    }
    fun add(isList: Boolean) = act.promptText(if (isList) "M3U playlist link" else "TV guide (XMLTV) link", "https://") { v ->
        val u = v.trim()
        if (!u.startsWith("http://") && !u.startsWith("https://") || u.length < 12) {
            act.overlay.showMessage("Link not added", "The link must start with http:// or https://")
        } else {
            if (isList) Prefs.tvLists = (TvRepo.lists() + u).distinct().joinToString("\n")
            else Prefs.tvGuides = (TvRepo.guides() + u).distinct().joinToString("\n")
            done()
        }
    }
    fun remove(isList: Boolean, u: String) = act.overlay.showChoice("Remove this link?", listOf("Keep", "Remove"), 0) { i ->
        if (i == 1) {
            if (isList) Prefs.tvLists = (TvRepo.lists() - u).joinToString("\n")
            else Prefs.tvGuides = (TvRepo.guides() - u).joinToString("\n")
            done()
        }
    }
    self = ListScreen(act, "Playlists & guide") {
        val out = ArrayList<Entry>()
        out.add(Entry("Malaysia Free TV", "Free-to-air channels, with TV guide", if (Prefs.tvBuiltin) "On" else "Off") {
            Prefs.tvBuiltin = !Prefs.tvBuiltin
            done()
        })
        out.add(Entry("Add playlist (M3U link)…", "Your own channel list. Short links work too") { add(true) })
        for (u in TvRepo.lists()) out.add(Entry(u, "Playlist · tap to remove") { remove(true, u) })
        out.add(Entry("Add TV guide (XMLTV link)…", "Only needed when the playlist does not bring its own guide") { add(false) })
        for (u in TvRepo.guides()) out.add(Entry(u, "TV guide · tap to remove") { remove(false, u) })
        out
    }
    return self
}

// ------------------------------------------------------------------ TV guide grid

class TvGuideScreen(act: MainActivity) : Screen(act) {
    private val root = LinearLayout(act)
    private val status = tv(act, "", 13f, Col.DIM)
    private val dTitle = tv(act, "", 18f, Col.ACCENT, true)
    private val dInfo = tv(act, "", 13f, Col.DIM)
    private val dPlot = tv(act, "", 13f, Col.TEXT)
    private val grid = TvGrid(act)
    private var showing = false
    private val onData: () -> Unit = { if (showing) refresh() }
    private val minute = object : Runnable {
        override fun run() {
            if (!showing) return
            refresh()
            act.ui.postDelayed(this, 60_000)
        }
    }

    override val view: View get() = root

    init {
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.BLACK)
        // left side is kept free for the Back button
        root.setPadding(act.dp(20), act.dp(8), act.dp(20), act.dp(8))
        val head = LinearLayout(act)
        head.setPadding(act.dp(60), 0, 0, 0)
        head.addView(tv(act, "TV guide", 24f, Col.ACCENT), LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(status, LinearLayout.LayoutParams(WRAP, WRAP))
        root.addView(head, LinearLayout.LayoutParams(MATCH, WRAP))
        for ((v, n) in listOf(dTitle to 1, dInfo to 1, dPlot to 2)) {
            v.setLines(n)
            v.ellipsize = TextUtils.TruncateAt.END
            v.setPadding(act.dp(60), 0, 0, 0)
            root.addView(v, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        root.addView(grid, LinearLayout.LayoutParams(MATCH, 0, 1f).also { it.topMargin = act.dp(6) })
        grid.onSelect = { c, p ->
            dTitle.text = p?.title ?: c.name
            dInfo.text = if (p != null) "${c.name}   ${tvClock(p.start)}–${tvClock(p.stop)}" else "No guide at this time. Press OK to watch"
            dPlot.text = p?.desc ?: ""
        }
        grid.onPick = { c, p -> tvProgramme(act, c, p, TvRepo.channels) }
    }

    private fun refresh() {
        status.text = when {
            TvRepo.loading -> "Loading channels…"
            TvRepo.guideLoading -> "Loading guide…"
            TvRepo.guideProblem.isNotEmpty() -> "Part of the guide could not be loaded"
            else -> ""
        }
        if (TvRepo.channels.isEmpty() && !TvRepo.loading) dTitle.text = "No channel found right now"
        grid.setRows(TvRepo.channels)
    }

    override fun onContext() {
        val c = grid.channel()
        if (c == null) {
            super.onContext()
            return
        }
        act.overlay.showChoice(c.name, listOf("Watch", "Guide for ${c.name}", "Jump to now", "Load the guide again"), -1) { i ->
            when (i) {
                0 -> LiveTv.play(act, c, TvRepo.channels)
                1 -> act.push(tvChannelGuide(act, c, TvRepo.channels))
                2 -> grid.toNow()
                3 -> TvRepo.ensure(act, true)
            }
        }
    }

    override fun onShow() {
        showing = true
        TvRepo.listen(onData)
        TvRepo.ensure(act)
        act.ui.removeCallbacks(minute)
        minute.run()
    }

    override fun onHide() {
        showing = false
        TvRepo.unlisten(onData)
        act.ui.removeCallbacks(minute)
    }

    override fun focusTarget(): View? = grid
}

/** Channels down the side, time across the top. D-pad / gamepad moves by programme; touch drags, first tap picks, second opens. */
class TvGrid(c: Context) : View(c) {
    var onSelect: ((TvChannel, TvProg?) -> Unit)? = null
    var onPick: ((TvChannel, TvProg?) -> Unit)? = null

    private var rows: List<TvChannel> = emptyList()
    private var row = 0
    private var cursor = System.currentTimeMillis()
    private var left = floor30(cursor)
    private var topPx = 0f
    private val span = 120 * 60_000L
    private val rowH = c.dp(44).toFloat()
    private val headH = c.dp(24).toFloat()
    private val nameW = c.dp(120).toFloat()
    private val gap = c.dp(2).toFloat()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        tp.textSize = 14f * resources.displayMetrics.scaledDensity
    }

    private fun floor30(t: Long) = t - Math.floorMod(t, 30 * 60_000L)
    private fun minT() = floor30(System.currentTimeMillis())
    private fun maxT() = minT() + 46 * 3600_000L

    fun channel(): TvChannel? = rows.getOrNull(row)
    private fun progAt(c: TvChannel, t: Long): TvProg? = TvRepo.progs(c).firstOrNull { t >= it.start && t < it.stop }

    fun setRows(l: List<TvChannel>) {
        val cur = channel()
        rows = l
        val k = if (cur != null) l.indexOfFirst { it.id == cur.id } else -1
        row = if (k >= 0) k else row.coerceIn(0, maxOf(0, l.size - 1))
        if (cursor < minT()) cursor = System.currentTimeMillis()
        if (left < minT()) left = minT()
        changed()
    }

    fun toNow() {
        cursor = System.currentTimeMillis()
        left = minT()
        changed()
    }

    private fun changed() {
        channel()?.let { onSelect?.invoke(it, progAt(it, cursor)) }
        invalidate()
    }

    private fun maxTop() = (rows.size * rowH - (height - headH)).coerceAtLeast(0f)

    private fun reveal() {
        val y = row * rowH
        if (y < topPx) topPx = y
        if (y + rowH > topPx + height - headH) topPx = y + rowH - (height - headH)
        topPx = topPx.coerceIn(0f, maxTop())
        if (cursor < left || cursor >= left + span) left = floor30(cursor).coerceIn(minT(), maxT())
    }

    private fun side(d: Int) {
        val c = channel() ?: return
        val cur = progAt(c, cursor)
        val t = if (d > 0) {
            cur?.stop ?: (TvRepo.progs(c).firstOrNull { it.start > cursor && it.start < cursor + 30 * 60_000L }?.start ?: (floor30(cursor) + 30 * 60_000L))
        } else {
            val e = (cur?.start ?: floor30(cursor)) - 1
            progAt(c, e)?.start ?: floor30(e)
        }
        // never before "now": the programme that is on now is the first one
        cursor = t.coerceAtMost(maxT()).coerceAtLeast(System.currentTimeMillis())
        reveal()
        changed()
    }

    private fun move(d: Int) {
        if (rows.isEmpty()) return
        row = (row + d).coerceIn(0, rows.size - 1)
        reveal()
        changed()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> side(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> side(1)
            KeyEvent.KEYCODE_DPAD_UP -> move(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> move(1)
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_BUTTON_L1 -> move(-6)
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_BUTTON_R1 -> move(6)
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                if ((event?.repeatCount ?: 0) == 0) pick()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    private fun pick() {
        channel()?.let { onPick?.invoke(it, progAt(it, cursor)) }
    }

    private var dx0 = 0f
    private var dy0 = 0f
    private var left0 = 0L
    private var top0 = 0f
    private var drag = false

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dx0 = e.x; dy0 = e.y; left0 = left; top0 = topPx; drag = false
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - dx0
                val dy = e.y - dy0
                if (!drag && Math.hypot(dx.toDouble(), dy.toDouble()) > context.dp(10)) drag = true
                if (drag) {
                    left = (left0 - (dx / (width - nameW).coerceAtLeast(1f) * span).toLong()).coerceIn(minT(), maxT())
                    topPx = (top0 - dy).coerceIn(0f, maxTop())
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> if (!drag && e.y > headH) {
                val r = ((e.y - headH + topPx) / rowH).toInt()
                val c = rows.getOrNull(r)
                if (c != null) {
                    val t = if (e.x < nameW) System.currentTimeMillis()
                    else left + ((e.x - nameW) / (width - nameW) * span).toLong()
                    val same = r == row && (progAt(c, t)?.let { it === progAt(c, cursor) } ?: (progAt(c, cursor) == null))
                    requestFocus()
                    row = r
                    cursor = t
                    changed()
                    if (same) pick()
                }
            }
        }
        return true
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    private fun text(cv: Canvas, s: String, x: Float, y: Float, w: Float) {
        if (w < context.dp(12)) return
        cv.drawText(TextUtils.ellipsize(s, tp, w, TextUtils.TruncateAt.END).toString(), x, y - (tp.ascent() + tp.descent()) / 2f, tp)
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = context.dp(7).toFloat()
        fun x(t: Long) = nameW + (t - left).toFloat() / span * (w - nameW)
        val now = System.currentTimeMillis()

        // rows
        cv.save()
        cv.clipRect(0f, headH, w, h)
        val first = (topPx / rowH).toInt()
        var r = first
        while (r < rows.size && headH + r * rowH - topPx < h) {
            val c = rows[r]
            val y = headH + r * rowH - topPx
            p.style = Paint.Style.FILL
            p.color = Color.parseColor(if (r == row) "#1B2A38" else "#14181F")
            cv.drawRect(0f, y, nameW - gap, y + rowH - gap, p)
            tp.color = if (r == row) Col.ACCENT else Col.TEXT
            text(cv, (if (c.number > 0) "${c.number}  " else "") + c.name, pad, y + rowH / 2f, nameW - gap - pad * 2)
            cv.save()
            cv.clipRect(nameW, y, w, y + rowH)
            val l = TvRepo.progs(c)
            val sel = if (r == row) progAt(c, cursor) else null
            if (l.none { it.stop > left && it.start < left + span }) {
                tp.color = Col.DIM
                text(cv, "No guide", nameW + pad, y + rowH / 2f, w - nameW - pad * 2)
            }
            for (g in l) {
                if (g.stop <= left) continue
                if (g.start >= left + span) break
                val a = x(g.start).coerceAtLeast(nameW)
                val b = x(g.stop).coerceAtMost(w)
                p.style = Paint.Style.FILL
                p.color = Color.parseColor(if (g === sel) "#2F5E86" else if (now in g.start until g.stop) "#26323E" else "#171B21")
                cv.drawRect(a, y, b - gap, y + rowH - gap, p)
                tp.color = if (g === sel) Color.WHITE else Col.TEXT
                text(cv, g.title, a + pad, y + rowH / 2f, b - a - gap - pad * 2)
            }
            if (r == row && isFocused) {
                p.style = Paint.Style.STROKE
                p.strokeWidth = gap
                p.color = Col.BORDER
                val a = if (sel != null) x(sel.start).coerceAtLeast(nameW) else nameW
                val b = if (sel != null) x(sel.stop).coerceAtMost(w) else w
                cv.drawRect(a + gap / 2, y + gap / 2, b - gap * 1.5f, y + rowH - gap * 1.5f, p)
            }
            cv.restore()
            r++
        }
        if (now >= left && now < left + span) {
            p.style = Paint.Style.FILL
            p.color = Color.parseColor("#E05252")
            cv.drawRect(x(now), headH, x(now) + gap, h, p)
        }
        cv.restore()

        // time bar
        tp.color = Col.DIM
        var t = floor30(left)
        while (t < left + span) {
            if (t >= left) text(cv, tvClock(t), x(t) + pad / 2, headH / 2f, context.dp(70).toFloat())
            t += 30 * 60_000L
        }
        text(cv, SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(left)), pad, headH / 2f, nameW - pad)
    }
}
