package com.elena.kodi

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Environment
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.graphics.drawable.GradientDrawable
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

abstract class Screen(val act: MainActivity) {
    abstract val view: View
    var saved: View? = null
    open fun onShow() {}
    open fun onHide() {}
    open fun onBack(): Boolean = false
    open fun focusTarget(): View? = null
}

class Entry(
    val title: String,
    val sub: String = "",
    val right: String = "",
    val thumb: String? = null,
    val progress: Float = 0f,
    val onClick: () -> Unit
)

fun titleOf(path: String): String =
    if (path.startsWith("/")) File(path).nameWithoutExtension
    else path.substringBefore('?').substringAfterLast('/').ifEmpty { path }

// ------------------------------------------------------------------ Home

fun roundClip(v: View, r: Int) {
    v.outlineProvider = object : android.view.ViewOutlineProvider() {
        override fun getOutline(view: View, o: android.graphics.Outline) {
            o.setRoundRect(0, 0, view.width, view.height, r.toFloat())
        }
    }
    v.clipToOutline = true
}

class PosterCard(c: Context, title: String, path: String, progress: Float, onClick: () -> Unit) : FocusRow(c) {
    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(c.dp(8), c.dp(8), c.dp(8), c.dp(8))
        focusScale = 1.07f
        val iv = ImageView(c)
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        iv.setBackgroundColor(Color.parseColor("#33FFFFFF"))
        roundClip(iv, c.dp(12))
        addView(iv, LayoutParams(c.dp(210), c.dp(118)))
        val t = tv(c, title, 14f)
        t.maxLines = 2
        t.ellipsize = TextUtils.TruncateAt.END
        t.setPadding(c.dp(2), c.dp(6), 0, c.dp(2))
        addView(t, LayoutParams(c.dp(210), WRAP))
        if (progress > 0f) {
            val pb = ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal)
            pb.max = 1000
            pb.progress = (progress * 1000).toInt()
            pb.progressTintList = ColorStateList.valueOf(Col.ACCENT)
            addView(pb, LayoutParams(c.dp(210), c.dp(4)))
        }
        onActivate = onClick
        val bmp = Thumbs.peek(path)
        if (bmp != null) {
            iv.setImageBitmap(bmp)
        } else {
            iv.tag = path
            Thumbs.load(path, { iv.tag == path }) { b -> if (b != null && iv.tag == path) iv.setImageBitmap(b) }
        }
    }
}

class HomeScreen(act: MainActivity) : Screen(act) {
    private val root = FrameLayout(act)
    private val clock = tv(act, "", 24f, Col.TEXT, true)
    private val bannerBox = LinearLayout(act)
    private val rows = LinearLayout(act)
    private val menuRow = LinearLayout(act)
    private val fanart = ImageView(act)
    private val heroTitle = tv(act, "", 34f, Col.TEXT, true)
    private val heroSub = tv(act, "", 15f, Col.DIM)
    private var firstMenu: View? = null
    private var fanPath: String? = null

    private val tick = object : Runnable {
        override fun run() {
            clock.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            act.ui.postDelayed(this, 20000)
        }
    }

    override val view: View get() = root

    private fun pill(label: String, run: () -> Unit): FocusRow {
        val r = FocusRow(act)
        r.gravity = Gravity.CENTER
        r.setPadding(act.dp(22), act.dp(9), act.dp(22), act.dp(9))
        r.addView(tv(act, label, 20f, Col.TEXT, true))
        r.onActivate = run
        return r
    }

