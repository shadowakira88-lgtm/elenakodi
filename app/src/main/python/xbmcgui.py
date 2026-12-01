import json
import ekhost

NOTIFICATION_INFO = "info"
NOTIFICATION_WARNING = "warning"
NOTIFICATION_ERROR = "error"
INPUT_ALPHANUM = 0
INPUT_NUMERIC = 1
INPUT_DATE = 2
INPUT_TIME = 3
INPUT_IPADDRESS = 4
INPUT_PASSWORD = 5
ALPHANUM_HIDE_INPUT = 2
ACTION_PREVIOUS_MENU = 10
ACTION_NAV_BACK = 92
ACTION_SELECT_ITEM = 7
ACTION_MOVE_LEFT = 1
ACTION_MOVE_RIGHT = 2


class _InfoTag(object):
    def __init__(self, store):
        self._s = store

    def __getattr__(self, name):
        if name.startswith("set"):
            key = name[3:].lower()

            def f(*a, **k):
                self._s[key] = a[0] if a else None
            return f
        if name.startswith("get"):
            key = name[3:].lower()
            return lambda *a, **k: self._s.get(key, "")
        raise AttributeError(name)


class ListItem(object):
    def __init__(self, label="", label2="", path="", offscreen=False):
        self._label = label
        self._label2 = label2
        self._path = path
        self._art = {}
        self._info = {}
        self._props = {}
        self._subs = []

    def getLabel(self):
        return self._label

    def setLabel(self, v):
        self._label = v

    def getLabel2(self):
        return self._label2

    def setLabel2(self, v):
        self._label2 = v

    def getPath(self):
        return self._path

    def setPath(self, v):
        self._path = v

    def setInfo(self, type, infoLabels):
        self._info.update(infoLabels or {})

    def setArt(self, d):
        self._art.update(d or {})

    def getArt(self, key):
        return self._art.get(key, "")

    def setThumbnailImage(self, v):
        self._art["thumb"] = v

    def setIconImage(self, v):
        self._art["icon"] = v

    def setProperty(self, key, value):
        self._props[str(key).lower()] = str(value)

    def setProperties(self, d):
        for k, v in d.items():
            self.setProperty(k, v)

    def getProperty(self, key):
        return self._props.get(str(key).lower(), "")

    def setSubtitles(self, subs):
        self._subs = list(subs)

    def getVideoInfoTag(self):
        return _InfoTag(self._info)

    def addStreamInfo(self, *a, **k):
        pass

    def addContextMenuItems(self, items, replaceItems=False):
        pass

    def setContentLookup(self, b):
        pass

    def setMimeType(self, m):
        pass

    def setIsFolder(self, b):
        pass

    def select(self, b):
        pass

    def isSelected(self):
        return False


class Dialog(object):
    def _ui(self):
        return ekhost.UI

    def ok(self, heading, *lines, **kw):
        msg = "\n".join(str(l) for l in lines) or str(kw.get("message", ""))
        if self._ui():
            self._ui().ok(str(heading), msg)
        return True

    def yesno(self, heading, *lines, **kw):
        msg = "\n".join(str(l) for l in lines if isinstance(l, str)) or str(kw.get("message", ""))
        if self._ui():
            return bool(self._ui().yesno(str(heading), msg))
        return False

    def notification(self, heading, message, icon="", time=5000, sound=True):
        if self._ui():
            self._ui().notify(str(heading), str(message))

    def select(self, heading, list, autoclose=0, preselect=-1, useDetails=False):
        items = []
        for x in list:
            items.append(x if isinstance(x, str) else getattr(x, "_label", str(x)))
        if not self._ui():
            return -1
        return int(self._ui().select(str(heading), json.dumps(items)))

    def contextmenu(self, list):
        return self.select("Menu", list)

    def multiselect(self, heading, options, autoclose=0, preselect=None, useDetails=False):
        i = self.select(heading, options)
        return [i] if i >= 0 else None

    def input(self, heading, defaultt="", type=0, option=0, autoclose=0):
        if not self._ui():
            return ""
        r = self._ui().input(str(heading), str(defaultt))
        return "" if r is None or r == "\u0000cancel" else r

    def numeric(self, type, heading, defaultt=""):
        return self.input(heading, defaultt)

    def browse(self, *a, **k):
        return ""

    def browseSingle(self, *a, **k):
        return ""

    def browseMultiple(self, *a, **k):
        return []

    def textviewer(self, heading, text, usemono=False):
        if self._ui():
            self._ui().ok(str(heading), str(text))


class DialogProgress(object):
    def create(self, heading, message=""):
        pass

    def update(self, percent, message="", *a):
        pass

    def iscanceled(self):
        return False

    def close(self):
        pass


class DialogProgressBG(DialogProgress):
    pass


_WIN = {}


class Window(object):
    def __init__(self, id=0):
        self._id = id

    def getProperty(self, key):
        return _WIN.get(key, "")

    def setProperty(self, key, value):
        _WIN[key] = str(value)

    def clearProperty(self, key):
        _WIN.pop(key, None)


class WindowDialog(Window):
    pass


class WindowXML(Window):
    pass


class WindowXMLDialog(Window):
    pass


class Control(object):
    pass


def getCurrentWindowId():
    return 10025


def getCurrentWindowDialogId():
    return 9999


class ControlImage(Control):
    pass


class ControlLabel(Control):
    pass


class ControlButton(Control):
    pass
