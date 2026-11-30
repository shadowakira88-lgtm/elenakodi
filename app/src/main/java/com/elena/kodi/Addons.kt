package com.elena.kodi

import android.app.AlertDialog
import android.content.Intent
import android.widget.EditText
import android.widget.Toast
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference

/** Jambatan ke Python (hos addon Kodi). */
object Py {
    @Volatile var act: MainActivity? = null
    private var host: PyObject? = null

    @Synchronized
    private fun host(): PyObject {
        val a = act ?: throw IllegalStateException("Tiada skrin aktif")
        if (!Python.isStarted()) Python.start(AndroidPlatform(a.applicationContext))
        val h = host ?: Python.getInstance().getModule("ekhost").also {
            it.callAttr("init", File(a.filesDir, "kodi").absolutePath)
            host = it
        }
        h.callAttr("set_ui", PyUi())
        return h
    }

    fun call(fn: String, vararg args: Any?): String = host().callAttr(fn, *args).toString()
}

/** Dialog yang dipanggil dari Python (disekat sehingga pengguna jawab). */
class PyUi {
    private fun a(): MainActivity = Py.act!!

    private fun <T> onUi(block: ((T) -> Unit) -> Unit): T? {
        val latch = CountDownLatch(1)
        val ref = AtomicReference<T?>()
        a().ui.post {
            block { v ->
                ref.set(v)
                latch.countDown()
            }
        }
        latch.await()
        return ref.get()
    }

    fun select(title: String, itemsJson: String): Int {
        val arr = JSONArray(itemsJson)
        val labels = (0 until arr.length()).map { arr.getString(it) }
        return onUi<Int> { done ->
            a().overlay.showChoice(title, labels, -1, { done(-1) }) { i -> done(i) }
        } ?: -1
    }

    fun input(title: String, default: String): String {
        return onUi<String> { done ->
            val et = EditText(a())
            et.setText(default)
            et.setSingleLine()
            AlertDialog.Builder(a()).setTitle(title).setView(et)
                .setPositiveButton("OK") { _, _ -> done(et.text.toString()) }
                .setNegativeButton("Batal") { _, _ -> done("\u0000cancel") }
                .setOnCancelListener { done("\u0000cancel") }
                .show()
        } ?: "\u0000cancel"
    }

    fun yesno(title: String, msg: String): Boolean {
        return onUi<Boolean> { done ->
            AlertDialog.Builder(a()).setTitle(title).setMessage(msg)
                .setPositiveButton("Ya") { _, _ -> done(true) }
                .setNegativeButton("Tidak") { _, _ -> done(false) }
                .setOnCancelListener { done(false) }
                .show()
        } ?: false
    }

    fun ok(title: String, msg: String) {
        onUi<Boolean> { done ->
            AlertDialog.Builder(a()).setTitle(title).setMessage(msg)
                .setPositiveButton("OK") { _, _ -> done(true) }
                .setOnCancelListener { done(true) }
                .show()
        }
    }

    fun notify(title: String, msg: String) {
        a().ui.post { Toast.makeText(a(), "$title: $msg", Toast.LENGTH_LONG).show() }
    }

    fun status(msg: String) {
        a().ui.post { a().statusUpdater?.invoke(msg) }
    }
}

class AsyncList(act: MainActivity, title: String, private val loader: () -> List<Entry>) :
    ListScreen(act, title, { emptyList() }) {
    private var data: List<Entry> = listOf(Entry("Memuat…", "Sila tunggu") {})
    private var started = false

    init {
        provider = { data }
    }

    override fun onShow() {
        super.onShow()
        if (!started) start()
    }

    private fun start() {
        started = true
        Thread {
            val r = try {
                loader()
            } catch (e: Exception) {
                listOf(Entry("Ralat", e.message ?: e.toString()) {})
            }
            act.ui.post {
                data = r
                reload()
            }
        }.start()
    }

    fun refresh() {
        data = listOf(Entry("Memuat…", "Sila tunggu") {})
        reload()
        start()
    }
}

fun addonsHome(act: MainActivity): ListScreen = ListScreen(act, "Addon") {
    listOf(
        Entry("Addon saya", "Addon yang sudah dipasang (buka, tetapan, buang)") { act.push(installedScreen(act)) },
        Entry("Pasang dari repo", "Pilih repo, kemudian pilih addon") { act.push(reposScreen(act)) },
        Entry("Tambah repo / pasang zip (URL)", "URL fail .zip repo atau addon Kodi") {
            act.promptText("URL zip repo / addon", "https://") { u -> act.installZip(u) }
        }
    )
}

fun installedScreen(act: MainActivity): AsyncList {
    lateinit var self: AsyncList
    self = AsyncList(act, "Addon saya") {
        val arr = JSONArray(Py.call("list_installed"))
        val out = ArrayList<Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val kind = o.getString("kind")
            if (kind == "module") continue
            val id = o.getString("id")
            val name = o.getString("name")
            out.add(Entry(name, "$id · v${o.getString("version")} · $kind", "") {
                val opts = ArrayList<String>()
                if (kind == "plugin") {
                    opts.add("Buka")
                    opts.add("Tetapan")
                }
                opts.add("Buang")
                act.overlay.showChoice(name, opts, 0) { n ->
                    when (opts[n]) {
                        "Buka" -> act.push(pluginScreen(act, "plugin://$id/", name))
                        "Tetapan" -> addonSettings(act, id, name)
                        else -> Thread {
                            Py.call("uninstall", id)
                            act.ui.post { self.refresh() }
                        }.start()
                    }
                }
            })
        }
        if (out.isEmpty()) out.add(Entry("Belum ada addon", "Guna Pasang dari repo atau pasang zip") {})
        out
    }
    return self
}

