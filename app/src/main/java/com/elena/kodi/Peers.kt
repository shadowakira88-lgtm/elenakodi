package com.elena.kodi

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/** A phone paired in Elena Explorer (or by pairing code here). */
class Peer(val id: String, val name: String, val token: String, val fp: String, val addrs: List<String>, val fromExplorer: Boolean)

class PeerEntry(val name: String, val path: String, val dir: Boolean, val size: Long)

/**
 * Plays videos from phones paired in Elena Explorer. Talks to the Explorer file server (HTTPS with the
 * certificate pinned by the pairing code, X-Token header) and serves the bytes to the player through a
 * small local HTTP proxy with Range support.
 */
object Peers {
    private const val EXPLORER_URI = "content://com.elena.explorer.peers"
    private const val DEFAULT_PORT = 8890
    private val good = ConcurrentHashMap<String, String>()
    private val factories = ConcurrentHashMap<String, SSLSocketFactory>()
    private val pool = Executors.newCachedThreadPool()
    var lastExplorerError: String? = null

    private fun parseList(raw: String, fromExplorer: Boolean): List<Peer> {
        val out = ArrayList<Peer>()
        try {
            val a = JSONArray(raw)
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val ad = o.optJSONArray("a") ?: JSONArray()
                out.add(
                    Peer(
                        o.getString("id"), o.optString("n", "Device"), o.getString("t"), o.getString("f"),
                        (0 until ad.length()).map { ad.getString(it) }, fromExplorer
                    )
                )
            }
        } catch (e: Exception) {
        }
        return out
    }

    fun explorerInstalled(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo("com.elena.explorer", 0)
        true
    } catch (e: Exception) {
        false
    }

    private fun fromExplorer(ctx: Context): List<Peer> {
        lastExplorerError = null
        return try {
            ctx.contentResolver.query(Uri.parse(EXPLORER_URI), null, null, null, null)?.use { c ->
                if (c.moveToFirst()) parseList(c.getString(0) ?: "[]", true) else emptyList()
            } ?: run {
                lastExplorerError = "Elena Explorer is not installed or needs an update."
                emptyList()
            }
        } catch (e: SecurityException) {
            lastExplorerError = "Elena Explorer refused access (reinstall/update both apps)."
            emptyList()
        } catch (e: Exception) {
            lastExplorerError = "Could not read Elena Explorer: ${e.message}"
            emptyList()
        }
    }

    private fun own(): List<Peer> = parseList(Prefs.sp.getString("peers_manual", "[]") ?: "[]", false)

    fun all(ctx: Context): List<Peer> {
        val ex = fromExplorer(ctx)
        val mine = own().filter { m -> ex.none { it.id == m.id } }
        return ex + mine
    }

    fun find(ctx: Context, id: String): Peer? = all(ctx).firstOrNull { it.id == id }

    /** Pairing code from Elena Explorer ("My pairing code"): ELX1-<base64 json>. */
    fun addCode(code: String): String? {
        return try {
            val s = code.filter { !it.isWhitespace() }.removePrefix("ELX1-")
            val j = JSONObject(String(Base64.decode(s, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)))
            val a = JSONArray(Prefs.sp.getString("peers_manual", "[]") ?: "[]")
            val out = JSONArray()
            for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") != j.getString("id")) out.put(a.getJSONObject(i))
            out.put(
                JSONObject().put("id", j.getString("id")).put("n", j.optString("n", "Device")).put("t", j.getString("t"))
                    .put("f", j.getString("f")).put("a", j.optJSONArray("a") ?: JSONArray())
            )
            Prefs.sp.edit().putString("peers_manual", out.toString()).apply()
            null
        } catch (e: Exception) {
            "That is not a valid Elena Explorer pairing code."
        }
    }

    fun removeOwn(id: String) {
        val a = JSONArray(Prefs.sp.getString("peers_manual", "[]") ?: "[]")
        val out = JSONArray()
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") != id) out.put(a.getJSONObject(i))
        Prefs.sp.edit().putString("peers_manual", out.toString()).apply()
    }

    private fun sha256Hex(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun factory(p: Peer): SSLSocketFactory = factories.getOrPut(p.fp) {
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) = throw CertificateException("no")
            override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {
                val c = chain?.firstOrNull() ?: throw CertificateException("empty chain")
                if (!sha256Hex(c.encoded).equals(p.fp, true)) throw CertificateException("Certificate does not match the paired device")
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf(tm), SecureRandom())
        ctx.socketFactory
    }

    private fun hostPort(hp: String): Pair<String, Int> {
        val i = hp.lastIndexOf(':')
        return if (i < 0) hp to DEFAULT_PORT else hp.substring(0, i) to (hp.substring(i + 1).toIntOrNull() ?: DEFAULT_PORT)
    }

    private fun open(p: Peer, base: String, ep: String, params: List<Pair<String, String>>, timeout: Int, range: String? = null): HttpsURLConnection {
        val (h, port) = hostPort(base)
        val q = params.joinToString("&") { it.first + "=" + URLEncoder.encode(it.second, "UTF-8") }
        val c = URL("https", h, port, "/api/$ep" + if (q.isNotEmpty()) "?$q" else "").openConnection() as HttpsURLConnection
        c.sslSocketFactory = factory(p)
        c.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
        c.connectTimeout = timeout
        c.readTimeout = if (ep == "get") 60000 else 15000
        c.setRequestProperty("X-Token", p.token)
        if (range != null) c.setRequestProperty("Range", range)
        return c
    }

    /** Finds an address that answers (all tried at once). */
    fun base(p: Peer, force: Boolean = false): String {
        if (!force) good[p.id]?.let { return it }
        if (p.addrs.isEmpty()) throw Exception("${p.name} has no known address. Open Elena Explorer on both phones.")
        val tasks = p.addrs.map { a ->
            java.util.concurrent.Callable {
                val c = open(p, a, "info", emptyList(), 3000)
                try {
                    if (c.responseCode == 401) throw Exception("Access denied: pair the devices again in Elena Explorer")
                    if (c.responseCode != 200) throw Exception("HTTP ${c.responseCode}")
                    c.inputStream.readBytes()
                    a
                } finally {
                    c.disconnect()
                }
            }
        }
        val a = try {
            pool.invokeAny(tasks, 12, TimeUnit.SECONDS)
        } catch (e: Exception) {
            val m = (e.cause ?: e).message ?: "no answer"
            throw Exception("Cannot reach ${p.name} ($m).\nOn ${p.name}: open Elena Explorer and turn sharing ON. Both phones should be on the same Wi-Fi, or port forwarding must be set up.")
        }
        good[p.id] = a
        return a
    }

    private fun getJson(p: Peer, ep: String, params: List<Pair<String, String>>): JSONObject {
        for (attempt in 0..1) {
            val b = base(p, attempt == 1)
            try {
                val c = open(p, b, ep, params, 6000)
                try {
                    val code = c.responseCode
                    val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.readBytes()?.toString(Charsets.UTF_8) ?: "{}"
                    if (code == 401) throw IllegalStateException("Access denied: pair the devices again in Elena Explorer")
                    if (code !in 200..299) throw IllegalStateException(try {
                        JSONObject(txt).optString("error", "HTTP $code")
                    } catch (e: Exception) {
                        "HTTP $code"
                    })
                    return JSONObject(txt)
                } finally {
                    c.disconnect()
                }
            } catch (e: IllegalStateException) {
                throw Exception(e.message)
            } catch (e: Exception) {
                good.remove(p.id)
                if (attempt == 1) throw Exception("Connection to ${p.name} failed: ${e.message}")
            }
        }
        throw Exception("Connection failed")
    }

    fun roots(p: Peer): List<PeerEntry> {
        val a = getJson(p, "info", emptyList()).optJSONArray("roots") ?: return emptyList()
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            PeerEntry(o.getString("l"), o.getString("p"), true, o.optLong("t"))
        }
    }

    fun list(p: Peer, path: String): List<PeerEntry> {
        val a = getJson(p, "list", listOf("path" to path)).getJSONArray("entries")
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            val n = o.getString("n")
            PeerEntry(n, path.trimEnd('/') + "/" + n, o.getBoolean("d"), o.optLong("s"))
        }
    }

    // ------------------------------------------------------------ local proxy for the player

    private var server: ServerSocket? = null

    @Synchronized
    private fun port(): Int {
        server?.let { if (!it.isClosed) return it.localPort }
        val s = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        server = s
        Thread {
            while (!s.isClosed) {
                val sock = try {
                    s.accept()
                } catch (e: Exception) {
                    break
                }
                pool.execute { serve(sock) }
            }
        }.also { it.isDaemon = true }.start()
        return s.localPort
    }

    @Volatile private var ctxRef: Context? = null

    /** URL the player can open for a file on a paired device. */
    fun streamUrl(ctx: Context, p: Peer, path: String): String {
        ctxRef = ctx.applicationContext
        val name = path.substringAfterLast('/')
        return "http://127.0.0.1:${port()}/f/${Uri.encode(p.id)}/${Uri.encode(name)}?path=" + URLEncoder.encode(path, "UTF-8")
    }

    private fun serve(sock: Socket) {
        sock.use { so ->
            try {
                so.soTimeout = 60000
                val inp = so.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val req = inp.readLine() ?: return
                var range: String? = null
                while (true) {
                    val l = inp.readLine() ?: break
                    if (l.isEmpty()) break
                    if (l.lowercase().startsWith("range:")) range = l.substringAfter(':').trim()
                }
                val target = req.split(" ").getOrNull(1) ?: return
                val u = Uri.parse("http://x$target")
                val id = u.pathSegments.getOrNull(1) ?: return
                val path = u.getQueryParameter("path") ?: return
                val ctx = ctxRef ?: return
                val p = find(ctx, id) ?: return
                var c: HttpsURLConnection? = null
                for (attempt in 0..1) {
                    try {
                        val cc = open(p, base(p, attempt == 1), "get", listOf("path" to path), 6000, range)
                        cc.responseCode
                        c = cc
                        break
                    } catch (e: Exception) {
                        good.remove(p.id)
                        if (attempt == 1) throw e
                    }
                }
                val cn = c ?: return
                val code = cn.responseCode
                val out = so.getOutputStream()
                val sb = StringBuilder()
                sb.append("HTTP/1.1 $code ${if (code == 206) "Partial Content" else if (code == 200) "OK" else "Error"}\r\n")
                val ext = path.substringAfterLast('.', "").lowercase()
                val mime = when (ext) {
                    "mp4", "m4v" -> "video/mp4"
                    "mkv" -> "video/x-matroska"
                    "webm" -> "video/webm"
                    "avi" -> "video/x-msvideo"
                    "ts", "m2ts", "mts" -> "video/mp2t"
                    "srt" -> "application/x-subrip"
                    "vtt" -> "text/vtt"
                    else -> "application/octet-stream"
                }
                sb.append("Content-Type: $mime\r\nAccept-Ranges: bytes\r\n")
                cn.getHeaderField("Content-Range")?.let { sb.append("Content-Range: $it\r\n") }
                cn.getHeaderField("Content-Length")?.let { sb.append("Content-Length: $it\r\n") }
                sb.append("Connection: close\r\n\r\n")
                out.write(sb.toString().toByteArray())
                val src = if (code in 200..299) cn.inputStream else cn.errorStream
                src?.use { s ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = s.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
                out.flush()
                cn.disconnect()
            } catch (e: Exception) {
            }
        }
    }
}

