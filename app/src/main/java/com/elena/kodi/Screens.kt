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

val SETTINGS_CATS = listOf("VR Mode", "Video & Subtitles", "Gamepad Controls", "System", "Menus")

class HomeScreen(act: MainActivity) : Screen(act) {
    private val root = FrameLayout(act)
    private val bannerBox = LinearLayout(act)
    private val menuRow = LinearLayout(act)
    private val subBox = LinearLayout(act)
    private val subScroll = ScrollView(act)
    private val status = tv(act, "", 20f, Col.TEXT)
    private val menuViews = ArrayList<FocusRow>()
    private var items: List<MItem> = emptyList()
    private var curMenu = -1

    override val view: View get() = root

    init {
        root.setBackgroundColor(Color.BLACK)
        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(act.dp(30), act.dp(10), act.dp(30), act.dp(8))

        val logo = ImageView(act)
        logo.setImageResource(R.drawable.elena_logo)
        roundClip(logo, act.dp(24))
        col.addView(logo, LinearLayout.LayoutParams(act.dp(84), act.dp(84)).also {
            it.gravity = Gravity.CENTER_HORIZONTAL
            it.topMargin = act.dp(14)
        })

        bannerBox.orientation = LinearLayout.VERTICAL
        bannerBox.gravity = Gravity.CENTER_HORIZONTAL
        col.addView(bannerBox, LinearLayout.LayoutParams(MATCH, WRAP))

        menuRow.orientation = LinearLayout.HORIZONTAL
        menuRow.gravity = Gravity.CENTER_HORIZONTAL
        menuRow.setPadding(0, act.dp(14), 0, act.dp(8))
        menuRow.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place() }
        col.addView(menuRow, LinearLayout.LayoutParams(MATCH, WRAP))

        subBox.orientation = LinearLayout.VERTICAL
        subBox.gravity = Gravity.CENTER_HORIZONTAL
        subScroll.isVerticalScrollBarEnabled = false
        subScroll.addView(subBox, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        col.addView(subScroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))

