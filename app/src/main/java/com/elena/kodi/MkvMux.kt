package com.elena.kodi

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * Adds a text subtitle track to an .mkv file (no re-encoding): copies every element, appends a new
 * S_TEXT/UTF8 track to Tracks, puts the subtitle blocks into the matching clusters and rewrites
 * SeekHead + Cues so seeking keeps working. The track is marked "default" so players show it.
 */
object MkvMux {
    class Cue(val start: Long, val end: Long, val text: String)

    private const val EBML = 0x1A45DFA3L
    private const val SEGMENT = 0x18538067L
    private const val SEEKHEAD = 0x114D9B74L
    private const val INFO = 0x1549A966L
    private const val SCALE = 0x2AD7B1L
    private const val TRACKS = 0x1654AE6BL
    private const val ENTRY = 0xAEL
    private const val TRACKNUM = 0xD7L
    private const val FLAGDEFAULT = 0x88L
    private const val TRACKTYPE = 0x83L
    private const val CLUSTER = 0x1F43B675L
    private const val TIMECODE = 0xE7L
    private const val CUES = 0x1C53BB6BL
    private const val CUEPOINT = 0xBBL
    private const val CUETRACKPOS = 0xB7L
    private const val CUECLUSTERPOS = 0xF1L
    private const val VOID = 0xECL
    private const val CRC = 0xBFL

    private class In(f: File) {
        val raf = RandomAccessFile(f, "r")
        val len = raf.length()
        var pos = 0L
        private val buf = ByteArray(8192)
        private var bs = -1L
        private var bl = 0
        fun byte(): Int {
            if (bs < 0 || pos < bs || pos >= bs + bl) {
                raf.seek(pos)
                bs = pos
                bl = raf.read(buf).coerceAtLeast(0)
                if (bl == 0) throw java.io.EOFException()
            }
            val b = buf[(pos - bs).toInt()].toInt() and 0xff
            pos++
            return b
        }

        fun bytes(off: Long, n: Int): ByteArray {
            val b = ByteArray(n)
            raf.seek(off)
            raf.readFully(b)
            return b
        }
    }

    private class El(val id: Long, val start: Long, val dataStart: Long, val size: Long) {
        val end get() = dataStart + size
    }

    private fun vint(r: In, keepMarker: Boolean): Long {
        val first = r.byte()
        var mask = 0x80
        var len = 1
        while (len <= 8 && first and mask == 0) {
            mask = mask shr 1
            len++
        }
        if (len > 8) throw IllegalStateException("bad EBML")
        var v = (if (keepMarker) first else first and (mask - 1)).toLong()
        var allOnes = (first and (mask - 1)) == mask - 1
        for (i in 1 until len) {
            val b = r.byte()
            if (b != 0xff) allOnes = false
            v = (v shl 8) or b.toLong()
        }
        return if (!keepMarker && allOnes) -1 else v
    }

    private fun head(r: In): El {
        val st = r.pos
        val id = vint(r, true)
        val size = vint(r, false)
        return El(id, st, r.pos, size)
    }

    private fun children(r: In, p: El): List<El> {
        val out = ArrayList<El>()
        r.pos = p.dataStart
        while (r.pos < p.end) {
            val e = head(r)
            if (e.size < 0) throw IllegalStateException("Unknown-size elements are not supported in this file")
            out.add(e)
            r.pos = e.end
        }
        return out
    }

    private fun uint(r: In, e: El): Long {
        var v = 0L
        for (b in r.bytes(e.dataStart, e.size.toInt())) v = (v shl 8) or (b.toLong() and 0xff)
        return v
    }

    // ---- writing helpers
    private fun idBytes(id: Long): ByteArray {
        var n = 1
        while (n < 4 && (id shr (8 * n)) != 0L) n++
        return ByteArray(n) { ((id shr (8 * (n - 1 - it))) and 0xff).toByte() }
    }

