"""Hos Python untuk menjalankan addon Kodi (plugin.video.*) dalam ElenaKodi."""
import gzip
import importlib
import io
import json
import os
import re
import runpy
import shutil
import sys
import threading
import time
import traceback
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

ROOT = ""
UI = None
LOCK = threading.RLock()
CURRENT = None
STATE = None
API = (3, 0, 1)
UA = "Kodi/21.0 (Linux; Android 14) ElenaKodi/1.0"
SKIP_PREFIX = ("xbmc.", "kodi.", "inputstream.", "resource.", "vfs.", "pvr.", "audiodecoder.",
               "audioencoder.", "screensaver.", "visualization.", "game.", "skin.")
BUILTIN_REPO = {
    "id": "repository.xbmc.org",
    "name": "Kodi Add-on repository (official)",
    "info": "https://mirrors.kodi.tv/addons/omega/addons.xml.gz",
    "datadir": "https://mirrors.kodi.tv/addons/omega",
    "zip": True,
}
_CACHE = {}
_STR_CACHE = {}


_orig_getaddrinfo = None


def _install_dns():
    """Route add-on host lookups through ElenaKodi's in-app DNS (when enabled in System Settings)."""
    global _orig_getaddrinfo
    import socket
    if _orig_getaddrinfo is not None:
        return
    _orig_getaddrinfo = socket.getaddrinfo
    try:
        from java import jclass
        appdns = jclass("com.elena.kodi.AppDns")
    except Exception:
        return

    def patched(host, *args, **kw):
        try:
            if isinstance(host, bytes):
                host = host.decode("ascii", "ignore")
            if host and isinstance(host, str) and not re.match(r"^[0-9.]+$", host) and ":" not in host \
                    and host != "localhost":
                ips = appdns.pyLookup(host)
                if ips is not None and len(ips) > 0:
                    out = []
                    for ip in ips:
                        try:
                            out.extend(_orig_getaddrinfo(str(ip), *args, **kw))
                        except Exception:
                            pass
                    if out:
                        return out
        except Exception:
            pass
        return _orig_getaddrinfo(host, *args, **kw)

    socket.getaddrinfo = patched


def init(root):
    global ROOT
    ROOT = root
    _install_dns()
    for d in ("addons", "userdata/addon_data", "temp"):
        os.makedirs(os.path.join(ROOT, d), exist_ok=True)


def set_ui(ui):
    global UI
    UI = ui


def _logpath():
    return os.path.join(ROOT, "temp", "addon.log")


def write_log(line):
    try:
        p = _logpath()
        os.makedirs(os.path.dirname(p), exist_ok=True)
        if os.path.exists(p) and os.path.getsize(p) > 1500000:
            with open(p, "rb") as f:
                f.seek(-500000, 2)
                tail = f.read()
            with open(p, "wb") as f:
                f.write(tail)
        with open(p, "a", encoding="utf-8", errors="replace") as f:
            f.write(time.strftime("%H:%M:%S ") + str(line) + "\n")
    except Exception:
        pass


def get_log():
    try:
        p = _logpath()
        with open(p, "rb") as f:
            f.seek(0, 2)
            size = f.tell()
            f.seek(max(0, size - 400000))
            return f.read().decode("utf-8", "replace")
    except Exception:
        return "(log is empty)"


def clear_log():
    try:
        open(_logpath(), "w").close()
    except Exception:
        pass
    return "ok"


def log(msg):
    s = "[ekhost] " + str(msg)
    print(s, flush=True)
    write_log(s)


def status(msg):
    try:
        if UI is not None:
            UI.status(str(msg))
    except Exception:
        pass


def progress(pct, msg=""):
    try:
        if UI is not None:
            UI.progress(int(max(0, min(100, pct))), str(msg))
    except Exception:
        pass


def addons_dir():
    return os.path.join(ROOT, "addons")


def data_dir(aid):
    p = os.path.join(ROOT, "userdata", "addon_data", aid)
    os.makedirs(p, exist_ok=True)
    return p


def http_get(url, timeout=40, cb=None):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        try:
            total = int(r.headers.get("Content-Length") or 0)
        except Exception:
            total = 0
        buf = bytearray()
        while True:
            chunk = r.read(65536)
            if not chunk:
                break
            buf += chunk
            if cb and total:
                cb(min(1.0, len(buf) / float(total)))
        data = bytes(buf)
    if data[:2] == b"\x1f\x8b":
        data = gzip.decompress(data)
    return data


