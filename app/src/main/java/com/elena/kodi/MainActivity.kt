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
    private var swallowUp = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        Py.act = this
        goImmersive(this)
        vrc = VrContainer(this)
        vrc.setBackgroundColor(Color.BLACK)
        frame = FrameLayout(this)
        host = FrameLayout(this)
        frame.addView(host, FrameLayout.LayoutParams(MATCH, MATCH))
        vrc.addView(frame, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(vrc)
        overlay = Overlay(this, frame)
        applyPrefs()
        push(HomeScreen(this))
    }

    fun applyPrefs() {
        vrc.configure(Prefs.vr, Prefs.vrUi / 100f, Prefs.vrSep, Prefs.vrV)
    }

    fun current(): Screen? = stack.lastOrNull()

    fun push(s: Screen) {
        stack.lastOrNull()?.let {
            it.saved = host.findFocus()
            it.onHide()
            host.removeView(it.view)
        }
        stack.add(s)
        host.addView(s.view, FrameLayout.LayoutParams(MATCH, MATCH))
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
        if (e.keyCode == KeyEvent.KEYCODE_BUTTON_B) {
            if (e.action == KeyEvent.ACTION_UP) onBackPressed()
            return true
        }
        return super.dispatchKeyEvent(e)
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
        val et = EditText(this)
        et.setSingleLine()
        et.hint = "https://…"
        AlertDialog.Builder(this)
            .setTitle("Buka URL")
            .setView(et)
            .setPositiveButton("Main") { _, _ ->
                val u = et.text.toString().trim()
                if (u.isNotEmpty()) playPaths(listOf(u), 0)
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // ---------------------------------------------------------- kemas kini

    fun checkUpdate(interactive: Boolean, done: (() -> Unit)? = null) {
        Updater.check { info, err ->
            ui.post {
                if (info != null) {
                    offerUpdate(info)
                } else if (interactive) {
                    overlay.showMessage("Kemas kini", err ?: "Anda sudah guna versi terkini (v${BuildConfig.VERSION_NAME}).")
                }
                done?.invoke()
            }
        }
    }

    fun offerUpdate(info: Updater.Info) {
        overlay.showChoice("Kemas kini ${info.tag} tersedia", listOf("Muat turun & pasang", "Kemudian"), 0) { i ->
            if (i == 0) downloadAndInstall(info)
        }
    }

    private fun downloadAndInstall(info: Updater.Info) {
        val upd = overlay.showMessage("Memuat turun ${info.tag}", "0%", null)
        Updater.download(this, info, { pct -> ui.post { upd("Memuat turun… $pct%") } }) { file, err ->
            ui.post {
                overlay.dismiss()
                if (file == null) {
                    overlay.showMessage("Gagal", err ?: "Muat turun gagal")
                } else {
                    val msg = Updater.install(this, file)
                    if (msg != null) overlay.showMessage("Perlu kebenaran", msg)
                }
            }
        }
    }

    // ---------------------------------------------------------- addon Kodi

    fun promptText(title: String, default: String, cb: (String) -> Unit) {
        val et = EditText(this)
        et.setText(default)
        et.setSingleLine()
        AlertDialog.Builder(this).setTitle(title).setView(et)
            .setPositiveButton("OK") { _, _ ->
                val v = et.text.toString().trim()
                if (v.isNotEmpty()) cb(v)
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    fun runBusy(title: String, work: () -> Unit, done: () -> Unit = {}) {
        statusUpdater = overlay.showMessage(title, "Sila tunggu…", null)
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
                if (err != null) overlay.showMessage("Ralat", err)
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
        runBusy("Memasang $name", { res = Py.call("install", id) }) { if (res.isNotEmpty()) showMessages("Pemasangan", res) }
    }

    fun installZip(url: String) {
        var res = ""
        runBusy("Memasang dari zip", { res = Py.call("install_zip_url", url) }) { if (res.isNotEmpty()) showMessages("Pemasangan", res) }
    }

    fun resolveAndPlay(url: String, title: String) {
        if (!url.startsWith("plugin://")) {
            startPlayer(url, title, emptyList(), "")
            return
        }
        var res: org.json.JSONObject? = null
        runBusy("Menyediakan strim…", { res = org.json.JSONObject(Py.call("run", url)) }) {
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
            push(pluginScreen(this, redirect, title.ifEmpty { "Addon" }))
        } else {
            overlay.showMessage("Tidak dapat main", if (err.isNotEmpty()) err else "Addon tidak memberi pautan video.")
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