    init {
        root.background = bgGradient()
        fanart.scaleType = ImageView.ScaleType.CENTER_CROP
        fanart.alpha = 0.55f
        root.addView(fanart, FrameLayout.LayoutParams(MATCH, MATCH))
        val shade = View(act)
        shade.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor("#990B0D12"), Color.parseColor("#D90B0D12"), Color.parseColor("#F20B0D12"))
        )
        root.addView(shade, FrameLayout.LayoutParams(MATCH, MATCH))

        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(act.dp(36), act.dp(14), act.dp(36), act.dp(10))

        // bar atas: logo | menu pil | jam
        val head = LinearLayout(act)
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(tv(act, "ElenaKodi", 22f, Col.ACCENT, true), LinearLayout.LayoutParams(WRAP, WRAP).also { it.rightMargin = act.dp(22) })
        menuRow.orientation = LinearLayout.HORIZONTAL
        menuRow.gravity = Gravity.CENTER_VERTICAL
        menuRow.background = rounded(Color.parseColor("#26FFFFFF"), act.dp(30).toFloat())
        menuRow.setPadding(act.dp(6), act.dp(4), act.dp(6), act.dp(4))
        val items = listOf<Pair<String, () -> Unit>>(
            Pair("Video") { act.push(FolderScreen(act)) },
            Pair("Fail") { act.push(FileBrowserScreen(act)) },
            Pair("Terkini") { act.push(recentScreen(act)) },
            Pair("Addon") { act.push(addonsHome(act)) },
            Pair("Elenaku") { act.push(SettingsScreen(act)) }
        )
        for ((label, run) in items) {
            val r = pill(label, run)
            menuRow.addView(r, LinearLayout.LayoutParams(WRAP, WRAP).also { it.rightMargin = act.dp(2) })
            if (firstMenu == null) firstMenu = r
        }
        head.addView(menuRow, LinearLayout.LayoutParams(WRAP, WRAP))
        head.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(clock)
        col.addView(head, LinearLayout.LayoutParams(MATCH, WRAP))

        bannerBox.orientation = LinearLayout.VERTICAL
        col.addView(bannerBox, LinearLayout.LayoutParams(MATCH, WRAP))

        // hero
        val hero = LinearLayout(act)
        hero.orientation = LinearLayout.VERTICAL
        hero.setPadding(act.dp(8), act.dp(22), act.dp(8), act.dp(6))
        heroTitle.maxLines = 2
        heroTitle.ellipsize = TextUtils.TruncateAt.END
        hero.addView(heroTitle)
        hero.addView(heroSub)
        col.addView(hero, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // widget
        rows.orientation = LinearLayout.VERTICAL
        col.addView(rows, LinearLayout.LayoutParams(MATCH, WRAP))
        root.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private fun banner(text: String, run: () -> Unit): FocusRow {
        val r = FocusRow(act)
        r.addView(tv(act, text, 16f, Col.TEXT, true))
        r.background = rounded(Color.parseColor("#33FFB300"), act.dp(14).toFloat())
        r.onActivate = run
        val lp = LinearLayout.LayoutParams(MATCH, WRAP)
        lp.topMargin = act.dp(8)
        r.layoutParams = lp
        return r
    }

    private fun widget(label: String, cards: List<PosterCard>) {
        if (cards.isEmpty()) return
        val t = tv(act, label, 17f, Col.DIM, true)
        t.setPadding(act.dp(10), act.dp(6), 0, act.dp(0))
        rows.addView(t)
        val hs = HorizontalScrollView(act)
        hs.isHorizontalScrollBarEnabled = false
        val row = LinearLayout(act)
        row.orientation = LinearLayout.HORIZONTAL
        for (c in cards) row.addView(c)
        hs.addView(row)
        rows.addView(hs, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun setFanart(path: String?, title: String, sub: String) {
        heroTitle.text = title
        heroSub.text = sub
        if (path == null || path == fanPath) return
        fanPath = path
        val bmp = Thumbs.peek(path)
        if (bmp != null) {
            fanart.setImageBitmap(bmp)
        } else {
            fanart.setImageDrawable(null)
            Thumbs.load(path, { fanPath == path }) { b -> if (b != null && fanPath == path) fanart.setImageBitmap(b) }
        }
    }

    private fun refresh() {
        bannerBox.removeAllViews()
        if (!act.hasAccess()) {
            bannerBox.addView(banner("Akses fail diperlukan untuk imbas video — tekan untuk benarkan") { act.requestAccess() })
        }
        Updater.latest?.let { u ->
            bannerBox.addView(banner("Kemas kini ${u.tag} tersedia — tekan untuk pasang") { act.offerUpdate(u) })
        }
        rows.removeAllViews()
        val rec = History.recent(12).filter { it.path.startsWith("http") || File(it.path).exists() }
        val cont = rec.map { e ->
            val prog = if (e.dur > 0) e.pos.toFloat() / e.dur else 0f
            PosterCard(act, titleOf(e.path), e.path, prog) { act.playPaths(listOf(e.path), 0) }
        }
        widget("Sambung menonton", cont)
        val recentPaths = rec.map { it.path }.toSet()
        val fresh = Library.items.sortedByDescending { it.modified }.filter { it.path !in recentPaths }.take(12)
        widget("Terbaru ditambah", fresh.map { v ->
            PosterCard(act, titleOf(v.path), v.path, 0f) { act.playPaths(listOf(v.path), 0) }
        })
        val top = rec.firstOrNull()
        if (top != null) {
            setFanart(top.path, titleOf(top.path), "Teruskan menonton")
        } else if (fresh.isNotEmpty()) {
            setFanart(fresh[0].path, titleOf(fresh[0].path), "Terbaru ditambah")
        } else {
            setFanart(null, "Selamat datang, abang", "Pasang addon atau imbas video untuk mula")
        }
    }

    override fun onShow() {
        act.ui.removeCallbacks(tick)
        tick.run()
        refresh()
        act.ensureScan { refresh() }
        if (Prefs.autoUpdate && !act.updateChecked) {
            act.updateChecked = true
            act.checkUpdate(false) { refresh() }
        }
    }

    override fun onHide() {
        act.ui.removeCallbacks(tick)
    }

    override fun focusTarget(): View? = firstMenu
}

// ------------------------------------------------------------------ Senarai

class EntryCell(c: Context) : LinearLayout(c) {
    private val iv = ImageView(c)
    private val t1 = tv(c, "", 18f)
    private val t2 = tv(c, "", 13f, Col.DIM)
    private val right = tv(c, "", 15f, Col.ACCENT, true)
    private val pb = ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(c.dp(12), c.dp(7), c.dp(14), c.dp(7))
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        iv.setBackgroundColor(Color.parseColor("#33000000"))
        roundClip(iv, c.dp(10))
        val ivLp = LayoutParams(c.dp(118), c.dp(66))
        ivLp.rightMargin = c.dp(12)
        addView(iv, ivLp)
        val col = LinearLayout(c)
        col.orientation = VERTICAL
        t1.maxLines = 2
        t1.ellipsize = TextUtils.TruncateAt.END
        t2.maxLines = 1
        t2.ellipsize = TextUtils.TruncateAt.END
        pb.max = 1000
        pb.progressTintList = ColorStateList.valueOf(Col.ACCENT)
        col.addView(t1)
        col.addView(t2)
        col.addView(pb, LayoutParams(MATCH, c.dp(5)))
        addView(col, LayoutParams(0, WRAP, 1f))
        addView(right, LayoutParams(WRAP, WRAP))
    }

    fun bind(e: Entry) {
        t1.text = e.title
        t2.text = e.sub
        t2.visibility = if (e.sub.isEmpty()) View.GONE else View.VISIBLE
        right.text = e.right
        if (e.progress > 0f) {
            pb.visibility = View.VISIBLE
            pb.progress = (e.progress * 1000).toInt()
        } else {
            pb.visibility = View.GONE
        }
        val th = e.thumb
        if (th != null) {
            iv.visibility = View.VISIBLE
            iv.tag = th
            val cached = Thumbs.peek(th)
            if (cached != null) {
                iv.setImageBitmap(cached)
            } else {
                iv.setImageDrawable(null)
                Thumbs.load(th, { iv.tag == th }) { b -> if (b != null && iv.tag == th) iv.setImageBitmap(b) }
            }
        } else {
            iv.visibility = View.GONE
        }
    }
}

open class ListScreen(act: MainActivity, private val title: String, var provider: () -> List<Entry>) : Screen(act) {
    protected val root = FrameLayout(act)
    protected val subTv = tv(act, "", 14f, Col.DIM)
    protected val list = KodiList(act)
    private var entries: List<Entry> = emptyList()
    private var focusedOnce = false

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = entries.size
        override fun getItem(position: Int): Any = entries[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val cell = (convertView as? EntryCell) ?: EntryCell(act)
            cell.bind(entries[position])
            return cell
        }
    }

    override val view: View get() = root

    init {
        root.background = bgGradient()
        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(act.dp(44), act.dp(18), act.dp(44), act.dp(10))
        col.addView(tv(act, title, 28f, Col.TEXT, true))
        subTv.maxLines = 1
        subTv.ellipsize = TextUtils.TruncateAt.MIDDLE
        subTv.setPadding(0, 0, 0, act.dp(8))
        col.addView(subTv)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ -> entries.getOrNull(pos)?.let { it.onClick() } }
        col.addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    fun reload() {
        val keep = list.selectedItemPosition
        entries = provider()
        adapter.notifyDataSetChanged()
        if (keep in entries.indices) list.setSelection(keep)
    }

    override fun onShow() {
        reload()
        if (!focusedOnce) {
            focusedOnce = true
            list.setSelection(0)
        }
    }

    override fun focusTarget(): View? = list
}

