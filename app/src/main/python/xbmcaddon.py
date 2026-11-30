import os
import ekhost


class Addon(object):
    def __init__(self, id=None):
        self._id = id or ekhost.CURRENT or ""

    def _info(self):
        return ekhost.installed_info(self._id) or {}

    def getSetting(self, id):
        return ekhost.get_setting(self._id, id)

    def getSettingBool(self, id):
        return str(self.getSetting(id)).lower() == "true"

    def getSettingInt(self, id):
        try:
            return int(float(self.getSetting(id) or 0))
        except ValueError:
            return 0

    def getSettingNumber(self, id):
        try:
            return float(self.getSetting(id) or 0)
        except ValueError:
            return 0.0

    def getSettingString(self, id):
        return self.getSetting(id)

    def setSetting(self, id, value):
        ekhost.save_setting(self._id, id, value)

    def setSettingBool(self, id, value):
        ekhost.save_setting(self._id, id, "true" if value else "false")
        return True

    def setSettingInt(self, id, value):
        ekhost.save_setting(self._id, id, int(value))
        return True

    def setSettingNumber(self, id, value):
        ekhost.save_setting(self._id, id, value)
        return True

    def setSettingString(self, id, value):
        ekhost.save_setting(self._id, id, value)
        return True

    def openSettings(self):
        if ekhost.UI:
            ekhost.UI.notify("Settings", "Open Addons → My addons → Settings")

    def getLocalizedString(self, id):
        return ekhost.strings(self._id).get(int(id), "")

    def getAddonInfo(self, key):
        i = self._info()
        path = os.path.join(ekhost.addons_dir(), self._id)
        k = key.lower()
        if k == "id":
            return self._id
        if k == "name":
            return i.get("name", self._id)
        if k == "version":
            return i.get("version", "")
        if k == "path":
            return path
        if k == "profile":
            return ekhost.data_dir(self._id)
        if k == "icon":
            return os.path.join(path, "icon.png")
        if k == "fanart":
            return os.path.join(path, "fanart.jpg")
        if k == "summary" or k == "description":
            return i.get("summary", "")
        if k == "type":
            return "xbmc.python.pluginsource"
        return ""


class Settings(Addon):
    pass
