package com.elena.kodi

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import java.io.File

/** Shared helpers for the troubleshooting log (same file the Python side writes to). */
object ErrLog {
    private fun file(ctx: Context): File = File(ctx.filesDir, "kodi/temp/addon.log")

    fun append(ctx: Context, line: String) {
        try {
            val f = file(ctx)
            f.parentFile?.mkdirs()
            f.appendText(java.text.SimpleDateFormat("HH:mm:ss ", java.util.Locale.US).format(java.util.Date()) + line + "\n")
        } catch (e: Exception) {
        }
    }

    private fun tail(ctx: Context): String = try {
        val f = file(ctx)
        if (!f.exists()) "(log is empty)" else {
            val b = f.readBytes()
            String(b, maxOf(0, b.size - 300_000), minOf(b.size, 300_000), Charsets.UTF_8)
        }
    } catch (e: Exception) {
        "(could not read log)"
    }

    /** Recent Android log lines of this app only (player / VLC messages). */
    private fun logcat(): String = try {
        val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "600", "--pid", android.os.Process.myPid().toString()))
        p.inputStream.bufferedReader().readText().takeLast(80_000)
    } catch (e: Exception) {
        "(no system log: ${e.message})"
    }

    /** Saves a copy in Downloads and opens the Android share sheet with the log text. */
    fun share(act: Activity) {
        Thread {
            val ver = try { act.packageManager.getPackageInfo(act.packageName, 0).versionName } catch (e: Exception) { "?" }
            // report from the Kodi add-on "Elena Player Scanner" (if it was made in the last day)
            val kodi = try {
                val f = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "ElenaKodi-KodiReport.txt")
                if (f.isFile && System.currentTimeMillis() - f.lastModified() < 24L * 3600 * 1000) f.readText().take(60_000) else ""
            } catch (e: Exception) {
                ""
            }
            val full = (if (kodi.isNotEmpty()) "===== KODI (Elena Player Scanner) =====\n$kodi\n\n===== SHADOW KODI =====\n" else "") +
                "Shadow Kodi $ver\nAndroid ${Build.VERSION.RELEASE} (${Build.MANUFACTURER} ${Build.MODEL})\n\n" + tail(act) +
                "\n\n===== system log (this app) =====\n" + logcat()
            try {
                val d = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                d.mkdirs()
                File(d, "ElenaKodi-log.txt").writeText(full)
            } catch (e: Exception) {
            }
            act.runOnUiThread {
                try {
                    val i = Intent(Intent.ACTION_SEND)
                    i.type = "text/plain"
                    i.putExtra(Intent.EXTRA_SUBJECT, "Shadow Kodi log")
                    i.putExtra(Intent.EXTRA_TEXT, full.takeLast(200_000))
                    act.startActivity(Intent.createChooser(i, "Send log to Elena"))
                } catch (e: Exception) {
                }
            }
        }.start()
    }
}