fun buildFolderEntries(act: MainActivity): List<Entry> {
    val out = ArrayList<Entry>()
    out.add(Entry("Imbas semula perpustakaan", "Cari video baharu dalam storan") {
        act.ensureScan(true) { (act.current() as? ListScreen)?.reload() }
    })
    out.add(Entry("Buka URL / pautan strim", "http(s)://… (mp4, mkv, m3u8, mpd)") { act.promptUrl() })
    if (!act.hasAccess()) {
        out.add(Entry("Akses fail belum diberi", "Tekan untuk benarkan akses") { act.requestAccess() })
        return out
    }
    if (!Library.scanned) {
        out.add(Entry("Mengimbas video…", "Sila tunggu sebentar") {})
        return out
    }
    val groups = Library.items.groupBy { File(it.path).parent ?: "/" }
        .entries.sortedBy { File(it.key).name.lowercase() }
    for ((dir, vids) in groups) {
        val name = File(dir).name.ifEmpty { dir }
        out.add(Entry(name, dir, "${vids.size}") {
            act.push(videoListScreen(act, name, vids.sortedBy { it.name.lowercase() }))
        })
    }
    return out
}

fun videoEntries(act: MainActivity, vids: List<VideoItem>): List<Entry> {
    val paths = vids.map { it.path }
    return vids.mapIndexed { i, v ->
        val h = History.get(v.path)
        val prog = if (h != null && h.dur > 0) h.pos.toFloat() / h.dur else 0f
        val date = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(v.modified))
        Entry(
            v.name.substringBeforeLast('.'),
            fmtSize(v.size) + " · " + date,
            if (h != null && h.pos > 5000) fmtTime(h.pos) else "",
            v.path,
            prog
        ) { act.playPaths(paths, i) }
    }
}