        status.setPadding(act.dp(22), act.dp(8), act.dp(22), act.dp(8))
        status.background = rounded(Color.parseColor("#F20B0F16"), act.dp(10).toFloat(), Col.ACCENT, act.dp(2))
        status.visibility = View.GONE
        root.addView(status, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).also {
            it.topMargin = act.dp(14)
        })
    }

    private fun buildMenu() {
        items = MenuCfg.load()
        menuRow.removeAllViews()
        menuViews.clear()
        items.forEachIndexed { i, m ->
            val r = FocusRow(act)
            r.id = View.generateViewId()
            r.setPadding(act.dp(14), act.dp(6), act.dp(14), act.dp(6))
            val t = tv(act, m.label, 22f, Col.TEXT, false)
            t.gravity = Gravity.CENTER
            t.maxLines = 1
            r.addView(t)
            r.setOnFocusChangeListener { _, has -> if (has) showSub(i) }
            r.onActivate = {
                if (m.type == "settings") {
                    act.push(SettingsScreen(act, 0))
                } else {
                    showSub(i)
                    subRows().firstOrNull()?.requestFocus()
                }
            }
            menuViews.add(r)
            menuRow.addView(r, LinearLayout.LayoutParams(WRAP, WRAP).also {
                it.marginStart = act.dp(8)
                it.marginEnd = act.dp(8)
            })
        }
        if (curMenu !in items.indices) curMenu = 0
    }

    private fun subRows(): List<FocusRow> = (0 until subBox.childCount).mapNotNull { subBox.getChildAt(it) as? FocusRow }

    private fun sub(label: String, run: () -> Unit) {
        val r = FocusRow(act)
        r.id = View.generateViewId()
        r.setPadding(act.dp(18), act.dp(5), act.dp(18), act.dp(5))
        val t = tv(act, label, 18f, Col.DIM)
        t.maxLines = 1
        t.maxWidth = act.dp(380)
        t.ellipsize = TextUtils.TruncateAt.END
        t.gravity = Gravity.CENTER
        r.addView(t)
        r.setOnFocusChangeListener { _, has -> t.setTextColor(if (has) Col.TEXT else Col.DIM) }
        r.onActivate = run
        subBox.addView(r, LinearLayout.LayoutParams(WRAP, WRAP))
    }

    private fun showSub(i: Int) {
        val m = items.getOrNull(i) ?: return
        curMenu = i
        subBox.removeAllViews()
        when (m.type) {
            "history" -> {
                val rec = History.recent(15).filter { it.path.startsWith("http") || File(it.path).exists() }
                val paths = rec.map { it.path }
                if (rec.isEmpty()) sub("(no history yet)") {}
                rec.forEachIndexed { k, e -> sub(titleOf(e.path)) { act.playPaths(paths, k) } }
                if (rec.isNotEmpty()) sub("All history →") { act.push(recentScreen(act)) }
            }
            "latest" -> {
                val fresh = Library.items.sortedByDescending { it.modified }.take(15)
                val paths = fresh.map { it.path }
                if (fresh.isEmpty()) {
                    sub(if (act.hasAccess()) "(no videos yet)" else "Grant file access") { if (!act.hasAccess()) act.requestAccess() }
                }
                fresh.forEachIndexed { k, v -> sub(v.name.substringBeforeLast('.')) { act.playPaths(paths, k) } }
            }
            "library" -> {
                sub("All folders →") { act.push(FolderScreen(act)) }
                val groups = Library.items.groupBy { File(it.path).parent ?: "/" }
                    .entries.sortedBy { File(it.key).name.lowercase() }
                for ((dir, vids) in groups.take(40)) {
                    val nm = File(dir).name.ifEmpty { dir }
                    sub("$nm  (${vids.size})") {
                        act.push(videoListScreen(act, nm, vids.sortedBy { it.name.lowercase() }))
                    }
                }
            }
            "browse" -> {
                sub("File browser") { act.push(FileBrowserScreen(act)) }
                sub("Open URL / stream link") { act.promptUrl() }
            }
            "addons" -> {
                sub("My addons") { act.push(installedScreen(act)) }
                sub("Install from repository") { act.push(reposScreen(act)) }
                sub("Add repo / install zip (URL)") {
                    act.promptText("Repo / addon zip URL", "https://") { u -> act.installZip(u) }
                }
            }
            "settings" -> {
                sub(if (Prefs.vr) "VR Mode ON" else "VR Mode OFF") {
                    Prefs.vr = !Prefs.vr
                    act.applyPrefs()
                    showSub(curMenu)
                    subRows().firstOrNull()?.requestFocus()
                }
                sub("VR Adjust (eyes, zoom, UI size)") { act.push(SettingsScreen(act, 0)) }
                SETTINGS_CATS.drop(1).forEachIndexed { k, n -> sub(n) { act.push(SettingsScreen(act, k + 1)) } }
            }
            else -> {
                if (m.entries.isEmpty()) sub("(empty — add entries in Elenaku → Menus)") {}
                for (e in m.entries) sub(e.label) { MenuCfg.openEntry(act, e) }
            }
        }
        val rows = subRows()
        val me = menuViews.getOrNull(i) ?: return
        for (r in rows) r.nextFocusUpId = me.id
        rows.firstOrNull()?.let { me.nextFocusDownId = it.id }
        subScroll.scrollTo(0, 0)
        subBox.post { place() }
    }

    /** Put the submenu directly under the selected menu item (like Kodi / Elena Manga). */
    private fun place() {
        val me = menuViews.getOrNull(curMenu) ?: return
        val w = menuRow.width.toFloat()
        if (w <= 0f || me.width <= 0) return
        val center = me.left + me.width / 2f
        var shift = center - w / 2f
        val room = (w - subBox.width) / 2f
        shift = if (room > 0f) shift.coerceIn(-room, room) else 0f
        subBox.translationX = shift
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
            bannerBox.addView(banner("File access needed to scan videos — tap to allow") { act.requestAccess() })
        }
        Updater.latest?.let { u ->
            bannerBox.addView(banner("Update ${u.tag} available — tap to install") { act.offerUpdate(u) })
        }
        val had = subBox.hasFocus()
        val keep = subRows().indexOfFirst { it.hasFocus() }
        showSub(curMenu.coerceAtLeast(0))
        if (had) subRows().getOrNull(keep.coerceAtLeast(0))?.requestFocus()
    }

    override fun onShow() {
        buildMenu()
        refresh()
        if (act.hasAccess() && !Library.scanned) {
            status.text = "Scanning library…"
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

    override fun focusTarget(): View? = menuViews.getOrNull(curMenu.coerceAtLeast(0))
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
    out.add(Entry("Rescan library", "Find new videos in storage") {
        act.ensureScan(true) { (act.current() as? ListScreen)?.reload() }
    })
    out.add(Entry("Open URL / stream link", "http(s)://… (mp4, mkv, m3u8, mpd)") { act.promptUrl() })
    if (!act.hasAccess()) {
        out.add(Entry("File access not granted", "Press to allow access") { act.requestAccess() })
        return out
    }
    if (!Library.scanned) {
        out.add(Entry("Scanning videos…", "Please wait a moment") {})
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

fun recentScreen(act: MainActivity): ListScreen = ListScreen(act, "Recent") {
    val rec = History.recent(60).filter { it.path.startsWith("http") || File(it.path).exists() }
    val paths = rec.map { it.path }
    rec.mapIndexed { i, e ->
        Entry(
            titleOf(e.path),
            if (e.path.startsWith("/")) File(e.path).parent ?: "" else "Stream",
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

class FileBrowserScreen(act: MainActivity) : ListScreen(act, "Files", { emptyList() }) {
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
                val label = if (r == Environment.getExternalStorageDirectory()) "Internal storage" else r.name
                out.add(Entry(label, r.absolutePath) { go(r) })
            }
            return out
        }
        out.add(Entry("..", "Up one level") { go(if (roots.contains(c)) null else c.parentFile) })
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
    private val cats = SETTINGS_CATS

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
            tv(act, "Left/Right: change value   A: select   B: back", 13f, Col.DIM),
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
        act.overlay.showMessage("Set: ${a.label}", "Press a button on the gamepad / keyboard…\n(Press Back to cancel)", null)
        act.captureKey = { code ->
            Keymap.set(a, code)
            act.overlay.dismiss()
            curList?.refreshAll()
        }
    }

    private fun items(i: Int): List<SettingItem> = when (i) {
        0 -> listOf(
            toggleItem("VR Mode (split screen left/right)", { Prefs.vr }, { Prefs.vr = it }),
            choiceItem("3D video format", Cfg.formats3d, { Prefs.vr3d }, { Prefs.vr3d = it }),
            choiceItem("VR aspect ratio", Cfg.ratios, { Prefs.vrRatio }, { Prefs.vrRatio = it }),
            numberItem("VR video zoom", 50, 150, 5, "%", { Prefs.vrZoom }, { Prefs.vrZoom = it }),
            numberItem("Eye distance (manual adjust)", -300, 300, 5, " px", { Prefs.vrSep }, { Prefs.vrSep = it }),
            numberItem("Vertical shift", -200, 200, 5, " px", { Prefs.vrV }, { Prefs.vrV = it }),
            numberItem("Menu/UI size in VR", 30, 100, 5, "%", { Prefs.vrUi }, { Prefs.vrUi = it }),
            choiceItem("Video aspect mode", Cfg.aspect, { Prefs.aspect }, { Prefs.aspect = it })
        )
        1 -> listOf(
            toggleItem("Auto-load external subtitles (.srt .vtt .ass)", { Prefs.subExt }, { Prefs.subExt = it }),
            toggleItem("Turn subtitles on automatically", { Prefs.subAuto }, { Prefs.subAuto = it }),
            choiceItem("Preferred subtitle language", Cfg.langNames, { Prefs.subLang }, { Prefs.subLang = it }),
            choiceItem("Preferred audio language", Cfg.langNames, { Prefs.audioLang }, { Prefs.audioLang = it }),
            numberItem("Subtitle size", 12, 60, 2, "", { Prefs.subSize }, { Prefs.subSize = it }),
            choiceItem("Subtitle color", Cfg.subColors, { Prefs.subColor }, { Prefs.subColor = it }),
            choiceItem("Subtitle background", Cfg.subBgs, { Prefs.subBg }, { Prefs.subBg = it }),
            toggleItem("Outline / shadow", { Prefs.subOutline }, { Prefs.subOutline = it }),
            numberItem("Subtitle position from bottom", 0, 40, 2, "%", { Prefs.subPos }, { Prefs.subPos = it }),
            choiceItem("Subtitle encoding (if not UTF-8)", Cfg.encLabels, { Prefs.subEnc }, { Prefs.subEnc = it }),
            toggleItem("Resume from last position", { Prefs.resume }, { Prefs.resume = it }),
            numberItem("Small seek", 5, 60, 5, " sec", { Prefs.seekSmall }, { Prefs.seekSmall = it }),
            numberItem("Big seek", 30, 300, 10, " sec", { Prefs.seekBig }, { Prefs.seekBig = it }),
            choiceItem("Default speed", Cfg.speedLabels, { Prefs.speed }, { Prefs.speed = it })
        )
        2 -> Act.values().map { a ->
            actionItem(a.label, { Keymap.nameOf(a) }) { beginCapture(a) }
        } + actionItem("Reset all to default") {
            Keymap.resetAll()
            curList?.refreshAll()
        }
        4 -> listOf(
            actionItem("Edit / add menus") { act.push(menuEditorScreen(act)) },
            actionItem("Reset menus to default") {
                MenuCfg.reset()
                act.overlay.showMessage("Menus", "Menus reset to default.")
            }
        )
        else -> listOf(
            actionItem(
                "Check for updates now",
                { Updater.latest?.let { "Available ${it.tag}" } ?: "v${BuildConfig.VERSION_NAME}" }
            ) { act.checkUpdate(true) { curList?.refreshAll() } },
            toggleItem("Check for updates on app start", { Prefs.autoUpdate }, { Prefs.autoUpdate = it }),
            actionItem("Rescan video library", { "${Library.items.size} video" }) {
                act.ensureScan(true) { curList?.refreshAll() }
            },
            actionItem("Clear watch history") {
                History.clear()
                curList?.refreshAll()
            },
            infoItem("Version", "ElenaKodi ${BuildConfig.VERSION_NAME}"),
            infoItem("Update source", "github.com/${Updater.REPO}")
        )
    }
}
