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
    # the "android" client returns plain progressive/HLS URLs without needing JS signature
    # deciphering, which is the most reliable client to extract from in a stripped-down environment
    base_opts = {
        "quiet": True,
        "no_warnings": True,
        "noplaylist": True,
        "skip_download": True,
    }
    attempts = [
        {**base_opts, "format": "best", "extractor_args": {"youtube": {"player_client": ["android"]}}},
        {**base_opts, "format": "best", "extractor_args": {"youtube": {"player_client": ["ios"]}}},
        {**base_opts, "format": "best"},
    ]
    last_err = "No playable stream found"
    for opts in attempts:
        try:
            with YoutubeDL(opts) as ydl:
                info = ydl.extract_info(q, download=False)
                if "entries" in info:
                    entries = [e for e in info["entries"] if e]
                    if not entries:
                        last_err = "No result found"
                        continue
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
                    last_err = "No playable stream found"
                    continue
                return json.dumps({
                    "title": info.get("title") or query,
                    "url": url,
                    "isLive": bool(info.get("is_live")),
                    "headers": headers,
                })
        except Exception as e:
            last_err = str(e)
            continue
    return json.dumps({"error": last_err})
