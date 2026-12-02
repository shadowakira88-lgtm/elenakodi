package com.elena.kodi

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build

/** Reads the phone's real video decoders and judges whether a stream (judged by its name) can play. */
object DeviceCaps {
    class Dec(val mime: String, val has: Boolean, val maxW: Int, val maxH: Int, val profiles: Set<Int>, val hw: Boolean) {
        fun size(w: Int, h: Int): Boolean = has && ((maxW >= w && maxH >= h) || (maxW >= h && maxH >= w))
        fun anyProfile(vararg p: Int): Boolean = p.any { it in profiles }
    }

    private fun probe(mime: String, hwOnly: Boolean): Dec {
        var has = false
        var mw = 0
        var mh = 0
        var anyHw = false
        val prof = HashSet<Int>()
        try {
            for (ci in MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos) {
                if (ci.isEncoder || ci.supportedTypes.none { it.equals(mime, true) }) continue
                val hw = if (Build.VERSION.SDK_INT >= 29) ci.isHardwareAccelerated else !ci.name.startsWith("OMX.google") && !ci.name.startsWith("c2.android")
                if (hwOnly && !hw) continue
                val caps = ci.getCapabilitiesForType(mime)
                has = true
                if (hw) anyHw = true
                for (pl in caps.profileLevels) prof.add(pl.profile)
                val vc = caps.videoCapabilities
                if (vc != null) {
                    mw = maxOf(mw, vc.supportedWidths.upper)
                    mh = maxOf(mh, vc.supportedHeights.upper)
                }
            }
        } catch (e: Exception) {
        }
        return Dec(mime, has, mw, mh, prof, anyHw)
    }

    val avc: Dec by lazy { probe("video/avc", false) }
    val hevc: Dec by lazy { probe("video/hevc", true) }
    val vp9: Dec by lazy { probe("video/x-vnd.on2.vp9", true) }
    val av1: Dec by lazy { probe("video/av01", true) }
    val mp4v: Dec by lazy { probe("video/mp4v-es", false) }

    fun chipset(): String {
        val soc = if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}".trim() else ""
        val hw = Build.HARDWARE
        return listOf(soc, hw).filter { it.isNotBlank() && !it.equals("unknown", true) }.distinct().joinToString(" / ")
            .ifEmpty { Build.BOARD }
    }

    private fun maxRes(d: Dec): String = when {
        !d.has -> "not supported"
        d.size(3840, 2160) -> "up to 4K"
        d.size(1920, 1080) -> "up to 1080p"
        d.size(1280, 720) -> "up to 720p"
        else -> "up to ${d.maxW}x${d.maxH}"
    }

    fun describe(): List<Pair<String, String>> = listOf(
        Pair("Phone", "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}"),
        Pair("Chipset", chipset()),
        Pair("H.264 (x264)", maxRes(avc) + if (avc.anyProfile(16)) " · 10-bit ok" else " · 8-bit only"),
        Pair("HEVC (x265)", maxRes(hevc) + if (hevc.has) (if (hevc.anyProfile(2, 4096)) " · 10-bit/HDR ok" else " · 8-bit only") else ""),
        Pair("VP9", maxRes(vp9)),
        Pair("AV1", maxRes(av1))
    )

    /** null = should play. Otherwise a short reason why it will not play on this phone. */
    fun verdict(text: String): String? {
        val s = text.lowercase()
        val k4 = s.contains("2160") || Regex("\\b4k\\b").containsMatchIn(s) || s.contains("uhd")
        val deep = s.contains("10bit") || s.contains("10-bit") || s.contains("hi10") || s.contains("hdr") ||
            Regex("\\bdv\\b").containsMatchIn(s) || s.contains("dolby vision") || s.contains("hlg")
        val (w, h) = when {
            k4 -> Pair(3840, 2160)
            s.contains("1080") -> Pair(1920, 1080)
            else -> Pair(1280, 720)
        }
        var codec = when {
            s.contains("av1") -> "av1"
            s.contains("vp9") -> "vp9"
            s.contains("x265") || s.contains("h265") || s.contains("h.265") || s.contains("hevc") -> "hevc"
            s.contains("x264") || s.contains("h264") || s.contains("h.264") || s.contains("avc") -> "avc"
            s.contains("xvid") || s.contains("divx") -> "mp4v"
            else -> ""
        }
        if (codec.isEmpty()) codec = if (k4 || deep) "hevc" else "avc"
        val d = when (codec) {
            "hevc" -> hevc
            "av1" -> av1
            "vp9" -> vp9
            "mp4v" -> mp4v
            else -> avc
        }
        val name = codec.uppercase()
        if (!d.has) return "$name not supported on this phone"
        if (!d.size(w, h)) return "${if (k4) "4K" else "${h}p"} too big for this phone ($name)"
        if (deep) {
            val ok = when (codec) {
                "avc" -> d.anyProfile(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10)
                "hevc" -> d.anyProfile(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10)
                "av1" -> d.anyProfile(MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10)
                "vp9" -> d.anyProfile(MediaCodecInfo.CodecProfileLevel.VP9Profile2)
                else -> false
            }
            if (!ok) return "10-bit/HDR $name not supported on this phone"
        }
        return null
    }
}

fun deviceInfoScreen(act: MainActivity): ListScreen {
    var self: ListScreen? = null
    val s = ListScreen(act, "Device & formats") {
        val out = ArrayList<Entry>()
        for ((k, v) in DeviceCaps.describe()) out.add(Entry(k, v) {})
        out.add(
            Entry(
                "Hide streams this phone can't play: " + (if (Prefs.onlyPlayable) "ON" else "OFF"),
                "Stremio / Torrentio lists only show formats your chipset can decode"
            ) {
                Prefs.onlyPlayable = !Prefs.onlyPlayable
                self?.reload()
            }
        )
        out
    }
    self = s
    return s
}