fun videoListScreen(act: MainActivity, title: String, vids: List<VideoItem>): ListScreen =
    ListScreen(act, title) { videoEntries(act, vids) }

fun recentScreen(act: MainActivity): ListScreen = ListScreen(act, "Terkini") {
    val rec = History.recent(60).filter { it.path.startsWith("http") || File(it.path).exists() }
    val paths = rec.map { it.path }
    rec.mapIndexed { i, e ->
        Entry(
            titleOf(e.path),
            if (e.path.startsWith("/")) File(e.path).parent ?: "" else "Strim",
            if (e.pos > 5000) fmtTime(e.pos) else "",
            e.path,
            if (e.dur > 0) e.pos.toFloat() / e.dur else 0f
        ) { act.playPaths(paths, i) }
    }
}

class FolderScreen(act: MainActivity) : ListScreen(act, "Video", { buildFolderEntries(act) }) {
    override fun onShow() {
        super.onShow()
        if (act.hasAccess() && !Library.scanned) act.ensureScan { reload() }
    }
}

class FileBrowserScreen(act: MainActivity) : ListScreen(act, "Fail", { emptyList() }) {
    private var cur: File? = null
    private val roots = Library.roots(act)

    init {
        provider = { entries() }
    }

    private fun entries(): List<Entry> {
        val out = ArrayList<Entry>()
        val c = cur
        if (c == null) {
            for (r in roots) {
                val label = if (r == Environment.getExternalStorageDirectory()) "Storan dalaman" else r.name
                out.add(Entry(label, r.absolutePath) { go(r) })
            }
            return out
        }
        out.add(Entry("..", "Naik satu tahap") { go(if (roots.contains(c)) null else c.parentFile) })
        val kids = c.listFiles()?.filter { !it.name.startsWith(".") } ?: emptyList()
        for (d in kids.filter { it.isDirectory }.sortedBy { it.name.lowercase() }) {
            out.add(Entry(d.name) { go(d) })
        }
        val vids = kids.filter { it.isFile && Library.isVideo(it) }.sortedBy { it.name.lowercase() }
        val paths = vids.map { it.absolutePath }
        vids.forEachIndexed { i, f ->
            val h = History.get(f.absolutePath)
            out.add(
                Entry(
                    f.nameWithoutExtension, fmtSize(f.length()),
                    if (h != null && h.pos > 5000) fmtTime(h.pos) else "",
                    f.absolutePath,
                    if (h != null && h.dur > 0) h.pos.toFloat() / h.dur else 0f
                ) { act.playPaths(paths, i) }
            )
        }
        return out
    }

