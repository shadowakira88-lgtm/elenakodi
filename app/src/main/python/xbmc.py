import json
import time
import ekhost

LOGDEBUG = 0
LOGINFO = 1
LOGWARNING = 2
LOGERROR = 3
LOGFATAL = 4
LOGNONE = 5
LOGNOTICE = 1
PLAYLIST_MUSIC = 0
PLAYLIST_VIDEO = 1
ISO_639_1 = 0
ISO_639_2 = 1
ENGLISH_NAME = 2
PLAYER_CORE_AUTO = 0
INFO_LABEL = ""


def log(msg, level=LOGDEBUG):
    print("[addon] %s" % (msg,), flush=True)
    ekhost.write_log("[addon] %s" % (msg,))


def sleep(ms):
    time.sleep(ms / 1000.0)


def getInfoLabel(cond):
    c = str(cond)
    if c == "System.BuildVersion":
        return "21.0"
    if c == "System.Language":
        return "English"
    if c == "System.ProfileName":
        return "Master user"
    return ""


def getCondVisibility(cond):
    c = str(cond).lower()
    return "system.platform.android" in c or "system.platform.linux" in c


def getLanguage(format=ENGLISH_NAME, region=False):
    return "en" if format == ISO_639_1 else "English"


def getRegion(setting):
    return ""


def getSkinDir():
    return "skin.estuary"


def getLocalizedString(id):
    return ""


def getUserAgent():
    return ekhost.UA


def getIPAddress():
    return "127.0.0.1"


def translatePath(path):
    return ekhost.translate(path)


def validatePath(p):
    return p


def makeLegalFilename(f, fatx=True):
    import re
    return re.sub(r'[\\/:*?"<>|]', "_", str(f))


def getSupportedMedia(t):
    return ".mp4|.mkv|.avi|.mov|.m3u8"


def convertLanguage(lang, fmt):
    return lang


def executebuiltin(function, wait=False):
    f = str(function)
    st = ekhost.STATE
    log("builtin: " + f)
    if st is None:
        return
    low = f.lower()
    try:
        arg = f[f.index("(") + 1:f.rindex(")")].strip().strip('"')
    except ValueError:
        arg = ""
    if low.startswith("playmedia("):
        st.resolved = arg.split('",')[0].strip('"')
    elif low.startswith(("container.update(", "activatewindow(")):
        a = arg.split(",")
        for part in a:
            part = part.strip().strip('"')
            if part.startswith("plugin://"):
                st.redirect = part
                break


def executeJSONRPC(jsonrpccommand):
    return json.dumps({"jsonrpc": "2.0", "id": 1, "result": {}})


class Monitor(object):
    def __init__(self, *a, **k):
        pass

    def abortRequested(self):
        return False

    def waitForAbort(self, timeout=0):
        if timeout:
            time.sleep(min(timeout, 2))
        return False

    def onSettingsChanged(self):
        pass


class Keyboard(object):
    def __init__(self, default="", heading="", hidden=False):
        self._t = default
        self._ok = False
        self._h = heading

    def setDefault(self, s):
        self._t = s

    def setHeading(self, s):
        self._h = s

    def setHiddenInput(self, b):
        pass

    def doModal(self, autoclose=0):
        r = ekhost.UI.input(str(self._h), str(self._t)) if ekhost.UI else None
        if r is not None and r != "\u0000cancel":
            self._t = r
            self._ok = True

    def isConfirmed(self):
        return self._ok

    def getText(self):
        return self._t


class Player(object):
    def __init__(self, *a, **k):
        pass

    def play(self, item="", listitem=None, windowed=False, startpos=-1):
        if ekhost.STATE is not None:
            if listitem is not None and hasattr(listitem, "_path") and listitem._path:
                ekhost.set_resolved(listitem)
            elif isinstance(item, str):
                ekhost.STATE.resolved = item
            elif hasattr(item, "_i") and item._i:
                ekhost.STATE.resolved = item._i[0]

    def isPlaying(self):
        return False

    def isPlayingVideo(self):
        return False

    def getPlayingFile(self):
        return ""

    def getTime(self):
        return 0.0

    def getTotalTime(self):
        return 0.0

    def stop(self):
        pass

    def pause(self):
        pass

    def seekTime(self, t):
        pass


class PlayList(object):
    def __init__(self, t=0):
        self._i = []

    def add(self, url, listitem=None, index=-1):
        self._i.append(url)

    def clear(self):
        self._i = []

    def size(self):
        return len(self._i)

    def getposition(self):
        return 0


class InfoTagVideo(object):
    pass
