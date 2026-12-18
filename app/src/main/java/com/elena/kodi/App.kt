package com.elena.kodi

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        // a crash leaves its reason in the error log (Add-ons → Downloads → Addon error log), so it can be found and fixed
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val rt = Runtime.getRuntime()
                ErrLog.append(this, "[CRASH] ${t.name}: ${android.util.Log.getStackTraceString(e).take(1800)} (memory ${(rt.totalMemory() - rt.freeMemory()) shr 20}/${rt.maxMemory() shr 20} MB)")
            } catch (x: Throwable) {
            }
            old?.uncaughtException(t, e)
        }
    }
}
