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

    /** Last result per device of the online check (true = answers now). */
    val online = ConcurrentHashMap<String, Boolean>()

    fun checkOnline(act: android.app.Activity, ids: List<String>, cb: (String, Boolean) -> Unit) {
        val ctx = act.applicationContext
        for (id in ids) pool.execute {
            val p = try {
                find(ctx, id)
            } catch (e: Exception) {
                null
            }
            val ok = p != null && try {
                base(p, true)
                true
            } catch (e: Exception) {
                false
            }
            online[id] = ok
            act.runOnUiThread { cb(id, ok) }
        }
    }

    fun all(ctx: Context): List<Peer> {
        var ex = fromExplorer(ctx)
        // remember Elena Explorer's list: if it can't be read for a moment, saved folders still work
        if (ex.isNotEmpty()) {
            val a = JSONArray()
            for (p in ex) a.put(JSONObject().put("id", p.id).put("n", p.name).put("t", p.token).put("f", p.fp).put("a", JSONArray(p.addrs)))
            Prefs.sp.edit().putString("peers_cache", a.toString()).apply()
        } else if (lastExplorerError != null) {
            ex = parseList(Prefs.sp.getString("peers_cache", "[]") ?: "[]", true)
        }
        val mine = own().filter { m -> ex.none { it.id == m.id } }
        return ex + mine
    }

    fun find(ctx: Context, id: String): Peer? = all(ctx).firstOrNull { it.id == id }

    /** Text subtitles built into a video on that device (mp4 / mkv), as .srt texts. Needs a new Shadow Explorer there. */
    fun subs(p: Peer, path: String): JSONObject = getJson(p, "subs", listOf("path" to path))

    /** This phone's own device id in Shadow Explorer (how other paired devices know this phone); "" if unknown. */
    fun selfId(ctx: Context): String {
        try {
            ctx.contentResolver.query(Uri.parse(EXPLORER_URI), null, null, null, null)?.use { c ->
                val k = c.getColumnIndex("self")
                if (k >= 0 && c.moveToFirst()) {
                    val v = c.getString(k) ?: ""
                    if (v.isNotEmpty()) Prefs.sp.edit().putString("self_id", v).apply()
                }
            }
        } catch (e: Exception) {
        }
        return Prefs.sp.getString("self_id", "") ?: ""
    }

    /**
     * Asks a paired device to play the same video now (Shadow Explorer's /api/cast).
     * [from] is the device that has the file ("" = [path] is a web address, or a file on the target device itself).
     */
    fun cast(p: Peer, from: String, path: String, name: String, posMs: Long) {
        putJson(p, "cast", JSONObject().put("from", from).put("path", path).put("name", name).put("pos", posMs))
    }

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
        c.readTimeout = if (ep == "get") 60000 else if (ep == "subs") 180000 else 15000
        c.setRequestProperty("X-Token", p.token)
        if (range != null) c.setRequestProperty("Range", range)
        return c
    }

    private fun isLan(hp: String): Boolean {
        val h = hostPort(hp).first
        return h.startsWith("192.168.") || h.startsWith("10.") || h.startsWith("169.254.") ||
            Regex("^172\\.(1[6-9]|2[0-9]|3[01])\\.").containsMatchIn(h) || h.endsWith(".local")
    }

    private fun race(p: Peer, addrs: List<String>, secs: Long): String? {
        if (addrs.isEmpty()) return null
        val tasks = addrs.map { a ->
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
        return try {
            pool.invokeAny(tasks, secs, TimeUnit.SECONDS)
        } catch (e: Exception) {
            lastRaceError = (e.cause ?: e).message ?: "no answer"
            null
        }
    }

    @Volatile private var lastRaceError = ""

    /**
     * Finds an address that answers. Same-Wi-Fi (LAN) addresses are tried first: going out through the
     * router's public address and back in is much slower and makes the video stutter.
     */
    fun base(p: Peer, force: Boolean = false): String {
        if (!force) good[p.id]?.let { return it }
        if (p.addrs.isEmpty()) throw Exception("${p.name} has no known address. Open Elena Explorer on both phones.")
        val lan = p.addrs.filter { isLan(it) }
        val a = race(p, lan, 5) ?: race(p, p.addrs.filter { !isLan(it) }, 10)
            ?: throw Exception("Cannot reach ${p.name} ($lastRaceError).\nOn ${p.name}: open Elena Explorer and turn sharing ON. Both devices should be on the same Wi-Fi, or port forwarding must be set up.")
        good[p.id] = a
        return a
    }

    fun usingLan(p: Peer): Boolean? = good[p.id]?.let { isLan(it) }

    /** Reads up to 40 MB (max 15 s) of a file and returns Mbit/s. */
    fun speedTest(p: Peer, path: String): Double {
        val c = open(p, base(p), "get", listOf("path" to path), 6000, "bytes=0-41943039")
        try {
            val ins = c.inputStream
            val buf = ByteArray(256 * 1024)
            val t0 = System.nanoTime()
            var total = 0L
            while (System.nanoTime() - t0 < 15_000_000_000L) {
                val n = ins.read(buf)
                if (n < 0) break
                total += n
            }
            val secs = (System.nanoTime() - t0) / 1e9
            return total * 8 / 1e6 / secs.coerceAtLeast(0.001)
        } finally {
            c.disconnect()
        }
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

    /** PUT with a JSON body, same TLS/token scheme as [getJson]. */
    private fun putJson(p: Peer, ep: String, body: JSONObject): JSONObject {
        for (attempt in 0..1) {
            val b = base(p, attempt == 1)
            try {
                val (h, port) = hostPort(b)
                val c = URL("https", h, port, "/api/$ep").openConnection() as HttpsURLConnection
                c.sslSocketFactory = factory(p)
                c.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                c.connectTimeout = 6000
                c.readTimeout = 15000
                c.setRequestProperty("X-Token", p.token)
                c.setRequestProperty("Content-Type", "application/json")
                c.requestMethod = "PUT"
                c.doOutput = true
                try {
                    c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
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

    /**
     * Asks a paired device (Shadow Explorer / ElenaKodi's "Shadow" pairing) to download a torrent itself,
     * mirroring Shadow Browser's remote download API (dl-add). [dir] is a folder on the PAIRED device.
     * Needs a Shadow Explorer new enough to understand `"kind":"torrent"` (ver 2+ with torrent support).
     */
    fun remoteDlAddTorrent(p: Peer, magnet: String, dir: String, title: String, fileIdx: Int = -1, subIdx: List<Int> = emptyList()): String {
        // no "name": the paired device saves the torrent's own file name (with the right extension)
        val body = JSONObject().put("url", magnet).put("dir", dir).put("title", title).put("kind", "torrent").put("fileIdx", fileIdx)
        if (subIdx.isNotEmpty()) body.put("subIdx", org.json.JSONArray(subIdx))
        val r = putJson(p, "dl-add", body)
        return r.optString("id")
    }

    /** The remote downloader's job list on that device (dl-list). */
    fun dlList(p: Peer): List<JSONObject> {
        val a = getJson(p, "dl-list", emptyList()).optJSONArray("jobs") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }
    }

    /** ep = dl-pause, dl-resume or dl-cancel. */
    fun dlAction(p: Peer, ep: String, id: String) {
        getJson(p, ep, listOf("id" to id))
    }

    /** A small file (a subtitle) from a paired device, whole. */
    fun fetchBytes(p: Peer, path: String, max: Int = 5_000_000): ByteArray {
        val c = open(p, base(p), "get", listOf("path" to path), 8000)
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            val buf = java.io.ByteArrayOutputStream()
            c.inputStream.use { ins ->
                val b = ByteArray(16384)
                while (true) {
                    val n = ins.read(b)
                    if (n < 0) break
                    buf.write(b, 0, n)
                    if (buf.size() > max) throw java.io.IOException("File is too big for a subtitle")
                }
            }
            return buf.toByteArray()
        } finally {
            c.disconnect()
        }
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

    /** Small preview picture of a file on a paired device (made by that device). */
    fun thumbUrl(ctx: Context, p: Peer, path: String): String {
        ctxRef = ctx.applicationContext
        return "http://127.0.0.1:${port()}/t/${Uri.encode(p.id)}/thumb.jpg?path=" + URLEncoder.encode(path, "UTF-8")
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
                        val cc = open(p, base(p, attempt == 1), if (u.pathSegments.getOrNull(0) == "t") "thumb" else "get", listOf("path" to path), 6000, range)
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

private fun peerCacheFile(act: MainActivity, key: String) =
    java.io.File(Storage.dataDir(act, "peercache"), Integer.toHexString(key.hashCode()) + ".json")

private fun savePeerCache(act: MainActivity, key: String, items: List<PeerEntry>) {
    try {
        val a = JSONArray()
        for (e in items) a.put(JSONObject().put("n", e.name).put("p", e.path).put("d", e.dir).put("s", e.size))
        peerCacheFile(act, key).writeText(a.toString())
    } catch (e: Exception) {
    }
}

private fun loadPeerCache(act: MainActivity, key: String): List<PeerEntry>? = try {
    val f = peerCacheFile(act, key)
    if (!f.exists()) null else {
        val a = JSONArray(f.readText())
        (0 until a.length()).map { val o = a.getJSONObject(it); PeerEntry(o.optString("n"), o.optString("p"), o.optBoolean("d"), o.optLong("s")) }
    }
} catch (e: Exception) {
    null
}

fun peerFolderScreen(act: MainActivity, p: Peer, path: String?, title: String, tv: Boolean = false, season: Int? = null): ListScreen {
    var self: AsyncList? = null
    val dirKey = "peer:${p.id}|${path ?: ""}"
    fun setContent() {
        act.push(SetContentScreen(act, dirKey, title, tv) { self?.refresh() })
    }
    fun imgu(u: String?): String? = u?.takeIf { it.startsWith("http") }?.let { "img:$it" }
    val s = AsyncList(act, title) {
        val out = ArrayList<Entry>()
        var offline = false
        try {
            if (path == null) {
                for (r in Peers.roots(p)) {
                    out.add(Entry(r.name, r.path, save = SItem("${p.name}: ${r.name}", "peerdir", "${p.id}|${r.path}")) {
                        act.push(peerFolderScreen(act, p, r.path, r.name))
                    })
                }
            } else {
                var items: List<PeerEntry>
                try {
                    items = Peers.list(p, path)
                    savePeerCache(act, dirKey, items)
                } catch (e: Exception) {
                    val c = loadPeerCache(act, dirKey) ?: throw e
                    items = c
                    offline = true
                }
                items = items.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
                LibScan.load(act)
                val setting = LibScan.dirSetting(act, dirKey)
                val useTv = setting?.first == "tv"
                val vids = items.filter { !it.dir && isVid(it.name) }
                val vidKeys = vids.map { "peer:${p.id}|${it.path}" to it.name }
                // TV shows the Kodi way: the folder is the show; season and episode come from the file names
                // (S01E02, 1x02, "Ep 5", a number) and from "Season N" folders below the show folder.
                val ownName = path.trimEnd('/').substringAfterLast('/').ifEmpty { title }
                val rootKey = LibScan.dirSettingKey(act, dirKey) ?: dirKey
                val rel = dirKey.removePrefix(rootKey.trimEnd('/')).trim('/')
                val synthDir = if (rel.isEmpty()) "/x/$ownName" else "/x/R"
                val epOf: (String) -> Triple<String, Int, Int>? = { fname ->
                    LibScan.tvInfo(synthDir, File(synthDir + (if (rel.isEmpty()) "" else "/$rel") + "/" + fname))
                }
                if (setting != null && !offline && vids.isNotEmpty()) {
                    try {
                        LibScan.scanNames(act, dirKey, useTv, false, vidKeys, epOf)
                    } catch (e: Exception) {
                    }
                }
                val relookup: () -> Unit = {
                    act.overlay.showMessage("Library", "Looking up titles online…", null)
                    Thread {
                        try {
                            LibScan.scanNames(act, dirKey, useTv, true, vidKeys, epOf)
                        } catch (e: Exception) {
                        }
                        act.ui.post {
                            act.overlay.dismiss()
                            self?.refresh()
                        }
                    }.start()
                }
                if (offline) out.add(Entry("${p.name} is offline", "Showing the list saved last time. Playing needs the device online.") {})

                class VRow(val e: PeerEntry, val mt: LibScan.Match?, val m: JSONObject?)
                val rows = ArrayList<VRow>()
                for (e in items) {
                    if (e.dir) {
                        if (season != null || e.name.startsWith(".")) continue
                        out.add(
                            Entry(
                                e.name, "Folder", ref = if (setting == null) MetaRef(e.name, tv, null, true, null) else null,
                                save = SItem(e.name, "peerdir", "${p.id}|${e.path}"),
                                pinKey = "peer:${p.id}|${e.path}",
                                menu = {
                                    val l = ArrayList<Pair<String, () -> Unit>>()
                                    l.add("Open" to { act.push(peerFolderScreen(act, p, e.path, e.name, tv)) })
                                    l.add("Set content (information provider)" to {
                                        act.push(SetContentScreen(act, "peer:${p.id}|${e.path}", e.name, tv) { self?.refresh() })
                                    })
                                    if (setting == null) {
                                        val fref = MetaRef(e.name, tv, null, true, null)
                                        val fq = Meta.clean(e.name).first
                                        l.add("Search this show online (wrong show?)" to {
                                            metaFolderFix(act, fref, fq, Providers.defaultId, false) { self?.refresh() }
                                        })
                                        l.add("Set content for this video only" to {
                                            metaFolderFix(act, fref, fq, Providers.defaultId, true) { self?.refresh() }
                                        })
                                    }
                                    l.addAll(pinMenu(act, "peer:${p.id}|${e.path}", Meta.clean(e.name).first, tv) { self?.refresh() })
                                    l
                                }
                            ) { act.push(peerFolderScreen(act, p, e.path, e.name, tv)) }
                        )
                    } else if (isVid(e.name)) {
                        val mt = if (setting != null) LibScan.match("peer:${p.id}|${e.path}") else null
                        val m = if (mt != null && mt.id.isNotEmpty()) LibScan.cachedMeta(act, mt.type, mt.id) else null
                        rows.add(VRow(e, mt, m))
                    }
                }

                fun isSeries(r: VRow): Boolean = r.mt != null && r.mt.type == "series" && r.mt.id.isNotEmpty()
                val seriesRows = if (useTv) rows.filter { isSeries(it) } else emptyList()
                val seasons = seriesRows.map { it.mt!!.s }.distinct().sorted()
                val grouped = season == null && seasons.size > 1
                val shown = when {
                    season != null -> rows.filter { isSeries(it) && it.mt!!.s == season }
                    grouped -> rows.filter { !isSeries(it) }
                    else -> rows
                }.sortedWith(compareBy<VRow>({ if (isSeries(it)) 0 else 1 }, { it.mt?.s ?: 0 }, { it.mt?.e ?: 0 }, { it.e.name.lowercase() }))

                val showQuery = Meta.clean(ownName).first
                fun searchShow(q: String) {
                    libFixMatch(act, "series", q, LibScan.providerFor(act, dirKey)) { self?.refresh() }
                }

                // several seasons: Season 1, Season 2… first, the episodes are one level down
                if (grouped) {
                    for (sn in seasons) {
                        val srows = seriesRows.filter { it.mt!!.s == sn }
                        val m0 = srows.firstOrNull { it.m != null }?.m
                        val sTitle = if (sn == 0) "Specials" else "Season $sn"
                        val q0 = srows.first().mt!!.query.ifEmpty { showQuery }
                        out.add(
                            Entry(
                                title = sTitle,
                                sub = "${srows.size} episodes" + (m0?.optString("name")?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""),
                                thumb = imgu(m0?.optString("background")) ?: imgu(m0?.optString("poster")),
                                poster = imgu(m0?.optString("poster")),
                                fanart = imgu(m0?.optString("background")),
                                plot = m0?.optString("description") ?: "",
                                menu = {
                                    listOf(
                                        "Open" to { act.push(peerFolderScreen(act, p, path, "$title – $sTitle", tv, sn)) },
                                        "Search this show online (wrong show?)" to { searchShow(q0) },
                                        "Update library (look up everything again)" to { relookup() }
                                    )
                                }
                            ) { act.push(peerFolderScreen(act, p, path, "$title – $sTitle", tv, sn)) }
                        )
                    }
                }

                for (r in shown) {
                    val e = r.e
                    val mt = r.mt
                    val m = r.m
                    // a TV episode that was found online: "2. Episode title", the show and SxxEyy in the second line
                    val isEp = mt != null && mt.type == "series" && mt.id.isNotEmpty() && m != null && mt.e > 0
                    val epObj = if (isEp) LibScan.episode(m!!, mt!!.s, mt.e) else null
                    val epTitle = epObj?.optString("name")?.ifEmpty { null } ?: epObj?.optString("title")?.ifEmpty { null }
                    val nm: String
                    val subText: String
                    if (isEp) {
                        nm = "${mt!!.e}. " + (epTitle ?: "Episode ${mt.e}")
                        subText = m!!.optString("name") + " · S%02dE%02d".format(mt.s, mt.e) +
                            (epObj?.optString("released")?.take(10)?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "")
                    } else {
                        val epTag = if (mt != null && mt.type == "series" && mt.s > 0) " S%02dE%02d".format(mt.s, mt.e) else ""
                        nm = (m?.let { it.optString("name") + (it.optString("releaseInfo").take(4).takeIf { y -> y.isNotEmpty() }?.let { y -> " ($y)" } ?: "") }
                            ?: e.name.substringBeforeLast('.')) + epTag
                        subText = if (m != null) LibScan.infoLine(m) else e.name
                    }
                    val play: () -> Unit = {
                        if (offline) act.overlay.showMessage("Device offline", "${p.name} cannot be reached now, so this video cannot play yet.\nTurn it on / connect it to Wi-Fi and open this folder again.")
                        else playPeerFile(act, p, e.path, items)
                        Unit
                    }
                    out.add(
                        Entry(
                            title = nm,
                            sub = subText,
                            right = Downloads.gb(e.size),
                            thumb = imgu(epObj?.optString("thumbnail")) ?: imgu(m?.optString("background")) ?: imgu(m?.optString("poster")),
                            poster = imgu(epObj?.optString("thumbnail")) ?: imgu(m?.optString("poster")),
                            fanart = imgu(m?.optString("background")),
                            plot = epObj?.optString("overview")?.ifEmpty { null } ?: epObj?.optString("description")?.ifEmpty { null }
                                ?: m?.optString("description") ?: "",
                            ref = if (setting == null) MetaRef(e.name.substringBeforeLast('.'), tv, null, false, e.name) else null,
                            save = SItem(e.name.substringBeforeLast('.'), "peerfile", "${p.id}|${e.path}"),
                            pinKey = "peer:${p.id}|${e.path}",
                            menu = {
                                val l = ArrayList<Pair<String, () -> Unit>>()
                                l.add("Play" to play)
                                if (!offline) {
                                    l.add("Play with VLC (built-in)" to { EngineOnce.set(); playPeerFile(act, p, e.path, items) })
                                    l.add("Open with another installed app" to {
                                        var u = ""
                                        act.runBusy("Preparing…", { u = Peers.streamUrl(act, p, e.path) }) { openExternal(act, u, e.name) }
                                    })
                                }
                                l.add("Set content (information provider)" to { setContent() })
                                if (useTv && !offline) {
                                    l.add("Search this show online (wrong show?)" to { searchShow(mt?.query?.ifEmpty { null } ?: showQuery) })
                                    l.add("Update library (look up everything again)" to { relookup() })
                                }
                                l.add("Set content for this video only" to {
                                    libFixMatch(act, if (useTv) "series" else "movie", Meta.clean(e.name.substringBeforeLast('.')).first,
                                        LibScan.providerFor(act, dirKey), "peer:${p.id}|${e.path}") { self?.refresh() }
                                })
                                l.addAll(pinMenu(act, "peer:${p.id}|${e.path}", mt?.query?.ifEmpty { null } ?: Meta.clean(e.name.substringBeforeLast('.')).first, useTv) { self?.refresh() })
                                if (!offline) l.add("Test connection speed" to {
                                    var mbps = 0.0
                                    var err: String? = null
                                    act.runBusy("Testing speed (15 s)…", {
                                        try {
                                            mbps = Peers.speedTest(p, e.path)
                                        } catch (x: Exception) {
                                            err = x.message
                                        }
                                    }) {
                                        val lan = Peers.usingLan(p)
                                        val route = when (lan) {
                                            true -> "Route: same Wi-Fi (LAN)"
                                            false -> "Route: through the internet / router public IP (slow!)"
                                            else -> ""
                                        }
                                        act.overlay.showMessage(
                                            "Connection speed",
                                            err ?: (String.format("%.1f Mbit/s", mbps) + "\n$route\n\n" +
                                                "Smooth playback needs about:\n• 720p: 5 Mbit/s\n• 1080p: 10–20 Mbit/s\n• 4K / remux: 40–80 Mbit/s\n\n" +
                                                "If it is too low: put the device with the videos on 5 GHz Wi-Fi or a LAN cable, " +
                                                "keep it close to the router, and play a smaller file.")
                                        )
                                    }
                                })
                                l
                            }
                        ) { play() }
                    )
                }
                if (out.none { !it.title.endsWith("is offline") }) out.add(Entry("No videos or folders here", path) {})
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
    if (path != null && season == null) s.saveHere = SItem(title, "peerdir", "${p.id}|$path")
    s.enableDetail()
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

/** Hand a video to another installed player (VLC, MX Player, Just Player…). */
fun openExternal(act: android.app.Activity, pathOrUrl: String, title: String) {
    try {
        val clean = pathOrUrl.substringBefore('|')
        val uri = if (clean.startsWith("/")) {
            androidx.core.content.FileProvider.getUriForFile(act, act.packageName + ".fileprovider", File(clean))
        } else Uri.parse(clean)
        val i = android.content.Intent(android.content.Intent.ACTION_VIEW)
        i.setDataAndType(uri, "video/*")
        i.putExtra("title", title)
        i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        act.startActivity(android.content.Intent.createChooser(i, "Open video with"))
    } catch (e: Exception) {
        android.widget.Toast.makeText(act, "No other video player installed (try VLC from Play Store)", android.widget.Toast.LENGTH_LONG).show()
    }
}

/** Library folders that live on a paired device: stored as "peer:<deviceId>|<path>|<label>". */
object PeerDirs {
    fun make(p: Peer, path: String): String = "peer:${p.id}|$path|${p.name}"

    fun label(d: String): String {
        val parts = d.removePrefix("peer:").split('|')
        val path = parts.getOrElse(1) { "" }
        return path.trimEnd('/').substringAfterLast('/').ifEmpty { path }
    }

    fun peerId(d: String): String = d.removePrefix("peer:").substringBefore('|')

    fun open(act: MainActivity, d: String, label: String, tv: Boolean = false) {
        val parts = d.removePrefix("peer:").split('|')
        val id = parts.getOrElse(0) { "" }
        val path = parts.getOrElse(1) { "" }
        var p: Peer? = null
        act.runBusy("Connecting…", { p = Peers.find(act, id) }) {
            val pp = p
            if (pp == null) act.overlay.showMessage(
                "Device not found",
                (Peers.lastExplorerError ?: "This device is not in Elena Explorer's paired list.") +
                    "\n\nOpen Elena Explorer once (so it is running), check the device is still paired, then try again.",
                "OK", true
            )
            else act.push(peerFolderScreen(act, pp, path, label, tv))
        }
    }

    /** Folder chooser on a paired device, with "Use this folder" like the phone's own folders. */
    fun picker(act: MainActivity, p: Peer, path: String?, title: String, onPick: (String) -> Unit): ListScreen {
        return AsyncList(act, title) {
            val out = ArrayList<Entry>()
            try {
                if (path == null) {
                    for (r in Peers.roots(p)) out.add(Entry(r.name, r.path) {
                        act.push(picker(act, p, r.path, r.name, onPick))
                    })
                } else {
                    out.add(Entry("\u2714  Use this folder", "${p.name}: $path") { onPick(make(p, path)) })
                    for (e in Peers.list(p, path).filter { it.dir && !it.name.startsWith(".") }.sortedBy { it.name.lowercase() }) {
                        out.add(Entry(e.name) { act.push(picker(act, p, e.path, e.name, onPick)) })
                    }
                }
            } catch (e: Exception) {
                out.add(Entry("Cannot open ${p.name}", e.message ?: e.toString()) {})
            }
            out
        }
    }
}