private fun isVid(n: String) = n.substringAfterLast('.', "").lowercase() in Library.VIDEO_EXT
private fun isSub(n: String) = n.substringAfterLast('.', "").lowercase() in Library.SUB_EXT

fun playPeerFile(act: MainActivity, p: Peer, path: String, siblings: List<PeerEntry>?) {
    val name = path.substringAfterLast('/')
    var sibs = siblings
    var url = ""
    act.runBusy("Opening $name…", {
        if (sibs == null) sibs = try {
            Peers.list(p, path.substringBeforeLast('/'))
        } catch (e: Exception) {
            emptyList()
        }
        url = Peers.streamUrl(act, p, path)
    }) {
        val base = name.substringBeforeLast('.').lowercase()
        val subs = (sibs ?: emptyList()).filter { !it.dir && isSub(it.name) && it.name.lowercase().startsWith(base) }
            .map { Peers.streamUrl(act, p, it.path) }
        AddonHistory.add(SItem(name, "peerfile", "${p.id}|$path"))
        act.startPlayer(url, name.substringBeforeLast('.'), subs, "")
    }
}

fun peerFolderScreen(act: MainActivity, p: Peer, path: String?, title: String): ListScreen {
    var self: AsyncList? = null
    val s = AsyncList(act, title) {
        val out = ArrayList<Entry>()
        try {
            if (path == null) {
                for (r in Peers.roots(p)) {
                    out.add(Entry(r.name, r.path, save = SItem("${p.name}: ${r.name}", "peerdir", "${p.id}|${r.path}")) {
                        act.push(peerFolderScreen(act, p, r.path, r.name))
                    })
                }
            } else {
                val items = Peers.list(p, path).sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
                for (e in items) {
                    if (e.dir) {
                        if (e.name.startsWith(".")) continue
                        out.add(Entry(e.name, "Folder", save = SItem(e.name, "peerdir", "${p.id}|${e.path}")) {
                            act.push(peerFolderScreen(act, p, e.path, e.name))
                        })
                    } else if (isVid(e.name)) {
                        out.add(
                            Entry(
                                title = e.name.substringBeforeLast('.'),
                                sub = e.name,
                                right = Downloads.gb(e.size),
                                save = SItem(e.name.substringBeforeLast('.'), "peerfile", "${p.id}|${e.path}")
                            ) { playPeerFile(act, p, e.path, items) }
                        )
                    }
                }
                if (out.isEmpty()) out.add(Entry("No videos or folders here", path) {})
            }
        } catch (e: Exception) {
            out.add(Entry("Cannot open ${p.name}", e.message ?: e.toString()) {
                act.overlay.showMessage(p.name, e.message ?: e.toString(), "OK", true)
            })
            out.add(Entry("Try again", "") { self?.refresh() })
        }
        out
    }
    self = s
    if (path != null) s.saveHere = SItem(title, "peerdir", "${p.id}|$path")
    return s
}

