package com.elena.kodi

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/** The launcher icon: the new dragon icon or the original one (two launcher aliases, only one is on). */
object AppIcon {
    private fun cn(ctx: Context, name: String) = ComponentName(ctx.packageName, "com.elena.kodi.$name")

    fun isOld(ctx: Context): Boolean =
        ctx.packageManager.getComponentEnabledSetting(cn(ctx, "IconOld")) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    fun set(ctx: Context, old: Boolean) {
        val pm = ctx.packageManager
        val on = cn(ctx, if (old) "IconOld" else "IconDragon")
        val off = cn(ctx, if (old) "IconDragon" else "IconOld")
        pm.setComponentEnabledSetting(on, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        pm.setComponentEnabledSetting(off, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
    }
}
