package com.elena.kodi

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import java.io.File
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout

class MainActivity : Activity() {
    private lateinit var vrc: VrContainer
    private lateinit var frame: FrameLayout
    private lateinit var host: FrameLayout
    lateinit var overlay: Overlay
    private val stack = ArrayList<Screen>()
    val ui = Handler(Looper.getMainLooper())
    var captureKey: ((Int) -> Unit)? = null
    var updateChecked = false
    var statusUpdater: ((String) -> Unit)? = null
    var progressUpdater: ((Int, String) -> Unit)? = null
    private var swallowUp = 0
    private lateinit var backBtn: android.widget.TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        Py.act = this
        goImmersive(this)
        if (Prefs.vpnAuto && android.net.VpnService.prepare(this) == null) {
            val n = Prefs.vpnLast
            if (Prefs.vpnBest && Vpn.configs(this).isNotEmpty()) Thread { Vpn.connectBest(this) {} }.start()
            else if (n.isNotEmpty()) Thread { Vpn.connect(this, n) }.start()
        }
        vrc = VrContainer(this)
        vrc.setBackgroundColor(Color.BLACK)
        frame = FrameLayout(this)
        host = FrameLayout(this)
        frame.addView(host, FrameLayout.LayoutParams(MATCH, MATCH))
        vrc.addView(frame, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(vrc)
        backBtn = tv(this, "‹  Back", 18f, Col.TEXT, false)
        backBtn.setPadding(dp(16), dp(8), dp(16), dp(8))
        backBtn.background = rounded(Color.parseColor("#E6000000"), dp(6).toFloat(), Col.BORDER, dp(2))
        backBtn.isClickable = true
        backBtn.isFocusable = false
        backBtn.visibility = View.GONE
        backBtn.setOnClickListener { onBackPressed() }
        frame.addView(backBtn, FrameLayout.LayoutParams(WRAP, WRAP, android.view.Gravity.TOP or android.view.Gravity.START).also {
            it.setMargins(dp(14), dp(10), 0, 0)
        })
        overlay = Overlay(this, frame)
        applyPrefs()
        push(HomeScreen(this))
        handleOpen(intent)
        Downloads.startService(this)
    }

