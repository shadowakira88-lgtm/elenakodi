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
import android.view.TextureView
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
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

    /** Menu key / long-press: small options menu (like a right-click). */
    open fun onContext() {
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        if (act.depth() > 1) {
            labels.add("Go to Home")
            acts.add { act.goHome() }
            labels.add("Back")
            acts.add { act.onBackPressedCompat() }
        }
        labels.add(vpnLabel())
        acts.add { act.vpnQuick() }
        act.overlay.showChoice("Options", labels, -1) { i -> acts[i]() }
    }
}

class Entry(
    val title: String,
    val sub: String = "",
    val right: String = "",
    val thumb: String? = null,
    val progress: Float = 0f,
    val poster: String? = null,
    val fanart: String? = null,
    val plot: String = "",
    val videoPath: String? = null,
    val ref: MetaRef? = null,
    val menu: (() -> List<Pair<String, () -> Unit>>)? = null,
    val save: SItem? = null,
    /** Identifies the folder / video for its own poster and wallpaper (see ImgPins). */
    val pinKey: String? = null,
    /** Tall poster picture beside the name instead of the wide one. */
    val portrait: Boolean = false,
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
    private val labels = listOf("Video", "TV Channel", "Download", "Add-ons", "Shadow")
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
        logo.setImageResource(R.drawable.elena_logo_dragon)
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
        subScroll.addView(subBox, FrameLayout.LayoutParams(MATCH, WRAP))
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

    private fun sub(label: CharSequence, active: Boolean = false, run: () -> Unit): TextView {
        val r = FocusRow(act)
        r.id = View.generateViewId()
        r.setPadding(act.dp(16), act.dp(5), act.dp(16), act.dp(5))
        val t = tv(act, "", menuSp() - 3f, if (active) Col.ACCENT else Col.DIM)
        t.text = if (active) android.text.TextUtils.concat("• ", label) else label
        t.maxLines = 1
        t.maxWidth = act.dp(380)
        t.minWidth = act.dp(190)
        t.gravity = Gravity.CENTER
        t.setSingleLine(true)
        t.ellipsize = TextUtils.TruncateAt.MARQUEE
        t.marqueeRepeatLimit = -1
        t.isSelected = true
        r.addView(t)
        r.onFocus = { has -> t.setTextColor(if (has || active) Col.ACCENT else Col.DIM) }
        r.onActivate = run
        subBox.addView(r, LinearLayout.LayoutParams(WRAP, WRAP).also { it.gravity = Gravity.CENTER_HORIZONTAL })
        return t
    }

    override fun onContext() {
        val labels = listOf(if (Prefs.vr) "Turn VR Mode OFF" else "Turn VR Mode ON", vpnLabel(), "Check for updates")
        act.overlay.showChoice("Options", labels, -1) { i ->
            when (i) {
                0 -> setVr(!Prefs.vr)
                1 -> act.vpnQuick()
                else -> act.checkUpdate(true)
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
                "First time in VR mode. Adjust Eye distance, Vertical shift and UI size until the picture is comfortable for your eyes. You can return here any time: Shadow → System Settings → VR settings."
            )
        }
    }

    private fun showSub(i: Int) {
        if (i !in labels.indices) return
        cur = i
        subBox.removeAllViews()
        for ((k, t) in menuTexts.withIndex()) t.setTextColor(if (k == i) Col.ACCENT else Col.TEXT)
        when (i) {
            0 -> {
                sub("Movies") { act.push(folderMenuScreen(act, "movies", "Movies")) }
                sub("TV series") { act.push(folderMenuScreen(act, "tv", "TV series")) }
                sub("Videos") { act.push(folderMenuScreen(act, "videos", "Videos")) }
            }
            1 -> {
                sub("Channel") { act.push(TvChannelsScreen(act)) }
                sub("TV guide") { act.push(TvGuideScreen(act)) }
                sub("Playlists & guide") { act.push(tvSourcesScreen(act)) }
            }
            2 -> {
                sub("Link") { act.push(savedScreen(act, "link", emptyList())) }
                sub("Downloads") { act.push(downloadsScreen(act)) }
            }
            3 -> {
                sub("Stremio") { act.push(stremioHome(act)) }
                sub("Favourites") { act.push(savedScreen(act, "fav", emptyList())) }
                sub("My add-ons") { act.push(installedScreen(act)) }
                sub("History") { act.push(historyScreen(act)) }
                sub("Install from repository") { act.push(reposScreen(act)) }
                sub("Install from zip (URL)") {
                    act.promptText("Repo / add-on zip URL", "https://") { u -> act.installZip(u) }
                }
                sub("Addon error log") { act.addonLogMenu() }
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
        val widest = subRows().maxOfOrNull { it.width } ?: 0
        val room = (w - widest) / 2f
        shift = if (room > 0f) shift.coerceIn(-room, room) else 0f
        // move the rows, not the box: the scroll view must keep the whole width so touch-scrolling works
        for (r in subRows()) r.translationX = shift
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
    private val ivLp = LayoutParams(c.dp(118), c.dp(66))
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
        ivLp.rightMargin = c.dp(12)
        addView(iv, ivLp)
        val col = LinearLayout(c)
        col.orientation = VERTICAL
        // long names scroll so they can be read in full
        t1.setSingleLine(true)
        t1.ellipsize = TextUtils.TruncateAt.MARQUEE
        t1.marqueeRepeatLimit = -1
        t1.isSelected = true
        t1.setHorizontallyScrolling(true)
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
        t1.isSelected = true
    }

    fun bind(e: Entry) {
        // setting the same text again restarts the scrolling, so long names never reached their end
        if (t1.text?.toString() != e.title) t1.text = e.title
        if (t2.text?.toString() != e.sub) t2.text = e.sub
        t2.visibility = if (e.sub.isEmpty()) View.GONE else View.VISIBLE
        right.text = e.right
        if (e.progress > 0f) {
            pb.visibility = View.VISIBLE
            pb.progress = (e.progress * 1000).toInt()
        } else {
            pb.visibility = View.GONE
        }
        val wantW = context.dp(if (e.portrait) 50 else 118)
        val wantH = context.dp(if (e.portrait) 75 else 66)
        if (ivLp.width != wantW || ivLp.height != wantH) {
            ivLp.width = wantW
            ivLp.height = wantH
            iv.layoutParams = ivLp
        }
        val th = e.pinKey?.let { k -> ImgPins.get(context, k).first } ?: e.thumb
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
    private var detailOn = false

    private val fanartIv = ImageView(act)
    private val scrim = View(act)
    private val col = LinearLayout(act)
    private val left = LinearLayout(act)
    private val posterIv = ImageView(act)
    private val previewBox = FrameLayout(act)
    private val previewTex = TextureView(act)
    private val topRow = LinearLayout(act)
    private val filterBox = LinearLayout(act)
    private val dTitle = tv(act, "", 18f, Col.ACCENT, true)
    private val dInfo = tv(act, "", 13f, Col.DIM)
    private val dPlot = tv(act, "", 13f, Col.TEXT)
    private var previewer: PreviewPlayer? = null
    private var pendingPreview: Runnable? = null
    private var selGen = 0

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
        fanartIv.scaleType = ImageView.ScaleType.CENTER_CROP
        fanartIv.visibility = View.GONE
        root.addView(fanartIv, FrameLayout.LayoutParams(MATCH, MATCH))
        scrim.setBackgroundColor(Color.parseColor("#B3000000"))
        scrim.visibility = View.GONE
        root.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))

        col.orientation = LinearLayout.VERTICAL
        col.setPadding(act.dp(110), act.dp(10), act.dp(110), act.dp(10))
        val tt = tv(act, title, 26f, Col.ACCENT, false)
        tt.gravity = Gravity.CENTER_HORIZONTAL
        col.addView(tt, LinearLayout.LayoutParams(MATCH, WRAP))
        subTv.gravity = Gravity.CENTER_HORIZONTAL
        subTv.maxLines = 1
        subTv.ellipsize = TextUtils.TruncateAt.MIDDLE
        subTv.setPadding(0, 0, 0, act.dp(8))
        col.addView(subTv, LinearLayout.LayoutParams(MATCH, WRAP))

        val body = LinearLayout(act)
        body.orientation = LinearLayout.HORIZONTAL
        left.orientation = LinearLayout.VERTICAL
        left.visibility = View.GONE
        left.setPadding(0, 0, act.dp(14), 0)
        filterBox.orientation = LinearLayout.VERTICAL
        filterBox.visibility = View.GONE
        left.addView(filterBox, LinearLayout.LayoutParams(MATCH, WRAP))
        val top = topRow
        top.orientation = LinearLayout.HORIZONTAL
        posterIv.scaleType = ImageView.ScaleType.CENTER_CROP
        posterIv.setBackgroundColor(Color.parseColor("#22FFFFFF"))
        roundClip(posterIv, act.dp(4))
        top.addView(posterIv, LinearLayout.LayoutParams(act.dp(104), act.dp(156)))
        previewBox.setBackgroundColor(Color.BLACK)
        previewBox.visibility = View.GONE
        roundClip(previewBox, act.dp(4))
        previewBox.addView(previewTex, FrameLayout.LayoutParams(MATCH, MATCH))
        top.addView(previewBox, LinearLayout.LayoutParams(act.dp(168), act.dp(95)).also { it.leftMargin = act.dp(10) })
        left.addView(top, LinearLayout.LayoutParams(WRAP, WRAP))
        dTitle.maxLines = 2
        dTitle.ellipsize = TextUtils.TruncateAt.END
        left.addView(dTitle, LinearLayout.LayoutParams(MATCH, WRAP).also { it.topMargin = act.dp(8) })
        dInfo.maxLines = 2
        dInfo.ellipsize = TextUtils.TruncateAt.END
        left.addView(dInfo, LinearLayout.LayoutParams(MATCH, WRAP))
        dPlot.maxLines = 5
        dPlot.ellipsize = TextUtils.TruncateAt.END
        left.addView(dPlot, LinearLayout.LayoutParams(MATCH, WRAP).also { it.topMargin = act.dp(4) })
        body.addView(left, LinearLayout.LayoutParams(0, MATCH, 0.42f))

        list.adapter = adapter
        list.setOnTouchListener { v, ev ->
            if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                val pp = list.pointToPosition(ev.x.toInt(), ev.y.toInt())
                if (pp >= 0) lastPos = pp
            }
            false
        }
        list.setOnItemClickListener { _, _, pos, _ ->
            lastPos = pos
            entries.getOrNull(pos)?.let { it.onClick() }
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            lastPos = pos
            list.setSelection(pos)
            onContext()
            true
        }
        list.onPicked = { pos ->
            lastPos = pos
            updateDetail(pos)
        }
        list.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                lastPos = pos
                updateDetail(pos)
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        body.addView(list, LinearLayout.LayoutParams(0, MATCH, 1f))
        col.addView(body, LinearLayout.LayoutParams(MATCH, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    /** Plain list pushed to the left edge (no poster panel): used by the Movies / TV series / Videos folder lists. */
    fun compactLeft(): ListScreen {
        col.setPadding(act.dp(24), act.dp(10), act.dp(60), act.dp(10))
        detailOn = true // keeps the wallpaper of the highlighted folder as the background; the left panel stays hidden
        return this
    }

    /** Fan-art background + poster/details panel + mini video preview (like a Kodi media view). */
    fun enableDetail(): ListScreen {
        detailOn = true
        left.visibility = View.VISIBLE
        (list.layoutParams as LinearLayout.LayoutParams).weight = 0.58f
        list.requestLayout()
        col.setPadding(act.dp(40), act.dp(8), act.dp(40), act.dp(8))
        return this
    }

    /** Left-side filter rows (e.g. resolution). The picked row keeps focus after the list is rebuilt. */
    fun setFilters(labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
        filterBox.removeAllViews()
        filterBox.visibility = View.VISIBLE
        for ((i, l) in labels.withIndex()) {
            val r = FocusRow(act)
            r.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            r.addView(tv(act, l, 16f, if (i == selected) Col.ACCENT else Col.TEXT, i == selected))
            r.onActivate = { onPick(i) }
            filterBox.addView(r, LinearLayout.LayoutParams(MATCH, WRAP))
        }
    }

    fun focusFilter(i: Int) {
        filterBox.getChildAt(i)?.post { filterBox.getChildAt(i)?.requestFocus() }
    }

    fun hidePoster() {
        topRow.visibility = View.GONE
    }

    fun reload() {
        val keep = list.selectedItemPosition
        // keep the row at the same place on the screen (setSelection would jump it to the top)
        val off = list.getChildAt(keep - list.firstVisiblePosition)?.top
        entries = provider()
        adapter.notifyDataSetChanged()
        if (keep in entries.indices) {
            if (off != null) list.setSelectionFromTop(keep, off) else list.setSelection(keep)
        }
        if (detailOn) list.post { refreshDetail() }
    }

    fun refreshDetail() {
        updateDetail(list.selectedItemPosition.coerceAtLeast(0))
    }

    private fun showPoster(key: String?, g: Int) {
        if (key == null) {
            posterIv.setImageDrawable(null)
            return
        }
        val c = Thumbs.peek(key)
        if (c != null) {
            posterIv.setImageBitmap(c)
        } else {
            posterIv.setImageDrawable(null)
            Thumbs.load(key, { g == selGen }) { b -> if (b != null && g == selGen) posterIv.setImageBitmap(b) }
        }
    }

    private fun showFanart(key: String?, g: Int) {
        if (key == null || !key.startsWith("img:")) {
            fanartIv.visibility = View.GONE
            scrim.visibility = View.GONE
            return
        }
        val c = Thumbs.peek(key, 1100)
        if (c != null) {
            fanartIv.setImageBitmap(c)
            fanartIv.visibility = View.VISIBLE
            scrim.visibility = View.VISIBLE
        } else {
            Thumbs.load(key, { g == selGen }, 1100) { b ->
                if (b != null && g == selGen) {
                    fanartIv.setImageBitmap(b)
                    fanartIv.visibility = View.VISIBLE
                    scrim.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun stopPreview() {
        pendingPreview?.let { act.ui.removeCallbacks(it) }
        pendingPreview = null
        previewer?.stop()
        previewBox.visibility = View.GONE
    }

    private fun updateDetail(pos: Int) {
        if (!detailOn) return
        val e = entries.getOrNull(pos) ?: return
        val g = ++selGen
        stopPreview()
        dTitle.text = e.title
        dInfo.text = e.sub
        dPlot.text = e.plot
        val pin = e.pinKey?.let { ImgPins.get(act, it) }
        showPoster(pin?.first ?: e.poster ?: e.thumb, g)
        showFanart(pin?.second ?: e.fanart, g)
        val ref = e.ref
        if (ref != null && Prefs.metaOn) {
            Meta.lookupAsync(act, ref) { m ->
                if (m != null && g == selGen) {
                    dTitle.text = if (m.year.isNotEmpty()) "${m.title} (${m.year})" else m.title
                    val l = m.line()
                    if (l.isNotEmpty()) dInfo.text = l
                    if (m.plot.isNotEmpty()) dPlot.text = m.plot
                    if (m.poster != null && pin?.first == null) showPoster(m.poster, g)
                    if (m.fanart != null && pin?.second == null) showFanart(m.fanart, g)
                }
            }
        }
        val vp = e.videoPath
        if (vp != null && Prefs.preview && vp.startsWith("/")) {
            val r = Runnable {
                if (g == selGen) {
                    previewBox.visibility = View.VISIBLE
                    val pp = previewer ?: PreviewPlayer(act, previewTex).also { previewer = it }
                    pp.start(vp, Prefs.previewSegs, Prefs.previewSecs)
                }
            }
            pendingPreview = r
            act.ui.postDelayed(r, 800)
        }
    }

    private var lastPos = -1

    /** The folder this screen shows; Options offers "Add this folder to…" for it. */
    var saveHere: SItem? = null

    override fun onContext() {
        val sel = list.selectedItemPosition
        val e = entries.getOrNull(if (sel >= 0) sel else lastPos)
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        if (e != null) {
            val m = e.menu?.invoke()
            if (m != null) {
                for ((l, a) in m) {
                    labels.add(l)
                    acts.add(a)
                }
            } else {
                labels.add("Open")
                acts.add(e.onClick)
            }
        }
        val sv = e?.save
        if (sv != null) {
            labels.add(if (sv.kind in setOf("pluginfolder", "dir", "stremiocat", "peerdir")) "Add folder to…" else "Add to…")
            acts.add { act.saveTo(sv) }
        }
        if (sv != null && sv.kind in setOf("stremio", "pluginfolder", "plugin", "url")) {
            labels.add("Save to link")
            acts.add {
                Saved.addItem("link", emptyList(), sv)
                act.overlay.showMessage("Saved to link", "\"${sv.title}\" is in Download → Link.\nOpen it there to pick a stream and download.")
            }
        }
        val here = saveHere
        if (here != null) {
            labels.add("Add this folder to…")
            acts.add { act.saveTo(here) }
        }
        labels.add("Refresh list")
        acts.add { reload() }
        labels.add(vpnLabel())
        acts.add { act.vpnQuick() }
        if (act.depth() > 1) {
            labels.add("Go to Home")
            acts.add { act.goHome() }
        }
        act.overlay.showChoice(e?.title ?: "Options", labels, -1) { i -> acts[i]() }
    }

    var onShown: (() -> Unit)? = null

    override fun onShow() {
        reload()
        onShown?.invoke()
        if (!focusedOnce) {
            focusedOnce = true
            list.setSelection(0)
        }
    }

    override fun onHide() {
        stopPreview()
        previewer?.release()
        previewer = null
    }

    override fun focusTarget(): View? = list
}

fun videoEntries(act: MainActivity, vids: List<VideoItem>, meta: Boolean = true): List<Entry> {
    val paths = vids.map { it.path }
    val perDir = vids.groupingBy { File(it.path).parent ?: "" }.eachCount()
    return vids.mapIndexed { i, v ->
        val h = History.get(v.path)
        val prog = if (h != null && h.dur > 0) h.pos.toFloat() / h.dur else 0f
        val date = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(v.modified))
        val name = v.name.substringBeforeLast('.')
        val parent = File(v.path).parent
        val ref = if (meta) MetaRef(name, false, parent, perDir[parent ?: ""] == 1, v.path) else null
        Entry(
            title = name,
            sub = fmtSize(v.size) + " · " + date,
            right = if (h != null && h.pos > 5000) fmtTime(h.pos) else "",
            thumb = v.path,
            progress = prog,
            videoPath = v.path,
            ref = ref,
            save = SItem(name, "file", v.path, "", v.path),
            pinKey = v.path,
            menu = {
                val l = ArrayList<Pair<String, () -> Unit>>()
                l.add(Pair("Play") { act.playPaths(paths, i) })
                l.add(Pair("Play with VLC (built-in)") { EngineOnce.set(); act.playPaths(paths, i) })
                l.add(Pair("Information") {
                    val cur = History.get(v.path)
                    act.overlay.showMessage(
                        name,
                        "File: ${v.path}\nSize: ${fmtSize(v.size)}\nModified: $date" +
                            (if (cur != null && cur.dur > 0) "\nResume: ${fmtTime(cur.pos)} / ${fmtTime(cur.dur)}" else "")
                    )
                })
                l.add(Pair("Add to…") { act.saveTo(SItem(name, "file", v.path, "", v.path)) })
                l.add(Pair("Open with another installed app") { openExternal(act, v.path, name) })
                l.addAll(pinMenu(act, v.path, Meta.clean(name).first, false) { (act.current() as? ListScreen)?.reload() })
                if (ref != null) {
                    if (parent != null) l.add(Pair("Set content (information provider)") {
                        act.push(SetContentScreen(act, parent, File(parent).name))
                    })
                }
                if (h != null) {
                    l.add(Pair("Clear resume point") {
                        History.remove(v.path)
                        (act.current() as? ListScreen)?.reload()
                    })
                }
                l
            }
        ) { act.playPaths(paths, i) }
    }
}

fun videoListScreen(act: MainActivity, title: String, vids: List<VideoItem>, meta: Boolean = true): ListScreen =
    ListScreen(act, title) {
        if (vids.isEmpty()) listOf(Entry("No videos found", "Check the folder in Settings → Media") {})
        else videoEntries(act, vids, meta)
    }.enableDetail()

/** Video → Movies / TV series, and the Channel menu: same folder list Home used to show inline, now as its own screen. */
fun folderMenuScreen(act: MainActivity, kind: String, title: String): ListScreen {
    lateinit var self: ListScreen
    self = ListScreen(act, title) {
        val out = ArrayList<Entry>()
        val peerIds = ArrayList<Pair<Int, String>>() // index in out -> peer id, for the async online refresh
        for (d in MediaDirs.get(kind)) {
            if (d.startsWith("peer:")) {
                val label = PeerDirs.label(d)
                val pid = PeerDirs.peerId(d)
                val online = Peers.online[pid]
                val dkey = "peer:$pid|" + d.removePrefix("peer:").split('|').getOrElse(1) { "" }
                out.add(
                    Entry(
                        label,
                        when (online) { true -> "Online"; false -> "Offline"; null -> "Checking…" },
                        menu = {
                            listOf(
                                "Open" to { PeerDirs.open(act, d, label, kind == "tv") },
                                "Set content (information provider)" to {
                                    act.push(SetContentScreen(act, dkey, label, kind == "tv") { PeerDirs.open(act, d, label, kind == "tv") })
                                },
                                "Move to another device…" to { moveFolderToDevice(act, kind, d, dkey) { self.reload() } }
                            ) + pinMenu(act, dkey, Meta.clean(label).first, kind == "tv") { self.reload() }
                        },
                        pinKey = dkey,
                        portrait = true
                    ) { PeerDirs.open(act, d, label, kind == "tv") }
                )
                peerIds.add(out.size - 1 to pid)
            } else {
                val nm = File(d).name.ifEmpty { d }
                out.add(
                    Entry(
                        nm,
                        menu = {
                            listOf(
                                "Open" to { act.push(mediaFolderScreen(act, kind, nm, d)) },
                                "Set content (information provider)" to {
                                    act.push(SetContentScreen(act, d, nm, kind == "tv") { act.push(mediaFolderScreen(act, kind, nm, d)) })
                                }
                            ) + pinMenu(act, d, Meta.clean(nm).first, kind == "tv") { self.reload() }
                        },
                        pinKey = d,
                        portrait = true
                    ) { act.push(mediaFolderScreen(act, kind, nm, d)) }
                )
            }
        }
        Saved.folder(kind, emptyList())?.let { root ->
            for (f in root.folders) out.add(Entry(f.name) { act.push(savedScreen(act, kind, listOf(f.name))) })
            if (root.items.isNotEmpty()) {
                out.add(Entry(if (kind == "movies") "Other saved movies" else "Other saved shows") {
                    act.push(savedScreen(act, kind, emptyList()))
                })
            }
        }
        if (peerIds.isNotEmpty()) {
            Peers.checkOnline(act, peerIds.map { it.second }.distinct()) { _, _ -> act.ui.post { self.reload() } }
        }
        out
    }
    self.compactLeft()
    return self
}

/** The folder's videos now live on another paired device (e.g. the HDD moved): point the entry there and carry the settings over. */
fun moveFolderToDevice(act: MainActivity, kind: String, oldD: String, oldKey: String, done: () -> Unit) {
    val peers = Peers.all(act)
    if (peers.isEmpty()) {
        act.overlay.showMessage("Move folder", "No paired device found. Pair it in Shadow Explorer first.")
        return
    }
    act.overlay.showChoice("Move to which device?", peers.map { it.name }, -1) { i ->
        val p = peers[i]
        val base = act.depth()
        act.push(PeerDirs.picker(act, p, null, "Choose the folder on ${p.name}") { newD ->
            while (act.depth() > base) act.pop()
            val newKey = "peer:${p.id}|" + newD.removePrefix("peer:").split('|').getOrElse(1) { "" }
            MediaDirs.replace(kind, oldD, newD)
            LibScan.migratePrefix(act, oldKey, newKey)
            ImgPins.alias(act, newKey, oldKey)
            done()
            act.overlay.showMessage(
                "Folder moved",
                "Now using ${p.name}. The posters, wallpapers and Set content you chose came along. Watch history for the old location is not carried over."
            )
        })
    }
}

/** Movies: flat list of all videos. TV shows: grouped by sub-folder (series). */
fun mediaFolderScreen(act: MainActivity, kind: String, name: String, path: String): ListScreen {
    // a folder the user set up with "Set content" keeps that setting
    if (kind != "videos" && path.startsWith("/")) LibScan.dirSetting(act, path)?.let { return LibFolderScreen(act, it.first == "tv", name, path) }
    // Kodi-style library (titles, posters, episodes from the internet) unless online details are turned off
    if (kind != "videos" && Prefs.metaOn && path.startsWith("/")) return LibFolderScreen(act, kind == "tv", name, path)
    if (kind != "tv") {
        return ListScreen(act, name) { videoEntries(act, MediaDirs.videos(path)) }.enableDetail()
            .also { it.saveHere = SItem(name, "dir", path) }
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
                out.add(
                    Entry(
                        title = s, sub = "${eps.size} episodes", videoPath = eps.first().path,
                        ref = MetaRef(s, true, base + s, true, null),
                        save = SItem(s, "dir", base + s),
                        pinKey = base + s,
                        menu = {
                            val fref = MetaRef(s, true, base + s, true, null)
                            val fq = Meta.clean(s).first
                            val reload = { (act.current() as? ListScreen)?.reload(); Unit }
                            listOf(
                                "Open" to { act.push(videoListScreen(act, s, eps, false)) },
                                "Search this show online (wrong show?)" to { metaFolderFix(act, fref, fq, Providers.defaultId, false) { reload() } },
                                "Set content for this video only" to { metaFolderFix(act, fref, fq, Providers.defaultId, true) { reload() } }
                            ) + pinMenu(act, base + s, fq, true) { reload() }
                        }
                    ) { act.push(videoListScreen(act, s, eps, false)) }
                )
            }
            groups[""]?.let { loose ->
                out.add(Entry("Other videos", "${loose.size} videos") { act.push(videoListScreen(act, "Other videos", loose)) })
            }
            out
        }
    }.enableDetail().also { it.saveHere = SItem(name, "dir", path) }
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
class FileBrowserScreen(act: MainActivity, private val pickExt: String = ".zip", private val zipPick: ((String) -> Unit)? = null) :
    ListScreen(act, if (zipPick != null) "Select $pickExt file" else "File manager", { emptyList() }) {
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
        val zips = kids.filter { it.isFile && it.name.lowercase().endsWith(pickExt) }.sortedBy { it.name.lowercase() }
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
        for (t in kids.filter { it.isFile && it.name.lowercase().endsWith(".torrent") }.sortedBy { it.name.lowercase() }) {
            out.add(Entry(t.name, "Torrent · open to play or download the videos") { TorrentFile.openFile(act, t) })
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
        if (zipPick == null) saveHere = d?.let { SItem(it.name.ifEmpty { it.absolutePath }, "dir", it.absolutePath) }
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
class FolderPickerScreen(act: MainActivity, title: String, private val withPeers: Boolean = false, private val onPick: (String) -> Unit) :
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
            if (withPeers) {
                for (p in Peers.all(act)) {
                    out.add(Entry("\uD83D\uDCF1 ${p.name}", "Paired device (Elena Explorer)") {
                        act.push(PeerDirs.picker(act, p, null, p.name) { pick ->
                            onPick(pick)
                            act.goHome()
                        })
                    })
                }
                out.add(Entry("+ Pair a device…", "Add a phone/TV paired in Elena Explorer") { act.push(pairedDevicesScreen(act)) })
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

    /** When true the VR frame of each eye is outlined while this panel is open. */
    var vrGuide = false

    override fun onShow() {
        refreshAll()
        if (vrGuide) {
            VrGuide.on = true
            act.applyPrefs()
        }
    }

    override fun onHide() {
        if (vrGuide) {
            VrGuide.on = false
            act.applyPrefs()
        }
    }

    override fun focusTarget(): View? = rowViews.firstOrNull { it.isFocusable }
}

// ------------------------------------------------------------------ Kodi Settings

fun kodiSettingsScreen(act: MainActivity): PanelScreen {
    val rows = listOf(
        navRow("Media", "media", "Movies and TV shows folders, watch history.") { act.push(mediaPanel(act)) },
        navRow("Interface", "interface", "Menu text size and thumbnails.") { act.push(interfacePanel(act)) },
        navRow("Player", "player", "Subtitles, languages, seeking, speed and decoder.") { act.push(playerPanel(act)) },
        navRow("System", "system", "Gamepad controls, background downloads and about.") { act.push(systemPanel(act)) },
        navRow("Add-ons", "addons", "Install from repository. Install from zip. My add-ons.") { act.push(addonsPanel(act)) },
        navRow("File manager", "files", "Browse files and open stream links.") { act.push(filesPanel(act)) }
    )
    return PanelScreen(act, "Settings", rows, "system", "")
}

fun navRow(title: String, icon: String, desc: String, nav: () -> Unit) = PRow(title, icon, desc, nav, null)

fun folderManagerScreen(act: MainActivity, kind: String, title: String): ListScreen =
    ListScreen(act, title) {
        val out = ArrayList<Entry>()
        val dirs = MediaDirs.get(kind)
        for ((i, d) in dirs.withIndex()) {
            val nm = if (d.startsWith("peer:")) PeerDirs.label(d) + (Peers.all(act).firstOrNull { it.id == PeerDirs.peerId(d) }?.let { " · " + it.name } ?: "") else File(d).name.ifEmpty { d }
            val sub = if (d.startsWith("peer:")) d.removePrefix("peer:").substringAfter('|') else d
            out.add(Entry(nm, sub) {
                val labels = ArrayList<String>()
                val runs = ArrayList<() -> Unit>()
                if (i > 0) { labels.add("Move up"); runs.add { MediaDirs.move(kind, d, -1) } }
                if (i < dirs.size - 1) { labels.add("Move down"); runs.add { MediaDirs.move(kind, d, 1) } }
                labels.add("Remove folder"); runs.add { MediaDirs.remove(kind, d) }
                labels.add("Cancel"); runs.add { }
                act.overlay.showChoice(nm, labels, -1) { n ->
                    runs[n]()
                    (act.current() as? ListScreen)?.reload()
                }
            })
        }
        out.add(Entry("Browse…", "Pick a folder; its videos get posters and fan art like Kodi") {
            if (!act.hasAccess()) act.requestAccess()
            else act.push(FolderPickerScreen(act, "Add folder", withPeers = true) { p -> MediaDirs.add(kind, p) })
        })
        out
    }

fun mediaPanel(act: MainActivity): PanelScreen {
    val rows = listOf(
        navRow("Movies folders", "media", "Folders shown in the Movies menu.", { act.push(folderManagerScreen(act, "movies", "Movies folders")) }),
        navRow("TV shows folders", "media", "Folders shown in the TV shows menu.", { act.push(folderManagerScreen(act, "tv", "TV shows folders")) }),
        navRow("Videos folders", "media", "Folders shown in the Videos menu (plain videos, no online posters).", { act.push(folderManagerScreen(act, "videos", "Videos folders")) }),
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
        PRow("App icon", item = choiceItem("App icon", listOf("New (dragon)", "Original"), { if (AppIcon.isOld(act)) 1 else 0 }, { AppIcon.set(act, it == 1) })),
        PRow("Menu text size", item = choiceItem("Menu text size", listOf("Small", "Medium", "Large"), { Prefs.menuSize }, { Prefs.menuSize = it })),
        PRow("Thumbnails", item = toggleItem("Show thumbnails in lists", { Prefs.thumbs }, { Prefs.thumbs = it })),
        PRow("Details", item = toggleItem("Download details & fan art (online)", { Prefs.metaOn }, { Prefs.metaOn = it })),
        PRow("TMDB", item = actionItem("TMDB API key (optional, better results)", { if (Prefs.tmdbKey.isEmpty()) "not set" else "set" }) {
            act.promptText("TMDB API key (v3 key or v4 token)", Prefs.tmdbKey) { Prefs.tmdbKey = it }
        }),
        PRow("TMDB", item = actionItem("Remove TMDB key") { Prefs.tmdbKey = "" }),
        PRow("Preview", item = toggleItem("Mini video preview on highlight", { Prefs.preview }, { Prefs.preview = it })),
        PRow("Preview", item = numberItem("Preview: places in the video", 4, 10, 1, "", { Prefs.previewSegs }, { Prefs.previewSegs = it })),
        PRow("Preview", item = numberItem("Preview: seconds per place", 1, 5, 1, " sec", { Prefs.previewSecs }, { Prefs.previewSecs = it })),
        PRow("Cache", item = actionItem("Clear downloaded details & fan art") {
            Meta.clearAll(act)
            act.overlay.showMessage("Done", "Downloaded details and fan art were cleared.")
        })
    )
    return PanelScreen(act, "Interface", rows, "interface", "Thumbnails, details and fan art, and the mini video preview when a video is highlighted. Details come from local files (poster.jpg, fanart.jpg, .nfo) first, then online.")
}

fun playerPanel(act: MainActivity): PanelScreen {
    val rows = listOf(
        toggleItem("AI subtitles: use the cloud (Groq, much faster, needs internet)", { Prefs.aiCloud }, { Prefs.aiCloud = it }),
        actionItem("Groq API key (free at console.groq.com)", { if (Prefs.groqKey.isEmpty()) "not set" else "set" }) {
            act.promptLong("Groq API key", Prefs.groqKey) { Prefs.groqKey = it.trim() }
        },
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
        PRow(
            "Keep downloads running", item = toggleItem(
                "Keep downloads running: if Shadow Kodi is stopped, downloads start again by themselves (also after a restart of the device), without opening the app. Off = they resume when you open the app again.",
                { Prefs.dlKeepAlive }, { Prefs.dlKeepAlive = it }
            )
        ),
        navRow("Storage", "system", "What uses space. Move downloads and the torrent cache to a USB drive / SD card.", { act.push(storageScreen(act)) }),
        PRow("Version", item = infoItem("Version", "Shadow Kodi ${BuildConfig.VERSION_NAME}"))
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
    fun captureSys(a: SysAct) {
        act.overlay.showMessage("Set: ${a.label}", "Press the button on your keypad…\n(Press Back to cancel)", null)
        act.captureKey = { code ->
            SysKeymap.set(a, code)
            act.overlay.dismiss()
            panel?.refreshAll()
        }
    }
    // D-pad used inside Quick settings / Subtitles / Audio menus of the player (same as the app menus)
    val menuKeys = listOf(SysAct.UP, SysAct.DOWN, SysAct.LEFT, SysAct.RIGHT, SysAct.CONFIRM, SysAct.BACK)
    val items = Act.values().map { a -> actionItem(a.label, { Keymap.nameOf(a) }) { capture(a) } } +
        menuKeys.map { a -> actionItem("Menus: " + a.label, { SysKeymap.nameOf(a) }) { captureSys(a) } } +
        actionItem("Reset all to default") {
            Keymap.resetAll()
            SysKeymap.resetAll()
            panel?.refreshAll()
        }
    val p = PanelScreen(act, "Gamepad controls", items.map { PRow(it.title, item = it) }, "system", "Press A on a row, then press the new button.")
    panel = p
    return p
}

fun addonsPanel(act: MainActivity): PanelScreen {
    val rows = listOf(
        navRow("Stremio", "addons", "Browse and play from Stremio addons (catalogs, search, streams).", { act.push(stremioHome(act)) }),
        navRow("My add-ons", "addons", "Open, configure or remove installed add-ons.", { act.push(installedScreen(act)) }),
        navRow("Downloads", "addons", "Torrent and video downloads (keep going in the background).", { act.push(downloadsScreen(act)) }),
        navRow("Addon error log", "addons", "Save or share the add-on log so Elena can check errors.", { act.addonLogMenu() }),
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
        navRow("Paired devices", "files", "Play videos from phones paired in Elena Explorer.", { act.push(pairedDevicesScreen(act)) }),
        navRow("Open URL / stream link", "files", "http(s) link: mp4, mkv, m3u8, mpd.", { act.promptUrl() })
    )
    return PanelScreen(act, "File manager", rows, "files", "Browse files and open stream links.")
}

// ------------------------------------------------------------------ System Settings (Shadow)

fun systemSettingsScreen(act: MainActivity): PanelScreen {
    val rows = listOf(
        navRow("VR settings", "vr", "Eye distance, shifts, per-eye calibration, UI size, zoom, 3D format and aspect.", { act.push(vrPanel(act)) }),
        navRow("View settings", "interface", "Shift and zoom the picture without VR. Does not affect VR settings.", { act.push(viewPanel(act)) }),
        navRow("Player engine: " + listOf("Auto", "ExoPlayer", "VLC", "mpv")[Prefs.engine.coerceIn(0, 3)], "system",
            "Auto = ExoPlayer (light on battery), switches to mpv/VLC when a video can't be played. mpv/VLC = always that engine.", {
                act.overlay.showChoice("Player engine", listOf("Auto (recommended)", "ExoPlayer only", "VLC always", "mpv always"), Prefs.engine) { i ->
                    Prefs.engine = i
                    act.goHome()
                }
            }),
        navRow("Auto switches to: " + listOf("mpv", "VLC")[Prefs.fallback.coerceIn(0, 1)], "system",
            "Engine used when ExoPlayer can't play a video (e.g. HEVC 10-bit). mpv = smooth like Kodi; if mpv fails, VLC is tried.", {
                act.overlay.showChoice("When ExoPlayer can't play a video, use", listOf("mpv (recommended)", "VLC"), Prefs.fallback) { i ->
                    Prefs.fallback = i
                    act.goHome()
                }
            }),
        navRow("DNS (this app only)", "system", "Use OpenDNS, Cloudflare, Google… only inside Shadow Kodi. Other apps are not affected.", { act.push(dnsScreen(act)) }),
        navRow("Device & formats", "system", "Your chipset and which video formats it can play. Streams it can't play are hidden.", { act.push(deviceInfoScreen(act)) }),
        navRow("VPN (Proton)", "system", "Connect WireGuard VPN for this app only (Proton VPN config).", { act.push(vpnScreen(act)) }),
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

/**
 * The shared Elena VR calibration list (same items, same order in every Elena app):
 * eye distance, vertical / horizontal shift, UI size, system zoom, view resize (horizontal and vertical:
 * both / one side), per-eye vertical and horizontal, then Reset calibration.
 */
fun vrCalibrationItems(afterReset: () -> Unit): List<SettingItem> = listOf(
    numberItem("Eye distance", -300, 300, 5, " px", { Prefs.vrSep }, { Prefs.vrSep = it }),
    numberItem("Vertical shift", -200, 200, 5, " px", { Prefs.vrV }, { Prefs.vrV = it }),
    numberItem("Horizontal shift", -300, 300, 5, " px", { Prefs.vrH }, { Prefs.vrH = it }),
    numberItem("UI size", 30, 100, 5, "%", { Prefs.vrUi }, { Prefs.vrUi = it }),
    numberItem("System zoom (both eyes)", 50, 150, 5, "%", { Prefs.vrSys }, { Prefs.vrSys = it }),
    numberItem("System view resize horizontal: both", 30, 100, 5, "%", { Prefs.vrBoxW }, { Prefs.vrBoxW = it }),
    numberItem("System view resize horizontal: right", 0, 60, 5, "%", { Prefs.vrCutR }, { Prefs.vrCutR = it }),
    numberItem("System view resize horizontal: left", 0, 60, 5, "%", { Prefs.vrCutL }, { Prefs.vrCutL = it }),
    numberItem("System view resize vertical: both", 30, 100, 5, "%", { Prefs.vrBoxH }, { Prefs.vrBoxH = it }),
    numberItem("System view resize vertical: up", 0, 60, 5, "%", { Prefs.vrCutT }, { Prefs.vrCutT = it }),
    numberItem("System view resize vertical: down", 0, 60, 5, "%", { Prefs.vrCutB }, { Prefs.vrCutB = it }),
    numberItem("Left eye: vertical", -150, 150, 1, " px", { Prefs.vrLy }, { Prefs.vrLy = it }),
    numberItem("Right eye: vertical", -150, 150, 1, " px", { Prefs.vrRy }, { Prefs.vrRy = it }),
    numberItem("Left eye: horizontal", -150, 150, 1, " px", { Prefs.vrLx }, { Prefs.vrLx = it }),
    numberItem("Right eye: horizontal", -150, 150, 1, " px", { Prefs.vrRx }, { Prefs.vrRx = it }),
    actionItem("Reset calibration") {
        Prefs.resetVrCalibration()
        afterReset()
    }
)

fun vrPanel(act: MainActivity): PanelScreen {
    var panel: PanelScreen? = null
    val items = listOf(toggleItem("VR Mode", { Prefs.vr }, { Prefs.vr = it })) +
        vrCalibrationItems {
            act.applyPrefs()
            panel?.refreshAll()
        } +
        listOf(
            numberItem("Video zoom", 50, 150, 5, "%", { Prefs.vrZoom }, { Prefs.vrZoom = it }),
            choiceItem("3D video format", Cfg.formats3d, { Prefs.vr3d }, { Prefs.vr3d = it }),
            choiceItem("VR aspect ratio", Cfg.ratios, { Prefs.vrRatio }, { Prefs.vrRatio = it }),
            choiceItem("Video aspect mode", Cfg.aspect, { Prefs.aspect }, { Prefs.aspect = it })
        )
    val p = PanelScreen(act, "VR settings", items.map { PRow(it.title, item = it) }, "vr", "Turn VR Mode on and a yellow frame shows the view of each eye: match it to the lens frame of your goggles. Eye distance, shifts and system zoom move both eyes. View resize trims the frame from both sides, or only one side (right/left, up/down). Left/Right eye rows calibrate each eye separately. Reset calibration sets all of them back to default.")
    p.vrGuide = true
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
        infoItem("Version", "Shadow Kodi ${BuildConfig.VERSION_NAME}"),
        infoItem("Update source", "github.com/${Updater.REPO}")
    )
    val p = PanelScreen(act, "System update", items.map { PRow(it.title, item = it) }, "update", "Updates install over the current app and keep your settings.")
    panel = p
    return p
}
