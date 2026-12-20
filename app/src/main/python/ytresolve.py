"""Resolves a YouTube URL (or search text) to a direct, playable stream URL.

Used by Shadow Kodi's Live TV screen for channels that broadcast openly and
officially on YouTube (no account, no DRM) — e.g. a news channel's own 24/7
live stream. Nothing from a private/paid app's own delivery system is
touched here; this only reads what YouTube itself serves publicly.
"""
import json

from yt_dlp import YoutubeDL


def resolve(query):
    q = query.strip()
    if not (q.startswith("http://") or q.startswith("https://")):
        q = "ytsearch1:" + q
    opts = {
        "quiet": True,
        "no_warnings": True,
        "noplaylist": True,
        "skip_download": True,
        # prefer a single HLS stream ExoPlayer/mpv can open directly (live streams are usually this)
        "format": "best[protocol^=m3u8]/best",
    }
    try:
        with YoutubeDL(opts) as ydl:
            info = ydl.extract_info(q, download=False)
            if "entries" in info:
                entries = [e for e in info["entries"] if e]
                if not entries:
                    return json.dumps({"error": "No result found"})
                info = entries[0]
            url = info.get("url")
            headers = dict(info.get("http_headers") or {})
            if not url:
                fmts = info.get("formats") or []
                for f in fmts:
                    if f.get("protocol", "").startswith("m3u8") and f.get("url"):
                        url = f["url"]
                        headers = dict(f.get("http_headers") or headers)
                        break
                if not url and fmts:
                    url = fmts[-1].get("url")
                    headers = dict(fmts[-1].get("http_headers") or headers)
            if not url:
                return json.dumps({"error": "No playable stream found"})
            return json.dumps({
                "title": info.get("title") or query,
                "url": url,
                "isLive": bool(info.get("is_live")),
                "headers": headers,
            })
    except Exception as e:
        return json.dumps({"error": str(e)})
