# -*- coding: utf-8 -*-
"""Runs in the background: a few seconds after any video starts, saves which decoder Kodi picked."""
import xbmc

import scan


class Watcher(xbmc.Player):
    def __init__(self):
        super().__init__()
        self.pending = 0

    def onAVStarted(self):
        if self.isPlayingVideo():
            self.pending = 1


def main():
    mon = xbmc.Monitor()
    p = Watcher()
    while not mon.abortRequested():
        if p.pending:
            p.pending = 0
            # let the decoder settle, then watch CPU use for ~30 s
            if mon.waitForAbort(6):
                break
            if not p.isPlayingVideo():
                continue
            samples = []
            for _ in range(6):
                samples.append(scan.cpu())
                if mon.waitForAbort(5) or not p.isPlayingVideo():
                    break
            try:
                r = scan.snapshot(samples)
                rs = scan.load()
                rs.append(r)
                scan.save(rs)
            except Exception as e:
                xbmc.log("[Elena Player Scanner] %s" % e, xbmc.LOGWARNING)
        if mon.waitForAbort(1):
            break


main()
