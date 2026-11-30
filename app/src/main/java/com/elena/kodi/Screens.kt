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
    private val bannerBox = LinearLayout(act)
    private val menuRow = LinearLayout(act)
    private val subBox = LinearLayout(act)
    private val subScroll = ScrollView(act)
    private val status = tv(act, "", 20f, Col.TEXT)
    private val menuViews = ArrayList<FocusRow>()
    private var curMenu = -1
    private var firstMenu: View? = null
    private val labels = listOf("Sejarah", "Terbaru", "Pustaka", "Layari", "Addon", "Elenaku")

    override val view: View get() = root

    init {
        root.setBackgroundColor(Color.BLACK)
        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(act.dp(30), act.dp(10), act.dp(30), act.dp(8))

        // logo tengah
        val logo = ImageView(act)
        logo.setImageResource(R.mipmap.ic_launcher)
        roundClip(logo, act.dp(24))
        col.addView(logo, LinearLayout.LayoutParams(act.dp(96), act.dp(96)).also {
            it.gravity = Gravity.CENTER_HORIZONTAL
            it.topMargin = act.dp(14)
        })

        bannerBox.orientation = LinearLayout.VERTICAL
        bannerBox.gravity = Gravity.CENTER_HORIZONTAL
        col.addView(bannerBox, LinearLayout.LayoutParams(MATCH, WRAP))

        // menu utama: label dibahagi rata
        menuRow.orientation = LinearLayout.HORIZONTAL
        menuRow.setPadding(0, act.dp(14), 0, act.dp(8))
        labels.forEachIndexed { i, label ->
            val r = FocusRow(act)
            r.id = View.generateViewId()
            r.setPadding(act.dp(8), act.dp(8), act.dp(8), act.dp(8))
            val t = tv(act, label, 24f, Col.TEXT, false)
            t.gravity = Gravity.CENTER
            r.addView(t)
            r.setOnFocusChangeListener { _, has -> if (has) showSub(i) }
            r.onActivate = { subRows().firstOrNull()?.requestFocus() }
            menuViews.add(r)
            menuRow.addView(r, LinearLayout.LayoutParams(0, WRAP, 1f).also { it.marginStart = act.dp(3); it.marginEnd = act.dp(3) })
        }
        firstMenu = menuViews.firstOrNull()
        col.addView(menuRow, LinearLayout.LayoutParams(MATCH, WRAP))

        // submenu: teks tengah, malap
        subBox.orientation = LinearLayout.VERTICAL
        subBox.gravity = Gravity.CENTER_HORIZONTAL
        subScroll.isVerticalScrollBarEnabled = false
        subScroll.addView(subBox, FrameLayout.LayoutParams(MATCH, WRAP))
        col.addView(subScroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))

        // tindakan kanan atas
        val upd = FocusRow(act)
        upd.addView(tv(act, "↻  Imbas semula", 20f, Col.DIM))
        upd.onActivate = { act.ensureScan(true) { refresh() } }
        root.addView(upd, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END).also {
            it.topMargin = act.dp(8)
            it.rightMargin = act.dp(20)
        })

        // pil status ala toast
        status.setPadding(act.dp(22), act.dp(8), act.dp(22), act.dp(8))
        status.background = rounded(Color.parseColor("#F20B0F16"), act.dp(10).toFloat(), Col.ACCENT, act.dp(2))
        status.visibility = View.GONE
        root.addView(status, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).also {
            it.topMargin = act.dp(14)
        })
    }

    private fun subRows(): List<FocusRow> = (0 until subBox.childCount).mapNotNull { subBox.getChildAt(it) as? FocusRow }

    private fun sub(label: String, run: () -> Unit) {
        val r = FocusRow(act)
        r.id = View.generateViewId()
        r.setPadding(act.dp(40), act.dp(7), act.dp(40), act.dp(7))
        val t = tv(act, label, 20f, Col.DIM)
        t.maxLines = 1
        t.ellipsize = TextUtils.TruncateAt.END
        t.gravity = Gravity.CENTER
        r.addView(t)
        r.setOnFocusChangeListener { _, has -> t.setTextColor(if (has) Col.TEXT else Col.DIM) }
        r.onActivate = run
        subBox.addView(r, LinearLayout.LayoutParams(WRAP, WRAP))
    }

    private fun showSub(i: Int) {
        curMenu = i
        subBox.removeAllViews()
        when (i) {
            0 -> {
                val rec = History.recent(15).filter { it.path.startsWith("http") || File(it.path).exists() }
                val paths = rec.map { it.path }
                if (rec.isEmpty()) sub("(belum ada sejarah)") {}
                rec.forEachIndexed { k, e -> sub(titleOf(e.path)) { act.playPaths(paths, k) } }
                if (rec.isNotEmpty()) sub("Semua sejarah →") { act.push(recentScreen(act)) }
            }
            1 -> {
                val fresh = Library.items.sortedByDescending { it.modified }.take(15)
                val paths = fresh.map { it.path }
                if (fresh.isEmpty()) sub(if (act.hasAccess()) "(belum ada video)" else "Beri akses fail") { if (!act.hasAccess()) act.requestAccess() }
                fresh.forEachIndexed { k, v -> sub(v.name.substringBeforeLast('.')) { act.playPaths(paths, k) } }
            }
            2 -> {
                sub("Semua folder →") { act.push(FolderScreen(act)) }
                val groups = Library.items.groupBy { File(it.path).parent ?: "/" }
                    .entries.sortedBy { File(it.key).name.lowercase() }
                for ((dir, vids) in groups.take(40)) {
                    val nm = File(dir).name.ifEmpty { dir }
                    sub("$nm  (${vids.size})") {
                        act.push(videoListScreen(act, nm, vids.sortedBy { it.name.lowercase() }))
                    }
                }
            }
            3 -> {
                sub("Pelayar fail") { act.push(FileBrowserScreen(act)) }
                sub("Buka URL / pautan strim") { act.promptUrl() }
            }
            4 -> {
                sub("Addon saya") { act.push(installedScreen(act)) }
                sub("Pasang dari repo") { act.push(reposScreen(act)) }
                sub("Tambah repo / pasang zip (URL)") {
                    act.promptText("URL zip repo / addon", "https://") { u -> act.installZip(u) }
                }
            }
            else -> {
                val cats = listOf("VR Mode", "Video & Sarikata", "Kawalan Gamepad", "Sistem")
                cats.forEachIndexed { k, n -> sub(n) { act.push(SettingsScreen(act, k)) } }
            }
        }
        val rows = subRows()
        val me = menuViews[i]
        for (r in rows) r.nextFocusUpId = me.id
        rows.firstOrNull()?.let { me.nextFocusDownId = it.id }
        subScroll.scrollTo(0, 0)
    }

    private fun banner(text: String, run: () -> Unit): FocusRow {
        val r = FocusRow(act)
        r.addView(tv(act, text, 16f, Col.TEXT, true))
        r.background = rounded(Color.parseColor("#33FFB300"), act.dp(12).toFloat())
        r.onActivate = run
        val lp = LinearLayout.LayoutParams(WRAP, WRAP)
        lp.topMargin = act.dp(6)
        r.layoutParams = lp
        return r
    }

    private fun refresh() {
        bannerBox.removeAllViews()
        if (!act.hasAccess()) {
            bannerBox.addView(banner("Akses fail diperlukan untuk imbas video — tekan untuk benarkan") { act.requestAccess() })
        }
        Updater.latest?.let { u ->
            bannerBox.addView(banner("Kemas kini ${u.tag} tersedia — tekan untuk pasang") { act.offerUpdate(u) })
        }
        if (curMenu in 0..5) {
            val had = subBox.hasFocus()
            val keep = subRows().indexOfFirst { it.hasFocus() }
            showSub(curMenu)
            if (had) subRows().getOrNull(keep.coerceAtLeast(0))?.requestFocus()
        }
    }

    override fun onShow() {
        if (curMenu < 0) showSub(0) else showSub(curMenu)
        refresh()
        if (hasAccessAndNotScanned()) {
            status.text = "Mengimbas perpustakaan…"
            status.visibility = View.VISIBLE
        }
        act.ensureScan {
            status.visibility = View.GONE
            refresh()
        }
        if (Prefs.autoUpdate && !act.updateChecked) {
            act.updateChecked = true
            act.checkUpdate(false) { refresh() }
        }
    }

    private fun hasAccessAndNotScanned() = act.hasAccess() && !Library.scanned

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
        val g = if (th == null) Gravity.CENTER_HORIZONTAL else Gravity.START
        t1.gravity = g
        t2.gravity = g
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
        col.setPadding(act.dp(110), act.dp(18), act.dp(110), act.dp(10))
        val tt = tv(act, title, 28f, Col.TEXT, true)
        tt.gravity = Gravity.CENTER_HORIZONTAL
        col.addView(tt, LinearLayout.LayoutParams(MATCH, WRAP))
        subTv.gravity = Gravity.CENTER_HORIZONTAL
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

