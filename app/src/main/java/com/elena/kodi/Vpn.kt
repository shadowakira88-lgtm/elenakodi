package com.elena.kodi

import android.content.Context
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import java.io.ByteArrayInputStream
import java.io.File

/**
 * WireGuard tunnel inside the app (works with Proton VPN WireGuard configs).
 * The tunnel is limited to this app only (IncludedApplications), so the rest of the phone is untouched.
 */
object Vpn {
    @Volatile var active: String? = null
    private var backend: GoBackend? = null

    private val tunnel = object : Tunnel {
        override fun getName(): String = "elena"
        override fun onStateChange(newState: Tunnel.State) {
            if (newState == Tunnel.State.DOWN) active = null
        }
    }

    fun dir(ctx: Context): File = File(ctx.filesDir, "vpn").also { it.mkdirs() }

    fun configs(ctx: Context): List<File> =
        dir(ctx).listFiles { f -> f.name.endsWith(".conf") }?.sortedBy { it.name.lowercase() } ?: emptyList()

    private fun scoped(text: String, pkg: String): String {
        val out = ArrayList<String>()
        var done = false
        for (line in text.lines()) {
            val l = line.trim().lowercase()
            if (l.startsWith("includedapplications") || l.startsWith("excludedapplications")) continue
            out.add(line)
            if (!done && l == "[interface]") {
                out.add("IncludedApplications = $pkg")
                done = true
            }
        }
        return out.joinToString("\n")
    }

    private fun parse(ctx: Context, text: String): Config =
        Config.parse(ByteArrayInputStream(scoped(text, ctx.packageName).toByteArray()))

    /** Returns an error message, or null when the config was saved. */
    fun save(ctx: Context, name: String, text: String): String? {
        return try {
            parse(ctx, text)
            val n = name.replace(Regex("[^A-Za-z0-9._-]"), "_").let { if (it.endsWith(".conf")) it else "$it.conf" }
            File(dir(ctx), n).writeText(text)
            null
        } catch (e: Exception) {
            "That is not a valid WireGuard config: ${e.message ?: e}"
        }
    }

    fun remove(ctx: Context, name: String) {
        if (active == name) disconnect(ctx)
        File(dir(ctx), name).delete()
    }

    /** Blocking. Returns an error message, or null when connected. */
    fun connect(ctx: Context, name: String): String? {
        return try {
            val cfg = parse(ctx, File(dir(ctx), name).readText())
            val b = backend ?: GoBackend(ctx.applicationContext).also { backend = it }
            b.setState(tunnel, Tunnel.State.UP, cfg)
            active = name
            Prefs.vpnLast = name
            null
        } catch (e: Exception) {
            "Could not connect: ${e.message ?: e}"
        }
    }

    /** Last measured latency per config file name (ms, -1 = unreachable). */
    val pings = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private fun endpoint(text: String): Pair<String, Int>? {
        for (line in text.lines()) {
            val t = line.trim()
            if (t.lowercase().startsWith("endpoint")) {
                val v = t.substringAfter('=').trim()
                val host = if (v.startsWith("[")) v.substringAfter('[').substringBefore(']') else v.substringBeforeLast(':')
                val port = v.substringAfterLast(':').toIntOrNull() ?: 51820
                return host to port
            }
        }
        return null
    }

    /** Round-trip time to the server (TCP connect to 443/80; ICMP/UDP ping is not allowed for normal apps). */
    fun ping(ctx: Context, name: String): Int {
        val ep = try {
            endpoint(File(dir(ctx), name).readText())
        } catch (e: Exception) {
            null
        } ?: return -1
        var best = -1
        for (port in listOf(443, 80)) {
            for (k in 0 until 2) {
                try {
                    val addr = java.net.InetAddress.getByName(ep.first)
                    val t0 = System.nanoTime()
                    java.net.Socket().use { it.connect(java.net.InetSocketAddress(addr, port), 2500) }
                    val ms = ((System.nanoTime() - t0) / 1_000_000).toInt()
                    if (best < 0 || ms < best) best = ms
                } catch (e: Exception) {
                }
            }
            if (best >= 0) break
        }
        pings[name] = best
        return best
    }

    /** Pings all configs in parallel; returns names sorted fastest first (unreachable last). */
    fun ranked(ctx: Context): List<String> {
        val names = configs(ctx).map { it.name }
        val th = names.map { n -> Thread { ping(ctx, n) }.also { it.start() } }
        th.forEach { it.join(8000) }
        return names.sortedBy { n -> pings[n]?.takeIf { it >= 0 } ?: Int.MAX_VALUE }
    }

