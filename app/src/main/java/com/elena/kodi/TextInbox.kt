package com.elena.kodi

import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.SocketTimeoutException

/** Lets a long text (an API key) be sent to a TV: from the phone's browser, or from a text file. */
object TextInbox {
    fun lanIp(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && it.isSiteLocalAddress }?.hostAddress
    } catch (e: Exception) {
        null
    }

    private val PAGE = """<!doctype html><html><head><meta name=viewport content="width=device-width,initial-scale=1">
<title>Send text to Shadow Kodi</title></head><body style="font-family:sans-serif;margin:20px">
<h3>Send text to Shadow Kodi</h3><form method=post><textarea name=t rows=6 style="width:100%;font-size:16px" autofocus></textarea>
<br><br><button style="font-size:18px;padding:10px 24px">Send</button></form></body></html>"""

    /** Waits (until [stop] is true or 10 minutes pass) for one text posted from a browser on the same Wi-Fi. */
    fun receive(port: Int, stop: () -> Boolean, onText: (String) -> Unit, onError: (String) -> Unit) {
        Thread {
            var ss: ServerSocket? = null
            try {
                ss = ServerSocket(port)
                ss.soTimeout = 1000
                val end = System.currentTimeMillis() + 600_000
                while (!stop() && System.currentTimeMillis() < end) {
                    val c = try {
                        ss.accept()
                    } catch (e: SocketTimeoutException) {
                        continue
                    }
                    try {
                        c.soTimeout = 5000
                        val inp = c.getInputStream()
                        val head = StringBuilder()
                        while (!head.endsWith("\r\n\r\n") && head.length < 16000) {
                            val b = inp.read()
                            if (b < 0) break
                            head.append(b.toChar())
                        }
                        val h = head.toString()
                        val out = c.getOutputStream()
                        if (h.startsWith("POST")) {
                            val len = Regex("(?i)content-length:\\s*(\\d+)").find(h)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                            val buf = ByteArray(len.coerceAtMost(100_000))
                            var n = 0
                            while (n < buf.size) {
                                val r = inp.read(buf, n, buf.size - n)
                                if (r < 0) break
                                n += r
                            }
                            val body = String(buf, 0, n, Charsets.UTF_8)
                            val t = java.net.URLDecoder.decode(body.substringAfter("t=", ""), "UTF-8").trim()
                            val ok = "<html><body style='font-family:sans-serif;margin:20px'><h3>Sent. You can close this page.</h3></body></html>".toByteArray()
                            out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${ok.size}\r\nConnection: close\r\n\r\n").toByteArray())
                            out.write(ok)
                            out.flush()
                            if (t.isNotEmpty()) {
                                onText(t)
                                return@Thread
                            }
                        } else {
                            val p = PAGE.toByteArray()
                            out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${p.size}\r\nConnection: close\r\n\r\n").toByteArray())
                            out.write(p)
                            out.flush()
                        }
                    } catch (e: Exception) {
                    } finally {
                        try {
                            c.close()
                        } catch (e: Exception) {
                        }
                    }
                }
            } catch (e: Exception) {
                onError(e.message ?: e.toString())
            } finally {
                try {
                    ss?.close()
                } catch (e: Exception) {
                }
            }
        }.start()
    }

    /** First non-empty line of Download/elena-key.txt (send it to the TV with ElenaExplorer). */
    fun fromFile(): String? = try {
        val f = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "elena-key.txt")
        if (f.isFile) f.readLines().map { it.trim() }.firstOrNull { it.isNotEmpty() } else null
    } catch (e: Exception) {
        null
    }
}
