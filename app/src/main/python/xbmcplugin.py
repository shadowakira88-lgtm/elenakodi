import ekhost

SORT_METHOD_NONE = 0
SORT_METHOD_LABEL = 1
SORT_METHOD_LABEL_IGNORE_THE = 2
SORT_METHOD_DATE = 3
SORT_METHOD_SIZE = 4
SORT_METHOD_TITLE = 9
SORT_METHOD_TITLE_IGNORE_THE = 10
SORT_METHOD_VIDEO_TITLE = 18
SORT_METHOD_VIDEO_YEAR = 19
SORT_METHOD_VIDEO_RATING = 20
SORT_METHOD_VIDEO_RUNTIME = 21
SORT_METHOD_UNSORTED = 40
SORT_METHOD_EPISODE = 24
SORT_METHOD_DURATION = 8
SORT_METHOD_GENRE = 14
SORT_METHOD_PLAYCOUNT = 29
SORT_METHOD_DATEADDED = 32
SORT_METHOD_MPAA_RATING = 28
SORT_METHOD_STUDIO = 30


def addDirectoryItem(handle, url, listitem, isFolder=False, totalItems=0):
    ekhost.add_item(url, listitem, isFolder)
    return True


def addDirectoryItems(handle, items, totalItems=0):
    for it in items:
        ekhost.add_item(it[0], it[1], it[2] if len(it) > 2 else False)
    return True


def endOfDirectory(handle, succeeded=True, updateListing=False, cacheToDisc=True):
    pass


def setResolvedUrl(handle, succeeded, listitem):
    if succeeded:
        ekhost.set_resolved(listitem)


def setContent(handle, content):
    pass


def setPluginCategory(handle, category):
    if ekhost.STATE is not None:
        ekhost.STATE.category = str(category)


def setPluginFanart(handle, image=None, color1=None, color2=None, color3=None):
    pass


def addSortMethod(handle, sortMethod, label2Mask=""):
    pass


def getSetting(handle, id):
    return ekhost.get_setting(ekhost.CURRENT or "", id)


def setSetting(handle, id, value):
    ekhost.save_setting(ekhost.CURRENT or "", id, value)