def vt(v):
    out = []
    for p in re.split(r"[.\-~+]", str(v)):
        m = re.match(r"\d+", p)
        out.append(int(m.group()) if m else 0)
    return tuple(out)


# ---------------------------------------------------------------- addon.xml

def parse_addon(a):
    info = {
        "id": a.get("id"),
        "name": a.get("name") or a.get("id"),
        "version": a.get("version", "0"),
        "kind": "other",
        "provides": "",
        "plugin_lib": None,
        "module_lib": None,
        "deps": [],
        "repo_dirs": [],
        "summary": "",
    }
    req = a.find("requires")
    if req is not None:
        for imp in req.findall("import"):
            info["deps"].append({"id": imp.get("addon"), "optional": imp.get("optional") == "true"})
    for ext in a.findall("extension"):
        pt = ext.get("point", "")
        if pt == "xbmc.python.pluginsource":
            info["kind"] = "plugin"
            info["plugin_lib"] = ext.get("library")
            pr = ext.find("provides")
            if pr is not None and pr.text:
                info["provides"] = pr.text.strip()
        elif pt == "xbmc.python.module":
            info["module_lib"] = ext.get("library") or "lib"
            if info["kind"] == "other":
                info["kind"] = "module"
        elif pt == "xbmc.python.script":
            if info["kind"] == "other":
                info["kind"] = "script"
        elif pt == "xbmc.service":
            if info["kind"] == "other":
                info["kind"] = "service"
        elif pt == "xbmc.addon.repository":
            info["kind"] = "repo"
            for d in ext.findall("dir"):
                inf = d.find("info")
                dd = d.find("datadir")
                if inf is None or dd is None:
                    continue
                info["repo_dirs"].append({
                    "info": (inf.text or "").strip(), "datadir": (dd.text or "").strip(),
                    "zip": dd.get("zip", "false") == "true",
                    "min": d.get("minversion"), "max": d.get("maxversion")})
            if not info["repo_dirs"]:
                inf = ext.find("info")
                dd = ext.find("datadir")
                if inf is not None and dd is not None:
                    info["repo_dirs"].append({
                        "info": (inf.text or "").strip(), "datadir": (dd.text or "").strip(),
                        "zip": dd.get("zip", "false") == "true", "min": None, "max": None})
        elif pt == "xbmc.addon.metadata":
            best = ""
            for s in ext.findall("summary"):
                if s.text and (not best or (s.get("lang") or "").lower().startswith("en")):
                    best = s.text.strip()
            info["summary"] = best
    return info


def installed_info(aid):
    p = os.path.join(addons_dir(), aid, "addon.xml")
    try:
        return parse_addon(ET.parse(p).getroot())
    except Exception:
        return None


def _brief(i):
    return {"id": i["id"], "name": i["name"], "version": i["version"], "kind": i["kind"],
            "provides": i["provides"], "summary": i["summary"]}


def list_installed():
    out = []
    for aid in sorted(os.listdir(addons_dir())):
        i = installed_info(aid)
        if i:
            out.append(_brief(i))
    return json.dumps(out)


def _pick_dir(dirs):
    for d in dirs:
        if (d["min"] is None or vt(d["min"]) <= API) and (d["max"] is None or API <= vt(d["max"])):
            return d
    return dirs[0] if dirs else None


def all_repos():
    out = [dict(BUILTIN_REPO)]
    for aid in sorted(os.listdir(addons_dir())):
        i = installed_info(aid)
        if i and i["kind"] == "repo":
            d = _pick_dir(i["repo_dirs"])
            if d:
                out.append({"id": aid, "name": i["name"], "info": d["info"],
                            "datadir": d["datadir"], "zip": d["zip"]})
    return out


def list_repos():
    return json.dumps([{"id": r["id"], "name": r["name"]} for r in all_repos()])


def repo_addons(repo):
    key = repo["info"]
    c = _CACHE.get(key)
    if c and time.time() - c[0] < 900:
        return c[1]
    data = http_get(repo["info"], timeout=120)
    root = ET.fromstring(data)
    out = []
    for a in root.findall("addon"):
        try:
            out.append(parse_addon(a))
        except Exception:
            pass
    _CACHE[key] = (time.time(), out)
    return out