    /** True when the tunnel has completed a WireGuard handshake (the server really answers). */
    fun handshakeOk(waitMs: Long): Boolean {
        val b = backend ?: return false
        val end = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < end) {
            try {
                val st: Any = b.getStatistics(tunnel)
                val keys = st.javaClass.getMethod("peers").invoke(st) as Array<*>
                for (k in keys) {
                    val ps = st.javaClass.methods.first { it.name == "peer" && it.parameterTypes.size == 1 }.invoke(st, k) ?: continue
                    val hs = (ps.javaClass.methods.firstOrNull { it.name == "latestHandshakeEpochMillis" && it.parameterTypes.isEmpty() }
                        ?.invoke(ps) as? Long) ?: return true
                    if (hs > 0L) return true
                }
            } catch (e: Throwable) {
                return true // statistics not available: assume it works
            }
            Thread.sleep(500)
        }
        return false
    }

    /** Auto mode: try servers from fastest to slowest until one answers. Returns error or null. */
    fun connectBest(ctx: Context, status: (String) -> Unit): String? {
        status("Measuring servers…")
        val order = ranked(ctx)
        if (order.isEmpty()) return "No servers imported yet. Import a Proton WireGuard config first."
        for (n in order) {
            val p = pings[n] ?: -1
            status("Connecting ${n.removeSuffix(".conf")} (${if (p >= 0) "$p ms" else "no ping"})…")
            if (connect(ctx, n) == null && handshakeOk(7000)) return null
        }
        disconnect(ctx)
        return "None of the imported servers answered. Check the internet, or import fresh configs from Proton."
    }

    fun disconnect(ctx: Context) {
        try {
            backend?.setState(tunnel, Tunnel.State.DOWN, null)
        } catch (e: Exception) {
        }
        active = null
    }
}