class SettingsScreen(act: MainActivity, private val startCat: Int = 0) : Screen(act) {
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
        col.setPadding(act.dp(60), act.dp(18), act.dp(60), act.dp(10))
        val h1 = tv(act, "Elenaku", 30f, Col.TEXT, true)
        h1.gravity = Gravity.CENTER_HORIZONTAL
        col.addView(h1, LinearLayout.LayoutParams(MATCH, WRAP))

        val body = LinearLayout(act)
        body.orientation = LinearLayout.VERTICAL
        left.orientation = LinearLayout.HORIZONTAL
        left.setPadding(0, act.dp(10), 0, act.dp(8))
        cats.forEachIndexed { i, name ->
            val r = FocusRow(act)
            r.addView(tv(act, name, 21f, Col.TEXT, false))
            r.setOnFocusChangeListener { _, has -> if (has) showCat(i) }
            r.onActivate = { curList?.focusFirst() }
            catRows.add(r)
            left.addView(r, LinearLayout.LayoutParams(0, WRAP, 1f).also { it.marginStart = act.dp(3); it.marginEnd = act.dp(3) })
        }
        body.addView(left, LinearLayout.LayoutParams(MATCH, WRAP))
        val rb = LinearLayout.LayoutParams(MATCH, 0, 1f)
        rightBox.background = rounded(Color.parseColor("#0FFFFFFF"), act.dp(14).toFloat())
        rightBox.setPadding(act.dp(10), act.dp(8), act.dp(10), act.dp(8))
        body.addView(rightBox, rb)
        col.addView(body, LinearLayout.LayoutParams(MATCH, 0, 1f))
        col.addView(
            tv(act, "Kiri/Kanan: tukar nilai   A: pilih   B: kembali", 13f, Col.DIM),
            LinearLayout.LayoutParams(WRAP, WRAP)
        )
        root.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
        showCat(startCat)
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

    override fun focusTarget(): View? = catRows.getOrNull(startCat) ?: catRows.firstOrNull()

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
