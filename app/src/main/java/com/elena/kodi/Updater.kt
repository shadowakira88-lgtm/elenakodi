package com.elena.kodi

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object Updater {
    const val REPO = "shadowakira88-lgtm/elenakodi"

    class Info(val tag: String, val versionCode: Int, val url: String, val size: Long)

    @Volatile var latest: Info? = null

    /** Semak GitHub Releases. cb dipanggil pada thread latar. */
    fun check(cb: (Info?, String?) -> Unit) {
        Thread {
            try {
                val c = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
                c.connectTimeout = 15000
                c.readTimeout = 15000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.setRequestProperty("User-Agent", "ElenaKodi")
                if (c.responseCode != 200) {
                    cb(null, "Gagal semak kemas kini (HTTP ${c.responseCode})")
                    return@Thread
                }
                val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                val tag = j.optString("tag_name")
                val code = tag.substringAfterLast('.').filter { it.isDigit() }.toIntOrNull() ?: 0
                var url = ""
                var size = 0L
                val assets = j.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        if (a.optString("name").endsWith(".apk")) {
                            url = a.optString("browser_download_url")
                            size = a.optLong("size")
                            break
                        }
                    }
                }
                if (url.isEmpty()) {
                    cb(null, "Tiada fail APK dalam release terkini")
                    return@Thread
                }
                if (code > BuildConfig.VERSION_CODE) {
                    val info = Info(tag, code, url, size)
                    latest = info
                    cb(info, null)
                } else {
                    latest = null
                    cb(null, null)
                }
            } catch (e: Exception) {
                cb(null, "Gagal semak kemas kini: ${e.message}")
            }
        }.start()
    }

    fun download(ctx: Context, info: Info, progress: (Int) -> Unit, done: (File?, String?) -> Unit) {
        Thread {
            try {
                val dir = File(ctx.cacheDir, "updates")
                dir.mkdirs()
                dir.listFiles()?.forEach { it.delete() }
                val out = File(dir, "ElenaKodi-${info.tag}.apk")
                val c = URL(info.url).openConnection() as HttpURLConnection
                c.connectTimeout = 20000
                c.readTimeout = 30000
                c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", "ElenaKodi")
                if (c.responseCode !in 200..299) {
                    done(null, "Muat turun gagal (HTTP ${c.responseCode})")
                    return@Thread
                }
                val total = if (c.contentLengthLong > 0) c.contentLengthLong else info.size
                var read = 0L
                var lastPct = -1
                c.inputStream.use { input ->
                    out.outputStream().use { os ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            os.write(buf, 0, n)
                            read += n
                            if (total > 0) {
                                val pct = (read * 100 / total).toInt()
                                if (pct != lastPct) {
                                    lastPct = pct
                                    progress(pct)
                                }
                            }
                        }
                    }
                }
                done(out, null)
            } catch (e: Exception) {
                done(null, "Muat turun gagal: ${e.message}")
            }
        }.start()
    }

    /** Pulangkan mesej ralat/arahan jika tak dapat terus pasang, atau null jika installer dibuka. */
    fun install(act: Activity, f: File): String? {
        if (!act.packageManager.canRequestPackageInstalls()) {
            act.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}"))
            )
            return "Benarkan 'Pasang app tidak dikenali' untuk ElenaKodi, kemudian tekan Kemas kini sekali lagi."
        }
        val uri = FileProvider.getUriForFile(act, "${act.packageName}.fileprovider", f)
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        act.startActivity(i)
        return null
    }
}
