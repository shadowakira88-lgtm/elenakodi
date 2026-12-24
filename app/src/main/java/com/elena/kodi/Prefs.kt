package com.elena.kodi

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.view.KeyEvent
import kotlin.reflect.KProperty

class BoolPref(private val key: String, private val def: Boolean) {
    operator fun getValue(t: Any?, p: KProperty<*>): Boolean = Prefs.sp.getBoolean(key, def)
    operator fun setValue(t: Any?, p: KProperty<*>, v: Boolean) {
        Prefs.sp.edit().putBoolean(key, v).apply()
    }
}

class StrPref(private val key: String, private val def: String) {
    operator fun getValue(t: Any?, p: KProperty<*>): String = Prefs.sp.getString(key, def) ?: def
    operator fun setValue(t: Any?, p: KProperty<*>, v: String) {
        Prefs.sp.edit().putString(key, v).apply()
    }
}

class IntPref(private val key: String, private val def: Int) {
    operator fun getValue(t: Any?, p: KProperty<*>): Int = Prefs.sp.getInt(key, def)
    operator fun setValue(t: Any?, p: KProperty<*>, v: Int) {
        Prefs.sp.edit().putInt(key, v).apply()
    }
}

object Prefs {
    lateinit var sp: SharedPreferences

    fun init(c: Context) {
        if (!::sp.isInitialized) {
            sp = c.applicationContext.getSharedPreferences("elenakodi", Context.MODE_PRIVATE)
        }
    }

    // --- VR ---
    var vr by BoolPref("vr", false)
    var vr3d by IntPref("vr3d", 0)
    var vrRatio by IntPref("vrRatio", 0)
    var vrZoom by IntPref("vrZoom", 100)
    var vrSep by IntPref("vrSep", 0)
    var vrV by IntPref("vrV", 0)
    var osdNav by BoolPref("osdNav", true)
    var stremio by StrPref("stremio", "https://v3-cinemeta.strem.io")
    var vpnAuto by BoolPref("vpnAuto", false)
    var vpnBest by BoolPref("vpnBest", false)
    var onlyPlayable by BoolPref("onlyPlayable", true)
    var vpnLast by StrPref("vpnLast", "")
    var downloadDir by StrPref("downloadDir", "")
    /** Folder for the torrent stream cache ("" = the app's own folder). Only its "ShadowKodi-torrents" sub-folder is used. */
    var torrentDir by StrPref("torrentDir", "")
    /** Folder for posters, fan art and title details ("" = the app's own folder). Only its "ShadowKodi-data" sub-folder is used. */
    var dataDir by StrPref("dataDir", "")
    /** Google Programmable Search (image search): API key and search engine id, both free from Google. */
    var gKey by StrPref("gKey", "")
    var gCx by StrPref("gCx", "")
    var dnsOn by BoolPref("dnsOn", false)
    var vlcDec by IntPref("vlcDec", 0) // 0 auto, 1 hardware, 2 software
    var engine by IntPref("engine", 0) // 0 auto (ExoPlayer, mpv/VLC when it fails), 1 ExoPlayer only, 2 VLC always, 3 mpv always
    var fallback by IntPref("fallback", 0) // engine Auto switches to: 0 mpv, 1 VLC
    var dnsPreset by StrPref("dnsPreset", "opendns")
    var dnsCustom by StrPref("dnsCustom", "")
    var dnsDoh by BoolPref("dnsDoh", true)
    var metaOn by BoolPref("metaOn", true)
    var preview by BoolPref("preview", true)
    var previewSegs by IntPref("previewSegs", 6)
    var previewSecs by IntPref("previewSecs", 2)
    var tmdbKey by StrPref("tmdbKey", "")
    var groqKey by StrPref("groqKey", "")
    var aiCloud by BoolPref("aiCloud", false)
    var dlKeepAlive by BoolPref("dlKeepAlive", false)
    var vrH by IntPref("vrH", 0)
    var vrSys by IntPref("vrSys", 100)
    var vrBoxW by IntPref("vrBoxW", 100)
    var vrBoxH by IntPref("vrBoxH", 100)
    // Trim the view frame from one side only (percent of the eye width / height)
    var vrCutL by IntPref("vrCutL", 0)
    var vrCutR by IntPref("vrCutR", 0)
    var vrCutT by IntPref("vrCutT", 0)
    var vrCutB by IntPref("vrCutB", 0)
    var vrLx by IntPref("vrLx", 0)
    var vrLy by IntPref("vrLy", 0)
    var vrRx by IntPref("vrRx", 0)
    var vrRy by IntPref("vrRy", 0)
    // View settings (used only when VR mode is OFF; never touches the VR values above)
    var viewH by IntPref("viewH", 0)
    var viewV by IntPref("viewV", 0)
    var viewZoom by IntPref("viewZoom", 100)

