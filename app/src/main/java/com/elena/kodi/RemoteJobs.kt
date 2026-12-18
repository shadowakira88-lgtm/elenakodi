package com.elena.kodi

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Downloads this device handed to a paired device: remembered here so Downloads can show their progress too. */
object RemoteJobs {
    class Ref(val peerId: String, val id: String, val title: String, val dir: String)

    /** key "peerId|jobId" -> latest job state from the paired device. */
    val state = ConcurrentHashMap<String, JSONObject>()
    val offline = ConcurrentHashMap<String, String>()
    @Volatile private var busy = false

    @Synchronized
    fun refs(): List<Ref> = try {
        val a = JSONArray(Prefs.sp.getString("remote_jobs", "[]") ?: "[]")
        (0 until a.length()).map { val o = a.getJSONObject(it); Ref(o.getString("p"), o.getString("id"), o.optString("t"), o.optString("d")) }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    private fun saveRefs(l: List<Ref>) {
        val a = JSONArray()
        for (r in l.takeLast(60)) a.put(JSONObject().put("p", r.peerId).put("id", r.id).put("t", r.title).put("d", r.dir))
        Prefs.sp.edit().putString("remote_jobs", a.toString()).apply()
    }

    fun add(p: Peer, id: String, title: String, dir: String) {
        if (id.isEmpty()) return
        saveRefs(refs() + Ref(p.id, id, title, dir))
    }

    fun forget(r: Ref) {
        saveRefs(refs().filter { !(it.peerId == r.peerId && it.id == r.id) })
        state.remove(r.peerId + "|" + r.id)
    }

    /** Asks every device that has our jobs for their state (background thread; the Downloads screen reads [state]). */
    fun refresh(act: MainActivity, then: () -> Unit) {
        val rs = refs()
        if (rs.isEmpty() || busy) return
        busy = true
        Thread {
            try {
                for (pid in rs.map { it.peerId }.distinct()) {
                    val p = Peers.find(act, pid) ?: continue
                    try {
                        val jobs = Peers.dlList(p)
                        offline.remove(pid)
                        val byId = jobs.associateBy { it.optString("id") }
                        for (r in rs.filter { it.peerId == pid }) {
                            val j = byId[r.id]
                            if (j != null) state[pid + "|" + r.id] = j
                            else forget(r) // cancelled or cleared over there
                        }
                    } catch (e: Exception) {
                        offline[pid] = e.message ?: "offline"
                    }
                }
            } finally {
                busy = false
            }
            act.ui.post { then() }
        }.start()
    }

    fun entries(act: MainActivity, reload: () -> Unit): List<Entry> {
        val out = ArrayList<Entry>()
        for (r in refs().reversed()) {
            val p = Peers.find(act, r.peerId) ?: continue
            val j = state[r.peerId + "|" + r.id]
            val st = j?.optString("st") ?: ""
            val done = j?.optLong("done") ?: 0L
            val total = j?.optLong("total") ?: 0L
            val pct = if (total > 0) (done * 100 / total).toInt() else 0
            val speed = j?.optLong("speed") ?: 0L
            val note = j?.takeIf { !it.isNull("note") }?.optString("note").orEmpty()
            val err = j?.takeIf { !it.isNull("err") }?.optString("err").orEmpty()
            val off = offline[r.peerId]
            val sub = when {
                j == null && off != null -> "At ${p.name}: cannot reach it now ($off)"
                j == null -> "At ${p.name}: checking…"
                st == "done" -> "At ${p.name}: done · saved in ${r.dir}" + (if (note.isNotEmpty()) " · $note" else "")
                st == "error" || (err.isNotEmpty() && st != "running") -> "At ${p.name}: failed · $err"
                st == "paused" -> "At ${p.name}: paused · $pct%"
                st == "queued" || st == "waiting" -> "At ${p.name}: waiting · $pct%"
                else -> "At ${p.name}: $pct% · " + Downloads.gb(speed) + "/s" + (if (note.isNotEmpty()) " · $note" else "")
            }
            out.add(
                Entry(
                    title = "\uD83D\uDCE1 " + r.title,
                    sub = sub,
                    right = if (st == "running") "$pct%" else "",
                    progress = if (total > 0) done.toFloat() / total else 0f,
                    menu = {
                        val l = ArrayList<Pair<String, () -> Unit>>()
                        fun call(ep: String, forgetAfter: Boolean = false) {
                            act.runBusy("Asking ${p.name}…", { Peers.dlAction(p, ep, r.id) }) {
                                if (forgetAfter) forget(r)
                                refresh(act, reload)
                                reload()
                            }
                        }
                        if (st == "running" || st == "queued" || st == "waiting") l.add("Pause (at ${p.name})" to { call("dl-pause") })
                        if (st == "paused" || st == "error") l.add("Resume (at ${p.name})" to { call("dl-resume") })
                        if (st != "done") l.add("Cancel download (at ${p.name})" to { call("dl-cancel", true) })
                        l.add("Remove from this list" to { forget(r); reload() })
                        l
                    }
                ) {
                    act.overlay.showMessage(r.title, "Downloaded by ${p.name} into:\n${r.dir}\n\n$sub")
                }
            )
        }
        return out
    }
}