    private fun size8(v: Long): ByteArray = ByteArray(8) { i -> if (i == 0) 0x01 else ((v shr (8 * (7 - i))) and 0xff).toByte() }

    private fun sizeMin(v: Long): ByteArray {
        var n = 1
        while (n < 8 && v >= (1L shl (7 * n)) - 1) n++
        val b = ByteArray(n) { ((v shr (8 * (n - 1 - it))) and 0xff).toByte() }
        b[0] = (b[0].toInt() or (0x80 shr (n - 1))).toByte()
        return b
    }

    private fun el(id: Long, data: ByteArray): ByteArray = idBytes(id) + sizeMin(data.size.toLong()) + data
    private fun uintEl(id: Long, v: Long): ByteArray {
        var n = 1
        while (n < 8 && (v shr (8 * n)) != 0L) n++
        return el(id, ByteArray(n) { ((v shr (8 * (n - 1 - it))) and 0xff).toByte() })
    }

    private fun strEl(id: Long, s: String) = el(id, s.toByteArray(Charsets.UTF_8))
    private fun uint8El(id: Long, v: Long) = el(id, ByteArray(8) { ((v shr (8 * (7 - it))) and 0xff).toByte() })

    /** Writes [out] = [src] + subtitle track. Returns null when done, or an error. */
    fun addSubtitle(src: File, out: File, cues: List<Cue>, lang: String, name: String, progress: (Int) -> Unit, cancelled: () -> Boolean): String? {
        val r = In(src)
        try {
            r.pos = 0
            val ebml = head(r)
            if (ebml.id != EBML) return "Not an MKV file"
            r.pos = ebml.end
            var seg: El? = null
            while (r.pos < r.len) {
                val e = head(r)
                if (e.id == SEGMENT) {
                    seg = e
                    break
                }
                r.pos = e.end
            }
            val segment = seg ?: return "No MKV segment"
            val segSize = if (segment.size < 0) r.len - segment.dataStart else segment.size
            val segEl = El(SEGMENT, segment.start, segment.dataStart, segSize)
            val top = children(r, segEl)

            var scale = 1_000_000L
            top.firstOrNull { it.id == INFO }?.let { info -> children(r, info).firstOrNull { it.id == SCALE }?.let { scale = uint(r, it) } }
            val tracksEl = top.firstOrNull { it.id == TRACKS } ?: return "No Tracks in this file"
            val entries = children(r, tracksEl).filter { it.id == ENTRY }
            var maxNum = 0L
            val entryBytes = ByteArrayOutputStream()
            for (e in entries) {
                val kids = children(r, e)
                val num = kids.firstOrNull { it.id == TRACKNUM }?.let { uint(r, it) } ?: 0L
                val type = kids.firstOrNull { it.id == TRACKTYPE }?.let { uint(r, it) } ?: 0L
                maxNum = maxOf(maxNum, num)
                if (type == 17L) {
                    // our track becomes the default subtitle: clear the default flag of the others
                    val b = ByteArrayOutputStream()
                    for (k in kids) if (k.id != FLAGDEFAULT) b.write(r.bytes(k.start, (k.end - k.start).toInt()))
                    b.write(uintEl(FLAGDEFAULT, 0))
                    entryBytes.write(el(ENTRY, b.toByteArray()))
                } else entryBytes.write(r.bytes(e.start, (e.end - e.start).toInt()))
            }
            val myNum = maxNum + 1
            val newEntry = el(
                ENTRY,
                uintEl(TRACKNUM, myNum) + uintEl(0x73C5L, (System.nanoTime() and 0x7fffffffffffL) or 1L) + uintEl(TRACKTYPE, 17) +
                    uintEl(0xB9L, 1) + uintEl(FLAGDEFAULT, 1) + uintEl(0x55AAL, 0) + uintEl(0x9CL, 0) +
                    strEl(0x86L, "S_TEXT/UTF8") + strEl(0x22B59CL, lang.ifEmpty { "und" }) + strEl(0x536EL, name)
            )
            entryBytes.write(newEntry)
            val tracksOut = el(TRACKS, entryBytes.toByteArray())

            // subtitle blocks per cluster (by cluster timecode)
            val clusters = top.filter { it.id == CLUSTER }
            val ctimes = clusters.map { c ->
                r.pos = c.dataStart
                var t = 0L
                while (r.pos < c.end) {
                    val e = head(r)
                    if (e.id == TIMECODE) {
                        t = uint(r, e)
                        break
                    }
                    r.pos = e.end
                }
                t
            }
            val sorted = cues.filter { it.text.isNotBlank() && it.end > it.start }.sortedBy { it.start }
            val perCluster = HashMap<Int, ArrayList<Cue>>()
            val extra = ArrayList<Cue>() // too far from any cluster: get a small cluster of their own
            for (c in sorted) {
                val tc = c.start * 1_000_000L / scale
                var lo = 0
                var hi = ctimes.size - 1
                var idx = -1
                while (lo <= hi) {
                    val m = (lo + hi) / 2
                    if (ctimes[m] <= tc) {
                        idx = m
                        lo = m + 1
                    } else hi = m - 1
                }
                if (idx >= 0 && tc - ctimes[idx] <= 32000) perCluster.getOrPut(idx) { ArrayList() }.add(c)
                else extra.add(c)
            }

            fun block(c: Cue, clusterTc: Long): ByteArray {
                val tc = c.start * 1_000_000L / scale
                val rel = (tc - clusterTc).toInt()
                val payload = sizeMin(myNum) + byteArrayOf(((rel shr 8) and 0xff).toByte(), (rel and 0xff).toByte(), 0) + c.text.toByteArray(Charsets.UTF_8)
                val dur = ((c.end - c.start) * 1_000_000L / scale).coerceAtLeast(1)
                return el(0xA0L, el(0xA1L, payload) + uintEl(0x9BL, dur))
            }

            val tmp = File(out.absolutePath + ".part")
            val raf = RandomAccessFile(tmp, "rw")
            raf.setLength(0)
            val os = BufferedOutputStream(java.io.FileOutputStream(raf.fd), 1 shl 20)
            var written = 0L
            fun w(b: ByteArray) {
                os.write(b)
                written += b.size
            }
            fun copy(from: Long, n: Long) {
                val buf = ByteArray(1 shl 20)
                var left = n
                r.raf.seek(from)
                while (left > 0) {
                    val k = r.raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (k <= 0) throw java.io.EOFException()
                    os.write(buf, 0, k)
                    written += k
                    left -= k
                }
            }

            w(r.bytes(ebml.start, (ebml.end - ebml.start).toInt()))
            w(idBytes(SEGMENT))
            val segSizePos = written
            w(size8(0))
            val segData = written

            // SeekHead with fixed-size positions (patched at the end)
            val seekIds = listOf(INFO, TRACKS, CUES)
            val seekPosOffsets = HashMap<Long, Long>()
            val seekBody = ByteArrayOutputStream()
            val seekHeadHeader = idBytes(SEEKHEAD).size + 8
            for (sid in seekIds) {
                val idEl = el(0x53ABL, idBytes(sid))
                val posEl = uint8El(0x53ACL, 0)
                val seekStartInBody = seekBody.size()
                val seekEl = el(0x4DBBL, idEl + posEl)
                // position of the 8 value bytes of SeekPosition inside the file
                val valueOffsetInSeek = seekEl.size - 8
                seekPosOffsets[sid] = segData + seekHeadHeader + seekStartInBody + valueOffsetInSeek
                seekBody.write(seekEl)
            }
            w(idBytes(SEEKHEAD))
            w(size8(seekBody.size().toLong()))
            w(seekBody.toByteArray())

            val newPos = HashMap<Long, Long>() // old segment-relative cluster offset -> new
            val topPos = HashMap<Long, Long>()
            var extraIdx = 0
            var done = 0
            for (e in top) {
                if (cancelled()) {
                    os.close()
                    raf.close()
                    tmp.delete()
                    return "Cancelled"
                }
                when (e.id) {
                    SEEKHEAD, CUES, VOID, CRC -> {}
                    TRACKS -> {
                        topPos[TRACKS] = written - segData
                        w(tracksOut)
                    }
                    CLUSTER -> {
                        val ci = clusters.indexOf(e)
                        // standalone subtitle clusters that belong before this one
                        while (extraIdx < extra.size && extra[extraIdx].start * 1_000_000L / scale < ctimes[ci]) {
                            val c = extra[extraIdx++]
                            val tc = c.start * 1_000_000L / scale
                            w(el(CLUSTER, uintEl(TIMECODE, tc) + block(c, tc)))
                        }
                        newPos[e.start - segData0(segEl)] = written - segData
                        val kids = children(r, e).filter { it.id != CRC && it.id != VOID }
                        val add = ByteArrayOutputStream()
                        perCluster[ci]?.forEach { add.write(block(it, ctimes[ci])) }
                        val addB = add.toByteArray()
                        val body = kids.sumOf { it.end - it.start } + addB.size
                        w(idBytes(CLUSTER))
                        w(size8(body))
                        for (k in kids) copy(k.start, k.end - k.start)
                        w(addB)
                        done++
                        if (done % 20 == 0) progress((done * 100 / clusters.size.coerceAtLeast(1)).coerceAtMost(99))
                    }
                    else -> {
                        if (e.id == INFO) topPos[INFO] = written - segData
                        copy(e.start, e.end - e.start)
                    }
                }
            }
            while (extraIdx < extra.size) {
                val c = extra[extraIdx++]
                val tc = c.start * 1_000_000L / scale
                w(el(CLUSTER, uintEl(TIMECODE, tc) + block(c, tc)))
            }
            // Cues with the clusters' new positions
            top.firstOrNull { it.id == CUES }?.let { cuesEl ->
                val body = ByteArrayOutputStream()
                for (cp in children(r, cuesEl)) {
                    if (cp.id != CUEPOINT) continue
                    val cpb = ByteArrayOutputStream()
                    var ok = true
                    for (k in children(r, cp)) {
                        if (k.id == CUETRACKPOS) {
                            val tb = ByteArrayOutputStream()
                            for (t in children(r, k)) {
                                if (t.id == CUECLUSTERPOS) {
                                    val np = newPos[uint(r, t)]
                                    if (np == null) ok = false else tb.write(uintEl(CUECLUSTERPOS, np))
                                } else tb.write(r.bytes(t.start, (t.end - t.start).toInt()))
                            }
                            cpb.write(el(CUETRACKPOS, tb.toByteArray()))
                        } else cpb.write(r.bytes(k.start, (k.end - k.start).toInt()))
                    }
                    if (ok) body.write(el(CUEPOINT, cpb.toByteArray()))
                }
                topPos[CUES] = written - segData
                w(el(CUES, body.toByteArray()))
            }
            os.flush()
            val total = written - segData
            raf.seek(segSizePos)
            raf.write(size8(total))
            for (sid in seekIds) {
                raf.seek(seekPosOffsets.getValue(sid))
                val v = topPos[sid] ?: 0L
                raf.write(ByteArray(8) { ((v shr (8 * (7 - it))) and 0xff).toByte() })
            }
            raf.close()
            out.delete()
            if (!tmp.renameTo(out)) return "Could not save the new file"
            progress(100)
            return null
        } catch (e: Exception) {
            return e.message ?: e.toString()
        } finally {
            try {
                r.raf.close()
            } catch (e: Exception) {
            }
        }
    }

    private fun segData0(seg: El) = seg.dataStart
}