    private fun go(d: File?) {
        cur = d
        subTv.text = d?.absolutePath ?: ""
        reload()
        list.setSelection(0)
    }

    override fun onBack(): Boolean {
        val c = cur ?: return false
        go(if (roots.contains(c)) null else c.parentFile)
        return true
    }
}

// ------------------------------------------------------------------ Elenaku (tetapan)

class SettingsScreen(act: MainActivity) : Screen(act) {
    private val root = FrameLayout(act)
    private val left = LinearLayout(act)
    private val rightBox = FrameLayout(act)
    private val catRows = ArrayList<FocusRow>()
    private var curCat = -1
    private var curList: SettingsList? = null
    private val cats = listOf("VR Mode", "Video & Sarikata", "Kawalan Gamepad", "Sistem")

    override val view: View get() = root

    init {
        root.background = bgGradient()
        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(act.dp(44), act.dp(18), act.dp(44), act.dp(10))
        col.addView(tv(act, "Elenaku", 30f, Col.TEXT, true))
        val sub = tv(act, "Tetapan", 14f, Col.DIM)
        sub.setPadding(0, 0, 0, act.dp(10))
        col.addView(sub)

        val body = LinearLayout(act)
        body.orientation = LinearLayout.HORIZONTAL
        left.orientation = LinearLayout.VERTICAL
        cats.forEachIndexed { i, name ->
            val r = FocusRow(act)
            r.addView(tv(act, name, 20f, Col.TEXT, true))
            r.setOnFocusChangeListener { _, has -> if (has) showCat(i) }
            r.onSide = { d ->
                if (d > 0) {
                    curList?.focusFirst()
                    true
                } else {
                    false
                }
            }
            r.onActivate = { curList?.focusFirst() }
            catRows.add(r)
            left.addView(r, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        body.addView(left, LinearLayout.LayoutParams(act.dp(250), MATCH))
        val rb = LinearLayout.LayoutParams(0, MATCH, 1f)
        rb.leftMargin = act.dp(14)
        rightBox.background = rounded(Color.parseColor("#33000000"), act.dp(8).toFloat())
        rightBox.setPadding(act.dp(10), act.dp(8), act.dp(10), act.dp(8))
        body.addView(rightBox, rb)
        col.addView(body, LinearLayout.LayoutParams(MATCH, 0, 1f))
        col.addView(
            tv(act, "Kiri/Kanan: tukar nilai   A: pilih   B: kembali", 13f, Col.DIM),
            LinearLayout.LayoutParams(WRAP, WRAP)
        )
        root.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
        showCat(0)
    }

    private fun showCat(i: Int) {
        if (i == curCat) return
        curCat = i
        rightBox.removeAllViews()
        val sl = SettingsList(act, items(i)) { act.applyPrefs() }
        curList = sl
        val sc = ScrollView(act)
        sc.isVerticalScrollBarEnabled = false
        sc.addView(sl)
        rightBox.addView(sc, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    override fun focusTarget(): View? = catRows.firstOrNull()

    override fun onBack(): Boolean {
        if (curList != null && curList!!.hasFocus()) {
            catRows.getOrNull(curCat)?.requestFocusFromTouch()
            return true
        }
        return false
    }

    private fun beginCapture(a: Act) {
        act.overlay.showMessage("Tetapkan: ${a.label}", "Tekan butang pada gamepad / papan kekunci…\n(Tekan Back untuk batal)", null)
        act.captureKey = { code ->
            Keymap.set(a, code)
            act.overlay.dismiss()
            curList?.refreshAll()
        }
    }

    private fun items(i: Int): List<SettingItem> = when (i) {
        0 -> listOf(
            toggleItem("VR Mode (skrin berbelah kiri/kanan)", { Prefs.vr }, { Prefs.vr = it }),
            choiceItem("Format video 3D", Cfg.formats3d, { Prefs.vr3d }, { Prefs.vr3d = it }),
            choiceItem("Nisbah gambar VR", Cfg.ratios, { Prefs.vrRatio }, { Prefs.vrRatio = it }),
            numberItem("Zum video VR", 50, 150, 5, "%", { Prefs.vrZoom }, { Prefs.vrZoom = it }),
            numberItem("Jarak mata (laras manual)", -300, 300, 5, " px", { Prefs.vrSep }, { Prefs.vrSep = it }),
            numberItem("Anjakan menegak", -200, 200, 5, " px", { Prefs.vrV }, { Prefs.vrV = it }),
            numberItem("Saiz menu/UI dalam VR", 50, 100, 5, "%", { Prefs.vrUi }, { Prefs.vrUi = it }),
            choiceItem("Mod aspek video", Cfg.aspect, { Prefs.aspect }, { Prefs.aspect = it })
        )
        1 -> listOf(
            toggleItem("Muat sarikata luar automatik (.srt .vtt .ass)", { Prefs.subExt }, { Prefs.subExt = it }),
            toggleItem("Hidupkan sarikata secara automatik", { Prefs.subAuto }, { Prefs.subAuto = it }),
            choiceItem("Bahasa sarikata pilihan", Cfg.langNames, { Prefs.subLang }, { Prefs.subLang = it }),
            choiceItem("Bahasa audio pilihan", Cfg.langNames, { Prefs.audioLang }, { Prefs.audioLang = it }),
            numberItem("Saiz sarikata", 12, 60, 2, "", { Prefs.subSize }, { Prefs.subSize = it }),
            choiceItem("Warna sarikata", Cfg.subColors, { Prefs.subColor }, { Prefs.subColor = it }),
            choiceItem("Latar sarikata", Cfg.subBgs, { Prefs.subBg }, { Prefs.subBg = it }),
            toggleItem("Garisan tepi / bayang", { Prefs.subOutline }, { Prefs.subOutline = it }),
            numberItem("Kedudukan sarikata dari bawah", 0, 40, 2, "%", { Prefs.subPos }, { Prefs.subPos = it }),
            choiceItem("Encoding sarikata (jika bukan UTF-8)", Cfg.encLabels, { Prefs.subEnc }, { Prefs.subEnc = it }),
            toggleItem("Sambung dari kedudukan terakhir", { Prefs.resume }, { Prefs.resume = it }),
            numberItem("Lompatan kecil", 5, 60, 5, " saat", { Prefs.seekSmall }, { Prefs.seekSmall = it }),
            numberItem("Lompatan besar", 30, 300, 10, " saat", { Prefs.seekBig }, { Prefs.seekBig = it }),
            choiceItem("Kelajuan asal", Cfg.speedLabels, { Prefs.speed }, { Prefs.speed = it })
        )
        2 -> Act.values().map { a ->
            actionItem(a.label, { Keymap.nameOf(a) }) { beginCapture(a) }
        } + actionItem("Set semula semua ke asal") {
            Keymap.resetAll()
            curList?.refreshAll()
        }
        else -> listOf(
            actionItem(
                "Semak kemas kini sekarang",
                { Updater.latest?.let { "Tersedia ${it.tag}" } ?: "v${BuildConfig.VERSION_NAME}" }
            ) { act.checkUpdate(true) { curList?.refreshAll() } },
            toggleItem("Semak kemas kini bila app dibuka", { Prefs.autoUpdate }, { Prefs.autoUpdate = it }),
            actionItem("Imbas semula perpustakaan video", { "${Library.items.size} video" }) {
                act.ensureScan(true) { curList?.refreshAll() }
            },
            actionItem("Kosongkan sejarah tontonan") {
                History.clear()
                curList?.refreshAll()
            },
            infoItem("Versi", "ElenaKodi ${BuildConfig.VERSION_NAME}"),
            infoItem("Sumber kemas kini", "github.com/${Updater.REPO}")
        )
    }
}
