# -*- coding: utf-8 -*-
"""Shared code: read what Kodi's player is using right now, and keep the last reports."""
import json
import os
import re
import time

import xbmc
import xbmcaddon
import xbmcvfs

ADDON = xbmcaddon.Addon("script.elena.playerscan")
PROFILE = xbmcvfs.translatePath(ADDON.getAddonInfo("profile"))
REPORTS = os.path.join(PROFILE, "reports.json")

LABELS = [
    ("File", "Player.Filenameandpath"),
    ("Video decoder", "Player.Process(videodecoder)"),
    ("Hardware decoding", "Player.Process(videohwdecoder)"),
    ("Pixel format", "Player.Process(pixformat)"),
    ("Deinterlace", "Player.Process(deintmethod)"),
    ("Decoded size", "Player.Process(videowidth)"),
    ("Decoded height", "Player.Process(videoheight)"),
    ("Decoded fps", "Player.Process(videofps)"),
    ("Video codec", "VideoPlayer.VideoCodec"),
    ("Video resolution", "VideoPlayer.VideoResolution"),
    ("HDR type", "VideoPlayer.HdrType"),
    ("Aspect", "VideoPlayer.VideoAspect"),
    ("Audio decoder", "Player.Process(audiodecoder)"),
    ("Audio codec", "VideoPlayer.AudioCodec"),
    ("Audio channels", "Player.Process(audiochannels)"),
    ("Audio sample rate", "Player.Process(audiosamplerate)"),
    ("Audio bits", "Player.Process(audiobitspersample)"),
    ("Subtitle", "VideoPlayer.SubtitlesLanguage"),
    ("Cache", "Player.CacheLevel"),
    ("Kodi", "System.BuildVersion"),
    ("Device", "System.FriendlyName"),
    ("Memory used", "System.Memory(used.percent)"),
]

LOG_PAT = re.compile(
    r"(MediaCodec|AMediaCodec|CDVDVideoCodec|CDVDAudioCodec|CDVDFactoryCodec|OpenVideoStream|OpenAudioStream|"
    r"Creating video codec|Creating audio codec|VideoPlayer::Open|CRenderManager|CLinuxRenderer|RendererMediaCodec|"
    r"hevc|HEVC|10bit|10-bit|HDR|c2\.mtk|OMX\.|surface|Surface|skipped|dropped|AudioEngine|AESink)"
)


def info():
    d = {}
    for name, label in LABELS:
        v = xbmc.getInfoLabel(label)
        if v:
            d[name] = v
    return d


def cpu():
    v = xbmc.getInfoLabel("System.CpuUsage")
    return v


def log_lines(limit=80):
    """The lines of kodi.log about opening the decoders / renderer for the last video."""
    path = xbmcvfs.translatePath("special://logpath/kodi.log")
    try:
        with open(path, "rb") as f:
            f.seek(0, 2)
            size = f.tell()
            f.seek(max(0, size - 2000000))
            text = f.read().decode("utf-8", "replace")
    except Exception as e:
        return ["(could not read kodi.log: %s)" % e]
    lines = text.splitlines()
    # start from the last time a video was opened
    start = 0
    for i in range(len(lines) - 1, -1, -1):
        if "VideoPlayer::OpenFile" in lines[i] or "CVideoPlayer::OpenFile" in lines[i]:
            start = i
            break
    hits = [l.strip() for l in lines[start:] if LOG_PAT.search(l)]
    return hits[-limit:]


def load():
    try:
        with open(REPORTS, "r") as f:
            return json.load(f)
    except Exception:
        return []


def save(reports):
    try:
        if not os.path.isdir(PROFILE):
            os.makedirs(PROFILE)
        with open(REPORTS, "w") as f:
            json.dump(reports[-10:], f)
    except Exception as e:
        xbmc.log("[Elena Player Scanner] save failed: %s" % e, xbmc.LOGWARNING)


def snapshot(cpu_samples=None):
    r = {"time": time.strftime("%Y-%m-%d %H:%M:%S"), "info": info(), "cpu": cpu_samples or [cpu()], "log": log_lines()}
    return r


def to_text(r):
    out = ["== %s ==" % r.get("time", "")]
    for k, v in r.get("info", {}).items():
        out.append("%s: %s" % (k, v))
    cs = r.get("cpu") or []
    if cs:
        out.append("CPU use while playing: " + " | ".join(str(c) for c in cs if c))
    out.append("")
    out.append("-- kodi.log (decoder lines) --")
    out.extend(r.get("log") or ["(none)"])
    return "\n".join(out)