def list_repo_addons(repo_id, mode):
    repo = None
    for r in all_repos():
        if r["id"] == repo_id:
            repo = r
    if repo is None:
        return json.dumps({"error": "Repo not found"})
    try:
        status("Loading addon list…")
        lst = repo_addons(repo)
    except Exception as e:
        return json.dumps({"error": "Failed to read repo: %s" % e})
    out = []
    for i in lst:
        if mode == "video":
            if i["kind"] == "plugin" and (not i["provides"] or "video" in i["provides"]):
                out.append(_brief(i))
        elif i["kind"] in ("plugin", "script", "repo", "service"):
            out.append(_brief(i))
    out.sort(key=lambda x: x["name"].lower())
    return json.dumps({"items": out})


# ---------------------------------------------------------------- pasang

def _install_zip(data, cb=None):
    z = zipfile.ZipFile(io.BytesIO(data))
    names = z.namelist()
    top = None
    for n in names:
        parts = n.split("/")
        if len(parts) == 2 and parts[1] == "addon.xml":
            top = parts[0]
            break
    if top is None:
        raise Exception("Zip is not a Kodi addon (addon.xml not found)")
    target = os.path.join(addons_dir(), top)
    if os.path.isdir(target):
        shutil.rmtree(target)
    base = os.path.realpath(addons_dir())
    for i, n in enumerate(names):
        if cb and i % 20 == 0:
            cb(i / float(max(1, len(names))))
        dest = os.path.realpath(os.path.join(base, n))
        if not dest.startswith(base + os.sep):
            continue
        if n.endswith("/"):
            os.makedirs(dest, exist_ok=True)
        else:
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            with open(dest, "wb") as f:
                f.write(z.read(n))
    return top


def _find_in_repos(aid):
    best = None
    for r in all_repos():
        if not r["zip"]:
            continue
        try:
            lst = repo_addons(r)
        except Exception as e:
            log("repo gagal %s: %s" % (r["id"], e))
            continue
        for a in lst:
            if a["id"] == aid and (best is None or vt(a["version"]) > vt(best[0]["version"])):
                best = (a, r)
    return best


def _install(aid, msgs, lo=0.0, hi=100.0):
    if aid.startswith(SKIP_PREFIX):
        return
    if os.path.isdir(os.path.join(addons_dir(), aid)):
        return
    span = hi - lo
    progress(lo + span * 0.02, "Searching repositories for %s…" % aid)
    found = _find_in_repos(aid)
    if not found:
        msgs.append("Not found in repo: " + aid)
        return
    a, r = found
    label = "%s %s" % (aid, a["version"])
    url = "%s/%s/%s-%s.zip" % (r["datadir"].rstrip("/"), aid, aid, a["version"])
    progress(lo + span * 0.05, "Downloading %s…" % label)
    data = http_get(url, 180, lambda f: progress(lo + span * (0.05 + 0.5 * f), "Downloading %s…" % label))
    _install_zip(data, lambda f: progress(lo + span * (0.55 + 0.1 * f), "Installing %s…" % label))
    msgs.append("Installed: %s %s" % (aid, a["version"]))
    _install_deps(aid, msgs, lo + span * 0.65, hi)
    progress(hi)


def _install_deps(aid, msgs, lo=0.0, hi=100.0):
    info = installed_info(aid)
    if not info:
        return
    deps = []
    for d in info["deps"]:
        if d["optional"] or not d["id"] or d["id"].startswith(SKIP_PREFIX):
            continue
        if os.path.isdir(os.path.join(addons_dir(), d["id"])):
            continue
        deps.append(d["id"])
    if not deps:
        progress(hi)
        return
    step = (hi - lo) / len(deps)
    for i, did in enumerate(deps):
        _install(did, msgs, lo + i * step, lo + (i + 1) * step)
    progress(hi)


def install(aid):
    msgs = []
    try:
        progress(0, "Starting…")
        _install(aid, msgs, 0, 100)
        if not msgs:
            msgs.append("Already installed: " + aid)
        progress(100, "Done")
    except Exception as e:
        msgs.append("Error: %s" % e)
    return json.dumps({"messages": msgs})