fun vpnScreen(act: MainActivity): ListScreen {
    fun refresh() {
        (act.current() as? ListScreen)?.reload()
    }
    fun importText(name: String, text: String) {
        val err = Vpn.save(act, name, text)
        if (err != null) {
            act.overlay.showMessage("VPN", err, "OK", true)
        } else {
            act.overlay.showMessage("VPN", "Config added. Tap it in the list to connect.")
            refresh()
        }
    }
    return ListScreen(act, "VPN") {
        val out = ArrayList<Entry>()
        val a = Vpn.active
        out.add(
            Entry(
                if (a != null) "Connected: ${a.removeSuffix(".conf")}" else "Not connected",
                "The VPN covers this app only (addons, streams, videos). The rest of the phone is not affected."
            ) {}
        )
        out.add(
            Entry(
                "Server choice: " + (if (Prefs.vpnBest) "AUTO (best server)" else "MANUAL"),
                if (Prefs.vpnBest) "Picks the fastest working server from your imported configs. Tap for manual."
                else "You pick the server yourself from the list below. Tap for auto."
            ) {
                Prefs.vpnBest = !Prefs.vpnBest
                refresh()
            }
        )
        out.add(Entry("Connect to best server now", "Measure all imported servers and connect to the fastest one that answers") {
            act.vpnConnectBest()
        })
        out.add(Entry("Test all servers (ping)", "Show the response time of every imported server") {
            var r: List<String> = emptyList()
            act.runBusy("Testing servers…", { r = Vpn.ranked(act) }) { refresh() }
        })
        for (f in Vpn.configs(act)) {
            val on = Vpn.active == f.name
            val pg = Vpn.pings[f.name]
            val pt = when {
                pg == null -> ""
                pg < 0 -> " · no answer"
                else -> " · $pg ms"
            }
            out.add(
                Entry(
                    title = f.name.removeSuffix(".conf"),
                    sub = (if (on) "Connected · tap to disconnect" else "Tap to connect") + pt,
                    right = if (pg != null && pg >= 0) "$pg ms" else "",
                    menu = {
                        listOf(
                            (if (on) "Disconnect" else "Connect") to { if (on) act.vpnDisconnect() else act.vpnConnect(f.name) },
                            "Remove" to {
                                Vpn.remove(act, f.name)
                                refresh()
                            }
                        )
                    }
                ) { if (on) act.vpnDisconnect() else act.vpnConnect(f.name) }
            )
        }
        out.add(Entry("+ Import WireGuard config (.conf) from storage", "Pick the file you downloaded from Proton VPN") {
            if (!act.hasAccess()) {
                act.requestAccess()
            } else {
                act.push(FileBrowserScreen(act, ".conf") { path ->
                    val f = File(path)
                    importText(f.name, f.readText())
                })
            }
        })
        out.add(Entry("1. Open Proton VPN page in browser", "Sign in with a FREE Proton account, then Downloads → WireGuard") {
            try {
                act.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://account.protonvpn.com/downloads")))
            } catch (e: Exception) {
                act.overlay.showMessage("VPN", "Could not open the browser. Go to account.protonvpn.com/downloads manually.")
            }
        })
        out.add(Entry("2. Import .conf from Downloads", "After you downloaded it from Proton, tap here") {
            if (!act.hasAccess()) {
                act.requestAccess()
            } else {
                val d = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                val found = (d.listFiles { f -> f.isFile && f.name.lowercase().endsWith(".conf") }?.toList() ?: emptyList())
                    .sortedByDescending { it.lastModified() }
                when {
                    found.isEmpty() -> act.overlay.showMessage("VPN", "No .conf file found in the Downloads folder yet.")
                    found.size == 1 -> importText(found[0].name, found[0].readText())
                    else -> act.overlay.showChoice("Choose config", found.map { it.name }, 0) { i ->
                        importText(found[i].name, found[i].readText())
                    }
                }
            }
        })
        out.add(Entry("+ Import config from clipboard", "Copy the whole .conf text first") {
            val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val t = cm.primaryClip?.getItemAt(0)?.coerceToText(act)?.toString() ?: ""
            if (t.isBlank()) act.overlay.showMessage("VPN", "The clipboard is empty.")
            else importText("proton-" + (System.currentTimeMillis() / 1000) + ".conf", t)
        })
        out.add(Entry("Disconnect", "Turn the VPN off") { act.vpnDisconnect() })
        out.add(Entry("Auto-connect on start: " + (if (Prefs.vpnAuto) "ON" else "OFF"), if (Prefs.vpnBest) "Connect to the best server when the app opens" else "Reconnect the last used server when the app opens") {
            Prefs.vpnAuto = !Prefs.vpnAuto
            refresh()
        })
        out.add(Entry("Check my IP address", "See the address websites see (use before/after connecting)") {
            var ip: String? = null
            act.runBusy("Checking IP…", { ip = Net.get("https://api.ipify.org") }) {
                act.overlay.showMessage("Your IP address", ip ?: "Could not check (no internet?)")
            }
        })
        out.add(Entry("What is \"best server\"?", "Load and position explained") {
            act.overlay.showMessage(
                "Best server",
                "On the Proton page, \"best server according to current load and position\" means Proton picks a server " +
                    "near you (position) that is not crowded (load), so it is faster.\n\n" +
                    "This app cannot log in to Proton to see live server load, so AUTO here measures the response time " +
                    "of every config you imported and connects to the fastest one that answers. If it fails it tries the next one.\n\n" +
                    "Tip: import a few free servers (e.g. the best one Proton suggests, plus 2–3 others like JP, NL, US, CA). " +
                    "Free configs can stop working after a while; just import new ones."
            )
        })
        out.add(Entry("How to get a Proton VPN config", "Free plan works with the free servers") {
            act.overlay.showMessage(
                "Proton VPN config",
                "1. On a browser open account.protonvpn.com and sign in.\n" +
                    "2. Downloads → WireGuard configuration.\n" +
                    "3. Choose platform Android, pick a server (Free plan: free servers only), then Create / Download.\n" +
                    "4. Save the .conf file on the phone, then import it here (or copy its text and import from clipboard).\n" +
                    "5. Tap the server to connect. Android will ask permission for a VPN once."
            )
        })
        out
    }
}

fun vpnLabel(): String =
    if (Vpn.active != null) "VPN: ON (${Vpn.active!!.removeSuffix(".conf")}) · change" else "VPN: OFF · connect…"

/** Quick VPN picker for the Options menu: turn on with an imported config, switch, or turn off. */
fun MainActivity.vpnQuick() {
    val labels = ArrayList<String>()
    val acts = ArrayList<() -> Unit>()
    val act = this
    if (Vpn.active != null) {
        labels.add("Turn VPN OFF")
        acts.add { act.vpnDisconnect() }
    }
    if (Vpn.configs(this).size > 1) {
        labels.add("Connect: Best server (auto)")
        acts.add { act.vpnConnectBest() }
    }
    for (f in Vpn.configs(this)) {
        if (Vpn.active == f.name) continue
        labels.add("Connect: " + f.name.removeSuffix(".conf"))
        acts.add { act.vpnConnect(f.name) }
    }
    labels.add(if (Vpn.configs(this).isEmpty()) "Add a config (VPN settings)…" else "VPN settings…")
    acts.add { act.push(vpnScreen(act)) }
    overlay.showChoice("VPN", labels, 0) { i -> acts[i]() }
}