fun reposScreen(act: MainActivity): AsyncList = AsyncList(act, "Pasang dari repo") {
    val arr = JSONArray(Py.call("list_repos"))
    val out = ArrayList<Entry>()
    for (i in 0 until arr.length()) {
        val o = arr.getJSONObject(i)
        val id = o.getString("id")
        val name = o.getString("name")
        out.add(Entry(name, id) { act.push(repoAddonsScreen(act, id, name, "video")) })
    }
    out
}

fun repoAddonsScreen(act: MainActivity, repoId: String, repoName: String, mode: String): AsyncList =
    AsyncList(act, if (mode == "video") "$repoName · Video" else "$repoName · Semua") {
        val res = JSONObject(Py.call("list_repo_addons", repoId, mode))
        val out = ArrayList<Entry>()
        if (res.has("error")) {
            out.add(Entry("Ralat", res.getString("error")) {})
        } else {
            if (mode == "video") {
                out.add(Entry("Papar semua jenis addon", "Termasuk skrip & repo") {
                    act.push(repoAddonsScreen(act, repoId, repoName, "all"))
                })
            }
            val arr = res.getJSONArray("items")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.getString("id")
                val name = o.getString("name")
                out.add(Entry(name, "$id · v${o.getString("version")} " + o.optString("summary", "").take(60)) {
                    act.installAddon(id, name)
                })
            }
        }
        out
    }

fun pluginEntries(act: MainActivity, res: JSONObject): List<Entry> {
    val out = ArrayList<Entry>()
    val err = if (res.isNull("error")) "" else res.getString("error")
    val items = res.getJSONArray("items")
    val redirect = if (res.isNull("redirect")) null else res.getString("redirect")
    val resolved = if (res.isNull("resolved")) null else res.getString("resolved")
    if (err.isNotEmpty()) {
        val last = err.trim().lines().lastOrNull() ?: err
        out.add(Entry("Ralat addon", last) { act.overlay.showMessage("Ralat addon", err) })
    }
    if (resolved != null && items.length() == 0) {
        out.add(Entry("Main", resolved.take(80)) { act.playResolved(res, "") })
    }
    if (redirect != null && items.length() == 0) {
        out.add(Entry("Buka: " + redirect.take(60), "") { act.push(pluginScreen(act, redirect, "Addon")) })
    }
    for (i in 0 until items.length()) {
        val o = items.getJSONObject(i)
        val label = o.getString("label")
        val url = o.getString("url")
        val folder = o.getBoolean("folder")
        val thumb = o.optString("thumb", "")
        out.add(
            Entry(
                label.replace(Regex("\\[/?[A-Za-z]+[^\\]]*\\]"), ""),
                o.optString("plot", "").take(90), "",
                if (thumb.isNotEmpty()) "img:$thumb" else null, 0f
            ) {
                if (folder) act.push(pluginScreen(act, url, label)) else act.resolveAndPlay(url, label)
            }
        )
    }
    if (out.isEmpty()) out.add(Entry("(kosong)", "Addon tidak memulangkan apa-apa") {})
    return out
}

fun pluginScreen(act: MainActivity, url: String, title: String): AsyncList =
    AsyncList(act, title.replace(Regex("\\[/?[A-Za-z]+[^\\]]*\\]"), "")) {
        pluginEntries(act, JSONObject(Py.call("run", url)))
    }

fun addonSettings(act: MainActivity, id: String, name: String) {
    Thread {
        try {
            val arr = JSONArray(Py.call("get_settings", id))
            act.ui.post {
                if (arr.length() == 0) {
                    act.overlay.showMessage("Tetapan $name", "Addon ini tiada tetapan.")
                    return@post
                }
                val cur = HashMap<String, String>()
                val items = ArrayList<SettingItem>()
                fun save(k: String, v: String) {
                    cur[k] = v
                    Thread { Py.call("set_setting", id, k, v) }.start()
                }
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val key = o.getString("id")
                    val label = o.getString("label")
                    cur[key] = o.getString("value")
                    when (o.getString("type")) {
                        "bool" -> items.add(toggleItem(label, { cur[key] == "true" }, { save(key, it.toString()) }))
                        "select" -> {
                            val vs = o.getJSONArray("values")
                            val ls = o.getJSONArray("labels")
                            val values = (0 until vs.length()).map { vs.getString(it) }
                            val labels = (0 until ls.length()).map { ls.getString(it) }
                            items.add(
                                choiceItem(label, labels, { values.indexOf(cur[key]).coerceAtLeast(0) }, { save(key, values[it]) })
                            )
                        }
                        else -> items.add(
                            SettingItem(label, { cur[key] ?: "" }, { d ->
                                if (d == 0) {
                                    act.promptText(label, cur[key] ?: "") { v ->
                                        save(key, v)
                                        addonSettings(act, id, name)
                                    }
                                }
                            })
                        )
                    }
                }
                act.overlay.showSettings("Tetapan $name", items)
            }
        } catch (e: Exception) {
            act.ui.post { act.overlay.showMessage("Ralat", e.message ?: e.toString()) }
        }
    }.start()
}
