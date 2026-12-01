package com.elena.kodi

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Environment
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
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

fun roundClip(v: View, r: Int) {
    v.outlineProvider = object : android.view.ViewOutlineProvider() {
        override fun getOutline(view: View, o: android.graphics.Outline) {
            o.setRoundRect(0, 0, view.width, view.height, r.toFloat())
        }
    }
    v.clipToOutline = true
}

fun logoView(act: MainActivity, sizeDp: Int): ImageView {
    val iv = ImageView(act)
    iv.setImageResource(R.drawable.elena_logo)
    iv.layoutParams = LinearLayout.LayoutParams(act.dp(sizeDp), act.dp(sizeDp)).also { it.gravity = Gravity.CENTER_HORIZONTAL }
    return iv
}

// ------------------------------------------------------------------ ikon (garisan putih)

class IconView(c: Context, kind: String) : View(c) {
    var kind: String = kind
        set(v) {
            field = v
            invalidate()
        }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(cv: Canvas) {
        val s = minOf(width, height).toFloat()
        if (s <= 0f) return
        cv.save()
        cv.translate((width - s) / 2f, (height - s) / 2f)
        cv.scale(s, s)
        p.color = Color.WHITE
        p.style = Paint.Style.STROKE
        p.strokeWidth = 0.05f
        p.strokeJoin = Paint.Join.ROUND
        p.strokeCap = Paint.Cap.ROUND
        when (kind) {
            "media" -> {
                cv.drawRoundRect(RectF(0.16f, 0.26f, 0.84f, 0.74f), 0.04f, 0.04f, p)
                cv.drawLine(0.32f, 0.26f, 0.32f, 0.74f, p)
                cv.drawLine(0.68f, 0.26f, 0.68f, 0.74f, p)
                for (y in listOf(0.38f, 0.5f, 0.62f)) {
                    cv.drawLine(0.16f, y, 0.32f, y, p)
                    cv.drawLine(0.68f, y, 0.84f, y, p)
                }
            }
            "interface" -> {
                cv.drawRoundRect(RectF(0.14f, 0.22f, 0.86f, 0.62f), 0.03f, 0.03f, p)
                cv.drawLine(0.5f, 0.62f, 0.5f, 0.78f, p)
                cv.drawLine(0.3f, 0.78f, 0.7f, 0.78f, p)
            }
            "player" -> {
                cv.drawCircle(0.5f, 0.5f, 0.32f, p)
                val t = Path()
                t.moveTo(0.43f, 0.36f)
                t.lineTo(0.43f, 0.64f)
                t.lineTo(0.67f, 0.5f)
                t.close()
                p.style = Paint.Style.FILL
                cv.drawPath(t, p)
            }
            "system" -> {
                cv.drawCircle(0.5f, 0.5f, 0.14f, p)
                cv.drawCircle(0.5f, 0.5f, 0.26f, p)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val c = Math.cos(a).toFloat()
                    val sn = Math.sin(a).toFloat()
                    cv.drawLine(0.5f + c * 0.26f, 0.5f + sn * 0.26f, 0.5f + c * 0.35f, 0.5f + sn * 0.35f, p)
                }
            }
            "addons" -> {
                val h = Path()
                h.moveTo(0.5f, 0.15f)
                h.lineTo(0.84f, 0.33f)
                h.lineTo(0.84f, 0.68f)
                h.lineTo(0.5f, 0.86f)
                h.lineTo(0.16f, 0.68f)
                h.lineTo(0.16f, 0.33f)
                h.close()
                cv.drawPath(h, p)
                cv.drawLine(0.16f, 0.33f, 0.5f, 0.5f, p)
                cv.drawLine(0.84f, 0.33f, 0.5f, 0.5f, p)
                cv.drawLine(0.5f, 0.5f, 0.5f, 0.86f, p)
            }
            "files" -> {
                val f = Path()
                f.moveTo(0.14f, 0.3f)
                f.lineTo(0.4f, 0.3f)
                f.lineTo(0.48f, 0.38f)
                f.lineTo(0.86f, 0.38f)
                f.lineTo(0.86f, 0.72f)
                f.lineTo(0.14f, 0.72f)
                f.close()
                cv.drawPath(f, p)
            }
            "vr" -> {
                cv.drawRoundRect(RectF(0.1f, 0.34f, 0.9f, 0.66f), 0.1f, 0.1f, p)
                cv.drawCircle(0.34f, 0.5f, 0.08f, p)
                cv.drawCircle(0.66f, 0.5f, 0.08f, p)
            }
            "update" -> {
                cv.drawArc(RectF(0.2f, 0.2f, 0.8f, 0.8f), 30f, 290f, false, p)
                val t = Path()
                t.moveTo(0.82f, 0.2f)
                t.lineTo(0.82f, 0.42f)
                t.lineTo(0.6f, 0.34f)
                t.close()
                p.style = Paint.Style.FILL
                cv.drawPath(t, p)
            }
            else -> {
                cv.drawRoundRect(RectF(0.2f, 0.2f, 0.8f, 0.8f), 0.06f, 0.06f, p)
            }
        }
        cv.restore()
    }
}