def install_zip_file(path):
    msgs = []
    try:
        progress(3, "Reading zip…")
        with open(path, "rb") as f:
            data = f.read()
        aid = _install_zip(data, lambda f: progress(10 + 60 * f, "Installing…"))
        msgs.append("Installed: " + aid)
        _install_deps(aid, msgs, 70, 100)
        info = installed_info(aid)
        if info and info["kind"] == "repo":
            msgs.append("Repo registered. Open Add-ons → Install from repository.")
        progress(100, "Done")
    except Exception as e:
        msgs.append("Error: %s" % e)
    return json.dumps({"messages": msgs})


def install_zip_url(url):
    msgs = []
    try:
        progress(0, "Downloading zip…")
        data = http_get(url, 180, lambda f: progress(f * 60, "Downloading zip…"))
        aid = _install_zip(data, lambda f: progress(60 + 25 * f, "Installing…"))
        msgs.append("Installed: " + aid)
        _install_deps(aid, msgs, 85, 100)
        info = installed_info(aid)
        if info and info["kind"] == "repo":
            msgs.append("Repo registered. Open Add-ons → Install from repository.")
        progress(100, "Done")
    except Exception as e:
        msgs.append("Error: %s" % e)
    return json.dumps({"messages": msgs})


def check_updates():
    """Installed add-ons whose repository has a newer version."""
    _CACHE.clear()
    out = []
    for aid in sorted(os.listdir(addons_dir())):
        if aid.startswith(SKIP_PREFIX):
            continue
        i = installed_info(aid)
        if not i:
            continue
        f = _find_in_repos(aid)
        if f and vt(f[0]["version"]) > vt(i["version"]):
            out.append({"id": aid, "name": i["name"], "old": i["version"], "new": f[0]["version"]})
    return json.dumps(out)


def update_addon(aid):
    """Re-install an add-on from its repository when a newer version exists (settings are kept)."""
    msgs = []
    try:
        progress(2, "Checking %s…" % aid)
        _CACHE.clear()
        cur = installed_info(aid)
        found = _find_in_repos(aid)
        if not found:
            msgs.append("Not found in any repo: " + aid)
        else:
            a, r = found
            if cur and vt(a["version"]) <= vt(cur["version"]):
                msgs.append("Already up to date: %s %s" % (aid, cur["version"]))
            else:
                label = "%s %s" % (aid, a["version"])
                url = "%s/%s/%s-%s.zip" % (r["datadir"].rstrip("/"), aid, aid, a["version"])
                data = http_get(url, 180, lambda f: progress(5 + 60 * f, "Downloading %s…" % label))
                _install_zip(data, lambda f: progress(65 + 25 * f, "Installing %s…" % label))
                msgs.append("Updated: %s %s -> %s" % (aid, cur["version"] if cur else "?", a["version"]))
                _install_deps(aid, msgs, 90, 100)
        progress(100, "Done")
    except Exception as e:
        msgs.append("Error: %s" % e)
    return json.dumps({"messages": msgs})


def uninstall(aid):
    p = os.path.join(addons_dir(), aid)
    if os.path.isdir(p) and os.path.realpath(p).startswith(os.path.realpath(addons_dir()) + os.sep):
        shutil.rmtree(p)
    return "ok"


# ---------------------------------------------------------------- tetapan & rentetan

def _settings_path(aid):
    return os.path.join(data_dir(aid), "settings.json")