    /** Final per-eye offsets in px: [leftX, leftY, rightX, rightY]. Non-VR uses the left pair only. */
    fun offsets(): IntArray =
        if (vr) intArrayOf(vrSep + vrH + vrLx, vrV + vrLy, -vrSep + vrH + vrRx, vrV + vrRy)
        else intArrayOf(viewH, viewV, viewH, viewV)

    /** Frame (visible window) of each eye as a fraction of its half of the screen. Only crops, never rescales content. */
    fun boxW(): Float = if (vr) vrBoxW / 100f else 1f
    fun boxH(): Float = if (vr) vrBoxH / 100f else 1f

    /**
     * Frame of each eye as fractions of its half of the screen: [left, top, right, bottom].
     * "Both" shrinks it equally from both sides; the cut values trim only one side.
     */
    fun frame(): FloatArray {
        if (!vr) return floatArrayOf(0f, 0f, 1f, 1f)
        val bw = vrBoxW / 100f
        val bh = vrBoxH / 100f
        var l = (1f - bw) / 2f + vrCutL / 100f
        var r = (1f + bw) / 2f - vrCutR / 100f
        var t = (1f - bh) / 2f + vrCutT / 100f
        var b = (1f + bh) / 2f - vrCutB / 100f
        if (r - l < 0.2f) { val m = (l + r) / 2f; l = m - 0.1f; r = m + 0.1f }
        if (b - t < 0.2f) { val m = (t + b) / 2f; t = m - 0.1f; b = m + 0.1f }
        return floatArrayOf(l, t, r, b)
    }

    /** Reset every VR calibration value (not the extras such as video zoom or 3D format). */
    fun resetVrCalibration() {
        vrSep = 0; vrV = 0; vrH = 0
        vrUi = 65; vrSys = 100
        vrBoxW = 100; vrBoxH = 100
        vrCutL = 0; vrCutR = 0; vrCutT = 0; vrCutB = 0
        vrLx = 0; vrLy = 0; vrRx = 0; vrRy = 0
    }

    fun uiScale(): Float = if (vr) vrUi * vrSys / 10000f else viewZoom / 100f
    fun videoZoom(): Float = if (vr) vrZoom * vrSys / 10000f else viewZoom / 100f
    var vrUi by IntPref("vrUi", 65)
    var aspect by IntPref("aspect", 0)

    // --- Subtitle / video ---
    var subExt by BoolPref("subExt", true)
    var subAuto by BoolPref("subAuto", true)
    var subLang by IntPref("subLang", 0)
    var subAutoDl by BoolPref("subAutoDl", true) // fetch a subtitle when a Stremio download finishes
    var subBind by BoolPref("subBind", false) // allow "bind subtitle into video" in the player
    var audioLang by IntPref("audioLang", 0)
    var subSize by IntPref("subSize", 22)
    var subColor by IntPref("subColor", 0)
    var subBg by IntPref("subBg", 1)
    var subOutline by BoolPref("subOutline", true)
    var subPos by IntPref("subPos", 8)
    var subEnc by IntPref("subEnc", 0)
    var resume by BoolPref("resume", true)
    var seekSmall by IntPref("seekSmall", 10)
    var seekBig by IntPref("seekBig", 60)
    var speed by IntPref("speed", 2)
    var inAppKeyboard by BoolPref("in_app_kb", true)
    var ffmpeg by IntPref("ffmpeg", 1)

