# -*- coding: utf-8 -*-
"""Elena Player Scanner: shows what Kodi used to play the last videos, and sends it to Elena."""
import os

import xbmc
import xbmcgui
import xbmcvfs

import scan

OUT_DIRS = ["/storage/emulated/0/Download", "/sdcard/Download", xbmcvfs.translatePath("special://home")]
OUT_NAME = "ElenaKodi-KodiReport.txt"


def full_report():
    parts = []
    if xbmc.Player().isPlayingVideo():
        parts.append("### NOW PLAYING\n" + scan.to_text(scan.snapshot()))
    rs = scan.load()
    for r in reversed(rs):
        parts.append(scan.to_text(r))
    if not parts:
        return ""
    return "Elena Player Scanner report\n\n" + "\n\n".join(parts)


def write(text):
    for d in OUT_DIRS:
        try:
            if not os.path.isdir(d):
                continue
            p = os.path.join(d, OUT_NAME)
            with open(p, "w") as f:
                f.write(text)
            return p
        except Exception:
            continue
    return None


def main():
    text = full_report()
    if not text:
        xbmcgui.Dialog().ok(
            "Elena Player Scanner",
            "No video checked yet.\n\nPlay the video in Kodi for about 30 seconds, then open this add-on again "
            "(or open it while the video is still playing).",
        )
        return
    while True:
        i = xbmcgui.Dialog().select(
            "Elena Player Scanner",
            ["Show report", "Send log to Elena", "Clear saved reports", "Close"],
        )
        if i == 0:
            xbmcgui.Dialog().textviewer("Elena Player Scanner", text)
        elif i == 1:
            p = write(text)
            if not p:
                xbmcgui.Dialog().ok("Elena Player Scanner", "Could not save the report (no storage permission?).\nUse Show report and take a screenshot.")
                continue
            # ElenaKodi picks the file up and opens the Android share sheet
            xbmc.executebuiltin("StartAndroidActivity(com.elena.kodi,com.elena.kodi.SEND_KODI_REPORT)")
            xbmcgui.Dialog().notification("Elena Player Scanner", "Saved: " + p, xbmcgui.NOTIFICATION_INFO, 6000)
            return
        elif i == 2:
            scan.save([])
            xbmcgui.Dialog().notification("Elena Player Scanner", "Cleared", xbmcgui.NOTIFICATION_INFO, 3000)
            text = full_report()
            if not text:
                return
        else:
            return


main()