def load_settings(aid):
    try:
        with open(_settings_path(aid), "r", encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return {}


def save_setting(aid, key, value):
    s = load_settings(aid)
    s[key] = str(value)
    with open(_settings_path(aid), "w", encoding="utf-8") as f:
        json.dump(s, f)


def strings(aid):
    if aid in _STR_CACHE:
        return _STR_CACHE[aid]
    out = {}
    base = os.path.join(addons_dir(), aid, "resources", "language")
    cand = []
    if os.path.isdir(base):
        for d in sorted(os.listdir(base)):
            if d.lower() in ("resource.language.en_gb", "english", "resource.language.en_us"):
                cand.insert(0, os.path.join(base, d))
    for c in cand:
        po = os.path.join(c, "strings.po")
        if os.path.exists(po):
            try:
                ctx = None
                mid = ""
                with open(po, "r", encoding="utf-8") as f:
                    for line in f:
                        line = line.strip()
                        m = re.match(r'msgctxt\s+"#(\d+)"', line)
                        if m:
                            ctx = int(m.group(1))
                        elif line.startswith("msgid "):
                            mid = line[6:].strip('"')
                        elif line.startswith("msgstr ") and ctx is not None:
                            s = line[7:].strip('"')
                            out[ctx] = s or mid
                            ctx = None
            except Exception:
                pass
            break
    _STR_CACHE[aid] = out
    return out


def _lab(aid, v):
    if v is None:
        return ""
    if str(v).isdigit():
        return strings(aid).get(int(v), str(v))
    return str(v)


def schema(aid):
    p = os.path.join(addons_dir(), aid, "resources", "settings.xml")
    out = []
    if not os.path.exists(p):
        return out
    try:
        root = ET.parse(p).getroot()
    except Exception:
        return out
    for s in root.iter("setting"):
        sid = s.get("id")
        if not sid:
            continue
        typ = s.get("type", "text")
        default = s.get("default")
        if default is None:
            d = s.find("default")
            default = d.text if d is not None and d.text else ""
        label = _lab(aid, s.get("label")) or sid
        labels = []
        values = []
        if typ in ("select", "labelenum", "enum", "list"):
            if s.get("values"):
                values = s.get("values").split("|")
                labels = list(values)
            elif s.get("lvalues"):
                values = s.get("lvalues").split("|")
                labels = [_lab(aid, v) for v in values]
            else:
                for o in s.iter("option"):
                    v = (o.text or "").strip()
                    values.append(v)
                    labels.append(_lab(aid, o.get("label")) or v)
            if typ == "enum" or (s.get("lvalues") and typ == "select"):
                values = [str(i) for i in range(len(labels))]
            typ2 = "select"
        elif typ in ("bool", "boolean"):
            typ2 = "bool"
        elif typ in ("text", "string", "number", "integer", "ipaddress", "slider", "folder", "file", "path", "date", "time"):
            typ2 = "text"
        else:
            continue
        out.append({"id": sid, "label": label, "type": typ2, "values": values, "labels": labels,
                    "default": default or ""})
    return out


def get_setting(aid, key):
    s = load_settings(aid)
    if key in s:
        return s[key]
    for e in schema(aid):
        if e["id"] == key:
            return e["default"]
    return ""


def get_settings(aid):
    cur = load_settings(aid)
    out = []
    for e in schema(aid):
        e = dict(e)
        e["value"] = cur.get(e["id"], e["default"])
        out.append(e)
    return json.dumps(out)


def set_setting(aid, key, value):
    save_setting(aid, key, value)
    return "ok"


# ---------------------------------------------------------------- jalankan plugin

class State(object):
    def __init__(self):
        self.items = []
        self.resolved = None
        self.subs = []
        self.headers = ""
        self.redirect = None
        self.error = None
        self.category = ""
        self.title = ""


def _img(p):
    if not p:
        return ""
    p = str(p)
    if p.startswith("special://"):
        p = translate(p)
    if p.startswith("/") and os.path.exists(p):
        return "file:" + p
    if p.startswith("http"):
        return p.split("|")[0]
    return ""


def add_item(url, li, folder):
    if STATE is None:
        return
    art = li._art
    thumb = art.get("thumb") or art.get("poster") or art.get("icon") or ""
    label = li._label or li._info.get("title") or ""
    STATE.items.append({
        "label": str(label), "url": str(url), "folder": bool(folder),
        "thumb": _img(thumb), "fanart": _img(art.get("fanart", "")),
        "plot": str(li._info.get("plot") or ""),
        "playable": li._props.get("isplayable", "") == "true",
    })


def set_resolved(li_or_url):
    if STATE is None:
        return
    if isinstance(li_or_url, str):
        STATE.resolved = li_or_url
        return
    li = li_or_url
    STATE.resolved = li._path
    STATE.subs = [str(s) for s in li._subs]
    h = li._props.get("inputstream.adaptive.stream_headers") or li._props.get("inputstream.adaptive.manifest_headers")
    if h:
        STATE.headers = h


def translate(path):
    path = str(path)
    m = {
        "special://home": ROOT, "special://xbmc": ROOT, "special://masterprofile": os.path.join(ROOT, "userdata"),
        "special://profile": os.path.join(ROOT, "userdata"), "special://userdata": os.path.join(ROOT, "userdata"),
        "special://temp": os.path.join(ROOT, "temp"), "special://logpath": os.path.join(ROOT, "temp"),
        "special://skin": ROOT, "special://database": os.path.join(ROOT, "userdata"),
        "special://thumbnails": os.path.join(ROOT, "temp"),
    }
    for k, v in m.items():
        if path.startswith(k):
            res = v + path[len(k):]
            return res
    return path


def _lib_paths(aid, seen=None):
    seen = seen if seen is not None else set()
    if aid in seen:
        return []
    seen.add(aid)
    info = installed_info(aid)
    if not info:
        return []
    out = [os.path.join(addons_dir(), aid)]
    if info["module_lib"]:
        out.insert(0, os.path.join(addons_dir(), aid, info["module_lib"]))
    for d in info["deps"]:
        if d["id"] and not d["id"].startswith(("xbmc.", "kodi.")):
            out.extend(_lib_paths(d["id"], seen))
    return out


def _purge(adir):
    # collect first, pop afterwards: reading __path__ of a namespace package after its parent
    # was removed raises KeyError and would leave a broken half-purged tree behind
    hits = set()
    for name in list(sys.modules.keys()):
        m = sys.modules.get(name)
        f = getattr(m, "__file__", None)
        hit = bool(f) and str(f).startswith(adir)
        if not hit:
            try:
                p = getattr(m, "__path__", None)
                raw = getattr(p, "_path", None)
                paths = list(raw) if raw is not None else list(p or [])
                hit = any(str(x).startswith(adir) for x in paths)
            except Exception:
                hit = False
        if hit:
            hits.add(name)
    for name in list(sys.modules.keys()):
        if name in hits or any(name.startswith(h + ".") for h in hits):
            sys.modules.pop(name, None)
    _drop_orphans()
    importlib.invalidate_caches()


def _drop_orphans():
    """Remove sub-modules whose parent package is gone (an add-on's background thread can re-import
    'resources.lib.x' after a purge); importing them later fails with KeyError: 'resources'."""
    changed = True
    while changed:
        changed = False
        for name in list(sys.modules.keys()):
            if "." in name and name.rsplit(".", 1)[0] not in sys.modules:
                sys.modules.pop(name, None)
                changed = True


def _reset_pkg(top):
    for name in list(sys.modules.keys()):
        if name == top or name.startswith(top + "."):
            sys.modules.pop(name, None)
    importlib.invalidate_caches()


def run(url):
    global STATE, CURRENT
    with LOCK:
        pu = urllib.parse.urlparse(url)
        aid = pu.netloc
        write_log("=== RUN " + url)
        info = installed_info(aid)
        if not info:
            return json.dumps({"error": "Addon not installed: " + aid})
        adir = os.path.join(addons_dir(), aid)
        script = os.path.join(adir, info["plugin_lib"] or "default.py")
        st = State()
        STATE = st
        CURRENT = aid
        saved_path = list(sys.path)
        saved_argv = list(sys.argv)
        sys.path[:0] = _lib_paths(aid)
        path = pu.path or "/"
        sys.argv = ["plugin://%s%s" % (aid, path), "1", ("?" + pu.query) if pu.query else "", "resume:false"]
        try:
            # NOT runpy.run_path: it overwrites sys.argv[0] with the script path, but Kodi addons
            # build every item URL from sys.argv[0] (must stay plugin://addon.id/).
            with open(script, "rb") as fh:
                code = compile(fh.read(), script, "exec")
            _purge(adir)
            try:
                exec(code, {"__name__": "__main__", "__file__": script, "__builtins__": __builtins__})
            except KeyError as ke:
                # stale half-imported package (e.g. 'resources') left by an add-on thread: reset and retry once
                if st.items or st.resolved is not None:
                    raise
                top = str(ke.args[0]) if ke.args else ""
                if not top or top not in ("resources", "lib") and "." in top:
                    raise
                write_log("[ekhost] import state reset for %r, retrying" % top)
                _reset_pkg(top)
                _drop_orphans()
                exec(code, {"__name__": "__main__", "__file__": script, "__builtins__": __builtins__})
        except SystemExit:
            pass
        except BaseException:
            st.error = traceback.format_exc()
            log(st.error)
        finally:
            sys.path[:] = saved_path
            sys.argv = saved_argv
            _purge(adir)
            CURRENT = None
        STATE = None
    return json.dumps({
        "items": st.items, "resolved": st.resolved, "subs": st.subs, "headers": st.headers,
        "redirect": st.redirect, "error": st.error, "category": st.category,
    })