    // --- TV Channel ---
    var tvBuiltin by BoolPref("tvBuiltin", true)
    /** The user's own M3U playlists / XMLTV guides, one link per line. */
    var tvLists by StrPref("tvLists", "")
    var tvGuides by StrPref("tvGuides", "")

    // --- System ---
    var autoUpdate by BoolPref("autoUpdate", true)
    var menuSize by IntPref("menuSize", 1)
    var vrSetupDone by BoolPref("vrSetupDone", false)
    var thumbs by BoolPref("thumbs", true)
}

/** True while a VR settings screen is open: the view frame of each eye is outlined so it can be matched to the goggles. */
object VrGuide {
    @Volatile var on = false
}

object Cfg {
    val ratios = listOf("Auto", "16:9", "4:3", "21:9", "1:1", "Stretch")
    val ratioVals = floatArrayOf(0f, 16f / 9f, 4f / 3f, 21f / 9f, 1f, -1f)
    val formats3d = listOf("Normal (2D)", "Side by side (SBS)", "Top-bottom (TAB)")
    val aspect = listOf("Fit", "Fill (crop)", "Stretch")
    val subColors = listOf("White", "Yellow", "Green", "Cyan", "Orange")
    val subColorVals = intArrayOf(
        Color.parseColor("#FFFFFF"), Color.parseColor("#FFEB3B"), Color.parseColor("#69F0AE"),
        Color.parseColor("#40E0FF"), Color.parseColor("#FFAB40")
    )
    val subBgs = listOf("None", "Semi", "Black")
    val subBgVals = intArrayOf(Color.TRANSPARENT, Color.parseColor("#99000000"), Color.BLACK)
    val langNames = listOf("Auto", "Malay", "English", "Indonesian", "Chinese", "Arabic", "Japanese", "Korean")
    val langCodes = listOf("", "ms", "en", "id", "zh", "ar", "ja", "ko")
    val encNames = listOf("Windows-1252", "Windows-1256", "GBK", "Shift_JIS", "EUC-KR", "Windows-1254", "Windows-1251")
    val encLabels = listOf(
        "Windows-1252 (Latin)", "Windows-1256 (Arabic)", "GBK (Chinese)", "Shift_JIS (Japanese)",
        "EUC-KR (Korean)", "Windows-1254 (Turkish)", "Windows-1251 (Cyrillic)"
    )
    val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
    val speedLabels = listOf("0.5x", "0.75x", "1x", "1.25x", "1.5x", "2x")
    val ffmpeg = listOf("Off", "Fallback", "Primary")
}

enum class Act(val label: String, vararg val defaults: Int) {
    PLAY_PAUSE(
        "Play / Pause",
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
        KeyEvent.KEYCODE_MEDIA_PAUSE
    ),
    SEEK_BACK("Seek back (small)", KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND),
    SEEK_FWD("Seek forward (small)", KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD),
    SEEK_BACK_BIG("Seek back (big)", KeyEvent.KEYCODE_DPAD_DOWN),
    SEEK_FWD_BIG("Seek forward (big)", KeyEvent.KEYCODE_DPAD_UP),
    PREV("Previous video", KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_DOWN),
    NEXT("Next video", KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_UP),
    SUB_MENU("Subtitle menu", KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_S),
    AUDIO_MENU("Audio menu", KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_A),
    QUICK_MENU("Quick settings", KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_M),
    VR_TOGGLE("VR on/off", KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_V),
    SUB_DELAY_MINUS("Subtitles earlier", KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_G),
    SUB_DELAY_PLUS("Subtitles later", KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_H),
    SPEED("Change speed"),
    ASPECT("Change aspect mode", KeyEvent.KEYCODE_BUTTON_THUMBR),
    INFO("Show info (OSD)", KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_I),
    EXIT("Exit player", KeyEvent.KEYCODE_BUTTON_B)
}

object Keymap {
    private fun custom(a: Act): Int = Prefs.sp.getInt("key_" + a.name, 0)

    fun actionFor(code: Int): Act? {
        for (a in Act.values()) if (custom(a) == code) return a
        for (a in Act.values()) if (custom(a) == 0 && code in a.defaults) return a
        return null
    }

