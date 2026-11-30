package com.elena.kodi

import android.text.Html
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

class SubCue(val start: Long, val end: Long, val text: CharSequence)

object Subs {
    private val TIME = Regex("""(?:(\d+):)?(\d{1,2}):(\d{1,2})[.,](\d{1,3})""")
    private val ASS_TIME = Regex("""(\d+):(\d{1,2}):(\d{1,2})[.](\d{1,2})""")
    private val ASS_TAG = Regex("""\{[^}]*\}""")

    fun decode(bytes: ByteArray, fallback: String): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        try {
            val dec = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return dec.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            // fall through
        }
        return try {
            String(bytes, Charset.forName(fallback))
        } catch (e: Exception) {
            String(bytes, Charsets.ISO_8859_1)
        }
    }

    fun parse(bytes: ByteArray, nameHint: String, fallback: String): List<SubCue> {
        val txt = decode(bytes, fallback).replace("\r\n", "\n").replace('\r', '\n')
        val lower = nameHint.lowercase()
        val cues = if (lower.endsWith(".ass") || lower.endsWith(".ssa") || txt.contains("[Events]")) {
            parseAss(txt)
        } else {
            parseSrt(txt)
        }
        return cues.sortedBy { it.start }
    }

    private fun time(s: String): Long? {
        val m = TIME.find(s.trim()) ?: return null
        val h = m.groupValues[1].toLongOrNull() ?: 0L
        val mi = m.groupValues[2].toLongOrNull() ?: return null
        val se = m.groupValues[3].toLongOrNull() ?: return null
        val ms = m.groupValues[4].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return ((h * 60 + mi) * 60 + se) * 1000 + ms
    }

    private fun html(body: String): CharSequence {
        val clean = body.replace(ASS_TAG, "")
        @Suppress("DEPRECATION")
        val sp = Html.fromHtml(clean.replace("\n", "<br>"))
        var end = sp.length
        while (end > 0 && sp[end - 1].isWhitespace()) end--
        return sp.subSequence(0, end)
    }

    private fun parseSrt(txt: String): List<SubCue> {
        val out = ArrayList<SubCue>()
        for (block in txt.split(Regex("\n\\s*\n"))) {
            val lines = block.trim().split('\n')
            val idx = lines.indexOfFirst { it.contains("-->") }
            if (idx < 0) continue
            val parts = lines[idx].split("-->")
            if (parts.size < 2) continue
            val s = time(parts[0]) ?: continue
            val e = time(parts[1].trim().split(' ')[0]) ?: continue
            val body = lines.drop(idx + 1).joinToString("\n").trim()
            if (body.isEmpty()) continue
            out.add(SubCue(s, e, html(body)))
        }
        return out
    }

    private fun assTime(s: String): Long? {
        val m = ASS_TIME.find(s.trim()) ?: return null
        val h = m.groupValues[1].toLongOrNull() ?: return null
        val mi = m.groupValues[2].toLongOrNull() ?: return null
        val se = m.groupValues[3].toLongOrNull() ?: return null
        val cs = m.groupValues[4].padEnd(2, '0').take(2).toLongOrNull() ?: 0L
        return ((h * 60 + mi) * 60 + se) * 1000 + cs * 10
    }

    private fun parseAss(txt: String): List<SubCue> {
        val out = ArrayList<SubCue>()
        var inEvents = false
        var fmt: List<String> = emptyList()
        for (line in txt.split('\n')) {
            val l = line.trim()
            if (l.startsWith("[")) {
                inEvents = l.equals("[Events]", ignoreCase = true)
                continue
            }
            if (!inEvents) continue
            if (l.startsWith("Format:", ignoreCase = true)) {
                fmt = l.substring(7).split(',').map { it.trim().lowercase() }
                continue
            }
            if (l.startsWith("Dialogue:", ignoreCase = true)) {
                val n = if (fmt.isEmpty()) 10 else fmt.size
                val f = l.substring(9).trim().split(',', limit = n)
                val si = fmt.indexOf("start").let { if (it >= 0) it else 1 }
                val ei = fmt.indexOf("end").let { if (it >= 0) it else 2 }
                val ti = fmt.indexOf("text").let { if (it >= 0) it else n - 1 }
                if (f.size <= ti || f.size <= si || f.size <= ei) continue
                val s = assTime(f[si]) ?: continue
                val e = assTime(f[ei]) ?: continue
                val t = f[ti].replace(ASS_TAG, "")
                    .replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ").trim()
                if (t.isEmpty()) continue
                out.add(SubCue(s, e, t))
            }
        }
        return out
    }
}