fun pairedDevicesScreen(act: MainActivity): ListScreen {
    var self: AsyncList? = null
    val s = AsyncList(act, "Paired devices") {
        val out = ArrayList<Entry>()
        val list = Peers.all(act)
        for (p in list) {
            out.add(
                Entry(
                    title = p.name,
                    sub = if (p.fromExplorer) "Paired in Elena Explorer" else "Added with pairing code",
                    menu = {
                        val l = ArrayList<Pair<String, () -> Unit>>()
                        l.add("Open" to { act.push(peerFolderScreen(act, p, null, p.name)) })
                        if (!p.fromExplorer) l.add("Remove" to {
                            Peers.removeOwn(p.id)
                            self?.refresh()
                        })
                        l
                    }
                ) { act.push(peerFolderScreen(act, p, null, p.name)) }
            )
        }
        if (list.isEmpty()) {
            val why = when {
                !Peers.explorerInstalled(act) -> "Elena Explorer is not installed on this phone. Install it and pair, or add a pairing code below."
                Peers.lastExplorerError != null -> Peers.lastExplorerError!!
                else -> "No devices paired yet. Pair them in Elena Explorer (Add device), then come back."
            }
            out.add(Entry("No paired devices", why) {})
        }
        out.add(Entry("+ Add device with pairing code", "Paste the code from Elena Explorer → My pairing code on the other phone") {
            act.promptText("Elena Explorer pairing code", "") { c ->
                val err = Peers.addCode(c)
                if (err != null) act.overlay.showMessage("Pairing", err) else self?.refresh()
            }
        })
        out.add(Entry("+ Paste pairing code from clipboard", "Copy the code first (Elena Explorer → My pairing code → Copy code)") {
            val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val t = cm.primaryClip?.getItemAt(0)?.coerceToText(act)?.toString() ?: ""
            val err = Peers.addCode(t)
            if (err != null) act.overlay.showMessage("Pairing", err) else self?.refresh()
        })
        out
    }
    self = s
    return s
}

fun openPeerSaved(act: MainActivity, i: SItem) {
    val id = i.data.substringBefore('|')
    val path = i.data.substringAfter('|')
    var p: Peer? = null
    act.runBusy("Looking for device…", { p = Peers.find(act, id) }) {
        val pp = p
        if (pp == null) act.overlay.showMessage("Device not found", "This device is no longer paired.")
        else if (i.kind == "peerdir") act.push(peerFolderScreen(act, pp, path, i.title))
        else playPeerFile(act, pp, path, null)
    }
}