    fun set(a: Act, code: Int) {
        val e = Prefs.sp.edit()
        for (o in Act.values()) if (o != a && custom(o) == code) e.putInt("key_" + o.name, -1)
        e.putInt("key_" + a.name, code)
        e.apply()
    }

    fun resetAll() {
        val e = Prefs.sp.edit()
        for (a in Act.values()) e.remove("key_" + a.name)
        e.apply()
    }

    private fun keyName(code: Int): String =
        KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").removePrefix("BUTTON_").replace('_', ' ')

    fun nameOf(a: Act): String {
        val c = custom(a)
        return when {
            c > 0 -> keyName(c)
            c < 0 -> "—"
            a.defaults.isEmpty() -> "(none)"
            else -> a.defaults.take(2).joinToString(" / ") { keyName(it) }
        }
    }
}

/** Keypad mapping for the app's own menus. Completely separate from the video player's Keymap. */
enum class SysAct(val label: String, val target: Int, vararg val defaults: Int) {
    UP("D-pad Up", KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_UP),
    DOWN("D-pad Down", KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN),
    LEFT("D-pad Left", KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT),
    RIGHT("D-pad Right", KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT),
    CONFIRM(
        "Confirm", KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER
    ),
    BACK("Back", KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B),
    MENU("Menu (options, like right-click)", KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU)
}

object SysKeymap {
    private fun custom(a: SysAct): Int = Prefs.sp.getInt("skey_" + a.name, 0)

    fun isCustom(a: SysAct) = custom(a) != 0

    fun actionFor(code: Int): SysAct? {
        for (a in SysAct.values()) if (custom(a) == code) return a
        for (a in SysAct.values()) if (custom(a) == 0 && code in a.defaults) return a
        return null
    }

    /** A default key whose action has been moved to another key: it must do nothing now. */
    fun isDisabledDefault(code: Int): Boolean {
        if (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BACK) return false
        return SysAct.values().any { code in it.defaults }
    }

    fun set(a: SysAct, code: Int) {
        val e = Prefs.sp.edit()
        for (o in SysAct.values()) if (o != a && custom(o) == code) e.putInt("skey_" + o.name, -1)
        e.putInt("skey_" + a.name, code)
        e.apply()
    }

    fun resetAll() {
        val e = Prefs.sp.edit()
        for (a in SysAct.values()) e.remove("skey_" + a.name)
        e.apply()
    }

    private fun keyName(code: Int): String =
        KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").removePrefix("BUTTON_").replace('_', ' ')

    fun nameOf(a: SysAct): String {
        val c = custom(a)
        return when {
            c > 0 -> keyName(c)
            c < 0 -> "—"
            else -> a.defaults.distinct().take(2).joinToString(" / ") { keyName(it) }
        }
    }
}

object History {
    class E(val path: String, val pos: Long, val dur: Long, val ts: Long)

    private var cache: MutableList<E>? = null

    private fun load(): MutableList<E> {
        cache?.let { return it }
        val out = ArrayList<E>()
        val raw = Prefs.sp.getString("history", "") ?: ""
        for (line in raw.split('\n')) {
            val p = line.split('\t')
            if (p.size >= 4) {
                val pos = p[1].toLongOrNull() ?: continue
                val dur = p[2].toLongOrNull() ?: continue
                val ts = p[3].toLongOrNull() ?: continue
                out.add(E(p[0], pos, dur, ts))
            }
        }
        cache = out
        return out
    }

    private fun save() {
        val l = load()
        Prefs.sp.edit().putString("history", l.joinToString("\n") { "${it.path}\t${it.pos}\t${it.dur}\t${it.ts}" }).apply()
    }

    fun update(path: String, pos: Long, dur: Long) {
        val l = load()
        l.removeAll { it.path == path }
        l.add(0, E(path, pos, dur, System.currentTimeMillis()))
        while (l.size > 60) l.removeAt(l.size - 1)
        save()
    }

    fun get(path: String): E? = load().firstOrNull { it.path == path }

    fun remove(path: String) {
        load().removeAll { it.path == path }
        save()
    }

    fun recent(n: Int): List<E> = load().take(n)

    fun clear() {
        cache = ArrayList()
        save()
    }
}