    private fun handleOpen(i: Intent?) {
        if (i?.action == "com.elena.kodi.SEND_KODI_REPORT") {
            // from the Kodi add-on "Elena Player Scanner"
            i.action = Intent.ACTION_MAIN
            ui.postDelayed({ ErrLog.share(this) }, 400)
            return
        }
        val d = i?.data
        if (i?.action == Intent.ACTION_VIEW && d != null) {
            val isTorrent = i.type == "application/x-bittorrent" || (d.lastPathSegment ?: "").lowercase().endsWith(".torrent") ||
                d.scheme == "content" && (contentResolver.getType(d) ?: "") == "application/x-bittorrent"
            if (isTorrent) {
                i.data = null
                ui.post { TorrentFile.openUri(this, d) }
                return
            }
        }
        if (i?.getStringExtra("open") == "downloads") {
            i.removeExtra("open")
            ui.post { push(downloadsScreen(this)) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleOpen(intent)
    }

    fun applyPrefs() {
        vrc.configure(Prefs.vr, Prefs.uiScale(), Prefs.offsets(), Prefs.frame(), VrGuide.on)
    }

    fun current(): Screen? = stack.lastOrNull()

    fun depth(): Int = stack.size

    @Suppress("DEPRECATION")
    fun onBackPressedCompat() = onBackPressed()

    private var vpnPending: (() -> Unit)? = null

    fun vpnConnect(name: String) {
        val go = {
            var err: String? = null
            runBusy("Connecting VPN…", { err = Vpn.connect(this, name) }) {
                val e = err
                if (e != null) overlay.showMessage("VPN", e, "OK", true)
                (current() as? ListScreen)?.reload()
            }
        }
        val i = android.net.VpnService.prepare(this)
        if (i != null) {
            vpnPending = go
            @Suppress("DEPRECATION")
            startActivityForResult(i, 4711)
        } else {
            go()
        }
    }

    fun vpnConnectBest() {
        val go = {
            var err: String? = null
            runBusy("VPN: best server", { err = Vpn.connectBest(this) { t -> ui.post { statusUpdater?.invoke(t) } } }) {
                val e = err
                if (e != null) overlay.showMessage("VPN", e, "OK", true)
                else overlay.showMessage("VPN", "Connected: ${Vpn.active?.removeSuffix(".conf")} (${Vpn.pings[Vpn.active ?: ""] ?: "?"} ms)")
                (current() as? ListScreen)?.reload()
            }
        }
        val i = android.net.VpnService.prepare(this)
        if (i != null) {
            vpnPending = go
            @Suppress("DEPRECATION")
            startActivityForResult(i, 4711)
        } else {
            go()
        }
    }

    fun vpnDisconnect() {
        runBusy("Disconnecting VPN…", { Vpn.disconnect(this) }) { (current() as? ListScreen)?.reload() }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 4711) {
            val p = vpnPending
            vpnPending = null
            if (resultCode == RESULT_OK) p?.invoke() else overlay.showMessage("VPN", "VPN permission was not granted.")
        }
    }

    // ---- addon log (for troubleshooting)

    fun addonLogMenu() {
        overlay.showChoice("Addon log", listOf("Save log to Downloads folder", "Share log…", "Clear log"), -1) { i ->
            when (i) {
                0 -> saveLog(false)
                1 -> saveLog(true)
                else -> runBusy("Clearing log", { Py.call("clear_log") })
            }
        }
    }

    private fun saveLog(share: Boolean) {
        var txt = ""
        runBusy("Reading log", { txt = Py.call("get_log") }) {
            val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
            val full = "Shadow Kodi $ver\nAndroid ${Build.VERSION.RELEASE} (${Build.MANUFACTURER} ${Build.MODEL})\n\n$txt"
            var where = ""
            try {
                val d = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                d.mkdirs()
                File(d, "ElenaKodi-addon-log.txt").writeText(full)
                where = "Downloads/ElenaKodi-addon-log.txt"
            } catch (e: Exception) {
                try {
                    val f = File(getExternalFilesDir(null) ?: filesDir, "ElenaKodi-addon-log.txt")
                    f.writeText(full)
                    where = f.absolutePath
                } catch (e2: Exception) {
                }
            }
            if (share) {
                val it = Intent(Intent.ACTION_SEND)
                it.type = "text/plain"
                it.putExtra(Intent.EXTRA_SUBJECT, "Shadow Kodi addon log")
                it.putExtra(Intent.EXTRA_TEXT, full.takeLast(200_000))
                startActivity(Intent.createChooser(it, "Share addon log"))
            } else {
                overlay.showMessage("Log saved", if (where.isEmpty()) "Could not save the log." else "Saved to: $where\nSend this file to Elena.")
            }
        }
    }

    fun showContext() {
        if (overlay.isOpen) return
        current()?.onContext()
    }

    fun push(s: Screen) {
        stack.lastOrNull()?.let {
            it.saved = host.findFocus()
            it.onHide()
            host.removeView(it.view)
        }
        stack.add(s)
        host.addView(s.view, FrameLayout.LayoutParams(MATCH, MATCH))
        backBtn.visibility = if (stack.size > 1) View.VISIBLE else View.GONE
        s.onShow()
        focusOn(s.focusTarget())
    }

    fun pop() {
        if (stack.size <= 1) {
            finish()
            return
        }
        val top = stack.removeAt(stack.size - 1)
        top.onHide()
        host.removeView(top.view)
        val prev = stack.last()
        backBtn.visibility = if (stack.size > 1) View.VISIBLE else View.GONE
        host.addView(prev.view, FrameLayout.LayoutParams(MATCH, MATCH))
        prev.onShow()
        val sv = prev.saved
        focusOn(if (sv != null && sv.isAttachedToWindow) sv else prev.focusTarget())
    }

    private fun focusOn(v: View?) {
        if (v != null) v.post { v.requestFocusFromTouch() }
    }

    override fun onResume() {
        super.onResume()
        goImmersive(this)
        current()?.onShow()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive(this)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (overlay.isOpen) {
            overlay.dismiss()
            return
        }
        if (current()?.onBack() == true) return
        if (stack.size > 1) pop() else finish()
    }

    override fun dispatchKeyEvent(e: KeyEvent?): Boolean {
        if (e == null) return super.dispatchKeyEvent(e)
        val cb = captureKey
        if (cb != null) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                captureKey = null
                swallowUp = e.keyCode
                if (e.keyCode == KeyEvent.KEYCODE_BACK) overlay.dismiss() else cb(e.keyCode)
            }
            return true
        }
        if (e.action == KeyEvent.ACTION_UP && swallowUp != 0 && e.keyCode == swallowUp) {
            swallowUp = 0
            return true
        }
        val sa = SysKeymap.actionFor(e.keyCode)
        if (overlay.isOpen) {
            val eff = if (sa != null && sa != SysAct.MENU && sa != SysAct.BACK && SysKeymap.isCustom(sa)) sa.target else e.keyCode
            if (overlay.guard(eff, e)) return true
        }
        if (sa != null) {
            when (sa) {
                SysAct.BACK -> {
                    if (e.action == KeyEvent.ACTION_UP) onBackPressed()
                    return true
                }
                SysAct.MENU -> {
                    if (e.action == KeyEvent.ACTION_UP) showContext()
                    return true
                }
                else -> {
                    if (!SysKeymap.isCustom(sa) || sa.target == e.keyCode) return super.dispatchKeyEvent(e)
                    val handled = super.dispatchKeyEvent(
                        KeyEvent(e.downTime, e.eventTime, e.action, sa.target, e.repeatCount, e.metaState)
                    )
                    // A synthesized D-pad key is not moved by the framework: move focus ourselves.
                    if (!handled && e.action == KeyEvent.ACTION_DOWN) moveFocus(sa.target)
                    return true
                }
            }
        }
        if (SysKeymap.isDisabledDefault(e.keyCode)) return true
        return super.dispatchKeyEvent(e)
    }

    fun goHome() {
        if (overlay.isOpen) overlay.dismiss()
        while (stack.size > 1) pop()
    }

    // ---------------------------------------------------------- akses fail

    fun hasAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun requestAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                )
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 1)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        current()?.onShow()
    }

    fun ensureScan(force: Boolean = false, done: () -> Unit = {}) {
        if (!hasAccess()) {
            done()
            return
        }
        if (Library.scanned && !force) {
            done()
            return
        }
        Library.scan(this) {
            done()
            (current() as? ListScreen)?.reload()
        }
    }

    // ---------------------------------------------------------- main

    fun playPaths(paths: List<String>, index: Int) {
        val i = Intent(this, PlayerActivity::class.java)
        i.putStringArrayListExtra("paths", ArrayList(paths))
        i.putExtra("index", index)
        startActivity(i)
    }

    fun promptUrl() {
        if (Prefs.inAppKeyboard) {
            overlay.showKeyboard("Open URL", "https://") { v -> v.trim().takeIf { it.isNotEmpty() }?.let { playPaths(listOf(it), 0) } }
            return
        }
        val et = EditText(this)
        et.setSingleLine()
        et.hint = "https://…"
        AlertDialog.Builder(this)
            .setTitle("Open URL")
            .setView(et)
            .setPositiveButton("Play") { _, _ ->
                val u = et.text.toString().trim()
                if (u.isNotEmpty()) playPaths(listOf(u), 0)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------------------------------------------------- kemas kini

    fun checkUpdate(interactive: Boolean, done: (() -> Unit)? = null) {
        Updater.check { info, err ->
            ui.post {
                if (info != null) {
                    offerUpdate(info)
                } else if (interactive) {
                    overlay.showMessage("Update", err ?: "You are on the latest version (v${BuildConfig.VERSION_NAME}).")
                }
                done?.invoke()
            }
        }
    }

    fun offerUpdate(info: Updater.Info) {
        overlay.showChoice("Update ${info.tag} available", listOf("Download & install", "Later"), 0) { i ->
            if (i == 0) downloadAndInstall(info)
        }
    }

    private fun downloadAndInstall(info: Updater.Info) {
        val upd = overlay.showMessage("Downloading ${info.tag}", "0%", null)
        Updater.download(this, info, { pct -> ui.post { upd("Downloading… $pct%") } }) { file, err ->
            ui.post {
                overlay.dismiss()
                if (file == null) {
                    overlay.showMessage("Failed", err ?: "Download failed")
                } else {
                    val msg = Updater.install(this, file)
                    if (msg != null) overlay.showMessage("Permission needed", msg)
                }
            }
        }
    }

    // ---------------------------------------------------------- addon Kodi

    fun promptText(title: String, default: String, cb: (String) -> Unit) {
        if (Prefs.inAppKeyboard) {
            overlay.showKeyboard(title, default) { v -> v.trim().takeIf { it.isNotEmpty() }?.let(cb) }
            return
        }
        val et = EditText(this)
        et.setText(default)
        et.setSingleLine()
        AlertDialog.Builder(this).setTitle(title).setView(et)
            .setPositiveButton("OK") { _, _ ->
                val v = et.text.toString().trim()
                if (v.isNotEmpty()) cb(v)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** For long text such as an API key: type it, send it from the phone's browser, or read it from a file. */
    fun promptLong(title: String, default: String, cb: (String) -> Unit) {
        overlay.showChoice(
            title,
            listOf("Type it here", "Send it from my phone (open a web page)", "Read it from a text file (Download/elena-key.txt)"), 0
        ) { i ->
            when (i) {
                0 -> promptText(title, default, cb)
                1 -> {
                    val ip = TextInbox.lanIp()
                    if (ip == null) {
                        overlay.showMessage(title, "No Wi-Fi / LAN address found. Connect this device to the same network as your phone first.", "OK", true)
                        return@showChoice
                    }
                    val stop = java.util.concurrent.atomic.AtomicBoolean(false)
                    overlay.showMessage(
                        title,
                        "On your phone (same Wi-Fi) open this address in the browser:\n\nhttp://$ip:8765\n\nPaste the text there and press Send. Waiting…",
                        null
                    )
                    overlay.setOnCancel { stop.set(true) }
                    TextInbox.receive(8765, { stop.get() }, { t ->
                        ui.post {
                            overlay.setOnCancel(null)
                            overlay.dismiss()
                            cb(t)
                        }
                    }, { e ->
                        ui.post {
                            overlay.setOnCancel(null)
                            overlay.showMessage(title, "Could not start: $e", "OK", true)
                        }
                    })
                }
                else -> {
                    val t = TextInbox.fromFile()
                    if (t == null) overlay.showMessage(
                        title,
                        "Put a text file named elena-key.txt in this device's Download folder (send it with ElenaExplorer). The key goes on the first line.",
                        "OK", true
                    ) else cb(t)
                }
            }
        }
    }

    fun runBusy(title: String, work: () -> Unit, done: () -> Unit = {}) {
        statusUpdater = overlay.showMessage(title, "Please wait…", null)
        Thread {
            var err: String? = null
            try {
                work()
            } catch (e: Exception) {
                err = e.message ?: e.toString()
            }
            ui.post {
                statusUpdater = null
                overlay.dismiss()
                if (err != null) overlay.showMessage("Error", err)
                done()
            }
        }.start()
    }

    /** Like runBusy, but shows a percentage bar driven by the Python side. */
    fun runProgress(title: String, work: () -> Unit, done: () -> Unit = {}) {
        progressUpdater = overlay.showProgress(title)
        Thread {
            var err: String? = null
            try {
                work()
            } catch (e: Exception) {
                err = e.message ?: e.toString()
            }
            ui.post {
                progressUpdater = null
                overlay.dismiss()
                if (err != null) overlay.showMessage("Error", err)
                done()
            }
        }.start()
    }

    private fun showMessages(title: String, json: String) {
        val a = org.json.JSONObject(json).getJSONArray("messages")
        val sb = StringBuilder()
        for (i in 0 until a.length()) sb.append(a.getString(i)).append('\n')
        overlay.showMessage(title, sb.toString().trim())
    }

    fun installAddon(id: String, name: String) {
        var res = ""
        runProgress("Installing $name", { res = Py.call("install", id) }) { if (res.isNotEmpty()) showMessages("Installation", res) }
    }

    fun updateAddon(id: String, name: String, after: () -> Unit = {}) {
        var res = ""
        runProgress("Updating $name", { res = Py.call("update_addon", id) }) {
            if (res.isNotEmpty()) showMessages("Update", res)
            after()
        }
    }

    /** Ask the repositories which installed add-ons are outdated, then offer to update them. */
    fun checkAddonUpdates(after: () -> Unit = {}) {
        var res = "[]"
        runBusy("Checking add-on updates…", { res = Py.call("check_updates") }) {
            val a = org.json.JSONArray(res)
            if (a.length() == 0) {
                overlay.showMessage("Add-on updates", "All add-ons are up to date.")
            } else {
                val labels = ArrayList<String>()
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    labels.add("${o.getString("name")}  ${o.getString("old")} → ${o.getString("new")}")
                }
                labels.add(0, "Update all (${a.length()})")
                overlay.showChoice("Updates available", labels, 0) { n ->
                    if (n == 0) {
                        val q = ArrayList<Pair<String, String>>()
                        for (i in 0 until a.length()) q.add(a.getJSONObject(i).getString("id") to a.getJSONObject(i).getString("name"))
                        fun next() {
                            if (q.isEmpty()) {
                                after()
                                return
                            }
                            val (id, nm) = q.removeAt(0)
                            updateAddon(id, nm) { next() }
                        }
                        next()
                    } else {
                        val o = a.getJSONObject(n - 1)
                        updateAddon(o.getString("id"), o.getString("name"), after)
                    }
                }
            }
        }
    }

    fun installZip(url: String) {
        var res = ""
        runProgress("Installing from zip", { res = Py.call("install_zip_url", url) }) { if (res.isNotEmpty()) showMessages("Installation", res) }
    }

    fun installZipFile(path: String) {
        var res = ""
        runProgress("Installing from zip", { res = Py.call("install_zip_file", path) }) { if (res.isNotEmpty()) showMessages("Installation", res) }
    }

    fun resolveAndPlay(url: String, title: String) {
        if (!url.startsWith("plugin://")) {
            startPlayer(url, title, emptyList(), "")
            return
        }
        AddonHistory.add(SItem(title.ifEmpty { url }, "plugin", url))
        var res: org.json.JSONObject? = null
        runBusy("Preparing stream…", { res = org.json.JSONObject(Py.call("run", url)) }) {
            val r = res
            if (r != null) playResolved(r, title)
        }
    }

    fun playResolved(r: org.json.JSONObject, title: String) {
        val resolved = if (r.isNull("resolved")) null else r.getString("resolved")
        val redirect = if (r.isNull("redirect")) null else r.getString("redirect")
        val err = if (r.isNull("error")) "" else r.getString("error")
        if (resolved != null) {
            val subs = ArrayList<String>()
            val sa = r.getJSONArray("subs")
            for (i in 0 until sa.length()) subs.add(sa.getString(i))
            startPlayer(resolved, title, subs, r.optString("headers", ""))
        } else if (redirect != null) {
            push(pluginScreen(this, redirect, title.ifEmpty { "Addons" }))
        } else {
            overlay.showMessage("Cannot play", if (err.isNotEmpty()) err else "The addon returned no video link.")
        }
    }

    /** Ask the add-on for the real video link, then download it in the background. */
    fun downloadPlugin(url: String, title: String) {
        var res: org.json.JSONObject? = null
        runBusy("Getting video link…", { res = org.json.JSONObject(Py.call("run", url)) }) {
            val r = res ?: return@runBusy
            val resolved = if (r.isNull("resolved")) null else r.getString("resolved")
            if (resolved == null) {
                val err = if (r.isNull("error")) "" else r.getString("error")
                overlay.showMessage("Cannot download", err.ifEmpty { "The add-on did not return a video link (it may be a folder or need playing first)." }, "OK", true)
                return@runBusy
            }
            var link = resolved
            var hdr = r.optString("headers", "")
            if (link.contains("|")) {
                hdr = link.substringAfter('|')
                link = link.substringBefore('|')
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4720)
            overlay.showMessage("Download started", Downloads.addHttp(this, title.ifEmpty { "video" }, link, hdr))
        }
    }

    fun startPlayer(url: String, title: String, subs: List<String>, headers: String) {
        val full = if (headers.isNotEmpty() && !url.contains("|")) "$url|$headers" else url
        val i = Intent(this, PlayerActivity::class.java)
        i.putStringArrayListExtra("paths", arrayListOf(full))
        i.putExtra("index", 0)
        i.putExtra("title", title)
        i.putStringArrayListExtra("subs", ArrayList(subs))
        startActivity(i)
    }
}