// ------------------------------------------------------------------ Skrin utama

class HomeScreen(act: MainActivity) : Screen(act) {
    private val root = FrameLayout(act)
    private val bannerBox = LinearLayout(act)
    private val menuRow = LinearLayout(act)
    private val subBox = LinearLayout(act)
    private val subScroll = ScrollView(act)
    private val menuViews = ArrayList<FocusRow>()
    private val menuTexts = ArrayList<android.widget.TextView>()
    private val labels = listOf("Movies", "TV shows", "Add-ons", "Woriiku")
    private var cur = 0

    override val view: View get() = root

    init {
        root.setBackgroundColor(Color.BLACK)
        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(act.dp(20), act.dp(8), act.dp(20), act.dp(8))

        // separuh atas: logo di tengah; bar menu tepat di tengah skrin
        val top = FrameLayout(act)
        val logo = ImageView(act)
        logo.setImageResource(R.drawable.elena_logo)
        top.addView(logo, FrameLayout.LayoutParams(act.dp(110), act.dp(110), Gravity.CENTER))
        bannerBox.orientation = LinearLayout.VERTICAL
        bannerBox.gravity = Gravity.CENTER_HORIZONTAL
        top.addView(bannerBox, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        col.addView(top, LinearLayout.LayoutParams(MATCH, 0, 1f))

        val bar = LinearLayout(act)
        bar.orientation = LinearLayout.VERTICAL
        val l1 = View(act)
        l1.setBackgroundColor(Col.LINE)
        val l2 = View(act)
        l2.setBackgroundColor(Col.LINE)
        menuRow.orientation = LinearLayout.HORIZONTAL
        menuRow.gravity = Gravity.CENTER
        menuRow.setPadding(0, act.dp(6), 0, act.dp(6))
        menuRow.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place() }
        bar.addView(l1, LinearLayout.LayoutParams(MATCH, 1))
        bar.addView(menuRow, LinearLayout.LayoutParams(MATCH, WRAP))
        bar.addView(l2, LinearLayout.LayoutParams(MATCH, 1))
        col.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP).also {
            it.marginStart = act.dp(20)
            it.marginEnd = act.dp(20)
        })

        // separuh bawah: submenu bermula dari atas
        val bottom = FrameLayout(act)
        subBox.orientation = LinearLayout.VERTICAL
        subBox.gravity = Gravity.CENTER_HORIZONTAL
        subScroll.isVerticalScrollBarEnabled = false
        subScroll.addView(subBox, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        bottom.addView(subScroll, FrameLayout.LayoutParams(MATCH, MATCH))
        col.addView(bottom, LinearLayout.LayoutParams(MATCH, 0, 1f).also { it.topMargin = act.dp(8) })
        root.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private fun menuSp(): Float = when (Prefs.menuSize) {
        0 -> 18f
        2 -> 26f
        else -> 22f
    }

    private fun buildMenu() {
        menuRow.removeAllViews()
        menuViews.clear()
        menuTexts.clear()
        labels.forEachIndexed { i, label ->
            val r = FocusRow(act)
            r.id = View.generateViewId()
            r.setPadding(act.dp(6), act.dp(7), act.dp(6), act.dp(7))
            r.gravity = Gravity.CENTER
            val t = tv(act, label, menuSp(), Col.TEXT, false)
            t.maxLines = 1
            t.gravity = Gravity.CENTER
            r.addView(t)
            r.onFocus = { has -> if (has) showSub(i) }
            r.onActivate = {
                showSub(i)
                subRows().firstOrNull()?.requestFocus()
            }
            menuViews.add(r)
            menuTexts.add(t)
            menuRow.addView(r, LinearLayout.LayoutParams(0, WRAP, 1f).also {
                it.marginStart = act.dp(3)
                it.marginEnd = act.dp(3)
            })
        }
    }

    private fun subRows(): List<FocusRow> = (0 until subBox.childCount).mapNotNull { subBox.getChildAt(it) as? FocusRow }

    private fun sub(label: String, active: Boolean = false, run: () -> Unit) {
        val r = FocusRow(act)
        r.id = View.generateViewId()
        r.setPadding(act.dp(16), act.dp(5), act.dp(16), act.dp(5))
        val t = tv(act, (if (active) "• " else "") + label, menuSp() - 3f, if (active) Col.ACCENT else Col.DIM)
        t.maxLines = 1
        t.maxWidth = act.dp(380)
        t.minWidth = act.dp(190)
        t.gravity = Gravity.CENTER
        t.ellipsize = TextUtils.TruncateAt.END
        r.addView(t)
        r.onFocus = { has -> t.setTextColor(if (has || active) Col.ACCENT else Col.DIM) }
        r.onActivate = run
        subBox.addView(r, LinearLayout.LayoutParams(WRAP, WRAP))
    }

    private fun folderEntries(kind: String) {
        for (d in MediaDirs.get(kind)) {
            val nm = File(d).name.ifEmpty { d }
            sub(nm) { act.push(mediaFolderScreen(act, kind, nm, d)) }
        }
        sub("+ Add folder…") {
            if (!act.hasAccess()) {
                act.requestAccess()
            } else {
                val t = if (kind == "movies") "Add movies folder" else "Add TV shows folder"
                act.push(FolderPickerScreen(act, t) { path -> MediaDirs.add(kind, path) })
            }
        }
    }

    private fun setVr(on: Boolean) {
        Prefs.vr = on
        act.applyPrefs()
        showSub(cur)
        subRows().getOrNull(if (on) 0 else 1)?.requestFocus()
        if (on && !Prefs.vrSetupDone) {
            // first time VR is turned on: open the VR view setup
            Prefs.vrSetupDone = true
            act.push(vrPanel(act))
            act.overlay.showMessage(
                "VR view setup",
                "First time in VR mode. Adjust Eye distance, Vertical shift and UI size until the picture is comfortable for your eyes. You can return here any time: Woriiku → System Settings → VR settings."
            )
        }
    }

    private fun showSub(i: Int) {
        if (i !in labels.indices) return
        cur = i
        subBox.removeAllViews()
        for ((k, t) in menuTexts.withIndex()) t.setTextColor(if (k == i) Col.ACCENT else Col.TEXT)
        when (i) {
            0 -> folderEntries("movies")
            1 -> folderEntries("tv")
            2 -> {
                sub("My add-ons") { act.push(installedScreen(act)) }
                sub("Install from repository") { act.push(reposScreen(act)) }
                sub("Install from zip (URL)") {
                    act.promptText("Repo / add-on zip URL", "https://") { u -> act.installZip(u) }
                }
            }
            else -> {
                sub("VR Mode ON", Prefs.vr) { setVr(true) }
                sub("VR Mode OFF", !Prefs.vr) { setVr(false) }
                sub("Kodi Settings") { act.push(kodiSettingsScreen(act)) }
                sub("System Settings") { act.push(systemSettingsScreen(act)) }
            }
        }
        val rows = subRows()
        val me = menuViews.getOrNull(i) ?: return
        for (r in rows) r.nextFocusUpId = me.id
        rows.firstOrNull()?.let { me.nextFocusDownId = it.id }
        subScroll.scrollTo(0, 0)
        subBox.post { place() }
    }

    /** Submenu terletak tepat di bawah menu yang dipilih. */
    private fun place() {
        val me = menuViews.getOrNull(cur) ?: return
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
        r.addView(tv(act, text, 15f, Col.ACCENT, false))
        r.onActivate = run
        val lp = LinearLayout.LayoutParams(WRAP, WRAP)
        lp.topMargin = act.dp(4)
        r.layoutParams = lp
        return r
    }

    private fun refresh() {
        bannerBox.removeAllViews()
        if (!act.hasAccess()) {
            bannerBox.addView(banner("File access needed — tap to allow") { act.requestAccess() })
        }
        Updater.latest?.let { u ->
            bannerBox.addView(banner("Update ${u.tag} available — tap to install") { act.offerUpdate(u) })
        }
    }

    override fun onShow() {
        buildMenu()
        refresh()
        showSub(cur)
        if (Prefs.autoUpdate && !act.updateChecked) {
            act.updateChecked = true
            act.checkUpdate(false) { refresh() }
        }
    }

    override fun focusTarget(): View? = menuViews.getOrNull(cur)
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
        iv.setBackgroundColor(Color.parseColor("#22FFFFFF"))
        roundClip(iv, c.dp(4))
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
        col.addView(pb, LayoutParams(MATCH, c.dp(4)))
        addView(col, LayoutParams(0, WRAP, 1f))
        addView(right, LayoutParams(WRAP, WRAP))
    }

    override fun setSelected(selected: Boolean) {
        super.setSelected(selected)
        t1.setTextColor(if (selected) Col.ACCENT else Col.TEXT)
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
        if (th != null && Prefs.thumbs) {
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
        root.setBackgroundColor(Color.BLACK)
        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(act.dp(110), act.dp(10), act.dp(110), act.dp(10))
        col.addView(logoView(act, 56))
        val tt = tv(act, title, 26f, Col.ACCENT, false)
        tt.gravity = Gravity.CENTER_HORIZONTAL
        col.addView(tt, LinearLayout.LayoutParams(MATCH, WRAP))
        subTv.gravity = Gravity.CENTER_HORIZONTAL
        subTv.maxLines = 1
        subTv.ellipsize = TextUtils.TruncateAt.MIDDLE
        subTv.setPadding(0, 0, 0, act.dp(8))
        col.addView(subTv, LinearLayout.LayoutParams(MATCH, WRAP))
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
    ListScreen(act, title) {
        if (vids.isEmpty()) listOf(Entry("No videos found", "Check the folder in Settings → Media") {})
        else videoEntries(act, vids)
    }

/** Movies: flat list of all videos. TV shows: grouped by sub-folder (series). */
fun mediaFolderScreen(act: MainActivity, kind: String, name: String, path: String): ListScreen {
    if (kind != "tv") {
        return ListScreen(act, name) { videoEntries(act, MediaDirs.videos(path)) }
    }
    return ListScreen(act, name) {
        val vids = MediaDirs.videos(path)
        val base = path.trimEnd('/') + "/"
        val groups = vids.groupBy {
            val rel = it.path.removePrefix(base)
            if (rel.contains('/')) rel.substringBefore('/') else ""
        }
        val series = groups.keys.filter { it.isNotEmpty() }.sortedBy { it.lowercase() }
        if (series.isEmpty()) {
            videoEntries(act, vids)
        } else {
            val out = ArrayList<Entry>()
            for (s in series) {
                val eps = groups.getValue(s)
                out.add(Entry(s, "${eps.size} episodes") { act.push(videoListScreen(act, s, eps)) })
            }
            groups[""]?.let { loose ->
                out.add(Entry("Other videos", "${loose.size} videos") { act.push(videoListScreen(act, "Other videos", loose)) })
            }
            out
        }
    }
}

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

/** File manager. */
class FileBrowserScreen(act: MainActivity, private val zipPick: ((String) -> Unit)? = null) :
    ListScreen(act, if (zipPick != null) "Select add-on zip" else "File manager", { emptyList() }) {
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
        val zips = kids.filter { it.isFile && it.name.lowercase().endsWith(".zip") }.sortedBy { it.name.lowercase() }
        for (z in zips) {
            out.add(Entry(z.name, fmtSize(z.length())) {
                val pick = zipPick
                if (pick != null) pick(z.absolutePath)
                else act.overlay.showChoice("Install add-on zip?", listOf("Install ${z.name}", "Cancel"), 0) { i ->
                    if (i == 0) act.installZipFile(z.absolutePath)
                }
            })
        }
        if (zipPick != null) return out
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

/** Pilih folder untuk Movies / TV shows. */
class FolderPickerScreen(act: MainActivity, title: String, private val onPick: (String) -> Unit) :
    ListScreen(act, title, { emptyList() }) {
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
        out.add(Entry("✔  Use this folder", c.absolutePath) {
            onPick(c.absolutePath)
            act.pop()
        })
        out.add(Entry("..", "Up one level") { go(if (roots.contains(c)) null else c.parentFile) })
        val kids = c.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") } ?: emptyList()
        for (d in kids.sortedBy { it.name.lowercase() }) out.add(Entry(d.name) { go(d) })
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

// ------------------------------------------------------------------ Panel tetapan (gaya Kodi)

class NavRow(c: Context, title: String) : FocusRow(c) {
    init {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(c.dp(22), c.dp(9), c.dp(18), c.dp(9))
        val t = tv(c, title, 18f, Col.TEXT)
        val chev = tv(c, "›", 30f, Col.DIM, true)
        addView(t, LayoutParams(0, WRAP, 1f))
        addView(chev, LayoutParams(WRAP, WRAP))
        onFocus = { has ->
            t.setTextColor(if (has) Col.ACCENT else Col.TEXT)
            chev.setTextColor(if (has) Color.WHITE else Col.DIM)
        }
    }
}

class PRow(
    val title: String,
    val icon: String = "",
    val desc: String = "",
    val nav: (() -> Unit)? = null,
    val item: SettingItem? = null
)

class PanelScreen(
    act: MainActivity,
    private val heading: String,
    private val rows: List<PRow>,
    private val dIcon: String,
    private val dDesc: String
) : Screen(act) {
    private val root = FrameLayout(act)
    private val icon = IconView(act, dIcon)
    private val descTv = tv(act, dDesc, 15f, Col.DIM)
    private val rowViews = ArrayList<FocusRow>()
    private val settingRows = ArrayList<SettingRow>()

    override val view: View get() = root

    init {
        root.setBackgroundColor(Color.BLACK)
        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(act.dp(50), act.dp(10), act.dp(50), act.dp(10))
        col.addView(logoView(act, 56))
        val tt = tv(act, heading, 26f, Col.ACCENT, false)
        tt.gravity = Gravity.CENTER_HORIZONTAL
        col.addView(tt, LinearLayout.LayoutParams(MATCH, WRAP))

        val body = LinearLayout(act)
        body.orientation = LinearLayout.HORIZONTAL
        body.setPadding(0, act.dp(14), 0, 0)

        val left = LinearLayout(act)
        left.orientation = LinearLayout.VERTICAL
        left.gravity = Gravity.CENTER_HORIZONTAL
        val box = FrameLayout(act)
        box.setBackgroundColor(Color.parseColor("#0D0D0D"))
        box.addView(icon, FrameLayout.LayoutParams(MATCH, MATCH).also {
            it.setMargins(act.dp(34), act.dp(34), act.dp(34), act.dp(34))
        })
        left.addView(box, LinearLayout.LayoutParams(act.dp(130), act.dp(130)).also { it.topMargin = act.dp(14) })
        descTv.gravity = Gravity.CENTER_HORIZONTAL
        descTv.setPadding(act.dp(10), act.dp(14), act.dp(10), 0)
        left.addView(descTv, LinearLayout.LayoutParams(act.dp(300), WRAP))
        body.addView(left, LinearLayout.LayoutParams(0, MATCH, 1f))

        val list = LinearLayout(act)
        list.orientation = LinearLayout.VERTICAL
        for (r in rows) {
            val v: FocusRow
            if (r.item != null) {
                val sr = SettingRow(act, r.item)
                sr.onChanged = {
                    refreshAll()
                    act.applyPrefs()
                }
                settingRows.add(sr)
                v = sr
            } else {
                val nr = NavRow(act, r.title)
                nr.onActivate = r.nav
                v = nr
            }
            val prev = v.onFocus
            v.onFocus = { has ->
                prev?.invoke(has)
                if (has) {
                    icon.kind = r.icon.ifEmpty { dIcon }
                    descTv.text = r.desc.ifEmpty { dDesc }
                }
            }
            rowViews.add(v)
            list.addView(v, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        val sc = ScrollView(act)
        sc.isVerticalScrollBarEnabled = false
        sc.addView(list)
        body.addView(sc, LinearLayout.LayoutParams(0, MATCH, 1.3f).also { it.marginStart = act.dp(10) })
        col.addView(body, LinearLayout.LayoutParams(MATCH, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    fun refreshAll() {
        settingRows.forEach { it.refresh() }
    }

    override fun onShow() {
        refreshAll()
    }

    override fun focusTarget(): View? = rowViews.firstOrNull { it.isFocusable }
}

// ------------------------------------------------------------------ Kodi Settings

fun kodiSettingsScreen(act: MainActivity): PanelScreen {
    val rows = listOf(
        navRow("Media", "media", "Movies and TV shows folders, watch history.") { act.push(mediaPanel(act)) },
        navRow("Interface", "interface", "Menu text size and thumbnails.") { act.push(interfacePanel(act)) },
        navRow("Player", "player", "Subtitles, languages, seeking, speed and decoder.") { act.push(playerPanel(act)) },
        navRow("System", "system", "Gamepad controls and about.") { act.push(systemPanel(act)) },
        navRow("Add-ons", "addons", "Install from repository. Install from zip. My add-ons.") { act.push(addonsPanel(act)) },
        navRow("File manager", "files", "Browse files and open stream links.") { act.push(filesPanel(act)) }
    )
    return PanelScreen(act, "Settings", rows, "system", "")
}

fun navRow(title: String, icon: String, desc: String, nav: () -> Unit) = PRow(title, icon, desc, nav, null)

fun folderManagerScreen(act: MainActivity, kind: String, title: String): ListScreen =
    ListScreen(act, title) {
        val out = ArrayList<Entry>()
        for (d in MediaDirs.get(kind)) {
            out.add(Entry(File(d).name.ifEmpty { d }, d) {
                act.overlay.showChoice(File(d).name.ifEmpty { d }, listOf("Remove folder", "Cancel"), -1) { n ->
                    if (n == 0) {
                        MediaDirs.remove(kind, d)
                        (act.current() as? ListScreen)?.reload()
                    }
                }
            })
        }
        out.add(Entry("+ Add folder…", "") {
            if (!act.hasAccess()) act.requestAccess()
            else act.push(FolderPickerScreen(act, "Add folder") { p -> MediaDirs.add(kind, p) })
        })
        out
    }

fun mediaPanel(act: MainActivity): PanelScreen {
    val rows = listOf(
        navRow("Movies folders", "media", "Folders shown in the Movies menu.", { act.push(folderManagerScreen(act, "movies", "Movies folders")) }),
        navRow("TV shows folders", "media", "Folders shown in the TV shows menu.", { act.push(folderManagerScreen(act, "tv", "TV shows folders")) }),
        navRow("Recently played", "media", "Resume something you watched before.", { act.push(recentScreen(act)) }),
        PRow("Clear watch history", item = actionItem("Clear watch history") {
            History.clear()
            act.overlay.showMessage("History", "Watch history cleared.")
        })
    )
    return PanelScreen(act, "Media", rows, "media", "Movies and TV shows folders, watch history.")
}

fun interfacePanel(act: MainActivity): PanelScreen {
    val rows = listOf(
        PRow("Menu text size", item = choiceItem("Menu text size", listOf("Small", "Medium", "Large"), { Prefs.menuSize }, { Prefs.menuSize = it })),
        PRow("Thumbnails", item = toggleItem("Show thumbnails in lists", { Prefs.thumbs }, { Prefs.thumbs = it }))
    )
    return PanelScreen(act, "Interface", rows, "interface", "Menu text size and thumbnails.")
}

fun playerPanel(act: MainActivity): PanelScreen {
    val rows = listOf(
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
        toggleItem("Confirm opens OSD controls (keypad)", { Prefs.osdNav }, { Prefs.osdNav = it }),
        toggleItem("Resume from last position", { Prefs.resume }, { Prefs.resume = it }),
        numberItem("Small seek", 5, 60, 5, " sec", { Prefs.seekSmall }, { Prefs.seekSmall = it }),
        numberItem("Big seek", 30, 300, 10, " sec", { Prefs.seekBig }, { Prefs.seekBig = it }),
        choiceItem("Default speed", Cfg.speedLabels, { Prefs.speed }, { Prefs.speed = it }),
        choiceItem("FFmpeg audio decoder", Cfg.ffmpeg, { Prefs.ffmpeg }, { Prefs.ffmpeg = it })
    ).map { PRow(it.title, item = it) }
    return PanelScreen(act, "Player", rows, "player", "Subtitles, languages, seeking, speed and decoder.")
}

fun systemPanel(act: MainActivity): PanelScreen {
    val rows = listOf(
        navRow("Gamepad controls", "system", "Assign gamepad buttons and keys to player actions.", { act.push(controlsPanel(act)) }),
        PRow("Version", item = infoItem("Version", "ElenaKodi ${BuildConfig.VERSION_NAME}"))
    )
    return PanelScreen(act, "System", rows, "system", "Gamepad controls and about.")
}

fun controlsPanel(act: MainActivity): PanelScreen {
    var panel: PanelScreen? = null
    fun capture(a: Act) {
        act.overlay.showMessage("Set: ${a.label}", "Press a button on the gamepad / keyboard…\n(Press Back to cancel)", null)
        act.captureKey = { code ->
            Keymap.set(a, code)
            act.overlay.dismiss()
            panel?.refreshAll()
        }
    }
    val items = Act.values().map { a -> actionItem(a.label, { Keymap.nameOf(a) }) { capture(a) } } +
        actionItem("Reset all to default") {
            Keymap.resetAll()
            panel?.refreshAll()
        }
    val p = PanelScreen(act, "Gamepad controls", items.map { PRow(it.title, item = it) }, "system", "Press A on a row, then press the new button.")
    panel = p
    return p
}

fun addonsPanel(act: MainActivity): PanelScreen {
    val rows = listOf(
        navRow("My add-ons", "addons", "Open, configure or remove installed add-ons.", { act.push(installedScreen(act)) }),
        navRow("Install from repository", "addons", "Choose a repository, then an add-on.", { act.push(reposScreen(act)) }),
        navRow("Install from zip file (storage)", "addons", "Pick a Kodi repository or add-on .zip saved on this device.", {
            if (!act.hasAccess()) act.requestAccess()
            else act.push(FileBrowserScreen(act) { path -> act.installZipFile(path) })
        }),
        navRow("Install from zip (URL)", "addons", "URL of a Kodi repository or add-on .zip.", {
            act.promptText("Repo / add-on zip URL", "https://") { u -> act.installZip(u) }
        })
    )
    return PanelScreen(act, "Add-ons", rows, "addons", "Install from repository. Install from zip. My add-ons.")
}

fun filesPanel(act: MainActivity): PanelScreen {
    val rows = listOf(
        navRow("Browse files", "files", "Browse storage and play any video.", { act.push(FileBrowserScreen(act)) }),
        navRow("Open URL / stream link", "files", "http(s) link: mp4, mkv, m3u8, mpd.", { act.promptUrl() })
    )
    return PanelScreen(act, "File manager", rows, "files", "Browse files and open stream links.")
}

// ------------------------------------------------------------------ System Settings (Woriiku)

fun systemSettingsScreen(act: MainActivity): PanelScreen {
    val rows = listOf(
        navRow("VR settings", "vr", "Eye distance, shifts, per-eye calibration, UI size, zoom, 3D format and aspect.", { act.push(vrPanel(act)) }),
        navRow("View settings", "interface", "Shift and zoom the picture without VR. Does not affect VR settings.", { act.push(viewPanel(act)) }),
        navRow("Keypad mapping", "system", "Map D-pad, Confirm, Back and Menu for the app menus. Does not affect video controls.", { act.push(sysControlsPanel(act)) }),
        navRow("System update", "update", "Check for a new version and install it.", { act.push(updatePanel(act)) })
    )
    return PanelScreen(act, "System Settings", rows, "system", "")
}

fun sysControlsPanel(act: MainActivity): PanelScreen {
    var panel: PanelScreen? = null
    fun capture(a: SysAct) {
        act.overlay.showMessage("Set: ${a.label}", "Press a button on the gamepad / keyboard…\n(Press Back to cancel)", null)
        act.captureKey = { code ->
            SysKeymap.set(a, code)
            act.overlay.dismiss()
            panel?.refreshAll()
        }
    }
    val items = SysAct.values().map { a -> actionItem(a.label, { SysKeymap.nameOf(a) }) { capture(a) } } +
        actionItem("Reset all to default") {
            SysKeymap.resetAll()
            panel?.refreshAll()
        }
    val p = PanelScreen(act, "Keypad mapping", items.map { PRow(it.title, item = it) }, "system", "Only for the app menus. Video playback keys are set in Kodi Settings → Player. Menu goes back to the Home screen.")
    panel = p
    return p
}

fun vrPanel(act: MainActivity): PanelScreen {
    var panel: PanelScreen? = null
    val items = listOf(
        toggleItem("VR Mode", { Prefs.vr }, { Prefs.vr = it }),
        numberItem("Eye distance", -300, 300, 5, " px", { Prefs.vrSep }, { Prefs.vrSep = it }),
        numberItem("Vertical shift", -200, 200, 5, " px", { Prefs.vrV }, { Prefs.vrV = it }),
        numberItem("Horizontal shift", -300, 300, 5, " px", { Prefs.vrH }, { Prefs.vrH = it }),
        numberItem("UI size", 30, 100, 5, "%", { Prefs.vrUi }, { Prefs.vrUi = it }),
        numberItem("Video zoom", 50, 150, 5, "%", { Prefs.vrZoom }, { Prefs.vrZoom = it }),
        numberItem("System zoom (both eyes)", 50, 150, 5, "%", { Prefs.vrSys }, { Prefs.vrSys = it }),
        numberItem("System view resize: horizontal", 30, 100, 5, "%", { Prefs.vrBoxW }, { Prefs.vrBoxW = it }),
        numberItem("System view resize: vertical", 30, 100, 5, "%", { Prefs.vrBoxH }, { Prefs.vrBoxH = it }),
        numberItem("Left eye: horizontal", -150, 150, 1, " px", { Prefs.vrLx }, { Prefs.vrLx = it }),
        numberItem("Left eye: vertical", -150, 150, 1, " px", { Prefs.vrLy }, { Prefs.vrLy = it }),
        numberItem("Right eye: horizontal", -150, 150, 1, " px", { Prefs.vrRx }, { Prefs.vrRx = it }),
        numberItem("Right eye: vertical", -150, 150, 1, " px", { Prefs.vrRy }, { Prefs.vrRy = it }),
        actionItem("Reset eye calibration") {
            Prefs.vrLx = 0; Prefs.vrLy = 0; Prefs.vrRx = 0; Prefs.vrRy = 0
            act.applyPrefs()
            panel?.refreshAll()
        },
        choiceItem("3D video format", Cfg.formats3d, { Prefs.vr3d }, { Prefs.vr3d = it }),
        choiceItem("VR aspect ratio", Cfg.ratios, { Prefs.vrRatio }, { Prefs.vrRatio = it }),
        choiceItem("Video aspect mode", Cfg.aspect, { Prefs.aspect }, { Prefs.aspect = it })
    )
    val p = PanelScreen(act, "VR settings", items.map { PRow(it.title, item = it) }, "vr", "Left/Right changes a value. Eye distance, shifts and zoom move both eyes. System view resize (horizontal / vertical) shrinks or enlarges the whole view of each side, menu and video together, to avoid blind spots. Left/Right eye rows calibrate each side separately.")
    panel = p
    return p
}

fun viewPanel(act: MainActivity): PanelScreen {
    var panel: PanelScreen? = null
    val items = listOf(
        numberItem("Vertical shift", -400, 400, 5, " px", { Prefs.viewV }, { Prefs.viewV = it }),
        numberItem("Horizontal shift", -400, 400, 5, " px", { Prefs.viewH }, { Prefs.viewH = it }),
        numberItem("Zoom", 50, 150, 5, "%", { Prefs.viewZoom }, { Prefs.viewZoom = it }),
        actionItem("Reset view") {
            Prefs.viewV = 0; Prefs.viewH = 0; Prefs.viewZoom = 100
            act.applyPrefs()
            panel?.refreshAll()
        }
    )
    val p = PanelScreen(act, "View settings", items.map { PRow(it.title, item = it) }, "interface", "Used only when VR Mode is OFF. These never change your VR settings.")
    panel = p
    return p
}

fun updatePanel(act: MainActivity): PanelScreen {
    var panel: PanelScreen? = null
    val items = listOf(
        actionItem("Check for updates now", { Updater.latest?.let { "Available ${it.tag}" } ?: "v${BuildConfig.VERSION_NAME}" }) {
            act.checkUpdate(true) { panel?.refreshAll() }
        },
        toggleItem("Check for updates on app start", { Prefs.autoUpdate }, { Prefs.autoUpdate = it }),
        infoItem("Version", "ElenaKodi ${BuildConfig.VERSION_NAME}"),
        infoItem("Update source", "github.com/${Updater.REPO}")
    )
    val p = PanelScreen(act, "System update", items.map { PRow(it.title, item = it) }, "update", "Updates install over the current app and keep your settings.")
    panel = p
    return p
}
